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

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneMonthOperationalSummary;
import com.botts.impl.service.oscar.diagnostics.health.rules.BuiltInRuleHelpers;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Instant multi-year operational analytics engine backed exclusively by OSCAR's bounded hourly
 * rollup shards and immutable closed-month summary cache ({@code operational-analytics-cache.v1.json.gz}).
 *
 * <ul>
 *   <li>Zero DuckDB sessions, zero PostgreSQL queries, {@code O(1)} heap memory up to 10 years
 *       (120 months, 1..3650 days).</li>
 *   <li>Computes throughput, exclusive Gamma/Neutron/Gamma+Neutron alarm totals and rates, RPM and
 *       camera uptime SLAs (3-decimal precision), 24x7 UTC shift heatmap, speed distribution
 *       (1..100 kph strictly excluding {@code > 100 kph} photo-beam artifacts), and exact-with-fallback
 *       {@code > 8 kph} speed compliance.</li>
 * </ul>
 */
public final class OperationalAnalyticsEngine {

    public static final int SCHEMA_VERSION = 1;
    public static final int DEFAULT_WINDOW_DAYS = 365;
    public static final int MIN_WINDOW_DAYS = 1;
    public static final int MAX_WINDOW_DAYS = 3650;
    public static final int AUTO_DAILY_MAX_DAYS = 90;

    public static final String GRANULARITY_AUTO = "auto";
    public static final String GRANULARITY_DAILY = "daily";
    public static final String GRANULARITY_MONTHLY = "monthly";

    public static final String SPEED_METHOD_EXACT = "EXACT_SAMPLE_COUNT";
    public static final String SPEED_METHOD_MODAL = "HOURLY_MODAL_ESTIMATE";
    public static final String SPEED_METHOD_MIXED = "MIXED";

    public static final List<String> DAY_LABELS = List.of("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN");

    private OperationalAnalyticsEngine() {
    }

