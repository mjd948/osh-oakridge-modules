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

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceAnnotation;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.reflect.TypeToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.nio.ByteBuffer;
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
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Bounded, atomic monthly compressed NDJSON rollup store and state persistence layer for
 * OSCAR v4.1.0 Predictive Subsystem Health.
 *
 * <ul>
 *   <li>Zero SQL migrations, zero growing SQL indexes, zero DuckDB scans.</li>
 *   <li>Persists hourly rollups in {@code <stateDir>/subsystem-health/rollups/{lanes,mobile,host}/YYYY-MM.ndjson.gz}
 *       plus atomic {@code indicators.v1.json} and {@code annotations.v1.json} using {@code 0600}
 *       same-directory temp files and {@code ATOMIC_MOVE}.</li>
 *   <li>Retains only the trailing {@code hotRingDays} (default 90 days) in bounded RAM while
 *       transparently reading older monthly shards from disk when trend/report windows exceed the ring.</li>
 * </ul>
 */
public final class SubsystemHealthStore {

    public static final int STATE_SCHEMA_VERSION = 1;
    public static final String ROOT_DIR_NAME = "subsystem-health";
    public static final String ROLLUPS_DIR_NAME = "rollups";
    public static final String LANES_DIR_NAME = "lanes";
    public static final String MOBILE_DIR_NAME = "mobile";
    public static final String HOST_DIR_NAME = "host";
    public static final String INDICATORS_FILE_NAME = "indicators.v1.json";
    public static final String ANNOTATIONS_FILE_NAME = "annotations.v1.json";
    public static final String BACKFILL_STATE_FILE_NAME = "backfill-state.v1.json";
    public static final String SHARD_EXT = ".ndjson.gz";
    public static final int MAX_ANNOTATIONS = 5_000;
    public static final int MAX_INDICATORS = 2_000;
    public static final long MAX_STATE_FILE_BYTES = 8L * 1024L * 1024L;
    static final int MAX_CACHED_COLD_LANE_MONTHS = 4;

