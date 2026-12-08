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
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Built-in Rule #2 ({@code DIAG-GAMMA-DIURNAL}): Gamma Diurnal Oscillation.
 */
public final class GammaDiurnalOscillationRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofDouble(
                    "diurnalAmplitudeThresholdPct", 20.0, 5.0, 80.0, "%",
                    "Peak-to-mean diurnal gamma background oscillation percentage triggering maintenance review"),
            RuleParameterDescriptor.ofInt(
                    "minConsecutiveDays", 3, 1, 7, "days",
                    "Minimum consecutive flagged days within 7 days required to trigger"),
            RuleParameterDescriptor.ofInt(
                    "minFlaggedDays", 5, 1, 7, "days",
                    "Minimum non-consecutive flagged days within 7 days required to trigger")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Gamma Diurnal Oscillation";
    }

    @Override
    public String description() {
        return "Flags repeated 24-hour thermal/PMT diurnal gamma background swings exceeding threshold and deviating from site peer diurnal behavior.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_GAMMA_DIURNAL;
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
            String laneLabel = BuiltInRuleHelpers.resolveLaneLabel(series, laneUid);
            String family = BuiltInRuleHelpers.safeFamily(latest.equipmentFamily);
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
                    if (BuiltInRuleHelpers.hasValid4Channels(r.gammaChannelMeans)) {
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
                        BuiltInRuleHelpers.tailList(peakTimestamps, 8),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }
}
