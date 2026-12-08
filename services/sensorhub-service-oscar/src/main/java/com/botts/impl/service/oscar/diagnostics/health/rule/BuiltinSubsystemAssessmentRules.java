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

package com.botts.impl.service.oscar.diagnostics.health.rule;

import com.botts.impl.service.oscar.diagnostics.health.rules.CameraOpticsOcrRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.ControllerConfigRebootRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaBackgroundSuppressionRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaBaselineDriftRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaChannelAlignmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaDiurnalOscillationRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaHighFaultRepeatRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaHvShortRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaSeasonalStabilityRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.HostStorageThermalRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.MobileStabilizationBatteryRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.NetworkCorrelatedOutageRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.NeutronBaselineDriftRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.NeutronCoronaSpikesRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.NeutronRfGammaCrosstalkRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.OccupancySpeedAnomalyRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.PowerLossTamperRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.TamperSwitchChatterRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.UpsPowerQualityRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.WeatherRainfallRule;

import java.util.List;

/**
 * Factory and canonical ID constants for OSCAR's 20 built-in calibrated Layer 1
 * {@link SubsystemAssessmentRule} implementations (all registered at priority {@code 100}).
 *
 * <p>Each built-in rule lives as an individual cohesive class under
 * {@code com.botts.impl.service.oscar.diagnostics.health.rules}. To introduce a new built-in rule,
 * add its {@link SubsystemAssessmentRule} class under {@code rules}, declare its canonical
 * {@code oscar.builtin.*} ID constant here, and register it in {@link #createAll()}.</p>
 */
public final class BuiltinSubsystemAssessmentRules {

    public static final String BUILTIN_PREFIX = "oscar.builtin.";
    public static final String BUILTIN_VERSION = "4.1.0";
    public static final String SEASONAL_RULE_VERSION = "4.1.3";

    public static final String RULE_WEATHER_RAINFALL = "oscar.builtin.weather.rainfall-washout";
    public static final String RULE_GAMMA_DIURNAL = "oscar.builtin.gamma.diurnal-oscillation";
    public static final String RULE_GAMMA_DRIFT = "oscar.builtin.gamma.baseline-drift";
    public static final String RULE_GAMMA_ALIGNMENT = "oscar.builtin.gamma.channel-alignment";
    public static final String RULE_GAMMA_HV_SHORT = "oscar.builtin.gamma.hv-short-and-gl";
    public static final String RULE_GAMMA_SUPPRESSION = "oscar.builtin.gamma.background-suppression";
    public static final String RULE_GAMMA_HIGH_REPEAT = "oscar.builtin.gamma.high-fault-repeat";
    public static final String RULE_NEUTRON_CORONA = "oscar.builtin.neutron.corona-and-spikes";
    public static final String RULE_NEUTRON_DRIFT = "oscar.builtin.neutron.baseline-drift";
    public static final String RULE_RF_GAMMA_NEUTRON = "oscar.builtin.neutron.rf-gamma-crosstalk";
    public static final String RULE_TAMPER_FLAP = "oscar.builtin.tamper.switch-chatter";
    public static final String RULE_POWER_LOSS_TAMPER = "oscar.builtin.power.tamper-and-battery-survival";
    public static final String RULE_OCC_SPEED_ANOMALY = "oscar.builtin.occupancy.speed-and-alarm-anomaly";
    public static final String RULE_CAM_OPTICS_OCR = "oscar.builtin.camera.optics-rtsp-and-ocr";
    public static final String RULE_MOBILE_STAB_BATT = "oscar.builtin.mobile.stabilization-and-battery";
    public static final String RULE_NET_CORRELATED_DROP = "oscar.builtin.network.correlated-outage-and-uplink";
    public static final String RULE_HOST_STORAGE_THERMAL = "oscar.builtin.host.storage-thermal-and-tls";
    public static final String RULE_UPS_POWER_QUALITY = "oscar.builtin.ups.power-quality-and-runtime";
    public static final String RULE_CONFIG_OR_REBOOT = "oscar.builtin.controller.config-and-reboot";
    public static final String RULE_GAMMA_SEASONAL = "oscar.builtin.gamma.seasonal-and-yoy";

    private BuiltinSubsystemAssessmentRules() {
    }

    public static List<SubsystemAssessmentRule> createAll() {
        return List.of(
                new WeatherRainfallRule(),
                new GammaDiurnalOscillationRule(),
                new GammaBaselineDriftRule(),
                new GammaChannelAlignmentRule(),
                new GammaHvShortRule(),
                new GammaBackgroundSuppressionRule(),
                new GammaHighFaultRepeatRule(),
                new NeutronCoronaSpikesRule(),
                new NeutronBaselineDriftRule(),
                new NeutronRfGammaCrosstalkRule(),
                new TamperSwitchChatterRule(),
                new PowerLossTamperRule(),
                new OccupancySpeedAnomalyRule(),
                new CameraOpticsOcrRule(),
                new MobileStabilizationBatteryRule(),
                new NetworkCorrelatedOutageRule(),
                new HostStorageThermalRule(),
                new UpsPowerQualityRule(),
                new ControllerConfigRebootRule(),
                new GammaSeasonalStabilityRule()
        );
    }
}
