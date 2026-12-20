/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 ******************************************************************************/

package com.botts.impl.system.lane.config;

import org.sensorhub.api.config.DisplayInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * An OSCAR-MIKE phone as the detector of a Mobile Detector System. The phone pushes its data to
 * {@code /sensorhub/buckets/mobile/<lane uniqueID>}, so the inherited Remote Host and Remote Port
 * are unused: leave them empty. These settings are copied into the lane's phone driver
 * ({@code PhonePushConfig}) on every (re)initialization.
 */
public class PhoneRPMConfig extends RPMConfig {

    @DisplayInfo(label = "Allowed Users", desc = "Optional local user IDs allowed to post to this lane via HTTP Basic. "
            + "When empty, uploads require a lane-bound oscar_mob_* device token (fail-closed).")
    public List<String> allowedUsers = new ArrayList<>();

    @DisplayInfo(label = "Silence Timeout (s)", desc = "Seconds without a live upload before the phone is shown offline")
    public int silenceTimeoutSeconds = 30;

    @DisplayInfo(label = "Automatic Web-ID", desc = "Send each uploaded alarm spectrum to Web-ID for identification. "
            + "Needs internet access from this node.")
    public boolean autoWebId = false;

    @DisplayInfo(label = "Web-ID DRF", desc = "Detector response function for Web-ID. Leave empty to use the one the phone sends.")
    public String webIdDrf;
}
