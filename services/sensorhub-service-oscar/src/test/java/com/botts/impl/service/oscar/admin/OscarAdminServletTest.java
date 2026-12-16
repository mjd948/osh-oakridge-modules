/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.admin.siteref.SiteReferenceCollector;
import com.botts.impl.system.lane.config.CustomCameraConfig;
import com.botts.impl.system.lane.config.LaneConfig;
import com.botts.impl.system.lane.config.LaneOptionsConfig;
import com.botts.impl.system.lane.config.WebRelayConfig;
import com.botts.impl.system.lane.config.WebRelayOperatingMode;
import com.botts.impl.system.lane.config.PhoneRPMConfig;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.module.IModule;
import org.sensorhub.api.module.IModuleConfigRepository;
import org.sensorhub.api.module.ModuleConfig;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.module.AbstractModule;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.security.BasicSecurityRealmConfig;
import org.sensorhub.impl.security.session.OscarSettingsAuditLog;
import org.slf4j.Logger;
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
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Security, RBAC, CSRF, secret-masking/preservation, reflection schema,
 * protected-module, and Site Reference servlet tests for {@link OscarAdminServlet}.
 */
public class OscarAdminServletTest {

    private static final Logger LOG = LoggerFactory.getLogger(OscarAdminServletTest.class);
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-12T20:30:00Z"), ZoneOffset.UTC);

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void enforcesRbacAndRejectsFederationAccountsAndMissingCsrf() throws Exception {
        TestHarness h = new TestHarness();

        // Unauthenticated -> 401
        MockResponse r401 = h.get("/modules", null, Map.of());
        assertEquals(401, r401.status);

        // Operator -> 403
        MockResponse rOp = h.get("/modules", "operator1", Map.of());
        assertEquals(403, rOp.status);

        // Federation service account (even if granted admin role) -> 403
        MockResponse rFed = h.get("/modules", "svc-fed-hq", Map.of());
        assertEquals(403, rFed.status);

        // Admin GET -> 200 + strict cache/nosniff headers
        MockResponse rOk = h.get("/modules", "admin", Map.of());
        assertEquals(200, rOk.status);
        assertEquals("nosniff", rOk.headers.get("X-Content-Type-Options"));
        assertTrue(rOk.headers.get("Cache-Control").contains("no-store"));

        // Admin DELETE without CSRF header or Origin -> 403
        MockResponse rNoCsrf = h.delete("/modules/some-id", "admin", Map.of());
        assertEquals(403, rNoCsrf.status);
    }

