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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Built-in Rule #4 ({@code DIAG-GAMMA-ALIGNMENT}): Gamma Channel &amp; Pillar Alignment
 * (&gt;20% single detector or pillar divergence &gt;=12h in 24h).
 */
public final class GammaChannelAlignmentRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofDouble(
                    "gammaAlignmentDivergencePct", 20.0, 5.0, 75.0, "%",
                    "Single gamma detector or pillar divergence percentage from siblings"),
            RuleParameterDescriptor.ofInt(
                    "minDivergentHours24h", 12, 3, 24, "hours",
                    "Minimum hours in 24h exceeding divergence threshold")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_GAMMA_ALIGNMENT;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Gamma Channel & Pillar Alignment";
    }

    @Override
    public String description() {
        return "Detects single gamma detector or master/slave pillar divergence from sibling channels sustained across >=12 hours in 24h.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_GAMMA_ALIGNMENT;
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
        long window24hStart = ctx.evaluatedAtEpochSec() - 86_400L;
        double thresholdPct = ctx.paramDouble(
                ruleId, "gammaAlignmentDivergencePct",
                ctx.config().effectiveGammaAlignmentDivergencePct(), 5.0, 75.0);
        double thresholdFrac = thresholdPct / 100.0;
        int minDivergentHours = ctx.paramInt(ruleId, "minDivergentHours24h", 12, 3, 24);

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
            Set<Long> rainHours = ctx.rainfallHoursForLane(laneUid);

            int[] chDivergentHours = new int[4];
            double[] chMaxDivPct = new double[4];
            int pillarDivergentHours = 0;
            double pillarMaxDivPct = 0.0;

            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window24hStart || rainHours.contains(r.bucketHourEpochSec)) {
                    continue;
                }
                if (!BuiltInRuleHelpers.hasValid4Channels(r.gammaChannelMeans)) {
                    continue;
                }
                double[] ch = r.gammaChannelMeans;
                for (int c = 0; c < 4; c++) {
                    double[] siblings = new double[3];
                    int idx = 0;
                    for (int o = 0; o < 4; o++) {
                        if (o != c) siblings[idx++] = ch[o];
                    }
                    double sibMed = PeerBaselineNormalizer.median(siblings);
                    if (sibMed > 1.0) {
                        double frac = Math.abs(ch[c] - sibMed) / sibMed;
                        if (frac > thresholdFrac) {
                            chDivergentHours[c]++;
                            double pct = frac * 100.0;
                            if (pct > chMaxDivPct[c]) chMaxDivPct[c] = pct;
                        }
                    }
                }
                double master = ch[0] + ch[1];
                double slave = ch[2] + ch[3];
                double avgPillar = (master + slave) / 2.0;
                if (avgPillar > 2.0) {
                    double pFrac = Math.abs(master - slave) / avgPillar;
                    if (pFrac > thresholdFrac) {
                        pillarDivergentHours++;
                        double pct = pFrac * 100.0;
                        if (pct > pillarMaxDivPct) pillarMaxDivPct = pct;
                    }
                }
            }

            int bestCh = -1;
            int bestChHours = 0;
            for (int c = 0; c < 4; c++) {
                if (chDivergentHours[c] >= minDivergentHours && chDivergentHours[c] > bestChHours) {
                    bestChHours = chDivergentHours[c];
                    bestCh = c;
                }
            }
            if (bestCh >= 0 || pillarDivergentHours >= minDivergentHours) {
                String detail;
                double metric;
                int occHours;
                String affectedChannel;
                boolean isPillarPair;
                if (bestCh >= 0 && chMaxDivPct[bestCh] >= pillarMaxDivPct) {
                    detail = String.format(Locale.US,
                            "Gamma detector g%d diverged by up to %.1f%% from sibling detectors across %d hours in the last 24h.",
                            bestCh + 1, chMaxDivPct[bestCh], bestChHours);
                    metric = chMaxDivPct[bestCh];
                    occHours = bestChHours;
                    affectedChannel = "g" + (bestCh + 1);
                    isPillarPair = false;
                } else {
                    detail = String.format(Locale.US,
                            "Master pillar (g1+g2) and Slave pillar (g3+g4) diverged by up to %.1f%% across %d hours in the last 24h.",
                            pillarMaxDivPct, pillarDivergentHours);
                    metric = pillarMaxDivPct;
                    occHours = pillarDivergentHours;
                    affectedChannel = "Master vs Slave";
                    isPillarPair = true;
                }
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("channelDetail", detail);
                metrics.put("divergencePct", SubsystemHealthModels.round1(metric));
                metrics.put("divergentHours24h", occHours);
                metrics.put("affectedChannel", affectedChannel);
                metrics.put("isPillarPair", isPillarPair);
                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_GAMMA_ALIGNMENT,
                        Severity.MAINTENANCE,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        occHours,
                        1,
                        SubsystemHealthModels.round2(metric),
                        detail,
                        metrics,
                        ctx.buildGammaSparkline(series, 72),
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
