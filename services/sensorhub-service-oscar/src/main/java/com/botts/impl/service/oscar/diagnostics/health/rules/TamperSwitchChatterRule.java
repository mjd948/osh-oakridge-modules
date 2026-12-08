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
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.TamperEvent;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Built-in Rule #11 ({@code DIAG-TAMPER-FLAP}): Cabinet Tamper Switch Chatter
 * (single-lane &gt;=5 transitions/24h, median dwell &lt;30s, suppressed during site AC outages).
 */
public final class TamperSwitchChatterRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofInt(
                    "minTransitions24h", 5, 2, 100, "transitions",
                    "Minimum single-lane tamper transitions in 24 hours"),
            RuleParameterDescriptor.ofDouble(
                    "maxMedianDwellSec", 30.0, 1.0, 300.0, "s",
                    "Maximum median dwell duration (seconds) distinguishing switch chatter from cabinet service")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_TAMPER_FLAP;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Cabinet Tamper Switch Chatter";
    }

    @Override
    public String description() {
        return "Identifies single-lane rapid tamper switch chatter (>=5 transitions/24h with median dwell <30s), suppressed during site AC outages.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_TAMPER_FLAP;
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
        int minTransitions = ctx.paramInt(ruleId, "minTransitions24h", 5, 2, 100);
        double maxMedianDwellSec = ctx.paramDouble(ruleId, "maxMedianDwellSec", 30.0, 1.0, 300.0);
        Set<String> powerLossTamperLanes = ctx.powerLossTamperLanes();
        List<TamperEvent> tamperEvents = ctx.tamperEvents();

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> laneEntry : ctx.laneRollupsByUid().entrySet()) {
            String laneUid = laneEntry.getKey();
            List<LaneHourRollup> series = laneEntry.getValue();
            if (series == null || series.isEmpty() || powerLossTamperLanes.contains(laneUid)) {
                continue;
            }
            LaneHourRollup latest = series.get(series.size() - 1);
            String laneLabel = BuiltInRuleHelpers.resolveLaneLabel(series, laneUid);
            String family = BuiltInRuleHelpers.safeFamily(latest.equipmentFamily);
            String driverModel = latest.driverModel;
            String opView = latest.operationalView;

            int transitions = 0;
            List<Double> dwells = new ArrayList<>();
            List<String> times = new ArrayList<>();

            for (TamperEvent te : tamperEvents) {
                if (laneUid.equals(te.laneUid()) && (te.epochMillis() / 1000L) >= window24hStart) {
                    dwells.add((double) Math.max(0L, te.dwellSeconds()));
                    times.add(Instant.ofEpochMilli(te.epochMillis()).toString());
                }
            }
            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec >= window24hStart && r.tamperTransitionCount > 0) {
                    transitions += r.tamperTransitionCount;
                    if (dwells.isEmpty()) {
                        if (r.tamperMedianDwellSec != null) {
                            dwells.add(r.tamperMedianDwellSec);
                        } else {
                            dwells.add((double) r.tamperActiveSeconds / (double) r.tamperTransitionCount);
                        }
                    }
                    if (times.isEmpty()) {
                        times.add(SubsystemHealthModels.hourIso(r.bucketHourEpochSec));
                    }
                }
            }
            transitions = Math.max(transitions, dwells.size());
            if (transitions >= minTransitions) {
                double medianDwell = PeerBaselineNormalizer.median(dwells);
                if (medianDwell < maxMedianDwellSec) {
                    String observed = String.format(Locale.US,
                            "Single-lane tamper switch fired %d transitions in 24h with median active dwell %.1fs (<%.0fs).",
                            transitions, medianDwell, maxMedianDwellSec);
                    out.add(new TriggeredAssessment(
                            DtcCode.DIAG_TAMPER_FLAP,
                            Severity.ADVISORY,
                            laneUid,
                            laneLabel,
                            opView,
                            family,
                            driverModel,
                            transitions,
                            1,
                            transitions,
                            observed,
                            Map.of("transitions24h", transitions, "medianDwellSec", SubsystemHealthModels.round1(medianDwell)),
                            null,
                            BuiltInRuleHelpers.tailList(times, 10),
                            ruleId,
                            ruleVersion,
                            null
                    ));
                }
            }
        }
        return out;
    }
}
