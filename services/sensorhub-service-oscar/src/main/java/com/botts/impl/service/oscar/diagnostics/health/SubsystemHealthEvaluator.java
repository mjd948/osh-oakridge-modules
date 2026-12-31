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

package com.botts.impl.service.oscar.diagnostics.health;

import com.botts.impl.service.oscar.diagnostics.GatewayTlsCertInspector.GatewayTlsStatus;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector.UpsStatus;
import com.botts.impl.service.oscar.diagnostics.health.HostHealthStatusInspector.HostHealthStatus;
import com.botts.impl.service.oscar.diagnostics.health.PeerBaselineNormalizer.PeerBaselineResult;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AckMetadata;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.CorrelatedOutageGroup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticDomain;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DisconnectEvent;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DrilldownLinks;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.FleetMatrix;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.FleetMatrixRow;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneMonthSeasonalSummary;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileUnitSummary;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.SubsystemType;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.TamperEvent;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.WeatherNotice;
import com.botts.impl.service.oscar.diagnostics.health.advisor.AdvisorGuidance;
import com.botts.impl.service.oscar.diagnostics.health.advisor.DiagnosticContext;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisor;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext.OccSpeedPeerStats;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRegistry;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;
import com.botts.impl.service.oscar.diagnostics.health.rules.BuiltInRuleHelpers;
import com.botts.impl.service.oscar.diagnostics.health.rules.CameraOpticsOcrRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.ControllerConfigRebootRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaBackgroundSuppressionRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaBaselineDriftRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaChannelAlignmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaDiurnalOscillationRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaHighFaultRepeatRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaHvShortRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.GammaSeasonalStabilityRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.HostStorageThermalRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.MobileStabilizationBatteryRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.NetworkCorrelatedOutageRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.NeutronBaselineDriftRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.NeutronCoronaSpikesRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.NeutronRfGammaCrosstalkRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.OccupancySpeedAnomalyRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.PowerLossTamperRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.TamperSwitchChatterRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.UpsPowerQualityRule;
import com.botts.impl.service.oscar.diagnostics.health.rules.WeatherRainfallRule;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Layer 1 Statistical &amp; Physics Diagnostic Coordinator orchestrating pluggable
 * {@link com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule} detectors
 * (including OSCAR's 20 built-in rules under
 * {@code com.botts.impl.service.oscar.diagnostics.health.rules}) via
 * {@link SubsystemAssessmentRegistry}, rainfall {@code Rn-222 -> Pb-214} washout suppression,
 * correlated multi-lane outage clustering, post-resolution cutoff filtering, Smart Re-Arming
 * acknowledgement state machine, fleet daily matrix, and Layer 2
 * {@link EquipmentDiagnosticAdvisorRegistry} enrichment.
 */
public final class SubsystemHealthEvaluator {

    private static final long RESOLVED_RETENTION_SECONDS = 90L * 86_400L;

    /**
     * Internal Layer 1 -> Layer 2 advisor-only keys (English reachback prose duplicates and
     * legacy advisor boolean aliases) preserved inside {@link TriggeredAssessment#metrics()} for
     * {@link EquipmentDiagnosticAdvisor} plugins, but omitted from serialized
     * {@link DiagnosticIndicator#metrics} so REST payloads carry only clean language-neutral scalars.
     */
    private static final Set<String> INTERNAL_ADVISOR_ONLY_METRIC_KEYS = Set.of(
            "detail",
            "channelDetail",
            "shiftDetail",
            "affectedChannels",
            "nicDegraded",
            "uffSmbIssue",
            "smartWear",
            "diskBurnRate",
            "tlsExpiry",
            "brownouts",
            "outageBursts"
    );

    public record EvaluationResult(
            Instant evaluatedAt,
            PeerBaselineResult peerBaseline,
            List<DiagnosticIndicator> indicators,
            WeatherNotice activeWeatherNotice,
            List<CorrelatedOutageGroup> correlatedOutageGroups,
            FleetMatrix fleetMatrix,
            List<MobileUnitSummary> mobileUnits,
            Double projectedDaysTo85PctDisk
    ) {}

    private SubsystemHealthEvaluator() {
    }

    public static EvaluationResult evaluate(
            Map<String, List<LaneHourRollup>> laneRollupsByUid,
            Map<String, List<MobileHourRollup>> mobileRollupsByUid,
            List<HostHourRollup> hostRollups,
            List<DisconnectEvent> disconnectEvents,
            List<TamperEvent> tamperEvents,
            Map<String, DiagnosticIndicator> existingByKey,
            HostHealthStatus hostSnapshot,
            UpsStatus upsSnapshot,
            GatewayTlsStatus tlsStatus,
            EquipmentDiagnosticAdvisorRegistry advisorRegistry,
            SubsystemDiagnosticsConfig config,
            Instant now
    ) {
        return evaluate(
                laneRollupsByUid,
                mobileRollupsByUid,
                hostRollups,
                disconnectEvents,
                tamperEvents,
                existingByKey,
                hostSnapshot,
                upsSnapshot,
                tlsStatus,
                advisorRegistry,
                new SubsystemAssessmentRegistry(),
                config,
                now
        );
    }

    public static EvaluationResult evaluate(
            Map<String, List<LaneHourRollup>> laneRollupsByUid,
            Map<String, List<MobileHourRollup>> mobileRollupsByUid,
            List<HostHourRollup> hostRollups,
            List<DisconnectEvent> disconnectEvents,
            List<TamperEvent> tamperEvents,
            Map<String, DiagnosticIndicator> existingByKey,
            HostHealthStatus hostSnapshot,
            UpsStatus upsSnapshot,
            GatewayTlsStatus tlsStatus,
            EquipmentDiagnosticAdvisorRegistry advisorRegistry,
            SubsystemAssessmentRegistry ruleRegistry,
            SubsystemDiagnosticsConfig config,
            Instant now
    ) {
        return evaluate(
                laneRollupsByUid,
                mobileRollupsByUid,
                hostRollups,
                disconnectEvents,
                tamperEvents,
                existingByKey,
                hostSnapshot,
                upsSnapshot,
                tlsStatus,
                advisorRegistry,
                ruleRegistry,
                config,
                now,
                Map.of(),
                ZoneId.systemDefault()
        );
    }

    public static EvaluationResult evaluate(
            Map<String, List<LaneHourRollup>> laneRollupsByUid,
            Map<String, List<MobileHourRollup>> mobileRollupsByUid,
            List<HostHourRollup> hostRollups,
            List<DisconnectEvent> disconnectEvents,
            List<TamperEvent> tamperEvents,
            Map<String, DiagnosticIndicator> existingByKey,
            HostHealthStatus hostSnapshot,
            UpsStatus upsSnapshot,
            GatewayTlsStatus tlsStatus,
            EquipmentDiagnosticAdvisorRegistry advisorRegistry,
            SubsystemAssessmentRegistry ruleRegistry,
            SubsystemDiagnosticsConfig config,
            Instant now,
            Map<String, List<LaneMonthSeasonalSummary>> laneMonthlySeasonalSummariesByUid
    ) {
        return evaluate(
                laneRollupsByUid,
                mobileRollupsByUid,
                hostRollups,
                disconnectEvents,
                tamperEvents,
                existingByKey,
                hostSnapshot,
                upsSnapshot,
                tlsStatus,
                advisorRegistry,
                ruleRegistry,
                config,
                now,
                laneMonthlySeasonalSummariesByUid,
                ZoneId.systemDefault()
        );
    }

