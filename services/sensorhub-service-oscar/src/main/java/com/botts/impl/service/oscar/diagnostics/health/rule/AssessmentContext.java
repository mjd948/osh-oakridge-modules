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

package com.botts.impl.service.oscar.diagnostics.health.rule;

import com.botts.impl.service.oscar.diagnostics.GatewayTlsCertInspector.GatewayTlsStatus;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector.UpsStatus;
import com.botts.impl.service.oscar.diagnostics.health.HostHealthStatusInspector.HostHealthStatus;
import com.botts.impl.service.oscar.diagnostics.health.PeerBaselineNormalizer.PeerBaselineResult;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemDiagnosticsConfig;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.CorrelatedOutageGroup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DisconnectEvent;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneMonthSeasonalSummary;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.SparklineSeries;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.TamperEvent;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable read-only input context passed to every Layer 1 {@link SubsystemAssessmentRule}
 * during a subsystem health evaluation cycle.
 */
public final class AssessmentContext {

    public record OccSpeedPeerStats(
            int totalLanes,
            int lanesWithAnyValidSpeed,
            Double peerMedianGammaAlarmRatePct
    ) {}

    private final Map<String, List<LaneHourRollup>> laneRollupsByUid;
    private final Map<String, List<MobileHourRollup>> mobileRollupsByUid;
    private final List<HostHourRollup> hostRollups;
    private final List<DisconnectEvent> disconnectEvents;
    private final List<TamperEvent> tamperEvents;
    private final PeerBaselineResult peerBaseline;
    private final Map<String, Set<Long>> rainfallHoursByLane;
    private final List<CorrelatedOutageGroup> correlatedOutageGroups;
    private final Map<String, Double> laneDailyOcc48h;
    private final HostHealthStatus hostSnapshot;
    private final UpsStatus upsSnapshot;
    private final GatewayTlsStatus tlsStatus;
    private final SubsystemDiagnosticsConfig config;
    private final Instant evaluatedAt;

    // Precomputed cross-lane derived baselines shared across rules
    private final double sitePeerMedianGammaFano;
    private final OccSpeedPeerStats occSpeedPeerStats;
    private final Set<String> powerLossTamperLanes;
    private final Map<Long, Integer> simultaneousRebootLaneCountByHour;
    private final Double projectedDaysTo85PctDisk;
    private final Map<String, List<LaneMonthSeasonalSummary>> laneMonthlySeasonalSummariesByUid;
    private final ZoneId seasonalTimeZone;
    private final Map<String, Map<String, Object>> parsedOverrides;

    public AssessmentContext(
            Map<String, List<LaneHourRollup>> laneRollupsByUid,
            Map<String, List<MobileHourRollup>> mobileRollupsByUid,
            List<HostHourRollup> hostRollups,
            List<DisconnectEvent> disconnectEvents,
            List<TamperEvent> tamperEvents,
            PeerBaselineResult peerBaseline,
            Map<String, Set<Long>> rainfallHoursByLane,
            List<CorrelatedOutageGroup> correlatedOutageGroups,
            Map<String, Double> laneDailyOcc48h,
            HostHealthStatus hostSnapshot,
            UpsStatus upsSnapshot,
            GatewayTlsStatus tlsStatus,
            SubsystemDiagnosticsConfig config,
            Instant evaluatedAt
    ) {
        this(
                laneRollupsByUid,
                mobileRollupsByUid,
                hostRollups,
                disconnectEvents,
                tamperEvents,
                peerBaseline,
                rainfallHoursByLane,
                correlatedOutageGroups,
                laneDailyOcc48h,
                hostSnapshot,
                upsSnapshot,
                tlsStatus,
                config,
                evaluatedAt,
                Double.NaN,
                new OccSpeedPeerStats(laneRollupsByUid != null ? laneRollupsByUid.size() : 0, 0, null),
                Set.of(),
                Map.of(),
                null
        );
    }

