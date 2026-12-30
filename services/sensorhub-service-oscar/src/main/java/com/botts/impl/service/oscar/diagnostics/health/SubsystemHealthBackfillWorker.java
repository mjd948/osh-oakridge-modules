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

import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillAction;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DisconnectEvent;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.FaultTick;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.TamperEvent;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthStore.PersistedBackfillState;
import com.botts.impl.service.oscar.diagnostics.health.rules.BuiltInRuleHelpers;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.api.module.IModule;
import org.sensorhub.impl.sensor.ffmpeg.FFMPEGSensorBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTransientException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Bounded, resumable, newest-first historical rollup backfill worker for OSCAR v4.1.0
 * Predictive Subsystem Health ("Long-Term Status of Health").
 *
 * <ul>
 *   <li>Runs exclusively on a single dedicated background daemon thread with at most 1 read-only
 *       DuckDB connection configured with {@code SET threads = 1; SET memory_limit = '256MB';
 *       SET preserve_insertion_order = false;}.</li>
 *   <li>Coordinates with {@code DuckDbResourcePolicy} (using the background {@code summary-backfill}
 *       permit class) whenever {@code sensorhub-datastore-postgis} is loaded so 1 interactive
 *       DuckDB slot always remains reserved across 30-minute archive export boundaries.</li>
 *   <li>Processes sealed Parquet archives newest-first by UTC calendar month ({@code YYYY-MM}
 *       descending, capped by {@code backfillMaxMonths}) in bounded batches (&lt;= 64 files/query)
 *       with configurable inter-batch pauses, persisting atomic checkpoints in
 *       {@code backfill-state.v1.json}.</li>
 *   <li>Never opens DuckDB on HTTP request threads, never alters PostgreSQL schemas or indexes,
 *       and never clobbers richer live-accumulated hourly rollups.</li>
 * </ul>
 */
public final class SubsystemHealthBackfillWorker {

    public static final int MAX_FILES_PER_BATCH = 64;
    /** Target compressed Parquet byte budget per DuckDB batch (~16 MiB) so 1Hz days yield frequently to interactive queries. */
    public static final long MAX_BYTES_PER_BATCH = 16L * 1024L * 1024L;
    private static final int MAX_FAULT_TICKS_PER_HOUR = 16;
    private static final int MAX_BUSY_RETRIES_PER_BATCH = 12;
    private static final long TRAILING_EVENT_SEED_DAYS = 14L;
    /** Months strictly older than 90 days skip 7d/24h-only second passes while keeping 100% of Pass-1 multi-year stats. */
    private static final long SHORT_WINDOW_SECOND_PASS_DAYS = 90L;
    private static final DateTimeFormatter DUCKDB_TS_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final Pattern MONTH_KEY_PATTERN = Pattern.compile("^[0-9]{4}-[0-9]{2}$");
    private static final Pattern DATE_IN_PATH_PATTERN = Pattern.compile("date=([0-9]{4}-[0-9]{2}-[0-9]{2})");
    private static final Pattern LANE_SLUG_PATTERN = Pattern.compile("lane[-_:]([a-zA-Z0-9_-]+)", Pattern.CASE_INSENSITIVE);

    /** Local single-permit mutex used only when DuckDbResourcePolicy is not present (e.g. unit tests). */
    private static final ReentrantLock LOCAL_DUCKDB_LOCK = new ReentrantLock(true);

    public enum TargetType {
        LANE_RPM,
        LANE_CAMERA,
        LANE_SYSTEM,
        MOBILE_DEVICE,
        IGNORE
    }

    public record StreamDescriptor(
            long datastreamId,
            String outputName,
            TargetType targetType,
            String targetUid,
            String targetLabel,
            String equipmentFamily,
            String driverModel,
            String operationalView,
            String firmwareVersion
    ) {}

    public record ParquetFileRef(
            Path path,
            String profile,
            LocalDate utcDate,
            Instant windowStart,
            Instant windowEnd
    ) {}

    /**
     * Abstraction over the backing observation archive (production PostgreSQL + Parquet catalog
     * or deterministic temporary Parquet files in unit tests).
     */
    public interface ArchiveSource {
        boolean isAvailable();

        /** Optional TieredArchiveConfig object for coordinating with DuckDbResourcePolicy. */
        default Object tieredArchiveConfig() {
            return null;
        }

        Map<Long, StreamDescriptor> loadStreamDescriptors() throws Exception;

        /** Discovers available UTC calendar months ordered newest-first, capped by {@code maxMonths}. */
        List<String> discoverArchiveMonthsNewestFirst(int maxMonths) throws Exception;

        /** Lists regular, confined Parquet files overlapping the specified UTC month ({@code YYYY-MM}). */
        List<ParquetFileRef> listParquetFilesForMonth(String monthKey) throws Exception;

        /**
         * Optionally scans unarchived hot PostgreSQL {@code obs} rows belonging to {@code monthKey}.
         *
         * @return number of raw hot observation rows scanned
         */
        default long scanHotObservationsForMonth(
                String monthKey,
                Map<Long, StreamDescriptor> streams,
                HotRowSink sink
        ) throws Exception {
            return 0L;
        }
    }

    @FunctionalInterface
    public interface HotRowSink {
        void accept(long datastreamId, Instant phenomenonTime, String resultJson);
    }

    /**
     * Test-friendly {@link ArchiveSource} backed directly by local Parquet files grouped by month.
     */
    public static final class DirectoryParquetArchiveSource implements ArchiveSource {
        private final Map<Long, StreamDescriptor> streams;
        private final Map<String, List<ParquetFileRef>> filesByMonth;

        public DirectoryParquetArchiveSource(
                Map<Long, StreamDescriptor> streams,
                Map<String, List<ParquetFileRef>> filesByMonth
        ) {
            this.streams = streams != null ? new LinkedHashMap<>(streams) : Map.of();
            this.filesByMonth = new LinkedHashMap<>();
            if (filesByMonth != null) {
                for (Map.Entry<String, List<ParquetFileRef>> e : filesByMonth.entrySet()) {
                    if (e.getKey() != null && MONTH_KEY_PATTERN.matcher(e.getKey()).matches() && e.getValue() != null) {
                        this.filesByMonth.put(e.getKey(), new ArrayList<>(e.getValue()));
                    }
                }
            }
        }

        @Override
        public boolean isAvailable() {
            return !filesByMonth.isEmpty();
        }

        @Override
        public Map<Long, StreamDescriptor> loadStreamDescriptors() {
            return Collections.unmodifiableMap(streams);
        }

        @Override
        public List<String> discoverArchiveMonthsNewestFirst(int maxMonths) {
            List<String> months = new ArrayList<>(filesByMonth.keySet());
            months.sort(Comparator.reverseOrder());
            if (months.size() > maxMonths) {
                return new ArrayList<>(months.subList(0, maxMonths));
            }
            return months;
        }

        @Override
        public List<ParquetFileRef> listParquetFilesForMonth(String monthKey) {
            List<ParquetFileRef> refs = filesByMonth.get(monthKey);
            return refs != null ? new ArrayList<>(refs) : List.of();
        }
    }

    private final SubsystemHealthManager manager;
    private final SubsystemHealthStore store;
    private final SubsystemDiagnosticsConfig diagConfig;
    private final ArchiveSource archiveSource;
    private final Clock clock;
    private final Logger logger;

    private final Object controlLock = new Object();
    private final BackfillStatus status = new BackfillStatus();
    private final Set<String> completedMonths = new LinkedHashSet<>();

    private volatile boolean stopRequested = false;
    private volatile boolean pauseRequested = false;
    private volatile boolean rebuildPending = false;
    private volatile boolean runRequested = false;
    private volatile long pendingStartDelayMs = 0L;
    private Thread workerThread;

    // Package-private observability for deterministic tests
    private final List<String> processedMonthOrder = Collections.synchronizedList(new ArrayList<>());
    private final AtomicLong gammaExcursionPassCount = new AtomicLong(0L);
    private final AtomicLong shortWindowSecondPassCount = new AtomicLong(0L);
    private final AtomicLong stagedBatchCount = new AtomicLong(0L);
    private volatile Boolean archiveMountIs9p;
    private volatile boolean forceLocalBatchStagingForTesting = false;

    private static final String LOCAL_STAGE_DIR_NAME = ".backfill-9p-stage";
    private static final int STAGE_READ_BUFFER_BYTES = 16 * 1024;
    private static final int MAX_STAGE_COPY_ATTEMPTS = 3;

    public SubsystemHealthBackfillWorker(
            SubsystemHealthManager manager,
            SubsystemHealthStore store,
            SubsystemDiagnosticsConfig diagConfig,
            ArchiveSource archiveSource,
            Clock clock,
            Logger logger
    ) {
        this.manager = Objects.requireNonNull(manager, "manager");
        this.store = Objects.requireNonNull(store, "store");
        this.diagConfig = diagConfig != null ? diagConfig : new SubsystemDiagnosticsConfig();
        this.archiveSource = Objects.requireNonNull(archiveSource, "archiveSource");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = logger != null ? logger : LoggerFactory.getLogger(SubsystemHealthBackfillWorker.class);
        cleanupStaleStageDirQuietly();
        restoreCheckpointOnInit();
    }

    public static ArchiveSource createDefaultArchiveSource(
            ISensorHub hub,
            OSCARServiceConfig oscarConfig,
            Clock clock,
            Logger logger
    ) {
        return new OscarHubArchiveSource(hub, oscarConfig, clock, logger);
    }

    private void restoreCheckpointOnInit() {
        synchronized (controlLock) {
            status.enabled = diagConfig.backfillEnabled;
            status.newestFirst = true;
            PersistedBackfillState saved = store.loadBackfillState();
            if (saved != null && saved.status != null) {
                copyIntoStatus(saved.status, status);
                status.enabled = diagConfig.backfillEnabled;
                status.newestFirst = true;
                completedMonths.clear();
                if (saved.completedMonths != null) {
                    completedMonths.addAll(saved.completedMonths);
                }
                if (!diagConfig.backfillEnabled) {
                    status.state = BackfillState.DISABLED.name();
                    status.currentMonth = null;
                } else if (BackfillState.PAUSED.name().equals(status.state)) {
                    pauseRequested = true;
                } else if (BackfillState.RUNNING.name().equals(status.state)
                        || BackfillState.FAILED.name().equals(status.state)) {
                    // Interrupted mid-run or transient failure prior to restart; resume from saved completedMonths.
                    status.state = BackfillState.IDLE.name();
                    status.lastError = null;
                }
                status.refreshPercentComplete();
            } else {
                status.state = diagConfig.backfillEnabled
                        ? BackfillState.IDLE.name()
                        : BackfillState.DISABLED.name();
                status.refreshPercentComplete();
            }
        }
    }

    /**
     * Called from {@link SubsystemHealthManager#start()}. Schedules automatic newest-first backfill
     * on a single daemon thread after {@code backfillInitialDelaySeconds} when enabled and not paused.
     */
    public void startAutoIfEnabled() {
        synchronized (controlLock) {
            stopRequested = false;
            status.enabled = diagConfig.backfillEnabled;
            if (!diagConfig.backfillEnabled) {
                status.state = BackfillState.DISABLED.name();
                status.currentMonth = null;
                status.refreshPercentComplete();
                return;
            }
            if (pauseRequested || BackfillState.PAUSED.name().equals(status.state)) {
                return;
            }
            long delayMs = diagConfig.effectiveBackfillInitialDelaySeconds() * 1000L;
            pendingStartDelayMs = delayMs;
            runRequested = true;
            ensureWorkerThreadLocked();
            controlLock.notifyAll();
        }
    }

    public void requestStop() {
        synchronized (controlLock) {
            stopRequested = true;
            runRequested = false;
            controlLock.notifyAll();
            if (workerThread != null) {
                workerThread.interrupt();
            }
        }
    }

