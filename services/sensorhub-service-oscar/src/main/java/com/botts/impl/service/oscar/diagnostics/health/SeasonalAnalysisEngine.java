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

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneMonthSeasonalSummary;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.SparklineSeries;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;
import com.botts.impl.service.oscar.diagnostics.health.rules.BuiltInRuleHelpers;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Multi-year Seasonal &amp; Year-over-Year Detector Stability engine powering built-in
 * Rule #20 ({@code DIAG-GAMMA-SEASONAL}) and the {@code seasonalAnalysis} section of
 * {@code GET /sensorhub/oscar/diagnostics/lanes/{laneUid}/trends}.
 *
 * <p>Operates strictly on lightweight {@link LaneMonthSeasonalSummary} records (~200 bytes
 * per lane-month) derived one closed monthly shard at a time so 10-year (120-month) analysis
 * across 50 lanes stays bounded in {@code O(1)} heap memory with zero raw multi-year rollup
 * hydration and zero cross-year raw {@code Var/Mean} Fano distortion.
 */
public final class SeasonalAnalysisEngine {

    public static final String QUIET_WINDOW_LOCAL = "02:00-05:00";
    public static final String PEAK_WINDOW_LOCAL = "12:00-16:00";

    public static final int QUIET_HOUR_START_INCLUSIVE = 2;
    public static final int QUIET_HOUR_END_INCLUSIVE = 5;
    public static final int PEAK_HOUR_START_INCLUSIVE = 12;
    public static final int PEAK_HOUR_END_INCLUSIVE = 16;

    public static final int MIN_CLEAN_HOURS_PER_MONTH = 48;
    public static final int MIN_QUIET_HOURS_FOR_QUIET_MEDIAN = 15;
    public static final int MIN_PEAK_HOURS_FOR_PEAK_FANO = 5;
    public static final int MIN_SPAN_MONTHS_FOR_SEASONAL = 6;
    public static final int MIN_MATCHED_YOY_MONTHS = 2;

    public static final double DEFAULT_YOY_BASELINE_DRIFT_THRESHOLD_PCT = 10.0;
    public static final double DEFAULT_SEASONAL_AMPLITUDE_THRESHOLD_PCT = 25.0;
    public static final double DEFAULT_SEASONAL_GROWTH_THRESHOLD_PCT = 8.0;
    public static final double DEFAULT_YOY_FANO_DELTA_THRESHOLD = 0.40;
    public static final double DEFAULT_YOY_FANO_ABSOLUTE_FLOOR = 1.60;
    public static final int DEFAULT_MIN_MONTHS_FOR_SEASONAL = 9;

    public static final String TRIGGER_YOY_BASELINE_DRIFT = "YOY_BASELINE_DRIFT";
    public static final String TRIGGER_SEASONAL_AMPLITUDE = "SEASONAL_AMPLITUDE";
    public static final String TRIGGER_SEASONAL_AMPLITUDE_GROWTH = "SEASONAL_AMPLITUDE_GROWTH";
    public static final String TRIGGER_YOY_FANO_DEGRADATION = "YOY_FANO_DEGRADATION";

    private static final int MAX_SPARKLINE_MONTHS = 36;

    private SeasonalAnalysisEngine() {
    }

