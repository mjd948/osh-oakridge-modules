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
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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

    public static final String ACADEMY_SYSTEM_USER_ID = "academy-system";
    public static final String ACADEMY_USER_HEADER = "X-Oscar-Academy-User";
    public static final String ACADEMY_GROUPS_HEADER = "X-Oscar-Academy-Groups";
    public static final String ACADEMY_ADMIN_GROUP = "oscar-academy-admin";
    public static final String ACADEMY_ROLE_MODE_ADMIN = "admin";
    public static final String ACADEMY_ROLE_MODE_OPERATOR = "operator";
    public static final String ACADEMY_ROLE_MODE_VIEWER = "viewer";
    public static final String ACADEMY_ROLE_MODE_MIRROR_GROUPS = "mirror-groups";
    public static final int MIN_SHARED_SECRET_LENGTH = 16;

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

    /**
     * Configures a disposable OSCAR Academy session's {@code config.json} for verified
     * proxy header SSO while avoiding local-account collision on {@code "admin"}.
     *
     * <p>This subcommand never weakens {@code OscarIdentityStore}'s local-account SSO
     * collision protection; instead, it renames the disposable container's local
     * bootstrap {@code "admin"} account to {@value #ACADEMY_SYSTEM_USER_ID}, injects the
     * per-session ephemeral shared secret read from {@code secretFilePath}, configures
     * {@code BasicSessionConfig} trusted tunnel SSO headers, and writes {@code config.json}
     * atomically.</p>
     */
    public static void configureAcademySession(Path configJsonPath, Path secretFilePath) throws IOException {
        configureAcademySession(configJsonPath, secretFilePath, ACADEMY_ROLE_MODE_ADMIN);
    }

    public static void configureAcademySession(
            Path configJsonPath,
            Path secretFilePath,
            String rawRoleMode
    ) throws IOException {
        if (configJsonPath == null || !Files.isRegularFile(configJsonPath)) {
            throw new IllegalArgumentException("Academy config.json file not found: " + configJsonPath);
        }
        String secret = readAndValidateAcademySecret(secretFilePath);
        String roleMode = normalizeAcademyRoleMode(rawRoleMode);

        JsonElement cfgEl = JsonParser.parseString(Files.readString(configJsonPath, StandardCharsets.UTF_8));
        if (cfgEl == null || !cfgEl.isJsonArray()) {
            throw new IllegalArgumentException("OSCAR config.json must be a JSON array: " + configJsonPath);
        }
        JsonArray modules = cfgEl.getAsJsonArray();
        boolean foundSession = false;

        for (JsonElement el : modules) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String cls = optString(mod, "objClass");
            if (REALM_CLASS.equals(cls)) {
                renameBootstrapAdminUser(mod);
            } else if (SESSION_CLASS.equals(cls)) {
                foundSession = true;
                mod.addProperty("oidcEnabled", false);
                mod.remove("oidcClientSecret");
                mod.addProperty("trustedTunnelSsoEnabled", true);
                mod.addProperty("trustedTunnelUserHeader", ACADEMY_USER_HEADER);
                mod.addProperty("trustedTunnelGroupsHeader", ACADEMY_GROUPS_HEADER);
                mod.addProperty("trustedTunnelSharedSecret", secret);
                mod.addProperty("trustedTunnelAutoProvisionViewer", true);
                if (ACADEMY_ROLE_MODE_ADMIN.equals(roleMode)
                        || ACADEMY_ROLE_MODE_OPERATOR.equals(roleMode)
                        || ACADEMY_ROLE_MODE_VIEWER.equals(roleMode)) {
                    mod.addProperty("oidcAdminGroup", ACADEMY_ADMIN_GROUP);
                    mod.addProperty("oidcOperatorGroup", "");
                    mod.addProperty("oidcDefaultRole", roleMode);
                } else {
                    String currentAdminGroup = optString(mod, "oidcAdminGroup").trim();
                    if (currentAdminGroup.isEmpty() || ACADEMY_ADMIN_GROUP.equals(currentAdminGroup)) {
                        mod.addProperty("oidcAdminGroup", "oscar-admins");
                    }
                    if (optString(mod, "oidcOperatorGroup").isBlank()) {
                        mod.addProperty("oidcOperatorGroup", "oscar-operators");
                    }
                    String currentDefaultRole = optString(mod, "oidcDefaultRole").trim();
                    if (currentDefaultRole.isEmpty() || "admin".equalsIgnoreCase(currentDefaultRole)) {
                        mod.addProperty("oidcDefaultRole", "viewer");
                    }
                }
            }
        }

        if (!foundSession) {
            throw new IllegalStateException("BasicSessionConfig module not found in " + configJsonPath);
        }

        writeAtomically(configJsonPath, GSON.toJson(modules));
    }

    private static String readAndValidateAcademySecret(Path secretFilePath) throws IOException {
        if (secretFilePath == null || !Files.isRegularFile(secretFilePath)) {
            throw new IllegalArgumentException("Academy shared secret file is missing: " + secretFilePath);
        }
        String raw = Files.readString(secretFilePath, StandardCharsets.UTF_8);
        String secret = raw == null ? "" : raw.trim();
        if (secret.length() < MIN_SHARED_SECRET_LENGTH) {
            throw new IllegalArgumentException(
                    "Academy shared secret must be at least " + MIN_SHARED_SECRET_LENGTH + " characters");
        }
        for (int i = 0; i < secret.length(); i++) {
            char ch = secret.charAt(i);
            if (ch < 0x20 || ch == 0x7F) {
                throw new IllegalArgumentException("Academy shared secret must not contain control characters");
            }
        }
        return secret;
    }

    private static String normalizeAcademyRoleMode(String rawRoleMode) {
        if (rawRoleMode == null || rawRoleMode.isBlank()) {
            return ACADEMY_ROLE_MODE_ADMIN;
        }
        String norm = rawRoleMode.trim().toLowerCase(Locale.ROOT);
        if (ACADEMY_ROLE_MODE_ADMIN.equals(norm)
                || ACADEMY_ROLE_MODE_OPERATOR.equals(norm)
                || ACADEMY_ROLE_MODE_VIEWER.equals(norm)
                || ACADEMY_ROLE_MODE_MIRROR_GROUPS.equals(norm)) {
            return norm;
        }
        throw new IllegalArgumentException(
                "Unsupported Academy role mode: '" + rawRoleMode
                        + "' (expected '" + ACADEMY_ROLE_MODE_ADMIN + "', '"
                        + ACADEMY_ROLE_MODE_OPERATOR + "', '"
                        + ACADEMY_ROLE_MODE_VIEWER + "', or '"
                        + ACADEMY_ROLE_MODE_MIRROR_GROUPS + "')");
    }

    private static void renameBootstrapAdminUser(JsonObject realm) {
        if (realm == null || !realm.has("users") || !realm.get("users").isJsonArray()) {
            return;
        }
        JsonArray users = realm.getAsJsonArray("users");
        boolean hasAcademySystem = false;
        for (JsonElement el : users) {
            if (el.isJsonObject() && ACADEMY_SYSTEM_USER_ID.equalsIgnoreCase(optString(el.getAsJsonObject(), "id").trim())) {
                hasAcademySystem = true;
                break;
            }
        }
        List<Integer> duplicateAdminIndices = new ArrayList<>();
        for (int i = 0; i < users.size(); i++) {
            JsonElement el = users.get(i);
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject user = el.getAsJsonObject();
            String id = optString(user, "id").trim();
            if ("admin".equalsIgnoreCase(id)) {
                if (hasAcademySystem) {
                    duplicateAdminIndices.add(i);
                } else {
                    user.addProperty("id", ACADEMY_SYSTEM_USER_ID);
                    hasAcademySystem = true;
                }
            }
        }
        for (int i = duplicateAdminIndices.size() - 1; i >= 0; i--) {
            users.remove(duplicateAdminIndices.get(i).intValue());
        }
    }

    private static void writeAtomically(Path target, String content) throws IOException {
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = Files.createTempFile(parent, normalized.getFileName().toString() + ".", ".tmp");
        boolean moved = false;
        try {
            try {
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException | IOException ignored) {
                // Non-POSIX filesystem
            }
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, normalized, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, normalized, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
        }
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
        if (args.length < 3 || args.length > 4) {
            printUsageAndExit();
        }
        String mode = args[0];
        if ("extract".equalsIgnoreCase(mode)) {
            if (args.length != 3) {
                printUsageAndExit();
            }
            extractFromProdConfig(Paths.get(args[1]), Paths.get(args[2]));
        } else if ("apply".equalsIgnoreCase(mode)) {
            if (args.length != 3) {
                printUsageAndExit();
            }
            applyToSandboxConfig(Paths.get(args[1]), Paths.get(args[2]));
        } else if ("configure-academy".equalsIgnoreCase(mode)) {
            String roleMode = args.length == 4 ? args[3] : ACADEMY_ROLE_MODE_ADMIN;
            configureAcademySession(Paths.get(args[1]), Paths.get(args[2]), roleMode);
        } else {
            System.err.println("Unsupported mode: " + mode);
            printUsageAndExit();
        }
    }

    private static void printUsageAndExit() {
        System.err.println("Usage:");
        System.err.println("  SandboxAuthConfigSeeder <extract|apply> <inputJson> <outputJson>");
        System.err.println("  SandboxAuthConfigSeeder configure-academy <configJsonPath> <secretFilePath> [admin|operator|viewer|mirror-groups]");
        System.exit(2);
    }
}
