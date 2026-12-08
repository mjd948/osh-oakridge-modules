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
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Built-in Rule #9 ({@code DIAG-NEUTRON-DRIFT}): Neutron Baseline &amp; Fano Drift.
 */
public final class NeutronBaselineDriftRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofDouble(
                    "shiftThresholdPct", 25.0, 10.0, 100.0, "%",
                    "Sustained 14-day neutron background percentage shift threshold"),
            RuleParameterDescriptor.ofDouble(
                    "minAbsoluteDeltaNps", 0.30, 0.05, 5.0, "nps",
                    "Minimum absolute neutron rate delta (nps) required alongside percentage shift"),
            RuleParameterDescriptor.ofInt(
                    "abnormalFanoHoursThreshold", 24, 6, 168, "hours",
                    "Minimum hours in 14d with abnormal neutron Fano ratio (>3.0 or <0.15)")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_NEUTRON_DRIFT;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Neutron Baseline & Fano Drift";
    }

    @Override
    public String description() {
        return "Detects sustained 14-day neutron background rate shifts or prolonged abnormal neutron Fano variance ratios.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_NEUTRON_DRIFT;
    }

    @Override
    public List<String> supportedFamilies() {
        return SUPPORTED_FAMILIES;
    }

    @Override
    public boolean supports(EquipmentProfile profile) {
        return BuiltInRuleHelpers.isPortalOrAny(profile);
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
        long window14dStart = ctx.evaluatedAtEpochSec() - (14L * 86_400L);
        double shiftThresholdPct = ctx.paramDouble(ruleId, "shiftThresholdPct", 25.0, 10.0, 100.0);
        double minAbsDeltaNps = ctx.paramDouble(ruleId, "minAbsoluteDeltaNps", 0.30, 0.05, 5.0);
        int abnormalFanoHoursThr = ctx.paramInt(ruleId, "abnormalFanoHoursThreshold", 24, 6, 168);

        // Precompute hourly site median neutron background on multi-lane sites (>=4 lanes)
        // to suppress site-wide environmental/barometric/snow/cutover baseline shifts.
        Map<Long, Double> siteNeutronMedianByHour = Map.of();
        if (ctx.laneRollupsByUid().size() >= 4) {
            Map<Long, List<Double>> byHour = new HashMap<>();
            for (List<LaneHourRollup> s : ctx.laneRollupsByUid().values()) {
                if (s == null || s.isEmpty()) continue;
                for (LaneHourRollup r : s) {
                    if (r != null && r.bucketHourEpochSec >= window14dStart
                            && r.neutronSampleCount > 0L && r.neutronBgMean > 0.05) {
                        byHour.computeIfAbsent(r.bucketHourEpochSec, k -> new ArrayList<>()).add(r.neutronBgMean);
                    }
                }
            }
            Map<Long, Double> medians = new HashMap<>();
            for (Map.Entry<Long, List<Double>> e : byHour.entrySet()) {
                if (e.getValue().size() >= 2) {
                    double med = PeerBaselineNormalizer.median(e.getValue());
                    if (med > 0.05) {
                        medians.put(e.getKey(), med);
                    }
                }
            }
            siteNeutronMedianByHour = medians;
        }

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> laneEntry : ctx.laneRollupsByUid().entrySet()) {
            String laneUid = laneEntry.getKey();
            List<LaneHourRollup> series = laneEntry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            LaneHourRollup latest = series.get(series.size() - 1);
            String laneLabel = BuiltInRuleHelpers.resolveLaneLabel(series, laneUid);
            String family = BuiltInRuleHelpers.safeFamily(latest.equipmentFamily);
            String driverModel = latest.driverModel;
            String opView = latest.operationalView;

            List<LaneHourRollup> valid = new ArrayList<>();
            int abnormalFanoHours = 0;
            double worstHighFano = 0.0;
            double worstLowFano = Double.POSITIVE_INFINITY;
            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec >= window14dStart && r.neutronSampleCount > 0L) {
                    valid.add(r);
                    if (r.neutronSampleCount >= 10L && r.neutronBgMean >= 0.5 && Double.isFinite(r.neutronFanoRatio)) {
                        if (r.neutronFanoRatio > 3.0) {
                            abnormalFanoHours++;
                            if (r.neutronFanoRatio > worstHighFano) worstHighFano = r.neutronFanoRatio;
                        } else if (r.neutronFanoRatio > 0.0 && r.neutronFanoRatio < 0.15) {
                            abnormalFanoHours++;
                            if (r.neutronFanoRatio < worstLowFano) worstLowFano = r.neutronFanoRatio;
                        }
                    }
                }
            }

            double absShiftPct = 0.0;
            double baseMed = 0.0;
            double recentMed = 0.0;
            boolean driftTriggered = false;
            if (valid.size() >= 36) {
                long latestHour = valid.get(valid.size() - 1).bucketHourEpochSec;
                long cutoff = latestHour - (23L * 3600L);
                List<Double> base = new ArrayList<>();
                List<Double> recent = new ArrayList<>();
                for (LaneHourRollup r : valid) {
                    if (r.bucketHourEpochSec < cutoff) base.add(r.neutronBgMean);
                    else recent.add(r.neutronBgMean);
                }
                if (base.size() >= 12 && recent.size() >= 20) {
                    baseMed = PeerBaselineNormalizer.median(base);
                    recentMed = PeerBaselineNormalizer.median(recent);
                    double delta = Math.abs(recentMed - baseMed);
                    if (baseMed > 0.1 && delta >= minAbsDeltaNps) {
                        absShiftPct = (delta / baseMed) * 100.0;
                        if (absShiftPct >= shiftThresholdPct) {
                            driftTriggered = true;
                        }
                    }
                }
                if (driftTriggered && !siteNeutronMedianByHour.isEmpty()) {
                    List<Double> basePeerRatios = new ArrayList<>();
                    List<Double> recentPeerRatios = new ArrayList<>();
                    for (LaneHourRollup r : valid) {
                        if (r.neutronBgMean <= 0.05) continue;
                        Double siteMed = siteNeutronMedianByHour.get(r.bucketHourEpochSec);
                        if (siteMed != null && siteMed > 0.05) {
                            if (r.bucketHourEpochSec < cutoff) {
                                basePeerRatios.add(r.neutronBgMean / siteMed);
                            } else {
                                recentPeerRatios.add(r.neutronBgMean / siteMed);
                            }
                        }
                    }
                    if (basePeerRatios.size() >= 12 && recentPeerRatios.size() >= 20) {
                        double basePeerMed = PeerBaselineNormalizer.median(basePeerRatios);
                        double recentPeerMed = PeerBaselineNormalizer.median(recentPeerRatios);
                        if (basePeerMed > 0.0) {
                            double peerRatioShiftPct = ((recentPeerMed - basePeerMed) / basePeerMed) * 100.0;
                            if (Math.abs(peerRatioShiftPct) < shiftThresholdPct * 0.60) {
                                driftTriggered = false;
                            }
                        }
                    }
                }
            }

            boolean abnormalFano = abnormalFanoHours >= abnormalFanoHoursThr;
            if (driftTriggered || abnormalFano) {
                double effectiveShiftPct = driftTriggered ? absShiftPct : 0.0;
                double worstFano = worstHighFano > 3.0
                        ? worstHighFano
                        : (Double.isFinite(worstLowFano) ? worstLowFano : 0.0);
                Severity sev = (effectiveShiftPct >= 40.0 || worstHighFano > 5.0)
                        ? Severity.MAINTENANCE : Severity.ADVISORY;
                String observed;
                if (driftTriggered) {
                    observed = String.format(Locale.US,
                            "Sustained neutron background shift of %.1f%% (from %.2f to %.2f nps) across >=24 hours.",
                            absShiftPct, baseMed, recentMed);
                } else if (worstHighFano > 3.0) {
                    observed = String.format(Locale.US,
                            "Neutron counter noise stayed abnormally high (peak variance-to-mean ratio %.2f vs. ~1.0 normal) across %d hours.",
                            worstHighFano, abnormalFanoHours);
                } else if (Double.isFinite(worstLowFano)) {
                    observed = String.format(Locale.US,
                            "Neutron counter readings stayed abnormally flat/stuck (minimum variance-to-mean ratio %.2f vs. ~1.0 normal) across %d hours.",
                            worstLowFano, abnormalFanoHours);
                } else {
                    observed = String.format(Locale.US,
                            "Abnormal neutron counter variance persisted across %d hours.",
                            abnormalFanoHours);
                }
                double rateMetric = Math.max(effectiveShiftPct,
                        worstHighFano > 3.0 ? worstHighFano : (double) abnormalFanoHours);
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("rateShift", driftTriggered);
                metrics.put("shiftPct", SubsystemHealthModels.round1(effectiveShiftPct));
                metrics.put("baselineMean", SubsystemHealthModels.round2(baseMed));
                metrics.put("recentMean", SubsystemHealthModels.round2(recentMed));
                metrics.put("abnormalFano", abnormalFano);
                metrics.put("abnormalFanoHours", abnormalFanoHours);
                metrics.put("worstFano", SubsystemHealthModels.round2(worstFano));
                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_NEUTRON_DRIFT,
                        sev,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        Math.max(24, abnormalFanoHours),
                        14,
                        rateMetric,
                        observed,
                        metrics,
                        BuiltInRuleHelpers.buildNeutronSparkline(series, 72),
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
