/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package org.sensorhub.impl.security.session;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.sensorhub.impl.security.session.OscarIdentityStore.EnrollmentInviteRecord;
import org.sensorhub.impl.security.session.OscarIdentityStore.PasskeyMatch;
import org.sensorhub.impl.security.session.OscarIdentityStore.PasskeyRecord;
import org.sensorhub.impl.security.session.OscarIdentityStore.PendingChallenge;
import org.sensorhub.impl.security.session.OscarIdentityStore.PersistedSession;
import org.sensorhub.impl.security.session.OscarIdentityStore.UserProfileRecord;
import org.sensorhub.impl.security.session.SessionLoginHtmlRenderer.LoginCopy;
import org.slf4j.Logger;

/**
 * Package-private collaborator handling enrollment invite flows, WebAuthn/Passkey
 * sign-in flows, authenticated self-service {@code /account/passkeys*} CRUD, and
 * Relying Party ID / allowed-origin resolution.
 */
final class PasskeyAndInviteFlowHandler {

    private final BasicSessionConfig config;
    private final OscarIdentityStore identityStore;
    private final SessionLifecycleHelper sessionHelper;
    private final SessionLoginHtmlRenderer htmlRenderer;
    private final TokenAndCredentialAuthenticator credentialAuth;
    private final SyslogTlsForwarder syslogForwarder;
    private final Logger log;

    PasskeyAndInviteFlowHandler(BasicSessionConfig config,
                                OscarIdentityStore identityStore,
                                SessionLifecycleHelper sessionHelper,
                                SessionLoginHtmlRenderer htmlRenderer,
                                TokenAndCredentialAuthenticator credentialAuth,
                                SyslogTlsForwarder syslogForwarder,
                                Logger log) {
        this.config = config;
        this.identityStore = identityStore;
        this.sessionHelper = sessionHelper;
        this.htmlRenderer = htmlRenderer;
        this.credentialAuth = credentialAuth;
        this.syslogForwarder = syslogForwarder;
        this.log = log;
    }

    // -------------------------------------------------------------------------
    // Onboarding Invite Enrollment Flows
    // -------------------------------------------------------------------------

    void handleLoginEnrollPage(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"GET".equalsIgnoreCase(request.getMethod()) && !"HEAD".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        String explicitLang = SessionLoginHtmlRenderer.normalizeSupportedLanguage(request.getParameter("lang"));
        String lang = explicitLang != null ? explicitLang : htmlRenderer.resolveLoginLanguage(request);
        if (explicitLang != null)
            sessionHelper.setLanguageCookie(response, explicitLang);

        String rawToken = request.getParameter("token");
        EnrollmentInviteRecord invite = identityStore.peekValidEnrollmentInvite(rawToken);
        if (invite == null) {
            htmlRenderer.renderEnrollPage(request, response, null, null, "/", lang, true, null,
                    isDomainRpId(resolveRpId(request)));
            return;
        }
        UserProfileRecord profile = identityStore.ensureProfile(invite.username);
        String target = request.getParameter("continue") != null
                ? sessionHelper.redirectTarget(request.getParameter("continue"))
                : sessionHelper.defaultLandingForUser(profile);
        htmlRenderer.renderEnrollPage(request, response, rawToken.trim(), profile, target, lang, false, null,
                isDomainRpId(resolveRpId(request)));
    }

