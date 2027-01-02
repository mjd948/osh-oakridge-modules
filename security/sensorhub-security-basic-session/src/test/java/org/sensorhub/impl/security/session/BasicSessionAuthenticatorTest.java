package org.sensorhub.impl.security.session;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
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


public class BasicSessionAuthenticatorTest
{
    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void rendersDefaultEnglishLoginWithAutofillPasskeysAndStrictCsp() throws Exception
    {
        BasicSessionAuthenticator auth = createAuthenticator(null, new InMemoryUserRegistry());
        ResponseCapture resp = new ResponseCapture();
        HttpServletRequest req = createRequest("GET", "/login", Map.of(), null, Map.of("Accept", "text/html"));

        Authentication result = auth.validateRequest(req, resp.proxy(), true);

        assertEquals(Authentication.SEND_CONTINUE, result);
        assertEquals(200, resp.status);
        assertEquals(
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'self'; connect-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
            resp.headers.get("Content-Security-Policy"));

        String html = resp.bodyUtf8();
        assertTrue(html.contains("<html lang=\"en\" dir=\"ltr\">"));
        assertTrue(html.contains("<title>OSCAR sign in</title>"));
        assertTrue(html.contains("Sign in to continue.</p>"));
        assertTrue(html.contains("<label for=\"username\">Username</label>"));
        assertTrue(html.contains("id=\"username\""));
        assertTrue(html.contains("autocomplete=\"username webauthn\""));
        assertTrue(html.contains("spellcheck=\"false\""));
        assertTrue(html.contains("<label for=\"current-password\">Password</label>"));
        assertTrue(html.contains("id=\"current-password\""));
        assertTrue(html.contains("autocomplete=\"current-password\""));
        assertTrue(html.contains("id=\"toggle-password\""));
        assertTrue(html.contains("id=\"keep-signed-in\""));
        assertTrue(html.contains("id=\"passkey-signin-btn\""));
        assertTrue(html.contains("<button type=\"submit\">Sign in</button>"));
    }


    @Test
    public void explicitLangQuerySetsCookieAndRendersGreekLoginPreservingContinue() throws Exception
    {
        BasicSessionAuthenticator auth = createAuthenticator(null, new InMemoryUserRegistry());
        ResponseCapture resp = new ResponseCapture();
        HttpServletRequest req = createRequest(
            "GET",
            "/login",
            Map.of("lang", "el", "continue", "/sensorhub/admin"),
            null,
            Map.of("Accept", "text/html"));

        auth.validateRequest(req, resp.proxy(), true);

        assertEquals(200, resp.status);
        String setCookie = resp.setCookies.isEmpty() ? null : resp.setCookies.get(0);
        assertNotNull("Expected osh-language Set-Cookie header", setCookie);
        assertTrue(setCookie.startsWith("osh-language=el; Path=/;"));
        assertTrue(setCookie.contains("Secure"));

        String html = resp.bodyUtf8();
        assertTrue(html.contains("<html lang=\"el\" dir=\"ltr\">"));
        assertTrue(html.contains("<title>Σύνδεση OSCAR</title>"));
        assertTrue(html.contains("Όνομα χρήστη"));
        assertTrue(html.contains("Κωδικός πρόσβασης"));
        assertTrue(html.contains("<button type=\"submit\">Σύνδεση</button>"));
        assertTrue(html.contains("href=\"/login?lang=es&amp;continue=%2Fsensorhub%2Fadmin\""));
    }


    @Test
    public void resolvesCookieAndAcceptLanguageAndRendersLocalizedError() throws Exception
    {
        BasicSessionAuthenticator auth = createAuthenticator(null, new InMemoryUserRegistry());

        ResponseCapture esResp = new ResponseCapture();
        HttpServletRequest esReq = createRequest(
            "GET",
            "/login",
            Map.of(),
            new Cookie[] {new Cookie("osh-language", "es")},
            Map.of("Accept", "text/html", "Accept-Language", "en-US,en;q=0.9"));
        auth.validateRequest(esReq, esResp.proxy(), true);
        assertTrue(esResp.bodyUtf8().contains("<html lang=\"es\" dir=\"ltr\">"));
        assertTrue(esResp.bodyUtf8().contains("<title>Iniciar sesión en OSCAR</title>"));

        ResponseCapture frResp = new ResponseCapture();
        HttpServletRequest frReq = createRequest(
            "POST",
            "/login",
            Map.of("username", "operator"),
            null,
            Map.of("Accept", "text/html", "Accept-Language", "de-DE,fr-FR;q=0.9,en;q=0.8"));
        auth.validateRequest(frReq, frResp.proxy(), true);
        assertEquals(401, frResp.status);
        assertTrue(frResp.bodyUtf8().contains("<html lang=\"fr\" dir=\"ltr\">"));
        assertTrue(frResp.bodyUtf8().contains("Nom d’utilisateur ou mot de passe incorrect."));
    }


