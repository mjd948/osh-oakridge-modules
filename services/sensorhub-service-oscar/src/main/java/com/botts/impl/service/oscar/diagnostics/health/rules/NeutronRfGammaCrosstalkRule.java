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
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Built-in Rule #10 ({@code DIAG-RF-GAMMA-NEUTRON}): Master-Pillar RF Gamma-to-Neutron Crosstalk.
 */
public final class NeutronRfGammaCrosstalkRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofInt(
                    "minEvents7d", 3, 1, 30, "events",
                    "Minimum master-only gamma-induced neutron alarm events in 7 days")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_RF_GAMMA_NEUTRON;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Master-Pillar RF Gamma-to-Neutron Crosstalk";
    }

    @Override
    public String description() {
        return "Detects simultaneous gamma and neutron alarms where neutron counts occur strictly in the Master pillar (n1+n2 >= 4x n3+n4).";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_RF_GAMMA_NEUTRON;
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
        int minEvents = ctx.paramInt(ruleId, "minEvents7d", 3, 1, 30);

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

            int rfEvents = 0;
            List<String> times = new ArrayList<>();
            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec >= window7dStart && r.masterOnlyGammaInducedNeutronAlarms > 0) {
                    rfEvents += r.masterOnlyGammaInducedNeutronAlarms;
                    times.add(SubsystemHealthModels.hourIso(r.bucketHourEpochSec));
                }
            }
            if (rfEvents >= minEvents) {
                String observed = String.format(Locale.US,
                        "%d simultaneous Gamma+Neutron alarms in 7 days showed neutron elevation strictly in the Master pillar (n1+n2 vs n3+n4 ratio >=4x).",
                        rfEvents);
                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_RF_GAMMA_NEUTRON,
                        Severity.MAINTENANCE,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        rfEvents,
                        7,
                        rfEvents,
                        observed,
                        Map.of("rfGammaNeutronCount7d", rfEvents),
                        BuiltInRuleHelpers.buildNeutronSparkline(series, 48),
                        BuiltInRuleHelpers.tailList(times, 8),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }
}
