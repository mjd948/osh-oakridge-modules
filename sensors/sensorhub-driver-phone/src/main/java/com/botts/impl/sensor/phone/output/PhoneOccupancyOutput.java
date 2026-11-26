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
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;

/**
 * The phone lane's alarm events, in the extended occupancy record (base fields plus
 * {@code alarmCategoryCode, latitude, longitude}) that the RS-350 lanes use. It only registers
 * the datastream: {@link PhonePushSensor#insertOccupancy} writes each row straight into the
 * database so the new observation's ID comes back at once, and records it here as the latest.
 * {@link #setData(Occupancy)} is therefore never used for phone lanes.
 */
public class PhoneOccupancyOutput extends OccupancyOutput<PhonePushSensor> {

    public PhoneOccupancyOutput(PhonePushSensor parent) {
        super(parent);
        dataStruct = OccupancyExtended.createExtendedRecordStructure();
        dataStruct.setName(NAME);
    }

    /** Records an inserted row as this output's latest, without publishing it a second time. */
    public synchronized void recordInserted(DataBlock block, long timeMillis) {
        latestRecord = block;
        latestRecordTime = timeMillis;
    }
}