    @Test
    public void supportsAllElevenLanguagesWithRtlDirectionForArabicAndUrdu() throws Exception
    {
        BasicSessionAuthenticator auth = createAuthenticator(null, new InMemoryUserRegistry());

        Map<String, String> expectedTitles = Map.ofEntries(
            Map.entry("en", "OSCAR sign in"),
            Map.entry("es", "Iniciar sesión en OSCAR"),
            Map.entry("fr", "Connexion OSCAR"),
            Map.entry("el", "Σύνδεση OSCAR"),
            Map.entry("zh", "登录 OSCAR"),
            Map.entry("hi", "OSCAR साइन इन"),
            Map.entry("ar", "تسجيل الدخول إلى OSCAR"),
            Map.entry("bn", "OSCAR সাইন ইন"),
            Map.entry("pt", "Entrar no OSCAR"),
            Map.entry("ru", "Вход в OSCAR"),
            Map.entry("ur", "OSCAR سائن ان"));

        for (Map.Entry<String, String> entry : expectedTitles.entrySet()) {
            String lang = entry.getKey();
            String expectedDir = ("ar".equals(lang) || "ur".equals(lang)) ? "rtl" : "ltr";

            ResponseCapture resp = new ResponseCapture();
            HttpServletRequest req = createRequest(
                "GET",
                "/login",
                Map.of("lang", lang, "continue", "/sensorhub/admin"),
                null,
                Map.of("Accept", "text/html"));
            auth.validateRequest(req, resp.proxy(), true);

            assertEquals("Expected 200 for lang=" + lang, 200, resp.status);
            String setCookie = resp.setCookies.isEmpty() ? null : resp.setCookies.get(0);
            assertNotNull("Expected osh-language cookie for lang=" + lang, setCookie);
            assertTrue("Expected osh-language=" + lang + " cookie, got " + setCookie,
                setCookie.startsWith("osh-language=" + lang + "; Path=/;"));

            String html = resp.bodyUtf8();
            assertTrue("Missing <html lang=\"" + lang + "\" dir=\"" + expectedDir + "\">",
                html.contains("<html lang=\"" + lang + "\" dir=\"" + expectedDir + "\">"));
            assertTrue("Missing localized title for lang=" + lang,
                html.contains("<title>" + entry.getValue() + "</title>"));

            // All 11 language links should be rendered in the selector
            for (String targetLang : expectedTitles.keySet()) {
                assertTrue("Missing nav link for " + targetLang + " on page lang=" + lang,
                    html.contains("href=\"/login?lang=" + targetLang + "&amp;continue=%2Fsensorhub%2Fadmin\""));
            }
        }

        // Verify regional Accept-Language tags normalize cleanly to all new languages
        assertEquals("zh", BasicSessionAuthenticator.normalizeSupportedLanguage("zh-CN"));
        assertEquals("zh", BasicSessionAuthenticator.normalizeSupportedLanguage("zh-Hans"));
        assertEquals("hi", BasicSessionAuthenticator.normalizeSupportedLanguage("hi-IN"));
        assertEquals("ar", BasicSessionAuthenticator.normalizeSupportedLanguage("ar-SA"));
        assertEquals("bn", BasicSessionAuthenticator.normalizeSupportedLanguage("bn-BD"));
        assertEquals("pt", BasicSessionAuthenticator.normalizeSupportedLanguage("pt-BR"));
        assertEquals("ru", BasicSessionAuthenticator.normalizeSupportedLanguage("ru-RU"));
        assertEquals("ur", BasicSessionAuthenticator.normalizeSupportedLanguage("ur-PK"));
        assertTrue(BasicSessionAuthenticator.isRtlLanguage("ar"));
        assertTrue(BasicSessionAuthenticator.isRtlLanguage("ur"));
        assertFalse(BasicSessionAuthenticator.isRtlLanguage("en"));
        assertFalse(BasicSessionAuthenticator.isRtlLanguage("zh"));

        // Verify enrollment page emits dir="rtl" for Arabic and Urdu
        ResponseCapture arEnroll = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET", "/login/enroll", Map.of("lang", "ar"), null,
            Map.of("Accept", "text/html")), arEnroll.proxy(), true);
        assertEquals(410, arEnroll.status);
        assertTrue(arEnroll.bodyUtf8().contains("<html lang=\"ar\" dir=\"rtl\">"));
        assertTrue(arEnroll.bodyUtf8().contains("تفعيل حساب OSCAR"));

        ResponseCapture urEnroll = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET", "/login/enroll", Map.of("lang", "ur"), null,
            Map.of("Accept", "text/html")), urEnroll.proxy(), true);
        assertEquals(410, urEnroll.status);
        assertTrue(urEnroll.bodyUtf8().contains("<html lang=\"ur\" dir=\"rtl\">"));
        assertTrue(urEnroll.bodyUtf8().contains("اپنا OSCAR اکاؤنٹ فعال کریں"));
    }


    @Test
    public void persistentZeroTimeoutSessionSurvivesRestartUntilExplicitLogout() throws Exception
    {
        Path storePath = tempFolder.newFile("oscar-identity.json").toPath();
        Files.deleteIfExists(storePath);

        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");

        BasicSessionConfig cfg = new BasicSessionConfig();
        cfg.idleTimeoutSeconds = 0;
        cfg.absoluteTimeoutSeconds = 0;
        cfg.persistSessions = true;
        cfg.allowKeepSignedIn = true;

        BasicSessionAuthenticator auth1 = createAuthenticator(cfg, storePath, registry);

        // Form login with Keep Me Signed In
        ResponseCapture loginResp = new ResponseCapture();
        HttpServletRequest loginReq = createRequest(
            "POST",
            "/login",
            Map.of("username", "admin", "password", "StrongAdminPassword!23", "keepSignedIn", "true"),
            null,
            Map.of("Accept", "text/html"));
        auth1.validateRequest(loginReq, loginResp.proxy(), true);
        assertEquals("/", loginResp.redirectLocation);
        String cookieHeader = loginResp.setCookies.get(0);
        assertTrue("Expected persistent Max-Age cookie", cookieHeader.contains("Max-Age=31536000"));
        String sessionToken = extractCookieValue(cookieHeader, "OSCAR_SESSION");
        assertNotNull(sessionToken);

        // Ensure raw session token is NEVER written to disk — only its SHA-256 digest
        String onDiskJson = Files.readString(storePath, StandardCharsets.UTF_8);
        assertFalse("Raw session token must never appear on disk", onDiskJson.contains(sessionToken));
        assertTrue(onDiskJson.contains(PasswordHasher.sha256Hex(sessionToken)));

        auth1.close();

        // Simulate OSCAR container restart / upgrade with a brand new authenticator instance
        BasicSessionAuthenticator auth2 = createAuthenticator(cfg, storePath, registry);
        ResponseCapture sessResp = new ResponseCapture();
        HttpServletRequest sessReq = createRequest(
            "GET",
            "/sensorhub/session",
            Map.of(),
            new Cookie[] {new Cookie("OSCAR_SESSION", sessionToken)},
            Map.of("Host", "portal.example.test"));
        auth2.validateRequest(sessReq, sessResp.proxy(), true);
        assertEquals(200, sessResp.status);
        JsonObject sessJson = JsonParser.parseString(sessResp.bodyUtf8()).getAsJsonObject();
        assertEquals("admin", sessJson.get("username").getAsString());
        assertTrue(sessJson.get("isAdmin").getAsBoolean());
        assertTrue(sessJson.get("keepSignedIn").getAsBoolean());

        // Explicit logout immediately invalidates the persisted session
        ResponseCapture logoutResp = new ResponseCapture();
        HttpServletRequest logoutReq = createRequest(
            "POST",
            "/logout",
            Map.of(),
            new Cookie[] {new Cookie("OSCAR_SESSION", sessionToken)},
            Map.of());
        auth2.validateRequest(logoutReq, logoutResp.proxy(), true);
        assertEquals(204, logoutResp.status);

        ResponseCapture afterLogoutResp = new ResponseCapture();
        HttpServletRequest afterLogoutReq = createRequest(
            "GET",
            "/sensorhub/session",
            Map.of(),
            new Cookie[] {new Cookie("OSCAR_SESSION", sessionToken)},
            Map.of("Host", "portal.example.test"));
        auth2.validateRequest(afterLogoutReq, afterLogoutResp.proxy(), true);
        assertEquals(401, afterLogoutResp.status);
    }


    @Test
    public void registersAndAuthenticatesPasskeyAndSignals404WhenDeleted() throws Exception
    {
        Path storePath = tempFolder.newFile("oscar-passkeys.json").toPath();
        Files.deleteIfExists(storePath);

        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");

        BasicSessionConfig cfg = new BasicSessionConfig();
        BasicSessionAuthenticator auth = createAuthenticator(cfg, storePath, registry);

        // Sign in with password first
        ResponseCapture loginResp = new ResponseCapture();
        auth.validateRequest(createRequest(
            "POST", "/login",
            Map.of("username", "admin", "password", "StrongAdminPassword!23"),
            null, Map.of("Host", "portal.example.test")), loginResp.proxy(), true);
        Cookie sessionCookie = new Cookie("OSCAR_SESSION",
            extractCookieValue(loginResp.setCookies.get(0), "OSCAR_SESSION"));

        // 1. Request passkey registration options
        ResponseCapture regOptsResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/sensorhub/session/account/passkeys/options", "{}",
            new Cookie[] {sessionCookie}, "portal.example.test"), regOptsResp.proxy(), true);
        assertEquals(200, regOptsResp.status);
        JsonObject regOpts = JsonParser.parseString(regOptsResp.bodyUtf8()).getAsJsonObject();
        String regChallenge = regOpts.get("challenge").getAsString();
        assertEquals("portal.example.test", regOpts.getAsJsonObject("rp").get("id").getAsString());
        assertTrue(PasswordHasher.isValidUnpaddedBase64Url(
            regOpts.getAsJsonObject("user").get("id").getAsString()));

        // 2. Build real ES256 attestation & verify registration
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();
        byte[] credIdBytes = "admin-yubikey-001".getBytes(StandardCharsets.UTF_8);
        String credId = PasswordHasher.encodeBase64Url(credIdBytes);
        byte[] coseKey = WebAuthnCodecTest.buildEc2CosePublicKey((ECPublicKey) kp.getPublic());
        byte[] regAuthData = WebAuthnCodecTest.buildAuthData(
            "portal.example.test", (byte) 0x45, 1L, new byte[16], credIdBytes, coseKey);
        byte[] attObj = WebAuthnCodecTest.buildAttestationObject(regAuthData);
        String regClientJson = "{\"type\":\"webauthn.create\",\"challenge\":\"" + regChallenge
            + "\",\"origin\":\"https://portal.example.test\"}";

        String regBody = "{\"challenge\":\"" + regChallenge + "\",\"name\":\"Shift Supervisor Key\","
            + "\"credential\":{\"id\":\"" + credId + "\",\"type\":\"public-key\",\"response\":{"
            + "\"clientDataJSON\":\"" + PasswordHasher.encodeBase64Url(regClientJson.getBytes(StandardCharsets.UTF_8)) + "\","
            + "\"attestationObject\":\"" + PasswordHasher.encodeBase64Url(attObj) + "\","
            + "\"transports\":[\"usb\",\"nfc\"]}}}";

        ResponseCapture regVerifyResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/sensorhub/session/account/passkeys/verify", regBody,
            new Cookie[] {sessionCookie}, "portal.example.test"), regVerifyResp.proxy(), true);
        assertEquals(200, regVerifyResp.status);
        JsonObject pkList = JsonParser.parseString(regVerifyResp.bodyUtf8()).getAsJsonObject();
        assertEquals(1, pkList.getAsJsonArray("passkeys").size());
        assertEquals("Shift Supervisor Key",
            pkList.getAsJsonArray("passkeys").get(0).getAsJsonObject().get("name").getAsString());

        // 3. Unauthenticated Passkey Sign-In
        ResponseCapture authOptsResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/login/webauthn/options", "{\"continue\":\"/event-log\",\"keepSignedIn\":true}",
            null, "portal.example.test"), authOptsResp.proxy(), true);
        assertEquals(200, authOptsResp.status);
        String authChallenge = JsonParser.parseString(authOptsResp.bodyUtf8())
            .getAsJsonObject().get("challenge").getAsString();

        byte[] authClientBytes = ("{\"type\":\"webauthn.get\",\"challenge\":\"" + authChallenge
            + "\",\"origin\":\"https://portal.example.test\"}").getBytes(StandardCharsets.UTF_8);
        byte[] authData = WebAuthnCodecTest.buildAuthData("portal.example.test", (byte) 0x05, 2L, null, null, null);
        byte[] clientHash = PasswordHasher.sha256(authClientBytes);
        byte[] signed = new byte[authData.length + clientHash.length];
        System.arraycopy(authData, 0, signed, 0, authData.length);
        System.arraycopy(clientHash, 0, signed, authData.length, clientHash.length);
        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(kp.getPrivate());
        sig.update(signed);
        byte[] sigBytes = sig.sign();

        String loginVerifyBody = "{\"challenge\":\"" + authChallenge + "\",\"continue\":\"/event-log\","
            + "\"keepSignedIn\":true,\"credential\":{\"id\":\"" + credId + "\",\"type\":\"public-key\","
            + "\"response\":{\"clientDataJSON\":\"" + PasswordHasher.encodeBase64Url(authClientBytes) + "\","
            + "\"authenticatorData\":\"" + PasswordHasher.encodeBase64Url(authData) + "\","
            + "\"signature\":\"" + PasswordHasher.encodeBase64Url(sigBytes) + "\"}}}";

        ResponseCapture loginVerifyResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/login/webauthn/verify", loginVerifyBody, null, "portal.example.test"),
            loginVerifyResp.proxy(), true);
        assertEquals(200, loginVerifyResp.status);
        JsonObject loginVerifyJson = JsonParser.parseString(loginVerifyResp.bodyUtf8()).getAsJsonObject();
        assertEquals("admin", loginVerifyJson.get("username").getAsString());
        assertEquals("/event-log", loginVerifyJson.get("redirectUrl").getAsString());
        assertFalse(loginVerifyResp.setCookies.isEmpty());

        // 4. Delete the passkey, then confirm login returns HTTP 404 unknownCredential
        ResponseCapture delResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "DELETE", "/sensorhub/session/account/passkeys/" + credId, "",
            new Cookie[] {sessionCookie}, "portal.example.test"), delResp.proxy(), true);
        assertEquals(200, delResp.status);

        ResponseCapture authOpts2 = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/login/webauthn/options", "{}", null, "portal.example.test"),
            authOpts2.proxy(), true);
        String challenge2 = JsonParser.parseString(authOpts2.bodyUtf8())
            .getAsJsonObject().get("challenge").getAsString();
        String deletedVerifyBody = loginVerifyBody.replace(authChallenge, challenge2);

        ResponseCapture deletedResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/login/webauthn/verify", deletedVerifyBody, null, "portal.example.test"),
            deletedResp.proxy(), true);
        assertEquals(404, deletedResp.status);
        assertTrue(deletedResp.bodyUtf8().contains("\"unknownCredential\":true"));
    }


    @Test
    public void enforcesAdminUserLifecycleScopedViewsMustChangePasswordAndFederationTokens() throws Exception
    {
        Path storePath = tempFolder.newFile("oscar-admin-users.json").toPath();
        Files.deleteIfExists(storePath);

        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");

        BasicSessionConfig cfg = new BasicSessionConfig();
        BasicSessionAuthenticator auth = createAuthenticator(cfg, storePath, registry);

        // Sign in as admin
        ResponseCapture adminLogin = new ResponseCapture();
        auth.validateRequest(createRequest(
            "POST", "/login",
            Map.of("username", "admin", "password", "StrongAdminPassword!23"),
            null, Map.of("Host", "portal.example.test")), adminLogin.proxy(), true);
        Cookie adminCookie = new Cookie("OSCAR_SESSION",
            extractCookieValue(adminLogin.setCookies.get(0), "OSCAR_SESSION"));

        // Cannot delete or demote the sole active admin
        ResponseCapture selfDelete = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "DELETE", "/sensorhub/session/admin/users/admin", "",
            new Cookie[] {adminCookie}, "portal.example.test"), selfDelete.proxy(), true);
        assertEquals(400, selfDelete.status);

        // Create a gate-scoped Operator with auto-generated temporary password
        ResponseCapture createOpResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/sensorhub/session/admin/users",
            "{\"username\":\"gate_op\",\"displayName\":\"East Gate Operator\",\"role\":\"operator\",\"allowedViews\":[\"east-gate\"]}",
            new Cookie[] {adminCookie}, "portal.example.test"), createOpResp.proxy(), true);
        assertEquals(201, createOpResp.status);
        JsonObject createdPayload = JsonParser.parseString(createOpResp.bodyUtf8()).getAsJsonObject();
        String tempPassword = createdPayload.get("temporaryPassword").getAsString();
        assertEquals(19, tempPassword.length());

        // Sign in as gate_op -> redirected to /login/password-change because mustChangePassword=true
        ResponseCapture opLogin = new ResponseCapture();
        auth.validateRequest(createRequest(
            "POST", "/login",
            Map.of("username", "gate_op", "password", tempPassword),
            null, Map.of("Host", "portal.example.test")), opLogin.proxy(), true);
        assertTrue(opLogin.redirectLocation.startsWith("/login/password-change"));
        Cookie opCookie = new Cookie("OSCAR_SESSION",
            extractCookieValue(opLogin.setCookies.get(0), "OSCAR_SESSION"));

        // Complete forced password change (same-origin browser POST)
        ResponseCapture pwChange = new ResponseCapture();
        auth.validateRequest(createRequest(
            "POST", "/login/password-change",
            Map.of("newPassword", "OperatorPermanent!99", "confirmPassword", "OperatorPermanent!99", "continue", "/"),
            new Cookie[] {opCookie},
            Map.of("Host", "portal.example.test", "Origin", "https://portal.example.test")), pwChange.proxy(), true);
        assertEquals("/", pwChange.redirectLocation);

        // Operator cannot access /admin/overview (403 Forbidden)
        ResponseCapture opForbidden = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "GET", "/sensorhub/session/admin/overview", "",
            new Cookie[] {opCookie}, "portal.example.test"), opForbidden.proxy(), true);
        assertEquals(403, opForbidden.status);

        // Operator /session reflects role=operator, canAdjudicate=true, allowedViews=["east-gate"]
        ResponseCapture opSess = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET", "/sensorhub/session", Map.of(),
            new Cookie[] {opCookie}, Map.of("Host", "portal.example.test")), opSess.proxy(), true);
        JsonObject opSessJson = JsonParser.parseString(opSess.bodyUtf8()).getAsJsonObject();
        assertEquals("operator", opSessJson.get("primaryRole").getAsString());
        assertFalse(opSessJson.get("isAdmin").getAsBoolean());
        assertTrue(opSessJson.get("canAdjudicate").getAsBoolean());
        assertEquals("east-gate", opSessJson.getAsJsonArray("allowedViews").get(0).getAsString());

        // Mint a read-only Federation Token as Admin, authenticate with Bearer, then revoke
        ResponseCapture fedCreate = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/sensorhub/session/admin/federation-tokens",
            "{\"label\":\"HQ National View\",\"role\":\"viewer\",\"expiresInDays\":90}",
            new Cookie[] {adminCookie}, "portal.example.test"), fedCreate.proxy(), true);
        assertEquals(201, fedCreate.status);
        JsonObject fedJson = JsonParser.parseString(fedCreate.bodyUtf8()).getAsJsonObject();
        String rawBearer = fedJson.get("token").getAsString();
        String tokenId = fedJson.getAsJsonObject("record").get("id").getAsString();
        assertTrue(rawBearer.startsWith("oscar_fed_"));

        ResponseCapture bearerResp = new ResponseCapture();
        Authentication bearerAuth = auth.validateRequest(createRequest(
            "GET", "/sensorhub/api/systems", Map.of(), new Cookie[] {adminCookie},
            Map.of("Authorization", "Bearer " + rawBearer)), bearerResp.proxy(), true);
        assertTrue(bearerAuth instanceof Authentication.User);
        assertEquals("svc-fed-" + tokenId, ((Authentication.User) bearerAuth).getUserIdentity().getUserPrincipal().getName());
        assertTrue("Stateless Bearer auth must not overwrite browser OSCAR_SESSION cookies", bearerResp.setCookies.isEmpty());

        // Revoke token -> immediate 401 even if an ambient session cookie is present
        ResponseCapture revokeResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "DELETE", "/sensorhub/session/admin/federation-tokens/" + tokenId, "",
            new Cookie[] {adminCookie}, "portal.example.test"), revokeResp.proxy(), true);
        assertEquals(200, revokeResp.status);

        ResponseCapture revokedBearerResp = new ResponseCapture();
        Authentication afterRevoke = auth.validateRequest(createRequest(
            "GET", "/sensorhub/api/systems", Map.of(), new Cookie[] {adminCookie},
            Map.of("Authorization", "Bearer " + rawBearer)), revokedBearerResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, afterRevoke);
        assertEquals(401, revokedBearerResp.status);

        // Upstream Zero-Trust edge proxy Bearer JWT (non-oscar_fed_) must not block a valid OSCAR_SESSION cookie,
        // while still failing 401 when no valid session or trusted-tunnel identity is present.
        ResponseCapture edgeProxyWithCookieResp = new ResponseCapture();
        Authentication edgeProxyWithCookie = auth.validateRequest(createRequest(
            "GET", "/sensorhub/api/systems", Map.of(), new Cookie[] {adminCookie},
            Map.of("Authorization", "Bearer eyJhbGciOiJFZERTQSIsInR5cCI6IkpXVCJ9.ztna.edge")),
            edgeProxyWithCookieResp.proxy(), true);
        assertTrue(edgeProxyWithCookie instanceof Authentication.User);

        ResponseCapture edgeProxyWithoutCookieResp = new ResponseCapture();
        Authentication edgeProxyWithoutCookie = auth.validateRequest(createRequest(
            "GET", "/sensorhub/api/systems", Map.of(), null,
            Map.of("Authorization", "Bearer eyJhbGciOiJFZERTQSIsInR5cCI6IkpXVCJ9.ztna.edge")),
            edgeProxyWithoutCookieResp.proxy(), true);
        assertEquals(Authentication.SEND_CONTINUE, edgeProxyWithoutCookie);
        assertEquals(401, edgeProxyWithoutCookieResp.status);
    }


    @Test
    public void supportsBulkUserUploadAndSingleUseQrInviteEnrollmentWithoutLinkPreviewBurn() throws Exception
    {
        Path storePath = tempFolder.newFile("oscar-bulk-enroll.json").toPath();
        Files.deleteIfExists(storePath);

        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");

        BasicSessionAuthenticator auth = createAuthenticator(new BasicSessionConfig(), storePath, registry);

        ResponseCapture adminLogin = new ResponseCapture();
        auth.validateRequest(createRequest(
            "POST", "/login",
            Map.of("username", "admin", "password", "StrongAdminPassword!23"),
            null, Map.of("Host", "portal.example.test")), adminLogin.proxy(), true);
        Cookie adminCookie = new Cookie("OSCAR_SESSION",
            extractCookieValue(adminLogin.setCookies.get(0), "OSCAR_SESSION"));

        // Bulk enroll 2 new users + skip existing admin + flag 1 invalid row
        String bulkJson = "{\"reissueExisting\":false,\"inviteExpiresInHours\":168,\"users\":["
            + "{\"username\":\"maria.gatehouse\",\"role\":\"operator\",\"allowedViews\":[\"north-gate\"]},"
            + "{\"username\":\"sam.auditor\",\"displayName\":\"Sam Auditor\",\"role\":\"auditor\",\"allowedViews\":[]},"
            + "{\"username\":\"admin\",\"role\":\"admin\"},"
            + "{\"username\":\"bad user!!\",\"role\":\"operator\"}"
            + "]}";

        ResponseCapture bulkResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/sensorhub/session/admin/users/bulk", bulkJson,
            new Cookie[] {adminCookie}, "portal.example.test"), bulkResp.proxy(), true);
        assertEquals(200, bulkResp.status);

        JsonObject bulkPayload = JsonParser.parseString(bulkResp.bodyUtf8()).getAsJsonObject();
        assertEquals(2, bulkPayload.get("createdCount").getAsInt());
        assertEquals(1, bulkPayload.get("skippedCount").getAsInt());
        assertEquals(1, bulkPayload.getAsJsonArray("errors").size());
        assertEquals(2, bulkPayload.getAsJsonArray("enrolled").size());

        JsonObject mariaEnrolled = bulkPayload.getAsJsonArray("enrolled").get(0).getAsJsonObject();
        assertEquals("Maria Gatehouse", mariaEnrolled.getAsJsonObject("user").get("displayName").getAsString());
        String mariaInviteToken = mariaEnrolled.get("inviteToken").getAsString();
        assertTrue(mariaInviteToken.startsWith("oscar_inv_"));

        JsonObject samEnrolled = bulkPayload.getAsJsonArray("enrolled").get(1).getAsJsonObject();
        assertEquals("viewer", samEnrolled.getAsJsonObject("user").get("role").getAsString());

        // Multiple GET previews (e.g. SMS/WhatsApp link preview + user opening browser) must NOT burn the invite
        for (int i = 0; i < 2; i++) {
            ResponseCapture getEnroll = new ResponseCapture();
            auth.validateRequest(createRequest(
                "GET", "/login/enroll", Map.of("token", mariaInviteToken),
                null, Map.of("Host", "portal.example.test")), getEnroll.proxy(), true);
            assertEquals(200, getEnroll.status);
            assertTrue(getEnroll.bodyUtf8().contains("Maria Gatehouse"));
            assertTrue(getEnroll.bodyUtf8().contains("enroll-passkey-btn"));
        }

        // Complete enrollment via password -> signs user straight into their scoped Operational View and burns invite
        ResponseCapture postEnroll = new ResponseCapture();
        auth.validateRequest(createRequest(
            "POST", "/login/enroll/password",
            Map.of(
                "token", mariaInviteToken,
                "newPassword", "MariaPersonalPass!2026",
                "confirmPassword", "MariaPersonalPass!2026",
                "keepSignedIn", "true"),
            null, Map.of("Host", "portal.example.test")), postEnroll.proxy(), true);
        assertEquals(302, postEnroll.status);
        assertEquals("/?view=north-gate", postEnroll.redirectLocation);
        Cookie mariaCookie = new Cookie("OSCAR_SESSION",
            extractCookieValue(postEnroll.setCookies.get(0), "OSCAR_SESSION"));

        // Maria is immediately signed in with mustChangePassword=false
        ResponseCapture mariaSess = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET", "/sensorhub/session", Map.of(),
            new Cookie[] {mariaCookie}, Map.of("Host", "portal.example.test")), mariaSess.proxy(), true);
        JsonObject mariaSessJson = JsonParser.parseString(mariaSess.bodyUtf8()).getAsJsonObject();
        assertEquals("maria.gatehouse", mariaSessJson.get("username").getAsString());
        assertFalse(mariaSessJson.get("mustChangePassword").getAsBoolean());

        // Replaying the consumed invite link returns 410 Gone
        ResponseCapture replayEnroll = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET", "/login/enroll", Map.of("token", mariaInviteToken),
            null, Map.of("Host", "portal.example.test")), replayEnroll.proxy(), true);
        assertEquals(410, replayEnroll.status);
    }


    @Test
    public void trustedTunnelGroupsHeaderMapsRolesAndValidatesExternalConsoleUrl() throws Exception
    {
        Path tempDir = java.nio.file.Files.createTempDirectory("oscar-tunnel-groups-test");
        Path storePath = tempDir.resolve("identity.json");
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "AdminBootPass!2026");

        BasicSessionConfig cfg = new BasicSessionConfig();
        assertEquals("X-Authentik-Username", cfg.trustedTunnelUserHeader);
        assertEquals("X-Authentik-Groups", cfg.trustedTunnelGroupsHeader);
        assertEquals(
            List.of("oscar-admins", "oscar-operators"),
            OidcClientHelper.parseTunnelGroupsHeader("oscar-admins|oscar-operators"));
        assertEquals(
            List.of("oscar-admins", "remote-staff"),
            OidcClientHelper.parseTunnelGroupsHeader("oscar-admins, remote-staff"));
        assertEquals(
            List.of("oscar-operators", "shift-a"),
            OidcClientHelper.parseTunnelGroupsHeader("oscar-operators; shift-a"));

        cfg.trustedTunnelSsoEnabled = true;
        cfg.trustedTunnelSharedSecret = "TunnelSharedSecretKey_123456";
        cfg.trustedTunnelAutoProvisionViewer = false;
        cfg.oidcAdminGroup = "oscar-admins";
        cfg.oidcOperatorGroup = "oscar-operators";
        BasicSessionAuthenticator auth = createAuthenticator(cfg, storePath, registry);

        // 1. Tunnel user with X-Authentik-Groups JSON array -> provisioned as operator even when autoProvisionViewer=false
        ResponseCapture opTunnel = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET", "/sensorhub/session", Map.of(), null,
            Map.of(
                "Host", "portal.example.test",
                "X-Oscar-Tunnel-Secret", "TunnelSharedSecretKey_123456",
                "X-Authentik-Username", "hub.operator",
                "X-Authentik-Groups", "[\"oscar-operators\",\"remote-staff\"]")),
            opTunnel.proxy(), true);
        assertEquals(200, opTunnel.status);
        JsonObject opJson = JsonParser.parseString(opTunnel.bodyUtf8()).getAsJsonObject();
        assertEquals("hub.operator", opJson.get("username").getAsString());
        assertEquals("operator", opJson.get("primaryRole").getAsString());
        assertTrue(opJson.get("canAdjudicate").getAsBoolean());

        // 2. Promoting that tunnel user's group in Authentik via pipe-delimited X-Authentik-Groups updates role to admin
        ResponseCapture promotedTunnel = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET", "/sensorhub/session", Map.of(), null,
            Map.of(
                "Host", "portal.example.test",
                "X-Oscar-Tunnel-Secret", "TunnelSharedSecretKey_123456",
                "X-Authentik-Username", "hub.operator",
                "X-Authentik-Groups", "oscar-admins|oscar-operators")),
            promotedTunnel.proxy(), true);
        assertEquals(200, promotedTunnel.status);
        JsonObject promotedJson = JsonParser.parseString(promotedTunnel.bodyUtf8()).getAsJsonObject();
        assertEquals("admin", promotedJson.get("primaryRole").getAsString());
        assertTrue(promotedJson.get("isAdmin").getAsBoolean());

        // 3. External SSO username colliding with an existing local admin account MUST be rejected (403)
        ResponseCapture localAdminTunnel = new ResponseCapture();
        Authentication localCollisionResult = auth.validateRequest(createRequest(
            "GET", "/sensorhub/session", Map.of(), null,
            Map.of(
                "Host", "portal.example.test",
                "X-Oscar-Tunnel-Secret", "TunnelSharedSecretKey_123456",
                "X-Authentik-Username", "admin",
                "X-Authentik-Groups", "unmapped-group")),
            localAdminTunnel.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, localCollisionResult);
        assertEquals(403, localAdminTunnel.status);
        assertTrue(localAdminTunnel.setCookies.isEmpty());

        // 4. External SSO console URL validation accepts https:// and rejects non-https schemes
        assertEquals("https://auth.hub.example.org/if/admin/",
            BasicSessionAuthenticator.sanitizeExternalConsoleUrl("  https://auth.hub.example.org/if/admin/  "));
        assertEquals("", BasicSessionAuthenticator.sanitizeExternalConsoleUrl("   "));
        try {
            BasicSessionAuthenticator.sanitizeExternalConsoleUrl("http://auth.hub.example.org");
            throw new AssertionError("Expected http:// console URL to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("https://"));
        }
        try {
            BasicSessionAuthenticator.sanitizeExternalConsoleUrl("javascript:alert(1)");
            throw new AssertionError("Expected javascript: console URL to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("https://"));
        }
    }


    @Test
    public void oidcCustomCaCertificateLoaderMergesPemWithSystemTrust() throws Exception
    {
        Path tempDir = java.nio.file.Files.createTempDirectory("oscar-oidc-ca-test");
        javax.net.ssl.TrustManagerFactory tmf = javax.net.ssl.TrustManagerFactory.getInstance(
            javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
        tmf.init((java.security.KeyStore) null);
        javax.net.ssl.X509TrustManager sysTm = null;
        for (javax.net.ssl.TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof javax.net.ssl.X509TrustManager x) {
                sysTm = x;
                break;
            }
        }
        assertNotNull(sysTm);
        java.security.cert.X509Certificate sampleCert = sysTm.getAcceptedIssuers()[0];
        String pem = "-----BEGIN CERTIFICATE-----\n"
            + java.util.Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(sampleCert.getEncoded())
            + "\n-----END CERTIFICATE-----\n";

        Path caDir = java.nio.file.Files.createDirectory(tempDir.resolve("oidc-ca"));
        Path caFile = caDir.resolve("hub-root-ca.crt");
        java.nio.file.Files.writeString(caFile, pem, StandardCharsets.US_ASCII);

        javax.net.ssl.SSLContext ctx = OidcClientHelper.buildCompositeSslContext(List.of(caFile));
        assertNotNull(ctx);
        assertEquals("TLS", ctx.getProtocol());
    }


    @Test
    public void enforcesAdminOnlyUsbBackupEndpointsValidatesInputsAndDeletesEscrowKeyAfterDownload() throws Exception
    {
        Path tempDir = Files.createTempDirectory("oscar-usb-backup-admin-test");
        Path storePath = tempDir.resolve("identity.json");
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPass!2026");

        BasicSessionAuthenticator auth = createAuthenticator(new BasicSessionConfig(), storePath, registry);
        auth.getIdentityStore().createUser("gate.op", "Gate Operator", "operator", List.of(), "GateOpPass!2026", false);

        // Admin login
        ResponseCapture adminLogin = new ResponseCapture();
        auth.validateRequest(createRequest(
            "POST", "/login",
            Map.of("username", "admin", "password", "StrongAdminPass!2026"),
            null, Map.of("Host", "portal.example.test")), adminLogin.proxy(), true);
        Cookie adminCookie = new Cookie("OSCAR_SESSION",
            extractCookieValue(adminLogin.setCookies.get(0), "OSCAR_SESSION"));

        // Non-admin operator login -> 403 Forbidden on /session/admin/usb-backup/status
        ResponseCapture opLogin = new ResponseCapture();
        auth.validateRequest(createRequest(
            "POST", "/login",
            Map.of("username", "gate.op", "password", "GateOpPass!2026"),
            null, Map.of("Host", "portal.example.test")), opLogin.proxy(), true);
        Cookie opCookie = new Cookie("OSCAR_SESSION",
            extractCookieValue(opLogin.setCookies.get(0), "OSCAR_SESSION"));

        ResponseCapture forbiddenResp = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET", "/sensorhub/session/admin/usb-backup/status", Map.of(),
            new Cookie[] {opCookie}, Map.of("Host", "portal.example.test")), forbiddenResp.proxy(), true);
        assertEquals(403, forbiddenResp.status);

        // Unconfigured initial fallback status
        ResponseCapture initialStatus = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET", "/sensorhub/session/admin/usb-backup/status", Map.of(),
            new Cookie[] {adminCookie}, Map.of("Host", "portal.example.test")), initialStatus.proxy(), true);
        assertEquals(200, initialStatus.status);
        JsonObject initJson = JsonParser.parseString(initialStatus.bodyUtf8()).getAsJsonObject();
        assertEquals("UNCONFIGURED", initJson.get("driveState").getAsString());

        // Reject shell metacharacters or missing FORMAT confirmation in prepare-drive
        ResponseCapture badDevResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/sensorhub/session/admin/usb-backup/action",
            "{\"action\":\"prepare-drive\",\"device\":\"/dev/sda; rm -rf /\",\"confirm\":\"FORMAT\"}",
            new Cookie[] {adminCookie}, "portal.example.test"), badDevResp.proxy(), true);
        assertEquals(400, badDevResp.status);

        ResponseCapture missingConfirmResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/sensorhub/session/admin/usb-backup/action",
            "{\"action\":\"prepare-drive\",\"device\":\"/dev/sda\",\"confirm\":\"yes\"}",
            new Cookie[] {adminCookie}, "portal.example.test"), missingConfirmResp.proxy(), true);
        assertEquals(400, missingConfirmResp.status);

        // Valid eject action writes schema-validated request.json for host agent
        ResponseCapture ejectResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/sensorhub/session/admin/usb-backup/action",
            "{\"action\":\"eject\",\"noSync\":false}",
            new Cookie[] {adminCookie}, "portal.example.test"), ejectResp.proxy(), true);
        assertEquals(200, ejectResp.status);
        Path controlDir = tempDir.resolve("usb-backup-control");
        Path reqFile = controlDir.resolve("request.json");
        assertTrue(Files.isRegularFile(reqFile));
        JsonObject writtenReq = JsonParser.parseString(Files.readString(reqFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("eject", writtenReq.get("action").getAsString());
        assertEquals("admin", writtenReq.get("requestedBy").getAsString());

        // Simulate host agent fulfilling export-backup-key and verify immediate escrow file deletion
        Thread fakeHostAgent = new Thread(() -> {
            try {
                for (int i = 0; i < 40; i++) {
                    if (Files.isRegularFile(reqFile)) {
                        JsonObject r = JsonParser.parseString(Files.readString(reqFile, StandardCharsets.UTF_8)).getAsJsonObject();
                        if ("export-backup-key".equals(r.get("action").getAsString())) {
                            String rid = r.get("requestId").getAsString();
                            Files.writeString(controlDir.resolve("escrow-" + rid + ".key"), "TEST_AES_HMAC_BACKUP_KEY_12345\n", StandardCharsets.UTF_8);
                            return;
                        }
                    }
                    Thread.sleep(50L);
                }
            } catch (Exception ignored) {
            }
        });
        fakeHostAgent.start();

        ResponseCapture keyResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
            "POST", "/sensorhub/session/admin/usb-backup/backup-key", "{}",
            new Cookie[] {adminCookie}, "portal.example.test"), keyResp.proxy(), true);
        fakeHostAgent.join(3000L);
        assertEquals(200, keyResp.status);
        assertEquals("TEST_AES_HMAC_BACKUP_KEY_12345\n", keyResp.bodyUtf8());
        assertTrue(keyResp.headers.getOrDefault("Content-Disposition", "").contains("oscar-backup-key.txt"));
        try (var stream = Files.list(controlDir)) {
            assertFalse(stream.anyMatch(p -> p.getFileName().toString().startsWith("escrow-")));
        }
    }


    @Test
    public void answersEachRequestOnceWhenTwoSecurityHandlersShareTheAuthenticator() throws Exception
    {
        Path storePath = tempFolder.newFile("oscar-double-dispatch.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");
        BasicSessionAuthenticator auth = createAuthenticator(storePath, registry);
        Cookie[] adminCookies = {signIn(auth, "admin", "StrongAdminPassword!23")};

        ResponseCapture created = new ResponseCapture();
        auth.validateRequest(createJsonRequest("POST", "/sensorhub/session/admin/users",
            "{\"username\":\"Mike\",\"role\":\"operator\"}", adminCookies, "portal.example.test"), created.proxy(), true);
        assertEquals(201, created.status);

        // On a live node the /sensorhub servlet context and the root file server both run this
        // authenticator for /sensorhub/session requests, so the same request arrives twice.
        HttpServletRequest inviteRequest = createJsonRequest("POST", "/sensorhub/session/admin/users/Mike/invite",
            "{\"inviteExpiresInHours\":168}", adminCookies, "portal.example.test");
        ResponseCapture invite = new ResponseCapture();
        assertEquals(Authentication.SEND_CONTINUE, auth.validateRequest(inviteRequest, invite.proxy(), true));
        ResponseCapture inviteAgain = new ResponseCapture();
        assertEquals(Authentication.SEND_CONTINUE, auth.validateRequest(inviteRequest, inviteAgain.proxy(), true));
        assertEquals("The second pass must not write a response", 0, inviteAgain.out.size());

        String inviteToken = JsonParser.parseString(invite.bodyUtf8()).getAsJsonObject().get("inviteToken").getAsString();
        assertEquals("The QR invite shown to the admin must open the enrollment page", 200, openEnrollPage(auth, inviteToken));

        HttpServletRequest resetRequest = createJsonRequest("POST", "/sensorhub/session/admin/users/Mike/reset-password",
            "{\"mustChangePassword\":true}", adminCookies, "portal.example.test");
        ResponseCapture reset = new ResponseCapture();
        auth.validateRequest(resetRequest, reset.proxy(), true);
        auth.validateRequest(resetRequest, new ResponseCapture().proxy(), true);
        JsonObject resetJson = JsonParser.parseString(reset.bodyUtf8()).getAsJsonObject();
        assertEquals(200, openEnrollPage(auth, resetJson.get("inviteToken").getAsString()));

        ResponseCapture login = new ResponseCapture();
        auth.validateRequest(createRequest("POST", "/login",
            Map.of("username", "Mike", "password", resetJson.get("temporaryPassword").getAsString()),
            null, Map.of("Host", "portal.example.test")), login.proxy(), true);
        assertEquals("The temporary password shown after a reset must work", 302, login.status);
        assertTrue(login.redirectLocation.startsWith("/login/password-change"));
    }


    @Test
    public void signsInWithAnyLetterCaseAndRefusesCaseOnlyDuplicates() throws Exception
    {
        Path storePath = tempFolder.newFile("oscar-username-case.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");
        BasicSessionAuthenticator auth = createAuthenticator(storePath, registry);
        Cookie[] adminCookies = {signIn(auth, "admin", "StrongAdminPassword!23")};

        ResponseCapture created = new ResponseCapture();
        auth.validateRequest(createJsonRequest("POST", "/sensorhub/session/admin/users",
            "{\"username\":\"Mike\",\"role\":\"operator\",\"password\":\"MikesPassword!42\",\"mustChangePassword\":false}",
            adminCookies, "portal.example.test"), created.proxy(), true);
        assertEquals(201, created.status);

        for (String typed : List.of("mike", "MIKE", "Mike")) {
            ResponseCapture login = new ResponseCapture();
            auth.validateRequest(createRequest("POST", "/login",
                Map.of("username", typed, "password", "MikesPassword!42", "continue", "/"),
                null, Map.of("Host", "portal.example.test")), login.proxy(), true);
            assertEquals("Sign-in as '" + typed + "'", 302, login.status);
            assertEquals("/", login.redirectLocation);
            Cookie session = new Cookie("OSCAR_SESSION", extractCookieValue(login.setCookies.get(0), "OSCAR_SESSION"));

            ResponseCapture whoAmI = new ResponseCapture();
            auth.validateRequest(createRequest("GET", "/sensorhub/session", Map.of(),
                new Cookie[] {session}, Map.of("Host", "portal.example.test")), whoAmI.proxy(), true);
            assertEquals("Mike", JsonParser.parseString(whoAmI.bodyUtf8()).getAsJsonObject().get("username").getAsString());
        }

        ResponseCapture wrongPassword = new ResponseCapture();
        auth.validateRequest(createRequest("POST", "/login",
            Map.of("username", "mike", "password", "NotMikesPassword!42"),
            null, Map.of("Host", "portal.example.test")), wrongPassword.proxy(), true);
        assertEquals(401, wrongPassword.status);

        ResponseCapture duplicate = new ResponseCapture();
        auth.validateRequest(createJsonRequest("POST", "/sensorhub/session/admin/users",
            "{\"username\":\"mike\",\"role\":\"viewer\"}", adminCookies, "portal.example.test"), duplicate.proxy(), true);
        assertEquals(400, duplicate.status);
        assertTrue(duplicate.bodyUtf8().contains("User already exists: Mike"));
    }


    @Test
    public void mobileTokenAdminCrudAndStrictLanePathEnforcement() throws Exception
    {
        Path storePath = tempFolder.newFile("oscar-mobile-tokens.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");
        BasicSessionAuthenticator auth = createAuthenticator(storePath, registry);
        Cookie[] adminCookies = {signIn(auth, "admin", "StrongAdminPassword!23")};

        // 1. Admin creates a lane-bound oscar_mob_* token and gets pairing payload
        ResponseCapture createdResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest("POST", "/sensorhub/session/admin/mobile-tokens",
            "{\"label\":\"Field D3S\",\"laneKey\":\"MIKE-01\",\"expiresInDays\":90}",
            adminCookies, "portal.example.test"), createdResp.proxy(), true);
        assertEquals(createdResp.bodyUtf8(), 201, createdResp.status);
        JsonObject createdJson = JsonParser.parseString(createdResp.bodyUtf8()).getAsJsonObject();
        String rawToken = createdJson.get("token").getAsString();
        assertTrue(rawToken.startsWith("oscar_mob_"));
        String tokenId = createdJson.getAsJsonObject("record").get("id").getAsString();
        JsonObject pair = createdJson.getAsJsonObject("pairingPayload");
        assertEquals(1, pair.get("v").getAsInt());
        assertEquals("oscar-mobile-pair", pair.get("type").getAsString());
        assertEquals("https://portal.example.test", pair.get("url").getAsString());
        assertEquals("MIKE-01", pair.get("lane").getAsString());
        assertEquals(rawToken, pair.get("token").getAsString());

        // 2. Bearer oscar_mob_* succeeds statelessly (no session cookie) on its bound lane paths
        for (String allowedPath : List.of(
                "/sensorhub/buckets/mobile/MIKE-01",
                "/sensorhub/buckets/mobile/MIKE-01/live",
                "/sensorhub/buckets/mobile/MIKE-01/event",
                "/sensorhub/buckets/mobile/MIKE-01/event/20261219T120000Z-ab12")) {
            ResponseCapture okResp = new ResponseCapture();
            HttpServletRequest req = createRequest("GET", allowedPath, Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", "Bearer " + rawToken));
            Authentication res = auth.validateRequest(req, okResp.proxy(), true);
            assertTrue("Expected UserAuthentication on " + allowedPath, res instanceof Authentication.User);
            assertEquals("MIKE-01", req.getAttribute(BasicSessionAuthenticator.ATTR_MOBILE_TOKEN_LANE_KEY));
            assertTrue("Mobile tokens must remain strictly stateless", okResp.setCookies.isEmpty());
        }

        // 3. Bearer oscar_mob_* MUST be rejected (403) on any other lane, bucket, or API path
        for (String forbiddenPath : List.of(
                "/sensorhub/buckets/mobile/MIKE-02",
                "/sensorhub/buckets/mobile/MIKE-010/live",
                "/sensorhub/buckets/mobile",
                "/sensorhub/buckets/adjudication",
                "/sensorhub/api/systems",
                "/sensorhub/session")) {
            ResponseCapture deniedResp = new ResponseCapture();
            Authentication res = auth.validateRequest(createRequest("GET", forbiddenPath, Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", "Bearer " + rawToken)), deniedResp.proxy(), true);
            assertEquals("Expected SEND_FAILURE on " + forbiddenPath, Authentication.SEND_FAILURE, res);
            assertEquals("Expected 403 on " + forbiddenPath, 403, deniedResp.status);
        }

        // 4. Disable via PATCH -> 401 immediately
        ResponseCapture disableResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest("PATCH", "/sensorhub/session/admin/mobile-tokens/" + tokenId,
            "{\"enabled\":false}", adminCookies, "portal.example.test"), disableResp.proxy(), true);
        assertEquals(200, disableResp.status);

        ResponseCapture disabledAuth = new ResponseCapture();
        Authentication disabledRes = auth.validateRequest(createRequest("GET", "/sensorhub/buckets/mobile/MIKE-01",
            Map.of(), null, Map.of("Host", "portal.example.test", "Authorization", "Bearer " + rawToken)),
            disabledAuth.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, disabledRes);
        assertEquals(401, disabledAuth.status);

        // 5. Revoke via DELETE -> 200 and disappears from GET list
        ResponseCapture deleteResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest("DELETE", "/sensorhub/session/admin/mobile-tokens/" + tokenId,
            "{}", adminCookies, "portal.example.test"),
            deleteResp.proxy(), true);
        assertEquals(200, deleteResp.status);

        ResponseCapture listResp = new ResponseCapture();
        auth.validateRequest(createRequest("GET", "/sensorhub/session/admin/mobile-tokens",
            Map.of(), adminCookies, Map.of("Host", "portal.example.test")), listResp.proxy(), true);
        assertEquals(200, listResp.status);
        assertEquals(0, JsonParser.parseString(listResp.bodyUtf8()).getAsJsonObject()
            .getAsJsonArray("mobileTokens").size());
    }


    private static Cookie signIn(BasicSessionAuthenticator auth, String username, String password) throws Exception
    {
        ResponseCapture login = new ResponseCapture();
        auth.validateRequest(createRequest("POST", "/login", Map.of("username", username, "password", password),
            null, Map.of("Host", "portal.example.test")), login.proxy(), true);
        return new Cookie("OSCAR_SESSION", extractCookieValue(login.setCookies.get(0), "OSCAR_SESSION"));
    }


    private static int openEnrollPage(BasicSessionAuthenticator auth, String inviteToken) throws Exception
    {
        ResponseCapture page = new ResponseCapture();
        auth.validateRequest(createRequest("GET", "/login/enroll", Map.of("token", inviteToken),
            null, Map.of("Host", "portal.example.test", "Accept", "text/html")), page.proxy(), true);
        return page.status;
    }


    @Test
    public void adminLogoutPreservesContinueToSensorhubAdminWhileViewerLogoutLandsOnRootAndRejectsOpenRedirects()
            throws Exception
    {
        Path storePath = tempFolder.newFile("oscar-logout-redirect.json").toPath();
        Files.deleteIfExists(storePath);

        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");

        BasicSessionAuthenticator auth = createAuthenticator(storePath, registry);

        // 1. Sign in and obtain a valid session cookie
        ResponseCapture loginResp = new ResponseCapture();
        auth.validateRequest(createRequest(
            "POST",
            "/login",
            Map.of("username", "admin", "password", "StrongAdminPassword!23", "continue", "/sensorhub/admin"),
            null,
            Map.of("Host", "portal.example.test", "Accept", "text/html")), loginResp.proxy(), true);
        assertEquals("/sensorhub/admin", loginResp.redirectLocation);
        Cookie sessionCookie = new Cookie("OSCAR_SESSION",
            extractCookieValue(loginResp.setCookies.get(0), "OSCAR_SESSION"));

        // 2. GET /sensorhub/logout from SensorHub Admin (Referer: /sensorhub/admin) preserves continue=/sensorhub/admin
        ResponseCapture adminLogoutResp = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET",
            "/sensorhub/logout",
            Map.of(),
            new Cookie[] {sessionCookie},
            Map.of(
                "Host", "portal.example.test",
                "Referer", "https://portal.example.test/sensorhub/admin#!modules")),
            adminLogoutResp.proxy(), true);
        assertEquals(302, adminLogoutResp.status);
        assertEquals("/login?continue=%2Fsensorhub%2Fadmin", adminLogoutResp.redirectLocation);

        // Signing back in via the preserved continue target lands back on /sensorhub/admin
        ResponseCapture reLoginResp = new ResponseCapture();
        auth.validateRequest(createRequest(
            "POST",
            "/login",
            Map.of("username", "admin", "password", "StrongAdminPassword!23", "continue", "/sensorhub/admin"),
            null,
            Map.of("Host", "portal.example.test", "Accept", "text/html")), reLoginResp.proxy(), true);
        assertEquals("/sensorhub/admin", reLoginResp.redirectLocation);

        // 3. Explicit safe continue query parameter on GET /logout is preserved
        ResponseCapture explicitContinueResp = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET",
            "/logout",
            Map.of("continue", "/sensorhub/admin"),
            null,
            Map.of("Host", "portal.example.test")), explicitContinueResp.proxy(), true);
        assertEquals("/login?continue=%2Fsensorhub%2Fadmin", explicitContinueResp.redirectLocation);

        // 4. Trailing-slash Vaadin resolution (/sensorhub/admin/ -> /sensorhub/admin/logout) also preserves /sensorhub/admin
        ResponseCapture trailingAdminLogoutResp = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET",
            "/sensorhub/admin/logout",
            Map.of(),
            null,
            Map.of("Host", "portal.example.test")), trailingAdminLogoutResp.proxy(), true);
        assertEquals("/login?continue=%2Fsensorhub%2Fadmin", trailingAdminLogoutResp.redirectLocation);

        // 5. Viewer logout (no Referer or Viewer Referer) continues landing on /login (which signs in to /)
        ResponseCapture viewerLogoutResp = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET",
            "/logout",
            Map.of(),
            null,
            Map.of(
                "Host", "portal.example.test",
                "Referer", "https://portal.example.test/event-log")),
            viewerLogoutResp.proxy(), true);
        assertEquals("/login", viewerLogoutResp.redirectLocation);

        // 6. Open-redirect vectors (//, /\, external URL, cross-origin Referer) fall back safely to /login
        for (String unsafe : List.of(
                "//evil.example.test/sensorhub/admin",
                "/\\evil.example.test/sensorhub/admin",
                "https://evil.example.test/sensorhub/admin"))
        {
            ResponseCapture unsafeResp = new ResponseCapture();
            auth.validateRequest(createRequest(
                "GET",
                "/logout",
                Map.of("continue", unsafe),
                null,
                Map.of(
                    "Host", "portal.example.test",
                    "Referer", "https://portal.example.test/sensorhub/admin")),
                unsafeResp.proxy(), true);
            assertEquals("Unsafe continue must never propagate: " + unsafe, "/login", unsafeResp.redirectLocation);
        }

        ResponseCapture crossOriginRefererResp = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET",
            "/sensorhub/logout",
            Map.of(),
            null,
            Map.of(
                "Host", "portal.example.test",
                "Referer", "https://evil.example.test/sensorhub/admin")),
            crossOriginRefererResp.proxy(), true);
        assertEquals("/login", crossOriginRefererResp.redirectLocation);

        auth.close();
    }


    private static String extractCookieValue(String setCookieHeader, String name)
    {
        String prefix = name + "=";
        if (!setCookieHeader.startsWith(prefix))
            return null;
        int semi = setCookieHeader.indexOf(';');
        return semi >= 0 ? setCookieHeader.substring(prefix.length(), semi) : setCookieHeader.substring(prefix.length());
    }


    @Test
    public void basicAuthShortTtlCacheAvoidsRepeatedPbkdf2AndInvalidatesOnRotationDisableOrExpiry() throws Exception
    {
        Path storePath = tempFolder.newFile("basic-cache-identity.json").toPath();
        Files.deleteIfExists(storePath);

        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("siem-bot", "InitialStrongPass!99");

        BasicSessionConfig cfg = new BasicSessionConfig();
        cfg.persistSessions = true;
        BasicSessionAuthenticator auth = createAuthenticator(cfg, storePath, registry);

        java.util.concurrent.atomic.AtomicLong fakeNow = new java.util.concurrent.atomic.AtomicLong(1_000_000L);
        auth.setBasicAuthCacheConfigForTesting(fakeNow::get, 30_000L);

        String goodHeader = "Basic " + java.util.Base64.getEncoder()
            .encodeToString("siem-bot:InitialStrongPass!99".getBytes(StandardCharsets.UTF_8));
        String badHeader = "Basic " + java.util.Base64.getEncoder()
            .encodeToString("siem-bot:WrongPassword!00".getBytes(StandardCharsets.UTF_8));

        // 1. First cookieless Basic Auth request runs full PBKDF2 verification and stays stateless
        //    (must NOT mint a persisted OSCAR_SESSION cookie that could evict browser sessions).
        ResponseCapture firstResp = new ResponseCapture();
        Authentication firstAuth = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null, Map.of("Authorization", goodHeader)),
            firstResp.proxy(), true);
        assertTrue(firstAuth instanceof Authentication.User);
        assertEquals(1L, auth.getBasicAuthFullVerificationsForTesting());
        assertEquals(0L, auth.getBasicAuthCacheHitsForTesting());
        assertTrue("Stateless Basic Auth must not mint OSCAR_SESSION cookies", firstResp.setCookies.isEmpty());
        assertEquals(0, auth.getIdentityStore().countActiveSessionsForUser("siem-bot", 0L, 0L));

        // 2. Five repeated cookieless Basic Auth requests within 30s hit cache with ZERO PBKDF2 & ZERO orphan sessions.
        for (int i = 0; i < 5; i++)
        {
            fakeNow.addAndGet(2_000L);
            ResponseCapture r = new ResponseCapture();
            Authentication a = auth.validateRequest(
                createRequest("GET", "/sensorhub/api/systems", Map.of(), null, Map.of("Authorization", goodHeader)),
                r.proxy(), true);
            assertTrue(a instanceof Authentication.User);
            assertEquals("Cached cookieless Basic Auth must not mint orphan session cookies", 0, r.setCookies.size());
        }
        assertEquals(1L, auth.getBasicAuthFullVerificationsForTesting());
        assertEquals(5L, auth.getBasicAuthCacheHitsForTesting());

        // 3. Wrong password must never be accepted and must evict cached digest.
        ResponseCapture wrongResp = new ResponseCapture();
        Authentication wrongAuth = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null, Map.of("Authorization", badHeader)),
            wrongResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, wrongAuth);
        assertEquals(401, wrongResp.status);
        assertEquals(0, auth.getBasicAuthCacheSizeForTesting());

        // 4. Re-authenticate, then rotate stored password hash -> old password is rejected immediately.
        ResponseCapture refillResp = new ResponseCapture();
        assertTrue(auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null, Map.of("Authorization", goodHeader)),
            refillResp.proxy(), true) instanceof Authentication.User);
        assertEquals(1, auth.getBasicAuthCacheSizeForTesting());

        UserConfig rotated = (UserConfig) registry.get("siem-bot");
        rotated.password = PasswordHasher.hashPassword("RotatedStrongPass!42");
        ResponseCapture staleResp = new ResponseCapture();
        Authentication staleAuth = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null, Map.of("Authorization", goodHeader)),
            staleResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, staleAuth);
        assertEquals(401, staleResp.status);

        // 5. New rotated password succeeds, caches, and forces re-verification once TTL expires.
        String rotatedHeader = "Basic " + java.util.Base64.getEncoder()
            .encodeToString("siem-bot:RotatedStrongPass!42".getBytes(StandardCharsets.UTF_8));
        long beforeFull = auth.getBasicAuthFullVerificationsForTesting();
        assertTrue(auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null, Map.of("Authorization", rotatedHeader)),
            new ResponseCapture().proxy(), true) instanceof Authentication.User);
        assertEquals(beforeFull + 1L, auth.getBasicAuthFullVerificationsForTesting());

        fakeNow.addAndGet(31_000L);
        assertTrue(auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null, Map.of("Authorization", rotatedHeader)),
            new ResponseCapture().proxy(), true) instanceof Authentication.User);
        assertEquals("TTL expiry must force full re-verification", beforeFull + 2L,
            auth.getBasicAuthFullVerificationsForTesting());

        // 5b. Concurrent TTL-expiry burst coalesces onto a single full PBKDF2 verification
        //     without allowing a concurrent wrong password or mustChangePassword bypass.
        fakeNow.addAndGet(31_000L);
        long beforeBurstFull = auth.getBasicAuthFullVerificationsForTesting();
        int threads = 8;
        java.util.concurrent.CountDownLatch startGate = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        try {
            java.util.List<java.util.concurrent.Future<Authentication>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    startGate.await();
                    return auth.validateRequest(
                        createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                            Map.of("Authorization", rotatedHeader)),
                        new ResponseCapture().proxy(), true);
                }));
            }
            startGate.countDown();
            for (var f : futures) {
                assertTrue(f.get(15, java.util.concurrent.TimeUnit.SECONDS) instanceof Authentication.User);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals("8 concurrent requests on expired Basic cache must trigger exactly 1 full PBKDF2 verify",
            beforeBurstFull + 1L, auth.getBasicAuthFullVerificationsForTesting());

        // mustChangePassword=true must fail closed with 403 immediately even when cache entry is fresh.
        auth.getIdentityStore().getProfile("siem-bot").mustChangePassword = true;
        ResponseCapture mustChangeResp = new ResponseCapture();
        Authentication mustChangeAuth = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null, Map.of("Authorization", rotatedHeader)),
            mustChangeResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, mustChangeAuth);
        assertEquals(403, mustChangeResp.status);
        auth.getIdentityStore().getProfile("siem-bot").mustChangePassword = false;

        // 6. Per-user session cap bounds persisted sessions even under repeated fresh sign-ins.
        OscarIdentityStore store = new OscarIdentityStore(
            null, null, storePath, false, LoggerFactory.getLogger(BasicSessionAuthenticatorTest.class));
        for (int i = 0; i < OscarIdentityStore.MAX_SESSIONS_PER_USER + 20; i++)
        {
            store.createSession(null, "siem-bot", true);
        }
        assertEquals(OscarIdentityStore.MAX_SESSIONS_PER_USER,
            store.countActiveSessionsForUser("siem-bot", 0L, 0L));
    }


    @Test
    public void basicAuthNeverEvictsBrowserSessionsAndHandlesSessionEndpointsWithout404() throws Exception
    {
        Path storePath = tempFolder.newFile("basic-stateless-session.json").toPath();
        Files.deleteIfExists(storePath);

        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");

        BasicSessionConfig cfg = new BasicSessionConfig();
        cfg.persistSessions = true;
        BasicSessionAuthenticator auth = createAuthenticator(cfg, storePath, registry);

        java.util.concurrent.atomic.AtomicLong fakeNow = new java.util.concurrent.atomic.AtomicLong(2_000_000L);
        auth.setBasicAuthCacheConfigForTesting(fakeNow::get, 30_000L);

        // 1. Interactive browser operator signs in via /login and obtains an OSCAR_SESSION cookie.
        ResponseCapture loginResp = new ResponseCapture();
        auth.validateRequest(createRequest(
            "POST", "/login",
            Map.of("username", "admin", "password", "StrongAdminPassword!23", "keepSignedIn", "true"),
            null, Map.of("Host", "portal.example.test")), loginResp.proxy(), true);
        assertEquals(302, loginResp.status);
        String browserToken = extractCookieValue(loginResp.setCookies.get(0), "OSCAR_SESSION");
        assertNotNull(browserToken);
        Cookie browserCookie = new Cookie("OSCAR_SESSION", browserToken);
        assertEquals(1, auth.getIdentityStore().countActiveSessionsForUser("admin", 0L, 0L));

        // 2. Repeated cookieless HTTP Basic Auth calls beyond MAX_SESSIONS_PER_USER (with TTL expiry each time)
        //    must NEVER mint persisted sessions or evict the active browser cookie session.
        String basicHdr = "Basic " + java.util.Base64.getEncoder()
            .encodeToString("admin:StrongAdminPassword!23".getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < OscarIdentityStore.MAX_SESSIONS_PER_USER + 10; i++)
        {
            fakeNow.addAndGet(31_000L);
            ResponseCapture apiResp = new ResponseCapture();
            Authentication apiAuth = auth.validateRequest(
                createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                    Map.of("Host", "portal.example.test", "Authorization", basicHdr)),
                apiResp.proxy(), true);
            assertTrue(apiAuth instanceof Authentication.User);
            assertTrue("Stateless Basic Auth must not emit Set-Cookie", apiResp.setCookies.isEmpty());
        }
        assertEquals("Active browser session count must stay at 1",
            1, auth.getIdentityStore().countActiveSessionsForUser("admin", 0L, 0L));

        // Original browser OSCAR_SESSION cookie is still completely valid.
        ResponseCapture browserCheck = new ResponseCapture();
        auth.validateRequest(createRequest(
            "GET", "/sensorhub/session", Map.of(), new Cookie[] {browserCookie},
            Map.of("Host", "portal.example.test")), browserCheck.proxy(), true);
        assertEquals(200, browserCheck.status);
        assertEquals("admin", JsonParser.parseString(browserCheck.bodyUtf8()).getAsJsonObject().get("username").getAsString());

        // 3. GET /sensorhub/session with Basic Auth only returns 200 JSON (never falls through to Jetty 404).
        ResponseCapture basicSessionGet = new ResponseCapture();
        Authentication basicSessionAuth = auth.validateRequest(createRequest(
            "GET", "/sensorhub/session", Map.of(), null,
            Map.of("Host", "portal.example.test", "Authorization", basicHdr)), basicSessionGet.proxy(), true);
        assertEquals(Authentication.SEND_CONTINUE, basicSessionAuth);
        assertEquals(200, basicSessionGet.status);
        assertTrue(basicSessionGet.setCookies.isEmpty());
        JsonObject basicJson = JsonParser.parseString(basicSessionGet.bodyUtf8()).getAsJsonObject();
        assertEquals("admin", basicJson.get("username").getAsString());
        assertTrue(basicJson.get("isAdmin").getAsBoolean());
        assertFalse(basicJson.get("keepSignedIn").getAsBoolean());

        // 4. POST /sensorhub/session with Basic Auth returns 405 Method Not Allowed.
        ResponseCapture basicSessionPost = new ResponseCapture();
        Authentication basicPostAuth = auth.validateRequest(createRequest(
            "POST", "/sensorhub/session", Map.of(), null,
            Map.of("Host", "portal.example.test", "Authorization", basicHdr)), basicSessionPost.proxy(), true);
        assertEquals(Authentication.SEND_CONTINUE, basicPostAuth);
        assertEquals(405, basicSessionPost.status);

        // 5. Account/admin /sensorhub/session/* subpaths under Basic Auth only return 401 JSON (never 404).
        for (String[] reqSpec : List.of(
            new String[] {"GET", "/sensorhub/session/admin/overview"},
            new String[] {"POST", "/sensorhub/session/account/password"}))
        {
            ResponseCapture subResp = new ResponseCapture();
            Authentication subAuth = auth.validateRequest(createRequest(
                reqSpec[0], reqSpec[1], Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", basicHdr)), subResp.proxy(), true);
            assertEquals(Authentication.SEND_CONTINUE, subAuth);
            assertEquals("Expected 401 for Basic-only " + reqSpec[0] + " " + reqSpec[1], 401, subResp.status);
            assertTrue(subResp.bodyUtf8().contains("error"));
        }
    }


    @Test
    public void coalescesLoginPersistenceIntoSingleAtomicCompactJsonWrite() throws Exception
    {
        Path storePath = tempFolder.newFile("oscar-coalesce-login.json").toPath();
        Files.deleteIfExists(storePath);

        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("operator1", "StrongOperatorPass!42");
        ISecurityManager secMgr = (ISecurityManager) Proxy.newProxyInstance(
            ISecurityManager.class.getClassLoader(),
            new Class<?>[] {ISecurityManager.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getUserRegistry" -> registry;
                case "getUserInfo" -> registry.get(args[0]);
                case "isAccessControlEnabled" -> true;
                default -> null;
            });

        OscarIdentityStore store = new OscarIdentityStore(
            null, secMgr, storePath, true, LoggerFactory.getLogger(BasicSessionAuthenticatorTest.class));

        // Seed an auth failure + an older session token to prove both are handled in the coalesced call
        store.recordAuthFailure("10.0.0.5", "operator1");
        String oldToken = store.createSession(null, "operator1", false);
        long writesBefore = store.getDiskWriteCountForTesting();

        String newToken = store.recordAuthSuccessAndCreateSession("10.0.0.5", oldToken, "operator1", true);

        assertNotNull(newToken);
        assertEquals("Coalesced login must perform exactly 1 atomic disk write",
            writesBefore + 1L, store.getDiskWriteCountForTesting());
        assertFalse("Rate limit bucket for user must be cleared", store.isRateLimited("10.0.0.99", "operator1"));
        assertTrue("Profile lastLoginAt must be recorded",
            store.getProfile("operator1").lastLoginAt > 0L);
        assertEquals("Old session token must be rotated out",
            1, store.countActiveSessionsForUser("operator1", 0L, 0L));
        assertNotNull("New session must be valid",
            store.validateAndTouchSession(newToken, 0L, 0L));
        assertEquals("Old session must be invalidated",
            null, store.validateAndTouchSession(oldToken, 0L, 0L));

        // Verify compact JSON (single line + trailing newline, no pretty-print indentation)
        String diskJson = Files.readString(storePath, StandardCharsets.UTF_8);
        assertFalse("Identity store must persist compact JSON without pretty-print indentation",
            diskJson.contains("\n  "));
        String trimmed = diskJson.endsWith("\n") ? diskJson.substring(0, diskJson.length() - 1) : diskJson;
        assertFalse("Compact JSON must occupy a single line", trimmed.contains("\n"));

        // Verify round-trip reload from compact JSON
        OscarIdentityStore reloaded = new OscarIdentityStore(
            null, secMgr, storePath, true, LoggerFactory.getLogger(BasicSessionAuthenticatorTest.class));
        assertNotNull("Reloaded store must validate persisted session",
            reloaded.validateAndTouchSession(newToken, 0L, 0L));
        assertTrue("Reloaded store must preserve lastLoginAt", reloaded.getProfile("operator1").lastLoginAt > 0L);
    }

    @Test
    public void disablingUserClearsLiveRealmPasswordAndReenablingRestoresIt() throws Exception
    {
        Path storePath = tempFolder.newFile("oscar-disabled-user-lock.json").toPath();
        Files.deleteIfExists(storePath);

        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "AdminSecretPass!42");
        UserConfig opUser = new UserConfig();
        opUser.userID = "op1";
        opUser.name = "Operator One";
        opUser.password = PasswordHasher.hashPassword("OperatorPass!1234");
        opUser.roles.add("operator");
        registry.put("op1", opUser);
        String originalHash = registry.get("op1").getPassword();
        assertNotNull(originalHash);
        assertFalse(originalHash.isEmpty());

        ISecurityManager secMgr = (ISecurityManager) Proxy.newProxyInstance(
            ISecurityManager.class.getClassLoader(),
            new Class<?>[] {ISecurityManager.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getUserRegistry" -> registry;
                case "getUserInfo" -> registry.get(args[0]);
                case "isAccessControlEnabled" -> true;
                default -> null;
            });

        OscarIdentityStore store = new OscarIdentityStore(
            null, secMgr, storePath, true, LoggerFactory.getLogger(BasicSessionAuthenticatorTest.class));

        // Disable op1 -> live realm password must be cleared (blocking direct MQTT/Basic auth)
        store.updateUser("admin", "op1", "Operator One", "operator", false, null);
        assertEquals("", registry.get("op1").getPassword());
        assertEquals(originalHash, store.getProfile("op1").disabledRealmPassword);

        // Resetting password while disabled keeps live realm password cleared until re-enable
        store.adminResetPassword("op1", "NewDisabledPass!99", false);
        assertEquals("", registry.get("op1").getPassword());
        String newStashedHash = store.getProfile("op1").disabledRealmPassword;
        assertNotNull(newStashedHash);
        assertFalse(newStashedHash.equals(originalHash));

        // Re-enable op1 -> restores the updated hash to live realm
        store.updateUser("admin", "op1", "Operator One", "operator", true, null);
        assertEquals(newStashedHash, registry.get("op1").getPassword());
        assertEquals(null, store.getProfile("op1").disabledRealmPassword);

        // Operator fallback permissions deny spreadsheets read/list and sitemap writes
        UserConfig opCfg = (UserConfig) registry.get("op1");
        assertTrue(opCfg.deny.contains("bucketservice[*]/get/spreadsheets"));
        assertTrue(opCfg.deny.contains("bucketservice[*]/list/spreadsheets"));
        assertTrue(opCfg.deny.contains("bucketservice[*]/put/sitemap"));
        assertTrue(opCfg.deny.contains("bucketservice[*]/create/sitemap"));
    }

    @Test
    public void trustedTunnelUserSwitchRevokesPriorSessionCookie() throws Exception
    {
        Path storePath = tempFolder.newFile("oscar-tunnel-switch.json").toPath();
        Files.deleteIfExists(storePath);

        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        BasicSessionConfig cfg = new BasicSessionConfig();
        cfg.persistSessions = true;
        cfg.trustedTunnelSsoEnabled = true;
        cfg.trustedTunnelSharedSecret = "0123456789abcdef0123456789abcdef";
        cfg.trustedTunnelAutoProvisionViewer = true;

        ISecurityManager secMgr = (ISecurityManager) Proxy.newProxyInstance(
            ISecurityManager.class.getClassLoader(),
            new Class<?>[] {ISecurityManager.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getUserRegistry" -> registry;
                case "getUserInfo" -> registry.get(args[0]);
                case "isAccessControlEnabled" -> true;
                default -> null;
            });

        BasicSessionAuthenticator auth = new BasicSessionAuthenticator(
            cfg, null, secMgr, storePath, LoggerFactory.getLogger(BasicSessionAuthenticatorTest.class));

        // 1. Authenticate Alice via trusted tunnel headers -> gets session cookie
        ResponseCapture aliceResp = new ResponseCapture();
        Authentication aliceAuth = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null, Map.of(
                "X-Oscar-Tunnel-Secret", cfg.trustedTunnelSharedSecret,
                "X-Authentik-Username", "alice",
                "X-Authentik-Groups", "oscar-operators")),
            aliceResp.proxy(), true);
        assertTrue(aliceAuth instanceof Authentication.User);
        assertEquals("alice", ((Authentication.User) aliceAuth).getUserIdentity().getUserPrincipal().getName());
        assertFalse(aliceResp.setCookies.isEmpty());
        String aliceCookieVal = aliceResp.setCookies.get(0).split(";", 2)[0].split("=", 2)[1];

        // 2. Shared console switches to Bob while Alice's cookie is still sent -> Alice's session must be revoked and Bob authenticated
        ResponseCapture bobResp = new ResponseCapture();
        HttpServletRequest bobReq = (HttpServletRequest) Proxy.newProxyInstance(
            HttpServletRequest.class.getClassLoader(),
            new Class<?>[] {HttpServletRequest.class},
            (p, m, a) -> switch (m.getName()) {
                case "getMethod" -> "GET";
                case "getRequestURI" -> "/sensorhub/api/systems";
                case "getContextPath" -> "";
                case "getServletPath" -> "/sensorhub/api/systems";
                case "getCookies" -> new Cookie[] {new Cookie(cfg.cookieName, aliceCookieVal)};
                case "getHeader" -> switch (String.valueOf(a[0])) {
                    case "X-Oscar-Tunnel-Secret" -> cfg.trustedTunnelSharedSecret;
                    case "X-Authentik-Username" -> "bob";
                    case "X-Authentik-Groups" -> "oscar-viewers";
                    default -> null;
                };
                default -> null;
            });
        Authentication bobAuth = auth.validateRequest(bobReq, bobResp.proxy(), true);
        assertTrue(bobAuth instanceof Authentication.User);
        assertEquals("bob", ((Authentication.User) bobAuth).getUserIdentity().getUserPrincipal().getName());
        assertEquals("Alice's previous session must be revoked",
            null, auth.getIdentityStore().validateAndTouchSession(aliceCookieVal, 0L, 0L));
    }


    @Test
    public void mobileTokenSpkiPinningSelfSignedOnlyAndHubTunnelBypass() throws Exception
    {
        String selfSignedPem =
            "-----BEGIN CERTIFICATE-----\n" +
            "MIIBijCCAS+gAwIBAgIUbpgfEwJ5dT4BipVJBK5KgNiZoCswCgYIKoZIzj0EAwIw\n" +
            "GjEYMBYGA1UEAwwPb3NjYXItbGFuLmxvY2FsMB4XDTI2MTIxOTIyMDczNVoXDTM2\n" +
            "MTIxNjIyMDczNVowGjEYMBYGA1UEAwwPb3NjYXItbGFuLmxvY2FsMFkwEwYHKoZI\n" +
            "zj0CAQYIKoZIzj0DAQcDQgAEjC/ZYKloIGWodr7DYY9CtCfTveSNUJwdIZsOtUxC\n" +
            "dhvc0LvnF/nSJ5AV3S4kBxVlNIMqR6f52oPKpIN5MvvMZaNTMFEwHQYDVR0OBBYE\n" +
            "FN1TGsN3GB2eRoznTLPEljtv/aHMMB8GA1UdIwQYMBaAFN1TGsN3GB2eRoznTLPE\n" +
            "ljtv/aHMMA8GA1UdEwEB/wQFMAMBAf8wCgYIKoZIzj0EAwIDSQAwRgIhAMEwMMeL\n" +
            "nkKXsycp0FRZHG7JiQ5fUE7JMcNQCEteGv4sAiEA+ZP5XEFxIf4g0k08L+WxN+AG\n" +
            "0clqu1yn4hyA01Np0OY=\n" +
            "-----END CERTIFICATE-----\n";
        String caSignedPem =
            "-----BEGIN CERTIFICATE-----\n" +
            "MIIBejCCASGgAwIBAgIUfJBFEcxS7Mxnl3i8VyDKRS0Y7pcwCgYIKoZIzj0EAwIw\n" +
            "GzEZMBcGA1UEAwwQVGVzdCBFeHRlcm5hbCBDQTAeFw0yNjEyMTkyMjA3MzVaFw0z\n" +
            "NjEyMTYyMjA3MzVaMBwxGjAYBgNVBAMMEW9zY2FyLmV4YW1wbGUuY29tMFkwEwYH\n" +
            "KoZIzj0CAQYIKoZIzj0DAQcDQgAE+hwlmkdYW5vgFZjh/SGgCs7VOh/w6VlZphCX\n" +
            "94JPUDmQ+c4+WeVgfeKBUijp3GSfzX9bxzyklHjYucMKWwlL+6NCMEAwHQYDVR0O\n" +
            "BBYEFGY6Fk111LKJA6GkAgvCtWx2To1xMB8GA1UdIwQYMBaAFFTWN+7cTa8k23XX\n" +
            "Eb/KwPXThgZDMAoGCCqGSM49BAMCA0cAMEQCIEnAGO4fP45zw31rtb/XPynxLzEp\n" +
            "+v5Lg1ELJpO7W2/NAiA1HR+8GR7jDkMW/UpaZ2WGinLqDtM0l2bKRiZwLgrKow==\n" +
            "-----END CERTIFICATE-----\n";

        Path selfSignedFile = tempFolder.newFile("self-signed.pem").toPath();
        Files.writeString(selfSignedFile, selfSignedPem, StandardCharsets.UTF_8);
        Path caSignedFile = tempFolder.newFile("ca-signed.pem").toPath();
        Files.writeString(caSignedFile, caSignedPem, StandardCharsets.UTF_8);

        String prevProp = System.getProperty("oscar.tls.cert.path");
        try {
            // Self-signed LAN cert produces a valid 44-char Base64 SHA-256 SPKI pin
            System.setProperty("oscar.tls.cert.path", selfSignedFile.toString());
            String lanPin = BasicSessionAuthenticator.resolveTlsSpkiSha256(true);
            assertNotNull("self-signed LAN cert must produce SPKI pin", lanPin);
            assertEquals(32, java.util.Base64.getDecoder().decode(lanPin).length);

            // External CA-signed cert must return null under selfSignedOnly=true
            System.setProperty("oscar.tls.cert.path", caSignedFile.toString());
            assertEquals("CA-signed cert must not auto-pin", null,
                BasicSessionAuthenticator.resolveTlsSpkiSha256(true));
            assertNotNull("resolveTlsSpkiSha256(false) still hashes CA cert",
                BasicSessionAuthenticator.resolveTlsSpkiSha256(false));

            // 2-tier OSCAR Local Site Root CA (Issuer = CN=OSCAR Local Root CA (<cn>)) produces a valid SPKI pin
            // and yields the EXACT SAME pin across a planned same-key leaf renewal (different serial & validity).
            java.time.Instant now = java.time.Instant.now();
            KeyPair localRootCaKeys = TestX509CertUtil.generateEcKeyPair();
            KeyPair leafKeys = TestX509CertUtil.generateEcKeyPair();
            java.security.cert.X509Certificate localRootCa = TestX509CertUtil.issueCert(
                "OSCAR Local Root CA (lan.oscar.local)", null, localRootCaKeys.getPrivate(),
                "OSCAR Local Root CA (lan.oscar.local)", null, localRootCaKeys.getPublic(),
                true, List.of(), List.of(),
                now.minusSeconds(3600), now.plusSeconds(10L * 365 * 86_400));
            java.security.cert.X509Certificate leafV1 = TestX509CertUtil.issueCert(
                "OSCAR Local Root CA (lan.oscar.local)", null, localRootCaKeys.getPrivate(),
                "lan.oscar.local", null, leafKeys.getPublic(),
                false, List.of("lan.oscar.local"), List.of(),
                now.minusSeconds(3600), now.plusSeconds(365L * 86_400));
            java.security.cert.X509Certificate leafV2RenewedSameKey = TestX509CertUtil.issueCert(
                "OSCAR Local Root CA (lan.oscar.local)", null, localRootCaKeys.getPrivate(),
                "lan.oscar.local", null, leafKeys.getPublic(),
                false, List.of("lan.oscar.local"), List.of(),
                now.plusSeconds(60), now.plusSeconds(2L * 365 * 86_400));

            Path twoTierDir = tempFolder.newFolder("two-tier-pki").toPath();
            Path leafV1File = twoTierDir.resolve("tls_certificate.pem");
            Files.writeString(leafV1File, TestX509CertUtil.toPem(leafV1), StandardCharsets.UTF_8);
            System.setProperty("oscar.tls.cert.path", leafV1File.toString());
            String twoTierPinV1 = BasicSessionAuthenticator.resolveTlsSpkiSha256(true);
            assertNotNull("2-tier Local Root CA leaf cert must produce SPKI pin", twoTierPinV1);
            assertEquals(32, java.util.Base64.getDecoder().decode(twoTierPinV1).length);

            Path leafV2File = twoTierDir.resolve("tls_certificate_renewed.pem");
            Files.writeString(leafV2File, TestX509CertUtil.toPem(leafV2RenewedSameKey), StandardCharsets.UTF_8);
            System.setProperty("oscar.tls.cert.path", leafV2File.toString());
            String twoTierPinV2 = BasicSessionAuthenticator.resolveTlsSpkiSha256(true);
            assertEquals("Same-key renewed 2-tier leaf cert must keep identical spkiSha256", twoTierPinV1, twoTierPinV2);

            // Multi-RDN spoofed issuer (CN=OSCAR Local Root CA (...),O=External CA) MUST be rejected
            KeyPair spoofCaKeys = TestX509CertUtil.generateEcKeyPair();
            java.security.cert.X509Certificate spoofLeaf = TestX509CertUtil.issueCert(
                "OSCAR Local Root CA (lan.oscar.local)", "External CA", spoofCaKeys.getPrivate(),
                "lan.oscar.local", null, leafKeys.getPublic(),
                false, List.of("lan.oscar.local"), List.of(),
                now.minusSeconds(3600), now.plusSeconds(365L * 86_400));
            Path spoofFile = tempFolder.newFile("spoof-ca-leaf.pem").toPath();
            Files.writeString(spoofFile, TestX509CertUtil.toPem(spoofLeaf), StandardCharsets.UTF_8);
            System.setProperty("oscar.tls.cert.path", spoofFile.toString());
            assertEquals("Multi-RDN external CA must not auto-pin", null,
                BasicSessionAuthenticator.resolveTlsSpkiSha256(true));

            // Sibling local-ca.crt cryptographic verification also recognizes local PKI while still rejecting external CA
            Path siblingDir = tempFolder.newFolder("sibling-ca-pki").toPath();
            KeyPair customLocalCaKeys = TestX509CertUtil.generateEcKeyPair();
            java.security.cert.X509Certificate customLocalCa = TestX509CertUtil.issueCert(
                "Site Offline PKI Root", null, customLocalCaKeys.getPrivate(),
                "Site Offline PKI Root", null, customLocalCaKeys.getPublic(),
                true, List.of(), List.of(),
                now.minusSeconds(3600), now.plusSeconds(10L * 365 * 86_400));
            java.security.cert.X509Certificate customLocalLeaf = TestX509CertUtil.issueCert(
                "Site Offline PKI Root", null, customLocalCaKeys.getPrivate(),
                "site-node.local", null, leafKeys.getPublic(),
                false, List.of("site-node.local"), List.of(),
                now.minusSeconds(3600), now.plusSeconds(365L * 86_400));
            Files.writeString(siblingDir.resolve("local-ca.crt"), TestX509CertUtil.toPem(customLocalCa), StandardCharsets.UTF_8);
            Path customLeafFile = siblingDir.resolve("tls_certificate.pem");
            Files.writeString(customLeafFile, TestX509CertUtil.toPem(customLocalLeaf), StandardCharsets.UTF_8);
            System.setProperty("oscar.tls.cert.path", customLeafFile.toString());
            assertEquals("Leaf signed by sibling local-ca.crt must produce SPKI pin", twoTierPinV1,
                BasicSessionAuthenticator.resolveTlsSpkiSha256(true));

            // External CA cert next to an unrelated local-ca.crt must STILL return null
            Path externalInSiblingDir = siblingDir.resolve("external-leaf.pem");
            Files.writeString(externalInSiblingDir, caSignedPem, StandardCharsets.UTF_8);
            System.setProperty("oscar.tls.cert.path", externalInSiblingDir.toString());
            assertEquals("External CA cert must not verify against unrelated sibling local-ca.crt", null,
                BasicSessionAuthenticator.resolveTlsSpkiSha256(true));

            // Also verify sibling local-ca.crt with the standard 2-tier root cert present
            Files.writeString(twoTierDir.resolve("local-ca.crt"), TestX509CertUtil.toPem(localRootCa), StandardCharsets.UTF_8);
            System.setProperty("oscar.tls.cert.path", leafV1File.toString());
            assertEquals(twoTierPinV1, BasicSessionAuthenticator.resolveTlsSpkiSha256(true));

            // When accessed through Mode-3 Federation Hub (X-Oscar-Tunnel-Secret present),
            // POST /admin/mobile-tokens must omit spkiSha256 even if a self-signed cert is mounted locally.
            System.setProperty("oscar.tls.cert.path", selfSignedFile.toString());
            Path storePath = tempFolder.newFile("spki-tunnel-store.json").toPath();
            Files.deleteIfExists(storePath);
            InMemoryUserRegistry registry = new InMemoryUserRegistry();
            registry.addAdmin("admin", "AdminPass123!");
            BasicSessionConfig cfg = new BasicSessionConfig();
            cfg.persistSessions = true;
            cfg.trustedTunnelSsoEnabled = true;
            cfg.trustedTunnelSharedSecret = "0123456789abcdef0123456789abcdef";
            BasicSessionAuthenticator auth = createAuthenticator(cfg, storePath, registry);
            Cookie[] adminCookie = {signIn(auth, "admin", "AdminPass123!")};

            // Direct LAN create includes spkiSha256
            ResponseCapture directResp = new ResponseCapture();
            auth.validateRequest(createJsonRequest("POST", "/sensorhub/session/admin/mobile-tokens",
                "{\"label\":\"LAN Phone\",\"laneKey\":\"phone-lan\",\"expiresInDays\":30}", adminCookie, "lan.oscar.local"),
                directResp.proxy(), true);
            assertEquals(directResp.bodyUtf8(), 201, directResp.status);
            assertTrue("LAN pairing payload should embed spkiSha256",
                directResp.bodyUtf8().contains("\"spkiSha256\":\"" + lanPin + "\""));

            // Hub-tunneled create omits spkiSha256 so phone uses system CA for Hub Let's Encrypt cert
            byte[] hubBody = "{\"label\":\"Hub Phone\",\"laneKey\":\"phone-hub\",\"expiresInDays\":30}"
                .getBytes(StandardCharsets.UTF_8);
            Map<String, String> hubHeaders = new HashMap<>();
            hubHeaders.put("Content-Type", "application/json");
            hubHeaders.put("Accept", "application/json");
            hubHeaders.put("Host", "site.hub.example.org");
            hubHeaders.put("Origin", "https://site.hub.example.org");
            hubHeaders.put("Sec-Fetch-Site", "same-origin");
            hubHeaders.put("X-Oscar-Tunnel-Secret", cfg.trustedTunnelSharedSecret);
            hubHeaders.put("X-Authentik-Username", "sso-admin");
            hubHeaders.put("X-Authentik-Groups", "oscar-admins");
            ResponseCapture hubResp = new ResponseCapture();
            auth.validateRequest(createRequestWithBody("POST", "/sensorhub/session/admin/mobile-tokens",
                Map.of(), null, hubHeaders, hubBody), hubResp.proxy(), true);
            assertEquals(hubResp.bodyUtf8(), 201, hubResp.status);
            assertFalse("Hub-tunneled pairing payload must NOT embed local self-signed spkiSha256",
                hubResp.bodyUtf8().contains("spkiSha256"));
            auth.close();
        } finally {
            if (prevProp == null) {
                System.clearProperty("oscar.tls.cert.path");
            } else {
                System.setProperty("oscar.tls.cert.path", prevProp);
            }
        }
    }

    @Test
    public void unverifiedTunnelSecretHeaderDoesNotSuppressSpkiOrSpoofAuditAuthMode() throws Exception
    {
        String selfSignedPem =
            "-----BEGIN CERTIFICATE-----\n" +
            "MIIBijCCAS+gAwIBAgIUbpgfEwJ5dT4BipVJBK5KgNiZoCswCgYIKoZIzj0EAwIw\n" +
            "GjEYMBYGA1UEAwwPb3NjYXItbGFuLmxvY2FsMB4XDTI2MTIxOTIyMDczNVoXDTM2\n" +
            "MTIxNjIyMDczNVowGjEYMBYGA1UEAwwPb3NjYXItbGFuLmxvY2FsMFkwEwYHKoZI\n" +
            "zj0CAQYIKoZIzj0DAQcDQgAEjC/ZYKloIGWodr7DYY9CtCfTveSNUJwdIZsOtUxC\n" +
            "dhvc0LvnF/nSJ5AV3S4kBxVlNIMqR6f52oPKpIN5MvvMZaNTMFEwHQYDVR0OBBYE\n" +
            "FN1TGsN3GB2eRoznTLPEljtv/aHMMB8GA1UdIwQYMBaAFN1TGsN3GB2eRoznTLPE\n" +
            "ljtv/aHMMA8GA1UdEwEB/wQFMAMBAf8wCgYIKoZIzj0EAwIDSQAwRgIhAMEwMMeL\n" +
            "nkKXsycp0FRZHG7JiQ5fUE7JMcNQCEteGv4sAiEA+ZP5XEFxIf4g0k08L+WxN+AG\n" +
            "0clqu1yn4hyA01Np0OY=\n" +
            "-----END CERTIFICATE-----\n";

        Path selfSignedFile = tempFolder.newFile("spoof-test-self-signed.pem").toPath();
        Files.writeString(selfSignedFile, selfSignedPem, StandardCharsets.UTF_8);

        String prevProp = System.getProperty("oscar.tls.cert.path");
        try {
            System.setProperty("oscar.tls.cert.path", selfSignedFile.toString());
            String lanPin = BasicSessionAuthenticator.resolveTlsSpkiSha256(true);
            assertNotNull("self-signed cert must produce SPKI pin", lanPin);

            Path storePath = tempFolder.newFile("tunnel-spoof-store.json").toPath();
            Files.deleteIfExists(storePath);
            Path auditPath = storePath.resolveSibling(OscarSettingsAuditLog.AUDIT_FILENAME);
            Files.deleteIfExists(auditPath);

            InMemoryUserRegistry registry = new InMemoryUserRegistry();
            registry.addAdmin("admin", "AdminPass123!");
            BasicSessionConfig cfg = new BasicSessionConfig();
            cfg.persistSessions = true;
            cfg.trustedTunnelSsoEnabled = true;
            cfg.trustedTunnelSharedSecret = "0123456789abcdef0123456789abcdef";

            BasicSessionAuthenticator auth = createAuthenticator(cfg, storePath, registry);
            try {
                Cookie[] adminCookie = {signIn(auth, "admin", "AdminPass123!")};

                // 1. Dummy/wrong X-Oscar-Tunnel-Secret must NOT suppress tlsSpkiSha256 on GET /admin/overview,
                //    GET /admin/mobile-tokens, or POST /admin/mobile-tokens, and must NOT spoof authMode="trusted-tunnel".
                Map<String, String> spoofHeaders = new HashMap<>();
                spoofHeaders.put("Content-Type", "application/json");
                spoofHeaders.put("Accept", "application/json");
                spoofHeaders.put("Host", "lan.oscar.local");
                spoofHeaders.put("Origin", "https://lan.oscar.local");
                spoofHeaders.put("Sec-Fetch-Site", "same-origin");
                spoofHeaders.put("X-Oscar-Tunnel-Secret", "spoofed-wrong-tunnel-secret-9999");
                spoofHeaders.put("X-Authentik-Username", "spoofed-hub-admin");

                ResponseCapture overviewSpoof = new ResponseCapture();
                auth.validateRequest(createRequestWithBody("GET", "/sensorhub/session/admin/overview",
                    Map.of(), adminCookie, spoofHeaders, new byte[0]), overviewSpoof.proxy(), true);
                assertEquals(200, overviewSpoof.status);
                assertTrue("Dummy tunnel secret must NOT suppress tlsSpkiSha256 on GET /admin/overview",
                    overviewSpoof.bodyUtf8().contains("\"tlsSpkiSha256\":\"" + lanPin + "\""));

                ResponseCapture listSpoof = new ResponseCapture();
                auth.validateRequest(createRequestWithBody("GET", "/sensorhub/session/admin/mobile-tokens",
                    Map.of(), adminCookie, spoofHeaders, new byte[0]), listSpoof.proxy(), true);
                assertEquals(200, listSpoof.status);
                assertTrue("Dummy tunnel secret must NOT suppress tlsSpkiSha256 on GET /admin/mobile-tokens",
                    listSpoof.bodyUtf8().contains("\"tlsSpkiSha256\":\"" + lanPin + "\""));

                byte[] createBody = "{\"label\":\"LAN Spoof Check\",\"laneKey\":\"phone-spoof\",\"expiresInDays\":30}"
                    .getBytes(StandardCharsets.UTF_8);
                ResponseCapture createSpoof = new ResponseCapture();
                auth.validateRequest(createRequestWithBody("POST", "/sensorhub/session/admin/mobile-tokens",
                    Map.of(), adminCookie, spoofHeaders, createBody), createSpoof.proxy(), true);
                assertEquals(createSpoof.bodyUtf8(), 201, createSpoof.status);
                assertTrue("Dummy tunnel secret must NOT suppress spkiSha256 on POST /admin/mobile-tokens",
                    createSpoof.bodyUtf8().contains("\"spkiSha256\":\"" + lanPin + "\""));

                // Verify settings audit log recorded authMode="session" (not spoofed "trusted-tunnel")
                OscarSettingsAuditLog auditLog = new OscarSettingsAuditLog(auditPath);
                OscarSettingsAuditLog.QueryResult afterSpoof = auditLog.query(20, 0, null, null, null, null);
                assertEquals(1, afterSpoof.entries().size());
                assertEquals("Dummy tunnel secret must NOT spoof authMode=trusted-tunnel",
                    "session", afterSpoof.entries().get(0).authMode);

                // 2. Genuine verified tunnel secret + user header DOES omit tlsSpkiSha256 and records authMode="trusted-tunnel"
                Map<String, String> verifiedHubHeaders = new HashMap<>(spoofHeaders);
                verifiedHubHeaders.put("Host", "site.hub.example.org");
                verifiedHubHeaders.put("Origin", "https://site.hub.example.org");
                verifiedHubHeaders.put("X-Oscar-Tunnel-Secret", cfg.trustedTunnelSharedSecret);
                verifiedHubHeaders.put("X-Authentik-Username", "sso-admin");
                verifiedHubHeaders.put("X-Authentik-Groups", "oscar-admins");

                ResponseCapture overviewHub = new ResponseCapture();
                auth.validateRequest(createRequestWithBody("GET", "/sensorhub/session/admin/overview",
                    Map.of(), null, verifiedHubHeaders, new byte[0]), overviewHub.proxy(), true);
                assertEquals(200, overviewHub.status);
                assertFalse("Verified Hub tunnel must omit local self-signed tlsSpkiSha256 on GET /admin/overview",
                    overviewHub.bodyUtf8().contains("tlsSpkiSha256"));

                ResponseCapture listHub = new ResponseCapture();
                auth.validateRequest(createRequestWithBody("GET", "/sensorhub/session/admin/mobile-tokens",
                    Map.of(), null, verifiedHubHeaders, new byte[0]), listHub.proxy(), true);
                assertEquals(200, listHub.status);
                assertFalse("Verified Hub tunnel must omit local self-signed tlsSpkiSha256 on GET /admin/mobile-tokens",
                    listHub.bodyUtf8().contains("tlsSpkiSha256"));

                byte[] createHubBody = "{\"label\":\"Hub Verified Phone\",\"laneKey\":\"phone-hub-verified\",\"expiresInDays\":30}"
                    .getBytes(StandardCharsets.UTF_8);
                ResponseCapture createHub = new ResponseCapture();
                auth.validateRequest(createRequestWithBody("POST", "/sensorhub/session/admin/mobile-tokens",
                    Map.of(), null, verifiedHubHeaders, createHubBody), createHub.proxy(), true);
                assertEquals(createHub.bodyUtf8(), 201, createHub.status);
                assertFalse("Verified Hub tunnel must omit local self-signed spkiSha256 on POST /admin/mobile-tokens",
                    createHub.bodyUtf8().contains("spkiSha256"));

                OscarSettingsAuditLog.QueryResult afterHub = auditLog.query(20, 0, null, null, null, null);
                assertEquals(2, afterHub.entries().size());
                assertEquals("Verified Hub tunnel request must record authMode=trusted-tunnel",
                    "trusted-tunnel", afterHub.entries().get(0).authMode);

                // 3. When trustedTunnelSsoEnabled is false, even a matching header value must NOT suppress SPKI or spoof authMode
                cfg.trustedTunnelSsoEnabled = false;
                Map<String, String> disabledTunnelHeaders = new HashMap<>(spoofHeaders);
                disabledTunnelHeaders.put("X-Oscar-Tunnel-Secret", cfg.trustedTunnelSharedSecret);
                disabledTunnelHeaders.put("X-Authentik-Username", "sso-admin");

                ResponseCapture disabledList = new ResponseCapture();
                auth.validateRequest(createRequestWithBody("GET", "/sensorhub/session/admin/mobile-tokens",
                    Map.of(), adminCookie, disabledTunnelHeaders, new byte[0]), disabledList.proxy(), true);
                assertEquals(200, disabledList.status);
                assertTrue("Disabled trustedTunnelSsoEnabled must NOT suppress tlsSpkiSha256",
                    disabledList.bodyUtf8().contains("\"tlsSpkiSha256\":\"" + lanPin + "\""));

                byte[] disabledCreateBody = "{\"label\":\"Disabled Tunnel Phone\",\"laneKey\":\"phone-disabled-tunnel\",\"expiresInDays\":30}"
                    .getBytes(StandardCharsets.UTF_8);
                ResponseCapture disabledCreate = new ResponseCapture();
                auth.validateRequest(createRequestWithBody("POST", "/sensorhub/session/admin/mobile-tokens",
                    Map.of(), adminCookie, disabledTunnelHeaders, disabledCreateBody), disabledCreate.proxy(), true);
                assertEquals(disabledCreate.bodyUtf8(), 201, disabledCreate.status);
                assertTrue("Disabled trustedTunnelSsoEnabled must NOT suppress spkiSha256",
                    disabledCreate.bodyUtf8().contains("\"spkiSha256\":\"" + lanPin + "\""));

                OscarSettingsAuditLog.QueryResult afterDisabled = auditLog.query(20, 0, null, null, null, null);
                assertEquals(3, afterDisabled.entries().size());
                assertEquals("Disabled trustedTunnelSsoEnabled must record authMode=session",
                    "session", afterDisabled.entries().get(0).authMode);
            } finally {
                auth.close();
            }
        } finally {
            if (prevProp == null) {
                System.clearProperty("oscar.tls.cert.path");
            } else {
                System.setProperty("oscar.tls.cert.path", prevProp);
            }
        }
    }


    private static BasicSessionAuthenticator createAuthenticator(Path storePath, InMemoryUserRegistry registry)
    {
        return createAuthenticator(new BasicSessionConfig(), storePath, registry);
    }


    private static BasicSessionAuthenticator createAuthenticator(
            BasicSessionConfig config,
            Path storePath,
            InMemoryUserRegistry registry)
    {
        ISecurityManager securityManager = (ISecurityManager) Proxy.newProxyInstance(
            ISecurityManager.class.getClassLoader(),
            new Class<?>[] {ISecurityManager.class},
            (proxy, method, args) -> {
                if ("getUserRegistry".equals(method.getName()))
                    return registry;
                if ("getUserInfo".equals(method.getName()))
                    return registry.get(args[0]);
                if ("isAccessControlEnabled".equals(method.getName()))
                    return true;
                return null;
            });
        return new BasicSessionAuthenticator(
            config,
            null,
            securityManager,
            storePath,
            LoggerFactory.getLogger(BasicSessionAuthenticatorTest.class));
    }


    private static final class InMemoryUserRegistry extends ConcurrentSkipListMap<String, IUserInfo>
            implements IUserRegistry
    {
        void addAdmin(String username, String plainPassword)
        {
            UserConfig u = new UserConfig();
            u.userID = username;
            u.name = "Administrator";
            u.password = PasswordHasher.hashPassword(plainPassword);
            u.roles.add("admin");
            put(username, u);
        }

        @Override
        public void addAllowPermissions(String id, Collection<IPermissionPath> permissions) {}

        @Override
        public void addDenyPermissions(String id, Collection<IPermissionPath> permissions) {}

        @Override
        public void removeAllowPermissions(String id, Collection<IPermissionPath> permissions) {}

        @Override
        public void removeDenyPermissions(String id, Collection<IPermissionPath> permissions) {}
    }


    private static HttpServletRequest createJsonRequest(
            String method,
            String path,
            String jsonBody,
            Cookie[] cookies,
            String host)
    {
        byte[] bytes = (jsonBody == null ? "" : jsonBody).getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Accept", "application/json");
        headers.put("Host", host);
        headers.put("Origin", "https://" + host);
        headers.put("Sec-Fetch-Site", "same-origin");
        return createRequestWithBody(method, path, Map.of(), cookies, headers, bytes);
    }


    private static HttpServletRequest createRequest(
            String method,
            String path,
            Map<String, String> params,
            Cookie[] cookies,
            Map<String, String> headers)
    {
        return createRequestWithBody(method, path, params, cookies, headers, new byte[0]);
    }


    private static HttpServletRequest createRequestWithBody(
            String method,
            String path,
            Map<String, String> params,
            Cookie[] cookies,
            Map<String, String> headers,
            byte[] bodyBytes)
    {
        Map<String, Object> attributes = new HashMap<>();
        return (HttpServletRequest) Proxy.newProxyInstance(
            HttpServletRequest.class.getClassLoader(),
            new Class<?>[] {HttpServletRequest.class},
            (proxy, m, args) -> {
                switch (m.getName())
                {
                    case "getAttribute":
                        return attributes.get(args[0]);
                    case "setAttribute":
                        attributes.put((String) args[0], args[1]);
                        return null;
                    case "removeAttribute":
                        attributes.remove(args[0]);
                        return null;
                    case "getMethod":
                        return method;
                    case "getContextPath":
                        return "";
                    case "getServletPath":
                    case "getRequestURI":
                        return path;
                    case "getScheme":
                        return "https";
                    case "getServerName":
                        return headers.getOrDefault("Host", "portal.example.test");
                    case "getServerPort":
                        return 443;
                    case "getRemoteAddr":
                        return "127.0.0.1";
                    case "getParameter":
                        return params.get(args[0]);
                    case "getCookies":
                        return cookies;
                    case "getHeader": {
                        String key = (String) args[0];
                        for (Map.Entry<String, String> e : headers.entrySet()) {
                            if (e.getKey().equalsIgnoreCase(key))
                                return e.getValue();
                        }
                        return null;
                    }
                    case "getInputStream": {
                        ByteArrayInputStream bais = new ByteArrayInputStream(bodyBytes);
                        return new ServletInputStream() {
                            @Override public boolean isFinished() { return bais.available() == 0; }
                            @Override public boolean isReady() { return true; }
                            @Override public void setReadListener(ReadListener readListener) {}
                            @Override public int read() { return bais.read(); }
                        };
                    }
                    default:
                        return null;
                }
            });
    }


    private static final class ResponseCapture
    {
        int status = 200;
        String redirectLocation;
        final Map<String, String> headers = new HashMap<>();
        final List<String> setCookies = new ArrayList<>();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        HttpServletResponse proxy()
        {
            ServletOutputStream servletOut = new ServletOutputStream()
            {
                @Override
                public boolean isReady() { return true; }

                @Override
                public void setWriteListener(WriteListener writeListener) {}

                @Override
                public void write(int b) { out.write(b); }
            };

            return (HttpServletResponse) Proxy.newProxyInstance(
                HttpServletResponse.class.getClassLoader(),
                new Class<?>[] {HttpServletResponse.class},
                (p, m, args) -> {
                    switch (m.getName())
                    {
                        case "setStatus":
                            status = (Integer) args[0];
                            return null;
                        case "sendError":
                            status = (Integer) args[0];
                            return null;
                        case "sendRedirect":
                            status = 302;
                            redirectLocation = (String) args[0];
                            return null;
                        case "setHeader":
                            headers.put((String) args[0], (String) args[1]);
                            return null;
                        case "addHeader":
                            if ("Set-Cookie".equalsIgnoreCase((String) args[0]))
                                setCookies.add((String) args[1]);
                            headers.put((String) args[0], (String) args[1]);
                            return null;
                        case "getOutputStream":
                            return servletOut;
                        case "encodeRedirectURL":
                            return args[0];
                        default:
                            return null;
                    }
                });
        }

        String bodyUtf8()
        {
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    @Test
    public void allFourServerRenderedAuthPagesSupportDarkModeAndStrictCspWithoutInlineScripts() throws Exception
    {
        Path storePath = tempFolder.newFile("auth-dark-mode-users.json").toPath();
        Files.deleteIfExists(storePath);
        BasicSessionConfig cfg = new BasicSessionConfig();
        cfg.allowKeepSignedIn = true;
        org.slf4j.Logger log = LoggerFactory.getLogger(BasicSessionAuthenticatorTest.class);
        OscarIdentityStore store = new OscarIdentityStore(null, null, storePath, true, log);
        SessionLifecycleHelper sessionHelper = new SessionLifecycleHelper(cfg, null, store, log);
        SessionLoginHtmlRenderer renderer = new SessionLoginHtmlRenderer(cfg, store, sessionHelper);

        HttpServletRequest getReq = (HttpServletRequest) Proxy.newProxyInstance(
            HttpServletRequest.class.getClassLoader(),
            new Class<?>[] {HttpServletRequest.class},
            (p, m, a) -> switch (m.getName()) {
                case "getMethod" -> "GET";
                case "getHeader" -> null;
                case "getCookies" -> null;
                default -> null;
            });

        // 1. Login page
        ResponseCapture loginResp = new ResponseCapture();
        renderer.renderLoginWithStatus(loginResp.proxy(), 200, null, "/", "en");

        // 2. Password change page
        ResponseCapture pwResp = new ResponseCapture();
        renderer.renderPasswordChange(pwResp.proxy(), 200, null, "/",
            SessionLoginHtmlRenderer.LoginCopy.forLanguage("en"), true);

        // 3. Enrollment page (valid + invalid invite)
        OscarIdentityStore.UserProfileRecord profile = new OscarIdentityStore.UserProfileRecord();
        profile.userId = "op1";
        profile.displayName = "Operator One";
        profile.allowedViews = List.of("gate-a");
        ResponseCapture enrollValidResp = new ResponseCapture();
        renderer.renderEnrollPage(getReq, enrollValidResp.proxy(), "ValidInviteToken1234", profile, "/", "en", false, null, true);

        ResponseCapture enrollInvalidResp = new ResponseCapture();
        renderer.renderEnrollPage(getReq, enrollInvalidResp.proxy(), "bad", null, "/", "en", false, null, false);

        // 4. No web access page
        ResponseCapture noWebResp = new ResponseCapture();
        renderer.renderNoWebAccess(getReq, noWebResp.proxy(), "mobile-ingest-bot");

        for (ResponseCapture cap : List.of(loginResp, pwResp, enrollValidResp, enrollInvalidResp, noWebResp))
        {
            String html = cap.bodyUtf8();
            assertEquals(SessionLoginHtmlRenderer.LOGIN_CSP, cap.headers.get("Content-Security-Policy"));
            assertTrue("Must declare color-scheme meta tag", html.contains("name=\"color-scheme\""));
            assertTrue("Must include prefers-color-scheme: dark media query",
                html.contains("@media (prefers-color-scheme: dark)"));
            assertTrue("Must support explicit [data-color-scheme=\"dark\"] override",
                html.contains(":root[data-color-scheme=\"dark\"]"));
            assertTrue("Must define CSS custom properties for dark theming",
                html.contains("--bg:#0b1120") && html.contains("--card:#111827"));
            assertTrue("Must load external /login.js script",
                html.contains("<script src=\"/login.js\" defer></script>"));
            // Guard LOGIN_CSP: zero inline <script> tags allowed
            String stripped = html.replace("<script src=\"/login.js\" defer></script>", "");
            assertFalse("Must never emit inline <script> tags under LOGIN_CSP",
                stripped.toLowerCase(java.util.Locale.ROOT).contains("<script"));
        }

        // Verify external /login.js syncs localStorage('oscar-theme-mode') cleanly
        ResponseCapture jsResp = new ResponseCapture();
        renderer.serveLoginScript(getReq, jsResp.proxy());
        String js = jsResp.bodyUtf8();
        assertTrue("login.js must read oscar-theme-mode from localStorage",
            js.contains("oscar-theme-mode") && js.contains("dataset.colorScheme"));
    }

    private static UserConfig snapshotUserConfig(IUserInfo info)
    {
        if (info == null)
            return null;
        UserConfig snap = new UserConfig();
        snap.userID = info.getId();
        snap.name = info.getName();
        snap.password = info.getPassword();
        if (info.getRoles() != null)
            snap.roles.addAll(info.getRoles());
        return snap;
    }

    @Test
    public void basicAuthSingleFlightRejectsConcurrentPasswordRotationDisableAndDeleteDuringPbkdf2() throws Exception
    {
        Path storePath = tempFolder.newFile("basic-auth-race-guard.json").toPath();
        Files.deleteIfExists(storePath);
        final String oldPass = "OldStrongPassword!234";
        final String newPass = "NewStrongPassword!567";
        final java.util.concurrent.atomic.AtomicInteger getUserCalls = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger triggerCall = new java.util.concurrent.atomic.AtomicInteger(4);
        final java.util.concurrent.atomic.AtomicBoolean rotateAfterVerifyLookup = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean disableAfterVerifyLookup = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean deleteAfterVerifyLookup = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean switchSsoAfterVerifyLookup = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicReference<OscarIdentityStore> storeRef = new java.util.concurrent.atomic.AtomicReference<>();

        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");
        UserConfig raceUser = new UserConfig();
        raceUser.userID = "raceuser";
        raceUser.name = "Race User";
        raceUser.password = PasswordHasher.hashPassword(oldPass);
        raceUser.roles.add("operator");
        registry.put("raceuser", raceUser);

        ISecurityManager racingSecurityManager = (ISecurityManager) Proxy.newProxyInstance(
            ISecurityManager.class.getClassLoader(),
            new Class<?>[] {ISecurityManager.class},
            (proxy, method, args) -> {
                if ("getUserRegistry".equals(method.getName()))
                    return registry;
                if ("getUserInfo".equals(method.getName())) {
                    String uid = (String) args[0];
                    // Snapshot BEFORE mutating so verifyLocalCredentialsReturningHash genuinely runs PBKDF2
                    // against the pre-mutation hash and hits post-PBKDF2 revalidation!
                    IUserInfo snapshot = snapshotUserConfig(registry.get(uid));
                    if ("raceuser".equals(uid)) {
                        int call = getUserCalls.incrementAndGet();
                        // Basic Auth sequence:
                        //   Call 1 = resolveUsername
                        //   Call 2 = fast-path cache precheck
                        //   Call 3 = single-flight locked cache precheck
                        //   Call 4 = verifyLocalCredentialsReturningHash lookup (PBKDF2 runs right after!)
                        //   Call 5 = verifyLocalCredentialsReturningHash post-PBKDF2 revalidation
                        if (call == triggerCall.get() && rotateAfterVerifyLookup.compareAndSet(true, false)) {
                            UserConfig rotated = new UserConfig();
                            rotated.userID = "raceuser";
                            rotated.name = "Race User";
                            rotated.password = PasswordHasher.hashPassword(newPass);
                            rotated.roles.add("operator");
                            registry.put("raceuser", rotated);
                        } else if (call == triggerCall.get() && disableAfterVerifyLookup.compareAndSet(true, false)) {
                            OscarIdentityStore st = storeRef.get();
                            if (st != null) {
                                st.updateUser("admin", "raceuser", "Race User", "operator", Boolean.FALSE, null);
                            }
                        } else if (call == triggerCall.get() && deleteAfterVerifyLookup.compareAndSet(true, false)) {
                            registry.remove("raceuser");
                        } else if (call == triggerCall.get() && switchSsoAfterVerifyLookup.compareAndSet(true, false)) {
                            OscarIdentityStore st = storeRef.get();
                            if (st != null) {
                                OscarIdentityStore.UserProfileRecord p = st.ensureProfile("raceuser");
                                p.authSource = "oidc";
                            }
                        }
                    }
                    return snapshot;
                }
                if ("isAccessControlEnabled".equals(method.getName()))
                    return true;
                return null;
            });

        BasicSessionAuthenticator auth = new BasicSessionAuthenticator(
            new BasicSessionConfig(),
            null,
            racingSecurityManager,
            storePath,
            LoggerFactory.getLogger(BasicSessionAuthenticatorTest.class));
        storeRef.set(auth.getIdentityStore());
        auth.setBasicAuthCacheConfigForTesting(() -> 1_000_000L, 30_000L);

        String oldBasic = "Basic " + java.util.Base64.getEncoder()
            .encodeToString(("raceuser:" + oldPass).getBytes(StandardCharsets.UTF_8));
        String newBasic = "Basic " + java.util.Base64.getEncoder()
            .encodeToString(("raceuser:" + newPass).getBytes(StandardCharsets.UTF_8));

        // Scenario 1: Password rotates mid-PBKDF2 -> in-flight old-password request MUST fail closed (401)
        // AND must NOT poison the 30s cache with oldPass under H_new!
        triggerCall.set(4);
        rotateAfterVerifyLookup.set(true);
        getUserCalls.set(0);
        ResponseCapture raceResp1 = new ResponseCapture();
        Authentication raceAuth1 = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", oldBasic)),
            raceResp1.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, raceAuth1);
        assertEquals(401, raceResp1.status);
        assertTrue("Rotation race must reach post-PBKDF2 revalidation (calls>=5, got " + getUserCalls.get() + ")",
            getUserCalls.get() >= 5);
        assertEquals("Revoked password must never populate Basic Auth cache", 0, auth.getBasicAuthCacheSizeForTesting());

        // Subsequent request with oldPass must STILL fail (401)
        ResponseCapture oldAfterRotate = new ResponseCapture();
        assertEquals(Authentication.SEND_FAILURE, auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", oldBasic)),
            oldAfterRotate.proxy(), true));
        assertEquals(401, oldAfterRotate.status);

        // New password succeeds normally
        ResponseCapture newOk = new ResponseCapture();
        assertTrue(auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", newBasic)),
            newOk.proxy(), true) instanceof Authentication.User);

        // Scenario 2: Account disabled mid-PBKDF2 -> MUST fail closed (401) and leave cache empty
        auth.setBasicAuthCacheConfigForTesting(() -> 2_000_000L, 30_000L);
        triggerCall.set(4);
        disableAfterVerifyLookup.set(true);
        getUserCalls.set(0);
        ResponseCapture raceResp2 = new ResponseCapture();
        Authentication raceAuth2 = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", newBasic)),
            raceResp2.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, raceAuth2);
        assertEquals(401, raceResp2.status);
        assertTrue("Disable race must reach post-PBKDF2 revalidation (calls>=5, got " + getUserCalls.get() + ")",
            getUserCalls.get() >= 5);
        assertEquals("Disabled user must never populate Basic Auth cache", 0, auth.getBasicAuthCacheSizeForTesting());

        // Record stateless auth on disabled user must be a no-op (lastLoginAt unchanged)
        long disabledLastLoginBefore = auth.getIdentityStore().getProfile("raceuser").lastLoginAt;
        auth.getIdentityStore().recordStatelessAuthSuccess("127.0.0.1", "raceuser");
        assertEquals(disabledLastLoginBefore, auth.getIdentityStore().getProfile("raceuser").lastLoginAt);

        // Scenario 3: External-SSO switch mid-PBKDF2 -> MUST fail closed (401)
        auth.getIdentityStore().updateUser("admin", "raceuser", "Race User", "operator", Boolean.TRUE, null);
        auth.setBasicAuthCacheConfigForTesting(() -> 3_000_000L, 30_000L);
        triggerCall.set(4);
        switchSsoAfterVerifyLookup.set(true);
        getUserCalls.set(0);
        ResponseCapture raceRespSso = new ResponseCapture();
        Authentication raceAuthSso = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", newBasic)),
            raceRespSso.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, raceAuthSso);
        assertEquals(401, raceRespSso.status);
        assertTrue("SSO-switch race must reach post-PBKDF2 revalidation (calls>=5, got " + getUserCalls.get() + ")",
            getUserCalls.get() >= 5);
        assertEquals(0, auth.getBasicAuthCacheSizeForTesting());
        auth.getIdentityStore().ensureProfile("raceuser").authSource = "local";

        // Scenario 4: Form POST /login concurrent disable mid-PBKDF2 -> MUST fail closed (no session minted)
        // Form login sequence: Call 1 = resolveUsername, Call 2 = verifyLocalCredentialsReturningHash lookup
        triggerCall.set(2);
        disableAfterVerifyLookup.set(true);
        getUserCalls.set(0);
        ResponseCapture formRaceResp = new ResponseCapture();
        auth.validateRequest(
            createRequest("POST", "/login", Map.of("username", "raceuser", "password", newPass, "continue", "/"),
                null, Map.of("Host", "portal.example.test")),
            formRaceResp.proxy(), true);
        assertTrue("Form login disable race must reach post-PBKDF2 revalidation (calls>=3, got " + getUserCalls.get() + ")",
            getUserCalls.get() >= 3);
        assertTrue("Form login disabled mid-PBKDF2 must not mint OSCAR_SESSION cookie",
            formRaceResp.setCookies.stream().noneMatch(c -> c.startsWith("OSCAR_SESSION=")));

        // Re-enable user and test Scenario 5: Account deleted mid-PBKDF2 -> MUST fail closed (401)
        // and recordStatelessAuthSuccess must not resurrect deleted profile
        auth.getIdentityStore().updateUser("admin", "raceuser", "Race User", "operator", Boolean.TRUE, null);
        auth.setBasicAuthCacheConfigForTesting(() -> 4_000_000L, 30_000L);
        triggerCall.set(4);
        deleteAfterVerifyLookup.set(true);
        getUserCalls.set(0);
        ResponseCapture raceResp3 = new ResponseCapture();
        Authentication raceAuth3 = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", newBasic)),
            raceResp3.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, raceAuth3);
        assertEquals(401, raceResp3.status);
        assertTrue("Delete race must reach post-PBKDF2 revalidation (calls>=5, got " + getUserCalls.get() + ")",
            getUserCalls.get() >= 5);
        assertEquals("Deleted user must never populate Basic Auth cache", 0, auth.getBasicAuthCacheSizeForTesting());
    }

    @Test
    public void legacyPasswordRehashNeverRewritesDisabledOrRotatedRealmPassword() throws Exception
    {
        Path storePath = tempFolder.newFile("legacy-rehash-race-guard.json").toPath();
        Files.deleteIfExists(storePath);
        final String legacyPass = "LegacyStrongPassword!123";
        final String rotatedPass = "RotatedStrongPassword!456";
        final String legacyRotatedPass = "LegacyRotatedPassword!789";
        final java.util.concurrent.atomic.AtomicInteger getUserCalls = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicBoolean disableMidVerify = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean rotateMidVerify = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean rotateToOtherLegacyMidVerify = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicReference<OscarIdentityStore> storeRef = new java.util.concurrent.atomic.AtomicReference<>();

        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addAdmin("admin", "StrongAdminPassword!23");
        UserConfig legacyUser = new UserConfig();
        legacyUser.userID = "legacyop";
        legacyUser.name = "Legacy Operator";
        legacyUser.password = PasswordHasher.hashLegacySha1(legacyPass, 10);
        legacyUser.roles.add("operator");
        registry.put("legacyop", legacyUser);

        ISecurityManager racingSecurityManager = (ISecurityManager) Proxy.newProxyInstance(
            ISecurityManager.class.getClassLoader(),
            new Class<?>[] {ISecurityManager.class},
            (proxy, method, args) -> {
                if ("getUserRegistry".equals(method.getName()))
                    return registry;
                if ("getUserInfo".equals(method.getName())) {
                    String uid = (String) args[0];
                    // Snapshot BEFORE mutating so verifyLocalCredentialsReturningHash genuinely verifies
                    // legacy SHA-1 and invokes upgradePasswordHashIfNeeded(username, password, storedHash)!
                    IUserInfo snapshot = snapshotUserConfig(registry.get(uid));
                    if ("legacyop".equals(uid)) {
                        int call = getUserCalls.incrementAndGet();
                        // Call 1 = resolveUsername, Call 2 = fast-path precheck, Call 3 = locked precheck,
                        // Call 4 = verifyLocalCredentialsReturningHash lookup (legacy verify + upgradePasswordHashIfNeeded run next!),
                        // Call 5 = upgradePasswordHashIfNeeded lookup, Call 6 = post-PBKDF2 revalidation.
                        if (call == 4 && disableMidVerify.compareAndSet(true, false)) {
                            OscarIdentityStore st = storeRef.get();
                            if (st != null) {
                                st.updateUser("admin", "legacyop", "Legacy Operator", "operator", Boolean.FALSE, null);
                            }
                        } else if (call == 4 && rotateMidVerify.compareAndSet(true, false)) {
                            UserConfig rotated = new UserConfig();
                            rotated.userID = "legacyop";
                            rotated.name = "Legacy Operator";
                            rotated.password = PasswordHasher.hashPassword(rotatedPass);
                            rotated.roles.add("operator");
                            registry.put("legacyop", rotated);
                        } else if (call == 4 && rotateToOtherLegacyMidVerify.compareAndSet(true, false)) {
                            UserConfig rotatedLegacy = new UserConfig();
                            rotatedLegacy.userID = "legacyop";
                            rotatedLegacy.name = "Legacy Operator";
                            rotatedLegacy.password = PasswordHasher.hashLegacySha1(legacyRotatedPass, 10);
                            rotatedLegacy.roles.add("operator");
                            registry.put("legacyop", rotatedLegacy);
                        }
                    }
                    return snapshot;
                }
                if ("isAccessControlEnabled".equals(method.getName()))
                    return true;
                return null;
            });

        BasicSessionAuthenticator auth = new BasicSessionAuthenticator(
            new BasicSessionConfig(),
            null,
            racingSecurityManager,
            storePath,
            LoggerFactory.getLogger(BasicSessionAuthenticatorTest.class));
        storeRef.set(auth.getIdentityStore());
        auth.setBasicAuthCacheConfigForTesting(() -> 1_000_000L, 30_000L);

        String legacyBasic = "Basic " + java.util.Base64.getEncoder()
            .encodeToString(("legacyop:" + legacyPass).getBytes(StandardCharsets.UTF_8));

        // Scenario 1: Admin disables legacy-hash user mid-verification (clearing realm password to "")
        // -> upgradePasswordHashIfNeeded MUST NOT write a new PBKDF2 hash over "" (which would unlock MQTT)
        disableMidVerify.set(true);
        getUserCalls.set(0);
        ResponseCapture disableResp = new ResponseCapture();
        Authentication disableAuth = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", legacyBasic)),
            disableResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, disableAuth);
        assertEquals(401, disableResp.status);
        assertTrue("Legacy disable race must execute upgradePasswordHashIfNeeded + post-check (calls>=6, got " + getUserCalls.get() + ")",
            getUserCalls.get() >= 6);
        assertEquals("Disabled user's empty realm password must remain empty (never re-populated by rehash)",
            "", registry.get("legacyop").getPassword());
        assertEquals(0, auth.getBasicAuthCacheSizeForTesting());

        // Scenario 2: Re-enable with legacy hash and concurrently rotate to a new SHA-256 password mid-verification
        // -> upgradePasswordHashIfNeeded MUST NOT overwrite the rotated password hash with the old password
        auth.getIdentityStore().updateUser("admin", "legacyop", "Legacy Operator", "operator", Boolean.TRUE, null);
        ((UserConfig) registry.get("legacyop")).password = PasswordHasher.hashLegacySha1(legacyPass, 10);
        auth.setBasicAuthCacheConfigForTesting(() -> 2_000_000L, 30_000L);
        rotateMidVerify.set(true);
        getUserCalls.set(0);
        ResponseCapture rotateResp = new ResponseCapture();
        Authentication rotateAuth = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", legacyBasic)),
            rotateResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, rotateAuth);
        assertEquals(401, rotateResp.status);
        assertTrue("Legacy SHA-256 rotation race must execute upgradePasswordHashIfNeeded + post-check (calls>=6, got " + getUserCalls.get() + ")",
            getUserCalls.get() >= 6);
        assertTrue("Rotated password hash must remain intact",
            PasswordHasher.verifyPassword(registry.get("legacyop").getPassword(), rotatedPass));
        assertFalse("Old password must not overwrite rotated hash",
            PasswordHasher.verifyPassword(registry.get("legacyop").getPassword(), legacyPass));
        assertEquals(0, auth.getBasicAuthCacheSizeForTesting());

        // Scenario 3: Concurrently rotate from one legacy SHA-1 hash to a DIFFERENT legacy SHA-1 hash mid-verification
        // -> directly exercises expectedStoredHash compare-and-swap inside upgradePasswordHashIfNeeded!
        ((UserConfig) registry.get("legacyop")).password = PasswordHasher.hashLegacySha1(legacyPass, 10);
        auth.setBasicAuthCacheConfigForTesting(() -> 3_000_000L, 30_000L);
        rotateToOtherLegacyMidVerify.set(true);
        getUserCalls.set(0);
        ResponseCapture legacyCasResp = new ResponseCapture();
        Authentication legacyCasAuth = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", legacyBasic)),
            legacyCasResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, legacyCasAuth);
        assertEquals(401, legacyCasResp.status);
        assertTrue("Legacy-to-legacy CAS race must execute upgradePasswordHashIfNeeded + post-check (calls>=6, got " + getUserCalls.get() + ")",
            getUserCalls.get() >= 6);
        assertTrue("Rotated legacy hash must remain intact under expectedStoredHash CAS",
            PasswordHasher.verifyPassword(registry.get("legacyop").getPassword(), legacyRotatedPass));
        assertFalse("Old legacy password must not overwrite rotated legacy hash",
            PasswordHasher.verifyPassword(registry.get("legacyop").getPassword(), legacyPass));
        assertEquals(0, auth.getBasicAuthCacheSizeForTesting());
    }
}
