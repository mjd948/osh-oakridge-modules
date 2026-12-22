/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package org.sensorhub.impl.security.session;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.eclipse.jetty.server.Authentication;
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
 * Pre-decomposition characterization tests locking down {@link BasicSessionAuthenticator}
 * cookie/session validation, bearer &amp; basic auth boundaries, WebAuthn/invite edge cases,
 * HTTP method enforcement, and same-origin CSRF guards before refactoring into collaborators.
 */
public class BasicSessionAuthenticatorCharacterizationTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void rejectsInvalidCookieNameSameSiteNoneWithoutSecureTimeoutsAndOpenRedirects() throws Exception {
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        ISecurityManager sm = mockSecurityManager(registry);

        // Invalid cookie names
        for (String badCookie : List.of("", "BAD COOKIE", "a;b", "a=b", "bad\r\nname")) {
            BasicSessionConfig cfg = new BasicSessionConfig();
            cfg.cookieName = badCookie;
            assertThrows("Expected invalid cookie name rejection for '" + badCookie + "'",
                    IllegalArgumentException.class,
                    () -> new BasicSessionAuthenticator(cfg, sm, LoggerFactory.getLogger(getClass())));
        }
        BasicSessionConfig nullCookie = new BasicSessionConfig();
        nullCookie.cookieName = null;
        assertThrows(IllegalArgumentException.class,
                () -> new BasicSessionAuthenticator(nullCookie, sm, LoggerFactory.getLogger(getClass())));

        // SameSite=None without secureCookie
        BasicSessionConfig insecureNone = new BasicSessionConfig();
        insecureNone.sameSite = "None";
        insecureNone.secureCookie = false;
        assertThrows(IllegalArgumentException.class,
                () -> new BasicSessionAuthenticator(insecureNone, sm, LoggerFactory.getLogger(getClass())));

        // Invalid SameSite value
        BasicSessionConfig badSameSite = new BasicSessionConfig();
        badSameSite.sameSite = "Bogus";
        assertThrows(IllegalArgumentException.class,
                () -> new BasicSessionAuthenticator(badSameSite, sm, LoggerFactory.getLogger(getClass())));

        // SameSite=none with secureCookie=true succeeds and normalizes casing
        BasicSessionConfig validNone = new BasicSessionConfig();
        validNone.sameSite = "none";
        validNone.secureCookie = true;
        BasicSessionAuthenticator validAuth = createAuthenticator(validNone, null, registry);
        ResponseCapture expiredResp = new ResponseCapture();
        validAuth.validateRequest(
                createRequest("GET", "/sensorhub/api/systems", Map.of(),
                        new Cookie[]{new Cookie("OSCAR_SESSION", "expired-tok")}, Map.of()),
                expiredResp.proxy(), true);
        assertFalse(expiredResp.setCookies.isEmpty());
        assertTrue(expiredResp.setCookies.get(0).contains("SameSite=None; Secure"));

        // Negative timeouts
        BasicSessionConfig negIdle = new BasicSessionConfig();
        negIdle.idleTimeoutSeconds = -1;
        assertThrows(IllegalArgumentException.class,
                () -> new BasicSessionAuthenticator(negIdle, sm, LoggerFactory.getLogger(getClass())));

        BasicSessionConfig negAbs = new BasicSessionConfig();
        negAbs.absoluteTimeoutSeconds = -5;
        assertThrows(IllegalArgumentException.class,
                () -> new BasicSessionAuthenticator(negAbs, sm, LoggerFactory.getLogger(getClass())));

        // Open-redirect defaultRedirectPath values rejected
        for (String badRedirect : List.of("", "https://evil.example", "//evil.example", "/\\evil.example", "/ok\r\nX: 1")) {
            BasicSessionConfig cfg = new BasicSessionConfig();
            cfg.defaultRedirectPath = badRedirect;
            assertThrows("Expected invalid defaultRedirectPath rejection for '" + badRedirect + "'",
                    IllegalArgumentException.class,
                    () -> new BasicSessionAuthenticator(cfg, sm, LoggerFactory.getLogger(getClass())));
        }

