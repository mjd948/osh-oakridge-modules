package com.botts.impl.system.lane.helpers.eml;

import com.botts.impl.system.lane.AdjudicationControl;
import com.botts.impl.system.lane.LaneSystem;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.command.CommandData;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.common.IdEncoder;
import org.sensorhub.api.data.IDataProducerModule;
import org.sensorhub.api.data.IObsData;
import org.sensorhub.api.data.ObsEvent;
import org.sensorhub.api.datastore.obs.DataStreamKey;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.event.EventUtils;
import org.sensorhub.impl.system.CommandStreamTransactionHandler;
import org.sensorhub.impl.system.SystemDatabaseTransactionHandler;
import org.sensorhub.impl.utils.rad.eml.EmlEvaluationResult;
import org.sensorhub.impl.utils.rad.eml.PendingEmlAutoAdjudicationRegistry;
import org.sensorhub.impl.utils.rad.eml.PendingExtendedOccupancyAutoAdjudicationRegistry;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Listens for persisted Rapiscan Occupancy observations that were pre-marked
 * by EML as Non-Threat releases and submits a durable automated Adjudication
 * command on the enclosing lane's adjudicationControl stream.
 */
public final class EmlAutoAdjudicationHelper implements AutoCloseable {
    private static final Logger logger = LoggerFactory.getLogger(EmlAutoAdjudicationHelper.class);
    private static final AtomicLong CORRELATION_IDS = new AtomicLong(1_000_000L);
    private static final ExecutorService SHARED_VIRTUAL_EXECUTOR =
            Executors.newVirtualThreadPerTaskExecutor();

    // Fixed leading scalar field indices shared by Occupancy and OccupancyExtended DataBlocks.
    private static final int OCC_SAMPLING_TIME_IDX = 0;
    private static final int OCC_COUNT_IDX = 1;
    private static final int OCC_GAMMA_ALARM_IDX = 5;
    private static final int OCC_NEUTRON_ALARM_IDX = 6;
    private static final int OCC_ADJUDICATED_IDS_COUNT_IDX = 9;
    private static final int OCC_MIN_HEADER_ATOMS = 10;

    private final LaneSystem laneSystem;
    private final ISensorHub hub;
    private final IDataProducerModule<?> occupancyProducer;
    private final IObsStore occupancyObsStore;
    private final IdEncoder obsIdEncoder;
    private final Map<BigId, DataComponent> recordStructureCache = new ConcurrentHashMap<>();
    private final Object taskLock = new Object();
    private final Deque<Runnable> pendingTasks = new ArrayDeque<>();
    private boolean drainActive = false;
    private Future<?> activeTask;
    private volatile Flow.Subscription subscription;
    private volatile boolean stopped = false;
    private volatile boolean subscriptionRequested;

    public EmlAutoAdjudicationHelper(
            LaneSystem laneSystem,
            IDataProducerModule<?> occupancyProducer,
            IObsStore occupancyObsStore) {
        this.laneSystem = laneSystem;
        this.hub = laneSystem.getParentHub();
        this.occupancyProducer = occupancyProducer;
        this.occupancyObsStore = occupancyObsStore;
        this.obsIdEncoder = hub.getIdEncoders().getObsIdEncoder();
        subscribe();
    }

    private void subscribe() {
        String producerUid = occupancyProducer.getUniqueIdentifier();
        if (producerUid == null || producerUid.isBlank())
            return;

        hub.getEventBus().newSubscription(ObsEvent.class)
                .withTopicID(EventUtils.getDataStreamDataTopicID(producerUid, OccupancyOutput.NAME))
                .subscribe(this::onOccupancyEvent)
                .thenAccept(sub -> {
                    if (stopped) {
                        sub.cancel();
                        return;
                    }
                    this.subscription = sub;
                    sub.request(Long.MAX_VALUE);
                });
        subscriptionRequested = true;
    }

