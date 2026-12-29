/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.sandbox;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class SandboxAuthConfigSeederTest {

    @Test
    public void stripsProductionSecretsHashesSessionsAndExternalSsoWhenSeedingSandbox() throws Exception {
        Path dir = Files.createTempDirectory("sandbox-seeder-test");
        try {
            String prodJson = "[\n"
                    + "  {\n"
                    + "    \"objClass\": \"org.sensorhub.impl.security.session.BasicSessionConfig\",\n"
                    + "    \"cookieName\": \"OSCAR_SESSION\",\n"
                    + "    \"webAuthnRpId\": \"hub.example.org\",\n"
                    + "    \"oidcEnabled\": true,\n"
                    + "    \"oidcIssuerUrl\": \"https://auth.hub.example.org/application/o/oscar-federation-sso/\",\n"
                    + "    \"oidcClientId\": \"oscar-federation-hub\",\n"
                    + "    \"oidcClientSecret\": \"test-oidc-secret\",\n"
                    + "    \"trustedTunnelSsoEnabled\": true,\n"
                    + "    \"trustedTunnelSharedSecret\": \"test-tunnel-secret\",\n"
                    + "    \"id\": \"5bb44b9e-e2d7-4a43-9a39-60abdf28e2f8\"\n"
                    + "  },\n"
                    + "  {\n"
                    + "    \"objClass\": \"org.sensorhub.impl.security.BasicSecurityRealmConfig\",\n"
                    + "    \"users\": [\n"
                    + "      {\"id\": \"admin\", \"password\": \"PBKDF2WithHmacSHA256:hash1\", \"roles\": [\"admin\"]},\n"
                    + "      {\"id\": \"operator1\", \"password\": \"PBKDF2WithHmacSHA256:hash2\", \"roles\": [\"operator\"]}\n"
                    + "    ],\n"
                    + "    \"roles\": [{\"id\": \"admin\"}, {\"id\": \"operator\"}],\n"
                    + "    \"id\": \"bd112969-8838-4f62-8d10-1edf1baa6669\"\n"
                    + "  }\n"
                    + "]\n";

            String sandboxJson = "[\n"
                    + "  {\n"
                    + "    \"objClass\": \"org.sensorhub.impl.security.session.BasicSessionConfig\",\n"
                    + "    \"cookieName\": \"OSCAR_SESSION\",\n"
                    + "    \"oidcClientSecret\": \"stale-secret\",\n"
                    + "    \"trustedTunnelSharedSecret\": \"stale-tunnel-secret\",\n"
                    + "    \"id\": \"5bb44b9e-e2d7-4a43-9a39-60abdf28e2f8\"\n"
                    + "  },\n"
                    + "  {\n"
                    + "    \"objClass\": \"org.sensorhub.impl.security.BasicSecurityRealmConfig\",\n"
                    + "    \"users\": [{\"id\": \"admin\", \"password\": \"PBKDF2WithHmacSHA256:sandbox-isolated\", \"roles\": [\"admin\"]}],\n"
                    + "    \"roles\": [{\"id\": \"admin\"}],\n"
                    + "    \"id\": \"bd112969-8838-4f62-8d10-1edf1baa6669\"\n"
                    + "  }\n"
                    + "]\n";

            Path prodFile = dir.resolve("prod-config.json");
            Path seedFile = dir.resolve("seed.json");
            Path sbDir = Files.createDirectories(dir.resolve("sandbox"));
            Path sbFile = sbDir.resolve("sandbox-config.json");
            Path sbModuleData = Files.createDirectories(sbDir.resolve(".moduledata"));
            Path sbIdentity = sbModuleData.resolve("oscar-identity.json");
            Files.writeString(prodFile, prodJson, StandardCharsets.UTF_8);
            Files.writeString(sbFile, sandboxJson, StandardCharsets.UTF_8);
            Files.writeString(sbIdentity, """
                    {
                      "sessions": [{"id": "live-prod-session-1", "username": "admin"}],
                      "federationTokens": [{"id": "ft-1", "tokenHash": "sha256:prod-fed-hash"}],
                      "enrollmentInvites": [{"id": "inv-1", "tokenHash": "sha256:prod-inv-hash"}],
                      "users": {"admin": {"passkeys": [{"credentialId": "pk-1"}]}}
                    }
                    """, StandardCharsets.UTF_8);

            assertTrue(SandboxAuthConfigSeeder.extractFromProdConfig(prodFile, seedFile));
            SandboxAuthConfigSeeder.applyToSandboxConfig(seedFile, sbFile);

            assertEquals(prodJson, Files.readString(prodFile, StandardCharsets.UTF_8));

            String seedText = Files.readString(seedFile, StandardCharsets.UTF_8);
            String sandboxText = Files.readString(sbFile, StandardCharsets.UTF_8);
            assertFalse("Seed must never contain oidcClientSecret", seedText.contains("test-oidc-secret"));
            assertFalse("Seed must never contain trustedTunnelSharedSecret", seedText.contains("test-tunnel-secret"));
            assertFalse("Seed must never contain prod password hashes", seedText.contains("PBKDF2WithHmacSHA256:hash1"));
            assertFalse("Sandbox must never contain oidcClientSecret", sandboxText.contains("test-oidc-secret"));
            assertFalse("Sandbox must never contain stale oidcClientSecret", sandboxText.contains("stale-secret"));
            assertFalse("Sandbox must never contain trustedTunnelSharedSecret", sandboxText.contains("test-tunnel-secret"));
            assertFalse("Sandbox must never contain prod password hashes", sandboxText.contains("PBKDF2WithHmacSHA256:hash1"));
            assertFalse("Sandbox must never contain prod operator hashes", sandboxText.contains("PBKDF2WithHmacSHA256:hash2"));

            JsonArray updated = JsonParser.parseString(sandboxText).getAsJsonArray();
            JsonObject session = updated.get(0).getAsJsonObject();
            assertEquals("hub.example.org", session.get("webAuthnRpId").getAsString());
            assertFalse("oidcEnabled must be forced false in sandbox", session.get("oidcEnabled").getAsBoolean());
            assertFalse("trustedTunnelSsoEnabled must be forced false in sandbox", session.get("trustedTunnelSsoEnabled").getAsBoolean());
            assertFalse(session.has("oidcClientSecret"));
            assertFalse(session.has("trustedTunnelSharedSecret"));

            JsonObject realm = updated.get(1).getAsJsonObject();
            assertEquals("Sandbox must retain its own isolated training accounts", 1, realm.getAsJsonArray("users").size());
            assertTrue(sandboxText.contains("PBKDF2WithHmacSHA256:sandbox-isolated"));
            assertEquals("Non-secret role definitions should still be synced", 2, realm.getAsJsonArray("roles").size());

            // Sibling identity store must have live sessions, federation tokens, invites, and passkeys stripped
            JsonObject sanitizedId = JsonParser.parseString(Files.readString(sbIdentity, StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals(0, sanitizedId.getAsJsonArray("sessions").size());
            assertEquals(0, sanitizedId.getAsJsonArray("federationTokens").size());
            assertEquals(0, sanitizedId.getAsJsonArray("enrollmentInvites").size());
            assertEquals(0, sanitizedId.getAsJsonObject("users").size());
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    public void configureAcademyRenamesBootstrapAdminAndEnablesTrustedTunnelSsoInAdminMode() throws Exception {
        Path dir = Files.createTempDirectory("sandbox-academy-seeder-test");
        try {
            String initialConfig = """
                    [
                      {
                        "objClass": "org.sensorhub.impl.security.session.BasicSessionConfig",
                        "cookieName": "OSCAR_SESSION",
                        "oidcEnabled": true,
                        "oidcClientSecret": "stale-oidc-secret",
                        "trustedTunnelSsoEnabled": false,
                        "id": "5bb44b9e-e2d7-4a43-9a39-60abdf28e2f8"
                      },
                      {
                        "objClass": "org.sensorhub.impl.security.BasicSecurityRealmConfig",
                        "users": [
                          {
                            "objClass": "org.sensorhub.impl.security.BasicSecurityRealmConfig$UserConfig",
                            "id": "admin",
                            "name": "Administrator",
                            "password": "PBKDF2WithHmacSHA256:ephemeral-bootstrap",
                            "roles": ["admin"]
                          },
                          {
                            "objClass": "org.sensorhub.impl.security.BasicSecurityRealmConfig$UserConfig",
                            "id": "operator1",
                            "name": "Operator",
                            "password": "PBKDF2WithHmacSHA256:op-hash",
                            "roles": ["operator"]
                          }
                        ],
                        "roles": [{"id": "admin"}, {"id": "operator"}, {"id": "viewer"}],
                        "id": "bd112969-8838-4f62-8d10-1edf1baa6669"
                      }
                    ]
                    """;

            Path cfgFile = dir.resolve("config.json");
            Path secretFile = dir.resolve("academy-secret.txt");
            String secret = "ephemeral-academy-secret-0123456789abcdef";
            Files.writeString(cfgFile, initialConfig, StandardCharsets.UTF_8);
            Files.writeString(secretFile, "  " + secret + "\n", StandardCharsets.UTF_8);

            // Invoke via CLI entry point with default role mode ("admin")
            SandboxAuthConfigSeeder.main(new String[]{
                    "configure-academy", cfgFile.toString(), secretFile.toString()
            });

            String updatedText = Files.readString(cfgFile, StandardCharsets.UTF_8);
            assertFalse(updatedText.contains("stale-oidc-secret"));
            JsonArray modules = JsonParser.parseString(updatedText).getAsJsonArray();

            JsonObject session = modules.get(0).getAsJsonObject();
            assertFalse(session.get("oidcEnabled").getAsBoolean());
            assertFalse(session.has("oidcClientSecret"));
            assertTrue(session.get("trustedTunnelSsoEnabled").getAsBoolean());
            assertEquals("X-Oscar-Academy-User", session.get("trustedTunnelUserHeader").getAsString());
            assertEquals("X-Oscar-Academy-Groups", session.get("trustedTunnelGroupsHeader").getAsString());
            assertEquals(secret, session.get("trustedTunnelSharedSecret").getAsString());
            assertTrue(session.get("trustedTunnelAutoProvisionViewer").getAsBoolean());
            assertEquals("oscar-academy-admin", session.get("oidcAdminGroup").getAsString());
            assertEquals("", session.get("oidcOperatorGroup").getAsString());
            assertEquals("admin", session.get("oidcDefaultRole").getAsString());

            JsonObject realm = modules.get(1).getAsJsonObject();
            JsonArray users = realm.getAsJsonArray("users");
            assertEquals(2, users.size());
            assertEquals("academy-system", users.get(0).getAsJsonObject().get("id").getAsString());
            assertEquals("PBKDF2WithHmacSHA256:ephemeral-bootstrap", users.get(0).getAsJsonObject().get("password").getAsString());
            assertEquals("operator1", users.get(1).getAsJsonObject().get("id").getAsString());
            // Roles must stay untouched
            assertEquals("admin", realm.getAsJsonArray("roles").get(0).getAsJsonObject().get("id").getAsString());

            // Atomic write must leave zero stray .tmp files
            try (Stream<Path> listing = Files.list(dir)) {
                List<String> tmpFiles = listing
                        .map(p -> p.getFileName().toString())
                        .filter(name -> name.endsWith(".tmp"))
                        .toList();
                assertTrue("Expected zero leftover .tmp files, found: " + tmpFiles, tmpFiles.isEmpty());
            }

            // Idempotent re-run must keep single academy-system account without duplicating
            SandboxAuthConfigSeeder.configureAcademySession(cfgFile, secretFile, "admin");
            JsonArray rerunModules = JsonParser.parseString(Files.readString(cfgFile, StandardCharsets.UTF_8)).getAsJsonArray();
            assertEquals(2, rerunModules.get(1).getAsJsonObject().getAsJsonArray("users").size());
            assertEquals("academy-system",
                    rerunModules.get(1).getAsJsonObject().getAsJsonArray("users").get(0).getAsJsonObject().get("id").getAsString());

            // Existing extract/apply path must still strip secrets and force trustedTunnelSsoEnabled=false
            Path seedOut = dir.resolve("seed-from-academy.json");
            Path builtinSb = dir.resolve("builtin-sandbox-config.json");
            Files.writeString(builtinSb, initialConfig, StandardCharsets.UTF_8);
            assertTrue(SandboxAuthConfigSeeder.extractFromProdConfig(cfgFile, seedOut));
            SandboxAuthConfigSeeder.applyToSandboxConfig(seedOut, builtinSb);
            String builtinText = Files.readString(builtinSb, StandardCharsets.UTF_8);
            assertFalse("Built-in extract/apply must never carry shared secret", builtinText.contains(secret));
            JsonObject builtinSession = JsonParser.parseString(builtinText).getAsJsonArray().get(0).getAsJsonObject();
            assertFalse("Built-in apply must still force trustedTunnelSsoEnabled=false",
                    builtinSession.get("trustedTunnelSsoEnabled").getAsBoolean());
            assertFalse(builtinSession.has("trustedTunnelSharedSecret"));
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    public void configureAcademyMirrorGroupsPreservesStandardAndCustomGroupMappings() throws Exception {
        Path dir = Files.createTempDirectory("sandbox-academy-mirror-test");
        try {
            Path secretFile = dir.resolve("secret.txt");
            Files.writeString(secretFile, "mirror-groups-secret-0123456789abcdef", StandardCharsets.UTF_8);

            // 1. Default config (without explicit oidc*Group keys) gets standard oscar-admins/oscar-operators/viewer
            Path defaultCfg = dir.resolve("default-config.json");
            Files.writeString(defaultCfg, """
                    [
                      {
                        "objClass": "org.sensorhub.impl.security.session.BasicSessionConfig",
                        "cookieName": "OSCAR_SESSION"
                      },
                      {
                        "objClass": "org.sensorhub.impl.security.BasicSecurityRealmConfig",
                        "users": [{"id": "admin", "password": "hash", "roles": ["admin"]}],
                        "roles": [{"id": "admin"}, {"id": "operator"}, {"id": "viewer"}]
                      }
                    ]
                    """, StandardCharsets.UTF_8);

            SandboxAuthConfigSeeder.configureAcademySession(defaultCfg, secretFile, "mirror-groups");
            JsonObject defSession = JsonParser.parseString(Files.readString(defaultCfg, StandardCharsets.UTF_8))
                    .getAsJsonArray().get(0).getAsJsonObject();
            assertTrue(defSession.get("trustedTunnelSsoEnabled").getAsBoolean());
            assertEquals("oscar-admins", defSession.get("oidcAdminGroup").getAsString());
            assertEquals("oscar-operators", defSession.get("oidcOperatorGroup").getAsString());
            assertEquals("viewer", defSession.get("oidcDefaultRole").getAsString());

            // 2. Switching from admin mode back to mirror-groups resets oscar-academy-admin -> oscar-admins and defaultRole -> viewer
            SandboxAuthConfigSeeder.configureAcademySession(defaultCfg, secretFile, "admin");
            JsonObject adminSwitched = JsonParser.parseString(Files.readString(defaultCfg, StandardCharsets.UTF_8))
                    .getAsJsonArray().get(0).getAsJsonObject();
            assertEquals("oscar-academy-admin", adminSwitched.get("oidcAdminGroup").getAsString());
            assertEquals("admin", adminSwitched.get("oidcDefaultRole").getAsString());
            SandboxAuthConfigSeeder.configureAcademySession(defaultCfg, secretFile, "mirror-groups");
            JsonObject restoredMirror = JsonParser.parseString(Files.readString(defaultCfg, StandardCharsets.UTF_8))
                    .getAsJsonArray().get(0).getAsJsonObject();
            assertEquals("oscar-admins", restoredMirror.get("oidcAdminGroup").getAsString());
            assertEquals("oscar-operators", restoredMirror.get("oidcOperatorGroup").getAsString());
            assertEquals("viewer", restoredMirror.get("oidcDefaultRole").getAsString());

            // 3. Existing custom org group mappings are preserved in mirror-groups mode
            Path customCfg = dir.resolve("custom-config.json");
            Files.writeString(customCfg, """
                    [
                      {
                        "objClass": "org.sensorhub.impl.security.session.BasicSessionConfig",
                        "oidcAdminGroup": "corp-oscar-admins",
                        "oidcOperatorGroup": "corp-oscar-ops",
                        "oidcDefaultRole": "operator"
                      }
                    ]
                    """, StandardCharsets.UTF_8);
            SandboxAuthConfigSeeder.configureAcademySession(customCfg, secretFile, "mirror-groups");
            JsonObject customSession = JsonParser.parseString(Files.readString(customCfg, StandardCharsets.UTF_8))
                    .getAsJsonArray().get(0).getAsJsonObject();
            assertEquals("corp-oscar-admins", customSession.get("oidcAdminGroup").getAsString());
            assertEquals("corp-oscar-ops", customSession.get("oidcOperatorGroup").getAsString());
            assertEquals("operator", customSession.get("oidcDefaultRole").getAsString());
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    public void configureAcademySupportsExplicitOperatorAndViewerTraineeRoles() throws Exception {
        Path dir = Files.createTempDirectory("sandbox-academy-roles-test");
        try {
            Path secretFile = dir.resolve("secret.txt");
            Files.writeString(secretFile, "explicit-role-secret-0123456789abcdef", StandardCharsets.UTF_8);

            Path cfgFile = dir.resolve("config.json");
            Files.writeString(cfgFile, """
                    [
                      {
                        "objClass": "org.sensorhub.impl.security.session.BasicSessionConfig",
                        "cookieName": "OSCAR_SESSION"
                      },
                      {
                        "objClass": "org.sensorhub.impl.security.BasicSecurityRealmConfig",
                        "users": [{"id": "admin", "password": "hash", "roles": ["admin"]}],
                        "roles": [{"id": "admin"}, {"id": "operator"}, {"id": "viewer"}]
                      }
                    ]
                    """, StandardCharsets.UTF_8);

            SandboxAuthConfigSeeder.configureAcademySession(cfgFile, secretFile, "operator");
            JsonObject opSession = JsonParser.parseString(Files.readString(cfgFile, StandardCharsets.UTF_8))
                    .getAsJsonArray().get(0).getAsJsonObject();
            assertTrue(opSession.get("trustedTunnelSsoEnabled").getAsBoolean());
            assertEquals("oscar-academy-admin", opSession.get("oidcAdminGroup").getAsString());
            assertEquals("", opSession.get("oidcOperatorGroup").getAsString());
            assertEquals("operator", opSession.get("oidcDefaultRole").getAsString());

            SandboxAuthConfigSeeder.configureAcademySession(cfgFile, secretFile, "viewer");
            JsonObject viewerSession = JsonParser.parseString(Files.readString(cfgFile, StandardCharsets.UTF_8))
                    .getAsJsonArray().get(0).getAsJsonObject();
            assertTrue(viewerSession.get("trustedTunnelSsoEnabled").getAsBoolean());
            assertEquals("oscar-academy-admin", viewerSession.get("oidcAdminGroup").getAsString());
            assertEquals("", viewerSession.get("oidcOperatorGroup").getAsString());
            assertEquals("viewer", viewerSession.get("oidcDefaultRole").getAsString());
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    public void configureAcademyFailsClosedOnMissingBlankShortSecretOrInvalidArguments() throws Exception {
        Path dir = Files.createTempDirectory("sandbox-academy-failclosed-test");
        try {
            String originalJson = """
                    [
                      {
                        "objClass": "org.sensorhub.impl.security.session.BasicSessionConfig",
                        "trustedTunnelSsoEnabled": false
                      },
                      {
                        "objClass": "org.sensorhub.impl.security.BasicSecurityRealmConfig",
                        "users": [{"id": "admin", "password": "hash", "roles": ["admin"]}]
                      }
                    ]
                    """;
            Path cfgFile = dir.resolve("config.json");
            Files.writeString(cfgFile, originalJson, StandardCharsets.UTF_8);

            // Missing secret file
            Path missingSecret = dir.resolve("does-not-exist.txt");
            assertThrows(IllegalArgumentException.class,
                    () -> SandboxAuthConfigSeeder.configureAcademySession(cfgFile, missingSecret, "admin"));
            assertEquals(originalJson, Files.readString(cfgFile, StandardCharsets.UTF_8));

            // Blank secret file
            Path blankSecret = dir.resolve("blank.txt");
            Files.writeString(blankSecret, "   \n\t  ", StandardCharsets.UTF_8);
            assertThrows(IllegalArgumentException.class,
                    () -> SandboxAuthConfigSeeder.configureAcademySession(cfgFile, blankSecret, "admin"));
            assertEquals(originalJson, Files.readString(cfgFile, StandardCharsets.UTF_8));

            // Short (< 16 chars) secret file
            Path shortSecret = dir.resolve("short.txt");
            Files.writeString(shortSecret, "only-15-chars!!", StandardCharsets.UTF_8);
            assertThrows(IllegalArgumentException.class,
                    () -> SandboxAuthConfigSeeder.configureAcademySession(cfgFile, shortSecret, "admin"));
            assertEquals(originalJson, Files.readString(cfgFile, StandardCharsets.UTF_8));

            // Embedded control character in secret
            Path ctrlSecret = dir.resolve("ctrl.txt");
            Files.writeString(ctrlSecret, "valid-prefix-1234\nsecond-line", StandardCharsets.UTF_8);
            assertThrows(IllegalArgumentException.class,
                    () -> SandboxAuthConfigSeeder.configureAcademySession(cfgFile, ctrlSecret, "admin"));
            assertEquals(originalJson, Files.readString(cfgFile, StandardCharsets.UTF_8));

            // Invalid role mode
            Path validSecret = dir.resolve("valid.txt");
            Files.writeString(validSecret, "valid-academy-secret-0123456789", StandardCharsets.UTF_8);
            assertThrows(IllegalArgumentException.class,
                    () -> SandboxAuthConfigSeeder.configureAcademySession(cfgFile, validSecret, "superadmin"));
            assertEquals(originalJson, Files.readString(cfgFile, StandardCharsets.UTF_8));

            // Missing BasicSessionConfig module fails closed
            Path noSessionCfg = dir.resolve("no-session-config.json");
            String noSessionJson = "[{\"objClass\": \"org.sensorhub.impl.security.BasicSecurityRealmConfig\", \"users\": [{\"id\": \"admin\"}]}]";
            Files.writeString(noSessionCfg, noSessionJson, StandardCharsets.UTF_8);
            assertThrows(IllegalStateException.class,
                    () -> SandboxAuthConfigSeeder.configureAcademySession(noSessionCfg, validSecret, "admin"));
            assertEquals(noSessionJson, Files.readString(noSessionCfg, StandardCharsets.UTF_8));
        } finally {
            deleteRecursively(dir);
        }
    }

    private static void deleteRecursively(Path dir) throws Exception {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted((a, b) -> b.compareTo(a))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                        }
                    });
        }
    }
}
