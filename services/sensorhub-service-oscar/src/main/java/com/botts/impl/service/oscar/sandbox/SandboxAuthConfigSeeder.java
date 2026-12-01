/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.sandbox;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * One-way read-only authentication configuration seeder for {@code oscar-sandbox}.
 *
 * <p>Extracts {@code BasicSecurityRealmConfig} (local accounts and role definitions)
 * and {@code BasicSessionConfig} (WebAuthn {@code rpId}, OIDC SSO, and Verified Tunnel
 * Header SSO) from the operational {@code config.json} into an ephemeral seed file and
 * applies them to the disposable sandbox {@code config.json} at startup — never writing
 * to production state.
 */
public final class SandboxAuthConfigSeeder {

    private static final String REALM_CLASS = "org.sensorhub.impl.security.BasicSecurityRealmConfig";
    private static final String SESSION_CLASS = "org.sensorhub.impl.security.session.BasicSessionConfig";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /**
     * Non-secret session and UI fields safe to mirror from production into the
     * isolated Training Sandbox. Secret credentials ({@code oidcClientSecret},
     * {@code trustedTunnelSharedSecret}) and active SSO toggles ({@code oidcEnabled},
     * {@code trustedTunnelSsoEnabled}) are deliberately excluded so production SSO
     * credentials can never leak into ephemeral sandbox files.
     */
    private static final String[] COPIED_SESSION_FIELDS = {
            "allowKeepSignedIn",
            "persistentCookieMaxAgeSeconds",
            "idleTimeoutSeconds",
            "absoluteTimeoutSeconds",
            "sameSite",
            "webAuthnRpId",
            "webAuthnRpName",
            "oidcProviderName",
            "oidcIssuerUrl",
            "oidcClientId",
            "oidcRedirectUri",
            "oidcScopes",
            "oidcAdminGroup",
            "oidcOperatorGroup",
            "oidcDefaultRole",
            "oidcTrustedCaCertificatePath",
            "externalIdentityConsoleUrl",
            "trustedTunnelUserHeader",
            "trustedTunnelGroupsHeader",
            "trustedTunnelAutoProvisionViewer"
    };

    private SandboxAuthConfigSeeder() {
    }

