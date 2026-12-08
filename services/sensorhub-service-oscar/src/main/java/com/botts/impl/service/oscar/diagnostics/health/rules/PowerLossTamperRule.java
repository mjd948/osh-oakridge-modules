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
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DisconnectEvent;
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
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Built-in Rule #12 ({@code DIAG-POWER-LOSS-TAMPER}): Site AC Power Loss &amp; Portal Backup
 * Battery Survival (&gt;=2 lanes within &lt;=30s or tamper &gt;=1h followed 5-9h later by comm
 * loss, plus measured backup-battery runtime &lt;120m during AC outage).
 */
public final class PowerLossTamperRule implements SubsystemAssessmentRule {

    private static final long SIMULTANEOUS_TAMPER_WINDOW_MS = 30_000L;
    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofInt(
                    "minSimultaneousLanes", 2, 2, 20, "lanes",
                    "Minimum lanes firing tamper within 30s to classify site AC power interruption"),
            RuleParameterDescriptor.ofDouble(
                    "shortBatterySurvivalThresholdMin", 120.0, 15.0, 360.0, "min",
                    "Backup battery survival duration threshold (minutes) below which aging battery capacity is flagged")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_POWER_LOSS_TAMPER;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Site AC Power Loss & Portal Backup Battery Survival";
    }

    @Override
    public String description() {
        return "Correlates multi-lane simultaneous tamper onset (<=30s), 5-9h backup depletion signatures, and <120m early backup battery collapse.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_POWER_LOSS_TAMPER;
    }

    @Override
    public List<String> supportedFamilies() {
        return SUPPORTED_FAMILIES;
    }

    @Override
    public boolean supports(EquipmentProfile profile) {
        return true;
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
        int minSimultaneousLanes = ctx.paramInt(ruleId, "minSimultaneousLanes", 2, 2, 20);
        double shortBatterySurvivalThresholdMin = ctx.paramDouble(ruleId, "shortBatterySurvivalThresholdMin", 120.0, 15.0, 360.0);
        TriggeredAssessment res = evaluateInternal(
                ctx.laneRollupsByUid(),
                ctx.tamperEvents(),
                ctx.disconnectEvents(),
                window7dStart,
                minSimultaneousLanes,
                shortBatterySurvivalThresholdMin,
                ruleId,
                ruleVersion,
                new HashSet<>()
        );
        return res != null ? List.of(res) : List.of();
    }

    public static TriggeredAssessment evaluateInternal(
            Map<String, List<LaneHourRollup>> safeLanes,
            List<TamperEvent> tamperEvents,
            List<DisconnectEvent> disconnectEvents,
            long window7dStart,
            int minSimultaneousLanes,
            double shortBatterySurvivalThresholdMin,
            String ruleId,
            String ruleVersion,
            Set<String> powerLossLanesOut
    ) {
        // (a) Simultaneous multi-lane tamper onset within <=30s
        List<TamperEvent> recentTampers = new ArrayList<>();
        for (TamperEvent te : tamperEvents) {
            if ((te.epochMillis() / 1000L) >= window7dStart) {
                recentTampers.add(te);
            }
        }
        recentTampers.sort(Comparator.comparingLong(TamperEvent::epochMillis));

        int maxSimulLanes = 0;
        long bestClusterMs = 0L;
        Set<String> bestClusterLaneLabels = new LinkedHashSet<>();
        Set<String> bestClusterLaneUids = new LinkedHashSet<>();
        for (int i = 0; i < recentTampers.size(); i++) {
            long startMs = recentTampers.get(i).epochMillis();
            Set<String> uids = new LinkedHashSet<>();
            Set<String> labels = new LinkedHashSet<>();
            for (int j = i; j < recentTampers.size(); j++) {
                if (recentTampers.get(j).epochMillis() - startMs > SIMULTANEOUS_TAMPER_WINDOW_MS) {
                    break;
                }
                uids.add(recentTampers.get(j).laneUid());
                labels.add(BuiltInRuleHelpers.safeLabel(recentTampers.get(j).laneLabel(), recentTampers.get(j).laneUid()));
            }
            if (uids.size() >= minSimultaneousLanes && uids.size() >= maxSimulLanes) {
                maxSimulLanes = uids.size();
                bestClusterMs = startMs;
                bestClusterLaneUids = uids;
                bestClusterLaneLabels = labels;
            }
        }

        // (b) Sustained tamper (>=1h) followed 5-9h later by RPM comm loss (LD-260 ~8h backup battery depletion)
        //     AND measured short backup survival (<shortBatterySurvivalThresholdMin) from tamper/AC-loss onset to RPM comm loss
        List<String> batteryDepletionLanes = new ArrayList<>();
        String batteryDepletionSampleTime = null;
        Map<String, Double> shortSurvivalMinByLaneLabel = new LinkedHashMap<>();
        double minObservedSurvivalMin = Double.POSITIVE_INFINITY;
        long shortSurvivalMs = Math.round(shortBatterySurvivalThresholdMin * 60_000.0);

        if (maxSimulLanes >= minSimultaneousLanes && disconnectEvents != null) {
            for (DisconnectEvent disc : disconnectEvents) {
                if (disc == null || !bestClusterLaneUids.contains(disc.laneUid())) {
                    continue;
                }
                long deltaMs = disc.epochMillis() - bestClusterMs;
                if (deltaMs > 0L && deltaMs < shortSurvivalMs) {
                    double elapsedMin = deltaMs / 60_000.0;
                    String lbl = BuiltInRuleHelpers.safeLabel(disc.laneLabel(), disc.laneUid());
                    shortSurvivalMinByLaneLabel.merge(lbl, elapsedMin, Math::min);
                    if (elapsedMin < minObservedSurvivalMin) {
                        minObservedSurvivalMin = elapsedMin;
                    }
                    powerLossLanesOut.add(disc.laneUid());
                }
            }
        }

        for (Map.Entry<String, List<LaneHourRollup>> entry : safeLanes.entrySet()) {
            String laneUid = entry.getKey();
            List<LaneHourRollup> series = entry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            for (int i = 0; i < series.size(); i++) {
                LaneHourRollup r = series.get(i);
                if (r.bucketHourEpochSec < window7dStart) {
                    continue;
                }
                if (r.tamperToOfflineMinutes != null && r.tamperToOfflineMinutes > 0.0
                        && r.tamperToOfflineMinutes < shortBatterySurvivalThresholdMin
                        && (maxSimulLanes >= minSimultaneousLanes || r.tamperActiveSeconds >= 600)) {
                    String lbl = BuiltInRuleHelpers.safeLabel(r.laneLabel, laneUid);
                    shortSurvivalMinByLaneLabel.merge(lbl, r.tamperToOfflineMinutes, Math::min);
                    if (r.tamperToOfflineMinutes < minObservedSurvivalMin) {
                        minObservedSurvivalMin = r.tamperToOfflineMinutes;
                    }
                    powerLossLanesOut.add(laneUid);
                }
                if (r.tamperActiveSeconds >= 3600) {
                    long onsetSec = r.bucketHourEpochSec;
                    long minLossSec = onsetSec + (5L * 3600L);
                    long maxLossSec = onsetSec + (9L * 3600L);
                    for (int j = i + 1; j < series.size(); j++) {
                        LaneHourRollup later = series.get(j);
                        if (later.bucketHourEpochSec > maxLossSec) {
                            break;
                        }
                        if (later.bucketHourEpochSec >= minLossSec
                                && (later.rpmOfflineSeconds >= 300 || later.rpmDisconnectCount > 0)) {
                            powerLossLanesOut.add(laneUid);
                            batteryDepletionLanes.add(BuiltInRuleHelpers.safeLabel(later.laneLabel, laneUid));
                            batteryDepletionSampleTime = SubsystemHealthModels.hourIso(later.bucketHourEpochSec);
                            break;
                        }
                    }
                    if (batteryDepletionLanes.contains(BuiltInRuleHelpers.safeLabel(r.laneLabel, laneUid))) {
                        break;
                    }
                }
            }
        }

        boolean shortBatteryRuntime = !shortSurvivalMinByLaneLabel.isEmpty();
        if (maxSimulLanes >= minSimultaneousLanes || !batteryDepletionLanes.isEmpty() || shortBatteryRuntime) {
            powerLossLanesOut.addAll(bestClusterLaneUids);
            String family = BuiltInRuleHelpers.dominantPortalFamily(safeLanes);
            StringBuilder observed = new StringBuilder();
            List<String> times = new ArrayList<>();
            if (maxSimulLanes >= minSimultaneousLanes && !batteryDepletionLanes.isEmpty()) {
                observed.append(String.format(Locale.US,
                        "Simultaneous tamper onset across %d lanes (%s) within <=30s AND sustained tamper followed 5-9h later by RPM comm loss on %s (consistent with AC power loss and ~8h backup battery depletion).",
                        maxSimulLanes, String.join(", ", bestClusterLaneLabels), String.join(", ", batteryDepletionLanes)));
                times.add(Instant.ofEpochMilli(bestClusterMs).toString());
                if (batteryDepletionSampleTime != null) times.add(batteryDepletionSampleTime);
            } else if (maxSimulLanes >= minSimultaneousLanes) {
                observed.append(String.format(Locale.US,
                        "Simultaneous cabinet/power tamper onset across %d lanes (%s) within <=30s — probable site AC power interruption.",
                        maxSimulLanes, String.join(", ", bestClusterLaneLabels)));
                times.add(Instant.ofEpochMilli(bestClusterMs).toString());
            } else if (!batteryDepletionLanes.isEmpty()) {
                observed.append(String.format(Locale.US,
                        "Sustained tamper (>=1h) followed 5-9h later by RPM communications loss on %s — consistent with AC power loss and portal backup battery depletion.",
                        String.join(", ", batteryDepletionLanes)));
                if (batteryDepletionSampleTime != null) times.add(batteryDepletionSampleTime);
            } else {
                observed.append("Sustained tamper followed rapidly by RPM communications loss — consistent with AC power interruption and depleted backup battery.");
            }

            if (shortBatteryRuntime) {
                List<String> survivalDescriptions = new ArrayList<>();
                for (Map.Entry<String, Double> e : shortSurvivalMinByLaneLabel.entrySet()) {
                    survivalDescriptions.add(String.format(Locale.US, "%s (~%.0f min)", e.getKey(), e.getValue()));
                }
                observed.append(String.format(Locale.US,
                        " Measured backup survival before RPM communications loss was %.0f min (<%.0f min vs. nominal ~6-8h runtime) on %s — possible aging backup battery capacity requiring verification.",
                        minObservedSurvivalMin, shortBatterySurvivalThresholdMin, String.join(", ", survivalDescriptions)));
            }

            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("simultaneousTamperLanes", maxSimulLanes);
            metrics.put("batteryDepletionLanes", batteryDepletionLanes.size());
            metrics.put("shortBatteryRuntime", shortBatteryRuntime);
            if (shortBatteryRuntime && Double.isFinite(minObservedSurvivalMin)) {
                metrics.put("tamperToOfflineMinutes", SubsystemHealthModels.round1(minObservedSurvivalMin));
            }
            if (!bestClusterLaneLabels.isEmpty()) {
                metrics.put("simultaneousTamperLaneLabels", String.join(", ", bestClusterLaneLabels));
            }
            if (!batteryDepletionLanes.isEmpty()) {
                metrics.put("batteryDepletionLaneLabels", String.join(", ", batteryDepletionLanes));
            }

            return new TriggeredAssessment(
                    DtcCode.DIAG_POWER_LOSS_TAMPER,
                    Severity.CRITICAL,
                    "site:power",
                    "Site AC Power / Portal Backup",
                    null,
                    family,
                    null,
                    Math.max(Math.max(maxSimulLanes, batteryDepletionLanes.size()), shortSurvivalMinByLaneLabel.size()),
                    7,
                    Math.max(Math.max(maxSimulLanes, batteryDepletionLanes.size()), shortSurvivalMinByLaneLabel.size()),
                    observed.toString(),
                    metrics,
                    null,
                    times,
                    ruleId,
                    ruleVersion,
                    null
            );
        }
        return null;
    }
}
