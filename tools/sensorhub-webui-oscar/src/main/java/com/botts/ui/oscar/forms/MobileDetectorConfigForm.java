/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2026 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.ui.oscar.forms;

import com.botts.impl.system.lane.config.PhoneRPMConfig;
import com.vaadin.ui.ComponentContainer;
import org.sensorhub.ui.AdminI18n;
import org.sensorhub.ui.GenericConfigForm;
import org.sensorhub.ui.data.BaseProperty;
import org.sensorhub.ui.data.ComplexProperty;
import org.sensorhub.ui.data.MyBeanItem;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;


/**
 * Curated form for Mobile Detector System modules: only the detector type and
 * connection are exposed while fixed-portal options inherited from LaneConfig
 * (cameras, vehicle OCR, extended occupancy threshold, WebRelay, fixed position,
 * and raw subsystem list) remain hidden. A phone detector has no connection (the
 * phone posts to this node), so its sub-form also leaves out the inherited Remote
 * Host and Remote Port, which would otherwise be required fields.
 */
@SuppressWarnings("serial")
public class MobileDetectorConfigForm extends GenericConfigForm {

    private static final String LANE_CONFIG_PACKAGE = "com.botts.impl.system.lane.config.";
    private static final String PROP_DETECTOR = "detectorConfig";

    private static final Set<String> HIDDEN_PROPS = Set.of(
            "laneOptionsConfig",
            "ocrConfig",
            "extendedOccupancyThresholdMinutes",
            "webRelayConfig",
            "location",
            "orientation",
            "subsystems",
            "sensorML",
            "lastUpdated");

    @Override
    protected boolean isFieldVisible(String propId) {
        if (HIDDEN_PROPS.contains(propId)) {
            return false;
        }
        return super.isFieldVisible(propId);
    }

    @Override
    public Map<String, Class<?>> getPossibleTypes(String propId, BaseProperty<?> prop) {
        if (PROP_DETECTOR.equals(propId)) {
            Map<String, Class<?>> classList = new LinkedHashMap<>();
            try {
                String rs350Label = AdminI18n.trConfig(
                        getLocale(), MobileDetectorConfigForm.class, "ui.detector.rs350Backpack", "RS-350 Backpack");
                String d5Label = AdminI18n.trConfig(
                        getLocale(), MobileDetectorConfigForm.class, "ui.detector.kromekD5", "Kromek D5");
                String phoneLabel = AdminI18n.trConfig(
                        getLocale(), MobileDetectorConfigForm.class, "ui.detector.oscarMikePhone", "OSCAR-MIKE Phone");
                classList.put(rs350Label, Class.forName(LANE_CONFIG_PACKAGE + "RS350RPMConfig"));
                classList.put(d5Label, Class.forName(LANE_CONFIG_PACKAGE + "D5RPMConfig"));
                classList.put(phoneLabel, PhoneRPMConfig.class);
            } catch (ClassNotFoundException e) {
                getOshLogger().error("Cannot find detector config class", e);
            }
            return classList;
        }

        return super.getPossibleTypes(propId, prop);
    }

    @Override
    protected ComponentContainer buildSubForm(final String propId, final ComplexProperty prop) {
        MyBeanItem<Object> child = prop.getValue();
        if (PROP_DETECTOR.equals(propId) && child != null && child.getBean() instanceof PhoneRPMConfig) {
            PhoneDetectorForm subform = new PhoneDetectorForm();
            subform.build(propId, prop, true);
            subform.setParentForm(this);
            addChangeObjectButton(subform, propId, prop, getPossibleTypes(propId, prop));
            allForms.add(subform);
            return subform;
        }
        return super.buildSubForm(propId, prop);
    }

    /** The phone's settings, without the endpoint fields every RPM config inherits. */
    public static class PhoneDetectorForm extends GenericConfigForm {
        @Override
        protected boolean isFieldVisible(String propId) {
            if (propId.endsWith("remoteHost") || propId.endsWith("remotePort")) {
                return false;
            }
            return super.isFieldVisible(propId);
        }
    }
}
