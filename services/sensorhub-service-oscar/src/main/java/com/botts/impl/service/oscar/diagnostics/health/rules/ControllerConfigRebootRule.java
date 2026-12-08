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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Built-in Rule #19 ({@code DIAG-CONFIG-OR-REBOOT}): Controller Configuration Drift, Mask Drop
 * &amp; Isolated Reboot (unexpected isolated power cycle, setup parameter drift, SG2 detector
 * mask reduction, or controller midnight clock skew &gt;15m; filters out simultaneous &gt;=3-lane
 * site rollovers / planned restarts).
 */
public final class ControllerConfigRebootRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofInt(
                    "siteRolloverMinLanes", 3, 2, 50, "lanes",
                    "Simultaneous lanes resetting in the same UTC hour treated as site-wide midnight rollover or planned restart"),
            RuleParameterDescriptor.ofDouble(
                    "clockSkewMinutesThreshold", 15.0, 5.0, 120.0, "min",
                    "Controller midnight rollover clock skew threshold (minutes)"),
            RuleParameterDescriptor.ofInt(
                    "maintenanceReboots7dThreshold", 3, 2, 20, "reboots",
                    "Isolated lane reboots in 7d escalating severity to MAINTENANCE")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_CONFIG_OR_REBOOT;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Controller Configuration Drift, Mask Drop & Isolated Reboot";
    }

    @Override
    public String description() {
        return "Detects SG2 detector channel mask reductions, controller setup parameter edits, clock skew, and isolated mid-day power cycles while filtering simultaneous >=3-lane site rollovers.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_CONFIG_OR_REBOOT;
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
        int siteRolloverMinLanes = ctx.paramInt(ruleId, "siteRolloverMinLanes", 3, 2, 50);
        double clockSkewMinThr = ctx.paramDouble(ruleId, "clockSkewMinutesThreshold", 15.0, 5.0, 120.0);
        int maintReboots7dThr = ctx.paramInt(ruleId, "maintenanceReboots7dThreshold", 3, 2, 20);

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

            int reboots7d = 0;
            int filteredSiteRolloverHours = 0;
            int configChanges7d = 0;
            int maskDrops7d = 0;
            double maxClockSkewMin = 0.0;
            String latestMask = null;
            Set<String> summaries = new LinkedHashSet<>();
            List<String> eventTimes = new ArrayList<>();

            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window7dStart) {
                    continue;
                }
                boolean hourEvent = false;
                if (r.unexpectedPowerCycleCount > 0) {
                    int lanesResetThisHour = ctx.simultaneousRebootLaneCountAt(r.bucketHourEpochSec);
                    if (lanesResetThisHour < siteRolloverMinLanes) {
                        reboots7d += r.unexpectedPowerCycleCount;
                        hourEvent = true;
                    } else {
                        filteredSiteRolloverHours++;
                    }
                }
                if (r.setupConfigChangeCount > 0) {
                    configChanges7d += r.setupConfigChangeCount;
                    hourEvent = true;
                }
                if (r.detectorDisabledMaskChanged > 0) {
                    maskDrops7d += r.detectorDisabledMaskChanged;
                    hourEvent = true;
                }
                if (r.latestDetectorMask != null && !r.latestDetectorMask.isBlank()) {
                    latestMask = r.latestDetectorMask.trim();
                }
                if (r.setupChangeSummary != null && !r.setupChangeSummary.isBlank() && summaries.size() < 3) {
                    summaries.add(r.setupChangeSummary.trim());
                }
                if (r.controllerClockSkewMinutes != null && r.controllerClockSkewMinutes > clockSkewMinThr) {
                    if (r.controllerClockSkewMinutes > maxClockSkewMin) {
                        maxClockSkewMin = r.controllerClockSkewMinutes;
                    }
                    hourEvent = true;
                }
                if (hourEvent) {
                    eventTimes.add(SubsystemHealthModels.hourIso(r.bucketHourEpochSec));
                }
            }

            boolean hasReboots = reboots7d >= 1;
            boolean hasConfigChange = configChanges7d >= 1;
            boolean hasMaskDrop = maskDrops7d >= 1;
            boolean hasClockSkew = maxClockSkewMin > clockSkewMinThr;

            if (hasReboots || hasConfigChange || hasMaskDrop || hasClockSkew) {
                List<String> parts = new ArrayList<>();
                if (hasMaskDrop) {
                    String maskText = latestMask != null ? " (latest SG2 mask: " + latestMask + ")" : "";
                    parts.add(String.format(Locale.US, "%d detector channel mask reduction(s) in controller setup%s", maskDrops7d, maskText));
                }
                if (hasConfigChange) {
                    String detail = summaries.isEmpty() ? "" : " (" + String.join("; ", summaries) + ")";
                    parts.add(String.format(Locale.US, "%d controller setup parameter change(s) observed in 7d%s", configChanges7d, detail));
                }
                if (hasReboots) {
                    parts.add(String.format(Locale.US, "%d unexpected isolated controller power cycle(s) or occupancy counter reset(s) in 7d", reboots7d));
                }
                if (hasClockSkew) {
                    parts.add(String.format(Locale.US, "controller midnight rollover skewed by %.0f min from UTC midnight (>%.0f min)",
                            maxClockSkewMin, clockSkewMinThr));
                }

                Severity sev = (hasMaskDrop || reboots7d >= maintReboots7dThr) ? Severity.MAINTENANCE : Severity.ADVISORY;
                String observed = "Controller configuration/reboot telemetry event: " + String.join("; ", parts) + ".";
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("unexpectedPowerCycles", hasReboots);
                metrics.put("isolatedReboots7d", reboots7d);
                metrics.put("filteredSiteRolloverHours", filteredSiteRolloverHours);
                metrics.put("setupConfigChanged", hasConfigChange);
                metrics.put("setupChangeCount", configChanges7d);
                metrics.put("detectorMaskDisabled", hasMaskDrop);
                metrics.put("maskDropCount", maskDrops7d);
                metrics.put("clockSkew", hasClockSkew);
                if (latestMask != null) metrics.put("latestDetectorMask", latestMask);
                if (!summaries.isEmpty()) metrics.put("setupChangeSummary", String.join("; ", summaries));
                if (hasClockSkew) metrics.put("clockSkewMin", SubsystemHealthModels.round1(maxClockSkewMin));
                metrics.put("detail", observed);

                int occCount = reboots7d + configChanges7d + maskDrops7d + (hasClockSkew ? 1 : 0);
                double rateMetric = Math.max(Math.max(reboots7d, configChanges7d + maskDrops7d * 2.0), maxClockSkewMin / Math.max(1.0, clockSkewMinThr));

                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_CONFIG_OR_REBOOT,
                        sev,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        Math.max(1, occCount),
                        7,
                        SubsystemHealthModels.round2(rateMetric),
                        observed,
                        metrics,
                        null,
                        BuiltInRuleHelpers.tailList(eventTimes, 8),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }
}
