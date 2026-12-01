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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
            Files.walk(dir)
                    .sorted((a, b) -> b.compareTo(a))
                    .forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                    });
        }
    }
}