    public static EvaluationResult evaluate(
            Map<String, List<LaneHourRollup>> laneRollupsByUid,
            Map<String, List<MobileHourRollup>> mobileRollupsByUid,
            List<HostHourRollup> hostRollups,
            List<DisconnectEvent> disconnectEvents,
            List<TamperEvent> tamperEvents,
            Map<String, DiagnosticIndicator> existingByKey,
            HostHealthStatus hostSnapshot,
            UpsStatus upsSnapshot,
            GatewayTlsStatus tlsStatus,
            EquipmentDiagnosticAdvisorRegistry advisorRegistry,
            SubsystemAssessmentRegistry ruleRegistry,
            SubsystemDiagnosticsConfig config,
            Instant now,
            Map<String, List<LaneMonthSeasonalSummary>> laneMonthlySeasonalSummariesByUid,
            ZoneId seasonalTimeZone
    ) {
        Instant evalTime = now != null ? now : Instant.now();
        SubsystemDiagnosticsConfig cfg = config != null ? config : new SubsystemDiagnosticsConfig();
        EquipmentDiagnosticAdvisorRegistry advRegistry = advisorRegistry != null
                ? advisorRegistry
                : new EquipmentDiagnosticAdvisorRegistry();
        SubsystemAssessmentRegistry assessmentRegistry = ruleRegistry != null
                ? ruleRegistry
                : new SubsystemAssessmentRegistry();

        Map<String, List<LaneHourRollup>> safeLanes = laneRollupsByUid != null ? laneRollupsByUid : Map.of();
        Map<String, List<MobileHourRollup>> safeMobile = mobileRollupsByUid != null ? mobileRollupsByUid : Map.of();
        List<HostHourRollup> safeHost = hostRollups != null ? hostRollups : List.of();
        List<DisconnectEvent> safeDisconnects = disconnectEvents != null ? disconnectEvents : List.of();
        List<TamperEvent> safeTampers = tamperEvents != null ? tamperEvents : List.of();
        Map<String, DiagnosticIndicator> prevMap = existingByKey != null ? existingByKey : Map.of();
        Map<String, List<LaneMonthSeasonalSummary>> safeSeasonal =
                laneMonthlySeasonalSummariesByUid != null ? laneMonthlySeasonalSummariesByUid : Map.of();
        ZoneId safeSeasonalZone = seasonalTimeZone != null ? seasonalTimeZone : ZoneId.systemDefault();

        PeerBaselineResult peerBaseline = PeerBaselineNormalizer.computePeerBaseline(
                safeLanes, cfg.effectivePeerNormalizationMinLanes());

        long nowSec = evalTime.getEpochSecond();
        long window24hStart = nowSec - 86_400L;
        long window48hStart = nowSec - (48L * 3600L);
        long window7dStart = nowSec - (7L * 86_400L);
        long window30dStart = nowSec - (30L * 86_400L);

        // ---------------------------------------------------------------------
        // 1. Precompute shared cross-lane physical & statistical context
        // ---------------------------------------------------------------------
        Map<String, Map<String, Object>> parsedOverrides = cfg.parseRuleParameterOverrides();
        double rainRiseFactor = AssessmentContext.resolveDouble(
                parsedOverrides, BuiltinSubsystemAssessmentRules.RULE_WEATHER_RAINFALL,
                "gammaRiseFactor", 1.15, 1.05, 2.0);
        double rainNeutronTolPct = AssessmentContext.resolveDouble(
                parsedOverrides, BuiltinSubsystemAssessmentRules.RULE_WEATHER_RAINFALL,
                "neutronFlatTolerancePct", 10.0, 2.0, 50.0);

        Map<String, Set<Long>> rainfallHoursByLane = new HashMap<>();
        long latestRainHourSec = Long.MIN_VALUE;
        long earliestRecentRainHourSec = Long.MAX_VALUE;
        int rainAffectedLanes = 0;
        for (Map.Entry<String, List<LaneHourRollup>> entry : safeLanes.entrySet()) {
            String laneUid = entry.getKey();
            List<LaneHourRollup> series = entry.getValue();
            Set<Long> rainHours = detectRainfallWashoutHours(series, rainRiseFactor, rainNeutronTolPct / 100.0);
            rainfallHoursByLane.put(laneUid, rainHours);
            boolean hasRecentRain = false;
            for (Long h : rainHours) {
                if (h >= window24hStart) {
                    hasRecentRain = true;
                    if (h > latestRainHourSec) latestRainHourSec = h;
                    if (h < earliestRecentRainHourSec) earliestRecentRainHourSec = h;
                }
            }
            if (hasRecentRain) {
                rainAffectedLanes++;
            }
        }

        List<CorrelatedOutageGroup> outageGroups = detectCorrelatedOutages(safeDisconnects, window7dStart * 1000L);
        Map<String, Double> laneDailyOcc48h = computeLaneDailyOccupancy48h(safeLanes, window48hStart);
        double sitePeerMedianGammaFano = computeSitePeerMedianGammaFano(safeLanes, window24hStart);
        OccSpeedPeerStats occSpeedPeer = computeSiteOccSpeedPeerContext(safeLanes, window7dStart);
        Map<Long, Integer> simultaneousRebootsByHour = computeSimultaneousRebootLaneCountByHour(safeLanes);
        Double projectedDaysTo85 = computeProjectedDaysTo85PctDisk(safeHost, hostSnapshot);

        // Precompute AC power-loss tamper lanes so DIAG-TAMPER-FLAP never false-fires during site power loss
        int minSimulPowerLanes = AssessmentContext.resolveInt(
                parsedOverrides, BuiltinSubsystemAssessmentRules.RULE_POWER_LOSS_TAMPER,
                "minSimultaneousLanes", 2, 2, 20);
        double shortBatterySurvivalMin = AssessmentContext.resolveDouble(
                parsedOverrides, BuiltinSubsystemAssessmentRules.RULE_POWER_LOSS_TAMPER,
                "shortBatterySurvivalThresholdMin", 120.0, 15.0, 360.0);
        Set<String> powerLossTamperLanes = new HashSet<>();
        PowerLossTamperRule.evaluateInternal(
                safeLanes, safeTampers, safeDisconnects, window7dStart,
                minSimulPowerLanes, shortBatterySurvivalMin,
                BuiltinSubsystemAssessmentRules.RULE_POWER_LOSS_TAMPER,
                BuiltinSubsystemAssessmentRules.BUILTIN_VERSION,
                powerLossTamperLanes);

        AssessmentContext ctx = new AssessmentContext(
                safeLanes,
                safeMobile,
                safeHost,
                safeDisconnects,
                safeTampers,
                peerBaseline,
                rainfallHoursByLane,
                outageGroups,
                laneDailyOcc48h,
                hostSnapshot,
                upsSnapshot,
                tlsStatus,
                cfg,
                evalTime,
                sitePeerMedianGammaFano,
                occSpeedPeer,
                powerLossTamperLanes,
                simultaneousRebootsByHour,
                projectedDaysTo85,
                safeSeasonal,
                safeSeasonalZone
        );

        // ---------------------------------------------------------------------
        // 2. Execute Layer 1 Pluggable Assessment Rules via Registry
        // ---------------------------------------------------------------------
        Map<String, TriggeredAssessment> triggered = assessmentRegistry.evaluateAll(ctx, cfg);

        // Enforce post-resolvedAt cutoff so pre-resolution history cannot immediately
        // re-arm an operator-resolved indicator back to ACTIVE.
        triggered = applyPostResolutionCutoff(triggered, prevMap, ctx, assessmentRegistry, cfg, window7dStart);

        // Build active weather banner notice if DIAG-WEATHER-RAINFALL fired within trailing 6h
        WeatherNotice activeWeatherNotice = null;
        if (rainAffectedLanes > 0 && latestRainHourSec >= nowSec - (6L * 3600L)) {
            TriggeredAssessment weatherTrig = null;
            for (TriggeredAssessment ta : triggered.values()) {
                if (ta.code() == DtcCode.DIAG_WEATHER_RAINFALL) {
                    weatherTrig = ta;
                    break;
                }
            }
            if (weatherTrig != null) {
                String startedIso = Instant.ofEpochSecond(earliestRecentRainHourSec).toString();
                String lastIso = Instant.ofEpochSecond(latestRainHourSec).toString();
                String secondaryNote = "Hardware drift and repeat Gamma High alerts are suppressed during this rainfall window; secondary inspection still applies if an occupancy alarms or faults (especially for neutrons).";
                int wxAffectedLanes = weatherTrig.metrics().get("affectedLanesCount") instanceof Number n
                        ? n.intValue() : rainAffectedLanes;
                double wxPeakRisePct = weatherTrig.metrics().get("peakRisePct") instanceof Number n
                        ? n.doubleValue() : 0.0;
                double wxDecayHours = weatherTrig.metrics().get("decayHours") instanceof Number n
                        ? n.doubleValue() : 0.0;
                activeWeatherNotice = new WeatherNotice(
                        DtcCode.DIAG_WEATHER_RAINFALL.code(),
                        startedIso,
                        lastIso,
                        wxAffectedLanes,
                        wxPeakRisePct,
                        wxDecayHours,
                        weatherTrig.observedText(),
                        secondaryNote
                );
            }
        }

        // Build Mobile Unit Summary Cards reflecting any triggered DIAG-MOBILE-STAB-BATT severity
        List<MobileUnitSummary> mobileSummaries = buildMobileUnitSummaries(safeMobile, triggered, window7dStart, window30dStart);

        // ---------------------------------------------------------------------
        // 3. Layer 2 Advisor Enrichment + Smart Re-Arming State Machine
        // ---------------------------------------------------------------------
        List<DiagnosticIndicator> finalIndicators = applySmartRearmingAndEnrich(
                triggered, prevMap, advRegistry, evalTime);

        // ---------------------------------------------------------------------
        // 4. Fleet Daily Matrix (trailing 14 days)
        // ---------------------------------------------------------------------
        FleetMatrix matrix = buildFleetMatrix(safeLanes, safeMobile, safeHost, finalIndicators, evalTime, 14);

        return new EvaluationResult(
                evalTime,
                peerBaseline,
                finalIndicators,
                activeWeatherNotice,
                outageGroups,
                matrix,
                mobileSummaries,
                projectedDaysTo85
        );
    }