    public record SiteSummary(
            long totalOccupancies,
            long gammaAlarms,
            long neutronAlarms,
            long gammaNeutronAlarms,
            long totalAlarms,
            double alarmRatePct,
            double gammaAlarmRatePct,
            double neutronAlarmRatePct,
            double rpmUptimePct,
            double cameraUptimePct,
            long rpmDisconnects,
            long cameraDisconnects,
            long observedLaneHours,
            long speedSamplesValid,
            long speedArtifactsExcludedGt100,
            long speedMissingOrZero,
            long speedAbove8KphCount,
            double speedAbove8KphPct,
            String speedComplianceMethod,
            Integer modalSpeedKph
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("totalOccupancies", totalOccupancies);
            m.put("gammaAlarms", gammaAlarms);
            m.put("neutronAlarms", neutronAlarms);
            m.put("gammaNeutronAlarms", gammaNeutronAlarms);
            m.put("totalAlarms", totalAlarms);
            m.put("alarmRatePct", alarmRatePct);
            m.put("gammaAlarmRatePct", gammaAlarmRatePct);
            m.put("neutronAlarmRatePct", neutronAlarmRatePct);
            m.put("rpmUptimePct", rpmUptimePct);
            m.put("cameraUptimePct", cameraUptimePct);
            m.put("rpmDisconnects", rpmDisconnects);
            m.put("cameraDisconnects", cameraDisconnects);
            m.put("observedLaneHours", observedLaneHours);
            m.put("speedSamplesValid", speedSamplesValid);
            m.put("speedArtifactsExcludedGt100", speedArtifactsExcludedGt100);
            m.put("speedMissingOrZero", speedMissingOrZero);
            m.put("speedAbove8KphCount", speedAbove8KphCount);
            m.put("speedAbove8KphPct", speedAbove8KphPct);
            m.put("speedComplianceMethod", speedComplianceMethod);
            m.put("modalSpeedKph", modalSpeedKph);
            return m;
        }
    }

    public record SeriesBucket(
            String bucketKey,
            String bucketStartUtc,
            long occupancies,
            long gammaAlarms,
            long neutronAlarms,
            long gammaNeutronAlarms,
            long totalAlarms,
            double alarmRatePct,
            double rpmUptimePct,
            double cameraUptimePct,
            double speedAbove8KphPct,
            Integer modalSpeedKph
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("bucketKey", bucketKey);
            m.put("bucketStartUtc", bucketStartUtc);
            m.put("occupancies", occupancies);
            m.put("gammaAlarms", gammaAlarms);
            m.put("neutronAlarms", neutronAlarms);
            m.put("gammaNeutronAlarms", gammaNeutronAlarms);
            m.put("totalAlarms", totalAlarms);
            m.put("alarmRatePct", alarmRatePct);
            m.put("rpmUptimePct", rpmUptimePct);
            m.put("cameraUptimePct", cameraUptimePct);
            m.put("speedAbove8KphPct", speedAbove8KphPct);
            m.put("modalSpeedKph", modalSpeedKph);
            return m;
        }
    }

    public record ShiftHeatmap(
            String timezone,
            List<String> days,
            long[][] occupanciesByDayHour,
            long[][] alarmsByDayHour,
            String peakDay,
            Integer peakHour,
            long peakHourOccupancies
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("timezone", timezone);
            m.put("days", days);
            m.put("occupanciesByDayHour", toMatrixList(occupanciesByDayHour));
            m.put("alarmsByDayHour", toMatrixList(alarmsByDayHour));
            m.put("peakDay", peakDay);
            m.put("peakHour", peakHour);
            m.put("peakHourOccupancies", peakHourOccupancies);
            return m;
        }

        private static List<List<Long>> toMatrixList(long[][] grid) {
            List<List<Long>> rows = new ArrayList<>(7);
            for (int d = 0; d < 7; d++) {
                List<Long> row = new ArrayList<>(24);
                for (int h = 0; h < 24; h++) {
                    row.add(grid != null && d < grid.length && h < grid[d].length ? grid[d][h] : 0L);
                }
                rows.add(row);
            }
            return rows;
        }
    }

    public record SpeedBin(int speedKph, long sampleCount) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("speedKph", speedKph);
            m.put("sampleCount", sampleCount);
            return m;
        }
    }

    public record LaneSlaRow(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            long observedHours,
            long occupancies,
            long gammaAlarms,
            long neutronAlarms,
            long gammaNeutronAlarms,
            double alarmRatePct,
            double rpmUptimePct,
            double cameraUptimePct,
            long rpmOfflineSeconds,
            long cameraOfflineSeconds,
            long rpmDisconnects,
            long cameraDisconnects,
            long speedSamplesValid,
            double speedAbove8KphPct,
            long speedArtifactsExcludedGt100,
            Integer modalSpeedKph
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("laneUid", laneUid);
            m.put("laneLabel", laneLabel);
            m.put("equipmentFamily", equipmentFamily);
            m.put("observedHours", observedHours);
            m.put("occupancies", occupancies);
            m.put("gammaAlarms", gammaAlarms);
            m.put("neutronAlarms", neutronAlarms);
            m.put("gammaNeutronAlarms", gammaNeutronAlarms);
            m.put("alarmRatePct", alarmRatePct);
            m.put("rpmUptimePct", rpmUptimePct);
            m.put("cameraUptimePct", cameraUptimePct);
            m.put("rpmOfflineSeconds", rpmOfflineSeconds);
            m.put("cameraOfflineSeconds", cameraOfflineSeconds);
            m.put("rpmDisconnects", rpmDisconnects);
            m.put("cameraDisconnects", cameraDisconnects);
            m.put("speedSamplesValid", speedSamplesValid);
            m.put("speedAbove8KphPct", speedAbove8KphPct);
            m.put("speedArtifactsExcludedGt100", speedArtifactsExcludedGt100);
            m.put("modalSpeedKph", modalSpeedKph);
            return m;
        }
    }

    public record OperationalAnalyticsSnapshot(
            int schemaVersion,
            Instant generatedAt,
            Instant windowStartUtc,
            Instant windowEndUtc,
            int windowDays,
            String granularity,
            int monthsCovered,
            int laneCount,
            SiteSummary siteSummary,
            List<SeriesBucket> series,
            ShiftHeatmap shiftHeatmap,
            List<SpeedBin> speedDistribution,
            List<LaneSlaRow> lanes,
            BackfillStatus backfill
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("schemaVersion", schemaVersion);
            m.put("generatedAt", generatedAt.toString());
            m.put("windowStartUtc", windowStartUtc.toString());
            m.put("windowEndUtc", windowEndUtc.toString());
            m.put("windowDays", windowDays);
            m.put("granularity", granularity);
            m.put("monthsCovered", monthsCovered);
            m.put("laneCount", laneCount);
            m.put("siteSummary", siteSummary.toMap());
            List<Map<String, Object>> seriesMaps = new ArrayList<>(series.size());
            for (SeriesBucket b : series) {
                seriesMaps.add(b.toMap());
            }
            m.put("series", seriesMaps);
            m.put("shiftHeatmap", shiftHeatmap.toMap());
            List<Map<String, Object>> speedMaps = new ArrayList<>(speedDistribution.size());
            for (SpeedBin sb : speedDistribution) {
                speedMaps.add(sb.toMap());
            }
            m.put("speedDistribution", speedMaps);
            List<Map<String, Object>> laneMaps = new ArrayList<>(lanes.size());
            for (LaneSlaRow row : lanes) {
                laneMaps.add(row.toMap());
            }
            m.put("lanes", laneMaps);
            m.put("backfill", (backfill != null ? backfill : new BackfillStatus()).toMap());
            return m;
        }
    }

    private static final class AggregateAcc {
        String laneUid;
        String laneLabel;
        String equipmentFamily = "GENERIC_RPM";

        long observedHours;
        long occupancies;
        long gammaAlarms;
        long neutronAlarms;
        long gammaNeutronAlarms;
        long rpmOfflineSeconds;
        long cameraOfflineSeconds;
        long rpmDisconnects;
        long cameraDisconnects;
        long speedSamplesValid;
        long speedArtifactsExcludedGt100;
        long speedMissingOrZero;
        long speedAbove8Exact;
        long speedLegacyFallbackAbove8;
        long speedModalAbove8All;
        long speedExactBuckets;
        long speedLegacyFallbackBuckets;
        final long[] speedHistogram = new long[101]; // 1..100 kph

        void addHour(LaneHourRollup r) {
            if (r == null) {
                return;
            }
            if (r.laneUid != null && !r.laneUid.isBlank()) {
                this.laneUid = r.laneUid;
            }
            if (r.laneLabel != null && !r.laneLabel.isBlank()) {
                String trimmed = r.laneLabel.trim();
                if (!BuiltInRuleHelpers.isUrnLabel(trimmed)
                        || this.laneLabel == null || this.laneLabel.isBlank()
                        || BuiltInRuleHelpers.isUrnLabel(this.laneLabel)) {
                    this.laneLabel = trimmed;
                }
            }
            if (r.equipmentFamily != null && !r.equipmentFamily.isBlank()) {
                this.equipmentFamily = r.equipmentFamily.trim();
            }

            observedHours++;
            occupancies += Math.max(0, r.occupancyCount);

            int[] decomposed = decomposeAlarms(r);
            gammaAlarms += decomposed[0];
            neutronAlarms += decomposed[1];
            gammaNeutronAlarms += decomposed[2];

            rpmOfflineSeconds += Math.max(0, Math.min(3600, r.rpmOfflineSeconds));
            cameraOfflineSeconds += Math.max(0, Math.min(3600, r.cameraOfflineSeconds));
            rpmDisconnects += Math.max(0, r.rpmDisconnectCount);
            cameraDisconnects += Math.max(0, r.cameraDisconnectCount);

            int validSamples = Math.max(0, r.speedSampleCount);
            speedSamplesValid += validSamples;
            speedArtifactsExcludedGt100 += Math.max(0, r.speedArtifactGt100Count);
            speedMissingOrZero += Math.max(0, r.speedMissingOrZero);

            boolean modalValid = r.speedModeKph != null
                    && Double.isFinite(r.speedModeKph)
                    && r.speedModeKph > 0.0
                    && r.speedModeKph <= 100.0;
            boolean modalAbove8 = modalValid && r.speedModeKph > 8.0;
            if (modalValid && validSamples > 0) {
                int bin = Math.max(1, Math.min(100, (int) Math.round(r.speedModeKph)));
                speedHistogram[bin] += validSamples;
            }
            if (modalAbove8 && validSamples > 0) {
                speedModalAbove8All += validSamples;
            }
            if (validSamples > 0) {
                int exactAbove8 = Math.max(0, Math.min(validSamples, r.speedAbove8KphCount));
                if (exactAbove8 > 0) {
                    speedAbove8Exact += exactAbove8;
                    speedExactBuckets++;
                } else if (modalAbove8) {
                    speedLegacyFallbackAbove8 += validSamples;
                    speedLegacyFallbackBuckets++;
                }
            }
        }

        void addMonthSummary(LaneMonthOperationalSummary s) {
            if (s == null) {
                return;
            }
            if (s.laneUid() != null && !s.laneUid().isBlank()) {
                this.laneUid = s.laneUid();
            }
            if (s.laneLabel() != null && !s.laneLabel().isBlank()) {
                String trimmed = s.laneLabel().trim();
                if (!BuiltInRuleHelpers.isUrnLabel(trimmed)
                        || this.laneLabel == null || this.laneLabel.isBlank()
                        || BuiltInRuleHelpers.isUrnLabel(this.laneLabel)) {
                    this.laneLabel = trimmed;
                }
            }
            if (s.equipmentFamily() != null && !s.equipmentFamily().isBlank()) {
                this.equipmentFamily = s.equipmentFamily().trim();
            }

            observedHours += Math.max(0, s.hourCount());
            occupancies += Math.max(0, s.occupancyCount());
            gammaAlarms += Math.max(0, s.gammaAlarmCount());
            neutronAlarms += Math.max(0, s.neutronAlarmCount());
            gammaNeutronAlarms += Math.max(0, s.gammaAndNeutronAlarmCount());
            rpmOfflineSeconds += Math.max(0L, s.rpmOfflineSeconds());
            cameraOfflineSeconds += Math.max(0L, s.cameraOfflineSeconds());
            rpmDisconnects += Math.max(0, s.rpmDisconnectCount());
            cameraDisconnects += Math.max(0, s.cameraDisconnectCount());

            speedSamplesValid += Math.max(0, s.speedSampleCount());
            speedArtifactsExcludedGt100 += Math.max(0, s.speedArtifactGt100Count());
            speedMissingOrZero += Math.max(0, s.speedMissingOrZero());
            speedAbove8Exact += Math.max(0, s.speedAbove8KphCount());
            speedModalAbove8All += Math.max(0, s.speedModalAbove8KphSampleCount());

            int legacyCount = Math.max(0, s.speedLegacyFallbackAbove8KphCount());
            int exactBuckets = Math.max(0, s.speedExactBucketCount());
            int legacyBuckets = Math.max(0, s.speedLegacyFallbackBucketCount());
            // Support externally-constructed summaries where only speedModalAbove8KphSampleCount was set
            if (legacyCount == 0 && legacyBuckets == 0
                    && s.speedAbove8KphCount() == 0 && s.speedModalAbove8KphSampleCount() > 0) {
                legacyCount = s.speedModalAbove8KphSampleCount();
                legacyBuckets = Math.max(1, s.hourCount());
            }
            speedLegacyFallbackAbove8 += legacyCount;
            speedExactBuckets += exactBuckets;
            speedLegacyFallbackBuckets += legacyBuckets;

            if (s.speedModeHistogram() != null) {
                for (Map.Entry<Integer, Integer> e : s.speedModeHistogram().entrySet()) {
                    Integer kph = e.getKey();
                    Integer cnt = e.getValue();
                    if (kph != null && cnt != null && kph >= 1 && kph <= 100 && cnt > 0) {
                        speedHistogram[kph] += cnt;
                    }
                }
            }
        }

        long totalAlarms() {
            return gammaAlarms + neutronAlarms + gammaNeutronAlarms;
        }

        long effectiveSpeedAbove8Count() {
            return Math.min(speedSamplesValid, speedAbove8Exact + speedLegacyFallbackAbove8);
        }

        String speedComplianceMethod() {
            boolean hasLegacy = speedLegacyFallbackBuckets > 0L || speedLegacyFallbackAbove8 > 0L;
            boolean hasExact = speedExactBuckets > 0L || speedAbove8Exact > 0L;
            if (!hasLegacy) {
                return SPEED_METHOD_EXACT;
            }
            if (hasExact) {
                return SPEED_METHOD_MIXED;
            }
            return SPEED_METHOD_MODAL;
        }

        double speedAbove8Pct() {
            if (speedSamplesValid <= 0L) {
                return 0.0;
            }
            return SubsystemHealthModels.round2((100.0 * effectiveSpeedAbove8Count()) / (double) speedSamplesValid);
        }

        double alarmRatePct() {
            if (occupancies <= 0L) {
                return 0.0;
            }
            return SubsystemHealthModels.round3((100.0 * totalAlarms()) / (double) occupancies);
        }

        double gammaAlarmRatePct() {
            if (occupancies <= 0L) {
                return 0.0;
            }
            return SubsystemHealthModels.round3((100.0 * (gammaAlarms + gammaNeutronAlarms)) / (double) occupancies);
        }

        double neutronAlarmRatePct() {
            if (occupancies <= 0L) {
                return 0.0;
            }
            return SubsystemHealthModels.round3((100.0 * (neutronAlarms + gammaNeutronAlarms)) / (double) occupancies);
        }

        double rpmUptimePct() {
            return computeUptimePct(observedHours, rpmOfflineSeconds);
        }

        double cameraUptimePct() {
            return computeUptimePct(observedHours, cameraOfflineSeconds);
        }

        Integer modalSpeedKph() {
            int bestBin = -1;
            long bestCount = 0L;
            for (int kph = 1; kph <= 100; kph++) {
                if (speedHistogram[kph] > bestCount) {
                    bestCount = speedHistogram[kph];
                    bestBin = kph;
                }
            }
            return bestBin > 0 ? bestBin : null;
        }
    }

    /**
     * Mutable scratch container holding only the operational fields needed to build a
     * {@link LaneMonthOperationalSummary} during single-pass streaming shard reads, avoiding
     * full {@link LaneHourRollup} deserialization and per-row heap allocation.
     */
    static final class OperationalHourSample {
        long bucketHourEpochSec;
        String laneUid;
        String laneLabel;
        String equipmentFamily;
        int occupancyCount;
        int gammaAlarmCount;
        int neutronAlarmCount;
        int gammaAndNeutronAlarmCount;
        int ghostOccupancyLt1s;
        int gammaHighCount;
        int gammaLowCount;
        int neutronHighCount;
        int tamperTransitionCount;
        int rpmOfflineSeconds;
        int cameraOfflineSeconds;
        int rpmDisconnectCount;
        int cameraDisconnectCount;
        int speedSampleCount;
        int speedMissingOrZero;
        int speedArtifactGt100Count;
        int speedAbove8KphCount;
        double speedModeKph;
        boolean hasSpeedModeKph;

        void reset() {
            bucketHourEpochSec = 0L;
            laneUid = null;
            laneLabel = null;
            equipmentFamily = null;
            occupancyCount = 0;
            gammaAlarmCount = 0;
            neutronAlarmCount = 0;
            gammaAndNeutronAlarmCount = 0;
            ghostOccupancyLt1s = 0;
            gammaHighCount = 0;
            gammaLowCount = 0;
            neutronHighCount = 0;
            tamperTransitionCount = 0;
            rpmOfflineSeconds = 0;
            cameraOfflineSeconds = 0;
            rpmDisconnectCount = 0;
            cameraDisconnectCount = 0;
            speedSampleCount = 0;
            speedMissingOrZero = 0;
            speedArtifactGt100Count = 0;
            speedAbove8KphCount = 0;
            speedModeKph = 0.0;
            hasSpeedModeKph = false;
        }

        OperationalHourSample copy() {
            OperationalHourSample c = new OperationalHourSample();
            c.bucketHourEpochSec = this.bucketHourEpochSec;
            c.laneUid = this.laneUid;
            c.laneLabel = this.laneLabel;
            c.equipmentFamily = this.equipmentFamily;
            c.occupancyCount = this.occupancyCount;
            c.gammaAlarmCount = this.gammaAlarmCount;
            c.neutronAlarmCount = this.neutronAlarmCount;
            c.gammaAndNeutronAlarmCount = this.gammaAndNeutronAlarmCount;
            c.ghostOccupancyLt1s = this.ghostOccupancyLt1s;
            c.gammaHighCount = this.gammaHighCount;
            c.gammaLowCount = this.gammaLowCount;
            c.neutronHighCount = this.neutronHighCount;
            c.tamperTransitionCount = this.tamperTransitionCount;
            c.rpmOfflineSeconds = this.rpmOfflineSeconds;
            c.cameraOfflineSeconds = this.cameraOfflineSeconds;
            c.rpmDisconnectCount = this.rpmDisconnectCount;
            c.cameraDisconnectCount = this.cameraDisconnectCount;
            c.speedSampleCount = this.speedSampleCount;
            c.speedMissingOrZero = this.speedMissingOrZero;
            c.speedArtifactGt100Count = this.speedArtifactGt100Count;
            c.speedAbove8KphCount = this.speedAbove8KphCount;
            c.speedModeKph = this.speedModeKph;
            c.hasSpeedModeKph = this.hasSpeedModeKph;
            return c;
        }
    }

    /**
     * Streaming per-lane monthly operational accumulator ({@code O(1)} heap per lane) shared by both
     * {@link #summarizeLaneMonth(String, Map)} and {@link SubsystemHealthStore}'s streaming
     * {@code JsonReader} closed-month shard summarizer.
     */
    static final class LaneMonthOperationalAccumulator {
        final String monthKey;
        final String laneUid;
        final long monthStartEpochSec;

        String laneLabel;
        boolean hasLabel;
        long latestLabelEpochSec;
        String equipmentFamily = "GENERIC_RPM";
        boolean hasFamily;
        long latestFamilyEpochSec;

        int hourCount;
        int occupancyCount;
        int gammaAlarmCount;
        int neutronAlarmCount;
        int gammaAndNeutronAlarmCount;
        int ghostOccupancyLt1s;
        int gammaHighCount;
        int gammaLowCount;
        int neutronHighCount;
        int tamperTransitionCount;
        long rpmOfflineSeconds;
        long cameraOfflineSeconds;
        int rpmDisconnectCount;
        int cameraDisconnectCount;
        int speedSampleCount;
        int speedMissingOrZero;
        int speedArtifactGt100Count;
        int speedAbove8KphCount;
        int speedModalAbove8KphSampleCount;
        int speedLegacyFallbackAbove8KphCount;
        int speedExactBucketCount;
        int speedLegacyFallbackBucketCount;
        final int[] speedHist = new int[101];
        final int[] dowHourOcc = new int[168];
        final int[] dowHourAlarms = new int[168];

        // 768-bit mask covers all <= 744 hours in any UTC calendar month in O(1) without boxing
        private final long[] seenHourBits = new long[12];
        private Set<Long> seenOutOfRangeHours;

        LaneMonthOperationalAccumulator(String monthKey, String laneUid, long monthStartEpochSec) {
            this.monthKey = monthKey;
            this.laneUid = laneUid;
            this.laneLabel = laneUid;
            this.monthStartEpochSec = monthStartEpochSec;
        }

        /**
         * Marks {@code bucketHourEpochSec} as observed for this lane; returns {@code false} if a
         * duplicate hour was already seen in the same shard.
         */
        boolean markHourSeen(long bucketHourEpochSec) {
            if (monthStartEpochSec != Long.MIN_VALUE) {
                long delta = bucketHourEpochSec - monthStartEpochSec;
                if (delta >= 0L && (delta % 3600L) == 0L) {
                    long hourIdxLong = delta / 3600L;
                    if (hourIdxLong < 768L) {
                        int idx = (int) hourIdxLong;
                        int word = idx >>> 6;
                        long mask = 1L << (idx & 63);
                        if ((seenHourBits[word] & mask) != 0L) {
                            return false;
                        }
                        seenHourBits[word] |= mask;
                        return true;
                    }
                }
            }
            if (seenOutOfRangeHours == null) {
                seenOutOfRangeHours = new HashSet<>();
            }
            return seenOutOfRangeHours.add(bucketHourEpochSec);
        }

        void addSample(OperationalHourSample s) {
            if (s == null) {
                return;
            }
            addFields(
                    s.bucketHourEpochSec,
                    s.laneLabel,
                    s.equipmentFamily,
                    s.occupancyCount,
                    s.gammaAlarmCount,
                    s.neutronAlarmCount,
                    s.gammaAndNeutronAlarmCount,
                    s.ghostOccupancyLt1s,
                    s.gammaHighCount,
                    s.gammaLowCount,
                    s.neutronHighCount,
                    s.tamperTransitionCount,
                    s.rpmOfflineSeconds,
                    s.cameraOfflineSeconds,
                    s.rpmDisconnectCount,
                    s.cameraDisconnectCount,
                    s.speedSampleCount,
                    s.speedMissingOrZero,
                    s.speedArtifactGt100Count,
                    s.speedAbove8KphCount,
                    s.hasSpeedModeKph,
                    s.speedModeKph
            );
        }

        void addRollup(LaneHourRollup r) {
            if (r == null) {
                return;
            }
            addFields(
                    r.bucketHourEpochSec,
                    r.laneLabel,
                    r.equipmentFamily,
                    r.occupancyCount,
                    r.gammaAlarmCount,
                    r.neutronAlarmCount,
                    r.gammaAndNeutronAlarmCount,
                    r.ghostOccupancyLt1s,
                    r.gammaHighCount,
                    r.gammaLowCount,
                    r.neutronHighCount,
                    r.tamperTransitionCount,
                    r.rpmOfflineSeconds,
                    r.cameraOfflineSeconds,
                    r.rpmDisconnectCount,
                    r.cameraDisconnectCount,
                    r.speedSampleCount,
                    r.speedMissingOrZero,
                    r.speedArtifactGt100Count,
                    r.speedAbove8KphCount,
                    r.speedModeKph != null,
                    r.speedModeKph != null ? r.speedModeKph : 0.0
            );
        }

        private void addFields(
                long bucketHourEpochSec,
                String rowLaneLabel,
                String rowEquipmentFamily,
                int rowOccupancyCount,
                int rowGammaAlarmCount,
                int rowNeutronAlarmCount,
                int rowGammaAndNeutronAlarmCount,
                int rowGhostOccupancyLt1s,
                int rowGammaHighCount,
                int rowGammaLowCount,
                int rowNeutronHighCount,
                int rowTamperTransitionCount,
                int rowRpmOfflineSeconds,
                int rowCameraOfflineSeconds,
                int rowRpmDisconnectCount,
                int rowCameraDisconnectCount,
                int rowSpeedSampleCount,
                int rowSpeedMissingOrZero,
                int rowSpeedArtifactGt100Count,
                int rowSpeedAbove8KphCount,
                boolean hasSpeedModeKph,
                double rowSpeedModeKph
        ) {
            if (rowLaneLabel != null && !rowLaneLabel.isBlank()) {
                String trimmed = rowLaneLabel.trim();
                boolean incomingNonUrn = !BuiltInRuleHelpers.isUrnLabel(trimmed);
                boolean existingNonUrn = hasLabel && !BuiltInRuleHelpers.isUrnLabel(laneLabel);
                if (!hasLabel
                        || (incomingNonUrn && (!existingNonUrn || bucketHourEpochSec >= latestLabelEpochSec))
                        || (!existingNonUrn && bucketHourEpochSec >= latestLabelEpochSec)) {
                    laneLabel = trimmed;
                    latestLabelEpochSec = bucketHourEpochSec;
                    hasLabel = true;
                }
            }
            if (rowEquipmentFamily != null && !rowEquipmentFamily.isBlank()
                    && (!hasFamily || bucketHourEpochSec >= latestFamilyEpochSec)) {
                equipmentFamily = rowEquipmentFamily.trim();
                latestFamilyEpochSec = bucketHourEpochSec;
                hasFamily = true;
            }

            hourCount++;
            int occ = Math.max(0, rowOccupancyCount);
            occupancyCount += occ;

            int rawG = Math.max(0, rowGammaAlarmCount);
            int rawN = Math.max(0, rowNeutronAlarmCount);
            int rawGN = Math.max(0, rowGammaAndNeutronAlarmCount);
            int exclG;
            int exclN;
            if (rawGN > 0 && rawG >= rawGN && rawN >= rawGN) {
                exclG = rawG - rawGN;
                exclN = rawN - rawGN;
            } else {
                exclG = rawG;
                exclN = rawN;
            }
            gammaAlarmCount += exclG;
            neutronAlarmCount += exclN;
            gammaAndNeutronAlarmCount += rawGN;
            int hourTotalAlarms = exclG + exclN + rawGN;

            ghostOccupancyLt1s += Math.max(0, rowGhostOccupancyLt1s);
            gammaHighCount += Math.max(0, rowGammaHighCount);
            gammaLowCount += Math.max(0, rowGammaLowCount);
            neutronHighCount += Math.max(0, rowNeutronHighCount);
            tamperTransitionCount += Math.max(0, rowTamperTransitionCount);

            rpmOfflineSeconds += Math.max(0, Math.min(3600, rowRpmOfflineSeconds));
            cameraOfflineSeconds += Math.max(0, Math.min(3600, rowCameraOfflineSeconds));
            rpmDisconnectCount += Math.max(0, rowRpmDisconnectCount);
            cameraDisconnectCount += Math.max(0, rowCameraDisconnectCount);

            int validSpeeds = Math.max(0, rowSpeedSampleCount);
            speedSampleCount += validSpeeds;
            speedMissingOrZero += Math.max(0, rowSpeedMissingOrZero);
            speedArtifactGt100Count += Math.max(0, rowSpeedArtifactGt100Count);

            boolean modalValid = hasSpeedModeKph
                    && Double.isFinite(rowSpeedModeKph)
                    && rowSpeedModeKph > 0.0
                    && rowSpeedModeKph <= 100.0;
            boolean modalAbove8 = modalValid && rowSpeedModeKph > 8.0;
            if (modalValid && validSpeeds > 0) {
                int bin = Math.max(1, Math.min(100, (int) Math.round(rowSpeedModeKph)));
                speedHist[bin] += validSpeeds;
            }
            if (modalAbove8 && validSpeeds > 0) {
                speedModalAbove8KphSampleCount += validSpeeds;
            }
            if (validSpeeds > 0) {
                int exactAbove8 = Math.max(0, Math.min(validSpeeds, rowSpeedAbove8KphCount));
                if (exactAbove8 > 0) {
                    speedAbove8KphCount += exactAbove8;
                    speedExactBucketCount++;
                } else if (modalAbove8) {
                    speedLegacyFallbackAbove8KphCount += validSpeeds;
                    speedLegacyFallbackBucketCount++;
                }
            }

            int dowHourIdx = utcDowHourIndex(bucketHourEpochSec);
            dowHourOcc[dowHourIdx] += occ;
            dowHourAlarms[dowHourIdx] += hourTotalAlarms;
        }

        LaneMonthOperationalSummary toSummary() {
            Map<Integer, Integer> sparseHist = new LinkedHashMap<>();
            for (int kph = 1; kph <= 100; kph++) {
                if (speedHist[kph] > 0) {
                    sparseHist.put(kph, speedHist[kph]);
                }
            }
            return new LaneMonthOperationalSummary(
                    monthKey,
                    laneUid,
                    laneLabel,
                    equipmentFamily,
                    hourCount,
                    occupancyCount,
                    gammaAlarmCount,
                    neutronAlarmCount,
                    gammaAndNeutronAlarmCount,
                    ghostOccupancyLt1s,
                    gammaHighCount,
                    gammaLowCount,
                    neutronHighCount,
                    tamperTransitionCount,
                    rpmOfflineSeconds,
                    cameraOfflineSeconds,
                    rpmDisconnectCount,
                    cameraDisconnectCount,
                    speedSampleCount,
                    speedMissingOrZero,
                    speedArtifactGt100Count,
                    speedAbove8KphCount,
                    speedModalAbove8KphSampleCount,
                    speedLegacyFallbackAbove8KphCount,
                    speedExactBucketCount,
                    speedLegacyFallbackBucketCount,
                    sparseHist,
                    dowHourOcc,
                    dowHourAlarms
            );
        }
    }

    static long parseMonthStartEpochSec(String monthKey) {
        if (monthKey == null || monthKey.length() != 7) {
            return Long.MIN_VALUE;
        }
        try {
            return YearMonth.parse(monthKey).atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
        } catch (Exception ignored) {
            return Long.MIN_VALUE;
        }
    }

    /**
     * Summarizes a single UTC calendar month of lane hourly rollups into compact immutable
     * {@link LaneMonthOperationalSummary} entries (one per lane), suitable for caching in
     * {@code operational-analytics-cache.v1.json.gz}.
     */
    public static Map<String, LaneMonthOperationalSummary> summarizeLaneMonth(
            String monthKey,
            Map<String, List<LaneHourRollup>> rollupsByLane
    ) {
        if (monthKey == null || rollupsByLane == null || rollupsByLane.isEmpty()) {
            return Map.of();
        }
        long monthStartEpochSec = parseMonthStartEpochSec(monthKey);
        Map<String, LaneMonthOperationalSummary> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<LaneHourRollup>> entry : rollupsByLane.entrySet()) {
            String laneUid = entry.getKey();
            List<LaneHourRollup> rawList = entry.getValue();
            if (laneUid == null || laneUid.isBlank() || rawList == null || rawList.isEmpty()) {
                continue;
            }
            // Deduplicate by bucketHourEpochSec (last-write-wins, iterated in ascending UTC hour order)
            TreeMap<Long, LaneHourRollup> byHour = new TreeMap<>();
            for (LaneHourRollup r : rawList) {
                if (r != null) {
                    byHour.put(r.bucketHourEpochSec, r);
                }
            }
            if (byHour.isEmpty()) {
                continue;
            }
            LaneMonthOperationalAccumulator acc =
                    new LaneMonthOperationalAccumulator(monthKey, laneUid, monthStartEpochSec);
            for (LaneHourRollup r : byHour.values()) {
                acc.addRollup(r);
            }
            out.put(laneUid, acc.toSummary());
        }
        return Collections.unmodifiableMap(out);
    }

    /**
     * Evaluates operational analytics across {@code [startUtc, endUtc]} (or trailing {@code windowDays}
     * clamped to {@code 1..3650}) using exclusively bounded hourly rollups (for daily granularity) or
     * cached closed-month operational summaries plus the live current month (for monthly granularity).
     */
    public static OperationalAnalyticsSnapshot evaluate(
            SubsystemHealthStore store,
            Instant startUtc,
            Instant endUtc,
            int windowDaysRaw,
            String granularityRaw,
            Set<String> laneFilter,
            BackfillStatus backfillStatus,
            Instant now
    ) {
        Instant effectiveNow = now != null ? now : Instant.now();
        Instant effectiveEnd = endUtc != null ? endUtc : effectiveNow;
        boolean explicitStart = (startUtc != null);
        int windowDays;
        Instant effectiveStart;
        if (explicitStart) {
            if (startUtc.isAfter(effectiveEnd)) {
                throw new IllegalArgumentException("start must not be after end");
            }
            long rawDays = Math.max(1L, (Duration.between(startUtc, effectiveEnd).getSeconds() + 86_399L) / 86_400L);
            if (rawDays > MAX_WINDOW_DAYS) {
                windowDays = MAX_WINDOW_DAYS;
                effectiveStart = effectiveEnd.minus(Duration.ofDays(MAX_WINDOW_DAYS));
            } else {
                windowDays = (int) rawDays;
                effectiveStart = startUtc;
            }
        } else {
            windowDays = clampWindowDays(windowDaysRaw);
            effectiveStart = effectiveEnd.minus(Duration.ofDays(windowDays));
        }

        String effectiveGranularity = resolveGranularity(granularityRaw, windowDays);
        Set<String> normalizedFilter = normalizeLaneFilter(laneFilter);

        if (GRANULARITY_MONTHLY.equals(effectiveGranularity)) {
            return evaluateMonthly(store, effectiveStart, effectiveEnd, windowDays,
                    explicitStart, normalizedFilter, backfillStatus, effectiveNow);
        }
        return evaluateDaily(store, effectiveStart, effectiveEnd, windowDays,
                explicitStart, normalizedFilter, backfillStatus, effectiveNow);
    }

    /**
     * Computes the inclusive end epoch second for an explicit UTC window, treating an exact
     * top-of-hour / UTC-midnight boundary (e.g. {@code 2026-01-01T00:00:00Z}) as exclusive
     * {@code [startUtc, endUtc)} when {@code endUtc > startUtc} so calendar boundaries do not
     * pull in the following month or hour.
     */
    static long resolveExplicitInclusiveEndSec(Instant startUtc, Instant endUtc) {
        if (endUtc == null) {
            return 0L;
        }
        long endSec = endUtc.getEpochSecond();
        if (startUtc != null && endUtc.isAfter(startUtc)
                && endUtc.getNano() == 0
                && (endSec % 3600L) == 0L) {
            return Math.max(startUtc.getEpochSecond(), endSec - 1L);
        }
        return endSec;
    }

    /**
     * Counts the number of UTC calendar months spanned by {@code [startUtc, endUtc)} using the
     * same exact-midnight exclusive end semantics as {@link #evaluate}.
     */
    public static int countRequestedUtcMonths(Instant startUtc, Instant endUtc) {
        if (startUtc == null || endUtc == null || startUtc.isAfter(endUtc)) {
            return 0;
        }
        long startSec = startUtc.getEpochSecond();
        long endInclSec = resolveExplicitInclusiveEndSec(startUtc, endUtc);
        YearMonth startYm = YearMonth.from(Instant.ofEpochSecond(startSec).atZone(ZoneOffset.UTC));
        YearMonth endYm = YearMonth.from(Instant.ofEpochSecond(endInclSec).atZone(ZoneOffset.UTC));
        long months = ChronoUnit.MONTHS.between(startYm, endYm) + 1L;
        return (int) Math.max(1L, Math.min(Integer.MAX_VALUE, months));
    }

    public static int clampWindowDays(int windowDaysRaw) {
        if (windowDaysRaw <= 0) {
            return DEFAULT_WINDOW_DAYS;
        }
        return Math.max(MIN_WINDOW_DAYS, Math.min(MAX_WINDOW_DAYS, windowDaysRaw));
    }

    public static String resolveGranularity(String granularityRaw, int windowDays) {
        if (granularityRaw == null || granularityRaw.isBlank()
                || GRANULARITY_AUTO.equalsIgnoreCase(granularityRaw.trim())) {
            return windowDays <= AUTO_DAILY_MAX_DAYS ? GRANULARITY_DAILY : GRANULARITY_MONTHLY;
        }
        String norm = granularityRaw.trim().toLowerCase(Locale.ROOT);
        if (GRANULARITY_DAILY.equals(norm) || GRANULARITY_MONTHLY.equals(norm)) {
            return norm;
        }
        throw new IllegalArgumentException("Invalid granularity '" + granularityRaw
                + "' (expected auto, daily, or monthly)");
    }

    private static OperationalAnalyticsSnapshot evaluateMonthly(
            SubsystemHealthStore store,
            Instant startUtc,
            Instant endUtc,
            int windowDays,
            boolean explicitStart,
            Set<String> laneFilter,
            BackfillStatus backfillStatus,
            Instant generatedAt
    ) {
        Map<String, Map<String, LaneMonthOperationalSummary>> byMonth;
        if (!explicitStart) {
            // Sliding dashboard window (startUtc == null): stay 100% on the immutable closed-month
            // summary cache with 0 extra shard disk reads to preserve sub-100ms 10-year SLA.
            YearMonth startYm = YearMonth.from(startUtc.atZone(ZoneOffset.UTC));
            YearMonth endYm = YearMonth.from(endUtc.atZone(ZoneOffset.UTC));
            byMonth = store != null
                    ? store.queryLaneMonthlyOperationalSummaries(startYm, endYm)
                    : Map.of();
        } else {
            long queryStartSec = startUtc.getEpochSecond();
            long queryEndInclusiveSec = resolveExplicitInclusiveEndSec(startUtc, endUtc);
            YearMonth startYm = YearMonth.from(Instant.ofEpochSecond(queryStartSec).atZone(ZoneOffset.UTC));
            YearMonth endYm = YearMonth.from(Instant.ofEpochSecond(queryEndInclusiveSec).atZone(ZoneOffset.UTC));

            long startMonthFirstHourSec = startYm.atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
            long endMonthLastHourSec = endYm.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond() - 3600L;
            boolean trimStartMonth = queryStartSec > startMonthFirstHourSec;
            boolean trimEndMonth = queryEndInclusiveSec < endMonthLastHourSec;

            TreeMap<String, Map<String, LaneMonthOperationalSummary>> assembled = new TreeMap<>();
            if (store != null) {
                if (startYm.equals(endYm)) {
                    if (trimStartMonth || trimEndMonth) {
                        Map<String, List<LaneHourRollup>> edge = store.queryLaneRollups(
                                queryStartSec, queryEndInclusiveSec, null);
                        Map<String, LaneMonthOperationalSummary> summarized =
                                summarizeLaneMonth(startYm.toString(), edge);
                        if (!summarized.isEmpty()) {
                            assembled.put(startYm.toString(), summarized);
                        }
                    } else {
                        assembled.putAll(store.queryLaneMonthlyOperationalSummaries(startYm, endYm));
                    }
                } else {
                    YearMonth fullStartYm = trimStartMonth ? startYm.plusMonths(1) : startYm;
                    YearMonth fullEndYm = trimEndMonth ? endYm.minusMonths(1) : endYm;
                    if (!fullStartYm.isAfter(fullEndYm)) {
                        assembled.putAll(store.queryLaneMonthlyOperationalSummaries(fullStartYm, fullEndYm));
                    }
                    if (trimStartMonth) {
                        long startSliceEndSec = startYm.plusMonths(1).atDay(1)
                                .atStartOfDay(ZoneOffset.UTC).toEpochSecond() - 1L;
                        Map<String, List<LaneHourRollup>> startEdge = store.queryLaneRollups(
                                queryStartSec, startSliceEndSec, null);
                        Map<String, LaneMonthOperationalSummary> summarized =
                                summarizeLaneMonth(startYm.toString(), startEdge);
                        if (!summarized.isEmpty()) {
                            assembled.put(startYm.toString(), summarized);
                        }
                    }
                    if (trimEndMonth) {
                        long endSliceStartSec = endYm.atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
                        Map<String, List<LaneHourRollup>> endEdge = store.queryLaneRollups(
                                endSliceStartSec, queryEndInclusiveSec, null);
                        Map<String, LaneMonthOperationalSummary> summarized =
                                summarizeLaneMonth(endYm.toString(), endEdge);
                        if (!summarized.isEmpty()) {
                            assembled.put(endYm.toString(), summarized);
                        }
                    }
                }
            }
            byMonth = assembled;
        }

        AggregateAcc siteAcc = new AggregateAcc();
        TreeMap<String, AggregateAcc> seriesByMonth = new TreeMap<>();
        Map<String, AggregateAcc> byLane = new LinkedHashMap<>();
        long[][] occGrid = new long[7][24];
        long[][] alarmGrid = new long[7][24];
        Set<String> monthsWithData = new LinkedHashSet<>();

        for (Map.Entry<String, Map<String, LaneMonthOperationalSummary>> monthEntry : byMonth.entrySet()) {
            String monthKey = monthEntry.getKey();
            Map<String, LaneMonthOperationalSummary> laneMap = monthEntry.getValue();
            if (laneMap == null || laneMap.isEmpty()) {
                continue;
            }
            for (LaneMonthOperationalSummary s : laneMap.values()) {
                if (s == null || !matchesLaneFilter(laneFilter, s.laneUid(), s.laneLabel())) {
                    continue;
                }
                monthsWithData.add(monthKey);
                siteAcc.addMonthSummary(s);
                seriesByMonth.computeIfAbsent(monthKey, k -> new AggregateAcc()).addMonthSummary(s);
                byLane.computeIfAbsent(s.laneUid(), k -> new AggregateAcc()).addMonthSummary(s);

                int[] mOcc = s.dowHourOccupancies();
                int[] mAlm = s.dowHourAlarms();
                for (int d = 0; d < 7; d++) {
                    int base = d * 24;
                    for (int h = 0; h < 24; h++) {
                        occGrid[d][h] += Math.max(0, mOcc[base + h]);
                        alarmGrid[d][h] += Math.max(0, mAlm[base + h]);
                    }
                }
            }
        }

        List<SeriesBucket> series = new ArrayList<>(seriesByMonth.size());
        for (Map.Entry<String, AggregateAcc> e : seriesByMonth.entrySet()) {
            String mKey = e.getKey();
            AggregateAcc acc = e.getValue();
            String startIso = mKey + "-01T00:00:00Z";
            series.add(toSeriesBucket(mKey, startIso, acc));
        }

        return finalizeSnapshot(
                generatedAt, startUtc, endUtc, windowDays, GRANULARITY_MONTHLY,
                monthsWithData.size(), siteAcc, series, occGrid, alarmGrid, byLane, backfillStatus
        );
    }

    private static OperationalAnalyticsSnapshot evaluateDaily(
            SubsystemHealthStore store,
            Instant startUtc,
            Instant endUtc,
            int windowDays,
            boolean explicitStart,
            Set<String> laneFilter,
            BackfillStatus backfillStatus,
            Instant generatedAt
    ) {
        long startSec = startUtc.getEpochSecond();
        long endSec = explicitStart
                ? resolveExplicitInclusiveEndSec(startUtc, endUtc)
                : endUtc.getEpochSecond();
        Map<String, List<LaneHourRollup>> allLanes = store != null
                ? store.queryLaneRollups(startSec, endSec, null)
                : Map.of();

        AggregateAcc siteAcc = new AggregateAcc();
        TreeMap<String, AggregateAcc> seriesByDay = new TreeMap<>();
        Map<String, AggregateAcc> byLane = new LinkedHashMap<>();
        long[][] occGrid = new long[7][24];
        long[][] alarmGrid = new long[7][24];
        Set<String> monthsWithData = new LinkedHashSet<>();

        for (Map.Entry<String, List<LaneHourRollup>> entry : allLanes.entrySet()) {
            String laneUid = entry.getKey();
            List<LaneHourRollup> list = entry.getValue();
            if (list == null || list.isEmpty()) {
                continue;
            }
            String latestLabel = BuiltInRuleHelpers.resolveLaneLabel(list, laneUid);
            if (!matchesLaneFilter(laneFilter, laneUid, latestLabel)) {
                continue;
            }
            AggregateAcc laneAcc = byLane.computeIfAbsent(laneUid, k -> new AggregateAcc());
            for (LaneHourRollup r : list) {
                if (r == null || r.bucketHourEpochSec < startSec || r.bucketHourEpochSec > endSec) {
                    continue;
                }
                ZonedDateTime zdt = Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC);
                LocalDate day = zdt.toLocalDate();
                String dayKey = day.toString();
                String monthKey = dayKey.substring(0, 7);
                monthsWithData.add(monthKey);

                siteAcc.addHour(r);
                seriesByDay.computeIfAbsent(dayKey, k -> new AggregateAcc()).addHour(r);
                laneAcc.addHour(r);

                int dIdx = zdt.getDayOfWeek().getValue() - 1;
                int hIdx = zdt.getHour();
                occGrid[dIdx][hIdx] += Math.max(0, r.occupancyCount);
                int[] decomposed = decomposeAlarms(r);
                alarmGrid[dIdx][hIdx] += (decomposed[0] + decomposed[1] + decomposed[2]);
            }
        }

        List<SeriesBucket> series = new ArrayList<>(seriesByDay.size());
        for (Map.Entry<String, AggregateAcc> e : seriesByDay.entrySet()) {
            String dayKey = e.getKey();
            AggregateAcc acc = e.getValue();
            series.add(toSeriesBucket(dayKey, dayKey + "T00:00:00Z", acc));
        }

        return finalizeSnapshot(
                generatedAt, startUtc, endUtc, windowDays, GRANULARITY_DAILY,
                monthsWithData.size(), siteAcc, series, occGrid, alarmGrid, byLane, backfillStatus
        );
    }

    private static OperationalAnalyticsSnapshot finalizeSnapshot(
            Instant generatedAt,
            Instant windowStartUtc,
            Instant windowEndUtc,
            int windowDays,
            String granularity,
            int monthsCovered,
            AggregateAcc siteAcc,
            List<SeriesBucket> series,
            long[][] occGrid,
            long[][] alarmGrid,
            Map<String, AggregateAcc> byLane,
            BackfillStatus backfillStatus
    ) {
        SiteSummary siteSummary = new SiteSummary(
                siteAcc.occupancies,
                siteAcc.gammaAlarms,
                siteAcc.neutronAlarms,
                siteAcc.gammaNeutronAlarms,
                siteAcc.totalAlarms(),
                siteAcc.alarmRatePct(),
                siteAcc.gammaAlarmRatePct(),
                siteAcc.neutronAlarmRatePct(),
                siteAcc.rpmUptimePct(),
                siteAcc.cameraUptimePct(),
                siteAcc.rpmDisconnects,
                siteAcc.cameraDisconnects,
                siteAcc.observedHours,
                siteAcc.speedSamplesValid,
                siteAcc.speedArtifactsExcludedGt100,
                siteAcc.speedMissingOrZero,
                siteAcc.effectiveSpeedAbove8Count(),
                siteAcc.speedAbove8Pct(),
                siteAcc.speedComplianceMethod(),
                siteAcc.modalSpeedKph()
        );

        String peakDay = null;
        Integer peakHour = null;
        long peakOcc = 0L;
        for (int d = 0; d < 7; d++) {
            for (int h = 0; h < 24; h++) {
                if (occGrid[d][h] > peakOcc) {
                    peakOcc = occGrid[d][h];
                    peakDay = DAY_LABELS.get(d);
                    peakHour = h;
                }
            }
        }
        ShiftHeatmap heatmap = new ShiftHeatmap("UTC", DAY_LABELS, occGrid, alarmGrid, peakDay, peakHour, peakOcc);

        List<SpeedBin> speedDist = new ArrayList<>();
        for (int kph = 1; kph <= 100; kph++) {
            if (siteAcc.speedHistogram[kph] > 0L) {
                speedDist.add(new SpeedBin(kph, siteAcc.speedHistogram[kph]));
            }
        }

        List<LaneSlaRow> lanes = new ArrayList<>(byLane.size());
        for (Map.Entry<String, AggregateAcc> e : byLane.entrySet()) {
            String uid = e.getKey();
            AggregateAcc la = e.getValue();
            if (la.observedHours <= 0L) {
                continue;
            }
            String label = BuiltInRuleHelpers.safeLabel(la.laneLabel, uid);
            lanes.add(new LaneSlaRow(
                    uid,
                    label,
                    la.equipmentFamily,
                    la.observedHours,
                    la.occupancies,
                    la.gammaAlarms,
                    la.neutronAlarms,
                    la.gammaNeutronAlarms,
                    la.alarmRatePct(),
                    la.rpmUptimePct(),
                    la.cameraUptimePct(),
                    la.rpmOfflineSeconds,
                    la.cameraOfflineSeconds,
                    la.rpmDisconnects,
                    la.cameraDisconnects,
                    la.speedSamplesValid,
                    la.speedAbove8Pct(),
                    la.speedArtifactsExcludedGt100,
                    la.modalSpeedKph()
            ));
        }
        lanes.sort(Comparator.comparing(LaneSlaRow::laneLabel, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(LaneSlaRow::laneUid));

        return new OperationalAnalyticsSnapshot(
                SCHEMA_VERSION,
                generatedAt,
                windowStartUtc,
                windowEndUtc,
                windowDays,
                granularity,
                monthsCovered,
                lanes.size(),
                siteSummary,
                List.copyOf(series),
                heatmap,
                List.copyOf(speedDist),
                List.copyOf(lanes),
                backfillStatus != null ? backfillStatus.copy() : new BackfillStatus()
        );
    }

    private static SeriesBucket toSeriesBucket(String bucketKey, String bucketStartUtc, AggregateAcc acc) {
        return new SeriesBucket(
                bucketKey,
                bucketStartUtc,
                acc.occupancies,
                acc.gammaAlarms,
                acc.neutronAlarms,
                acc.gammaNeutronAlarms,
                acc.totalAlarms(),
                acc.alarmRatePct(),
                acc.rpmUptimePct(),
                acc.cameraUptimePct(),
                acc.speedAbove8Pct(),
                acc.modalSpeedKph()
        );
    }

    static double computeUptimePct(long observedLaneHours, long offlineSeconds) {
        if (observedLaneHours <= 0L) {
            return 100.0;
        }
        double denom = (double) observedLaneHours * 3600.0;
        double pct = 100.0 * (1.0 - ((double) Math.max(0L, offlineSeconds) / denom));
        double clamped = Math.max(0.0, Math.min(100.0, pct));
        return SubsystemHealthModels.round3(clamped);
    }

    /**
     * Decomposes {@link LaneHourRollup} alarm counts into mutually exclusive
     * {@code [gammaOnly, neutronOnly, gammaAndNeutron]} counts so {@code totalAlarms == gamma + neutron + gammaNeutron}
     * without double-counting dual alarms.
     */
    static int[] decomposeAlarms(LaneHourRollup r) {
        int rawG = Math.max(0, r.gammaAlarmCount);
        int rawN = Math.max(0, r.neutronAlarmCount);
        int rawGN = Math.max(0, r.gammaAndNeutronAlarmCount);
        if (rawGN > 0 && rawG >= rawGN && rawN >= rawGN) {
            return new int[]{rawG - rawGN, rawN - rawGN, rawGN};
        }
        return new int[]{rawG, rawN, rawGN};
    }

    static int utcDowHourIndex(long bucketHourEpochSec) {
        // 1970-01-01T00:00:00Z was Thursday (ISO DayOfWeek=4 -> Mon=0..Sun=6 index 3; 3 * 24 = 72).
        long hoursSinceEpoch = Math.floorDiv(bucketHourEpochSec, 3600L);
        return Math.floorMod(hoursSinceEpoch + 72L, 168);
    }

    private static Set<String> normalizeLaneFilter(Set<String> laneFilter) {
        if (laneFilter == null || laneFilter.isEmpty()) {
            return Set.of();
        }
        Set<String> norm = new LinkedHashSet<>();
        for (String item : laneFilter) {
            if (item != null && !item.isBlank() && !"NONE".equalsIgnoreCase(item.trim())) {
                norm.add(item.trim().toLowerCase(Locale.ROOT));
            }
        }
        return norm;
    }

    private static boolean matchesLaneFilter(Set<String> normalizedFilter, String laneUid, String laneLabel) {
        if (normalizedFilter == null || normalizedFilter.isEmpty()) {
            return true;
        }
        if (laneUid != null && normalizedFilter.contains(laneUid.trim().toLowerCase(Locale.ROOT))) {
            return true;
        }
        if (laneLabel != null && normalizedFilter.contains(laneLabel.trim().toLowerCase(Locale.ROOT))) {
            return true;
        }
        String resolved = BuiltInRuleHelpers.safeLabel(laneLabel, laneUid);
        return !resolved.isEmpty() && normalizedFilter.contains(resolved.toLowerCase(Locale.ROOT));
    }
}
