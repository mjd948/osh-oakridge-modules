package com.botts.impl.sensor.aspect;

import com.botts.impl.sensor.aspect.output.DailyFileOutput;
import com.botts.impl.sensor.aspect.registers.DeviceDescriptionRegisters;
import com.botts.impl.sensor.aspect.registers.MonitorRegisters;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.dailyfile.DailyFileJournalConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.lang.Thread.sleep;

/**
 * Handles the incoming messages from the sensor
 *
 * @author Michael Elmore
 * @since December 2023
 */
public class MessageHandler {
    private final AspectSensor parentSensor;
    private static final Logger log = LoggerFactory.getLogger(MessageHandler.class);
    private static final long STOP_TIMEOUT_MILLIS = 2_000L;
    static final int MAX_OCCUPANCY_BATCH_SIZE = 20_000;
    private final AtomicBoolean stopRequested = new AtomicBoolean();
    Thread thread;

    int occupancyCount = -1;
    double startTime = 0;
    double endTime = 0;
    boolean gammaAlarm = false;
    boolean neutronAlarm = false;

    LinkedList<Integer> occupancyGammaBatch ;
    LinkedList<Integer> occupancyNeutronBatch;
    int maxNeutron = 0;
    int maxGamma = 0;
    int deviceAddress = -1;

    static final int BACKGROUND_INTERVAL_MS = 5000;
    static final int SCAN_INTERVAL_MS = 200;
    volatile long backgroundIntervalMs = BACKGROUND_INTERVAL_MS;
    volatile long scanIntervalMs = SCAN_INTERVAL_MS;
    private volatile long timeSinceLastMessage;
    private long timeOfLastMessage;
    private long timer = 0;

    public long getTimeSinceLastMessage() {
        return timeSinceLastMessage;
    }

    /** Testable initialization path that does not start the device reader thread. */
    MessageHandler(AspectSensor parentSensor) {
        this.parentSensor = parentSensor;
        occupancyGammaBatch = new LinkedList<>();
        occupancyNeutronBatch = new LinkedList<>();
    }

    public MessageHandler(AspectSensor parentSensor, int deviceAddress) {
        this(parentSensor);
        this.deviceAddress = deviceAddress;



//        thread = new Thread(this, "Message Handler");

        thread = new Thread(()->{

            try {
                DeviceDescriptionRegisters deviceDescriptionRegisters = new DeviceDescriptionRegisters(parentSensor.commProviderModule.getConnection());
                deviceDescriptionRegisters.readRegisters(deviceAddress);
                timeOfLastMessage = System.currentTimeMillis();
                timeSinceLastMessage = 0;
                timer = 0;

                MonitorRegisters monitorRegisters = new MonitorRegisters(parentSensor.commProviderModule.getConnection(), 100, 21);
                while (!stopRequested.get() && !Thread.currentThread().isInterrupted()) {
                    try {
                        monitorRegisters.readRegisters(deviceAddress);
                    } catch (Exception readError) {
                        if (stopRequested.get() || Thread.currentThread().isInterrupted()
                                || parentSensor.commProviderModule == null
                                || parentSensor.commProviderModule.getConnection() == null
                                || !parentSensor.commProviderModule.getConnection().isConnected()) {
                            break;
                        }
                        log.debug("Skipping malformed or failed Aspect Modbus register read on unit #{}: {}",
                                deviceAddress, readError.getMessage());
                        continue;
                    }

                    long nowMillis = System.currentTimeMillis();
                    timeSinceLastMessage = nowMillis - timeOfLastMessage;
                    timeOfLastMessage = nowMillis;
                    timer += timeSinceLastMessage;

                    SampleClock sampleClock = sampleClock(Instant.now());
                    Instant sampleTime = sampleClock.observationTime();
                    double timestamp = sampleClock.epochSeconds();
                    int previousOccupancyCount = occupancyCount;
                    boolean occupancyRecordReady = checkOccupancyRecord(
                            monitorRegisters, timestamp);
                    boolean occupancyStartedThisSample = previousOccupancyCount >= 0
                            && occupancyCount != previousOccupancyCount;

                    if (checkScan(monitorRegisters)) {
                        if (shouldPublishDailyFile(true, timer, occupancyStartedThisSample,
                                backgroundIntervalMs, scanIntervalMs)) {
                            timer = 0;

                            publishDailyFile(monitorRegisters, sampleTime);

                            parentSensor.gammaOutput.setData(monitorRegisters, timestamp);
                            parentSensor.neutronOutput.setData(monitorRegisters, timestamp);
                            parentSensor.speedOutput.setData(monitorRegisters, timestamp);
                        }

                    } else {
                        if (shouldPublishDailyFile(false, timer, occupancyStartedThisSample,
                                backgroundIntervalMs, scanIntervalMs)) {
                            timer = 0;

                            publishDailyFile(monitorRegisters, sampleTime);

                            parentSensor.gammaOutput.setData(monitorRegisters, timestamp);
                            parentSensor.neutronOutput.setData(monitorRegisters, timestamp);
                        }
                    }

                    if (occupancyRecordReady) {
                        Occupancy occupancy = new Occupancy.Builder()
                                .occupancyCount(monitorRegisters.getObjectCounter())
                                .startTime(startTime)
                                .endTime(endTime)
                                .samplingTime(timestamp)
                                .neutronBackground(monitorRegisters.getNeutronChannelBackground())
                                .gammaAlarm(gammaAlarm)
                                .neutronAlarm(neutronAlarm)
                                .maxGammaCount(maxGamma)
                                .maxNeutronCount(maxNeutron)
                                .build();

                        parentSensor.occupancyOutput.setData(occupancy);
                    }

                }
            } catch (Exception e) {
                if (!stopRequested.get() && !Thread.currentThread().isInterrupted()) {
                    StringWriter stringWriter = new StringWriter();
                    e.printStackTrace(new PrintWriter(stringWriter));
                    log.error("Error in worker thread: {} due to exception: {}",
                            Thread.currentThread().getName(), stringWriter);
                }
            }

        }, "Aspect-Reader-" + parentSensor.getUniqueIdentifier());
        thread.setDaemon(true);
        thread.start();
    }

