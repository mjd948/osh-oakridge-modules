/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package org.sensorhub.impl.security.session;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.security.auth.Subject;
import javax.servlet.ServletException;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.eclipse.jetty.server.UserIdentity;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.security.session.OscarIdentityStore.PersistedSession;
import org.sensorhub.impl.security.session.OscarIdentityStore.UserProfileRecord;
import org.slf4j.Logger;

/**
 * Package-private collaborator managing session timeouts, opaque cookies, logout,
 * safe redirect validation, strict same-origin CSRF checks, JSON request/response
 * serialization, and credential-free Jetty {@link UserIdentity} construction.
 */
final class SessionLifecycleHelper {

    static final String LOGIN_PATH = "/login";
    static final String LOGOUT_PATH = "/logout";
    static final String SENSORHUB_LOGOUT_PATH = "/sensorhub/logout";
    static final String ADMIN_LOGOUT_PATH = "/admin/logout";
    static final String SENSORHUB_ADMIN_LOGOUT_PATH = "/sensorhub/admin/logout";
    static final String SENSORHUB_ADMIN_PATH = "/sensorhub/admin";
    static final String SESSION_PATH = "/session";
    static final String SENSORHUB_SESSION_PATH = "/sensorhub/session";
    static final String LANGUAGE_COOKIE_NAME = "osh-language";
    static final int LANGUAGE_COOKIE_MAX_AGE = 365 * 24 * 60 * 60;
    static final int MAX_JSON_BODY_BYTES = 64 * 1024;
    static final long PRUNE_INTERVAL_MILLIS = 60_000L;

    static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final ISecurityManager securityManager;
    private final OscarIdentityStore identityStore;
    private final Logger log;
    private final String cookieName;
    private final boolean secureCookie;
    private final String sameSite;
    private final String defaultRedirectPath;

    private volatile long idleTimeoutMillis;
    private volatile long absoluteTimeoutMillis;
    private volatile boolean allowKeepSignedIn;
    private volatile int persistentCookieMaxAgeSeconds;
    private volatile long nextPruneAt;

    SessionLifecycleHelper(BasicSessionConfig config,
                           ISecurityManager securityManager,
                           OscarIdentityStore identityStore,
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

        this.securityManager = securityManager;
        this.identityStore = identityStore;
        this.log = log;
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
    }

    long getIdleTimeoutMillis() {
        return idleTimeoutMillis;
    }

    void setIdleTimeoutMillis(long idleTimeoutMillis) {
        this.idleTimeoutMillis = idleTimeoutMillis;
    }

    long getAbsoluteTimeoutMillis() {
        return absoluteTimeoutMillis;
    }

    void setAbsoluteTimeoutMillis(long absoluteTimeoutMillis) {
        this.absoluteTimeoutMillis = absoluteTimeoutMillis;
    }

    boolean isAllowKeepSignedIn() {
        return allowKeepSignedIn;
    }

    void setAllowKeepSignedIn(boolean allowKeepSignedIn) {
        this.allowKeepSignedIn = allowKeepSignedIn;
    }

    int getPersistentCookieMaxAgeSeconds() {
        return persistentCookieMaxAgeSeconds;
    }

    void setPersistentCookieMaxAgeSeconds(int persistentCookieMaxAgeSeconds) {
        this.persistentCookieMaxAgeSeconds = persistentCookieMaxAgeSeconds;
    }

    boolean isSecureCookie() {
        return secureCookie;
    }

    String getSameSite() {
        return sameSite;
    }

    String getDefaultRedirectPath() {
        return defaultRedirectPath;
    }

