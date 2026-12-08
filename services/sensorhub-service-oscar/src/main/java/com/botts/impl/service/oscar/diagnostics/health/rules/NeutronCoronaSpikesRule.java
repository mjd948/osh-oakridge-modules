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

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Built-in Rule #8 ({@code DIAG-NEUTRON-CORONA}): Neutron HV Corona &amp; Moisture Discharge
 * (single-channel He-3 spike bursts or 04:00-08:00 UTC anti-phase humidity-cycle elevation).
 */
public final class NeutronCoronaSpikesRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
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
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_NEUTRON_CORONA;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Neutron HV Corona & Moisture Discharge";
    }

    @Override
    public String description() {
        return "Identifies single-channel He-3 neutron spike bursts and early-morning (04:00-08:00 UTC) humidity-cycle anti-phase elevation.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_NEUTRON_CORONA;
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
        long window7dStart = ctx.evaluatedAtEpochSec() - (7L * 86_400L);
        int minChannelSpikes = ctx.paramInt(ruleId, "minChannelSpikes7d", 5, 2, 50);
        int singleHourSpikeThr = ctx.paramInt(ruleId, "singleHourSpikeThreshold", 8, 3, 50);
        double morningCoronaRatio = ctx.paramDouble(ruleId, "morningCoronaRatio", 1.35, 1.1, 5.0);
        int minMorningDays = ctx.paramInt(ruleId, "minMorningCoronaDays", 2, 1, 7);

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

            int[] chSpikeTotal = new int[4];
            int[] chSpikeHours = new int[4];
            TreeMap<LocalDate, List<Double>> morningN = new TreeMap<>();
            TreeMap<LocalDate, List<Double>> middayN = new TreeMap<>();
            List<String> faultTimes = new ArrayList<>();

            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window7dStart) {
                    continue;
                }
                boolean[] hourSpiked = new boolean[4];
                if (r.neutronChannelSpikes != null && r.neutronChannelSpikes.length == 4) {
                    for (int c = 0; c < 4; c++) {
                        if (r.neutronChannelSpikes[c] > 0) {
                            boolean legacySubFloor = r.neutronChannelMax != null
                                    && r.neutronChannelMax.length == 4
                                    && r.neutronChannelMax[c] > 0.0
                                    && r.neutronChannelMax[c] < 8.0;
                            if (!legacySubFloor) {
                                chSpikeTotal[c] += r.neutronChannelSpikes[c];
                                hourSpiked[c] = true;
                            }
                        }
                    }
                }
                if (r.neutronChannelMax != null && r.neutronChannelMax.length == 4
                        && r.neutronChannelMeans != null && r.neutronChannelMeans.length == 4) {
                    for (int c = 0; c < 4; c++) {
                        double[] sibMax = new double[3];
                        int idx = 0;
                        for (int o = 0; o < 4; o++) if (o != c) sibMax[idx++] = r.neutronChannelMax[o];
                        double sibMed = PeerBaselineNormalizer.median(sibMax);
                        if (r.neutronChannelMax[c] >= BuiltInRuleHelpers.neutronSingleChannelSpikeThreshold(sibMed)) {
                            hourSpiked[c] = true;
                            if (chSpikeTotal[c] == 0) {
                                chSpikeTotal[c] = 1;
                            }
                        }
                    }
                }
                for (int c = 0; c < 4; c++) {
                    if (hourSpiked[c]) {
                        chSpikeHours[c]++;
                        chSpikeTotal[c] = Math.max(chSpikeTotal[c], chSpikeHours[c]);
                        faultTimes.add(SubsystemHealthModels.hourIso(r.bucketHourEpochSec));
                    }
                }
                if (r.neutronSampleCount > 0L) {
                    var zdt = Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC);
                    int h = zdt.getHour();
                    LocalDate d = zdt.toLocalDate();
                    if (h >= 4 && h <= 8) {
                        morningN.computeIfAbsent(d, k -> new ArrayList<>()).add(r.neutronBgMean);
                    } else if (h >= 12 && h <= 18) {
                        middayN.computeIfAbsent(d, k -> new ArrayList<>()).add(r.neutronBgMean);
                    }
                }
            }

            int worstCh = -1;
            int worstChSpikes = 0;
            for (int c = 0; c < 4; c++) {
                if (((chSpikeTotal[c] >= minChannelSpikes && chSpikeHours[c] >= 2) || chSpikeTotal[c] >= singleHourSpikeThr)
                        && chSpikeTotal[c] > worstChSpikes) {
                    worstChSpikes = chSpikeTotal[c];
                    worstCh = c;
                }
            }

            int morningCoronaDays = 0;
            double maxMorningRatio = 0.0;
            for (Map.Entry<LocalDate, List<Double>> e : morningN.entrySet()) {
                List<Double> mid = middayN.get(e.getKey());
                if (mid == null || mid.isEmpty()) {
                    continue;
                }
                double mMax = PeerBaselineNormalizer.max(e.getValue());
                double dMean = PeerBaselineNormalizer.mean(mid);
                if (mMax >= Math.max(dMean * morningCoronaRatio, dMean + 0.8)) {
                    morningCoronaDays++;
                    double ratio = dMean > 0.0 ? mMax / dMean : mMax;
                    if (ratio > maxMorningRatio) maxMorningRatio = ratio;
                    faultTimes.add(e.getKey().atTime(6, 0).toInstant(ZoneOffset.UTC).toString());
                }
            }

            boolean singleChannelSpikes = worstCh >= 0;
            boolean morningCondensation = morningCoronaDays >= minMorningDays;
            if (singleChannelSpikes || morningCondensation) {
                String observed;
                if (singleChannelSpikes && morningCondensation) {
                    observed = String.format(Locale.US,
                            "Neutron channel n%d exhibited %d spike bursts alongside early-morning (04:00-08:00 UTC) humidity-cycle elevation across %d days (%.1fx midday).",
                            worstCh + 1, worstChSpikes, morningCoronaDays, maxMorningRatio);
                } else if (singleChannelSpikes) {
                    observed = String.format(Locale.US,
                            "Single-channel neutron spike bursts observed on n%d (%d spikes across %d hours in 7d) while sibling channels remained nominal.",
                            worstCh + 1, worstChSpikes, chSpikeHours[worstCh]);
                } else {
                    observed = String.format(Locale.US,
                            "Early-morning (04:00-08:00 UTC) anti-phase neutron background elevation detected across %d of the last 7 days (up to %.1fx midday baseline).",
                            morningCoronaDays, maxMorningRatio);
                }
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("channelDetail", observed);
                metrics.put("singleChannelSpikes", singleChannelSpikes);
                metrics.put("coronaSpikes7d", singleChannelSpikes ? worstChSpikes : 0);
                if (singleChannelSpikes) {
                    metrics.put("coronaChannel", "n" + (worstCh + 1));
                    metrics.put("coronaSpikeHours7d", chSpikeHours[worstCh]);
                }
                metrics.put("morningCondensation", morningCondensation);
                metrics.put("morningCoronaDays", morningCoronaDays);
                metrics.put("morningCoronaRatio", SubsystemHealthModels.round1(maxMorningRatio));
                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_NEUTRON_CORONA,
                        Severity.MAINTENANCE,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        Math.max(worstChSpikes, morningCoronaDays),
                        7,
                        Math.max(worstChSpikes, maxMorningRatio),
                        observed,
                        metrics,
                        BuiltInRuleHelpers.buildNeutronSparkline(series, 72),
                        BuiltInRuleHelpers.tailList(faultTimes, 8),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }
}
