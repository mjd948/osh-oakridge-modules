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

import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.diagnostics.GatewayTlsCertInspector;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthEvaluator.EvaluationResult;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AckAction;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneMonthSeasonalSummary;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.advisor.AspectDiagnosticAdvisor;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.diagnostics.health.advisor.GenericEquipmentDiagnosticAdvisor;
import com.botts.impl.service.oscar.diagnostics.health.advisor.RapiscanDiagnosticAdvisor;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRegistry;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

/**
 * Comprehensive unit and integration tests for OSCAR v4.1.3 Track 2:
 * built-in Seasonal &amp; Year-over-Year Detector Stability Rule #20 ({@code DIAG-GAMMA-SEASONAL}),
 * bounded {@code O(1)}-per-closed-month {@link SubsystemHealthStore} summary cache,
 * and {@code seasonalAnalysis} payload contract on {@link SubsystemHealthManager#getLaneTrendsPayload}.
 */
public class SeasonalAnalysisAndRuleTest {

    private static final Logger LOG = LoggerFactory.getLogger(SeasonalAnalysisAndRuleTest.class);
    private static final Instant NOW = Instant.parse("2026-12-15T12:00:00Z");
    private static final ZoneId UTC = ZoneOffset.UTC;

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    // =========================================================================
    // 1. Short history (< 9 months) -> zero false positives
    // =========================================================================
    @Test
    public void shortHistoryUnderNineMonthsProducesZeroFalsePositives() {
        Map<String, List<LaneMonthSeasonalSummary>> summaries = new LinkedHashMap<>();
        List<LaneMonthSeasonalSummary> lane1 = new ArrayList<>();
        // 8 months (Apr..Nov 2026) with large 40% swing -> MUST NOT fire when minMonthsForSeasonal=9
        double[] monthlyRates = {80, 90, 105, 120, 118, 102, 90, 82};
        for (int i = 0; i < monthlyRates.length; i++) {
            YearMonth ym = YearMonth.of(2026, 4 + i);
            lane1.add(summary(ym, "lane-1", "Lane01", "RAPISCAN_RPM",
                    monthlyRates[i], monthlyRates[i], monthlyRates[i] * 1.05, 1.05, 1.05));
        }
        summaries.put("lane-1", lane1);

        SeasonalAnalysisEngine.LaneSeasonalAnalysis analysis = SeasonalAnalysisEngine.analyzeLane(
                "lane-1", summaries, 4, 9, UTC);
        assertEquals(8, analysis.monthsAvailable());
        assertEquals(1, analysis.yearsSpanned());
        assertFalse(analysis.sufficientForSeasonal());
        assertFalse(analysis.sufficientForYoy());
        assertNull(analysis.latestAnnualAmplitudePct());

        EvaluationResult res = evaluateSeasonalOnly(summaries, new SubsystemDiagnosticsConfig());
        assertNull("Short history (< 9 months) must never trigger DIAG-GAMMA-SEASONAL",
                findSeasonal(res, "lane-1"));
    }

    // =========================================================================
    // 2. Shared multi-lane seasonal wave & site-wide YoY shift -> peer-suppressed
    // =========================================================================
    @Test
    public void sharedMultiLaneSeasonalWaveAndSiteWideShiftArePeerSuppressed() {
        Map<String, List<LaneMonthSeasonalSummary>> summaries = new LinkedHashMap<>();
        // 4 identical lanes sharing a strong 32% natural annual seasonal wave AND a +14% site-wide YoY shift
        for (int l = 1; l <= 4; l++) {
            String uid = "lane-" + l;
            String label = "Lane0" + l;
            List<LaneMonthSeasonalSummary> months = new ArrayList<>();
            for (int y = 2025; y <= 2026; y++) {
                double yearScale = (y == 2026) ? 1.14 : 1.00;
                for (int m = 1; m <= 12; m++) {
                    // ~32% annual seasonal peak-to-trough wave (winter 84 -> summer 116)
                    double seasonal = 100.0 + 16.0 * Math.cos(((m - 7.0) / 12.0) * 2.0 * Math.PI);
                    double quiet = seasonal * yearScale;
                    double peak = quiet * 1.04;
                    months.add(summary(YearMonth.of(y, m), uid, label, "RAPISCAN_RPM",
                            quiet * 1.01, quiet, peak, 1.04, 1.06));
                }
            }
            summaries.put(uid, months);
        }

        EvaluationResult res = evaluateSeasonalOnly(summaries, new SubsystemDiagnosticsConfig());
        for (int l = 1; l <= 4; l++) {
            assertNull("Shared seasonal wave and site-wide YoY shift must be peer-suppressed on lane-" + l,
                    findSeasonal(res, "lane-" + l));
        }

        SeasonalAnalysisEngine.LaneSeasonalAnalysis analysis = SeasonalAnalysisEngine.analyzeLane(
                "lane-1", summaries, 4, 9, UTC);
        assertEquals(PeerBaselineNormalizer.PEER_MODE_SITE_MEDIAN, analysis.peerMode());
        assertTrue(analysis.sufficientForSeasonal());
        assertTrue(analysis.sufficientForYoy());
        assertEquals(24, analysis.monthsAvailable());
        assertEquals(2, analysis.yearsSpanned());
        assertEquals(12, analysis.matchedYoyMonthCount());
        assertEquals(1.0, analysis.peerAmplitudeRatio(), 0.05);
        assertEquals(14.0, analysis.yoyQuietBaselineDriftPct(), 0.2);
        assertEquals(0.0, analysis.yoyPeerNormalizedDriftPct(), 0.2);
    }

