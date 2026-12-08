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

/**
 * Built-in Rule #6 ({@code DIAG-GAMMA-SUPPRESSION}): Gamma Background Suppression.
 */
public final class GammaBackgroundSuppressionRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofInt(
                    "minDipEvents7d", 3, 1, 50, "events",
                    "Minimum >=10% background suppression dip events in 7 days"),
            RuleParameterDescriptor.ofInt(
                    "minSubThresholdAlarms7d", 3, 1, 50, "alarms",
                    "Minimum sub-threshold gamma alarms in 7 days paired with suppression dips")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_GAMMA_SUPPRESSION;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Gamma Background Suppression";
    }

    @Override
    public String description() {
        return "Flags repeated >=10% background suppression dips paired with sub-threshold gamma alarms indicating shielding interference or parked vehicles.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_GAMMA_SUPPRESSION;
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
        int minDipEvents = ctx.paramInt(ruleId, "minDipEvents7d", 3, 1, 50);
        int minSubThresholdAlarms = ctx.paramInt(ruleId, "minSubThresholdAlarms7d", 3, 1, 50);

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

            List<Double> means = new ArrayList<>();
            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec >= window7dStart && r.gammaSampleCount > 0L && r.gammaBgMean > 0.0) {
                    means.add(r.gammaBgMean);
                }
            }
            double rollingMed = PeerBaselineNormalizer.median(means);
            int dipEvents = 0;
            int subThresholdAlarms = 0;
            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window7dStart) {
                    continue;
                }
                if (r.bgSuppressionDipCount > 0) {
                    dipEvents += r.bgSuppressionDipCount;
                } else if (rollingMed > 0.0 && r.gammaBgMin > 0.0 && r.gammaBgMin <= rollingMed * 0.90) {
                    dipEvents++;
                }
                subThresholdAlarms += Math.max(0, r.subThresholdGammaAlarmCount);
            }

            if (dipEvents >= minDipEvents && subThresholdAlarms >= minSubThresholdAlarms) {
                String observed = String.format(Locale.US,
                        "Observed %d gamma background suppression dips (>=10%% below rolling median %.1f cps) paired with %d sub-threshold gamma alarms in 7 days.",
                        dipEvents, rollingMed, subThresholdAlarms);
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("dipEvents7d", dipEvents);
                metrics.put("subThresholdAlarms7d", subThresholdAlarms);
                metrics.put("rollingMedianCps", SubsystemHealthModels.round1(rollingMed));
                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_GAMMA_SUPPRESSION,
                        Severity.ADVISORY,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        subThresholdAlarms,
                        7,
                        subThresholdAlarms,
                        observed,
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
