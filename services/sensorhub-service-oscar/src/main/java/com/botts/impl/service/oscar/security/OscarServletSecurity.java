/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.security;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;

import javax.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * Shared RBAC role-resolution and bounded JSON body-parsing helpers for OSCAR
 * management, diagnostics, sandbox, and extension servlets.
 *
 * <ul>
 *   <li>Always validates authenticated principals against {@link ISecurityManager}
 *       roles rather than trusting bare {@code getRemoteUser() != null} or literal
 *       {@code "admin"} username checks.</li>
 *   <li>Rejects federation service accounts ({@code svc-fed-*}) on interactive
 *       user/admin management endpoints.</li>
 *   <li>Enforces strict request body size caps on JSON endpoints (mapping oversize
 *       payloads to HTTP {@code 413 Payload Too Large}).</li>
 * </ul>
 */
public final class OscarServletSecurity {

    public static final int DEFAULT_MAX_JSON_BODY_BYTES = 64 * 1024;
    public static final int MAX_JSON_DEPTH = 32;
    public static final int MAX_JSON_NODES = 100_000;
    public static final int SC_PAYLOAD_TOO_LARGE = 413;

    public static final Set<String> ROLE_ADMIN = Set.of("admin");
    public static final Set<String> ROLES_OPERATOR_OR_ADMIN = Set.of("admin", "operator");
    public static final Set<String> ROLES_ANY_OSCAR_USER = Set.of("admin", "operator", "viewer");

    private static final String FEDERATION_USER_PREFIX = "svc-fed-";

    public static final class PayloadTooLargeException extends IOException {
        private final int maxBytes;

        public PayloadTooLargeException(int maxBytes) {
            super("Request body exceeds maximum allowed size of " + maxBytes + " bytes");
            this.maxBytes = maxBytes;
        }

        public int getMaxBytes() {
            return maxBytes;
        }
    }

    private OscarServletSecurity() {
    }

    public static String resolveUsername(HttpServletRequest req) {
        if (req == null) {
            return null;
        }
        if (req.getUserPrincipal() != null && req.getUserPrincipal().getName() != null
                && !req.getUserPrincipal().getName().isBlank()) {
            return req.getUserPrincipal().getName().trim();
        }
        String remote = req.getRemoteUser();
        return remote != null && !remote.isBlank() ? remote.trim() : null;
    }

    public static boolean isFederationServiceAccount(String username) {
        return username != null
                && username.trim().toLowerCase(Locale.ROOT).startsWith(FEDERATION_USER_PREFIX);
    }

    public static boolean hasAnyRole(
            ISensorHub hub,
            HttpServletRequest req,
            String username,
            Set<String> allowedRoles
    ) {
        if (username == null || username.isBlank() || allowedRoles == null || allowedRoles.isEmpty()) {
            return false;
        }
        ISecurityManager sm = hub != null ? hub.getSecurityManager() : null;
        if (sm != null) {
            try {
                IUserInfo info = sm.getUserInfo(username);
                if (info == null || info.getRoles() == null) {
                    return false;
                }
                for (String role : info.getRoles()) {
                    if (role == null) {
                        continue;
                    }
                    String norm = role.trim().toLowerCase(Locale.ROOT);
                    if ("*".equals(norm) || allowedRoles.contains(norm)) {
                        return true;
                    }
                }
                return false;
            } catch (IllegalStateException noUserRegistry) {
                // Hub has no IUserRegistry module registered (e.g. embedded test hub); fall through to container role check
            }
        }
        if (req != null) {
            for (String role : allowedRoles) {
                try {
                    if (req.isUserInRole(role)) {
                        return true;
                    }
                } catch (RuntimeException ignored) {
                    // Proxy or container may return null for unmocked boolean method
                }
            }
        }
        return false;
    }

    public static boolean isAdmin(ISensorHub hub, HttpServletRequest req, String username) {
        return !isFederationServiceAccount(username)
                && hasAnyRole(hub, req, username, ROLE_ADMIN);
    }

    public static boolean isOperatorOrAdmin(ISensorHub hub, HttpServletRequest req, String username) {
        return !isFederationServiceAccount(username)
                && hasAnyRole(hub, req, username, ROLES_OPERATOR_OR_ADMIN);
    }

