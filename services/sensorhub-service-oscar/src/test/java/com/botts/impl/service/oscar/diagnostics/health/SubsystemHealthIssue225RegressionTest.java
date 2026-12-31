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
import com.botts.impl.service.oscar.diagnostics.GatewayTlsCertInspector.GatewayTlsStatus;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector;
import com.botts.impl.service.oscar.diagnostics.health.HostHealthStatusInspector.HostHealthStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthEvaluator.EvaluationResult;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AckMetadata;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DisconnectEvent;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.FleetMatrixRow;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileUnitSummary;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.advisor.AdvisorGuidance;
import com.botts.impl.service.oscar.diagnostics.health.advisor.AspectDiagnosticAdvisor;
import com.botts.impl.service.oscar.diagnostics.health.advisor.DiagnosticContext;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.advisor.GenericEquipmentDiagnosticAdvisor;
import com.botts.impl.service.oscar.diagnostics.health.advisor.RapiscanDiagnosticAdvisor;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rules.BuiltInRuleHelpers;
import com.botts.impl.service.oscar.diagnostics.health.rules.HostStorageThermalRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Targeted regression suite for all six Predictive Subsystem Health findings in {@code ORNL/oscar#225}:
 * <ol>
 *   <li>Healthy Linux NIC software {@code rx_dropped} filtering in {@code NetworkCorrelatedOutageRule}.</li>
 *   <li>Post-cleanup stale 30-day OLS disk projection suppression in {@code HostStorageThermalRule}.</li>
 *   <li>Intel turbo ceiling tick temperature gating in {@code HostStorageThermalRule}.</li>
 *   <li>Active-trigger {@code currentRateMetric} calculation &amp; Smart Re-Arming for {@code staleBackup}/{@code tlsExpiry}.</li>
 *   <li>Peer-normalized slow-ramp drift metrics ({@code peerBaselineMean}/{@code peerRecentMean}), unambiguous copy, and upward-drift shielding-cause omission.</li>
 *   <li>Offline / historical lane &amp; mobile target label resolution across indicators, fleetMatrix, mobileUnits, trends, and analytics.</li>
 * </ol>
 */
public class SubsystemHealthIssue225RegressionTest {

    private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");
    private static final EquipmentDiagnosticAdvisorRegistry ADVISOR_REGISTRY = new EquipmentDiagnosticAdvisorRegistry();
    private static final SubsystemDiagnosticsConfig DEFAULT_CFG = new SubsystemDiagnosticsConfig();

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    // =========================================================================
    // Finding 1: NetworkCorrelatedOutageRule benign Linux rx_dropped filtering
    // =========================================================================

    @Test
    public void finding1_healthyLinuxNicRxDroppedDoesNotFalseFireWhileCorrelatedOrCatastrophicDropsStillTrigger() {
        long endHour = NOW.getEpochSecond();
        HostHealthStatus healthySnap = healthyHostSnap(45.5, 0.0, 52.0, 1000, false, null);

        // 1a. Live Ubuntu fixture: ~60,000/day benign kernel multicast/broadcast rx_dropped (~2,500/hr)
        //     with 0 hardware RX/TX errors, 0 carrier flaps, 1000 Mbps link, and 0 correlated bursts -> NO alert.
        List<HostHourRollup> ubuntuBenign24h = new ArrayList<>();
        for (int h = 23; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.nicLinkSpeedMbps = 1000;
            hr.nicRxTxErrorsDelta = 0L;
            hr.nicRxDroppedDelta = 2_500L;
            hr.nicCarrierChangesDelta = 0L;
            ubuntuBenign24h.add(hr);
        }
        EvaluationResult ubuntuRes = evaluate(Map.of(), Map.of(), ubuntuBenign24h, List.of(), List.of(),
                Map.of(), healthySnap, null, DEFAULT_CFG);
        assertNull("Healthy Linux NIC with ~60k/day benign rx_dropped must NOT fire DIAG-NET-CORRELATED-DROP",
                findDtc(ubuntuRes, DtcCode.DIAG_NET_CORRELATED_DROP));

        // 1b. Even a noisy 24h LAN averaging ~20,834 drops/hr (500,016/day spread evenly below 50k/hr)
        //     with 0 hardware errors and 0 correlated lane bursts must NOT fire standalone.
        List<HostHourRollup> noisyEvenLan = new ArrayList<>();
        for (int h = 23; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.nicLinkSpeedMbps = 1000;
            hr.nicRxDroppedDelta = 20_834L;
            noisyEvenLan.add(hr);
        }
        assertNull("Evenly distributed software rx_dropped without high-drop hours must NOT fire standalone",
                findDtc(evaluate(Map.of(), Map.of(), noisyEvenLan, List.of(), List.of(),
                        Map.of(), healthySnap, null, DEFAULT_CFG), DtcCode.DIAG_NET_CORRELATED_DROP));

        // 1c. Genuine multi-hour catastrophic RX drop flood: 3 hours x 200,000 drops/hr = 600,000 drops -> FIRES!
        List<HostHourRollup> sustainedFlood = new ArrayList<>();
        for (int h = 3; h >= 1; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.nicLinkSpeedMbps = 1000;
            hr.nicRxDroppedDelta = 200_000L;
            sustainedFlood.add(hr);
        }
        DiagnosticIndicator floodInd = findDtc(
                evaluate(Map.of(), Map.of(), sustainedFlood, List.of(), List.of(),
                        Map.of(), healthySnap, null, DEFAULT_CFG),
                DtcCode.DIAG_NET_CORRELATED_DROP);
        assertNotNull("Sustained multi-hour >=500k RX drop flood must fire DIAG-NET-CORRELATED-DROP", floodInd);
        assertEquals(Severity.MAINTENANCE.name(), floodInd.severity);
        assertTrue(floodInd.observedText.contains("600000 sustained RX packet drops in 24h"));

        // 1d. Single-hour extreme flood (>=500,000 drops in 1h) -> FIRES!
        HostHourRollup singleHourFlood = new HostHourRollup();
        singleHourFlood.bucketHourEpochSec = endHour - 3600L;
        singleHourFlood.nicLinkSpeedMbps = 1000;
        singleHourFlood.nicRxDroppedDelta = 550_000L;
        DiagnosticIndicator singleFloodInd = findDtc(
                evaluate(Map.of(), Map.of(), List.of(singleHourFlood), List.of(), List.of(),
                        Map.of(), healthySnap, null, DEFAULT_CFG),
                DtcCode.DIAG_NET_CORRELATED_DROP);
        assertNotNull("Single-hour >=500k catastrophic drop flood must fire", singleFloodInd);
        assertTrue(singleFloodInd.observedText.contains("550000 sustained RX packet drops in 24h"));

        // 1e. Moderate RX drops (250) correlated with physical NIC hardware errors (120) -> includes BOTH causes!
        HostHourRollup hwPlusDrops = new HostHourRollup();
        hwPlusDrops.bucketHourEpochSec = endHour - 3600L;
        hwPlusDrops.nicLinkSpeedMbps = 1000;
        hwPlusDrops.nicRxTxErrorsDelta = 120L;
        hwPlusDrops.nicRxDroppedDelta = 250L;
        DiagnosticIndicator hwPlusInd = findDtc(
                evaluate(Map.of(), Map.of(), List.of(hwPlusDrops), List.of(), List.of(),
                        Map.of(), healthySnap, null, DEFAULT_CFG),
                DtcCode.DIAG_NET_CORRELATED_DROP);
        assertNotNull(hwPlusInd);
        assertTrue(hwPlusInd.observedText.contains("120 hardware RX/TX errors in 24h"));
        assertTrue(hwPlusInd.observedText.contains("250 sustained RX packet drops in 24h"));

        // 1f. Moderate RX drops (150) correlated with 3-lane outage burst -> CRITICAL with RX drop wording!
        long burstMs = NOW.minusSeconds(1800).toEpochMilli();
        List<DisconnectEvent> burst = List.of(
                new DisconnectEvent(burstMs, "urn:osh:system:lane:lane-01", "Lane01", 30),
                new DisconnectEvent(burstMs + 300, "urn:osh:system:lane:lane-02", "Lane02", 30),
                new DisconnectEvent(burstMs + 600, "urn:osh:system:lane:lane-03", "Lane03", 30)
        );
        HostHourRollup burstDrops = new HostHourRollup();
        burstDrops.bucketHourEpochSec = endHour - 3600L;
        burstDrops.nicLinkSpeedMbps = 1000;
        burstDrops.nicRxDroppedDelta = 150L;
        DiagnosticIndicator burstInd = findDtc(
                evaluate(Map.of(), Map.of(), List.of(burstDrops), burst, List.of(),
                        Map.of(), healthySnap, null, DEFAULT_CFG),
                DtcCode.DIAG_NET_CORRELATED_DROP);
        assertNotNull(burstInd);
        assertEquals(Severity.CRITICAL.name(), burstInd.severity);
        assertTrue(burstInd.observedText.contains("150 sustained RX packet drops in 24h"));

        // 1g. Configurable scaling via nicErrors24hThreshold=200 raises standalone floor to 1,000,000.
        SubsystemDiagnosticsConfig raisedCfg = new SubsystemDiagnosticsConfig();
        raisedCfg.ruleParameterOverridesJson =
                "{\"" + BuiltinSubsystemAssessmentRules.RULE_NET_CORRELATED_DROP + "\":{\"nicErrors24hThreshold\":200}}";
        assertNull("600k drops must stay below scaled 1,000,000 floor when nicErrors24hThreshold=200",
                findDtc(evaluate(Map.of(), Map.of(), sustainedFlood, List.of(), List.of(),
                        Map.of(), healthySnap, null, raisedCfg), DtcCode.DIAG_NET_CORRELATED_DROP));
        List<HostHourRollup> millionFlood = new ArrayList<>();
        for (int h = 3; h >= 1; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.nicLinkSpeedMbps = 1000;
            hr.nicRxDroppedDelta = 350_000L; // 1,050,000 over 3 hours >= 1,000,000 scaled floor
            millionFlood.add(hr);
        }
        assertNotNull("1,050,000 drops across 3h must fire even when nicErrors24hThreshold=200",
                findDtc(evaluate(Map.of(), Map.of(), millionFlood, List.of(), List.of(),
                        Map.of(), healthySnap, null, raisedCfg), DtcCode.DIAG_NET_CORRELATED_DROP));
    }

    // =========================================================================
    // Finding 2: HostStorageThermalRule post-cleanup disk projection suppression
    // =========================================================================

    @Test
    public void finding2_postCleanupDiskProjectionSuppressesStaleSpikeWhilePreservingSteadyGrowth() {
        long endHour = NOW.getEpochSecond();

        // 2a. Live Ubuntu fixture: 30-day window where disk sat at 40% (days 30..16), spiked temporarily to
        //     ~71% (days 15..3), and was pruned back down to 45.5% (days 2..0) -> MUST return null!
        List<HostHourRollup> postCleanupSpike = new ArrayList<>();
        for (int d = 30; d >= 0; d--) {
            double pct;
            if (d >= 16) {
                pct = 40.0;
            } else if (d >= 3) {
                pct = 71.0;
            } else {
                pct = 45.5;
            }
            for (int hr = 0; hr < 24; hr += 6) {
                HostHourRollup r = new HostHourRollup();
                r.bucketHourEpochSec = endHour - (d * 86_400L) - ((18 - hr) * 3600L);
                r.diskUsedPct = pct;
                postCleanupSpike.add(r);
            }
        }
        HostHealthStatus prunedSnap = healthyHostSnap(45.5, 0.0, 52.0, 1000, false, null);
        assertNull("Post-cleanup drop from 71% -> 45.5% must NOT project stale disk exhaustion",
                HostStorageThermalRule.computeProjectedDaysTo85PctDisk(postCleanupSpike, prunedSnap));
        assertNull("Post-cleanup host must NOT fire DIAG-HOST-STORAGE-THERMAL",
                findDtc(evaluate(Map.of(), Map.of(), postCleanupSpike, List.of(), List.of(),
                        Map.of(), prunedSnap, null, DEFAULT_CFG), DtcCode.DIAG_HOST_STORAGE_THERMAL));

        // 2b. Spike pruned 8 days ago (outside 7d peak window), flat at 45.5% for the full last 7 days
        //     while full 30-day OLS would still be positive -> MUST return null!
        List<HostHourRollup> prunedEightDaysAgo = new ArrayList<>();
        for (int d = 30; d >= 0; d--) {
            double pct = d >= 22 ? 32.0 : (d >= 8 ? 71.0 : 45.5);
            HostHourRollup r = new HostHourRollup();
            r.bucketHourEpochSec = endHour - (d * 86_400L);
            r.diskUsedPct = pct;
            prunedEightDaysAgo.add(r);
        }
        assertNull("Flat trailing 7 days after older spike must NOT extrapolate disk exhaustion",
                HostStorageThermalRule.computeProjectedDaysTo85PctDisk(prunedEightDaysAgo, prunedSnap));

        // 2c. Older spike pruned 9 days ago followed by slow +0.1%/day normal growth over last 7 days
        //     (45.5 -> 46.2%): conservative effective slope uses recent 7d rate (~388 days, NOT <30d!).
        List<HostHourRollup> slowPostCleanup = new ArrayList<>();
        for (int d = 30; d >= 0; d--) {
            double pct;
            if (d >= 22) {
                pct = 25.0;
            } else if (d >= 9) {
                pct = 71.0;
            } else {
                pct = 45.5 + ((9 - d) * 0.1);
            }
            HostHourRollup r = new HostHourRollup();
            r.bucketHourEpochSec = endHour - (d * 86_400L);
            r.diskUsedPct = pct;
            slowPostCleanup.add(r);
        }
        HostHealthStatus slowSnap = healthyHostSnap(46.4, 0.0, 52.0, 1000, false, null);
        Double slowProj = HostStorageThermalRule.computeProjectedDaysTo85PctDisk(slowPostCleanup, slowSnap);
        assertTrue("Post-cleanup slow growth projection must reflect recent ~0.1%/day rate (>100d or null), got: " + slowProj,
                slowProj == null || slowProj > 100.0);
        assertNull("Slow post-cleanup growth must NOT fire DIAG-HOST-STORAGE-THERMAL",
                findDtc(evaluate(Map.of(), Map.of(), slowPostCleanup, List.of(), List.of(),
                        Map.of(), slowSnap, null, DEFAULT_CFG), DtcCode.DIAG_HOST_STORAGE_THERMAL));

        // 2d. Genuine steady growth (+1.5%/day over 14 days: 50.0% -> 71.0%) -> accurately projects ~9.3 days!
        List<HostHourRollup> steadyGrowth14d = new ArrayList<>();
        for (int d = 14; d >= 0; d--) {
            HostHourRollup r = new HostHourRollup();
            r.bucketHourEpochSec = endHour - (d * 86_400L);
            r.diskUsedPct = 50.0 + ((14 - d) * 1.5);
            steadyGrowth14d.add(r);
        }
        HostHealthStatus steadySnap = healthyHostSnap(71.0, 0.0, 52.0, 1000, false, null);
        Double steadyProj = HostStorageThermalRule.computeProjectedDaysTo85PctDisk(steadyGrowth14d, steadySnap);
        assertNotNull("Genuine +1.5%/day growth over 14 days must project accurately", steadyProj);
        assertEquals(9.3, steadyProj, 0.2);

        DiagnosticIndicator diskInd = findDtc(
                evaluate(Map.of(), Map.of(), steadyGrowth14d, List.of(), List.of(),
                        Map.of(), steadySnap, null, DEFAULT_CFG),
                DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertNotNull("Genuine +1.5%/day steady growth (<30d to 85%) must fire DIAG-HOST-STORAGE-THERMAL", diskInd);
        assertEquals(Boolean.TRUE, diskInd.metrics.get("diskPressure"));
        assertEquals(9.3, ((Number) diskInd.metrics.get("diskDaysTo85")).doubleValue(), 0.2);
    }

    // =========================================================================
    // Finding 3: HostStorageThermalRule Intel turbo ceiling tick gating
    // =========================================================================

    @Test
    public void finding3_briefIntelTurboCeilingTicksAt74CDoNotFireWhileRealThermalThrottlingDoes() {
        long endHour = NOW.getEpochSecond();
        HostHealthStatus coolSnap = healthyHostSnap(45.5, 0.0, 74.0, 1000, false, null);

        // 3a. Live Ubuntu Intel mini-PC fixture: 14 of 24 hours have delta=1..3 at 74 C -> MUST NOT fire!
        List<HostHourRollup> intelTurboTicks = new ArrayList<>();
        for (int h = 23; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.cpuTempCMax = 74.0;
            hr.cpuThermalThrottleDelta = (h < 14) ? ((h % 3) + 1) : 0; // delta = 1..3 in 14 hours
            intelTurboTicks.add(hr);
        }
        assertNull("Brief Intel turbo ceiling ticks (delta=1..3 at 74C) must NOT fire DIAG-HOST-STORAGE-THERMAL",
                findDtc(evaluate(Map.of(), Map.of(), intelTurboTicks, List.of(), List.of(),
                        Map.of(), coolSnap, null, DEFAULT_CFG), DtcCode.DIAG_HOST_STORAGE_THERMAL));

        // 3b. Missing CPU temperature telemetry with brief delta=1..3 ticks (<5) -> MUST NOT fire!
        List<HostHourRollup> noTempBrief = new ArrayList<>();
        for (int h = 5; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.cpuTempCMax = null;
            hr.cpuThermalThrottleDelta = 2;
            noTempBrief.add(hr);
        }
        assertNull("Brief throttle ticks (<5/hr) without CPU temp sensor must NOT fire",
                findDtc(evaluate(Map.of(), Map.of(), noTempBrief, List.of(), List.of(),
                        Map.of(), coolSnap, null, DEFAULT_CFG), DtcCode.DIAG_HOST_STORAGE_THERMAL));

        // 3c. Missing CPU temperature telemetry with sustained delta>=5 ticks across 4 hours -> FIRES!
        List<HostHourRollup> noTempSustained = new ArrayList<>();
        for (int h = 3; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.cpuTempCMax = null;
            hr.cpuThermalThrottleDelta = 6;
            noTempSustained.add(hr);
        }
        DiagnosticIndicator noTempInd = findDtc(
                evaluate(Map.of(), Map.of(), noTempSustained, List.of(), List.of(),
                        Map.of(), coolSnap, null, DEFAULT_CFG),
                DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertNotNull("Sustained >=5 ticks/hr without CPU temp sensor must fire", noTempInd);
        assertEquals(Boolean.TRUE, noTempInd.metrics.get("thermalThrottle"));
        assertEquals(4, ((Number) noTempInd.metrics.get("thermalThrottleHours24h")).intValue());

        // 3d. Real thermal throttling at >=85 C (4 hours at 89 C with delta=1) -> FIRES!
        List<HostHourRollup> hotThrottle = new ArrayList<>();
        for (int h = 3; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.cpuTempCMax = 89.0;
            hr.cpuThermalThrottleDelta = 1;
            hotThrottle.add(hr);
        }
        DiagnosticIndicator hotInd = findDtc(
                evaluate(Map.of(), Map.of(), hotThrottle, List.of(), List.of(),
                        Map.of(), healthyHostSnap(45.5, 0.0, 89.0, 1000, false, null), null, DEFAULT_CFG),
                DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertNotNull("Real thermal throttling at 89C must fire", hotInd);
        assertEquals(Boolean.TRUE, hotInd.metrics.get("thermalThrottle"));
        assertEquals(4, ((Number) hotInd.metrics.get("thermalThrottleHours24h")).intValue());

        // 3e. Severe sustained throttle flood (delta>=20/hr) fires even if thermal sensor reads low (70 C)!
        List<HostHourRollup> severeSensorMisread = new ArrayList<>();
        for (int h = 2; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.cpuTempCMax = 70.0;
            hr.cpuThermalThrottleDelta = 25;
            severeSensorMisread.add(hr);
        }
        DiagnosticIndicator severeInd = findDtc(
                evaluate(Map.of(), Map.of(), severeSensorMisread, List.of(), List.of(),
                        Map.of(), coolSnap, null, DEFAULT_CFG),
                DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertNotNull("Severe >=20 ticks/hr throttling must still fire even if temp sensor reads 70C", severeInd);
        assertEquals(3, ((Number) severeInd.metrics.get("thermalThrottleHours24h")).intValue());
    }

    // =========================================================================
    // Finding 4: HostStorageThermalRule currentRateMetric & Smart Re-Arming
    // =========================================================================

    @Test
    public void finding4_activeTriggerRateMetricIsNeverZeroWhenNvmeIsHealthyAndDrivesSmartRearming() {
        // 4a. Live Ubuntu fixture: healthy NVMe (wear=0.0%), healthy disk (45.5%), staleBackup=true (85.9h)
        HostHealthStatus staleBackupSnap = healthyHostSnap(45.5, 0.0, 58.0, 1000, true, 85.9);
        EvaluationResult first = evaluate(Map.of(), Map.of(), List.of(), List.of(), List.of(),
                Map.of(), staleBackupSnap, null, DEFAULT_CFG);
        DiagnosticIndicator ind = findDtc(first, DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertNotNull(ind);
        assertEquals(Boolean.TRUE, ind.metrics.get("staleBackup"));
        assertEquals(Boolean.FALSE, ind.metrics.get("nvmeIssue"));
        assertEquals("currentRateMetric must reflect backupAgeHours (85.9), NOT healthy nvmeWear (0.0)",
                85.9, ind.currentRateMetric, 0.05);

        // Smart Re-Arming verification: defer at 85.9h -> stays DEFERRED at 110h -> auto-rearms at 172h (>= 2x)!
        ind.state = IndicatorState.DEFERRED_MAINTENANCE.name();
        ind.ack = new AckMetadata("DEFER_FOR_MAINTENANCE", "op1", NOW.toString(), null,
                "USB drive away for rotation", ind.currentRateMetric, 0);

        HostHealthStatus modestAgeSnap = healthyHostSnap(45.5, 0.0, 58.0, 1000, true, 110.0);
        DiagnosticIndicator stillDeferred = findDtc(
                evaluate(Map.of(), Map.of(), List.of(), List.of(), List.of(),
                        Map.of(ind.key(), ind), modestAgeSnap, null, DEFAULT_CFG),
                DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertEquals(IndicatorState.DEFERRED_MAINTENANCE.name(), stillDeferred.state);

        HostHealthStatus doubledAgeSnap = healthyHostSnap(45.5, 0.0, 58.0, 1000, true, 172.0);
        DiagnosticIndicator rearmed = findDtc(
                evaluate(Map.of(), Map.of(), List.of(), List.of(), List.of(),
                        Map.of(ind.key(), ind), doubledAgeSnap, null, DEFAULT_CFG),
                DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertEquals("Doubled stale backup age must auto-rearm DEFERRED_MAINTENANCE -> ACTIVE",
                IndicatorState.ACTIVE.name(), rearmed.state);
        assertEquals(1, rearmed.ack.rearmCount);

        // 4b. Sole tlsExpiry trigger with healthy NVMe (wear=0.0%): 20 days left (threshold 30) -> metric = 11.0!
        HostHealthStatus cleanSnap = healthyHostSnap(45.5, 0.0, 58.0, 1000, false, null);
        GatewayTlsStatus tls20d = new GatewayTlsStatus(true, "WARNING", 20L,
                NOW.minusSeconds(86_400).toString(), NOW.plusSeconds(20L * 86_400L).toString(),
                "CN=oscar", "CN=oscar", false);
        DiagnosticIndicator tlsInd = findDtc(
                evaluate(Map.of(), Map.of(), List.of(), List.of(), List.of(),
                        Map.of(), cleanSnap, tls20d, DEFAULT_CFG),
                DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertNotNull(tlsInd);
        assertEquals(Boolean.TRUE, tlsInd.metrics.get("tlsExpiring"));
        assertEquals("tlsExpiry rate metric must equal (tlsExpiryDaysThreshold - tlsDays + 1) = 11.0",
                11.0, tlsInd.currentRateMetric, 0.05);

        // Defer at 20d (metric=11.0), drops to 9d (metric=22.0 >= 2x) -> auto-rearms!
        tlsInd.state = IndicatorState.DEFERRED_MAINTENANCE.name();
        tlsInd.ack = new AckMetadata("DEFER_FOR_MAINTENANCE", "op1", NOW.toString(), null,
                "cert renewal queued", tlsInd.currentRateMetric, 0);
        GatewayTlsStatus tls9d = new GatewayTlsStatus(true, "WARNING", 9L,
                NOW.minusSeconds(86_400).toString(), NOW.plusSeconds(9L * 86_400L).toString(),
                "CN=oscar", "CN=oscar", false);
        DiagnosticIndicator tlsRearmed = findDtc(
                evaluate(Map.of(), Map.of(), List.of(), List.of(), List.of(),
                        Map.of(tlsInd.key(), tlsInd), cleanSnap, tls9d, DEFAULT_CFG),
                DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertEquals(IndicatorState.ACTIVE.name(), tlsRearmed.state);
        assertEquals(22.0, tlsRearmed.currentRateMetric, 0.05);

        // 4c. Sole thermalThrottle trigger with healthy NVMe (wear=0.0%): 5 hours -> metric = 5.0!
        long endHour = NOW.getEpochSecond();
        List<HostHourRollup> throttleOnly = new ArrayList<>();
        for (int h = 4; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.cpuTempCMax = 91.0;
            hr.cpuThermalThrottleDelta = 2;
            throttleOnly.add(hr);
        }
        DiagnosticIndicator throttleInd = findDtc(
                evaluate(Map.of(), Map.of(), throttleOnly, List.of(), List.of(),
                        Map.of(), cleanSnap, null, DEFAULT_CFG),
                DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertNotNull(throttleInd);
        assertEquals(5.0, throttleInd.currentRateMetric, 0.05);
    }

    // =========================================================================
    // Finding 5: GammaBaselineDriftRule peer-normalized copy, metrics & advisors
    // =========================================================================

    @Test
    public void finding5_peerNormalizedGammaSlowRampEmitsPeerMeansClarifiesCopyAndOmitsUpwardShieldingCauses() {
        long endHour = NOW.getEpochSecond();
        int totalDays = 90;
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // 4 peer lanes whose site-wide seasonal gamma drops from 128.0 -> 112.0 cps over 90 days
        for (int p = 1; p <= 4; p++) {
            String uid = "urn:osh:system:lane:lane-0" + p;
            List<LaneHourRollup> list = new ArrayList<>();
            for (int d = totalDays - 1; d >= 0; d--) {
                double progress = (double) (totalDays - 1 - d) / (double) (totalDays - 1);
                double peerGamma = 128.0 - (16.0 * progress); // 128.0 -> 112.0 cps
                for (int hr = 0; hr < 24; hr += 6) {
                    long ts = endHour - (d * 86_400L) - ((18L - hr) * 3600L);
                    list.add(nominalLaneHour(uid, "Lane0" + p, "RAPISCAN_RPM", ts, peerGamma, 1.5));
                }
            }
            lanes.put(uid, list);
        }

        // Target lane: raw gamma slightly DECREASES 128.0 -> 125.0 cps, while peers dropped to 112.0 cps
        // => peer-normalized ratio increases from 1.000 -> ~1.116 (+11.6% upward relative to site peer median!)
        String targetUid = "urn:osh:system:lane:lane-09";
        List<LaneHourRollup> targetSeries = new ArrayList<>();
        for (int d = totalDays - 1; d >= 0; d--) {
            double progress = (double) (totalDays - 1 - d) / (double) (totalDays - 1);
            double laneGamma = 128.0 - (3.0 * progress); // 128.0 -> 125.0 cps
            for (int hr = 0; hr < 24; hr += 6) {
                long ts = endHour - (d * 86_400L) - ((18L - hr) * 3600L);
                targetSeries.add(nominalLaneHour(targetUid, "Lane09", "RAPISCAN_RPM", ts, laneGamma, 1.5));
            }
        }
        lanes.put(targetUid, targetSeries);

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(),
                Map.of(), null, null, DEFAULT_CFG);
        DiagnosticIndicator ind = findDtc(res, DtcCode.DIAG_GAMMA_DRIFT, targetUid);
        assertNotNull("Peer-normalized upward slow ramp must trigger DIAG-GAMMA-DRIFT", ind);
        assertEquals(Boolean.TRUE, ind.metrics.get("longTermSlowRamp"));
        assertEquals(Boolean.TRUE, ind.metrics.get("peerNormalized"));
        assertTrue(((Number) ind.metrics.get("shiftPct")).doubleValue() > 8.0);

        // Must emit peerBaselineMean and peerRecentMean scalars alongside lane raw baselineMean/recentMean
        assertTrue("Missing peerBaselineMean metric", ind.metrics.containsKey("peerBaselineMean"));
        assertTrue("Missing peerRecentMean metric", ind.metrics.containsKey("peerRecentMean"));
        assertEquals(128.0, ((Number) ind.metrics.get("baselineMean")).doubleValue(), 1.0);
        assertEquals(125.0, ((Number) ind.metrics.get("recentMean")).doubleValue(), 1.0);
        assertEquals(128.0, ((Number) ind.metrics.get("peerBaselineMean")).doubleValue(), 1.0);
        assertEquals(112.0, ((Number) ind.metrics.get("peerRecentMean")).doubleValue(), 1.0);

        // observedText must explicitly distinguish lane raw cps vs. site peer median cps
        assertTrue("observedText must note relative to site peer median: " + ind.observedText,
                ind.observedText.contains("relative to site peer median"));
        assertTrue("observedText must show lane raw cps: " + ind.observedText,
                ind.observedText.contains("lane raw "));
        assertTrue("observedText must show peer median cps: " + ind.observedText,
                ind.observedText.contains("vs. peer median "));

        // Rapiscan advisor guidance on upward slow ramp must NOT suggest shielding / newly parked cargo!
        for (String cause : ind.possibleCauses) {
            String lower = cause.toLowerCase(Locale.ROOT);
            assertFalse("Upward slow ramp cause must omit shielding: " + cause,
                    lower.contains("newly parked cargo") || lower.contains("shielding near the portal"));
        }
        for (String check : ind.recommendedChecks) {
            assertFalse("Upward slow ramp check must omit newly parked cargo: " + check,
                    check.toLowerCase(Locale.ROOT).contains("newly parked cargo"));
        }

        // Verify Aspect & Generic advisors also omit shielding causes for upward slow ramp,
        // while preserving shielding causes for downward drift.
        DiagnosticContext upwardCtx = new DiagnosticContext(
                DtcCode.DIAG_GAMMA_DRIFT.code(),
                DtcCode.DIAG_GAMMA_DRIFT.domain(),
                Severity.ADVISORY,
                DtcCode.DIAG_GAMMA_DRIFT.subsystemType(),
                new EquipmentProfile("ASPECT_RPM", "Yantar", "Yantar", "GAMMA", targetUid, "Lane09"),
                ind.observedText,
                ind.metrics
        );
        AdvisorGuidance aspectUp = new AspectDiagnosticAdvisor().advise(upwardCtx).orElseThrow();
        for (String cause : aspectUp.possibleCauses()) {
            assertFalse("Aspect upward slow ramp must omit shielding: " + cause,
                    cause.toLowerCase(Locale.ROOT).contains("shielding"));
        }
        AdvisorGuidance genericUp = new GenericEquipmentDiagnosticAdvisor().advise(upwardCtx).orElseThrow();
        for (String cause : genericUp.possibleCauses()) {
            assertFalse("Generic upward slow ramp must omit shielding: " + cause,
                    cause.toLowerCase(Locale.ROOT).contains("shielding"));
        }

        // Downward slow ramp SHOULD retain shielding causes on Rapiscan advisor
        Map<String, Object> downwardMetrics = new LinkedHashMap<>(ind.metrics);
        downwardMetrics.put("shiftPct", -11.5);
        DiagnosticContext downwardCtx = new DiagnosticContext(
                DtcCode.DIAG_GAMMA_DRIFT.code(),
                DtcCode.DIAG_GAMMA_DRIFT.domain(),
                Severity.ADVISORY,
                DtcCode.DIAG_GAMMA_DRIFT.subsystemType(),
                new EquipmentProfile("RAPISCAN_RPM", "Rapiscan", "Rapiscan", "GAMMA", targetUid, "Lane09"),
                "downward drift",
                downwardMetrics
        );
        AdvisorGuidance rapiscanDown = new RapiscanDiagnosticAdvisor().advise(downwardCtx).orElseThrow();
        assertTrue("Downward drift must still mention shielding as a possible cause",
                rapiscanDown.possibleCauses().stream()
                        .anyMatch(c -> c.toLowerCase(Locale.ROOT).contains("shielding")));
    }

    // =========================================================================
    // Finding 6: Offline / historical lane & mobile target label resolution
    // =========================================================================

    @Test
    public void finding6_offlineHistoricalUrnLabelsResolveCleanlyAcrossIndicatorsMatrixMobileAndTrends() throws Exception {
        // 6a. Direct helper unit checks
        assertEquals("Lane09", BuiltInRuleHelpers.safeLabel("urn:osh:system:lane:lane-09", "urn:osh:system:lane:lane-09"));
        assertEquals("Lane44", BuiltInRuleHelpers.safeLabel(null, "urn:osh:system:lane:lane-44"));
        assertEquals("mobile-backpack-01", BuiltInRuleHelpers.safeLabel(
                "urn:osh:sensor:rs350:mobile-backpack-01", "urn:osh:sensor:rs350:mobile-backpack-01"));
        assertEquals("North Gate 09", BuiltInRuleHelpers.safeLabel("North Gate 09", "urn:osh:system:lane:lane-09"));
        assertEquals("North Gate 09", BuiltInRuleHelpers.safeLabel("urn:osh:system:lane:lane-09", "North Gate 09"));

        // Series preference: persisted non-URN label in an earlier rollup wins over a trailing URN rollup
        LaneHourRollup earlierNamed = nominalLaneHour("urn:osh:system:lane:lane-09", "North Gate 09",
                "RAPISCAN_RPM", NOW.getEpochSecond() - 7200L, 120.0, 1.4);
        LaneHourRollup laterUrn = nominalLaneHour("urn:osh:system:lane:lane-09", "urn:osh:system:lane:lane-09",
                "RAPISCAN_RPM", NOW.getEpochSecond() - 3600L, 120.0, 1.4);
        assertEquals("North Gate 09",
                BuiltInRuleHelpers.resolveLaneLabel(List.of(earlierNamed, laterUrn), "urn:osh:system:lane:lane-09"));

        // 6b. Full Windows 11 offline historical scenario via SubsystemHealthManager (no active OSH modules!)
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("issue225-labels-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent-" + System.nanoTime());
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null,
                new OSCARServiceConfig(),
                new SubsystemDiagnosticsConfig(),
                stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthIssue225RegressionTest.class)
        );

        long endHour = NOW.getEpochSecond();
        String uid09 = "urn:osh:system:lane:lane-09";
        String uid44 = "urn:osh:system:lane:lane-44";
        String mobUid = "urn:osh:sensor:rs350:mobile-backpack-01";

        // Lane 09: rollups persisted with raw URN as laneLabel + tamper flap trigger
        for (int h = 12; h >= 1; h--) {
            LaneHourRollup r = nominalLaneHour(uid09, uid09, "RAPISCAN_RPM", endHour - h * 3600L, 120.0, 1.4);
            if (h == 1) {
                r.tamperTransitionCount = 8;
                r.tamperActiveSeconds = 40;
                r.tamperMedianDwellSec = 5.0;
            }
            mgr.getStore().upsertLaneRollup(r);
        }

        // Lane 44: rollups persisted with blank/null laneLabel + gamma alignment trigger
        for (int h = 18; h >= 1; h--) {
            LaneHourRollup r = nominalLaneHour(uid44, null, "RAPISCAN_RPM", endHour - h * 3600L, 120.0, 1.4);
            r.gammaChannelMeans = new double[]{30.0, 45.0, 30.0, 30.0};
            mgr.getStore().upsertLaneRollup(r);
        }

        // Mobile backpack 01: rollups persisted with raw URN as label + low runtime trigger
        MobileHourRollup mOld = new MobileHourRollup();
        mOld.bucketHourEpochSec = endHour - 10L * 86_400L;
        mOld.deviceUid = mobUid;
        mOld.label = mobUid;
        mOld.deviceModel = "RS-350";
        mOld.equipmentFamily = "MOBILE_RS350";
        mOld.estimatedFullRuntimeMin = 600.0;
        mgr.getStore().upsertMobileRollup(mOld);

        MobileHourRollup mNew = new MobileHourRollup();
        mNew.bucketHourEpochSec = endHour - 3600L;
        mNew.deviceUid = mobUid;
        mNew.label = mobUid;
        mNew.deviceModel = "RS-350";
        mNew.equipmentFamily = "MOBILE_RS350";
        mNew.estimatedFullRuntimeMin = 300.0;
        mgr.getStore().upsertMobileRollup(mNew);

        // Also seed a persisted legacy RESOLVED indicator carrying a raw URN label to verify self-healing!
        DiagnosticIndicator legacyResolved = new DiagnosticIndicator();
        legacyResolved.indicatorId = "legacy-resolved-urn";
        legacyResolved.dtcCode = DtcCode.DIAG_GAMMA_HIGH_REPEAT.code();
        legacyResolved.domain = "SENSORS";
        legacyResolved.severity = Severity.ADVISORY.name();
        legacyResolved.subsystemType = "GAMMA";
        legacyResolved.targetUid = uid09;
        legacyResolved.targetLabel = uid09;
        legacyResolved.state = IndicatorState.RESOLVED.name();
        legacyResolved.resolvedAt = NOW.minusSeconds(3600).toString();
        mgr.getStore().saveIndicators(List.of(legacyResolved));

        EvaluationResult eval = mgr.evaluateAndFlushNow();

        // Indicators: zero raw URN targetLabels!
        DiagnosticIndicator ind09 = findDtc(eval, DtcCode.DIAG_TAMPER_FLAP, uid09);
        assertNotNull(ind09);
        assertEquals("Lane09", ind09.targetLabel);
        assertEquals("/lane-view?name=Lane09", ind09.drilldownLinks.laneView());

        DiagnosticIndicator ind44 = findDtc(eval, DtcCode.DIAG_GAMMA_ALIGNMENT, uid44);
        assertNotNull(ind44);
        assertEquals("Lane44", ind44.targetLabel);
        assertEquals("/lane-view?name=Lane44", ind44.drilldownLinks.laneView());

        DiagnosticIndicator indMob = findDtc(eval, DtcCode.DIAG_MOBILE_STAB_BATT, mobUid);
        assertNotNull(indMob);
        assertEquals("mobile-backpack-01", indMob.targetLabel);

        DiagnosticIndicator healedResolved = findDtc(eval, DtcCode.DIAG_GAMMA_HIGH_REPEAT, uid09);
        assertNotNull(healedResolved);
        assertEquals("Persisted RESOLVED indicator with legacy URN label must self-heal to Lane09",
                "Lane09", healedResolved.targetLabel);
        assertEquals("/lane-view?name=Lane09", healedResolved.drilldownLinks.laneView());

        for (DiagnosticIndicator ind : eval.indicators()) {
            assertFalse("Indicator targetLabel must never start with urn: (" + ind.targetLabel + ")",
                    BuiltInRuleHelpers.isUrnLabel(ind.targetLabel));
        }

        // Fleet Matrix: clean labels for every lane & mobile row
        Map<String, String> matrixLabels = new LinkedHashMap<>();
        for (FleetMatrixRow row : eval.fleetMatrix().rows()) {
            matrixLabels.put(row.targetUid(), row.label());
            assertFalse("FleetMatrix label must never start with urn: (" + row.label() + ")",
                    BuiltInRuleHelpers.isUrnLabel(row.label()));
        }
        assertEquals("Lane09", matrixLabels.get(uid09));
        assertEquals("Lane44", matrixLabels.get(uid44));
        assertEquals("mobile-backpack-01", matrixLabels.get(mobUid));

        // Mobile Unit Summary cards: clean label
        assertEquals(1, eval.mobileUnits().size());
        MobileUnitSummary mobSummary = eval.mobileUnits().get(0);
        assertEquals(mobUid, mobSummary.deviceUid());
        assertEquals("mobile-backpack-01", mobSummary.label());

        // Drilldown trends lookup by formatted human label ("Lane09", "Lane44", "mobile-backpack-01") must resolve!
        Map<String, Object> lane09Trends = mgr.getLaneTrendsPayload("Lane09", 30);
        assertNotNull("getLaneTrendsPayload('Lane09') must resolve offline URN lane", lane09Trends);
        assertEquals(uid09, lane09Trends.get("laneUid"));
        assertEquals("Lane09", lane09Trends.get("laneLabel"));

        Map<String, Object> lane44Trends = mgr.getLaneTrendsPayload("Lane44", 30);
        assertNotNull("getLaneTrendsPayload('Lane44') must resolve offline blank-label lane", lane44Trends);
        assertEquals(uid44, lane44Trends.get("laneUid"));
        assertEquals("Lane44", lane44Trends.get("laneLabel"));

        Map<String, Object> mobTrends = mgr.getMobileTrendsPayload("mobile-backpack-01", 30);
        assertNotNull("getMobileTrendsPayload('mobile-backpack-01') must resolve offline mobile unit", mobTrends);
        assertEquals(mobUid, mobTrends.get("deviceUid"));
        assertEquals("mobile-backpack-01", mobTrends.get("label"));

        // Operational Analytics must also emit clean human-readable labels and honor filtering by clean label
        OperationalAnalyticsEngine.OperationalAnalyticsSnapshot analytics = mgr.buildOperationalAnalytics(
                NOW.minusSeconds(7L * 86_400L), NOW, 7, "daily", java.util.Set.of("Lane09"));
        assertEquals(1, analytics.lanes().size());
        assertEquals("Lane09", analytics.lanes().get(0).laneLabel());
    }

    @Test
    public void fleetMatrixRowsAreNaturallySortedWithMobilesAndHostGroupedDeterministically() {
        long h0 = NOW.minusSeconds(3600L).getEpochSecond() / 3600L * 3600L;
        Map<String, List<LaneHourRollup>> lanes = new java.util.HashMap<>();
        int laneSeq = 0;
        for (String label : List.of("Lane 10", "Lane 2", "Lane01", "Lane50", "Lane09", "Lane10", "Lane02")) {
            String uid = "urn:osh:system:lane:seq-" + (++laneSeq);
            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = h0;
            r.bucketHourUtc = SubsystemHealthModels.hourIso(h0);
            r.laneUid = uid;
            r.laneLabel = label;
            r.equipmentFamily = "RAPISCAN_RPM";
            lanes.put(uid, List.of(r));
        }
        Map<String, List<MobileHourRollup>> mobiles = new java.util.HashMap<>();
        for (String mobLabel : List.of("Mobile-10", "Mobile-2")) {
            String uid = "urn:osh:system:mobile:" + mobLabel.toLowerCase(java.util.Locale.ROOT);
            MobileHourRollup m = new MobileHourRollup();
            m.bucketHourEpochSec = h0;
            m.bucketHourUtc = SubsystemHealthModels.hourIso(h0);
            m.deviceUid = uid;
            m.label = mobLabel;
            m.equipmentFamily = "MOBILE_SPECTROSCOPIC";
            mobiles.put(uid, List.of(m));
        }
        HostHourRollup host = new HostHourRollup();
        host.bucketHourEpochSec = h0;
        host.bucketHourUtc = SubsystemHealthModels.hourIso(h0);

        EvaluationResult eval = evaluate(
                lanes, mobiles, List.of(host), List.of(), List.of(), Map.of(),
                healthyHostSnap(20.0, 5.0, 45.0, 1000, true, 1.0), null, new SubsystemDiagnosticsConfig());

        List<String> orderedLabels = eval.fleetMatrix().rows().stream()
                .map(FleetMatrixRow::label)
                .toList();
        assertEquals(
                List.of("Lane 2", "Lane 10", "Lane01", "Lane02", "Lane09", "Lane10", "Lane50",
                        "Mobile-2", "Mobile-10", "OSCAR Host Server"),
                orderedLabels);
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static EvaluationResult evaluate(
            Map<String, List<LaneHourRollup>> lanes,
            Map<String, List<MobileHourRollup>> mobiles,
            List<HostHourRollup> hosts,
            List<DisconnectEvent> drops,
            List<SubsystemHealthModels.TamperEvent> tampers,
            Map<String, DiagnosticIndicator> prev,
            HostHealthStatus hostSnap,
            GatewayTlsStatus tlsSnap,
            SubsystemDiagnosticsConfig cfg
    ) {
        return SubsystemHealthEvaluator.evaluate(
                lanes, mobiles, hosts, drops, tampers, prev, hostSnap, null, tlsSnap,
                ADVISOR_REGISTRY, cfg, NOW);
    }

    private static HostHealthStatus healthyHostSnap(
            double diskUsedPct,
            double nvmeWearPct,
            double cpuTempCMax,
            int nicSpeedMbps,
            boolean backupEnabled,
            Double hoursSinceVerifiedBackup
    ) {
        return new HostHealthStatus(
                true, true, false, 900L, 10L, NOW.toString(), NOW.toString(),
                "Ubuntu 24.04 LTS", "NVMe", nvmeWearPct, 100.0, 0L, 0L, 42.0, 10.0,
                null, hoursSinceVerifiedBackup, backupEnabled,
                diskUsedPct, 227_500_000_000L, 500_000_000_000L,
                cpuTempCMax, 0L, nicSpeedMbps, 0L, 0L, 0L, 1.0, true, null);
    }

    private static LaneHourRollup nominalLaneHour(
            String uid, String label, String family, long hourEpochSec, double gammaMean, double neutronMean
    ) {
        LaneHourRollup r = new LaneHourRollup();
        r.bucketHourEpochSec = hourEpochSec;
        r.bucketHourUtc = SubsystemHealthModels.hourIso(hourEpochSec);
        r.laneUid = uid;
        r.laneLabel = label;
        r.equipmentFamily = family;
        r.gammaSampleCount = 3600;
        r.gammaBgMean = gammaMean;
        r.gammaBgP50 = gammaMean;
        r.gammaBgP95 = gammaMean * 1.04;
        r.gammaBgMin = gammaMean * 0.96;
        r.gammaBgMax = gammaMean * 1.05;
        r.gammaFanoRatio = 1.05;
        r.gammaChannelMeans = new double[]{gammaMean / 4.0, gammaMean / 4.0, gammaMean / 4.0, gammaMean / 4.0};
        r.neutronSampleCount = 3600;
        r.neutronBgMean = neutronMean;
        r.neutronBgP50 = neutronMean;
        r.neutronFanoRatio = 1.02;
        r.neutronChannelMeans = new double[]{neutronMean / 4.0, neutronMean / 4.0, neutronMean / 4.0, neutronMean / 4.0};
        return r;
    }

    private static DiagnosticIndicator findDtc(EvaluationResult res, DtcCode code) {
        return findDtc(res, code, null);
    }

    private static DiagnosticIndicator findDtc(EvaluationResult res, DtcCode code, String targetUid) {
        for (DiagnosticIndicator ind : res.indicators()) {
            if (code.code().equals(ind.dtcCode) && (targetUid == null || targetUid.equals(ind.targetUid))) {
                return ind;
            }
        }
        return null;
    }
}
