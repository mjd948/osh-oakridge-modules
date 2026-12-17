package com.botts.impl.system.lane;

import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.command.*;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.common.IdEncoder;
import org.sensorhub.api.datastore.obs.DataStreamKey;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.impl.sensor.AbstractSensorControl;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.interfaces.IAdjudicationCodeProvider;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vast.data.DataArrayImpl;
import org.vast.swe.SWEHelper;
import org.vast.util.TimeExtent;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntPredicate;

public class AdjudicationControl extends AbstractSensorControl<LaneSystem> implements IStreamingControlInterfaceWithResult {

    public record AdjudicationResultSummary(String occupancyObsId, int adjudicationCode) {}

    public record AdjudicationAuditEvent(
            String laneUid,
            String laneName,
            String occupancyObsId,
            String commandId,
            String username,
            Instant adjudicationTime,
            Instant occupancyEndTime,
            boolean isInitial,
            Integer priorAdjudicationCode,
            boolean hasGammaAlarm,
            boolean hasNeutronAlarm,
            Adjudication adjudication
    ) {}

    @FunctionalInterface
    public interface AdjudicationAuditListener {
        void onAdjudicationRecorded(AdjudicationAuditEvent event);
    }

    public static final String NAME = "adjudicationControl";
    public static final String LABEL = "Adjudication Control";
    public static final String DESCRIPTION = "Control interface for adjudicating occupancy events";

    public static final String RES_NAME = "adjudicationResult";
    public static final String RES_LABEL = "Adjudication Result";
    public static final String RES_DESCRIPTION = "Adjudications of occupancy events";

    /**
     * Extended command ACK timeout (25 s) so cold {@code PARQUET_PRIMARY} archive adjudications
     * on slower filesystems (e.g. Windows 9P NTFS) do not prematurely return {@code PENDING}
     * at OSH's 5-second default before {@code obsStore.put(...)} commits.
     */
    public static final long ADJUDICATION_ACK_TIMEOUT_MS = 25_000L;
    public static final int MAX_CONCURRENT_ADJUDICATION_COMMANDS = 8;

