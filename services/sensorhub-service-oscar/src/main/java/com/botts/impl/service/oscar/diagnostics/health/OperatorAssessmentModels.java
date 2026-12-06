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

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Compact, {@code O(operators)}-RAM models for OSCAR v4.2.0 Operator Assessment rollups,
 * fixed-bin initial triage latency histograms, bulk adjudication provenance batches,
 * multi-actor re-adjudication tracking, and assessment snapshots.
 */
public final class OperatorAssessmentModels {

    public static final int SCHEMA_VERSION = 1;
    public static final String UNATTRIBUTED_USERNAME = "(unattributed)";
    public static final int LATENCY_BIN_COUNT = 9;

    public static final String[] LATENCY_BIN_LABELS = {
            "<5s", "5-15s", "15-60s", "1-5m", "5-15m", "15-60m", "1-6h", "6-24h", ">24h"
    };

    public static final double[] LATENCY_BIN_LOWERS_SEC = {
            0.0, 5.0, 15.0, 60.0, 300.0, 900.0, 3_600.0, 21_600.0, 86_400.0
    };

    public static final double[] LATENCY_BIN_UPPERS_SEC = {
            5.0, 15.0, 60.0, 300.0, 900.0, 3_600.0, 21_600.0, 86_400.0, Double.POSITIVE_INFINITY
    };

    private OperatorAssessmentModels() {
    }

    public enum AccountStatus {
        ACTIVE,
        INACTIVE_HISTORICAL,
        AUTOMATED,
        UNATTRIBUTED
    }

    public enum AttentionFlag {
        HIGH_BULK_RATIO,
        NEUTRON_BULK_CLEARANCE,
        HIGH_LATENCY,
        SINGLE_CODE_DOMINANCE,
        RAPID_BURST_CLUSTER
    }

    public enum BackfillState {
        IDLE,
        RUNNING,
        COMPLETED,
        FAILED
    }

    public record ActiveFaultOrWeatherContext(
            boolean hasContext,
            List<String> activeDtcCodes,
            boolean activeWeatherNotice,
            String summary
    ) {
        public static final ActiveFaultOrWeatherContext NONE =
                new ActiveFaultOrWeatherContext(false, List.of(), false, "");

        public ActiveFaultOrWeatherContext {
            activeDtcCodes = activeDtcCodes == null ? List.of() : List.copyOf(activeDtcCodes);
            summary = summary == null ? "" : summary;
        }
    }

