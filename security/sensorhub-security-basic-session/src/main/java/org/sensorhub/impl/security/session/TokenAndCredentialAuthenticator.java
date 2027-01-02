/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package org.sensorhub.impl.security.session;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.eclipse.jetty.security.UserAuthentication;
import org.eclipse.jetty.server.Authentication;
import org.eclipse.jetty.server.UserIdentity;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.security.session.OscarIdentityStore.FederationTokenRecord;
import org.sensorhub.impl.security.session.OscarIdentityStore.MobileTokenRecord;
import org.sensorhub.impl.security.session.OscarIdentityStore.PersistedSession;
import org.sensorhub.impl.security.session.OscarIdentityStore.UserProfileRecord;
import org.slf4j.Logger;

/**
 * Package-private collaborator authenticating stateless {@code oscar_mob_*} / {@code oscar_fed_*}
 * Bearer tokens, Trusted Zero-Trust Tunnel SSO headers, and HTTP Basic credentials with a
 * bounded per-JVM-peppered SHA-256 verification cache.
 */
final class TokenAndCredentialAuthenticator {

    static final String AUTH_METHOD = "BASIC+SESSION";
    static final int MAX_AUTH_HEADER_LENGTH = 16 * 1024;
    static final int MAX_BASIC_AUTH_CACHE_ENTRIES = 256;
    static final long DEFAULT_BASIC_AUTH_CACHE_TTL_MS = 30_000L;

    private static final byte[] BASIC_AUTH_CACHE_PEPPER = generateBasicAuthCachePepper();

    record TunnelAuthResult(Authentication authentication, PersistedSession session) {}

    private record CachedBasicAuth(byte[] digest, String storedHash, long expiresAtMillis) {}

    private enum LocalVerifyOutcome {
        FAILED,
        VERIFIED_FRESH,
        VERIFIED_CACHED
    }

    private final BasicSessionConfig config;
    private final ISecurityManager securityManager;
    private final OscarIdentityStore identityStore;
    private final SessionLifecycleHelper sessionHelper;
    private final SyslogTlsForwarder syslogForwarder;
    private final Logger log;

    private static final int BASIC_AUTH_VERIFY_STRIPE_COUNT = 64;

    private final ConcurrentHashMap<String, CachedBasicAuth> verifiedBasicAuthCache = new ConcurrentHashMap<>();
    private final Object[] basicAuthVerifyStripes = createVerifyStripes();
    private final AtomicLong basicAuthCacheHits = new AtomicLong();
    private final AtomicLong basicAuthFullVerifications = new AtomicLong();

    private volatile LongSupplier basicAuthClock = System::currentTimeMillis;
    private volatile long basicAuthCacheTtlMs = DEFAULT_BASIC_AUTH_CACHE_TTL_MS;

    TokenAndCredentialAuthenticator(BasicSessionConfig config,
                                    ISecurityManager securityManager,
                                    OscarIdentityStore identityStore,
                                    SessionLifecycleHelper sessionHelper,
                                    SyslogTlsForwarder syslogForwarder,
                                    Logger log) {
        this.config = config;
        this.securityManager = securityManager;
        this.identityStore = identityStore;
        this.sessionHelper = sessionHelper;
        this.syslogForwarder = syslogForwarder;
        this.log = log;
    }

    private static Object[] createVerifyStripes() {
        Object[] stripes = new Object[BASIC_AUTH_VERIFY_STRIPE_COUNT];
        for (int i = 0; i < stripes.length; i++) {
            stripes[i] = new Object();
        }
        return stripes;
    }

    private Object basicAuthVerifyStripe(String username) {
        return basicAuthVerifyStripes[Math.floorMod(username.hashCode(), basicAuthVerifyStripes.length)];
    }

    private static byte[] generateBasicAuthCachePepper() {
        byte[] pepper = new byte[32];
        new SecureRandom().nextBytes(pepper);
        return pepper;
    }

