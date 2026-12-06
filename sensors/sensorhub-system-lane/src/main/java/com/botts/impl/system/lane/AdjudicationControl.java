package com.botts.impl.system.lane;

import net.opengis.swe.v20.DataArray;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import org.sensorhub.api.command.*;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.common.IdEncoder;
import org.sensorhub.api.data.ObsData;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.obs.DataStreamKey;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.impl.sensor.AbstractSensorControl;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.interfaces.IAdjudicationCodeProvider;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.vast.data.DataArrayImpl;
import org.vast.swe.SWEHelper;
import org.vast.util.TimeExtent;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
    private static final int MAX_CONCURRENT_ADJUDICATION_COMMANDS = 8;
    private static final int OBSERVATION_LOCK_STRIPES = 64;
    private static final ExecutorService ADJUDICATION_EXECUTOR =
            Executors.newVirtualThreadPerTaskExecutor();

    DataComponent commandStructure;
    DataComponent resultStructure;
    RADHelper fac;
    IdEncoder obsIdEncoder;
    IObsStore obsStore;
    private final Object[] observationLocks = new Object[OBSERVATION_LOCK_STRIPES];
    private final Object resultStructureLock = new Object();
    private final CopyOnWriteArrayList<AdjudicationAuditListener> auditListeners = new CopyOnWriteArrayList<>();

    protected AdjudicationControl(LaneSystem parentSensor) {
        super(NAME, parentSensor);
        for (int i = 0; i < observationLocks.length; i++) {
            observationLocks[i] = new Object();
        }

        var hub = getParentProducer().getParentHub();
        obsIdEncoder = hub.getIdEncoders().getObsIdEncoder();

        fac = new RADHelper();

        this.commandStructure = fac.createAdjudicationRecord();

        this.resultStructure = fac.createRecord()
                .name(RES_NAME)
                .label(RES_LABEL)
                .description(RES_DESCRIPTION)
                .definition(RADHelper.getRadUri("Adjudication"))
                .addField("username", fac.createText()
                        .label("Username")
                        .definition(SWEHelper.getPropertyUri("Username"))
                        .build())
                .addAllFields(fac.createAdjudicationRecord())
                .build();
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

    private Object observationLockFor(BigId obsId) {
        int hash = Objects.hashCode(obsId);
        hash ^= (hash >>> 16);
        return observationLocks[hash & (OBSERVATION_LOCK_STRIPES - 1)];
    }

    @Override
    public CompletableFuture<ICommandStatus> submitCommand(ICommandData command) {
        DataBlock cmdData = command.getParams();
        Instant start = Instant.now();
        return CompletableFuture.supplyAsync(() -> {
           try {
               var adj = Adjudication.toAdjudication(cmdData);

               if (!isAdjudicationCodeSupported(adj.getAdjudicationCode()))
                   return CommandStatus.failed(command.getID(), "Unknown adjudication code: " + adj.getAdjudicationCode()
                           + ". Use a built-in code (0-11) or a configured custom disposition code.");

               // Validate obs ID is present
               String occupancyObsId = adj.getOccupancyObsId();
               if (occupancyObsId == null || occupancyObsId.isBlank())
                   return CommandStatus.failed(command.getID(), "Occupancy Observation ID field must not be blank.");

               // Validate obs ID is valid
               BigId decodedObsId = obsIdEncoder.decodeID(occupancyObsId);
               if (decodedObsId == null)
                   return CommandStatus.failed(command.getID(), "The provided occupancy observation ID is invalid.");

               if (adj.getSecondaryInspectionStatus() == null)
                   return CommandStatus.failed(command.getID(), "Please specify a secondary inspection status");

               if (obsStore == null)
                   return CommandStatus.failed(command.getID(), "Please attach this lane to a database, or restart the lane");

               AdjudicationAuditEvent auditEvent;

               // ----------------------------------------------------------------------------------------------------------
               // Append this immutable adjudication command ID to the occupancy's adjudication list.
               // Lock per observation stripe so distinct alarms on the same lane adjudicate concurrently
               // (enabling tiered-store cold-read and overlay-write batching) while concurrent updates to
               // the same observation remain strictly serialized.
               synchronized (observationLockFor(decodedObsId)) {
                   var obs = obsStore.get(decodedObsId);
                   if (obs == null)
                       return CommandStatus.failed(command.getID(), "The provided occupancy observation ID was not found in the database.");

                   var ds = obsStore.getDataStreams().get(new DataStreamKey(obs.getDataStreamID()));
                   if (ds == null)
                       return CommandStatus.failed(command.getID(), "The provided occupancy observation ID is not part of an RPM");

                   var dsDef = ds.getRecordStructure().getDefinition();
                   var expectedDef = RADHelper.getRadUri("Occupancy");
                   if (!Objects.equals(expectedDef, dsDef))
                       return CommandStatus.failed(command.getID(), "The provided occupancy observation ID is not part of an RPM");

                   var commandId = getParentProducer().getParentHub().getIdEncoders().getCommandIdEncoder().encodeID(command.getID());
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

                   if (!occupancy.getAdjudicatedIds().contains(commandId)) {
                       occupancy.addAdjudicatedId(commandId);
                   }
                   occupancy.recordAdjudicationCode(adj.getAdjudicationCode());
                   DataBlock newOccupancyResult = OccupancyExtended.writeOccupancy(occupancyRecord, occupancy);
                   obs.getResult().setUnderlyingObject(newOccupancyResult.getUnderlyingObject());
                   obs.getResult().updateAtomCount();

                   String systemUID = getParentProducer().getParentSystemUID() != null ?
                           getParentProducer().getParentSystemUID() :
                           getParentProducer().getUniqueIdentifier();
                   var obsDb = getParentProducer().getParentHub().getSystemDriverRegistry().getDatabase(systemUID);

                   obsDb.getObservationStore().put(decodedObsId, obs);

                   String laneUid = getParentProducer().getUniqueIdentifier();
                   String laneName = getParentProducer().getName() != null && !getParentProducer().getName().isBlank()
                           ? getParentProducer().getName()
                           : laneUid;
                   auditEvent = new AdjudicationAuditEvent(
                           laneUid,
                           laneName,
                           occupancyObsId,
                           commandId,
                           command.getSenderID(),
                           start,
                           occupancyEndTime,
                           isInitial,
                           priorAdjudicationCode,
                           hasGammaAlarm,
                           hasNeutronAlarm,
                           adj
                   );
               }

               notifyAuditListeners(auditEvent);

               DataBlock resultData;
               synchronized (resultStructureLock) {
                   resultData = createResultData(adj, command.getSenderID());
               }

               return new CommandStatus.Builder()
                       .withCommand(command.getID())
                       .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                       .withResult(CommandResult.withData(resultData))
                       .withExecutionTime(TimeExtent.endNow(start))
                       .build();
           } catch (Exception e) {
               getLogger().error("Adjudication command failed", e);
               return CommandStatus.failed(command.getID(), "Failed to accept command: " + e.getMessage());
           }
        }, ADJUDICATION_EXECUTOR);
    }

    @Override
    public DataComponent getCommandDescription() {
        return commandStructure;
    }

    protected boolean isAdjudicationCodeSupported(int code) {
        if (code < 0)
            return false;
        if (code <= 11
                || code == Adjudication.EXTENDED_OCCUPANCY_GAMMA_CODE
                || code == Adjudication.EML_NON_THREAT_CODE)
            return true;

        // Resolve on each submission so service configuration updates and module
        // loading order do not require reinitializing every lane.
        return getParentProducer().getParentHub().getModuleRegistry().getLoadedModules().stream()
                .filter(IAdjudicationCodeProvider.class::isInstance)
                .map(IAdjudicationCodeProvider.class::cast)
                .anyMatch(provider -> provider.isCustomAdjudicationCode(code));
    }

    @Override
    public DataComponent getResultDescription() {
        return resultStructure;
    }

    private DataBlock createResultData(Adjudication adjudication, String username) {
        // build the result on a copy so the registered template returned by
        // getResultDescription() keeps its pristine variable-array sizes
        DataComponent resultCopy = resultStructure.copy();
        DataBlock dataBlock = resultCopy.createDataBlock();
        dataBlock.updateAtomCount();
        resultCopy.setData(dataBlock);

        int index = 0;

        dataBlock.setStringValue(index++, username == null ? "Unknown" : username);
        dataBlock.setStringValue(index++, adjudication.getFeedback());
        dataBlock.setIntValue(index++, adjudication.getAdjudicationCode());

        int isotopeCount =  adjudication.getIsotopes().size();
        dataBlock.setIntValue(index++, isotopeCount);

        var isotopesArray =((DataArrayImpl) resultCopy.getComponent("isotopes"));
        isotopesArray.updateSize();
        dataBlock.updateAtomCount();

        for (int i = 0; i < isotopeCount; i++)
            dataBlock.setStringValue(index++, adjudication.getIsotopes().get(i));

        dataBlock.setStringValue(index++, adjudication.getSecondaryInspectionStatus().toString());

        int filePathCount = adjudication.getFilePaths().size();
        dataBlock.setIntValue(index++, filePathCount);

        var filePathsArray =((DataArrayImpl) resultCopy.getComponent("filePaths"));
        filePathsArray.updateSize();
        dataBlock.updateAtomCount();

        for (int i = 0; i < filePathCount; i++)
            dataBlock.setStringValue(index++, adjudication.getFilePaths().get(i));


        dataBlock.setStringValue(index++, adjudication.getOccupancyObsId());
        dataBlock.setStringValue(index, adjudication.getVehicleId());

        return dataBlock;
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
