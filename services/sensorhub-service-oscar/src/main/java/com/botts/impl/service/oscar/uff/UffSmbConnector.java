/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.uff;

import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.connection.Connection;
import com.hierynomus.smbj.session.Session;
import com.hierynomus.smbj.share.DiskShare;
import com.hierynomus.smbj.share.File;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * User-space read-only connector for commercial SMBv2/SMBv3 NII scanner shares and
 * local/mounted NAS directories.
 *
 * <p>Avoids OS-level kernel CIFS mounts so an offline or congested port X-ray NAS can never
 * stall OSCAR's real-time radiation/video ingestion threads; every SMB socket operation is
 * strictly bounded by {@code 3-5s} timeouts.</p>
 */
public final class UffSmbConnector {

    private static final int MAX_SCAN_DEPTH = 6;
    public static final int DEFAULT_MAX_DISCOVERED_FILES = 500_000;
    public static final int MIN_DISCOVERED_FILES = 1;
    public static final int MAX_DISCOVERED_FILES_UPPER = 2_000_000;
    public static final String ENV_MAX_INDEXED_FILES = "OSCAR_UFF_MAX_INDEXED_FILES";
    public static final String PROP_MAX_INDEXED_FILES = "oscar.uff.maxIndexedFiles";

    public static final long INCREMENTAL_DIR_MIN_AGE_MS = 24L * 60L * 60L * 1000L;
    public static final long INCREMENTAL_DIR_FULL_VERIFY_TTL_MS = 6L * 60L * 60L * 1000L;
    public static final int INCREMENTAL_DIR_MIN_DEPTH = 2;