    void onOccupancyEvent(ObsEvent event) {
        if (stopped || event == null || event.getObservations() == null)
            return;

        String producerUid = occupancyProducer.getUniqueIdentifier();
        for (IObsData obs : event.getObservations()) {
            if (obs == null || obs.getResult() == null)
                continue;

            DataBlock block = obs.getResult();
            if (block.getAtomCount() < OCC_MIN_HEADER_ATOMS)
                continue;

            boolean gammaAlarm = block.getBooleanValue(OCC_GAMMA_ALARM_IDX);
            boolean neutronAlarm = block.getBooleanValue(OCC_NEUTRON_ALARM_IDX);
            if (neutronAlarm) {
                // Absolute Neutron Safety: NEVER auto-adjudicate neutron or gamma+neutron alarms.
                double samplingTime = block.getDoubleValue(OCC_SAMPLING_TIME_IDX);
                int occupancyCount = block.getIntValue(OCC_COUNT_IDX);
                PendingExtendedOccupancyAutoAdjudicationRegistry.claim(producerUid, samplingTime, occupancyCount);
                PendingEmlAutoAdjudicationRegistry.remove(producerUid, samplingTime, occupancyCount);
                continue;
            }
            // Fast-reject non-alarming occupancies with zero DB lookups and zero allocations.
            if (!gammaAlarm)
                continue;

            double samplingTime = block.getDoubleValue(OCC_SAMPLING_TIME_IDX);
            int occupancyCount = block.getIntValue(OCC_COUNT_IDX);

            PendingExtendedOccupancyAutoAdjudicationRegistry.ExtendedOccupancyEvaluation extEval =
                    PendingExtendedOccupancyAutoAdjudicationRegistry.claim(
                            producerUid, samplingTime, occupancyCount);
            boolean hasExtOccMarker = extEval == null
                    && hasAdjudicationMarker(block, Adjudication.EXTENDED_OCCUPANCY_GAMMA_MARKER);
            if (extEval != null || hasExtOccMarker) {
                DataComponent struct = resolveRecordStructure(obs);
                Occupancy occupancy = OccupancyExtended.readOccupancy(struct, block);
                if (extEval == null) {
                    extEval = PendingExtendedOccupancyAutoAdjudicationRegistry.ExtendedOccupancyEvaluation.create(
                            occupancy.getEndTime() - occupancy.getStartTime(),
                            laneSystem.getExtendedOccupancyThresholdMinutes(),
                            occupancy.getMaxGammaCount());
                }
                PendingEmlAutoAdjudicationRegistry.remove(
                        producerUid, occupancy.getSamplingTime(), occupancy.getOccupancyCount());
                final var capturedExtEval = extEval;
                enqueueTask(() -> submitAutoAdjudication(
                        producerUid,
                        obs,
                        occupancy,
                        Adjudication.EXTENDED_OCCUPANCY_GAMMA_CODE,
                        Adjudication.EXTENDED_OCCUPANCY_AUTO_ADJUDICATOR_USERNAME,
                        capturedExtEval.feedback(),
                        "Extended Occupancy Gamma Alarm"));
                continue;
            }

            EmlEvaluationResult eval = PendingEmlAutoAdjudicationRegistry.claim(
                    producerUid, samplingTime, occupancyCount);
            if (eval == null)
                continue;

            DataComponent struct = resolveRecordStructure(obs);
            Occupancy occupancy = OccupancyExtended.readOccupancy(struct, block);
            enqueueTask(() -> submitAutoAdjudication(
                    producerUid,
                    obs,
                    occupancy,
                    Adjudication.EML_NON_THREAT_CODE,
                    Adjudication.EML_AUTO_ADJUDICATOR_USERNAME,
                    eval.toAdjudicationFeedback(),
                    "EML Non-Threat"));
        }
    }

    private static boolean hasAdjudicationMarker(DataBlock block, String marker) {
        int count = block.getIntValue(OCC_ADJUDICATED_IDS_COUNT_IDX);
        if (count <= 0 || count > 256)
            return false;
        int maxIdx = Math.min(OCC_ADJUDICATED_IDS_COUNT_IDX + count, block.getAtomCount() - 1);
        for (int i = OCC_ADJUDICATED_IDS_COUNT_IDX + 1; i <= maxIdx; i++) {
            if (marker.equals(block.getStringValue(i)))
                return true;
        }
        return false;
    }

    private void enqueueTask(Runnable task) {
        if (stopped || task == null)
            return;
        synchronized (taskLock) {
            if (stopped)
                return;
            pendingTasks.addLast(task);
            if (!drainActive) {
                drainActive = true;
                activeTask = SHARED_VIRTUAL_EXECUTOR.submit(this::drainTasks);
            }
        }
    }