    PersistedSession resolveActiveSession(HttpServletRequest request, HttpServletResponse response) {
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

    PersistedSession createSession(HttpServletRequest request,
                                   HttpServletResponse response,
                                   String username,
                                   boolean keepSignedIn) {
        String previousToken = readSessionCookie(request);
        boolean persistentCookie = allowKeepSignedIn && keepSignedIn;
        String token = identityStore.createSession(previousToken, username, persistentCookie);
        setSessionCookie(response, token, persistentCookie);
        return identityStore.validateAndTouchSession(token, idleTimeoutMillis, absoluteTimeoutMillis);
    }

    PersistedSession recordAuthSuccessAndCreateSession(HttpServletRequest request,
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

    UserIdentity withoutCredentials(String username) {
        IUserInfo info = securityManager != null ? securityManager.getUserInfo(username) : null;
        Set<String> roles = (info != null && info.getRoles() != null)
                ? new HashSet<>(info.getRoles())
                : Set.of();
        return new CredentialFreeUserIdentity(username, roles);
    }

    void setSessionCookie(HttpServletResponse response, String value, boolean persistentCookie) {
        if (value == null || !value.matches("^[A-Za-z0-9._~+/-]{1,512}$")) {
            throw new IllegalArgumentException("Invalid session cookie token");
        }
        String safeValue = value.replaceAll("[\r\n]", "");
        String maxAgeAttr = "";
        if (persistentCookie) {
            long effectiveMaxAge = persistentCookieMaxAgeSeconds;
            if (absoluteTimeoutMillis > 0) {
                effectiveMaxAge = Math.min(effectiveMaxAge, Math.max(60L, absoluteTimeoutMillis / 1000L));
            }
            maxAgeAttr = "; Max-Age=" + effectiveMaxAge;
        }
        response.addHeader("Set-Cookie", cookieName + "=" + safeValue + maxAgeAttr + cookieAttributes());
    }

    void expireCookie(HttpServletResponse response) {
        response.addHeader("Set-Cookie", cookieName + "=; Max-Age=0" + cookieAttributes());
    }

    String cookieAttributes() {
        return "; Path=/; HttpOnly; SameSite=" + sameSite + (secureCookie ? "; Secure" : "");
    }

    void setLanguageCookie(HttpServletResponse response, String lang) {
        String safeLang = SessionLoginHtmlRenderer.normalizeSupportedLanguage(lang);
        if (safeLang == null) {
            safeLang = "en";
        }
        response.addHeader("Set-Cookie", LANGUAGE_COOKIE_NAME + "=" + safeLang
                + "; Path=/; Max-Age=" + LANGUAGE_COOKIE_MAX_AGE
                + "; SameSite=Lax" + (secureCookie ? "; Secure" : ""));
    }

    String readSessionCookie(HttpServletRequest request) {
        return readCookie(request, cookieName);
    }

    static String readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null)
            return null;
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName()))
                return cookie.getValue();
        }
        return null;
    }

    void pruneExpiredSessions() {
        long now = System.currentTimeMillis();
        if (now < nextPruneAt)
            return;
        nextPruneAt = now + PRUNE_INTERVAL_MILLIS;
        identityStore.pruneExpiredSessions(idleTimeoutMillis, absoluteTimeoutMillis);
    }

    void logout(HttpServletRequest request, HttpServletResponse response, String normalizedPath)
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

    static boolean isLogoutPath(String path) {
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
            URI uri = URI.create(referer.trim());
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

    String normalizedRequestPath(HttpServletRequest request) {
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

    String extractSessionApiSubpath(String normalizedPath) {
        if (SESSION_PATH.equals(normalizedPath) || SENSORHUB_SESSION_PATH.equals(normalizedPath))
            return "";
        if (normalizedPath.startsWith(SESSION_PATH + "/"))
            return normalizedPath.substring(SESSION_PATH.length());
        if (normalizedPath.startsWith(SENSORHUB_SESSION_PATH + "/"))
            return normalizedPath.substring(SENSORHUB_SESSION_PATH.length());
        return null;
    }

    String buildContinueFromRequest(HttpServletRequest request) {
        String target = request.getRequestURI();
        if (target == null || target.isEmpty())
            target = defaultRedirectPath;
        if (request.getQueryString() != null && !request.getQueryString().isEmpty())
            target += "?" + request.getQueryString();
        return target;
    }

    String defaultLandingForUser(UserProfileRecord profile) {
        if (profile != null && profile.allowedViews != null && !profile.allowedViews.isEmpty()) {
            return "/?view=" + URLEncoder.encode(profile.allowedViews.get(0), StandardCharsets.UTF_8);
        }
        return defaultRedirectPath;
    }

    boolean acceptsHtml(HttpServletRequest request) {
        String accept = request.getHeader("Accept");
        return accept != null && accept.contains("text/html");
    }

    void redirectToLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String target = buildContinueFromRequest(request);
        String loginUrl = LOGIN_PATH + "?continue="
                + URLEncoder.encode(redirectTarget(target), StandardCharsets.UTF_8);
        response.sendRedirect(response.encodeRedirectURL(loginUrl));
    }

    String redirectTarget(String candidate) {
        return isSafeRedirectTarget(candidate) ? candidate : defaultRedirectPath;
    }

    static boolean isSafeRedirectTarget(String target) {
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

    String buildExternalOrigin(HttpServletRequest request) {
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

    static String resolveExternalBaseUrl(HttpServletRequest request) {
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

    Set<String> resolveStrictSameOrigins(HttpServletRequest request) {
        Set<String> origins = new LinkedHashSet<>();
        origins.add(buildExternalOrigin(request));
        if (!secureCookie) {
            origins.add("http://localhost:8282");
            origins.add("http://localhost:3000");
        }
        return origins;
    }

    static String extractOriginFromUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank())
            return null;
        try {
            URI uri = URI.create(rawUrl.trim());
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

    boolean requireJsonSameOrigin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        return requireSameOrigin(request, response, true, false);
    }

    boolean requireSameOrigin(HttpServletRequest request,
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

    static JsonObject parseJsonBody(HttpServletRequest request) throws IOException {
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

    static String getJsonString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key))
            return null;
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }

    static boolean getJsonBoolean(JsonObject obj, String key, boolean defaultVal) {
        if (obj == null || !obj.has(key))
            return defaultVal;
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean())
                ? el.getAsBoolean()
                : defaultVal;
    }

    static List<String> getJsonStringList(JsonElement el) {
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

    static String urlDecodeSegment(String raw) {
        return URLDecoder.decode(raw, StandardCharsets.UTF_8);
    }

    static String clientIp(HttpServletRequest request) {
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank())
            return realIp.trim();
        String remote = request.getRemoteAddr();
        return remote != null ? remote : "unknown";
    }

    static void sendJson(HttpServletResponse response, int status, Object payload) throws IOException {
        byte[] body = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        response.setStatus(status);
        response.setContentType("application/json; charset=UTF-8");
        response.setContentLength(body.length);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.getOutputStream().write(body);
    }

    static void sendJsonError(HttpServletResponse response, int status, String message) throws IOException {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("error", message == null ? "Request failed" : message);
        sendJson(response, status, err);
    }

    static boolean isClientDisconnect(Throwable err) {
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

    static String sanitizeExternalConsoleUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank())
            return "";
        String trimmed = rawUrl.trim();
        if (trimmed.length() > 512)
            throw new IllegalArgumentException("External SSO console URL is too long");
        final URI parsed;
        try {
            parsed = URI.create(trimmed);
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

    static final class CredentialFreeUserIdentity implements UserIdentity {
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

    static final class NamedPrincipal implements Principal {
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
