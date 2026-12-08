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

import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector.UpsStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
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
 * Built-in Rule #18 ({@code DIAG-UPS-POWER-QUALITY}): Host UPS Power Quality &amp; Battery
 * Runtime Decay.
 */
public final class UpsPowerQualityRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("UPS_POWER", "HOST_SERVER", "*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofInt(
                    "brownouts30dThreshold", 5, 1, 100, "events",
                    "UPS input voltage brownouts (<105V) in 30 days"),
            RuleParameterDescriptor.ofInt(
                    "outages7dThreshold", 3, 1, 50, "events",
                    "UPS on-battery transfers in 7 days"),
            RuleParameterDescriptor.ofDouble(
                    "runtimeDecay30dThresholdPct", 30.0, 10.0, 80.0, "%",
                    "UPS full-charge runtime decay percentage over 30 days")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_UPS_POWER_QUALITY;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Host UPS Power Quality & Battery Runtime Decay";
    }

    @Override
    public String description() {
        return "Evaluates UPS replace-battery flags, input voltage brownout bursts, repeated on-battery transfers, and 30-day full-charge runtime degradation.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_UPS_POWER_QUALITY;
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
        long nowSec = ctx.evaluatedAtEpochSec();
        long window7dStart = nowSec - (7L * 86_400L);
        long window30dStart = nowSec - (30L * 86_400L);
        List<HostHourRollup> hostRollups = ctx.hostRollups();
        UpsStatus upsSnapshot = ctx.upsSnapshot();

        int brownouts30dThr = ctx.paramInt(ruleId, "brownouts30dThreshold", 5, 1, 100);
        int outages7dThr = ctx.paramInt(ruleId, "outages7dThreshold", 3, 1, 50);
        double runtimeDecayThrPct = ctx.paramDouble(ruleId, "runtimeDecay30dThresholdPct", 30.0, 10.0, 80.0);

        int brownouts30d = 0;
        int outages7d = 0;
        int outages30d = 0;
        boolean replaceBatt = upsSnapshot != null && upsSnapshot.configured() && upsSnapshot.replaceBattery();
        Double firstFullRtMin = null;
        Double latestFullRtMin = (upsSnapshot != null && upsSnapshot.configured()
                && upsSnapshot.batteryChargePct() != null && upsSnapshot.batteryChargePct() >= 95.0
                && upsSnapshot.batteryRuntimeSeconds() != null)
                ? upsSnapshot.batteryRuntimeSeconds() / 60.0
                : null;

        for (HostHourRollup r : hostRollups) {
            if (r.bucketHourEpochSec < window30dStart) {
                continue;
            }
            brownouts30d += Math.max(0, r.upsBrownoutCount);
            outages30d += Math.max(0, r.upsOnBatteryEvents);
            if (r.bucketHourEpochSec >= window7dStart) {
                outages7d += Math.max(0, r.upsOnBatteryEvents);
            }
            if (r.upsReplaceBattery) {
                replaceBatt = true;
            }
            if (r.upsFullChargeRuntimeMin != null && r.upsFullChargeRuntimeMin > 0.0) {
                if (firstFullRtMin == null) {
                    firstFullRtMin = r.upsFullChargeRuntimeMin;
                }
                latestFullRtMin = r.upsFullChargeRuntimeMin;
            }
        }

        double runtimeDecayPct = 0.0;
        if (firstFullRtMin != null && latestFullRtMin != null && firstFullRtMin > 0.0) {
            runtimeDecayPct = ((firstFullRtMin - latestFullRtMin) / firstFullRtMin) * 100.0;
        }
        boolean brownouts = brownouts30d >= brownouts30dThr;
        boolean outageBursts = outages7d >= outages7dThr || outages30d >= 5;
        boolean runtimeDecay = runtimeDecayPct >= runtimeDecayThrPct;

        if (replaceBatt || brownouts || outageBursts || runtimeDecay) {
            List<String> parts = new ArrayList<>();
            if (replaceBatt) parts.add("UPS controller reports Replace Battery fault");
            if (brownouts) parts.add(String.format(Locale.US, "%d brownout events in 30d", brownouts30d));
            if (outageBursts) parts.add(String.format(Locale.US, "%d on-battery transfers in 7d (%d in 30d)", outages7d, outages30d));
            if (runtimeDecay) {
                parts.add(String.format(Locale.US, "full-charge runtime decayed %.1f%% (%.1fm -> %.1fm)",
                        runtimeDecayPct, firstFullRtMin, latestFullRtMin));
            }
            Severity sev = (replaceBatt || runtimeDecayPct >= 50.0) ? Severity.CRITICAL : Severity.MAINTENANCE;
            String observed = "UPS power quality / battery health issue: " + String.join("; ", parts) + ".";
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("replaceBattery", replaceBatt);
            metrics.put("brownoutBurst", brownouts);
            metrics.put("brownouts", brownouts);
            metrics.put("brownouts30d", brownouts30d);
            metrics.put("outageBurst", outageBursts);
            metrics.put("outageBursts", outageBursts);
            metrics.put("outages7d", outages7d);
            metrics.put("outages30d", outages30d);
            metrics.put("runtimeDecay", runtimeDecay);
            metrics.put("upsRuntimeDecayPct", SubsystemHealthModels.round1(Math.max(0.0, runtimeDecayPct)));
            if (firstFullRtMin != null) metrics.put("upsInitialRuntimeMin", SubsystemHealthModels.round1(firstFullRtMin));
            if (latestFullRtMin != null) metrics.put("upsLatestRuntimeMin", SubsystemHealthModels.round1(latestFullRtMin));
            metrics.put("detail", observed);

            return List.of(new TriggeredAssessment(
                    DtcCode.DIAG_UPS_POWER_QUALITY,
                    sev,
                    "host:ups",
                    "Host UPS Power Protection",
                    null,
                    "UPS_POWER",
                    upsSnapshot != null ? upsSnapshot.model() : null,
                    Math.max(1, brownouts30d + outages30d + (replaceBatt ? 1 : 0)),
                    30,
                    Math.max(runtimeDecayPct, Math.max(brownouts30d, outages30d)),
                    observed,
                    metrics,
                    null,
                    List.of(),
                    ruleId,
                    ruleVersion,
                    null
            ));
        }
        return List.of();
    }
}