    private void drainTasks() {
        while (true) {
            Runnable next;
            synchronized (taskLock) {
                next = pendingTasks.pollFirst();
                if (next == null) {
                    drainActive = false;
                    activeTask = null;
                    taskLock.notifyAll();
                    return;
                }
            }
            try {
                next.run();
            } catch (Throwable t) {
                if (!stopped) {
                    logger.error("Unexpected failure in EML auto-adjudication task on {}",
                            laneSystem.getUniqueIdentifier(), t);
                }
            }
        }
    }

    private void submitAutoAdjudication(
            String producerUid,
            IObsData obs,
            Occupancy occupancy,
            int adjudicationCode,
            String senderUsername,
            String feedback,
            String label) {
        try {
            BigId obsKey = resolvePersistedObsId(producerUid, obs, occupancy);
            if (obsKey == null) {
                logger.warn("Could not locate persisted occupancy ID for {} auto-adjudication on {}",
                        label, laneSystem.getUniqueIdentifier());
                return;
            }

            String encodedObsId = obsIdEncoder.encodeID(obsKey);
            Adjudication adjudication = new Adjudication.Builder()
                    .feedback(feedback)
                    .adjudicationCode(adjudicationCode)
                    .isotopes(List.of())
                    .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                    .filePaths(List.of())
                    .occupancyObsId(encodedObsId)
                    .vehicleId("")
                    .build();

            var db = hub.getDatabaseRegistry().getFederatedDatabase();
            var sysTxnHandler = new SystemDatabaseTransactionHandler(hub.getEventBus(), db);
            CommandStreamTransactionHandler cmdTxn = sysTxnHandler.getCommandStreamHandler(
                    laneSystem.getUniqueIdentifier(), AdjudicationControl.NAME);
            if (cmdTxn == null) {
                logger.warn("Adjudication command stream handler unavailable on {}", laneSystem.getUniqueIdentifier());
                return;
            }

            var cmd = new CommandData.Builder()
                    .withSender(senderUsername)
                    .withCommandStream(cmdTxn.getCommandStreamKey().getInternalID())
                    .withParams(Adjudication.fromAdjudication(adjudication))
                    .build();

            ICommandStatus status = cmdTxn.submitCommand(
                    CORRELATION_IDS.incrementAndGet(),
                    cmd,
                    10,
                    TimeUnit.SECONDS).get(10, TimeUnit.SECONDS);

            if (status.getStatusCode() != ICommandStatus.CommandStatusCode.COMPLETED) {
                logger.warn("{} auto-adjudication returned {} on {}: {}",
                        label, status.getStatusCode(), laneSystem.getUniqueIdentifier(), status.getMessage());
            } else {
                logger.info("Auto-adjudicated occupancy {} on {} as {} (code={})",
                        encodedObsId, laneSystem.getConfiguration().name, label, adjudicationCode);
            }
        } catch (Exception e) {
            if (!stopped) {
                logger.error("Failed to persist {} auto-adjudication on {}",
                        label, laneSystem.getUniqueIdentifier(), e);
            }
        }
    }

    static final int PERSISTED_OBS_MAX_ATTEMPTS = 20;
    static final long PERSISTED_OBS_INITIAL_RETRY_MS = 100L;
    static final long PERSISTED_OBS_RETRY_MS = 250L;
    static final long PERSISTED_OBS_MAX_RETRY_MS = 1_000L;
    static final int PERSISTED_OBS_COMMIT_STRIDE = 4;
    static final long PHENOMENON_TIME_TOLERANCE_MS = 5L;

    BigId resolvePersistedObsId(String producerUid, IObsData eventObs, Occupancy targetOccupancy) {
        return resolvePersistedObsId(
                occupancyObsStore,
                producerUid,
                eventObs,
                targetOccupancy,
                PERSISTED_OBS_MAX_ATTEMPTS,
                PERSISTED_OBS_INITIAL_RETRY_MS,
                PERSISTED_OBS_RETRY_MS,
                () -> stopped);
    }

