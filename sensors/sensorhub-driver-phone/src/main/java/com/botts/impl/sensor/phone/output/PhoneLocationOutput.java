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
 * The phone's GPS fix, in the record the RS-350 and D5 drivers publish
 * ({@code samplingTime, sensorLocation{lat, lon, alt}}, definition {@code location-output}). The
 * viewer recognises a mobile detector by an output named {@code location} and moves its walker
 * marker with it.
 */
public class PhoneLocationOutput extends AbstractSensorOutput<PhonePushSensor> {

    public static final String NAME = "location";

    private DataRecord dataStruct;
    private DataEncoding dataEncoding;

    public PhoneLocationOutput(PhonePushSensor parent) {
        super(NAME, parent);
    }

    public void init() {
        RADHelper rad = new RADHelper();
        var samplingTime = rad.createPrecisionTimeStamp();
        dataStruct = rad.createRecord()
                .name(getName())
                .label("Location")
                .definition(RADHelper.getRadUri("location-output"))
                .addField(samplingTime.getName(), samplingTime)
                .addField("sensorLocation", rad.createLocationVectorLLA().label("Sensor Location"))
                .build();
        dataEncoding = new TextEncodingImpl(",", "\n");
    }

    public void publish(PhoneLiveBatch.Fix fix) {
        DataBlock block = latestRecord == null ? dataStruct.createDataBlock() : latestRecord.renew();
        long ms = fix.time().toEpochMilli();
        block.setDoubleValue(0, ms / 1000.0);
        block.setDoubleValue(1, fix.lat());
        block.setDoubleValue(2, fix.lon());
        block.setDoubleValue(3, fix.alt() != null ? fix.alt() : 0.0);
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
