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

/**
 * Live neutron reading, like the portal drivers' {@code neutronCounts}; published only for samples
 * that carry neutron data. {@code neutronGrossCount} is the rate rounded to whole counts per
 * second (what the viewer charts); {@code neutronCps} keeps the fraction a small tube needs.
 */
public class PhoneNeutronOutput extends AbstractSensorOutput<PhonePushSensor> {

    public static final String NAME = "neutronCounts";

    private DataRecord dataStruct;
    private DataEncoding dataEncoding;

    public PhoneNeutronOutput(PhonePushSensor parent) {
        super(NAME, parent);
    }

    public void init() {
        RADHelper rad = new RADHelper();
        var samplingTime = rad.createPrecisionTimeStamp();
        var alarmState = rad.createNeutronAlarmState();
        var gross = rad.createNeutronGrossCount();
        var cps = rad.createQuantity()
                .name("neutronCps")
                .label("Neutron Count Rate")
                .definition(RADHelper.getRadUri("NeutronCountRate"))
                .uomCode("1/s")
                .build();

        dataStruct = rad.createRecord()
                .name(getName())
                .label("Neutron Counts")
                .updatable(true)
                .definition(RADHelper.getRadUri("Neutron"))
                .addField(samplingTime.getName(), samplingTime)
                .addField(alarmState.getName(), alarmState)
                .addField(gross.getName(), gross)
                .addField(cps.getName(), cps)
                .build();
        dataEncoding = new TextEncodingImpl(",", "\n");
    }

    public void publish(PhoneLiveBatch.Sample s) {
        DataBlock block = latestRecord == null ? dataStruct.createDataBlock() : latestRecord.renew();
        long ms = s.time().toEpochMilli();
        block.setDoubleValue(0, ms / 1000.0);
        block.setStringValue(1, s.neutronAlarm() ? "Alarm" : "Background");
        block.setIntValue(2, (int) Math.min(Integer.MAX_VALUE, Math.round(s.neutronCps())));
        block.setDoubleValue(3, s.neutronCps());
        latestRecord = block;
        latestRecordTime = ms;
        eventHandler.publish(new DataEvent(ms, this, block));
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
        return 1.0;
    }
}