    // =========================================================================
    // 3. Single-lane YoY quiet baseline aging drift (ADVISORY + MAINTENANCE + Advisors)
    // =========================================================================
    @Test
    public void singleLaneYoyBaselineDriftFiresAdvisoryAndEscalatesToMaintenance() {
        // Case A: +14% YoY drift on lane-1 (RAPISCAN_RPM), 3 healthy peers -> ADVISORY
        Map<String, List<LaneMonthSeasonalSummary>> advSummaries = buildFourLaneTwoYearDataset(
                1.14, 1.0, 1.0, 1.05, 1.05, "RAPISCAN_RPM");
        EvaluationResult advRes = evaluateSeasonalOnly(advSummaries, new SubsystemDiagnosticsConfig());

        DiagnosticIndicator adv = findSeasonal(advRes, "lane-1");
        assertNotNull("Single-lane +14% YoY quiet baseline drift must trigger DIAG-GAMMA-SEASONAL", adv);
        assertEquals(Severity.ADVISORY.name(), adv.severity);
        assertEquals(BuiltinSubsystemAssessmentRules.RULE_GAMMA_SEASONAL, adv.ruleId);
        assertEquals("4.1.3", adv.ruleVersion);
        assertEquals(RapiscanDiagnosticAdvisor.ADVISOR_ID, adv.advisorId);
        assertEquals(SeasonalAnalysisEngine.TRIGGER_YOY_BASELINE_DRIFT, adv.metrics.get("triggerPath"));
        assertEquals(24, ((Number) adv.metrics.get("monthsAvailable")).intValue());
        assertEquals(2, ((Number) adv.metrics.get("yearsSpanned")).intValue());
        assertEquals(12, ((Number) adv.metrics.get("matchedYoyMonthCount")).intValue());
        assertEquals("SITE_MEDIAN", adv.metrics.get("peerMode"));
        assertEquals(14.0, ((Number) adv.metrics.get("yoyBaselineDriftPct")).doubleValue(), 0.5);
        assertEquals(14.0, ((Number) adv.metrics.get("yoyPeerNormalizedDriftPct")).doubleValue(), 0.5);
        assertEquals(10.0, ((Number) adv.metrics.get("thresholdPct")).doubleValue(), 0.01);
        assertEquals(0.40, ((Number) adv.metrics.get("fanoDeltaThreshold")).doubleValue(), 0.01);
        assertNotNull(adv.reachbackNotes);
        assertFalse(adv.recommendedChecks.isEmpty());
        // Healthy peers must remain clean
        assertNull(findSeasonal(advRes, "lane-2"));
        assertNull(findSeasonal(advRes, "lane-3"));
        assertNull(findSeasonal(advRes, "lane-4"));

        // Case B: -22% YoY PMT gain decay on ASPECT_RPM lane -> escalates to MAINTENANCE + Aspect advisor
        Map<String, List<LaneMonthSeasonalSummary>> maintSummaries = buildFourLaneTwoYearDataset(
                0.78, 1.0, 1.0, 1.05, 1.05, "ASPECT_RPM");
        EvaluationResult maintRes = evaluateSeasonalOnly(maintSummaries, new SubsystemDiagnosticsConfig());
        DiagnosticIndicator maint = findSeasonal(maintRes, "lane-1");
        assertNotNull(maint);
        assertEquals(Severity.MAINTENANCE.name(), maint.severity);
        assertEquals(AspectDiagnosticAdvisor.ADVISOR_ID, maint.advisorId);
        assertEquals(SeasonalAnalysisEngine.TRIGGER_YOY_BASELINE_DRIFT, maint.metrics.get("triggerPath"));
        assertEquals(-22.0, ((Number) maint.metrics.get("yoyBaselineDriftPct")).doubleValue(), 0.5);

        // Case C: Generic fallback advisor for unknown family
        Map<String, List<LaneMonthSeasonalSummary>> genericSummaries = buildFourLaneTwoYearDataset(
                1.15, 1.0, 1.0, 1.05, 1.05, "CUSTOM_VENDOR_RPM");
        EvaluationResult genRes = evaluateSeasonalOnly(genericSummaries, new SubsystemDiagnosticsConfig());
        DiagnosticIndicator gen = findSeasonal(genRes, "lane-1");
        assertNotNull(gen);
        assertEquals(GenericEquipmentDiagnosticAdvisor.ADVISOR_ID, gen.advisorId);
    }

    // =========================================================================
    // 4. Multi-lane widening seasonal amplitude YoY & isolated extreme amplitude
    // =========================================================================
    @Test
    public void wideningSeasonalAmplitudeYoyTriggersAndEscalatesWhileSharedWideningIsSuppressed() {
        // Lane 1 seasonal amplitude widens from 10% (Year 1) to 22% (Year 2 -> +12pp >= 8pp),
        // while 3 peer lanes stay at ~10% both years (grew 0pp < 0.5 * 12pp).
        Map<String, List<LaneMonthSeasonalSummary>> summaries = buildFourLaneTwoYearDataset(
                1.00, 1.0, 2.2, 1.05, 1.05, "RAPISCAN_RPM");
        EvaluationResult res = evaluateSeasonalOnly(summaries, new SubsystemDiagnosticsConfig());

        DiagnosticIndicator ind = findSeasonal(res, "lane-1");
        assertNotNull("Widening seasonal amplitude (+12pp YoY vs 0pp peers) must trigger", ind);
        assertEquals(Severity.ADVISORY.name(), ind.severity);
        assertEquals(SeasonalAnalysisEngine.TRIGGER_SEASONAL_AMPLITUDE_GROWTH, ind.metrics.get("triggerPath"));
        assertTrue(((Number) ind.metrics.get("seasonalAmplitudePct")).doubleValue() >= 20.0);
        assertTrue(((Number) ind.metrics.get("priorSeasonalAmplitudePct")).doubleValue() <= 12.0);
        assertTrue(((Number) ind.metrics.get("yoyAmplitudeDeltaPct")).doubleValue() >= 10.0);
        assertNull(findSeasonal(res, "lane-2"));

        // Isolated extreme 38% amplitude in Year 2 (3.8x peers) -> escalates to MAINTENANCE
        Map<String, List<LaneMonthSeasonalSummary>> extreme = buildFourLaneTwoYearDataset(
                1.00, 1.0, 3.8, 1.05, 1.05, "RAPISCAN_RPM");
        EvaluationResult extRes = evaluateSeasonalOnly(extreme, new SubsystemDiagnosticsConfig());
        DiagnosticIndicator extInd = findSeasonal(extRes, "lane-1");
        assertNotNull(extInd);
        assertEquals(Severity.MAINTENANCE.name(), extInd.severity);
        assertTrue(((Number) extInd.metrics.get("peerAmplitudeRatio")).doubleValue() >= 3.0);

        // Shared site-wide hot-summer widening across ALL 4 lanes (10% -> 22% on every lane) -> suppressed!
        Map<String, List<LaneMonthSeasonalSummary>> sharedWidening = new LinkedHashMap<>();
        for (int l = 1; l <= 4; l++) {
            String uid = "lane-" + l;
            List<LaneMonthSeasonalSummary> list = new ArrayList<>();
            for (int y = 2025; y <= 2026; y++) {
                double halfAmp = (y == 2026) ? 11.0 : 5.0; // 10% -> 22% on all 4 lanes
                for (int m = 1; m <= 12; m++) {
                    double val = 100.0 + halfAmp * Math.cos(((m - 7.0) / 12.0) * 2.0 * Math.PI);
                    list.add(summary(YearMonth.of(y, m), uid, "Lane0" + l, "RAPISCAN_RPM",
                            val, val, val * 1.02, 1.05, 1.05));
                }
            }
            sharedWidening.put(uid, list);
        }
        EvaluationResult sharedRes = evaluateSeasonalOnly(sharedWidening, new SubsystemDiagnosticsConfig());
        for (int l = 1; l <= 4; l++) {
            assertNull("Shared site-wide hot-summer amplitude widening must be peer-suppressed",
                    findSeasonal(sharedRes, "lane-" + l));
        }
    }

