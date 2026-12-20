/*******************************************************************************
 * The contents of this file are subject to the Mozilla Public License, v. 2.0.
 * If a copy of the MPL was not distributed with this file, You can obtain one
 * at http://mozilla.org/MPL/2.0/.
 *******************************************************************************/

package com.botts.impl.service.bucket.filesystem;

import com.botts.impl.service.bucket.util.InvalidRequestException;
import com.botts.impl.service.bucket.util.ServiceErrors;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Cached host free-space guard for non-critical / external-upload buckets so untrusted
 * or bulk HTTP uploads fail closed with HTTP 507 Insufficient Storage before they can
 * starve PostgreSQL WAL, Parquet compaction, or OS logs.
 *
 * <p>Critical automated telemetry buckets ({@code dailyfiles}, {@code videos}, {@code reports},
 * {@code ocr}, {@code retained-media}) are exempt so site-internal retention pipelines continue
 * operating under their own storage-pressure governor.</p>
 */
public final class StorageHeadroomGuard {

    public static final String ENV_MIN_FREE_MB = "OSCAR_UPLOAD_MIN_FREE_MB";
    public static final String PROP_MIN_FREE_MB = "oscar.upload.minFreeMb";
    public static final String ENV_MIN_FREE_PCT = "OSCAR_UPLOAD_MIN_FREE_PCT";
    public static final String PROP_MIN_FREE_PCT = "oscar.upload.minFreePct";

    public static final long DEFAULT_MIN_FREE_MB = 2048L;
    public static final int DEFAULT_MIN_FREE_PCT = 5;

    private static final long CACHE_TTL_NANOS = 2_000_000_000L;
    private static final int CACHE_REFRESH_EVERY_WRITES = 50;

    private static final Set<String> EXEMPT_INTERNAL_BUCKETS = Set.of(
            "dailyfiles",
            "videos",
            "reports",
            "ocr",
            "retained-media"
    );

    public record DiskSpaceSnapshot(long totalBytes, long usableBytes) {}

    @FunctionalInterface
    public interface DiskSpaceProbe {
        DiskSpaceSnapshot probe(Path path) throws IOException;
    }

    private final Path monitoredPath;
    private final DiskSpaceProbe probe;
    private final Long minFreeMbOverride;
    private final Integer minFreePctOverride;
    private final AtomicInteger writesSinceRefresh = new AtomicInteger();
    private volatile long cachedTotalBytes = -1L;
    private volatile long cachedUsableBytes = -1L;
    private volatile long lastRefreshNanos = 0L;

    public StorageHeadroomGuard(Path monitoredPath) {
        this(monitoredPath, StorageHeadroomGuard::probeFileStore, null, null);
    }

    public StorageHeadroomGuard(Path monitoredPath, DiskSpaceProbe probe, Long minFreeMbOverride, Integer minFreePctOverride) {
        this.monitoredPath = monitoredPath;
        this.probe = probe != null ? probe : StorageHeadroomGuard::probeFileStore;
        this.minFreeMbOverride = minFreeMbOverride;
        this.minFreePctOverride = minFreePctOverride;
    }

    public static boolean isGuardedBucket(String bucketName) {
        if (bucketName == null || bucketName.isBlank()) {
            return true;
        }
        return !EXEMPT_INTERNAL_BUCKETS.contains(bucketName.trim().toLowerCase(Locale.ROOT));
    }

    public long configuredMinFreeBytes() {
        long mb = minFreeMbOverride != null
                ? minFreeMbOverride
                : parseLongSetting(PROP_MIN_FREE_MB, ENV_MIN_FREE_MB, DEFAULT_MIN_FREE_MB);
        return Math.max(0L, mb) * 1024L * 1024L;
    }

    public int configuredMinFreePercent() {
        int pct = minFreePctOverride != null
                ? minFreePctOverride
                : (int) parseLongSetting(PROP_MIN_FREE_PCT, ENV_MIN_FREE_PCT, DEFAULT_MIN_FREE_PCT);
        return Math.max(0, Math.min(95, pct));
    }

    public void checkUploadHeadroom(String bucketName, long incomingBytes) throws InvalidRequestException {
        if (!isGuardedBucket(bucketName)) {
            return;
        }
        long minBytes = configuredMinFreeBytes();
        int minPct = configuredMinFreePercent();
        if (minBytes <= 0L && minPct <= 0) {
            return;
        }

        DiskSpaceSnapshot snap = getSnapshot(incomingBytes > 0L);
        if (snap == null || snap.usableBytes() < 0L) {
            return;
        }

        long pctFloor = (snap.totalBytes() > 0L && minPct > 0)
                ? (snap.totalBytes() / 100L) * minPct
                : 0L;
        long requiredFree = Math.max(minBytes, pctFloor);
        long projectedFree = snap.usableBytes() - Math.max(0L, incomingBytes);
        if (projectedFree < requiredFree) {
            long usableMb = snap.usableBytes() / (1024L * 1024L);
            long requiredMb = Math.max(1L, requiredFree / (1024L * 1024L));
            throw ServiceErrors.insufficientStorage(
                    "Insufficient storage headroom for uploads to bucket '" + bucketName
                            + "' (available " + usableMb + " MiB, minimum reserve " + requiredMb + " MiB)");
        }
    }

    public void invalidateCache() {
        lastRefreshNanos = 0L;
    }

    private DiskSpaceSnapshot getSnapshot(boolean forceOnLowMargin) {
        long now = System.nanoTime();
        long total = cachedTotalBytes;
        long usable = cachedUsableBytes;
        boolean stale = (lastRefreshNanos == 0L)
                || ((now - lastRefreshNanos) >= CACHE_TTL_NANOS)
                || (writesSinceRefresh.incrementAndGet() >= CACHE_REFRESH_EVERY_WRITES)
                || (forceOnLowMargin && usable >= 0L && usable < (configuredMinFreeBytes() * 2L));
        if (!stale && usable >= 0L) {
            return new DiskSpaceSnapshot(total, usable);
        }
        synchronized (this) {
            try {
                DiskSpaceSnapshot fresh = probe.probe(monitoredPath);
                if (fresh != null) {
                    cachedTotalBytes = fresh.totalBytes();
                    cachedUsableBytes = fresh.usableBytes();
                    lastRefreshNanos = System.nanoTime();
                    writesSinceRefresh.set(0);
                    return fresh;
                }
            } catch (IOException ignored) {
                // Fall back to last known value or skip if filesystem stats are unavailable
            }
            return cachedUsableBytes >= 0L ? new DiskSpaceSnapshot(cachedTotalBytes, cachedUsableBytes) : null;
        }
    }

    private static DiskSpaceSnapshot probeFileStore(Path path) throws IOException {
        Path existing = path;
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return null;
        }
        FileStore store = Files.getFileStore(existing);
        return new DiskSpaceSnapshot(store.getTotalSpace(), store.getUsableSpace());
    }

    private static long parseLongSetting(String propName, String envName, long fallback) {
        String raw = System.getProperty(propName);
        if (raw == null || raw.isBlank()) {
            raw = System.getenv(envName);
        }
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