    public static boolean hasValidInteractiveUserRole(ISensorHub hub, HttpServletRequest req, String username) {
        return !isFederationServiceAccount(username)
                && hasAnyRole(hub, req, username, ROLES_ANY_OSCAR_USER);
    }

    public static JsonObject readBoundedJsonObject(HttpServletRequest req) throws IOException {
        return readBoundedJsonObject(req, DEFAULT_MAX_JSON_BODY_BYTES);
    }

    public static JsonObject readBoundedJsonObject(HttpServletRequest req, int maxBytes) throws IOException {
        if (req == null) {
            return new JsonObject();
        }
        long declaredLen = -1L;
        try {
            declaredLen = req.getContentLengthLong();
        } catch (RuntimeException ignored) {
            // Proxy stubs may leave getContentLengthLong unimplemented
        }
        if (declaredLen > maxBytes) {
            throw new PayloadTooLargeException(maxBytes);
        }
        InputStream in = req.getInputStream();
        if (in == null) {
            return new JsonObject();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 4096));
        byte[] buf = new byte[4096];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            total += n;
            if (total > maxBytes) {
                throw new PayloadTooLargeException(maxBytes);
            }
            out.write(buf, 0, n);
        }
        String raw = out.toString(StandardCharsets.UTF_8).trim();
        if (raw.isEmpty()) {
            return new JsonObject();
        }
        validateJsonStructure(raw, MAX_JSON_DEPTH, MAX_JSON_NODES);
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            if (parsed == null || !parsed.isJsonObject()) {
                throw new IllegalArgumentException("Request body must be a JSON object");
            }
            return parsed.getAsJsonObject();
        } catch (JsonSyntaxException jse) {
            throw new IllegalArgumentException("Malformed JSON request body: " + jse.getMessage(), jse);
        }
    }

    /**
     * Iterative {@link JsonReader} pre-validation guard enforcing strict nesting depth and total
     * JSON node caps before {@link JsonParser#parseString(String)} runs, preventing recursive
     * {@link StackOverflowError} and heap exhaustion on adversarial payloads.
     */
    public static void validateJsonStructure(String rawJson, int maxDepth, int maxNodes) {
        if (rawJson == null || rawJson.isBlank()) {
            return;
        }
        int depth = 0;
        int nodes = 0;
        try (JsonReader reader = new JsonReader(new StringReader(rawJson))) {
            while (true) {
                JsonToken token = reader.peek();
                switch (token) {
                    case BEGIN_OBJECT -> {
                        if (++depth > maxDepth) {
                            throw new IllegalArgumentException(
                                    "JSON nesting depth exceeds maximum allowed depth of " + maxDepth);
                        }
                        if (++nodes > maxNodes) {
                            throw new IllegalArgumentException(
                                    "JSON document exceeds maximum allowed node count of " + maxNodes);
                        }
                        reader.beginObject();
                    }
                    case END_OBJECT -> {
                        reader.endObject();
                        depth = Math.max(0, depth - 1);
                    }
                    case BEGIN_ARRAY -> {
                        if (++depth > maxDepth) {
                            throw new IllegalArgumentException(
                                    "JSON nesting depth exceeds maximum allowed depth of " + maxDepth);
                        }
                        if (++nodes > maxNodes) {
                            throw new IllegalArgumentException(
                                    "JSON document exceeds maximum allowed node count of " + maxNodes);
                        }
                        reader.beginArray();
                    }
                    case END_ARRAY -> {
                        reader.endArray();
                        depth = Math.max(0, depth - 1);
                    }
                    case NAME -> reader.nextName();
                    case STRING, NUMBER -> {
                        if (++nodes > maxNodes) {
                            throw new IllegalArgumentException(
                                    "JSON document exceeds maximum allowed node count of " + maxNodes);
                        }
                        reader.nextString();
                    }
                    case BOOLEAN -> {
                        if (++nodes > maxNodes) {
                            throw new IllegalArgumentException(
                                    "JSON document exceeds maximum allowed node count of " + maxNodes);
                        }
                        reader.nextBoolean();
                    }
                    case NULL -> {
                        if (++nodes > maxNodes) {
                            throw new IllegalArgumentException(
                                    "JSON document exceeds maximum allowed node count of " + maxNodes);
                        }
                        reader.nextNull();
                    }
                    case END_DOCUMENT -> {
                        return;
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Malformed JSON request body: " + e.getMessage(), e);
        }
    }
}
