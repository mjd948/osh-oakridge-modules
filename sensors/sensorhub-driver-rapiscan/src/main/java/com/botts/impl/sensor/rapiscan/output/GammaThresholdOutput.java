package com.botts.impl.sensor.rapiscan.output;

import com.botts.impl.sensor.rapiscan.RapiscanSensor;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import net.opengis.swe.v20.DataEncoding;
import net.opengis.swe.v20.DataRecord;
import org.sensorhub.api.data.DataEvent;
import org.sensorhub.api.event.Event;
import org.sensorhub.api.event.IEventListener;
import org.sensorhub.impl.sensor.AbstractSensorOutput;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.vast.data.TextEncodingImpl;

import java.time.Instant;

public class GammaThresholdOutput extends AbstractSensorOutput<RapiscanSensor> implements IEventListener {

    private static final String SENSOR_OUTPUT_NAME = "gammaThreshold";
    private static final String SENSOR_OUTPUT_LABEL = "Gamma Threshold";
    static final int MAX_GAMMA_CHANNELS = 64;
    static final double MAX_NSIGMA = 1000.0;

    protected DataRecord dataStruct;
    protected DataEncoding dataEncoding;
    protected DataBlock dataBlock;

    int latestBackgroundSum = 0;
    double nVal = 0.0;
    double sigmaVal = 0.0;

    public GammaThresholdOutput(RapiscanSensor parentSensor) {
        super(SENSOR_OUTPUT_NAME, parentSensor);
    }

    public void init() {
        RADHelper radHelper = new RADHelper();

        var samplingTime = radHelper.createPrecisionTimeStamp();
        var threshold = radHelper.createThreshold();
        var sigma = radHelper.createSigmaValue();
        var nSigma = radHelper.createNSigma();
        var latestBackground = radHelper.createLatestGammaBackground();

        dataStruct = radHelper.createRecord()
                .name(getName())
                .label(SENSOR_OUTPUT_LABEL)
                .definition(RADHelper.getRadUri("gamma-threshold"))
                .addField(samplingTime.getName(), samplingTime)
                .addField(threshold.getName(), threshold)
                .addField(sigma.getName(), sigma)
                .addField(nSigma.getName(), nSigma)
                .addField(latestBackground.getName(), latestBackground)
                .build();
        dataEncoding = new TextEncodingImpl(",", "\n");

        double configuredNsigma = (parentSensor.getConfiguration() != null
                && parentSensor.getConfiguration().setupGammaConfig != null)
                ? parentSensor.getConfiguration().setupGammaConfig.nsigma
                : 0.0;
        nVal = sanitizeNSigma(configuredNsigma, 0.0);
    }

    static double sanitizeNSigma(double value, double fallback) {
        if (!Double.isFinite(value) || value < 0.0 || value > MAX_NSIGMA) {
            return fallback;
        }
        return value;
    }

    public void onNewBackground(String[] csvLine) {
        if (csvLine == null || csvLine.length < 2) {
            return;
        }
        if(latestRecord == null) {
            dataBlock = dataStruct.createDataBlock();
        } else {
            dataBlock = latestRecord.renew();
        }

        int channels = Math.min(csvLine.length - 1, MAX_GAMMA_CHANNELS);
        long backgroundSum = 0L;
        for(int i = 0; i < channels; i++) {
            int bg = Integer.parseInt(csvLine[i+1].trim());
            if (bg < 0) {
                throw new IllegalArgumentException("Negative gamma background channel count: " + bg);
            }
            backgroundSum += bg;
        }
        latestBackgroundSum = (int) Math.min(backgroundSum, Integer.MAX_VALUE);

        if(latestBackgroundSum == 0) {
            getLogger().warn("No gamma background");
        }

        // Publish threshold data
        int index = 0;

        dataBlock.setTimeStamp(index++, Instant.now());

        double sqrtBackgroundSum = Math.sqrt(latestBackgroundSum);

        // Return equation for threshold calculation
        dataBlock.setDoubleValue(index++, latestBackgroundSum + (nVal * sqrtBackgroundSum));
        // Set sigma to 0 since we are not in an occupancy
        dataBlock.setDoubleValue(index++, sqrtBackgroundSum);
        dataBlock.setDoubleValue(index++, nVal);
        dataBlock.setIntValue(index, latestBackgroundSum);

        latestRecord = dataBlock;
        eventHandler.publish(new DataEvent(System.currentTimeMillis(), GammaThresholdOutput.this, dataBlock));
    }

    // This will be called when there is an available 5 interval (1 second) sum of gamma foreground counts
    public void onNewForeground(int[] foregroundCounts) {
        if(foregroundCounts == null || foregroundCounts.length < 4) {
            return;
        }

        if(latestBackgroundSum <= 0) {
            getLogger().warn("No available gamma background to calculate sigma!");
            return;
        }

        if(nVal == 0) {
            getLogger().warn("No available n sigma value. Please set in module config or wait for RPM to update.");
        }

        double latestThreshold = 0;

        if(latestRecord == null) {
            dataBlock = dataStruct.createDataBlock();
        } else {
            latestThreshold = latestRecord.getDoubleValue(1);
            dataBlock = latestRecord.renew();
        }

        // Sum up the current foreground using 64-bit accumulation
        long foregroundSum = 0L;
        for(int i = 0; i < 4; i++) {
            foregroundSum += Math.max(0, foregroundCounts[i]);
        }

        // Sigma calculation = FG-BG / sqrt(BG)
        sigmaVal = ((double) foregroundSum - (double) latestBackgroundSum)
                / Math.sqrt(latestBackgroundSum);

        dataBlock.setTimeStamp(0, Instant.now());
        dataBlock.setDoubleValue(1, latestThreshold); //Threshold should be set from before. If it's not, then this will never be called
        dataBlock.setDoubleValue(2, sigmaVal);
        dataBlock.setDoubleValue(3, nVal);
        dataBlock.setIntValue(4, latestBackgroundSum);

        latestRecord = dataBlock;
        eventHandler.publish(new DataEvent(System.currentTimeMillis(), GammaThresholdOutput.this, dataBlock));
    }

    @Override
    public DataComponent getRecordDescription() {
        return dataStruct;
    }

    @Override
    public DataEncoding getRecommendedEncoding() {
        return dataEncoding;
    }

    @Override
    public double getAverageSamplingPeriod() {
        return 0;
    }

    // Update n sigma if setup message received
    @Override
    public void handleEvent(Event e) {
        // On setup data received, update n sigma
        if(e instanceof DataEvent) {
            DataEvent dataEvent = (DataEvent) e;
            // Set n value to the value received from Setup Gamma 1
            double candidate = dataEvent.getSource().getLatestRecord().getDoubleValue(5);
            setNSigma(candidate);
        }
    }

    public double getNSigma() {
        return nVal;
    }

    public void setNSigma(double nSigma) {
        double sanitized = sanitizeNSigma(nSigma, Double.NaN);
        if (Double.isNaN(sanitized)) {
            getLogger().warn("Ignoring out-of-range nSigma value: {}", nSigma);
            return;
        }
        this.nVal = sanitized;
    }

}
