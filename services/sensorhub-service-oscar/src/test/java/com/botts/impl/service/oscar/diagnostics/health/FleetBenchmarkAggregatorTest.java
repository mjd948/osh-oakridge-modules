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
import com.botts.impl.service.oscar.diagnostics.health.FleetBenchmarkAggregator.PrivacyGateRejectedException;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.ExportPreview;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.ExportRequest;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.security.OscarServletSecurity;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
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
import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Tests for enriched {@link FleetReliabilityExporter} exports, offline air-gap-safe
 * {@link FleetBenchmarkAggregator}, {@code POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate}
 * RBAC/CSRF/privacy-gate enforcement, and extended {@code GET /national-summary} fleet reliability fields.
 */
public class FleetBenchmarkAggregatorTest {

    private static final Gson GSON = new Gson();

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void aggregatesMultiSiteEnrichedExportsByPortalModelMobileFirmwareAndClimate() throws Exception {
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);

        // Site Alpha: RAPISCAN_RPM + RS350 firmware "2.4.1.0" (4-segment version sanitized safely vs IPv4 regex!)
        SubsystemHealthManager siteAlpha = buildSiteManager(
                "site-alpha", "SITE-ALPHA-01", "Port Alpha", "RAPISCAN_RPM",
                "2.4.1.0", 380.0, 2.2, 420.0, 28.0, now, clock);

        // Site Beta: ASPECT_RPM + RS350 firmware "2.5.0" (improved firmware!)
        SubsystemHealthManager siteBeta = buildSiteManager(
                "site-beta", "SITE-BETA-02", "Border Beta", "ASPECT_RPM",
                "2.5.0", 130.0, 0.5, 560.0, 4.0, now, clock);

        ExportPreview prevAlpha = siteAlpha.previewFleetExport(new ExportRequest(
                90, FleetReliabilityExporter.PSEUDONYM_LONGITUDINAL,
                List.of("HUMID_COASTAL"), "1K_TO_5K"));
        ExportPreview prevBeta = siteBeta.previewFleetExport(new ExportRequest(
                90, FleetReliabilityExporter.PSEUDONYM_LONGITUDINAL,
                List.of("ARID_EXTREME_HEAT"), "5K_PLUS"));

        assertTrue("Site Alpha export must pass privacy gate (4-segment firmware sanitized safely): "
                + prevAlpha.privacyChecklist().violations(), prevAlpha.privacyChecklist().passed());
        assertTrue("Site Beta export must pass privacy gate: "
                + prevBeta.privacyChecklist().violations(), prevBeta.privacyChecklist().passed());

        String alphaJson = GSON.toJson(prevAlpha.exportPayload());
        assertTrue("Firmware 2.4.1.0 must be normalized to 2.4.1-0 to avoid IPv4 false positive",
                alphaJson.contains("2.4.1-0"));
        assertFalse(alphaJson.contains("SITE-ALPHA-01"));
        assertFalse(alphaJson.contains("Port Alpha"));

        Map<String, Object> benchmark = FleetBenchmarkAggregator.aggregate(
                List.of(prevAlpha.exportPayload(), prevBeta.exportPayload()), now);

