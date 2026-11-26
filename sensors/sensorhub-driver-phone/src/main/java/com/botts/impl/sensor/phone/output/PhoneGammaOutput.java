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
 * Live gamma reading, named and shaped like the portal drivers' {@code gammaCounts} so the viewer
 * draws the lane chart, the live alarm banner and the dashboard alarm sound from it:
 * {@code samplingTime, alarmState (Alarm|Background), gammaGrossCount (cps, rounded), dose (µSv/h),
 * alarmLevel (a pager's own 0-9 level, 0 when none)}.
 */
public class PhoneGammaOutput extends AbstractSensorOutput<PhonePushSensor> {

    public static final String NAME = "gammaCounts";
    public static final String ALARM_LEVEL_NAME = "alarmLevel";

    private DataRecord dataStruct;
    private DataEncoding dataEncoding;

    public PhoneGammaOutput(PhonePushSensor parent) {
        super(NAME, parent);
    }

    public void init() {
        RADHelper rad = new RADHelper();
        var samplingTime = rad.createPrecisionTimeStamp();
        var alarmState = rad.createGammaAlarmState();
        var gross = rad.createGammaGrossCount();
        var dose = rad.createDoseUSVh();
        var level = rad.createCount()
                .name(ALARM_LEVEL_NAME)
                .label("Alarm Level")
                .definition(RADHelper.getRadUri("AlarmLevel"))
                .description("The detector's own alarm level (pagers), 0 when it reports none")
                .build();

        dataStruct = rad.createRecord()
                .name(getName())
                .label("Gamma Counts")
                .updatable(true)
                .definition(RADHelper.getRadUri("Gamma"))
                .addField(samplingTime.getName(), samplingTime)
                .addField(alarmState.getName(), alarmState)
                .addField(gross.getName(), gross)
                .addField(dose.getName(), dose)
                .addField(level.getName(), level)
                .build();
        dataEncoding = new TextEncodingImpl(",", "\n");
    }

    public void publish(PhoneLiveBatch.Sample s) {
        DataBlock block = latestRecord == null ? dataStruct.createDataBlock() : latestRecord.renew();
        long ms = s.time().toEpochMilli();
        block.setDoubleValue(0, ms / 1000.0);
        block.setStringValue(1, s.gammaAlarm() ? "Alarm" : "Background");
        block.setIntValue(2, (int) Math.min(Integer.MAX_VALUE, Math.round(s.gammaCps())));
        block.setDoubleValue(3, s.doseUSvh() != null ? s.doseUSvh() : Double.NaN);
        block.setIntValue(4, s.alarmActive() && s.alarmLevel() != null ? s.alarmLevel() : 0);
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
