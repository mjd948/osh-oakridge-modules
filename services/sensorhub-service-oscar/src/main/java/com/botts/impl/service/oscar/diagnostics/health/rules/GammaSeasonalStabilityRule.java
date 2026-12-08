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

import com.botts.impl.service.oscar.diagnostics.health.SeasonalAnalysisEngine;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;

import java.util.List;

/**
 * Built-in Rule #20 ({@code DIAG-GAMMA-SEASONAL}): Seasonal &amp; Year-over-Year Gamma Detector
 * Stability (multi-year seasonal amplitude, YoY quiet baseline drift, and YoY peak Fano noise).
 */
public final class GammaSeasonalStabilityRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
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
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_GAMMA_SEASONAL;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.SEASONAL_RULE_VERSION;
    }

    @Override
    public String displayName() {
        return "Seasonal & Year-over-Year Gamma Detector Stability";
    }

    @Override
    public String description() {
        return "Evaluates multi-year same-calendar-month quiet pre-dawn baseline drift, excessive or widening annual seasonal gamma amplitude, and Year-over-Year stationary within-hour 1 Hz peak-window Fano noise degradation with peer normalization.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_GAMMA_SEASONAL;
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
        return SeasonalAnalysisEngine.evaluateRule(ctx, ruleId, ruleVersion);
    }
}
