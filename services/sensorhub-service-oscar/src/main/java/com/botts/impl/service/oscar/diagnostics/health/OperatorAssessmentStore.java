/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2026 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar.diagnostics.health;

import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.BulkBatchRecord;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.OperatorBackfillStatus;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.OperatorDailyRollup;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Atomic, bounded monthly compressed NDJSON rollup store for OSCAR v4.2.0 Operator Assessment.
 *
 * <ul>
 *   <li>Zero SQL tables, zero SQL indexes, zero DuckDB queries.</li>
 *   <li>Persists daily operator rollups in
 *       {@code <stateDir>/subsystem-health/rollups/operators/YYYY-MM.ndjson.gz} sorted by
 *       {@code (username, utcDate, laneUid)}.</li>
 *   <li>Persists bounded recent bulk batches (max 500) in
 *       {@code <stateDir>/subsystem-health/operator-bulk-batches.v1.json.gz}.</li>
 *   <li>Persists resumable backfill checkpoint state in
 *       {@code <stateDir>/subsystem-health/operator-backfill-state.v1.json}.</li>
 * </ul>
 */
public final class OperatorAssessmentStore {

    public static final int STATE_SCHEMA_VERSION = 1;
    public static final String OPERATORS_DIR_NAME = "operators";
    public static final String BULK_BATCHES_FILE_NAME = "operator-bulk-batches.v1.json.gz";
    public static final String BACKFILL_STATE_FILE_NAME = "operator-backfill-state.v1.json";
    public static final String SHARD_EXT = ".ndjson.gz";
    public static final int MAX_BULK_BATCHES = 500;
    public static final int DEFAULT_HOT_RING_DAYS = 90;
    private static final int MAX_CACHED_COLD_MONTHS = 12;
    private static final long MAX_BULK_BATCHES_COMPRESSED_BYTES = 4L * 1024L * 1024L;
    private static final long MAX_BULK_BATCHES_DECOMPRESSED_BYTES = 16L * 1024L * 1024L;
    private static final long MAX_STATE_FILE_BYTES = 2L * 1024L * 1024L;

