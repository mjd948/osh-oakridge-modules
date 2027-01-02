/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is GeoRobotix Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2026 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package org.sensorhub.impl.security.session;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import javax.security.auth.x500.X500Principal;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.eclipse.jetty.security.ServerAuthException;
import org.eclipse.jetty.security.UserAuthentication;
import org.eclipse.jetty.security.authentication.LoginAuthenticator;
import org.eclipse.jetty.server.Authentication;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.IPermission;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.security.PermissionRequest;
import org.sensorhub.impl.security.session.OscarIdentityStore.BulkEnrolledUser;
import org.sensorhub.impl.security.session.OscarIdentityStore.BulkEnrollmentOutcome;
import org.sensorhub.impl.security.session.OscarIdentityStore.BulkRowError;
import org.sensorhub.impl.security.session.OscarIdentityStore.BulkUserSpec;
import org.sensorhub.impl.security.session.OscarIdentityStore.CreatedFederationToken;
import org.sensorhub.impl.security.session.OscarIdentityStore.CreatedMobileToken;
import org.sensorhub.impl.security.session.OscarIdentityStore.CreatedOrResetUserResult;
import org.sensorhub.impl.security.session.OscarIdentityStore.FederationTokenRecord;
import org.sensorhub.impl.security.session.OscarIdentityStore.IssuedEnrollmentInvite;
import org.sensorhub.impl.security.session.OscarIdentityStore.MobileTokenRecord;
import org.sensorhub.impl.security.session.OscarIdentityStore.PasskeyRecord;
import org.sensorhub.impl.security.session.OscarIdentityStore.PendingChallenge;
import org.sensorhub.impl.security.session.OscarIdentityStore.PersistedSession;
import org.sensorhub.impl.security.session.OscarIdentityStore.UserProfileRecord;
import org.sensorhub.impl.security.session.SessionLoginHtmlRenderer.LoginCopy;
import org.sensorhub.impl.security.session.TokenAndCredentialAuthenticator.TunnelAuthResult;
import org.slf4j.Logger;

/**
 * Multi-method OSCAR session authenticator supporting:
 * <ul>
 *   <li>Disk-backed opaque sessions ({@code OSCAR_SESSION}) with optional {@code 0}-timeout "stay signed in until logout"</li>
 *   <li>Local PBKDF2 username + password sign-in (offline &amp; phone-free facility ready) with rate limiting</li>
 *   <li>Built-in FIDO2 / WebAuthn Passkeys &amp; Hardware Security Keys (Conditional UI + modal + self-service CRUD)</li>
 *   <li>Optional OpenID Connect (OIDC + PKCE) corporate SSO with automatic local offline fallback</li>
 *   <li>Optional verified Zero Trust tunnel / Authentik forward-auth header SSO ({@code X-Authentik-Username} + shared secret)</li>
 *   <li>Scoped {@code Bearer oscar_fed_...} federation and {@code oscar_mob_...} mobile service tokens</li>
 *   <li>Optional RFC 5424/5425 Syslog-over-TLS SIEM forwarding (disabled by default)</li>
 *   <li>Self-service account/passkey APIs and Administrator Users &amp; Access REST management</li>
 * </ul>
 */
public class BasicSessionAuthenticator extends LoginAuthenticator {

    private static final String AUTH_METHOD = TokenAndCredentialAuthenticator.AUTH_METHOD;
    private static final String LOGIN_PATH = SessionLifecycleHelper.LOGIN_PATH;
    private static final String LOGIN_JS_PATH = SessionLoginHtmlRenderer.LOGIN_JS_PATH;
    private static final String LOGIN_WEBAUTHN_OPTIONS_PATH = "/login/webauthn/options";
    private static final String LOGIN_WEBAUTHN_VERIFY_PATH = "/login/webauthn/verify";
    private static final String LOGIN_OIDC_PATH = SessionLoginHtmlRenderer.LOGIN_OIDC_PATH;
    private static final String LOGIN_OIDC_CALLBACK_PATH = "/login/oidc/callback";
    private static final String LOGIN_PASSWORD_CHANGE_PATH = SessionLoginHtmlRenderer.LOGIN_PASSWORD_CHANGE_PATH;
    private static final String LOGIN_ENROLL_PATH = "/login/enroll";
    private static final String LOGIN_ENROLL_PASSWORD_PATH = SessionLoginHtmlRenderer.LOGIN_ENROLL_PASSWORD_PATH;
    private static final String LOGIN_ENROLL_PASSKEY_OPTIONS_PATH = "/login/enroll/passkey/options";
    private static final String LOGIN_ENROLL_PASSKEY_VERIFY_PATH = "/login/enroll/passkey/verify";
    private static final String RESPONSE_SENT_ATTRIBUTE = BasicSessionAuthenticator.class.getName() + ".responseSent";

    static final int MAX_BASIC_AUTH_CACHE_ENTRIES = TokenAndCredentialAuthenticator.MAX_BASIC_AUTH_CACHE_ENTRIES;
    static final long DEFAULT_BASIC_AUTH_CACHE_TTL_MS = TokenAndCredentialAuthenticator.DEFAULT_BASIC_AUTH_CACHE_TTL_MS;
    public static final String ATTR_MOBILE_TOKEN_LANE_KEY = "oscar.mobileTokenLaneKey";
    /** Module type alias of the root file server that serves the OSCAR viewer. */
    static final String FILESERVER_PERMISSION_PREFIX = "fileserver[";

    private static final Pattern LOCAL_ROOT_CA_ISSUER_PATTERN =
            Pattern.compile("^CN=OSCAR Local Root CA \\([^,+\\\\]+\\)$");

    private static final Map<ISensorHub, OscarIdentityStore> ACTIVE_STORES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private final Logger log;
    private final ISensorHub hub;
    private final ISecurityManager securityManager;
    private final BasicSessionConfig config;
    private final OscarIdentityStore identityStore;
    private final UsbBackupControlBridge usbBackupBridge;
    private final OscarSettingsAuditLog settingsAuditLog;
    private final OidcClientHelper oidcClient;
    private final SyslogTlsForwarder syslogForwarder;
    private final SessionLifecycleHelper sessionHelper;
    private final SessionLoginHtmlRenderer htmlRenderer;
    private final TokenAndCredentialAuthenticator credentialAuth;
    private final PasskeyAndInviteFlowHandler passkeyHandler;

    public BasicSessionAuthenticator(BasicSessionConfig config, ISecurityManager securityManager, Logger log) {
        this(config, null, securityManager, null, log);
    }

    public BasicSessionAuthenticator(BasicSessionConfig config,
                                     ISensorHub hub,
                                     ISecurityManager securityManager,
                                     Path identityStoreFile,
                                     Logger log) {
        this(config, hub, securityManager, identityStoreFile, new OidcClientHelper(), log);
    }

    BasicSessionAuthenticator(BasicSessionConfig config,
                              ISensorHub hub,
                              ISecurityManager securityManager,
                              Path identityStoreFile,
                              OidcClientHelper oidcClient,
                              Logger log) {
        this.config = config;
        this.hub = hub;
        this.securityManager = securityManager;
        this.log = log;
        this.oidcClient = oidcClient;
        this.identityStore = new OscarIdentityStore(
                hub,
                securityManager,
                identityStoreFile,
                config.persistSessions && identityStoreFile != null,
                log);
        this.sessionHelper = new SessionLifecycleHelper(config, securityManager, identityStore, log);
        if (hub != null) {
            ACTIVE_STORES.put(hub, this.identityStore);
        }
        this.usbBackupBridge = new UsbBackupControlBridge(identityStoreFile, log);
        this.settingsAuditLog = identityStoreFile != null
                ? new OscarSettingsAuditLog(identityStoreFile.resolveSibling(OscarSettingsAuditLog.AUDIT_FILENAME))
                : null;
        this.syslogForwarder = new SyslogTlsForwarder(config, log);
        this.htmlRenderer = new SessionLoginHtmlRenderer(config, identityStore, sessionHelper);
        this.credentialAuth = new TokenAndCredentialAuthenticator(
                config, securityManager, identityStore, sessionHelper, syslogForwarder, log);
        this.passkeyHandler = new PasskeyAndInviteFlowHandler(
                config, identityStore, sessionHelper, htmlRenderer, credentialAuth, syslogForwarder, log);
    }

    public OscarIdentityStore getIdentityStore() {
        return identityStore;
    }

    SyslogTlsForwarder getSyslogForwarderForTesting() {
        return syslogForwarder;
    }

    public static OscarIdentityStore activeIdentityStoreForHub(ISensorHub hub) {
        return hub != null ? ACTIVE_STORES.get(hub) : null;
    }

    @Override
    public String getAuthMethod() {
        return AUTH_METHOD;
    }

    @Override
    public void prepareRequest(ServletRequest request) {
    }

    @Override
    public boolean secureResponse(ServletRequest request, ServletResponse response,
                                  boolean mandatory, Authentication.User validatedUser) {
        return true;
    }

    /**
     * Several Jetty security handlers share this authenticator: the {@code /sensorhub} servlet
     * context and the viewer's root file server, whose handler wraps its context and so sees
     * every path. Jetty records a logged-in result on the request, but not a response this
     * authenticator wrote itself (session API, login, enrollment, logout), so a later handler
     * would call it again for the same request and repeat the side effects: a second invite
     * that revokes the one just returned, or a second password reset that overwrites the
     * temporary password just shown. Answer each request at most once.
     */
    @Override
    public Authentication validateRequest(ServletRequest req, ServletResponse resp, boolean mandatory)
            throws ServerAuthException {
        if (req.getAttribute(RESPONSE_SENT_ATTRIBUTE) != null)
            return Authentication.SEND_CONTINUE;
        Authentication result = validateRequestOnce(req, resp, mandatory);
        if (result instanceof Authentication.ResponseSent)
            req.setAttribute(RESPONSE_SENT_ATTRIBUTE, Boolean.TRUE);
        return result;
    }