    static boolean isAuthorizedMobileTokenPath(String requestUri, String boundLaneKey) {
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

    Authentication authenticateBearerToken(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.regionMatches(true, 0, "Bearer ", 0, 7))
            return null;
        if (authHeader.length() > MAX_AUTH_HEADER_LENGTH) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Authorization header is too large");
            return Authentication.SEND_FAILURE;
        }
        String rawToken = authHeader.substring(7).trim();
        String clientIp = SessionLifecycleHelper.clientIp(request);
        String requestUri = request.getRequestURI();

        // Stateless lane-bound OSCAR-MIKE mobile upload tokens (Authorization: Bearer oscar_mob_...).
        // Hard-scoped to /sensorhub/buckets/mobile/<boundLaneKey>[/live|/event[/<id>]] before any servlet runs.
        if (rawToken.startsWith(OscarIdentityStore.MOBILE_TOKEN_PREFIX)) {
            MobileTokenRecord mob = identityStore.authenticateMobileToken(rawToken);
            if (mob == null) {
                log.warn("Rejected invalid or expired Mobile Bearer token from {}", clientIp);
                syslogForwarder.forwardAuthFailure(
                        "bearer-mobile", null, clientIp, HttpServletResponse.SC_UNAUTHORIZED,
                        "Rejected invalid or expired Mobile Bearer token", requestUri);
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                return Authentication.SEND_FAILURE;
            }
            if (!isAuthorizedMobileTokenPath(requestUri, mob.laneKey)) {
                log.warn("Rejected Mobile Bearer token '{}' (bound to lane '{}') on unauthorized path '{}'",
                        mob.id, mob.laneKey, requestUri);
                syslogForwarder.forwardAuthFailure(
                        "bearer-mobile", mob.serviceUserId, clientIp, HttpServletResponse.SC_FORBIDDEN,
                        "Mobile Bearer token '" + mob.id + "' rejected outside bound lane " + mob.laneKey,
                        requestUri);
                response.sendError(HttpServletResponse.SC_FORBIDDEN,
                        "Mobile upload token is scoped strictly to lane " + mob.laneKey);
                return Authentication.SEND_FAILURE;
            }
            request.setAttribute(BasicSessionAuthenticator.ATTR_MOBILE_TOKEN_LANE_KEY, mob.laneKey);
            return new UserAuthentication(AUTH_METHOD, sessionHelper.withoutCredentials(mob.serviceUserId));
        }