    public AssessmentContext(
            Map<String, List<LaneHourRollup>> laneRollupsByUid,
            Map<String, List<MobileHourRollup>> mobileRollupsByUid,
            List<HostHourRollup> hostRollups,
            List<DisconnectEvent> disconnectEvents,
            List<TamperEvent> tamperEvents,
            PeerBaselineResult peerBaseline,
            Map<String, Set<Long>> rainfallHoursByLane,
            List<CorrelatedOutageGroup> correlatedOutageGroups,
            Map<String, Double> laneDailyOcc48h,
            HostHealthStatus hostSnapshot,
            UpsStatus upsSnapshot,
            GatewayTlsStatus tlsStatus,
            SubsystemDiagnosticsConfig config,
            Instant evaluatedAt,
            double sitePeerMedianGammaFano,
            OccSpeedPeerStats occSpeedPeerStats,
            Set<String> powerLossTamperLanes,
            Map<Long, Integer> simultaneousRebootLaneCountByHour,
            Double projectedDaysTo85PctDisk
    ) {
        this(
                laneRollupsByUid,
                mobileRollupsByUid,
                hostRollups,
                disconnectEvents,
                tamperEvents,
                peerBaseline,
                rainfallHoursByLane,
                correlatedOutageGroups,
                laneDailyOcc48h,
                hostSnapshot,
                upsSnapshot,
                tlsStatus,
                config,
                evaluatedAt,
                sitePeerMedianGammaFano,
                occSpeedPeerStats,
                powerLossTamperLanes,
                simultaneousRebootLaneCountByHour,
                projectedDaysTo85PctDisk,
                Map.of(),
                ZoneId.systemDefault()
        );
    }