    /** Builds, journals, and only then publishes one generated Aspect daily-file line. */
    private void publishDailyFile(MonitorRegisters monitorRegisters, Instant timestamp) throws IOException {
        publishDailyFile(monitorRegisters, timestamp, parentSensor.getDailyFileJournal(),
                parentSensor.dailyFileOutput);
    }

    /**
     * Synchronous journal/publication boundary kept package-visible so ordering and
     * fail-closed policy can be verified without starting a Modbus reader thread.
     */
    static void publishDailyFile(MonitorRegisters monitorRegisters, Instant timestamp,
                                 DailyFileJournalConnection journal,
                                 DailyFileOutput dailyFileOutput) throws IOException {
        String line = DailyFileOutput.buildDailyFileLine(monitorRegisters);
        if (journal != null) {
            try {
                journal.append(line, timestamp);
            } catch (IOException e) {
                log.error("Unable to append generated Aspect line to daily-file journal", e);
                if (journal.isRequired())
                    throw e;
            }
        }
        if (journal == null || journal.shouldPublishLegacyObservation())
            dailyFileOutput.onNewMessage(line, timestamp);
    }

    /** One captured clock value drives both the daily observation and occupancy start time. */
    static SampleClock sampleClock(Instant observationTime) {
        // Aspect and the other supported RPMs expose millisecond timestamps. Quantizing here makes
        // the double occupancy value and the Instant phenomenon time an exact correlation pair.
        Instant millisecondTime = Instant.ofEpochMilli(observationTime.toEpochMilli());
        return new SampleClock(millisecondTime, millisecondTime.toEpochMilli() / 1_000.0);
    }

    record SampleClock(Instant observationTime, double epochSeconds) {}

    /** Occupancy transitions bypass cadence throttling so correlation never uses a later sample. */
    static boolean shouldPublishDailyFile(boolean scan, long elapsedMillis,
                                          boolean occupancyStartedThisSample) {
        return shouldPublishDailyFile(scan, elapsedMillis, occupancyStartedThisSample,
                BACKGROUND_INTERVAL_MS, SCAN_INTERVAL_MS);
    }

