/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package org.sensorhub.impl.security.session;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.security.IPermissionPath;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.api.security.IUserRegistry;
import org.sensorhub.impl.security.BasicSecurityRealmConfig.UserConfig;
import org.slf4j.LoggerFactory;

/**
 * Tests opt-in RFC 5424/5425 Syslog-over-TLS SIEM forwarding:
 * zero overhead when disabled, loopback TLS delivery for audit/token/auth-failure events,
 * secret redaction &amp; CRLF/SD-PARAM injection defense, non-blocking drop under
 * unreachable collector, and clean live reconfigure &amp; shutdown.
 */
public class SyslogTlsForwarderTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @After
    public void ensureNoLingeringSiemHook() {
        OscarSettingsAuditLog.setSiemForwarder(null);
    }

    @Test
    public void spawnsZeroThreadsAndRegistersNoHookWhenDisabled() throws Exception {
        BasicSessionConfig cfg = new BasicSessionConfig();
        assertFalse("SIEM Syslog TLS must be disabled by default", cfg.syslogTlsEnabled);

        Path storePath = tempFolder.newFile("disabled-id.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");

        BasicSessionAuthenticator auth = createAuthenticator(cfg, storePath, registry);
        try {
            assertFalse(auth.getSyslogForwarderForTesting().isActive());
            assertNull("OscarSettingsAuditLog hook must remain null when disabled",
                    OscarSettingsAuditLog.getSiemForwarderForTesting());
            assertEquals("Zero SIEM worker threads may exist when disabled",
                    0, countThreadsNamed(SyslogTlsForwarder.WORKER_THREAD_NAME));
        } finally {
            auth.close();
        }
    }

    @Test
    public void deliversRfc5424OctetCountedAuditTokenAndAuthFailureEventsOverLoopbackTls() throws Exception {
        LoopbackTlsCollector collector = startLoopbackCollector();
        BasicSessionAuthenticator auth = null;
        try {
            Path storePath = tempFolder.newFile("siem-active.json").toPath();
            Files.deleteIfExists(storePath);
            InMemoryUserRegistry registry = new InMemoryUserRegistry();
            registry.addAdmin("admin", "StrongAdminPassword!23");

            BasicSessionConfig cfg = new BasicSessionConfig();
            cfg.syslogTlsEnabled = true;
            cfg.syslogTlsHost = "localhost";
            cfg.syslogTlsPort = collector.port;
            cfg.syslogTlsTrustedCaCertificatePath = collector.caCertFile.toString();
            cfg.syslogTlsFacility = 10;
            cfg.syslogTlsAppName = "oscar-site1";
            cfg.syslogTlsForwardAuthFailures = true;
            cfg.trustedTunnelSsoEnabled = true;
            cfg.trustedTunnelSharedSecret = "TunnelSecretKey_1234567890";
            cfg.oidcEnabled = true;
            cfg.oidcIssuerUrl = "https://127.0.0.1:1/unreachable-oidc";

            auth = createAuthenticator(cfg, storePath, registry);
            assertTrue(auth.getSyslogForwarderForTesting().isActive());
            assertEquals(1, countThreadsNamed(SyslogTlsForwarder.WORKER_THREAD_NAME));

            Cookie adminCookie = signIn(auth, "admin", "StrongAdminPassword!23");

            // 1. Token lifecycle (create, disable, enable, revoke) -> delivered via OscarSettingsAuditLog
            ResponseCapture createMob = new ResponseCapture();
            auth.validateRequest(createJsonRequest("POST", "/sensorhub/session/admin/mobile-tokens",
                    "{\"label\":\"Gate Phone\",\"laneKey\":\"MIKE-01\",\"expiresInDays\":30}",
                    new Cookie[]{adminCookie}, "portal.example.test"), createMob.proxy(), true);
            assertEquals(201, createMob.status);
            JsonObject mobJson = JsonParser.parseString(createMob.bodyUtf8()).getAsJsonObject();
            String rawMobToken = mobJson.get("token").getAsString();
            String mobId = mobJson.getAsJsonObject("record").get("id").getAsString();

            String msgCreate = collector.awaitMessage(5_000L);
            assertRfc5424Frame(msgCreate, 85, "oscar-site1", "audit.token.create");
            assertTrue("Expected mobile token label in audit frame: " + msgCreate, msgCreate.contains("Gate Phone"));
            assertFalse("Raw mobile token must NEVER appear in SIEM payload", msgCreate.contains(rawMobToken));

            // 2. Bearer 403 (unauthorized mobile path)
            ResponseCapture mob403 = new ResponseCapture();
            auth.validateRequest(createRequest("GET", "/sensorhub/buckets/mobile/MIKE-02/live",
                    Map.of(), null, Map.of("Host", "portal.example.test", "Authorization", "Bearer " + rawMobToken)),
                    mob403.proxy(), true);
            assertEquals(403, mob403.status);
            String msgMob403 = collector.awaitMessage(5_000L);
            assertRfc5424Frame(msgMob403, 84, "oscar-site1", "auth.failure.bearer-mobile");
            assertTrue(msgMob403.contains("httpStatus=\"403\""));

            // Disable -> enable -> revoke mobile token
            ResponseCapture disableMob = new ResponseCapture();
            auth.validateRequest(createJsonRequest("PATCH", "/sensorhub/session/admin/mobile-tokens/" + mobId,
                    "{\"enabled\":false}", new Cookie[]{adminCookie}, "portal.example.test"), disableMob.proxy(), true);
            assertEquals(200, disableMob.status);
            assertRfc5424Frame(collector.awaitMessage(5_000L), 85, "oscar-site1", "audit.token.disable");

            // 3. Bearer 401 (disabled mobile token)
            ResponseCapture mob401 = new ResponseCapture();
            auth.validateRequest(createRequest("GET", "/sensorhub/buckets/mobile/MIKE-01/live",
                    Map.of(), null, Map.of("Host", "portal.example.test", "Authorization", "Bearer " + rawMobToken)),
                    mob401.proxy(), true);
            assertEquals(401, mob401.status);
            String msgMob401 = collector.awaitMessage(5_000L);
            assertRfc5424Frame(msgMob401, 84, "oscar-site1", "auth.failure.bearer-mobile");
            assertTrue(msgMob401.contains("httpStatus=\"401\""));

            ResponseCapture enableMob = new ResponseCapture();
            auth.validateRequest(createJsonRequest("PATCH", "/sensorhub/session/admin/mobile-tokens/" + mobId,
                    "{\"enabled\":true}", new Cookie[]{adminCookie}, "portal.example.test"), enableMob.proxy(), true);
            assertEquals(200, enableMob.status);
            assertRfc5424Frame(collector.awaitMessage(5_000L), 85, "oscar-site1", "audit.token.enable");

            ResponseCapture revokeMob = new ResponseCapture();
            auth.validateRequest(createJsonRequest("DELETE", "/sensorhub/session/admin/mobile-tokens/" + mobId,
                    "{}", new Cookie[]{adminCookie}, "portal.example.test"), revokeMob.proxy(), true);
            assertEquals(200, revokeMob.status);
            assertRfc5424Frame(collector.awaitMessage(5_000L), 85, "oscar-site1", "audit.token.revoke");

            // 4. Trusted Tunnel 403 collision
            ResponseCapture tunnel403 = new ResponseCapture();
            auth.validateRequest(createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                    Map.of("Host", "portal.example.test",
                           "X-Oscar-Tunnel-Secret", cfg.trustedTunnelSharedSecret,
                           "X-Authentik-Username", "admin")),
                    tunnel403.proxy(), true);
            assertEquals(403, tunnel403.status);
            String msgTunnel403 = collector.awaitMessage(5_000L);
            assertRfc5424Frame(msgTunnel403, 84, "oscar-site1", "auth.failure.trusted-tunnel");
            assertTrue(msgTunnel403.contains("httpStatus=\"403\""));

            // 5. Basic 401 failure
            String badBasic = "Basic " + Base64.getEncoder()
                    .encodeToString("admin:WrongBasicPass!99".getBytes(StandardCharsets.UTF_8));
            ResponseCapture basic401 = new ResponseCapture();
            auth.validateRequest(createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                    Map.of("Host", "portal.example.test", "Authorization", badBasic)), basic401.proxy(), true);
            assertEquals(401, basic401.status);
            String msgBasic401 = collector.awaitMessage(5_000L);
            assertRfc5424Frame(msgBasic401, 84, "oscar-site1", "auth.failure.basic");
            assertTrue(msgBasic401.contains("httpStatus=\"401\""));

            // 6. Form 401 failure
            ResponseCapture form401 = new ResponseCapture();
            auth.validateRequest(createRequest("POST", "/login",
                    Map.of("username", "admin", "password", "WrongFormPass!99"),
                    null, Map.of("Host", "portal.example.test")), form401.proxy(), true);
            assertEquals(401, form401.status);
            String msgForm401 = collector.awaitMessage(5_000L);
            assertRfc5424Frame(msgForm401, 84, "oscar-site1", "auth.failure.form");
            assertTrue(msgForm401.contains("httpStatus=\"401\""));

            // 7. OIDC 401 callback failure
            ResponseCapture oidc401 = new ResponseCapture();
            auth.validateRequest(createRequest("GET", "/login/oidc/callback",
                    Map.of("state", "invalid-state", "code", "bad-code"),
                    null, Map.of("Host", "portal.example.test")), oidc401.proxy(), true);
            assertEquals(401, oidc401.status);
            String msgOidc401 = collector.awaitMessage(5_000L);
            assertRfc5424Frame(msgOidc401, 84, "oscar-site1", "auth.failure.oidc");
            assertTrue(msgOidc401.contains("httpStatus=\"401\""));

            // Telemetry reflects delivered events
            Map<String, Object> telemetry = auth.getSyslogForwarderForTesting().telemetrySummary();
            assertEquals(Boolean.TRUE, telemetry.get("active"));
            assertTrue(((Number) telemetry.get("sentCount")).longValue() >= 8L);
            assertEquals(0L, ((Number) telemetry.get("droppedCount")).longValue());
        } finally {
            if (auth != null) {
                auth.close();
            }
            collector.close();
        }
        assertEquals("Worker thread must exit cleanly on close()",
                0, countThreadsNamed(SyslogTlsForwarder.WORKER_THREAD_NAME));
    }

    @Test
    public void redactsSecretsNeutralizesCrlfAndSdParamInjectionAndEnforces4096ByteCap() {
        SyslogTlsForwarder.ConfigSnapshot cfg = new SyslogTlsForwarder.ConfigSnapshot(
                true, "siem.example.test", 6514, "", 10, "oscar\r\nEvil App", true);

        // Secret redaction + CRLF + SD-PARAM breakout attempt
        String payload = SyslogTlsForwarder.formatAuthFailure(
                cfg,
                "bearer-mobile",
                "bad\"user] [evil@1 x=\"1\"]\r\n<13>1 forged",
                "10.0.0.5\r\nInjected",
                401,
                "Failed with oscar_mob_TopSecret12345 and oscar_fed_FedSecret999 and Bearer eyJsecret.jwt.token and rtsp://cam:pw123@10.0.0.2/live\r\nNEWLINE",
                "/sensorhub/buckets/mobile/MIKE-01?tok=oscar_inv_InviteSecret88",
                Instant.parse("2026-12-21T12:00:00Z"));

        assertFalse("Must never contain CR", payload.contains("\r"));
        assertFalse("Must never contain LF", payload.contains("\n"));
        assertFalse("Must redact oscar_mob_ secret", payload.contains("oscar_mob_TopSecret12345"));
        assertFalse("Must redact oscar_fed_ secret", payload.contains("oscar_fed_FedSecret999"));
        assertFalse("Must redact oscar_inv_ secret", payload.contains("oscar_inv_InviteSecret88"));
        assertFalse("Must redact Bearer token", payload.contains("eyJsecret.jwt.token"));
        assertFalse("Must redact URI password", payload.contains("pw123"));
        assertTrue("Must contain [REDACTED]", payload.contains(OscarSettingsAuditLog.REDACTED));
        // SD-PARAM escaping preserves structural integrity (escaped \" and \])
        assertTrue("Quotes in SD-PARAM must be escaped", payload.contains("actor=\"bad\\\"user\\]"));
        assertTrue("App name must strip whitespace/CRLF", payload.contains(" oscarEvilApp "));

        // 4096-byte UTF-8 cap with multi-byte Unicode characters
        String hugeReason = "\u65e5\u672c\u8a9e".repeat(2000);
        String capped = SyslogTlsForwarder.formatAuthFailure(
                cfg, "basic", "operator", "10.0.0.5", 401, hugeReason, "/api",
                Instant.parse("2026-12-21T12:00:00Z"));
        byte[] utf8 = capped.getBytes(StandardCharsets.UTF_8);
        assertTrue("Message must be capped at <= 4096 UTF-8 bytes, got " + utf8.length,
                utf8.length <= SyslogTlsForwarder.MAX_MESSAGE_BYTES);
        assertTrue("Truncated message should end with ellipsis", capped.endsWith("..."));
    }

    @Test
    public void dropsNonBlockinglyWhenCollectorUnreachableAndSupportsLiveReconfigure() throws Exception {
        // Reserve a closed loopback port so connects fail immediately with ECONNREFUSED
        int closedPort;
        try (ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = ss.getLocalPort();
        }

        Path storePath = tempFolder.newFile("siem-reconfig.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");

        BasicSessionConfig cfg = new BasicSessionConfig();
        cfg.syslogTlsEnabled = true;
        cfg.syslogTlsHost = "127.0.0.1";
        cfg.syslogTlsPort = closedPort;
        cfg.syslogTlsForwardAuthFailures = true;

        BasicSessionAuthenticator auth = createAuthenticator(cfg, storePath, registry);
        LoopbackTlsCollector liveCollector = null;
        try {
            SyslogTlsForwarder forwarder = auth.getSyslogForwarderForTesting();
            forwarder.setTimeoutsForTesting(200, 200, 50L);

            // Blast 2,500 events -> must complete non-blockingly and drop excess beyond 2048 cap
            long t0 = System.nanoTime();
            for (int i = 0; i < SyslogTlsForwarder.QUEUE_CAPACITY + 450; i++) {
                forwarder.forwardAuthFailure("basic", "attacker", "192.0.2.10", 401, "Denied #" + i, "/api");
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            assertTrue("Non-blocking enqueue of 2500 events must be fast (< 2s), took " + elapsedMs + "ms",
                    elapsedMs < 2_000L);
            Map<String, Object> unreachableTelemetry = forwarder.telemetrySummary();
            assertTrue("Expected non-blocking drops > 0 under unreachable collector: " + unreachableTelemetry,
                    ((Number) unreachableTelemetry.get("droppedCount")).longValue() > 0L);

            // Live reconfigure via PUT /sensorhub/session/admin/policy -> point to live loopback collector
            liveCollector = startLoopbackCollector();
            Cookie adminCookie = signIn(auth, "admin", "StrongAdminPassword!23");

            String enableLiveJson = "{"
                    + "\"syslogTlsEnabled\":true,"
                    + "\"syslogTlsHost\":\"localhost\","
                    + "\"syslogTlsPort\":" + liveCollector.port + ","
                    + "\"syslogTlsTrustedCaCertificatePath\":\""
                    + liveCollector.caCertFile.toString().replace("\\", "\\\\") + "\","
                    + "\"syslogTlsFacility\":10,"
                    + "\"syslogTlsAppName\":\"oscar-live\","
                    + "\"syslogTlsForwardAuthFailures\":true"
                    + "}";
            ResponseCapture reconfResp = new ResponseCapture();
            auth.validateRequest(createJsonRequest("PUT", "/sensorhub/session/admin/policy",
                    enableLiveJson, new Cookie[]{adminCookie}, "portal.example.test"), reconfResp.proxy(), true);
            assertEquals(reconfResp.bodyUtf8(), 200, reconfResp.status);
            JsonObject policyJson = JsonParser.parseString(reconfResp.bodyUtf8()).getAsJsonObject();
            assertTrue(policyJson.get("syslogTlsEnabled").getAsBoolean());
            assertEquals("oscar-live", policyJson.get("syslogTlsAppName").getAsString());
            assertTrue(policyJson.has("syslogTlsTelemetry"));

            // Verify live collector receives events after hot reconfigure (drain any queued prior messages first)
            boolean sawUpdatePolicy = false;
            long deadline = System.currentTimeMillis() + 5_000L;
            while (System.currentTimeMillis() < deadline) {
                String m = liveCollector.awaitMessage(500L);
                if (m != null && m.contains("audit.security.update_policy")) {
                    sawUpdatePolicy = true;
                    break;
                }
            }
            assertTrue("Live collector must receive audit.security.update_policy after hot reconfigure", sawUpdatePolicy);

            // Live disable via PUT /sensorhub/session/admin/policy -> stops worker thread and clears audit hook
            ResponseCapture disableResp = new ResponseCapture();
            auth.validateRequest(createJsonRequest("PUT", "/sensorhub/session/admin/policy",
                    "{\"syslogTlsEnabled\":false}", new Cookie[]{adminCookie}, "portal.example.test"),
                    disableResp.proxy(), true);
            assertEquals(200, disableResp.status);
            assertFalse(forwarder.isActive());
            assertNull("Disabling SIEM must clear OscarSettingsAuditLog hook",
                    OscarSettingsAuditLog.getSiemForwarderForTesting());
            assertEquals("Disabling SIEM must cleanly terminate worker thread",
                    0, countThreadsNamed(SyslogTlsForwarder.WORKER_THREAD_NAME));
        } finally {
            auth.close();
            if (liveCollector != null) {
                liveCollector.close();
            }
        }
    }

    @Test
    public void rejectsInvalidCaPathInPolicyAndKeepsWorkerAliveOnDirectInvalidConfig() throws Exception {
        Path storePath = tempFolder.newFile("siem-invalid-ca.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");

        // 1. Policy update rejects NUL bytes, control characters, and embedded quotes without mutating config
        BasicSessionConfig policyCfg = new BasicSessionConfig();
        BasicSessionAuthenticator policyAuth = createAuthenticator(policyCfg, storePath, registry);
        try {
            Cookie adminCookie = signIn(policyAuth, "admin", "StrongAdminPassword!23");

            String[] invalidBodies = {
                    "{\"syslogTlsEnabled\":true,\"syslogTlsHost\":\"siem.example.test\",\"syslogTlsTrustedCaCertificatePath\":\"/etc/ssl/bad\\u0000ca.pem\"}",
                    "{\"syslogTlsEnabled\":true,\"syslogTlsHost\":\"siem.example.test\",\"syslogTlsTrustedCaCertificatePath\":\"/etc/ssl/bad\\nca.pem\"}",
                    "{\"syslogTlsEnabled\":true,\"syslogTlsHost\":\"siem.example.test\",\"syslogTlsTrustedCaCertificatePath\":\"/etc/ssl/\\\"quoted\\\".pem\"}"
            };
            for (String invalidBody : invalidBodies) {
                ResponseCapture resp = new ResponseCapture();
                policyAuth.validateRequest(createJsonRequest("PUT", "/sensorhub/session/admin/policy",
                        invalidBody, new Cookie[]{adminCookie}, "portal.example.test"), resp.proxy(), true);
                assertEquals("Invalid CA path must be rejected with 400: " + invalidBody, 400, resp.status);
                assertFalse("Rejected policy update must not enable SIEM", policyCfg.syslogTlsEnabled);
                assertEquals("Rejected policy update must not persist invalid CA path",
                        "", policyCfg.syslogTlsTrustedCaCertificatePath);
            }
            assertEquals("Zero SIEM worker threads may spawn after rejected policy updates",
                    0, countThreadsNamed(SyslogTlsForwarder.WORKER_THREAD_NAME));
        } finally {
            policyAuth.close();
        }

        // 2. Even if an invalid CA path (containing NUL byte) is supplied directly via config,
        //    the worker thread must NOT die; it must record lastError and resume delivery after reconfigure.
        LoopbackTlsCollector liveCollector = startLoopbackCollector();
        BasicSessionConfig directCfg = new BasicSessionConfig();
        directCfg.syslogTlsEnabled = true;
        directCfg.syslogTlsHost = "localhost";
        directCfg.syslogTlsPort = liveCollector.port;
        directCfg.syslogTlsTrustedCaCertificatePath = "/etc/ssl/bad\u0000ca.pem";
        directCfg.syslogTlsForwardAuthFailures = true;

        SyslogTlsForwarder forwarder = new SyslogTlsForwarder(
                directCfg, LoggerFactory.getLogger(SyslogTlsForwarderTest.class));
        try {
            forwarder.setTimeoutsForTesting(200, 200, 25L);
            Thread originalWorker = findWorkerThread(SyslogTlsForwarder.WORKER_THREAD_NAME);
            assertNotNull("Expected active SIEM worker thread", originalWorker);

            forwarder.forwardAuthFailure("basic", "operator", "192.0.2.55", 401, "Invalid CA test", "/api");

            long deadline = System.currentTimeMillis() + 5_000L;
            Map<String, Object> telemetry = forwarder.telemetrySummary();
            while (System.currentTimeMillis() < deadline
                    && ((Number) telemetry.get("failedCount")).longValue() < 1L) {
                Thread.sleep(25L);
                telemetry = forwarder.telemetrySummary();
            }

            assertTrue("Expected failedCount >= 1 for invalid CA path: " + telemetry,
                    ((Number) telemetry.get("failedCount")).longValue() >= 1L);
            String recordedErr = String.valueOf(telemetry.get("lastError"));
            assertFalse("Expected non-empty lastError for invalid CA path", recordedErr.isBlank());
            assertTrue("Original worker thread must survive invalid CA path without dying", originalWorker.isAlive());
            assertEquals("Worker thread must still be running", 1, countThreadsNamed(SyslogTlsForwarder.WORKER_THREAD_NAME));

            // Reconfigure with valid collector CA cert and verify the surviving worker delivers new events
            directCfg.syslogTlsTrustedCaCertificatePath = liveCollector.caCertFile.toString();
            forwarder.reconfigure(directCfg);
            assertTrue("Original worker thread should continue handling reconfigured endpoint", originalWorker.isAlive());

            forwarder.forwardAuthFailure("basic", "operator", "192.0.2.55", 401, "Recovered after CA fix", "/api");
            String delivered = liveCollector.awaitMessage(5_000L);
            assertRfc5424Frame(delivered, 84, "oscar", "auth.failure.basic");
            assertTrue("Expected recovered failure message, got: " + delivered,
                    delivered.contains("Recovered after CA fix"));

            Map<String, Object> recoveredTelemetry = forwarder.telemetrySummary();
            assertTrue(((Number) recoveredTelemetry.get("sentCount")).longValue() >= 1L);
            assertEquals("", recoveredTelemetry.get("lastError"));
        } finally {
            forwarder.close();
            liveCollector.close();
        }
        assertEquals("Worker thread must exit cleanly on close()",
                0, countThreadsNamed(SyslogTlsForwarder.WORKER_THREAD_NAME));
    }

    @Test
    public void mapsWarningAuditOutcomeToSyslogWarningSeverity() {
        SyslogTlsForwarder.ConfigSnapshot cfg = new SyslogTlsForwarder.ConfigSnapshot(
                true, "siem.example.test", 6514, "", 10, "oscar-site1", true);

        OscarSettingsAuditLog.AuditRecord warningRec = new OscarSettingsAuditLog.AuditRecord();
        warningRec.id = "20261222T120000Z-aaaa1111";
        warningRec.ts = "2026-12-22T12:00:00Z";
        warningRec.actor = "admin";
        warningRec.authMode = "session";
        warningRec.clientIp = "192.0.2.10";
        warningRec.category = "lane";
        warningRec.action = "create";
        warningRec.targetType = "LaneConfig";
        warningRec.targetId = "lane-1";
        warningRec.targetName = "Lane 1";
        warningRec.outcome = "warning";
        warningRec.httpStatus = 201;
        warningRec.summary = "Created lane 'Lane 1' (warning: RPM: Connection refused)";

        String warningFrame = SyslogTlsForwarder.formatAuditRecord(cfg, warningRec);
        // Facility 10 * 8 + SEVERITY_WARNING (4) = 84
        assertRfc5424Frame(warningFrame, 84, "oscar-site1", "audit.lane.create");
        assertTrue("Expected outcome=\"warning\" in frame: " + warningFrame,
                warningFrame.contains("outcome=\"warning\""));

        OscarSettingsAuditLog.AuditRecord successRec = new OscarSettingsAuditLog.AuditRecord();
        successRec.id = "20261222T120001Z-bbbb2222";
        successRec.ts = "2026-12-22T12:00:01Z";
        successRec.actor = "admin";
        successRec.category = "lane";
        successRec.action = "create";
        successRec.outcome = "success";
        successRec.httpStatus = 201;
        successRec.summary = "Created lane 'Lane 2'";

        String successFrame = SyslogTlsForwarder.formatAuditRecord(cfg, successRec);
        // Facility 10 * 8 + SEVERITY_NOTICE (5) = 85
        assertRfc5424Frame(successFrame, 85, "oscar-site1", "audit.lane.create");

        OscarSettingsAuditLog.AuditRecord delayedFailureRec = new OscarSettingsAuditLog.AuditRecord();
        delayedFailureRec.id = "20261222T120005Z-cccc3333";
        delayedFailureRec.ts = "2026-12-22T12:00:05Z";
        delayedFailureRec.actor = "admin";
        delayedFailureRec.category = "lane";
        delayedFailureRec.action = "startup_failed";
        delayedFailureRec.outcome = "error";
        delayedFailureRec.httpStatus = 0;
        delayedFailureRec.summary = "Background startup failed for 'Lane 1': Connect timed out";

        String delayedFrame = SyslogTlsForwarder.formatAuditRecord(cfg, delayedFailureRec);
        assertRfc5424Frame(delayedFrame, 84, "oscar-site1", "audit.lane.startup_failed");
        assertTrue(delayedFrame.contains("httpStatus=\"0\""));
    }

    private static Thread findWorkerThread(String name) {
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (name.equals(t.getName()) && t.isAlive()) {
                return t;
            }
        }
        return null;
    }

    private static void assertRfc5424Frame(String msg, int expectedPri, String expectedApp, String expectedMsgId) {
        assertNotNull("Expected RFC 5424 syslog frame but timed out", msg);
        assertTrue("Expected <" + expectedPri + ">1 header, got: " + msg,
                msg.startsWith("<" + expectedPri + ">1 "));
        assertTrue("Expected APP-NAME '" + expectedApp + "', got: " + msg,
                msg.contains(" " + expectedApp + " "));
        assertTrue("Expected MSGID '" + expectedMsgId + "', got: " + msg,
                msg.contains(" " + expectedMsgId + " [oscar@32473 "));
    }

    private static int countThreadsNamed(String name) {
        int count = 0;
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (name.equals(t.getName()) && t.isAlive()) {
                count++;
            }
        }
        return count;
    }

    private LoopbackTlsCollector startLoopbackCollector() throws Exception {
        Instant now = Instant.now();
        KeyPair caKeys = TestX509CertUtil.generateEcKeyPair();
        KeyPair serverKeys = TestX509CertUtil.generateEcKeyPair();
        X509Certificate caCert = TestX509CertUtil.issueCert(
                "Test SIEM Root CA", null, caKeys.getPrivate(),
                "Test SIEM Root CA", null, caKeys.getPublic(),
                true, List.of(), List.of(),
                now.minusSeconds(3600), now.plusSeconds(365L * 86_400));
        X509Certificate serverCert = TestX509CertUtil.issueCert(
                "Test SIEM Root CA", null, caKeys.getPrivate(),
                "localhost", null, serverKeys.getPublic(),
                false, List.of("localhost"), List.of(new byte[]{127, 0, 0, 1}),
                now.minusSeconds(3600), now.plusSeconds(365L * 86_400));

        Path caFile = tempFolder.newFile("siem-ca-" + System.nanoTime() + ".crt").toPath();
        Files.writeString(caFile, TestX509CertUtil.toPem(caCert), StandardCharsets.US_ASCII);

        SSLContext serverCtx = TestX509CertUtil.serverSslContext(serverKeys.getPrivate(), serverCert, caCert);
        SSLServerSocket serverSocket = (SSLServerSocket) serverCtx.getServerSocketFactory()
                .createServerSocket(0, 16, InetAddress.getLoopbackAddress());
        serverSocket.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
        return new LoopbackTlsCollector(serverSocket, caFile);
    }

    private static final class LoopbackTlsCollector implements AutoCloseable {
        final SSLServerSocket serverSocket;
        final int port;
        final Path caCertFile;
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final Thread acceptThread;
        volatile boolean running = true;

        LoopbackTlsCollector(SSLServerSocket serverSocket, Path caCertFile) {
            this.serverSocket = serverSocket;
            this.port = serverSocket.getLocalPort();
            this.caCertFile = caCertFile;
            this.acceptThread = new Thread(this::acceptLoop, "test-siem-collector-accept");
            this.acceptThread.setDaemon(true);
            this.acceptThread.start();
        }

        private void acceptLoop() {
            while (running) {
                try {
                    SSLSocket client = (SSLSocket) serverSocket.accept();
                    Thread reader = new Thread(() -> readFrames(client), "test-siem-collector-conn");
                    reader.setDaemon(true);
                    reader.start();
                } catch (IOException e) {
                    if (!running) {
                        return;
                    }
                }
            }
        }

        private void readFrames(SSLSocket client) {
            try (client) {
                client.startHandshake();
                InputStream in = client.getInputStream();
                while (running) {
                    // RFC 5425 octet-counted framing: <ASCII digits> SP <bytes>
                    StringBuilder lenDigits = new StringBuilder(8);
                    int b;
                    while ((b = in.read()) != -1) {
                        if (b == ' ') {
                            break;
                        }
                        lenDigits.append((char) b);
                    }
                    if (b == -1 || lenDigits.isEmpty()) {
                        break;
                    }
                    int len = Integer.parseInt(lenDigits.toString());
                    byte[] frame = in.readNBytes(len);
                    if (frame.length < len) {
                        throw new EOFException("Truncated RFC 5425 frame");
                    }
                    messages.offer(new String(frame, StandardCharsets.UTF_8));
                }
            } catch (IOException ignored) {
            }
        }

        String awaitMessage(long timeoutMs) throws InterruptedException {
            return messages.poll(timeoutMs, TimeUnit.MILLISECONDS);
        }

        @Override
        public void close() {
            running = false;
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            acceptThread.interrupt();
        }
    }

    private static Cookie signIn(BasicSessionAuthenticator auth, String username, String password) throws Exception {
        ResponseCapture login = new ResponseCapture();
        auth.validateRequest(
                createRequest("POST", "/login", Map.of("username", username, "password", password),
                        null, Map.of("Host", "portal.example.test")),
                login.proxy(), true);
        assertEquals(302, login.status);
        String header = login.setCookies.get(0);
        int eq = header.indexOf('=');
        int semi = header.indexOf(';');
        return new Cookie(header.substring(0, eq),
                semi >= 0 ? header.substring(eq + 1, semi) : header.substring(eq + 1));
    }

    private static BasicSessionAuthenticator createAuthenticator(
            BasicSessionConfig config, Path storePath, InMemoryUserRegistry registry) {
        ISecurityManager sm = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUserRegistry" -> registry;
                    case "getUserInfo" -> registry.get(args[0]);
                    case "isAccessControlEnabled" -> true;
                    default -> null;
                });
        return new BasicSessionAuthenticator(
                config, null, sm, storePath, LoggerFactory.getLogger(SyslogTlsForwarderTest.class));
    }

    private static final class InMemoryUserRegistry extends ConcurrentSkipListMap<String, IUserInfo>
            implements IUserRegistry {
        void addAdmin(String username, String plainPassword) {
            UserConfig u = new UserConfig();
            u.userID = username;
            u.name = "Administrator";
            u.password = PasswordHasher.hashPassword(plainPassword);
            u.roles.add("admin");
            put(username, u);
        }

        @Override public void addAllowPermissions(String id, Collection<IPermissionPath> permissions) {}
        @Override public void addDenyPermissions(String id, Collection<IPermissionPath> permissions) {}
        @Override public void removeAllowPermissions(String id, Collection<IPermissionPath> permissions) {}
        @Override public void removeDenyPermissions(String id, Collection<IPermissionPath> permissions) {}
    }

    private static HttpServletRequest createJsonRequest(
            String method, String path, String jsonBody, Cookie[] cookies, String host) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Accept", "application/json");
        headers.put("Host", host);
        headers.put("Origin", "https://" + host);
        headers.put("Sec-Fetch-Site", "same-origin");
        return createRequestWithBody(method, path, Map.of(), cookies, headers,
                (jsonBody == null ? "" : jsonBody).getBytes(StandardCharsets.UTF_8));
    }

    private static HttpServletRequest createRequest(
            String method, String path, Map<String, String> params, Cookie[] cookies, Map<String, String> headers) {
        return createRequestWithBody(method, path, params, cookies, headers, new byte[0]);
    }

    private static HttpServletRequest createRequestWithBody(
            String method, String path, Map<String, String> params, Cookie[] cookies,
            Map<String, String> headers, byte[] bodyBytes) {
        Map<String, Object> attributes = new HashMap<>();
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "getAttribute" -> attributes.get(args[0]);
                    case "setAttribute" -> { attributes.put((String) args[0], args[1]); yield null; }
                    case "removeAttribute" -> { attributes.remove(args[0]); yield null; }
                    case "getMethod" -> method;
                    case "getContextPath" -> "";
                    case "getServletPath", "getRequestURI" -> path;
                    case "getScheme" -> "https";
                    case "getServerName" -> headers.getOrDefault("Host", "portal.example.test");
                    case "getServerPort" -> 443;
                    case "getRemoteAddr" -> "127.0.0.1";
                    case "getParameter" -> params.get(args[0]);
                    case "getCookies" -> cookies;
                    case "getHeader" -> {
                        String key = (String) args[0];
                        for (Map.Entry<String, String> e : headers.entrySet()) {
                            if (e.getKey().equalsIgnoreCase(key))
                                yield e.getValue();
                        }
                        yield null;
                    }
                    case "getInputStream" -> {
                        ByteArrayInputStream bais = new ByteArrayInputStream(bodyBytes);
                        yield new ServletInputStream() {
                            @Override public boolean isFinished() { return bais.available() == 0; }
                            @Override public boolean isReady() { return true; }
                            @Override public void setReadListener(ReadListener readListener) {}
                            @Override public int read() { return bais.read(); }
                        };
                    }
                    default -> null;
                });
    }

    private static final class ResponseCapture {
        int status = 200;
        String redirectLocation;
        final Map<String, String> headers = new HashMap<>();
        final List<String> setCookies = new ArrayList<>();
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
                    (p, m, args) -> switch (m.getName()) {
                        case "setStatus", "sendError" -> { status = (Integer) args[0]; yield null; }
                        case "sendRedirect" -> { status = 302; redirectLocation = (String) args[0]; yield null; }
                        case "setHeader" -> { headers.put((String) args[0], (String) args[1]); yield null; }
                        case "addHeader" -> {
                            if ("Set-Cookie".equalsIgnoreCase((String) args[0]))
                                setCookies.add((String) args[1]);
                            headers.put((String) args[0], (String) args[1]);
                            yield null;
                        }
                        case "getOutputStream" -> sos;
                        case "encodeRedirectURL" -> args[0];
                        default -> null;
                    });
        }

        String bodyUtf8() {
            return out.toString(StandardCharsets.UTF_8);
        }
    }
}
