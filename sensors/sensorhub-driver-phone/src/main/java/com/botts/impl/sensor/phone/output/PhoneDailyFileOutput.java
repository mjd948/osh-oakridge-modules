/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 ******************************************************************************/

package com.botts.impl.sensor.phone.output;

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
 * The lane's occupancy state, with the field names the lane's {@code Rs350StateManager} parses
 * (as the RS-350 and D5 occupancy processes publish them):
 * {@code samplingTime, isOccupied, occupancyStartTime, isAlarming}. For a phone "occupied" means
 * its alarm is active, so the lane's live occupancy status follows the phone's alarm.
 */
public class PhoneDailyFileOutput extends AbstractSensorOutput<PhonePushSensor> {

    public static final String NAME = "dailyFile";
    public static final String OCCUPIED_NAME = "isOccupied";
    public static final String OCCUPANCY_START_TIME_NAME = "occupancyStartTime";
    public static final String ALARM_NAME = "isAlarming";

    private DataRecord dataStruct;
    private DataEncoding dataEncoding;

    public PhoneDailyFileOutput(PhonePushSensor parent) {
        super(NAME, parent);
    }

    public void init() {
        RADHelper rad = new RADHelper();
        var samplingTime = rad.createPrecisionTimeStamp();
        var occupied = rad.createBoolean()
                .name(OCCUPIED_NAME)
                .label("Is Occupied")
                .definition(RADHelper.getRadUri("RS350OccupancyStatus"))
                .value(false)
                .build();
        var start = rad.createTime()
                .asPhenomenonTimeIsoUTC()
                .name(OCCUPANCY_START_TIME_NAME)
                .label("Occupancy Start Time")
                .definition(RADHelper.getRadUri("OccupancyStartTime"))
                .build();
        var alarming = rad.createBoolean()
                .name(ALARM_NAME)
                .label("Is Alarming")
                .value(false)
                .build();
        dataStruct = rad.createRecord()
                .name(NAME)
                .label("Daily File")
                .updatable(true)
                .definition(RADHelper.getRadUri("DailyFile"))
                .addField(samplingTime.getName(), samplingTime)
                .addField(occupied.getName(), occupied)
                .addField(start.getName(), start)
                .addField(alarming.getName(), alarming)
                .build();
        dataEncoding = new TextEncodingImpl(",", "\n");
    }

    /**
     * @param alarmStartMillis start of the current alarm, ignored while not alarming
     */
    public void publish(long sampleMillis, boolean alarming, long alarmStartMillis) {
        DataBlock block = latestRecord == null ? dataStruct.createDataBlock() : latestRecord.renew();
        block.setDoubleValue(0, sampleMillis / 1000.0);
        block.setBooleanValue(1, alarming);
        block.setDoubleValue(2, alarming ? alarmStartMillis / 1000.0 : 0.0);
        block.setBooleanValue(3, alarming);
        latestRecord = block;
        latestRecordTime = sampleMillis;
        eventHandler.publish(new DataEvent(sampleMillis, this, block));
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
