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
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.AccountStatus;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.ActiveFaultOrWeatherContext;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.AssessmentSnapshot;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.AttentionFlag;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.AttentionFlagDetail;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.BackfillState;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.BulkBatchRecord;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.BulkBatchView;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.OperatorBackfillStatus;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.OperatorDailyRollup;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.OperatorMetrics;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.SiteSummary;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentStore.PersistedOperatorBackfillState;
import com.botts.impl.system.lane.AdjudicationControl;
import com.botts.impl.system.lane.AdjudicationControl.AdjudicationAuditEvent;
import com.botts.impl.system.lane.LaneSystem;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.command.ICommandStreamInfo;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.common.IdEncoder;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.data.IObsData;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.command.CommandFilter;
import org.sensorhub.api.datastore.command.CommandStatusFilter;
import org.sensorhub.api.datastore.command.CommandStreamFilter;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.obs.DataStreamKey;
import org.sensorhub.api.datastore.obs.IDataStreamStore;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.module.IModule;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.Adjudication.ParsedFeedback;
import org.sensorhub.impl.utils.rad.model.Adjudication.ProvenanceMetadata;
import org.sensorhub.impl.utils.rad.model.Adjudication.SecondaryInspectionStatus;
import org.sensorhub.impl.utils.rad.model.Adjudication.SubmissionMode;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * Central coordinator for OSCAR v4.2.0 Operator Assessment, bulk adjudication provenance,
 * multi-actor re-adjudication tracking, rapid timestamp-burst detection, and compact monthly
 * operator rollups ({@code O(operators)} RAM, zero SQL indexes, zero DuckDB on REST queries).
 */
public final class OperatorAssessmentManager {

    public static final long FLUSH_INTERVAL_MINUTES = 15L;
    public static final int RAPID_BURST_MIN_COUNT = 5;
    public static final long RAPID_BURST_WINDOW_MS = 30_000L;
    public static final int AUDIT_LOG_BULK_THRESHOLD = 5;

    private static final int MAX_TRACKED_OCCUPANCIES = 16_384;
    private static final int MAX_BURST_TRACKED_OPERATORS = 1_024;
    private static final int MAX_RECENT_STAMPS_PER_OPERATOR = 64;
    private static final int MAX_BACKFILL_MONTHS = 120;
    private static final int BACKFILL_OCCUPANCY_BATCH_SIZE = 500;
    private static final long BACKFILL_DAY_YIELD_MS = 15L;

    // Attention flag thresholds (evaluated strictly on human/unattributed actors)
    private static final long HIGH_BULK_MIN_ACTIONS = 5L;
    private static final double HIGH_BULK_RATIO_PCT = 50.0;
    private static final long HIGH_LATENCY_MIN_SAMPLES = 3L;
    private static final double HIGH_LATENCY_P90_SEC = 900.0; // 15 min
    private static final double SEVERE_LATENCY_P90_SEC = 3_600.0; // 1 hour (flags even with >=1 sample)
    private static final long SINGLE_CODE_MIN_ACTIONS = 10L;
    private static final double SINGLE_CODE_DOMINANCE_PCT = 90.0;

    private static final class OccupancyTriageState {
        final String initialActor;
        final String initialDate;
        final String initialLaneUid;
        int latestCode;
        boolean initialOverturned;
        final Set<String> actorsTouched = new HashSet<>(4);

        OccupancyTriageState(String initialActor, String initialDate, String initialLaneUid, int code) {
            this.initialActor = initialActor;
            this.initialDate = initialDate;
            this.initialLaneUid = initialLaneUid;
            this.latestCode = code;
            this.actorsTouched.add(initialActor);
        }
    }

    private record RecentActionStamp(
            long epochMs,
            int code,
            String laneUid,
            String laneName,
            boolean hasGammaAlarm,
            boolean hasNeutronAlarm,
            Double dwellSec,
            SubmissionMode mode
    ) {}

    private static final class OperatorBurstTracker {
        final Deque<RecentActionStamp> stamps = new ArrayDeque<>();
        String activeClusterId;
        int activeClusterCode;
        long activeClusterLastMs;
        boolean activeClusterFaultContext;
    }

    private record BackfillStreamMeta(BigId streamId, String laneUid, String laneName, Instant earliest, Instant latest) {}

    private record ParsedHistoricalAdj(
            long epochMs,
            String laneUid,
            String laneName,
            String username,
            String feedback,
            int code,
            SecondaryInspectionStatus secondaryStatus,
            String occupancyObsId
    ) {}

    private final ISensorHub hub;
    private final OSCARServiceConfig serviceConfig;
    private final OperatorAssessmentStore store;
    private final Function<String, ActiveFaultOrWeatherContext> faultContextProvider;
    private final Clock clock;
    private final Logger logger;

    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private final AdjudicationControl.AdjudicationAuditListener liveAuditListener = this::recordLiveAdjudication;

    private final Object attachedControlsLock = new Object();
    private final Set<AdjudicationControl> attachedControls = Collections.newSetFromMap(new IdentityHashMap<>());
    private volatile Flow.Subscription moduleSubscription;
    private volatile ScheduledExecutorService flushScheduler;

