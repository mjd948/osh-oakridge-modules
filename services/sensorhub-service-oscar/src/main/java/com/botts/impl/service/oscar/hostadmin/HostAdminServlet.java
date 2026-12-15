/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.hostadmin;

import com.botts.impl.service.oscar.security.OscarServletSecurity;
import org.sensorhub.impl.security.session.OscarSettingsAuditLog;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.sensorhub.api.ISensorHub;
import org.slf4j.Logger;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Administrator-only HTTP servlet mounted at {@code /sensorhub/oscar/host-admin/*}.
 *
 * <ul>
 *   <li>{@code GET /status}: Returns merged detached host-agent bridge status, heartbeat
 *       freshness, sandbox/enablement flags, busy state, the 19 allowlisted actions,
 *       recent task summaries, and latest result per action.</li>
 *   <li>{@code POST /action}: Schema-validates an allowlisted host-admin action request
 *       (max 64 KiB JSON body) and atomically queues it via {@link HostAdminBridge},
 *       returning HTTP {@code 202 Accepted}.</li>
 *   <li>{@code GET /results/{requestId}}: Returns the task result document written by the
 *       detached host agent ({@code 200 OK}), a {@code QUEUED} snapshot while {@code request.json}
 *       still holds {@code requestId}, or {@code 404 Not Found} if absent.</li>
 * </ul>
 */
public final class HostAdminServlet extends HttpServlet {

    public static final String ENDPOINT_WILDCARD = "/oscar/host-admin/*";
    public static final String PUBLIC_SERVLET_PREFIX = "/sensorhub/oscar/host-admin";

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    private final ISensorHub hub;
    private final HostAdminBridge bridge;
    private final Logger log;

    public HostAdminServlet(ISensorHub hub, Logger log) {
        this(hub, new HostAdminBridge(log), log);
    }

    public HostAdminServlet(ISensorHub hub, HostAdminBridge bridge, Logger log) {
        this.hub = hub;
        this.bridge = Objects.requireNonNull(bridge, "bridge");
        this.log = log;
    }

    public HostAdminBridge getBridge() {
        return bridge;
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!requireAdminUser(req, resp)) {
            return;
        }
        String sub = normalizeSubpath(req);
        if (containsUnsafePathTokens(sub)) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid host-admin request path");
            return;
        }

        if ("/status".equals(sub) || "/".equals(sub)) {
            sendJson(resp, HttpServletResponse.SC_OK, bridge.readStatus());
            return;
        }

        if ("/results".equals(sub)) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "A canonical UUID requestId is required");
            return;
        }

        if (sub.startsWith("/results/")) {
            String requestId = sub.substring("/results/".length());
            try {
                JsonObject result = bridge.readResult(requestId);
                if (result == null) {
                    sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND,
                            "Host administration result not found for requestId: " + requestId);
                    return;
                }
                sendJson(resp, HttpServletResponse.SC_OK, result);
            } catch (IllegalArgumentException iae) {
                sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, iae.getMessage());
            } catch (SecurityException se) {
                sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, se.getMessage());
            } catch (Exception e) {
                if (log != null) {
                    log.warn("Failed reading host-admin result: {}", e.getMessage());
                }
                sendJsonError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                        "Unable to read host administration task result");
            }
            return;
        }

        sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown host-admin endpoint: " + sub);
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!requireAdminUser(req, resp)) {
            return;
        }
        if (!verifyCsrfHeaderOrSameOrigin(req, resp)) {
            return;
        }

        String sub = normalizeSubpath(req);
        if (containsUnsafePathTokens(sub)) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid host-admin request path");
            return;
        }
        if ("/cancel".equals(sub) || (sub.startsWith("/results/") && sub.endsWith("/cancel"))) {
            handleCancelPost(req, resp, sub);
            return;
        }
        if (!"/action".equals(sub)) {
            sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown host-admin endpoint: " + sub);
            return;
        }

        String username = OscarServletSecurity.resolveUsername(req);
        JsonObject paramsObj = null;
        try {
            JsonObject body = OscarServletSecurity.readBoundedJsonObject(req);
            for (String key : body.keySet()) {
                if (!"action".equals(key) && !"params".equals(key)) {
                    throw new IllegalArgumentException(
                            "Unexpected top-level field in host-admin request body: '" + key + "'.");
                }
            }

            JsonElement actionEl = body.get("action");
            if (actionEl == null || actionEl.isJsonNull()
                    || !actionEl.isJsonPrimitive() || !actionEl.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Field 'action' must be a non-empty string.");
            }
            String action = actionEl.getAsString();

            JsonElement paramsEl = body.get("params");
            if (paramsEl == null || paramsEl.isJsonNull()) {
                paramsObj = new JsonObject();
            } else if (paramsEl.isJsonObject()) {
                paramsObj = paramsEl.getAsJsonObject();
            } else {
                throw new IllegalArgumentException("Field 'params' must be a JSON object.");
            }

            JsonObject accepted = bridge.queueAction(action, paramsObj, username);
            String clientIp = req.getHeader("X-Forwarded-For");
            if (clientIp == null || clientIp.isBlank()) {
                clientIp = req.getRemoteAddr();
            } else if (clientIp.contains(",")) {
                clientIp = clientIp.substring(0, clientIp.indexOf(',')).trim();
            }
            String authMode = req.getHeader("X-Oscar-Tunnel-Secret") != null ? "trusted-tunnel" : "session";
            OscarSettingsAuditLog.defaultLog().recordSimple(
                    username, authMode, clientIp, "host_admin", action, "HostAdminAction",
                    action, action, HttpServletResponse.SC_ACCEPTED,
                    "Queued host administration action '" + action + "'"
            );
            sendJson(resp, HttpServletResponse.SC_ACCEPTED, accepted);
        } catch (OscarServletSecurity.PayloadTooLargeException ptle) {
            sendJsonError(resp, OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, ptle.getMessage());
        } catch (SecurityException se) {
            sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, se.getMessage());
        } catch (HostAdminBridge.ConflictException ce) {
            sendJsonError(resp, HttpServletResponse.SC_CONFLICT, ce.getMessage());
        } catch (IllegalStateException ise) {
            sendJsonError(resp, HttpServletResponse.SC_CONFLICT, ise.getMessage());
        } catch (IllegalArgumentException iae) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, iae.getMessage());
        } catch (Exception e) {
            if (log != null) {
                log.warn("Host-admin action submission failed: {}", e.getClass().getSimpleName());
            }
            sendJsonError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Unable to queue host administration action");
        } finally {
            if (paramsObj != null && paramsObj.has("authKey")) {
                paramsObj.remove("authKey");
            }
        }
    }

    private void handleCancelPost(HttpServletRequest req, HttpServletResponse resp, String sub) throws IOException {
        String username = OscarServletSecurity.resolveUsername(req);
        try {
            String requestId;
            if ("/cancel".equals(sub)) {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req);
                for (String key : body.keySet()) {
                    if (!"requestId".equals(key)) {
                        throw new IllegalArgumentException(
                                "Unexpected top-level field in host-admin cancel body: '" + key + "'.");
                    }
                }
                JsonElement idEl = body.get("requestId");
                if (idEl == null || idEl.isJsonNull()
                        || !idEl.isJsonPrimitive() || !idEl.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("Field 'requestId' must be a canonical UUID string.");
                }
                requestId = idEl.getAsString();
            } else {
                requestId = sub.substring("/results/".length(), sub.length() - "/cancel".length());
            }
            JsonObject accepted = bridge.requestCancel(requestId, username);
            sendJson(resp, HttpServletResponse.SC_ACCEPTED, accepted);
        } catch (OscarServletSecurity.PayloadTooLargeException ptle) {
            sendJsonError(resp, OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, ptle.getMessage());
        } catch (SecurityException se) {
            sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, se.getMessage());
        } catch (IllegalArgumentException iae) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, iae.getMessage());
        } catch (Exception e) {
            if (log != null) {
                log.warn("Host-admin cancel submission failed: {}", e.getClass().getSimpleName());
            }
            sendJsonError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Unable to submit host administration task cancellation");
        }
    }

    private boolean requireAdminUser(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String username = OscarServletSecurity.resolveUsername(req);
        if (username == null || username.isBlank()) {
            sendJsonError(resp, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required");
            return false;
        }
        if (OscarServletSecurity.isAdmin(hub, req, username)) {
            return true;
        }
        sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Administrator role required");
        return false;
    }

    private static boolean verifyCsrfHeaderOrSameOrigin(HttpServletRequest req, HttpServletResponse resp)
            throws IOException {
        String xrw = req.getHeader("X-Requested-With");
        if (xrw != null && !xrw.isBlank()) {
            return true;
        }
        String origin = req.getHeader("Origin");
        if (origin != null && !origin.isBlank()) {
            try {
                URI originUri = URI.create(origin);
                String hostHeader = req.getHeader("X-Forwarded-Host");
                if (hostHeader == null || hostHeader.isBlank()) {
                    hostHeader = req.getHeader("Host");
                }
                if (hostHeader != null && originUri.getAuthority() != null
                        && hostHeader.trim().equalsIgnoreCase(originUri.getAuthority().trim())) {
                    return true;
                }
            } catch (Exception ignored) {
            }
        }
        sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN,
                "Missing X-Requested-With header or mismatched Origin on state-changing request");
        return false;
    }

    private static String normalizeSubpath(HttpServletRequest req) {
        String path = req.getPathInfo();
        if (path == null || path.isBlank()) {
            return "/";
        }
        String trimmed = path.trim();
        while (trimmed.length() > 1 && trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.startsWith("/") ? trimmed : ("/" + trimmed);
    }

    private static boolean containsUnsafePathTokens(String sub) {
        return sub.contains("..") || sub.contains("\\") || sub.indexOf('\0') >= 0;
    }

    private static void sendJson(HttpServletResponse resp, int statusCode, JsonObject payload) throws IOException {
        byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        resp.setStatus(statusCode);
        resp.setContentType("application/json;charset=utf-8");
        resp.setContentLength(bytes.length);
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.getOutputStream().write(bytes);
    }

    private static void sendJsonError(HttpServletResponse resp, int statusCode, String message) throws IOException {
        JsonObject err = new JsonObject();
        err.addProperty("error", message == null ? "Request failed" : message);
        sendJson(resp, statusCode, err);
    }
}