    private static final DateTimeFormatter DATE_SLASH = DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.ROOT);
    private static final DateTimeFormatter DATE_DASH = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);
    private static final DateTimeFormatter DATE_COMPACT = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT);

    private static final Comparator<RemoteUffFileEntry> NEWEST_UFF_FIRST = Comparator
            .comparingLong(RemoteUffFileEntry::mtimeMillis).reversed()
            .thenComparing(RemoteUffFileEntry::fileName, String.CASE_INSENSITIVE_ORDER.reversed())
            .thenComparing(RemoteUffFileEntry::fileName, Comparator.reverseOrder());

    private static final Set<String> FORBIDDEN_LOCAL_PREFIXES = Set.of(
            "/etc", "/proc", "/sys", "/dev", "/boot", "/root", "/run/secrets"
    );

    public record RemoteUffFileEntry(
            String fileName,
            String relativePath,
            long sizeBytes,
            long mtimeMillis
    ) {}

    public record CachedDirState(
            long dirMtimeMs,
            long dirChangeTimeMs,
            boolean hasSubdirs,
            int fileCount,
            long lastFullVerifyMs
    ) {}

    public record UffDiscoveryResult(
            List<RemoteUffFileEntry> entries,
            boolean truncated,
            int maxFilesLimit,
            int discoveredTotal,
            Map<String, CachedDirState> observedDirStates,
            Set<String> skippedDirs,
            Set<String> walkedDirs
    ) {
        public UffDiscoveryResult(
                List<RemoteUffFileEntry> entries,
                boolean truncated,
                int maxFilesLimit,
                int discoveredTotal
        ) {
            this(entries, truncated, maxFilesLimit, discoveredTotal, Map.of(), Set.of(), Set.of());
        }
    }

    private record SmbDirCandidate(
            String name,
            String childSmb,
            String childRel,
            long mtimeMs,
            long changeTimeMs
    ) {}

    private record LocalDirCandidate(
            String name,
            Path path,
            String childRel,
            long mtimeMs,
            long changeTimeMs
    ) {}

    private static final class DiscoveryAccumulator {
        final List<RemoteUffFileEntry> out = new ArrayList<>();
        final int maxFiles;
        final Map<String, CachedDirState> prevDirStates;
        final boolean force;
        final long nowMs;
        final Map<String, CachedDirState> observedDirStates = new LinkedHashMap<>();
        final Set<String> skippedDirs = new LinkedHashSet<>();
        final Set<String> walkedDirs = new LinkedHashSet<>();
        boolean truncated = false;
        int discoveredTotal = 0;
        int collectedCount = 0;

        DiscoveryAccumulator(int maxFiles, Map<String, CachedDirState> prevDirStates, boolean force, long nowMs) {
            this.maxFiles = maxFiles;
            this.prevDirStates = prevDirStates != null ? prevDirStates : Map.of();
            this.force = force;
            this.nowMs = nowMs;
        }
    }

    public record ParsedSmbEndpoint(
            String host,
            int port,
            String shareName,
            String subPath
    ) {
        public String displayShareUrl() {
            String base = "\\\\" + host + (port != 445 ? ":" + port : "") + "\\" + shareName;
            if (subPath != null && !subPath.isEmpty()) {
                return base + "\\" + subPath.replace('/', '\\');
            }
            return base;
        }
    }

    private UffSmbConnector() {}

    /**
     * Parses UNC paths ({@code \\192.168.0.60\oscar-uff\smb-date-archive}), POSIX SMB URLs
     * ({@code smb://192.168.0.60/oscar-uff/smb-date-archive}), or slash-prefixed shares
     * ({@code //192.168.0.60/oscar-uff}).
     */
    public static ParsedSmbEndpoint parseSmbTarget(String rawUrl, String explicitSubPath) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("SMB share URL or UNC path is required (for example: \\\\nas.port.local\\oscar-uff or smb://192.168.0.60/oscar-uff).");
        }
        String trimmed = rawUrl.trim();
        String host;
        int port = 445;
        String remainder;

        if (trimmed.regionMatches(true, 0, "smb://", 0, 6)) {
            URI uri = URI.create(trimmed.replace('\\', '/'));
            host = uri.getHost();
            if (uri.getPort() > 0) {
                port = uri.getPort();
            }
            remainder = uri.getPath() != null ? uri.getPath() : "";
        } else {
            String norm = trimmed.replace('\\', '/');
            while (norm.startsWith("/")) {
                norm = norm.substring(1);
            }
            int firstSlash = norm.indexOf('/');
            if (firstSlash <= 0) {
                throw new IllegalArgumentException("SMB path must include both host and share name (for example: \\\\192.168.0.60\\oscar-uff).");
            }
            String hostPort = norm.substring(0, firstSlash);
            remainder = norm.substring(firstSlash + 1);
            int colon = hostPort.lastIndexOf(':');
            if (colon > 0 && !hostPort.contains("]")) {
                host = hostPort.substring(0, colon);
                port = Integer.parseInt(hostPort.substring(colon + 1));
            } else {
                host = hostPort;
            }
        }

        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("SMB host cannot be empty.");
        }
        String cleanRem = sanitizeRelativeSubPath(remainder);
        if (cleanRem.isEmpty()) {
            throw new IllegalArgumentException("SMB share name is missing from '" + rawUrl + "'.");
        }
        String shareName;
        String urlSub = "";
        int slash = cleanRem.indexOf('/');
        if (slash < 0) {
            shareName = cleanRem;
        } else {
            shareName = cleanRem.substring(0, slash);
            urlSub = cleanRem.substring(slash + 1);
        }

        String extraSub = sanitizeRelativeSubPath(explicitSubPath);
        String combinedSub;
        if (!urlSub.isEmpty() && !extraSub.isEmpty()) {
            combinedSub = urlSub + "/" + extraSub;
        } else if (!urlSub.isEmpty()) {
            combinedSub = urlSub;
        } else {
            combinedSub = extraSub;
        }

        return new ParsedSmbEndpoint(host.trim(), port, shareName, combinedSub);
    }

    public static final String ENV_SMB_REQUIRE_SIGNING = "OSCAR_UFF_SMB_REQUIRE_SIGNING";
    public static final String PROP_SMB_REQUIRE_SIGNING = "oscar.uff.smb.requireSigning";
    public static final String ENV_SMB_ENCRYPT_DATA = "OSCAR_UFF_SMB_ENCRYPT_DATA";
    public static final String PROP_SMB_ENCRYPT_DATA = "oscar.uff.smb.encryptData";

    public static boolean isSmbSigningRequired() {
        String prop = System.getProperty(PROP_SMB_REQUIRE_SIGNING);
        if (prop != null && !prop.isBlank()) {
            return !"false".equalsIgnoreCase(prop.trim()) && !"0".equals(prop.trim());
        }
        String env = System.getenv(ENV_SMB_REQUIRE_SIGNING);
        if (env != null && !env.isBlank()) {
            return !"false".equalsIgnoreCase(env.trim()) && !"0".equals(env.trim());
        }
        return true;
    }

    public static boolean isSmbEncryptionRequired() {
        String prop = System.getProperty(PROP_SMB_ENCRYPT_DATA);
        if (prop != null && !prop.isBlank()) {
            return "true".equalsIgnoreCase(prop.trim()) || "1".equals(prop.trim());
        }
        String env = System.getenv(ENV_SMB_ENCRYPT_DATA);
        return env != null && ("true".equalsIgnoreCase(env.trim()) || "1".equals(env.trim()));
    }

    public static SmbConfig buildSmbConfig(boolean authenticated) {
        return SmbConfig.builder()
                .withTimeout(4, TimeUnit.SECONDS)
                .withTransactTimeout(5, TimeUnit.SECONDS)
                .withSoTimeout(6, TimeUnit.SECONDS)
                .withDfsEnabled(false)
                .withSigningRequired(authenticated && isSmbSigningRequired())
                .withEncryptData(authenticated && isSmbEncryptionRequired())
                .build();
    }

    public static SmbSessionHandle connectSmb(
            ParsedSmbEndpoint endpoint,
            String domain,
            String username,
            String password
    ) throws IOException {
        boolean authenticated = username != null && !username.isBlank();
        SmbConfig smbConfig = buildSmbConfig(authenticated);

        SMBClient client = new SMBClient(smbConfig);
        Connection connection = null;
        Session session = null;
        DiskShare share = null;
        try {
            connection = client.connect(endpoint.host(), endpoint.port());
            AuthenticationContext auth;
            if (username == null || username.isBlank()) {
                auth = AuthenticationContext.guest();
            } else {
                char[] passChars = password != null ? password.toCharArray() : new char[0];
                String dom = (domain != null && !domain.isBlank()) ? domain.trim() : "";
                auth = new AuthenticationContext(username.trim(), passChars, dom);
            }
            session = connection.authenticate(auth);
            var rawShare = session.connectShare(endpoint.shareName());
            if (!(rawShare instanceof DiskShare diskShare)) {
                throw new IOException("SMB share '" + endpoint.shareName() + "' is not a disk share.");
            }
            share = diskShare;
            return new SmbSessionHandle(client, connection, session, share, endpoint);
        } catch (Exception e) {
            closeQuietly(share);
            closeQuietly(session);
            closeQuietly(connection);
            closeQuietly(client);
            throw new IOException("Unable to connect to SMB share " + endpoint.displayShareUrl() + ": " + e.getMessage(), e);
        }
    }

    public static int resolveMaxDiscoveredFiles() {
        String raw = System.getProperty(PROP_MAX_INDEXED_FILES);
        if (raw == null || raw.isBlank()) {
            raw = System.getenv(ENV_MAX_INDEXED_FILES);
        }
        if (raw == null || raw.isBlank()) {
            return DEFAULT_MAX_DISCOVERED_FILES;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return Math.max(MIN_DISCOVERED_FILES, Math.min(MAX_DISCOVERED_FILES_UPPER, parsed));
        } catch (NumberFormatException ignored) {
            return DEFAULT_MAX_DISCOVERED_FILES;
        }
    }

    public static List<RemoteUffFileEntry> listSmbUffFiles(SmbSessionHandle handle) throws IOException {
        return discoverSmbUffFiles(handle).entries();
    }

    public static UffDiscoveryResult discoverSmbUffFiles(SmbSessionHandle handle) throws IOException {
        return discoverSmbUffFiles(handle, resolveMaxDiscoveredFiles());
    }

    public static UffDiscoveryResult discoverSmbUffFiles(SmbSessionHandle handle, int maxFiles) throws IOException {
        return discoverSmbUffFiles(handle, maxFiles, Map.of(), true, System.currentTimeMillis());
    }

    public static UffDiscoveryResult discoverSmbUffFiles(
            SmbSessionHandle handle,
            int maxFiles,
            Map<String, CachedDirState> prevDirStates,
            boolean force,
            long nowMs
    ) throws IOException {
        if (maxFiles < 1) {
            throw new IllegalArgumentException("maxFiles must be positive");
        }
        DiscoveryAccumulator acc = new DiscoveryAccumulator(maxFiles, prevDirStates, force, nowMs);
        String baseSub = handle.endpoint().subPath();
        String startSmbDir = baseSub.isEmpty() ? "" : baseSub.replace('/', '\\');
        try {
            if (!startSmbDir.isEmpty() && !handle.share().folderExists(startSmbDir)) {
                throw new IOException("SMB subfolder does not exist on share '"
                        + handle.endpoint().shareName() + "': " + baseSub);
            }
            walkSmbFolder(handle.share(), startSmbDir, "", 0L, 0L, 0, acc);
        } catch (IOException ioe) {
            throw ioe;
        } catch (Exception e) {
            throw new IOException("Failed listing SMB directory " + handle.endpoint().displayShareUrl() + ": " + e.getMessage(), e);
        }
        return new UffDiscoveryResult(
                List.copyOf(acc.out),
                acc.truncated,
                maxFiles,
                acc.discoveredTotal,
                Map.copyOf(acc.observedDirStates),
                Set.copyOf(acc.skippedDirs),
                Set.copyOf(acc.walkedDirs)
        );
    }

    private static void walkSmbFolder(
            DiskShare share,
            String smbFolderPath,
            String relPrefix,
            long dirMtimeMs,
            long dirChangeTimeMs,
            int depth,
            DiscoveryAccumulator acc
    ) {
        if (depth > MAX_SCAN_DEPTH || acc.truncated) {
            return;
        }
        acc.walkedDirs.add(relPrefix);

        List<SmbDirCandidate> dirs = new ArrayList<>();
        List<RemoteUffFileEntry> uffFiles = new ArrayList<>();
        for (FileIdBothDirectoryInformation item : share.list(smbFolderPath)) {
            String name = item.getFileName();
            if (name == null || name.isEmpty() || ".".equals(name) || "..".equals(name) || name.startsWith(".")) {
                continue;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".tmp") || lower.endsWith(".partial") || lower.contains(".partial.")) {
                continue;
            }
            long attrs = item.getFileAttributes();
            boolean isDir = (attrs & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) != 0L;
            String childRel = relPrefix.isEmpty() ? name : relPrefix + "/" + name;
            String childSmb = smbFolderPath.isEmpty() ? name : smbFolderPath + "\\" + name;

            if (isDir) {
                long childMtimeMs = item.getLastWriteTime() != null ? item.getLastWriteTime().toEpochMillis() : 0L;
                long childChangeMs = item.getChangeTime() != null ? item.getChangeTime().toEpochMillis() : childMtimeMs;
                dirs.add(new SmbDirCandidate(name, childSmb, childRel, childMtimeMs, childChangeMs));
            } else if (lower.endsWith(".uff") && item.getEndOfFile() >= 22L) {
                long mtimeMs = item.getLastWriteTime() != null ? item.getLastWriteTime().toEpochMillis() : 0L;
                uffFiles.add(new RemoteUffFileEntry(name, childRel, item.getEndOfFile(), mtimeMs));
            }
        }

        uffFiles.sort(NEWEST_UFF_FIRST);
        for (RemoteUffFileEntry entry : uffFiles) {
            acc.discoveredTotal++;
            if (acc.collectedCount < acc.maxFiles) {
                acc.out.add(entry);
                acc.collectedCount++;
            } else {
                acc.truncated = true;
                return;
            }
        }

        if (!relPrefix.isEmpty()) {
            acc.observedDirStates.put(relPrefix, new CachedDirState(
                    dirMtimeMs,
                    dirChangeTimeMs,
                    !dirs.isEmpty(),
                    uffFiles.size(),
                    acc.nowMs
            ));
        }

        if (depth + 1 > MAX_SCAN_DEPTH || dirs.isEmpty()) {
            return;
        }
        dirs.sort(Comparator.comparing(SmbDirCandidate::name, String.CASE_INSENSITIVE_ORDER.reversed())
                .thenComparing(SmbDirCandidate::name, Comparator.reverseOrder()));
        for (SmbDirCandidate dir : dirs) {
            if (acc.truncated) {
                return;
            }
            CachedDirState prev = acc.prevDirStates.get(dir.childRel());
            if (canSkipUnchangedLeafDir(
                    dir.childRel(),
                    depth + 1,
                    dir.mtimeMs(),
                    dir.changeTimeMs(),
                    prev,
                    acc.force,
                    acc.nowMs)
                    && (long) acc.collectedCount + prev.fileCount() <= acc.maxFiles) {
                acc.skippedDirs.add(dir.childRel());
                acc.observedDirStates.put(dir.childRel(), prev);
                acc.discoveredTotal += prev.fileCount();
                acc.collectedCount += prev.fileCount();
                continue;
            }
            walkSmbFolder(share, dir.childSmb(), dir.childRel(), dir.mtimeMs(), dir.changeTimeMs(), depth + 1, acc);
            if (acc.truncated) {
                return;
            }
        }
    }

    public static UffSeekableSource openSmbUffFile(
            SmbSessionHandle handle,
            String relativePath,
            long expectedSize,
            boolean closeSessionWithFile
    ) throws IOException {
        String cleanRel = sanitizeRelativeSubPath(relativePath);
        if (cleanRel.isEmpty()) {
            throw new IllegalArgumentException("Invalid UFF relative path");
        }
        String baseSub = handle.endpoint().subPath();
        String fullRel = baseSub.isEmpty() ? cleanRel : baseSub + "/" + cleanRel;
        String smbPath = fullRel.replace('/', '\\');
        try {
            File file = handle.share().openFile(
                    smbPath,
                    EnumSet.of(AccessMask.GENERIC_READ),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    null
            );
            long size = expectedSize > 0
                    ? expectedSize
                    : file.getFileInformation().getStandardInformation().getEndOfFile();
            return UffSeekableSource.fromSmbFile(file, size, closeSessionWithFile ? handle : null);
        } catch (Exception e) {
            if (closeSessionWithFile) {
                closeQuietly(handle);
            }
            throw new IOException("Failed opening SMB UFF file '" + relativePath + "': " + e.getMessage(), e);
        }
    }

    // --- Local Directory Mode (for mounted NAS / offline bench / automated tests) ---

    public static Path validateSafeLocalRoot(String rawPath) throws IOException {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalArgumentException("Local UFF directory path is required.");
        }
        Path p = Paths.get(rawPath.trim()).toAbsolutePath().normalize();
        assertSafeLocalPath(p);
        if (!Files.isDirectory(p)) {
            throw new IOException("Configured local UFF directory does not exist or is not a directory: " + p);
        }
        Path real = p.toRealPath();
        assertSafeLocalPath(real);
        return real;
    }

    private static void assertSafeLocalPath(Path p) {
        if (p.getNameCount() < 2) {
            throw new SecurityException("UFF directory path must be a dedicated directory at least two levels below filesystem root: " + p);
        }
        String unixNorm = p.toString().replace('\\', '/');
        for (String forbidden : FORBIDDEN_LOCAL_PREFIXES) {
            if (unixNorm.equals(forbidden) || unixNorm.startsWith(forbidden + "/")) {
                throw new SecurityException("Disallowed system directory for UFF integration: " + p);
            }
        }
        if (unixNorm.equals("/secrets") || unixNorm.contains("/secrets/") || unixNorm.endsWith("/secrets")) {
            throw new SecurityException("UFF directory must not reference a secrets path: " + p);
        }
    }

    public static List<RemoteUffFileEntry> listLocalUffFiles(Path rootDir) throws IOException {
        return discoverLocalUffFiles(rootDir).entries();
    }

    public static UffDiscoveryResult discoverLocalUffFiles(Path rootDir) throws IOException {
        return discoverLocalUffFiles(rootDir, resolveMaxDiscoveredFiles());
    }

    public static UffDiscoveryResult discoverLocalUffFiles(Path rootDir, int maxFiles) throws IOException {
        return discoverLocalUffFiles(rootDir, maxFiles, Map.of(), true, System.currentTimeMillis());
    }

    public static UffDiscoveryResult discoverLocalUffFiles(
            Path rootDir,
            int maxFiles,
            Map<String, CachedDirState> prevDirStates,
            boolean force,
            long nowMs
    ) throws IOException {
        if (maxFiles < 1) {
            throw new IllegalArgumentException("maxFiles must be positive");
        }
        DiscoveryAccumulator acc = new DiscoveryAccumulator(maxFiles, prevDirStates, force, nowMs);
        walkLocalFolder(rootDir, rootDir, "", 0L, 0L, 0, acc);
        return new UffDiscoveryResult(
                List.copyOf(acc.out),
                acc.truncated,
                maxFiles,
                acc.discoveredTotal,
                Map.copyOf(acc.observedDirStates),
                Set.copyOf(acc.skippedDirs),
                Set.copyOf(acc.walkedDirs)
        );
    }

    private static void walkLocalFolder(
            Path rootDir,
            Path dir,
            String relPrefix,
            long dirMtimeMs,
            long dirChangeTimeMs,
            int depth,
            DiscoveryAccumulator acc
    ) throws IOException {
        if (depth > MAX_SCAN_DEPTH || acc.truncated) {
            return;
        }
        acc.walkedDirs.add(relPrefix);
        List<LocalDirCandidate> dirs = new ArrayList<>();
        List<RemoteUffFileEntry> uffFiles = new ArrayList<>();
        try (var stream = Files.list(dir)) {
            for (Path child : (Iterable<Path>) stream::iterator) {
                if (Files.isSymbolicLink(child)) {
                    continue;
                }
                String name = child.getFileName().toString();
                if (name.startsWith(".")) {
                    continue;
                }
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".tmp") || lower.endsWith(".partial") || lower.contains(".partial.")) {
                    continue;
                }
                BasicFileAttributes attrs = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isDirectory()) {
                    String childRel = relPrefix.isEmpty() ? name : relPrefix + "/" + name;
                    long childMtimeMs = attrs.lastModifiedTime() != null ? attrs.lastModifiedTime().toMillis() : 0L;
                    long childChangeMs = readLocalDirChangeTimeMs(child, childMtimeMs);
                    dirs.add(new LocalDirCandidate(name, child, childRel, childMtimeMs, childChangeMs));
                } else if (attrs.isRegularFile() && lower.endsWith(".uff") && attrs.size() >= 22L) {
                    String rel = rootDir.relativize(child).toString().replace('\\', '/');
                    uffFiles.add(new RemoteUffFileEntry(name, rel, attrs.size(), attrs.lastModifiedTime().toMillis()));
                }
            }
        }

        uffFiles.sort(NEWEST_UFF_FIRST);
        for (RemoteUffFileEntry entry : uffFiles) {
            acc.discoveredTotal++;
            if (acc.collectedCount < acc.maxFiles) {
                acc.out.add(entry);
                acc.collectedCount++;
            } else {
                acc.truncated = true;
                return;
            }
        }

        if (!relPrefix.isEmpty()) {
            acc.observedDirStates.put(relPrefix, new CachedDirState(
                    dirMtimeMs,
                    dirChangeTimeMs,
                    !dirs.isEmpty(),
                    uffFiles.size(),
                    acc.nowMs
            ));
        }

        if (depth + 1 > MAX_SCAN_DEPTH || dirs.isEmpty()) {
            return;
        }
        dirs.sort(Comparator.comparing(LocalDirCandidate::name, String.CASE_INSENSITIVE_ORDER.reversed())
                .thenComparing(LocalDirCandidate::name, Comparator.reverseOrder()));
        for (LocalDirCandidate childDir : dirs) {
            if (acc.truncated) {
                return;
            }
            CachedDirState prev = acc.prevDirStates.get(childDir.childRel());
            if (canSkipUnchangedLeafDir(
                    childDir.childRel(),
                    depth + 1,
                    childDir.mtimeMs(),
                    childDir.changeTimeMs(),
                    prev,
                    acc.force,
                    acc.nowMs)
                    && (long) acc.collectedCount + prev.fileCount() <= acc.maxFiles) {
                acc.skippedDirs.add(childDir.childRel());
                acc.observedDirStates.put(childDir.childRel(), prev);
                acc.discoveredTotal += prev.fileCount();
                acc.collectedCount += prev.fileCount();
                continue;
            }
            walkLocalFolder(rootDir, childDir.path(), childDir.childRel(), childDir.mtimeMs(), childDir.changeTimeMs(), depth + 1, acc);
            if (acc.truncated) {
                return;
            }
        }
    }

    static boolean canSkipUnchangedLeafDir(
            String childRel,
            int childDepth,
            long dirMtimeMs,
            long dirChangeTimeMs,
            CachedDirState prev,
            boolean force,
            long nowMs
    ) {
        if (force || prev == null || childDepth < INCREMENTAL_DIR_MIN_DEPTH) {
            return false;
        }
        if (prev.hasSubdirs() || prev.fileCount() < 0) {
            return false;
        }
        if (dirMtimeMs <= 0L || dirMtimeMs >= (nowMs - INCREMENTAL_DIR_MIN_AGE_MS)) {
            return false;
        }
        if (prev.lastFullVerifyMs() <= 0L || (nowMs - prev.lastFullVerifyMs()) >= INCREMENTAL_DIR_FULL_VERIFY_TTL_MS) {
            return false;
        }
        if (prev.dirMtimeMs() != dirMtimeMs || prev.dirChangeTimeMs() != dirChangeTimeMs) {
            return false;
        }
        return !containsRecentDateSegment(childRel, nowMs);
    }

    static boolean containsRecentDateSegment(String relPath, long nowMs) {
        if (relPath == null || relPath.isEmpty()) {
            return false;
        }
        LocalDate today = Instant.ofEpochMilli(nowMs).atOffset(ZoneOffset.UTC).toLocalDate();
        LocalDate yesterday = today.minusDays(1);
        LocalDate tomorrow = today.plusDays(1);
        for (LocalDate d : new LocalDate[]{today, yesterday, tomorrow}) {
            if (relPath.contains(DATE_SLASH.format(d))
                    || relPath.contains(DATE_DASH.format(d))
                    || relPath.contains(DATE_COMPACT.format(d))) {
                return true;
            }
        }
        return false;
    }

    private static long readLocalDirChangeTimeMs(Path dir, long fallbackMtimeMs) {
        try {
            Object ctime = Files.getAttribute(dir, "unix:ctime", LinkOption.NOFOLLOW_LINKS);
            if (ctime instanceof FileTime ft) {
                return ft.toMillis();
            }
        } catch (UnsupportedOperationException | IllegalArgumentException | IOException ignored) {
        }
        return fallbackMtimeMs;
    }

    public static Path resolveContainedLocalUffFile(Path realRoot, String relativePath) throws IOException {
        String cleanRel = sanitizeRelativeSubPath(relativePath);
        if (cleanRel.isEmpty()) {
            throw new SecurityException("Invalid empty UFF relative path");
        }
        Path candidate = realRoot.resolve(cleanRel).normalize();
        if (!candidate.startsWith(realRoot)) {
            throw new SecurityException("Rejected UFF path outside configured root: " + relativePath);
        }
        if (Files.isSymbolicLink(candidate) || !Files.isRegularFile(candidate)) {
            throw new IOException("UFF file does not exist: " + relativePath);
        }
        Path realFile = candidate.toRealPath();
        if (!realFile.startsWith(realRoot)) {
            throw new SecurityException("Rejected symlinked UFF file outside configured root: " + relativePath);
        }
        return realFile;
    }

    public static String sanitizeRelativeSubPath(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        if (raw.indexOf('\0') >= 0) {
            throw new SecurityException("Null byte in UFF subpath");
        }
        String norm = raw.replace('\\', '/').trim();
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        while (norm.endsWith("/")) {
            norm = norm.substring(0, norm.length() - 1);
        }
        if (norm.isEmpty()) {
            return "";
        }
        if (norm.length() >= 2 && Character.isLetter(norm.charAt(0)) && norm.charAt(1) == ':') {
            throw new SecurityException("Drive-letter prefix is not valid in relative subpath: " + raw);
        }
        List<String> cleanSegs = new ArrayList<>();
        for (String seg : norm.split("/")) {
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg)) {
                throw new SecurityException("Parent path traversal '..' is not allowed in UFF path: " + raw);
            }
            cleanSegs.add(seg);
        }
        return String.join("/", cleanSegs);
    }

    private static void closeQuietly(AutoCloseable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    public static final class SmbSessionHandle implements AutoCloseable {
        private final SMBClient client;
        private final Connection connection;
        private final Session session;
        private final DiskShare share;
        private final ParsedSmbEndpoint endpoint;

        SmbSessionHandle(
                SMBClient client,
                Connection connection,
                Session session,
                DiskShare share,
                ParsedSmbEndpoint endpoint
        ) {
            this.client = client;
            this.connection = connection;
            this.session = session;
            this.share = share;
            this.endpoint = endpoint;
        }

        public DiskShare share() {
            return share;
        }

        public ParsedSmbEndpoint endpoint() {
            return endpoint;
        }

        @Override
        public void close() {
            closeQuietly(share);
            closeQuietly(session);
            closeQuietly(connection);
            closeQuietly(client);
        }
    }
}
