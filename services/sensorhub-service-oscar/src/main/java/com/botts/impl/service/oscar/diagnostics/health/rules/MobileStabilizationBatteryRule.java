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

package com.botts.impl.service.oscar.diagnostics.health.rules;

import com.botts.impl.service.oscar.diagnostics.health.PeerBaselineNormalizer;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Built-in Rule #15 ({@code DIAG-MOBILE-STAB-BATT}): Mobile Spectroscopic Battery,
 * Stabilization &amp; Calibration (RS-350 and Kromek D5).
 */
public final class MobileStabilizationBatteryRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("MOBILE_SPECTROSCOPIC", "RS350", "KROMEK_D5", "*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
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
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_MOBILE_STAB_BATT;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Mobile Spectroscopic Battery, Stabilization & Calibration";
    }

    @Override
    public String description() {
        return "Monitors RS-350 and Kromek D5 battery runtime decay, K-40 stabilization latency and lock losses, energy resolution (FWHM), RTC skew, and GPS fix loss.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_MOBILE_STAB_BATT;
    }

    @Override
    public List<String> supportedFamilies() {
        return SUPPORTED_FAMILIES;
    }

    @Override
    public boolean supports(EquipmentProfile p) {
        return p == null || p.equipmentFamily() == null
                || p.equipmentFamily().toUpperCase(Locale.ROOT).contains("MOBILE")
                || p.equipmentFamily().toUpperCase(Locale.ROOT).contains("RS350")
                || p.equipmentFamily().toUpperCase(Locale.ROOT).contains("KROMEK")
                || "MOBILE".equalsIgnoreCase(p.subsystemType());
    }

    @Override
    public List<RuleParameterDescriptor> parameterDescriptors() {
        return PARAMETERS;
    }

    @Override
    public List<TriggeredAssessment> evaluate(AssessmentContext ctx) {
        return evaluate(ctx, ruleId(), version());
    }

    public static List<TriggeredAssessment> evaluate(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long nowSec = ctx.evaluatedAtEpochSec();
        long window7dStart = nowSec - (7L * 86_400L);
        long window30dStart = nowSec - (30L * 86_400L);

        double minEstRuntimeMin = ctx.paramDouble(ruleId, "minEstimatedRuntimeMin", 480.0, 60.0, 1440.0);
        double runtimeDecayThrPct = ctx.paramDouble(ruleId, "runtimeDecay30dThresholdPct", 30.0, 10.0, 80.0);
        double maxStabP95Sec = ctx.paramDouble(ruleId, "maxStabilizationP95Sec", 300.0, 30.0, 1800.0);
        double maxK40DriftPct = ctx.paramDouble(ruleId, "maxK40DriftPct", 2.0, 0.5, 10.0);
        double maxRtcSkewSec = ctx.paramDouble(ruleId, "maxRtcSkewSec", 30.0, 5.0, 600.0);

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<MobileHourRollup>> entry : ctx.mobileRollupsByUid().entrySet()) {
            String deviceUid = entry.getKey();
            List<MobileHourRollup> series = entry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            MobileHourRollup latest = series.get(series.size() - 1);
            String label = BuiltInRuleHelpers.resolveMobileLabel(series, deviceUid);
            String model = latest.deviceModel != null ? latest.deviceModel : "RS-350";
            String fam = latest.equipmentFamily != null ? latest.equipmentFamily : "MOBILE_SPECTROSCOPIC";

            List<Double> runtimeHistory = new ArrayList<>();
            List<Double> stabBase = new ArrayList<>();
            List<Double> fwhmBase = new ArrayList<>();
            Double latestRuntime = null;
            Double latestStabP95 = null;
            Double latestK40 = null;
            Double latestFwhm = null;
            double maxRtcSkew = 0.0;
            int lockLosses7d = 0;
            int gpsTotal7d = 0;
            int gpsLost7d = 0;

            for (MobileHourRollup r : series) {
                if (r.bucketHourEpochSec < window30dStart) {
                    continue;
                }
                if (r.estimatedFullRuntimeMin != null) {
                    runtimeHistory.add(r.estimatedFullRuntimeMin);
                    latestRuntime = r.estimatedFullRuntimeMin;
                }
                if (r.coldStartStabP95Sec != null) {
                    latestStabP95 = r.coldStartStabP95Sec;
                    if (r.bucketHourEpochSec < window7dStart) stabBase.add(r.coldStartStabP95Sec);
                }
                if (r.k40PeakDriftPct != null) latestK40 = r.k40PeakDriftPct;
                if (r.energyResolutionFwhmPct != null) {
                    latestFwhm = r.energyResolutionFwhmPct;
                    if (r.bucketHourEpochSec < window7dStart) fwhmBase.add(r.energyResolutionFwhmPct);
                }
                if (r.bucketHourEpochSec >= window7dStart) {
                    lockLosses7d += Math.max(0, r.stabilizationLockLossCount);
                    if (r.rtcClockSkewMaxSec != null && Math.abs(r.rtcClockSkewMaxSec) > maxRtcSkew) {
                        maxRtcSkew = Math.abs(r.rtcClockSkewMaxSec);
                    }
                    gpsTotal7d += Math.max(0, r.gpsFixSamples);
                    gpsLost7d += Math.max(0, r.gpsFixLostSamples);
                }
            }

            double runtimeDecayPct = 0.0;
            if (runtimeHistory.size() >= 2) {
                double firstRt = runtimeHistory.get(0);
                double lastRt = runtimeHistory.get(runtimeHistory.size() - 1);
                if (firstRt > 0.0) {
                    runtimeDecayPct = ((firstRt - lastRt) / firstRt) * 100.0;
                }
            }

            boolean battIssue = (latestRuntime != null && latestRuntime < minEstRuntimeMin)
                    || runtimeDecayPct >= runtimeDecayThrPct;
            double baseStabMed = PeerBaselineNormalizer.median(stabBase);
            boolean stabIssue = (latestStabP95 != null
                    && (latestStabP95 > maxStabP95Sec || (baseStabMed > 10.0 && latestStabP95 > baseStabMed * 2.0)))
                    || lockLosses7d >= 3;
            double baseFwhmMed = PeerBaselineNormalizer.median(fwhmBase);
            boolean k40FwhmIssue = (latestK40 != null && Math.abs(latestK40) >= maxK40DriftPct)
                    || (latestFwhm != null && baseFwhmMed > 0.0 && (latestFwhm - baseFwhmMed) >= 1.5);
            double gpsLossPct = gpsTotal7d > 0 ? (100.0 * gpsLost7d) / gpsTotal7d : 0.0;
            boolean rtcGpsIssue = maxRtcSkew > maxRtcSkewSec || (gpsTotal7d >= 20 && gpsLossPct >= 50.0);

            if (battIssue || stabIssue || k40FwhmIssue || rtcGpsIssue) {
                Severity unitStatus = ((latestRuntime != null && latestRuntime < 360.0) || runtimeDecayPct >= 35.0
                        || lockLosses7d >= 5 || (latestK40 != null && Math.abs(latestK40) >= 3.0))
                        ? Severity.MAINTENANCE
                        : Severity.ADVISORY;
                List<String> parts = new ArrayList<>();
                if (battIssue) {
                    parts.add(String.format(Locale.US, "estimated runtime %.0fm (%.1f%% 30d decay)",
                            latestRuntime != null ? latestRuntime : 0.0, Math.max(0.0, runtimeDecayPct)));
                }
                if (stabIssue) {
                    parts.add(String.format(Locale.US, "stabilization p95 %.0fs / %d lock losses in 7d",
                            latestStabP95 != null ? latestStabP95 : 0.0, lockLosses7d));
                }
                if (k40FwhmIssue) {
                    parts.add(String.format(Locale.US, "K-40 drift %.2f%% / FWHM %.2f%%",
                            latestK40 != null ? latestK40 : 0.0, latestFwhm != null ? latestFwhm : 0.0));
                }
                if (rtcGpsIssue) {
                    parts.add(String.format(Locale.US, "RTC skew %.1fs / GPS fix loss %.1f%%", maxRtcSkew, gpsLossPct));
                }
                String observed = String.format(Locale.US, "Mobile unit %s (%s): %s.", label, model, String.join("; ", parts));
                double fwhmDeltaPp = (latestFwhm != null && baseFwhmMed > 0.0) ? (latestFwhm - baseFwhmMed) : 0.0;
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("batteryDecay", battIssue);
                metrics.put("stabilizationIssue", stabIssue);
                metrics.put("k40OrFwhmDrift", k40FwhmIssue);
                metrics.put("rtcOrGpsIssue", rtcGpsIssue);
                if (latestRuntime != null) metrics.put("runtimeMin", SubsystemHealthModels.round1(latestRuntime));
                metrics.put("runtimeDecayPct", SubsystemHealthModels.round1(Math.max(0.0, runtimeDecayPct)));
                if (latestStabP95 != null) metrics.put("stabP95Sec", SubsystemHealthModels.round1(latestStabP95));
                metrics.put("lockLosses", lockLosses7d);
                if (latestK40 != null) metrics.put("k40DriftPct", SubsystemHealthModels.round2(latestK40));
                metrics.put("fwhmDeltaPp", SubsystemHealthModels.round2(fwhmDeltaPp));
                if (latestFwhm != null) metrics.put("fwhmPct", SubsystemHealthModels.round2(latestFwhm));
                metrics.put("rtcSkewSec", SubsystemHealthModels.round1(maxRtcSkew));
                metrics.put("gpsLossPct", SubsystemHealthModels.round1(gpsLossPct));
                metrics.put("detail", observed);

                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_MOBILE_STAB_BATT,
                        unitStatus,
                        deviceUid,
                        label,
                        null,
                        fam,
                        model,
                        parts.size(),
                        30,
                        Math.max(runtimeDecayPct, Math.max(lockLosses7d, maxRtcSkew)),
                        observed,
                        metrics,
                        null,
                        List.of(),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }
}