    // =========================================================================
    // Shared Cross-Lane Precomputation Helpers
    // =========================================================================

    /**
     * Precomputes the count of distinct lanes experiencing {@code unexpectedPowerCycleCount > 0}
     * within each UTC hour bucket so site-wide midnight rollovers and planned restarts are
     * separated from isolated per-lane controller reboots.
     */
    private static Map<Long, Integer> computeSimultaneousRebootLaneCountByHour(
            Map<String, List<LaneHourRollup>> safeLanes
    ) {
        Map<Long, Integer> counts = new HashMap<>();
        if (safeLanes == null || safeLanes.isEmpty()) {
            return counts;
        }
        for (List<LaneHourRollup> series : safeLanes.values()) {
            if (series == null || series.isEmpty()) {
                continue;
            }
            Set<Long> laneRebootHours = new HashSet<>();
            for (LaneHourRollup r : series) {
                if (r != null && r.unexpectedPowerCycleCount > 0) {
                    laneRebootHours.add(r.bucketHourEpochSec);
                }
            }
            for (Long hr : laneRebootHours) {
                counts.merge(hr, 1, Integer::sum);
            }
        }
        return counts;
    }

    private static double computeSitePeerMedianGammaFano(
            Map<String, List<LaneHourRollup>> safeLanes,
            long window24hStart
    ) {
        if (safeLanes == null || safeLanes.size() < 4) {
            return Double.NaN;
        }
        List<Double> laneMedians = new ArrayList<>();
        for (List<LaneHourRollup> series : safeLanes.values()) {
            if (series == null || series.isEmpty()) continue;
            List<Double> vals = new ArrayList<>();
            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window24hStart || r.gammaSampleCount < 10L || r.gammaBgMean <= 5.0) {
                    continue;
                }
                if (Double.isFinite(r.gammaFanoRatio) && r.gammaFanoRatio > 0.0) {
                    vals.add(r.gammaFanoRatio);
                }
                if (r.gammaChannelFano != null && r.gammaChannelFano.length == 4) {
                    for (int c = 0; c < 4; c++) {
                        if (Double.isFinite(r.gammaChannelFano[c]) && r.gammaChannelFano[c] > 0.0) {
                            vals.add(r.gammaChannelFano[c]);
                        }
                    }
                }
            }
            if (!vals.isEmpty()) {
                laneMedians.add(PeerBaselineNormalizer.median(vals));
            }
        }
        return laneMedians.size() >= 4 ? PeerBaselineNormalizer.median(laneMedians) : Double.NaN;
    }

    private static Map<String, Double> computeLaneDailyOccupancy48h(
            Map<String, List<LaneHourRollup>> safeLanes,
            long window48hStart
    ) {
        Map<String, Double> dailyRates = new HashMap<>();
        for (Map.Entry<String, List<LaneHourRollup>> entry : safeLanes.entrySet()) {
            List<LaneHourRollup> series = entry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            int occ48h = 0;
            int hours48h = 0;
            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec >= window48hStart) {
                    occ48h += Math.max(0, r.occupancyCount);
                    hours48h++;
                }
            }
            if (hours48h > 0) {
                double days = Math.max(1.0, Math.min(2.0, hours48h / 24.0));
                dailyRates.put(entry.getKey(), occ48h / days);
            }
        }
        return dailyRates;
    }

    private static OccSpeedPeerStats computeSiteOccSpeedPeerContext(
            Map<String, List<LaneHourRollup>> safeLanes,
            long window7dStart
    ) {
        if (safeLanes == null || safeLanes.isEmpty()) {
            return new OccSpeedPeerStats(0, 0, null);
        }
        int lanesWithSpeed = 0;
        List<Double> peerAlarmRatesPct = new ArrayList<>();
        for (List<LaneHourRollup> series : safeLanes.values()) {
            if (series == null || series.isEmpty()) continue;
            boolean hadValidSpeed = false;
            int occ7d = 0;
            int gAlarms7d = 0;
            for (LaneHourRollup r : series) {
                if (r.speedSampleCount > 0) {
                    hadValidSpeed = true;
                }
                if (r.bucketHourEpochSec >= window7dStart) {
                    occ7d += Math.max(0, r.occupancyCount);
                    gAlarms7d += Math.max(0, r.gammaAlarmCount);
                }
            }
            if (hadValidSpeed) {
                lanesWithSpeed++;
            }
            if (occ7d >= 50) {
                peerAlarmRatesPct.add((100.0 * gAlarms7d) / (double) occ7d);
            }
        }
        Double peerMedAlarmRate = peerAlarmRatesPct.size() >= 4
                ? PeerBaselineNormalizer.median(peerAlarmRatesPct)
                : null;
        return new OccSpeedPeerStats(safeLanes.size(), lanesWithSpeed, peerMedAlarmRate);
    }

    // =========================================================================
    // Backward-Compatible Rule & Physics Facades (delegating to rules.*)
    // =========================================================================

    public static List<TriggeredAssessment> evaluateWeatherRainfallRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return WeatherRainfallRule.evaluate(ctx, ruleId, ruleVersion);
    }

    static Set<Long> identifyRainfallHours(List<LaneHourRollup> series) {
        return WeatherRainfallRule.detectRainfallWashoutHours(series, 1.15, 0.10);
    }

    static Set<Long> detectRainfallWashoutHours(List<LaneHourRollup> series) {
        return WeatherRainfallRule.detectRainfallWashoutHours(series, 1.15, 0.10);
    }

    static Set<Long> detectRainfallWashoutHours(
            List<LaneHourRollup> series, double riseFactor, double neutronFlatToleranceFrac) {
        return WeatherRainfallRule.detectRainfallWashoutHours(series, riseFactor, neutronFlatToleranceFrac);
    }

    public static List<TriggeredAssessment> evaluateGammaDiurnalRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return GammaDiurnalOscillationRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateGammaDriftRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return GammaBaselineDriftRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateGammaAlignmentRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return GammaChannelAlignmentRule.evaluate(ctx, ruleId, ruleVersion);
    }

    static double gammaBidirectionalHighThreshold(double mean) {
        return BuiltInRuleHelpers.gammaBidirectionalHighThreshold(mean);
    }

    static double gammaBidirectionalLowThreshold(double mean) {
        return BuiltInRuleHelpers.gammaBidirectionalLowThreshold(mean);
    }

    static double neutronSingleChannelSpikeThreshold(double siblingAvg) {
        return BuiltInRuleHelpers.neutronSingleChannelSpikeThreshold(siblingAvg);
    }

    public static List<TriggeredAssessment> evaluateGammaHvShortRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return GammaHvShortRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateGammaSuppressionRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return GammaBackgroundSuppressionRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateGammaHighRepeatRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return GammaHighFaultRepeatRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateNeutronCoronaRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return NeutronCoronaSpikesRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateNeutronDriftRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return NeutronBaselineDriftRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateRfGammaNeutronRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return NeutronRfGammaCrosstalkRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateTamperFlapRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return TamperSwitchChatterRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluatePowerLossTamperRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return PowerLossTamperRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateOccSpeedAnomalyRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return OccupancySpeedAnomalyRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateCameraOpticsOcrRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return CameraOpticsOcrRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateConfigOrRebootRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return ControllerConfigRebootRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateMobileStabBattRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return MobileStabilizationBatteryRule.evaluate(ctx, ruleId, ruleVersion);
    }

    static List<CorrelatedOutageGroup> detectCorrelatedOutages(List<DisconnectEvent> events, long minEpochMs) {
        return NetworkCorrelatedOutageRule.detectCorrelatedOutages(events, minEpochMs);
    }

    public static List<TriggeredAssessment> evaluateNetworkHealthRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return NetworkCorrelatedOutageRule.evaluate(ctx, ruleId, ruleVersion);
    }

    static Double computeProjectedDaysTo85PctDisk(List<HostHourRollup> hostRollups, HostHealthStatus latestSnap) {
        return HostStorageThermalRule.computeProjectedDaysTo85PctDisk(hostRollups, latestSnap);
    }

    public static List<TriggeredAssessment> evaluateHostStorageThermalRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return HostStorageThermalRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateUpsPowerQualityRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return UpsPowerQualityRule.evaluate(ctx, ruleId, ruleVersion);
    }

    public static List<TriggeredAssessment> evaluateGammaSeasonalRule(
            AssessmentContext ctx, String ruleId, String ruleVersion) {
        return GammaSeasonalStabilityRule.evaluate(ctx, ruleId, ruleVersion);
    }

    // =========================================================================
    // Mobile Unit Summary Cards
    // =========================================================================

    private static List<MobileUnitSummary> buildMobileUnitSummaries(
            Map<String, List<MobileHourRollup>> safeMobile,
            Map<String, TriggeredAssessment> triggered,
            long window7dStart,
            long window30dStart
    ) {
        List<MobileUnitSummary> summaries = new ArrayList<>();
        for (Map.Entry<String, List<MobileHourRollup>> entry : safeMobile.entrySet()) {
            String deviceUid = entry.getKey();
            List<MobileHourRollup> series = entry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            MobileHourRollup latest = series.get(series.size() - 1);
            String label = BuiltInRuleHelpers.resolveMobileLabel(series, deviceUid);
            String model = latest.deviceModel != null ? latest.deviceModel : "RS-350";
            String fw = latest.firmwareVersion != null ? latest.firmwareVersion : "unknown";

            List<Double> runtimeHistory = new ArrayList<>();
            Double latestRuntime = null;
            Double latestStabP50 = null;
            Double latestStabP95 = null;
            Double latestK40 = null;
            Double latestFwhm = null;
            double maxRtcSkew = 0.0;
            int gpsTotal7d = 0;
            int gpsLost7d = 0;

            for (MobileHourRollup r : series) {
                if (r.bucketHourEpochSec < window30dStart) {
                    continue;
                }
                if (r.estimatedFullRuntimeMin != null) {
                    runtimeHistory.add(r.estimatedFullRuntimeMin);
                    latestRuntime = r.estimatedFullRuntimeMin;
                }
                if (r.coldStartStabP50Sec != null) latestStabP50 = r.coldStartStabP50Sec;
                if (r.coldStartStabP95Sec != null) latestStabP95 = r.coldStartStabP95Sec;
                if (r.k40PeakDriftPct != null) latestK40 = r.k40PeakDriftPct;
                if (r.energyResolutionFwhmPct != null) latestFwhm = r.energyResolutionFwhmPct;
                if (r.bucketHourEpochSec >= window7dStart) {
                    if (r.rtcClockSkewMaxSec != null && Math.abs(r.rtcClockSkewMaxSec) > maxRtcSkew) {
                        maxRtcSkew = Math.abs(r.rtcClockSkewMaxSec);
                    }
                    gpsTotal7d += Math.max(0, r.gpsFixSamples);
                    gpsLost7d += Math.max(0, r.gpsFixLostSamples);
                }
            }

            Double decayPer30d = null;
            if (runtimeHistory.size() >= 2) {
                decayPer30d = runtimeHistory.get(runtimeHistory.size() - 1) - runtimeHistory.get(0);
            }
            double gpsLossPct = gpsTotal7d > 0 ? (100.0 * gpsLost7d) / gpsTotal7d : 0.0;
            TriggeredAssessment mobTrig = triggered.get(DtcCode.DIAG_MOBILE_STAB_BATT.code() + "|" + deviceUid);
            Severity unitStatus = mobTrig != null ? mobTrig.severity() : Severity.OK;

            List<Double> spark = runtimeHistory.size() > 14
                    ? new ArrayList<>(runtimeHistory.subList(runtimeHistory.size() - 14, runtimeHistory.size()))
                    : new ArrayList<>(runtimeHistory);
            summaries.add(new MobileUnitSummary(
                    deviceUid, label, model, fw, unitStatus.name(),
                    latestRuntime, decayPer30d, latestStabP50, latestStabP95,
                    latestK40, latestFwhm, maxRtcSkew, gpsLossPct, spark
            ));
        }
        return summaries;
    }

    // =========================================================================
    // Post-Resolution Cutoff (RESOLVE)
    // =========================================================================

    private static Map<String, TriggeredAssessment> applyPostResolutionCutoff(
            Map<String, TriggeredAssessment> triggered,
            Map<String, DiagnosticIndicator> prevMap,
            AssessmentContext ctx,
            SubsystemAssessmentRegistry assessmentRegistry,
            SubsystemDiagnosticsConfig cfg,
            long window7dStart
    ) {
        if (triggered == null || triggered.isEmpty() || prevMap == null || prevMap.isEmpty()) {
            return triggered;
        }
        List<String> toRemove = null;
        Map<String, TriggeredAssessment> toReplace = null;

        for (Map.Entry<String, TriggeredAssessment> entry : triggered.entrySet()) {
            String key = entry.getKey();
            DiagnosticIndicator prev = prevMap.get(key);
            if (prev == null || !IndicatorState.RESOLVED.name().equals(prev.state)) {
                continue;
            }
            Instant resolvedAt = parseInstantOrNull(prev.resolvedAt);
            if (resolvedAt == null) {
                continue;
            }
            TriggeredAssessment trig = entry.getValue();
            AssessmentContext postCtx = buildPostResolutionContext(ctx, trig, resolvedAt, window7dStart);
            Optional<TriggeredAssessment> postMatch = assessmentRegistry.evaluateRuleForKey(
                    trig.ruleId(), key, postCtx, cfg);
            if (postMatch.isEmpty()) {
                if (toRemove == null) {
                    toRemove = new ArrayList<>();
                }
                toRemove.add(key);
            } else {
                if (toReplace == null) {
                    toReplace = new LinkedHashMap<>();
                }
                toReplace.put(key, postMatch.get());
            }
        }

        if (toRemove == null && toReplace == null) {
            return triggered;
        }
        Map<String, TriggeredAssessment> updated = new LinkedHashMap<>(triggered);
        if (toRemove != null) {
            for (String key : toRemove) {
                updated.remove(key);
            }
        }
        if (toReplace != null) {
            updated.putAll(toReplace);
        }
        return updated;
    }

    private static AssessmentContext buildPostResolutionContext(
            AssessmentContext ctx,
            TriggeredAssessment trig,
            Instant resolvedAt,
            long window7dStart
    ) {
        String targetUid = trig.targetUid();
        DiagnosticDomain domain = trig.code().domain();
        SubsystemType subsystemType = trig.code().subsystemType();
        long cutoffHourSec = resolvedAt.getNano() > 0
                ? resolvedAt.getEpochSecond() + 1L
                : resolvedAt.getEpochSecond();
        long resolvedAtMs = resolvedAt.toEpochMilli();

        Map<String, List<LaneHourRollup>> lanes = ctx.laneRollupsByUid();
        Map<String, List<LaneMonthSeasonalSummary>> seasonalByLane = ctx.laneMonthlySeasonalSummariesByUid();
        Map<String, List<MobileHourRollup>> mobiles = ctx.mobileRollupsByUid();
        List<HostHourRollup> hostRollups = ctx.hostRollups();
        List<DisconnectEvent> disconnects = ctx.disconnectEvents();
        List<TamperEvent> tampers = ctx.tamperEvents();
        Map<String, Set<Long>> rainfallByLane = ctx.rainfallHoursByLane();
        List<CorrelatedOutageGroup> outageGroups = ctx.correlatedOutageGroups();
        HostHealthStatus hostSnap = ctx.hostSnapshot();
        UpsStatus upsSnap = ctx.upsSnapshot();
        GatewayTlsStatus tlsSnap = ctx.tlsStatus();
        Double projectedDaysTo85 = ctx.projectedDaysTo85PctDisk();
        YearMonth resolvedMonth = YearMonth.from(resolvedAt.atZone(ZoneOffset.UTC));

        if ("site:weather".equals(targetUid)) {
            rainfallByLane = filterAllRainfallHoursFrom(rainfallByLane, cutoffHourSec);
        } else if ("site:power".equals(targetUid)) {
            lanes = filterAllLaneRollupsFrom(lanes, cutoffHourSec);
            disconnects = filterDisconnectEventsAfter(disconnects, null, resolvedAtMs);
            tampers = filterTamperEventsAfter(tampers, null, resolvedAtMs);
        } else if ("site:network".equals(targetUid) || domain == DiagnosticDomain.NETWORK) {
            disconnects = filterDisconnectEventsAfter(disconnects, null, resolvedAtMs);
            outageGroups = detectCorrelatedOutages(disconnects, window7dStart * 1000L);
            hostRollups = filterHostRollupsFrom(hostRollups, cutoffHourSec);
            hostSnap = isSnapshotStrictlyAfter(hostSnap != null ? hostSnap.updatedAt() : null, resolvedAt)
                    ? hostSnap : null;
        } else if (targetUid.startsWith("host:") || domain == DiagnosticDomain.HOST) {
            hostRollups = filterHostRollupsFrom(hostRollups, cutoffHourSec);
            hostSnap = isSnapshotStrictlyAfter(hostSnap != null ? hostSnap.updatedAt() : null, resolvedAt)
                    ? hostSnap : null;
            upsSnap = isSnapshotStrictlyAfter(upsSnap != null ? upsSnap.updatedAt() : null, resolvedAt)
                    ? upsSnap : null;
            tlsSnap = ctx.evaluatedAt().isAfter(resolvedAt.plusSeconds(3600L)) ? tlsSnap : null;
            projectedDaysTo85 = computeProjectedDaysTo85PctDisk(hostRollups, hostSnap);
        } else if (mobiles.containsKey(targetUid) || subsystemType == SubsystemType.MOBILE) {
            mobiles = filterSingleMobileRollupsFrom(mobiles, targetUid, cutoffHourSec);
        } else if (lanes.containsKey(targetUid) || seasonalByLane.containsKey(targetUid)) {
            lanes = filterSingleLaneRollupsFrom(lanes, targetUid, cutoffHourSec);
            seasonalByLane = filterSingleLaneSeasonalSummariesAfter(seasonalByLane, targetUid, resolvedMonth);
            rainfallByLane = filterSingleLaneRainfallHoursFrom(rainfallByLane, targetUid, cutoffHourSec);
            disconnects = filterDisconnectEventsAfter(disconnects, targetUid, resolvedAtMs);
            tampers = filterTamperEventsAfter(tampers, targetUid, resolvedAtMs);
        } else {
            // Custom SPI rule targeting a synthetic UID: scope all telemetry streams strictly after resolvedAt
            lanes = filterAllLaneRollupsFrom(lanes, cutoffHourSec);
            seasonalByLane = filterAllLaneSeasonalSummariesAfter(seasonalByLane, resolvedMonth);
            mobiles = filterAllMobileRollupsFrom(mobiles, cutoffHourSec);
            hostRollups = filterHostRollupsFrom(hostRollups, cutoffHourSec);
            disconnects = filterDisconnectEventsAfter(disconnects, null, resolvedAtMs);
            tampers = filterTamperEventsAfter(tampers, null, resolvedAtMs);
            rainfallByLane = filterAllRainfallHoursFrom(rainfallByLane, cutoffHourSec);
            outageGroups = detectCorrelatedOutages(disconnects, window7dStart * 1000L);
            hostSnap = isSnapshotStrictlyAfter(hostSnap != null ? hostSnap.updatedAt() : null, resolvedAt)
                    ? hostSnap : null;
            upsSnap = isSnapshotStrictlyAfter(upsSnap != null ? upsSnap.updatedAt() : null, resolvedAt)
                    ? upsSnap : null;
            tlsSnap = ctx.evaluatedAt().isAfter(resolvedAt.plusSeconds(3600L)) ? tlsSnap : null;
            projectedDaysTo85 = computeProjectedDaysTo85PctDisk(hostRollups, hostSnap);
        }

        return new AssessmentContext(
                lanes,
                mobiles,
                hostRollups,
                disconnects,
                tampers,
                ctx.peerBaseline(),
                rainfallByLane,
                outageGroups,
                ctx.laneDailyOcc48h(),
                hostSnap,
                upsSnap,
                tlsSnap,
                ctx.config(),
                ctx.evaluatedAt(),
                ctx.sitePeerMedianGammaFano(),
                ctx.occSpeedPeerStats(),
                ctx.powerLossTamperLanes(),
                ctx.simultaneousRebootLaneCountByHour(),
                projectedDaysTo85,
                seasonalByLane,
                ctx.seasonalTimeZone()
        );
    }

    private static Map<String, List<LaneMonthSeasonalSummary>> filterSingleLaneSeasonalSummariesAfter(
            Map<String, List<LaneMonthSeasonalSummary>> byLane,
            String targetUid,
            YearMonth resolvedMonth
    ) {
        if (byLane == null || !byLane.containsKey(targetUid)) {
            return byLane != null ? byLane : Map.of();
        }
        Map<String, List<LaneMonthSeasonalSummary>> copy = new LinkedHashMap<>(byLane);
        copy.put(targetUid, filterSeasonalSummaryListAfter(byLane.get(targetUid), resolvedMonth));
        return copy;
    }

    private static Map<String, List<LaneMonthSeasonalSummary>> filterAllLaneSeasonalSummariesAfter(
            Map<String, List<LaneMonthSeasonalSummary>> byLane,
            YearMonth resolvedMonth
    ) {
        if (byLane == null || byLane.isEmpty()) {
            return Map.of();
        }
        Map<String, List<LaneMonthSeasonalSummary>> copy = new LinkedHashMap<>(byLane.size());
        for (Map.Entry<String, List<LaneMonthSeasonalSummary>> e : byLane.entrySet()) {
            copy.put(e.getKey(), filterSeasonalSummaryListAfter(e.getValue(), resolvedMonth));
        }
        return copy;
    }

    private static List<LaneMonthSeasonalSummary> filterSeasonalSummaryListAfter(
            List<LaneMonthSeasonalSummary> list,
            YearMonth resolvedMonth
    ) {
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        List<LaneMonthSeasonalSummary> filtered = new ArrayList<>();
        for (LaneMonthSeasonalSummary s : list) {
            if (s == null || s.monthKey() == null) {
                continue;
            }
            try {
                if (YearMonth.parse(s.monthKey()).isAfter(resolvedMonth)) {
                    filtered.add(s);
                }
            } catch (Exception ignored) {
            }
        }
        return filtered;
    }

    private static Map<String, List<LaneHourRollup>> filterSingleLaneRollupsFrom(
            Map<String, List<LaneHourRollup>> lanes,
            String targetUid,
            long cutoffHourSec
    ) {
        Map<String, List<LaneHourRollup>> copy = new LinkedHashMap<>(lanes);
        List<LaneHourRollup> series = lanes.get(targetUid);
        List<LaneHourRollup> filtered = new ArrayList<>();
        if (series != null) {
            for (LaneHourRollup r : series) {
                if (r != null && r.bucketHourEpochSec >= cutoffHourSec) {
                    filtered.add(r);
                }
            }
        }
        copy.put(targetUid, filtered);
        return copy;
    }

    private static Map<String, List<LaneHourRollup>> filterAllLaneRollupsFrom(
            Map<String, List<LaneHourRollup>> lanes,
            long cutoffHourSec
    ) {
        Map<String, List<LaneHourRollup>> copy = new LinkedHashMap<>(lanes.size());
        for (Map.Entry<String, List<LaneHourRollup>> e : lanes.entrySet()) {
            List<LaneHourRollup> filtered = new ArrayList<>();
            if (e.getValue() != null) {
                for (LaneHourRollup r : e.getValue()) {
                    if (r != null && r.bucketHourEpochSec >= cutoffHourSec) {
                        filtered.add(r);
                    }
                }
            }
            copy.put(e.getKey(), filtered);
        }
        return copy;
    }

    private static Map<String, List<MobileHourRollup>> filterSingleMobileRollupsFrom(
            Map<String, List<MobileHourRollup>> mobiles,
            String targetUid,
            long cutoffHourSec
    ) {
        Map<String, List<MobileHourRollup>> copy = new LinkedHashMap<>(mobiles);
        List<MobileHourRollup> series = mobiles.get(targetUid);
        List<MobileHourRollup> filtered = new ArrayList<>();
        if (series != null) {
            for (MobileHourRollup r : series) {
                if (r != null && r.bucketHourEpochSec >= cutoffHourSec) {
                    filtered.add(r);
                }
            }
        }
        copy.put(targetUid, filtered);
        return copy;
    }

    private static Map<String, List<MobileHourRollup>> filterAllMobileRollupsFrom(
            Map<String, List<MobileHourRollup>> mobiles,
            long cutoffHourSec
    ) {
        Map<String, List<MobileHourRollup>> copy = new LinkedHashMap<>(mobiles.size());
        for (Map.Entry<String, List<MobileHourRollup>> e : mobiles.entrySet()) {
            List<MobileHourRollup> filtered = new ArrayList<>();
            if (e.getValue() != null) {
                for (MobileHourRollup r : e.getValue()) {
                    if (r != null && r.bucketHourEpochSec >= cutoffHourSec) {
                        filtered.add(r);
                    }
                }
            }
            copy.put(e.getKey(), filtered);
        }
        return copy;
    }

    private static List<HostHourRollup> filterHostRollupsFrom(
            List<HostHourRollup> hostRollups,
            long cutoffHourSec
    ) {
        if (hostRollups == null || hostRollups.isEmpty()) {
            return List.of();
        }
        List<HostHourRollup> filtered = new ArrayList<>(hostRollups.size());
        for (HostHourRollup r : hostRollups) {
            if (r != null && r.bucketHourEpochSec >= cutoffHourSec) {
                filtered.add(r);
            }
        }
        return filtered;
    }

    private static List<DisconnectEvent> filterDisconnectEventsAfter(
            List<DisconnectEvent> events,
            String onlyTargetLaneUid,
            long resolvedAtMs
    ) {
        if (events == null || events.isEmpty()) {
            return List.of();
        }
        List<DisconnectEvent> out = new ArrayList<>(events.size());
        for (DisconnectEvent ev : events) {
            if (ev == null) {
                continue;
            }
            if (onlyTargetLaneUid == null || onlyTargetLaneUid.equals(ev.laneUid())) {
                if (ev.epochMillis() > resolvedAtMs) {
                    out.add(ev);
                }
            } else {
                out.add(ev);
            }
        }
        return out;
    }

    private static List<TamperEvent> filterTamperEventsAfter(
            List<TamperEvent> events,
            String onlyTargetLaneUid,
            long resolvedAtMs
    ) {
        if (events == null || events.isEmpty()) {
            return List.of();
        }
        List<TamperEvent> out = new ArrayList<>(events.size());
        for (TamperEvent ev : events) {
            if (ev == null) {
                continue;
            }
            if (onlyTargetLaneUid == null || onlyTargetLaneUid.equals(ev.laneUid())) {
                if (ev.epochMillis() > resolvedAtMs) {
                    out.add(ev);
                }
            } else {
                out.add(ev);
            }
        }
        return out;
    }

    private static Map<String, Set<Long>> filterAllRainfallHoursFrom(
            Map<String, Set<Long>> rainfallByLane,
            long cutoffHourSec
    ) {
        if (rainfallByLane == null || rainfallByLane.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<Long>> copy = new LinkedHashMap<>(rainfallByLane.size());
        for (Map.Entry<String, Set<Long>> e : rainfallByLane.entrySet()) {
            Set<Long> filtered = new HashSet<>();
            if (e.getValue() != null) {
                for (Long h : e.getValue()) {
                    if (h != null && h >= cutoffHourSec) {
                        filtered.add(h);
                    }
                }
            }
            copy.put(e.getKey(), filtered);
        }
        return copy;
    }

    private static Map<String, Set<Long>> filterSingleLaneRainfallHoursFrom(
            Map<String, Set<Long>> rainfallByLane,
            String targetUid,
            long cutoffHourSec
    ) {
        if (rainfallByLane == null || !rainfallByLane.containsKey(targetUid)) {
            return rainfallByLane != null ? rainfallByLane : Map.of();
        }
        Map<String, Set<Long>> copy = new LinkedHashMap<>(rainfallByLane);
        Set<Long> hours = rainfallByLane.get(targetUid);
        Set<Long> filtered = new HashSet<>();
        if (hours != null) {
            for (Long h : hours) {
                if (h != null && h >= cutoffHourSec) {
                    filtered.add(h);
                }
            }
        }
        copy.put(targetUid, filtered);
        return copy;
    }

    private static boolean isSnapshotStrictlyAfter(String updatedAtIso, Instant resolvedAt) {
        Instant updatedAt = parseInstantOrNull(updatedAtIso);
        return updatedAt != null && updatedAt.isAfter(resolvedAt);
    }

    // =========================================================================
    // Smart Re-Arming State Machine + Layer 2 Advisor Enrichment
    // =========================================================================

    private static List<DiagnosticIndicator> applySmartRearmingAndEnrich(
            Map<String, TriggeredAssessment> triggered,
            Map<String, DiagnosticIndicator> prevByKey,
            EquipmentDiagnosticAdvisorRegistry registry,
            Instant now
    ) {
        String nowIso = now.toString();
        Map<String, DiagnosticIndicator> nextByKey = new LinkedHashMap<>();

        for (TriggeredAssessment trig : triggered.values()) {
            DiagnosticIndicator prev = prevByKey.get(trig.key());
            DiagnosticIndicator ind = new DiagnosticIndicator();
            ind.indicatorId = (prev != null && prev.indicatorId != null && !prev.indicatorId.isBlank())
                    ? prev.indicatorId
                    : UUID.randomUUID().toString();
            ind.dtcCode = trig.code().code();
            ind.domain = trig.code().domain().name();
            ind.severity = trig.severity().name();
            ind.subsystemType = trig.code().subsystemType().name();
            ind.targetUid = trig.targetUid();
            ind.targetLabel = BuiltInRuleHelpers.safeLabel(trig.targetLabel(), trig.targetUid());
            ind.operationalView = trig.operationalView();
            ind.equipmentFamily = trig.equipmentFamily();
            ind.ruleId = trig.ruleId();
            ind.ruleVersion = trig.ruleVersion();
            ind.firstSeenAt = (prev != null && prev.firstSeenAt != null) ? prev.firstSeenAt : nowIso;
            ind.lastSeenAt = nowIso;
            ind.resolvedAt = null;
            ind.occurrenceCount = trig.occurrenceCount();
            ind.windowDays = trig.windowDays();
            ind.currentRateMetric = trig.currentRateMetric();
            ind.metrics = sanitizeScalarMetrics(trig.metrics());
            ind.observedText = trig.observedText();
            ind.sparkline = trig.sparkline();
            ind.recentFaultTimestamps = trig.recentFaultTimestamps() != null
                    ? new ArrayList<>(trig.recentFaultTimestamps())
                    : new ArrayList<>();
            ind.drilldownLinks = buildDrilldownLinks(
                    trig.code().domain(), trig.code().subsystemType(), trig.targetUid(), ind.targetLabel);

            // Layer 2 Modular Advisor Enrichment (honoring optional rule-suggested advisorId)
            EquipmentProfile profile = new EquipmentProfile(
                    trig.equipmentFamily(),
                    trig.driverModel(),
                    trig.driverModel(),
                    trig.code().subsystemType().name(),
                    trig.targetUid(),
                    ind.targetLabel
            );
            DiagnosticContext diagCtx = new DiagnosticContext(
                    trig.code().code(),
                    trig.code().domain(),
                    trig.severity(),
                    trig.code().subsystemType(),
                    profile,
                    trig.observedText(),
                    trig.metrics()
            );
            AdvisorGuidance guidance = resolveAdvisorGuidance(registry, trig.advisorId(), diagCtx);
            ind.advisorId = guidance.advisorId();
            ind.operatorImpact = guidance.operatorImpact();
            ind.possibleCauses = new ArrayList<>(guidance.possibleCauses());
            ind.recommendedChecks = new ArrayList<>(guidance.recommendedChecks());
            ind.reachbackNotes = guidance.reachbackNotes();
            ind.referenceTags = new ArrayList<>(guidance.referenceTags());

            // Smart Re-Arming State Machine
            AckMetadata ack = (prev != null && prev.ack != null) ? prev.ack.copy() : new AckMetadata();
            String nextState = IndicatorState.ACTIVE.name();
            if (prev != null && prev.state != null) {
                Severity prevSev = parseSeverity(prev.severity);
                boolean severityEscalated = trig.severity().rank() > prevSev.rank();
                boolean rateEscalated = ack.baselineRate != null
                        && ack.baselineRate > 0.0
                        && trig.currentRateMetric() >= (ack.baselineRate * 2.0);

                if (IndicatorState.SNOOZED.name().equals(prev.state)) {
                    boolean expired = isSnoozeExpired(ack.until, now);
                    if (expired || severityEscalated || rateEscalated) {
                        nextState = IndicatorState.ACTIVE.name();
                        ack.rearmCount++;
                        ack.until = null;
                    } else {
                        nextState = IndicatorState.SNOOZED.name();
                    }
                } else if (IndicatorState.DEFERRED_MAINTENANCE.name().equals(prev.state)) {
                    boolean zeroBaseEscalation = (ack.baselineRate == null || ack.baselineRate <= 0.0)
                            && trig.currentRateMetric() >= 2.0;
                    if (severityEscalated || rateEscalated || zeroBaseEscalation) {
                        nextState = IndicatorState.ACTIVE.name();
                        ack.rearmCount++;
                        ack.until = null;
                    } else {
                        nextState = IndicatorState.DEFERRED_MAINTENANCE.name();
                    }
                } else if (IndicatorState.DISMISSED_AT_BASELINE.name().equals(prev.state)) {
                    boolean zeroBaseEscalation = (ack.baselineRate == null || ack.baselineRate <= 0.0)
                            && trig.currentRateMetric() >= 2.0;
                    if (severityEscalated || rateEscalated || zeroBaseEscalation) {
                        nextState = IndicatorState.ACTIVE.name();
                        ack.rearmCount++;
                    } else {
                        nextState = IndicatorState.DISMISSED_AT_BASELINE.name();
                    }
                } else if (IndicatorState.RESOLVED.name().equals(prev.state)) {
                    nextState = IndicatorState.ACTIVE.name();
                    ack.rearmCount++;
                }
            }
            ind.state = nextState;
            ind.ack = ack;
            nextByKey.put(ind.key(), ind);
        }

        // Transition previously open indicators that are no longer triggered -> RESOLVED
        for (DiagnosticIndicator prev : prevByKey.values()) {
            if (prev == null || nextByKey.containsKey(prev.key())) {
                continue;
            }
            if (prev.metrics == null) {
                prev.metrics = new LinkedHashMap<>();
            }
            if (prev.targetLabel == null || prev.targetLabel.isBlank() || BuiltInRuleHelpers.isUrnLabel(prev.targetLabel)) {
                prev.targetLabel = BuiltInRuleHelpers.safeLabel(prev.targetLabel, prev.targetUid);
            }
            if (!isPerLaneSensorTarget(prev.domain, prev.subsystemType, prev.targetUid, prev.targetLabel)) {
                prev.drilldownLinks = new DrilldownLinks(null, null);
            } else if (prev.drilldownLinks == null || prev.drilldownLinks.laneView() == null
                    || prev.drilldownLinks.laneView().contains("urn%3A")
                    || prev.drilldownLinks.laneView().contains("urn:")) {
                String enc = URLEncoder.encode(prev.targetLabel, StandardCharsets.UTF_8);
                prev.drilldownLinks = new DrilldownLinks("/lane-view?name=" + enc, "/event-log?lane=" + enc + "&status=Fault");
            }
            if (IndicatorState.RESOLVED.name().equals(prev.state)) {
                Instant resAt = parseInstantOrNull(prev.resolvedAt);
                if (resAt != null && (now.getEpochSecond() - resAt.getEpochSecond()) > RESOLVED_RETENTION_SECONDS) {
                    continue; // Prune expired resolved history
                }
                nextByKey.put(prev.key(), prev);
            } else {
                prev.state = IndicatorState.RESOLVED.name();
                prev.resolvedAt = nowIso;
                nextByKey.put(prev.key(), prev);
            }
        }

        List<DiagnosticIndicator> sorted = new ArrayList<>(nextByKey.values());
        sorted.sort((a, b) -> {
            int stateCmp = Integer.compare(stateSortRank(a.state), stateSortRank(b.state));
            if (stateCmp != 0) return stateCmp;
            int sevCmp = Integer.compare(parseSeverity(b.severity).rank(), parseSeverity(a.severity).rank());
            if (sevCmp != 0) return sevCmp;
            return BuiltInRuleHelpers.safeStr(a.targetLabel)
                    .compareToIgnoreCase(BuiltInRuleHelpers.safeStr(b.targetLabel));
        });
        return sorted;
    }

    // =========================================================================
    // Fleet Daily Matrix & Target Utilities
    // =========================================================================

    private static FleetMatrix buildFleetMatrix(
            Map<String, List<LaneHourRollup>> lanes,
            Map<String, List<MobileHourRollup>> mobiles,
            List<HostHourRollup> hostRollups,
            List<DiagnosticIndicator> indicators,
            Instant now,
            int numDays
    ) {
        LocalDate endDate = now.atZone(ZoneOffset.UTC).toLocalDate();
        List<String> days = new ArrayList<>(numDays);
        for (int i = numDays - 1; i >= 0; i--) {
            days.add(endDate.minusDays(i).toString());
        }

        Map<String, Severity> activeWorstByTarget = new HashMap<>();
        for (DiagnosticIndicator ind : indicators) {
            if (IndicatorState.ACTIVE.name().equals(ind.state)) {
                activeWorstByTarget.merge(ind.targetUid, parseSeverity(ind.severity), Severity::max);
            }
        }

        List<FleetMatrixRow> laneRows = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> entry : lanes.entrySet()) {
            String uid = entry.getKey();
            List<LaneHourRollup> series = entry.getValue();
            if (series == null || series.isEmpty()) continue;
            LaneHourRollup latest = series.get(series.size() - 1);
            Map<String, Severity> dayWorst = new HashMap<>();
            for (LaneHourRollup r : series) {
                String d = Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC).toLocalDate().toString();
                Severity s = Severity.OK;
                if (r.rpmOfflineSeconds >= 300 || r.gammaFanoRatio > 3.0) {
                    s = Severity.MAINTENANCE;
                } else if (r.gammaHighCount > 0 || r.tamperTransitionCount >= 3 || r.cameraOfflineSeconds >= 600) {
                    s = Severity.ADVISORY;
                }
                dayWorst.merge(d, s, Severity::max);
            }
            Severity activeSev = activeWorstByTarget.getOrDefault(uid, Severity.OK);
            List<String> states = new ArrayList<>(days.size());
            for (int i = 0; i < days.size(); i++) {
                Severity s = dayWorst.getOrDefault(days.get(i), Severity.OK);
                if (i == days.size() - 1) {
                    s = Severity.max(s, activeSev);
                }
                states.add(s.name());
            }
            laneRows.add(new FleetMatrixRow(
                    uid,
                    BuiltInRuleHelpers.resolveLaneLabel(series, uid),
                    DiagnosticDomain.SENSORS.name(),
                    BuiltInRuleHelpers.safeFamily(latest.equipmentFamily),
                    latest.operationalView,
                    states
            ));
        }
        laneRows.sort(FLEET_ROW_NATURAL_COMPARATOR);

        List<FleetMatrixRow> mobileRows = new ArrayList<>();
        for (Map.Entry<String, List<MobileHourRollup>> entry : mobiles.entrySet()) {
            String uid = entry.getKey();
            List<MobileHourRollup> series = entry.getValue();
            if (series == null || series.isEmpty()) continue;
            MobileHourRollup latest = series.get(series.size() - 1);
            Severity activeSev = activeWorstByTarget.getOrDefault(uid, Severity.OK);
            List<String> states = new ArrayList<>(days.size());
            for (int i = 0; i < days.size(); i++) {
                states.add(i == days.size() - 1 ? activeSev.name() : Severity.OK.name());
            }
            mobileRows.add(new FleetMatrixRow(
                    uid,
                    BuiltInRuleHelpers.resolveMobileLabel(series, uid),
                    DiagnosticDomain.SENSORS.name(),
                    latest.equipmentFamily != null ? latest.equipmentFamily : "MOBILE_SPECTROSCOPIC",
                    null,
                    states
            ));
        }
        mobileRows.sort(FLEET_ROW_NATURAL_COMPARATOR);

        List<FleetMatrixRow> rows = new ArrayList<>(laneRows.size() + mobileRows.size() + 1);
        rows.addAll(laneRows);
        rows.addAll(mobileRows);

        if (!hostRollups.isEmpty()
                || activeWorstByTarget.containsKey("host:server")
                || activeWorstByTarget.containsKey("host:ups")) {
            Severity hostSev = Severity.max(
                    activeWorstByTarget.getOrDefault("host:server", Severity.OK),
                    activeWorstByTarget.getOrDefault("host:ups", Severity.OK)
            );
            List<String> states = new ArrayList<>(days.size());
            for (int i = 0; i < days.size(); i++) {
                states.add(i == days.size() - 1 ? hostSev.name() : Severity.OK.name());
            }
            rows.add(new FleetMatrixRow("host:server", "OSCAR Host Server", DiagnosticDomain.HOST.name(), "HOST_SERVER", null, states));
        }

        return new FleetMatrix(days, rows);
    }

    private static final java.util.Comparator<FleetMatrixRow> FLEET_ROW_NATURAL_COMPARATOR = (a, b) -> {
        int labelCmp = MaintenanceHandoffService.compareNaturalIgnoreCase(
                BuiltInRuleHelpers.safeStr(a.label()),
                BuiltInRuleHelpers.safeStr(b.label()));
        if (labelCmp != 0) {
            return labelCmp;
        }
        return MaintenanceHandoffService.compareNaturalIgnoreCase(
                BuiltInRuleHelpers.safeStr(a.targetUid()),
                BuiltInRuleHelpers.safeStr(b.targetUid()));
    };

    private static AdvisorGuidance resolveAdvisorGuidance(
            EquipmentDiagnosticAdvisorRegistry registry,
            String preferredAdvisorId,
            DiagnosticContext diagCtx
    ) {
        if (preferredAdvisorId != null && !preferredAdvisorId.isBlank()) {
            String targetId = preferredAdvisorId.trim();
            for (EquipmentDiagnosticAdvisor advisor : registry.advisors()) {
                if (targetId.equals(advisor.advisorId())) {
                    try {
                        Optional<AdvisorGuidance> g = advisor.advise(diagCtx);
                        if (g != null && g.isPresent()) {
                            return g.get();
                        }
                    } catch (RuntimeException ignored) {
                        // Fall back to standard registry resolution.
                    }
                    break;
                }
            }
        }
        return registry.advise(diagCtx);
    }

    static boolean isPerLaneSensorTarget(
            String domainRaw,
            String subsystemTypeRaw,
            String targetUid,
            String targetLabel
    ) {
        if (domainRaw == null || subsystemTypeRaw == null) {
            return false;
        }
        try {
            DiagnosticDomain domain = DiagnosticDomain.valueOf(domainRaw.trim().toUpperCase(Locale.ROOT));
            SubsystemType subsystemType = SubsystemType.valueOf(subsystemTypeRaw.trim().toUpperCase(Locale.ROOT));
            return isPerLaneSensorTarget(domain, subsystemType, targetUid, targetLabel);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    static boolean isPerLaneSensorTarget(
            DiagnosticDomain domain,
            SubsystemType subsystemType,
            String targetUid,
            String targetLabel
    ) {
        if (domain != DiagnosticDomain.SENSORS) {
            return false;
        }
        if (subsystemType == null
                || subsystemType == SubsystemType.MOBILE
                || subsystemType == SubsystemType.NETWORK
                || subsystemType == SubsystemType.STORAGE
                || subsystemType == SubsystemType.UPS) {
            return false;
        }
        if (targetUid == null || targetUid.isBlank()
                || targetLabel == null || targetLabel.isBlank()) {
            return false;
        }
        String uidLower = targetUid.trim().toLowerCase(Locale.ROOT);
        if (uidLower.startsWith("host:") || uidLower.startsWith("site:") || uidLower.startsWith("mobile:")) {
            return false;
        }
        String labelTrim = targetLabel.trim();
        if (labelTrim.startsWith("Site ") || "OSCAR Host Server".equalsIgnoreCase(labelTrim)) {
            return false;
        }
        return true;
    }

    private static DrilldownLinks buildDrilldownLinks(
            DiagnosticDomain domain,
            SubsystemType subsystemType,
            String targetUid,
            String targetLabel
    ) {
        if (!isPerLaneSensorTarget(domain, subsystemType, targetUid, targetLabel)) {
            return new DrilldownLinks(null, null);
        }
        String enc = URLEncoder.encode(targetLabel, StandardCharsets.UTF_8);
        return new DrilldownLinks("/lane-view?name=" + enc, "/event-log?lane=" + enc + "&status=Fault");
    }

    private static boolean isSnoozeExpired(String untilIso, Instant now) {
        Instant until = parseInstantOrNull(untilIso);
        return until == null || !now.isBefore(until);
    }

    private static Instant parseInstantOrNull(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(iso.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Severity parseSeverity(String raw) {
        if (raw == null) return Severity.OK;
        try {
            return Severity.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return Severity.OK;
        }
    }

    private static int stateSortRank(String state) {
        if (IndicatorState.ACTIVE.name().equals(state)) return 0;
        if (IndicatorState.DEFERRED_MAINTENANCE.name().equals(state)) return 1;
        if (IndicatorState.SNOOZED.name().equals(state)) return 2;
        if (IndicatorState.DISMISSED_AT_BASELINE.name().equals(state)) return 3;
        return 4;
    }

    static Map<String, Object> sanitizeScalarMetrics(Map<String, Object> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (key == null || key.isBlank() || val == null || INTERNAL_ADVISOR_ONLY_METRIC_KEYS.contains(key)) {
                continue;
            }
            if (val instanceof Boolean || val instanceof String) {
                out.put(key, val);
            } else if (val instanceof Double d) {
                if (Double.isFinite(d)) {
                    out.put(key, d == 0.0 ? 0.0 : d);
                }
            } else if (val instanceof Float f) {
                if (Float.isFinite(f)) {
                    out.put(key, f == 0.0f ? 0.0f : f);
                }
            } else if (val instanceof Number) {
                out.put(key, val);
            }
        }
        return out;
    }
}