    void handleLoginEnrollPassword(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        String lang = htmlRenderer.resolveLoginLanguage(request);
        LoginCopy copy = LoginCopy.forLanguage(lang);
        boolean rpSupported = isDomainRpId(resolveRpId(request));
        String rawToken = request.getParameter("token");
        EnrollmentInviteRecord invite = identityStore.peekValidEnrollmentInvite(rawToken);
        if (invite == null) {
            htmlRenderer.renderEnrollPage(request, response, null, null, "/", lang, true, null, rpSupported);
            return;
        }

        UserProfileRecord previewProfile = identityStore.ensureProfile(invite.username);
        String redirectTarget = request.getParameter("continue") != null
                ? sessionHelper.redirectTarget(request.getParameter("continue"))
                : sessionHelper.defaultLandingForUser(previewProfile);
        boolean keepSignedIn = sessionHelper.isAllowKeepSignedIn()
                && !"false".equalsIgnoreCase(request.getParameter("keepSignedIn"))
                && (request.getParameter("keepSignedIn") != null || request.getParameter("keepSignedInPresent") == null);

        String newPassword = request.getParameter("newPassword");
        String confirmPassword = request.getParameter("confirmPassword");
        if (newPassword == null || !newPassword.equals(confirmPassword)) {
            htmlRenderer.renderEnrollPage(request, response, rawToken.trim(), previewProfile, redirectTarget,
                    lang, true, copy.passwordMismatch, rpSupported);
            return;
        }

        try {
            UserProfileRecord completed = identityStore.consumeInviteWithPassword(rawToken.trim(), newPassword);
            if (credentialAuth != null && completed != null && completed.userId != null) {
                credentialAuth.invalidateBasicAuthCache(completed.userId);
            }
            sessionHelper.createSession(request, response, completed.userId, keepSignedIn);
            response.sendRedirect(response.encodeRedirectURL(redirectTarget));
        } catch (IllegalArgumentException | SecurityException e) {
            htmlRenderer.renderEnrollPage(request, response, rawToken.trim(), previewProfile, redirectTarget,
                    lang, true,
                    "Unable to complete enrollment. Verify that your password meets the 14-character policy and the invite link is still valid.",
                    rpSupported);
        }
    }

    void handleLoginEnrollPasskeyOptions(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (!sessionHelper.requireJsonSameOrigin(request, response))
            return;

        String rpId = resolveRpId(request);
        if (!isDomainRpId(rpId)) {
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                    "Passkeys require opening OSCAR via a domain name (such as oscar.local) rather than a raw IP address.");
            return;
        }

        JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
        String rawToken = SessionLifecycleHelper.getJsonString(body, "token");
        EnrollmentInviteRecord invite = identityStore.peekValidEnrollmentInvite(rawToken);
        if (invite == null) {
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_FORBIDDEN,
                    "Enrollment invite is invalid, expired, or has already been used.");
            return;
        }

        UserProfileRecord profile = identityStore.ensureProfile(invite.username);
        String redirectTarget = body.has("continue")
                ? sessionHelper.redirectTarget(SessionLifecycleHelper.getJsonString(body, "continue"))
                : sessionHelper.defaultLandingForUser(profile);
        boolean keepSignedIn = sessionHelper.isAllowKeepSignedIn()
                && SessionLifecycleHelper.getJsonBoolean(body, "keepSignedIn", true);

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
        SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, opts);
    }

    void handleLoginEnrollPasskeyVerify(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (!sessionHelper.requireJsonSameOrigin(request, response))
            return;

        try {
            JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
            String challengeToken = SessionLifecycleHelper.getJsonString(body, "challenge");
            String rawToken = SessionLifecycleHelper.getJsonString(body, "token");
            PendingChallenge pending = identityStore.consumeChallenge(challengeToken, "webauthn-enroll");
            if (pending == null || rawToken == null || !rawToken.trim().equals(pending.oidcNonce())) {
                SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                        "Passkey enrollment challenge expired. Reload and try again.");
                return;
            }

            JsonObject credObj = body.has("credential") && body.get("credential").isJsonObject()
                    ? body.getAsJsonObject("credential")
                    : null;
            JsonObject respObj = (credObj != null && credObj.has("response") && credObj.get("response").isJsonObject())
                    ? credObj.getAsJsonObject("response")
                    : null;
            String credId = SessionLifecycleHelper.getJsonString(credObj, "id");
            String clientDataJSON = SessionLifecycleHelper.getJsonString(respObj, "clientDataJSON");
            String attestationObject = SessionLifecycleHelper.getJsonString(respObj, "attestationObject");
            String customName = SessionLifecycleHelper.getJsonString(body, "name");
            List<String> transports = SessionLifecycleHelper.getJsonStringList(
                    respObj != null ? respObj.get("transports") : null);

            if (credId == null || clientDataJSON == null || attestationObject == null) {
                SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                        "Incomplete WebAuthn registration response.");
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
            if (credentialAuth != null && completed != null && completed.userId != null) {
                credentialAuth.invalidateBasicAuthCache(completed.userId);
            }
            sessionHelper.createSession(request, response, completed.userId, pending.keepSignedIn());
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, Map.of(
                    "enrolled", true,
                    "username", completed.userId,
                    "redirectUrl", pending.redirectTarget()));
        } catch (IllegalArgumentException | SecurityException e) {
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // WebAuthn Login Flows
    // -------------------------------------------------------------------------

    void handleLoginWebAuthnOptions(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (!sessionHelper.requireJsonSameOrigin(request, response))
            return;

        String rpId = resolveRpId(request);
        if (!isDomainRpId(rpId)) {
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                    "Passkeys require a domain name (such as oscar.local) rather than a raw IP address. Sign in with your password or open OSCAR via its hostname.");
            return;
        }

        JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
        String usernameHint = SessionLifecycleHelper.getJsonString(body, "username");
        String redirectTarget = sessionHelper.redirectTarget(SessionLifecycleHelper.getJsonString(body, "continue"));
        boolean keepSignedIn = sessionHelper.isAllowKeepSignedIn()
                && SessionLifecycleHelper.getJsonBoolean(body, "keepSignedIn", true);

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

        SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, out);
    }

    void handleLoginWebAuthnVerify(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (!sessionHelper.requireJsonSameOrigin(request, response))
            return;

        String remoteIp = SessionLifecycleHelper.clientIp(request);
        String requestUri = request.getRequestURI();
        if (identityStore.isRateLimited(remoteIp, null)) {
            syslogForwarder.forwardAuthFailure(
                    "webauthn", null, remoteIp, 429,
                    "WebAuthn authentication rate limited", requestUri);
            SessionLifecycleHelper.sendJsonError(response, 429,
                    "Too many sign-in attempts. Please wait a minute and try again.");
            return;
        }

        JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
        String challengeToken = SessionLifecycleHelper.getJsonString(body, "challenge");
        PendingChallenge pending = identityStore.consumeChallenge(challengeToken, "webauthn-login");
        if (pending == null) {
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                    "Passkey sign-in challenge expired. Please try again.");
            return;
        }

        JsonObject credObj = body.has("credential") && body.get("credential").isJsonObject()
                ? body.getAsJsonObject("credential")
                : null;
        JsonObject respObj = (credObj != null && credObj.has("response") && credObj.get("response").isJsonObject())
                ? credObj.getAsJsonObject("response")
                : null;
        String credentialId = SessionLifecycleHelper.getJsonString(credObj, "id");
        String clientDataJSON = SessionLifecycleHelper.getJsonString(respObj, "clientDataJSON");
        String authenticatorData = SessionLifecycleHelper.getJsonString(respObj, "authenticatorData");
        String signature = SessionLifecycleHelper.getJsonString(respObj, "signature");

        if (credentialId == null || clientDataJSON == null || authenticatorData == null || signature == null) {
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                    "Incomplete WebAuthn assertion payload.");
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
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_NOT_FOUND, notFound);
            return;
        }

        if (!identityStore.isUserActive(match.user().userId)) {
            identityStore.recordAuthFailure(remoteIp, match.user().userId);
            syslogForwarder.forwardAuthFailure(
                    "webauthn", match.user().userId, remoteIp, HttpServletResponse.SC_UNAUTHORIZED,
                    "WebAuthn sign-in rejected: account is disabled", requestUri);
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_UNAUTHORIZED, "Account is disabled.");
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

            boolean keepSignedIn = sessionHelper.isAllowKeepSignedIn()
                    && SessionLifecycleHelper.getJsonBoolean(body, "keepSignedIn", pending.keepSignedIn());
            sessionHelper.recordAuthSuccessAndCreateSession(
                    request, response, remoteIp, match.user().userId, keepSignedIn);

            String target = sessionHelper.redirectTarget(SessionLifecycleHelper.getJsonString(body, "continue"));
            if (target == null)
                target = pending.redirectTarget();
            if (match.user().mustChangePassword) {
                target = SessionLoginHtmlRenderer.LOGIN_PASSWORD_CHANGE_PATH + "?continue="
                        + URLEncoder.encode(target, StandardCharsets.UTF_8);
            }

            Map<String, Object> ok = new LinkedHashMap<>();
            ok.put("authenticated", true);
            ok.put("username", match.user().userId);
            ok.put("redirectUrl", target);
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, ok);
        } catch (IllegalArgumentException e) {
            identityStore.recordAuthFailure(remoteIp, match.user().userId);
            log.warn("Failed WebAuthn assertion for user '{}': {}", match.user().userId, e.getMessage());
            syslogForwarder.forwardAuthFailure(
                    "webauthn", match.user().userId, remoteIp, HttpServletResponse.SC_UNAUTHORIZED,
                    "Passkey verification failed", requestUri);
            SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_UNAUTHORIZED,
                    "Passkey verification failed.");
        }
    }

    // -------------------------------------------------------------------------
    // Authenticated Self-Service Passkey Management (/account/passkeys*)
    // -------------------------------------------------------------------------

    boolean handleAccountPasskeys(HttpServletRequest request,
                                  HttpServletResponse response,
                                  PersistedSession session,
                                  String subpath) throws IOException {
        String method = request.getMethod();
        String username = session.username;

        if ("/account/passkeys".equals(subpath) && "GET".equalsIgnoreCase(method)) {
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK,
                    buildPasskeyListPayload(request, username));
            return true;
        }

        if ("/account/passkeys/options".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            String rpId = resolveRpId(request);
            if (!isDomainRpId(rpId)) {
                SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                        "Passkeys require a domain name (for example oscar.local) rather than a raw IP address.");
                return true;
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
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK, opts);
            return true;
        }

        if ("/account/passkeys/verify".equals(subpath) && "POST".equalsIgnoreCase(method)) {
            JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
            String challengeToken = SessionLifecycleHelper.getJsonString(body, "challenge");
            PendingChallenge pending = identityStore.consumeChallenge(challengeToken, "webauthn-register");
            if (pending == null || !username.equals(pending.username())) {
                SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                        "Passkey registration challenge expired.");
                return true;
            }
            JsonObject credObj = body.has("credential") && body.get("credential").isJsonObject()
                    ? body.getAsJsonObject("credential")
                    : null;
            JsonObject respObj = (credObj != null && credObj.has("response") && credObj.get("response").isJsonObject())
                    ? credObj.getAsJsonObject("response")
                    : null;
            String credId = SessionLifecycleHelper.getJsonString(credObj, "id");
            String clientDataJSON = SessionLifecycleHelper.getJsonString(respObj, "clientDataJSON");
            String attestationObject = SessionLifecycleHelper.getJsonString(respObj, "attestationObject");
            String customName = SessionLifecycleHelper.getJsonString(body, "name");
            List<String> transports = SessionLifecycleHelper.getJsonStringList(
                    respObj != null ? respObj.get("transports") : null);

            if (credId == null || clientDataJSON == null || attestationObject == null) {
                SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_BAD_REQUEST,
                        "Incomplete WebAuthn registration response.");
                return true;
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
            SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK,
                    buildPasskeyListPayload(request, username));
            return true;
        }

        if (subpath.startsWith("/account/passkeys/")) {
            String credId = SessionLifecycleHelper.urlDecodeSegment(subpath.substring("/account/passkeys/".length()));
            if ("PUT".equalsIgnoreCase(method)) {
                JsonObject body = SessionLifecycleHelper.parseJsonBody(request);
                identityStore.renamePasskey(username, credId, SessionLifecycleHelper.getJsonString(body, "name"));
                SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK,
                        buildPasskeyListPayload(request, username));
                return true;
            }
            if ("DELETE".equalsIgnoreCase(method)) {
                boolean deleted = identityStore.deletePasskey(username, credId);
                if (!deleted) {
                    SessionLifecycleHelper.sendJsonError(response, HttpServletResponse.SC_NOT_FOUND,
                            "Passkey not found.");
                    return true;
                }
                SessionLifecycleHelper.sendJson(response, HttpServletResponse.SC_OK,
                        buildPasskeyListPayload(request, username));
                return true;
            }
        }
        return false;
    }

    Map<String, Object> buildPasskeyListPayload(HttpServletRequest request, String username) {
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

    // -------------------------------------------------------------------------
    // Relying Party ID & Origin Helpers
    // -------------------------------------------------------------------------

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
                URI uri = URI.create(raw.trim());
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

    String resolveRpId(HttpServletRequest request) {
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

    Set<String> resolveAllowedOrigins(HttpServletRequest request, String rpId) {
        Set<String> origins = new LinkedHashSet<>();
        String extOrigin = sessionHelper.buildExternalOrigin(request);
        origins.add(extOrigin);
        origins.add("https://" + rpId);
        if (!sessionHelper.isSecureCookie()) {
            origins.add("http://" + rpId);
            origins.add("http://localhost:8282");
            origins.add("http://localhost:3000");
        }
        return origins;
    }
}
