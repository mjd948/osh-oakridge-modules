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

package com.botts.impl.service.oscar.diagnostics;

import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.diagnostics.health.HostHealthStatusInspector;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentManager;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemDiagnosticsConfig;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.system.lane.AdjudicationControl.AdjudicationAuditEvent;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.Adjudication.ProvenanceMetadata;
import org.sensorhub.impl.utils.rad.model.Adjudication.SecondaryInspectionStatus;
import org.sensorhub.impl.utils.rad.model.Adjudication.SubmissionMode;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SystemDiagnosticsServletTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void upsStatusEndpointEnforcesAuthAndReturnsJsonWithNoStore() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T18:00:00Z"), ZoneOffset.UTC);
        Path missingTls = tempFolder.getRoot().toPath().resolve("missing-tls.pem");
        Path upsFile = tempFolder.newFile("ups-status.json").toPath();
        Files.writeString(upsFile, """
                {
                  "configured": true,
                  "status": "ON_BATTERY",
                  "driver": "nut",
                  "upsName": "ups0",
                  "model": "Eaton 5P",
                  "onBattery": true,
                  "batteryChargePct": 78.0,
                  "batteryRuntimeSeconds": 1320,
                  "loadPct": 31.0,
                  "updatedAt": "2026-12-01T17:59:52Z"
                }
                """, StandardCharsets.UTF_8);

        ISensorHub hub = stubHub(Map.of(
                "admin", List.of("admin"),
                "operator", List.of("operator"),
                "viewer", List.of("viewer"),
                "svc-fed-node1", List.of("operator")
        ));
        var servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missingTls, clock),
                new UpsStatusInspector(upsFile, clock),
                LoggerFactory.getLogger(SystemDiagnosticsServletTest.class)
        );

        ResponseCapture unauth = new ResponseCapture();
        servlet.doGet(stubRequest("/ups-status", null), unauth.proxy());
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, unauth.status);

        ResponseCapture fedSvc = new ResponseCapture();
        servlet.doGet(stubRequest("/ups-status", "svc-fed-node1"), fedSvc.proxy());
        assertEquals(HttpServletResponse.SC_FORBIDDEN, fedSvc.status);

        ResponseCapture viewerResp = new ResponseCapture();
        servlet.doGet(stubRequest("/ups-status", "viewer"), viewerResp.proxy());
        assertEquals(HttpServletResponse.SC_OK, viewerResp.status);
        assertEquals("no-store", viewerResp.headers.get("Cache-Control"));
        assertEquals("nosniff", viewerResp.headers.get("X-Content-Type-Options"));

        JsonObject json = JsonParser.parseString(viewerResp.bodyUtf8()).getAsJsonObject();
        assertTrue(json.get("configured").getAsBoolean());
        assertTrue(json.get("available").getAsBoolean());
        assertFalse(json.get("stale").getAsBoolean());
        assertEquals(UpsStatusInspector.STATUS_ON_BATTERY, json.get("status").getAsString());
        assertEquals("Eaton 5P", json.get("model").getAsString());
        assertEquals(78.0, json.get("batteryChargePct").getAsDouble(), 0.01);
        assertEquals(1320L, json.get("batteryRuntimeSeconds").getAsLong());

        // Missing file returns 200 UNCONFIGURED (never 500)
        Path absentUps = tempFolder.getRoot().toPath().resolve("absent-ups.json");
        var unconfiguredServlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missingTls, clock),
                new UpsStatusInspector(absentUps, clock),
                LoggerFactory.getLogger(SystemDiagnosticsServletTest.class)
        );
        ResponseCapture uncfgResp = new ResponseCapture();
        unconfiguredServlet.doGet(stubRequest("/ups-status", "operator"), uncfgResp.proxy());
        assertEquals(HttpServletResponse.SC_OK, uncfgResp.status);
        JsonObject uncfgJson = JsonParser.parseString(uncfgResp.bodyUtf8()).getAsJsonObject();
        assertFalse(uncfgJson.get("configured").getAsBoolean());
        assertEquals(UpsStatusInspector.STATUS_UNCONFIGURED, uncfgJson.get("status").getAsString());
    }

    @Test
    public void operatorAssessmentEndpointsEnforceRbacFederationAccessAndCsrf() throws Exception {
        Instant now = Instant.parse("2026-12-03T15:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path missing = tempFolder.getRoot().toPath().resolve("missing");
        Path stateDir = tempFolder.newFolder("op-assess-servlet").toPath();

        ISensorHub hub = stubHub(Map.of(
                "admin", List.of("admin"),
                "operator", List.of("operator"),
                "viewer", List.of("viewer"),
                "svc-fed-hq", List.of("viewer")
        ));
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        cfg.nodeId = "port-delta";
        cfg.nodeName = "Port Delta";
        OperatorAssessmentManager opMgr = new OperatorAssessmentManager(
                hub, cfg, stateDir, clock, LoggerFactory.getLogger(SystemDiagnosticsServletTest.class));

        Adjudication adj = new Adjudication.Builder()
                .feedback(Adjudication.appendProvenanceMetadata("Bulk clear",
                        new ProvenanceMetadata(SubmissionMode.BULK_UI, "batch-1", 5, 3.0)))
                .adjudicationCode(6)
                .isotopes(List.of())
                .secondaryInspectionStatus(SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId("occ-1")
                .vehicleId("TRK-1")
                .build();
        opMgr.recordLiveAdjudication(new AdjudicationAuditEvent(
                "urn:osh:lane:l1", "Lane01", "occ-1", "cmd-1", "operator",
                now.minusSeconds(120), now.minusSeconds(135), true, null, true, false, adj));

        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                null,
                opMgr,
                LoggerFactory.getLogger(SystemDiagnosticsServletTest.class)
        );

        Map<String, String> rangeParams = Map.of(
                "start", now.minusSeconds(3600).toString(),
                "end", now.plusSeconds(60).toString()
        );

        // 1. Unauthenticated -> 401
        ResponseCapture unauth = new ResponseCapture();
        servlet.doGet(stubRequest("/operator-assessment", null, rangeParams, Map.of(), null), unauth.proxy());
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, unauth.status);

        // 2. Local viewer -> 403
        ResponseCapture viewer = new ResponseCapture();
        servlet.doGet(stubRequest("/operator-assessment", "viewer", rangeParams, Map.of(), null), viewer.proxy());
        assertEquals(HttpServletResponse.SC_FORBIDDEN, viewer.status);

        // 3. Local operator -> 403
        ResponseCapture op = new ResponseCapture();
        servlet.doGet(stubRequest("/operator-assessment", "operator", rangeParams, Map.of(), null), op.proxy());
        assertEquals(HttpServletResponse.SC_FORBIDDEN, op.status);

        // 4. Local admin -> 200 with no-store & nosniff & full payload
        ResponseCapture adminResp = new ResponseCapture();
        servlet.doGet(stubRequest("/operator-assessment", "admin", rangeParams, Map.of(), null), adminResp.proxy());
        assertEquals(HttpServletResponse.SC_OK, adminResp.status);
        assertEquals("no-store", adminResp.headers.get("Cache-Control"));
        assertEquals("nosniff", adminResp.headers.get("X-Content-Type-Options"));
        JsonObject adminJson = JsonParser.parseString(adminResp.bodyUtf8()).getAsJsonObject();
        assertEquals(1, adminJson.get("schemaVersion").getAsInt());
        assertEquals("Port Delta", adminJson.get("siteName").getAsString());
        assertEquals(1, adminJson.getAsJsonArray("operators").size());
        assertEquals(1, adminJson.getAsJsonArray("recentBulkBatches").size());

        // 5. Authenticated federation service account svc-fed-* -> 200 with no-store & nosniff
        Map<String, String> noBatchParams = new HashMap<>(rangeParams);
        noBatchParams.put("includeBatches", "false");
        ResponseCapture fedResp = new ResponseCapture();
        servlet.doGet(stubRequest("/operator-assessment", "svc-fed-hq", noBatchParams, Map.of(), null), fedResp.proxy());
        assertEquals(HttpServletResponse.SC_OK, fedResp.status);
        assertEquals("no-store", fedResp.headers.get("Cache-Control"));
        assertEquals("nosniff", fedResp.headers.get("X-Content-Type-Options"));
        JsonObject fedJson = JsonParser.parseString(fedResp.bodyUtf8()).getAsJsonObject();
        assertEquals(1, fedJson.getAsJsonArray("operators").size());
        assertEquals(0, fedJson.getAsJsonArray("recentBulkBatches").size());

        // 6. Unprivileged svc-fed-unknown -> 403
        ResponseCapture badFed = new ResponseCapture();
        servlet.doGet(stubRequest("/operator-assessment", "svc-fed-unknown", rangeParams, Map.of(), null), badFed.proxy());
        assertEquals(HttpServletResponse.SC_FORBIDDEN, badFed.status);

        // 7. POST /operator-assessment/backfill RBAC + CSRF
        ResponseCapture bfUnauth = new ResponseCapture();
        servlet.doPost(stubRequest("/operator-assessment/backfill", null, Map.of(), Map.of("X-Requested-With", "OSCAR-Viewer"), "{}"), bfUnauth.proxy());
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, bfUnauth.status);

        ResponseCapture bfOp = new ResponseCapture();
        servlet.doPost(stubRequest("/operator-assessment/backfill", "operator", Map.of(), Map.of("X-Requested-With", "OSCAR-Viewer"), "{}"), bfOp.proxy());
        assertEquals(HttpServletResponse.SC_FORBIDDEN, bfOp.status);

        ResponseCapture bfFed = new ResponseCapture();
        servlet.doPost(stubRequest("/operator-assessment/backfill", "svc-fed-hq", Map.of(), Map.of("X-Requested-With", "OSCAR-Viewer"), "{}"), bfFed.proxy());
        assertEquals(HttpServletResponse.SC_FORBIDDEN, bfFed.status);

        // Admin without CSRF header -> 403
        ResponseCapture bfNoCsrf = new ResponseCapture();
        servlet.doPost(stubRequest("/operator-assessment/backfill", "admin", Map.of(), Map.of(), "{}"), bfNoCsrf.proxy());
        assertEquals(HttpServletResponse.SC_FORBIDDEN, bfNoCsrf.status);

        // Admin with X-Requested-With CSRF header -> 200 with backfill status JSON
        ResponseCapture bfOk = new ResponseCapture();
        servlet.doPost(stubRequest("/operator-assessment/backfill", "admin", Map.of(), Map.of("X-Requested-With", "OSCAR-Viewer"), "{\"action\":\"start\"}"), bfOk.proxy());
        assertEquals(HttpServletResponse.SC_OK, bfOk.status);
        assertEquals("no-store", bfOk.headers.get("Cache-Control"));
        assertEquals("nosniff", bfOk.headers.get("X-Content-Type-Options"));
        JsonObject bfJson = JsonParser.parseString(bfOk.bodyUtf8()).getAsJsonObject();
        assertTrue(bfJson.has("state"));
        assertEquals("COMPLETED", bfJson.get("state").getAsString());
    }

    @Test
    public void hostHealthEndpointAndSubsystemsHostSnapshotExposeAdditiveScadaFieldsAndOmitWindowsNullsOnLinux() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-09T13:38:00Z"), ZoneOffset.UTC);
        Path missingTls = tempFolder.getRoot().toPath().resolve("missing-tls.pem");
        Path missingUps = tempFolder.getRoot().toPath().resolve("missing-ups.json");
        Path hostHealthFile = tempFolder.newFile("host-health-status.json").toPath();
        Files.writeString(hostHealthFile, """
                {
                  "schemaVersion": 1,
                  "updatedAt": "2026-12-09T13:37:50Z",
                  "osFamily": "Ubuntu 26.04.1 LTS",
                  "diskUsedPct": 14.2,
                  "cpuTempCMax": 59.5,
                  "nicLinkSpeedMbps": 1000,
                  "ntpOffsetMs": 0.4,
                  "ntpSynced": true,
                  "backupEnabled": true,
                  "inodeUsedPct": 5.2,
                  "inodeUsedCount": 54408,
                  "inodeTotalCount": 1048576,
                  "maxFlatDirEntries": 1240,
                  "backupLastVerifiedAt": "2026-12-09T12:00:00Z",
                  "backupVerifyPassed": true,
                  "backupVerifyMessage": "SHA-256 verified",
                  "containerRuntime": "linux-dockerd",
                  "wslVhdxBytes": null,
                  "wslVhdxSparse": null,
                  "dockerBackendRssBytes": null,
                  "vmmemWslBytes": null,
                  "hostWatchdogActive": true
                }
                """, StandardCharsets.UTF_8);

        ISensorHub hub = stubHub(Map.of(
                "admin", List.of("admin"),
                "operator", List.of("operator"),
                "svc-fed-node1", List.of("operator")
        ));
        HostHealthStatusInspector hostInspector = new HostHealthStatusInspector(hostHealthFile, clock);
        UpsStatusInspector upsInspector = new UpsStatusInspector(missingUps, clock);
        GatewayTlsCertInspector tlsInspector = new GatewayTlsCertInspector(missingTls, clock);
        Path stateDir = tempFolder.newFolder("diag-state").toPath();
        SubsystemHealthManager healthManager = new SubsystemHealthManager(
                hub,
                new OSCARServiceConfig(),
                new SubsystemDiagnosticsConfig(),
                stateDir,
                hostInspector,
                upsInspector,
                tlsInspector,
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(SystemDiagnosticsServletTest.class)
        );
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                tlsInspector,
                upsInspector,
                hostInspector,
                healthManager,
                null,
                LoggerFactory.getLogger(SystemDiagnosticsServletTest.class)
        );

        // Unauthenticated and federation service accounts rejected
        ResponseCapture unauth = new ResponseCapture();
        servlet.doGet(stubRequest("/host-health", null), unauth.proxy());
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, unauth.status);

        ResponseCapture fed = new ResponseCapture();
        servlet.doGet(stubRequest("/host-health", "svc-fed-node1"), fed.proxy());
        assertEquals(HttpServletResponse.SC_FORBIDDEN, fed.status);

        // Authenticated operator receives HTTP 200 with full Linux SCADA telemetry and zero Windows VHDX/WSL keys
        ResponseCapture ok = new ResponseCapture();
        servlet.doGet(stubRequest("/host-health", "operator"), ok.proxy());
        assertEquals(HttpServletResponse.SC_OK, ok.status);
        assertEquals("no-store", ok.headers.get("Cache-Control"));
        assertEquals("nosniff", ok.headers.get("X-Content-Type-Options"));

        JsonObject hostJson = JsonParser.parseString(ok.bodyUtf8()).getAsJsonObject();
        assertTrue(hostJson.get("configured").getAsBoolean());
        assertTrue(hostJson.get("available").getAsBoolean());
        assertEquals("Ubuntu 26.04.1 LTS", hostJson.get("osFamily").getAsString());
        assertEquals(5.2, hostJson.get("inodeUsedPct").getAsDouble(), 0.001);
        assertEquals(54408L, hostJson.get("inodeUsedCount").getAsLong());
        assertEquals(1048576L, hostJson.get("inodeTotalCount").getAsLong());
        assertEquals(1240L, hostJson.get("maxFlatDirEntries").getAsLong());
        assertTrue(hostJson.get("backupEnabled").getAsBoolean());
        assertEquals("2026-12-09T12:00:00Z", hostJson.get("backupLastVerifiedAt").getAsString());
        assertTrue(hostJson.get("backupVerifyPassed").getAsBoolean());
        assertEquals("SHA-256 verified", hostJson.get("backupVerifyMessage").getAsString());
        assertEquals("linux-dockerd", hostJson.get("containerRuntime").getAsString());
        assertTrue(hostJson.get("hostWatchdogActive").getAsBoolean());
        assertFalse(hostJson.has("wslVhdxBytes"));
        assertFalse(hostJson.has("wslVhdxSparse"));
        assertFalse(hostJson.has("dockerBackendRssBytes"));
        assertFalse(hostJson.has("vmmemWslBytes"));

        // GET /subsystems hostSnapshot carries the exact same additive SCADA fields
        ResponseCapture subOk = new ResponseCapture();
        servlet.doGet(stubRequest("/subsystems", "admin"), subOk.proxy());
        assertEquals(HttpServletResponse.SC_OK, subOk.status);
        JsonObject subSnapshot = JsonParser.parseString(subOk.bodyUtf8())
                .getAsJsonObject()
                .getAsJsonObject("hostSnapshot");
        assertEquals("linux-dockerd", subSnapshot.get("containerRuntime").getAsString());
        assertEquals(5.2, subSnapshot.get("inodeUsedPct").getAsDouble(), 0.001);
        assertTrue(subSnapshot.get("hostWatchdogActive").getAsBoolean());
        assertFalse(subSnapshot.has("wslVhdxBytes"));
    }

    @Test
    public void activeLanesEndpointAllowsInteractiveAndFederationRoles() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T18:00:00Z"), ZoneOffset.UTC);
        Path missing = tempFolder.getRoot().toPath().resolve("missing");

        ISensorHub hub = stubHub(Map.of(
                "admin", List.of("admin"),
                "operator", List.of("operator"),
                "viewer", List.of("viewer"),
                "svc-fed-node1", List.of("operator"),
                "nobody", List.of("guest")
        ));
        var servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                LoggerFactory.getLogger(SystemDiagnosticsServletTest.class)
        );

        ResponseCapture unauth = new ResponseCapture();
        servlet.doGet(stubRequest("/active-lanes", null), unauth.proxy());
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, unauth.status);

        ResponseCapture guest = new ResponseCapture();
        servlet.doGet(stubRequest("/active-lanes", "nobody"), guest.proxy());
        assertEquals(HttpServletResponse.SC_FORBIDDEN, guest.status);

        for (String allowedUser : List.of("viewer", "operator", "admin", "svc-fed-node1")) {
            ResponseCapture ok = new ResponseCapture();
            servlet.doGet(stubRequest("/active-lanes", allowedUser), ok.proxy());
            assertEquals("Expected 200 for " + allowedUser, HttpServletResponse.SC_OK, ok.status);
            assertEquals("no-store", ok.headers.get("Cache-Control"));
            JsonObject json = JsonParser.parseString(ok.bodyUtf8()).getAsJsonObject();
            assertFalse("Null moduleRegistry should report available=false for graceful fallback",
                    json.get("available").getAsBoolean());
            assertTrue(json.getAsJsonArray("activeLaneUids").isEmpty());
            assertTrue(json.getAsJsonArray("activeLaneNames").isEmpty());
        }
    }

    private static ISensorHub stubHub(Map<String, Collection<String>> userRoles) {
        ISecurityManager sm = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> {
                    if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1) {
                        String u = (String) args[0];
                        var roles = userRoles.get(u);
                        if (roles == null) {
                            return null;
                        }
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

    private static HttpServletRequest stubRequest(String pathInfo, String username) {
        return stubRequest(pathInfo, username, Map.of(), Map.of(), null);
    }

    private static HttpServletRequest stubRequest(
            String pathInfo,
            String username,
            Map<String, String> params,
            Map<String, String> headers,
            String body
    ) {
        byte[] bodyBytes = body != null ? body.getBytes(StandardCharsets.UTF_8) : new byte[0];
        ByteArrayInputStream bais = new ByteArrayInputStream(bodyBytes);
        ServletInputStream sis = new ServletInputStream() {
            @Override public boolean isFinished() { return bais.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener(ReadListener readListener) {}
            @Override public int read() { return bais.read(); }
        };
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPathInfo" -> pathInfo;
                    case "getRemoteUser" -> username;
                    case "getUserPrincipal" -> username == null ? null : (Principal) () -> username;
                    case "getParameter" -> args != null && args.length == 1 ? params.get((String) args[0]) : null;
                    case "getParameterValues" -> {
                        String v = args != null && args.length == 1 ? params.get((String) args[0]) : null;
                        yield v != null ? new String[]{v} : null;
                    }
                    case "getHeader" -> {
                        if (args == null || args.length != 1 || args[0] == null) yield null;
                        String target = ((String) args[0]).toLowerCase();
                        for (Map.Entry<String, String> e : headers.entrySet()) {
                            if (e.getKey().toLowerCase().equals(target)) {
                                yield e.getValue();
                            }
                        }
                        yield null;
                    }
                    case "getContentLengthLong" -> (long) bodyBytes.length;
                    case "getInputStream" -> sis;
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
