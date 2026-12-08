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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Built-in Rule #5 ({@code DIAG-GAMMA-HV-SHORT}): Gamma HV Arcing, Ground Short &amp; Repeated
 * Gamma Low (bidirectional spikes, HV arcing Fano &gt;6.0 or &gt;3.0 paired with bidirectional
 * spikes, isolated stuck/dead scaler, or repeated/sustained Gamma Low faults).
 */
public final class GammaHvShortRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofDouble(
                    "highFanoThreshold", 6.0, 2.0, 25.0, "ratio",
                    "Standalone Fano variance-to-mean ratio threshold indicating HV arcing or electronic noise"),
            RuleParameterDescriptor.ofDouble(
                    "pairedFanoThreshold", 3.0, 1.5, 15.0, "ratio",
                    "Fano ratio threshold when paired with bidirectional channel spikes"),
            RuleParameterDescriptor.ofInt(
                    "minBadHours24h", 6, 1, 24, "hours",
                    "Minimum abnormal hours in 24h required to trigger HV short or noise DTC"),
            RuleParameterDescriptor.ofInt(
                    "gammaLow7dThreshold", 5, 1, 50, "faults",
                    "Minimum Gamma Low (GL) faults in 7d triggering maintenance review"),
            RuleParameterDescriptor.ofInt(
                    "gammaLow24hThreshold", 3, 1, 30, "faults",
                    "Minimum Gamma Low (GL) faults in 24h triggering maintenance review")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_GAMMA_HV_SHORT;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Gamma HV Arcing, Ground Short & Repeated Gamma Low";
    }

    @Override
    public String description() {
        return "Detects bidirectional HV spikes, excessive Fano noise, isolated stuck/dead scalers, and repeated Gamma Low (GL) faults.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_GAMMA_HV_SHORT;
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
            String laneLabel = BuiltInRuleHelpers.resolveLaneLabel(series, laneUid);
            String family = BuiltInRuleHelpers.safeFamily(latest.equipmentFamily);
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
                        hasBiExcursion = r.gammaChannelMax[c] > BuiltInRuleHelpers.gammaBidirectionalHighThreshold(mean)
                                && r.gammaChannelMin[c] < BuiltInRuleHelpers.gammaBidirectionalLowThreshold(mean);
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
                        BuiltInRuleHelpers.tailList(faultTimes, 8),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }
}