    private static final int OBSERVATION_LOCK_STRIPES = 64;
    private static final Object[] OBSERVATION_LOCKS = createObservationLocks();
    private static final int MAX_TRACKED_OBSERVATION_TIMESTAMPS = 100_000;
    private static final Map<BigId, Instant> LAST_ADJUDICATION_TIME_BY_OBS =
            Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<BigId, Instant> eldest) {
                    return size() > MAX_TRACKED_OBSERVATION_TIMESTAMPS;
                }
            });
    static final String GENERIC_OBSERVATION_ERROR =
            "Unable to adjudicate the specified occupancy observation.";
    static final String GENERIC_COMMAND_FAILURE_ERROR =
            "Failed to process adjudication command.";
    private static final ExecutorService ADJUDICATION_EXECUTOR =
            Executors.newVirtualThreadPerTaskExecutor();
    private static final DataComponent SHARED_RESULT_STRUCTURE = createResultStructure();
    private static final Object SHARED_RESULT_STRUCTURE_LOCK = new Object();
    private static final Logger STATIC_LOG = LoggerFactory.getLogger(AdjudicationControl.class);
    private static final Map<ISensorHub, CopyOnWriteArrayList<Consumer<String>>> OFFLINE_RELEASE_HOOKS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<ISensorHub, CopyOnWriteArrayList<AdjudicationAuditListener>> HUB_AUDIT_LISTENERS =
            Collections.synchronizedMap(new WeakHashMap<>());

    DataComponent commandStructure;
    DataComponent resultStructure;
    RADHelper fac;
    IdEncoder obsIdEncoder;
    IObsStore obsStore;
    private final Object resultStructureLock = new Object();
    private final CopyOnWriteArrayList<AdjudicationAuditListener> auditListeners = new CopyOnWriteArrayList<>();

    private static Object[] createObservationLocks() {
        Object[] locks = new Object[OBSERVATION_LOCK_STRIPES];
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new Object();
        }
        return locks;
    }

    public static DataComponent createResultStructure() {
        RADHelper helper = new RADHelper();
        return helper.createRecord()
                .name(RES_NAME)
                .label(RES_LABEL)
                .description(RES_DESCRIPTION)
                .definition(RADHelper.getRadUri("Adjudication"))
                .addField("username", helper.createText()
                        .label("Username")
                        .definition(SWEHelper.getPropertyUri("Username"))
                        .build())
                .addAllFields(helper.createAdjudicationRecord())
                .build();
    }

    public static ExecutorService getAdjudicationExecutor() {
        return ADJUDICATION_EXECUTOR;
    }

    public static void registerOfflineReleaseHook(ISensorHub hub, Consumer<String> hook) {
        if (hub == null || hook == null) {
            return;
        }
        synchronized (OFFLINE_RELEASE_HOOKS) {
            OFFLINE_RELEASE_HOOKS
                    .computeIfAbsent(hub, k -> new CopyOnWriteArrayList<>())
                    .addIfAbsent(hook);
        }
    }

    public static void unregisterOfflineReleaseHook(ISensorHub hub, Consumer<String> hook) {
        if (hub == null || hook == null) {
            return;
        }
        synchronized (OFFLINE_RELEASE_HOOKS) {
            CopyOnWriteArrayList<Consumer<String>> hooks = OFFLINE_RELEASE_HOOKS.get(hub);
            if (hooks != null) {
                hooks.remove(hook);
                if (hooks.isEmpty()) {
                    OFFLINE_RELEASE_HOOKS.remove(hub);
                }
            }
        }
    }

    static void notifyOfflineReleaseHooks(ISensorHub hub, String systemUid) {
        if (hub == null || systemUid == null || systemUid.isBlank()) {
            return;
        }
        CopyOnWriteArrayList<Consumer<String>> hooks;
        synchronized (OFFLINE_RELEASE_HOOKS) {
            hooks = OFFLINE_RELEASE_HOOKS.get(hub);
        }
        if (hooks == null || hooks.isEmpty()) {
            return;
        }
        for (Consumer<String> hook : hooks) {
            try {
                hook.accept(systemUid);
            } catch (Throwable t) {
                STATIC_LOG.debug("Ignoring offline adjudication release hook failure for {}: {}", systemUid, t.getMessage());
            }
        }
    }

    public static void registerHubAuditListener(ISensorHub hub, AdjudicationAuditListener listener) {
        if (hub == null || listener == null) {
            return;
        }
        synchronized (HUB_AUDIT_LISTENERS) {
            HUB_AUDIT_LISTENERS
                    .computeIfAbsent(hub, k -> new CopyOnWriteArrayList<>())
                    .addIfAbsent(listener);
        }
    }

    public static void unregisterHubAuditListener(ISensorHub hub, AdjudicationAuditListener listener) {
        if (hub == null || listener == null) {
            return;
        }
        synchronized (HUB_AUDIT_LISTENERS) {
            CopyOnWriteArrayList<AdjudicationAuditListener> listeners = HUB_AUDIT_LISTENERS.get(hub);
            if (listeners != null) {
                listeners.remove(listener);
                if (listeners.isEmpty()) {
                    HUB_AUDIT_LISTENERS.remove(hub);
                }
            }
        }
    }

    static void notifyHubAuditListeners(ISensorHub hub, AdjudicationAuditEvent event) {
        if (hub == null || event == null) {
            return;
        }
        CopyOnWriteArrayList<AdjudicationAuditListener> listeners;
        synchronized (HUB_AUDIT_LISTENERS) {
            if (HUB_AUDIT_LISTENERS.isEmpty()) {
                return;
            }
            try {
                listeners = HUB_AUDIT_LISTENERS.get(hub);
            } catch (Throwable t) {
                STATIC_LOG.debug("Ignoring hub adjudication audit listener lookup failure: {}", t.getMessage());
                return;
            }
        }
        if (listeners == null || listeners.isEmpty()) {
            return;
        }
        for (AdjudicationAuditListener listener : listeners) {
            try {
                listener.onAdjudicationRecorded(event);
            } catch (Throwable t) {
                STATIC_LOG.debug("Ignoring hub adjudication audit listener failure: {}", t.getMessage());
            }
        }
    }

    protected AdjudicationControl(LaneSystem parentSensor) {
        super(NAME, parentSensor);

        var hub = getParentProducer().getParentHub();
        obsIdEncoder = hub.getIdEncoders().getObsIdEncoder();

        fac = new RADHelper();

        this.commandStructure = fac.createAdjudicationRecord();
        this.resultStructure = createResultStructure();
    }

    public void setObsStore(IObsStore obsStore) {
        this.obsStore = obsStore;
    }

    public void addAuditListener(AdjudicationAuditListener listener) {
        if (listener != null) {
            auditListeners.addIfAbsent(listener);
        }
    }

    public void removeAuditListener(AdjudicationAuditListener listener) {
        if (listener != null) {
            auditListeners.remove(listener);
        }
    }

    private void notifyAuditListeners(AdjudicationAuditEvent event) {
        if (event == null || auditListeners.isEmpty()) {
            return;
        }
        for (AdjudicationAuditListener listener : auditListeners) {
            try {
                listener.onAdjudicationRecorded(event);
            } catch (Throwable t) {
                getLogger().debug("Ignoring adjudication audit listener failure: {}", t.getMessage());
            }
        }
    }

    static boolean isFirstNonSyntheticAdjudication(List<String> existingIds) {
        if (existingIds == null || existingIds.isEmpty()) {
            return true;
        }
        for (String id : existingIds) {
            if (id != null && !id.isBlank() && !Adjudication.isSyntheticMarker(id)) {
                return false;
            }
        }
        return true;
    }

    static Instant epochSecondsToInstant(double epochSec, Instant fallback) {
        if (Double.isFinite(epochSec) && epochSec > 0.0) {
            long wholeSec = (long) Math.floor(epochSec);
            long nanos = Math.round((epochSec - wholeSec) * 1_000_000_000.0);
            if (nanos >= 1_000_000_000L) {
                wholeSec++;
                nanos -= 1_000_000_000L;
            }
            return Instant.ofEpochSecond(wholeSec, Math.max(0L, nanos));
        }
        return fallback;
    }

    @Override
    public int getMaxConcurrentCommands() {
        return MAX_CONCURRENT_ADJUDICATION_COMMANDS;
    }

    /**
     * Extends OSH's default 5-second command ACK window to {@link #ADJUDICATION_ACK_TIMEOUT_MS}
     * (25 s) so cold {@code PARQUET_PRIMARY} archive adjudications on Windows 9P NTFS complete
     * without prematurely returning {@code PENDING}.
     *
     * <p>Implements {@code IStreamingControlInterface.getCommandAckTimeoutMs()} (introduced in
     * {@code osh-core#18}); {@code @Override} is intentionally omitted while {@code ORNL/oscar@main}
     * pins an earlier {@code osh-core} commit for cross-repo CI compatibility.
     */
    public long getCommandAckTimeoutMs() {
        return ADJUDICATION_ACK_TIMEOUT_MS;
    }

    public static Object observationLockFor(BigId obsId) {
        int hash = Objects.hashCode(obsId);
        hash ^= (hash >>> 16);
        return OBSERVATION_LOCKS[hash & (OBSERVATION_LOCK_STRIPES - 1)];
    }

    @Override
    public CompletableFuture<ICommandStatus> submitCommand(ICommandData command) {
        var parent = getParentProducer();
        var hub = parent.getParentHub();
        String laneUid = parent.getUniqueIdentifier();
        String laneName = parent.getName() != null && !parent.getName().isBlank()
                ? parent.getName()
                : laneUid;
        String dbLookupUid = parent.getParentSystemUID() != null
                ? parent.getParentSystemUID()
                : laneUid;

        return executeAdjudicationAsync(
                hub,
                command,
                laneUid,
                laneName,
                this::isAdjudicationCodeSupported,
                obsId -> this.obsStore,
                obsId -> resolveLiveWriteObsStore(hub, dbLookupUid, obsId),
                this.resultStructure,
                this.resultStructureLock,
                this::notifyAuditListeners,
                getLogger()
        );
    }

    private static IObsStore resolveLiveWriteObsStore(ISensorHub hub, String systemUID, BigId decodedObsId) {
        if (hub == null) {
            return null;
        }
        if (systemUID != null && hub.getSystemDriverRegistry() != null) {
            var obsDb = hub.getSystemDriverRegistry().getDatabase(systemUID);
            if (obsDb != null && !obsDb.isReadOnly() && obsDb.getObservationStore() != null) {
                return obsDb.getObservationStore();
            }
        }
        if (decodedObsId != null && hub.getDatabaseRegistry() != null) {
            var byScope = hub.getDatabaseRegistry().getObsDatabaseByNum(decodedObsId.getScope());
            if (byScope != null && !byScope.isReadOnly() && byScope.getObservationStore() != null) {
                return byScope.getObservationStore();
            }
        }
        return null;
    }

    /**
     * Asynchronously executes a stateless adjudication command on the shared virtual-thread
     * executor. Shared by live {@link AdjudicationControl} instances and offline fallback
     * adjudication receivers so validation, striped locking, occupancy mutation, audit event
     * publication, and inline {@code adjudicationResult} construction remain 100% identical.
     */
    public static CompletableFuture<ICommandStatus> executeAdjudicationAsync(
            ISensorHub hub,
            ICommandData command,
            String laneUid,
            String laneName,
            IntPredicate codeValidator,
            Function<BigId, IObsStore> readObsStoreResolver,
            Function<BigId, IObsStore> writeObsStoreResolver,
            DataComponent resultStructureTemplate,
            Object resultStructureLock,
            AdjudicationAuditListener auditListener,
            Logger logger) {
        Instant start = Instant.now();
        return CompletableFuture.supplyAsync(() -> executeAdjudication(
                hub,
                command,
                start,
                laneUid,
                laneName,
                codeValidator,
                readObsStoreResolver,
                writeObsStoreResolver,
                resultStructureTemplate,
                resultStructureLock,
                auditListener,
                logger
        ), ADJUDICATION_EXECUTOR);
    }

    /**
     * Synchronously executes the core stateless adjudication workflow and returns the resulting
     * {@link ICommandStatus} ({@code COMPLETED} with inline {@code adjudicationResult}, or
     * {@code FAILED} with an operator-readable error message).
     */
    public static ICommandStatus executeAdjudication(
            ISensorHub hub,
            ICommandData command,
            Instant start,
            String laneUid,
            String laneName,
            IntPredicate codeValidator,
            Function<BigId, IObsStore> readObsStoreResolver,
            Function<BigId, IObsStore> writeObsStoreResolver,
            DataComponent resultStructureTemplate,
            Object resultStructureLock,
            AdjudicationAuditListener auditListener,
            Logger logger) {
        Logger log = logger != null ? logger : STATIC_LOG;
        Instant effectiveStart = start != null ? start : Instant.now();
        try {
            DataBlock cmdData = command.getParams();
            var adj = Adjudication.toAdjudication(cmdData);

            IntPredicate effectiveValidator = codeValidator != null
                    ? codeValidator
                    : code -> isAdjudicationCodeSupported(hub, code);
            if (!effectiveValidator.test(adj.getAdjudicationCode())) {
                return CommandStatus.failed(command.getID(), "Unknown adjudication code: " + adj.getAdjudicationCode()
                        + ". Use a built-in code (0-11) or a configured custom disposition code.");
            }

            // Validate obs ID is present
            String occupancyObsId = adj.getOccupancyObsId();
            if (occupancyObsId == null || occupancyObsId.isBlank()) {
                return CommandStatus.failed(command.getID(), "Occupancy Observation ID field must not be blank.");
            }

            // Validate obs ID is valid
            IdEncoder obsIdEncoder = hub.getIdEncoders().getObsIdEncoder();
            BigId decodedObsId;
            try {
                decodedObsId = obsIdEncoder.decodeID(occupancyObsId);
            } catch (Exception e) {
                log.debug("Failed to decode occupancy observation ID '{}': {}", occupancyObsId, e.getMessage());
                return CommandStatus.failed(command.getID(), GENERIC_OBSERVATION_ERROR);
            }
            if (decodedObsId == null) {
                log.debug("Occupancy observation ID '{}' decoded to null", occupancyObsId);
                return CommandStatus.failed(command.getID(), GENERIC_OBSERVATION_ERROR);
            }

            if (adj.getSecondaryInspectionStatus() == null) {
                return CommandStatus.failed(command.getID(), "Please specify a secondary inspection status");
            }

            IObsStore readObsStore = readObsStoreResolver != null ? readObsStoreResolver.apply(decodedObsId) : null;
            if (readObsStore == null) {
                return CommandStatus.failed(command.getID(), "Please attach this lane to a database, or restart the lane");
            }

            AdjudicationAuditEvent auditEvent;
            // Use server receipt timestamp rather than client-supplied issueTime for recency ordering.
            Instant commandRecencyTime = effectiveStart;

            // Append this immutable adjudication command ID to the occupancy's adjudication list.
            // Lock per observation stripe so distinct alarms adjudicate concurrently (enabling
            // tiered-store cold-read and overlay-write batching) while concurrent updates to the
            // same observation remain strictly serialized across live and offline receivers.
            synchronized (observationLockFor(decodedObsId)) {
                var obs = readObsStore.get(decodedObsId);
                if (obs == null) {
                    log.debug("Occupancy observation {} not found in observation store", decodedObsId);
                    return CommandStatus.failed(command.getID(), GENERIC_OBSERVATION_ERROR);
                }

                var ds = readObsStore.getDataStreams().get(new DataStreamKey(obs.getDataStreamID()));
                if (ds == null) {
                    log.debug("Observation {} datastream {} not found", decodedObsId, obs.getDataStreamID());
                    return CommandStatus.failed(command.getID(), GENERIC_OBSERVATION_ERROR);
                }

                var dsDef = ds.getRecordStructure().getDefinition();
                var expectedDef = RADHelper.getRadUri("Occupancy");
                if (!Objects.equals(expectedDef, dsDef)) {
                    log.debug("Observation {} datastream definition {} is not an Occupancy stream", decodedObsId, dsDef);
                    return CommandStatus.failed(command.getID(), GENERIC_OBSERVATION_ERROR);
                }

                var commandId = hub.getIdEncoders().getCommandIdEncoder().encodeID(command.getID());
                var result = obs.getResult();
                // Schema-aware so RS350 occupancies (which carry the trailing
                // alarmCategoryCode field) are read/written with the matching
                // 17-field datablock layout. The base helpers would otherwise
                // produce a 16-field datablock that doesn't match the registered
                // datastream schema and crash the JSON serializer in put().
                var occupancyRecord = ds.getRecordStructure();
                var occupancy = OccupancyExtended.readOccupancy(occupancyRecord, result);

                // Capture initial vs. follow-up state strictly before mutating occupancy.
                boolean isInitial = isFirstNonSyntheticAdjudication(occupancy.getAdjudicatedIds());
                Integer priorAdjudicationCode = null;
                if (!isInitial) {
                    var latestCode = occupancy.getLatestAdjudicationCode();
                    if (latestCode.isPresent()) {
                        priorAdjudicationCode = latestCode.getAsInt();
                    }
                }
                Instant fallbackOccTime = obs.getResultTime() != null ? obs.getResultTime() : obs.getPhenomenonTime();
                Instant occupancyEndTime = epochSecondsToInstant(occupancy.getEndTime(), fallbackOccTime);
                boolean hasGammaAlarm = occupancy.hasGammaAlarm();
                boolean hasNeutronAlarm = occupancy.hasNeutronAlarm();
                if (hasNeutronAlarm && (adj.getAdjudicationCode() == Adjudication.EML_NON_THREAT_CODE
                        || adj.getAdjudicationCode() == Adjudication.EXTENDED_OCCUPANCY_GAMMA_CODE)) {
                    return CommandStatus.failed(command.getID(),
                            "Neutron alarms cannot be auto-adjudicated with gamma-only or EML non-threat codes.");
                }

                if (!occupancy.getAdjudicatedIds().contains(commandId)) {
                    occupancy.addAdjudicatedId(commandId);
                }
                Instant lastRecordedTime = LAST_ADJUDICATION_TIME_BY_OBS.get(decodedObsId);
                if (lastRecordedTime == null || !commandRecencyTime.isBefore(lastRecordedTime)) {
                    occupancy.recordAdjudicationCode(adj.getAdjudicationCode());
                    LAST_ADJUDICATION_TIME_BY_OBS.put(decodedObsId, commandRecencyTime);
                } else {
                    log.debug(
                            "Preserving newer adjudication disposition on observation {} (incoming issueTime={} < latest={})",
                            decodedObsId, commandRecencyTime, lastRecordedTime);
                }
                DataBlock newOccupancyResult = OccupancyExtended.writeOccupancy(occupancyRecord, occupancy);
                obs.getResult().setUnderlyingObject(newOccupancyResult.getUnderlyingObject());
                obs.getResult().updateAtomCount();

                IObsStore writeObsStore = writeObsStoreResolver != null ? writeObsStoreResolver.apply(decodedObsId) : null;
                if (writeObsStore == null) {
                    return CommandStatus.failed(command.getID(), "Please attach this lane to a database, or restart the lane");
                }
                writeObsStore.put(decodedObsId, obs);

                String effectiveLaneName = (laneName != null && !laneName.isBlank()) ? laneName : laneUid;
                auditEvent = new AdjudicationAuditEvent(
                        laneUid,
                        effectiveLaneName,
                        occupancyObsId,
                        commandId,
                        command.getSenderID(),
                        effectiveStart,
                        occupancyEndTime,
                        isInitial,
                        priorAdjudicationCode,
                        hasGammaAlarm,
                        hasNeutronAlarm,
                        adj
                );
            }

            if (auditListener != null) {
                try {
                    auditListener.onAdjudicationRecorded(auditEvent);
                } catch (Throwable t) {
                    log.debug("Ignoring adjudication audit listener failure: {}", t.getMessage());
                }
            }
            notifyHubAuditListeners(hub, auditEvent);

            DataBlock resultData;
            if (resultStructureTemplate != null) {
                Object lock = resultStructureLock != null ? resultStructureLock : resultStructureTemplate;
                synchronized (lock) {
                    resultData = buildResultData(resultStructureTemplate, adj, command.getSenderID());
                }
            } else {
                resultData = buildResultData(adj, command.getSenderID());
            }

            return new CommandStatus.Builder()
                    .withCommand(command.getID())
                    .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                    .withResult(CommandResult.withData(resultData))
                    .withExecutionTime(TimeExtent.endNow(effectiveStart))
                    .build();
        } catch (Exception e) {
            log.error("Adjudication command failed", e);
            return CommandStatus.failed(command.getID(), GENERIC_COMMAND_FAILURE_ERROR);
        }
    }

    @Override
    public DataComponent getCommandDescription() {
        return commandStructure;
    }

    public static boolean isAdjudicationCodeSupported(ISensorHub hub, int code) {
        if (code < 0)
            return false;
        if (code <= 11
                || code == Adjudication.EXTENDED_OCCUPANCY_GAMMA_CODE
                || code == Adjudication.EML_NON_THREAT_CODE)
            return true;

        if (hub == null || hub.getModuleRegistry() == null)
            return false;

        // Resolve on each submission so service configuration updates and module
        // loading order do not require reinitializing every lane.
        return hub.getModuleRegistry().getLoadedModules().stream()
                .filter(IAdjudicationCodeProvider.class::isInstance)
                .map(IAdjudicationCodeProvider.class::cast)
                .anyMatch(provider -> provider.isCustomAdjudicationCode(code));
    }

    protected boolean isAdjudicationCodeSupported(int code) {
        var parent = getParentProducer();
        ISensorHub hub = parent != null ? parent.getParentHub() : null;
        return isAdjudicationCodeSupported(hub, code);
    }

    @Override
    public DataComponent getResultDescription() {
        return resultStructure;
    }

    public static DataBlock buildResultData(Adjudication adjudication, String username) {
        synchronized (SHARED_RESULT_STRUCTURE_LOCK) {
            return buildResultData(SHARED_RESULT_STRUCTURE, adjudication, username);
        }
    }

    public static DataBlock buildResultData(DataComponent resultStructureTemplate, Adjudication adjudication, String username) {
        // build the result on a copy so the registered template returned by
        // getResultDescription() keeps its pristine variable-array sizes
        DataComponent resultCopy = resultStructureTemplate.copy();
        DataBlock dataBlock = resultCopy.createDataBlock();
        dataBlock.updateAtomCount();
        resultCopy.setData(dataBlock);

        int index = 0;

        dataBlock.setStringValue(index++, username == null ? "Unknown" : username);
        dataBlock.setStringValue(index++, adjudication.getFeedback());
        dataBlock.setIntValue(index++, adjudication.getAdjudicationCode());

        List<String> isotopes = adjudication.getIsotopes() != null ? adjudication.getIsotopes() : List.of();
        int isotopeCount = isotopes.size();
        if (isotopeCount > Adjudication.MAX_ISOTOPES) {
            throw new IllegalArgumentException("Isotope count exceeds maximum allowed (" + Adjudication.MAX_ISOTOPES + ")");
        }
        dataBlock.setIntValue(index++, isotopeCount);

        var isotopesArray = ((DataArrayImpl) resultCopy.getComponent("isotopes"));
        isotopesArray.updateSize();
        dataBlock.updateAtomCount();

        for (int i = 0; i < isotopeCount; i++)
            dataBlock.setStringValue(index++, isotopes.get(i));

        dataBlock.setStringValue(index++, adjudication.getSecondaryInspectionStatus().toString());

        List<String> filePaths = adjudication.getFilePaths() != null ? adjudication.getFilePaths() : List.of();
        int filePathCount = filePaths.size();
        if (filePathCount > Adjudication.MAX_FILE_PATHS) {
            throw new IllegalArgumentException("File path count exceeds maximum allowed (" + Adjudication.MAX_FILE_PATHS + ")");
        }
        dataBlock.setIntValue(index++, filePathCount);

        var filePathsArray = ((DataArrayImpl) resultCopy.getComponent("filePaths"));
        filePathsArray.updateSize();
        dataBlock.updateAtomCount();

        for (int i = 0; i < filePathCount; i++)
            dataBlock.setStringValue(index++, filePaths.get(i));

        dataBlock.setStringValue(index++, adjudication.getOccupancyObsId());
        dataBlock.setStringValue(index, adjudication.getVehicleId());

        return dataBlock;
    }

    // Preserved with exact signature for reflection-based unit tests
    // (AdjudicationCodeMarkerBackfillTest, VehicleIncidentSearchAndReportTest, etc.).
    private DataBlock createResultData(Adjudication adjudication, String username) {
        synchronized (resultStructureLock) {
            return buildResultData(resultStructure, adjudication, username);
        }
    }

    /**
     * Parses {@code occupancyObsId} and {@code adjudicationCode} from a completed
     * {@link AdjudicationControl} command status inline result record.
     */
    public static Optional<AdjudicationResultSummary> extractCompletedResultSummary(ICommandStatus status) {
        if (status == null || status.getStatusCode() != ICommandStatus.CommandStatusCode.COMPLETED)
            return Optional.empty();
        var result = status.getResult();
        if (result == null || result.getInlineRecords() == null)
            return Optional.empty();
        var records = result.getInlineRecords().stream().toList();
        if (records.isEmpty() || records.get(0) == null)
            return Optional.empty();

        try {
            DataBlock block = records.get(0);
            // Layout written by createResultData(Adjudication, String):
            // 0: username, 1: feedback, 2: adjudicationCode, 3: isotopeCount,
            // 4..3+isotopeCount: isotopes, 4+isotopeCount: secondaryInspectionStatus,
            // 5+isotopeCount: filePathCount, 6+isotopeCount..5+isotopeCount+filePathCount: filePaths,
            // 6+isotopeCount+filePathCount: occupancyObsId, 7+isotopeCount+filePathCount: vehicleId
            int code = block.getIntValue(2);
            int isotopeCount = block.getIntValue(3);
            if (isotopeCount < 0)
                return Optional.empty();
            int filePathCountIndex = 5 + isotopeCount;
            int filePathCount = block.getIntValue(filePathCountIndex);
            if (filePathCount < 0)
                return Optional.empty();
            int occupancyObsIdIndex = 6 + isotopeCount + filePathCount;
            String occupancyObsId = block.getStringValue(occupancyObsIdIndex);
            if (occupancyObsId == null || occupancyObsId.isBlank() || code < 0)
                return Optional.empty();
            return Optional.of(new AdjudicationResultSummary(occupancyObsId, code));
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
