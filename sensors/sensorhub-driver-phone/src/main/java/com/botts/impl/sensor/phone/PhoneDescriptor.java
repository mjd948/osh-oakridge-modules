/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 ******************************************************************************/

package com.botts.impl.sensor.phone;

import org.sensorhub.api.module.IModule;
import org.sensorhub.api.module.IModuleProvider;
import org.sensorhub.api.module.ModuleConfig;
import org.sensorhub.impl.module.JarModuleProvider;

public class PhoneDescriptor extends JarModuleProvider implements IModuleProvider {

    @Override
    public String getModuleName() {
        return "OSCAR-MIKE Phone Detector Driver";
    }

    @Override
    public String getModuleDescription() {
        return "Receives live readings and alarm events pushed by the OSCAR-MIKE phone app. "
                + "To deploy a phone, use the Mobile Detector System module instead.";
    }

    @Override
    public Class<? extends IModule<?>> getModuleClass() {
        return PhonePushSensor.class;
    }

    @Override
    public Class<? extends ModuleConfig> getModuleConfigClass() {
        return PhonePushConfig.class;
    }
}