    private static final DateTimeFormatter SHARD_MONTH_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final Pattern SHARD_KEY_PATTERN = Pattern.compile("^[0-9]{4}-[0-9]{2}$");
    private static final Set<PosixFilePermission> OWNER_RW_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
    );
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static final Map<Class<?>, Set<String>> PRIMITIVE_ZERO_FIELDS = Map.of(
            LaneHourRollup.class, collectFieldsByType(LaneHourRollup.class, false),
            MobileHourRollup.class, collectFieldsByType(MobileHourRollup.class, false),
            HostHourRollup.class, collectFieldsByType(HostHourRollup.class, false)
    );
    private static final Map<Class<?>, Set<String>> FLOATING_FIELDS = Map.of(
            LaneHourRollup.class, collectFieldsByType(LaneHourRollup.class, true),
            MobileHourRollup.class, collectFieldsByType(MobileHourRollup.class, true),
            HostHourRollup.class, collectFieldsByType(HostHourRollup.class, true)
    );
    private static final Set<String> OMITTABLE_ZERO_INT_ARRAY_FIELDS = Set.of(
            "gammaChannelBidirectionalSpikes",
            "neutronChannelSpikes"
    );

    private record CachedColdLaneMonth(
            long fileSize,
            long lastModifiedMillis,
            Map<String, List<LaneHourRollup>> byLaneUid
    ) {}

    private static Set<String> collectFieldsByType(Class<?> clazz, boolean floatingOnly) {
        Set<String> names = new HashSet<>();
        for (Field f : clazz.getDeclaredFields()) {
            int mod = f.getModifiers();
            if (Modifier.isStatic(mod) || Modifier.isTransient(mod)) {
                continue;
            }
            Class<?> t = f.getType();
            if (floatingOnly) {
                if (t == double.class || t == Double.class || t == float.class || t == Float.class || t == double[].class) {
                    names.add(f.getName());
                }
            } else {
                if (t == int.class || t == long.class || t == double.class || t == float.class || t == boolean.class) {
                    if (!"bucketHourEpochSec".equals(f.getName())) {
                        names.add(f.getName());
                    }
                }
            }
        }
        return Set.copyOf(names);
    }

    private static final class PersistedIndicatorsFile {
        int schemaVersion = STATE_SCHEMA_VERSION;
        String updatedAt;
        List<DiagnosticIndicator> indicators = new ArrayList<>();
    }

    private static final class PersistedAnnotationsFile {
        int schemaVersion = STATE_SCHEMA_VERSION;
        String updatedAt;
        List<ServiceAnnotation> annotations = new ArrayList<>();
    }

    public static final class PersistedBackfillState {
        public int schemaVersion = STATE_SCHEMA_VERSION;
        public String updatedAt;
        public BackfillStatus status = new BackfillStatus();
        public Set<String> completedMonths = new java.util.LinkedHashSet<>();
    }

    private final Path rootDir;
    private final Path lanesRollupDir;
    private final Path mobileRollupDir;
    private final Path hostRollupDir;
    private final Path indicatorsFile;
    private final Path annotationsFile;
    private final Path backfillStateFile;
    private final int hotRingDays;
    private final Clock clock;
    private final Logger logger;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final Object shardIoLock = new Object();
    private final Object indicatorIoLock = new Object();
    private final Object annotationIoLock = new Object();
    private final Object coldCacheLock = new Object();
    private final Map<String, CachedColdLaneMonth> coldLaneMonthCache =
            new LinkedHashMap<>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedColdLaneMonth> eldest) {
                    return size() > MAX_CACHED_COLD_LANE_MONTHS;
                }
            };
    private long coldLaneDiskReadCount = 0L;
    private long indicatorsDiskWriteCount = 0L;
    private long annotationsDiskWriteCount = 0L;

    // Hot RAM ring keyed by (laneUid -> sorted hourEpochSec -> rollup)
    private final Map<String, TreeMap<Long, LaneHourRollup>> hotLaneRollups = new LinkedHashMap<>();
    private final Map<String, TreeMap<Long, MobileHourRollup>> hotMobileRollups = new LinkedHashMap<>();
    private final TreeMap<Long, HostHourRollup> hotHostRollups = new TreeMap<>();

    // Track dirty monthly shards needing flush
    private final Set<String> dirtyLaneMonths = new HashSet<>();
    private final Set<String> dirtyMobileMonths = new HashSet<>();
    private final Set<String> dirtyHostMonths = new HashSet<>();

    // Indicators keyed by (dtcCode + "|" + targetUid)
    private final LinkedHashMap<String, DiagnosticIndicator> indicatorsByKey = new LinkedHashMap<>();
    // Annotations sorted newest-first
    private final List<ServiceAnnotation> annotations = new ArrayList<>();

    public SubsystemHealthStore(Path stateDir, int hotRingDays, Clock clock, Logger logger) throws IOException {
        Objects.requireNonNull(stateDir, "stateDir");
        this.hotRingDays = Math.max(7, Math.min(365, hotRingDays));
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = logger != null ? logger : LoggerFactory.getLogger(SubsystemHealthStore.class);

        Path normalized = stateDir.toAbsolutePath().normalize();
        this.rootDir = normalized.resolve(ROOT_DIR_NAME);
        Path rollups = rootDir.resolve(ROLLUPS_DIR_NAME);
        this.lanesRollupDir = rollups.resolve(LANES_DIR_NAME);
        this.mobileRollupDir = rollups.resolve(MOBILE_DIR_NAME);
        this.hostRollupDir = rollups.resolve(HOST_DIR_NAME);
        this.indicatorsFile = rootDir.resolve(INDICATORS_FILE_NAME);
        this.annotationsFile = rootDir.resolve(ANNOTATIONS_FILE_NAME);
        this.backfillStateFile = rootDir.resolve(BACKFILL_STATE_FILE_NAME);

        if (Files.isDirectory(rootDir, LinkOption.NOFOLLOW_LINKS)) {
            cleanupAbandonedPartials();
            loadHotStateFromDisk();
        }
    }

    public Path rootDir() {
        return rootDir;
    }

    public Path lanesRollupDir() {
        return lanesRollupDir;
    }

    public Path mobileRollupDir() {
        return mobileRollupDir;
    }

    public Path hostRollupDir() {
        return hostRollupDir;
    }

    public Path indicatorsFile() {
        return indicatorsFile;
    }

    public Path annotationsFile() {
        return annotationsFile;
    }

    public Path backfillStateFile() {
        return backfillStateFile;
    }

    public int hotRingDays() {
        return hotRingDays;
    }

    public static String monthKey(long bucketHourEpochSec) {
        return SHARD_MONTH_FMT.format(Instant.ofEpochSecond(bucketHourEpochSec));
    }

    private void ensureDirectories() throws IOException {
        Files.createDirectories(lanesRollupDir);
        Files.createDirectories(mobileRollupDir);
        Files.createDirectories(hostRollupDir);
    }

    private void cleanupAbandonedPartials() {
        for (Path dir : List.of(rootDir, lanesRollupDir, mobileRollupDir, hostRollupDir)) {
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
            Instant now = clock.instant();
            long cutoffSec = hotRingCutoffEpochSec(now);
            Set<String> hotMonths = monthsCoveringRange(cutoffSec, now.getEpochSecond());

            for (String month : hotMonths) {
                for (LaneHourRollup r : readShard(lanesRollupDir, month, LaneHourRollup.class)) {
                    if (r != null && r.laneUid != null && r.bucketHourEpochSec >= cutoffSec) {
                        hotLaneRollups.computeIfAbsent(r.laneUid, k -> new TreeMap<>())
                                .put(r.bucketHourEpochSec, r);
                    }
                }
                for (MobileHourRollup r : readShard(mobileRollupDir, month, MobileHourRollup.class)) {
                    if (r != null && r.deviceUid != null && r.bucketHourEpochSec >= cutoffSec) {
                        hotMobileRollups.computeIfAbsent(r.deviceUid, k -> new TreeMap<>())
                                .put(r.bucketHourEpochSec, r);
                    }
                }
                for (HostHourRollup r : readShard(hostRollupDir, month, HostHourRollup.class)) {
                    if (r != null && r.bucketHourEpochSec >= cutoffSec) {
                        hotHostRollups.put(r.bucketHourEpochSec, r);
                    }
                }
            }

            loadIndicatorsFromDisk();
            loadAnnotationsFromDisk();
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void loadIndicatorsFromDisk() {
        indicatorsByKey.clear();
        String raw = readBoundedRegularFileUtf8(indicatorsFile, MAX_STATE_FILE_BYTES);
        if (raw == null) {
            return;
        }
        try {
            PersistedIndicatorsFile parsed = GSON.fromJson(raw, PersistedIndicatorsFile.class);
            if (parsed != null && parsed.indicators != null) {
                for (DiagnosticIndicator ind : parsed.indicators) {
                    if (ind != null && ind.dtcCode != null && ind.targetUid != null) {
                        if (ind.ack == null) {
                            ind.ack = new SubsystemHealthModels.AckMetadata();
                        }
                        if (ind.metrics == null) {
                            ind.metrics = new LinkedHashMap<>();
                        }
                        indicatorsByKey.put(ind.key(), ind);
                        if (indicatorsByKey.size() >= MAX_INDICATORS) {
                            break;
                        }
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("Ignoring unreadable subsystem health indicators state file {}: {}", indicatorsFile, e.getMessage());
        }
    }

    private void loadAnnotationsFromDisk() {
        annotations.clear();
        String raw = readBoundedRegularFileUtf8(annotationsFile, MAX_STATE_FILE_BYTES);
        if (raw == null) {
            return;
        }
        try {
            PersistedAnnotationsFile parsed = GSON.fromJson(raw, PersistedAnnotationsFile.class);
            if (parsed != null && parsed.annotations != null) {
                for (ServiceAnnotation ann : parsed.annotations) {
                    if (ann != null && ann.annotationId != null && !ann.annotationId.isBlank()) {
                        annotations.add(ann);
                        if (annotations.size() >= MAX_ANNOTATIONS) {
                            break;
                        }
                    }
                }
                sortAnnotationsNewestFirst();
            }
        } catch (Exception e) {
            logger.warn("Ignoring unreadable subsystem health annotations file {}: {}", annotationsFile, e.getMessage());
        }
    }

    public void upsertLaneRollup(LaneHourRollup rollup) {
        if (rollup == null || rollup.laneUid == null || rollup.laneUid.isBlank()) {
            return;
        }
        if (rollup.bucketHourUtc == null || rollup.bucketHourUtc.isBlank()) {
            rollup.bucketHourUtc = SubsystemHealthModels.hourIso(rollup.bucketHourEpochSec);
        }
        lock.writeLock().lock();
        try {
            hotLaneRollups.computeIfAbsent(rollup.laneUid, k -> new TreeMap<>())
                    .put(rollup.bucketHourEpochSec, rollup);
            dirtyLaneMonths.add(monthKey(rollup.bucketHourEpochSec));
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void upsertMobileRollup(MobileHourRollup rollup) {
        if (rollup == null || rollup.deviceUid == null || rollup.deviceUid.isBlank()) {
            return;
        }
        if (rollup.bucketHourUtc == null || rollup.bucketHourUtc.isBlank()) {
            rollup.bucketHourUtc = SubsystemHealthModels.hourIso(rollup.bucketHourEpochSec);
        }
        lock.writeLock().lock();
        try {
            hotMobileRollups.computeIfAbsent(rollup.deviceUid, k -> new TreeMap<>())
                    .put(rollup.bucketHourEpochSec, rollup);
            dirtyMobileMonths.add(monthKey(rollup.bucketHourEpochSec));
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void upsertHostRollup(HostHourRollup rollup) {
        if (rollup == null) {
            return;
        }
        if (rollup.bucketHourUtc == null || rollup.bucketHourUtc.isBlank()) {
            rollup.bucketHourUtc = SubsystemHealthModels.hourIso(rollup.bucketHourEpochSec);
        }
        lock.writeLock().lock();
        try {
            hotHostRollups.put(rollup.bucketHourEpochSec, rollup);
            dirtyHostMonths.add(monthKey(rollup.bucketHourEpochSec));
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Atomically flushes all dirty monthly {@code .ndjson.gz} shards to disk, merging with any
     * existing on-disk records in the same month so older hours evicted from hot RAM are preserved.
     */
    public void flushDirtyRollups() throws IOException {
        Set<String> laneMonthsToFlush;
        Set<String> mobileMonthsToFlush;
        Set<String> hostMonthsToFlush;
        Map<String, List<LaneHourRollup>> laneSnapshotsByMonth = new HashMap<>();
        Map<String, List<MobileHourRollup>> mobileSnapshotsByMonth = new HashMap<>();
        Map<String, List<HostHourRollup>> hostSnapshotsByMonth = new HashMap<>();

        lock.writeLock().lock();
        try {
            if (dirtyLaneMonths.isEmpty() && dirtyMobileMonths.isEmpty() && dirtyHostMonths.isEmpty()) {
                return;
            }
            laneMonthsToFlush = new HashSet<>(dirtyLaneMonths);
            mobileMonthsToFlush = new HashSet<>(dirtyMobileMonths);
            hostMonthsToFlush = new HashSet<>(dirtyHostMonths);

            for (String m : laneMonthsToFlush) {
                List<LaneHourRollup> list = new ArrayList<>();
                for (TreeMap<Long, LaneHourRollup> series : hotLaneRollups.values()) {
                    for (LaneHourRollup r : series.values()) {
                        if (m.equals(monthKey(r.bucketHourEpochSec))) {
                            list.add(r);
                        }
                    }
                }
                laneSnapshotsByMonth.put(m, list);
            }
            for (String m : mobileMonthsToFlush) {
                List<MobileHourRollup> list = new ArrayList<>();
                for (TreeMap<Long, MobileHourRollup> series : hotMobileRollups.values()) {
                    for (MobileHourRollup r : series.values()) {
                        if (m.equals(monthKey(r.bucketHourEpochSec))) {
                            list.add(r);
                        }
                    }
                }
                mobileSnapshotsByMonth.put(m, list);
            }
            for (String m : hostMonthsToFlush) {
                List<HostHourRollup> list = new ArrayList<>();
                for (HostHourRollup r : hotHostRollups.values()) {
                    if (m.equals(monthKey(r.bucketHourEpochSec))) {
                        list.add(r);
                    }
                }
                hostSnapshotsByMonth.put(m, list);
            }

            dirtyLaneMonths.clear();
            dirtyMobileMonths.clear();
            dirtyHostMonths.clear();
            evictExpiredHotRollupsLocked(clock.instant());
        } finally {
            lock.writeLock().unlock();
        }

        synchronized (shardIoLock) {
            ensureDirectories();

            for (String month : laneMonthsToFlush) {
                Map<String, LaneHourRollup> merged = new LinkedHashMap<>();
                for (LaneHourRollup existing : readShard(lanesRollupDir, month, LaneHourRollup.class)) {
                    if (existing != null && existing.laneUid != null) {
                        merged.put(existing.laneUid + "|" + existing.bucketHourEpochSec, existing);
                    }
                }
                for (LaneHourRollup live : laneSnapshotsByMonth.getOrDefault(month, List.of())) {
                    merged.put(live.laneUid + "|" + live.bucketHourEpochSec, live);
                }
                List<LaneHourRollup> sorted = new ArrayList<>(merged.values());
                sorted.sort(Comparator.comparing((LaneHourRollup r) -> r.laneUid != null ? r.laneUid : "")
                        .thenComparingLong(r -> r.bucketHourEpochSec));
                writeShardAtomically(lanesRollupDir, month, sorted);
            }

            for (String month : mobileMonthsToFlush) {
                Map<String, MobileHourRollup> merged = new LinkedHashMap<>();
                for (MobileHourRollup existing : readShard(mobileRollupDir, month, MobileHourRollup.class)) {
                    if (existing != null && existing.deviceUid != null) {
                        merged.put(existing.deviceUid + "|" + existing.bucketHourEpochSec, existing);
                    }
                }
                for (MobileHourRollup live : mobileSnapshotsByMonth.getOrDefault(month, List.of())) {
                    merged.put(live.deviceUid + "|" + live.bucketHourEpochSec, live);
                }
                List<MobileHourRollup> sorted = new ArrayList<>(merged.values());
                sorted.sort(Comparator.comparing((MobileHourRollup r) -> r.deviceUid != null ? r.deviceUid : "")
                        .thenComparingLong(r -> r.bucketHourEpochSec));
                writeShardAtomically(mobileRollupDir, month, sorted);
            }

            for (String month : hostMonthsToFlush) {
                TreeMap<Long, HostHourRollup> merged = new TreeMap<>();
                for (HostHourRollup existing : readShard(hostRollupDir, month, HostHourRollup.class)) {
                    if (existing != null) {
                        merged.put(existing.bucketHourEpochSec, existing);
                    }
                }
                for (HostHourRollup live : hostSnapshotsByMonth.getOrDefault(month, List.of())) {
                    merged.put(live.bucketHourEpochSec, live);
                }
                writeShardAtomically(hostRollupDir, month, merged.values());
            }
        }
    }

    /**
     * Merges historically backfilled rollups for a single UTC calendar month ({@code YYYY-MM})
     * into its compressed monthly {@code .ndjson.gz} shards and (when within the trailing hot ring)
     * into bounded hot RAM, while strictly preserving any existing richer live-accumulated buckets.
     *
     * @return number of lane + mobile hourly rollup records merged for this month
     */
    public int mergeBackfilledMonthRollups(
            String monthKey,
            Collection<LaneHourRollup> backfilledLanes,
            Collection<MobileHourRollup> backfilledMobiles,
            boolean rebuildMode,
            Set<String> activeLiveLaneHours,
            Set<String> activeLiveMobileHours
    ) throws IOException {
        if (monthKey == null || !SHARD_KEY_PATTERN.matcher(monthKey).matches()) {
            throw new IllegalArgumentException("Invalid monthly shard key: " + monthKey);
        }
        boolean hasLanes = backfilledLanes != null && !backfilledLanes.isEmpty();
        boolean hasMobiles = backfilledMobiles != null && !backfilledMobiles.isEmpty();
        if (!hasLanes && !hasMobiles) {
            return 0;
        }

        int writtenCount = 0;
        synchronized (shardIoLock) {
            ensureDirectories();

            // Snapshot any in-memory hot rollups for this month so live hours take precedence even before flush.
            Map<String, LaneHourRollup> hotLanesForMonth = new LinkedHashMap<>();
            Map<String, MobileHourRollup> hotMobilesForMonth = new LinkedHashMap<>();
            lock.readLock().lock();
            try {
                if (hasLanes) {
                    for (TreeMap<Long, LaneHourRollup> series : hotLaneRollups.values()) {
                        for (LaneHourRollup r : series.values()) {
                            if (r != null && r.laneUid != null && monthKey.equals(monthKey(r.bucketHourEpochSec))) {
                                hotLanesForMonth.put(r.laneUid + "|" + r.bucketHourEpochSec, r);
                            }
                        }
                    }
                }
                if (hasMobiles) {
                    for (TreeMap<Long, MobileHourRollup> series : hotMobileRollups.values()) {
                        for (MobileHourRollup r : series.values()) {
                            if (r != null && r.deviceUid != null && monthKey.equals(monthKey(r.bucketHourEpochSec))) {
                                hotMobilesForMonth.put(r.deviceUid + "|" + r.bucketHourEpochSec, r);
                            }
                        }
                    }
                }
            } finally {
                lock.readLock().unlock();
            }

            List<LaneHourRollup> mergedLaneUpdatesForHot = new ArrayList<>();
            if (hasLanes) {
                Map<String, LaneHourRollup> merged = new LinkedHashMap<>();
                for (LaneHourRollup existing : readShard(lanesRollupDir, monthKey, LaneHourRollup.class)) {
                    if (existing != null && existing.laneUid != null) {
                        merged.put(existing.laneUid + "|" + existing.bucketHourEpochSec, existing);
                    }
                }
                merged.putAll(hotLanesForMonth);
                for (LaneHourRollup cand : backfilledLanes) {
                    if (cand == null || cand.laneUid == null || cand.laneUid.isBlank()) {
                        continue;
                    }
                    if (!monthKey.equals(monthKey(cand.bucketHourEpochSec))) {
                        continue;
                    }
                    if (cand.bucketHourUtc == null || cand.bucketHourUtc.isBlank()) {
                        cand.bucketHourUtc = SubsystemHealthModels.hourIso(cand.bucketHourEpochSec);
                    }
                    String key = cand.laneUid + "|" + cand.bucketHourEpochSec;
                    LaneHourRollup existing = merged.get(key);
                    boolean liveProtected = activeLiveLaneHours != null && activeLiveLaneHours.contains(key);
                    LaneHourRollup resolved = mergeLaneRollupPreservingLive(existing, cand, rebuildMode && !liveProtected);
                    merged.put(key, resolved);
                    mergedLaneUpdatesForHot.add(resolved);
                    writtenCount++;
                }
                List<LaneHourRollup> sorted = new ArrayList<>(merged.values());
                sorted.sort(Comparator.comparing((LaneHourRollup r) -> r.laneUid != null ? r.laneUid : "")
                        .thenComparingLong(r -> r.bucketHourEpochSec));
                writeShardAtomically(lanesRollupDir, monthKey, sorted);
            }

            List<MobileHourRollup> mergedMobileUpdatesForHot = new ArrayList<>();
            if (hasMobiles) {
                Map<String, MobileHourRollup> merged = new LinkedHashMap<>();
                for (MobileHourRollup existing : readShard(mobileRollupDir, monthKey, MobileHourRollup.class)) {
                    if (existing != null && existing.deviceUid != null) {
                        merged.put(existing.deviceUid + "|" + existing.bucketHourEpochSec, existing);
                    }
                }
                merged.putAll(hotMobilesForMonth);
                for (MobileHourRollup cand : backfilledMobiles) {
                    if (cand == null || cand.deviceUid == null || cand.deviceUid.isBlank()) {
                        continue;
                    }
                    if (!monthKey.equals(monthKey(cand.bucketHourEpochSec))) {
                        continue;
                    }
                    if (cand.bucketHourUtc == null || cand.bucketHourUtc.isBlank()) {
                        cand.bucketHourUtc = SubsystemHealthModels.hourIso(cand.bucketHourEpochSec);
                    }
                    String key = cand.deviceUid + "|" + cand.bucketHourEpochSec;
                    MobileHourRollup existing = merged.get(key);
                    boolean liveProtected = activeLiveMobileHours != null && activeLiveMobileHours.contains(key);
                    MobileHourRollup resolved = mergeMobileRollupPreservingLive(existing, cand, rebuildMode && !liveProtected);
                    merged.put(key, resolved);
                    mergedMobileUpdatesForHot.add(resolved);
                    writtenCount++;
                }
                List<MobileHourRollup> sorted = new ArrayList<>(merged.values());
                sorted.sort(Comparator.comparing((MobileHourRollup r) -> r.deviceUid != null ? r.deviceUid : "")
                        .thenComparingLong(r -> r.bucketHourEpochSec));
                writeShardAtomically(mobileRollupDir, monthKey, sorted);
            }

            // Refresh bounded hot RAM ring for hours within hotRingDays without clobbering concurrent live updates.
            long hotCutoff = hotRingCutoffEpochSec(clock.instant());
            lock.writeLock().lock();
            try {
                for (LaneHourRollup r : mergedLaneUpdatesForHot) {
                    if (r.bucketHourEpochSec >= hotCutoff) {
                        TreeMap<Long, LaneHourRollup> series = hotLaneRollups.computeIfAbsent(r.laneUid, k -> new TreeMap<>());
                        LaneHourRollup cur = series.get(r.bucketHourEpochSec);
                        String key = r.laneUid + "|" + r.bucketHourEpochSec;
                        boolean liveProtected = activeLiveLaneHours != null && activeLiveLaneHours.contains(key);
                        series.put(r.bucketHourEpochSec, mergeLaneRollupPreservingLive(cur, r, rebuildMode && !liveProtected));
                    }
                }
                for (MobileHourRollup r : mergedMobileUpdatesForHot) {
                    if (r.bucketHourEpochSec >= hotCutoff) {
                        TreeMap<Long, MobileHourRollup> series = hotMobileRollups.computeIfAbsent(r.deviceUid, k -> new TreeMap<>());
                        MobileHourRollup cur = series.get(r.bucketHourEpochSec);
                        String key = r.deviceUid + "|" + r.bucketHourEpochSec;
                        boolean liveProtected = activeLiveMobileHours != null && activeLiveMobileHours.contains(key);
                        series.put(r.bucketHourEpochSec, mergeMobileRollupPreservingLive(cur, r, rebuildMode && !liveProtected));
                    }
                }
            } finally {
                lock.writeLock().unlock();
            }
        }
        return writtenCount;
    }

    /**
     * Loads the atomic backfill checkpoint file ({@code backfill-state.v1.json}), or returns {@code null}
     * if no checkpoint exists yet.
     */
    public PersistedBackfillState loadBackfillState() {
        String raw = readBoundedRegularFileUtf8(backfillStateFile, MAX_STATE_FILE_BYTES);
        if (raw == null) {
            return null;
        }
        try {
            PersistedBackfillState parsed = GSON.fromJson(raw, PersistedBackfillState.class);
            if (parsed != null) {
                if (parsed.status == null) {
                    parsed.status = new BackfillStatus();
                }
                if (parsed.completedMonths == null) {
                    parsed.completedMonths = new java.util.LinkedHashSet<>();
                }
                return parsed;
            }
        } catch (Exception e) {
            logger.warn("Ignoring unreadable subsystem health backfill state file {}: {}", backfillStateFile, e.getMessage());
        }
        return null;
    }

    /**
     * Atomically persists the backfill worker progress and completed calendar months set to
     * {@code backfill-state.v1.json} with {@code 0600} permissions and {@code ATOMIC_MOVE}.
     */
    public void saveBackfillState(BackfillStatus status, Collection<String> completedMonths) throws IOException {
        PersistedBackfillState payload = new PersistedBackfillState();
        payload.schemaVersion = STATE_SCHEMA_VERSION;
        payload.updatedAt = clock.instant().toString();
        payload.status = status != null ? status.copy() : new BackfillStatus();
        payload.completedMonths = new java.util.LinkedHashSet<>();
        if (completedMonths != null) {
            for (String m : completedMonths) {
                if (m != null && SHARD_KEY_PATTERN.matcher(m).matches()) {
                    payload.completedMonths.add(m);
                }
            }
        }
        synchronized (shardIoLock) {
            writeJsonAtomically(backfillStateFile, payload);
        }
    }

    static LaneHourRollup mergeLaneRollupPreservingLive(
            LaneHourRollup existing,
            LaneHourRollup backfilled,
            boolean allowRebuildReplace
    ) {
        if (existing == null) {
            return backfilled;
        }
        if (backfilled == null) {
            return existing;
        }
        // Even during rebuild, never clobber an existing bucket that has strictly richer sample depth.
        boolean preferExisting = !allowRebuildReplace
                || laneRichnessScore(existing) > laneRichnessScore(backfilled);
        LaneHourRollup primary = preferExisting ? existing : backfilled;
        LaneHourRollup secondary = preferExisting ? backfilled : existing;

        LaneHourRollup out = copyLaneRollup(primary);
        if (isBlank(out.bucketHourUtc)) out.bucketHourUtc = secondary.bucketHourUtc;
        if (isBlank(out.laneLabel) || out.laneLabel.equals(out.laneUid)) {
            if (!isBlank(secondary.laneLabel)) out.laneLabel = secondary.laneLabel;
        }
        if (isBlank(out.equipmentFamily) || "GENERIC_RPM".equals(out.equipmentFamily)) {
            if (!isBlank(secondary.equipmentFamily)) out.equipmentFamily = secondary.equipmentFamily;
        }
        if (isBlank(out.driverModel) && !isBlank(secondary.driverModel)) out.driverModel = secondary.driverModel;
        if (isBlank(out.operationalView) && !isBlank(secondary.operationalView)) out.operationalView = secondary.operationalView;

        if (out.gammaSampleCount <= 0L && secondary.gammaSampleCount > 0L) {
            out.gammaSampleCount = secondary.gammaSampleCount;
            out.gammaBgMean = secondary.gammaBgMean;
            out.gammaBgP50 = secondary.gammaBgP50;
            out.gammaBgP95 = secondary.gammaBgP95;
            out.gammaBgMin = secondary.gammaBgMin;
            out.gammaBgMax = secondary.gammaBgMax;
            out.gammaBgVariance = secondary.gammaBgVariance;
            out.gammaFanoRatio = secondary.gammaFanoRatio;
        }
        if (out.gammaChannelMeans == null && secondary.gammaChannelMeans != null) {
            out.gammaChannelMeans = secondary.gammaChannelMeans.clone();
            out.gammaChannelMin = secondary.gammaChannelMin != null ? secondary.gammaChannelMin.clone() : null;
            out.gammaChannelMax = secondary.gammaChannelMax != null ? secondary.gammaChannelMax.clone() : null;
            out.gammaChannelFano = secondary.gammaChannelFano != null ? secondary.gammaChannelFano.clone() : null;
            out.gammaChannelBidirectionalSpikes = secondary.gammaChannelBidirectionalSpikes != null
                    ? secondary.gammaChannelBidirectionalSpikes.clone() : null;
        }
        if (out.neutronSampleCount <= 0L && secondary.neutronSampleCount > 0L) {
            out.neutronSampleCount = secondary.neutronSampleCount;
            out.neutronBgMean = secondary.neutronBgMean;
            out.neutronBgP50 = secondary.neutronBgP50;
            out.neutronBgP95 = secondary.neutronBgP95;
            out.neutronBgMax = secondary.neutronBgMax;
            out.neutronBgVariance = secondary.neutronBgVariance;
            out.neutronFanoRatio = secondary.neutronFanoRatio;
        }
        if (out.neutronChannelMeans == null && secondary.neutronChannelMeans != null) {
            out.neutronChannelMeans = secondary.neutronChannelMeans.clone();
            out.neutronChannelMax = secondary.neutronChannelMax != null ? secondary.neutronChannelMax.clone() : null;
            out.neutronChannelSpikes = secondary.neutronChannelSpikes != null ? secondary.neutronChannelSpikes.clone() : null;
        }
        if (out.gammaHighCount == 0) out.gammaHighCount = secondary.gammaHighCount;
        if (out.gammaLowCount == 0) out.gammaLowCount = secondary.gammaLowCount;
        if (out.neutronHighCount == 0) out.neutronHighCount = secondary.neutronHighCount;
        if (out.gammaHighQuickRecoveryCount == 0) out.gammaHighQuickRecoveryCount = secondary.gammaHighQuickRecoveryCount;
        if (out.subThresholdGammaAlarmCount == 0) out.subThresholdGammaAlarmCount = secondary.subThresholdGammaAlarmCount;
        if (out.bgSuppressionDipCount == 0) out.bgSuppressionDipCount = secondary.bgSuppressionDipCount;
        if (out.masterOnlyGammaInducedNeutronAlarms == 0) {
            out.masterOnlyGammaInducedNeutronAlarms = secondary.masterOnlyGammaInducedNeutronAlarms;
        }
        if (out.occupancyCount == 0 && secondary.occupancyCount > 0) {
            out.occupancyCount = secondary.occupancyCount;
            out.gammaAlarmCount = secondary.gammaAlarmCount;
            out.neutronAlarmCount = secondary.neutronAlarmCount;
            out.gammaAndNeutronAlarmCount = secondary.gammaAndNeutronAlarmCount;
            out.ghostOccupancyLt1s = secondary.ghostOccupancyLt1s;
        }
        if (out.speedSampleCount == 0 && out.speedMissingOrZero == 0 && out.speedArtifactGt100Count == 0) {
            out.speedSampleCount = secondary.speedSampleCount;
            out.speedMissingOrZero = secondary.speedMissingOrZero;
            out.speedArtifactGt100Count = secondary.speedArtifactGt100Count;
            out.speedModeKph = secondary.speedModeKph;
        } else if (out.speedModeKph == null && secondary.speedModeKph != null) {
            out.speedModeKph = secondary.speedModeKph;
        }
        if (out.tamperTransitionCount == 0 && out.tamperActiveSeconds == 0) {
            out.tamperTransitionCount = secondary.tamperTransitionCount;
            out.tamperActiveSeconds = secondary.tamperActiveSeconds;
            out.tamperMedianDwellSec = secondary.tamperMedianDwellSec;
            out.tamperToOfflineMinutes = secondary.tamperToOfflineMinutes;
        } else if (out.tamperToOfflineMinutes == null && secondary.tamperToOfflineMinutes != null) {
            out.tamperToOfflineMinutes = secondary.tamperToOfflineMinutes;
        }
        if (out.unexpectedPowerCycleCount == 0) out.unexpectedPowerCycleCount = secondary.unexpectedPowerCycleCount;
        if (out.setupConfigChangeCount == 0) out.setupConfigChangeCount = secondary.setupConfigChangeCount;
        if (out.detectorDisabledMaskChanged == 0) out.detectorDisabledMaskChanged = secondary.detectorDisabledMaskChanged;
        if (isBlank(out.latestDetectorMask)) out.latestDetectorMask = secondary.latestDetectorMask;
        if (isBlank(out.setupChangeSummary)) out.setupChangeSummary = secondary.setupChangeSummary;
        if (out.controllerClockSkewMinutes == null) out.controllerClockSkewMinutes = secondary.controllerClockSkewMinutes;

        if (out.rpmDisconnectCount == 0 && out.rpmOfflineSeconds == 0) {
            out.rpmDisconnectCount = secondary.rpmDisconnectCount;
            out.rpmOfflineSeconds = secondary.rpmOfflineSeconds;
        }
        if (out.cameraDisconnectCount == 0 && out.cameraOfflineSeconds == 0) {
            out.cameraDisconnectCount = secondary.cameraDisconnectCount;
            out.cameraOfflineSeconds = secondary.cameraOfflineSeconds;
        }
        if (out.nightLowLumaPct == null) out.nightLowLumaPct = secondary.nightLowLumaPct;
        if (out.ocrAttemptCount == 0 && secondary.ocrAttemptCount > 0) {
            out.ocrAttemptCount = secondary.ocrAttemptCount;
            out.ocrSuccessCount = secondary.ocrSuccessCount;
            out.ocrConfidenceP50 = secondary.ocrConfidenceP50;
        }
        if (out.webrelayErrorCount == 0) out.webrelayErrorCount = secondary.webrelayErrorCount;
        if ((out.faultTicks == null || out.faultTicks.isEmpty())
                && secondary.faultTicks != null && !secondary.faultTicks.isEmpty()) {
            out.faultTicks = new ArrayList<>(secondary.faultTicks);
        }
        return out;
    }

    static MobileHourRollup mergeMobileRollupPreservingLive(
            MobileHourRollup existing,
            MobileHourRollup backfilled,
            boolean allowRebuildReplace
    ) {
        if (existing == null) {
            return backfilled;
        }
        if (backfilled == null) {
            return existing;
        }
        boolean preferExisting = !allowRebuildReplace
                || mobileRichnessScore(existing) > mobileRichnessScore(backfilled);
        MobileHourRollup primary = preferExisting ? existing : backfilled;
        MobileHourRollup secondary = preferExisting ? backfilled : existing;

        MobileHourRollup out = copyMobileRollup(primary);
        if (isBlank(out.bucketHourUtc)) out.bucketHourUtc = secondary.bucketHourUtc;
        if (isBlank(out.label) || out.label.equals(out.deviceUid)) {
            if (!isBlank(secondary.label)) out.label = secondary.label;
        }
        if (isBlank(out.deviceModel)) out.deviceModel = secondary.deviceModel;
        if (isBlank(out.firmwareVersion) || "unknown".equalsIgnoreCase(out.firmwareVersion)) {
            if (!isBlank(secondary.firmwareVersion)) out.firmwareVersion = secondary.firmwareVersion;
        }
        if (isBlank(out.equipmentFamily)) out.equipmentFamily = secondary.equipmentFamily;
        if (out.batteryChargeMinPct == null) out.batteryChargeMinPct = secondary.batteryChargeMinPct;
        if (out.batteryChargeMaxPct == null) out.batteryChargeMaxPct = secondary.batteryChargeMaxPct;
        if (out.estimatedFullRuntimeMin == null) out.estimatedFullRuntimeMin = secondary.estimatedFullRuntimeMin;
        if (out.coldStartStabP50Sec == null) out.coldStartStabP50Sec = secondary.coldStartStabP50Sec;
        if (out.coldStartStabP95Sec == null) out.coldStartStabP95Sec = secondary.coldStartStabP95Sec;
        if (out.stabilizationLockLossCount == 0) out.stabilizationLockLossCount = secondary.stabilizationLockLossCount;
        if (out.k40PeakDriftPct == null) out.k40PeakDriftPct = secondary.k40PeakDriftPct;
        if (out.energyResolutionFwhmPct == null) out.energyResolutionFwhmPct = secondary.energyResolutionFwhmPct;
        if (out.rtcClockSkewMaxSec == null) out.rtcClockSkewMaxSec = secondary.rtcClockSkewMaxSec;
        if (out.gpsFixSamples == 0 && secondary.gpsFixSamples > 0) {
            out.gpsFixSamples = secondary.gpsFixSamples;
            out.gpsFixLostSamples = secondary.gpsFixLostSamples;
        }
        if (out.disconnectCount == 0 && out.offlineSeconds == 0) {
            out.disconnectCount = secondary.disconnectCount;
            out.offlineSeconds = secondary.offlineSeconds;
        }
        return out;
    }

    private static long laneRichnessScore(LaneHourRollup r) {
        if (r == null) return 0L;
        return Math.max(0L, r.gammaSampleCount)
                + Math.max(0L, r.neutronSampleCount)
                + (Math.max(0L, r.occupancyCount) * 10L)
                + (Math.max(0L, r.tamperTransitionCount) * 10L)
                + (Math.max(0L, r.ocrAttemptCount) * 5L)
                + (Math.max(0L, r.rpmDisconnectCount) * 5L)
                + (Math.max(0L, r.cameraDisconnectCount) * 5L)
                + (Math.max(0L, r.setupConfigChangeCount) * 5L)
                + (Math.max(0L, r.unexpectedPowerCycleCount) * 5L)
                + (r.nightLowLumaPct != null ? 10L : 0L)
                + (Math.max(0L, r.webrelayErrorCount) * 5L);
    }

    private static long mobileRichnessScore(MobileHourRollup r) {
        if (r == null) return 0L;
        long score = Math.max(0L, r.gpsFixSamples) + (Math.max(0L, r.disconnectCount) * 5L)
                + (Math.max(0L, r.stabilizationLockLossCount) * 5L);
        if (r.batteryChargeMinPct != null) score += 10L;
        if (r.estimatedFullRuntimeMin != null) score += 10L;
        if (r.coldStartStabP50Sec != null) score += 10L;
        if (r.k40PeakDriftPct != null) score += 10L;
        if (r.energyResolutionFwhmPct != null) score += 10L;
        if (r.rtcClockSkewMaxSec != null) score += 10L;
        return score;
    }

    private static LaneHourRollup copyLaneRollup(LaneHourRollup s) {
        LaneHourRollup c = new LaneHourRollup();
        c.bucketHourEpochSec = s.bucketHourEpochSec;
        c.bucketHourUtc = s.bucketHourUtc;
        c.laneUid = s.laneUid;
        c.laneLabel = s.laneLabel;
        c.equipmentFamily = s.equipmentFamily;
        c.driverModel = s.driverModel;
        c.operationalView = s.operationalView;
        c.gammaSampleCount = s.gammaSampleCount;
        c.gammaBgMean = s.gammaBgMean;
        c.gammaBgP50 = s.gammaBgP50;
        c.gammaBgP95 = s.gammaBgP95;
        c.gammaBgMin = s.gammaBgMin;
        c.gammaBgMax = s.gammaBgMax;
        c.gammaBgVariance = s.gammaBgVariance;
        c.gammaFanoRatio = s.gammaFanoRatio;
        c.gammaChannelMeans = s.gammaChannelMeans != null ? s.gammaChannelMeans.clone() : null;
        c.gammaChannelMin = s.gammaChannelMin != null ? s.gammaChannelMin.clone() : null;
        c.gammaChannelMax = s.gammaChannelMax != null ? s.gammaChannelMax.clone() : null;
        c.gammaChannelFano = s.gammaChannelFano != null ? s.gammaChannelFano.clone() : null;
        c.gammaChannelBidirectionalSpikes = s.gammaChannelBidirectionalSpikes != null
                ? s.gammaChannelBidirectionalSpikes.clone() : null;
        c.neutronSampleCount = s.neutronSampleCount;
        c.neutronBgMean = s.neutronBgMean;
        c.neutronBgP50 = s.neutronBgP50;
        c.neutronBgP95 = s.neutronBgP95;
        c.neutronBgMax = s.neutronBgMax;
        c.neutronBgVariance = s.neutronBgVariance;
        c.neutronFanoRatio = s.neutronFanoRatio;
        c.neutronChannelMeans = s.neutronChannelMeans != null ? s.neutronChannelMeans.clone() : null;
        c.neutronChannelMax = s.neutronChannelMax != null ? s.neutronChannelMax.clone() : null;
        c.neutronChannelSpikes = s.neutronChannelSpikes != null ? s.neutronChannelSpikes.clone() : null;
        c.gammaHighCount = s.gammaHighCount;
        c.gammaLowCount = s.gammaLowCount;
        c.neutronHighCount = s.neutronHighCount;
        c.gammaHighQuickRecoveryCount = s.gammaHighQuickRecoveryCount;
        c.subThresholdGammaAlarmCount = s.subThresholdGammaAlarmCount;
        c.bgSuppressionDipCount = s.bgSuppressionDipCount;
        c.masterOnlyGammaInducedNeutronAlarms = s.masterOnlyGammaInducedNeutronAlarms;
        c.occupancyCount = s.occupancyCount;
        c.gammaAlarmCount = s.gammaAlarmCount;
        c.neutronAlarmCount = s.neutronAlarmCount;
        c.gammaAndNeutronAlarmCount = s.gammaAndNeutronAlarmCount;
        c.ghostOccupancyLt1s = s.ghostOccupancyLt1s;
        c.speedSampleCount = s.speedSampleCount;
        c.speedMissingOrZero = s.speedMissingOrZero;
        c.speedArtifactGt100Count = s.speedArtifactGt100Count;
        c.speedModeKph = s.speedModeKph;
        c.tamperTransitionCount = s.tamperTransitionCount;
        c.tamperActiveSeconds = s.tamperActiveSeconds;
        c.tamperMedianDwellSec = s.tamperMedianDwellSec;
        c.tamperToOfflineMinutes = s.tamperToOfflineMinutes;
        c.unexpectedPowerCycleCount = s.unexpectedPowerCycleCount;
        c.setupConfigChangeCount = s.setupConfigChangeCount;
        c.detectorDisabledMaskChanged = s.detectorDisabledMaskChanged;
        c.latestDetectorMask = s.latestDetectorMask;
        c.setupChangeSummary = s.setupChangeSummary;
        c.controllerClockSkewMinutes = s.controllerClockSkewMinutes;
        c.rpmDisconnectCount = s.rpmDisconnectCount;
        c.rpmOfflineSeconds = s.rpmOfflineSeconds;
        c.cameraDisconnectCount = s.cameraDisconnectCount;
        c.cameraOfflineSeconds = s.cameraOfflineSeconds;
        c.nightLowLumaPct = s.nightLowLumaPct;
        c.ocrAttemptCount = s.ocrAttemptCount;
        c.ocrSuccessCount = s.ocrSuccessCount;
        c.ocrConfidenceP50 = s.ocrConfidenceP50;
        c.webrelayErrorCount = s.webrelayErrorCount;
        c.faultTicks = s.faultTicks != null ? new ArrayList<>(s.faultTicks) : null;
        return c;
    }

    private static MobileHourRollup copyMobileRollup(MobileHourRollup s) {
        MobileHourRollup c = new MobileHourRollup();
        c.bucketHourEpochSec = s.bucketHourEpochSec;
        c.bucketHourUtc = s.bucketHourUtc;
        c.deviceUid = s.deviceUid;
        c.label = s.label;
        c.deviceModel = s.deviceModel;
        c.firmwareVersion = s.firmwareVersion;
        c.equipmentFamily = s.equipmentFamily;
        c.batteryChargeMinPct = s.batteryChargeMinPct;
        c.batteryChargeMaxPct = s.batteryChargeMaxPct;
        c.estimatedFullRuntimeMin = s.estimatedFullRuntimeMin;
        c.coldStartStabP50Sec = s.coldStartStabP50Sec;
        c.coldStartStabP95Sec = s.coldStartStabP95Sec;
        c.stabilizationLockLossCount = s.stabilizationLockLossCount;
        c.k40PeakDriftPct = s.k40PeakDriftPct;
        c.energyResolutionFwhmPct = s.energyResolutionFwhmPct;
        c.rtcClockSkewMaxSec = s.rtcClockSkewMaxSec;
        c.gpsFixSamples = s.gpsFixSamples;
        c.gpsFixLostSamples = s.gpsFixLostSamples;
        c.disconnectCount = s.disconnectCount;
        c.offlineSeconds = s.offlineSeconds;
        return c;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * Queries lane rollups across {@code [startEpochSec, endEpochSec]} (inclusive), reading hot
     * RAM first and transparently loading older monthly shards from disk when {@code startEpochSec}
     * precedes the hot RAM ring cutoff.
     */
    public Map<String, List<LaneHourRollup>> queryLaneRollups(long startEpochSec, long endEpochSec, String laneUidFilter) {
        lock.readLock().lock();
        Map<String, TreeMap<Long, LaneHourRollup>> result = new LinkedHashMap<>();
        long hotCutoff;
        try {
            hotCutoff = hotRingCutoffEpochSec(clock.instant());
            for (Map.Entry<String, TreeMap<Long, LaneHourRollup>> entry : hotLaneRollups.entrySet()) {
                String uid = entry.getKey();
                if (laneUidFilter != null && !laneUidFilter.equals(uid)) {
                    continue;
                }
                var sub = entry.getValue().subMap(startEpochSec, true, endEpochSec, true);
                if (!sub.isEmpty()) {
                    result.computeIfAbsent(uid, k -> new TreeMap<>()).putAll(sub);
                }
            }
        } finally {
            lock.readLock().unlock();
        }

        if (startEpochSec < hotCutoff) {
            Set<String> coldMonths = monthsCoveringRange(startEpochSec, Math.min(endEpochSec, hotCutoff));
            if (laneUidFilter == null) {
                for (String month : coldMonths) {
                    Map<String, List<LaneHourRollup>> monthByLane = readOrCacheColdLaneMonth(month);
                    for (Map.Entry<String, List<LaneHourRollup>> e : monthByLane.entrySet()) {
                        String uid = e.getKey();
                        for (LaneHourRollup r : e.getValue()) {
                            if (r.bucketHourEpochSec >= startEpochSec && r.bucketHourEpochSec <= endEpochSec) {
                                result.computeIfAbsent(uid, k -> new TreeMap<>())
                                        .putIfAbsent(r.bucketHourEpochSec, r);
                            }
                        }
                    }
                }
            } else {
                String uidJsonToken = GSON.toJson(laneUidFilter);
                for (String month : coldMonths) {
                    List<LaneHourRollup> cachedLane = lookupCachedColdLane(month, laneUidFilter);
                    List<LaneHourRollup> rows = cachedLane != null
                            ? cachedLane
                            : readShard(lanesRollupDir, month, LaneHourRollup.class, uidJsonToken);
                    for (LaneHourRollup r : rows) {
                        if (r != null && laneUidFilter.equals(r.laneUid)
                                && r.bucketHourEpochSec >= startEpochSec && r.bucketHourEpochSec <= endEpochSec) {
                            result.computeIfAbsent(r.laneUid, k -> new TreeMap<>())
                                    .putIfAbsent(r.bucketHourEpochSec, r);
                        }
                    }
                }
            }
        }

        Map<String, List<LaneHourRollup>> out = new LinkedHashMap<>(result.size());
        for (Map.Entry<String, TreeMap<Long, LaneHourRollup>> entry : result.entrySet()) {
            out.put(entry.getKey(), new ArrayList<>(entry.getValue().values()));
        }
        return out;
    }

    public Map<String, List<MobileHourRollup>> queryMobileRollups(long startEpochSec, long endEpochSec, String deviceUidFilter) {
        lock.readLock().lock();
        Map<String, TreeMap<Long, MobileHourRollup>> result = new LinkedHashMap<>();
        long hotCutoff;
        try {
            hotCutoff = hotRingCutoffEpochSec(clock.instant());
            for (Map.Entry<String, TreeMap<Long, MobileHourRollup>> entry : hotMobileRollups.entrySet()) {
                String uid = entry.getKey();
                if (deviceUidFilter != null && !deviceUidFilter.equals(uid)) {
                    continue;
                }
                var sub = entry.getValue().subMap(startEpochSec, true, endEpochSec, true);
                if (!sub.isEmpty()) {
                    result.computeIfAbsent(uid, k -> new TreeMap<>()).putAll(sub);
                }
            }
        } finally {
            lock.readLock().unlock();
        }

        if (startEpochSec < hotCutoff) {
            Set<String> coldMonths = monthsCoveringRange(startEpochSec, Math.min(endEpochSec, hotCutoff));
            String deviceJsonToken = deviceUidFilter != null ? GSON.toJson(deviceUidFilter) : null;
            for (String month : coldMonths) {
                for (MobileHourRollup r : readShard(mobileRollupDir, month, MobileHourRollup.class, deviceJsonToken)) {
                    if (r == null || r.deviceUid == null) {
                        continue;
                    }
                    if (deviceUidFilter != null && !deviceUidFilter.equals(r.deviceUid)) {
                        continue;
                    }
                    if (r.bucketHourEpochSec >= startEpochSec && r.bucketHourEpochSec <= endEpochSec) {
                        result.computeIfAbsent(r.deviceUid, k -> new TreeMap<>())
                                .putIfAbsent(r.bucketHourEpochSec, r);
                    }
                }
            }
        }

        Map<String, List<MobileHourRollup>> out = new LinkedHashMap<>(result.size());
        for (Map.Entry<String, TreeMap<Long, MobileHourRollup>> entry : result.entrySet()) {
            out.put(entry.getKey(), new ArrayList<>(entry.getValue().values()));
        }
        return out;
    }

    public List<HostHourRollup> queryHostRollups(long startEpochSec, long endEpochSec) {
        lock.readLock().lock();
        TreeMap<Long, HostHourRollup> result = new TreeMap<>();
        long hotCutoff;
        try {
            hotCutoff = hotRingCutoffEpochSec(clock.instant());
            result.putAll(hotHostRollups.subMap(startEpochSec, true, endEpochSec, true));
        } finally {
            lock.readLock().unlock();
        }

        if (startEpochSec < hotCutoff) {
            Set<String> coldMonths = monthsCoveringRange(startEpochSec, Math.min(endEpochSec, hotCutoff));
            for (String month : coldMonths) {
                for (HostHourRollup r : readShard(hostRollupDir, month, HostHourRollup.class)) {
                    if (r != null && r.bucketHourEpochSec >= startEpochSec && r.bucketHourEpochSec <= endEpochSec) {
                        result.putIfAbsent(r.bucketHourEpochSec, r);
                    }
                }
            }
        }
        return new ArrayList<>(result.values());
    }

    public Map<String, DiagnosticIndicator> snapshotIndicatorsByKey() {
        lock.readLock().lock();
        try {
            return new LinkedHashMap<>(indicatorsByKey);
        } finally {
            lock.readLock().unlock();
        }
    }

    public DiagnosticIndicator findIndicatorById(String indicatorId) {
        if (indicatorId == null || indicatorId.isBlank()) {
            return null;
        }
        lock.readLock().lock();
        try {
            for (DiagnosticIndicator ind : indicatorsByKey.values()) {
                if (indicatorId.equals(ind.indicatorId)) {
                    return ind;
                }
            }
            return null;
        } finally {
            lock.readLock().unlock();
        }
    }

    public void saveIndicators(Collection<DiagnosticIndicator> updated) throws IOException {
        synchronized (indicatorIoLock) {
            PersistedIndicatorsFile payload = new PersistedIndicatorsFile();
            payload.updatedAt = clock.instant().toString();
            boolean hadExisting;
            lock.writeLock().lock();
            try {
                hadExisting = !indicatorsByKey.isEmpty() || Files.exists(indicatorsFile, LinkOption.NOFOLLOW_LINKS);
                indicatorsByKey.clear();
                if (updated != null) {
                    for (DiagnosticIndicator ind : updated) {
                        if (ind != null && ind.dtcCode != null && ind.targetUid != null) {
                            indicatorsByKey.put(ind.key(), ind);
                            if (indicatorsByKey.size() >= MAX_INDICATORS) {
                                break;
                            }
                        }
                    }
                }
                payload.indicators.addAll(indicatorsByKey.values());
            } finally {
                lock.writeLock().unlock();
            }
            if (payload.indicators.isEmpty() && !hadExisting) {
                return;
            }
            writeJsonAtomically(indicatorsFile, payload);
            indicatorsDiskWriteCount++;
        }
    }

    public List<ServiceAnnotation> listAnnotations() {
        lock.readLock().lock();
        try {
            return new ArrayList<>(annotations);
        } finally {
            lock.readLock().unlock();
        }
    }

    public ServiceAnnotation addAnnotation(ServiceAnnotation annotation) throws IOException {
        Objects.requireNonNull(annotation, "annotation");
        addAnnotations(List.of(annotation));
        return annotation;
    }

    /**
     * Atomically appends one or more service annotations, sorts newest-first, enforces
     * {@link #MAX_ANNOTATIONS}, and flushes {@code annotations.v1.json} to disk once.
     */
    public List<ServiceAnnotation> addAnnotations(Collection<ServiceAnnotation> additions) throws IOException {
        if (additions == null || additions.isEmpty()) {
            return List.of();
        }
        List<ServiceAnnotation> valid = new ArrayList<>(additions.size());
        for (ServiceAnnotation annotation : additions) {
            if (annotation != null) {
                valid.add(annotation);
            }
        }
        if (valid.isEmpty()) {
            return List.of();
        }
        synchronized (annotationIoLock) {
            PersistedAnnotationsFile payload = new PersistedAnnotationsFile();
            payload.updatedAt = clock.instant().toString();
            lock.writeLock().lock();
            try {
                annotations.addAll(valid);
                sortAnnotationsNewestFirst();
                while (annotations.size() > MAX_ANNOTATIONS) {
                    annotations.remove(annotations.size() - 1);
                }
                payload.annotations.addAll(annotations);
            } finally {
                lock.writeLock().unlock();
            }
            writeJsonAtomically(annotationsFile, payload);
            annotationsDiskWriteCount++;
        }
        return List.copyOf(valid);
    }

    private void sortAnnotationsNewestFirst() {
        annotations.sort(Comparator.comparing(
                (ServiceAnnotation a) -> a.serviceTimeUtc != null ? a.serviceTimeUtc : "",
                Comparator.reverseOrder()
        ));
    }

    public int hotLaneBucketCount() {
        lock.readLock().lock();
        try {
            int total = 0;
            for (TreeMap<Long, LaneHourRollup> map : hotLaneRollups.values()) {
                total += map.size();
            }
            return total;
        } finally {
            lock.readLock().unlock();
        }
    }

    private long hotRingCutoffEpochSec(Instant now) {
        return now.getEpochSecond() - ((long) hotRingDays * 86_400L);
    }

    private void evictExpiredHotRollupsLocked(Instant now) {
        long cutoff = hotRingCutoffEpochSec(now);
        for (TreeMap<Long, LaneHourRollup> series : hotLaneRollups.values()) {
            series.headMap(cutoff, false).clear();
        }
        for (TreeMap<Long, MobileHourRollup> series : hotMobileRollups.values()) {
            series.headMap(cutoff, false).clear();
        }
        hotHostRollups.headMap(cutoff, false).clear();
    }

    static Set<String> monthsCoveringRange(long startEpochSec, long endEpochSec) {
        long s = Math.min(startEpochSec, endEpochSec);
        long e = Math.max(startEpochSec, endEpochSec);
        YearMonth startYm = YearMonth.from(Instant.ofEpochSecond(s).atZone(ZoneOffset.UTC));
        YearMonth endYm = YearMonth.from(Instant.ofEpochSecond(e).atZone(ZoneOffset.UTC));
        Set<String> months = new java.util.LinkedHashSet<>();
        YearMonth cur = startYm;
        int guard = 0;
        while (!cur.isAfter(endYm) && guard++ < 240) {
            months.add(cur.toString());
            cur = cur.plusMonths(1);
        }
        return months;
    }

    long coldLaneDiskReadCount() {
        synchronized (coldCacheLock) {
            return coldLaneDiskReadCount;
        }
    }

    long indicatorsDiskWriteCount() {
        synchronized (indicatorIoLock) {
            return indicatorsDiskWriteCount;
        }
    }

    long annotationsDiskWriteCount() {
        synchronized (annotationIoLock) {
            return annotationsDiskWriteCount;
        }
    }

    private Map<String, List<LaneHourRollup>> readOrCacheColdLaneMonth(String monthKey) {
        if (monthKey == null || !SHARD_KEY_PATTERN.matcher(monthKey).matches()) {
            return Map.of();
        }
        Path shardFile = lanesRollupDir.resolve(monthKey + SHARD_EXT);
        BasicFileAttributes attrs = readRegularFileAttributes(shardFile);
        if (attrs == null) {
            synchronized (coldCacheLock) {
                coldLaneMonthCache.remove(monthKey);
            }
            return Map.of();
        }
        long size = attrs.size();
        long mtime = attrs.lastModifiedTime().toMillis();
        synchronized (coldCacheLock) {
            CachedColdLaneMonth cached = coldLaneMonthCache.get(monthKey);
            if (cached != null && cached.fileSize() == size && cached.lastModifiedMillis() == mtime) {
                return cached.byLaneUid();
            }
        }

        List<LaneHourRollup> rows = readShard(lanesRollupDir, monthKey, LaneHourRollup.class, null);
        Map<String, List<LaneHourRollup>> grouped = new LinkedHashMap<>();
        for (LaneHourRollup r : rows) {
            if (r != null && r.laneUid != null) {
                grouped.computeIfAbsent(r.laneUid, k -> new ArrayList<>()).add(r);
            }
        }
        Map<String, List<LaneHourRollup>> immutable = new LinkedHashMap<>(grouped.size());
        for (Map.Entry<String, List<LaneHourRollup>> e : grouped.entrySet()) {
            immutable.put(e.getKey(), List.copyOf(e.getValue()));
        }
        Map<String, List<LaneHourRollup>> frozen = java.util.Collections.unmodifiableMap(immutable);

        synchronized (coldCacheLock) {
            coldLaneDiskReadCount++;
            coldLaneMonthCache.put(monthKey, new CachedColdLaneMonth(size, mtime, frozen));
        }
        return frozen;
    }

    private List<LaneHourRollup> lookupCachedColdLane(String monthKey, String laneUid) {
        if (monthKey == null || !SHARD_KEY_PATTERN.matcher(monthKey).matches()) {
            return null;
        }
        Path shardFile = lanesRollupDir.resolve(monthKey + SHARD_EXT);
        BasicFileAttributes attrs = readRegularFileAttributes(shardFile);
        if (attrs == null) {
            return List.of();
        }
        long size = attrs.size();
        long mtime = attrs.lastModifiedTime().toMillis();
        synchronized (coldCacheLock) {
            CachedColdLaneMonth cached = coldLaneMonthCache.get(monthKey);
            if (cached != null && cached.fileSize() == size && cached.lastModifiedMillis() == mtime) {
                return cached.byLaneUid().getOrDefault(laneUid, List.of());
            }
        }
        return null;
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

    private <T> List<T> readShard(Path dir, String monthKey, Class<T> clazz) {
        return readShard(dir, monthKey, clazz, null);
    }

    private <T> List<T> readShard(Path dir, String monthKey, Class<T> clazz, String requiredJsonSubstring) {
        if (monthKey == null || !SHARD_KEY_PATTERN.matcher(monthKey).matches()) {
            return List.of();
        }
        Path shardFile = dir.resolve(monthKey + SHARD_EXT);
        if (Files.isSymbolicLink(shardFile) || !Files.isRegularFile(shardFile, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        List<T> items = new ArrayList<>();
        try (var in = new GZIPInputStream(new BufferedInputStream(
                Files.newInputStream(shardFile, LinkOption.NOFOLLOW_LINKS)));
             var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                if (requiredJsonSubstring != null && !line.contains(requiredJsonSubstring)) {
                    continue;
                }
                try {
                    T parsed = GSON.fromJson(line, clazz);
                    if (parsed != null) {
                        hydrateBucketHourUtc(parsed);
                        items.add(parsed);
                    }
                } catch (Exception ignored) {
                    // Skip malformed single line without discarding remaining monthly records.
                }
            }
        } catch (IOException e) {
            logger.warn("Ignoring unreadable subsystem health shard {}: {}", shardFile, e.getMessage());
        }
        return items;
    }

    private static void hydrateBucketHourUtc(Object rec) {
        if (rec instanceof LaneHourRollup lr && isBlank(lr.bucketHourUtc)) {
            lr.bucketHourUtc = SubsystemHealthModels.hourIso(lr.bucketHourEpochSec);
        } else if (rec instanceof MobileHourRollup mr && isBlank(mr.bucketHourUtc)) {
            mr.bucketHourUtc = SubsystemHealthModels.hourIso(mr.bucketHourEpochSec);
        } else if (rec instanceof HostHourRollup hr && isBlank(hr.bucketHourUtc)) {
            hr.bucketHourUtc = SubsystemHealthModels.hourIso(hr.bucketHourEpochSec);
        }
    }

    static String toCompactShardJson(Object rec) {
        if (rec == null) {
            return "null";
        }
        JsonElement tree = GSON.toJsonTree(rec);
        if (!tree.isJsonObject()) {
            return GSON.toJson(rec);
        }
        Class<?> clazz = rec.getClass();
        Set<String> primitiveZeroFields = PRIMITIVE_ZERO_FIELDS.getOrDefault(clazz, Set.of());
        Set<String> floatingFields = FLOATING_FIELDS.getOrDefault(clazz, Set.of());

        JsonObject src = tree.getAsJsonObject();
        JsonObject out = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : src.entrySet()) {
            String key = entry.getKey();
            JsonElement val = entry.getValue();
            if (val == null || val.isJsonNull() || "bucketHourUtc".equals(key)) {
                continue;
            }
            if (val.isJsonPrimitive()) {
                JsonPrimitive prim = val.getAsJsonPrimitive();
                if (prim.isString()) {
                    String s = prim.getAsString();
                    if (s.isEmpty()) {
                        continue;
                    }
                    out.addProperty(key, s);
                } else if (prim.isBoolean()) {
                    boolean b = prim.getAsBoolean();
                    if (!b && primitiveZeroFields.contains(key)) {
                        continue;
                    }
                    out.addProperty(key, b);
                } else if (prim.isNumber()) {
                    if (floatingFields.contains(key)) {
                        double d = prim.getAsDouble();
                        if (!Double.isFinite(d)) {
                            continue;
                        }
                        double rounded = SubsystemHealthModels.round3(d);
                        if (rounded == 0.0) {
                            rounded = 0.0; // avoid -0.0
                            if (primitiveZeroFields.contains(key)) {
                                continue;
                            }
                        }
                        out.addProperty(key, rounded);
                    } else {
                        long l = prim.getAsLong();
                        if (l == 0L && primitiveZeroFields.contains(key)) {
                            continue;
                        }
                        out.addProperty(key, l);
                    }
                } else {
                    out.add(key, val);
                }
            } else if (val.isJsonArray()) {
                JsonArray arr = val.getAsJsonArray();
                if (arr.isEmpty()) {
                    continue;
                }
                if (OMITTABLE_ZERO_INT_ARRAY_FIELDS.contains(key) && isAllZeroNumberArray(arr)) {
                    continue;
                }
                if (floatingFields.contains(key)) {
                    JsonArray roundedArr = new JsonArray(arr.size());
                    for (JsonElement el : arr) {
                        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
                            double d = el.getAsDouble();
                            double r = Double.isFinite(d) ? SubsystemHealthModels.round3(d) : 0.0;
                            roundedArr.add(r == 0.0 ? 0.0 : r);
                        } else {
                            roundedArr.add(el);
                        }
                    }
                    out.add(key, roundedArr);
                } else {
                    out.add(key, arr);
                }
            } else {
                out.add(key, val);
            }
        }
        return GSON.toJson(out);
    }

    private static boolean isAllZeroNumberArray(JsonArray arr) {
        for (JsonElement el : arr) {
            if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
                return false;
            }
            if (el.getAsDouble() != 0.0) {
                return false;
            }
        }
        return true;
    }

    private void writeShardAtomically(Path dir, String monthKey, Collection<?> records) throws IOException {
        if (monthKey == null || !SHARD_KEY_PATTERN.matcher(monthKey).matches()) {
            throw new IllegalArgumentException("Invalid monthly shard key: " + monthKey);
        }
        Files.createDirectories(dir);
        Path target = dir.resolve(monthKey + SHARD_EXT);
        Path temp = dir.resolve(monthKey + SHARD_EXT + ".partial-" + UUID.randomUUID());
        try {
            try (var rawOut = Files.newOutputStream(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                 var gzOut = new GZIPOutputStream(new BufferedOutputStream(rawOut, 32_768));
                 var writer = new BufferedWriter(new OutputStreamWriter(gzOut, StandardCharsets.UTF_8))) {
                setOwnerReadWritePermissions(temp);
                for (Object rec : records) {
                    writer.write(toCompactShardJson(rec));
                    writer.write('\n');
                }
                writer.flush();
                gzOut.finish();
            }
            moveAtomically(temp, target);
            setOwnerReadWritePermissions(target);
            if (lanesRollupDir.equals(dir)) {
                synchronized (coldCacheLock) {
                    coldLaneMonthCache.remove(monthKey);
                }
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
    }

    private static void setOwnerReadWritePermissions(Path path) {
        try {
            Files.setPosixFilePermissions(path, OWNER_RW_PERMISSIONS);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystems (e.g., Windows NTFS) manage ACLs separately.
        }
    }
}
