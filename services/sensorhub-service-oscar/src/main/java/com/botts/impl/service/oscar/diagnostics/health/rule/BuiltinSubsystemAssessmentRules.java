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

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthEvaluator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;

import java.util.List;
import java.util.Locale;
import java.util.function.BiFunction;

/**
 * Factory and canonical ID constants for OSCAR's 20 built-in calibrated Layer 1
 * {@link SubsystemAssessmentRule} implementations (all registered at priority {@code 100}).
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
                builtin(
                        RULE_WEATHER_RAINFALL,
                        "Rainfall Radon Washout Classifier",
                        "Detects concerted all-channel gamma background elevation (>=15%) paired with flat neutron counts and a characteristic 2-4h Pb-214 decay tail.",
                        DtcCode.DIAG_WEATHER_RAINFALL,
                        List.of("*"),
                        p -> true,
                        List.of(
                                RuleParameterDescriptor.ofDouble(
                                        "gammaRiseFactor", 1.15, 1.05, 2.0, "ratio",
                                        "Concerted all-channel gamma rise ratio above pre-event baseline required to classify rainfall washout"),
                                RuleParameterDescriptor.ofDouble(
                                        "neutronFlatTolerancePct", 10.0, 2.0, 50.0, "%",
                                        "Maximum neutron background deviation (%) permitted while classifying rainfall washout")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateWeatherRainfallRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_GAMMA_DIURNAL,
                        "Gamma Diurnal Oscillation",
                        "Flags repeated 24-hour thermal/PMT diurnal gamma background swings exceeding threshold and deviating from site peer diurnal behavior.",
                        DtcCode.DIAG_GAMMA_DIURNAL,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofDouble(
                                        "diurnalAmplitudeThresholdPct", 20.0, 5.0, 80.0, "%",
                                        "Peak-to-mean diurnal gamma background oscillation percentage triggering maintenance review"),
                                RuleParameterDescriptor.ofInt(
                                        "minConsecutiveDays", 3, 1, 7, "days",
                                        "Minimum consecutive flagged days within 7 days required to trigger"),
                                RuleParameterDescriptor.ofInt(
                                        "minFlaggedDays", 5, 1, 7, "days",
                                        "Minimum non-consecutive flagged days within 7 days required to trigger")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateGammaDiurnalRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_GAMMA_DRIFT,
                        "Gamma Baseline Drift & Multi-Month Aging Ramp",
                        "Combines 14-day two-sided Page-Hinkley step-shift detection (with post-tamper correlation) and 60-180d peer-normalized slow-ramp PMT/HV aging drift detection.",
                        DtcCode.DIAG_GAMMA_DRIFT,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofDouble(
                                        "shortTermShiftThresholdPct", 15.0, 5.0, 60.0, "%",
                                        "Sustained 14-day baseline shift percentage triggering advisory drift"),
                                RuleParameterDescriptor.ofDouble(
                                        "maintenanceShiftThresholdPct", 25.0, 10.0, 80.0, "%",
                                        "Sustained 14-day baseline shift percentage escalating severity to maintenance"),
                                RuleParameterDescriptor.ofDouble(
                                        "longTermRampThresholdPct", 8.0, 3.0, 40.0, "%",
                                        "Sustained 60-180d peer-normalized slow-ramp drift percentage triggering gradual PMT/HV aging advisory"),
                                RuleParameterDescriptor.ofInt(
                                        "longTermMinCleanDays", 45, 30, 150, "days",
                                        "Minimum clean non-rainfall days required before evaluating multi-month slow-ramp drift")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateGammaDriftRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_GAMMA_ALIGNMENT,
                        "Gamma Channel & Pillar Alignment",
                        "Detects single gamma detector or master/slave pillar divergence from sibling channels sustained across >=12 hours in 24h.",
                        DtcCode.DIAG_GAMMA_ALIGNMENT,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofDouble(
                                        "gammaAlignmentDivergencePct", 20.0, 5.0, 75.0, "%",
                                        "Single gamma detector or pillar divergence percentage from siblings"),
                                RuleParameterDescriptor.ofInt(
                                        "minDivergentHours24h", 12, 3, 24, "hours",
                                        "Minimum hours in 24h exceeding divergence threshold")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateGammaAlignmentRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_GAMMA_HV_SHORT,
                        "Gamma HV Arcing, Ground Short & Repeated Gamma Low",
                        "Detects bidirectional HV spikes, excessive Fano noise, isolated stuck/dead scalers, and repeated Gamma Low (GL) faults.",
                        DtcCode.DIAG_GAMMA_HV_SHORT,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofDouble(
                                        "highFanoThreshold", 6.0, 2.0, 25.0, "ratio",
                                        "Standalone Fano variance-to-mean ratio threshold indicating HV arcing or electronic noise"),
                                RuleParameterDescriptor.ofDouble(
                                        "pairedFanoThreshold", 3.0, 1.5, 15.0, "ratio",
                                        "Fano ratio threshold when paired with bidirectional channel spikes"),
                                RuleParameterDescriptor.ofInt(
                                        "minBadHours24h", 6, 1, 24, "hours",
                                        "Minimum abnormal hours in 24h required to trigger HV short or noise DTC"),
                                RuleParameterDescriptor.ofInt(
                                        "gammaLow7dThreshold", 5, 1, 50, "faults",
                                        "Minimum Gamma Low (GL) faults in 7d triggering maintenance review"),
                                RuleParameterDescriptor.ofInt(
                                        "gammaLow24hThreshold", 3, 1, 30, "faults",
                                        "Minimum Gamma Low (GL) faults in 24h triggering maintenance review")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateGammaHvShortRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_GAMMA_SUPPRESSION,
                        "Gamma Background Suppression",
                        "Flags repeated >=10% background suppression dips paired with sub-threshold gamma alarms indicating shielding interference or parked vehicles.",
                        DtcCode.DIAG_GAMMA_SUPPRESSION,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofInt(
                                        "minDipEvents7d", 3, 1, 50, "events",
                                        "Minimum >=10% background suppression dip events in 7 days"),
                                RuleParameterDescriptor.ofInt(
                                        "minSubThresholdAlarms7d", 3, 1, 50, "alarms",
                                        "Minimum sub-threshold gamma alarms in 7 days paired with suppression dips")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateGammaSuppressionRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_GAMMA_HIGH_REPEAT,
                        "Repeated Non-Rainfall Gamma High Faults",
                        "Detects recurring quick-recovery Gamma High faults outside rainfall washout windows and reports shift-hour clustering (e.g., adjacent NII x-ray).",
                        DtcCode.DIAG_GAMMA_HIGH_REPEAT,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofInt(
                                        "gammaHigh7dThreshold", 5, 1, 50, "faults",
                                        "Minimum non-rainfall Gamma High faults in 7 days"),
                                RuleParameterDescriptor.ofInt(
                                        "gammaHigh24hThreshold", 3, 1, 30, "faults",
                                        "Minimum non-rainfall Gamma High faults in 24 hours")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateGammaHighRepeatRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_NEUTRON_CORONA,
                        "Neutron HV Corona & Moisture Discharge",
                        "Identifies single-channel He-3 neutron spike bursts and early-morning (04:00-08:00 UTC) humidity-cycle anti-phase elevation.",
                        DtcCode.DIAG_NEUTRON_CORONA,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofInt(
                                        "minChannelSpikes7d", 5, 2, 50, "spikes",
                                        "Minimum single-channel neutron spike bursts across >=2 distinct hours in 7d"),
                                RuleParameterDescriptor.ofInt(
                                        "singleHourSpikeThreshold", 8, 3, 50, "spikes",
                                        "Single-hour neutron spike burst count threshold in 7d"),
                                RuleParameterDescriptor.ofDouble(
                                        "morningCoronaRatio", 1.35, 1.1, 5.0, "ratio",
                                        "Early-morning (04:00-08:00 UTC) to midday neutron background ratio threshold"),
                                RuleParameterDescriptor.ofInt(
                                        "minMorningCoronaDays", 2, 1, 7, "days",
                                        "Minimum days in 7d with anti-phase morning neutron elevation")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateNeutronCoronaRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_NEUTRON_DRIFT,
                        "Neutron Baseline & Fano Drift",
                        "Detects sustained 14-day neutron background rate shifts or prolonged abnormal neutron Fano variance ratios.",
                        DtcCode.DIAG_NEUTRON_DRIFT,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofDouble(
                                        "shiftThresholdPct", 25.0, 10.0, 100.0, "%",
                                        "Sustained 14-day neutron background percentage shift threshold"),
                                RuleParameterDescriptor.ofDouble(
                                        "minAbsoluteDeltaNps", 0.30, 0.05, 5.0, "nps",
                                        "Minimum absolute neutron rate delta (nps) required alongside percentage shift"),
                                RuleParameterDescriptor.ofInt(
                                        "abnormalFanoHoursThreshold", 24, 6, 168, "hours",
                                        "Minimum hours in 14d with abnormal neutron Fano ratio (>3.0 or <0.15)")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateNeutronDriftRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_RF_GAMMA_NEUTRON,
                        "Master-Pillar RF Gamma-to-Neutron Crosstalk",
                        "Detects simultaneous gamma and neutron alarms where neutron counts occur strictly in the Master pillar (n1+n2 >= 4x n3+n4).",
                        DtcCode.DIAG_RF_GAMMA_NEUTRON,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofInt(
                                        "minEvents7d", 3, 1, 30, "events",
                                        "Minimum master-only gamma-induced neutron alarm events in 7 days")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateRfGammaNeutronRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_TAMPER_FLAP,
                        "Cabinet Tamper Switch Chatter",
                        "Identifies single-lane rapid tamper switch chatter (>=5 transitions/24h with median dwell <30s), suppressed during site AC outages.",
                        DtcCode.DIAG_TAMPER_FLAP,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofInt(
                                        "minTransitions24h", 5, 2, 100, "transitions",
                                        "Minimum single-lane tamper transitions in 24 hours"),
                                RuleParameterDescriptor.ofDouble(
                                        "maxMedianDwellSec", 30.0, 1.0, 300.0, "s",
                                        "Maximum median dwell duration (seconds) distinguishing switch chatter from cabinet service")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateTamperFlapRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_POWER_LOSS_TAMPER,
                        "Site AC Power Loss & Portal Backup Battery Survival",
                        "Correlates multi-lane simultaneous tamper onset (<=30s), 5-9h backup depletion signatures, and <120m early backup battery collapse.",
                        DtcCode.DIAG_POWER_LOSS_TAMPER,
                        List.of("*"),
                        p -> true,
                        List.of(
                                RuleParameterDescriptor.ofInt(
                                        "minSimultaneousLanes", 2, 2, 20, "lanes",
                                        "Minimum lanes firing tamper within 30s to classify site AC power interruption"),
                                RuleParameterDescriptor.ofDouble(
                                        "shortBatterySurvivalThresholdMin", 120.0, 15.0, 360.0, "min",
                                        "Backup battery survival duration threshold (minutes) below which aging battery capacity is flagged")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluatePowerLossTamperRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_OCC_SPEED_ANOMALY,
                        "Occupancy, Speed Sensor & Alarm Rate Anomaly",
                        "Detects dead occupancy sensors (0 occ/48h vs active peers), stuck every-occupancy alarming, ghost <1s triggers, missing speed sensors, excessive modal speed, and peer-normalized high gamma alarm rates.",
                        DtcCode.DIAG_OCC_SPEED_ANOMALY,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofDouble(
                                        "modalSpeedThresholdKph", 16.0, 5.0, 60.0, "kph",
                                        "Modal transit speed threshold above which MDQ sensitivity degradation is flagged"),
                                RuleParameterDescriptor.ofDouble(
                                        "gammaAlarmRateThresholdPct", 3.0, 0.5, 25.0, "%",
                                        "Baseline 7-day gamma alarm rate threshold before peer NORM scaling"),
                                RuleParameterDescriptor.ofInt(
                                        "ghostOccupancy24hThreshold", 20, 5, 200, "occupancies",
                                        "Minimum <1s ghost occupancies in 24h"),
                                RuleParameterDescriptor.ofDouble(
                                        "missingSpeedRatioThreshold", 0.40, 0.10, 0.95, "ratio",
                                        "Fraction of occupancies missing speed readings over 7d"),
                                RuleParameterDescriptor.ofDouble(
                                        "stuckAlarmRatio24h", 0.85, 0.50, 1.00, "ratio",
                                        "24h fraction of occupancies alarming triggering stuck-alarming maintenance review")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateOccSpeedAnomalyRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_CAM_OPTICS_OCR,
                        "Camera RTSP Churn, Nighttime Optics & OCR Confidence",
                        "Detects RTSP disconnect churn, nighttime low-luminance IR degradation, declining OCR P50 confidence, and WebRelay control error bursts.",
                        DtcCode.DIAG_CAM_OPTICS_OCR,
                        List.of("CAMERA_RTSP", "*"),
                        p -> true,
                        List.of(
                                RuleParameterDescriptor.ofInt(
                                        "cameraDrops24hThreshold", 6, 2, 100, "drops",
                                        "RTSP camera disconnect count in 24h triggering churn alert"),
                                RuleParameterDescriptor.ofInt(
                                        "cameraOfflineSec24hThreshold", 900, 60, 43200, "s",
                                        "Cumulative camera offline seconds in 24h triggering alert"),
                                RuleParameterDescriptor.ofDouble(
                                        "ocrConfidenceDropRatio", 0.75, 0.30, 0.95, "ratio",
                                        "Recent-to-baseline OCR P50 confidence ratio below which optics/OCR degradation is flagged"),
                                RuleParameterDescriptor.ofInt(
                                        "webrelayErrors24hThreshold", 5, 1, 100, "errors",
                                        "WebRelay control or poll error count in 24h")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateCameraOpticsOcrRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_MOBILE_STAB_BATT,
                        "Mobile Spectroscopic Battery, Stabilization & Calibration",
                        "Monitors RS-350 and Kromek D5 battery runtime decay, K-40 stabilization latency and lock losses, energy resolution (FWHM), RTC skew, and GPS fix loss.",
                        DtcCode.DIAG_MOBILE_STAB_BATT,
                        List.of("MOBILE_SPECTROSCOPIC", "RS350", "KROMEK_D5", "*"),
                        p -> p == null || p.equipmentFamily() == null
                                || p.equipmentFamily().toUpperCase(Locale.ROOT).contains("MOBILE")
                                || p.equipmentFamily().toUpperCase(Locale.ROOT).contains("RS350")
                                || p.equipmentFamily().toUpperCase(Locale.ROOT).contains("KROMEK")
                                || "MOBILE".equalsIgnoreCase(p.subsystemType()),
                        List.of(
                                RuleParameterDescriptor.ofDouble(
                                        "minEstimatedRuntimeMin", 480.0, 60.0, 1440.0, "min",
                                        "Minimum full-charge mobile runtime (minutes) before advisory"),
                                RuleParameterDescriptor.ofDouble(
                                        "runtimeDecay30dThresholdPct", 30.0, 10.0, 80.0, "%",
                                        "30-day battery runtime decay percentage threshold"),
                                RuleParameterDescriptor.ofDouble(
                                        "maxStabilizationP95Sec", 300.0, 30.0, 1800.0, "s",
                                        "Cold-start K-40 stabilization P95 duration threshold (seconds)"),
                                RuleParameterDescriptor.ofDouble(
                                        "maxK40DriftPct", 2.0, 0.5, 10.0, "%",
                                        "Absolute K-40 peak drift percentage threshold"),
                                RuleParameterDescriptor.ofDouble(
                                        "maxRtcSkewSec", 30.0, 5.0, 600.0, "s",
                                        "Maximum mobile RTC clock skew (seconds)")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateMobileStabBattRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_NET_CORRELATED_DROP,
                        "Correlated Multi-Lane Network Outage & Uplink Health",
                        "Clusters >=3 lanes dropping offline within <=3s and flags host NIC link downgrade/errors, NTP drift, Cargo UFF SMB stalls, and Zero-Trust tunnel churn.",
                        DtcCode.DIAG_NET_CORRELATED_DROP,
                        List.of("NETWORK_SWITCH", "HOST_SERVER", "*"),
                        p -> true,
                        List.of(
                                RuleParameterDescriptor.ofInt(
                                        "nicErrors24hThreshold", 100, 10, 100000, "packets",
                                        "Host NIC hardware RX/TX errors in 24h (also paired with RX drops during correlated bursts)"),
                                RuleParameterDescriptor.ofDouble(
                                        "ntpOffsetMsThreshold", 500.0, 50.0, 10000.0, "ms",
                                        "Maximum host NTP clock offset (ms) before flagging synchronization drift"),
                                RuleParameterDescriptor.ofDouble(
                                        "uffSmbLatencyMsThreshold", 5000.0, 500.0, 60000.0, "ms",
                                        "Cargo UFF SMB P95 latency threshold (ms)"),
                                RuleParameterDescriptor.ofInt(
                                        "tunnelDrops24hThreshold", 6, 2, 100, "drops",
                                        "Zero-Trust federation tunnel disconnects in 24h")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateNetworkHealthRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_HOST_STORAGE_THERMAL,
                        "Host SMART Wear, Thermal Throttling, Disk Burn & TLS Expiry",
                        "Evaluates NVMe/USB SSD SMART wear & media errors, CPU thermal throttling, projected days to 85% disk utilization, stale verified backups, and gateway TLS certificate expiration.",
                        DtcCode.DIAG_HOST_STORAGE_THERMAL,
                        List.of("HOST_SERVER", "*"),
                        p -> true,
                        List.of(
                                RuleParameterDescriptor.ofDouble(
                                        "nvmeWearThresholdPct", 80.0, 50.0, 99.0, "%",
                                        "NVMe or USB SSD SMART percentage-used warning threshold"),
                                RuleParameterDescriptor.ofDouble(
                                        "diskUsedThresholdPct", 85.0, 60.0, 98.0, "%",
                                        "Host disk utilization warning threshold"),
                                RuleParameterDescriptor.ofDouble(
                                        "diskProjectionDaysThreshold", 30.0, 3.0, 180.0, "days",
                                        "Projected days remaining until 85% disk utilization warning threshold"),
                                RuleParameterDescriptor.ofInt(
                                        "thermalThrottleHours24h", 3, 1, 24, "hours",
                                        "Hours with CPU thermal throttling in 24h"),
                                RuleParameterDescriptor.ofInt(
                                        "tlsExpiryDaysThreshold", 30, 3, 90, "days",
                                        "Gateway HTTPS TLS certificate days remaining warning threshold")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateHostStorageThermalRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_UPS_POWER_QUALITY,
                        "Host UPS Power Quality & Battery Runtime Decay",
                        "Evaluates UPS replace-battery flags, input voltage brownout bursts, repeated on-battery transfers, and 30-day full-charge runtime degradation.",
                        DtcCode.DIAG_UPS_POWER_QUALITY,
                        List.of("UPS_POWER", "HOST_SERVER", "*"),
                        p -> true,
                        List.of(
                                RuleParameterDescriptor.ofInt(
                                        "brownouts30dThreshold", 5, 1, 100, "events",
                                        "UPS input voltage brownouts (<105V) in 30 days"),
                                RuleParameterDescriptor.ofInt(
                                        "outages7dThreshold", 3, 1, 50, "events",
                                        "UPS on-battery transfers in 7 days"),
                                RuleParameterDescriptor.ofDouble(
                                        "runtimeDecay30dThresholdPct", 30.0, 10.0, 80.0, "%",
                                        "UPS full-charge runtime decay percentage over 30 days")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateUpsPowerQualityRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_CONFIG_OR_REBOOT,
                        "Controller Configuration Drift, Mask Drop & Isolated Reboot",
                        "Detects SG2 detector channel mask reductions, controller setup parameter edits, clock skew, and isolated mid-day power cycles while filtering simultaneous >=3-lane site rollovers.",
                        DtcCode.DIAG_CONFIG_OR_REBOOT,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofInt(
                                        "siteRolloverMinLanes", 3, 2, 50, "lanes",
                                        "Simultaneous lanes resetting in the same UTC hour treated as site-wide midnight rollover or planned restart"),
                                RuleParameterDescriptor.ofDouble(
                                        "clockSkewMinutesThreshold", 15.0, 5.0, 120.0, "min",
                                        "Controller midnight rollover clock skew threshold (minutes)"),
                                RuleParameterDescriptor.ofInt(
                                        "maintenanceReboots7dThreshold", 3, 2, 20, "reboots",
                                        "Isolated lane reboots in 7d escalating severity to MAINTENANCE")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateConfigOrRebootRule(ctx, r.ruleId(), r.version())
                ),
                builtin(
                        RULE_GAMMA_SEASONAL,
                        SEASONAL_RULE_VERSION,
                        "Seasonal & Year-over-Year Gamma Detector Stability",
                        "Evaluates multi-year same-calendar-month quiet pre-dawn baseline drift, excessive or widening annual seasonal gamma amplitude, and Year-over-Year stationary within-hour 1 Hz peak-window Fano noise degradation with peer normalization.",
                        DtcCode.DIAG_GAMMA_SEASONAL,
                        List.of("*"),
                        BuiltinSubsystemAssessmentRules::isPortalOrAny,
                        List.of(
                                RuleParameterDescriptor.ofDouble(
                                        "yoyBaselineDriftThresholdPct", 10.0, 4.0, 40.0, "%",
                                        "Same-calendar-month Year-over-Year quiet pre-dawn gamma baseline drift percentage triggering advisory review"),
                                RuleParameterDescriptor.ofDouble(
                                        "seasonalAmplitudeThresholdPct", 25.0, 8.0, 80.0, "%",
                                        "Annual seasonal gamma background peak-to-trough amplitude (% of annual median) triggering thermal stability review"),
                                RuleParameterDescriptor.ofDouble(
                                        "seasonalGrowthThresholdPct", 8.0, 3.0, 30.0, "%",
                                        "Year-over-Year widening of annual seasonal gamma amplitude (percentage points) above peer change triggering review"),
                                RuleParameterDescriptor.ofDouble(
                                        "yoyFanoDeltaThreshold", 0.40, 0.15, 2.0, "ratio",
                                        "Minimum Year-over-Year increase in stationary within-hour 1 Hz peak-window gamma Fano ratio across matched months"),
                                RuleParameterDescriptor.ofDouble(
                                        "yoyFanoAbsoluteFloor", 1.60, 1.20, 5.0, "ratio",
                                        "Minimum latest stationary within-hour 1 Hz peak-window gamma Fano ratio floor required alongside YoY delta"),
                                RuleParameterDescriptor.ofInt(
                                        "minMonthsForSeasonal", 9, 6, 12, "months",
                                        "Minimum clean calendar months within a 12-month window required before evaluating seasonal amplitude")
                        ),
                        (ctx, r) -> SubsystemHealthEvaluator.evaluateGammaSeasonalRule(ctx, r.ruleId(), r.version())
                )
        );
    }

    private static boolean isPortalOrAny(EquipmentProfile profile) {
        if (profile == null || profile.subsystemType() == null || profile.subsystemType().isBlank()) {
            return true;
        }
        return !"MOBILE".equalsIgnoreCase(profile.subsystemType());
    }

    private static SubsystemAssessmentRule builtin(
            String ruleId,
            String displayName,
            String description,
            DtcCode targetDtc,
            List<String> supportedFamilies,
            java.util.function.Predicate<EquipmentProfile> supportsPredicate,
            List<RuleParameterDescriptor> params,
            BiFunction<AssessmentContext, SubsystemAssessmentRule, List<TriggeredAssessment>> evaluator
    ) {
        return builtin(
                ruleId,
                BUILTIN_VERSION,
                displayName,
                description,
                targetDtc,
                supportedFamilies,
                supportsPredicate,
                params,
                evaluator
        );
    }

    private static SubsystemAssessmentRule builtin(
            String ruleId,
            String version,
            String displayName,
            String description,
            DtcCode targetDtc,
            List<String> supportedFamilies,
            java.util.function.Predicate<EquipmentProfile> supportsPredicate,
            List<RuleParameterDescriptor> params,
            BiFunction<AssessmentContext, SubsystemAssessmentRule, List<TriggeredAssessment>> evaluator
    ) {
        return new SubsystemAssessmentRule() {
            @Override
            public String ruleId() {
                return ruleId;
            }

            @Override
            public String version() {
                return version;
            }

            @Override
            public String displayName() {
                return displayName;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public DtcCode targetDtc() {
                return targetDtc;
            }

            @Override
            public int priority() {
                return BUILTIN_PRIORITY;
            }

            @Override
            public List<String> supportedFamilies() {
                return supportedFamilies;
            }

            @Override
            public boolean supports(EquipmentProfile profile) {
                return supportsPredicate.test(profile);
            }

            @Override
            public List<RuleParameterDescriptor> parameterDescriptors() {
                return params;
            }

            @Override
            public List<TriggeredAssessment> evaluate(AssessmentContext ctx) {
                return evaluator.apply(ctx, this);
            }
        };
    }
}