    public record AttentionFlagDetail(
            String code,
            String severity,
            String summary,
            boolean overlappingFaultOrWeatherContext
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", code);
            m.put("severity", severity);
            m.put("summary", summary);
            m.put("overlappingFaultOrWeatherContext", overlappingFaultOrWeatherContext);
            return m;
        }
    }

    public static int latencyBinIndex(double latencySec) {
        double v = (!Double.isFinite(latencySec) || latencySec < 0.0) ? 0.0 : latencySec;
        if (v < 5.0) return 0;
        if (v < 15.0) return 1;
        if (v < 60.0) return 2;
        if (v < 300.0) return 3;
        if (v < 900.0) return 4;
        if (v < 3_600.0) return 5;
        if (v < 21_600.0) return 6;
        if (v < 86_400.0) return 7;
        return 8;
    }

    public static Double estimateHistogramQuantileSec(
            long[] bins,
            long totalSamples,
            Double maxObservedSec,
            double quantile
    ) {
        if (bins == null || totalSamples <= 0L) {
            return null;
        }
        if (maxObservedSec != null && Double.isFinite(maxObservedSec) && maxObservedSec <= 0.0) {
            return 0.0;
        }
        double q = Math.max(0.0, Math.min(1.0, quantile));
        double target = q * totalSamples;
        long cumulative = 0L;
        for (int i = 0; i < LATENCY_BIN_COUNT; i++) {
            long count = i < bins.length ? Math.max(0L, bins[i]) : 0L;
            if (count > 0L && (cumulative + count >= target || i == LATENCY_BIN_COUNT - 1)) {
                double lo = LATENCY_BIN_LOWERS_SEC[i];
                double hi = (i < LATENCY_BIN_COUNT - 1)
                        ? LATENCY_BIN_UPPERS_SEC[i]
                        : Math.max(lo, (maxObservedSec != null && Double.isFinite(maxObservedSec)) ? maxObservedSec : lo);
                if (maxObservedSec != null && Double.isFinite(maxObservedSec)
                        && maxObservedSec >= lo && maxObservedSec < hi) {
                    hi = maxObservedSec;
                }
                double frac = Math.max(0.0, Math.min(1.0, (target - cumulative) / (double) count));
                double est = lo + frac * Math.max(0.0, hi - lo);
                if (maxObservedSec != null && Double.isFinite(maxObservedSec) && est > maxObservedSec) {
                    est = maxObservedSec;
                }
                return round1(Math.max(0.0, est));
            }
            cumulative += count;
        }
        return (maxObservedSec != null && Double.isFinite(maxObservedSec))
                ? round1(Math.max(0.0, maxObservedSec))
                : null;
    }

    public static Map<String, Long> toLatencyHistogramMap(long[] bins) {
        Map<String, Long> out = new LinkedHashMap<>(LATENCY_BIN_COUNT);
        for (int i = 0; i < LATENCY_BIN_COUNT; i++) {
            long v = (bins != null && i < bins.length) ? Math.max(0L, bins[i]) : 0L;
            out.put(LATENCY_BIN_LABELS[i], v);
        }
        return out;
    }

    public static double round1(double value) {
        if (!Double.isFinite(value)) return 0.0;
        return Math.round(value * 10.0) / 10.0;
    }

    public static double round2(double value) {
        if (!Double.isFinite(value)) return 0.0;
        return Math.round(value * 100.0) / 100.0;
    }

    /**
     * Compact daily operator rollup partitioned by {@code (username, utcDate, laneUid)} and persisted
     * inside {@code <stateDir>/subsystem-health/rollups/operators/YYYY-MM.ndjson.gz}.
     */
    public static final class OperatorDailyRollup {
        public String username;
        public String utcDate;
        public String laneUid;
        public String laneName;

        public long totalActions;
        public long uniqueAlarmsTouched;
        public long initialTriageCount;
        public long reAdjudicationCount;
        public long secondaryRequestedCount;
        public long secondaryCompletedCount;
        public long dispositionRevisionCount;
        public long overturnedByLaterReviewerCount;

        public long eventDetailsCount;
        public long quickViewCount;
        public long bulkUiCount;
        public long emlAutoCount;
        public long extOccAutoCount;
        public long legacyUnclassifiedCount;

        public long bulkBatchCount;
        public long neutronActionCount;
        public long neutronBulkCount;
        public long gammaActionCount;
        public long faultOrWeatherContextBulkCount;
        public long rapidBurstClusterCount;
        public long rapidBurstActionCount;

        public Map<Integer, Long> codeCounts = new TreeMap<>();

        public long[] initialLatencyBins = new long[LATENCY_BIN_COUNT];
        public long initialLatencySamples;
        public double initialLatencySumSec;
        public Double initialLatencyMaxSec;

        public long observedDwellSamples;
        public double dwellSecSum;
        public Double dwellSecMin;
        public Double dwellSecMax;

        public long firstActionEpochMs;
        public long lastActionEpochMs;

        public String key() {
            return (username != null ? username : UNATTRIBUTED_USERNAME)
                    + "|" + (utcDate != null ? utcDate : "")
                    + "|" + (laneUid != null ? laneUid : "UNKNOWN");
        }

        public void ensureInitialized() {
            if (codeCounts == null) {
                codeCounts = new TreeMap<>();
            }
            if (initialLatencyBins == null || initialLatencyBins.length != LATENCY_BIN_COUNT) {
                long[] normalized = new long[LATENCY_BIN_COUNT];
                if (initialLatencyBins != null) {
                    System.arraycopy(initialLatencyBins, 0, normalized, 0,
                            Math.min(initialLatencyBins.length, LATENCY_BIN_COUNT));
                }
                initialLatencyBins = normalized;
            }
        }

        public OperatorDailyRollup copy() {
            ensureInitialized();
            OperatorDailyRollup c = new OperatorDailyRollup();
            c.username = this.username;
            c.utcDate = this.utcDate;
            c.laneUid = this.laneUid;
            c.laneName = this.laneName;
            c.totalActions = this.totalActions;
            c.uniqueAlarmsTouched = this.uniqueAlarmsTouched;
            c.initialTriageCount = this.initialTriageCount;
            c.reAdjudicationCount = this.reAdjudicationCount;
            c.secondaryRequestedCount = this.secondaryRequestedCount;
            c.secondaryCompletedCount = this.secondaryCompletedCount;
            c.dispositionRevisionCount = this.dispositionRevisionCount;
            c.overturnedByLaterReviewerCount = this.overturnedByLaterReviewerCount;
            c.eventDetailsCount = this.eventDetailsCount;
            c.quickViewCount = this.quickViewCount;
            c.bulkUiCount = this.bulkUiCount;
            c.emlAutoCount = this.emlAutoCount;
            c.extOccAutoCount = this.extOccAutoCount;
            c.legacyUnclassifiedCount = this.legacyUnclassifiedCount;
            c.bulkBatchCount = this.bulkBatchCount;
            c.neutronActionCount = this.neutronActionCount;
            c.neutronBulkCount = this.neutronBulkCount;
            c.gammaActionCount = this.gammaActionCount;
            c.faultOrWeatherContextBulkCount = this.faultOrWeatherContextBulkCount;
            c.rapidBurstClusterCount = this.rapidBurstClusterCount;
            c.rapidBurstActionCount = this.rapidBurstActionCount;
            c.codeCounts = new TreeMap<>(this.codeCounts);
            System.arraycopy(this.initialLatencyBins, 0, c.initialLatencyBins, 0, LATENCY_BIN_COUNT);
            c.initialLatencySamples = this.initialLatencySamples;
            c.initialLatencySumSec = this.initialLatencySumSec;
            c.initialLatencyMaxSec = this.initialLatencyMaxSec;
            c.observedDwellSamples = this.observedDwellSamples;
            c.dwellSecSum = this.dwellSecSum;
            c.dwellSecMin = this.dwellSecMin;
            c.dwellSecMax = this.dwellSecMax;
            c.firstActionEpochMs = this.firstActionEpochMs;
            c.lastActionEpochMs = this.lastActionEpochMs;
            return c;
        }

        public void mergeFrom(OperatorDailyRollup other) {
            if (other == null) {
                return;
            }
            ensureInitialized();
            other.ensureInitialized();
            if ((this.laneName == null || this.laneName.isBlank()) && other.laneName != null && !other.laneName.isBlank()) {
                this.laneName = other.laneName;
            }
            this.totalActions += other.totalActions;
            this.uniqueAlarmsTouched += other.uniqueAlarmsTouched;
            this.initialTriageCount += other.initialTriageCount;
            this.reAdjudicationCount += other.reAdjudicationCount;
            this.secondaryRequestedCount += other.secondaryRequestedCount;
            this.secondaryCompletedCount += other.secondaryCompletedCount;
            this.dispositionRevisionCount += other.dispositionRevisionCount;
            this.overturnedByLaterReviewerCount += other.overturnedByLaterReviewerCount;
            this.eventDetailsCount += other.eventDetailsCount;
            this.quickViewCount += other.quickViewCount;
            this.bulkUiCount += other.bulkUiCount;
            this.emlAutoCount += other.emlAutoCount;
            this.extOccAutoCount += other.extOccAutoCount;
            this.legacyUnclassifiedCount += other.legacyUnclassifiedCount;
            this.bulkBatchCount += other.bulkBatchCount;
            this.neutronActionCount += other.neutronActionCount;
            this.neutronBulkCount += other.neutronBulkCount;
            this.gammaActionCount += other.gammaActionCount;
            this.faultOrWeatherContextBulkCount += other.faultOrWeatherContextBulkCount;
            this.rapidBurstClusterCount += other.rapidBurstClusterCount;
            this.rapidBurstActionCount += other.rapidBurstActionCount;
            for (Map.Entry<Integer, Long> e : other.codeCounts.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0L) {
                    this.codeCounts.merge(e.getKey(), e.getValue(), Long::sum);
                }
            }
            for (int i = 0; i < LATENCY_BIN_COUNT; i++) {
                this.initialLatencyBins[i] += Math.max(0L, other.initialLatencyBins[i]);
            }
            this.initialLatencySamples += other.initialLatencySamples;
            this.initialLatencySumSec += other.initialLatencySumSec;
            if (other.initialLatencyMaxSec != null && Double.isFinite(other.initialLatencyMaxSec)) {
                this.initialLatencyMaxSec = (this.initialLatencyMaxSec == null)
                        ? other.initialLatencyMaxSec
                        : Math.max(this.initialLatencyMaxSec, other.initialLatencyMaxSec);
            }
            this.observedDwellSamples += other.observedDwellSamples;
            this.dwellSecSum += other.dwellSecSum;
            if (other.dwellSecMin != null && Double.isFinite(other.dwellSecMin)) {
                this.dwellSecMin = (this.dwellSecMin == null)
                        ? other.dwellSecMin
                        : Math.min(this.dwellSecMin, other.dwellSecMin);
            }
            if (other.dwellSecMax != null && Double.isFinite(other.dwellSecMax)) {
                this.dwellSecMax = (this.dwellSecMax == null)
                        ? other.dwellSecMax
                        : Math.max(this.dwellSecMax, other.dwellSecMax);
            }
            if (other.firstActionEpochMs > 0L) {
                this.firstActionEpochMs = (this.firstActionEpochMs <= 0L)
                        ? other.firstActionEpochMs
                        : Math.min(this.firstActionEpochMs, other.firstActionEpochMs);
            }
            if (other.lastActionEpochMs > 0L) {
                this.lastActionEpochMs = Math.max(this.lastActionEpochMs, other.lastActionEpochMs);
            }
        }
    }

    /**
     * Bounded recent bulk adjudication batch or rapid timestamp-burst cluster record persisted in
     * {@code <stateDir>/subsystem-health/operator-bulk-batches.v1.json.gz} (max 500 batches).
     */
    public static final class BulkBatchRecord {
        public String batchId;
        public String username;
        public String submissionMode;
        public boolean rapidBurstDetected;
        public long startedEpochMs;
        public long endedEpochMs;
        public String startedAt;
        public String endedAt;
        public int eventCount;
        public Integer declaredBatchSize;
        public int primaryCode;
        public Map<Integer, Integer> codeCounts = new TreeMap<>();
        public List<String> laneUids = new ArrayList<>();
        public List<String> laneNames = new ArrayList<>();
        public int neutronAlarmCount;
        public int gammaAlarmCount;
        public int observedDwellSamples;
        public double dwellSecSum;
        public boolean overlappingFaultOrWeatherContext;
        public List<String> overlappingContextCodes = new ArrayList<>();
        public String overlappingContextSummary = "";

        public transient boolean auditLoggedThreshold;
        public transient boolean auditLoggedNeutron;
        public transient boolean auditLoggedCompletion;

        public void ensureInitialized() {
            if (codeCounts == null) codeCounts = new TreeMap<>();
            if (laneUids == null) laneUids = new ArrayList<>();
            if (laneNames == null) laneNames = new ArrayList<>();
            if (overlappingContextCodes == null) overlappingContextCodes = new ArrayList<>();
            if (overlappingContextSummary == null) overlappingContextSummary = "";
            if ((startedAt == null || startedAt.isBlank()) && startedEpochMs > 0L) {
                startedAt = Instant.ofEpochMilli(startedEpochMs).toString();
            }
            if ((endedAt == null || endedAt.isBlank()) && endedEpochMs > 0L) {
                endedAt = Instant.ofEpochMilli(endedEpochMs).toString();
            }
        }

        public Double avgDwellSec() {
            if (observedDwellSamples <= 0) {
                return null;
            }
            return round1(dwellSecSum / observedDwellSamples);
        }

        public BulkBatchRecord copy() {
            ensureInitialized();
            BulkBatchRecord c = new BulkBatchRecord();
            c.batchId = this.batchId;
            c.username = this.username;
            c.submissionMode = this.submissionMode;
            c.rapidBurstDetected = this.rapidBurstDetected;
            c.startedEpochMs = this.startedEpochMs;
            c.endedEpochMs = this.endedEpochMs;
            c.startedAt = this.startedAt;
            c.endedAt = this.endedAt;
            c.eventCount = this.eventCount;
            c.declaredBatchSize = this.declaredBatchSize;
            c.primaryCode = this.primaryCode;
            c.codeCounts = new TreeMap<>(this.codeCounts);
            c.laneUids = new ArrayList<>(this.laneUids);
            c.laneNames = new ArrayList<>(this.laneNames);
            c.neutronAlarmCount = this.neutronAlarmCount;
            c.gammaAlarmCount = this.gammaAlarmCount;
            c.observedDwellSamples = this.observedDwellSamples;
            c.dwellSecSum = this.dwellSecSum;
            c.overlappingFaultOrWeatherContext = this.overlappingFaultOrWeatherContext;
            c.overlappingContextCodes = new ArrayList<>(this.overlappingContextCodes);
            c.overlappingContextSummary = this.overlappingContextSummary;
            return c;
        }

        public Map<String, Object> toMap(String accountStatus) {
            ensureInitialized();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("batchId", batchId);
            m.put("username", username);
            m.put("accountStatus", accountStatus);
            m.put("submissionMode", submissionMode);
            m.put("rapidBurstDetected", rapidBurstDetected);
            m.put("startedAt", startedAt);
            m.put("endedAt", endedAt);
            m.put("durationSec", startedEpochMs > 0L && endedEpochMs >= startedEpochMs
                    ? round1((endedEpochMs - startedEpochMs) / 1000.0) : 0.0);
            m.put("eventCount", eventCount);
            m.put("declaredBatchSize", declaredBatchSize);
            m.put("primaryCode", primaryCode);
            Map<String, Integer> stringCodes = new LinkedHashMap<>();
            for (Map.Entry<Integer, Integer> e : codeCounts.entrySet()) {
                stringCodes.put(String.valueOf(e.getKey()), e.getValue());
            }
            m.put("codeCounts", stringCodes);
            m.put("laneUids", List.copyOf(laneUids));
            m.put("laneNames", List.copyOf(laneNames));
            m.put("neutronAlarmCount", neutronAlarmCount);
            m.put("gammaAlarmCount", gammaAlarmCount);
            m.put("observedDwellSamples", observedDwellSamples);
            m.put("avgDwellSec", avgDwellSec());
            m.put("overlappingFaultOrWeatherContext", overlappingFaultOrWeatherContext);
            m.put("overlappingContextCodes", List.copyOf(overlappingContextCodes));
            m.put("overlappingContextSummary", overlappingContextSummary);
            return m;
        }
    }

    public static final class OperatorBackfillStatus {
        public String state = BackfillState.IDLE.name();
        public String startedAt;
        public String completedAt;
        public long processedRecords;
        public int processedMonths;
        public int totalMonthsDiscovered;
        public String currentMonth;
        public String lastError;

        public OperatorBackfillStatus copy() {
            OperatorBackfillStatus c = new OperatorBackfillStatus();
            c.state = this.state;
            c.startedAt = this.startedAt;
            c.completedAt = this.completedAt;
            c.processedRecords = this.processedRecords;
            c.processedMonths = this.processedMonths;
            c.totalMonthsDiscovered = this.totalMonthsDiscovered;
            c.currentMonth = this.currentMonth;
            c.lastError = this.lastError;
            return c;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("state", state != null ? state : BackfillState.IDLE.name());
            m.put("startedAt", startedAt);
            m.put("completedAt", completedAt);
            m.put("processedRecords", processedRecords);
            m.put("processedMonths", processedMonths);
            m.put("totalMonthsDiscovered", totalMonthsDiscovered);
            m.put("currentMonth", currentMonth);
            m.put("lastError", lastError);
            return m;
        }
    }

    public record OperatorMetrics(
            String username,
            AccountStatus accountStatus,
            int activeDays,
            List<String> lanesTouched,
            long totalActions,
            long uniqueAlarmsTouched,
            long initialTriageCount,
            long reAdjudicationCount,
            long secondaryRequestedCount,
            long secondaryCompletedCount,
            long dispositionRevisionCount,
            long overturnedByLaterReviewerCount,
            double overturnRatePct,
            Map<String, Long> modeCounts,
            long bulkActionCount,
            long bulkBatchCount,
            double bulkRatioPct,
            long neutronActionCount,
            long neutronBulkCount,
            long gammaActionCount,
            long faultOrWeatherContextBulkCount,
            long rapidBurstClusterCount,
            long rapidBurstActionCount,
            Map<Integer, Long> codeCounts,
            Integer dominantCode,
            double dominantCodeSharePct,
            long initialLatencySamples,
            Double latencyP50Sec,
            Double latencyP90Sec,
            Double latencyMaxSec,
            long[] initialLatencyBins,
            long observedDwellSamples,
            Double avgDwellSec,
            Double minDwellSec,
            Double maxDwellSec,
            String firstActionAt,
            String lastActionAt,
            List<String> attentionFlags,
            List<AttentionFlagDetail> attentionFlagDetails
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("username", username);
            m.put("accountStatus", accountStatus.name());
            m.put("activeDays", activeDays);
            m.put("lanesTouched", lanesTouched);
            m.put("totalActions", totalActions);
            m.put("uniqueAlarmsTouched", uniqueAlarmsTouched);
            m.put("initialTriageCount", initialTriageCount);
            m.put("reAdjudicationCount", reAdjudicationCount);
            m.put("secondaryRequestedCount", secondaryRequestedCount);
            m.put("secondaryCompletedCount", secondaryCompletedCount);
            m.put("dispositionRevisionCount", dispositionRevisionCount);
            m.put("overturnedByLaterReviewerCount", overturnedByLaterReviewerCount);
            m.put("overturnRatePct", overturnRatePct);
            m.put("modeCounts", modeCounts);
            m.put("bulkActionCount", bulkActionCount);
            m.put("bulkBatchCount", bulkBatchCount);
            m.put("bulkRatioPct", bulkRatioPct);
            m.put("neutronActionCount", neutronActionCount);
            m.put("neutronBulkCount", neutronBulkCount);
            m.put("gammaActionCount", gammaActionCount);
            m.put("faultOrWeatherContextBulkCount", faultOrWeatherContextBulkCount);
            m.put("rapidBurstClusterCount", rapidBurstClusterCount);
            m.put("rapidBurstActionCount", rapidBurstActionCount);
            Map<String, Long> stringCodes = new LinkedHashMap<>();
            for (Map.Entry<Integer, Long> e : codeCounts.entrySet()) {
                stringCodes.put(String.valueOf(e.getKey()), e.getValue());
            }
            m.put("codeCounts", stringCodes);
            m.put("dominantCode", dominantCode);
            m.put("dominantCodeSharePct", dominantCodeSharePct);
            m.put("initialLatencySamples", initialLatencySamples);
            m.put("latencyP50Sec", latencyP50Sec);
            m.put("latencyP90Sec", latencyP90Sec);
            m.put("latencyMaxSec", latencyMaxSec);
            m.put("latencyHistogram", toLatencyHistogramMap(initialLatencyBins));
            m.put("observedDwellSamples", observedDwellSamples);
            m.put("avgDwellSec", avgDwellSec);
            m.put("minDwellSec", minDwellSec);
            m.put("maxDwellSec", maxDwellSec);
            m.put("firstActionAt", firstActionAt);
            m.put("lastActionAt", lastActionAt);
            m.put("attentionFlags", attentionFlags);
            List<Map<String, Object>> flagDetailMaps = new ArrayList<>(attentionFlagDetails.size());
            for (AttentionFlagDetail d : attentionFlagDetails) {
                flagDetailMaps.add(d.toMap());
            }
            m.put("attentionFlagDetails", flagDetailMaps);
            return m;
        }
    }

    public record SiteSummary(
            int operatorCount,
            int humanOperatorCount,
            int inactiveHistoricalOperatorCount,
            int automatedActorCount,
            int unattributedActorCount,
            long totalActions,
            long uniqueAlarmsTouched,
            long totalInitialTriages,
            long totalReAdjudications,
            long totalSecondaryRequested,
            long totalSecondaryCompleted,
            long totalDispositionRevisions,
            long totalOverturnedInitials,
            double siteOverturnRatePct,
            Map<String, Long> modeCounts,
            long totalBulkActions,
            long totalBulkBatches,
            double siteBulkRatioPct,
            long totalNeutronActions,
            long totalNeutronBulkCount,
            long faultOrWeatherContextBulkCount,
            long rapidBurstClusterCount,
            long initialLatencySamples,
            Double latencyP50Sec,
            Double latencyP90Sec,
            Double latencyMaxSec,
            long[] initialLatencyBins,
            long observedDwellSamples,
            Double avgDwellSec,
            int flaggedOperatorCount,
            Map<String, Integer> attentionFlagCounts
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("operatorCount", operatorCount);
            m.put("humanOperatorCount", humanOperatorCount);
            m.put("inactiveHistoricalOperatorCount", inactiveHistoricalOperatorCount);
            m.put("automatedActorCount", automatedActorCount);
            m.put("unattributedActorCount", unattributedActorCount);
            m.put("totalActions", totalActions);
            m.put("uniqueAlarmsTouched", uniqueAlarmsTouched);
            m.put("totalInitialTriages", totalInitialTriages);
            m.put("totalReAdjudications", totalReAdjudications);
            m.put("totalSecondaryRequested", totalSecondaryRequested);
            m.put("totalSecondaryCompleted", totalSecondaryCompleted);
            m.put("totalDispositionRevisions", totalDispositionRevisions);
            m.put("totalOverturnedInitials", totalOverturnedInitials);
            m.put("siteOverturnRatePct", siteOverturnRatePct);
            m.put("modeCounts", modeCounts);
            m.put("totalBulkActions", totalBulkActions);
            m.put("totalBulkBatches", totalBulkBatches);
            m.put("siteBulkRatioPct", siteBulkRatioPct);
            m.put("totalNeutronActions", totalNeutronActions);
            m.put("totalNeutronBulkCount", totalNeutronBulkCount);
            m.put("faultOrWeatherContextBulkCount", faultOrWeatherContextBulkCount);
            m.put("rapidBurstClusterCount", rapidBurstClusterCount);
            m.put("initialLatencySamples", initialLatencySamples);
            m.put("latencyP50Sec", latencyP50Sec);
            m.put("latencyP90Sec", latencyP90Sec);
            m.put("latencyMaxSec", latencyMaxSec);
            m.put("latencyHistogram", toLatencyHistogramMap(initialLatencyBins));
            m.put("observedDwellSamples", observedDwellSamples);
            m.put("avgDwellSec", avgDwellSec);
            m.put("flaggedOperatorCount", flaggedOperatorCount);
            m.put("attentionFlagCounts", attentionFlagCounts);
            return m;
        }
    }

    public record BulkBatchView(
            BulkBatchRecord record,
            AccountStatus accountStatus
    ) {
        public Map<String, Object> toMap() {
            return record.toMap(accountStatus.name());
        }
    }

    public record AssessmentSnapshot(
            Instant generatedAt,
            String nodeId,
            String siteName,
            Instant windowStart,
            Instant windowEnd,
            List<String> laneUidFilter,
            OperatorBackfillStatus backfill,
            SiteSummary summary,
            List<OperatorMetrics> operators,
            List<BulkBatchView> recentBulkBatches
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("schemaVersion", SCHEMA_VERSION);
            m.put("generatedAt", generatedAt.toString());
            m.put("nodeId", nodeId);
            m.put("siteName", siteName);
            m.put("windowStart", windowStart.toString());
            m.put("windowEnd", windowEnd.toString());
            m.put("laneUidFilter", laneUidFilter);
            m.put("backfill", backfill != null ? backfill.toMap() : new OperatorBackfillStatus().toMap());
            m.put("summary", summary.toMap());
            List<Map<String, Object>> opMaps = new ArrayList<>(operators.size());
            for (OperatorMetrics op : operators) {
                opMaps.add(op.toMap());
            }
            m.put("operators", opMaps);
            List<Map<String, Object>> batchMaps = new ArrayList<>(recentBulkBatches.size());
            for (BulkBatchView b : recentBulkBatches) {
                batchMaps.add(b.toMap());
            }
            m.put("recentBulkBatches", batchMaps);
            return m;
        }
    }
}
