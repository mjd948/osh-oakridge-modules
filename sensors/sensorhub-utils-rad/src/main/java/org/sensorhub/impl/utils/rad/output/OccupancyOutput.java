package org.sensorhub.impl.utils.rad.output;

import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import net.opengis.swe.v20.DataEncoding;
import net.opengis.swe.v20.DataRecord;
import org.sensorhub.api.data.DataEvent;
import org.sensorhub.api.data.IDataProducer;
import org.sensorhub.api.sensor.ISensorModule;
import org.sensorhub.impl.data.AbstractDataInterface;
import org.sensorhub.impl.sensor.VarRateSensorOutput;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vast.data.TextEncodingImpl;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public class OccupancyOutput<SensorType extends IDataProducer> extends AbstractDataInterface<SensorType> {

    public static final String NAME = "occupancy";
    private static final String LABEL = "Occupancy";

    private static final Logger logger = LoggerFactory.getLogger(OccupancyOutput.class);
    private static final ExecutorService SHARED_PUBLISH_EXECUTOR =
            Executors.newVirtualThreadPerTaskExecutor();
    private static final ScheduledExecutorService SHARED_TIMEOUT_SCHEDULER = createTimeoutScheduler();
    private static final int TIMEOUT = 10;

    protected DataRecord dataStruct;
    protected DataEncoding dataEncoding;
    protected DataBlock dataBlock;

    protected final List<OccupancyCallback> occupancyCallbacks = new CopyOnWriteArrayList<>();

    double avgSamplingPeriod = 10.0;
    int avgSampleCount = 0;

    private static ScheduledExecutorService createTimeoutScheduler() {
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "oscar-occupancy-timeout");
            t.setDaemon(true);
            return t;
        });
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    public OccupancyOutput(SensorType parentSensor) {
        super(NAME, parentSensor);

        RADHelper radHelper = new RADHelper();
        var samplingTime = radHelper.createPrecisionTimeStamp();
        var occupancyCount = radHelper.createOccupancyCount();
        var occupancyStart = radHelper.createOccupancyStartTime();
        var occupancyEnd = radHelper.createOccupancyEndTime();
        var neutronBackground = radHelper.createNeutronBackground();
        var gammaAlarm = radHelper.createGammaAlarm();
        var neutronAlarm = radHelper.createNeutronAlarm();
        var maxGamma = radHelper.createMaxGamma();
        var maxNeutron = radHelper.createMaxNeutron();
        var adjudicationIdsCount = radHelper.createAdjudicatedIdCount();
        var adjudicatedIds = radHelper.createAdjudicatedIdsArray();
        var videoPathCount = radHelper.createVideoPathCount();
        var videoPaths = radHelper.createVideoPathsArray();
        var webIdObsIdsCount = radHelper.createWebIdObsIdCount();
        var webIdObsIds = radHelper.createWebIdObsIdsArray();

        dataStruct = radHelper.createRecord()
                .name(getName())
                .label(LABEL)
                .updatable(true)
                .definition(RADHelper.getRadUri("Occupancy"))
                .description("System occupancy count since midnight each day")
                .addField(samplingTime.getName(), samplingTime)
                .addField(occupancyCount.getName(), occupancyCount)
                .addField(occupancyStart.getName(), occupancyStart)
                .addField(occupancyEnd.getName(), occupancyEnd)
                .addField(neutronBackground.getName(), neutronBackground)
                .addField(gammaAlarm.getName(), gammaAlarm)
                .addField(neutronAlarm.getName(), neutronAlarm)
                .addField(maxGamma.getName(), maxGamma)
                .addField(maxNeutron.getName(), maxNeutron)
                .addField(adjudicationIdsCount.getName(), adjudicationIdsCount)
                .addField(adjudicatedIds.getName(), adjudicatedIds)
                .addField(videoPathCount.getName(), videoPathCount)
                .addField(videoPaths.getName(), videoPaths)
                .addField(webIdObsIdsCount.getName(), webIdObsIdsCount)
                .addField(webIdObsIds.getName(), webIdObsIds)
                .build();

        dataEncoding = new TextEncodingImpl(",", "\n");
    }

    public void setData(Occupancy occupancy) {
        AtomicReference<ScheduledFuture<?>> timeoutRef = new AtomicReference<>();
        AtomicBoolean completed = new AtomicBoolean(false);
        Future<?> task = SHARED_PUBLISH_EXECUTOR.submit(() -> {
            try {
                augmentPublish(occupancy);
            } finally {
                completed.set(true);
                ScheduledFuture<?> tf = timeoutRef.getAndSet(null);
                if (tf != null) {
                    tf.cancel(false);
                }
            }
        });

        if (!completed.get()) {
            ScheduledFuture<?> tf = SHARED_TIMEOUT_SCHEDULER.schedule(() -> {
                if (!task.isDone()) {
                    logger.warn("Timeout waiting for occupancy publish task to complete. Canceling task.");
                    task.cancel(true);
                }
            }, TIMEOUT, TimeUnit.SECONDS);
            if (completed.get()) {
                tf.cancel(false);
            } else {
                timeoutRef.set(tf);
                if (completed.get()) {
                    ScheduledFuture<?> late = timeoutRef.getAndSet(null);
                    if (late != null) {
                        late.cancel(false);
                    }
                }
            }
        }
    }

    protected void augmentPublish(Occupancy occupancy) {
        augmentOccupancy(occupancy);

        DataBlock record = Occupancy.fromOccupancy(occupancy);
        long now = System.currentTimeMillis();
        synchronized (this) {
            dataBlock = record;
            latestRecord = record;
            updateSamplingPeriod(now);
            latestRecordTime = now;
        }

        eventHandler.publish(new DataEvent(now, this, record));
    }

    /**
     * Use callbacks to modify occupancy data before publishing. (Ex: Add video paths)
     * @param occupancy
     */
    protected void augmentOccupancy(Occupancy occupancy) {
        for (OccupancyCallback callback : occupancyCallbacks) {
            callback.call(occupancy);
        }
    }

    public void addOccupancyCallback(OccupancyCallback callback) { this.occupancyCallbacks.add(callback); }

    public void removeOccupancyCallback(OccupancyCallback callback) { this.occupancyCallbacks.remove(callback); }

    @Override
    public DataComponent getRecordDescription() {
        return dataStruct;
    }

    @Override
    public DataEncoding getRecommendedEncoding() {
        return dataEncoding;
    }

    /*
     * Refine sampling period at each new measure received by
     * incrementally computing dt average for the 100 first records
     */
    protected void updateSamplingPeriod(long timeStamp)
    {
        if (latestRecordTime == Long.MIN_VALUE)
            return;

        if (avgSampleCount < 100)
        {
            if (avgSampleCount == 0)
                avgSamplingPeriod = 0.0;
            else
                avgSamplingPeriod *= (double)avgSampleCount / (avgSampleCount+1);

            avgSampleCount++;
            avgSamplingPeriod += (timeStamp - latestRecordTime) / 1000.0 / avgSampleCount;

            //log.trace("Sampling period = " + avgSamplingPeriod + "s");
        }
    }


    @Override
    public double getAverageSamplingPeriod()
    {
        return avgSamplingPeriod;
    }


    @FunctionalInterface
    public interface OccupancyCallback { public void call(Occupancy occupancy); }
}
