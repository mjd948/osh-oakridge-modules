/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.botts.impl.service.bucket.util.InvalidRequestException;
import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.admin.siteref.SiteReferenceCli;
import com.botts.impl.service.oscar.admin.siteref.SiteReferenceCollector;
import com.botts.impl.service.oscar.diagnostics.SupportBundleRedactor;
import com.botts.impl.service.oscar.retention.StoragePressureRetentionConfig;
import com.botts.impl.service.oscar.spreadsheet.SpreadsheetHandler;
import com.botts.impl.service.oscar.spreadsheet.SpreadsheetParser;
import com.botts.impl.service.oscar.uff.CargoUffManager;
import com.botts.impl.service.oscar.webid.WebIdResourceHandler;
import com.botts.impl.system.lane.config.CustomCameraConfig;
import com.botts.impl.system.lane.config.LaneConfig;
import com.botts.impl.system.lane.config.LaneOptionsConfig;
import com.botts.impl.system.lane.config.RapiscanRPMConfig;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.impl.service.HttpServerConfig;
import org.sensorhub.impl.utils.rad.webid.WebIdClient;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Contract tests covering configuration deserialization allowlists, host-managed
 * infrastructure field locking, host-bound secret preservation, retention policy
 * validation, redaction completeness, and bounded upload/channel limits.
 */