    @Test
    public void masksSecretsOnReadPreservesSecretsOnPutAndClearsOnlyWhenRequested() {
        LaneConfig existing = new LaneConfig();
        existing.id = "lane-secret-test";
        existing.name = "Gate 1";
        existing.laneOptionsConfig = new LaneOptionsConfig();
        CustomCameraConfig cam = new CustomCameraConfig();
        cam.remoteHost = "rtsp://camuser:TopSecretCam!42@192.0.2.50:554/stream";
        cam.username = "camuser";
        cam.password = "TopSecretCam!42";
        existing.laneOptionsConfig.ffmpegConfig = List.of(cam);
        existing.webRelayConfig = new WebRelayConfig();
        existing.webRelayConfig.enabled = true;
        existing.webRelayConfig.primaryHost = "192.0.2.92";
        existing.webRelayConfig.password = "RelaySecret!77";

        JsonObject raw = AdminConfigJsonCodec.toJsonObject(existing);
        JsonObject sanitized = AdminConfigSecretGuard.sanitizeConfigForRead(raw, LaneConfig.class);
        String sanitizedStr = sanitized.toString();

        assertFalse("Camera password leaked", sanitizedStr.contains("TopSecretCam!42"));
        assertFalse("WebRelay password leaked", sanitizedStr.contains("RelaySecret!77"));
        JsonObject secrets = sanitized.getAsJsonObject(AdminConfigSecretGuard.SECRETS_META_KEY);
        assertNotNull(secrets);
        assertTrue(secrets.getAsJsonObject("webRelayConfig.password").get("hasSecret").getAsBoolean());
        assertTrue(secrets.getAsJsonObject("laneOptionsConfig.ffmpegConfig[0].password").get("hasSecret").getAsBoolean());
        assertTrue(secrets.getAsJsonObject("laneOptionsConfig.ffmpegConfig[0].remoteHost").get("hasSecret").getAsBoolean());

        // Client submits edited name while leaving secret fields blank -> existing secrets preserved
        JsonObject edited = sanitized.deepCopy();
        edited.addProperty("name", "Gate 1 Renamed");
        JsonObject mergedKeep = AdminConfigSecretGuard.mergePreservingSecrets(raw, edited, LaneConfig.class);
        LaneConfig roundTripped = AdminConfigJsonCodec.fromJsonObject(mergedKeep, LaneConfig.class);
        assertEquals("Gate 1 Renamed", roundTripped.name);
        assertEquals("RelaySecret!77", roundTripped.webRelayConfig.password);
        assertEquals("TopSecretCam!42", roundTripped.laneOptionsConfig.ffmpegConfig.get(0).password);
        assertTrue(roundTripped.laneOptionsConfig.ffmpegConfig.get(0).remoteHost.contains("camuser:TopSecretCam!42@"));

        // Explicit __clearSecrets clears ONLY the named field
        JsonObject clearPayload = sanitized.deepCopy();
        JsonArray clears = new JsonArray();
        clears.add("webRelayConfig.password");
        clearPayload.add(AdminConfigSecretGuard.CLEAR_SECRETS_KEY, clears);
        JsonObject mergedClear = AdminConfigSecretGuard.mergePreservingSecrets(raw, clearPayload, LaneConfig.class);
        LaneConfig cleared = AdminConfigJsonCodec.fromJsonObject(mergedClear, LaneConfig.class);
        assertEquals("", cleared.webRelayConfig.password);
        assertEquals("TopSecretCam!42", cleared.laneOptionsConfig.ffmpegConfig.get(0).password);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void buildsReflectionSchemaAndBlocksSecurityRealmGenericMutation() {
        Map<String, Object> laneSchema = AdminConfigSchemaReflector.buildModuleSchema(
                LaneConfig.class, Locale.forLanguageTag("es"), null);
        assertEquals("es", laneSchema.get("lang"));
        assertEquals("ltr", laneSchema.get("dir"));
        assertEquals(false, laneSchema.get("readOnly"));
        assertEquals("Sistema de carril", laneSchema.get("title"));

        List<Map<String, Object>> laneFields = (List<Map<String, Object>>) laneSchema.get("fields");
        Map<String, Map<String, Object>> laneByName = new LinkedHashMap<>();
        for (Map<String, Object> f : laneFields) {
            laneByName.put((String) f.get("name"), f);
        }
        // Raw internal subsystems/sensorML/lastUpdated are hidden on LaneConfig while laneOptionsConfig is exposed
        assertFalse("Raw subsystems hidden on LaneConfig", laneByName.containsKey("subsystems"));
        assertFalse("sensorML hidden on LaneConfig", laneByName.containsKey("sensorML"));
        assertTrue("laneOptionsConfig exposed on LaneConfig", laneByName.containsKey("laneOptionsConfig"));

        List<Map<String, Object>> optFields = (List<Map<String, Object>>) laneByName.get("laneOptionsConfig").get("fields");
        Map<String, Map<String, Object>> optByName = new LinkedHashMap<>();
        for (Map<String, Object> f : optFields) {
            optByName.put((String) f.get("name"), f);
        }
        List<Map<String, Object>> rpmSubtypes = (List<Map<String, Object>>) optByName.get("rpmConfig").get("polymorphicTypes");
        assertNotNull("rpmConfig must expose polymorphicTypes", rpmSubtypes);
        assertEquals(4, rpmSubtypes.size());
        assertNotNull("rpm subtype must include defaultConfig", rpmSubtypes.get(0).get("defaultConfig"));

        List<Map<String, Object>> camSubtypes = (List<Map<String, Object>>) optByName.get("ffmpegConfig").get("polymorphicTypes");
        assertNotNull("ffmpegConfig must expose polymorphicTypes", camSubtypes);
        assertEquals(3, camSubtypes.size());
        assertNotNull("camera subtype must include defaultConfig", camSubtypes.get(0).get("defaultConfig"));

        // MobileDetectorConfig restricts detectorConfig to RS-350, Kromek D5 and the OSCAR-MIKE phone
        Map<String, Object> mobileSchema = AdminConfigSchemaReflector.buildModuleSchema(
                MobileDetectorConfig.class, Locale.ENGLISH, null);
        List<Map<String, Object>> mobileFields = (List<Map<String, Object>>) mobileSchema.get("fields");
        Map<String, Map<String, Object>> mobileByName = new LinkedHashMap<>();
        for (Map<String, Object> f : mobileFields) {
            mobileByName.put((String) f.get("name"), f);
        }
        assertFalse(mobileByName.containsKey("laneOptionsConfig"));
        assertFalse(mobileByName.containsKey("webRelayConfig"));
        List<Map<String, Object>> mobileSubtypes = (List<Map<String, Object>>) mobileByName.get("detectorConfig").get("polymorphicTypes");
        assertNotNull(mobileSubtypes);
        assertEquals(3, mobileSubtypes.size());
        Map<String, Object> phoneSubtype = mobileSubtypes.get(2);
        assertEquals(PhoneRPMConfig.class.getName(), phoneSubtype.get("className"));
        assertEquals("OSCAR-MIKE Phone", phoneSubtype.get("label"));
        Set<String> phoneFieldNames = new LinkedHashSet<>();
        for (Map<String, Object> f : (List<Map<String, Object>>) phoneSubtype.get("fields")) {
            phoneFieldNames.add((String) f.get("name"));
        }
        // A phone dials in: no Remote Host / Remote Port to fill in, only its push settings
        assertFalse(phoneFieldNames.contains("remoteHost"));
        assertFalse(phoneFieldNames.contains("remotePort"));
        assertTrue(phoneFieldNames.containsAll(List.of("allowedUsers", "silenceTimeoutSeconds", "autoWebId", "webIdDrf")));
        com.google.gson.JsonObject phoneDefault = (com.google.gson.JsonObject) phoneSubtype.get("defaultConfig");
        assertFalse(phoneDefault.has("remoteHost"));
        assertFalse(phoneDefault.has("remotePort"));
        // RS-350 still asks for its endpoint
        Set<String> rs350FieldNames = new LinkedHashSet<>();
        for (Map<String, Object> f : (List<Map<String, Object>>) mobileSubtypes.get(0).get("fields")) {
            rs350FieldNames.add((String) f.get("name"));
        }
        assertTrue(rs350FieldNames.contains("remoteHost"));

        // OSCARServiceConfig hides consolidated workflow fields and emits moduleId for databaseID
        Map<String, Object> serviceSchema = AdminConfigSchemaReflector.buildModuleSchema(
                OSCARServiceConfig.class, Locale.ENGLISH, null);
        List<Map<String, Object>> svcFields = (List<Map<String, Object>>) serviceSchema.get("fields");
        Map<String, Map<String, Object>> svcByName = new LinkedHashMap<>();
        for (Map<String, Object> f : svcFields) {
            svcByName.put((String) f.get("name"), f);
        }
        assertFalse(svcByName.containsKey("spreadsheetConfigPath"));
        assertFalse(svcByName.containsKey("emlPluginPath"));
        assertFalse(svcByName.containsKey("siteDiagramConfig"));
        assertEquals("moduleId", svcByName.get("databaseID").get("type"));

        // Synthetic config verifies Java arrays, enum collections with options, and scalar vs complex maps
        Map<String, Object> syntheticSchema = AdminConfigSchemaReflector.buildModuleSchema(
                SyntheticReflectorConfig.class, Locale.ENGLISH, null);
        List<Map<String, Object>> synFields = (List<Map<String, Object>>) syntheticSchema.get("fields");
        Map<String, Map<String, Object>> synByName = new LinkedHashMap<>();
        for (Map<String, Object> f : synFields) {
            synByName.put((String) f.get("name"), f);
        }
        assertEquals("array", synByName.get("tags").get("type"));
        assertEquals("string", synByName.get("tags").get("itemType"));
        assertEquals("enum", synByName.get("modes").get("itemType"));
        assertNotNull(synByName.get("modes").get("options"));
        assertEquals("map", synByName.get("labels").get("type"));
        assertEquals("string", synByName.get("labels").get("valueType"));
        assertEquals(false, synByName.get("labels").get("readOnly"));
        assertEquals("map", synByName.get("complexMap").get("type"));
        assertEquals("complex", synByName.get("complexMap").get("valueType"));
        assertEquals(true, synByName.get("complexMap").get("readOnly"));

        Map<String, Object> realmSchema = AdminConfigSchemaReflector.buildModuleSchema(
                BasicSecurityRealmConfig.class, Locale.ENGLISH, null);
        assertEquals(true, realmSchema.get("readOnly"));
        assertEquals(true, realmSchema.get("managedInUsersConsole"));
        assertTrue(AdminConfigSecretGuard.isFullyProtectedFromGenericMutation(BasicSecurityRealmConfig.class.getName()));
        assertTrue(AdminConfigSecretGuard.isFullyProtectedFromGenericMutation("org.sensorhub.impl.security.session.BasicSessionConfig"));
    }

    public static final class SyntheticReflectorConfig extends ModuleConfig {
        public String[] tags = new String[0];
        public List<WebRelayOperatingMode> modes = new ArrayList<>();
        public Map<String, String> labels = new LinkedHashMap<>();
        public Map<String, WebRelayConfig> complexMap = new LinkedHashMap<>();
    }

    @Test
    public void servesSiteReferenceJsonAndLocalizedRtlHtmlViaServlet() throws Exception {
        TestHarness h = new TestHarness();

        MockResponse jsonResp = h.get("/site-reference", "admin", Map.of("format", "json"));
        assertEquals(200, jsonResp.status);
        JsonObject doc = JsonParser.parseString(jsonResp.bodyString()).getAsJsonObject();
        assertTrue(doc.getAsJsonObject("redactionVerification").get("verifiedZeroSecrets").getAsBoolean());
        assertNotNull(doc.getAsJsonObject("level1Overview").get("topologySvg"));

        MockResponse htmlResp = h.get("/site-reference", "admin", Map.of("format", "html", "lang", "ar", "download", "true"));
        assertEquals(200, htmlResp.status);
        assertTrue(htmlResp.contentType.contains("text/html"));
        assertTrue(htmlResp.headers.get("Content-Disposition").contains("oscar-site-reference-ar-"));
        assertTrue(htmlResp.bodyString().contains("<html lang=\"ar\" dir=\"rtl\">"));
    }

    @Test
    public void createModuleRejectsOverlongLaneNameBeforePersisting() throws Exception {
        TestHarness h = new TestHarness();
        String payload = """
                {
                  "moduleClass": "com.botts.impl.system.lane.LaneSystem",
                  "name": "WayTooLongLaneName",
                  "autoStart": false
                }
                """;
        MockResponse resp = h.post(
                "/modules",
                "admin",
                Map.of("X-Requested-With", "XMLHttpRequest", "Content-Type", "application/json"),
                payload.getBytes(StandardCharsets.UTF_8)
        );
        assertEquals(400, resp.status);
        assertTrue("Expected 12-character lane name validation error, got: " + resp.bodyString(),
                resp.bodyString().contains("12"));
        assertTrue("Rejected create must not persist module configuration",
                h.repo.getAllModulesConfigurations().isEmpty());
    }

    // -------------------------------------------------------------------------
    // Minimal Pure-JDK Servlet Harness
    // -------------------------------------------------------------------------

    private final class TestHarness {
        final OscarAdminServlet servlet;
        final InMemoryConfigRepo repo;
        final Map<String, List<String>> rolesByUser = new HashMap<>();

        TestHarness() throws Exception {
            rolesByUser.put("admin", List.of("admin"));
            rolesByUser.put("operator1", List.of("operator"));
            rolesByUser.put("svc-fed-hq", List.of("admin")); // Must still be blocked as federation account

            this.repo = new InMemoryConfigRepo();
            ISecurityManager secMgr = (ISecurityManager) Proxy.newProxyInstance(
                    ISecurityManager.class.getClassLoader(),
                    new Class<?>[]{ISecurityManager.class},
                    (proxy, method, args) -> {
                        if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1) {
                            String u = (String) args[0];
                            List<String> roles = rolesByUser.get(u);
                            if (roles == null) return null;
                            return makeUserInfo(u, roles);
                        }
                        if ("getUserRegistry".equals(method.getName())) {
                            return null;
                        }
                        return null;
                    });

            final ModuleRegistry[] regHolder = new ModuleRegistry[1];
            ISensorHub hub = (ISensorHub) Proxy.newProxyInstance(
                    ISensorHub.class.getClassLoader(),
                    new Class<?>[]{ISensorHub.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getSecurityManager" -> secMgr;
                        case "getModuleRegistry" -> regHolder[0];
                        default -> null;
                    });
            regHolder[0] = new ModuleRegistry(hub, repo);

            java.nio.file.Path dir = tempFolder.newFolder("servlet-state").toPath();
            SiteReferenceCollector collector = new SiteReferenceCollector(
                    FIXED_CLOCK,
                    new SiteReferenceCollector.CollectorPaths(
                            dir, dir, dir, dir.resolve("h.json"), dir.resolve("u.json"),
                            dir.resolve("c.pem"), dir.resolve("uff.json")));
            OscarSettingsAuditLog auditLog = new OscarSettingsAuditLog(
                    dir.resolve(".moduledata").resolve(OscarSettingsAuditLog.AUDIT_FILENAME),
                    64 * 1024L, 4, FIXED_CLOCK);
            this.servlet = new OscarAdminServlet(hub, new AdminModuleService(hub, LOG), collector, auditLog, LOG, FIXED_CLOCK);
            this.auditLog = auditLog;
        }

        final OscarSettingsAuditLog auditLog;

        MockResponse get(String path, String user, Map<String, String> query) throws IOException {
            MockResponse resp = new MockResponse();
            servlet.doGet(mockRequest("GET", path, user, query, Map.of(), null), resp.asServletResponse());
            return resp;
        }

        MockResponse post(String path, String user, Map<String, String> headers, byte[] body) throws IOException {
            MockResponse resp = new MockResponse();
            servlet.doPost(mockRequest("POST", path, user, Map.of(), headers, body), resp.asServletResponse());
            return resp;
        }

        MockResponse put(String path, String user, Map<String, String> headers, byte[] body) throws IOException {
            MockResponse resp = new MockResponse();
            servlet.doPut(mockRequest("PUT", path, user, Map.of(), headers, body), resp.asServletResponse());
            return resp;
        }

        MockResponse delete(String path, String user, Map<String, String> headers) throws IOException {
            MockResponse resp = new MockResponse();
            servlet.doDelete(mockRequest("DELETE", path, user, Map.of(), headers, null), resp.asServletResponse());
            return resp;
        }
    }

