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

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Cross-lane peer-median baseline normalizer with automatic small-site ({@code < minPeerLanes})
 * trailing self-baseline fallback, diurnal heatmap matrix builder, and quantile helpers.
 */
public final class PeerBaselineNormalizer {

    public static final String PEER_MODE_SITE_MEDIAN = "SITE_MEDIAN";
    public static final String PEER_MODE_SELF_BASELINE = "SELF_BASELINE";

    public record PeerEnvelopePoint(
            long bucketHourEpochSec,
            String bucketHourUtc,
            double p25,
            double p50,
            double p75,
            int laneCount
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("bucketHourUtc", bucketHourUtc);
            m.put("p25", SubsystemHealthModels.round2(p25));
            m.put("p50", SubsystemHealthModels.round2(p50));
            m.put("p75", SubsystemHealthModels.round2(p75));
            return m;
        }
    }

    public record PeerBaselineResult(
            String peerMode,
            TreeMap<Long, PeerEnvelopePoint> siteEnvelopeByHour,
            Map<String, Double> siteMedianDiurnalAmplitudeByDate
    ) {
        public Double siteMedianGammaAt(long bucketHourEpochSec) {
            PeerEnvelopePoint pt = siteEnvelopeByHour.get(bucketHourEpochSec);
            return pt != null ? pt.p50() : null;
        }
    }

    public record DiurnalMatrix(
            List<String> dates,
            List<Integer> hoursUtc,
            List<List<Double>> deltaPctGrid
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dates", dates);
            m.put("hoursUtc", hoursUtc);
            m.put("deltaPctGrid", deltaPctGrid);
            return m;
        }
    }

    private PeerBaselineNormalizer() {
    }

    /**
     * Builds hourly site peer envelopes ({@code p25}, {@code p50}, {@code p75}) across active portal
     * lanes, falling back cleanly to {@link #PEER_MODE_SELF_BASELINE} whenever fewer than
     * {@code minPeerLanes} active lanes are reporting.
     */
    public static PeerBaselineResult computePeerBaseline(
            Map<String, List<LaneHourRollup>> laneRollupsByUid,
            int minPeerLanes
    ) {
        int threshold = Math.max(2, minPeerLanes);
        int activeLanes = 0;
        TreeMap<Long, List<Double>> gammaByHour = new TreeMap<>();
        Map<String, Map<LocalDate, List<Double>>> laneDailyGamma = new LinkedHashMap<>();

        if (laneRollupsByUid != null) {
            for (Map.Entry<String, List<LaneHourRollup>> entry : laneRollupsByUid.entrySet()) {
                List<LaneHourRollup> list = entry.getValue();
                if (list == null || list.isEmpty()) {
                    continue;
                }
                boolean hasGamma = false;
                for (LaneHourRollup r : list) {
                    if (r != null && r.gammaSampleCount > 0L && r.gammaBgMean > 0.0) {
                        hasGamma = true;
                        gammaByHour.computeIfAbsent(r.bucketHourEpochSec, k -> new ArrayList<>())
                                .add(r.gammaBgMean);
                        LocalDate date = Instant.ofEpochSecond(r.bucketHourEpochSec)
                                .atZone(ZoneOffset.UTC).toLocalDate();
                        laneDailyGamma.computeIfAbsent(entry.getKey(), k -> new TreeMap<>())
                                .computeIfAbsent(date, k -> new ArrayList<>())
                                .add(r.gammaBgMean);
                    }
                }
                if (hasGamma) {
                    activeLanes++;
                }
            }
        }

        String mode = activeLanes >= threshold ? PEER_MODE_SITE_MEDIAN : PEER_MODE_SELF_BASELINE;
        TreeMap<Long, PeerEnvelopePoint> envelope = new TreeMap<>();

        if (PEER_MODE_SITE_MEDIAN.equals(mode)) {
            for (Map.Entry<Long, List<Double>> entry : gammaByHour.entrySet()) {
                List<Double> vals = entry.getValue();
                if (vals.isEmpty()) {
                    continue;
                }
                double[] sorted = toSortedArray(vals);
                double p25 = percentileSorted(sorted, 0.25);
                double p50 = percentileSorted(sorted, 0.50);
                double p75 = percentileSorted(sorted, 0.75);
                envelope.put(entry.getKey(), new PeerEnvelopePoint(
                        entry.getKey(),
                        SubsystemHealthModels.hourIso(entry.getKey()),
                        p25, p50, p75, sorted.length
                ));
            }
        } else {
            // Small-site fallback (< 4 lanes): trailing 7-day rolling self-baseline across available samples
            List<Long> hours = new ArrayList<>(gammaByHour.keySet());
            for (int i = 0; i < hours.size(); i++) {
                long h = hours.get(i);
                long windowStart = h - (7L * 86_400L);
                List<Double> windowVals = new ArrayList<>();
                for (int j = i; j >= 0; j--) {
                    long prevH = hours.get(j);
                    if (prevH < windowStart) {
                        break;
                    }
                    windowVals.addAll(gammaByHour.get(prevH));
                }
                if (windowVals.isEmpty()) {
                    continue;
                }
                double[] sorted = toSortedArray(windowVals);
                envelope.put(h, new PeerEnvelopePoint(
                        h,
                        SubsystemHealthModels.hourIso(h),
                        percentileSorted(sorted, 0.25),
                        percentileSorted(sorted, 0.50),
                        percentileSorted(sorted, 0.75),
                        Math.max(1, activeLanes)
                ));
            }
        }

        // Compute per-date site median diurnal amplitude (peak-to-mean %) across lanes
        Map<LocalDate, List<Double>> dailyAmplitudes = new TreeMap<>();
        for (Map<LocalDate, List<Double>> perDate : laneDailyGamma.values()) {
            for (Map.Entry<LocalDate, List<Double>> e : perDate.entrySet()) {
                List<Double> vals = e.getValue();
                if (vals.size() < 6) {
                    continue;
                }
                double mean = mean(vals);
                double max = max(vals);
                if (mean > 0.0) {
                    double ampPct = ((max - mean) / mean) * 100.0;
                    dailyAmplitudes.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(ampPct);
                }
            }
        }
        Map<String, Double> medianAmpByDate = new LinkedHashMap<>();
        for (Map.Entry<LocalDate, List<Double>> e : dailyAmplitudes.entrySet()) {
            medianAmpByDate.put(e.getKey().toString(), median(e.getValue()));
        }

        return new PeerBaselineResult(mode, envelope, medianAmpByDate);
    }

    /**
     * Builds the {@code diurnalMatrix} ({@code dates[]} x {@code hoursUtc[0..23]}) expressing
     * each UTC hour's percentage deviation from that day's mean gamma background.
     */
    public static DiurnalMatrix buildDiurnalMatrix(List<LaneHourRollup> laneSeries, int maxDays) {
        List<Integer> hoursUtc = new ArrayList<>(24);
        for (int h = 0; h < 24; h++) {
            hoursUtc.add(h);
        }
        if (laneSeries == null || laneSeries.isEmpty()) {
            return new DiurnalMatrix(List.of(), hoursUtc, List.of());
        }
        TreeMap<LocalDate, Double[]> byDate = new TreeMap<>();
        for (LaneHourRollup r : laneSeries) {
            if (r == null || r.gammaSampleCount <= 0L || r.gammaBgMean <= 0.0) {
                continue;
            }
            var zdt = Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC);
            LocalDate date = zdt.toLocalDate();
            int hour = zdt.getHour();
            Double[] row = byDate.computeIfAbsent(date, k -> new Double[24]);
            row[hour] = r.gammaBgMean;
        }
        List<LocalDate> allDates = new ArrayList<>(byDate.keySet());
        int limit = Math.max(1, Math.min(maxDays, 60));
        if (allDates.size() > limit) {
            allDates = allDates.subList(allDates.size() - limit, allDates.size());
        }

        List<String> dateLabels = new ArrayList<>(allDates.size());
        List<List<Double>> grid = new ArrayList<>(allDates.size());
        for (LocalDate d : allDates) {
            dateLabels.add(d.toString());
            Double[] row = byDate.get(d);
            double sum = 0.0;
            int cnt = 0;
            for (Double v : row) {
                if (v != null && Double.isFinite(v) && v > 0.0) {
                    sum += v;
                    cnt++;
                }
            }
            double dayMean = cnt > 0 ? sum / cnt : 0.0;
            List<Double> deltaRow = new ArrayList<>(24);
            for (int h = 0; h < 24; h++) {
                Double v = row[h];
                if (v == null || dayMean <= 0.0) {
                    deltaRow.add(null);
                } else {
                    deltaRow.add(SubsystemHealthModels.round2(((v - dayMean) / dayMean) * 100.0));
                }
            }
            grid.add(deltaRow);
        }
        return new DiurnalMatrix(dateLabels, hoursUtc, grid);
    }

    public static double[] toSortedArray(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return new double[0];
        }
        double[] arr = new double[values.size()];
        int n = 0;
        for (Double v : values) {
            if (v != null && Double.isFinite(v)) {
                arr[n++] = v;
            }
        }
        double[] trimmed = n == arr.length ? arr : Arrays.copyOf(arr, n);
        Arrays.sort(trimmed);
        return trimmed;
    }

    public static double median(List<Double> values) {
        double[] sorted = toSortedArray(values);
        return percentileSorted(sorted, 0.50);
    }

    public static double median(double[] values) {
        if (values == null || values.length == 0) {
            return 0.0;
        }
        double[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        return percentileSorted(copy, 0.50);
    }

    public static double percentileSorted(double[] sorted, double p) {
        if (sorted == null || sorted.length == 0) {
            return 0.0;
        }
        if (sorted.length == 1) {
            return sorted[0];
        }
        double clamped = Math.max(0.0, Math.min(1.0, p));
        double idx = clamped * (sorted.length - 1);
        int lo = (int) Math.floor(idx);
        int hi = (int) Math.ceil(idx);
        if (lo == hi) {
            return sorted[lo];
        }
        double frac = idx - lo;
        return sorted[lo] + frac * (sorted[hi] - sorted[lo]);
    }

    public static double mean(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return 0.0;
        }
        double sum = 0.0;
        int n = 0;
        for (Double v : values) {
            if (v != null && Double.isFinite(v)) {
                sum += v;
                n++;
            }
        }
        return n > 0 ? sum / n : 0.0;
    }

    public static double max(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return 0.0;
        }
        double m = Double.NEGATIVE_INFINITY;
        for (Double v : values) {
            if (v != null && Double.isFinite(v) && v > m) {
                m = v;
            }
        }
        return Double.isFinite(m) ? m : 0.0;
    }
}
