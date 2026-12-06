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

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthEvaluator.EvaluationResult;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DisconnectEvent;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.TamperEvent;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRegistry;
import org.junit.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Monte Carlo Poisson ground-truth precision/recall verification suite for OSCAR's Layer 1
 * {@link SubsystemHealthEvaluator} diagnostic detectors ({@code ORNL/oscar#162}).
 *
 * <p>Simulates realistic low-count RPM physics across 8 deterministic seeds × 24 lanes × 90 days
 * (plus a dedicated 180-day slow PMT aging drift verification test):
 * <ul>
 *   <li>Low-count gamma channel baselines (20–35 cps/ch) and He-3 neutron tubes (0.4–1.0 nps/tube)
 *       with Knuth Poisson statistical draws and exact 3,600-sample hourly variance/Fano scaling;</li>
 *   <li>Environmental &amp; operational confounders applied across all 24 lanes: mild site-wide
 *       &plusmn;2.5% diurnal variation, site-wide +35% 3-hour rainfall radon washout with decay tail
 *       and flat neutron background, and synchronized 3-minute restart camera drops;</li>
 *   <li>9 injected ground-truth fault archetypes on lanes 1–8 + site network while lanes 9–24
 *       serve as 16 clean Poisson control lanes per seed (128 clean control lane-runs total).</li>
 * </ul>
 *
 * <p>Asserts &ge; 95% overall recall across all 9 archetypes, exactly {@code 0} false-positive
 * {@code CRITICAL} or {@code MAINTENANCE} alerts on clean control lanes across all seeds, and
 * total runtime strictly below the CI ceiling (&lt; 15s hard limit, &lt; 5s target).</p>
 */
public class MonteCarloSubsystemHealthVerifierTest {

    private static final long[] SEEDS = {101L, 202L, 303L, 404L, 505L, 606L, 707L, 808L};
    private static final int LANE_COUNT = 24;
    private static final int CONTROL_START_INDEX = 8; // lanes 0..7 planted faults, lanes 8..23 (16 lanes) clean controls
    private static final int SIM_DAYS = 90;
    private static final int HOURS_PER_DAY = 24;
    private static final int SIM_HOURS = SIM_DAYS * HOURS_PER_DAY;
    private static final long HARD_CI_CEILING_MS = 15_000L;

    private static final Instant EVAL_NOW = Instant.parse("2026-12-05T18:00:00Z");

    private static final List<DtcCode> TARGET_ARCHETYPES = List.of(
            DtcCode.DIAG_GAMMA_HIGH_REPEAT,
            DtcCode.DIAG_GAMMA_DRIFT,
            DtcCode.DIAG_GAMMA_HV_SHORT,
            DtcCode.DIAG_NEUTRON_CORONA,
            DtcCode.DIAG_GAMMA_DIURNAL,
            DtcCode.DIAG_GAMMA_ALIGNMENT,
            DtcCode.DIAG_TAMPER_FLAP,
            DtcCode.DIAG_CAM_OPTICS_OCR,
            DtcCode.DIAG_NET_CORRELATED_DROP
    );

    @Test
    public void verifiesPrecisionRecallAcrossEightSeedsTwentyFourLanesNinetyDays() {
        long wallStartNs = System.nanoTime();

        EquipmentDiagnosticAdvisorRegistry advisors = new EquipmentDiagnosticAdvisorRegistry();
        SubsystemAssessmentRegistry rules = new SubsystemAssessmentRegistry();
        SubsystemDiagnosticsConfig cfg = new SubsystemDiagnosticsConfig();

        int totalPlanted = 0;
        int totalDetected = 0;
        int totalControlCriticalOrMaintenanceFp = 0;
        int totalControlAdvisoryFp = 0;
        int seedsWithWeatherNotice = 0;
        Map<DtcCode, Integer> detectedByCode = new EnumMap<>(DtcCode.class);
        for (DtcCode code : TARGET_ARCHETYPES) {
            detectedByCode.put(code, 0);
        }
        List<String> controlFpDetails = new ArrayList<>();
        List<String> missedFaultDetails = new ArrayList<>();

        for (long seed : SEEDS) {
            SyntheticFleet fleet = generateNinetyDayFleet(seed, EVAL_NOW);
            EvaluationResult res = SubsystemHealthEvaluator.evaluate(
                    fleet.laneRollupsByUid,
                    Map.of(),
                    List.of(),
                    fleet.disconnectEvents,
                    fleet.tamperEvents,
                    Map.of(),
                    null,
                    null,
                    null,
                    advisors,
                    rules,
                    cfg,
                    EVAL_NOW,
                    Map.of(),
                    ZoneOffset.UTC
            );

            if (res.activeWeatherNotice() != null) {
                seedsWithWeatherNotice++;
            }

            // Index active indicators by (dtcCode, targetUid)
            Map<DtcCode, Set<String>> activeTargetsByCode = new EnumMap<>(DtcCode.class);
            for (DiagnosticIndicator ind : res.indicators()) {
                if (!IndicatorState.ACTIVE.name().equals(ind.state)) {
                    continue;
                }
                DtcCode dtc = parseDtcOrNull(ind.dtcCode);
                if (dtc != null) {
                    activeTargetsByCode.computeIfAbsent(dtc, k -> new HashSet<>()).add(ind.targetUid);
                }

                // Check clean control lanes for ANY false positives (ignoring INFO weather notice)
                if (fleet.controlLaneUids.contains(ind.targetUid)
                        && !DtcCode.DIAG_WEATHER_RAINFALL.code().equals(ind.dtcCode)) {
                    if (Severity.CRITICAL.name().equals(ind.severity)
                            || Severity.MAINTENANCE.name().equals(ind.severity)) {
                        totalControlCriticalOrMaintenanceFp++;
                        controlFpDetails.add("seed=" + seed + " lane=" + ind.targetUid
                                + " dtc=" + ind.dtcCode + " sev=" + ind.severity + " obs=" + ind.observedText);
                    } else if (Severity.ADVISORY.name().equals(ind.severity)) {
                        totalControlAdvisoryFp++;
                    }
                }
            }

            // Score recall on all 9 planted ground-truth faults for this seed
            for (PlantedFault pf : fleet.plantedFaults) {
                totalPlanted++;
                Set<String> targets = activeTargetsByCode.getOrDefault(pf.expectedDtc, Set.of());
                boolean matched = pf.expectedTargetUid == null
                        ? !targets.isEmpty()
                        : targets.contains(pf.expectedTargetUid);
                if (matched) {
                    totalDetected++;
                    detectedByCode.merge(pf.expectedDtc, 1, Integer::sum);
                } else {
                    missedFaultDetails.add("seed=" + seed + " missed " + pf.expectedDtc.code()
                            + " on " + pf.expectedTargetUid);
                }
            }
        }

        long elapsedMs = (System.nanoTime() - wallStartNs) / 1_000_000L;
        double recallPct = totalPlanted > 0 ? (100.0 * totalDetected) / totalPlanted : 0.0;

        System.out.printf(Locale.US,
                "[MonteCarloVerifier-90d] seeds=%d lanes=%d days=%d planted=%d detected=%d recall=%.2f%% "
                        + "controlCritMaintFP=%d controlAdvisoryFP=%d weatherNotices=%d/%d elapsedMs=%d%n",
                SEEDS.length, LANE_COUNT, SIM_DAYS, totalPlanted, totalDetected, recallPct,
                totalControlCriticalOrMaintenanceFp, totalControlAdvisoryFp,
                seedsWithWeatherNotice, SEEDS.length, elapsedMs);

        assertEquals(
                "Zero false-positive CRITICAL or MAINTENANCE alerts permitted on clean Poisson control lanes; found: "
                        + controlFpDetails,
                0,
                totalControlCriticalOrMaintenanceFp
        );
        assertTrue(
                String.format(Locale.US, "Overall recall %.2f%% (%d/%d) below 95.0%% floor; misses: %s",
                        recallPct, totalDetected, totalPlanted, missedFaultDetails),
                recallPct >= 95.0
        );
        for (DtcCode code : TARGET_ARCHETYPES) {
            int hits = detectedByCode.getOrDefault(code, 0);
            assertTrue("Archetype " + code.code() + " detected in only " + hits + "/" + SEEDS.length + " seeds",
                    hits >= SEEDS.length - 1);
        }
        assertEquals("Site-wide rainfall washout must be classified as weather notice on every seed",
                SEEDS.length, seedsWithWeatherNotice);
        assertTrue("Monte Carlo verification took " + elapsedMs + " ms (hard CI ceiling < " + HARD_CI_CEILING_MS + " ms)",
                elapsedMs < HARD_CI_CEILING_MS);
    }

    @Test
    public void verifies180DaySlowPmtAgingDriftWithZeroControlFalsePositives() {
        long wallStartNs = System.nanoTime();
        int days = 180;
        int hours = days * HOURS_PER_DAY;
        Random rng = new Random(90909L);

        long endHourEpoch = (EVAL_NOW.getEpochSecond() / 3600L) * 3600L;
        long startHourEpoch = endHourEpoch - (long) (hours - 1) * 3600L;

        // 3 site-wide rainfall washout events across 180 days (days 40, 110, 178)
        Set<Integer> rainStartHours = Set.of(40 * 24 + 8, 110 * 24 + 10, 178 * 24 + 6);

        Map<String, List<LaneHourRollup>> laneRollupsByUid = new LinkedHashMap<>();
        Set<String> controlLaneUids = new HashSet<>();
        String driftLaneUid = laneUid(0);

        for (int l = 0; l < LANE_COUNT; l++) {
            String uid = laneUid(l);
            String label = laneLabel(l);
            if (l > 0) {
                controlLaneUids.add(uid);
            }
            // Each calibrated portal lane sits in 22-34 cps/ch gamma and 0.45-0.95 nps/tube neutron,
            // with its 4 sibling detectors gain-matched within realistic ±3% calibration tolerance.
            double laneBaseG = 22.0 + rng.nextDouble() * 12.0;
            double laneBaseN = 0.45 + rng.nextDouble() * 0.50;
            double[] baseGammaCh = new double[4];
            double[] baseNeutronCh = new double[4];
            for (int c = 0; c < 4; c++) {
                baseGammaCh[c] = laneBaseG * (0.97 + rng.nextDouble() * 0.06);
                baseNeutronCh[c] = laneBaseN * (0.96 + rng.nextDouble() * 0.08);
            }

            List<LaneHourRollup> series = new ArrayList<>(hours);
            for (int h = 0; h < hours; h++) {
                long epoch = startHourEpoch + (long) h * 3600L;
                int utcHour = Instant.ofEpochSecond(epoch).atOffset(ZoneOffset.UTC).getHour();
                double siteDiurnal = 1.0 + 0.025 * Math.cos(((utcHour - 16.0) / 24.0) * 2.0 * Math.PI);
                double rainMult = rainfallMultiplier(h, rainStartHours);
                // Gradual linear +12% PMT gain aging ramp across 180 days on lane 0 ONLY
                double driftMult = (l == 0) ? (1.0 + 0.12 * ((double) h / (double) (hours - 1))) : 1.0;

                LaneHourRollup r = synthesizeCleanPoissonHour(
                        rng, uid, label, epoch, baseGammaCh, baseNeutronCh,
                        siteDiurnal * rainMult * driftMult, 1.0, false);
                series.add(r);
            }
            laneRollupsByUid.put(uid, series);
        }

        EvaluationResult res = SubsystemHealthEvaluator.evaluate(
                laneRollupsByUid,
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
                new SubsystemDiagnosticsConfig(),
                EVAL_NOW,
                Map.of(),
                ZoneOffset.UTC
        );

        long elapsedMs = (System.nanoTime() - wallStartNs) / 1_000_000L;

        DiagnosticIndicator driftIndicator = null;
        int controlCritMaintFp = 0;
        List<String> fpList = new ArrayList<>();
        for (DiagnosticIndicator ind : res.indicators()) {
            if (!IndicatorState.ACTIVE.name().equals(ind.state)) continue;
            if (driftLaneUid.equals(ind.targetUid) && DtcCode.DIAG_GAMMA_DRIFT.code().equals(ind.dtcCode)) {
                driftIndicator = ind;
            }
            if (controlLaneUids.contains(ind.targetUid)
                    && !DtcCode.DIAG_WEATHER_RAINFALL.code().equals(ind.dtcCode)
                    && (Severity.CRITICAL.name().equals(ind.severity) || Severity.MAINTENANCE.name().equals(ind.severity))) {
                controlCritMaintFp++;
                fpList.add(ind.targetUid + ":" + ind.dtcCode + ":" + ind.severity);
            }
        }

        System.out.printf(Locale.US,
                "[MonteCarloVerifier-180dSlowDrift] lanes=%d days=%d slowDriftDetected=%s controlCritMaintFP=%d elapsedMs=%d%n",
                LANE_COUNT, days, driftIndicator != null, controlCritMaintFp, elapsedMs);

        assertNotNull("180-day linear +12% PMT aging ramp must trigger DIAG-GAMMA-DRIFT on lane-01", driftIndicator);
        assertEquals(Boolean.TRUE, driftIndicator.metrics.get("longTermSlowRamp"));
        assertEquals("Zero CRITICAL/MAINTENANCE FPs allowed across 23 control lanes in 180d run: " + fpList,
                0, controlCritMaintFp);
        assertTrue("180-day slow-drift verification took " + elapsedMs + " ms (ceiling < 10000 ms)",
                elapsedMs < 10_000L);
    }

    private record PlantedFault(DtcCode expectedDtc, String expectedTargetUid) {}

    private record SyntheticFleet(
            Map<String, List<LaneHourRollup>> laneRollupsByUid,
            List<DisconnectEvent> disconnectEvents,
            List<TamperEvent> tamperEvents,
            List<PlantedFault> plantedFaults,
            Set<String> controlLaneUids
    ) {}

    private static SyntheticFleet generateNinetyDayFleet(long seed, Instant evalNow) {
        Random rng = new Random(seed);
        long endHourEpoch = (evalNow.getEpochSecond() / 3600L) * 3600L;
        long startHourEpoch = endHourEpoch - (long) (SIM_HOURS - 1) * 3600L;

        // Two site-wide +35% 3-hour rainfall washouts: historical (day 60) and recent (starts 7h before evalNow,
        // decaying cleanly within trailing 6h banner window)
        int recentRainStart = SIM_HOURS - 7;
        Set<Integer> rainStartHours = Set.of(60 * 24 + 9, recentRainStart);
        // Synchronized 3-minute restart camera drop across ALL 24 lanes 15h before evalNow
        int syncRestartHour = SIM_HOURS - 15;

        Map<String, List<LaneHourRollup>> laneRollupsByUid = new LinkedHashMap<>();
        List<DisconnectEvent> disconnectEvents = new ArrayList<>();
        List<TamperEvent> tamperEvents = new ArrayList<>();
        Set<String> controlLaneUids = new HashSet<>();

        // Planted ground-truth fault mapping (lanes 0..7 + site-wide correlated network drop)
        List<PlantedFault> plantedFaults = List.of(
                new PlantedFault(DtcCode.DIAG_GAMMA_HIGH_REPEAT, laneUid(0)),
                new PlantedFault(DtcCode.DIAG_GAMMA_DRIFT, laneUid(1)),
                new PlantedFault(DtcCode.DIAG_GAMMA_HV_SHORT, laneUid(2)),
                new PlantedFault(DtcCode.DIAG_NEUTRON_CORONA, laneUid(3)),
                new PlantedFault(DtcCode.DIAG_GAMMA_DIURNAL, laneUid(4)),
                new PlantedFault(DtcCode.DIAG_GAMMA_ALIGNMENT, laneUid(5)),
                new PlantedFault(DtcCode.DIAG_TAMPER_FLAP, laneUid(6)),
                new PlantedFault(DtcCode.DIAG_CAM_OPTICS_OCR, laneUid(7)),
                new PlantedFault(DtcCode.DIAG_NET_CORRELATED_DROP, null)
        );

        for (int l = 0; l < LANE_COUNT; l++) {
            String uid = laneUid(l);
            String label = laneLabel(l);
            if (l >= CONTROL_START_INDEX) {
                controlLaneUids.add(uid);
            }

            // Realistic low-count gamma (20-35 cps/ch) and He-3 neutron (0.4-1.0 nps/tube) per lane,
            // with sibling channels gain-matched within realistic ±3% calibration tolerance.
            double laneBaseG = 20.0 + rng.nextDouble() * 15.0;
            double laneBaseN = 0.40 + rng.nextDouble() * 0.60;
            double[] baseGammaCh = new double[4];
            double[] baseNeutronCh = new double[4];
            for (int c = 0; c < 4; c++) {
                baseGammaCh[c] = laneBaseG * (0.97 + rng.nextDouble() * 0.06);
                baseNeutronCh[c] = laneBaseN * (0.96 + rng.nextDouble() * 0.08);
            }

            List<LaneHourRollup> series = new ArrayList<>(SIM_HOURS);
            for (int h = 0; h < SIM_HOURS; h++) {
                long epoch = startHourEpoch + (long) h * 3600L;
                int utcHour = Instant.ofEpochSecond(epoch).atOffset(ZoneOffset.UTC).getHour();
                int hoursAgo = (SIM_HOURS - 1) - h;

                // Mild ±2.5% site-wide diurnal variation + site-wide +35% 3h rainfall washout
                double siteDiurnal = 1.0 + 0.025 * Math.cos(((utcHour - 16.0) / 24.0) * 2.0 * Math.PI);
                double rainMult = rainfallMultiplier(h, rainStartHours);
                double gammaMult = siteDiurnal * rainMult;

                // Archetype 2 (lane 1): DIAG-GAMMA-DRIFT (+28% sustained step shift over last 5 days)
                if (l == 1 && hoursAgo < 120) {
                    gammaMult *= 1.28;
                }

                // Archetype 5 (lane 4): DIAG-GAMMA-DIURNAL (±30% daily oscillation over last 7 days)
                if (l == 4 && hoursAgo < 168) {
                    gammaMult = rainMult * (1.0 + 0.30 * Math.cos(((utcHour - 16.0) / 24.0) * 2.0 * Math.PI));
                }

                boolean activeShortWindow = hoursAgo < 168;
                LaneHourRollup r = synthesizeCleanPoissonHour(
                        rng, uid, label, epoch, baseGammaCh, baseNeutronCh,
                        gammaMult, 1.0, activeShortWindow);

                // Synchronized 3-minute restart camera drop across ALL 24 lanes (confounder!)
                if (h == syncRestartHour) {
                    r.cameraDisconnectCount += 1;
                    r.cameraOfflineSeconds += 180;
                }

                // Archetype 1 (lane 0): DIAG-GAMMA-HIGH-REPEAT (7 non-rainfall GH faults in 7d, shift hours 10..14 UTC)
                if (l == 0 && hoursAgo >= 24 && hoursAgo < 168 && rainMult <= 1.01
                        && utcHour == 12) {
                    r.gammaHighCount = 1;
                }

                // Archetype 3 (lane 2): DIAG-GAMMA-HV-SHORT (HV arcing on channel 2 for last 14 hours)
                if (l == 2 && hoursAgo < 14) {
                    double chMean = r.gammaChannelMeans[1];
                    r.gammaChannelFano[1] = 8.5 + rng.nextDouble() * 3.0;
                    r.gammaChannelBidirectionalSpikes[1] = 4;
                    r.gammaChannelMax[1] = chMean * 2.2;
                    r.gammaChannelMin[1] = Math.max(0.0, chMean * 0.25);
                    r.gammaFanoRatio = 4.5 + rng.nextDouble() * 1.5;
                }

                // Archetype 4 (lane 3): DIAG-NEUTRON-CORONA (single-channel He-3 spike bursts on ch 3 across 5 hours in 7d)
                if (l == 3 && hoursAgo < 140 && (hoursAgo == 18 || hoursAgo == 42 || hoursAgo == 66 || hoursAgo == 90 || hoursAgo == 114)) {
                    r.neutronChannelSpikes[2] = 2;
                    r.neutronChannelMax[2] = 15.0 + rng.nextDouble() * 6.0;
                }

                // Archetype 6 (lane 5): DIAG-GAMMA-ALIGNMENT (ch 0 drops -34% below siblings for last 20 hours)
                if (l == 5 && hoursAgo < 20) {
                    double orig = r.gammaChannelMeans[0];
                    r.gammaChannelMeans[0] = orig * 0.66;
                    r.gammaChannelMin[0] = Math.max(0.0, r.gammaChannelMeans[0] - 3.0);
                    r.gammaChannelMax[0] = r.gammaChannelMeans[0] + 3.0;
                    r.gammaBgMean = r.gammaChannelMeans[0] + r.gammaChannelMeans[1]
                            + r.gammaChannelMeans[2] + r.gammaChannelMeans[3];
                }

                // Archetype 7 (lane 6): DIAG-TAMPER-FLAP (9 short-dwell tamper transitions in last 24h)
                if (l == 6 && hoursAgo >= 2 && hoursAgo <= 10) {
                    r.tamperTransitionCount = 1;
                    r.tamperActiveSeconds = 6;
                    r.tamperMedianDwellSec = 6.0;
                    tamperEvents.add(new TamperEvent(epoch * 1000L + 15_000L, uid, label, 6L));
                }

                // Archetype 8 (lane 7): DIAG-CAM-OPTICS-OCR (isolated RTSP churn + OCR P50 drop in last 24h)
                if (l == 7) {
                    if (hoursAgo < 24) {
                        if (hoursAgo % 2 == 0) {
                            r.cameraDisconnectCount += 1;
                            r.cameraOfflineSeconds += 160;
                        }
                        r.ocrAttemptCount = 6;
                        r.ocrConfidenceP50 = 0.52 + rng.nextDouble() * 0.04;
                    } else if (hoursAgo < 168) {
                        r.ocrAttemptCount = 6;
                        r.ocrConfidenceP50 = 0.88 + rng.nextDouble() * 0.03;
                    }
                }

                series.add(r);
            }
            laneRollupsByUid.put(uid, series);
        }

        // Archetype 9 (site network): DIAG-NET-CORRELATED-DROP (5 lanes drop within 1.2s, 4h before evalNow)
        long outageBaseMs = evalNow.minusSeconds(4L * 3600L).toEpochMilli();
        for (int i = 0; i < 5; i++) {
            // Use fault-injected lanes 0..4 so control lanes remain untouched
            disconnectEvents.add(new DisconnectEvent(
                    outageBaseMs + i * 250L,
                    laneUid(i),
                    laneLabel(i),
                    45L
            ));
        }

        return new SyntheticFleet(laneRollupsByUid, disconnectEvents, tamperEvents, plantedFaults, controlLaneUids);
    }

    /**
     * Synthesizes one realistic clean Poisson hourly rollup for a 4-gamma / 4-neutron portal lane.
     * Uses Knuth Poisson sampling for occupancy counts, alarms, and active-window 1-Hz sub-samples,
     * paired with exact N=3600 sample-sum Poisson statistics and exact extreme-value bounds.
     */
    private static LaneHourRollup synthesizeCleanPoissonHour(
            Random rng,
            String laneUid,
            String laneLabel,
            long bucketHourEpochSec,
            double[] baseGammaCh,
            double[] baseNeutronCh,
            double gammaMultiplier,
            double neutronMultiplier,
            boolean detailedShortWindow
    ) {
        LaneHourRollup r = new LaneHourRollup();
        r.bucketHourEpochSec = bucketHourEpochSec;
        r.bucketHourUtc = SubsystemHealthModels.hourIso(bucketHourEpochSec);
        r.laneUid = laneUid;
        r.laneLabel = laneLabel;
        r.equipmentFamily = "RAPISCAN_RPM";
        r.driverModel = "RapiscanRPM";

        final int samples = 3600;
        r.gammaSampleCount = samples;
        r.neutronSampleCount = samples;

        r.gammaChannelMeans = new double[4];
        r.gammaChannelFano = new double[4];
        r.gammaChannelMin = new double[4];
        r.gammaChannelMax = new double[4];
        r.gammaChannelBidirectionalSpikes = new int[4];

        r.neutronChannelMeans = new double[4];
        r.neutronChannelMax = new double[4];
        r.neutronChannelSpikes = new int[4];

        double grossGammaMean = 0.0;
        double grossNeutronMean = 0.0;
        double fanoSumG = 0.0;

        // Exact N=3600 sample Fano std dev = sqrt(2 / (N - 1)) ≈ 0.02357 for pure Poisson
        final double fanoStdDev = Math.sqrt(2.0 / (samples - 1.0));

        for (int c = 0; c < 4; c++) {
            double lamG = Math.max(5.0, baseGammaCh[c] * gammaMultiplier);
            double totalG = sampleLargePoisson(rng, lamG * samples);
            double meanG = totalG / samples;
            double chFanoG = Math.max(0.75, 1.0 + fanoStdDev * rng.nextGaussian());
            double sdG = Math.sqrt(Math.max(1.0, meanG * chFanoG));
            // 3600-sample Gaussian/Poisson extreme excursion is ~3.5 sigma
            double gMax = meanG + 3.4 * sdG;
            double gMin = Math.max(0.0, meanG - 3.4 * sdG);

            r.gammaChannelMeans[c] = meanG;
            r.gammaChannelFano[c] = chFanoG;
            r.gammaChannelMax[c] = gMax;
            r.gammaChannelMin[c] = gMin;
            grossGammaMean += meanG;
            fanoSumG += chFanoG;

            double lamN = Math.max(0.1, baseNeutronCh[c] * neutronMultiplier);
            double totalN = sampleLargePoisson(rng, lamN * samples);
            double meanN = totalN / samples;
            int nMax;
            if (detailedShortWindow) {
                // Draw 16 genuine Knuth Poisson 1-Hz ticks + exact 3584-tick Poisson maximum
                int maxDraw = 0;
                for (int k = 0; k < 16; k++) {
                    int tick = samplePoissonKnuth(rng, lamN);
                    if (tick > maxDraw) maxDraw = tick;
                }
                int tailMax = samplePoissonMaxOverN(rng, lamN, samples - 16);
                nMax = Math.max(maxDraw, tailMax);
            } else {
                nMax = samplePoissonMaxOverN(rng, lamN, samples);
            }
            r.neutronChannelMeans[c] = meanN;
            r.neutronChannelMax[c] = (double) nMax;
            grossNeutronMean += meanN;
        }

        r.gammaBgMean = grossGammaMean;
        r.gammaFanoRatio = fanoSumG / 4.0;
        r.gammaBgVariance = Math.max(1.0, grossGammaMean * r.gammaFanoRatio);
        double gammaSd = Math.sqrt(r.gammaBgVariance);
        r.gammaBgMin = Math.max(0.0, grossGammaMean - 3.4 * gammaSd);
        r.gammaBgMax = grossGammaMean + 3.4 * gammaSd;

        r.neutronBgMean = grossNeutronMean;
        r.neutronFanoRatio = Math.max(0.75, 1.0 + fanoStdDev * rng.nextGaussian());
        r.neutronBgVariance = Math.max(0.1, grossNeutronMean * r.neutronFanoRatio);

        // Normal clean operational traffic via Knuth Poisson draws
        int occ = Math.max(1, samplePoissonKnuth(rng, 18.0));
        r.occupancyCount = occ;
        r.gammaAlarmCount = samplePoissonKnuth(rng, occ * 0.005); // ~0.5% benign NORM alarm rate
        r.speedSampleCount = occ;
        r.speedModeKph = 7.0;
        r.speedAbove8KphCount = samplePoissonKnuth(rng, occ * 0.12);
        return r;
    }

    /**
     * Exact Knuth Poisson sampler for small-to-moderate lambda ({@code lambda <= 30}).
     */
    private static int samplePoissonKnuth(Random rng, double lambda) {
        if (lambda <= 0.0) {
            return 0;
        }
        double limit = Math.exp(-lambda);
        int k = 0;
        double p = 1.0;
        do {
            k++;
            p *= rng.nextDouble();
        } while (p > limit);
        return k - 1;
    }

    /**
     * Exact-mean/exact-variance Poisson draw for large lambda ({@code N * lambda >= 1000}).
     */
    private static double sampleLargePoisson(Random rng, double lambda) {
        if (lambda < 30.0) {
            return samplePoissonKnuth(rng, lambda);
        }
        return Math.max(0.0, Math.round(lambda + Math.sqrt(lambda) * rng.nextGaussian()));
    }

    /**
     * Draws the exact distribution of {@code max(X_1, ..., X_n)} where {@code X_i ~ Poisson(lambda)}
     * via inverse transform of {@code F(k)^n}. For {@code lambda in [0.4, 1.0]} and {@code n = 3600},
     * clean neutron tubes naturally peak around 4–7 nps without tripping corona thresholds.
     */
    private static int samplePoissonMaxOverN(Random rng, double lambda, int n) {
        double u = rng.nextDouble();
        // Target single-sample CDF F(k) >= u^(1/n)
        double targetCdf = Math.pow(Math.max(1e-12, u), 1.0 / (double) n);
        double term = Math.exp(-lambda);
        double cdf = term;
        int k = 0;
        while (cdf < targetCdf && k < 25) {
            k++;
            term = term * lambda / (double) k;
            cdf += term;
        }
        return k;
    }

    /**
     * Realistic site-wide +35% 3-hour rainfall radon washout with exponential Pb-214 decay tail.
     */
    private static double rainfallMultiplier(int hourIndex, Set<Integer> rainStartHours) {
        for (int start : rainStartHours) {
            int dt = hourIndex - start;
            if (dt == 0) return 1.35;
            if (dt == 1) return 1.24;
            if (dt == 2) return 1.16;
            if (dt == 3) return 1.08;
        }
        return 1.0;
    }

    private static String laneUid(int idx) {
        return String.format(Locale.ROOT, "urn:osh:system:lane:mc-%02d", idx + 1);
    }

    private static String laneLabel(int idx) {
        return String.format(Locale.ROOT, "MC-Lane-%02d", idx + 1);
    }

    private static DtcCode parseDtcOrNull(String code) {
        if (code == null) return null;
        for (DtcCode c : DtcCode.values()) {
            if (c.code().equals(code)) {
                return c;
            }
        }
        return null;
    }
}