        // Open-redirect continue parameter on POST /login falls back safely to defaultRedirectPath
        registry.addAdmin("admin", "StrongAdminPassword!23");
        BasicSessionAuthenticator auth = createAuthenticator(new BasicSessionConfig(), null, registry);
        for (String unsafeContinue : List.of("//evil.example/a", "/\\evil.example", "https://evil.example", "/ok\nSet-Cookie: x=1")) {
            ResponseCapture loginResp = new ResponseCapture();
            auth.validateRequest(
                    createRequest("POST", "/login",
                            Map.of("username", "admin", "password", "StrongAdminPassword!23", "continue", unsafeContinue),
                            null, Map.of("Host", "portal.example.test")),
                    loginResp.proxy(), true);
            assertEquals(302, loginResp.status);
            assertEquals("Unsafe continue must fall back to /", "/", loginResp.redirectLocation);
        }
    }

    @Test
    public void clampsPersistentSessionCookieMaxAgeAndOmitsMaxAgeWhenNotPersistent() throws Exception {
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");

        // 1. Clamped down to absoluteTimeoutSeconds when absoluteTimeoutSeconds < persistentCookieMaxAgeSeconds
        BasicSessionConfig clampedCfg = new BasicSessionConfig();
        clampedCfg.allowKeepSignedIn = true;
        clampedCfg.persistentCookieMaxAgeSeconds = 86_400;
        clampedCfg.absoluteTimeoutSeconds = 120;
        BasicSessionAuthenticator clampedAuth = createAuthenticator(clampedCfg, null, registry);

        ResponseCapture r1 = new ResponseCapture();
        clampedAuth.validateRequest(
                createRequest("POST", "/login",
                        Map.of("username", "admin", "password", "StrongAdminPassword!23", "keepSignedIn", "true"),
                        null, Map.of("Host", "portal.example.test")),
                r1.proxy(), true);
        assertEquals(302, r1.status);
        assertTrue("Expected Max-Age=120, got " + r1.setCookies,
                r1.setCookies.get(0).contains("; Max-Age=120;"));

        // 2. Clamped up to floor of 60s when absoluteTimeoutSeconds is between 1 and 59
        BasicSessionConfig floorCfg = new BasicSessionConfig();
        floorCfg.allowKeepSignedIn = true;
        floorCfg.persistentCookieMaxAgeSeconds = 86_400;
        floorCfg.absoluteTimeoutSeconds = 15;
        BasicSessionAuthenticator floorAuth = createAuthenticator(floorCfg, null, registry);

        ResponseCapture r2 = new ResponseCapture();
        floorAuth.validateRequest(
                createRequest("POST", "/login",
                        Map.of("username", "admin", "password", "StrongAdminPassword!23", "keepSignedIn", "true"),
                        null, Map.of("Host", "portal.example.test")),
                r2.proxy(), true);
        assertEquals(302, r2.status);
        assertTrue("Expected Max-Age=60 floor, got " + r2.setCookies,
                r2.setCookies.get(0).contains("; Max-Age=60;"));

        // 3. Non-persistent login (keepSignedIn=false) omits Max-Age
        ResponseCapture r3 = new ResponseCapture();
        clampedAuth.validateRequest(
                createRequest("POST", "/login",
                        Map.of("username", "admin", "password", "StrongAdminPassword!23",
                                "keepSignedIn", "false", "keepSignedInPresent", "1"),
                        null, Map.of("Host", "portal.example.test")),
                r3.proxy(), true);
        assertEquals(302, r3.status);
        assertFalse("Session-only cookie must omit Max-Age: " + r3.setCookies.get(0),
                r3.setCookies.get(0).contains("Max-Age="));

        // 4. Non-positive persistentCookieMaxAgeSeconds defaults to 365 days (31536000s)
        BasicSessionConfig defaultMaxAgeCfg = new BasicSessionConfig();
        defaultMaxAgeCfg.allowKeepSignedIn = true;
        defaultMaxAgeCfg.persistentCookieMaxAgeSeconds = 0;
        defaultMaxAgeCfg.absoluteTimeoutSeconds = 0;
        BasicSessionAuthenticator defaultMaxAgeAuth = createAuthenticator(defaultMaxAgeCfg, null, registry);

        ResponseCapture r4 = new ResponseCapture();
        defaultMaxAgeAuth.validateRequest(
                createRequest("POST", "/login",
                        Map.of("username", "admin", "password", "StrongAdminPassword!23", "keepSignedIn", "true"),
                        null, Map.of("Host", "portal.example.test")),
                r4.proxy(), true);
        assertEquals(302, r4.status);
        assertTrue("Expected 365-day default Max-Age=31536000, got " + r4.setCookies,
                r4.setCookies.get(0).contains("; Max-Age=31536000;"));
    }

    @Test
    public void emitsCookieExpiryHeaderForInvalidOrExpiredSessionCookie() throws Exception {
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");

        BasicSessionConfig cfg = new BasicSessionConfig();
        cfg.cookieName = "CUSTOM_OSCAR_SID";
        cfg.sameSite = "Lax";
        cfg.secureCookie = false;
        BasicSessionAuthenticator auth = createAuthenticator(cfg, null, registry);

        ResponseCapture resp = new ResponseCapture();
        Authentication result = auth.validateRequest(
                createRequest("GET", "/sensorhub/api/systems", Map.of(),
                        new Cookie[]{new Cookie("CUSTOM_OSCAR_SID", "nonexistent-or-expired-token")},
                        Map.of("Host", "portal.example.test")),
                resp.proxy(), true);

        assertEquals(Authentication.SEND_CONTINUE, result);
        assertEquals(401, resp.status);
        assertEquals(1, resp.setCookies.size());
        assertEquals("CUSTOM_OSCAR_SID=; Max-Age=0; Path=/; HttpOnly; SameSite=Lax", resp.setCookies.get(0));
    }

    @Test
    public void distinguishesNonOscarBearerPassthroughFromRevokedOrExpiredOscarTokensAndEnforcesMobilePathTraversal()
            throws Exception {
        Path storePath = tempFolder.newFile("char-bearer.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");
        BasicSessionAuthenticator auth = createAuthenticator(new BasicSessionConfig(), storePath, registry);

        Cookie adminCookie = signIn(auth, "admin", "StrongAdminPassword!23");

        // 1. Non-OSCAR Bearer falls through to active session cookie
        ResponseCapture passthroughResp = new ResponseCapture();
        Authentication passthroughAuth = auth.validateRequest(
                createRequest("GET", "/sensorhub/api/systems", Map.of(), new Cookie[]{adminCookie},
                        Map.of("Host", "portal.example.test", "Authorization", "Bearer external.jwt.edge.token")),
                passthroughResp.proxy(), true);
        assertTrue(passthroughAuth instanceof Authentication.User);
        assertEquals("admin", ((Authentication.User) passthroughAuth).getUserIdentity().getUserPrincipal().getName());

        // Non-OSCAR Bearer without session cookie falls through to 401 WWW-Authenticate
        ResponseCapture passthroughAnonResp = new ResponseCapture();
        Authentication passthroughAnonAuth = auth.validateRequest(
                createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                        Map.of("Host", "portal.example.test", "Authorization", "Bearer external.jwt.edge.token")),
                passthroughAnonResp.proxy(), true);
        assertEquals(Authentication.SEND_CONTINUE, passthroughAnonAuth);
        assertEquals(401, passthroughAnonResp.status);
        assertEquals("Basic realm=\"OpenSensorHub\"", passthroughAnonResp.headers.get("WWW-Authenticate"));

        // 2. Expired or revoked oscar_fed_* fails closed 401 even when valid session cookie is present
        OscarIdentityStore.CreatedFederationToken fed = auth.getIdentityStore()
                .createFederationToken("HQ", "viewer", 30, "admin");
        fed.metadata().expiresAt = System.currentTimeMillis() - 5_000L;
        ResponseCapture expiredFedResp = new ResponseCapture();
        Authentication expiredFedAuth = auth.validateRequest(
                createRequest("GET", "/sensorhub/api/systems", Map.of(), new Cookie[]{adminCookie},
                        Map.of("Host", "portal.example.test", "Authorization", "Bearer " + fed.rawToken())),
                expiredFedResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, expiredFedAuth);
        assertEquals(401, expiredFedResp.status);

        // 3. Valid oscar_mob_* sets ATTR_MOBILE_TOKEN_LANE_KEY on authorized path, rejects traversal with 403
        OscarIdentityStore.CreatedMobileToken mob = auth.getIdentityStore()
                .createMobileToken("Field Phone", "MIKE-01", 30, "admin");

        HttpServletRequest validMobReq = createRequest("POST", "/sensorhub/buckets/mobile/MIKE-01/event/ev123",
                Map.of(), null, Map.of("Host", "portal.example.test", "Authorization", "Bearer " + mob.rawToken()));
        ResponseCapture validMobResp = new ResponseCapture();
        Authentication validMobAuth = auth.validateRequest(validMobReq, validMobResp.proxy(), true);
        assertTrue(validMobAuth instanceof Authentication.User);
        assertEquals("MIKE-01", validMobReq.getAttribute(BasicSessionAuthenticator.ATTR_MOBILE_TOKEN_LANE_KEY));

        for (String traversalPath : List.of(
                "/sensorhub/buckets/mobile/MIKE-01/../MIKE-02",
                "/sensorhub/buckets/mobile/MIKE-01/%2e%2e/MIKE-02",
                "/sensorhub/buckets/mobile/MIKE-01\\live",
                "/sensorhub/buckets/mobile/MIKE-01/event/a/b",
                "/sensorhub/buckets/mobile/MIKE-01/event/",
                "/sensorhub/buckets/mobile/MIKE-01/unknown")) {
            HttpServletRequest badMobReq = createRequest("GET", traversalPath, Map.of(), null,
                    Map.of("Host", "portal.example.test", "Authorization", "Bearer " + mob.rawToken()));
            ResponseCapture badMobResp = new ResponseCapture();
            Authentication badMobAuth = auth.validateRequest(badMobReq, badMobResp.proxy(), true);
            assertEquals("Expected SEND_FAILURE on " + traversalPath, Authentication.SEND_FAILURE, badMobAuth);
            assertEquals("Expected 403 on " + traversalPath, 403, badMobResp.status);
            assertNull("Must not set lane attribute on rejected path " + traversalPath,
                    badMobReq.getAttribute(BasicSessionAuthenticator.ATTR_MOBILE_TOKEN_LANE_KEY));
        }

        // Expired/revoked oscar_mob_* fails closed 401 even with valid session cookie
        mob.metadata().expiresAt = System.currentTimeMillis() - 5_000L;
        ResponseCapture expiredMobResp = new ResponseCapture();
        Authentication expiredMobAuth = auth.validateRequest(
                createRequest("GET", "/sensorhub/buckets/mobile/MIKE-01/live", Map.of(), new Cookie[]{adminCookie},
                        Map.of("Host", "portal.example.test", "Authorization", "Bearer " + mob.rawToken())),
                expiredMobResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, expiredMobAuth);
        assertEquals(401, expiredMobResp.status);

        auth.getIdentityStore().revokeMobileToken(mob.metadata().id);
        ResponseCapture revokedMobResp = new ResponseCapture();
        Authentication revokedMobAuth = auth.validateRequest(
                createRequest("GET", "/sensorhub/buckets/mobile/MIKE-01/live", Map.of(), new Cookie[]{adminCookie},
                        Map.of("Host", "portal.example.test", "Authorization", "Bearer " + mob.rawToken())),
                revokedMobResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, revokedMobAuth);
        assertEquals(401, revokedMobResp.status);
    }

    @Test
    public void rejectsOversizedAuthorizationHeadersAndMalformedBasicHeadersWith400() throws Exception {
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        BasicSessionAuthenticator auth = createAuthenticator(new BasicSessionConfig(), null, registry);

        String bigPayload = "A".repeat(16 * 1024 + 10);

        ResponseCapture bigBearerResp = new ResponseCapture();
        Authentication bigBearerAuth = auth.validateRequest(
                createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                        Map.of("Authorization", "Bearer " + bigPayload)),
                bigBearerResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, bigBearerAuth);
        assertEquals(400, bigBearerResp.status);

        ResponseCapture bigBasicResp = new ResponseCapture();
        Authentication bigBasicAuth = auth.validateRequest(
                createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                        Map.of("Authorization", "Basic " + bigPayload)),
                bigBasicResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, bigBasicAuth);
        assertEquals(400, bigBasicResp.status);

        // Malformed Base64 Basic auth -> 400
        ResponseCapture badB64Resp = new ResponseCapture();
        Authentication badB64Auth = auth.validateRequest(
                createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                        Map.of("Authorization", "Basic !!!not-base64!!!")),
                badB64Resp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, badB64Auth);
        assertEquals(400, badB64Resp.status);

        // Missing colon separator in Basic auth -> 400
        String noColon = Base64.getEncoder().encodeToString("justusername".getBytes(StandardCharsets.UTF_8));
        ResponseCapture noColonResp = new ResponseCapture();
        Authentication noColonAuth = auth.validateRequest(
                createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                        Map.of("Authorization", "Basic " + noColon)),
                noColonResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, noColonAuth);
        assertEquals(400, noColonResp.status);
    }

    @Test
    public void enforcesInviteNonceMismatchRawIpRpIdEnrollMethodGuardsCsrfAndUnknownCredential404() throws Exception {
        Path storePath = tempFolder.newFile("char-webauthn-csrf.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");
        BasicSessionAuthenticator auth = createAuthenticator(new BasicSessionConfig(), storePath, registry);

        Cookie adminCookie = signIn(auth, "admin", "StrongAdminPassword!23");

        // Create operator & issue enrollment invite
        auth.getIdentityStore().createUser("enroll.op", "Enroll Operator", "operator", List.of(), null, true);
        OscarIdentityStore.IssuedEnrollmentInvite invite = auth.getIdentityStore()
                .issueEnrollmentInvite("enroll.op", 24, "admin");

        // 1. Invite/nonce mismatch on /login/enroll/passkey/verify -> 400
        ResponseCapture enrollOptsResp = new ResponseCapture();
        auth.validateRequest(
                createJsonRequest("POST", "/login/enroll/passkey/options",
                        "{\"token\":\"" + invite.rawToken() + "\"}", null, "portal.example.test"),
                enrollOptsResp.proxy(), true);
        assertEquals(200, enrollOptsResp.status);
        String enrollChallenge = JsonParser.parseString(enrollOptsResp.bodyUtf8())
                .getAsJsonObject().get("challenge").getAsString();

        ResponseCapture mismatchResp = new ResponseCapture();
        auth.validateRequest(
                createJsonRequest("POST", "/login/enroll/passkey/verify",
                        "{\"challenge\":\"" + enrollChallenge + "\",\"token\":\"oscar_inv_wrong_token\"}",
                        null, "portal.example.test"),
                mismatchResp.proxy(), true);
        assertEquals(400, mismatchResp.status);

        // 2. Raw IP RP ID rejected with 400 across all WebAuthn options endpoints (IPv4 and IPv6)
        for (String rawIpHost : List.of("192.168.1.50", "[::1]:8443")) {
            ResponseCapture loginIpResp = new ResponseCapture();
            auth.validateRequest(
                    createJsonRequest("POST", "/login/webauthn/options", "{}", null, rawIpHost),
                    loginIpResp.proxy(), true);
            assertEquals("Expected 400 for /login/webauthn/options on " + rawIpHost, 400, loginIpResp.status);

            ResponseCapture enrollIpResp = new ResponseCapture();
            auth.validateRequest(
                    createJsonRequest("POST", "/login/enroll/passkey/options",
                            "{\"token\":\"" + invite.rawToken() + "\"}", null, rawIpHost),
                    enrollIpResp.proxy(), true);
            assertEquals("Expected 400 for /login/enroll/passkey/options on " + rawIpHost, 400, enrollIpResp.status);

            ResponseCapture accountIpResp = new ResponseCapture();
            auth.validateRequest(
                    createJsonRequest("POST", "/sensorhub/session/account/passkeys/options", "{}",
                            new Cookie[]{adminCookie}, rawIpHost),
                    accountIpResp.proxy(), true);
            assertEquals("Expected 400 for /account/passkeys/options on " + rawIpHost, 400, accountIpResp.status);
        }

        // 3. Enroll & WebAuthn HTTP method enforcement -> 405 Method Not Allowed
        for (String[] methodAndPath : List.of(
                new String[]{"POST", "/login/enroll"},
                new String[]{"GET", "/login/enroll/password"},
                new String[]{"GET", "/login/enroll/passkey/options"},
                new String[]{"GET", "/login/enroll/passkey/verify"},
                new String[]{"GET", "/login/webauthn/options"},
                new String[]{"GET", "/login/webauthn/verify"},
                new String[]{"DELETE", "/login"},
                new String[]{"POST", "/login.js"})) {
            ResponseCapture methodResp = new ResponseCapture();
            auth.validateRequest(
                    createRequest(methodAndPath[0], methodAndPath[1], Map.of(), null,
                            Map.of("Host", "portal.example.test")),
                    methodResp.proxy(), true);
            assertEquals("Expected 405 for " + methodAndPath[0] + " " + methodAndPath[1], 405, methodResp.status);
        }

        ResponseCapture postSessionResp = new ResponseCapture();
        auth.validateRequest(
                createRequest("POST", "/sensorhub/session", Map.of(), new Cookie[]{adminCookie},
                        Map.of("Host", "portal.example.test")),
                postSessionResp.proxy(), true);
        assertEquals(405, postSessionResp.status);

        // 4. Missing Origin/Referer/Sec-Fetch-Site/X-Requested-With CSRF rejection (403)
        ResponseCapture missingOriginPwForm = new ResponseCapture();
        auth.validateRequest(
                createRequest("POST", "/login/password-change",
                        Map.of("currentPassword", "StrongAdminPassword!23",
                                "newPassword", "NewAdminPassword!2026",
                                "confirmPassword", "NewAdminPassword!2026"),
                        new Cookie[]{adminCookie},
                        Map.of("Host", "portal.example.test")),
                missingOriginPwForm.proxy(), true);
        assertEquals(403, missingOriginPwForm.status);

        ResponseCapture missingOriginPwJson = new ResponseCapture();
        auth.validateRequest(
                createRequestWithBody("POST", "/sensorhub/session/account/password", Map.of(),
                        new Cookie[]{adminCookie},
                        Map.of("Host", "portal.example.test", "Content-Type", "application/json"),
                        "{\"currentPassword\":\"StrongAdminPassword!23\",\"newPassword\":\"NewAdminPassword!2026\"}"
                                .getBytes(StandardCharsets.UTF_8)),
                missingOriginPwJson.proxy(), true);
        assertEquals(403, missingOriginPwJson.status);

        ResponseCapture badRefererJson = new ResponseCapture();
        auth.validateRequest(
                createRequestWithBody("POST", "/sensorhub/session/account/password", Map.of(),
                        new Cookie[]{adminCookie},
                        Map.of("Host", "portal.example.test",
                                "Content-Type", "application/json",
                                "Referer", "https://evil.example.net/attack"),
                        "{\"currentPassword\":\"StrongAdminPassword!23\",\"newPassword\":\"NewAdminPassword!2026\"}"
                                .getBytes(StandardCharsets.UTF_8)),
                badRefererJson.proxy(), true);
        assertEquals(403, badRefererJson.status);

        ResponseCapture wrongContentType = new ResponseCapture();
        auth.validateRequest(
                createRequestWithBody("POST", "/login/webauthn/options", Map.of(), null,
                        Map.of("Host", "portal.example.test",
                                "Content-Type", "text/plain",
                                "Origin", "https://portal.example.test"),
                        "{}".getBytes(StandardCharsets.UTF_8)),
                wrongContentType.proxy(), true);
        assertEquals(415, wrongContentType.status);

        // 5. WebAuthn login unknownCredential returns HTTP 404 with {"unknownCredential":true}
        ResponseCapture optsResp = new ResponseCapture();
        auth.validateRequest(
                createJsonRequest("POST", "/login/webauthn/options", "{}", null, "portal.example.test"),
                optsResp.proxy(), true);
        assertEquals(200, optsResp.status);
        String loginChallenge = JsonParser.parseString(optsResp.bodyUtf8())
                .getAsJsonObject().get("challenge").getAsString();

        String unknownVerifyBody = "{\"challenge\":\"" + loginChallenge + "\","
                + "\"credential\":{\"id\":\"nonexistent-cred-id-123\",\"type\":\"public-key\","
                + "\"response\":{\"clientDataJSON\":\"e30\",\"authenticatorData\":\"AAAA\",\"signature\":\"AAAA\"}}}";
        ResponseCapture unknownResp = new ResponseCapture();
        auth.validateRequest(
                createJsonRequest("POST", "/login/webauthn/verify", unknownVerifyBody, null, "portal.example.test"),
                unknownResp.proxy(), true);
        assertEquals(404, unknownResp.status);
        JsonObject unknownJson = JsonParser.parseString(unknownResp.bodyUtf8()).getAsJsonObject();
        assertTrue(unknownJson.get("unknownCredential").getAsBoolean());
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
        return new Cookie(header.substring(0, eq), semi >= 0 ? header.substring(eq + 1, semi) : header.substring(eq + 1));
    }

    private static BasicSessionAuthenticator createAuthenticator(
            BasicSessionConfig config, Path storePath, InMemoryUserRegistry registry) {
        return new BasicSessionAuthenticator(
                config, null, mockSecurityManager(registry), storePath,
                LoggerFactory.getLogger(BasicSessionAuthenticatorCharacterizationTest.class));
    }

    private static ISecurityManager mockSecurityManager(InMemoryUserRegistry registry) {
        return (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUserRegistry" -> registry;
                    case "getUserInfo" -> registry.get(args[0]);
                    case "isAccessControlEnabled" -> true;
                    default -> null;
                });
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
