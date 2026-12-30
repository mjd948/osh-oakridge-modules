package org.sensorhub.impl.security.session;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Schema-validated file-queue bridge between authenticated OSCAR Administrator
 * web sessions ({@code /session/admin/usb-backup/*}) and the host-side USB
 * backup watcher ({@code oscar-usb-backup.sh} / {@code oscar-usb-backup.ps1})
 * without exposing {@code docker.sock} or elevated Linux capabilities inside
 * the unprivileged {@code oscar} container.
 */
final class UsbBackupControlBridge {
    static final String PROP_CONTROL_DIR = "oscar.usbBackup.controlDir";
    static final String ENV_CONTROL_DIR = "OSCAR_USB_BACKUP_CONTROL_DIR";
    static final String DEFAULT_IPC_ROOT = "/run/oscar-host-ipc";
    static final String IPC_CONTROL_SUBDIR = "usb-backup-control";
    static final String DEFAULT_CONTROL_DIR = "/var/lib/oscar/.moduledata/usb-backup-control";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Set<String> ALLOWED_ACTIONS = Set.of(
            "prepare-drive", "set-mode", "sync", "eject", "attach", "verify", "refresh-status");
    private static final Set<String> ALLOWED_MODES = Set.of("continual", "occasional", "disabled");
    private static final Set<String> ALLOWED_FILESYSTEMS = Set.of("ntfs", "ext4");
    private static final Pattern LINUX_BLOCK_DEV = Pattern.compile("^/dev/(?:sd[a-z][0-9]*|nvme[0-9]+n[0-9]+(?:p[0-9]+)?)$");
    private static final Pattern WINDOWS_DRIVE = Pattern.compile("^[A-Za-z]:?$");
    private static final Pattern UUID_TOKEN = Pattern.compile("^[A-Za-z0-9-]{4,64}$");

    static final String SANDBOX_PRACTICE_BACKUP_KEY =
            "# OSCAR TRAINING SANDBOX — SIMULATED NON-OPERATIONAL RECOVERY KEY\n"
                    + "# DO NOT USE FOR PRODUCTION BACKUPS\n"
                    + "OSCAR-SANDBOX-PRACTICE-KEY-0000-0000-0000-0000\n";
    private static final String SANDBOX_DRIVE_ID = "OSCAR-SANDBOX-NVME";
    private static final String SANDBOX_MOUNT_PATH = "/srv/oscar-sandbox-nvme";

    private final Path controlDir;
    private final Logger log;
    private final Object sandboxLock = new Object();
    private boolean sandboxConfigured = true;
    private String sandboxMode = "continual";
    private int sandboxIntervalMinutes = 15;
    private String sandboxFilesystem = "ntfs";
    private String sandboxDriveState = "ATTACHED";
    private int sandboxSnapshotSeq = 1;
    private String sandboxLastSnapshotAt = Instant.now().toString();
    private JsonObject sandboxActiveJob = null;

    static boolean isSandboxMode() {
        String prop = System.getProperty("oscar.sandbox.mode");
        if (prop != null && !prop.isBlank()) {
            return "true".equalsIgnoreCase(prop.trim()) || "1".equals(prop.trim());
        }
        String env = System.getenv("OSCAR_SANDBOX_MODE");
        return env != null && ("true".equalsIgnoreCase(env.trim()) || "1".equals(env.trim()));
    }

    UsbBackupControlBridge(Path identityStoreFile, Logger log) {
        Path legacyFallback = (identityStoreFile != null && identityStoreFile.getParent() != null)
                ? identityStoreFile.getParent().resolve(IPC_CONTROL_SUBDIR)
                : Paths.get(DEFAULT_CONTROL_DIR);
        this.controlDir = resolveControlDir(
                System.getProperty(PROP_CONTROL_DIR),
                System.getenv(ENV_CONTROL_DIR),
                Paths.get(DEFAULT_IPC_ROOT),
                legacyFallback);
        this.log = log;
    }

    static Path resolveControlDir(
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

    Path getControlDir() {
        return controlDir;
    }

    JsonObject readStatus() {
        if (isSandboxMode()) {
            return readSandboxStatus();
        }
        Path statusFile = controlDir.resolve("status.json");
        if (Files.isRegularFile(statusFile)) {
            try {
                String raw = Files.readString(statusFile, StandardCharsets.UTF_8);
                JsonElement parsed = JsonParser.parseString(raw);
                if (parsed != null && parsed.isJsonObject()) {
                    JsonObject obj = parsed.getAsJsonObject();
                    if (!obj.has("agentActive")) {
                        obj.addProperty("agentActive", true);
                    }
                    return obj;
                }
            } catch (Exception e) {
                if (log != null) {
                    log.warn("Failed reading USB backup status.json: {}", e.getMessage());
                }
            }
        }
        JsonObject fallback = new JsonObject();
        fallback.addProperty("agentActive", false);
        fallback.addProperty("configured", false);
        fallback.addProperty("mode", "unconfigured");
        fallback.addProperty("intervalMinutes", 15);
        fallback.addProperty("driveState", "UNCONFIGURED");
        fallback.addProperty("backupKeyPresent", false);
        fallback.add("candidateDrives", new com.google.gson.JsonArray());
        return fallback;
    }

    synchronized JsonObject submitAction(JsonObject body, String adminUsername) throws IOException {
        if (isSandboxMode()) {
            return submitSandboxAction(body, adminUsername);
        }
        if (body == null) {
            throw new IllegalArgumentException("Request body is required.");
        }
        String action = optString(body, "action").toLowerCase(Locale.ROOT);
        if (!ALLOWED_ACTIONS.contains(action)) {
            throw new IllegalArgumentException("Unsupported USB backup action: " + action);
        }

        JsonObject currentStatus = readStatus();
        if (currentStatus.has("activeJob") && currentStatus.get("activeJob").isJsonObject()) {
            JsonObject activeJob = currentStatus.getAsJsonObject("activeJob");
            String state = optString(activeJob, "state");
            if ("RUNNING".equalsIgnoreCase(state) && !"refresh-status".equals(action)) {
                throw new IllegalArgumentException(
                        "Another USB backup operation (" + optString(activeJob, "action") + ") is currently running.");
            }
        }

        Map<String, Object> req = new LinkedHashMap<>();
        String requestId = UUID.randomUUID().toString();
        req.put("requestId", requestId);
        req.put("requestedAt", Instant.now().toString());
        req.put("requestedBy", adminUsername == null ? "admin" : adminUsername);
        req.put("action", action);

        switch (action) {
            case "prepare-drive" -> {
                String device = optString(body, "device");
                String adoptUuid = optString(body, "adoptUuid");
                boolean noFormat = optBoolean(body, "noFormat", false);
                String confirm = optString(body, "confirm");
                String fs = optString(body, "filesystem").isEmpty()
                        ? "ntfs"
                        : optString(body, "filesystem").toLowerCase(Locale.ROOT);
                String mode = optString(body, "mode").isEmpty()
                        ? "continual"
                        : optString(body, "mode").toLowerCase(Locale.ROOT);
                int interval = optInt(body, "intervalMinutes", 15);

                if (device.isEmpty() && adoptUuid.isEmpty()) {
                    throw new IllegalArgumentException("Select a candidate external USB drive to initialize.");
                }
                if (!device.isEmpty()
                        && !LINUX_BLOCK_DEV.matcher(device).matches()
                        && !WINDOWS_DRIVE.matcher(device).matches()) {
                    throw new IllegalArgumentException("Invalid USB device identifier: " + device);
                }
                if (!adoptUuid.isEmpty() && !UUID_TOKEN.matcher(adoptUuid).matches()) {
                    throw new IllegalArgumentException("Invalid filesystem UUID.");
                }
                if (!noFormat && adoptUuid.isEmpty() && !"FORMAT".equals(confirm)) {
                    throw new IllegalArgumentException("Type FORMAT to confirm erasing and formatting the selected USB drive.");
                }
                if (!ALLOWED_FILESYSTEMS.contains(fs)) {
                    throw new IllegalArgumentException("Filesystem must be ntfs or ext4.");
                }
                if (!"continual".equals(mode) && !"occasional".equals(mode)) {
                    throw new IllegalArgumentException("Initial mode must be continual or occasional.");
                }
                if (interval < 5 || interval > 1440) {
                    throw new IllegalArgumentException("Interval minutes must be between 5 and 1440.");
                }
                req.put("device", device);
                req.put("adoptUuid", adoptUuid);
                req.put("noFormat", noFormat);
                req.put("confirm", confirm);
                req.put("filesystem", fs);
                req.put("mode", mode);
                req.put("intervalMinutes", interval);
            }
            case "set-mode" -> {
                String mode = optString(body, "mode").toLowerCase(Locale.ROOT);
                int interval = optInt(body, "intervalMinutes", 15);
                if (!ALLOWED_MODES.contains(mode)) {
                    throw new IllegalArgumentException("Mode must be continual, occasional, or disabled.");
                }
                if (interval < 5 || interval > 1440) {
                    throw new IllegalArgumentException("Interval minutes must be between 5 and 1440.");
                }
                req.put("mode", mode);
                req.put("intervalMinutes", interval);
            }
            case "sync" -> req.put("quiesce", optBoolean(body, "quiesce", false));
            case "eject" -> req.put("noSync", optBoolean(body, "noSync", false));
            case "verify" -> req.put("deep", optBoolean(body, "deep", false));
            case "attach", "refresh-status" -> {
                // No extra parameters needed
            }
        }

        writeRequestAtomically(req);

        // Wait briefly so fast actions (set-mode, refresh-status, or job transition to RUNNING)
        // immediately return fresh status to the browser UI.
        long waitMillis = ("set-mode".equals(action) || "refresh-status".equals(action)) ? 2500L : 900L;
        long deadline = System.currentTimeMillis() + waitMillis;
        while (System.currentTimeMillis() < deadline) {
            JsonObject latest = readStatus();
            if (latest.has("activeJob") && latest.get("activeJob").isJsonObject()) {
                JsonObject job = latest.getAsJsonObject("activeJob");
                if (requestId.equals(optString(job, "requestId"))) {
                    String st = optString(job, "state");
                    if (!"RUNNING".equalsIgnoreCase(st) || waitMillis <= 900L) {
                        return latest;
                    }
                }
            }
            try {
                Thread.sleep(120L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        JsonObject pending = readStatus();
        if (!pending.has("activeJob")
                || !pending.get("activeJob").isJsonObject()
                || !requestId.equals(optString(pending.getAsJsonObject("activeJob"), "requestId"))) {
            JsonObject job = new JsonObject();
            job.addProperty("requestId", requestId);
            job.addProperty("action", action);
            job.addProperty("state", "QUEUED");
            job.addProperty("startedAt", Instant.now().toString());
            job.addProperty("message", "Queued for host USB backup agent...");
            pending.add("activeJob", job);
        }
        return pending;
    }

    synchronized String exportBackupKey(String adminUsername) throws IOException {
        if (isSandboxMode()) {
            return SANDBOX_PRACTICE_BACKUP_KEY;
        }
        String requestId = UUID.randomUUID().toString();
        Path escrowFile = controlDir.resolve("escrow-" + requestId + ".key");
        Files.deleteIfExists(escrowFile);

        Map<String, Object> req = new LinkedHashMap<>();
        req.put("requestId", requestId);
        req.put("requestedAt", Instant.now().toString());
        req.put("requestedBy", adminUsername == null ? "admin" : adminUsername);
        req.put("action", "export-backup-key");
        writeRequestAtomically(req);

        long deadline = System.currentTimeMillis() + 8_000L;
        try {
            while (System.currentTimeMillis() < deadline) {
                if (Files.isRegularFile(escrowFile)) {
                    String keyMaterial = Files.readString(escrowFile, StandardCharsets.UTF_8);
                    Files.deleteIfExists(escrowFile);
                    if (keyMaterial != null && !keyMaterial.isBlank()) {
                        return keyMaterial;
                    }
                }
                try {
                    Thread.sleep(100L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } finally {
            try {
                Files.deleteIfExists(escrowFile);
            } catch (IOException ignored) {
            }
        }
        throw new IllegalStateException(
                "Host USB backup agent did not supply backup-key.txt within 8 seconds. Confirm the host agent is active.");
    }

    private JsonObject readSandboxStatus() {
        synchronized (sandboxLock) {
            boolean attached = "ATTACHED".equals(sandboxDriveState);
            JsonObject status = new JsonObject();
            status.addProperty("agentActive", true);
            status.addProperty("sandboxSimulated", true);
            status.addProperty("hostPlatform", "linux");
            status.addProperty("updatedAt", Instant.now().toString());
            status.addProperty("configured", sandboxConfigured);
            status.addProperty("mode", sandboxMode);
            status.addProperty("intervalMinutes", sandboxIntervalMinutes);
            status.addProperty("mountPath", attached ? SANDBOX_MOUNT_PATH : "");
            status.addProperty("filesystem", sandboxFilesystem);
            status.addProperty("fsUuid", SANDBOX_DRIVE_ID);
            status.addProperty("driveLabel", SANDBOX_DRIVE_ID);
            status.addProperty("timerActive", "continual".equals(sandboxMode));
            status.addProperty("driveState", sandboxDriveState);
            status.addProperty("backupKeyPresent", true);
            status.addProperty("driveTotalBytes", 2_000_398_934_016L);
            status.addProperty("driveFreeBytes", 1_864_000_000_000L);
            status.addProperty("backupUsedBytes", 136_398_934_016L);

            JsonObject snapshot = new JsonObject();
            snapshot.addProperty("snapshotId", "sandbox-snap-" + sandboxSnapshotSeq);
            snapshot.addProperty("oscarVersion", "4.6.5");
            snapshot.addProperty("backupMode", sandboxMode);
            snapshot.addProperty("createdAt", sandboxLastSnapshotAt);
            snapshot.addProperty("postgresLsn", "0/1A00000" + (sandboxSnapshotSeq % 10));
            snapshot.addProperty("archivePackCount", 12 + sandboxSnapshotSeq);
            snapshot.addProperty("statePackCount", 4);
            snapshot.addProperty("immutableStateFileCount", 64);
            status.add("latestSnapshot", snapshot);

            JsonObject carrier = new JsonObject();
            carrier.addProperty("device", "/dev/nvme0n1");
            carrier.addProperty("partition", "/dev/nvme0n1p1");
            carrier.addProperty("model", "OSCAR Virtual USB NVMe (Training Sandbox)");
            carrier.addProperty("transport", "usb");
            carrier.addProperty("sizeBytes", 2_000_398_934_016L);
            carrier.addProperty("sizeHuman", "2.0 TB");
            carrier.addProperty("fstype", sandboxFilesystem);
            carrier.addProperty("label", SANDBOX_DRIVE_ID);
            carrier.addProperty("uuid", SANDBOX_DRIVE_ID);
            carrier.addProperty("mountpoint", attached ? SANDBOX_MOUNT_PATH : "");
            carrier.addProperty("isConfiguredCarrier", true);
            JsonArray drives = new JsonArray();
            drives.add(carrier);
            status.add("candidateDrives", drives);

            if (sandboxActiveJob != null) {
                status.add("activeJob", sandboxActiveJob.deepCopy());
            }
            return status;
        }
    }

    private JsonObject submitSandboxAction(JsonObject body, String adminUsername) {
        if (body == null) {
            throw new IllegalArgumentException("Request body is required.");
        }
        String rawAction = optString(body, "action").toLowerCase(Locale.ROOT);
        String action = switch (rawAction) {
            case "backup-now" -> "sync";
            case "reconnect" -> "attach";
            case "mode" -> "set-mode";
            default -> rawAction;
        };
        if (!ALLOWED_ACTIONS.contains(action)) {
            throw new IllegalArgumentException("Unsupported USB backup action: " + rawAction);
        }

        String nowIso = Instant.now().toString();
        String actor = (adminUsername == null || adminUsername.isBlank()) ? "admin" : adminUsername;
        String message;
        synchronized (sandboxLock) {
            switch (action) {
                case "eject" -> {
                    sandboxDriveState = "SAFE_TO_UNPLUG";
                    message = "SAFE TO UNPLUG: Simulated USB NVMe (" + SANDBOX_DRIVE_ID
                            + ") has been flushed and cleanly unmounted (in-memory sandbox simulation).";
                }
                case "attach" -> {
                    sandboxDriveState = "ATTACHED";
                    sandboxSnapshotSeq++;
                    sandboxLastSnapshotAt = nowIso;
                    message = "Reconnected simulated USB NVMe (" + SANDBOX_DRIVE_ID
                            + ") and completed incremental sync (in-memory sandbox simulation).";
                }
                case "set-mode" -> {
                    String mode = optString(body, "mode").toLowerCase(Locale.ROOT);
                    int interval = optInt(body, "intervalMinutes", sandboxIntervalMinutes);
                    if (!ALLOWED_MODES.contains(mode)) {
                        throw new IllegalArgumentException("Mode must be continual, occasional, or disabled.");
                    }
                    if (interval < 5 || interval > 1440) {
                        throw new IllegalArgumentException("Interval minutes must be between 5 and 1440.");
                    }
                    sandboxMode = mode;
                    sandboxIntervalMinutes = interval;
                    message = "Updated simulated USB backup mode to " + mode + " (interval " + interval + " min).";
                }
                case "sync" -> {
                    if (!"ATTACHED".equals(sandboxDriveState)) {
                        throw new IllegalArgumentException(
                                "Simulated USB NVMe drive is currently ejected; reconnect/attach the drive before running a backup.");
                    }
                    sandboxSnapshotSeq++;
                    sandboxLastSnapshotAt = nowIso;
                    message = "Completed simulated incremental backup snapshot sandbox-snap-" + sandboxSnapshotSeq
                            + " to " + SANDBOX_DRIVE_ID + ".";
                }
                case "verify" -> {
                    boolean deep = optBoolean(body, "deep", false);
                    message = deep
                            ? "Deep simulated SHA-256 verification passed across all backup packs on " + SANDBOX_DRIVE_ID + "."
                            : "Quick simulated manifest verification passed on " + SANDBOX_DRIVE_ID + ".";
                }
                case "prepare-drive" -> {
                    String fs = optString(body, "filesystem").isEmpty()
                            ? sandboxFilesystem
                            : optString(body, "filesystem").toLowerCase(Locale.ROOT);
                    String mode = optString(body, "mode").isEmpty()
                            ? sandboxMode
                            : optString(body, "mode").toLowerCase(Locale.ROOT);
                    int interval = optInt(body, "intervalMinutes", sandboxIntervalMinutes);
                    if (!ALLOWED_FILESYSTEMS.contains(fs)) {
                        throw new IllegalArgumentException("Filesystem must be ntfs or ext4.");
                    }
                    if (!"continual".equals(mode) && !"occasional".equals(mode)) {
                        throw new IllegalArgumentException("Initial mode must be continual or occasional.");
                    }
                    if (interval < 5 || interval > 1440) {
                        throw new IllegalArgumentException("Interval minutes must be between 5 and 1440.");
                    }
                    sandboxConfigured = true;
                    sandboxFilesystem = fs;
                    sandboxMode = mode;
                    sandboxIntervalMinutes = interval;
                    sandboxDriveState = "ATTACHED";
                    sandboxSnapshotSeq++;
                    sandboxLastSnapshotAt = nowIso;
                    message = "Prepared simulated USB NVMe carrier " + SANDBOX_DRIVE_ID
                            + " (mode=" + mode + ", filesystem=" + fs + ").";
                }
                case "refresh-status" -> message = "Refreshed simulated USB NVMe inventory (" + SANDBOX_DRIVE_ID + ").";
                default -> throw new IllegalArgumentException("Unsupported USB backup action: " + rawAction);
            }

            JsonObject job = new JsonObject();
            job.addProperty("requestId", UUID.randomUUID().toString());
            job.addProperty("action", rawAction);
            job.addProperty("state", "SUCCEEDED");
            job.addProperty("startedAt", nowIso);
            job.addProperty("finishedAt", nowIso);
            job.addProperty("requestedBy", actor);
            job.addProperty("message", message);
            sandboxActiveJob = job;
        }
        return readSandboxStatus();
    }

    private void writeRequestAtomically(Map<String, Object> req) throws IOException {
        Files.createDirectories(controlDir);
        Path tmp = controlDir.resolve(".request." + UUID.randomUUID() + ".tmp");
        Path dest = controlDir.resolve("request.json");
        byte[] bytes = (GSON.toJson(req) + "\n").getBytes(StandardCharsets.UTF_8);
        try {
            try (FileChannel channel = FileChannel.open(
                    tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buf = ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) {
                    channel.write(buf);
                }
                channel.force(true);
            }
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String optString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return "";
        }
        return obj.get(key).getAsString().trim();
    }

    private static boolean optBoolean(JsonObject obj, String key, boolean fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return fallback;
        }
        return obj.get(key).getAsBoolean();
    }

    private static int optInt(JsonObject obj, String key, int fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return fallback;
        }
        return obj.get(key).getAsInt();
    }
}
