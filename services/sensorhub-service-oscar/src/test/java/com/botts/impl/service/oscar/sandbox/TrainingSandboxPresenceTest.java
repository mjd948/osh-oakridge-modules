/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.sandbox;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.After;
import org.junit.Test;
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
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class TrainingSandboxPresenceTest {

    @After
    public void clearSystemProperties() {
        System.clearProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE);
        System.clearProperty(TrainingSandboxEnvironment.PROP_ACADEMY_MODE);
        System.clearProperty(TrainingSandboxEnvironment.PROP_ACADEMY_OWNER);
        System.clearProperty(TrainingSandboxEnvironment.PROP_ACADEMY_IDLE_TTL_MINUTES);
        System.clearProperty(TrainingSandboxEnvironment.PROP_ACADEMY_CONTROL_BASE);
        System.clearProperty(TrainingSandboxEnvironment.PROP_PRESENCE_TTL_MS);
    }

    @Test
    public void operationalNodeKeepsActiveFastPathInertAndBlocksPresenceEndpoint() throws Exception {
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "false");
        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_MODE, "true");
        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_OWNER, "alice");
        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_CONTROL_BASE, "/custom/academy");

        assertFalse(TrainingSandboxEnvironment.isSandboxMode());
        assertFalse("Academy mode must stay false when sandbox mode is false", TrainingSandboxEnvironment.isAcademyMode());
        assertNull(TrainingSandboxEnvironment.getAcademyOwner());
        assertNull(TrainingSandboxEnvironment.getAcademyControlBase());

        ISensorHub hub = buildMockHub(Map.of("operator1", List.of("operator")));
        var logger = LoggerFactory.getLogger(TrainingSandboxPresenceTest.class);

        try (TrainingSandboxManager manager = new TrainingSandboxManager(hub, null, null, logger)) {
            TrainingSandboxServlet servlet = new TrainingSandboxServlet(hub, manager, logger);

            MockResp active = invoke(servlet, "GET", "/active", "operator1", Map.of(), null);
            assertEquals(200, active.status);
            assertEquals("no-store", active.headers.get("Cache-Control"));
            JsonObject activeJson = JsonParser.parseString(active.bodyString()).getAsJsonObject();
            assertEquals(1, activeJson.size());
            assertFalse(activeJson.get("sandboxMode").getAsBoolean());
            assertFalse(activeJson.has("presence"));
            assertFalse(activeJson.has("academyMode"));
            assertFalse(activeJson.has("sessionMode"));

            MockResp presenceBlocked = invoke(
                    servlet,
                    "POST",
                    "/presence",
                    "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"tabId\":\"tab-prod-0001\"}".getBytes(StandardCharsets.UTF_8));
            assertEquals(403, presenceBlocked.status);
        }
    }

    @Test
    public void presenceEndpointEnforcesAuthCsrfAndInputValidation() throws Exception {
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");

        ISensorHub hub = buildMockHub(Map.of(
                "operator1", List.of("operator"),
                "svc-fed-hub1", List.of("admin")));
        var logger = LoggerFactory.getLogger(TrainingSandboxPresenceTest.class);

        try (TrainingSandboxManager manager = new TrainingSandboxManager(hub, null, null, logger)) {
            TrainingSandboxServlet servlet = new TrainingSandboxServlet(hub, manager, logger);
            byte[] validBody = "{\"tabId\":\"tab-valid-0001\",\"activeTrack\":\"operator\"}"
                    .getBytes(StandardCharsets.UTF_8);

            // Unauthenticated -> 401 (both with and without CSRF header)
            assertEquals(401, invoke(servlet, "POST", "/presence", null, Map.of(), validBody).status);
            assertEquals(401, invoke(servlet, "POST", "/presence", null,
                    Map.of("X-Requested-With", "XMLHttpRequest"), validBody).status);

            // Federation service user -> 403
            assertEquals(403, invoke(servlet, "POST", "/presence", "svc-fed-hub1",
                    Map.of("X-Requested-With", "XMLHttpRequest"), validBody).status);

            // Missing CSRF header & Origin -> 403
            assertEquals(403, invoke(servlet, "POST", "/presence", "operator1", Map.of(), validBody).status);

            // Cross-origin Origin without X-Requested-With -> 403
            assertEquals(403, invoke(servlet, "POST", "/presence", "operator1",
                    Map.of("Origin", "https://evil.example", "Host", "oscar.local:8444"), validBody).status);

            // Same-origin Origin without X-Requested-With (navigator.sendBeacon compatibility) -> 200
            MockResp sameOrigin = invoke(servlet, "POST", "/presence", "operator1",
                    Map.of("Origin", "https://oscar.local:8444", "Host", "oscar.local:8444"), validBody);
            assertEquals(200, sameOrigin.status);
            assertEquals("no-store", sameOrigin.headers.get("Cache-Control"));

            // Invalid tabId values -> 400
            List<String> invalidBodies = List.of(
                    "{}",
                    "{\"tabId\":\"\"}",
                    "{\"tabId\":\"short77\"}",
                    "{\"tabId\":\"" + "a".repeat(65) + "\"}",
                    "{\"tabId\":\"tab with spaces\"}",
                    "{\"tabId\":\"../etc/passwd\"}",
                    "{\"tabId\":\"tab<script>123\"}",
                    "{\"tabId\":123456789}",
                    "{\"tabId\":\"tab-valid-0002\",\"leaving\":\"yes\"}"
            );
            for (String badJson : invalidBodies) {
                MockResp badResp = invoke(servlet, "POST", "/presence", "operator1",
                        Map.of("X-Requested-With", "XMLHttpRequest"), badJson.getBytes(StandardCharsets.UTF_8));
                assertEquals("Expected 400 for body: " + badJson, 400, badResp.status);
            }

            // Oversize JSON body -> 413
            byte[] oversize = ("{\"tabId\":\"tab-valid-0001\",\"pad\":\"" + "x".repeat(70_000) + "\"}")
                    .getBytes(StandardCharsets.UTF_8);
            assertEquals(413, invoke(servlet, "POST", "/presence", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"), oversize).status);
        }
    }

    @Test
    public void presenceTracksBrowsersUsersIgnoresClientUsernameHandlesLeavingAndExpiresByTtl() throws Exception {
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");
        System.setProperty(TrainingSandboxEnvironment.PROP_PRESENCE_TTL_MS, "30000");

        ISensorHub hub = buildMockHub(Map.of(
                "operator1", List.of("operator"),
                "alice", List.of("admin")));
        var logger = LoggerFactory.getLogger(TrainingSandboxPresenceTest.class);

        try (TrainingSandboxManager manager = new TrainingSandboxManager(hub, null, null, logger)) {
            TrainingSandboxServlet servlet = new TrainingSandboxServlet(hub, manager, logger);
            Map<String, String> csrf = Map.of("X-Requested-With", "XMLHttpRequest");

            // Client-supplied username in JSON must be ignored in favor of authenticated principal
            MockResp hb1 = invoke(servlet, "POST", "/presence", "operator1", csrf,
                    "{\"tabId\":\"tab-alpha-001\",\"username\":\"spoofed-admin\",\"activeTrack\":\"SUPERVISOR\"}"
                            .getBytes(StandardCharsets.UTF_8));
            assertEquals(200, hb1.status);
            assertEquals("no-store", hb1.headers.get("Cache-Control"));
            JsonObject p1 = JsonParser.parseString(hb1.bodyString()).getAsJsonObject();
            assertEquals("shared", p1.get("sessionMode").getAsString());
            assertEquals(1, p1.get("activeBrowsers").getAsInt());
            assertEquals(1, p1.get("activeUsers").getAsInt());
            assertEquals(0, p1.get("truncatedParticipants").getAsInt());
            assertEquals(30, p1.get("ttlSeconds").getAsInt());
            JsonArray list1 = p1.getAsJsonArray("participants");
            assertEquals(1, list1.size());
            assertEquals("operator1", list1.get(0).getAsJsonObject().get("username").getAsString());
            assertEquals(1, list1.get(0).getAsJsonObject().get("browserCount").getAsInt());
            assertEquals("supervisor", list1.get(0).getAsJsonObject().get("activeTrack").getAsString());

            // Second tab for operator1 with invalid activeTrack -> activeBrowsers=2, activeUsers=1, preserves valid track
            MockResp hb2 = invoke(servlet, "POST", "/presence", "operator1", csrf,
                    "{\"tabId\":\"tab-alpha-002\",\"activeTrack\":\"not-a-real-track\"}"
                            .getBytes(StandardCharsets.UTF_8));
            assertEquals(200, hb2.status);
            JsonObject p2 = JsonParser.parseString(hb2.bodyString()).getAsJsonObject();
            assertEquals(2, p2.get("activeBrowsers").getAsInt());
            assertEquals(1, p2.get("activeUsers").getAsInt());
            assertEquals(2, p2.getAsJsonArray("participants").get(0).getAsJsonObject().get("browserCount").getAsInt());
            assertEquals("supervisor", p2.getAsJsonArray("participants").get(0).getAsJsonObject().get("activeTrack").getAsString());

            // Second distinct user alice -> activeBrowsers=3, activeUsers=2, sorted deterministically (alice before operator1)
            MockResp hb3 = invoke(servlet, "POST", "/presence", "alice", csrf,
                    "{\"tabId\":\"tab-beta-0001\",\"activeTrack\":\"administrator\"}"
                            .getBytes(StandardCharsets.UTF_8));
            assertEquals(200, hb3.status);
            JsonObject p3 = JsonParser.parseString(hb3.bodyString()).getAsJsonObject();
            assertEquals(3, p3.get("activeBrowsers").getAsInt());
            assertEquals(2, p3.get("activeUsers").getAsInt());
            JsonArray list3 = p3.getAsJsonArray("participants");
            assertEquals(2, list3.size());
            assertEquals("alice", list3.get(0).getAsJsonObject().get("username").getAsString());
            assertEquals(1, list3.get(0).getAsJsonObject().get("browserCount").getAsInt());
            assertEquals("administrator", list3.get(0).getAsJsonObject().get("activeTrack").getAsString());
            assertEquals("operator1", list3.get(1).getAsJsonObject().get("username").getAsString());
            assertEquals(2, list3.get(1).getAsJsonObject().get("browserCount").getAsInt());

            // GET /active reflects shared mode and live presence snapshot
            MockResp activeResp = invoke(servlet, "GET", "/active", "alice", Map.of(), null);
            assertEquals(200, activeResp.status);
            JsonObject activeJson = JsonParser.parseString(activeResp.bodyString()).getAsJsonObject();
            assertTrue(activeJson.get("sandboxMode").getAsBoolean());
            assertFalse(activeJson.get("academyMode").getAsBoolean());
            assertEquals("shared", activeJson.get("sessionMode").getAsString());
            assertFalse(activeJson.has("academyOwner"));
            assertFalse(activeJson.has("idleTtlMinutes"));
            assertFalse(activeJson.has("academyControlBase"));
            JsonObject activePresence = activeJson.getAsJsonObject("presence");
            assertEquals(3, activePresence.get("activeBrowsers").getAsInt());
            assertEquals(2, activePresence.get("activeUsers").getAsInt());

            // Cross-user leaving=true must not evict another user's tab
            MockResp spoofLeave = invoke(servlet, "POST", "/presence", "alice", csrf,
                    "{\"tabId\":\"tab-alpha-001\",\"leaving\":true}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, spoofLeave.status);
            assertEquals(3, JsonParser.parseString(spoofLeave.bodyString()).getAsJsonObject().get("activeBrowsers").getAsInt());

            // Owner leaving=true decrements immediately
            MockResp leave1 = invoke(servlet, "POST", "/presence", "operator1", csrf,
                    "{\"tabId\":\"tab-alpha-001\",\"leaving\":true}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, leave1.status);
            JsonObject afterLeave1 = JsonParser.parseString(leave1.bodyString()).getAsJsonObject();
            assertEquals(2, afterLeave1.get("activeBrowsers").getAsInt());
            assertEquals(2, afterLeave1.get("activeUsers").getAsInt());

            MockResp leave2 = invoke(servlet, "POST", "/presence", "operator1", csrf,
                    "{\"tabId\":\"tab-alpha-002\",\"leaving\":true}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, leave2.status);
            JsonObject afterLeave2 = JsonParser.parseString(leave2.bodyString()).getAsJsonObject();
            assertEquals(1, afterLeave2.get("activeBrowsers").getAsInt());
            assertEquals(1, afterLeave2.get("activeUsers").getAsInt());

            // Short TTL expiry via -Doscar.sandbox.presenceTtlMs prunes stale entries
            System.setProperty(TrainingSandboxEnvironment.PROP_PRESENCE_TTL_MS, "120");
            MockResp ttlBeat = invoke(servlet, "POST", "/presence", "operator1", csrf,
                    "{\"tabId\":\"tab-ttl-00001\",\"activeTrack\":\"operator\"}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, ttlBeat.status);
            assertEquals(1, JsonParser.parseString(ttlBeat.bodyString()).getAsJsonObject().get("ttlSeconds").getAsInt());

            Thread.sleep(200L);

            MockResp afterExpiry = invoke(servlet, "GET", "/active", "operator1", Map.of(), null);
            assertEquals(200, afterExpiry.status);
            JsonObject expiredPresence = JsonParser.parseString(afterExpiry.bodyString())
                    .getAsJsonObject()
                    .getAsJsonObject("presence");
            assertEquals(0, expiredPresence.get("activeBrowsers").getAsInt());
            assertEquals(0, expiredPresence.get("activeUsers").getAsInt());
            assertEquals(0, expiredPresence.getAsJsonArray("participants").size());
        }
    }

    @Test
    public void presenceEnforcesMaxEntriesCapWithOldestEvictionAndParticipantLimit() throws Exception {
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");
        System.setProperty(TrainingSandboxEnvironment.PROP_PRESENCE_TTL_MS, "60000");

        Map<String, List<String>> users = new HashMap<>();
        for (int i = 1; i <= 10; i++) {
            users.put(String.format("user-%02d", i), List.of("operator"));
        }
        ISensorHub hub = buildMockHub(users);
        var logger = LoggerFactory.getLogger(TrainingSandboxPresenceTest.class);

        try (TrainingSandboxManager manager = new TrainingSandboxManager(hub, null, null, logger)) {
            TrainingSandboxServlet servlet = new TrainingSandboxServlet(hub, manager, logger);
            Map<String, String> csrf = Map.of("X-Requested-With", "XMLHttpRequest");

            // Insert oldest tab first and wait slightly so its lastSeenEpochMs is strictly older
            invoke(servlet, "POST", "/presence", "user-10", csrf,
                    "{\"tabId\":\"tab-oldest-0001\",\"activeTrack\":\"operator\"}".getBytes(StandardCharsets.UTF_8));
            Thread.sleep(20L);

            // Populate 10 distinct users to verify 8-participant display cap + truncatedParticipants=2
            for (int i = 1; i <= 10; i++) {
                String u = String.format("user-%02d", i);
                String body = String.format("{\"tabId\":\"tab-user-%02d-a\",\"activeTrack\":\"operator\"}", i);
                assertEquals(200, invoke(servlet, "POST", "/presence", u, csrf,
                        body.getBytes(StandardCharsets.UTF_8)).status);
            }

            Map<String, Object> tenUserSnap = manager.getPresenceSnapshot();
            assertEquals(11, tenUserSnap.get("activeBrowsers"));
            assertEquals(10, tenUserSnap.get("activeUsers"));
            assertEquals(2, tenUserSnap.get("truncatedParticipants"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> shown = (List<Map<String, Object>>) tenUserSnap.get("participants");
            assertEquals(8, shown.size());
            assertEquals("user-01", shown.get(0).get("username"));
            assertEquals("user-08", shown.get(7).get("username"));

            // Push well past 128 distinct tabs -> strictly capped at 128 and oldest tab evicted
            for (int i = 1; i <= 140; i++) {
                String tab = String.format("tab-cap-%04d", i);
                manager.recordPresence(tab, "user-01", "operator", false);
            }
            Map<String, Object> cappedSnap = manager.getPresenceSnapshot();
            assertEquals(TrainingSandboxManager.MAX_PRESENCE_ENTRIES, cappedSnap.get("activeBrowsers"));
            assertEquals(1, cappedSnap.get("activeUsers"));
        }
    }

    @Test
    public void academyModeEnvironmentGettersAndActivePayloadWorkWithSafeClamping() throws Exception {
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");
        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_MODE, "true");
        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_OWNER, "  alice.smith  ");
        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_IDLE_TTL_MINUTES, "90");
        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_CONTROL_BASE, "/_academy/api/session/");

        assertTrue(TrainingSandboxEnvironment.isAcademyMode());
        assertEquals("alice.smith", TrainingSandboxEnvironment.getAcademyOwner());
        assertEquals(90, TrainingSandboxEnvironment.getAcademyIdleTtlMinutes());
        assertEquals("/_academy/api/session", TrainingSandboxEnvironment.getAcademyControlBase());

        ISensorHub hub = buildMockHub(Map.of("alice.smith", List.of("admin")));
        var logger = LoggerFactory.getLogger(TrainingSandboxPresenceTest.class);

        try (TrainingSandboxManager manager = new TrainingSandboxManager(hub, null, null, logger)) {
            TrainingSandboxServlet servlet = new TrainingSandboxServlet(hub, manager, logger);
            MockResp resp = invoke(servlet, "GET", "/active", "alice.smith", Map.of(), null);
            assertEquals(200, resp.status);
            JsonObject json = JsonParser.parseString(resp.bodyString()).getAsJsonObject();
            assertTrue(json.get("sandboxMode").getAsBoolean());
            assertTrue(json.get("academyMode").getAsBoolean());
            assertEquals("dedicated", json.get("sessionMode").getAsString());
            assertEquals("alice.smith", json.get("academyOwner").getAsString());
            assertEquals(90, json.get("idleTtlMinutes").getAsInt());
            assertEquals("/_academy/api/session", json.get("academyControlBase").getAsString());
            assertEquals("dedicated", json.getAsJsonObject("presence").get("sessionMode").getAsString());
        }

        // Verify clamping and safe fallback on protocol-relative / external controlBase
        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_IDLE_TTL_MINUTES, "1");
        assertEquals(5, TrainingSandboxEnvironment.getAcademyIdleTtlMinutes());
        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_IDLE_TTL_MINUTES, "9999");
        assertEquals(480, TrainingSandboxEnvironment.getAcademyIdleTtlMinutes());

        System.setProperty(TrainingSandboxEnvironment.PROP_PRESENCE_TTL_MS, "5");
        assertEquals(100L, TrainingSandboxEnvironment.getPresenceTtlMs());
        System.setProperty(TrainingSandboxEnvironment.PROP_PRESENCE_TTL_MS, "9999999");
        assertEquals(300_000L, TrainingSandboxEnvironment.getPresenceTtlMs());

        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_CONTROL_BASE, "//evil.example/api");
        assertEquals("/_academy/api/session", TrainingSandboxEnvironment.getAcademyControlBase());
        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_CONTROL_BASE, "https://evil.example/api");
        assertEquals("/_academy/api/session", TrainingSandboxEnvironment.getAcademyControlBase());
    }

    private static ISensorHub buildMockHub(Map<String, List<String>> userRoles) {
        ISecurityManager sec = (ISecurityManager) Proxy.newProxyInstance(
                TrainingSandboxPresenceTest.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> {
                    if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1) {
                        String u = (String) args[0];
                        List<String> roles = userRoles.get(u);
                        return roles == null ? null : buildUserInfo(u, roles);
                    }
                    return null;
                });

        return (ISensorHub) Proxy.newProxyInstance(
                TrainingSandboxPresenceTest.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSecurityManager" -> sec;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "MockSensorHub";
                    default -> null;
                });
    }

    private static IUserInfo buildUserInfo(String username, Collection<String> roles) {
        return (IUserInfo) Proxy.newProxyInstance(
                TrainingSandboxPresenceTest.class.getClassLoader(),
                new Class<?>[]{IUserInfo.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId", "getName" -> username;
                    case "getRoles" -> roles;
                    default -> null;
                });
    }

    private static final class MockResp {
        int status = 200;
        String contentType;
        final Map<String, String> headers = new LinkedHashMap<>();
        final ByteArrayOutputStream body = new ByteArrayOutputStream();

        String bodyString() {
            return body.toString(StandardCharsets.UTF_8);
        }
    }

    private static MockResp invoke(
            TrainingSandboxServlet servlet,
            String method,
            String pathInfo,
            String remoteUser,
            Map<String, String> headers,
            byte[] bodyBytes
    ) throws Exception {
        byte[] payload = bodyBytes == null ? new byte[0] : bodyBytes;
        MockResp mockResp = new MockResp();

        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(
                TrainingSandboxPresenceTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "getMethod" -> method;
                    case "getPathInfo" -> pathInfo;
                    case "getContextPath" -> "/sensorhub";
                    case "getServletPath" -> "/oscar/sandbox";
                    case "getRemoteUser" -> remoteUser;
                    case "getUserPrincipal" -> remoteUser == null ? null : (Principal) () -> remoteUser;
                    case "isUserInRole" -> "admin".equalsIgnoreCase(remoteUser) && "admin".equals(args[0]);
                    case "getHeader" -> {
                        String key = (String) args[0];
                        for (var e : headers.entrySet()) {
                            if (e.getKey().equalsIgnoreCase(key)) {
                                yield e.getValue();
                            }
                        }
                        yield null;
                    }
                    case "getInputStream" -> new ServletInputStream() {
                        private final ByteArrayInputStream in = new ByteArrayInputStream(payload);
                        @Override public boolean isFinished() { return in.available() == 0; }
                        @Override public boolean isReady() { return true; }
                        @Override public void setReadListener(ReadListener readListener) {}
                        @Override public int read() { return in.read(); }
                        @Override public int read(byte[] b, int off, int len) { return in.read(b, off, len); }
                    };
                    case "getContentLength" -> payload.length;
                    case "getContentLengthLong" -> (long) payload.length;
                    default -> null;
                });

        StringWriter writerBuf = new StringWriter();
        PrintWriter printWriter = new PrintWriter(writerBuf);
        HttpServletResponse resp = (HttpServletResponse) Proxy.newProxyInstance(
                TrainingSandboxPresenceTest.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "setStatus" -> { mockResp.status = (Integer) args[0]; yield null; }
                    case "getStatus" -> mockResp.status;
                    case "sendError" -> { mockResp.status = (Integer) args[0]; yield null; }
                    case "setContentType" -> { mockResp.contentType = (String) args[0]; yield null; }
                    case "getContentType" -> mockResp.contentType;
                    case "setHeader", "addHeader" -> { mockResp.headers.put((String) args[0], (String) args[1]); yield null; }
                    case "getHeader" -> mockResp.headers.get((String) args[0]);
                    case "setContentLength", "setContentLengthLong" -> null;
                    case "isCommitted" -> false;
                    case "getOutputStream" -> new ServletOutputStream() {
                        @Override public boolean isReady() { return true; }
                        @Override public void setWriteListener(WriteListener writeListener) {}
                        @Override public void write(int b) { mockResp.body.write(b); }
                        @Override public void write(byte[] b, int off, int len) { mockResp.body.write(b, off, len); }
                    };
                    case "getWriter" -> printWriter;
                    default -> null;
                });

        servlet.service(req, resp);
        printWriter.flush();
        if (mockResp.body.size() == 0 && writerBuf.getBuffer().length() > 0) {
            mockResp.body.write(writerBuf.toString().getBytes(StandardCharsets.UTF_8));
        }
        return mockResp;
    }

    @Test
    public void hostControlUnexpectedErrorDoesNotLeakInternalExceptionDetails() throws Exception {
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "false");
        ISensorHub hub = buildMockHub(Map.of("admin", List.of("admin")));
        var logger = LoggerFactory.getLogger(TrainingSandboxPresenceTest.class);
        try (TrainingSandboxManager manager = new TrainingSandboxManager(hub, null, null, logger)) {
            TrainingSandboxServlet servlet = new TrainingSandboxServlet(hub, manager, logger);
            HttpServletRequest failingReq = (HttpServletRequest) Proxy.newProxyInstance(
                    TrainingSandboxPresenceTest.class.getClassLoader(),
                    new Class<?>[]{HttpServletRequest.class},
                    (proxy, m, args) -> switch (m.getName()) {
                        case "getMethod" -> "POST";
                        case "getPathInfo" -> "/host";
                        case "getContextPath" -> "/sensorhub";
                        case "getServletPath" -> "/oscar/sandbox";
                        case "getRemoteUser" -> "admin";
                        case "getUserPrincipal" -> (Principal) () -> "admin";
                        case "isUserInRole" -> "admin".equals(args[0]);
                        case "getHeader" -> "X-Requested-With".equalsIgnoreCase((String) args[0]) ? "XMLHttpRequest" : null;
                        case "getInputStream" -> throw new RuntimeException("internal-db-secret-path:/srv/private/stack");
                        default -> null;
                    });
            MockResp mockResp = new MockResp();
            HttpServletResponse resp = (HttpServletResponse) Proxy.newProxyInstance(
                    TrainingSandboxPresenceTest.class.getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class},
                    (proxy, m, args) -> switch (m.getName()) {
                        case "setStatus" -> { mockResp.status = (Integer) args[0]; yield null; }
                        case "getStatus" -> mockResp.status;
                        case "setContentType" -> { mockResp.contentType = (String) args[0]; yield null; }
                        case "setHeader", "addHeader" -> { mockResp.headers.put((String) args[0], (String) args[1]); yield null; }
                        case "setContentLength", "setContentLengthLong" -> null;
                        case "isCommitted" -> false;
                        case "getOutputStream" -> new ServletOutputStream() {
                            @Override public boolean isReady() { return true; }
                            @Override public void setWriteListener(WriteListener writeListener) {}
                            @Override public void write(int b) { mockResp.body.write(b); }
                            @Override public void write(byte[] b, int off, int len) { mockResp.body.write(b, off, len); }
                        };
                        default -> null;
                    });

            servlet.service(failingReq, resp);
            assertEquals(500, mockResp.status);
            String body = mockResp.body.toString(StandardCharsets.UTF_8);
            assertFalse("Unexpected 500 error must not leak internal exception details",
                    body.contains("internal-db-secret-path"));
            assertTrue(body.contains("Training Sandbox host control request failed."));
        }
    }
}
