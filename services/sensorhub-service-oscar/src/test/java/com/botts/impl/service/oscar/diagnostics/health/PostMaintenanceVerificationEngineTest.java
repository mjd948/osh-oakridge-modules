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
import com.botts.impl.service.oscar.diagnostics.health.PostMaintenanceVerificationEngine.PostMaintenanceVerification;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AnnotationScopeType;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceAnnotation;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceCategory;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.reports.helpers.ReportFormat;
import com.botts.impl.service.oscar.reports.types.SubsystemHealthReport;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests for {@link PostMaintenanceVerificationEngine}, REST verification attachments on
 * {@code /subsystems} and {@code /service-annotations/verifications}, and Post-Maintenance
 * Verification output in {@link SubsystemHealthReport} (PDF/CSV/JSON/XLSX).
 */
public class PostMaintenanceVerificationEngineTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void evaluatesAllFiveVerificationStatusesOnLaneScope() throws Exception {
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("pmv-statuses").toPath();
        SubsystemHealthStore store = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(PostMaintenanceVerificationEngineTest.class));

        Instant serviceDone = now.minus(Duration.ofDays(8)); // full 7d post window completed
        Instant serviceRecent = now.minus(Duration.ofDays(2)); // 2d elapsed -> PENDING_POST_WINDOW

        List<LaneHourRollup> rollups = new ArrayList<>();
        // Lane A: VERIFIED_IMPROVED (diurnal gamma swing 32% pre -> 3% post)
        seedLaneDiurnalWindow(rollups, "urn:osh:system:lane:a", "Lane-A", serviceDone, 32.0, 3.0);
        // Lane B: UNCHANGED_ESCALATE (diurnal gamma swing 30% pre -> 29% post)
        seedLaneDiurnalWindow(rollups, "urn:osh:system:lane:b", "Lane-B", serviceDone, 30.0, 29.0);
        // Lane C: WORSENED_ESCALATE (diurnal gamma swing 22% pre -> 38% post)
        seedLaneDiurnalWindow(rollups, "urn:osh:system:lane:c", "Lane-C", serviceDone, 22.0, 38.0);
        // Lane D: PENDING_POST_WINDOW (2 days elapsed, interim telemetry improved 30% -> 5%)
        seedLaneDiurnalWindow(rollups, "urn:osh:system:lane:d", "Lane-D", serviceRecent, 30.0, 5.0, 168, 48);
        // Lane E: INSUFFICIENT_DATA (only 2 pre hours and 2 post hours)
        seedLaneDiurnalWindow(rollups, "urn:osh:system:lane:e", "Lane-E", serviceDone, 25.0, 5.0, 2, 2);

        upsertAndFlushLanes(store, rollups);

        ServiceAnnotation annA = makeAnnotation("ann-a", "LANE", "urn:osh:system:lane:a", "Lane-A", serviceDone);
        ServiceAnnotation annB = makeAnnotation("ann-b", "LANE", "urn:osh:system:lane:b", "Lane-B", serviceDone);
        ServiceAnnotation annC = makeAnnotation("ann-c", "LANE", "urn:osh:system:lane:c", "Lane-C", serviceDone);
        ServiceAnnotation annD = makeAnnotation("ann-d", "LANE", "urn:osh:system:lane:d", "Lane-D", serviceRecent);
        ServiceAnnotation annE = makeAnnotation("ann-e", "LANE", "urn:osh:system:lane:e", "Lane-E", serviceDone);

        Map<String, PostMaintenanceVerification> res = PostMaintenanceVerificationEngine.evaluateAllByAnnotationId(
                store, List.of(annA, annB, annC, annD, annE), List.of(), now);

        // 1. VERIFIED_IMPROVED
        PostMaintenanceVerification vA = res.get("ann-a");
        assertNotNull(vA);
        assertEquals(PostMaintenanceVerificationEngine.STATUS_VERIFIED_IMPROVED, vA.status());
        assertTrue(vA.improved());
        assertFalse(vA.escalateRecommended());
        assertNotNull(vA.deltaPct());
        assertTrue("Expected significant reduction, got " + vA.deltaPct(), vA.deltaPct() < -50.0);

        // 2. UNCHANGED_ESCALATE
        PostMaintenanceVerification vB = res.get("ann-b");
        assertNotNull(vB);
        assertEquals(PostMaintenanceVerificationEngine.STATUS_UNCHANGED_ESCALATE, vB.status());
        assertFalse(vB.improved());
        assertTrue(vB.escalateRecommended());

        // 3. WORSENED_ESCALATE
        PostMaintenanceVerification vC = res.get("ann-c");
        assertNotNull(vC);
        assertEquals(PostMaintenanceVerificationEngine.STATUS_WORSENED_ESCALATE, vC.status());
        assertFalse(vC.improved());
        assertTrue(vC.escalateRecommended());
        assertTrue("Expected positive worsening delta, got " + vC.deltaPct(), vC.deltaPct() > 20.0);

        // 4. PENDING_POST_WINDOW (still carries interim metricDeltas!)
        PostMaintenanceVerification vD = res.get("ann-d");
        assertNotNull(vD);
        assertEquals(PostMaintenanceVerificationEngine.STATUS_PENDING_POST_WINDOW, vD.status());
        assertFalse(vD.escalateRecommended());
        assertFalse("Pending verification should still include interim metric deltas", vD.metricDeltas().isEmpty());
        assertTrue(vD.daysElapsedSinceService() >= 1.9 && vD.daysElapsedSinceService() <= 2.1);

        // 5. INSUFFICIENT_DATA
        PostMaintenanceVerification vE = res.get("ann-e");
        assertNotNull(vE);
        assertEquals(PostMaintenanceVerificationEngine.STATUS_INSUFFICIENT_DATA, vE.status());
        assertFalse(vE.improved());
        assertFalse(vE.escalateRecommended());
    }

    @Test
    public void evaluatesMobileHostAndNetworkScopesAccurately() throws Exception {
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("pmv-scopes").toPath();
        SubsystemHealthStore store = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(PostMaintenanceVerificationEngineTest.class));

        Instant serviceTime = now.minus(Duration.ofDays(8));
        long serviceEpoch = serviceTime.getEpochSecond() / 3600L * 3600L;

        // MOBILE scope: cold-start stabilization improves 420s -> 140s and runtime improves 300m -> 540m
        List<MobileHourRollup> mobileRollups = new ArrayList<>();
        for (int h = -168; h < 168; h++) {
            boolean post = h >= 0;
            MobileHourRollup m = new MobileHourRollup();
            m.bucketHourEpochSec = serviceEpoch + h * 3600L;
            m.bucketHourUtc = SubsystemHealthModels.hourIso(m.bucketHourEpochSec);
            m.deviceUid = "urn:osh:system:mobile:rs350-01";
            m.label = "RS350-Unit-01";
            m.deviceModel = "RS350";
            m.firmwareVersion = "2.5.0";
            m.coldStartStabP95Sec = post ? 140.0 : 420.0;
            m.estimatedFullRuntimeMin = post ? 540.0 : 300.0;
            m.k40PeakDriftPct = post ? 0.4 : 2.8;
            m.energyResolutionFwhmPct = post ? 7.2 : 10.8;
            m.stabilizationLockLossCount = post ? 0 : 1;
            mobileRollups.add(m);
        }
        for (MobileHourRollup m : mobileRollups) {
            store.upsertMobileRollup(m);
        }

        // HOST scope: UPS battery replaced -> full-charge runtime rises 18m -> 54m, UPS power events drop
        List<HostHourRollup> hostRollups = new ArrayList<>();
        for (int h = -168; h < 168; h++) {
            boolean post = h >= 0;
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = serviceEpoch + h * 3600L;
            hr.bucketHourUtc = SubsystemHealthModels.hourIso(hr.bucketHourEpochSec);
            hr.upsFullChargeRuntimeMin = post ? 54.0 : 18.0;
            hr.upsOnBatteryEvents = (!post && (h % 24 == 0)) ? 1 : 0;
            hr.cpuTempCMax = post ? 56.0 : 78.0;
            hr.nvmeTempCMax = post ? 40.0 : 52.0;
            hr.nicRxTxErrorsDelta = post ? 0L : 25L;
            hostRollups.add(hr);
        }
        for (HostHourRollup hr : hostRollups) {
            store.upsertHostRollup(hr);
        }

        // NETWORK scope: switch replacement eliminates multi-lane disconnects & offline minutes
        List<LaneHourRollup> netLanes = new ArrayList<>();
        for (int laneIdx = 1; laneIdx <= 3; laneIdx++) {
            for (int h = -168; h < 168; h++) {
                boolean post = h >= 0;
                LaneHourRollup r = new LaneHourRollup();
                r.bucketHourEpochSec = serviceEpoch + h * 3600L;
                r.bucketHourUtc = SubsystemHealthModels.hourIso(r.bucketHourEpochSec);
                r.laneUid = "urn:osh:system:lane:net0" + laneIdx;
                r.laneLabel = "Net-Lane-0" + laneIdx;
                r.rpmDisconnectCount = (!post && (h % 12 == 0)) ? 2 : 0;
                r.rpmOfflineSeconds = (!post && (h % 12 == 0)) ? 300 : 0;
                netLanes.add(r);
            }
        }
        upsertAndFlushLanes(store, netLanes);

        ServiceAnnotation annMobile = makeAnnotation("ann-mob", "MOBILE", "urn:osh:system:mobile:rs350-01", "RS350-Unit-01", serviceTime);
        ServiceAnnotation annHost = makeAnnotation("ann-host", "HOST", "host-server", "OSCAR Host", serviceTime);
        ServiceAnnotation annNet = makeAnnotation("ann-net", "NETWORK", "site-network", "Core Switch", serviceTime);

        Map<String, PostMaintenanceVerification> res = PostMaintenanceVerificationEngine.evaluateAllByAnnotationId(
                store, List.of(annMobile, annHost, annNet), List.of(), now);

        assertEquals(PostMaintenanceVerificationEngine.STATUS_VERIFIED_IMPROVED, res.get("ann-mob").status());
        assertTrue(res.get("ann-mob").improved());
        assertEquals(PostMaintenanceVerificationEngine.STATUS_VERIFIED_IMPROVED, res.get("ann-host").status());
        assertTrue(res.get("ann-host").improved());
        assertEquals(PostMaintenanceVerificationEngine.STATUS_VERIFIED_IMPROVED, res.get("ann-net").status());
        assertTrue(res.get("ann-net").improved());
    }

    @Test
    public void attachesVerificationsToSubsystemsEndpointVerificationsEndpointAndAllReportFormats() throws Exception {
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("pmv-e2e").toPath();
        Path absent = tempFolder.getRoot().toPath().resolve("absent");

        OSCARServiceConfig cfg = new OSCARServiceConfig();
        cfg.nodeId = "PORT-PMV-01";
        cfg.nodeName = "Port PMV Terminal";
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, cfg, new SubsystemDiagnosticsConfig(), stateDir,
                new HostHealthStatusInspector(absent, clock),
                new UpsStatusInspector(absent, clock),
                new GatewayTlsCertInspector(absent, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(PostMaintenanceVerificationEngineTest.class)
        );

        // Seed 16 days: 8d pre-service + 8d post-service where diurnal oscillation persists (UNCHANGED_ESCALATE)
        // so an active DIAG-GAMMA-DIURNAL indicator exists AND pairs with the technician annotation!
        Instant serviceTime = now.minus(Duration.ofDays(8));
        List<LaneHourRollup> rollups = new ArrayList<>();
        seedLaneDiurnalWindow(rollups, "urn:osh:system:lane:pmv01", "PMV-Lane-01", serviceTime, 30.0, 29.0);
        // Clean sibling peers so peer baseline stays flat
        seedLaneDiurnalWindow(rollups, "urn:osh:system:lane:pmv02", "PMV-Lane-02", serviceTime, 2.0, 2.0);
        seedLaneDiurnalWindow(rollups, "urn:osh:system:lane:pmv03", "PMV-Lane-03", serviceTime, 2.0, 2.0);
        seedLaneDiurnalWindow(rollups, "urn:osh:system:lane:pmv04", "PMV-Lane-04", serviceTime, 2.0, 2.0);
        upsertAndFlushLanes(mgr.getStore(), rollups);
        mgr.evaluateAndFlushNow();

        // Find active indicator on PMV-Lane-01 and record a linked service annotation
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> initIndicators = (List<Map<String, Object>>) mgr.getSubsystemsPayload(null, null, false, 30).get("indicators");
        String linkedIndId = null;
        for (Map<String, Object> ind : initIndicators) {
            if ("urn:osh:system:lane:pmv01".equals(ind.get("targetUid"))) {
                linkedIndId = String.valueOf(ind.get("indicatorId"));
                break;
            }
        }
        assertNotNull("Expected active indicator on PMV-Lane-01", linkedIndId);

        ServiceAnnotation ann = mgr.addServiceAnnotation(
                AnnotationScopeType.LANE,
                "urn:osh:system:lane:pmv01",
                "PMV-Lane-01",
                serviceTime.toString(),
                ServiceCategory.CALIBRATION,
                "Cleaned PMT connectors and checked HV divider",
                "tech-alex",
                List.of(linkedIndId)
        );

        // 1. Verify REST servlet endpoints
        ISensorHub hub = stubHub(Map.of(
                "viewer", List.of("viewer"),
                "svc-fed-hq", List.of("viewer")
        ));
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(absent, clock),
                new UpsStatusInspector(absent, clock),
                mgr,
                LoggerFactory.getLogger(PostMaintenanceVerificationEngineTest.class)
        );

        // /service-annotations/verifications RBAC
        ResponseCapture unauth = new ResponseCapture();
        invokeGet(servlet, "/service-annotations/verifications", null, Map.of(), unauth);
        assertEquals(401, unauth.status);

        ResponseCapture fedForbidden = new ResponseCapture();
        invokeGet(servlet, "/service-annotations/verifications", "svc-fed-hq", Map.of(), fedForbidden);
        assertEquals(403, fedForbidden.status);

        ResponseCapture verResp = new ResponseCapture();
        invokeGet(servlet, "/service-annotations/verifications", "viewer", Map.of(), verResp);
        assertEquals(200, verResp.status);
        assertEquals("no-store", verResp.headers.get("Cache-Control"));
        assertEquals("nosniff", verResp.headers.get("X-Content-Type-Options"));
        JsonObject verJson = JsonParser.parseString(verResp.bodyUtf8()).getAsJsonObject();
        assertEquals(1, verJson.get("schemaVersion").getAsInt());
        JsonArray verArr = verJson.getAsJsonArray("verifications");
        assertEquals(1, verArr.size());
        JsonObject v0 = verArr.get(0).getAsJsonObject();
        assertEquals(ann.annotationId, v0.get("annotationId").getAsString());
        assertEquals(PostMaintenanceVerificationEngine.STATUS_UNCHANGED_ESCALATE, v0.get("status").getAsString());
        assertTrue(v0.get("escalateRecommended").getAsBoolean());

        // /subsystems attaches verification on serviceAnnotations[*] AND postMaintenanceVerification on indicators[*]
        ResponseCapture subResp = new ResponseCapture();
        invokeGet(servlet, "/subsystems", "viewer", Map.of("windowDays", "30"), subResp);
        assertEquals(200, subResp.status);
        JsonObject subJson = JsonParser.parseString(subResp.bodyUtf8()).getAsJsonObject();
        JsonArray anns = subJson.getAsJsonArray("serviceAnnotations");
        assertEquals(1, anns.size());
        assertEquals(PostMaintenanceVerificationEngine.STATUS_UNCHANGED_ESCALATE,
                anns.get(0).getAsJsonObject().getAsJsonObject("verification").get("status").getAsString());

        boolean foundOnIndicator = false;
        for (JsonElement el : subJson.getAsJsonArray("indicators")) {
            JsonObject ind = el.getAsJsonObject();
            if (linkedIndId.equals(ind.get("indicatorId").getAsString()) && ind.has("postMaintenanceVerification")) {
                assertEquals(PostMaintenanceVerificationEngine.STATUS_UNCHANGED_ESCALATE,
                        ind.getAsJsonObject("postMaintenanceVerification").get("status").getAsString());
                foundOnIndicator = true;
            }
        }
        assertTrue("Matching indicator must carry postMaintenanceVerification", foundOnIndicator);

        // 2. Verify SubsystemHealthReport emits Post-Maintenance Verification across all 4 formats
        Instant start = now.minus(Duration.ofDays(20));

        ByteArrayOutputStream pdfOut = new ByteArrayOutputStream();
        new SubsystemHealthReport(pdfOut, start, now, null, ReportFormat.PDF, null, mgr).generate();
        assertTrue(pdfOut.size() > 2_000);
        assertEquals("%PDF-", new String(pdfOut.toByteArray(), 0, 5, StandardCharsets.US_ASCII));

        ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
        new SubsystemHealthReport(csvOut, start, now, null, ReportFormat.CSV, null, mgr).generate();
        String csv = csvOut.toString(StandardCharsets.UTF_8);
        assertTrue(csv.contains("POST_MAINTENANCE_VERIFICATION"));
        assertTrue(csv.contains("UNCHANGED_ESCALATE"));
        assertTrue(csv.contains("ESCALATE"));

        ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
        new SubsystemHealthReport(jsonOut, start, now, null, ReportFormat.JSON, null, mgr).generate();
        JsonObject repJson = JsonParser.parseString(jsonOut.toString(StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(1, repJson.getAsJsonArray("postMaintenanceVerifications").size());
        assertEquals("UNCHANGED_ESCALATE",
                repJson.getAsJsonArray("postMaintenanceVerifications").get(0).getAsJsonObject().get("status").getAsString());

        ByteArrayOutputStream xlsxOut = new ByteArrayOutputStream();
        new SubsystemHealthReport(xlsxOut, start, now, null, ReportFormat.XLSX, null, mgr).generate();
        int sheetCount = 0;
        boolean hasVerificationSheetName = false;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(xlsxOut.toByteArray()))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.getName().startsWith("xl/worksheets/sheet")) {
                    sheetCount++;
                }
                if ("xl/workbook.xml".equals(entry.getName())) {
                    String wbXml = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                    hasVerificationSheetName = wbXml.contains("Post-Maintenance Verification");
                }
            }
        }
        assertEquals(6, sheetCount);
        assertTrue("XLSX workbook must include Post-Maintenance Verification sheet", hasVerificationSheetName);
    }

    private static void seedLaneDiurnalWindow(
            List<LaneHourRollup> out,
            String laneUid,
            String laneLabel,
            Instant serviceTime,
            double preSwingPct,
            double postSwingPct
    ) {
        seedLaneDiurnalWindow(out, laneUid, laneLabel, serviceTime, preSwingPct, postSwingPct, 168, 168);
    }

    private static void seedLaneDiurnalWindow(
            List<LaneHourRollup> out,
            String laneUid,
            String laneLabel,
            Instant serviceTime,
            double preSwingPct,
            double postSwingPct,
            int preHours,
            int postHours
    ) {
        long serviceEpoch = serviceTime.getEpochSecond() / 3600L * 3600L;
        for (int h = -preHours; h < postHours; h++) {
            boolean post = h >= 0;
            double swingPct = post ? postSwingPct : preSwingPct;
            long epoch = serviceEpoch + h * 3600L;
            int utcHour = Instant.ofEpochSecond(epoch).atOffset(ZoneOffset.UTC).getHour();
            // Peak at 16:00 UTC, trough at 04:00 UTC
            double phase = Math.cos(((utcHour - 16.0) / 24.0) * 2.0 * Math.PI);
            double bg = 120.0 * (1.0 + (swingPct / 100.0) * phase);

            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = epoch;
            r.bucketHourUtc = SubsystemHealthModels.hourIso(epoch);
            r.laneUid = laneUid;
            r.laneLabel = laneLabel;
            r.equipmentFamily = "RAPISCAN_RPM";
            r.gammaSampleCount = 3600;
            r.gammaBgMean = bg;
            r.gammaBgVariance = bg;
            r.gammaBgMin = bg - 3.0;
            r.gammaBgMax = bg + 3.0;
            r.gammaFanoRatio = 1.02;
            r.gammaChannelMeans = new double[]{bg / 4.0, bg / 4.0, bg / 4.0, bg / 4.0};
            r.neutronSampleCount = 3600;
            r.neutronBgMean = 2.4;
            r.neutronFanoRatio = 1.0;
            r.occupancyCount = 20;
            r.speedSampleCount = 20;
            r.speedModeKph = 7.0;
            out.add(r);
        }
    }

    private static ServiceAnnotation makeAnnotation(
            String id,
            String scopeType,
            String targetUid,
            String targetLabel,
            Instant serviceTime
    ) {
        ServiceAnnotation a = new ServiceAnnotation();
        a.annotationId = id;
        a.scopeType = scopeType;
        a.targetUid = targetUid;
        a.targetLabel = targetLabel;
        a.serviceTimeUtc = serviceTime.toString();
        a.category = ServiceCategory.CALIBRATION.name();
        a.summary = "Scheduled calibration & inspection";
        a.author = "tech-tester";
        return a;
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
