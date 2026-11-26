/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 ******************************************************************************/

package com.botts.impl.sensor.phone.output;

import com.botts.impl.sensor.phone.PhoneLiveBatch;
import com.botts.impl.sensor.phone.PhonePushSensor;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import net.opengis.swe.v20.DataEncoding;
import net.opengis.swe.v20.DataRecord;
import org.sensorhub.api.data.DataEvent;
import org.sensorhub.impl.sensor.AbstractSensorOutput;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.vast.data.TextEncodingImpl;

import java.util.Objects;

/**
 * What the phone says about itself and the detector it reads: published when any of it changes,
 * and otherwise once per {@link #REPEAT_MILLIS} so a battery figure stays current.
 */
public class PhoneStatusOutput extends AbstractSensorOutput<PhonePushSensor> {

    public static final String NAME = "status";
    public static final long REPEAT_MILLIS = 60_000L;

    private DataRecord dataStruct;
    private DataEncoding dataEncoding;
    private Object lastKey;
    private long lastPublishedAt = Long.MIN_VALUE;

    public PhoneStatusOutput(PhonePushSensor parent) {
        super(NAME, parent);
    }

    public void init() {
        RADHelper rad = new RADHelper();
        var samplingTime = rad.createPrecisionTimeStamp();
        dataStruct = rad.createRecord()
                .name(getName())
                .label("Phone Status")
                .updatable(true)
                .definition(RADHelper.getRadUri("PhoneStatus"))
                .addField(samplingTime.getName(), samplingTime)
                .addField("detectorKind", rad.createText().name("detectorKind").label("Detector Kind")
                        .definition(RADHelper.getRadUri("DetectorKind")).build())
                .addField("manufacturer", rad.createRIManufacturerName())
                .addField("model", rad.createRIModelName())
                .addField("serialNumber", rad.createText().name("serialNumber").label("Serial Number")
                        .definition(RADHelper.getRadInstrumentUri("Identifier")).build())
                .addField("firmware", rad.createFirmwareVersion())
                .addField("detectorBattery", rad.createQuantity().name("detectorBattery").label("Detector Battery")
                        .definition(RADHelper.getRadInstrumentUri("BatteryCharge")).uomCode("%").build())
                .addField("phoneBattery", rad.createQuantity().name("phoneBattery").label("Phone Battery")
                        .definition(RADHelper.getRadUri("PhoneBatteryCharge")).uomCode("%").build())
                .addField("appVersion", rad.createText().name("appVersion").label("App Version")
                        .definition(RADHelper.getRadUri("SoftwareVersion")).build())
                .addField("channels", rad.createCount().name("channels").label("Spectrum Channels")
                        .definition(RADHelper.getRadUri("ChannelCount")).build())
                .addField("neutronCapable", rad.createBoolean().name("neutronCapable").label("Has Neutron Detector")
                        .definition(RADHelper.getRadUri("NeutronCapable")).build())
                .build();
        dataEncoding = new TextEncodingImpl(",", "\n");
    }

    /** @return true when a record was published */
    public synchronized boolean publish(PhoneLiveBatch.Device device, PhoneLiveBatch.Detector detector, long nowMillis) {
        if (device == null && detector == null)
            return false;
        Object key = java.util.Arrays.asList(device, detector);
        if (Objects.equals(key, lastKey) && nowMillis - lastPublishedAt < REPEAT_MILLIS)
            return false;

        DataBlock block = latestRecord == null ? dataStruct.createDataBlock() : latestRecord.renew();
        int i = 0;
        block.setDoubleValue(i++, nowMillis / 1000.0);
        block.setStringValue(i++, text(detector != null ? detector.kind() : null));
        block.setStringValue(i++, text(detector != null ? detector.manufacturer() : null));
        block.setStringValue(i++, text(detector != null ? detector.model() : null));
        block.setStringValue(i++, text(detector != null ? detector.serial() : null));
        block.setStringValue(i++, text(detector != null ? detector.firmware() : null));
        block.setDoubleValue(i++, detector != null && detector.batteryPct() != null ? detector.batteryPct() : Double.NaN);
        block.setDoubleValue(i++, device != null && device.batteryPct() != null ? device.batteryPct() : Double.NaN);
        block.setStringValue(i++, text(device != null ? device.appVersion() : null));
        block.setIntValue(i++, detector != null ? detector.channels() : 0);
        block.setBooleanValue(i, detector != null && detector.neutronCapable());

        latestRecord = block;
        latestRecordTime = nowMillis;
        lastKey = key;
        lastPublishedAt = nowMillis;
        eventHandler.publish(new DataEvent(nowMillis, this, block));
        return true;
    }

    private static String text(String s) {
        return s == null ? "" : s;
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
        return 60.0;
    }
}