    @Test
    public void auditLogEndpointIsAdminReadOnlyAndAppendOnly() throws Exception {
        TestHarness f = new TestHarness();
        f.auditLog.recordSimple("admin", "session", "192.0.2.10", "lane", "update", "LaneConfig",
                "lane-1", "Lane1", 200, "Updated Lane1");

        assertEquals(401, f.get("/audit-log", null, Map.of()).status);
        assertEquals(403, f.get("/audit-log", "operator1", Map.of()).status);
        assertEquals(403, f.get("/audit-log", "svc-fed-hq", Map.of()).status);

        MockResponse okJson = f.get("/audit-log", "admin", Map.of("category", "lane"));
        assertEquals(200, okJson.status);
        JsonObject parsed = JsonParser.parseString(okJson.bodyString()).getAsJsonObject();
        assertEquals(1, parsed.get("totalMatched").getAsInt());
        assertTrue(parsed.get("appendOnly").getAsBoolean());

        MockResponse okCsv = f.get("/audit-log", "admin", Map.of("format", "csv", "download", "true"));
        assertEquals(200, okCsv.status);
        assertTrue(okCsv.bodyString().contains("Updated Lane1"));

        Map<String, String> csrf = Map.of("X-Requested-With", "XMLHttpRequest");
        assertEquals(405, f.post("/audit-log", "admin", csrf, new byte[0]).status);
        assertEquals(405, f.put("/audit-log", "admin", csrf, new byte[0]).status);
        assertEquals(405, f.delete("/audit-log", "admin", csrf).status);
    }

