/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 ******************************************************************************/

package com.botts.impl.service.oscar.mobile;

import com.botts.api.service.bucket.IBucketStore;
import com.botts.impl.service.bucket.util.ServiceErrors;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import org.sensorhub.api.datastore.DataStoreException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * What this node has done with each phone alarm, one JSON object per event in the {@code mobile}
 * bucket at {@code <lane>/events/<eventId>.json}, beside the raw N42 at
 * {@code <lane>/events/<eventId>.n42}. It makes uploads idempotent: a retry of an event that is
 * already linked gets the first reply back, a retry after a crash resumes where the first try
 * stopped, and the same ID with different content is refused.
 *
 * <p>Enforces per-lane ({@value #DEFAULT_LANE_QUOTA_MB} MiB) and total bucket
 * ({@value #DEFAULT_BUCKET_QUOTA_MB} MiB) storage quotas (HTTP 507 on exhaustion) and
 * periodically prunes raw {@code .n42} spool files of {@code LINKED} events older than
 * {@value #DEFAULT_SPOOL_RETENTION_DAYS} days while keeping the tiny JSON idempotency receipt
 * intact (authoritative occupancies and spectra live in ConSys PostgreSQL/Parquet).</p>
 */
public class MobileEventLedger {

    public static final String BUCKET = "mobile";

    public static final String STATUS_RECEIVED = "received";
    public static final String STATUS_OCCUPANCY = "occupancy";
    public static final String STATUS_LINKED = "linked";

    public static final String ENV_LANE_QUOTA_MB = "OSCAR_MOBILE_LANE_QUOTA_MB";
    public static final String PROP_LANE_QUOTA_MB = "oscar.mobile.laneQuotaMb";
    public static final String ENV_BUCKET_QUOTA_MB = "OSCAR_MOBILE_BUCKET_QUOTA_MB";
    public static final String PROP_BUCKET_QUOTA_MB = "oscar.mobile.bucketQuotaMb";
    public static final String ENV_SPOOL_RETENTION_DAYS = "OSCAR_MOBILE_SPOOL_RETENTION_DAYS";
    public static final String PROP_SPOOL_RETENTION_DAYS = "oscar.mobile.spoolRetentionDays";

    public static final long DEFAULT_LANE_QUOTA_MB = 1024L;
    public static final long DEFAULT_BUCKET_QUOTA_MB = 8192L;
    public static final long DEFAULT_SPOOL_RETENTION_DAYS = 90L;

    private static final int SWEEP_PAGE_SIZE = 250;
    private static final int MAX_SWEEP_DELETIONS_PER_RUN = 1_000;
    private static final long MIN_ON_DEMAND_SWEEP_INTERVAL_NANOS = 60L * 1_000_000_000L;

    private static final Logger logger = LoggerFactory.getLogger(MobileEventLedger.class);
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Map<String, String> JSON_METADATA = Map.of("Content-Type", "application/json");
    private static final Map<String, String> N42_METADATA = Map.of("Content-Type", "application/xml");

    /** One event's record. Field names are the JSON's. */
    public static class Entry {
        public int v = 1;
        public String eventId;
        public String laneKey;
        public String laneUid;
        public String contentHash;
        public String status;
        public String occupancyObsId;
        /** attached, none, failed, or queued (with Web-ID, which publishes it) */
        public String n42;
        public String n42Key;
        /** off, queued, done, failed */
        public String webId;
        public String webIdError;
        public String receivedAt;
        public String linkedAt;
        public String updatedAt;
        /** The body this node answered with when it linked the event; a retry gets it again. */
        public JsonObject reply;
        /** The event as the phone sent it. */
        public JsonObject event;
    }

    private final IBucketStore store;
    private final Long laneQuotaBytesOverride;
    private final Long bucketQuotaBytesOverride;
    private final Long spoolRetentionDaysOverride;
    private final Object quotaLock = new Object();
    private final Map<String, Long> laneBytes = new ConcurrentHashMap<>();
    private final AtomicLong totalBytes = new AtomicLong();
    private volatile boolean usageInitialized = false;
    private volatile long lastOnDemandSweepNanos = 0L;

    public MobileEventLedger(IBucketStore store) {
        this(store, null, null, null);
    }

    MobileEventLedger(IBucketStore store, Long laneQuotaBytesOverride, Long bucketQuotaBytesOverride,
                      Long spoolRetentionDaysOverride) {
        this.store = store;
        this.laneQuotaBytesOverride = laneQuotaBytesOverride;
        this.bucketQuotaBytesOverride = bucketQuotaBytesOverride;
        this.spoolRetentionDaysOverride = spoolRetentionDaysOverride;
    }

    public static String entryKey(String laneKey, String eventId) {
        return laneKey + "/events/" + eventId + ".json";
    }

    public static String n42Key(String laneKey, String eventId) {
        return laneKey + "/events/" + eventId + ".n42";
    }

    public long configuredLaneQuotaBytes() {
        if (laneQuotaBytesOverride != null) {
            return Math.max(0L, laneQuotaBytesOverride);
        }
        return Math.max(0L, parseLongSetting(PROP_LANE_QUOTA_MB, ENV_LANE_QUOTA_MB, DEFAULT_LANE_QUOTA_MB))
                * 1024L * 1024L;
    }

    public long configuredBucketQuotaBytes() {
        if (bucketQuotaBytesOverride != null) {
            return Math.max(0L, bucketQuotaBytesOverride);
        }
        return Math.max(0L, parseLongSetting(PROP_BUCKET_QUOTA_MB, ENV_BUCKET_QUOTA_MB, DEFAULT_BUCKET_QUOTA_MB))
                * 1024L * 1024L;
    }

    public long configuredSpoolRetentionDays() {
        if (spoolRetentionDaysOverride != null) {
            return Math.max(0L, spoolRetentionDaysOverride);
        }
        return Math.max(0L, parseLongSetting(PROP_SPOOL_RETENTION_DAYS, ENV_SPOOL_RETENTION_DAYS, DEFAULT_SPOOL_RETENTION_DAYS));
    }

    /**
     * The record of this event, or empty when there is none. A record that cannot be read (a
     * write cut short) counts as none: the caller then looks for the occupancy by its window,
     * so a resumed upload still does not insert it twice.
     */
    public Optional<Entry> get(String laneKey, String eventId) {
        String key = entryKey(laneKey, eventId);
        if (!store.objectExists(BUCKET, key))
            return Optional.empty();
        try (InputStream in = store.getObject(BUCKET, key)) {
            Entry e = GSON.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8), Entry.class);
            if (e == null || e.eventId == null)
                throw new JsonParseException("empty record");
            return Optional.of(e);
        } catch (IOException | DataStoreException | JsonParseException e) {
            logger.warn("Unreadable phone event record {}; treating it as absent", key, e);
            return Optional.empty();
        }
    }

    public void put(Entry entry) throws DataStoreException {
        byte[] json = GSON.toJson(entry).getBytes(StandardCharsets.UTF_8);
        String key = entryKey(entry.laneKey, entry.eventId);
        long existingSize = existingObjectSize(key);
        boolean isNewEntry = existingSize == 0L;
        if (isNewEntry) {
            enforceQuotaForWrite(entry.laneKey, json.length);
        }
        store.putObject(BUCKET, key, new ByteArrayInputStream(json), JSON_METADATA);
        recordUsageDelta(entry.laneKey, json.length - existingSize);
    }

    /** Stores the phone's N42 as sent and returns its key in the bucket. */
    public String putN42(String laneKey, String eventId, byte[] n42) throws DataStoreException {
        String key = n42Key(laneKey, eventId);
        long existingSize = existingObjectSize(key);
        long delta = Math.max(0L, (long) n42.length - existingSize);
        if (delta > 0L) {
            enforceQuotaForWrite(laneKey, delta);
        }
        store.putObject(BUCKET, key, new ByteArrayInputStream(n42), N42_METADATA);
        recordUsageDelta(laneKey, (long) n42.length - existingSize);
        return key;
    }

    /** Reads the raw N42 previously saved for this event, or empty when absent/unreadable. */
    public Optional<byte[]> getN42(String laneKey, String eventId) {
        String key = n42Key(laneKey, eventId);
        if (!store.objectExists(BUCKET, key))
            return Optional.empty();
        try (InputStream in = store.getObject(BUCKET, key)) {
            return Optional.of(in.readAllBytes());
        } catch (IOException | DataStoreException e) {
            logger.warn("Unreadable phone event N42 {}", key, e);
            return Optional.empty();
        }
    }

    /**
     * Prunes raw {@code .n42} spool files belonging to {@link #STATUS_LINKED} events older than
     * {@link #configuredSpoolRetentionDays()} days, while keeping the compact JSON idempotency
     * receipt intact and never touching ConSys PostgreSQL/Parquet records or in-flight Web-ID jobs.
     *
     * @return number of raw {@code .n42} spool files deleted in this pass.
     */
    public int sweepExpiredLinkedN42(Instant now) {
        long retentionDays = configuredSpoolRetentionDays();
        if (retentionDays <= 0L || !store.bucketExists(BUCKET)) {
            return 0;
        }
        Instant cutoff = (now != null ? now : Instant.now()).minus(Duration.ofDays(retentionDays));
        int deletedCount = 0;
        long reclaimedBytes = 0L;
        String cursor = "";

        try {
            while (deletedCount < MAX_SWEEP_DELETIONS_PER_RUN) {
                var page = store.listObjectsPage(BUCKET, "", ".json", cursor, SWEEP_PAGE_SIZE);
                if (page.keys().isEmpty()) {
                    break;
                }
                for (String key : page.keys()) {
                    if (deletedCount >= MAX_SWEEP_DELETIONS_PER_RUN) {
                        break;
                    }
                    int slash = key.indexOf('/');
                    if (slash <= 0) {
                        continue;
                    }
                    String laneKey = key.substring(0, slash);
                    Entry entry = readEntryRaw(key);
                    if (entry == null
                            || !STATUS_LINKED.equals(entry.status)
                            || entry.n42Key == null
                            || entry.n42Key.isBlank()
                            || "queued".equals(entry.webId)) {
                        continue;
                    }
                    Instant stamp = parseInstantOrNull(entry.linkedAt != null ? entry.linkedAt : entry.updatedAt);
                    if (stamp == null || !stamp.isBefore(cutoff)) {
                        continue;
                    }
                    String n42Key = entry.n42Key;
                    long n42Size = existingObjectSize(n42Key);
                    if (n42Size > 0L || store.objectExists(BUCKET, n42Key)) {
                        store.deleteObject(BUCKET, n42Key);
                        recordUsageDelta(laneKey, -n42Size);
                        reclaimedBytes += n42Size;
                        deletedCount++;
                    }
                    entry.n42Key = null;
                    entry.updatedAt = (now != null ? now : Instant.now()).toString();
                    long prevJsonSize = existingObjectSize(key);
                    byte[] updatedJson = GSON.toJson(entry).getBytes(StandardCharsets.UTF_8);
                    store.putObject(BUCKET, key, new ByteArrayInputStream(updatedJson), JSON_METADATA);
                    recordUsageDelta(laneKey, updatedJson.length - prevJsonSize);
                }
                if (!page.truncated() || page.nextCursor() == null || page.nextCursor().equals(cursor)) {
                    break;
                }
                cursor = page.nextCursor();
            }
        } catch (DataStoreException e) {
            logger.warn("Mobile raw-spool retention sweep stopped early: {}", e.getMessage());
        }

        if (deletedCount > 0) {
            logger.info("Mobile raw-spool hygiene pruned {} linked .n42 spool files ({} KiB reclaimed, retention={}d)",
                    deletedCount, Math.max(1L, reclaimedBytes / 1024L), retentionDays);
        }
        return deletedCount;
    }

    public long getLaneUsageBytes(String laneKey) {
        ensureUsageInitialized();
        return laneBytes.getOrDefault(laneKey, 0L);
    }

    public long getTotalUsageBytes() {
        ensureUsageInitialized();
        return totalBytes.get();
    }

    public static JsonObject toJson(Entry entry) {
        return GSON.toJsonTree(entry).getAsJsonObject();
    }

    private void enforceQuotaForWrite(String laneKey, long additionalBytes) throws DataStoreException {
        if (additionalBytes <= 0L) {
            return;
        }
        long laneQuota = configuredLaneQuotaBytes();
        long bucketQuota = configuredBucketQuotaBytes();
        if (laneQuota <= 0L && bucketQuota <= 0L) {
            return;
        }
        ensureUsageInitialized();

        boolean exceeds = wouldExceedQuota(laneKey, additionalBytes, laneQuota, bucketQuota);
        if (exceeds) {
            long nowNanos = System.nanoTime();
            if (lastOnDemandSweepNanos == 0L || (nowNanos - lastOnDemandSweepNanos) >= MIN_ON_DEMAND_SWEEP_INTERVAL_NANOS) {
                lastOnDemandSweepNanos = nowNanos;
                sweepExpiredLinkedN42(Instant.now());
            }
            exceeds = wouldExceedQuota(laneKey, additionalBytes, laneQuota, bucketQuota);
        }
        if (exceeds) {
            long currentLane = laneBytes.getOrDefault(laneKey, 0L);
            if (laneQuota > 0L && currentLane + additionalBytes > laneQuota) {
                String msg = "Mobile lane '" + laneKey + "' exceeded storage quota ("
                        + formatQuotaMb(laneQuota) + " MiB)";
                throw new DataStoreException(msg, ServiceErrors.insufficientStorage(msg));
            }
            String msg = "Mobile ingest bucket exceeded total storage quota ("
                    + formatQuotaMb(bucketQuota) + " MiB)";
            throw new DataStoreException(msg, ServiceErrors.insufficientStorage(msg));
        }
    }

    private boolean wouldExceedQuota(String laneKey, long additionalBytes, long laneQuota, long bucketQuota) {
        long currentLane = laneBytes.getOrDefault(laneKey, 0L);
        long currentTotal = totalBytes.get();
        if (laneQuota > 0L && (currentLane + additionalBytes) > laneQuota) {
            return true;
        }
        return bucketQuota > 0L && (currentTotal + additionalBytes) > bucketQuota;
    }

    private void ensureUsageInitialized() {
        if (usageInitialized) {
            return;
        }
        synchronized (quotaLock) {
            if (usageInitialized) {
                return;
            }
            laneBytes.clear();
            totalBytes.set(0L);
            if (store.bucketExists(BUCKET)) {
                String cursor = "";
                try {
                    while (true) {
                        var page = store.listObjectsPage(BUCKET, "", "", cursor, SWEEP_PAGE_SIZE);
                        if (page.keys().isEmpty()) {
                            break;
                        }
                        for (String key : page.keys()) {
                            long size = existingObjectSize(key);
                            if (size <= 0L) {
                                continue;
                            }
                            int slash = key.indexOf('/');
                            String laneKey = slash > 0 ? key.substring(0, slash) : "_root";
                            laneBytes.merge(laneKey, size, Long::sum);
                            totalBytes.addAndGet(size);
                        }
                        if (!page.truncated() || page.nextCursor() == null || page.nextCursor().equals(cursor)) {
                            break;
                        }
                        cursor = page.nextCursor();
                    }
                } catch (DataStoreException e) {
                    logger.warn("Unable to seed mobile bucket usage accounting: {}", e.getMessage());
                }
            }
            usageInitialized = true;
        }
    }

    private void recordUsageDelta(String laneKey, long delta) {
        if (!usageInitialized || delta == 0L || laneKey == null) {
            return;
        }
        laneBytes.compute(laneKey, (k, prev) -> {
            long next = (prev != null ? prev : 0L) + delta;
            return Math.max(0L, next);
        });
        totalBytes.updateAndGet(prev -> Math.max(0L, prev + delta));
    }

    private long existingObjectSize(String key) {
        try {
            if (!store.objectExists(BUCKET, key)) {
                return 0L;
            }
            return Math.max(0L, store.getObjectSize(BUCKET, key));
        } catch (DataStoreException e) {
            return 0L;
        }
    }

    private Entry readEntryRaw(String key) {
        try (InputStream in = store.getObject(BUCKET, key)) {
            Entry e = GSON.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8), Entry.class);
            return (e != null && e.eventId != null) ? e : null;
        } catch (IOException | DataStoreException | JsonParseException e) {
            return null;
        }
    }

    private static Instant parseInstantOrNull(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(iso.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static String formatQuotaMb(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return Long.toString(bytes / (1024L * 1024L));
        }
        return String.format(java.util.Locale.ROOT, "%.2f", bytes / (1024.0 * 1024.0));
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
