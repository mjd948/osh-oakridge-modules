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

import com.botts.impl.service.oscar.diagnostics.health.PeerBaselineNormalizer;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Built-in Rule #1 ({@code DIAG-WEATHER-RAINFALL}): Rainfall Radon Washout Classifier
 * ({@code Rn-222 -> Pb-214}).
 */
public final class WeatherRainfallRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofDouble(
                    "gammaRiseFactor", 1.15, 1.05, 2.0, "ratio",
                    "Concerted all-channel gamma rise ratio above pre-event baseline required to classify rainfall washout"),
            RuleParameterDescriptor.ofDouble(
                    "neutronFlatTolerancePct", 10.0, 2.0, 50.0, "%",
                    "Maximum neutron background deviation (%) permitted while classifying rainfall washout")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_WEATHER_RAINFALL;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Rainfall Radon Washout Classifier";
    }

    @Override
    public String description() {
        return "Detects concerted all-channel gamma background elevation (>=15%) paired with flat neutron counts and a characteristic 2-4h Pb-214 decay tail.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_WEATHER_RAINFALL;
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
                rainSingleLaneLabel = BuiltInRuleHelpers.resolveLaneLabel(series, laneUid);
                rainSingleFamily = BuiltInRuleHelpers.safeFamily(latest.equipmentFamily);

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
        String family = rainAffectedLanes >= 2 ? BuiltInRuleHelpers.dominantPortalFamily(ctx.laneRollupsByUid()) : rainSingleFamily;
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

    public static Set<Long> detectRainfallWashoutHours(List<LaneHourRollup> series) {
        return detectRainfallWashoutHours(series, 1.15, 0.10);
    }

    public static Set<Long> detectRainfallWashoutHours(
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
                if (BuiltInRuleHelpers.hasValid4Channels(prev.gammaChannelMeans)) {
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
                        if (preChCnt > 0 && BuiltInRuleHelpers.hasValid4Channels(next.gammaChannelMeans)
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
        if (preChCnt > 0 && BuiltInRuleHelpers.hasValid4Channels(cur.gammaChannelMeans)) {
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
}
