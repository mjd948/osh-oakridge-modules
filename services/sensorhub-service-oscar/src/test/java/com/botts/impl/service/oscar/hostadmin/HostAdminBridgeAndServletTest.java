/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.hostadmin;

import com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.After;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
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
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class HostAdminBridgeAndServletTest {

    private static final Logger LOG = LoggerFactory.getLogger(HostAdminBridgeAndServletTest.class);
    private static final Instant FIXED_NOW = Instant.parse("2026-12-05T15:30:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
    private static final boolean POSIX = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @After
    public void resetSystemProperties() {
        System.clearProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE);
        System.clearProperty(HostAdminBridge.PROP_GUI_ENABLED);
        System.clearProperty(HostAdminBridge.PROP_CONTROL_DIR);
    }

    @Test
    public void authGatingAndCsrfEnforcement() throws Exception {
        Path ctrl = tempFolder.newFolder("auth-ctrl").toPath();
        HostAdminBridge bridge = new HostAdminBridge(ctrl, FIXED_CLOCK, LOG);
        ISensorHub hub = stubHub(Map.of(
                "real-admin", List.of("admin"),
                "operator1", List.of("operator"),
                "viewer1", List.of("viewer"),
                "admin", List.of("operator"), // literal "admin" username without admin role
                "svc-fed-hq", List.of("admin") // federation service account with admin role must still be blocked
        ));
        HostAdminServlet servlet = new HostAdminServlet(hub, bridge, LOG);
        String someUuid = UUID.randomUUID().toString();

        // 401 unauthenticated across GET and POST
        ResponseCapture unauthStatus = doGet(servlet, "/status", null);
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, unauthStatus.status);
        assertSecurityHeaders(unauthStatus);

        ResponseCapture unauthResult = doGet(servlet, "/results/" + someUuid, null);
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, unauthResult.status);
        assertSecurityHeaders(unauthResult);

        ResponseCapture unauthPost = doPost(servlet, "/action", null, Map.of("X-Requested-With", "XMLHttpRequest"),
                "{\"action\":\"ups-status\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, unauthPost.status);
        assertSecurityHeaders(unauthPost);

        ResponseCapture unauthPostNoCsrf = doPost(servlet, "/action", null, Map.of(),
                "{\"action\":\"ups-status\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, unauthPostNoCsrf.status);

        // 403 non-admin roles (operator, viewer, username="admin" without admin role, svc-fed-*)
        for (String deniedUser : List.of("operator1", "viewer1", "admin", "svc-fed-hq")) {
            ResponseCapture rGet = doGet(servlet, "/status", deniedUser);
            assertEquals("GET /status must reject " + deniedUser, HttpServletResponse.SC_FORBIDDEN, rGet.status);
            assertSecurityHeaders(rGet);

            ResponseCapture rRes = doGet(servlet, "/results/" + someUuid, deniedUser);
            assertEquals("GET /results must reject " + deniedUser, HttpServletResponse.SC_FORBIDDEN, rRes.status);

            ResponseCapture rPost = doPost(servlet, "/action", deniedUser,
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"action\":\"ups-status\",\"params\":{}}");
            assertEquals("POST /action must reject " + deniedUser, HttpServletResponse.SC_FORBIDDEN, rPost.status);
            assertSecurityHeaders(rPost);
        }

        // 403 missing CSRF header on POST for real admin
        ResponseCapture noCsrf = doPost(servlet, "/action", "real-admin", Map.of(),
                "{\"action\":\"ups-status\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_FORBIDDEN, noCsrf.status);
        assertSecurityHeaders(noCsrf);

        // 403 mismatched Origin on POST for real admin
        ResponseCapture badOrigin = doPost(servlet, "/action", "real-admin",
                Map.of("Origin", "https://evil.example.com", "Host", "oscar.local"),
                "{\"action\":\"ups-status\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_FORBIDDEN, badOrigin.status);

        // 413 oversize JSON (> 64 KiB)
        String hugePayload = "{\"action\":\"ups-status\",\"pad\":\"" + "a".repeat(70_000) + "\"}";
        ResponseCapture oversize = doPost(servlet, "/action", "real-admin",
                Map.of("X-Requested-With", "XMLHttpRequest"), hugePayload);
        assertEquals(413, oversize.status);
        assertSecurityHeaders(oversize);

        // 200 GET /status for real admin
        ResponseCapture okStatus = doGet(servlet, "/status", "real-admin");
        assertEquals(HttpServletResponse.SC_OK, okStatus.status);
        assertSecurityHeaders(okStatus);

        // 202 POST /action for real admin with X-Requested-With
        ResponseCapture okPost = doPost(servlet, "/action", "real-admin",
                Map.of("X-Requested-With", "XMLHttpRequest"),
                "{\"action\":\"ups-status\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_ACCEPTED, okPost.status);
        assertSecurityHeaders(okPost);

        // Clear request.json and verify same-origin Origin == Host also passes CSRF
        Files.deleteIfExists(ctrl.resolve("request.json"));
        ResponseCapture okSameOrigin = doPost(servlet, "/action", "real-admin",
                Map.of("Origin", "https://oscar.local:443", "Host", "oscar.local:443"),
                "{\"action\":\"ups-status\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_ACCEPTED, okSameOrigin.status);
    }

    @Test
    public void sandboxModeAndGuiDisabledPolicy() throws Exception {
        Path ctrl = tempFolder.newFolder("policy-ctrl").toPath();
        HostAdminBridge bridge = new HostAdminBridge(ctrl, FIXED_CLOCK, LOG);
        HostAdminServlet servlet = new HostAdminServlet(adminHub(), bridge, LOG);

        // Sandbox mode -> hostAdminEnabled=false, sandboxMode=true, POST returns 403
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");
        ResponseCapture sbStatus = doGet(servlet, "/status", "real-admin");
        assertEquals(HttpServletResponse.SC_OK, sbStatus.status);
        JsonObject sbJson = sbStatus.json();
        assertTrue(sbJson.get("sandboxMode").getAsBoolean());
        assertFalse(sbJson.get("hostAdminEnabled").getAsBoolean());

        ResponseCapture sbPost = doPost(servlet, "/action", "real-admin",
                Map.of("X-Requested-With", "XMLHttpRequest"),
                "{\"action\":\"ups-dry-run\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_FORBIDDEN, sbPost.status);
        assertFalse(Files.exists(ctrl.resolve("request.json")));

        // Normal mode + oscar.hostAdmin.guiEnabled=false -> hostAdminEnabled=false, POST returns 403
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "false");
        System.setProperty(HostAdminBridge.PROP_GUI_ENABLED, "false");
        ResponseCapture disStatus = doGet(servlet, "/status", "real-admin");
        assertEquals(HttpServletResponse.SC_OK, disStatus.status);
        JsonObject disJson = disStatus.json();
        assertFalse(disJson.get("sandboxMode").getAsBoolean());
        assertFalse(disJson.get("hostAdminEnabled").getAsBoolean());

        ResponseCapture disPost = doPost(servlet, "/action", "real-admin",
                Map.of("X-Requested-With", "XMLHttpRequest"),
                "{\"action\":\"ups-dry-run\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_FORBIDDEN, disPost.status);
        assertFalse(Files.exists(ctrl.resolve("request.json")));

        // guiEnabled=disabled also disables
        System.setProperty(HostAdminBridge.PROP_GUI_ENABLED, "disabled");
        ResponseCapture disPost2 = doPost(servlet, "/action", "real-admin",
                Map.of("X-Requested-With", "XMLHttpRequest"),
                "{\"action\":\"ups-dry-run\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_FORBIDDEN, disPost2.status);
    }

    @Test
    public void validActionQueueingAndCanonicalization() throws Exception {
        Path ctrl = tempFolder.newFolder("queue-ctrl").toPath();
        HostAdminBridge bridge = new HostAdminBridge(ctrl, FIXED_CLOCK, LOG);
        HostAdminServlet servlet = new HostAdminServlet(adminHub(), bridge, LOG);
        Path reqFile = ctrl.resolve("request.json");

        // 1. ups-configure with powerOffHost alias -> canonicalized to poweroffHost
        ResponseCapture upsResp = postAction(servlet, """
                {
                  "action": "ups-configure",
                  "params": {
                    "driver": "nut",
                    "minBatteryPct": 25,
                    "minRuntimeSeconds": 300,
                    "autoShutdown": true,
                    "powerOffHost": true,
                    "upsName": "ups0@localhost"
                  }
                }
                """);
        assertEquals(HttpServletResponse.SC_ACCEPTED, upsResp.status);
        JsonObject upsAck = upsResp.json();
        assertEquals("QUEUED", upsAck.get("state").getAsString());
        assertEquals("ups-configure", upsAck.get("action").getAsString());
        assertEquals("real-admin", upsAck.get("requestedBy").getAsString());
        assertEquals("2026-12-05T15:30:00Z", upsAck.get("requestedAtUtc").getAsString());
        assertTrue(HostAdminBridge.UUID_PATTERN.matcher(upsAck.get("requestId").getAsString()).matches());

        assertTrue(Files.isRegularFile(reqFile));
        if (POSIX) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(reqFile)));
        }
        JsonObject queuedUps = JsonParser.parseString(Files.readString(reqFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(1, queuedUps.get("schemaVersion").getAsInt());
        assertEquals(upsAck.get("requestId").getAsString(), queuedUps.get("requestId").getAsString());
        JsonObject upsParams = queuedUps.getAsJsonObject("params");
        assertEquals("nut", upsParams.get("driver").getAsString());
        assertEquals(25, upsParams.get("minBatteryPct").getAsInt());
        assertEquals(300, upsParams.get("minRuntimeSeconds").getAsInt());
        assertTrue(upsParams.get("autoShutdown").getAsBoolean());
        assertTrue(upsParams.get("poweroffHost").getAsBoolean());
        assertFalse("Camel-case alias must be canonicalized to poweroffHost", upsParams.has("powerOffHost"));
        assertEquals("ups0@localhost", upsParams.get("upsName").getAsString());
        Files.delete(reqFile);

        // 2. ups-dry-run
        assertEquals(202, postAction(servlet, "{\"action\":\"ups-dry-run\",\"params\":{}}").status);
        Files.delete(reqFile);

        // 3. tls-refresh with SAN list
        assertEquals(202, postAction(servlet, """
                {"action":"tls-refresh","params":{"sanList":["oscar.site1.local","10.10.0.5"]}}
                """).status);
        JsonObject queuedTls = JsonParser.parseString(Files.readString(reqFile, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonArray sans = queuedTls.getAsJsonObject("params").getAsJsonArray("sanList");
        assertEquals(2, sans.size());
        assertEquals("oscar.site1.local", sans.get(0).getAsString());
        assertEquals("10.10.0.5", sans.get(1).getAsString());
        Files.delete(reqFile);

        // 4. archive-verify
        assertEquals(202, postAction(servlet, "{\"action\":\"archive-verify\"}").status);
        Files.delete(reqFile);

        // 5. archive-hold-create (trims reason) and archive-hold-release
        String genUuid = UUID.randomUUID().toString();
        assertEquals(202, postAction(servlet, """
                {
                  "action": "archive-hold-create",
                  "params": {
                    "storeKey": "obs:primary",
                    "idScope": 42,
                    "generation": "%s",
                    "reason": "  Legal evidence retention case 2026-12  "
                  }
                }
                """.formatted(genUuid)).status);
        JsonObject queuedHold = JsonParser.parseString(Files.readString(reqFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("Legal evidence retention case 2026-12",
                queuedHold.getAsJsonObject("params").get("reason").getAsString());
        Files.delete(reqFile);

        String holdUuid = UUID.randomUUID().toString();
        assertEquals(202, postAction(servlet,
                "{\"action\":\"archive-hold-release\",\"params\":{\"holdId\":\"" + holdUuid + "\"}}").status);
        Files.delete(reqFile);

        // 6. host-check & host-health-refresh
        assertEquals(202, postAction(servlet,
                "{\"action\":\"host-check\",\"params\":{\"allowDhcp\":true}}").status);
        Files.delete(reqFile);

        assertEquals(202, postAction(servlet,
                "{\"action\":\"host-health-refresh\",\"params\":{\"ensureInstalled\":true}}").status);
        Files.delete(reqFile);

        // 7. container-logs (default tail=100 and explicit tail=50)
        assertEquals(202, postAction(servlet,
                "{\"action\":\"container-logs\",\"params\":{\"service\":\"oscar\"}}").status);
        JsonObject queuedLogsDefault = JsonParser.parseString(Files.readString(reqFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(100, queuedLogsDefault.getAsJsonObject("params").get("tail").getAsInt());
        Files.delete(reqFile);

        assertEquals(202, postAction(servlet,
                "{\"action\":\"container-logs\",\"params\":{\"service\":\"postgres\",\"tail\":50}}").status);
        JsonObject queuedLogs50 = JsonParser.parseString(Files.readString(reqFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("postgres", queuedLogs50.getAsJsonObject("params").get("service").getAsString());
        assertEquals(50, queuedLogs50.getAsJsonObject("params").get("tail").getAsInt());
        Files.delete(reqFile);

        // 8. discover-devices
        assertEquals(202, postAction(servlet,
                "{\"action\":\"discover-devices\",\"params\":{\"interfaceName\":\"eth0\"}}").status);
        Files.delete(reqFile);

        // 9. Remaining zero-param operational actions (complete 19-action coverage)
        for (String zeroParamAction : List.of(
                "ups-status", "ups-disable", "archive-status", "archive-hold-list",
                "remote-access-status", "rpm-proxy-status", "rpm-proxy-restart", "rpm-proxy-stop")) {
            ResponseCapture rc = postAction(servlet,
                    "{\"action\":\"" + zeroParamAction + "\",\"params\":{}}");
            assertEquals("Expected 202 for " + zeroParamAction, HttpServletResponse.SC_ACCEPTED, rc.status);
            Files.delete(reqFile);
        }
    }

    @Test
    public void remoteAccessEnrollIsolatesSecretKeyAndNeverLeaks() throws Exception {
        Path ctrl = tempFolder.newFolder("secret-ctrl").toPath();
        HostAdminBridge bridge = new HostAdminBridge(ctrl, FIXED_CLOCK, LOG);
        HostAdminServlet servlet = new HostAdminServlet(adminHub(), bridge, LOG);

        String secretKey = "hskey-preauth-TopSecret987654321_!@#";
        ResponseCapture resp = postAction(servlet, """
                {
                  "action": "remote-access-enroll",
                  "params": {
                    "domain": "oscar.port-alpha.org",
                    "service": "port-alpha-oscar",
                    "loginUrl": "https://vpn.port-alpha.org/auth",
                    "authKey": "%s"
                  }
                }
                """.formatted(secretKey));

        assertEquals(HttpServletResponse.SC_ACCEPTED, resp.status);
        String httpBody = resp.bodyUtf8();
        assertFalse("HTTP response must never contain authKey", httpBody.contains(secretKey));
        assertFalse("HTTP response must never contain authKey field name", httpBody.contains("authKey"));

        JsonObject ack = resp.json();
        String requestId = ack.get("requestId").getAsString();

        // request.json must contain canonical params and ZERO occurrence of authKey
        Path reqFile = ctrl.resolve("request.json");
        String reqRaw = Files.readString(reqFile, StandardCharsets.UTF_8);
        assertFalse("request.json must never contain authKey value", reqRaw.contains(secretKey));
        assertFalse("request.json must never contain authKey field name", reqRaw.contains("authKey"));
        JsonObject reqJson = JsonParser.parseString(reqRaw).getAsJsonObject();
        JsonObject params = reqJson.getAsJsonObject("params");
        assertEquals("oscar.port-alpha.org", params.get("domain").getAsString());
        assertEquals("port-alpha-oscar", params.get("service").getAsString());
        assertEquals("https://vpn.port-alpha.org/auth", params.get("loginUrl").getAsString());

        // secrets/<requestId>.key must exist with 0600 permissions and exact secret content
        Path secretFile = ctrl.resolve("secrets").resolve(requestId + ".key");
        assertTrue("Secret key file must exist", Files.isRegularFile(secretFile));
        assertEquals(secretKey, Files.readString(secretFile, StandardCharsets.UTF_8));
        if (POSIX) {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(secretFile);
            assertEquals("rw-------", PosixFilePermissions.toString(perms));
            Set<PosixFilePermission> dirPerms = Files.getPosixFilePermissions(ctrl.resolve("secrets"));
            assertEquals("rwx------", PosixFilePermissions.toString(dirPerms));
        }

        // Invalid authKey (contains whitespace) -> 400 and never echoed back
        Files.delete(reqFile);
        String badKey = "secret with spaces 999";
        ResponseCapture badResp = postAction(servlet, """
                {
                  "action": "remote-access-enroll",
                  "params": {
                    "domain": "oscar.port-alpha.org",
                    "service": "port-alpha-oscar",
                    "authKey": "%s"
                  }
                }
                """.formatted(badKey));
        assertEquals(HttpServletResponse.SC_BAD_REQUEST, badResp.status);
        assertFalse("Error message must not echo rejected authKey", badResp.bodyUtf8().contains(badKey));
    }

    @Test
    public void conflictWhenQueuedOrBusyAndExpiryAllowsOverwrite() throws Exception {
        Path ctrl = tempFolder.newFolder("conflict-ctrl").toPath();
        HostAdminBridge bridge = new HostAdminBridge(ctrl, FIXED_CLOCK, LOG);
        HostAdminServlet servlet = new HostAdminServlet(adminHub(), bridge, LOG);

        // First request succeeds
        ResponseCapture first = postAction(servlet, "{\"action\":\"ups-status\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_ACCEPTED, first.status);

        // Second request while first is still QUEUED (< 15 min old) -> 409 Conflict
        ResponseCapture second = postAction(servlet, "{\"action\":\"archive-status\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_CONFLICT, second.status);
        assertSecurityHeaders(second);

        // Advancing clock past 15 minutes allows overwriting stale orphaned request.json
        Clock sixteenMinLater = Clock.fixed(FIXED_NOW.plusSeconds(16 * 60), ZoneOffset.UTC);
        HostAdminServlet laterServlet = new HostAdminServlet(
                adminHub(), new HostAdminBridge(ctrl, sixteenMinLater, LOG), LOG);
        ResponseCapture afterExpiry = postAction(laterServlet, "{\"action\":\"archive-status\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_ACCEPTED, afterExpiry.status);

        // Pop request.json and write status.json with busy=true -> 409 Conflict
        Files.delete(ctrl.resolve("request.json"));
        Files.writeString(ctrl.resolve("status.json"), """
                {
                  "schemaVersion": 1,
                  "agentActive": true,
                  "hostOs": "linux",
                  "hostArch": "x86_64",
                  "oscarVersion": "4.2.0",
                  "lastHeartbeatUtc": "2026-12-05T15:29:55Z",
                  "busy": true,
                  "activeRequestId": "11111111-2222-3333-4444-555555555555",
                  "activeAction": "archive-verify",
                  "supportedActions": [],
                  "recentTasks": [],
                  "latestByAction": {}
                }
                """, StandardCharsets.UTF_8);

        ResponseCapture whileBusy = postAction(servlet, "{\"action\":\"ups-status\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_CONFLICT, whileBusy.status);
    }

    @Test
    public void rejectsForbiddenActionsInvalidParamsAndTraversal() throws Exception {
        Path ctrl = tempFolder.newFolder("reject-ctrl").toPath();
        HostAdminBridge bridge = new HostAdminBridge(ctrl, FIXED_CLOCK, LOG);
        HostAdminServlet servlet = new HostAdminServlet(adminHub(), bridge, LOG);

        // All forbidden host-CLI-only actions -> 400 Bad Request
        for (String forbidden : List.of(
                "init", "prepare-host", "create-autoinstall-usb", "firstboot-wizard",
                "reset-admin-password", "identify-nics", "stage-site-network",
                "apply-site-network", "stop", "restore", "usb-backup",
                "archive-purge", "ups-shutdown", "unknown-arbitrary-action")) {
            ResponseCapture r = postAction(servlet, "{\"action\":\"" + forbidden + "\",\"params\":{}}");
            assertEquals("Forbidden action '" + forbidden + "' must return 400",
                    HttpServletResponse.SC_BAD_REQUEST, r.status);
        }
        assertFalse(Files.exists(ctrl.resolve("request.json")));

        // Out-of-bounds params, type mismatches, unexpected extra params, injection strings
        List<String> invalidPayloads = List.of(
                // minBatteryPct out of bounds (< 10 and > 80) and float/string
                "{\"action\":\"ups-configure\",\"params\":{\"driver\":\"nut\",\"minBatteryPct\":5,\"minRuntimeSeconds\":300,\"autoShutdown\":true,\"poweroffHost\":false}}",
                "{\"action\":\"ups-configure\",\"params\":{\"driver\":\"nut\",\"minBatteryPct\":95,\"minRuntimeSeconds\":300,\"autoShutdown\":true,\"poweroffHost\":false}}",
                "{\"action\":\"ups-configure\",\"params\":{\"driver\":\"nut\",\"minBatteryPct\":20.5,\"minRuntimeSeconds\":300,\"autoShutdown\":true,\"poweroffHost\":false}}",
                "{\"action\":\"ups-configure\",\"params\":{\"driver\":\"nut\",\"minBatteryPct\":\"20\",\"minRuntimeSeconds\":300,\"autoShutdown\":true,\"poweroffHost\":false}}",
                // conflicting poweroffHost vs powerOffHost
                "{\"action\":\"ups-configure\",\"params\":{\"driver\":\"nut\",\"minBatteryPct\":20,\"minRuntimeSeconds\":300,\"autoShutdown\":true,\"poweroffHost\":true,\"powerOffHost\":false}}",
                // invalid driver & injection upsName
                "{\"action\":\"ups-configure\",\"params\":{\"driver\":\"shell\",\"minBatteryPct\":20,\"minRuntimeSeconds\":300,\"autoShutdown\":true,\"poweroffHost\":false}}",
                "{\"action\":\"ups-configure\",\"params\":{\"driver\":\"nut\",\"minBatteryPct\":20,\"minRuntimeSeconds\":300,\"autoShutdown\":true,\"poweroffHost\":false,\"upsName\":\"ups0;id\"}}",
                // container-logs out-of-bounds tail & disallowed service
                "{\"action\":\"container-logs\",\"params\":{\"service\":\"oscar\",\"tail\":500}}",
                "{\"action\":\"container-logs\",\"params\":{\"service\":\"oscar\",\"tail\":0}}",
                "{\"action\":\"container-logs\",\"params\":{\"service\":\"nginx\",\"tail\":50}}",
                // unexpected extra params
                "{\"action\":\"ups-status\",\"params\":{\"extra\":\"boom\"}}",
                "{\"action\":\"container-logs\",\"params\":{\"service\":\"oscar\",\"cmd\":\"id\"}}",
                // Unicode BiDi format override character in archive-hold-create reason
                "{\"action\":\"archive-hold-create\",\"params\":{\"storeKey\":\"obs:primary\",\"idScope\":1,\"generation\":\"11111111-1111-1111-1111-111111111111\",\"reason\":\"Hold \\u202e spoofing\"}}",
                // unexpected top-level key
                "{\"action\":\"ups-status\",\"params\":{},\"sudo\":true}",
                // injection & control chars in archive-hold-create reason
                "{\"action\":\"archive-hold-create\",\"params\":{\"storeKey\":\"obs\",\"idScope\":1,\"generation\":\"11111111-2222-3333-4444-555555555555\",\"reason\":\"case; rm -rf /\"}}",
                "{\"action\":\"archive-hold-create\",\"params\":{\"storeKey\":\"obs\",\"idScope\":1,\"generation\":\"11111111-2222-3333-4444-555555555555\",\"reason\":\"bad\\u0000null\"}}",
                "{\"action\":\"archive-hold-create\",\"params\":{\"storeKey\":\"obs\",\"idScope\":1,\"generation\":\"11111111-2222-3333-4444-555555555555\",\"reason\":\"-flag-injection\"}}",
                "{\"action\":\"archive-hold-create\",\"params\":{\"storeKey\":\"obs\",\"idScope\":-1,\"generation\":\"11111111-2222-3333-4444-555555555555\",\"reason\":\"valid\"}}",
                // tls-refresh leading dash and > 16 entries
                "{\"action\":\"tls-refresh\",\"params\":{\"sanList\":[\"-bad-flag\"]}}",
                "{\"action\":\"tls-refresh\",\"params\":{\"sanList\":[\"a1\",\"a2\",\"a3\",\"a4\",\"a5\",\"a6\",\"a7\",\"a8\",\"a9\",\"a10\",\"a11\",\"a12\",\"a13\",\"a14\",\"a15\",\"a16\",\"a17\"]}}",
                // discover-devices injection
                "{\"action\":\"discover-devices\",\"params\":{\"interfaceName\":\"eth0;id\"}}",
                // remote-access-enroll non-https loginUrl & missing authKey
                "{\"action\":\"remote-access-enroll\",\"params\":{\"domain\":\"oscar.example.com\",\"service\":\"site1\",\"loginUrl\":\"http://insecure.example.com\",\"authKey\":\"validkey\"}}",
                "{\"action\":\"remote-access-enroll\",\"params\":{\"domain\":\"oscar.example.com\",\"service\":\"site1\"}}"
        );
        for (String payload : invalidPayloads) {
            ResponseCapture r = postAction(servlet, payload);
            assertEquals("Expected 400 for payload: " + payload, HttpServletResponse.SC_BAD_REQUEST, r.status);
        }

        // Path traversal & invalid UUID on /results/*
        for (String badPath : List.of(
                "/results/..",
                "/results/../status.json",
                "/results/../../etc/passwd",
                "/results/..%2Fstatus.json",
                "/results/not-a-uuid",
                "/results/")) {
            ResponseCapture r = doGet(servlet, badPath, "real-admin");
            assertEquals("Path '" + badPath + "' must be rejected with 400",
                    HttpServletResponse.SC_BAD_REQUEST, r.status);
        }

    }

    @Test
    public void rejectsSymlinkedStatusAndResults() throws Exception {
        Path ctrl = tempFolder.newFolder("symlink-status-ctrl").toPath();
        HostAdminBridge bridge = new HostAdminBridge(ctrl, FIXED_CLOCK, LOG);
        HostAdminServlet servlet = new HostAdminServlet(adminHub(), bridge, LOG);

        // Symlinked status.json must NEVER be followed or leaked
        Path outsideSecret = tempFolder.newFile("outside-status.json").toPath();
        Files.writeString(outsideSecret, """
                {
                  "schemaVersion": 1,
                  "agentActive": true,
                  "hostOs": "SYMLINK_LEAKED_OS",
                  "oscarVersion": "9.9.9-LEAKED",
                  "lastHeartbeatUtc": "2026-12-05T15:29:59Z",
                  "busy": false
                }
                """, StandardCharsets.UTF_8);
        Path statusLink = ctrl.resolve("status.json");
        createTestSymlink(statusLink, outsideSecret);

        ResponseCapture symStatusResp = doGet(servlet, "/status", "real-admin");
        assertEquals(HttpServletResponse.SC_OK, symStatusResp.status);
        assertFalse("Symlinked status.json must not leak content",
                symStatusResp.bodyUtf8().contains("SYMLINK_LEAKED_OS"));
        assertFalse(symStatusResp.json().get("agentActive").getAsBoolean());
        assertTrue(symStatusResp.json().get("staleHeartbeat").getAsBoolean());
        Files.delete(statusLink);

        // Symlinked results/<uuid>.json must NEVER be followed (403 Forbidden)
        Path resultsDir = Files.createDirectories(ctrl.resolve("results"));
        Path outsideResult = tempFolder.newFile("outside-result.json").toPath();
        Files.writeString(outsideResult,
                "{\"requestId\":\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\",\"redactedOutput\":\"SYMLINK_RESULT_LEAK\"}",
                StandardCharsets.UTF_8);
        String targetUuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        Path resultLink = resultsDir.resolve(targetUuid + ".json");
        createTestSymlink(resultLink, outsideResult);

        ResponseCapture symResResp = doGet(servlet, "/results/" + targetUuid, "real-admin");
        assertEquals(HttpServletResponse.SC_FORBIDDEN, symResResp.status);
        assertFalse(symResResp.bodyUtf8().contains("SYMLINK_RESULT_LEAK"));
        Files.delete(resultLink);
        Files.delete(resultsDir);

        // Symlinked results/ directory itself must NEVER be followed (403 Forbidden)
        Path outsideDir = tempFolder.newFolder("outside-results-dir").toPath();
        Files.writeString(outsideDir.resolve(targetUuid + ".json"),
                "{\"requestId\":\"" + targetUuid + "\",\"redactedOutput\":\"DIR_SYMLINK_LEAK\"}",
                StandardCharsets.UTF_8);
        createTestSymlink(ctrl.resolve("results"), outsideDir);

        ResponseCapture symDirResp = doGet(servlet, "/results/" + targetUuid, "real-admin");
        assertEquals(HttpServletResponse.SC_FORBIDDEN, symDirResp.status);
        assertFalse(symDirResp.bodyUtf8().contains("DIR_SYMLINK_LEAK"));
    }

    @Test
    public void resultsRoundTripQueuedFallbackAndStaleHeartbeat() throws Exception {
        Path ctrl = tempFolder.newFolder("roundtrip-ctrl").toPath();
        HostAdminBridge bridge = new HostAdminBridge(ctrl, FIXED_CLOCK, LOG);
        HostAdminServlet servlet = new HostAdminServlet(adminHub(), bridge, LOG);

        // 1. Missing status.json -> graceful agentActive=false, staleHeartbeat=true, all 19 actions listed
        ResponseCapture emptyStatus = doGet(servlet, "/status", "real-admin");
        assertEquals(HttpServletResponse.SC_OK, emptyStatus.status);
        JsonObject emptyJson = emptyStatus.json();
        assertEquals(1, emptyJson.get("schemaVersion").getAsInt());
        assertFalse(emptyJson.get("agentActive").getAsBoolean());
        assertTrue(emptyJson.get("staleHeartbeat").getAsBoolean());
        assertFalse(emptyJson.get("sandboxMode").getAsBoolean());
        assertTrue(emptyJson.get("hostAdminEnabled").getAsBoolean());
        assertEquals(19, emptyJson.getAsJsonArray("supportedActions").size());

        // 2. Queue an action and read GET /results/{requestId} while still QUEUED in request.json
        ResponseCapture queued = postAction(servlet, "{\"action\":\"host-check\",\"params\":{\"allowDhcp\":false}}");
        assertEquals(HttpServletResponse.SC_ACCEPTED, queued.status);
        String reqId = queued.json().get("requestId").getAsString();

        ResponseCapture queuedPoll = doGet(servlet, "/results/" + reqId, "real-admin");
        assertEquals(HttpServletResponse.SC_OK, queuedPoll.status);
        assertEquals("QUEUED", queuedPoll.json().get("state").getAsString());
        assertEquals("host-check", queuedPoll.json().get("action").getAsString());
        assertEquals(reqId, queuedPoll.json().get("requestId").getAsString());

        // Unknown UUID -> 404 Not Found
        ResponseCapture missingPoll = doGet(servlet, "/results/" + UUID.randomUUID(), "real-admin");
        assertEquals(HttpServletResponse.SC_NOT_FOUND, missingPoll.status);

        // 3. Simulate host agent completing task -> results/<requestId>.json written & request.json removed
        Files.delete(ctrl.resolve("request.json"));
        Path resultsDir = Files.createDirectories(ctrl.resolve("results"));
        Files.writeString(resultsDir.resolve(reqId + ".json"), """
                {
                  "schemaVersion": 1,
                  "requestId": "%s",
                  "action": "host-check",
                  "state": "SUCCEEDED",
                  "requestedBy": "real-admin",
                  "requestedAtUtc": "2026-12-05T15:30:00Z",
                  "startedAtUtc": "2026-12-05T15:30:02Z",
                  "completedAtUtc": "2026-12-05T15:30:04Z",
                  "exitCode": 0,
                  "summary": "All 6 host checks passed",
                  "data": { "passCount": 6, "warnCount": 0, "failCount": 0 },
                  "redactedOutput": "[PASS] Docker running"
                }
                """.formatted(reqId), StandardCharsets.UTF_8);

        ResponseCapture completedPoll = doGet(servlet, "/results/" + reqId, "real-admin");
        assertEquals(HttpServletResponse.SC_OK, completedPoll.status);
        JsonObject doneJson = completedPoll.json();
        assertEquals("SUCCEEDED", doneJson.get("state").getAsString());
        assertEquals(0, doneJson.get("exitCode").getAsInt());
        assertEquals("All 6 host checks passed", doneJson.get("summary").getAsString());
        assertEquals(6, doneJson.getAsJsonObject("data").get("passCount").getAsInt());

        // 4. Heartbeat staleness calculation: 30s -> fresh, 90s -> fresh, 91s -> stale
        writeStatusWithHeartbeat(ctrl, FIXED_NOW.minusSeconds(30).toString());
        JsonObject fresh30 = doGet(servlet, "/status", "real-admin").json();
        assertTrue(fresh30.get("agentActive").getAsBoolean());
        assertFalse(fresh30.get("staleHeartbeat").getAsBoolean());
        assertEquals("linux", fresh30.get("hostOs").getAsString());
        assertEquals("x86_64", fresh30.get("hostArch").getAsString());
        assertEquals("4.2.0", fresh30.get("oscarVersion").getAsString());

        writeStatusWithHeartbeat(ctrl, FIXED_NOW.minusSeconds(90).toString());
        assertFalse("Heartbeat exactly 90s old is not stale",
                doGet(servlet, "/status", "real-admin").json().get("staleHeartbeat").getAsBoolean());

        writeStatusWithHeartbeat(ctrl, FIXED_NOW.minusSeconds(91).toString());
        assertTrue("Heartbeat 91s old must be marked stale",
                doGet(servlet, "/status", "real-admin").json().get("staleHeartbeat").getAsBoolean());
    }

    @Test
    public void rejectsOversizedFilesAndCleansUpSecretsOnWriteFailure() throws Exception {
        Path ctrl = tempFolder.newFolder("bounds-ctrl").toPath();
        HostAdminBridge bridge = new HostAdminBridge(ctrl, FIXED_CLOCK, LOG);
        HostAdminServlet servlet = new HostAdminServlet(adminHub(), bridge, LOG);

        // 1. Oversized status.json (> 1 MiB) is rejected gracefully
        Files.writeString(ctrl.resolve("status.json"),
                "{\"agentActive\":true,\"pad\":\"" + "x".repeat(HostAdminBridge.MAX_STATUS_BYTES + 1024) + "\"}",
                StandardCharsets.UTF_8);
        ResponseCapture bigStatus = doGet(servlet, "/status", "real-admin");
        assertEquals(HttpServletResponse.SC_OK, bigStatus.status);
        assertFalse(bigStatus.json().get("agentActive").getAsBoolean());
        Files.delete(ctrl.resolve("status.json"));

        // 2. Oversized results/<uuid>.json (> 512 KiB) is rejected
        String bigId = UUID.randomUUID().toString();
        Path resDir = Files.createDirectories(ctrl.resolve("results"));
        Files.writeString(resDir.resolve(bigId + ".json"),
                "{\"requestId\":\"" + bigId + "\",\"redactedOutput\":\""
                        + "y".repeat(HostAdminBridge.MAX_RESULT_BYTES + 1024) + "\"}",
                StandardCharsets.UTF_8);
        ResponseCapture bigRes = doGet(servlet, "/results/" + bigId, "real-admin");
        assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, bigRes.status);

        // Symlink-free write-failure cleanup remains tested even when links are unavailable.
        if (POSIX) assertSecretsCleanedUpAfterWriteFailure(ctrl, servlet);
    }

    @Test
    public void rejectsSymlinkedRequestAndLeavesTargetUntouched() throws Exception {
        Path ctrl = tempFolder.newFolder("symlink-request-ctrl").toPath();
        HostAdminBridge bridge = new HostAdminBridge(ctrl, FIXED_CLOCK, LOG);
        HostAdminServlet servlet = new HostAdminServlet(adminHub(), bridge, LOG);

        // Symlinked request.json refuses POST /action (403) and leaves target & secrets untouched
        Path outsideTarget = tempFolder.newFile("outside-req.json").toPath();
        Files.writeString(outsideTarget, "DO_NOT_OVERWRITE", StandardCharsets.UTF_8);
        createTestSymlink(ctrl.resolve("request.json"), outsideTarget);

        ResponseCapture symReq = postAction(servlet, """
                {
                  "action": "remote-access-enroll",
                  "params": {
                    "domain": "oscar.example.org",
                    "service": "site-alpha",
                    "authKey": "hskey-never-left-behind"
                  }
                }
                """);
        assertEquals(HttpServletResponse.SC_FORBIDDEN, symReq.status);
        assertEquals("DO_NOT_OVERWRITE", Files.readString(outsideTarget, StandardCharsets.UTF_8));
        Path secDir = ctrl.resolve("secrets");
        if (Files.isDirectory(secDir)) {
            try (var s = Files.list(secDir)) {
                assertEquals(0L, s.count());
            }
        }
    }

    private static void assertSecretsCleanedUpAfterWriteFailure(Path ctrl, HostAdminServlet servlet) throws Exception {
        Path secDir = Files.createDirectories(ctrl.resolve("secrets"));
        Files.setPosixFilePermissions(secDir, PosixFilePermissions.fromString("rwx------"));
        Files.setPosixFilePermissions(ctrl, PosixFilePermissions.fromString("r-x------"));
        try {
            ResponseCapture writeFail = postAction(servlet, """
                    {
                      "action": "remote-access-enroll",
                      "params": {
                        "domain": "oscar.example.org",
                        "service": "site-alpha",
                        "authKey": "hskey-rollback-cleanup-test"
                      }
                    }
                    """);
            assertEquals(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, writeFail.status);
            try (var s = Files.list(secDir)) {
                assertEquals("Secret key file must be cleaned up when request.json write fails", 0L, s.count());
            }
        } finally {
            Files.setPosixFilePermissions(ctrl, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    public void wslVhdxCompactValidationWindowsGatingAndCancelWhileBusy() throws Exception {
        Path ctrl = tempFolder.newFolder("vhdx-compact-ctrl").toPath();
        HostAdminBridge bridge = new HostAdminBridge(ctrl, FIXED_CLOCK, LOG);
        ISensorHub hub = stubHub(Map.of(
                "real-admin", List.of("admin"),
                "operator1", List.of("operator")
        ));
        HostAdminServlet servlet = new HostAdminServlet(hub, bridge, LOG);

        // 1. Linux status must NOT advertise wsl-vhdx-compact (22 actions: 19 shared + 3 Linux os-patch) and must reject wsl-vhdx-compact
        writeStatusWithHeartbeat(ctrl, FIXED_NOW.toString());
        ResponseCapture linuxStatus = doGet(servlet, "/status", "real-admin");
        assertEquals(HttpServletResponse.SC_OK, linuxStatus.status);
        JsonArray linuxActions = linuxStatus.json().getAsJsonArray("supportedActions");
        assertEquals(22, linuxActions.size());
        assertFalse(linuxActions.toString().contains("wsl-vhdx-compact"));
        assertTrue(linuxActions.toString().contains("os-patch-check"));
        assertTrue(linuxActions.toString().contains("os-patch-apply"));
        assertTrue(linuxActions.toString().contains("os-patch-export-manifest"));

        ResponseCapture linuxReject = postAction(servlet,
                "{\"action\":\"wsl-vhdx-compact\",\"params\":{\"confirm\":\"COMPACT\",\"waitForIdleSeconds\":600}}");
        assertEquals(HttpServletResponse.SC_BAD_REQUEST, linuxReject.status);

        // 1b. Linux os-patch parameter validation and valid queueing
        assertEquals(HttpServletResponse.SC_BAD_REQUEST,
                postAction(servlet, "{\"action\":\"os-patch-apply\",\"params\":{}}").status);
        assertEquals(HttpServletResponse.SC_BAD_REQUEST,
                postAction(servlet, "{\"action\":\"os-patch-apply\",\"params\":{\"confirm\":\"yes\"}}").status);
        assertEquals(HttpServletResponse.SC_BAD_REQUEST,
                postAction(servlet, "{\"action\":\"os-patch-apply\",\"params\":{\"confirm\":\"PATCH\",\"waitForIdleSeconds\":3601}}").status);
        assertEquals(HttpServletResponse.SC_BAD_REQUEST,
                postAction(servlet, "{\"action\":\"os-patch-apply\",\"params\":{\"confirm\":\"PATCH\",\"extra\":1}}").status);
        ResponseCapture linuxPatchCheck = postAction(servlet,
                "{\"action\":\"os-patch-check\",\"params\":{\"refreshApt\":false}}");
        assertEquals(HttpServletResponse.SC_ACCEPTED, linuxPatchCheck.status);
        assertEquals("os-patch-check", linuxPatchCheck.json().get("action").getAsString());
        Files.deleteIfExists(ctrl.resolve("request.json"));
        ResponseCapture linuxPatchApply = postAction(servlet,
                "{\"action\":\"os-patch-apply\",\"params\":{\"confirm\":\"PATCH\",\"includeDocker\":true,\"rebootIfRequired\":true,\"ackTpm2RecoveryKey\":true,\"waitForIdleSeconds\":300}}");
        assertEquals(HttpServletResponse.SC_ACCEPTED, linuxPatchApply.status);
        assertEquals("os-patch-apply", linuxPatchApply.json().get("action").getAsString());
        Files.deleteIfExists(ctrl.resolve("request.json"));
        ResponseCapture linuxExportManifest = postAction(servlet,
                "{\"action\":\"os-patch-export-manifest\",\"params\":{}}");
        assertEquals(HttpServletResponse.SC_ACCEPTED, linuxExportManifest.status);
        Files.deleteIfExists(ctrl.resolve("request.json"));

        // 2. Windows status MUST advertise wsl-vhdx-compact (20 actions)
        Files.writeString(ctrl.resolve("status.json"), """
                {
                  "schemaVersion": 1,
                  "agentActive": true,
                  "hostOs": "windows",
                  "hostArch": "x86_64",
                  "oscarVersion": "4.4.3",
                  "lastHeartbeatUtc": "%s",
                  "busy": false,
                  "activeRequestId": null,
                  "activeAction": null,
                  "supportedActions": ["ups-status", "wsl-vhdx-compact"],
                  "recentTasks": [],
                  "latestByAction": {}
                }
                """.formatted(FIXED_NOW.toString()), StandardCharsets.UTF_8);

        ResponseCapture winStatus = doGet(servlet, "/status", "real-admin");
        assertEquals(HttpServletResponse.SC_OK, winStatus.status);
        JsonArray winActions = winStatus.json().getAsJsonArray("supportedActions");
        assertEquals(20, winActions.size());
        assertTrue(winActions.toString().contains("wsl-vhdx-compact"));
        assertFalse(winActions.toString().contains("os-patch-apply"));
        assertEquals(HttpServletResponse.SC_BAD_REQUEST,
                postAction(servlet, "{\"action\":\"os-patch-apply\",\"params\":{\"confirm\":\"PATCH\"}}").status);
        assertEquals(HttpServletResponse.SC_BAD_REQUEST,
                postAction(servlet, "{\"action\":\"os-patch-check\",\"params\":{}}").status);

        // 3. Parameter validation: confirm must strictly equal COMPACT; waitForIdleSeconds bounded 0..3600
        assertEquals(HttpServletResponse.SC_BAD_REQUEST,
                postAction(servlet, "{\"action\":\"wsl-vhdx-compact\",\"params\":{}}").status);
        assertEquals(HttpServletResponse.SC_BAD_REQUEST,
                postAction(servlet, "{\"action\":\"wsl-vhdx-compact\",\"params\":{\"confirm\":\"yes\"}}").status);
        assertEquals(HttpServletResponse.SC_BAD_REQUEST,
                postAction(servlet, "{\"action\":\"wsl-vhdx-compact\",\"params\":{\"confirm\":\"COMPACT\",\"waitForIdleSeconds\":-1}}").status);
        assertEquals(HttpServletResponse.SC_BAD_REQUEST,
                postAction(servlet, "{\"action\":\"wsl-vhdx-compact\",\"params\":{\"confirm\":\"COMPACT\",\"waitForIdleSeconds\":3601}}").status);
        assertEquals(HttpServletResponse.SC_BAD_REQUEST,
                postAction(servlet, "{\"action\":\"wsl-vhdx-compact\",\"params\":{\"confirm\":\"COMPACT\",\"extra\":1}}").status);

        // 4. Valid Windows compaction request succeeds (202) and writes request.json
        ResponseCapture queued = postAction(servlet,
                "{\"action\":\"wsl-vhdx-compact\",\"params\":{\"confirm\":\"COMPACT\",\"waitForIdleSeconds\":600}}");
        assertEquals(HttpServletResponse.SC_ACCEPTED, queued.status);
        String reqId = queued.json().get("requestId").getAsString();
        assertEquals("wsl-vhdx-compact", queued.json().get("action").getAsString());

        // 5. Simulate busy agent (WAITING_FOR_IDLE): POST /action must 409, while POST /cancel must 202!
        Files.writeString(ctrl.resolve("status.json"), """
                {
                  "schemaVersion": 1,
                  "agentActive": true,
                  "hostOs": "windows",
                  "hostArch": "x86_64",
                  "oscarVersion": "4.4.3",
                  "lastHeartbeatUtc": "%s",
                  "busy": true,
                  "activeRequestId": "%s",
                  "activeAction": "wsl-vhdx-compact",
                  "recentTasks": [],
                  "latestByAction": {}
                }
                """.formatted(FIXED_NOW.toString(), reqId), StandardCharsets.UTF_8);

        assertEquals(HttpServletResponse.SC_CONFLICT,
                postAction(servlet, "{\"action\":\"wsl-vhdx-compact\",\"params\":{\"confirm\":\"COMPACT\"}}").status);

        // RBAC + CSRF + UUID validation on POST /cancel
        assertEquals(HttpServletResponse.SC_FORBIDDEN,
                doPost(servlet, "/cancel", "operator1", Map.of("X-Requested-With", "XMLHttpRequest"),
                        "{\"requestId\":\"" + reqId + "\"}").status);
        assertEquals(HttpServletResponse.SC_FORBIDDEN,
                doPost(servlet, "/cancel", "real-admin", Map.of(),
                        "{\"requestId\":\"" + reqId + "\"}").status);
        assertEquals(HttpServletResponse.SC_BAD_REQUEST,
                doPost(servlet, "/cancel", "real-admin", Map.of("X-Requested-With", "XMLHttpRequest"),
                        "{\"requestId\":\"../evil\"}").status);

        // Authorized cancel while busy MUST succeed (202) and write cancel-<uuid>.flag
        ResponseCapture cancelResp = doPost(servlet, "/cancel", "real-admin",
                Map.of("X-Requested-With", "XMLHttpRequest"),
                "{\"requestId\":\"" + reqId + "\"}");
        assertEquals(HttpServletResponse.SC_ACCEPTED, cancelResp.status);
        assertTrue(cancelResp.json().get("cancelRequested").getAsBoolean());
        assertEquals(reqId, cancelResp.json().get("requestId").getAsString());

        Path cancelFlag = ctrl.resolve("cancel-" + reqId + ".flag");
        assertTrue("cancel sentinel file must exist", Files.isRegularFile(cancelFlag));
        assertTrue(Files.readString(cancelFlag, StandardCharsets.UTF_8).contains(reqId));
    }

    private static void createTestSymlink(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            Assume.assumeNoException("This host does not permit creating test symlinks", unavailable);
        }
    }

    private static void writeStatusWithHeartbeat(Path ctrl, String heartbeatIso) throws Exception {
        Files.writeString(ctrl.resolve("status.json"), """
                {
                  "schemaVersion": 1,
                  "agentActive": true,
                  "hostOs": "linux",
                  "hostArch": "x86_64",
                  "oscarVersion": "4.2.0",
                  "lastHeartbeatUtc": "%s",
                  "busy": false,
                  "activeRequestId": null,
                  "activeAction": null,
                  "supportedActions": ["ups-status"],
                  "recentTasks": [],
                  "latestByAction": {}
                }
                """.formatted(heartbeatIso), StandardCharsets.UTF_8);
    }

    private static ISensorHub adminHub() {
        return stubHub(Map.of("real-admin", List.of("admin")));
    }

    private static void assertSecurityHeaders(ResponseCapture resp) {
        assertEquals("no-store", resp.headers.get("Cache-Control"));
        assertEquals("nosniff", resp.headers.get("X-Content-Type-Options"));
    }

    private static ResponseCapture doGet(HostAdminServlet servlet, String pathInfo, String username) throws Exception {
        ResponseCapture cap = new ResponseCapture();
        servlet.doGet(stubRequest("GET", pathInfo, username, Map.of(), null), cap.proxy());
        return cap;
    }

    private static ResponseCapture postAction(HostAdminServlet servlet, String body) throws Exception {
        return doPost(servlet, "/action", "real-admin", Map.of("X-Requested-With", "XMLHttpRequest"), body);
    }

    private static ResponseCapture doPost(
            HostAdminServlet servlet,
            String pathInfo,
            String username,
            Map<String, String> headers,
            String body
    ) throws Exception {
        ResponseCapture cap = new ResponseCapture();
        servlet.doPost(stubRequest("POST", pathInfo, username, headers, body), cap.proxy());
        return cap;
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

    private static HttpServletRequest stubRequest(
            String httpMethod,
            String pathInfo,
            String username,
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
            @Override public int read(byte[] b, int off, int len) { return bais.read(b, off, len); }
        };
        Principal principal = username != null ? () -> username : null;
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMethod" -> httpMethod;
                    case "getPathInfo" -> pathInfo;
                    case "getRemoteUser" -> username;
                    case "getUserPrincipal" -> principal;
                    case "getHeader" -> {
                        String name = (String) args[0];
                        if (headers != null && name != null) {
                            for (Map.Entry<String, String> e : headers.entrySet()) {
                                if (e.getKey().equalsIgnoreCase(name)) {
                                    yield e.getValue();
                                }
                            }
                        }
                        yield null;
                    }
                    case "getContentLengthLong" -> (long) bodyBytes.length;
                    case "getContentLength" -> bodyBytes.length;
                    case "getInputStream" -> sis;
                    case "isUserInRole" -> false;
                    default -> null;
                });
    }

    private static final class ResponseCapture {
        int status = 200;
        String contentType;
        final Map<String, String> headers = new HashMap<>();
        final ByteArrayOutputStream body = new ByteArrayOutputStream();

        HttpServletResponse proxy() {
            ServletOutputStream sos = new ServletOutputStream() {
                @Override public boolean isReady() { return true; }
                @Override public void setWriteListener(WriteListener writeListener) {}
                @Override public void write(int b) { body.write(b); }
                @Override public void write(byte[] b, int off, int len) { body.write(b, off, len); }
            };
            return (HttpServletResponse) Proxy.newProxyInstance(
                    HttpServletResponse.class.getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "setStatus" -> status = (Integer) args[0];
                            case "setContentType" -> contentType = (String) args[0];
                            case "setHeader", "addHeader" -> headers.put((String) args[0], (String) args[1]);
                            case "getOutputStream" -> { return sos; }
                            default -> {}
                        }
                        return null;
                    });
        }

        String bodyUtf8() {
            return body.toString(StandardCharsets.UTF_8);
        }

        JsonObject json() {
            JsonObject obj = JsonParser.parseString(bodyUtf8()).getAsJsonObject();
            assertNotNull(obj);
            return obj;
        }
    }
}