    public void awaitStop(long timeout, TimeUnit unit) {
        Thread t;
        synchronized (controlLock) {
            stopRequested = true;
            runRequested = false;
            controlLock.notifyAll();
            t = workerThread;
        }
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(Math.max(50L, unit.toMillis(Math.max(1L, timeout))));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * O(1) non-blocking snapshot of current backfill progress. Never opens DuckDB or hits disk.
     */
    public BackfillStatus getStatusSnapshot() {
        synchronized (controlLock) {
            return status.copy();
        }
    }

    /**
     * Handles operator/admin {@code POST /sensorhub/oscar/diagnostics/backfill} control commands
     * without running any DuckDB work on the HTTP request thread.
     */
    public BackfillStatus control(BackfillAction action) {
        Objects.requireNonNull(action, "action");
        String nowIso = clock.instant().toString();
        BackfillStatus snapshot;
        Set<String> monthsSnapshot;

        synchronized (controlLock) {
            switch (action) {
                case PAUSE -> {
                    pauseRequested = true;
                    runRequested = false;
                    if (BackfillState.RUNNING.name().equals(status.state)
                            || BackfillState.IDLE.name().equals(status.state)) {
                        status.state = BackfillState.PAUSED.name();
                    }
                    status.updatedAt = nowIso;
                    status.refreshPercentComplete();
                    controlLock.notifyAll();
                }
                case START, RESUME -> {
                    if (!diagConfig.backfillEnabled) {
                        status.enabled = false;
                        status.state = BackfillState.DISABLED.name();
                        status.updatedAt = nowIso;
                        status.refreshPercentComplete();
                    } else {
                        stopRequested = false;
                        pauseRequested = false;
                        status.enabled = true;
                        status.lastError = null;
                        status.completedAt = null;
                        if (status.startedAt == null) {
                            status.startedAt = nowIso;
                        }
                        status.state = BackfillState.RUNNING.name();
                        status.updatedAt = nowIso;
                        status.refreshPercentComplete();
                        pendingStartDelayMs = 0L;
                        runRequested = true;
                        ensureWorkerThreadLocked();
                        controlLock.notifyAll();
                    }
                }
                case REBUILD -> {
                    stopRequested = false;
                    pauseRequested = false;
                    completedMonths.clear();
                    processedMonthOrder.clear();
                    gammaExcursionPassCount.set(0L);
                    shortWindowSecondPassCount.set(0L);
                    status.enabled = true;
                    status.newestFirst = true;
                    status.state = BackfillState.RUNNING.name();
                    status.currentMonth = null;
                    status.monthsCompleted = 0;
                    status.observationsScanned = 0L;
                    status.rollupsWritten = 0L;
                    status.startedAt = nowIso;
                    status.updatedAt = nowIso;
                    status.completedAt = null;
                    status.lastError = null;
                    status.refreshPercentComplete();
                    rebuildPending = true;
                    pendingStartDelayMs = 0L;
                    runRequested = true;
                    ensureWorkerThreadLocked();
                    controlLock.notifyAll();
                }
            }
            snapshot = status.copy();
            monthsSnapshot = new LinkedHashSet<>(completedMonths);
        }

        persistCheckpointQuietly(snapshot, monthsSnapshot);
        return snapshot;
    }

    /**
     * Runs a single bounded backfill cycle synchronously on the calling thread (used by unit tests
     * for deterministic verification without thread-scheduling races).
     */
    BackfillStatus runPassSynchronously(boolean isRebuild) {
        synchronized (controlLock) {
            stopRequested = false;
            pauseRequested = false;
            if (isRebuild) {
                completedMonths.clear();
                processedMonthOrder.clear();
                gammaExcursionPassCount.set(0L);
                shortWindowSecondPassCount.set(0L);
                status.monthsCompleted = 0;
                status.observationsScanned = 0L;
                status.rollupsWritten = 0L;
                status.completedAt = null;
                status.lastError = null;
                rebuildPending = true;
            }
        }
        executeBackfillPass();
        return getStatusSnapshot();
    }

    List<String> getProcessedMonthOrderSnapshot() {
        synchronized (processedMonthOrder) {
            return new ArrayList<>(processedMonthOrder);
        }
    }

    long getGammaExcursionPassCount() {
        return gammaExcursionPassCount.get();
    }

    long getShortWindowSecondPassCount() {
        return shortWindowSecondPassCount.get();
    }

    long getStagedBatchCount() {
        return stagedBatchCount.get();
    }

    void setForceLocalBatchStagingForTesting(boolean enabled) {
        this.forceLocalBatchStagingForTesting = enabled;
    }

    Set<String> getCompletedMonthsSnapshot() {
        synchronized (controlLock) {
            return new LinkedHashSet<>(completedMonths);
        }
    }

    boolean awaitNotRunning(long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + Math.max(100L, timeoutMs);
        synchronized (controlLock) {
            while ((runRequested || BackfillState.RUNNING.name().equals(status.state))
                    && System.currentTimeMillis() < deadline) {
                long rem = deadline - System.currentTimeMillis();
                if (rem <= 0L) break;
                controlLock.wait(Math.min(50L, rem));
            }
            return !runRequested && !BackfillState.RUNNING.name().equals(status.state);
        }
    }

    private void ensureWorkerThreadLocked() {
        if (workerThread != null && workerThread.isAlive()) {
            return;
        }
        Thread t = new Thread(this::workerLoop, "OSCAR-subsystem-health-backfill");
        t.setDaemon(true);
        this.workerThread = t;
        t.start();
    }

    private void workerLoop() {
        try {
            while (!stopRequested) {
                long delayMs;
                synchronized (controlLock) {
                    while (!stopRequested && (!runRequested || pauseRequested)) {
                        controlLock.wait(500L);
                    }
                    if (stopRequested) {
                        return;
                    }
                    delayMs = pendingStartDelayMs;
                    pendingStartDelayMs = 0L;
                }

                if (delayMs > 0L) {
                    if (!sleepInterruptibly(delayMs)) {
                        continue;
                    }
                }

                synchronized (controlLock) {
                    if (stopRequested || pauseRequested || !runRequested) {
                        continue;
                    }
                    runRequested = false;
                }

                executeBackfillPass();
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (controlLock) {
                if (workerThread == Thread.currentThread()) {
                    workerThread = null;
                }
                controlLock.notifyAll();
            }
        }
    }

    private boolean sleepInterruptibly(long millis) {
        if (millis <= 0L) {
            return true;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        synchronized (controlLock) {
            while (!stopRequested && !pauseRequested) {
                long remNs = deadline - System.nanoTime();
                if (remNs <= 0L) {
                    return true;
                }
                long remMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remNs));
                try {
                    controlLock.wait(remMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return false;
        }
    }

    private void executeBackfillPass() {
        boolean isRebuild;
        synchronized (controlLock) {
            isRebuild = rebuildPending;
            rebuildPending = false;
        }

        if (!archiveSource.isAvailable()) {
            markCompletedEmpty();
            return;
        }

        try {
            Map<Long, StreamDescriptor> streams = archiveSource.loadStreamDescriptors();
            int maxMonths = diagConfig.effectiveBackfillMaxMonths();
            List<String> discoveredMonths = archiveSource.discoverArchiveMonthsNewestFirst(maxMonths);
            if (discoveredMonths == null) {
                discoveredMonths = List.of();
            }

            // Ensure newest-first canonical ordering and deduplication
            List<String> orderedMonths = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (String m : discoveredMonths) {
                if (m != null && MONTH_KEY_PATTERN.matcher(m).matches() && seen.add(m)) {
                    orderedMonths.add(m);
                }
            }
            orderedMonths.sort(Comparator.reverseOrder());
            if (orderedMonths.size() > maxMonths) {
                orderedMonths = new ArrayList<>(orderedMonths.subList(0, maxMonths));
            }

            if (orderedMonths.isEmpty()) {
                markCompletedEmpty();
                return;
            }

            String newestMonth = orderedMonths.get(0);
            String oldestMonth = orderedMonths.get(orderedMonths.size() - 1);
            Set<String> discoveredSet = new HashSet<>(orderedMonths);

            List<String> pendingMonths = new ArrayList<>();
            synchronized (controlLock) {
                completedMonths.retainAll(discoveredSet);
                for (String m : orderedMonths) {
                    if (!completedMonths.contains(m)) {
                        pendingMonths.add(m);
                    }
                }
                status.enabled = diagConfig.backfillEnabled || isRebuild;
                status.newestFirst = true;
                status.newestArchiveMonth = newestMonth;
                status.oldestArchiveMonth = oldestMonth;
                status.monthsTotal = orderedMonths.size();
                status.monthsCompleted = completedMonths.size();
                status.lastError = null;
                String nowIso = clock.instant().toString();
                if (status.startedAt == null) {
                    status.startedAt = nowIso;
                }
                status.updatedAt = nowIso;

                if (pendingMonths.isEmpty()) {
                    status.state = BackfillState.COMPLETED.name();
                    status.currentMonth = null;
                    if (status.completedAt == null) {
                        status.completedAt = nowIso;
                    }
                    status.refreshPercentComplete();
                    persistCheckpointQuietly(status.copy(), new LinkedHashSet<>(completedMonths));
                    controlLock.notifyAll();
                    return;
                }
                status.state = BackfillState.RUNNING.name();
                status.completedAt = null;
                status.refreshPercentComplete();
                persistCheckpointQuietly(status.copy(), new LinkedHashSet<>(completedMonths));
            }

            int monthsCompletedThisPass = 0;
            boolean evaluatedOnLastMonth = false;
            long eventSeedCutoffMs = clock.instant().minus(Duration.ofDays(TRAILING_EVENT_SEED_DAYS)).toEpochMilli();

            for (String monthKey : pendingMonths) {
                if (shouldPauseOrStop()) {
                    handlePausedExit();
                    return;
                }

                synchronized (controlLock) {
                    status.currentMonth = monthKey;
                    status.updatedAt = clock.instant().toString();
                    status.refreshPercentComplete();
                }

                long monthStartNs = System.nanoTime();
                MonthResult monthResult = processSingleMonth(monthKey, streams, eventSeedCutoffMs);
                if (monthResult == null) {
                    // Interrupted by pause or stop mid-month; do NOT mark month complete so next resume replays it.
                    handlePausedExit();
                    return;
                }

                // Merge into monthly shards & hot ring without clobbering richer live hours
                Set<String> activeLiveLaneHours = manager.snapshotActiveLiveLaneHourKeys();
                Set<String> activeLiveMobileHours = manager.snapshotActiveLiveMobileHourKeys();
                int written = store.mergeBackfilledMonthRollups(
                        monthKey,
                        monthResult.laneRollups,
                        monthResult.mobileRollups,
                        isRebuild,
                        activeLiveLaneHours,
                        activeLiveMobileHours
                );

                // Seed trailing 14-day disconnect & tamper events for correlated network/power-loss detection
                if (!monthResult.recentDisconnects.isEmpty() || !monthResult.recentTampers.isEmpty()) {
                    manager.seedBackfilledEvents(monthResult.recentDisconnects, monthResult.recentTampers);
                }

                // Pre-warm and persist closed-month operational analytics summary for this newly backfilled month
                if (written > 0 && !monthResult.laneRollups.isEmpty() && !shouldPauseOrStop()) {
                    manager.warmOperationalAnalyticsMonthQuietly(monthKey);
                }

                processedMonthOrder.add(monthKey);
                monthsCompletedThisPass++;
                evaluatedOnLastMonth = false;

                BackfillStatus snap;
                Set<String> monthsSnap;
                synchronized (controlLock) {
                    completedMonths.add(monthKey);
                    status.monthsCompleted = completedMonths.size();
                    status.observationsScanned += monthResult.observationsScanned;
                    status.rollupsWritten += written;
                    status.updatedAt = clock.instant().toString();
                    status.refreshPercentComplete();
                    snap = status.copy();
                    monthsSnap = new LinkedHashSet<>(completedMonths);
                }
                persistCheckpointQuietly(snap, monthsSnap);
                long monthMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - monthStartNs);
                logger.info("Subsystem health backfill completed month {} in {} ms ({}/{} months, {} obs scanned, {} rollups merged)",
                        monthKey, monthMs, snap.monthsCompleted, snap.monthsTotal, monthResult.observationsScanned, written);

                // Evaluate after each of the first 3 completed newest months, then every 6 months
                if (monthsCompletedThisPass <= 3 || (monthsCompletedThisPass % 6 == 0)) {
                    triggerEvaluationQuietly();
                    evaluatedOnLastMonth = true;
                }
            }

            if (shouldPauseOrStop()) {
                handlePausedExit();
                return;
            }

            // Always evaluate immediately upon completion when new rollups were produced
            if (monthsCompletedThisPass > 0) {
                if (!evaluatedOnLastMonth) {
                    triggerEvaluationQuietly();
                }
                if (!shouldPauseOrStop()) {
                    manager.warmOperationalAnalyticsCacheQuietly();
                }
            }

            BackfillStatus doneSnap;
            Set<String> doneMonths;
            synchronized (controlLock) {
                String nowIso = clock.instant().toString();
                status.state = BackfillState.COMPLETED.name();
                status.currentMonth = null;
                status.monthsCompleted = completedMonths.size();
                status.updatedAt = nowIso;
                status.completedAt = nowIso;
                status.lastError = null;
                status.refreshPercentComplete();
                doneSnap = status.copy();
                doneMonths = new LinkedHashSet<>(completedMonths);
                controlLock.notifyAll();
            }
            persistCheckpointQuietly(doneSnap, doneMonths);
            logger.info("Completed newest-first subsystem health historical backfill: {}/{} months, {} observations scanned, {} hourly rollups merged",
                    doneSnap.monthsCompleted, doneSnap.monthsTotal, doneSnap.observationsScanned, doneSnap.rollupsWritten);
        } catch (Throwable err) {
            if (stopRequested) {
                return;
            }
            if (pauseRequested) {
                handlePausedExit();
                return;
            }
            String errMsg = err.getMessage() != null && !err.getMessage().isBlank()
                    ? err.getMessage()
                    : err.getClass().getSimpleName();
            logger.warn("Historical subsystem health backfill failed: {}", errMsg);
            BackfillStatus failSnap;
            Set<String> failMonths;
            synchronized (controlLock) {
                status.state = BackfillState.FAILED.name();
                status.lastError = errMsg.length() > 300 ? errMsg.substring(0, 300) : errMsg;
                status.updatedAt = clock.instant().toString();
                status.refreshPercentComplete();
                failSnap = status.copy();
                failMonths = new LinkedHashSet<>(completedMonths);
                controlLock.notifyAll();
            }
            persistCheckpointQuietly(failSnap, failMonths);
        }
    }

    private void markCompletedEmpty() {
        BackfillStatus snap;
        Set<String> monthsSnap;
        synchronized (controlLock) {
            String nowIso = clock.instant().toString();
            status.enabled = diagConfig.backfillEnabled;
            status.newestFirst = true;
            status.state = BackfillState.COMPLETED.name();
            status.currentMonth = null;
            status.monthsTotal = 0;
            status.monthsCompleted = 0;
            status.percentComplete = 100.0;
            if (status.startedAt == null) {
                status.startedAt = nowIso;
            }
            status.updatedAt = nowIso;
            status.completedAt = nowIso;
            status.lastError = null;
            snap = status.copy();
            monthsSnap = new LinkedHashSet<>(completedMonths);
            controlLock.notifyAll();
        }
        persistCheckpointQuietly(snap, monthsSnap);
    }

    private void handlePausedExit() {
        BackfillStatus snap = null;
        Set<String> monthsSnap = null;
        synchronized (controlLock) {
            if (!stopRequested && pauseRequested) {
                status.state = BackfillState.PAUSED.name();
                status.updatedAt = clock.instant().toString();
                status.refreshPercentComplete();
                snap = status.copy();
                monthsSnap = new LinkedHashSet<>(completedMonths);
            }
            controlLock.notifyAll();
        }
        if (snap != null) {
            persistCheckpointQuietly(snap, monthsSnap);
        }
    }

    private boolean shouldPauseOrStop() {
        return stopRequested || pauseRequested || Thread.currentThread().isInterrupted();
    }

    private void triggerEvaluationQuietly() {
        try {
            manager.evaluateNow();
        } catch (Throwable t) {
            logger.warn("Post-backfill subsystem health evaluation failed: {}", t.getMessage());
        }
    }

    private void persistCheckpointQuietly(BackfillStatus snap, Set<String> months) {
        try {
            store.saveBackfillState(snap, months);
        } catch (IOException e) {
            logger.warn("Unable to persist backfill checkpoint {}: {}", store.backfillStateFile(), e.getMessage());
        }
    }

    // =========================================================================
    // Single-Month Bounded Batch Processing
    // =========================================================================
    private record MonthResult(
            List<LaneHourRollup> laneRollups,
            List<MobileHourRollup> mobileRollups,
            List<DisconnectEvent> recentDisconnects,
            List<TamperEvent> recentTampers,
            long observationsScanned
    ) {}

    private MonthResult processSingleMonth(
            String monthKey,
            Map<Long, StreamDescriptor> streams,
            long eventSeedCutoffMs
    ) throws Exception {
        YearMonth ym = YearMonth.parse(monthKey);
        Instant monthStart = ym.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant monthEnd = ym.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        boolean runShortWindowSecondPasses = !monthEnd.isBefore(
                clock.instant().minus(Duration.ofDays(SHORT_WINDOW_SECOND_PASS_DAYS)));

        List<ParquetFileRef> files = archiveSource.listParquetFilesForMonth(monthKey);
        List<List<Path>> batches = buildBoundedBatches(files);

        MonthAccumulator acc = new MonthAccumulator(monthStart, monthEnd, streams, eventSeedCutoffMs);
        StreamIdBuckets idBuckets = classifyStreamIds(streams);

        long pauseMs = diagConfig.effectiveBackfillInterBatchPauseMs();

        for (int bIdx = 0; bIdx < batches.size(); bIdx++) {
            if (shouldPauseOrStop()) {
                return null;
            }
            List<Path> batchFiles = batches.get(bIdx);
            if (batchFiles.isEmpty()) {
                continue;
            }

            // Yield gently when interactive DuckDB queries are waiting
            while (DuckDbSessionCoordinator.hasInteractiveWaiters(archiveSource.tieredArchiveConfig())) {
                if (shouldPauseOrStop()) {
                    return null;
                }
                if (!sleepInterruptibly(Math.max(500L, pauseMs))) {
                    return null;
                }
            }

            boolean batchDone = false;
            int busyAttempts = 0;
            boolean useLocalStaging = shouldStageBatchLocally(batchFiles);
            while (!batchDone) {
                if (shouldPauseOrStop()) {
                    return null;
                }
                Path batchStageDir = null;
                List<Path> effectiveBatchFiles = batchFiles;
                try {
                    if (useLocalStaging) {
                        batchStageDir = createBatchStageDir();
                        effectiveBatchFiles = stageBatchFilesLocally(batchFiles, batchStageDir);
                        stagedBatchCount.incrementAndGet();
                    }
                    try (DuckDbSessionHandle session = DuckDbSessionCoordinator.openReadOnly(archiveSource.tieredArchiveConfig())) {
                        processParquetBatch(session, effectiveBatchFiles, monthStart, monthEnd,
                                runShortWindowSecondPasses, idBuckets, streams, acc);
                        batchDone = true;
                    } catch (SQLTransientException busy) {
                        busyAttempts++;
                        if (busyAttempts >= MAX_BUSY_RETRIES_PER_BATCH) {
                            throw busy;
                        }
                        long backoffMs = Math.min(5_000L, Math.max(500L, pauseMs * 2L) * busyAttempts);
                        if (!sleepInterruptibly(backoffMs)) {
                            return null;
                        }
                    } catch (SQLException err) {
                        if (!useLocalStaging && isTransientReadMemoryError(err) && canStageToLocalDisk()) {
                            logger.info("Subsystem health backfill detected WSL2/9p read memory error; switching to 16 KiB local batch staging");
                            archiveMountIs9p = Boolean.TRUE;
                            useLocalStaging = true;
                            continue;
                        }
                        throw err;
                    }
                } finally {
                    deleteDirectoryQuietly(batchStageDir);
                }
            }

            // Refresh live liveness timestamp after every bounded batch (visible to GET /subsystems)
            synchronized (controlLock) {
                status.updatedAt = clock.instant().toString();
            }

            if (bIdx + 1 < batches.size() && pauseMs > 0L) {
                if (!sleepInterruptibly(pauseMs)) {
                    return null;
                }
            }
        }

        if (shouldPauseOrStop()) {
            return null;
        }

        // Also scan any unarchived hot PostgreSQL obs rows belonging to this month (e.g. current partial hour)
        long hotRows = archiveSource.scanHotObservationsForMonth(monthKey, streams, acc::ingestHotRow);
        acc.observationsScanned += hotRows;

        return acc.finish();
    }

    static List<List<Path>> buildBoundedBatches(List<ParquetFileRef> files) {
        return buildBoundedBatches(files, MAX_BYTES_PER_BATCH);
    }

    static List<List<Path>> buildBoundedBatches(List<ParquetFileRef> files, long maxBytesPerBatch) {
        if (files == null || files.isEmpty()) {
            return List.of();
        }
        long byteCap = Math.max(1L, maxBytesPerBatch);

        // Sort chronologically ascending across the month so intra-month stateful signals
        // (EMA, tamper->offline survival, setup diffs, GX counter resets) run in order.
        List<ParquetFileRef> ordered = new ArrayList<>(files.size());
        for (ParquetFileRef ref : files) {
            if (ref == null || ref.path() == null) {
                continue;
            }
            if (Files.isSymbolicLink(ref.path()) || !Files.isRegularFile(ref.path(), LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            ordered.add(ref);
        }
        if (ordered.isEmpty()) {
            return List.of();
        }
        ordered.sort(Comparator.comparing((ParquetFileRef r) -> effectiveRefDate(r))
                .thenComparing(r -> r.windowStart() != null ? r.windowStart() : Instant.EPOCH)
                .thenComparing(r -> r.path().toString()));

        // Pack chronologically while enforcing BOTH <= MAX_FILES_PER_BATCH (64) AND <= maxBytesPerBatch (~32 MiB):
        // heavy 1Hz days split into memory-safe halves while tiny historical days coalesce without 30x session churn.
        List<List<Path>> batches = new ArrayList<>();
        Set<Path> seen = new HashSet<>(ordered.size());
        List<Path> curBatch = new ArrayList<>(Math.min(MAX_FILES_PER_BATCH, ordered.size()));
        long curBytes = 0L;
        for (ParquetFileRef ref : ordered) {
            Path path = ref.path();
            if (!seen.add(path)) {
                continue;
            }
            long fileSize = safeRegularFileSize(path);
            if (!curBatch.isEmpty()
                    && (curBatch.size() >= MAX_FILES_PER_BATCH || curBytes + fileSize > byteCap)) {
                batches.add(curBatch);
                curBatch = new ArrayList<>(Math.min(MAX_FILES_PER_BATCH, ordered.size()));
                curBytes = 0L;
            }
            curBatch.add(path);
            curBytes += fileSize;
        }
        if (!curBatch.isEmpty()) {
            batches.add(curBatch);
        }
        return batches;
    }

    private static LocalDate effectiveRefDate(ParquetFileRef ref) {
        if (ref.utcDate() != null) {
            return ref.utcDate();
        }
        if (ref.windowStart() != null) {
            return ref.windowStart().atZone(ZoneOffset.UTC).toLocalDate();
        }
        return LocalDate.EPOCH;
    }

    private static long safeRegularFileSize(Path path) {
        try {
            return Math.max(0L, Files.size(path));
        } catch (IOException ignored) {
            return 0L;
        }
    }

    // =========================================================================
    // WSL 2 / 9p ENOMEM-Safe Bounded Local Batch Staging (<= 16 MiB transient)
    // =========================================================================
    static boolean is9pFileSystemType(String fsType) {
        if (fsType == null) {
            return false;
        }
        String normalized = fsType.trim().toLowerCase(Locale.ROOT);
        return "9p".equals(normalized) || "v9fs".equals(normalized) || "drvfs".equals(normalized);
    }

    static boolean isVolatileMemoryFileSystemType(String fsType) {
        if (fsType == null) {
            return false;
        }
        String normalized = fsType.trim().toLowerCase(Locale.ROOT);
        return "tmpfs".equals(normalized) || "ramfs".equals(normalized);
    }

    static boolean isPathOn9pMount(Path path) {
        if (path == null) {
            return false;
        }
        try {
            return is9pFileSystemType(Files.getFileStore(path).type());
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean isTransientReadMemoryError(Throwable error) {
        int depth = 0;
        for (Throwable cur = error; cur != null && depth < 16; cur = cur.getCause(), depth++) {
            String msg = cur.getMessage();
            if (msg == null) {
                continue;
            }
            String lower = msg.toLowerCase(Locale.ROOT);
            if (lower.contains("cannot allocate memory")) {
                return true;
            }
        }
        return false;
    }

    private Path localStageRoot() {
        return store.rootDir().resolve(LOCAL_STAGE_DIR_NAME);
    }

    private boolean canStageToLocalDisk() {
        Path root = store.rootDir();
        if (root == null) {
            return false;
        }
        if (forceLocalBatchStagingForTesting) {
            return true;
        }
        try {
            String fsType = Files.getFileStore(root).type();
            return !is9pFileSystemType(fsType) && !isVolatileMemoryFileSystemType(fsType);
        } catch (Exception ignored) {
            return true;
        }
    }

    private boolean shouldStageBatchLocally(List<Path> batchFiles) {
        if (batchFiles == null || batchFiles.isEmpty()) {
            return false;
        }
        if (forceLocalBatchStagingForTesting) {
            return true;
        }
        Boolean cached = archiveMountIs9p;
        if (cached == null) {
            boolean detected = false;
            for (Path p : batchFiles) {
                if (p != null && Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
                    detected = isPathOn9pMount(p);
                    break;
                }
            }
            archiveMountIs9p = detected;
            cached = detected;
        }
        return Boolean.TRUE.equals(cached) && canStageToLocalDisk();
    }

    private Path createBatchStageDir() throws IOException {
        Path root = localStageRoot();
        Files.createDirectories(root);
        Path dir = root.resolve("batch-" + UUID.randomUUID());
        Files.createDirectories(dir);
        return dir;
    }

    private List<Path> stageBatchFilesLocally(List<Path> sourceFiles, Path stageDir) throws IOException {
        List<Path> staged = new ArrayList<>(sourceFiles.size());
        byte[] buffer = new byte[STAGE_READ_BUFFER_BYTES];
        for (int i = 0; i < sourceFiles.size(); i++) {
            if (shouldPauseOrStop()) {
                throw new IOException("Backfill staging interrupted by pause/stop");
            }
            Path src = sourceFiles.get(i);
            Path dst = stageDir.resolve(String.format(Locale.ROOT, "f%04d.parquet", i));
            copyWithSmallBufferRetry(src, dst, buffer);
            staged.add(dst);
        }
        return staged;
    }

    private void copyWithSmallBufferRetry(Path src, Path dst, byte[] buffer) throws IOException {
        IOException lastError = null;
        for (int attempt = 1; attempt <= MAX_STAGE_COPY_ATTEMPTS; attempt++) {
            try (InputStream in = Files.newInputStream(src, LinkOption.NOFOLLOW_LINKS);
                 OutputStream out = Files.newOutputStream(
                         dst,
                         StandardOpenOption.CREATE,
                         StandardOpenOption.TRUNCATE_EXISTING,
                         StandardOpenOption.WRITE,
                         LinkOption.NOFOLLOW_LINKS)) {
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    if (read > 0) {
                        out.write(buffer, 0, read);
                    }
                }
                return;
            } catch (IOException err) {
                lastError = err;
                try {
                    Files.deleteIfExists(dst);
                } catch (IOException ignored) {
                }
                if (attempt >= MAX_STAGE_COPY_ATTEMPTS || !isTransientReadMemoryError(err)) {
                    throw err;
                }
                if (!sleepInterruptibly(250L * attempt)) {
                    throw err;
                }
            }
        }
        if (lastError != null) {
            throw lastError;
        }
    }

    private void cleanupStaleStageDirQuietly() {
        deleteDirectoryQuietly(localStageRoot());
    }

    private static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    // =========================================================================
    // Vectorized + Sparse DuckDB Batch Queries
    // =========================================================================
    private static final class StreamIdBuckets {
        final List<Long> gammaCounts = new ArrayList<>();
        final List<Long> gammaThreshold = new ArrayList<>();
        final List<Long> neutronCounts = new ArrayList<>();
        final List<Long> occupancy = new ArrayList<>();
        final List<Long> speed = new ArrayList<>();
        final List<Long> tamper = new ArrayList<>();
        final List<Long> connectionStatus = new ArrayList<>();
        final List<Long> setupGamma = new ArrayList<>();
        final List<Long> setupNeutron = new ArrayList<>();
        final List<Long> dailyFile = new ArrayList<>();
        final List<Long> vehicleOcr = new ArrayList<>();
        final List<Long> mobileTelemetry = new ArrayList<>();
        final Set<String> lanesWithSpeedStream = new HashSet<>();

        StreamIdBuckets intersect(Set<Long> presentIds) {
            StreamIdBuckets out = new StreamIdBuckets();
            filterInto(gammaCounts, presentIds, out.gammaCounts);
            filterInto(gammaThreshold, presentIds, out.gammaThreshold);
            filterInto(neutronCounts, presentIds, out.neutronCounts);
            filterInto(occupancy, presentIds, out.occupancy);
            filterInto(speed, presentIds, out.speed);
            filterInto(tamper, presentIds, out.tamper);
            filterInto(connectionStatus, presentIds, out.connectionStatus);
            filterInto(setupGamma, presentIds, out.setupGamma);
            filterInto(setupNeutron, presentIds, out.setupNeutron);
            filterInto(dailyFile, presentIds, out.dailyFile);
            filterInto(vehicleOcr, presentIds, out.vehicleOcr);
            filterInto(mobileTelemetry, presentIds, out.mobileTelemetry);
            out.lanesWithSpeedStream.addAll(lanesWithSpeedStream);
            return out;
        }

        private static void filterInto(List<Long> src, Set<Long> presentIds, List<Long> dst) {
            for (Long id : src) {
                if (presentIds.contains(id)) {
                    dst.add(id);
                }
            }
        }
    }

    private static StreamIdBuckets classifyStreamIds(Map<Long, StreamDescriptor> streams) {
        StreamIdBuckets b = new StreamIdBuckets();
        for (StreamDescriptor d : streams.values()) {
            if (d == null || d.targetType() == TargetType.IGNORE || d.outputName() == null) {
                continue;
            }
            String out = d.outputName().trim();
            if (d.targetType() == TargetType.MOBILE_DEVICE) {
                if ("connectionStatus".equalsIgnoreCase(out)) {
                    b.connectionStatus.add(d.datastreamId());
                } else if ("status".equalsIgnoreCase(out)
                        || "location".equalsIgnoreCase(out)
                        || "foregroundReport".equalsIgnoreCase(out)
                        || "backgroundReport".equalsIgnoreCase(out)
                        || out.toLowerCase(Locale.ROOT).contains("kromek")
                        || out.toLowerCase(Locale.ROOT).contains("mobile")) {
                    b.mobileTelemetry.add(d.datastreamId());
                }
                continue;
            }
            if (d.targetType() == TargetType.LANE_CAMERA) {
                if ("connectionStatus".equalsIgnoreCase(out)) {
                    b.connectionStatus.add(d.datastreamId());
                }
                continue;
            }
            switch (out) {
                case "gammaCounts" -> b.gammaCounts.add(d.datastreamId());
                case "gammaThreshold" -> b.gammaThreshold.add(d.datastreamId());
                case "neutronCounts" -> b.neutronCounts.add(d.datastreamId());
                case "occupancy" -> b.occupancy.add(d.datastreamId());
                case "speed" -> {
                    b.speed.add(d.datastreamId());
                    b.lanesWithSpeedStream.add(d.targetUid());
                }
                case "tamper" -> b.tamper.add(d.datastreamId());
                case "connectionStatus" -> b.connectionStatus.add(d.datastreamId());
                case "setupGamma" -> b.setupGamma.add(d.datastreamId());
                case "setupNeutron" -> b.setupNeutron.add(d.datastreamId());
                case "dailyFile" -> b.dailyFile.add(d.datastreamId());
                case "vehicleOcr" -> b.vehicleOcr.add(d.datastreamId());
                default -> {
                    // Other streams (emlContextual, occupancyStatus, siteStatistics, etc.) not needed for health rollups.
                }
            }
        }
        return b;
    }

    private static Set<Long> queryPresentDatastreamIds(
            Connection conn, String parquetExpr, String timeFilter
    ) throws SQLException {
        // Parquet column pruning reads ONLY datastream_id + phenomenon_time (never touches result_json).
        String sql = "SELECT DISTINCT datastream_id FROM " + parquetExpr + " WHERE " + timeFilter;
        Set<Long> present = new HashSet<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                long id = rs.getLong(1);
                if (!rs.wasNull()) {
                    present.add(id);
                }
            }
        }
        return present;
    }

    private void processParquetBatch(
            DuckDbSessionHandle session,
            List<Path> batchFiles,
            Instant monthStart,
            Instant monthEnd,
            boolean runShortWindowSecondPasses,
            StreamIdBuckets allIds,
            Map<Long, StreamDescriptor> streams,
            MonthAccumulator acc
    ) throws SQLException {
        Connection conn = session.connection();
        String parquetExpr = buildParquetReadExpr(batchFiles);
        String startTs = DUCKDB_TS_FMT.format(monthStart);
        String endTs = DUCKDB_TS_FMT.format(monthEnd);
        String timeFilter = "phenomenon_time >= TIMESTAMP '" + startTs + "' AND phenomenon_time < TIMESTAMP '" + endTs + "'";

        acc.markLanesWithSpeedStream(allIds.lanesWithSpeedStream);

        // Column-pruned batch stream discovery (< 10ms) skips every absent stream query completely.
        Set<Long> presentDsIds = queryPresentDatastreamIds(conn, parquetExpr, timeFilter);
        if (presentDsIds.isEmpty()) {
            return;
        }
        StreamIdBuckets ids = allIds.intersect(presentDsIds);

        // 1. Vectorized gammaThreshold (load first so gamma alarms can check nominal threshold)
        if (!ids.gammaThreshold.isEmpty()) {
            queryGammaThreshold(conn, parquetExpr, timeFilter, ids.gammaThreshold, streams, acc);
        }

        // 2. Single-pass vectorized gammaCounts + rare targeted excursion & Gamma High quick-recovery queries
        //    Historical months strictly older than 90d skip 7d/24h-only second passes while keeping 100% of Pass-1 stats.
        GammaCountsScanResult gammaScan = GammaCountsScanResult.EMPTY;
        if (!ids.gammaCounts.isEmpty()) {
            gammaScan = queryGammaCounts(conn, parquetExpr, timeFilter, ids.gammaCounts, streams, acc);
        }
        if (runShortWindowSecondPasses && !gammaScan.excursionCandidates.isEmpty()) {
            gammaExcursionPassCount.incrementAndGet();
            shortWindowSecondPassCount.incrementAndGet();
            queryGammaExcursions(conn, parquetExpr, timeFilter, gammaScan.excursionCandidates, streams, acc);
        }
        if (runShortWindowSecondPasses && !gammaScan.gammaHighDsIds.isEmpty()) {
            shortWindowSecondPassCount.incrementAndGet();
            queryGammaHighQuickRecovery(conn, parquetExpr, timeFilter, gammaScan.gammaHighDsIds,
                    gammaScan.gammaHighHours, streams, acc);
        }

        // 3. Single-pass vectorized neutronCounts + sparse RF gamma->neutron crosstalk when present
        Set<Long> rfCandidateNeutronDsIds = Set.of();
        if (!ids.neutronCounts.isEmpty()) {
            rfCandidateNeutronDsIds = queryNeutronCounts(conn, parquetExpr, timeFilter, ids.neutronCounts, streams, acc);
        }

        // 4. Vectorized occupancy + sparse gammaAlarm (for sub-threshold & RF crosstalk) + GX daily counter resets
        Map<String, List<Long>> gammaAlarmTimestampsByLane = new HashMap<>();
        if (!ids.occupancy.isEmpty()) {
            queryOccupancy(conn, parquetExpr, timeFilter, ids.occupancy, streams, acc, gammaAlarmTimestampsByLane);
        }

        // Cross-correlate master-only neutron alarms with gamma alarms within <=5s (RF crosstalk; 7d-only DTC)
        if (runShortWindowSecondPasses && !rfCandidateNeutronDsIds.isEmpty()) {
            Set<String> rfLaneUids = new HashSet<>();
            for (Long nDsId : rfCandidateNeutronDsIds) {
                StreamDescriptor sd = streams.get(nDsId);
                if (sd != null && sd.targetUid() != null) {
                    rfLaneUids.add(sd.targetUid());
                }
            }
            List<Long> rfGammaDsIds = new ArrayList<>();
            for (Long gDsId : ids.gammaCounts) {
                StreamDescriptor sd = streams.get(gDsId);
                if (sd != null && rfLaneUids.contains(sd.targetUid())) {
                    rfGammaDsIds.add(gDsId);
                }
            }
            if (!rfGammaDsIds.isEmpty()) {
                shortWindowSecondPassCount.incrementAndGet();
                queryGammaAlarmTimestamps(conn, parquetExpr, timeFilter, rfGammaDsIds, streams, gammaAlarmTimestampsByLane);
            }
            shortWindowSecondPassCount.incrementAndGet();
            queryMasterOnlyNeutronAlarms(conn, parquetExpr, timeFilter,
                    new ArrayList<>(rfCandidateNeutronDsIds), streams, acc, gammaAlarmTimestampsByLane);
        }

        // 5. Vectorized speed histogram (1..100 kph, excluding >100 kph artifacts)
        if (!ids.speed.isEmpty()) {
            querySpeedHistogram(conn, parquetExpr, timeFilter, ids.speed, streams, acc);
        }

        // 6 & 7. Sparse tamper & connectionStatus transitions (chronologically interleaved for tamper->offline survival)
        List<TimelineTransition> transitions = new ArrayList<>();
        if (!ids.tamper.isEmpty()) {
            queryTamperTransitions(conn, parquetExpr, timeFilter, ids.tamper, streams, acc, transitions);
        }
        if (!ids.connectionStatus.isEmpty()) {
            queryConnectionTransitions(conn, parquetExpr, timeFilter, ids.connectionStatus, streams, acc, transitions);
        }
        if (!transitions.isEmpty()) {
            transitions.sort(Comparator.comparingLong(TimelineTransition::epochMs)
                    .thenComparingInt(TimelineTransition::sortOrder));
            for (TimelineTransition tr : transitions) {
                if (tr.isTamper()) {
                    acc.applyTamperTransition(tr.stream(), tr.epochMs(), tr.flag());
                } else {
                    acc.applyConnectionTransition(tr.stream(), tr.epochMs(), tr.flag());
                }
            }
        }

        // 8. Sparse setupGamma, setupNeutron, and legacy dailyFile SG/SN/GX lines
        if (!ids.setupGamma.isEmpty()) {
            querySetupGamma(conn, parquetExpr, timeFilter, ids.setupGamma, streams, acc);
        }
        if (!ids.setupNeutron.isEmpty()) {
            querySetupNeutron(conn, parquetExpr, timeFilter, ids.setupNeutron, streams, acc);
        }
        if (!ids.dailyFile.isEmpty()) {
            queryLegacyDailyFile(conn, parquetExpr, timeFilter, ids.dailyFile, streams, acc);
        }

        // 9. Vectorized vehicleOcr confidence & success rate
        if (!ids.vehicleOcr.isEmpty()) {
            queryVehicleOcr(conn, parquetExpr, timeFilter, ids.vehicleOcr, streams, acc);
        }

        // 10. Vectorized mobile spectroscopic telemetry (battery, runtime, stab, K-40, FWHM, RTC, GPS)
        if (!ids.mobileTelemetry.isEmpty()) {
            queryMobileTelemetry(conn, parquetExpr, timeFilter, ids.mobileTelemetry, streams, acc);
        }
    }

    private record GammaExcursionCandidate(
            long dsId,
            long hrSec,
            double bgP50,
            long[] chCnt,
            double[] chMean
    ) {}

    private record GammaCountsScanResult(
            Set<Long> gammaHighDsIds,
            Set<Long> gammaHighHours,
            List<GammaExcursionCandidate> excursionCandidates
    ) {
        static final GammaCountsScanResult EMPTY = new GammaCountsScanResult(Set.of(), Set.of(), List.of());
    }

    private static final String GAMMA_JSON_SCHEMA =
            "{\"alarmState\":\"VARCHAR\",\"gammaGrossCount\":\"DOUBLE\","
                    + "\"gammaCount1\":\"DOUBLE\",\"gammaCount2\":\"DOUBLE\",\"gammaCount3\":\"DOUBLE\",\"gammaCount4\":\"DOUBLE\","
                    + "\"gammaCountPerInterval1\":\"DOUBLE\",\"gammaCountPerInterval2\":\"DOUBLE\","
                    + "\"gammaCountPerInterval3\":\"DOUBLE\",\"gammaCountPerInterval4\":\"DOUBLE\"}";

    private static final String NEUTRON_JSON_SCHEMA =
            "{\"alarmState\":\"VARCHAR\",\"neutronGrossCount\":\"DOUBLE\","
                    + "\"neutronCount1\":\"DOUBLE\",\"neutronCount2\":\"DOUBLE\",\"neutronCount3\":\"DOUBLE\",\"neutronCount4\":\"DOUBLE\"}";

    private void queryGammaThreshold(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc
    ) throws SQLException {
        String sql = "WITH t AS ("
                + "SELECT datastream_id, "
                + "CAST(floor(epoch(phenomenon_time) / 3600) AS BIGINT) * 3600 AS hr, "
                + "TRY(from_json(result_json, '{\"threshold\":\"DOUBLE\"}')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL) "
                + "SELECT datastream_id, hr, COUNT(*) AS cnt, AVG(j.threshold) AS avg_thr "
                + "FROM t WHERE j IS NOT NULL GROUP BY datastream_id, hr";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                long dsId = rs.getLong(1);
                long hr = rs.getLong(2);
                long cnt = rs.getLong(3);
                double avgThr = rs.getDouble(4);
                boolean thrNull = rs.wasNull();
                acc.observationsScanned += cnt;
                StreamDescriptor sd = streams.get(dsId);
                if (sd != null && !thrNull && Double.isFinite(avgThr) && avgThr > 0.0) {
                    acc.recordGammaThreshold(sd, hr, avgThr);
                }
            }
        }
    }

    private GammaCountsScanResult queryGammaCounts(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc
    ) throws SQLException {
        // Single streaming pass: ONE TRY(from_json(...)) per row, streaming APPROX_QUANTILE, ZERO self-join!
        String sql = "WITH g_raw AS ("
                + "SELECT datastream_id, "
                + "CAST(floor(epoch(phenomenon_time) / 3600) AS BIGINT) * 3600 AS hr, "
                + "TRY(from_json(result_json, '" + GAMMA_JSON_SCHEMA + "')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL), "
                + "g_parsed AS ("
                + "SELECT datastream_id, hr, "
                + "upper(COALESCE(j.alarmState, 'BACKGROUND')) AS st, "
                + "j.gammaGrossCount AS gross, "
                + "COALESCE(j.gammaCount1, j.gammaCountPerInterval1) AS g1, "
                + "COALESCE(j.gammaCount2, j.gammaCountPerInterval2) AS g2, "
                + "COALESCE(j.gammaCount3, j.gammaCountPerInterval3) AS g3, "
                + "COALESCE(j.gammaCount4, j.gammaCountPerInterval4) AS g4 "
                + "FROM g_raw WHERE j IS NOT NULL), "
                + "g_bg AS ("
                + "SELECT *, (st = 'BACKGROUND' OR (st NOT LIKE '%GAMMA HIGH%' AND st NOT LIKE '%GAMMA LOW%' AND st NOT LIKE '%ALARM%')) AS is_bg "
                + "FROM g_parsed) "
                + "SELECT datastream_id, hr, "
                + "COUNT(*) AS total_rows, "
                + "COUNT(*) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_cnt, "
                + "AVG(gross) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_mean, "
                + "MIN(gross) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_min, "
                + "MAX(gross) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_max, "
                + "VAR_SAMP(gross) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_var, "
                + "APPROX_QUANTILE(gross, 0.10) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_p10, "
                + "APPROX_QUANTILE(gross, 0.50) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_p50, "
                + "APPROX_QUANTILE(gross, 0.95) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_p95, "
                + "COUNT(*) FILTER (WHERE st LIKE '%GAMMA HIGH%') AS gh_cnt, "
                + "COUNT(*) FILTER (WHERE st LIKE '%GAMMA LOW%') AS gl_cnt, "
                + "COUNT(*) FILTER (WHERE is_bg AND g1 IS NOT NULL AND g1 >= 0) AS g1_cnt, "
                + "AVG(g1) FILTER (WHERE is_bg AND g1 IS NOT NULL AND g1 >= 0) AS g1_mean, "
                + "MIN(g1) FILTER (WHERE is_bg AND g1 IS NOT NULL AND g1 >= 0) AS g1_min, "
                + "MAX(g1) FILTER (WHERE is_bg AND g1 IS NOT NULL AND g1 >= 0) AS g1_max, "
                + "VAR_SAMP(g1) FILTER (WHERE is_bg AND g1 IS NOT NULL AND g1 >= 0) AS g1_var, "
                + "COUNT(*) FILTER (WHERE is_bg AND g2 IS NOT NULL AND g2 >= 0) AS g2_cnt, "
                + "AVG(g2) FILTER (WHERE is_bg AND g2 IS NOT NULL AND g2 >= 0) AS g2_mean, "
                + "MIN(g2) FILTER (WHERE is_bg AND g2 IS NOT NULL AND g2 >= 0) AS g2_min, "
                + "MAX(g2) FILTER (WHERE is_bg AND g2 IS NOT NULL AND g2 >= 0) AS g2_max, "
                + "VAR_SAMP(g2) FILTER (WHERE is_bg AND g2 IS NOT NULL AND g2 >= 0) AS g2_var, "
                + "COUNT(*) FILTER (WHERE is_bg AND g3 IS NOT NULL AND g3 >= 0) AS g3_cnt, "
                + "AVG(g3) FILTER (WHERE is_bg AND g3 IS NOT NULL AND g3 >= 0) AS g3_mean, "
                + "MIN(g3) FILTER (WHERE is_bg AND g3 IS NOT NULL AND g3 >= 0) AS g3_min, "
                + "MAX(g3) FILTER (WHERE is_bg AND g3 IS NOT NULL AND g3 >= 0) AS g3_max, "
                + "VAR_SAMP(g3) FILTER (WHERE is_bg AND g3 IS NOT NULL AND g3 >= 0) AS g3_var, "
                + "COUNT(*) FILTER (WHERE is_bg AND g4 IS NOT NULL AND g4 >= 0) AS g4_cnt, "
                + "AVG(g4) FILTER (WHERE is_bg AND g4 IS NOT NULL AND g4 >= 0) AS g4_mean, "
                + "MIN(g4) FILTER (WHERE is_bg AND g4 IS NOT NULL AND g4 >= 0) AS g4_min, "
                + "MAX(g4) FILTER (WHERE is_bg AND g4 IS NOT NULL AND g4 >= 0) AS g4_max, "
                + "VAR_SAMP(g4) FILTER (WHERE is_bg AND g4 IS NOT NULL AND g4 >= 0) AS g4_var "
                + "FROM g_bg GROUP BY datastream_id, hr ORDER BY datastream_id, hr";

        Set<Long> gammaHighDsIds = new LinkedHashSet<>();
        Set<Long> gammaHighHours = new LinkedHashSet<>();
        List<GammaExcursionCandidate> candidates = new ArrayList<>();

        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                long dsId = rs.getLong(1);
                long hr = rs.getLong(2);
                long totalRows = rs.getLong(3);
                acc.observationsScanned += totalRows;
                StreamDescriptor sd = streams.get(dsId);
                if (sd == null) continue;

                LaneHourBuilder hb = acc.getOrCreateLaneHour(sd, hr);
                long bgCnt = rs.getLong(4);
                double p50 = 0.0;
                boolean dipCandidate = false;
                if (bgCnt > 0L) {
                    double mean = rs.getDouble(5);
                    double min = rs.getDouble(6);
                    double max = rs.getDouble(7);
                    double var = getDoubleOrZero(rs, 8);
                    double p10 = getDoubleOrZero(rs, 9);
                    p50 = getDoubleOrZero(rs, 10);
                    double p95 = getDoubleOrZero(rs, 11);
                    double m2 = bgCnt > 1L ? Math.max(0.0, var * (bgCnt - 1L)) : 0.0;
                    hb.gammaAcc.merge(new OnlineWelfordAccumulator(bgCnt, mean, m2, min, max));
                    hb.mergeGammaQuantiles(bgCnt, p50, p95);
                    // Gate Pass-2 suppression excursion scan on p10 <= 0.90*p50 (sustained >=10% of hour suppressed),
                    // eliminating 1-sigma Gaussian noise false triggers on healthy 1 Hz lanes.
                    if (bgCnt >= 10L && p50 > 10.0 && p10 <= p50 * 0.90) {
                        dipCandidate = true;
                    }
                }

                int ghCnt = rs.getInt(12);
                int glCnt = rs.getInt(13);
                if (ghCnt > 0) {
                    hb.gammaHighCount += ghCnt;
                    hb.addFaultTick(Instant.ofEpochSecond(hr), "GAMMA_HIGH", Severity.ADVISORY.name());
                    gammaHighDsIds.add(dsId);
                    gammaHighHours.add(hr);
                }
                if (glCnt > 0) {
                    hb.gammaLowCount += glCnt;
                    hb.addFaultTick(Instant.ofEpochSecond(hr), "GAMMA_LOW", Severity.MAINTENANCE.name());
                }

                int col = 14;
                long[] chCnts = new long[4];
                double[] chMeans = new double[4];
                boolean biCandidate = false;
                for (int c = 0; c < 4; c++) {
                    long cCnt = rs.getLong(col++);
                    double cMean = getDoubleOrZero(rs, col++);
                    double cMin = getDoubleOrZero(rs, col++);
                    double cMax = getDoubleOrZero(rs, col++);
                    double cVar = getDoubleOrZero(rs, col++);
                    chCnts[c] = cCnt;
                    chMeans[c] = cMean;
                    if (cCnt > 0L) {
                        hb.hasGammaChannels = true;
                        double cm2 = cCnt > 1L ? Math.max(0.0, cVar * (cCnt - 1L)) : 0.0;
                        hb.gammaChAcc[c].merge(new OnlineWelfordAccumulator(cCnt, cMean, cm2, cMin, cMax));
                        if (cCnt >= 6L && cMean > 5.0
                                && cMax > SubsystemHealthEvaluator.gammaBidirectionalHighThreshold(cMean)
                                && cMin < SubsystemHealthEvaluator.gammaBidirectionalLowThreshold(cMean)) {
                            biCandidate = true;
                        }
                    }
                }
                if (dipCandidate || biCandidate) {
                    candidates.add(new GammaExcursionCandidate(dsId, hr, p50, chCnts, chMeans));
                }
            }
        }
        return new GammaCountsScanResult(gammaHighDsIds, gammaHighHours, candidates);
    }