    // =========================================================================
    // 5. Summer afternoon stationary within-hour 1 Hz Fano degradation YoY
    // =========================================================================
    @Test
    public void summerAfternoonWithinHourFanoDegradationYoyFiresAndRespectsPeerGate() {
        // 4 lanes with identical benign 10% seasonal gamma curve; on lane-1 ONLY summer months (Jun/Jul/Aug)
        // degrade afternoon within-hour 1 Hz Fano from 1.05 (2025) to 1.90 (2026 -> delta +0.85 >= 0.80 -> MAINTENANCE),
        // while cool months and all 3 peers stay flat at 1.05.
        Map<String, List<LaneMonthSeasonalSummary>> summaries = new LinkedHashMap<>();
        for (int l = 1; l <= 4; l++) {
            String uid = "lane-" + l;
            List<LaneMonthSeasonalSummary> list = new ArrayList<>();
            for (int y = 2025; y <= 2026; y++) {
                for (int m = 1; m <= 12; m++) {
                    double base = 100.0 + 5.0 * Math.cos(((m - 7.0) / 12.0) * 2.0 * Math.PI);
                    boolean hotSummerY2 = (l == 1 && y == 2026 && m >= 6 && m <= 8);
                    double peakFano = hotSummerY2 ? 1.90 : 1.05;
                    list.add(summary(YearMonth.of(y, m), uid, "Lane0" + l, "RAPISCAN_RPM",
                            base, base, base * 1.03, 1.04, peakFano));
                }
            }
            summaries.put(uid, list);
        }

        EvaluationResult res = evaluateSeasonalOnly(summaries, new SubsystemDiagnosticsConfig());
        DiagnosticIndicator ind = findSeasonal(res, "lane-1");
        assertNotNull("Summer afternoon 1 Hz Fano degradation across 3 matched months must trigger", ind);
        assertEquals(Severity.MAINTENANCE.name(), ind.severity);
        assertEquals(SeasonalAnalysisEngine.TRIGGER_YOY_FANO_DEGRADATION, ind.metrics.get("triggerPath"));
        assertEquals(1.90, ((Number) ind.metrics.get("latestPeakFano")).doubleValue(), 0.02);
        assertEquals(1.05, ((Number) ind.metrics.get("priorPeakFano")).doubleValue(), 0.02);
        assertEquals(0.85, ((Number) ind.metrics.get("yoyPeakFanoDelta")).doubleValue(), 0.02);
        assertNull(findSeasonal(res, "lane-2"));

        // Single-month Fano spike (only July) -> must NOT trigger (requires >= 2 matched months)
        Map<String, List<LaneMonthSeasonalSummary>> singleMonth = new LinkedHashMap<>();
        for (int l = 1; l <= 4; l++) {
            String uid = "lane-" + l;
            List<LaneMonthSeasonalSummary> list = new ArrayList<>();
            for (int y = 2025; y <= 2026; y++) {
                for (int m = 1; m <= 12; m++) {
                    double base = 100.0 + 5.0 * Math.cos(((m - 7.0) / 12.0) * 2.0 * Math.PI);
                    double peakFano = (l == 1 && y == 2026 && m == 7) ? 2.20 : 1.05;
                    list.add(summary(YearMonth.of(y, m), uid, "Lane0" + l, "RAPISCAN_RPM",
                            base, base, base * 1.03, 1.04, peakFano));
                }
            }
            singleMonth.put(uid, list);
        }
        assertNull("Single-month Fano spike must not trigger Pathway 3",
                findSeasonal(evaluateSeasonalOnly(singleMonth, new SubsystemDiagnosticsConfig()), "lane-1"));

        // Site-wide peer Fano jump (all 4 lanes jump 1.05 -> 1.85) -> peer-suppressed!
        Map<String, List<LaneMonthSeasonalSummary>> siteWideFano = new LinkedHashMap<>();
        for (int l = 1; l <= 4; l++) {
            String uid = "lane-" + l;
            List<LaneMonthSeasonalSummary> list = new ArrayList<>();
            for (int y = 2025; y <= 2026; y++) {
                for (int m = 1; m <= 12; m++) {
                    double base = 100.0 + 5.0 * Math.cos(((m - 7.0) / 12.0) * 2.0 * Math.PI);
                    double peakFano = (y == 2026 && m >= 6 && m <= 8) ? 1.85 : 1.05;
                    list.add(summary(YearMonth.of(y, m), uid, "Lane0" + l, "RAPISCAN_RPM",
                            base, base, base * 1.03, 1.04, peakFano));
                }
            }
            siteWideFano.put(uid, list);
        }
        EvaluationResult peerFanoRes = evaluateSeasonalOnly(siteWideFano, new SubsystemDiagnosticsConfig());
        for (int l = 1; l <= 4; l++) {
            assertNull("Site-wide peer Fano increase must be peer-suppressed", findSeasonal(peerFanoRes, "lane-" + l));
        }
    }