    static BigId resolvePersistedObsId(
            IObsStore obsStore,
            String producerUid,
            IObsData eventObs,
            Occupancy targetOccupancy,
            int maxAttempts,
            long initialRetryMs,
            long retryMs,
            BooleanSupplier isStopped) {
        Instant phenomenonTime = eventObs.getPhenomenonTime();
        var timeFilter = new ObsFilter.Builder()
                .withSystems()
                    .withUniqueIDs(producerUid)
                    .done()
                .withDataStreams()
                    .withOutputNames(OccupancyOutput.NAME)
                    .done()
                .withPhenomenonTime();
        ObsFilter filter = (phenomenonTime != null
                ? timeFilter.withRange(
                        phenomenonTime.minusMillis(PHENOMENON_TIME_TOLERANCE_MS),
                        phenomenonTime.plusMillis(PHENOMENON_TIME_TOLERANCE_MS))
                : timeFilter.withAllTimes())
                .done()
                .build();

        Map<BigId, DataComponent> structCache = new HashMap<>();
        for (int attempt = 0; attempt < maxAttempts && !isStopped.getAsBoolean(); attempt++) {
            if (attempt == 1 || (attempt > 1 && attempt % PERSISTED_OBS_COMMIT_STRIDE == 0)) {
                // DataStreamTransactionHandler publishes ObsEvent prior to calling
                // obsStore.add(obs), and PostgisBatchObsStoreImpl buffers queued
                // observations in memory until commit() or autoCommitPeriod.
                // Commit on first miss and throttle subsequent forced commits.
                try {
                    obsStore.commit();
                } catch (Exception e) {
                    logger.debug("Batch commit while resolving persisted occupancy on {} failed (will retry)",
                            producerUid, e);
                }
            }

            List<Map.Entry<BigId, IObsData>> entries;
            try (var stream = obsStore.selectEntries(filter)) {
                entries = stream.toList();
            }
            if (!entries.isEmpty()) {
                for (var entry : entries) {
                    IObsData candidateObs = entry.getValue();
                    if (candidateObs == null || candidateObs.getResult() == null)
                        continue;
                    BigId dsId = candidateObs.getDataStreamID();
                    DataComponent struct = dsId != null
                            ? structCache.computeIfAbsent(dsId, ignored -> resolveRecordStructure(obsStore, candidateObs))
                            : resolveRecordStructure(obsStore, candidateObs);
                    Occupancy candidate = OccupancyExtended.readOccupancy(struct, candidateObs.getResult());
                    if (candidate.getOccupancyCount() == targetOccupancy.getOccupancyCount()) {
                        return entry.getKey();
                    }
                }
            }
            if (attempt + 1 < maxAttempts && !isStopped.getAsBoolean()) {
                long sleepMs = attempt == 0
                        ? initialRetryMs
                        : Math.min(PERSISTED_OBS_MAX_RETRY_MS, retryMs << Math.min(attempt - 1, 2));
                try {
                    Thread.sleep(Math.max(1L, sleepMs));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
        return null;
    }

    private DataComponent resolveRecordStructure(IObsData obs) {
        if (obs == null || obs.getDataStreamID() == null)
            return null;
        DataComponent cached = recordStructureCache.get(obs.getDataStreamID());
        if (cached != null)
            return cached;
        DataComponent resolved = resolveRecordStructure(occupancyObsStore, obs);
        if (resolved != null)
            recordStructureCache.putIfAbsent(obs.getDataStreamID(), resolved);
        return resolved;
    }

    private static DataComponent resolveRecordStructure(IObsStore obsStore, IObsData obs) {
        try {
            var ds = obsStore.getDataStreams().get(new DataStreamKey(obs.getDataStreamID()));
            return ds != null ? ds.getRecordStructure() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Whether this helper subscribed; false when its occupancy producer had no UID yet. */
    public boolean isAttached() {
        return !stopped && subscriptionRequested;
    }

    public void stop() {
        stopped = true;
        Flow.Subscription sub = subscription;
        subscription = null;
        if (sub != null)
            sub.cancel();
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        synchronized (taskLock) {
            pendingTasks.clear();
            while (drainActive) {
                long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (remainingMillis <= 0L) {
                    if (activeTask != null)
                        activeTask.cancel(true);
                    break;
                }
                try {
                    taskLock.wait(remainingMillis);
                } catch (InterruptedException e) {
                    if (activeTask != null)
                        activeTask.cancel(true);
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        recordStructureCache.clear();
    }

    @Override
    public void close() {
        stop();
    }
}
