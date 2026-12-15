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

        // 1. First cookieless Basic Auth request runs full PBKDF2 verification and creates 1 session cookie.
        ResponseCapture firstResp = new ResponseCapture();
        Authentication firstAuth = auth.validateRequest(
            createRequest("GET", "/sensorhub/api/systems", Map.of(), null, Map.of("Authorization", goodHeader)),
            firstResp.proxy(), true);
        assertTrue(firstAuth instanceof Authentication.User);
        assertEquals(1L, auth.getBasicAuthFullVerificationsForTesting());
        assertEquals(0L, auth.getBasicAuthCacheHitsForTesting());
        assertEquals(1, firstResp.setCookies.size());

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
}