    public record MonthlySeriesPoint(
            String month,
            int year,
            int monthOfYear,
            int cleanHours,
            Double gammaBgMedian,
            Double quietGammaBgMedian,
            Double peakGammaBgMedian,
            Double peakToQuietDeltaPct,
            Double sitePeerGammaMedian,
            Double gammaFanoMedian,
            Double quietGammaFanoMedian,
            Double peakGammaFanoMedian,
            Double neutronBgMedian,
            Double neutronFanoMedian
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("month", month);
            m.put("year", year);
            m.put("monthOfYear", monthOfYear);
            m.put("cleanHours", cleanHours);
            m.put("gammaBgMedian", round2OrNull(gammaBgMedian));
            m.put("quietGammaBgMedian", round2OrNull(quietGammaBgMedian));
            m.put("peakGammaBgMedian", round2OrNull(peakGammaBgMedian));
            m.put("peakToQuietDeltaPct", round2OrNull(peakToQuietDeltaPct));
            m.put("sitePeerGammaMedian", round2OrNull(sitePeerGammaMedian));
            m.put("gammaFanoMedian", round3OrNull(gammaFanoMedian));
            m.put("quietGammaFanoMedian", round3OrNull(quietGammaFanoMedian));
            m.put("peakGammaFanoMedian", round3OrNull(peakGammaFanoMedian));
            m.put("neutronBgMedian", round3OrNull(neutronBgMedian));
            m.put("neutronFanoMedian", round3OrNull(neutronFanoMedian));
            return m;
        }
    }

    public record YoyMonthComparison(
            int monthOfYear,
            String latestMonth,
            String priorMonth,
            Double latestQuietGamma,
            Double priorQuietGamma,
            Double yoyBaselineDriftPct,
            Double peerNormalizedDriftPct,
            Double latestPeakFano,
            Double priorPeakFano,
            Double yoyPeakFanoDelta,
            Double latestPeakToQuietDeltaPct,
            Double priorPeakToQuietDeltaPct,
            Double peerPeakFanoDelta,
            Double yoyNeutronDriftPct
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("monthOfYear", monthOfYear);
            m.put("latestMonth", latestMonth);
            m.put("priorMonth", priorMonth);
            m.put("latestQuietGamma", round2OrNull(latestQuietGamma));
            m.put("priorQuietGamma", round2OrNull(priorQuietGamma));
            m.put("yoyBaselineDriftPct", round2OrNull(yoyBaselineDriftPct));
            m.put("peerNormalizedDriftPct", round2OrNull(peerNormalizedDriftPct));
            m.put("latestPeakFano", round3OrNull(latestPeakFano));
            m.put("priorPeakFano", round3OrNull(priorPeakFano));
            m.put("yoyPeakFanoDelta", round3OrNull(yoyPeakFanoDelta));
            m.put("latestPeakToQuietDeltaPct", round2OrNull(latestPeakToQuietDeltaPct));
            m.put("priorPeakToQuietDeltaPct", round2OrNull(priorPeakToQuietDeltaPct));
            return m;
        }
    }

    public record LaneSeasonalAnalysis(
            String timeZoneId,
            String quietWindowLocal,
            String peakWindowLocal,
            int monthsAvailable,
            int yearsSpanned,
            boolean sufficientForSeasonal,
            boolean sufficientForYoy,
            String peerMode,
            Double latestAnnualAmplitudePct,
            Double priorAnnualAmplitudePct,
            Double yoyAmplitudeDeltaPct,
            Double sitePeerAnnualAmplitudePct,
            Double peerAmplitudeRatio,
            Double sitePeerYoyAmplitudeDeltaPct,
            Double yoyQuietBaselineDriftPct,
            Double yoyPeerNormalizedDriftPct,
            int matchedPeerDriftCount,
            Double yoyPeakFanoDelta,
            Double latestPeakFanoMedian,
            Double priorPeakFanoMedian,
            int degradedFanoMonthCount,
            Double latestQuietFanoMedian,
            Double latestPeakToQuietDeltaPct,
            Double priorPeakToQuietDeltaPct,
            Double yoyNeutronBaselineDriftPct,
            int matchedYoyMonthCount,
            int totalSpanMonths,
            List<MonthlySeriesPoint> monthlySeries,
            List<YoyMonthComparison> yoyMonthComparisons
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("timeZoneId", timeZoneId);
            m.put("quietWindowLocal", quietWindowLocal);
            m.put("peakWindowLocal", peakWindowLocal);
            m.put("monthsAvailable", monthsAvailable);
            m.put("yearsSpanned", yearsSpanned);
            m.put("sufficientForSeasonal", sufficientForSeasonal);
            m.put("sufficientForYoy", sufficientForYoy);
            m.put("peerMode", peerMode);
            m.put("latestAnnualAmplitudePct", round2OrNull(latestAnnualAmplitudePct));
            m.put("priorAnnualAmplitudePct", round2OrNull(priorAnnualAmplitudePct));
            m.put("yoyAmplitudeDeltaPct", round2OrNull(yoyAmplitudeDeltaPct));
            m.put("sitePeerAnnualAmplitudePct", round2OrNull(sitePeerAnnualAmplitudePct));
            m.put("peerAmplitudeRatio", round2OrNull(peerAmplitudeRatio));
            m.put("yoyQuietBaselineDriftPct", round2OrNull(yoyQuietBaselineDriftPct));
            m.put("yoyPeerNormalizedDriftPct", round2OrNull(yoyPeerNormalizedDriftPct));
            m.put("yoyPeakFanoDelta", round3OrNull(yoyPeakFanoDelta));
            m.put("latestPeakFanoMedian", round3OrNull(latestPeakFanoMedian));
            m.put("priorPeakFanoMedian", round3OrNull(priorPeakFanoMedian));
            m.put("latestQuietFanoMedian", round3OrNull(latestQuietFanoMedian));
            m.put("latestPeakToQuietDeltaPct", round2OrNull(latestPeakToQuietDeltaPct));
            m.put("priorPeakToQuietDeltaPct", round2OrNull(priorPeakToQuietDeltaPct));
            m.put("yoyNeutronBaselineDriftPct", round2OrNull(yoyNeutronBaselineDriftPct));
            m.put("matchedYoyMonthCount", matchedYoyMonthCount);

            List<Map<String, Object>> seriesMaps = new ArrayList<>(monthlySeries != null ? monthlySeries.size() : 0);
            if (monthlySeries != null) {
                for (MonthlySeriesPoint pt : monthlySeries) {
                    seriesMaps.add(pt.toMap());
                }
            }
            m.put("monthlySeries", seriesMaps);

            List<Map<String, Object>> compMaps = new ArrayList<>(yoyMonthComparisons != null ? yoyMonthComparisons.size() : 0);
            if (yoyMonthComparisons != null) {
                for (YoyMonthComparison cmp : yoyMonthComparisons) {
                    compMaps.add(cmp.toMap());
                }
            }
            m.put("yoyMonthComparisons", compMaps);
            return m;
        }
    }

    public record PeerAnnualStats(
            Double sitePeerAnnualAmplitudePct,
            Double sitePeerYoyAmplitudeDeltaPct
    ) {}

    public static final class SiteSeasonalPeerContext {
        private final String peerMode;
        private final Map<String, List<LaneMonthSeasonalSummary>> qualifyingByLane;
        private final Map<String, Double> sitePeerGammaByMonth;
        private final Map<String, Double> sitePeerQuietGammaByMonth;
        private final Map<String, Double> sitePeerPeakFanoByMonth;
        private final Map<String, PeerAnnualStats> annualStatsCache = new HashMap<>();

        private SiteSeasonalPeerContext(
                String peerMode,
                Map<String, List<LaneMonthSeasonalSummary>> qualifyingByLane,
                Map<String, Double> sitePeerGammaByMonth,
                Map<String, Double> sitePeerQuietGammaByMonth,
                Map<String, Double> sitePeerPeakFanoByMonth
        ) {
            this.peerMode = peerMode;
            this.qualifyingByLane = qualifyingByLane;
            this.sitePeerGammaByMonth = sitePeerGammaByMonth;
            this.sitePeerQuietGammaByMonth = sitePeerQuietGammaByMonth;
            this.sitePeerPeakFanoByMonth = sitePeerPeakFanoByMonth;
        }

        public String peerMode() {
            return peerMode;
        }

        public boolean isSiteMedian() {
            return PeerBaselineNormalizer.PEER_MODE_SITE_MEDIAN.equals(peerMode);
        }

        public Double sitePeerGammaMedian(String monthKey) {
            return isSiteMedian() ? sitePeerGammaByMonth.get(monthKey) : null;
        }

        public Double sitePeerQuietGammaMedian(String monthKey) {
            return isSiteMedian() ? sitePeerQuietGammaByMonth.get(monthKey) : null;
        }

        public Double sitePeerPeakFanoMedian(String monthKey) {
            return isSiteMedian() ? sitePeerPeakFanoByMonth.get(monthKey) : null;
        }

        public PeerAnnualStats peerAnnualStats(YearMonth anchorLatestYm, int minMonthsForSeasonal) {
            if (!isSiteMedian() || anchorLatestYm == null) {
                return new PeerAnnualStats(null, null);
            }
            String cacheKey = anchorLatestYm + "|" + minMonthsForSeasonal;
            PeerAnnualStats cached = annualStatsCache.get(cacheKey);
            if (cached != null) {
                return cached;
            }
            YearMonth latestStart = anchorLatestYm.minusMonths(11);
            YearMonth priorEnd = anchorLatestYm.minusMonths(12);
            YearMonth priorStart = anchorLatestYm.minusMonths(23);

            List<Double> peerLatestAmps = new ArrayList<>();
            List<Double> peerYoyDeltas = new ArrayList<>();
            for (List<LaneMonthSeasonalSummary> laneMonths : qualifyingByLane.values()) {
                List<LaneMonthSeasonalSummary> latestWin = filterWindow(laneMonths, latestStart, anchorLatestYm);
                if (!isSufficientAnnualWindow(latestWin, minMonthsForSeasonal)) {
                    continue;
                }
                Double latestAmp = computeAnnualAmplitudePct(latestWin);
                if (latestAmp == null) {
                    continue;
                }
                peerLatestAmps.add(latestAmp);

                List<LaneMonthSeasonalSummary> priorWin = filterWindow(laneMonths, priorStart, priorEnd);
                if (isSufficientAnnualWindow(priorWin, minMonthsForSeasonal)) {
                    Double priorAmp = computeAnnualAmplitudePct(priorWin);
                    if (priorAmp != null) {
                        peerYoyDeltas.add(latestAmp - priorAmp);
                    }
                }
            }

            Double siteAmp = peerLatestAmps.size() >= 2 ? PeerBaselineNormalizer.median(peerLatestAmps) : null;
            Double siteDelta = peerYoyDeltas.size() >= 2 ? PeerBaselineNormalizer.median(peerYoyDeltas) : null;
            PeerAnnualStats result = new PeerAnnualStats(siteAmp, siteDelta);
            annualStatsCache.put(cacheKey, result);
            return result;
        }
    }

    /**
     * Summarizes a single calendar month of lane hourly rollups into compact immutable
     * {@link LaneMonthSeasonalSummary} entries (one per lane), running OSCAR's rainfall-washout
     * filter per lane within that month before computing local quiet-window, peak-window, and
     * stationary within-hour 1 Hz Fano medians.
     */
    public static Map<String, LaneMonthSeasonalSummary> summarizeLaneMonth(
            String monthKey,
            Map<String, List<LaneHourRollup>> rollupsByLane,
            ZoneId zone
    ) {
        if (monthKey == null || rollupsByLane == null || rollupsByLane.isEmpty()) {
            return Map.of();
        }
        YearMonth ym;
        try {
            ym = YearMonth.parse(monthKey);
        } catch (Exception ignored) {
            return Map.of();
        }
        ZoneId effectiveZone = zone != null ? zone : ZoneId.systemDefault();
        int year = ym.getYear();
        int monthOfYear = ym.getMonthValue();

        Map<String, LaneMonthSeasonalSummary> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<LaneHourRollup>> entry : rollupsByLane.entrySet()) {
            String laneUid = entry.getKey();
            List<LaneHourRollup> rawList = entry.getValue();
            if (laneUid == null || laneUid.isBlank() || rawList == null || rawList.isEmpty()) {
                continue;
            }
            // Deduplicate and order chronologically ascending before rainfall detection
            TreeMap<Long, LaneHourRollup> byHour = new TreeMap<>();
            for (LaneHourRollup r : rawList) {
                if (r != null) {
                    byHour.put(r.bucketHourEpochSec, r);
                }
            }
            if (byHour.isEmpty()) {
                continue;
            }
            List<LaneHourRollup> series = new ArrayList<>(byHour.values());
            Set<Long> rainHours = SubsystemHealthEvaluator.identifyRainfallHours(series);

            String laneLabel = BuiltInRuleHelpers.resolveLaneLabel(series, laneUid);
            String equipmentFamily = "GENERIC_RPM";
            String driverModel = null;
            String operationalView = null;

            List<Double> gammaBgVals = new ArrayList<>(series.size());
            List<Double> gammaFanoVals = new ArrayList<>(series.size());
            List<Double> quietGammaVals = new ArrayList<>();
            List<Double> quietGammaFanoVals = new ArrayList<>();
            List<Double> peakGammaVals = new ArrayList<>();
            List<Double> peakGammaFanoVals = new ArrayList<>();
            @SuppressWarnings("unchecked")
            List<Double>[] chBgVals = new List[]{
                    new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()
            };
            @SuppressWarnings("unchecked")
            List<Double>[] chFanoVals = new List[]{
                    new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()
            };
            List<Double> neutronBgVals = new ArrayList<>();
            List<Double> neutronFanoVals = new ArrayList<>();

            for (LaneHourRollup r : series) {
                if (r.laneLabel != null && !r.laneLabel.isBlank() && !BuiltInRuleHelpers.isUrnLabel(r.laneLabel)) {
                    laneLabel = r.laneLabel.trim();
                }
                if (r.equipmentFamily != null && !r.equipmentFamily.isBlank()) {
                    equipmentFamily = r.equipmentFamily.trim();
                }
                if (r.driverModel != null && !r.driverModel.isBlank()) {
                    driverModel = r.driverModel.trim();
                }
                if (r.operationalView != null && !r.operationalView.isBlank()) {
                    operationalView = r.operationalView.trim();
                }

                if (r.neutronSampleCount > 0L && Double.isFinite(r.neutronBgMean) && r.neutronBgMean >= 0.0) {
                    neutronBgVals.add(r.neutronBgMean);
                    if (r.neutronSampleCount >= 5L && Double.isFinite(r.neutronFanoRatio) && r.neutronFanoRatio > 0.0) {
                        neutronFanoVals.add(r.neutronFanoRatio);
                    }
                }

                if (r.gammaSampleCount <= 0L || !Double.isFinite(r.gammaBgMean) || r.gammaBgMean <= 0.0) {
                    continue;
                }
                if (rainHours.contains(r.bucketHourEpochSec)) {
                    continue;
                }

                gammaBgVals.add(r.gammaBgMean);
                boolean validGammaFano = r.gammaSampleCount >= 5L
                        && Double.isFinite(r.gammaFanoRatio)
                        && r.gammaFanoRatio > 0.0;
                if (validGammaFano) {
                    gammaFanoVals.add(r.gammaFanoRatio);
                }

                if (r.gammaChannelMeans != null && r.gammaChannelMeans.length == 4) {
                    for (int c = 0; c < 4; c++) {
                        double cv = r.gammaChannelMeans[c];
                        if (Double.isFinite(cv) && cv > 0.0) {
                            chBgVals[c].add(cv);
                        }
                    }
                }
                if (r.gammaSampleCount >= 5L && r.gammaChannelFano != null && r.gammaChannelFano.length == 4) {
                    for (int c = 0; c < 4; c++) {
                        double cf = r.gammaChannelFano[c];
                        if (Double.isFinite(cf) && cf > 0.0) {
                            chFanoVals[c].add(cf);
                        }
                    }
                }

                int localHour = Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(effectiveZone).getHour();
                if (localHour >= QUIET_HOUR_START_INCLUSIVE && localHour <= QUIET_HOUR_END_INCLUSIVE) {
                    quietGammaVals.add(r.gammaBgMean);
                    if (validGammaFano) {
                        quietGammaFanoVals.add(r.gammaFanoRatio);
                    }
                } else if (localHour >= PEAK_HOUR_START_INCLUSIVE && localHour <= PEAK_HOUR_END_INCLUSIVE) {
                    peakGammaVals.add(r.gammaBgMean);
                    if (validGammaFano) {
                        peakGammaFanoVals.add(r.gammaFanoRatio);
                    }
                }
            }

            if (gammaBgVals.isEmpty() && neutronBgVals.isEmpty()) {
                continue;
            }

            Double gammaBgMedian = medianOrNull(gammaBgVals);
            double[] gammaChannelMedians = null;
            if (!chBgVals[0].isEmpty() && !chBgVals[1].isEmpty() && !chBgVals[2].isEmpty() && !chBgVals[3].isEmpty()) {
                gammaChannelMedians = new double[]{
                        PeerBaselineNormalizer.median(chBgVals[0]),
                        PeerBaselineNormalizer.median(chBgVals[1]),
                        PeerBaselineNormalizer.median(chBgVals[2]),
                        PeerBaselineNormalizer.median(chBgVals[3])
                };
            }

            Double quietGammaBgMedian = medianOrNull(quietGammaVals);
            Double quietGammaFanoMedian = medianOrNull(quietGammaFanoVals);
            Double peakGammaBgMedian = medianOrNull(peakGammaVals);
            Double peakGammaFanoMedian = medianOrNull(peakGammaFanoVals);
            Double peakToQuietDeltaPct = (peakGammaBgMedian != null && quietGammaBgMedian != null
                    && peakGammaBgMedian > 0.0 && quietGammaBgMedian > 0.0)
                    ? ((peakGammaBgMedian - quietGammaBgMedian) / quietGammaBgMedian) * 100.0
                    : null;

            Double gammaFanoMedian = medianOrNull(gammaFanoVals);
            Double worstChannelFanoMedian = null;
            Integer worstChannelIndex = null;
            for (int c = 0; c < 4; c++) {
                if (!chFanoVals[c].isEmpty()) {
                    double med = PeerBaselineNormalizer.median(chFanoVals[c]);
                    if (worstChannelFanoMedian == null || med > worstChannelFanoMedian) {
                        worstChannelFanoMedian = med;
                        worstChannelIndex = c;
                    }
                }
            }

            Double neutronBgMedian = medianOrNull(neutronBgVals);
            Double neutronFanoMedian = medianOrNull(neutronFanoVals);

            out.put(laneUid, new LaneMonthSeasonalSummary(
                    monthKey,
                    year,
                    monthOfYear,
                    laneUid,
                    laneLabel,
                    equipmentFamily,
                    driverModel,
                    operationalView,
                    gammaBgVals.size(),
                    gammaBgMedian,
                    gammaChannelMedians,
                    quietGammaVals.size(),
                    quietGammaBgMedian,
                    quietGammaFanoMedian,
                    peakGammaVals.size(),
                    peakGammaBgMedian,
                    peakGammaFanoMedian,
                    peakToQuietDeltaPct,
                    gammaFanoMedian,
                    worstChannelFanoMedian,
                    worstChannelIndex,
                    neutronBgVals.size(),
                    neutronBgMedian,
                    neutronFanoMedian
            ));
        }
        return Collections.unmodifiableMap(out);
    }

    /**
     * Precomputes site-wide peer monthly baselines ({@code SITE_MEDIAN} vs {@code SELF_BASELINE})
     * across all lanes' monthly summaries so Rule #20 and trend endpoints share one consistent peer context.
     */
    public static SiteSeasonalPeerContext computeSitePeerContext(
            Map<String, List<LaneMonthSeasonalSummary>> summariesByLane,
            int peerMinLanes
    ) {
        int threshold = Math.max(2, peerMinLanes);
        Map<String, List<LaneMonthSeasonalSummary>> qualifyingByLane = new LinkedHashMap<>();
        Map<String, List<Double>> gammaByMonth = new HashMap<>();
        Map<String, List<Double>> quietByMonth = new HashMap<>();
        Map<String, List<Double>> peakFanoByMonth = new HashMap<>();

        if (summariesByLane != null) {
            for (Map.Entry<String, List<LaneMonthSeasonalSummary>> entry : summariesByLane.entrySet()) {
                String uid = entry.getKey();
                List<LaneMonthSeasonalSummary> list = entry.getValue();
                if (uid == null || list == null || list.isEmpty()) {
                    continue;
                }
                List<LaneMonthSeasonalSummary> qualifying = new ArrayList<>();
                for (LaneMonthSeasonalSummary s : list) {
                    if (!isQualifyingMonth(s)) {
                        continue;
                    }
                    qualifying.add(s);
                    gammaByMonth.computeIfAbsent(s.monthKey(), k -> new ArrayList<>()).add(s.gammaBgMedian());
                    Double quiet = effectiveQuietOrCleanGamma(s);
                    if (quiet != null && quiet > 0.0) {
                        quietByMonth.computeIfAbsent(s.monthKey(), k -> new ArrayList<>()).add(quiet);
                    }
                    Double peakFano = effectivePeakOrCleanFano(s);
                    if (peakFano != null && peakFano > 0.0) {
                        peakFanoByMonth.computeIfAbsent(s.monthKey(), k -> new ArrayList<>()).add(peakFano);
                    }
                }
                if (!qualifying.isEmpty()) {
                    qualifying.sort(Comparator.comparing(LaneMonthSeasonalSummary::monthKey));
                    qualifyingByLane.put(uid, List.copyOf(qualifying));
                }
            }
        }

        String peerMode = qualifyingByLane.size() >= threshold
                ? PeerBaselineNormalizer.PEER_MODE_SITE_MEDIAN
                : PeerBaselineNormalizer.PEER_MODE_SELF_BASELINE;

        Map<String, Double> siteGamma = new HashMap<>();
        Map<String, Double> siteQuiet = new HashMap<>();
        Map<String, Double> sitePeakFano = new HashMap<>();
        if (PeerBaselineNormalizer.PEER_MODE_SITE_MEDIAN.equals(peerMode)) {
            for (Map.Entry<String, List<Double>> e : gammaByMonth.entrySet()) {
                if (e.getValue().size() >= 2) {
                    siteGamma.put(e.getKey(), PeerBaselineNormalizer.median(e.getValue()));
                }
            }
            for (Map.Entry<String, List<Double>> e : quietByMonth.entrySet()) {
                if (e.getValue().size() >= 2) {
                    siteQuiet.put(e.getKey(), PeerBaselineNormalizer.median(e.getValue()));
                }
            }
            for (Map.Entry<String, List<Double>> e : peakFanoByMonth.entrySet()) {
                if (e.getValue().size() >= 2) {
                    sitePeakFano.put(e.getKey(), PeerBaselineNormalizer.median(e.getValue()));
                }
            }
        }

        return new SiteSeasonalPeerContext(
                peerMode,
                Collections.unmodifiableMap(qualifyingByLane),
                Collections.unmodifiableMap(siteGamma),
                Collections.unmodifiableMap(siteQuiet),
                Collections.unmodifiableMap(sitePeakFano)
        );
    }

    public static LaneSeasonalAnalysis analyzeLane(
            String laneUid,
            Map<String, List<LaneMonthSeasonalSummary>> summariesByLane,
            int peerMinLanes,
            int minMonthsForSeasonal,
            ZoneId zone
    ) {
        return analyzeLane(
                laneUid,
                summariesByLane,
                computeSitePeerContext(summariesByLane, peerMinLanes),
                minMonthsForSeasonal,
                DEFAULT_YOY_FANO_ABSOLUTE_FLOOR,
                DEFAULT_YOY_FANO_DELTA_THRESHOLD,
                zone
        );
    }

    public static LaneSeasonalAnalysis analyzeLane(
            String laneUid,
            Map<String, List<LaneMonthSeasonalSummary>> summariesByLane,
            SiteSeasonalPeerContext peerCtx,
            int minMonthsForSeasonal,
            double yoyFanoAbsoluteFloor,
            double yoyFanoDeltaThreshold,
            ZoneId zone
    ) {
        ZoneId effectiveZone = zone != null ? zone : ZoneId.systemDefault();
        int clampedMinMonths = Math.max(6, Math.min(12, minMonthsForSeasonal));
        SiteSeasonalPeerContext effectivePeer = peerCtx != null
                ? peerCtx
                : computeSitePeerContext(summariesByLane, 4);

        List<LaneMonthSeasonalSummary> raw = (summariesByLane != null && laneUid != null)
                ? summariesByLane.getOrDefault(laneUid, List.of())
                : List.of();
        List<LaneMonthSeasonalSummary> sortedAll = new ArrayList<>(raw);
        sortedAll.sort(Comparator.comparing(LaneMonthSeasonalSummary::monthKey));

        List<MonthlySeriesPoint> monthlySeries = new ArrayList<>(sortedAll.size());
        List<LaneMonthSeasonalSummary> qualifying = new ArrayList<>();
        for (LaneMonthSeasonalSummary s : sortedAll) {
            if (s == null || s.monthKey() == null) {
                continue;
            }
            monthlySeries.add(new MonthlySeriesPoint(
                    s.monthKey(),
                    s.year(),
                    s.monthOfYear(),
                    s.cleanHourCount(),
                    s.gammaBgMedian(),
                    s.quietGammaBgMedian(),
                    s.peakGammaBgMedian(),
                    s.peakToQuietDeltaPct(),
                    effectivePeer.sitePeerGammaMedian(s.monthKey()),
                    s.gammaFanoMedian(),
                    s.quietGammaFanoMedian(),
                    s.peakGammaFanoMedian(),
                    s.neutronBgMedian(),
                    s.neutronFanoMedian()
            ));
            if (isQualifyingMonth(s)) {
                qualifying.add(s);
            }
        }

        if (qualifying.isEmpty()) {
            return new LaneSeasonalAnalysis(
                    effectiveZone.getId(),
                    QUIET_WINDOW_LOCAL,
                    PEAK_WINDOW_LOCAL,
                    0,
                    0,
                    false,
                    false,
                    effectivePeer.peerMode(),
                    null, null, null, null, null, null,
                    null, null, 0,
                    null, null, null, 0,
                    null, null, null, null,
                    0, 0,
                    List.copyOf(monthlySeries),
                    List.of()
            );
        }

        YearMonth earliestYm = parseYearMonth(qualifying.get(0).monthKey());
        YearMonth latestYm = parseYearMonth(qualifying.get(qualifying.size() - 1).monthKey());
        int totalSpanMonths = (earliestYm != null && latestYm != null)
                ? (int) Math.max(0L, ChronoUnit.MONTHS.between(earliestYm, latestYm))
                : 0;
        int yearsSpanned = (totalSpanMonths / 12) + 1;

        YearMonth latestWinStart = latestYm.minusMonths(11);
        YearMonth priorWinEnd = latestYm.minusMonths(12);
        YearMonth priorWinStart = latestYm.minusMonths(23);

        List<LaneMonthSeasonalSummary> latestWindow = filterWindow(qualifying, latestWinStart, latestYm);
        List<LaneMonthSeasonalSummary> priorWindow = filterWindow(qualifying, priorWinStart, priorWinEnd);

        boolean sufficientForSeasonal = isSufficientAnnualWindow(latestWindow, clampedMinMonths);
        Double latestAnnualAmplitudePct = sufficientForSeasonal ? computeAnnualAmplitudePct(latestWindow) : null;
        Double priorAnnualAmplitudePct = isSufficientAnnualWindow(priorWindow, clampedMinMonths)
                ? computeAnnualAmplitudePct(priorWindow) : null;
        Double yoyAmplitudeDeltaPct = (latestAnnualAmplitudePct != null && priorAnnualAmplitudePct != null)
                ? (latestAnnualAmplitudePct - priorAnnualAmplitudePct)
                : null;

        PeerAnnualStats peerAnnual = effectivePeer.peerAnnualStats(latestYm, clampedMinMonths);
        Double sitePeerAnnualAmplitudePct = peerAnnual.sitePeerAnnualAmplitudePct();
        Double sitePeerYoyAmplitudeDeltaPct = peerAnnual.sitePeerYoyAmplitudeDeltaPct();
        Double peerAmplitudeRatio = (latestAnnualAmplitudePct != null && sitePeerAnnualAmplitudePct != null)
                ? (latestAnnualAmplitudePct / Math.max(1.0, sitePeerAnnualAmplitudePct))
                : null;

        // Build matched same-calendar-month Year-over-Year comparisons (>= 12 months apart)
        Map<Integer, List<LaneMonthSeasonalSummary>> byMonthOfYear = new HashMap<>();
        for (LaneMonthSeasonalSummary s : qualifying) {
            byMonthOfYear.computeIfAbsent(s.monthOfYear(), k -> new ArrayList<>()).add(s);
        }

        List<YoyMonthComparison> comparisons = new ArrayList<>();
        for (int moy = 1; moy <= 12; moy++) {
            List<LaneMonthSeasonalSummary> group = byMonthOfYear.get(moy);
            if (group == null || group.size() < 2) {
                continue;
            }
            // Latest qualifying month in the trailing 12-month cycle
            LaneMonthSeasonalSummary latest = null;
            YearMonth latestEntryYm = null;
            for (int i = group.size() - 1; i >= 0; i--) {
                LaneMonthSeasonalSummary cand = group.get(i);
                YearMonth candYm = parseYearMonth(cand.monthKey());
                if (candYm != null && !candYm.isBefore(latestWinStart) && !candYm.isAfter(latestYm)) {
                    latest = cand;
                    latestEntryYm = candYm;
                    break;
                }
            }
            if (latest == null) {
                continue;
            }
            // Most recent prior occurrence of the same calendar month >= 12 months earlier
            LaneMonthSeasonalSummary prior = null;
            for (int i = group.size() - 1; i >= 0; i--) {
                LaneMonthSeasonalSummary cand = group.get(i);
                YearMonth candYm = parseYearMonth(cand.monthKey());
                if (candYm != null && ChronoUnit.MONTHS.between(candYm, latestEntryYm) >= 12L) {
                    prior = cand;
                    break;
                }
            }
            if (prior == null) {
                continue;
            }

            Double latestQuiet = effectiveQuietOrCleanGamma(latest);
            Double priorQuiet = effectiveQuietOrCleanGamma(prior);
            Double yoyDriftPct = (latestQuiet != null && priorQuiet != null && latestQuiet > 0.0 && priorQuiet > 0.0)
                    ? ((latestQuiet - priorQuiet) / priorQuiet) * 100.0
                    : null;

            Double peerNormDriftPct = null;
            if (effectivePeer.isSiteMedian() && latestQuiet != null && priorQuiet != null
                    && latestQuiet > 0.0 && priorQuiet > 0.0) {
                Double latestPeerQ = effectivePeer.sitePeerQuietGammaMedian(latest.monthKey());
                Double priorPeerQ = effectivePeer.sitePeerQuietGammaMedian(prior.monthKey());
                if (latestPeerQ != null && priorPeerQ != null && latestPeerQ > 0.0 && priorPeerQ > 0.0) {
                    double latestRatio = latestQuiet / latestPeerQ;
                    double priorRatio = priorQuiet / priorPeerQ;
                    if (priorRatio > 0.0) {
                        peerNormDriftPct = ((latestRatio - priorRatio) / priorRatio) * 100.0;
                    }
                }
            }

            Double latestPeakFano = effectivePeakOrCleanFano(latest);
            Double priorPeakFano = effectivePeakOrCleanFano(prior);
            Double yoyFanoDelta = (latestPeakFano != null && priorPeakFano != null)
                    ? (latestPeakFano - priorPeakFano)
                    : null;

            Double peerFanoDelta = null;
            if (effectivePeer.isSiteMedian()) {
                Double latestPeerFano = effectivePeer.sitePeerPeakFanoMedian(latest.monthKey());
                Double priorPeerFano = effectivePeer.sitePeerPeakFanoMedian(prior.monthKey());
                if (latestPeerFano != null && priorPeerFano != null) {
                    peerFanoDelta = latestPeerFano - priorPeerFano;
                }
            }

            Double yoyNeutronDriftPct = (latest.neutronBgMedian() != null && prior.neutronBgMedian() != null
                    && prior.neutronBgMedian() > 0.1)
                    ? ((latest.neutronBgMedian() - prior.neutronBgMedian()) / prior.neutronBgMedian()) * 100.0
                    : null;

            comparisons.add(new YoyMonthComparison(
                    moy,
                    latest.monthKey(),
                    prior.monthKey(),
                    latestQuiet,
                    priorQuiet,
                    yoyDriftPct,
                    peerNormDriftPct,
                    latestPeakFano,
                    priorPeakFano,
                    yoyFanoDelta,
                    latest.peakToQuietDeltaPct(),
                    prior.peakToQuietDeltaPct(),
                    peerFanoDelta,
                    yoyNeutronDriftPct
            ));
        }

        int matchedYoyMonthCount = comparisons.size();
        boolean sufficientForYoy = matchedYoyMonthCount >= MIN_MATCHED_YOY_MONTHS;

        List<Double> driftVals = new ArrayList<>();
        List<Double> peerDriftVals = new ArrayList<>();
        List<Double> allLatestPeakFano = new ArrayList<>();
        List<Double> allPriorPeakFano = new ArrayList<>();
        List<Double> allYoyPeakFanoDelta = new ArrayList<>();
        List<Double> degradedLatestPeakFano = new ArrayList<>();
        List<Double> degradedPriorPeakFano = new ArrayList<>();
        List<Double> degradedYoyPeakFanoDelta = new ArrayList<>();
        List<Double> latestPeakToQuietMatched = new ArrayList<>();
        List<Double> priorPeakToQuietMatched = new ArrayList<>();
        List<Double> neutronDriftVals = new ArrayList<>();

        for (YoyMonthComparison c : comparisons) {
            if (c.yoyBaselineDriftPct() != null) {
                driftVals.add(c.yoyBaselineDriftPct());
            }
            if (c.peerNormalizedDriftPct() != null) {
                peerDriftVals.add(c.peerNormalizedDriftPct());
            }
            if (c.latestPeakFano() != null && c.priorPeakFano() != null && c.yoyPeakFanoDelta() != null) {
                allLatestPeakFano.add(c.latestPeakFano());
                allPriorPeakFano.add(c.priorPeakFano());
                allYoyPeakFanoDelta.add(c.yoyPeakFanoDelta());

                boolean peerFanoGatePasses = !effectivePeer.isSiteMedian()
                        || c.peerPeakFanoDelta() == null
                        || (c.yoyPeakFanoDelta() - Math.max(0.0, c.peerPeakFanoDelta())) >= (0.60 * yoyFanoDeltaThreshold);
                if (c.latestPeakFano() >= yoyFanoAbsoluteFloor
                        && c.yoyPeakFanoDelta() >= yoyFanoDeltaThreshold
                        && peerFanoGatePasses) {
                    degradedLatestPeakFano.add(c.latestPeakFano());
                    degradedPriorPeakFano.add(c.priorPeakFano());
                    degradedYoyPeakFanoDelta.add(c.yoyPeakFanoDelta());
                }
            }
            if (c.latestPeakToQuietDeltaPct() != null) {
                latestPeakToQuietMatched.add(c.latestPeakToQuietDeltaPct());
            }
            if (c.priorPeakToQuietDeltaPct() != null) {
                priorPeakToQuietMatched.add(c.priorPeakToQuietDeltaPct());
            }
            if (c.yoyNeutronDriftPct() != null) {
                neutronDriftVals.add(c.yoyNeutronDriftPct());
            }
        }

        Double yoyQuietBaselineDriftPct = medianOrNull(driftVals);
        Double yoyPeerNormalizedDriftPct = medianOrNull(peerDriftVals);
        int degradedFanoMonthCount = degradedYoyPeakFanoDelta.size();

        Double latestPeakFanoMedian;
        Double priorPeakFanoMedian;
        Double yoyPeakFanoDelta;
        if (degradedFanoMonthCount >= MIN_MATCHED_YOY_MONTHS) {
            latestPeakFanoMedian = medianOrNull(degradedLatestPeakFano);
            priorPeakFanoMedian = medianOrNull(degradedPriorPeakFano);
            yoyPeakFanoDelta = medianOrNull(degradedYoyPeakFanoDelta);
        } else {
            latestPeakFanoMedian = !allLatestPeakFano.isEmpty()
                    ? medianOrNull(allLatestPeakFano)
                    : medianPeakFanoOver(latestWindow);
            priorPeakFanoMedian = medianOrNull(allPriorPeakFano);
            yoyPeakFanoDelta = medianOrNull(allYoyPeakFanoDelta);
        }

        List<Double> latestQuietFanos = new ArrayList<>();
        List<Double> latestPeakToQuietAll = new ArrayList<>();
        for (LaneMonthSeasonalSummary s : latestWindow) {
            if (s.quietGammaFanoMedian() != null && s.quietGammaFanoMedian() > 0.0) {
                latestQuietFanos.add(s.quietGammaFanoMedian());
            }
            if (s.peakToQuietDeltaPct() != null) {
                latestPeakToQuietAll.add(s.peakToQuietDeltaPct());
            }
        }
        List<Double> priorPeakToQuietAll = new ArrayList<>();
        for (LaneMonthSeasonalSummary s : priorWindow) {
            if (s.peakToQuietDeltaPct() != null) {
                priorPeakToQuietAll.add(s.peakToQuietDeltaPct());
            }
        }

        Double latestQuietFanoMedian = medianOrNull(latestQuietFanos);
        Double latestPeakToQuietDeltaPct = !latestPeakToQuietMatched.isEmpty()
                ? medianOrNull(latestPeakToQuietMatched)
                : medianOrNull(latestPeakToQuietAll);
        Double priorPeakToQuietDeltaPct = !priorPeakToQuietMatched.isEmpty()
                ? medianOrNull(priorPeakToQuietMatched)
                : medianOrNull(priorPeakToQuietAll);
        Double yoyNeutronBaselineDriftPct = medianOrNull(neutronDriftVals);

        return new LaneSeasonalAnalysis(
                effectiveZone.getId(),
                QUIET_WINDOW_LOCAL,
                PEAK_WINDOW_LOCAL,
                qualifying.size(),
                yearsSpanned,
                sufficientForSeasonal,
                sufficientForYoy,
                effectivePeer.peerMode(),
                latestAnnualAmplitudePct,
                priorAnnualAmplitudePct,
                yoyAmplitudeDeltaPct,
                sitePeerAnnualAmplitudePct,
                peerAmplitudeRatio,
                sitePeerYoyAmplitudeDeltaPct,
                yoyQuietBaselineDriftPct,
                yoyPeerNormalizedDriftPct,
                peerDriftVals.size(),
                yoyPeakFanoDelta,
                latestPeakFanoMedian,
                priorPeakFanoMedian,
                degradedFanoMonthCount,
                latestQuietFanoMedian,
                latestPeakToQuietDeltaPct,
                priorPeakToQuietDeltaPct,
                yoyNeutronBaselineDriftPct,
                matchedYoyMonthCount,
                totalSpanMonths,
                List.copyOf(monthlySeries),
                List.copyOf(comparisons)
        );
    }

    /**
     * Executes Rule #20 ({@code DIAG-GAMMA-SEASONAL}) across all lanes in {@link AssessmentContext}.
     */
    public static List<TriggeredAssessment> evaluateRule(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        if (ctx == null) {
            return List.of();
        }
        Map<String, List<LaneMonthSeasonalSummary>> summariesByLane = ctx.laneMonthlySeasonalSummariesByUid();
        if (summariesByLane == null || summariesByLane.isEmpty()) {
            return List.of();
        }

        double yoyBaselineDriftThresholdPct = ctx.paramDouble(
                ruleId, "yoyBaselineDriftThresholdPct", DEFAULT_YOY_BASELINE_DRIFT_THRESHOLD_PCT, 4.0, 40.0);
        double seasonalAmplitudeThresholdPct = ctx.paramDouble(
                ruleId, "seasonalAmplitudeThresholdPct", DEFAULT_SEASONAL_AMPLITUDE_THRESHOLD_PCT, 8.0, 80.0);
        double seasonalGrowthThresholdPct = ctx.paramDouble(
                ruleId, "seasonalGrowthThresholdPct", DEFAULT_SEASONAL_GROWTH_THRESHOLD_PCT, 3.0, 30.0);
        double yoyFanoDeltaThreshold = ctx.paramDouble(
                ruleId, "yoyFanoDeltaThreshold", DEFAULT_YOY_FANO_DELTA_THRESHOLD, 0.15, 2.0);
        double yoyFanoAbsoluteFloor = ctx.paramDouble(
                ruleId, "yoyFanoAbsoluteFloor", DEFAULT_YOY_FANO_ABSOLUTE_FLOOR, 1.20, 5.0);
        int minMonthsForSeasonal = ctx.paramInt(
                ruleId, "minMonthsForSeasonal", DEFAULT_MIN_MONTHS_FOR_SEASONAL, 6, 12);

        int peerMinLanes = ctx.config().effectivePeerNormalizationMinLanes();
        ZoneId zone = ctx.seasonalTimeZone();
        SiteSeasonalPeerContext peerCtx = computeSitePeerContext(summariesByLane, peerMinLanes);

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<LaneMonthSeasonalSummary>> entry : summariesByLane.entrySet()) {
            String laneUid = entry.getKey();
            List<LaneMonthSeasonalSummary> laneSummaries = entry.getValue();
            if (laneUid == null || laneUid.isBlank() || laneSummaries == null || laneSummaries.isEmpty()) {
                continue;
            }
            LaneSeasonalAnalysis analysis = analyzeLane(
                    laneUid,
                    summariesByLane,
                    peerCtx,
                    minMonthsForSeasonal,
                    yoyFanoAbsoluteFloor,
                    yoyFanoDeltaThreshold,
                    zone
            );

            TriggeredAssessment hit = evaluateLaneAnalysis(
                    laneUid,
                    laneSummaries,
                    ctx.laneRollupsByUid().get(laneUid),
                    analysis,
                    yoyBaselineDriftThresholdPct,
                    seasonalAmplitudeThresholdPct,
                    seasonalGrowthThresholdPct,
                    yoyFanoDeltaThreshold,
                    yoyFanoAbsoluteFloor,
                    ruleId,
                    ruleVersion
            );
            if (hit != null) {
                out.add(hit);
            }
        }
        return out;
    }

    private record PathwayCandidate(
            String triggerPath,
            Severity severity,
            int tieBreakRank,
            int occurrenceCount,
            double currentRateMetric,
            double activeThresholdPct,
            String observedText
    ) {}

    private static TriggeredAssessment evaluateLaneAnalysis(
            String laneUid,
            List<LaneMonthSeasonalSummary> laneSummaries,
            List<LaneHourRollup> liveRollups,
            LaneSeasonalAnalysis a,
            double yoyBaselineDriftThresholdPct,
            double seasonalAmplitudeThresholdPct,
            double seasonalGrowthThresholdPct,
            double yoyFanoDeltaThreshold,
            double yoyFanoAbsoluteFloor,
            String ruleId,
            String ruleVersion
    ) {
        boolean siteMedian = PeerBaselineNormalizer.PEER_MODE_SITE_MEDIAN.equals(a.peerMode());
        List<PathwayCandidate> candidates = new ArrayList<>(3);

        // ---------------------------------------------------------------------
        // Pathway 1: YOY_BASELINE_DRIFT (same-calendar-month YoY quiet shift)
        // ---------------------------------------------------------------------
        if (a.sufficientForYoy() && a.yoyQuietBaselineDriftPct() != null) {
            double signedDrift = a.yoyQuietBaselineDriftPct();
            double absDrift = Math.abs(signedDrift);
            int sameSignMonths = 0;
            for (YoyMonthComparison c : a.yoyMonthComparisons()) {
                if (c.yoyBaselineDriftPct() != null
                        && ((signedDrift > 0.0 && c.yoyBaselineDriftPct() > 0.0)
                        || (signedDrift < 0.0 && c.yoyBaselineDriftPct() < 0.0))) {
                    sameSignMonths++;
                }
            }
            boolean peerSuppressed = siteMedian
                    && a.matchedPeerDriftCount() >= MIN_MATCHED_YOY_MONTHS
                    && a.yoyPeerNormalizedDriftPct() != null
                    && Math.abs(a.yoyPeerNormalizedDriftPct()) < (0.60 * yoyBaselineDriftThresholdPct);

            if (absDrift >= yoyBaselineDriftThresholdPct && sameSignMonths >= MIN_MATCHED_YOY_MONTHS && !peerSuppressed) {
                Severity sev = absDrift >= 18.0 ? Severity.MAINTENANCE : Severity.ADVISORY;
                String dir = signedDrift >= 0.0 ? "increased" : "decreased";
                String peerClause = (siteMedian && a.yoyPeerNormalizedDriftPct() != null)
                        ? String.format(Locale.US, " (%+.1f%% peer-normalized)", a.yoyPeerNormalizedDriftPct())
                        : "";
                String observed = String.format(Locale.US,
                        "Year-over-year quiet pre-dawn gamma baseline %s by %.1f%%%s across %d matched calendar months (>= %.1f%% threshold).",
                        dir, absDrift, peerClause, a.matchedYoyMonthCount(), yoyBaselineDriftThresholdPct);
                candidates.add(new PathwayCandidate(
                        TRIGGER_YOY_BASELINE_DRIFT,
                        sev,
                        2,
                        a.matchedYoyMonthCount(),
                        SubsystemHealthModels.round2(absDrift),
                        yoyBaselineDriftThresholdPct,
                        observed
                ));
            }
        }

        // ---------------------------------------------------------------------
        // Pathway 2: SEASONAL_AMPLITUDE / SEASONAL_AMPLITUDE_GROWTH
        // ---------------------------------------------------------------------
        if (a.sufficientForSeasonal() && a.latestAnnualAmplitudePct() != null) {
            double amp = a.latestAnnualAmplitudePct();
            Double peerRatio = a.peerAmplitudeRatio();
            boolean ampTriggered = amp > seasonalAmplitudeThresholdPct
                    && (!siteMedian || peerRatio == null || peerRatio >= 2.0);
            boolean growthTriggered = a.yearsSpanned() >= 2
                    && a.yoyAmplitudeDeltaPct() != null
                    && a.yoyAmplitudeDeltaPct() >= seasonalGrowthThresholdPct
                    && (!siteMedian || a.sitePeerYoyAmplitudeDeltaPct() == null
                    || a.sitePeerYoyAmplitudeDeltaPct() < (0.5 * a.yoyAmplitudeDeltaPct()));

            if (ampTriggered || growthTriggered) {
                Severity sev = (amp >= 35.0 || (peerRatio != null && peerRatio >= 3.0))
                        ? Severity.MAINTENANCE : Severity.ADVISORY;
                if (growthTriggered) {
                    String peerClause = (siteMedian && a.sitePeerYoyAmplitudeDeltaPct() != null)
                            ? String.format(Locale.US, " while site peers shifted %+.1f percentage points", a.sitePeerYoyAmplitudeDeltaPct())
                            : "";
                    String observed = String.format(Locale.US,
                            "Annual seasonal gamma swing widened by +%.1f percentage points YoY (from %.1f%% to %.1f%%)%s across %d clean months.",
                            a.yoyAmplitudeDeltaPct(),
                            a.priorAnnualAmplitudePct() != null ? a.priorAnnualAmplitudePct() : 0.0,
                            amp,
                            peerClause,
                            a.monthsAvailable());
                    candidates.add(new PathwayCandidate(
                            TRIGGER_SEASONAL_AMPLITUDE_GROWTH,
                            sev,
                            1,
                            a.monthsAvailable(),
                            SubsystemHealthModels.round2(a.yoyAmplitudeDeltaPct()),
                            seasonalGrowthThresholdPct,
                            observed
                    ));
                } else {
                    String peerClause = (siteMedian && peerRatio != null)
                            ? String.format(Locale.US, " (%.1fx site peer seasonal amplitude)", peerRatio)
                            : "";
                    String observed = String.format(Locale.US,
                            "Annual seasonal gamma background amplitude reached %.1f%%%s across %d clean months (> %.1f%% threshold).",
                            amp, peerClause, a.monthsAvailable(), seasonalAmplitudeThresholdPct);
                    candidates.add(new PathwayCandidate(
                            TRIGGER_SEASONAL_AMPLITUDE,
                            sev,
                            0,
                            a.monthsAvailable(),
                            SubsystemHealthModels.round2(amp),
                            seasonalAmplitudeThresholdPct,
                            observed
                    ));
                }
            }
        }

        // ---------------------------------------------------------------------
        // Pathway 3: YOY_FANO_DEGRADATION (stationary within-hour 1 Hz Fano)
        // ---------------------------------------------------------------------
        if (a.degradedFanoMonthCount() >= MIN_MATCHED_YOY_MONTHS
                && a.latestPeakFanoMedian() != null
                && a.priorPeakFanoMedian() != null
                && a.yoyPeakFanoDelta() != null
                && a.latestPeakFanoMedian() >= yoyFanoAbsoluteFloor
                && a.yoyPeakFanoDelta() >= yoyFanoDeltaThreshold) {
            Severity sev = (a.latestPeakFanoMedian() >= 2.50 || a.yoyPeakFanoDelta() >= 0.80)
                    ? Severity.MAINTENANCE : Severity.ADVISORY;
            String observed = String.format(Locale.US,
                    "Stationary within-hour 1 Hz peak-window gamma Fano ratio increased by +%.2f YoY (from %.2f to %.2f) across %d matched calendar months (>= +%.2f delta and >= %.2f floor).",
                    a.yoyPeakFanoDelta(), a.priorPeakFanoMedian(), a.latestPeakFanoMedian(),
                    a.degradedFanoMonthCount(), yoyFanoDeltaThreshold, yoyFanoAbsoluteFloor);
            candidates.add(new PathwayCandidate(
                    TRIGGER_YOY_FANO_DEGRADATION,
                    sev,
                    3,
                    a.degradedFanoMonthCount(),
                    SubsystemHealthModels.round3(a.yoyPeakFanoDelta()),
                    yoyBaselineDriftThresholdPct,
                    observed
            ));
        }

        if (candidates.isEmpty()) {
            return null;
        }

        candidates.sort(Comparator.comparingInt((PathwayCandidate c) -> c.severity().rank()).reversed()
                .thenComparing(Comparator.comparingInt(PathwayCandidate::tieBreakRank).reversed()));
        PathwayCandidate winner = candidates.get(0);

        // Resolve lane metadata (preferring live rollups if present, else latest monthly summary)
        LaneMonthSeasonalSummary latestSummary = laneSummaries.get(laneSummaries.size() - 1);
        for (LaneMonthSeasonalSummary cand : laneSummaries) {
            if (cand != null && cand.monthKey() != null
                    && (latestSummary == null || latestSummary.monthKey() == null
                    || cand.monthKey().compareTo(latestSummary.monthKey()) >= 0)) {
                latestSummary = cand;
            }
        }
        LaneHourRollup latestRollup = (liveRollups != null && !liveRollups.isEmpty())
                ? liveRollups.get(liveRollups.size() - 1) : null;

        String summaryLabel = null;
        for (int i = laneSummaries.size() - 1; i >= 0; i--) {
            LaneMonthSeasonalSummary s = laneSummaries.get(i);
            if (s != null && s.laneLabel() != null && !s.laneLabel().isBlank()
                    && !BuiltInRuleHelpers.isUrnLabel(s.laneLabel())) {
                summaryLabel = s.laneLabel().trim();
                break;
            }
        }
        String laneLabel = (liveRollups != null && !liveRollups.isEmpty())
                ? BuiltInRuleHelpers.safeLabel(
                        BuiltInRuleHelpers.resolveLaneLabel(liveRollups, summaryLabel != null ? summaryLabel : latestSummary.laneLabel()),
                        laneUid)
                : BuiltInRuleHelpers.safeLabel(
                        summaryLabel != null ? summaryLabel : latestSummary.laneLabel(),
                        laneUid);
        String equipmentFamily = firstNonBlank(
                latestRollup != null ? latestRollup.equipmentFamily : null,
                latestSummary.equipmentFamily(),
                "GENERIC_RPM"
        );
        String driverModel = firstNonBlank(
                latestRollup != null ? latestRollup.driverModel : null,
                latestSummary.driverModel(),
                null
        );
        String opView = firstNonBlank(
                latestRollup != null ? latestRollup.operationalView : null,
                latestSummary.operationalView(),
                null
        );

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("triggerPath", winner.triggerPath());
        metrics.put("monthsAvailable", a.monthsAvailable());
        metrics.put("yearsSpanned", a.yearsSpanned());
        metrics.put("matchedYoyMonthCount", a.matchedYoyMonthCount());
        metrics.put("peerMode", a.peerMode());
        if (a.yoyQuietBaselineDriftPct() != null) {
            metrics.put("yoyBaselineDriftPct", SubsystemHealthModels.round2(a.yoyQuietBaselineDriftPct()));
        }
        if (a.yoyPeerNormalizedDriftPct() != null) {
            metrics.put("yoyPeerNormalizedDriftPct", SubsystemHealthModels.round2(a.yoyPeerNormalizedDriftPct()));
        }
        if (a.latestAnnualAmplitudePct() != null) {
            metrics.put("seasonalAmplitudePct", SubsystemHealthModels.round2(a.latestAnnualAmplitudePct()));
        }
        if (a.priorAnnualAmplitudePct() != null) {
            metrics.put("priorSeasonalAmplitudePct", SubsystemHealthModels.round2(a.priorAnnualAmplitudePct()));
        }
        if (a.yoyAmplitudeDeltaPct() != null) {
            metrics.put("yoyAmplitudeDeltaPct", SubsystemHealthModels.round2(a.yoyAmplitudeDeltaPct()));
        }
        if (a.peerAmplitudeRatio() != null) {
            metrics.put("peerAmplitudeRatio", SubsystemHealthModels.round2(a.peerAmplitudeRatio()));
        }
        if (a.latestPeakFanoMedian() != null) {
            metrics.put("latestPeakFano", SubsystemHealthModels.round3(a.latestPeakFanoMedian()));
        }
        if (a.priorPeakFanoMedian() != null) {
            metrics.put("priorPeakFano", SubsystemHealthModels.round3(a.priorPeakFanoMedian()));
        }
        if (a.yoyPeakFanoDelta() != null) {
            metrics.put("yoyPeakFanoDelta", SubsystemHealthModels.round3(a.yoyPeakFanoDelta()));
        }
        if (a.latestPeakToQuietDeltaPct() != null) {
            metrics.put("latestPeakToQuietDeltaPct", SubsystemHealthModels.round2(a.latestPeakToQuietDeltaPct()));
        }
        if (a.priorPeakToQuietDeltaPct() != null) {
            metrics.put("priorPeakToQuietDeltaPct", SubsystemHealthModels.round2(a.priorPeakToQuietDeltaPct()));
        }
        metrics.put("thresholdPct", SubsystemHealthModels.round2(winner.activeThresholdPct()));
        metrics.put("fanoDeltaThreshold", SubsystemHealthModels.round3(yoyFanoDeltaThreshold));

        SparklineSeries sparkline = buildMonthlySparkline(a.monthlySeries());
        int windowDays = Math.min(3650, Math.max(30, Math.max(a.totalSpanMonths(), a.monthsAvailable()) * 30));
        String latestFaultTs = latestSummary.monthKey() + "-01T00:00:00Z";

        return new TriggeredAssessment(
                DtcCode.DIAG_GAMMA_SEASONAL,
                winner.severity(),
                laneUid,
                laneLabel,
                opView,
                equipmentFamily,
                driverModel,
                winner.occurrenceCount(),
                windowDays,
                winner.currentRateMetric(),
                winner.observedText(),
                metrics,
                sparkline,
                List.of(latestFaultTs),
                ruleId,
                ruleVersion,
                null
        );
    }

    private static SparklineSeries buildMonthlySparkline(List<MonthlySeriesPoint> series) {
        if (series == null || series.isEmpty()) {
            return null;
        }
        int start = Math.max(0, series.size() - MAX_SPARKLINE_MONTHS);
        List<String> ts = new ArrayList<>();
        List<Double> vals = new ArrayList<>();
        List<Double> peers = new ArrayList<>();
        for (int i = start; i < series.size(); i++) {
            MonthlySeriesPoint pt = series.get(i);
            if (pt == null || pt.gammaBgMedian() == null || !Double.isFinite(pt.gammaBgMedian())) {
                continue;
            }
            ts.add(pt.month() + "-01T00:00:00Z");
            vals.add(SubsystemHealthModels.round2(pt.gammaBgMedian()));
            peers.add(pt.sitePeerGammaMedian() != null ? SubsystemHealthModels.round2(pt.sitePeerGammaMedian()) : null);
        }
        return ts.isEmpty() ? null : new SparklineSeries(ts, vals, peers);
    }

    static boolean isQualifyingMonth(LaneMonthSeasonalSummary s) {
        return s != null
                && s.monthKey() != null
                && s.cleanHourCount() >= MIN_CLEAN_HOURS_PER_MONTH
                && s.gammaBgMedian() != null
                && Double.isFinite(s.gammaBgMedian())
                && s.gammaBgMedian() > 0.0;
    }

    static Double effectiveQuietOrCleanGamma(LaneMonthSeasonalSummary s) {
        if (s == null) {
            return null;
        }
        if (s.quietHourCount() >= MIN_QUIET_HOURS_FOR_QUIET_MEDIAN
                && s.quietGammaBgMedian() != null
                && Double.isFinite(s.quietGammaBgMedian())
                && s.quietGammaBgMedian() > 0.0) {
            return s.quietGammaBgMedian();
        }
        if (s.gammaBgMedian() != null && Double.isFinite(s.gammaBgMedian()) && s.gammaBgMedian() > 0.0) {
            return s.gammaBgMedian();
        }
        return null;
    }

    static Double effectivePeakOrCleanFano(LaneMonthSeasonalSummary s) {
        if (s == null) {
            return null;
        }
        if (s.peakHourCount() >= MIN_PEAK_HOURS_FOR_PEAK_FANO
                && s.peakGammaFanoMedian() != null
                && Double.isFinite(s.peakGammaFanoMedian())
                && s.peakGammaFanoMedian() > 0.0) {
            return s.peakGammaFanoMedian();
        }
        if (s.gammaFanoMedian() != null && Double.isFinite(s.gammaFanoMedian()) && s.gammaFanoMedian() > 0.0) {
            return s.gammaFanoMedian();
        }
        return null;
    }

    private static List<LaneMonthSeasonalSummary> filterWindow(
            List<LaneMonthSeasonalSummary> qualifying,
            YearMonth startInclusive,
            YearMonth endInclusive
    ) {
        if (qualifying == null || qualifying.isEmpty() || startInclusive == null || endInclusive == null) {
            return List.of();
        }
        List<LaneMonthSeasonalSummary> out = new ArrayList<>();
        for (LaneMonthSeasonalSummary s : qualifying) {
            YearMonth ym = parseYearMonth(s.monthKey());
            if (ym != null && !ym.isBefore(startInclusive) && !ym.isAfter(endInclusive)) {
                out.add(s);
            }
        }
        return out;
    }

    private static boolean isSufficientAnnualWindow(
            List<LaneMonthSeasonalSummary> windowMonths,
            int minMonthsForSeasonal
    ) {
        if (windowMonths == null || windowMonths.size() < minMonthsForSeasonal) {
            return false;
        }
        YearMonth first = parseYearMonth(windowMonths.get(0).monthKey());
        YearMonth last = parseYearMonth(windowMonths.get(windowMonths.size() - 1).monthKey());
        if (first == null || last == null) {
            return false;
        }
        return ChronoUnit.MONTHS.between(first, last) >= MIN_SPAN_MONTHS_FOR_SEASONAL;
    }

    private static Double computeAnnualAmplitudePct(List<LaneMonthSeasonalSummary> windowMonths) {
        if (windowMonths == null || windowMonths.isEmpty()) {
            return null;
        }
        List<Double> meds = new ArrayList<>(windowMonths.size());
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (LaneMonthSeasonalSummary s : windowMonths) {
            Double v = s.gammaBgMedian();
            if (v != null && Double.isFinite(v) && v > 0.0) {
                meds.add(v);
                if (v < min) min = v;
                if (v > max) max = v;
            }
        }
        if (meds.isEmpty() || !Double.isFinite(min) || !Double.isFinite(max)) {
            return null;
        }
        double annualMed = PeerBaselineNormalizer.median(meds);
        if (annualMed <= 0.0) {
            return null;
        }
        return ((max - min) / annualMed) * 100.0;
    }

    private static Double medianPeakFanoOver(List<LaneMonthSeasonalSummary> windowMonths) {
        if (windowMonths == null || windowMonths.isEmpty()) {
            return null;
        }
        List<Double> vals = new ArrayList<>();
        for (LaneMonthSeasonalSummary s : windowMonths) {
            Double pf = effectivePeakOrCleanFano(s);
            if (pf != null && Double.isFinite(pf) && pf > 0.0) {
                vals.add(pf);
            }
        }
        return medianOrNull(vals);
    }

    private static Double medianOrNull(List<Double> vals) {
        if (vals == null || vals.isEmpty()) {
            return null;
        }
        double[] sorted = PeerBaselineNormalizer.toSortedArray(vals);
        if (sorted.length == 0) {
            return null;
        }
        return PeerBaselineNormalizer.percentileSorted(sorted, 0.50);
    }

    private static YearMonth parseYearMonth(String monthKey) {
        if (monthKey == null || monthKey.isBlank()) {
            return null;
        }
        try {
            return YearMonth.parse(monthKey.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Double round2OrNull(Double v) {
        return (v != null && Double.isFinite(v)) ? SubsystemHealthModels.round2(v) : null;
    }

    private static Double round3OrNull(Double v) {
        return (v != null && Double.isFinite(v)) ? SubsystemHealthModels.round3(v) : null;
    }

    private static String firstNonBlank(String a, String b, String fallback) {
        if (a != null && !a.isBlank()) {
            return a.trim();
        }
        if (b != null && !b.isBlank()) {
            return b.trim();
        }
        return fallback;
    }
}
