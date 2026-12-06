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

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceAnnotation;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Pure rollup-backed Automated Post-Maintenance Before/After Verification engine (zero DuckDB,
 * zero SQL). Pairs each technician {@link ServiceAnnotation} with trailing 7-day pre-service
 * {@code [t - 7d, t)} vs. 7-day post-service {@code [t, min(t + 7d, now)]} hourly rollups from
 * {@link SubsystemHealthStore} to objectively measure whether observed telemetry improved,
 * remained unchanged, or worsened after maintenance.
 */
public final class PostMaintenanceVerificationEngine {

    public static final int SCHEMA_VERSION = 1;
    public static final long WINDOW_SECONDS = 7L * 86_400L;
    public static final double FULL_WINDOW_DAYS = 7.0;
    public static final int FULL_WINDOW_HOURS = 168;
    public static final int FULL_POST_HOURS_THRESHOLD = 144;
    public static final int MIN_SUFFICIENT_HOURS = 6;
    public static final double IMPROVED_THRESHOLD_PCT = 20.0;
    public static final double WORSENED_THRESHOLD_PCT = 15.0;

    public static final String STATUS_VERIFIED_IMPROVED = "VERIFIED_IMPROVED";
    public static final String STATUS_UNCHANGED_ESCALATE = "UNCHANGED_ESCALATE";
    public static final String STATUS_WORSENED_ESCALATE = "WORSENED_ESCALATE";
    public static final String STATUS_PENDING_POST_WINDOW = "PENDING_POST_WINDOW";
    public static final String STATUS_INSUFFICIENT_DATA = "INSUFFICIENT_DATA";

    public static final String OUTCOME_IMPROVED = "IMPROVED";
    public static final String OUTCOME_UNCHANGED = "UNCHANGED";
    public static final String OUTCOME_WORSENED = "WORSENED";

    // Canonical metric keys
    public static final String METRIC_DIURNAL_GAMMA_SWING = "diurnalGammaSwingPct";
    public static final String METRIC_CHANNEL_ALIGNMENT = "maxChannelAlignmentDivergencePct";
    public static final String METRIC_GAMMA_FANO = "medianGammaFanoRatio";
    public static final String METRIC_GAMMA_HIGH_RATE = "gammaHighPer100Hours";
    public static final String METRIC_OCR_CONFIDENCE = "ocrConfidenceP50";
    public static final String METRIC_GHOST_OCCUPANCY = "ghostOccupancyCount";
    public static final String METRIC_RPM_OFFLINE_MIN = "rpmOfflineMinutes";
    public static final String METRIC_TAMPER_TRANSITIONS = "tamperTransitions";

    public static final String METRIC_MOBILE_STAB_P95 = "coldStartStabP95Sec";
    public static final String METRIC_MOBILE_RUNTIME = "estimatedFullRuntimeMin";
    public static final String METRIC_MOBILE_K40_DRIFT = "k40PeakDriftPct";
    public static final String METRIC_MOBILE_FWHM = "energyResolutionFwhmPct";
    public static final String METRIC_MOBILE_LOCK_LOSS = "stabilizationLockLossCount";

    public static final String METRIC_HOST_UPS_RUNTIME = "upsFullChargeRuntimeMin";
    public static final String METRIC_HOST_UPS_EVENTS = "upsPowerEventCount";
    public static final String METRIC_HOST_CPU_TEMP = "maxCpuTempC";
    public static final String METRIC_HOST_NVME_TEMP = "maxNvmeTempC";
    public static final String METRIC_HOST_NIC_ERRORS = "nicErrorCount";

    public static final String METRIC_NET_DISCONNECTS = "correlatedDisconnectCount";
    public static final String METRIC_NET_OFFLINE_MIN = "siteOfflineMinutes";

    private PostMaintenanceVerificationEngine() {
    }

