/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.uff;

import com.botts.api.service.bucket.IBucketStore;
import com.botts.impl.service.bucket.util.UploadPolicy;
import com.botts.impl.service.oscar.Constants;
import com.botts.impl.service.oscar.uff.UffSmbConnector.CachedDirState;
import com.botts.impl.service.oscar.uff.UffSmbConnector.ParsedSmbEndpoint;
import com.botts.impl.service.oscar.uff.UffSmbConnector.RemoteUffFileEntry;
import com.botts.impl.service.oscar.uff.UffSmbConnector.SmbSessionHandle;
import com.botts.impl.service.oscar.uff.UffSmbConnector.UffDiscoveryResult;
import com.botts.impl.service.oscar.uff.WcoUffModels.UffCaseMetadata;
import com.botts.impl.service.oscar.uff.WcoUffModels.UffSearchMatch;
import com.botts.impl.service.oscar.uff.WcoUffModels.UffSummaryRecord;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.stream.JsonReader;
import com.hierynomus.mserref.NtStatus;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.protocol.transport.TransportException;
import com.hierynomus.smbj.common.SMBRuntimeException;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.eml.EmlArchiveExtractor;
import org.slf4j.Logger;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.SocketException;
import java.nio.channels.ClosedChannelException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.zip.GZIPInputStream;

/**
 * Upgrade-safe runtime manager for WCO {@code UFF 2.0} &amp; {@code UFF 3.0.0} Cargo NII
 * integration.
 *
 * <ul>
 *   <li><b>Default-Off &amp; Zero Idle Overhead:</b> Ships disabled ({@code enabled = false}) with
 *       zero background threads, zero open sockets, and zero memory footprint unless explicitly
 *       enabled by an administrator.</li>
 *   <li><b>Incremental {@code O(delta)} Indexing:</b> Caches parsed XML metadata by
 *       {@code relativePath + sizeBytes + mtimeMillis} so unchanged {@code .uff} archives are never
 *       re-read across SMB refreshes or container restarts.</li>
 *   <li><b>Encrypted At-Rest SMB Credentials:</b> Encrypts read-only SMB passwords with AES-256-GCM
 *       and never returns plaintext secrets over status APIs or diagnostic bundles.</li>
 *   <li><b>Bucket Inspection Without SMB:</b> Supports inspecting and streaming entries from
 *       {@code .uff} files uploaded directly via {@code Upload Files} into {@code buckets/adjudication}
 *       even when automated SMB share integration is disabled.</li>
 * </ul>
 */
public final class CargoUffManager {

    private static final String CONFIG_FILE_NAME = "uff-config.json";
    private static final String LEGACY_INDEX_CACHE_GZ_FILE_NAME = "index-cache.json.gz";
    private static final String LEGACY_INDEX_CACHE_FILE_NAME = "index-cache.json";
    private static final String SECRET_KEY_FILE_NAME = ".uff-secret.key";

    public static final int METADATA_LRU_CAPACITY = 256;

    private static final long INDEX_FRESHNESS_TTL_MS = 15_000L;
    private static final long MAX_ADAPTIVE_FRESHNESS_TTL_MS = 120_000L;
    private static final long MAX_STREAM_ENTRY_BYTES = 200L * 1024L * 1024L;
    private static final int MAX_EXTRACT_N42_BYTES = 16 * 1024 * 1024;
    private static final int MAX_EXTRACT_MANIFEST_BYTES = 32 * 1024 * 1024;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Gson CACHE_GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final SecureRandom RNG = new SecureRandom();

    public static final class PersistedUffConfig {
        public boolean enabled = false;
        public String sourceType = "smb"; // "smb" | "local"
        public String shareUrl = "";      // e.g. \\192.168.0.60\oscar-uff or smb://192.168.0.60/oscar-uff
        public String subPath = "";       // optional subfolder e.g. smb-date-archive
        public String localPath = "";     // used when sourceType == "local"
        public String domain = "";
        public String username = "";
        public String encryptedPassword = "";
        public int correlationWindowMinutes = 60;
        public boolean allowFuzzyOcrMatch = true;
        public String updatedAt = "";
    }

    /** Legacy single-file cache record shape, retained solely for transparent one-time migration. */
    private record LegacyCachedEntryRecord(
            String relativePath,
            long sizeBytes,
            long mtimeMillis,
            UffCaseMetadata metadata
    ) {}

    private static final Set<NtStatus> FATAL_SMB_SESSION_STATUSES = EnumSet.of(
            NtStatus.STATUS_USER_SESSION_DELETED,
            NtStatus.STATUS_NETWORK_SESSION_EXPIRED,
            NtStatus.STATUS_NETWORK_NAME_DELETED,
            NtStatus.STATUS_BAD_NETWORK_NAME,
            NtStatus.STATUS_CONNECTION_DISCONNECTED,
            NtStatus.STATUS_CONNECTION_RESET
    );

    interface SmbOperations {
        SmbSessionHandle connect(ParsedSmbEndpoint endpoint, String domain, String username, String password)
                throws IOException;

        UffDiscoveryResult discover(
                SmbSessionHandle handle,
                int maxFiles,
                Map<String, CachedDirState> prevDirs,
                boolean force,
                long nowMs) throws IOException;

        UffSeekableSource openFile(SmbSessionHandle handle, RemoteUffFileEntry entry) throws IOException;

        default boolean isShareConnected(SmbSessionHandle handle) {
            return handle == null || handle.share() == null || handle.share().isConnected();
        }
    }

    private static final SmbOperations DEFAULT_SMB_OPERATIONS = new SmbOperations() {
        @Override
        public SmbSessionHandle connect(
                ParsedSmbEndpoint endpoint,
                String domain,
                String username,
                String password) throws IOException {
            return UffSmbConnector.connectSmb(endpoint, domain, username, password);
        }

        @Override
        public UffDiscoveryResult discover(
                SmbSessionHandle handle,
                int maxFiles,
                Map<String, CachedDirState> prevDirs,
                boolean force,
                long nowMs) throws IOException {
            return UffSmbConnector.discoverSmbUffFiles(handle, maxFiles, prevDirs, force, nowMs);
        }

        @Override
        public UffSeekableSource openFile(SmbSessionHandle handle, RemoteUffFileEntry entry) throws IOException {
            return UffSmbConnector.openSmbUffFile(handle, entry.relativePath(), entry.sizeBytes(), false);
        }
    };

