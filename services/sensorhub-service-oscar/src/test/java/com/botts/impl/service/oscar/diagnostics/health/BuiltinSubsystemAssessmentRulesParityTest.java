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

package com.botts.impl.service.oscar.diagnostics.health;

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRegistry;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import org.junit.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies exact canonical registration order, per-rule class extraction under
 * {@code com.botts.impl.service.oscar.diagnostics.health.rules}, DTC mapping, versions,
 * equipment-family predicates, and all 67 {@link RuleParameterDescriptor} contracts across
 * OSCAR's 20 built-in Layer 1 diagnostic rules ({@code ORNL/oscar#196}).
 */
public class BuiltinSubsystemAssessmentRulesParityTest {

    private static final String EXPECTED_RULES_PACKAGE =
            "com.botts.impl.service.oscar.diagnostics.health.rules";

    private record ExpectedRuleContract(
            String ruleId,
            String version,
            DtcCode targetDtc,
            List<String> supportedFamilies,
            boolean supportsPortal,
            boolean supportsMobile,
            List<ExpectedParam> params
    ) {}

    private record ExpectedParam(
            String name,
            String type,
            Object defaultValue,
            double minValue,
            double maxValue,
            String unit
    ) {}

    private static final List<ExpectedRuleContract> EXPECTED_CATALOG = List.of(
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_WEATHER_RAINFALL,
                    "4.1.0",
                    DtcCode.DIAG_WEATHER_RAINFALL,
                    List.of("*"),
                    true, true,
                    List.of(
                            new ExpectedParam("gammaRiseFactor", RuleParameterDescriptor.TYPE_DOUBLE, 1.15, 1.05, 2.0, "ratio"),
                            new ExpectedParam("neutronFlatTolerancePct", RuleParameterDescriptor.TYPE_DOUBLE, 10.0, 2.0, 50.0, "%")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL,
                    "4.1.0",
                    DtcCode.DIAG_GAMMA_DIURNAL,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("diurnalAmplitudeThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 20.0, 5.0, 80.0, "%"),
                            new ExpectedParam("minConsecutiveDays", RuleParameterDescriptor.TYPE_INT, 3, 1.0, 7.0, "days"),
                            new ExpectedParam("minFlaggedDays", RuleParameterDescriptor.TYPE_INT, 5, 1.0, 7.0, "days")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_GAMMA_DRIFT,
                    "4.1.0",
                    DtcCode.DIAG_GAMMA_DRIFT,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("shortTermShiftThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 15.0, 5.0, 60.0, "%"),
                            new ExpectedParam("maintenanceShiftThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 25.0, 10.0, 80.0, "%"),
                            new ExpectedParam("longTermRampThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 8.0, 3.0, 40.0, "%"),
                            new ExpectedParam("longTermMinCleanDays", RuleParameterDescriptor.TYPE_INT, 45, 30.0, 150.0, "days")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_GAMMA_ALIGNMENT,
                    "4.1.0",
                    DtcCode.DIAG_GAMMA_ALIGNMENT,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("gammaAlignmentDivergencePct", RuleParameterDescriptor.TYPE_DOUBLE, 20.0, 5.0, 75.0, "%"),
                            new ExpectedParam("minDivergentHours24h", RuleParameterDescriptor.TYPE_INT, 12, 3.0, 24.0, "hours")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_GAMMA_HV_SHORT,
                    "4.1.0",
                    DtcCode.DIAG_GAMMA_HV_SHORT,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("highFanoThreshold", RuleParameterDescriptor.TYPE_DOUBLE, 6.0, 2.0, 25.0, "ratio"),
                            new ExpectedParam("pairedFanoThreshold", RuleParameterDescriptor.TYPE_DOUBLE, 3.0, 1.5, 15.0, "ratio"),
                            new ExpectedParam("minBadHours24h", RuleParameterDescriptor.TYPE_INT, 6, 1.0, 24.0, "hours"),
                            new ExpectedParam("gammaLow7dThreshold", RuleParameterDescriptor.TYPE_INT, 5, 1.0, 50.0, "faults"),
                            new ExpectedParam("gammaLow24hThreshold", RuleParameterDescriptor.TYPE_INT, 3, 1.0, 30.0, "faults")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_GAMMA_SUPPRESSION,
                    "4.1.0",
                    DtcCode.DIAG_GAMMA_SUPPRESSION,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("minDipEvents7d", RuleParameterDescriptor.TYPE_INT, 3, 1.0, 50.0, "events"),
                            new ExpectedParam("minSubThresholdAlarms7d", RuleParameterDescriptor.TYPE_INT, 3, 1.0, 50.0, "alarms")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_GAMMA_HIGH_REPEAT,
                    "4.1.0",
                    DtcCode.DIAG_GAMMA_HIGH_REPEAT,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("gammaHigh7dThreshold", RuleParameterDescriptor.TYPE_INT, 5, 1.0, 50.0, "faults"),
                            new ExpectedParam("gammaHigh24hThreshold", RuleParameterDescriptor.TYPE_INT, 3, 1.0, 30.0, "faults")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_NEUTRON_CORONA,
                    "4.1.0",
                    DtcCode.DIAG_NEUTRON_CORONA,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("minChannelSpikes7d", RuleParameterDescriptor.TYPE_INT, 5, 2.0, 50.0, "spikes"),
                            new ExpectedParam("singleHourSpikeThreshold", RuleParameterDescriptor.TYPE_INT, 8, 3.0, 50.0, "spikes"),
                            new ExpectedParam("morningCoronaRatio", RuleParameterDescriptor.TYPE_DOUBLE, 1.35, 1.1, 5.0, "ratio"),
                            new ExpectedParam("minMorningCoronaDays", RuleParameterDescriptor.TYPE_INT, 2, 1.0, 7.0, "days")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_NEUTRON_DRIFT,
                    "4.1.0",
                    DtcCode.DIAG_NEUTRON_DRIFT,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("shiftThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 25.0, 10.0, 100.0, "%"),
                            new ExpectedParam("minAbsoluteDeltaNps", RuleParameterDescriptor.TYPE_DOUBLE, 0.30, 0.05, 5.0, "nps"),
                            new ExpectedParam("abnormalFanoHoursThreshold", RuleParameterDescriptor.TYPE_INT, 24, 6.0, 168.0, "hours")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_RF_GAMMA_NEUTRON,
                    "4.1.0",
                    DtcCode.DIAG_RF_GAMMA_NEUTRON,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("minEvents7d", RuleParameterDescriptor.TYPE_INT, 3, 1.0, 30.0, "events")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_TAMPER_FLAP,
                    "4.1.0",
                    DtcCode.DIAG_TAMPER_FLAP,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("minTransitions24h", RuleParameterDescriptor.TYPE_INT, 5, 2.0, 100.0, "transitions"),
                            new ExpectedParam("maxMedianDwellSec", RuleParameterDescriptor.TYPE_DOUBLE, 30.0, 1.0, 300.0, "s")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_POWER_LOSS_TAMPER,
                    "4.1.0",
                    DtcCode.DIAG_POWER_LOSS_TAMPER,
                    List.of("*"),
                    true, true,
                    List.of(
                            new ExpectedParam("minSimultaneousLanes", RuleParameterDescriptor.TYPE_INT, 2, 2.0, 20.0, "lanes"),
                            new ExpectedParam("shortBatterySurvivalThresholdMin", RuleParameterDescriptor.TYPE_DOUBLE, 120.0, 15.0, 360.0, "min")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_OCC_SPEED_ANOMALY,
                    "4.1.0",
                    DtcCode.DIAG_OCC_SPEED_ANOMALY,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("modalSpeedThresholdKph", RuleParameterDescriptor.TYPE_DOUBLE, 16.0, 5.0, 60.0, "kph"),
                            new ExpectedParam("gammaAlarmRateThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 3.0, 0.5, 25.0, "%"),
                            new ExpectedParam("ghostOccupancy24hThreshold", RuleParameterDescriptor.TYPE_INT, 20, 5.0, 200.0, "occupancies"),
                            new ExpectedParam("missingSpeedRatioThreshold", RuleParameterDescriptor.TYPE_DOUBLE, 0.40, 0.10, 0.95, "ratio"),
                            new ExpectedParam("stuckAlarmRatio24h", RuleParameterDescriptor.TYPE_DOUBLE, 0.85, 0.50, 1.00, "ratio")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_CAM_OPTICS_OCR,
                    "4.1.0",
                    DtcCode.DIAG_CAM_OPTICS_OCR,
                    List.of("CAMERA_RTSP", "*"),
                    true, true,
                    List.of(
                            new ExpectedParam("cameraDrops24hThreshold", RuleParameterDescriptor.TYPE_INT, 6, 2.0, 100.0, "drops"),
                            new ExpectedParam("cameraOfflineSec24hThreshold", RuleParameterDescriptor.TYPE_INT, 900, 60.0, 43200.0, "s"),
                            new ExpectedParam("ocrConfidenceDropRatio", RuleParameterDescriptor.TYPE_DOUBLE, 0.75, 0.30, 0.95, "ratio"),
                            new ExpectedParam("webrelayErrors24hThreshold", RuleParameterDescriptor.TYPE_INT, 5, 1.0, 100.0, "errors")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_MOBILE_STAB_BATT,
                    "4.1.0",
                    DtcCode.DIAG_MOBILE_STAB_BATT,
                    List.of("MOBILE_SPECTROSCOPIC", "RS350", "KROMEK_D5", "*"),
                    false, true,
                    List.of(
                            new ExpectedParam("minEstimatedRuntimeMin", RuleParameterDescriptor.TYPE_DOUBLE, 480.0, 60.0, 1440.0, "min"),
                            new ExpectedParam("runtimeDecay30dThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 30.0, 10.0, 80.0, "%"),
                            new ExpectedParam("maxStabilizationP95Sec", RuleParameterDescriptor.TYPE_DOUBLE, 300.0, 30.0, 1800.0, "s"),
                            new ExpectedParam("maxK40DriftPct", RuleParameterDescriptor.TYPE_DOUBLE, 2.0, 0.5, 10.0, "%"),
                            new ExpectedParam("maxRtcSkewSec", RuleParameterDescriptor.TYPE_DOUBLE, 30.0, 5.0, 600.0, "s")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_NET_CORRELATED_DROP,
                    "4.1.0",
                    DtcCode.DIAG_NET_CORRELATED_DROP,
                    List.of("NETWORK_SWITCH", "HOST_SERVER", "*"),
                    true, true,
                    List.of(
                            new ExpectedParam("nicErrors24hThreshold", RuleParameterDescriptor.TYPE_INT, 100, 10.0, 100000.0, "packets"),
                            new ExpectedParam("ntpOffsetMsThreshold", RuleParameterDescriptor.TYPE_DOUBLE, 500.0, 50.0, 10000.0, "ms"),
                            new ExpectedParam("uffSmbLatencyMsThreshold", RuleParameterDescriptor.TYPE_DOUBLE, 5000.0, 500.0, 60000.0, "ms"),
                            new ExpectedParam("tunnelDrops24hThreshold", RuleParameterDescriptor.TYPE_INT, 6, 2.0, 100.0, "drops")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_HOST_STORAGE_THERMAL,
                    "4.1.0",
                    DtcCode.DIAG_HOST_STORAGE_THERMAL,
                    List.of("HOST_SERVER", "*"),
                    true, true,
                    List.of(
                            new ExpectedParam("nvmeWearThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 80.0, 50.0, 99.0, "%"),
                            new ExpectedParam("diskUsedThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 85.0, 60.0, 98.0, "%"),
                            new ExpectedParam("diskProjectionDaysThreshold", RuleParameterDescriptor.TYPE_DOUBLE, 30.0, 3.0, 180.0, "days"),
                            new ExpectedParam("thermalThrottleHours24h", RuleParameterDescriptor.TYPE_INT, 3, 1.0, 24.0, "hours"),
                            new ExpectedParam("tlsExpiryDaysThreshold", RuleParameterDescriptor.TYPE_INT, 30, 3.0, 90.0, "days")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_UPS_POWER_QUALITY,
                    "4.1.0",
                    DtcCode.DIAG_UPS_POWER_QUALITY,
                    List.of("UPS_POWER", "HOST_SERVER", "*"),
                    true, true,
                    List.of(
                            new ExpectedParam("brownouts30dThreshold", RuleParameterDescriptor.TYPE_INT, 5, 1.0, 100.0, "events"),
                            new ExpectedParam("outages7dThreshold", RuleParameterDescriptor.TYPE_INT, 3, 1.0, 50.0, "events"),
                            new ExpectedParam("runtimeDecay30dThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 30.0, 10.0, 80.0, "%")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_CONFIG_OR_REBOOT,
                    "4.1.0",
                    DtcCode.DIAG_CONFIG_OR_REBOOT,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("siteRolloverMinLanes", RuleParameterDescriptor.TYPE_INT, 3, 2.0, 50.0, "lanes"),
                            new ExpectedParam("clockSkewMinutesThreshold", RuleParameterDescriptor.TYPE_DOUBLE, 15.0, 5.0, 120.0, "min"),
                            new ExpectedParam("maintenanceReboots7dThreshold", RuleParameterDescriptor.TYPE_INT, 3, 2.0, 20.0, "reboots")
                    )),
            new ExpectedRuleContract(
                    BuiltinSubsystemAssessmentRules.RULE_GAMMA_SEASONAL,
                    "4.1.3",
                    DtcCode.DIAG_GAMMA_SEASONAL,
                    List.of("*"),
                    true, false,
                    List.of(
                            new ExpectedParam("yoyBaselineDriftThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 10.0, 4.0, 40.0, "%"),
                            new ExpectedParam("seasonalAmplitudeThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 25.0, 8.0, 80.0, "%"),
                            new ExpectedParam("seasonalGrowthThresholdPct", RuleParameterDescriptor.TYPE_DOUBLE, 8.0, 3.0, 30.0, "%"),
                            new ExpectedParam("yoyFanoDeltaThreshold", RuleParameterDescriptor.TYPE_DOUBLE, 0.40, 0.15, 2.0, "ratio"),
                            new ExpectedParam("yoyFanoAbsoluteFloor", RuleParameterDescriptor.TYPE_DOUBLE, 1.60, 1.20, 5.0, "ratio"),
                            new ExpectedParam("minMonthsForSeasonal", RuleParameterDescriptor.TYPE_INT, 9, 6.0, 12.0, "months")
                    ))
    );

    @Test
    public void allTwentyBuiltinRulesMatchCanonicalOrderPackageAndParameterSpecs() {
        List<SubsystemAssessmentRule> rules = BuiltinSubsystemAssessmentRules.createAll();
        assertEquals("Expected exactly 20 built-in rules", 20, rules.size());
        assertEquals("Expected catalog table to cover all 20 rules", 20, EXPECTED_CATALOG.size());

        EquipmentProfile portalProfile = new EquipmentProfile(
                "RAPISCAN_RPM", "RapiscanRPM", "RapiscanRPM", "PORTAL_GAMMA", "lane-1", "Lane-01");
        EquipmentProfile mobileProfile = new EquipmentProfile(
                "MOBILE_SPECTROSCOPIC", "RS-350", "RS-350", "MOBILE", "mobile-1", "RS350-01");

        Set<Class<?>> distinctClasses = new HashSet<>();
        int totalParams = 0;

        for (int i = 0; i < EXPECTED_CATALOG.size(); i++) {
            ExpectedRuleContract expected = EXPECTED_CATALOG.get(i);
            SubsystemAssessmentRule actual = rules.get(i);

            assertNotNull("Rule #" + (i + 1) + " must not be null", actual);
            assertFalse("Rule #" + (i + 1) + " must be a concrete named class, not anonymous",
                    actual.getClass().isAnonymousClass());
            assertEquals("Rule #" + (i + 1) + " must live under health.rules package",
                    EXPECTED_RULES_PACKAGE, actual.getClass().getPackageName());
            assertTrue("Each built-in rule must be a distinct class: " + actual.getClass().getName(),
                    distinctClasses.add(actual.getClass()));

            assertEquals("Canonical ruleId order mismatch at index " + i, expected.ruleId(), actual.ruleId());
            assertEquals("Version mismatch for " + expected.ruleId(), expected.version(), actual.version());
            assertEquals("Target DTC mismatch for " + expected.ruleId(), expected.targetDtc(), actual.targetDtc());
            assertEquals("Priority mismatch for " + expected.ruleId(),
                    SubsystemAssessmentRule.BUILTIN_PRIORITY, actual.priority());
            assertEquals("Supported families mismatch for " + expected.ruleId(),
                    expected.supportedFamilies(), actual.supportedFamilies());
            assertNotNull(actual.displayName());
            assertFalse(actual.displayName().isBlank());
            assertNotNull(actual.description());
            assertFalse(actual.description().isBlank());

            assertEquals("Portal supports() mismatch for " + expected.ruleId(),
                    expected.supportsPortal(), actual.supports(portalProfile));
            assertEquals("Mobile supports() mismatch for " + expected.ruleId(),
                    expected.supportsMobile(), actual.supports(mobileProfile));
            assertTrue("Null profile should be supported by " + expected.ruleId(), actual.supports(null));

            List<RuleParameterDescriptor> actualParams = actual.parameterDescriptors();
            assertEquals("Parameter count mismatch for " + expected.ruleId(),
                    expected.params().size(), actualParams.size());
            for (int p = 0; p < expected.params().size(); p++) {
                ExpectedParam ep = expected.params().get(p);
                RuleParameterDescriptor ap = actualParams.get(p);
                assertEquals("Param name mismatch on " + expected.ruleId(), ep.name(), ap.name());
                assertEquals("Param type mismatch on " + expected.ruleId() + "." + ep.name(), ep.type(), ap.type());
                assertEquals("Param defaultValue mismatch on " + expected.ruleId() + "." + ep.name(),
                        ep.defaultValue(), ap.defaultValue());
                assertEquals("Param minValue mismatch on " + expected.ruleId() + "." + ep.name(),
                        ep.minValue(), ap.minValue(), 1e-9);
                assertEquals("Param maxValue mismatch on " + expected.ruleId() + "." + ep.name(),
                        ep.maxValue(), ap.maxValue(), 1e-9);
                assertEquals("Param unit mismatch on " + expected.ruleId() + "." + ep.name(), ep.unit(), ap.unit());
                assertNotNull(ap.description());
                assertFalse(ap.description().isBlank());
                totalParams++;
            }
        }

        assertEquals(20, distinctClasses.size());
        assertEquals("Expected exact calibrated count of 67 built-in parameters across all 20 rules", 67, totalParams);

        // Verify SubsystemAssessmentRegistry surfaces all 20 rules as built-in with exact IDs
        SubsystemAssessmentRegistry registry = new SubsystemAssessmentRegistry();
        assertEquals(20, SubsystemAssessmentRegistry.BUILTIN_RULE_IDS.size());
        assertEquals(20, registry.rules().size());
        List<Map<String, Object>> descriptors = registry.listRuleDescriptors(new SubsystemDiagnosticsConfig());
        assertEquals(20, descriptors.size());
        for (Map<String, Object> desc : descriptors) {
            assertEquals(Boolean.TRUE, desc.get("builtIn"));
            assertEquals("builtin", desc.get("source"));
            assertEquals(Boolean.TRUE, desc.get("enabled"));
        }
    }
}
