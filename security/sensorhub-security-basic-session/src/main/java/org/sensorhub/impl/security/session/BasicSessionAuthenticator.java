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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.security.auth.Subject;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.eclipse.jetty.security.ServerAuthException;
import org.eclipse.jetty.security.UserAuthentication;
import org.eclipse.jetty.security.authentication.LoginAuthenticator;
import org.eclipse.jetty.server.Authentication;
import org.eclipse.jetty.server.UserIdentity;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.security.session.OscarIdentityStore.BulkEnrolledUser;
import org.sensorhub.impl.security.session.OscarIdentityStore.BulkEnrollmentOutcome;
import org.sensorhub.impl.security.session.OscarIdentityStore.BulkRowError;
import org.sensorhub.impl.security.session.OscarIdentityStore.BulkUserSpec;
import org.sensorhub.impl.security.session.OscarIdentityStore.CreatedFederationToken;
import org.sensorhub.impl.security.session.OscarIdentityStore.CreatedMobileToken;
import org.sensorhub.impl.security.session.OscarIdentityStore.CreatedOrResetUserResult;
import org.sensorhub.impl.security.session.OscarIdentityStore.EnrollmentInviteRecord;
import org.sensorhub.impl.security.session.OscarIdentityStore.FederationTokenRecord;
import org.sensorhub.impl.security.session.OscarIdentityStore.MobileTokenRecord;
import org.sensorhub.impl.security.session.OscarIdentityStore.IssuedEnrollmentInvite;
import org.sensorhub.impl.security.session.OscarIdentityStore.PasskeyMatch;
import org.sensorhub.impl.security.session.OscarIdentityStore.PasskeyRecord;
import org.sensorhub.impl.security.session.OscarIdentityStore.PendingChallenge;
import org.sensorhub.impl.security.session.OscarIdentityStore.PersistedSession;
import org.sensorhub.impl.security.session.OscarIdentityStore.UserProfileRecord;
import org.sensorhub.api.security.IPermission;
import org.sensorhub.impl.security.PermissionRequest;
import org.slf4j.Logger;

/**
 * Multi-method OSCAR session authenticator supporting:
 * <ul>
 *   <li>Disk-backed opaque sessions ({@code OSCAR_SESSION}) with optional {@code 0}-timeout "stay signed in until logout"</li>
 *   <li>Local PBKDF2 username + password sign-in (offline &amp; phone-free facility ready) with rate limiting</li>
 *   <li>Built-in FIDO2 / WebAuthn Passkeys &amp; Hardware Security Keys (Conditional UI + modal + self-service CRUD)</li>
 *   <li>Optional OpenID Connect (OIDC + PKCE) corporate SSO with automatic local offline fallback</li>
 *   <li>Optional verified Zero Trust tunnel / Authentik forward-auth header SSO ({@code X-Authentik-Username} + shared secret)</li>
 *   <li>Scoped {@code Bearer oscar_fed_...} federation service tokens for remote nodes</li>
 *   <li>Self-service account/passkey APIs and Administrator Users &amp; Access REST management</li>
 * </ul>
 */
public class BasicSessionAuthenticator extends LoginAuthenticator {
    private static final String AUTH_METHOD = "BASIC+SESSION";
    private static final String LOGIN_PATH = "/login";
    private static final String LOGIN_JS_PATH = "/login.js";
    private static final String LOGIN_WEBAUTHN_OPTIONS_PATH = "/login/webauthn/options";
    private static final String LOGIN_WEBAUTHN_VERIFY_PATH = "/login/webauthn/verify";
    private static final String LOGIN_OIDC_PATH = "/login/oidc";
    private static final String LOGIN_OIDC_CALLBACK_PATH = "/login/oidc/callback";
    private static final String LOGIN_PASSWORD_CHANGE_PATH = "/login/password-change";
    private static final String LOGIN_ENROLL_PATH = "/login/enroll";
    private static final String LOGIN_ENROLL_PASSWORD_PATH = "/login/enroll/password";
    private static final String LOGIN_ENROLL_PASSKEY_OPTIONS_PATH = "/login/enroll/passkey/options";
    private static final String LOGIN_ENROLL_PASSKEY_VERIFY_PATH = "/login/enroll/passkey/verify";
    private static final String LOGOUT_PATH = "/logout";
    private static final String SENSORHUB_LOGOUT_PATH = "/sensorhub/logout";
    private static final String ADMIN_LOGOUT_PATH = "/admin/logout";
    private static final String SENSORHUB_ADMIN_LOGOUT_PATH = "/sensorhub/admin/logout";
    private static final String SENSORHUB_ADMIN_PATH = "/sensorhub/admin";
    private static final String SESSION_PATH = "/session";
    private static final String SENSORHUB_SESSION_PATH = "/sensorhub/session";
    private static final String RESPONSE_SENT_ATTRIBUTE = BasicSessionAuthenticator.class.getName() + ".responseSent";
    private static final String LANGUAGE_COOKIE_NAME = "osh-language";
    private static final int LANGUAGE_COOKIE_MAX_AGE = 365 * 24 * 60 * 60;
    private static final int MAX_AUTH_HEADER_LENGTH = 16 * 1024;
    private static final int MAX_JSON_BODY_BYTES = 64 * 1024;
    private static final long PRUNE_INTERVAL_MILLIS = 60_000L;
    static final int MAX_BASIC_AUTH_CACHE_ENTRIES = 256;
    static final long DEFAULT_BASIC_AUTH_CACHE_TTL_MS = 30_000L;
    private static final byte[] BASIC_AUTH_CACHE_PEPPER = generateBasicAuthCachePepper();
    private static final String LOGIN_CSP =
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'self'; connect-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";

    private record CachedBasicAuth(byte[] digest, String storedHash, long expiresAtMillis) {}

    private enum LocalVerifyOutcome {
        FAILED,
        VERIFIED_FRESH,
        VERIFIED_CACHED
    }

    private static byte[] generateBasicAuthCachePepper() {
        byte[] pepper = new byte[32];
        new java.security.SecureRandom().nextBytes(pepper);
        return pepper;
    }

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final byte[] LOGIN_JS_BYTES = loadLoginJsResource();

    private final Logger log;
    private final ISensorHub hub;
    private final ISecurityManager securityManager;
    private final BasicSessionConfig config;
    private final OscarIdentityStore identityStore;
    private final UsbBackupControlBridge usbBackupBridge;
    private final OscarSettingsAuditLog settingsAuditLog;
    private final OidcClientHelper oidcClient;
    private final String cookieName;
    private final boolean secureCookie;
    private final String sameSite;
    private final String defaultRedirectPath;
    private final java.util.concurrent.ConcurrentHashMap<String, CachedBasicAuth> verifiedBasicAuthCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong basicAuthCacheHits =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong basicAuthFullVerifications =
            new java.util.concurrent.atomic.AtomicLong();

    private volatile java.util.function.LongSupplier basicAuthClock = System::currentTimeMillis;
    private volatile long basicAuthCacheTtlMs = DEFAULT_BASIC_AUTH_CACHE_TTL_MS;

    private volatile long idleTimeoutMillis;
    private volatile long absoluteTimeoutMillis;
    private volatile boolean allowKeepSignedIn;
    private volatile int persistentCookieMaxAgeSeconds;
    private volatile long nextPruneAt;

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
        if (config.cookieName == null || !config.cookieName.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+"))
            throw new IllegalArgumentException("Invalid session cookie name");
        if (config.idleTimeoutSeconds < 0 || config.absoluteTimeoutSeconds < 0)
            throw new IllegalArgumentException("Session timeouts must be zero or positive");
        if (config.sameSite == null || !(config.sameSite.equalsIgnoreCase("Strict")
                || config.sameSite.equalsIgnoreCase("Lax") || config.sameSite.equalsIgnoreCase("None")))
            throw new IllegalArgumentException("SameSite must be Strict, Lax, or None");
        if (config.sameSite.equalsIgnoreCase("None") && !config.secureCookie)
            throw new IllegalArgumentException("SameSite=None requires a secure cookie");
        if (!isSafeRedirectTarget(config.defaultRedirectPath))
            throw new IllegalArgumentException("Default redirect path must be a local absolute path");

        this.config = config;
        this.hub = hub;
        this.securityManager = securityManager;
        this.log = log;
        this.oidcClient = oidcClient;
        this.cookieName = config.cookieName;
        this.idleTimeoutMillis = Math.multiplyExact((long) config.idleTimeoutSeconds, 1000L);
        this.absoluteTimeoutMillis = Math.multiplyExact((long) config.absoluteTimeoutSeconds, 1000L);
        this.allowKeepSignedIn = config.allowKeepSignedIn;
        this.persistentCookieMaxAgeSeconds = config.persistentCookieMaxAgeSeconds > 0
                ? config.persistentCookieMaxAgeSeconds
                : 365 * 24 * 60 * 60;
        this.secureCookie = config.secureCookie;
        this.sameSite = Character.toUpperCase(config.sameSite.charAt(0))
                + config.sameSite.substring(1).toLowerCase(Locale.ROOT);
        this.defaultRedirectPath = config.defaultRedirectPath;
        this.identityStore = new OscarIdentityStore(
                hub,
                securityManager,
                identityStoreFile,
                config.persistSessions && identityStoreFile != null,
                log);
        if (hub != null) {
            ACTIVE_STORES.put(hub, this.identityStore);
        }
        this.usbBackupBridge = new UsbBackupControlBridge(identityStoreFile, log);
        this.settingsAuditLog = identityStoreFile != null
                ? new OscarSettingsAuditLog(identityStoreFile.resolveSibling(OscarSettingsAuditLog.AUDIT_FILENAME))
                : null;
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
        String authMode = request != null && request.getHeader("X-Oscar-Tunnel-Secret") != null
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

    private static byte[] loadLoginJsResource() {
        try (InputStream in = BasicSessionAuthenticator.class.getResourceAsStream("login.js")) {
            if (in == null)
                return new byte[0];
            return in.readAllBytes();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    public OscarIdentityStore getIdentityStore() {
        return identityStore;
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
            pruneExpiredSessions();
            String path = normalizedRequestPath(request);

            if (isLogoutPath(path)) {
                logout(request, response, path);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_JS_PATH.equals(path)) {
                serveLoginScript(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_WEBAUTHN_OPTIONS_PATH.equals(path)) {
                handleLoginWebAuthnOptions(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_WEBAUTHN_VERIFY_PATH.equals(path)) {
                handleLoginWebAuthnVerify(request, response);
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
                handleLoginEnrollPage(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_ENROLL_PASSWORD_PATH.equals(path)) {
                handleLoginEnrollPassword(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_ENROLL_PASSKEY_OPTIONS_PATH.equals(path)) {
                handleLoginEnrollPasskeyOptions(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_ENROLL_PASSKEY_VERIFY_PATH.equals(path)) {
                handleLoginEnrollPasskeyVerify(request, response);
                return Authentication.SEND_CONTINUE;
            }

            if (LOGIN_PATH.equals(path)) {
                identityStore.consumePendingBreakGlassReset();
                handleLogin(request, response);
                return Authentication.SEND_CONTINUE;
            }

            // 1. Stateless Federation Service Token (Authorization: Bearer oscar_fed_...)
            // Evaluated before ambient session cookies or Zero-Trust tunnel user headers so
            // cross-origin federated queries honor the token's least-privilege role, view scope,
            // and immediate revocation without overwriting human browser sessions.
            Authentication bearerAuth = authenticateBearerToken(request, response);
            if (bearerAuth != null) {
                return bearerAuth;
            }

            // 2. Existing opaque session cookie
            PersistedSession activeSession = resolveActiveSession(request, response);
            if (activeSession != null) {
                String verifiedTunnelUser = extractVerifiedTunnelRawUser(request);
                if (verifiedTunnelUser != null) {
                    String sanitizedTunnelUser = OidcClientHelper.sanitizeOidcUsername(verifiedTunnelUser);
                    if (!sanitizedTunnelUser.equalsIgnoreCase(activeSession.username)) {
                        identityStore.removeSession(readSessionCookie(request));
                        expireCookie(response);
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

                String sessionSubpath = extractSessionApiSubpath(path);
                UserProfileRecord profile = identityStore.getProfile(username);
                if (profile != null && profile.mustChangePassword) {
                    boolean allowedWhileMustChange = sessionSubpath != null
                            && (("".equals(sessionSubpath) && "GET".equalsIgnoreCase(request.getMethod()))
                                    || ("/account/password".equals(sessionSubpath)
                                            && "POST".equalsIgnoreCase(request.getMethod())));
                    if (!allowedWhileMustChange) {
                        if (sessionSubpath == null && acceptsHtml(request)
                                && "GET".equalsIgnoreCase(request.getMethod())) {
                            String target = buildContinueFromRequest(request);
                            String changeUrl = LOGIN_PASSWORD_CHANGE_PATH + "?continue="
                                    + URLEncoder.encode(redirectTarget(target), StandardCharsets.UTF_8);
                            response.sendRedirect(response.encodeRedirectURL(changeUrl));
                            return Authentication.SEND_CONTINUE;
                        }
                        sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                                "Password change required before accessing OSCAR resources.");
                        return Authentication.SEND_CONTINUE;
                    }
                }

                if (sessionSubpath != null) {
                    handleSessionApi(request, response, activeSession, sessionSubpath);
                    return Authentication.SEND_CONTINUE;
                }

                // A signed-in account that may not open the web app (for example a phone's
                // mobile-ingest upload account) would otherwise get a bare 403 from the root file
                // server on every page, with no way to sign out or switch users.
                if (isBlockedFromWebApp(request, username)) {
                    renderNoWebAccess(request, response, username);
                    return Authentication.SEND_CONTINUE;
                }

                return new UserAuthentication(AUTH_METHOD, withoutCredentials(username));
            }

            // 3. Trusted Zero Trust Tunnel / Forward-Auth Identity Header SSO (e.g., Authentik via Caddy)
            TunnelAuthResult tunnelAuth = authenticateTrustedTunnel(request, response);
            if (tunnelAuth != null) {
                if (tunnelAuth.authentication() == Authentication.SEND_FAILURE) {
                    return Authentication.SEND_FAILURE;
                }
                String sessionSubpath = extractSessionApiSubpath(path);
                if (sessionSubpath != null) {
                    PersistedSession created = tunnelAuth.session() != null
                            ? tunnelAuth.session()
                            : resolveActiveSession(request, response);
                    if (created != null) {
                        handleSessionApi(request, response, created, sessionSubpath);
                        return Authentication.SEND_CONTINUE;
                    }
                }
                return tunnelAuth.authentication();
            }

            // 4. HTTP Basic Authentication (API clients / legacy scripts)
            Authentication basicAuthentication = authenticateBasic(request, response);
            if (basicAuthentication != null)
                return basicAuthentication;

            if (!mandatory)
                return Authentication.NOT_CHECKED;

            if (acceptsHtml(request) && "GET".equalsIgnoreCase(request.getMethod())) {
                redirectToLogin(request, response);
                return Authentication.SEND_CONTINUE;
            }

            response.setHeader("WWW-Authenticate", "Basic realm=\"OpenSensorHub\"");
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return Authentication.SEND_CONTINUE;
        } catch (IOException e) {
            if (isClientDisconnect(e)) {
                log.debug("Client closed connection before authentication response completed: {}", e.getMessage());
            } else {
                log.error("Cannot complete authentication response", e);
            }
            return Authentication.SEND_FAILURE;
        }
    }

    private static boolean isClientDisconnect(Throwable err) {
        for (Throwable cur = err; cur != null; cur = cur.getCause()) {
            String cls = cur.getClass().getName();
            String msg = cur.getMessage();
            if (cls.endsWith("EofException")
                    || cur instanceof java.nio.channels.ClosedChannelException
                    || (msg != null && ("Closed".equalsIgnoreCase(msg.trim())
                            || msg.contains("Broken pipe")
                            || msg.contains("Connection reset")))) {
                return true;
            }
        }
        return false;
    }

    private PersistedSession resolveActiveSession(HttpServletRequest request, HttpServletResponse response) {
        String token = readSessionCookie(request);
        if (token == null)
            return null;
        PersistedSession session = identityStore.validateAndTouchSession(
                token, idleTimeoutMillis, absoluteTimeoutMillis);
        if (session == null) {
            expireCookie(response);
            return null;
        }
        return session;
    }

    public static final String ATTR_MOBILE_TOKEN_LANE_KEY = "oscar.mobileTokenLaneKey";
    private static final Map<ISensorHub, OscarIdentityStore> ACTIVE_STORES =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    public static OscarIdentityStore activeIdentityStoreForHub(ISensorHub hub) {
        return hub != null ? ACTIVE_STORES.get(hub) : null;
    }

    private static boolean isAuthorizedMobileTokenPath(String requestUri, String boundLaneKey) {
        if (requestUri == null || boundLaneKey == null || boundLaneKey.isBlank())
            return false;
        if (requestUri.contains("..") || requestUri.contains("\\") || requestUri.contains("%"))
            return false;
        String exactPrefix = "/sensorhub/buckets/mobile/" + boundLaneKey;
        if (requestUri.equals(exactPrefix))
            return true;
        if (!requestUri.startsWith(exactPrefix + "/"))
            return false;
        String rest = requestUri.substring(exactPrefix.length() + 1);
        return "live".equals(rest)
                || "event".equals(rest)
                || (rest.startsWith("event/") && rest.indexOf('/', 6) < 0 && rest.length() > 6);
    }

    private Authentication authenticateBearerToken(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.regionMatches(true, 0, "Bearer ", 0, 7))
            return null;
        if (authHeader.length() > MAX_AUTH_HEADER_LENGTH) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Authorization header is too large");
            return Authentication.SEND_FAILURE;
        }
        String rawToken = authHeader.substring(7).trim();
        // Stateless lane-bound OSCAR-MIKE mobile upload tokens (Authorization: Bearer oscar_mob_...).
        // Hard-scoped to /sensorhub/buckets/mobile/<boundLaneKey>[/live|/event[/<id>]] before any servlet runs.
        if (rawToken.startsWith(OscarIdentityStore.MOBILE_TOKEN_PREFIX)) {
            MobileTokenRecord mob = identityStore.authenticateMobileToken(rawToken);
            if (mob == null) {
                log.warn("Rejected invalid or expired Mobile Bearer token from {}", clientIp(request));
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                return Authentication.SEND_FAILURE;
            }
            if (!isAuthorizedMobileTokenPath(request.getRequestURI(), mob.laneKey)) {
                log.warn("Rejected Mobile Bearer token '{}' (bound to lane '{}') on unauthorized path '{}'",
                        mob.id, mob.laneKey, request.getRequestURI());
                response.sendError(HttpServletResponse.SC_FORBIDDEN,
                        "Mobile upload token is scoped strictly to lane " + mob.laneKey);
                return Authentication.SEND_FAILURE;
            }
            request.setAttribute(ATTR_MOBILE_TOKEN_LANE_KEY, mob.laneKey);
            return new UserAuthentication(AUTH_METHOD, withoutCredentials(mob.serviceUserId));
        }
        // Upstream Zero-Trust ingress proxies (e.g., Caddy + Authentik forward-auth, Istio, or
        // Cloudflare Access) validate their own edge JWT in Authorization: Bearer and forward the
        // header upstream alongside OSCAR_SESSION cookies or X-Oscar-Tunnel-Secret / X-Authentik-Username.
        // Only oscar_fed_* and oscar_mob_* tokens are OSCAR Bearer tokens; non-OSCAR Bearer headers
        // fall through to session-cookie / trusted-tunnel verification (and still fail 401 if neither
        // is valid), whereas any oscar_fed_* / oscar_mob_* token fails closed immediately on revocation or expiry.
        if (!rawToken.startsWith(OscarIdentityStore.FED_TOKEN_PREFIX)) {
            return null;
        }
        FederationTokenRecord fed = identityStore.authenticateFederationToken(rawToken);
        if (fed == null) {
            log.warn("Rejected invalid or expired Federation Bearer token from {}", clientIp(request));
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return Authentication.SEND_FAILURE;
        }
        return new UserAuthentication(AUTH_METHOD, withoutCredentials(fed.serviceUserId));
    }

    private record TunnelAuthResult(Authentication authentication, PersistedSession session) {}

    private String extractVerifiedTunnelRawUser(HttpServletRequest request) {
        if (!config.trustedTunnelSsoEnabled)
            return null;
        String sharedSecret = config.trustedTunnelSharedSecret;
        if (sharedSecret == null || sharedSecret.length() < 16)
            return null;

        String providedSecret = request.getHeader("X-Oscar-Tunnel-Secret");
        if (providedSecret == null || !MessageDigest.isEqual(
                sharedSecret.getBytes(StandardCharsets.UTF_8),
                providedSecret.getBytes(StandardCharsets.UTF_8))) {
            return null;
        }

        String headerName = (config.trustedTunnelUserHeader == null || config.trustedTunnelUserHeader.isBlank())
                ? "X-Authentik-Username"
                : config.trustedTunnelUserHeader.trim();
        String rawTunnelUser = request.getHeader(headerName);
        return (rawTunnelUser == null || rawTunnelUser.isBlank()) ? null : rawTunnelUser;
    }

    private TunnelAuthResult authenticateTrustedTunnel(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        String rawTunnelUser = extractVerifiedTunnelRawUser(request);
        if (rawTunnelUser == null)
            return null;

        String sanitizedUser = OidcClientHelper.sanitizeOidcUsername(rawTunnelUser);
        String username;
        try {
            username = identityStore.resolveExternalSsoUsernameOrRejectCollision(sanitizedUser);
        } catch (OscarIdentityStore.LocalAccountCollisionException collision) {
            log.warn("Rejected Trusted Tunnel SSO collision onto local account '{}': {}",
                    sanitizedUser, collision.getMessage());
            sendJsonError(response, HttpServletResponse.SC_FORBIDDEN, collision.getMessage());
            return new TunnelAuthResult(Authentication.SEND_FAILURE, null);
        } catch (SecurityException se) {
            log.warn("Rejected Trusted Tunnel SSO identity '{}': {}", sanitizedUser, se.getMessage());
            sendJsonError(response, HttpServletResponse.SC_FORBIDDEN, se.getMessage());
            return new TunnelAuthResult(Authentication.SEND_FAILURE, null);
        }

        String groupsHeaderName = (config.trustedTunnelGroupsHeader == null || config.trustedTunnelGroupsHeader.isBlank())
                ? "X-Authentik-Groups"
                : config.trustedTunnelGroupsHeader.trim();
        List<String> tunnelGroups = OidcClientHelper.parseTunnelGroupsHeader(request.getHeader(groupsHeaderName));

        if (!tunnelGroups.isEmpty()) {
            String mappedRole = OidcClientHelper.resolveRole(config, tunnelGroups);
            if (securityManager.getUserInfo(username) == null
                    && !config.trustedTunnelAutoProvisionViewer
                    && OscarIdentityStore.ROLE_VIEWER.equals(mappedRole)) {
                return null;
            }
            UserProfileRecord synced = identityStore.provisionOrSyncExternalUser(
                    username, rawTunnelUser.trim(), mappedRole, "tunnel");
            username = synced.userId;
        } else if (securityManager.getUserInfo(username) == null) {
            if (!config.trustedTunnelAutoProvisionViewer)
                return null;
            UserProfileRecord synced = identityStore.provisionOrSyncExternalUser(
                    username, rawTunnelUser.trim(), OscarIdentityStore.ROLE_VIEWER, "tunnel");
            username = synced.userId;
        }
        if (!identityStore.isUserActive(username))
            return null;

        PersistedSession created = recordAuthSuccessAndCreateSession(
                request, response, clientIp(request), username, true);
        return new TunnelAuthResult(new UserAuthentication(AUTH_METHOD, withoutCredentials(username)), created);
    }

    private Authentication authenticateBasic(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.regionMatches(true, 0, "Basic ", 0, 6))
            return null;
        if (authHeader.length() > MAX_AUTH_HEADER_LENGTH) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Authorization header is too large");
            return Authentication.SEND_FAILURE;
        }

        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(authHeader.substring(6).trim());
        } catch (IllegalArgumentException e) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Malformed Basic authorization header");
            return Authentication.SEND_FAILURE;
        }

        String credentials = new String(decoded, StandardCharsets.UTF_8);
        int separator = credentials.indexOf(':');
        if (separator <= 0) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Malformed Basic authorization header");
            return Authentication.SEND_FAILURE;
        }

        String rawUsername = credentials.substring(0, separator);
        if (OscarIdentityStore.isInternalServiceUser(rawUsername)) {
            log.warn("Rejected HTTP Basic authentication for internal service user '{}'", rawUsername);
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return Authentication.SEND_FAILURE;
        }

        String username = identityStore.resolveUsername(rawUsername);
        if (OscarIdentityStore.isInternalServiceUser(username)) {
            log.warn("Rejected HTTP Basic authentication for internal service user '{}'", username);
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return Authentication.SEND_FAILURE;
        }
        String password = credentials.substring(separator + 1);
        String remoteIp = clientIp(request);

        if (identityStore.isRateLimited(remoteIp, username)) {
            verifiedBasicAuthCache.remove(username);
            response.sendError(429, "Too many failed sign-in attempts. Please wait a minute and try again.");
            return Authentication.SEND_FAILURE;
        }

        LocalVerifyOutcome outcome = verifyBasicCredentialsWithCache(username, password, request);
        if (outcome == LocalVerifyOutcome.FAILED) {
            identityStore.recordAuthFailure(remoteIp, username);
            log.warn("Failed Basic authentication for user '{}'", username);
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return Authentication.SEND_FAILURE;
        }

        UserProfileRecord profile = identityStore.getProfile(username);
        if (profile != null && profile.mustChangePassword) {
            verifiedBasicAuthCache.remove(username);
            sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                    "Password change required before accessing OSCAR resources.");
            return Authentication.SEND_FAILURE;
        }

        UserIdentity identity = withoutCredentials(username);
        if (outcome == LocalVerifyOutcome.VERIFIED_FRESH) {
            recordAuthSuccessAndCreateSession(request, response, remoteIp, username, allowKeepSignedIn);
            log.debug("Created authentication session for user '{}'", username);
        }
        return new UserAuthentication(AUTH_METHOD, identity);
    }