        // Upstream Zero-Trust ingress proxies validate their own edge JWT in Authorization: Bearer
        // and forward the header upstream alongside OSCAR_SESSION cookies or X-Oscar-Tunnel-Secret.
        // Only oscar_fed_* and oscar_mob_* tokens are OSCAR Bearer tokens; non-OSCAR Bearer headers
        // fall through to session-cookie / trusted-tunnel verification, whereas any oscar_fed_* or
        // oscar_mob_* token fails closed immediately on revocation or expiry.
        if (!rawToken.startsWith(OscarIdentityStore.FED_TOKEN_PREFIX)) {
            return null;
        }
        FederationTokenRecord fed = identityStore.authenticateFederationToken(rawToken);
        if (fed == null) {
            log.warn("Rejected invalid or expired Federation Bearer token from {}", clientIp);
            syslogForwarder.forwardAuthFailure(
                    "bearer-federation", null, clientIp, HttpServletResponse.SC_UNAUTHORIZED,
                    "Rejected invalid or expired Federation Bearer token", requestUri);
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return Authentication.SEND_FAILURE;
        }
        return new UserAuthentication(AUTH_METHOD, sessionHelper.withoutCredentials(fed.serviceUserId));
    }

    boolean hasVerifiedTunnelSecret(HttpServletRequest request) {
        if (request == null || !config.trustedTunnelSsoEnabled)
            return false;
        String sharedSecret = config.trustedTunnelSharedSecret;
        if (sharedSecret == null || sharedSecret.length() < 16)
            return false;

        String providedSecret = request.getHeader("X-Oscar-Tunnel-Secret");
        return providedSecret != null && MessageDigest.isEqual(
                sharedSecret.getBytes(StandardCharsets.UTF_8),
                providedSecret.getBytes(StandardCharsets.UTF_8));
    }

    String extractVerifiedTunnelRawUser(HttpServletRequest request) {
        if (!hasVerifiedTunnelSecret(request))
            return null;

        String headerName = (config.trustedTunnelUserHeader == null || config.trustedTunnelUserHeader.isBlank())
                ? "X-Authentik-Username"
                : config.trustedTunnelUserHeader.trim();
        String rawTunnelUser = request.getHeader(headerName);
        return (rawTunnelUser == null || rawTunnelUser.isBlank()) ? null : rawTunnelUser;
    }

    TunnelAuthResult authenticateTrustedTunnel(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        String rawTunnelUser = extractVerifiedTunnelRawUser(request);
        if (rawTunnelUser == null)
            return null;

        String clientIp = SessionLifecycleHelper.clientIp(request);
        String requestUri = request.getRequestURI();
        String sanitizedUser = OidcClientHelper.sanitizeOidcUsername(rawTunnelUser);
        String username;
        try {
            username = identityStore.resolveExternalSsoUsernameOrRejectCollision(sanitizedUser);
        } catch (OscarIdentityStore.LocalAccountCollisionException collision) {
            log.warn("Rejected Trusted Tunnel SSO collision onto local account '{}': {}",
                    sanitizedUser, collision.getMessage());
            syslogForwarder.forwardAuthFailure(
                    "trusted-tunnel", sanitizedUser, clientIp, HttpServletResponse.SC_FORBIDDEN,
                    collision.getMessage(), requestUri);
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_FORBIDDEN, collision.getMessage());
            return new TunnelAuthResult(Authentication.SEND_FAILURE, null);
        } catch (SecurityException se) {
            log.warn("Rejected Trusted Tunnel SSO identity '{}': {}", sanitizedUser, se.getMessage());
            syslogForwarder.forwardAuthFailure(
                    "trusted-tunnel", sanitizedUser, clientIp, HttpServletResponse.SC_FORBIDDEN,
                    se.getMessage(), requestUri);
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_FORBIDDEN, se.getMessage());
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

        PersistedSession created = sessionHelper.recordAuthSuccessAndCreateSession(
                request, response, clientIp, username, true);
        return new TunnelAuthResult(
                new UserAuthentication(AUTH_METHOD, sessionHelper.withoutCredentials(username)),
                created);
    }

    Authentication authenticateBasic(HttpServletRequest request, HttpServletResponse response)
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

        String remoteIp = SessionLifecycleHelper.clientIp(request);
        String requestUri = request.getRequestURI();
        String rawUsername = credentials.substring(0, separator);
        if (OscarIdentityStore.isInternalServiceUser(rawUsername)) {
            log.warn("Rejected HTTP Basic authentication for internal service user '{}'", rawUsername);
            syslogForwarder.forwardAuthFailure(
                    "basic", rawUsername, remoteIp, HttpServletResponse.SC_UNAUTHORIZED,
                    "Rejected HTTP Basic authentication for internal service user", requestUri);
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return Authentication.SEND_FAILURE;
        }

        String username = identityStore.resolveUsername(rawUsername);
        if (OscarIdentityStore.isInternalServiceUser(username)) {
            log.warn("Rejected HTTP Basic authentication for internal service user '{}'", username);
            syslogForwarder.forwardAuthFailure(
                    "basic", username, remoteIp, HttpServletResponse.SC_UNAUTHORIZED,
                    "Rejected HTTP Basic authentication for internal service user", requestUri);
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return Authentication.SEND_FAILURE;
        }
        String password = credentials.substring(separator + 1);

        if (identityStore.isRateLimited(remoteIp, username)) {
            verifiedBasicAuthCache.remove(username);
            syslogForwarder.forwardAuthFailure(
                    "basic", username, remoteIp, 429,
                    "HTTP Basic authentication rate limited", requestUri);
            response.sendError(429, "Too many failed sign-in attempts. Please wait a minute and try again.");
            return Authentication.SEND_FAILURE;
        }

        LocalVerifyOutcome outcome = verifyBasicCredentialsWithCache(username, password, request);
        if (outcome == LocalVerifyOutcome.FAILED) {
            identityStore.recordAuthFailure(remoteIp, username);
            log.warn("Failed Basic authentication for user '{}'", username);
            syslogForwarder.forwardAuthFailure(
                    "basic", username, remoteIp, HttpServletResponse.SC_UNAUTHORIZED,
                    "Failed HTTP Basic authentication", requestUri);
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return Authentication.SEND_FAILURE;
        }

        UserProfileRecord profile = identityStore.getProfile(username);
        if (profile != null && profile.mustChangePassword) {
            verifiedBasicAuthCache.remove(username);
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                    "Password change required before accessing OSCAR resources.");
            return Authentication.SEND_FAILURE;
        }

        UserIdentity identity = sessionHelper.withoutCredentials(username);
        if (outcome == LocalVerifyOutcome.VERIFIED_FRESH) {
            // HTTP Basic Auth is stateless (like Bearer service tokens): clear any rate-limit
            // failures without minting a persisted OSCAR_SESSION cookie that would churn disk
            // writes and evict active interactive browser sessions under MAX_SESSIONS_PER_USER.
            identityStore.recordStatelessAuthSuccess(remoteIp, username);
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

        // Lock-free fast path for valid, non-expired cached digests.
        if (matchesBasicAuthCache(username, password, storedHash, profile, now)) {
            basicAuthCacheHits.incrementAndGet();
            return LocalVerifyOutcome.VERIFIED_CACHED;
        }

        // Single-flight per-username stripe prevents 50-lane 310k-iter PBKDF2 thundering herds on
        // 30s cache TTL expiry without ever sharing verification outcomes across distinct passwords.
        synchronized (basicAuthVerifyStripe(username)) {
            UserProfileRecord lockedProfile = identityStore.getProfile(username);
            if (lockedProfile != null
                    && (!lockedProfile.enabled || OscarIdentityStore.isExternalSsoAuthSource(lockedProfile.authSource))) {
                verifiedBasicAuthCache.remove(username);
                return LocalVerifyOutcome.FAILED;
            }
            IUserInfo lockedUser = securityManager != null ? securityManager.getUserInfo(username) : null;
            String lockedStoredHash = lockedUser != null ? lockedUser.getPassword() : null;
            long lockedNow = basicAuthClock.getAsLong();

            if (matchesBasicAuthCache(username, password, lockedStoredHash, lockedProfile, lockedNow)) {
                basicAuthCacheHits.incrementAndGet();
                return LocalVerifyOutcome.VERIFIED_CACHED;
            }
            verifiedBasicAuthCache.remove(username);

            basicAuthFullVerifications.incrementAndGet();
            String verifiedHash = verifyLocalCredentialsReturningHash(username, password, request);
            if (verifiedHash == null) {
                verifiedBasicAuthCache.remove(username);
                return LocalVerifyOutcome.FAILED;
            }

            // Re-validate account state and stored hash AFTER PBKDF2 finishes so concurrent
            // password rotation, account disable, external-SSO switch, or deletion can never
            // poison the 30s cache with a revoked password or authenticate a revoked user.
            IUserInfo refreshedUser = securityManager != null ? securityManager.getUserInfo(username) : null;
            String currentStoredHash = refreshedUser != null ? refreshedUser.getPassword() : null;
            UserProfileRecord postProfile = identityStore.getProfile(username);
            if (currentStoredHash == null
                    || currentStoredHash.isEmpty()
                    || !MessageDigest.isEqual(
                            verifiedHash.getBytes(StandardCharsets.UTF_8),
                            currentStoredHash.getBytes(StandardCharsets.UTF_8))
                    || (postProfile != null
                            && (!postProfile.enabled
                                    || OscarIdentityStore.isExternalSsoAuthSource(postProfile.authSource)))) {
                verifiedBasicAuthCache.remove(username);
                return LocalVerifyOutcome.FAILED;
            }

            if (basicAuthCacheTtlMs > 0L
                    && (postProfile == null || !postProfile.mustChangePassword)) {
                putBasicAuthCacheEntry(
                        username,
                        new CachedBasicAuth(
                                computeBasicAuthCacheDigest(username, verifiedHash, password),
                                verifiedHash,
                                lockedNow + basicAuthCacheTtlMs),
                        lockedNow);
            }
            return LocalVerifyOutcome.VERIFIED_FRESH;
        }
    }

    private boolean matchesBasicAuthCache(String username,
                                          String password,
                                          String storedHash,
                                          UserProfileRecord profile,
                                          long now) {
        if (storedHash == null || basicAuthCacheTtlMs <= 0L
                || (profile != null && profile.mustChangePassword)) {
            return false;
        }
        CachedBasicAuth cached = verifiedBasicAuthCache.get(username);
        if (cached == null) {
            return false;
        }
        byte[] expectedDigest = computeBasicAuthCacheDigest(username, storedHash, password);
        return now < cached.expiresAtMillis()
                && MessageDigest.isEqual(
                        cached.storedHash().getBytes(StandardCharsets.UTF_8),
                        storedHash.getBytes(StandardCharsets.UTF_8))
                && MessageDigest.isEqual(cached.digest(), expectedDigest);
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

    void invalidateBasicAuthCache(String username) {
        if (username != null) {
            verifiedBasicAuthCache.remove(username);
        }
    }

    void invalidateAllBasicAuthCache() {
        verifiedBasicAuthCache.clear();
    }

    void setBasicAuthCacheConfigForTesting(LongSupplier clock, long ttlMs) {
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

    boolean verifyLocalCredentials(String username, String password, HttpServletRequest request) {
        return verifyLocalCredentialsReturningHash(username, password, request) != null;
    }

    /**
     * Verifies local BasicSecurityRealm credentials via PBKDF2 and returns the exact stored hash
     * that matched (or the newly upgraded hash if {@code upgradePasswordHashIfNeeded} ran), or
     * {@code null} on verification failure.
     */
    private String verifyLocalCredentialsReturningHash(String username, String password, HttpServletRequest request) {
        if (username == null || username.isBlank() || password == null || password.isEmpty())
            return null;
        if (OscarIdentityStore.isInternalServiceUser(username))
            return null;
        UserProfileRecord profile = identityStore.getProfile(username);
        if (profile != null && (!profile.enabled || OscarIdentityStore.isExternalSsoAuthSource(profile.authSource)))
            return null;

        // Authenticate strictly against BasicSecurityRealm + PasswordHasher; never delegate password
        // logins through OshLoginService's client-certificate/DN login path.
        IUserInfo user = securityManager != null ? securityManager.getUserInfo(username) : null;
        if (user == null || user.getPassword() == null || user.getPassword().isEmpty())
            return null;

        String storedHash = user.getPassword();
        if (!PasswordHasher.verifyPassword(storedHash, password))
            return null;

        String effectiveHash = storedHash;
        if (PasswordHasher.needsRehash(storedHash)) {
            String upgradedHash = identityStore.upgradePasswordHashIfNeeded(username, password, storedHash);
            if (upgradedHash != null) {
                effectiveHash = upgradedHash;
            }
        }

        // Re-validate account state and stored hash AFTER PBKDF2 (and any legacy rehash) finishes
        // so concurrent password rotation, disable, external-SSO switch, or deletion always fails
        // closed for both form login and HTTP Basic authentication.
        IUserInfo refreshedUser = securityManager != null ? securityManager.getUserInfo(username) : null;
        String currentStoredHash = refreshedUser != null ? refreshedUser.getPassword() : null;
        UserProfileRecord postProfile = identityStore.getProfile(username);
        if (currentStoredHash == null
                || currentStoredHash.isEmpty()
                || !MessageDigest.isEqual(
                        effectiveHash.getBytes(StandardCharsets.UTF_8),
                        currentStoredHash.getBytes(StandardCharsets.UTF_8))
                || (postProfile != null
                        && (!postProfile.enabled
                                || OscarIdentityStore.isExternalSsoAuthSource(postProfile.authSource)))) {
            return null;
        }
        return effectiveHash;
    }
}