    public record MetricDelta(
            String metricKey,
            String label,
            String unit,
            boolean higherIsBetter,
            double preValue,
            double postValue,
            double deltaAbsolute,
            double deltaPct,
            String outcome
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("metricKey", metricKey);
            m.put("label", label);
            m.put("unit", unit);
            m.put("higherIsBetter", higherIsBetter);
            m.put("preValue", preValue);
            m.put("postValue", postValue);
            m.put("deltaAbsolute", deltaAbsolute);
            m.put("deltaPct", deltaPct);
            m.put("outcome", outcome);
            return m;
        }
    }

    public record PostMaintenanceVerification(
            String annotationId,
            String status,
            int preWindowHours,
            int postWindowHours,
            double daysElapsedSinceService,
            String primaryMetricKey,
            String primaryMetricLabel,
            Double preValue,
            Double postValue,
            Double deltaPct,
            String unit,
            boolean improved,
            boolean escalateRecommended,
            String summary,
            List<MetricDelta> metricDeltas
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("annotationId", annotationId);
            m.put("status", status);
            m.put("preWindowHours", preWindowHours);
            m.put("postWindowHours", postWindowHours);
            m.put("daysElapsedSinceService", SubsystemHealthModels.round2(daysElapsedSinceService));
            m.put("primaryMetricKey", primaryMetricKey);
            m.put("primaryMetricLabel", primaryMetricLabel);
            m.put("preValue", preValue);
            m.put("postValue", postValue);
            m.put("deltaPct", deltaPct);
            m.put("unit", unit);
            m.put("improved", improved);
            m.put("escalateRecommended", escalateRecommended);
            m.put("summary", summary);
            List<Map<String, Object>> deltaMaps = new ArrayList<>(metricDeltas != null ? metricDeltas.size() : 0);
            if (metricDeltas != null) {
                for (MetricDelta md : metricDeltas) {
                    deltaMaps.add(md.toMap());
                }
            }
            m.put("metricDeltas", deltaMaps);
            return m;
        }

        public Map<String, Object> toEnrichedMap(ServiceAnnotation ann) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("annotationId", annotationId);
            if (ann != null) {
                m.put("scopeType", ann.scopeType);
                m.put("targetUid", ann.targetUid);
                m.put("targetLabel", ann.targetLabel);
                m.put("serviceTimeUtc", ann.serviceTimeUtc);
                m.put("category", ann.category);
                m.put("annotationSummary", ann.summary);
                m.put("author", ann.author);
                m.put("linkedIndicatorIds", ann.linkedIndicatorIds != null ? ann.linkedIndicatorIds : List.of());
            }
            m.putAll(toMap());
            return m;
        }
    }

    private record MetricCandidate(
            MetricDelta delta,
            double improvementPct,
            double preAbnormalityScore,
            boolean postStillAbnormal
    ) {}

    public static Map<String, PostMaintenanceVerification> evaluateAllByAnnotationId(
            SubsystemHealthStore store,
            Collection<ServiceAnnotation> annotations,
            Collection<DiagnosticIndicator> indicators,
            Instant now
    ) {
        if (annotations == null || annotations.isEmpty()) {
            return Map.of();
        }
        Map<String, DiagnosticIndicator> indicatorsById = new HashMap<>();
        if (indicators != null) {
            for (DiagnosticIndicator ind : indicators) {
                if (ind != null && ind.indicatorId != null && !ind.indicatorId.isBlank()) {
                    indicatorsById.put(ind.indicatorId, ind);
                }
            }
        }
        Instant effectiveNow = now != null ? now : Instant.now();
        Map<String, PostMaintenanceVerification> result = new LinkedHashMap<>();
        for (ServiceAnnotation ann : annotations) {
            if (ann == null || ann.annotationId == null || ann.annotationId.isBlank()) {
                continue;
            }
            result.put(ann.annotationId, evaluateAnnotation(store, ann, indicatorsById, effectiveNow));
        }
        return Collections.unmodifiableMap(result);
    }

    public static List<PostMaintenanceVerification> evaluateAll(
            SubsystemHealthStore store,
            Collection<ServiceAnnotation> annotations,
            Collection<DiagnosticIndicator> indicators,
            Instant now
    ) {
        return new ArrayList<>(evaluateAllByAnnotationId(store, annotations, indicators, now).values());
    }

    public static PostMaintenanceVerification evaluateAnnotation(
            SubsystemHealthStore store,
            ServiceAnnotation annotation,
            Map<String, DiagnosticIndicator> indicatorsById,
            Instant now
    ) {
        String annId = annotation != null ? annotation.annotationId : null;
        Instant effectiveNow = now != null ? now : Instant.now();
        Instant serviceTime = parseInstantOrNull(annotation != null ? annotation.serviceTimeUtc : null);
        if (annotation == null || serviceTime == null || store == null) {
            return new PostMaintenanceVerification(
                    annId,
                    STATUS_INSUFFICIENT_DATA,
                    0,
                    0,
                    0.0,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    false,
                    false,
                    "Unable to evaluate post-maintenance telemetry because service timestamp or rollup store is unavailable.",
                    List.of()
            );
        }

        long nowSec = effectiveNow.getEpochSecond();
        long serviceSec = serviceTime.getEpochSecond();
        double daysElapsed = Math.max(0.0, (nowSec - serviceSec) / 86_400.0);

        long preStartSec = serviceSec - WINDOW_SECONDS;
        long preEndSec = serviceSec - 1L;
        long postStartSec = serviceSec;
        long postEndSec = Math.min(serviceSec + WINDOW_SECONDS - 1L, nowSec);

        String scope = annotation.scopeType != null
                ? annotation.scopeType.trim().toUpperCase(Locale.ROOT)
                : "LANE";

        List<String> preferredKeys = resolvePreferredMetricKeys(annotation, indicatorsById);

        int preHours;
        int postHours;
        List<MetricCandidate> candidates;

        switch (scope) {
            case "MOBILE" -> {
                List<MobileHourRollup> all = queryMobileTarget(store, annotation.targetUid, annotation.targetLabel, preStartSec, Math.max(preEndSec, postEndSec));
                List<MobileHourRollup> pre = filterMobileWindow(all, preStartSec, preEndSec);
                List<MobileHourRollup> post = postEndSec >= postStartSec ? filterMobileWindow(all, postStartSec, postEndSec) : List.of();
                preHours = pre.size();
                postHours = post.size();
                candidates = evaluateMobileMetrics(pre, post);
            }
            case "HOST" -> {
                List<HostHourRollup> all = store.queryHostRollups(preStartSec, Math.max(preEndSec, postEndSec));
                List<HostHourRollup> pre = filterHostWindow(all, preStartSec, preEndSec);
                List<HostHourRollup> post = postEndSec >= postStartSec ? filterHostWindow(all, postStartSec, postEndSec) : List.of();
                preHours = pre.size();
                postHours = post.size();
                candidates = evaluateHostMetrics(pre, post);
            }
            case "NETWORK" -> {
                Map<String, List<LaneHourRollup>> all = store.queryLaneRollups(preStartSec, Math.max(preEndSec, postEndSec), null);
                List<LaneHourRollup> preFlat = new ArrayList<>();
                List<LaneHourRollup> postFlat = new ArrayList<>();
                Set<Long> preDistinctHours = new HashSet<>();
                Set<Long> postDistinctHours = new HashSet<>();
                for (List<LaneHourRollup> series : all.values()) {
                    if (series == null) continue;
                    for (LaneHourRollup r : series) {
                        if (r == null) continue;
                        if (r.bucketHourEpochSec >= preStartSec && r.bucketHourEpochSec <= preEndSec) {
                            preFlat.add(r);
                            preDistinctHours.add(r.bucketHourEpochSec);
                        } else if (postEndSec >= postStartSec
                                && r.bucketHourEpochSec >= postStartSec && r.bucketHourEpochSec <= postEndSec) {
                            postFlat.add(r);
                            postDistinctHours.add(r.bucketHourEpochSec);
                        }
                    }
                }
                preHours = preDistinctHours.size();
                postHours = postDistinctHours.size();
                candidates = evaluateNetworkMetrics(preFlat, preHours, postFlat, postHours);
            }
            default -> {
                List<LaneHourRollup> all = queryLaneTarget(store, annotation.targetUid, annotation.targetLabel, preStartSec, Math.max(preEndSec, postEndSec));
                List<LaneHourRollup> pre = filterLaneWindow(all, preStartSec, preEndSec);
                List<LaneHourRollup> post = postEndSec >= postStartSec ? filterLaneWindow(all, postStartSec, postEndSec) : List.of();
                preHours = pre.size();
                postHours = post.size();
                candidates = evaluateLaneMetrics(pre, post);
            }
        }

        List<MetricDelta> deltas = new ArrayList<>(candidates.size());
        for (MetricCandidate c : candidates) {
            deltas.add(c.delta());
        }

        MetricCandidate primary = selectPrimaryMetric(candidates, preferredKeys);
        boolean windowComplete = (daysElapsed >= FULL_WINDOW_DAYS) || (postHours >= FULL_POST_HOURS_THRESHOLD);

        String status;
        boolean improved = false;
        boolean escalateRecommended = false;
        String summary;

        if (!windowComplete) {
            status = STATUS_PENDING_POST_WINDOW;
            if (primary != null && preHours >= MIN_SUFFICIENT_HOURS && postHours >= 1) {
                MetricDelta pd = primary.delta();
                summary = String.format(Locale.US,
                        "Post-maintenance observation window in progress (%.1f of 7.0 days elapsed; %dh pre / %dh post). Interim %s changed by %+.1f%% (%.2f -> %.2f %s).",
                        daysElapsed, preHours, postHours, pd.label(), pd.deltaPct(), pd.preValue(), pd.postValue(), pd.unit());
            } else {
                summary = String.format(Locale.US,
                        "Post-maintenance observation window in progress (%.1f of 7.0 days elapsed; %dh pre / %dh post collected). Waiting for 7-day post-service telemetry window before final classification.",
                        daysElapsed, preHours, postHours);
            }
        } else if (preHours < MIN_SUFFICIENT_HOURS || postHours < MIN_SUFFICIENT_HOURS || primary == null) {
            status = STATUS_INSUFFICIENT_DATA;
            summary = String.format(Locale.US,
                    "Insufficient hourly rollup coverage (%dh pre-service, %dh post-service; minimum %dh required in each 7-day window) to verify post-maintenance change.",
                    preHours, postHours, MIN_SUFFICIENT_HOURS);
        } else {
            MetricDelta pd = primary.delta();
            boolean anySecondaryWorsenedAbnormal = false;
            MetricDelta worsenedSecondary = null;
            for (MetricCandidate c : candidates) {
                if (c != primary && OUTCOME_WORSENED.equals(c.delta().outcome()) && c.postStillAbnormal()) {
                    anySecondaryWorsenedAbnormal = true;
                    worsenedSecondary = c.delta();
                    break;
                }
            }

            if (primary.improvementPct() <= -WORSENED_THRESHOLD_PCT) {
                status = STATUS_WORSENED_ESCALATE;
                escalateRecommended = true;
                summary = String.format(Locale.US,
                        "Post-service telemetry over 7 days shows %s worsened by %+.1f%% (%.2f -> %.2f %s) relative to the pre-service 7-day baseline; further review with qualified maintenance personnel is recommended.",
                        pd.label(), pd.deltaPct(), pd.preValue(), pd.postValue(), pd.unit());
            } else if (primary.improvementPct() >= IMPROVED_THRESHOLD_PCT && !anySecondaryWorsenedAbnormal) {
                status = STATUS_VERIFIED_IMPROVED;
                improved = true;
                summary = String.format(Locale.US,
                        "Post-service telemetry over 7 days indicates %s improved by %.1f%% (%.2f -> %.2f %s) relative to the pre-service 7-day baseline, with no worsening secondary indicators.",
                        pd.label(), primary.improvementPct(), pd.preValue(), pd.postValue(), pd.unit());
            } else if (anySecondaryWorsenedAbnormal) {
                status = STATUS_WORSENED_ESCALATE;
                escalateRecommended = true;
                summary = String.format(Locale.US,
                        "Although %s changed by %+.1f%% (%.2f -> %.2f %s), secondary metric %s worsened by %+.1f%% (%.2f -> %.2f %s); further maintenance review is recommended.",
                        pd.label(), pd.deltaPct(), pd.preValue(), pd.postValue(), pd.unit(),
                        worsenedSecondary.label(), worsenedSecondary.deltaPct(), worsenedSecondary.preValue(),
                        worsenedSecondary.postValue(), worsenedSecondary.unit());
            } else {
                status = STATUS_UNCHANGED_ESCALATE;
                escalateRecommended = true;
                summary = String.format(Locale.US,
                        "Post-service telemetry over 7 days shows %s remained largely unchanged (%+.1f%%; %.2f -> %.2f %s, below the 20%% improvement threshold); follow-up review with qualified maintenance personnel is recommended.",
                        pd.label(), pd.deltaPct(), pd.preValue(), pd.postValue(), pd.unit());
            }
        }

        return new PostMaintenanceVerification(
                annId,
                status,
                preHours,
                postHours,
                SubsystemHealthModels.round2(daysElapsed),
                primary != null ? primary.delta().metricKey() : null,
                primary != null ? primary.delta().label() : null,
                primary != null ? primary.delta().preValue() : null,
                primary != null ? primary.delta().postValue() : null,
                primary != null ? primary.delta().deltaPct() : null,
                primary != null ? primary.delta().unit() : null,
                improved,
                escalateRecommended,
                summary,
                List.copyOf(deltas)
        );
    }

    /**
     * Finds the newest service annotation matching an indicator either via explicit
     * {@code linkedIndicatorIds} or by matching {@code targetUid}.
     */
    public static ServiceAnnotation findLatestMatchingAnnotation(
            DiagnosticIndicator indicator,
            List<ServiceAnnotation> annotationsNewestFirst
    ) {
        if (indicator == null || annotationsNewestFirst == null || annotationsNewestFirst.isEmpty()) {
            return null;
        }
        // 1. Prefer explicit linkedIndicatorIds match (annotations are already sorted newest-first)
        if (indicator.indicatorId != null && !indicator.indicatorId.isBlank()) {
            for (ServiceAnnotation ann : annotationsNewestFirst) {
                if (ann != null && ann.linkedIndicatorIds != null
                        && ann.linkedIndicatorIds.contains(indicator.indicatorId)) {
                    return ann;
                }
            }
        }
        // 2. Fallback to newest annotation matching targetUid (and compatible scope)
        if (indicator.targetUid != null && !indicator.targetUid.isBlank()) {
            for (ServiceAnnotation ann : annotationsNewestFirst) {
                if (ann != null && indicator.targetUid.equals(ann.targetUid)) {
                    return ann;
                }
            }
        }
        return null;
    }

    // =========================================================================
    // Scope Metric Evaluators
    // =========================================================================
    private static List<MetricCandidate> evaluateLaneMetrics(List<LaneHourRollup> pre, List<LaneHourRollup> post) {
        if (pre.isEmpty() || post.isEmpty()) {
            return List.of();
        }
        List<MetricCandidate> out = new ArrayList<>();

        Double preDiurnal = computeDiurnalSwingPct(pre);
        Double postDiurnal = computeDiurnalSwingPct(post);
        addCandidate(out, METRIC_DIURNAL_GAMMA_SWING, "Diurnal Gamma Swing", "%", false,
                preDiurnal, postDiurnal, 10.0, 15.0);

        Double preAlign = computeChannelAlignmentDivergencePct(pre);
        Double postAlign = computeChannelAlignmentDivergencePct(post);
        addCandidate(out, METRIC_CHANNEL_ALIGNMENT, "Max Channel Alignment Divergence", "%", false,
                preAlign, postAlign, 10.0, 15.0);

        Double preFano = computeMedianGammaFano(pre);
        Double postFano = computeMedianGammaFano(post);
        addCandidate(out, METRIC_GAMMA_FANO, "Median Gamma Fano Ratio", "ratio", false,
                preFano, postFano, 1.8, 2.5);

        Double preGhRate = (100.0 * sumInt(pre, r -> r.gammaHighCount)) / pre.size();
        Double postGhRate = (100.0 * sumInt(post, r -> r.gammaHighCount)) / post.size();
        if (preGhRate > 0.0 || postGhRate > 0.0) {
            addCandidate(out, METRIC_GAMMA_HIGH_RATE, "Gamma High Faults / 100h", "events/100h", false,
                    preGhRate, postGhRate, 1.0, 2.0);
        }

        Double preOcr = computeMedianOcrConfidence(pre);
        Double postOcr = computeMedianOcrConfidence(post);
        addCandidate(out, METRIC_OCR_CONFIDENCE, "OCR Confidence P50", "score", true,
                preOcr, postOcr, 0.85, 0.70);

        double preScale = FULL_WINDOW_HOURS / (double) pre.size();
        double postScale = FULL_WINDOW_HOURS / (double) post.size();

        double preGhost = sumInt(pre, r -> r.ghostOccupancyLt1s) * preScale;
        double postGhost = sumInt(post, r -> r.ghostOccupancyLt1s) * postScale;
        if (preGhost > 0.0 || postGhost > 0.0) {
            addCandidate(out, METRIC_GHOST_OCCUPANCY, "Ghost Occupancies (<1s)", "events/7d", false,
                    preGhost, postGhost, 5.0, 10.0);
        }

        double preOfflineMin = (sumInt(pre, r -> r.rpmOfflineSeconds) / 60.0) * preScale;
        double postOfflineMin = (sumInt(post, r -> r.rpmOfflineSeconds) / 60.0) * postScale;
        if (preOfflineMin > 0.0 || postOfflineMin > 0.0) {
            addCandidate(out, METRIC_RPM_OFFLINE_MIN, "RPM Offline Time", "min/7d", false,
                    preOfflineMin, postOfflineMin, 5.0, 30.0);
        }

        double preTamper = sumInt(pre, r -> r.tamperTransitionCount) * preScale;
        double postTamper = sumInt(post, r -> r.tamperTransitionCount) * postScale;
        if (preTamper > 0.0 || postTamper > 0.0) {
            addCandidate(out, METRIC_TAMPER_TRANSITIONS, "Tamper Transitions", "transitions/7d", false,
                    preTamper, postTamper, 3.0, 5.0);
        }

        return out;
    }

    private static List<MetricCandidate> evaluateMobileMetrics(List<MobileHourRollup> pre, List<MobileHourRollup> post) {
        if (pre.isEmpty() || post.isEmpty()) {
            return List.of();
        }
        List<MetricCandidate> out = new ArrayList<>();

        addCandidate(out, METRIC_MOBILE_STAB_P95, "Cold-Start Stabilization P95", "s", false,
                medianMobile(pre, r -> r.coldStartStabP95Sec),
                medianMobile(post, r -> r.coldStartStabP95Sec), 200.0, 250.0);

        addCandidate(out, METRIC_MOBILE_RUNTIME, "Est. Full Battery Runtime", "min", true,
                medianMobile(pre, r -> r.estimatedFullRuntimeMin),
                medianMobile(post, r -> r.estimatedFullRuntimeMin), 480.0, 420.0);

        addCandidate(out, METRIC_MOBILE_K40_DRIFT, "K-40 Peak Drift (Abs)", "%", false,
                medianMobile(pre, r -> r.k40PeakDriftPct != null ? Math.abs(r.k40PeakDriftPct) : null),
                medianMobile(post, r -> r.k40PeakDriftPct != null ? Math.abs(r.k40PeakDriftPct) : null), 1.5, 1.8);

        addCandidate(out, METRIC_MOBILE_FWHM, "Energy Resolution FWHM", "%", false,
                medianMobile(pre, r -> r.energyResolutionFwhmPct),
                medianMobile(post, r -> r.energyResolutionFwhmPct), 7.5, 8.5);

        double preScale = FULL_WINDOW_HOURS / (double) pre.size();
        double postScale = FULL_WINDOW_HOURS / (double) post.size();
        double preLock = sumMobileInt(pre, r -> r.stabilizationLockLossCount) * preScale;
        double postLock = sumMobileInt(post, r -> r.stabilizationLockLossCount) * postScale;
        if (preLock > 0.0 || postLock > 0.0) {
            addCandidate(out, METRIC_MOBILE_LOCK_LOSS, "Stabilization Lock Losses", "events/7d", false,
                    preLock, postLock, 1.0, 3.0);
        }
        return out;
    }

    private static List<MetricCandidate> evaluateHostMetrics(List<HostHourRollup> pre, List<HostHourRollup> post) {
        if (pre.isEmpty() || post.isEmpty()) {
            return List.of();
        }
        List<MetricCandidate> out = new ArrayList<>();

        addCandidate(out, METRIC_HOST_UPS_RUNTIME, "UPS Full-Charge Runtime", "min", true,
                medianHost(pre, r -> r.upsFullChargeRuntimeMin),
                medianHost(post, r -> r.upsFullChargeRuntimeMin), 45.0, 35.0);

        double preScale = FULL_WINDOW_HOURS / (double) pre.size();
        double postScale = FULL_WINDOW_HOURS / (double) post.size();

        double preUpsEv = sumHostLong(pre, r -> (long) Math.max(0, r.upsOnBatteryEvents) + Math.max(0, r.upsBrownoutCount)) * preScale;
        double postUpsEv = sumHostLong(post, r -> (long) Math.max(0, r.upsOnBatteryEvents) + Math.max(0, r.upsBrownoutCount)) * postScale;
        if (preUpsEv > 0.0 || postUpsEv > 0.0) {
            addCandidate(out, METRIC_HOST_UPS_EVENTS, "UPS On-Battery / Brownout Events", "events/7d", false,
                    preUpsEv, postUpsEv, 1.0, 3.0);
        }

        addCandidate(out, METRIC_HOST_CPU_TEMP, "Max CPU Temperature", "°C", false,
                maxHost(pre, r -> r.cpuTempCMax),
                maxHost(post, r -> r.cpuTempCMax), 75.0, 82.0);

        addCandidate(out, METRIC_HOST_NVME_TEMP, "Max NVMe Temperature", "°C", false,
                maxHost(pre, r -> r.nvmeTempCMax),
                maxHost(post, r -> r.nvmeTempCMax), 60.0, 65.0);

        double preNicErr = sumHostLong(pre, r -> Math.max(0L, r.nicRxTxErrorsDelta)) * preScale;
        double postNicErr = sumHostLong(post, r -> Math.max(0L, r.nicRxTxErrorsDelta)) * postScale;
        if (preNicErr > 0.0 || postNicErr > 0.0) {
            addCandidate(out, METRIC_HOST_NIC_ERRORS, "NIC Hardware Errors", "errors/7d", false,
                    preNicErr, postNicErr, 10.0, 50.0);
        }
        return out;
    }

    private static List<MetricCandidate> evaluateNetworkMetrics(
            List<LaneHourRollup> preFlat,
            int preDistinctHours,
            List<LaneHourRollup> postFlat,
            int postDistinctHours
    ) {
        if (preFlat.isEmpty() || postFlat.isEmpty() || preDistinctHours <= 0 || postDistinctHours <= 0) {
            return List.of();
        }
        List<MetricCandidate> out = new ArrayList<>();
        double preScale = FULL_WINDOW_HOURS / (double) preDistinctHours;
        double postScale = FULL_WINDOW_HOURS / (double) postDistinctHours;

        double preDisc = sumInt(preFlat, r -> Math.max(0, r.rpmDisconnectCount) + Math.max(0, r.cameraDisconnectCount)) * preScale;
        double postDisc = sumInt(postFlat, r -> Math.max(0, r.rpmDisconnectCount) + Math.max(0, r.cameraDisconnectCount)) * postScale;
        addCandidate(out, METRIC_NET_DISCONNECTS, "Correlated / Site Disconnects", "disconnects/7d", false,
                preDisc, postDisc, 3.0, 5.0);

        double preOffMin = (sumInt(preFlat, r -> Math.max(0, r.rpmOfflineSeconds) + Math.max(0, r.cameraOfflineSeconds)) / 60.0) * preScale;
        double postOffMin = (sumInt(postFlat, r -> Math.max(0, r.rpmOfflineSeconds) + Math.max(0, r.cameraOfflineSeconds)) / 60.0) * postScale;
        addCandidate(out, METRIC_NET_OFFLINE_MIN, "Site Offline Minutes", "min/7d", false,
                preOffMin, postOffMin, 5.0, 30.0);

        return out;
    }

    private static void addCandidate(
            List<MetricCandidate> out,
            String key,
            String label,
            String unit,
            boolean higherIsBetter,
            Double preRaw,
            Double postRaw,
            double preBaselineThreshold,
            double postAbnormalThreshold
    ) {
        if (preRaw == null || postRaw == null || !Double.isFinite(preRaw) || !Double.isFinite(postRaw)) {
            return;
        }
        double preVal = SubsystemHealthModels.round2(preRaw);
        double postVal = SubsystemHealthModels.round2(postRaw);
        double deltaAbs = SubsystemHealthModels.round2(postRaw - preRaw);
        double deltaPctRaw;
        if (Math.abs(preRaw) > 1e-9) {
            deltaPctRaw = ((postRaw - preRaw) / Math.abs(preRaw)) * 100.0;
        } else if (Math.abs(postRaw) <= 1e-9) {
            deltaPctRaw = 0.0;
        } else {
            deltaPctRaw = postRaw > 0.0 ? 100.0 : -100.0;
        }
        double deltaPct = SubsystemHealthModels.round1(deltaPctRaw);
        double improvementPct = higherIsBetter ? deltaPctRaw : -deltaPctRaw;

        String outcome;
        if (improvementPct >= IMPROVED_THRESHOLD_PCT) {
            outcome = OUTCOME_IMPROVED;
        } else if (improvementPct <= -WORSENED_THRESHOLD_PCT) {
            outcome = OUTCOME_WORSENED;
        } else {
            outcome = OUTCOME_UNCHANGED;
        }

        double abnormalityScore;
        boolean postStillAbnormal;
        if (higherIsBetter) {
            abnormalityScore = preRaw < preBaselineThreshold
                    ? ((preBaselineThreshold - preRaw) / Math.max(1e-6, preBaselineThreshold)) * 10.0
                    : 0.0;
            postStillAbnormal = postRaw < postAbnormalThreshold;
        } else {
            abnormalityScore = preRaw > preBaselineThreshold
                    ? ((preRaw - preBaselineThreshold) / Math.max(1e-6, preBaselineThreshold))
                    : 0.0;
            postStillAbnormal = postRaw > postAbnormalThreshold;
        }

        out.add(new MetricCandidate(
                new MetricDelta(key, label, unit, higherIsBetter, preVal, postVal, deltaAbs, deltaPct, outcome),
                improvementPct,
                abnormalityScore,
                postStillAbnormal
        ));
    }

    private static MetricCandidate selectPrimaryMetric(List<MetricCandidate> candidates, List<String> preferredKeys) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        if (preferredKeys != null && !preferredKeys.isEmpty()) {
            MetricCandidate bestPref = null;
            for (String key : preferredKeys) {
                for (MetricCandidate c : candidates) {
                    if (key.equals(c.delta().metricKey())) {
                        if (bestPref == null
                                || c.preAbnormalityScore() > bestPref.preAbnormalityScore()
                                || (c.preAbnormalityScore() == bestPref.preAbnormalityScore()
                                    && Math.abs(c.improvementPct()) > Math.abs(bestPref.improvementPct()))) {
                            bestPref = c;
                        }
                    }
                }
            }
            if (bestPref != null) {
                return bestPref;
            }
        }

        // Fallback: pick metric with highest pre-service abnormality; tie-break by largest absolute % shift.
        return candidates.stream()
                .max(Comparator.comparingDouble(MetricCandidate::preAbnormalityScore)
                        .thenComparingDouble(c -> Math.abs(c.improvementPct())))
                .orElse(candidates.get(0));
    }

    private static List<String> resolvePreferredMetricKeys(
            ServiceAnnotation annotation,
            Map<String, DiagnosticIndicator> indicatorsById
    ) {
        if (annotation == null || annotation.linkedIndicatorIds == null || annotation.linkedIndicatorIds.isEmpty()
                || indicatorsById == null || indicatorsById.isEmpty()) {
            return List.of();
        }
        List<String> keys = new ArrayList<>();
        for (String id : annotation.linkedIndicatorIds) {
            DiagnosticIndicator ind = indicatorsById.get(id);
            if (ind == null || ind.dtcCode == null) {
                continue;
            }
            DtcCode dtc = DtcCode.fromCode(ind.dtcCode);
            if (dtc == null) {
                continue;
            }
            switch (dtc) {
                case DIAG_GAMMA_DIURNAL, DIAG_GAMMA_SEASONAL -> keys.add(METRIC_DIURNAL_GAMMA_SWING);
                case DIAG_GAMMA_ALIGNMENT -> keys.add(METRIC_CHANNEL_ALIGNMENT);
                case DIAG_GAMMA_HV_SHORT -> keys.add(METRIC_GAMMA_FANO);
                case DIAG_GAMMA_HIGH_REPEAT -> keys.add(METRIC_GAMMA_HIGH_RATE);
                case DIAG_CAM_OPTICS_OCR -> keys.add(METRIC_OCR_CONFIDENCE);
                case DIAG_OCC_SPEED_ANOMALY -> keys.add(METRIC_GHOST_OCCUPANCY);
                case DIAG_TAMPER_FLAP -> keys.add(METRIC_TAMPER_TRANSITIONS);
                case DIAG_POWER_LOSS_TAMPER -> keys.add(METRIC_RPM_OFFLINE_MIN);
                case DIAG_MOBILE_STAB_BATT -> {
                    keys.add(METRIC_MOBILE_RUNTIME);
                    keys.add(METRIC_MOBILE_STAB_P95);
                    keys.add(METRIC_MOBILE_K40_DRIFT);
                    keys.add(METRIC_MOBILE_LOCK_LOSS);
                    keys.add(METRIC_MOBILE_FWHM);
                }
                case DIAG_UPS_POWER_QUALITY -> {
                    keys.add(METRIC_HOST_UPS_RUNTIME);
                    keys.add(METRIC_HOST_UPS_EVENTS);
                }
                case DIAG_HOST_STORAGE_THERMAL -> {
                    keys.add(METRIC_HOST_CPU_TEMP);
                    keys.add(METRIC_HOST_NVME_TEMP);
                    keys.add(METRIC_HOST_NIC_ERRORS);
                }
                case DIAG_NET_CORRELATED_DROP -> {
                    keys.add(METRIC_NET_DISCONNECTS);
                    keys.add(METRIC_NET_OFFLINE_MIN);
                }
                default -> {
                }
            }
        }
        return keys;
    }

    // =========================================================================
    // Statistical Helpers (Zero SQL / Zero DuckDB)
    // =========================================================================
    static Double computeDiurnalSwingPct(List<LaneHourRollup> series) {
        if (series == null || series.isEmpty()) {
            return null;
        }
        Set<Long> rainHours = SubsystemHealthEvaluator.identifyRainfallHours(series);
        TreeMap<LocalDate, List<Double>> byDay = new TreeMap<>();
        List<Double> allValid = new ArrayList<>();
        for (LaneHourRollup r : series) {
            if (r == null || r.gammaSampleCount <= 0L || !Double.isFinite(r.gammaBgMean) || r.gammaBgMean <= 0.0) {
                continue;
            }
            if (rainHours.contains(r.bucketHourEpochSec)) {
                continue;
            }
            LocalDate d = Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC).toLocalDate();
            byDay.computeIfAbsent(d, k -> new ArrayList<>()).add(r.gammaBgMean);
            allValid.add(r.gammaBgMean);
        }
        List<Double> dailySwings = new ArrayList<>();
        for (List<Double> vals : byDay.values()) {
            if (vals.size() < 6) {
                continue;
            }
            double min = Double.POSITIVE_INFINITY;
            double max = Double.NEGATIVE_INFINITY;
            for (double v : vals) {
                if (v < min) min = v;
                if (v > max) max = v;
            }
            if (min > 0.0) {
                dailySwings.add(((max - min) / min) * 100.0);
            }
        }
        if (!dailySwings.isEmpty()) {
            return PeerBaselineNormalizer.median(dailySwings);
        }
        if (allValid.size() >= 4) {
            double min = Double.POSITIVE_INFINITY;
            double max = Double.NEGATIVE_INFINITY;
            for (double v : allValid) {
                if (v < min) min = v;
                if (v > max) max = v;
            }
            if (min > 0.0) {
                return ((max - min) / min) * 100.0;
            }
        }
        return null;
    }

    static Double computeChannelAlignmentDivergencePct(List<LaneHourRollup> series) {
        if (series == null || series.isEmpty()) {
            return null;
        }
        List<Double> hourMaxDiv = new ArrayList<>();
        for (LaneHourRollup r : series) {
            if (r == null || r.gammaChannelMeans == null || r.gammaChannelMeans.length != 4) {
                continue;
            }
            double[] ch = r.gammaChannelMeans;
            boolean valid = true;
            for (int c = 0; c < 4; c++) {
                if (!Double.isFinite(ch[c]) || ch[c] <= 0.0) {
                    valid = false;
                    break;
                }
            }
            if (!valid) {
                continue;
            }
            double worst = 0.0;
            for (int c = 0; c < 4; c++) {
                double[] sib = new double[3];
                int idx = 0;
                for (int o = 0; o < 4; o++) {
                    if (o != c) sib[idx++] = ch[o];
                }
                double sibMed = PeerBaselineNormalizer.median(sib);
                if (sibMed > 1.0) {
                    double pct = (Math.abs(ch[c] - sibMed) / sibMed) * 100.0;
                    if (pct > worst) worst = pct;
                }
            }
            double master = ch[0] + ch[1];
            double slave = ch[2] + ch[3];
            double avgPillar = (master + slave) / 2.0;
            if (avgPillar > 2.0) {
                double pillarPct = (Math.abs(master - slave) / avgPillar) * 100.0;
                if (pillarPct > worst) worst = pillarPct;
            }
            hourMaxDiv.add(worst);
        }
        return hourMaxDiv.isEmpty() ? null : PeerBaselineNormalizer.median(hourMaxDiv);
    }

    private static Double computeMedianGammaFano(List<LaneHourRollup> series) {
        List<Double> vals = new ArrayList<>();
        for (LaneHourRollup r : series) {
            if (r != null && r.gammaSampleCount >= 5L && Double.isFinite(r.gammaFanoRatio) && r.gammaFanoRatio > 0.0) {
                vals.add(r.gammaFanoRatio);
            }
        }
        return vals.isEmpty() ? null : PeerBaselineNormalizer.median(vals);
    }

    private static Double computeMedianOcrConfidence(List<LaneHourRollup> series) {
        List<Double> vals = new ArrayList<>();
        for (LaneHourRollup r : series) {
            if (r != null && r.ocrAttemptCount > 0 && r.ocrConfidenceP50 != null && Double.isFinite(r.ocrConfidenceP50)) {
                vals.add(r.ocrConfidenceP50);
            }
        }
        return vals.isEmpty() ? null : PeerBaselineNormalizer.median(vals);
    }

    private static List<LaneHourRollup> queryLaneTarget(
            SubsystemHealthStore store, String targetUid, String targetLabel, long startSec, long endSec
    ) {
        if (targetUid != null && !targetUid.isBlank()) {
            Map<String, List<LaneHourRollup>> direct = store.queryLaneRollups(startSec, endSec, targetUid);
            List<LaneHourRollup> found = direct.get(targetUid);
            if (found != null && !found.isEmpty()) {
                return found;
            }
        }
        if (targetLabel != null && !targetLabel.isBlank()) {
            Map<String, List<LaneHourRollup>> all = store.queryLaneRollups(startSec, endSec, null);
            for (List<LaneHourRollup> list : all.values()) {
                if (list != null && !list.isEmpty()) {
                    String lbl = list.get(list.size() - 1).laneLabel;
                    if (lbl != null && targetLabel.equalsIgnoreCase(lbl.trim())) {
                        return list;
                    }
                }
            }
        }
        return List.of();
    }

    private static List<MobileHourRollup> queryMobileTarget(
            SubsystemHealthStore store, String targetUid, String targetLabel, long startSec, long endSec
    ) {
        if (targetUid != null && !targetUid.isBlank()) {
            Map<String, List<MobileHourRollup>> direct = store.queryMobileRollups(startSec, endSec, targetUid);
            List<MobileHourRollup> found = direct.get(targetUid);
            if (found != null && !found.isEmpty()) {
                return found;
            }
        }
        if (targetLabel != null && !targetLabel.isBlank()) {
            Map<String, List<MobileHourRollup>> all = store.queryMobileRollups(startSec, endSec, null);
            for (List<MobileHourRollup> list : all.values()) {
                if (list != null && !list.isEmpty()) {
                    String lbl = list.get(list.size() - 1).label;
                    if (lbl != null && targetLabel.equalsIgnoreCase(lbl.trim())) {
                        return list;
                    }
                }
            }
        }
        return List.of();
    }

    private static List<LaneHourRollup> filterLaneWindow(List<LaneHourRollup> list, long startSec, long endSec) {
        List<LaneHourRollup> out = new ArrayList<>();
        for (LaneHourRollup r : list) {
            if (r != null && r.bucketHourEpochSec >= startSec && r.bucketHourEpochSec <= endSec) {
                out.add(r);
            }
        }
        return out;
    }

    private static List<MobileHourRollup> filterMobileWindow(List<MobileHourRollup> list, long startSec, long endSec) {
        List<MobileHourRollup> out = new ArrayList<>();
        for (MobileHourRollup r : list) {
            if (r != null && r.bucketHourEpochSec >= startSec && r.bucketHourEpochSec <= endSec) {
                out.add(r);
            }
        }
        return out;
    }

    private static List<HostHourRollup> filterHostWindow(List<HostHourRollup> list, long startSec, long endSec) {
        List<HostHourRollup> out = new ArrayList<>();
        for (HostHourRollup r : list) {
            if (r != null && r.bucketHourEpochSec >= startSec && r.bucketHourEpochSec <= endSec) {
                out.add(r);
            }
        }
        return out;
    }

    private static int sumInt(List<LaneHourRollup> list, java.util.function.ToIntFunction<LaneHourRollup> fn) {
        int s = 0;
        for (LaneHourRollup r : list) {
            if (r != null) s += Math.max(0, fn.applyAsInt(r));
        }
        return s;
    }

    private static int sumMobileInt(List<MobileHourRollup> list, java.util.function.ToIntFunction<MobileHourRollup> fn) {
        int s = 0;
        for (MobileHourRollup r : list) {
            if (r != null) s += Math.max(0, fn.applyAsInt(r));
        }
        return s;
    }

    private static long sumHostLong(List<HostHourRollup> list, java.util.function.ToLongFunction<HostHourRollup> fn) {
        long s = 0L;
        for (HostHourRollup r : list) {
            if (r != null) s += Math.max(0L, fn.applyAsLong(r));
        }
        return s;
    }

    private static Double medianMobile(List<MobileHourRollup> list, java.util.function.Function<MobileHourRollup, Double> fn) {
        List<Double> vals = new ArrayList<>();
        for (MobileHourRollup r : list) {
            if (r == null) continue;
            Double v = fn.apply(r);
            if (v != null && Double.isFinite(v)) vals.add(v);
        }
        return vals.isEmpty() ? null : PeerBaselineNormalizer.median(vals);
    }

    private static Double medianHost(List<HostHourRollup> list, java.util.function.Function<HostHourRollup, Double> fn) {
        List<Double> vals = new ArrayList<>();
        for (HostHourRollup r : list) {
            if (r == null) continue;
            Double v = fn.apply(r);
            if (v != null && Double.isFinite(v)) vals.add(v);
        }
        return vals.isEmpty() ? null : PeerBaselineNormalizer.median(vals);
    }

    private static Double maxHost(List<HostHourRollup> list, java.util.function.Function<HostHourRollup, Double> fn) {
        Double mx = null;
        for (HostHourRollup r : list) {
            if (r == null) continue;
            Double v = fn.apply(r);
            if (v != null && Double.isFinite(v)) {
                mx = (mx == null || v > mx) ? v : mx;
            }
        }
        return mx;
    }

    private static Instant parseInstantOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw.trim());
        } catch (Exception ignored) {
            return null;
        }
    }
}
