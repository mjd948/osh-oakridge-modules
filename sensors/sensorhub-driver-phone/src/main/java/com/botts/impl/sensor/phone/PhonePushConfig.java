/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 ******************************************************************************/

package com.botts.impl.sensor.phone;

import org.sensorhub.api.config.DisplayInfo;
import org.sensorhub.api.sensor.SensorConfig;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration of a phone that pushes its readings to this node. The phone dials in, so there
 * is no host or port: the lane's Mobile Detector System sets {@link #serialNumber} to the lane's
 * unique ID, and the phone posts to {@code /sensorhub/buckets/mobile/<that ID>}.
 */
public class PhonePushConfig extends SensorConfig {

    public static final int DEFAULT_SILENCE_TIMEOUT_SECONDS = 30;

    @DisplayInfo.Required
    @DisplayInfo(label = "Serial Number", desc = "Lane key the phone posts to; set by the Mobile Detector System")
    public String serialNumber;

    @DisplayInfo(label = "Allowed Users", desc = "Optional local user IDs allowed to post to this lane via HTTP Basic. "
            + "When empty, uploads require a lane-bound oscar_mob_* device token (fail-closed).")
    public List<String> allowedUsers = new ArrayList<>();

    @DisplayInfo(label = "Silence Timeout (s)", desc = "Seconds without a live upload before the phone is shown offline")
    public int silenceTimeoutSeconds = DEFAULT_SILENCE_TIMEOUT_SECONDS;

    @DisplayInfo(label = "Automatic Web-ID", desc = "Send each uploaded alarm spectrum to Web-ID for identification. "
            + "Needs internet access from this node.")
    public boolean autoWebId = false;

    @DisplayInfo(label = "Web-ID DRF", desc = "Detector response function for Web-ID. Leave empty to use the one the phone sends.")
    public String webIdDrf;

    /** The lane key: {@link #serialNumber} without a {@code urn:osh:system:lane:} prefix. */
    public String laneKey() {
        return PhonePushSensor.laneKeyOf(serialNumber);
    }

    public int effectiveSilenceTimeoutSeconds() {
        return silenceTimeoutSeconds > 0 ? silenceTimeoutSeconds : DEFAULT_SILENCE_TIMEOUT_SECONDS;
    }
}
