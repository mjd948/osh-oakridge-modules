package com.botts.impl.sensor.rs350.output;

import com.botts.impl.sensor.rs350.MessageHandler;
import com.botts.impl.sensor.rs350.RS350Sensor;
import com.botts.impl.sensor.rs350.messages.RS350Message;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import net.opengis.swe.v20.DataEncoding;
import net.opengis.swe.v20.DataRecord;
import org.sensorhub.api.data.DataEvent;
import org.sensorhub.impl.sensor.AbstractSensorOutput;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.vast.data.DataArrayImpl;
import org.vast.data.TextEncodingImpl;

public class BackgroundOutput extends AbstractSensorOutput<RS350Sensor> implements MessageHandler.BackgroundListener {

    private static final String SENSOR_OUTPUT_NAME = "backgroundReport";
    private static final String SENSOR_OUTPUT_LABEL = "Background Report";


    protected DataRecord dataStruct;
    protected DataRecord liveDataStruct;
    protected DataEncoding dataEncoding;
    private final Rs350ClockSanitizer clockSanitizer;

    public BackgroundOutput(RS350Sensor parentSensor) {
        super(SENSOR_OUTPUT_NAME, parentSensor);
        this.clockSanitizer = parentSensor != null ? parentSensor.getClockSanitizer() : new Rs350ClockSanitizer();
    }

    public void init() {
        RADHelper radHelper = new RADHelper();

        var samplingTime = radHelper.createPrecisionTimeStamp();
        var duration = radHelper.createDuration();
        var linearSpectrumCount = radHelper.createArraySize("linearSpectrumCount", "linearSpectrumCount", "Linear Spectrum Count");
        var linearSpectrumArray = radHelper.createLinearSpectrum();
        var compressedSpectrumCount = radHelper.createArraySize("compressedSpectrumCount", "compressedSpectrumCount", "Compressed Spectrum Count");
        var compressedSpectrumArray = radHelper.createCompressedSpectrum();
        var gammaGrossCount = radHelper.createGammaGrossCount();
        var neutronGrossCount = radHelper.createNeutronGrossCount();

        dataStruct = radHelper.createRecord()
                .name(getName())
                .label(SENSOR_OUTPUT_LABEL)
                .definition(RADHelper.getRadUri("BackgroundReport"))
                .addField(samplingTime.getName(), samplingTime)
                .addField(duration.getName(), duration)
                .addField(linearSpectrumCount.getName(), linearSpectrumCount)
                .addField(linearSpectrumArray.getName(), linearSpectrumArray)
                .addField(compressedSpectrumCount.getName(), compressedSpectrumCount)
                .addField(compressedSpectrumArray.getName(), compressedSpectrumArray)
                .addField(gammaGrossCount.getName(), gammaGrossCount)
                .addField(neutronGrossCount.getName(), neutronGrossCount)
                .build();

        liveDataStruct = dataStruct.copy();
        dataEncoding = new TextEncodingImpl(",", "\n");
    }

    public void onNewMessage(RS350Message message) {
        // Build the record on a dedicated live DataRecord instance initialized once so
        // getRecordDescription() keeps its pristine variable-array template without
        // deep-cloning the SWE component tree on every 1 Hz measurement.
        DataRecord workingStruct = liveDataStruct != null ? liveDataStruct : dataStruct.copy();
        workingStruct.clearData();
        DataBlock dataBlock = workingStruct.createDataBlock();
        dataBlock.updateAtomCount();
        workingStruct.setData(dataBlock);

        long nowMillis = System.currentTimeMillis();
        long sanitizedTimeMillis = clockSanitizer.sanitizeTimestampMillis(
                message.getRs350BackgroundMeasurement().getStartDateTime(), nowMillis, SENSOR_OUTPUT_NAME);
        latestRecordTime = nowMillis / 1000;

        int index = 0;
        dataBlock.setLongValue(index++, sanitizedTimeMillis / 1000);
        dataBlock.setDoubleValue(index++, message.getRs350BackgroundMeasurement().getRealTimeDuration());

        int linearSpectrumSize = message.getRs350BackgroundMeasurement().getLinEnCalSpectrum().size();

        dataBlock.setIntValue(index++, linearSpectrumSize);
        var linearSpectrumArray = ((DataArrayImpl)workingStruct.getComponent("linearSpectrum"));
        linearSpectrumArray.updateSize();
        dataBlock.updateAtomCount();
        for (int i = 0; i < linearSpectrumSize; i++) {
            dataBlock.setDoubleValue(index++, message.getRs350BackgroundMeasurement().getLinEnCalSpectrum().get(i));
        }

        int compressedSpectrumSize = message.getRs350BackgroundMeasurement().getCmpEnCalSpectrum().size();

        dataBlock.setIntValue(index++, compressedSpectrumSize);
        var compressedSpectrumArray = ((DataArrayImpl)workingStruct.getComponent("compressedSpectrum"));
        compressedSpectrumArray.updateSize();
        dataBlock.updateAtomCount();
        for (int i = 0; i < compressedSpectrumSize; i++) {
            dataBlock.setDoubleValue(index++, message.getRs350BackgroundMeasurement().getCmpEnCalSpectrum().get(i));
        }

        dataBlock.setDoubleValue(index++, message.getRs350BackgroundMeasurement().getGammaGrossCount());
        dataBlock.setDoubleValue(index, message.getRs350BackgroundMeasurement().getNeutronGrossCount());
        latestRecord = dataBlock;

        eventHandler.publish(new DataEvent(latestRecordTime, BackgroundOutput.this, dataBlock));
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
}
