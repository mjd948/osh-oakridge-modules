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

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Built-in Rule #7 ({@code DIAG-GAMMA-HIGH-REPEAT}): Repeated Non-Rainfall Gamma High Faults
 * (excluding rainfall washout windows).
 */
public final class GammaHighFaultRepeatRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofInt(
                    "gammaHigh7dThreshold", 5, 1, 50, "faults",
                    "Minimum non-rainfall Gamma High faults in 7 days"),
            RuleParameterDescriptor.ofInt(
                    "gammaHigh24hThreshold", 3, 1, 30, "faults",
                    "Minimum non-rainfall Gamma High faults in 24 hours")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_GAMMA_HIGH_REPEAT;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Repeated Non-Rainfall Gamma High Faults";
    }

    @Override
    public String description() {
        return "Detects recurring quick-recovery Gamma High faults outside rainfall washout windows and reports shift-hour clustering (e.g., adjacent NII x-ray).";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_GAMMA_HIGH_REPEAT;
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
        long nowSec = ctx.evaluatedAtEpochSec();
        long window24hStart = nowSec - 86_400L;
        long window7dStart = nowSec - (7L * 86_400L);
        int gh7dThr = ctx.paramInt(ruleId, "gammaHigh7dThreshold", 5, 1, 50);
        int gh24hThr = ctx.paramInt(ruleId, "gammaHigh24hThreshold", 3, 1, 30);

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

            int gh7d = 0;
            int gh24h = 0;
            int[] shiftCounts = new int[3]; // 00-07, 08-15, 16-23 UTC
            List<String> faultTimes = new ArrayList<>();

            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window7dStart || rainHours.contains(r.bucketHourEpochSec)) {
                    continue;
                }
                int cnt = r.gammaHighQuickRecoveryCount > 0 ? r.gammaHighQuickRecoveryCount : r.gammaHighCount;
                if (cnt <= 0) {
                    continue;
                }
                gh7d += cnt;
                if (r.bucketHourEpochSec >= window24hStart) {
                    gh24h += cnt;
                }
                int hourUtc = Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC).getHour();
                shiftCounts[hourUtc / 8] += cnt;
                faultTimes.add(SubsystemHealthModels.hourIso(r.bucketHourEpochSec));
            }

            if (gh7d >= gh7dThr || gh24h >= gh24hThr) {
                int maxShiftIdx = 0;
                for (int s = 1; s < 3; s++) {
                    if (shiftCounts[s] > shiftCounts[maxShiftIdx]) {
                        maxShiftIdx = s;
                    }
                }
                double clusterPct = gh7d > 0 ? (100.0 * shiftCounts[maxShiftIdx]) / gh7d : 0.0;
                String shiftWindow = switch (maxShiftIdx) {
                    case 0 -> "00:00-08:00 UTC";
                    case 1 -> "08:00-16:00 UTC";
                    default -> "16:00-24:00 UTC";
                };
                String observed = String.format(Locale.US,
                        "%d quick-recovery Gamma High faults in 7 days (%d in last 24h, excluding rainfall washout); %.0f%% clustered during %s.",
                        gh7d, gh24h, clusterPct, shiftWindow);
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("gh7d", gh7d);
                metrics.put("gh24h", gh24h);
                metrics.put("shiftClusterPct", SubsystemHealthModels.round1(clusterPct));
                metrics.put("peakShiftWindowUtc", shiftWindow);
                metrics.put("shiftDetail", String.format(Locale.US, "%.0f%% of Gamma High faults occurred during %s.", clusterPct, shiftWindow));
                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_GAMMA_HIGH_REPEAT,
                        Severity.ADVISORY,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        gh7d,
                        7,
                        Math.max(gh7d, gh24h * 2.0),
                        observed,
                        metrics,
                        ctx.buildGammaSparkline(series, 72),
                        BuiltInRuleHelpers.tailList(faultTimes, 10),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }
}