    // =========================================================================
    // 6. Closed-month shard cache hit, rainfall exclusion, local windows & invalidation
    // =========================================================================
    @Test
    public void closedMonthSeasonalSummaryCacheHitsInvalidatesOnBackfillAndFiltersRainfall() throws Exception {
        Path stateDir = tempFolder.newFolder("seasonal-cache-store").toPath();
        Clock clock = Clock.fixed(NOW, UTC); // Current open UTC month = 2026-12
        ZoneId nyZone = ZoneId.of("America/New_York");

        SubsystemHealthStore store = new SubsystemHealthStore(stateDir, 90, clock, LOG);
        // Write 3 closed months (2025-07, 2026-07, 2026-11) + current open month (2026-12)
        for (YearMonth ym : List.of(YearMonth.of(2025, 7), YearMonth.of(2026, 7), YearMonth.of(2026, 11))) {
            double quietGamma = ym.getYear() == 2026 ? 115.0 : 100.0;
            double peakGamma = quietGamma * 1.10;
            double peakFano = ym.equals(YearMonth.of(2026, 7)) ? 1.80 : 1.05;
            boolean injectRain = ym.equals(YearMonth.of(2026, 7));
            List<LaneHourRollup> monthRows = buildHourlyMonthRollups(
                    ym, nyZone, "lane-1", "Lane01", "RAPISCAN_RPM",
                    quietGamma, peakGamma, 1.04, peakFano, injectRain);
            store.mergeBackfilledMonthRollups(ym.toString(), monthRows, List.of(), false, Set.of(), Set.of());
        }
        // Live current open month (2026-12) in hot RAM
        for (LaneHourRollup r : buildHourlyMonthRollups(
                YearMonth.of(2026, 12), nyZone, "lane-1", "Lane01", "RAPISCAN_RPM",
                114.0, 120.0, 1.03, 1.06, false)) {
            store.upsertLaneRollup(r);
        }
        store.flushDirtyRollups();

        // First query: streams the 3 closed shards once (3 disk reads) + computes 2026-12 live
        Map<String, List<LaneMonthSeasonalSummary>> first = store.queryLaneMonthlySeasonalSummaries(120, nyZone);
        assertEquals(3L, store.seasonalMonthDiskReadCount());
        List<LaneMonthSeasonalSummary> lane1 = first.get("lane-1");
        assertNotNull(lane1);
        assertEquals(4, lane1.size());
        assertEquals("2025-07", lane1.get(0).monthKey());
        assertEquals("2026-07", lane1.get(1).monthKey());
        assertEquals("2026-11", lane1.get(2).monthKey());
        assertEquals("2026-12", lane1.get(3).monthKey());

        // Verify local quiet (02:00-05:00 NY) vs peak (12:00-16:00 NY) window medians & rainfall exclusion
        LaneMonthSeasonalSummary jul2026 = lane1.get(1);
        assertTrue("Quiet hours >= 15 in 5-day sample", jul2026.quietHourCount() >= 15);
        assertTrue("Peak hours >= 20 in 5-day sample", jul2026.peakHourCount() >= 20);
        assertEquals(115.0, jul2026.quietGammaBgMedian(), 0.5);
        assertEquals(126.5, jul2026.peakGammaBgMedian(), 0.5);
        assertEquals(10.0, jul2026.peakToQuietDeltaPct(), 0.5);
        assertEquals(1.80, jul2026.peakGammaFanoMedian(), 0.05);
        assertTrue("Rainfall washout spike hours must be excluded from cleanHourCount",
                jul2026.cleanHourCount() < 120);

        // Second query with identical closed shards -> 0 additional closed-month disk reads!
        Map<String, List<LaneMonthSeasonalSummary>> second = store.queryLaneMonthlySeasonalSummaries(120, nyZone);
        assertEquals("Closed months must be served strictly from summary cache", 3L, store.seasonalMonthDiskReadCount());
        assertEquals(4, second.get("lane-1").size());

        // Rewrite/backfill ONE closed shard (2025-07) -> invalidates ONLY 2025-07 (+1 disk read)!
        List<LaneHourRollup> updatedJul2025 = buildHourlyMonthRollups(
                YearMonth.of(2025, 7), nyZone, "lane-1", "Lane01", "RAPISCAN_RPM",
                95.0, 104.5, 1.02, 1.04, false);
        store.mergeBackfilledMonthRollups("2025-07", updatedJul2025, List.of(), true, Set.of(), Set.of());

        Map<String, List<LaneMonthSeasonalSummary>> third = store.queryLaneMonthlySeasonalSummaries(120, nyZone);
        assertEquals("Only modified closed month 2025-07 must be re-read from disk",
                4L, store.seasonalMonthDiskReadCount());
        assertEquals(95.0, third.get("lane-1").get(0).quietGammaBgMedian(), 0.5);

        // Unflushed live update to current open month 2026-12 is immediately visible without incrementing closed cache reads
        LaneHourRollup liveExtra = buildHourlyRollupsSingle(
                ZonedDateTime.of(2026, 12, 10, 3, 0, 0, 0, nyZone).toInstant().getEpochSecond(),
                "lane-2", "Lane02", "RAPISCAN_RPM", 200.0, 1.05);
        store.upsertLaneRollup(liveExtra);
        Map<String, List<LaneMonthSeasonalSummary>> fourth = store.queryLaneMonthlySeasonalSummaries(120, nyZone);
        assertEquals(4L, store.seasonalMonthDiskReadCount());
        assertTrue("Live open month lane-2 must appear immediately", fourth.containsKey("lane-2"));
    }

