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
import com.botts.impl.service.oscar.diagnostics.health.OperationalAnalyticsEngine.OperationalAnalyticsSnapshot;
import com.botts.impl.service.oscar.diagnostics.health.OperationalAnalyticsEngine.SpeedBin;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.FaultTick;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneMonthOperationalSummary;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.reports.helpers.ReportCmdType;
import com.botts.impl.service.oscar.reports.helpers.ReportFormat;
import com.botts.impl.service.oscar.reports.types.OperationalAnalyticsReport;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.slf4j.LoggerFactory;

import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests for {@link OperationalAnalyticsEngine}, closed-month operational analytics cache in
 * {@link SubsystemHealthStore}, streaming {@link OperationalAnalyticsReport} (PDF/CSV/JSON/XLSX),
 * and {@code GET /sensorhub/oscar/diagnostics/operational-analytics} RBAC and query validation.
 */
public class OperationalAnalyticsEngineTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void tenYearCachedMonthlyQueryRunsSub100MsWithZeroShardDiskReReads() throws Exception {
        // 120 closed months: 2016-12 .. 2026-11, queried on 2026-12-05T12:00:00Z
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("ten-year-ops").toPath();

        SubsystemHealthStore store = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class));

        YearMonth startYm = YearMonth.of(2016, 12);
        List<String> lanes = List.of("urn:osh:system:lane:l01", "urn:osh:system:lane:l02", "urn:osh:system:lane:l03");
        int totalMonths = 120;
        for (int m = 0; m < totalMonths; m++) {
            YearMonth ym = startYm.plusMonths(m);
            List<LaneHourRollup> batch = new ArrayList<>();
            long baseEpoch = ym.atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
            for (int lIdx = 0; lIdx < lanes.size(); lIdx++) {
                String uid = lanes.get(lIdx);
                // 24 sample hours per closed month per lane to keep test fixture fast while exercising all 120 shards
                for (int h = 0; h < 24; h++) {
                    LaneHourRollup r = new LaneHourRollup();
                    r.bucketHourEpochSec = baseEpoch + h * 3600L;
                    r.bucketHourUtc = SubsystemHealthModels.hourIso(r.bucketHourEpochSec);
                    r.laneUid = uid;
                    r.laneLabel = "Lane-0" + (lIdx + 1);
                    r.equipmentFamily = "RAPISCAN_RPM";
                    r.occupancyCount = 100;
                    // Inclusive gamma=4, neutron=2, gammaAndNeutron=1 => exclusive G=3, N=1, G+N=1, total=5
                    r.gammaAlarmCount = 4;
                    r.neutronAlarmCount = 2;
                    r.gammaAndNeutronAlarmCount = 1;
                    r.rpmOfflineSeconds = 18;    // 0.5% offline -> 99.500% uptime
                    r.cameraOfflineSeconds = 36; // 1.0% offline -> 99.000% uptime
                    r.speedSampleCount = 90;
                    r.speedAbove8KphCount = 18;  // 20.0% > 8 kph
                    r.speedArtifactGt100Count = 5;
                    r.speedModeKph = 7.0;
                    batch.add(r);
                }
            }
            upsertAndFlushLanes(store, batch);
        }

        // First evaluation warms the immutable closed-month cache file on disk
        OperationalAnalyticsSnapshot warmSnap = OperationalAnalyticsEngine.evaluate(
                store, null, now, 3650, "auto", Set.of(), null, now);
        assertEquals("monthly", warmSnap.granularity());
        assertEquals(120, warmSnap.monthsCovered());
        assertEquals(3, warmSnap.laneCount());
        assertTrue("Cache file must be persisted on disk",
                Files.exists(stateDir.resolve("subsystem-health")
                        .resolve(SubsystemHealthStore.OPERATIONAL_CACHE_FILE_NAME)));
        assertTrue(store.operationalCacheDiskWriteCount() >= 1);

        // Cold store reload from disk: must serve full 10-year query in <100ms with 0 closed-month shard reads
        SubsystemHealthStore reloaded = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class));
        assertEquals(0, reloaded.operationalMonthDiskReadCount());

        long t0 = System.nanoTime();
        OperationalAnalyticsSnapshot cachedSnap = OperationalAnalyticsEngine.evaluate(
                reloaded, null, now, 3650, "auto", Set.of(), null, now);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;

        assertEquals("Closed-month cache hit must perform 0 shard disk reads",
                0, reloaded.operationalMonthDiskReadCount());
        assertTrue("10-year cached query took " + elapsedMs + " ms (limit < 100 ms)", elapsedMs < 100L);
        assertEquals(120, cachedSnap.monthsCovered());
        assertEquals(120, cachedSnap.series().size());
        assertEquals(120L * 3L * 24L * 100L, cachedSnap.siteSummary().totalOccupancies());

        // Exclusive alarm decomposition: no double-counting of G+N
        long expectedG = 120L * 3L * 24L * 3L;
        long expectedN = 120L * 3L * 24L * 1L;
        long expectedGN = 120L * 3L * 24L * 1L;
        assertEquals(expectedG, cachedSnap.siteSummary().gammaAlarms());
        assertEquals(expectedN, cachedSnap.siteSummary().neutronAlarms());
        assertEquals(expectedGN, cachedSnap.siteSummary().gammaNeutronAlarms());
        assertEquals(expectedG + expectedN + expectedGN, cachedSnap.siteSummary().totalAlarms());
        assertEquals(99.5, cachedSnap.siteSummary().rpmUptimePct(), 0.001);
        assertEquals(99.0, cachedSnap.siteSummary().cameraUptimePct(), 0.001);
        assertEquals(OperationalAnalyticsEngine.SPEED_METHOD_EXACT, cachedSnap.siteSummary().speedComplianceMethod());
        assertEquals(20.0, cachedSnap.siteSummary().speedAbove8KphPct(), 0.01);
        assertEquals(Integer.valueOf(7), cachedSnap.siteSummary().modalSpeedKph());
    }

    @Test
    public void speedComplianceSupportsExactLegacyFallbackMixedAndExcludesGt100Artifacts() throws Exception {
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);

        // 1. Pure v4.2 exact sample counts + >100 kph artifacts strictly excluded
        Path dirExact = tempFolder.newFolder("speed-exact").toPath();
        SubsystemHealthStore exactStore = new SubsystemHealthStore(
                dirExact, 90, clock, LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class));
        long h0 = now.minus(Duration.ofHours(3)).getEpochSecond() / 3600L * 3600L;

        LaneHourRollup r1 = new LaneHourRollup();
        r1.bucketHourEpochSec = h0;
        r1.bucketHourUtc = SubsystemHealthModels.hourIso(h0);
        r1.laneUid = "urn:osh:system:lane:s1";
        r1.laneLabel = "Lane-S1";
        r1.occupancyCount = 100;
        r1.speedSampleCount = 80;
        r1.speedAbove8KphCount = 20;
        r1.speedArtifactGt100Count = 45;
        r1.speedMissingOrZero = 20;
        r1.speedModeKph = 7.0;

        // Defensive check: even if a corrupt rollup had speedModeKph=145.0, >100 kph must never appear in speedDistribution
        LaneHourRollup rBadMode = new LaneHourRollup();
        rBadMode.bucketHourEpochSec = h0 + 3600L;
        rBadMode.bucketHourUtc = SubsystemHealthModels.hourIso(h0 + 3600L);
        rBadMode.laneUid = "urn:osh:system:lane:s1";
        rBadMode.laneLabel = "Lane-S1";
        rBadMode.occupancyCount = 50;
        rBadMode.speedSampleCount = 20;
        rBadMode.speedAbove8KphCount = 10;
        rBadMode.speedArtifactGt100Count = 30;
        rBadMode.speedModeKph = 145.0;

        upsertAndFlushLanes(exactStore, List.of(r1, rBadMode));
        OperationalAnalyticsSnapshot exactSnap = OperationalAnalyticsEngine.evaluate(
                exactStore, null, now, 7, "daily", Set.of(), null, now);
        assertEquals(OperationalAnalyticsEngine.SPEED_METHOD_EXACT, exactSnap.siteSummary().speedComplianceMethod());
        assertEquals(100L, exactSnap.siteSummary().speedSamplesValid());
        assertEquals(30L, exactSnap.siteSummary().speedAbove8KphCount());
        assertEquals(30.0, exactSnap.siteSummary().speedAbove8KphPct(), 0.01);
        assertEquals(75L, exactSnap.siteSummary().speedArtifactsExcludedGt100());
        assertEquals(Integer.valueOf(7), exactSnap.siteSummary().modalSpeedKph());
        for (SpeedBin bin : exactSnap.speedDistribution()) {
            assertTrue("Speed bin must be 1..100 kph: " + bin.speedKph(),
                    bin.speedKph() >= 1 && bin.speedKph() <= 100);
        }

        // 2. Pure legacy v4.1 shards (speedAbove8KphCount == 0) -> HOURLY_MODAL_ESTIMATE
        Path dirLegacy = tempFolder.newFolder("speed-legacy").toPath();
        SubsystemHealthStore legacyStore = new SubsystemHealthStore(
                dirLegacy, 90, clock, LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class));
        LaneHourRollup legFast = new LaneHourRollup();
        legFast.bucketHourEpochSec = h0;
        legFast.bucketHourUtc = SubsystemHealthModels.hourIso(h0);
        legFast.laneUid = "urn:osh:system:lane:l1";
        legFast.laneLabel = "Lane-L1";
        legFast.occupancyCount = 50;
        legFast.speedSampleCount = 40;
        legFast.speedAbove8KphCount = 0; // legacy shard
        legFast.speedModeKph = 12.0;     // > 8 kph

        LaneHourRollup legSlow = new LaneHourRollup();
        legSlow.bucketHourEpochSec = h0 + 3600L;
        legSlow.bucketHourUtc = SubsystemHealthModels.hourIso(h0 + 3600L);
        legSlow.laneUid = "urn:osh:system:lane:l1";
        legSlow.laneLabel = "Lane-L1";
        legSlow.occupancyCount = 60;
        legSlow.speedSampleCount = 60;
        legSlow.speedAbove8KphCount = 0; // legacy shard
        legSlow.speedModeKph = 6.0;      // <= 8 kph

        upsertAndFlushLanes(legacyStore, List.of(legFast, legSlow));
        OperationalAnalyticsSnapshot legacySnap = OperationalAnalyticsEngine.evaluate(
                legacyStore, null, now, 7, "daily", Set.of(), null, now);
        assertEquals(OperationalAnalyticsEngine.SPEED_METHOD_MODAL, legacySnap.siteSummary().speedComplianceMethod());
        assertEquals(40L, legacySnap.siteSummary().speedAbove8KphCount());
        assertEquals(40.0, legacySnap.siteSummary().speedAbove8KphPct(), 0.01);

        // 3. Mixed v4.1 + v4.2 -> MIXED
        LaneHourRollup v42Hour = new LaneHourRollup();
        v42Hour.bucketHourEpochSec = h0 + 7200L;
        v42Hour.bucketHourUtc = SubsystemHealthModels.hourIso(h0 + 7200L);
        v42Hour.laneUid = "urn:osh:system:lane:l1";
        v42Hour.laneLabel = "Lane-L1";
        v42Hour.occupancyCount = 100;
        v42Hour.speedSampleCount = 100;
        v42Hour.speedAbove8KphCount = 10;
        v42Hour.speedModeKph = 7.0;
        upsertAndFlushLanes(legacyStore, List.of(v42Hour));

        OperationalAnalyticsSnapshot mixedSnap = OperationalAnalyticsEngine.evaluate(
                legacyStore, null, now, 7, "daily", Set.of(), null, now);
        assertEquals(OperationalAnalyticsEngine.SPEED_METHOD_MIXED, mixedSnap.siteSummary().speedComplianceMethod());
        assertEquals(50L, mixedSnap.siteSummary().speedAbove8KphCount()); // 40 (legacy fallback) + 10 (exact)
        assertEquals(25.0, mixedSnap.siteSummary().speedAbove8KphPct(), 0.01);

        // 4. Live ingestion via SubsystemHealthManager tracks exact speedAbove8KphCount and excludes >100 kph
        Path liveState = tempFolder.newFolder("speed-live").toPath();
        Path absent = tempFolder.getRoot().toPath().resolve("absent");
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), new SubsystemDiagnosticsConfig(), liveState,
                new HostHealthStatusInspector(absent, clock),
                new UpsStatusInspector(absent, clock),
                new GatewayTlsCertInspector(absent, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class)
        );
        for (int i = 0; i < 50; i++) {
            mgr.recordSpeed("urn:osh:system:lane:live1", "LiveLane1", "RAPISCAN_RPM", "", now.minusSeconds(100 + i), 135.0);
        }
        for (int i = 0; i < 10; i++) {
            mgr.recordSpeed("urn:osh:system:lane:live1", "LiveLane1", "RAPISCAN_RPM", "", now.minusSeconds(200 + i), 6.0);
        }
        for (int i = 0; i < 15; i++) {
            mgr.recordSpeed("urn:osh:system:lane:live1", "LiveLane1", "RAPISCAN_RPM", "", now.minusSeconds(300 + i), 11.0);
        }
        mgr.evaluateAndFlushNow();
        OperationalAnalyticsSnapshot liveSnap = mgr.buildOperationalAnalytics(null, now, 1, "daily", Set.of());
        assertEquals(25L, liveSnap.siteSummary().speedSamplesValid());
        assertEquals(15L, liveSnap.siteSummary().speedAbove8KphCount());
        assertEquals(60.0, liveSnap.siteSummary().speedAbove8KphPct(), 0.01);
        assertEquals(50L, liveSnap.siteSummary().speedArtifactsExcludedGt100());
        assertEquals(Integer.valueOf(11), liveSnap.siteSummary().modalSpeedKph());
    }

    @Test
    public void shiftHeatmapUptimeSlaGranularityAndLaneFilteringWorkAccurately() throws Exception {
        // 2026-12-05 is a Saturday; Wednesday 2026-12-02 14:00 UTC is our planted peak shift hour
        Instant now = Instant.parse("2026-12-05T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("heatmap-state").toPath();
        SubsystemHealthStore store = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class));

        Instant wed14 = ZonedDateTime.of(2026, 12, 2, 14, 0, 0, 0, ZoneOffset.UTC).toInstant();
        assertEquals(DayOfWeek.WEDNESDAY, wed14.atOffset(ZoneOffset.UTC).getDayOfWeek());

        List<LaneHourRollup> rollups = new ArrayList<>();
        // 10 hours on Lane 1: total 36,000s, 18s RPM offline -> 99.950%, 36s camera offline -> 99.900%
        for (int i = 0; i < 10; i++) {
            long epoch = wed14.minus(Duration.ofHours(i)).getEpochSecond();
            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = epoch;
            r.bucketHourUtc = SubsystemHealthModels.hourIso(epoch);
            r.laneUid = "urn:osh:system:lane:l01";
            r.laneLabel = "Lane-01";
            r.equipmentFamily = "RAPISCAN_RPM";
            r.occupancyCount = (i == 0) ? 250 : 20;
            r.gammaAlarmCount = (i == 0) ? 7 : 1;
            r.neutronAlarmCount = (i == 0) ? 2 : 0;
            r.gammaAndNeutronAlarmCount = (i == 0) ? 1 : 0; // exclusive: 6G + 1N + 1GN = 8 alarms at peak
            r.rpmOfflineSeconds = (i == 0) ? 18 : 0;
            r.cameraOfflineSeconds = (i == 0) ? 36 : 0;
            r.rpmDisconnectCount = (i == 0) ? 1 : 0;
            r.cameraDisconnectCount = (i == 0) ? 2 : 0;
            rollups.add(r);
        }
        // Second lane to verify lane filtering
        LaneHourRollup rLane2 = new LaneHourRollup();
        rLane2.bucketHourEpochSec = wed14.getEpochSecond();
        rLane2.bucketHourUtc = SubsystemHealthModels.hourIso(wed14.getEpochSecond());
        rLane2.laneUid = "urn:osh:system:lane:l02";
        rLane2.laneLabel = "Lane-02";
        rLane2.equipmentFamily = "ASPECT_RPM";
        rLane2.occupancyCount = 500;
        rLane2.gammaAlarmCount = 10;
        rollups.add(rLane2);

        upsertAndFlushLanes(store, rollups);

        // Filtered to Lane-01 only, 14d auto -> daily
        OperationalAnalyticsSnapshot snap = OperationalAnalyticsEngine.evaluate(
                store, null, now, 14, "auto", Set.of("urn:osh:system:lane:l01"), null, now);
        assertEquals("daily", snap.granularity());
        assertEquals(1, snap.laneCount());
        assertEquals(10L, snap.siteSummary().observedLaneHours());
        assertEquals(99.95, snap.siteSummary().rpmUptimePct(), 0.0005);
        assertEquals(99.90, snap.siteSummary().cameraUptimePct(), 0.0005);
        assertEquals("UTC", snap.shiftHeatmap().timezone());
        assertEquals("WED", snap.shiftHeatmap().peakDay());
        assertEquals(Integer.valueOf(14), snap.shiftHeatmap().peakHour());
        assertEquals(250L, snap.shiftHeatmap().peakHourOccupancies());
        assertEquals(8L, snap.shiftHeatmap().alarmsByDayHour()[2][14]); // WED=index 2, hour=14

        // Unfiltered sees both lanes -> peak hour occupancies 250 + 500 = 750
        OperationalAnalyticsSnapshot allSnap = OperationalAnalyticsEngine.evaluate(
                store, null, now, 14, "monthly", Set.of(), null, now);
        assertEquals("monthly", allSnap.granularity());
        assertEquals(2, allSnap.laneCount());
        assertEquals(750L, allSnap.shiftHeatmap().peakHourOccupancies());
    }

    @Test
    public void streamingOperationalAnalyticsReportGeneratesAllFourFormatsAndEndpointEnforcesRbac() throws Exception {
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("ops-report-state").toPath();
        Path absent = tempFolder.getRoot().toPath().resolve("absent");

        OSCARServiceConfig cfg = new OSCARServiceConfig();
        cfg.nodeId = "PORT-OPS-01";
        cfg.nodeName = "Port Ops Terminal";
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, cfg, new SubsystemDiagnosticsConfig(), stateDir,
                new HostHealthStatusInspector(absent, clock),
                new UpsStatusInspector(absent, clock),
                new GatewayTlsCertInspector(absent, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class)
        );

        long baseEpoch = now.minus(Duration.ofDays(10)).getEpochSecond() / 3600L * 3600L;
        List<LaneHourRollup> seed = new ArrayList<>();
        for (int h = 0; h < 48; h++) {
            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = baseEpoch + h * 3600L;
            r.bucketHourUtc = SubsystemHealthModels.hourIso(r.bucketHourEpochSec);
            r.laneUid = "urn:osh:system:lane:ops01";
            r.laneLabel = "Ops-Lane-01";
            r.equipmentFamily = "RAPISCAN_RPM";
            r.occupancyCount = 80;
            r.gammaAlarmCount = 3;
            r.neutronAlarmCount = 1;
            r.gammaAndNeutronAlarmCount = 1;
            r.rpmOfflineSeconds = 12;
            r.cameraOfflineSeconds = 24;
            r.speedSampleCount = 70;
            r.speedAbove8KphCount = 14;
            r.speedModeKph = 8.0;
            seed.add(r);
        }
        upsertAndFlushLanes(mgr.getStore(), seed);

        // 1. ReportCmdType invariants
        assertTrue(ReportCmdType.OPERATIONAL_ANALYTICS.isOperationalAnalytics());
        assertEquals(ReportCmdType.OPERATIONAL_ANALYTICS, ReportCmdType.OPERATIONAL_ANALYTICS_PDF.baseType());
        assertEquals(ReportFormat.PDF, ReportCmdType.OPERATIONAL_ANALYTICS_PDF.defaultFormat());
        assertEquals(ReportFormat.CSV, ReportCmdType.OPERATIONAL_ANALYTICS_CSV.defaultFormat());
        assertEquals(ReportFormat.JSON, ReportCmdType.OPERATIONAL_ANALYTICS_JSON.defaultFormat());
        assertEquals(ReportFormat.XLSX, ReportCmdType.OPERATIONAL_ANALYTICS_XLSX.defaultFormat());

        Instant start = now.minus(Duration.ofDays(30));

        // 2. Streaming PDF (module == null proves zero DuckDB/SQL)
        ByteArrayOutputStream pdfOut = new ByteArrayOutputStream();
        new OperationalAnalyticsReport(pdfOut, start, now, null, ReportFormat.PDF, null, mgr).generate();
        byte[] pdfBytes = pdfOut.toByteArray();
        assertTrue("PDF must be non-trivial", pdfBytes.length > 2_000);
        assertEquals("%PDF-", new String(pdfBytes, 0, 5, StandardCharsets.US_ASCII));

        // 3. Streaming CSV
        ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
        new OperationalAnalyticsReport(csvOut, start, now, null, ReportFormat.CSV, null, mgr).generate();
        String csv = csvOut.toString(StandardCharsets.UTF_8);
        assertTrue(csv.contains("SITE_SUMMARY"));
        assertTrue(csv.contains("SERIES_BUCKET"));
        assertTrue(csv.contains("LANE_SLA"));
        assertTrue(csv.contains("SPEED_BIN"));

        // 4. Streaming JSON
        ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
        new OperationalAnalyticsReport(jsonOut, start, now, null, ReportFormat.JSON, null, mgr).generate();
        JsonObject reportJson = JsonParser.parseString(jsonOut.toString(StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("OPERATIONAL_ANALYTICS", reportJson.get("reportType").getAsString());
        assertTrue(reportJson.has("siteSummary"));
        assertTrue(reportJson.has("series"));
        assertTrue(reportJson.has("shiftHeatmap"));
        assertTrue(reportJson.has("speedDistribution"));
        assertTrue(reportJson.has("lanes"));

        // 5. Streaming XLSX (5 worksheets)
        ByteArrayOutputStream xlsxOut = new ByteArrayOutputStream();
        new OperationalAnalyticsReport(xlsxOut, start, now, null, ReportFormat.XLSX, null, mgr).generate();
        int sheetCount = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(xlsxOut.toByteArray()))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.getName().startsWith("xl/worksheets/sheet")) {
                    sheetCount++;
                }
            }
        }
        assertEquals(5, sheetCount);

        // 6. REST Endpoint RBAC & validation
        ISensorHub hub = stubHub(Map.of(
                "admin", List.of("admin"),
                "operator", List.of("operator"),
                "viewer", List.of("viewer"),
                "svc-fed-hq", List.of("viewer"),
                "guest", List.of("guest")
        ));
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(absent, clock),
                new UpsStatusInspector(absent, clock),
                mgr,
                LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class)
        );

        // 401 unauthenticated
        ResponseCapture unauth = new ResponseCapture();
        invokeGet(servlet, "/operational-analytics", null, Map.of(), unauth);
        assertEquals(401, unauth.status);

        // 403 unrecognized role
        ResponseCapture guestResp = new ResponseCapture();
        invokeGet(servlet, "/operational-analytics", "guest", Map.of(), guestResp);
        assertEquals(403, guestResp.status);

        // 200 viewer & federation service account svc-fed-hq
        for (String user : List.of("viewer", "operator", "admin", "svc-fed-hq")) {
            ResponseCapture ok = new ResponseCapture();
            invokeGet(servlet, "/operational-analytics", user,
                    Map.of("windowDays", "30", "granularity", "auto"), ok);
            assertEquals("User " + user + " must get 200", 200, ok.status);
            assertEquals("no-store", ok.headers.get("Cache-Control"));
            assertEquals("nosniff", ok.headers.get("X-Content-Type-Options"));
            JsonObject payload = JsonParser.parseString(ok.bodyUtf8()).getAsJsonObject();
            assertEquals(1, payload.get("schemaVersion").getAsInt());
            assertEquals("daily", payload.get("granularity").getAsString());
            assertTrue(payload.getAsJsonObject("siteSummary").get("totalOccupancies").getAsLong() > 0);
        }

        // 400 invalid granularity
        ResponseCapture badGran = new ResponseCapture();
        invokeGet(servlet, "/operational-analytics", "viewer", Map.of("granularity", "hourly"), badGran);
        assertEquals(400, badGran.status);

        // 400 start > end
        ResponseCapture badRange = new ResponseCapture();
        invokeGet(servlet, "/operational-analytics", "viewer",
                Map.of("start", "2026-12-10T00:00:00Z", "end", "2026-12-01T00:00:00Z"), badRange);
        assertEquals(400, badRange.status);
    }

    @Test
    public void streamingClosedMonthSummarizerMatchesSummarizeLaneMonthExactlyIncludingDuplicatesAndSkippedFields() throws Exception {
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("streaming-parity").toPath();
        Path lanesDir = stateDir.resolve("subsystem-health").resolve("rollups").resolve("lanes");
        Files.createDirectories(lanesDir);

        // Part A: Clean closed month (2026-10) with heavy non-operational fields, out-of-order hours,
        // exact + legacy modal fallback speeds, >100 kph corrupt modal speed, and all 7 UTC days.
        YearMonth oct = YearMonth.of(2026, 10);
        long octBase = oct.atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
        List<LaneHourRollup> octRaw = new ArrayList<>();
        // Deliberately write later hours first to verify ascending-hour label/family resolution
        for (int h = 191; h >= 0; h--) {
            LaneHourRollup r1 = buildRichRollup(
                    octBase + h * 3600L,
                    "urn:osh:system:lane:p01",
                    h == 191 ? "Lane-P1-Latest" : (h == 50 ? "   " : "Lane-P1-Older"),
                    h == 191 ? "RAPISCAN_RPM" : "GENERIC_RPM",
                    h
            );
            octRaw.add(r1);

            LaneHourRollup r2 = buildRichRollup(
                    octBase + h * 3600L,
                    "urn:osh:system:lane:p02",
                    "Lane-P2",
                    "ASPECT_RPM",
                    h + 7
            );
            // Force pure legacy v4.1 fallback behavior on lane 2 (speedAbove8KphCount == 0)
            r2.speedAbove8KphCount = 0;
            r2.speedModeKph = (h % 3 == 0) ? Double.valueOf(11.5) : ((h % 3 == 1) ? Double.valueOf(6.0) : null);
            // Force out-of-bounds offline clamping (> 3600s) and exclusive-only alarm pattern
            r2.rpmOfflineSeconds = (h % 10 == 0) ? 4200 : 15;
            r2.cameraOfflineSeconds = (h % 12 == 0) ? 3900 : 25;
            r2.gammaAlarmCount = 1;
            r2.neutronAlarmCount = 0;
            r2.gammaAndNeutronAlarmCount = 2;
            octRaw.add(r2);
        }

        List<String> octLines = new ArrayList<>();
        for (LaneHourRollup r : octRaw) {
            octLines.add(SubsystemHealthStore.toCompactShardJson(r));
        }
        // Interleave blank line and explicit JSON null record to verify lenient NDJSON handling
        octLines.add(10, "");
        octLines.add(25, "null");
        writeRawGzipLines(lanesDir.resolve("2026-10.ndjson.gz"), octLines);

        // Part B: Closed month (2026-09) with duplicate (laneUid, bucketHourEpochSec) overrides + malformed line
        YearMonth sep = YearMonth.of(2026, 9);
        long sepBase = sep.atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
        List<LaneHourRollup> sepValidRows = new ArrayList<>();
        List<String> sepLines = new ArrayList<>();

        LaneHourRollup sepInitial = buildRichRollup(sepBase + 3600L, "urn:osh:system:lane:dup1", "OldLabel", "GENERIC_RPM", 1);
        sepInitial.occupancyCount = 50;
        sepInitial.speedSampleCount = 40;
        sepInitial.speedAbove8KphCount = 0;
        sepInitial.speedModeKph = 14.0;
        sepValidRows.add(sepInitial);
        sepLines.add(SubsystemHealthStore.toCompactShardJson(sepInitial));

        // Corrupt JSON line that must be skipped without discarding remaining lines
        sepLines.add("{\"laneUid\":\"urn:osh:system:lane:dup1\",\"occupancyCount\":BROKEN");
        // Trailing garbage line that must also be skipped
        sepLines.add(SubsystemHealthStore.toCompactShardJson(sepInitial) + " TRAILING_GARBAGE");

        // Later duplicate hour overrides earlier row (last-write-wins matching readShard + TreeMap)
        LaneHourRollup sepOverride = buildRichRollup(sepBase + 3600L, "urn:osh:system:lane:dup1", "UpdatedLabel", "RAPISCAN_RPM", 2);
        sepOverride.occupancyCount = 120;
        sepOverride.speedSampleCount = 95;
        sepOverride.speedAbove8KphCount = 19;
        sepOverride.speedModeKph = 7.0;
        sepValidRows.add(sepOverride);
        sepLines.add(SubsystemHealthStore.toCompactShardJson(sepOverride));

        // Second hour initially has a label, then duplicate overrides that latest hour with blank label ->
        // final label must revert to "UpdatedLabel" from hour 1!
        LaneHourRollup sepH2First = buildRichRollup(sepBase + 7200L, "urn:osh:system:lane:dup1", "TransientLabel", "ASPECT_RPM", 3);
        sepValidRows.add(sepH2First);
        sepLines.add(SubsystemHealthStore.toCompactShardJson(sepH2First));

        LaneHourRollup sepH2Override = buildRichRollup(sepBase + 7200L, "urn:osh:system:lane:dup1", "", "", 4);
        sepH2Override.occupancyCount = 33;
        sepValidRows.add(sepH2Override);
        sepLines.add(SubsystemHealthStore.toCompactShardJson(sepH2Override));

        writeRawGzipLines(lanesDir.resolve("2026-09.ndjson.gz"), sepLines);

        SubsystemHealthStore store = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class));
        Map<String, Map<String, LaneMonthOperationalSummary>> streamed =
                store.queryLaneMonthlyOperationalSummaries(sep, oct);

        assertTrue(streamed.containsKey("2026-10"));
        assertTrue(streamed.containsKey("2026-09"));

        Map<String, LaneMonthOperationalSummary> expectedOct =
                OperationalAnalyticsEngine.summarizeLaneMonth("2026-10", groupByLane(octRaw));
        Map<String, LaneMonthOperationalSummary> expectedSep =
                OperationalAnalyticsEngine.summarizeLaneMonth("2026-09", groupByLane(sepValidRows));

        assertOperationalMonthMapsEqual(expectedOct, streamed.get("2026-10"));
        assertOperationalMonthMapsEqual(expectedSep, streamed.get("2026-09"));
        assertEquals("UpdatedLabel", streamed.get("2026-09").get("urn:osh:system:lane:dup1").laneLabel());
        assertEquals("RAPISCAN_RPM", streamed.get("2026-09").get("urn:osh:system:lane:dup1").equipmentFamily());
        assertEquals(2, streamed.get("2026-09").get("urn:osh:system:lane:dup1").hourCount());
        assertEquals(153, streamed.get("2026-09").get("urn:osh:system:lane:dup1").occupancyCount());

        // Part C: Live open month (2026-12) combining disk-only hour, disk+hot overridden hour, and hot-only hour
        YearMonth dec = YearMonth.of(2026, 12);
        long decBase = dec.atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
        LaneHourRollup decDiskOnly = buildRichRollup(decBase, "urn:osh:system:lane:live01", "Live-Old", "GENERIC_RPM", 1);
        decDiskOnly.occupancyCount = 40;
        LaneHourRollup decDiskStale = buildRichRollup(decBase + 3600L, "urn:osh:system:lane:live01", "Live-Stale", "GENERIC_RPM", 2);
        decDiskStale.occupancyCount = 10;
        writeRawGzipLines(lanesDir.resolve("2026-12.ndjson.gz"), List.of(
                SubsystemHealthStore.toCompactShardJson(decDiskOnly),
                SubsystemHealthStore.toCompactShardJson(decDiskStale)
        ));

        LaneHourRollup decHotOverride = buildRichRollup(decBase + 3600L, "urn:osh:system:lane:live01", "Live-Fresh", "RAPISCAN_RPM", 3);
        decHotOverride.occupancyCount = 90;
        LaneHourRollup decHotOnly = buildRichRollup(decBase + 7200L, "urn:osh:system:lane:live01", "Live-Newest", "RAPISCAN_RPM", 4);
        decHotOnly.occupancyCount = 70;
        store.upsertLaneRollup(decHotOverride);
        store.upsertLaneRollup(decHotOnly);

        Map<String, Map<String, LaneMonthOperationalSummary>> liveStreamed =
                store.queryLaneMonthlyOperationalSummaries(dec, dec);
        Map<String, LaneMonthOperationalSummary> expectedDec =
                OperationalAnalyticsEngine.summarizeLaneMonth(
                        "2026-12",
                        groupByLane(List.of(decDiskOnly, decDiskStale, decHotOverride, decHotOnly)));
        assertOperationalMonthMapsEqual(expectedDec, liveStreamed.get("2026-12"));
        assertEquals(3, liveStreamed.get("2026-12").get("urn:osh:system:lane:live01").hourCount());
        assertEquals(200, liveStreamed.get("2026-12").get("urn:osh:system:lane:live01").occupancyCount());
        assertEquals("Live-Newest", liveStreamed.get("2026-12").get("urn:osh:system:lane:live01").laneLabel());
    }

    @Test
    public void streamingSummarizerIgnoresSymlinkShard() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-05T12:00:00Z"), ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("streaming-symlink").toPath();
        Path lanesDir = Files.createDirectories(stateDir.resolve("subsystem-health/rollups/lanes"));
        YearMonth oct = YearMonth.of(2026, 10);
        YearMonth sep = oct.minusMonths(1);
        long octBase = oct.atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
        Path regularShard = lanesDir.resolve("2026-10.ndjson.gz");
        writeRawGzipLines(regularShard, List.of(SubsystemHealthStore.toCompactShardJson(
                buildRichRollup(octBase, "urn:osh:system:lane:p01", "Lane-P1", "RAPISCAN_RPM", 1))));
        long sepBase = sep.atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
        Path outsideShard = stateDir.resolve("outside.ndjson.gz");
        writeRawGzipLines(outsideShard, List.of(SubsystemHealthStore.toCompactShardJson(
                buildRichRollup(sepBase, "urn:osh:system:lane:p01", "Lane-P1", "RAPISCAN_RPM", 1))));
        try {
            Files.createSymbolicLink(lanesDir.resolve("2026-09.ndjson.gz"), outsideShard);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            Assume.assumeNoException("This host does not permit creating test symlinks", unavailable);
        }

        SubsystemHealthStore store = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class));
        var streamed = store.queryLaneMonthlyOperationalSummaries(sep, oct);
        assertTrue(streamed.containsKey("2026-10"));
        assertFalse("Symlink shard must never be read", streamed.containsKey("2026-09"));
    }

    @Test
    public void startupWarmupPopulatesOperationalAnalyticsCacheAsynchronouslyWithoutBlockingStart() throws Exception {
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        Path stateDir = tempFolder.newFolder("ops-async-warmup").toPath();
        Path absent = tempFolder.getRoot().toPath().resolve("absent-warmup");

        // Pre-seed 3 closed monthly shards directly on disk WITHOUT operational-analytics-cache.v1.json.gz
        // (simulating an upgrade from v4.1.3 -> v4.2.0).
        SubsystemHealthStore seeder = new SubsystemHealthStore(
                stateDir, 90, Clock.fixed(now, ZoneOffset.UTC),
                LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class));
        for (YearMonth ym : List.of(YearMonth.of(2026, 9), YearMonth.of(2026, 10), YearMonth.of(2026, 11))) {
            long base = ym.atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
            List<LaneHourRollup> batch = new ArrayList<>();
            for (int h = 0; h < 24; h++) {
                batch.add(buildRichRollup(base + h * 3600L, "urn:osh:system:lane:w01", "WarmLane-1", "RAPISCAN_RPM", h));
            }
            upsertAndFlushLanes(seeder, batch);
        }
        Path cacheFile = stateDir.resolve("subsystem-health")
                .resolve(SubsystemHealthStore.OPERATIONAL_CACHE_FILE_NAME);
        assertFalse("Operational analytics cache must not exist prior to startup warmup", Files.exists(cacheFile));

        Thread callerThread = Thread.currentThread();
        AtomicBoolean armCallerCheck = new AtomicBoolean(false);
        AtomicBoolean ranOnCallerThread = new AtomicBoolean(false);
        CountDownLatch bgEntered = new CountDownLatch(1);
        CountDownLatch releaseBg = new CountDownLatch(1);

        Clock gatedClock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override
            public Instant instant() {
                if (armCallerCheck.get() && Thread.currentThread() == callerThread) {
                    ranOnCallerThread.set(true);
                }
                if ("OSCAR-subsystem-health".equals(Thread.currentThread().getName())
                        && bgEntered.getCount() > 0) {
                    bgEntered.countDown();
                    try {
                        releaseBg.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return now;
            }
        };

        SubsystemDiagnosticsConfig cfg = new SubsystemDiagnosticsConfig();
        cfg.backfillEnabled = false;
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null,
                new OSCARServiceConfig(),
                cfg,
                stateDir,
                new HostHealthStatusInspector(absent, gatedClock),
                new UpsStatusInspector(absent, gatedClock),
                new GatewayTlsCertInspector(absent, gatedClock),
                new EquipmentDiagnosticAdvisorRegistry(),
                gatedClock,
                LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class)
        );
        mgr.setSeasonalTimeZone(ZoneOffset.UTC);

        try {
            armCallerCheck.set(true);
            long t0 = System.nanoTime();
            mgr.start();
            long startElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            armCallerCheck.set(false);

            assertFalse("start() must not run evaluation or warmup synchronously on caller thread",
                    ranOnCallerThread.get());
            assertTrue("start() must return immediately (elapsed=" + startElapsedMs + " ms)",
                    startElapsedMs < 2_000L);
            assertTrue("Background OSCAR-subsystem-health thread must start initial tick promptly",
                    bgEntered.await(5, TimeUnit.SECONDS));
            assertNull("latestEvaluation must still be null while background thread is gated",
                    mgr.latestEvaluation());
            assertFalse("Operational cache must not be written before background warmup runs",
                    Files.exists(cacheFile));

            releaseBg.countDown();

            long deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadlineNs) {
                if (mgr.latestEvaluation() != null
                        && mgr.getStore().operationalCacheDiskWriteCount() >= 1L
                        && Files.exists(cacheFile)) {
                    break;
                }
                Thread.sleep(15L);
            }

            assertNotNull("Initial evaluation must complete asynchronously", mgr.latestEvaluation());
            assertTrue("Startup warmup must persist operational-analytics-cache.v1.json.gz on disk",
                    Files.exists(cacheFile));
            assertEquals("Startup warmup must summarize all 3 closed months once",
                    3L, mgr.getStore().operationalMonthDiskReadCount());
            assertEquals("Startup warmup must persist operational cache in a single batched write",
                    1L, mgr.getStore().operationalCacheDiskWriteCount());

            // Verify a fresh store loaded from disk serves all 3 closed months with 0 shard disk reads
            SubsystemHealthStore reloaded = new SubsystemHealthStore(
                    stateDir, 90, Clock.fixed(now, ZoneOffset.UTC),
                    LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class));
            OperationalAnalyticsSnapshot snap = OperationalAnalyticsEngine.evaluate(
                    reloaded, null, now, 365, "monthly", Set.of(), null, now);
            assertEquals(3, snap.monthsCovered());
            assertEquals("Reloaded store must hit persisted operational cache with 0 shard reads",
                    0L, reloaded.operationalMonthDiskReadCount());
        } finally {
            releaseBg.countDown();
            mgr.requestStop();
            mgr.awaitStop(5, TimeUnit.SECONDS);
        }
    }

    @Test
    public void cold120MonthStreamingBuildAndConcurrentSingleFlightRunFastWithZeroDuplicateParses() throws Exception {
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("cold-120m-stream").toPath();
        Path lanesDir = stateDir.resolve("subsystem-health").resolve("rollups").resolve("lanes");
        Files.createDirectories(lanesDir);

        // Seed 120 closed months (2016-12 .. 2026-11) x 10 lanes x 72 hours = 86,400 rich JSON rows
        // (with 4-channel gamma/neutron arrays and faultTicks) WITHOUT operational-analytics-cache.v1.json.gz.
        YearMonth startYm = YearMonth.of(2016, 12);
        int months = 120;
        int laneCount = 10;
        int hoursPerMonth = 72;
        for (int m = 0; m < months; m++) {
            YearMonth ym = startYm.plusMonths(m);
            long base = ym.atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
            List<String> lines = new ArrayList<>(laneCount * hoursPerMonth);
            for (int l = 0; l < laneCount; l++) {
                String uid = String.format("urn:osh:system:lane:f%02d", l + 1);
                String label = String.format("Lane-%02d", l + 1);
                for (int h = 0; h < hoursPerMonth; h++) {
                    LaneHourRollup r = buildRichRollup(base + h * 3600L, uid, label, "RAPISCAN_RPM", h);
                    r.occupancyCount = 100;
                    r.gammaAlarmCount = 4;
                    r.neutronAlarmCount = 2;
                    r.gammaAndNeutronAlarmCount = 1;
                    lines.add(SubsystemHealthStore.toCompactShardJson(r));
                }
            }
            writeRawGzipLines(lanesDir.resolve(ym + ".ndjson.gz"), lines);
        }

        SubsystemHealthStore coldStore = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class));
        assertFalse(Files.exists(coldStore.operationalCacheFile()));

        // Fire two simultaneous cold 120-month queries to verify single-flight deduplication and cold latency.
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            long t0 = System.nanoTime();
            Future<Map<String, Map<String, LaneMonthOperationalSummary>>> f1 = pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return coldStore.queryLaneMonthlyOperationalSummaries(null, null);
            });
            Future<Map<String, Map<String, LaneMonthOperationalSummary>>> f2 = pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return coldStore.queryLaneMonthlyOperationalSummaries(null, null);
            });
            Map<String, Map<String, LaneMonthOperationalSummary>> res1 = f1.get(30, TimeUnit.SECONDS);
            Map<String, Map<String, LaneMonthOperationalSummary>> res2 = f2.get(30, TimeUnit.SECONDS);
            long coldElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

            assertEquals(months, res1.size());
            assertEquals(months, res2.size());
            assertEquals("Single-flight per-month locks must prevent concurrent callers from parsing any shard twice",
                    (long) months, coldStore.operationalMonthDiskReadCount());
            assertTrue("Cold 120-month streaming build took " + coldElapsedMs + " ms (expected < 10000 ms)",
                    coldElapsedMs < 10_000L);
            assertTrue("Operational analytics cache file must be persisted after cold build",
                    Files.exists(coldStore.operationalCacheFile()));

            long totalOcc1 = 0L;
            long totalOcc2 = 0L;
            for (Map<String, LaneMonthOperationalSummary> laneMap : res1.values()) {
                for (LaneMonthOperationalSummary s : laneMap.values()) {
                    totalOcc1 += s.occupancyCount();
                }
            }
            for (Map<String, LaneMonthOperationalSummary> laneMap : res2.values()) {
                for (LaneMonthOperationalSummary s : laneMap.values()) {
                    totalOcc2 += s.occupancyCount();
                }
            }
            long expectedOcc = (long) months * laneCount * hoursPerMonth * 100L;
            assertEquals(expectedOcc, totalOcc1);
            assertEquals(expectedOcc, totalOcc2);

            // Follow-up warm query performs 0 additional shard reads
            long readsBefore = coldStore.operationalMonthDiskReadCount();
            OperationalAnalyticsSnapshot warmSnap = OperationalAnalyticsEngine.evaluate(
                    coldStore, null, now, 3650, "auto", Set.of(), null, now);
            assertEquals(readsBefore, coldStore.operationalMonthDiskReadCount());
            assertEquals(months, warmSnap.monthsCovered());
            assertEquals(expectedOcc, warmSnap.siteSummary().totalOccupancies());
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    public void explicitMidnightBoundaryExcludesNextMonthAndTrimsPartialEdgeMonthsWithoutAffectingSlidingCache() throws Exception {
        Instant now = Instant.parse("2026-06-15T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("explicit-boundary-ops").toPath();
        SubsystemHealthStore store = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class));

        // Seed 37 closed months: 2023-01 through 2026-01 (48 hours on day 1-2 of each month, 100 occ/hr)
        YearMonth firstYm = YearMonth.of(2023, 1);
        for (int m = 0; m < 37; m++) {
            YearMonth ym = firstYm.plusMonths(m);
            long baseEpoch = ym.atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
            List<LaneHourRollup> batch = new ArrayList<>();
            for (int h = 0; h < 48; h++) {
                LaneHourRollup r = new LaneHourRollup();
                r.bucketHourEpochSec = baseEpoch + h * 3600L;
                r.bucketHourUtc = SubsystemHealthModels.hourIso(r.bucketHourEpochSec);
                r.laneUid = "urn:osh:system:lane:b01";
                r.laneLabel = "Lane-B01";
                r.equipmentFamily = "RAPISCAN_RPM";
                r.occupancyCount = 100;
                r.gammaAlarmCount = 2;
                r.speedSampleCount = 50;
                r.speedAbove8KphCount = 5;
                r.speedModeKph = 7.0;
                batch.add(r);
            }
            upsertAndFlushLanes(store, batch);
        }

        // Warm closed-month cache once, then reload cold store
        OperationalAnalyticsEngine.evaluate(store, null, now, 3650, "monthly", Set.of(), null, now);
        SubsystemHealthStore reloaded = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class));

        // 1. Sliding window (startUtc == null) MUST still do 0 shard disk reads
        OperationalAnalyticsSnapshot sliding = OperationalAnalyticsEngine.evaluate(
                reloaded, null, now, 3650, "monthly", Set.of(), null, now);
        assertEquals(0L, reloaded.operationalMonthDiskReadCount());
        assertEquals(37, sliding.monthsCovered());

        // 2. Exact UTC midnight exclusive end [2023-01-01T00:00:00Z, 2026-01-01T00:00:00Z) MUST exclude 2026-01
        Instant start2023 = Instant.parse("2023-01-01T00:00:00Z");
        Instant end2026Midnight = Instant.parse("2026-01-01T00:00:00Z");
        assertEquals(36, OperationalAnalyticsEngine.countRequestedUtcMonths(start2023, end2026Midnight));
        OperationalAnalyticsSnapshot exact3yr = OperationalAnalyticsEngine.evaluate(
                reloaded, start2023, end2026Midnight, 365, "monthly", Set.of(), null, now);
        assertEquals(36, exact3yr.monthsCovered());
        assertEquals("2023-01", exact3yr.series().get(0).bucketKey());
        assertEquals("2025-12", exact3yr.series().get(exact3yr.series().size() - 1).bucketKey());
        assertEquals(36L * 48L * 100L, exact3yr.siteSummary().totalOccupancies());

        // 3. Explicit custom window spilling 5 hours into 2026-01 trims 2026-01 to hours 00..04 (500 occ, NOT 4,800!)
        Instant startEstMidnight = Instant.parse("2023-01-01T05:00:00Z");
        Instant endEstYearEnd = Instant.parse("2026-01-01T04:59:22Z");
        OperationalAnalyticsSnapshot trimmed = OperationalAnalyticsEngine.evaluate(
                reloaded, startEstMidnight, endEstYearEnd, 365, "monthly", Set.of(), null, now);
        assertEquals(37, trimmed.monthsCovered());
        // 2023-01 trimmed from 48h -> 43h (hours 05..47), 35 full interior months * 48h, 2026-01 trimmed to 5h (hours 00..04)
        long expectedTrimmedOcc = (43L + 35L * 48L + 5L) * 100L;
        assertEquals(expectedTrimmedOcc, trimmed.siteSummary().totalOccupancies());
        assertEquals(500L, trimmed.series().get(trimmed.series().size() - 1).occupancies());
    }

    @Test
    public void operationalAnalyticsPdfShowsPartialCoverageWarningAndFriendlyLabelsWhilePreservingJsonEnum() throws Exception {
        Instant now = Instant.parse("2026-06-15T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("ops-pdf-warning").toPath();
        Path absent = tempFolder.getRoot().toPath().resolve("absent");

        OSCARServiceConfig cfg = new OSCARServiceConfig();
        cfg.nodeId = "default";
        cfg.nodeName = "Oak Ridge North Portal";
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, cfg, new SubsystemDiagnosticsConfig(), stateDir,
                new HostHealthStatusInspector(absent, clock),
                new UpsStatusInspector(absent, clock),
                new GatewayTlsCertInspector(absent, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(OperationalAnalyticsEngineTest.class)
        );

        // Seed only 2 months (2025-11 and 2025-12) for a requested 12-month window (2025-01..2025-12)
        for (YearMonth ym : List.of(YearMonth.of(2025, 11), YearMonth.of(2025, 12))) {
            long base = ym.atDay(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
            List<LaneHourRollup> batch = new ArrayList<>();
            for (int h = 0; h < 24; h++) {
                LaneHourRollup r = new LaneHourRollup();
                r.bucketHourEpochSec = base + h * 3600L;
                r.bucketHourUtc = SubsystemHealthModels.hourIso(r.bucketHourEpochSec);
                r.laneUid = "urn:osh:system:lane:l01";
                r.laneLabel = "Lane-01";
                r.equipmentFamily = "RAPISCAN_RPM";
                r.occupancyCount = 1200;
                r.gammaAlarmCount = 90;
                r.neutronAlarmCount = 12;
                r.gammaAndNeutronAlarmCount = 4;
                r.speedSampleCount = 1000;
                r.speedAbove8KphCount = 120;
                r.speedModeKph = 7.0;
                batch.add(r);
            }
            upsertAndFlushLanes(mgr.getStore(), batch);
        }

        Instant reqStart = Instant.parse("2025-01-01T00:00:00Z");
        Instant reqEnd = Instant.parse("2026-01-01T00:00:00Z");

        // 1. Partial-coverage PDF via SubsystemHealthManager (2 of 12 requested months)
        ByteArrayOutputStream partialPdfOut = new ByteArrayOutputStream();
        new OperationalAnalyticsReport(partialPdfOut, reqStart, reqEnd, null, ReportFormat.PDF, null, mgr).generate();
        try (PDDocument doc = Loader.loadPDF(partialPdfOut.toByteArray())) {
            String pdfText = new PDFTextStripper().getText(doc);
            assertTrue("PDF must display partial coverage notice when monthsCovered < requestedMonths",
                    pdfText.contains("Partial Window Coverage Notice"));
            assertTrue("PDF must cite covered span and month ratio",
                    pdfText.contains("2 of 12") && pdfText.contains("2025-11 to 2025-12"));
            assertTrue("PDF must display friendly site name", pdfText.contains("Oak Ridge North Portal"));
            assertTrue("PDF must show human-readable speed method", pdfText.contains("Exact sample count"));
            assertFalse("PDF must not leak raw enum name", pdfText.contains("EXACT_SAMPLE_COUNT"));
            assertFalse("PDF must not leak internal DuckDB jargon", pdfText.contains("zero DuckDB scans"));
            assertFalse("PDF must not leak internal O(1) jargon", pdfText.contains("O(1)"));
        }

        // 2. Active RUNNING backfill warning callout rendered directly from evaluated snapshot
        BackfillStatus running = new BackfillStatus();
        running.state = SubsystemHealthModels.BackfillState.RUNNING.name();
        running.monthsCompleted = 18;
        running.monthsTotal = 120;
        running.currentMonth = "2025-10";
        OperationalAnalyticsSnapshot runningSnap = OperationalAnalyticsEngine.evaluate(
                mgr.getStore(), reqStart, reqEnd, 365, "monthly", Set.of(), running, now);
        ByteArrayOutputStream runningPdfOut = new ByteArrayOutputStream();
        OperationalAnalyticsReport.writePdfSnapshot(runningPdfOut, runningSnap, "Oak Ridge North Portal", null);
        try (PDDocument doc = Loader.loadPDF(runningPdfOut.toByteArray())) {
            String pdfText = new PDFTextStripper().getText(doc);
            assertTrue("PDF must display active backfill warning",
                    pdfText.contains("Historical Archive Backfill In Progress"));
            assertTrue("PDF must cite indexed months, currentMonth, and covered span",
                    pdfText.contains("18 of 120") && pdfText.contains("2025-10")
                            && pdfText.contains("2025-11 to 2025-12") && pdfText.contains("2 of 12"));
        }

        // 3. JSON/CSV contracts MUST preserve raw speedComplianceMethod enum unchanged
        ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
        new OperationalAnalyticsReport(jsonOut, reqStart, reqEnd, null, ReportFormat.JSON, null, mgr).generate();
        JsonObject json = JsonParser.parseString(jsonOut.toString(StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(OperationalAnalyticsEngine.SPEED_METHOD_EXACT,
                json.getAsJsonObject("siteSummary").get("speedComplianceMethod").getAsString());
    }

    private static LaneHourRollup buildRichRollup(
            long epochSec,
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            int seed
    ) {
        LaneHourRollup r = new LaneHourRollup();
        r.bucketHourEpochSec = epochSec;
        r.bucketHourUtc = SubsystemHealthModels.hourIso(epochSec);
        r.laneUid = laneUid;
        r.laneLabel = laneLabel;
        r.equipmentFamily = equipmentFamily;
        r.driverModel = "Rapiscan-TSA-v4";
        r.operationalView = "PRIMARY_CARGO";

        // Heavy non-operational fields that streaming JsonReader must skip cleanly via skipValue()
        r.gammaSampleCount = 3600;
        r.gammaBgMean = 145.25 + (seed % 11);
        r.gammaBgP50 = 144.8;
        r.gammaBgP95 = 152.1;
        r.gammaBgMin = 138.0;
        r.gammaBgMax = 160.4;
        r.gammaBgVariance = 12.7;
        r.gammaFanoRatio = 1.04;
        r.gammaChannelMeans = new double[]{36.1, 36.4, 36.2, 36.5};
        r.gammaChannelMin = new double[]{32.0, 32.5, 31.8, 32.1};
        r.gammaChannelMax = new double[]{41.2, 41.9, 40.7, 42.0};
        r.gammaChannelFano = new double[]{1.02, 1.05, 1.01, 1.03};
        r.gammaChannelBidirectionalSpikes = new int[]{seed % 2, 0, 1, 0};
        r.neutronSampleCount = 3600;
        r.neutronBgMean = 1.85;
        r.neutronBgP50 = 1.80;
        r.neutronBgP95 = 2.40;
        r.neutronBgMax = 3.10;
        r.neutronBgVariance = 0.42;
        r.neutronFanoRatio = 1.01;
        r.neutronChannelMeans = new double[]{0.45, 0.48, 0.46, 0.46};
        r.neutronChannelMax = new double[]{1.2, 1.5, 1.1, 1.3};
        r.neutronChannelSpikes = new int[]{0, seed % 3 == 0 ? 1 : 0, 0, 0};
        r.latestDetectorMask = "1111";
        r.setupChangeSummary = "SG1 nominal";
        r.controllerClockSkewMinutes = 0.2;
        r.nightLowLumaPct = 12.5;
        r.ocrAttemptCount = 40;
        r.ocrSuccessCount = 38;
        r.ocrConfidenceP50 = 0.94;
        r.webrelayErrorCount = seed % 5 == 0 ? 1 : 0;
        r.faultTicks = List.of(
                new FaultTick(SubsystemHealthModels.hourIso(epochSec), "GAMMA_HIGH", "ADVISORY"),
                new FaultTick(SubsystemHealthModels.hourIso(epochSec), "GHOST_OCC", "ADVISORY")
        );

        // Operational fields verified for exact parity
        r.occupancyCount = 60 + (seed % 45);
        r.gammaAlarmCount = 3 + (seed % 3);
        r.neutronAlarmCount = 1 + (seed % 2);
        r.gammaAndNeutronAlarmCount = (seed % 4 == 0) ? 1 : 0;
        r.ghostOccupancyLt1s = seed % 4;
        r.gammaHighCount = seed % 3;
        r.gammaLowCount = seed % 5 == 0 ? 1 : 0;
        r.neutronHighCount = seed % 7 == 0 ? 1 : 0;
        r.tamperTransitionCount = seed % 6 == 0 ? 1 : 0;
        r.rpmOfflineSeconds = (seed % 9) * 10;
        r.cameraOfflineSeconds = (seed % 11) * 12;
        r.rpmDisconnectCount = seed % 9 == 0 ? 1 : 0;
        r.cameraDisconnectCount = seed % 11 == 0 ? 2 : 0;
        r.speedSampleCount = 50 + (seed % 30);
        r.speedMissingOrZero = seed % 8;
        r.speedArtifactGt100Count = seed % 6;
        if (seed % 5 == 0) {
            // Legacy v4.1 fallback bucket (exact count == 0, modal > 8 kph)
            r.speedAbove8KphCount = 0;
            r.speedModeKph = 10.5;
        } else if (seed % 17 == 0) {
            // Out-of-range corrupt modal speed (> 100 kph) must be excluded from speed histogram
            r.speedAbove8KphCount = 5;
            r.speedModeKph = 145.0;
        } else {
            r.speedAbove8KphCount = 8 + (seed % 10);
            r.speedModeKph = 5.0 + (seed % 9);
        }
        return r;
    }

    private static void writeRawGzipLines(Path target, List<String> lines) throws Exception {
        Files.createDirectories(target.getParent());
        try (var gzOut = new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(target), 32_768));
             var writer = new BufferedWriter(new OutputStreamWriter(gzOut, StandardCharsets.UTF_8))) {
            for (String line : lines) {
                writer.write(line);
                writer.write('\n');
            }
            writer.flush();
            gzOut.finish();
        }
    }

    private static Map<String, List<LaneHourRollup>> groupByLane(List<LaneHourRollup> rows) {
        Map<String, List<LaneHourRollup>> grouped = new LinkedHashMap<>();
        for (LaneHourRollup r : rows) {
            if (r != null && r.laneUid != null && !r.laneUid.isBlank()) {
                grouped.computeIfAbsent(r.laneUid, k -> new ArrayList<>()).add(r);
            }
        }
        return grouped;
    }

    private static void assertOperationalMonthMapsEqual(
            Map<String, LaneMonthOperationalSummary> expected,
            Map<String, LaneMonthOperationalSummary> actual
    ) {
        assertNotNull(expected);
        assertNotNull(actual);
        assertEquals(expected.keySet(), actual.keySet());
        for (String laneUid : expected.keySet()) {
            LaneMonthOperationalSummary e = expected.get(laneUid);
            LaneMonthOperationalSummary a = actual.get(laneUid);
            assertNotNull("Missing summary for lane " + laneUid, a);
            assertEquals(e.monthKey(), a.monthKey());
            assertEquals(e.laneUid(), a.laneUid());
            assertEquals(e.laneLabel(), a.laneLabel());
            assertEquals(e.equipmentFamily(), a.equipmentFamily());
            assertEquals(e.hourCount(), a.hourCount());
            assertEquals(e.occupancyCount(), a.occupancyCount());
            assertEquals(e.gammaAlarmCount(), a.gammaAlarmCount());
            assertEquals(e.neutronAlarmCount(), a.neutronAlarmCount());
            assertEquals(e.gammaAndNeutronAlarmCount(), a.gammaAndNeutronAlarmCount());
            assertEquals(e.ghostOccupancyLt1s(), a.ghostOccupancyLt1s());
            assertEquals(e.gammaHighCount(), a.gammaHighCount());
            assertEquals(e.gammaLowCount(), a.gammaLowCount());
            assertEquals(e.neutronHighCount(), a.neutronHighCount());
            assertEquals(e.tamperTransitionCount(), a.tamperTransitionCount());
            assertEquals(e.rpmOfflineSeconds(), a.rpmOfflineSeconds());
            assertEquals(e.cameraOfflineSeconds(), a.cameraOfflineSeconds());
            assertEquals(e.rpmDisconnectCount(), a.rpmDisconnectCount());
            assertEquals(e.cameraDisconnectCount(), a.cameraDisconnectCount());
            assertEquals(e.speedSampleCount(), a.speedSampleCount());
            assertEquals(e.speedMissingOrZero(), a.speedMissingOrZero());
            assertEquals(e.speedArtifactGt100Count(), a.speedArtifactGt100Count());
            assertEquals(e.speedAbove8KphCount(), a.speedAbove8KphCount());
            assertEquals(e.speedModalAbove8KphSampleCount(), a.speedModalAbove8KphSampleCount());
            assertEquals(e.speedLegacyFallbackAbove8KphCount(), a.speedLegacyFallbackAbove8KphCount());
            assertEquals(e.speedExactBucketCount(), a.speedExactBucketCount());
            assertEquals(e.speedLegacyFallbackBucketCount(), a.speedLegacyFallbackBucketCount());
            assertEquals(e.speedModeHistogram(), a.speedModeHistogram());
            assertArrayEquals(e.dowHourOccupancies(), a.dowHourOccupancies());
            assertArrayEquals(e.dowHourAlarms(), a.dowHourAlarms());
        }
    }

    private static void upsertAndFlushLanes(SubsystemHealthStore store, List<LaneHourRollup> list) throws Exception {
        for (LaneHourRollup r : list) {
            store.upsertLaneRollup(r);
        }
        store.flushDirtyRollups();
    }

    private static ISensorHub stubHub(Map<String, List<String>> rolesByUser) {
        ISecurityManager sec = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> {
                    if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1) {
                        String u = String.valueOf(args[0]);
                        List<String> roles = rolesByUser.get(u);
                        if (roles == null) return null;
                        return (IUserInfo) Proxy.newProxyInstance(
                                IUserInfo.class.getClassLoader(),
                                new Class<?>[]{IUserInfo.class},
                                (up, um, ua) -> switch (um.getName()) {
                                    case "getId" -> u;
                                    case "getRoles" -> (Collection<String>) roles;
                                    default -> null;
                                });
                    }
                    return null;
                });
        return (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> "getSecurityManager".equals(method.getName()) ? sec : null);
    }

    private static final class ResponseCapture {
        int status = 200;
        final Map<String, String> headers = new HashMap<>();
        final ByteArrayOutputStream body = new ByteArrayOutputStream();

        String bodyUtf8() {
            return body.toString(StandardCharsets.UTF_8);
        }

        HttpServletResponse proxy() {
            return (HttpServletResponse) Proxy.newProxyInstance(
                    HttpServletResponse.class.getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setStatus" -> { status = (Integer) args[0]; yield null; }
                        case "setHeader", "addHeader" -> { headers.put(String.valueOf(args[0]), String.valueOf(args[1])); yield null; }
                        case "setContentType" -> { headers.put("Content-Type", String.valueOf(args[0])); yield null; }
                        case "setContentLength" -> null;
                        case "getOutputStream" -> new ServletOutputStream() {
                            @Override public boolean isReady() { return true; }
                            @Override public void setWriteListener(WriteListener writeListener) {}
                            @Override public void write(int b) { body.write(b); }
                        };
                        default -> null;
                    });
        }
    }

    private static void invokeGet(
            SystemDiagnosticsServlet servlet,
            String pathInfo,
            String user,
            Map<String, String> params,
            ResponseCapture capture
    ) throws Exception {
        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMethod" -> "GET";
                    case "getPathInfo" -> pathInfo;
                    case "getRequestURI" -> "/sensorhub/oscar/diagnostics" + pathInfo;
                    case "getRemoteUser" -> user;
                    case "getUserPrincipal" -> user == null ? null : (Principal) () -> user;
                    case "getParameter" -> params.get(String.valueOf(args[0]));
                    case "getParameterValues" -> {
                        String v = params.get(String.valueOf(args[0]));
                        yield v == null ? null : new String[]{v};
                    }
                    case "isUserInRole" -> false;
                    default -> null;
                });
        servlet.service(req, capture.proxy());
    }
}