    static boolean shouldPublishDailyFile(boolean scan, long elapsedMillis,
                                          boolean occupancyStartedThisSample,
                                          long backgroundCadenceMs,
                                          long scanCadenceMs) {
        return occupancyStartedThisSample
                || elapsedMillis >= (scan ? scanCadenceMs : backgroundCadenceMs);
    }

    public void requestStop() {
        stopRequested.set(true);
    }

    public void awaitStop() throws IOException {
        Thread current = thread;
        if (current == null)
            return;
        long deadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(STOP_TIMEOUT_MILLIS);
        try {
            // Give a source read or durable append a chance to finish after the
            // provider is closed. Interrupt only as the bounded fallback.
            current.join(STOP_TIMEOUT_MILLIS / 2);
            if (current.isAlive())
                current.interrupt();
            long remaining = deadlineNanos - System.nanoTime();
            if (current.isAlive() && remaining > 0)
                current.join(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while stopping Aspect reader", e);
        }
        if (current.isAlive())
            throw new IOException("Aspect reader did not stop within "
                    + STOP_TIMEOUT_MILLIS + " ms");
        thread = null;
    }

    public void stop() throws IOException {
        requestStop();
        awaitStop();
    }

    private boolean checkScan(MonitorRegisters monitorRegisters) {
        return monitorRegisters.isOccupied() || monitorRegisters.isGammaAlarm() || monitorRegisters.isNeutronAlarm();
    }

    /**
     * Checks whether to write the occupancy record and sets the start time, end time, and alarm flags
     *
     * @param monitorRegisters the monitor registers
     * @param timestamp        the timestamp
     * @return true if the record should be written, false otherwise
     */
    boolean checkOccupancyRecord(MonitorRegisters monitorRegisters, double timestamp) {
        // Initialize the occupancy count
        if (occupancyCount == -1) {
            occupancyCount = monitorRegisters.getObjectCounter();
            return false;
        }

        // If the occupancy count has changed, then we need to set the start time
        if (occupancyCount != monitorRegisters.getObjectCounter()) {
            startTime = timestamp;
            endTime = 0;
            occupancyCount = monitorRegisters.getObjectCounter();
            gammaAlarm = false;
            neutronAlarm = false;
            occupancyGammaBatch.clear();
            occupancyNeutronBatch.clear();
            return false;
        }

        // If both start time and end time are set, the record has already been written
        if (startTime != 0 && endTime != 0){
            return false;
        }
        if (startTime == 0 && endTime == 0) {
            return false;
        }

        // If an alarm occurs during this time, set the alarm flag
        if (monitorRegisters.isGammaAlarm()){
            gammaAlarm = true;
        }
        if (monitorRegisters.isNeutronAlarm()){
            neutronAlarm = true;
        }

        appendCapped(occupancyGammaBatch, monitorRegisters.getGammaChannelCount());
        appendCapped(occupancyNeutronBatch, monitorRegisters.getNeutronChannelCount());

        // If the sensor is still occupied, wait for it to become unoccupied
        if (monitorRegisters.isOccupied()) {
            return false;
        }

        // If the sensor is now unoccupied, set the end time
        endTime = timestamp;
        log.debug("Aspect occupancy {} ended", occupancyCount);


        maxGamma = calcMax(occupancyGammaBatch);
        maxNeutron = calcMax(occupancyNeutronBatch);

        occupancyNeutronBatch.clear();
        occupancyGammaBatch.clear();
        return true;
    }

    private static void appendCapped(LinkedList<Integer> batch, int value) {
        if (batch.size() < MAX_OCCUPANCY_BATCH_SIZE) {
            batch.addLast(value);
        } else {
            Integer tail = batch.peekLast();
            if (tail == null || value > tail) {
                if (tail != null) {
                    batch.removeLast();
                }
                batch.addLast(value);
            }
        }
    }

    public int calcMax(LinkedList<Integer> occBatch){
        if (occBatch == null || occBatch.isEmpty()) {
            return 0;
        }
        int max = 0;
        for (Integer sample : occBatch) {
            if (sample != null && sample > max) {
                max = sample;
            }
        }
        return max;
    }
}