    private static IUserInfo makeUserInfo(String id, List<String> roles) {
        return (IUserInfo) Proxy.newProxyInstance(
                IUserInfo.class.getClassLoader(),
                new Class<?>[]{IUserInfo.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> id;
                    case "getName" -> id;
                    case "getRoles" -> roles;
                    default -> null;
                });
    }

    private static HttpServletRequest mockRequest(
            String method,
            String pathInfo,
            String username,
            Map<String, String> params,
            Map<String, String> headers,
            byte[] body
    ) {
        byte[] payload = body != null ? body : new byte[0];
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "getMethod" -> method;
                    case "getPathInfo" -> pathInfo;
                    case "getRemoteUser" -> username;
                    case "getUserPrincipal" -> username != null ? (Principal) () -> username : null;
                    case "getParameter" -> params.get(args[0]);
                    case "getHeader" -> headers.get(args[0]);
                    case "getContentLengthLong" -> (long) payload.length;
                    case "getContentType" -> headers.get("Content-Type");
                    case "getInputStream" -> new ServletInputStream() {
                        private final ByteArrayInputStream in = new ByteArrayInputStream(payload);
                        @Override public boolean isFinished() { return in.available() == 0; }
                        @Override public boolean isReady() { return true; }
                        @Override public void setReadListener(ReadListener readListener) {}
                        @Override public int read() { return in.read(); }
                    };
                    default -> null;
                });
    }

    private static final class MockResponse {
        int status = 200;
        String contentType;
        final Map<String, String> headers = new LinkedHashMap<>();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        String bodyString() {
            return out.toString(StandardCharsets.UTF_8);
        }

        HttpServletResponse asServletResponse() {
            return (HttpServletResponse) Proxy.newProxyInstance(
                    HttpServletResponse.class.getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setStatus" -> { status = (Integer) args[0]; yield null; }
                        case "setContentType" -> { contentType = (String) args[0]; yield null; }
                        case "setHeader", "addHeader" -> { headers.put((String) args[0], (String) args[1]); yield null; }
                        case "setContentLength" -> null;
                        case "getOutputStream" -> new ServletOutputStream() {
                            @Override public boolean isReady() { return true; }
                            @Override public void setWriteListener(WriteListener writeListener) {}
                            @Override public void write(int b) { out.write(b); }
                        };
                        default -> null;
                    });
        }
    }

    private static final class InMemoryConfigRepo implements IModuleConfigRepository {
        private final Map<String, ModuleConfig> map = new LinkedHashMap<>();
        @Override public List<ModuleConfig> getAllModulesConfigurations() { return new ArrayList<>(map.values()); }
        @Override public boolean contains(String moduleID) { return map.containsKey(moduleID); }
        @Override public ModuleConfig get(String moduleID) { return map.get(moduleID); }
        @Override public void add(ModuleConfig... configList) {
            for (ModuleConfig c : configList) map.put(c.id, c);
        }
        @Override public void update(ModuleConfig... configList) {
            for (ModuleConfig c : configList) map.put(c.id, c);
        }
        @Override public void remove(String... moduleIDs) {
            for (String id : moduleIDs) map.remove(id);
        }
        @Override public void commit() {}
        @Override public void close() {}
        @Override public org.sensorhub.impl.module.ModuleClassFinder getModuleClassFinder() {
            return new org.sensorhub.impl.module.ModuleClassFinder();
        }
    }
}