    /**
     * Verifies HTTP Basic credentials with a bounded (max 256 entries), short-TTL
     * (30s) in-memory cache storing only a per-JVM-peppered SHA-256 digest bound
     * to the user's current stored password hash. Never stores plaintext passwords,
     * never caches failures, and auto-invalidates immediately on password rotation,
     * account disable, or rate-limit lockout.
     */
    private LocalVerifyOutcome verifyBasicCredentialsWithCache(String username, String password, HttpServletRequest request) {
        if (username == null || password == null || OscarIdentityStore.isInternalServiceUser(username))
            return LocalVerifyOutcome.FAILED;
        UserProfileRecord profile = identityStore.getProfile(username);
        if (profile != null && (!profile.enabled || OscarIdentityStore.isExternalSsoAuthSource(profile.authSource))) {
            verifiedBasicAuthCache.remove(username);
            return LocalVerifyOutcome.FAILED;
        }

        IUserInfo user = securityManager != null ? securityManager.getUserInfo(username) : null;
        String storedHash = user != null ? user.getPassword() : null;
        long now = basicAuthClock.getAsLong();

        if (storedHash != null && basicAuthCacheTtlMs > 0L
                && (profile == null || !profile.mustChangePassword)) {
            CachedBasicAuth cached = verifiedBasicAuthCache.get(username);
            if (cached != null) {
                byte[] expectedDigest = computeBasicAuthCacheDigest(username, storedHash, password);
                if (now < cached.expiresAtMillis()
                        && MessageDigest.isEqual(
                                cached.storedHash().getBytes(StandardCharsets.UTF_8),
                                storedHash.getBytes(StandardCharsets.UTF_8))
                        && MessageDigest.isEqual(cached.digest(), expectedDigest)) {
                    basicAuthCacheHits.incrementAndGet();
                    return LocalVerifyOutcome.VERIFIED_CACHED;
                }
                verifiedBasicAuthCache.remove(username, cached);
            }
        }

        basicAuthFullVerifications.incrementAndGet();
        boolean verified = verifyLocalCredentials(username, password, request);
        if (!verified) {
            verifiedBasicAuthCache.remove(username);
            return LocalVerifyOutcome.FAILED;
        }

        IUserInfo refreshedUser = securityManager != null ? securityManager.getUserInfo(username) : user;
        String effectiveHash = refreshedUser != null ? refreshedUser.getPassword() : storedHash;
        if (effectiveHash != null && basicAuthCacheTtlMs > 0L
                && (profile == null || !profile.mustChangePassword)) {
            putBasicAuthCacheEntry(
                    username,
                    new CachedBasicAuth(
                            computeBasicAuthCacheDigest(username, effectiveHash, password),
                            effectiveHash,
                            now + basicAuthCacheTtlMs),
                    now);
        }
        return LocalVerifyOutcome.VERIFIED_FRESH;
    }

    private void putBasicAuthCacheEntry(String username, CachedBasicAuth entry, long now) {
        if (verifiedBasicAuthCache.size() >= MAX_BASIC_AUTH_CACHE_ENTRIES && !verifiedBasicAuthCache.containsKey(username)) {
            verifiedBasicAuthCache.entrySet().removeIf(e -> now >= e.getValue().expiresAtMillis());
            if (verifiedBasicAuthCache.size() >= MAX_BASIC_AUTH_CACHE_ENTRIES) {
                String oldestKey = null;
                long oldestExpiry = Long.MAX_VALUE;
                for (Map.Entry<String, CachedBasicAuth> existing : verifiedBasicAuthCache.entrySet()) {
                    if (existing.getValue().expiresAtMillis() < oldestExpiry) {
                        oldestExpiry = existing.getValue().expiresAtMillis();
                        oldestKey = existing.getKey();
                    }
                }
                if (oldestKey != null) {
                    verifiedBasicAuthCache.remove(oldestKey);
                }
            }
        }
        verifiedBasicAuthCache.put(username, entry);
    }

    private static byte[] computeBasicAuthCacheDigest(String username, String storedHash, String password) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(BASIC_AUTH_CACHE_PEPPER);
            md.update((byte) 0);
            md.update(username.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(storedHash.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(password.getBytes(StandardCharsets.UTF_8));
            return md.digest();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable for Basic Auth cache digest", e);
        }
    }

    void setBasicAuthCacheConfigForTesting(java.util.function.LongSupplier clock, long ttlMs) {
        this.basicAuthClock = clock != null ? clock : System::currentTimeMillis;
        this.basicAuthCacheTtlMs = Math.max(0L, ttlMs);
        this.verifiedBasicAuthCache.clear();
    }

    long getBasicAuthCacheHitsForTesting() {
        return basicAuthCacheHits.get();
    }

    long getBasicAuthFullVerificationsForTesting() {
        return basicAuthFullVerifications.get();
    }

    int getBasicAuthCacheSizeForTesting() {
        return verifiedBasicAuthCache.size();
    }

    private boolean verifyLocalCredentials(String username, String password, HttpServletRequest request) {
        if (username == null || username.isBlank() || password == null || password.isEmpty())
            return false;
        if (OscarIdentityStore.isInternalServiceUser(username))
            return false;
        UserProfileRecord profile = identityStore.getProfile(username);
        if (profile != null && (!profile.enabled || OscarIdentityStore.isExternalSsoAuthSource(profile.authSource)))
            return false;

        // Authenticate strictly against BasicSecurityRealm + PasswordHasher; never delegate password
        // logins through OshLoginService's client-certificate/DN login path.
        IUserInfo user = securityManager != null ? securityManager.getUserInfo(username) : null;
        if (user == null || user.getPassword() == null || user.getPassword().isEmpty())
            return false;

        String storedHash = user.getPassword();
        if (!PasswordHasher.verifyPassword(storedHash, password))
            return false;

        if (PasswordHasher.needsRehash(storedHash)) {
            identityStore.upgradePasswordHashIfNeeded(username, password);
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // Form, WebAuthn & OIDC Login Flows
    // -------------------------------------------------------------------------

    private void serveLoginScript(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"GET".equalsIgnoreCase(request.getMethod()) && !"HEAD".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/javascript; charset=UTF-8");
        response.setContentLength(LOGIN_JS_BYTES.length);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        if (!"HEAD".equalsIgnoreCase(request.getMethod())) {
            response.getOutputStream().write(LOGIN_JS_BYTES);
        }
    }

    private void handleLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String redirectTarget = redirectTarget(request.getParameter("continue"));
        String explicitLang = normalizeSupportedLanguage(request.getParameter("lang"));
        String lang = explicitLang != null ? explicitLang : resolveLoginLanguage(request);
        if ("GET".equalsIgnoreCase(request.getMethod())) {
            if (explicitLang != null)
                setLanguageCookie(response, explicitLang);
            renderLogin(response, false, null, redirectTarget, lang);
            return;
        }
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }

        if (explicitLang != null)
            setLanguageCookie(response, explicitLang);
        String username = request.getParameter("username");
        String password = request.getParameter("password");
        boolean keepSignedIn = allowKeepSignedIn && !"false".equalsIgnoreCase(request.getParameter("keepSignedIn"))
                && (request.getParameter("keepSignedIn") != null || request.getParameter("keepSignedInPresent") == null);

        if (username == null || password == null || username.length() > 256 || password.length() > 4096
                || OscarIdentityStore.isInternalServiceUser(username)) {
            renderLogin(response, true, null, redirectTarget, lang);
            return;
        }
        username = identityStore.resolveUsername(username);
        if (OscarIdentityStore.isInternalServiceUser(username)) {
            renderLogin(response, true, null, redirectTarget, lang);
            return;
        }

        String remoteIp = clientIp(request);
        if (identityStore.isRateLimited(remoteIp, username)) {
            LoginCopy copy = LoginCopy.forLanguage(lang);
            renderLogin(response, true, copy.rateLimited, redirectTarget, lang);
            return;
        }

        if (!verifyLocalCredentials(username, password, request)) {
            identityStore.recordAuthFailure(remoteIp, username);
            log.warn("Failed form authentication for user '{}'", username);
            renderLogin(response, true, null, redirectTarget, lang);
            return;
        }

        recordAuthSuccessAndCreateSession(request, response, remoteIp, username, keepSignedIn);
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
        String redirectTarget = redirectTarget(request.getParameter("continue"));
        String lang = resolveLoginLanguage(request);
        LoginCopy copy = LoginCopy.forLanguage(lang);

        UserProfileRecord profile = identityStore.getProfile(username);
        if (profile != null && OscarIdentityStore.isExternalSsoAuthSource(profile.authSource)) {
            sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                    "Local password changes are disabled for external SSO accounts.");
            return;
        }
        boolean requireCurrentPassword = (profile == null || !profile.mustChangePassword);

