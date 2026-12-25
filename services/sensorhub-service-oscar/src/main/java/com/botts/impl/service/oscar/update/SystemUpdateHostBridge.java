/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.update;

import com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Schema-validated file-queue bridge between authenticated OSCAR Administrator
 * sessions ({@code /sensorhub/oscar/system-update/*}) and the detached host-side
 * {@code oscar-update} agent ({@code oscar-update.sh} on Ubuntu 24.04 LTS /
 * {@code oscar-update.ps1} on Windows 11) without exposing {@code docker.sock}
 * or elevated host privileges inside the unprivileged {@code oscar} container.
 */
public final class SystemUpdateHostBridge {

    public static final String PROP_CONTROL_DIR = "oscar.update.controlDir";
    public static final String ENV_CONTROL_DIR = "OSCAR_UPDATE_CONTROL_DIR";
    public static final String DEFAULT_IPC_ROOT = "/run/oscar-host-ipc";
    public static final String IPC_CONTROL_SUBDIR = "update-control";
    public static final String DEFAULT_CONTROL_DIR = "/var/lib/oscar/.moduledata/update-control";
    public static final String PROP_CURRENT_VERSION = "oscar.update.currentVersion";
    public static final long MAX_UPLOAD_BYTES = 2_147_483_648L; // 2 GiB
    public static final double MIN_FREE_DISK_GIB = 4.0;
    public static final int DEFAULT_WAIT_FOR_BACKUP_SECONDS = 1_800; // 30 minutes
    public static final int MAX_WAIT_FOR_BACKUP_SECONDS = 3_600;     // 60 minutes

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Pattern SHA256_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern SAFE_BUNDLE_NAME = Pattern.compile("^[A-Za-z0-9._-]+\\.zip$");
    private static final Pattern ENV_VERSION_LINE = Pattern.compile(
            "^OSCAR_VERSION=([0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z.-]+)?)\\s*$");
    private static final Pattern CHANGELOG_HEADING = Pattern.compile(
            "^##\\s+([0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z.-]+)?)\\b");

    private final Path controlDir;
    private final Path stagedDir;
    private final Logger log;

    public SystemUpdateHostBridge(Logger log) {
        this(resolveDefaultControlDir(), log);
    }

    public SystemUpdateHostBridge(Path controlDir, Logger log) {
        this.controlDir = controlDir.toAbsolutePath().normalize();
        this.stagedDir = this.controlDir.resolve("staged");
        this.log = log;
    }

    private static Path resolveDefaultControlDir() {
        return resolveControlDir(
                System.getProperty(PROP_CONTROL_DIR),
                System.getenv(ENV_CONTROL_DIR),
                Paths.get(DEFAULT_IPC_ROOT),
                Paths.get(DEFAULT_CONTROL_DIR));
    }

    public static Path resolveControlDir(
            String propOverride,
            String envOverride,
            Path ipcRoot,
            Path legacyFallback) {
        if (propOverride != null && !propOverride.isBlank()) {
            return Paths.get(propOverride.trim());
        }
        if (envOverride != null && !envOverride.isBlank()) {
            return Paths.get(envOverride.trim());
        }
        if (ipcRoot != null) {
            Path ipcCandidate = ipcRoot.resolve(IPC_CONTROL_SUBDIR);
            if (Files.isDirectory(ipcRoot, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(ipcRoot)
                    && Files.isDirectory(ipcCandidate, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(ipcCandidate)) {
                return ipcCandidate;
            }
        }
        return legacyFallback;
    }

    private static void writeUtf8Atomically(Path target, String content, String tempSuffix) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp." + tempSuffix);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try {
            try (FileChannel channel = FileChannel.open(
                    tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buf = ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) {
                    channel.write(buf);
                }
                channel.force(true);
            }
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public Path getControlDir() {
        return controlDir;
    }

    public Path getStagedDir() {
        return stagedDir;
    }

    public String resolveCurrentVersion() {
        String prop = System.getProperty(PROP_CURRENT_VERSION);
        if (prop != null && !prop.isBlank()) {
            return prop.trim();
        }
        String envVer = System.getenv("OSCAR_VERSION");
        if (envVer != null && !envVer.isBlank() && !"local".equalsIgnoreCase(envVer.trim())) {
            return envVer.trim();
        }
        for (String candidate : new String[]{"/opt/oscar/changelog.md", "changelog.md"}) {
            Path p = Paths.get(candidate);
            if (Files.isRegularFile(p)) {
                try (BufferedReader br = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        Matcher m = CHANGELOG_HEADING.matcher(line.trim());
                        if (m.find()) {
                            return m.group(1);
                        }
                    }
                } catch (IOException ignored) {
                }
            }
        }
        return "4.0.0";
    }

    public String getReleaseChannel() {
        Path channelFile = controlDir.resolve("channel.json");
        if (Files.isRegularFile(channelFile)) {
            try {
                String raw = Files.readString(channelFile, StandardCharsets.UTF_8);
                JsonElement parsed = JsonParser.parseString(raw);
                if (parsed != null && parsed.isJsonObject()) {
                    String val = optString(parsed.getAsJsonObject(), "channel");
                    if (!val.isBlank()) {
                        return SystemUpdateReleaseChecker.normalizeChannel(val);
                    }
                }
            } catch (Exception e) {
                if (log != null) {
                    log.warn("Failed reading system-update channel.json: {}", e.getMessage());
                }
            }
        }
        String envChannel = System.getenv("OSCAR_UPDATE_CHANNEL");
        if (envChannel != null && !envChannel.isBlank()) {
            return SystemUpdateReleaseChecker.normalizeChannel(envChannel);
        }
        return SystemUpdateReleaseChecker.CHANNEL_STABLE;
    }

    public synchronized String setReleaseChannel(String requestedChannel, String username) throws IOException {
        assertOperationalUpgradeAllowed();
        if (requestedChannel == null || requestedChannel.isBlank()) {
            throw new IllegalArgumentException("A release channel ('stable' or 'dev') is required.");
        }
        String trimmed = requestedChannel.trim().toLowerCase(Locale.ROOT);
        if (!SystemUpdateReleaseChecker.CHANNEL_STABLE.equals(trimmed)
                && !SystemUpdateReleaseChecker.CHANNEL_DEV.equals(trimmed)) {
            throw new IllegalArgumentException(
                    "Unsupported release channel '" + requestedChannel + "' (expected 'stable' or 'dev').");
        }
        Files.createDirectories(controlDir);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("channel", trimmed);
        payload.put("updatedAt", Instant.now().toString());
        payload.put("updatedBy", (username == null || username.isBlank()) ? "admin" : username);
        Path target = controlDir.resolve("channel.json");
        writeUtf8Atomically(target, GSON.toJson(payload) + "\n", UUID.randomUUID().toString());
        return trimmed;
    }

    public boolean isGuiUpdateEnabledByEnv() {
        String prop = System.getProperty("oscar.update.guiEnabled");
        if (prop != null && !prop.isBlank()) {
            return !"false".equalsIgnoreCase(prop.trim()) && !"disabled".equalsIgnoreCase(prop.trim());
        }
        String env = System.getenv("OSCAR_GUI_UPDATE");
        if (env != null && !env.isBlank()) {
            return !"false".equalsIgnoreCase(env.trim()) && !"disabled".equalsIgnoreCase(env.trim());
        }
        return true;
    }

    public JsonObject readStatus(JsonObject cachedLatestRelease) {
        String currentVersion = resolveCurrentVersion();
        boolean sandboxMode = TrainingSandboxEnvironment.isSandboxMode();
        boolean envEnabled = isGuiUpdateEnabledByEnv();

        JsonObject obj = readRawStatusFile();
        if (obj == null) {
            obj = new JsonObject();
            obj.addProperty("agentActive", false);
            obj.addProperty("state", "IDLE");
            obj.addProperty("stage", "IDLE");
            obj.addProperty("progressPercent", 0);
        } else if (!obj.has("agentActive")) {
            obj.addProperty("agentActive", true);
        }

        boolean hostBridgeEnabled = !obj.has("guiUpdateEnabled") || optBoolean(obj, "guiUpdateEnabled", true);
        String releaseChannel = getReleaseChannel();
        obj.addProperty("currentVersion", currentVersion);
        obj.addProperty("releaseChannel", releaseChannel);
        obj.addProperty("sandboxMode", sandboxMode);
        obj.addProperty("guiUpdateEnabled", envEnabled && hostBridgeEnabled && !sandboxMode);
        obj.addProperty("requiresGitHubLogin", false);
        if (!obj.has("availableDiskGib")) {
            obj.addProperty("availableDiskGib", probeAvailableDiskGib());
        }
        appendCliInstructions(obj, releaseChannel);

        JsonObject staged = describeLatestStagedBundle();
        if (staged != null) {
            obj.add("stagedBundle", staged);
        }
        if (cachedLatestRelease != null) {
            obj.add("latestRelease", cachedLatestRelease);
        }
        return obj;
    }

    private JsonObject readRawStatusFile() {
        Path statusFile = controlDir.resolve("status.json");
        if (!Files.isRegularFile(statusFile)) {
            return null;
        }
        try {
            String raw = Files.readString(statusFile, StandardCharsets.UTF_8);
            JsonElement parsed = JsonParser.parseString(raw);
            if (parsed != null && parsed.isJsonObject()) {
                return parsed.getAsJsonObject();
            }
        } catch (Exception e) {
            if (log != null) {
                log.warn("Failed reading system-update status.json: {}", e.getMessage());
            }
        }
        return null;
    }

    private double probeAvailableDiskGib() {
        try {
            Path existing = Files.exists(controlDir) ? controlDir : Paths.get("/").toAbsolutePath();
            while (existing != null && !Files.exists(existing)) {
                existing = existing.getParent();
            }
            if (existing != null) {
                FileStore store = Files.getFileStore(existing);
                double gib = store.getUsableSpace() / (1024.0 * 1024.0 * 1024.0);
                return Math.round(gib * 10.0) / 10.0;
            }
        } catch (Exception ignored) {
        }
        return 32.0;
    }

    private JsonObject describeLatestStagedBundle() {
        if (!Files.isDirectory(stagedDir)) {
            return null;
        }
        try (var stream = Files.list(stagedDir)) {
            Path newest = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".zip"))
                    .max((a, b) -> {
                        try {
                            return Files.getLastModifiedTime(a).compareTo(Files.getLastModifiedTime(b));
                        } catch (IOException e) {
                            return 0;
                        }
                    })
                    .orElse(null);
            if (newest == null) {
                return null;
            }
            JsonObject info = new JsonObject();
            String fileName = newest.getFileName().toString();
            info.addProperty("fileName", fileName);
            info.addProperty("sizeBytes", Files.size(newest));
            info.addProperty("stagedAt", Files.getLastModifiedTime(newest).toInstant().toString());
            Path shaFile = stagedDir.resolve(fileName + ".sha256");
            if (Files.isRegularFile(shaFile)) {
                String shaRaw = Files.readString(shaFile, StandardCharsets.UTF_8).trim();
                if (shaRaw.length() >= 64) {
                    info.addProperty("sha256", shaRaw.substring(0, 64).toLowerCase(Locale.ROOT));
                }
            }
            Path metaFile = stagedDir.resolve(fileName + ".version");
            if (Files.isRegularFile(metaFile)) {
                String ver = Files.readString(metaFile, StandardCharsets.UTF_8).trim();
                if (!ver.isBlank()) {
                    info.addProperty("version", ver);
                }
            }
            return info;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static void appendCliInstructions(JsonObject obj, String releaseChannel) {
        String channelSuffix = SystemUpdateReleaseChecker.CHANNEL_DEV.equals(releaseChannel) ? " --channel dev" : "";
        obj.addProperty("linuxCheckCommand", "sudo bash oscar.sh update check" + channelSuffix);
        obj.addProperty("linuxUpgradeCommand", "sudo bash oscar.sh update apply" + channelSuffix);
        obj.addProperty("linuxEnableBridgeCommand", "sudo bash oscar.sh update enable-ui-bridge");
        obj.addProperty("windowsCheckCommand", ".\\oscar.bat update check" + channelSuffix);
        obj.addProperty("windowsUpgradeCommand", ".\\oscar.bat update apply" + channelSuffix);
        obj.addProperty("windowsEnableBridgeCommand", ".\\oscar.bat update enable-ui-bridge");
    }

    public synchronized JsonObject queueGitHubUpgrade(
            String targetVersion,
            String expectedSha256,
            boolean createBackupFirst,
            String username) throws IOException {
        return queueGitHubUpgrade(
                targetVersion,
                expectedSha256,
                createBackupFirst,
                DEFAULT_WAIT_FOR_BACKUP_SECONDS,
                username);
    }

    public synchronized JsonObject queueGitHubUpgrade(
            String targetVersion,
            String expectedSha256,
            boolean createBackupFirst,
            int waitForBackupSeconds,
            String username) throws IOException {
        assertOperationalUpgradeAllowed();
        validateWaitForBackupSeconds(waitForBackupSeconds);
        if (targetVersion == null || !SystemUpdateReleaseChecker.isValidSemVer(targetVersion.trim())) {
            throw new IllegalArgumentException("A valid semantic version (for example 4.0.1) is required.");
        }
        String cleanVer = targetVersion.trim();
        if (!SystemUpdateReleaseChecker.isInPlaceCompatible40Plus(cleanVer)) {
            throw new IllegalArgumentException(
                    "In-place GUI upgrade supports OSCAR 4.0.0 and newer releases only (received " + cleanVer + ").");
        }
        String cleanSha = expectedSha256 == null ? "" : expectedSha256.trim().toLowerCase(Locale.ROOT);
        if (!cleanSha.isEmpty() && !SHA256_PATTERN.matcher(cleanSha).matches()) {
            throw new IllegalArgumentException("expectedSha256 must be a 64-character hexadecimal SHA-256 digest.");
        }

        JsonObject currentStatus = readStatus(null);
        assertNoActiveUpgradeRunning(currentStatus);
        assertDiskSpaceSufficient(currentStatus);
        if (!optBoolean(currentStatus, "agentActive", false)) {
            throw new IllegalStateException(
                    "Host System Update agent is not active yet on this server. "
                            + "Run `sudo bash oscar.sh update apply` (Ubuntu) or `.\\oscar.bat update apply` (Windows), "
                            + "or enable 1-click GUI updates once with `sudo bash oscar.sh update enable-ui-bridge`.");
        }

        Map<String, Object> req = new LinkedHashMap<>();
        String requestId = UUID.randomUUID().toString();
        req.put("requestId", requestId);
        req.put("requestedAt", Instant.now().toString());
        req.put("requestedBy", (username == null || username.isBlank()) ? "admin" : username);
        req.put("action", "upgrade-github");
        req.put("targetVersion", cleanVer);
        req.put("expectedSha256", cleanSha);
        req.put("createBackupFirst", createBackupFirst);
        req.put("waitForBackupSeconds", waitForBackupSeconds);

        return writeRequestAndAwaitPickup(req, requestId, cleanVer);
    }

    public synchronized JsonObject stageUploadedBundleAndMaybeApply(
            InputStream bodyStream,
            String rawFileName,
            String expectedSha256Header,
            boolean createBackupFirst,
            boolean applyImmediately,
            String username) throws IOException {
        return stageUploadedBundleAndMaybeApply(
                bodyStream,
                rawFileName,
                expectedSha256Header,
                createBackupFirst,
                applyImmediately,
                DEFAULT_WAIT_FOR_BACKUP_SECONDS,
                username);
    }

    public synchronized JsonObject stageUploadedBundleAndMaybeApply(
            InputStream bodyStream,
            String rawFileName,
            String expectedSha256Header,
            boolean createBackupFirst,
            boolean applyImmediately,
            int waitForBackupSeconds,
            String username) throws IOException {
        assertOperationalUpgradeAllowed();
        validateWaitForBackupSeconds(waitForBackupSeconds);
        if (bodyStream == null) {
            throw new IllegalArgumentException("Release .zip upload stream is empty.");
        }
        String cleanExpectedSha = expectedSha256Header == null
                ? ""
                : expectedSha256Header.trim().toLowerCase(Locale.ROOT);
        if (!cleanExpectedSha.isEmpty() && !SHA256_PATTERN.matcher(cleanExpectedSha).matches()) {
            throw new IllegalArgumentException("X-Oscar-Expected-Sha256 must be a 64-character hex SHA-256 digest.");
        }

        JsonObject currentStatus = readStatus(null);
        assertNoActiveUpgradeRunning(currentStatus);
        assertDiskSpaceSufficient(currentStatus);

        Files.createDirectories(stagedDir);
        String uploadId = UUID.randomUUID().toString();
        Path partPath = stagedDir.resolve("upload-" + uploadId + ".zip.part");

        long totalBytes = 0L;
        String computedSha256;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65_536];
            try (OutputStream out = Files.newOutputStream(partPath)) {
                int r;
                while ((r = bodyStream.read(buf)) != -1) {
                    totalBytes += r;
                    if (totalBytes > MAX_UPLOAD_BYTES) {
                        throw new IllegalArgumentException("Uploaded bundle exceeds the 2 GiB release archive limit.");
                    }
                    md.update(buf, 0, r);
                    out.write(buf, 0, r);
                }
            }
            if (totalBytes < 128L) {
                throw new IllegalArgumentException("Uploaded file is too small to be a valid OSCAR release .zip archive.");
            }
            computedSha256 = HexFormat.of().formatHex(md.digest());
            if (!cleanExpectedSha.isEmpty() && !cleanExpectedSha.equals(computedSha256)) {
                throw new IllegalArgumentException(
                        "SHA-256 checksum mismatch on uploaded bundle (expected "
                                + cleanExpectedSha + ", computed " + computedSha256 + ").");
            }

            ValidatedZipMeta zipMeta = inspectAndValidateReleaseZip(partPath);
            String finalName = sanitizeBundleFileName(rawFileName, zipMeta.version);
            Path finalZip = resolveConfinedChild(stagedDir, finalName);
            Path shaPath = resolveConfinedChild(stagedDir, finalName + ".sha256");
            Path versionPath = resolveConfinedChild(stagedDir, finalName + ".version");

            // Remove older staged zips to avoid accumulating disk usage across upgrades.
            try (var existing = Files.list(stagedDir)) {
                for (Path p : existing.toList()) {
                    String fn = p.getFileName().toString();
                    if (!p.equals(partPath) && (fn.endsWith(".zip") || fn.endsWith(".sha256") || fn.endsWith(".version"))) {
                        Files.deleteIfExists(p);
                    }
                }
            }

            Files.move(partPath, finalZip, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            Files.writeString(
                    shaPath,
                    computedSha256 + " *" + finalName + "\n",
                    StandardCharsets.UTF_8);
            Files.writeString(
                    versionPath,
                    zipMeta.version + "\n",
                    StandardCharsets.UTF_8);

            if (applyImmediately && optBoolean(currentStatus, "agentActive", false)) {
                Map<String, Object> req = new LinkedHashMap<>();
                String requestId = UUID.randomUUID().toString();
                req.put("requestId", requestId);
                req.put("requestedAt", Instant.now().toString());
                req.put("requestedBy", (username == null || username.isBlank()) ? "admin" : username);
                req.put("action", "upgrade-staged");
                req.put("bundleFileName", finalName);
                req.put("targetVersion", zipMeta.version);
                req.put("expectedSha256", computedSha256);
                req.put("createBackupFirst", createBackupFirst);
                req.put("waitForBackupSeconds", waitForBackupSeconds);
                return writeRequestAndAwaitPickup(req, requestId, zipMeta.version);
            }

            JsonObject stagedResp = readStatus(null);
            stagedResp.addProperty("stagedOnly", true);
            stagedResp.addProperty("stagedVersion", zipMeta.version);
            stagedResp.addProperty("stagedSha256", computedSha256);
            stagedResp.addProperty("stagedFileName", finalName);
            return stagedResp;
        } catch (NoSuchAlgorithmException nsae) {
            throw new IOException("SHA-256 unavailable in JVM", nsae);
        } finally {
            Files.deleteIfExists(partPath);
        }
    }

    private record ValidatedZipMeta(String rootPrefix, String version) {
    }

    static ValidatedZipMeta inspectAndValidateReleaseZip(Path zipPath) throws IOException {
        String topRoot = null;
        boolean hasSetupSh = false;
        boolean hasComposeYaml = false;
        String envVersion = null;

        try (ZipFile zf = new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName().replace('\\', '/');
                if (name.isBlank() || name.startsWith("/") || name.contains("../") || name.equals("..")) {
                    throw new IllegalArgumentException("Rejected unsafe path inside release archive: " + name);
                }
                int slash = name.indexOf('/');
                if (slash <= 0) {
                    throw new IllegalArgumentException(
                            "OSCAR release archive must expand inside a single top-level oscar-<version>/ directory.");
                }
                String prefix = name.substring(0, slash);
                if (topRoot == null) {
                    topRoot = prefix;
                } else if (!topRoot.equals(prefix)) {
                    throw new IllegalArgumentException(
                            "OSCAR release archive contains multiple top-level directories (" + topRoot + " vs " + prefix + ").");
                }
                String rel = name.substring(slash + 1);
                if ("oscar-setup.sh".equals(rel)) {
                    hasSetupSh = true;
                } else if ("compose.yaml".equals(rel)) {
                    hasComposeYaml = true;
                } else if (".env.example".equals(rel) && !entry.isDirectory() && entry.getSize() < 65_536) {
                    try (InputStream in = zf.getInputStream(entry)) {
                        String envText = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        for (String line : envText.split("\\R")) {
                            Matcher m = ENV_VERSION_LINE.matcher(line.trim());
                            if (m.matches()) {
                                envVersion = m.group(1);
                                break;
                            }
                        }
                    }
                }
            }
        } catch (IllegalArgumentException iae) {
            throw iae;
        } catch (Exception e) {
            throw new IllegalArgumentException("Uploaded file is not a valid OSCAR release .zip archive: " + e.getMessage());
        }

        if (topRoot == null || !topRoot.startsWith("oscar-") || !hasSetupSh || !hasComposeYaml || envVersion == null) {
            throw new IllegalArgumentException(
                    "Uploaded .zip is missing required OSCAR release layout (oscar-<version>/.env.example, compose.yaml, oscar-setup.sh).");
        }
        if (!SystemUpdateReleaseChecker.isInPlaceCompatible40Plus(envVersion)) {
            throw new IllegalArgumentException(
                    "Uploaded bundle version " + envVersion + " is older than 4.0.0 and cannot be applied via in-place GUI update.");
        }
        return new ValidatedZipMeta(topRoot, envVersion);
    }

    private static String sanitizeBundleFileName(String rawFileName, String detectedVersion) {
        if (rawFileName != null && !rawFileName.isBlank()) {
            try {
                Path p = Paths.get(rawFileName.trim()).getFileName();
                if (p != null) {
                    String base = p.toString();
                    if (!base.contains("..") && SAFE_BUNDLE_NAME.matcher(base).matches() && base.startsWith("oscar-")) {
                        return base;
                    }
                }
            } catch (java.nio.file.InvalidPathException ignored) {
                // Fall back to canonical version-derived archive filename.
            }
        }
        return "oscar-" + detectedVersion + ".zip";
    }

    private static Path resolveConfinedChild(Path root, String fileName) throws IOException {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path resolved = normalizedRoot.resolve(fileName).normalize();
        if (!resolved.startsWith(normalizedRoot) || !normalizedRoot.equals(resolved.getParent())) {
            throw new IOException("Rejected unsafe staged bundle filename: " + fileName);
        }
        return resolved;
    }

    private void assertOperationalUpgradeAllowed() {
        if (TrainingSandboxEnvironment.isSandboxMode()) {
            throw new IllegalStateException(
                    "System Update operates on the primary operational OSCAR portal (:443), not inside the disposable :8444 Training Sandbox.");
        }
        if (!isGuiUpdateEnabledByEnv()) {
            throw new SecurityException(
                    "GUI System Update is disabled by host configuration (OSCAR_GUI_UPDATE=disabled).");
        }
    }

    private static void validateWaitForBackupSeconds(int waitForBackupSeconds) {
        if (waitForBackupSeconds < 0 || waitForBackupSeconds > MAX_WAIT_FOR_BACKUP_SECONDS) {
            throw new IllegalArgumentException(
                    "waitForBackupSeconds must be between 0 and " + MAX_WAIT_FOR_BACKUP_SECONDS + " seconds.");
        }
    }

    /**
     * Requests cancellation of a queued or waiting-for-backup system upgrade before
     * any container stop or destructive upgrade work begins.
     */
    public synchronized JsonObject requestCancelWait(String username) throws IOException {
        assertOperationalUpgradeAllowed();
        if (Files.isSymbolicLink(controlDir)) {
            throw new SecurityException("Refusing to write into symlinked system-update control directory.");
        }
        JsonObject status = readStatus(null);
        String state = optString(status, "state").toUpperCase(Locale.ROOT);
        boolean cancellable = optBoolean(status, "cancellable", false);
        Path pendingRequestFile = controlDir.resolve("request.json");
        boolean hasPendingRequestFile = Files.isRegularFile(pendingRequestFile, LinkOption.NOFOLLOW_LINKS);

        if ("RUNNING".equals(state)) {
            throw new IllegalStateException(
                    "System update is already past backup wait and actively applying ("
                            + optString(status, "stage") + "); cancellation is no longer safe.");
        }
        boolean canCancel = "WAITING_FOR_BACKUP".equals(state)
                || "QUEUED".equals(state)
                || cancellable
                || hasPendingRequestFile;
        if (!canCancel) {
            throw new IllegalStateException("No queued or waiting system update is active to cancel.");
        }

        String requestId = "";
        if (status.has("activeJob") && status.get("activeJob").isJsonObject()) {
            requestId = optString(status.getAsJsonObject("activeJob"), "requestId");
        }
        if (requestId.isBlank() && hasPendingRequestFile) {
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(pendingRequestFile, StandardCharsets.UTF_8));
                if (parsed != null && parsed.isJsonObject()) {
                    requestId = optString(parsed.getAsJsonObject(), "requestId");
                }
            } catch (Exception ignored) {
            }
        }
        if (requestId.isBlank()) {
            requestId = "active";
        }

        String requestedBy = (username == null || username.isBlank()) ? "admin" : username.trim();
        String requestedAt = Instant.now().toString();
        Files.createDirectories(controlDir);
        Path cancelFile = controlDir.resolve("cancel-wait.json");
        if (Files.isSymbolicLink(cancelFile)) {
            throw new SecurityException("Refusing to overwrite symlinked cancel-wait sentinel.");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requestId", requestId);
        payload.put("requestedAt", requestedAt);
        payload.put("requestedBy", requestedBy);
        writeUtf8Atomically(cancelFile, GSON.toJson(payload) + "\n", UUID.randomUUID().toString());

        if (log != null) {
            log.info("Administrator '{}' requested cancel-wait for system update request {}", requestedBy, requestId);
        }

        JsonObject out = new JsonObject();
        out.addProperty("cancelRequested", true);
        out.addProperty("requestId", requestId);
        out.addProperty("requestedAt", requestedAt);
        out.addProperty("requestedBy", requestedBy);
        out.addProperty("state", state.isBlank() ? "QUEUED" : state);
        return out;
    }

    private static void assertNoActiveUpgradeRunning(JsonObject status) {
        String state = optString(status, "state").toUpperCase(Locale.ROOT);
        if ("RUNNING".equals(state) || "QUEUED".equals(state) || "WAITING_FOR_BACKUP".equals(state)) {
            throw new IllegalStateException("A system update is already in progress (" + optString(status, "stage") + ").");
        }
    }

    private static void assertDiskSpaceSufficient(JsonObject status) {
        double gib = MIN_FREE_DISK_GIB;
        if (status != null && status.has("availableDiskGib") && status.get("availableDiskGib").isJsonPrimitive()) {
            try {
                gib = status.get("availableDiskGib").getAsDouble();
            } catch (Exception ignored) {
            }
        }
        if (gib < MIN_FREE_DISK_GIB) {
            throw new IllegalStateException(String.format(
                    Locale.ROOT,
                    "Insufficient free disk space for safe system update (%.1f GiB available; at least %.1f GiB required).",
                    gib,
                    MIN_FREE_DISK_GIB));
        }
    }

    private JsonObject writeRequestAndAwaitPickup(Map<String, Object> req, String requestId, String targetVersion)
            throws IOException {
        Files.createDirectories(controlDir);
        // Clear any leftover cancel-wait sentinel from a previous cancelled wait before queuing a fresh request.
        Path staleCancel = controlDir.resolve("cancel-wait.json");
        if (!Files.isSymbolicLink(staleCancel)) {
            Files.deleteIfExists(staleCancel);
        }
        Path target = controlDir.resolve("request.json");
        writeUtf8Atomically(target, GSON.toJson(req), requestId);

        long deadline = System.currentTimeMillis() + 1_600L;
        while (System.currentTimeMillis() < deadline) {
            JsonObject latest = readStatus(null);
            if (latest.has("activeJob") && latest.get("activeJob").isJsonObject()) {
                JsonObject job = latest.getAsJsonObject("activeJob");
                if (requestId.equals(optString(job, "requestId"))) {
                    return latest;
                }
            }
            try {
                Thread.sleep(120L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        JsonObject pending = readStatus(null);
        pending.addProperty("state", "QUEUED");
        pending.addProperty("stage", "QUEUED");
        pending.addProperty("progressPercent", 5);
        pending.addProperty("cancellable", true);
        pending.addProperty("targetVersion", targetVersion);
        JsonObject job = new JsonObject();
        job.addProperty("requestId", requestId);
        job.addProperty("action", String.valueOf(req.get("action")));
        job.addProperty("state", "QUEUED");
        job.addProperty("targetVersion", targetVersion);
        job.addProperty("startedAt", Instant.now().toString());
        job.addProperty("message", "Queued for detached host System Update agent...");
        pending.add("activeJob", job);
        return pending;
    }

    private static String optString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) {
            return "";
        }
        return obj.get(key).getAsString().trim();
    }

    private static boolean optBoolean(JsonObject obj, String key, boolean def) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) {
            return def;
        }
        try {
            return obj.get(key).getAsBoolean();
        } catch (Exception ignored) {
            return def;
        }
    }
}
