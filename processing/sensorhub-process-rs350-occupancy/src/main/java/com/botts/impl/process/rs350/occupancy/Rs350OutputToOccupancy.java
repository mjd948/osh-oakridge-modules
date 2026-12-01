/*******************************************************************************

  The contents of this file are subject to the Mozilla Public License, v. 2.0.
  If a copy of the MPL was not distributed with this file, You can obtain one
  at http://mozilla.org/MPL/2.0/.

  Software distributed under the License is distributed on an "AS IS" basis,
  WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
  for the specific language governing rights and limitations under the License.

  The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
  Developer are Copyright (C) 2025 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.process.rs350.occupancy;

import com.botts.impl.process.rs350.occupancy.helpers.OccupancyProcessInterface;
import com.botts.impl.sensor.rs350.output.Rs350ClockSanitizer;
import com.botts.impl.utils.n42.RadAlarmCategoryCodeSimpleType;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import net.opengis.sensorml.v20.IOPropertyList;
import net.opengis.swe.v20.*;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.data.IObsData;
import org.sensorhub.api.data.ObsEvent;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.system.SystemFilter;
import org.sensorhub.api.event.EventUtils;
import org.sensorhub.api.processing.OSHProcessInfo;
import org.sensorhub.impl.processing.ISensorHubProcess;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;
import org.sensorhub.utils.Async;
import org.slf4j.Logger;
import org.vast.process.ExecutableProcessImpl;
import org.vast.swe.SWEHelper;

import java.util.*;
import java.util.concurrent.Flow;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/**
 * Executable process that takes system UID as input, and outputs all driver outputs from input system, when occupancy is detected.
 */
public class Rs350OutputToOccupancy extends ExecutableProcessImpl implements ISensorHubProcess {
    Logger logger = getLogger();
    public static final OSHProcessInfo INFO = new OSHProcessInfo("alarmrecorder", "Alarm data recording process", null, Rs350OutputToOccupancy.class);
    ISensorHub hub;
    Text systemInputParam;
    String inputSystemID;
    private static final RADHelper radHelper = new RADHelper();
    public static final double DAILYFILE_INTERVAL_MS = 500;
    public static final double OCCUPANCY_INTERVAL_MS = 10000;
    public static final String SYSTEM_INPUT_PARAM = "systemInput";
    public static final OccupancyOutput occupancyOutput = new OccupancyOutput(new SensorSystem());

    public static final String OCCUPANCY_NAME = occupancyOutput.getName();
    public static final String ALARM_NAME = "alarm";
    public static final String BACKGROUND_NAME = "backgroundReport";
    public static final String FOREGROUND_NAME = "foregroundReport";
    public static final String LOCATION_NAME = "location";
    public static final String STATUS_NAME = "status";
    private static final long LOCATION_FIX_MAX_AGE_MS = 120_000L;
    private static final Set<String> CONTINUOUS_SCAN_MODES = Set.of("auto", "search", "continuous");
    private static final String SAMPLING_TIME_NAME = radHelper.createPrecisionTimeStamp().getName();
    private static final String DURATION_NAME = radHelper.createDuration().getName();
    private static final String ALARM_CAT_NAME = radHelper.createAlarmCatCode().getName();
    private static final String GAMMA_GROSS_COUNT_NAME = radHelper.createGammaGrossCount().getName();
    private static final String NEUTRON_GROSS_COUNT_NAME = radHelper.createNeutronGrossCount().getName();
    private static final String SCAN_MODE_NAME = radHelper.createScanMode().getName();

    // All RS350 outputs. Some arrive less regularly, so do not connect all as blocking SML inputs.
    public static final List<String> ALL_OUTPUTS = List.of(ALARM_NAME, BACKGROUND_NAME, FOREGROUND_NAME, LOCATION_NAME, STATUS_NAME);
    // Subset of RS350 outputs connected to SML process input
    public static final List<String> RS350_OUTPUTS = List.of(FOREGROUND_NAME);
    public final List<Flow.Subscription> subscriptions = new java.util.concurrent.CopyOnWriteArrayList<>();
    // Use the extended builder so the trailing alarmCategoryCode field is populated.
    OccupancyExtended.Builder occupancyBuilder;
    private IOPropertyList allInputs = new IOPropertyList();