    // =========================================================================
    // 7. getLaneTrendsPayload seasonalAnalysis JSON contract + Rules descriptor + Post-resolvedAt cutoff
    // =========================================================================
    @Test
    @SuppressWarnings("unchecked")
    public void laneTrendsPayloadEmbedsCompleteSeasonalAnalysisContractAndRespectsResolveCutoff() throws Exception {
        Path stateDir = tempFolder.newFolder("seasonal-mgr").toPath();
        Clock clock = Clock.fixed(NOW, UTC);
        SubsystemDiagnosticsConfig cfg = new SubsystemDiagnosticsConfig();
        cfg.backfillEnabled = false;

        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null,
                new OSCARServiceConfig(),
                cfg,
                stateDir,
                new HostHealthStatusInspector(stateDir.resolve("missing-host.json"), clock),
                new UpsStatusInspector(stateDir.resolve("missing-ups.json"), clock),
                new GatewayTlsCertInspector(stateDir.resolve("missing-cert.pem"), clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LOG,
                null
        );
        mgr.setSeasonalTimeZone(UTC);

        // Verify Rule #20 descriptor in GET /diagnostics/rules payload
        Map<String, Object> rulesPayload = mgr.getRulesPayload();
        List<Map<String, Object>> ruleList = (List<Map<String, Object>>) rulesPayload.get("rules");
        assertEquals(20, ruleList.size());
        Map<String, Object> seasonalRuleDesc = ruleList.stream()
                .filter(r -> BuiltinSubsystemAssessmentRules.RULE_GAMMA_SEASONAL.equals(r.get("ruleId")))
                .findFirst().orElseThrow();
        assertEquals("4.1.3", seasonalRuleDesc.get("version"));
        assertEquals(DtcCode.DIAG_GAMMA_SEASONAL.code(), seasonalRuleDesc.get("targetDtc"));
        assertEquals(100, seasonalRuleDesc.get("priority"));
        assertEquals(Boolean.TRUE, seasonalRuleDesc.get("builtIn"));
        List<Map<String, Object>> params = (List<Map<String, Object>>) seasonalRuleDesc.get("parameters");
        assertEquals(6, params.size());
        Set<String> paramNames = Set.of(
                "yoyBaselineDriftThresholdPct",
                "seasonalAmplitudeThresholdPct",
                "seasonalGrowthThresholdPct",
                "yoyFanoDeltaThreshold",
                "yoyFanoAbsoluteFloor",
                "minMonthsForSeasonal"
        );
        for (Map<String, Object> p : params) {
            assertTrue("Unexpected parameter: " + p.get("name"), paramNames.contains(p.get("name")));
        }

        // Seed 24 months across 4 lanes into the store: lane-1 drifts +15% YoY; lanes 2-4 remain stable
        for (int y = 2025; y <= 2026; y++) {
            for (int m = 1; m <= 12; m++) {
                YearMonth ym = YearMonth.of(y, m);
                List<LaneHourRollup> monthRows = new ArrayList<>();
                double seasonal = 100.0 + 6.0 * Math.cos(((m - 7.0) / 12.0) * 2.0 * Math.PI);
                for (int l = 1; l <= 4; l++) {
                    double scale = (l == 1 && y == 2026) ? 1.15 : 1.00;
                    monthRows.addAll(buildHourlyMonthRollups(
                            ym, UTC, "lane-" + l, "Lane0" + l, "RAPISCAN_RPM",
                            seasonal * scale, seasonal * scale * 1.06, 1.04, 1.08, false));
                }
                mgr.getStore().mergeBackfilledMonthRollups(ym.toString(), monthRows, List.of(), false, Set.of(), Set.of());
            }
        }

        EvaluationResult eval = mgr.evaluateAndFlushNow();
        DiagnosticIndicator seasonalInd = findSeasonal(eval, "lane-1");
        assertNotNull("End-to-end manager evaluation must fire DIAG-GAMMA-SEASONAL on lane-1", seasonalInd);
        assertEquals(IndicatorState.ACTIVE.name(), seasonalInd.state);

        // Inspect GET /lanes/lane-1/trends seasonalAnalysis contract
        Map<String, Object> trends = mgr.getLaneTrendsPayload("lane-1", 30);
        assertNotNull(trends);
        assertTrue(trends.containsKey("seasonalAnalysis"));
        Map<String, Object> sa = (Map<String, Object>) trends.get("seasonalAnalysis");
        assertNotNull(sa);

        // Verify ALL 25 required top-level keys in seasonalAnalysis
        List<String> expectedTopKeys = List.of(
                "timeZoneId", "quietWindowLocal", "peakWindowLocal",
                "monthsAvailable", "yearsSpanned", "sufficientForSeasonal", "sufficientForYoy", "peerMode",
                "latestAnnualAmplitudePct", "priorAnnualAmplitudePct", "yoyAmplitudeDeltaPct",
                "sitePeerAnnualAmplitudePct", "peerAmplitudeRatio",
                "yoyQuietBaselineDriftPct", "yoyPeerNormalizedDriftPct",
                "yoyPeakFanoDelta", "latestPeakFanoMedian", "priorPeakFanoMedian", "latestQuietFanoMedian",
                "latestPeakToQuietDeltaPct", "priorPeakToQuietDeltaPct", "yoyNeutronBaselineDriftPct",
                "matchedYoyMonthCount", "monthlySeries", "yoyMonthComparisons"
        );
        for (String key : expectedTopKeys) {
            assertTrue("Missing seasonalAnalysis key: " + key, sa.containsKey(key));
        }
        assertEquals("Z", sa.get("timeZoneId"));
        assertEquals("02:00-05:00", sa.get("quietWindowLocal"));
        assertEquals("12:00-16:00", sa.get("peakWindowLocal"));
        assertEquals(24, sa.get("monthsAvailable"));
        assertEquals(2, sa.get("yearsSpanned"));
        assertEquals(Boolean.TRUE, sa.get("sufficientForSeasonal"));
        assertEquals(Boolean.TRUE, sa.get("sufficientForYoy"));
        assertEquals("SITE_MEDIAN", sa.get("peerMode"));
        assertEquals(12, sa.get("matchedYoyMonthCount"));
        assertEquals(15.0, ((Number) sa.get("yoyQuietBaselineDriftPct")).doubleValue(), 0.5);
        assertEquals(15.0, ((Number) sa.get("yoyPeerNormalizedDriftPct")).doubleValue(), 0.5);
        assertEquals(6.0, ((Number) sa.get("latestPeakToQuietDeltaPct")).doubleValue(), 0.5);

        // Verify monthlySeries item keys
        List<Map<String, Object>> monthlySeries = (List<Map<String, Object>>) sa.get("monthlySeries");
        assertEquals(24, monthlySeries.size());
        Map<String, Object> firstMonth = monthlySeries.get(0);
        for (String k : List.of(
                "month", "year", "monthOfYear", "cleanHours",
                "gammaBgMedian", "quietGammaBgMedian", "peakGammaBgMedian", "peakToQuietDeltaPct",
                "sitePeerGammaMedian", "gammaFanoMedian", "quietGammaFanoMedian", "peakGammaFanoMedian",
                "neutronBgMedian", "neutronFanoMedian")) {
            assertTrue("Missing monthlySeries item key: " + k, firstMonth.containsKey(k));
        }

        // Verify yoyMonthComparisons item keys
        List<Map<String, Object>> yoyComps = (List<Map<String, Object>>) sa.get("yoyMonthComparisons");
        assertEquals(12, yoyComps.size());
        Map<String, Object> firstComp = yoyComps.get(0);
        for (String k : List.of(
                "monthOfYear", "latestMonth", "priorMonth",
                "latestQuietGamma", "priorQuietGamma", "yoyBaselineDriftPct", "peerNormalizedDriftPct",
                "latestPeakFano", "priorPeakFano", "yoyPeakFanoDelta",
                "latestPeakToQuietDeltaPct", "priorPeakToQuietDeltaPct")) {
            assertTrue("Missing yoyMonthComparisons item key: " + k, firstComp.containsKey(k));
        }

        // Resolving DIAG-GAMMA-SEASONAL must stay RESOLVED on subsequent evaluations (post-resolvedAt cutoff)
        mgr.acknowledgeIndicator(seasonalInd.indicatorId, AckAction.RESOLVE, "PMT replaced & recalibrated",
                "operator", false, null);
        EvaluationResult afterResolve = mgr.evaluateAndFlushNow();
        DiagnosticIndicator resolvedInd = findSeasonal(afterResolve, "lane-1");
        assertNotNull(resolvedInd);
        assertEquals("Pre-repair seasonal history must not immediately snap RESOLVED back to ACTIVE",
                IndicatorState.RESOLVED.name(), resolvedInd.state);
    }