    public AssessmentContext(
            Map<String, List<LaneHourRollup>> laneRollupsByUid,
            Map<String, List<MobileHourRollup>> mobileRollupsByUid,
            List<HostHourRollup> hostRollups,
            List<DisconnectEvent> disconnectEvents,
            List<TamperEvent> tamperEvents,
            PeerBaselineResult peerBaseline,
            Map<String, Set<Long>> rainfallHoursByLane,
            List<CorrelatedOutageGroup> correlatedOutageGroups,
            Map<String, Double> laneDailyOcc48h,
            HostHealthStatus hostSnapshot,
            UpsStatus upsSnapshot,
            GatewayTlsStatus tlsStatus,
            SubsystemDiagnosticsConfig config,
            Instant evaluatedAt,
            double sitePeerMedianGammaFano,
            OccSpeedPeerStats occSpeedPeerStats,
            Set<String> powerLossTamperLanes,
            Map<Long, Integer> simultaneousRebootLaneCountByHour,
            Double projectedDaysTo85PctDisk,
            Map<String, List<LaneMonthSeasonalSummary>> laneMonthlySeasonalSummariesByUid,
            ZoneId seasonalTimeZone
    ) {
        this.laneRollupsByUid = freezeListMap(laneRollupsByUid);
        this.mobileRollupsByUid = freezeListMap(mobileRollupsByUid);
        this.hostRollups = hostRollups != null ? List.copyOf(hostRollups) : List.of();
        this.disconnectEvents = disconnectEvents != null ? List.copyOf(disconnectEvents) : List.of();
        this.tamperEvents = tamperEvents != null ? List.copyOf(tamperEvents) : List.of();
        this.peerBaseline = Objects.requireNonNull(peerBaseline, "peerBaseline");
        this.rainfallHoursByLane = freezeSetMap(rainfallHoursByLane);
        this.correlatedOutageGroups = correlatedOutageGroups != null ? List.copyOf(correlatedOutageGroups) : List.of();
        this.laneDailyOcc48h = laneDailyOcc48h != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(laneDailyOcc48h))
                : Map.of();
        this.hostSnapshot = hostSnapshot;
        this.upsSnapshot = upsSnapshot;
        this.tlsStatus = tlsStatus;
        this.config = config != null ? config : new SubsystemDiagnosticsConfig();
        this.evaluatedAt = evaluatedAt != null ? evaluatedAt : Instant.now();
        this.sitePeerMedianGammaFano = sitePeerMedianGammaFano;
        this.occSpeedPeerStats = occSpeedPeerStats != null
                ? occSpeedPeerStats
                : new OccSpeedPeerStats(this.laneRollupsByUid.size(), 0, null);
        this.powerLossTamperLanes = powerLossTamperLanes != null ? Set.copyOf(powerLossTamperLanes) : Set.of();
        this.simultaneousRebootLaneCountByHour = simultaneousRebootLaneCountByHour != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(simultaneousRebootLaneCountByHour))
                : Map.of();
        this.projectedDaysTo85PctDisk = projectedDaysTo85PctDisk;
        this.laneMonthlySeasonalSummariesByUid = freezeListMap(laneMonthlySeasonalSummariesByUid);
        this.seasonalTimeZone = seasonalTimeZone != null ? seasonalTimeZone : ZoneId.systemDefault();
        this.parsedOverrides = this.config.parseRuleParameterOverrides();
    }

    public Map<String, List<LaneHourRollup>> laneRollupsByUid() {
        return laneRollupsByUid;
    }

    public Map<String, List<MobileHourRollup>> mobileRollupsByUid() {
        return mobileRollupsByUid;
    }

    public List<HostHourRollup> hostRollups() {
        return hostRollups;
    }

    public List<DisconnectEvent> disconnectEvents() {
        return disconnectEvents;
    }

    public List<TamperEvent> tamperEvents() {
        return tamperEvents;
    }

    public PeerBaselineResult peerBaseline() {
        return peerBaseline;
    }

    public Map<String, Set<Long>> rainfallHoursByLane() {
        return rainfallHoursByLane;
    }

    public Set<Long> rainfallHoursForLane(String laneUid) {
        return rainfallHoursByLane.getOrDefault(laneUid, Set.of());
    }

    public List<CorrelatedOutageGroup> correlatedOutageGroups() {
        return correlatedOutageGroups;
    }

    public Map<String, Double> laneDailyOcc48h() {
        return laneDailyOcc48h;
    }

    public HostHealthStatus hostSnapshot() {
        return hostSnapshot;
    }

    public UpsStatus upsSnapshot() {
        return upsSnapshot;
    }

    public GatewayTlsStatus tlsStatus() {
        return tlsStatus;
    }

    public SubsystemDiagnosticsConfig config() {
        return config;
    }

    public Instant evaluatedAt() {
        return evaluatedAt;
    }

    public long evaluatedAtEpochSec() {
        return evaluatedAt.getEpochSecond();
    }

    public double sitePeerMedianGammaFano() {
        return sitePeerMedianGammaFano;
    }

    public OccSpeedPeerStats occSpeedPeerStats() {
        return occSpeedPeerStats;
    }

    public Set<String> powerLossTamperLanes() {
        return powerLossTamperLanes;
    }

    public Map<Long, Integer> simultaneousRebootLaneCountByHour() {
        return simultaneousRebootLaneCountByHour;
    }

    public int simultaneousRebootLaneCountAt(long bucketHourEpochSec) {
        return simultaneousRebootLaneCountByHour.getOrDefault(bucketHourEpochSec, 0);
    }

    public Double projectedDaysTo85PctDisk() {
        return projectedDaysTo85PctDisk;
    }

    public Map<String, List<LaneMonthSeasonalSummary>> laneMonthlySeasonalSummariesByUid() {
        return laneMonthlySeasonalSummariesByUid;
    }

    public ZoneId seasonalTimeZone() {
        return seasonalTimeZone;
    }

    /**
     * Resolves a validated, strictly clamped {@code double} rule parameter override from
     * {@link SubsystemDiagnosticsConfig#ruleParameterOverridesJson}, falling back to
     * {@code defaultVal} (also clamped to {@code [min, max]}) when absent or invalid.
     */
    public double paramDouble(String ruleId, String paramName, double defaultVal, double min, double max) {
        return resolveDouble(parsedOverrides, ruleId, paramName, defaultVal, min, max);
    }

    /**
     * Resolves a validated, strictly clamped {@code int} rule parameter override from
     * {@link SubsystemDiagnosticsConfig#ruleParameterOverridesJson}, falling back to
     * {@code defaultVal} (also clamped to {@code [min, max]}) when absent or invalid.
     */
    public int paramInt(String ruleId, String paramName, int defaultVal, int min, int max) {
        return resolveInt(parsedOverrides, ruleId, paramName, defaultVal, min, max);
    }

    /**
     * Resolves a validated {@code boolean} rule parameter override from
     * {@link SubsystemDiagnosticsConfig#ruleParameterOverridesJson}, falling back to
     * {@code defaultVal} when absent or invalid.
     */
    public boolean paramBoolean(String ruleId, String paramName, boolean defaultVal) {
        return resolveBoolean(parsedOverrides, ruleId, paramName, defaultVal);
    }

    public static double resolveDouble(
            Map<String, Map<String, Object>> overrides,
            String ruleId,
            String paramName,
            double defaultVal,
            double min,
            double max
    ) {
        double lo = Math.min(min, max);
        double hi = Math.max(min, max);
        double resolved = Double.isFinite(defaultVal) ? defaultVal : lo;
        Object raw = lookupOverride(overrides, ruleId, paramName);
        if (raw instanceof Number n) {
            double v = n.doubleValue();
            if (Double.isFinite(v)) {
                resolved = v;
            }
        } else if (raw instanceof String s) {
            try {
                double v = Double.parseDouble(s.trim());
                if (Double.isFinite(v)) {
                    resolved = v;
                }
            } catch (NumberFormatException ignored) {
                // Keep default on malformed string override.
            }
        }
        return Math.max(lo, Math.min(hi, resolved));
    }

    public static int resolveInt(
            Map<String, Map<String, Object>> overrides,
            String ruleId,
            String paramName,
            int defaultVal,
            int min,
            int max
    ) {
        int lo = Math.min(min, max);
        int hi = Math.max(min, max);
        int resolved = defaultVal;
        Object raw = lookupOverride(overrides, ruleId, paramName);
        if (raw instanceof Number n) {
            double v = n.doubleValue();
            if (Double.isFinite(v)) {
                resolved = (int) Math.round(v);
            }
        } else if (raw instanceof String s) {
            try {
                double v = Double.parseDouble(s.trim());
                if (Double.isFinite(v)) {
                    resolved = (int) Math.round(v);
                }
            } catch (NumberFormatException ignored) {
                // Keep default on malformed string override.
            }
        }
        return Math.max(lo, Math.min(hi, resolved));
    }

    public static boolean resolveBoolean(
            Map<String, Map<String, Object>> overrides,
            String ruleId,
            String paramName,
            boolean defaultVal
    ) {
        Object raw = lookupOverride(overrides, ruleId, paramName);
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof String s) {
            String trimmed = s.trim();
            if ("true".equalsIgnoreCase(trimmed)) {
                return true;
            }
            if ("false".equalsIgnoreCase(trimmed)) {
                return false;
            }
        }
        return defaultVal;
    }

    private static Object lookupOverride(
            Map<String, Map<String, Object>> overrides,
            String ruleId,
            String paramName
    ) {
        if (overrides == null || ruleId == null || paramName == null) {
            return null;
        }
        Map<String, Object> ruleMap = overrides.get(ruleId);
        return ruleMap != null ? ruleMap.get(paramName) : null;
    }

    /**
     * Convenience helper for custom rules building a gamma sparkline paired with site peer medians.
     */
    public SparklineSeries buildGammaSparkline(List<LaneHourRollup> series, int maxPoints) {
        if (series == null || series.isEmpty()) {
            return null;
        }
        int start = Math.max(0, series.size() - Math.max(1, maxPoints));
        List<String> ts = new ArrayList<>();
        List<Double> vals = new ArrayList<>();
        List<Double> peer = new ArrayList<>();
        for (int i = start; i < series.size(); i++) {
            LaneHourRollup r = series.get(i);
            if (r == null || r.gammaSampleCount <= 0L) continue;
            ts.add(SubsystemHealthModels.hourIso(r.bucketHourEpochSec));
            vals.add(SubsystemHealthModels.round2(r.gammaBgMean));
            Double pm = peerBaseline.siteMedianGammaAt(r.bucketHourEpochSec);
            peer.add(pm != null ? SubsystemHealthModels.round2(pm) : null);
        }
        return ts.isEmpty() ? null : new SparklineSeries(ts, vals, peer);
    }

    /**
     * Convenience helper for custom rules building a neutron sparkline.
     */
    public SparklineSeries buildNeutronSparkline(List<LaneHourRollup> series, int maxPoints) {
        if (series == null || series.isEmpty()) {
            return null;
        }
        int start = Math.max(0, series.size() - Math.max(1, maxPoints));
        List<String> ts = new ArrayList<>();
        List<Double> vals = new ArrayList<>();
        List<Double> peer = new ArrayList<>();
        for (int i = start; i < series.size(); i++) {
            LaneHourRollup r = series.get(i);
            if (r == null || r.neutronSampleCount <= 0L) continue;
            ts.add(SubsystemHealthModels.hourIso(r.bucketHourEpochSec));
            vals.add(SubsystemHealthModels.round3(r.neutronBgMean));
            peer.add(null);
        }
        return ts.isEmpty() ? null : new SparklineSeries(ts, vals, peer);
    }

    private static <T> Map<String, List<T>> freezeListMap(Map<String, List<T>> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, List<T>> copy = new LinkedHashMap<>(raw.size());
        for (Map.Entry<String, List<T>> e : raw.entrySet()) {
            if (e.getKey() != null) {
                copy.put(e.getKey(), e.getValue() != null ? List.copyOf(e.getValue()) : List.of());
            }
        }
        return Collections.unmodifiableMap(copy);
    }

    private static <T> Map<String, Set<T>> freezeSetMap(Map<String, Set<T>> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<T>> copy = new LinkedHashMap<>(raw.size());
        for (Map.Entry<String, Set<T>> e : raw.entrySet()) {
            if (e.getKey() != null) {
                copy.put(e.getKey(), e.getValue() != null ? Set.copyOf(e.getValue()) : Set.of());
            }
        }
        return Collections.unmodifiableMap(copy);
    }
}