    private int occupancyCount = 0;
    private double latestNeutronBackground = 0;
    private int maxGammaCount = 0;
    private int maxNeutronCount = 0;
    private double lastFixLat = 0.0;
    private double lastFixLon = 0.0;
    private long lastFixTimeMillis = 0L;

    private OccupancyExtended occupancy;

    private volatile boolean doPublishOccupancy = false;
    private volatile long lastAlarmTime = 0;
    private volatile long lastOccupancyPublish = 0;
    private long lastDailyFileTime = 0;
    private final Object lock = new Object();
    private final Rs350LiveOccupancyTracker liveOccupancy = new Rs350LiveOccupancyTracker();
    private final Rs350ClockSanitizer clockSanitizer = new Rs350ClockSanitizer();
    private boolean continuousForegroundMode = false;
    private boolean liveOccupancyStateChanged = false;
    private final ScheduledExecutorService liveOccupancyScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "rs350-live-occupancy");
        thread.setDaemon(true);
        return thread;
    });
    private ScheduledFuture<?> liveOccupancyExpiryTask;
    private long liveOccupancyExpiryGeneration = 0;
    private boolean disposed = false;
    private double alarmDuration;
    private boolean reportingDailyFile = false;

    private boolean hasStarted = false;

    // Will be "cheating" a bit: subscribing to datastreams here instead of using data queues and sml process
    // TODO: When creating an occupancy based on an alarm, make SURE that the category is Radiological.
    /* Need to collect:
    private double samplingTime; AlarmOutput.getStartDateTime
    private int occupancyCount; keep a running counter here
    private double startTime; AlarmOutput.getStartDateTime
    private double endTime; AlarmOutput.samplingTime + AlarmOutput.duration
    private double neutronBackground; // Gross background neutron counts / live time.
    private boolean hasGammaAlarm; // Check the alarm desc for "Gamma"
    private boolean hasNeutronAlarm; // Check alarm desc for "Neturon"
    private int maxGammaCount; // Grab the foreground counts with time between start and end time and find the max
    private int maxNeutronCount;
    private List<String> adjudicatedIds = new ArrayList<>(); DON'T NEED
    private List<String> videoPaths = new ArrayList<>(); DON'T NEED
     */
    // In total, we need to ingest:
    //  1: AlarmOutput
    //  2: BackgroundOutput
    //  3: ForegroundOutput

    // Want to output: (maybe subject to change)
    //  1: Occupancy (only AFTER each alarm)
    //  2: DailyFile (live occupancy/start and alarm state) (used by lane health and FFmpeg recording)

    // Questions:
        // What's the best way to trigger the FFmpeg recording?
            // For now:
            // Trigger an occupancy when ForegroundOutput (publish isAlarming True)
            // Report occupancy output on AlarmOutput (publish isAlarming False)

    public Rs350OutputToOccupancy() {
        super(INFO);

        paramData.add(SYSTEM_INPUT_PARAM, systemInputParam = radHelper.createText()
                .label("Parent System Input")
                .description("Parent system (Lane) that contains one RPM datastream, typically Rapiscan or Aspect.")
                .definition(SWEHelper.getPropertyUri("System"))
                .value("")
                .build());

        // Register the RS350-extended occupancy record (base fields + alarmCategoryCode)
        // so downstream subscribers (OccupancyProcessInterface) see the extra field
        // in the datastream schema.
        outputData.add(OccupancyOutput.NAME, OccupancyExtended.createExtendedRecordStructure());
        outputData.add(DailyFileStruct.DAILY_FILE_NAME, DailyFileStruct.getRecordDescription());
    }

    /**
     * Get new system UID input and ensure it has data streams and is connected to a database.
     */
    @Override
    public void notifyParamChange() {
        super.notifyParamChange();
        inputSystemID = systemInputParam.getData().getStringValue();
        synchronized (lock) {
            cancelLiveOccupancyExpiryLocked();
            liveOccupancy.reset();
            continuousForegroundMode = false;
            liveOccupancyStateChanged = false;
        }
        for (var output : outputData) {
            ((DataComponent) output).renewDataBlock();
        }

        if(!Objects.equals(inputSystemID, "")) {
            try {
                Async.waitForCondition(() -> checkDataStreamInput(ALL_OUTPUTS.toArray(new String[0])), 500, 10000);
            } catch (TimeoutException e) {
                if(processInfo == null)
                    throw new IllegalStateException("RPM data stream " + inputSystemID + " not found", e);
                else
                    throw new IllegalStateException("RPM data stream " + inputSystemID + " has no data", e);
            }
        }
    }

    private void setOccupancyOutput(OccupancyExtended occupancy) {
        // Serialize via the extended helper so the trailing alarmCategoryCode atom
        // matches the registered extended schema.
        ((DataComponent) outputData.get(OCCUPANCY_NAME))
                .setData(OccupancyExtended.fromOccupancy(occupancy));
    }

    /**
     * Ensure the input system has an RPM data stream with "occupancy" output.
     * Also adds process input as "occupancy" output, if exists.
     * @return true if occupancy output exists
     */
    private boolean checkDataStreamInput(String... dataStreamNames) {
        // Clear old inputs
        inputData.clear();
        allInputs.clear();

        for (var subscription : subscriptions) {
            subscription.cancel();
        }
        subscriptions.clear();

        // Get systems with input UID
        var sysFilter = new SystemFilter.Builder()
                .withUniqueIDs(inputSystemID)
                .includeMembers(true)
                .build();

        var db = hub.getDatabaseRegistry().getFederatedDatabase();

        for (String dataStreamName : dataStreamNames) {
            List<org.sensorhub.api.data.IDataStreamInfo> occupancyDataStreams;
            try (var occupancyDataStreamQuery = db.getDataStreamStore().select(new DataStreamFilter.Builder()
                    .withSystems(sysFilter)
                    .withCurrentVersion()
                    .withOutputNames(dataStreamName)
                    .withLimit(1)
                    .build())) {
                occupancyDataStreams = occupancyDataStreamQuery.collect(Collectors.toList());
            }
            if (!occupancyDataStreams.isEmpty()) {
                if (RS350_OUTPUTS.contains(dataStreamName))
                    inputData.add(dataStreamName, occupancyDataStreams.get(0).getRecordStructure().copy());

                allInputs.add(dataStreamName, occupancyDataStreams.get(0).getRecordStructure().copy());

                hub.getEventBus().newSubscription(ObsEvent.class)
                        .withTopicID(EventUtils.getDataStreamDataTopicID(inputSystemID, dataStreamName))
                        .subscribe(this::processDataEvent)
                        .thenAccept(subscription -> {
                            synchronized (lock) {
                                if (disposed) {
                                    subscription.cancel();
                                    return;
                                }
                                subscriptions.add(subscription);
                            }
                            subscription.request(Long.MAX_VALUE);
                            logger.info("Started subscription to " + dataStreamName);
                        });

            }
        }

        for (var input : inputData) {
            ((DataComponent) input).renewDataBlock();
        }
        for (var input : allInputs) {
            ((DataComponent) input).renewDataBlock();
        }
        return !inputData.isEmpty();
    }

    private void processDataEvent(ObsEvent event) {
        String outputName = event.getOutputName();
        if (!ALL_OUTPUTS.contains(outputName)) {
            logger.warn("Received data event for unknown output: {}", outputName);
            return;
        }

        DataBlock[] obsResults = Arrays.stream(event.getObservations()).map(IObsData::getResult).toArray(DataBlock[]::new);

        boolean publishLiveState = false;
        switch (outputName) {
            case ALARM_NAME -> publishLiveState = processAlarm(obsResults);
            case BACKGROUND_NAME -> {
                processBackground(obsResults);
                publishLiveState = true;
            }
            case FOREGROUND_NAME -> {
                processForeground(obsResults);
                publishLiveState = true;
            }
            case LOCATION_NAME -> processLocation(obsResults);
            case STATUS_NAME -> publishLiveState = processStatus(obsResults);
            default -> logger.debug("(Default) Received data event for unknown output: {}", outputName);
        }

        if (publishLiveState) {
            try {
                publishData();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                logger.warn("Interrupted while publishing RS350 live occupancy state");
            }
        }
    }

    static boolean isContinuousScanMode(String scanMode) {
        if (scanMode == null) {
            return false;
        }
        return CONTINUOUS_SCAN_MODES.contains(scanMode.trim().toLowerCase(Locale.ROOT));
    }

    private boolean processStatus(DataBlock... eventRecords) {
        synchronized (lock) {
            DataComponent statusComponent = (DataComponent) allInputs.get(STATUS_NAME);
            if (statusComponent == null) {
                return false;
            }
            boolean publish = false;
            for (DataBlock eventRecord : eventRecords) {
                if (eventRecord == null) {
                    continue;
                }
                statusComponent.setData(eventRecord);
                DataComponent scanModeComp = statusComponent.getComponent(SCAN_MODE_NAME);
                if (scanModeComp != null && scanModeComp.hasData()) {
                    publish |= onStatusSampleLocked(scanModeComp.getData().getStringValue());
                }
            }
            return publish;
        }
    }

    /**
     * Package-private test seam for deterministic status/scan-mode updates.
     */
    boolean onStatusSample(String scanMode) {
        synchronized (lock) {
            return onStatusSampleLocked(scanMode);
        }
    }

    private boolean onStatusSampleLocked(String scanMode) {
        boolean continuous = isContinuousScanMode(scanMode);
        if (continuous != continuousForegroundMode) {
            continuousForegroundMode = continuous;
            logger.info("RS-350 scan mode '{}' detected -> continuous backpack mode {}",
                    scanMode, continuous ? "enabled" : "disabled");
        }
        if (continuousForegroundMode && !doPublishOccupancy) {
            cancelLiveOccupancyExpiryLocked();
            boolean changed = liveOccupancy.onContinuousIdle();
            liveOccupancyStateChanged |= changed;
            return changed;
        }
        return false;
    }

    private void processLocation(DataBlock... eventRecords) {
        synchronized (lock) {
            for (DataBlock eventRecord : eventRecords) {
                if (eventRecord == null || eventRecord.getAtomCount() < 3) {
                    continue;
                }
                double lat = eventRecord.getDoubleValue(1);
                double lon = eventRecord.getDoubleValue(2);
                if (!Double.isFinite(lat) || !Double.isFinite(lon) || (lat == 0.0 && lon == 0.0)) {
                    continue;
                }
                lastFixLat = lat;
                lastFixLon = lon;
                lastFixTimeMillis = System.currentTimeMillis();
            }
        }
    }

    private boolean processAlarm(DataBlock... eventRecords) {
        synchronized (lock) {
            DataComponent alarmComponent = (DataComponent) allInputs.get(ALARM_NAME);
            if (alarmComponent == null || eventRecords.length == 0) {
                return false;
            }

            var eventRecord = eventRecords[0];
            alarmComponent.setData(eventRecord);

            double rawStartTime = ((Time) alarmComponent.getComponent(SAMPLING_TIME_NAME)).getValue().getAsDouble();
            double rawDuration = ((Quantity) alarmComponent.getComponent(DURATION_NAME)).getValue();
            String alarmCat = alarmComponent.getComponent(ALARM_CAT_NAME).getData().getStringValue();
            return onAlarmSampleLocked(rawStartTime, rawDuration, alarmCat, System.currentTimeMillis());
        }
    }

    /**
     * Package-private test seam for deterministic alarm ingestion.
     */
    boolean onAlarmSample(double rawStartTimeSeconds, double rawDurationSeconds, String alarmCat, long nowMillis) {
        synchronized (lock) {
            return onAlarmSampleLocked(rawStartTimeSeconds, rawDurationSeconds, alarmCat, nowMillis);
        }
    }

    private boolean onAlarmSampleLocked(double rawStartTimeSeconds, double rawDurationSeconds, String alarmCat, long now) {
        if (doPublishOccupancy || (lastOccupancyPublish > 0 && now - lastOccupancyPublish < OCCUPANCY_INTERVAL_MS)) {
            return false;
        }
        lastAlarmTime = now;

        double startTime = clockSanitizer.sanitizeEpochSeconds(rawStartTimeSeconds, now / 1000.0, ALARM_NAME);
        double duration = Double.isFinite(rawDurationSeconds) && rawDurationSeconds > 0.0 ? rawDurationSeconds : 1.0;
        double endTime = startTime + duration;
        alarmDuration = duration;

        String safeAlarmCat = alarmCat != null ? alarmCat : "";
        boolean hasGammaAlarm = safeAlarmCat.toLowerCase(Locale.ROOT)
                .contains(RadAlarmCategoryCodeSimpleType.GAMMA.value().toLowerCase(Locale.ROOT));
        boolean hasNeutronAlarm = safeAlarmCat.toLowerCase(Locale.ROOT)
                .contains(RadAlarmCategoryCodeSimpleType.NEUTRON.value().toLowerCase(Locale.ROOT));
        if (!hasGammaAlarm && !hasNeutronAlarm) {
            hasGammaAlarm = true;
            hasNeutronAlarm = true;
        }

        occupancyBuilder = new OccupancyExtended.Builder();
        occupancyBuilder.alarmCategory(safeAlarmCat);
        if (lastFixTimeMillis > 0 && now - lastFixTimeMillis < LOCATION_FIX_MAX_AGE_MS) {
            occupancyBuilder.location(lastFixLat, lastFixLon);
        }
        occupancyBuilder.startTime(startTime).endTime(endTime).samplingTime(startTime);
        occupancyBuilder.gammaAlarm(hasGammaAlarm).neutronAlarm(hasNeutronAlarm);
        occupancyBuilder.maxGammaCount(maxGammaCount).maxNeutronCount(maxNeutronCount);
        occupancyBuilder.neutronBackground(latestNeutronBackground);
        occupancyBuilder.occupancyCount(++occupancyCount);

        occupancy = occupancyBuilder.build();
        doPublishOccupancy = true;

        if (continuousForegroundMode) {
            cancelLiveOccupancyExpiryLocked();
            liveOccupancyStateChanged |= liveOccupancy.onAlarmEpisodeStart(startTime);
        }
        return true;
    }

    // Concerned w/ max gamma and neutron counts
    private void processForeground(DataBlock... eventRecords) {
        synchronized (lock) {
            DataComponent foregroundComponent = (DataComponent) allInputs.get(FOREGROUND_NAME);
            if (foregroundComponent == null) {
                return;
            }

            long nowMillis = System.currentTimeMillis();
            long nowNanos = System.nanoTime();
            for (DataBlock eventRecord : eventRecords) {
                foregroundComponent.setData(eventRecord);
                double rawMeasurementStart = ((Time) foregroundComponent.getComponent(SAMPLING_TIME_NAME))
                        .getValue().getAsDouble();
                int newGrossGamma = ((Count) foregroundComponent.getComponent(GAMMA_GROSS_COUNT_NAME)).getValue();
                int newGrossNeutron = ((Count) foregroundComponent.getComponent(NEUTRON_GROSS_COUNT_NAME)).getValue();
                onForegroundSampleLocked(rawMeasurementStart, newGrossGamma, newGrossNeutron, nowMillis, nowNanos);
            }
            if (!continuousForegroundMode) {
                scheduleLiveOccupancyExpiryLocked();
            }
        }
    }

    /**
     * Package-private test seam for deterministic foreground ingestion.
     */
    void onForegroundSample(double rawMeasurementStartSeconds, int grossGamma, int grossNeutron,
                            long nowMillis, long nowNanos) {
        synchronized (lock) {
            onForegroundSampleLocked(rawMeasurementStartSeconds, grossGamma, grossNeutron, nowMillis, nowNanos);
        }
    }

    private void onForegroundSampleLocked(double rawMeasurementStartSeconds, int newGrossGamma, int newGrossNeutron,
                                          long nowMillis, long nowNanos) {
        double measurementStart = clockSanitizer.sanitizeEpochSeconds(
                rawMeasurementStartSeconds, nowMillis / 1000.0, FOREGROUND_NAME);
        if (continuousForegroundMode) {
            if (!doPublishOccupancy) {
                cancelLiveOccupancyExpiryLocked();
                liveOccupancyStateChanged |= liveOccupancy.onContinuousIdle();
            }
        } else {
            liveOccupancyStateChanged |= liveOccupancy.onForeground(measurementStart, nowNanos);
        }

        if (newGrossGamma > maxGammaCount) {
            maxGammaCount = newGrossGamma;
        }
        if (newGrossNeutron > maxNeutronCount) {
            maxNeutronCount = newGrossNeutron;
        }
    }

    // Concerned with background neutron counts
    private void processBackground(DataBlock... eventRecords) {
        synchronized (lock) {
            DataComponent backgroundComponent = (DataComponent) allInputs.get(BACKGROUND_NAME);
            if (backgroundComponent == null) {
                return;
            }

            for (DataBlock eventRecord : eventRecords) {
                backgroundComponent.setData(eventRecord);
                if (!continuousForegroundMode) {
                    liveOccupancy.onBackground(System.nanoTime());
                }

                Count grossCount = (Count) backgroundComponent.getComponent(NEUTRON_GROSS_COUNT_NAME);
                Quantity liveTime = (Quantity) backgroundComponent.getComponent(DURATION_NAME);
                double liveTimeSec = liveTime.getValue();
                if (Double.isFinite(liveTimeSec) && liveTimeSec > 0.0) {
                    latestNeutronBackground = grossCount.getValue() / liveTimeSec;
                }
            }
            if (!continuousForegroundMode) {
                scheduleLiveOccupancyExpiryLocked();
            }
        }
    }

    private void scheduleLiveOccupancyExpiryLocked() {
        cancelLiveOccupancyExpiryLocked();
        if (disposed)
            return;

        long delayNanos = liveOccupancy.nanosUntilNextDeadline(System.nanoTime());
        if (delayNanos == Rs350LiveOccupancyTracker.NO_DEADLINE)
            return;

        long generation = ++liveOccupancyExpiryGeneration;
        try {
            liveOccupancyExpiryTask = liveOccupancyScheduler.schedule(
                    () -> expireLiveOccupancy(generation),
                    Math.max(1L, delayNanos),
                    TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            if (!disposed)
                logger.warn("Unable to schedule RS350 live occupancy expiry", e);
        }
    }

    private void expireLiveOccupancy(long generation) {
        boolean publishTransition;
        synchronized (lock) {
            if (disposed || generation != liveOccupancyExpiryGeneration)
                return;

            liveOccupancyExpiryTask = null;
            publishTransition = liveOccupancy.expire(System.nanoTime());
            liveOccupancyStateChanged |= publishTransition;
            scheduleLiveOccupancyExpiryLocked();
        }

        if (publishTransition) {
            try {
                publishData();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                logger.warn("Interrupted while publishing RS350 occupancy timeout");
            }
        }
    }

    private void cancelLiveOccupancyExpiryLocked() {
        liveOccupancyExpiryGeneration++;
        if (liveOccupancyExpiryTask != null) {
            liveOccupancyExpiryTask.cancel(false);
            liveOccupancyExpiryTask = null;
        }
    }

    @Override
    protected void publishData() throws InterruptedException {
        synchronized (lock) {
            long now = System.currentTimeMillis();
            if (!prepareOutputsLocked(now)) {
                return;
            }
            try {
                super.publishData();
                liveOccupancyStateChanged = false;
            } catch (InterruptedException e) {
                logger.error("Error publishing daily file", e);
            }
        }
    }

    /**
     * Package-private test seam that updates output DataComponents using a
     * caller-controlled wall clock without requiring a running SML chain.
     *
     * @return the newly emitted {@link OccupancyExtended} if an alarm episode
     *         completed on this tick, or {@code null} otherwise.
     */
    OccupancyExtended flushOutputsForTest(long nowMillis) {
        synchronized (lock) {
            boolean wasPending = doPublishOccupancy;
            if (!prepareOutputsLocked(nowMillis)) {
                return null;
            }
            liveOccupancyStateChanged = false;
            return (wasPending && !doPublishOccupancy) ? occupancy : null;
        }
    }

    DataComponent getDailyFileOutputForTest() {
        return outputData.getComponent(DailyFileStruct.DAILY_FILE_NAME);
    }

    private boolean prepareOutputsLocked(long now) {
        boolean isAlarmingInterval = now - OCCUPANCY_INTERVAL_MS < lastAlarmTime;
        boolean isDailyFileIntervalElapsed = now - DAILYFILE_INTERVAL_MS > lastDailyFileTime;

        // Don't need to publish dailyfile again if we have already published during this alarm (or non-alarm)
        if (!isDailyFileIntervalElapsed && !liveOccupancyStateChanged) {
            return false;
        }

        // A default false value would incorrectly turn an unknown RS350
        // state into a known-clear lane before the first source report.
        if (!liveOccupancy.isKnown()) {
            return false;
        }

        // Want to publish occupancy only after the duration
        if (doPublishOccupancy && !isAlarmingInterval) {
            setOccupancyOutput(occupancy);
            doPublishOccupancy = false;
            lastOccupancyPublish = now;
            if (continuousForegroundMode) {
                liveOccupancyStateChanged |= liveOccupancy.onContinuousIdle();
            }
            logger.info("Publishing occupancy output");
        }

        lastDailyFileTime = now;

        DataComponent dailyFile = outputData.getComponent(DailyFileStruct.DAILY_FILE_NAME);
        if (!dailyFile.hasData()) {
            dailyFile.renewDataBlock();
        }
        dailyFile.getComponent(DailyFileStruct.OCCUPIED_NAME).getData()
                .setBooleanValue(liveOccupancy.isOccupied());
        dailyFile.getComponent(DailyFileStruct.OCCUPANCY_START_TIME_NAME).getData()
                .setDoubleValue(liveOccupancy.getOccupancyStartTime());
        dailyFile.getComponent(DailyFileStruct.ALARM_NAME).getData().setBooleanValue(doPublishOccupancy);
        dailyFile.getComponent(DailyFileStruct.samplingTime.getName()).getData().setDoubleValue(now / 1000.0);
        return true;
    }

    @Override
    public void execute() {
        if(inputSystemID == null) {
            inputSystemID = systemInputParam.getData().getStringValue();
        }
        if (!hasStarted) {
            hasStarted = true;
            notifyParamChange();
        }
    }

    @Override
    public void dispose() {
        synchronized (lock) {
            disposed = true;
            cancelLiveOccupancyExpiryLocked();
            liveOccupancy.reset();
            continuousForegroundMode = false;
            liveOccupancyStateChanged = false;
        }
        liveOccupancyScheduler.shutdownNow();
        subscriptions.forEach(Flow.Subscription::cancel);
        subscriptions.clear();
        hasStarted = false;
    }

    /**
     * Get the encodings for driver outputs
     * @return map of <output name, output encoding>
     */
    public Map<String, DataEncoding> getOutputEncodingMap() {
        Map<String, DataEncoding> outputEncodingMap = new HashMap<>();
        outputEncodingMap.put(OCCUPANCY_NAME, occupancyOutput.getRecommendedEncoding());
        outputEncodingMap.put(DailyFileStruct.DAILY_FILE_NAME, DailyFileStruct.getRecommendedEncoding());
        return outputEncodingMap;
    }

    @Override
    public void setParentHub(ISensorHub hub) {
        this.hub = hub;
    }

}