        assertEquals(FleetBenchmarkAggregator.SCHEMA_VERSION, benchmark.get("schemaVersion"));
        assertEquals(2, benchmark.get("exportsAccepted"));
        assertEquals(Boolean.TRUE, benchmark.get("privacyGatePassedAll"));
        assertTrue(((Number) benchmark.get("totalOperatingLaneHours")).longValue() > 0L);
        assertTrue(((Number) benchmark.get("totalOperatingMobileHours")).longValue() > 0L);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> byPortal = (List<Map<String, Object>>) benchmark.get("byPortalModel");
        assertEquals(2, byPortal.size());
        assertTrue(byPortal.stream().anyMatch(m -> "RAPISCAN_RPM".equals(m.get("equipmentFamily"))));
        assertTrue(byPortal.stream().anyMatch(m -> "ASPECT_RPM".equals(m.get("equipmentFamily"))));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> byMobile = (List<Map<String, Object>>) benchmark.get("byMobileModelFirmware");
        assertEquals(2, byMobile.size());
        assertTrue(byMobile.stream().anyMatch(m -> "2.4.1-0".equals(m.get("firmwareVersion"))));
        assertTrue(byMobile.stream().anyMatch(m -> "2.5.0".equals(m.get("firmwareVersion"))));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> byClimate = (List<Map<String, Object>>) benchmark.get("byClimateTag");
        assertEquals(2, byClimate.size());
        assertTrue(byClimate.stream().anyMatch(m -> "HUMID_COASTAL".equals(m.get("climateTag"))));
        assertTrue(byClimate.stream().anyMatch(m -> "ARID_EXTREME_HEAT".equals(m.get("climateTag"))));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sites = (List<Map<String, Object>>) benchmark.get("siteComparisons");
        assertEquals(2, sites.size());
        String serializedBenchmark = GSON.toJson(benchmark);
        assertFalse(serializedBenchmark.contains("SITE-ALPHA-01"));
        assertFalse(serializedBenchmark.contains("Border Beta"));
    }

    @Test
    public void rejectsTamperedExportsViaPrivacyGateAndEnforcesServletRbacCsrfAndLimits() throws Exception {
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);

        SubsystemHealthManager mgr = buildSiteManager(
                "site-rbac", "SITE-RBAC-01", "Port RBAC", "RAPISCAN_RPM",
                "2.5.0", 140.0, 0.5, 550.0, 4.0, now, clock);
        ExportPreview clean = mgr.previewFleetExport(new ExportRequest(
                90, FleetReliabilityExporter.PSEUDONYM_EPHEMERAL,
                List.of("HUMID_COASTAL"), "1K_TO_5K"));
        assertTrue(clean.privacyChecklist().passed());

        // Unit check: PrivacyGateRejectedException on every leakage vector
        List<Map<String, Object>> tamperedCases = List.of(
                tamperedCopy(clean.exportPayload(), "leakedUrn", "urn:osh:system:lane:secret-01"),
                tamperedCopy(clean.exportPayload(), "leakedIp", "10.20.30.40"),
                tamperedCopy(clean.exportPayload(), "leakedCoord", "35.92841, -84.31024"),
                tamperedCopy(clean.exportPayload(), "leakedContainer", "MSCU1234567"),
                tamperedCopy(clean.exportPayload(), "note", "Secret operator free text")
        );
        for (Map<String, Object> bad : tamperedCases) {
            PrivacyGateRejectedException ex = assertThrows(
                    PrivacyGateRejectedException.class,
                    () -> FleetBenchmarkAggregator.aggregate(List.of(bad), now));
            assertEquals(0, ex.exportIndex());
            assertFalse(ex.privacyChecklist().passed());
        }

        // > 50 exports rejected with IllegalArgumentException
        List<Object> tooMany = new ArrayList<>();
        for (int i = 0; i < FleetBenchmarkAggregator.MAX_EXPORTS + 1; i++) {
            tooMany.add(clean.exportPayload());
        }
        assertThrows(IllegalArgumentException.class, () -> FleetBenchmarkAggregator.aggregate(tooMany, now));

        // Servlet tests for POST /fleet-benchmark/aggregate & GET /national-summary
        ISensorHub hub = stubHub(Map.of(
                "admin", List.of("admin"),
                "operator", List.of("operator"),
                "viewer", List.of("viewer"),
                "svc-fed-hq", List.of("viewer")
        ));
        Path absent = tempFolder.getRoot().toPath().resolve("absent");
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(absent, clock),
                new UpsStatusInspector(absent, clock),
                mgr,
                LoggerFactory.getLogger(FleetBenchmarkAggregatorTest.class)
        );

        String validReqJson = GSON.toJson(Map.of("exports", List.of(clean.exportPayload())));

        // 401 unauthenticated
        ResponseCapture unauth = new ResponseCapture();
        invokePost(servlet, "/fleet-benchmark/aggregate", null, Map.of("X-Requested-With", "XMLHttpRequest"), validReqJson, unauth);
        assertEquals(401, unauth.status);

        // 403 non-admin roles (operator, viewer, svc-fed-hq)
        for (String roleUser : List.of("operator", "viewer", "svc-fed-hq")) {
            ResponseCapture forbidden = new ResponseCapture();
            invokePost(servlet, "/fleet-benchmark/aggregate", roleUser, Map.of("X-Requested-With", "XMLHttpRequest"), validReqJson, forbidden);
            assertEquals("User " + roleUser + " must be forbidden", 403, forbidden.status);
        }

        // 403 Admin missing CSRF header/origin
        ResponseCapture noCsrf = new ResponseCapture();
        invokePost(servlet, "/fleet-benchmark/aggregate", "admin", Map.of(), validReqJson, noCsrf);
        assertEquals(403, noCsrf.status);

        // 200 Admin with X-Requested-With header
        ResponseCapture ok = new ResponseCapture();
        invokePost(servlet, "/fleet-benchmark/aggregate", "admin", Map.of("X-Requested-With", "XMLHttpRequest"), validReqJson, ok);
        assertEquals(200, ok.status);
        assertEquals("no-store", ok.headers.get("Cache-Control"));
        assertEquals("nosniff", ok.headers.get("X-Content-Type-Options"));
        JsonObject okJson = JsonParser.parseString(ok.bodyUtf8()).getAsJsonObject();
        assertEquals(1, okJson.get("exportsAccepted").getAsInt());
        assertTrue(okJson.get("privacyGatePassedAll").getAsBoolean());

        // 422 Privacy gate rejection on tampered export
        Map<String, Object> badExport = tamperedCopy(clean.exportPayload(), "leakedIp", "192.168.99.42");
        String badReqJson = GSON.toJson(Map.of("exports", List.of(clean.exportPayload(), badExport)));
        ResponseCapture rejected = new ResponseCapture();
        invokePost(servlet, "/fleet-benchmark/aggregate", "admin", Map.of("X-Requested-With", "XMLHttpRequest"), badReqJson, rejected);
        assertEquals(422, rejected.status);
        JsonObject rejJson = JsonParser.parseString(rejected.bodyUtf8()).getAsJsonObject();
        assertEquals(1, rejJson.get("rejectedExportIndex").getAsInt());
        assertFalse(rejJson.getAsJsonObject("privacyChecklist").get("passed").getAsBoolean());

        // 400 Invalid exportType
        Map<String, Object> wrongType = new LinkedHashMap<>(clean.exportPayload());
        wrongType.put("exportType", "UNTRUSTED_TYPE");
        ResponseCapture badTypeResp = new ResponseCapture();
        invokePost(servlet, "/fleet-benchmark/aggregate", "admin", Map.of("X-Requested-With", "XMLHttpRequest"),
                GSON.toJson(Map.of("exports", List.of(wrongType))), badTypeResp);
        assertEquals(400, badTypeResp.status);

        // 413 Payload Too Large (> 5 MiB)
        String giantBody = "{\"exports\":[\"" + "X".repeat(FleetBenchmarkAggregator.MAX_REQUEST_BYTES + 1024) + "\"]}";
        ResponseCapture tooLarge = new ResponseCapture();
        invokePost(servlet, "/fleet-benchmark/aggregate", "admin", Map.of("X-Requested-With", "XMLHttpRequest"), giantBody, tooLarge);
        assertEquals(OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, tooLarge.status);

        // Verify GET /national-summary exposes additive v4.2 reliability fields cleanly for svc-fed-hq
        ResponseCapture natResp = new ResponseCapture();
        invokeGet(servlet, "/national-summary", "svc-fed-hq", Map.of(), natResp);
        assertEquals(200, natResp.status);
        JsonObject natJson = JsonParser.parseString(natResp.bodyUtf8()).getAsJsonObject();
        assertEquals(1, natJson.get("schemaVersion").getAsInt());
        assertEquals(2, natJson.get("laneCount").getAsInt());
        assertTrue(natJson.get("observedHours30d").getAsLong() > 0L);
        assertTrue(natJson.has("rpmUptimePct30d"));
        assertTrue(natJson.has("cameraUptimePct30d"));
        assertTrue(natJson.has("dtcRatePer1000LaneHours"));
        assertTrue(natJson.has("topDtcTrends"));
        JsonObject famCounts = natJson.getAsJsonObject("equipmentFamilyCounts");
        assertNotNull(famCounts);
        assertEquals(2, famCounts.get("RAPISCAN_RPM").getAsInt());
        // Zero raw PII/lane names leaked in national summary
        assertFalse(natResp.bodyUtf8().contains("urn:osh:system:lane:"));
    }

    private SubsystemHealthManager buildSiteManager(
            String folderName,
            String nodeId,
            String nodeName,
            String family,
            String mobileFw,
            double stabP95,
            double k40Drift,
            double runtimeMin,
            double diurnalSwingPct,
            Instant now,
            Clock clock
    ) throws Exception {
        Path stateDir = tempFolder.newFolder(folderName).toPath();
        Path absent = tempFolder.getRoot().toPath().resolve("absent");
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        cfg.nodeId = nodeId;
        cfg.nodeName = nodeName;
        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null, cfg, new SubsystemDiagnosticsConfig(), stateDir,
                new HostHealthStatusInspector(absent, clock),
                new UpsStatusInspector(absent, clock),
                new GatewayTlsCertInspector(absent, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(FleetBenchmarkAggregatorTest.class)
        );

        long baseEpoch = now.minus(Duration.ofDays(10)).getEpochSecond() / 3600L * 3600L;
        List<LaneHourRollup> laneRollups = new ArrayList<>();
        for (int l = 1; l <= 2; l++) {
            for (int h = 0; h < 240; h++) {
                long epoch = baseEpoch + h * 3600L;
                int utcHour = Instant.ofEpochSecond(epoch).atOffset(ZoneOffset.UTC).getHour();
                double swing = (l == 1) ? diurnalSwingPct : 2.0;
                double phase = Math.cos(((utcHour - 16.0) / 24.0) * 2.0 * Math.PI);
                double bg = 120.0 * (1.0 + (swing / 100.0) * phase);

                LaneHourRollup r = new LaneHourRollup();
                r.bucketHourEpochSec = epoch;
                r.bucketHourUtc = SubsystemHealthModels.hourIso(epoch);
                r.laneUid = "urn:osh:system:lane:" + folderName + "-" + l;
                r.laneLabel = nodeName + "-Lane-" + l;
                r.equipmentFamily = family;
                r.gammaSampleCount = 3600;
                r.gammaBgMean = bg;
                r.gammaBgVariance = bg;
                r.gammaFanoRatio = 1.02;
                r.gammaChannelMeans = new double[]{bg / 4.0, bg / 4.0, bg / 4.0, bg / 4.0};
                r.neutronSampleCount = 3600;
                r.neutronBgMean = 2.4;
                r.neutronFanoRatio = 1.0;
                r.rpmOfflineSeconds = (h % 48 == 0) ? 18 : 0;
                r.cameraOfflineSeconds = (h % 48 == 0) ? 36 : 0;
                r.occupancyCount = 30;
                r.speedSampleCount = 30;
                r.speedModeKph = 7.0;
                laneRollups.add(r);
            }
        }
        for (LaneHourRollup r : laneRollups) {
            mgr.getStore().upsertLaneRollup(r);
        }

        List<MobileHourRollup> mobileRollups = new ArrayList<>();
        for (int h = 0; h < 120; h++) {
            MobileHourRollup m = new MobileHourRollup();
            m.bucketHourEpochSec = baseEpoch + h * 3600L;
            m.bucketHourUtc = SubsystemHealthModels.hourIso(m.bucketHourEpochSec);
            m.deviceUid = "urn:osh:system:mobile:" + folderName + "-rs350";
            m.label = nodeName + "-RS350-01";
            m.deviceModel = "RS350";
            m.firmwareVersion = mobileFw;
            m.coldStartStabP95Sec = stabP95;
            m.k40PeakDriftPct = k40Drift;
            m.estimatedFullRuntimeMin = runtimeMin;
            m.energyResolutionFwhmPct = 7.5;
            mobileRollups.add(m);
        }
        for (MobileHourRollup m : mobileRollups) {
            mgr.getStore().upsertMobileRollup(m);
        }
        mgr.getStore().flushDirtyRollups();
        mgr.evaluateAndFlushNow();
        return mgr;
    }

    private static Map<String, Object> tamperedCopy(Map<String, Object> original, String key, Object value) {
        Map<String, Object> copy = new LinkedHashMap<>(original);
        copy.put(key, value);
        return copy;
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

    private static void invokePost(
            SystemDiagnosticsServlet servlet,
            String pathInfo,
            String user,
            Map<String, String> headers,
            String jsonBody,
            ResponseCapture capture
    ) throws Exception {
        byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream bais = new ByteArrayInputStream(bytes);
        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMethod" -> "POST";
                    case "getPathInfo" -> pathInfo;
                    case "getRequestURI" -> "/sensorhub/oscar/diagnostics" + pathInfo;
                    case "getRemoteUser" -> user;
                    case "getUserPrincipal" -> user == null ? null : (Principal) () -> user;
                    case "getHeader" -> headers.get(String.valueOf(args[0]));
                    case "getContentLength" -> bytes.length;
                    case "getContentLengthLong" -> (long) bytes.length;
                    case "getInputStream" -> new ServletInputStream() {
                        @Override public boolean isFinished() { return bais.available() == 0; }
                        @Override public boolean isReady() { return true; }
                        @Override public void setReadListener(ReadListener readListener) {}
                        @Override public int read() { return bais.read(); }
                    };
                    case "isUserInRole" -> false;
                    default -> null;
                });
        servlet.service(req, capture.proxy());
    }
}
