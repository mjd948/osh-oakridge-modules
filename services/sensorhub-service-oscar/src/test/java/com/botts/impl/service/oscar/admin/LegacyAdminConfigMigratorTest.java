/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class LegacyAdminConfigMigratorTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void stripsLegacyAdminUIConfigPreservesDeploymentNameAndIsIdempotent() throws Exception {
        Path cfg = tempFolder.newFile("config.json").toPath();
        String pre45Config = """
                [
                  {
                    "objClass": "org.sensorhub.impl.service.HttpServerConfig",
                    "id": "http-1",
                    "name": "HTTP Server",
                    "moduleClass": "org.sensorhub.impl.service.HttpServer",
                    "autoStart": true
                  },
                  {
                    "objClass": "org.sensorhub.ui.AdminUIConfig",
                    "id": "admin-ui-legacy",
                    "name": "Admin UI",
                    "moduleClass": "org.sensorhub.ui.AdminUIModule",
                    "deploymentName": "OSCAR 4.4.9",
                    "autoStart": true
                  },
                  {
                    "objClass": "com.botts.impl.service.oscar.OSCARServiceConfig",
                    "id": "oscar-1",
                    "name": "OSCAR Service Module",
                    "moduleClass": "com.botts.impl.service.oscar.OSCARServiceModule",
                    "nodeId": "SITE-A",
                    "nodeName": "Oak Ridge Test Site",
                    "autoStart": true
                  }
                ]
                """;
        Files.writeString(cfg, pre45Config, StandardCharsets.UTF_8);

        LegacyAdminConfigMigrator.MigrationResult first =
                LegacyAdminConfigMigrator.migrateIfNeeded(cfg, Clock.systemUTC());
        assertTrue(first.modified());
        assertEquals(1, first.removedEntries());
        assertTrue(first.migratedDeploymentName());
        assertNotNull(first.backupPath());
        assertTrue(Files.isRegularFile(first.backupPath()));

        JsonArray migrated = JsonParser.parseString(Files.readString(cfg, StandardCharsets.UTF_8)).getAsJsonArray();
        assertEquals(2, migrated.size());
        for (int i = 0; i < migrated.size(); i++) {
            JsonObject obj = migrated.get(i).getAsJsonObject();
            assertFalse(obj.get("objClass").getAsString().contains("AdminUIConfig"));
            if (obj.get("objClass").getAsString().contains("OSCARServiceConfig")) {
                assertEquals("OSCAR 4.4.9", obj.get("deploymentName").getAsString());
            }
        }

        // Second pass must be a clean no-op with zero extra backup files
        LegacyAdminConfigMigrator.MigrationResult second =
                LegacyAdminConfigMigrator.migrateIfNeeded(cfg, Clock.systemUTC());
        assertFalse(second.modified());
        assertEquals(0, second.removedEntries());
    }

    @Test
    public void doesNotOverwriteExistingOscarDeploymentName() throws Exception {
        Path cfg = tempFolder.newFile("config-existing.json").toPath();
        String json = """
                [
                  {
                    "objClass": "org.sensorhub.ui.AdminUIConfig",
                    "id": "legacy",
                    "moduleClass": "org.sensorhub.ui.AdminUIModule",
                    "deploymentName": "OSCAR 4.4.0"
                  },
                  {
                    "objClass": "com.botts.impl.service.oscar.OSCARServiceConfig",
                    "id": "oscar-1",
                    "moduleClass": "com.botts.impl.service.oscar.OSCARServiceModule",
                    "deploymentName": "OSCAR 4.5.0"
                  }
                ]
                """;
        Files.writeString(cfg, json, StandardCharsets.UTF_8);

        LegacyAdminConfigMigrator.MigrationResult res =
                LegacyAdminConfigMigrator.migrateIfNeeded(cfg, Clock.systemUTC());
        assertTrue(res.modified());
        assertFalse(res.migratedDeploymentName());
        JsonArray arr = JsonParser.parseString(Files.readString(cfg, StandardCharsets.UTF_8)).getAsJsonArray();
        assertEquals(1, arr.size());
        assertEquals("OSCAR 4.5.0", arr.get(0).getAsJsonObject().get("deploymentName").getAsString());
    }
}