    private static final Pattern MONTH_KEY_PATTERN = Pattern.compile("^[0-9]{4}-[0-9]{2}$");
    private static final Set<PosixFilePermission> OWNER_RW_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
    );
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static final Comparator<OperatorDailyRollup> SHARD_SORT_ORDER = Comparator
            .comparing((OperatorDailyRollup r) -> r.username != null ? r.username : OperatorAssessmentModels.UNATTRIBUTED_USERNAME)
            .thenComparing(r -> r.utcDate != null ? r.utcDate : "")
            .thenComparing(r -> r.laneUid != null ? r.laneUid : "");

    private record CachedColdMonth(
            long fileSize,
            long lastModifiedMillis,
            List<OperatorDailyRollup> records
    ) {}

    private static final class PersistedBulkBatchesFile {
        int schemaVersion = STATE_SCHEMA_VERSION;
        String updatedAt;
        List<BulkBatchRecord> batches = new ArrayList<>();
    }

    public static final class PersistedOperatorBackfillState {
        public int schemaVersion = STATE_SCHEMA_VERSION;
        public String updatedAt;
        public OperatorBackfillStatus status = new OperatorBackfillStatus();
        public Set<String> completedMonths = new LinkedHashSet<>();
    }

    private final Path rootDir;
    private final Path operatorsRollupDir;
    private final Path bulkBatchesFile;
    private final Path backfillStateFile;
    private final int hotRingDays;
    private final Clock clock;
    private final Logger logger;

    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final Object shardIoLock = new Object();
    private final Object coldCacheLock = new Object();

    // Hot RAM rollups keyed by (username|utcDate|laneUid)
    private final Map<String, OperatorDailyRollup> hotRollups = new LinkedHashMap<>();
    private final Set<String> dirtyMonths = new HashSet<>();
    private final Set<String> hotLoadedMonths = new HashSet<>();

    // Bounded recent bulk batches keyed by batchId (max 500)
    private final Map<String, BulkBatchRecord> bulkBatchesById = new LinkedHashMap<>();
    private boolean bulkBatchesDirty = false;

    private final Map<String, CachedColdMonth> coldMonthCache =
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedColdMonth> eldest) {
                    return size() > MAX_CACHED_COLD_MONTHS;
                }
            };

    public OperatorAssessmentStore(Path stateDir, int hotRingDays, Clock clock, Logger logger) throws IOException {
        Objects.requireNonNull(stateDir, "stateDir");
        this.hotRingDays = Math.max(7, Math.min(365, hotRingDays));
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = logger != null ? logger : LoggerFactory.getLogger(OperatorAssessmentStore.class);

        Path normalized = stateDir.toAbsolutePath().normalize();
        this.rootDir = normalized.resolve(SubsystemHealthStore.ROOT_DIR_NAME);
        this.operatorsRollupDir = rootDir.resolve(SubsystemHealthStore.ROLLUPS_DIR_NAME).resolve(OPERATORS_DIR_NAME);
        this.bulkBatchesFile = rootDir.resolve(BULK_BATCHES_FILE_NAME);
        this.backfillStateFile = rootDir.resolve(BACKFILL_STATE_FILE_NAME);

        if (Files.isDirectory(rootDir, LinkOption.NOFOLLOW_LINKS)) {
            cleanupAbandonedPartials();
            loadHotStateFromDisk();
            loadBulkBatchesFromDisk();
        }
    }

    public Path rootDir() {
        return rootDir;
    }

    public Path operatorsRollupDir() {
        return operatorsRollupDir;
    }

    public Path bulkBatchesFile() {
        return bulkBatchesFile;
    }

    public Path backfillStateFile() {
        return backfillStateFile;
    }

    public static String monthKeyOfDate(String utcDate) {
        if (utcDate != null && utcDate.length() >= 7) {
            return utcDate.substring(0, 7);
        }
        return YearMonth.now(ZoneOffset.UTC).toString();
    }

    public static String monthKeyOf(LocalDate date) {
        return YearMonth.from(date).toString();
    }

    private void ensureDirectories() throws IOException {
        Files.createDirectories(operatorsRollupDir);
    }

    private void cleanupAbandonedPartials() {
        for (Path dir : List.of(rootDir, operatorsRollupDir)) {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try (Stream<Path> stream = Files.list(dir)) {
                stream.filter(p -> p.getFileName().toString().contains(".partial-"))
                        .forEach(p -> {
                            try {
                                Files.deleteIfExists(p);
                            } catch (IOException ignored) {
                            }
                        });
            } catch (IOException ignored) {
            }
        }
    }

    private void loadHotStateFromDisk() {
        lock.writeLock().lock();
        try {
            LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
            LocalDate cutoff = today.minusDays(hotRingDays);
            Set<String> hotMonths = monthsCoveringRange(cutoff, today);
            for (String month : hotMonths) {
                for (OperatorDailyRollup rec : readShard(month)) {
                    if (rec == null || rec.utcDate == null || rec.username == null) {
                        continue;
                    }
                    rec.ensureInitialized();
                    hotRollups.put(rec.key(), rec);
                }
                hotLoadedMonths.add(month);
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void loadBulkBatchesFromDisk() {
        if (Files.isSymbolicLink(bulkBatchesFile)
                || !Files.isRegularFile(bulkBatchesFile, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            long compressedSize = Files.size(bulkBatchesFile);
            if (compressedSize <= 0L || compressedSize > MAX_BULK_BATCHES_COMPRESSED_BYTES) {
                logger.warn("Ignoring bulk batches file {} with invalid size {} bytes",
                        bulkBatchesFile, compressedSize);
                return;
            }
            PersistedBulkBatchesFile parsed;
            try (InputStream fileIn = Files.newInputStream(bulkBatchesFile, LinkOption.NOFOLLOW_LINKS);
                 InputStream gzIn = new GZIPInputStream(new BufferedInputStream(fileIn, 16_384));
                 InputStream boundedIn = new BoundedInputStream(gzIn, MAX_BULK_BATCHES_DECOMPRESSED_BYTES);
                 BufferedReader reader = new BufferedReader(new InputStreamReader(boundedIn, StandardCharsets.UTF_8))) {
                parsed = GSON.fromJson(reader, PersistedBulkBatchesFile.class);
            }
            if (parsed == null || parsed.batches == null) {
                return;
            }
            lock.writeLock().lock();
            try {
                bulkBatchesById.clear();
                for (BulkBatchRecord b : parsed.batches) {
                    if (b == null || b.batchId == null || b.batchId.isBlank()) {
                        continue;
                    }
                    b.ensureInitialized();
                    bulkBatchesById.put(b.batchId, b);
                    if (bulkBatchesById.size() >= MAX_BULK_BATCHES) {
                        break;
                    }
                }
            } finally {
                lock.writeLock().unlock();
            }
        } catch (Exception e) {
            logger.warn("Ignoring unreadable operator bulk batches file {}: {}", bulkBatchesFile, e.getMessage());
        }
    }

    /**
     * Mutates the daily rollup accumulator for {@code (username, utcDate, laneUid)} in {@code O(1)}
     * and marks its monthly shard dirty.
     */
    public void mutateDailyRollup(
            String username,
            String utcDate,
            String laneUid,
            String laneName,
            Consumer<OperatorDailyRollup> mutator
    ) {
        if (username == null || utcDate == null || utcDate.length() < 10 || mutator == null) {
            return;
        }
        String normLaneUid = (laneUid == null || laneUid.isBlank()) ? "UNKNOWN" : laneUid.trim();
        String normLaneName = (laneName == null || laneName.isBlank()) ? normLaneUid : laneName.trim();
        String month = monthKeyOfDate(utcDate);
        String key = username + "|" + utcDate + "|" + normLaneUid;

        // If mutating a historical month not yet hydrated into hot RAM, hydrate first outside lock.
        boolean needsHydrate;
        lock.readLock().lock();
        try {
            needsHydrate = !hotLoadedMonths.contains(month);
        } finally {
            lock.readLock().unlock();
        }
        if (needsHydrate) {
            List<OperatorDailyRollup> diskRecords = readShard(month);
            lock.writeLock().lock();
            try {
                if (!hotLoadedMonths.contains(month)) {
                    for (OperatorDailyRollup rec : diskRecords) {
                        if (rec != null && rec.username != null && rec.utcDate != null) {
                            rec.ensureInitialized();
                            hotRollups.putIfAbsent(rec.key(), rec);
                        }
                    }
                    hotLoadedMonths.add(month);
                }
            } finally {
                lock.writeLock().unlock();
            }
        }

        lock.writeLock().lock();
        try {
            OperatorDailyRollup rollup = hotRollups.get(key);
            if (rollup == null) {
                rollup = new OperatorDailyRollup();
                rollup.username = username;
                rollup.utcDate = utcDate;
                rollup.laneUid = normLaneUid;
                rollup.laneName = normLaneName;
                hotRollups.put(key, rollup);
            } else if ((rollup.laneName == null || rollup.laneName.isBlank()) && !normLaneName.isBlank()) {
                rollup.laneName = normLaneName;
            }
            rollup.ensureInitialized();
            mutator.accept(rollup);
            dirtyMonths.add(month);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Atomically creates or updates a bulk batch / rapid-burst record inside the bounded 500-entry ring.
     *
     * @return {@code true} if a brand-new batch record was created
     */
    public boolean upsertBulkBatch(
            String batchId,
            Supplier<BulkBatchRecord> factory,
            Consumer<BulkBatchRecord> mutator
    ) {
        if (batchId == null || batchId.isBlank() || mutator == null) {
            return false;
        }
        lock.writeLock().lock();
        try {
            BulkBatchRecord rec = bulkBatchesById.get(batchId);
            boolean created = false;
            if (rec == null) {
                rec = factory.get();
                rec.batchId = batchId;
                rec.ensureInitialized();
                bulkBatchesById.put(batchId, rec);
                created = true;
            }
            mutator.accept(rec);
            bulkBatchesDirty = true;
            trimBulkBatchesLocked();
            return created;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public BulkBatchRecord getBulkBatchSnapshot(String batchId) {
        if (batchId == null || batchId.isBlank()) {
            return null;
        }
        lock.readLock().lock();
        try {
            BulkBatchRecord rec = bulkBatchesById.get(batchId);
            return rec != null ? rec.copy() : null;
        } finally {
            lock.readLock().unlock();
        }
    }

    private void trimBulkBatchesLocked() {
        while (bulkBatchesById.size() > MAX_BULK_BATCHES) {
            String oldestKey = null;
            long oldestTs = Long.MAX_VALUE;
            for (Map.Entry<String, BulkBatchRecord> e : bulkBatchesById.entrySet()) {
                BulkBatchRecord b = e.getValue();
                long ts = b.endedEpochMs > 0L ? b.endedEpochMs : b.startedEpochMs;
                if (ts < oldestTs) {
                    oldestTs = ts;
                    oldestKey = e.getKey();
                }
            }
            if (oldestKey == null) {
                break;
            }
            bulkBatchesById.remove(oldestKey);
        }
    }

    /**
     * Atomically flushes all dirty monthly {@code .ndjson.gz} operator rollup shards and the
     * bounded recent bulk batches file to disk.
     */
    public void flushDirtyRollups() throws IOException {
        Set<String> monthsToFlush;
        Map<String, List<OperatorDailyRollup>> snapshotsByMonth = new HashMap<>();
        List<BulkBatchRecord> batchSnapshot = null;

        lock.writeLock().lock();
        try {
            if (dirtyMonths.isEmpty() && !bulkBatchesDirty) {
                return;
            }
            monthsToFlush = new HashSet<>(dirtyMonths);
            for (String month : monthsToFlush) {
                List<OperatorDailyRollup> list = new ArrayList<>();
                for (OperatorDailyRollup rec : hotRollups.values()) {
                    if (rec != null && month.equals(monthKeyOfDate(rec.utcDate))) {
                        list.add(rec.copy());
                    }
                }
                snapshotsByMonth.put(month, list);
            }
            if (bulkBatchesDirty) {
                batchSnapshot = new ArrayList<>(bulkBatchesById.size());
                for (BulkBatchRecord b : bulkBatchesById.values()) {
                    batchSnapshot.add(b.copy());
                }
                batchSnapshot.sort(Comparator
                        .comparingLong((BulkBatchRecord b) -> b.endedEpochMs > 0L ? b.endedEpochMs : b.startedEpochMs)
                        .reversed()
                        .thenComparing(b -> b.batchId != null ? b.batchId : ""));
            }
            dirtyMonths.clear();
            bulkBatchesDirty = false;
            evictExpiredHotRollupsLocked(LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC));
        } finally {
            lock.writeLock().unlock();
        }

        synchronized (shardIoLock) {
            ensureDirectories();
            for (String month : monthsToFlush) {
                Map<String, OperatorDailyRollup> merged = new LinkedHashMap<>();
                for (OperatorDailyRollup existing : readShard(month)) {
                    if (existing != null && existing.username != null && existing.utcDate != null) {
                        existing.ensureInitialized();
                        merged.put(existing.key(), existing);
                    }
                }
                for (OperatorDailyRollup live : snapshotsByMonth.getOrDefault(month, List.of())) {
                    merged.put(live.key(), live);
                }
                List<OperatorDailyRollup> sorted = new ArrayList<>(merged.values());
                sorted.sort(SHARD_SORT_ORDER);
                writeShardAtomically(month, sorted);
            }
            if (batchSnapshot != null) {
                PersistedBulkBatchesFile file = new PersistedBulkBatchesFile();
                file.schemaVersion = STATE_SCHEMA_VERSION;
                file.updatedAt = clock.instant().toString();
                file.batches = batchSnapshot;
                writeGzipJsonAtomically(bulkBatchesFile, file, MAX_BULK_BATCHES_COMPRESSED_BYTES);
            }
        }
    }

    /**
     * Atomically writes a historically backfilled UTC calendar month ({@code YYYY-MM}) shard and
     * merges any newly discovered bulk/burst batches into the bounded ring.
     */
    public void saveBackfilledMonth(
            String monthKey,
            Collection<OperatorDailyRollup> monthRollups,
            Collection<BulkBatchRecord> discoveredBatches,
            boolean preserveExistingIfLarger
    ) throws IOException {
        if (monthKey == null || !MONTH_KEY_PATTERN.matcher(monthKey).matches()) {
            throw new IllegalArgumentException("Invalid month key: " + monthKey);
        }
        synchronized (shardIoLock) {
            ensureDirectories();

            Map<String, OperatorDailyRollup> resolved = new LinkedHashMap<>();
            if (preserveExistingIfLarger) {
                for (OperatorDailyRollup existing : readShard(monthKey)) {
                    if (existing != null && existing.username != null && existing.utcDate != null) {
                        existing.ensureInitialized();
                        resolved.put(existing.key(), existing);
                    }
                }
            }

            if (monthRollups != null) {
                for (OperatorDailyRollup cand : monthRollups) {
                    if (cand == null || cand.username == null || cand.utcDate == null) {
                        continue;
                    }
                    if (!monthKey.equals(monthKeyOfDate(cand.utcDate))) {
                        continue;
                    }
                    cand.ensureInitialized();
                    OperatorDailyRollup cur = resolved.get(cand.key());
                    if (cur == null || !preserveExistingIfLarger || cand.totalActions >= cur.totalActions) {
                        resolved.put(cand.key(), cand.copy());
                    }
                }
            }

            // Preserve any richer live in-memory counters for this month
            lock.readLock().lock();
            try {
                for (OperatorDailyRollup live : hotRollups.values()) {
                    if (live != null && monthKey.equals(monthKeyOfDate(live.utcDate))) {
                        OperatorDailyRollup cur = resolved.get(live.key());
                        if (cur == null || live.totalActions > cur.totalActions) {
                            resolved.put(live.key(), live.copy());
                        }
                    }
                }
            } finally {
                lock.readLock().unlock();
            }

            List<OperatorDailyRollup> sorted = new ArrayList<>(resolved.values());
            sorted.sort(SHARD_SORT_ORDER);
            writeShardAtomically(monthKey, sorted);

            // Sync into hot RAM if month overlaps hot ring
            LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
            LocalDate cutoff = today.minusDays(hotRingDays);
            boolean withinHotMonths = monthsCoveringRange(cutoff, today).contains(monthKey);
            lock.writeLock().lock();
            try {
                if (withinHotMonths) {
                    for (OperatorDailyRollup rec : sorted) {
                        OperatorDailyRollup cur = hotRollups.get(rec.key());
                        if (cur == null || rec.totalActions >= cur.totalActions) {
                            hotRollups.put(rec.key(), rec.copy());
                        }
                    }
                    hotLoadedMonths.add(monthKey);
                }
                if (discoveredBatches != null && !discoveredBatches.isEmpty()) {
                    for (BulkBatchRecord b : discoveredBatches) {
                        if (b == null || b.batchId == null || b.batchId.isBlank()) {
                            continue;
                        }
                        b.ensureInitialized();
                        BulkBatchRecord existing = bulkBatchesById.get(b.batchId);
                        if (existing == null || b.eventCount > existing.eventCount) {
                            bulkBatchesById.put(b.batchId, b.copy());
                            bulkBatchesDirty = true;
                        }
                    }
                    trimBulkBatchesLocked();
                }
            } finally {
                lock.writeLock().unlock();
            }
        }
    }

    /**
     * Queries daily operator rollups across {@code [startDate, endDate]} (inclusive) by reading
     * hot RAM and monthly {@code .ndjson.gz} shards with zero SQL or DuckDB access.
     */
    public List<OperatorDailyRollup> queryDailyRollups(
            LocalDate startDate,
            LocalDate endDate,
            Set<String> laneUidFilter
    ) {
        LocalDate s = startDate != null ? startDate : LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).minusDays(30);
        LocalDate e = endDate != null ? endDate : LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        if (s.isAfter(e)) {
            LocalDate tmp = s;
            s = e;
            e = tmp;
        }
        String startStr = s.toString();
        String endStr = e.toString();
        boolean filterLanes = laneUidFilter != null && !laneUidFilter.isEmpty();

        Set<String> months = monthsCoveringRange(s, e);
        Map<String, OperatorDailyRollup> combined = new LinkedHashMap<>();

        for (String month : months) {
            boolean hotLoaded;
            lock.readLock().lock();
            try {
                hotLoaded = hotLoadedMonths.contains(month);
            } finally {
                lock.readLock().unlock();
            }
            if (!hotLoaded) {
                for (OperatorDailyRollup rec : readOrCacheColdMonth(month)) {
                    if (matchesRangeAndLane(rec, startStr, endStr, filterLanes, laneUidFilter)) {
                        combined.put(rec.key(), rec);
                    }
                }
            }
        }

        lock.readLock().lock();
        try {
            for (OperatorDailyRollup live : hotRollups.values()) {
                if (matchesRangeAndLane(live, startStr, endStr, filterLanes, laneUidFilter)) {
                    combined.put(live.key(), live.copy());
                }
            }
        } finally {
            lock.readLock().unlock();
        }

        List<OperatorDailyRollup> out = new ArrayList<>(combined.values());
        out.sort(SHARD_SORT_ORDER);
        return out;
    }

    private static boolean matchesRangeAndLane(
            OperatorDailyRollup rec,
            String startStr,
            String endStr,
            boolean filterLanes,
            Set<String> laneUidFilter
    ) {
        if (rec == null || rec.utcDate == null) {
            return false;
        }
        if (rec.utcDate.compareTo(startStr) < 0 || rec.utcDate.compareTo(endStr) > 0) {
            return false;
        }
        if (filterLanes && (rec.laneUid == null || !laneUidFilter.contains(rec.laneUid))) {
            return false;
        }
        return true;
    }

    public List<BulkBatchRecord> queryBulkBatches(Instant start, Instant end, Set<String> laneUidFilter) {
        long startMs = start != null ? start.toEpochMilli() : Long.MIN_VALUE;
        long endMs = end != null ? end.toEpochMilli() : Long.MAX_VALUE;
        boolean filterLanes = laneUidFilter != null && !laneUidFilter.isEmpty();

        List<BulkBatchRecord> out = new ArrayList<>();
        lock.readLock().lock();
        try {
            for (BulkBatchRecord b : bulkBatchesById.values()) {
                if (b == null) {
                    continue;
                }
                long bStart = b.startedEpochMs > 0L ? b.startedEpochMs : b.endedEpochMs;
                long bEnd = b.endedEpochMs > 0L ? b.endedEpochMs : b.startedEpochMs;
                if (bEnd < startMs || bStart > endMs) {
                    continue;
                }
                if (filterLanes) {
                    boolean matches = false;
                    if (b.laneUids != null) {
                        for (String uid : b.laneUids) {
                            if (laneUidFilter.contains(uid)) {
                                matches = true;
                                break;
                            }
                        }
                    }
                    if (!matches) {
                        continue;
                    }
                }
                out.add(b.copy());
            }
        } finally {
            lock.readLock().unlock();
        }
        out.sort(Comparator
                .comparingLong((BulkBatchRecord b) -> b.endedEpochMs > 0L ? b.endedEpochMs : b.startedEpochMs)
                .reversed()
                .thenComparing(b -> b.batchId != null ? b.batchId : ""));
        return out;
    }

    public PersistedOperatorBackfillState loadBackfillState() {
        String raw = readBoundedRegularFileUtf8(backfillStateFile, MAX_STATE_FILE_BYTES);
        if (raw == null) {
            return null;
        }
        try {
            PersistedOperatorBackfillState parsed = GSON.fromJson(raw, PersistedOperatorBackfillState.class);
            if (parsed != null) {
                if (parsed.status == null) {
                    parsed.status = new OperatorBackfillStatus();
                }
                if (parsed.completedMonths == null) {
                    parsed.completedMonths = new LinkedHashSet<>();
                }
                return parsed;
            }
        } catch (Exception e) {
            logger.warn("Ignoring unreadable operator backfill state {}: {}", backfillStateFile, e.getMessage());
        }
        return null;
    }

    public void saveBackfillState(OperatorBackfillStatus status, Collection<String> completedMonths) throws IOException {
        PersistedOperatorBackfillState payload = new PersistedOperatorBackfillState();
        payload.schemaVersion = STATE_SCHEMA_VERSION;
        payload.updatedAt = clock.instant().toString();
        payload.status = status != null ? status.copy() : new OperatorBackfillStatus();
        payload.completedMonths = completedMonths != null ? new LinkedHashSet<>(completedMonths) : new LinkedHashSet<>();
        synchronized (shardIoLock) {
            writeJsonAtomically(backfillStateFile, payload);
        }
    }

    private void evictExpiredHotRollupsLocked(LocalDate today) {
        LocalDate cutoff = today.minusDays(hotRingDays);
        Set<String> keepMonths = monthsCoveringRange(cutoff, today);
        hotRollups.entrySet().removeIf(e -> {
            OperatorDailyRollup r = e.getValue();
            if (r == null || r.utcDate == null) return true;
            String m = monthKeyOfDate(r.utcDate);
            return !keepMonths.contains(m) && !dirtyMonths.contains(m);
        });
        hotLoadedMonths.retainAll(keepMonths);
    }

    static Set<String> monthsCoveringRange(LocalDate startDate, LocalDate endDate) {
        LocalDate s = startDate.isBefore(endDate) ? startDate : endDate;
        LocalDate e = startDate.isBefore(endDate) ? endDate : startDate;
        YearMonth startYm = YearMonth.from(s);
        YearMonth endYm = YearMonth.from(e);
        Set<String> months = new LinkedHashSet<>();
        YearMonth cur = startYm;
        int guard = 0;
        while (!cur.isAfter(endYm) && guard++ < 240) {
            months.add(cur.toString());
            cur = cur.plusMonths(1);
        }
        return months;
    }

    private List<OperatorDailyRollup> readOrCacheColdMonth(String monthKey) {
        if (monthKey == null || !MONTH_KEY_PATTERN.matcher(monthKey).matches()) {
            return List.of();
        }
        Path shardFile = operatorsRollupDir.resolve(monthKey + SHARD_EXT);
        BasicFileAttributes attrs = readRegularFileAttributes(shardFile);
        if (attrs == null) {
            synchronized (coldCacheLock) {
                coldMonthCache.remove(monthKey);
            }
            return List.of();
        }
        long size = attrs.size();
        long mtime = attrs.lastModifiedTime().toMillis();
        synchronized (coldCacheLock) {
            CachedColdMonth cached = coldMonthCache.get(monthKey);
            if (cached != null && cached.fileSize() == size && cached.lastModifiedMillis() == mtime) {
                return cached.records();
            }
        }
        List<OperatorDailyRollup> parsed = List.copyOf(readShard(monthKey));
        synchronized (coldCacheLock) {
            coldMonthCache.put(monthKey, new CachedColdMonth(size, mtime, parsed));
        }
        return parsed;
    }

    private List<OperatorDailyRollup> readShard(String monthKey) {
        if (monthKey == null || !MONTH_KEY_PATTERN.matcher(monthKey).matches()) {
            return List.of();
        }
        Path shardFile = operatorsRollupDir.resolve(monthKey + SHARD_EXT);
        if (Files.isSymbolicLink(shardFile) || !Files.isRegularFile(shardFile, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        List<OperatorDailyRollup> items = new ArrayList<>();
        try (var in = new GZIPInputStream(new BufferedInputStream(
                Files.newInputStream(shardFile, LinkOption.NOFOLLOW_LINKS)));
             var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    OperatorDailyRollup rec = GSON.fromJson(line, OperatorDailyRollup.class);
                    if (rec != null && rec.username != null && rec.utcDate != null) {
                        rec.ensureInitialized();
                        items.add(rec);
                    }
                } catch (Exception ignored) {
                    // Skip malformed single line without losing remaining month data.
                }
            }
        } catch (IOException e) {
            logger.warn("Ignoring unreadable operator assessment shard {}: {}", shardFile, e.getMessage());
        }
        return items;
    }

    private void writeShardAtomically(String monthKey, Collection<OperatorDailyRollup> records) throws IOException {
        Files.createDirectories(operatorsRollupDir);
        Path target = operatorsRollupDir.resolve(monthKey + SHARD_EXT);
        Path temp = operatorsRollupDir.resolve(monthKey + SHARD_EXT + ".partial-" + UUID.randomUUID());
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                setOwnerReadWritePermissions(temp);
                var gzOut = new GZIPOutputStream(new BufferedOutputStream(Channels.newOutputStream(channel), 32_768));
                var writer = new BufferedWriter(new OutputStreamWriter(gzOut, StandardCharsets.UTF_8));
                for (OperatorDailyRollup rec : records) {
                    writer.write(GSON.toJson(rec));
                    writer.write('\n');
                }
                writer.flush();
                gzOut.finish();
                gzOut.flush();
                channel.force(true);
            }
            moveAtomically(temp, target);
            setOwnerReadWritePermissions(target);
            synchronized (coldCacheLock) {
                coldMonthCache.remove(monthKey);
            }
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
        }
    }

    private void writeJsonAtomically(Path target, Object payload) throws IOException {
        Files.createDirectories(target.getParent());
        byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        Path temp = target.getParent().resolve(target.getFileName().toString() + ".partial-" + UUID.randomUUID());
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                setOwnerReadWritePermissions(temp);
                ByteBuffer buf = ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) {
                    channel.write(buf);
                }
                channel.force(true);
            }
            moveAtomically(temp, target);
            setOwnerReadWritePermissions(target);
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
        }
    }

    private void writeGzipJsonAtomically(Path target, Object payload, long maxCompressedBytes) throws IOException {
        Files.createDirectories(target.getParent());
        ByteArrayOutputStream baos = new ByteArrayOutputStream(16_384);
        try (var gzOut = new GZIPOutputStream(baos);
             var writer = new BufferedWriter(new OutputStreamWriter(gzOut, StandardCharsets.UTF_8))) {
            GSON.toJson(payload, writer);
            writer.flush();
            gzOut.finish();
        }
        byte[] bytes = baos.toByteArray();
        if (bytes.length > maxCompressedBytes) {
            throw new IOException("Compressed payload size " + bytes.length
                    + " exceeds cap of " + maxCompressedBytes + " bytes");
        }
        Path temp = target.getParent().resolve(target.getFileName().toString() + ".partial-" + UUID.randomUUID());
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                setOwnerReadWritePermissions(temp);
                ByteBuffer buf = ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) {
                    channel.write(buf);
                }
                channel.force(true);
            }
            moveAtomically(temp, target);
            setOwnerReadWritePermissions(target);
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
        }
    }

    private static BasicFileAttributes readRegularFileAttributes(Path path) {
        if (path == null || Files.isSymbolicLink(path)) {
            return null;
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return attrs != null && attrs.isRegularFile() ? attrs : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    private String readBoundedRegularFileUtf8(Path path, long maxBytes) {
        if (path == null || Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            long size = Files.size(path);
            if (size <= 0L || size > maxBytes) {
                return null;
            }
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            logger.warn("Unable to read state file {}: {}", path, e.getMessage());
            return null;
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
        syncDirectoryBestEffort(target.getParent());
    }

    private static void syncDirectoryBestEffort(Path dir) {
        if (dir == null) {
            return;
        }
        try (FileChannel dirChannel = FileChannel.open(dir, StandardOpenOption.READ)) {
            dirChannel.force(true);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best effort only; non-POSIX filesystems such as Windows NTFS do not support opening directories as FileChannel.
        }
    }

    private static void setOwnerReadWritePermissions(Path path) {
        try {
            Files.setPosixFilePermissions(path, OWNER_RW_PERMISSIONS);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystems manage ACLs separately.
        }
    }

    private static final class BoundedInputStream extends FilterInputStream {
        private long remaining;

        BoundedInputStream(InputStream in, long maxBytes) {
            super(in);
            this.remaining = maxBytes;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1) {
                if (remaining <= 0L) {
                    throw new IOException("Decompressed stream exceeds maximum allowed size");
                }
                remaining--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len <= 0) {
                return 0;
            }
            int n = super.read(b, off, len);
            if (n > 0) {
                if (n > remaining) {
                    throw new IOException("Decompressed stream exceeds maximum allowed size");
                }
                remaining -= n;
            }
            return n;
        }
    }
}