        if ("GET".equalsIgnoreCase(request.getMethod())) {
            renderPasswordChange(response, HttpServletResponse.SC_OK, null, redirectTarget, copy, requireCurrentPassword);
            return;
        }
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }

        if (!requireSameOrigin(request, response, false, true)) {
            return;
        }

        String currentPassword = request.getParameter("currentPassword");
        String newPassword = request.getParameter("newPassword");
        String confirmPassword = request.getParameter("confirmPassword");
        if (newPassword == null || !newPassword.equals(confirmPassword)) {
            renderPasswordChange(response, HttpServletResponse.SC_BAD_REQUEST, copy.passwordMismatch,
                    redirectTarget, copy, requireCurrentPassword);
            return;
        }
        try {
            String currentToken = readSessionCookie(request);
            identityStore.completeForcedPasswordChange(username, currentPassword, newPassword, currentToken);
            verifiedBasicAuthCache.remove(username);
            response.sendRedirect(response.encodeRedirectURL(redirectTarget));
        } catch (SecurityException e) {
            renderPasswordChange(response, HttpServletResponse.SC_FORBIDDEN, e.getMessage(),
                    redirectTarget, copy, requireCurrentPassword);
        } catch (IllegalArgumentException e) {
            renderPasswordChange(response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage(),
                    redirectTarget, copy, requireCurrentPassword);
        }
    }

    private String defaultLandingForUser(UserProfileRecord profile) {
        if (profile != null && profile.allowedViews != null && !profile.allowedViews.isEmpty()) {
            return "/?view=" + URLEncoder.encode(profile.allowedViews.get(0), StandardCharsets.UTF_8);
        }
        return defaultRedirectPath;
    }

    private void handleLoginEnrollPage(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"GET".equalsIgnoreCase(request.getMethod()) && !"HEAD".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        String explicitLang = normalizeSupportedLanguage(request.getParameter("lang"));
        String lang = explicitLang != null ? explicitLang : resolveLoginLanguage(request);
        if (explicitLang != null)
            setLanguageCookie(response, explicitLang);

        String rawToken = request.getParameter("token");
        EnrollmentInviteRecord invite = identityStore.peekValidEnrollmentInvite(rawToken);
        if (invite == null) {
            renderEnrollPage(request, response, null, null, "/", lang, true, null);
            return;
        }
        UserProfileRecord profile = identityStore.ensureProfile(invite.username);
        String target = request.getParameter("continue") != null
                ? redirectTarget(request.getParameter("continue"))
                : defaultLandingForUser(profile);
        renderEnrollPage(request, response, rawToken.trim(), profile, target, lang, false, null);
    }

    private void handleLoginEnrollPassword(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        String lang = resolveLoginLanguage(request);
        LoginCopy copy = LoginCopy.forLanguage(lang);
        String rawToken = request.getParameter("token");
        EnrollmentInviteRecord invite = identityStore.peekValidEnrollmentInvite(rawToken);
        if (invite == null) {
            renderEnrollPage(request, response, null, null, "/", lang, true, null);
            return;
        }

        UserProfileRecord previewProfile = identityStore.ensureProfile(invite.username);
        String redirectTarget = request.getParameter("continue") != null
                ? redirectTarget(request.getParameter("continue"))
                : defaultLandingForUser(previewProfile);
        boolean keepSignedIn = allowKeepSignedIn && !"false".equalsIgnoreCase(request.getParameter("keepSignedIn"))
                && (request.getParameter("keepSignedIn") != null || request.getParameter("keepSignedInPresent") == null);

        String newPassword = request.getParameter("newPassword");
        String confirmPassword = request.getParameter("confirmPassword");
        if (newPassword == null || !newPassword.equals(confirmPassword)) {
            renderEnrollPage(request, response, rawToken.trim(), previewProfile, redirectTarget, lang, true, copy.passwordMismatch);
            return;
        }

        try {
            UserProfileRecord completed = identityStore.consumeInviteWithPassword(rawToken.trim(), newPassword);
            createSession(request, response, completed.userId, keepSignedIn);
            response.sendRedirect(response.encodeRedirectURL(redirectTarget));
        } catch (IllegalArgumentException | SecurityException e) {
            renderEnrollPage(request, response, rawToken.trim(), previewProfile, redirectTarget, lang, true, e.getMessage());
        }
    }

    private void handleLoginEnrollPasskeyOptions(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (!requireJsonSameOrigin(request, response))
            return;

        String rpId = resolveRpId(request);
        if (!isDomainRpId(rpId)) {
            sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                    "Passkeys require opening OSCAR via a domain name (such as oscar.local) rather than a raw IP address.");
            return;
        }

        JsonObject body = parseJsonBody(request);
        String rawToken = getJsonString(body, "token");
        EnrollmentInviteRecord invite = identityStore.peekValidEnrollmentInvite(rawToken);
        if (invite == null) {
            sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                    "Enrollment invite is invalid, expired, or has already been used.");
            return;
        }

        UserProfileRecord profile = identityStore.ensureProfile(invite.username);
        String redirectTarget = body.has("continue")
                ? redirectTarget(getJsonString(body, "continue"))
                : defaultLandingForUser(profile);
        boolean keepSignedIn = allowKeepSignedIn && getJsonBoolean(body, "keepSignedIn", true);

        PendingChallenge pending = identityStore.createChallenge(
                "webauthn-enroll",
                profile.userId,
                rpId,
                redirectTarget,
                keepSignedIn,
                null,
                rawToken.trim());

        Map<String, Object> opts = new LinkedHashMap<>();
        opts.put("challenge", pending.challenge());
        opts.put("rp", Map.of(
                "id", rpId,
                "name", (config.webAuthnRpName == null || config.webAuthnRpName.isBlank()) ? "OSCAR" : config.webAuthnRpName));
        opts.put("user", Map.of(
                "id", profile.passkeyUserId,
                "name", profile.userId,
                "displayName", (profile.displayName != null && !profile.displayName.isBlank()) ? profile.displayName : profile.userId));
        opts.put("pubKeyCredParams", List.of(
                Map.of("type", "public-key", "alg", WebAuthnCodec.COSE_ALG_ES256),
                Map.of("type", "public-key", "alg", WebAuthnCodec.COSE_ALG_RS256)));
        opts.put("timeout", 120_000);
        opts.put("attestation", "none");
        opts.put("authenticatorSelection", Map.of(
                "residentKey", "preferred",
                "userVerification", "preferred"));
        opts.put("excludeCredentials", List.of());
        sendJson(response, HttpServletResponse.SC_OK, opts);
    }

    private void handleLoginEnrollPasskeyVerify(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (!requireJsonSameOrigin(request, response))
            return;

        try {
            JsonObject body = parseJsonBody(request);
            String challengeToken = getJsonString(body, "challenge");
            String rawToken = getJsonString(body, "token");
            PendingChallenge pending = identityStore.consumeChallenge(challengeToken, "webauthn-enroll");
            if (pending == null || rawToken == null || !rawToken.trim().equals(pending.oidcNonce())) {
                sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "Passkey enrollment challenge expired. Reload and try again.");
                return;
            }

            JsonObject credObj = body.has("credential") && body.get("credential").isJsonObject()
                    ? body.getAsJsonObject("credential")
                    : null;
            JsonObject respObj = (credObj != null && credObj.has("response") && credObj.get("response").isJsonObject())
                    ? credObj.getAsJsonObject("response")
                    : null;
            String credId = getJsonString(credObj, "id");
            String clientDataJSON = getJsonString(respObj, "clientDataJSON");
            String attestationObject = getJsonString(respObj, "attestationObject");
            String customName = getJsonString(body, "name");
            List<String> transports = getJsonStringList(respObj != null ? respObj.get("transports") : null);

            if (credId == null || clientDataJSON == null || attestationObject == null) {
                sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "Incomplete WebAuthn registration response.");
                return;
            }

            WebAuthnCodec.VerifiedRegistration verified = WebAuthnCodec.verifyRegistration(
                    credId,
                    clientDataJSON,
                    attestationObject,
                    pending.challenge(),
                    pending.rpId(),
                    resolveAllowedOrigins(request, pending.rpId()),
                    false);

            UserProfileRecord completed = identityStore.consumeInviteWithPasskey(
                    rawToken.trim(), verified, customName, transports, null);
            createSession(request, response, completed.userId, pending.keepSignedIn());
            sendJson(response, HttpServletResponse.SC_OK, Map.of(
                    "enrolled", true,
                    "username", completed.userId,
                    "redirectUrl", pending.redirectTarget()));
        } catch (IllegalArgumentException | SecurityException e) {
            sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
        }
    }

    private void renderEnrollPage(HttpServletRequest request,
                                  HttpServletResponse response,
                                  String rawToken,
                                  UserProfileRecord profile,
                                  String redirectTarget,
                                  String lang,
                                  boolean failed,
                                  String errorMessage) throws IOException {
        LoginCopy copy = LoginCopy.forLanguage(lang);
        String welcomeTitle;
        String welcomeSub;
        String invalidInviteMsg;
        String passkeySetupBtn;
        String passkeyNamePlaceholder;
        switch (copy.lang) {
            case "es":
                welcomeTitle = "Activar cuenta de OSCAR";
                welcomeSub = "Configure una llave Passkey en un toque o elija su contrase\u00f1a privada.";
                invalidInviteMsg = "Este enlace de invitaci\u00f3n no es v\u00e1lido, ha caducado o ya se ha utilizado.";
                passkeySetupBtn = "Configurar Passkey e iniciar sesi\u00f3n (Recomendado)";
                passkeyNamePlaceholder = "Etiqueta opcional (ej. iPhone, Windows Hello o YubiKey)";
                break;
            case "fr":
                welcomeTitle = "Activer votre compte OSCAR";
                welcomeSub = "Enregistrez une cl\u00e9 Passkey en un geste ou choisissez votre mot de passe personnel.";
                invalidInviteMsg = "Ce lien d\u2019invitation est invalide, expir\u00e9 ou d\u00e9j\u00e0 utilis\u00e9.";
                passkeySetupBtn = "Configurer une cl\u00e9 Passkey et se connecter (Recommand\u00e9)";
                passkeyNamePlaceholder = "Libell\u00e9 facultatif (ex. iPhone, Windows Hello ou YubiKey)";
                break;
            case "el":
                welcomeTitle = "\u0395\u03bd\u03b5\u03c1\u03b3\u03bf\u03c0\u03bf\u03af\u03b7\u03c3\u03b7 \u03bb\u03bf\u03b3\u03b1\u03c1\u03b9\u03b1\u03c3\u03bc\u03bf\u03cd OSCAR";
                welcomeSub = "\u03a1\u03c5\u03b8\u03bc\u03af\u03c3\u03c4\u03b5 \u03ba\u03bb\u03b5\u03b9\u03b4\u03af Passkey \u03bc\u03b5 \u03ad\u03bd\u03b1 \u03ac\u03b3\u03b3\u03b9\u03b3\u03bc\u03b1 \u03ae \u03bf\u03c1\u03af\u03c3\u03c4\u03b5 \u03c0\u03c1\u03bf\u03c3\u03c9\u03c0\u03b9\u03ba\u03cc \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc.";
                invalidInviteMsg = "\u039f \u03c3\u03cd\u03bd\u03b4\u03b5\u03c3\u03bc\u03bf\u03c2 \u03c0\u03c1\u03cc\u03c3\u03ba\u03bb\u03b7\u03c3\u03b7\u03c2 \u03b4\u03b5\u03bd \u03b5\u03af\u03bd\u03b1\u03b9 \u03ad\u03b3\u03ba\u03c5\u03c1\u03bf\u03c2, \u03ad\u03c7\u03b5\u03b9 \u03bb\u03ae\u03be\u03b5\u03b9 \u03ae \u03ad\u03c7\u03b5\u03b9 \u03ae\u03b4\u03b7 \u03c7\u03c1\u03b7\u03c3\u03b9\u03bc\u03bf\u03c0\u03bf\u03b9\u03b7\u03b8\u03b5\u03af.";
                passkeySetupBtn = "\u03a1\u03cd\u03b8\u03bc\u03b9\u03c3\u03b7 Passkey & \u03c3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7 (\u03a3\u03c5\u03bd\u03b9\u03c3\u03c4\u03ac\u03c4\u03b1\u03b9)";
                passkeyNamePlaceholder = "\u03a0\u03c1\u03bf\u03b1\u03b9\u03c1\u03b5\u03c4\u03b9\u03ba\u03ae \u03b5\u03c4\u03b9\u03ba\u03ad\u03c4\u03b1 (\u03c0.\u03c7. iPhone, Windows Hello \u03ae YubiKey)";
                break;
            case "zh":
                welcomeTitle = "激活您的 OSCAR 账户";
                welcomeSub = "一键设置通行密钥（Passkey）或设置私人密码以完成登录。";
                invalidInviteMsg = "此注册邀请链接无效、已过期或已被使用。";
                passkeySetupBtn = "设置通行密钥并登录（推荐）";
                passkeyNamePlaceholder = "可选设备标签（例如 iPhone、Windows Hello 或 YubiKey）";
                break;
            case "hi":
                welcomeTitle = "अपना OSCAR खाता सक्रिय करें";
                welcomeSub = "साइन इन पूरा करने के लिए 1-टैप Passkey सेट करें या निजी पासवर्ड चुनें।";
                invalidInviteMsg = "यह नामांकन आमंत्रण लिंक अमान्य है, समाप्त हो चुका है या पहले ही उपयोग किया जा चुका है।";
                passkeySetupBtn = "Passkey सेट करें और साइन इन करें (अनुशंसित)";
                passkeyNamePlaceholder = "वैकल्पिक डिवाइस लेबल (उदा. iPhone, Windows Hello, या YubiKey)";
                break;
            case "ar":
                welcomeTitle = "تفعيل حساب OSCAR الخاص بك";
                welcomeSub = "قم بإعداد مفتاح مرور (Passkey) بلمسة واحدة أو اختر كلمة مرور خاصة لإتمام تسجيل الدخول.";
                invalidInviteMsg = "رابط دعوة التسجيل هذا غير صالح أو منتهي الصلاحية أو تم استخدامه بالفعل.";
                passkeySetupBtn = "إعداد مفتاح المرور وتسجيل الدخول (موصى به)";
                passkeyNamePlaceholder = "تسمية اختيارية للجهاز (مثل iPhone أو Windows Hello أو YubiKey)";
                break;
            case "bn":
                welcomeTitle = "আপনার OSCAR অ্যাকাউন্ট সক্রিয় করুন";
                welcomeSub = "সাইন ইন সম্পন্ন করতে ১-ট্যাপ Passkey সেট করুন অথবা একটি ব্যক্তিগত পাসওয়ার্ড বেছে নিন।";
                invalidInviteMsg = "এই নিবন্ধন আমন্ত্রণ লিঙ্কটি অবৈধ, মেয়াদোত্তীর্ণ বা ইতিমধ্যে ব্যবহৃত হয়েছে।";
                passkeySetupBtn = "Passkey সেট আপ ও সাইন ইন করুন (প্রস্তাবিত)";
                passkeyNamePlaceholder = "ঐচ্ছিক ডিভাইস লেবেল (যেমন iPhone, Windows Hello বা YubiKey)";
                break;
            case "pt":
                welcomeTitle = "Ative sua conta OSCAR";
                welcomeSub = "Configure uma chave de acesso (Passkey) com um toque ou escolha uma senha privada para concluir o acesso.";
                invalidInviteMsg = "Este link de convite de cadastro é inválido, expirou ou já foi utilizado.";
                passkeySetupBtn = "Configurar Passkey e entrar (Recomendado)";
                passkeyNamePlaceholder = "Rótulo opcional do dispositivo (ex.: iPhone, Windows Hello ou YubiKey)";
                break;
            case "ru":
                welcomeTitle = "Активация учетной записи OSCAR";
                welcomeSub = "Настройте ключ доступа (Passkey) в одно касание или задайте личный пароль для завершения входа.";
                invalidInviteMsg = "Эта ссылка-приглашение недействительна, просрочена или уже использована.";
                passkeySetupBtn = "Настроить Passkey и войти (Рекомендуется)";
                passkeyNamePlaceholder = "Необязательная метка устройства (например, iPhone, Windows Hello или YubiKey)";
                break;
            case "ur":
                welcomeTitle = "اپنا OSCAR اکاؤنٹ فعال کریں";
                welcomeSub = "سائن ان مکمل کرنے کے لیے 1-ٹیپ Passkey سیٹ کریں یا ذاتی پاس ورڈ منتخب کریں۔";
                invalidInviteMsg = "یہ اندراج دعوتی لنک غلط ہے، میعاد ختم ہو چکی ہے، یا پہلے ہی استعمال ہو چکا ہے۔";
                passkeySetupBtn = "Passkey سیٹ کریں اور سائن ان کریں (تجویز کردہ)";
                passkeyNamePlaceholder = "اختیاری ڈیوائس لیبل (مثلاً iPhone، Windows Hello، یا YubiKey)";
                break;
            default:
                welcomeTitle = "Activate your OSCAR account";
                welcomeSub = "Set up a 1-tap Passkey or choose a private password to finish signing in.";
                invalidInviteMsg = "This enrollment invite link is invalid, expired, or has already been used.";
                passkeySetupBtn = "Set Up Passkey & Sign In (Recommended)";
                passkeyNamePlaceholder = "Optional device label (e.g. iPhone, Windows Hello, or YubiKey)";
                break;
        }

        StringBuilder bodyHtml = new StringBuilder();
        bodyHtml.append("<!doctype html><html lang=\"").append(escapeHtml(copy.lang))
                .append("\" dir=\"").append(directionForLanguage(copy.lang)).append("\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>").append(escapeHtml(welcomeTitle)).append("</title><style>")
                .append("body{font:16px system-ui,-apple-system,sans-serif;background:#f4f6f8;color:#0f172a;display:grid;place-items:center;min-height:100vh;margin:0}")
                .append("main{background:#fff;padding:2rem;border-radius:.65rem;box-shadow:0 6px 24px #0f172a18;width:min(27rem,calc(100% - 2.5rem))}")
                .append("h1{margin:0 0 .3rem;font-size:1.45rem}p.sub{margin:0 0 1rem;color:#475569;font-size:.93rem}")
                .append(".badge-box{background:#f8fafc;border:1px solid #e2e8f0;border-radius:.45rem;padding:.75rem .9rem;margin-bottom:1rem;font-size:.9rem}")
                .append(".badge-box strong{color:#0f172a}")
                .append("label{display:block;margin-top:.95rem;font-weight:500;font-size:.92rem}")
                .append("input[type=text],input[type=password],button,a.btn-link{display:block;width:100%;box-sizing:border-box;font:inherit}")
                .append("input[type=text],input[type=password]{padding:.65rem .75rem;margin-top:.35rem;border:1px solid #cbd5e1;border-radius:.4rem}")
                .append(".pw-wrap{display:flex;gap:.4rem;margin-top:.35rem}.pw-wrap input{margin-top:0;flex:1}")
                .append(".pw-toggle{width:auto;padding:.65rem .75rem;margin:0;background:#f8fafc;border:1px solid #cbd5e1;border-radius:.4rem;cursor:pointer;font-size:.875rem}")
                .append(".checkbox-row{display:flex;align-items:center;gap:.55rem;margin-top:.95rem;font-weight:400;font-size:.9rem;color:#334155;cursor:pointer}")
                .append(".checkbox-row input{width:1.05rem;height:1.05rem;margin:0}")
                .append(".primary-btn{margin-top:.75rem;padding:.75rem;background:#0f4c81;color:#fff;border:none;border-radius:.4rem;font-weight:600;cursor:pointer;text-align:center;text-decoration:none}")
                .append(".primary-btn:hover{background:#0c3b66}")
                .append(".secondary-btn{margin-top:1.1rem;padding:.68rem;background:#fff;color:#0f172a;border:1px solid #94a3b8;border-radius:.4rem;font-weight:600;cursor:pointer}")
                .append(".secondary-btn:hover{background:#f8fafc}")
                .append(".divider{display:flex;align-items:center;gap:.65rem;color:#64748b;font-size:.82rem;margin:1.1rem 0}")
                .append(".divider::before,.divider::after{content:\"\";flex:1;border-top:1px solid #e2e8f0}")
                .append(".error{color:#b91c1c;background:#fef2f2;border:1px solid #fecaca;padding:.6rem .75rem;border-radius:.4rem;font-size:.9rem;margin:.75rem 0}")
                .append("</style></head><body><main><h1>").append(escapeHtml(welcomeTitle)).append("</h1>");

        if (rawToken == null || profile == null) {
            bodyHtml.append("<p class=\"error\" role=\"alert\">").append(escapeHtml(invalidInviteMsg)).append("</p>")
                    .append("<a class=\"btn-link primary-btn\" href=\"").append(LOGIN_PATH).append("\">")
                    .append(escapeHtml(copy.submit)).append("</a></main></body></html>");
            byte[] errBytes = bodyHtml.toString().getBytes(StandardCharsets.UTF_8);
            response.setStatus(HttpServletResponse.SC_GONE);
            response.setContentType("text/html; charset=UTF-8");
            response.setContentLength(errBytes.length);
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("Content-Security-Policy", LOGIN_CSP);
            response.setHeader("Referrer-Policy", "no-referrer");
            if (!"HEAD".equalsIgnoreCase(request.getMethod()))
                response.getOutputStream().write(errBytes);
            return;
        }

        String primaryRole = identityStore.getPrimaryRole(profile.userId);
        String scopeSummary = (profile.allowedViews == null || profile.allowedViews.isEmpty())
                ? "All Lanes"
                : String.join(", ", profile.allowedViews);
        boolean rpSupported = isDomainRpId(resolveRpId(request));

        bodyHtml.append("<p class=\"sub\">").append(escapeHtml(welcomeSub)).append("</p>")
                .append("<div class=\"badge-box\"><div><strong>")
                .append(escapeHtml(profile.displayName != null ? profile.displayName : profile.userId))
                .append("</strong> (@").append(escapeHtml(profile.userId)).append(")</div>")
                .append("<div style=\"margin-top:.25rem;color:#475569\">Role: <strong>")
                .append(escapeHtml(primaryRole.toUpperCase(Locale.ROOT)))
                .append("</strong> &middot; Gates: <strong>").append(escapeHtml(scopeSummary)).append("</strong></div></div>");

        if (failed && errorMessage != null) {
            bodyHtml.append("<p class=\"error\" role=\"alert\">").append(escapeHtml(errorMessage)).append("</p>");
        }

        if (rpSupported) {
            bodyHtml.append("<div id=\"enroll-passkey-section\" hidden>")
                    .append("<input id=\"enroll-passkey-name\" type=\"text\" maxlength=\"64\" placeholder=\"")
                    .append(escapeHtml(passkeyNamePlaceholder)).append("\">")
                    .append("<button type=\"button\" id=\"enroll-passkey-btn\" class=\"primary-btn\" data-error-msg=\"")
                    .append(escapeHtml(copy.passkeyFailed))
                    .append("\" data-blocked-msg=\"")
                    .append(escapeHtml(copy.passkeyBlocked)).append("\">")
                    .append(escapeHtml(passkeySetupBtn)).append("</button>")
                    .append("<p id=\"enroll-passkey-status\" class=\"error\" role=\"alert\" hidden></p>")
                    .append("<div class=\"divider\"><span>").append(escapeHtml(copy.orDivider)).append("</span></div>")
                    .append("</div>");
        }

        bodyHtml.append("<form method=\"post\" action=\"").append(LOGIN_ENROLL_PASSWORD_PATH).append("\">")
                .append("<input type=\"hidden\" id=\"enroll-token\" name=\"token\" value=\"").append(escapeHtml(rawToken)).append("\">")
                .append("<input type=\"hidden\" name=\"continue\" value=\"").append(escapeHtml(redirectTarget)).append("\">")
                .append("<label for=\"new-password\">").append(escapeHtml(copy.newPasswordLabel)).append(" (14+)</label>")
                .append("<div class=\"pw-wrap\">")
                .append("<input id=\"new-password\" name=\"newPassword\" type=\"password\" required minlength=\"14\" maxlength=\"512\"")
                .append(" autocomplete=\"new-password\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\">")
                .append("<button type=\"button\" id=\"toggle-new-password\" class=\"pw-toggle\" aria-controls=\"new-password\"")
                .append(" aria-pressed=\"false\" data-show-label=\"").append(escapeHtml(copy.showPassword)).append("\"")
                .append(" data-hide-label=\"").append(escapeHtml(copy.hidePassword)).append("\" hidden>")
                .append(escapeHtml(copy.showPassword)).append("</button></div>")
                .append("<label for=\"confirm-password\">").append(escapeHtml(copy.confirmPasswordLabel)).append("</label>")
                .append("<input id=\"confirm-password\" name=\"confirmPassword\" type=\"password\" required minlength=\"14\" maxlength=\"512\"")
                .append(" autocomplete=\"new-password\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\">");

        if (allowKeepSignedIn) {
            bodyHtml.append("<input type=\"hidden\" name=\"keepSignedInPresent\" value=\"1\">")
                    .append("<label class=\"checkbox-row\" for=\"keep-signed-in\">")
                    .append("<input id=\"keep-signed-in\" name=\"keepSignedIn\" type=\"checkbox\" value=\"true\" checked>")
                    .append("<span>").append(escapeHtml(copy.keepSignedIn)).append("</span></label>");
        }

        bodyHtml.append("<button type=\"submit\" class=\"").append(rpSupported ? "secondary-btn" : "primary-btn").append("\">")
                .append(escapeHtml(copy.savePasswordButton)).append("</button></form>")
                .append("<script src=\"").append(LOGIN_JS_PATH).append("\" defer></script></main></body></html>");

        byte[] outBytes = bodyHtml.toString().getBytes(StandardCharsets.UTF_8);
        response.setStatus(failed ? HttpServletResponse.SC_BAD_REQUEST : HttpServletResponse.SC_OK);
        response.setContentType("text/html; charset=UTF-8");
        response.setContentLength(outBytes.length);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Security-Policy", LOGIN_CSP);
        response.setHeader("Referrer-Policy", "no-referrer");
        if (!"HEAD".equalsIgnoreCase(request.getMethod())) {
            response.getOutputStream().write(outBytes);
        }
    }

    private void handleLoginWebAuthnOptions(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (!requireJsonSameOrigin(request, response))
            return;

        String rpId = resolveRpId(request);
        if (!isDomainRpId(rpId)) {
            sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                    "Passkeys require a domain name (such as oscar.local) rather than a raw IP address. Sign in with your password or open OSCAR via its hostname.");
            return;
        }

        JsonObject body = parseJsonBody(request);
        String usernameHint = getJsonString(body, "username");
        String redirectTarget = redirectTarget(getJsonString(body, "continue"));
        boolean keepSignedIn = allowKeepSignedIn && getJsonBoolean(body, "keepSignedIn", true);

        PendingChallenge pending = identityStore.createChallenge(
                "webauthn-login",
                usernameHint,
                rpId,
                redirectTarget,
                keepSignedIn,
                null,
                null);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("challenge", pending.challenge());
        out.put("rpId", rpId);
        out.put("timeout", 120_000);
        out.put("userVerification", "preferred");

        if (usernameHint != null && !usernameHint.isBlank()) {
            UserProfileRecord user = identityStore.getProfile(identityStore.resolveUsername(usernameHint.trim()));
            if (user != null && user.enabled && user.passkeys != null && !user.passkeys.isEmpty()) {
                List<Map<String, Object>> allowList = new ArrayList<>();
                for (PasskeyRecord pk : user.passkeys) {
                    if (!passkeyMatchesRpId(pk, rpId))
                        continue;
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("type", "public-key");
                    item.put("id", pk.id);
                    if (pk.transports != null && !pk.transports.isEmpty())
                        item.put("transports", pk.transports);
                    allowList.add(item);
                }
                if (!allowList.isEmpty())
                    out.put("allowCredentials", allowList);
            }
        }

        sendJson(response, HttpServletResponse.SC_OK, out);
    }

    private void handleLoginWebAuthnVerify(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (!requireJsonSameOrigin(request, response))
            return;

        String remoteIp = clientIp(request);
        if (identityStore.isRateLimited(remoteIp, null)) {
            sendJsonError(response, 429, "Too many sign-in attempts. Please wait a minute and try again.");
            return;
        }

        JsonObject body = parseJsonBody(request);
        String challengeToken = getJsonString(body, "challenge");
        PendingChallenge pending = identityStore.consumeChallenge(challengeToken, "webauthn-login");
        if (pending == null) {
            sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "Passkey sign-in challenge expired. Please try again.");
            return;
        }

        JsonObject credObj = body.has("credential") && body.get("credential").isJsonObject()
                ? body.getAsJsonObject("credential")
                : null;
        JsonObject respObj = (credObj != null && credObj.has("response") && credObj.get("response").isJsonObject())
                ? credObj.getAsJsonObject("response")
                : null;
        String credentialId = getJsonString(credObj, "id");
        String clientDataJSON = getJsonString(respObj, "clientDataJSON");
        String authenticatorData = getJsonString(respObj, "authenticatorData");
        String signature = getJsonString(respObj, "signature");

        if (credentialId == null || clientDataJSON == null || authenticatorData == null || signature == null) {
            sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "Incomplete WebAuthn assertion payload.");
            return;
        }

        PasskeyMatch match = identityStore.findPasskeyByCredentialId(credentialId);
        if (match == null) {
            // Per modern-web-guidance passkey-authentication: return HTTP 404 ONLY when
            // the credential has been deleted/unregistered on the server so the client
            // invokes PublicKeyCredential.signalUnknownCredential().
            Map<String, Object> notFound = new LinkedHashMap<>();
            notFound.put("unknownCredential", true);
            notFound.put("error", "This passkey is no longer registered on this OSCAR node.");
            sendJson(response, HttpServletResponse.SC_NOT_FOUND, notFound);
            return;
        }

        if (!identityStore.isUserActive(match.user().userId)) {
            identityStore.recordAuthFailure(remoteIp, match.user().userId);
            sendJsonError(response, HttpServletResponse.SC_UNAUTHORIZED, "Account is disabled.");
            return;
        }

        try {
            WebAuthnCodec.VerifiedAssertion verified = WebAuthnCodec.verifyAssertion(
                    clientDataJSON,
                    authenticatorData,
                    signature,
                    match.credential().publicKeyCose,
                    match.credential().signCount,
                    pending.challenge(),
                    pending.rpId(),
                    resolveAllowedOrigins(request, pending.rpId()),
                    false);

            identityStore.recordPasskeyAssertion(match.user().userId, credentialId, verified);

            boolean keepSignedIn = allowKeepSignedIn && getJsonBoolean(body, "keepSignedIn", pending.keepSignedIn());
            recordAuthSuccessAndCreateSession(request, response, remoteIp, match.user().userId, keepSignedIn);

            String target = redirectTarget(getJsonString(body, "continue"));
            if (target == null)
                target = pending.redirectTarget();
            if (match.user().mustChangePassword) {
                target = LOGIN_PASSWORD_CHANGE_PATH + "?continue="
                        + URLEncoder.encode(target, StandardCharsets.UTF_8);
            }

            Map<String, Object> ok = new LinkedHashMap<>();
            ok.put("authenticated", true);
            ok.put("username", match.user().userId);
            ok.put("redirectUrl", target);
            sendJson(response, HttpServletResponse.SC_OK, ok);
        } catch (IllegalArgumentException e) {
            identityStore.recordAuthFailure(remoteIp, match.user().userId);
            log.warn("Failed WebAuthn assertion for user '{}': {}", match.user().userId, e.getMessage());
            sendJsonError(response, HttpServletResponse.SC_UNAUTHORIZED, "Passkey verification failed.");
        }
    }

    private void handleOidcStart(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!config.oidcEnabled) {
            response.sendRedirect(LOGIN_PATH);
            return;
        }
        String redirectTarget = redirectTarget(request.getParameter("continue"));
        String lang = resolveLoginLanguage(request);
        boolean keepSignedIn = allowKeepSignedIn && !"false".equalsIgnoreCase(request.getParameter("keepSignedIn"));

        String codeVerifier = PasswordHasher.randomBase64Url(32);
        String nonce = PasswordHasher.randomBase64Url(24);
        PendingChallenge stateChallenge = identityStore.createChallenge(
                "oidc-login",
                null,
                resolveRpId(request),
                redirectTarget,
                keepSignedIn,
                codeVerifier,
                nonce);

        String callbackUri = buildExternalOrigin(request) + LOGIN_OIDC_CALLBACK_PATH;
        try {
            String authUrl = oidcClient.buildAuthorizationUrl(
                    config, callbackUri, stateChallenge.challenge(), nonce, codeVerifier);
            response.sendRedirect(authUrl);
        } catch (Exception e) {
            log.warn("OIDC discovery/redirect failed (internet/IdP may be offline): {}", e.getMessage());
            LoginCopy copy = LoginCopy.forLanguage(lang);
            renderLogin(response, true, copy.oidcUnavailable, redirectTarget, lang);
        }
    }

    private void handleOidcCallback(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String lang = resolveLoginLanguage(request);
        LoginCopy copy = LoginCopy.forLanguage(lang);
        if (!config.oidcEnabled) {
            response.sendRedirect(LOGIN_PATH);
            return;
        }

        String state = request.getParameter("state");
        String code = request.getParameter("code");
        PendingChallenge pending = identityStore.consumeChallenge(state, "oidc-login");
        if (pending == null || code == null || code.isBlank()) {
            renderLogin(response, true, copy.oidcUnavailable, defaultRedirectPath, lang);
            return;
        }

        String callbackUri = buildExternalOrigin(request) + LOGIN_OIDC_CALLBACK_PATH;
        try {
            OidcClientHelper.OidcUserClaims claims = oidcClient.exchangeCodeAndVerify(
                    config, code, callbackUri, pending.oidcNonce(), pending.oidcCodeVerifier());

            UserProfileRecord profile = identityStore.provisionOrSyncExternalUser(
                    claims.username, claims.displayName, claims.mappedRole, "oidc");
            if (!profile.enabled) {
                renderLogin(response, true, copy.error, pending.redirectTarget(), lang);
                return;
            }

            recordAuthSuccessAndCreateSession(
                    request, response, clientIp(request), profile.userId, pending.keepSignedIn());
            response.sendRedirect(response.encodeRedirectURL(pending.redirectTarget()));
        } catch (OscarIdentityStore.LocalAccountCollisionException collision) {
            log.warn("OIDC callback rejected due to local account collision: {}", collision.getMessage());
            renderLoginWithStatus(response, HttpServletResponse.SC_FORBIDDEN, collision.getMessage(),
                    pending.redirectTarget(), lang);
        } catch (Exception e) {
            log.warn("OIDC callback verification failed: {}", e.getMessage());
            renderLogin(response, true, copy.oidcUnavailable, pending.redirectTarget(), lang);
        }
    }

    // -------------------------------------------------------------------------
    // Authenticated Session, Self-Service Passkeys & Admin Users API
    // -------------------------------------------------------------------------

    private String extractSessionApiSubpath(String normalizedPath) {
        if (SESSION_PATH.equals(normalizedPath) || SENSORHUB_SESSION_PATH.equals(normalizedPath))
            return "";
        if (normalizedPath.startsWith(SESSION_PATH + "/"))
            return normalizedPath.substring(SESSION_PATH.length());
        if (normalizedPath.startsWith(SENSORHUB_SESSION_PATH + "/"))
            return normalizedPath.substring(SENSORHUB_SESSION_PATH.length());
        return null;
    }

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
            if (session.keepSignedIn && allowKeepSignedIn) {
                String rawCookie = readSessionCookie(request);
                if (rawCookie != null)
                    setSessionCookie(response, rawCookie, true);
            }
            renderCurrentSession(request, response, session);
            return;
        }

        if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
            boolean requireOriginProof = "/account/password".equals(subpath);
            if (!requireSameOrigin(request, response, true, requireOriginProof))
                return;
        }

        try {
            // Headless phone upload accounts are managed strictly by administrators;
            // block self-service password rotation and passkey registration so a stolen
            // phone credential cannot persist access across an admin password reset.
            if (subpath.startsWith("/account/")
                    && OscarIdentityStore.isPhoneUploadRole(identityStore.getPrimaryRole(username))) {
                sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                        "Self-service account credential changes are disabled for mobile-ingest phone accounts.");
                return;
            }

            // Self-service password change
            if ("/account/password".equals(subpath) && "POST".equalsIgnoreCase(method)) {
                JsonObject body = parseJsonBody(request);
                String currentPassword = getJsonString(body, "currentPassword");
                String newPassword = getJsonString(body, "newPassword");
                String keepToken = readSessionCookie(request);
                identityStore.changeOwnPassword(username, currentPassword, newPassword, keepToken);
                verifiedBasicAuthCache.remove(username);
                sendJson(response, HttpServletResponse.SC_OK, Map.of("updated", true));
                return;
            }

            // Self-service passkeys
            if ("/account/passkeys".equals(subpath) && "GET".equalsIgnoreCase(method)) {
                sendJson(response, HttpServletResponse.SC_OK, buildPasskeyListPayload(request, username));
                return;
            }

            if ("/account/passkeys/options".equals(subpath) && "POST".equalsIgnoreCase(method)) {
                String rpId = resolveRpId(request);
                if (!isDomainRpId(rpId)) {
                    sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                            "Passkeys require a domain name (for example oscar.local) rather than a raw IP address.");
                    return;
                }
                UserProfileRecord profile = identityStore.ensureProfile(username);
                PendingChallenge pending = identityStore.createChallenge(
                        "webauthn-register", username, rpId, "/", session.keepSignedIn, null, null);

                Map<String, Object> opts = new LinkedHashMap<>();
                opts.put("challenge", pending.challenge());
                opts.put("rp", Map.of(
                        "id", rpId,
                        "name", (config.webAuthnRpName == null || config.webAuthnRpName.isBlank()) ? "OSCAR" : config.webAuthnRpName));
                opts.put("user", Map.of(
                        "id", profile.passkeyUserId,
                        "name", profile.userId,
                        "displayName", (profile.displayName != null && !profile.displayName.isBlank()) ? profile.displayName : profile.userId));
                opts.put("pubKeyCredParams", List.of(
                        Map.of("type", "public-key", "alg", WebAuthnCodec.COSE_ALG_ES256),
                        Map.of("type", "public-key", "alg", WebAuthnCodec.COSE_ALG_RS256)));
                opts.put("timeout", 120_000);
                opts.put("attestation", "none");
                opts.put("authenticatorSelection", Map.of(
                        "residentKey", "preferred",
                        "userVerification", "preferred"));

                List<Map<String, Object>> exclude = new ArrayList<>();
                if (profile.passkeys != null) {
                    for (PasskeyRecord pk : profile.passkeys) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("type", "public-key");
                        item.put("id", pk.id);
                        if (pk.transports != null && !pk.transports.isEmpty())
                            item.put("transports", pk.transports);
                        exclude.add(item);
                    }
                }
                opts.put("excludeCredentials", exclude);
                sendJson(response, HttpServletResponse.SC_OK, opts);
                return;
            }

            if ("/account/passkeys/verify".equals(subpath) && "POST".equalsIgnoreCase(method)) {
                JsonObject body = parseJsonBody(request);
                String challengeToken = getJsonString(body, "challenge");
                PendingChallenge pending = identityStore.consumeChallenge(challengeToken, "webauthn-register");
                if (pending == null || !username.equals(pending.username())) {
                    sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "Passkey registration challenge expired.");
                    return;
                }
                JsonObject credObj = body.has("credential") && body.get("credential").isJsonObject()
                        ? body.getAsJsonObject("credential")
                        : null;
                JsonObject respObj = (credObj != null && credObj.has("response") && credObj.get("response").isJsonObject())
                        ? credObj.getAsJsonObject("response")
                        : null;
                String credId = getJsonString(credObj, "id");
                String clientDataJSON = getJsonString(respObj, "clientDataJSON");
                String attestationObject = getJsonString(respObj, "attestationObject");
                String customName = getJsonString(body, "name");
                List<String> transports = getJsonStringList(respObj != null ? respObj.get("transports") : null);

                if (credId == null || clientDataJSON == null || attestationObject == null) {
                    sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "Incomplete WebAuthn registration response.");
                    return;
                }

                WebAuthnCodec.VerifiedRegistration verified = WebAuthnCodec.verifyRegistration(
                        credId,
                        clientDataJSON,
                        attestationObject,
                        pending.challenge(),
                        pending.rpId(),
                        resolveAllowedOrigins(request, pending.rpId()),
                        false);

                identityStore.registerPasskey(username, verified, customName, transports);
                sendJson(response, HttpServletResponse.SC_OK, buildPasskeyListPayload(request, username));
                return;
            }

            if (subpath.startsWith("/account/passkeys/")) {
                String credId = urlDecodeSegment(subpath.substring("/account/passkeys/".length()));
                if ("PUT".equalsIgnoreCase(method)) {
                    JsonObject body = parseJsonBody(request);
                    identityStore.renamePasskey(username, credId, getJsonString(body, "name"));
                    sendJson(response, HttpServletResponse.SC_OK, buildPasskeyListPayload(request, username));
                    return;
                }
                if ("DELETE".equalsIgnoreCase(method)) {
                    boolean deleted = identityStore.deletePasskey(username, credId);
                    if (!deleted) {
                        sendJsonError(response, HttpServletResponse.SC_NOT_FOUND, "Passkey not found.");
                        return;
                    }
                    sendJson(response, HttpServletResponse.SC_OK, buildPasskeyListPayload(request, username));
                    return;
                }
            }

            // Admin-only routes
            if (subpath.startsWith("/admin/")) {
                if (!identityStore.isAdmin(username)) {
                    sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                            "Administrator privileges are required to manage OSCAR users and security policies.");
                    return;
                }
                handleAdminSessionApi(request, response, username, subpath, method);
                return;
            }

            sendJsonError(response, HttpServletResponse.SC_NOT_FOUND, "Unknown session endpoint");
        } catch (SecurityException e) {
            sendJsonError(response, HttpServletResponse.SC_FORBIDDEN, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
        }
    }

    private void handleAdminSessionApi(HttpServletRequest request,
                                       HttpServletResponse response,
                                       String adminUsername,
                                       String subpath,
                                       String method) throws IOException {
        if ("/admin/overview".equals(subpath) && "GET".equalsIgnoreCase(method)) {
            sendJson(response, HttpServletResponse.SC_OK, buildAdminOverviewPayload(request));
            return;
        }

        if ("/admin/users".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            JsonObject body = parseJsonBody(request);
            String newUsername = getJsonString(body, "username");
            String displayName = getJsonString(body, "displayName");
            String role = getJsonString(body, "role");
            List<String> allowedViews = getJsonStringList(body.get("allowedViews"));
            String password = getJsonString(body, "password");
            boolean mustChange = getJsonBoolean(body, "mustChangePassword", true);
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
            sendJson(response, HttpServletResponse.SC_CREATED, out);
            return;
        }

        if ("/admin/users/bulk".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            JsonObject body = parseJsonBody(request);
            boolean reissueExisting = getJsonBoolean(body, "reissueExisting", false);
            int inviteHours = body.has("inviteExpiresInHours") && body.get("inviteExpiresInHours").isJsonPrimitive()
                    ? body.get("inviteExpiresInHours").getAsInt()
                    : OscarIdentityStore.DEFAULT_INVITE_EXPIRY_HOURS;
            List<BulkUserSpec> specs = new ArrayList<>();
            if (body.has("users") && body.get("users").isJsonArray()) {
                for (JsonElement el : body.getAsJsonArray("users")) {
                    if (el != null && el.isJsonObject()) {
                        JsonObject rowObj = el.getAsJsonObject();
                        specs.add(new BulkUserSpec(
                                getJsonString(rowObj, "username"),
                                getJsonString(rowObj, "displayName"),
                                getJsonString(rowObj, "role"),
                                getJsonStringList(rowObj.get("allowedViews"))));
                    }
                }
            }
            BulkEnrollmentOutcome outcome = identityStore.bulkEnrollUsers(
                    specs, reissueExisting, inviteHours, adminUsername);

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
            sendJson(response, HttpServletResponse.SC_OK, out);
            return;
        }

        if (subpath.startsWith("/admin/users/")) {
            String remainder = subpath.substring("/admin/users/".length());
            if (remainder.endsWith("/reset-password") && "POST".equalsIgnoreCase(method)) {
                String targetUser = urlDecodeSegment(
                        remainder.substring(0, remainder.length() - "/reset-password".length()));
                JsonObject body = parseJsonBody(request);
                String explicitPassword = getJsonString(body, "password");
                boolean mustChange = getJsonBoolean(body, "mustChangePassword", true);
                int inviteHours = body.has("inviteExpiresInHours") && body.get("inviteExpiresInHours").isJsonPrimitive()
                        ? body.get("inviteExpiresInHours").getAsInt()
                        : OscarIdentityStore.DEFAULT_INVITE_EXPIRY_HOURS;
                CreatedOrResetUserResult reset = identityStore.adminResetPassword(
                        targetUser, explicitPassword, mustChange);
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
                sendJson(response, HttpServletResponse.SC_OK, out);
                return;
            }
            if (remainder.endsWith("/invite") && "POST".equalsIgnoreCase(method)) {
                String targetUser = urlDecodeSegment(
                        remainder.substring(0, remainder.length() - "/invite".length()));
                JsonObject body = parseJsonBody(request);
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
                sendJson(response, HttpServletResponse.SC_OK, out);
                return;
            }
            if (remainder.endsWith("/revoke-sessions") && "POST".equalsIgnoreCase(method)) {
                String targetUser = urlDecodeSegment(
                        remainder.substring(0, remainder.length() - "/revoke-sessions".length()));
                String keepToken = targetUser.equals(adminUsername) ? readSessionCookie(request) : null;
                int revoked = identityStore.revokeSessionsForUser(targetUser, keepToken);
                auditAdminSession(request, adminUsername, "user", "revoke_sessions", "UserAccount",
                        targetUser, targetUser, HttpServletResponse.SC_OK, List.of(),
                        "Revoked " + revoked + " active session(s) for user " + targetUser);
                sendJson(response, HttpServletResponse.SC_OK, Map.of("revokedSessions", revoked));
                return;
            }

            String targetUser = urlDecodeSegment(remainder);
            if ("PUT".equalsIgnoreCase(method)) {
                JsonObject body = parseJsonBody(request);
                String displayName = getJsonString(body, "displayName");
                String role = getJsonString(body, "role");
                Boolean enabled = body.has("enabled") && body.get("enabled").isJsonPrimitive()
                        ? body.get("enabled").getAsBoolean()
                        : null;
                List<String> allowedViews = body.has("allowedViews")
                        ? getJsonStringList(body.get("allowedViews"))
                        : null;
                UserProfileRecord beforeProfile = identityStore.getProfile(targetUser);
                String beforeRole = identityStore.getPrimaryRole(targetUser);
                UserProfileRecord updated = identityStore.updateUser(
                        adminUsername, targetUser, displayName, role, enabled, allowedViews);
                List<OscarSettingsAuditLog.FieldChange> userChanges = new ArrayList<>();
                if (role != null && !role.isBlank() && !java.util.Objects.equals(beforeRole, role)) {
                    userChanges.add(new OscarSettingsAuditLog.FieldChange("role", beforeRole, role));
                }
                if (enabled != null && (beforeProfile == null || beforeProfile.enabled != enabled)) {
                    userChanges.add(new OscarSettingsAuditLog.FieldChange("enabled",
                            beforeProfile != null ? String.valueOf(beforeProfile.enabled) : "", String.valueOf(enabled)));
                }
                if (displayName != null && (beforeProfile == null || !java.util.Objects.equals(beforeProfile.displayName, displayName))) {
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
                sendJson(response, HttpServletResponse.SC_OK, Map.of("user", serializeAdminUserSummary(updated)));
                return;
            }
            if ("DELETE".equalsIgnoreCase(method)) {
                identityStore.deleteUser(adminUsername, targetUser);
                auditAdminSession(request, adminUsername, "user", "delete", "UserAccount",
                        targetUser, targetUser, HttpServletResponse.SC_OK, List.of(),
                        "Deleted user account " + targetUser);
                sendJson(response, HttpServletResponse.SC_OK, Map.of("deleted", targetUser));
                return;
            }
        }

        if ("/admin/federation-tokens".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            JsonObject body = parseJsonBody(request);
            String label = getJsonString(body, "label");
            String role = getJsonString(body, "role");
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
            sendJson(response, HttpServletResponse.SC_CREATED, out);
            return;
        }

        if (subpath.startsWith("/admin/federation-tokens/") && "DELETE".equalsIgnoreCase(method)) {
            String tokenId = urlDecodeSegment(subpath.substring("/admin/federation-tokens/".length()));
            boolean revoked = identityStore.revokeFederationToken(tokenId);
            if (!revoked) {
                sendJsonError(response, HttpServletResponse.SC_NOT_FOUND, "Federation token not found.");
                return;
            }
            auditAdminSession(request, adminUsername, "token", "revoke", "FederationToken",
                    tokenId, tokenId, HttpServletResponse.SC_OK, List.of(),
                    "Revoked federation service token " + tokenId);
            sendJson(response, HttpServletResponse.SC_OK, Map.of("revoked", tokenId));
            return;
        }

        if ("/admin/mobile-tokens".equals(subpath) && "GET".equalsIgnoreCase(method)) {
            List<Map<String, Object>> mobTokens = new ArrayList<>();
            for (MobileTokenRecord t : identityStore.listMobileTokens()) {
                mobTokens.add(serializeMobileToken(t));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("mobileTokens", mobTokens);
            boolean viaPublicHubTunnel = request.getHeader("X-Oscar-Tunnel-Secret") != null;
            String spki = viaPublicHubTunnel ? null : resolveTlsSpkiSha256(true);
            if (spki != null) {
                out.put("tlsSpkiSha256", spki);
            }
            sendJson(response, HttpServletResponse.SC_OK, out);
            return;
        }

        if ("/admin/mobile-tokens".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            JsonObject body = parseJsonBody(request);
            String label = getJsonString(body, "label");
            String laneKey = getJsonString(body, "laneKey");
            int expiresInDays = body.has("expiresInDays") && body.get("expiresInDays").isJsonPrimitive()
                    ? body.get("expiresInDays").getAsInt()
                    : 0;
            CreatedMobileToken created = identityStore.createMobileToken(label, laneKey, expiresInDays, adminUsername);
            String baseUrl = resolveExternalBaseUrl(request);
            boolean viaPublicHubTunnel = request.getHeader("X-Oscar-Tunnel-Secret") != null;
            // Only embed a leaf SPKI pin automatically when accessed directly over a self-signed
            // LAN/air-gapped gateway cert (never pin the local self-signed cert when accessed
            // through an external CA-terminated Federation Hub reverse proxy).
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
            sendJson(response, HttpServletResponse.SC_CREATED, out);
            return;
        }

        if (subpath.startsWith("/admin/mobile-tokens/") && "PATCH".equalsIgnoreCase(method)) {
            String tokenId = urlDecodeSegment(subpath.substring("/admin/mobile-tokens/".length()));
            JsonObject body = parseJsonBody(request);
            if (!body.has("enabled") || !body.get("enabled").isJsonPrimitive()) {
                sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "Field 'enabled' (boolean) is required.");
                return;
            }
            boolean enabled = body.get("enabled").getAsBoolean();
            boolean updated = identityStore.setMobileTokenEnabled(tokenId, enabled);
            if (!updated) {
                sendJsonError(response, HttpServletResponse.SC_NOT_FOUND, "Mobile upload token not found.");
                return;
            }
            auditAdminSession(request, adminUsername, "token", enabled ? "enable" : "disable", "MobileUploadToken",
                    tokenId, tokenId, HttpServletResponse.SC_OK, List.of(),
                    (enabled ? "Enabled" : "Disabled") + " mobile upload token " + tokenId);
            sendJson(response, HttpServletResponse.SC_OK, Map.of("id", tokenId, "enabled", enabled));
            return;
        }

        if (subpath.startsWith("/admin/mobile-tokens/") && "DELETE".equalsIgnoreCase(method)) {
            String tokenId = urlDecodeSegment(subpath.substring("/admin/mobile-tokens/".length()));
            boolean revoked = identityStore.revokeMobileToken(tokenId);
            if (!revoked) {
                sendJsonError(response, HttpServletResponse.SC_NOT_FOUND, "Mobile upload token not found.");
                return;
            }
            auditAdminSession(request, adminUsername, "token", "revoke", "MobileUploadToken",
                    tokenId, tokenId, HttpServletResponse.SC_OK, List.of(),
                    "Revoked mobile upload token " + tokenId);
            sendJson(response, HttpServletResponse.SC_OK, Map.of("revoked", tokenId));
            return;
        }

        if ("/admin/policy".equals(subpath) && "PUT".equalsIgnoreCase(method)) {
            JsonObject body = parseJsonBody(request);
            updateSessionAndSsoPolicy(body);
            auditAdminSession(request, adminUsername, "security", "update_policy", "SessionSsoPolicy",
                    "session-policy", "Session & SSO Policy", HttpServletResponse.SC_OK,
                    OscarSettingsAuditLog.computeJsonDiff(new JsonObject(), body),
                    "Updated session and SSO authentication policy");
            sendJson(response, HttpServletResponse.SC_OK, buildPolicySummary(request));
            return;
        }

        if ("/admin/usb-backup/status".equals(subpath) && "GET".equalsIgnoreCase(method)) {
            sendJson(response, HttpServletResponse.SC_OK, usbBackupBridge.readStatus());
            return;
        }

        if ("/admin/usb-backup/action".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            JsonObject body = parseJsonBody(request);
            JsonObject updated = usbBackupBridge.submitAction(body, adminUsername);
            String usbAction = getJsonString(body, "action");
            auditAdminSession(request, adminUsername, "host_admin", "usb_backup_" + (usbAction != null ? usbAction : "action"),
                    "UsbBackupBridge", "usb-backup", "USB Backup", HttpServletResponse.SC_OK, List.of(),
                    "Submitted USB backup action: " + (usbAction != null ? usbAction : "action"));
            sendJson(response, HttpServletResponse.SC_OK, updated);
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
                sendJsonError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, ise.getMessage());
            }
            return;
        }

        sendJsonError(response, HttpServletResponse.SC_NOT_FOUND, "Unknown admin session endpoint");
    }

    private synchronized void updateSessionAndSsoPolicy(JsonObject body) {
        if (body.has("idleTimeoutSeconds") && body.get("idleTimeoutSeconds").isJsonPrimitive()) {
            int idle = body.get("idleTimeoutSeconds").getAsInt();
            if (idle < 0 || idle > 365 * 86_400)
                throw new IllegalArgumentException("idleTimeoutSeconds must be between 0 and 31536000");
            config.idleTimeoutSeconds = idle;
            this.idleTimeoutMillis = Math.multiplyExact((long) idle, 1000L);
        }
        if (body.has("absoluteTimeoutSeconds") && body.get("absoluteTimeoutSeconds").isJsonPrimitive()) {
            int abs = body.get("absoluteTimeoutSeconds").getAsInt();
            if (abs < 0 || abs > 365 * 86_400)
                throw new IllegalArgumentException("absoluteTimeoutSeconds must be between 0 and 31536000");
            config.absoluteTimeoutSeconds = abs;
            this.absoluteTimeoutMillis = Math.multiplyExact((long) abs, 1000L);
        }
        if (body.has("allowKeepSignedIn") && body.get("allowKeepSignedIn").isJsonPrimitive()) {
            boolean allow = body.get("allowKeepSignedIn").getAsBoolean();
            config.allowKeepSignedIn = allow;
            this.allowKeepSignedIn = allow;
        }
        if (body.has("persistentCookieMaxAgeSeconds") && body.get("persistentCookieMaxAgeSeconds").isJsonPrimitive()) {
            int maxAge = body.get("persistentCookieMaxAgeSeconds").getAsInt();
            if (maxAge < 3600 || maxAge > 5 * 365 * 86_400)
                throw new IllegalArgumentException("persistentCookieMaxAgeSeconds must be between 3600 and 157680000");
            config.persistentCookieMaxAgeSeconds = maxAge;
            this.persistentCookieMaxAgeSeconds = maxAge;
        }
        if (body.has("webAuthnRpId")) {
            String rp = getJsonString(body, "webAuthnRpId");
            config.webAuthnRpId = rp == null ? "" : rp.trim().toLowerCase(Locale.ROOT);
        }
        if (body.has("oidcEnabled") && body.get("oidcEnabled").isJsonPrimitive()) {
            config.oidcEnabled = body.get("oidcEnabled").getAsBoolean();
        }
        if (body.has("oidcProviderName")) {
            String label = getJsonString(body, "oidcProviderName");
            config.oidcProviderName = (label == null || label.isBlank()) ? "Organization SSO" : label.trim();
        }
        if (body.has("oidcIssuerUrl")) {
            String iss = getJsonString(body, "oidcIssuerUrl");
            config.oidcIssuerUrl = iss == null ? "" : iss.trim();
        }
        if (body.has("oidcClientId")) {
            String cid = getJsonString(body, "oidcClientId");
            config.oidcClientId = cid == null ? "" : cid.trim();
        }
        if (body.has("oidcClientSecret")) {
            String sec = getJsonString(body, "oidcClientSecret");
            if (sec != null && !"[UNCHANGED]".equals(sec)) {
                config.oidcClientSecret = sec;
            }
        }
        if (body.has("oidcScopes")) {
            String scopes = getJsonString(body, "oidcScopes");
            config.oidcScopes = (scopes == null || scopes.isBlank()) ? "openid profile email groups" : scopes.trim();
        }
        if (body.has("oidcAdminGroup")) {
            String grp = getJsonString(body, "oidcAdminGroup");
            config.oidcAdminGroup = grp == null ? "" : grp.trim();
        }
        if (body.has("oidcOperatorGroup")) {
            String grp = getJsonString(body, "oidcOperatorGroup");
            config.oidcOperatorGroup = grp == null ? "" : grp.trim();
        }
        if (body.has("oidcDefaultRole")) {
            String defRole = getJsonString(body, "oidcDefaultRole");
            if (defRole != null && ("operator".equalsIgnoreCase(defRole) || "viewer".equalsIgnoreCase(defRole))) {
                config.oidcDefaultRole = defRole.toLowerCase(Locale.ROOT);
            }
        }
        if (body.has("oidcTrustedCaCertificatePath")) {
            String caPath = getJsonString(body, "oidcTrustedCaCertificatePath");
            config.oidcTrustedCaCertificatePath = caPath == null ? "" : caPath.trim();
        }
        if (body.has("externalIdentityConsoleUrl")) {
            String consoleUrl = getJsonString(body, "externalIdentityConsoleUrl");
            config.externalIdentityConsoleUrl = sanitizeExternalConsoleUrl(consoleUrl);
        }
        if (body.has("trustedTunnelSsoEnabled") && body.get("trustedTunnelSsoEnabled").isJsonPrimitive()) {
            config.trustedTunnelSsoEnabled = body.get("trustedTunnelSsoEnabled").getAsBoolean();
        }
        if (body.has("trustedTunnelUserHeader")) {
            String hdr = getJsonString(body, "trustedTunnelUserHeader");
            config.trustedTunnelUserHeader = (hdr == null || hdr.isBlank()) ? "X-Authentik-Username" : hdr.trim();
        }
        if (body.has("trustedTunnelGroupsHeader")) {
            String grpHdr = getJsonString(body, "trustedTunnelGroupsHeader");
            config.trustedTunnelGroupsHeader = (grpHdr == null || grpHdr.isBlank()) ? "X-Authentik-Groups" : grpHdr.trim();
        }
        if (body.has("trustedTunnelSharedSecret")) {
            String sec = getJsonString(body, "trustedTunnelSharedSecret");
            if (sec != null && !"[UNCHANGED]".equals(sec)) {
                if (!sec.isEmpty() && sec.length() < 16)
                    throw new IllegalArgumentException("Trusted tunnel shared secret must be at least 16 characters");
                config.trustedTunnelSharedSecret = sec;
            }
        }
        if (body.has("trustedTunnelAutoProvisionViewer") && body.get("trustedTunnelAutoProvisionViewer").isJsonPrimitive()) {
            config.trustedTunnelAutoProvisionViewer = body.get("trustedTunnelAutoProvisionViewer").getAsBoolean();
        }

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
        String rpId = resolveRpId(request);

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
        payload.put("idleTimeoutSeconds", (int) (idleTimeoutMillis / 1000L));
        payload.put("absoluteTimeoutSeconds", (int) (absoluteTimeoutMillis / 1000L));
        sendJson(response, HttpServletResponse.SC_OK, payload);
    }

    private Map<String, Object> buildPasskeyListPayload(HttpServletRequest request, String username) {
        UserProfileRecord profile = identityStore.ensureProfile(username);
        String rpId = resolveRpId(request);
        List<Map<String, Object>> credentials = new ArrayList<>();
        List<String> acceptedIds = new ArrayList<>();
        if (profile.passkeys != null) {
            for (PasskeyRecord pk : profile.passkeys) {
                if (passkeyMatchesRpId(pk, rpId)) {
                    acceptedIds.add(pk.id);
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", pk.id);
                item.put("name", pk.name);
                item.put("rpId", pk.rpId);
                item.put("aaguid", pk.aaguid);
                item.put("authenticatorLabel", WebAuthnCodec.friendlyAuthenticatorName(pk.aaguid));
                item.put("backupEligible", pk.backupEligible);
                item.put("backupState", pk.backupState);
                item.put("createdAt", pk.createdAt);
                item.put("lastUsedAt", pk.lastUsedAt);
                credentials.add(item);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rpId", rpId);
        out.put("rpIdSupported", isDomainRpId(rpId));
        out.put("passkeyUserId", profile.passkeyUserId);
        out.put("acceptedCredentialIds", acceptedIds);
        out.put("passkeys", credentials);
        return out;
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
        boolean viaPublicHubTunnel = request.getHeader("X-Oscar-Tunnel-Secret") != null;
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
                p.userId, idleTimeoutMillis, absoluteTimeoutMillis));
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

    private static String resolveExternalBaseUrl(HttpServletRequest request) {
        String proto = request.getHeader("X-Forwarded-Proto");
        String scheme = (proto != null && !proto.isBlank()) ? proto.split(",")[0].trim() : request.getScheme();
        String host = request.getHeader("X-Forwarded-Host");
        if (host == null || host.isBlank()) {
            host = request.getHeader("Host");
        }
        if (host == null || host.isBlank()) {
            host = request.getServerName()
                    + ((request.getServerPort() > 0 && request.getServerPort() != 80 && request.getServerPort() != 443)
                            ? ":" + request.getServerPort() : "");
        }
        return scheme + "://" + host.trim();
    }

    /**
     * Computes the Base64-encoded SHA-256 SubjectPublicKeyInfo (SPKI) pin of the active gateway TLS
     * certificate when mounted read-only (e.g. {@code /run/secrets/tls_certificate.pem} or
     * {@code OSCAR_TLS_CERT_PATH}) so OSCAR-MIKE QR pairing can pin air-gapped/LAN self-signed nodes.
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
                    if (selfSignedOnly && cert.getSubjectX500Principal() != null
                            && !cert.getSubjectX500Principal().equals(cert.getIssuerX500Principal())) {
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

    private Map<String, Object> buildPolicySummary(HttpServletRequest request) {
        String rpId = resolveRpId(request);
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("idleTimeoutSeconds", (int) (idleTimeoutMillis / 1000L));
        policy.put("absoluteTimeoutSeconds", (int) (absoluteTimeoutMillis / 1000L));
        policy.put("persistSessions", config.persistSessions);
        policy.put("allowKeepSignedIn", allowKeepSignedIn);
        policy.put("persistentCookieMaxAgeSeconds", persistentCookieMaxAgeSeconds);
        policy.put("sameSite", sameSite);
        policy.put("secureCookie", secureCookie);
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
        return policy;
    }

    static String sanitizeExternalConsoleUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank())
            return "";
        String trimmed = rawUrl.trim();
        if (trimmed.length() > 512)
            throw new IllegalArgumentException("External SSO console URL is too long");
        final java.net.URI parsed;
        try {
            parsed = java.net.URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("External SSO console URL must be a valid https:// URL");
        }
        if (!"https".equalsIgnoreCase(parsed.getScheme())
                || parsed.getHost() == null
                || parsed.getHost().isBlank()
                || parsed.getRawUserInfo() != null) {
            throw new IllegalArgumentException("External SSO console URL must use https:// without embedded credentials");
        }
        return parsed.toASCIIString();
    }

    // -------------------------------------------------------------------------
    // No web access page (signed in, but the account may not open the viewer)
    // -------------------------------------------------------------------------

    /** Module type alias of the root file server that serves the OSCAR viewer. */
    static final String FILESERVER_PERMISSION_PREFIX = "fileserver[";

    /** title, body (with %s for the user), sign-out button; per login language. */
    private static final Map<String, String[]> NO_WEB_ACCESS_COPY = Map.ofEntries(
            Map.entry("en", new String[] {"No web access for this account", "You are signed in as %s, but this account cannot open the OSCAR web app. Sign out to sign in as a different user.", "Sign out and switch user"}),
            Map.entry("es", new String[] {"Sin acceso web para esta cuenta", "Ha iniciado sesi\u00f3n como %s, pero esta cuenta no puede abrir la aplicaci\u00f3n web de OSCAR. Cierre la sesi\u00f3n para entrar con otro usuario.", "Cerrar sesi\u00f3n y cambiar de usuario"}),
            Map.entry("fr", new String[] {"Pas d\u2019acc\u00e8s web pour ce compte", "Vous \u00eates connect\u00e9 en tant que %s, mais ce compte ne peut pas ouvrir l\u2019application web OSCAR. D\u00e9connectez-vous pour vous connecter avec un autre utilisateur.", "Se d\u00e9connecter et changer d\u2019utilisateur"}),
            Map.entry("el", new String[] {"\u03a7\u03c9\u03c1\u03af\u03c2 \u03c0\u03c1\u03cc\u03c3\u03b2\u03b1\u03c3\u03b7 web \u03b3\u03b9\u03b1 \u03b1\u03c5\u03c4\u03cc\u03bd \u03c4\u03bf\u03bd \u03bb\u03bf\u03b3\u03b1\u03c1\u03b9\u03b1\u03c3\u03bc\u03cc", "\u0388\u03c7\u03b5\u03c4\u03b5 \u03c3\u03c5\u03bd\u03b4\u03b5\u03b8\u03b5\u03af \u03c9\u03c2 %s, \u03b1\u03bb\u03bb\u03ac \u03b1\u03c5\u03c4\u03cc\u03c2 \u03bf \u03bb\u03bf\u03b3\u03b1\u03c1\u03b9\u03b1\u03c3\u03bc\u03cc\u03c2 \u03b4\u03b5\u03bd \u03bc\u03c0\u03bf\u03c1\u03b5\u03af \u03bd\u03b1 \u03b1\u03bd\u03bf\u03af\u03be\u03b5\u03b9 \u03c4\u03b7\u03bd \u03b5\u03c6\u03b1\u03c1\u03bc\u03bf\u03b3\u03ae web \u03c4\u03bf\u03c5 OSCAR. \u0391\u03c0\u03bf\u03c3\u03c5\u03bd\u03b4\u03b5\u03b8\u03b5\u03af\u03c4\u03b5 \u03b3\u03b9\u03b1 \u03bd\u03b1 \u03c3\u03c5\u03bd\u03b4\u03b5\u03b8\u03b5\u03af\u03c4\u03b5 \u03bc\u03b5 \u03ac\u03bb\u03bb\u03bf\u03bd \u03c7\u03c1\u03ae\u03c3\u03c4\u03b7.", "\u0391\u03c0\u03bf\u03c3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7 \u03ba\u03b1\u03b9 \u03b1\u03bb\u03bb\u03b1\u03b3\u03ae \u03c7\u03c1\u03ae\u03c3\u03c4\u03b7"}),
            Map.entry("zh", new String[] {"\u6b64\u5e10\u6237\u65e0\u7f51\u9875\u8bbf\u95ee\u6743\u9650", "\u60a8\u5df2\u4ee5 %s \u8eab\u4efd\u767b\u5f55\uff0c\u4f46\u6b64\u5e10\u6237\u65e0\u6cd5\u6253\u5f00 OSCAR \u7f51\u9875\u5e94\u7528\u3002\u8bf7\u9000\u51fa\u767b\u5f55\uff0c\u518d\u4ee5\u5176\u4ed6\u7528\u6237\u8eab\u4efd\u767b\u5f55\u3002", "\u9000\u51fa\u5e76\u5207\u6362\u7528\u6237"}),
            Map.entry("hi", new String[] {"\u0907\u0938 \u0916\u093e\u0924\u0947 \u0915\u0947 \u0932\u093f\u090f \u0935\u0947\u092c \u092a\u0939\u0941\u0901\u091a \u0928\u0939\u0940\u0902 \u0939\u0948", "\u0906\u092a %s \u0915\u0947 \u0930\u0942\u092a \u092e\u0947\u0902 \u0938\u093e\u0907\u0928 \u0907\u0928 \u0939\u0948\u0902, \u0932\u0947\u0915\u093f\u0928 \u092f\u0939 \u0916\u093e\u0924\u093e OSCAR \u0935\u0947\u092c \u0910\u092a \u0928\u0939\u0940\u0902 \u0916\u094b\u0932 \u0938\u0915\u0924\u093e\u0964 \u0915\u093f\u0938\u0940 \u0905\u0928\u094d\u092f \u0909\u092a\u092f\u094b\u0917\u0915\u0930\u094d\u0924\u093e \u0915\u0947 \u0930\u0942\u092a \u092e\u0947\u0902 \u0938\u093e\u0907\u0928 \u0907\u0928 \u0915\u0930\u0928\u0947 \u0915\u0947 \u0932\u093f\u090f \u0938\u093e\u0907\u0928 \u0906\u0909\u091f \u0915\u0930\u0947\u0902\u0964", "\u0938\u093e\u0907\u0928 \u0906\u0909\u091f \u0915\u0930\u0947\u0902 \u0914\u0930 \u0909\u092a\u092f\u094b\u0917\u0915\u0930\u094d\u0924\u093e \u092c\u0926\u0932\u0947\u0902"}),
            Map.entry("ar", new String[] {"\u0644\u0627 \u064a\u0648\u062c\u062f \u0648\u0635\u0648\u0644 \u0639\u0628\u0631 \u0627\u0644\u0648\u064a\u0628 \u0644\u0647\u0630\u0627 \u0627\u0644\u062d\u0633\u0627\u0628", "\u0644\u0642\u062f \u0633\u062c\u0651\u0644\u062a \u0627\u0644\u062f\u062e\u0648\u0644 \u0628\u0627\u0633\u0645 %s\u060c \u0644\u0643\u0646 \u0647\u0630\u0627 \u0627\u0644\u062d\u0633\u0627\u0628 \u0644\u0627 \u064a\u0645\u0643\u0646\u0647 \u0641\u062a\u062d \u062a\u0637\u0628\u064a\u0642 \u0627\u0644\u0648\u064a\u0628 OSCAR. \u0633\u062c\u0651\u0644 \u0627\u0644\u062e\u0631\u0648\u062c \u0644\u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062f\u062e\u0648\u0644 \u0628\u0645\u0633\u062a\u062e\u062f\u0645 \u0622\u062e\u0631.", "\u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062e\u0631\u0648\u062c \u0648\u062a\u0628\u062f\u064a\u0644 \u0627\u0644\u0645\u0633\u062a\u062e\u062f\u0645"}),
            Map.entry("bn", new String[] {"\u098f\u0987 \u0985\u09cd\u09af\u09be\u0995\u09be\u0989\u09a8\u09cd\u099f\u09c7\u09b0 \u0993\u09af\u09bc\u09c7\u09ac \u0985\u09cd\u09af\u09be\u0995\u09cd\u09b8\u09c7\u09b8 \u09a8\u09c7\u0987", "\u0986\u09aa\u09a8\u09bf %s \u09b9\u09bf\u09b8\u09c7\u09ac\u09c7 \u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u0995\u09b0\u09c7\u099b\u09c7\u09a8, \u0995\u09bf\u09a8\u09cd\u09a4\u09c1 \u098f\u0987 \u0985\u09cd\u09af\u09be\u0995\u09be\u0989\u09a8\u09cd\u099f\u099f\u09bf OSCAR \u0993\u09af\u09bc\u09c7\u09ac \u0985\u09cd\u09af\u09be\u09aa \u0996\u09c1\u09b2\u09a4\u09c7 \u09aa\u09be\u09b0\u09c7 \u09a8\u09be\u0964 \u0985\u09a8\u09cd\u09af \u09ac\u09cd\u09af\u09ac\u09b9\u09be\u09b0\u0995\u09be\u09b0\u09c0 \u09b9\u09bf\u09b8\u09c7\u09ac\u09c7 \u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u0995\u09b0\u09a4\u09c7 \u09b8\u09be\u0987\u09a8 \u0986\u0989\u099f \u0995\u09b0\u09c1\u09a8\u0964", "\u09b8\u09be\u0987\u09a8 \u0986\u0989\u099f \u0995\u09b0\u09c7 \u09ac\u09cd\u09af\u09ac\u09b9\u09be\u09b0\u0995\u09be\u09b0\u09c0 \u09ac\u09a6\u09b2\u09be\u09a8"}),
            Map.entry("pt", new String[] {"Sem acesso web para esta conta", "Voc\u00ea entrou como %s, mas esta conta n\u00e3o pode abrir o aplicativo web do OSCAR. Saia para entrar com outro usu\u00e1rio.", "Sair e trocar de usu\u00e1rio"}),
            Map.entry("ru", new String[] {"\u041d\u0435\u0442 \u0432\u0435\u0431-\u0434\u043e\u0441\u0442\u0443\u043f\u0430 \u0434\u043b\u044f \u044d\u0442\u043e\u0439 \u0443\u0447\u0451\u0442\u043d\u043e\u0439 \u0437\u0430\u043f\u0438\u0441\u0438", "\u0412\u044b \u0432\u043e\u0448\u043b\u0438 \u043a\u0430\u043a %s, \u043d\u043e \u044d\u0442\u0430 \u0443\u0447\u0451\u0442\u043d\u0430\u044f \u0437\u0430\u043f\u0438\u0441\u044c \u043d\u0435 \u043c\u043e\u0436\u0435\u0442 \u043e\u0442\u043a\u0440\u044b\u0442\u044c \u0432\u0435\u0431-\u043f\u0440\u0438\u043b\u043e\u0436\u0435\u043d\u0438\u0435 OSCAR. \u0412\u044b\u0439\u0434\u0438\u0442\u0435, \u0447\u0442\u043e\u0431\u044b \u0432\u043e\u0439\u0442\u0438 \u043f\u043e\u0434 \u0434\u0440\u0443\u0433\u0438\u043c \u043f\u043e\u043b\u044c\u0437\u043e\u0432\u0430\u0442\u0435\u043b\u0435\u043c.", "\u0412\u044b\u0439\u0442\u0438 \u0438 \u0441\u043c\u0435\u043d\u0438\u0442\u044c \u043f\u043e\u043b\u044c\u0437\u043e\u0432\u0430\u0442\u0435\u043b\u044f"}),
            Map.entry("ur", new String[] {"\u0627\u0633 \u0627\u06a9\u0627\u0624\u0646\u0679 \u06a9\u06d2 \u0644\u06cc\u06d2 \u0648\u06cc\u0628 \u0631\u0633\u0627\u0626\u06cc \u0646\u06c1\u06cc\u06ba \u06c1\u06d2", "\u0622\u067e %s \u06a9\u06d2 \u0637\u0648\u0631 \u067e\u0631 \u0633\u0627\u0626\u0646 \u0627\u0646 \u06c1\u06cc\u06ba\u060c \u0644\u06cc\u06a9\u0646 \u06cc\u06c1 \u0627\u06a9\u0627\u0624\u0646\u0679 OSCAR \u0648\u06cc\u0628 \u0627\u06cc\u067e \u0646\u06c1\u06cc\u06ba \u06a9\u06be\u0648\u0644 \u0633\u06a9\u062a\u0627\u06d4 \u06a9\u0633\u06cc \u062f\u0648\u0633\u0631\u06d2 \u0635\u0627\u0631\u0641 \u06a9\u06d2 \u0637\u0648\u0631 \u067e\u0631 \u0633\u0627\u0626\u0646 \u0627\u0646 \u06a9\u0631\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 \u0633\u0627\u0626\u0646 \u0622\u0624\u0679 \u06a9\u0631\u06cc\u06ba\u06d4", "\u0633\u0627\u0626\u0646 \u0622\u0624\u0679 \u06a9\u0631\u06cc\u06ba \u0627\u0648\u0631 \u0635\u0627\u0631\u0641 \u062a\u0628\u062f\u06cc\u0644 \u06a9\u0631\u06cc\u06ba"})
    );

    /**
     * True when this is a browser page load of the viewer (outside {@code /sensorhub}) by a user
     * whom the root file server would refuse, because no role of theirs grants any
     * {@code fileserver[...]} permission. Requests under {@code /sensorhub}, API calls and
     * nodes without access control or without a file server are left alone.
     */
    boolean isBlockedFromWebApp(HttpServletRequest request, String username) {
        if (securityManager == null || !securityManager.isAccessControlEnabled())
            return false;
        if (!"GET".equalsIgnoreCase(request.getMethod()) || !acceptsHtml(request))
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

    private void renderNoWebAccess(HttpServletRequest request, HttpServletResponse response, String username)
            throws IOException {
        String lang = resolveLoginLanguage(request);
        String[] copy = NO_WEB_ACCESS_COPY.getOrDefault(lang, NO_WEB_ACCESS_COPY.get("en"));
        String body = escapeHtml(copy[1]).replace("%s", "<strong>" + escapeHtml(username) + "</strong>");
        String dirAttr = isRtlLanguage(lang) ? " dir=\"rtl\"" : "";
        String page = "<!doctype html><html lang=\"" + escapeHtml(lang) + "\"" + dirAttr + "><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + escapeHtml(copy[0]) + "</title><style>"
                + "body{font:16px system-ui,-apple-system,sans-serif;background:#f4f6f8;color:#0f172a;"
                + "display:grid;place-items:center;min-height:100vh;margin:0}"
                + "main{background:#fff;padding:2rem;border-radius:.65rem;box-shadow:0 6px 24px #0f172a18;"
                + "width:min(25rem,calc(100% - 2.5rem))}"
                + "h1{margin:0 0 .75rem;font-size:1.4rem}p{margin:0 0 1.25rem;color:#334155;line-height:1.45}"
                + "a.btn{display:block;padding:.7rem;background:#0f4c81;color:#fff;border-radius:.4rem;"
                + "font-weight:600;text-align:center;text-decoration:none}a.btn:hover{background:#0c3b66}"
                + "</style></head><body><main><h1>" + escapeHtml(copy[0]) + "</h1>"
                + "<p>" + body + "</p>"
                + "<a class=\"btn\" href=\"" + LOGOUT_PATH + "\">" + escapeHtml(copy[2]) + "</a>"
                + "</main></body></html>";
        byte[] bodyBytes = page.getBytes(StandardCharsets.UTF_8);
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Security-Policy", LOGIN_CSP);
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setContentType("text/html; charset=UTF-8");
        response.setContentLength(bodyBytes.length);
        response.getOutputStream().write(bodyBytes);
    }

    // -------------------------------------------------------------------------
    // Logout & HTML Rendering
    // -------------------------------------------------------------------------

    private void logout(HttpServletRequest request, HttpServletResponse response, String normalizedPath)
            throws IOException {
        String token = readSessionCookie(request);
        if (token != null)
            identityStore.removeSession(token);
        expireCookie(response);
        HttpSession servletSession = request.getSession(false);
        try {
            request.logout();
        } catch (ServletException e) {
            log.warn("Cannot clear the servlet authentication state during logout", e);
        }
        if (servletSession != null) {
            try {
                servletSession.invalidate();
            } catch (IllegalStateException e) {
                log.debug("Servlet session was already invalidated during logout");
            }
        }

        if ("GET".equalsIgnoreCase(request.getMethod())) {
            String loginRedirect = resolveLogoutRedirectLocation(request, normalizedPath);
            response.sendRedirect(response.encodeRedirectURL(loginRedirect));
        } else {
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
        }
    }

    private String resolveLogoutRedirectLocation(HttpServletRequest request, String normalizedPath) {
        String explicitContinue = request.getParameter("continue");
        if (explicitContinue != null && !explicitContinue.isEmpty()) {
            if (!isSafeRedirectTarget(explicitContinue))
                return LOGIN_PATH;
            if (explicitContinue.equals(defaultRedirectPath))
                return LOGIN_PATH;
            return LOGIN_PATH + "?continue=" + URLEncoder.encode(explicitContinue, StandardCharsets.UTF_8);
        }

        if (isAdminScopedLogoutPath(normalizedPath) || isSameOriginAdminReferer(request)) {
            if (isSafeRedirectTarget(SENSORHUB_ADMIN_PATH) && !SENSORHUB_ADMIN_PATH.equals(defaultRedirectPath)) {
                return LOGIN_PATH + "?continue=" + URLEncoder.encode(SENSORHUB_ADMIN_PATH, StandardCharsets.UTF_8);
            }
        }
        return LOGIN_PATH;
    }

    private static boolean isLogoutPath(String path) {
        return LOGOUT_PATH.equals(path)
                || SENSORHUB_LOGOUT_PATH.equals(path)
                || ADMIN_LOGOUT_PATH.equals(path)
                || SENSORHUB_ADMIN_LOGOUT_PATH.equals(path);
    }

    private static boolean isAdminScopedLogoutPath(String path) {
        return ADMIN_LOGOUT_PATH.equals(path) || SENSORHUB_ADMIN_LOGOUT_PATH.equals(path);
    }

    private static boolean isSameOriginAdminReferer(HttpServletRequest request) {
        String referer = request.getHeader("Referer");
        if (referer == null || referer.isBlank())
            return false;
        try {
            java.net.URI uri = java.net.URI.create(referer.trim());
            String refHost = uri.getHost();
            if (refHost != null && !refHost.isBlank()) {
                String normalizedRefHost = refHost.startsWith("[") && refHost.endsWith("]")
                        ? refHost.substring(1, refHost.length() - 1)
                        : refHost;
                String explicitReqHost = extractExplicitRequestHost(request);
                if (explicitReqHost != null && !normalizedRefHost.equalsIgnoreCase(explicitReqHost))
                    return false;
            } else if (uri.getRawAuthority() != null && !uri.getRawAuthority().isBlank()) {
                return false;
            }
            String refPath = uri.getRawPath();
            if (!isSafeRedirectTarget(refPath))
                return false;
            return SENSORHUB_ADMIN_PATH.equals(refPath) || refPath.startsWith(SENSORHUB_ADMIN_PATH + "/");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String extractExplicitRequestHost(HttpServletRequest request) {
        String forwardedHost = request.getHeader("X-Forwarded-Host");
        String host = (forwardedHost != null && !forwardedHost.isBlank())
                ? forwardedHost.split(",")[0].trim()
                : request.getHeader("Host");
        if (host == null || host.isBlank())
            host = request.getServerName();
        if (host == null || host.isBlank())
            return null;
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            return end > 0 ? host.substring(1, end) : host;
        }
        int colon = host.indexOf(':');
        return (colon >= 0 ? host.substring(0, colon) : host).toLowerCase(Locale.ROOT);
    }

    private void renderLogin(HttpServletResponse response,
                             boolean failed,
                             String customError,
                             String redirectTarget,
                             String lang) throws IOException {
        renderLoginWithStatus(
                response,
                failed ? HttpServletResponse.SC_UNAUTHORIZED : HttpServletResponse.SC_OK,
                failed ? (customError != null ? customError : LoginCopy.forLanguage(lang).error) : null,
                redirectTarget,
                lang);
    }

    private void renderLoginWithStatus(HttpServletResponse response,
                                       int statusCode,
                                       String errorText,
                                       String redirectTarget,
                                       String lang) throws IOException {
        LoginCopy copy = LoginCopy.forLanguage(lang);
        String error = (errorText != null && !errorText.isBlank())
                ? "<p class=\"error\" role=\"alert\">" + escapeHtml(errorText) + "</p>"
                : "";
        String continueInput = "<input type=\"hidden\" name=\"continue\" value=\""
                + escapeHtml(redirectTarget) + "\">";
        String langInput = "<input type=\"hidden\" name=\"lang\" value=\""
                + escapeHtml(copy.lang) + "\">";
        String encodedContinue = URLEncoder.encode(redirectTarget, StandardCharsets.UTF_8);

        String keepSignedInHtml = "";
        if (allowKeepSignedIn) {
            keepSignedInHtml = "<input type=\"hidden\" name=\"keepSignedInPresent\" value=\"1\">"
                    + "<label class=\"checkbox-row\" for=\"keep-signed-in\">"
                    + "<input id=\"keep-signed-in\" name=\"keepSignedIn\" type=\"checkbox\" value=\"true\" checked>"
                    + "<span>" + escapeHtml(copy.keepSignedIn) + "</span></label>";
        }

        String passkeySection = "<div id=\"passkey-section\" class=\"alt-auth\" hidden>"
                + "<div class=\"divider\"><span>" + escapeHtml(copy.orDivider) + "</span></div>"
                + "<button type=\"button\" id=\"passkey-signin-btn\" class=\"secondary-btn\""
                + " data-unknown-msg=\"" + escapeHtml(copy.passkeyUnknown) + "\""
                + " data-error-msg=\"" + escapeHtml(copy.passkeyFailed) + "\""
                + " data-blocked-msg=\"" + escapeHtml(copy.passkeyBlocked) + "\">"
                + escapeHtml(copy.passkeySignIn) + "</button>"
                + "<p id=\"passkey-status\" class=\"error\" role=\"alert\" hidden></p>"
                + "</div>";

        String oidcSection = "";
        if (config.oidcEnabled && config.oidcIssuerUrl != null && !config.oidcIssuerUrl.isBlank()) {
            String provider = (config.oidcProviderName == null || config.oidcProviderName.isBlank())
                    ? "Organization SSO"
                    : config.oidcProviderName.trim();
            String ssoLabel = copy.ssoSignInPrefix + " " + provider;
            String oidcHref = LOGIN_OIDC_PATH + "?continue=" + escapeHtml(encodedContinue);
            oidcSection = "<div class=\"alt-auth\"><a class=\"sso-link\" href=\"" + oidcHref + "\">"
                    + escapeHtml(ssoLabel) + "</a></div>";
        }

        String langNav = "<nav class=\"langs\" aria-label=\"" + escapeHtml(copy.languageAria) + "\">"
                + renderLanguageLink("en", "English", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("es", "Espa\u00f1ol", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("fr", "Fran\u00e7ais", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("el", "\u0395\u03bb\u03bb\u03b7\u03bd\u03b9\u03ba\u03ac", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("zh", "\u4e2d\u6587", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("hi", "\u0939\u093f\u0928\u094d\u0926\u0940", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("ar", "\u0627\u0644\u0639\u0631\u0628\u064a\u0629", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("bn", "\u09ac\u09be\u0982\u09b2\u09be", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("pt", "Portugu\u00eas", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("ru", "\u0420\u0443\u0441\u0441\u043a\u0438\u0439", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("ur", "\u0627\u0631\u062f\u0648", copy.lang, encodedContinue)
                + "</nav>";

        String page = "<!doctype html><html lang=\"" + escapeHtml(copy.lang)
                + "\" dir=\"" + directionForLanguage(copy.lang) + "\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + escapeHtml(copy.title) + "</title><style>"
                + "body{font:16px system-ui,-apple-system,sans-serif;background:#f4f6f8;color:#0f172a;"
                + "display:grid;place-items:center;min-height:100vh;margin:0}"
                + "main{background:#fff;padding:2rem;border-radius:.65rem;box-shadow:0 6px 24px #0f172a18;"
                + "width:min(26rem,calc(100% - 2.5rem))}"
                + "h1{margin:0 0 .25rem;font-size:1.6rem;letter-spacing:.02em}p.sub{margin:0 0 1rem;color:#475569}"
                + "label{display:block;margin-top:1rem;font-weight:500;font-size:.95rem}"
                + "input[type=text],input[type=password],button,.sso-link{display:block;width:100%;box-sizing:border-box;font:inherit}"
                + "input[type=text],input[type=password]{padding:.65rem .75rem;margin-top:.35rem;border:1px solid #cbd5e1;border-radius:.4rem}"
                + "input:focus{outline:2px solid #0f4c81;outline-offset:1px}"
                + ".pw-wrap{position:relative;display:flex;align-items:center;gap:.4rem;margin-top:.35rem}"
                + ".pw-wrap input{margin-top:0;flex:1}"
                + ".pw-toggle{width:auto;padding:.65rem .75rem;margin:0;background:#f8fafc;border:1px solid #cbd5e1;"
                + "border-radius:.4rem;color:#334155;font-size:.875rem;cursor:pointer}"
                + ".checkbox-row{display:flex;align-items:center;gap:.55rem;margin-top:1rem;font-weight:400;font-size:.9rem;color:#334155;cursor:pointer}"
                + ".checkbox-row input{width:1.05rem;height:1.05rem;margin:0}"
                + "button[type=submit]{margin-top:1.25rem;padding:.7rem;background:#0f4c81;color:#fff;border:none;border-radius:.4rem;font-weight:600;cursor:pointer}"
                + "button[type=submit]:hover{background:#0c3b66}"
                + ".alt-auth{margin-top:.9rem}.divider{display:flex;align-items:center;gap:.65rem;color:#64748b;font-size:.82rem;margin:.85rem 0}"
                + ".divider::before,.divider::after{content:\"\";flex:1;border-top:1px solid #e2e8f0}"
                + ".secondary-btn,.sso-link{padding:.65rem;background:#fff;color:#0f172a;border:1px solid #94a3b8;"
                + "border-radius:.4rem;font-weight:500;text-align:center;text-decoration:none;cursor:pointer}"
                + ".secondary-btn:hover,.sso-link:hover{background:#f8fafc}"
                + ".error{color:#b91c1c;background:#fef2f2;border:1px solid #fecaca;padding:.6rem .75rem;border-radius:.4rem;font-size:.9rem;margin:.75rem 0 0}"
                + ".langs{margin-top:1.35rem;padding-top:.85rem;border-top:1px solid #e2e8f0;"
                + "display:flex;flex-wrap:wrap;justify-content:center;gap:.45rem;font-size:.875rem;color:#475569}"
                + ".langs a{color:#0f4c81;text-decoration:none}.langs a[aria-current=\"true\"]{font-weight:700;color:#0f172a;text-decoration:underline}"
                + "</style></head><body><main><h1>OSCAR</h1><p class=\"sub\">" + escapeHtml(copy.subtitle) + "</p>"
                + error + "<form method=\"post\" action=\"" + LOGIN_PATH + "\">"
                + continueInput + langInput
                + "<label for=\"username\">" + escapeHtml(copy.username) + "</label>"
                + "<input id=\"username\" name=\"username\" type=\"text\" required maxlength=\"256\" autofocus"
                + " autocomplete=\"username webauthn\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\" enterkeyhint=\"next\">"
                + "<label for=\"current-password\">" + escapeHtml(copy.password) + "</label>"
                + "<div class=\"pw-wrap\">"
                + "<input id=\"current-password\" name=\"password\" type=\"password\" required maxlength=\"4096\""
                + " autocomplete=\"current-password\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\" enterkeyhint=\"done\">"
                + "<button type=\"button\" id=\"toggle-password\" class=\"pw-toggle\" aria-controls=\"current-password\""
                + " aria-pressed=\"false\" data-show-label=\"" + escapeHtml(copy.showPassword) + "\""
                + " data-hide-label=\"" + escapeHtml(copy.hidePassword) + "\" hidden>" + escapeHtml(copy.showPassword) + "</button>"
                + "</div>"
                + keepSignedInHtml
                + "<button type=\"submit\">" + escapeHtml(copy.submit) + "</button></form>"
                + passkeySection
                + oidcSection
                + langNav
                + "<script src=\"" + LOGIN_JS_PATH + "\" defer></script></main></body></html>";

        byte[] body = page.getBytes(StandardCharsets.UTF_8);
        response.setStatus(statusCode);
        response.setContentType("text/html; charset=UTF-8");
        response.setContentLength(body.length);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Security-Policy", LOGIN_CSP);
        response.setHeader("Referrer-Policy", "no-referrer");
        response.getOutputStream().write(body);
    }

    private void renderPasswordChange(HttpServletResponse response,
                                      int statusCode,
                                      String errorMsg,
                                      String redirectTarget,
                                      LoginCopy copy,
                                      boolean requireCurrentPassword) throws IOException {
        String error = (errorMsg != null && !errorMsg.isBlank())
                ? "<p class=\"error\" role=\"alert\">" + escapeHtml(errorMsg) + "</p>"
                : "";
        String currentPasswordHtml = requireCurrentPassword
                ? "<label for=\"current-password\">" + escapeHtml(copy.currentPasswordLabel) + "</label>"
                + "<input id=\"current-password\" name=\"currentPassword\" type=\"password\" required maxlength=\"4096\""
                + " autocomplete=\"current-password\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\" autofocus>"
                : "";
        String newPasswordAutofocus = requireCurrentPassword ? "" : " autofocus";
        String page = "<!doctype html><html lang=\"" + escapeHtml(copy.lang)
                + "\" dir=\"" + directionForLanguage(copy.lang) + "\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + escapeHtml(copy.changePasswordTitle) + "</title><style>"
                + "body{font:16px system-ui,-apple-system,sans-serif;background:#f4f6f8;color:#0f172a;display:grid;place-items:center;min-height:100vh;margin:0}"
                + "main{background:#fff;padding:2rem;border-radius:.65rem;box-shadow:0 6px 24px #0f172a18;width:min(25rem,calc(100% - 2.5rem))}"
                + "h1{margin:0 0 .35rem;font-size:1.35rem}p{margin:0 0 1rem;color:#475569;font-size:.92rem}"
                + "label{display:block;margin-top:1rem;font-weight:500}"
                + "input,button{display:block;width:100%;box-sizing:border-box;font:inherit;padding:.65rem .75rem;margin-top:.35rem;border-radius:.4rem}"
                + "input{border:1px solid #cbd5e1}.pw-wrap{display:flex;gap:.4rem;margin-top:.35rem}.pw-wrap input{margin-top:0;flex:1}"
                + ".pw-toggle{width:auto;margin:0;background:#f8fafc;border:1px solid #cbd5e1;cursor:pointer;font-size:.875rem}"
                + "button[type=submit]{margin-top:1.35rem;background:#0f4c81;color:#fff;border:none;font-weight:600;cursor:pointer}"
                + ".error{color:#b91c1c;background:#fef2f2;border:1px solid #fecaca;padding:.6rem .75rem;border-radius:.4rem}"
                + "</style></head><body><main><h1>" + escapeHtml(copy.changePasswordTitle) + "</h1>"
                + "<p>" + escapeHtml(copy.changePasswordSubtitle) + "</p>"
                + error
                + "<form method=\"post\" action=\"" + LOGIN_PASSWORD_CHANGE_PATH + "\">"
                + "<input type=\"hidden\" name=\"continue\" value=\"" + escapeHtml(redirectTarget) + "\">"
                + currentPasswordHtml
                + "<label for=\"new-password\">" + escapeHtml(copy.newPasswordLabel) + "</label>"
                + "<div class=\"pw-wrap\">"
                + "<input id=\"new-password\" name=\"newPassword\" type=\"password\" required minlength=\"14\" maxlength=\"512\""
                + " autocomplete=\"new-password\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\"" + newPasswordAutofocus + ">"
                + "<button type=\"button\" id=\"toggle-new-password\" class=\"pw-toggle\" aria-controls=\"new-password\""
                + " aria-pressed=\"false\" data-show-label=\"" + escapeHtml(copy.showPassword) + "\""
                + " data-hide-label=\"" + escapeHtml(copy.hidePassword) + "\" hidden>" + escapeHtml(copy.showPassword) + "</button>"
                + "</div>"
                + "<label for=\"confirm-password\">" + escapeHtml(copy.confirmPasswordLabel) + "</label>"
                + "<input id=\"confirm-password\" name=\"confirmPassword\" type=\"password\" required minlength=\"14\" maxlength=\"512\""
                + " autocomplete=\"new-password\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\">"
                + "<button type=\"submit\">" + escapeHtml(copy.savePasswordButton) + "</button></form>"
                + "<script src=\"" + LOGIN_JS_PATH + "\" defer></script></main></body></html>";

        byte[] body = page.getBytes(StandardCharsets.UTF_8);
        response.setStatus(statusCode);
        response.setContentType("text/html; charset=UTF-8");
        response.setContentLength(body.length);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Security-Policy", LOGIN_CSP);
        response.setHeader("Referrer-Policy", "no-referrer");
        response.getOutputStream().write(body);
    }

    private static String renderLanguageLink(String code, String label, String activeLang, String encodedContinue) {
        String currentAttr = code.equals(activeLang) ? " aria-current=\"true\"" : "";
        String dirAttr = isRtlLanguage(code) ? " dir=\"rtl\"" : "";
        return "<a href=\"" + LOGIN_PATH + "?lang=" + code + "&amp;continue=" + escapeHtml(encodedContinue)
                + "\" lang=\"" + code + "\"" + dirAttr + currentAttr + ">" + escapeHtml(label) + "</a>";
    }

    // -------------------------------------------------------------------------
    // Helpers (Cookies, Origins, JSON, Escaping, Localization)
    // -------------------------------------------------------------------------

    private String normalizedRequestPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String ctx = request.getContextPath();
        if (uri != null && !uri.isEmpty()) {
            if (ctx != null && !ctx.isEmpty() && !"/".equals(ctx) && uri.startsWith(ctx)) {
                String stripped = uri.substring(ctx.length());
                return stripped.isEmpty() ? "/" : stripped;
            }
            return uri;
        }
        String sp = request.getServletPath();
        return sp == null ? "/" : sp;
    }

    private String buildContinueFromRequest(HttpServletRequest request) {
        String target = request.getRequestURI();
        if (target == null || target.isEmpty())
            target = defaultRedirectPath;
        if (request.getQueryString() != null && !request.getQueryString().isEmpty())
            target += "?" + request.getQueryString();
        return target;
    }

    private boolean acceptsHtml(HttpServletRequest request) {
        String accept = request.getHeader("Accept");
        return accept != null && accept.contains("text/html");
    }

    static boolean passkeyMatchesRpId(PasskeyRecord pk, String rpId) {
        if (pk == null)
            return false;
        if (pk.rpId == null || pk.rpId.isBlank() || rpId == null || rpId.isBlank())
            return true;
        return pk.rpId.equalsIgnoreCase(rpId);
    }

    static String extractRequestHost(HttpServletRequest request) {
        String forwardedHost = request.getHeader("X-Forwarded-Host");
        String host = (forwardedHost != null && !forwardedHost.isBlank())
                ? forwardedHost.split(",")[0].trim()
                : request.getHeader("Host");
        if (host == null || host.isBlank())
            host = request.getServerName();
        if (host == null || host.isBlank())
            return "localhost";
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            return end > 0 ? host.substring(1, end) : host;
        }
        int colon = host.indexOf(':');
        return (colon >= 0 ? host.substring(0, colon) : host).toLowerCase(Locale.ROOT);
    }

    static boolean matchesRpIdSuffix(String requestHost, String candidateRpId) {
        if (requestHost == null || candidateRpId == null)
            return false;
        String h = requestHost.trim().toLowerCase(Locale.ROOT);
        String c = candidateRpId.trim().toLowerCase(Locale.ROOT);
        if (!isDomainRpId(h) || !isDomainRpId(c))
            return false;
        if (!c.contains("."))
            return h.equals(c);
        return h.equals(c) || h.endsWith("." + c);
    }

    static String deriveFederationHubRpId(String oidcIssuerUrl, String externalConsoleUrl) {
        for (String raw : new String[]{oidcIssuerUrl, externalConsoleUrl}) {
            if (raw == null || raw.isBlank())
                continue;
            try {
                java.net.URI uri = java.net.URI.create(raw.trim());
                String host = uri.getHost();
                if (host == null)
                    continue;
                String lower = host.toLowerCase(Locale.ROOT);
                if (lower.startsWith("auth.") && lower.length() > 5) {
                    String parent = lower.substring(5);
                    if (parent.contains(".") && isDomainRpId(parent))
                        return parent;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    static String selectEffectiveRpId(String requestHost,
                                      String configuredRpId,
                                      String envParentRpId,
                                      String oidcIssuerUrl,
                                      String externalConsoleUrl) {
        String host = (requestHost == null || requestHost.isBlank())
                ? "localhost"
                : requestHost.trim().toLowerCase(Locale.ROOT);
        if (configuredRpId != null && !configuredRpId.isBlank()) {
            String cfg = configuredRpId.trim().toLowerCase(Locale.ROOT);
            if (matchesRpIdSuffix(host, cfg))
                return cfg;
        }
        if (envParentRpId != null && !envParentRpId.isBlank()) {
            String env = envParentRpId.trim().toLowerCase(Locale.ROOT);
            if (matchesRpIdSuffix(host, env))
                return env;
        }
        String hubRpId = deriveFederationHubRpId(oidcIssuerUrl, externalConsoleUrl);
        if (hubRpId != null && matchesRpIdSuffix(host, hubRpId)) {
            return hubRpId;
        }
        return host;
    }

    private String resolveRpId(HttpServletRequest request) {
        String requestHost = extractRequestHost(request);
        return selectEffectiveRpId(
                requestHost,
                config.webAuthnRpId,
                System.getenv("OSCAR_WEBAUTHN_RP_ID"),
                config.oidcIssuerUrl,
                config.externalIdentityConsoleUrl);
    }

    static boolean isDomainRpId(String rpId) {
        if (rpId == null || rpId.isBlank())
            return false;
        if ("localhost".equals(rpId))
            return true;
        if (rpId.contains(":")) // IPv6 literal
            return false;
        if (rpId.matches("^([0-9]{1,3}\\.){3}[0-9]{1,3}$")) // IPv4 literal
            return false;
        return rpId.matches("^[a-z0-9]([a-z0-9.-]{0,251}[a-z0-9])?$");
    }

    private Set<String> resolveAllowedOrigins(HttpServletRequest request, String rpId) {
        Set<String> origins = new LinkedHashSet<>();
        String extOrigin = buildExternalOrigin(request);
        origins.add(extOrigin);
        origins.add("https://" + rpId);
        if (!secureCookie) {
            origins.add("http://" + rpId);
            origins.add("http://localhost:8282");
            origins.add("http://localhost:3000");
        }
        return origins;
    }

    private String buildExternalOrigin(HttpServletRequest request) {
        String proto = request.getHeader("X-Forwarded-Proto");
        if (proto == null || proto.isBlank())
            proto = secureCookie ? "https" : (request.getScheme() != null ? request.getScheme() : "https");
        else
            proto = proto.split(",")[0].trim().toLowerCase(Locale.ROOT);

        String host = request.getHeader("X-Forwarded-Host");
        if (host == null || host.isBlank())
            host = request.getHeader("Host");
        else
            host = host.split(",")[0].trim();

        if (host == null || host.isBlank()) {
            String serverName = request.getServerName() != null ? request.getServerName() : "localhost";
            int port = request.getServerPort();
            boolean defaultPort = ("https".equals(proto) && port == 443)
                    || ("http".equals(proto) && port == 80)
                    || port <= 0;
            host = defaultPort ? serverName : serverName + ":" + port;
        }
        return proto + "://" + host;
    }

    private Set<String> resolveStrictSameOrigins(HttpServletRequest request) {
        Set<String> origins = new LinkedHashSet<>();
        origins.add(buildExternalOrigin(request));
        if (!secureCookie) {
            origins.add("http://localhost:8282");
            origins.add("http://localhost:3000");
        }
        return origins;
    }

    private static String extractOriginFromUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank())
            return null;
        try {
            java.net.URI uri = java.net.URI.create(rawUrl.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || host.isBlank())
                return null;
            int port = uri.getPort();
            boolean defaultPort = port < 0
                    || ("https".equalsIgnoreCase(scheme) && port == 443)
                    || ("http".equalsIgnoreCase(scheme) && port == 80);
            String hostPart = host.contains(":") ? "[" + host + "]" : host;
            return scheme.toLowerCase(Locale.ROOT) + "://" + hostPart.toLowerCase(Locale.ROOT)
                    + (defaultPort ? "" : ":" + port);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private boolean requireJsonSameOrigin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        return requireSameOrigin(request, response, true, false);
    }

    private boolean requireSameOrigin(HttpServletRequest request,
                                      HttpServletResponse response,
                                      boolean requireJsonContentType,
                                      boolean requireExplicitOriginProof) throws IOException {
        if (requireJsonContentType) {
            String contentType = request.getHeader("Content-Type");
            if (contentType == null || !contentType.toLowerCase(Locale.ROOT).contains("application/json")) {
                sendJsonError(response, HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE,
                        "Content-Type must be application/json");
                return false;
            }
        }
        String secFetchSite = request.getHeader("Sec-Fetch-Site");
        boolean hasSameOriginProof = false;
        if (secFetchSite != null && !secFetchSite.isBlank()) {
            String trimmedSfs = secFetchSite.trim();
            if (!"same-origin".equalsIgnoreCase(trimmedSfs) && !"none".equalsIgnoreCase(trimmedSfs)) {
                sendJsonError(response, HttpServletResponse.SC_FORBIDDEN, "Cross-site requests are not permitted");
                return false;
            }
            if ("same-origin".equalsIgnoreCase(trimmedSfs)) {
                hasSameOriginProof = true;
            }
        }
        Set<String> allowed = resolveStrictSameOrigins(request);
        String origin = request.getHeader("Origin");
        if (origin != null) {
            String trimmedOrigin = origin.trim();
            if (trimmedOrigin.isEmpty() || "null".equalsIgnoreCase(trimmedOrigin)
                    || !allowed.contains(trimmedOrigin)) {
                sendJsonError(response, HttpServletResponse.SC_FORBIDDEN, "Origin mismatch");
                return false;
            }
            hasSameOriginProof = true;
        }
        String referer = request.getHeader("Referer");
        if (referer != null && !referer.isBlank()) {
            String refererOrigin = extractOriginFromUrl(referer);
            if (refererOrigin == null || !allowed.contains(refererOrigin)) {
                sendJsonError(response, HttpServletResponse.SC_FORBIDDEN, "Referer origin mismatch");
                return false;
            }
            hasSameOriginProof = true;
        }
        String xrw = request.getHeader("X-Requested-With");
        if (xrw != null && !xrw.isBlank()) {
            hasSameOriginProof = true;
        }
        if (requireExplicitOriginProof && !hasSameOriginProof) {
            sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                    "Same-origin verification header (Origin, Sec-Fetch-Site, Referer, or X-Requested-With) is required");
            return false;
        }
        return true;
    }

    private static JsonObject parseJsonBody(HttpServletRequest request) throws IOException {
        InputStream in = request.getInputStream();
        if (in == null)
            return new JsonObject();
        byte[] bytes = in.readNBytes(MAX_JSON_BODY_BYTES + 1);
        if (bytes.length > MAX_JSON_BODY_BYTES)
            throw new IllegalArgumentException("JSON request body exceeds maximum size");
        if (bytes.length == 0)
            return new JsonObject();
        try {
            JsonElement parsed = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Malformed JSON request body");
        }
    }

    private static String getJsonString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key))
            return null;
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }

    private static boolean getJsonBoolean(JsonObject obj, String key, boolean defaultVal) {
        if (obj == null || !obj.has(key))
            return defaultVal;
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean())
                ? el.getAsBoolean()
                : defaultVal;
    }

    private static List<String> getJsonStringList(JsonElement el) {
        List<String> list = new ArrayList<>();
        if (el == null || !el.isJsonArray())
            return list;
        JsonArray arr = el.getAsJsonArray();
        for (JsonElement item : arr) {
            if (item != null && item.isJsonPrimitive()) {
                list.add(item.getAsString());
            }
        }
        return list;
    }

    private static String urlDecodeSegment(String raw) {
        return URLDecoder.decode(raw, StandardCharsets.UTF_8);
    }

    private static String clientIp(HttpServletRequest request) {
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank())
            return realIp.trim();
        String remote = request.getRemoteAddr();
        return remote != null ? remote : "unknown";
    }

    private static void sendJson(HttpServletResponse response, int status, Object payload) throws IOException {
        byte[] body = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        response.setStatus(status);
        response.setContentType("application/json; charset=UTF-8");
        response.setContentLength(body.length);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.getOutputStream().write(body);
    }

    private static void sendJsonError(HttpServletResponse response, int status, String message) throws IOException {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("error", message == null ? "Request failed" : message);
        sendJson(response, status, err);
    }

    private String resolveLoginLanguage(HttpServletRequest request) {
        String fromCookie = normalizeSupportedLanguage(readCookie(request, LANGUAGE_COOKIE_NAME));
        if (fromCookie != null)
            return fromCookie;
        String acceptLanguage = request.getHeader("Accept-Language");
        if (acceptLanguage != null && !acceptLanguage.trim().isEmpty()) {
            try {
                List<Locale.LanguageRange> ranges = Locale.LanguageRange.parse(acceptLanguage);
                for (Locale.LanguageRange range : ranges) {
                    String candidate = normalizeSupportedLanguage(range.getRange());
                    if (candidate != null)
                        return candidate;
                }
            } catch (IllegalArgumentException ignored) {
                for (String token : acceptLanguage.split(",")) {
                    int semi = token.indexOf(';');
                    String tag = semi >= 0 ? token.substring(0, semi) : token;
                    String candidate = normalizeSupportedLanguage(tag);
                    if (candidate != null)
                        return candidate;
                }
            }
        }
        return "en";
    }

    static String normalizeSupportedLanguage(String raw) {
        if (raw == null)
            return null;
        String cleaned = raw.trim().toLowerCase(Locale.ROOT);
        if (cleaned.isEmpty() || "*".equals(cleaned))
            return null;
        int dash = cleaned.indexOf('-');
        if (dash >= 0)
            cleaned = cleaned.substring(0, dash);
        int underscore = cleaned.indexOf('_');
        if (underscore >= 0)
            cleaned = cleaned.substring(0, underscore);
        switch (cleaned) {
            case "en":
            case "es":
            case "fr":
            case "el":
            case "zh":
            case "hi":
            case "ar":
            case "bn":
            case "pt":
            case "ru":
            case "ur":
                return cleaned;
            default:
                return null;
        }
    }

    static boolean isRtlLanguage(String lang) {
        return "ar".equals(lang) || "ur".equals(lang);
    }

    static String directionForLanguage(String lang) {
        return isRtlLanguage(lang) ? "rtl" : "ltr";
    }

    private void setLanguageCookie(HttpServletResponse response, String lang) {
        response.addHeader("Set-Cookie", LANGUAGE_COOKIE_NAME + "=" + lang
                + "; Path=/; Max-Age=" + LANGUAGE_COOKIE_MAX_AGE
                + "; SameSite=Lax" + (secureCookie ? "; Secure" : ""));
    }

    private void redirectToLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String target = buildContinueFromRequest(request);
        String loginUrl = LOGIN_PATH + "?continue="
                + URLEncoder.encode(redirectTarget(target), StandardCharsets.UTF_8);
        response.sendRedirect(response.encodeRedirectURL(loginUrl));
    }

    private String redirectTarget(String candidate) {
        return isSafeRedirectTarget(candidate) ? candidate : defaultRedirectPath;
    }

    private static boolean isSafeRedirectTarget(String target) {
        if (target == null || target.isEmpty() || !target.startsWith("/") || target.startsWith("//")
                || target.indexOf('\\') >= 0)
            return false;
        for (int i = 0; i < target.length(); i++) {
            char c = target.charAt(i);
            if (c < 0x20 || c == 0x7f)
                return false;
        }
        return true;
    }

    private static String escapeHtml(String value) {
        if (value == null)
            return "";
        StringBuilder escaped = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            switch (value.charAt(i)) {
                case '&': escaped.append("&amp;"); break;
                case '"': escaped.append("&quot;"); break;
                case '<': escaped.append("&lt;"); break;
                case '>': escaped.append("&gt;"); break;
                default: escaped.append(value.charAt(i));
            }
        }
        return escaped.toString();
    }

    private String readSessionCookie(HttpServletRequest request) {
        return readCookie(request, cookieName);
    }

    private static String readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null)
            return null;
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName()))
                return cookie.getValue();
        }
        return null;
    }

    private PersistedSession createSession(HttpServletRequest request,
                                           HttpServletResponse response,
                                           String username,
                                           boolean keepSignedIn) {
        String previousToken = readSessionCookie(request);
        boolean persistentCookie = allowKeepSignedIn && keepSignedIn;
        String token = identityStore.createSession(previousToken, username, persistentCookie);
        setSessionCookie(response, token, persistentCookie);
        return identityStore.validateAndTouchSession(token, idleTimeoutMillis, absoluteTimeoutMillis);
    }

    private PersistedSession recordAuthSuccessAndCreateSession(HttpServletRequest request,
                                                               HttpServletResponse response,
                                                               String remoteIp,
                                                               String username,
                                                               boolean keepSignedIn) {
        String previousToken = readSessionCookie(request);
        boolean persistentCookie = allowKeepSignedIn && keepSignedIn;
        String token = identityStore.recordAuthSuccessAndCreateSession(
                remoteIp, previousToken, username, persistentCookie);
        setSessionCookie(response, token, persistentCookie);
        return identityStore.validateAndTouchSession(token, idleTimeoutMillis, absoluteTimeoutMillis);
    }

    private UserIdentity withoutCredentials(String username) {
        IUserInfo info = securityManager != null ? securityManager.getUserInfo(username) : null;
        Set<String> roles = (info != null && info.getRoles() != null)
                ? new HashSet<>(info.getRoles())
                : Set.of();
        return new CredentialFreeUserIdentity(username, roles);
    }

    private void setSessionCookie(HttpServletResponse response, String value, boolean persistentCookie) {
        String maxAgeAttr = "";
        if (persistentCookie) {
            long effectiveMaxAge = persistentCookieMaxAgeSeconds;
            if (absoluteTimeoutMillis > 0) {
                effectiveMaxAge = Math.min(effectiveMaxAge, Math.max(60L, absoluteTimeoutMillis / 1000L));
            }
            maxAgeAttr = "; Max-Age=" + effectiveMaxAge;
        }
        response.addHeader("Set-Cookie", cookieName + "=" + value + maxAgeAttr + cookieAttributes());
    }

    private void expireCookie(HttpServletResponse response) {
        response.addHeader("Set-Cookie", cookieName + "=; Max-Age=0" + cookieAttributes());
    }

    private String cookieAttributes() {
        return "; Path=/; HttpOnly; SameSite=" + sameSite + (secureCookie ? "; Secure" : "");
    }

    private void pruneExpiredSessions() {
        long now = System.currentTimeMillis();
        if (now < nextPruneAt)
            return;
        nextPruneAt = now + PRUNE_INTERVAL_MILLIS;
        identityStore.pruneExpiredSessions(idleTimeoutMillis, absoluteTimeoutMillis);
    }

    void close() {
        identityStore.closeInMemory();
    }

    private static final class CredentialFreeUserIdentity implements UserIdentity {
        private final Principal principal;
        private final Set<String> roles;
        private final Subject subject;

        CredentialFreeUserIdentity(String username, Set<String> roles) {
            this.principal = new NamedPrincipal(username);
            this.roles = roles;
            this.subject = new Subject();
            this.subject.getPrincipals().add(principal);
            this.subject.setReadOnly();
        }

        @Override
        public Subject getSubject() {
            return subject;
        }

        @Override
        public Principal getUserPrincipal() {
            return principal;
        }

        @Override
        public boolean isUserInRole(String role, Scope scope) {
            return roles.contains(role);
        }
    }

    private static final class LoginCopy {
        final String lang;
        final String title;
        final String subtitle;
        final String error;
        final String rateLimited;
        final String username;
        final String password;
        final String showPassword;
        final String hidePassword;
        final String keepSignedIn;
        final String submit;
        final String orDivider;
        final String passkeySignIn;
        final String passkeyUnknown;
        final String passkeyFailed;
        final String passkeyBlocked;
        final String ssoSignInPrefix;
        final String oidcUnavailable;
        final String changePasswordTitle;
        final String changePasswordSubtitle;
        final String currentPasswordLabel;
        final String newPasswordLabel;
        final String confirmPasswordLabel;
        final String savePasswordButton;
        final String passwordMismatch;
        final String languageAria;

        private LoginCopy(String lang, String title, String subtitle, String error, String rateLimited,
                          String username, String password, String showPassword, String hidePassword,
                          String keepSignedIn, String submit, String orDivider,
                          String passkeySignIn, String passkeyUnknown, String passkeyFailed, String passkeyBlocked,
                          String ssoSignInPrefix, String oidcUnavailable,
                          String changePasswordTitle, String changePasswordSubtitle,
                          String currentPasswordLabel, String newPasswordLabel, String confirmPasswordLabel,
                          String savePasswordButton, String passwordMismatch, String languageAria) {
            this.lang = lang;
            this.title = title;
            this.subtitle = subtitle;
            this.error = error;
            this.rateLimited = rateLimited;
            this.username = username;
            this.password = password;
            this.showPassword = showPassword;
            this.hidePassword = hidePassword;
            this.keepSignedIn = keepSignedIn;
            this.submit = submit;
            this.orDivider = orDivider;
            this.passkeySignIn = passkeySignIn;
            this.passkeyUnknown = passkeyUnknown;
            this.passkeyFailed = passkeyFailed;
            this.passkeyBlocked = passkeyBlocked;
            this.ssoSignInPrefix = ssoSignInPrefix;
            this.oidcUnavailable = oidcUnavailable;
            this.changePasswordTitle = changePasswordTitle;
            this.changePasswordSubtitle = changePasswordSubtitle;
            this.currentPasswordLabel = currentPasswordLabel;
            this.newPasswordLabel = newPasswordLabel;
            this.confirmPasswordLabel = confirmPasswordLabel;
            this.savePasswordButton = savePasswordButton;
            this.passwordMismatch = passwordMismatch;
            this.languageAria = languageAria;
        }

        private static final LoginCopy EN = new LoginCopy(
                "en",
                "OSCAR sign in",
                "Sign in to continue.",
                "Invalid username or password.",
                "Too many failed attempts. Please wait one minute before trying again.",
                "Username",
                "Password",
                "Show",
                "Hide",
                "Keep me signed in until I log out",
                "Sign in",
                "or",
                "Sign in with a passkey",
                "This passkey is no longer registered on this OSCAR node.",
                "Passkey sign-in could not be completed. Use your password or try again.",
                "Your browser blocked Passkey access immediately. Check the address bar for a certificate warning icon (\u26a0\ufe0f / Not secure). On Android after installing OSCAR\u2019s Root CA certificate, open Settings \u2192 Apps \u2192 Chrome \u2192 Force stop, reopen OSCAR in a new tab until the warning disappears, and try again.",
                "Sign in with",
                "Organization SSO is currently unreachable. Sign in with your local OSCAR password or passkey.",
                "Update your OSCAR password",
                "Choose a new password (at least 14 characters) to finish signing in.",
                "Current password",
                "New password",
                "Confirm new password",
                "Save password & continue",
                "Passwords do not match.",
                "Language");

        private static final LoginCopy ES = new LoginCopy(
                "es",
                "Iniciar sesi\u00f3n en OSCAR",
                "Inicie sesi\u00f3n para continuar.",
                "Usuario o contrase\u00f1a no v\u00e1lidos.",
                "Demasiados intentos fallidos. Espere un minuto antes de volver a intentarlo.",
                "Usuario",
                "Contrase\u00f1a",
                "Mostrar",
                "Ocultar",
                "Mantener la sesi\u00f3n iniciada hasta cerrar sesi\u00f3n",
                "Iniciar sesi\u00f3n",
                "o",
                "Iniciar sesi\u00f3n con llave de acceso (Passkey)",
                "Esta llave de acceso ya no est\u00e1 registrada en este nodo OSCAR.",
                "No se pudo completar el acceso con llave. Use su contrase\u00f1a o int\u00e9ntelo de nuevo.",
                "El navegador bloque\u00f3 el acceso con Passkey de inmediato. Revise la barra de direcciones por un icono de advertencia (\u26a0\ufe0f). En Android tras instalar la CA Ra\u00edz de OSCAR, abra Ajustes \u2192 Aplicaciones \u2192 Chrome \u2192 Forzar detenci\u00f3n, abra OSCAR en una pesta\u00f1a nueva e int\u00e9ntelo de nuevo.",
                "Iniciar sesi\u00f3n con",
                "El inicio de sesi\u00f3n corporativo no est\u00e1 disponible. Use su contrase\u00f1a o llave local de OSCAR.",
                "Actualizar contrase\u00f1a de OSCAR",
                "Elija una contrase\u00f1a nueva (m\u00ednimo 14 caracteres) para continuar.",
                "Contrase\u00f1a actual",
                "Nueva contrase\u00f1a",
                "Confirmar nueva contrase\u00f1a",
                "Guardar contrase\u00f1a y continuar",
                "Las contrase\u00f1as no coinciden.",
                "Idioma");

        private static final LoginCopy FR = new LoginCopy(
                "fr",
                "Connexion OSCAR",
                "Connectez-vous pour continuer.",
                "Nom d\u2019utilisateur ou mot de passe incorrect.",
                "Trop de tentatives infructueuses. Veuillez patienter une minute.",
                "Utilisateur",
                "Mot de passe",
                "Afficher",
                "Masquer",
                "Rester connect\u00e9 jusqu\u2019\u00e0 la d\u00e9connexion",
                "Se connecter",
                "ou",
                "Se connecter avec une cl\u00e9 d\u2019acc\u00e8s (Passkey)",
                "Cette cl\u00e9 d\u2019acc\u00e8s n\u2019est plus enregistr\u00e9e sur ce n\u0153ud OSCAR.",
                "La connexion par cl\u00e9 d\u2019acc\u00e8s a \u00e9chou\u00e9. Utilisez votre mot de passe ou r\u00e9essayez.",
                "Votre navigateur a imm\u00e9diatement bloqu\u00e9 la cl\u00e9 Passkey. V\u00e9rifiez la barre d\u2019adresse (ic\u00f4ne \u26a0\ufe0f). Sur Android apr\u00e8s l\u2019installation de la CA Racine OSCAR, ouvrez Param\u00e8tres \u2192 Applications \u2192 Chrome \u2192 Forcer l\u2019arr\u00eat, rouvrez OSCAR dans un nouvel onglet et r\u00e9essayez.",
                "Se connecter avec",
                "Le fournisseur SSO est inaccessible. Connectez-vous avec votre mot de passe ou cl\u00e9 locale OSCAR.",
                "Mettre \u00e0 jour votre mot de passe OSCAR",
                "Choisissez un nouveau mot de passe (au moins 14 caract\u00e8res) pour continuer.",
                "Mot de passe actuel",
                "Nouveau mot de passe",
                "Confirmer le nouveau mot de passe",
                "Enregistrer et continuer",
                "Les mots de passe ne correspondent pas.",
                "Langue");

        private static final LoginCopy EL = new LoginCopy(
                "el",
                "\u03a3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7 OSCAR",
                "\u03a3\u03c5\u03bd\u03b4\u03b5\u03b8\u03b5\u03af\u03c4\u03b5 \u03b3\u03b9\u03b1 \u03c3\u03c5\u03bd\u03ad\u03c7\u03b5\u03b9\u03b1.",
                "\u039c\u03b7 \u03ad\u03b3\u03ba\u03c5\u03c1\u03bf \u03cc\u03bd\u03bf\u03bc\u03b1 \u03c7\u03c1\u03ae\u03c3\u03c4\u03b7 \u03ae \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc\u03c2.",
                "\u03a0\u03ac\u03c1\u03b1 \u03c0\u03bf\u03bb\u03bb\u03ad\u03c2 \u03b1\u03c0\u03bf\u03c4\u03c5\u03c7\u03b7\u03bc\u03ad\u03bd\u03b5\u03c2 \u03c0\u03c1\u03bf\u03c3\u03c0\u03ac\u03b8\u03b5\u03b9\u03b5\u03c2. \u03a0\u03b5\u03c1\u03b9\u03bc\u03ad\u03bd\u03b5\u03c4\u03b5 \u03ad\u03bd\u03b1 \u03bb\u03b5\u03c0\u03c4\u03cc.",
                "\u038c\u03bd\u03bf\u03bc\u03b1 \u03c7\u03c1\u03ae\u03c3\u03c4\u03b7",
                "\u039a\u03c9\u03b4\u03b9\u03ba\u03cc\u03c2 \u03c0\u03c1\u03cc\u03c3\u03b2\u03b1\u03c3\u03b7\u03c2",
                "\u0395\u03bc\u03c6\u03ac\u03bd\u03b9\u03c3\u03b7",
                "\u0391\u03c0\u03cc\u03ba\u03c1\u03c5\u03c8\u03b7",
                "\u0394\u03b9\u03b1\u03c4\u03ae\u03c1\u03b7\u03c3\u03b7 \u03c3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7\u03c2 \u03ad\u03c9\u03c2 \u03c4\u03b7\u03bd \u03b1\u03c0\u03bf\u03c3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7",
                "\u03a3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7",
                "\u03ae",
                "\u03a3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7 \u03bc\u03b5 \u03ba\u03bb\u03b5\u03b9\u03b4\u03af \u03c0\u03c1\u03cc\u03c3\u03b2\u03b1\u03c3\u03b7\u03c2 (Passkey)",
                "\u0391\u03c5\u03c4\u03cc \u03c4\u03bf \u03ba\u03bb\u03b5\u03b9\u03b4\u03af \u03c0\u03c1\u03cc\u03c3\u03b2\u03b1\u03c3\u03b7\u03c2 \u03b4\u03b5\u03bd \u03b5\u03af\u03bd\u03b1\u03b9 \u03c0\u03bb\u03ad\u03bf\u03bd \u03ba\u03b1\u03c4\u03b1\u03c7\u03c9\u03c1\u03b7\u03bc\u03ad\u03bd\u03bf \u03c3\u03b5 \u03b1\u03c5\u03c4\u03cc\u03bd \u03c4\u03bf\u03bd \u03ba\u03cc\u03bc\u03b2\u03bf OSCAR.",
                "\u0397 \u03c3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7 \u03bc\u03b5 \u03ba\u03bb\u03b5\u03b9\u03b4\u03af \u03c0\u03c1\u03cc\u03c3\u03b2\u03b1\u03c3\u03b7\u03c2 \u03b1\u03c0\u03ad\u03c4\u03c5\u03c7\u03b5. \u03a7\u03c1\u03b7\u03c3\u03b9\u03bc\u03bf\u03c0\u03bf\u03b9\u03ae\u03c3\u03c4\u03b5 \u03c4\u03bf\u03bd \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc \u03c3\u03b1\u03c2.",
                "\u039f browser \u03b1\u03c0\u03ad\u03ba\u03bb\u03b5\u03b9\u03c3\u03b5 \u03b1\u03bc\u03ad\u03c3\u03c9\u03c2 \u03c4\u03bf Passkey. \u0395\u03bb\u03ad\u03b3\u03be\u03c4\u03b5 \u03b3\u03b9\u03b1 \u03b5\u03b9\u03ba\u03bf\u03bd\u03af\u03b4\u03b9\u03bf \u03c0\u03c1\u03bf\u03b5\u03b9\u03b4\u03bf\u03c0\u03bf\u03af\u03b7\u03c3\u03b7\u03c2 (\u26a0\ufe0f). \u03a3\u03b5 Android \u03bc\u03b5\u03c4\u03ac \u03c4\u03b7\u03bd \u03b5\u03b3\u03ba\u03b1\u03c4\u03ac\u03c3\u03c4\u03b1\u03c3\u03b7 Root CA, \u03b1\u03bd\u03bf\u03af\u03be\u03c4\u03b5 \u03a1\u03c5\u03b8\u03bc\u03af\u03c3\u03b5\u03b9\u03c2 \u2192 \u0395\u03c6\u03b1\u03c1\u03bc\u03bf\u03b3\u03ad\u03c2 \u2192 Chrome \u2192 \u0391\u03bd\u03b1\u03b3\u03ba\u03b1\u03c3\u03c4\u03b9\u03ba\u03ae \u03b4\u03b9\u03b1\u03ba\u03bf\u03c0\u03ae, \u03b1\u03bd\u03bf\u03af\u03be\u03c4\u03b5 \u03be\u03b1\u03bd\u03ac \u03c3\u03b5 \u03bd\u03ad\u03b1 \u03ba\u03b1\u03c1\u03c4\u03ad\u03bb\u03b1 \u03ba\u03b1\u03b9 \u03b4\u03bf\u03ba\u03b9\u03bc\u03ac\u03c3\u03c4\u03b5 \u03be\u03b1\u03bd\u03ac.",
                "\u03a3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7 \u03bc\u03b5",
                "\u0397 \u03c5\u03c0\u03b7\u03c1\u03b5\u03c3\u03af\u03b1 SSO \u03b4\u03b5\u03bd \u03b5\u03af\u03bd\u03b1\u03b9 \u03b4\u03b9\u03b1\u03b8\u03ad\u03c3\u03b9\u03bc\u03b7. \u03a3\u03c5\u03bd\u03b4\u03b5\u03b8\u03b5\u03af\u03c4\u03b5 \u03bc\u03b5 \u03c4\u03bf\u03c0\u03b9\u03ba\u03cc \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc \u03ae Passkey.",
                "\u0395\u03bd\u03b7\u03bc\u03ad\u03c1\u03c9\u03c3\u03b7 \u03ba\u03c9\u03b4\u03b9\u03ba\u03bf\u03cd OSCAR",
                "\u0395\u03c0\u03b9\u03bb\u03ad\u03be\u03c4\u03b5 \u03bd\u03ad\u03bf \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc (\u03c4\u03bf\u03c5\u03bb\u03ac\u03c7\u03b9\u03c3\u03c4\u03bf\u03bd 14 \u03c7\u03b1\u03c1\u03b1\u03ba\u03c4\u03ae\u03c1\u03b5\u03c2) \u03b3\u03b9\u03b1 \u03c3\u03c5\u03bd\u03ad\u03c7\u03b5\u03b9\u03b1.",
                "\u03a4\u03c1\u03ad\u03c7\u03c9\u03bd \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc\u03c2",
                "\u039d\u03ad\u03bf\u03c2 \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc\u03c2",
                "\u0395\u03c0\u03b9\u03b2\u03b5\u03b2\u03b1\u03af\u03c9\u03c3\u03b7 \u03bd\u03ad\u03bf\u03c5 \u03ba\u03c9\u03b4\u03b9\u03ba\u03bf\u03cd",
                "\u0391\u03c0\u03bf\u03b8\u03ae\u03ba\u03b5\u03c5\u03c3\u03b7 \u03ba\u03b1\u03b9 \u03c3\u03c5\u03bd\u03ad\u03c7\u03b5\u03b9\u03b1",
                "\u039f\u03b9 \u03ba\u03c9\u03b4\u03b9\u03ba\u03bf\u03af \u03b4\u03b5\u03bd \u03c4\u03b1\u03b9\u03c1\u03b9\u03ac\u03b6\u03bf\u03c5\u03bd.",
                "\u0393\u03bb\u03ce\u03c3\u03c3\u03b1");

        private static final LoginCopy ZH = new LoginCopy(
                "zh",
                "登录 OSCAR",
                "请登录以继续。",
                "用户名或密码无效。",
                "失败尝试次数过多。请等待一分钟后再试。",
                "用户名",
                "密码",
                "显示",
                "隐藏",
                "保持登录状态直到我注销",
                "登录",
                "或",
                "使用通行密钥（Passkey）登录",
                "此通行密钥未在此 OSCAR 节点上注册或已被移除。",
                "无法完成通行密钥登录。请使用密码登录或重试。",
                "浏览器立即阻止了通行密钥访问。请检查地址栏中是否有证书警告图标（\u26a0\ufe0f / 不安全）。在 Android 上安装 OSCAR 根 CA 证书后，请打开设置 \u2192 应用 \u2192 Chrome \u2192 强行停止，然后在新标签页中重新打开 OSCAR 直至警告消失再重试。",
                "使用以下方式登录：",
                "组织单点登录（SSO）当前无法连接。请使用本地 OSCAR 密码或通行密钥登录。",
                "更新您的 OSCAR 密码",
                "请选择新密码（至少 14 个字符）以完成登录。",
                "当前密码",
                "新密码",
                "确认新密码",
                "保存密码并继续",
                "两次输入的密码不匹配。",
                "语言");

        private static final LoginCopy HI = new LoginCopy(
                "hi",
                "OSCAR साइन इन",
                "जारी रखने के लिए साइन इन करें।",
                "अमान्य उपयोगकर्ता नाम या पासवर्ड।",
                "बहुत अधिक विफल प्रयास। कृपया फिर से प्रयास करने से पहले एक मिनट प्रतीक्षा करें।",
                "उपयोगकर्ता नाम",
                "पासवर्ड",
                "दिखाएँ",
                "छिपाएँ",
                "लॉग आउट करने तक मुझे साइन इन रखें",
                "साइन इन करें",
                "या",
                "Passkey से साइन इन करें",
                "यह Passkey अब इस OSCAR नोड पर पंजीकृत नहीं है।",
                "Passkey साइन इन पूरा नहीं हो सका। अपने पासवर्ड का उपयोग करें या पुनः प्रयास करें।",
                "आपके ब्राउज़र ने Passkey एक्सेस तुरंत ब्लॉक कर दिया। एड्रेस बार में प्रमाणपत्र चेतावनी आइकन (\u26a0\ufe0f / असुरक्षित) जांचें। Android पर OSCAR का Root CA प्रमाणपत्र इंस्टॉल करने के बाद, Settings \u2192 Apps \u2192 Chrome \u2192 Force stop खोलें, चेतावनी हटने तक नए टैब में OSCAR फिर से खोलें और पुनः प्रयास करें।",
                "इसके साथ साइन इन करें",
                "संगठन SSO वर्तमान में अनुपलब्ध है। अपने स्थानीय OSCAR पासवर्ड या Passkey से साइन इन करें।",
                "अपना OSCAR पासवर्ड अपडेट करें",
                "साइन इन पूरा करने के लिए एक नया पासवर्ड (कम से कम 14 वर्ण) चुनें।",
                "वर्तमान पासवर्ड",
                "नया पासवर्ड",
                "नए पासवर्ड की पुष्टि करें",
                "पासवर्ड सहेजें और जारी रखें",
                "पासवर्ड मेल नहीं खाते।",
                "भाषा");

        private static final LoginCopy AR = new LoginCopy(
                "ar",
                "تسجيل الدخول إلى OSCAR",
                "سجّل الدخول للمتابعة.",
                "اسم المستخدم أو كلمة المرور غير صالحة.",
                "محاولات فاشلة كثيرة جدًا. يرجى الانتظار دقيقة واحدة قبل المحاولة مرة أخرى.",
                "اسم المستخدم",
                "كلمة المرور",
                "إظهار",
                "إخفاء",
                "إبقائي مسجّل الدخول حتى أقوم بتسجيل الخروج",
                "تسجيل الدخول",
                "أو",
                "تسجيل الدخول باستخدام مفتاح المرور (Passkey)",
                "مفتاح المرور هذا لم يعد مسجّلًا على عقدة OSCAR هذه.",
                "تعذّر إكمال تسجيل الدخول بمفتاح المرور. استخدم كلمة المرور أو حاول مرة أخرى.",
                "قام المتصفح بحظر الوصول إلى مفتاح المرور فورًا. تحقّق من شريط العنوان بحثًا عن أيقونة تحذير الشهادة (\u26a0\ufe0f / غير آمن). على Android بعد تثبيت شهادة Root CA لنظام OSCAR، افتح الإعدادات \u2192 التطبيقات \u2192 Chrome \u2192 فرض الإيقاف، ثم أعد فتح OSCAR في علامة تبويب جديدة حتى يختفي التحذير وحاول مرة أخرى.",
                "تسجيل الدخول باستخدام",
                "خدمة الدخول الموحّد (SSO) للمؤسسة غير متاحة حاليًا. سجّل الدخول بكلمة مرور OSCAR المحلية أو مفتاح المرور.",
                "تحديث كلمة مرور OSCAR",
                "اختر كلمة مرور جديدة (14 حرفًا على الأقل) لإكمال تسجيل الدخول.",
                "كلمة المرور الحالية",
                "كلمة المرور الجديدة",
                "تأكيد كلمة المرور الجديدة",
                "حفظ كلمة المرور والمتابعة",
                "كلمتا المرور غير متطابقتين.",
                "اللغة");

        private static final LoginCopy BN = new LoginCopy(
                "bn",
                "OSCAR সাইন ইন",
                "চালিয়ে যেতে সাইন ইন করুন।",
                "অবৈধ ব্যবহারকারীর নাম বা পাসওয়ার্ড।",
                "অতিরিক্ত ব্যর্থ চেষ্টা হয়েছে। অনুগ্রহ করে আবার চেষ্টা করার আগে এক মিনিট অপেক্ষা করুন।",
                "ব্যবহারকারীর নাম",
                "পাসওয়ার্ড",
                "দেখান",
                "লুকান",
                "লগ আউট না করা পর্যন্ত আমাকে সাইন ইন রাখুন",
                "সাইন ইন",
                "অথবা",
                "Passkey দিয়ে সাইন ইন করুন",
                "এই Passkey টি আর এই OSCAR নোডে নিবন্ধিত নেই।",
                "Passkey সাইন ইন সম্পন্ন করা যায়নি। আপনার পাসওয়ার্ড ব্যবহার করুন বা আবার চেষ্টা করুন।",
                "আপনার ব্রাউজার তাৎক্ষণিকভাবে Passkey অ্যাক্সেস ব্লক করেছে। অ্যাড্রেস বারে সার্টিফিকেট সতর্কতা আইকন (\u26a0\ufe0f / নিরাপদ নয়) পরীক্ষা করুন। Android-এ OSCAR-এর Root CA সার্টিফিকেট ইনস্টল করার পরে Settings \u2192 Apps \u2192 Chrome \u2192 Force stop খুলুন, সতর্কতা দূর না হওয়া পর্যন্ত নতুন ট্যাবে OSCAR পুনরায় খুলুন এবং আবার চেষ্টা করুন।",
                "এর মাধ্যমে সাইন ইন করুন",
                "প্রতিষ্ঠানের SSO বর্তমানে অপ্রাপ্য। আপনার স্থানীয় OSCAR পাসওয়ার্ড বা Passkey দিয়ে সাইন ইন করুন।",
                "আপনার OSCAR পাসওয়ার্ড আপডেট করুন",
                "সাইন ইন সম্পূর্ণ করতে একটি নতুন পাসওয়ার্ড (অন্তত ১৪ অক্ষরের) বেছে নিন।",
                "বর্তমান পাসওয়ার্ড",
                "নতুন পাসওয়ার্ড",
                "নতুন পাসওয়ার্ড নিশ্চিত করুন",
                "পাসওয়ার্ড সংরক্ষণ ও চালিয়ে যান",
                "পাসওয়ার্ড দুটি মেলেনি।",
                "ভাষা");

        private static final LoginCopy PT = new LoginCopy(
                "pt",
                "Entrar no OSCAR",
                "Entre para continuar.",
                "Nome de usuário ou senha inválidos.",
                "Muitas tentativas malsucedidas. Aguarde um minuto antes de tentar novamente.",
                "Usuário",
                "Senha",
                "Mostrar",
                "Ocultar",
                "Manter-me conectado até sair",
                "Entrar",
                "ou",
                "Entrar com chave de acesso (Passkey)",
                "Esta chave de acesso não está mais registrada neste nó OSCAR.",
                "Não foi possível concluir o acesso com Passkey. Use sua senha ou tente novamente.",
                "Seu navegador bloqueou imediatamente o acesso por Passkey. Verifique a barra de endereços quanto a um ícone de aviso de certificado (\u26a0\ufe0f / Não seguro). No Android, após instalar o certificado CA Raiz do OSCAR, abra Configurações \u2192 Apps \u2192 Chrome \u2192 Forçar parada, reabra o OSCAR em uma nova guia até o aviso desaparecer e tente novamente.",
                "Entrar com",
                "O SSO da organização está indisponível no momento. Entre com sua senha local do OSCAR ou Passkey.",
                "Atualizar sua senha do OSCAR",
                "Escolha uma nova senha (pelo menos 14 caracteres) para concluir o acesso.",
                "Senha atual",
                "Nova senha",
                "Confirmar nova senha",
                "Salvar senha e continuar",
                "As senhas não coincidem.",
                "Idioma");

        private static final LoginCopy RU = new LoginCopy(
                "ru",
                "Вход в OSCAR",
                "Войдите, чтобы продолжить.",
                "Неверное имя пользователя или пароль.",
                "Слишком много неудачных попыток. Подождите одну минуту перед повторной попыткой.",
                "Имя пользователя",
                "Пароль",
                "Показать",
                "Скрыть",
                "Оставаться в системе до явного выхода",
                "Войти",
                "или",
                "Войти с помощью ключа доступа (Passkey)",
                "Этот ключ доступа больше не зарегистрирован на данном узле OSCAR.",
                "Не удалось выполнить вход по ключу доступа. Используйте пароль или повторите попытку.",
                "Браузер немедленно заблокировал доступ к Passkey. Проверьте адресную строку на наличие значка предупреждения о сертификате (\u26a0\ufe0f / Не защищено). На Android после установки корневого сертификата CA OSCAR откройте Настройки \u2192 Приложения \u2192 Chrome \u2192 Остановить, откройте OSCAR в новой вкладке до исчезновения предупреждения и повторите попытку.",
                "Войти через",
                "Корпоративный SSO сейчас недоступен. Войдите с помощью локального пароля OSCAR или ключа Passkey.",
                "Обновление пароля OSCAR",
                "Задайте новый пароль (не менее 14 символов), чтобы завершить вход.",
                "Текущий пароль",
                "Новый пароль",
                "Подтвердите новый пароль",
                "Сохранить пароль и продолжить",
                "Пароли не совпадают.",
                "Язык");

        private static final LoginCopy UR = new LoginCopy(
                "ur",
                "OSCAR سائن ان",
                "جاری رکھنے کے لیے سائن ان کریں۔",
                "صارف نام یا پاس ورڈ غلط ہے۔",
                "بہت زیادہ ناکام کوششیں۔ براہ کرم دوبارہ کوشش کرنے سے پہلے ایک منٹ انتظار کریں۔",
                "صارف نام",
                "پاس ورڈ",
                "دکھائیں",
                "چھپائیں",
                "لاگ آؤٹ کرنے تک مجھے سائن ان رکھیں",
                "سائن ان کریں",
                "یا",
                "Passkey کے ساتھ سائن ان کریں",
                "یہ Passkey اب اس OSCAR نوڈ پر رجسٹرڈ نہیں ہے۔",
                "Passkey سائن ان مکمل نہ ہو سکا۔ اپنا پاس ورڈ استعمال کریں یا دوبارہ کوشش کریں۔",
                "آپ کے براؤزر نے Passkey رسائی فوری طور پر بلاک کر دی۔ ایڈریس بار میں سرٹیفکیٹ انتباہی آئیکن (\u26a0\ufe0f / غیر محفوظ) چیک کریں۔ Android پر OSCAR کا Root CA سرٹیفکیٹ انسٹال کرنے کے بعد، Settings \u2192 Apps \u2192 Chrome \u2192 Force stop کھولیں، انتباہ ختم ہونے تک نئے ٹیب میں OSCAR دوبارہ کھولیں اور پھر کوشش کریں۔",
                "اس کے ساتھ سائن ان کریں",
                "تنظیم کا SSO فی الحال دستیاب نہیں ہے۔ اپنے مقامی OSCAR پاس ورڈ یا Passkey سے سائن ان کریں۔",
                "اپنا OSCAR پاس ورڈ اپ ڈیٹ کریں",
                "سائن ان مکمل کرنے کے لیے نیا پاس ورڈ (کم از کم 14 حروف) منتخب کریں۔",
                "موجودہ پاس ورڈ",
                "نیا پاس ورڈ",
                "نئے پاس ورڈ کی تصدیق کریں",
                "پاس ورڈ محفوظ کریں اور جاری رکھیں",
                "پاس ورڈ مماثل نہیں ہیں۔",
                "زبان");

        static LoginCopy forLanguage(String lang) {
            if (lang == null)
                return EN;
            switch (lang) {
                case "es": return ES;
                case "fr": return FR;
                case "el": return EL;
                case "zh": return ZH;
                case "hi": return HI;
                case "ar": return AR;
                case "bn": return BN;
                case "pt": return PT;
                case "ru": return RU;
                case "ur": return UR;
                default: return EN;
            }
        }
    }

    private static final class NamedPrincipal implements Principal {
        private final String name;

        NamedPrincipal(String name) {
            this.name = name;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String toString() {
            return name;
        }
    }
}
