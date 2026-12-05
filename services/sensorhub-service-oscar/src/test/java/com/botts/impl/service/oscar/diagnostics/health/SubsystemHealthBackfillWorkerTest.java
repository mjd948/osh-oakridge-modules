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
import com.botts.impl.service.oscar.diagnostics.SystemDiagnosticsServlet;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthBackfillWorker.ArchiveSource;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthBackfillWorker.DirectoryParquetArchiveSource;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthBackfillWorker.ParquetFileRef;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthBackfillWorker.StreamDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthBackfillWorker.TargetType;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AckAction;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AnnotationScopeType;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillAction;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceCategory;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.security.OscarServletSecurity;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.duckdb.DuckDBAppender;
import org.duckdb.DuckDBConnection;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.slf4j.LoggerFactory;

import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end verification of {@link SubsystemHealthBackfillWorker} against real DuckDB-written
 * Parquet V2 files across multiple months, verifying newest-first ordering, checkpoint idempotency,
 * live-hour preservation, {@code rebuild} preservation of annotations/acks, REST RBAC/validation,
 * graceful H2/empty degradation, and full Layer 1 + Layer 2 DTC firing straight from backfilled rollups.
 */
public class SubsystemHealthBackfillWorkerTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    private record RawObsRow(long dsId, Instant phenomenonTime, String json) {}

    @Test
    public void endToEndBackfillExtractsAllSignalsNewestFirstPreservesLiveHoursAndFiresAllExpectedDtcs() throws Exception {
        // Fixed evaluation clock: 2026-12-03T18:00:00Z (spans months 2026-12, 2026-11, 2026-10)
        Instant now = Instant.parse("2026-12-03T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);

        Map<Long, StreamDescriptor> streams = new LinkedHashMap<>();
        long nextDs = 100L;

        // Register healthy peer lanes 01..04 (also used for correlated >=3-lane drop & rainstorm)
        Map<String, Map<String, Long>> laneDs = new LinkedHashMap<>();
        String[] allLaneIds = {
                "lane-01", "lane-02", "lane-03", "lane-04",
                "lane-07", "lane-08", "lane-12", "lane-14",
                "lane-15", "lane-19", "lane-24", "lane-30", "lane-31"
        };
        for (String slug : allLaneIds) {
            String uid = "urn:osh:system:lane:" + slug;
            String label = slug.toUpperCase(Locale.ROOT);
            Map<String, Long> m = new LinkedHashMap<>();
            for (String out : List.of("gammaCounts", "gammaThreshold", "neutronCounts",
                    "speed", "tamper", "connectionStatus", "setupGamma", "dailyFile")) {
                long id = nextDs++;
                streams.put(id, new StreamDescriptor(id, out, TargetType.LANE_RPM, uid, label, "RAPISCAN_RPM", "Rapiscan", "", "unknown"));
                m.put(out, id);
            }
            for (String out : List.of("occupancy", "vehicleOcr")) {
                long id = nextDs++;
                streams.put(id, new StreamDescriptor(id, out, TargetType.LANE_SYSTEM, uid, label, "RAPISCAN_RPM", "Rapiscan", "", "unknown"));
                m.put(out, id);
            }
            long camConnId = nextDs++;
            streams.put(camConnId, new StreamDescriptor(camConnId, "connectionStatus", TargetType.LANE_CAMERA, uid, label, "RAPISCAN_RPM", "ffmpeg", "", "unknown"));
            m.put("cameraConn", camConnId);
            laneDs.put(slug, m);
        }

        // Register Mobile RS-350 unit
        String mobUid = "urn:osh:system:mobile:rs350-01";
        long mobStatusDs = nextDs++;
        streams.put(mobStatusDs, new StreamDescriptor(mobStatusDs, "status", TargetType.MOBILE_DEVICE,
                mobUid, "RS350-Unit01", "MOBILE_RS350", "RS-350", "", "4.2.1"));

        // Collect synthetic raw observations partitioned by month (2026-10, 2026-11, 2026-12)
        Map<String, List<RawObsRow>> rowsByMonth = new LinkedHashMap<>();
        rowsByMonth.put("2026-10", new ArrayList<>());
        rowsByMonth.put("2026-11", new ArrayList<>());
        rowsByMonth.put("2026-12", new ArrayList<>());

        // --- Month 2026-10: historical baseline sample so newest-first order across 3 months is verified ---
        Instant octTs = Instant.parse("2026-10-15T12:00:00Z");
        for (int s = 0; s < 10; s++) {
            addRow(rowsByMonth, laneDs.get("lane-01").get("gammaCounts"), octTs.plusSeconds(s * 60L),
                    gammaJson(octTs.plusSeconds(s * 60L), "Background", 120, 30, 30, 30, 30));
        }
        // Inject a malformed JSON row to verify single-parse TRY(from_json(...)) ignores corrupt records cleanly
        addRow(rowsByMonth, laneDs.get("lane-01").get("gammaCounts"), octTs.plusSeconds(900L), "{corrupt-json");

        // --- 6-day continuous window (2026-11-28 .. 2026-12-03T17:59Z, spanning 2026-11 & 2026-12!) ---
        Instant windowStart = Instant.parse("2026-11-28T00:00:00Z");
        for (long hrEpoch = windowStart.getEpochSecond(); hrEpoch < now.getEpochSecond(); hrEpoch += 3600L) {
            Instant hrTs = Instant.ofEpochSecond(hrEpoch);
            int hourOfDay = hrTs.atZone(ZoneOffset.UTC).getHour();
            boolean inLast24h = hrEpoch >= now.getEpochSecond() - 86_400L;
            boolean inLast4h = hrEpoch >= now.getEpochSecond() - (4L * 3600L);

            // 1. Healthy peers Lane01..Lane04 + Rainstorm washout on Lane01..Lane04 in last 4h
            //    (hours -4, -3, -2 elevated +30% -> +22% -> +12% across all 4 channels with flat neutron,
            //     then hour -1 returns to baseline so Pb-214 decay tail triggers DIAG-WEATHER-RAINFALL!)
            double rainFactor = 1.0;
            if (hrEpoch == now.getEpochSecond() - 4L * 3600L) rainFactor = 1.32;
            else if (hrEpoch == now.getEpochSecond() - 3L * 3600L) rainFactor = 1.24;
            else if (hrEpoch == now.getEpochSecond() - 2L * 3600L) rainFactor = 1.12;

            for (String peer : List.of("lane-01", "lane-02", "lane-03", "lane-04")) {
                int ch = (int) Math.round(30.0 * rainFactor);
                int gross = ch * 4;
                for (int s = 0; s < 10; s++) {
                    Instant t = hrTs.plusSeconds(s * 30L);
                    int jitter = (s % 2 == 0) ? 1 : -1;
                    addRow(rowsByMonth, laneDs.get(peer).get("gammaCounts"), t,
                            gammaJson(t, "Background", gross + jitter, ch, ch, ch, ch + jitter));
                    addRow(rowsByMonth, laneDs.get(peer).get("neutronCounts"), t,
                            neutronJson(t, "Background", 2, 1, 0, 1, 0));
                }
            }

            // 2. Lane07: Diurnal single-pillar gamma swing (g2 & g4 rise +65% during 14:00-17:00 UTC) -> DIAG-GAMMA-DIURNAL
            boolean diurnalPeak = (hourOfDay >= 14 && hourOfDay <= 17);
            for (int s = 0; s < 12; s++) {
                Instant t = hrTs.plusSeconds(s * 30L);
                int g1 = 30;
                int g2 = diurnalPeak ? 54 : 30;
                int g3 = 30;
                int g4 = diurnalPeak ? 54 : 30;
                addRow(rowsByMonth, laneDs.get("lane-07").get("gammaCounts"), t,
                        gammaJson(t, "Background", g1 + g2 + g3 + g4, g1, g2, g3, g4));
                addRow(rowsByMonth, laneDs.get("lane-07").get("neutronCounts"), t,
                        neutronJson(t, "Background", 2, 1, 0, 1, 0));
            }

            // 3. Lane08: Single-channel g3 bidirectional HV short spikes (Fano > 3.0) in last 24h -> DIAG-GAMMA-HV-SHORT
            for (int s = 0; s < 20; s++) {
                Instant t = hrTs.plusSeconds(s * 30L);
                int g3;
                if (inLast24h) {
                    // Alternate high (+120%) and low (-85%) spikes on g3 -> huge variance/Fano & bidirectional spikes!
                    g3 = (s % 4 == 0) ? 72 : ((s % 4 == 1) ? 4 : 30);
                } else {
                    g3 = 30 + (s % 2);
                }
                addRow(rowsByMonth, laneDs.get("lane-08").get("gammaCounts"), t,
                        gammaJson(t, "Background", 90 + g3, 30, 30, g3, 30));
            }

            // 4. Lane24: Early-morning (04:00-08:00 UTC) neutron corona + n2 spikes + Fault - Neutron High -> DIAG-NEUTRON-CORONA
            boolean earlyMorning = (hourOfDay >= 4 && hourOfDay <= 8);
            for (int s = 0; s < 12; s++) {
                Instant t = hrTs.plusSeconds(s * 30L);
                if (earlyMorning && s == 0) {
                    addRow(rowsByMonth, laneDs.get("lane-24").get("neutronCounts"), t,
                            neutronJson(t, "Fault - Neutron High", 160, 1, 157, 1, 1));
                } else if (earlyMorning && s <= 3) {
                    addRow(rowsByMonth, laneDs.get("lane-24").get("neutronCounts"), t,
                            neutronJson(t, "Background", 14, 0, 14, 0, 0));
                } else {
                    int nVal = earlyMorning ? 4 : 1;
                    addRow(rowsByMonth, laneDs.get("lane-24").get("neutronCounts"), t,
                            neutronJson(t, "Background", nVal, 0, nVal, 0, 0));
                }
            }

            // 5. Lane12: Shift-hour (08:00-15:00 UTC) Fault - Gamma High + quick recovery + bg suppression dip + sub-threshold gamma alarm
            addRow(rowsByMonth, laneDs.get("lane-12").get("gammaThreshold"), hrTs.plusSeconds(5),
                    "{\"samplingTime\":\"" + hrTs.plusSeconds(5) + "\",\"threshold\":195.0,\"sigma\":10.8,\"nSigma\":7.0,\"latestGammaBackground\":120.0}");
            for (int s = 0; s < 12; s++) {
                Instant t = hrTs.plusSeconds(s * 30L);
                if (hourOfDay >= 9 && hourOfDay <= 14 && s == 1 && hrEpoch >= now.getEpochSecond() - 3L * 86_400L) {
                    addRow(rowsByMonth, laneDs.get("lane-12").get("gammaCounts"), t,
                            gammaJson(t, "Fault - Gamma High", 600, 150, 150, 150, 150));
                } else if (s == 3 && hourOfDay == 10 && hrEpoch >= now.getEpochSecond() - 4L * 86_400L) {
                    // Background suppression dip (90 <= 120 * 0.90)
                    addRow(rowsByMonth, laneDs.get("lane-12").get("gammaCounts"), t,
                            gammaJson(t, "Background", 90, 22, 23, 22, 23));
                } else {
                    addRow(rowsByMonth, laneDs.get("lane-12").get("gammaCounts"), t,
                            gammaJson(t, "Background", 120, 30, 30, 30, 30));
                }
            }
            if (hourOfDay == 10 && hrEpoch >= now.getEpochSecond() - 5L * 86_400L) {
                // Sub-threshold gamma alarm (maxGamma 140 < threshold 195)
                Instant oStart = hrTs.plusSeconds(120);
                Instant oEnd = oStart.plusSeconds(8);
                addRow(rowsByMonth, laneDs.get("lane-12").get("occupancy"), oEnd,
                        occupancyJson(oStart, oEnd, 140.0, 2.0, true, false, 10));
            }

            // 6. Lane15: Declining OCR confidence (0.92 baseline -> 0.52 in last 24h) + camera disconnects -> DIAG-CAM-OPTICS-OCR
            if (hourOfDay >= 8 && hourOfDay <= 17) {
                double ocrConf = inLast24h ? 0.52 : 0.92;
                for (int k = 0; k < 4; k++) {
                    Instant t = hrTs.plusSeconds(60L * (k + 1));
                    addRow(rowsByMonth, laneDs.get("lane-15").get("vehicleOcr"), t,
                            String.format(Locale.US,
                                    "{\"sampleTime\":\"%s\",\"value\":\"MSCU1234567\",\"normalizedValue\":\"MSCU1234567\",\"confidence\":%.2f,\"checksumValid\":true}",
                                    t, ocrConf));
                }
            }
            if (inLast24h && hourOfDay >= 6 && hourOfDay <= 13) {
                // 8 camera disconnect/reconnect drops in last 24h (>=6 triggers rtspChurn)
                addRow(rowsByMonth, laneDs.get("lane-15").get("cameraConn"), hrTs.plusSeconds(10),
                        "{\"samplingTime\":\"" + hrTs.plusSeconds(10) + "\",\"isConnected\":true}");
                addRow(rowsByMonth, laneDs.get("lane-15").get("cameraConn"), hrTs.plusSeconds(60),
                        "{\"samplingTime\":\"" + hrTs.plusSeconds(60) + "\",\"isConnected\":false}");
                addRow(rowsByMonth, laneDs.get("lane-15").get("cameraConn"), hrTs.plusSeconds(240),
                        "{\"samplingTime\":\"" + hrTs.plusSeconds(240) + "\",\"isConnected\":true}");
            }

            // 7. Lane19: Ghost occupancies (<1s) + missing speed (0 kph) + >100 kph speed artifacts -> DIAG-OCC-SPEED-ANOMALY
            if (inLast24h && hourOfDay >= 8 && hourOfDay <= 15) {
                for (int g = 0; g < 4; g++) {
                    Instant gStart = hrTs.plusSeconds(30L * (g + 1));
                    Instant gEnd = gStart.plusMillis(400L); // 0.4s ghost occupancy!
                    addRow(rowsByMonth, laneDs.get("lane-19").get("occupancy"), gEnd,
                            occupancyJson(gStart, gEnd, 118.0, 1.0, false, false, g + 1));
                    addRow(rowsByMonth, laneDs.get("lane-19").get("speed"), gEnd,
                            "{\"samplingTime\":\"" + gEnd + "\",\"speedKPH\":0.0,\"speedMPH\":0.0}");
                }
                // Also inject bogus 145 kph photo-beam window artifact + valid 9 kph vehicle
                addRow(rowsByMonth, laneDs.get("lane-19").get("speed"), hrTs.plusSeconds(500),
                        "{\"samplingTime\":\"" + hrTs.plusSeconds(500) + "\",\"speedKPH\":145.0,\"speedMPH\":90.1}");
                addRow(rowsByMonth, laneDs.get("lane-19").get("speed"), hrTs.plusSeconds(520),
                        "{\"samplingTime\":\"" + hrTs.plusSeconds(520) + "\",\"speedKPH\":9.0,\"speedMPH\":5.6}");
            }
        }

        // 8. Lane19: Single-lane tamper chatter (7 short 8s flickers in last 24h) -> DIAG-TAMPER-FLAP
        Instant chatterBase = now.minusSeconds(6L * 3600L);
        for (int c = 0; c < 7; c++) {
            Instant onTs = chatterBase.plusSeconds(c * 120L);
            Instant offTs = onTs.plusSeconds(8L);
            addRow(rowsByMonth, laneDs.get("lane-19").get("tamper"), onTs,
                    "{\"samplingTime\":\"" + onTs + "\",\"tamperStatus\":true}");
            addRow(rowsByMonth, laneDs.get("lane-19").get("tamper"), offTs,
                    "{\"samplingTime\":\"" + offTs + "\",\"tamperStatus\":false}");
        }

        // 9. Correlated >=3-lane isConnected:false dropout within <=3s on Lane01, Lane02, Lane03 -> DIAG-NET-CORRELATED-DROP
        Instant netDropTs = now.minusSeconds(10L * 3600L);
        for (int idx = 0; idx < 3; idx++) {
            String peer = "lane-0" + (idx + 1);
            Instant pre = netDropTs.minusSeconds(60);
            Instant drop = netDropTs.plusMillis(idx * 500L); // within 1.0s <= 3.0s!
            Instant back = drop.plusSeconds(90);
            addRow(rowsByMonth, laneDs.get(peer).get("connectionStatus"), pre,
                    "{\"samplingTime\":\"" + pre + "\",\"isConnected\":true}");
            addRow(rowsByMonth, laneDs.get(peer).get("connectionStatus"), drop,
                    "{\"samplingTime\":\"" + drop + "\",\"isConnected\":false}");
            addRow(rowsByMonth, laneDs.get(peer).get("connectionStatus"), back,
                    "{\"samplingTime\":\"" + back + "\",\"isConnected\":true}");
        }

        // 10. Simultaneous tamper on Lane30 + Lane31 within <=30s + sustained >=1h -> battery depletion comm loss 6h later -> DIAG-POWER-LOSS-TAMPER
        Instant powerOutTs = now.minusSeconds(18L * 3600L);
        for (int idx = 0; idx < 2; idx++) {
            String slug = (idx == 0) ? "lane-30" : "lane-31";
            Instant tOn = powerOutTs.plusSeconds(idx * 5L);
            Instant commLoss = tOn.plusSeconds(6L * 3600L); // 6h later -> battery depleted!
            addRow(rowsByMonth, laneDs.get(slug).get("connectionStatus"), tOn.minusSeconds(60),
                    "{\"samplingTime\":\"" + tOn.minusSeconds(60) + "\",\"isConnected\":true}");
            addRow(rowsByMonth, laneDs.get(slug).get("tamper"), tOn,
                    "{\"samplingTime\":\"" + tOn + "\",\"tamperStatus\":true}");
            addRow(rowsByMonth, laneDs.get(slug).get("connectionStatus"), commLoss,
                    "{\"samplingTime\":\"" + commLoss + "\",\"isConnected\":false}");
        }

        // 11. Lane14: Setup detector mask reduction (1111 -> 1110) + mid-day GX counter reset -> DIAG-CONFIG-OR-REBOOT
        Instant setupT1 = now.minusSeconds(36L * 3600L);
        Instant setupT2 = now.minusSeconds(12L * 3600L);
        addRow(rowsByMonth, laneDs.get("lane-14").get("setupGamma"), setupT1,
                "{\"samplingTime\":\"" + setupT1 + "\",\"highBackgroundFault\":2500,\"lowBackgroundFault\":40,\"occupancyHoldin\":10,\"nSigma\":7.0,"
                        + "\"detectorsOnLine\":\"1111\",\"masterLowerLevelDiscriminator\":0.05,\"masterUpperLevelDiscriminator\":2.5,"
                        + "\"slaveLevelLowerDiscriminator\":0.05,\"slaveLevelUpperDiscriminator\":2.5,\"backgroundTime\":20,\"backgroundSigma\":3.0}");
        addRow(rowsByMonth, laneDs.get("lane-14").get("setupGamma"), setupT2,
                "{\"samplingTime\":\"" + setupT2 + "\",\"highBackgroundFault\":2500,\"lowBackgroundFault\":40,\"occupancyHoldin\":10,\"nSigma\":7.0,"
                        + "\"detectorsOnLine\":\"1110\",\"masterLowerLevelDiscriminator\":0.05,\"masterUpperLevelDiscriminator\":2.5,"
                        + "\"slaveLevelLowerDiscriminator\":0.05,\"slaveLevelUpperDiscriminator\":2.5,\"backgroundTime\":20,\"backgroundSigma\":3.0}");
        Instant gxDay = Instant.parse("2026-12-03T10:00:00Z");
        addRow(rowsByMonth, laneDs.get("lane-14").get("dailyFile"), gxDay,
                "{\"samplingTime\":\"" + gxDay + "\",\"rapiscanMessage\":\"GX,42,0,0\"}");
        addRow(rowsByMonth, laneDs.get("lane-14").get("dailyFile"), gxDay.plusSeconds(600),
                "{\"samplingTime\":\"" + gxDay.plusSeconds(600) + "\",\"rapiscanMessage\":\"GX,1,0,0\"}");

        // 12. Mobile RS-350 battery runtime decay (600m -> 290m) & stabilization drift (90s -> 380s + lock losses) -> DIAG-MOBILE-STAB-BATT
        Instant mobEarly = Instant.parse("2026-11-15T10:00:00Z");
        for (int d = 0; d < 5; d++) {
            Instant t = mobEarly.plusSeconds(d * 86_400L);
            addRow(rowsByMonth, mobStatusDs, t,
                    String.format(Locale.US,
                            "{\"samplingTime\":\"%s\",\"batteryCharge\":95.0,\"estimatedFullRuntimeMin\":600.0,\"coldStartStabSec\":90.0,\"stabilizationLockLost\":false,\"k40PeakDriftPct\":0.3,\"energyResolutionFwhmPct\":7.2,\"firmwareVersion\":\"4.2.1\"}",
                            t));
        }
        Instant mobLate = Instant.parse("2026-12-02T10:00:00Z");
        for (int h = 0; h < 6; h++) {
            Instant t = mobLate.plusSeconds(h * 3600L);
            addRow(rowsByMonth, mobStatusDs, t,
                    String.format(Locale.US,
                            "{\"samplingTime\":\"%s\",\"batteryCharge\":42.0,\"estimatedFullRuntimeMin\":290.0,\"coldStartStabSec\":385.0,\"stabilizationLockLost\":true,\"k40PeakDriftPct\":2.8,\"energyResolutionFwhmPct\":9.4,\"firmwareVersion\":\"4.2.1\"}",
                            t));
        }

        // Write real DuckDB Parquet V2 files for each month!
        Path parquetRoot = tempFolder.newFolder("parquet-archive").toPath();
        Map<String, List<ParquetFileRef>> filesByMonth = writeParquetFilesByMonth(parquetRoot, rowsByMonth);

        // Create manager + seed a richer LIVE hour on 2026-12 (must NOT be clobbered by backfill!)
        Path stateDir = tempFolder.newFolder("health-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent");
        SubsystemDiagnosticsConfig diagCfg = new SubsystemDiagnosticsConfig();
        diagCfg.backfillEnabled = true;
        diagCfg.backfillMaxMonths = 120;
        diagCfg.backfillInitialDelaySeconds = 0;
        diagCfg.backfillInterBatchPauseMs = 0;

        ArchiveSource source = new DirectoryParquetArchiveSource(streams, filesByMonth);
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null,
                new OSCARServiceConfig(),
                diagCfg,
                stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                source
        );

        // Pre-seed a richer live bucket for Lane01 at 2026-12-03T17:00:00Z (3600 live samples, mean 777.7)
        long liveProtectedHour = Instant.parse("2026-12-03T17:00:00Z").getEpochSecond();
        LaneHourRollup liveBucket = new LaneHourRollup();
        liveBucket.bucketHourEpochSec = liveProtectedHour;
        liveBucket.bucketHourUtc = SubsystemHealthModels.hourIso(liveProtectedHour);
        liveBucket.laneUid = "urn:osh:system:lane:lane-01";
        liveBucket.laneLabel = "LANE-01";
        liveBucket.equipmentFamily = "RAPISCAN_RPM";
        liveBucket.gammaSampleCount = 3600L;
        liveBucket.gammaBgMean = 777.7;
        liveBucket.gammaBgP50 = 777.7;
        liveBucket.gammaBgP95 = 790.0;
        liveBucket.gammaFanoRatio = 1.02;
        mgr.ingestLaneHourRollup(liveBucket);
        mgr.getStore().flushDirtyRollups();

        // Execute newest-first backfill end-to-end!
        BackfillStatus result = mgr.getBackfillWorker().runPassSynchronously(false);

        // 1. Assert newest-first execution order & completion metrics
        assertEquals(BackfillState.COMPLETED.name(), result.state);
        assertTrue(result.enabled);
        assertTrue(result.newestFirst);
        assertEquals("2026-12", result.newestArchiveMonth);
        assertEquals("2026-10", result.oldestArchiveMonth);
        assertEquals(3, result.monthsTotal);
        assertEquals(3, result.monthsCompleted);
        assertEquals(100.0, result.percentComplete, 0.01);
        assertNull(result.currentMonth);
        assertNotNull(result.startedAt);
        assertNotNull(result.updatedAt);
        assertNotNull(result.completedAt);
        assertNull(result.lastError);
        assertTrue("Expected observationsScanned > 0", result.observationsScanned > 1000L);
        assertTrue("Expected rollupsWritten > 0", result.rollupsWritten > 50L);
        assertEquals(List.of("2026-12", "2026-11", "2026-10"),
                mgr.getBackfillWorker().getProcessedMonthOrderSnapshot());
        assertTrue("Checkpoint file must exist", Files.isRegularFile(mgr.getStore().backfillStateFile()));

        // 2. Assert live-hour preservation (existing richer live bucket NOT overwritten!)
        List<LaneHourRollup> lane01LiveCheck = mgr.getStore().queryLaneRollups(
                liveProtectedHour, liveProtectedHour, "urn:osh:system:lane:lane-01").get("urn:osh:system:lane:lane-01");
        assertNotNull(lane01LiveCheck);
        assertEquals(1, lane01LiveCheck.size());
        assertEquals(3600L, lane01LiveCheck.get(0).gammaSampleCount);
        assertEquals(777.7, lane01LiveCheck.get(0).gammaBgMean, 0.01);

        // Also assert Lane19 excluded >100 kph speed artifacts and preserved modal speed 9 kph
        List<LaneHourRollup> lane19Series = mgr.getStore().queryLaneRollups(
                now.getEpochSecond() - 86_400L, now.getEpochSecond(), "urn:osh:system:lane:lane-19")
                .get("urn:osh:system:lane:lane-19");
        assertNotNull(lane19Series);
        int totalArtifacts = lane19Series.stream().mapToInt(r -> r.speedArtifactGt100Count).sum();
        assertTrue("Expected >100 kph speed artifacts counted separately", totalArtifacts >= 6);
        assertTrue("Expected speedModeKph == 9.0 (excluding 145 kph artifacts)",
                lane19Series.stream().anyMatch(r -> r.speedModeKph != null && Math.abs(r.speedModeKph - 9.0) < 0.01));

        // 3. Assert ALL expected DTCs fired straight from backfilled Parquet rollups!
        var eval = mgr.evaluateNow();
        Set<String> firedCodes = eval.indicators().stream()
                .filter(ind -> IndicatorState.ACTIVE.name().equals(ind.state))
                .map(ind -> ind.dtcCode)
                .collect(Collectors.toSet());

        assertTrue("Expected DIAG-GAMMA-DIURNAL in " + firedCodes, firedCodes.contains(DtcCode.DIAG_GAMMA_DIURNAL.code()));
        assertTrue("Expected DIAG-GAMMA-HV-SHORT in " + firedCodes, firedCodes.contains(DtcCode.DIAG_GAMMA_HV_SHORT.code()));
        assertTrue("Expected DIAG-NEUTRON-CORONA in " + firedCodes, firedCodes.contains(DtcCode.DIAG_NEUTRON_CORONA.code()));
        assertTrue("Expected DIAG-GAMMA-HIGH-REPEAT in " + firedCodes, firedCodes.contains(DtcCode.DIAG_GAMMA_HIGH_REPEAT.code()));
        assertTrue("Expected DIAG-GAMMA-SUPPRESSION in " + firedCodes, firedCodes.contains(DtcCode.DIAG_GAMMA_SUPPRESSION.code()));
        assertTrue("Expected DIAG-TAMPER-FLAP in " + firedCodes, firedCodes.contains(DtcCode.DIAG_TAMPER_FLAP.code()));
        assertTrue("Expected DIAG-OCC-SPEED-ANOMALY in " + firedCodes, firedCodes.contains(DtcCode.DIAG_OCC_SPEED_ANOMALY.code()));
        assertTrue("Expected DIAG-NET-CORRELATED-DROP in " + firedCodes, firedCodes.contains(DtcCode.DIAG_NET_CORRELATED_DROP.code()));
        assertTrue("Expected DIAG-POWER-LOSS-TAMPER in " + firedCodes, firedCodes.contains(DtcCode.DIAG_POWER_LOSS_TAMPER.code()));
        assertTrue("Expected DIAG-CAM-OPTICS-OCR in " + firedCodes, firedCodes.contains(DtcCode.DIAG_CAM_OPTICS_OCR.code()));
        assertTrue("Expected DIAG-WEATHER-RAINFALL in " + firedCodes, firedCodes.contains(DtcCode.DIAG_WEATHER_RAINFALL.code()));
        assertTrue("Expected DIAG-MOBILE-STAB-BATT in " + firedCodes, firedCodes.contains(DtcCode.DIAG_MOBILE_STAB_BATT.code()));
        assertTrue("Expected DIAG-CONFIG-OR-REBOOT in " + firedCodes, firedCodes.contains(DtcCode.DIAG_CONFIG_OR_REBOOT.code()));
        assertNotNull("Expected activeWeatherNotice for recent rainstorm", eval.activeWeatherNotice());

        // Verify zero false DIAG-GAMMA-HV-SHORT on healthy sub-Poisson peers (lane-01..04) & diurnal lane-07
        for (String healthySlug : List.of("lane-01", "lane-02", "lane-03", "lane-04", "lane-07")) {
            String healthyUid = "urn:osh:system:lane:" + healthySlug;
            boolean falseHv = eval.indicators().stream()
                    .anyMatch(i -> DtcCode.DIAG_GAMMA_HV_SHORT.code().equals(i.dtcCode) && healthyUid.equals(i.targetUid));
            assertFalse("Healthy/diurnal " + healthySlug + " must NOT false-fire DIAG-GAMMA-HV-SHORT", falseHv);
        }
        assertTrue("Faulted lane-08 must fire DIAG-GAMMA-HV-SHORT",
                eval.indicators().stream().anyMatch(i -> DtcCode.DIAG_GAMMA_HV_SHORT.code().equals(i.dtcCode)
                        && "urn:osh:system:lane:lane-08".equals(i.targetUid)));

        // 4. Assert resumable checkpoint idempotency on restart (second run skips all 3 completed months!)
        SubsystemHealthManager restarted = new SubsystemHealthManager(
                null,
                new OSCARServiceConfig(),
                diagCfg,
                stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                source
        );
        long prevScanned = restarted.getBackfillStatus().observationsScanned;
        BackfillStatus secondRun = restarted.getBackfillWorker().runPassSynchronously(false);
        assertEquals(BackfillState.COMPLETED.name(), secondRun.state);
        assertEquals(3, secondRun.monthsCompleted);
        assertEquals(3, secondRun.monthsTotal);
        assertEquals(prevScanned, secondRun.observationsScanned);
        assertTrue("Second run must skip already-completed months",
                restarted.getBackfillWorker().getProcessedMonthOrderSnapshot().isEmpty());

        // 5. Assert rebuild preserves annotations.v1.json AND existing operator acknowledgements/snoozes!
        DiagnosticIndicator diurnalInd = eval.indicators().stream()
                .filter(i -> DtcCode.DIAG_GAMMA_DIURNAL.code().equals(i.dtcCode))
                .findFirst().orElseThrow();
        mgr.acknowledgeIndicator(diurnalInd.indicatorId, AckAction.SNOOZE_7D,
                "Scheduled PMT calibration", "operator", true, ServiceCategory.CALIBRATION);
        assertEquals(1, mgr.getStore().listAnnotations().size());

        BackfillStatus rebuilt = mgr.getBackfillWorker().runPassSynchronously(true);
        assertEquals(BackfillState.COMPLETED.name(), rebuilt.state);
        assertEquals(List.of("2026-12", "2026-11", "2026-10"),
                mgr.getBackfillWorker().getProcessedMonthOrderSnapshot());
        assertEquals("annotations.v1.json must survive rebuild untouched",
                1, mgr.getStore().listAnnotations().size());
        DiagnosticIndicator afterRebuildDiurnal = mgr.getStore().snapshotIndicatorsByKey().get(diurnalInd.key());
        assertNotNull(afterRebuildDiurnal);
        assertEquals("Snoozed indicator ack must survive rebuild untouched",
                IndicatorState.SNOOZED.name(), afterRebuildDiurnal.state);
        // Live bucket STILL preserved after rebuild!
        List<LaneHourRollup> afterRebuildLive = mgr.getStore().queryLaneRollups(
                liveProtectedHour, liveProtectedHour, "urn:osh:system:lane:lane-01").get("urn:osh:system:lane:lane-01");
        assertEquals(3600L, afterRebuildLive.get(0).gammaSampleCount);
        assertEquals(777.7, afterRebuildLive.get(0).gammaBgMean, 0.01);
    }

    @Test
    public void backfillEndpointEnforcesAdminRbacValidationAndPayloadContract() throws Exception {
        Instant now = Instant.parse("2026-12-03T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("rbac-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent");

        // Build a minimal 1-month Parquet archive
        Map<Long, StreamDescriptor> streams = Map.of(
                1L, new StreamDescriptor(1L, "gammaCounts", TargetType.LANE_RPM,
                        "urn:osh:system:lane:lane-01", "LANE-01", "RAPISCAN_RPM", "Rapiscan", "", "unknown")
        );
        Map<String, List<RawObsRow>> rows = new LinkedHashMap<>();
        rows.put("2026-12", List.of(
                new RawObsRow(1L, Instant.parse("2026-12-03T15:00:00Z"),
                        gammaJson(Instant.parse("2026-12-03T15:00:00Z"), "Background", 120, 30, 30, 30, 30))
        ));
        Path pqRoot = tempFolder.newFolder("rbac-pq").toPath();
        ArchiveSource source = new DirectoryParquetArchiveSource(streams, writeParquetFilesByMonth(pqRoot, rows));

        SubsystemDiagnosticsConfig diagCfg = new SubsystemDiagnosticsConfig();
        diagCfg.backfillInitialDelaySeconds = 0;
        diagCfg.backfillInterBatchPauseMs = 0;

        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), diagCfg, stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                source
        );
        ISensorHub hub = stubHub(Map.of(
                "admin", List.of("admin"),
                "operator", List.of("operator"),
                "viewer", List.of("viewer"),
                "svc-fed-hq", List.of("viewer")
        ));
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                mgr,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class)
        );

        try {
            // 1. GET /subsystems includes full locked "backfill" object with zero DuckDB opens
            ResponseCapture subResp = new ResponseCapture();
            servlet.service(stubRequest("GET", "/subsystems", "viewer", Map.of(), null), subResp.proxy());
            assertEquals(200, subResp.status);
            JsonObject subJson = JsonParser.parseString(subResp.bodyUtf8()).getAsJsonObject();
            assertTrue("GET /subsystems must include backfill field", subJson.has("backfill"));
            JsonObject bf = subJson.getAsJsonObject("backfill");
            for (String key : List.of("state", "enabled", "newestFirst", "currentMonth",
                    "oldestArchiveMonth", "newestArchiveMonth", "monthsCompleted", "monthsTotal",
                    "percentComplete", "observationsScanned", "rollupsWritten", "startedAt",
                    "updatedAt", "completedAt", "lastError")) {
                assertTrue("Missing locked backfill field: " + key, bf.has(key));
            }
            assertEquals(BackfillState.IDLE.name(), bf.get("state").getAsString());

            // 2. Unauthenticated POST /backfill -> 401
            ResponseCapture unauth = new ResponseCapture();
            servlet.service(stubRequest("POST", "/backfill", null, Map.of(), "{\"action\":\"start\"}"), unauth.proxy());
            assertEquals(401, unauth.status);

            // 3. Viewer / Operator / Federation -> 403 Forbidden
            for (String nonAdmin : List.of("viewer", "operator", "svc-fed-hq")) {
                ResponseCapture denied = new ResponseCapture();
                servlet.service(stubRequest("POST", "/backfill", nonAdmin, Map.of(), "{\"action\":\"start\"}"), denied.proxy());
                assertEquals("Non-admin " + nonAdmin + " must be rejected with 403", 403, denied.status);
            }

            // 4. Admin invalid action -> 400 Bad Request
            ResponseCapture badAct = new ResponseCapture();
            servlet.service(stubRequest("POST", "/backfill", "admin", Map.of(), "{\"action\":\"wipe\"}"), badAct.proxy());
            assertEquals(400, badAct.status);

            // 5. Oversize body (>64 KiB) -> 413 Payload Too Large
            ResponseCapture tooBig = new ResponseCapture();
            String big = "{\"action\":\"" + "x".repeat(OscarServletSecurity.DEFAULT_MAX_JSON_BODY_BYTES + 256) + "\"}";
            servlet.service(stubRequest("POST", "/backfill", "admin", Map.of(), big), tooBig.proxy());
            assertEquals(OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, tooBig.status);

            // 6. Admin pause -> 200 PAUSED with security headers
            ResponseCapture pauseResp = new ResponseCapture();
            servlet.service(stubRequest("POST", "/backfill", "admin", Map.of(), "{\"action\":\"pause\"}"), pauseResp.proxy());
            assertEquals(200, pauseResp.status);
            assertEquals("no-store", pauseResp.headers.get("Cache-Control"));
            assertEquals("nosniff", pauseResp.headers.get("X-Content-Type-Options"));
            JsonObject pauseJson = JsonParser.parseString(pauseResp.bodyUtf8()).getAsJsonObject();
            assertEquals(BackfillState.PAUSED.name(), pauseJson.get("state").getAsString());

            // 7. Admin resume -> 200 RUNNING -> completes asynchronously on background daemon thread!
            ResponseCapture resumeResp = new ResponseCapture();
            servlet.service(stubRequest("POST", "/backfill", "admin", Map.of(), "{\"action\":\"resume\"}"), resumeResp.proxy());
            assertEquals(200, resumeResp.status);
            assertTrue("Async backfill should finish within 10s",
                    mgr.getBackfillWorker().awaitNotRunning(10_000L));
            BackfillStatus done = mgr.getBackfillStatus();
            assertEquals(BackfillState.COMPLETED.name(), done.state);
            assertEquals(1, done.monthsCompleted);
            assertEquals(1, done.monthsTotal);
            assertEquals(100.0, done.percentComplete, 0.01);
        } finally {
            mgr.requestStop();
            mgr.awaitStop(2, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    @Test
    public void emptyOrH2ArchiveDegradesCleanlyToCompletedWithZeroErrors() throws Exception {
        Instant now = Instant.parse("2026-12-03T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("empty-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent");

        // Null hub (H2 / empty site / unit-test mode -> default ArchiveSource.isAvailable() == false)
        SubsystemDiagnosticsConfig diagCfg = new SubsystemDiagnosticsConfig();
        diagCfg.backfillInitialDelaySeconds = 0;
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), diagCfg, stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class)
        );

        BackfillStatus st = mgr.getBackfillWorker().runPassSynchronously(false);
        assertEquals(BackfillState.COMPLETED.name(), st.state);
        assertEquals(0, st.monthsTotal);
        assertEquals(0, st.monthsCompleted);
        assertEquals(100.0, st.percentComplete, 0.01);
        assertNull(st.lastError);
        assertNotNull(st.completedAt);
    }

    @Test
    public void boundedBatchesCapAt64FilesAndRejectSymlinks() throws Exception {
        Path dir = tempFolder.newFolder("batch-cap").toPath();
        LocalDate day = LocalDate.of(2026, 12, 1);
        List<ParquetFileRef> refs = new ArrayList<>();
        for (int i = 0; i < 135; i++) {
            Path f = dir.resolve(String.format(Locale.US, "part-%03d.parquet", i));
            Files.writeString(f, "stub", StandardCharsets.UTF_8);
            Instant ws = day.atStartOfDay().toInstant(ZoneOffset.UTC).plusSeconds(i * 60L);
            refs.add(new ParquetFileRef(f, "RAW_TELEMETRY", day, ws, ws.plusSeconds(60)));
        }
        Path symlinkPath = dir.resolve("evil-link.parquet");
        try {
            Files.createSymbolicLink(symlinkPath, refs.get(0).path());
            refs.add(new ParquetFileRef(symlinkPath, "RAW_TELEMETRY", day,
                    day.atStartOfDay().toInstant(ZoneOffset.UTC),
                    day.atStartOfDay().toInstant(ZoneOffset.UTC).plusSeconds(60)));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Skip symlink assertion on filesystems that disallow symlinks
        }

        List<List<Path>> batches = SubsystemHealthBackfillWorker.buildBoundedBatches(refs);
        assertEquals(3, batches.size());
        assertEquals(64, batches.get(0).size());
        assertEquals(64, batches.get(1).size());
        assertEquals(7, batches.get(2).size());
        for (List<Path> b : batches) {
            assertTrue(b.size() <= SubsystemHealthBackfillWorker.MAX_FILES_PER_BATCH);
            assertFalse("Symlink must never enter a DuckDB batch", b.contains(symlinkPath));
        }
    }

    @Test
    public void maxMonthsCapProcessesNewestMonthsOnly() throws Exception {
        Instant now = Instant.parse("2026-12-03T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path pqRoot = tempFolder.newFolder("cap-pq").toPath();
        Path stateDir = tempFolder.newFolder("cap-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent-cap");

        Map<Long, StreamDescriptor> streams = Map.of(
                1001L, new StreamDescriptor(1001L, "gammaCounts", TargetType.LANE_RPM,
                        "urn:osh:lane:cap-1", "Cap Lane", "RAPISCAN_RPM", "Rapiscan", "Main", "1.0")
        );
        Map<String, List<RawObsRow>> rowsByMonth = new LinkedHashMap<>();
        addRow(rowsByMonth, 1001L, Instant.parse("2026-09-15T10:00:00Z"), gammaJson(Instant.parse("2026-09-15T10:00:00Z"), "Background", 120, 30, 30, 30, 30));
        addRow(rowsByMonth, 1001L, Instant.parse("2026-10-15T10:00:00Z"), gammaJson(Instant.parse("2026-10-15T10:00:00Z"), "Background", 120, 30, 30, 30, 30));
        addRow(rowsByMonth, 1001L, Instant.parse("2026-11-15T10:00:00Z"), gammaJson(Instant.parse("2026-11-15T10:00:00Z"), "Background", 120, 30, 30, 30, 30));
        addRow(rowsByMonth, 1001L, Instant.parse("2026-12-02T10:00:00Z"), gammaJson(Instant.parse("2026-12-02T10:00:00Z"), "Background", 120, 30, 30, 30, 30));
        Map<String, List<ParquetFileRef>> files = writeParquetFilesByMonth(pqRoot, rowsByMonth);

        SubsystemDiagnosticsConfig diagCfg = new SubsystemDiagnosticsConfig();
        diagCfg.backfillMaxMonths = 2;
        diagCfg.backfillInitialDelaySeconds = 0;
        diagCfg.backfillInterBatchPauseMs = 0;

        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), diagCfg, stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                new DirectoryParquetArchiveSource(streams, files)
        );

        BackfillStatus done = mgr.getBackfillWorker().runPassSynchronously(false);
        assertEquals(BackfillState.COMPLETED.name(), done.state);
        assertEquals(2, done.monthsTotal);
        assertEquals(2, done.monthsCompleted);
        assertEquals("2026-12", done.newestArchiveMonth);
        assertEquals("2026-11", done.oldestArchiveMonth);
        assertEquals(List.of("2026-12", "2026-11"), mgr.getBackfillWorker().getProcessedMonthOrderSnapshot());
    }

    @Test
    public void pauseMidRunPersistsCheckpointAndResumeCompletesRemainingMonths() throws Exception {
        Instant now = Instant.parse("2026-12-03T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path pqRoot = tempFolder.newFolder("pause-pq").toPath();
        Path stateDir = tempFolder.newFolder("pause-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent-pause");

        Map<Long, StreamDescriptor> streams = Map.of(
                2001L, new StreamDescriptor(2001L, "gammaCounts", TargetType.LANE_RPM,
                        "urn:osh:lane:pause-1", "Pause Lane", "RAPISCAN_RPM", "Rapiscan", "Main", "1.0")
        );
        Map<String, List<RawObsRow>> rowsByMonth = new LinkedHashMap<>();
        addRow(rowsByMonth, 2001L, Instant.parse("2026-10-10T10:00:00Z"), gammaJson(Instant.parse("2026-10-10T10:00:00Z"), "Background", 115, 28, 29, 29, 29));
        addRow(rowsByMonth, 2001L, Instant.parse("2026-11-10T10:00:00Z"), gammaJson(Instant.parse("2026-11-10T10:00:00Z"), "Background", 118, 29, 30, 30, 29));
        addRow(rowsByMonth, 2001L, Instant.parse("2026-12-02T10:00:00Z"), gammaJson(Instant.parse("2026-12-02T10:00:00Z"), "Background", 120, 30, 30, 30, 30));
        DirectoryParquetArchiveSource baseSource = new DirectoryParquetArchiveSource(
                streams, writeParquetFilesByMonth(pqRoot, rowsByMonth));

        List<String> listCalls = Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.atomic.AtomicReference<SubsystemHealthManager> mgrRef = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean pausedOnce = new java.util.concurrent.atomic.AtomicBoolean(false);

        SubsystemHealthBackfillWorker.ArchiveSource pausingSource = new SubsystemHealthBackfillWorker.ArchiveSource() {
            @Override public boolean isAvailable() { return baseSource.isAvailable(); }
            @Override public Map<Long, StreamDescriptor> loadStreamDescriptors() { return baseSource.loadStreamDescriptors(); }
            @Override public List<String> discoverArchiveMonthsNewestFirst(int maxMonths) { return baseSource.discoverArchiveMonthsNewestFirst(maxMonths); }
            @Override public List<ParquetFileRef> listParquetFilesForMonth(String monthKey) {
                listCalls.add(monthKey);
                // Pause right as the 2nd month (2026-11) begins so 2026-12 is already checkpointed complete.
                if ("2026-11".equals(monthKey) && pausedOnce.compareAndSet(false, true)) {
                    mgrRef.get().controlBackfill(BackfillAction.PAUSE);
                }
                return baseSource.listParquetFilesForMonth(monthKey);
            }
        };

        SubsystemDiagnosticsConfig diagCfg = new SubsystemDiagnosticsConfig();
        diagCfg.backfillInitialDelaySeconds = 0;
        diagCfg.backfillInterBatchPauseMs = 0;

        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), diagCfg, stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                pausingSource
        );
        mgrRef.set(mgr);

        try {
            BackfillStatus afterPause = mgr.getBackfillWorker().runPassSynchronously(false);
            assertEquals(BackfillState.PAUSED.name(), afterPause.state);
            assertEquals(1, afterPause.monthsCompleted);
            assertEquals(3, afterPause.monthsTotal);
            assertEquals(Set.of("2026-12"), mgr.getBackfillWorker().getCompletedMonthsSnapshot());

            // Checkpoint on disk reflects PAUSED state and 2026-12 completed
            SubsystemHealthStore.PersistedBackfillState diskState = mgr.getStore().loadBackfillState();
            assertNotNull(diskState);
            assertEquals(BackfillState.PAUSED.name(), diskState.status.state);
            assertEquals(Set.of("2026-12"), diskState.completedMonths);

            // Resume asynchronously and verify 2026-12 is NOT re-queried while 2026-11 & 2026-10 complete
            listCalls.clear();
            BackfillStatus resumed = mgr.controlBackfill(BackfillAction.RESUME);
            assertEquals(BackfillState.RUNNING.name(), resumed.state);
            assertTrue("Resumed backfill should finish within 10s",
                    mgr.getBackfillWorker().awaitNotRunning(10_000L));

            BackfillStatus finished = mgr.getBackfillStatus();
            assertEquals(BackfillState.COMPLETED.name(), finished.state);
            assertEquals(3, finished.monthsCompleted);
            assertEquals(3, finished.monthsTotal);
            assertEquals(100.0, finished.percentComplete, 0.01);
            assertFalse("Already-checkpointed 2026-12 must not be re-scanned on resume", listCalls.contains("2026-12"));
            assertEquals(List.of("2026-11", "2026-10"), listCalls);
            assertEquals(List.of("2026-12", "2026-11", "2026-10"),
                    mgr.getBackfillWorker().getProcessedMonthOrderSnapshot());
        } finally {
            mgr.requestStop();
            mgr.awaitStop(2, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    @Test
    public void byteBudgetSplitsHeavyDaysWhilePackingSmallDaysAndColumnPruningSkipsAbsentStreams() throws Exception {
        // 1. Verify byte-budget splitting + cross-day coalescing in chronological order
        Path dir = tempFolder.newFolder("byte-budget").toPath();
        List<ParquetFileRef> refs = new ArrayList<>();
        // Day 1: two 230-byte files -> exceed 256-byte cap so split into 2 batches (and won't fit a 40-byte day-2 file)
        for (int i = 0; i < 2; i++) {
            Path f = dir.resolve("d1-" + i + ".parquet");
            Files.writeString(f, "a".repeat(230), StandardCharsets.UTF_8);
            LocalDate d1 = LocalDate.of(2026, 11, 1);
            Instant ws = d1.atStartOfDay().toInstant(ZoneOffset.UTC).plusSeconds(i * 1800L);
            refs.add(new ParquetFileRef(f, "RAW_TELEMETRY", d1, ws, ws.plusSeconds(1800)));
        }
        // Days 2..5: four tiny 40-byte files across 4 different UTC days -> coalesce into ONE single 160-byte batch!
        for (int d = 2; d <= 5; d++) {
            Path f = dir.resolve("d" + d + ".parquet");
            Files.writeString(f, "b".repeat(40), StandardCharsets.UTF_8);
            LocalDate dt = LocalDate.of(2026, 11, d);
            Instant ws = dt.atStartOfDay().toInstant(ZoneOffset.UTC);
            refs.add(new ParquetFileRef(f, "RAW_TELEMETRY", dt, ws, ws.plusSeconds(1800)));
        }
        List<List<Path>> batches = SubsystemHealthBackfillWorker.buildBoundedBatches(refs, 256L);
        assertEquals("Expected 2 heavy-day batches + 1 coalesced small-days batch", 3, batches.size());
        assertEquals(1, batches.get(0).size());
        assertEquals(1, batches.get(1).size());
        assertEquals(4, batches.get(2).size());

        // 2. Verify single-parse TRY(from_json) + column-pruned SELECT DISTINCT datastream_id skips absent streams cleanly
        Instant now = Instant.parse("2026-12-03T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path pqRoot = tempFolder.newFolder("prune-pq").toPath();
        Path stateDir = tempFolder.newFolder("prune-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent-prune");

        // Register all 11 stream types, but populate ONLY gammaCounts in the Parquet files!
        Map<Long, StreamDescriptor> streams = new LinkedHashMap<>();
        String uid = "urn:osh:system:lane:prune-01";
        long dsId = 5000L;
        long gammaDs = dsId;
        for (String out : List.of("gammaCounts", "gammaThreshold", "neutronCounts", "speed",
                "tamper", "connectionStatus", "setupGamma", "setupNeutron", "dailyFile")) {
            streams.put(dsId++, new StreamDescriptor(dsId - 1, out, TargetType.LANE_RPM,
                    uid, "Prune01", "RAPISCAN_RPM", "Rapiscan", "", "1.0"));
        }
        streams.put(dsId++, new StreamDescriptor(dsId - 1, "occupancy", TargetType.LANE_SYSTEM,
                uid, "Prune01", "RAPISCAN_RPM", "Rapiscan", "", "1.0"));
        streams.put(dsId++, new StreamDescriptor(dsId - 1, "vehicleOcr", TargetType.LANE_SYSTEM,
                uid, "Prune01", "RAPISCAN_RPM", "Rapiscan", "", "1.0"));
        streams.put(dsId++, new StreamDescriptor(dsId - 1, "status", TargetType.MOBILE_DEVICE,
                "urn:osh:mobile:rs350-absent", "RS350-Absent", "MOBILE_RS350", "RS-350", "", "1.0"));

        Map<String, List<RawObsRow>> rowsByMonth = new LinkedHashMap<>();
        Instant base = Instant.parse("2026-12-01T10:00:00Z");
        for (int s = 0; s < 1200; s++) {
            Instant t = base.plusSeconds(s);
            int g = 120 + (s % 5) - 2; // mean 120, var 2.0, zero dips/spikes -> zero Pass-2 excursion queries!
            addRow(rowsByMonth, gammaDs, t, gammaJson(t, "Background", g, 30, 30, 30, g - 90));
        }
        Map<String, List<ParquetFileRef>> files = writeParquetFilesByMonth(pqRoot, rowsByMonth);

        SubsystemDiagnosticsConfig diagCfg = new SubsystemDiagnosticsConfig();
        diagCfg.backfillInitialDelaySeconds = 0;
        diagCfg.backfillInterBatchPauseMs = 0;
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), diagCfg, stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                new DirectoryParquetArchiveSource(streams, files)
        );

        BackfillStatus done = mgr.getBackfillWorker().runPassSynchronously(false);
        assertEquals(BackfillState.COMPLETED.name(), done.state);
        assertEquals(1200L, done.observationsScanned);
        assertEquals(1L, done.rollupsWritten);

        List<LaneHourRollup> rollups = mgr.getStore().queryLaneRollups(
                base.getEpochSecond() - 3600L, base.getEpochSecond() + 3600L, uid).get(uid);
        assertNotNull(rollups);
        assertEquals(1, rollups.size());
        assertEquals(1200L, rollups.get(0).gammaSampleCount);
        assertEquals(120.0, rollups.get(0).gammaBgMean, 0.01);
        assertEquals(120.0, rollups.get(0).gammaBgP50, 1.0);
        assertEquals(0, rollups.get(0).bgSuppressionDipCount);
    }

    @Test
    public void gammaExcursionPassUsesBgP10GatingToSkipGaussianSingleDipAndScanSustainedSuppression() throws Exception {
        Instant now = Instant.parse("2026-12-03T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path missing = tempFolder.getRoot().toPath().resolve("absent-p10");

        // Part A: Healthy 1 Hz lane with 100 samples at 1000 cps + 2 isolated Gaussian dip ticks at 890 cps
        // (min=890 <= 900, but p10=1000 > 900 -> Pass-2 queryGammaExcursions MUST NOT run!)
        Path pqNoise = tempFolder.newFolder("p10-noise-pq").toPath();
        Path stateNoise = tempFolder.newFolder("p10-noise-state").toPath();
        String uidA = "urn:osh:system:lane:p10-noise";
        Map<Long, StreamDescriptor> streamsA = Map.of(
                6001L, new StreamDescriptor(6001L, "gammaCounts", TargetType.LANE_RPM,
                        uidA, "P10Noise", "RAPISCAN_RPM", "Rapiscan", "", "1.0")
        );
        Map<String, List<RawObsRow>> rowsA = new LinkedHashMap<>();
        Instant hrA = Instant.parse("2026-12-02T10:00:00Z");
        for (int s = 0; s < 100; s++) {
            Instant t = hrA.plusSeconds(s);
            int g = (s == 10 || s == 50) ? 890 : 1000;
            addRow(rowsA, 6001L, t, gammaJson(t, "Background", g, g / 4, g / 4, g / 4, g - 3 * (g / 4)));
        }
        SubsystemDiagnosticsConfig cfgA = new SubsystemDiagnosticsConfig();
        cfgA.backfillInitialDelaySeconds = 0;
        cfgA.backfillInterBatchPauseMs = 0;
        SubsystemHealthManager mgrA = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), cfgA, stateNoise,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                new DirectoryParquetArchiveSource(streamsA, writeParquetFilesByMonth(pqNoise, rowsA))
        );
        assertEquals(BackfillState.COMPLETED.name(), mgrA.getBackfillWorker().runPassSynchronously(false).state);
        assertEquals("Isolated dip with p10 > 0.90*p50 must NOT trigger Pass-2 queryGammaExcursions",
                0L, mgrA.getBackfillWorker().getGammaExcursionPassCount());

        // Part B: Genuine suppressed hour (80 samples at 1000 cps + 20 suppressed samples at 850 cps -> p10=850 <= 900)
        // Pass-2 queryGammaExcursions MUST execute and record exact 20 dips!
        Path pqDip = tempFolder.newFolder("p10-dip-pq").toPath();
        Path stateDip = tempFolder.newFolder("p10-dip-state").toPath();
        String uidB = "urn:osh:system:lane:p10-dip";
        Map<Long, StreamDescriptor> streamsB = Map.of(
                6002L, new StreamDescriptor(6002L, "gammaCounts", TargetType.LANE_RPM,
                        uidB, "P10Dip", "RAPISCAN_RPM", "Rapiscan", "", "1.0")
        );
        Map<String, List<RawObsRow>> rowsB = new LinkedHashMap<>();
        for (int s = 0; s < 100; s++) {
            Instant t = hrA.plusSeconds(s);
            int g = (s < 20) ? 850 : 1000;
            addRow(rowsB, 6002L, t, gammaJson(t, "Background", g, g / 4, g / 4, g / 4, g - 3 * (g / 4)));
        }
        SubsystemHealthManager mgrB = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), cfgA, stateDip,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                new DirectoryParquetArchiveSource(streamsB, writeParquetFilesByMonth(pqDip, rowsB))
        );
        assertEquals(BackfillState.COMPLETED.name(), mgrB.getBackfillWorker().runPassSynchronously(false).state);
        assertEquals("Sustained suppression hour (p10 <= 0.90*p50) must trigger Pass-2 queryGammaExcursions",
                1L, mgrB.getBackfillWorker().getGammaExcursionPassCount());
        List<LaneHourRollup> rollupsB = mgrB.getStore().queryLaneRollups(
                hrA.getEpochSecond() - 3600L, hrA.getEpochSecond() + 3600L, uidB).get(uidB);
        assertNotNull(rollupsB);
        assertEquals(1, rollupsB.size());
        assertEquals(20, rollupsB.get(0).bgSuppressionDipCount);
    }

    @Test
    public void historicalMonthsOlderThan90DaysSkipShortWindowSecondPassesWhilePreservingMultiYearStats() throws Exception {
        // Clock is 2026-12-03 -> archive month 2026-06 ended > 150 days ago (> 90 days)
        Instant now = Instant.parse("2026-12-03T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path pqRoot = tempFolder.newFolder("old-month-pq").toPath();
        Path stateDir = tempFolder.newFolder("old-month-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent-old");

        String uid = "urn:osh:system:lane:hist-01";
        Map<Long, StreamDescriptor> streams = new LinkedHashMap<>();
        streams.put(7001L, new StreamDescriptor(7001L, "gammaCounts", TargetType.LANE_RPM,
                uid, "Hist01", "RAPISCAN_RPM", "Rapiscan", "", "1.0"));
        streams.put(7002L, new StreamDescriptor(7002L, "neutronCounts", TargetType.LANE_RPM,
                uid, "Hist01", "RAPISCAN_RPM", "Rapiscan", "", "1.0"));
        streams.put(7003L, new StreamDescriptor(7003L, "occupancy", TargetType.LANE_SYSTEM,
                uid, "Hist01", "RAPISCAN_RPM", "Rapiscan", "", "1.0"));
        streams.put(7004L, new StreamDescriptor(7004L, "vehicleOcr", TargetType.LANE_SYSTEM,
                uid, "Hist01", "RAPISCAN_RPM", "Rapiscan", "", "1.0"));

        Map<String, List<RawObsRow>> rowsByMonth = new LinkedHashMap<>();
        Instant oldHr = Instant.parse("2026-06-15T10:00:00Z");
        // Include sustained suppression dips, Gamma High faults, AND master-only neutron alarms
        // that would trigger Pass-2 queries on recent months — all must be skipped for >90d historical months!
        for (int s = 0; s < 40; s++) {
            Instant t = oldHr.plusSeconds(s * 10L);
            if (s == 1) {
                addRow(rowsByMonth, 7001L, t, gammaJson(t, "Fault - Gamma High", 600, 150, 150, 150, 150));
            } else if (s < 12) {
                addRow(rowsByMonth, 7001L, t, gammaJson(t, "Background", 800, 200, 200, 200, 200));
            } else {
                addRow(rowsByMonth, 7001L, t, gammaJson(t, "Background", 1000, 250, 250, 250, 250));
            }
            if (s == 5) {
                addRow(rowsByMonth, 7002L, t, neutronJson(t, "Alarm", 12, 6, 6, 0, 0));
            } else {
                addRow(rowsByMonth, 7002L, t, neutronJson(t, "Background", 2, 1, 0, 1, 0));
            }
        }
        addRow(rowsByMonth, 7003L, oldHr.plusSeconds(52),
                occupancyJson(oldHr.plusSeconds(45), oldHr.plusSeconds(52), 1800.0, 2.0, true, false, 7));
        addRow(rowsByMonth, 7004L, oldHr.plusSeconds(55),
                "{\"sampleTime\":\"" + oldHr.plusSeconds(55) + "\",\"value\":\"MSCU7654321\",\"normalizedValue\":\"MSCU7654321\",\"confidence\":0.91}");

        SubsystemDiagnosticsConfig cfg = new SubsystemDiagnosticsConfig();
        cfg.backfillInitialDelaySeconds = 0;
        cfg.backfillInterBatchPauseMs = 0;
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), cfg, stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                new DirectoryParquetArchiveSource(streams, writeParquetFilesByMonth(pqRoot, rowsByMonth))
        );

        BackfillStatus done = mgr.getBackfillWorker().runPassSynchronously(false);
        assertEquals(BackfillState.COMPLETED.name(), done.state);
        assertEquals("Historical month >90d must execute ZERO short-window second passes",
                0L, mgr.getBackfillWorker().getShortWindowSecondPassCount());
        assertEquals("Historical month >90d must execute ZERO Pass-2 excursion queries",
                0L, mgr.getBackfillWorker().getGammaExcursionPassCount());

        // Multi-year Pass-1 stats must still be 100% preserved!
        List<LaneHourRollup> rollups = mgr.getStore().queryLaneRollups(
                oldHr.getEpochSecond() - 3600L, oldHr.getEpochSecond() + 3600L, uid).get(uid);
        assertNotNull(rollups);
        assertEquals(1, rollups.size());
        LaneHourRollup r = rollups.get(0);
        assertEquals(39L, r.gammaSampleCount);
        assertTrue("Preserved gammaBgMean", r.gammaBgMean > 900.0 && r.gammaBgMean < 960.0);
        assertTrue("Preserved gammaBgP50", r.gammaBgP50 >= 990.0);
        assertTrue("Preserved gammaBgP95", r.gammaBgP95 >= 990.0);
        assertNotNull("Preserved 4-channel gamma means", r.gammaChannelMeans);
        assertEquals(1, r.gammaHighCount);
        assertEquals(39L, r.neutronSampleCount);
        assertEquals(2.0, r.neutronBgMean, 0.01);
        assertEquals(1, r.occupancyCount);
        assertEquals(1, r.gammaAlarmCount);
        assertEquals(1, r.ocrAttemptCount);
        assertEquals(1, r.ocrSuccessCount);
    }

    @Test
    public void localBatchStagingForWsl2NinePCleansTempFilesAndRecoversFromFailedState() throws Exception {
        assertTrue(SubsystemHealthBackfillWorker.is9pFileSystemType("9p"));
        assertTrue(SubsystemHealthBackfillWorker.is9pFileSystemType("drvfs"));
        assertTrue(SubsystemHealthBackfillWorker.is9pFileSystemType("v9fs"));
        assertFalse(SubsystemHealthBackfillWorker.is9pFileSystemType("ext4"));
        assertFalse(SubsystemHealthBackfillWorker.is9pFileSystemType("zfs"));
        assertTrue(SubsystemHealthBackfillWorker.isTransientReadMemoryError(
                new java.sql.SQLException("IO Error: Could not read from file \"/var/lib/oscar/archive/test.parquet\": Cannot allocate memory")));
        assertFalse(SubsystemHealthBackfillWorker.isTransientReadMemoryError(
                new java.sql.SQLException("Syntax Error: unexpected token")));

        Instant now = Instant.parse("2026-12-03T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path pqRoot = tempFolder.newFolder("ninep-pq").toPath();
        Path stateDir = tempFolder.newFolder("ninep-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent-ninep");

        String uid = "urn:osh:system:lane:ninep-01";
        Map<Long, StreamDescriptor> streams = Map.of(
                9001L, new StreamDescriptor(9001L, "gammaCounts", TargetType.LANE_RPM,
                        uid, "NineP01", "RAPISCAN_RPM", "Rapiscan", "", "1.0")
        );
        Map<String, List<RawObsRow>> rowsByMonth = new LinkedHashMap<>();
        Instant hr = Instant.parse("2026-12-02T10:00:00Z");
        for (int s = 0; s < 20; s++) {
            Instant t = hr.plusSeconds(s * 10L);
            addRow(rowsByMonth, 9001L, t, gammaJson(t, "Background", 1200, 300, 300, 300, 300));
        }
        DirectoryParquetArchiveSource source = new DirectoryParquetArchiveSource(
                streams, writeParquetFilesByMonth(pqRoot, rowsByMonth));

        // Seed a persisted FAILED checkpoint + stale staged directory to prove automatic startup recovery & cleanup
        SubsystemHealthStore seedStore = new SubsystemHealthStore(stateDir, 30, clock, LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class));
        BackfillStatus failed = new BackfillStatus();
        failed.state = BackfillState.FAILED.name();
        failed.enabled = true;
        failed.newestFirst = true;
        failed.lastError = "IO Error: Cannot allocate memory";
        seedStore.saveBackfillState(failed, Set.of());
        Path staleDir = seedStore.rootDir().resolve(".backfill-9p-stage").resolve("stale-batch");
        Files.createDirectories(staleDir);
        Files.writeString(staleDir.resolve("leftover.parquet"), "stale", StandardCharsets.UTF_8);

        SubsystemDiagnosticsConfig cfg = new SubsystemDiagnosticsConfig();
        cfg.backfillInitialDelaySeconds = 0;
        cfg.backfillInterBatchPauseMs = 0;

        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), cfg, stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                source
        );

        // Startup must clear stale staged files and reset FAILED -> IDLE for automatic retry
        assertFalse("Stale staged file must be cleaned up on init", Files.exists(staleDir));
        assertEquals(BackfillState.IDLE.name(), mgr.getBackfillStatus().state);
        assertNull(mgr.getBackfillStatus().lastError);

        // Force 16 KiB local batch staging and verify identical rollups + zero leftover staged files
        mgr.getBackfillWorker().setForceLocalBatchStagingForTesting(true);
        BackfillStatus done = mgr.getBackfillWorker().runPassSynchronously(false);
        assertEquals(BackfillState.COMPLETED.name(), done.state);
        assertEquals(1L, mgr.getBackfillWorker().getStagedBatchCount());
        assertEquals(1, done.monthsCompleted);

        Path stageRoot = mgr.getStore().rootDir().resolve(".backfill-9p-stage");
        if (Files.exists(stageRoot)) {
            try (var children = Files.list(stageRoot)) {
                assertEquals("Per-batch staged directories must be deleted in finally", 0L, children.count());
            }
        }

        List<LaneHourRollup> rollups = mgr.getStore().queryLaneRollups(
                hr.getEpochSecond() - 3600L, hr.getEpochSecond() + 3600L, uid).get(uid);
        assertNotNull(rollups);
        assertEquals(1, rollups.size());
        assertEquals(20L, rollups.get(0).gammaSampleCount);
        assertEquals(1200.0, rollups.get(0).gammaBgMean, 0.01);
    }

    @Test
    public void occupancyCounterResetsFilterScrambledOutOfOrderStreamsAndNormalLightTrafficDawnArrivals() throws Exception {
        Instant now = Instant.parse("2026-12-03T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path pqRoot = tempFolder.newFolder("scrambled-gx-pq").toPath();
        Path stateDir = tempFolder.newFolder("scrambled-gx-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent-scrambled-gx");

        Map<Long, StreamDescriptor> streams = new LinkedHashMap<>();
        String scrambledUid = "urn:osh:system:lane:lane-scrambled";
        String lightTrafficUid = "urn:osh:system:lane:lane-light";
        String genuineRebootUid = "urn:osh:system:lane:lane-reboot";
        streams.put(8001L, new StreamDescriptor(8001L, "occupancy", TargetType.LANE_RPM,
                scrambledUid, "LaneScrambled", "RAPISCAN_RPM", "Rapiscan", "", ""));
        streams.put(8002L, new StreamDescriptor(8002L, "occupancy", TargetType.LANE_RPM,
                lightTrafficUid, "LaneLight", "RAPISCAN_RPM", "Rapiscan", "", ""));
        streams.put(8003L, new StreamDescriptor(8003L, "occupancy", TargetType.LANE_RPM,
                genuineRebootUid, "LaneReboot", "RAPISCAN_RPM", "Rapiscan", "", ""));

        Map<String, List<RawObsRow>> rowsByMonth = new LinkedHashMap<>();
        // 1. Scrambled/out-of-order daily occupancyCount sequence (many inversions + immediate snap-back)
        int[] scrambledCounts = {14, 3, 22, 1, 19, 8, 25, 2, 17, 1, 28, 6};
        Instant baseDay = Instant.parse("2026-12-02T01:00:00Z");
        for (int i = 0; i < scrambledCounts.length; i++) {
            Instant st = baseDay.plusSeconds(i * 5400L);
            addRow(rowsByMonth, 8001L, st.plusSeconds(8),
                    occupancyJson(st, st.plusSeconds(8), 110.0, 1.5, false, false, scrambledCounts[i]));
        }

        // 2. Light-traffic lane whose first vehicle of a brand-new UTC day arrives at 00:24 UTC (counter=1) -> NOT skew!
        Instant prevNight = Instant.parse("2026-12-01T21:10:00Z");
        Instant nextDawn = Instant.parse("2026-12-02T00:24:00Z");
        addRow(rowsByMonth, 8002L, prevNight.plusSeconds(8),
                occupancyJson(prevNight, prevNight.plusSeconds(8), 110.0, 1.5, false, false, 18));
        addRow(rowsByMonth, 8002L, nextDawn.plusSeconds(8),
                occupancyJson(nextDawn, nextDawn.plusSeconds(8), 110.0, 1.5, false, false, 1));
        addRow(rowsByMonth, 8002L, nextDawn.plusSeconds(3608),
                occupancyJson(nextDawn.plusSeconds(3600), nextDawn.plusSeconds(3608), 110.0, 1.5, false, false, 2));

        // 3. Genuine monotonic sequence followed by a real mid-day controller power cycle (1..8 -> 1 -> 2 -> 3 at 14:00 UTC)
        int[] rebootSeq = {1, 2, 3, 4, 5, 6, 7, 8, 1, 2, 3};
        Instant rebootStart = Instant.parse("2026-12-02T06:00:00Z");
        for (int i = 0; i < rebootSeq.length; i++) {
            Instant st = rebootStart.plusSeconds(i * 3600L);
            addRow(rowsByMonth, 8003L, st.plusSeconds(8),
                    occupancyJson(st, st.plusSeconds(8), 110.0, 1.5, false, false, rebootSeq[i]));
        }

        SubsystemDiagnosticsConfig cfg = new SubsystemDiagnosticsConfig();
        cfg.backfillInitialDelaySeconds = 0;
        cfg.backfillInterBatchPauseMs = 0;
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), cfg, stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                new DirectoryParquetArchiveSource(streams, writeParquetFilesByMonth(pqRoot, rowsByMonth))
        );

        BackfillStatus done = mgr.getBackfillWorker().runPassSynchronously(false);
        assertEquals(BackfillState.COMPLETED.name(), done.state);
        SubsystemHealthEvaluator.EvaluationResult eval = mgr.evaluateNow();

        boolean scrambledFired = eval.indicators().stream().anyMatch(ind ->
                DtcCode.DIAG_CONFIG_OR_REBOOT.code().equals(ind.dtcCode) && scrambledUid.equals(ind.targetUid));
        boolean lightTrafficFired = eval.indicators().stream().anyMatch(ind ->
                DtcCode.DIAG_CONFIG_OR_REBOOT.code().equals(ind.dtcCode) && lightTrafficUid.equals(ind.targetUid));
        boolean genuineRebootFired = eval.indicators().stream().anyMatch(ind ->
                DtcCode.DIAG_CONFIG_OR_REBOOT.code().equals(ind.dtcCode) && genuineRebootUid.equals(ind.targetUid));

        assertFalse("Scrambled out-of-order occupancyCount must NOT false-fire DIAG-CONFIG-OR-REBOOT", scrambledFired);
        assertFalse("First vehicle of a brand-new UTC day at 00:24 UTC must NOT false-fire clock skew", lightTrafficFired);
        assertTrue("Genuine monotonic mid-day counter reset (8->1->2) MUST still fire DIAG-CONFIG-OR-REBOOT", genuineRebootFired);
    }

    @Test
    public void poissonCalibratedGammaExcursionAndNeutronCoronaThresholdsMatchAcrossLiveAndDuckDbBackfill() throws Exception {
        Instant now = Instant.parse("2026-12-03T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path pqRoot = tempFolder.newFolder("poisson-cal-pq").toPath();
        Path stateDir = tempFolder.newFolder("poisson-cal-state").toPath();
        Path liveStateDir = tempFolder.newFolder("poisson-cal-live-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent-poisson-cal");

        String healthyUid = "urn:osh:system:lane:lane-poisson-ok";
        String faultUid = "urn:osh:system:lane:lane-poisson-fault";
        Map<Long, StreamDescriptor> streams = new LinkedHashMap<>();
        streams.put(9101L, new StreamDescriptor(9101L, "gammaCounts", TargetType.LANE_RPM,
                healthyUid, "LanePoissonOk", "RAPISCAN_RPM", "Rapiscan", "", ""));
        streams.put(9102L, new StreamDescriptor(9102L, "neutronCounts", TargetType.LANE_RPM,
                healthyUid, "LanePoissonOk", "RAPISCAN_RPM", "Rapiscan", "", ""));
        streams.put(9201L, new StreamDescriptor(9201L, "gammaCounts", TargetType.LANE_RPM,
                faultUid, "LanePoissonFault", "RAPISCAN_RPM", "Rapiscan", "", ""));
        streams.put(9202L, new StreamDescriptor(9202L, "neutronCounts", TargetType.LANE_RPM,
                faultUid, "LanePoissonFault", "RAPISCAN_RPM", "Rapiscan", "", ""));

        Instant hr = Instant.parse("2026-12-03T16:00:00Z");
        Map<String, List<RawObsRow>> rowsByMonth = new LinkedHashMap<>();

        // Healthy ~26 cps gamma lane that touches 41 cps (> 1.5x) and 11 cps (< 0.5x) — within 5.5σ / 4.5σ!
        // Plus healthy ~0.5 nps neutron lane that touches 5, 6, and 7 counts on n2 (< 8 floor).
        for (int s = 0; s < 30; s++) {
            Instant t = hr.plusSeconds(s * 10L);
            int g3Healthy = (s == 10 || s == 20) ? 41 : ((s == 12 || s == 22) ? 11 : 26);
            addRow(rowsByMonth, 9101L, t, gammaJson(t, "Background", 78 + g3Healthy, 26, 26, g3Healthy, 26));
            int n2Healthy = (s == 10) ? 5 : ((s == 15) ? 6 : ((s == 20) ? 7 : 1));
            addRow(rowsByMonth, 9102L, t, neutronJson(t, "Background", 1 + n2Healthy, 0, n2Healthy, 1, 0));

            // Faulty lane: gamma swings to 62 (> 54.04) and 2 (< 3.05); neutron hits 9 (>= 8.0) on n2
            int g3Fault = (s == 10 || s == 20) ? 62 : ((s == 12 || s == 22) ? 2 : 26);
            addRow(rowsByMonth, 9201L, t, gammaJson(t, "Background", 78 + g3Fault, 26, 26, g3Fault, 26));
            int n2Fault = (s == 10 || s == 15 || s == 20) ? 9 : 1;
            addRow(rowsByMonth, 9202L, t, neutronJson(t, "Background", 1 + n2Fault, 0, n2Fault, 1, 0));
        }

        SubsystemDiagnosticsConfig cfg = new SubsystemDiagnosticsConfig();
        cfg.backfillInitialDelaySeconds = 0;
        cfg.backfillInterBatchPauseMs = 0;
        SubsystemHealthManager backfillMgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), cfg, stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                new DirectoryParquetArchiveSource(streams, writeParquetFilesByMonth(pqRoot, rowsByMonth))
        );
        BackfillStatus done = backfillMgr.getBackfillWorker().runPassSynchronously(false);
        assertEquals(BackfillState.COMPLETED.name(), done.state);

        LaneHourRollup okBackfill = backfillMgr.getStore().queryLaneRollups(
                hr.getEpochSecond() - 3600L, hr.getEpochSecond() + 3600L, healthyUid).get(healthyUid).get(0);
        LaneHourRollup faultBackfill = backfillMgr.getStore().queryLaneRollups(
                hr.getEpochSecond() - 3600L, hr.getEpochSecond() + 3600L, faultUid).get(faultUid).get(0);

        int okGammaBi = okBackfill.gammaChannelBidirectionalSpikes != null ? okBackfill.gammaChannelBidirectionalSpikes[2] : 0;
        int okNeutronSpk = okBackfill.neutronChannelSpikes != null ? okBackfill.neutronChannelSpikes[1] : 0;
        assertEquals("DuckDB backfill must record 0 bidirectional spikes for 26 cps +/-15 cps Poisson tail", 0, okGammaBi);
        assertEquals("DuckDB backfill must record 0 neutron corona spikes for counts 5..7 (< 8 floor)", 0, okNeutronSpk);
        assertTrue("DuckDB backfill must record >=2 bidirectional spikes for true HV swings (62/2 cps)",
                faultBackfill.gammaChannelBidirectionalSpikes != null && faultBackfill.gammaChannelBidirectionalSpikes[2] >= 2);
        assertEquals("DuckDB backfill must record 3 neutron corona spikes for counts >= 8",
                3, faultBackfill.neutronChannelSpikes != null ? faultBackfill.neutronChannelSpikes[1] : 0);

        // Verify live SubsystemHealthManager ingestion matches the exact same Poisson thresholds
        SubsystemHealthManager liveMgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), cfg, liveStateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthBackfillWorkerTest.class),
                null
        );
        for (int s = 0; s < 30; s++) {
            Instant t = hr.plusSeconds(s * 10L);
            int g3Healthy = (s == 10 || s == 20) ? 41 : ((s == 12 || s == 22) ? 11 : 26);
            liveMgr.recordGammaSample(healthyUid, "LanePoissonOk", "RAPISCAN_RPM", "", t, "Background",
                    78 + g3Healthy, new double[]{26, 26, g3Healthy, 26});
            int n2Healthy = (s == 10) ? 5 : ((s == 15) ? 6 : ((s == 20) ? 7 : 1));
            liveMgr.recordNeutronSample(healthyUid, "LanePoissonOk", "RAPISCAN_RPM", "", t, "Background",
                    1 + n2Healthy, new double[]{0, n2Healthy, 1, 0});

            int g3Fault = (s == 10 || s == 20) ? 62 : ((s == 12 || s == 22) ? 2 : 26);
            liveMgr.recordGammaSample(faultUid, "LanePoissonFault", "RAPISCAN_RPM", "", t, "Background",
                    78 + g3Fault, new double[]{26, 26, g3Fault, 26});
            int n2Fault = (s == 10 || s == 15 || s == 20) ? 9 : 1;
            liveMgr.recordNeutronSample(faultUid, "LanePoissonFault", "RAPISCAN_RPM", "", t, "Background",
                    1 + n2Fault, new double[]{0, n2Fault, 1, 0});
        }
        liveMgr.evaluateNow();

        LaneHourRollup okLive = liveMgr.getStore().queryLaneRollups(
                hr.getEpochSecond() - 3600L, hr.getEpochSecond() + 3600L, healthyUid).get(healthyUid).get(0);
        LaneHourRollup faultLive = liveMgr.getStore().queryLaneRollups(
                hr.getEpochSecond() - 3600L, hr.getEpochSecond() + 3600L, faultUid).get(faultUid).get(0);

        int okLiveGammaBi = okLive.gammaChannelBidirectionalSpikes != null ? okLive.gammaChannelBidirectionalSpikes[2] : 0;
        int okLiveNeutronSpk = okLive.neutronChannelSpikes != null ? okLive.neutronChannelSpikes[1] : 0;
        assertEquals("Live ingestion must record 0 bidirectional spikes for 26 cps +/-15 cps Poisson tail", 0, okLiveGammaBi);
        assertEquals("Live ingestion must record 0 neutron corona spikes for counts 5..7 (< 8 floor)", 0, okLiveNeutronSpk);
        assertTrue("Live ingestion must record >=2 bidirectional spikes for true HV swings (62/2 cps)",
                faultLive.gammaChannelBidirectionalSpikes != null && faultLive.gammaChannelBidirectionalSpikes[2] >= 2);
        assertEquals("Live ingestion must record 3 neutron corona spikes for counts >= 8",
                3, faultLive.neutronChannelSpikes != null ? faultLive.neutronChannelSpikes[1] : 0);
    }

    // =========================================================================
    // Test Helpers (Real DuckDB Parquet V2 Writer & Servlet Stubs)
    // =========================================================================
    private static void addRow(Map<String, List<RawObsRow>> byMonth, long dsId, Instant ts, String json) {
        String ym = SubsystemHealthStore.monthKey(ts.getEpochSecond());
        byMonth.computeIfAbsent(ym, k -> new ArrayList<>()).add(new RawObsRow(dsId, ts, json));
    }

    private static Map<String, List<ParquetFileRef>> writeParquetFilesByMonth(
            Path root, Map<String, List<RawObsRow>> rowsByMonth
    ) throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        Map<String, List<ParquetFileRef>> out = new LinkedHashMap<>();
        AtomicLong idGen = new AtomicLong(1L);

        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:");
             Statement st = conn.createStatement()) {
            st.execute("SET threads = 1");
            st.execute("SET memory_limit = '256MB'");
            st.execute("SET TimeZone = 'UTC'");
            st.execute("CREATE TABLE obs_rows ("
                    + "id_scope INTEGER, id_value BIGINT, datastream_scope INTEGER, datastream_id BIGINT, "
                    + "foi_scope INTEGER, foi_id BIGINT, phenomenon_time TIMESTAMP, result_time TIMESTAMP, "
                    + "result_json VARCHAR, archive_version INTEGER, profile VARCHAR)");
            DuckDBConnection duckConn = conn.unwrap(DuckDBConnection.class);

            for (Map.Entry<String, List<RawObsRow>> entry : rowsByMonth.entrySet()) {
                String ym = entry.getKey();
                List<RawObsRow> rows = entry.getValue();
                if (rows.isEmpty()) continue;

                // Split by UTC date so multiple realistic daily Parquet V2 files exist per month
                Map<LocalDate, List<RawObsRow>> byDate = new LinkedHashMap<>();
                for (RawObsRow r : rows) {
                    LocalDate d = r.phenomenonTime().atZone(ZoneOffset.UTC).toLocalDate();
                    byDate.computeIfAbsent(d, k -> new ArrayList<>()).add(r);
                }
                List<ParquetFileRef> monthRefs = new ArrayList<>();
                for (Map.Entry<LocalDate, List<RawObsRow>> de : byDate.entrySet()) {
                    LocalDate date = de.getKey();
                    Path dir = root.resolve("date=" + date);
                    Files.createDirectories(dir);
                    Path pq = dir.resolve("gen-" + date + ".parquet");

                    st.execute("DELETE FROM obs_rows");
                    try (DuckDBAppender app = duckConn.createAppender(DuckDBConnection.DEFAULT_SCHEMA, "obs_rows")) {
                        for (RawObsRow r : de.getValue()) {
                            LocalDateTime ldt = LocalDateTime.ofInstant(r.phenomenonTime(), ZoneOffset.UTC);
                            app.beginRow();
                            app.append(4);
                            app.append(idGen.getAndIncrement());
                            app.append(4);
                            app.append(r.dsId());
                            app.appendNull();
                            app.appendNull();
                            app.append(ldt);
                            app.append(ldt);
                            app.append(r.json());
                            app.append(2);
                            app.append("RAW_TELEMETRY");
                            app.endRow();
                        }
                    }
                    String pqEsc = pq.toAbsolutePath().toString().replace("'", "''");
                    st.execute("COPY (SELECT * FROM obs_rows ORDER BY datastream_id, phenomenon_time, result_time, id_value) TO '"
                            + pqEsc + "' (FORMAT PARQUET, PARQUET_VERSION V2, COMPRESSION ZSTD)");

                    Instant ws = date.atStartOfDay().toInstant(ZoneOffset.UTC);
                    Instant we = date.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
                    monthRefs.add(new ParquetFileRef(pq, "RAW_TELEMETRY", date, ws, we));
                }
                out.put(ym, monthRefs);
            }
        }
        return out;
    }

    private static String gammaJson(Instant ts, String state, int gross, int g1, int g2, int g3, int g4) {
        return "{\"samplingTime\":\"" + ts + "\",\"alarmState\":\"" + state
                + "\",\"gammaGrossCount\":" + gross
                + ",\"gammaCount1\":" + g1 + ",\"gammaCount2\":" + g2
                + ",\"gammaCount3\":" + g3 + ",\"gammaCount4\":" + g4 + "}";
    }

    private static String neutronJson(Instant ts, String state, int gross, int n1, int n2, int n3, int n4) {
        return "{\"samplingTime\":\"" + ts + "\",\"alarmState\":\"" + state
                + "\",\"neutronGrossCount\":" + gross
                + ",\"neutronCount1\":" + n1 + ",\"neutronCount2\":" + n2
                + ",\"neutronCount3\":" + n3 + ",\"neutronCount4\":" + n4 + "}";
    }

    private static String occupancyJson(
            Instant start, Instant end, double maxG, double maxN, boolean gAlarm, boolean nAlarm, int occCount
    ) {
        return String.format(Locale.US,
                "{\"samplingTime\":\"%s\",\"startTime\":\"%s\",\"endTime\":\"%s\",\"occupancyCount\":%d,"
                        + "\"gammaAlarm\":%s,\"neutronAlarm\":%s,\"maxGamma\":%.1f,\"maxNeutron\":%.1f}",
                end, start, end, occCount, gAlarm, nAlarm, maxG, maxN);
    }

    private static ISensorHub stubHub(Map<String, Collection<String>> userRoles) {
        ISecurityManager sm = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> {
                    if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1) {
                        String u = (String) args[0];
                        var roles = userRoles.get(u);
                        if (roles == null) return null;
                        return (IUserInfo) Proxy.newProxyInstance(
                                IUserInfo.class.getClassLoader(),
                                new Class<?>[]{IUserInfo.class},
                                (up, um, ua) -> switch (um.getName()) {
                                    case "getId" -> u;
                                    case "getRoles" -> roles;
                                    default -> null;
                                });
                    }
                    return null;
                });
        return (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> "getSecurityManager".equals(method.getName()) ? sm : null);
    }

    private static HttpServletRequest stubRequest(
            String method, String pathInfo, String username, Map<String, String> params, String body
    ) {
        byte[] bytes = body != null ? body.getBytes(StandardCharsets.UTF_8) : new byte[0];
        ByteArrayInputStream bais = new ByteArrayInputStream(bytes);
        ServletInputStream sis = new ServletInputStream() {
            @Override public boolean isFinished() { return bais.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener(ReadListener readListener) {}
            @Override public int read() { return bais.read(); }
        };
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "getMethod" -> method;
                    case "getPathInfo" -> pathInfo;
                    case "getRemoteUser" -> username;
                    case "getUserPrincipal" -> username == null ? null : (Principal) () -> username;
                    case "getParameter" -> params.get(args[0]);
                    case "getInputStream" -> sis;
                    case "getContentLengthLong" -> (long) bytes.length;
                    case "getContentLength" -> bytes.length;
                    case "getProtocol" -> "HTTP/1.1";
                    default -> null;
                });
    }

    private static final class ResponseCapture {
        int status = 200;
        final Map<String, String> headers = new HashMap<>();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        HttpServletResponse proxy() {
            ServletOutputStream sos = new ServletOutputStream() {
                @Override public boolean isReady() { return true; }
                @Override public void setWriteListener(WriteListener writeListener) {}
                @Override public void write(int b) { out.write(b); }
            };
            return (HttpServletResponse) Proxy.newProxyInstance(
                    HttpServletResponse.class.getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setStatus" -> { status = (Integer) args[0]; yield null; }
                        case "setHeader" -> { headers.put((String) args[0], (String) args[1]); yield null; }
                        case "getOutputStream" -> sos;
                        default -> null;
                    });
        }

        String bodyUtf8() {
            return out.toString(StandardCharsets.UTF_8);
        }
    }
}
