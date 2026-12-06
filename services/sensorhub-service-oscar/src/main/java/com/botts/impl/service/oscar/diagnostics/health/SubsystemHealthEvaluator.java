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
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.FaultTick;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.FleetMatrix;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.FleetMatrixRow;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneMonthSeasonalSummary;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileUnitSummary;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.SparklineSeries;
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

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Layer 1 Statistical &amp; Physics Diagnostic Evaluator orchestrating pluggable
 * {@link com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule} detectors via
 * {@link SubsystemAssessmentRegistry}, rainfall {@code Rn-222 -> Pb-214} washout suppression,
 * correlated multi-lane outage clustering, Smart Re-Arming acknowledgement state machine, and
 * Layer 2 {@link EquipmentDiagnosticAdvisorRegistry} enrichment.
 */
public final class SubsystemHealthEvaluator {

    private static final long RESOLVED_RETENTION_SECONDS = 90L * 86_400L;
    private static final long CORRELATED_DROP_WINDOW_MS = 3_000L;
    private static final long SIMULTANEOUS_TAMPER_WINDOW_MS = 30_000L;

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
        evaluatePowerLossTamperInternal(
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

    // =========================================================================
    // 1. Rainfall Washout (Rn-222 -> Pb-214)
    // =========================================================================
    public static List<TriggeredAssessment> evaluateWeatherRainfallRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long nowSec = ctx.evaluatedAtEpochSec();
        long window24hStart = nowSec - 86_400L;
        long latestRainHourSec = Long.MIN_VALUE;
        int rainAffectedLanes = 0;
        double maxPeakRisePct = 0.0;
        double maxDecayHours = 0.0;
        String rainSingleLaneUid = null;
        String rainSingleLaneLabel = null;
        String rainSingleFamily = "GENERIC_RPM";

        for (Map.Entry<String, List<LaneHourRollup>> entry : ctx.laneRollupsByUid().entrySet()) {
            String laneUid = entry.getKey();
            List<LaneHourRollup> series = entry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            Set<Long> rainHours = ctx.rainfallHoursForLane(laneUid);
            boolean hasRecentRain = false;
            for (Long h : rainHours) {
                if (h >= window24hStart) {
                    hasRecentRain = true;
                    if (h > latestRainHourSec) {
                        latestRainHourSec = h;
                    }
                }
            }
            if (hasRecentRain) {
                rainAffectedLanes++;
                rainSingleLaneUid = laneUid;
                LaneHourRollup latest = series.get(series.size() - 1);
                rainSingleLaneLabel = safeLabel(latest.laneLabel, laneUid);
                rainSingleFamily = safeFamily(latest.equipmentFamily);

                int n = series.size();
                int idx = 0;
                while (idx < n) {
                    LaneHourRollup cur = series.get(idx);
                    if (cur == null || !rainHours.contains(cur.bucketHourEpochSec)) {
                        idx++;
                        continue;
                    }
                    int startIdx = idx;
                    double peakGamma = cur.gammaBgMean;
                    boolean touchesRecent = cur.bucketHourEpochSec >= window24hStart;
                    long startSec = cur.bucketHourEpochSec;
                    long endSec = cur.bucketHourEpochSec;
                    int j = idx + 1;
                    while (j < n) {
                        LaneHourRollup nxt = series.get(j);
                        if (nxt == null || !rainHours.contains(nxt.bucketHourEpochSec)) {
                            break;
                        }
                        if (nxt.gammaBgMean > peakGamma) {
                            peakGamma = nxt.gammaBgMean;
                        }
                        if (nxt.bucketHourEpochSec >= window24hStart) {
                            touchesRecent = true;
                        }
                        endSec = nxt.bucketHourEpochSec;
                        j++;
                    }
                    if (touchesRecent) {
                        List<Double> preGamma = new ArrayList<>();
                        for (int back = startIdx - 1; back >= 0 && preGamma.size() < 6; back--) {
                            LaneHourRollup prev = series.get(back);
                            if (prev != null && prev.gammaSampleCount > 0L && prev.gammaBgMean > 0.0
                                    && !rainHours.contains(prev.bucketHourEpochSec)) {
                                preGamma.add(prev.gammaBgMean);
                            }
                        }
                        if (preGamma.isEmpty()) {
                            for (LaneHourRollup r : series) {
                                if (r != null && r.gammaSampleCount > 0L && r.gammaBgMean > 0.0
                                        && !rainHours.contains(r.bucketHourEpochSec)) {
                                    preGamma.add(r.gammaBgMean);
                                }
                            }
                        }
                        if (!preGamma.isEmpty()) {
                            double baseG = PeerBaselineNormalizer.median(preGamma);
                            if (baseG > 0.0) {
                                double risePct = Math.max(0.0, ((peakGamma - baseG) / baseG) * 100.0);
                                if (risePct > maxPeakRisePct) {
                                    maxPeakRisePct = risePct;
                                }
                            }
                        }
                        double eventHours = Math.max(1.0, ((endSec - startSec) / 3600.0) + 1.0);
                        if (eventHours > maxDecayHours) {
                            maxDecayHours = eventHours;
                        }
                    }
                    idx = j;
                }
            }
        }

        if (rainAffectedLanes <= 0) {
            return List.of();
        }
        String targetUid = rainAffectedLanes >= 2 ? "site:weather" : rainSingleLaneUid;
        String targetLabel = rainAffectedLanes >= 2 ? "Site Weather (Rainfall Washout)" : rainSingleLaneLabel;
        String family = rainAffectedLanes >= 2 ? dominantPortalFamily(ctx.laneRollupsByUid()) : rainSingleFamily;
        String lastIso = Instant.ofEpochSecond(latestRainHourSec).toString();
        String summary = String.format(Locale.US,
                "All gamma detectors across %d lane(s) rose in concert (>=15%%) with flat neutron counts and a characteristic ~2-4h Pb-214 rainfall washout decay tail.",
                rainAffectedLanes);

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("affectedLanesCount", rainAffectedLanes);
        metrics.put("peakRisePct", SubsystemHealthModels.round1(maxPeakRisePct));
        metrics.put("decayHours", SubsystemHealthModels.round1(maxDecayHours));

        return List.of(new TriggeredAssessment(
                DtcCode.DIAG_WEATHER_RAINFALL,
                Severity.ADVISORY,
                targetUid,
                targetLabel,
                null,
                family,
                null,
                rainAffectedLanes,
                1,
                rainAffectedLanes,
                summary,
                metrics,
                rainSingleLaneUid != null ? ctx.buildGammaSparkline(ctx.laneRollupsByUid().get(rainSingleLaneUid), 48) : null,
                List.of(lastIso),
                ruleId,
                ruleVersion,
                null
        ));
    }

    static Set<Long> identifyRainfallHours(List<LaneHourRollup> series) {
        return detectRainfallWashoutHours(series, 1.15, 0.10);
    }

    static Set<Long> detectRainfallWashoutHours(List<LaneHourRollup> series) {
        return detectRainfallWashoutHours(series, 1.15, 0.10);
    }

    static Set<Long> detectRainfallWashoutHours(
            List<LaneHourRollup> series,
            double riseFactor,
            double neutronFlatToleranceFrac
    ) {
        Set<Long> rainHours = new HashSet<>();
        if (series == null || series.size() < 4) {
            return rainHours;
        }
        int n = series.size();
        int i = 0;
        while (i < n) {
            LaneHourRollup cur = series.get(i);
            if (cur == null || cur.gammaSampleCount <= 0L || cur.gammaBgMean <= 0.0) {
                i++;
                continue;
            }
            // Pre-event baseline from up to 6 preceding non-rain hours
            List<Double> preGamma = new ArrayList<>();
            List<Double> preNeutron = new ArrayList<>();
            double[] preChSum = new double[4];
            int preChCnt = 0;
            for (int back = i - 1; back >= 0 && preGamma.size() < 6; back--) {
                LaneHourRollup prev = series.get(back);
                if (prev == null || prev.gammaSampleCount <= 0L || rainHours.contains(prev.bucketHourEpochSec)) {
                    continue;
                }
                preGamma.add(prev.gammaBgMean);
                if (prev.neutronSampleCount > 0L) {
                    preNeutron.add(prev.neutronBgMean);
                }
                if (hasValid4Channels(prev.gammaChannelMeans)) {
                    for (int c = 0; c < 4; c++) {
                        preChSum[c] += prev.gammaChannelMeans[c];
                    }
                    preChCnt++;
                }
            }
            if (preGamma.size() < 2) {
                i++;
                continue;
            }
            double baseG = PeerBaselineNormalizer.median(preGamma);
            double baseN = preNeutron.isEmpty() ? 0.0 : PeerBaselineNormalizer.median(preNeutron);
            if (baseG <= 0.0) {
                i++;
                continue;
            }

            if (isConcertedGammaRiseWithFlatNeutron(cur, baseG, baseN, preChSum, preChCnt, riseFactor, neutronFlatToleranceFrac)) {
                // Collect contiguous elevated / decay tail up to 8 hours
                List<Integer> eventIndices = new ArrayList<>();
                eventIndices.add(i);
                double peakVal = cur.gammaBgMean;
                int j = i + 1;
                boolean decayedBack = false;
                while (j < n && eventIndices.size() < 8) {
                    LaneHourRollup next = series.get(j);
                    if (next == null || next.gammaSampleCount <= 0L) {
                        break;
                    }
                    boolean neutronFlat = isNeutronFlat(next, baseN, neutronFlatToleranceFrac);
                    if (!neutronFlat) {
                        break;
                    }
                    if (next.gammaBgMean >= baseG * 1.05) {
                        if (next.gammaBgMean > peakVal) {
                            peakVal = next.gammaBgMean;
                        }
                        // Ensure all channels remain cohesive if channel data present
                        if (preChCnt > 0 && hasValid4Channels(next.gammaChannelMeans)
                                && !channelsCohesive(next.gammaChannelMeans, preChSum, preChCnt, 1.02)) {
                            break;
                        }
                        eventIndices.add(j);
                        j++;
                    } else {
                        decayedBack = true;
                        break;
                    }
                }
                // Distinguish genuine rainfall washout (decays back within ~2-6h OR is currently ongoing
                // at the tail of the series within <=4h) from a permanent baseline step drift (>8h flat plateau).
                boolean ongoingTail = (j == n && eventIndices.size() <= 4);
                boolean hasDecayTail = false;
                if (eventIndices.size() >= 2) {
                    double lastVal = series.get(eventIndices.get(eventIndices.size() - 1)).gammaBgMean;
                    hasDecayTail = lastVal < peakVal * 0.96 || decayedBack;
                }
                if (decayedBack || (ongoingTail && (hasDecayTail || eventIndices.size() <= 3))) {
                    for (int idx : eventIndices) {
                        rainHours.add(series.get(idx).bucketHourEpochSec);
                    }
                    i = j;
                    continue;
                }
            }
            i++;
        }
        return rainHours;
    }

    private static boolean isConcertedGammaRiseWithFlatNeutron(
            LaneHourRollup cur,
            double baseG,
            double baseN,
            double[] preChSum,
            int preChCnt,
            double riseFactor,
            double neutronFlatToleranceFrac
    ) {
        if (cur.gammaBgMean < baseG * riseFactor) {
            return false;
        }
        if (!isNeutronFlat(cur, baseN, neutronFlatToleranceFrac)) {
            return false;
        }
        if (preChCnt > 0 && hasValid4Channels(cur.gammaChannelMeans)) {
            return channelsCohesive(cur.gammaChannelMeans, preChSum, preChCnt, 1.10);
        }
        return true;
    }

    private static boolean channelsCohesive(double[] curCh, double[] preChSum, int preChCnt, double minRatio) {
        double minR = Double.POSITIVE_INFINITY;
        double maxR = 0.0;
        for (int c = 0; c < 4; c++) {
            double preAvg = preChSum[c] / preChCnt;
            if (preAvg <= 0.0) {
                return false;
            }
            double r = curCh[c] / preAvg;
            if (r < minR) minR = r;
            if (r > maxR) maxR = r;
        }
        return minR >= minRatio && (maxR / Math.max(1e-6, minR)) <= 1.35;
    }

    private static boolean isNeutronFlat(LaneHourRollup r, double baseN, double toleranceFrac) {
        if (r.neutronSampleCount <= 0L) {
            return true;
        }
        double delta = Math.abs(r.neutronBgMean - baseN);
        if (baseN <= 0.5) {
            return delta <= 0.4;
        }
        return (delta / baseN) < toleranceFrac;
    }