    private final Path uffDir;
    private final Logger logger;
    private final java.util.function.Supplier<IBucketStore> bucketStoreSupplier;
    private final UffShardIndexStore shardStore;
    private final SmbOperations smbOperations;
    private final Map<String, UffCaseMetadata> metadataLru = Collections.synchronizedMap(
            new LinkedHashMap<String, UffCaseMetadata>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, UffCaseMetadata> eldest) {
                    return size() > METADATA_LRU_CAPACITY;
                }
            }
    );
    private final ReentrantLock refreshLock = new ReentrantLock();
    private final Object executorLock = new Object();
    private ExecutorService indexExecutor;
    private final AtomicBoolean indexingInProgress = new AtomicBoolean(false);
    private final AtomicBoolean pendingRerun = new AtomicBoolean(false);
    private volatile boolean pendingForceRerun = false;

    private volatile PersistedUffConfig currentConfig = new PersistedUffConfig();
    private volatile long lastRefreshCompletedMs = 0L;
    private volatile long lastRefreshDurationMs = 0L;
    private volatile String lastError = "";
    private volatile String lastRefreshAtIso = "";
    private volatile boolean lastDiscoveryTruncated = false;
    private volatile int lastDiscoveredTotal = 0;
    private volatile int lastMaxFilesLimit = UffSmbConnector.resolveMaxDiscoveredFiles();
    private volatile int lastRefreshSkippedDirs = 0;
    private volatile int lastRefreshWalkedDirs = 0;
    private volatile int lastRefreshParsedCount = 0;

    public CargoUffManager(
            Path uffDir,
            Logger logger,
            java.util.function.Supplier<IBucketStore> bucketStoreSupplier
    ) {
        this(uffDir, logger, bucketStoreSupplier, UffShardIndexStore.DEFAULT_HOT_SUMMARY_LIMIT);
    }

    CargoUffManager(
            Path uffDir,
            Logger logger,
            java.util.function.Supplier<IBucketStore> bucketStoreSupplier,
            int hotSummaryLimit
    ) {
        this(uffDir, logger, bucketStoreSupplier, hotSummaryLimit, DEFAULT_SMB_OPERATIONS);
    }

    CargoUffManager(
            Path uffDir,
            Logger logger,
            java.util.function.Supplier<IBucketStore> bucketStoreSupplier,
            int hotSummaryLimit,
            SmbOperations smbOperations
    ) {
        this.uffDir = Objects.requireNonNull(uffDir, "uffDir").toAbsolutePath().normalize();
        this.logger = Objects.requireNonNull(logger, "logger");
        this.bucketStoreSupplier = bucketStoreSupplier;
        this.shardStore = new UffShardIndexStore(this.uffDir, hotSummaryLimit, this.logger);
        this.smbOperations = smbOperations != null ? smbOperations : DEFAULT_SMB_OPERATIONS;
    }

    UffShardIndexStore shardStore() {
        return shardStore;
    }

    int lastRefreshSkippedDirs() {
        return lastRefreshSkippedDirs;
    }

    int lastRefreshWalkedDirs() {
        return lastRefreshWalkedDirs;
    }

    int lastRefreshParsedCount() {
        return lastRefreshParsedCount;
    }

    int metadataLruSize() {
        synchronized (metadataLru) {
            return metadataLru.size();
        }
    }

    void clearMetadataLruForTest() {
        metadataLru.clear();
    }

    public void restoreOnStartup() {
        Path cfgFile = uffDir.resolve(CONFIG_FILE_NAME);
        if (Files.isRegularFile(cfgFile, LinkOption.NOFOLLOW_LINKS)) {
            try {
                String json = Files.readString(cfgFile, StandardCharsets.UTF_8);
                PersistedUffConfig loaded = GSON.fromJson(json, PersistedUffConfig.class);
                if (loaded != null) {
                    this.currentConfig = sanitizeConfigFields(loaded);
                }
            } catch (Exception e) {
                logger.warn("Failed loading persisted Cargo UFF configuration from {}: {}", cfgFile, e.getMessage());
            }
        }
        if (this.currentConfig.enabled) {
            loadOrMigrateIndexFromDisk();
        }
    }

    public Map<String, Object> getPublicActiveInfo() {
        PersistedUffConfig cfg = this.currentConfig;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", cfg.enabled);
        if (!cfg.enabled) {
            return out;
        }
        boolean indexing = indexingInProgress.get();
        int totalIndexed = shardStore.totalIndexed();
        out.put("sourceType", cfg.sourceType);
        out.put("correlationWindowMinutes", cfg.correlationWindowMinutes);
        out.put("allowFuzzyOcrMatch", cfg.allowFuzzyOcrMatch);
        out.put("indexedCount", totalIndexed);
        out.put("hotIndexedCount", shardStore.hotIndexedCount());
        out.put("shardCount", shardStore.shardCount());
        out.put("indexing", indexing);
        out.put("refreshInProgress", indexing);
        out.put("initialIndexing", indexing && totalIndexed == 0);
        out.put("truncated", lastDiscoveryTruncated);
        out.put("discoveredTotal", lastDiscoveredTotal);
        out.put("maxIndexedFiles", lastMaxFilesLimit);
        out.put("scanners", shardStore.allScanners());
        out.put("lastRefreshAt", lastRefreshAtIso);
        out.put("lastError", lastError);
        return out;
    }

    public Map<String, Object> getAdminStatus() {
        return getAdminStatus(false);
    }

    public Map<String, Object> getAdminStatus(boolean refreshTriggered) {
        PersistedUffConfig cfg = this.currentConfig;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", cfg.enabled);
        out.put("customActive", cfg.enabled);
        out.put("activeSource", cfg.enabled ? "custom" : "disabled");
        out.put("sourceType", cfg.sourceType);
        out.put("shareUrl", cfg.shareUrl);
        out.put("subPath", cfg.subPath);
        out.put("localPath", cfg.localPath);
        out.put("domain", cfg.domain);
        out.put("username", cfg.username);
        out.put("passwordConfigured", cfg.encryptedPassword != null && !cfg.encryptedPassword.isEmpty());
        out.put("correlationWindowMinutes", cfg.correlationWindowMinutes);
        out.put("allowFuzzyOcrMatch", cfg.allowFuzzyOcrMatch);
        out.put("updatedAt", cfg.updatedAt);

        boolean indexing = cfg.enabled && (refreshTriggered || indexingInProgress.get());
        int totalIndexed = shardStore.totalIndexed();
        out.put("indexedCount", totalIndexed);
        out.put("hotIndexedCount", shardStore.hotIndexedCount());
        out.put("shardCount", shardStore.shardCount());
        out.put("uff2Count", shardStore.uff2Count());
        out.put("uff3Count", shardStore.uff3Count());
        out.put("indexing", indexing);
        out.put("refreshInProgress", indexing);
        out.put("initialIndexing", indexing && totalIndexed == 0);
        out.put("truncated", lastDiscoveryTruncated);
        out.put("discoveredTotal", lastDiscoveredTotal);
        out.put("maxIndexedFiles", lastMaxFilesLimit);
        out.put("scanners", shardStore.allScanners());
        out.put("lastRefreshAt", lastRefreshAtIso);
        out.put("lastRefreshDurationMs", lastRefreshDurationMs);
        out.put("lastError", lastError);
        return out;
    }

    public synchronized Map<String, Object> updateConfig(
            boolean enabled,
            String sourceType,
            String shareUrl,
            String subPath,
            String localPath,
            String domain,
            String username,
            String newPasswordOrNull,
            boolean clearPassword,
            Integer correlationWindowMinutes,
            Boolean allowFuzzyOcrMatch
    ) throws Exception {
        return updateConfig(
                enabled,
                sourceType,
                shareUrl,
                subPath,
                localPath,
                domain,
                username,
                newPasswordOrNull,
                clearPassword,
                correlationWindowMinutes,
                allowFuzzyOcrMatch,
                false
        );
    }

    public synchronized Map<String, Object> updateConfigAsync(
            boolean enabled,
            String sourceType,
            String shareUrl,
            String subPath,
            String localPath,
            String domain,
            String username,
            String newPasswordOrNull,
            boolean clearPassword,
            Integer correlationWindowMinutes,
            Boolean allowFuzzyOcrMatch
    ) throws Exception {
        return updateConfig(
                enabled,
                sourceType,
                shareUrl,
                subPath,
                localPath,
                domain,
                username,
                newPasswordOrNull,
                clearPassword,
                correlationWindowMinutes,
                allowFuzzyOcrMatch,
                true
        );
    }

    public synchronized Map<String, Object> updateConfig(
            boolean enabled,
            String sourceType,
            String shareUrl,
            String subPath,
            String localPath,
            String domain,
            String username,
            String newPasswordOrNull,
            boolean clearPassword,
            Integer correlationWindowMinutes,
            Boolean allowFuzzyOcrMatch,
            boolean asyncRefresh
    ) throws Exception {
        PersistedUffConfig next = new PersistedUffConfig();
        next.enabled = enabled;
        next.sourceType = "local".equalsIgnoreCase(sourceType) ? "local" : "smb";
        next.shareUrl = shareUrl != null ? shareUrl.trim() : "";
        next.subPath = UffSmbConnector.sanitizeRelativeSubPath(subPath);
        next.localPath = localPath != null ? localPath.trim() : "";
        next.domain = domain != null ? domain.trim() : "";
        next.username = username != null ? username.trim() : "";

        if (clearPassword) {
            next.encryptedPassword = "";
        } else if (newPasswordOrNull != null && !newPasswordOrNull.isEmpty()) {
            next.encryptedPassword = encryptSecret(newPasswordOrNull);
        } else if (!"smb".equals(next.sourceType)) {
            // Do not carry an SMB credential across a switch to local source mode.
            next.encryptedPassword = "";
        } else if (this.currentConfig.encryptedPassword != null && !this.currentConfig.encryptedPassword.isEmpty()) {
            if (next.shareUrl.isEmpty()) {
                next.encryptedPassword = "";
            } else if (!isSameSavedSmbEndpoint(next.shareUrl, next.subPath)) {
                throw new IllegalArgumentException(
                        "Supply the SMB password explicitly (or clear the stored password) when changing the SMB host, port, or share.");
            } else {
                next.encryptedPassword = this.currentConfig.encryptedPassword;
            }
        } else {
            next.encryptedPassword = "";
        }

        int win = correlationWindowMinutes != null ? correlationWindowMinutes : this.currentConfig.correlationWindowMinutes;
        next.correlationWindowMinutes = Math.max(5, Math.min(10_080, win));
        next.allowFuzzyOcrMatch = allowFuzzyOcrMatch != null ? allowFuzzyOcrMatch : this.currentConfig.allowFuzzyOcrMatch;
        next.updatedAt = Instant.now().toString();

        if (next.enabled) {
            if ("local".equals(next.sourceType)) {
                UffSmbConnector.validateSafeLocalRoot(next.localPath);
            } else {
                UffSmbConnector.parseSmbTarget(next.shareUrl, next.subPath);
            }
        }

        saveConfigToDisk(next);
        this.currentConfig = next;
        this.lastRefreshCompletedMs = 0L;
        this.metadataLru.clear();

        boolean refreshTriggered = false;
        if (next.enabled) {
            if (asyncRefresh) {
                refreshTriggered = triggerAsyncRefresh(true);
            } else {
                refreshIndex(true);
            }
        } else {
            this.lastError = "";
            shutdownIndexExecutor();
            this.shardStore.clearMemory();
        }
        return getAdminStatus(refreshTriggered);
    }

    public synchronized Map<String, Object> resetToDisabled() throws IOException {
        this.currentConfig = new PersistedUffConfig();
        shutdownIndexExecutor();
        this.metadataLru.clear();
        this.shardStore.deleteAllOnDisk();
        Files.deleteIfExists(uffDir.resolve(CONFIG_FILE_NAME));
        Files.deleteIfExists(uffDir.resolve(LEGACY_INDEX_CACHE_GZ_FILE_NAME));
        Files.deleteIfExists(uffDir.resolve(LEGACY_INDEX_CACHE_FILE_NAME));
        this.lastRefreshCompletedMs = 0L;
        this.lastRefreshDurationMs = 0L;
        this.lastRefreshAtIso = "";
        this.lastError = "";
        this.lastDiscoveryTruncated = false;
        this.lastDiscoveredTotal = 0;
        this.lastMaxFilesLimit = UffSmbConnector.resolveMaxDiscoveredFiles();
        this.lastRefreshSkippedDirs = 0;
        this.lastRefreshWalkedDirs = 0;
        this.lastRefreshParsedCount = 0;
        return getAdminStatus();
    }

    public synchronized void shutdown() {
        shutdownIndexExecutor();
    }

    public boolean isIndexingInProgress() {
        return indexingInProgress.get();
    }

    long effectiveFreshnessTtlMs() {
        long durationMs = Math.max(0L, lastRefreshDurationMs);
        return Math.max(INDEX_FRESHNESS_TTL_MS, Math.min(MAX_ADAPTIVE_FRESHNESS_TTL_MS, durationMs * 4L));
    }

    void setLastRefreshTimingForTest(long completedMs, long durationMs) {
        this.lastRefreshCompletedMs = completedMs;
        this.lastRefreshDurationMs = Math.max(0L, durationMs);
    }

    public boolean triggerAsyncRefresh(boolean force) {
        PersistedUffConfig cfg = this.currentConfig;
        if (!cfg.enabled) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (!force && (now - lastRefreshCompletedMs) < effectiveFreshnessTtlMs() && shardStore.totalIndexed() > 0) {
            return false;
        }
        if (!indexingInProgress.compareAndSet(false, true)) {
            if (force) {
                pendingForceRerun = true;
                pendingRerun.set(true);
            }
            return true;
        }
        ExecutorService exec = getOrCreateIndexExecutor();
        if (exec == null) {
            indexingInProgress.set(false);
            return false;
        }
        try {
            exec.submit(() -> runCoalescedBackgroundRefresh(force));
            return true;
        } catch (RejectedExecutionException rejected) {
            indexingInProgress.set(false);
            return false;
        }
    }

    private void runCoalescedBackgroundRefresh(boolean initialForce) {
        boolean runForce = initialForce;
        try {
            while (true) {
                if (!this.currentConfig.enabled || Thread.currentThread().isInterrupted()) {
                    break;
                }
                try {
                    refreshIndex(runForce);
                } catch (Exception e) {
                    logger.warn("Cargo UFF background refresh reported warning: {}", e.getMessage());
                }
                if (pendingRerun.compareAndSet(true, false)) {
                    runForce = pendingForceRerun;
                    pendingForceRerun = false;
                } else {
                    break;
                }
            }
        } finally {
            indexingInProgress.set(false);
            if (pendingRerun.compareAndSet(true, false) && this.currentConfig.enabled) {
                boolean nextForce = pendingForceRerun;
                pendingForceRerun = false;
                triggerAsyncRefresh(nextForce);
            }
        }
    }

    private ExecutorService getOrCreateIndexExecutor() {
        synchronized (executorLock) {
            if (!this.currentConfig.enabled) {
                return null;
            }
            if (indexExecutor == null || indexExecutor.isShutdown()) {
                indexExecutor = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "OSCAR-uff-indexer");
                    t.setDaemon(true);
                    return t;
                });
            }
            return indexExecutor;
        }
    }

    private void shutdownIndexExecutor() {
        pendingRerun.set(false);
        pendingForceRerun = false;
        ExecutorService toStop;
        synchronized (executorLock) {
            toStop = indexExecutor;
            indexExecutor = null;
        }
        if (toStop != null) {
            toStop.shutdownNow();
        }
    }

    /**
     * Tests connectivity against candidate (or saved) SMB/local settings without mutating
     * saved configuration unless requested, returning diagnostic latency and archive counts.
     */
    public Map<String, Object> testConnection(
            String sourceType,
            String shareUrl,
            String subPath,
            String localPath,
            String domain,
            String username,
            String candidatePasswordOrNull
    ) throws Exception {
        long t0 = System.nanoTime();
        String effType = (sourceType != null && !sourceType.isBlank())
                ? ("local".equalsIgnoreCase(sourceType) ? "local" : "smb")
                : this.currentConfig.sourceType;
        String effShareUrl = (shareUrl != null && !shareUrl.isBlank()) ? shareUrl.trim() : this.currentConfig.shareUrl;
        String effSubPath = subPath != null ? UffSmbConnector.sanitizeRelativeSubPath(subPath) : this.currentConfig.subPath;
        String effLocalPath = (localPath != null && !localPath.isBlank()) ? localPath.trim() : this.currentConfig.localPath;
        String effDomain = domain != null ? domain.trim() : this.currentConfig.domain;
        String effUser = username != null ? username.trim() : this.currentConfig.username;
        String effPass;
        if (candidatePasswordOrNull != null && !candidatePasswordOrNull.isEmpty()) {
            effPass = candidatePasswordOrNull;
        } else if (this.currentConfig.encryptedPassword != null && !this.currentConfig.encryptedPassword.isEmpty()) {
            if ("smb".equals(effType) && !isSameSavedSmbEndpoint(effShareUrl, effSubPath)) {
                throw new IllegalArgumentException(
                        "Saved SMB password cannot be reused when testing a different SMB host, port, or share; supply the password explicitly.");
            }
            effPass = decryptSecret(this.currentConfig.encryptedPassword);
        } else {
            effPass = "";
        }

        UffDiscoveryResult discovery;
        List<RemoteUffFileEntry> discovered;
        String targetDisplay;
        UffCaseMetadata sampleParsed = null;

        if ("local".equals(effType)) {
            Path root = UffSmbConnector.validateSafeLocalRoot(effLocalPath);
            targetDisplay = root.toString();
            discovery = UffSmbConnector.discoverLocalUffFiles(root);
            discovered = discovery.entries();
            if (!discovered.isEmpty()) {
                RemoteUffFileEntry first = discovered.get(0);
                Path f = UffSmbConnector.resolveContainedLocalUffFile(root, first.relativePath());
                try (UffSeekableSource src = UffSeekableSource.fromLocalPath(f)) {
                    sampleParsed = WcoUffParser.parseArchiveMetadata(
                            UffZipReader.open(src), first.fileName(), first.relativePath(), first.sizeBytes(), first.mtimeMillis());
                }
            }
        } else {
            ParsedSmbEndpoint ep = UffSmbConnector.parseSmbTarget(effShareUrl, effSubPath);
            targetDisplay = ep.displayShareUrl();
            try (SmbSessionHandle handle = UffSmbConnector.connectSmb(ep, effDomain, effUser, effPass)) {
                discovery = UffSmbConnector.discoverSmbUffFiles(handle);
                discovered = discovery.entries();
                if (!discovered.isEmpty()) {
                    RemoteUffFileEntry first = discovered.get(0);
                    try (UffSeekableSource src = UffSmbConnector.openSmbUffFile(handle, first.relativePath(), first.sizeBytes(), false)) {
                        sampleParsed = WcoUffParser.parseArchiveMetadata(
                                UffZipReader.open(src), first.fileName(), first.relativePath(), first.sizeBytes(), first.mtimeMillis());
                    }
                }
            }
        }

        long elapsedMs = TimeUnitNanosToMillis(System.nanoTime() - t0);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put("sourceType", effType);
        res.put("target", targetDisplay);
        res.put("discoveredUffCount", discovered.size());
        res.put("truncated", discovery.truncated());
        res.put("discoveredTotal", discovery.discoveredTotal());
        res.put("maxIndexedFiles", discovery.maxFilesLimit());
        res.put("latencyMs", elapsedMs);
        if (sampleParsed != null) {
            res.put("sampleUffUuid", sampleParsed.uffUuid());
            res.put("sampleUffVersion", sampleParsed.uffVersion());
            res.put("sampleScannerId", sampleParsed.scannerId());
        }
        return res;
    }

    public void refreshIndex(boolean force) throws IOException {
        refreshIndex(force, System.currentTimeMillis());
    }

    void refreshIndex(boolean force, long nowMs) throws IOException {
        PersistedUffConfig cfg = this.currentConfig;
        if (!cfg.enabled) {
            return;
        }
        if (!force && (nowMs - lastRefreshCompletedMs) < effectiveFreshnessTtlMs() && shardStore.totalIndexed() > 0) {
            return;
        }
        if (!force && !refreshLock.tryLock()) {
            // Another request is already refreshing; return existing index without stalling caller
            return;
        }
        if (force) {
            refreshLock.lock();
        }
        long t0 = System.nanoTime();
        try {
            if (!force && (nowMs - lastRefreshCompletedMs) < effectiveFreshnessTtlMs() && shardStore.totalIndexed() > 0) {
                return;
            }
            int maxFiles = UffSmbConnector.resolveMaxDiscoveredFiles();
            Map<String, CachedDirState> prevDirs = force ? Map.of() : shardStore.dirStates();
            Map<String, UffSummaryRecord> hotByRelPath = shardStore.snapshotHotByRelativePath();
            Map<String, UffSummaryRecord> coldByRelPath = null;
            boolean coldLoaded = false;

            List<UffSummaryRecord> walkedSummaries = new ArrayList<>();
            int parsedCount = 0;
            UffDiscoveryResult discovery;

            if ("local".equals(cfg.sourceType)) {
                Path root = UffSmbConnector.validateSafeLocalRoot(cfg.localPath);
                discovery = UffSmbConnector.discoverLocalUffFiles(root, maxFiles, prevDirs, force, nowMs);
                this.lastDiscoveredTotal = discovery.discoveredTotal();
                this.lastDiscoveryTruncated = discovery.truncated();
                this.lastMaxFilesLimit = discovery.maxFilesLimit();
                for (RemoteUffFileEntry entry : discovery.entries()) {
                    UffSummaryRecord existing = hotByRelPath.get(entry.relativePath());
                    if (existing == null && shardStore.hasColdShards()) {
                        if (!coldLoaded) {
                            coldByRelPath = shardStore.loadWalkableColdRecordsByRelativePath(discovery.skippedDirs());
                            coldLoaded = true;
                        }
                        if (coldByRelPath != null) {
                            existing = coldByRelPath.get(entry.relativePath());
                        }
                    }
                    if (existing != null
                            && existing.archiveSizeBytes() == entry.sizeBytes()
                            && existing.archiveMtimeMillis() == entry.mtimeMillis()) {
                        walkedSummaries.add(existing);
                        continue;
                    }
                    try {
                        Path file = UffSmbConnector.resolveContainedLocalUffFile(root, entry.relativePath());
                        try (UffSeekableSource src = UffSeekableSource.fromLocalPath(file)) {
                            UffCaseMetadata parsed = WcoUffParser.parseArchiveMetadata(
                                    UffZipReader.open(src),
                                    entry.fileName(),
                                    entry.relativePath(),
                                    entry.sizeBytes(),
                                    entry.mtimeMillis()
                            );
                            UffSummaryRecord summary = UffSummaryRecord.fromMetadata(parsed);
                            metadataLru.put(summary.metadataLruKey(), parsed);
                            walkedSummaries.add(summary);
                            parsedCount++;
                        }
                    } catch (Exception ex) {
                        logger.warn("Skipping malformed local UFF file '{}': {}", entry.relativePath(), ex.getMessage());
                    }
                }
            } else {
                ParsedSmbEndpoint ep = UffSmbConnector.parseSmbTarget(cfg.shareUrl, cfg.subPath);
                String pass = decryptSecret(cfg.encryptedPassword);
                try (SmbSessionHandle handle = smbOperations.connect(ep, cfg.domain, cfg.username, pass)) {
                    discovery = smbOperations.discover(handle, maxFiles, prevDirs, force, nowMs);
                    this.lastDiscoveredTotal = discovery.discoveredTotal();
                    this.lastDiscoveryTruncated = discovery.truncated();
                    this.lastMaxFilesLimit = discovery.maxFilesLimit();
                    for (RemoteUffFileEntry entry : discovery.entries()) {
                        UffSummaryRecord existing = hotByRelPath.get(entry.relativePath());
                        if (existing == null && shardStore.hasColdShards()) {
                            if (!coldLoaded) {
                                coldByRelPath = shardStore.loadWalkableColdRecordsByRelativePath(discovery.skippedDirs());
                                coldLoaded = true;
                            }
                            if (coldByRelPath != null) {
                                existing = coldByRelPath.get(entry.relativePath());
                            }
                        }
                        if (existing != null
                                && existing.archiveSizeBytes() == entry.sizeBytes()
                                && existing.archiveMtimeMillis() == entry.mtimeMillis()) {
                            walkedSummaries.add(existing);
                            continue;
                        }
                        try (UffSeekableSource src = smbOperations.openFile(handle, entry)) {
                            UffCaseMetadata parsed = WcoUffParser.parseArchiveMetadata(
                                    UffZipReader.open(src),
                                    entry.fileName(),
                                    entry.relativePath(),
                                    entry.sizeBytes(),
                                    entry.mtimeMillis()
                            );
                            UffSummaryRecord summary = UffSummaryRecord.fromMetadata(parsed);
                            metadataLru.put(summary.metadataLruKey(), parsed);
                            walkedSummaries.add(summary);
                            parsedCount++;
                        } catch (Exception ex) {
                            if (isFatalSmbTransportFailure(ex) || !smbOperations.isShareConnected(handle)) {
                                logger.warn("Aborting Cargo UFF SMB refresh after transport/session failure at '{}': {}",
                                        entry.relativePath(), ex.getMessage());
                                throw (ex instanceof IOException ioe)
                                        ? ioe
                                        : new IOException("SMB session dropped while indexing '"
                                                + entry.relativePath() + "': " + ex.getMessage(), ex);
                            }
                            logger.warn("Skipping unreadable SMB UFF file '{}': {}", entry.relativePath(), ex.getMessage());
                        }
                    }
                }
            }

            shardStore.commitIncrementalRefresh(walkedSummaries, discovery.skippedDirs(), discovery.observedDirStates());
            this.lastDiscoveryTruncated = discovery.truncated();
            this.lastDiscoveredTotal = discovery.discoveredTotal();
            this.lastMaxFilesLimit = discovery.maxFilesLimit();
            this.lastRefreshSkippedDirs = discovery.skippedDirs().size();
            this.lastRefreshWalkedDirs = discovery.walkedDirs().size();
            this.lastRefreshParsedCount = parsedCount;
            this.lastRefreshCompletedMs = nowMs;
            this.lastRefreshDurationMs = TimeUnitNanosToMillis(System.nanoTime() - t0);
            this.lastRefreshAtIso = Instant.ofEpochMilli(nowMs).toString();
            this.lastError = "";
        } catch (Exception e) {
            this.lastError = e.getMessage() != null ? e.getMessage() : "Failed refreshing Cargo UFF share";
            throw (e instanceof IOException ioe) ? ioe : new IOException(this.lastError, e);
        } finally {
            refreshLock.unlock();
        }
    }

    /**
     * Classifies whether an exception thrown while opening or reading an SMB {@code .uff} archive
     * indicates a broken SMB transport/session/share (which must abort indexing fail-closed without
     * committing {@code observedDirStates}) versus a single corrupt or inaccessible archive file.
     */
    static boolean isFatalSmbTransportFailure(Throwable ex) {
        if (ex == null) {
            return false;
        }
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Throwable> queue = new ArrayDeque<>();
        queue.add(ex);
        while (!queue.isEmpty()) {
            Throwable cur = queue.poll();
            if (cur == null || !visited.add(cur)) {
                continue;
            }
            if (cur instanceof TransportException
                    || cur instanceof SocketException
                    || cur instanceof ClosedChannelException) {
                return true;
            }
            if (cur instanceof SMBApiException apiEx) {
                NtStatus status = apiEx.getStatus();
                if (status != null && FATAL_SMB_SESSION_STATUSES.contains(status)) {
                    return true;
                }
            } else if (cur instanceof SMBRuntimeException) {
                return true;
            }
            String msg = cur.getMessage();
            if (msg != null && !msg.isEmpty()) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("diskshare has already been closed")
                        || lower.contains("connection reset")
                        || lower.contains("broken pipe")
                        || lower.contains("session has been closed")
                        || lower.contains("transportexception")
                        || lower.contains("share has already been closed")
                        || lower.contains("connection has been closed")) {
                    return true;
                }
            }
            if (cur.getCause() != null) {
                queue.add(cur.getCause());
            }
            for (Throwable sup : cur.getSuppressed()) {
                if (sup != null) {
                    queue.add(sup);
                }
            }
        }
        return false;
    }

    public Map<String, Object> search(
            String uffIdOrPath,
            String vehicleId,
            String scannerId,
            String nearTimeIso,
            Integer windowMinutesOverride,
            Boolean allowFuzzyOverride,
            Integer limitOverride
    ) {
        PersistedUffConfig cfg = this.currentConfig;
        int limit = limitOverride != null ? Math.max(1, Math.min(200, limitOverride)) : 60;
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("enabled", cfg.enabled);
        if (!cfg.enabled) {
            resp.put("matches", List.of());
            resp.put("totalMatches", 0);
            resp.put("resultsLimit", limit);
            resp.put("resultsTruncated", false);
            resp.put("scanners", List.of());
            return resp;
        }

        long now = System.currentTimeMillis();
        if ((now - lastRefreshCompletedMs) >= effectiveFreshnessTtlMs() || shardStore.totalIndexed() == 0) {
            triggerAsyncRefresh(false);
        }

        boolean fuzzy = allowFuzzyOverride != null ? allowFuzzyOverride : cfg.allowFuzzyOcrMatch;
        int windowMin = windowMinutesOverride != null ? windowMinutesOverride : cfg.correlationWindowMinutes;
        Long refEpochMs = parseInstantOrNull(nearTimeIso);

        String extractedUuid = WcoUffParser.extractUffUuidFromInput(uffIdOrPath);
        String normVehicle = extractedUuid.isEmpty()
                ? VehicleIncidentAggregator.normalizeVehicleId(vehicleId != null ? vehicleId : "")
                : "";
        String scannerFilter = extractedUuid.isEmpty() && scannerId != null ? scannerId.trim() : "";

        UffShardIndexStore.SearchOutcome outcome = shardStore.search(
                extractedUuid,
                normVehicle,
                scannerFilter,
                refEpochMs,
                windowMin,
                fuzzy,
                limit
        );

        resp.put("matches", outcome.matches());
        resp.put("totalMatches", outcome.totalMatches());
        resp.put("resultsLimit", limit);
        resp.put("resultsTruncated", outcome.totalMatches() > limit);
        int totalIndexed = shardStore.totalIndexed();
        boolean indexing = indexingInProgress.get();
        resp.put("totalIndexed", totalIndexed);
        resp.put("indexing", indexing);
        resp.put("initialIndexing", indexing && totalIndexed == 0);
        resp.put("truncated", lastDiscoveryTruncated);
        resp.put("discoveredTotal", lastDiscoveredTotal);
        resp.put("maxIndexedFiles", lastMaxFilesLimit);
        resp.put("scanners", shardStore.allScanners());
        resp.put("lastRefreshAt", lastRefreshAtIso);
        resp.put("lastError", lastError);
        return resp;
    }

    public UffCaseMetadata getCaseMetadata(String rawUffUuid, String bucketKey) throws IOException {
        if (bucketKey != null && !bucketKey.isBlank()) {
            return inspectBucketUff(bucketKey);
        }
        UffSummaryRecord summary = resolveSummary(rawUffUuid);
        String lruKey = summary.metadataLruKey();
        UffCaseMetadata cached = metadataLru.get(lruKey);
        if (cached != null) {
            return cached;
        }
        UffCaseMetadata loaded = loadFullMetadataForSummary(summary);
        metadataLru.put(lruKey, loaded);
        return loaded;
    }

    private UffSummaryRecord resolveSummary(String rawUffUuid) throws IOException {
        String uuid = WcoUffParser.extractUffUuidFromInput(rawUffUuid);
        if (uuid.isEmpty() && rawUffUuid != null) {
            uuid = rawUffUuid.trim().toLowerCase(Locale.ROOT);
        }
        if (uuid.isEmpty()) {
            throw new IllegalArgumentException("Missing UFF UUID or bucketKey");
        }
        UffSummaryRecord summary = shardStore.findSummaryByUuid(uuid);
        if (summary == null && currentConfig.enabled) {
            refreshIndex(false);
            summary = shardStore.findSummaryByUuid(uuid);
        }
        if (summary == null) {
            throw new IOException("Cargo UFF package not found: " + uuid);
        }
        return summary;
    }

    private UffCaseMetadata loadFullMetadataForSummary(UffSummaryRecord summary) throws IOException {
        PersistedUffConfig cfg = this.currentConfig;
        if (!cfg.enabled) {
            throw new IOException("Cargo UFF share integration is disabled");
        }
        if ("local".equals(cfg.sourceType)) {
            Path root = UffSmbConnector.validateSafeLocalRoot(cfg.localPath);
            Path file = UffSmbConnector.resolveContainedLocalUffFile(root, summary.relativePath());
            try (UffSeekableSource src = UffSeekableSource.fromLocalPath(file)) {
                return WcoUffParser.parseArchiveMetadata(
                        UffZipReader.open(src),
                        summary.archiveFileName(),
                        summary.relativePath(),
                        summary.archiveSizeBytes(),
                        summary.archiveMtimeMillis()
                );
            }
        }
        ParsedSmbEndpoint ep = UffSmbConnector.parseSmbTarget(cfg.shareUrl, cfg.subPath);
        String pass = decryptSecret(cfg.encryptedPassword);
        try (SmbSessionHandle handle = UffSmbConnector.connectSmb(ep, cfg.domain, cfg.username, pass);
             UffSeekableSource src = UffSmbConnector.openSmbUffFile(
                     handle, summary.relativePath(), summary.archiveSizeBytes(), false)) {
            return WcoUffParser.parseArchiveMetadata(
                    UffZipReader.open(src),
                    summary.archiveFileName(),
                    summary.relativePath(),
                    summary.archiveSizeBytes(),
                    summary.archiveMtimeMillis()
            );
        }
    }

    public void streamEntryToResponse(
            String rawUffUuid,
            String bucketKey,
            String entryName,
            HttpServletRequest req,
            HttpServletResponse resp
    ) throws IOException {
        String cleanEntry = UffZipReader.sanitizeEntryName(entryName);
        if (cleanEntry.isEmpty()) {
            resp.sendError(HttpServletResponse.SC_BAD_REQUEST, "Missing UFF entry parameter");
            return;
        }

        try (UffSeekableSource src = openArchiveSource(rawUffUuid, bucketKey)) {
            UffZipReader zip = UffZipReader.open(src);
            UffZipReader.ZipEntryMeta entryMeta = zip.getEntry(cleanEntry);
            if (entryMeta == null || entryMeta.directory()) {
                resp.sendError(HttpServletResponse.SC_NOT_FOUND, "UFF archive entry not found: " + cleanEntry);
                return;
            }

            String etag = "\"" + Integer.toHexString(entryMeta.crc32()) + "-" + entryMeta.uncompressedSize() + "\"";
            String inm = req.getHeader("If-None-Match");
            if (etag.equals(inm)) {
                resp.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
                resp.setHeader("ETag", etag);
                return;
            }

            String contentType = resolveContentType(cleanEntry);
            resp.setStatus(HttpServletResponse.SC_OK);
            resp.setContentType(contentType);
            resp.setHeader("ETag", etag);
            resp.setHeader("Cache-Control", "private, max-age=3600");
            resp.setHeader("X-Content-Type-Options", "nosniff");
            if (UploadPolicy.isActiveScriptableContent(cleanEntry, contentType)) {
                resp.setHeader("Content-Security-Policy", UploadPolicy.SANDBOX_CSP);
                resp.setHeader("Content-Disposition",
                        "attachment; filename=\"" + safeAttachmentFilename(cleanEntry) + "\"");
            }
            if (entryMeta.uncompressedSize() >= 0 && entryMeta.uncompressedSize() <= Integer.MAX_VALUE) {
                resp.setContentLengthLong(entryMeta.uncompressedSize());
            }
            zip.streamEntry(entryMeta, resp.getOutputStream(), MAX_STREAM_ENTRY_BYTES);
            resp.flushBuffer();
        }
    }

    /**
     * Zero-download adjudication staging: creates a compact {@code .uffref.json} reference in
     * {@code buckets/adjudication} (plus any lightweight embedded {@code .n42} radiation spectrum
     * and {@code manifest.pdf}) directly on the server so operators do not have to download and
     * re-upload multi-megabyte {@code .uff} archives through the browser.
     */
    public Map<String, Object> stageForAdjudication(String rawUffUuid) throws Exception {
        IBucketStore store = bucketStoreSupplier != null ? bucketStoreSupplier.get() : null;
        if (store == null) {
            throw new IllegalStateException("OSCAR BucketStore is unavailable");
        }
        UffCaseMetadata meta = getCaseMetadata(rawUffUuid, null);
        if (!WcoUffParser.isSafeUffId(meta.uffUuid())) {
            throw new IllegalArgumentException("Unsafe UFF identifier rejected during adjudication staging");
        }
        String bucket = Constants.ADJUDICATION_BUCKET;

        String refKey = "uff-link-" + meta.uffUuid() + ".uffref.json";
        Map<String, Object> refPayload = new LinkedHashMap<>();
        refPayload.put("schema", "oscar-cargo-uff-reference-v1");
        refPayload.put("uffUuid", meta.uffUuid());
        refPayload.put("uffVersion", meta.uffVersion());
        refPayload.put("archiveFileName", meta.archiveFileName());
        refPayload.put("relativePath", meta.relativePath());
        refPayload.put("scannerId", meta.scannerId());
        refPayload.put("scanTimestamp", meta.scanTimestamp());
        refPayload.put("containerNum", meta.containerNum());
        refPayload.put("frontPlateNum", meta.frontPlateNum());
        refPayload.put("displayVehicleIds", meta.allDisplayVehicleIds());
        if (meta.declaration() != null) {
            refPayload.put("hsCode", meta.declaration().hsCode());
            refPayload.put("goodsDescription", meta.declaration().goodsDescription());
        }
        refPayload.put("linkedAt", Instant.now().toString());

        byte[] refBytes = GSON.toJson(refPayload).getBytes(StandardCharsets.UTF_8);
        Map<String, String> jsonMeta = Map.of("Content-Type", "application/json");
        UploadPolicy.validateUpload(refKey, jsonMeta);

        byte[] pdfBytes = null;
        String pdfKey = null;
        Map<String, String> pdfMeta = Map.of("Content-Type", "application/pdf");

        byte[] n42Bytes = null;
        String n42FileName = "";
        String n42ContentBase64 = "";
        Map<String, String> xmlMeta = Map.of("Content-Type", "application/xml");

        // Validate-before-persist: extract and strictly validate manifest PDF magic header and N42 XML
        // BEFORE calling bucketStore.putObject(...) for any staged artifact.
        try (UffSeekableSource src = openArchiveSource(meta.uffUuid(), null)) {
            UffZipReader zip = UffZipReader.open(src);

            if (!meta.manifestEntryPath().isEmpty()) {
                pdfBytes = zip.readEntryBytesBounded(meta.manifestEntryPath(), MAX_EXTRACT_MANIFEST_BYTES);
                validatePdfMagicHeader(pdfBytes, meta.manifestEntryPath());
                pdfKey = "uff-manifest-" + meta.uffUuid() + ".pdf";
                UploadPolicy.validateUpload(pdfKey, pdfMeta);
            }

            if (!meta.radiationFiles().isEmpty()) {
                var rad = meta.radiationFiles().get(0);
                n42Bytes = zip.readEntryBytesBounded(rad.entryPath(), MAX_EXTRACT_N42_BYTES);
                RADHelper.validateN42Xml(n42Bytes);
                n42FileName = "uff-spectrum-" + meta.uffUuid() + ".n42";
                UploadPolicy.validateUpload(n42FileName, xmlMeta);
                n42ContentBase64 = Base64.getEncoder().encodeToString(n42Bytes);
            }
        }

        if (!store.bucketExists(bucket)) {
            store.createBucket(bucket);
        }

        store.putObject(bucket, refKey, new ByteArrayInputStream(refBytes), jsonMeta);
        String refUri = store.getRelativeResourceURI(bucket, refKey);

        List<String> allStagedUris = new ArrayList<>();
        allStagedUris.add(refUri);

        String manifestUri = "";
        if (pdfBytes != null && pdfKey != null) {
            store.putObject(bucket, pdfKey, new ByteArrayInputStream(pdfBytes), pdfMeta);
            manifestUri = store.getRelativeResourceURI(bucket, pdfKey);
            allStagedUris.add(manifestUri);
        }

        String n42Uri = "";
        if (n42Bytes != null && !n42FileName.isEmpty()) {
            store.putObject(bucket, n42FileName, new ByteArrayInputStream(n42Bytes), xmlMeta);
            n42Uri = store.getRelativeResourceURI(bucket, n42FileName);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("uffUuid", meta.uffUuid());
        out.put("referenceKey", refKey);
        out.put("referenceUri", refUri);
        out.put("manifestUri", manifestUri);
        out.put("n42Uri", n42Uri);
        out.put("n42FileName", n42FileName);
        out.put("n42ContentBase64", n42ContentBase64);
        out.put("stagedUris", allStagedUris);
        out.put("caseMetadata", meta);
        return out;
    }

    private static void validatePdfMagicHeader(byte[] pdfBytes, String entryPath) {
        if (pdfBytes == null
                || pdfBytes.length < 5
                || pdfBytes[0] != '%'
                || pdfBytes[1] != 'P'
                || pdfBytes[2] != 'D'
                || pdfBytes[3] != 'F'
                || pdfBytes[4] != '-') {
            throw new IllegalArgumentException(
                    "Invalid UFF manifest PDF payload (missing %PDF- magic header): " + entryPath);
        }
    }

    private UffCaseMetadata inspectBucketUff(String rawBucketKey) throws IOException {
        Path file = resolveAdjudicationBucketFile(rawBucketKey);
        if (rawBucketKey.toLowerCase(Locale.ROOT).endsWith(".uffref.json")) {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            @SuppressWarnings("unchecked")
            Map<String, Object> ref = GSON.fromJson(json, Map.class);
            Object uuidObj = ref != null ? ref.get("uffUuid") : null;
            if (uuidObj instanceof String u && !u.isBlank()) {
                return getCaseMetadata(u, null);
            }
            throw new IOException("Invalid .uffref.json descriptor: " + rawBucketKey);
        }
        try (UffSeekableSource src = UffSeekableSource.fromLocalPath(file)) {
            return WcoUffParser.parseArchiveMetadata(
                    UffZipReader.open(src),
                    file.getFileName().toString(),
                    rawBucketKey,
                    Files.size(file),
                    Files.getLastModifiedTime(file).toMillis()
            );
        }
    }

    private UffSeekableSource openArchiveSource(String rawUffUuid, String bucketKey) throws IOException {
        if (bucketKey != null && !bucketKey.isBlank()) {
            Path file = resolveAdjudicationBucketFile(bucketKey);
            if (bucketKey.toLowerCase(Locale.ROOT).endsWith(".uffref.json")) {
                String json = Files.readString(file, StandardCharsets.UTF_8);
                @SuppressWarnings("unchecked")
                Map<String, Object> ref = GSON.fromJson(json, Map.class);
                Object uuidObj = ref != null ? ref.get("uffUuid") : null;
                if (uuidObj instanceof String u && !u.isBlank()) {
                    return openArchiveSource(u, null);
                }
                throw new IOException("Invalid .uffref.json descriptor");
            }
            return UffSeekableSource.fromLocalPath(file);
        }

        UffSummaryRecord summary = resolveSummary(rawUffUuid);
        PersistedUffConfig cfg = this.currentConfig;
        if (!cfg.enabled) {
            throw new IOException("Cargo UFF share integration is disabled");
        }
        if ("local".equals(cfg.sourceType)) {
            Path root = UffSmbConnector.validateSafeLocalRoot(cfg.localPath);
            Path file = UffSmbConnector.resolveContainedLocalUffFile(root, summary.relativePath());
            return UffSeekableSource.fromLocalPath(file);
        }
        ParsedSmbEndpoint ep = UffSmbConnector.parseSmbTarget(cfg.shareUrl, cfg.subPath);
        String pass = decryptSecret(cfg.encryptedPassword);
        SmbSessionHandle handle = UffSmbConnector.connectSmb(ep, cfg.domain, cfg.username, pass);
        return UffSmbConnector.openSmbUffFile(handle, summary.relativePath(), summary.archiveSizeBytes(), true);
    }

    private Path resolveAdjudicationBucketFile(String rawKey) throws IOException {
        IBucketStore store = bucketStoreSupplier != null ? bucketStoreSupplier.get() : null;
        if (store == null) {
            throw new IOException("BucketStore is unavailable");
        }
        String norm = rawKey.replace('\\', '/').trim();
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        String prefix = Constants.ADJUDICATION_BUCKET + "/";
        if (norm.startsWith(prefix)) {
            norm = norm.substring(prefix.length());
        }
        String safeKey = UffSmbConnector.sanitizeRelativeSubPath(norm);
        if (safeKey.isEmpty()) {
            throw new SecurityException("Invalid bucket key");
        }
        try {
            String rawResolved = store.getResourceURI(Constants.ADJUDICATION_BUCKET, safeKey);
            Path resolved = (rawResolved != null && !rawResolved.isBlank()) ? java.nio.file.Paths.get(rawResolved) : null;
            if (resolved == null || !Files.isRegularFile(resolved) || Files.isSymbolicLink(resolved)) {
                throw new IOException("Uploaded UFF file not found in adjudication bucket: " + safeKey);
            }
            return resolved;
        } catch (IOException ioe) {
            throw ioe;
        } catch (Exception e) {
            throw new IOException("Unable to resolve adjudication bucket object '" + safeKey + "': " + e.getMessage(), e);
        }
    }

    private boolean isSameSavedSmbEndpoint(String candidateShareUrl, String candidateSubPath) {
        if (this.currentConfig == null
                || !"smb".equals(this.currentConfig.sourceType)
                || this.currentConfig.shareUrl == null
                || this.currentConfig.shareUrl.isBlank()
                || candidateShareUrl == null
                || candidateShareUrl.isBlank()) {
            return false;
        }
        try {
            ParsedSmbEndpoint saved = UffSmbConnector.parseSmbTarget(this.currentConfig.shareUrl, this.currentConfig.subPath);
            ParsedSmbEndpoint candidate = UffSmbConnector.parseSmbTarget(candidateShareUrl, candidateSubPath);
            return saved.host().equalsIgnoreCase(candidate.host())
                    && saved.port() == candidate.port()
                    && saved.shareName().equalsIgnoreCase(candidate.shareName());
        } catch (Exception e) {
            return false;
        }
    }

    private static String safeAttachmentFilename(String entryPath) {
        String name = entryPath == null ? "" : entryPath.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= 0x20 && c != 0x7F && c != '"' && c != '\\' && c != ';') {
                sb.append(c);
            }
        }
        String cleaned = sb.toString().trim();
        return cleaned.isEmpty() ? "entry.bin" : cleaned;
    }

    private static String resolveContentType(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".svg") || lower.endsWith(".svgz")) return "image/svg+xml";
        if (lower.endsWith(".tif") || lower.endsWith(".tiff")) return "image/tiff";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".xml") || lower.endsWith(".n42")) return "application/xml;charset=utf-8";
        return "application/octet-stream";
    }

    private static Long parseInstantOrNull(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(iso.trim()).toEpochMilli();
        } catch (Exception e) {
            return null;
        }
    }

    private static long TimeUnitNanosToMillis(long nanos) {
        return Math.max(0L, nanos / 1_000_000L);
    }

    private static PersistedUffConfig sanitizeConfigFields(PersistedUffConfig c) {
        c.sourceType = "local".equalsIgnoreCase(c.sourceType) ? "local" : "smb";
        c.shareUrl = c.shareUrl != null ? c.shareUrl.trim() : "";
        c.subPath = UffSmbConnector.sanitizeRelativeSubPath(c.subPath);
        c.localPath = c.localPath != null ? c.localPath.trim() : "";
        c.domain = c.domain != null ? c.domain.trim() : "";
        c.username = c.username != null ? c.username.trim() : "";
        c.encryptedPassword = c.encryptedPassword != null ? c.encryptedPassword.trim() : "";
        c.correlationWindowMinutes = Math.max(5, Math.min(10_080, c.correlationWindowMinutes > 0 ? c.correlationWindowMinutes : 60));
        c.updatedAt = c.updatedAt != null ? c.updatedAt : "";
        return c;
    }

    private void saveConfigToDisk(PersistedUffConfig cfg) throws IOException {
        EmlArchiveExtractor.ensurePrivateDirectory(uffDir);
        writeAtomicallyPrivate(uffDir.resolve(CONFIG_FILE_NAME), GSON.toJson(cfg).getBytes(StandardCharsets.UTF_8));
    }

    private void loadOrMigrateIndexFromDisk() {
        if (shardStore.hasManifestOnDisk() && shardStore.loadFromDisk()) {
            return;
        }
        Path legacyGz = uffDir.resolve(LEGACY_INDEX_CACHE_GZ_FILE_NAME);
        if (Files.isRegularFile(legacyGz, LinkOption.NOFOLLOW_LINKS)) {
            try (var in = new GZIPInputStream(new BufferedInputStream(
                    Files.newInputStream(legacyGz, LinkOption.NOFOLLOW_LINKS)));
                 var reader = new JsonReader(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)))) {
                List<UffSummaryRecord> migrated = readLegacyCacheSummaries(reader);
                shardStore.replaceAllAndPersist(migrated, Map.of());
                Files.deleteIfExists(legacyGz);
                Files.deleteIfExists(uffDir.resolve(LEGACY_INDEX_CACHE_FILE_NAME));
                logger.info("Migrated {} Cargo UFF records from legacy {} into sharded index",
                        migrated.size(), LEGACY_INDEX_CACHE_GZ_FILE_NAME);
                return;
            } catch (Exception e) {
                logger.warn("Ignoring unreadable legacy gzip Cargo UFF index cache at {}: {}", legacyGz, e.getMessage());
            }
        }
        Path legacyJson = uffDir.resolve(LEGACY_INDEX_CACHE_FILE_NAME);
        if (!Files.isRegularFile(legacyJson, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var reader = new JsonReader(new BufferedReader(new InputStreamReader(
                Files.newInputStream(legacyJson, LinkOption.NOFOLLOW_LINKS), StandardCharsets.UTF_8)))) {
            List<UffSummaryRecord> migrated = readLegacyCacheSummaries(reader);
            shardStore.replaceAllAndPersist(migrated, Map.of());
            Files.deleteIfExists(legacyJson);
            logger.info("Migrated {} Cargo UFF records from legacy {} into sharded index",
                    migrated.size(), LEGACY_INDEX_CACHE_FILE_NAME);
        } catch (Exception e) {
            logger.warn("Ignoring unreadable legacy Cargo UFF index cache at {}: {}", legacyJson, e.getMessage());
        }
    }

    private static List<UffSummaryRecord> readLegacyCacheSummaries(JsonReader reader) throws IOException {
        List<UffSummaryRecord> out = new ArrayList<>();
        reader.beginArray();
        while (reader.hasNext()) {
            LegacyCachedEntryRecord rec = CACHE_GSON.fromJson(reader, LegacyCachedEntryRecord.class);
            if (rec != null && rec.metadata() != null && rec.metadata().uffUuid() != null
                    && !rec.metadata().uffUuid().isEmpty()) {
                out.add(UffSummaryRecord.fromMetadata(rec.metadata()));
            }
        }
        reader.endArray();
        return out;
    }

    private SecretKey getOrCreateSecretKey() throws Exception {
        Path keyFile = uffDir.resolve(SECRET_KEY_FILE_NAME);
        if (Files.isRegularFile(keyFile)) {
            byte[] raw = Base64.getDecoder().decode(Files.readString(keyFile, StandardCharsets.UTF_8).trim());
            if (raw.length == 32) {
                return new SecretKeySpec(raw, "AES");
            }
        }
        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(256, RNG);
        SecretKey key = kg.generateKey();
        String b64 = Base64.getEncoder().encodeToString(key.getEncoded());
        EmlArchiveExtractor.ensurePrivateDirectory(uffDir);
        writeAtomicallyPrivate(keyFile, (b64 + "\n").getBytes(StandardCharsets.UTF_8));
        return key;
    }

    private String encryptSecret(String plaintext) throws Exception {
        if (plaintext == null || plaintext.isEmpty()) {
            return "";
        }
        SecretKey key = getOrCreateSecretKey();
        byte[] iv = new byte[12];
        RNG.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        return "v1:" + Base64.getEncoder().encodeToString(iv) + ":" + Base64.getEncoder().encodeToString(ct);
    }

    private String decryptSecret(String encoded) throws IOException {
        if (encoded == null || encoded.isEmpty()) {
            return "";
        }
        String[] parts = encoded.split(":", 3);
        if (parts.length != 3 || !"v1".equals(parts[0])) {
            throw new IOException("Malformed encrypted UFF credential token");
        }
        try {
            SecretKey key = getOrCreateSecretKey();
            byte[] iv = Base64.getDecoder().decode(parts[1]);
            byte[] ct = Base64.getDecoder().decode(parts[2]);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
        } catch (IOException ioe) {
            throw ioe;
        } catch (Exception e) {
            throw new IOException("Unable to decrypt stored UFF share password: " + e.getMessage(), e);
        }
    }

    private static void writeAtomicallyPrivate(Path dest, byte[] bytes) throws IOException {
        Path tmp = dest.resolveSibling("." + dest.getFileName() + ".tmp." + System.nanoTime());
        Files.write(tmp, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            Files.setPosixFilePermissions(tmp, EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException ignored) {
        }
        try {
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