    /**
     * Targeted second pass executed ONLY for the rare {@code (datastream_id, hr)} buckets whose
     * streaming Pass-1 bounds actually met background suppression dip or bidirectional HV spike
     * conditions — avoids full-table self-joins on 30M-row healthy 1 Hz months.
     */
    private void queryGammaExcursions(
            Connection conn, String parquetExpr, String timeFilter,
            List<GammaExcursionCandidate> candidates,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc
    ) throws SQLException {
        // Chunk candidate lists so SQL VALUES stays tiny even in pathological stress scenarios
        final int chunkSize = 256;
        for (int start = 0; start < candidates.size(); start += chunkSize) {
            List<GammaExcursionCandidate> slice = candidates.subList(start, Math.min(candidates.size(), start + chunkSize));
            Set<Long> candDsIds = new LinkedHashSet<>();
            long minHr = Long.MAX_VALUE;
            long maxHr = Long.MIN_VALUE;
            StringBuilder vals = new StringBuilder();
            for (int i = 0; i < slice.size(); i++) {
                GammaExcursionCandidate c = slice.get(i);
                candDsIds.add(c.dsId());
                if (c.hrSec() < minHr) minHr = c.hrSec();
                if (c.hrSec() > maxHr) maxHr = c.hrSec();
                if (i > 0) vals.append(", ");
                vals.append(String.format(Locale.US,
                        "(%d::BIGINT, %d::BIGINT, %.6f::DOUBLE, %d::BIGINT, %.6f::DOUBLE, %d::BIGINT, %.6f::DOUBLE, %d::BIGINT, %.6f::DOUBLE, %d::BIGINT, %.6f::DOUBLE)",
                        c.dsId(), c.hrSec(), c.bgP50(),
                        c.chCnt()[0], c.chMean()[0],
                        c.chCnt()[1], c.chMean()[1],
                        c.chCnt()[2], c.chMean()[2],
                        c.chCnt()[3], c.chMean()[3]));
            }
            String tightTimeFilter = "p.phenomenon_time >= TIMESTAMP '" + DUCKDB_TS_FMT.format(Instant.ofEpochSecond(minHr))
                    + "' AND p.phenomenon_time < TIMESTAMP '" + DUCKDB_TS_FMT.format(Instant.ofEpochSecond(maxHr + 3600L)) + "'";
            String sql = "WITH cand(datastream_id, hr, bg_p50, g1_cnt, g1_mean, g2_cnt, g2_mean, g3_cnt, g3_mean, g4_cnt, g4_mean) AS ("
                    + "VALUES " + vals + "), "
                    + "g_matched AS ("
                    + "SELECT p.datastream_id, a.hr, a.bg_p50, "
                    + "a.g1_cnt, a.g1_mean, a.g2_cnt, a.g2_mean, a.g3_cnt, a.g3_mean, a.g4_cnt, a.g4_mean, "
                    + "p.result_json "
                    + "FROM " + parquetExpr + " p "
                    + "JOIN cand a ON a.datastream_id = p.datastream_id "
                    + "  AND a.hr = CAST(floor(epoch(p.phenomenon_time) / 3600) AS BIGINT) * 3600 "
                    + "WHERE p.datastream_id IN (" + joinLongs(new ArrayList<>(candDsIds)) + ") AND " + tightTimeFilter + " "
                    + "AND p.result_json IS NOT NULL), "
                    + "g_raw AS ("
                    + "SELECT datastream_id, hr, bg_p50, "
                    + "g1_cnt, g1_mean, g2_cnt, g2_mean, g3_cnt, g3_mean, g4_cnt, g4_mean, "
                    + "TRY(from_json(result_json, '" + GAMMA_JSON_SCHEMA + "')) AS j "
                    + "FROM g_matched), "
                    + "g_bg AS ("
                    + "SELECT datastream_id, hr, bg_p50, "
                    + "g1_cnt, g1_mean, g2_cnt, g2_mean, g3_cnt, g3_mean, g4_cnt, g4_mean, "
                    + "upper(COALESCE(j.alarmState, 'BACKGROUND')) AS st, "
                    + "j.gammaGrossCount AS gross, "
                    + "COALESCE(j.gammaCount1, j.gammaCountPerInterval1) AS g1, "
                    + "COALESCE(j.gammaCount2, j.gammaCountPerInterval2) AS g2, "
                    + "COALESCE(j.gammaCount3, j.gammaCountPerInterval3) AS g3, "
                    + "COALESCE(j.gammaCount4, j.gammaCountPerInterval4) AS g4 "
                    + "FROM g_raw WHERE j IS NOT NULL) "
                    + "SELECT datastream_id, hr, "
                    + "COUNT(*) FILTER (WHERE gross IS NOT NULL AND gross >= 0 AND bg_p50 > 10.0 AND gross <= bg_p50 * 0.90) AS dip_cnt, "
                    + "LEAST(COUNT(*) FILTER (WHERE g1 IS NOT NULL AND g1_cnt >= 6 AND g1_mean > 5.0 AND g1 > g1_mean + GREATEST(g1_mean * 0.5, 5.5 * sqrt(GREATEST(g1_mean, 0.0)))), "
                    + "      COUNT(*) FILTER (WHERE g1 IS NOT NULL AND g1_cnt >= 6 AND g1_mean > 5.0 AND g1 < GREATEST(0.0, g1_mean - GREATEST(g1_mean * 0.5, 4.5 * sqrt(GREATEST(g1_mean, 0.0)))))) AS g1_bi, "
                    + "LEAST(COUNT(*) FILTER (WHERE g2 IS NOT NULL AND g2_cnt >= 6 AND g2_mean > 5.0 AND g2 > g2_mean + GREATEST(g2_mean * 0.5, 5.5 * sqrt(GREATEST(g2_mean, 0.0)))), "
                    + "      COUNT(*) FILTER (WHERE g2 IS NOT NULL AND g2_cnt >= 6 AND g2_mean > 5.0 AND g2 < GREATEST(0.0, g2_mean - GREATEST(g2_mean * 0.5, 4.5 * sqrt(GREATEST(g2_mean, 0.0)))))) AS g2_bi, "
                    + "LEAST(COUNT(*) FILTER (WHERE g3 IS NOT NULL AND g3_cnt >= 6 AND g3_mean > 5.0 AND g3 > g3_mean + GREATEST(g3_mean * 0.5, 5.5 * sqrt(GREATEST(g3_mean, 0.0)))), "
                    + "      COUNT(*) FILTER (WHERE g3 IS NOT NULL AND g3_cnt >= 6 AND g3_mean > 5.0 AND g3 < GREATEST(0.0, g3_mean - GREATEST(g3_mean * 0.5, 4.5 * sqrt(GREATEST(g3_mean, 0.0)))))) AS g3_bi, "
                    + "LEAST(COUNT(*) FILTER (WHERE g4 IS NOT NULL AND g4_cnt >= 6 AND g4_mean > 5.0 AND g4 > g4_mean + GREATEST(g4_mean * 0.5, 5.5 * sqrt(GREATEST(g4_mean, 0.0)))), "
                    + "      COUNT(*) FILTER (WHERE g4 IS NOT NULL AND g4_cnt >= 6 AND g4_mean > 5.0 AND g4 < GREATEST(0.0, g4_mean - GREATEST(g4_mean * 0.5, 4.5 * sqrt(GREATEST(g4_mean, 0.0)))))) AS g4_bi "
                    + "FROM g_bg "
                    + "WHERE st = 'BACKGROUND' OR (st NOT LIKE '%GAMMA HIGH%' AND st NOT LIKE '%GAMMA LOW%' AND st NOT LIKE '%ALARM%') "
                    + "GROUP BY datastream_id, hr";
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    StreamDescriptor sd = streams.get(rs.getLong(1));
                    if (sd == null) continue;
                    LaneHourBuilder hb = acc.getOrCreateLaneHour(sd, rs.getLong(2));
                    hb.bgSuppressionDipCount += rs.getInt(3);
                    for (int c = 0; c < 4; c++) {
                        hb.gammaChBidirectionalSpikes[c] += rs.getInt(4 + c);
                    }
                }
            }
        }
    }

    private void queryGammaHighQuickRecovery(
            Connection conn, String parquetExpr, String timeFilter,
            Set<Long> ghDsIds, Set<Long> ghHours,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc
    ) throws SQLException {
        // Include hr and hr+3600 so cross-hour quick recoveries within 5 minutes are captured while scanning minimal rows.
        Set<Long> targetHours = new LinkedHashSet<>();
        for (Long hr : ghHours) {
            targetHours.add(hr);
            targetHours.add(hr + 3600L);
        }
        String sql = "WITH raw AS ("
                + "SELECT datastream_id, "
                + "CAST(floor(epoch(phenomenon_time) / 3600) AS BIGINT) * 3600 AS hr, "
                + "CAST(epoch_ms(phenomenon_time) AS BIGINT) AS ts_ms, "
                + "TRY(from_json(result_json, '{\"alarmState\":\"VARCHAR\",\"gammaGrossCount\":\"DOUBLE\"}')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(new ArrayList<>(ghDsIds)) + ") AND " + timeFilter + " "
                + "AND CAST(floor(epoch(phenomenon_time) / 3600) AS BIGINT) * 3600 IN (" + joinLongs(new ArrayList<>(targetHours)) + ") "
                + "AND result_json IS NOT NULL), "
                + "parsed AS ("
                + "SELECT datastream_id, hr, ts_ms, "
                + "upper(COALESCE(j.alarmState, 'BACKGROUND')) AS st, "
                + "j.gammaGrossCount AS gross "
                + "FROM raw WHERE j IS NOT NULL), "
                + "hr_nom AS ("
                + "SELECT datastream_id, hr, APPROX_QUANTILE(gross, 0.50) AS nom_bg "
                + "FROM parsed WHERE st NOT LIKE '%GAMMA HIGH%' AND st NOT LIKE '%GAMMA LOW%' AND st NOT LIKE '%ALARM%' "
                + "AND gross IS NOT NULL AND gross > 0 GROUP BY datastream_id, hr), "
                + "ds_nom AS ("
                + "SELECT datastream_id, APPROX_QUANTILE(gross, 0.50) AS nom_bg "
                + "FROM parsed WHERE st NOT LIKE '%GAMMA HIGH%' AND st NOT LIKE '%GAMMA LOW%' AND st NOT LIKE '%ALARM%' "
                + "AND gross IS NOT NULL AND gross > 0 GROUP BY datastream_id), "
                + "gh AS ("
                + "SELECT r.datastream_id, r.hr, r.ts_ms, COALESCE(n.nom_bg, d.nom_bg) AS nom_bg "
                + "FROM parsed r "
                + "LEFT JOIN hr_nom n ON n.datastream_id = r.datastream_id AND n.hr = r.hr "
                + "LEFT JOIN ds_nom d ON d.datastream_id = r.datastream_id "
                + "WHERE r.st LIKE '%GAMMA HIGH%') "
                + "SELECT g.datastream_id, g.hr, COUNT(*) AS quick_cnt "
                + "FROM gh g "
                + "WHERE EXISTS ("
                + "  SELECT 1 FROM parsed b "
                + "  WHERE b.datastream_id = g.datastream_id "
                + "    AND b.ts_ms > g.ts_ms AND b.ts_ms <= g.ts_ms + 300000 "
                + "    AND b.st NOT LIKE '%GAMMA HIGH%' AND b.st NOT LIKE '%GAMMA LOW%' AND b.st NOT LIKE '%ALARM%' "
                + "    AND g.nom_bg IS NOT NULL AND g.nom_bg > 0 "
                + "    AND abs(b.gross - g.nom_bg) <= g.nom_bg * 0.05) "
                + "GROUP BY g.datastream_id, g.hr";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                StreamDescriptor sd = streams.get(rs.getLong(1));
                if (sd == null) continue;
                LaneHourBuilder hb = acc.getOrCreateLaneHour(sd, rs.getLong(2));
                hb.gammaHighQuickRecoveryCount += rs.getInt(3);
            }
        }
    }

    private Set<Long> queryNeutronCounts(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc
    ) throws SQLException {
        String sql = "WITH n_raw AS ("
                + "SELECT datastream_id, "
                + "CAST(floor(epoch(phenomenon_time) / 3600) AS BIGINT) * 3600 AS hr, "
                + "TRY(from_json(result_json, '" + NEUTRON_JSON_SCHEMA + "')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL), "
                + "n_parsed AS ("
                + "SELECT datastream_id, hr, "
                + "upper(COALESCE(j.alarmState, 'BACKGROUND')) AS st, "
                + "j.neutronGrossCount AS gross, "
                + "j.neutronCount1 AS n1, j.neutronCount2 AS n2, j.neutronCount3 AS n3, j.neutronCount4 AS n4 "
                + "FROM n_raw WHERE j IS NOT NULL), "
                + "n_bg AS ("
                + "SELECT *, (st = 'BACKGROUND' OR (st NOT LIKE '%NEUTRON HIGH%' AND st NOT LIKE '%ALARM%')) AS is_bg, "
                + "((GREATEST(0.0, n2) + GREATEST(0.0, n3) + GREATEST(0.0, n4)) / 3.0) AS sib1, "
                + "((GREATEST(0.0, n1) + GREATEST(0.0, n3) + GREATEST(0.0, n4)) / 3.0) AS sib2, "
                + "((GREATEST(0.0, n1) + GREATEST(0.0, n2) + GREATEST(0.0, n4)) / 3.0) AS sib3, "
                + "((GREATEST(0.0, n1) + GREATEST(0.0, n2) + GREATEST(0.0, n3)) / 3.0) AS sib4 "
                + "FROM n_parsed) "
                + "SELECT datastream_id, hr, "
                + "COUNT(*) AS total_rows, "
                + "COUNT(*) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_cnt, "
                + "AVG(gross) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_mean, "
                + "MIN(gross) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_min, "
                + "MAX(gross) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_max, "
                + "VAR_SAMP(gross) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_var, "
                + "APPROX_QUANTILE(gross, 0.50) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_p50, "
                + "APPROX_QUANTILE(gross, 0.95) FILTER (WHERE is_bg AND gross IS NOT NULL AND gross >= 0) AS bg_p95, "
                + "COUNT(*) FILTER (WHERE st LIKE '%NEUTRON HIGH%') AS nh_cnt, "
                + "COUNT(*) FILTER (WHERE st LIKE '%ALARM%' AND n1 IS NOT NULL AND n2 IS NOT NULL AND n3 IS NOT NULL AND n4 IS NOT NULL "
                + "                 AND (n1 + n2) >= 4.0 * GREATEST(1.0, n3 + n4)) AS rf_cand_cnt, "
                + "COUNT(*) FILTER (WHERE is_bg AND n1 IS NOT NULL AND n1 >= 0) AS n1_cnt, "
                + "AVG(n1) FILTER (WHERE is_bg AND n1 IS NOT NULL AND n1 >= 0) AS n1_mean, "
                + "MAX(n1) FILTER (WHERE is_bg AND n1 IS NOT NULL AND n1 >= 0) AS n1_max, "
                + "COUNT(*) FILTER (WHERE is_bg AND n1 IS NOT NULL AND n2 IS NOT NULL AND n3 IS NOT NULL AND n4 IS NOT NULL "
                + "                 AND n1 >= GREATEST(8.0, sib1 * 5.0, sib1 + 7.0 * sqrt(GREATEST(sib1, 1.0)))) AS n1_spk, "
                + "COUNT(*) FILTER (WHERE is_bg AND n2 IS NOT NULL AND n2 >= 0) AS n2_cnt, "
                + "AVG(n2) FILTER (WHERE is_bg AND n2 IS NOT NULL AND n2 >= 0) AS n2_mean, "
                + "MAX(n2) FILTER (WHERE is_bg AND n2 IS NOT NULL AND n2 >= 0) AS n2_max, "
                + "COUNT(*) FILTER (WHERE is_bg AND n1 IS NOT NULL AND n2 IS NOT NULL AND n3 IS NOT NULL AND n4 IS NOT NULL "
                + "                 AND n2 >= GREATEST(8.0, sib2 * 5.0, sib2 + 7.0 * sqrt(GREATEST(sib2, 1.0)))) AS n2_spk, "
                + "COUNT(*) FILTER (WHERE is_bg AND n3 IS NOT NULL AND n3 >= 0) AS n3_cnt, "
                + "AVG(n3) FILTER (WHERE is_bg AND n3 IS NOT NULL AND n3 >= 0) AS n3_mean, "
                + "MAX(n3) FILTER (WHERE is_bg AND n3 IS NOT NULL AND n3 >= 0) AS n3_max, "
                + "COUNT(*) FILTER (WHERE is_bg AND n1 IS NOT NULL AND n2 IS NOT NULL AND n3 IS NOT NULL AND n4 IS NOT NULL "
                + "                 AND n3 >= GREATEST(8.0, sib3 * 5.0, sib3 + 7.0 * sqrt(GREATEST(sib3, 1.0)))) AS n3_spk, "
                + "COUNT(*) FILTER (WHERE is_bg AND n4 IS NOT NULL AND n4 >= 0) AS n4_cnt, "
                + "AVG(n4) FILTER (WHERE is_bg AND n4 IS NOT NULL AND n4 >= 0) AS n4_mean, "
                + "MAX(n4) FILTER (WHERE is_bg AND n4 IS NOT NULL AND n4 >= 0) AS n4_max, "
                + "COUNT(*) FILTER (WHERE is_bg AND n1 IS NOT NULL AND n2 IS NOT NULL AND n3 IS NOT NULL AND n4 IS NOT NULL "
                + "                 AND n4 >= GREATEST(8.0, sib4 * 5.0, sib4 + 7.0 * sqrt(GREATEST(sib4, 1.0)))) AS n4_spk "
                + "FROM n_bg GROUP BY datastream_id, hr ORDER BY datastream_id, hr";

        Set<Long> rfCandidateDsIds = new LinkedHashSet<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                long dsId = rs.getLong(1);
                long hr = rs.getLong(2);
                acc.observationsScanned += rs.getLong(3);
                StreamDescriptor sd = streams.get(dsId);
                if (sd == null) continue;

                LaneHourBuilder hb = acc.getOrCreateLaneHour(sd, hr);
                long bgCnt = rs.getLong(4);
                if (bgCnt > 0L) {
                    double mean = rs.getDouble(5);
                    double min = rs.getDouble(6);
                    double max = rs.getDouble(7);
                    double var = getDoubleOrZero(rs, 8);
                    double p50 = getDoubleOrZero(rs, 9);
                    double p95 = getDoubleOrZero(rs, 10);
                    double m2 = bgCnt > 1L ? Math.max(0.0, var * (bgCnt - 1L)) : 0.0;
                    hb.neutronAcc.merge(new OnlineWelfordAccumulator(bgCnt, mean, m2, min, max));
                    hb.mergeNeutronQuantiles(bgCnt, p50, p95);
                }
                hb.neutronHighCount += rs.getInt(11);
                if (rs.getInt(12) > 0) {
                    rfCandidateDsIds.add(dsId);
                }
                int col = 13;
                for (int c = 0; c < 4; c++) {
                    long cCnt = rs.getLong(col++);
                    double cMean = getDoubleOrZero(rs, col++);
                    double cMax = getDoubleOrZero(rs, col++);
                    int cSpk = rs.getInt(col++);
                    if (cCnt > 0L) {
                        hb.hasNeutronChannels = true;
                        hb.neutronChAcc[c].merge(new OnlineWelfordAccumulator(cCnt, cMean, 0.0, 0.0, cMax));
                    }
                    hb.neutronChSpikes[c] += cSpk;
                }
            }
        }
        return rfCandidateDsIds;
    }

    private void queryGammaAlarmTimestamps(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, Map<String, List<Long>> outByLane
    ) throws SQLException {
        String sql = "WITH g AS ("
                + "SELECT datastream_id, CAST(epoch_ms(phenomenon_time) AS BIGINT) AS ts_ms, "
                + "TRY(from_json(result_json, '{\"alarmState\":\"VARCHAR\"}')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL) "
                + "SELECT datastream_id, ts_ms FROM g "
                + "WHERE j IS NOT NULL AND upper(COALESCE(j.alarmState, '')) LIKE '%ALARM%'";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                StreamDescriptor sd = streams.get(rs.getLong(1));
                if (sd != null) {
                    outByLane.computeIfAbsent(sd.targetUid(), k -> new ArrayList<>()).add(rs.getLong(2));
                }
            }
        }
    }

    private void queryMasterOnlyNeutronAlarms(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc, Map<String, List<Long>> gammaAlarmMsByLane
    ) throws SQLException {
        for (List<Long> tsList : gammaAlarmMsByLane.values()) {
            Collections.sort(tsList);
        }
        String sql = "WITH n_al AS ("
                + "SELECT datastream_id, "
                + "CAST(floor(epoch(phenomenon_time) / 3600) AS BIGINT) * 3600 AS hr, "
                + "CAST(epoch_ms(phenomenon_time) AS BIGINT) AS ts_ms, "
                + "TRY(from_json(result_json, '" + NEUTRON_JSON_SCHEMA + "')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL) "
                + "SELECT datastream_id, hr, ts_ms FROM n_al "
                + "WHERE j IS NOT NULL AND upper(COALESCE(j.alarmState, '')) LIKE '%ALARM%' "
                + "AND j.neutronCount1 IS NOT NULL AND j.neutronCount2 IS NOT NULL "
                + "AND j.neutronCount3 IS NOT NULL AND j.neutronCount4 IS NOT NULL "
                + "AND (j.neutronCount1 + j.neutronCount2) >= 4.0 * GREATEST(1.0, j.neutronCount3 + j.neutronCount4)";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                StreamDescriptor sd = streams.get(rs.getLong(1));
                if (sd == null) continue;
                long hr = rs.getLong(2);
                long tsMs = rs.getLong(3);
                List<Long> gTimes = gammaAlarmMsByLane.get(sd.targetUid());
                if (hasTimestampWithin(gTimes, tsMs, 5_000L)) {
                    LaneHourBuilder hb = acc.getOrCreateLaneHour(sd, hr);
                    hb.masterOnlyGammaInducedNeutronAlarms++;
                }
            }
        }
    }

    private static final String OCCUPANCY_JSON_SCHEMA =
            "{\"gammaAlarm\":\"BOOLEAN\",\"neutronAlarm\":\"BOOLEAN\","
                    + "\"startTime\":\"VARCHAR\",\"endTime\":\"VARCHAR\",\"duration\":\"DOUBLE\","
                    + "\"maxGamma\":\"DOUBLE\",\"maxGammaCount\":\"DOUBLE\",\"occupancyCount\":\"INTEGER\"}";

    private static final String SPEED_JSON_SCHEMA =
            "{\"speedKPH\":\"DOUBLE\",\"speedKph\":\"DOUBLE\",\"speedMPH\":\"DOUBLE\"}";

    private static final String TAMPER_JSON_SCHEMA =
            "{\"tamperStatus\":\"BOOLEAN\",\"tamperState\":\"BOOLEAN\",\"tamper\":\"BOOLEAN\"}";

    private static final String CONN_JSON_SCHEMA =
            "{\"isConnected\":\"BOOLEAN\",\"connected\":\"BOOLEAN\"}";

    private static final String DAILY_FILE_JSON_SCHEMA =
            "{\"rapiscanMessage\":\"VARCHAR\",\"rpmMessage\":\"VARCHAR\",\"aspectMessage\":\"VARCHAR\",\"line\":\"VARCHAR\"}";

    private static final String OCR_JSON_SCHEMA =
            "{\"confidence\":\"DOUBLE\",\"value\":\"VARCHAR\",\"normalizedValue\":\"VARCHAR\"}";

    private static final String MOBILE_JSON_SCHEMA =
            "{\"batteryCharge\":\"DOUBLE\",\"batteryChargePct\":\"DOUBLE\",\"battery\":\"DOUBLE\","
                    + "\"estimatedFullRuntimeMin\":\"DOUBLE\",\"batteryRuntimeMin\":\"DOUBLE\",\"estimatedRuntimeMin\":\"DOUBLE\","
                    + "\"coldStartStabSec\":\"DOUBLE\",\"stabilizationTimeSec\":\"DOUBLE\",\"stabilizationDurationSec\":\"DOUBLE\","
                    + "\"stabilizationLockLost\":\"BOOLEAN\",\"stabilizationLost\":\"BOOLEAN\","
                    + "\"k40PeakDriftPct\":\"DOUBLE\",\"k40DriftPct\":\"DOUBLE\","
                    + "\"energyResolutionFwhmPct\":\"DOUBLE\",\"fwhmPct\":\"DOUBLE\","
                    + "\"rtcClockSkewSec\":\"DOUBLE\",\"gpsFixValid\":\"BOOLEAN\","
                    + "\"lat\":\"DOUBLE\",\"latitude\":\"DOUBLE\",\"lon\":\"DOUBLE\",\"longitude\":\"DOUBLE\","
                    + "\"sensorLocation\":{\"lat\":\"DOUBLE\",\"lon\":\"DOUBLE\"},"
                    + "\"firmwareVersion\":\"VARCHAR\"}";

    private void queryOccupancy(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc, Map<String, List<Long>> gammaAlarmMsByLane
    ) throws SQLException {
        // 4a. Vectorized hourly occupancy aggregates (single TRY(from_json(...)) per row)
        String aggSql = "WITH o_raw AS ("
                + "SELECT datastream_id, "
                + "CAST(floor(epoch(phenomenon_time) / 3600) AS BIGINT) * 3600 AS hr, "
                + "TRY(from_json(result_json, '" + OCCUPANCY_JSON_SCHEMA + "')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL), "
                + "occ AS ("
                + "SELECT datastream_id, hr, "
                + "COALESCE(j.gammaAlarm, false) AS g_al, "
                + "COALESCE(j.neutronAlarm, false) AS n_al, "
                + "COALESCE("
                + "  TRY_CAST(j.endTime AS DOUBLE) - TRY_CAST(j.startTime AS DOUBLE), "
                + "  epoch(TRY_CAST(j.endTime AS TIMESTAMPTZ)) - epoch(TRY_CAST(j.startTime AS TIMESTAMPTZ)), "
                + "  j.duration, 3.0) AS dur_s, "
                + "j.occupancyCount AS occ_num "
                + "FROM o_raw WHERE j IS NOT NULL) "
                + "SELECT datastream_id, hr, COUNT(*) AS cnt, "
                + "COUNT(*) FILTER (WHERE g_al) AS g_cnt, "
                + "COUNT(*) FILTER (WHERE n_al) AS n_cnt, "
                + "COUNT(*) FILTER (WHERE g_al AND n_al) AS gn_cnt, "
                + "COUNT(*) FILTER (WHERE dur_s > 0.0 AND dur_s < 1.0) AS ghost_cnt, "
                + "COUNT(*) FILTER (WHERE occ_num IS NOT NULL AND occ_num >= 0) AS gx_cnt "
                + "FROM occ GROUP BY datastream_id, hr ORDER BY datastream_id, hr";
        boolean anyGammaAlarm = false;
        boolean anyGxCounter = false;
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(aggSql)) {
            while (rs.next()) {
                StreamDescriptor sd = streams.get(rs.getLong(1));
                long hr = rs.getLong(2);
                int cnt = rs.getInt(3);
                acc.observationsScanned += cnt;
                if (sd == null) continue;
                LaneHourBuilder hb = acc.getOrCreateLaneHour(sd, hr);
                hb.occupancyCount += cnt;
                int gCnt = rs.getInt(4);
                hb.gammaAlarmCount += gCnt;
                hb.neutronAlarmCount += rs.getInt(5);
                hb.gammaAndNeutronAlarmCount += rs.getInt(6);
                int ghosts = rs.getInt(7);
                hb.ghostOccupancyLt1s += ghosts;
                if (ghosts > 0) {
                    hb.addFaultTick(Instant.ofEpochSecond(hr), "GHOST_OCC", Severity.ADVISORY.name());
                }
                if (gCnt > 0) {
                    anyGammaAlarm = true;
                }
                if (rs.getInt(8) > 0) {
                    anyGxCounter = true;
                }
            }
        }

        // 4b. Sparse gamma-alarmed occupancy records for sub-threshold gamma alarm check & RF crosstalk correlation
        if (anyGammaAlarm) {
            String alarmSql = "WITH o_raw AS ("
                    + "SELECT datastream_id, "
                    + "CAST(floor(epoch(phenomenon_time) / 3600) AS BIGINT) * 3600 AS hr, "
                    + "CAST(epoch_ms(phenomenon_time) AS BIGINT) AS ts_ms, "
                    + "TRY(from_json(result_json, '{\"gammaAlarm\":\"BOOLEAN\",\"maxGamma\":\"DOUBLE\",\"maxGammaCount\":\"DOUBLE\"}')) AS j "
                    + "FROM " + parquetExpr + " "
                    + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                    + "AND result_json IS NOT NULL) "
                    + "SELECT datastream_id, hr, ts_ms, COALESCE(j.maxGamma, j.maxGammaCount) AS max_g "
                    + "FROM o_raw WHERE j IS NOT NULL AND COALESCE(j.gammaAlarm, false)";
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(alarmSql)) {
                while (rs.next()) {
                    StreamDescriptor sd = streams.get(rs.getLong(1));
                    if (sd == null) continue;
                    long hr = rs.getLong(2);
                    long tsMs = rs.getLong(3);
                    double maxG = getDoubleOrZero(rs, 4);
                    gammaAlarmMsByLane.computeIfAbsent(sd.targetUid(), k -> new ArrayList<>()).add(tsMs);
                    if (maxG > 0.0) {
                        acc.recordGammaAlarmPeak(sd, hr, maxG);
                    }
                }
            }
        }

        // 4c. Sparse daily occupancyCounter (GX) resets & skewed midnight rollovers via window LAG/LEAD.
        //     Filters out scrambled/out-of-order archive streams (>2 same-day inversions) and transient
        //     single-record out-of-order packets (next same-day count snaps right back above occ_num + 2).
        if (anyGxCounter) {
            String gxSql = "WITH gx_raw AS ("
                    + "SELECT datastream_id, "
                    + "CAST(epoch_ms(phenomenon_time) AS BIGINT) AS ts_ms, "
                    + "CAST(phenomenon_time AS DATE) AS dt, "
                    + "TRY(from_json(result_json, '{\"occupancyCount\":\"INTEGER\"}')) AS j "
                    + "FROM " + parquetExpr + " "
                    + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                    + "AND result_json IS NOT NULL), "
                    + "lagged AS ("
                    + "SELECT datastream_id, ts_ms, dt, j.occupancyCount AS occ_num, "
                    + "LAG(j.occupancyCount) OVER (PARTITION BY datastream_id ORDER BY ts_ms) AS prev_num, "
                    + "LAG(dt) OVER (PARTITION BY datastream_id ORDER BY ts_ms) AS prev_dt, "
                    + "LEAD(j.occupancyCount) OVER (PARTITION BY datastream_id ORDER BY ts_ms) AS next_num, "
                    + "LEAD(dt) OVER (PARTITION BY datastream_id ORDER BY ts_ms) AS next_dt "
                    + "FROM gx_raw WHERE j IS NOT NULL AND j.occupancyCount IS NOT NULL AND j.occupancyCount >= 0), "
                    + "day_stats AS ("
                    + "SELECT datastream_id, dt, "
                    + "COUNT(*) FILTER (WHERE prev_dt = dt AND occ_num < prev_num) AS day_inversions "
                    + "FROM lagged GROUP BY datastream_id, dt) "
                    + "SELECT l.datastream_id, l.ts_ms, l.occ_num FROM lagged l "
                    + "JOIN day_stats d ON d.datastream_id = l.datastream_id AND d.dt = l.dt "
                    + "WHERE d.day_inversions <= 2 "
                    + "AND (l.prev_num IS NULL OR l.dt <> l.prev_dt "
                    + "  OR l.next_num IS NULL OR l.next_dt <> l.dt "
                    + "  OR (l.next_dt = l.dt AND l.next_num < l.occ_num) "
                    + "  OR (l.occ_num < l.prev_num AND (l.next_num IS NULL OR l.next_dt <> l.dt OR l.next_num <= l.occ_num + 2))) "
                    + "ORDER BY l.datastream_id, l.ts_ms";
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(gxSql)) {
                while (rs.next()) {
                    StreamDescriptor sd = streams.get(rs.getLong(1));
                    if (sd == null) continue;
                    acc.trackDailyOccupancyCounter(sd, Instant.ofEpochMilli(rs.getLong(2)), rs.getInt(3));
                }
            }
        }
    }

    private void querySpeedHistogram(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc
    ) throws SQLException {
        String sql = "WITH sp_raw AS ("
                + "SELECT datastream_id, "
                + "CAST(floor(epoch(phenomenon_time) / 3600) AS BIGINT) * 3600 AS hr, "
                + "TRY(from_json(result_json, '" + SPEED_JSON_SCHEMA + "')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL), "
                + "sp AS ("
                + "SELECT datastream_id, hr, COALESCE(j.speedKPH, j.speedKph, j.speedMPH * 1.60934) AS spd "
                + "FROM sp_raw WHERE j IS NOT NULL) "
                + "SELECT datastream_id, hr, "
                + "CASE WHEN spd IS NULL OR spd <= 0.0 THEN 0 "
                + "     WHEN spd > 100.0 THEN 101 "
                + "     ELSE GREATEST(1, LEAST(100, CAST(round(spd) AS INTEGER))) END AS spd_bin, "
                + "COUNT(*) AS cnt, "
                + "COUNT(*) FILTER (WHERE spd > 8.0 AND spd <= 100.0) AS above8_cnt "
                + "FROM sp GROUP BY datastream_id, hr, spd_bin";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                StreamDescriptor sd = streams.get(rs.getLong(1));
                long hr = rs.getLong(2);
                int bin = rs.getInt(3);
                int cnt = rs.getInt(4);
                int above8Cnt = rs.getInt(5);
                acc.observationsScanned += cnt;
                if (sd == null) continue;
                LaneHourBuilder hb = acc.getOrCreateLaneHour(sd, hr);
                if (bin == 0) {
                    hb.explicitSpeedMissingOrZero += cnt;
                } else if (bin == 101) {
                    hb.speedArtifactGt100Count += cnt;
                } else if (bin >= 1 && bin <= 100) {
                    hb.speedHistogramKph[bin] += cnt;
                    hb.speedSampleCount += cnt;
                    hb.speedAbove8KphCount += Math.max(0, above8Cnt);
                }
            }
        }
    }

    private record TimelineTransition(StreamDescriptor stream, long epochMs, boolean isTamper, boolean flag) {
        int sortOrder() {
            // Process tamper before connectionStatus on identical timestamps so tamper->offline correlation succeeds.
            return isTamper ? 0 : 1;
        }
    }

    private void queryTamperTransitions(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc, List<TimelineTransition> out
    ) throws SQLException {
        String sql = "WITH t_raw AS ("
                + "SELECT datastream_id, id_value, "
                + "CAST(epoch_ms(phenomenon_time) AS BIGINT) AS ts_ms, "
                + "TRY(from_json(result_json, '" + TAMPER_JSON_SCHEMA + "')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL), "
                + "t_lag AS ("
                + "SELECT datastream_id, ts_ms, "
                + "COALESCE(j.tamperStatus, j.tamperState, j.tamper) AS t_act, "
                + "LAG(COALESCE(j.tamperStatus, j.tamperState, j.tamper)) OVER (PARTITION BY datastream_id ORDER BY ts_ms, id_value) AS prev_act, "
                + "COUNT(*) OVER () AS total_n "
                + "FROM t_raw WHERE j IS NOT NULL AND COALESCE(j.tamperStatus, j.tamperState, j.tamper) IS NOT NULL) "
                + "SELECT datastream_id, ts_ms, t_act, total_n FROM t_lag "
                + "WHERE prev_act IS NULL OR t_act <> prev_act "
                + "ORDER BY ts_ms, datastream_id";
        boolean counted = false;
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                if (!counted) {
                    acc.observationsScanned += rs.getLong(4);
                    counted = true;
                }
                StreamDescriptor sd = streams.get(rs.getLong(1));
                if (sd != null) {
                    out.add(new TimelineTransition(sd, rs.getLong(2), true, rs.getBoolean(3)));
                }
            }
        }
    }

    private void queryConnectionTransitions(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc, List<TimelineTransition> out
    ) throws SQLException {
        String sql = "WITH c_raw AS ("
                + "SELECT datastream_id, id_value, "
                + "CAST(epoch_ms(phenomenon_time) AS BIGINT) AS ts_ms, "
                + "TRY(from_json(result_json, '" + CONN_JSON_SCHEMA + "')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL), "
                + "c_lag AS ("
                + "SELECT datastream_id, ts_ms, "
                + "COALESCE(j.isConnected, j.connected) AS is_conn, "
                + "LAG(COALESCE(j.isConnected, j.connected)) OVER (PARTITION BY datastream_id ORDER BY ts_ms, id_value) AS prev_conn, "
                + "COUNT(*) OVER () AS total_n "
                + "FROM c_raw WHERE j IS NOT NULL AND COALESCE(j.isConnected, j.connected) IS NOT NULL) "
                + "SELECT datastream_id, ts_ms, is_conn, total_n FROM c_lag "
                + "WHERE prev_conn IS NULL OR is_conn <> prev_conn "
                + "ORDER BY ts_ms, datastream_id";
        boolean counted = false;
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                if (!counted) {
                    acc.observationsScanned += rs.getLong(4);
                    counted = true;
                }
                StreamDescriptor sd = streams.get(rs.getLong(1));
                if (sd != null) {
                    out.add(new TimelineTransition(sd, rs.getLong(2), false, rs.getBoolean(3)));
                }
            }
        }
    }

    private void querySetupGamma(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc
    ) throws SQLException {
        String sql = "SELECT datastream_id, CAST(epoch_ms(phenomenon_time) AS BIGINT) AS ts_ms, result_json "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL "
                + "ORDER BY datastream_id, ts_ms";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                acc.observationsScanned++;
                StreamDescriptor sd = streams.get(rs.getLong(1));
                if (sd == null) continue;
                acc.applySetupGammaJson(sd, Instant.ofEpochMilli(rs.getLong(2)), rs.getString(3));
            }
        }
    }

    private void querySetupNeutron(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc
    ) throws SQLException {
        String sql = "SELECT datastream_id, CAST(epoch_ms(phenomenon_time) AS BIGINT) AS ts_ms, result_json "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL "
                + "ORDER BY datastream_id, ts_ms";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                acc.observationsScanned++;
                StreamDescriptor sd = streams.get(rs.getLong(1));
                if (sd == null) continue;
                acc.applySetupNeutronJson(sd, Instant.ofEpochMilli(rs.getLong(2)), rs.getString(3));
            }
        }
    }

    private void queryLegacyDailyFile(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc
    ) throws SQLException {
        String sql = "WITH df_raw AS ("
                + "SELECT datastream_id, CAST(epoch_ms(phenomenon_time) AS BIGINT) AS ts_ms, "
                + "TRY(from_json(result_json, '" + DAILY_FILE_JSON_SCHEMA + "')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL), "
                + "df AS ("
                + "SELECT datastream_id, ts_ms, COALESCE(j.rapiscanMessage, j.rpmMessage, j.aspectMessage, j.line) AS msg "
                + "FROM df_raw WHERE j IS NOT NULL) "
                + "SELECT datastream_id, ts_ms, msg FROM df "
                + "WHERE msg IS NOT NULL AND ("
                + "  msg LIKE 'SG1,%' OR msg LIKE 'SG2,%' OR msg LIKE 'SG3,%' "
                + "  OR msg LIKE 'SN1,%' OR msg LIKE 'SN2,%' OR msg LIKE 'GX,%') "
                + "ORDER BY datastream_id, ts_ms";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                acc.observationsScanned++;
                StreamDescriptor sd = streams.get(rs.getLong(1));
                if (sd == null) continue;
                acc.applyDailyFileLine(sd, Instant.ofEpochMilli(rs.getLong(2)), rs.getString(3));
            }
        }
    }

    private void queryVehicleOcr(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc
    ) throws SQLException {
        String sql = "WITH o_raw AS ("
                + "SELECT datastream_id, "
                + "CAST(floor(epoch(phenomenon_time) / 3600) AS BIGINT) * 3600 AS hr, "
                + "TRY(from_json(result_json, '" + OCR_JSON_SCHEMA + "')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL), "
                + "o AS ("
                + "SELECT datastream_id, hr, j.confidence AS conf, "
                + "COALESCE(j.value, j.normalizedValue, '') AS val "
                + "FROM o_raw WHERE j IS NOT NULL) "
                + "SELECT datastream_id, hr, COUNT(*) AS attempts, "
                + "COUNT(*) FILTER (WHERE conf IS NOT NULL AND conf > 0.0 AND length(trim(val)) > 0) AS successes, "
                + "APPROX_QUANTILE(conf, 0.50) FILTER (WHERE conf IS NOT NULL AND conf >= 0.0) AS conf_p50 "
                + "FROM o GROUP BY datastream_id, hr";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                StreamDescriptor sd = streams.get(rs.getLong(1));
                long hr = rs.getLong(2);
                int attempts = rs.getInt(3);
                acc.observationsScanned += attempts;
                if (sd == null) continue;
                LaneHourBuilder hb = acc.getOrCreateLaneHour(sd, hr);
                hb.ocrAttemptCount += attempts;
                hb.ocrSuccessCount += rs.getInt(4);
                double p50 = rs.getDouble(5);
                if (!rs.wasNull() && Double.isFinite(p50) && p50 >= 0.0) {
                    hb.mergeOcrConfidence(attempts, p50);
                }
            }
        }
    }

    private void queryMobileTelemetry(
            Connection conn, String parquetExpr, String timeFilter, List<Long> dsIds,
            Map<Long, StreamDescriptor> streams, MonthAccumulator acc
    ) throws SQLException {
        String sql = "WITH m_raw AS ("
                + "SELECT datastream_id, "
                + "CAST(floor(epoch(phenomenon_time) / 3600) AS BIGINT) * 3600 AS hr, "
                + "CAST(epoch_ms(phenomenon_time) AS BIGINT) AS ts_ms, "
                + "TRY(from_json(result_json, '" + MOBILE_JSON_SCHEMA + "')) AS j "
                + "FROM " + parquetExpr + " "
                + "WHERE datastream_id IN (" + joinLongs(dsIds) + ") AND " + timeFilter + " "
                + "AND result_json IS NOT NULL), "
                + "m AS ("
                + "SELECT datastream_id, hr, ts_ms, "
                + "COALESCE(j.batteryCharge, j.batteryChargePct, j.battery) AS batt, "
                + "COALESCE(j.estimatedFullRuntimeMin, j.batteryRuntimeMin, j.estimatedRuntimeMin) AS est_rt, "
                + "COALESCE(j.coldStartStabSec, j.stabilizationTimeSec, j.stabilizationDurationSec) AS stab_s, "
                + "COALESCE(j.stabilizationLockLost, j.stabilizationLost, false) AS lock_lost, "
                + "COALESCE(j.k40PeakDriftPct, j.k40DriftPct) AS k40, "
                + "COALESCE(j.energyResolutionFwhmPct, j.fwhmPct) AS fwhm, "
                + "j.rtcClockSkewSec AS rtc_skew, "
                + "j.gpsFixValid AS gps_valid, "
                + "COALESCE(j.lat, j.latitude, j.sensorLocation.lat) AS lat, "
                + "COALESCE(j.lon, j.longitude, j.sensorLocation.lon) AS lon, "
                + "j.firmwareVersion AS fw "
                + "FROM m_raw WHERE j IS NOT NULL) "
                + "SELECT datastream_id, hr, COUNT(*) AS cnt, "
                + "MIN(batt) AS batt_min, MAX(batt) AS batt_max, "
                + "ARG_MIN(batt, ts_ms) FILTER (WHERE batt IS NOT NULL) AS batt_first, "
                + "ARG_MAX(batt, ts_ms) FILTER (WHERE batt IS NOT NULL) AS batt_last, "
                + "MIN(ts_ms) FILTER (WHERE batt IS NOT NULL) AS batt_first_ms, "
                + "MAX(ts_ms) FILTER (WHERE batt IS NOT NULL) AS batt_last_ms, "
                + "AVG(est_rt) FILTER (WHERE est_rt IS NOT NULL AND est_rt > 0) AS avg_rt, "
                + "COUNT(*) FILTER (WHERE stab_s IS NOT NULL AND stab_s > 0) AS stab_cnt, "
                + "APPROX_QUANTILE(stab_s, 0.50) FILTER (WHERE stab_s IS NOT NULL AND stab_s > 0) AS stab_p50, "
                + "APPROX_QUANTILE(stab_s, 0.95) FILTER (WHERE stab_s IS NOT NULL AND stab_s > 0) AS stab_p95, "
                + "COUNT(*) FILTER (WHERE lock_lost) AS lock_loss_cnt, "
                + "AVG(k40) FILTER (WHERE k40 IS NOT NULL) AS avg_k40, "
                + "AVG(fwhm) FILTER (WHERE fwhm IS NOT NULL AND fwhm > 0) AS avg_fwhm, "
                + "MAX(abs(rtc_skew)) FILTER (WHERE rtc_skew IS NOT NULL) AS max_rtc, "
                + "COUNT(*) FILTER (WHERE gps_valid IS NOT NULL OR (lat IS NOT NULL AND lon IS NOT NULL)) AS gps_total, "
                + "COUNT(*) FILTER (WHERE gps_valid = false OR (gps_valid IS NULL AND lat = 0.0 AND lon = 0.0)) AS gps_lost, "
                + "MAX(fw) FILTER (WHERE fw IS NOT NULL AND length(trim(fw)) > 0) AS latest_fw "
                + "FROM m GROUP BY datastream_id, hr ORDER BY datastream_id, hr";

        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                StreamDescriptor sd = streams.get(rs.getLong(1));
                long hr = rs.getLong(2);
                acc.observationsScanned += rs.getLong(3);
                if (sd == null) continue;
                MobileHourBuilder mb = acc.getOrCreateMobileHour(sd, hr);

                Double bMin = getNullableDouble(rs, 4);
                Double bMax = getNullableDouble(rs, 5);
                Double bFirst = getNullableDouble(rs, 6);
                Double bLast = getNullableDouble(rs, 7);
                Long bFirstMs = getNullableLong(rs, 8);
                Long bLastMs = getNullableLong(rs, 9);
                Double estRt = getNullableDouble(rs, 10);

                if (bMin != null) mb.batteryMinPct = mb.batteryMinPct == null ? bMin : Math.min(mb.batteryMinPct, bMin);
                if (bMax != null) mb.batteryMaxPct = mb.batteryMaxPct == null ? bMax : Math.max(mb.batteryMaxPct, bMax);
                if (estRt != null && estRt > 0.0) {
                    mb.estimatedFullRuntimeMin = estRt;
                } else if (mb.estimatedFullRuntimeMin == null && bFirst != null && bLast != null
                        && bFirstMs != null && bLastMs != null) {
                    double deltaPct = bFirst - bLast;
                    double deltaMin = (bLastMs - bFirstMs) / 60_000.0;
                    if (deltaPct >= 3.0 && deltaMin >= 5.0) {
                        double derived = Math.max(30.0, Math.min(1440.0, deltaMin * (100.0 / deltaPct)));
                        mb.estimatedFullRuntimeMin = SubsystemHealthModels.round1(derived);
                    }
                }

                int stabCnt = rs.getInt(11);
                Double stabP50 = getNullableDouble(rs, 12);
                Double stabP95 = getNullableDouble(rs, 13);
                if (stabCnt > 0 && stabP50 != null && stabP95 != null) {
                    mb.mergeStabQuantiles(stabCnt, stabP50, stabP95);
                }
                mb.lockLossCount += rs.getInt(14);
                Double k40 = getNullableDouble(rs, 15);
                if (k40 != null) mb.k40DriftPct = k40;
                Double fwhm = getNullableDouble(rs, 16);
                if (fwhm != null) mb.fwhmPct = fwhm;
                Double rtc = getNullableDouble(rs, 17);
                if (rtc != null) {
                    mb.rtcSkewMaxSec = mb.rtcSkewMaxSec == null ? rtc : Math.max(mb.rtcSkewMaxSec, rtc);
                }
                mb.gpsFixSamples += rs.getInt(18);
                mb.gpsFixLostSamples += rs.getInt(19);
                String fw = rs.getString(20);
                if (fw != null && !fw.isBlank()) {
                    mb.firmwareVersion = fw.trim();
                }
            }
        }
    }

    // =========================================================================
    // Per-Month Bounded Accumulator (Freed Immediately After Flushing Month)
    // =========================================================================
    private static final class MonthAccumulator {
        private final Instant monthStart;
        private final Instant monthEnd;
        private final Map<Long, StreamDescriptor> streams;
        private final long eventSeedCutoffMs;

        long observationsScanned = 0L;
        private final Map<String, LaneMonthState> laneStates = new LinkedHashMap<>();
        private final Map<String, TreeMap<Long, LaneHourBuilder>> laneHours = new LinkedHashMap<>();
        private final Map<String, TreeMap<Long, MobileHourBuilder>> mobileHours = new LinkedHashMap<>();
        private final Set<String> lanesWithSpeedStream = new HashSet<>();
        private final List<DisconnectEvent> recentDisconnects = new ArrayList<>();
        private final List<TamperEvent> recentTampers = new ArrayList<>();

        MonthAccumulator(Instant monthStart, Instant monthEnd, Map<Long, StreamDescriptor> streams, long eventSeedCutoffMs) {
            this.monthStart = monthStart;
            this.monthEnd = monthEnd;
            this.streams = streams;
            this.eventSeedCutoffMs = eventSeedCutoffMs;
        }

        void markLanesWithSpeedStream(Set<String> laneUids) {
            lanesWithSpeedStream.addAll(laneUids);
        }

        LaneMonthState getOrCreateLaneState(StreamDescriptor sd) {
            return laneStates.computeIfAbsent(sd.targetUid(), k -> {
                LaneMonthState s = new LaneMonthState();
                s.laneUid = sd.targetUid();
                s.laneLabel = BuiltInRuleHelpers.safeLabel(sd.targetLabel(), sd.targetUid());
                s.equipmentFamily = nonBlankOr(sd.equipmentFamily(), "GENERIC_RPM");
                s.driverModel = nonBlankOr(sd.driverModel(), "");
                s.operationalView = nonBlankOr(sd.operationalView(), "");
                return s;
            });
        }

        LaneHourBuilder getOrCreateLaneHour(StreamDescriptor sd, long hourSec) {
            LaneMonthState st = getOrCreateLaneState(sd);
            return laneHours.computeIfAbsent(sd.targetUid(), k -> new TreeMap<>())
                    .computeIfAbsent(hourSec, h -> new LaneHourBuilder(h, st));
        }

        MobileHourBuilder getOrCreateMobileHour(StreamDescriptor sd, long hourSec) {
            return mobileHours.computeIfAbsent(sd.targetUid(), k -> new TreeMap<>())
                    .computeIfAbsent(hourSec, h -> new MobileHourBuilder(
                            h, sd.targetUid(), BuiltInRuleHelpers.safeLabel(sd.targetLabel(), sd.targetUid()),
                            nonBlankOr(sd.driverModel(), "RS-350"),
                            nonBlankOr(sd.firmwareVersion(), "unknown"),
                            nonBlankOr(sd.equipmentFamily(), "MOBILE_SPECTROSCOPIC")));
        }

        void recordGammaThreshold(StreamDescriptor sd, long hourSec, double threshold) {
            LaneHourBuilder hb = getOrCreateLaneHour(sd, hourSec);
            hb.latestGammaThreshold = threshold;
            getOrCreateLaneState(sd).latestGammaThreshold = threshold;
        }

        void recordGammaAlarmPeak(StreamDescriptor sd, long hourSec, double maxGamma) {
            LaneHourBuilder hb = getOrCreateLaneHour(sd, hourSec);
            hb.gammaAlarmPeaks.add(maxGamma);
        }

        void applyTamperTransition(StreamDescriptor sd, long tsMs, boolean tamperActive) {
            LaneMonthState st = getOrCreateLaneState(sd);
            long hrSec = Math.floorDiv(tsMs / 1000L, 3600L) * 3600L;
            LaneHourBuilder hb = getOrCreateLaneHour(sd, hrSec);
            if (tamperActive && !st.tamperActive) {
                st.tamperActive = true;
                st.tamperSinceMs = tsMs;
                hb.tamperTransitionCount++;
                hb.addFaultTick(Instant.ofEpochMilli(tsMs), "TAMPER", Severity.ADVISORY.name());
                if (tsMs >= eventSeedCutoffMs) {
                    recentTampers.add(new TamperEvent(tsMs, st.laneUid, st.laneLabel, 0L));
                }
            } else if (!tamperActive && st.tamperActive) {
                long startMs = st.tamperSinceMs > 0L ? st.tamperSinceMs : tsMs;
                long dwellSec = Math.max(1L, (tsMs - startMs) / 1000L);
                creditActiveTamperInterval(sd, startMs, tsMs);
                hb.tamperDwellP50.accept(dwellSec);
                if (tsMs >= eventSeedCutoffMs) {
                    recentTampers.add(new TamperEvent(tsMs, st.laneUid, st.laneLabel, dwellSec));
                }
                st.tamperActive = false;
                st.tamperSinceMs = 0L;
            }
        }

        void applyConnectionTransition(StreamDescriptor sd, long tsMs, boolean connected) {
            long hrSec = Math.floorDiv(tsMs / 1000L, 3600L) * 3600L;
            if (sd.targetType() == TargetType.MOBILE_DEVICE) {
                MobileHourBuilder mb = getOrCreateMobileHour(sd, hrSec);
                if (!connected) {
                    mb.disconnectCount++;
                    mb.offlineSeconds += 30;
                }
                return;
            }
            LaneMonthState st = getOrCreateLaneState(sd);
            LaneHourBuilder hb = getOrCreateLaneHour(sd, hrSec);
            if (sd.targetType() == TargetType.LANE_CAMERA) {
                if (!connected && st.cameraOnline) {
                    st.cameraOnline = false;
                    st.cameraOfflineSinceMs = tsMs;
                    hb.cameraDisconnectCount++;
                    hb.addFaultTick(Instant.ofEpochMilli(tsMs), "CAMERA_DOWN", Severity.MAINTENANCE.name());
                } else if (connected && !st.cameraOnline) {
                    long startMs = st.cameraOfflineSinceMs > 0L ? st.cameraOfflineSinceMs : tsMs;
                    creditOfflineInterval(sd, startMs, tsMs, true);
                    st.cameraOnline = true;
                    st.cameraOfflineSinceMs = 0L;
                }
            } else {
                if (!connected && st.rpmOnline) {
                    st.rpmOnline = false;
                    st.rpmOfflineSinceMs = tsMs;
                    hb.rpmDisconnectCount++;
                    hb.addFaultTick(Instant.ofEpochMilli(tsMs), "RPM_OFFLINE", Severity.MAINTENANCE.name());
                    if (st.tamperActive && st.tamperSinceMs > 0L && tsMs > st.tamperSinceMs) {
                        // Credit sustained tamper seconds up to the moment RPM dropped offline (battery depletion)
                        creditActiveTamperInterval(sd, st.tamperSinceMs, tsMs);
                        st.tamperCreditedUpToMs = tsMs;
                        double elapsedMin = (tsMs - st.tamperSinceMs) / 60_000.0;
                        if (elapsedMin >= 1.0 && elapsedMin <= 720.0) {
                            hb.tamperToOfflineMinutes = hb.tamperToOfflineMinutes == null
                                    ? elapsedMin
                                    : Math.min(hb.tamperToOfflineMinutes, elapsedMin);
                        }
                    }
                    if (tsMs >= eventSeedCutoffMs) {
                        recentDisconnects.add(new DisconnectEvent(tsMs, st.laneUid, st.laneLabel, 1L));
                    }
                } else if (connected && !st.rpmOnline) {
                    long startMs = st.rpmOfflineSinceMs > 0L ? st.rpmOfflineSinceMs : tsMs;
                    creditOfflineInterval(sd, startMs, tsMs, false);
                    st.rpmOnline = true;
                    st.rpmOfflineSinceMs = 0L;
                }
            }
        }

        private void creditActiveTamperInterval(StreamDescriptor sd, long startMs, long endMs) {
            LaneMonthState st = getOrCreateLaneState(sd);
            long effStart = Math.max(startMs, st.tamperCreditedUpToMs);
            if (endMs <= effStart) {
                return;
            }
            long curSec = effStart / 1000L;
            long endSec = Math.max(curSec + 1L, endMs / 1000L);
            long monthStartSec = monthStart.getEpochSecond();
            long monthEndSec = monthEnd.getEpochSecond();
            curSec = Math.max(curSec, monthStartSec);
            endSec = Math.min(endSec, monthEndSec);
            int guard = 0;
            while (curSec < endSec && guard++ < 760) {
                long hrSec = Math.floorDiv(curSec, 3600L) * 3600L;
                long nextHrSec = hrSec + 3600L;
                long segSec = Math.min(endSec, nextHrSec) - curSec;
                if (segSec > 0L) {
                    LaneHourBuilder hb = getOrCreateLaneHour(sd, hrSec);
                    hb.tamperActiveSeconds = Math.min(3600, hb.tamperActiveSeconds + (int) segSec);
                }
                curSec = Math.min(endSec, nextHrSec);
            }
            st.tamperCreditedUpToMs = Math.max(st.tamperCreditedUpToMs, endMs);
        }

        private void creditOfflineInterval(StreamDescriptor sd, long startMs, long endMs, boolean isCamera) {
            if (endMs <= startMs) {
                return;
            }
            long curSec = startMs / 1000L;
            long endSec = Math.max(curSec + 1L, endMs / 1000L);
            long monthStartSec = monthStart.getEpochSecond();
            long monthEndSec = monthEnd.getEpochSecond();
            curSec = Math.max(curSec, monthStartSec);
            endSec = Math.min(endSec, monthEndSec);
            int guard = 0;
            while (curSec < endSec && guard++ < 760) {
                long hrSec = Math.floorDiv(curSec, 3600L) * 3600L;
                long nextHrSec = hrSec + 3600L;
                long segSec = Math.min(endSec, nextHrSec) - curSec;
                if (segSec > 0L) {
                    LaneHourBuilder hb = getOrCreateLaneHour(sd, hrSec);
                    if (isCamera) {
                        hb.cameraOfflineSeconds = Math.min(3600, hb.cameraOfflineSeconds + (int) segSec);
                    } else {
                        hb.rpmOfflineSeconds = Math.min(3600, hb.rpmOfflineSeconds + (int) segSec);
                    }
                }
                curSec = Math.min(endSec, nextHrSec);
            }
        }

        void trackDailyOccupancyCounter(StreamDescriptor sd, Instant ts, int counter) {
            LaneMonthState st = getOrCreateLaneState(sd);
            long hrSec = SubsystemHealthModels.truncateToUtcHourSec(ts);
            LaneHourBuilder hb = getOrCreateLaneHour(sd, hrSec);
            LocalDate curDate = ts.atZone(ZoneOffset.UTC).toLocalDate();
            double distMin = minutesFromUtcMidnight(ts);
            if (st.lastDailyOccupancyCounter != null && st.lastDailyOccupancyDateUtc != null) {
                boolean sameDay = curDate.equals(st.lastDailyOccupancyDateUtc);
                // Only same-day counter resets reveal mid-day power cycles (>120 min from UTC midnight)
                // or skewed controller midnight rollovers (15..120 min from UTC midnight). Seeing counter <= 1
                // on the first vehicle of a brand-new UTC day at 00:24 UTC is normal light traffic, NOT skew.
                if (sameDay && counter < st.lastDailyOccupancyCounter && counter <= 1) {
                    if (distMin > 120.0) {
                        recordUnexpectedPowerCycle(st, hb, ts);
                    } else if (distMin > 15.0 && st.lastDailyOccupancyCounter >= 2) {
                        hb.controllerClockSkewMinutes = maxNullable(hb.controllerClockSkewMinutes, distMin);
                    }
                }
            }
            st.lastDailyOccupancyCounter = counter;
            st.lastDailyOccupancyDateUtc = curDate;
        }

        void applySetupGammaJson(StreamDescriptor sd, Instant ts, String rawJson) {
            try {
                JsonObject obj = JsonParser.parseString(rawJson).getAsJsonObject();
                LaneMonthState st = getOrCreateLaneState(sd);
                LaneHourBuilder hb = getOrCreateLaneHour(sd, SubsystemHealthModels.truncateToUtcHourSec(ts));
                int highBg = (int) Math.round(jsonDouble(obj, "highBackgroundFault", 0.0));
                int lowBg = (int) Math.round(jsonDouble(obj, "lowBackgroundFault", 0.0));
                int holdin = (int) Math.round(jsonDouble(obj, "occupancyHoldin", 0.0));
                double nSigma = jsonDouble(obj, "nSigma", 0.0);
                String detectors = jsonString(obj, "detectorsOnLine", jsonString(obj, "detectors", ""));
                double cLld = jsonDouble(obj, "masterLowerLevelDiscriminator", jsonDouble(obj, "controlLLD", 0.0));
                double cUld = jsonDouble(obj, "masterUpperLevelDiscriminator", jsonDouble(obj, "controlULD", 0.0));
                double sLld = jsonDouble(obj, "slaveLevelLowerDiscriminator", jsonDouble(obj, "slaveLLD", 0.0));
                double sUld = jsonDouble(obj, "slaveLevelUpperDiscriminator", jsonDouble(obj, "slaveULD", 0.0));
                int bgTime = (int) Math.round(jsonDouble(obj, "backgroundTime", 0.0));
                double bgSigma = jsonDouble(obj, "backgroundSigma", 0.0);

                applySg1(st, hb, ts, highBg, lowBg, holdin, nSigma);
                applySg2(st, hb, ts, detectors, cLld, cUld);
                applySg3(st, hb, ts, sLld, sUld, bgTime, bgSigma);
            } catch (Exception ignored) {
            }
        }

        void applySetupNeutronJson(StreamDescriptor sd, Instant ts, String rawJson) {
            try {
                JsonObject obj = JsonParser.parseString(rawJson).getAsJsonObject();
                LaneMonthState st = getOrCreateLaneState(sd);
                LaneHourBuilder hb = getOrCreateLaneHour(sd, SubsystemHealthModels.truncateToUtcHourSec(ts));
                int highBg = (int) Math.round(jsonDouble(obj, "highBackgroundFault", 0.0));
                double alpha = jsonDouble(obj, "alpha", 0.0);
                double zMax = jsonDouble(obj, "zmax", 0.0);
                int bgTime = (int) Math.round(jsonDouble(obj, "backgroundTime", 0.0));
                double cLld = jsonDouble(obj, "masterLowerLevelDiscriminator", jsonDouble(obj, "controlLLD", 0.0));
                double cUld = jsonDouble(obj, "masterUpperLevelDiscriminator", jsonDouble(obj, "controlULD", 0.0));
                double sLld = jsonDouble(obj, "slaveLevelLowerDiscriminator", jsonDouble(obj, "slaveLLD", 0.0));
                double sUld = jsonDouble(obj, "slaveLevelUpperDiscriminator", jsonDouble(obj, "slaveULD", 0.0));
                applySn1(st, hb, ts, highBg, alpha, zMax, bgTime);
                applySn2(st, hb, ts, cLld, cUld, sLld, sUld);
            } catch (Exception ignored) {
            }
        }

        void applyDailyFileLine(StreamDescriptor sd, Instant ts, String csvLine) {
            if (csvLine == null || csvLine.isBlank()) return;
            String[] tokens = csvLine.split(",");
            if (tokens.length < 2) return;
            String msgType = tokens[0].trim().toUpperCase(Locale.ROOT);
            LaneMonthState st = getOrCreateLaneState(sd);
            LaneHourBuilder hb = getOrCreateLaneHour(sd, SubsystemHealthModels.truncateToUtcHourSec(ts));
            try {
                switch (msgType) {
                    case "SG1" -> {
                        if (tokens.length >= 6) {
                            applySg1(st, hb, ts, Integer.parseInt(tokens[1].trim()),
                                    Integer.parseInt(tokens[2].trim()),
                                    Integer.parseInt(tokens[4].trim()),
                                    Double.parseDouble(tokens[5].trim()));
                        }
                    }
                    case "SG2" -> {
                        if (tokens.length >= 4) {
                            applySg2(st, hb, ts, tokens[1].trim(),
                                    Double.parseDouble(tokens[2].trim()),
                                    Double.parseDouble(tokens[3].trim()));
                        }
                    }
                    case "SG3" -> {
                        if (tokens.length >= 5) {
                            applySg3(st, hb, ts, Double.parseDouble(tokens[1].trim()),
                                    Double.parseDouble(tokens[2].trim()),
                                    Integer.parseInt(tokens[3].trim()),
                                    Double.parseDouble(tokens[4].trim()));
                        }
                    }
                    case "SN1" -> {
                        if (tokens.length >= 7) {
                            applySn1(st, hb, ts, Integer.parseInt(tokens[1].trim()),
                                    Double.parseDouble(tokens[3].trim()),
                                    Double.parseDouble(tokens[4].trim()),
                                    Integer.parseInt(tokens[6].trim()));
                        }
                    }
                    case "SN2" -> {
                        if (tokens.length >= 5) {
                            applySn2(st, hb, ts, Double.parseDouble(tokens[1].trim()),
                                    Double.parseDouble(tokens[2].trim()),
                                    Double.parseDouble(tokens[3].trim()),
                                    Double.parseDouble(tokens[4].trim()));
                        }
                    }
                    case "GX" -> trackDailyOccupancyCounter(sd, ts, Integer.parseInt(tokens[1].trim()));
                    default -> {}
                }
            } catch (NumberFormatException ignored) {
            }
        }

        /**
         * Ingests a single raw hot PostgreSQL observation row into the month accumulator.
         */
        void ingestHotRow(long dsId, Instant ts, String rawJson) {
            if (ts == null || rawJson == null || rawJson.isBlank()) return;
            if (ts.isBefore(monthStart) || !ts.isBefore(monthEnd)) return;
            StreamDescriptor sd = streams.get(dsId);
            if (sd == null || sd.targetType() == TargetType.IGNORE || sd.outputName() == null) return;
            try {
                JsonObject obj = JsonParser.parseString(rawJson).getAsJsonObject();
                long hrSec = SubsystemHealthModels.truncateToUtcHourSec(ts);
                String out = sd.outputName().trim();
                if (sd.targetType() == TargetType.MOBILE_DEVICE) {
                    if ("connectionStatus".equalsIgnoreCase(out)) {
                        Boolean conn = jsonBoolNullable(obj, "isConnected", jsonBoolNullable(obj, "connected", null));
                        if (conn != null) applyConnectionTransition(sd, ts.toEpochMilli(), conn);
                    } else {
                        MobileHourBuilder mb = getOrCreateMobileHour(sd, hrSec);
                        Double batt = jsonDoubleNullable(obj, "batteryCharge", jsonDoubleNullable(obj, "batteryChargePct", null));
                        if (batt != null) {
                            mb.batteryMinPct = mb.batteryMinPct == null ? batt : Math.min(mb.batteryMinPct, batt);
                            mb.batteryMaxPct = mb.batteryMaxPct == null ? batt : Math.max(mb.batteryMaxPct, batt);
                        }
                        Double estRt = jsonDoubleNullable(obj, "estimatedFullRuntimeMin", null);
                        if (estRt != null && estRt > 0.0) mb.estimatedFullRuntimeMin = estRt;
                        Double stab = jsonDoubleNullable(obj, "coldStartStabSec", null);
                        if (stab != null && stab > 0.0) mb.mergeStabQuantiles(1, stab, stab);
                        if (Boolean.TRUE.equals(jsonBoolNullable(obj, "stabilizationLockLost", false))) mb.lockLossCount++;
                        Double k40 = jsonDoubleNullable(obj, "k40PeakDriftPct", null);
                        if (k40 != null) mb.k40DriftPct = k40;
                        Double fwhm = jsonDoubleNullable(obj, "energyResolutionFwhmPct", null);
                        if (fwhm != null) mb.fwhmPct = fwhm;
                        Double rtc = jsonDoubleNullable(obj, "rtcClockSkewSec", null);
                        if (rtc != null) mb.rtcSkewMaxSec = maxNullable(mb.rtcSkewMaxSec, Math.abs(rtc));
                        Boolean gpsValid = jsonBoolNullable(obj, "gpsFixValid", null);
                        if (gpsValid != null) {
                            mb.gpsFixSamples++;
                            if (!gpsValid) mb.gpsFixLostSamples++;
                        }
                    }
                    return;
                }
                if (sd.targetType() == TargetType.LANE_CAMERA) {
                    if ("connectionStatus".equalsIgnoreCase(out)) {
                        Boolean conn = jsonBoolNullable(obj, "isConnected", jsonBoolNullable(obj, "connected", null));
                        if (conn != null) applyConnectionTransition(sd, ts.toEpochMilli(), conn);
                    }
                    return;
                }
                switch (out) {
                    case "gammaCounts" -> {
                        LaneHourBuilder hb = getOrCreateLaneHour(sd, hrSec);
                        String st = jsonString(obj, "alarmState", "BACKGROUND").toUpperCase(Locale.ROOT);
                        if (st.contains("GAMMA HIGH")) {
                            hb.gammaHighCount++;
                            hb.addFaultTick(ts, "GAMMA_HIGH", Severity.ADVISORY.name());
                        } else if (st.contains("GAMMA LOW")) {
                            hb.gammaLowCount++;
                            hb.addFaultTick(ts, "GAMMA_LOW", Severity.MAINTENANCE.name());
                        } else if (!st.contains("ALARM")) {
                            Double gross = jsonDoubleNullable(obj, "gammaGrossCount", null);
                            if (gross != null && gross >= 0.0) {
                                hb.gammaAcc.accept(gross);
                                hb.mergeGammaQuantiles(1L, gross, gross);
                            }
                            for (int c = 0; c < 4; c++) {
                                Double ch = jsonDoubleNullable(obj, "gammaCount" + (c + 1),
                                        jsonDoubleNullable(obj, "gammaCountPerInterval" + (c + 1), null));
                                if (ch != null && Double.isFinite(ch) && ch >= 0.0) {
                                    hb.hasGammaChannels = true;
                                    double prevMean = hb.gammaChAcc[c].mean();
                                    long prevCnt = hb.gammaChAcc[c].count();
                                    hb.gammaChAcc[c].accept(ch);
                                    if (prevCnt >= 5L && prevMean > 5.0) {
                                        double highThresh = SubsystemHealthEvaluator.gammaBidirectionalHighThreshold(prevMean);
                                        double lowThresh = SubsystemHealthEvaluator.gammaBidirectionalLowThreshold(prevMean);
                                        if (ch > highThresh) hb.gammaChHighSpikeSeen[c] = true;
                                        if (ch < lowThresh) hb.gammaChLowSpikeSeen[c] = true;
                                        if (hb.gammaChHighSpikeSeen[c] && hb.gammaChLowSpikeSeen[c]) {
                                            hb.gammaChBidirectionalSpikes[c]++;
                                            hb.gammaChHighSpikeSeen[c] = false;
                                            hb.gammaChLowSpikeSeen[c] = false;
                                        }
                                    }
                                }
                            }
                        }
                    }
                    case "gammaThreshold" -> {
                        Double thr = jsonDoubleNullable(obj, "threshold", null);
                        if (thr != null && thr > 0.0) recordGammaThreshold(sd, hrSec, thr);
                    }
                    case "neutronCounts" -> {
                        LaneHourBuilder hb = getOrCreateLaneHour(sd, hrSec);
                        String st = jsonString(obj, "alarmState", "BACKGROUND").toUpperCase(Locale.ROOT);
                        if (st.contains("NEUTRON HIGH")) {
                            hb.neutronHighCount++;
                        } else if (!st.contains("ALARM")) {
                            Double gross = jsonDoubleNullable(obj, "neutronGrossCount", null);
                            if (gross != null && gross >= 0.0) {
                                hb.neutronAcc.accept(gross);
                                hb.mergeNeutronQuantiles(1L, gross, gross);
                            }
                            double[] ch = new double[4];
                            boolean anyCh = false;
                            for (int c = 0; c < 4; c++) {
                                Double v = jsonDoubleNullable(obj, "neutronCount" + (c + 1), null);
                                if (v != null && v >= 0.0) {
                                    anyCh = true;
                                    ch[c] = v;
                                    hb.neutronChAcc[c].accept(v);
                                }
                            }
                            if (anyCh) {
                                hb.hasNeutronChannels = true;
                                for (int c = 0; c < 4; c++) {
                                    double sibAvg = (ch[(c + 1) % 4] + ch[(c + 2) % 4] + ch[(c + 3) % 4]) / 3.0;
                                    if (ch[c] >= SubsystemHealthEvaluator.neutronSingleChannelSpikeThreshold(sibAvg)) {
                                        hb.neutronChSpikes[c]++;
                                    }
                                }
                            }
                        }
                    }
                    case "occupancy" -> {
                        LaneHourBuilder hb = getOrCreateLaneHour(sd, hrSec);
                        hb.occupancyCount++;
                        boolean gAl = Boolean.TRUE.equals(jsonBoolNullable(obj, "gammaAlarm", false));
                        boolean nAl = Boolean.TRUE.equals(jsonBoolNullable(obj, "neutronAlarm", false));
                        if (gAl) {
                            hb.gammaAlarmCount++;
                            Double maxG = jsonDoubleNullable(obj, "maxGamma", jsonDoubleNullable(obj, "maxGammaCount", null));
                            if (maxG != null && maxG > 0.0) recordGammaAlarmPeak(sd, hrSec, maxG);
                        }
                        if (nAl) hb.neutronAlarmCount++;
                        if (gAl && nAl) hb.gammaAndNeutronAlarmCount++;
                        double dur = parseOccupancyDurationSeconds(obj);
                        if (dur > 0.0 && dur < 1.0) {
                            hb.ghostOccupancyLt1s++;
                            hb.addFaultTick(ts, "GHOST_OCC", Severity.ADVISORY.name());
                        }
                        Double occNum = jsonDoubleNullable(obj, "occupancyCount", null);
                        if (occNum != null && occNum >= 0.0) {
                            trackDailyOccupancyCounter(sd, ts, (int) Math.round(occNum));
                        }
                    }
                    case "speed" -> {
                        lanesWithSpeedStream.add(sd.targetUid());
                        LaneHourBuilder hb = getOrCreateLaneHour(sd, hrSec);
                        Double spd = jsonDoubleNullable(obj, "speedKPH", jsonDoubleNullable(obj, "speedKph", null));
                        if (spd == null) {
                            Double mph = jsonDoubleNullable(obj, "speedMPH", null);
                            if (mph != null) spd = mph * 1.60934;
                        }
                        if (spd == null || !Double.isFinite(spd) || spd <= 0.0) {
                            hb.explicitSpeedMissingOrZero++;
                        } else if (spd > 100.0) {
                            hb.speedArtifactGt100Count++;
                        } else {
                            int bin = Math.max(1, Math.min(100, (int) Math.round(spd)));
                            hb.speedHistogramKph[bin]++;
                            hb.speedSampleCount++;
                            if (spd > 8.0) {
                                hb.speedAbove8KphCount++;
                            }
                        }
                    }
                    case "tamper" -> {
                        Boolean tAct = jsonBoolNullable(obj, "tamperStatus",
                                jsonBoolNullable(obj, "tamperState", jsonBoolNullable(obj, "tamper", null)));
                        if (tAct != null) applyTamperTransition(sd, ts.toEpochMilli(), tAct);
                    }
                    case "connectionStatus" -> {
                        Boolean conn = jsonBoolNullable(obj, "isConnected", jsonBoolNullable(obj, "connected", null));
                        if (conn != null) applyConnectionTransition(sd, ts.toEpochMilli(), conn);
                    }
                    case "setupGamma" -> applySetupGammaJson(sd, ts, rawJson);
                    case "setupNeutron" -> applySetupNeutronJson(sd, ts, rawJson);
                    case "dailyFile" -> applyDailyFileLine(sd, ts,
                            jsonString(obj, "rapiscanMessage", jsonString(obj, "rpmMessage", "")));
                    case "vehicleOcr" -> {
                        LaneHourBuilder hb = getOrCreateLaneHour(sd, hrSec);
                        hb.ocrAttemptCount++;
                        Double conf = jsonDoubleNullable(obj, "confidence", 0.0);
                        String val = jsonString(obj, "value", jsonString(obj, "normalizedValue", ""));
                        if (conf != null && conf > 0.0 && !val.isBlank()) {
                            hb.ocrSuccessCount++;
                        }
                        if (conf != null && conf >= 0.0) {
                            hb.mergeOcrConfidence(1, conf);
                        }
                    }
                    default -> {}
                }
            } catch (Exception ignored) {
            }
        }

        MonthResult finish() {
            // Finalize per-lane cross-hour EMA suppression dips, sub-threshold gamma alarms, and missing speed
            List<LaneHourRollup> outLanes = new ArrayList<>();
            for (Map.Entry<String, TreeMap<Long, LaneHourBuilder>> entry : laneHours.entrySet()) {
                String laneUid = entry.getKey();
                LaneMonthState st = laneStates.get(laneUid);
                boolean hasSpeedStream = lanesWithSpeedStream.contains(laneUid);
                double runningEmaBg = 0.0;
                double runningThreshold = st != null ? st.latestGammaThreshold : 0.0;

                for (LaneHourBuilder hb : entry.getValue().values()) {
                    if (hb.latestGammaThreshold != null && hb.latestGammaThreshold > 0.0) {
                        runningThreshold = hb.latestGammaThreshold;
                    }
                    if (hb.gammaAcc.count() > 0L && hb.gammaAcc.mean() > 0.0) {
                        double hrNom = hb.effectiveGammaP50() > 0.0 ? hb.effectiveGammaP50() : hb.gammaAcc.mean();
                        if (runningEmaBg > 10.0 && hb.bgSuppressionDipCount == 0
                                && hb.gammaAcc.min() > 0.0 && hb.gammaAcc.min() <= runningEmaBg * 0.90) {
                            hb.bgSuppressionDipCount++;
                        }
                        if (runningEmaBg <= 0.0) {
                            runningEmaBg = hrNom;
                        } else if (hrNom > runningEmaBg * 0.85 && hrNom < runningEmaBg * 1.15) {
                            runningEmaBg = 0.80 * runningEmaBg + 0.20 * hrNom;
                        }
                    }
                    if (!hb.gammaAlarmPeaks.isEmpty()) {
                        double nomThr = runningThreshold > 0.0
                                ? runningThreshold
                                : (runningEmaBg > 0.0 ? runningEmaBg + 4.0 * Math.sqrt(runningEmaBg) : 0.0);
                        if (nomThr > 0.0) {
                            for (double peak : hb.gammaAlarmPeaks) {
                                if (peak > 0.0 && peak < nomThr) {
                                    hb.subThresholdGammaAlarmCount++;
                                }
                            }
                        }
                    }
                    if (hasSpeedStream && hb.occupancyCount > 0) {
                        int observedSpeeds = hb.speedSampleCount + hb.speedArtifactGt100Count;
                        hb.speedMissingOrZero = Math.max(hb.explicitSpeedMissingOrZero,
                                Math.max(0, hb.occupancyCount - observedSpeeds));
                    } else {
                        hb.speedMissingOrZero = hb.explicitSpeedMissingOrZero;
                    }
                    outLanes.add(hb.toRollup());
                }
            }

            List<MobileHourRollup> outMobiles = new ArrayList<>();
            for (TreeMap<Long, MobileHourBuilder> series : mobileHours.values()) {
                for (MobileHourBuilder mb : series.values()) {
                    outMobiles.add(mb.toRollup());
                }
            }
            return new MonthResult(outLanes, outMobiles, recentDisconnects, recentTampers, observationsScanned);
        }

        // Exact mirror of SubsystemHealthManager setup snapshot tracking
        private void applySg1(LaneMonthState st, LaneHourBuilder hb, Instant ts,
                              int highBg, int lowBg, int holdin, double nSigma) {
            boolean hadBaseline = st.hasSg1Snapshot;
            List<String> diffs = new ArrayList<>();
            if (hadBaseline) {
                if (st.sgHighBg != highBg) diffs.add("GH_fault " + st.sgHighBg + "->" + highBg);
                if (st.sgLowBg != lowBg) diffs.add("GL_fault " + st.sgLowBg + "->" + lowBg);
                if (st.sgHoldin != holdin) diffs.add("holdIn " + st.sgHoldin + "->" + holdin);
                if (Math.abs(st.sgNSigma - nSigma) > 1e-4) {
                    diffs.add(String.format(Locale.US, "nSigma %.2f->%.2f", st.sgNSigma, nSigma));
                }
            }
            st.hasSg1Snapshot = true;
            st.sgHighBg = highBg;
            st.sgLowBg = lowBg;
            st.sgHoldin = holdin;
            st.sgNSigma = nSigma;
            recordSetupTimingAndDiffs(st, hb, ts, hadBaseline, diffs, false);
        }

        private void applySg2(LaneMonthState st, LaneHourBuilder hb, Instant ts,
                              String detectorsMask, double cLld, double cUld) {
            String normMask = detectorsMask != null ? detectorsMask.trim() : "";
            boolean hadBaseline = st.hasSg2Snapshot;
            boolean maskDropped = false;
            List<String> diffs = new ArrayList<>();
            if (hadBaseline) {
                if (!normMask.isEmpty() && !Objects.equals(st.sgDetectors, normMask)) {
                    diffs.add("detectors " + st.sgDetectors + "->" + normMask);
                    maskDropped = detectorMaskDroppedActiveChannel(st.sgDetectors, normMask);
                }
                if (Math.abs(st.sgControlLld - cLld) > 1e-4) {
                    diffs.add(String.format(Locale.US, "ctrlLLD %.3f->%.3f", st.sgControlLld, cLld));
                }
                if (Math.abs(st.sgControlUld - cUld) > 1e-4) {
                    diffs.add(String.format(Locale.US, "ctrlULD %.3f->%.3f", st.sgControlUld, cUld));
                }
            }
            st.hasSg2Snapshot = true;
            if (!normMask.isEmpty()) {
                st.sgDetectors = normMask;
                hb.latestDetectorMask = normMask;
            }
            st.sgControlLld = cLld;
            st.sgControlUld = cUld;
            recordSetupTimingAndDiffs(st, hb, ts, hadBaseline, diffs, maskDropped);
        }

        private void applySg3(LaneMonthState st, LaneHourBuilder hb, Instant ts,
                              double sLld, double sUld, int bgTime, double bgSigma) {
            boolean hadBaseline = st.hasSg3Snapshot;
            List<String> diffs = new ArrayList<>();
            if (hadBaseline) {
                if (Math.abs(st.sgSlaveLld - sLld) > 1e-4) {
                    diffs.add(String.format(Locale.US, "slaveLLD %.3f->%.3f", st.sgSlaveLld, sLld));
                }
                if (Math.abs(st.sgSlaveUld - sUld) > 1e-4) {
                    diffs.add(String.format(Locale.US, "slaveULD %.3f->%.3f", st.sgSlaveUld, sUld));
                }
                if (st.sgBgTime != bgTime) diffs.add("gammaBgTime " + st.sgBgTime + "->" + bgTime);
                if (Math.abs(st.sgBgSigma - bgSigma) > 1e-4) {
                    diffs.add(String.format(Locale.US, "bgSigma %.2f->%.2f", st.sgBgSigma, bgSigma));
                }
            }
            st.hasSg3Snapshot = true;
            st.sgSlaveLld = sLld;
            st.sgSlaveUld = sUld;
            st.sgBgTime = bgTime;
            st.sgBgSigma = bgSigma;
            recordSetupTimingAndDiffs(st, hb, ts, hadBaseline, diffs, false);
        }

        private void applySn1(LaneMonthState st, LaneHourBuilder hb, Instant ts,
                              int highBg, double alpha, double zMax, int bgTime) {
            boolean hadBaseline = st.hasSn1Snapshot;
            List<String> diffs = new ArrayList<>();
            if (hadBaseline) {
                if (st.snHighBg != highBg) diffs.add("NH_fault " + st.snHighBg + "->" + highBg);
                if (Math.abs(st.snAlpha - alpha) > 1e-4) {
                    diffs.add(String.format(Locale.US, "nAlpha %.2f->%.2f", st.snAlpha, alpha));
                }
                if (Math.abs(st.snZMax - zMax) > 1e-3) {
                    diffs.add(String.format(Locale.US, "nZMax %.1f->%.1f", st.snZMax, zMax));
                }
                if (st.snBgTime != bgTime) diffs.add("nBgTime " + st.snBgTime + "->" + bgTime);
            }
            st.hasSn1Snapshot = true;
            st.snHighBg = highBg;
            st.snAlpha = alpha;
            st.snZMax = zMax;
            st.snBgTime = bgTime;
            recordSetupTimingAndDiffs(st, hb, ts, hadBaseline, diffs, false);
        }

        private void applySn2(LaneMonthState st, LaneHourBuilder hb, Instant ts,
                              double cLld, double cUld, double sLld, double sUld) {
            boolean hadBaseline = st.hasSn2Snapshot;
            List<String> diffs = new ArrayList<>();
            if (hadBaseline) {
                if (Math.abs(st.snControlLld - cLld) > 1e-4) {
                    diffs.add(String.format(Locale.US, "nCtrlLLD %.3f->%.3f", st.snControlLld, cLld));
                }
                if (Math.abs(st.snControlUld - cUld) > 1e-4) {
                    diffs.add(String.format(Locale.US, "nCtrlULD %.3f->%.3f", st.snControlUld, cUld));
                }
                if (Math.abs(st.snSlaveLld - sLld) > 1e-4) {
                    diffs.add(String.format(Locale.US, "nSlaveLLD %.3f->%.3f", st.snSlaveLld, sLld));
                }
                if (Math.abs(st.snSlaveUld - sUld) > 1e-4) {
                    diffs.add(String.format(Locale.US, "nSlaveULD %.3f->%.3f", st.snSlaveUld, sUld));
                }
            }
            st.hasSn2Snapshot = true;
            st.snControlLld = cLld;
            st.snControlUld = cUld;
            st.snSlaveLld = sLld;
            st.snSlaveUld = sUld;
            recordSetupTimingAndDiffs(st, hb, ts, hadBaseline, diffs, false);
        }

        private void recordSetupTimingAndDiffs(
                LaneMonthState st, LaneHourBuilder hb, Instant ts,
                boolean hadBaseline, List<String> diffs, boolean maskDropped
        ) {
            double distMin = minutesFromUtcMidnight(ts);
            LocalDate curDate = ts.atZone(ZoneOffset.UTC).toLocalDate();
            boolean changed = !diffs.isEmpty();
            if (changed) {
                hb.setupConfigChangeCount++;
                String snippet = String.join(", ", diffs);
                if (hb.setupChangeSummary == null || hb.setupChangeSummary.isBlank()) {
                    hb.setupChangeSummary = snippet.length() > 160 ? snippet.substring(0, 160) : snippet;
                } else if (!hb.setupChangeSummary.contains(snippet) && hb.setupChangeSummary.length() < 140) {
                    String combined = hb.setupChangeSummary + "; " + snippet;
                    hb.setupChangeSummary = combined.length() > 160 ? combined.substring(0, 160) : combined;
                }
                hb.addFaultTick(ts, maskDropped ? "DETECTOR_MASK_CHANGE" : "SETUP_CHANGE",
                        maskDropped ? Severity.MAINTENANCE.name() : Severity.ADVISORY.name());
            }
            if (maskDropped) {
                hb.detectorDisabledMaskChanged++;
            }
            if (distMin <= 30.0) {
                st.lastMidnightSetupDateUtc = curDate;
                if (distMin > 15.0) {
                    hb.controllerClockSkewMinutes = maxNullable(hb.controllerClockSkewMinutes, distMin);
                }
            } else if (distMin <= 120.0 && !changed && !curDate.equals(st.lastMidnightSetupDateUtc)) {
                st.lastMidnightSetupDateUtc = curDate;
                hb.controllerClockSkewMinutes = maxNullable(hb.controllerClockSkewMinutes, distMin);
            } else if (hadBaseline && !changed) {
                recordUnexpectedPowerCycle(st, hb, ts);
            }
        }

        private void recordUnexpectedPowerCycle(LaneMonthState st, LaneHourBuilder hb, Instant ts) {
            long nowMs = ts.toEpochMilli();
            if (st.lastPowerCycleRecordedMs > 0L && Math.abs(nowMs - st.lastPowerCycleRecordedMs) <= 60_000L) {
                return;
            }
            st.lastPowerCycleRecordedMs = nowMs;
            hb.unexpectedPowerCycleCount++;
            hb.addFaultTick(ts, "POWER_CYCLE", Severity.ADVISORY.name());
        }
    }

    private static final class LaneMonthState {
        String laneUid;
        String laneLabel;
        String equipmentFamily = "GENERIC_RPM";
        String driverModel = "";
        String operationalView = "";
        boolean rpmOnline = true;
        boolean cameraOnline = true;
        boolean tamperActive = false;
        long rpmOfflineSinceMs = 0L;
        long cameraOfflineSinceMs = 0L;
        long tamperSinceMs = 0L;
        long tamperCreditedUpToMs = 0L;
        double latestGammaThreshold = 0.0;

        Integer lastDailyOccupancyCounter;
        LocalDate lastDailyOccupancyDateUtc;
        LocalDate lastMidnightSetupDateUtc;
        long lastPowerCycleRecordedMs = 0L;
        boolean hasSg1Snapshot;
        int sgHighBg;
        int sgLowBg;
        int sgHoldin;
        double sgNSigma;
        boolean hasSg2Snapshot;
        String sgDetectors;
        double sgControlLld;
        double sgControlUld;
        boolean hasSg3Snapshot;
        double sgSlaveLld;
        double sgSlaveUld;
        int sgBgTime;
        double sgBgSigma;
        boolean hasSn1Snapshot;
        int snHighBg;
        double snAlpha;
        double snZMax;
        int snBgTime;
        boolean hasSn2Snapshot;
        double snControlLld;
        double snControlUld;
        double snSlaveLld;
        double snSlaveUld;
    }

    private static final class LaneHourBuilder {
        final long bucketHourEpochSec;
        final String laneUid;
        final String laneLabel;
        final String equipmentFamily;
        final String driverModel;
        final String operationalView;

        final OnlineWelfordAccumulator gammaAcc = new OnlineWelfordAccumulator();
        long gammaQuantileWeight;
        double gammaP50WeightedSum;
        double gammaP95WeightedSum;
        final OnlineWelfordAccumulator[] gammaChAcc = new OnlineWelfordAccumulator[4];
        final int[] gammaChBidirectionalSpikes = new int[4];
        final boolean[] gammaChHighSpikeSeen = new boolean[4];
        final boolean[] gammaChLowSpikeSeen = new boolean[4];
        boolean hasGammaChannels;

        final OnlineWelfordAccumulator neutronAcc = new OnlineWelfordAccumulator();
        long neutronQuantileWeight;
        double neutronP50WeightedSum;
        double neutronP95WeightedSum;
        final OnlineWelfordAccumulator[] neutronChAcc = new OnlineWelfordAccumulator[4];
        final int[] neutronChSpikes = new int[4];
        boolean hasNeutronChannels;

        int gammaHighCount;
        int gammaLowCount;
        int neutronHighCount;
        int gammaHighQuickRecoveryCount;
        int subThresholdGammaAlarmCount;
        int bgSuppressionDipCount;
        int masterOnlyGammaInducedNeutronAlarms;
        Double latestGammaThreshold;
        final List<Double> gammaAlarmPeaks = new ArrayList<>();

        int occupancyCount;
        int gammaAlarmCount;
        int neutronAlarmCount;
        int gammaAndNeutronAlarmCount;
        int ghostOccupancyLt1s;
        int speedSampleCount;
        int explicitSpeedMissingOrZero;
        int speedMissingOrZero;
        int speedArtifactGt100Count;
        int speedAbove8KphCount;
        final int[] speedHistogramKph = new int[101];

        int tamperTransitionCount;
        int tamperActiveSeconds;
        final P2QuantileEstimator tamperDwellP50 = new P2QuantileEstimator(0.50);
        Double tamperToOfflineMinutes;

        int unexpectedPowerCycleCount;
        int setupConfigChangeCount;
        int detectorDisabledMaskChanged;
        String latestDetectorMask;
        String setupChangeSummary;
        Double controllerClockSkewMinutes;

        int rpmDisconnectCount;
        int rpmOfflineSeconds;
        int cameraDisconnectCount;
        int cameraOfflineSeconds;
        int ocrAttemptCount;
        int ocrSuccessCount;
        long ocrConfWeight;
        double ocrConfP50WeightedSum;
        final List<FaultTick> faultTicks = new ArrayList<>();

        LaneHourBuilder(long hourSec, LaneMonthState meta) {
            this.bucketHourEpochSec = hourSec;
            this.laneUid = meta.laneUid;
            this.laneLabel = meta.laneLabel;
            this.equipmentFamily = meta.equipmentFamily;
            this.driverModel = meta.driverModel;
            this.operationalView = meta.operationalView;
            for (int c = 0; c < 4; c++) {
                gammaChAcc[c] = new OnlineWelfordAccumulator();
                neutronChAcc[c] = new OnlineWelfordAccumulator();
            }
        }

        void mergeGammaQuantiles(long weight, double p50, double p95) {
            if (weight <= 0L) return;
            gammaQuantileWeight += weight;
            gammaP50WeightedSum += p50 * weight;
            gammaP95WeightedSum += p95 * weight;
        }

        double effectiveGammaP50() {
            return gammaQuantileWeight > 0L ? (gammaP50WeightedSum / gammaQuantileWeight) : gammaAcc.mean();
        }

        void mergeNeutronQuantiles(long weight, double p50, double p95) {
            if (weight <= 0L) return;
            neutronQuantileWeight += weight;
            neutronP50WeightedSum += p50 * weight;
            neutronP95WeightedSum += p95 * weight;
        }

        void mergeOcrConfidence(long weight, double p50) {
            if (weight <= 0L) return;
            ocrConfWeight += weight;
            ocrConfP50WeightedSum += p50 * weight;
        }

        void addFaultTick(Instant ts, String category, String severity) {
            if (faultTicks.size() < MAX_FAULT_TICKS_PER_HOUR) {
                faultTicks.add(new FaultTick(ts.toString(), category, severity));
            }
        }

        LaneHourRollup toRollup() {
            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = bucketHourEpochSec;
            r.bucketHourUtc = SubsystemHealthModels.hourIso(bucketHourEpochSec);
            r.laneUid = laneUid;
            r.laneLabel = laneLabel;
            r.equipmentFamily = equipmentFamily;
            r.driverModel = driverModel;
            r.operationalView = operationalView;

            r.gammaSampleCount = gammaAcc.count();
            r.gammaBgMean = gammaAcc.mean();
            r.gammaBgP50 = effectiveGammaP50();
            r.gammaBgP95 = gammaQuantileWeight > 0L ? (gammaP95WeightedSum / gammaQuantileWeight) : gammaAcc.max();
            r.gammaBgMin = gammaAcc.min();
            r.gammaBgMax = gammaAcc.max();
            r.gammaBgVariance = gammaAcc.sampleVariance();
            r.gammaFanoRatio = gammaAcc.fanoRatio();

            if (hasGammaChannels) {
                r.gammaChannelMeans = new double[4];
                r.gammaChannelMin = new double[4];
                r.gammaChannelMax = new double[4];
                r.gammaChannelFano = new double[4];
                r.gammaChannelBidirectionalSpikes = Arrays.copyOf(gammaChBidirectionalSpikes, 4);
                for (int c = 0; c < 4; c++) {
                    r.gammaChannelMeans[c] = gammaChAcc[c].mean();
                    r.gammaChannelMin[c] = gammaChAcc[c].min();
                    r.gammaChannelMax[c] = gammaChAcc[c].max();
                    r.gammaChannelFano[c] = gammaChAcc[c].fanoRatio();
                }
            }

            r.neutronSampleCount = neutronAcc.count();
            r.neutronBgMean = neutronAcc.mean();
            r.neutronBgP50 = neutronQuantileWeight > 0L ? (neutronP50WeightedSum / neutronQuantileWeight) : neutronAcc.mean();
            r.neutronBgP95 = neutronQuantileWeight > 0L ? (neutronP95WeightedSum / neutronQuantileWeight) : neutronAcc.max();
            r.neutronBgMax = neutronAcc.max();
            r.neutronBgVariance = neutronAcc.sampleVariance();
            r.neutronFanoRatio = neutronAcc.fanoRatio();

            if (hasNeutronChannels) {
                r.neutronChannelMeans = new double[4];
                r.neutronChannelMax = new double[4];
                r.neutronChannelSpikes = Arrays.copyOf(neutronChSpikes, 4);
                for (int c = 0; c < 4; c++) {
                    r.neutronChannelMeans[c] = neutronChAcc[c].mean();
                    r.neutronChannelMax[c] = neutronChAcc[c].max();
                }
            }

            r.gammaHighCount = gammaHighCount;
            r.gammaLowCount = gammaLowCount;
            r.neutronHighCount = neutronHighCount;
            r.gammaHighQuickRecoveryCount = gammaHighQuickRecoveryCount;
            r.subThresholdGammaAlarmCount = subThresholdGammaAlarmCount;
            r.bgSuppressionDipCount = bgSuppressionDipCount;
            r.masterOnlyGammaInducedNeutronAlarms = masterOnlyGammaInducedNeutronAlarms;

            r.occupancyCount = occupancyCount;
            r.gammaAlarmCount = gammaAlarmCount;
            r.neutronAlarmCount = neutronAlarmCount;
            r.gammaAndNeutronAlarmCount = gammaAndNeutronAlarmCount;
            r.ghostOccupancyLt1s = ghostOccupancyLt1s;
            r.speedSampleCount = speedSampleCount;
            r.speedMissingOrZero = speedMissingOrZero;
            r.speedArtifactGt100Count = speedArtifactGt100Count;
            r.speedAbove8KphCount = speedAbove8KphCount;

            int bestBin = -1;
            int bestCnt = 0;
            for (int kph = 1; kph <= 100; kph++) {
                if (speedHistogramKph[kph] > bestCnt) {
                    bestCnt = speedHistogramKph[kph];
                    bestBin = kph;
                }
            }
            r.speedModeKph = bestBin > 0 ? (double) bestBin : null;

            r.tamperTransitionCount = tamperTransitionCount;
            r.tamperActiveSeconds = tamperActiveSeconds;
            r.tamperMedianDwellSec = tamperDwellP50.count() > 0 ? tamperDwellP50.quantile() : null;
            r.tamperToOfflineMinutes = tamperToOfflineMinutes != null ? SubsystemHealthModels.round1(tamperToOfflineMinutes) : null;

            r.unexpectedPowerCycleCount = unexpectedPowerCycleCount;
            r.setupConfigChangeCount = setupConfigChangeCount;
            r.detectorDisabledMaskChanged = detectorDisabledMaskChanged;
            r.latestDetectorMask = latestDetectorMask;
            r.setupChangeSummary = setupChangeSummary;
            r.controllerClockSkewMinutes = controllerClockSkewMinutes != null
                    ? SubsystemHealthModels.round1(controllerClockSkewMinutes) : null;

            r.rpmDisconnectCount = rpmDisconnectCount;
            r.rpmOfflineSeconds = rpmOfflineSeconds;
            r.cameraDisconnectCount = cameraDisconnectCount;
            r.cameraOfflineSeconds = cameraOfflineSeconds;
            r.ocrAttemptCount = ocrAttemptCount;
            r.ocrSuccessCount = ocrSuccessCount;
            r.ocrConfidenceP50 = ocrConfWeight > 0L ? (ocrConfP50WeightedSum / ocrConfWeight) : null;
            if (!faultTicks.isEmpty()) {
                r.faultTicks = new ArrayList<>(faultTicks);
            }
            return r;
        }
    }

    private static final class MobileHourBuilder {
        final long bucketHourEpochSec;
        final String deviceUid;
        final String label;
        final String deviceModel;
        String firmwareVersion;
        final String equipmentFamily;

        Double batteryMinPct;
        Double batteryMaxPct;
        Double estimatedFullRuntimeMin;
        long stabWeight;
        double stabP50Sum;
        double stabP95Max;
        int lockLossCount;
        Double k40DriftPct;
        Double fwhmPct;
        Double rtcSkewMaxSec;
        int gpsFixSamples;
        int gpsFixLostSamples;
        int disconnectCount;
        int offlineSeconds;

        MobileHourBuilder(long hourSec, String uid, String label, String model, String fw, String family) {
            this.bucketHourEpochSec = hourSec;
            this.deviceUid = uid;
            this.label = label;
            this.deviceModel = model;
            this.firmwareVersion = fw;
            this.equipmentFamily = family;
        }

        void mergeStabQuantiles(long weight, double p50, double p95) {
            if (weight <= 0L) return;
            stabWeight += weight;
            stabP50Sum += p50 * weight;
            stabP95Max = Math.max(stabP95Max, p95);
        }

        MobileHourRollup toRollup() {
            MobileHourRollup r = new MobileHourRollup();
            r.bucketHourEpochSec = bucketHourEpochSec;
            r.bucketHourUtc = SubsystemHealthModels.hourIso(bucketHourEpochSec);
            r.deviceUid = deviceUid;
            r.label = label;
            r.deviceModel = deviceModel;
            r.firmwareVersion = firmwareVersion;
            r.equipmentFamily = equipmentFamily;
            r.batteryChargeMinPct = batteryMinPct;
            r.batteryChargeMaxPct = batteryMaxPct;
            r.estimatedFullRuntimeMin = estimatedFullRuntimeMin;
            r.coldStartStabP50Sec = stabWeight > 0L ? (stabP50Sum / stabWeight) : null;
            r.coldStartStabP95Sec = stabWeight > 0L ? stabP95Max : null;
            r.stabilizationLockLossCount = lockLossCount;
            r.k40PeakDriftPct = k40DriftPct;
            r.energyResolutionFwhmPct = fwhmPct;
            r.rtcClockSkewMaxSec = rtcSkewMaxSec;
            r.gpsFixSamples = gpsFixSamples;
            r.gpsFixLostSamples = gpsFixLostSamples;
            r.disconnectCount = disconnectCount;
            r.offlineSeconds = offlineSeconds;
            return r;
        }
    }

    // =========================================================================
    // Bounded DuckDB Session Coordinator (Honors 2-Session Cap & Export Permit)
    // =========================================================================
    private interface DuckDbSessionHandle extends AutoCloseable {
        Connection connection();

        @Override
        void close();
    }

    private static final class DuckDbSessionCoordinator {
        private static final String POLICY_CLASS = "org.sensorhub.impl.datastore.postgis.archive.DuckDbResourcePolicy";

        static boolean hasInteractiveWaiters(Object tieredArchiveConfig) {
            if (tieredArchiveConfig == null) {
                return false;
            }
            try {
                Class<?> policyCls = Class.forName(POLICY_CLASS, false, tieredArchiveConfig.getClass().getClassLoader());
                Method m = policyCls.getDeclaredMethod("hasInteractiveWaiters");
                m.setAccessible(true);
                return Boolean.TRUE.equals(m.invoke(null));
            } catch (Throwable ignored) {
                return false;
            }
        }

        static DuckDbSessionHandle openReadOnly(Object tieredArchiveConfig) throws SQLException {
            // 1. Prefer DuckDbResourcePolicy ("summary-backfill" background permit) when postgis archive is present.
            //    When DuckDbResourcePolicy is resolved, NEVER bypass its process-wide 2-session admission cap.
            if (tieredArchiveConfig != null) {
                Method openMethod = null;
                Object cfgCopy = null;
                try {
                    Class<?> cfgCls = tieredArchiveConfig.getClass();
                    Class<?> policyCls = Class.forName(POLICY_CLASS, false, cfgCls.getClassLoader());
                    cfgCopy = cloneBoundedArchiveConfig(tieredArchiveConfig);
                    openMethod = policyCls.getDeclaredMethod("open", cfgCls, String.class);
                    openMethod.setAccessible(true);
                } catch (ClassNotFoundException | NoSuchMethodException unavailable) {
                    openMethod = null;
                } catch (Throwable err) {
                    throw new SQLException("Unable to prepare DuckDbResourcePolicy session configuration: " + err.getMessage(), err);
                }

                if (openMethod != null) {
                    try {
                        Object sessionObj = openMethod.invoke(null, cfgCopy, "summary-backfill");
                        Method connMethod = sessionObj.getClass().getDeclaredMethod("connection");
                        connMethod.setAccessible(true);
                        Connection conn = (Connection) connMethod.invoke(sessionObj);
                        try {
                            configureReadOnlySettings(conn);
                        } catch (Throwable cfgErr) {
                            try {
                                ((AutoCloseable) sessionObj).close();
                            } catch (Exception ignored) {
                            }
                            throw cfgErr;
                        }
                        return new DuckDbSessionHandle() {
                            @Override
                            public Connection connection() {
                                return conn;
                            }

                            @Override
                            public void close() {
                                try {
                                    ((AutoCloseable) sessionObj).close();
                                } catch (Exception ignored) {
                                }
                            }
                        };
                    } catch (InvocationTargetException ite) {
                        Throwable cause = ite.getCause();
                        if (cause instanceof SQLTransientException ste) {
                            throw ste;
                        }
                        if (cause instanceof InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw new SQLTransientException("Interrupted awaiting DuckDB backfill permit", ie);
                        }
                        if (cause instanceof SQLException se) {
                            throw se;
                        }
                        throw new SQLException("DuckDbResourcePolicy backfill session failed: "
                                + (cause != null ? cause.getMessage() : ite.getMessage()),
                                cause != null ? cause : ite);
                    } catch (SQLException se) {
                        throw se;
                    } catch (Throwable err) {
                        throw new SQLException("Unable to open DuckDbResourcePolicy backfill session: " + err.getMessage(), err);
                    }
                }
            }

            // 2. Standalone / unit-test fallback: strictly 1 connection at a time with 1 thread & 256MB cap
            LOCAL_DUCKDB_LOCK.lock();
            Connection conn = null;
            try {
                try {
                    Class.forName("org.duckdb.DuckDBDriver");
                } catch (ClassNotFoundException e) {
                    throw new SQLException("DuckDB JDBC driver (org.duckdb.DuckDBDriver) is not on the classpath", e);
                }
                conn = DriverManager.getConnection("jdbc:duckdb:");
                configureReadOnlySettings(conn);
                final Connection opened = conn;
                return new DuckDbSessionHandle() {
                    @Override
                    public Connection connection() {
                        return opened;
                    }

                    @Override
                    public void close() {
                        try {
                            opened.close();
                        } catch (SQLException ignored) {
                        } finally {
                            LOCAL_DUCKDB_LOCK.unlock();
                        }
                    }
                };
            } catch (Throwable err) {
                if (conn != null) {
                    try {
                        conn.close();
                    } catch (SQLException ignored) {
                    }
                }
                LOCAL_DUCKDB_LOCK.unlock();
                if (err instanceof SQLException se) {
                    throw se;
                }
                throw new SQLException("Unable to open bounded DuckDB session: " + err.getMessage(), err);
            }
        }

        private static void configureReadOnlySettings(Connection conn) throws SQLException {
            try (Statement st = conn.createStatement()) {
                st.execute("SET threads = 1");
                st.execute("SET memory_limit = '256MB'");
                st.execute("SET preserve_insertion_order = false");
                st.execute("SET TimeZone = 'UTC'");
            }
        }

        private static Object cloneBoundedArchiveConfig(Object src) throws Exception {
            Class<?> cls = src.getClass();
            Object copy = cls.getDeclaredConstructor().newInstance();
            for (Field f : cls.getFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())
                        || java.lang.reflect.Modifier.isFinal(f.getModifiers())) {
                    continue;
                }
                f.set(copy, f.get(src));
            }
            Field threadsField = cls.getField("duckDbThreads");
            threadsField.setInt(copy, 1);
            Field memField = cls.getField("duckDbMemoryLimitMegabytes");
            memField.setInt(copy, Math.min(256, Math.max(16, memField.getInt(src))));
            Field timeoutField = cls.getField("duckDbSessionAcquireTimeoutSeconds");
            timeoutField.setInt(copy, Math.min(10, Math.max(1, timeoutField.getInt(src))));
            return copy;
        }
    }

    // =========================================================================
    // Production OscarTieredObsStore / PostgreSQL Archive Source (Zero DDL!)
    // =========================================================================
    private static final class OscarHubArchiveSource implements ArchiveSource {
        private final ISensorHub hub;
        private final OSCARServiceConfig oscarConfig;
        private final Clock clock;
        private final Logger logger;

        private volatile Object cachedObsStore;
        private volatile Object cachedArchiveConfig;
        private volatile Object cachedConnectionManager;
        private volatile String cachedStoreKey = "obs";
        private volatile int cachedIdScope = 4;
        private volatile Path cachedArchiveRoot;

        OscarHubArchiveSource(ISensorHub hub, OSCARServiceConfig oscarConfig, Clock clock, Logger logger) {
            this.hub = hub;
            this.oscarConfig = oscarConfig;
            this.clock = clock;
            this.logger = logger;
        }

        private boolean resolveStoreHandle() {
            if (cachedConnectionManager != null) {
                return true;
            }
            if (hub == null || hub.getModuleRegistry() == null) {
                return false;
            }
            IObsSystemDatabase db = null;
            if (oscarConfig != null && oscarConfig.databaseID != null && !oscarConfig.databaseID.isBlank()) {
                try {
                    IModule<?> mod = hub.getModuleRegistry().getModuleById(oscarConfig.databaseID);
                    if (mod instanceof IObsSystemDatabase obsDb) {
                        db = obsDb;
                    }
                } catch (Exception ignored) {
                }
            }
            if (db == null) {
                for (IModule<?> mod : hub.getModuleRegistry().getLoadedModules()) {
                    if (mod instanceof IObsSystemDatabase obsDb
                            && mod.getClass().getName().contains("postgis")) {
                        db = obsDb;
                        break;
                    }
                }
            }
            if (db == null) {
                return false;
            }
            IObsStore obsStore;
            try {
                obsStore = db.getObservationStore();
            } catch (Exception ignored) {
                return false;
            }
            if (obsStore == null || !obsStore.getClass().getName().contains("postgis")) {
                return false;
            }

            try {
                // Extract protected ConnectionManager from PostgisStore superclass
                Object connMgr = findFieldValue(obsStore, "connectionManager");
                if (connMgr == null) {
                    return false;
                }
                Object idScopeObj = findFieldValue(obsStore, "idScope");
                if (idScopeObj instanceof Integer i) {
                    this.cachedIdScope = i;
                }
                Object archiveCfg = invokeNoArgIfPresent(obsStore, "getArchiveConfig");
                if (archiveCfg != null) {
                    this.cachedArchiveConfig = archiveCfg;
                    Object rootDirObj = findFieldValue(archiveCfg, "rootDirectory");
                    if (rootDirObj instanceof String s && !s.isBlank()) {
                        this.cachedArchiveRoot = Path.of(s).toAbsolutePath().normalize();
                    }
                }
                Object catalog = invokeNoArgIfPresent(obsStore, "getArchiveCatalog");
                if (catalog != null) {
                    Object sk = invokeNoArgIfPresent(catalog, "storeKey");
                    if (sk instanceof String s && !s.isBlank()) {
                        this.cachedStoreKey = s;
                    }
                    Object sc = invokeNoArgIfPresent(catalog, "idScope");
                    if (sc instanceof Integer i) {
                        this.cachedIdScope = i;
                    }
                }
                this.cachedObsStore = obsStore;
                this.cachedConnectionManager = connMgr;
                return true;
            } catch (Exception e) {
                logger.debug("Unable to inspect PostGIS archive store for historical backfill: {}", e.getMessage());
                return false;
            }
        }

        private Connection borrowPgConnection() throws Exception {
            if (!resolveStoreHandle() || cachedConnectionManager == null) {
                return null;
            }
            Method m = cachedConnectionManager.getClass().getMethod("getConnection");
            return (Connection) m.invoke(cachedConnectionManager);
        }

        @Override
        public boolean isAvailable() {
            return resolveStoreHandle();
        }

        @Override
        public Object tieredArchiveConfig() {
            resolveStoreHandle();
            return cachedArchiveConfig;
        }

        @Override
        public Map<Long, StreamDescriptor> loadStreamDescriptors() throws Exception {
            if (!resolveStoreHandle()) {
                return Map.of();
            }

            // 1. Collect live module metadata (LaneSystem + MobileDetectorSystem friendly labels, views, families)
            Map<String, LiveTargetMeta> liveTargetsByUid = new HashMap<>();
            Map<String, String> memberToParentUid = new HashMap<>();
            Set<String> cameraSystemUids = new HashSet<>();
            Set<String> mobileSystemUids = new HashSet<>();

            if (hub != null && hub.getModuleRegistry() != null) {
                for (IModule<?> mod : hub.getModuleRegistry().getLoadedModules()) {
                    if (mod instanceof MobileDetectorSystem mob && mob.getUniqueIdentifier() != null) {
                        String uid = mob.getUniqueIdentifier().trim();
                        String label = nonBlankOr(mob.getName(), uid);
                        String model = detectMobileModelFromMembers(mob.getMembers().values());
                        String family = inferMobileFamilyFromModel(model);
                        liveTargetsByUid.put(uid, new LiveTargetMeta(uid, label, family, model, "", true));
                        mobileSystemUids.add(uid);
                        for (Object member : mob.getMembers().values()) {
                            if (member instanceof org.sensorhub.api.system.ISystemDriver drv && drv.getUniqueIdentifier() != null) {
                                String mUid = drv.getUniqueIdentifier().trim();
                                memberToParentUid.put(mUid, uid);
                                mobileSystemUids.add(mUid);
                            }
                        }
                    } else if (mod instanceof LaneSystem lane && lane.getUniqueIdentifier() != null) {
                        String uid = lane.getUniqueIdentifier().trim();
                        String label = nonBlankOr(lane.getName(), uid);
                        String family = detectLaneFamilyFromMembers(lane.getMembers().values());
                        String opView = extractLaneOpView(lane);
                        liveTargetsByUid.put(uid, new LiveTargetMeta(uid, label, family, "", opView, false));
                        for (Object member : lane.getMembers().values()) {
                            if (member instanceof org.sensorhub.api.system.ISystemDriver drv && drv.getUniqueIdentifier() != null) {
                                String mUid = drv.getUniqueIdentifier().trim();
                                memberToParentUid.put(mUid, uid);
                                if (member instanceof FFMPEGSensorBase<?>) {
                                    cameraSystemUids.add(mUid);
                                }
                            }
                        }
                    }
                }
            }

            // 2. Read PostgreSQL sys & obs_datastreams (zero DDL, read-only) so retired/offline lanes are also resolved
            Map<Long, SysRow> sysById = new HashMap<>();
            Map<String, Long> sysIdByUid = new HashMap<>();
            Map<Long, StreamDescriptor> out = new LinkedHashMap<>();

            try (Connection conn = borrowPgConnection()) {
                if (conn == null) {
                    return Map.of();
                }
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT DISTINCT ON (id) id, parentid, data->>'uniqueId', data->>'name' "
                                     + "FROM sys ORDER BY id, lower(validTime) DESC NULLS LAST")) {
                    while (rs.next()) {
                        long id = rs.getLong(1);
                        long parentId = rs.getLong(2);
                        boolean parentNull = rs.wasNull();
                        String uid = rs.getString(3);
                        String name = rs.getString(4);
                        sysById.put(id, new SysRow(id, parentNull ? null : parentId, uid, name));
                        if (uid != null && !uid.isBlank()) {
                            sysIdByUid.putIfAbsent(uid.trim(), id);
                        }
                    }
                } catch (SQLException ignored) {
                    // sys table optional if store is custom-named
                }

                String dsTable = cachedStoreKey + "_datastreams";
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT id, data->>'outputName', data->'system@id'->>'uniqueID', "
                                     + "(data->'system@id'->'internalID'->>'id') FROM " + dsTable)) {
                    while (rs.next()) {
                        long dsId = rs.getLong(1);
                        String outputName = rs.getString(2);
                        String sysUid = rs.getString(3);
                        String sysInternalIdStr = rs.getString(4);
                        if (outputName == null || outputName.isBlank()) {
                            continue;
                        }
                        String normSysUid = sysUid != null ? sysUid.trim() : "";

                        // Resolve top-level parent system (LaneSystem or MobileDetectorSystem)
                        String rootUid = memberToParentUid.get(normSysUid);
                        String rootName = null;
                        if (rootUid == null) {
                            Long curId = parseLongNullable(sysInternalIdStr);
                            if (curId == null && !normSysUid.isEmpty()) {
                                curId = sysIdByUid.get(normSysUid);
                            }
                            SysRow rootRow = walkToRootSys(curId, sysById);
                            if (rootRow != null && rootRow.uid != null && !rootRow.uid.isBlank()) {
                                rootUid = rootRow.uid.trim();
                                rootName = rootRow.name;
                            } else {
                                rootUid = normSysUid;
                            }
                        }

                        boolean isCamera = cameraSystemUids.contains(normSysUid)
                                || normSysUid.toLowerCase(Locale.ROOT).contains(":ffmpeg:")
                                || normSysUid.toLowerCase(Locale.ROOT).contains("camera");
                        boolean isMobile = mobileSystemUids.contains(normSysUid)
                                || mobileSystemUids.contains(rootUid)
                                || isMobileUid(normSysUid) || isMobileUid(rootUid);

                        if (isCamera && rootUid.equals(normSysUid)) {
                            // Infer lane UID from camera URN like urn:osh:sensor:ffmpeg:lane:lane-07:0
                            String inferred = inferLaneUidFromChildUid(normSysUid, liveTargetsByUid.keySet());
                            if (inferred != null) {
                                rootUid = inferred;
                            }
                        }

                        LiveTargetMeta liveMeta = liveTargetsByUid.get(rootUid);
                        String label = liveMeta != null
                                ? BuiltInRuleHelpers.safeLabel(liveMeta.label, rootUid)
                                : BuiltInRuleHelpers.safeLabel(rootName, rootUid);
                        String family = liveMeta != null ? liveMeta.family
                                : inferFamilyFromUids(normSysUid, rootUid, isMobile);
                        String driverModel = liveMeta != null ? liveMeta.driverModel
                                : (isMobile ? inferMobileModelFromUid(normSysUid + " " + rootUid) : "");
                        String opView = liveMeta != null ? liveMeta.opView : "";

                        TargetType targetType;
                        if (isMobile) {
                            targetType = TargetType.MOBILE_DEVICE;
                        } else if (isCamera) {
                            targetType = TargetType.LANE_CAMERA;
                        } else if (rootUid.toLowerCase(Locale.ROOT).contains("oscar:service")
                                || "siteStatistics".equals(outputName)
                                || "adjudicationCodes".equals(outputName)) {
                            targetType = TargetType.IGNORE;
                        } else {
                            targetType = ("occupancy".equals(outputName) || "vehicleOcr".equals(outputName))
                                    ? TargetType.LANE_SYSTEM
                                    : TargetType.LANE_RPM;
                        }

                        out.put(dsId, new StreamDescriptor(
                                dsId, outputName.trim(), targetType, rootUid, label,
                                family, driverModel, opView, "unknown"));
                    }
                }
            }
            return out;
        }

        @Override
        public List<String> discoverArchiveMonthsNewestFirst(int maxMonths) throws Exception {
            if (!resolveStoreHandle()) {
                return List.of();
            }
            Set<String> months = new LinkedHashSet<>();
            try (Connection conn = borrowPgConnection()) {
                if (conn == null) {
                    return List.of();
                }
                // 1. Discover sealed/active Parquet archive months newest-first using existing indexes
                String sql = "SELECT DISTINCT to_char(window_start AT TIME ZONE 'UTC', 'YYYY-MM') AS ym "
                        + "FROM oscar_archive_generation "
                        + "WHERE store_key = ? AND id_scope = ? AND state IN ('ACTIVE', 'SEALED') "
                        + "ORDER BY ym DESC LIMIT ?";
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, cachedStoreKey);
                    ps.setInt(2, cachedIdScope);
                    ps.setInt(3, Math.max(1, maxMonths));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String ym = rs.getString(1);
                            if (ym != null && MONTH_KEY_PATTERN.matcher(ym).matches()) {
                                months.add(ym);
                            }
                        }
                    }
                } catch (SQLException ignored) {
                    // Table may not exist on non-tiered PostGIS; check hot table below
                }

                // 2. Also include the current UTC month if unarchived hot rows exist in obs
                String curMonth = YearMonth.from(clock.instant().atZone(ZoneOffset.UTC)).toString();
                if (!months.contains(curMonth) && hasHotRowsForMonth(conn, curMonth)) {
                    months.add(curMonth);
                }
            }
            List<String> sorted = new ArrayList<>(months);
            sorted.sort(Comparator.reverseOrder());
            if (sorted.size() > maxMonths) {
                return new ArrayList<>(sorted.subList(0, maxMonths));
            }
            return sorted;
        }

        private static final TimeZone UTC_TIME_ZONE = TimeZone.getTimeZone("UTC");

        private static Calendar utcCalendar() {
            return Calendar.getInstance(UTC_TIME_ZONE);
        }

        private boolean hasHotRowsForMonth(Connection conn, String monthKey) {
            YearMonth ym = YearMonth.parse(monthKey);
            Timestamp startTs = Timestamp.from(ym.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC));
            Timestamp endTs = Timestamp.from(ym.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC));
            String sql = "SELECT 1 FROM " + cachedStoreKey
                    + " WHERE phenomenontime >= ? AND phenomenontime < ? AND archivegenerationid IS NULL LIMIT 1";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setTimestamp(1, startTs, utcCalendar());
                ps.setTimestamp(2, endTs, utcCalendar());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            } catch (SQLException ignored) {
                return false;
            }
        }

        @Override
        public List<ParquetFileRef> listParquetFilesForMonth(String monthKey) throws Exception {
            if (!resolveStoreHandle() || cachedArchiveRoot == null) {
                return List.of();
            }
            YearMonth ym = YearMonth.parse(monthKey);
            Instant start = ym.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
            Instant end = ym.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);

            List<ParquetFileRef> refs = new ArrayList<>();
            try (Connection conn = borrowPgConnection()) {
                if (conn == null) {
                    return List.of();
                }
                String sql = "SELECT profile, window_start, window_end, object_path "
                        + "FROM oscar_archive_generation "
                        + "WHERE store_key = ? AND id_scope = ? AND state IN ('ACTIVE', 'SEALED') "
                        + "AND window_end > ? AND window_start < ? "
                        + "ORDER BY window_start ASC, id ASC";
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, cachedStoreKey);
                    ps.setInt(2, cachedIdScope);
                    ps.setTimestamp(3, Timestamp.from(start), utcCalendar());
                    ps.setTimestamp(4, Timestamp.from(end), utcCalendar());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String profile = rs.getString(1);
                            Timestamp ws = rs.getTimestamp(2, utcCalendar());
                            Timestamp we = rs.getTimestamp(3, utcCalendar());
                            String relPath = rs.getString(4);
                            if (relPath == null || relPath.isBlank()) {
                                continue;
                            }
                            Path resolved = cachedArchiveRoot.resolve(relPath).toAbsolutePath().normalize();
                            // Strict archive-root confinement and no-symlink check
                            if (!resolved.startsWith(cachedArchiveRoot)
                                    || Files.isSymbolicLink(resolved)
                                    || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) {
                                continue;
                            }
                            Instant wsInst = ws != null ? ws.toInstant() : start;
                            Instant weInst = we != null ? we.toInstant() : end;
                            LocalDate day = wsInst.atZone(ZoneOffset.UTC).toLocalDate();
                            refs.add(new ParquetFileRef(resolved, profile, day, wsInst, weInst));
                        }
                    }
                } catch (SQLException ignored) {
                }
            }
            return refs;
        }

        @Override
        public long scanHotObservationsForMonth(
                String monthKey,
                Map<Long, StreamDescriptor> streams,
                HotRowSink sink
        ) throws Exception {
            if (!resolveStoreHandle() || streams.isEmpty()) {
                return 0L;
            }
            YearMonth ym = YearMonth.parse(monthKey);
            Instant now = clock.instant();
            YearMonth curYm = YearMonth.from(now.atZone(ZoneOffset.UTC));
            // Unarchived hot staging rows only exist for the current or immediately preceding month
            if (ym.isBefore(curYm.minusMonths(1))) {
                return 0L;
            }
            Instant start = ym.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
            Instant end = ym.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);

            long scanned = 0L;
            try (Connection conn = borrowPgConnection()) {
                if (conn == null) {
                    return 0L;
                }
                boolean prevAutoCommit = conn.getAutoCommit();
                boolean prevReadOnly = conn.isReadOnly();
                try {
                    conn.setAutoCommit(false);
                    conn.setReadOnly(true);
                    String sql = "SELECT datastreamid, phenomenontime, result::text FROM " + cachedStoreKey
                            + " WHERE phenomenontime >= ? AND phenomenontime < ? AND archivegenerationid IS NULL"
                            + " ORDER BY phenomenontime ASC";
                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                        ps.setFetchSize(1_000);
                        ps.setTimestamp(1, Timestamp.from(start), utcCalendar());
                        ps.setTimestamp(2, Timestamp.from(end), utcCalendar());
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                long dsId = rs.getLong(1);
                                Timestamp pt = rs.getTimestamp(2, utcCalendar());
                                String json = rs.getString(3);
                                if (pt != null && json != null) {
                                    sink.accept(dsId, pt.toInstant(), json);
                                    scanned++;
                                }
                            }
                        }
                    }
                } catch (SQLException ignored) {
                    // Hot scan is best-effort; sealed Parquet files remain authoritative.
                } finally {
                    try {
                        conn.rollback();
                    } catch (SQLException ignored) {
                    }
                    try {
                        conn.setReadOnly(prevReadOnly);
                        conn.setAutoCommit(prevAutoCommit);
                    } catch (SQLException ignored) {
                    }
                }
            }
            return scanned;
        }

        private record LiveTargetMeta(
                String uid, String label, String family, String driverModel, String opView, boolean mobile) {}

        private record SysRow(long id, Long parentId, String uid, String name) {}

        private static SysRow walkToRootSys(Long id, Map<Long, SysRow> byId) {
            if (id == null) return null;
            SysRow cur = byId.get(id);
            int depth = 0;
            while (cur != null && cur.parentId != null && depth++ < 8) {
                SysRow parent = byId.get(cur.parentId);
                if (parent == null || parent.id == cur.id) {
                    break;
                }
                cur = parent;
            }
            return cur;
        }

        private static String detectLaneFamilyFromMembers(Collection<?> members) {
            for (Object member : members) {
                if (member == null) continue;
                String cls = member.getClass().getName().toLowerCase(Locale.ROOT);
                if (cls.contains("rapiscan")) return "RAPISCAN_RPM";
                if (cls.contains("aspect")) return "ASPECT_RPM";
            }
            return "GENERIC_RPM";
        }

        private static String detectMobileModelFromMembers(Collection<?> members) {
            for (Object member : members) {
                if (member == null) continue;
                String cls = member.getClass().getName().toLowerCase(Locale.ROOT);
                if (cls.contains("rs350")) return "RS-350";
                if (cls.contains("phone")) return "OSCAR-MIKE Phone";
                if (cls.contains("d5")) return "Kromek D5";
                if (cls.contains("d3s")) return "Kromek D3S";
            }
            return "RS-350";
        }

        private static String inferMobileFamilyFromModel(String model) {
            if (model == null) return "MOBILE_SPECTROSCOPIC";
            String lower = model.toLowerCase(Locale.ROOT);
            if (lower.contains("rs-350") || lower.contains("rs350")) return "MOBILE_RS350";
            if (lower.contains("d5") || lower.contains("kromek")) return "MOBILE_KROMEK_D5";
            return "MOBILE_SPECTROSCOPIC";
        }

        private static String inferMobileModelFromUid(String uid) {
            String lower = uid != null ? uid.toLowerCase(Locale.ROOT) : "";
            if (lower.contains("d5")) return "Kromek D5";
            if (lower.contains("d3s")) return "Kromek D3S";
            return "RS-350";
        }

        private static boolean isMobileUid(String uid) {
            if (uid == null) return false;
            String lower = uid.toLowerCase(Locale.ROOT);
            return lower.contains("rs350") || lower.contains("kromek") || lower.contains(":mobile:")
                    || lower.contains("d5") || lower.contains("d3s");
        }

        private static String inferFamilyFromUids(String childUid, String rootUid, boolean isMobile) {
            String combined = ((childUid != null ? childUid : "") + " " + (rootUid != null ? rootUid : ""))
                    .toLowerCase(Locale.ROOT);
            if (isMobile) {
                if (combined.contains("rs350")) return "MOBILE_RS350";
                if (combined.contains("kromek") || combined.contains("d5")) return "MOBILE_KROMEK_D5";
                return "MOBILE_SPECTROSCOPIC";
            }
            if (combined.contains("rapiscan")) return "RAPISCAN_RPM";
            if (combined.contains("aspect")) return "ASPECT_RPM";
            return "RAPISCAN_RPM";
        }

        private static String inferLaneUidFromChildUid(String childUid, Set<String> knownLaneUids) {
            Matcher m = LANE_SLUG_PATTERN.matcher(childUid);
            if (m.find()) {
                String slug = "lane-" + m.group(1).toLowerCase(Locale.ROOT);
                for (String known : knownLaneUids) {
                    if (known.toLowerCase(Locale.ROOT).endsWith(slug)) {
                        return known;
                    }
                }
            }
            return null;
        }

        private static String extractLaneOpView(LaneSystem lane) {
            if (lane == null || lane.getConfiguration() == null
                    || lane.getConfiguration().operationalViewKeys == null
                    || lane.getConfiguration().operationalViewKeys.isEmpty()) {
                return "";
            }
            List<String> keys = new ArrayList<>();
            for (String k : lane.getConfiguration().operationalViewKeys) {
                if (k != null && !k.isBlank()) keys.add(k.trim());
            }
            return String.join(",", keys);
        }
    }

    // =========================================================================
    // Static Utilities
    // =========================================================================
    private static void copyIntoStatus(BackfillStatus src, BackfillStatus dst) {
        dst.state = src.state != null ? src.state : BackfillState.IDLE.name();
        dst.enabled = src.enabled;
        dst.newestFirst = src.newestFirst;
        dst.currentMonth = src.currentMonth;
        dst.oldestArchiveMonth = src.oldestArchiveMonth;
        dst.newestArchiveMonth = src.newestArchiveMonth;
        dst.monthsCompleted = src.monthsCompleted;
        dst.monthsTotal = src.monthsTotal;
        dst.percentComplete = src.percentComplete;
        dst.observationsScanned = src.observationsScanned;
        dst.rollupsWritten = src.rollupsWritten;
        dst.startedAt = src.startedAt;
        dst.updatedAt = src.updatedAt;
        dst.completedAt = src.completedAt;
        dst.lastError = src.lastError;
    }

    private static String buildParquetReadExpr(List<Path> paths) {
        StringBuilder sb = new StringBuilder("read_parquet([");
        for (int i = 0; i < paths.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append('\'').append(paths.get(i).toAbsolutePath().normalize().toString().replace("'", "''")).append('\'');
        }
        sb.append("], union_by_name=true)");
        return sb.toString();
    }

    private static String joinLongs(List<Long> values) {
        StringBuilder sb = new StringBuilder(values.size() * 8);
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(values.get(i));
        }
        return sb.toString();
    }

    private static boolean hasTimestampWithin(List<Long> sortedMs, long targetMs, long windowMs) {
        if (sortedMs == null || sortedMs.isEmpty()) return false;
        int pos = Collections.binarySearch(sortedMs, targetMs);
        if (pos >= 0) return true;
        int ins = -pos - 1;
        if (ins < sortedMs.size() && Math.abs(sortedMs.get(ins) - targetMs) <= windowMs) return true;
        if (ins > 0 && Math.abs(sortedMs.get(ins - 1) - targetMs) <= windowMs) return true;
        return false;
    }

    private static double getDoubleOrZero(ResultSet rs, int col) throws SQLException {
        double v = rs.getDouble(col);
        return (rs.wasNull() || !Double.isFinite(v)) ? 0.0 : v;
    }

    private static Double getNullableDouble(ResultSet rs, int col) throws SQLException {
        double v = rs.getDouble(col);
        return (rs.wasNull() || !Double.isFinite(v)) ? null : v;
    }

    private static Long getNullableLong(ResultSet rs, int col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    private static double minutesFromUtcMidnight(Instant ts) {
        var zdt = ts.atZone(ZoneOffset.UTC);
        double exactMins = (zdt.getHour() * 60.0) + zdt.getMinute() + (zdt.getSecond() / 60.0);
        return Math.min(exactMins, 1440.0 - exactMins);
    }

    private static boolean detectorMaskDroppedActiveChannel(String prevMask, String newMask) {
        if (prevMask == null || newMask == null || prevMask.isBlank() || newMask.isBlank()) {
            return false;
        }
        String p = prevMask.trim();
        String n = newMask.trim();
        if (p.equals(n)) return false;
        int minLen = Math.min(p.length(), n.length());
        for (int i = 0; i < minLen; i++) {
            if (p.charAt(i) == '1' && n.charAt(i) == '0') return true;
        }
        int pOnes = 0;
        int nOnes = 0;
        for (int i = 0; i < p.length(); i++) if (p.charAt(i) == '1') pOnes++;
        for (int i = 0; i < n.length(); i++) if (n.charAt(i) == '1') nOnes++;
        return nOnes < pOnes;
    }

    private static double parseOccupancyDurationSeconds(JsonObject obj) {
        Double sNum = jsonDoubleNullable(obj, "startTime", null);
        Double eNum = jsonDoubleNullable(obj, "endTime", null);
        if (sNum != null && eNum != null && eNum > sNum) {
            return eNum - sNum;
        }
        String sStr = jsonString(obj, "startTime", null);
        String eStr = jsonString(obj, "endTime", null);
        if (sStr != null && eStr != null) {
            try {
                Instant si = Instant.parse(sStr);
                Instant ei = Instant.parse(eStr);
                long diffMs = ei.toEpochMilli() - si.toEpochMilli();
                if (diffMs > 0L) return diffMs / 1000.0;
            } catch (Exception ignored) {
            }
        }
        Double d = jsonDoubleNullable(obj, "duration", null);
        return d != null && d > 0.0 ? d : 3.0;
    }

    private static String jsonString(JsonObject obj, String key, String def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() ? el.getAsString() : def;
    }

    private static double jsonDouble(JsonObject obj, String key, double def) {
        Double v = jsonDoubleNullable(obj, key, null);
        return v != null ? v : def;
    }

    private static Double jsonDoubleNullable(JsonObject obj, String key, Double def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive()) return def;
        try {
            double v = el.getAsDouble();
            return Double.isFinite(v) ? v : def;
        } catch (Exception ignored) {
            return def;
        }
    }

    private static Boolean jsonBoolNullable(JsonObject obj, String key, Boolean def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive()) return def;
        try {
            return el.getAsBoolean();
        } catch (Exception ignored) {
            return def;
        }
    }

    private static Double maxNullable(Double a, Double b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.max(a, b);
    }

    private static String nonBlankOr(String v, String fallback) {
        return (v != null && !v.isBlank()) ? v.trim() : fallback;
    }

    private static Long parseLongNullable(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Object findFieldValue(Object target, String fieldName) {
        if (target == null) return null;
        Class<?> cls = target.getClass();
        while (cls != null && cls != Object.class) {
            try {
                Field f = cls.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
                cls = cls.getSuperclass();
            } catch (IllegalAccessException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Object invokeNoArgIfPresent(Object target, String methodName) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(methodName);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