public class AdminHardeningContractTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void configCodecEnforcesPackageAllowlistAssignabilityAndProtectedClassDenies() {
        // Non-allowlisted JDK class is rejected before static initialization
        JsonObject badJdk = new JsonObject();
        badJdk.addProperty("objClass", "javax.script.ScriptEngineManager");
        try {
            AdminConfigJsonCodec.fromModuleConfigJson(badJdk, LaneConfig.class);
            fail("Expected IllegalArgumentException for non-allowlisted objClass");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("Unsupported"));
        }

        // Protected security realm config cannot be deserialized via generic admin codec
        JsonObject badRealm = new JsonObject();
        badRealm.addProperty("objClass", "org.sensorhub.impl.security.BasicSecurityRealmConfig");
        try {
            AdminConfigJsonCodec.fromModuleConfigJson(badRealm, null);
            fail("Expected IllegalArgumentException for BasicSecurityRealmConfig");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("cannot be instantiated"));
        }

        // Incompatible assignable type inside nested polymorphic slot is rejected
        JsonObject wrongSubtype = new JsonObject();
        wrongSubtype.addProperty("objClass", LaneConfig.class.getName());
        wrongSubtype.addProperty("name", "Lane1");
        JsonObject opts = new JsonObject();
        JsonObject badRpm = new JsonObject();
        badRpm.addProperty("objClass", OSCARServiceConfig.class.getName());
        opts.add("rpmConfig", badRpm);
        wrongSubtype.add("laneOptionsConfig", opts);
        try {
            AdminConfigJsonCodec.fromJsonObject(wrongSubtype, LaneConfig.class);
            fail("Expected IllegalArgumentException for incompatible nested objClass");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("not assignable"));
        }
    }

    @Test
    public void adminModuleServiceLocksInfrastructureFieldsAndRejectsVariableExpansion() {
        HttpServerConfig existing = new HttpServerConfig();
        existing.id = "http-1";
        existing.name = "HTTP Server";
        existing.staticDocsRootDir = "web";
        existing.httpPort = 8282;

        JsonObject existingRaw = AdminConfigJsonCodec.toJsonObject(existing);

        // Benign change (name) with unchanged locked fields passes
        JsonObject benign = existingRaw.deepCopy();
        benign.addProperty("name", "OSCAR HTTP Server");
        AdminModuleService.enforceLockedInfrastructureFields(existingRaw, benign, HttpServerConfig.class.getName());
        assertEquals("web", benign.get("staticDocsRootDir").getAsString());

        // Attempting to change xmlConfigFile or staticDocsRootDir fails closed
        JsonObject tampered = existingRaw.deepCopy();
        tampered.addProperty("xmlConfigFile", "/tmp/custom-jetty.xml");
        try {
            AdminModuleService.enforceLockedInfrastructureFields(existingRaw, tampered, HttpServerConfig.class.getName());
            fail("Expected IllegalArgumentException when mutating locked xmlConfigFile");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("xmlConfigFile"));
        }

        // Variable expansion strings (${...}) are rejected recursively
        JsonObject withVar = new JsonObject();
        JsonObject nested = new JsonObject();
        nested.addProperty("note", "token=${POSTGRES_PASSWORD}");
        withVar.add("child", nested);
        try {
            AdminModuleService.rejectVariableExpansionTokens(withVar, "");
            fail("Expected IllegalArgumentException for ${...} variable expansion");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("Variable expansion"));
        }
    }

    @Test
    public void laneAndMobileUniqueIdAreAllowedAtCreateLockedOnEditAndLaneWidthUsesExactDouble() {
        // 1. uniqueID is NOT locked at create time (not an infrastructure-locked field)
        assertFalse(AdminModuleService.isLockedInfrastructureField(LaneConfig.class.getName(), "uniqueID"));
        assertFalse(AdminModuleService.isLockedInfrastructureField(MobileDetectorConfig.class.getName(), "uniqueID"));

        // 2. Edit summary lockedFields includes uniqueID for both LaneConfig and MobileDetectorConfig
        assertTrue(AdminModuleService.lockedEditFieldsFor(LaneConfig.class.getName()).contains("uniqueID"));
        assertTrue(AdminModuleService.lockedEditFieldsFor(MobileDetectorConfig.class.getName()).contains("uniqueID"));

        // 3. Update allows unchanged uniqueID (and omits uniqueID cleanly) while rejecting mutations
        LaneConfig existingLane = new LaneConfig();
        existingLane.id = "lane-1";
        existingLane.name = "DemoLane01";
        existingLane.uniqueID = "demo-lane-01";
        JsonObject existingLaneRaw = AdminConfigJsonCodec.toJsonObject(existingLane);

        JsonObject unchangedLane = existingLaneRaw.deepCopy();
        unchangedLane.addProperty("name", "DemoLane02");
        AdminModuleService.enforceImmutableAfterCreateFields(
                existingLaneRaw, unchangedLane, LaneConfig.class.getName());
        assertEquals("demo-lane-01", unchangedLane.get("uniqueID").getAsString());

        JsonObject modifiedLane = existingLaneRaw.deepCopy();
        modifiedLane.addProperty("uniqueID", "mutated-lane-99");
        IllegalArgumentException laneErr = assertThrows(IllegalArgumentException.class,
                () -> AdminModuleService.enforceImmutableAfterCreateFields(
                        existingLaneRaw, modifiedLane, LaneConfig.class.getName()));
        assertTrue(laneErr.getMessage().contains("uniqueID"));

        MobileDetectorConfig existingMob = new MobileDetectorConfig();
        existingMob.id = "mob-1";
        existingMob.name = "PatrolRS350";
        existingMob.uniqueID = "patrol-rs350";
        JsonObject existingMobRaw = AdminConfigJsonCodec.toJsonObject(existingMob);

        JsonObject unchangedMob = existingMobRaw.deepCopy();
        unchangedMob.addProperty("name", "PatrolUnit2");
        AdminModuleService.enforceImmutableAfterCreateFields(
                existingMobRaw, unchangedMob, MobileDetectorConfig.class.getName());
        assertEquals("patrol-rs350", unchangedMob.get("uniqueID").getAsString());

        JsonObject modifiedMob = existingMobRaw.deepCopy();
        modifiedMob.addProperty("uniqueID", "mutated-mob-99");
        IllegalArgumentException mobErr = assertThrows(IllegalArgumentException.class,
                () -> AdminModuleService.enforceImmutableAfterCreateFields(
                        existingMobRaw, modifiedMob, MobileDetectorConfig.class.getName()));
        assertTrue(mobErr.getMessage().contains("uniqueID"));

        // 4. Default EML laneWidth is exact double 4.82 (no float32 widening 4.820000171661377)
        assertEquals("4.82", Double.toString(new RapiscanRPMConfig.EMLConfig().laneWidth));
        assertEquals("4.82", Double.toString(new com.botts.impl.sensor.rapiscan.EMLConfig().laneWidth));
    }

    @Test
    public void secretGuardClearsSecretOnHostChangeAndMatchesArraysByIdentity() {
        LaneConfig existing = new LaneConfig();
        existing.id = "lane-1";
        existing.name = "Lane 1";
        existing.laneOptionsConfig = new LaneOptionsConfig();

        CustomCameraConfig camA = new CustomCameraConfig();
        camA.remoteHost = "192.0.2.10";
        camA.streamPath = "/camA";
        camA.username = "u1";
        camA.password = "SecretA!123";

        CustomCameraConfig camB = new CustomCameraConfig();
        camB.remoteHost = "192.0.2.20";
        camB.streamPath = "/camB";
        camB.username = "u2";
        camB.password = "SecretB!456";

        existing.laneOptionsConfig.ffmpegConfig = List.of(camA, camB);
        JsonObject existingRaw = AdminConfigJsonCodec.toJsonObject(existing);
        JsonObject sanitized = AdminConfigSecretGuard.sanitizeConfigForRead(existingRaw, LaneConfig.class);

        // 1. Deleting camA leaves camB at index 0 -> camB must keep SecretB (never inherit SecretA)
        JsonObject deleteCamA = sanitized.deepCopy();
        JsonArray camsAfterDelete = new JsonArray();
        camsAfterDelete.add(deleteCamA.getAsJsonObject("laneOptionsConfig").getAsJsonArray("ffmpegConfig").get(1));
        deleteCamA.getAsJsonObject("laneOptionsConfig").add("ffmpegConfig", camsAfterDelete);

        JsonObject mergedDelete = AdminConfigSecretGuard.mergePreservingSecrets(existingRaw, deleteCamA, LaneConfig.class);
        LaneConfig afterDelete = AdminConfigJsonCodec.fromJsonObject(mergedDelete, LaneConfig.class);
        assertEquals(1, afterDelete.laneOptionsConfig.ffmpegConfig.size());
        assertEquals("192.0.2.20", afterDelete.laneOptionsConfig.ffmpegConfig.get(0).remoteHost);
        assertEquals("SecretB!456", afterDelete.laneOptionsConfig.ffmpegConfig.get(0).password);

        // 2. Redirecting camA's remoteHost without supplying a new password must clear SecretA
        JsonObject redirectCamA = sanitized.deepCopy();
        redirectCamA.getAsJsonObject("laneOptionsConfig")
                .getAsJsonArray("ffmpegConfig")
                .get(0).getAsJsonObject()
                .addProperty("remoteHost", "198.51.100.99");
        JsonObject mergedRedirect = AdminConfigSecretGuard.mergePreservingSecrets(existingRaw, redirectCamA, LaneConfig.class);
        LaneConfig afterRedirect = AdminConfigJsonCodec.fromJsonObject(mergedRedirect, LaneConfig.class);
        assertEquals("198.51.100.99", afterRedirect.laneOptionsConfig.ffmpegConfig.get(0).remoteHost);
        assertEquals("Stored password must not carry over when remoteHost changes",
                "", afterRedirect.laneOptionsConfig.ffmpegConfig.get(0).password);
    }

    @Test
    public void spreadsheetRetentionValidationEnforcesParquetInvariantsAndPathLock() {
        OSCARServiceConfig oscarCfg = new OSCARServiceConfig();
        oscarCfg.storagePressureRetentionConfig = new StoragePressureRetentionConfig();
        oscarCfg.storagePressureRetentionConfig.storagePath = "/var/lib/oscar/files";

        SpreadsheetParser.RetentionPolicyConfig valid = new SpreadsheetParser.RetentionPolicyConfig();
        valid.storagePressureStoragePath = "/var/lib/oscar/files";
        SpreadsheetHandler.validateRetentionPolicy(valid, oscarCfg, true);

        SpreadsheetParser.RetentionPolicyConfig disableArchive = new SpreadsheetParser.RetentionPolicyConfig();
        disableArchive.archiveEnabled = false;
        assertThrows(IllegalArgumentException.class,
                () -> SpreadsheetHandler.validateRetentionPolicy(disableArchive, oscarCfg, true));

        SpreadsheetParser.RetentionPolicyConfig hotMode = new SpreadsheetParser.RetentionPolicyConfig();
        hotMode.archiveStorageMode = "HOT_RETENTION";
        assertThrows(IllegalArgumentException.class,
                () -> SpreadsheetHandler.validateRetentionPolicy(hotMode, oscarCfg, true));

        SpreadsheetParser.RetentionPolicyConfig badPath = new SpreadsheetParser.RetentionPolicyConfig();
        badPath.storagePressureStoragePath = "/etc";
        assertThrows(IllegalArgumentException.class,
                () -> SpreadsheetHandler.validateRetentionPolicy(badPath, oscarCfg, true));

        SpreadsheetParser.RetentionPolicyConfig badBounds = new SpreadsheetParser.RetentionPolicyConfig();
        badBounds.storagePressureTargetUsagePercent = 90;
        badBounds.storagePressureTriggerUsagePercent = 85;
        assertThrows(IllegalArgumentException.class,
                () -> SpreadsheetHandler.validateRetentionPolicy(badBounds, oscarCfg, true));
    }

    @Test
    public void redactorHandlesAtInPasswordTrailingHyphenTokensAndMultilinePemLogs() {
        SupportBundleRedactor.SanitizedUri uri = SupportBundleRedactor.stripUriUserinfo(
                "rtsp://admin:p@ssw@rd!@192.0.2.50:554/stream");
        assertTrue(uri.authConfigured());
        assertEquals("rtsp://192.0.2.50:554/stream", uri.url());

        String text = "Token oscar_fed_abcd1234_secret-end- leaked";
        String redacted = SupportBundleRedactor.redactText(text, null);
        assertFalse(redacted.contains("secret-end-"));
        assertTrue(redacted.contains(SupportBundleRedactor.REDACTED));

        assertTrue(SupportBundleRedactor.isSensitiveKeyName("signingKey"));
        assertTrue(SupportBundleRedactor.isSensitiveKeyName("privateKeyPem"));
        assertTrue(SupportBundleRedactor.isSecretFileKeyName("customSecretFile"));

        List<String> logLines = List.of(
                "2026-12-13 INFO normal line",
                "-----BEGIN PRIVATE KEY-----",
                "MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQCsecretBodyLine1",
                "secretBodyLine2==",
                "-----END PRIVATE KEY-----",
                "2026-12-13 INFO after key"
        );
        List<String> sanitizedLogs = SupportBundleRedactor.redactLogLines(logLines, null);
        String joined = String.join("\n", sanitizedLogs);
        assertFalse(joined.contains("secretBodyLine1"));
        assertFalse(joined.contains("secretBodyLine2"));
        assertTrue(joined.contains(SupportBundleRedactor.REDACTED_PRIVATE_KEY));
        assertTrue(joined.contains("after key"));
    }

    @Test
    public void siteReferenceCliRejectsSymlinkOutputAndLeakDetectorCatchesTokens() throws Exception {
        assertTrue(SiteReferenceCollector.countLeakedSecretPatterns(
                "{\"note\":\"oscar_fed_abcd1234_secretval\"}") > 0);
        assertTrue(SiteReferenceCollector.countLeakedSecretPatterns(
                "{\"note\":\"OSCAR_SESSION=abc123456\"}") > 0);

        Path cfg = tempFolder.newFile("config.json").toPath();
        Files.writeString(cfg, "[]", StandardCharsets.UTF_8);
        Path target = tempFolder.newFile("victim.txt").toPath();
        Files.writeString(target, "original", StandardCharsets.UTF_8);
        Path link = tempFolder.getRoot().toPath().resolve("out-link.json");
        Files.createSymbolicLink(link, target);

        int rc = SiteReferenceCli.run(new String[]{
                "--config", cfg.toString(),
                "--format", "json",
                "--output", link.toString()
        });
        assertNotEquals("SiteReferenceCli must refuse symlink output", 0, rc);
        assertEquals("original", Files.readString(target, StandardCharsets.UTF_8));
    }

    @Test
    public void cargoUffClearsSmbPasswordOnModeSwitchAndBlocksHostRedirect() throws Exception {
        Path uffDir = tempFolder.newFolder("uff-state").toPath();
        Path localDir = tempFolder.newFolder("uff-local").toPath();
        CargoUffManager mgr = new CargoUffManager(uffDir, LoggerFactory.getLogger(AdminHardeningContractTest.class), () -> null);

        mgr.updateConfig(false, "smb", "smb://192.0.2.10/share", "", "", "WORKGROUP", "reader",
                "SmbSecret!42", false, 60, true);
        // Switching to local without new password clears stored SMB secret
        Map<String, Object> localStatus = mgr.updateConfig(false, "local", "smb://198.51.100.9/evil", "",
                localDir.toString(), "", "", null, false, 60, true);
        assertEquals(Boolean.FALSE, localStatus.get("passwordConfigured"));
    }

    @Test
    public void webIdUploadAndClientGuardsEnforceBounds() throws Exception {
        // Bounded upload reader rejects overflow with PAYLOAD_TOO_LARGE
        byte[] over = new byte[1025];
        try {
            WebIdResourceHandler.readBoundedUploadBytes(new ByteArrayInputStream(over), 1024);
            fail("Expected PAYLOAD_TOO_LARGE");
        } catch (InvalidRequestException expected) {
            assertEquals(InvalidRequestException.ErrorCode.PAYLOAD_TOO_LARGE, expected.getErrorCode());
        }

        // WebIdClient blocks link-local, metadata, and non-http schemes while accepting localhost
        assertThrows(IllegalArgumentException.class, () -> new WebIdClient("file:///etc/passwd"));
        assertThrows(IllegalArgumentException.class, () -> new WebIdClient("http://169.254.169.254/latest/meta-data/"));
        assertThrows(IllegalArgumentException.class, () -> new WebIdClient("http://metadata.google.internal/"));
        assertNotNull(new WebIdClient("http://127.0.0.1:8080/api"));
    }
}