    private Authentication validateRequestOnce(ServletRequest req, ServletResponse resp, boolean mandatory)
            throws ServerAuthException {
        HttpServletRequest request = (HttpServletRequest) req;
        HttpServletResponse response = (HttpServletResponse) resp;

        try {
            sessionHelper.pruneExpiredSessions();
            String path = sessionHelper.normalizedRequestPath(request);

            if (SessionLifecycleHelper.isLogoutPath(path)) {
                sessionHelper.logout(request, response, path);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_JS_PATH.equals(path)) {
                htmlRenderer.serveLoginScript(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_WEBAUTHN_OPTIONS_PATH.equals(path)) {
                passkeyHandler.handleLoginWebAuthnOptions(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_WEBAUTHN_VERIFY_PATH.equals(path)) {
                passkeyHandler.handleLoginWebAuthnVerify(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_OIDC_PATH.equals(path)) {
                handleOidcStart(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_OIDC_CALLBACK_PATH.equals(path)) {
                handleOidcCallback(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_ENROLL_PATH.equals(path)) {
                passkeyHandler.handleLoginEnrollPage(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_ENROLL_PASSWORD_PATH.equals(path)) {
                passkeyHandler.handleLoginEnrollPassword(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_ENROLL_PASSKEY_OPTIONS_PATH.equals(path)) {
                passkeyHandler.handleLoginEnrollPasskeyOptions(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_ENROLL_PASSKEY_VERIFY_PATH.equals(path)) {
                passkeyHandler.handleLoginEnrollPasskeyVerify(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_PATH.equals(path)) {
                if (identityStore.consumePendingBreakGlassReset()) {
                    credentialAuth.invalidateAllBasicAuthCache();
                }
                handleLogin(request, response);
                return Authentication.SEND_CONTINUE;
            }

            // 1. Stateless Federation/Mobile Service Token (Authorization: Bearer oscar_fed_... / oscar_mob_...)
            Authentication bearerAuth = credentialAuth.authenticateBearerToken(request, response);
            if (bearerAuth != null) {
                return bearerAuth;
            }

            // 2. Existing opaque session cookie
            PersistedSession activeSession = sessionHelper.resolveActiveSession(request, response);
            if (activeSession != null) {
                String verifiedTunnelUser = credentialAuth.extractVerifiedTunnelRawUser(request);
                if (verifiedTunnelUser != null) {
                    String sanitizedTunnelUser = OidcClientHelper.sanitizeOidcUsername(verifiedTunnelUser);
                    if (!sanitizedTunnelUser.equalsIgnoreCase(activeSession.username)) {
                        identityStore.removeSession(sessionHelper.readSessionCookie(request));
                        sessionHelper.expireCookie(response);
                        activeSession = null;
                    }
                }
            }
            if (activeSession != null) {
                String username = activeSession.username;
                if (LOGIN_PASSWORD_CHANGE_PATH.equals(path)) {
                    handleForcedPasswordChangePage(request, response, username);
                    return Authentication.SEND_CONTINUE;
                }

                String sessionSubpath = sessionHelper.extractSessionApiSubpath(path);
                UserProfileRecord profile = identityStore.getProfile(username);
                if (profile != null && profile.mustChangePassword) {
                    boolean allowedWhileMustChange = sessionSubpath != null
                            && (("".equals(sessionSubpath) && "GET".equalsIgnoreCase(request.getMethod()))
                                    || ("/account/password".equals(sessionSubpath)
                                            && "POST".equalsIgnoreCase(request.getMethod())));
                    if (!allowedWhileMustChange) {
                        if (sessionSubpath == null && sessionHelper.acceptsHtml(request)
                                && "GET".equalsIgnoreCase(request.getMethod())) {
                            String target = sessionHelper.buildContinueFromRequest(request);
                            String changeUrl = LOGIN_PASSWORD_CHANGE_PATH + "?continue="
                                    + URLEncoder.encode(sessionHelper.redirectTarget(target), StandardCharsets.UTF_8);
                            response.sendRedirect(response.encodeRedirectURL(changeUrl));
                            return Authentication.SEND_CONTINUE;
                        }
                        SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                                "Password change required before accessing OSCAR resources.");
                        return Authentication.SEND_CONTINUE;
                    }
                }

                if (sessionSubpath != null) {
                    handleSessionApi(request, response, activeSession, sessionSubpath);
                    return Authentication.SEND_CONTINUE;
                }

                if (isBlockedFromWebApp(request, username)) {
                    htmlRenderer.renderNoWebAccess(request, response, username);
                    return Authentication.SEND_CONTINUE;
                }

                return new UserAuthentication(AUTH_METHOD, sessionHelper.withoutCredentials(username));
            }

            // 3. Trusted Zero Trust Tunnel / Forward-Auth Identity Header SSO
            TunnelAuthResult tunnelAuth = credentialAuth.authenticateTrustedTunnel(request, response);
            if (tunnelAuth != null) {
                if (tunnelAuth.authentication() == Authentication.SEND_FAILURE) {
                    return Authentication.SEND_FAILURE;
                }
                String sessionSubpath = sessionHelper.extractSessionApiSubpath(path);
                if (sessionSubpath != null) {
                    PersistedSession created = tunnelAuth.session() != null
                            ? tunnelAuth.session()
                            : sessionHelper.resolveActiveSession(request, response);
                    if (created != null) {
                        handleSessionApi(request, response, created, sessionSubpath);
                        return Authentication.SEND_CONTINUE;
                    }
                }
                return tunnelAuth.authentication();
            }

            // 4. HTTP Basic Authentication (API clients / legacy scripts)
            Authentication basicAuthentication = credentialAuth.authenticateBasic(request, response);
            if (basicAuthentication != null) {
                if (basicAuthentication instanceof Authentication.User userAuth) {
                    String sessionSubpath = sessionHelper.extractSessionApiSubpath(path);
                    if (sessionSubpath != null) {
                        if ("".equals(sessionSubpath)) {
                            if (!"GET".equalsIgnoreCase(request.getMethod())) {
                                response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
                                return Authentication.SEND_CONTINUE;
                            }
                            PersistedSession ephemeral = new PersistedSession();
                            ephemeral.username = userAuth.getUserIdentity().getUserPrincipal().getName();
                            ephemeral.keepSignedIn = false;
                            renderCurrentSession(request, response, ephemeral);
                            return Authentication.SEND_CONTINUE;
                        }
                        SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_UNAUTHORIZED,
                                "An interactive browser session is required for account and user-management endpoints.");
                        return Authentication.SEND_CONTINUE;
                    }
                }
                return basicAuthentication;
            }

            if (!mandatory)
                return Authentication.NOT_CHECKED;

            if (sessionHelper.acceptsHtml(request) && "GET".equalsIgnoreCase(request.getMethod())) {
                sessionHelper.redirectToLogin(request, response);
                return Authentication.SEND_CONTINUE;
            }

            response.setHeader("WWW-Authenticate", "Basic realm=\"OpenSensorHub\"");
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return Authentication.SEND_CONTINUE;
        } catch (IOException e) {
            if (SessionLifecycleHelper.isClientDisconnect(e)) {
                log.debug("Client closed connection before authentication response completed: {}", e.getMessage());
            } else {
                log.error("Cannot complete authentication response", e);
            }
            return Authentication.SEND_FAILURE;
        }
    }

    // -------------------------------------------------------------------------
    // Form Login, Forced Password Change & OIDC SSO
    // -------------------------------------------------------------------------

    private void handleLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String redirectTarget = sessionHelper.redirectTarget(request.getParameter("continue"));
        String explicitLang = SessionLoginHtmlRenderer.normalizeSupportedLanguage(request.getParameter("lang"));
        String lang = explicitLang != null ? explicitLang : htmlRenderer.resolveLoginLanguage(request);
        if ("GET".equalsIgnoreCase(request.getMethod())) {
            if (explicitLang != null)
                sessionHelper.setLanguageCookie(response, explicitLang);
            htmlRenderer.renderLogin(response, false, null, redirectTarget, lang);
            return;
        }
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }

        if (explicitLang != null)
            sessionHelper.setLanguageCookie(response, explicitLang);
        String username = request.getParameter("username");
        String password = request.getParameter("password");
        boolean keepSignedIn = sessionHelper.isAllowKeepSignedIn()
                && !"false".equalsIgnoreCase(request.getParameter("keepSignedIn"))
                && (request.getParameter("keepSignedIn") != null || request.getParameter("keepSignedInPresent") == null);
        String remoteIp = SessionLifecycleHelper.clientIp(request);

        if (username == null || password == null || username.length() > 256 || password.length() > 4096
                || OscarIdentityStore.isInternalServiceUser(username)) {
            syslogForwarder.forwardAuthFailure(
                    "form",
                    username != null && username.length() <= 96 ? username : null,
                    remoteIp,
                    HttpServletResponse.SC_UNAUTHORIZED,
                    "Rejected form authentication",
                    LOGIN_PATH);
            htmlRenderer.renderLogin(response, true, null, redirectTarget, lang);
            return;
        }
        username = identityStore.resolveUsername(username);
        if (OscarIdentityStore.isInternalServiceUser(username)) {
            syslogForwarder.forwardAuthFailure(
                    "form", username, remoteIp, HttpServletResponse.SC_UNAUTHORIZED,
                    "Rejected form authentication for internal service user", LOGIN_PATH);
            htmlRenderer.renderLogin(response, true, null, redirectTarget, lang);
            return;
        }

        if (identityStore.isRateLimited(remoteIp, username)) {
            syslogForwarder.forwardAuthFailure(
                    "form", username, remoteIp, 429,
                    "Form authentication rate limited", LOGIN_PATH);
            LoginCopy copy = LoginCopy.forLanguage(lang);
            htmlRenderer.renderLogin(response, true, copy.rateLimited, redirectTarget, lang);
            return;
        }

        if (!credentialAuth.verifyLocalCredentials(username, password, request)) {
            identityStore.recordAuthFailure(remoteIp, username);
            log.warn("Failed form authentication for user '{}'", username);
            syslogForwarder.forwardAuthFailure(
                    "form", username, remoteIp, HttpServletResponse.SC_UNAUTHORIZED,
                    "Failed form authentication", LOGIN_PATH);
            htmlRenderer.renderLogin(response, true, null, redirectTarget, lang);
            return;
        }

        sessionHelper.recordAuthSuccessAndCreateSession(request, response, remoteIp, username, keepSignedIn);
        log.debug("Created authentication session for user '{}'", username);

        UserProfileRecord profile = identityStore.getProfile(username);
        if (profile != null && profile.mustChangePassword) {
            String changeUrl = LOGIN_PASSWORD_CHANGE_PATH + "?continue="
                    + URLEncoder.encode(redirectTarget, StandardCharsets.UTF_8);
            response.sendRedirect(response.encodeRedirectURL(changeUrl));
            return;
        }
        response.sendRedirect(response.encodeRedirectURL(redirectTarget));
    }

    private void handleForcedPasswordChangePage(HttpServletRequest request,
                                                HttpServletResponse response,
                                                String username) throws IOException {
        String redirectTarget = sessionHelper.redirectTarget(request.getParameter("continue"));
        String lang = htmlRenderer.resolveLoginLanguage(request);
        LoginCopy copy = LoginCopy.forLanguage(lang);

        UserProfileRecord profile = identityStore.getProfile(username);
        if (profile != null && OscarIdentityStore.isExternalSsoAuthSource(profile.authSource)) {
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                    "Local password changes are disabled for external SSO accounts.");
            return;
        }
        boolean requireCurrentPassword = (profile == null || !profile.mustChangePassword);

        if ("GET".equalsIgnoreCase(request.getMethod())) {
            htmlRenderer.renderPasswordChange(response, HttpServletResponse.SC_OK, null,
                    redirectTarget, copy, requireCurrentPassword);
            return;
        }
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }

        if (!sessionHelper.requireSameOrigin(request, response, false, true)) {
            return;
        }

        String currentPassword = request.getParameter("currentPassword");
        String newPassword = request.getParameter("newPassword");
        String confirmPassword = request.getParameter("confirmPassword");
        if (newPassword == null || !newPassword.equals(confirmPassword)) {
            htmlRenderer.renderPasswordChange(response, HttpServletResponse.SC_BAD_REQUEST, copy.passwordMismatch,
                    redirectTarget, copy, requireCurrentPassword);
            return;
        }
        try {
            String currentToken = sessionHelper.readSessionCookie(request);
            identityStore.completeForcedPasswordChange(username, currentPassword, newPassword, currentToken);
            credentialAuth.invalidateBasicAuthCache(username);
            response.sendRedirect(response.encodeRedirectURL(redirectTarget));
        } catch (SecurityException e) {
            htmlRenderer.renderPasswordChange(response, HttpServletResponse.SC_FORBIDDEN,
                    "Current password is incorrect.",
                    redirectTarget, copy, requireCurrentPassword);
        } catch (IllegalArgumentException e) {
            htmlRenderer.renderPasswordChange(response, HttpServletResponse.SC_BAD_REQUEST,
                    "New password does not satisfy the password policy (minimum 14 characters).",
                    redirectTarget, copy, requireCurrentPassword);
        }
    }

    private void handleOidcStart(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!config.oidcEnabled) {
            response.sendRedirect(LOGIN_PATH);
            return;
        }
        String redirectTarget = sessionHelper.redirectTarget(request.getParameter("continue"));
        String lang = htmlRenderer.resolveLoginLanguage(request);
        boolean keepSignedIn = sessionHelper.isAllowKeepSignedIn()
                && !"false".equalsIgnoreCase(request.getParameter("keepSignedIn"));

        String codeVerifier = PasswordHasher.randomBase64Url(32);
        String nonce = PasswordHasher.randomBase64Url(24);
        PendingChallenge stateChallenge = identityStore.createChallenge(
                "oidc-login",
                null,
                passkeyHandler.resolveRpId(request),
                redirectTarget,
                keepSignedIn,
                codeVerifier,
                nonce);

        String callbackUri = sessionHelper.buildExternalOrigin(request) + LOGIN_OIDC_CALLBACK_PATH;
        try {
            String expectedEndpoint = oidcClient.resolveTrustedAuthorizationEndpoint(config);
            String authUrl = oidcClient.buildAuthorizationUrl(
                    config, callbackUri, stateChallenge.challenge(), nonce, codeVerifier);
            if (expectedEndpoint == null || expectedEndpoint.isBlank()
                    || !authUrl.startsWith(expectedEndpoint)
                    || authUrl.indexOf('\r') >= 0 || authUrl.indexOf('\n') >= 0) {
                throw new IllegalStateException("OIDC authorization URL failed trusted endpoint verification");
            }
            URI expectedUri = URI.create(expectedEndpoint);
            URI authUri = URI.create(authUrl);
            String trustedHost = expectedUri.getHost();
            if (trustedHost != null && !trustedHost.isBlank()
                    && trustedHost.equals(authUri.getHost())
                    && Objects.equals(expectedUri.getScheme(), authUri.getScheme())
                    && expectedUri.getPort() == authUri.getPort()) {
                response.sendRedirect(authUri.toASCIIString());
            } else {
                throw new IllegalStateException("OIDC authorization URL host did not match trusted discovery endpoint");
            }
        } catch (Exception e) {
            log.warn("OIDC discovery/redirect failed (internet/IdP may be offline): {}", e.getMessage());
            syslogForwarder.forwardAuthFailure(
                    "oidc", null, SessionLifecycleHelper.clientIp(request),
                    HttpServletResponse.SC_UNAUTHORIZED,
                    "OIDC discovery/redirect failed", LOGIN_OIDC_PATH);
            LoginCopy copy = LoginCopy.forLanguage(lang);
            htmlRenderer.renderLogin(response, true, copy.oidcUnavailable, redirectTarget, lang);
        }
    }

    private void handleOidcCallback(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String lang = htmlRenderer.resolveLoginLanguage(request);
        LoginCopy copy = LoginCopy.forLanguage(lang);
        if (!config.oidcEnabled) {
            response.sendRedirect(LOGIN_PATH);
            return;
        }

        String clientIp = SessionLifecycleHelper.clientIp(request);
        String state = request.getParameter("state");
        String code = request.getParameter("code");
        PendingChallenge pending = identityStore.consumeChallenge(state, "oidc-login");
        if (pending == null || code == null || code.isBlank()) {
            syslogForwarder.forwardAuthFailure(
                    "oidc", null, clientIp, HttpServletResponse.SC_UNAUTHORIZED,
                    "OIDC callback state or authorization code invalid", LOGIN_OIDC_CALLBACK_PATH);
            htmlRenderer.renderLogin(response, true, copy.oidcUnavailable, sessionHelper.getDefaultRedirectPath(), lang);
            return;
        }

        String callbackUri = sessionHelper.buildExternalOrigin(request) + LOGIN_OIDC_CALLBACK_PATH;
        try {
            OidcClientHelper.OidcUserClaims claims = oidcClient.exchangeCodeAndVerify(
                    config, code, callbackUri, pending.oidcNonce(), pending.oidcCodeVerifier());

            UserProfileRecord profile = identityStore.provisionOrSyncExternalUser(
                    claims.username, claims.displayName, claims.mappedRole, "oidc");
            if (!profile.enabled) {
                syslogForwarder.forwardAuthFailure(
                        "oidc", claims.username, clientIp, HttpServletResponse.SC_UNAUTHORIZED,
                        "OIDC account is disabled", LOGIN_OIDC_CALLBACK_PATH);
                htmlRenderer.renderLogin(response, true, copy.error, pending.redirectTarget(), lang);
                return;
            }

            sessionHelper.recordAuthSuccessAndCreateSession(
                    request, response, clientIp, profile.userId, pending.keepSignedIn());
            response.sendRedirect(response.encodeRedirectURL(pending.redirectTarget()));
        } catch (OscarIdentityStore.LocalAccountCollisionException collision) {
            log.warn("OIDC callback rejected due to local account collision: {}", collision.getMessage());
            syslogForwarder.forwardAuthFailure(
                    "oidc", null, clientIp, HttpServletResponse.SC_FORBIDDEN,
                    "OIDC local account collision", LOGIN_OIDC_CALLBACK_PATH);
            htmlRenderer.renderLoginWithStatus(response, HttpServletResponse.SC_FORBIDDEN,
                    "A local OSCAR account with this username already exists. Contact your site administrator.",
                    pending.redirectTarget(), lang);
        } catch (Exception e) {
            log.warn("OIDC callback verification failed: {}", e.getMessage());
            syslogForwarder.forwardAuthFailure(
                    "oidc", null, clientIp, HttpServletResponse.SC_UNAUTHORIZED,
                    "OIDC callback verification failed", LOGIN_OIDC_CALLBACK_PATH);
            htmlRenderer.renderLogin(response, true, copy.oidcUnavailable, pending.redirectTarget(), lang);
        }
    }

    // -------------------------------------------------------------------------
    // Authenticated Session, Self-Service Account & Admin Users API
    // -------------------------------------------------------------------------

    private void handleSessionApi(HttpServletRequest request,
                                  HttpServletResponse response,
                                  PersistedSession session,
                                  String subpath) throws IOException {
        String method = request.getMethod();
        String username = session.username;

        // Refresh rolling persistent cookie on /session heartbeat
        if ("".equals(subpath)) {
            if (!"GET".equalsIgnoreCase(method)) {
                response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
                return;
            }
            if (session.keepSignedIn && sessionHelper.isAllowKeepSignedIn()) {
                String rawCookie = sessionHelper.readSessionCookie(request);
                if (rawCookie != null)
                    sessionHelper.setSessionCookie(response, rawCookie, true);
            }
            renderCurrentSession(request, response, session);
            return;
        }

        if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
            boolean requireOriginProof = "/account/password".equals(subpath);
            if (!sessionHelper.requireSameOrigin(request, response, true, requireOriginProof))
                return;
        }

        try {
            if (subpath.startsWith("/account/")
                    && OscarIdentityStore.isPhoneUploadRole(identityStore.getPrimaryRole(username))) {
                SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                        "Self-service account credential changes are disabled for mobile-ingest phone accounts.");
                return;
            }

            if ("/account/password".equals(subpath) && "POST".equalsIgnoreCase(method)) {
                JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
                String currentPassword = SessionLifecycleHelper.getJsonString(body, "currentPassword");
                String newPassword = SessionLifecycleHelper.getJsonString(body, "newPassword");
                String keepToken = sessionHelper.readSessionCookie(request);
                identityStore.changeOwnPassword(username, currentPassword, newPassword, keepToken);
                credentialAuth.invalidateBasicAuthCache(username);
                SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, Map.of("updated", true));
                return;
            }

            if (passkeyHandler.handleAccountPasskeys(request, response, session, subpath)) {
                return;
            }

            if (subpath.startsWith("/admin/")) {
                if (!identityStore.isAdmin(username)) {
                    SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                            "Administrator privileges are required to manage OSCAR users and security policies.");
                    return;
                }
                handleAdminSessionApi(request, response, username, subpath, method);
                return;
            }

            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_NOT_FOUND, "Unknown session endpoint");
        } catch (SecurityException e) {
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_FORBIDDEN, e.getMessage());
        } catch (IllegalArgumentException e) {
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
        }
    }

    private void handleAdminSessionApi(HttpServletRequest request,
                                       HttpServletResponse response,
                                       String adminUsername,
                                       String subpath,
                                       String method) throws IOException {
        if ("/admin/overview".equals(subpath) && "GET".equalsIgnoreCase(method)) {
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, buildAdminOverviewPayload(request));
            return;
        }

        if ("/admin/users".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
            String newUsername = SessionLifecycleHelper.getJsonString(body, "username");
            String displayName = SessionLifecycleHelper.getJsonString(body, "displayName");
            String role = SessionLifecycleHelper.getJsonString(body, "role");
            List<String> allowedViews = SessionLifecycleHelper.getJsonStringList(body.get("allowedViews"));
            String password = SessionLifecycleHelper.getJsonString(body, "password");
            boolean mustChange = SessionLifecycleHelper.getJsonBoolean(body, "mustChangePassword", true);
            int inviteHours = body.has("inviteExpiresInHours") && body.get("inviteExpiresInHours").isJsonPrimitive()
                    ? body.get("inviteExpiresInHours").getAsInt()
                    : OscarIdentityStore.DEFAULT_INVITE_EXPIRY_HOURS;

            CreatedOrResetUserResult created = identityStore.createUser(
                    newUsername, displayName, role, allowedViews, password, mustChange);
            IssuedEnrollmentInvite invite = OscarIdentityStore.isPhoneUploadRole(created.role())
                    ? null
                    : identityStore.issueEnrollmentInvite(created.profile().userId, inviteHours, adminUsername);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("user", serializeAdminUserSummary(created.profile()));
            if (created.generatedPassword() != null)
                out.put("temporaryPassword", created.generatedPassword());
            if (invite != null) {
                out.put("inviteToken", invite.rawToken());
                out.put("inviteExpiresAt", invite.metadata().expiresAt);
            }
            auditAdminSession(request, adminUsername, "user", "create", "UserAccount",
                    created.profile().userId, created.profile().userId, HttpServletResponse.SC_CREATED,
                    List.of(new OscarSettingsAuditLog.FieldChange("role", "", created.role())),
                    "Created user " + created.profile().userId + " (role=" + created.role() + ")");
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_CREATED, out);
            return;
        }

        if ("/admin/users/bulk".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
            boolean reissueExisting = SessionLifecycleHelper.getJsonBoolean(body, "reissueExisting", false);
            int inviteHours = body.has("inviteExpiresInHours") && body.get("inviteExpiresInHours").isJsonPrimitive()
                    ? body.get("inviteExpiresInHours").getAsInt()
                    : OscarIdentityStore.DEFAULT_INVITE_EXPIRY_HOURS;
            List<BulkUserSpec> specs = new ArrayList<>();
            if (body.has("users") && body.get("users").isJsonArray()) {
                for (JsonElement el : body.getAsJsonArray("users")) {
                    if (el != null && el.isJsonObject()) {
                        JsonObject rowObj = el.getAsJsonObject();
                        specs.add(new BulkUserSpec(
                                SessionLifecycleHelper.getJsonString(rowObj, "username"),
                                SessionLifecycleHelper.getJsonString(rowObj, "displayName"),
                                SessionLifecycleHelper.getJsonString(rowObj, "role"),
                                SessionLifecycleHelper.getJsonStringList(rowObj.get("allowedViews"))));
                    }
                }
            }
            BulkEnrollmentOutcome outcome = identityStore.bulkEnrollUsers(
                    specs, reissueExisting, inviteHours, adminUsername);
            for (BulkEnrolledUser e : outcome.enrolled()) {
                if (e != null && e.profile() != null && e.profile().userId != null) {
                    credentialAuth.invalidateBasicAuthCache(e.profile().userId);
                }
            }

            List<Map<String, Object>> enrolledItems = new ArrayList<>();
            for (BulkEnrolledUser e : outcome.enrolled()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("user", serializeAdminUserSummary(e.profile()));
                item.put("createdNew", e.createdNew());
                item.put("temporaryPassword", e.temporaryPassword());
                item.put("inviteToken", e.inviteToken());
                item.put("inviteExpiresAt", e.inviteExpiresAt());
                enrolledItems.add(item);
            }
            List<Map<String, Object>> errItems = new ArrayList<>();
            for (BulkRowError err : outcome.errors()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("row", err.row());
                item.put("username", err.username());
                item.put("error", err.error());
                errItems.add(item);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("createdCount", outcome.createdCount());
            out.put("reissuedCount", outcome.reissuedCount());
            out.put("skippedCount", outcome.skippedCount());
            out.put("enrolled", enrolledItems);
            out.put("errors", errItems);
            auditAdminSession(request, adminUsername, "user", "bulk_enroll", "UserAccount",
                    "bulk", "bulk", HttpServletResponse.SC_OK, List.of(),
                    "Bulk user enrollment (created=" + outcome.createdCount()
                            + ", reissued=" + outcome.reissuedCount()
                            + ", skipped=" + outcome.skippedCount() + ")");
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, out);
            return;
        }

        if (subpath.startsWith("/admin/users/")) {
            String remainder = subpath.substring("/admin/users/".length());
            if (remainder.endsWith("/reset-password") && "POST".equalsIgnoreCase(method)) {
                String targetUser = SessionLifecycleHelper.urlDecodeSegment(
                        remainder.substring(0, remainder.length() - "/reset-password".length()));
                JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
                String explicitPassword = SessionLifecycleHelper.getJsonString(body, "password");
                boolean mustChange = SessionLifecycleHelper.getJsonBoolean(body, "mustChangePassword", true);
                int inviteHours = body.has("inviteExpiresInHours") && body.get("inviteExpiresInHours").isJsonPrimitive()
                        ? body.get("inviteExpiresInHours").getAsInt()
                        : OscarIdentityStore.DEFAULT_INVITE_EXPIRY_HOURS;
                CreatedOrResetUserResult reset = identityStore.adminResetPassword(
                        targetUser, explicitPassword, mustChange);
                credentialAuth.invalidateBasicAuthCache(targetUser);
                IssuedEnrollmentInvite invite = OscarIdentityStore.isPhoneUploadRole(reset.role())
                        ? null
                        : identityStore.issueEnrollmentInvite(targetUser, inviteHours, adminUsername);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("user", serializeAdminUserSummary(reset.profile()));
                if (reset.generatedPassword() != null)
                    out.put("temporaryPassword", reset.generatedPassword());
                if (invite != null) {
                    out.put("inviteToken", invite.rawToken());
                    out.put("inviteExpiresAt", invite.metadata().expiresAt);
                }
                auditAdminSession(request, adminUsername, "user", "reset_password", "UserAccount",
                        targetUser, targetUser, HttpServletResponse.SC_OK,
                        List.of(new OscarSettingsAuditLog.FieldChange("password", "[REDACTED]", "[REDACTED]")),
                        "Reset password for user " + targetUser + " (role=" + reset.role() + ")");
                SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, out);
                return;
            }
            if (remainder.endsWith("/invite") && "POST".equalsIgnoreCase(method)) {
                String targetUser = SessionLifecycleHelper.urlDecodeSegment(
                        remainder.substring(0, remainder.length() - "/invite".length()));
                JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
                int inviteHours = body.has("inviteExpiresInHours") && body.get("inviteExpiresInHours").isJsonPrimitive()
                        ? body.get("inviteExpiresInHours").getAsInt()
                        : OscarIdentityStore.DEFAULT_INVITE_EXPIRY_HOURS;
                IssuedEnrollmentInvite invite = identityStore.issueEnrollmentInvite(
                        targetUser, inviteHours, adminUsername);
                UserProfileRecord targetProfile = identityStore.ensureProfile(targetUser);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("user", serializeAdminUserSummary(targetProfile));
                out.put("inviteToken", invite.rawToken());
                out.put("inviteExpiresAt", invite.metadata().expiresAt);
                auditAdminSession(request, adminUsername, "user", "issue_invite", "UserAccount",
                        targetUser, targetUser, HttpServletResponse.SC_OK, List.of(),
                        "Issued onboarding invite for user " + targetUser + " (" + inviteHours + "h)");
                SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, out);
                return;
            }
            if (remainder.endsWith("/revoke-sessions") && "POST".equalsIgnoreCase(method)) {
                String targetUser = SessionLifecycleHelper.urlDecodeSegment(
                        remainder.substring(0, remainder.length() - "/revoke-sessions".length()));
                String keepToken = targetUser.equals(adminUsername) ? sessionHelper.readSessionCookie(request) : null;
                int revoked = identityStore.revokeSessionsForUser(targetUser, keepToken);
                auditAdminSession(request, adminUsername, "user", "revoke_sessions", "UserAccount",
                        targetUser, targetUser, HttpServletResponse.SC_OK, List.of(),
                        "Revoked " + revoked + " active session(s) for user " + targetUser);
                SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, Map.of("revokedSessions", revoked));
                return;
            }

            String targetUser = SessionLifecycleHelper.urlDecodeSegment(remainder);
            if ("PUT".equalsIgnoreCase(method)) {
                JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
                String displayName = SessionLifecycleHelper.getJsonString(body, "displayName");
                String role = SessionLifecycleHelper.getJsonString(body, "role");
                Boolean enabled = body.has("enabled") && body.get("enabled").isJsonPrimitive()
                        ? body.get("enabled").getAsBoolean()
                        : null;
                List<String> allowedViews = body.has("allowedViews")
                        ? SessionLifecycleHelper.getJsonStringList(body.get("allowedViews"))
                        : null;
                UserProfileRecord beforeProfile = identityStore.getProfile(targetUser);
                String beforeRole = identityStore.getPrimaryRole(targetUser);
                UserProfileRecord updated = identityStore.updateUser(
                        adminUsername, targetUser, displayName, role, enabled, allowedViews);
                credentialAuth.invalidateBasicAuthCache(targetUser);
                List<OscarSettingsAuditLog.FieldChange> userChanges = new ArrayList<>();
                if (role != null && !role.isBlank() && !Objects.equals(beforeRole, role)) {
                    userChanges.add(new OscarSettingsAuditLog.FieldChange("role", beforeRole, role));
                }
                if (enabled != null && (beforeProfile == null || beforeProfile.enabled != enabled)) {
                    userChanges.add(new OscarSettingsAuditLog.FieldChange("enabled",
                            beforeProfile != null ? String.valueOf(beforeProfile.enabled) : "", String.valueOf(enabled)));
                }
                if (displayName != null && (beforeProfile == null || !Objects.equals(beforeProfile.displayName, displayName))) {
                    userChanges.add(new OscarSettingsAuditLog.FieldChange("displayName",
                            beforeProfile != null ? beforeProfile.displayName : "", displayName));
                }
                if (allowedViews != null) {
                    userChanges.add(new OscarSettingsAuditLog.FieldChange("allowedViews",
                            beforeProfile != null && beforeProfile.allowedViews != null ? beforeProfile.allowedViews.toString() : "[]",
                            allowedViews.toString()));
                }
                auditAdminSession(request, adminUsername, "user", "update", "UserAccount",
                        targetUser, targetUser, HttpServletResponse.SC_OK, userChanges,
                        "Updated user account " + targetUser);
                SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK,
                        Map.of("user", serializeAdminUserSummary(updated)));
                return;
            }
            if ("DELETE".equalsIgnoreCase(method)) {
                identityStore.deleteUser(adminUsername, targetUser);
                credentialAuth.invalidateBasicAuthCache(targetUser);
                auditAdminSession(request, adminUsername, "user", "delete", "UserAccount",
                        targetUser, targetUser, HttpServletResponse.SC_OK, List.of(),
                        "Deleted user account " + targetUser);
                SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, Map.of("deleted", targetUser));
                return;
            }
        }

        if ("/admin/federation-tokens".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
            String label = SessionLifecycleHelper.getJsonString(body, "label");
            String role = SessionLifecycleHelper.getJsonString(body, "role");
            int expiresInDays = body.has("expiresInDays") && body.get("expiresInDays").isJsonPrimitive()
                    ? body.get("expiresInDays").getAsInt()
                    : 0;
            CreatedFederationToken created = identityStore.createFederationToken(
                    label, role == null ? OscarIdentityStore.ROLE_VIEWER : role, expiresInDays, adminUsername);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("token", created.rawToken());
            out.put("record", serializeFederationToken(created.metadata()));
            auditAdminSession(request, adminUsername, "token", "create", "FederationToken",
                    created.metadata().id, created.metadata().label, HttpServletResponse.SC_CREATED, List.of(),
                    "Minted federation service token '" + created.metadata().label + "' (role=" + created.metadata().role + ")");
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_CREATED, out);
            return;
        }

        if (subpath.startsWith("/admin/federation-tokens/") && "DELETE".equalsIgnoreCase(method)) {
            String tokenId = SessionLifecycleHelper.urlDecodeSegment(
                    subpath.substring("/admin/federation-tokens/".length()));
            boolean revoked = identityStore.revokeFederationToken(tokenId);
            if (!revoked) {
                SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_NOT_FOUND,
                        "Federation token not found.");
                return;
            }
            auditAdminSession(request, adminUsername, "token", "revoke", "FederationToken",
                    tokenId, tokenId, HttpServletResponse.SC_OK, List.of(),
                    "Revoked federation service token " + tokenId);
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, Map.of("revoked", tokenId));
            return;
        }

        if ("/admin/mobile-tokens".equals(subpath) && "GET".equalsIgnoreCase(method)) {
            List<Map<String, Object>> mobTokens = new ArrayList<>();
            for (MobileTokenRecord t : identityStore.listMobileTokens()) {
                mobTokens.add(serializeMobileToken(t));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("mobileTokens", mobTokens);
            boolean viaPublicHubTunnel = credentialAuth.hasVerifiedTunnelSecret(request);
            String spki = viaPublicHubTunnel ? null : resolveTlsSpkiSha256(true);
            if (spki != null) {
                out.put("tlsSpkiSha256", spki);
            }
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, out);
            return;
        }

        if ("/admin/mobile-tokens".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
            String label = SessionLifecycleHelper.getJsonString(body, "label");
            String laneKey = SessionLifecycleHelper.getJsonString(body, "laneKey");
            int expiresInDays = body.has("expiresInDays") && body.get("expiresInDays").isJsonPrimitive()
                    ? body.get("expiresInDays").getAsInt()
                    : 0;
            CreatedMobileToken created = identityStore.createMobileToken(label, laneKey, expiresInDays, adminUsername);
            String baseUrl = SessionLifecycleHelper.resolveExternalBaseUrl(request);
            boolean viaPublicHubTunnel = credentialAuth.hasVerifiedTunnelSecret(request);
            String spki = viaPublicHubTunnel ? null : resolveTlsSpkiSha256(true);
            Map<String, Object> pairing = new LinkedHashMap<>();
            pairing.put("v", 1);
            pairing.put("type", "oscar-mobile-pair");
            pairing.put("url", baseUrl);
            pairing.put("lane", created.metadata().laneKey);
            pairing.put("token", created.rawToken());
            if (spki != null) {
                pairing.put("spkiSha256", spki);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("token", created.rawToken());
            out.put("record", serializeMobileToken(created.metadata()));
            out.put("pairingPayload", pairing);
            auditAdminSession(request, adminUsername, "token", "create", "MobileUploadToken",
                    created.metadata().id, created.metadata().label, HttpServletResponse.SC_CREATED, List.of(),
                    "Minted mobile upload token '" + created.metadata().label + "' (lane=" + created.metadata().laneKey + ")");
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_CREATED, out);
            return;
        }

        if (subpath.startsWith("/admin/mobile-tokens/") && "PATCH".equalsIgnoreCase(method)) {
            String tokenId = SessionLifecycleHelper.urlDecodeSegment(
                    subpath.substring("/admin/mobile-tokens/".length()));
            JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
            if (!body.has("enabled") || !body.get("enabled").isJsonPrimitive()) {
                SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                        "Field 'enabled' (boolean) is required.");
                return;
            }
            boolean enabled = body.get("enabled").getAsBoolean();
            boolean updated = identityStore.setMobileTokenEnabled(tokenId, enabled);
            if (!updated) {
                SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_NOT_FOUND,
                        "Mobile upload token not found.");
                return;
            }
            auditAdminSession(request, adminUsername, "token", enabled ? "enable" : "disable", "MobileUploadToken",
                    tokenId, tokenId, HttpServletResponse.SC_OK, List.of(),
                    (enabled ? "Enabled" : "Disabled") + " mobile upload token " + tokenId);
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK,
                    Map.of("id", tokenId, "enabled", enabled));
            return;
        }

        if (subpath.startsWith("/admin/mobile-tokens/") && "DELETE".equalsIgnoreCase(method)) {
            String tokenId = SessionLifecycleHelper.urlDecodeSegment(
                    subpath.substring("/admin/mobile-tokens/".length()));
            boolean revoked = identityStore.revokeMobileToken(tokenId);
            if (!revoked) {
                SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_NOT_FOUND,
                        "Mobile upload token not found.");
                return;
            }
            auditAdminSession(request, adminUsername, "token", "revoke", "MobileUploadToken",
                    tokenId, tokenId, HttpServletResponse.SC_OK, List.of(),
                    "Revoked mobile upload token " + tokenId);
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, Map.of("revoked", tokenId));
            return;
        }

        if ("/admin/policy".equals(subpath) && "PUT".equalsIgnoreCase(method)) {
            JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
            updateSessionAndSsoPolicy(body);
            auditAdminSession(request, adminUsername, "security", "update_policy", "SessionSsoPolicy",
                    "session-policy", "Session & SSO Policy", HttpServletResponse.SC_OK,
                    OscarSettingsAuditLog.computeJsonDiff(new JsonObject(), body),
                    "Updated session and SSO authentication policy");
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, buildPolicySummary(request));
            return;
        }

        if ("/admin/usb-backup/status".equals(subpath) && "GET".equalsIgnoreCase(method)) {
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, usbBackupBridge.readStatus());
            return;
        }

        if ("/admin/usb-backup/action".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
            JsonObject updated = usbBackupBridge.submitAction(body, adminUsername);
            String usbAction = SessionLifecycleHelper.getJsonString(body, "action");
            auditAdminSession(request, adminUsername, "host_admin",
                    "usb_backup_" + (usbAction != null ? usbAction : "action"),
                    "UsbBackupBridge", "usb-backup", "USB Backup", HttpServletResponse.SC_OK, List.of(),
                    "Submitted USB backup action: " + (usbAction != null ? usbAction : "action"));
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, updated);
            return;
        }

        if ("/admin/usb-backup/backup-key".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            try {
                String keyMaterial = usbBackupBridge.exportBackupKey(adminUsername);
                auditAdminSession(request, adminUsername, "security", "export_backup_key", "BackupEncryptionKey",
                        "usb-backup-key", "USB Backup Encryption Key", HttpServletResponse.SC_OK, List.of(),
                        "Exported encrypted USB backup recovery key material");
                byte[] payload = (keyMaterial.endsWith("\n") ? keyMaterial : keyMaterial + "\n")
                        .getBytes(StandardCharsets.UTF_8);
                response.setStatus(HttpServletResponse.SC_OK);
                response.setContentType("text/plain; charset=utf-8");
                response.setHeader("Cache-Control", "no-store");
                response.setHeader("Content-Disposition", "attachment; filename=\"oscar-backup-key.txt\"");
                response.setContentLength(payload.length);
                response.getOutputStream().write(payload);
            } catch (IllegalStateException ise) {
                SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, ise.getMessage());
            }
            return;
        }

        SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_NOT_FOUND, "Unknown admin session endpoint");
    }

    private void auditAdminSession(HttpServletRequest request,
                                   String adminUsername,
                                   String category,
                                   String action,
                                   String targetType,
                                   String targetId,
                                   String targetName,
                                   int httpStatus,
                                   List<OscarSettingsAuditLog.FieldChange> changes,
                                   String summary) {
        if (settingsAuditLog == null) {
            return;
        }
        String clientIp = request != null ? request.getHeader("X-Forwarded-For") : "";
        if (clientIp == null || clientIp.isBlank()) {
            clientIp = request != null ? request.getRemoteAddr() : "";
        } else if (clientIp.contains(",")) {
            clientIp = clientIp.substring(0, clientIp.indexOf(',')).trim();
        }
        String authMode = credentialAuth.extractVerifiedTunnelRawUser(request) != null
                ? "trusted-tunnel"
                : "session";
        String outcome = httpStatus == 401 || httpStatus == 403 ? "denied"
                : (httpStatus >= 200 && httpStatus < 400 ? "success" : "error");
        settingsAuditLog.record(
                adminUsername,
                authMode,
                clientIp,
                category,
                action,
                targetType,
                targetId,
                targetName,
                outcome,
                httpStatus,
                changes != null ? changes : List.of(),
                summary
        );
    }

    private synchronized void updateSessionAndSsoPolicy(JsonObject body) {
        if (body.has("idleTimeoutSeconds") && body.get("idleTimeoutSeconds").isJsonPrimitive()) {
            int idle = body.get("idleTimeoutSeconds").getAsInt();
            if (idle < 0 || idle > 365 * 86_400)
                throw new IllegalArgumentException("idleTimeoutSeconds must be between 0 and 31536000");
            config.idleTimeoutSeconds = idle;
            sessionHelper.setIdleTimeoutMillis(Math.multiplyExact((long) idle, 1000L));
        }
        if (body.has("absoluteTimeoutSeconds") && body.get("absoluteTimeoutSeconds").isJsonPrimitive()) {
            int abs = body.get("absoluteTimeoutSeconds").getAsInt();
            if (abs < 0 || abs > 365 * 86_400)
                throw new IllegalArgumentException("absoluteTimeoutSeconds must be between 0 and 31536000");
            config.absoluteTimeoutSeconds = abs;
            sessionHelper.setAbsoluteTimeoutMillis(Math.multiplyExact((long) abs, 1000L));
        }
        if (body.has("allowKeepSignedIn") && body.get("allowKeepSignedIn").isJsonPrimitive()) {
            boolean allow = body.get("allowKeepSignedIn").getAsBoolean();
            config.allowKeepSignedIn = allow;
            sessionHelper.setAllowKeepSignedIn(allow);
        }
        if (body.has("persistentCookieMaxAgeSeconds") && body.get("persistentCookieMaxAgeSeconds").isJsonPrimitive()) {
            int maxAge = body.get("persistentCookieMaxAgeSeconds").getAsInt();
            if (maxAge < 3600 || maxAge > 5 * 365 * 86_400)
                throw new IllegalArgumentException("persistentCookieMaxAgeSeconds must be between 3600 and 157680000");
            config.persistentCookieMaxAgeSeconds = maxAge;
            sessionHelper.setPersistentCookieMaxAgeSeconds(maxAge);
        }
        if (body.has("webAuthnRpId")) {
            String rp = SessionLifecycleHelper.getJsonString(body, "webAuthnRpId");
            config.webAuthnRpId = rp == null ? "" : rp.trim().toLowerCase(Locale.ROOT);
        }
        if (body.has("oidcEnabled") && body.get("oidcEnabled").isJsonPrimitive()) {
            config.oidcEnabled = body.get("oidcEnabled").getAsBoolean();
        }
        if (body.has("oidcProviderName")) {
            String label = SessionLifecycleHelper.getJsonString(body, "oidcProviderName");
            config.oidcProviderName = (label == null || label.isBlank()) ? "Organization SSO" : label.trim();
        }
        if (body.has("oidcIssuerUrl")) {
            String iss = SessionLifecycleHelper.getJsonString(body, "oidcIssuerUrl");
            config.oidcIssuerUrl = iss == null ? "" : iss.trim();
        }
        if (body.has("oidcClientId")) {
            String cid = SessionLifecycleHelper.getJsonString(body, "oidcClientId");
            config.oidcClientId = cid == null ? "" : cid.trim();
        }
        if (body.has("oidcClientSecret")) {
            String sec = SessionLifecycleHelper.getJsonString(body, "oidcClientSecret");
            if (sec != null && !"[UNCHANGED]".equals(sec)) {
                config.oidcClientSecret = sec;
            }
        }
        if (body.has("oidcScopes")) {
            String scopes = SessionLifecycleHelper.getJsonString(body, "oidcScopes");
            config.oidcScopes = (scopes == null || scopes.isBlank()) ? "openid profile email groups" : scopes.trim();
        }
        if (body.has("oidcAdminGroup")) {
            String grp = SessionLifecycleHelper.getJsonString(body, "oidcAdminGroup");
            config.oidcAdminGroup = grp == null ? "" : grp.trim();
        }
        if (body.has("oidcOperatorGroup")) {
            String grp = SessionLifecycleHelper.getJsonString(body, "oidcOperatorGroup");
            config.oidcOperatorGroup = grp == null ? "" : grp.trim();
        }
        if (body.has("oidcDefaultRole")) {
            String defRole = SessionLifecycleHelper.getJsonString(body, "oidcDefaultRole");
            if (defRole != null && ("operator".equalsIgnoreCase(defRole) || "viewer".equalsIgnoreCase(defRole))) {
                config.oidcDefaultRole = defRole.toLowerCase(Locale.ROOT);
            }
        }
        if (body.has("oidcTrustedCaCertificatePath")) {
            String caPath = SessionLifecycleHelper.getJsonString(body, "oidcTrustedCaCertificatePath");
            config.oidcTrustedCaCertificatePath = caPath == null ? "" : caPath.trim();
        }
        if (body.has("externalIdentityConsoleUrl")) {
            String consoleUrl = SessionLifecycleHelper.getJsonString(body, "externalIdentityConsoleUrl");
            config.externalIdentityConsoleUrl = sanitizeExternalConsoleUrl(consoleUrl);
        }
        if (body.has("trustedTunnelSsoEnabled") && body.get("trustedTunnelSsoEnabled").isJsonPrimitive()) {
            config.trustedTunnelSsoEnabled = body.get("trustedTunnelSsoEnabled").getAsBoolean();
        }
        if (body.has("trustedTunnelUserHeader")) {
            String hdr = SessionLifecycleHelper.getJsonString(body, "trustedTunnelUserHeader");
            config.trustedTunnelUserHeader = (hdr == null || hdr.isBlank()) ? "X-Authentik-Username" : hdr.trim();
        }
        if (body.has("trustedTunnelGroupsHeader")) {
            String grpHdr = SessionLifecycleHelper.getJsonString(body, "trustedTunnelGroupsHeader");
            config.trustedTunnelGroupsHeader = (grpHdr == null || grpHdr.isBlank()) ? "X-Authentik-Groups" : grpHdr.trim();
        }
        if (body.has("trustedTunnelSharedSecret")) {
            String sec = SessionLifecycleHelper.getJsonString(body, "trustedTunnelSharedSecret");
            if (sec != null && !"[UNCHANGED]".equals(sec)) {
                if (!sec.isEmpty() && sec.length() < 16)
                    throw new IllegalArgumentException("Trusted tunnel shared secret must be at least 16 characters");
                config.trustedTunnelSharedSecret = sec;
            }
        }
        if (body.has("trustedTunnelAutoProvisionViewer") && body.get("trustedTunnelAutoProvisionViewer").isJsonPrimitive()) {
            config.trustedTunnelAutoProvisionViewer = body.get("trustedTunnelAutoProvisionViewer").getAsBoolean();
        }

        // Opt-in SIEM Syslog-over-TLS settings (validate all inputs before mutating config)
        boolean hasSyslogHost = body.has("syslogTlsHost");
        String validatedSyslogHost = null;
        if (hasSyslogHost) {
            String host = SessionLifecycleHelper.getJsonString(body, "syslogTlsHost");
            String trimmed = host == null ? "" : host.trim();
            if (!trimmed.isEmpty() && (trimmed.length() > 255 || SyslogTlsForwarder.containsControlOrWhitespace(trimmed))) {
                throw new IllegalArgumentException("syslogTlsHost must be a valid hostname or IP address without whitespace");
            }
            validatedSyslogHost = trimmed;
        }
        Integer validatedSyslogPort = null;
        if (body.has("syslogTlsPort") && body.get("syslogTlsPort").isJsonPrimitive()) {
            int port = body.get("syslogTlsPort").getAsInt();
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("syslogTlsPort must be between 1 and 65535");
            }
            validatedSyslogPort = port;
        }
        boolean hasSyslogCaPath = body.has("syslogTlsTrustedCaCertificatePath");
        String validatedSyslogCaPath = null;
        if (hasSyslogCaPath) {
            String caPath = SessionLifecycleHelper.getJsonString(body, "syslogTlsTrustedCaCertificatePath");
            validatedSyslogCaPath = SyslogTlsForwarder.validateCaCertificatePath(caPath);
        }
        Integer validatedSyslogFacility = null;
        if (body.has("syslogTlsFacility") && body.get("syslogTlsFacility").isJsonPrimitive()) {
            int facility = body.get("syslogTlsFacility").getAsInt();
            if (facility < 0 || facility > 23) {
                throw new IllegalArgumentException("syslogTlsFacility must be between 0 and 23");
            }
            validatedSyslogFacility = facility;
        }
        if (body.has("syslogTlsEnabled") && body.get("syslogTlsEnabled").isJsonPrimitive()) {
            config.syslogTlsEnabled = body.get("syslogTlsEnabled").getAsBoolean();
        }
        if (hasSyslogHost) {
            config.syslogTlsHost = validatedSyslogHost;
        }
        if (validatedSyslogPort != null) {
            config.syslogTlsPort = validatedSyslogPort;
        }
        if (hasSyslogCaPath) {
            config.syslogTlsTrustedCaCertificatePath = validatedSyslogCaPath;
        }
        if (validatedSyslogFacility != null) {
            config.syslogTlsFacility = validatedSyslogFacility;
        }
        if (body.has("syslogTlsAppName")) {
            String app = SessionLifecycleHelper.getJsonString(body, "syslogTlsAppName");
            config.syslogTlsAppName = SyslogTlsForwarder.sanitizeAppName(app);
        }
        if (body.has("syslogTlsForwardAuthFailures") && body.get("syslogTlsForwardAuthFailures").isJsonPrimitive()) {
            config.syslogTlsForwardAuthFailures = body.get("syslogTlsForwardAuthFailures").getAsBoolean();
        }
        syslogForwarder.reconfigure(config);

        if (hub != null && hub.getModuleRegistry() != null) {
            try {
                hub.getModuleRegistry().saveModulesConfiguration();
            } catch (Exception e) {
                log.warn("Could not save configuration after updating session policy", e);
            }
        }
    }

    private void renderCurrentSession(HttpServletRequest request,
                                      HttpServletResponse response,
                                      PersistedSession session) throws IOException {
        String username = session.username;
        UserProfileRecord profile = identityStore.ensureProfile(username);
        Set<String> roles = identityStore.getUserRoles(username);
        String primaryRole = identityStore.getPrimaryRole(username);
        boolean isAdmin = identityStore.isAdmin(username);
        boolean canAdjudicate = identityStore.canAdjudicate(username);
        String rpId = passkeyHandler.resolveRpId(request);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", username);
        payload.put("displayName", profile.displayName != null ? profile.displayName : username);
        payload.put("roles", new ArrayList<>(roles));
        payload.put("primaryRole", primaryRole);
        payload.put("isAdmin", isAdmin);
        payload.put("canAdjudicate", canAdjudicate);
        payload.put("isReadOnly", !canAdjudicate);
        payload.put("allowedViews", profile.allowedViews != null ? profile.allowedViews : List.of());
        payload.put("mustChangePassword", profile.mustChangePassword);
        payload.put("keepSignedIn", session.keepSignedIn);
        payload.put("authSource", profile.authSource != null ? profile.authSource : "local");
        payload.put("rpId", rpId);
        payload.put("rpIdSupported", isDomainRpId(rpId));
        payload.put("passkeyUserId", profile.passkeyUserId);
        payload.put("passkeyCount", profile.passkeys != null ? profile.passkeys.size() : 0);
        payload.put("idleTimeoutSeconds", (int) (sessionHelper.getIdleTimeoutMillis() / 1000L));
        payload.put("absoluteTimeoutSeconds", (int) (sessionHelper.getAbsoluteTimeoutMillis() / 1000L));
        SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, payload);
    }

    private Map<String, Object> buildAdminOverviewPayload(HttpServletRequest request) {
        List<Map<String, Object>> users = new ArrayList<>();
        for (UserProfileRecord p : identityStore.listHumanUsers()) {
            users.add(serializeAdminUserSummary(p));
        }

        List<Map<String, Object>> tokens = new ArrayList<>();
        for (FederationTokenRecord t : identityStore.listFederationTokens()) {
            tokens.add(serializeFederationToken(t));
        }

        List<Map<String, Object>> mobileTokens = new ArrayList<>();
        for (MobileTokenRecord t : identityStore.listMobileTokens()) {
            mobileTokens.add(serializeMobileToken(t));
        }

        Map<String, Object> recovery = new LinkedHashMap<>();
        Path bootstrapFile = Path.of("/run/secrets/oscar_admin_password");
        boolean bootstrapScrubbed = true;
        if (Files.isRegularFile(bootstrapFile)) {
            try {
                String content = Files.readString(bootstrapFile, StandardCharsets.UTF_8).trim();
                bootstrapScrubbed = content.isEmpty() || content.startsWith("# CONSUMED_AT_INIT");
            } catch (IOException ignored) {
                bootstrapScrubbed = true;
            }
        }
        recovery.put("bootstrapPasswordScrubbed", bootstrapScrubbed);
        recovery.put("identityStorePersisted", config.persistSessions);
        recovery.put("includedInBackupArchive", "oscar-state.tar.gz + deployment-secrets.tar.gz.enc (with remote-access/)");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("users", users);
        out.put("federationTokens", tokens);
        out.put("mobileTokens", mobileTokens);
        boolean viaPublicHubTunnel = credentialAuth.hasVerifiedTunnelSecret(request);
        String tlsSpki = viaPublicHubTunnel ? null : resolveTlsSpkiSha256(true);
        if (tlsSpki != null) {
            out.put("tlsSpkiSha256", tlsSpki);
        }
        out.put("policy", buildPolicySummary(request));
        out.put("recovery", recovery);
        return out;
    }

    private Map<String, Object> serializeAdminUserSummary(UserProfileRecord p) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("username", p.userId);
        item.put("displayName", p.displayName != null ? p.displayName : p.userId);
        item.put("role", identityStore.getPrimaryRole(p.userId));
        item.put("roles", new ArrayList<>(identityStore.getUserRoles(p.userId)));
        item.put("enabled", p.enabled);
        item.put("mustChangePassword", p.mustChangePassword);
        item.put("allowedViews", p.allowedViews != null ? p.allowedViews : List.of());
        item.put("authSource", p.authSource != null ? p.authSource : "local");
        item.put("passkeyCount", p.passkeys != null ? p.passkeys.size() : 0);
        item.put("activeSessions", identityStore.countActiveSessionsForUser(
                p.userId, sessionHelper.getIdleTimeoutMillis(), sessionHelper.getAbsoluteTimeoutMillis()));
        item.put("createdAt", p.createdAt);
        item.put("lastLoginAt", p.lastLoginAt);
        return item;
    }

    private static Map<String, Object> serializeFederationToken(FederationTokenRecord t) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", t.id);
        item.put("serviceUserId", t.serviceUserId);
        item.put("label", t.label);
        item.put("role", t.role);
        item.put("tokenPrefix", t.tokenPrefix);
        item.put("enabled", t.enabled);
        item.put("createdAt", t.createdAt);
        item.put("createdBy", t.createdBy);
        item.put("expiresAt", t.expiresAt);
        item.put("lastUsedAt", t.lastUsedAt);
        return item;
    }

    private static Map<String, Object> serializeMobileToken(MobileTokenRecord t) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", t.id);
        item.put("serviceUserId", t.serviceUserId);
        item.put("label", t.label);
        item.put("laneKey", t.laneKey);
        item.put("tokenPrefix", t.tokenPrefix);
        item.put("enabled", t.enabled);
        item.put("createdAt", t.createdAt);
        item.put("createdBy", t.createdBy);
        item.put("expiresAt", t.expiresAt);
        item.put("lastUsedAt", t.lastUsedAt);
        return item;
    }

    private Map<String, Object> buildPolicySummary(HttpServletRequest request) {
        String rpId = passkeyHandler.resolveRpId(request);
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("idleTimeoutSeconds", (int) (sessionHelper.getIdleTimeoutMillis() / 1000L));
        policy.put("absoluteTimeoutSeconds", (int) (sessionHelper.getAbsoluteTimeoutMillis() / 1000L));
        policy.put("persistSessions", config.persistSessions);
        policy.put("allowKeepSignedIn", sessionHelper.isAllowKeepSignedIn());
        policy.put("persistentCookieMaxAgeSeconds", sessionHelper.getPersistentCookieMaxAgeSeconds());
        policy.put("sameSite", sessionHelper.getSameSite());
        policy.put("secureCookie", sessionHelper.isSecureCookie());
        policy.put("webAuthnRpId", config.webAuthnRpId == null ? "" : config.webAuthnRpId);
        policy.put("effectiveRpId", rpId);
        policy.put("rpIdSupported", isDomainRpId(rpId));
        policy.put("oidcEnabled", config.oidcEnabled);
        policy.put("oidcProviderName", config.oidcProviderName);
        policy.put("oidcIssuerUrl", config.oidcIssuerUrl);
        policy.put("oidcClientId", config.oidcClientId);
        policy.put("oidcHasClientSecret", config.oidcClientSecret != null && !config.oidcClientSecret.isEmpty());
        policy.put("oidcScopes", config.oidcScopes);
        policy.put("oidcAdminGroup", config.oidcAdminGroup);
        policy.put("oidcOperatorGroup", config.oidcOperatorGroup);
        policy.put("oidcDefaultRole", config.oidcDefaultRole);
        policy.put("oidcTrustedCaCertificatePath",
                config.oidcTrustedCaCertificatePath == null ? "" : config.oidcTrustedCaCertificatePath);
        policy.put("externalIdentityConsoleUrl",
                config.externalIdentityConsoleUrl == null ? "" : config.externalIdentityConsoleUrl);
        policy.put("trustedTunnelSsoEnabled", config.trustedTunnelSsoEnabled);
        policy.put("trustedTunnelUserHeader",
                (config.trustedTunnelUserHeader == null || config.trustedTunnelUserHeader.isBlank())
                        ? "X-Authentik-Username"
                        : config.trustedTunnelUserHeader);
        policy.put("trustedTunnelGroupsHeader",
                (config.trustedTunnelGroupsHeader == null || config.trustedTunnelGroupsHeader.isBlank())
                        ? "X-Authentik-Groups"
                        : config.trustedTunnelGroupsHeader);
        policy.put("trustedTunnelHasSharedSecret",
                config.trustedTunnelSharedSecret != null && config.trustedTunnelSharedSecret.length() >= 16);
        policy.put("trustedTunnelAutoProvisionViewer", config.trustedTunnelAutoProvisionViewer);
        policy.put("syslogTlsEnabled", config.syslogTlsEnabled);
        policy.put("syslogTlsHost", config.syslogTlsHost == null ? "" : config.syslogTlsHost);
        policy.put("syslogTlsPort", config.syslogTlsPort);
        policy.put("syslogTlsTrustedCaCertificatePath",
                config.syslogTlsTrustedCaCertificatePath == null ? "" : config.syslogTlsTrustedCaCertificatePath);
        policy.put("syslogTlsFacility", config.syslogTlsFacility);
        policy.put("syslogTlsAppName",
                (config.syslogTlsAppName == null || config.syslogTlsAppName.isBlank())
                        ? SyslogTlsForwarder.DEFAULT_APP_NAME
                        : config.syslogTlsAppName);
        policy.put("syslogTlsForwardAuthFailures", config.syslogTlsForwardAuthFailures);
        policy.put("syslogTlsTelemetry", syslogForwarder.telemetrySummary());
        return policy;
    }

    // -------------------------------------------------------------------------
    // TLS SPKI Pinning (Legacy 1-Tier Self-Signed & 2-Tier Local Site Root CA)
    // -------------------------------------------------------------------------

    /**
     * Computes the Base64-encoded SHA-256 SubjectPublicKeyInfo (SPKI) pin of the active gateway TLS
     * certificate when mounted read-only (e.g. {@code /run/secrets/tls_certificate.pem} or
     * {@code OSCAR_TLS_CERT_PATH}) so OSCAR-MIKE QR pairing can pin air-gapped/LAN local-PKI nodes.
     */
    static String resolveTlsSpkiSha256() {
        return resolveTlsSpkiSha256(false);
    }

    static String resolveTlsSpkiSha256(boolean selfSignedOnly) {
        String configured = System.getProperty("oscar.tls.cert.path");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("OSCAR_TLS_CERT_PATH");
        }
        List<Path> candidates = new ArrayList<>();
        if (configured != null && !configured.isBlank()) {
            candidates.add(Path.of(configured.trim()));
        }
        candidates.add(Path.of("/run/secrets/tls_certificate.pem"));
        for (Path certPath : candidates) {
            if (!Files.isRegularFile(certPath))
                continue;
            try (InputStream in = Files.newInputStream(certPath)) {
                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                X509Certificate cert = (X509Certificate) cf.generateCertificate(in);
                if (cert != null && cert.getPublicKey() != null) {
                    if (selfSignedOnly && !isLocalPkiCertificate(cert, certPath, cf)) {
                        return null;
                    }
                    byte[] spki = cert.getPublicKey().getEncoded();
                    byte[] digest = MessageDigest.getInstance("SHA-256").digest(spki);
                    return Base64.getEncoder().encodeToString(digest);
                }
            } catch (Exception ignored) {
                // Non-critical: return null when TLS cert is unavailable (e.g. unit tests or external TLS)
            }
        }
        return null;
    }

    static boolean isLocalPkiCertificate(X509Certificate cert, Path certPath, CertificateFactory cf) {
        if (cert == null)
            return false;
        X500Principal subject = cert.getSubjectX500Principal();
        X500Principal issuer = cert.getIssuerX500Principal();
        if (subject == null || issuer == null)
            return false;
        // 1. Legacy 1-tier self-signed certificate
        if (subject.equals(issuer))
            return true;
        // 2. OSCAR v4.5.13+ 2-tier Local Site Root CA (single-RDN Issuer CN=OSCAR Local Root CA (<cn>))
        String issuerRfc2253 = issuer.getName(X500Principal.RFC2253);
        if (issuerRfc2253 != null && LOCAL_ROOT_CA_ISSUER_PATTERN.matcher(issuerRfc2253).matches())
            return true;
        // 3. Cryptographically verified by sibling local-ca.crt next to certPath if present
        Path siblingCa = (certPath != null && certPath.getParent() != null)
                ? certPath.getParent().resolve("local-ca.crt")
                : null;
        if (siblingCa != null && Files.isRegularFile(siblingCa)) {
            try (InputStream caIn = Files.newInputStream(siblingCa)) {
                X509Certificate caCert = (X509Certificate) cf.generateCertificate(caIn);
                if (caCert != null && caCert.getPublicKey() != null
                        && issuer.equals(caCert.getSubjectX500Principal())) {
                    cert.verify(caCert.getPublicKey());
                    return true;
                }
            } catch (Exception ignored) {
                // Sibling CA did not sign this leaf certificate
            }
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Preserved Package-Private Helpers & Test Hooks
    // -------------------------------------------------------------------------

    /**
     * True when this is a browser page load of the viewer (outside {@code /sensorhub}) by a user
     * whom the root file server would refuse, because no role of theirs grants any
     * {@code fileserver[...]} permission. Requests under {@code /sensorhub}, API calls and
     * nodes without access control or without a file server are left alone.
     */
    boolean isBlockedFromWebApp(HttpServletRequest request, String username) {
        if (securityManager == null || !securityManager.isAccessControlEnabled())
            return false;
        if (!"GET".equalsIgnoreCase(request.getMethod()) || !sessionHelper.acceptsHtml(request))
            return false;
        String uri = request.getRequestURI();
        if (uri == null || uri.equals("/sensorhub") || uri.startsWith("/sensorhub/"))
            return false;
        String ctx = request.getContextPath();
        if (ctx != null && !ctx.isEmpty() && !"/".equals(ctx))
            return false;

        IUserInfo user = securityManager.getUserInfo(username);
        if (user == null)
            return false;
        java.util.Collection<IPermission> modulePerms = securityManager.getAllModulePermissions();
        if (modulePerms == null)
            return false;
        boolean anyFileServer = false;
        for (IPermission perm : modulePerms) {
            if (perm == null || perm.getName() == null || !perm.getName().startsWith(FILESERVER_PERMISSION_PREFIX))
                continue;
            anyFileServer = true;
            try {
                if (securityManager.isAuthorized(user, new PermissionRequest(perm)))
                    return false;
            } catch (RuntimeException e) {
                log.debug("Cannot check web app access for {}: {}", username, e.getMessage());
                return false;
            }
        }
        return anyFileServer;
    }

    void setBasicAuthCacheConfigForTesting(LongSupplier clock, long ttlMs) {
        credentialAuth.setBasicAuthCacheConfigForTesting(clock, ttlMs);
    }

    long getBasicAuthCacheHitsForTesting() {
        return credentialAuth.getBasicAuthCacheHitsForTesting();
    }

    long getBasicAuthFullVerificationsForTesting() {
        return credentialAuth.getBasicAuthFullVerificationsForTesting();
    }

    int getBasicAuthCacheSizeForTesting() {
        return credentialAuth.getBasicAuthCacheSizeForTesting();
    }

    static String sanitizeExternalConsoleUrl(String rawUrl) {
        return SessionLifecycleHelper.sanitizeExternalConsoleUrl(rawUrl);
    }

    static boolean passkeyMatchesRpId(PasskeyRecord pk, String rpId) {
        return PasskeyAndInviteFlowHandler.passkeyMatchesRpId(pk, rpId);
    }

    static String extractRequestHost(HttpServletRequest request) {
        return PasskeyAndInviteFlowHandler.extractRequestHost(request);
    }

    static boolean matchesRpIdSuffix(String requestHost, String candidateRpId) {
        return PasskeyAndInviteFlowHandler.matchesRpIdSuffix(requestHost, candidateRpId);
    }

    static String deriveFederationHubRpId(String oidcIssuerUrl, String externalConsoleUrl) {
        return PasskeyAndInviteFlowHandler.deriveFederationHubRpId(oidcIssuerUrl, externalConsoleUrl);
    }

    static String selectEffectiveRpId(String requestHost,
                                      String configuredRpId,
                                      String envParentRpId,
                                      String oidcIssuerUrl,
                                      String externalConsoleUrl) {
        return PasskeyAndInviteFlowHandler.selectEffectiveRpId(
                requestHost, configuredRpId, envParentRpId, oidcIssuerUrl, externalConsoleUrl);
    }

    static boolean isDomainRpId(String rpId) {
        return PasskeyAndInviteFlowHandler.isDomainRpId(rpId);
    }

    static String normalizeSupportedLanguage(String raw) {
        return SessionLoginHtmlRenderer.normalizeSupportedLanguage(raw);
    }

    static boolean isRtlLanguage(String lang) {
        return SessionLoginHtmlRenderer.isRtlLanguage(lang);
    }

    static String directionForLanguage(String lang) {
        return SessionLoginHtmlRenderer.directionForLanguage(lang);
    }

    void close() {
        syslogForwarder.close();
        identityStore.closeInMemory();
    }
}