    // =========================================================================
    // 8. Persistent disk-backed closed-month seasonal summary cache across restarts
    // =========================================================================
    @Test
    public void closedMonthSeasonalSummaryCachePersistsAcrossRestartsAndInvalidatesModifiedOrDeletedShards() throws Exception {
        Path stateDir = tempFolder.newFolder("seasonal-persist-restart").toPath();
        Clock clock = Clock.fixed(NOW, UTC); // Current open UTC month = 2026-12
        ZoneId nyZone = ZoneId.of("America/New_York");

        SubsystemHealthStore coldStore = new SubsystemHealthStore(stateDir, 90, clock, LOG);
        List<YearMonth> closedMonths = List.of(
                YearMonth.of(2025, 7),
                YearMonth.of(2026, 7),
                YearMonth.of(2026, 11)
        );
        for (YearMonth ym : closedMonths) {
            double quietGamma = ym.getYear() == 2026 ? 115.0 : 100.0;
            double peakGamma = quietGamma * 1.10;
            double peakFano = ym.equals(YearMonth.of(2026, 7)) ? 1.80 : 1.05;
            boolean injectRain = ym.equals(YearMonth.of(2026, 7));
            List<LaneHourRollup> monthRows = buildHourlyMonthRollups(
                    ym, nyZone, "lane-1", "Lane01", "RAPISCAN_RPM",
                    quietGamma, peakGamma, 1.04, peakFano, injectRain);
            coldStore.mergeBackfilledMonthRollups(ym.toString(), monthRows, List.of(), false, Set.of(), Set.of());
        }
        // Live current open month (2026-12)
        for (LaneHourRollup r : buildHourlyMonthRollups(
                YearMonth.of(2026, 12), nyZone, "lane-1", "Lane01", "RAPISCAN_RPM",
                114.0, 120.0, 1.03, 1.06, false)) {
            coldStore.upsertLaneRollup(r);
        }
        coldStore.flushDirtyRollups();

        // Warm cache on first query: reads all 3 closed shards and persists seasonal-summary-cache.v1.json.gz ONCE!
        Map<String, List<LaneMonthSeasonalSummary>> expected = coldStore.queryLaneMonthlySeasonalSummaries(120, nyZone);
        assertEquals(3L, coldStore.seasonalMonthDiskReadCount());
        assertEquals("Batching 3 closed months must persist seasonal cache strictly once",
                1L, coldStore.seasonalCacheDiskWriteCount());
        Path cacheFile = coldStore.seasonalCacheFile();
        assertTrue("Persistent seasonal cache file must exist", Files.isRegularFile(cacheFile));
        assertTrue("Persistent seasonal cache file must be non-empty", Files.size(cacheFile) > 0L);
        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(cacheFile);
            assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), perms);
        } catch (UnsupportedOperationException ignored) {
        }

        // Repeat query on warm store performs 0 shard reads and 0 cache rewrites
        coldStore.queryLaneMonthlySeasonalSummaries(120, nyZone);
        assertEquals(3L, coldStore.seasonalMonthDiskReadCount());
        assertEquals(1L, coldStore.seasonalCacheDiskWriteCount());

        // Simulated restart: brand-new SubsystemHealthStore hydrates from seasonal-summary-cache.v1.json.gz
        // and serves queryLaneMonthlySeasonalSummaries with 0 closed-shard disk reads and identical summaries!
        SubsystemHealthStore restarted = new SubsystemHealthStore(stateDir, 90, clock, LOG);
        assertEquals("Cache hydration must not increment shard disk read count",
                0L, restarted.seasonalMonthDiskReadCount());
        Map<String, List<LaneMonthSeasonalSummary>> hydrated = restarted.queryLaneMonthlySeasonalSummaries(120, nyZone);
        assertEquals("Restarted store must serve all closed months with 0 shard disk reads",
                0L, restarted.seasonalMonthDiskReadCount());
        assertEquals("Clean cache hit on restart must not rewrite cache file",
                0L, restarted.seasonalCacheDiskWriteCount());
        assertSeasonalSummaryListsEqual(expected.get("lane-1"), hydrated.get("lane-1"));

        // Cache invalidation across restart: modify ONLY 2025-07 shard (contents + mtime), then restart
        List<LaneHourRollup> updatedJul2025 = buildHourlyMonthRollups(
                YearMonth.of(2025, 7), nyZone, "lane-1", "Lane01", "RAPISCAN_RPM",
                92.0, 101.2, 1.02, 1.04, false);
        restarted.mergeBackfilledMonthRollups("2025-07", updatedJul2025, List.of(), true, Set.of(), Set.of());
        Path jul2025Shard = restarted.lanesRollupDir().resolve("2025-07" + SubsystemHealthStore.SHARD_EXT);
        Files.setLastModifiedTime(jul2025Shard, FileTime.from(NOW.plusSeconds(5)));

        SubsystemHealthStore afterModifyRestart = new SubsystemHealthStore(stateDir, 90, clock, LOG);
        Map<String, List<LaneMonthSeasonalSummary>> afterModify =
                afterModifyRestart.queryLaneMonthlySeasonalSummaries(120, nyZone);
        assertEquals("Modifying one closed shard across restart must re-read ONLY that 1 shard",
                1L, afterModifyRestart.seasonalMonthDiskReadCount());
        assertEquals("Updated cache must be persisted once after re-reading modified shard",
                1L, afterModifyRestart.seasonalCacheDiskWriteCount());
        assertEquals(92.0, afterModify.get("lane-1").get(0).quietGammaBgMedian(), 0.5);

        // Subsequent restart sees the refreshed cache with 0 shard reads
        SubsystemHealthStore afterRefreshRestart = new SubsystemHealthStore(stateDir, 90, clock, LOG);
        Map<String, List<LaneMonthSeasonalSummary>> afterRefresh =
                afterRefreshRestart.queryLaneMonthlySeasonalSummaries(120, nyZone);
        assertEquals(0L, afterRefreshRestart.seasonalMonthDiskReadCount());
        assertEquals(92.0, afterRefresh.get("lane-1").get(0).quietGammaBgMedian(), 0.5);

        // Deleting a closed shard before restart prunes it from cache cleanly with 0 shard reads
        Files.delete(afterRefreshRestart.lanesRollupDir().resolve("2026-11" + SubsystemHealthStore.SHARD_EXT));
        SubsystemHealthStore afterDeleteRestart = new SubsystemHealthStore(stateDir, 90, clock, LOG);
        Map<String, List<LaneMonthSeasonalSummary>> afterDelete =
                afterDeleteRestart.queryLaneMonthlySeasonalSummaries(120, nyZone);
        assertEquals(0L, afterDeleteRestart.seasonalMonthDiskReadCount());
        assertEquals(1L, afterDeleteRestart.seasonalCacheDiskWriteCount());
        assertEquals(3, afterDelete.get("lane-1").size()); // 2025-07, 2026-07, 2026-12

        // Corrupt cache file fails safely during constructor and self-heals on next query
        Files.write(cacheFile, "not-a-valid-gzip-payload".getBytes(StandardCharsets.UTF_8));
        SubsystemHealthStore afterCorrupt = new SubsystemHealthStore(stateDir, 90, clock, LOG);
        assertEquals(0L, afterCorrupt.seasonalMonthDiskReadCount());
        Map<String, List<LaneMonthSeasonalSummary>> healed =
                afterCorrupt.queryLaneMonthlySeasonalSummaries(120, nyZone);
        assertEquals("Corrupt cache must fall back to reading remaining 2 closed shards",
                2L, afterCorrupt.seasonalMonthDiskReadCount());
        assertEquals(1L, afterCorrupt.seasonalCacheDiskWriteCount());
        assertSeasonalSummaryListsEqual(afterDelete.get("lane-1"), healed.get("lane-1"));

        // Symlinked cache file is rejected via NOFOLLOW_LINKS without reading target
        Path realTarget = tempFolder.newFile("external-seasonal-cache.json.gz").toPath();
        Files.copy(cacheFile, realTarget, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.delete(cacheFile);
        try {
            Files.createSymbolicLink(cacheFile, realTarget);
            SubsystemHealthStore afterSymlink = new SubsystemHealthStore(stateDir, 90, clock, LOG);
            Map<String, List<LaneMonthSeasonalSummary>> symlinkRebuild =
                    afterSymlink.queryLaneMonthlySeasonalSummaries(120, nyZone);
            assertEquals("Symlinked seasonal cache must be ignored and rebuilt from 2 closed shards",
                    2L, afterSymlink.seasonalMonthDiskReadCount());
            assertFalse("Atomic cache rewrite must replace symlink with regular file", Files.isSymbolicLink(cacheFile));
            assertTrue(Files.isRegularFile(cacheFile));
            assertSeasonalSummaryListsEqual(afterDelete.get("lane-1"), symlinkRebuild.get("lane-1"));
        } catch (UnsupportedOperationException | SecurityException | java.io.IOException ignored) {
            // Non-symlink OS environments skip symlink assertion.
        }
    }

    // =========================================================================
    // 9. Non-blocking SubsystemHealthManager.start() schedules initial eval asynchronously
    // =========================================================================
    @Test
    public void subsystemHealthManagerStartReturnsImmediatelyAndEvaluatesAsynchronously() throws Exception {
        Path stateDir = tempFolder.newFolder("seasonal-async-start").toPath();
        Thread callerThread = Thread.currentThread();
        AtomicBoolean armCallerCheck = new AtomicBoolean(false);
        AtomicBoolean evaluatedOnCallerThread = new AtomicBoolean(false);
        CountDownLatch bgEvalEntered = new CountDownLatch(1);
        CountDownLatch releaseBgEval = new CountDownLatch(1);

        Clock gatedClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                if (armCallerCheck.get() && Thread.currentThread() == callerThread) {
                    evaluatedOnCallerThread.set(true);
                }
                if ("OSCAR-subsystem-health".equals(Thread.currentThread().getName())
                        && bgEvalEntered.getCount() > 0) {
                    bgEvalEntered.countDown();
                    try {
                        releaseBgEval.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return NOW;
            }
        };

        SubsystemDiagnosticsConfig cfg = new SubsystemDiagnosticsConfig();
        cfg.backfillEnabled = false;
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null,
                new OSCARServiceConfig(),
                cfg,
                stateDir,
                new HostHealthStatusInspector(stateDir.resolve("missing-host.json"), gatedClock),
                new UpsStatusInspector(stateDir.resolve("missing-ups.json"), gatedClock),
                new GatewayTlsCertInspector(stateDir.resolve("missing-cert.pem"), gatedClock),
                new EquipmentDiagnosticAdvisorRegistry(),
                gatedClock,
                LOG,
                null
        );
        mgr.setSeasonalTimeZone(UTC);

        // Seed 1 closed month so the async evaluation has real rollup data to process
        List<LaneHourRollup> novRows = buildHourlyMonthRollups(
                YearMonth.of(2026, 11), UTC, "lane-1", "Lane01", "RAPISCAN_RPM",
                100.0, 105.0, 1.03, 1.05, false);
        mgr.getStore().mergeBackfilledMonthRollups("2026-11", novRows, List.of(), false, Set.of(), Set.of());
        assertNull("latestEvaluation must be null prior to start()", mgr.latestEvaluation());

        try {
            armCallerCheck.set(true);
            long startNs = System.nanoTime();
            mgr.start();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            armCallerCheck.set(false);

            assertFalse("start() must not run periodic evaluation synchronously on caller thread",
                    evaluatedOnCallerThread.get());
            assertTrue("start() must return promptly without waiting for evaluation (elapsed=" + elapsedMs + "ms)",
                    elapsedMs < 2_000L);
            assertTrue("Initial evaluation must start immediately on OSCAR-subsystem-health daemon thread",
                    bgEvalEntered.await(5, TimeUnit.SECONDS));
            assertNull("latestEvaluation must remain null until background evaluation completes",
                    mgr.latestEvaluation());

            releaseBgEval.countDown();

            long deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            EvaluationResult eval = null;
            while (System.nanoTime() < deadlineNs) {
                eval = mgr.latestEvaluation();
                if (eval != null) {
                    break;
                }
                Thread.sleep(15L);
            }
            assertNotNull("latestEvaluation must be populated asynchronously after start()", eval);
            assertNotNull(eval.fleetMatrix());
            assertEquals("Initial async evaluation must persist closed-month seasonal cache",
                    1L, mgr.getStore().seasonalCacheDiskWriteCount());
        } finally {
            releaseBgEval.countDown();
            mgr.requestStop();
            mgr.awaitStop(5, TimeUnit.SECONDS);
        }
    }

    private static void assertSeasonalSummaryListsEqual(
            List<LaneMonthSeasonalSummary> expected,
            List<LaneMonthSeasonalSummary> actual
    ) {
        assertNotNull(expected);
        assertNotNull(actual);
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            LaneMonthSeasonalSummary e = expected.get(i);
            LaneMonthSeasonalSummary a = actual.get(i);
            assertEquals(e.monthKey(), a.monthKey());
            assertEquals(e.year(), a.year());
            assertEquals(e.monthOfYear(), a.monthOfYear());
            assertEquals(e.laneUid(), a.laneUid());
            assertEquals(e.laneLabel(), a.laneLabel());
            assertEquals(e.equipmentFamily(), a.equipmentFamily());
            assertEquals(e.driverModel(), a.driverModel());
            assertEquals(e.operationalView(), a.operationalView());
            assertEquals(e.cleanHourCount(), a.cleanHourCount());
            assertEquals(e.gammaBgMedian(), a.gammaBgMedian());
            assertArrayEquals(e.gammaChannelMedians(), a.gammaChannelMedians(), 1e-9);
            assertEquals(e.quietHourCount(), a.quietHourCount());
            assertEquals(e.quietGammaBgMedian(), a.quietGammaBgMedian());
            assertEquals(e.quietGammaFanoMedian(), a.quietGammaFanoMedian());
            assertEquals(e.peakHourCount(), a.peakHourCount());
            assertEquals(e.peakGammaBgMedian(), a.peakGammaBgMedian());
            assertEquals(e.peakGammaFanoMedian(), a.peakGammaFanoMedian());
            assertEquals(e.peakToQuietDeltaPct(), a.peakToQuietDeltaPct());
            assertEquals(e.gammaFanoMedian(), a.gammaFanoMedian());
            assertEquals(e.worstChannelFanoMedian(), a.worstChannelFanoMedian());
            assertEquals(e.worstChannelIndex(), a.worstChannelIndex());
            assertEquals(e.neutronHourCount(), a.neutronHourCount());
            assertEquals(e.neutronBgMedian(), a.neutronBgMedian());
            assertEquals(e.neutronFanoMedian(), a.neutronFanoMedian());
        }
    }

    // =========================================================================
    // Test Helpers
    // =========================================================================

    private static EvaluationResult evaluateSeasonalOnly(
            Map<String, List<LaneMonthSeasonalSummary>> summaries,
            SubsystemDiagnosticsConfig cfg
    ) {
        return SubsystemHealthEvaluator.evaluate(
                Map.of(),
                Map.of(),
                List.of(),
                List.of(),
                List.of(),
                Map.of(),
                null,
                null,
                null,
                new EquipmentDiagnosticAdvisorRegistry(),
                new SubsystemAssessmentRegistry(),
                cfg,
                NOW,
                summaries,
                UTC
        );
    }

    private static DiagnosticIndicator findSeasonal(EvaluationResult res, String laneUid) {
        for (DiagnosticIndicator ind : res.indicators()) {
            if (DtcCode.DIAG_GAMMA_SEASONAL.code().equals(ind.dtcCode) && laneUid.equals(ind.targetUid)) {
                return ind;
            }
        }
        return null;
    }

    private static Map<String, List<LaneMonthSeasonalSummary>> buildFourLaneTwoYearDataset(
            double lane1Y2BaselineScale,
            double lane1Y1AmpMultiplier,
            double lane1Y2AmpMultiplier,
            double lane1Y1PeakFano,
            double lane1Y2PeakFano,
            String lane1Family
    ) {
        Map<String, List<LaneMonthSeasonalSummary>> out = new LinkedHashMap<>();
        for (int l = 1; l <= 4; l++) {
            String uid = "lane-" + l;
            String label = "Lane0" + l;
            String family = (l == 1) ? lane1Family : "RAPISCAN_RPM";
            List<LaneMonthSeasonalSummary> list = new ArrayList<>();
            for (int y = 2025; y <= 2026; y++) {
                double baseScale = (l == 1 && y == 2026) ? lane1Y2BaselineScale : 1.0;
                double ampMult = (l == 1) ? (y == 2026 ? lane1Y2AmpMultiplier : lane1Y1AmpMultiplier) : 1.0;
                double peakFano = (l == 1) ? (y == 2026 ? lane1Y2PeakFano : lane1Y1PeakFano) : 1.05;
                for (int m = 1; m <= 12; m++) {
                    // Nominal 10% seasonal peak-to-trough amplitude (halfAmp = 5.0 around 100 cps)
                    double halfAmp = 5.0 * ampMult;
                    double quiet = (100.0 + halfAmp * Math.cos(((m - 7.0) / 12.0) * 2.0 * Math.PI)) * baseScale;
                    double allClean = quiet * 1.01;
                    double peak = quiet * 1.04;
                    list.add(summary(YearMonth.of(y, m), uid, label, family,
                            allClean, quiet, peak, 1.04, peakFano));
                }
            }
            out.put(uid, list);
        }
        return out;
    }

    private static LaneMonthSeasonalSummary summary(
            YearMonth ym,
            String laneUid,
            String laneLabel,
            String family,
            double gammaBgMedian,
            double quietGammaBgMedian,
            double peakGammaBgMedian,
            double gammaFanoMedian,
            double peakGammaFanoMedian
    ) {
        double p2q = ((peakGammaBgMedian - quietGammaBgMedian) / quietGammaBgMedian) * 100.0;
        return new LaneMonthSeasonalSummary(
                ym.toString(),
                ym.getYear(),
                ym.getMonthValue(),
                laneUid,
                laneLabel,
                family,
                null,
                null,
                600,
                gammaBgMedian,
                new double[]{gammaBgMedian * 0.25, gammaBgMedian * 0.25, gammaBgMedian * 0.25, gammaBgMedian * 0.25},
                100,
                quietGammaBgMedian,
                gammaFanoMedian,
                125,
                peakGammaBgMedian,
                peakGammaFanoMedian,
                p2q,
                gammaFanoMedian,
                peakGammaFanoMedian,
                0,
                600,
                1.50,
                1.02
        );
    }

    private static List<LaneHourRollup> buildHourlyMonthRollups(
            YearMonth ym,
            ZoneId zone,
            String laneUid,
            String laneLabel,
            String family,
            double quietGamma,
            double peakGamma,
            double baseFano,
            double peakFano,
            boolean injectRainfallEvent
    ) {
        List<LaneHourRollup> rows = new ArrayList<>();
        double midGamma = (quietGamma + peakGamma) / 2.0;
        // 5 full consecutive local days (120 hours -> 20 quiet hours, 25 peak hours, well above thresholds)
        for (int day = 2; day <= 6; day++) {
            LocalDate ld = ym.atDay(day);
            for (int hr = 0; hr < 24; hr++) {
                ZonedDateTime zdt = ZonedDateTime.of(ld.getYear(), ld.getMonthValue(), ld.getDayOfMonth(),
                        hr, 0, 0, 0, zone);
                long epochSec = zdt.toInstant().getEpochSecond();
                // Ensure the UTC bucket stays inside this month shard
                if (!ym.toString().equals(SubsystemHealthStore.monthKey(epochSec))) {
                    continue;
                }
                double g;
                double fano;
                if (hr >= 2 && hr <= 5) {
                    g = quietGamma;
                    fano = baseFano;
                } else if (hr >= 12 && hr <= 16) {
                    g = peakGamma;
                    fano = peakFano;
                } else {
                    g = midGamma;
                    fano = baseFano;
                }
                // Optional 3-hour rainfall washout event on day 4 hours 8..10 (decays back by hr 11)
                if (injectRainfallEvent && day == 4) {
                    if (hr == 8) g = midGamma * 1.35;
                    else if (hr == 9) g = midGamma * 1.22;
                    else if (hr == 10) g = midGamma * 1.10;
                }
                rows.add(buildHourlyRollupsSingle(epochSec, laneUid, laneLabel, family, g, fano));
            }
        }
        return rows;
    }

    private static LaneHourRollup buildHourlyRollupsSingle(
            long epochSec,
            String laneUid,
            String laneLabel,
            String family,
            double gamma,
            double fano
    ) {
        LaneHourRollup r = new LaneHourRollup();
        r.bucketHourEpochSec = epochSec;
        r.bucketHourUtc = SubsystemHealthModels.hourIso(epochSec);
        r.laneUid = laneUid;
        r.laneLabel = laneLabel;
        r.equipmentFamily = family;
        r.gammaSampleCount = 3600;
        r.gammaBgMean = gamma;
        r.gammaBgP50 = gamma;
        r.gammaBgP95 = gamma * 1.03;
        r.gammaBgMin = gamma * 0.97;
        r.gammaBgMax = gamma * 1.04;
        r.gammaFanoRatio = fano;
        double ch = gamma / 4.0;
        r.gammaChannelMeans = new double[]{ch, ch, ch, ch};
        r.gammaChannelFano = new double[]{fano, fano, fano, fano};
        r.neutronSampleCount = 3600;
        r.neutronBgMean = 1.50;
        r.neutronFanoRatio = 1.02;
        return r;
    }
}