    public static boolean extractFromProdConfig(Path prodConfigPath, Path seedOutPath) throws IOException {
        if (prodConfigPath == null || !Files.isRegularFile(prodConfigPath)) {
            return false;
        }
        JsonElement parsed = JsonParser.parseString(Files.readString(prodConfigPath, StandardCharsets.UTF_8));
        if (parsed == null || !parsed.isJsonArray()) {
            return false;
        }
        JsonArray modules = parsed.getAsJsonArray();
        JsonObject seed = new JsonObject();
        for (JsonElement el : modules) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            String cls = optString(obj, "objClass");
            if (REALM_CLASS.equals(cls)) {
                // Only copy non-secret role definitions; NEVER copy production user password hashes
                if (obj.has("roles") && obj.get("roles").isJsonArray()
                        && obj.getAsJsonArray("roles").size() > 0) {
                    JsonObject realmRolesOnly = new JsonObject();
                    realmRolesOnly.add("roles", obj.get("roles").deepCopy());
                    seed.add("realm", realmRolesOnly);
                }
            } else if (SESSION_CLASS.equals(cls)) {
                JsonObject sessionSubset = new JsonObject();
                for (String key : COPIED_SESSION_FIELDS) {
                    if (obj.has(key) && !obj.get(key).isJsonNull()) {
                        sessionSubset.add(key, obj.get(key).deepCopy());
                    }
                }
                sessionSubset.addProperty("oidcEnabled", false);
                sessionSubset.addProperty("trustedTunnelSsoEnabled", false);
                seed.add("session", sessionSubset);
            }
        }
        if (seed.size() == 0) {
            return false;
        }
        if (seedOutPath.getParent() != null) {
            Files.createDirectories(seedOutPath.getParent());
        }
        Files.writeString(seedOutPath, GSON.toJson(seed), StandardCharsets.UTF_8);
        return true;
    }

    public static void applyToSandboxConfig(Path seedPath, Path sandboxConfigPath) throws IOException {
        if (seedPath == null || !Files.isRegularFile(seedPath)
                || sandboxConfigPath == null || !Files.isRegularFile(sandboxConfigPath)) {
            return;
        }
        JsonElement seedEl = JsonParser.parseString(Files.readString(seedPath, StandardCharsets.UTF_8));
        JsonElement cfgEl = JsonParser.parseString(Files.readString(sandboxConfigPath, StandardCharsets.UTF_8));
        if (seedEl == null || !seedEl.isJsonObject() || cfgEl == null || !cfgEl.isJsonArray()) {
            return;
        }
        JsonObject seed = seedEl.getAsJsonObject();
        JsonArray modules = cfgEl.getAsJsonArray();

        for (int i = 0; i < modules.size(); i++) {
            JsonElement el = modules.get(i);
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String cls = optString(mod, "objClass");
            if (REALM_CLASS.equals(cls) && seed.has("realm") && seed.get("realm").isJsonObject()) {
                JsonObject seededRealm = seed.getAsJsonObject("realm");
                // Deliberately ignore any "users" array to prevent production password hashes
                // from entering the disposable sandbox; preserve sandbox's isolated training accounts.
                if (seededRealm.has("roles") && seededRealm.get("roles").isJsonArray()
                        && seededRealm.getAsJsonArray("roles").size() > 0) {
                    mod.add("roles", seededRealm.get("roles").deepCopy());
                }
            } else if (SESSION_CLASS.equals(cls)) {
                if (seed.has("session") && seed.get("session").isJsonObject()) {
                    JsonObject seededSession = seed.getAsJsonObject("session");
                    for (String key : COPIED_SESSION_FIELDS) {
                        if (seededSession.has(key)) {
                            mod.add(key, seededSession.get(key).deepCopy());
                        }
                    }
                }
                // Always disable external SSO and strip shared secrets inside the sandbox
                mod.addProperty("oidcEnabled", false);
                mod.addProperty("trustedTunnelSsoEnabled", false);
                mod.remove("oidcClientSecret");
                mod.remove("trustedTunnelSharedSecret");
            }
        }
        Files.writeString(sandboxConfigPath, GSON.toJson(modules), StandardCharsets.UTF_8);

        Path parent = sandboxConfigPath.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Path siblingIdentityStore = parent.resolve(".moduledata").resolve("oscar-identity.json");
            if (Files.isRegularFile(siblingIdentityStore)) {
                sanitizeIdentityStore(siblingIdentityStore);
            }
        }
    }

    /**
     * Strips live production sessions, federation token hashes, enrollment invites,
     * and user passkeys/profiles from a copied {@code oscar-identity.json} store so
     * production session material can never be reused inside the Training Sandbox.
     */
    public static boolean sanitizeIdentityStore(Path identityStorePath) throws IOException {
        if (identityStorePath == null || !Files.isRegularFile(identityStorePath)) {
            return false;
        }
        JsonElement parsed = JsonParser.parseString(Files.readString(identityStorePath, StandardCharsets.UTF_8));
        if (parsed == null || !parsed.isJsonObject()) {
            return false;
        }
        JsonObject store = parsed.getAsJsonObject();
        store.add("sessions", new JsonArray());
        store.add("federationTokens", new JsonArray());
        store.add("enrollmentInvites", new JsonArray());
        store.add("users", new JsonObject());
        Files.writeString(identityStorePath, GSON.toJson(store), StandardCharsets.UTF_8);
        return true;
    }

    private static boolean containsUnconsumedBootstrapPlaceholder(JsonObject realm) {
        if (!realm.has("users") || !realm.get("users").isJsonArray()) {
            return true;
        }
        for (JsonElement u : realm.getAsJsonArray("users")) {
            if (u.isJsonObject()) {
                String pw = optString(u.getAsJsonObject(), "password");
                if ("__INITIAL_ADMIN_PASSWORD__".equals(pw)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String optString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return "";
        }
        return obj.get(key).getAsString();
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            System.err.println("Usage: SandboxAuthConfigSeeder <extract|apply> <inputJson> <outputJson>");
            System.exit(2);
        }
        String mode = args[0];
        Path in = Paths.get(args[1]);
        Path out = Paths.get(args[2]);
        if ("extract".equalsIgnoreCase(mode)) {
            extractFromProdConfig(in, out);
        } else if ("apply".equalsIgnoreCase(mode)) {
            applyToSandboxConfig(in, out);
        } else {
            System.err.println("Unsupported mode: " + mode);
            System.exit(2);
        }
    }
}
