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
import com.botts.impl.service.oscar.diagnostics.SupportBundleHandler;
import com.botts.impl.service.oscar.diagnostics.SystemDiagnosticsServlet;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.ExportPreview;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.ExportRequest;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.PrivacyChecklist;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.SensitiveContext;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AckAction;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AnnotationScopeType;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DisconnectEvent;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceCategory;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.reports.helpers.ReportCmdType;
import com.botts.impl.service.oscar.reports.helpers.ReportFormat;
import com.botts.impl.service.oscar.reports.types.SubsystemHealthReport;
import com.botts.impl.service.oscar.security.OscarServletSecurity;
import com.google.gson.Gson;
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

import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end verification of REST servlet RBAC/bounds, live speed-artifact filtering (>100 kph),
 * streaming SUBSYSTEM_HEALTH reports (PDF/CSV/JSON/XLSX with zero DuckDB), and adversarial
 * Privacy Redaction Gate validation for Voluntary Fleet Reliability Export.
 */
public class SubsystemHealthApiReportAndPrivacyTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void restEndpointsEnforceRbacBoundedBodiesAndFullContractPayloads() throws Exception {
        Instant now = Instant.parse("2026-12-03T02:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        SubsystemHealthManager mgr = buildSeededManager(now, clock);

        ISensorHub hub = stubHub(Map.of(
                "admin", List.of("admin"),
                "operator", List.of("operator"),
                "viewer", List.of("viewer"),
                "svc-fed-hq", List.of("viewer")
        ));
        Path missing = tempFolder.getRoot().toPath().resolve("absent");
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                mgr,
                LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class)
        );

        // 1. Unauthenticated -> 401
        ResponseCapture unauth = new ResponseCapture();
        invokeGet(servlet, "/subsystems", null, Map.of(), unauth);
        assertEquals(401, unauth.status);

        // 2. Federation svc-fed-hq ALLOWED on /national-summary, FORBIDDEN on /subsystems & POSTs
        ResponseCapture fedNat = new ResponseCapture();
        invokeGet(servlet, "/national-summary", "svc-fed-hq", Map.of(), fedNat);
        assertEquals(200, fedNat.status);
        assertEquals("no-store", fedNat.headers.get("Cache-Control"));
        assertEquals("nosniff", fedNat.headers.get("X-Content-Type-Options"));
        JsonObject natJson = JsonParser.parseString(fedNat.bodyUtf8()).getAsJsonObject();
        assertEquals(1, natJson.get("schemaVersion").getAsInt());
        assertTrue(natJson.get("activeMaintenanceCount").getAsInt() >= 1);

        ResponseCapture fedSub = new ResponseCapture();
        invokeGet(servlet, "/subsystems", "svc-fed-hq", Map.of(), fedSub);
        assertEquals(403, fedSub.status);

        // 3. Viewer can read /subsystems, /lanes/{uid}/trends, /host/trends, /advisors
        ResponseCapture subResp = new ResponseCapture();
        invokeGet(servlet, "/subsystems", "viewer", Map.of("windowDays", "30"), subResp);
        assertEquals(200, subResp.status);
        JsonObject subJson = JsonParser.parseString(subResp.bodyUtf8()).getAsJsonObject();
        assertTrue(subJson.has("exceptionStrip"));
        assertTrue(subJson.has("fleetMatrix"));
        assertTrue(subJson.has("indicators"));
        assertTrue(subJson.has("advisors"));
        assertTrue(subJson.getAsJsonArray("indicators").size() >= 1);
        String indicatorId = subJson.getAsJsonArray("indicators").get(0).getAsJsonObject().get("indicatorId").getAsString();

        ResponseCapture laneTrends = new ResponseCapture();
        invokeGet(servlet, "/lanes/PortAlpha-Lane07/trends", "viewer", Map.of("days", "14"), laneTrends);
        assertEquals(200, laneTrends.status);
        JsonObject ltJson = JsonParser.parseString(laneTrends.bodyUtf8()).getAsJsonObject();
        assertTrue(ltJson.has("laneSeries"));
        assertTrue(ltJson.has("sitePeerRibbon"));
        assertTrue(ltJson.has("diurnalMatrix"));

        ResponseCapture hostTrends = new ResponseCapture();
        invokeGet(servlet, "/host/trends", "viewer", Map.of("days", "30"), hostTrends);
        assertEquals(200, hostTrends.status);
        assertTrue(JsonParser.parseString(hostTrends.bodyUtf8()).getAsJsonObject().has("smartWearSeries"));

        ResponseCapture advisorsResp = new ResponseCapture();
        invokeGet(servlet, "/advisors", "viewer", Map.of(), advisorsResp);
        assertEquals(200, advisorsResp.status);
        assertTrue(JsonParser.parseString(advisorsResp.bodyUtf8()).getAsJsonObject().getAsJsonArray("advisors").size() >= 6);

        // 3b. /rules RBAC (401 unauth, 403 federation svc, 200 interactive viewer with no-store/nosniff & full schema)
        ResponseCapture rulesUnauth = new ResponseCapture();
        invokeGet(servlet, "/rules", null, Map.of(), rulesUnauth);
        assertEquals(401, rulesUnauth.status);

        ResponseCapture rulesFed = new ResponseCapture();
        invokeGet(servlet, "/rules", "svc-fed-hq", Map.of(), rulesFed);
        assertEquals(403, rulesFed.status);

        ResponseCapture rulesResp = new ResponseCapture();
        invokeGet(servlet, "/rules", "viewer", Map.of(), rulesResp);
        assertEquals(200, rulesResp.status);
        assertEquals("no-store", rulesResp.headers.get("Cache-Control"));
        assertEquals("nosniff", rulesResp.headers.get("X-Content-Type-Options"));
        JsonObject rulesJson = JsonParser.parseString(rulesResp.bodyUtf8()).getAsJsonObject();
        assertTrue(rulesJson.has("generatedAt"));
        assertTrue(rulesJson.getAsJsonArray("rules").size() >= 20);
        JsonObject firstRule = rulesJson.getAsJsonArray("rules").get(0).getAsJsonObject();
        assertTrue(firstRule.has("ruleId"));
        assertTrue(firstRule.has("version"));
        assertTrue(firstRule.has("targetDtc"));
        assertTrue(firstRule.has("priority"));
        assertTrue(firstRule.has("enabled"));
        assertTrue(firstRule.has("parameters"));
        JsonObject firstParam = firstRule.getAsJsonArray("parameters").get(0).getAsJsonObject();
        assertTrue(firstParam.has("defaultValue"));
        assertTrue(firstParam.has("effectiveValue"));
        assertTrue(firstParam.has("minValue"));
        assertTrue(firstParam.has("maxValue"));

        // 4. Viewer forbidden on POST /acknowledge and POST /service-annotations
        ResponseCapture viewerAck = new ResponseCapture();
        invokePost(servlet, "/subsystems/" + indicatorId + "/acknowledge", "viewer",
                "{\"action\":\"SNOOZE_24H\",\"note\":\"test\"}", viewerAck);
        assertEquals(403, viewerAck.status);

        // 5. Operator allowed on POST /acknowledge (creating annotation) and POST /service-annotations
        ResponseCapture opAck = new ResponseCapture();
        invokePost(servlet, "/subsystems/" + indicatorId + "/acknowledge", "operator",
                "{\"action\":\"SNOOZE_7D\",\"note\":\"Scheduled MCA8000D visit\",\"createServiceAnnotation\":true,\"serviceCategory\":\"CALIBRATION\"}",
                opAck);
        assertEquals(200, opAck.status);
        JsonObject ackJson = JsonParser.parseString(opAck.bodyUtf8()).getAsJsonObject();
        assertEquals("SNOOZED", ackJson.getAsJsonObject("indicator").get("state").getAsString());
        assertNotNull(ackJson.getAsJsonObject("serviceAnnotation"));

        // 6. Oversize POST body (>64 KiB) rejected with 413 Payload Too Large
        ResponseCapture tooBig = new ResponseCapture();
        String giantBody = "{\"summary\":\"" + "A".repeat(OscarServletSecurity.DEFAULT_MAX_JSON_BODY_BYTES + 1024) + "\"}";
        invokePost(servlet, "/service-annotations", "operator", giantBody, tooBig);
        assertEquals(OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, tooBig.status);

        // 7. Operator forbidden on /fleet-export/*, Admin allowed
        ResponseCapture opExport = new ResponseCapture();
        invokePost(servlet, "/fleet-export/preview", "operator", "{\"windowDays\":90}", opExport);
        assertEquals(403, opExport.status);

        ResponseCapture adminPreview = new ResponseCapture();
        invokePost(servlet, "/fleet-export/preview", "admin",
                "{\"windowDays\":90,\"pseudonymMode\":\"EPHEMERAL_PER_EXPORT\",\"climateTags\":[\"HUMID_COASTAL\"],\"dailyThroughputTier\":\"1K_TO_5K\"}",
                adminPreview);
        assertEquals(200, adminPreview.status);
        JsonObject prevJson = JsonParser.parseString(adminPreview.bodyUtf8()).getAsJsonObject();
        assertTrue(prevJson.getAsJsonObject("privacyChecklist").get("passed").getAsBoolean());

        ResponseCapture adminDownload = new ResponseCapture();
        invokePost(servlet, "/fleet-export/download", "admin",
                "{\"windowDays\":90,\"pseudonymMode\":\"LONGITUDINAL_SITE_HASH\",\"climateTags\":[\"ADJACENT_NII\"],\"dailyThroughputTier\":\"1K_TO_5K\"}",
                adminDownload);
        assertEquals(200, adminDownload.status);
        assertTrue(adminDownload.headers.get("Content-Disposition").contains("oscar-fleet-reliability-"));
    }

    @Test
    public void speedArtifactFilteringExcludesOver100KphWindowArtifacts() throws Exception {
        Instant now = Instant.parse("2026-12-03T02:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("speed-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent");
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, new OSCARServiceConfig(), new SubsystemDiagnosticsConfig(), stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class)
        );
        // 50 bogus window artifacts at 140 kph + 25 valid vehicles at 8 kph -> modal speed MUST be 8 kph (no speeding DTC!)
        for (int i = 0; i < 50; i++) {
            mgr.recordSpeed("urn:osh:system:lane:l1", "Lane01", "RAPISCAN_RPM", "", now.minusSeconds(100 + i), 140.0);
        }
        for (int i = 0; i < 25; i++) {
            mgr.recordSpeed("urn:osh:system:lane:l1", "Lane01", "RAPISCAN_RPM", "", now.minusSeconds(200 + i), 8.0);
        }
        mgr.evaluateAndFlushNow();
        var rollups = mgr.getStore().queryLaneRollups(now.getEpochSecond() - 7200, now.getEpochSecond(), "urn:osh:system:lane:l1")
                .get("urn:osh:system:lane:l1");
        assertEquals(1, rollups.size());
        assertEquals(50, rollups.get(0).speedArtifactGt100Count);
        assertEquals(Double.valueOf(8.0), rollups.get(0).speedModeKph);
    }

    @Test
    public void streamingSubsystemHealthReportGeneratesAllFourFormatsWithZeroDuckDb() throws Exception {
        Instant now = Instant.parse("2026-12-03T02:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        SubsystemHealthManager mgr = buildSeededManager(now, clock);

        assertEquals(ReportCmdType.SUBSYSTEM_HEALTH, ReportCmdType.SUBSYSTEM_HEALTH_PDF.baseType());
        assertEquals(ReportFormat.CSV, ReportCmdType.SUBSYSTEM_HEALTH_CSV.defaultFormat());
        assertEquals(ReportFormat.JSON, ReportCmdType.SUBSYSTEM_HEALTH_JSON.defaultFormat());
        assertEquals(ReportFormat.XLSX, ReportCmdType.SUBSYSTEM_HEALTH_XLSX.defaultFormat());
        assertTrue(ReportCmdType.SUBSYSTEM_HEALTH_PDF.isSubsystemHealth());

        Instant start = now.minusSeconds(14 * 86_400L);

        // 1. PDF (module == null proves zero DB/DuckDB access)
        ByteArrayOutputStream pdfOut = new ByteArrayOutputStream();
        new SubsystemHealthReport(pdfOut, start, now, null, ReportFormat.PDF, null, mgr).generate();
        byte[] pdfBytes = pdfOut.toByteArray();
        assertTrue(pdfBytes.length > 2_000);
        assertEquals("%PDF-", new String(pdfBytes, 0, 5, StandardCharsets.US_ASCII));

        // 2. CSV
        ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
        new SubsystemHealthReport(csvOut, start, now, null, ReportFormat.CSV, null, mgr).generate();
        String csv = csvOut.toString(StandardCharsets.UTF_8);
        assertTrue(csv.contains("DIAG-GAMMA-DIURNAL"));
        assertTrue(csv.contains("LANE_SUMMARY"));
        assertTrue(csv.contains("SERVICE_ANNOTATION"));
        assertTrue(csv.contains("POST_MAINTENANCE_VERIFICATION"));

        // 3. JSON
        ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
        new SubsystemHealthReport(jsonOut, start, now, null, ReportFormat.JSON, null, mgr).generate();
        JsonObject reportJson = JsonParser.parseString(jsonOut.toString(StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("SUBSYSTEM_HEALTH", reportJson.get("reportType").getAsString());
        assertTrue(reportJson.getAsJsonArray("indicators").size() >= 1);
        assertTrue(reportJson.getAsJsonArray("laneSummaries").size() >= 1);
        assertTrue(reportJson.has("postMaintenanceVerifications"));

        // 4. XLSX (valid OpenXML zip with 6 worksheets including Post-Maintenance Verification)
        ByteArrayOutputStream xlsxOut = new ByteArrayOutputStream();
        new SubsystemHealthReport(xlsxOut, start, now, null, ReportFormat.XLSX, null, mgr).generate();
        int sheetCount = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(xlsxOut.toByteArray()))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.getName().startsWith("xl/worksheets/sheet")) {
                    sheetCount++;
                }
            }
        }
        assertEquals(6, sheetCount);
    }

    @Test
    public void fleetReliabilityExporterZeroLeakageAndAdversarialPrivacyGateDetection() throws Exception {
        Instant now = Instant.parse("2026-12-03T02:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        SubsystemHealthManager mgr = buildSeededManager(now, clock);

        // Inject sensitive operational PII/IPs/GPS/container IDs into annotations
        mgr.addServiceAnnotation(
                AnnotationScopeType.LANE,
                "urn:osh:system:lane:port-alpha-07",
                "PortAlpha-Lane07",
                now.toString(),
                ServiceCategory.NETWORK_FIX,
                "Tech jdoe fixed switch 192.168.50.12 at 35.92841,-84.31024 for MSCU1234567 clip /buckets/videos/a.mp4",
                "jdoe",
                List.of()
        );

        ExportPreview preview = mgr.previewFleetExport(new ExportRequest(
                90,
                FleetReliabilityExporter.PSEUDONYM_EPHEMERAL,
                List.of("HUMID_COASTAL", "INVALID_FREE_TEXT_TAG_192.168.1.1"),
                "1K_TO_5K"
        ));
        assertTrue("Clean allowlist export must pass privacy gate", preview.privacyChecklist().passed());
        assertEquals(0, preview.privacyChecklist().siteIdentityCount());
        assertEquals(0, preview.privacyChecklist().ipOrHostnameCount());
        assertEquals(0, preview.privacyChecklist().gpsCoordinateCount());
        assertEquals(0, preview.privacyChecklist().vehicleOrMediaCount());
        assertEquals(0, preview.privacyChecklist().operatorFreeTextCount());

        String serialized = new Gson().toJson(preview.exportPayload());
        assertFalse(serialized.contains("PORT-ALPHA"));
        assertFalse(serialized.contains("PortAlpha-Lane07"));
        assertFalse(serialized.contains("192.168.50.12"));
        assertFalse(serialized.contains("35.92841"));
        assertFalse(serialized.contains("MSCU1234567"));
        assertFalse(serialized.contains("jdoe"));
        assertFalse(serialized.contains("INVALID_FREE_TEXT_TAG"));

        // Adversarial Privacy Gate test: tamper payload with all 5 leakage categories and confirm rejection!
        Map<String, Object> tampered = new LinkedHashMap<>();
        tampered.put("leakedUrn", "urn:osh:system:lane:port-alpha-07");
        tampered.put("leakedIp", "10.20.30.40");
        tampered.put("latitude", 35.92841);
        tampered.put("leakedCoord", "35.92841, -84.31024");
        tampered.put("leakedContainer", "MSCU1234567");
        tampered.put("leakedMedia", "/buckets/videos/clip.mp4");
        tampered.put("note", "Confidential operator secret note");

        SensitiveContext ctx = new SensitiveContext(
                "PORT-ALPHA-NODE",
                "Port Alpha Terminal",
                Set.of("PortAlpha-Lane07"),
                Set.of("Confidential operator secret note")
        );
        PrivacyChecklist failed = FleetReliabilityExporter.verifyPrivacyGate(tampered, ctx);
        assertFalse("Tampered export must fail privacy gate", failed.passed());
        assertTrue(failed.siteIdentityCount() > 0);
        assertTrue(failed.ipOrHostnameCount() > 0);
        assertTrue(failed.gpsCoordinateCount() > 0);
        assertTrue(failed.vehicleOrMediaCount() > 0);
        assertTrue(failed.operatorFreeTextCount() > 0);
    }

    @Test
    public void supportBundleIncludesRedactedSubsystemHealthSummary() throws Exception {
        Instant now = Instant.parse("2026-12-03T02:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        SubsystemHealthManager mgr = buildSeededManager(now, clock);

        OSCARServiceConfig cfg = new OSCARServiceConfig();
        cfg.nodeId = "PORT-ALPHA-NODE";
        Path root = tempFolder.newFolder("sb-root").toPath();
        SupportBundleHandler.DiagnosticPaths paths = new SupportBundleHandler.DiagnosticPaths(
                root, root.resolve("logs"), root.resolve("config.json"), root.resolve("archive"), root.resolve("ready"));
        ISensorHub hub = stubHub(Map.of("admin", List.of("admin")));
        SupportBundleHandler handler = new SupportBundleHandler(
                hub, cfg, mgr, paths, clock, LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class));

        // Exercise buildSupportBundleSnapshot directly & verify JSON shape including rule summary
        Map<String, Object> snap = mgr.buildSupportBundleSnapshot();
        assertEquals(1, snap.get("schemaVersion"));
        assertTrue(snap.containsKey("nationalSummary"));
        assertTrue(snap.containsKey("activeIndicators"));
        assertTrue(snap.containsKey("rules"));
        @SuppressWarnings("unchecked")
        Map<String, Object> rulesSummary = (Map<String, Object>) snap.get("rules");
        assertEquals(20, rulesSummary.get("totalRegistered"));
        assertEquals(20, rulesSummary.get("enabledCount"));
        assertEquals(Boolean.TRUE, rulesSummary.get("parameterOverridesValid"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> active = (List<Map<String, Object>>) snap.get("activeIndicators");
        assertFalse(active.isEmpty());
        assertNotNull(active.get(0).get("ruleId"));
        assertNotNull(active.get(0).get("ruleVersion"));
        assertNotNull(handler);
    }

    @Test
    public void deferForMaintenanceHidesFromDashboardExceptionStripKeepsVisibleOnHealthAndSerializesCleanly() throws Exception {
        Instant now = Instant.parse("2026-12-03T02:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        SubsystemHealthManager mgr = buildSeededManager(now, clock);

        ISensorHub hub = stubHub(Map.of(
                "operator", List.of("operator"),
                "viewer", List.of("viewer")
        ));
        Path missing = tempFolder.getRoot().toPath().resolve("absent-defer");
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                mgr,
                LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class)
        );

        // Before defer: activeMaintenanceCount == 1, deferredMaintenanceCount == 0, affectedSummary has 1 entry
        ResponseCapture beforeResp = new ResponseCapture();
        invokeGet(servlet, "/subsystems", "viewer", Map.of(), beforeResp);
        assertEquals(200, beforeResp.status);
        JsonObject beforeJson = JsonParser.parseString(beforeResp.bodyUtf8()).getAsJsonObject();
        JsonObject beforeStrip = beforeJson.getAsJsonObject("exceptionStrip");
        assertEquals(1, beforeStrip.get("activeMaintenanceCount").getAsInt());
        assertEquals(0, beforeStrip.get("deferredMaintenanceCount").getAsInt());
        assertEquals(1, beforeStrip.getAsJsonArray("affectedSummary").size());
        String indicatorId = beforeJson.getAsJsonArray("indicators").get(0).getAsJsonObject().get("indicatorId").getAsString();

        // Acknowledge with DEFER_FOR_MAINTENANCE
        ResponseCapture deferResp = new ResponseCapture();
        invokePost(servlet, "/subsystems/" + indicatorId + "/acknowledge", "operator",
                "{\"action\":\"DEFER_FOR_MAINTENANCE\",\"note\":\"Backordered PMT assembly - 6 week ETA\"}",
                deferResp);
        assertEquals(200, deferResp.status);
        JsonObject deferJson = JsonParser.parseString(deferResp.bodyUtf8()).getAsJsonObject();
        JsonObject deferredInd = deferJson.getAsJsonObject("indicator");
        assertEquals(IndicatorState.DEFERRED_MAINTENANCE.name(), deferredInd.get("state").getAsString());
        assertTrue(deferredInd.get("resolvedAt").isJsonNull());
        assertTrue(deferredInd.getAsJsonObject("ack").get("until").isJsonNull());
        assertTrue(deferredInd.getAsJsonObject("ack").get("baselineRate").getAsDouble() > 0.0);

        // After defer (includeDismissed=false default): hidden from Dashboard exception strip, STILL visible on /health!
        ResponseCapture afterResp = new ResponseCapture();
        invokeGet(servlet, "/subsystems", "viewer", Map.of(), afterResp);
        assertEquals(200, afterResp.status);
        JsonObject afterJson = JsonParser.parseString(afterResp.bodyUtf8()).getAsJsonObject();
        JsonObject afterStrip = afterJson.getAsJsonObject("exceptionStrip");
        assertEquals(0, afterStrip.get("activeMaintenanceCount").getAsInt());
        assertEquals(0, afterStrip.get("criticalMaintenanceCount").getAsInt());
        assertEquals(1, afterStrip.get("deferredMaintenanceCount").getAsInt());
        assertEquals(0, afterStrip.getAsJsonArray("affectedSummary").size());
        assertEquals("DEFERRED_MAINTENANCE indicator must stay visible on /health when includeDismissed=false",
                1, afterJson.getAsJsonArray("indicators").size());
        assertEquals(IndicatorState.DEFERRED_MAINTENANCE.name(),
                afterJson.getAsJsonArray("indicators").get(0).getAsJsonObject().get("state").getAsString());

        // National summary strictly counts ACTIVE -> 0
        ResponseCapture natResp = new ResponseCapture();
        invokeGet(servlet, "/national-summary", "viewer", Map.of(), natResp);
        assertEquals(200, natResp.status);
        assertEquals(0, JsonParser.parseString(natResp.bodyUtf8()).getAsJsonObject().get("activeMaintenanceCount").getAsInt());

        // Persists across re-evaluation & serializes cleanly in SUBSYSTEM_HEALTH reports (PDF/CSV/JSON/XLSX) and Fleet Export
        mgr.evaluateAndFlushNow();
        Instant start = now.minusSeconds(14 * 86_400L);

        ByteArrayOutputStream pdfOut = new ByteArrayOutputStream();
        new SubsystemHealthReport(pdfOut, start, now, null, ReportFormat.PDF, null, mgr).generate();
        assertTrue(pdfOut.toByteArray().length > 2_000);

        ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
        new SubsystemHealthReport(csvOut, start, now, null, ReportFormat.CSV, null, mgr).generate();
        assertTrue(csvOut.toString(StandardCharsets.UTF_8).contains(IndicatorState.DEFERRED_MAINTENANCE.name()));

        ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
        new SubsystemHealthReport(jsonOut, start, now, null, ReportFormat.JSON, null, mgr).generate();
        assertTrue(jsonOut.toString(StandardCharsets.UTF_8).contains(IndicatorState.DEFERRED_MAINTENANCE.name()));

        ByteArrayOutputStream xlsxOut = new ByteArrayOutputStream();
        new SubsystemHealthReport(xlsxOut, start, now, null, ReportFormat.XLSX, null, mgr).generate();
        assertTrue(xlsxOut.toByteArray().length > 1_000);

        ExportPreview exportPreview = mgr.previewFleetExport(new ExportRequest(
                90, FleetReliabilityExporter.PSEUDONYM_EPHEMERAL, List.of("HUMID_COASTAL"), "1K_TO_5K"));
        assertTrue("Fleet Reliability Export must serialize DEFERRED_MAINTENANCE and pass Privacy Gate",
                exportPreview.privacyChecklist().passed());
    }

    @Test
    public void resolveViaManagerKeepsIndicatorResolvedAcrossImmediateRefreshAndRearmsOnNewPostResolutionFaults() throws Exception {
        AtomicReference<Instant> currentNow = new AtomicReference<>(Instant.parse("2026-12-03T02:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return currentNow.get(); }
        };

        OSCARServiceConfig oscarCfg = new OSCARServiceConfig();
        oscarCfg.nodeId = "RESOLVE-TEST-NODE";
        Path stateDir = tempFolder.newFolder("resolve-mgr-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent-resolve");
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null,
                oscarCfg,
                new SubsystemDiagnosticsConfig(),
                stateDir,
                new HostHealthStatusInspector(missing, mutableClock),
                new UpsStatusInspector(missing, mutableClock),
                new GatewayTlsCertInspector(missing, mutableClock),
                new EquipmentDiagnosticAdvisorRegistry(),
                mutableClock,
                LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class)
        );

        // Seed multi-day DIAG-GAMMA-HIGH-REPEAT history ending at 02:00 UTC
        long t0Hour = currentNow.get().getEpochSecond();
        for (int h = 72; h >= 0; h--) {
            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = t0Hour - (h * 3600L);
            r.laneUid = "urn:osh:system:lane:resolve-01";
            r.laneLabel = "ResolveLane01";
            r.equipmentFamily = "RAPISCAN_RPM";
            r.gammaSampleCount = 3600;
            r.gammaBgMean = 120.0;
            r.gammaBgP50 = 120.0;
            r.gammaBgP95 = 124.0;
            r.gammaFanoRatio = 1.04;
            r.neutronSampleCount = 3600;
            r.neutronBgMean = 1.4;
            if (h == 0 || h == 4 || h == 8 || h == 30 || h == 50) {
                r.gammaHighCount = 1;
                r.gammaHighQuickRecoveryCount = 1;
            }
            mgr.ingestLaneHourRollup(r);
        }

        var initialEval = mgr.evaluateAndFlushNow();
        assertEquals(1, initialEval.indicators().size());
        var activeInd = initialEval.indicators().get(0);
        assertEquals(IndicatorState.ACTIVE.name(), activeInd.state);

        // Advance clock to 02:15 UTC and click Mark Resolved
        currentNow.set(Instant.parse("2026-12-03T02:15:00Z"));
        var ackRes = mgr.acknowledgeIndicator(
                activeInd.indicatorId, AckAction.RESOLVE, "Repaired HV cable", "tech1", false, ServiceCategory.HARDWARE_REPLACE);
        assertNotNull(ackRes);
        assertEquals(IndicatorState.RESOLVED.name(), ackRes.indicator().state);
        assertNotNull(ackRes.indicator().resolvedAt);

        // Immediate refresh at 02:16 UTC (ensureEvaluated runs fresh evaluation): MUST stay RESOLVED!
        currentNow.set(Instant.parse("2026-12-03T02:16:00Z"));
        Map<String, Object> defaultPayload = mgr.getSubsystemsPayload(null, null, false, 30);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> defaultInds = (List<Map<String, Object>>) defaultPayload.get("indicators");
        assertEquals("Resolved indicator must not reappear in default active view immediately after RESOLVE",
                0, defaultInds.size());

        Map<String, Object> fullPayload = mgr.getSubsystemsPayload(null, null, true, 30);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fullInds = (List<Map<String, Object>>) fullPayload.get("indicators");
        assertEquals(1, fullInds.size());
        assertEquals(IndicatorState.RESOLVED.name(), fullInds.get(0).get("state"));
        @SuppressWarnings("unchecked")
        Map<String, Object> ackMap = (Map<String, Object>) fullInds.get(0).get("ack");
        assertEquals(0, ackMap.get("rearmCount"));

        // Now advance clock +5h and ingest 3 NEW post-resolvedAt hourly rollups with Gamma High faults (03:00, 04:00, 05:00)
        for (int h = 1; h <= 3; h++) {
            LaneHourRollup post = new LaneHourRollup();
            post.bucketHourEpochSec = t0Hour + (h * 3600L);
            post.laneUid = "urn:osh:system:lane:resolve-01";
            post.laneLabel = "ResolveLane01";
            post.equipmentFamily = "RAPISCAN_RPM";
            post.gammaSampleCount = 3600;
            post.gammaBgMean = 120.0;
            post.gammaBgP50 = 120.0;
            post.gammaBgP95 = 124.0;
            post.gammaFanoRatio = 1.04;
            post.neutronSampleCount = 3600;
            post.neutronBgMean = 1.4;
            post.gammaHighCount = 1;
            post.gammaHighQuickRecoveryCount = 1;
            mgr.ingestLaneHourRollup(post);
        }
        currentNow.set(Instant.parse("2026-12-03T07:00:00Z"));
        var rearmedEval = mgr.evaluateAndFlushNow();
        assertEquals(1, rearmedEval.indicators().size());
        var rearmed = rearmedEval.indicators().get(0);
        assertEquals(IndicatorState.ACTIVE.name(), rearmed.state);
        assertEquals(1, rearmed.ack.rearmCount);
        assertNull(rearmed.resolvedAt);
    }

    @Test
    public void concurrentEvaluateAndAcknowledgeNeverLosesOperatorState() throws Exception {
        Instant now = Instant.parse("2026-12-03T02:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        SubsystemHealthManager mgr = buildSeededManager(now, clock);
        var initial = mgr.evaluateAndFlushNow();
        assertFalse(initial.indicators().isEmpty());
        String indicatorId = initial.indicators().get(0).indicatorId;

        java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean(true);
        java.util.concurrent.atomic.AtomicReference<Throwable> bgFailure = new java.util.concurrent.atomic.AtomicReference<>();
        Thread evaluator = new Thread(() -> {
            while (running.get()) {
                try {
                    mgr.evaluateAndFlushNow();
                } catch (Throwable t) {
                    bgFailure.compareAndSet(null, t);
                    break;
                }
            }
        }, "test-concurrent-health-eval");
        evaluator.start();
        try {
            for (int round = 0; round < 20; round++) {
                var deferRes = mgr.acknowledgeIndicator(
                        indicatorId, AckAction.DEFER_FOR_MAINTENANCE, "round " + round, "admin", false, null);
                assertNotNull(deferRes);
                assertEquals(IndicatorState.DEFERRED_MAINTENANCE.name(), deferRes.indicator().state);
                assertStateVisible(mgr, indicatorId, IndicatorState.DEFERRED_MAINTENANCE.name(), true);

                var resolveRes = mgr.acknowledgeIndicator(
                        indicatorId, AckAction.RESOLVE, "resolved " + round, "admin", false, null);
                assertNotNull(resolveRes);
                assertEquals(IndicatorState.RESOLVED.name(), resolveRes.indicator().state);
                assertNotNull(resolveRes.indicator().resolvedAt);
                assertStateVisible(mgr, indicatorId, IndicatorState.RESOLVED.name(), false);

                var reopenRes = mgr.acknowledgeIndicator(
                        indicatorId, AckAction.REOPEN, "reopen " + round, "admin", false, null);
                assertNotNull(reopenRes);
                assertEquals(IndicatorState.ACTIVE.name(), reopenRes.indicator().state);
                assertNull(reopenRes.indicator().resolvedAt);
                assertStateVisible(mgr, indicatorId, IndicatorState.ACTIVE.name(), true);
            }
        } finally {
            running.set(false);
            evaluator.join(5_000L);
        }
        assertNull("Background evaluator should not fail", bgFailure.get());
    }

    @Test
    public void batchAcknowledgeDeferAndSnoozeGroupAnnotationsFlushAtomicallyAndUpdateExceptionStrip() throws Exception {
        Instant now = Instant.parse("2026-12-03T02:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("bulk-defer-state").toPath();
        SubsystemHealthManager mgr = buildMultiLaneBulkManager(now, clock, stateDir);

        ISensorHub hub = stubHub(Map.of(
                "operator", List.of("operator"),
                "viewer", List.of("viewer")
        ));
        Path missing = tempFolder.getRoot().toPath().resolve("absent-bulk-defer");
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                mgr,
                LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class)
        );

        // Initial GET /subsystems: 3 ACTIVE indicators across 2 lanes
        // (1 MAINTENANCE DIAG-GAMMA-DIURNAL + 1 ADVISORY DIAG-GAMMA-HIGH-REPEAT on BulkLane01,
        //  1 ADVISORY DIAG-GAMMA-HIGH-REPEAT on BulkLane02)
        ResponseCapture beforeResp = new ResponseCapture();
        invokeGet(servlet, "/subsystems", "viewer", Map.of(), beforeResp);
        assertEquals(200, beforeResp.status);
        JsonObject beforeJson = JsonParser.parseString(beforeResp.bodyUtf8()).getAsJsonObject();
        JsonObject beforeStrip = beforeJson.getAsJsonObject("exceptionStrip");
        assertEquals(1, beforeStrip.get("activeMaintenanceCount").getAsInt());
        assertEquals(2, beforeStrip.get("advisoryCount").getAsInt());
        assertEquals(0, beforeStrip.get("deferredMaintenanceCount").getAsInt());
        assertEquals(1, beforeStrip.getAsJsonArray("affectedSummary").size());

        List<JsonObject> lane1Inds = new ArrayList<>();
        List<JsonObject> lane2Inds = new ArrayList<>();
        for (var el : beforeJson.getAsJsonArray("indicators")) {
            JsonObject obj = el.getAsJsonObject();
            String uid = obj.get("targetUid").getAsString();
            if ("urn:osh:system:lane:bulk-01".equals(uid)) {
                lane1Inds.add(obj);
            } else if ("urn:osh:system:lane:bulk-02".equals(uid)) {
                lane2Inds.add(obj);
            }
        }
        assertEquals("Expected 2 active indicators on BulkLane01", 2, lane1Inds.size());
        assertEquals("Expected 1 active indicator on BulkLane02", 1, lane2Inds.size());

        String idL1A = lane1Inds.get(0).get("indicatorId").getAsString();
        String idL1B = lane1Inds.get(1).get("indicatorId").getAsString();
        String idL2 = lane2Inds.get(0).get("indicatorId").getAsString();

        long indWritesBefore = mgr.getStore().indicatorsDiskWriteCount();
        long annWritesBefore = mgr.getStore().annotationsDiskWriteCount();

        // Batch DEFER_FOR_MAINTENANCE with duplicates, whitespace, blank entries, and one unknown ID
        Map<String, Object> deferBody = new LinkedHashMap<>();
        deferBody.put("indicatorIds", List.of(idL1A, "  " + idL1B + "  ", idL2, "ind-missing-999", idL1A, "", "   "));
        deferBody.put("action", "DEFER_FOR_MAINTENANCE");
        deferBody.put("note", "Scheduled maintenance outage across north portals");
        deferBody.put("createServiceAnnotation", true);
        deferBody.put("serviceCategory", "CALIBRATION");

        ResponseCapture deferResp = new ResponseCapture();
        invokePost(servlet, "/subsystems/acknowledge-batch", "operator", new Gson().toJson(deferBody), deferResp);
        assertEquals(200, deferResp.status);
        assertEquals("no-store", deferResp.headers.get("Cache-Control"));
        assertEquals("nosniff", deferResp.headers.get("X-Content-Type-Options"));

        JsonObject deferJson = JsonParser.parseString(deferResp.bodyUtf8()).getAsJsonObject();
        assertEquals(4, deferJson.get("requestedCount").getAsInt());
        assertEquals(3, deferJson.get("updatedCount").getAsInt());
        assertEquals(1, deferJson.get("notFoundCount").getAsInt());
        JsonArray notFound = deferJson.getAsJsonArray("notFoundIds");
        assertEquals(1, notFound.size());
        assertEquals("ind-missing-999", notFound.get(0).getAsString());

        JsonArray updated = deferJson.getAsJsonArray("indicators");
        assertEquals(3, updated.size());
        assertEquals(idL1A, updated.get(0).getAsJsonObject().get("indicatorId").getAsString());
        assertEquals(idL1B, updated.get(1).getAsJsonObject().get("indicatorId").getAsString());
        assertEquals(idL2, updated.get(2).getAsJsonObject().get("indicatorId").getAsString());
        for (var el : updated) {
            JsonObject ind = el.getAsJsonObject();
            assertEquals(IndicatorState.DEFERRED_MAINTENANCE.name(), ind.get("state").getAsString());
            assertTrue(ind.get("resolvedAt").isJsonNull());
            JsonObject ack = ind.getAsJsonObject("ack");
            assertEquals(AckAction.DEFER_FOR_MAINTENANCE.name(), ack.get("action").getAsString());
            assertEquals("operator", ack.get("byUser").getAsString());
            assertTrue(ack.get("until").isJsonNull());
            assertTrue(ack.get("baselineRate").getAsDouble() > 0.0);
        }

        // Verify 1 grouped annotation per target (2 annotations total: BulkLane01 linked to both IDs, BulkLane02 linked to 1)
        JsonArray annotations = deferJson.getAsJsonArray("serviceAnnotations");
        assertEquals(2, annotations.size());
        JsonObject annL1 = annotations.get(0).getAsJsonObject();
        assertEquals("LANE", annL1.get("scopeType").getAsString());
        assertEquals("urn:osh:system:lane:bulk-01", annL1.get("targetUid").getAsString());
        assertEquals("BulkLane01", annL1.get("targetLabel").getAsString());
        assertEquals("CALIBRATION", annL1.get("category").getAsString());
        assertEquals("Scheduled maintenance outage across north portals", annL1.get("summary").getAsString());
        JsonArray linkedL1 = annL1.getAsJsonArray("linkedIndicatorIds");
        assertEquals(2, linkedL1.size());
        assertEquals(idL1A, linkedL1.get(0).getAsString());
        assertEquals(idL1B, linkedL1.get(1).getAsString());

        JsonObject annL2 = annotations.get(1).getAsJsonObject();
        assertEquals("urn:osh:system:lane:bulk-02", annL2.get("targetUid").getAsString());
        assertEquals("BulkLane02", annL2.get("targetLabel").getAsString());
        assertEquals(1, annL2.getAsJsonArray("linkedIndicatorIds").size());
        assertEquals(idL2, annL2.getAsJsonArray("linkedIndicatorIds").get(0).getAsString());

        // Single atomic disk flush for indicators and single atomic disk flush for annotations
        assertEquals(indWritesBefore + 1, mgr.getStore().indicatorsDiskWriteCount());
        assertEquals(annWritesBefore + 1, mgr.getStore().annotationsDiskWriteCount());

        // GET /subsystems reflects dropped activeMaintenanceCount & advisoryCount and raised deferredMaintenanceCount
        ResponseCapture afterDeferResp = new ResponseCapture();
        invokeGet(servlet, "/subsystems", "viewer", Map.of(), afterDeferResp);
        assertEquals(200, afterDeferResp.status);
        JsonObject afterDeferJson = JsonParser.parseString(afterDeferResp.bodyUtf8()).getAsJsonObject();
        JsonObject afterStrip = afterDeferJson.getAsJsonObject("exceptionStrip");
        assertEquals(0, afterStrip.get("activeMaintenanceCount").getAsInt());
        assertEquals(0, afterStrip.get("advisoryCount").getAsInt());
        assertEquals(3, afterStrip.get("deferredMaintenanceCount").getAsInt());
        assertEquals(0, afterStrip.getAsJsonArray("affectedSummary").size());
        assertEquals(3, afterDeferJson.getAsJsonArray("indicators").size());

        // Verify persistence across cold store reload
        SubsystemHealthStore reloaded = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class));
        assertEquals(IndicatorState.DEFERRED_MAINTENANCE.name(), reloaded.findIndicatorById(idL1A).state);
        assertEquals(IndicatorState.DEFERRED_MAINTENANCE.name(), reloaded.findIndicatorById(idL1B).state);
        assertEquals(IndicatorState.DEFERRED_MAINTENANCE.name(), reloaded.findIndicatorById(idL2).state);
        assertEquals(2, reloaded.listAnnotations().size());

        // Batch SNOOZE_7D across both lanes with createServiceAnnotation=true and omitted note (auto grouped summary)
        long indWritesBeforeSnooze = mgr.getStore().indicatorsDiskWriteCount();
        long annWritesBeforeSnooze = mgr.getStore().annotationsDiskWriteCount();
        Map<String, Object> snoozeBody = new LinkedHashMap<>();
        snoozeBody.put("indicatorIds", List.of(idL1A, idL1B, idL2));
        snoozeBody.put("action", "SNOOZE_7D");
        snoozeBody.put("createServiceAnnotation", true);
        snoozeBody.put("serviceCategory", "OTHER");

        ResponseCapture snoozeResp = new ResponseCapture();
        invokePost(servlet, "/subsystems/acknowledge-batch", "operator", new Gson().toJson(snoozeBody), snoozeResp);
        assertEquals(200, snoozeResp.status);
        JsonObject snoozeJson = JsonParser.parseString(snoozeResp.bodyUtf8()).getAsJsonObject();
        assertEquals(3, snoozeJson.get("requestedCount").getAsInt());
        assertEquals(3, snoozeJson.get("updatedCount").getAsInt());
        assertEquals(0, snoozeJson.get("notFoundCount").getAsInt());

        String expectedSnoozeUntil = now.plus(Duration.ofDays(7)).toString();
        for (var el : snoozeJson.getAsJsonArray("indicators")) {
            JsonObject ind = el.getAsJsonObject();
            assertEquals(IndicatorState.SNOOZED.name(), ind.get("state").getAsString());
            assertTrue(ind.get("resolvedAt").isJsonNull());
            JsonObject ack = ind.getAsJsonObject("ack");
            assertEquals(expectedSnoozeUntil, ack.get("until").getAsString());
            assertTrue(ack.get("baselineRate").getAsDouble() > 0.0);
        }
        JsonArray snoozeAnns = snoozeJson.getAsJsonArray("serviceAnnotations");
        assertEquals(2, snoozeAnns.size());
        String l1Summary = snoozeAnns.get(0).getAsJsonObject().get("summary").getAsString();
        assertTrue(l1Summary.contains("SNOOZE_7D"));
        assertTrue(l1Summary.contains("BulkLane01"));
        assertTrue(l1Summary.contains(lane1Inds.get(0).get("dtcCode").getAsString()));
        assertTrue(l1Summary.contains(lane1Inds.get(1).get("dtcCode").getAsString()));
        assertEquals(indWritesBeforeSnooze + 1, mgr.getStore().indicatorsDiskWriteCount());
        assertEquals(annWritesBeforeSnooze + 1, mgr.getStore().annotationsDiskWriteCount());
    }

    @Test
    public void batchAcknowledgeResolveEnforcesPostResolutionCutoffAndSelectiveRearm() throws Exception {
        AtomicReference<Instant> currentNow = new AtomicReference<>(Instant.parse("2026-12-03T02:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return currentNow.get(); }
        };
        Path stateDir = tempFolder.newFolder("bulk-resolve-state").toPath();
        SubsystemHealthManager mgr = buildMultiLaneBulkManager(currentNow.get(), mutableClock, stateDir);

        ISensorHub hub = stubHub(Map.of("admin", List.of("admin"), "viewer", List.of("viewer")));
        Path missing = tempFolder.getRoot().toPath().resolve("absent-bulk-resolve");
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missing, mutableClock),
                new UpsStatusInspector(missing, mutableClock),
                mgr,
                LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class)
        );

        var initialEval = mgr.evaluateAndFlushNow();
        assertEquals(3, initialEval.indicators().size());
        List<String> allIds = new ArrayList<>();
        String lane2IndId = null;
        for (var ind : initialEval.indicators()) {
            allIds.add(ind.indicatorId);
            if ("urn:osh:system:lane:bulk-02".equals(ind.targetUid)) {
                lane2IndId = ind.indicatorId;
            }
        }
        assertNotNull(lane2IndId);

        long indWritesBefore = mgr.getStore().indicatorsDiskWriteCount();
        long annWritesBefore = mgr.getStore().annotationsDiskWriteCount();

        // Advance clock to 02:15 UTC and batch-RESOLVE all 3 indicators with grouped service annotations
        currentNow.set(Instant.parse("2026-12-03T02:15:00Z"));
        Map<String, Object> resolveBody = new LinkedHashMap<>();
        resolveBody.put("indicatorIds", allIds);
        resolveBody.put("action", "RESOLVE");
        resolveBody.put("note", "Completed HV and calibration service");
        resolveBody.put("createServiceAnnotation", true);
        resolveBody.put("serviceCategory", "HARDWARE_REPLACE");

        ResponseCapture resolveResp = new ResponseCapture();
        invokePost(servlet, "/subsystems/acknowledge-batch", "admin", new Gson().toJson(resolveBody), resolveResp);
        assertEquals(200, resolveResp.status);
        JsonObject resJson = JsonParser.parseString(resolveResp.bodyUtf8()).getAsJsonObject();
        assertEquals(3, resJson.get("updatedCount").getAsInt());
        assertEquals(2, resJson.getAsJsonArray("serviceAnnotations").size());
        for (var el : resJson.getAsJsonArray("indicators")) {
            JsonObject ind = el.getAsJsonObject();
            assertEquals(IndicatorState.RESOLVED.name(), ind.get("state").getAsString());
            assertEquals("2026-12-03T02:15:00Z", ind.get("resolvedAt").getAsString());
            assertTrue(ind.getAsJsonObject("ack").get("until").isJsonNull());
        }
        assertEquals(indWritesBefore + 1, mgr.getStore().indicatorsDiskWriteCount());
        assertEquals(annWritesBefore + 1, mgr.getStore().annotationsDiskWriteCount());

        // Immediate refresh at 02:16 UTC: post-resolution cutoff keeps ALL 3 indicators RESOLVED!
        currentNow.set(Instant.parse("2026-12-03T02:16:00Z"));
        ResponseCapture defResp = new ResponseCapture();
        invokeGet(servlet, "/subsystems", "viewer", Map.of(), defResp);
        assertEquals(200, defResp.status);
        JsonObject defJson = JsonParser.parseString(defResp.bodyUtf8()).getAsJsonObject();
        assertEquals(0, defJson.getAsJsonArray("indicators").size());
        assertEquals(0, defJson.getAsJsonObject("exceptionStrip").get("activeMaintenanceCount").getAsInt());

        ResponseCapture fullResp = new ResponseCapture();
        invokeGet(servlet, "/subsystems", "viewer", Map.of("includeDismissed", "true"), fullResp);
        assertEquals(200, fullResp.status);
        JsonArray fullInds = JsonParser.parseString(fullResp.bodyUtf8()).getAsJsonObject().getAsJsonArray("indicators");
        assertEquals(3, fullInds.size());
        for (var el : fullInds) {
            JsonObject ind = el.getAsJsonObject();
            assertEquals(IndicatorState.RESOLVED.name(), ind.get("state").getAsString());
            assertEquals(0, ind.getAsJsonObject("ack").get("rearmCount").getAsInt());
        }

        // Ingest 3 new post-resolvedAt fault hours ONLY on BulkLane02 -> only BulkLane02 re-arms to ACTIVE
        long t0Hour = Instant.parse("2026-12-03T02:00:00Z").getEpochSecond();
        for (int h = 1; h <= 3; h++) {
            LaneHourRollup post = new LaneHourRollup();
            post.bucketHourEpochSec = t0Hour + (h * 3600L);
            post.laneUid = "urn:osh:system:lane:bulk-02";
            post.laneLabel = "BulkLane02";
            post.equipmentFamily = "RAPISCAN_RPM";
            post.gammaSampleCount = 3600;
            post.gammaBgMean = 120.0;
            post.gammaBgP50 = 120.0;
            post.gammaBgP95 = 124.0;
            post.gammaFanoRatio = 1.04;
            post.neutronSampleCount = 3600;
            post.neutronBgMean = 1.4;
            post.gammaHighCount = 1;
            post.gammaHighQuickRecoveryCount = 1;
            mgr.ingestLaneHourRollup(post);
        }
        currentNow.set(Instant.parse("2026-12-03T07:00:00Z"));
        var rearmedEval = mgr.evaluateAndFlushNow();
        int activeCount = 0;
        int resolvedCount = 0;
        for (var ind : rearmedEval.indicators()) {
            if (lane2IndId.equals(ind.indicatorId)) {
                assertEquals(IndicatorState.ACTIVE.name(), ind.state);
                assertEquals(1, ind.ack.rearmCount);
                assertNull(ind.resolvedAt);
                activeCount++;
            } else {
                assertEquals(IndicatorState.RESOLVED.name(), ind.state);
                assertEquals(0, ind.ack.rearmCount);
                assertNotNull(ind.resolvedAt);
                resolvedCount++;
            }
        }
        assertEquals(1, activeCount);
        assertEquals(2, resolvedCount);
    }

    @Test
    public void batchAcknowledgeValidationBoundsPartialUnknownAndRbacEnforcement() throws Exception {
        Instant now = Instant.parse("2026-12-03T02:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        SubsystemHealthManager mgr = buildSeededManager(now, clock);

        ISensorHub hub = stubHub(Map.of(
                "admin", List.of("admin"),
                "operator", List.of("operator"),
                "viewer", List.of("viewer"),
                "svc-fed-hq", List.of("viewer")
        ));
        Path missing = tempFolder.getRoot().toPath().resolve("absent-bulk-rbac");
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                mgr,
                LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class)
        );

        String validId = mgr.evaluateAndFlushNow().indicators().get(0).indicatorId;

        // 1. Unauthenticated -> 401
        ResponseCapture unauth = new ResponseCapture();
        invokePost(servlet, "/subsystems/acknowledge-batch", null,
                "{\"indicatorIds\":[\"" + validId + "\"],\"action\":\"SNOOZE_24H\"}", unauth);
        assertEquals(401, unauth.status);

        // 2. Viewer and federation service accounts -> 403
        ResponseCapture viewerResp = new ResponseCapture();
        invokePost(servlet, "/subsystems/acknowledge-batch", "viewer",
                "{\"indicatorIds\":[\"" + validId + "\"],\"action\":\"SNOOZE_24H\"}", viewerResp);
        assertEquals(403, viewerResp.status);

        ResponseCapture fedResp = new ResponseCapture();
        invokePost(servlet, "/subsystems/acknowledge-batch", "svc-fed-hq",
                "{\"indicatorIds\":[\"" + validId + "\"],\"action\":\"SNOOZE_24H\"}", fedResp);
        assertEquals(403, fedResp.status);

        // 3. Empty / blank / missing indicatorIds -> 400
        for (String badIdsBody : List.of(
                "{\"indicatorIds\":[],\"action\":\"SNOOZE_24H\"}",
                "{\"indicatorIds\":[\"\",\"   \"],\"action\":\"SNOOZE_24H\"}",
                "{\"action\":\"SNOOZE_24H\"}"
        )) {
            ResponseCapture r = new ResponseCapture();
            invokePost(servlet, "/subsystems/acknowledge-batch", "operator", badIdsBody, r);
            assertEquals("Expected 400 for body: " + badIdsBody, 400, r.status);
        }

        // 4. > MAX_BATCH_ACKNOWLEDGE_IDS (101 unique IDs) -> 400
        List<String> tooManyIds = new ArrayList<>();
        for (int i = 0; i <= SubsystemHealthManager.MAX_BATCH_ACKNOWLEDGE_IDS; i++) {
            tooManyIds.add("ind-" + i);
        }
        Map<String, Object> tooManyBody = new LinkedHashMap<>();
        tooManyBody.put("indicatorIds", tooManyIds);
        tooManyBody.put("action", "SNOOZE_24H");
        ResponseCapture tooManyResp = new ResponseCapture();
        invokePost(servlet, "/subsystems/acknowledge-batch", "operator", new Gson().toJson(tooManyBody), tooManyResp);
        assertEquals(400, tooManyResp.status);

        // 5. Invalid / missing action -> 400
        for (String badActionBody : List.of(
                "{\"indicatorIds\":[\"" + validId + "\"],\"action\":\"INVALID_ACTION\"}",
                "{\"indicatorIds\":[\"" + validId + "\"]}"
        )) {
            ResponseCapture r = new ResponseCapture();
            invokePost(servlet, "/subsystems/acknowledge-batch", "operator", badActionBody, r);
            assertEquals("Expected 400 for body: " + badActionBody, 400, r.status);
        }

        // 6. Oversize body (>64 KiB) -> 413
        ResponseCapture tooBig = new ResponseCapture();
        String giant = "{\"indicatorIds\":[\"" + validId + "\"],\"action\":\"SNOOZE_24H\",\"note\":\""
                + "X".repeat(OscarServletSecurity.DEFAULT_MAX_JSON_BODY_BYTES + 1024) + "\"}";
        invokePost(servlet, "/subsystems/acknowledge-batch", "operator", giant, tooBig);
        assertEquals(OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, tooBig.status);

        // 7. All-unknown IDs -> 200 with notFoundIds populated and ZERO disk writes
        long indWritesBefore = mgr.getStore().indicatorsDiskWriteCount();
        long annWritesBefore = mgr.getStore().annotationsDiskWriteCount();
        ResponseCapture unknownOnly = new ResponseCapture();
        invokePost(servlet, "/subsystems/acknowledge-batch", "operator",
                "{\"indicatorIds\":[\"unknown-a\",\"unknown-b\"],\"action\":\"DEFER_FOR_MAINTENANCE\",\"createServiceAnnotation\":true}",
                unknownOnly);
        assertEquals(200, unknownOnly.status);
        JsonObject unknownJson = JsonParser.parseString(unknownOnly.bodyUtf8()).getAsJsonObject();
        assertEquals(2, unknownJson.get("requestedCount").getAsInt());
        assertEquals(0, unknownJson.get("updatedCount").getAsInt());
        assertEquals(2, unknownJson.get("notFoundCount").getAsInt());
        assertEquals(0, unknownJson.getAsJsonArray("indicators").size());
        assertEquals(0, unknownJson.getAsJsonArray("serviceAnnotations").size());
        assertEquals("unknown-a", unknownJson.getAsJsonArray("notFoundIds").get(0).getAsString());
        assertEquals("unknown-b", unknownJson.getAsJsonArray("notFoundIds").get(1).getAsString());
        assertEquals(indWritesBefore, mgr.getStore().indicatorsDiskWriteCount());
        assertEquals(annWritesBefore, mgr.getStore().annotationsDiskWriteCount());

        // 8. Direct manager null action validation throws IllegalArgumentException
        assertThrows(IllegalArgumentException.class, () ->
                mgr.acknowledgeIndicatorsBatch(List.of(validId), null, "note", "operator", false, null));
    }

    @Test
    public void subsystemsEndpointSerializesStructuredScalarMetricsAndHandlesLegacyIndicatorReload() throws Exception {
        Instant now = Instant.parse("2026-12-03T18:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("metrics-rest-state").toPath();
        Path hostStatusPath = tempFolder.newFile("host-health-status.json").toPath();
        Files.writeString(hostStatusPath, String.format(java.util.Locale.US,
                "{\"schemaVersion\":1,\"updatedAt\":\"%s\",\"osFamily\":\"Ubuntu 24.04\",\"ssdModel\":\"Samsung NVMe\","
                        + "\"nvmeWearPctUsed\":84.0,\"nvmeAvailableSparePct\":12.0,\"nvmeMediaErrors\":2,"
                        + "\"hoursSinceVerifiedBackup\":60.0,\"backupEnabled\":true,"
                        + "\"diskUsedPct\":86.5,\"diskUsedBytes\":432500000000,\"diskTotalBytes\":500000000000,"
                        + "\"cpuTempCMax\":82.0,\"cpuThermalThrottleCount\":10,\"nicLinkSpeedMbps\":1000,"
                        + "\"ntpOffsetMs\":12.0,\"ntpSynced\":true}",
                now.toString()), StandardCharsets.UTF_8);

        Path missing = tempFolder.getRoot().toPath().resolve("absent-metrics-" + System.nanoTime());
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null,
                new OSCARServiceConfig(),
                new SubsystemDiagnosticsConfig(),
                stateDir,
                new HostHealthStatusInspector(hostStatusPath, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class)
        );

        long endHour = now.getEpochSecond();

        // 1. Lane with DIAG-GAMMA-DIURNAL + DIAG-CAM-OPTICS-OCR + DIAG-OCC-SPEED-ANOMALY
        for (int h = 120; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            int hr = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();
            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = ts;
            r.laneUid = "urn:osh:system:lane:metrics-01";
            r.laneLabel = "MetricsLane01";
            r.equipmentFamily = "RAPISCAN_RPM";
            r.gammaSampleCount = 3600;
            int dayOfMonth = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getDayOfMonth();
            double afternoonPeak = (hr == 15 && dayOfMonth % 2 == 1) ? 165.0
                    : (hr == 17 && dayOfMonth % 2 == 0) ? 165.0
                    : (hr >= 15 && hr <= 17) ? 160.0 : 120.0;
            r.gammaBgMean = afternoonPeak;
            r.gammaBgP50 = r.gammaBgMean;
            r.gammaBgP95 = r.gammaBgMean * 1.04;
            r.gammaFanoRatio = 1.05;
            r.gammaChannelMeans = (hr >= 15 && hr <= 17)
                    ? new double[]{31.0, 50.0, 31.0, 50.0}
                    : new double[]{30.0, 30.0, 30.0, 30.0};
            r.neutronSampleCount = 3600;
            r.neutronBgMean = 1.4;

            // Camera / Optics / OCR degradation (baseline P50=0.90 -> recent 24h P50=0.60 across 48 attempts)
            if (h >= 24) {
                r.ocrAttemptCount = 4;
                r.ocrSuccessCount = 4;
                r.ocrConfidenceP50 = 0.90;
            } else {
                r.ocrAttemptCount = 2;
                r.ocrSuccessCount = 2;
                r.ocrConfidenceP50 = 0.60;
                if (h < 8) {
                    r.cameraDisconnectCount = 1;
                    r.cameraOfflineSeconds = 180;
                }
                if (h < 6) {
                    r.webrelayErrorCount = 1;
                }
            }
            if (hr == 2 && h <= 72) {
                r.nightLowLumaPct = 88.0;
            }

            // Occupancy/speed anomalies (ghosts, missing speed, high modal speed, high gamma alarm rate)
            r.occupancyCount = 10;
            r.speedSampleCount = 4;
            r.speedMissingOrZero = 6;
            r.speedModeKph = 24.0;
            r.gammaAlarmCount = 1;
            if (h < 24) {
                r.ghostOccupancyLt1s = 2;
            }
            mgr.ingestLaneHourRollup(r);
        }

        // 2. Lane with DIAG-GAMMA-HV-SHORT (bidirectional spikes + high Fano + repeated Gamma Low on g2)
        for (int h = 48; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = ts;
            r.laneUid = "urn:osh:system:lane:metrics-02";
            r.laneLabel = "MetricsLane02";
            r.equipmentFamily = "RAPISCAN_RPM";
            r.gammaSampleCount = 3600;
            r.gammaBgMean = 120.0;
            r.gammaBgP50 = 120.0;
            r.gammaBgP95 = 125.0;
            r.gammaFanoRatio = (h < 10) ? 7.4 : 1.05;
            r.gammaChannelMeans = new double[]{30.0, 30.0, 30.0, 30.0};
            r.gammaChannelFano = (h < 10)
                    ? new double[]{1.05, 7.4, 1.05, 1.05}
                    : new double[]{1.05, 1.05, 1.05, 1.05};
            r.gammaChannelBidirectionalSpikes = (h < 10) ? new int[]{0, 3, 0, 0} : new int[]{0, 0, 0, 0};
            if (h < 6) {
                r.gammaLowCount = 1;
            }
            r.neutronSampleCount = 3600;
            r.neutronBgMean = 1.4;
            r.occupancyCount = 4;
            r.speedSampleCount = 4;
            r.speedModeKph = 8.0;
            mgr.ingestLaneHourRollup(r);
        }

        // 3. Lane with recent DIAG-WEATHER-RAINFALL (+33.3% washout + 3h decay tail)
        for (int h = 48; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = ts;
            r.laneUid = "urn:osh:system:lane:metrics-03";
            r.laneLabel = "MetricsLane03";
            r.equipmentFamily = "RAPISCAN_RPM";
            r.gammaSampleCount = 3600;
            double g = 120.0;
            if (h == 4) g = 160.0;
            else if (h == 3) g = 148.0;
            else if (h == 2) g = 134.0;
            else if (h == 1) g = 124.0;
            r.gammaBgMean = g;
            r.gammaBgP50 = g;
            r.gammaBgP95 = g * 1.02;
            r.gammaFanoRatio = 1.04;
            r.gammaChannelMeans = new double[]{g / 4.0, g / 4.0, g / 4.0, g / 4.0};
            r.neutronSampleCount = 3600;
            r.neutronBgMean = 1.5;
            r.occupancyCount = 4;
            r.speedSampleCount = 4;
            r.speedModeKph = 8.0;
            mgr.ingestLaneHourRollup(r);
        }

        // 4. Host rollups with CPU thermal throttling + TLS expiry
        for (int h = 5; h >= 1; h--) {
            HostHourRollup hr = new HostHourRollup();
            hr.bucketHourEpochSec = endHour - (h * 3600L);
            hr.cpuTempCMax = 89.0;
            hr.cpuThermalThrottleDelta = 2;
            hr.diskUsedPct = 86.5;
            hr.tlsCertDaysRemaining = 12;
            mgr.getStore().upsertHostRollup(hr);
        }

        // 5. Correlated 3-lane network disconnect burst within <=3s
        long burstMs = now.minusSeconds(1800).toEpochMilli();
        mgr.recordDisconnectEvent(new DisconnectEvent(burstMs, "urn:osh:system:lane:metrics-01", "MetricsLane01", 45));
        mgr.recordDisconnectEvent(new DisconnectEvent(burstMs + 400, "urn:osh:system:lane:metrics-02", "MetricsLane02", 45));
        mgr.recordDisconnectEvent(new DisconnectEvent(burstMs + 800, "urn:osh:system:lane:metrics-03", "MetricsLane03", 45));

        mgr.evaluateAndFlushNow();

        ISensorHub hub = stubHub(Map.of("viewer", List.of("viewer")));
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                mgr,
                LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class)
        );

        ResponseCapture resp = new ResponseCapture();
        invokeGet(servlet, "/subsystems", "viewer", Map.of("windowDays", "30"), resp);
        assertEquals(200, resp.status);
        JsonObject subJson = JsonParser.parseString(resp.bodyUtf8()).getAsJsonObject();

        // Verify structured fields on activeWeatherNotice
        assertTrue(subJson.has("activeWeatherNotice") && subJson.get("activeWeatherNotice").isJsonObject());
        JsonObject wx = subJson.getAsJsonObject("activeWeatherNotice");
        assertEquals(1, wx.get("affectedLanesCount").getAsInt());
        assertEquals(33.3, wx.get("peakRisePct").getAsDouble(), 0.2);
        assertEquals(3.0, wx.get("decayHours").getAsDouble(), 0.1);
        assertFalse(wx.get("summary").getAsString().isBlank());

        // Verify structured fields on correlatedOutageGroups
        JsonArray outages = subJson.getAsJsonArray("correlatedOutageGroups");
        assertEquals(1, outages.size());
        JsonObject outage0 = outages.get(0).getAsJsonObject();
        assertEquals(3, outage0.get("affectedLaneCount").getAsInt());
        assertEquals(3, outage0.get("windowSeconds").getAsInt());

        // Map indicators by DTC code and verify every indicator emits strictly scalar metrics + legacy English fields
        Map<String, JsonObject> byDtc = new LinkedHashMap<>();
        for (JsonElement el : subJson.getAsJsonArray("indicators")) {
            JsonObject indObj = el.getAsJsonObject();
            String code = indObj.get("dtcCode").getAsString();
            byDtc.put(code, indObj);

            assertTrue("Missing metrics object on " + code, indObj.has("metrics") && indObj.get("metrics").isJsonObject());
            JsonObject mObj = indObj.getAsJsonObject("metrics");
            assertTrue("Expected non-empty metrics on " + code, mObj.size() > 0);
            for (Map.Entry<String, JsonElement> entry : mObj.entrySet()) {
                assertTrue("Metric " + code + "." + entry.getKey() + " must be JSON scalar primitive",
                        entry.getValue().isJsonPrimitive());
                assertFalse("Internal advisor prose key must not leak into indicator.metrics: " + entry.getKey(),
                        Set.of("detail", "channelDetail", "shiftDetail", "affectedChannels").contains(entry.getKey()));
            }
            // Legacy English fields remain intact for REST clients, reports, and ServiceLoader plugins
            assertFalse("observedText preserved for " + code, indObj.get("observedText").getAsString().isBlank());
            assertFalse("operatorImpact preserved for " + code, indObj.get("operatorImpact").getAsString().isBlank());
            assertTrue("possibleCauses preserved for " + code, indObj.getAsJsonArray("possibleCauses").size() >= 1);
            assertTrue("recommendedChecks preserved for " + code, indObj.getAsJsonArray("recommendedChecks").size() >= 1);
        }

        // Verify DIAG-CAM-OPTICS-OCR canonical keys (including OCR drop parameters)
        JsonObject camMetrics = byDtc.get(DtcCode.DIAG_CAM_OPTICS_OCR.code()).getAsJsonObject("metrics");
        assertTrue(camMetrics.get("ocrConfidenceDrop").getAsBoolean());
        assertEquals(33.3, camMetrics.get("ocrDropPct").getAsDouble(), 0.2);
        assertEquals(0.90, camMetrics.get("ocrBaselineP50").getAsDouble(), 0.01);
        assertEquals(0.60, camMetrics.get("ocrRecentP50").getAsDouble(), 0.01);
        assertTrue(camMetrics.get("ocrAttempts").getAsInt() >= 40);
        assertTrue(camMetrics.get("rtspChurn").getAsBoolean());
        assertTrue(camMetrics.get("cameraDrops24h").getAsInt() >= 6);
        assertTrue(camMetrics.get("cameraOfflineSec24h").getAsInt() >= 900);
        assertTrue(camMetrics.get("nightLowLuma").getAsBoolean());
        assertTrue(camMetrics.get("nightLowLumaDays").getAsInt() >= 2);
        assertTrue(camMetrics.get("webrelayErrors").getAsBoolean());
        assertTrue(camMetrics.get("webrelayErrorCount24h").getAsInt() >= 5);

        // Verify DIAG-GAMMA-DIURNAL canonical keys
        JsonObject diurnalMetrics = byDtc.get(DtcCode.DIAG_GAMMA_DIURNAL.code()).getAsJsonObject("metrics");
        assertTrue(diurnalMetrics.get("maxSwingPct").getAsDouble() >= 25.0);
        assertTrue(diurnalMetrics.has("peerRatio"));
        assertTrue(diurnalMetrics.get("flaggedDays").getAsInt() >= 3);
        assertTrue(diurnalMetrics.get("windowDays").getAsInt() >= 5);
        assertEquals("15:00-17:00", diurnalMetrics.get("peakWindowUtc").getAsString());
        assertEquals("g2, g4", diurnalMetrics.get("affectedChannelIds").getAsString());

        // Verify DIAG-GAMMA-HV-SHORT canonical keys
        JsonObject hvMetrics = byDtc.get(DtcCode.DIAG_GAMMA_HV_SHORT.code()).getAsJsonObject("metrics");
        assertEquals(10, hvMetrics.get("badHours24h").getAsInt());
        assertEquals(7.4, hvMetrics.get("maxFano").getAsDouble(), 0.05);
        assertEquals(0, hvMetrics.get("stuckOrDeadHours").getAsInt());
        assertTrue(hvMetrics.get("bidirectionalSpikes").getAsBoolean());
        assertTrue(hvMetrics.get("repeatedGammaLow").getAsBoolean());
        assertEquals(6, hvMetrics.get("gammaLow7d").getAsInt());
        assertEquals(6, hvMetrics.get("gammaLow24h").getAsInt());
        assertEquals("g2", hvMetrics.get("affectedChannel").getAsString());

        // Verify DIAG-OCC-SPEED-ANOMALY canonical keys
        JsonObject occMetrics = byDtc.get(DtcCode.DIAG_OCC_SPEED_ANOMALY.code()).getAsJsonObject("metrics");
        assertTrue(occMetrics.get("ghostOccupancy").getAsBoolean());
        assertTrue(occMetrics.get("missingSpeed").getAsBoolean());
        assertTrue(occMetrics.get("highModalSpeed").getAsBoolean());
        assertTrue(occMetrics.get("highGammaAlarmRate").getAsBoolean());
        assertFalse(occMetrics.get("deadOccupancySensor").getAsBoolean());
        assertFalse(occMetrics.get("stuckEveryOccAlarming").getAsBoolean());
        assertEquals(48, occMetrics.get("ghostCount24h").getAsInt());
        assertEquals(60.0, occMetrics.get("missingSpeedPct").getAsDouble(), 0.2);
        assertEquals(24.0, occMetrics.get("modalSpeedKph").getAsDouble(), 0.2);
        assertEquals(10.0, occMetrics.get("gammaAlarmRatePct").getAsDouble(), 0.2);
        assertEquals(10.0, occMetrics.get("alarmRate24hPct").getAsDouble(), 0.2);
        assertTrue(occMetrics.get("occCount24h").getAsInt() >= 240);

        // Verify DIAG-HOST-STORAGE-THERMAL canonical keys
        JsonObject hostMetrics = byDtc.get(DtcCode.DIAG_HOST_STORAGE_THERMAL.code()).getAsJsonObject("metrics");
        assertTrue(hostMetrics.get("nvmeIssue").getAsBoolean());
        assertEquals(84.0, hostMetrics.get("nvmeWearPct").getAsDouble(), 0.1);
        assertEquals(12.0, hostMetrics.get("nvmeSparePct").getAsDouble(), 0.1);
        assertEquals(2L, hostMetrics.get("nvmeMediaErrors").getAsLong());
        assertTrue(hostMetrics.get("thermalThrottle").getAsBoolean());
        assertEquals(5, hostMetrics.get("thermalThrottleHours24h").getAsInt());
        assertTrue(hostMetrics.get("diskPressure").getAsBoolean());
        assertEquals(86.5, hostMetrics.get("diskUsedPct").getAsDouble(), 0.1);
        assertEquals(0.0, hostMetrics.get("diskDaysTo85").getAsDouble(), 0.1);
        assertTrue(hostMetrics.get("staleBackup").getAsBoolean());
        assertEquals(60.0, hostMetrics.get("backupAgeHours").getAsDouble(), 0.1);
        assertTrue(hostMetrics.get("tlsExpiring").getAsBoolean());
        assertEquals(12, hostMetrics.get("tlsDaysRemaining").getAsInt());

        // Verify drilldownLinks.laneView is strictly null for non-lane targets and populated only for real lanes
        JsonObject hostLinks = byDtc.get(DtcCode.DIAG_HOST_STORAGE_THERMAL.code()).getAsJsonObject("drilldownLinks");
        assertTrue("Host indicator drilldownLinks.laneView must be null",
                !hostLinks.has("laneView") || hostLinks.get("laneView").isJsonNull());
        JsonObject netLinks = byDtc.get(DtcCode.DIAG_NET_CORRELATED_DROP.code()).getAsJsonObject("drilldownLinks");
        assertTrue("Network indicator drilldownLinks.laneView must be null",
                !netLinks.has("laneView") || netLinks.get("laneView").isJsonNull());
        JsonObject diurnalLinks = byDtc.get(DtcCode.DIAG_GAMMA_DIURNAL.code()).getAsJsonObject("drilldownLinks");
        assertEquals("/lane-view?name=MetricsLane01", diurnalLinks.get("laneView").getAsString());

        // Verify exceptionStrip.affectedSummary exposes domain/subsystemType and sets laneView=null for host/network targets
        JsonArray affected = subJson.getAsJsonObject("exceptionStrip").getAsJsonArray("affectedSummary");
        boolean sawHostAffected = false;
        boolean sawLaneAffected = false;
        for (JsonElement el : affected) {
            JsonObject item = el.getAsJsonObject();
            String dtc = item.has("dtcCode") && !item.get("dtcCode").isJsonNull() ? item.get("dtcCode").getAsString() : "";
            if (DtcCode.DIAG_HOST_STORAGE_THERMAL.code().equals(dtc)) {
                sawHostAffected = true;
                assertEquals("HOST", item.get("domain").getAsString());
                assertTrue("Host affectedSummary item must have laneView == null",
                        !item.has("laneView") || item.get("laneView").isJsonNull());
            } else if (DtcCode.DIAG_GAMMA_DIURNAL.code().equals(dtc)) {
                sawLaneAffected = true;
                assertEquals("SENSORS", item.get("domain").getAsString());
                assertEquals("/lane-view?name=MetricsLane01", item.get("laneView").getAsString());
            }
        }
        assertTrue("Expected DIAG-HOST-STORAGE-THERMAL in exceptionStrip.affectedSummary", sawHostAffected);
        assertTrue("Expected DIAG-GAMMA-DIURNAL in exceptionStrip.affectedSummary", sawLaneAffected);

        // Verify reload compatibility when an older indicators.v1.json lacks "metrics" or sets it to null
        Path legacyStateDir = tempFolder.newFolder("legacy-indicators-state").toPath();
        Path legacyRoot = legacyStateDir.resolve(SubsystemHealthStore.ROOT_DIR_NAME);
        Files.createDirectories(legacyRoot);
        String legacyJson = "{\"schemaVersion\":1,\"updatedAt\":\"" + now + "\",\"indicators\":["
                + "{\"indicatorId\":\"legacy-1\",\"dtcCode\":\"DIAG-TAMPER-FLAP\",\"domain\":\"SENSORS\","
                + "\"severity\":\"ADVISORY\",\"subsystemType\":\"TAMPER\",\"targetUid\":\"lane-old-1\","
                + "\"targetLabel\":\"LegacyLane01\",\"state\":\"ACTIVE\",\"observedText\":\"Legacy text\"},"
                + "{\"indicatorId\":\"legacy-2\",\"dtcCode\":\"DIAG-GAMMA-DRIFT\",\"domain\":\"SENSORS\","
                + "\"severity\":\"ADVISORY\",\"subsystemType\":\"GAMMA\",\"targetUid\":\"lane-old-2\","
                + "\"targetLabel\":\"LegacyLane02\",\"state\":\"ACTIVE\",\"metrics\":null,\"observedText\":\"Legacy null\"}"
                + "]}";
        Files.writeString(legacyRoot.resolve(SubsystemHealthStore.INDICATORS_FILE_NAME), legacyJson, StandardCharsets.UTF_8);

        SubsystemHealthStore reloadedStore = new SubsystemHealthStore(
                legacyStateDir, 90, clock, LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class));
        Map<String, DiagnosticIndicator> loaded = reloadedStore.snapshotIndicatorsByKey();
        assertEquals(2, loaded.size());
        DiagnosticIndicator leg1 = loaded.get("DIAG-TAMPER-FLAP|lane-old-1");
        DiagnosticIndicator leg2 = loaded.get("DIAG-GAMMA-DRIFT|lane-old-2");
        assertNotNull(leg1);
        assertNotNull(leg2);
        assertNotNull("Legacy indicator missing metrics must initialize to empty map", leg1.metrics);
        assertTrue(leg1.metrics.isEmpty());
        assertNotNull("Legacy indicator with metrics:null must initialize to empty map", leg2.metrics);
        assertTrue(leg2.metrics.isEmpty());
        assertEquals(Map.of(), leg1.toMap().get("metrics"));
        assertEquals(Map.of(), leg2.toMap().get("metrics"));
    }

    private SubsystemHealthManager buildMultiLaneBulkManager(Instant now, Clock clock, Path stateDir) throws Exception {
        OSCARServiceConfig oscarCfg = new OSCARServiceConfig();
        oscarCfg.nodeId = "BULK-TEST-NODE";
        oscarCfg.nodeName = "Bulk Triage Terminal";

        Path missing = tempFolder.getRoot().toPath().resolve("absent-bulk-" + System.nanoTime());
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null,
                oscarCfg,
                new SubsystemDiagnosticsConfig(),
                stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class)
        );

        long endHour = now.getEpochSecond();
        for (int h = 120; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            int hr = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();

            // Lane 1: triggers BOTH DIAG-GAMMA-DIURNAL and DIAG-GAMMA-HIGH-REPEAT on the same target
            LaneHourRollup r1 = new LaneHourRollup();
            r1.bucketHourEpochSec = ts;
            r1.laneUid = "urn:osh:system:lane:bulk-01";
            r1.laneLabel = "BulkLane01";
            r1.equipmentFamily = "RAPISCAN_RPM";
            r1.gammaSampleCount = 3600;
            r1.gammaBgMean = (hr >= 15 && hr <= 17) ? 162.0 : 120.0;
            r1.gammaBgP50 = r1.gammaBgMean;
            r1.gammaBgP95 = r1.gammaBgMean * 1.04;
            r1.gammaFanoRatio = 1.05;
            r1.gammaChannelMeans = (hr >= 15 && hr <= 17)
                    ? new double[]{31.0, 50.0, 31.0, 50.0}
                    : new double[]{30.0, 30.0, 30.0, 30.0};
            r1.neutronSampleCount = 3600;
            r1.neutronBgMean = 1.4;
            if (h == 0 || h == 4 || h == 8 || h == 30 || h == 50) {
                r1.gammaHighCount = 1;
                r1.gammaHighQuickRecoveryCount = 1;
            }
            mgr.ingestLaneHourRollup(r1);

            // Lane 2: triggers DIAG-GAMMA-HIGH-REPEAT on a second lane target
            LaneHourRollup r2 = new LaneHourRollup();
            r2.bucketHourEpochSec = ts;
            r2.laneUid = "urn:osh:system:lane:bulk-02";
            r2.laneLabel = "BulkLane02";
            r2.equipmentFamily = "RAPISCAN_RPM";
            r2.gammaSampleCount = 3600;
            r2.gammaBgMean = 120.0;
            r2.gammaBgP50 = 120.0;
            r2.gammaBgP95 = 124.0;
            r2.gammaFanoRatio = 1.04;
            r2.gammaChannelMeans = new double[]{30.0, 30.0, 30.0, 30.0};
            r2.neutronSampleCount = 3600;
            r2.neutronBgMean = 1.4;
            if (h == 0 || h == 4 || h == 8 || h == 30 || h == 50) {
                r2.gammaHighCount = 1;
                r2.gammaHighQuickRecoveryCount = 1;
            }
            mgr.ingestLaneHourRollup(r2);
        }
        mgr.evaluateAndFlushNow();
        return mgr;
    }

    @SuppressWarnings("unchecked")
    private static void assertStateVisible(
            SubsystemHealthManager mgr,
            String indicatorId,
            String expectedState,
            boolean expectInDefault
    ) {
        Map<String, Object> defaultPayload = mgr.getSubsystemsPayload(null, null, false, 30);
        List<Map<String, Object>> defInds = (List<Map<String, Object>>) defaultPayload.get("indicators");
        Map<String, Object> inDef = defInds.stream()
                .filter(m -> indicatorId.equals(m.get("indicatorId")))
                .findFirst().orElse(null);
        if (expectInDefault) {
            assertNotNull("Expected indicator visible in default GET /subsystems for state " + expectedState, inDef);
            assertEquals(expectedState, inDef.get("state"));
        } else {
            assertNull("Expected RESOLVED indicator hidden in default GET /subsystems", inDef);
        }

        Map<String, Object> fullPayload = mgr.getSubsystemsPayload(null, null, true, 30);
        List<Map<String, Object>> fullInds = (List<Map<String, Object>>) fullPayload.get("indicators");
        Map<String, Object> inFull = fullInds.stream()
                .filter(m -> indicatorId.equals(m.get("indicatorId")))
                .findFirst().orElse(null);
        assertNotNull("Expected indicator visible in includeDismissed=true GET /subsystems", inFull);
        assertEquals(expectedState, inFull.get("state"));
    }

    private SubsystemHealthManager buildSeededManager(Instant now, Clock clock) throws Exception {
        OSCARServiceConfig oscarCfg = new OSCARServiceConfig();
        oscarCfg.nodeId = "PORT-ALPHA-NODE";
        oscarCfg.nodeName = "Port Alpha Terminal";

        Path stateDir = tempFolder.newFolder("mgr-state-" + System.nanoTime()).toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent-" + System.nanoTime());
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null,
                oscarCfg,
                new SubsystemDiagnosticsConfig(),
                stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SubsystemHealthApiReportAndPrivacyTest.class)
        );

        // Seed 5 days of diurnal afternoon oscillation on PortAlpha-Lane07
        long endHour = now.getEpochSecond();
        for (int h = 120; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            int hr = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();
            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = ts;
            r.laneUid = "urn:osh:system:lane:port-alpha-07";
            r.laneLabel = "PortAlpha-Lane07";
            r.equipmentFamily = "RAPISCAN_RPM";
            r.gammaSampleCount = 3600;
            r.gammaBgMean = (hr >= 15 && hr <= 17) ? 162.0 : 120.0;
            r.gammaBgP50 = r.gammaBgMean;
            r.gammaBgP95 = r.gammaBgMean * 1.04;
            r.gammaFanoRatio = 1.05;
            r.gammaChannelMeans = (hr >= 15 && hr <= 17)
                    ? new double[]{31.0, 50.0, 31.0, 50.0}
                    : new double[]{30.0, 30.0, 30.0, 30.0};
            r.neutronSampleCount = 3600;
            r.neutronBgMean = 1.4;
            mgr.ingestLaneHourRollup(r);
        }
        mgr.addServiceAnnotation(
                AnnotationScopeType.LANE,
                "urn:osh:system:lane:port-alpha-07",
                "PortAlpha-Lane07",
                now.minusSeconds(86_400L).toString(),
                ServiceCategory.CALIBRATION,
                "Baseline check completed",
                "admin",
                List.of()
        );
        mgr.evaluateAndFlushNow();
        return mgr;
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

    private static void invokeGet(
            SystemDiagnosticsServlet servlet, String pathInfo, String user, Map<String, String> params, ResponseCapture resp
    ) throws Exception {
        servlet.service(stubRequest("GET", pathInfo, user, params, null), resp.proxy());
    }

    private static void invokePost(
            SystemDiagnosticsServlet servlet, String pathInfo, String user, String jsonBody, ResponseCapture resp
    ) throws Exception {
        servlet.service(stubRequest("POST", pathInfo, user, Map.of(), jsonBody), resp.proxy());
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
