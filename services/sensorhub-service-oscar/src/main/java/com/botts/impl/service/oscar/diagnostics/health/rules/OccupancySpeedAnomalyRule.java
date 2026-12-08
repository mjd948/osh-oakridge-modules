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
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext.OccSpeedPeerStats;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Built-in Rule #13 ({@code DIAG-OCC-SPEED-ANOMALY}): Occupancy, Speed Sensor &amp; Alarm Rate
 * Anomaly (dead occupancy sensor, stuck every-occupancy alarming, ghost &lt;1s triggers, missing
 * speed sensors, excessive modal speed, and peer-normalized high gamma alarm rates).
 */
public final class OccupancySpeedAnomalyRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofDouble(
                    "modalSpeedThresholdKph", 16.0, 5.0, 60.0, "kph",
                    "Modal transit speed threshold above which MDQ sensitivity degradation is flagged"),
            RuleParameterDescriptor.ofDouble(
                    "gammaAlarmRateThresholdPct", 3.0, 0.5, 25.0, "%",
                    "Baseline 7-day gamma alarm rate threshold before peer NORM scaling"),
            RuleParameterDescriptor.ofInt(
                    "ghostOccupancy24hThreshold", 20, 5, 200, "occupancies",
                    "Minimum <1s ghost occupancies in 24h"),
            RuleParameterDescriptor.ofDouble(
                    "missingSpeedRatioThreshold", 0.40, 0.10, 0.95, "ratio",
                    "Fraction of occupancies missing speed readings over 7d"),
            RuleParameterDescriptor.ofDouble(
                    "stuckAlarmRatio24h", 0.85, 0.50, 1.00, "ratio",
                    "24h fraction of occupancies alarming triggering stuck-alarming maintenance review")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_OCC_SPEED_ANOMALY;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Occupancy, Speed Sensor & Alarm Rate Anomaly";
    }

    @Override
    public String description() {
        return "Detects dead occupancy sensors (0 occ/48h vs active peers), stuck every-occupancy alarming, ghost <1s triggers, missing speed sensors, excessive modal speed, and peer-normalized high gamma alarm rates.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_OCC_SPEED_ANOMALY;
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
        long window48hStart = nowSec - (48L * 3600L);
        long window7dStart = nowSec - (7L * 86_400L);

        double modalSpeedThrKph = ctx.paramDouble(
                ruleId, "modalSpeedThresholdKph", ctx.config().effectiveModalSpeedThresholdKph(), 5.0, 60.0);
        double baseGammaAlarmThrPct = ctx.paramDouble(
                ruleId, "gammaAlarmRateThresholdPct", ctx.config().effectiveGammaAlarmRateThresholdPct(), 0.5, 25.0);
        int ghost24hThr = ctx.paramInt(ruleId, "ghostOccupancy24hThreshold", 20, 5, 200);
        double missingSpeedRatioThr = ctx.paramDouble(ruleId, "missingSpeedRatioThreshold", 0.40, 0.10, 0.95);
        double stuckAlarmRatio24hThr = ctx.paramDouble(ruleId, "stuckAlarmRatio24h", 0.85, 0.50, 1.00);

        Map<String, Double> laneDailyOcc48h = ctx.laneDailyOcc48h();
        OccSpeedPeerStats occSpeedPeer = ctx.occSpeedPeerStats();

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

            int ghost24h = 0;
            int priorGhostDays = 0;
            int priorGhostTotal = 0;
            int occ7d = 0;
            int occ48h = 0;
            int occ24h = 0;
            int alarmedOcc24h = 0;
            int onlineHours48h = 0;
            int offlineSec48h = 0;
            long minOnlineHour48h = Long.MAX_VALUE;
            long maxOnlineHour48h = Long.MIN_VALUE;
            int gammaAlarms7d = 0;
            int speedMissing7d = 0;
            int speedSamples7d = 0;
            boolean laneEverHadValidSpeed = false;
            Map<Integer, Integer> speedModeHistogram = new HashMap<>();

            Set<LocalDate> priorDates = new HashSet<>();
            for (LaneHourRollup r : series) {
                if (r.speedSampleCount > 0) {
                    laneEverHadValidSpeed = true;
                }
                if (r.bucketHourEpochSec < window7dStart) {
                    continue;
                }
                occ7d += Math.max(0, r.occupancyCount);
                gammaAlarms7d += Math.max(0, r.gammaAlarmCount);
                speedMissing7d += Math.max(0, r.speedMissingOrZero);
                speedSamples7d += Math.max(0, r.speedSampleCount);
                if (r.speedModeKph != null && r.speedModeKph > 0.0 && r.speedModeKph <= 100.0 && r.speedSampleCount > 0) {
                    int bin = (int) Math.round(r.speedModeKph);
                    speedModeHistogram.merge(bin, r.speedSampleCount, Integer::sum);
                }
                if (r.bucketHourEpochSec >= window48hStart) {
                    occ48h += Math.max(0, r.occupancyCount);
                    offlineSec48h += Math.max(0, r.rpmOfflineSeconds);
                    if (r.gammaSampleCount > 0L || r.neutronSampleCount > 0L) {
                        onlineHours48h++;
                        if (r.bucketHourEpochSec < minOnlineHour48h) minOnlineHour48h = r.bucketHourEpochSec;
                        if (r.bucketHourEpochSec > maxOnlineHour48h) maxOnlineHour48h = r.bucketHourEpochSec;
                    }
                }
                if (r.bucketHourEpochSec >= window24hStart) {
                    ghost24h += Math.max(0, r.ghostOccupancyLt1s);
                    occ24h += Math.max(0, r.occupancyCount);
                    int hourAlarmed = Math.max(
                            Math.max(r.gammaAlarmCount, r.neutronAlarmCount),
                            r.gammaAlarmCount + r.neutronAlarmCount - Math.max(0, r.gammaAndNeutronAlarmCount));
                    alarmedOcc24h += Math.min(Math.max(0, r.occupancyCount), Math.max(0, hourAlarmed));
                } else {
                    priorGhostTotal += Math.max(0, r.ghostOccupancyLt1s);
                    priorDates.add(Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC).toLocalDate());
                }
            }
            priorGhostDays = priorDates.size();
            double baselineDailyGhost = priorGhostDays > 0 ? (double) priorGhostTotal / priorGhostDays : 0.0;

            boolean ghostAnomaly = ghost24h >= ghost24hThr && (baselineDailyGhost < 5.0 || ghost24h >= baselineDailyGhost * 3.0);
            double missingRatio = occ7d > 0 ? (double) speedMissing7d / (double) occ7d : 0.0;
            boolean speedExpectedOnLane = occSpeedPeer == null || occSpeedPeer.totalLanes() < 4
                    || laneEverHadValidSpeed
                    || (occSpeedPeer.lanesWithAnyValidSpeed() * 2 >= occSpeedPeer.totalLanes());
            boolean missingSpeed = speedExpectedOnLane && occ7d >= 20 && missingRatio >= missingSpeedRatioThr;

            Double overallModalSpeed = null;
            int bestFreq = 0;
            for (Map.Entry<Integer, Integer> e : speedModeHistogram.entrySet()) {
                if (e.getValue() > bestFreq) {
                    bestFreq = e.getValue();
                    overallModalSpeed = e.getKey().doubleValue();
                }
            }
            boolean highModalSpeed = speedSamples7d >= 20
                    && overallModalSpeed != null
                    && overallModalSpeed > modalSpeedThrKph;

            double gammaAlarmRatePct = occ7d > 0 ? (100.0 * gammaAlarms7d) / (double) occ7d : 0.0;
            Double peerMedAlarmRatePct = occSpeedPeer != null ? occSpeedPeer.peerMedianGammaAlarmRatePct() : null;
            double effectiveGammaAlarmThrPct = peerMedAlarmRatePct != null
                    ? Math.min(25.0, Math.max(baseGammaAlarmThrPct, peerMedAlarmRatePct * 2.2))
                    : baseGammaAlarmThrPct;
            boolean highGammaAlarmRate = occ7d >= 50 && gammaAlarmRatePct > effectiveGammaAlarmThrPct;

            double siblingActiveSum = 0.0;
            int siblingActiveCount = 0;
            if (laneDailyOcc48h != null) {
                for (Map.Entry<String, Double> e : laneDailyOcc48h.entrySet()) {
                    if (!laneUid.equals(e.getKey()) && e.getValue() != null && e.getValue() > 0.0) {
                        siblingActiveSum += e.getValue();
                        siblingActiveCount++;
                    }
                }
            }
            double siblingActiveAvgDaily = siblingActiveCount > 0 ? (siblingActiveSum / siblingActiveCount) : 0.0;
            double offlinePct48h = onlineHours48h > 0 ? (100.0 * offlineSec48h) / (onlineHours48h * 3600.0) : 100.0;
            boolean covers48hSpan = onlineHours48h >= 40 && maxOnlineHour48h > minOnlineHour48h
                    && (maxOnlineHour48h - minOnlineHour48h) >= (44L * 3600L);
            boolean deadOccupancySensor = covers48hSpan && offlinePct48h < 5.0 && occ48h == 0
                    && siblingActiveCount >= 1 && siblingActiveAvgDaily >= 10.0;

            double alarmRatio24h = occ24h > 0 ? (double) alarmedOcc24h / (double) occ24h : 0.0;
            boolean stuckEveryOccAlarming = occ24h >= 5 && alarmRatio24h >= stuckAlarmRatio24hThr;

            if (ghostAnomaly || missingSpeed || highModalSpeed || highGammaAlarmRate || deadOccupancySensor || stuckEveryOccAlarming) {
                List<String> parts = new ArrayList<>();
                double metric = 0.0;
                if (deadOccupancySensor) {
                    parts.add(String.format(Locale.US,
                            "Lane is online with normal background (%.1f%% offline) but recorded 0 occupancies over 48+ hours while peer active lane(s) averaged %.1f occupancies/day — occupancy sensor may be obstructed, misaligned, or unresponsive",
                            offlinePct48h, siblingActiveAvgDaily));
                    metric = Math.max(metric, siblingActiveAvgDaily);
                }
                if (stuckEveryOccAlarming) {
                    parts.add(String.format(Locale.US,
                            "Alarming on nearly every occupancy (%d of %d, %.0f%% in 24h) — verify no radioactive source is parked nearby and review recent baseline/threshold stability before servicing",
                            alarmedOcc24h, occ24h, alarmRatio24h * 100.0));
                    metric = Math.max(metric, alarmRatio24h * 100.0);
                }
                if (ghostAnomaly) {
                    parts.add(String.format(Locale.US, "%d ghost (<1s) occupancies in 24h (baseline %.1f/d)", ghost24h, baselineDailyGhost));
                    metric = Math.max(metric, ghost24h);
                }
                if (missingSpeed) {
                    parts.add(String.format(Locale.US, "speed missing (<none>) on %.0f%% of %d occupancies", missingRatio * 100.0, occ7d));
                    metric = Math.max(metric, missingRatio * 100.0);
                }
                if (highModalSpeed) {
                    parts.add(String.format(Locale.US, "modal transit speed %.0f kph exceeds %.0f kph (target 8 kph; >100 kph artifacts excluded)",
                            overallModalSpeed, modalSpeedThrKph));
                    metric = Math.max(metric, overallModalSpeed);
                }
                if (highGammaAlarmRate && !stuckEveryOccAlarming) {
                    if (peerMedAlarmRatePct != null && effectiveGammaAlarmThrPct > baseGammaAlarmThrPct) {
                        parts.add(String.format(Locale.US, "gamma alarm rate %.1f%% exceeds %.1f%% (site peer median %.1f%%) across %d occupancies",
                                gammaAlarmRatePct, effectiveGammaAlarmThrPct, peerMedAlarmRatePct, occ7d));
                    } else {
                        parts.add(String.format(Locale.US, "gamma alarm rate %.1f%% exceeds %.1f%% across %d occupancies",
                                gammaAlarmRatePct, effectiveGammaAlarmThrPct, occ7d));
                    }
                    metric = Math.max(metric, gammaAlarmRatePct);
                }

                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("ghostOccupancy", ghostAnomaly);
                metrics.put("missingSpeed", missingSpeed);
                metrics.put("highModalSpeed", highModalSpeed);
                metrics.put("highGammaAlarmRate", highGammaAlarmRate);
                metrics.put("deadOccupancySensor", deadOccupancySensor);
                metrics.put("stuckEveryOccAlarming", stuckEveryOccAlarming);
                metrics.put("ghostCount24h", ghost24h);
                metrics.put("missingSpeedPct", SubsystemHealthModels.round1(missingRatio * 100.0));
                if (overallModalSpeed != null) metrics.put("modalSpeedKph", SubsystemHealthModels.round1(overallModalSpeed));
                metrics.put("gammaAlarmRatePct", SubsystemHealthModels.round2(gammaAlarmRatePct));
                metrics.put("alarmRate24hPct", SubsystemHealthModels.round1(alarmRatio24h * 100.0));
                metrics.put("occCount24h", occ24h);
                metrics.put("occCount7d", occ7d);
                metrics.put("alarmedOcc24h", alarmedOcc24h);
                if (deadOccupancySensor) {
                    metrics.put("offlinePct48h", SubsystemHealthModels.round1(offlinePct48h));
                    metrics.put("siblingActiveAvgDaily", SubsystemHealthModels.round1(siblingActiveAvgDaily));
                }
                if (ghostAnomaly) {
                    metrics.put("baselineDailyGhost", SubsystemHealthModels.round1(baselineDailyGhost));
                }

                Severity sev = stuckEveryOccAlarming ? Severity.MAINTENANCE : Severity.ADVISORY;
                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_OCC_SPEED_ANOMALY,
                        sev,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        Math.max(1, parts.size()),
                        7,
                        SubsystemHealthModels.round2(metric),
                        "Occupancy/speed telemetry anomaly: " + String.join("; ", parts) + ".",
                        metrics,
                        null,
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
