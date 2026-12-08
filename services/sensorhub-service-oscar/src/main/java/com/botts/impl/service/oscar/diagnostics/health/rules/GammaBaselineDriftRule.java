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
import com.botts.impl.service.oscar.diagnostics.health.PeerBaselineNormalizer.PeerBaselineResult;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.SparklineSeries;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.TamperEvent;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Built-in Rule #3 ({@code DIAG-GAMMA-DRIFT}): Gamma Baseline Drift &amp; Multi-Month Aging Ramp
 * (14d two-sided Page-Hinkley step shift + 60-180d peer-normalized slow PMT/HV aging ramp).
 */
public final class GammaBaselineDriftRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofDouble(
                    "shortTermShiftThresholdPct", 15.0, 5.0, 60.0, "%",
                    "Sustained 14-day baseline shift percentage triggering advisory drift"),
            RuleParameterDescriptor.ofDouble(
                    "maintenanceShiftThresholdPct", 25.0, 10.0, 80.0, "%",
                    "Sustained 14-day baseline shift percentage escalating severity to maintenance"),
            RuleParameterDescriptor.ofDouble(
                    "longTermRampThresholdPct", 8.0, 3.0, 40.0, "%",
                    "Sustained 60-180d peer-normalized slow-ramp drift percentage triggering gradual PMT/HV aging advisory"),
            RuleParameterDescriptor.ofInt(
                    "longTermMinCleanDays", 45, 30, 150, "days",
                    "Minimum clean non-rainfall days required before evaluating multi-month slow-ramp drift")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_GAMMA_DRIFT;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Gamma Baseline Drift & Multi-Month Aging Ramp";
    }

    @Override
    public String description() {
        return "Combines 14-day two-sided Page-Hinkley step-shift detection (with post-tamper correlation) and 60-180d peer-normalized slow-ramp PMT/HV aging drift detection.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_GAMMA_DRIFT;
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
            String laneLabel = BuiltInRuleHelpers.resolveLaneLabel(series, laneUid);
            String family = BuiltInRuleHelpers.safeFamily(latest.equipmentFamily);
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
        TreeMap<LocalDate, List<Double>> peerByDay = usePeerNorm ? new TreeMap<>() : null;
        int peerNormSamples = 0;

        for (LaneHourRollup r : series) {
            if (r.bucketHourEpochSec < window180dStart
                    || r.gammaSampleCount <= 0L
                    || r.gammaBgMean <= 0.0
                    || rainHours.contains(r.bucketHourEpochSec)) {
                continue;
            }
            double val = r.gammaBgMean;
            double peerP50 = Double.NaN;
            if (usePeerNorm) {
                PeerBaselineNormalizer.PeerEnvelopePoint pt =
                        peerBaseline.siteEnvelopeByHour().get(r.bucketHourEpochSec);
                if (pt != null && pt.laneCount() >= 2 && pt.p50() > 0.0) {
                    peerP50 = pt.p50();
                    val = r.gammaBgMean / peerP50;
                    peerNormSamples++;
                } else {
                    continue;
                }
            }
            LocalDate d = Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC).toLocalDate();
            normByDay.computeIfAbsent(d, k -> new ArrayList<>()).add(val);
            rawByDay.computeIfAbsent(d, k -> new ArrayList<>()).add(r.gammaBgMean);
            if (peerByDay != null && Double.isFinite(peerP50)) {
                peerByDay.computeIfAbsent(d, k -> new ArrayList<>()).add(peerP50);
            }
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
        List<Double> earlyPeerVals = peerByDay != null ? new ArrayList<>() : List.of();
        List<Double> latePeerVals = peerByDay != null ? new ArrayList<>() : List.of();
        for (Map.Entry<LocalDate, List<Double>> e : normByDay.entrySet()) {
            LocalDate d = e.getKey();
            if (!d.isAfter(earlyEnd)) {
                earlyNormVals.addAll(e.getValue());
                earlyRawVals.addAll(rawByDay.getOrDefault(d, List.of()));
                if (peerByDay != null) {
                    earlyPeerVals.addAll(peerByDay.getOrDefault(d, List.of()));
                }
            }
            if (!d.isBefore(lateStart)) {
                lateNormVals.addAll(e.getValue());
                lateRawVals.addAll(rawByDay.getOrDefault(d, List.of()));
                if (peerByDay != null) {
                    latePeerVals.addAll(peerByDay.getOrDefault(d, List.of()));
                }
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
        boolean isPeerNormalized = usePeerNorm && peerNormSamples > 0
                && !earlyPeerVals.isEmpty() && !latePeerVals.isEmpty();
        double earlyPeerMed = isPeerNormalized ? PeerBaselineNormalizer.median(earlyPeerVals) : Double.NaN;
        double latePeerMed = isPeerNormalized ? PeerBaselineNormalizer.median(latePeerVals) : Double.NaN;
        String observed;
        if (isPeerNormalized) {
            observed = String.format(Locale.US,
                    "Gradual multi-month PMT/HV aging drift: peer-normalized gamma baseline %s by %.1f%% relative to site peer median over %d clean days (lane raw %.1f to %.1f cps vs. peer median %.1f to %.1f cps; %d/3 quartile trend intervals monotonic).",
                    dirWord, absShiftPct, normByDay.size(), earlyRawMed, lateRawMed, earlyPeerMed, latePeerMed, monotonicSteps);
        } else {
            observed = String.format(Locale.US,
                    "Gradual multi-month PMT/HV aging drift: gamma baseline %s by %.1f%% over %d clean days (%.1f to %.1f cps; %d/3 quartile trend intervals monotonic).",
                    dirWord, absShiftPct, normByDay.size(), earlyRawMed, lateRawMed, monotonicSteps);
        }

        List<Double> fortMedList = new ArrayList<>(4);
        for (double v : fortMed) {
            fortMedList.add(SubsystemHealthModels.round3(v));
        }
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("shiftPct", SubsystemHealthModels.round1(signedShiftPct));
        metrics.put("baselineMean", SubsystemHealthModels.round1(earlyRawMed));
        metrics.put("recentMean", SubsystemHealthModels.round1(lateRawMed));
        if (isPeerNormalized) {
            metrics.put("peerBaselineMean", SubsystemHealthModels.round1(earlyPeerMed));
            metrics.put("peerRecentMean", SubsystemHealthModels.round1(latePeerMed));
        }
        metrics.put("postTamper", false);
        metrics.put("longTermSlowRamp", true);
        metrics.put("peerNormalized", isPeerNormalized);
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
}
