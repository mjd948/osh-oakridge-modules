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
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector.UpsStatus;
import com.botts.impl.service.oscar.diagnostics.health.HostHealthStatusInspector.HostHealthStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthEvaluator.EvaluationResult;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AckMetadata;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DisconnectEvent;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.TamperEvent;
import com.botts.impl.service.oscar.diagnostics.health.advisor.AdvisorGuidance;
import com.botts.impl.service.oscar.diagnostics.health.advisor.DiagnosticContext;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisor;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRegistry;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;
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
import java.util.Optional;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Exhaustive physics, statistical, smart re-arming, safety-first awareness, and modular advisor
 * test suite covering all 19 OSCAR v4.1.0 Predictive Subsystem Health DTC codes.
 */
public class SubsystemHealthDetectorsAndRearmTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    private static final Instant NOW = Instant.parse("2026-12-03T02:00:00Z");
    private static final SubsystemDiagnosticsConfig CFG = new SubsystemDiagnosticsConfig();
    private static final EquipmentDiagnosticAdvisorRegistry REGISTRY = new EquipmentDiagnosticAdvisorRegistry();

    @Test
    public void rainfallWashoutEmitsWeatherContextAndSuppressesFalseHardwareDriftAndGhRepeat() {
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();
        List<LaneHourRollup> s = new ArrayList<>();
        long endHour = NOW.getEpochSecond();
        // 72 hours nominal (120 cps, 4x30), then rainfall washout burst + 3h Pb-214 decay tail with flat neutron (1.5 nps)
        for (int h = 72; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("urn:osh:system:lane:lane-01", "Lane01", "RAPISCAN_RPM", ts, 120.0, 1.5);
            if (h == 4) {
                r.gammaBgMean = 160.0;
                r.gammaChannelMeans = new double[]{40.0, 40.5, 39.5, 40.0};
                r.gammaHighCount = 3;
                r.gammaHighQuickRecoveryCount = 3;
            } else if (h == 3) {
                r.gammaBgMean = 148.0;
                r.gammaChannelMeans = new double[]{37.0, 37.2, 36.8, 37.0};
                r.gammaHighCount = 2;
                r.gammaHighQuickRecoveryCount = 2;
            } else if (h == 2) {
                r.gammaBgMean = 134.0;
                r.gammaChannelMeans = new double[]{33.5, 33.6, 33.4, 33.5};
            } else if (h == 1) {
                r.gammaBgMean = 125.0;
                r.gammaChannelMeans = new double[]{31.2, 31.3, 31.2, 31.3};
            }
            s.add(r);
        }
        lanes.put("urn:osh:system:lane:lane-01", s);

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        assertNotNull("Active weather notice should be populated for recent rainfall", res.activeWeatherNotice());
        assertNotNull(findDtc(res, DtcCode.DIAG_WEATHER_RAINFALL));
        assertNull("Rainfall washout must suppress false DIAG-GAMMA-HIGH-REPEAT", findDtc(res, DtcCode.DIAG_GAMMA_HIGH_REPEAT));
        assertNull("Rainfall washout must suppress false DIAG-GAMMA-DRIFT", findDtc(res, DtcCode.DIAG_GAMMA_DRIFT));
    }

    @Test
    public void gammaDiurnal4To6PmOscillationAndPeerVsSmallSiteFallback() {
        // 4-lane site -> SITE_MEDIAN mode; Lane04 oscillates strongly 15:00-17:00 on g2 & g4
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();
        long endHour = NOW.getEpochSecond();
        for (int laneIdx = 1; laneIdx <= 4; laneIdx++) {
            String uid = "urn:osh:system:lane:lane-0" + laneIdx;
            String label = "Lane0" + laneIdx;
            List<LaneHourRollup> list = new ArrayList<>();
            for (int h = 144; h >= 0; h--) {
                long ts = endHour - (h * 3600L);
                int hourOfDay = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();
                LaneHourRollup r = nominalLaneHour(uid, label, "RAPISCAN_RPM", ts, 120.0, 1.4);
                if (laneIdx == 4 && hourOfDay >= 15 && hourOfDay <= 17) {
                    r.gammaBgMean = 158.0; // +32% afternoon peak
                    r.gammaChannelMeans = new double[]{31.0, 48.0, 31.0, 44.0}; // g2 & g4 asymmetric swing
                }
                list.add(r);
            }
            lanes.put(uid, list);
        }

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        assertEquals(PeerBaselineNormalizer.PEER_MODE_SITE_MEDIAN, res.peerBaseline().peerMode());
        DiagnosticIndicator diurnal = findDtc(res, DtcCode.DIAG_GAMMA_DIURNAL, "urn:osh:system:lane:lane-04");
        assertNotNull(diurnal);
        assertEquals(Severity.MAINTENANCE.name(), diurnal.severity);
        assertEquals("rapiscan-rpm", diurnal.advisorId);
        assertTrue(diurnal.reachbackNotes.contains("g2"));
        assertTrue(diurnal.referenceTags.contains("THERMAL-SWING"));
        assertTrue(diurnal.referenceTags.contains("QUALIFIED-TECH-REVIEW"));

        // Small-site (<4 lanes) automatically falls back to SELF_BASELINE
        Map<String, List<LaneHourRollup>> smallSite = Map.of("urn:osh:system:lane:lane-04", lanes.get("urn:osh:system:lane:lane-04"));
        EvaluationResult smallRes = evaluate(smallSite, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        assertEquals(PeerBaselineNormalizer.PEER_MODE_SELF_BASELINE, smallRes.peerBaseline().peerMode());
        assertNotNull(findDtc(smallRes, DtcCode.DIAG_GAMMA_DIURNAL));
    }

    @Test
    public void gammaDriftPostTamperAlignmentHvShortSuppressionAndGhRepeat() {
        long endHour = NOW.getEpochSecond();
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // Lane A: +30% step drift preceded by tamper within 3h
        List<LaneHourRollup> driftSeries = new ArrayList<>();
        for (int h = 96; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            double bg = h <= 26 ? 156.0 : 120.0;
            LaneHourRollup r = nominalLaneHour("lane-drift", "LaneDrift", "RAPISCAN_RPM", ts, bg, 1.4);
            if (h == 28) {
                r.tamperTransitionCount = 1;
                r.tamperActiveSeconds = 120;
            }
            driftSeries.add(r);
        }
        lanes.put("lane-drift", driftSeries);

        // Lane B: single detector g3 alignment divergence (+35% for 16h)
        List<LaneHourRollup> alignSeries = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-align", "LaneAlign", "RAPISCAN_RPM", ts, 130.0, 1.4);
            if (h <= 16) {
                r.gammaChannelMeans = new double[]{30.0, 30.0, 42.0, 30.0};
            }
            alignSeries.add(r);
        }
        lanes.put("lane-align", alignSeries);

        // Lane C: HV shorting (bidirectional spikes + Fano 7.5 across 8h)
        List<LaneHourRollup> hvSeries = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-hv", "LaneHv", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (h <= 8) {
                r.gammaFanoRatio = 7.5;
                r.gammaChannelBidirectionalSpikes = new int[]{3, 0, 0, 0};
            }
            hvSeries.add(r);
        }
        lanes.put("lane-hv", hvSeries);

        // Lane D: background suppression + sub-threshold alarms + repeat GH faults
        List<LaneHourRollup> suppSeries = new ArrayList<>();
        for (int h = 72; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-supp", "LaneSupp", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (h == 10 || h == 20 || h == 30 || h == 40) {
                r.bgSuppressionDipCount = 1;
                r.gammaBgMin = 98.0;
                r.subThresholdGammaAlarmCount = 2;
            }
            if (h == 12 || h == 13 || h == 36 || h == 37 || h == 60) {
                r.gammaHighCount = 1;
                r.gammaHighQuickRecoveryCount = 1;
            }
            suppSeries.add(r);
        }
        lanes.put("lane-supp", suppSeries);

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);

        DiagnosticIndicator drift = findDtc(res, DtcCode.DIAG_GAMMA_DRIFT, "lane-drift");
        assertNotNull(drift);
        assertEquals(Severity.MAINTENANCE.name(), drift.severity);
        assertTrue(drift.observedText.toLowerCase().contains("tamper"));
        assertTrue(drift.referenceTags.contains("POST-TAMPER-DRIFT"));

        DiagnosticIndicator align = findDtc(res, DtcCode.DIAG_GAMMA_ALIGNMENT, "lane-align");
        assertNotNull(align);
        assertTrue(align.observedText.contains("g3"));

        DiagnosticIndicator hv = findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-hv");
        assertNotNull(hv);
        assertEquals(Severity.CRITICAL.name(), hv.severity);
        assertTrue(hv.referenceTags.contains("HV-NOISE-AND-STABILITY"));
        assertTrue(hv.referenceTags.contains("QUALIFIED-TECH-REVIEW"));

        assertNotNull(findDtc(res, DtcCode.DIAG_GAMMA_SUPPRESSION, "lane-supp"));
        DiagnosticIndicator gh = findDtc(res, DtcCode.DIAG_GAMMA_HIGH_REPEAT, "lane-supp");
        assertNotNull(gh);
        assertTrue(gh.observedText.contains("clustered during"));
    }

    @Test
    public void neutronCorona6AmNeutronDriftRfCrosstalkTamperFlapPowerLossOccSpeedAndCamera() {
        long endHour = NOW.getEpochSecond();
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // Lane N1: 6 AM neutron corona anti-phase oscillation + RF master-pillar gamma->neutron crosstalk
        List<LaneHourRollup> nCoronaSeries = new ArrayList<>();
        for (int h = 96; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            int hr = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();
            double nBg = (hr >= 5 && hr <= 7) ? 4.5 : 1.4;
            LaneHourRollup r = nominalLaneHour("lane-ncorona", "LaneNCorona", "RAPISCAN_RPM", ts, 120.0, nBg);
            if (h == 10 || h == 22 || h == 34) {
                r.masterOnlyGammaInducedNeutronAlarms = 1;
            }
            nCoronaSeries.add(r);
        }
        lanes.put("lane-ncorona", nCoronaSeries);

        // Lane N2: Neutron drift (+50% across 30h) + single-lane tamper flap (7 transitions, 8s dwell)
        List<LaneHourRollup> nDriftSeries = new ArrayList<>();
        for (int h = 96; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            double nBg = h <= 28 ? 3.0 : 1.5;
            LaneHourRollup r = nominalLaneHour("lane-ndrift", "LaneNDrift", "ASPECT_RPM", ts, 120.0, nBg);
            if (h == 4) {
                r.tamperTransitionCount = 7;
                r.tamperActiveSeconds = 56;
                r.tamperMedianDwellSec = 8.0;
            }
            nDriftSeries.add(r);
        }
        lanes.put("lane-ndrift", nDriftSeries);

        // Lane O1: Occ/Speed anomaly (modal speed 22 kph, missing speed 45%, gamma alarm rate 5%, ghost occs 25)
        // + Camera/OCR/WebRelay degradation
        List<LaneHourRollup> occCamSeries = new ArrayList<>();
        for (int h = 72; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-occ", "LaneOcc", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (h >= 30) {
                r.ocrAttemptCount = 10;
                r.ocrConfidenceP50 = 0.92;
            } else if (h <= 10) {
                r.occupancyCount = 10;
                r.gammaAlarmCount = 1; // 10% > 3%
                r.speedMissingOrZero = 5; // 50% >= 40%
                r.speedSampleCount = 5;
                r.speedModeKph = 22.0; // > 16 kph
                if (h == 2) r.ghostOccupancyLt1s = 25;
                r.cameraDisconnectCount = 2;
                r.cameraOfflineSeconds = 200;
                r.ocrAttemptCount = 5;
                r.ocrConfidenceP50 = 0.60; // 35% drop from 0.92
                r.webrelayErrorCount = 1;
            }
            if (h == 5 || h == 29) {
                r.nightLowLumaPct = 88.0; // 2 distinct nights
            }
            occCamSeries.add(r);
        }
        lanes.put("lane-occ", occCamSeries);

        // Lane P1: Sustained tamper (>=1h) followed 7h later by RPM comm loss (LD-260 battery depletion)
        List<LaneHourRollup> powerSeries = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-pwr", "LanePwr", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (h == 10) {
                r.tamperTransitionCount = 1;
                r.tamperActiveSeconds = 3600;
            }
            if (h == 3) {
                r.rpmDisconnectCount = 1;
                r.rpmOfflineSeconds = 1200;
            }
            powerSeries.add(r);
        }
        lanes.put("lane-pwr", powerSeries);

        // Simultaneous tamper on 2 lanes within 12s
        long tBaseMs = NOW.minusSeconds(1800).toEpochMilli();
        List<TamperEvent> tampers = List.of(
                new TamperEvent(tBaseMs, "lane-pwr", "LanePwr", 3600),
                new TamperEvent(tBaseMs + 12_000L, "lane-occ", "LaneOcc", 3600)
        );

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), tampers, Map.of(), null, null, null);

        DiagnosticIndicator corona = findDtc(res, DtcCode.DIAG_NEUTRON_CORONA, "lane-ncorona");
        assertNotNull(corona);
        assertTrue(corona.referenceTags.contains("CABINET-MOISTURE"));
        assertTrue(corona.referenceTags.contains("NEUTRON-STABILITY"));
        assertTrue(corona.referenceTags.contains("QUALIFIED-TECH-REVIEW"));

        DiagnosticIndicator rf = findDtc(res, DtcCode.DIAG_RF_GAMMA_NEUTRON, "lane-ncorona");
        assertNotNull(rf);
        assertTrue(rf.referenceTags.contains("RF-CROSSTALK-SUSPECT"));
        assertTrue(rf.referenceTags.contains("QUALIFIED-TECH-REVIEW"));

        DiagnosticIndicator ndrift = findDtc(res, DtcCode.DIAG_NEUTRON_DRIFT, "lane-ndrift");
        assertNotNull(ndrift);
        assertEquals("aspect-yantar", ndrift.advisorId);

        assertNotNull(findDtc(res, DtcCode.DIAG_TAMPER_FLAP, "lane-ndrift"));

        DiagnosticIndicator pwr = findDtc(res, DtcCode.DIAG_POWER_LOSS_TAMPER, "site:power");
        assertNotNull(pwr);
        assertEquals(Severity.CRITICAL.name(), pwr.severity);

        DiagnosticIndicator occ = findDtc(res, DtcCode.DIAG_OCC_SPEED_ANOMALY, "lane-occ");
        assertNotNull(occ);
        assertTrue(occ.observedText.contains("22 kph"));
        assertTrue(occ.observedText.contains("gamma alarm rate"));
        assertTrue(occ.referenceTags.contains("TRAFFIC-AND-OCCUPANCY"));
        assertTrue(occ.referenceTags.contains("OCCUPANCY-SENSORS"));
        assertTrue(occ.referenceTags.contains("TRANSIT-SPEED"));
        assertTrue(occ.referenceTags.contains("ALARM-RATE-REVIEW"));

        // Verify non-prescriptive, topic-tagged Rapiscan guidance for tamper chatter and comm/network drops
        EquipmentProfile rapProfile = new EquipmentProfile("RAPISCAN_RPM", "RapiscanSensor", "VM-250", "NETWORK", "lane-1", "Lane01");
        AdvisorGuidance rapTamper = REGISTRY.advise(new DiagnosticContext(
                DtcCode.DIAG_TAMPER_FLAP.code(), DtcCode.DIAG_TAMPER_FLAP.domain(), Severity.ADVISORY,
                DtcCode.DIAG_TAMPER_FLAP.subsystemType(), rapProfile, "Tamper chatter", Map.of()));
        assertTrue(rapTamper.referenceTags().contains("TAMPER-SWITCH"));
        assertTrue(rapTamper.referenceTags().contains("CABINET-DOOR"));

        AdvisorGuidance rapNet = REGISTRY.advise(new DiagnosticContext(
                DtcCode.DIAG_NET_CORRELATED_DROP.code(), DtcCode.DIAG_NET_CORRELATED_DROP.domain(), Severity.MAINTENANCE,
                DtcCode.DIAG_NET_CORRELATED_DROP.subsystemType(), rapProfile, "Portal comms drops", Map.of()));
        assertEquals("rapiscan-rpm", rapNet.advisorId());
        assertTrue(rapNet.referenceTags().contains("SHARED-NETWORK-FABRIC"));
        assertTrue(rapNet.referenceTags().contains("PORTAL-COMMS"));
        assertTrue(rapNet.referenceTags().contains("QUALIFIED-TECH-REVIEW"));

        DiagnosticIndicator cam = findDtc(res, DtcCode.DIAG_CAM_OPTICS_OCR, "lane-occ");
        assertNotNull(cam);
        assertEquals("camera-ocr", cam.advisorId);
        assertTrue(cam.referenceTags.contains("OPTICS-AND-ILLUMINATION"));
        assertTrue(cam.referenceTags.contains("VEHICLE-OCR"));
    }

    @Test
    public void mobileNetworkHostStorageThermalAndUpsDetectors() {
        long endHour = NOW.getEpochSecond();

        // Mobile unit with battery decay (<360m), stabilization p95 >300s, K-40 drift 2.6%, RTC skew 45s
        List<MobileHourRollup> mobSeries = new ArrayList<>();
        for (int d = 20; d >= 0; d--) {
            MobileHourRollup m = new MobileHourRollup();
            m.bucketHourEpochSec = endHour - (d * 86_400L);
            m.deviceUid = "urn:osh:mobile:rs350-01";
            m.label = "RS350-Unit01";
            m.deviceModel = "RS-350";
            m.firmwareVersion = "2.4.1";
            m.equipmentFamily = "MOBILE_RS350";
            m.estimatedFullRuntimeMin = d > 10 ? 540.0 : 340.0;
            m.coldStartStabP50Sec = 95.0;
            m.coldStartStabP95Sec = d == 0 ? 340.0 : 120.0;
            m.stabilizationLockLossCount = d <= 2 ? 2 : 0;
            m.k40PeakDriftPct = d == 0 ? 2.6 : 0.3;
            m.energyResolutionFwhmPct = d > 10 ? 6.8 : 8.5;
            m.rtcClockSkewMaxSec = d == 0 ? 45.0 : 1.0;
            mobSeries.add(m);
        }

        // Correlated 4-lane disconnect within 1.5s
        long burstMs = NOW.minusSeconds(3600).toEpochMilli();
        List<DisconnectEvent> drops = List.of(
                new DisconnectEvent(burstMs, "lane-1", "Lane01", 25),
                new DisconnectEvent(burstMs + 400, "lane-2", "Lane02", 25),
                new DisconnectEvent(burstMs + 900, "lane-3", "Lane03", 25),
                new DisconnectEvent(burstMs + 1400, "lane-4", "Lane04", 25)
        );

        // Host rollups: NVMe wear 86%, 4 thermal throttle hours, disk rising 72 -> 80% over 4 days (~2.5d to 85%),
        // NIC downgraded 1000 -> 100 Mbps, NTP 720ms, UPS 6 brownouts & runtime decay 60m -> 35m
        List<HostHourRollup> hostSeries = new ArrayList<>();
        for (int h = 96; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.osFamily = "Ubuntu 24.04 LTS";
            hr.nvmeWearPctUsed = 86.0;
            hr.nvmeAvailableSparePct = 12.0;
            hr.nvmeMediaErrors = 2L;
            hr.diskUsedPct = 72.0 + ((96 - h) / 96.0) * 8.0; // +2%/day -> reaches 85% in ~2.5 days
            hr.cpuTempCMax = (h <= 5) ? 90.0 : 58.0;
            hr.cpuThermalThrottleDelta = (h <= 5) ? 1 : 0;
            hr.nicLinkSpeedMbps = h > 10 ? 1000 : 100;
            hr.ntpMaxOffsetMs = h == 0 ? 720.0 : 2.0;
            hr.hoursSinceVerifiedBackup = 60.0;
            hr.backupEnabled = true;
            hr.upsStatus = "ONLINE";
            hr.upsBrownoutCount = (h % 16 == 0) ? 1 : 0; // 7 brownouts
            hr.upsFullChargeRuntimeMin = h > 48 ? 60.0 : 35.0; // 41% decay
            hostSeries.add(hr);
        }

        HostHealthStatus hostSnap = new HostHealthStatus(
                true, true, false, 900L, 10L, NOW.toString(), NOW.toString(),
                "Ubuntu 24.04 LTS", "Samsung PM9A3", 86.0, 12.0, 2L, 0L, 48.0, 1.2,
                10.0, 60.0, true, 80.0, 400_000_000_000L, 500_000_000_000L,
                84.0, 10L, 100, 0L, 0L, 4L, 720.0, false, null
        );
        UpsStatus upsSnap = new UpsStatus(
                true, true, false, 90L, 5L, UpsStatusInspector.STATUS_ONLINE,
                "nut", "ups0", "Eaton 5P", "OL", false, false, true, false, false,
                100.0, 2100L, 35.0, 118.0, null, NOW.toString(), NOW.toString(), null
        );
        GatewayTlsStatus tlsSnap = new GatewayTlsStatus(
                true, "WARNING", 14L,
                NOW.minusSeconds(86400).toString(), NOW.plusSeconds(14 * 86400L).toString(),
                "CN=oscar", "CN=oscar", false
        );

        EvaluationResult res = evaluate(
                Map.of(),
                Map.of("urn:osh:mobile:rs350-01", mobSeries),
                hostSeries,
                drops,
                List.of(),
                Map.of(),
                hostSnap,
                upsSnap,
                tlsSnap
        );

        DiagnosticIndicator mob = findDtc(res, DtcCode.DIAG_MOBILE_STAB_BATT);
        assertNotNull(mob);
        assertEquals("mobile-spectroscopic", mob.advisorId);
        assertEquals(Severity.MAINTENANCE.name(), mob.severity);

        DiagnosticIndicator net = findDtc(res, DtcCode.DIAG_NET_CORRELATED_DROP);
        assertNotNull(net);
        assertEquals(1, res.correlatedOutageGroups().size());
        assertEquals(4, res.correlatedOutageGroups().get(0).affectedLaneUids().size());
        assertEquals("host-ups", net.advisorId);

        DiagnosticIndicator host = findDtc(res, DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertNotNull(host);
        assertEquals(Severity.CRITICAL.name(), host.severity);
        assertTrue(host.referenceTags.contains("STORAGE-HEALTH"));
        assertTrue(host.referenceTags.contains("TLS-CERT-EXPIRY"));

        DiagnosticIndicator ups = findDtc(res, DtcCode.DIAG_UPS_POWER_QUALITY);
        assertNotNull(ups);
        assertEquals(Severity.CRITICAL.name(), ups.severity);
        assertTrue(ups.referenceTags.contains("UPS-POWER-QUALITY"));
        assertTrue(ups.referenceTags.contains("POWER-AND-BATTERY"));
    }

    @Test
    public void smartRearmingStateMachineRearmsOnExpiryRateEscalationAndSeverityEscalation() {
        long endHour = NOW.getEpochSecond();
        List<LaneHourRollup> ghSeries = new ArrayList<>();
        for (int h = 48; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-rearm", "LaneRearm", "RAPISCAN_RPM", endHour - h * 3600L, 120.0, 1.4);
            if (h < 6) {
                r.gammaHighCount = 1;
                r.gammaHighQuickRecoveryCount = 1;
            }
            ghSeries.add(r);
        }
        Map<String, List<LaneHourRollup>> lanes = Map.of("lane-rearm", ghSeries);

        // Initial trigger
        EvaluationResult first = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        DiagnosticIndicator ind = findDtc(first, DtcCode.DIAG_GAMMA_HIGH_REPEAT);
        assertNotNull(ind);
        assertEquals(IndicatorState.ACTIVE.name(), ind.state);

        // 1. Snooze for 24h at baseline rate -> remains SNOOZED before expiry
        ind.state = IndicatorState.SNOOZED.name();
        ind.ack = new AckMetadata("SNOOZE_24H", "op1", NOW.toString(), NOW.plusSeconds(86_400L).toString(), "watching", ind.currentRateMetric, 0);
        EvaluationResult whileSnoozed = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(ind.key(), ind), null, null, null);
        assertEquals(IndicatorState.SNOOZED.name(), findDtc(whileSnoozed, DtcCode.DIAG_GAMMA_HIGH_REPEAT).state);

        // 2. Snooze expires -> auto-rearms to ACTIVE and increments rearmCount
        ind.ack.until = NOW.minusSeconds(60L).toString();
        EvaluationResult afterExpiry = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(ind.key(), ind), null, null, null);
        DiagnosticIndicator rearmedExpiry = findDtc(afterExpiry, DtcCode.DIAG_GAMMA_HIGH_REPEAT);
        assertEquals(IndicatorState.ACTIVE.name(), rearmedExpiry.state);
        assertEquals(1, rearmedExpiry.ack.rearmCount);

        // 3. DISMISSED_AT_BASELINE -> stays dismissed at same rate, auto-rearms at >=2.0x rate escalation
        rearmedExpiry.state = IndicatorState.DISMISSED_AT_BASELINE.name();
        rearmedExpiry.ack.baselineRate = rearmedExpiry.currentRateMetric;
        EvaluationResult stillDismissed = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(rearmedExpiry.key(), rearmedExpiry), null, null, null);
        assertEquals(IndicatorState.DISMISSED_AT_BASELINE.name(), findDtc(stillDismissed, DtcCode.DIAG_GAMMA_HIGH_REPEAT).state);

        // Double the fault rate (>=2.0x)
        for (int i = ghSeries.size() - 6; i < ghSeries.size(); i++) {
            ghSeries.get(i).gammaHighQuickRecoveryCount = 3;
            ghSeries.get(i).gammaHighCount = 3;
        }
        EvaluationResult rateEscalated = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(rearmedExpiry.key(), rearmedExpiry), null, null, null);
        DiagnosticIndicator rearmedRate = findDtc(rateEscalated, DtcCode.DIAG_GAMMA_HIGH_REPEAT);
        assertEquals(IndicatorState.ACTIVE.name(), rearmedRate.state);
        assertEquals(2, rearmedRate.ack.rearmCount);
    }

    @Test
    public void modularAdvisorRegistrySupportsCustomPluginPriorityAndGenericFallback() {
        EquipmentDiagnosticAdvisor customVendor = new EquipmentDiagnosticAdvisor() {
            @Override public String advisorId() { return "custom-third-party"; }
            @Override public String displayName() { return "Custom Third-Party Vendor"; }
            @Override public List<String> supportedFamilies() { return List.of("ACME_RPM"); }
            @Override public int priority() { return 5; }
            @Override public boolean supports(EquipmentProfile p) { return p != null && "ACME_RPM".equals(p.equipmentFamily()); }
            @Override public Optional<AdvisorGuidance> advise(DiagnosticContext ctx) {
                return Optional.of(new AdvisorGuidance(advisorId(), "Acme impact", List.of("Acme cause"), List.of("Run Acme self-test"), null, List.of("ACME-01")));
            }
        };
        List<EquipmentDiagnosticAdvisor> all = new ArrayList<>(EquipmentDiagnosticAdvisorRegistry.defaultAdvisors(null));
        all.add(customVendor);
        EquipmentDiagnosticAdvisorRegistry reg = new EquipmentDiagnosticAdvisorRegistry(all);

        // Custom plugin wins for ACME_RPM
        AdvisorGuidance acme = reg.advise(new DiagnosticContext(
                DtcCode.DIAG_GAMMA_DIURNAL.code(),
                DtcCode.DIAG_GAMMA_DIURNAL.domain(),
                Severity.MAINTENANCE,
                DtcCode.DIAG_GAMMA_DIURNAL.subsystemType(),
                new EquipmentProfile("ACME_RPM", "AcmeSensor", "Acme-9000", "GAMMA", "lane-acme", "LaneAcme"),
                "Observed swing",
                Map.of()
        ));
        assertEquals("custom-third-party", acme.advisorId());
        assertTrue(acme.referenceTags().contains("ACME-01"));

        // Completely unknown vendor falls back cleanly to generic-fallback (Integer.MAX_VALUE)
        AdvisorGuidance unknown = reg.advise(new DiagnosticContext(
                DtcCode.DIAG_GAMMA_DIURNAL.code(),
                DtcCode.DIAG_GAMMA_DIURNAL.domain(),
                Severity.MAINTENANCE,
                DtcCode.DIAG_GAMMA_DIURNAL.subsystemType(),
                new EquipmentProfile("UNKNOWN_VENDOR_XYZ", "UnknownDriver", "Model-Z", "GAMMA", "lane-z", "LaneZ"),
                "Observed swing",
                Map.of()
        ));
        assertEquals("generic-fallback", unknown.advisorId());
        assertFalse(unknown.recommendedChecks().isEmpty());
    }

    @Test
    public void allBuiltInAdvisorsAvoidPrescriptiveInvasiveProcedureCodesAndEscalateComplexWork() {
        List<EquipmentProfile> profiles = List.of(
                new EquipmentProfile("RAPISCAN_RPM", "RapiscanSensor", "VM-250", "GAMMA", "lane-r", "LaneRap"),
                new EquipmentProfile("ASPECT_RPM", "AspectSensor", "Yantar-1A", "GAMMA", "lane-a", "LaneAsp"),
                new EquipmentProfile("MOBILE_RS350", "Rs350Sensor", "RS-350", "MOBILE", "mob-1", "RS350-01"),
                new EquipmentProfile("CAMERA_RTSP", "FfmpegCamera", "RTSP", "CAMERA", "cam-1", "Cam01"),
                new EquipmentProfile("HOST_SERVER", "HostAgent", "Ubuntu", "STORAGE", "host:server", "Host"),
                new EquipmentProfile("UPS_POWER", "UpsAgent", "Eaton", "UPS", "host:ups", "UPS"),
                new EquipmentProfile("UNKNOWN_VENDOR", "UnknownDriver", "Model-X", "GAMMA", "lane-u", "LaneU")
        );
        Set<DtcCode> requiresQualifiedEscalation = Set.of(
                DtcCode.DIAG_GAMMA_DIURNAL,
                DtcCode.DIAG_GAMMA_DRIFT,
                DtcCode.DIAG_GAMMA_ALIGNMENT,
                DtcCode.DIAG_GAMMA_HV_SHORT,
                DtcCode.DIAG_NEUTRON_CORONA,
                DtcCode.DIAG_NEUTRON_DRIFT,
                DtcCode.DIAG_RF_GAMMA_NEUTRON,
                DtcCode.DIAG_CONFIG_OR_REBOOT
        );

        for (EquipmentProfile profile : profiles) {
            for (DtcCode code : DtcCode.values()) {
                AdvisorGuidance g = REGISTRY.advise(new DiagnosticContext(
                        code.code(),
                        code.domain(),
                        code.defaultSeverity(),
                        code.subsystemType(),
                        profile,
                        "Observed telemetry deviation",
                        Map.of("repeatedGammaLow", true, "detectorMaskDisabled", true, "shortBatteryRuntime", true)
                ));
                assertNotNull(g);
                for (String tag : g.referenceTags()) {
                    assertFalse("No numbered external maintenance procedure code in referenceTags (" + g.advisorId() + "/" + code.code() + "): " + tag,
                            tag.toUpperCase(Locale.ROOT).matches(".*-(?:CM|RM)\\d+.*"));
                }
                String joinedChecks = String.join(" ", g.recommendedChecks()).toLowerCase(Locale.ROOT);
                assertFalse("No numbered external maintenance procedure code in recommendedChecks (" + g.advisorId() + "/" + code.code() + ")",
                        joinedChecks.matches(".*-(?:cm|rm)\\d+.*"));
                assertFalse("No prescriptive board/divider/PMT replacement instructions in recommendedChecks",
                        joinedChecks.contains("vd-580") || joinedChecks.contains("mca8000d") || joinedChecks.contains("fair-rite"));
                if (requiresQualifiedEscalation.contains(code)
                        && !profile.equipmentFamily().equals("CAMERA_RTSP")
                        && !profile.equipmentFamily().equals("HOST_SERVER")
                        && !profile.equipmentFamily().equals("UPS_POWER")
                        && !profile.equipmentFamily().equals("MOBILE_RS350")) {
                    assertTrue("Complex detector DTC " + code.code() + " (" + g.advisorId() + ") must advise coordinating with qualified personnel",
                            joinedChecks.contains("qualified") || joinedChecks.contains("reachback"));
                }
            }
        }
    }

    @Test
    public void configOrRebootDetectorCatchesPowerCycleParameterDriftDetectorMaskDropAndClockSkew() throws Exception {
        Instant baseMidnight = Instant.parse("2026-12-01T00:02:00Z");
        Instant evalNow = Instant.parse("2026-12-03T02:00:00Z");
        Clock clock = Clock.fixed(evalNow, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("config-reboot-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent-cfg");
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), new SubsystemDiagnosticsConfig(), stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthDetectorsAndRearmTest.class)
        );

        String laneUid = "urn:osh:system:lane:cfg-01";
        // 1. Normal midnight setup baseline (00:02 UTC -> within 15 min, establishes baseline)
        mgr.recordDailyFileLine(laneUid, "LaneCfg01", "RAPISCAN_RPM", "", baseMidnight, "SG1,500,5,5,10,7.0");
        mgr.recordDailyFileLine(laneUid, "LaneCfg01", "RAPISCAN_RPM", "", baseMidnight, "SG2,1111,0.069,0.455,1,1001,A");
        mgr.recordDailyFileLine(laneUid, "LaneCfg01", "RAPISCAN_RPM", "", baseMidnight, "SG3,0.069,0.455,20,0.0,1.10.1");
        mgr.recordDailyFileLine(laneUid, "LaneCfg01", "RAPISCAN_RPM", "", baseMidnight.plusSeconds(60), "GX,42,1500");

        // 2. Mid-day GX counter reset (42 -> 1 at 14:00 UTC) -> unexpected power cycle!
        Instant midDay = Instant.parse("2026-12-01T14:00:00Z");
        mgr.recordDailyFileLine(laneUid, "LaneCfg01", "RAPISCAN_RPM", "", midDay, "GX,1,1500");

        // 3. Skewed midnight rollover next day (00:24 UTC -> 24 min > 15 min skew)
        Instant skewedMidnight = Instant.parse("2026-12-02T00:24:00Z");
        mgr.recordDailyFileLine(laneUid, "LaneCfg01", "RAPISCAN_RPM", "", skewedMidnight, "SG1,500,5,5,10,7.0");

        // Evaluate after reboot + clock skew (no mask drop yet -> ADVISORY)
        EvaluationResult advisoryRes = mgr.evaluateAndFlushNow();
        DiagnosticIndicator advCfg = findDtc(advisoryRes, DtcCode.DIAG_CONFIG_OR_REBOOT, laneUid);
        assertNotNull("Unexpected power cycle + clock skew must emit DIAG-CONFIG-OR-REBOOT", advCfg);
        assertEquals(Severity.ADVISORY.name(), advCfg.severity);
        assertTrue(advCfg.observedText.contains("power cycle"));
        assertTrue(advCfg.observedText.contains("24 min"));

        // 4. Mid-day program-mode edit changing nSigma (7.0 -> 9.0) and masking detector g4 offline (1111 -> 1110) -> MAINTENANCE!
        Instant editTime = Instant.parse("2026-12-02T15:00:00Z");
        mgr.recordDailyFileLine(laneUid, "LaneCfg01", "RAPISCAN_RPM", "", editTime, "SG1,500,5,5,10,9.0");
        mgr.recordDailyFileLine(laneUid, "LaneCfg01", "RAPISCAN_RPM", "", editTime, "SG2,1110,0.069,0.455,1,1001,A");

        EvaluationResult maintRes = mgr.evaluateAndFlushNow();
        DiagnosticIndicator maintCfg = findDtc(maintRes, DtcCode.DIAG_CONFIG_OR_REBOOT, laneUid);
        assertNotNull(maintCfg);
        assertEquals("Detector mask drop in SG2 must escalate DIAG-CONFIG-OR-REBOOT to MAINTENANCE",
                Severity.MAINTENANCE.name(), maintCfg.severity);
        assertTrue(maintCfg.observedText.contains("1110"));
        assertTrue(maintCfg.observedText.contains("nSigma"));
        assertTrue(maintCfg.referenceTags.contains("DETECTOR-MASK"));
        assertTrue(maintCfg.referenceTags.contains("CONFIG-AND-BASELINE"));
    }

    @Test
    public void deadOccupancySensorStuckEveryOccAlarmRepeatedGammaLowAndShortBackupBatteryRuntime() {
        long endHour = NOW.getEpochSecond();
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // Active peer lane: 24 occupancies/day over 48h (1/hour)
        List<LaneHourRollup> peerActive = new ArrayList<>();
        // Dead occupancy lane ("Will Not Occupy"): online 48h with 0 offline, 0 occupancies
        List<LaneHourRollup> deadOccLane = new ArrayList<>();
        // Stuck every-occupancy alarming lane: 10 occupancies in 24h, 9 alarmed (90% >= 85%)
        List<LaneHourRollup> stuckAlarmLane = new ArrayList<>();
        // Repeated Gamma Low (GL) lane: nominal Fano (1.02), zero spikes, but 5 GL faults in 7d (3 in 24h)
        List<LaneHourRollup> glLane = new ArrayList<>();

        for (int h = 72; h >= 0; h--) {
            long ts = endHour - (h * 3600L);

            LaneHourRollup p = nominalLaneHour("lane-peer-active", "LanePeerActive", "RAPISCAN_RPM", ts, 120.0, 1.4);
            p.occupancyCount = 1; // 24/day
            p.speedSampleCount = 1;
            p.speedModeKph = 8.0;
            peerActive.add(p);

            LaneHourRollup d = nominalLaneHour("lane-dead-occ", "LaneDeadOcc", "RAPISCAN_RPM", ts, 120.0, 1.4);
            d.occupancyCount = 0;
            d.rpmOfflineSeconds = 0;
            deadOccLane.add(d);

            LaneHourRollup st = nominalLaneHour("lane-stuck-alarm", "LaneStuckAlarm", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (h <= 9) {
                st.occupancyCount = 1;
                st.gammaAlarmCount = (h == 0) ? 0 : 1; // 9 of 10 = 90%
                st.speedSampleCount = 1;
                st.speedModeKph = 8.0;
            }
            stuckAlarmLane.add(st);

            LaneHourRollup gl = nominalLaneHour("lane-gl-repeat", "LaneGlRepeat", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (h == 2 || h == 6 || h == 10 || h == 40 || h == 60) {
                gl.gammaLowCount = 1; // 5 in 7d, 3 in 24h, Fano remains 1.05
            }
            glLane.add(gl);
        }

        lanes.put("lane-peer-active", peerActive);
        lanes.put("lane-dead-occ", deadOccLane);
        lanes.put("lane-stuck-alarm", stuckAlarmLane);
        lanes.put("lane-gl-repeat", glLane);

        // AC power outage (simultaneous tamper across 2 lanes) followed 45 min later by RPM comm loss (<120m!)
        long outageStartMs = NOW.minusSeconds(7200).toEpochMilli();
        List<TamperEvent> tampers = List.of(
                new TamperEvent(outageStartMs, "lane-peer-active", "LanePeerActive", 3600),
                new TamperEvent(outageStartMs + 8_000L, "lane-dead-occ", "LaneDeadOcc", 3600)
        );
        List<DisconnectEvent> disconnects = List.of(
                new DisconnectEvent(outageStartMs + (45L * 60_000L), "lane-dead-occ", "LaneDeadOcc", 600)
        );

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), disconnects, tampers, Map.of(), null, null, null);

        // 1. Dead Occupancy Sensor ("Will Not Occupy")
        DiagnosticIndicator deadOcc = findDtc(res, DtcCode.DIAG_OCC_SPEED_ANOMALY, "lane-dead-occ");
        assertNotNull("Online lane with 0 occupancies over 48h while peer averages 24/day must trigger DIAG-OCC-SPEED-ANOMALY", deadOcc);
        assertEquals(Severity.ADVISORY.name(), deadOcc.severity);
        assertTrue(deadOcc.observedText.contains("0 occupancies over 48+ hours"));
        assertTrue(deadOcc.referenceTags.contains("OCCUPANCY-SENSORS"));

        // 2. Stuck Every-Occupancy Alarming -> escalated to MAINTENANCE
        DiagnosticIndicator stuck = findDtc(res, DtcCode.DIAG_OCC_SPEED_ANOMALY, "lane-stuck-alarm");
        assertNotNull("Lane alarming on 90% of >=5 occupancies in 24h must trigger DIAG-OCC-SPEED-ANOMALY", stuck);
        assertEquals(Severity.MAINTENANCE.name(), stuck.severity);
        assertTrue(stuck.observedText.contains("Alarming on nearly every occupancy"));
        assertTrue(stuck.referenceTags.contains("ALARM-RATE-REVIEW"));

        // 3. Repeated Gamma Low (GL) faults without elevated Fano ratio
        DiagnosticIndicator glInd = findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-gl-repeat");
        assertNotNull("Repeated Gamma Low (GL) faults must trigger DIAG-GAMMA-HV-SHORT even with nominal Fano", glInd);
        assertEquals(Severity.MAINTENANCE.name(), glInd.severity);
        assertTrue(glInd.observedText.contains("Gamma Low (GL)"));
        assertTrue(glInd.referenceTags.contains("GAMMA-LOW-FAULTS"));

        // 4. Measured RPM backup-battery runtime (<120 min) on AC outage
        DiagnosticIndicator pwr = findDtc(res, DtcCode.DIAG_POWER_LOSS_TAMPER, "site:power");
        assertNotNull(pwr);
        assertEquals(Severity.CRITICAL.name(), pwr.severity);
        assertTrue("Observed text must include measured 45 min backup survival duration",
                pwr.observedText.contains("45 min"));
        assertTrue(pwr.observedText.toLowerCase(Locale.ROOT).contains("aging backup battery"));
        assertTrue(pwr.referenceTags.contains("BACKUP-BATTERY-HEALTH"));
    }

    @Test
    public void subPoissonSiteBackgroundAndSmoothDiurnalRampAvoidFalseHvShortWhileRealFaultsStillFire() {
        long endHour = NOW.getEpochSecond();
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // 5 healthy lanes with smoothed/averaged sub-Poisson background (Fano ~ 0.01 across all channels & lanes)
        for (int i = 1; i <= 5; i++) {
            String uid = "lane-smooth-" + i;
            List<LaneHourRollup> s = new ArrayList<>();
            for (int h = 144; h >= 0; h--) {
                long ts = endHour - (h * 3600L);
                LaneHourRollup r = nominalLaneHour(uid, "LaneSmooth0" + i, "RAPISCAN_RPM", ts, 120.0, 1.4);
                r.gammaFanoRatio = 0.01;
                r.gammaChannelFano = new double[]{0.01, 0.01, 0.01, 0.01};
                s.add(r);
            }
            lanes.put(uid, s);
        }

        // Smooth diurnal thermal ramp lane (max Fano 4.6, zero bidirectional spikes -> diurnal ONLY, no HV short!)
        List<LaneHourRollup> diurnalSeries = new ArrayList<>();
        for (int h = 144; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            int hourOfDay = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();
            boolean afternoon = hourOfDay >= 14 && hourOfDay <= 17;
            LaneHourRollup r = nominalLaneHour("lane-diurnal-smooth", "Lane07", "RAPISCAN_RPM", ts,
                    afternoon ? 162.0 : 120.0, 1.4);
            r.gammaFanoRatio = afternoon ? 4.6 : 0.02;
            r.gammaChannelFano = afternoon ? new double[]{0.02, 4.6, 0.02, 4.4} : new double[]{0.01, 0.01, 0.01, 0.01};
            r.gammaChannelMeans = afternoon ? new double[]{30.0, 51.0, 30.0, 51.0} : new double[]{30.0, 30.0, 30.0, 30.0};
            r.gammaChannelMin = afternoon ? new double[]{29.0, 44.0, 29.0, 44.0} : new double[]{29.0, 29.0, 29.0, 29.0};
            r.gammaChannelMax = afternoon ? new double[]{31.0, 56.0, 31.0, 56.0} : new double[]{31.0, 31.0, 31.0, 31.0};
            diurnalSeries.add(r);
        }
        lanes.put("lane-diurnal-smooth", diurnalSeries);

        // Real HV arcing lane (max Fano 38.99 across 8h)
        List<LaneHourRollup> arcingSeries = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-arcing", "Lane24", "RAPISCAN_RPM", ts, 120.0, 1.4);
            r.gammaFanoRatio = h <= 8 ? 38.99 : 0.01;
            r.gammaChannelFano = h <= 8 ? new double[]{0.01, 0.01, 38.99, 0.01} : new double[]{0.01, 0.01, 0.01, 0.01};
            arcingSeries.add(r);
        }
        lanes.put("lane-arcing", arcingSeries);

        // Real collapsed/dead single channel (g2 = 0.5 cps vs 30 cps siblings)
        List<LaneHourRollup> deadChSeries = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-dead-ch", "LaneDeadCh", "RAPISCAN_RPM", ts, 90.5, 1.4);
            r.gammaFanoRatio = 0.01;
            r.gammaChannelFano = new double[]{0.01, 0.01, 0.01, 0.01};
            r.gammaChannelMeans = h <= 8 ? new double[]{30.0, 0.5, 30.0, 30.0} : new double[]{30.0, 30.0, 30.0, 30.0};
            deadChSeries.add(r);
        }
        lanes.put("lane-dead-ch", deadChSeries);

        // Isolated stuck single channel while sibling channels have normal Poisson Fano ~ 1.05
        List<LaneHourRollup> stuckSiblingSeries = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-stuck-sib", "LaneStuckSib", "RAPISCAN_RPM", ts, 120.0, 1.4);
            r.gammaFanoRatio = 0.95;
            r.gammaChannelFano = h <= 8 ? new double[]{0.01, 1.05, 1.02, 1.08} : new double[]{1.02, 1.05, 1.02, 1.08};
            stuckSiblingSeries.add(r);
        }
        lanes.put("lane-stuck-sib", stuckSiblingSeries);

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);

        for (int i = 1; i <= 5; i++) {
            assertNull("Sub-Poisson healthy peer lane-smooth-" + i + " must NOT false-fire DIAG-GAMMA-HV-SHORT",
                    findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-smooth-" + i));
        }
        assertNotNull("Smooth diurnal ramp must still fire DIAG-GAMMA-DIURNAL",
                findDtc(res, DtcCode.DIAG_GAMMA_DIURNAL, "lane-diurnal-smooth"));
        assertNull("Smooth diurnal ramp (Fano 4.6, 0 bidirectional spikes) must NOT false-fire DIAG-GAMMA-HV-SHORT",
                findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-diurnal-smooth"));

        DiagnosticIndicator arcing = findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-arcing");
        assertNotNull("Real HV arcing (Fano 38.99) must fire DIAG-GAMMA-HV-SHORT", arcing);
        assertEquals(Severity.CRITICAL.name(), arcing.severity);

        DiagnosticIndicator deadCh = findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-dead-ch");
        assertNotNull("Collapsed/dead single channel must fire DIAG-GAMMA-HV-SHORT", deadCh);
        assertEquals(Severity.CRITICAL.name(), deadCh.severity);

        DiagnosticIndicator stuckSib = findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-stuck-sib");
        assertNotNull("Isolated stuck channel alongside Poisson siblings must fire DIAG-GAMMA-HV-SHORT", stuckSib);
        assertEquals(Severity.CRITICAL.name(), stuckSib.severity);
    }

    @Test
    public void siteWideNoSpeedSensorsAndNormCargoBaselineAvoidFalseOccSpeedWhileRealOutliersStillFire() {
        long endHour = NOW.getEpochSecond();
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // 5 healthy NORM-port lanes: NO speed sensors installed (speedSampleCount=0, speedMissingOrZero=10/hr)
        // AND 6% natural NORM cargo gamma alarm rate (6 of 100 occupancies in 7d)
        for (int i = 1; i <= 5; i++) {
            String uid = "lane-norm-" + i;
            List<LaneHourRollup> s = new ArrayList<>();
            for (int h = 168; h >= 0; h--) {
                long ts = endHour - (h * 3600L);
                LaneHourRollup r = nominalLaneHour(uid, "LaneNorm0" + i, "RAPISCAN_RPM", ts, 120.0, 1.4);
                if (h < 10) {
                    r.occupancyCount = 10; // 100 occs in 7d
                    r.gammaAlarmCount = (h < 6) ? 1 : 0; // 6% NORM rate across all 5 healthy lanes
                    r.speedSampleCount = 0;
                    r.speedMissingOrZero = 10; // 100% missing because no physical speed sensor is installed
                }
                s.add(r);
            }
            lanes.put(uid, s);
        }

        // Outlier A: Ghost <1s occupancies (25 in 24h)
        List<LaneHourRollup> ghostLane = new ArrayList<>();
        for (int h = 168; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-ghost-out", "LaneGhost", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (h < 10) {
                r.occupancyCount = 10;
                r.gammaAlarmCount = (h < 6) ? 1 : 0;
                r.speedMissingOrZero = 10;
            }
            if (h == 2) {
                r.ghostOccupancyLt1s = 25;
            }
            ghostLane.add(r);
        }
        lanes.put("lane-ghost-out", ghostLane);

        // Outlier B: Had valid speed readings earlier in history (>7d ago), then lost speed sensor!
        List<LaneHourRollup> lostSpeedLane = new ArrayList<>();
        for (int h = 240; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-lost-speed", "LaneLostSpd", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (h == 200) {
                r.occupancyCount = 5;
                r.speedSampleCount = 5;
                r.speedModeKph = 8.0;
            } else if (h < 10) {
                r.occupancyCount = 10;
                r.gammaAlarmCount = (h < 6) ? 1 : 0;
                r.speedSampleCount = 0;
                r.speedMissingOrZero = 10;
            }
            lostSpeedLane.add(r);
        }
        lanes.put("lane-lost-speed", lostSpeedLane);

        // Outlier C: 20% gamma alarm rate vs 6% site peer median (> 6% * 2.2 = 13.2%)
        List<LaneHourRollup> highAlarmLane = new ArrayList<>();
        for (int h = 168; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-high-alarm", "LaneHighAlarm", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (h < 10) {
                r.occupancyCount = 10; // 100 occs
                r.gammaAlarmCount = 2; // 20% > 13.2% peer-normalized threshold
                r.speedMissingOrZero = 10;
            }
            highAlarmLane.add(r);
        }
        lanes.put("lane-high-alarm", highAlarmLane);

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);

        for (int i = 1; i <= 5; i++) {
            assertNull("Healthy NORM-port lane without physical speed sensors must NOT false-fire DIAG-OCC-SPEED-ANOMALY",
                    findDtc(res, DtcCode.DIAG_OCC_SPEED_ANOMALY, "lane-norm-" + i));
        }

        DiagnosticIndicator ghost = findDtc(res, DtcCode.DIAG_OCC_SPEED_ANOMALY, "lane-ghost-out");
        assertNotNull("Ghost occupancies outlier must still fire DIAG-OCC-SPEED-ANOMALY", ghost);
        assertTrue(ghost.observedText.contains("ghost (<1s)"));

        DiagnosticIndicator lostSpd = findDtc(res, DtcCode.DIAG_OCC_SPEED_ANOMALY, "lane-lost-speed");
        assertNotNull("Lane that previously reported valid speed and then lost it must still fire DIAG-OCC-SPEED-ANOMALY", lostSpd);
        assertTrue(lostSpd.observedText.contains("speed missing"));

        DiagnosticIndicator highAl = findDtc(res, DtcCode.DIAG_OCC_SPEED_ANOMALY, "lane-high-alarm");
        assertNotNull("20% gamma alarm outlier vs 6% site peer median must still fire DIAG-OCC-SPEED-ANOMALY", highAl);
        assertTrue(highAl.observedText.contains("site peer median"));
    }

    @Test
    public void isolatedNeutronPoissonTicksDoNotFalseFireCoronaWhileRealBurstsStillFire() {
        long endHour = NOW.getEpochSecond();
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // Healthy lane with 2 random Poisson tail noise ticks across 2 separate hours in 7d -> must NOT fire!
        List<LaneHourRollup> noiseLane = new ArrayList<>();
        for (int h = 144; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-n-noise", "LaneNoise", "RAPISCAN_RPM", ts, 120.0, 1.4);
            r.neutronChannelMax = new double[]{2.0, 2.0, 2.0, 2.0};
            if (h == 10 || h == 70) {
                r.neutronChannelSpikes = new int[]{0, 1, 0, 0}; // 2 total spikes across 2 hours
                r.neutronChannelMax = new double[]{1.0, 5.0, 1.0, 1.0}; // verify same-hour max doesn't double-count!
            }
            noiseLane.add(r);
        }
        lanes.put("lane-n-noise", noiseLane);

        // Real bursty corona lane: 6 spikes across 2 hours on n2 -> MUST fire!
        List<LaneHourRollup> burstLane = new ArrayList<>();
        for (int h = 144; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = nominalLaneHour("lane-n-burst", "LaneBurst", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (h == 12 || h == 36) {
                r.neutronChannelSpikes = new int[]{0, 3, 0, 0}; // 6 spikes across 2 hours >= 5 && >= 2h
            }
            burstLane.add(r);
        }
        lanes.put("lane-n-burst", burstLane);

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        assertNull("2 isolated Poisson noise ticks in 7d must NOT false-fire DIAG-NEUTRON-CORONA",
                findDtc(res, DtcCode.DIAG_NEUTRON_CORONA, "lane-n-noise"));
        assertNotNull("Real bursty single-channel neutron corona (>=5 spikes across >=2 hours) must fire DIAG-NEUTRON-CORONA",
                findDtc(res, DtcCode.DIAG_NEUTRON_CORONA, "lane-n-burst"));
    }

    @Test
    public void configOrRebootFiltersSimultaneousSiteRolloverWhilePreservingIsolatedResetAndSg2MaskDrop() {
        long endHour = NOW.getEpochSecond();
        long rolloverHour = endHour - (12L * 3600L);
        long isolatedHour = endHour - (6L * 3600L);
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // 4 lanes all reset in the exact same UTC hour (e.g., local-timezone midnight rollover or planned site restart)
        for (int idx = 1; idx <= 4; idx++) {
            String uid = "lane-roll-" + idx;
            String label = "LaneRoll" + idx;
            List<LaneHourRollup> list = new ArrayList<>();
            for (int h = 48; h >= 0; h--) {
                long ts = endHour - (h * 3600L);
                LaneHourRollup r = nominalLaneHour(uid, label, "RAPISCAN_RPM", ts, 120.0, 1.4);
                if (ts == rolloverHour) {
                    r.unexpectedPowerCycleCount = 1; // Site-wide simultaneous 4-lane rollover -> must be filtered!
                    if (idx == 3) {
                        r.detectorDisabledMaskChanged = 1; // SG2 mask drop during rollover hour -> MUST survive!
                        r.latestDetectorMask = "1110";
                    }
                    if (idx == 4) {
                        r.setupConfigChangeCount = 1; // Setup change during rollover hour -> MUST survive!
                        r.setupChangeSummary = "nSigma 7.00->9.00";
                    }
                }
                if (idx == 2 && ts == isolatedHour) {
                    r.unexpectedPowerCycleCount = 1; // Isolated single-lane reset -> MUST fire!
                }
                list.add(r);
            }
            lanes.put(uid, list);
        }

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        assertNull("Lane with ONLY simultaneous >=3-lane rollover must NOT fire DIAG-CONFIG-OR-REBOOT",
                findDtc(res, DtcCode.DIAG_CONFIG_OR_REBOOT, "lane-roll-1"));

        DiagnosticIndicator isolated = findDtc(res, DtcCode.DIAG_CONFIG_OR_REBOOT, "lane-roll-2");
        assertNotNull("Isolated single-lane reset must still fire DIAG-CONFIG-OR-REBOOT", isolated);
        assertEquals(Severity.ADVISORY.name(), isolated.severity);

        DiagnosticIndicator sg2Drop = findDtc(res, DtcCode.DIAG_CONFIG_OR_REBOOT, "lane-roll-3");
        assertNotNull("SG2 detector mask drop must still fire even during rollover hour", sg2Drop);
        assertEquals(Severity.MAINTENANCE.name(), sg2Drop.severity);
        assertTrue(sg2Drop.observedText.contains("1110"));

        DiagnosticIndicator cfgEdit = findDtc(res, DtcCode.DIAG_CONFIG_OR_REBOOT, "lane-roll-4");
        assertNotNull("Setup parameter change must still fire even during rollover hour", cfgEdit);
        assertTrue(cfgEdit.observedText.contains("nSigma"));
    }

    @Test
    public void gammaDriftDetectsGradual90DayMonotonicPmtAgingRampAndRejectsNoisyOscillation() {
        long endHour = NOW.getEpochSecond();
        int totalDays = 90;
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // 5 stable peer lanes (~1000 cps with shared seasonal wave + shared 3h rainstorm on day 45)
        for (int p = 1; p <= 5; p++) {
            String uid = "lane-peer-" + p;
            List<LaneHourRollup> list = new ArrayList<>();
            for (int d = totalDays - 1; d >= 0; d--) {
                double seasonal = 1.0 + 0.03 * Math.sin((2.0 * Math.PI * d) / 60.0);
                for (int hr = 0; hr < 24; hr += 4) { // 6 clean samples/day across 90 days
                    long ts = endHour - (d * 86_400L) - ((20L - hr) * 3600L);
                    double g = 1000.0 * seasonal;
                    if (d == 45 && hr == 8) {
                        g *= 1.25; // Rainfall washout peak
                    }
                    list.add(nominalLaneHour(uid, "Peer" + p, "RAPISCAN_RPM", ts, g, 1.4));
                }
            }
            lanes.put(uid, list);
        }

        // Lane 4: Gradual 90-day monotonic -10.5% PMT aging ramp (far below 14-day 15% step threshold!)
        List<LaneHourRollup> rampLane = new ArrayList<>();
        // Lane 5: Severe 90-day monotonic -18% PMT aging ramp -> escalates to MAINTENANCE
        List<LaneHourRollup> severeRampLane = new ArrayList<>();
        // Lane 6: Noisy non-monotonic oscillation swinging +-12% across fortnights -> must NOT fire!
        List<LaneHourRollup> noisyLane = new ArrayList<>();

        for (int d = totalDays - 1; d >= 0; d--) {
            double progress = (double) (totalDays - 1 - d) / (double) (totalDays - 1); // 0.0 at earliest -> 1.0 at latest
            double seasonal = 1.0 + 0.03 * Math.sin((2.0 * Math.PI * d) / 60.0);
            int fortnightIdx = (totalDays - 1 - d) / 14;
            double noisyMult = switch (fortnightIdx % 4) {
                case 0 -> 1.08;
                case 1 -> 0.90;
                case 2 -> 1.09;
                default -> 0.92;
            };
            for (int hr = 0; hr < 24; hr += 4) {
                long ts = endHour - (d * 86_400L) - ((20L - hr) * 3600L);
                double rainMult = (d == 45 && hr == 8) ? 1.25 : 1.0;
                double gRamp = 1000.0 * seasonal * (1.0 - 0.105 * progress) * rainMult;
                double gSevere = 1000.0 * seasonal * (1.0 - 0.180 * progress) * rainMult;
                double gNoisy = 1000.0 * seasonal * noisyMult * rainMult;
                rampLane.add(nominalLaneHour("lane-ramp-10", "Ramp10", "RAPISCAN_RPM", ts, gRamp, 1.4));
                severeRampLane.add(nominalLaneHour("lane-ramp-18", "Ramp18", "RAPISCAN_RPM", ts, gSevere, 1.4));
                noisyLane.add(nominalLaneHour("lane-noisy", "NoisyLane", "RAPISCAN_RPM", ts, gNoisy, 1.4));
            }
        }
        lanes.put("lane-ramp-10", rampLane);
        lanes.put("lane-ramp-18", severeRampLane);
        lanes.put("lane-noisy", noisyLane);

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);

        DiagnosticIndicator advRamp = findDtc(res, DtcCode.DIAG_GAMMA_DRIFT, "lane-ramp-10");
        assertNotNull("Gradual 90d monotonic -10.5% ramp must trigger DIAG-GAMMA-DRIFT", advRamp);
        assertEquals(Severity.ADVISORY.name(), advRamp.severity);
        assertTrue(advRamp.observedText.contains("PMT/HV aging drift"));

        DiagnosticIndicator maintRamp = findDtc(res, DtcCode.DIAG_GAMMA_DRIFT, "lane-ramp-18");
        assertNotNull("Severe 90d monotonic -18% ramp must trigger MAINTENANCE DIAG-GAMMA-DRIFT", maintRamp);
        assertEquals(Severity.MAINTENANCE.name(), maintRamp.severity);

        assertNull("Non-monotonic noisy oscillation must NOT false-fire long-term DIAG-GAMMA-DRIFT",
                findDtc(res, DtcCode.DIAG_GAMMA_DRIFT, "lane-noisy"));
        assertNull("Stable peer lane must NOT trigger DIAG-GAMMA-DRIFT",
                findDtc(res, DtcCode.DIAG_GAMMA_DRIFT, "lane-peer-1"));
    }

    @Test
    public void gammaDriftDetects180DayLinearTenPercentPmtAgingRamp() {
        long endHour = NOW.getEpochSecond();
        int totalDays = 180;
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        for (int p = 1; p <= 4; p++) {
            String uid = "lane-peer180-" + p;
            List<LaneHourRollup> list = new ArrayList<>();
            for (int d = totalDays - 1; d >= 0; d--) {
                double seasonal = 1.0 + 0.06 * Math.sin((2.0 * Math.PI * d) / 365.0);
                for (int hr = 0; hr < 24; hr += 6) {
                    long ts = endHour - (d * 86_400L) - ((18L - hr) * 3600L);
                    list.add(nominalLaneHour(uid, "Peer180-" + p, "RAPISCAN_RPM", ts, 125.0 * seasonal, 1.8));
                }
            }
            lanes.put(uid, list);
        }

        // Textbook 180-day +10.5% linear upward PMT ramp (~+1.75%/month, matching Lane09 10-year archive)
        List<LaneHourRollup> ramp180 = new ArrayList<>();
        for (int d = totalDays - 1; d >= 0; d--) {
            double progress = (double) (totalDays - 1 - d) / (double) (totalDays - 1);
            double seasonal = 1.0 + 0.06 * Math.sin((2.0 * Math.PI * d) / 365.0);
            for (int hr = 0; hr < 24; hr += 6) {
                long ts = endHour - (d * 86_400L) - ((18L - hr) * 3600L);
                ramp180.add(nominalLaneHour("lane-ramp-180", "Lane09", "RAPISCAN_RPM", ts,
                        125.0 * seasonal * (1.0 + 0.105 * progress), 1.8));
            }
        }
        lanes.put("lane-ramp-180", ramp180);

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        DiagnosticIndicator ind = findDtc(res, DtcCode.DIAG_GAMMA_DRIFT, "lane-ramp-180");
        assertNotNull("180-day linear +10.5% PMT aging ramp must trigger DIAG-GAMMA-DRIFT", ind);
        assertEquals(Severity.ADVISORY.name(), ind.severity);
        assertTrue(ind.observedText.contains("PMT/HV aging drift"));
        assertTrue(ind.observedText.contains("drifted upward"));
    }

    @Test
    public void resolvePostResolutionCutoffSuppressesPreResolutionHistoryAndRearmsOnNewPostResolutionData() {
        long t0Hour = NOW.getEpochSecond();
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // 4-lane site (SITE_MEDIAN peer normalization): lanes 1-3 nominal, lane 4 has multi-day diurnal + GH repeat
        for (int idx = 1; idx <= 4; idx++) {
            String uid = "urn:osh:system:lane:cut-0" + idx;
            String label = "CutLane0" + idx;
            List<LaneHourRollup> list = new ArrayList<>();
            for (int h = 120; h >= 0; h--) {
                long ts = t0Hour - (h * 3600L);
                int hourOfDay = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();
                LaneHourRollup r = nominalLaneHour(uid, label, "RAPISCAN_RPM", ts, 120.0, 1.4);
                if (idx == 4) {
                    if (hourOfDay >= 15 && hourOfDay <= 17) {
                        r.gammaBgMean = 160.0;
                        r.gammaChannelMeans = new double[]{31.0, 49.0, 31.0, 49.0};
                    }
                    if (h == 0 || h == 4 || h == 10 || h == 30 || h == 50) {
                        r.gammaHighCount = 1;
                        r.gammaHighQuickRecoveryCount = 1;
                    }
                }
                list.add(r);
            }
            lanes.put(uid, list);
        }

        // Initial evaluation at NOW -> both DIAG-GAMMA-DIURNAL and DIAG-GAMMA-HIGH-REPEAT are ACTIVE
        EvaluationResult initial = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        assertEquals(PeerBaselineNormalizer.PEER_MODE_SITE_MEDIAN, initial.peerBaseline().peerMode());
        DiagnosticIndicator diurnal = findDtc(initial, DtcCode.DIAG_GAMMA_DIURNAL, "urn:osh:system:lane:cut-04");
        DiagnosticIndicator gh = findDtc(initial, DtcCode.DIAG_GAMMA_HIGH_REPEAT, "urn:osh:system:lane:cut-04");
        assertNotNull(diurnal);
        assertNotNull(gh);
        assertEquals(IndicatorState.ACTIVE.name(), diurnal.state);
        assertEquals(IndicatorState.ACTIVE.name(), gh.state);

        // Operator marks both RESOLVED at NOW + 15m (mid-hour -> pre-repair t0Hour partial bucket must be excluded!)
        Instant resolvedAt = NOW.plusSeconds(900L);
        diurnal.state = IndicatorState.RESOLVED.name();
        diurnal.resolvedAt = resolvedAt.toString();
        diurnal.ack = new AckMetadata("RESOLVE", "tech1", resolvedAt.toString(), null, "Replaced PMT", diurnal.currentRateMetric, 0);

        gh.state = IndicatorState.RESOLVED.name();
        gh.resolvedAt = resolvedAt.toString();
        gh.ack = new AckMetadata("RESOLVE", "tech1", resolvedAt.toString(), null, "Shielded X-ray gap", gh.currentRateMetric, 0);

        Map<String, DiagnosticIndicator> prevResolved = new LinkedHashMap<>();
        prevResolved.put(diurnal.key(), diurnal);
        prevResolved.put(gh.key(), gh);

        // Even adding another fault into the pre-repair partial bucket (t0Hour < resolvedAt) must NOT re-arm!
        List<LaneHourRollup> lane4 = lanes.get("urn:osh:system:lane:cut-04");
        lane4.get(lane4.size() - 1).gammaHighCount = 4;
        lane4.get(lane4.size() - 1).gammaHighQuickRecoveryCount = 4;

        // Immediate refresh 5 minutes after RESOLVE -> both MUST stay RESOLVED with rearmCount == 0
        EvaluationResult afterResolve = SubsystemHealthEvaluator.evaluate(
                lanes, Map.of(), List.of(), List.of(), List.of(), prevResolved,
                null, null, null, REGISTRY, CFG, resolvedAt.plusSeconds(300L));
        assertEquals(PeerBaselineNormalizer.PEER_MODE_SITE_MEDIAN, afterResolve.peerBaseline().peerMode());
        DiagnosticIndicator diurnalStillRes = findDtc(afterResolve, DtcCode.DIAG_GAMMA_DIURNAL, "urn:osh:system:lane:cut-04");
        DiagnosticIndicator ghStillRes = findDtc(afterResolve, DtcCode.DIAG_GAMMA_HIGH_REPEAT, "urn:osh:system:lane:cut-04");
        assertNotNull(diurnalStillRes);
        assertNotNull(ghStillRes);
        assertEquals("Pre-resolution history must not immediately re-arm RESOLVED diurnal indicator",
                IndicatorState.RESOLVED.name(), diurnalStillRes.state);
        assertEquals(0, diurnalStillRes.ack.rearmCount);
        assertEquals("Pre-resolution history (including partial hour bucket) must not re-arm RESOLVED GH indicator",
                IndicatorState.RESOLVED.name(), ghStillRes.state);
        assertEquals(0, ghStillRes.ack.rearmCount);

        // Add NEW post-resolvedAt hourly rollups (t0Hour + 1h..4h) crossing 24h GH threshold (>=3 faults)
        for (int h = 1; h <= 4; h++) {
            long ts = t0Hour + (h * 3600L);
            for (int idx = 1; idx <= 4; idx++) {
                String uid = "urn:osh:system:lane:cut-0" + idx;
                LaneHourRollup r = nominalLaneHour(uid, "CutLane0" + idx, "RAPISCAN_RPM", ts, 120.0, 1.4);
                if (idx == 4 && h <= 3) {
                    r.gammaHighCount = 1;
                    r.gammaHighQuickRecoveryCount = 1;
                }
                lanes.get(uid).add(r);
            }
        }
        Map<String, DiagnosticIndicator> prevAfterResolve = new LinkedHashMap<>();
        for (DiagnosticIndicator ind : afterResolve.indicators()) {
            prevAfterResolve.put(ind.key(), ind);
        }

        EvaluationResult rearmedRes = SubsystemHealthEvaluator.evaluate(
                lanes, Map.of(), List.of(), List.of(), List.of(), prevAfterResolve,
                null, null, null, REGISTRY, CFG, Instant.ofEpochSecond(t0Hour + (4L * 3600L)));
        DiagnosticIndicator ghRearmed = findDtc(rearmedRes, DtcCode.DIAG_GAMMA_HIGH_REPEAT, "urn:osh:system:lane:cut-04");
        DiagnosticIndicator diurnalStillResolved = findDtc(rearmedRes, DtcCode.DIAG_GAMMA_DIURNAL, "urn:osh:system:lane:cut-04");
        assertNotNull(ghRearmed);
        assertEquals("New post-resolvedAt faults crossing threshold must re-arm RESOLVED -> ACTIVE",
                IndicatorState.ACTIVE.name(), ghRearmed.state);
        assertEquals(1, ghRearmed.ack.rearmCount);
        assertNull(ghRearmed.resolvedAt);
        assertEquals("Re-armed indicator should report fresh post-resolution occurrenceCount", 3, ghRearmed.occurrenceCount);
        assertNotNull(diurnalStillResolved);
        assertEquals("Unrelated resolved diurnal indicator without new diurnal days must remain RESOLVED",
                IndicatorState.RESOLVED.name(), diurnalStillResolved.state);
    }

    @Test
    public void resolvePostResolutionCutoffCoversNetworkWeatherHostUpsAndMobileTargets() {
        long t0Hour = NOW.getEpochSecond();
        Instant resolvedAt = NOW.plusSeconds(900L);

        // Mobile unit failing pre-resolution
        List<MobileHourRollup> mobSeries = new ArrayList<>();
        MobileHourRollup mPre = new MobileHourRollup();
        mPre.bucketHourEpochSec = t0Hour;
        mPre.deviceUid = "urn:osh:mobile:cut-rs350";
        mPre.label = "CutRS350";
        mPre.deviceModel = "RS-350";
        mPre.equipmentFamily = "MOBILE_RS350";
        mPre.estimatedFullRuntimeMin = 300.0;
        mPre.k40PeakDriftPct = 3.2;
        mobSeries.add(mPre);

        // Network burst pre-resolution
        long preBurstMs = NOW.minusSeconds(1800L).toEpochMilli();
        List<DisconnectEvent> drops = new ArrayList<>(List.of(
                new DisconnectEvent(preBurstMs, "l1", "L1", 20),
                new DisconnectEvent(preBurstMs + 300, "l2", "L2", 20),
                new DisconnectEvent(preBurstMs + 600, "l3", "L3", 20)
        ));

        // Host & UPS snapshots stamped at NOW (<= resolvedAt) + TLS expiring in 10d
        List<HostHourRollup> hostSeries = new ArrayList<>();
        HostHourRollup hPre = new HostHourRollup();
        hPre.bucketHourEpochSec = t0Hour;
        hPre.nvmeWearPctUsed = 88.0;
        hPre.upsReplaceBattery = true;
        hostSeries.add(hPre);

        HostHealthStatus preHostSnap = new HostHealthStatus(
                true, true, false, 900L, 10L, NOW.toString(), NOW.toString(),
                "Ubuntu 24.04 LTS", "NVMe", 88.0, 12.0, 0L, 0L, 45.0, 2.0,
                null, null, false, 70.0, 350_000_000_000L, 500_000_000_000L,
                60.0, 0L, 1000, 0L, 0L, 0L, 2.0, true, null);
        UpsStatus preUpsSnap = new UpsStatus(
                true, true, false, 90L, 5L, UpsStatusInspector.STATUS_ONLINE,
                "nut", "ups0", "Eaton", "OL", false, false, true, false, false,
                100.0, 1800L, 25.0, 120.0, null, NOW.toString(), NOW.toString(), null);
        GatewayTlsStatus tlsSnap = new GatewayTlsStatus(
                true, "WARNING", 10L,
                NOW.minusSeconds(86_400L).toString(), NOW.plusSeconds(10L * 86_400L).toString(),
                "CN=oscar", "CN=oscar", false);

        EvaluationResult initial = SubsystemHealthEvaluator.evaluate(
                Map.of(), Map.of("urn:osh:mobile:cut-rs350", mobSeries), hostSeries, drops, List.of(),
                Map.of(), preHostSnap, preUpsSnap, tlsSnap, REGISTRY, CFG, NOW);

        DiagnosticIndicator mob = findDtc(initial, DtcCode.DIAG_MOBILE_STAB_BATT);
        DiagnosticIndicator net = findDtc(initial, DtcCode.DIAG_NET_CORRELATED_DROP);
        DiagnosticIndicator host = findDtc(initial, DtcCode.DIAG_HOST_STORAGE_THERMAL);
        DiagnosticIndicator ups = findDtc(initial, DtcCode.DIAG_UPS_POWER_QUALITY);
        assertNotNull(mob);
        assertNotNull(net);
        assertNotNull(host);
        assertNotNull(ups);

        Map<String, DiagnosticIndicator> prev = new LinkedHashMap<>();
        for (DiagnosticIndicator ind : List.of(mob, net, host, ups)) {
            ind.state = IndicatorState.RESOLVED.name();
            ind.resolvedAt = resolvedAt.toString();
            ind.ack = new AckMetadata("RESOLVE", "admin", resolvedAt.toString(), null, "Serviced", ind.currentRateMetric, 0);
            prev.put(ind.key(), ind);
        }

        // 10 min after resolve: pre-resolution snapshots/rollups/events and <1h TLS must keep all 4 RESOLVED
        EvaluationResult suppressed = SubsystemHealthEvaluator.evaluate(
                Map.of(), Map.of("urn:osh:mobile:cut-rs350", mobSeries), hostSeries, drops, List.of(),
                prev, preHostSnap, preUpsSnap, tlsSnap, REGISTRY, CFG, resolvedAt.plusSeconds(600L));
        assertEquals(IndicatorState.RESOLVED.name(), findDtc(suppressed, DtcCode.DIAG_MOBILE_STAB_BATT).state);
        assertEquals(IndicatorState.RESOLVED.name(), findDtc(suppressed, DtcCode.DIAG_NET_CORRELATED_DROP).state);
        assertEquals(IndicatorState.RESOLVED.name(), findDtc(suppressed, DtcCode.DIAG_HOST_STORAGE_THERMAL).state);
        assertEquals(IndicatorState.RESOLVED.name(), findDtc(suppressed, DtcCode.DIAG_UPS_POWER_QUALITY).state);

        // Post-resolution fresh updates: new mobile rollup, new 3-lane disconnect burst, fresh host/UPS snapshots (> resolvedAt)
        Instant later = resolvedAt.plusSeconds(3_700L);
        MobileHourRollup mPost = new MobileHourRollup();
        mPost.bucketHourEpochSec = t0Hour + 3600L;
        mPost.deviceUid = "urn:osh:mobile:cut-rs350";
        mPost.label = "CutRS350";
        mPost.deviceModel = "RS-350";
        mPost.equipmentFamily = "MOBILE_RS350";
        mPost.estimatedFullRuntimeMin = 290.0;
        mobSeries.add(mPost);

        long postBurstMs = resolvedAt.plusSeconds(1200L).toEpochMilli();
        drops.add(new DisconnectEvent(postBurstMs, "l1", "L1", 15));
        drops.add(new DisconnectEvent(postBurstMs + 200, "l2", "L2", 15));
        drops.add(new DisconnectEvent(postBurstMs + 400, "l3", "L3", 15));

        HostHealthStatus freshHostSnap = new HostHealthStatus(
                true, true, false, 900L, 5L, later.toString(), later.toString(),
                "Ubuntu 24.04 LTS", "NVMe", 89.0, 11.0, 0L, 0L, 45.0, 2.0,
                null, null, false, 70.0, 350_000_000_000L, 500_000_000_000L,
                60.0, 0L, 1000, 0L, 0L, 0L, 2.0, true, null);
        UpsStatus freshUpsSnap = new UpsStatus(
                true, true, false, 90L, 5L, UpsStatusInspector.STATUS_ONLINE,
                "nut", "ups0", "Eaton", "OL", false, false, true, false, false,
                100.0, 1800L, 25.0, 120.0, null, later.toString(), later.toString(), null);

        Map<String, DiagnosticIndicator> prevSuppressed = new LinkedHashMap<>();
        for (DiagnosticIndicator ind : suppressed.indicators()) {
            prevSuppressed.put(ind.key(), ind);
        }

        EvaluationResult rearmed = SubsystemHealthEvaluator.evaluate(
                Map.of(), Map.of("urn:osh:mobile:cut-rs350", mobSeries), hostSeries, drops, List.of(),
                prevSuppressed, freshHostSnap, freshUpsSnap, tlsSnap, REGISTRY, CFG, later);
        assertEquals(IndicatorState.ACTIVE.name(), findDtc(rearmed, DtcCode.DIAG_MOBILE_STAB_BATT).state);
        assertEquals(1, findDtc(rearmed, DtcCode.DIAG_MOBILE_STAB_BATT).ack.rearmCount);
        assertEquals(IndicatorState.ACTIVE.name(), findDtc(rearmed, DtcCode.DIAG_NET_CORRELATED_DROP).state);
        assertEquals(1, findDtc(rearmed, DtcCode.DIAG_NET_CORRELATED_DROP).ack.rearmCount);
        assertEquals(IndicatorState.ACTIVE.name(), findDtc(rearmed, DtcCode.DIAG_HOST_STORAGE_THERMAL).state);
        assertEquals(1, findDtc(rearmed, DtcCode.DIAG_HOST_STORAGE_THERMAL).ack.rearmCount);
        assertEquals(IndicatorState.ACTIVE.name(), findDtc(rearmed, DtcCode.DIAG_UPS_POWER_QUALITY).state);
        assertEquals(1, findDtc(rearmed, DtcCode.DIAG_UPS_POWER_QUALITY).ack.rearmCount);

        // Verify TLS-only host:server stays RESOLVED <= 1h after resolvedAt and re-arms > 1h after resolvedAt
        EvaluationResult tlsInit = SubsystemHealthEvaluator.evaluate(
                Map.of(), Map.of(), List.of(), List.of(), List.of(),
                Map.of(), null, null, tlsSnap, REGISTRY, CFG, NOW);
        DiagnosticIndicator tlsInd = findDtc(tlsInit, DtcCode.DIAG_HOST_STORAGE_THERMAL, "host:server");
        assertNotNull(tlsInd);
        tlsInd.state = IndicatorState.RESOLVED.name();
        tlsInd.resolvedAt = resolvedAt.toString();
        tlsInd.ack = new AckMetadata("RESOLVE", "admin", resolvedAt.toString(), null, "Rotating TLS cert", tlsInd.currentRateMetric, 0);

        EvaluationResult tlsWithin1h = SubsystemHealthEvaluator.evaluate(
                Map.of(), Map.of(), List.of(), List.of(), List.of(),
                Map.of(tlsInd.key(), tlsInd), null, null, tlsSnap, REGISTRY, CFG, resolvedAt.plusSeconds(1800L));
        assertEquals("TLS warning must stay RESOLVED within 1h grace after resolvedAt",
                IndicatorState.RESOLVED.name(), findDtc(tlsWithin1h, DtcCode.DIAG_HOST_STORAGE_THERMAL, "host:server").state);

        EvaluationResult tlsAfter1h = SubsystemHealthEvaluator.evaluate(
                Map.of(), Map.of(), List.of(), List.of(), List.of(),
                Map.of(tlsInd.key(), tlsInd), null, null, tlsSnap, REGISTRY, CFG, resolvedAt.plusSeconds(3660L));
        DiagnosticIndicator tlsRearmed = findDtc(tlsAfter1h, DtcCode.DIAG_HOST_STORAGE_THERMAL, "host:server");
        assertEquals("Unrotated expiring TLS cert must re-arm >1h after resolvedAt",
                IndicatorState.ACTIVE.name(), tlsRearmed.state);
        assertEquals(1, tlsRearmed.ack.rearmCount);

        // Verify site:weather (2-lane rainfall) stays RESOLVED across pre-resolution rain and clears activeWeatherNotice
        Map<String, List<LaneHourRollup>> weatherLanes = new LinkedHashMap<>();
        for (int i = 1; i <= 2; i++) {
            String uid = "lane-wx-" + i;
            List<LaneHourRollup> s = new ArrayList<>();
            for (int h = 12; h >= 0; h--) {
                long ts = t0Hour - (h * 3600L);
                LaneHourRollup r = nominalLaneHour(uid, "WxLane" + i, "RAPISCAN_RPM", ts, 120.0, 1.5);
                if (h == 3) {
                    r.gammaBgMean = 158.0;
                    r.gammaChannelMeans = new double[]{39.5, 39.6, 39.4, 39.5};
                } else if (h == 2) {
                    r.gammaBgMean = 142.0;
                    r.gammaChannelMeans = new double[]{35.5, 35.6, 35.4, 35.5};
                } else if (h == 1) {
                    r.gammaBgMean = 128.0;
                    r.gammaChannelMeans = new double[]{32.0, 32.1, 31.9, 32.0};
                }
                s.add(r);
            }
            weatherLanes.put(uid, s);
        }
        EvaluationResult wxInit = SubsystemHealthEvaluator.evaluate(
                weatherLanes, Map.of(), List.of(), List.of(), List.of(),
                Map.of(), null, null, null, REGISTRY, CFG, NOW);
        DiagnosticIndicator wxInd = findDtc(wxInit, DtcCode.DIAG_WEATHER_RAINFALL, "site:weather");
        assertNotNull(wxInd);
        assertNotNull(wxInit.activeWeatherNotice());
        wxInd.state = IndicatorState.RESOLVED.name();
        wxInd.resolvedAt = resolvedAt.toString();
        wxInd.ack = new AckMetadata("RESOLVE", "op1", resolvedAt.toString(), null, "Storm passed", wxInd.currentRateMetric, 0);
        EvaluationResult wxAfterResolve = SubsystemHealthEvaluator.evaluate(
                weatherLanes, Map.of(), List.of(), List.of(), List.of(),
                Map.of(wxInd.key(), wxInd), null, null, null, REGISTRY, CFG, resolvedAt.plusSeconds(300L));
        assertEquals(IndicatorState.RESOLVED.name(), findDtc(wxAfterResolve, DtcCode.DIAG_WEATHER_RAINFALL, "site:weather").state);
        assertNull("Resolved weather indicator should suppress stale activeWeatherNotice", wxAfterResolve.activeWeatherNotice());

        // Verify custom SPI plugin rule (priority < 100) also respects post-resolvedAt cutoff
        SubsystemAssessmentRule customRule = new SubsystemAssessmentRule() {
            @Override public String ruleId() { return "acme.test.custom-gh-rule"; }
            @Override public String version() { return "1.0.0"; }
            @Override public String displayName() { return "Custom GH Rule"; }
            @Override public String description() { return "Fires when >=2 GH faults exist in context"; }
            @Override public DtcCode targetDtc() { return DtcCode.DIAG_GAMMA_HIGH_REPEAT; }
            @Override public int priority() { return 50; }
            @Override public List<String> supportedFamilies() { return List.of("RAPISCAN_RPM"); }
            @Override public boolean supports(EquipmentProfile p) { return p != null && "RAPISCAN_RPM".equals(p.equipmentFamily()); }
            @Override public List<TriggeredAssessment> evaluate(AssessmentContext ctx) {
                List<TriggeredAssessment> out = new ArrayList<>();
                for (Map.Entry<String, List<LaneHourRollup>> e : ctx.laneRollupsByUid().entrySet()) {
                    int cnt = 0;
                    for (LaneHourRollup r : e.getValue()) cnt += r.gammaHighCount;
                    if (cnt >= 2) {
                        out.add(new TriggeredAssessment(
                                DtcCode.DIAG_GAMMA_HIGH_REPEAT, Severity.ADVISORY, e.getKey(), "SpiLane",
                                null, "RAPISCAN_RPM", "Rapiscan", cnt, 7, cnt, "Custom SPI GH=" + cnt,
                                Map.of(), null, List.of(), ruleId(), version(), null));
                    }
                }
                return out;
            }
        };
        SubsystemAssessmentRegistry spiRegistry = SubsystemAssessmentRegistry.withExtraRules(customRule);
        List<LaneHourRollup> spiSeries = new ArrayList<>();
        LaneHourRollup spiPre = nominalLaneHour("lane-spi", "SpiLane", "RAPISCAN_RPM", t0Hour, 120.0, 1.4);
        spiPre.gammaHighCount = 2;
        spiSeries.add(spiPre);

        EvaluationResult spiInit = SubsystemHealthEvaluator.evaluate(
                Map.of("lane-spi", spiSeries), Map.of(), List.of(), List.of(), List.of(),
                Map.of(), null, null, null, REGISTRY, spiRegistry, CFG, NOW);
        DiagnosticIndicator spiInd = findDtc(spiInit, DtcCode.DIAG_GAMMA_HIGH_REPEAT, "lane-spi");
        assertNotNull(spiInd);
        assertEquals("acme.test.custom-gh-rule", spiInd.ruleId);

        spiInd.state = IndicatorState.RESOLVED.name();
        spiInd.resolvedAt = resolvedAt.toString();
        EvaluationResult spiResolved = SubsystemHealthEvaluator.evaluate(
                Map.of("lane-spi", spiSeries), Map.of(), List.of(), List.of(), List.of(),
                Map.of(spiInd.key(), spiInd), null, null, null, REGISTRY, spiRegistry, CFG, resolvedAt.plusSeconds(300L));
        assertEquals("Custom SPI rule must respect post-resolvedAt cutoff",
                IndicatorState.RESOLVED.name(), findDtc(spiResolved, DtcCode.DIAG_GAMMA_HIGH_REPEAT, "lane-spi").state);

        LaneHourRollup spiPost = nominalLaneHour("lane-spi", "SpiLane", "RAPISCAN_RPM", t0Hour + 3600L, 120.0, 1.4);
        spiPost.gammaHighCount = 2;
        spiSeries.add(spiPost);
        EvaluationResult spiRearmed = SubsystemHealthEvaluator.evaluate(
                Map.of("lane-spi", spiSeries), Map.of(), List.of(), List.of(), List.of(),
                Map.of(spiInd.key(), spiInd), null, null, null, REGISTRY, spiRegistry, CFG, Instant.ofEpochSecond(t0Hour + 3600L));
        DiagnosticIndicator spiActive = findDtc(spiRearmed, DtcCode.DIAG_GAMMA_HIGH_REPEAT, "lane-spi");
        assertEquals(IndicatorState.ACTIVE.name(), spiActive.state);
        assertEquals("acme.test.custom-gh-rule", spiActive.ruleId);
        assertEquals(1, spiActive.ack.rearmCount);
    }

    @Test
    public void deferredMaintenancePersistsIndefinitelyRearmsOnEscalationAutoResolvesAndSortsCorrectly() {
        long endHour = NOW.getEpochSecond();
        List<LaneHourRollup> ghSeries = new ArrayList<>();
        for (int h = 48; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-defer", "LaneDefer", "RAPISCAN_RPM", endHour - h * 3600L, 120.0, 1.4);
            if (h < 6) {
                r.gammaHighCount = 1;
                r.gammaHighQuickRecoveryCount = 1;
            }
            ghSeries.add(r);
        }
        Map<String, List<LaneHourRollup>> lanes = Map.of("lane-defer", ghSeries);

        EvaluationResult initial = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        DiagnosticIndicator ind = findDtc(initial, DtcCode.DIAG_GAMMA_HIGH_REPEAT, "lane-defer");
        assertNotNull(ind);
        assertEquals(IndicatorState.ACTIVE.name(), ind.state);

        // Mark DEFERRED_MAINTENANCE (indefinite, until == null)
        ind.state = IndicatorState.DEFERRED_MAINTENANCE.name();
        ind.ack = new AckMetadata("DEFER_FOR_MAINTENANCE", "op1", NOW.toString(), null,
                "Backordered PMT - ETA 6 weeks", ind.currentRateMetric, 0);

        // 1. Persists indefinitely across repeated evaluations (even 45 days later at steady rate)
        Instant fortyFiveDaysLater = NOW.plusSeconds(45L * 86_400L);
        long laterEndHour = fortyFiveDaysLater.getEpochSecond();
        List<LaneHourRollup> laterSeries = new ArrayList<>();
        for (int h = 48; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-defer", "LaneDefer", "RAPISCAN_RPM", laterEndHour - h * 3600L, 120.0, 1.4);
            if (h < 6) {
                r.gammaHighCount = 1;
                r.gammaHighQuickRecoveryCount = 1;
            }
            laterSeries.add(r);
        }
        EvaluationResult stillDeferred = SubsystemHealthEvaluator.evaluate(
                Map.of("lane-defer", laterSeries), Map.of(), List.of(), List.of(), List.of(),
                Map.of(ind.key(), ind), null, null, null, REGISTRY, CFG, fortyFiveDaysLater);
        DiagnosticIndicator deferred45d = findDtc(stillDeferred, DtcCode.DIAG_GAMMA_HIGH_REPEAT, "lane-defer");
        assertNotNull(deferred45d);
        assertEquals("DEFERRED_MAINTENANCE must persist indefinitely without timer expiry",
                IndicatorState.DEFERRED_MAINTENANCE.name(), deferred45d.state);
        assertEquals(0, deferred45d.ack.rearmCount);

        // 2. Auto-rearms DEFERRED_MAINTENANCE -> ACTIVE on >=2.0x rate escalation
        for (int i = laterSeries.size() - 6; i < laterSeries.size(); i++) {
            laterSeries.get(i).gammaHighCount = 3;
            laterSeries.get(i).gammaHighQuickRecoveryCount = 3;
        }
        EvaluationResult rateRearmed = SubsystemHealthEvaluator.evaluate(
                Map.of("lane-defer", laterSeries), Map.of(), List.of(), List.of(), List.of(),
                Map.of(deferred45d.key(), deferred45d), null, null, null, REGISTRY, CFG, fortyFiveDaysLater);
        DiagnosticIndicator rearmedByRate = findDtc(rateRearmed, DtcCode.DIAG_GAMMA_HIGH_REPEAT, "lane-defer");
        assertEquals("Rate doubling (>=2.0x) must wake DEFERRED_MAINTENANCE back to ACTIVE",
                IndicatorState.ACTIVE.name(), rearmedByRate.state);
        assertEquals(1, rearmedByRate.ack.rearmCount);

        // 3. Auto-rearms DEFERRED_MAINTENANCE -> ACTIVE on severity escalation (ADVISORY -> MAINTENANCE)
        List<LaneHourRollup> driftSeries = new ArrayList<>();
        for (int h = 96; h >= 0; h--) {
            double bg = h <= 24 ? 142.0 : 120.0; // +18.3% -> ADVISORY
            driftSeries.add(nominalLaneHour("lane-defer-sev", "LaneDeferSev", "RAPISCAN_RPM", endHour - h * 3600L, bg, 1.4));
        }
        EvaluationResult driftAdv = evaluate(Map.of("lane-defer-sev", driftSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        DiagnosticIndicator driftInd = findDtc(driftAdv, DtcCode.DIAG_GAMMA_DRIFT, "lane-defer-sev");
        assertNotNull(driftInd);
        assertEquals(Severity.ADVISORY.name(), driftInd.severity);
        driftInd.state = IndicatorState.DEFERRED_MAINTENANCE.name();
        driftInd.ack = new AckMetadata("DEFER_FOR_MAINTENANCE", "op1", NOW.toString(), null,
                "Waiting parts", 100.0, 0); // High baselineRate so ONLY severity escalation triggers!

        for (int i = driftSeries.size() - 25; i < driftSeries.size(); i++) {
            driftSeries.get(i).gammaBgMean = 156.0; // +30% -> MAINTENANCE
        }
        EvaluationResult driftEsc = evaluate(Map.of("lane-defer-sev", driftSeries), Map.of(), List.of(), List.of(), List.of(),
                Map.of(driftInd.key(), driftInd), null, null, null);
        DiagnosticIndicator driftRearmed = findDtc(driftEsc, DtcCode.DIAG_GAMMA_DRIFT, "lane-defer-sev");
        assertEquals(Severity.MAINTENANCE.name(), driftRearmed.severity);
        assertEquals("Severity escalation must wake DEFERRED_MAINTENANCE back to ACTIVE",
                IndicatorState.ACTIVE.name(), driftRearmed.state);
        assertEquals(1, driftRearmed.ack.rearmCount);

        // 4. Auto-transitions DEFERRED_MAINTENANCE -> RESOLVED when fault clears naturally
        List<LaneHourRollup> healthySeries = new ArrayList<>();
        for (int h = 48; h >= 0; h--) {
            healthySeries.add(nominalLaneHour("lane-defer", "LaneDefer", "RAPISCAN_RPM", laterEndHour - h * 3600L, 120.0, 1.4));
        }
        EvaluationResult cleared = SubsystemHealthEvaluator.evaluate(
                Map.of("lane-defer", healthySeries), Map.of(), List.of(), List.of(), List.of(),
                Map.of(deferred45d.key(), deferred45d), null, null, null, REGISTRY, CFG, fortyFiveDaysLater);
        DiagnosticIndicator autoResolved = findDtc(cleared, DtcCode.DIAG_GAMMA_HIGH_REPEAT, "lane-defer");
        assertNotNull(autoResolved);
        assertEquals("Natural fault clearance must auto-transition DEFERRED_MAINTENANCE -> RESOLVED",
                IndicatorState.RESOLVED.name(), autoResolved.state);
        assertNotNull(autoResolved.resolvedAt);

        // 5. Verify stateSortRank ordering: ACTIVE < DEFERRED_MAINTENANCE < SNOOZED < DISMISSED_AT_BASELINE < RESOLVED
        Map<String, List<LaneHourRollup>> sortLanes = new LinkedHashMap<>();
        Map<String, DiagnosticIndicator> sortPrev = new LinkedHashMap<>();
        String[] sortStates = {
                IndicatorState.RESOLVED.name(),
                IndicatorState.DISMISSED_AT_BASELINE.name(),
                IndicatorState.SNOOZED.name(),
                IndicatorState.DEFERRED_MAINTENANCE.name(),
                IndicatorState.ACTIVE.name()
        };
        for (int i = 0; i < sortStates.length; i++) {
            String uid = "lane-sort-" + i;
            List<LaneHourRollup> s = new ArrayList<>();
            for (int h = 24; h >= 0; h--) {
                LaneHourRollup r = nominalLaneHour(uid, "Sort" + i, "RAPISCAN_RPM", endHour - h * 3600L, 120.0, 1.4);
                if (i > 0 && h < 6) {
                    r.gammaHighCount = 1;
                    r.gammaHighQuickRecoveryCount = 1;
                }
                s.add(r);
            }
            sortLanes.put(uid, s);
            DiagnosticIndicator p = new DiagnosticIndicator();
            p.indicatorId = "sort-id-" + i;
            p.dtcCode = DtcCode.DIAG_GAMMA_HIGH_REPEAT.code();
            p.targetUid = uid;
            p.targetLabel = "Sort" + i;
            p.severity = Severity.ADVISORY.name();
            p.state = sortStates[i];
            p.resolvedAt = IndicatorState.RESOLVED.name().equals(sortStates[i]) ? NOW.minusSeconds(3600L).toString() : null;
            p.ack = new AckMetadata("TEST", "op1", NOW.toString(),
                    IndicatorState.SNOOZED.name().equals(sortStates[i]) ? NOW.plusSeconds(86_400L).toString() : null,
                    "note", 10.0, 0);
            sortPrev.put(p.key(), p);
        }
        EvaluationResult sorted = evaluate(sortLanes, Map.of(), List.of(), List.of(), List.of(), sortPrev, null, null, null);
        assertEquals(5, sorted.indicators().size());
        assertEquals(IndicatorState.ACTIVE.name(), sorted.indicators().get(0).state);
        assertEquals(IndicatorState.DEFERRED_MAINTENANCE.name(), sorted.indicators().get(1).state);
        assertEquals(IndicatorState.SNOOZED.name(), sorted.indicators().get(2).state);
        assertEquals(IndicatorState.DISMISSED_AT_BASELINE.name(), sorted.indicators().get(3).state);
        assertEquals(IndicatorState.RESOLVED.name(), sorted.indicators().get(4).state);
    }

    @Test
    public void gammaHvShortEnforcesPoissonBoundsPairedFanoGateAndPlainLanguageTelemetry() {
        long endHour = NOW.getEpochSecond();
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // 1. Healthy 26 cps Poisson channel crossing legacy 1.5x/0.5x bounds (42/11 cps) with healthy Fano ~1.0
        //    AND pre-upgrade legacy bidirectional spike counts -> MUST NOT fire!
        List<LaneHourRollup> healthy26 = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-healthy-26", "LaneHealthy26", "RAPISCAN_RPM",
                    endHour - h * 3600L, 104.0, 2.0);
            r.gammaFanoRatio = 1.03;
            r.gammaChannelMeans = new double[]{26.0, 26.0, 26.0, 26.0};
            r.gammaChannelMax = new double[]{42.0, 41.0, 43.0, 42.0}; // > 26*1.5=39, but < 26+5.5*sqrt(26)=54.04
            r.gammaChannelMin = new double[]{11.0, 12.0, 10.0, 11.0}; // < 26*0.5=13, but > 26-4.5*sqrt(26)=3.05
            r.gammaChannelFano = new double[]{1.01, 1.04, 0.99, 1.02};
            r.gammaChannelBidirectionalSpikes = new int[]{18, 15, 22, 19}; // legacy uncalibrated counts
            healthy26.add(r);
        }
        lanes.put("lane-healthy-26", healthy26);

        // 2. Real paired-Fano arcing (cf=4.2 > 3.0 paired with Poisson-exceeding swings 60/2 on g3) -> fires with plain text
        List<LaneHourRollup> pairedArc = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-paired-arc", "LanePairedArc", "RAPISCAN_RPM",
                    endHour - h * 3600L, 104.0, 2.0);
            r.gammaFanoRatio = 1.9;
            r.gammaChannelMeans = new double[]{26.0, 26.0, 26.0, 26.0};
            r.gammaChannelFano = h < 8 ? new double[]{1.0, 1.0, 4.2, 1.0} : new double[]{1.0, 1.0, 1.0, 1.0};
            r.gammaChannelMax = h < 8 ? new double[]{35.0, 35.0, 60.0, 35.0} : new double[]{35.0, 35.0, 35.0, 35.0};
            r.gammaChannelMin = h < 8 ? new double[]{18.0, 18.0, 2.0, 18.0} : new double[]{18.0, 18.0, 18.0, 18.0};
            pairedArc.add(r);
        }
        lanes.put("lane-paired-arc", pairedArc);

        // 3. Absent Fano (both channel & gross <= 0) with Poisson-exceeding bidirectional excursion -> fires without 0.00!
        List<LaneHourRollup> noFanoExcursion = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-nofano-exc", "LaneNoFanoExc", "RAPISCAN_RPM",
                    endHour - h * 3600L, 104.0, 2.0);
            r.gammaFanoRatio = 0.0;
            r.gammaChannelFano = null;
            r.gammaChannelMeans = new double[]{26.0, 26.0, 26.0, 26.0};
            r.gammaChannelMax = h < 8 ? new double[]{35.0, 35.0, 62.0, 35.0} : new double[]{35.0, 35.0, 35.0, 35.0};
            r.gammaChannelMin = h < 8 ? new double[]{18.0, 18.0, 1.0, 18.0} : new double[]{18.0, 18.0, 18.0, 18.0};
            noFanoExcursion.add(r);
        }
        lanes.put("lane-nofano-exc", noFanoExcursion);

        // 4. Absent Fano with ONLY legacy hasBiSpikes (no Poisson-aware excursion) -> MUST NOT fire!
        List<LaneHourRollup> noFanoLegacyOnly = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-nofano-legacy", "LaneNoFanoLegacy", "RAPISCAN_RPM",
                    endHour - h * 3600L, 104.0, 2.0);
            r.gammaFanoRatio = 0.0;
            r.gammaChannelFano = null;
            r.gammaChannelMeans = new double[]{26.0, 26.0, 26.0, 26.0};
            r.gammaChannelMax = new double[]{42.0, 42.0, 42.0, 42.0};
            r.gammaChannelMin = new double[]{11.0, 11.0, 11.0, 11.0};
            r.gammaChannelBidirectionalSpikes = new int[]{10, 0, 0, 0};
            noFanoLegacyOnly.add(r);
        }
        lanes.put("lane-nofano-legacy", noFanoLegacyOnly);

        // 5. Stuck scaler (cf=0.01 vs Poisson siblings) + collapsed channel (g4=0.5 vs 30 siblings, no low Fano)
        List<LaneHourRollup> stuckScaler = new ArrayList<>();
        List<LaneHourRollup> deadChannel = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            LaneHourRollup rs = nominalLaneHour("lane-stuck-fano", "LaneStuckFano", "RAPISCAN_RPM",
                    endHour - h * 3600L, 104.0, 2.0);
            rs.gammaFanoRatio = 0.95;
            rs.gammaChannelFano = h < 8 ? new double[]{0.01, 1.02, 1.04, 0.98} : new double[]{1.0, 1.0, 1.0, 1.0};
            stuckScaler.add(rs);

            LaneHourRollup rd = nominalLaneHour("lane-dead-g4", "LaneDeadG4", "RAPISCAN_RPM",
                    endHour - h * 3600L, 90.5, 2.0);
            rd.gammaFanoRatio = 1.0;
            rd.gammaChannelFano = new double[]{1.0, 1.0, 1.0, 1.0};
            rd.gammaChannelMeans = h < 8 ? new double[]{30.0, 30.0, 30.0, 0.5} : new double[]{30.0, 30.0, 30.0, 30.0};
            deadChannel.add(rd);
        }
        lanes.put("lane-stuck-fano", stuckScaler);
        lanes.put("lane-dead-g4", deadChannel);

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);

        assertNull("Healthy 26 cps Poisson channel with legacy bidirectional spike counts must NOT fire DIAG-GAMMA-HV-SHORT",
                findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-healthy-26"));
        assertNull("Absent-Fano lane with ONLY legacy uncalibrated spikes must NOT fire DIAG-GAMMA-HV-SHORT",
                findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-nofano-legacy"));

        DiagnosticIndicator paired = findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-paired-arc");
        assertNotNull("Paired Fano + Poisson excursion must fire DIAG-GAMMA-HV-SHORT", paired);
        assertEquals(Severity.MAINTENANCE.name(), paired.severity);
        assertTrue(paired.observedText.contains("Abnormal high-voltage electrical noise or bidirectional swings on g3"));
        assertTrue(paired.observedText.contains("peak variance-to-mean ratio 4.20 vs. ~1.0 normal"));
        assertFalse(paired.observedText.contains("0.00"));

        DiagnosticIndicator noFano = findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-nofano-exc");
        assertNotNull("Absent-Fano Poisson excursion must fire DIAG-GAMMA-HV-SHORT", noFano);
        assertTrue(noFano.observedText.contains("Bidirectional high-voltage count swings on g3"));
        assertFalse("Must never print 0.00 Fano artifact", noFano.observedText.contains("0.00"));

        DiagnosticIndicator stuck = findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-stuck-fano");
        assertNotNull("Stuck scaler must fire DIAG-GAMMA-HV-SHORT", stuck);
        assertEquals(Severity.CRITICAL.name(), stuck.severity);
        assertTrue(stuck.observedText.contains("Stuck or dead gamma channel on g1"));
        assertTrue(stuck.observedText.contains("abnormally flat noise ratio 0.01 vs. ~1.0 normal"));
        assertFalse(stuck.observedText.contains("0.00"));

        DiagnosticIndicator dead = findDtc(res, DtcCode.DIAG_GAMMA_HV_SHORT, "lane-dead-g4");
        assertNotNull("Collapsed channel must fire DIAG-GAMMA-HV-SHORT", dead);
        assertEquals(Severity.CRITICAL.name(), dead.severity);
        assertTrue(dead.observedText.contains("Stuck or dead gamma channel on g4 across 8 hours in 24h."));
        assertFalse(dead.observedText.contains("0.00"));
    }

    @Test
    public void neutronCoronaIgnoresLegacySub8SpikesWhileFiringRealHighSpikes() {
        long endHour = NOW.getEpochSecond();
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // Legacy pre-upgrade rollup: healthy ~0.5 nps tube hit 5-7 counts/sec across 4 hours -> MUST clear on upgrade!
        List<LaneHourRollup> legacySub8 = new ArrayList<>();
        for (int h = 120; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-n-sub8", "LaneNSub8", "RAPISCAN_RPM",
                    endHour - h * 3600L, 120.0, 2.0);
            r.neutronChannelMeans = new double[]{0.5, 0.5, 0.5, 0.5};
            r.neutronChannelMax = new double[]{2.0, 2.0, 2.0, 2.0};
            if (h == 10 || h == 20 || h == 30 || h == 40) {
                r.neutronChannelSpikes = new int[]{0, 3, 0, 0}; // 12 legacy spikes!
                r.neutronChannelMax = new double[]{1.0, 7.0, 1.0, 1.0}; // peak < 8.0 -> natural Poisson tail
            }
            legacySub8.add(r);
        }
        lanes.put("lane-n-sub8", legacySub8);

        // Real corona burst with peak >= 8.0 -> MUST fire!
        List<LaneHourRollup> realCorona = new ArrayList<>();
        for (int h = 120; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-n-ge8", "LaneNGe8", "RAPISCAN_RPM",
                    endHour - h * 3600L, 120.0, 2.0);
            r.neutronChannelMeans = new double[]{0.5, 0.5, 0.5, 0.5};
            r.neutronChannelMax = new double[]{2.0, 2.0, 2.0, 2.0};
            if (h == 12 || h == 36) {
                r.neutronChannelSpikes = new int[]{0, 3, 0, 0};
                r.neutronChannelMax = new double[]{1.0, 9.0, 1.0, 1.0}; // >= 8.0
            }
            realCorona.add(r);
        }
        lanes.put("lane-n-ge8", realCorona);

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        assertNull("Legacy pre-upgrade neutronChannelSpikes with peak < 8.0 must NOT fire DIAG-NEUTRON-CORONA",
                findDtc(res, DtcCode.DIAG_NEUTRON_CORONA, "lane-n-sub8"));
        assertNotNull("Real corona bursts with peak >= 8.0 must fire DIAG-NEUTRON-CORONA",
                findDtc(res, DtcCode.DIAG_NEUTRON_CORONA, "lane-n-ge8"));

        // Verify Poisson-calibrated thresholds directly
        assertEquals(8.0, SubsystemHealthEvaluator.neutronSingleChannelSpikeThreshold(0.5), 0.01);
        assertTrue(SubsystemHealthEvaluator.neutronSingleChannelSpikeThreshold(2.0) > 11.8);
        assertEquals(20.0, SubsystemHealthEvaluator.neutronSingleChannelSpikeThreshold(4.0), 0.01);
        assertTrue(SubsystemHealthEvaluator.gammaBidirectionalHighThreshold(26.0) > 54.0);
        assertTrue(SubsystemHealthEvaluator.gammaBidirectionalLowThreshold(26.0) < 3.1);
    }

    @Test
    public void shortTermGammaAndNeutronDriftSuppressSiteWideShiftsAndFixNeutronStuckFanoWording() {
        long endHour = NOW.getEpochSecond();
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // 5 healthy lanes that ALL experience a simultaneous site-wide +25% gamma & +45% neutron shift
        // (e.g., barometric drop, snowpack melt, or site baseline cutover) -> ZERO should fire drift!
        for (int i = 1; i <= 5; i++) {
            String uid = "lane-site-" + i;
            List<LaneHourRollup> s = new ArrayList<>();
            for (int h = 96; h >= 0; h--) {
                double gBg = h < 24 ? 150.0 : 120.0; // +25% across all peers
                double nBg = h < 24 ? 2.18 : 1.50;   // +45% across all peers
                s.add(nominalLaneHour(uid, "LaneSite0" + i, "RAPISCAN_RPM", endHour - h * 3600L, gBg, nBg));
            }
            lanes.put(uid, s);
        }

        // 6th lane: genuine isolated hardware drift (+60% gamma, +110% neutron vs peers) -> MUST fire BOTH!
        List<LaneHourRollup> outlier = new ArrayList<>();
        for (int h = 96; h >= 0; h--) {
            double gBg = h < 24 ? 192.0 : 120.0; // +28% above site median (150)
            double nBg = h < 24 ? 3.20 : 1.50;   // +47% above site median (2.18)
            outlier.add(nominalLaneHour("lane-outlier", "LaneOutlier", "RAPISCAN_RPM", endHour - h * 3600L, gBg, nBg));
        }
        lanes.put("lane-outlier", outlier);

        // 7th lane: neutron stuck scaler (Fano = 0.04 for 30 hours, tracks site shift) -> flat/stuck wording, NO 0.00!
        List<LaneHourRollup> nStuck = new ArrayList<>();
        for (int h = 96; h >= 0; h--) {
            double gBg = h < 24 ? 150.0 : 120.0;
            double nBg = h < 24 ? 2.18 : 1.50;
            LaneHourRollup r = nominalLaneHour("lane-n-stuck", "LaneNStuck", "RAPISCAN_RPM", endHour - h * 3600L, gBg, nBg);
            if (h < 30) {
                r.neutronFanoRatio = 0.04;
            }
            nStuck.add(r);
        }
        lanes.put("lane-n-stuck", nStuck);

        // 8th lane: neutron high noise (Fano = 5.5 for 30 hours) -> high-noise wording + MAINTENANCE!
        List<LaneHourRollup> nNoisy = new ArrayList<>();
        for (int h = 96; h >= 0; h--) {
            double gBg = h < 24 ? 150.0 : 120.0;
            double nBg = h < 24 ? 2.18 : 1.50;
            LaneHourRollup r = nominalLaneHour("lane-n-noisy", "LaneNNoisy", "RAPISCAN_RPM", endHour - h * 3600L, gBg, nBg);
            if (h < 30) {
                r.neutronFanoRatio = 5.5;
            }
            nNoisy.add(r);
        }
        lanes.put("lane-n-noisy", nNoisy);

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);

        for (int i = 1; i <= 5; i++) {
            assertNull("Site-wide gamma shift must NOT fire DIAG-GAMMA-DRIFT on lane-site-" + i,
                    findDtc(res, DtcCode.DIAG_GAMMA_DRIFT, "lane-site-" + i));
            assertNull("Site-wide neutron shift must NOT fire DIAG-NEUTRON-DRIFT on lane-site-" + i,
                    findDtc(res, DtcCode.DIAG_NEUTRON_DRIFT, "lane-site-" + i));
        }

        assertNotNull("Isolated outlier must fire DIAG-GAMMA-DRIFT", findDtc(res, DtcCode.DIAG_GAMMA_DRIFT, "lane-outlier"));
        assertNotNull("Isolated outlier must fire DIAG-NEUTRON-DRIFT", findDtc(res, DtcCode.DIAG_NEUTRON_DRIFT, "lane-outlier"));

        DiagnosticIndicator stuck = findDtc(res, DtcCode.DIAG_NEUTRON_DRIFT, "lane-n-stuck");
        assertNotNull("Stuck neutron scaler must fire DIAG-NEUTRON-DRIFT", stuck);
        assertEquals(Severity.ADVISORY.name(), stuck.severity);
        assertTrue(stuck.observedText.contains("abnormally flat/stuck (minimum variance-to-mean ratio 0.04 vs. ~1.0 normal)"));
        assertFalse("Stuck neutron scaler must never print 0.00", stuck.observedText.contains("0.00"));

        DiagnosticIndicator noisy = findDtc(res, DtcCode.DIAG_NEUTRON_DRIFT, "lane-n-noisy");
        assertNotNull("Noisy neutron scaler must fire DIAG-NEUTRON-DRIFT", noisy);
        assertEquals(Severity.MAINTENANCE.name(), noisy.severity);
        assertTrue(noisy.observedText.contains("noise stayed abnormally high (peak variance-to-mean ratio 5.50 vs. ~1.0 normal)"));
    }

    @Test
    public void cameraOpticsOcrFiltersSimultaneousContainerRestartWhileCatchingIsolatedCameraFailure() {
        long endHour = NOW.getEpochSecond();
        long restartHour = endHour - (3L * 3600L);
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();

        // 6-lane site: all 6 lanes disconnect 8 times (1200s offline) in the same container-restart hour.
        // Lanes 1-5 are healthy; Lane 6 has 15 drops / 2400s offline (7 drops / 1200s above common floor).
        for (int i = 1; i <= 6; i++) {
            String uid = "lane-cam-" + i;
            List<LaneHourRollup> s = new ArrayList<>();
            for (int h = 24; h >= 0; h--) {
                long ts = endHour - h * 3600L;
                LaneHourRollup r = nominalLaneHour(uid, "LaneCam0" + i, "RAPISCAN_RPM", ts, 120.0, 1.4);
                if (ts == restartHour) {
                    r.cameraDisconnectCount = (i == 6) ? 15 : 8;
                    r.cameraOfflineSeconds = (i == 6) ? 2400 : 1200;
                }
                s.add(r);
            }
            lanes.put(uid, s);
        }

        EvaluationResult res = evaluate(lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        for (int i = 1; i <= 5; i++) {
            assertNull("Simultaneous site-wide camera restart must NOT fire DIAG-CAM-OPTICS-OCR on lane-cam-" + i,
                    findDtc(res, DtcCode.DIAG_CAM_OPTICS_OCR, "lane-cam-" + i));
        }
        DiagnosticIndicator brokenCam = findDtc(res, DtcCode.DIAG_CAM_OPTICS_OCR, "lane-cam-6");
        assertNotNull("Camera exceeding common-mode restart floor by >=6 drops MUST fire DIAG-CAM-OPTICS-OCR", brokenCam);
        assertTrue(brokenCam.observedText.contains("7 drops"));

        // Small site (<4 lanes) remains untouched
        Map<String, List<LaneHourRollup>> smallSite = new LinkedHashMap<>();
        for (int i = 1; i <= 2; i++) {
            String uid = "small-cam-" + i;
            LaneHourRollup r = nominalLaneHour(uid, "SmallCam" + i, "RAPISCAN_RPM", restartHour, 120.0, 1.4);
            r.cameraDisconnectCount = 8;
            r.cameraOfflineSeconds = 1200;
            smallSite.put(uid, List.of(r));
        }
        EvaluationResult smallRes = evaluate(smallSite, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        assertNotNull("Small site (<4 lanes) must remain untouched", findDtc(smallRes, DtcCode.DIAG_CAM_OPTICS_OCR, "small-cam-1"));
        assertNotNull("Small site (<4 lanes) must remain untouched", findDtc(smallRes, DtcCode.DIAG_CAM_OPTICS_OCR, "small-cam-2"));
    }

    @Test
    public void networkHealthSeparatesNicRxDropsFromHardwareErrorsAndHostDiskAvoidsZeroProjection() {
        long endHour = NOW.getEpochSecond();

        // 1. Healthy 1000 Mbps NIC with 567 benign multicast/broadcast RX drops and 0 hardware RX/TX errors -> NO alert!
        HostHourRollup benignDropsHr = new HostHourRollup();
        benignDropsHr.bucketHourEpochSec = endHour - 3600L;
        benignDropsHr.nicLinkSpeedMbps = 1000;
        benignDropsHr.nicRxTxErrorsDelta = 0L;
        benignDropsHr.nicRxDroppedDelta = 567L;
        benignDropsHr.nicCarrierChangesDelta = 0L;
        HostHealthStatus healthyNicSnap = new HostHealthStatus(
                true, true, false, 900L, 10L, NOW.toString(), NOW.toString(),
                "Ubuntu 24.04 LTS", "NVMe", 10.0, 100.0, 0L, 0L, 42.0, 0.5,
                null, null, false, 45.0, 100L, 500L, 45.0, 0L, 1000, 0L, 567L, 0L, 1.0, false, null);
        EvaluationResult benignRes = evaluate(Map.of(), Map.of(), List.of(benignDropsHr), List.of(), List.of(),
                Map.of(), healthyNicSnap, null, null);
        assertNull("Benign RX drops on healthy 1000 Mbps NIC with 0 RX/TX errors must NOT fire DIAG-NET-CORRELATED-DROP",
                findDtc(benignRes, DtcCode.DIAG_NET_CORRELATED_DROP));

        // 2. Real hardware RX/TX errors (250) on a 1000 Mbps link -> fires accurately without calling 1000 Mbps degraded!
        HostHourRollup hwErrHr = new HostHourRollup();
        hwErrHr.bucketHourEpochSec = endHour - 3600L;
        hwErrHr.nicLinkSpeedMbps = 1000;
        hwErrHr.nicRxTxErrorsDelta = 250L;
        hwErrHr.nicRxDroppedDelta = 12L;
        EvaluationResult hwErrRes = evaluate(Map.of(), Map.of(), List.of(hwErrHr), List.of(), List.of(),
                Map.of(), healthyNicSnap, null, null);
        DiagnosticIndicator hwErrInd = findDtc(hwErrRes, DtcCode.DIAG_NET_CORRELATED_DROP);
        assertNotNull("Hardware RX/TX errors must fire DIAG-NET-CORRELATED-DROP", hwErrInd);
        assertTrue(hwErrInd.observedText.contains("250 hardware RX/TX errors in 24h"));
        assertFalse("Must never blame healthy 1000 Mbps link speed", hwErrInd.observedText.contains("speed=1000 Mbps"));

        // 3. Link speed downgrade (1000 -> 100 Mbps) + 4 carrier changes -> names both causes cleanly
        HostHourRollup priorGbe = new HostHourRollup();
        priorGbe.bucketHourEpochSec = endHour - 2L * 86_400L;
        priorGbe.nicLinkSpeedMbps = 1000;
        HostHourRollup downHr = new HostHourRollup();
        downHr.bucketHourEpochSec = endHour - 3600L;
        downHr.nicLinkSpeedMbps = 100;
        downHr.nicCarrierChangesDelta = 4L;
        EvaluationResult downRes = evaluate(Map.of(), Map.of(), List.of(priorGbe, downHr), List.of(), List.of(),
                Map.of(), null, null, null);
        DiagnosticIndicator downInd = findDtc(downRes, DtcCode.DIAG_NET_CORRELATED_DROP);
        assertNotNull(downInd);
        assertTrue(downInd.observedText.contains("link speed downgraded from 1000 Mbps to 100 Mbps"));
        assertTrue(downInd.observedText.contains("4 link carrier changes in 24h"));

        // 4. Benign Linux ~60k/24h kernel multicast/broadcast RX drops (~2.5k/hr, 0 HW errors, 0 bursts) -> NO alert!
        List<HostHourRollup> benignLinuxDrops24h = new ArrayList<>();
        for (int h = 23; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.nicLinkSpeedMbps = 1000;
            hr.nicRxTxErrorsDelta = 0L;
            hr.nicRxDroppedDelta = 2_500L; // 60,000/24h benign software drops
            hr.nicCarrierChangesDelta = 0L;
            benignLinuxDrops24h.add(hr);
        }
        EvaluationResult benignLinuxRes = evaluate(Map.of(), Map.of(), benignLinuxDrops24h, List.of(), List.of(),
                Map.of(), healthyNicSnap, null, null);
        assertNull("60,000 benign Linux rx_dropped over 24h with 0 HW errors/bursts must NOT fire DIAG-NET-CORRELATED-DROP",
                findDtc(benignLinuxRes, DtcCode.DIAG_NET_CORRELATED_DROP));

        // 4a. Unmistakable catastrophic RX drop flood (>= 500,000 across >=2 high-drop hours) -> triggers with sustained RX drops wording
        List<HostHourRollup> massiveDropsSeries = new ArrayList<>();
        for (int h = 3; h >= 1; h--) {
            HostHourRollup massiveDropsHr = new HostHourRollup();
            massiveDropsHr.bucketHourEpochSec = endHour - (h * 3600L);
            massiveDropsHr.nicLinkSpeedMbps = 1000;
            massiveDropsHr.nicRxDroppedDelta = 200_000L; // 600,000 sustained over 3 hours
            massiveDropsSeries.add(massiveDropsHr);
        }
        EvaluationResult massiveRes = evaluate(Map.of(), Map.of(), massiveDropsSeries, List.of(), List.of(),
                Map.of(), healthyNicSnap, null, null);
        DiagnosticIndicator massiveInd = findDtc(massiveRes, DtcCode.DIAG_NET_CORRELATED_DROP);
        assertNotNull(massiveInd);
        assertTrue(massiveInd.observedText.contains("600000 sustained RX packet drops in 24h"));

        // 4b. Moderate RX drops (150) paired with correlated 3-lane outage burst -> triggers sustained RX packet drops
        long burstMs = NOW.minusSeconds(3600).toEpochMilli();
        List<DisconnectEvent> burstDrops = List.of(
                new DisconnectEvent(burstMs, "lane-b1", "LaneB1", 20),
                new DisconnectEvent(burstMs + 300, "lane-b2", "LaneB2", 20),
                new DisconnectEvent(burstMs + 600, "lane-b3", "LaneB3", 20)
        );
        HostHourRollup burstDropHr = new HostHourRollup();
        burstDropHr.bucketHourEpochSec = endHour - 3600L;
        burstDropHr.nicLinkSpeedMbps = 1000;
        burstDropHr.nicRxDroppedDelta = 150L;
        EvaluationResult burstDropRes = evaluate(Map.of(), Map.of(), List.of(burstDropHr), burstDrops, List.of(),
                Map.of(), healthyNicSnap, null, null);
        DiagnosticIndicator burstDropInd = findDtc(burstDropRes, DtcCode.DIAG_NET_CORRELATED_DROP);
        assertNotNull(burstDropInd);
        assertEquals(Severity.CRITICAL.name(), burstDropInd.severity);
        assertTrue(burstDropInd.observedText.contains("150 sustained RX packet drops in 24h"));

        // 5. DIAG-HOST-STORAGE-THERMAL: disk at 87.5% (already >=85%, projectedDaysTo85 = 0.0 / null) vs positive projection
        HostHealthStatus diskHighSnap = new HostHealthStatus(
                true, true, false, 900L, 10L, NOW.toString(), NOW.toString(),
                "Ubuntu 24.04 LTS", "NVMe", 10.0, 100.0, 0L, 0L, 42.0, 0.5,
                null, null, false, 87.5, 437L, 500L, 45.0, 0L, 1000, 0L, 0L, 0L, 1.0, false, null);
        EvaluationResult diskHighRes = evaluate(Map.of(), Map.of(), List.of(), List.of(), List.of(),
                Map.of(), diskHighSnap, null, null);
        DiagnosticIndicator diskHighInd = findDtc(diskHighRes, DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertNotNull(diskHighInd);
        assertTrue("Already-full disk must say at or above threshold",
                diskHighInd.observedText.contains("disk utilization 87.5% (at or above 85% threshold)"));
        assertFalse("Must never print projected 0.0 days", diskHighInd.observedText.contains("0.0 days"));

        // Short 14-hour +1.3% Day-1 install/upgrade bump (< 72h span) must NOT emit premature disk-full projection
        List<HostHourRollup> shortBumpDisk = new ArrayList<>();
        for (int h = 14; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - h * 3600L;
            hr.diskUsedPct = 52.0 + ((14 - h) / 14.0) * 1.3; // +1.3% over 14h
            shortBumpDisk.add(hr);
        }
        HostHealthStatus shortBumpSnap = new HostHealthStatus(
                true, true, false, 900L, 10L, NOW.toString(), NOW.toString(),
                "Ubuntu 24.04 LTS", "NVMe", 10.0, 100.0, 0L, 0L, 42.0, 0.5,
                null, null, false, 53.3, 266L, 500L, 45.0, 0L, 1000, 0L, 0L, 0L, 1.0, false, null);
        assertNull("14-hour +1.3% bump must not linearly extrapolate a disk-full alert",
                SubsystemHealthEvaluator.computeProjectedDaysTo85PctDisk(shortBumpDisk, shortBumpSnap));
        EvaluationResult shortBumpRes = evaluate(Map.of(), Map.of(), shortBumpDisk, List.of(), List.of(),
                Map.of(), shortBumpSnap, null, null);
        assertNull("14-hour +1.3% bump must not fire DIAG-HOST-STORAGE-THERMAL",
                findDtc(shortBumpRes, DtcCode.DIAG_HOST_STORAGE_THERMAL));

        // Ancient install jump (>30 days ago) followed by flat trailing 30 days must NOT extrapolate a positive slope
        List<HostHourRollup> ancientJumpDisk = new ArrayList<>();
        for (int d = 45; d >= 0; d--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (d * 86_400L);
            hr.diskUsedPct = (d > 35) ? 25.0 : 55.0; // one-time +30% install 36 days ago, completely flat for last 35 days
            ancientJumpDisk.add(hr);
        }
        assertNull("Trailing 30-day window must ignore ancient one-time installs when recent disk usage is flat",
                SubsystemHealthEvaluator.computeProjectedDaysTo85PctDisk(ancientJumpDisk, shortBumpSnap));

        // 72-hour (3.0-day) steady growth trend linearly extrapolates to 85%
        List<HostHourRollup> growingDisk = new ArrayList<>();
        for (int h = 72; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - h * 3600L;
            hr.diskUsedPct = 75.0 + ((72 - h) / 72.0) * 3.0; // +1%/day -> 78% now, ~7.0 days to 85%
            growingDisk.add(hr);
        }
        HostHealthStatus diskGrowSnap = new HostHealthStatus(
                true, true, false, 900L, 10L, NOW.toString(), NOW.toString(),
                "Ubuntu 24.04 LTS", "NVMe", 10.0, 100.0, 0L, 0L, 42.0, 0.5,
                null, null, false, 78.0, 390L, 500L, 45.0, 0L, 1000, 0L, 0L, 0L, 1.0, false, null);
        EvaluationResult diskGrowRes = evaluate(Map.of(), Map.of(), growingDisk, List.of(), List.of(),
                Map.of(), diskGrowSnap, null, null);
        DiagnosticIndicator diskGrowInd = findDtc(diskGrowRes, DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertNotNull(diskGrowInd);
        assertTrue("Growing disk below 85% must print ~projected days, got: " + diskGrowInd.observedText,
                diskGrowInd.observedText.contains("disk utilization 78.0% (projected ~7.0 days to 85% threshold)"));
    }

    @Test
    public void all19BuiltInDtcsEmitCanonicalScalarI18nMetricsAndFilterNonScalars() {
        long endHour = NOW.getEpochSecond();

        // 0. Direct sanitization unit check: keeps clean String/Number/Boolean, strips Lists/Maps/NaN/Infinity/internal keys
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("okStr", "g2, g4");
        raw.put("okInt", 7);
        raw.put("okLong", 42L);
        raw.put("okDouble", 12.5);
        raw.put("negZero", -0.0);
        raw.put("okBool", true);
        raw.put("nanVal", Double.NaN);
        raw.put("infVal", Double.POSITIVE_INFINITY);
        raw.put("listVal", List.of(1.0, 2.0));
        raw.put("mapVal", Map.of("nested", 1));
        raw.put("objVal", new Object());
        raw.put("detail", "prose copy");
        raw.put("channelDetail", "prose copy");
        raw.put("shiftDetail", "prose copy");
        raw.put("affectedChannels", "Detector(s) g2");
        raw.put("nicDegraded", true);
        raw.put("smartWear", true);
        Map<String, Object> clean = SubsystemHealthEvaluator.sanitizeScalarMetrics(raw);
        assertEquals(Set.of("okStr", "okInt", "okLong", "okDouble", "negZero", "okBool"), clean.keySet());
        assertEquals(0.0, ((Number) clean.get("negZero")).doubleValue(), 0.0);

        // 1. DIAG-WEATHER-RAINFALL (single-lane & multi-lane site-wide)
        List<LaneHourRollup> rainSeries = new ArrayList<>();
        List<LaneHourRollup> rainSeries2 = new ArrayList<>();
        for (int h = 48; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-rain", "LaneRain", "RAPISCAN_RPM", endHour - h * 3600L, 120.0, 1.4);
            LaneHourRollup r2 = nominalLaneHour("lane-rain-2", "LaneRain2", "RAPISCAN_RPM", endHour - h * 3600L, 120.0, 1.4);
            if (h == 4) {
                r.gammaBgMean = 162.0; r.gammaChannelMeans = new double[]{40.5, 40.5, 40.5, 40.5};
                r2.gammaBgMean = 162.0; r2.gammaChannelMeans = new double[]{40.5, 40.5, 40.5, 40.5};
            } else if (h == 3) {
                r.gammaBgMean = 148.0; r.gammaChannelMeans = new double[]{37.0, 37.0, 37.0, 37.0};
                r2.gammaBgMean = 148.0; r2.gammaChannelMeans = new double[]{37.0, 37.0, 37.0, 37.0};
            } else if (h == 2) {
                r.gammaBgMean = 132.0; r.gammaChannelMeans = new double[]{33.0, 33.0, 33.0, 33.0};
                r2.gammaBgMean = 132.0; r2.gammaChannelMeans = new double[]{33.0, 33.0, 33.0, 33.0};
            } else if (h == 1) {
                r.gammaBgMean = 123.0; r.gammaChannelMeans = new double[]{30.8, 30.8, 30.8, 30.8};
                r2.gammaBgMean = 123.0; r2.gammaChannelMeans = new double[]{30.8, 30.8, 30.8, 30.8};
            }
            rainSeries.add(r);
            rainSeries2.add(r2);
        }
        EvaluationResult rainRes = evaluate(Map.of("lane-rain", rainSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null);
        DiagnosticIndicator rainInd = findDtc(rainRes, DtcCode.DIAG_WEATHER_RAINFALL);
        assertNotNull(rainInd);
        assertScalarMetrics(rainInd, "affectedLanesCount", "peakRisePct", "decayHours");
        assertEquals(1, ((Number) rainInd.metrics.get("affectedLanesCount")).intValue());
        assertEquals(35.0, ((Number) rainInd.metrics.get("peakRisePct")).doubleValue(), 0.2);
        assertEquals(3.0, ((Number) rainInd.metrics.get("decayHours")).doubleValue(), 0.1);
        assertNotNull(rainRes.activeWeatherNotice());
        assertEquals(35.0, rainRes.activeWeatherNotice().peakRisePct(), 0.2);
        assertEquals(3.0, rainRes.activeWeatherNotice().decayHours(), 0.1);

        Map<String, List<LaneHourRollup>> siteRainLanes = new LinkedHashMap<>();
        siteRainLanes.put("lane-rain", rainSeries);
        siteRainLanes.put("lane-rain-2", rainSeries2);
        DiagnosticIndicator siteRainInd = findDtc(
                evaluate(siteRainLanes, Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_WEATHER_RAINFALL);
        assertNotNull(siteRainInd);
        assertEquals("site:weather", siteRainInd.targetUid);
        assertNull("Site-wide DIAG-WEATHER-RAINFALL must never emit drilldownLinks.laneView",
                siteRainInd.drilldownLinks != null ? siteRainInd.drilldownLinks.laneView() : null);

        // 2. DIAG-GAMMA-DIURNAL
        List<LaneHourRollup> diurnalSeries = new ArrayList<>();
        for (int h = 144; h >= 0; h--) {
            long ts = endHour - h * 3600L;
            int hr = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();
            LaneHourRollup r = nominalLaneHour("lane-diurnal", "LaneDiurnal", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (hr >= 15 && hr <= 17) {
                r.gammaBgMean = 160.0;
                r.gammaChannelMeans = new double[]{30.0, 50.0, 30.0, 50.0};
            }
            diurnalSeries.add(r);
        }
        DiagnosticIndicator diurnalInd = findDtc(
                evaluate(Map.of("lane-diurnal", diurnalSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_GAMMA_DIURNAL);
        assertNotNull(diurnalInd);
        assertScalarMetrics(diurnalInd, "maxSwingPct", "peerRatio", "flaggedDays", "windowDays", "peakWindowUtc", "affectedChannelIds");
        assertEquals("g2, g4", diurnalInd.metrics.get("affectedChannelIds"));

        // 3a. DIAG-GAMMA-DRIFT (short-term step + post-tamper)
        List<LaneHourRollup> driftShort = new ArrayList<>();
        for (int h = 120; h >= 0; h--) {
            long ts = endHour - h * 3600L;
            double g = (h <= 24) ? 156.0 : 120.0;
            LaneHourRollup r = nominalLaneHour("lane-drift-s", "LaneDriftS", "RAPISCAN_RPM", ts, g, 1.4);
            if (h == 26) r.tamperTransitionCount = 1;
            driftShort.add(r);
        }
        DiagnosticIndicator driftShortInd = findDtc(
                evaluate(Map.of("lane-drift-s", driftShort), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_GAMMA_DRIFT);
        assertNotNull(driftShortInd);
        assertScalarMetrics(driftShortInd, "shiftPct", "baselineMean", "recentMean", "postTamper",
                "longTermSlowRamp", "peerNormalized", "cleanDays", "onsetUtc");
        assertEquals(Boolean.FALSE, driftShortInd.metrics.get("longTermSlowRamp"));
        assertTrue(((Number) driftShortInd.metrics.get("cleanDays")).intValue() >= 5);

        // 3b. DIAG-GAMMA-DRIFT (long-term 60-day slow ramp; ensures fortnightlyMedians List is stripped)
        List<LaneHourRollup> driftLong = new ArrayList<>();
        for (int d = 60; d >= 0; d--) {
            double g = 100.0 + ((60 - d) / 60.0) * 14.0; // steady +14% ramp across 60 days
            for (int hr = 0; hr < 24; hr += 6) {
                long ts = endHour - (d * 86_400L) - (hr * 3600L);
                driftLong.add(nominalLaneHour("lane-drift-l", "LaneDriftL", "RAPISCAN_RPM", ts, g, 1.4));
            }
        }
        driftLong.sort(java.util.Comparator.comparingLong(r -> r.bucketHourEpochSec));
        DiagnosticIndicator driftLongInd = findDtc(
                evaluate(Map.of("lane-drift-l", driftLong), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_GAMMA_DRIFT);
        assertNotNull(driftLongInd);
        assertScalarMetrics(driftLongInd, "shiftPct", "baselineMean", "recentMean", "postTamper",
                "longTermSlowRamp", "peerNormalized", "cleanDays", "onsetUtc");
        assertEquals(Boolean.TRUE, driftLongInd.metrics.get("longTermSlowRamp"));
        assertFalse("Non-scalar fortnightlyMedians list must be stripped", driftLongInd.metrics.containsKey("fortnightlyMedians"));

        // 4a & 4b. DIAG-GAMMA-ALIGNMENT (single channel + pillar pair)
        List<LaneHourRollup> alignSingle = new ArrayList<>();
        List<LaneHourRollup> alignPillar = new ArrayList<>();
        for (int h = 20; h >= 1; h--) {
            long ts = endHour - h * 3600L;
            LaneHourRollup rs = nominalLaneHour("lane-align-s", "LaneAlignS", "RAPISCAN_RPM", ts, 120.0, 1.4);
            rs.gammaChannelMeans = new double[]{30.0, 45.0, 30.0, 30.0};
            alignSingle.add(rs);
            LaneHourRollup rp = nominalLaneHour("lane-align-p", "LaneAlignP", "RAPISCAN_RPM", ts, 120.0, 1.4);
            // Master (68) vs Slave (54) diverges 23% across all 20h, while each individual channel diverges only 10h (<12h)
            rp.gammaChannelMeans = (h % 2 == 0)
                    ? new double[]{35.0, 33.0, 28.0, 26.0}
                    : new double[]{33.0, 35.0, 26.0, 28.0};
            alignPillar.add(rp);
        }
        DiagnosticIndicator alignSInd = findDtc(
                evaluate(Map.of("lane-align-s", alignSingle), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_GAMMA_ALIGNMENT);
        assertNotNull(alignSInd);
        assertScalarMetrics(alignSInd, "divergencePct", "divergentHours24h", "affectedChannel", "isPillarPair");
        assertEquals("g2", alignSInd.metrics.get("affectedChannel"));
        assertEquals(Boolean.FALSE, alignSInd.metrics.get("isPillarPair"));

        DiagnosticIndicator alignPInd = findDtc(
                evaluate(Map.of("lane-align-p", alignPillar), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_GAMMA_ALIGNMENT);
        assertNotNull(alignPInd);
        assertScalarMetrics(alignPInd, "divergencePct", "divergentHours24h", "affectedChannel", "isPillarPair");
        assertEquals("Master vs Slave", alignPInd.metrics.get("affectedChannel"));
        assertEquals(Boolean.TRUE, alignPInd.metrics.get("isPillarPair"));

        // 5. DIAG-GAMMA-HV-SHORT
        List<LaneHourRollup> hvSeries = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-hv", "LaneHv", "RAPISCAN_RPM", endHour - h * 3600L, 120.0, 1.4);
            if (h < 8) {
                r.gammaFanoRatio = 7.2;
                r.gammaChannelFano = new double[]{1.0, 1.0, 7.2, 1.0};
                r.gammaChannelBidirectionalSpikes = new int[]{0, 0, 2, 0};
                r.gammaLowCount = 1;
            }
            hvSeries.add(r);
        }
        DiagnosticIndicator hvInd = findDtc(
                evaluate(Map.of("lane-hv", hvSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_GAMMA_HV_SHORT);
        assertNotNull(hvInd);
        assertScalarMetrics(hvInd, "badHours24h", "maxFano", "stuckOrDeadHours", "bidirectionalSpikes",
                "repeatedGammaLow", "gammaLow7d", "gammaLow24h", "affectedChannel");
        assertEquals("g3", hvInd.metrics.get("affectedChannel"));
        assertEquals(Boolean.TRUE, hvInd.metrics.get("bidirectionalSpikes"));

        // 6. DIAG-GAMMA-SUPPRESSION
        List<LaneHourRollup> suppSeries = new ArrayList<>();
        for (int h = 48; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-supp", "LaneSupp", "RAPISCAN_RPM", endHour - h * 3600L, 120.0, 1.4);
            if (h < 5) {
                r.bgSuppressionDipCount = 1;
                r.subThresholdGammaAlarmCount = 1;
            }
            suppSeries.add(r);
        }
        DiagnosticIndicator suppInd = findDtc(
                evaluate(Map.of("lane-supp", suppSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_GAMMA_SUPPRESSION);
        assertNotNull(suppInd);
        assertScalarMetrics(suppInd, "dipEvents7d", "subThresholdAlarms7d");

        // 7. DIAG-GAMMA-HIGH-REPEAT
        List<LaneHourRollup> ghSeries = new ArrayList<>();
        for (int h = 72; h >= 0; h--) {
            long ts = endHour - h * 3600L;
            int hr = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();
            LaneHourRollup r = nominalLaneHour("lane-gh", "LaneGh", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (hr == 10 && h <= 70) {
                r.gammaHighCount = 3;
                r.gammaHighQuickRecoveryCount = 3;
            }
            ghSeries.add(r);
        }
        DiagnosticIndicator ghInd = findDtc(
                evaluate(Map.of("lane-gh", ghSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_GAMMA_HIGH_REPEAT);
        assertNotNull(ghInd);
        assertScalarMetrics(ghInd, "gh7d", "gh24h", "shiftClusterPct", "peakShiftWindowUtc");
        assertEquals("08:00-16:00 UTC", ghInd.metrics.get("peakShiftWindowUtc"));

        // 8. DIAG-NEUTRON-CORONA (single channel + morning condensation)
        List<LaneHourRollup> coronaSeries = new ArrayList<>();
        for (int h = 96; h >= 0; h--) {
            long ts = endHour - h * 3600L;
            int hr = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();
            LaneHourRollup r = nominalLaneHour("lane-corona", "LaneCorona", "RAPISCAN_RPM", ts, 120.0, (hr >= 5 && hr <= 7) ? 3.4 : 1.2);
            if (h < 4) {
                r.neutronChannelSpikes = new int[]{0, 0, 0, 3};
                r.neutronChannelMax = new double[]{2.0, 2.0, 2.0, 15.0};
            }
            coronaSeries.add(r);
        }
        DiagnosticIndicator coronaInd = findDtc(
                evaluate(Map.of("lane-corona", coronaSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_NEUTRON_CORONA);
        assertNotNull(coronaInd);
        assertScalarMetrics(coronaInd, "singleChannelSpikes", "coronaSpikes7d", "coronaChannel",
                "morningCondensation", "morningCoronaDays", "morningCoronaRatio");
        assertEquals("n4", coronaInd.metrics.get("coronaChannel"));
        assertEquals(Boolean.TRUE, coronaInd.metrics.get("singleChannelSpikes"));
        assertEquals(Boolean.TRUE, coronaInd.metrics.get("morningCondensation"));

        // 9. DIAG-NEUTRON-DRIFT
        List<LaneHourRollup> nDriftSeries = new ArrayList<>();
        for (int h = 72; h >= 0; h--) {
            double n = (h <= 23) ? 2.4 : 1.4;
            LaneHourRollup r = nominalLaneHour("lane-ndrift", "LaneNDrift", "RAPISCAN_RPM", endHour - h * 3600L, 120.0, n);
            if (h < 30) r.neutronFanoRatio = 4.4;
            nDriftSeries.add(r);
        }
        DiagnosticIndicator nDriftInd = findDtc(
                evaluate(Map.of("lane-ndrift", nDriftSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_NEUTRON_DRIFT);
        assertNotNull(nDriftInd);
        assertScalarMetrics(nDriftInd, "rateShift", "shiftPct", "baselineMean", "recentMean",
                "abnormalFano", "abnormalFanoHours", "worstFano");
        assertEquals(Boolean.TRUE, nDriftInd.metrics.get("rateShift"));
        assertEquals(Boolean.TRUE, nDriftInd.metrics.get("abnormalFano"));

        // 10. DIAG-RF-GAMMA-NEUTRON
        List<LaneHourRollup> rfSeries = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-rf", "LaneRf", "RAPISCAN_RPM", endHour - h * 3600L, 120.0, 1.4);
            if (h < 4) r.masterOnlyGammaInducedNeutronAlarms = 1;
            rfSeries.add(r);
        }
        DiagnosticIndicator rfInd = findDtc(
                evaluate(Map.of("lane-rf", rfSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_RF_GAMMA_NEUTRON);
        assertNotNull(rfInd);
        assertScalarMetrics(rfInd, "rfGammaNeutronCount7d");

        // 11. DIAG-TAMPER-FLAP
        List<LaneHourRollup> flapSeries = new ArrayList<>();
        LaneHourRollup flapHr = nominalLaneHour("lane-flap", "LaneFlap", "RAPISCAN_RPM", endHour - 3600L, 120.0, 1.4);
        flapHr.tamperTransitionCount = 8;
        flapHr.tamperActiveSeconds = 40;
        flapHr.tamperMedianDwellSec = 5.0;
        flapSeries.add(flapHr);
        DiagnosticIndicator flapInd = findDtc(
                evaluate(Map.of("lane-flap", flapSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_TAMPER_FLAP);
        assertNotNull(flapInd);
        assertScalarMetrics(flapInd, "transitions24h", "medianDwellSec");

        // 12. DIAG-POWER-LOSS-TAMPER (batteryDepletionLanes must be an Integer scalar, NOT a List!)
        long powerMs = NOW.minusSeconds(10 * 3600L).toEpochMilli();
        List<TamperEvent> powerTampers = List.of(
                new TamperEvent(powerMs, "lane-p1", "LaneP1", 3600),
                new TamperEvent(powerMs + 2000L, "lane-p2", "LaneP2", 3600)
        );
        List<DisconnectEvent> powerDiscs = List.of(
                new DisconnectEvent(powerMs + 45L * 60_000L, "lane-p1", "LaneP1", 600)
        );
        List<LaneHourRollup> p1Series = new ArrayList<>();
        for (int h = 12; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-p1", "LaneP1", "RAPISCAN_RPM", endHour - h * 3600L, 120.0, 1.4);
            if (h == 10) r.tamperActiveSeconds = 3600;
            if (h == 3) r.rpmOfflineSeconds = 600;
            p1Series.add(r);
        }
        DiagnosticIndicator powerInd = findDtc(
                evaluate(Map.of("lane-p1", p1Series), Map.of(), List.of(), powerDiscs, powerTampers, Map.of(), null, null, null),
                DtcCode.DIAG_POWER_LOSS_TAMPER);
        assertNotNull(powerInd);
        assertScalarMetrics(powerInd, "simultaneousTamperLanes", "batteryDepletionLanes",
                "shortBatteryRuntime", "tamperToOfflineMinutes");
        assertTrue("batteryDepletionLanes must be an Integer", powerInd.metrics.get("batteryDepletionLanes") instanceof Integer);
        assertEquals(2, ((Number) powerInd.metrics.get("simultaneousTamperLanes")).intValue());
        assertEquals(1, ((Number) powerInd.metrics.get("batteryDepletionLanes")).intValue());
        assertEquals(Boolean.TRUE, powerInd.metrics.get("shortBatteryRuntime"));
        assertEquals(45.0, ((Number) powerInd.metrics.get("tamperToOfflineMinutes")).doubleValue(), 0.2);

        // 13. DIAG-OCC-SPEED-ANOMALY
        List<LaneHourRollup> occSeries = new ArrayList<>();
        for (int h = 48; h >= 0; h--) {
            LaneHourRollup r = nominalLaneHour("lane-occ", "LaneOcc", "RAPISCAN_RPM", endHour - h * 3600L, 120.0, 1.4);
            r.occupancyCount = 10;
            r.speedSampleCount = 4;
            r.speedMissingOrZero = 6;
            r.speedModeKph = 22.0;
            r.gammaAlarmCount = 1;
            if (h < 24) r.ghostOccupancyLt1s = 2;
            occSeries.add(r);
        }
        DiagnosticIndicator occInd = findDtc(
                evaluate(Map.of("lane-occ", occSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_OCC_SPEED_ANOMALY);
        assertNotNull(occInd);
        assertScalarMetrics(occInd, "deadOccupancySensor", "stuckEveryOccAlarming", "ghostOccupancy",
                "missingSpeed", "highModalSpeed", "highGammaAlarmRate", "ghostCount24h",
                "missingSpeedPct", "modalSpeedKph", "gammaAlarmRatePct", "alarmRate24hPct", "occCount24h");

        // 14. DIAG-CAM-OPTICS-OCR
        List<LaneHourRollup> camSeries = new ArrayList<>();
        for (int h = 72; h >= 0; h--) {
            long ts = endHour - h * 3600L;
            int hr = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();
            LaneHourRollup r = nominalLaneHour("lane-cam", "LaneCam", "RAPISCAN_RPM", ts, 120.0, 1.4);
            if (h >= 24) {
                r.ocrAttemptCount = 4;
                r.ocrConfidenceP50 = 0.88;
            } else {
                r.ocrAttemptCount = 2;
                r.ocrConfidenceP50 = 0.55;
                if (h < 8) { r.cameraDisconnectCount = 1; r.cameraOfflineSeconds = 200; }
                if (h < 6) { r.webrelayErrorCount = 1; }
            }
            if (hr == 2) r.nightLowLumaPct = 90.0;
            camSeries.add(r);
        }
        DiagnosticIndicator camInd = findDtc(
                evaluate(Map.of("lane-cam", camSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_CAM_OPTICS_OCR);
        assertNotNull(camInd);
        assertScalarMetrics(camInd, "rtspChurn", "nightLowLuma", "ocrConfidenceDrop", "webrelayErrors",
                "cameraDrops24h", "cameraOfflineSec24h", "nightLowLumaDays", "ocrDropPct",
                "ocrBaselineP50", "ocrRecentP50", "ocrAttempts", "webrelayErrorCount24h");

        // 15. DIAG-CONFIG-OR-REBOOT
        List<LaneHourRollup> cfgSeries = new ArrayList<>();
        LaneHourRollup cfgHr = nominalLaneHour("lane-cfg", "LaneCfg", "RAPISCAN_RPM", endHour - 3600L, 120.0, 1.4);
        cfgHr.detectorDisabledMaskChanged = 1;
        cfgHr.latestDetectorMask = "1101";
        cfgHr.setupConfigChangeCount = 2;
        cfgHr.setupChangeSummary = "SG1 highBg 1200->1500";
        cfgHr.unexpectedPowerCycleCount = 2;
        cfgHr.controllerClockSkewMinutes = 25.0;
        cfgSeries.add(cfgHr);
        DiagnosticIndicator cfgInd = findDtc(
                evaluate(Map.of("lane-cfg", cfgSeries), Map.of(), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_CONFIG_OR_REBOOT);
        assertNotNull(cfgInd);
        assertScalarMetrics(cfgInd, "detectorMaskDisabled", "setupConfigChanged", "unexpectedPowerCycles",
                "clockSkew", "isolatedReboots7d", "latestDetectorMask", "clockSkewMin", "setupChangeCount");
        assertEquals(2, ((Number) cfgInd.metrics.get("setupChangeCount")).intValue());

        // 16. DIAG-MOBILE-STAB-BATT
        List<MobileHourRollup> mobSeries = new ArrayList<>();
        MobileHourRollup mOld = new MobileHourRollup();
        mOld.bucketHourEpochSec = endHour - 15L * 86_400L;
        mOld.deviceUid = "mob-1";
        mOld.label = "RS350-Unit1";
        mOld.deviceModel = "RS-350";
        mOld.equipmentFamily = "MOBILE_RS350";
        mOld.estimatedFullRuntimeMin = 600.0;
        mOld.coldStartStabP95Sec = 90.0;
        mOld.energyResolutionFwhmPct = 6.5;
        mobSeries.add(mOld);

        MobileHourRollup mNew = new MobileHourRollup();
        mNew.bucketHourEpochSec = endHour - 3600L;
        mNew.deviceUid = "mob-1";
        mNew.label = "RS350-Unit1";
        mNew.deviceModel = "RS-350";
        mNew.equipmentFamily = "MOBILE_RS350";
        mNew.estimatedFullRuntimeMin = 350.0;
        mNew.coldStartStabP95Sec = 360.0;
        mNew.stabilizationLockLossCount = 4;
        mNew.k40PeakDriftPct = 3.2;
        mNew.energyResolutionFwhmPct = 8.4;
        mNew.rtcClockSkewMaxSec = 45.0;
        mNew.gpsFixSamples = 40;
        mNew.gpsFixLostSamples = 25;
        mobSeries.add(mNew);

        DiagnosticIndicator mobInd = findDtc(
                evaluate(Map.of(), Map.of("mob-1", mobSeries), List.of(), List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_MOBILE_STAB_BATT);
        assertNotNull(mobInd);
        assertScalarMetrics(mobInd, "batteryDecay", "stabilizationIssue", "k40OrFwhmDrift", "rtcOrGpsIssue",
                "runtimeMin", "runtimeDecayPct", "stabP95Sec", "lockLosses",
                "k40DriftPct", "fwhmDeltaPp", "rtcSkewSec", "gpsLossPct");

        // 17. DIAG-NET-CORRELATED-DROP
        long burstMs = NOW.minusSeconds(1800).toEpochMilli();
        List<DisconnectEvent> netDrops = List.of(
                new DisconnectEvent(burstMs, "l1", "L1", 30),
                new DisconnectEvent(burstMs + 300, "l2", "L2", 30),
                new DisconnectEvent(burstMs + 600, "l3", "L3", 30)
        );
        HostHourRollup netPrior = new HostHourRollup();
        netPrior.bucketHourEpochSec = endHour - 48L * 3600L;
        netPrior.nicLinkSpeedMbps = 1000;
        HostHourRollup netCur = new HostHourRollup();
        netCur.bucketHourEpochSec = endHour - 3600L;
        netCur.nicLinkSpeedMbps = 100;
        netCur.nicRxTxErrorsDelta = 250L;
        netCur.ntpMaxOffsetMs = 750.0;
        netCur.uffSmbErrorCount = 7;
        netCur.uffSmbLatencyP95Ms = 6200.0;
        netCur.tunnelDisconnectCount = 8;
        EvaluationResult netRes = evaluate(Map.of(), Map.of(), List.of(netPrior, netCur), netDrops, List.of(),
                Map.of(), null, null, null);
        DiagnosticIndicator netInd = findDtc(netRes, DtcCode.DIAG_NET_CORRELATED_DROP);
        assertNotNull(netInd);
        assertScalarMetrics(netInd, "correlatedBurst", "burstLanes", "nicIssue", "nicSpeedMbps", "nicErrors24h",
                "ntpDrift", "ntpOffsetMs", "uffIssue", "uffErrors", "uffLatencyMs", "tunnelChurn", "tunnelDrops24h");
        assertEquals(3, netRes.correlatedOutageGroups().get(0).toMap().get("affectedLaneCount"));
        assertEquals(3, netRes.correlatedOutageGroups().get(0).toMap().get("windowSeconds"));

        // 18. DIAG-HOST-STORAGE-THERMAL
        HostHealthStatus hostSnap = new HostHealthStatus(
                true, true, false, 900L, 10L, NOW.toString(), NOW.toString(),
                "Ubuntu 24.04", "NVMe", 85.0, 12.0, 3L, 0L, 48.0, 0.5,
                null, 64.0, true, 82.0, 410L, 500L, 84.0, 5L, 1000, 0L, 0L, 0L, 1.0, false, null);
        List<HostHourRollup> hostSeries = new ArrayList<>();
        for (int h = 72; h >= 0; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - h * 3600L;
            hr.diskUsedPct = 79.0 + ((72 - h) / 72.0) * 3.0; // +1%/day -> 82% now, ~3.0 days to 85%
            if (h < 4) {
                hr.cpuTempCMax = 90.0;
                hr.cpuThermalThrottleDelta = 2;
            }
            hostSeries.add(hr);
        }
        GatewayTlsStatus tlsSnap = new GatewayTlsStatus(true, GatewayTlsCertInspector.STATUS_CRITICAL, 10L,
                NOW.minusSeconds(86400).toString(), NOW.plusSeconds(10 * 86400L).toString(), "CN=oscar", "CN=oscar", true);
        DiagnosticIndicator hostInd = findDtc(
                evaluate(Map.of(), Map.of(), hostSeries, List.of(), List.of(), Map.of(), hostSnap, null, tlsSnap),
                DtcCode.DIAG_HOST_STORAGE_THERMAL);
        assertNotNull(hostInd);
        assertScalarMetrics(hostInd, "nvmeIssue", "nvmeWearPct", "nvmeSparePct", "nvmeMediaErrors",
                "thermalThrottle", "thermalThrottleHours24h", "diskPressure", "diskUsedPct", "diskDaysTo85",
                "staleBackup", "backupAgeHours", "tlsExpiring", "tlsDaysRemaining");
        assertNull("DIAG-HOST-STORAGE-THERMAL must have drilldownLinks.laneView == null",
                hostInd.drilldownLinks != null ? hostInd.drilldownLinks.laneView() : null);

        // 19. DIAG-UPS-POWER-QUALITY
        List<HostHourRollup> upsSeries = new ArrayList<>();
        HostHourRollup u1 = new HostHourRollup();
        u1.bucketHourEpochSec = endHour - 20L * 86_400L;
        u1.upsFullChargeRuntimeMin = 60.0;
        u1.upsBrownoutCount = 6;
        u1.upsOnBatteryEvents = 3;
        upsSeries.add(u1);
        HostHourRollup u2 = new HostHourRollup();
        u2.bucketHourEpochSec = endHour - 3600L;
        u2.upsFullChargeRuntimeMin = 30.0;
        u2.upsOnBatteryEvents = 3;
        u2.upsReplaceBattery = true;
        upsSeries.add(u2);
        DiagnosticIndicator upsInd = findDtc(
                evaluate(Map.of(), Map.of(), upsSeries, List.of(), List.of(), Map.of(), null, null, null),
                DtcCode.DIAG_UPS_POWER_QUALITY);
        assertNotNull(upsInd);
        assertScalarMetrics(upsInd, "replaceBattery", "brownoutBurst", "brownouts30d",
                "outageBurst", "outages7d", "outages30d", "runtimeDecay", "upsRuntimeDecayPct");
        assertNull("DIAG-UPS-POWER-QUALITY must have drilldownLinks.laneView == null",
                upsInd.drilldownLinks != null ? upsInd.drilldownLinks.laneView() : null);
        assertNull("DIAG-NET-CORRELATED-DROP must have drilldownLinks.laneView == null",
                netInd.drilldownLinks != null ? netInd.drilldownLinks.laneView() : null);
        assertNull("DIAG-POWER-LOSS-TAMPER must have drilldownLinks.laneView == null",
                powerInd.drilldownLinks != null ? powerInd.drilldownLinks.laneView() : null);
        assertNull("DIAG-MOBILE-STAB-BATT must have drilldownLinks.laneView == null",
                mobInd.drilldownLinks != null ? mobInd.drilldownLinks.laneView() : null);
        assertEquals("/lane-view?name=LaneDiurnal", diurnalInd.drilldownLinks.laneView());
    }

    private static void assertScalarMetrics(DiagnosticIndicator ind, String... requiredKeys) {
        assertNotNull("Indicator metrics map must not be null for " + ind.dtcCode, ind.metrics);
        for (Map.Entry<String, Object> e : ind.metrics.entrySet()) {
            Object v = e.getValue();
            assertTrue("Metric " + ind.dtcCode + "." + e.getKey() + " must be scalar primitive, was "
                            + (v != null ? v.getClass().getName() : "null"),
                    v instanceof String || v instanceof Number || v instanceof Boolean);
        }
        for (String key : requiredKeys) {
            assertTrue("Missing required metric '" + key + "' on " + ind.dtcCode + " (present: " + ind.metrics.keySet() + ")",
                    ind.metrics.containsKey(key));
        }
    }

    private static EvaluationResult evaluate(
            Map<String, List<LaneHourRollup>> lanes,
            Map<String, List<MobileHourRollup>> mobiles,
            List<HostHourRollup> hosts,
            List<DisconnectEvent> drops,
            List<TamperEvent> tampers,
            Map<String, DiagnosticIndicator> prev,
            HostHealthStatus hostSnap,
            UpsStatus upsSnap,
            GatewayTlsStatus tlsSnap
    ) {
        return SubsystemHealthEvaluator.evaluate(
                lanes, mobiles, hosts, drops, tampers, prev, hostSnap, upsSnap, tlsSnap, REGISTRY, CFG, NOW);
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