    private final Object triageStateLock = new Object();
    private final Map<String, OccupancyTriageState> recentOccupancies =
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, OccupancyTriageState> eldest) {
                    return size() > MAX_TRACKED_OCCUPANCIES;
                }
            };

    private final Object burstLock = new Object();
    private final Map<String, OperatorBurstTracker> burstTrackers =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, OperatorBurstTracker> eldest) {
                    return size() > MAX_BURST_TRACKED_OPERATORS;
                }
            };

    private final Object backfillLock = new Object();
    private OperatorBackfillStatus backfillStatus = new OperatorBackfillStatus();
    private final Set<String> completedBackfillMonths = new LinkedHashSet<>();
    private volatile Thread backfillThread;

    public OperatorAssessmentManager(
            ISensorHub hub,
            OSCARServiceConfig serviceConfig,
            Path stateDir,
            Clock clock,
            Logger logger
    ) throws IOException {
        this(hub, serviceConfig, stateDir, lane -> ActiveFaultOrWeatherContext.NONE, clock, logger);
    }

    public OperatorAssessmentManager(
            ISensorHub hub,
            OSCARServiceConfig serviceConfig,
            Path stateDir,
            Function<String, ActiveFaultOrWeatherContext> faultContextProvider,
            Clock clock,
            Logger logger
    ) throws IOException {
        this.hub = hub;
        this.serviceConfig = serviceConfig != null ? serviceConfig : new OSCARServiceConfig();
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.logger = logger != null ? logger : LoggerFactory.getLogger(OperatorAssessmentManager.class);
        this.faultContextProvider = faultContextProvider != null
                ? faultContextProvider
                : lane -> ActiveFaultOrWeatherContext.NONE;
        this.store = new OperatorAssessmentStore(
                stateDir, OperatorAssessmentStore.DEFAULT_HOT_RING_DAYS, this.clock, this.logger);

        PersistedOperatorBackfillState persisted = store.loadBackfillState();
        if (persisted != null) {
            this.backfillStatus = persisted.status != null ? persisted.status.copy() : new OperatorBackfillStatus();
            if (BackfillState.RUNNING.name().equals(this.backfillStatus.state)) {
                this.backfillStatus.state = BackfillState.IDLE.name();
            }
            if (this.backfillStatus.totalMonthsDiscovered >= 0
                    && this.backfillStatus.processedMonths > this.backfillStatus.totalMonthsDiscovered) {
                this.backfillStatus.processedMonths = this.backfillStatus.totalMonthsDiscovered;
            }
            if (persisted.completedMonths != null) {
                this.completedBackfillMonths.addAll(persisted.completedMonths);
            }
        }
    }

    public OperatorAssessmentStore getStore() {
        return store;
    }

    public void start() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        stopRequested.set(false);
        attachHubLaneListeners();

        ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "OSCAR-operator-assessment-flush");
            t.setDaemon(true);
            return t;
        });
        if (exec instanceof ScheduledThreadPoolExecutor stpe) {
            stpe.setRemoveOnCancelPolicy(true);
        }
        this.flushScheduler = exec;
        exec.scheduleWithFixedDelay(this::safeFlushTick, FLUSH_INTERVAL_MINUTES, FLUSH_INTERVAL_MINUTES, TimeUnit.MINUTES);
        exec.execute(() -> {
            if (!stopRequested.get()) {
                triggerBackfillIfNeeded();
            }
        });
    }

    public void requestStop() {
        stopRequested.set(true);
        Flow.Subscription sub = moduleSubscription;
        moduleSubscription = null;
        if (sub != null) {
            try {
                sub.cancel();
            } catch (Throwable ignored) {
            }
        }
        synchronized (attachedControlsLock) {
            for (AdjudicationControl ctrl : attachedControls) {
                try {
                    ctrl.removeAuditListener(liveAuditListener);
                } catch (Throwable ignored) {
                }
            }
            attachedControls.clear();
        }
        Thread bf = backfillThread;
        if (bf != null) {
            bf.interrupt();
        }
        ScheduledExecutorService exec = flushScheduler;
        if (exec != null) {
            exec.shutdown();
        }
    }

    public void awaitStop(long timeout, TimeUnit unit) {
        long totalMs = Math.max(100L, unit.toMillis(Math.max(1L, timeout)));
        long halfMs = Math.max(50L, totalMs / 2L);

        Thread bf = backfillThread;
        if (bf != null) {
            try {
                bf.join(halfMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        ScheduledExecutorService exec = flushScheduler;
        flushScheduler = null;
        if (exec != null) {
            try {
                if (!exec.awaitTermination(halfMs, TimeUnit.MILLISECONDS)) {
                    exec.shutdownNow();
                }
            } catch (InterruptedException e) {
                exec.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }

        try {
            store.flushDirtyRollups();
        } catch (Exception e) {
            logger.warn("Best-effort operator assessment rollup flush during stop failed: {}", e.getMessage());
        } finally {
            started.set(false);
        }
    }

    public void flushNow() throws IOException {
        store.flushDirtyRollups();
    }

    private void safeFlushTick() {
        if (stopRequested.get()) {
            return;
        }
        try {
            store.flushDirtyRollups();
        } catch (Throwable t) {
            logger.warn("Periodic operator assessment rollup flush failed: {}", t.getMessage());
        }
    }

    public void attachLaneSystem(LaneSystem lane) {
        if (lane == null || stopRequested.get()) {
            return;
        }
        AdjudicationControl ctrl = lane.getAdjudicationControl();
        if (ctrl == null) {
            return;
        }
        synchronized (attachedControlsLock) {
            if (attachedControls.add(ctrl)) {
                ctrl.addAuditListener(liveAuditListener);
            }
        }
    }

    private void attachHubLaneListeners() {
        if (hub == null || hub.getModuleRegistry() == null) {
            return;
        }
        scanLoadedLanes();
        if (hub.getEventBus() != null) {
            hub.getEventBus().newSubscription(ModuleEvent.class)
                    .withTopicID(ModuleRegistry.EVENT_GROUP_ID)
                    .subscribe(ev -> {
                        if (!stopRequested.get()
                                && ev.getType() == ModuleEvent.Type.STATE_CHANGED
                                && ev.getNewState() == ModuleEvent.ModuleState.STARTED) {
                            scanLoadedLanes();
                        }
                    })
                    .thenAccept(sub -> {
                        if (stopRequested.get()) {
                            sub.cancel();
                        } else {
                            Flow.Subscription prev = moduleSubscription;
                            moduleSubscription = sub;
                            if (prev != null && prev != sub) {
                                prev.cancel();
                            }
                            sub.request(Long.MAX_VALUE);
                        }
                    });
        }
    }

    private void scanLoadedLanes() {
        if (hub == null || hub.getModuleRegistry() == null) {
            return;
        }
        Collection<IModule<?>> modules = hub.getModuleRegistry().getLoadedModules();
        if (modules == null) {
            return;
        }
        for (IModule<?> mod : modules) {
            if (mod instanceof LaneSystem lane) {
                attachLaneSystem(lane);
            }
        }
    }

    // =========================================================================
    // Live O(1) Adjudication Ingestion
    // =========================================================================

    public void recordLiveAdjudication(AdjudicationAuditEvent event) {
        if (event == null || event.adjudication() == null) {
            return;
        }
        Adjudication adj = event.adjudication();
        String username = normalizeUsername(event.username());
        String laneUid = normalizeLaneUid(event.laneUid());
        String laneName = (event.laneName() != null && !event.laneName().isBlank())
                ? event.laneName().trim() : laneUid;
        Instant adjTime = event.adjudicationTime() != null ? event.adjudicationTime() : clock.instant();
        long epochMs = adjTime.toEpochMilli();
        String utcDate = LocalDate.ofInstant(adjTime, ZoneOffset.UTC).toString();
        int code = adj.getAdjudicationCode();
        SecondaryInspectionStatus secStatus = adj.getSecondaryInspectionStatus();

        ParsedFeedback parsed = Adjudication.parseFeedbackProvenance(adj.getFeedback());
        ProvenanceMetadata provenance = parsed.provenance();
        SubmissionMode effectiveMode = Adjudication.resolveEffectiveSubmissionMode(provenance, code, username);
        Double dwellSec = provenance.dwellSec();
        boolean isAutomated = isAutomatedActor(username, effectiveMode);

        // Multi-actor triage state & overturn tracking
        boolean isInitial = event.isInitial();
        boolean firstTouchByActor = true;
        boolean isDispositionRevision = false;
        String overturnedActor = null;
        String overturnedDate = null;
        String overturnedLaneUid = null;

        String occId = event.occupancyObsId();
        synchronized (triageStateLock) {
            OccupancyTriageState occState = (occId != null && !occId.isBlank()) ? recentOccupancies.get(occId) : null;
            if (occState != null) {
                firstTouchByActor = !occState.actorsTouched.contains(username);
            }
            Integer effectivePriorCode = event.priorAdjudicationCode();
            if (effectivePriorCode == null && !isInitial && occState != null) {
                effectivePriorCode = occState.latestCode;
            }
            if (!isInitial && effectivePriorCode != null && effectivePriorCode.intValue() != code) {
                isDispositionRevision = true;
                if (occState != null
                        && occState.initialActor != null
                        && !occState.initialActor.equalsIgnoreCase(username)
                        && !occState.initialOverturned) {
                    occState.initialOverturned = true;
                    overturnedActor = occState.initialActor;
                    overturnedDate = occState.initialDate;
                    overturnedLaneUid = occState.initialLaneUid;
                }
            }
            if (occId != null && !occId.isBlank()) {
                if (isInitial || occState == null) {
                    recentOccupancies.put(occId, new OccupancyTriageState(username, utcDate, laneUid, code));
                } else {
                    occState.latestCode = code;
                    occState.actorsTouched.add(username);
                }
            }
        }

        // Initial response latency (STRICTLY initial adjudications; negative clock skew clamped to 0.0)
        Double initialLatencySec = null;
        int initialLatencyBin = -1;
        if (isInitial && event.occupancyEndTime() != null) {
            double rawSec = (epochMs - event.occupancyEndTime().toEpochMilli()) / 1000.0;
            double clamped = Double.isFinite(rawSec) ? Math.max(0.0, rawSec) : 0.0;
            initialLatencySec = clamped;
            initialLatencyBin = OperatorAssessmentModels.latencyBinIndex(clamped);
        }

        // Bulk batch & rapid timestamp-burst tracking
        boolean isExplicitBulk = (effectiveMode == SubmissionMode.BULK_UI);
        boolean newBulkBatchCreated = false;
        boolean explicitBulkHasFaultContext = false;

        int burstClustersAdded = 0;
        int burstActionsAdded = 0;
        int burstNeutronsAdded = 0;
        int burstFaultContextActionsAdded = 0;

        if (isExplicitBulk) {
            String batchId = provenance.batchId() != null
                    ? provenance.batchId()
                    : ("bulk-" + username + "-" + (epochMs / 60_000L));
            ActiveFaultOrWeatherContext ctx = safeFaultContext(laneUid);
            boolean[] faultCtxFlag = {ctx.hasContext()};
            newBulkBatchCreated = store.upsertBulkBatch(
                    batchId,
                    () -> {
                        BulkBatchRecord b = new BulkBatchRecord();
                        b.batchId = batchId;
                        b.username = username;
                        b.submissionMode = effectiveMode.name();
                        b.rapidBurstDetected = false;
                        b.startedEpochMs = epochMs;
                        b.endedEpochMs = epochMs;
                        b.startedAt = adjTime.toString();
                        b.endedAt = adjTime.toString();
                        b.primaryCode = code;
                        b.declaredBatchSize = provenance.batchSize();
                        return b;
                    },
                    b -> {
                        updateBulkBatchRecord(b, epochMs, adjTime, code, laneUid, laneName,
                                event.hasGammaAlarm(), event.hasNeutronAlarm(), dwellSec,
                                provenance.batchSize(), ctx);
                        faultCtxFlag[0] = b.overlappingFaultOrWeatherContext;
                        maybeLogBulkAudit(b);
                    }
            );
            explicitBulkHasFaultContext = faultCtxFlag[0];
        } else if (!isAutomated) {
            // Detect rapid timestamp-burst clusters (>= 5 actions by same operator within <= 30 s with same code)
            BurstUpdate burst = trackRapidBurst(
                    username, epochMs, adjTime, code, laneUid, laneName,
                    event.hasGammaAlarm(), event.hasNeutronAlarm(), dwellSec, effectiveMode);
            burstClustersAdded = burst.clustersAdded;
            burstActionsAdded = burst.actionsAdded;
            burstNeutronsAdded = burst.neutronsAdded;
            burstFaultContextActionsAdded = burst.faultContextActionsAdded;
        }

        final boolean finalFirstTouch = firstTouchByActor;
        final boolean finalIsInitial = isInitial;
        final boolean finalIsRevision = isDispositionRevision;
        final Double finalLatencySec = initialLatencySec;
        final int finalLatencyBin = initialLatencyBin;
        final boolean finalNewBatch = newBulkBatchCreated;
        final boolean finalExplicitBulkFaultCtx = explicitBulkHasFaultContext;
        final int finalBurstClusters = burstClustersAdded;
        final int finalBurstActions = burstActionsAdded;
        final int finalBurstNeutrons = burstNeutronsAdded;
        final int finalBurstFaultCtxActions = burstFaultContextActionsAdded;

        store.mutateDailyRollup(username, utcDate, laneUid, laneName, r -> {
            r.totalActions++;
            if (finalFirstTouch) {
                r.uniqueAlarmsTouched++;
            }
            if (finalIsInitial) {
                r.initialTriageCount++;
                if (finalLatencySec != null && finalLatencyBin >= 0) {
                    r.initialLatencyBins[finalLatencyBin]++;
                    r.initialLatencySamples++;
                    r.initialLatencySumSec += finalLatencySec;
                    r.initialLatencyMaxSec = (r.initialLatencyMaxSec == null)
                            ? finalLatencySec
                            : Math.max(r.initialLatencyMaxSec, finalLatencySec);
                }
            } else {
                r.reAdjudicationCount++;
            }
            if (secStatus == SecondaryInspectionStatus.REQUESTED) {
                r.secondaryRequestedCount++;
            } else if (secStatus == SecondaryInspectionStatus.COMPLETED) {
                r.secondaryCompletedCount++;
            }
            if (finalIsRevision) {
                r.dispositionRevisionCount++;
            }
            incrementModeCounter(r, effectiveMode);
            if (finalNewBatch) {
                r.bulkBatchCount++;
            }
            if (event.hasNeutronAlarm()) {
                r.neutronActionCount++;
                if (isExplicitBulk) {
                    r.neutronBulkCount++;
                }
            }
            if (event.hasGammaAlarm()) {
                r.gammaActionCount++;
            }
            if (isExplicitBulk && finalExplicitBulkFaultCtx) {
                r.faultOrWeatherContextBulkCount++;
            }
            if (finalBurstClusters > 0) {
                r.rapidBurstClusterCount += finalBurstClusters;
            }
            if (finalBurstActions > 0) {
                r.rapidBurstActionCount += finalBurstActions;
            }
            if (finalBurstNeutrons > 0) {
                r.neutronBulkCount += finalBurstNeutrons;
            }
            if (finalBurstFaultCtxActions > 0) {
                r.faultOrWeatherContextBulkCount += finalBurstFaultCtxActions;
            }
            r.codeCounts.merge(code, 1L, Long::sum);
            if (dwellSec != null) {
                r.observedDwellSamples++;
                r.dwellSecSum += dwellSec;
                r.dwellSecMin = (r.dwellSecMin == null) ? dwellSec : Math.min(r.dwellSecMin, dwellSec);
                r.dwellSecMax = (r.dwellSecMax == null) ? dwellSec : Math.max(r.dwellSecMax, dwellSec);
            }
            if (r.firstActionEpochMs <= 0L || epochMs < r.firstActionEpochMs) {
                r.firstActionEpochMs = epochMs;
            }
            if (epochMs > r.lastActionEpochMs) {
                r.lastActionEpochMs = epochMs;
            }
        });

        if (overturnedActor != null && overturnedDate != null && overturnedLaneUid != null) {
            store.mutateDailyRollup(overturnedActor, overturnedDate, overturnedLaneUid, null,
                    r -> r.overturnedByLaterReviewerCount++);
        }
    }

    private record BurstUpdate(int clustersAdded, int actionsAdded, int neutronsAdded, int faultContextActionsAdded) {
        static final BurstUpdate NONE = new BurstUpdate(0, 0, 0, 0);
    }

    private BurstUpdate trackRapidBurst(
            String username,
            long epochMs,
            Instant adjTime,
            int code,
            String laneUid,
            String laneName,
            boolean hasGamma,
            boolean hasNeutron,
            Double dwellSec,
            SubmissionMode mode
    ) {
        synchronized (burstLock) {
            OperatorBurstTracker tracker = burstTrackers.computeIfAbsent(username, k -> new OperatorBurstTracker());
            // Expire stamps outside trailing 30s window
            while (!tracker.stamps.isEmpty() && (epochMs - tracker.stamps.peekFirst().epochMs()) > RAPID_BURST_WINDOW_MS) {
                tracker.stamps.pollFirst();
            }
            tracker.stamps.addLast(new RecentActionStamp(
                    epochMs, code, laneUid, laneName, hasGamma, hasNeutron, dwellSec, mode));
            while (tracker.stamps.size() > MAX_RECENT_STAMPS_PER_OPERATOR) {
                tracker.stamps.pollFirst();
            }

            // Extending an active burst cluster?
            if (tracker.activeClusterId != null
                    && tracker.activeClusterCode == code
                    && (epochMs - tracker.activeClusterLastMs) <= RAPID_BURST_WINDOW_MS) {
                tracker.activeClusterLastMs = epochMs;
                ActiveFaultOrWeatherContext ctx = safeFaultContext(laneUid);
                if (ctx.hasContext()) {
                    tracker.activeClusterFaultContext = true;
                }
                String clusterId = tracker.activeClusterId;
                boolean hasCtx = tracker.activeClusterFaultContext;
                store.upsertBulkBatch(
                        clusterId,
                        () -> {
                            BulkBatchRecord b = new BulkBatchRecord();
                            b.batchId = clusterId;
                            b.username = username;
                            b.submissionMode = mode.name();
                            b.rapidBurstDetected = true;
                            b.startedEpochMs = epochMs;
                            b.endedEpochMs = epochMs;
                            b.startedAt = adjTime.toString();
                            b.endedAt = adjTime.toString();
                            b.primaryCode = code;
                            return b;
                        },
                        b -> {
                            updateBulkBatchRecord(b, epochMs, adjTime, code, laneUid, laneName,
                                    hasGamma, hasNeutron, dwellSec, null, ctx);
                            maybeLogBulkAudit(b);
                        }
                );
                return new BurstUpdate(0, 1, hasNeutron ? 1 : 0, hasCtx ? 1 : 0);
            }

            // Close stale cluster if expired or code changed
            if (tracker.activeClusterId != null
                    && ((epochMs - tracker.activeClusterLastMs) > RAPID_BURST_WINDOW_MS
                    || tracker.activeClusterCode != code)) {
                tracker.activeClusterId = null;
                tracker.activeClusterFaultContext = false;
            }

            // Check if >= 5 actions with same code occurred within <= 30s
            List<RecentActionStamp> matching = new ArrayList<>();
            for (RecentActionStamp s : tracker.stamps) {
                if (s.code() == code && (epochMs - s.epochMs()) <= RAPID_BURST_WINDOW_MS) {
                    matching.add(s);
                }
            }
            if (matching.size() < RAPID_BURST_MIN_COUNT) {
                return BurstUpdate.NONE;
            }

            RecentActionStamp first = matching.get(0);
            String clusterId = "burst-" + username + "-" + first.epochMs() + "-c" + code;
            ActiveFaultOrWeatherContext ctx = safeFaultContext(laneUid);
            tracker.activeClusterId = clusterId;
            tracker.activeClusterCode = code;
            tracker.activeClusterLastMs = epochMs;
            tracker.activeClusterFaultContext = ctx.hasContext();

            int neutronCount = 0;
            for (RecentActionStamp s : matching) {
                if (s.hasNeutronAlarm()) {
                    neutronCount++;
                }
            }
            int finalCount = matching.size();

            store.upsertBulkBatch(
                    clusterId,
                    () -> {
                        BulkBatchRecord b = new BulkBatchRecord();
                        b.batchId = clusterId;
                        b.username = username;
                        b.submissionMode = mode.name();
                        b.rapidBurstDetected = true;
                        b.startedEpochMs = first.epochMs();
                        b.endedEpochMs = epochMs;
                        b.startedAt = Instant.ofEpochMilli(first.epochMs()).toString();
                        b.endedAt = adjTime.toString();
                        b.primaryCode = code;
                        return b;
                    },
                    b -> {
                        for (RecentActionStamp s : matching) {
                            updateBulkBatchRecord(b, s.epochMs(), Instant.ofEpochMilli(s.epochMs()),
                                    s.code(), s.laneUid(), s.laneName(),
                                    s.hasGammaAlarm(), s.hasNeutronAlarm(), s.dwellSec(), null, ctx);
                        }
                        maybeLogBulkAudit(b);
                    }
            );

            return new BurstUpdate(1, finalCount, neutronCount, ctx.hasContext() ? finalCount : 0);
        }
    }

    private static void updateBulkBatchRecord(
            BulkBatchRecord b,
            long epochMs,
            Instant ts,
            int code,
            String laneUid,
            String laneName,
            boolean hasGamma,
            boolean hasNeutron,
            Double dwellSec,
            Integer declaredBatchSize,
            ActiveFaultOrWeatherContext ctx
    ) {
        b.ensureInitialized();
        if (b.startedEpochMs <= 0L || epochMs < b.startedEpochMs) {
            b.startedEpochMs = epochMs;
            b.startedAt = ts.toString();
        }
        if (epochMs >= b.endedEpochMs) {
            b.endedEpochMs = epochMs;
            b.endedAt = ts.toString();
        }
        b.eventCount++;
        if (declaredBatchSize != null && declaredBatchSize > 0) {
            b.declaredBatchSize = (b.declaredBatchSize == null)
                    ? declaredBatchSize
                    : Math.max(b.declaredBatchSize, declaredBatchSize);
        }
        b.codeCounts.merge(code, 1, Integer::sum);
        int bestCode = b.primaryCode;
        int bestCnt = -1;
        for (Map.Entry<Integer, Integer> e : b.codeCounts.entrySet()) {
            if (e.getValue() > bestCnt) {
                bestCnt = e.getValue();
                bestCode = e.getKey();
            }
        }
        b.primaryCode = bestCode;
        if (laneUid != null && !laneUid.isBlank() && !b.laneUids.contains(laneUid)) {
            b.laneUids.add(laneUid);
        }
        if (laneName != null && !laneName.isBlank() && !b.laneNames.contains(laneName)) {
            b.laneNames.add(laneName);
        }
        if (hasNeutron) {
            b.neutronAlarmCount++;
        }
        if (hasGamma) {
            b.gammaAlarmCount++;
        }
        if (dwellSec != null && Double.isFinite(dwellSec) && dwellSec >= 0.0) {
            b.observedDwellSamples++;
            b.dwellSecSum += dwellSec;
        }
        if (ctx != null && ctx.hasContext()) {
            b.overlappingFaultOrWeatherContext = true;
            for (String dtc : ctx.activeDtcCodes()) {
                if (!b.overlappingContextCodes.contains(dtc)) {
                    b.overlappingContextCodes.add(dtc);
                }
            }
            if (ctx.activeWeatherNotice() && !b.overlappingContextCodes.contains("WEATHER_RAINFALL")) {
                b.overlappingContextCodes.add("WEATHER_RAINFALL");
            }
            b.overlappingContextSummary = String.join(", ", b.overlappingContextCodes);
        }
    }

    private void maybeLogBulkAudit(BulkBatchRecord b) {
        if (b == null || logger == null) {
            return;
        }
        if (b.neutronAlarmCount > 0 && !b.auditLoggedNeutron) {
            b.auditLoggedNeutron = true;
            if (b.eventCount >= AUDIT_LOG_BULK_THRESHOLD) {
                b.auditLoggedThreshold = true;
            }
            logger.warn("[OPERATOR_AUDIT] neutron_bulk_adjudication batchId={} operator={} mode={} rapidBurst={} count={} declaredBatchSize={} neutronAlarms={} primaryCode={} lanes={} overlappingFaultOrWeather={} context={}",
                    b.batchId, b.username, b.submissionMode, b.rapidBurstDetected,
                    b.eventCount, b.declaredBatchSize, b.neutronAlarmCount,
                    b.primaryCode, b.laneUids, b.overlappingFaultOrWeatherContext, b.overlappingContextSummary);
            return;
        }
        if (b.eventCount >= AUDIT_LOG_BULK_THRESHOLD && !b.auditLoggedThreshold) {
            b.auditLoggedThreshold = true;
            if (b.rapidBurstDetected) {
                logger.warn("[OPERATOR_AUDIT] rapid_burst_adjudication batchId={} operator={} mode={} count={} neutronAlarms={} primaryCode={} lanes={} overlappingFaultOrWeather={} context={}",
                        b.batchId, b.username, b.submissionMode, b.eventCount,
                        b.neutronAlarmCount, b.primaryCode, b.laneUids,
                        b.overlappingFaultOrWeatherContext, b.overlappingContextSummary);
            } else {
                logger.info("[OPERATOR_AUDIT] bulk_adjudication_batch batchId={} operator={} mode={} count={} declaredBatchSize={} neutronAlarms={} primaryCode={} lanes={} overlappingFaultOrWeather={} context={}",
                        b.batchId, b.username, b.submissionMode, b.eventCount, b.declaredBatchSize,
                        b.neutronAlarmCount, b.primaryCode, b.laneUids,
                        b.overlappingFaultOrWeatherContext, b.overlappingContextSummary);
            }
            return;
        }
        if (b.declaredBatchSize != null && b.declaredBatchSize > AUDIT_LOG_BULK_THRESHOLD
                && b.eventCount == b.declaredBatchSize && !b.auditLoggedCompletion) {
            b.auditLoggedCompletion = true;
            logger.info("[OPERATOR_AUDIT] bulk_adjudication_completed batchId={} operator={} count={} neutronAlarms={} primaryCode={} overlappingFaultOrWeather={}",
                    b.batchId, b.username, b.eventCount, b.neutronAlarmCount,
                    b.primaryCode, b.overlappingFaultOrWeatherContext);
        }
    }

    // =========================================================================
    // Fast Assessment Query (0 DuckDB, 0 SQL, < 35 ms)
    // =========================================================================

    public Map<String, Object> buildAssessment(
            Instant start,
            Instant end,
            Set<String> laneUidFilter,
            boolean includeBatches
    ) {
        return buildAssessmentSnapshot(start, end, laneUidFilter, includeBatches).toMap();
    }

    public AssessmentSnapshot buildAssessmentSnapshot(
            Instant start,
            Instant end,
            Set<String> laneUidFilter,
            boolean includeBatches
    ) {
        Instant now = clock.instant();
        Instant resolvedEnd = end != null ? end : now;
        Instant resolvedStart = start != null ? start : resolvedEnd.minus(Duration.ofDays(30));
        if (resolvedStart.isAfter(resolvedEnd)) {
            Instant tmp = resolvedStart;
            resolvedStart = resolvedEnd;
            resolvedEnd = tmp;
        }

        Set<String> normalizedLaneFilter = normalizeLaneFilter(laneUidFilter);
        LocalDate startDate = LocalDate.ofInstant(resolvedStart, ZoneOffset.UTC);
        LocalDate endDate = LocalDate.ofInstant(resolvedEnd, ZoneOffset.UTC);

        List<OperatorDailyRollup> rollups = store.queryDailyRollups(startDate, endDate, normalizedLaneFilter);

        // Group rollups by username
        Map<String, OperatorDailyRollup> aggByUser = new LinkedHashMap<>();
        Map<String, Set<String>> activeDaysByUser = new HashMap<>();
        Map<String, Set<String>> lanesByUser = new HashMap<>();

        for (OperatorDailyRollup r : rollups) {
            if (r == null || r.totalActions <= 0L) {
                continue;
            }
            String user = normalizeUsername(r.username);
            OperatorDailyRollup acc = aggByUser.computeIfAbsent(user, u -> {
                OperatorDailyRollup empty = new OperatorDailyRollup();
                empty.username = u;
                return empty;
            });
            acc.mergeFrom(r);
            if (r.utcDate != null && !r.utcDate.isBlank()) {
                activeDaysByUser.computeIfAbsent(user, k -> new HashSet<>()).add(r.utcDate);
            }
            if (r.laneUid != null && !r.laneUid.isBlank() && !"UNKNOWN".equals(r.laneUid)) {
                lanesByUser.computeIfAbsent(user, k -> new TreeSet<>()).add(r.laneUid);
            }
        }

        // Site-wide totals
        int humanCount = 0;
        int inactiveHistoricalCount = 0;
        int automatedCount = 0;
        int unattributedCount = 0;
        long siteTotalActions = 0L;
        long siteUniqueAlarms = 0L;
        long siteInitialTriages = 0L;
        long siteReAdjudications = 0L;
        long siteSecRequested = 0L;
        long siteSecCompleted = 0L;
        long siteDispositionRevisions = 0L;
        long siteOverturnedInitials = 0L;
        long siteEventDetails = 0L;
        long siteQuickView = 0L;
        long siteBulkUi = 0L;
        long siteEmlAuto = 0L;
        long siteExtOccAuto = 0L;
        long siteLegacy = 0L;
        long siteBulkBatches = 0L;
        long siteNeutronActions = 0L;
        long siteNeutronBulk = 0L;
        long siteFaultCtxBulk = 0L;
        long siteRapidBursts = 0L;
        long[] siteLatencyBins = new long[OperatorAssessmentModels.LATENCY_BIN_COUNT];
        long siteLatencySamples = 0L;
        Double siteLatencyMax = null;
        long siteDwellSamples = 0L;
        double siteDwellSum = 0.0;
        int flaggedOperatorCount = 0;
        Map<String, Integer> flagCounts = new LinkedHashMap<>();
        for (AttentionFlag f : AttentionFlag.values()) {
            flagCounts.put(f.name(), 0);
        }

        List<OperatorMetrics> operatorList = new ArrayList<>(aggByUser.size());
        for (Map.Entry<String, OperatorDailyRollup> entry : aggByUser.entrySet()) {
            String user = entry.getKey();
            OperatorDailyRollup acc = entry.getValue();
            AccountStatus status = resolveAccountStatus(user, acc);
            switch (status) {
                case ACTIVE -> humanCount++;
                case INACTIVE_HISTORICAL -> {
                    humanCount++;
                    inactiveHistoricalCount++;
                }
                case AUTOMATED -> automatedCount++;
                case UNATTRIBUTED -> unattributedCount++;
            }

            double overturnRatePct = acc.initialTriageCount > 0L
                    ? Math.min(100.0, OperatorAssessmentModels.round2(
                            (acc.overturnedByLaterReviewerCount * 100.0) / (double) acc.initialTriageCount))
                    : 0.0;
            double bulkRatioPct = acc.totalActions > 0L
                    ? OperatorAssessmentModels.round2((acc.bulkUiCount * 100.0) / (double) acc.totalActions)
                    : 0.0;

            Integer dominantCode = null;
            long dominantCount = 0L;
            for (Map.Entry<Integer, Long> ce : acc.codeCounts.entrySet()) {
                if (ce.getValue() != null && ce.getValue() > dominantCount) {
                    dominantCount = ce.getValue();
                    dominantCode = ce.getKey();
                }
            }
            double dominantCodeSharePct = (acc.totalActions > 0L && dominantCount > 0L)
                    ? OperatorAssessmentModels.round2((dominantCount * 100.0) / (double) acc.totalActions)
                    : 0.0;

            Double latP50 = OperatorAssessmentModels.estimateHistogramQuantileSec(
                    acc.initialLatencyBins, acc.initialLatencySamples, acc.initialLatencyMaxSec, 0.50);
            Double latP90 = OperatorAssessmentModels.estimateHistogramQuantileSec(
                    acc.initialLatencyBins, acc.initialLatencySamples, acc.initialLatencyMaxSec, 0.90);
            Double latMax = (acc.initialLatencySamples > 0L && acc.initialLatencyMaxSec != null)
                    ? OperatorAssessmentModels.round1(Math.max(0.0, acc.initialLatencyMaxSec))
                    : null;

            Double avgDwell = acc.observedDwellSamples > 0L
                    ? OperatorAssessmentModels.round1(acc.dwellSecSum / acc.observedDwellSamples)
                    : null;
            Double minDwell = (acc.observedDwellSamples > 0L && acc.dwellSecMin != null)
                    ? OperatorAssessmentModels.round1(acc.dwellSecMin)
                    : null;
            Double maxDwell = (acc.observedDwellSamples > 0L && acc.dwellSecMax != null)
                    ? OperatorAssessmentModels.round1(acc.dwellSecMax)
                    : null;

            List<String> flags = new ArrayList<>();
            List<AttentionFlagDetail> flagDetails = new ArrayList<>();
            if (status != AccountStatus.AUTOMATED) {
                evaluateAttentionFlags(
                        acc, bulkRatioPct, dominantCode, dominantCodeSharePct,
                        latP90, flags, flagDetails);
            }
            if (!flags.isEmpty()) {
                flaggedOperatorCount++;
                for (String fl : flags) {
                    flagCounts.merge(fl, 1, Integer::sum);
                }
            }

            Map<String, Long> modeCounts = buildModeCountsMap(
                    acc.eventDetailsCount, acc.quickViewCount, acc.bulkUiCount,
                    acc.emlAutoCount, acc.extOccAutoCount, acc.legacyUnclassifiedCount);

            OperatorMetrics om = new OperatorMetrics(
                    user,
                    status,
                    activeDaysByUser.getOrDefault(user, Set.of()).size(),
                    List.copyOf(lanesByUser.getOrDefault(user, Set.of())),
                    acc.totalActions,
                    acc.uniqueAlarmsTouched,
                    acc.initialTriageCount,
                    acc.reAdjudicationCount,
                    acc.secondaryRequestedCount,
                    acc.secondaryCompletedCount,
                    acc.dispositionRevisionCount,
                    acc.overturnedByLaterReviewerCount,
                    overturnRatePct,
                    modeCounts,
                    acc.bulkUiCount,
                    acc.bulkBatchCount,
                    bulkRatioPct,
                    acc.neutronActionCount,
                    acc.neutronBulkCount,
                    acc.gammaActionCount,
                    acc.faultOrWeatherContextBulkCount,
                    acc.rapidBurstClusterCount,
                    acc.rapidBurstActionCount,
                    Collections.unmodifiableMap(new TreeMap<>(acc.codeCounts)),
                    dominantCode,
                    dominantCodeSharePct,
                    acc.initialLatencySamples,
                    latP50,
                    latP90,
                    latMax,
                    acc.initialLatencyBins.clone(),
                    acc.observedDwellSamples,
                    avgDwell,
                    minDwell,
                    maxDwell,
                    acc.firstActionEpochMs > 0L ? Instant.ofEpochMilli(acc.firstActionEpochMs).toString() : null,
                    acc.lastActionEpochMs > 0L ? Instant.ofEpochMilli(acc.lastActionEpochMs).toString() : null,
                    List.copyOf(flags),
                    List.copyOf(flagDetails)
            );
            operatorList.add(om);

            siteTotalActions += acc.totalActions;
            siteUniqueAlarms += acc.uniqueAlarmsTouched;
            siteInitialTriages += acc.initialTriageCount;
            siteReAdjudications += acc.reAdjudicationCount;
            siteSecRequested += acc.secondaryRequestedCount;
            siteSecCompleted += acc.secondaryCompletedCount;
            siteDispositionRevisions += acc.dispositionRevisionCount;
            siteOverturnedInitials += acc.overturnedByLaterReviewerCount;
            siteEventDetails += acc.eventDetailsCount;
            siteQuickView += acc.quickViewCount;
            siteBulkUi += acc.bulkUiCount;
            siteEmlAuto += acc.emlAutoCount;
            siteExtOccAuto += acc.extOccAutoCount;
            siteLegacy += acc.legacyUnclassifiedCount;
            siteBulkBatches += acc.bulkBatchCount;
            siteNeutronActions += acc.neutronActionCount;
            siteNeutronBulk += acc.neutronBulkCount;
            siteFaultCtxBulk += acc.faultOrWeatherContextBulkCount;
            siteRapidBursts += acc.rapidBurstClusterCount;
            for (int i = 0; i < OperatorAssessmentModels.LATENCY_BIN_COUNT; i++) {
                siteLatencyBins[i] += acc.initialLatencyBins[i];
            }
            siteLatencySamples += acc.initialLatencySamples;
            if (acc.initialLatencyMaxSec != null && Double.isFinite(acc.initialLatencyMaxSec)) {
                siteLatencyMax = (siteLatencyMax == null)
                        ? acc.initialLatencyMaxSec
                        : Math.max(siteLatencyMax, acc.initialLatencyMaxSec);
            }
            siteDwellSamples += acc.observedDwellSamples;
            siteDwellSum += acc.dwellSecSum;
        }

        operatorList.sort(Comparator
                .comparingLong(OperatorMetrics::totalActions).reversed()
                .thenComparing(OperatorMetrics::username));

        double siteOverturnRate = siteInitialTriages > 0L
                ? Math.min(100.0, OperatorAssessmentModels.round2((siteOverturnedInitials * 100.0) / (double) siteInitialTriages))
                : 0.0;
        double siteBulkRatio = siteTotalActions > 0L
                ? OperatorAssessmentModels.round2((siteBulkUi * 100.0) / (double) siteTotalActions)
                : 0.0;
        Double siteLatP50 = OperatorAssessmentModels.estimateHistogramQuantileSec(
                siteLatencyBins, siteLatencySamples, siteLatencyMax, 0.50);
        Double siteLatP90 = OperatorAssessmentModels.estimateHistogramQuantileSec(
                siteLatencyBins, siteLatencySamples, siteLatencyMax, 0.90);
        Double siteLatMaxRounded = (siteLatencySamples > 0L && siteLatencyMax != null)
                ? OperatorAssessmentModels.round1(Math.max(0.0, siteLatencyMax))
                : null;
        Double siteAvgDwell = siteDwellSamples > 0L
                ? OperatorAssessmentModels.round1(siteDwellSum / siteDwellSamples)
                : null;

        SiteSummary summary = new SiteSummary(
                operatorList.size(),
                humanCount,
                inactiveHistoricalCount,
                automatedCount,
                unattributedCount,
                siteTotalActions,
                siteUniqueAlarms,
                siteInitialTriages,
                siteReAdjudications,
                siteSecRequested,
                siteSecCompleted,
                siteDispositionRevisions,
                siteOverturnedInitials,
                siteOverturnRate,
                buildModeCountsMap(siteEventDetails, siteQuickView, siteBulkUi, siteEmlAuto, siteExtOccAuto, siteLegacy),
                siteBulkUi,
                siteBulkBatches,
                siteBulkRatio,
                siteNeutronActions,
                siteNeutronBulk,
                siteFaultCtxBulk,
                siteRapidBursts,
                siteLatencySamples,
                siteLatP50,
                siteLatP90,
                siteLatMaxRounded,
                siteLatencyBins,
                siteDwellSamples,
                siteAvgDwell,
                flaggedOperatorCount,
                Collections.unmodifiableMap(flagCounts)
        );

        List<BulkBatchView> batchViews = new ArrayList<>();
        if (includeBatches) {
            for (BulkBatchRecord b : store.queryBulkBatches(resolvedStart, resolvedEnd, normalizedLaneFilter)) {
                String u = normalizeUsername(b.username);
                OperatorDailyRollup uAgg = aggByUser.get(u);
                AccountStatus st = resolveAccountStatus(u, uAgg);
                batchViews.add(new BulkBatchView(b, st));
            }
        }

        String nodeId = (serviceConfig.nodeId != null && !serviceConfig.nodeId.isBlank())
                ? serviceConfig.nodeId.trim() : "oscar-node";
        String siteName = (serviceConfig.nodeName != null && !serviceConfig.nodeName.isBlank())
                ? serviceConfig.nodeName.trim() : nodeId;

        return new AssessmentSnapshot(
                now,
                nodeId,
                siteName,
                resolvedStart,
                resolvedEnd,
                List.copyOf(normalizedLaneFilter),
                getBackfillStatus(),
                summary,
                Collections.unmodifiableList(operatorList),
                Collections.unmodifiableList(batchViews)
        );
    }

    private static void evaluateAttentionFlags(
            OperatorDailyRollup acc,
            double bulkRatioPct,
            Integer dominantCode,
            double dominantCodeSharePct,
            Double latP90,
            List<String> flags,
            List<AttentionFlagDetail> details
    ) {
        boolean hasFaultCtx = acc.faultOrWeatherContextBulkCount > 0L;
        if (acc.totalActions >= HIGH_BULK_MIN_ACTIONS && bulkRatioPct >= HIGH_BULK_RATIO_PCT) {
            flags.add(AttentionFlag.HIGH_BULK_RATIO.name());
            String summary = String.format(Locale.US,
                    "%.1f%% of adjudications (%d/%d) submitted via bulk UI",
                    bulkRatioPct, acc.bulkUiCount, acc.totalActions)
                    + (hasFaultCtx ? " (" + acc.faultOrWeatherContextBulkCount + " overlapped active fault/weather context)" : "");
            details.add(new AttentionFlagDetail(
                    AttentionFlag.HIGH_BULK_RATIO.name(),
                    hasFaultCtx ? "ADVISORY" : "WARNING",
                    summary,
                    hasFaultCtx
            ));
        }
        if (acc.neutronBulkCount >= 1L) {
            flags.add(AttentionFlag.NEUTRON_BULK_CLEARANCE.name());
            details.add(new AttentionFlagDetail(
                    AttentionFlag.NEUTRON_BULK_CLEARANCE.name(),
                    "CRITICAL",
                    acc.neutronBulkCount + " neutron alarm(s) cleared in bulk or rapid burst",
                    hasFaultCtx
            ));
        }
        if (latP90 != null
                && ((acc.initialLatencySamples >= HIGH_LATENCY_MIN_SAMPLES && latP90 >= HIGH_LATENCY_P90_SEC)
                || (acc.initialLatencySamples >= 1L && latP90 >= SEVERE_LATENCY_P90_SEC))) {
            flags.add(AttentionFlag.HIGH_LATENCY.name());
            details.add(new AttentionFlagDetail(
                    AttentionFlag.HIGH_LATENCY.name(),
                    latP90 >= SEVERE_LATENCY_P90_SEC ? "WARNING" : "ADVISORY",
                    String.format(Locale.US, "Initial triage p90 latency is %.0fs across %d initial alarms",
                            latP90, acc.initialLatencySamples),
                    false
            ));
        }
        if (acc.totalActions >= SINGLE_CODE_MIN_ACTIONS && dominantCodeSharePct >= SINGLE_CODE_DOMINANCE_PCT) {
            flags.add(AttentionFlag.SINGLE_CODE_DOMINANCE.name());
            details.add(new AttentionFlagDetail(
                    AttentionFlag.SINGLE_CODE_DOMINANCE.name(),
                    "WARNING",
                    String.format(Locale.US, "Code %s accounts for %.1f%% of %d adjudications",
                            dominantCode != null ? dominantCode : "?", dominantCodeSharePct, acc.totalActions),
                    false
            ));
        }
        if (acc.rapidBurstClusterCount >= 1L) {
            flags.add(AttentionFlag.RAPID_BURST_CLUSTER.name());
            details.add(new AttentionFlagDetail(
                    AttentionFlag.RAPID_BURST_CLUSTER.name(),
                    "WARNING",
                    acc.rapidBurstClusterCount + " rapid timestamp-burst cluster(s) (>=5 same-code actions within 30s; "
                            + acc.rapidBurstActionCount + " actions)",
                    hasFaultCtx
            ));
        }
    }

    // =========================================================================
    // Low-Priority Chronological Historical Backfill (O(1) RAM, Resumable)
    // =========================================================================

    public OperatorBackfillStatus getBackfillStatus() {
        synchronized (backfillLock) {
            return backfillStatus.copy();
        }
    }

    public OperatorBackfillStatus triggerBackfillIfNeeded() {
        synchronized (backfillLock) {
            if (BackfillState.RUNNING.name().equals(backfillStatus.state)
                    || BackfillState.COMPLETED.name().equals(backfillStatus.state)) {
                return backfillStatus.copy();
            }
        }
        return startBackfill(false);
    }

    public OperatorBackfillStatus startBackfill(boolean rebuild) {
        synchronized (backfillLock) {
            if (BackfillState.RUNNING.name().equals(backfillStatus.state) && backfillThread != null && backfillThread.isAlive()) {
                return backfillStatus.copy();
            }
            if (rebuild) {
                completedBackfillMonths.clear();
            }
            IObsSystemDatabase db = resolveDatabase();
            if (db == null || db.getCommandStatusStore() == null || db.getCommandStreamStore() == null) {
                backfillStatus.state = BackfillState.COMPLETED.name();
                if (backfillStatus.startedAt == null) {
                    backfillStatus.startedAt = clock.instant().toString();
                }
                backfillStatus.completedAt = clock.instant().toString();
                backfillStatus.lastError = null;
                if (java.nio.file.Files.isDirectory(store.rootDir())) {
                    persistBackfillStateBestEffort();
                }
                return backfillStatus.copy();
            }

            backfillStatus.state = BackfillState.RUNNING.name();
            backfillStatus.startedAt = clock.instant().toString();
            backfillStatus.completedAt = null;
            backfillStatus.lastError = null;
            if (rebuild) {
                backfillStatus.processedRecords = 0L;
                backfillStatus.processedMonths = 0;
            }

            Thread worker = new Thread(() -> runBackfillLoop(db, rebuild), "OSCAR-operator-assessment-backfill");
            worker.setDaemon(true);
            worker.setPriority(Thread.MIN_PRIORITY);
            this.backfillThread = worker;
            worker.start();
            return backfillStatus.copy();
        }
    }

    /** Package-private synchronous backfill runner for deterministic unit tests. */
    OperatorBackfillStatus runBackfillSynchronously(boolean rebuild) {
        IObsSystemDatabase db = resolveDatabase();
        synchronized (backfillLock) {
            if (rebuild) {
                completedBackfillMonths.clear();
                backfillStatus.processedRecords = 0L;
                backfillStatus.processedMonths = 0;
            }
            backfillStatus.state = BackfillState.RUNNING.name();
            backfillStatus.startedAt = clock.instant().toString();
            backfillStatus.completedAt = null;
            backfillStatus.lastError = null;
        }
        if (db == null || db.getCommandStatusStore() == null || db.getCommandStreamStore() == null) {
            synchronized (backfillLock) {
                backfillStatus.state = BackfillState.COMPLETED.name();
                backfillStatus.completedAt = clock.instant().toString();
                if (java.nio.file.Files.isDirectory(store.rootDir())) {
                    persistBackfillStateBestEffort();
                }
                return backfillStatus.copy();
            }
        }
        runBackfillLoop(db, rebuild);
        return getBackfillStatus();
    }

    private void runBackfillLoop(IObsSystemDatabase db, boolean rebuild) {
        try {
            List<BackfillStreamMeta> streams = discoverAdjudicationStreams(db);
            if (streams.isEmpty()) {
                synchronized (backfillLock) {
                    backfillStatus.state = BackfillState.COMPLETED.name();
                    backfillStatus.completedAt = clock.instant().toString();
                    backfillStatus.totalMonthsDiscovered = 0;
                    backfillStatus.processedMonths = 0;
                    backfillStatus.currentMonth = null;
                    if (java.nio.file.Files.isDirectory(store.rootDir())) {
                        persistBackfillStateBestEffort();
                    }
                }
                return;
            }

            Instant now = clock.instant();
            Instant earliest = null;
            Instant latest = now;
            for (BackfillStreamMeta s : streams) {
                if (s.earliest() != null && (earliest == null || s.earliest().isBefore(earliest))) {
                    earliest = s.earliest();
                }
                if (s.latest() != null && s.latest().isAfter(latest)) {
                    latest = s.latest();
                }
            }
            if (earliest == null) {
                earliest = now.minus(Duration.ofDays(365));
            }
            Instant minAllowed = now.minus(Duration.ofDays(365L * 10L));
            if (earliest.isBefore(minAllowed)) {
                earliest = minAllowed;
            }

            YearMonth startYm = YearMonth.from(LocalDate.ofInstant(earliest, ZoneOffset.UTC));
            YearMonth endYm = YearMonth.from(LocalDate.ofInstant(latest, ZoneOffset.UTC));
            YearMonth currentYm = YearMonth.from(LocalDate.ofInstant(now, ZoneOffset.UTC));

            List<YearMonth> months = new ArrayList<>();
            YearMonth cur = startYm;
            int guard = 0;
            while (!cur.isAfter(endYm) && guard++ < MAX_BACKFILL_MONTHS) {
                months.add(cur);
                cur = cur.plusMonths(1);
            }

            synchronized (backfillLock) {
                int alreadyCompleted = 0;
                if (!rebuild) {
                    for (YearMonth ym : months) {
                        if (ym.isBefore(currentYm) && completedBackfillMonths.contains(ym.toString())) {
                            alreadyCompleted++;
                        }
                    }
                }
                backfillStatus.totalMonthsDiscovered = months.size();
                backfillStatus.processedMonths = alreadyCompleted;
                persistBackfillStateBestEffort();
            }

            // Bounded chronological triage state carried across adjacent days/months
            Map<String, OccupancyTriageState> backfillTriage = new LinkedHashMap<>(1024, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, OccupancyTriageState> eldest) {
                    return size() > MAX_TRACKED_OCCUPANCIES;
                }
            };
            Map<String, OperatorBurstTracker> backfillBursts = new HashMap<>();
            IdEncoder obsEncoder = hub != null && hub.getIdEncoders() != null
                    ? hub.getIdEncoders().getObsIdEncoder() : null;
            IObsStore obsStore = db.getObservationStore();
            Map<BigId, DataComponent> dsStructCache = new HashMap<>();
            Set<BigId> occStreamIds = discoverOccupancyDataStreamIds(db, dsStructCache);
            AtomicBoolean selectEntriesSupported = new AtomicBoolean(false);

            for (YearMonth ym : months) {
                if (stopRequested.get() || Thread.currentThread().isInterrupted()) {
                    synchronized (backfillLock) {
                        backfillStatus.state = BackfillState.IDLE.name();
                        persistBackfillStateBestEffort();
                    }
                    return;
                }
                String monthKey = ym.toString();
                synchronized (backfillLock) {
                    if (!rebuild && completedBackfillMonths.contains(monthKey) && ym.isBefore(currentYm)) {
                        continue;
                    }
                    backfillStatus.currentMonth = monthKey;
                }

                Map<String, OperatorDailyRollup> monthRollups = new LinkedHashMap<>();
                Map<String, BulkBatchRecord> monthBatches = new LinkedHashMap<>();
                long monthRecordCount = 0L;

                // Process day-by-day chronologically for strictly bounded O(1) heap
                int daysInMonth = ym.lengthOfMonth();
                for (int day = 1; day <= daysInMonth; day++) {
                    if (stopRequested.get() || Thread.currentThread().isInterrupted()) {
                        synchronized (backfillLock) {
                            backfillStatus.state = BackfillState.IDLE.name();
                            persistBackfillStateBestEffort();
                        }
                        return;
                    }
                    LocalDate date = ym.atDay(day);
                    Instant dayStart = date.atStartOfDay(ZoneOffset.UTC).toInstant();
                    Instant dayEnd = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().minusNanos(1);
                    if (dayStart.isAfter(latest)) {
                        break;
                    }

                    List<ParsedHistoricalAdj> dayRecords = new ArrayList<>();
                    for (BackfillStreamMeta streamMeta : streams) {
                        CommandStatusFilter filter = new CommandStatusFilter.Builder()
                                .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                                .withReportTimeDuring(dayStart, dayEnd)
                                .withCommands(new CommandFilter.Builder()
                                        .withCommandStreams(streamMeta.streamId())
                                        .build())
                                .build();
                        try (var statusStream = db.getCommandStatusStore().select(filter)) {
                            var it = statusStream.iterator();
                            while (it.hasNext()) {
                                if (stopRequested.get()) {
                                    break;
                                }
                                ICommandStatus st = it.next();
                                ParsedHistoricalAdj parsed = parseHistoricalStatus(st, streamMeta);
                                if (parsed != null) {
                                    dayRecords.add(parsed);
                                }
                            }
                        } catch (RuntimeException e) {
                            logger.debug("Skipping unreadable command stream {} during operator backfill: {}",
                                    streamMeta.laneUid(), e.getMessage());
                        }
                    }

                    if (dayRecords.isEmpty()) {
                        continue;
                    }

                    dayRecords.sort(Comparator.comparingLong(ParsedHistoricalAdj::epochMs));
                    Map<String, IObsData> dayOccupancies = batchLoadDayOccupancies(
                            obsStore, obsEncoder, dayRecords, occStreamIds, selectEntriesSupported);
                    for (ParsedHistoricalAdj rec : dayRecords) {
                        applyHistoricalRecord(
                                rec, obsStore, dayOccupancies, dsStructCache,
                                backfillTriage, backfillBursts,
                                monthRollups, monthBatches);
                        monthRecordCount++;
                    }

                    // Brief cooperative yield between non-empty day batches so interactive queries
                    // always acquire DuckDB permits immediately while backfill is active.
                    if (stopRequested.get() || Thread.currentThread().isInterrupted()) {
                        synchronized (backfillLock) {
                            backfillStatus.state = BackfillState.IDLE.name();
                            persistBackfillStateBestEffort();
                        }
                        return;
                    }
                    try {
                        Thread.sleep(BACKFILL_DAY_YIELD_MS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        synchronized (backfillLock) {
                            backfillStatus.state = BackfillState.IDLE.name();
                            persistBackfillStateBestEffort();
                        }
                        return;
                    }
                }

                if (!monthRollups.isEmpty() || !monthBatches.isEmpty()) {
                    store.saveBackfilledMonth(monthKey, monthRollups.values(), monthBatches.values(), !rebuild);
                }

                synchronized (backfillLock) {
                    backfillStatus.processedRecords += monthRecordCount;
                    backfillStatus.processedMonths = Math.min(months.size(), backfillStatus.processedMonths + 1);
                    if (ym.isBefore(currentYm)) {
                        completedBackfillMonths.add(monthKey);
                    }
                    persistBackfillStateBestEffort();
                }

                // Low-priority pause between months
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    synchronized (backfillLock) {
                        backfillStatus.state = BackfillState.IDLE.name();
                        persistBackfillStateBestEffort();
                    }
                    return;
                }
            }

            store.flushDirtyRollups();
            synchronized (backfillLock) {
                backfillStatus.state = BackfillState.COMPLETED.name();
                backfillStatus.completedAt = clock.instant().toString();
                backfillStatus.currentMonth = null;
                backfillStatus.lastError = null;
                persistBackfillStateBestEffort();
            }
        } catch (Throwable t) {
            logger.warn("Operator assessment historical backfill failed: {}", t.getMessage());
            synchronized (backfillLock) {
                backfillStatus.state = BackfillState.FAILED.name();
                backfillStatus.lastError = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                persistBackfillStateBestEffort();
            }
        } finally {
            backfillThread = null;
        }
    }

    private static Set<BigId> discoverOccupancyDataStreamIds(
            IObsSystemDatabase db,
            Map<BigId, DataComponent> dsStructCache
    ) {
        Set<BigId> ids = new LinkedHashSet<>();
        IDataStreamStore dsStore = db != null
                ? (db.getDataStreamStore() != null
                        ? db.getDataStreamStore()
                        : (db.getObservationStore() != null ? db.getObservationStore().getDataStreams() : null))
                : null;
        if (dsStore == null) {
            return ids;
        }
        DataStreamFilter filter = new DataStreamFilter.Builder()
                .withObservedProperties(RADHelper.DEF_OCCUPANCY)
                .build();
        try (var stream = dsStore.selectEntries(filter)) {
            if (stream != null) {
                stream.forEach(entry -> {
                    if (entry == null || entry.getKey() == null || entry.getKey().getInternalID() == null) {
                        return;
                    }
                    BigId dsId = entry.getKey().getInternalID();
                    ids.add(dsId);
                    if (dsStructCache != null && entry.getValue() != null
                            && entry.getValue().getRecordStructure() != null) {
                        dsStructCache.putIfAbsent(dsId, entry.getValue().getRecordStructure());
                    }
                });
            }
        } catch (RuntimeException ignored) {
        }
        return ids;
    }

    private static String bigIdLookupKey(BigId id) {
        if (id == null) {
            return "";
        }
        byte[] bytes = id.getIdAsBytes();
        return id.getScope() + ":" + (bytes != null ? Base64.getEncoder().encodeToString(bytes) : "");
    }

    private static void putLoadedOccupancy(
            BigId keyId,
            IObsData obs,
            Map<String, List<String>> encodedByBigIdKey,
            Map<String, IObsData> target
    ) {
        if (keyId == null || obs == null) {
            return;
        }
        List<String> matched = encodedByBigIdKey.get(bigIdLookupKey(keyId));
        if (matched == null) {
            byte[] bytes = keyId.getIdAsBytes();
            if (bytes != null) {
                matched = encodedByBigIdKey.get("0:" + Base64.getEncoder().encodeToString(bytes));
            }
        }
        if (matched != null) {
            for (String enc : matched) {
                target.putIfAbsent(enc, obs);
            }
        }
    }

    /**
     * Batch-loads all unique occupancy observations referenced by a single day's historical
     * adjudications in chunks of up to {@value #BACKFILL_OCCUPANCY_BATCH_SIZE} IDs via
     * {@code obsStore.selectEntries(...)} (scoped to occupancy datastreams when available so
     * {@code OscarTieredObsStore} prunes directly to occupancy Parquet generations). Falls back
     * cleanly to {@code obsStore.get(BigId)} only when {@code selectEntries} throws or for
     * minimal test doubles that implement only {@code get(BigId)}.
     */
    private static Map<String, IObsData> batchLoadDayOccupancies(
            IObsStore obsStore,
            IdEncoder obsEncoder,
            List<ParsedHistoricalAdj> dayRecords,
            Set<BigId> occStreamIds,
            AtomicBoolean selectEntriesSupported
    ) {
        if (obsStore == null || obsEncoder == null || dayRecords == null || dayRecords.isEmpty()) {
            return Map.of();
        }
        Map<String, BigId> decodedByEncodedId = new LinkedHashMap<>();
        for (ParsedHistoricalAdj rec : dayRecords) {
            if (rec == null || rec.occupancyObsId() == null || rec.occupancyObsId().isBlank()) {
                continue;
            }
            String encId = rec.occupancyObsId();
            if (decodedByEncodedId.containsKey(encId)) {
                continue;
            }
            try {
                BigId decoded = obsEncoder.decodeID(encId);
                if (decoded != null) {
                    decodedByEncodedId.put(encId, decoded);
                }
            } catch (Exception ignored) {
            }
        }
        if (decodedByEncodedId.isEmpty()) {
            return Map.of();
        }

        Map<String, List<String>> encodedByBigIdKey = new LinkedHashMap<>(decodedByEncodedId.size() * 2);
        Set<BigId> uniqueBigIds = new LinkedHashSet<>(decodedByEncodedId.size() * 2);
        for (Map.Entry<String, BigId> e : decodedByEncodedId.entrySet()) {
            uniqueBigIds.add(e.getValue());
            encodedByBigIdKey
                    .computeIfAbsent(bigIdLookupKey(e.getValue()), ignored -> new ArrayList<>(1))
                    .add(e.getKey());
        }

        List<BigId> orderedIds = new ArrayList<>(uniqueBigIds);
        orderedIds.sort(Comparator.naturalOrder());
        Map<String, IObsData> loaded = new HashMap<>(decodedByEncodedId.size() * 2);

        for (int offset = 0; offset < orderedIds.size(); offset += BACKFILL_OCCUPANCY_BATCH_SIZE) {
            List<BigId> chunk = orderedIds.subList(
                    offset, Math.min(orderedIds.size(), offset + BACKFILL_OCCUPANCY_BATCH_SIZE));
            ObsFilter.Builder fb = new ObsFilter.Builder().withInternalIDs(chunk);
            if (occStreamIds != null && !occStreamIds.isEmpty()) {
                fb.withDataStreams(occStreamIds);
            }
            boolean fallbackToPointGet = false;
            int loadedInChunk = 0;
            try (var entries = obsStore.selectEntries(fb.build())) {
                if (entries == null) {
                    fallbackToPointGet = true;
                } else {
                    var it = entries.iterator();
                    while (it.hasNext()) {
                        var entry = it.next();
                        if (entry == null || entry.getValue() == null || entry.getKey() == null) {
                            continue;
                        }
                        int sizeBefore = loaded.size();
                        putLoadedOccupancy(entry.getKey(), entry.getValue(), encodedByBigIdKey, loaded);
                        if (loaded.size() > sizeBefore) {
                            loadedInChunk++;
                        }
                    }
                }
            } catch (RuntimeException e) {
                fallbackToPointGet = true;
            }

            if (loadedInChunk > 0 && selectEntriesSupported != null) {
                selectEntriesSupported.set(true);
            }

            if (fallbackToPointGet) {
                for (BigId id : chunk) {
                    try {
                        IObsData obs = obsStore.get(id);
                        if (obs != null) {
                            putLoadedOccupancy(id, obs, encodedByBigIdKey, loaded);
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            } else if (loadedInChunk == 0
                    && (selectEntriesSupported == null || !selectEntriesSupported.get())) {
                // Probe at most one ID via get(BigId) to accommodate minimal test doubles
                // (e.g., EmptyObsStore subclasses) that only override get(BigId) without throwing
                // on selectEntries, without issuing N point queries for legitimately purged days.
                try {
                    BigId probeId = chunk.get(0);
                    IObsData probed = obsStore.get(probeId);
                    if (probed != null) {
                        putLoadedOccupancy(probeId, probed, encodedByBigIdKey, loaded);
                        for (int i = 1; i < chunk.size(); i++) {
                            BigId id = chunk.get(i);
                            IObsData obs = obsStore.get(id);
                            if (obs != null) {
                                putLoadedOccupancy(id, obs, encodedByBigIdKey, loaded);
                            }
                        }
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
        return loaded;
    }

    private void applyHistoricalRecord(
            ParsedHistoricalAdj rec,
            IObsStore obsStore,
            Map<String, IObsData> dayOccupancies,
            Map<BigId, DataComponent> dsStructCache,
            Map<String, OccupancyTriageState> triageMap,
            Map<String, OperatorBurstTracker> bursts,
            Map<String, OperatorDailyRollup> monthRollups,
            Map<String, BulkBatchRecord> monthBatches
    ) {
        String username = normalizeUsername(rec.username());
        String utcDate = LocalDate.ofInstant(Instant.ofEpochMilli(rec.epochMs()), ZoneOffset.UTC).toString();
        String laneUid = normalizeLaneUid(rec.laneUid());
        String laneName = (rec.laneName() != null && !rec.laneName().isBlank()) ? rec.laneName() : laneUid;

        ParsedFeedback parsed = Adjudication.parseFeedbackProvenance(rec.feedback());
        ProvenanceMetadata provenance = parsed.provenance();
        SubmissionMode mode = Adjudication.resolveEffectiveSubmissionMode(provenance, rec.code(), username);
        Double dwellSec = provenance.dwellSec();
        boolean isAutomated = isAutomatedActor(username, mode);

        // Read occupancy from per-day batch-loaded map (gracefully null if purged)
        Instant occEndTime = null;
        boolean hasGamma = false;
        boolean hasNeutron = false;
        if (dayOccupancies != null && rec.occupancyObsId() != null && !rec.occupancyObsId().isBlank()) {
            try {
                IObsData obs = dayOccupancies.get(rec.occupancyObsId());
                if (obs != null && obs.getResult() != null) {
                    DataComponent struct = null;
                    BigId obsDsId = obs.getDataStreamID();
                    if (obsDsId != null) {
                        if (dsStructCache != null && dsStructCache.containsKey(obsDsId)) {
                            struct = dsStructCache.get(obsDsId);
                        } else if (obsStore != null && obsStore.getDataStreams() != null) {
                            var ds = obsStore.getDataStreams().get(new DataStreamKey(obsDsId));
                            struct = ds != null ? ds.getRecordStructure() : null;
                            if (dsStructCache != null) {
                                dsStructCache.put(obsDsId, struct);
                            }
                        }
                    }
                    Occupancy occ = struct != null
                            ? OccupancyExtended.readOccupancy(struct, obs.getResult())
                            : Occupancy.toOccupancy(obs.getResult());
                    if (occ != null) {
                        hasGamma = occ.hasGammaAlarm();
                        hasNeutron = occ.hasNeutronAlarm();
                        Instant fallback = obs.getResultTime() != null ? obs.getResultTime() : obs.getPhenomenonTime();
                        occEndTime = epochSecToInstant(occ.getEndTime(), fallback);
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // Chronological initial vs follow-up resolution
        String occId = rec.occupancyObsId();
        OccupancyTriageState occState = (occId != null && !occId.isBlank()) ? triageMap.get(occId) : null;
        boolean isInitial = (occState == null);
        boolean firstTouch = (occState == null) || !occState.actorsTouched.contains(username);
        boolean isRevision = !isInitial && occState.latestCode != rec.code();

        if (isRevision && occState.initialActor != null
                && !occState.initialActor.equalsIgnoreCase(username)
                && !occState.initialOverturned) {
            occState.initialOverturned = true;
            String origKey = occState.initialActor + "|" + occState.initialDate + "|" + occState.initialLaneUid;
            OperatorDailyRollup origRollup = monthRollups.get(origKey);
            if (origRollup != null) {
                origRollup.overturnedByLaterReviewerCount++;
            } else {
                store.mutateDailyRollup(occState.initialActor, occState.initialDate, occState.initialLaneUid, null,
                        r -> r.overturnedByLaterReviewerCount++);
            }
        }
        if (occId != null && !occId.isBlank()) {
            if (isInitial) {
                triageMap.put(occId, new OccupancyTriageState(username, utcDate, laneUid, rec.code()));
            } else {
                occState.latestCode = rec.code();
                occState.actorsTouched.add(username);
            }
        }

        String key = username + "|" + utcDate + "|" + laneUid;
        OperatorDailyRollup r = monthRollups.computeIfAbsent(key, k -> {
            OperatorDailyRollup created = new OperatorDailyRollup();
            created.username = username;
            created.utcDate = utcDate;
            created.laneUid = laneUid;
            created.laneName = laneName;
            return created;
        });

        r.totalActions++;
        if (firstTouch) r.uniqueAlarmsTouched++;
        if (isInitial) {
            r.initialTriageCount++;
            if (occEndTime != null) {
                double latSec = Math.max(0.0, (rec.epochMs() - occEndTime.toEpochMilli()) / 1000.0);
                int bin = OperatorAssessmentModels.latencyBinIndex(latSec);
                r.initialLatencyBins[bin]++;
                r.initialLatencySamples++;
                r.initialLatencySumSec += latSec;
                r.initialLatencyMaxSec = (r.initialLatencyMaxSec == null) ? latSec : Math.max(r.initialLatencyMaxSec, latSec);
            }
        } else {
            r.reAdjudicationCount++;
        }
        if (rec.secondaryStatus() == SecondaryInspectionStatus.REQUESTED) {
            r.secondaryRequestedCount++;
        } else if (rec.secondaryStatus() == SecondaryInspectionStatus.COMPLETED) {
            r.secondaryCompletedCount++;
        }
        if (isRevision) r.dispositionRevisionCount++;
        incrementModeCounter(r, mode);
        if (hasNeutron) r.neutronActionCount++;
        if (hasGamma) r.gammaActionCount++;
        r.codeCounts.merge(rec.code(), 1L, Long::sum);
        if (dwellSec != null) {
            r.observedDwellSamples++;
            r.dwellSecSum += dwellSec;
            r.dwellSecMin = (r.dwellSecMin == null) ? dwellSec : Math.min(r.dwellSecMin, dwellSec);
            r.dwellSecMax = (r.dwellSecMax == null) ? dwellSec : Math.max(r.dwellSecMax, dwellSec);
        }
        if (r.firstActionEpochMs <= 0L || rec.epochMs() < r.firstActionEpochMs) r.firstActionEpochMs = rec.epochMs();
        if (rec.epochMs() > r.lastActionEpochMs) r.lastActionEpochMs = rec.epochMs();

        Instant ts = Instant.ofEpochMilli(rec.epochMs());
        if (mode == SubmissionMode.BULK_UI) {
            String batchId = provenance.batchId() != null
                    ? provenance.batchId()
                    : ("bulk-" + username + "-" + (rec.epochMs() / 60_000L));
            boolean created = !monthBatches.containsKey(batchId);
            BulkBatchRecord batch = monthBatches.computeIfAbsent(batchId, id -> {
                BulkBatchRecord b = new BulkBatchRecord();
                b.batchId = id;
                b.username = username;
                b.submissionMode = mode.name();
                b.rapidBurstDetected = false;
                b.startedEpochMs = rec.epochMs();
                b.endedEpochMs = rec.epochMs();
                b.startedAt = ts.toString();
                b.endedAt = ts.toString();
                b.primaryCode = rec.code();
                b.declaredBatchSize = provenance.batchSize();
                return b;
            });
            updateBulkBatchRecord(batch, rec.epochMs(), ts, rec.code(), laneUid, laneName,
                    hasGamma, hasNeutron, dwellSec, provenance.batchSize(), ActiveFaultOrWeatherContext.NONE);
            if (created) r.bulkBatchCount++;
            if (hasNeutron) r.neutronBulkCount++;
        } else if (!isAutomated) {
            // Historical rapid-burst cluster detection
            OperatorBurstTracker tracker = bursts.computeIfAbsent(username, k -> new OperatorBurstTracker());
            while (!tracker.stamps.isEmpty() && (rec.epochMs() - tracker.stamps.peekFirst().epochMs()) > RAPID_BURST_WINDOW_MS) {
                tracker.stamps.pollFirst();
            }
            tracker.stamps.addLast(new RecentActionStamp(
                    rec.epochMs(), rec.code(), laneUid, laneName, hasGamma, hasNeutron, dwellSec, mode));
            if (tracker.activeClusterId != null
                    && tracker.activeClusterCode == rec.code()
                    && (rec.epochMs() - tracker.activeClusterLastMs) <= RAPID_BURST_WINDOW_MS) {
                tracker.activeClusterLastMs = rec.epochMs();
                BulkBatchRecord b = monthBatches.get(tracker.activeClusterId);
                if (b != null) {
                    updateBulkBatchRecord(b, rec.epochMs(), ts, rec.code(), laneUid, laneName,
                            hasGamma, hasNeutron, dwellSec, null, ActiveFaultOrWeatherContext.NONE);
                }
                r.rapidBurstActionCount++;
                if (hasNeutron) r.neutronBulkCount++;
            } else {
                if (tracker.activeClusterId != null
                        && ((rec.epochMs() - tracker.activeClusterLastMs) > RAPID_BURST_WINDOW_MS
                        || tracker.activeClusterCode != rec.code())) {
                    tracker.activeClusterId = null;
                }
                List<RecentActionStamp> matching = new ArrayList<>();
                for (RecentActionStamp s : tracker.stamps) {
                    if (s.code() == rec.code() && (rec.epochMs() - s.epochMs()) <= RAPID_BURST_WINDOW_MS) {
                        matching.add(s);
                    }
                }
                if (matching.size() >= RAPID_BURST_MIN_COUNT) {
                    RecentActionStamp first = matching.get(0);
                    String clusterId = "burst-" + username + "-" + first.epochMs() + "-c" + rec.code();
                    tracker.activeClusterId = clusterId;
                    tracker.activeClusterCode = rec.code();
                    tracker.activeClusterLastMs = rec.epochMs();
                    BulkBatchRecord b = new BulkBatchRecord();
                    b.batchId = clusterId;
                    b.username = username;
                    b.submissionMode = mode.name();
                    b.rapidBurstDetected = true;
                    b.startedEpochMs = first.epochMs();
                    b.endedEpochMs = rec.epochMs();
                    b.startedAt = Instant.ofEpochMilli(first.epochMs()).toString();
                    b.endedAt = ts.toString();
                    b.primaryCode = rec.code();
                    for (RecentActionStamp s : matching) {
                        updateBulkBatchRecord(b, s.epochMs(), Instant.ofEpochMilli(s.epochMs()),
                                s.code(), s.laneUid(), s.laneName(),
                                s.hasGammaAlarm(), s.hasNeutronAlarm(), s.dwellSec(), null, ActiveFaultOrWeatherContext.NONE);
                        if (s.hasNeutronAlarm()) r.neutronBulkCount++;
                    }
                    monthBatches.put(clusterId, b);
                    r.rapidBurstClusterCount++;
                    r.rapidBurstActionCount += matching.size();
                }
            }
        }
    }

    private List<BackfillStreamMeta> discoverAdjudicationStreams(IObsSystemDatabase db) {
        Map<BigId, BackfillStreamMeta> found = new LinkedHashMap<>();
        Map<String, String> laneNames = collectLoadedLaneNames();
        CommandStreamFilter byProp = new CommandStreamFilter.Builder()
                .withTaskableProperties(RADHelper.DEF_ADJUDICATION)
                .build();
        try (var s = db.getCommandStreamStore().selectEntries(byProp)) {
            s.forEach(entry -> registerStreamMeta(entry.getKey().getInternalID(), entry.getValue(), laneNames, found));
        } catch (RuntimeException ignored) {
        }
        if (found.isEmpty()) {
            CommandStreamFilter byName = new CommandStreamFilter.Builder()
                    .withControlInputNames(AdjudicationControl.NAME)
                    .build();
            try (var s = db.getCommandStreamStore().selectEntries(byName)) {
                s.forEach(entry -> registerStreamMeta(entry.getKey().getInternalID(), entry.getValue(), laneNames, found));
            } catch (RuntimeException ignored) {
            }
        }
        return new ArrayList<>(found.values());
    }

    private static void registerStreamMeta(
            BigId streamId,
            ICommandStreamInfo info,
            Map<String, String> laneNames,
            Map<BigId, BackfillStreamMeta> out
    ) {
        if (streamId == null || info == null) return;
        String laneUid = info.getSystemID() != null && info.getSystemID().getUniqueID() != null
                ? info.getSystemID().getUniqueID().trim()
                : "UNKNOWN";
        String laneName = laneNames.getOrDefault(laneUid, laneUid);
        Instant earliest = null;
        Instant latest = null;
        if (info.getIssueTimeRange() != null) {
            earliest = info.getIssueTimeRange().begin();
            latest = info.getIssueTimeRange().end();
        }
        if (info.getExecutionTimeRange() != null) {
            if (info.getExecutionTimeRange().begin() != null
                    && (earliest == null || info.getExecutionTimeRange().begin().isBefore(earliest))) {
                earliest = info.getExecutionTimeRange().begin();
            }
            if (info.getExecutionTimeRange().end() != null
                    && (latest == null || info.getExecutionTimeRange().end().isAfter(latest))) {
                latest = info.getExecutionTimeRange().end();
            }
        }
        out.put(streamId, new BackfillStreamMeta(streamId, laneUid, laneName, earliest, latest));
    }

    private Map<String, String> collectLoadedLaneNames() {
        Map<String, String> map = new HashMap<>();
        if (hub != null && hub.getModuleRegistry() != null) {
            for (IModule<?> mod : hub.getModuleRegistry().getLoadedModules()) {
                if (mod instanceof LaneSystem lane && lane.getUniqueIdentifier() != null) {
                    String name = (lane.getName() != null && !lane.getName().isBlank())
                            ? lane.getName().trim() : lane.getUniqueIdentifier().trim();
                    map.put(lane.getUniqueIdentifier().trim(), name);
                }
            }
        }
        return map;
    }

    private static ParsedHistoricalAdj parseHistoricalStatus(ICommandStatus status, BackfillStreamMeta meta) {
        if (status == null || status.getResult() == null || status.getResult().getInlineRecords() == null) {
            return null;
        }
        var it = status.getResult().getInlineRecords().iterator();
        if (!it.hasNext()) {
            return null;
        }
        DataBlock block = it.next();
        if (block == null) {
            return null;
        }
        try {
            int idx = 0;
            String username = block.getStringValue(idx++);
            String feedback = block.getStringValue(idx++);
            int code = block.getIntValue(idx++);
            int isoCnt = Math.max(0, block.getIntValue(idx++));
            idx += isoCnt;
            String secRaw = block.getStringValue(idx++);
            int fileCnt = Math.max(0, block.getIntValue(idx++));
            idx += fileCnt;
            String occupancyObsId = block.getStringValue(idx);
            SecondaryInspectionStatus secStatus = SecondaryInspectionStatus.NONE;
            if (secRaw != null && !secRaw.isBlank()) {
                try {
                    secStatus = SecondaryInspectionStatus.valueOf(secRaw.trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ignored) {
                }
            }
            Instant ts = status.getReportTime() != null ? status.getReportTime()
                    : (status.getExecutionTime() != null && status.getExecutionTime().end() != null
                    ? status.getExecutionTime().end() : Instant.EPOCH);
            return new ParsedHistoricalAdj(
                    ts.toEpochMilli(),
                    meta.laneUid(),
                    meta.laneName(),
                    username,
                    feedback,
                    code,
                    secStatus,
                    occupancyObsId
            );
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private IObsSystemDatabase resolveDatabase() {
        if (hub == null) {
            return null;
        }
        if (serviceConfig != null && serviceConfig.databaseID != null && !serviceConfig.databaseID.isBlank()
                && hub.getModuleRegistry() != null) {
            try {
                IModule<?> mod = hub.getModuleRegistry().getModuleById(serviceConfig.databaseID);
                if (mod instanceof IObsSystemDatabase db) {
                    return db;
                }
            } catch (SensorHubException ignored) {
            }
        }
        return hub.getDatabaseRegistry() != null ? hub.getDatabaseRegistry().getFederatedDatabase() : null;
    }

    private void persistBackfillStateBestEffort() {
        try {
            store.saveBackfillState(backfillStatus, completedBackfillMonths);
        } catch (IOException e) {
            logger.debug("Unable to persist operator backfill state: {}", e.getMessage());
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private AccountStatus resolveAccountStatus(String username, OperatorDailyRollup acc) {
        if (username == null || username.isBlank() || OperatorAssessmentModels.UNATTRIBUTED_USERNAME.equals(username)) {
            return AccountStatus.UNATTRIBUTED;
        }
        if (Adjudication.EML_AUTO_ADJUDICATOR_USERNAME.equalsIgnoreCase(username)
                || Adjudication.EXTENDED_OCCUPANCY_AUTO_ADJUDICATOR_USERNAME.equalsIgnoreCase(username)) {
            return AccountStatus.AUTOMATED;
        }
        if (acc != null && acc.totalActions > 0L
                && (acc.emlAutoCount + acc.extOccAutoCount) == acc.totalActions) {
            return AccountStatus.AUTOMATED;
        }
        ISecurityManager sm = hub != null ? hub.getSecurityManager() : null;
        if (sm != null) {
            try {
                IUserInfo info = sm.getUserInfo(username);
                return info != null ? AccountStatus.ACTIVE : AccountStatus.INACTIVE_HISTORICAL;
            } catch (IllegalStateException noUserRegistry) {
                return AccountStatus.ACTIVE;
            } catch (RuntimeException ignored) {
                return AccountStatus.INACTIVE_HISTORICAL;
            }
        }
        return AccountStatus.ACTIVE;
    }

    private ActiveFaultOrWeatherContext safeFaultContext(String laneUid) {
        try {
            ActiveFaultOrWeatherContext ctx = faultContextProvider.apply(laneUid);
            return ctx != null ? ctx : ActiveFaultOrWeatherContext.NONE;
        } catch (RuntimeException ignored) {
            return ActiveFaultOrWeatherContext.NONE;
        }
    }

    static String normalizeUsername(String raw) {
        if (raw == null) {
            return OperatorAssessmentModels.UNATTRIBUTED_USERNAME;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "unknown".equalsIgnoreCase(trimmed) || "-".equals(trimmed)) {
            return OperatorAssessmentModels.UNATTRIBUTED_USERNAME;
        }
        return trimmed;
    }

    private static String normalizeLaneUid(String raw) {
        if (raw == null || raw.isBlank()) {
            return "UNKNOWN";
        }
        return raw.trim();
    }

    private static Set<String> normalizeLaneFilter(Set<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String s : raw) {
            if (s != null && !s.isBlank() && !"NONE".equalsIgnoreCase(s.trim())) {
                out.add(s.trim());
            }
        }
        return out.isEmpty() ? Set.of() : Collections.unmodifiableSet(out);
    }

    private static boolean isAutomatedActor(String username, SubmissionMode mode) {
        return mode == SubmissionMode.EML_AUTO
                || mode == SubmissionMode.EXT_OCC_AUTO
                || Adjudication.EML_AUTO_ADJUDICATOR_USERNAME.equalsIgnoreCase(username)
                || Adjudication.EXTENDED_OCCUPANCY_AUTO_ADJUDICATOR_USERNAME.equalsIgnoreCase(username);
    }

    private static void incrementModeCounter(OperatorDailyRollup r, SubmissionMode mode) {
        switch (mode) {
            case EVENT_DETAILS -> r.eventDetailsCount++;
            case QUICK_VIEW -> r.quickViewCount++;
            case BULK_UI -> r.bulkUiCount++;
            case EML_AUTO -> r.emlAutoCount++;
            case EXT_OCC_AUTO -> r.extOccAutoCount++;
            case LEGACY_UNCLASSIFIED -> r.legacyUnclassifiedCount++;
        }
    }

    private static Map<String, Long> buildModeCountsMap(
            long eventDetails,
            long quickView,
            long bulkUi,
            long emlAuto,
            long extOccAuto,
            long legacy
    ) {
        Map<String, Long> m = new LinkedHashMap<>();
        m.put(SubmissionMode.EVENT_DETAILS.name(), eventDetails);
        m.put(SubmissionMode.QUICK_VIEW.name(), quickView);
        m.put(SubmissionMode.BULK_UI.name(), bulkUi);
        m.put(SubmissionMode.EML_AUTO.name(), emlAuto);
        m.put(SubmissionMode.EXT_OCC_AUTO.name(), extOccAuto);
        m.put(SubmissionMode.LEGACY_UNCLASSIFIED.name(), legacy);
        return Collections.unmodifiableMap(m);
    }

    private static Instant epochSecToInstant(double epochSec, Instant fallback) {
        if (Double.isFinite(epochSec) && epochSec > 0.0) {
            long whole = (long) Math.floor(epochSec);
            long nanos = Math.round((epochSec - whole) * 1_000_000_000.0);
            if (nanos >= 1_000_000_000L) {
                whole++;
                nanos -= 1_000_000_000L;
            }
            return Instant.ofEpochSecond(whole, Math.max(0L, nanos));
        }
        return fallback;
    }
}
