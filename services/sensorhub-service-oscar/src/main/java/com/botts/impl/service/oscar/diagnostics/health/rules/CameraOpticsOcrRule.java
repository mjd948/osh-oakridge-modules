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
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Built-in Rule #14 ({@code DIAG-CAM-OPTICS-OCR}): Camera RTSP Churn, Nighttime Optics &amp;
 * OCR Confidence.
 */
public final class CameraOpticsOcrRule implements SubsystemAssessmentRule {

    private static final List<String> SUPPORTED_FAMILIES = List.of("CAMERA_RTSP", "*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofInt(
                    "cameraDrops24hThreshold", 6, 2, 100, "drops",
                    "RTSP camera disconnect count in 24h triggering churn alert"),
            RuleParameterDescriptor.ofInt(
                    "cameraOfflineSec24hThreshold", 900, 60, 43200, "s",
                    "Cumulative camera offline seconds in 24h triggering alert"),
            RuleParameterDescriptor.ofDouble(
                    "ocrConfidenceDropRatio", 0.75, 0.30, 0.95, "ratio",
                    "Recent-to-baseline OCR P50 confidence ratio below which optics/OCR degradation is flagged"),
            RuleParameterDescriptor.ofInt(
                    "webrelayErrors24hThreshold", 5, 1, 100, "errors",
                    "WebRelay control or poll error count in 24h")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_CAM_OPTICS_OCR;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Camera RTSP Churn, Nighttime Optics & OCR Confidence";
    }

    @Override
    public String description() {
        return "Detects RTSP disconnect churn, nighttime low-luminance IR degradation, declining OCR P50 confidence, and WebRelay control error bursts.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_CAM_OPTICS_OCR;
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
        long window7dStart = nowSec - (7L * 86_400L);

        int camDrops24hThr = ctx.paramInt(ruleId, "cameraDrops24hThreshold", 6, 2, 100);
        int camOfflineSec24hThr = ctx.paramInt(ruleId, "cameraOfflineSec24hThreshold", 900, 60, 43200);
        double ocrDropRatio = ctx.paramDouble(ruleId, "ocrConfidenceDropRatio", 0.75, 0.30, 0.95);
        int webrelayErrors24hThr = ctx.paramInt(ruleId, "webrelayErrors24hThreshold", 5, 1, 100);

        // On multi-lane sites (>=4 lanes), filter simultaneous site-wide camera disconnects
        // (e.g., container restart/upgrade) by subtracting the common-mode hourly median floor.
        int totalLanes = ctx.laneRollupsByUid().size();
        Map<Long, Integer> commonModeDropsByHour = Map.of();
        Map<Long, Integer> commonModeOfflineSecByHour = Map.of();
        if (totalLanes >= 4) {
            int simultaneousLaneFloor = Math.max(4, (int) Math.ceil(totalLanes * 0.50));
            Map<Long, List<Double>> dropsPerHour = new HashMap<>();
            Map<Long, List<Double>> offlineSecPerHour = new HashMap<>();
            for (List<LaneHourRollup> s : ctx.laneRollupsByUid().values()) {
                if (s == null || s.isEmpty()) continue;
                Map<Long, Integer> laneDropsByHour = new HashMap<>();
                Map<Long, Integer> laneOfflineByHour = new HashMap<>();
                for (LaneHourRollup r : s) {
                    if (r == null || r.bucketHourEpochSec < window24hStart) continue;
                    if (r.cameraDisconnectCount > 0) {
                        laneDropsByHour.merge(r.bucketHourEpochSec, r.cameraDisconnectCount, Integer::sum);
                        laneOfflineByHour.merge(r.bucketHourEpochSec, Math.max(0, r.cameraOfflineSeconds), Integer::sum);
                    }
                }
                for (Map.Entry<Long, Integer> e : laneDropsByHour.entrySet()) {
                    long hr = e.getKey();
                    dropsPerHour.computeIfAbsent(hr, k -> new ArrayList<>()).add(e.getValue().doubleValue());
                    offlineSecPerHour.computeIfAbsent(hr, k -> new ArrayList<>())
                            .add(laneOfflineByHour.getOrDefault(hr, 0).doubleValue());
                }
            }
            Map<Long, Integer> commonDrops = new HashMap<>();
            Map<Long, Integer> commonOffline = new HashMap<>();
            for (Map.Entry<Long, List<Double>> e : dropsPerHour.entrySet()) {
                if (e.getValue().size() >= simultaneousLaneFloor) {
                    long hr = e.getKey();
                    commonDrops.put(hr, (int) Math.round(PeerBaselineNormalizer.median(e.getValue())));
                    List<Double> offVals = offlineSecPerHour.get(hr);
                    commonOffline.put(hr, offVals != null && !offVals.isEmpty()
                            ? (int) Math.round(PeerBaselineNormalizer.median(offVals))
                            : 0);
                }
            }
            commonModeDropsByHour = commonDrops;
            commonModeOfflineSecByHour = commonOffline;
        }

        List<TriggeredAssessment> out = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> laneEntry : ctx.laneRollupsByUid().entrySet()) {
            String laneUid = laneEntry.getKey();
            List<LaneHourRollup> series = laneEntry.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            LaneHourRollup latest = series.get(series.size() - 1);
            String laneLabel = BuiltInRuleHelpers.resolveLaneLabel(series, laneUid);
            String opView = latest.operationalView;

            int camDrops24h = 0;
            int camOfflineSec24h = 0;
            int webrelayErrors24h = 0;
            Set<LocalDate> lowLumaNights = new HashSet<>();
            List<Double> baseOcrP50 = new ArrayList<>();
            List<Double> recentOcrP50 = new ArrayList<>();
            int recentOcrAttempts = 0;

            for (LaneHourRollup r : series) {
                if (r.bucketHourEpochSec < window7dStart) {
                    continue;
                }
                if (r.bucketHourEpochSec >= window24hStart) {
                    int commonDrops = commonModeDropsByHour.getOrDefault(r.bucketHourEpochSec, 0);
                    int commonOfflineSec = commonModeOfflineSecByHour.getOrDefault(r.bucketHourEpochSec, 0);
                    camDrops24h += Math.max(0, Math.max(0, r.cameraDisconnectCount) - commonDrops);
                    camOfflineSec24h += Math.max(0, Math.max(0, r.cameraOfflineSeconds) - commonOfflineSec);
                    webrelayErrors24h += Math.max(0, r.webrelayErrorCount);
                    recentOcrAttempts += Math.max(0, r.ocrAttemptCount);
                    if (r.ocrConfidenceP50 != null && r.ocrAttemptCount > 0) {
                        recentOcrP50.add(r.ocrConfidenceP50);
                    }
                } else {
                    if (r.ocrConfidenceP50 != null && r.ocrAttemptCount > 0) {
                        baseOcrP50.add(r.ocrConfidenceP50);
                    }
                }
                if (r.nightLowLumaPct != null && r.nightLowLumaPct >= 80.0) {
                    lowLumaNights.add(Instant.ofEpochSecond(r.bucketHourEpochSec).atZone(ZoneOffset.UTC).toLocalDate());
                }
            }

            boolean rtspChurn = camDrops24h >= camDrops24hThr || camOfflineSec24h >= camOfflineSec24hThr;
            boolean nightLowLuma = lowLumaNights.size() >= 2;
            double baseOcrMed = PeerBaselineNormalizer.median(baseOcrP50);
            double recentOcrMed = PeerBaselineNormalizer.median(recentOcrP50);
            boolean ocrDrop = recentOcrAttempts >= 20 && baseOcrMed > 0.1
                    && recentOcrMed <= baseOcrMed * ocrDropRatio;
            boolean webrelayBurst = webrelayErrors24h >= webrelayErrors24hThr;

            if (rtspChurn || nightLowLuma || ocrDrop || webrelayBurst) {
                List<String> parts = new ArrayList<>();
                double metric = 0.0;
                if (rtspChurn) {
                    parts.add(String.format(Locale.US, "camera had %d drops / %dm offline in 24h", camDrops24h, camOfflineSec24h / 60));
                    metric = Math.max(metric, Math.max(camDrops24h, camOfflineSec24h / 60.0));
                }
                if (nightLowLuma) {
                    parts.add(String.format(Locale.US, "nighttime low luminance (>=80%%) across %d nights", lowLumaNights.size()));
                    metric = Math.max(metric, lowLumaNights.size() * 10.0);
                }
                if (ocrDrop) {
                    double dropPct = ((baseOcrMed - recentOcrMed) / baseOcrMed) * 100.0;
                    parts.add(String.format(Locale.US, "OCR confidence P50 dropped %.1f%% (%.2f -> %.2f across %d attempts)",
                            dropPct, baseOcrMed, recentOcrMed, recentOcrAttempts));
                    metric = Math.max(metric, dropPct);
                }
                if (webrelayBurst) {
                    parts.add(String.format(Locale.US, "%d WebRelay control/poll errors in 24h", webrelayErrors24h));
                    metric = Math.max(metric, webrelayErrors24h);
                }
                String observed = "Camera/Optics/OCR degradation: " + String.join("; ", parts) + ".";
                double ocrDropPctVal = (baseOcrMed > 0.0 && !recentOcrP50.isEmpty())
                        ? Math.max(0.0, ((baseOcrMed - recentOcrMed) / baseOcrMed) * 100.0)
                        : 0.0;
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("rtspChurn", rtspChurn);
                metrics.put("nightLowLuma", nightLowLuma);
                metrics.put("ocrConfidenceDrop", ocrDrop);
                metrics.put("webrelayErrors", webrelayBurst);
                metrics.put("cameraDrops24h", camDrops24h);
                metrics.put("cameraOfflineSec24h", camOfflineSec24h);
                metrics.put("nightLowLumaDays", lowLumaNights.size());
                if (ocrDrop || (baseOcrMed > 0.0 && recentOcrAttempts > 0)) {
                    metrics.put("ocrDropPct", SubsystemHealthModels.round1(ocrDropPctVal));
                    metrics.put("ocrBaselineP50", SubsystemHealthModels.round2(baseOcrMed));
                    metrics.put("ocrRecentP50", SubsystemHealthModels.round2(recentOcrMed));
                }
                metrics.put("ocrAttempts", recentOcrAttempts);
                metrics.put("webrelayErrorCount24h", webrelayErrors24h);
                metrics.put("detail", observed);

                out.add(new TriggeredAssessment(
                        DtcCode.DIAG_CAM_OPTICS_OCR,
                        Severity.MAINTENANCE,
                        laneUid,
                        laneLabel,
                        opView,
                        "CAMERA_RTSP",
                        "ffmpeg-camera",
                        Math.max(1, parts.size()),
                        7,
                        SubsystemHealthModels.round2(metric),
                        observed,
                        metrics,
                        null,
                        List.of(),
                        ruleId,
                        ruleVersion,
                        null
                ));
            }
        }
        return out;
    }
}