    // =========================================================================
    // 2. DIAG-GAMMA-DIURNAL
    // =========================================================================
    public static List<TriggeredAssessment> evaluateGammaDiurnalRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long window7dStart = ctx.evaluatedAtEpochSec() - (7L * 86_400L);
        double thresholdPct = ctx.paramDouble(
                ruleId, "diurnalAmplitudeThresholdPct",
                ctx.config().effectiveDiurnalAmplitudeThresholdPct(), 5.0, 80.0);
        int minConsecDays = ctx.paramInt(ruleId, "minConsecutiveDays", 3, 1, 7);
        int minFlaggedDays = ctx.paramInt(ruleId, "minFlaggedDays", 5, 1, 7);
        PeerBaselineResult peerBaseline = ctx.peerBaseline();

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> laneEntry : ctx.laneRollupsByUid().entrySet()) {
            String laneUid = laneEntry.getKey();
            List<LaneHourRollup> series = laneEntry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            LaneHourRollup latest = series.get(series.size() - 1);
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String family = safeFamily(latest.equipmentFamily);
            String driverModel = latest.driverModel;
            String opView = latest.operationalView;
            Set<Long> rainHours = ctx.rainfallHoursForLane(laneUid);

            TreeMap<LocalDate, List<LaneHourRollup>> byDay = new TreeMap<>();
            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window7dStart || r.gammaSampleCount <= 0L || r.gammaBgMean <= 0.0) {
                    continue;
                }
                if (rainHours.contains(r.bucketHourEpochSec)) {
                    continue;
                }
                LocalDate d = Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC).toLocalDate();
                byDay.computeIfAbsent(d, k -> new ArrayList<>()).add(r);
            }
            if (byDay.size() < Math.min(3, minConsecDays)) {
                continue;
            }

            int flaggedDays = 0;
            int consec = 0;
            int maxConsec = 0;
            double maxSwingPct = 0.0;
            double maxPeerRatio = 0.0;
            double[] maxChannelSwing = new double[4];
            List<Integer> peakHours = new ArrayList<>();
            List<String> peakTimestamps = new ArrayList<>();

            for (Map.Entry<LocalDate, List<LaneHourRollup>> entry : byDay.entrySet()) {
                List<LaneHourRollup> dayRows = entry.getValue();
                if (dayRows.size() < 12) {
                    consec = 0;
                    continue;
                }
                double sum = 0.0;
                double maxVal = 0.0;
                LaneHourRollup peakRow = null;
                double[] chSum = new double[4];
                double[] chMax = new double[4];
                int chValidHours = 0;

                for (LaneHourRollup r : dayRows) {
                    sum += r.gammaBgMean;
                    if (r.gammaBgMean > maxVal) {
                        maxVal = r.gammaBgMean;
                        peakRow = r;
                    }
                    if (hasValid4Channels(r.gammaChannelMeans)) {
                        chValidHours++;
                        for (int c = 0; c < 4; c++) {
                            chSum[c] += r.gammaChannelMeans[c];
                            if (r.gammaChannelMeans[c] > chMax[c]) {
                                chMax[c] = r.gammaChannelMeans[c];
                            }
                        }
                    }
                }
                double dayMean = sum / dayRows.size();
                double laneSwingPct = dayMean > 0.0 ? ((maxVal - dayMean) / dayMean) * 100.0 : 0.0;
                double chWorstSwing = 0.0;
                if (chValidHours >= 12) {
                    for (int c = 0; c < 4; c++) {
                        double cm = chSum[c] / chValidHours;
                        if (cm > 0.0) {
                            double sw = ((chMax[c] - cm) / cm) * 100.0;
                            if (sw > chWorstSwing) chWorstSwing = sw;
                            if (sw > maxChannelSwing[c]) maxChannelSwing[c] = sw;
                        }
                    }
                }
                double effectiveSwing = Math.max(laneSwingPct, chWorstSwing);
                Double siteMedAmp = peerBaseline.siteMedianDiurnalAmplitudeByDate().get(entry.getKey().toString());
                double peerRatio = (PeerBaselineNormalizer.PEER_MODE_SITE_MEDIAN.equals(peerBaseline.peerMode())
                        && siteMedAmp != null && siteMedAmp >= 1.0)
                        ? effectiveSwing / siteMedAmp
                        : 0.0;

                boolean dayTriggered = effectiveSwing > thresholdPct
                        || (peerRatio >= 3.0 && effectiveSwing >= 10.0);
                if (dayTriggered) {
                    flaggedDays++;
                    consec++;
                    if (consec > maxConsec) maxConsec = consec;
                    if (effectiveSwing > maxSwingPct) maxSwingPct = effectiveSwing;
                    if (peerRatio > maxPeerRatio) maxPeerRatio = peerRatio;
                    if (peakRow != null) {
                        int hUtc = Instant.ofEpochSecond(peakRow.bucketHourEpochSec).atZone(ZoneOffset.UTC).getHour();
                        peakHours.add(hUtc);
                        peakTimestamps.add(SubsystemHealthModels.hourIso(peakRow.bucketHourEpochSec));
                    }
                } else {
                    consec = 0;
                }
            }

            if (maxConsec >= minConsecDays || flaggedDays >= minFlaggedDays) {
                int minPk = peakHours.stream().min(Integer::compareTo).orElse(15);
                int maxPk = peakHours.stream().max(Integer::compareTo).orElse(17);
                List<String> chNotes = new ArrayList<>();
                List<String> chIds = new ArrayList<>();
                for (int c = 0; c < 4; c++) {
                    if (maxChannelSwing[c] > thresholdPct) {
                        chIds.add("g" + (c + 1));
                        chNotes.add(String.format(Locale.US, "g%d (%.0f%% swing)", c + 1, maxChannelSwing[c]));
                    }
                }
                String peerClause = maxPeerRatio >= 1.5
                        ? String.format(Locale.US, " (%.1fx site median)", maxPeerRatio)
                        : "";
                String peakWindowUtc = String.format(Locale.US, "%02d:00-%02d:00", minPk, maxPk);
                String observed = String.format(Locale.US,
                        "Gamma background diurnal amplitude is %.1f%% of mean%s over %d of the last %d days, peaking %02d:00-%02d:00 UTC.",
                        maxSwingPct, peerClause, flaggedDays, byDay.size(), minPk, maxPk);
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("maxSwingPct", SubsystemHealthModels.round1(maxSwingPct));
                metrics.put("peerRatio", SubsystemHealthModels.round2(maxPeerRatio));
                metrics.put("flaggedDays", flaggedDays);
                metrics.put("windowDays", byDay.size());
                metrics.put("peakWindowUtc", peakWindowUtc);
                if (!chIds.isEmpty()) {
                    metrics.put("affectedChannelIds", String.join(", ", chIds));
                }
                if (!chNotes.isEmpty()) {
                    metrics.put("affectedChannels", "Detector(s) " + String.join(" and ", chNotes));
                }
                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_GAMMA_DIURNAL,
                        Severity.MAINTENANCE,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        flaggedDays,
                        7,
                        SubsystemHealthModels.round2(maxSwingPct),
                        observed,
                        metrics,
                        ctx.buildGammaSparkline(series, 72),
                        tailList(peakTimestamps, 8),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }

    // =========================================================================
    // 3. DIAG-GAMMA-DRIFT (14d Page-Hinkley step + 60-180d peer-normalized slow ramp)
    // =========================================================================
    public static List<TriggeredAssessment> evaluateGammaDriftRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long nowSec = ctx.evaluatedAtEpochSec();
        long window14dStart = nowSec - (14L * 86_400L);
        long window180dStart = nowSec - (180L * 86_400L);

        double shortTermShiftThresholdPct = ctx.paramDouble(ruleId, "shortTermShiftThresholdPct", 15.0, 5.0, 60.0);
        double maintenanceShiftThresholdPct = ctx.paramDouble(ruleId, "maintenanceShiftThresholdPct", 25.0, 10.0, 80.0);
        double longTermRampThresholdPct = ctx.paramDouble(ruleId, "longTermRampThresholdPct", 8.0, 3.0, 40.0);
        int longTermMinCleanDays = ctx.paramInt(ruleId, "longTermMinCleanDays", 45, 30, 150);

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> laneEntry : ctx.laneRollupsByUid().entrySet()) {
            String laneUid = laneEntry.getKey();
            List<LaneHourRollup> series = laneEntry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            LaneHourRollup latest = series.get(series.size() - 1);
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String family = safeFamily(latest.equipmentFamily);
            String driverModel = latest.driverModel;
            String opView = latest.operationalView;
            Set<Long> rainHours = ctx.rainfallHoursForLane(laneUid);
            SparklineSeries sparkline = ctx.buildGammaSparkline(series, 72);

            TriggeredAssessment shortTerm = evaluateShortTermGammaDrift(
                    laneUid, laneLabel, opView, family, driverModel,
                    series, rainHours, ctx.peerBaseline(), ctx.tamperEvents(), window14dStart,
                    shortTermShiftThresholdPct, maintenanceShiftThresholdPct,
                    sparkline, ruleId, ruleVersion);
            if (shortTerm != null) {
                out.add(shortTerm);
                continue;
            }

            TriggeredAssessment longTerm = evaluateLongTermGammaRamp(
                    laneUid, laneLabel, opView, family, driverModel,
                    series, rainHours, ctx.peerBaseline(), window180dStart,
                    longTermRampThresholdPct, longTermMinCleanDays,
                    sparkline, ruleId, ruleVersion);
            if (longTerm != null) {
                out.add(longTerm);
            }
        }
        return out;
    }

    private static TriggeredAssessment evaluateShortTermGammaDrift(
            String laneUid,
            String laneLabel,
            String opView,
            String family,
            String driverModel,
            List<LaneHourRollup> series,
            Set<Long> rainHours,
            PeerBaselineResult peerBaseline,
            List<TamperEvent> tamperEvents,
            long window14dStart,
            double shortTermShiftThresholdPct,
            double maintenanceShiftThresholdPct,
            SparklineSeries sparkline,
            String ruleId,
            String ruleVersion
    ) {
        List<LaneHourRollup> clean = new ArrayList<>();
        for (LaneHourRollup r : series) {
            if (r.bucketHourEpochSec >= window14dStart && r.gammaSampleCount > 0L && r.gammaBgMean > 0.0
                    && !rainHours.contains(r.bucketHourEpochSec)) {
                clean.add(r);
            }
        }
        if (clean.size() < 36) {
            return null;
        }
        long latestHour = clean.get(clean.size() - 1).bucketHourEpochSec;
        long recentCutoff = latestHour - (23L * 3600L);

        boolean usePeerNorm = peerBaseline != null
                && PeerBaselineNormalizer.PEER_MODE_SITE_MEDIAN.equals(peerBaseline.peerMode());
        List<Double> baseVals = new ArrayList<>();
        List<Double> recentVals = new ArrayList<>();
        List<Double> basePeerRatios = usePeerNorm ? new ArrayList<>() : List.of();
        List<Double> recentPeerRatios = usePeerNorm ? new ArrayList<>() : List.of();
        for (LaneHourRollup r : clean) {
            if (r.bucketHourEpochSec < recentCutoff) {
                baseVals.add(r.gammaBgMean);
                if (usePeerNorm) {
                    PeerBaselineNormalizer.PeerEnvelopePoint pt =
                            peerBaseline.siteEnvelopeByHour().get(r.bucketHourEpochSec);
                    if (pt != null && pt.laneCount() >= 2 && pt.p50() > 0.0) {
                        basePeerRatios.add(r.gammaBgMean / pt.p50());
                    }
                }
            } else {
                recentVals.add(r.gammaBgMean);
                if (usePeerNorm) {
                    PeerBaselineNormalizer.PeerEnvelopePoint pt =
                            peerBaseline.siteEnvelopeByHour().get(r.bucketHourEpochSec);
                    if (pt != null && pt.laneCount() >= 2 && pt.p50() > 0.0) {
                        recentPeerRatios.add(r.gammaBgMean / pt.p50());
                    }
                }
            }
        }
        if (baseVals.size() < 12 || recentVals.size() < 20) {
            return null;
        }
        double baseMed = PeerBaselineNormalizer.median(baseVals);
        double recentMed = PeerBaselineNormalizer.median(recentVals);
        if (baseMed <= 0.0) {
            return null;
        }
        double signedShiftPct = ((recentMed - baseMed) / baseMed) * 100.0;
        double absShiftPct = Math.abs(signedShiftPct);
        if (absShiftPct < shortTermShiftThresholdPct) {
            return null;
        }

        // Suppress site-wide environmental/baseline shifts when lane tracks the site peer median
        if (usePeerNorm && basePeerRatios.size() >= 12 && recentPeerRatios.size() >= 20) {
            double basePeerMed = PeerBaselineNormalizer.median(basePeerRatios);
            double recentPeerMed = PeerBaselineNormalizer.median(recentPeerRatios);
            if (basePeerMed > 0.0) {
                double peerRatioShiftPct = ((recentPeerMed - basePeerMed) / basePeerMed) * 100.0;
                if (Math.abs(peerRatioShiftPct) < shortTermShiftThresholdPct * 0.60) {
                    return null;
                }
            }
        }

        // Verify shift is sustained across >=75% of recent 24h (not a short spike)
        double consistencyFloorPct = Math.min(10.0, shortTermShiftThresholdPct * 0.67);
        int consistentHours = 0;
        for (double v : recentVals) {
            double pct = ((v - baseMed) / baseMed) * 100.0;
            if ((signedShiftPct > 0 && pct >= consistencyFloorPct) || (signedShiftPct < 0 && pct <= -consistencyFloorPct)) {
                consistentHours++;
            }
        }
        if (consistentHours < (int) Math.ceil(recentVals.size() * 0.75)) {
            return null;
        }

        // Two-sided Page-Hinkley onset localization to check for preceding cabinet tamper within 6h
        long onsetHourSec = locatePageHinkleyOnset(clean, baseMed, signedShiftPct > 0);
        boolean postTamper = hasTamperPreceding(laneUid, onsetHourSec, series, tamperEvents, 6L * 3600L);

        boolean peerNormalizedShortTerm = usePeerNorm && basePeerRatios.size() >= 12 && recentPeerRatios.size() >= 20;
        Set<LocalDate> cleanDates = new HashSet<>();
        for (LaneHourRollup r : clean) {
            cleanDates.add(Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC).toLocalDate());
        }
        Severity sev = absShiftPct >= maintenanceShiftThresholdPct ? Severity.MAINTENANCE : Severity.ADVISORY;
        String dir = signedShiftPct >= 0 ? "increased" : "decreased";
        String observed = String.format(Locale.US,
                "Gamma background baseline %s by %.1f%% (from %.1f to %.1f cps) sustained across >=24h%s.",
                dir, absShiftPct, baseMed, recentMed,
                postTamper ? " following a cabinet tamper event within 6 hours prior" : "");
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("shiftPct", SubsystemHealthModels.round1(signedShiftPct));
        metrics.put("baselineMean", SubsystemHealthModels.round1(baseMed));
        metrics.put("recentMean", SubsystemHealthModels.round1(recentMed));
        metrics.put("postTamper", postTamper);
        metrics.put("longTermSlowRamp", false);
        metrics.put("peerNormalized", peerNormalizedShortTerm);
        metrics.put("cleanDays", cleanDates.size());
        metrics.put("onsetUtc", SubsystemHealthModels.hourIso(onsetHourSec));

        return new TriggeredAssessment(
                DtcCode.DIAG_GAMMA_DRIFT,
                sev,
                laneUid,
                laneLabel,
                opView,
                family,
                driverModel,
                recentVals.size(),
                14,
                SubsystemHealthModels.round2(absShiftPct),
                observed,
                metrics,
                sparkline,
                List.of(SubsystemHealthModels.hourIso(onsetHourSec)),
                ruleId,
                ruleVersion,
                null
        );
    }

    /**
     * Multi-month (60-180d) peer-normalized gradual PMT/HV aging ramp detector:
     * triggers when a lane has >= {@code minCleanDays} (default 45) clean non-rainfall days,
     * trailing 7-day peer-normalized median diverges from earliest 7-day peer-normalized median
     * by >= {@code rampThresholdPct} (default 8.0%), and the last 4 fortnightly medians trend
     * monotonically in the same direction (excluding rainstorms and oscillatory noise).
     */
    private static TriggeredAssessment evaluateLongTermGammaRamp(
            String laneUid,
            String laneLabel,
            String opView,
            String family,
            String driverModel,
            List<LaneHourRollup> series,
            Set<Long> rainHours,
            PeerBaselineResult peerBaseline,
            long window180dStart,
            double rampThresholdPct,
            int minCleanDays,
            SparklineSeries sparkline,
            String ruleId,
            String ruleVersion
    ) {
        boolean usePeerNorm = peerBaseline != null
                && PeerBaselineNormalizer.PEER_MODE_SITE_MEDIAN.equals(peerBaseline.peerMode());

        TreeMap<LocalDate, List<Double>> normByDay = new TreeMap<>();
        TreeMap<LocalDate, List<Double>> rawByDay = new TreeMap<>();
        int peerNormSamples = 0;

        for (LaneHourRollup r : series) {
            if (r.bucketHourEpochSec < window180dStart
                    || r.gammaSampleCount <= 0L
                    || r.gammaBgMean <= 0.0
                    || rainHours.contains(r.bucketHourEpochSec)) {
                continue;
            }
            double val = r.gammaBgMean;
            if (usePeerNorm) {
                PeerBaselineNormalizer.PeerEnvelopePoint pt =
                        peerBaseline.siteEnvelopeByHour().get(r.bucketHourEpochSec);
                if (pt != null && pt.laneCount() >= 2 && pt.p50() > 0.0) {
                    val = r.gammaBgMean / pt.p50();
                    peerNormSamples++;
                } else {
                    continue;
                }
            }
            LocalDate d = Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC).toLocalDate();
            normByDay.computeIfAbsent(d, k -> new ArrayList<>()).add(val);
            rawByDay.computeIfAbsent(d, k -> new ArrayList<>()).add(r.gammaBgMean);
        }

        if (normByDay.size() < minCleanDays) {
            return null;
        }
        LocalDate earliestDay = normByDay.firstKey();
        LocalDate latestDay = normByDay.lastKey();
        int spanDays = (int) ChronoUnit.DAYS.between(earliestDay, latestDay) + 1;
        if (spanDays < minCleanDays) {
            return null;
        }

        LocalDate earlyEnd = earliestDay.plusDays(6);
        LocalDate lateStart = latestDay.minusDays(6);
        List<Double> earlyNormVals = new ArrayList<>();
        List<Double> lateNormVals = new ArrayList<>();
        List<Double> earlyRawVals = new ArrayList<>();
        List<Double> lateRawVals = new ArrayList<>();
        for (Map.Entry<LocalDate, List<Double>> e : normByDay.entrySet()) {
            LocalDate d = e.getKey();
            if (!d.isAfter(earlyEnd)) {
                earlyNormVals.addAll(e.getValue());
                earlyRawVals.addAll(rawByDay.getOrDefault(d, List.of()));
            }
            if (!d.isBefore(lateStart)) {
                lateNormVals.addAll(e.getValue());
                lateRawVals.addAll(rawByDay.getOrDefault(d, List.of()));
            }
        }
        if (earlyNormVals.size() < 3 || lateNormVals.size() < 3) {
            return null;
        }

        double earlyMed = PeerBaselineNormalizer.median(earlyNormVals);
        double lateMed = PeerBaselineNormalizer.median(lateNormVals);
        if (earlyMed <= 0.0) {
            return null;
        }
        double signedShiftPct = ((lateMed - earlyMed) / earlyMed) * 100.0;
        double absShiftPct = Math.abs(signedShiftPct);
        if (absShiftPct < rampThresholdPct) {
            return null;
        }

        // Divide the active multi-month observation span (45..180d) into 4 contiguous quartile buckets
        // so both 60-day and 180-day linear PMT/HV aging ramps capture ~75% of total drift across q0..q3
        // while rejecting step-only shifts (q2 flat) and oscillatory/seasonal noise (reversals).
        int bucketDays = Math.max(10, spanDays / 4);
        LocalDate f3Start = latestDay.minusDays(bucketDays - 1L);
        LocalDate f2Start = f3Start.minusDays(bucketDays);
        LocalDate f1Start = f2Start.minusDays(bucketDays);
        LocalDate f0Start = earliestDay;

        @SuppressWarnings("unchecked")
        List<Double>[] buckets = new List[]{new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()};
        for (Map.Entry<LocalDate, List<Double>> e : normByDay.entrySet()) {
            LocalDate d = e.getKey();
            if (d.isBefore(f0Start)) {
                continue;
            }
            if (!d.isBefore(f3Start)) {
                buckets[3].addAll(e.getValue());
            } else if (!d.isBefore(f2Start)) {
                buckets[2].addAll(e.getValue());
            } else if (!d.isBefore(f1Start)) {
                buckets[1].addAll(e.getValue());
            } else {
                buckets[0].addAll(e.getValue());
            }
        }
        double[] fortMed = new double[4];
        for (int b = 0; b < 4; b++) {
            if (buckets[b].isEmpty()) {
                return null;
            }
            fortMed[b] = PeerBaselineNormalizer.median(buckets[b]);
        }

        double dirSign = signedShiftPct > 0.0 ? 1.0 : -1.0;
        int monotonicSteps = 0;
        double maxReversalPct = 0.0;
        for (int b = 0; b < 3; b++) {
            double stepSigned = (fortMed[b + 1] - fortMed[b]) * dirSign;
            if (stepSigned > 0.0) {
                monotonicSteps++;
            } else {
                double revPct = (Math.abs(stepSigned) / earlyMed) * 100.0;
                if (revPct > maxReversalPct) {
                    maxReversalPct = revPct;
                }
            }
        }

        // Require >=3 of the 4 fortnightly medians trending monotonically (>=2 of 3 consecutive steps in drift direction),
        // minimal reversal noise, and progressive divergence present before the final fortnight.
        double fort2DevPct = ((fortMed[2] - earlyMed) * dirSign / earlyMed) * 100.0;
        double fort3DevPct = ((fortMed[3] - earlyMed) * dirSign / earlyMed) * 100.0;
        double trailingFourFortProgressPct = ((fortMed[3] - fortMed[0]) * dirSign / earlyMed) * 100.0;
        if (monotonicSteps < 2
                || maxReversalPct > Math.max(2.0, absShiftPct * 0.20)
                || fort2DevPct < rampThresholdPct * 0.35
                || fort3DevPct < rampThresholdPct * 0.65
                || trailingFourFortProgressPct < rampThresholdPct * 0.35) {
            return null;
        }

        Severity sev = absShiftPct >= 15.0 ? Severity.MAINTENANCE : Severity.ADVISORY;
        String dirWord = signedShiftPct >= 0.0 ? "drifted upward" : "drifted downward";
        double earlyRawMed = PeerBaselineNormalizer.median(earlyRawVals);
        double lateRawMed = PeerBaselineNormalizer.median(lateRawVals);
        String basisText = (usePeerNorm && peerNormSamples > 0) ? "peer-normalized gamma baseline" : "gamma baseline";
        String observed = String.format(Locale.US,
                "Gradual multi-month PMT/HV aging drift: %s %s by %.1f%% over %d clean days (%.1f to %.1f cps; %d/3 quartile trend intervals monotonic).",
                basisText, dirWord, absShiftPct, normByDay.size(), earlyRawMed, lateRawMed, monotonicSteps);

        List<Double> fortMedList = new ArrayList<>(4);
        for (double v : fortMed) {
            fortMedList.add(SubsystemHealthModels.round3(v));
        }
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("shiftPct", SubsystemHealthModels.round1(signedShiftPct));
        metrics.put("baselineMean", SubsystemHealthModels.round1(earlyRawMed));
        metrics.put("recentMean", SubsystemHealthModels.round1(lateRawMed));
        metrics.put("postTamper", false);
        metrics.put("longTermSlowRamp", true);
        metrics.put("peerNormalized", usePeerNorm && peerNormSamples > 0);
        metrics.put("cleanDays", normByDay.size());
        metrics.put("onsetUtc", earliestDay.atStartOfDay().toInstant(ZoneOffset.UTC).toString());
        metrics.put("monotonicFortnightlySteps", monotonicSteps);
        metrics.put("fortnightlyMedians", fortMedList);

        return new TriggeredAssessment(
                DtcCode.DIAG_GAMMA_DRIFT,
                sev,
                laneUid,
                laneLabel,
                opView,
                family,
                driverModel,
                normByDay.size(),
                Math.min(180, spanDays),
                SubsystemHealthModels.round2(absShiftPct),
                observed,
                metrics,
                sparkline,
                List.of(latestDay.atStartOfDay().toInstant(ZoneOffset.UTC).toString()),
                ruleId,
                ruleVersion,
                null
        );
    }

    private static long locatePageHinkleyOnset(List<LaneHourRollup> clean, double baseMed, boolean positiveShift) {
        double delta = baseMed * 0.05;
        double cum = 0.0;
        double extremum = 0.0;
        long extremumHour = clean.get(0).bucketHourEpochSec;
        for (LaneHourRollup r : clean) {
            double diff = positiveShift ? (r.gammaBgMean - baseMed - delta) : (baseMed - r.gammaBgMean - delta);
            cum += diff;
            if (cum < extremum) {
                extremum = cum;
                extremumHour = r.bucketHourEpochSec;
            }
        }
        return extremumHour;
    }

    private static boolean hasTamperPreceding(
            String laneUid,
            long onsetSec,
            List<LaneHourRollup> series,
            List<TamperEvent> tamperEvents,
            long lookbackSec
    ) {
        long minSec = onsetSec - lookbackSec;
        long maxSec = onsetSec + 3600L;
        for (TamperEvent te : tamperEvents) {
            if (laneUid.equals(te.laneUid())) {
                long tSec = te.epochMillis() / 1000L;
                if (tSec >= minSec && tSec <= maxSec) {
                    return true;
                }
            }
        }
        for (LaneHourRollup r : series) {
            if (r.bucketHourEpochSec >= minSec && r.bucketHourEpochSec <= maxSec && r.tamperTransitionCount > 0) {
                return true;
            }
        }
        return false;
    }

    // =========================================================================
    // 4. DIAG-GAMMA-ALIGNMENT (>20% single detector or pillar divergence >=12h)
    // =========================================================================
    public static List<TriggeredAssessment> evaluateGammaAlignmentRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long window24hStart = ctx.evaluatedAtEpochSec() - 86_400L;
        double thresholdPct = ctx.paramDouble(
                ruleId, "gammaAlignmentDivergencePct",
                ctx.config().effectiveGammaAlignmentDivergencePct(), 5.0, 75.0);
        double thresholdFrac = thresholdPct / 100.0;
        int minDivergentHours = ctx.paramInt(ruleId, "minDivergentHours24h", 12, 3, 24);

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> laneEntry : ctx.laneRollupsByUid().entrySet()) {
            String laneUid = laneEntry.getKey();
            List<LaneHourRollup> series = laneEntry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            LaneHourRollup latest = series.get(series.size() - 1);
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String family = safeFamily(latest.equipmentFamily);
            String driverModel = latest.driverModel;
            String opView = latest.operationalView;
            Set<Long> rainHours = ctx.rainfallHoursForLane(laneUid);

            int[] chDivergentHours = new int[4];
            double[] chMaxDivPct = new double[4];
            int pillarDivergentHours = 0;
            double pillarMaxDivPct = 0.0;

            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window24hStart || rainHours.contains(r.bucketHourEpochSec)) {
                    continue;
                }
                if (!hasValid4Channels(r.gammaChannelMeans)) {
                    continue;
                }
                double[] ch = r.gammaChannelMeans;
                for (int c = 0; c < 4; c++) {
                    double[] siblings = new double[3];
                    int idx = 0;
                    for (int o = 0; o < 4; o++) {
                        if (o != c) siblings[idx++] = ch[o];
                    }
                    double sibMed = PeerBaselineNormalizer.median(siblings);
                    if (sibMed > 1.0) {
                        double frac = Math.abs(ch[c] - sibMed) / sibMed;
                        if (frac > thresholdFrac) {
                            chDivergentHours[c]++;
                            double pct = frac * 100.0;
                            if (pct > chMaxDivPct[c]) chMaxDivPct[c] = pct;
                        }
                    }
                }
                double master = ch[0] + ch[1];
                double slave = ch[2] + ch[3];
                double avgPillar = (master + slave) / 2.0;
                if (avgPillar > 2.0) {
                    double pFrac = Math.abs(master - slave) / avgPillar;
                    if (pFrac > thresholdFrac) {
                        pillarDivergentHours++;
                        double pct = pFrac * 100.0;
                        if (pct > pillarMaxDivPct) pillarMaxDivPct = pct;
                    }
                }
            }

            int bestCh = -1;
            int bestChHours = 0;
            for (int c = 0; c < 4; c++) {
                if (chDivergentHours[c] >= minDivergentHours && chDivergentHours[c] > bestChHours) {
                    bestChHours = chDivergentHours[c];
                    bestCh = c;
                }
            }
            if (bestCh >= 0 || pillarDivergentHours >= minDivergentHours) {
                String detail;
                double metric;
                int occHours;
                String affectedChannel;
                boolean isPillarPair;
                if (bestCh >= 0 && chMaxDivPct[bestCh] >= pillarMaxDivPct) {
                    detail = String.format(Locale.US,
                            "Gamma detector g%d diverged by up to %.1f%% from sibling detectors across %d hours in the last 24h.",
                            bestCh + 1, chMaxDivPct[bestCh], bestChHours);
                    metric = chMaxDivPct[bestCh];
                    occHours = bestChHours;
                    affectedChannel = "g" + (bestCh + 1);
                    isPillarPair = false;
                } else {
                    detail = String.format(Locale.US,
                            "Master pillar (g1+g2) and Slave pillar (g3+g4) diverged by up to %.1f%% across %d hours in the last 24h.",
                            pillarMaxDivPct, pillarDivergentHours);
                    metric = pillarMaxDivPct;
                    occHours = pillarDivergentHours;
                    affectedChannel = "Master vs Slave";
                    isPillarPair = true;
                }
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("channelDetail", detail);
                metrics.put("divergencePct", SubsystemHealthModels.round1(metric));
                metrics.put("divergentHours24h", occHours);
                metrics.put("affectedChannel", affectedChannel);
                metrics.put("isPillarPair", isPillarPair);
                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_GAMMA_ALIGNMENT,
                        Severity.MAINTENANCE,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        occHours,
                        1,
                        SubsystemHealthModels.round2(metric),
                        detail,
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

    // =========================================================================
    // 5. DIAG-GAMMA-HV-SHORT (Bidirectional spikes, HV arcing Fano >6.0 or
    //    >3.0 paired with bidirectional spikes, isolated stuck/dead scaler,
    //    OR repeated/sustained Gamma Low (GL) faults >=5/7d or >=3/24h)
    // =========================================================================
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

    static double gammaBidirectionalHighThreshold(double mean) {
        return mean + Math.max(mean * 0.5, 5.5 * Math.sqrt(mean));
    }

    static double gammaBidirectionalLowThreshold(double mean) {
        return Math.max(0.0, mean - Math.max(mean * 0.5, 4.5 * Math.sqrt(mean)));
    }

    static double neutronSingleChannelSpikeThreshold(double siblingAvg) {
        double safeSib = Math.max(0.0, siblingAvg);
        return Math.max(8.0, Math.max(safeSib * 5.0, safeSib + 7.0 * Math.sqrt(Math.max(safeSib, 1.0))));
    }

    public static List<TriggeredAssessment> evaluateGammaHvShortRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long nowSec = ctx.evaluatedAtEpochSec();
        long window24hStart = nowSec - 86_400L;
        long window7dStart = nowSec - (7L * 86_400L);
        int totalLanes = ctx.laneRollupsByUid().size();
        double sitePeerMedianGammaFano = ctx.sitePeerMedianGammaFano();
        boolean multiLaneSite = totalLanes >= 4;
        boolean siteHasPoissonVariance = Double.isFinite(sitePeerMedianGammaFano) && sitePeerMedianGammaFano >= 0.35;

        double highFanoThr = ctx.paramDouble(ruleId, "highFanoThreshold", 6.0, 2.0, 25.0);
        double pairedFanoThr = ctx.paramDouble(ruleId, "pairedFanoThreshold", 3.0, 1.5, 15.0);
        int minBadHours24h = ctx.paramInt(ruleId, "minBadHours24h", 6, 1, 24);
        int gammaLow7dThr = ctx.paramInt(ruleId, "gammaLow7dThreshold", 5, 1, 50);
        int gammaLow24hThr = ctx.paramInt(ruleId, "gammaLow24hThreshold", 3, 1, 30);

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> laneEntry : ctx.laneRollupsByUid().entrySet()) {
            String laneUid = laneEntry.getKey();
            List<LaneHourRollup> series = laneEntry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            LaneHourRollup latest = series.get(series.size() - 1);
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String family = safeFamily(latest.equipmentFamily);
            String driverModel = latest.driverModel;
            String opView = latest.operationalView;

            int badHours = 0;
            int stuckOrDeadHours = 0;
            boolean anyBidirectionalSpikes = false;
            double maxFano = 0.0;
            double minFano = Double.POSITIVE_INFINITY;
            int[] chHits = new int[4];
            int gammaLow7d = 0;
            int gammaLow24h = 0;
            List<String> faultTimes = new ArrayList<>();

            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window7dStart) {
                    continue;
                }
                if (r.gammaLowCount > 0) {
                    gammaLow7d += r.gammaLowCount;
                    if (r.bucketHourEpochSec >= window24hStart) {
                        gammaLow24h += r.gammaLowCount;
                    }
                    faultTimes.add(SubsystemHealthModels.hourIso(r.bucketHourEpochSec));
                }
                if (r.bucketHourEpochSec < window24hStart || r.gammaSampleCount < 5L) {
                    continue;
                }
                boolean hourBad = false;
                boolean hourCritical = false;
                boolean anyChBidirectional = false;
                boolean hasGrossFano = Double.isFinite(r.gammaFanoRatio) && r.gammaFanoRatio > 0.0;

                for (int c = 0; c < 4; c++) {
                    boolean chBad = false;
                    boolean hasBiSpikes = r.gammaChannelBidirectionalSpikes != null
                            && r.gammaChannelBidirectionalSpikes.length == 4
                            && r.gammaChannelBidirectionalSpikes[c] > 0;
                    boolean hasBiExcursion = false;
                    if (r.gammaChannelMeans != null && r.gammaChannelMeans.length == 4
                            && r.gammaChannelMax != null && r.gammaChannelMax.length == 4
                            && r.gammaChannelMin != null && r.gammaChannelMin.length == 4
                            && r.gammaChannelMeans[c] > 5.0) {
                        double mean = r.gammaChannelMeans[c];
                        hasBiExcursion = r.gammaChannelMax[c] > gammaBidirectionalHighThreshold(mean)
                                && r.gammaChannelMin[c] < gammaBidirectionalLowThreshold(mean);
                    }
                    if (hasBiSpikes || hasBiExcursion) {
                        anyChBidirectional = true;
                        anyBidirectionalSpikes = true;
                    }

                    boolean hasChannelFano = r.gammaChannelFano != null
                            && r.gammaChannelFano.length == 4
                            && Double.isFinite(r.gammaChannelFano[c])
                            && r.gammaChannelFano[c] > 0.0;
                    if (hasChannelFano) {
                        double cf = r.gammaChannelFano[c];
                        if (cf > highFanoThr || (cf > pairedFanoThr && (hasBiSpikes || hasBiExcursion))) {
                            chBad = true;
                            maxFano = Math.max(maxFano, cf);
                        } else if (r.gammaSampleCount >= 10L && r.gammaChannelMeans != null
                                && r.gammaChannelMeans.length == 4
                                && r.gammaChannelMeans[c] > 1.0) {
                            boolean hasPoissonSibling = false;
                            for (int o = 0; o < 4; o++) {
                                if (o != c && Double.isFinite(r.gammaChannelFano[o]) && r.gammaChannelFano[o] >= 0.35) {
                                    hasPoissonSibling = true;
                                    break;
                                }
                            }
                            boolean stuckChannelFano = multiLaneSite
                                    ? (cf < 0.05 && (hasPoissonSibling || siteHasPoissonVariance))
                                    : (cf < 0.15 && hasPoissonSibling);
                            if (stuckChannelFano) {
                                chBad = true;
                                hourCritical = true;
                                if (cf < minFano) minFano = cf;
                            }
                        }
                    } else if (hasGrossFano) {
                        if (r.gammaFanoRatio > pairedFanoThr && (hasBiSpikes || hasBiExcursion)) {
                            chBad = true;
                            maxFano = Math.max(maxFano, r.gammaFanoRatio);
                        }
                    } else if (hasBiExcursion) {
                        chBad = true;
                    }
                    if (r.gammaChannelMeans != null && r.gammaChannelMeans.length == 4) {
                        double[] sibs = new double[3];
                        int idx = 0;
                        for (int o = 0; o < 4; o++) if (o != c) sibs[idx++] = r.gammaChannelMeans[o];
                        double sibMed = PeerBaselineNormalizer.median(sibs);
                        if (sibMed > 10.0 && r.gammaChannelMeans[c] < sibMed * 0.10) {
                            chBad = true;
                            hourCritical = true;
                        }
                    }
                    if (chBad) {
                        chHits[c]++;
                        hourBad = true;
                    }
                }

                if (hasGrossFano && (r.gammaFanoRatio > highFanoThr
                        || (r.gammaFanoRatio > pairedFanoThr && anyChBidirectional))) {
                    hourBad = true;
                    maxFano = Math.max(maxFano, r.gammaFanoRatio);
                }
                if (r.gammaSampleCount >= 10L && r.gammaBgMean > 5.0 && r.gammaFanoRatio > 0.0 && r.gammaFanoRatio < 0.05) {
                    boolean flatGrossWithoutChannels = !multiLaneSite
                            && r.gammaChannelFano == null
                            && r.gammaBgMax > 0.0
                            && Math.abs(r.gammaBgMax - r.gammaBgMin) < 1e-6;
                    if ((multiLaneSite && siteHasPoissonVariance) || flatGrossWithoutChannels) {
                        hourBad = true;
                        hourCritical = true;
                        if (r.gammaFanoRatio < minFano) minFano = r.gammaFanoRatio;
                    }
                }

                if (hourBad) {
                    badHours++;
                    if (hourCritical) stuckOrDeadHours++;
                    faultTimes.add(SubsystemHealthModels.hourIso(r.bucketHourEpochSec));
                }
            }

            boolean repeatedGammaLow = gammaLow7d >= gammaLow7dThr || gammaLow24h >= gammaLow24hThr;
            if (badHours >= minBadHours24h || repeatedGammaLow) {
                List<String> impacted = new ArrayList<>();
                for (int c = 0; c < 4; c++) {
                    if (chHits[c] >= 3) impacted.add("g" + (c + 1));
                }
                String chStr = impacted.isEmpty() ? "gamma channel(s)" : String.join(", ", impacted);
                Severity sev = (stuckOrDeadHours >= 3 || badHours >= 12 || maxFano > highFanoThr || gammaLow24h >= 6)
                        ? Severity.CRITICAL
                        : Severity.MAINTENANCE;
                String detail;
                if (badHours >= minBadHours24h) {
                    String baseDetail;
                    if (stuckOrDeadHours >= 3) {
                        baseDetail = Double.isFinite(minFano)
                                ? String.format(Locale.US,
                                        "Stuck or dead gamma channel on %s across %d hours in 24h (abnormally flat noise ratio %.2f vs. ~1.0 normal)",
                                        chStr, badHours, minFano)
                                : String.format(Locale.US,
                                        "Stuck or dead gamma channel on %s across %d hours in 24h",
                                        chStr, badHours);
                    } else if (maxFano > 0.0) {
                        baseDetail = String.format(Locale.US,
                                "Abnormal high-voltage electrical noise or bidirectional swings on %s across %d hours in 24h (peak variance-to-mean ratio %.2f vs. ~1.0 normal)",
                                chStr, badHours, maxFano);
                    } else {
                        baseDetail = String.format(Locale.US,
                                "Bidirectional high-voltage count swings on %s across %d hours in 24h",
                                chStr, badHours);
                    }
                    detail = repeatedGammaLow
                            ? String.format(Locale.US, "%s; additionally, %d Gamma Low (GL) faults occurred in 7d (%d in 24h).", baseDetail, gammaLow7d, gammaLow24h)
                            : baseDetail + ".";
                } else {
                    detail = String.format(Locale.US,
                            "Repeated Gamma Low (GL) faults observed (%d in 7d, %d in last 24h) — possible unpowered, disconnected, degraded, or heavily blocked gamma channel.",
                            gammaLow7d, gammaLow24h);
                }
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("channelDetail", detail);
                metrics.put("badHours24h", badHours);
                metrics.put("maxFano", SubsystemHealthModels.round2(maxFano));
                if (Double.isFinite(minFano)) {
                    metrics.put("minFano", SubsystemHealthModels.round2(minFano));
                }
                metrics.put("stuckOrDeadHours", stuckOrDeadHours);
                metrics.put("bidirectionalSpikes", anyBidirectionalSpikes);
                metrics.put("repeatedGammaLow", repeatedGammaLow);
                metrics.put("gammaLow7d", gammaLow7d);
                metrics.put("gammaLow24h", gammaLow24h);
                if (!impacted.isEmpty()) {
                    metrics.put("affectedChannel", String.join(", ", impacted));
                }

                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_GAMMA_HV_SHORT,
                        sev,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        Math.max(badHours, gammaLow7d),
                        repeatedGammaLow && badHours < minBadHours24h ? 7 : 1,
                        Math.max(Math.max(badHours, maxFano), Math.max(gammaLow7d, gammaLow24h * 2.0)),
                        detail,
                        metrics,
                        ctx.buildGammaSparkline(series, 72),
                        tailList(faultTimes, 8),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }

    // =========================================================================
    // 6. DIAG-GAMMA-SUPPRESSION
    // =========================================================================
    public static List<TriggeredAssessment> evaluateGammaSuppressionRule(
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
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String family = safeFamily(latest.equipmentFamily);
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

    // =========================================================================
    // 7. DIAG-GAMMA-HIGH-REPEAT (excluding rainfall washout windows)
    // =========================================================================
    public static List<TriggeredAssessment> evaluateGammaHighRepeatRule(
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
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String family = safeFamily(latest.equipmentFamily);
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
                        tailList(faultTimes, 10),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }

    // =========================================================================
    // 8. DIAG-NEUTRON-CORONA (single-channel spikes OR 04:00-08:00 anti-phase)
    // =========================================================================
    public static List<TriggeredAssessment> evaluateNeutronCoronaRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long window7dStart = ctx.evaluatedAtEpochSec() - (7L * 86_400L);
        int minChannelSpikes = ctx.paramInt(ruleId, "minChannelSpikes7d", 5, 2, 50);
        int singleHourSpikeThr = ctx.paramInt(ruleId, "singleHourSpikeThreshold", 8, 3, 50);
        double morningCoronaRatio = ctx.paramDouble(ruleId, "morningCoronaRatio", 1.35, 1.1, 5.0);
        int minMorningDays = ctx.paramInt(ruleId, "minMorningCoronaDays", 2, 1, 7);

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> laneEntry : ctx.laneRollupsByUid().entrySet()) {
            String laneUid = laneEntry.getKey();
            List<LaneHourRollup> series = laneEntry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            LaneHourRollup latest = series.get(series.size() - 1);
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String family = safeFamily(latest.equipmentFamily);
            String driverModel = latest.driverModel;
            String opView = latest.operationalView;

            int[] chSpikeTotal = new int[4];
            int[] chSpikeHours = new int[4];
            TreeMap<LocalDate, List<Double>> morningN = new TreeMap<>();
            TreeMap<LocalDate, List<Double>> middayN = new TreeMap<>();
            List<String> faultTimes = new ArrayList<>();

            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window7dStart) {
                    continue;
                }
                boolean[] hourSpiked = new boolean[4];
                if (r.neutronChannelSpikes != null && r.neutronChannelSpikes.length == 4) {
                    for (int c = 0; c < 4; c++) {
                        if (r.neutronChannelSpikes[c] > 0) {
                            boolean legacySubFloor = r.neutronChannelMax != null
                                    && r.neutronChannelMax.length == 4
                                    && r.neutronChannelMax[c] > 0.0
                                    && r.neutronChannelMax[c] < 8.0;
                            if (!legacySubFloor) {
                                chSpikeTotal[c] += r.neutronChannelSpikes[c];
                                hourSpiked[c] = true;
                            }
                        }
                    }
                }
                if (r.neutronChannelMax != null && r.neutronChannelMax.length == 4
                        && r.neutronChannelMeans != null && r.neutronChannelMeans.length == 4) {
                    for (int c = 0; c < 4; c++) {
                        double[] sibMax = new double[3];
                        int idx = 0;
                        for (int o = 0; o < 4; o++) if (o != c) sibMax[idx++] = r.neutronChannelMax[o];
                        double sibMed = PeerBaselineNormalizer.median(sibMax);
                        if (r.neutronChannelMax[c] >= neutronSingleChannelSpikeThreshold(sibMed)) {
                            hourSpiked[c] = true;
                            if (chSpikeTotal[c] == 0) {
                                chSpikeTotal[c] = 1;
                            }
                        }
                    }
                }
                for (int c = 0; c < 4; c++) {
                    if (hourSpiked[c]) {
                        chSpikeHours[c]++;
                        chSpikeTotal[c] = Math.max(chSpikeTotal[c], chSpikeHours[c]);
                        faultTimes.add(SubsystemHealthModels.hourIso(r.bucketHourEpochSec));
                    }
                }
                if (r.neutronSampleCount > 0L) {
                    var zdt = Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC);
                    int h = zdt.getHour();
                    LocalDate d = zdt.toLocalDate();
                    if (h >= 4 && h <= 8) {
                        morningN.computeIfAbsent(d, k -> new ArrayList<>()).add(r.neutronBgMean);
                    } else if (h >= 12 && h <= 18) {
                        middayN.computeIfAbsent(d, k -> new ArrayList<>()).add(r.neutronBgMean);
                    }
                }
            }

            int worstCh = -1;
            int worstChSpikes = 0;
            for (int c = 0; c < 4; c++) {
                if (((chSpikeTotal[c] >= minChannelSpikes && chSpikeHours[c] >= 2) || chSpikeTotal[c] >= singleHourSpikeThr)
                        && chSpikeTotal[c] > worstChSpikes) {
                    worstChSpikes = chSpikeTotal[c];
                    worstCh = c;
                }
            }

            int morningCoronaDays = 0;
            double maxMorningRatio = 0.0;
            for (Map.Entry<LocalDate, List<Double>> e : morningN.entrySet()) {
                List<Double> mid = middayN.get(e.getKey());
                if (mid == null || mid.isEmpty()) {
                    continue;
                }
                double mMax = PeerBaselineNormalizer.max(e.getValue());
                double dMean = PeerBaselineNormalizer.mean(mid);
                if (mMax >= Math.max(dMean * morningCoronaRatio, dMean + 0.8)) {
                    morningCoronaDays++;
                    double ratio = dMean > 0.0 ? mMax / dMean : mMax;
                    if (ratio > maxMorningRatio) maxMorningRatio = ratio;
                    faultTimes.add(e.getKey().atTime(6, 0).toInstant(ZoneOffset.UTC).toString());
                }
            }

            boolean singleChannelSpikes = worstCh >= 0;
            boolean morningCondensation = morningCoronaDays >= minMorningDays;
            if (singleChannelSpikes || morningCondensation) {
                String observed;
                if (singleChannelSpikes && morningCondensation) {
                    observed = String.format(Locale.US,
                            "Neutron channel n%d exhibited %d spike bursts alongside early-morning (04:00-08:00 UTC) humidity-cycle elevation across %d days (%.1fx midday).",
                            worstCh + 1, worstChSpikes, morningCoronaDays, maxMorningRatio);
                } else if (singleChannelSpikes) {
                    observed = String.format(Locale.US,
                            "Single-channel neutron spike bursts observed on n%d (%d spikes across %d hours in 7d) while sibling channels remained nominal.",
                            worstCh + 1, worstChSpikes, chSpikeHours[worstCh]);
                } else {
                    observed = String.format(Locale.US,
                            "Early-morning (04:00-08:00 UTC) anti-phase neutron background elevation detected across %d of the last 7 days (up to %.1fx midday baseline).",
                            morningCoronaDays, maxMorningRatio);
                }
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("channelDetail", observed);
                metrics.put("singleChannelSpikes", singleChannelSpikes);
                metrics.put("coronaSpikes7d", singleChannelSpikes ? worstChSpikes : 0);
                if (singleChannelSpikes) {
                    metrics.put("coronaChannel", "n" + (worstCh + 1));
                    metrics.put("coronaSpikeHours7d", chSpikeHours[worstCh]);
                }
                metrics.put("morningCondensation", morningCondensation);
                metrics.put("morningCoronaDays", morningCoronaDays);
                metrics.put("morningCoronaRatio", SubsystemHealthModels.round1(maxMorningRatio));
                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_NEUTRON_CORONA,
                        Severity.MAINTENANCE,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        Math.max(worstChSpikes, morningCoronaDays),
                        7,
                        Math.max(worstChSpikes, maxMorningRatio),
                        observed,
                        metrics,
                        buildNeutronSparkline(series, 72),
                        tailList(faultTimes, 8),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }

    // =========================================================================
    // 9. DIAG-NEUTRON-DRIFT
    // =========================================================================
    public static List<TriggeredAssessment> evaluateNeutronDriftRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long window14dStart = ctx.evaluatedAtEpochSec() - (14L * 86_400L);
        double shiftThresholdPct = ctx.paramDouble(ruleId, "shiftThresholdPct", 25.0, 10.0, 100.0);
        double minAbsDeltaNps = ctx.paramDouble(ruleId, "minAbsoluteDeltaNps", 0.30, 0.05, 5.0);
        int abnormalFanoHoursThr = ctx.paramInt(ruleId, "abnormalFanoHoursThreshold", 24, 6, 168);

        // Precompute hourly site median neutron background on multi-lane sites (>=4 lanes)
        // to suppress site-wide environmental/barometric/snow/cutover baseline shifts.
        Map<Long, Double> siteNeutronMedianByHour = Map.of();
        if (ctx.laneRollupsByUid().size() >= 4) {
            Map<Long, List<Double>> byHour = new HashMap<>();
            for (List<LaneHourRollup> s : ctx.laneRollupsByUid().values()) {
                if (s == null || s.isEmpty()) continue;
                for (LaneHourRollup r : s) {
                    if (r != null && r.bucketHourEpochSec >= window14dStart
                            && r.neutronSampleCount > 0L && r.neutronBgMean > 0.05) {
                        byHour.computeIfAbsent(r.bucketHourEpochSec, k -> new ArrayList<>()).add(r.neutronBgMean);
                    }
                }
            }
            Map<Long, Double> medians = new HashMap<>();
            for (Map.Entry<Long, List<Double>> e : byHour.entrySet()) {
                if (e.getValue().size() >= 2) {
                    double med = PeerBaselineNormalizer.median(e.getValue());
                    if (med > 0.05) {
                        medians.put(e.getKey(), med);
                    }
                }
            }
            siteNeutronMedianByHour = medians;
        }

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> laneEntry : ctx.laneRollupsByUid().entrySet()) {
            String laneUid = laneEntry.getKey();
            List<LaneHourRollup> series = laneEntry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            LaneHourRollup latest = series.get(series.size() - 1);
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String family = safeFamily(latest.equipmentFamily);
            String driverModel = latest.driverModel;
            String opView = latest.operationalView;

            List<LaneHourRollup> valid = new ArrayList<>();
            int abnormalFanoHours = 0;
            double worstHighFano = 0.0;
            double worstLowFano = Double.POSITIVE_INFINITY;
            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec >= window14dStart && r.neutronSampleCount > 0L) {
                    valid.add(r);
                    if (r.neutronSampleCount >= 10L && r.neutronBgMean >= 0.5 && Double.isFinite(r.neutronFanoRatio)) {
                        if (r.neutronFanoRatio > 3.0) {
                            abnormalFanoHours++;
                            if (r.neutronFanoRatio > worstHighFano) worstHighFano = r.neutronFanoRatio;
                        } else if (r.neutronFanoRatio > 0.0 && r.neutronFanoRatio < 0.15) {
                            abnormalFanoHours++;
                            if (r.neutronFanoRatio < worstLowFano) worstLowFano = r.neutronFanoRatio;
                        }
                    }
                }
            }

            double absShiftPct = 0.0;
            double baseMed = 0.0;
            double recentMed = 0.0;
            boolean driftTriggered = false;
            if (valid.size() >= 36) {
                long latestHour = valid.get(valid.size() - 1).bucketHourEpochSec;
                long cutoff = latestHour - (23L * 3600L);
                List<Double> base = new ArrayList<>();
                List<Double> recent = new ArrayList<>();
                for (LaneHourRollup r : valid) {
                    if (r.bucketHourEpochSec < cutoff) base.add(r.neutronBgMean);
                    else recent.add(r.neutronBgMean);
                }
                if (base.size() >= 12 && recent.size() >= 20) {
                    baseMed = PeerBaselineNormalizer.median(base);
                    recentMed = PeerBaselineNormalizer.median(recent);
                    double delta = Math.abs(recentMed - baseMed);
                    if (baseMed > 0.1 && delta >= minAbsDeltaNps) {
                        absShiftPct = (delta / baseMed) * 100.0;
                        if (absShiftPct >= shiftThresholdPct) {
                            driftTriggered = true;
                        }
                    }
                }
                if (driftTriggered && !siteNeutronMedianByHour.isEmpty()) {
                    List<Double> basePeerRatios = new ArrayList<>();
                    List<Double> recentPeerRatios = new ArrayList<>();
                    for (LaneHourRollup r : valid) {
                        if (r.neutronBgMean <= 0.05) continue;
                        Double siteMed = siteNeutronMedianByHour.get(r.bucketHourEpochSec);
                        if (siteMed != null && siteMed > 0.05) {
                            if (r.bucketHourEpochSec < cutoff) {
                                basePeerRatios.add(r.neutronBgMean / siteMed);
                            } else {
                                recentPeerRatios.add(r.neutronBgMean / siteMed);
                            }
                        }
                    }
                    if (basePeerRatios.size() >= 12 && recentPeerRatios.size() >= 20) {
                        double basePeerMed = PeerBaselineNormalizer.median(basePeerRatios);
                        double recentPeerMed = PeerBaselineNormalizer.median(recentPeerRatios);
                        if (basePeerMed > 0.0) {
                            double peerRatioShiftPct = ((recentPeerMed - basePeerMed) / basePeerMed) * 100.0;
                            if (Math.abs(peerRatioShiftPct) < shiftThresholdPct * 0.60) {
                                driftTriggered = false;
                            }
                        }
                    }
                }
            }

            boolean abnormalFano = abnormalFanoHours >= abnormalFanoHoursThr;
            if (driftTriggered || abnormalFano) {
                double effectiveShiftPct = driftTriggered ? absShiftPct : 0.0;
                double worstFano = worstHighFano > 3.0
                        ? worstHighFano
                        : (Double.isFinite(worstLowFano) ? worstLowFano : 0.0);
                Severity sev = (effectiveShiftPct >= 40.0 || worstHighFano > 5.0)
                        ? Severity.MAINTENANCE : Severity.ADVISORY;
                String observed;
                if (driftTriggered) {
                    observed = String.format(Locale.US,
                            "Sustained neutron background shift of %.1f%% (from %.2f to %.2f nps) across >=24 hours.",
                            absShiftPct, baseMed, recentMed);
                } else if (worstHighFano > 3.0) {
                    observed = String.format(Locale.US,
                            "Neutron counter noise stayed abnormally high (peak variance-to-mean ratio %.2f vs. ~1.0 normal) across %d hours.",
                            worstHighFano, abnormalFanoHours);
                } else if (Double.isFinite(worstLowFano)) {
                    observed = String.format(Locale.US,
                            "Neutron counter readings stayed abnormally flat/stuck (minimum variance-to-mean ratio %.2f vs. ~1.0 normal) across %d hours.",
                            worstLowFano, abnormalFanoHours);
                } else {
                    observed = String.format(Locale.US,
                            "Abnormal neutron counter variance persisted across %d hours.",
                            abnormalFanoHours);
                }
                double rateMetric = Math.max(effectiveShiftPct,
                        worstHighFano > 3.0 ? worstHighFano : (double) abnormalFanoHours);
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("rateShift", driftTriggered);
                metrics.put("shiftPct", SubsystemHealthModels.round1(effectiveShiftPct));
                metrics.put("baselineMean", SubsystemHealthModels.round2(baseMed));
                metrics.put("recentMean", SubsystemHealthModels.round2(recentMed));
                metrics.put("abnormalFano", abnormalFano);
                metrics.put("abnormalFanoHours", abnormalFanoHours);
                metrics.put("worstFano", SubsystemHealthModels.round2(worstFano));
                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_NEUTRON_DRIFT,
                        sev,
                        laneUid,
                        laneLabel,
                        opView,
                        family,
                        driverModel,
                        Math.max(24, abnormalFanoHours),
                        14,
                        rateMetric,
                        observed,
                        metrics,
                        buildNeutronSparkline(series, 72),
                        List.of(),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }

    // =========================================================================
    // 10. DIAG-RF-GAMMA-NEUTRON (Master-pillar only gamma-induced neutron alarms)
    // =========================================================================
    public static List<TriggeredAssessment> evaluateRfGammaNeutronRule(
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
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String family = safeFamily(latest.equipmentFamily);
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
                        buildNeutronSparkline(series, 48),
                        tailList(times, 8),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }

    // =========================================================================
    // 11. DIAG-TAMPER-FLAP (Single-lane >=5 transitions/24h, median dwell <30s)
    // =========================================================================
    public static List<TriggeredAssessment> evaluateTamperFlapRule(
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
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String family = safeFamily(latest.equipmentFamily);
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
                            tailList(times, 10),
                            ruleId,
                            ruleVersion,
                            null
                    ));
                }
            }
        }
        return out;
    }

    // =========================================================================
    // 12. DIAG-POWER-LOSS-TAMPER (>=2 lanes within <=30s OR tamper >=1h -> comm loss 5-9h later,
    //     plus measured backup-battery runtime <120m during AC outage)
    // =========================================================================
    public static List<TriggeredAssessment> evaluatePowerLossTamperRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long window7dStart = ctx.evaluatedAtEpochSec() - (7L * 86_400L);
        int minSimultaneousLanes = ctx.paramInt(ruleId, "minSimultaneousLanes", 2, 2, 20);
        double shortBatterySurvivalThresholdMin = ctx.paramDouble(ruleId, "shortBatterySurvivalThresholdMin", 120.0, 15.0, 360.0);
        TriggeredAssessment res = evaluatePowerLossTamperInternal(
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

    private static TriggeredAssessment evaluatePowerLossTamperInternal(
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
                labels.add(safeLabel(recentTampers.get(j).laneLabel(), recentTampers.get(j).laneUid()));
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
                    String lbl = safeLabel(disc.laneLabel(), disc.laneUid());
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
                    String lbl = safeLabel(r.laneLabel, laneUid);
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
                            batteryDepletionLanes.add(safeLabel(later.laneLabel, laneUid));
                            batteryDepletionSampleTime = SubsystemHealthModels.hourIso(later.bucketHourEpochSec);
                            break;
                        }
                    }
                    if (batteryDepletionLanes.contains(safeLabel(r.laneLabel, laneUid))) {
                        break;
                    }
                }
            }
        }

        boolean shortBatteryRuntime = !shortSurvivalMinByLaneLabel.isEmpty();
        if (maxSimulLanes >= minSimultaneousLanes || !batteryDepletionLanes.isEmpty() || shortBatteryRuntime) {
            powerLossLanesOut.addAll(bestClusterLaneUids);
            String family = dominantPortalFamily(safeLanes);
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

    // =========================================================================
    // 13. DIAG-OCC-SPEED-ANOMALY (+ Dead Occupancy Sensor & Stuck Every-Occ Alarm)
    // =========================================================================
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

    public static List<TriggeredAssessment> evaluateOccSpeedAnomalyRule(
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
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String family = safeFamily(latest.equipmentFamily);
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

    // =========================================================================
    // 14. DIAG-CAM-OPTICS-OCR
    // =========================================================================
    public static List<TriggeredAssessment> evaluateCameraOpticsOcrRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long nowSec = ctx.evaluatedAtEpochSec();
        long window24hStart = nowSec - 86_400L;
        long window7dStart = nowSec - (7L * 86_400L);

        int camDrops24hThr = ctx.paramInt(ruleId, "cameraDrops24hThreshold", 6, 2, 100);
        int camOfflineSec24hThr = ctx.paramInt(ruleId, "cameraOfflineSec24hThreshold", 900, 60, 43200);
        double ocrDropRatio = ctx.paramDouble(ruleId, "ocrConfidenceDropRatio", 0.75, 0.30, 0.95);
        int webrelayErrors24hThr = ctx.paramInt(ruleId, "webrelayErrors24hThreshold", 5, 1, 100);

        // On multi-lane sites (>=4 lanes), filter simultaneous site-wide camera disconnects
        // (e.g., container restart/upgrade) by subtracting the common-mode hourly median floor.
        int totalLanes = ctx.laneRollupsByUid().size();
        Map<Long, Integer> commonModeDropsByHour = Map.of();
        Map<Long, Integer> commonModeOfflineSecByHour = Map.of();
        if (totalLanes >= 4) {
            int simultaneousLaneFloor = Math.max(4, (int) Math.ceil(totalLanes * 0.50));
            Map<Long, List<Double>> dropsPerHour = new HashMap<>();
            Map<Long, List<Double>> offlineSecPerHour = new HashMap<>();
            for (List<LaneHourRollup> s : ctx.laneRollupsByUid().values()) {
                if (s == null || s.isEmpty()) continue;
                Map<Long, Integer> laneDropsByHour = new HashMap<>();
                Map<Long, Integer> laneOfflineByHour = new HashMap<>();
                for (LaneHourRollup r : s) {
                    if (r == null || r.bucketHourEpochSec < window24hStart) continue;
                    if (r.cameraDisconnectCount > 0) {
                        laneDropsByHour.merge(r.bucketHourEpochSec, r.cameraDisconnectCount, Integer::sum);
                        laneOfflineByHour.merge(r.bucketHourEpochSec, Math.max(0, r.cameraOfflineSeconds), Integer::sum);
                    }
                }
                for (Map.Entry<Long, Integer> e : laneDropsByHour.entrySet()) {
                    long hr = e.getKey();
                    dropsPerHour.computeIfAbsent(hr, k -> new ArrayList<>()).add(e.getValue().doubleValue());
                    offlineSecPerHour.computeIfAbsent(hr, k -> new ArrayList<>())
                            .add(laneOfflineByHour.getOrDefault(hr, 0).doubleValue());
                }
            }
            Map<Long, Integer> commonDrops = new HashMap<>();
            Map<Long, Integer> commonOffline = new HashMap<>();
            for (Map.Entry<Long, List<Double>> e : dropsPerHour.entrySet()) {
                if (e.getValue().size() >= simultaneousLaneFloor) {
                    long hr = e.getKey();
                    commonDrops.put(hr, (int) Math.round(PeerBaselineNormalizer.median(e.getValue())));
                    List<Double> offVals = offlineSecPerHour.get(hr);
                    commonOffline.put(hr, offVals != null && !offVals.isEmpty()
                            ? (int) Math.round(PeerBaselineNormalizer.median(offVals))
                            : 0);
                }
            }
            commonModeDropsByHour = commonDrops;
            commonModeOfflineSecByHour = commonOffline;
        }

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> laneEntry : ctx.laneRollupsByUid().entrySet()) {
            String laneUid = laneEntry.getKey();
            List<LaneHourRollup> series = laneEntry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            LaneHourRollup latest = series.get(series.size() - 1);
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String opView = latest.operationalView;

            int camDrops24h = 0;
            int camOfflineSec24h = 0;
            int webrelayErrors24h = 0;
            Set<LocalDate> lowLumaNights = new HashSet<>();
            List<Double> baseOcrP50 = new ArrayList<>();
            List<Double> recentOcrP50 = new ArrayList<>();
            int recentOcrAttempts = 0;

            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window7dStart) {
                    continue;
                }
                if (r.bucketHourEpochSec >= window24hStart) {
                    int commonDrops = commonModeDropsByHour.getOrDefault(r.bucketHourEpochSec, 0);
                    int commonOfflineSec = commonModeOfflineSecByHour.getOrDefault(r.bucketHourEpochSec, 0);
                    camDrops24h += Math.max(0, Math.max(0, r.cameraDisconnectCount) - commonDrops);
                    camOfflineSec24h += Math.max(0, Math.max(0, r.cameraOfflineSeconds) - commonOfflineSec);
                    webrelayErrors24h += Math.max(0, r.webrelayErrorCount);
                    recentOcrAttempts += Math.max(0, r.ocrAttemptCount);
                    if (r.ocrConfidenceP50 != null && r.ocrAttemptCount > 0) {
                        recentOcrP50.add(r.ocrConfidenceP50);
                    }
                } else {
                    if (r.ocrConfidenceP50 != null && r.ocrAttemptCount > 0) {
                        baseOcrP50.add(r.ocrConfidenceP50);
                    }
                }
                if (r.nightLowLumaPct != null && r.nightLowLumaPct >= 80.0) {
                    lowLumaNights.add(Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC).toLocalDate());
                }
            }

            boolean rtspChurn = camDrops24h >= camDrops24hThr || camOfflineSec24h >= camOfflineSec24hThr;
            boolean nightLowLuma = lowLumaNights.size() >= 2;
            double baseOcrMed = PeerBaselineNormalizer.median(baseOcrP50);
            double recentOcrMed = PeerBaselineNormalizer.median(recentOcrP50);
            boolean ocrDrop = recentOcrAttempts >= 20 && baseOcrMed > 0.1
                    && recentOcrMed <= baseOcrMed * ocrDropRatio;
            boolean webrelayBurst = webrelayErrors24h >= webrelayErrors24hThr;

            if (rtspChurn || nightLowLuma || ocrDrop || webrelayBurst) {
                List<String> parts = new ArrayList<>();
                double metric = 0.0;
                if (rtspChurn) {
                    parts.add(String.format(Locale.US, "camera had %d drops / %dm offline in 24h", camDrops24h, camOfflineSec24h / 60));
                    metric = Math.max(metric, Math.max(camDrops24h, camOfflineSec24h / 60.0));
                }
                if (nightLowLuma) {
                    parts.add(String.format(Locale.US, "nighttime low luminance (>=80%%) across %d nights", lowLumaNights.size()));
                    metric = Math.max(metric, lowLumaNights.size() * 10.0);
                }
                if (ocrDrop) {
                    double dropPct = ((baseOcrMed - recentOcrMed) / baseOcrMed) * 100.0;
                    parts.add(String.format(Locale.US, "OCR confidence P50 dropped %.1f%% (%.2f -> %.2f across %d attempts)",
                            dropPct, baseOcrMed, recentOcrMed, recentOcrAttempts));
                    metric = Math.max(metric, dropPct);
                }
                if (webrelayBurst) {
                    parts.add(String.format(Locale.US, "%d WebRelay control/poll errors in 24h", webrelayErrors24h));
                    metric = Math.max(metric, webrelayErrors24h);
                }
                String observed = "Camera/Optics/OCR degradation: " + String.join("; ", parts) + ".";
                double ocrDropPctVal = (baseOcrMed > 0.0 && !recentOcrP50.isEmpty())
                        ? Math.max(0.0, ((baseOcrMed - recentOcrMed) / baseOcrMed) * 100.0)
                        : 0.0;
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("rtspChurn", rtspChurn);
                metrics.put("nightLowLuma", nightLowLuma);
                metrics.put("ocrConfidenceDrop", ocrDrop);
                metrics.put("webrelayErrors", webrelayBurst);
                metrics.put("cameraDrops24h", camDrops24h);
                metrics.put("cameraOfflineSec24h", camOfflineSec24h);
                metrics.put("nightLowLumaDays", lowLumaNights.size());
                if (ocrDrop || (baseOcrMed > 0.0 && recentOcrAttempts > 0)) {
                    metrics.put("ocrDropPct", SubsystemHealthModels.round1(ocrDropPctVal));
                    metrics.put("ocrBaselineP50", SubsystemHealthModels.round2(baseOcrMed));
                    metrics.put("ocrRecentP50", SubsystemHealthModels.round2(recentOcrMed));
                }
                metrics.put("ocrAttempts", recentOcrAttempts);
                metrics.put("webrelayErrorCount24h", webrelayErrors24h);
                metrics.put("detail", observed);

                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_CAM_OPTICS_OCR,
                        Severity.MAINTENANCE,
                        laneUid,
                        laneLabel,
                        opView,
                        "CAMERA_RTSP",
                        "ffmpeg-camera",
                        Math.max(1, parts.size()),
                        7,
                        SubsystemHealthModels.round2(metric),
                        observed,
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

    // =========================================================================
    // 19. DIAG-CONFIG-OR-REBOOT (Unexpected isolated power cycle, setup parameter drift,
    //     SG2 detector mask reduction, or controller midnight clock skew >15m;
    //     filters out simultaneous >=3-lane site rollovers / planned restarts)
    // =========================================================================
    public static List<TriggeredAssessment> evaluateConfigOrRebootRule(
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
            String laneLabel = safeLabel(latest.laneLabel, laneUid);
            String family = safeFamily(latest.equipmentFamily);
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
                        tailList(eventTimes, 8),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }

    // =========================================================================
    // 15. DIAG-MOBILE-STAB-BATT + Mobile Unit Summary Cards
    // =========================================================================
    public static List<TriggeredAssessment> evaluateMobileStabBattRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long nowSec = ctx.evaluatedAtEpochSec();
        long window7dStart = nowSec - (7L * 86_400L);
        long window30dStart = nowSec - (30L * 86_400L);

        double minEstRuntimeMin = ctx.paramDouble(ruleId, "minEstimatedRuntimeMin", 480.0, 60.0, 1440.0);
        double runtimeDecayThrPct = ctx.paramDouble(ruleId, "runtimeDecay30dThresholdPct", 30.0, 10.0, 80.0);
        double maxStabP95Sec = ctx.paramDouble(ruleId, "maxStabilizationP95Sec", 300.0, 30.0, 1800.0);
        double maxK40DriftPct = ctx.paramDouble(ruleId, "maxK40DriftPct", 2.0, 0.5, 10.0);
        double maxRtcSkewSec = ctx.paramDouble(ruleId, "maxRtcSkewSec", 30.0, 5.0, 600.0);

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<MobileHourRollup>> entry : ctx.mobileRollupsByUid().entrySet()) {
            String deviceUid = entry.getKey();
            List<MobileHourRollup> series = entry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            MobileHourRollup latest = series.get(series.size() - 1);
            String label = safeLabel(latest.label, deviceUid);
            String model = latest.deviceModel != null ? latest.deviceModel : "RS-350";
            String fam = latest.equipmentFamily != null ? latest.equipmentFamily : "MOBILE_SPECTROSCOPIC";

            List<Double> runtimeHistory = new ArrayList<>();
            List<Double> stabBase = new ArrayList<>();
            List<Double> fwhmBase = new ArrayList<>();
            Double latestRuntime = null;
            Double latestStabP95 = null;
            Double latestK40 = null;
            Double latestFwhm = null;
            double maxRtcSkew = 0.0;
            int lockLosses7d = 0;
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
                if (r.coldStartStabP95Sec != null) {
                    latestStabP95 = r.coldStartStabP95Sec;
                    if (r.bucketHourEpochSec < window7dStart) stabBase.add(r.coldStartStabP95Sec);
                }
                if (r.k40PeakDriftPct != null) latestK40 = r.k40PeakDriftPct;
                if (r.energyResolutionFwhmPct != null) {
                    latestFwhm = r.energyResolutionFwhmPct;
                    if (r.bucketHourEpochSec < window7dStart) fwhmBase.add(r.energyResolutionFwhmPct);
                }
                if (r.bucketHourEpochSec >= window7dStart) {
                    lockLosses7d += Math.max(0, r.stabilizationLockLossCount);
                    if (r.rtcClockSkewMaxSec != null && Math.abs(r.rtcClockSkewMaxSec) > maxRtcSkew) {
                        maxRtcSkew = Math.abs(r.rtcClockSkewMaxSec);
                    }
                    gpsTotal7d += Math.max(0, r.gpsFixSamples);
                    gpsLost7d += Math.max(0, r.gpsFixLostSamples);
                }
            }

            double runtimeDecayPct = 0.0;
            if (runtimeHistory.size() >= 2) {
                double firstRt = runtimeHistory.get(0);
                double lastRt = runtimeHistory.get(runtimeHistory.size() - 1);
                if (firstRt > 0.0) {
                    runtimeDecayPct = ((firstRt - lastRt) / firstRt) * 100.0;
                }
            }

            boolean battIssue = (latestRuntime != null && latestRuntime < minEstRuntimeMin)
                    || runtimeDecayPct >= runtimeDecayThrPct;
            double baseStabMed = PeerBaselineNormalizer.median(stabBase);
            boolean stabIssue = (latestStabP95 != null
                    && (latestStabP95 > maxStabP95Sec || (baseStabMed > 10.0 && latestStabP95 > baseStabMed * 2.0)))
                    || lockLosses7d >= 3;
            double baseFwhmMed = PeerBaselineNormalizer.median(fwhmBase);
            boolean k40FwhmIssue = (latestK40 != null && Math.abs(latestK40) >= maxK40DriftPct)
                    || (latestFwhm != null && baseFwhmMed > 0.0 && (latestFwhm - baseFwhmMed) >= 1.5);
            double gpsLossPct = gpsTotal7d > 0 ? (100.0 * gpsLost7d) / gpsTotal7d : 0.0;
            boolean rtcGpsIssue = maxRtcSkew > maxRtcSkewSec || (gpsTotal7d >= 20 && gpsLossPct >= 50.0);

            if (battIssue || stabIssue || k40FwhmIssue || rtcGpsIssue) {
                Severity unitStatus = ((latestRuntime != null && latestRuntime < 360.0) || runtimeDecayPct >= 35.0
                        || lockLosses7d >= 5 || (latestK40 != null && Math.abs(latestK40) >= 3.0))
                        ? Severity.MAINTENANCE
                        : Severity.ADVISORY;
                List<String> parts = new ArrayList<>();
                if (battIssue) {
                    parts.add(String.format(Locale.US, "estimated runtime %.0fm (%.1f%% 30d decay)",
                            latestRuntime != null ? latestRuntime : 0.0, Math.max(0.0, runtimeDecayPct)));
                }
                if (stabIssue) {
                    parts.add(String.format(Locale.US, "stabilization p95 %.0fs / %d lock losses in 7d",
                            latestStabP95 != null ? latestStabP95 : 0.0, lockLosses7d));
                }
                if (k40FwhmIssue) {
                    parts.add(String.format(Locale.US, "K-40 drift %.2f%% / FWHM %.2f%%",
                            latestK40 != null ? latestK40 : 0.0, latestFwhm != null ? latestFwhm : 0.0));
                }
                if (rtcGpsIssue) {
                    parts.add(String.format(Locale.US, "RTC skew %.1fs / GPS fix loss %.1f%%", maxRtcSkew, gpsLossPct));
                }
                String observed = String.format(Locale.US, "Mobile unit %s (%s): %s.", label, model, String.join("; ", parts));
                double fwhmDeltaPp = (latestFwhm != null && baseFwhmMed > 0.0) ? (latestFwhm - baseFwhmMed) : 0.0;
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("batteryDecay", battIssue);
                metrics.put("stabilizationIssue", stabIssue);
                metrics.put("k40OrFwhmDrift", k40FwhmIssue);
                metrics.put("rtcOrGpsIssue", rtcGpsIssue);
                if (latestRuntime != null) metrics.put("runtimeMin", SubsystemHealthModels.round1(latestRuntime));
                metrics.put("runtimeDecayPct", SubsystemHealthModels.round1(Math.max(0.0, runtimeDecayPct)));
                if (latestStabP95 != null) metrics.put("stabP95Sec", SubsystemHealthModels.round1(latestStabP95));
                metrics.put("lockLosses", lockLosses7d);
                if (latestK40 != null) metrics.put("k40DriftPct", SubsystemHealthModels.round2(latestK40));
                metrics.put("fwhmDeltaPp", SubsystemHealthModels.round2(fwhmDeltaPp));
                if (latestFwhm != null) metrics.put("fwhmPct", SubsystemHealthModels.round2(latestFwhm));
                metrics.put("rtcSkewSec", SubsystemHealthModels.round1(maxRtcSkew));
                metrics.put("gpsLossPct", SubsystemHealthModels.round1(gpsLossPct));
                metrics.put("detail", observed);

                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_MOBILE_STAB_BATT,
                        unitStatus,
                        deviceUid,
                        label,
                        null,
                        fam,
                        model,
                        parts.size(),
                        30,
                        Math.max(runtimeDecayPct, Math.max(lockLosses7d, maxRtcSkew)),
                        observed,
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
            String label = safeLabel(latest.label, deviceUid);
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
    // 16. DIAG-NET-CORRELATED-DROP
    // =========================================================================
    static List<CorrelatedOutageGroup> detectCorrelatedOutages(List<DisconnectEvent> events, long minEpochMs) {
        List<DisconnectEvent> filtered = new ArrayList<>();
        for (DisconnectEvent ev : events) {
            if (ev != null && ev.epochMillis() >= minEpochMs) {
                filtered.add(ev);
            }
        }
        filtered.sort(Comparator.comparingLong(DisconnectEvent::epochMillis));

        List<CorrelatedOutageGroup> groups = new ArrayList<>();
        int i = 0;
        while (i < filtered.size()) {
            long startMs = filtered.get(i).epochMillis();
            Map<String, String> laneMap = new LinkedHashMap<>();
            long maxDur = 0L;
            int j = i;
            while (j < filtered.size() && (filtered.get(j).epochMillis() - startMs) <= CORRELATED_DROP_WINDOW_MS) {
                DisconnectEvent ev = filtered.get(j);
                laneMap.put(ev.laneUid(), safeLabel(ev.laneLabel(), ev.laneUid()));
                if (ev.durationSeconds() > maxDur) maxDur = ev.durationSeconds();
                j++;
            }
            if (laneMap.size() >= 3) {
                String iso = Instant.ofEpochMilli(startMs).toString();
                String summary = String.format(Locale.US,
                        "%d lanes dropped offline within <=3s — inspect shared Ethernet switch, fiber uplink, or lane power circuit before servicing individual RPMs.",
                        laneMap.size());
                groups.add(new CorrelatedOutageGroup(
                        "burst-" + iso,
                        iso,
                        new ArrayList<>(laneMap.keySet()),
                        new ArrayList<>(laneMap.values()),
                        Math.max(1L, maxDur),
                        summary,
                        (int) (CORRELATED_DROP_WINDOW_MS / 1000L)
                ));
                i = j;
            } else {
                i++;
            }
        }
        return groups;
    }

    public static List<TriggeredAssessment> evaluateNetworkHealthRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long window24hStart = ctx.evaluatedAtEpochSec() - 86_400L;
        List<CorrelatedOutageGroup> outageGroups = ctx.correlatedOutageGroups();
        List<HostHourRollup> hostRollups = ctx.hostRollups();
        HostHealthStatus hostSnapshot = ctx.hostSnapshot();

        int nicErrors24hThr = ctx.paramInt(ruleId, "nicErrors24hThreshold", 100, 10, 100000);
        double ntpOffsetMsThr = ctx.paramDouble(ruleId, "ntpOffsetMsThreshold", 500.0, 50.0, 10000.0);
        double uffLatencyMsThr = ctx.paramDouble(ruleId, "uffSmbLatencyMsThreshold", 5000.0, 500.0, 60000.0);
        int tunnelDrops24hThr = ctx.paramInt(ruleId, "tunnelDrops24hThreshold", 6, 2, 100);

        boolean correlatedBurst = !outageGroups.isEmpty();
        int maxBurstLanes = 0;
        for (CorrelatedOutageGroup g : outageGroups) {
            if (g.affectedLaneUids().size() > maxBurstLanes) {
                maxBurstLanes = g.affectedLaneUids().size();
            }
        }

        int maxPriorNicSpeed = 0;
        Integer latestNicSpeed = hostSnapshot != null ? hostSnapshot.nicLinkSpeedMbps() : null;
        long nicRxTxErrors24h = 0L;
        long nicRxDropped24h = 0L;
        long nicCarrierChanges24h = 0L;
        double maxNtpOffsetMs = hostSnapshot != null && hostSnapshot.ntpOffsetMs() != null
                ? Math.abs(hostSnapshot.ntpOffsetMs()) : 0.0;
        int uffErrors24h = 0;
        double maxUffLatencyMs = 0.0;
        int tunnelDrops24h = 0;

        for (HostHourRollup r : hostRollups) {
            if (r.nicLinkSpeedMbps != null && r.nicLinkSpeedMbps > maxPriorNicSpeed) {
                maxPriorNicSpeed = r.nicLinkSpeedMbps;
            }
            if (r.bucketHourEpochSec >= window24hStart) {
                if (latestNicSpeed == null && r.nicLinkSpeedMbps != null) {
                    latestNicSpeed = r.nicLinkSpeedMbps;
                }
                nicRxTxErrors24h += Math.max(0L, r.nicRxTxErrorsDelta);
                nicRxDropped24h += Math.max(0L, r.nicRxDroppedDelta);
                nicCarrierChanges24h += Math.max(0L, r.nicCarrierChangesDelta);
                if (r.ntpMaxOffsetMs != null && Math.abs(r.ntpMaxOffsetMs) > maxNtpOffsetMs) {
                    maxNtpOffsetMs = Math.abs(r.ntpMaxOffsetMs);
                }
                uffErrors24h += Math.max(0, r.uffSmbErrorCount);
                if (r.uffSmbLatencyP95Ms != null && r.uffSmbLatencyP95Ms > maxUffLatencyMs) {
                    maxUffLatencyMs = r.uffSmbLatencyP95Ms;
                }
                tunnelDrops24h += Math.max(0, r.tunnelDisconnectCount);
            }
        }

        boolean linkSpeedDowngraded = maxPriorNicSpeed >= 1000 && latestNicSpeed != null
                && latestNicSpeed > 0 && latestNicSpeed <= 100;
        boolean nicHardwareErrors = nicRxTxErrors24h >= nicErrors24hThr;
        boolean nicCarrierFlaps = nicCarrierChanges24h >= 3L;
        boolean nicMassiveDrops = nicRxDropped24h >= Math.max(50_000L, (long) nicErrors24hThr * 500L)
                || (correlatedBurst && nicRxDropped24h >= nicErrors24hThr);
        boolean nicDowngrade = linkSpeedDowngraded || nicHardwareErrors || nicCarrierFlaps || nicMassiveDrops;
        boolean ntpDrift = maxNtpOffsetMs > ntpOffsetMsThr;
        boolean uffSmbIssue = uffErrors24h >= 5 || maxUffLatencyMs > uffLatencyMsThr;
        boolean tunnelChurn = tunnelDrops24h >= tunnelDrops24hThr;

        if (correlatedBurst || nicDowngrade || ntpDrift || uffSmbIssue || tunnelChurn) {
            List<String> parts = new ArrayList<>();
            List<String> times = new ArrayList<>();
            if (correlatedBurst) {
                parts.add(String.format(Locale.US, "%d correlated multi-lane outage burst(s) (up to %d lanes within <=3s)",
                        outageGroups.size(), maxBurstLanes));
                times.add(outageGroups.get(outageGroups.size() - 1).occurredAt());
            }
            if (nicDowngrade) {
                List<String> nicParts = new ArrayList<>();
                if (linkSpeedDowngraded) {
                    nicParts.add(String.format(Locale.US, "link speed downgraded from %d Mbps to %d Mbps",
                            maxPriorNicSpeed, latestNicSpeed));
                }
                if (nicHardwareErrors) {
                    nicParts.add(String.format(Locale.US, "%d hardware RX/TX errors in 24h", nicRxTxErrors24h));
                }
                if (nicCarrierFlaps) {
                    nicParts.add(String.format(Locale.US, "%d link carrier changes in 24h", nicCarrierChanges24h));
                }
                if (nicMassiveDrops) {
                    nicParts.add(String.format(Locale.US, "%d sustained RX packet drops in 24h", nicRxDropped24h));
                }
                parts.add("host NIC issue (" + String.join(", ", nicParts) + ")");
            }
            if (ntpDrift) {
                parts.add(String.format(Locale.US, "NTP clock offset %.0f ms (>%.0f ms)", maxNtpOffsetMs, ntpOffsetMsThr));
            }
            if (uffSmbIssue) {
                parts.add(String.format(Locale.US, "Cargo UFF SMB errors=%d, p95 latency=%.0f ms", uffErrors24h, maxUffLatencyMs));
            }
            if (tunnelChurn) {
                parts.add(String.format(Locale.US, "Zero-Trust tunnel/peer churn (%d drops/24h)", tunnelDrops24h));
            }
            Severity sev = (maxBurstLanes >= 5 || (correlatedBurst && nicDowngrade)) ? Severity.CRITICAL : Severity.MAINTENANCE;
            String observed = "Shared network infrastructure anomaly: " + String.join("; ", parts) + ".";
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("correlatedBurst", correlatedBurst);
            metrics.put("burstLanes", maxBurstLanes);
            metrics.put("burstCount", outageGroups.size());
            metrics.put("nicIssue", nicDowngrade);
            metrics.put("nicDegraded", nicDowngrade);
            if (latestNicSpeed != null) metrics.put("nicSpeedMbps", latestNicSpeed);
            if (linkSpeedDowngraded) metrics.put("nicPriorSpeedMbps", maxPriorNicSpeed);
            metrics.put("nicLinkDowngraded", linkSpeedDowngraded);
            metrics.put("nicErrors24h", nicRxTxErrors24h);
            metrics.put("nicDropped24h", nicRxDropped24h);
            metrics.put("nicCarrierChanges24h", nicCarrierChanges24h);
            metrics.put("ntpDrift", ntpDrift);
            metrics.put("ntpOffsetMs", SubsystemHealthModels.round1(maxNtpOffsetMs));
            metrics.put("uffIssue", uffSmbIssue);
            metrics.put("uffSmbIssue", uffSmbIssue);
            metrics.put("uffErrors", uffErrors24h);
            metrics.put("uffLatencyMs", SubsystemHealthModels.round1(maxUffLatencyMs));
            metrics.put("tunnelChurn", tunnelChurn);
            metrics.put("tunnelDrops24h", tunnelDrops24h);
            metrics.put("detail", observed);

            return List.of(new TriggeredAssessment(
                    DtcCode.DIAG_NET_CORRELATED_DROP,
                    sev,
                    "site:network",
                    "Site Network & Uplinks",
                    null,
                    "NETWORK_SWITCH",
                    "host-network",
                    Math.max(1, outageGroups.size() + (nicDowngrade ? 1 : 0) + (ntpDrift ? 1 : 0)),
                    7,
                    Math.max(maxBurstLanes, Math.max(outageGroups.size(), maxNtpOffsetMs / 100.0)),
                    observed,
                    metrics,
                    null,
                    times,
                    ruleId,
                    ruleVersion,
                    null
            ));
        }
        return List.of();
    }

    // =========================================================================
    // 17. DIAG-HOST-STORAGE-THERMAL
    // =========================================================================
    private static final double MIN_DISK_PROJECTION_SPAN_DAYS = 3.0;
    private static final long DISK_PROJECTION_WINDOW_SECONDS = 30L * 86_400L;

    static Double computeProjectedDaysTo85PctDisk(List<HostHourRollup> hostRollups, HostHealthStatus latestSnap) {
        Double snapPct = latestSnap != null ? latestSnap.diskUsedPct() : null;
        if (snapPct != null && snapPct >= 85.0) {
            return 0.0;
        }
        Double currentPct = snapPct;
        long latestRollupSec = Long.MIN_VALUE;
        if (hostRollups != null && !hostRollups.isEmpty()) {
            for (HostHourRollup r : hostRollups) {
                if (r != null && r.diskUsedPct != null && r.bucketHourEpochSec >= latestRollupSec) {
                    latestRollupSec = r.bucketHourEpochSec;
                    currentPct = r.diskUsedPct;
                }
            }
        }
        if (currentPct == null) {
            return null;
        }
        if (currentPct >= 85.0) {
            return 0.0;
        }
        if (latestRollupSec == Long.MIN_VALUE || hostRollups == null || hostRollups.size() < 2) {
            return null;
        }
        long windowStartSec = latestRollupSec - DISK_PROJECTION_WINDOW_SECONDS;
        long t0 = Long.MAX_VALUE;
        for (HostHourRollup r : hostRollups) {
            if (r != null && r.diskUsedPct != null && r.bucketHourEpochSec >= windowStartSec
                    && r.bucketHourEpochSec < t0) {
                t0 = r.bucketHourEpochSec;
            }
        }
        if (t0 == Long.MAX_VALUE) {
            return null;
        }
        List<double[]> points = new ArrayList<>(); // [dayOffset, diskUsedPct]
        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        for (HostHourRollup r : hostRollups) {
            if (r != null && r.diskUsedPct != null && r.bucketHourEpochSec >= windowStartSec) {
                double x = (r.bucketHourEpochSec - t0) / 86_400.0;
                points.add(new double[]{x, r.diskUsedPct});
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
            }
        }
        if (points.size() < 2) {
            return null;
        }
        double spanDays = maxX - minX;
        if (spanDays < MIN_DISK_PROJECTION_SPAN_DAYS) {
            return null;
        }
        double meanX = 0.0;
        double meanY = 0.0;
        for (double[] pt : points) {
            meanX += pt[0];
            meanY += pt[1];
        }
        meanX /= points.size();
        meanY /= points.size();
        double num = 0.0;
        double den = 0.0;
        for (double[] pt : points) {
            double dx = pt[0] - meanX;
            num += dx * (pt[1] - meanY);
            den += dx * dx;
        }
        if (den <= 1e-9) {
            return null;
        }
        double slopePctPerDay = num / den;
        if (slopePctPerDay <= 0.01) {
            return null;
        }
        return SubsystemHealthModels.round1((85.0 - currentPct) / slopePctPerDay);
    }

    public static List<TriggeredAssessment> evaluateHostStorageThermalRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long window24hStart = ctx.evaluatedAtEpochSec() - 86_400L;
        List<HostHourRollup> hostRollups = ctx.hostRollups();
        HostHealthStatus snap = ctx.hostSnapshot();
        GatewayTlsStatus tls = ctx.tlsStatus();
        Double projectedDaysTo85 = ctx.projectedDaysTo85PctDisk();

        double nvmeWearThrPct = ctx.paramDouble(ruleId, "nvmeWearThresholdPct", 80.0, 50.0, 99.0);
        double diskUsedThrPct = ctx.paramDouble(ruleId, "diskUsedThresholdPct", 85.0, 60.0, 98.0);
        double diskProjDaysThr = ctx.paramDouble(ruleId, "diskProjectionDaysThreshold", 30.0, 3.0, 180.0);
        int throttleHoursThr = ctx.paramInt(ruleId, "thermalThrottleHours24h", 3, 1, 24);
        int tlsExpiryDaysThr = ctx.paramInt(ruleId, "tlsExpiryDaysThreshold", 30, 3, 90);

        Double nvmeWear = snap != null ? snap.nvmeWearPctUsed() : null;
        Double nvmeSpare = snap != null ? snap.nvmeAvailableSparePct() : null;
        Long nvmeMediaErrors = snap != null ? snap.nvmeMediaErrors() : null;
        Double usbWear = snap != null ? snap.usbBackupWearPctUsed() : null;
        Double backupAgeH = snap != null ? snap.hoursSinceVerifiedBackup() : null;
        Boolean backupEnabled = snap != null ? snap.backupEnabled() : null;
        Double diskPct = snap != null ? snap.diskUsedPct() : null;
        Integer tlsDays = (tls != null && tls.available() && tls.daysRemaining() != null)
                ? tls.daysRemaining().intValue() : null;

        int throttleHours24h = 0;
        for (HostHourRollup r : hostRollups) {
            if (r.bucketHourEpochSec >= window24hStart) {
                if (r.cpuThermalThrottleDelta > 0) throttleHours24h++;
                if (nvmeWear == null && r.nvmeWearPctUsed != null) nvmeWear = r.nvmeWearPctUsed;
                if (nvmeSpare == null && r.nvmeAvailableSparePct != null) nvmeSpare = r.nvmeAvailableSparePct;
                if (nvmeMediaErrors == null && r.nvmeMediaErrors != null) nvmeMediaErrors = r.nvmeMediaErrors;
                if (usbWear == null && r.usbBackupWearPctUsed != null) usbWear = r.usbBackupWearPctUsed;
                if (backupAgeH == null && r.hoursSinceVerifiedBackup != null) backupAgeH = r.hoursSinceVerifiedBackup;
                if (backupEnabled == null && r.backupEnabled != null) backupEnabled = r.backupEnabled;
                if (diskPct == null && r.diskUsedPct != null) diskPct = r.diskUsedPct;
                if (tlsDays == null && r.tlsCertDaysRemaining != null) tlsDays = r.tlsCertDaysRemaining;
            }
        }

        boolean smartWear = (nvmeWear != null && nvmeWear >= nvmeWearThrPct)
                || (usbWear != null && usbWear >= nvmeWearThrPct)
                || (nvmeSpare != null && nvmeSpare <= 15.0)
                || (nvmeMediaErrors != null && nvmeMediaErrors > 0L);
        boolean thermalThrottle = throttleHours24h >= throttleHoursThr;
        boolean diskBurn = (projectedDaysTo85 != null && projectedDaysTo85 <= diskProjDaysThr)
                || (diskPct != null && diskPct >= diskUsedThrPct);
        boolean staleBackup = Boolean.TRUE.equals(backupEnabled) && backupAgeH != null && backupAgeH > 48.0;
        boolean tlsExpiry = tlsDays != null && tlsDays <= tlsExpiryDaysThr;

        if (smartWear || thermalThrottle || diskBurn || staleBackup || tlsExpiry) {
            List<String> parts = new ArrayList<>();
            boolean critical = false;
            if (smartWear) {
                if (nvmeMediaErrors != null && nvmeMediaErrors > 0L) critical = true;
                if (nvmeWear != null && nvmeWear >= 90.0) critical = true;
                if (nvmeSpare != null && nvmeSpare <= 10.0) critical = true;
                parts.add(String.format(Locale.US, "SMART health warning (NVMe wear=%s%%, spare=%s%%, mediaErrors=%s, USB wear=%s%%)",
                        nvmeWear != null ? SubsystemHealthModels.round1(nvmeWear) : "n/a",
                        nvmeSpare != null ? SubsystemHealthModels.round1(nvmeSpare) : "n/a",
                        nvmeMediaErrors != null ? nvmeMediaErrors : "n/a",
                        usbWear != null ? SubsystemHealthModels.round1(usbWear) : "n/a"));
            }
            if (thermalThrottle) {
                parts.add(String.format(Locale.US, "CPU thermal throttling recorded in %d hours of the last 24h", throttleHours24h));
            }
            if (diskBurn) {
                if ((projectedDaysTo85 != null && projectedDaysTo85 <= 7.0) || (diskPct != null && diskPct >= 90.0)) {
                    critical = true;
                }
                if (projectedDaysTo85 != null && projectedDaysTo85 > 0.0) {
                    parts.add(String.format(Locale.US, "disk utilization %.1f%% (projected ~%.1f days to 85%% threshold)",
                            diskPct != null ? diskPct : 0.0, projectedDaysTo85));
                } else {
                    parts.add(String.format(Locale.US, "disk utilization %.1f%% (at or above %.0f%% threshold)",
                            diskPct != null ? diskPct : 0.0, diskUsedThrPct));
                }
            }
            if (staleBackup) {
                parts.add(String.format(Locale.US, "last verified backup is %.1fh old (>48h)", backupAgeH));
            }
            if (tlsExpiry) {
                if (tlsDays <= 7) critical = true;
                parts.add(String.format(Locale.US, "gateway TLS certificate expires in %d day(s)", tlsDays));
            }
            String observed = "Host storage/thermal/maintenance warning: " + String.join("; ", parts) + ".";
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("nvmeIssue", smartWear);
            metrics.put("smartWear", smartWear);
            if (nvmeWear != null) metrics.put("nvmeWearPct", SubsystemHealthModels.round1(nvmeWear));
            if (nvmeSpare != null) metrics.put("nvmeSparePct", SubsystemHealthModels.round1(nvmeSpare));
            if (nvmeMediaErrors != null) metrics.put("nvmeMediaErrors", nvmeMediaErrors);
            if (usbWear != null) metrics.put("usbBackupWearPct", SubsystemHealthModels.round1(usbWear));
            metrics.put("thermalThrottle", thermalThrottle);
            metrics.put("thermalThrottleHours24h", throttleHours24h);
            metrics.put("diskPressure", diskBurn);
            metrics.put("diskBurnRate", diskBurn);
            if (diskPct != null) metrics.put("diskUsedPct", SubsystemHealthModels.round1(diskPct));
            if (projectedDaysTo85 != null) metrics.put("diskDaysTo85", SubsystemHealthModels.round1(projectedDaysTo85));
            metrics.put("staleBackup", staleBackup);
            if (backupAgeH != null) metrics.put("backupAgeHours", SubsystemHealthModels.round1(backupAgeH));
            metrics.put("tlsExpiring", tlsExpiry);
            metrics.put("tlsExpiry", tlsExpiry);
            if (tlsDays != null) metrics.put("tlsDaysRemaining", tlsDays);
            metrics.put("detail", observed);

            return List.of(new TriggeredAssessment(
                    DtcCode.DIAG_HOST_STORAGE_THERMAL,
                    critical ? Severity.CRITICAL : Severity.MAINTENANCE,
                    "host:server",
                    "OSCAR Host Server",
                    null,
                    "HOST_SERVER",
                    snap != null ? snap.osFamily() : null,
                    parts.size(),
                    30,
                    nvmeWear != null ? nvmeWear : Math.max(throttleHours24h, diskPct != null ? diskPct : 1.0),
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

    // =========================================================================
    // 18. DIAG-UPS-POWER-QUALITY
    // =========================================================================
    public static List<TriggeredAssessment> evaluateUpsPowerQualityRule(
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

    // =========================================================================
    // 20. DIAG-GAMMA-SEASONAL (Multi-Year Seasonal Amplitude, YoY Quiet Drift & YoY Peak Fano)
    // =========================================================================
    public static List<TriggeredAssessment> evaluateGammaSeasonalRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        return SeasonalAnalysisEngine.evaluateRule(ctx, ruleId, ruleVersion);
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
            ind.targetLabel = trig.targetLabel();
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
                    trig.code().domain(), trig.code().subsystemType(), trig.targetUid(), trig.targetLabel());

            // Layer 2 Modular Advisor Enrichment (honoring optional rule-suggested advisorId)
            EquipmentProfile profile = new EquipmentProfile(
                    trig.equipmentFamily(),
                    trig.driverModel(),
                    trig.driverModel(),
                    trig.code().subsystemType().name(),
                    trig.targetUid(),
                    trig.targetLabel()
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
            if (!isPerLaneSensorTarget(prev.domain, prev.subsystemType, prev.targetUid, prev.targetLabel)) {
                prev.drilldownLinks = new DrilldownLinks(null, null);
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
            return safeStr(a.targetLabel).compareToIgnoreCase(safeStr(b.targetLabel));
        });
        return sorted;
    }

    // =========================================================================
    // Fleet Matrix & Sparkline Builders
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

        List<FleetMatrixRow> rows = new ArrayList<>();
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
            rows.add(new FleetMatrixRow(
                    uid,
                    safeLabel(latest.laneLabel, uid),
                    DiagnosticDomain.SENSORS.name(),
                    safeFamily(latest.equipmentFamily),
                    latest.operationalView,
                    states
            ));
        }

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
            rows.add(new FleetMatrixRow(
                    uid,
                    safeLabel(latest.label, uid),
                    DiagnosticDomain.SENSORS.name(),
                    latest.equipmentFamily != null ? latest.equipmentFamily : "MOBILE_SPECTROSCOPIC",
                    null,
                    states
            ));
        }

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

    private static SparklineSeries buildNeutronSparkline(List<LaneHourRollup> series, int maxPoints) {
        if (series == null || series.isEmpty()) {
            return new SparklineSeries(List.of(), List.of(), List.of());
        }
        int start = Math.max(0, series.size() - maxPoints);
        List<String> ts = new ArrayList<>();
        List<Double> vals = new ArrayList<>();
        for (int i = start; i < series.size(); i++) {
            LaneHourRollup r = series.get(i);
            ts.add(SubsystemHealthModels.hourIso(r.bucketHourEpochSec));
            vals.add(SubsystemHealthModels.round3(r.neutronBgMean));
        }
        return new SparklineSeries(ts, vals, List.of());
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

    private static boolean hasValid4Channels(double[] ch) {
        if (ch == null || ch.length != 4) {
            return false;
        }
        for (double v : ch) {
            if (!Double.isFinite(v) || v <= 0.0) {
                return false;
            }
        }
        return true;
    }

    private static String dominantPortalFamily(Map<String, List<LaneHourRollup>> lanes) {
        Map<String, Integer> counts = new HashMap<>();
        for (List<LaneHourRollup> list : lanes.values()) {
            if (list != null && !list.isEmpty()) {
                counts.merge(safeFamily(list.get(list.size() - 1).equipmentFamily), 1, Integer::sum);
            }
        }
        return counts.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse("HOST_SERVER");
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

    private static String safeLabel(String label, String fallback) {
        return (label != null && !label.isBlank()) ? label.trim() : safeStr(fallback);
    }

    private static String safeFamily(String family) {
        return (family != null && !family.isBlank()) ? family.trim() : "GENERIC_RPM";
    }

    private static String safeStr(String s) {
        return s != null ? s : "";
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

    private static List<String> tailList(List<String> list, int max) {
        if (list == null || list.isEmpty()) return List.of();
        if (list.size() <= max) return new ArrayList<>(list);
        return new ArrayList<>(list.subList(list.size() - max, list.size()));
    }
}
