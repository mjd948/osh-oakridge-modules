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
 * {@code isConnected}, as the RS-350 publishes it: on a change, and otherwise at most once per
 * {@link #HEARTBEAT_INTERVAL_MILLIS}. "Connected" means live uploads keep arriving.
 */
public class PhoneConnectionStatusOutput extends AbstractSensorOutput<PhonePushSensor> {

    public static final String NAME = "connectionStatus";
    public static final long HEARTBEAT_INTERVAL_MILLIS = 30_000L;

    private DataRecord dataStruct;
    private DataEncoding dataEncoding;
    private Boolean lastPublished;
    private long lastPublishedAt = Long.MIN_VALUE;

    public PhoneConnectionStatusOutput(PhonePushSensor parent) {
        super(NAME, parent);
    }

    public void init() {
        RADHelper rad = new RADHelper();
        var samplingTime = rad.createPrecisionTimeStamp();
        var isConnected = rad.createBoolean()
                .name("isConnected")
                .label("Is Connected")
                .definition(RADHelper.getRadUri("ConnectionStatus"))
                .description("Is the phone still sending live readings")
                .build();
        dataStruct = rad.createRecord()
                .name(getName())
                .label("Connection Status")
                .updatable(true)
                .addField(samplingTime.getName(), samplingTime)
                .addField(isConnected.getName(), isConnected)
                .build();
        dataEncoding = new TextEncodingImpl(",", "\n");
    }

    /** @return true when a record was published */
    public synchronized boolean publish(boolean connected, long nowMillis) {
        if (lastPublished != null && lastPublished == connected
                && nowMillis - lastPublishedAt < HEARTBEAT_INTERVAL_MILLIS)
            return false;
        DataBlock block = latestRecord == null ? dataStruct.createDataBlock() : latestRecord.renew();
        block.setDoubleValue(0, nowMillis / 1000.0);
        block.setBooleanValue(1, connected);
        latestRecord = block;
        latestRecordTime = nowMillis;
        lastPublished = connected;
        lastPublishedAt = nowMillis;
        eventHandler.publish(new DataEvent(nowMillis, this, block));
        return true;
    }

    public synchronized Boolean lastPublished() {
        return lastPublished;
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
        return 30.0;
    }
}
