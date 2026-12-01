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

package org.sensorhub.impl.security.session;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Principal;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListMap;
import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.eclipse.jetty.security.Authenticator;
import org.eclipse.jetty.security.IdentityService;
import org.eclipse.jetty.security.LoginService;
import org.eclipse.jetty.server.Authentication;
import org.eclipse.jetty.server.UserIdentity;
import org.eclipse.jetty.util.security.Credential;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.security.IPermissionPath;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.api.security.IUserRegistry;
import org.sensorhub.impl.security.BasicSecurityRealmConfig.UserConfig;
import org.slf4j.LoggerFactory;

public class SecurityHardeningSessionTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void c1NeverDelegatesPasswordAuthToLoginServiceCnBypass() throws Exception {
        Path storePath = tempFolder.newFile("c1-identity.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addUser("admin", "StrongAdminPassword!23", "admin");

        BasicSessionAuthenticator auth = createAuthenticator(new BasicSessionConfig(), storePath, registry);

        // Install a deliberately vulnerable LoginService that accepts any "CN=" username without checking password
        LoginService vulnerableCnLoginService = new LoginService() {
            @Override public String getName() { return "vuln"; }
            @Override public UserIdentity login(String username, Object credentials, javax.servlet.ServletRequest request) {
                if (username != null && username.startsWith("CN=")) {
                    return (UserIdentity) Proxy.newProxyInstance(
                            UserIdentity.class.getClassLoader(),
                            new Class<?>[]{UserIdentity.class},
                            (p, m, a) -> switch (m.getName()) {
                                case "getUserPrincipal" -> (Principal) () -> "admin";
                                case "isUserInRole" -> true;
                                default -> null;
                            });
                }
                return null;
            }
            @Override public boolean validate(UserIdentity user) { return true; }
            @Override public IdentityService getIdentityService() { return null; }
            @Override public void setIdentityService(IdentityService service) {}
            @Override public void logout(UserIdentity user) {}
        };
        IdentityService idSvc = new org.eclipse.jetty.security.DefaultIdentityService();
        Authenticator.AuthConfiguration authCfg = (Authenticator.AuthConfiguration) Proxy.newProxyInstance(
                Authenticator.AuthConfiguration.class.getClassLoader(),
                new Class<?>[]{Authenticator.AuthConfiguration.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getLoginService" -> vulnerableCnLoginService;
                    case "getIdentityService" -> idSvc;
                    case "isSessionRenewedOnAuthentication" -> false;
                    default -> null;
                });
        auth.setConfiguration(authCfg);

        // 1. Form login with CN=admin must fail with 401
        ResponseCapture formResp = new ResponseCapture();
        auth.validateRequest(createRequest(
                "POST", "/login",
                Map.of("username", "CN=admin", "password", "anything"),
                null, Map.of("Host", "portal.example.test")), formResp.proxy(), true);
        assertEquals(401, formResp.status);
        assertTrue(formResp.setCookies.isEmpty());

        // 2. Basic Auth with CN=admin must fail with 401
        String cnBasic = "Basic " + Base64.getEncoder()
                .encodeToString("CN=admin:wrongpass".getBytes(StandardCharsets.UTF_8));
        ResponseCapture basicResp = new ResponseCapture();
        Authentication basicAuth = auth.validateRequest(createRequest(
                "GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", cnBasic)), basicResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, basicAuth);
        assertEquals(401, basicResp.status);
    }

    @Test
    public void h1EnforcesCurrentPasswordCsrfAndBlocksExternalSsoPasswordCreation() throws Exception {
        Path storePath = tempFolder.newFile("h1-identity.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addUser("admin", "InitialAdminPassword!23", "admin");

        BasicSessionConfig cfg = new BasicSessionConfig();
        cfg.trustedTunnelSsoEnabled = true;
        cfg.trustedTunnelSharedSecret = "TunnelSharedSecretKey_987654";
        cfg.oidcAdminGroup = "oscar-admins";
        BasicSessionAuthenticator auth = createAuthenticator(cfg, storePath, registry);

        Cookie adminCookie = signIn(auth, "admin", "InitialAdminPassword!23");

        // 1. POST /login/password-change without currentPassword when mustChangePassword=false -> 403
        ResponseCapture noCurrentResp = new ResponseCapture();
        auth.validateRequest(createRequest(
                "POST", "/login/password-change",
                Map.of("newPassword", "AttackerNewPassword!99", "confirmPassword", "AttackerNewPassword!99"),
                new Cookie[]{adminCookie},
                Map.of("Host", "portal.example.test", "Origin", "https://portal.example.test")),
                noCurrentResp.proxy(), true);
        assertEquals(403, noCurrentResp.status);
        assertTrue(PasswordHasher.verifyPassword(registry.get("admin").getPassword(), "InitialAdminPassword!23"));

        // 2. Cross-origin Origin / Origin: null / Sec-Fetch-Site: cross-site / missing origin header -> 403
        for (Map<String, String> badHeaders : List.of(
                Map.of("Host", "portal.example.test", "Origin", "https://evil.example.net"),
                Map.of("Host", "portal.example.test", "Origin", "null"),
                Map.of("Host", "portal.example.test", "Sec-Fetch-Site", "cross-site"),
                Map.of("Host", "portal.example.test"))) {
            ResponseCapture csrfResp = new ResponseCapture();
            auth.validateRequest(createRequest(
                    "POST", "/login/password-change",
                    Map.of("currentPassword", "InitialAdminPassword!23",
                           "newPassword", "CrossSitePassword!99",
                           "confirmPassword", "CrossSitePassword!99"),
                    new Cookie[]{adminCookie}, badHeaders), csrfResp.proxy(), true);
            assertEquals("Expected 403 for headers " + badHeaders, 403, csrfResp.status);
        }

        // 3. Valid currentPassword + same-origin Origin succeeds on /login/password-change
        ResponseCapture goodFormResp = new ResponseCapture();
        auth.validateRequest(createRequest(
                "POST", "/login/password-change",
                Map.of("currentPassword", "InitialAdminPassword!23",
                       "newPassword", "RotatedAdminPassword!99",
                       "confirmPassword", "RotatedAdminPassword!99",
                       "continue", "/"),
                new Cookie[]{adminCookie},
                Map.of("Host", "portal.example.test", "Origin", "https://portal.example.test")),
                goodFormResp.proxy(), true);
        assertEquals(302, goodFormResp.status);
        assertTrue(PasswordHasher.verifyPassword(registry.get("admin").getPassword(), "RotatedAdminPassword!99"));

        // 4. JSON /sensorhub/session/account/password rejects Origin: null and wrong currentPassword
        ResponseCapture nullOriginJson = new ResponseCapture();
        auth.validateRequest(createRequestWithBody(
                "POST", "/sensorhub/session/account/password", Map.of(), new Cookie[]{adminCookie},
                Map.of("Host", "portal.example.test", "Content-Type", "application/json", "Origin", "null"),
                "{\"currentPassword\":\"RotatedAdminPassword!99\",\"newPassword\":\"AnotherPassword!2026\"}".getBytes(StandardCharsets.UTF_8)),
                nullOriginJson.proxy(), true);
        assertEquals(403, nullOriginJson.status);

        // 5. External SSO (tunnel) user is blocked (403) from creating a local password on BOTH endpoints
        ResponseCapture ssoLogin = new ResponseCapture();
        auth.validateRequest(createRequest(
                "GET", "/sensorhub/session", Map.of(), null,
                Map.of("Host", "portal.example.test",
                       "X-Oscar-Tunnel-Secret", "TunnelSharedSecretKey_987654",
                       "X-Authentik-Username", "sso.operator",
                       "X-Authentik-Groups", "oscar-admins")),
                ssoLogin.proxy(), true);
        assertEquals(200, ssoLogin.status);
        Cookie ssoCookie = new Cookie("OSCAR_SESSION", extractCookieValue(ssoLogin.setCookies.get(0), "OSCAR_SESSION"));

        ResponseCapture ssoFormPw = new ResponseCapture();
        auth.validateRequest(createRequest(
                "POST", "/login/password-change",
                Map.of("newPassword", "PersistentBackdoor!2026", "confirmPassword", "PersistentBackdoor!2026"),
                new Cookie[]{ssoCookie},
                Map.of("Host", "portal.example.test", "Origin", "https://portal.example.test")),
                ssoFormPw.proxy(), true);
        assertEquals(403, ssoFormPw.status);

        ResponseCapture ssoApiPw = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
                "POST", "/sensorhub/session/account/password",
                "{\"currentPassword\":\"anything\",\"newPassword\":\"PersistentBackdoor!2026\"}",
                new Cookie[]{ssoCookie}, "portal.example.test"),
                ssoApiPw.proxy(), true);
        assertEquals(403, ssoApiPw.status);
    }

    @Test
    public void h3RejectsExternalSsoCollisionWithLocalAccountCaseInsensitively() throws Exception {
        Path storePath = tempFolder.newFile("h3-identity.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addUser("admin", "LocalAdminPassword!23", "admin");

        BasicSessionConfig cfg = new BasicSessionConfig();
        cfg.trustedTunnelSsoEnabled = true;
        cfg.trustedTunnelSharedSecret = "TunnelSharedSecretKey_123456";
        cfg.trustedTunnelAutoProvisionViewer = true;
        BasicSessionAuthenticator auth = createAuthenticator(cfg, storePath, registry);

        // Case-insensitive collision ("Admin" vs local "admin") rejected with 403 even with no groups
        ResponseCapture tunnelCollision = new ResponseCapture();
        Authentication res = auth.validateRequest(createRequest(
                "GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test",
                       "X-Oscar-Tunnel-Secret", "TunnelSharedSecretKey_123456",
                       "X-Authentik-Username", "Admin")),
                tunnelCollision.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, res);
        assertEquals(403, tunnelCollision.status);

        // OIDC provisioning directly rejects local account collision with LocalAccountCollisionException
        try {
            auth.getIdentityStore().provisionOrSyncExternalUser("admin", "Fake Admin", "viewer", "oidc");
            fail("Expected LocalAccountCollisionException");
        } catch (OscarIdentityStore.LocalAccountCollisionException expected) {
            assertTrue(expected.getMessage().contains("collides"));
        }
    }

    @Test
    public void h5BlocksFederationServiceUsersOutsideBearerAndPurgesRealmOnDisableOrExpiry() throws Exception {
        Path storePath = tempFolder.newFile("h5-identity.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addUser("admin", "StrongAdminPassword!23", "admin");

        BasicSessionAuthenticator auth = createAuthenticator(new BasicSessionConfig(), storePath, registry);
        OscarIdentityStore.CreatedFederationToken created = auth.getIdentityStore()
                .createFederationToken("Partner Site", "viewer", 30, "admin");
        String svcUser = created.metadata().serviceUserId;
        String rawToken = created.rawToken();
        assertNotNull(registry.get(svcUser));
        assertFalse("Realm password must NOT match raw federation token",
                PasswordHasher.verifyPassword(registry.get(svcUser).getPassword(), rawToken));

        // 1. svc-fed-* blocked on Basic Auth and /login form even while token is active
        String basicHdr = "Basic " + Base64.getEncoder()
                .encodeToString((svcUser + ":" + rawToken).getBytes(StandardCharsets.UTF_8));
        ResponseCapture basicResp = new ResponseCapture();
        Authentication basicAuth = auth.validateRequest(createRequest(
                "GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", basicHdr)), basicResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, basicAuth);
        assertEquals(401, basicResp.status);

        ResponseCapture formResp = new ResponseCapture();
        auth.validateRequest(createRequest(
                "POST", "/login", Map.of("username", svcUser, "password", rawToken),
                null, Map.of("Host", "portal.example.test")), formResp.proxy(), true);
        assertEquals(401, formResp.status);
        assertTrue(formResp.setCookies.isEmpty());

        // 2. Disabling token immediately removes svc-fed-* from BasicSecurityRealm and rejects Bearer auth
        assertTrue(auth.getIdentityStore().setFederationTokenEnabled(created.metadata().id, false));
        assertNull("Disabled federation token must remove realm entry", registry.get(svcUser));
        assertNull(auth.getIdentityStore().authenticateFederationToken(rawToken));

        // 3. Re-enabling then expiring purges realm entry immediately on next auth check
        assertTrue(auth.getIdentityStore().setFederationTokenEnabled(created.metadata().id, true));
        assertNotNull(registry.get(svcUser));
        created.metadata().expiresAt = System.currentTimeMillis() - 1_000L;
        assertNull(auth.getIdentityStore().authenticateFederationToken(rawToken));
        assertNull("Expired federation token must purge realm entry", registry.get(svcUser));
    }

    @Test
    public void m3EnforcesMustChangePasswordAcrossSessionAdminAndBasicAuth() throws Exception {
        Path storePath = tempFolder.newFile("m3-identity.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        registry.addUser("admin", "StrongAdminPassword!23", "admin");

        BasicSessionAuthenticator auth = createAuthenticator(new BasicSessionConfig(), storePath, registry);
        OscarIdentityStore.CreatedOrResetUserResult tempAdmin = auth.getIdentityStore()
                .createUser("temp.admin", "Temp Admin", "admin", List.of(), "TempAdminPassword!23", true);
        assertTrue(tempAdmin.profile().mustChangePassword);

        // 1. HTTP Basic Auth is blocked with 403 while mustChangePassword=true
        String basicHdr = "Basic " + Base64.getEncoder()
                .encodeToString("temp.admin:TempAdminPassword!23".getBytes(StandardCharsets.UTF_8));
        ResponseCapture basicResp = new ResponseCapture();
        Authentication basicRes = auth.validateRequest(createRequest(
                "GET", "/sensorhub/api/systems", Map.of(), null,
                Map.of("Host", "portal.example.test", "Authorization", basicHdr)), basicResp.proxy(), true);
        assertEquals(Authentication.SEND_FAILURE, basicRes);
        assertEquals(403, basicResp.status);

        // 2. Form sign-in creates session and redirects to /login/password-change
        ResponseCapture loginResp = new ResponseCapture();
        auth.validateRequest(createRequest(
                "POST", "/login", Map.of("username", "temp.admin", "password", "TempAdminPassword!23"),
                null, Map.of("Host", "portal.example.test")), loginResp.proxy(), true);
        assertEquals(302, loginResp.status);
        assertTrue(loginResp.redirectLocation.startsWith("/login/password-change"));
        Cookie tempCookie = new Cookie("OSCAR_SESSION", extractCookieValue(loginResp.setCookies.get(0), "OSCAR_SESSION"));

        // 3. GET /sensorhub/session is still allowed so Viewer learns mustChangePassword=true
        ResponseCapture sessResp = new ResponseCapture();
        auth.validateRequest(createRequest(
                "GET", "/sensorhub/session", Map.of(), new Cookie[]{tempCookie},
                Map.of("Host", "portal.example.test")), sessResp.proxy(), true);
        assertEquals(200, sessResp.status);
        assertTrue(JsonParser.parseString(sessResp.bodyUtf8()).getAsJsonObject().get("mustChangePassword").getAsBoolean());

        // 4. /sensorhub/session/admin/* and /sensorhub/session/account/passkeys are BLOCKED (403)
        ResponseCapture adminBlocked = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
                "GET", "/sensorhub/session/admin/overview", "", new Cookie[]{tempCookie}, "portal.example.test"),
                adminBlocked.proxy(), true);
        assertEquals(403, adminBlocked.status);

        ResponseCapture passkeyBlocked = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
                "GET", "/sensorhub/session/account/passkeys", "", new Cookie[]{tempCookie}, "portal.example.test"),
                passkeyBlocked.proxy(), true);
        assertEquals(403, passkeyBlocked.status);

        // 5. Rotating password via POST /sensorhub/session/account/password clears gate
        ResponseCapture rotateResp = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
                "POST", "/sensorhub/session/account/password",
                "{\"currentPassword\":\"TempAdminPassword!23\",\"newPassword\":\"PermanentAdminPass!2026\"}",
                new Cookie[]{tempCookie}, "portal.example.test"), rotateResp.proxy(), true);
        assertEquals(200, rotateResp.status);

        // 6. Now /sensorhub/session/admin/overview succeeds
        ResponseCapture adminAllowed = new ResponseCapture();
        auth.validateRequest(createJsonRequest(
                "GET", "/sensorhub/session/admin/overview", "", new Cookie[]{tempCookie}, "portal.example.test"),
                adminAllowed.proxy(), true);
        assertEquals(200, adminAllowed.status);
    }

    @Test
    public void m8HashesWithPbkdf2Sha256At310kAndAutoUpgradesLegacySha1OnLogin() throws Exception {
        String sha256Hash = PasswordHasher.hashPassword("ModernOscarPassword!2026");
        assertTrue(sha256Hash.startsWith("PBKDF2WithHmacSHA256:310000:"));
        assertFalse(PasswordHasher.needsRehash(sha256Hash));
        assertTrue(PasswordHasher.verifyPassword(sha256Hash, "ModernOscarPassword!2026"));
        assertFalse(PasswordHasher.verifyPassword(sha256Hash, "WrongPassword!2026"));

        // Jetty Credential.getCredential discovers Pbkdf2Sha256CredentialProvider via ServiceLoader
        Credential jettyCred = Credential.getCredential(sha256Hash);
        assertNotNull(jettyCred);
        assertTrue(jettyCred.check("ModernOscarPassword!2026"));
        assertTrue(jettyCred.check("ModernOscarPassword!2026".toCharArray()));
        assertFalse(jettyCred.check("WrongPassword!2026"));

        // Legacy PBKDF2WithHmacSHA1 hash verifies transparently, flags needsRehash=true, and upgrades on login
        String legacySha1Hash = PasswordHasher.hashLegacySha1("LegacyOscarPassword!2025", 16);
        assertTrue(legacySha1Hash.startsWith("PBKDF2WithHmacSHA1:16:"));
        assertTrue(PasswordHasher.needsRehash(legacySha1Hash));
        assertTrue(PasswordHasher.verifyPassword(legacySha1Hash, "LegacyOscarPassword!2025"));

        Path storePath = tempFolder.newFile("m8-rehash.json").toPath();
        Files.deleteIfExists(storePath);
        InMemoryUserRegistry registry = new InMemoryUserRegistry();
        UserConfig legacyUser = new UserConfig();
        legacyUser.userID = "legacy_op";
        legacyUser.name = "Legacy Operator";
        legacyUser.password = legacySha1Hash;
        legacyUser.roles.add("operator");
        registry.put("legacy_op", legacyUser);

        BasicSessionAuthenticator auth = createAuthenticator(new BasicSessionConfig(), storePath, registry);
        ResponseCapture loginResp = new ResponseCapture();
        auth.validateRequest(createRequest(
                "POST", "/login",
                Map.of("username", "legacy_op", "password", "LegacyOscarPassword!2025"),
                null, Map.of("Host", "portal.example.test")), loginResp.proxy(), true);
        assertEquals(302, loginResp.status);

        String upgradedHash = registry.get("legacy_op").getPassword();
        assertTrue("Expected transparent auto-upgrade to PBKDF2WithHmacSHA256:310000",
                upgradedHash.startsWith("PBKDF2WithHmacSHA256:310000:"));
        assertFalse(PasswordHasher.needsRehash(upgradedHash));
        assertTrue(PasswordHasher.verifyPassword(upgradedHash, "LegacyOscarPassword!2025"));
    }

    @Test
    public void webAuthnCloneCheckRejectsZeroSignCountAfterNonZero() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();
        byte[] coseKey = WebAuthnCodecTest.buildEc2CosePublicKey((ECPublicKey) kp.getPublic());
        String challenge = PasswordHasher.randomBase64Url(32);
        byte[] clientBytes = ("{\"type\":\"webauthn.get\",\"challenge\":\"" + challenge
                + "\",\"origin\":\"https://portal.example.test\"}").getBytes(StandardCharsets.UTF_8);
        // Hardware key previously had storedSignCount = 5; cloned authenticator sends signCount = 0
        byte[] authDataZero = WebAuthnCodecTest.buildAuthData("portal.example.test", (byte) 0x05, 0L, null, null, null);
        byte[] clientHash = PasswordHasher.sha256(clientBytes);
        byte[] signed = new byte[authDataZero.length + clientHash.length];
        System.arraycopy(authDataZero, 0, signed, 0, authDataZero.length);
        System.arraycopy(clientHash, 0, signed, authDataZero.length, clientHash.length);
        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(kp.getPrivate());
        sig.update(signed);
        byte[] sigBytes = sig.sign();

        try {
            WebAuthnCodec.verifyAssertion(
                    PasswordHasher.encodeBase64Url(clientBytes),
                    PasswordHasher.encodeBase64Url(authDataZero),
                    PasswordHasher.encodeBase64Url(sigBytes),
                    PasswordHasher.encodeBase64Url(coseKey),
                    5L,
                    challenge,
                    "portal.example.test",
                    Set.of("https://portal.example.test"),
                    false);
            fail("Expected cloned authenticator with signCount=0 after storedSignCount=5 to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("counter"));
        }

        // Synced passkeys (storedSignCount=0 and parsed.signCount=0) remain allowed
        WebAuthnCodec.VerifiedAssertion syncedOk = WebAuthnCodec.verifyAssertion(
                PasswordHasher.encodeBase64Url(clientBytes),
                PasswordHasher.encodeBase64Url(authDataZero),
                PasswordHasher.encodeBase64Url(sigBytes),
                PasswordHasher.encodeBase64Url(coseKey),
                0L,
                challenge,
                "portal.example.test",
                Set.of("https://portal.example.test"),
                false);
        assertEquals(0L, syncedOk.signCount);
    }

    private static Cookie signIn(BasicSessionAuthenticator auth, String username, String password) throws Exception {
        ResponseCapture login = new ResponseCapture();
        auth.validateRequest(createRequest("POST", "/login", Map.of("username", username, "password", password),
                null, Map.of("Host", "portal.example.test")), login.proxy(), true);
        assertEquals(302, login.status);
        return new Cookie("OSCAR_SESSION", extractCookieValue(login.setCookies.get(0), "OSCAR_SESSION"));
    }

    private static String extractCookieValue(String setCookieHeader, String name) {
        String prefix = name + "=";
        int semi = setCookieHeader.indexOf(';');
        return semi >= 0 ? setCookieHeader.substring(prefix.length(), semi) : setCookieHeader.substring(prefix.length());
    }

    private static BasicSessionAuthenticator createAuthenticator(
            BasicSessionConfig config, Path storePath, InMemoryUserRegistry registry) {
        ISecurityManager securityManager = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUserRegistry" -> registry;
                    case "getUserInfo" -> registry.get(args[0]);
                    case "isAccessControlEnabled" -> true;
                    default -> null;
                });
        return new BasicSessionAuthenticator(
                config, null, securityManager, storePath,
                LoggerFactory.getLogger(SecurityHardeningSessionTest.class));
    }

    private static final class InMemoryUserRegistry extends ConcurrentSkipListMap<String, IUserInfo>
            implements IUserRegistry {
        void addUser(String username, String plainPassword, String role) {
            UserConfig u = new UserConfig();
            u.userID = username;
            u.name = username;
            u.password = PasswordHasher.hashPassword(plainPassword);
            u.roles.add(role);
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
        headers.put("X-Requested-With", "XMLHttpRequest");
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
