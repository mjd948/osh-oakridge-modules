/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.extensions;

import com.botts.impl.service.oscar.sandbox.SandboxSampleAssets;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.After;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

public class SopPackManagerTest {

    private Path tempRoot;

    @After
    public void cleanup() throws Exception {
        System.clearProperty(SopPackManager.PROP_ORG_SOP_FILE);
        if (tempRoot != null && Files.exists(tempRoot)) {
            Files.walk(tempRoot)
                    .forEach(p -> {
                        try {
                            if (Files.isDirectory(p)) {
                                Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rwx------"));
                            } else {
                                Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rw-------"));
                            }
                        } catch (Exception ignored) {
                        }
                    });
            Files.walk(tempRoot)
                    .sorted((a, b) -> b.getNameCount() - a.getNameCount())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                        }
                    });
        }
    }

    @Test
    public void defaultSopShipsSixCoreScenariosAndAllElevenBuiltInDispositionCodes() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sop-default-test-");
        SopPackManager mgr = new SopPackManager(tempRoot.resolve("sop"), LoggerFactory.getLogger(SopPackManagerTest.class));

        assertFalse(mgr.isCustomActive());
        Map<String, Object> active = mgr.getActiveSop();
        assertEquals("default", active.get("source"));
        assertEquals("builtin", active.get("activeSource"));
        assertEquals(Boolean.FALSE, active.get("customUploaded"));
        assertEquals(Boolean.FALSE, active.get("customActive"));
        assertNull(active.get("uploadedAt"));
        assertNull(active.get("filename"));

        JsonObject pack = (JsonObject) active.get("pack");
        assertNotNull(pack);
        assertEquals("1.0", pack.get("schemaVersion").getAsString());
        assertEquals(SopPackManager.DEFAULT_PACK_ID, pack.get("packId").getAsString());
        assertEquals(SopPackManager.DEFAULT_ORG_NAME, pack.get("organizationName").getAsString());
        assertTrue(pack.has("effectiveDate"));
        assertTrue(pack.has("revision"));
        assertTrue(pack.has("contactEscalation"));
        assertTrue(pack.has("contacts"));

        JsonArray scenarios = pack.getAsJsonArray("scenarios");
        assertEquals(6, scenarios.size());
        Set<String> expectedIds = Set.of(
                "neutron-snm",
                "gamma-point-source",
                "norm-and-extended",
                "detector-fault-offline",
                "ups-power-loss",
                "hub-network-offline"
        );
        Set<String> foundIds = new HashSet<>();
        for (JsonElement el : scenarios) {
            JsonObject sc = el.getAsJsonObject();
            foundIds.add(sc.get("id").getAsString());
            assertFalse(sc.get("severity").getAsString().isBlank());
            assertFalse(sc.get("title").getAsString().isBlank());
            assertFalse(sc.get("summary").getAsString().isBlank());
            assertTrue(sc.getAsJsonArray("triggers").size() >= 1);
            assertTrue(sc.getAsJsonArray("steps").size() >= 3);
            assertTrue(sc.getAsJsonArray("doNot").size() >= 1);
        }
        assertEquals(expectedIds, foundIds);

        JsonArray disp = pack.getAsJsonArray("dispositionGuidance");
        assertEquals(11, disp.size());
        Set<Integer> codes = new HashSet<>();
        for (JsonElement el : disp) {
            JsonObject d = el.getAsJsonObject();
            int code = d.get("code").getAsInt();
            codes.add(code);
            assertFalse(d.get("label").getAsString().isBlank());
            assertFalse(d.get("whenToUse").getAsString().isBlank());
            assertFalse(d.get("example").getAsString().isBlank());
            if (code == 4) {
                assertTrue(d.get("label").getAsString().contains("NORM"));
            } else if (code == 5) {
                assertTrue(d.get("label").getAsString().contains("Declared"));
            } else if (code == 6) {
                assertTrue(d.get("doNotConfuseWith").getAsString().toLowerCase().contains("shield"));
            } else if (code == 7) {
                assertTrue(d.get("doNotConfuseWith").getAsString().toLowerCase().contains("unresolved"));
            }
        }
        assertEquals(Set.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11), codes);

        Map<String, Object> summary = mgr.getSummaryJson();
        assertEquals("default", summary.get("source"));
        assertEquals(6, summary.get("scenarioCount"));
        assertEquals(11, summary.get("dispositionGuidanceCount"));
        assertEquals(Boolean.FALSE, summary.get("trainingFlowCustomized"));
        assertEquals(0, summary.get("hiddenLabCount"));
        assertEquals(0, summary.get("promotedLabCount"));
        assertEquals(Boolean.FALSE, active.get("trainingFlowCustomized"));

        // Default SOP & starter template both expose canonical default trainingFlow
        JsonObject defaultTf = pack.getAsJsonObject("trainingFlow");
        assertNotNull(defaultTf);
        assertFalse(defaultTf.get("autoHideDisabledFeatures").getAsBoolean());
        assertEquals(0, defaultTf.getAsJsonArray("hiddenLabIds").size());
        assertEquals(0, defaultTf.getAsJsonArray("promotedSpecialtyLabIds").size());
        assertEquals(0, defaultTf.getAsJsonObject("siteNotesByLabId").size());

        JsonObject tplJson = JsonParser.parseString(mgr.getTemplateJson()).getAsJsonObject();
        JsonObject tplTf = tplJson.getAsJsonObject("trainingFlow");
        assertNotNull(tplTf);
        assertFalse(tplTf.get("autoHideDisabledFeatures").getAsBoolean());
        assertEquals(0, tplTf.getAsJsonArray("hiddenLabIds").size());
        assertEquals(0, tplTf.getAsJsonArray("promotedSpecialtyLabIds").size());
        assertEquals(0, tplTf.getAsJsonObject("siteNotesByLabId").size());
    }

    @Test
    public void customUploadTemplateAndSamplePersistAtomicallyAcrossRestartAndResetCleanly() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sop-upload-test-");
        Path sopDir = tempRoot.resolve("sop");
        var logger = LoggerFactory.getLogger(SopPackManagerTest.class);
        SopPackManager mgr = new SopPackManager(sopDir, logger);

        // 1. Starter template round-trips verbatim
        String tpl = mgr.getTemplateJson();
        Map<String, Object> tplUploaded = mgr.uploadSop("site-sop-template.json", tpl.getBytes(StandardCharsets.UTF_8));
        assertEquals("custom", tplUploaded.get("source"));
        assertEquals(Boolean.TRUE, tplUploaded.get("customUploaded"));
        assertEquals("site-sop-template.json", tplUploaded.get("filename"));
        assertNotNull(tplUploaded.get("uploadedAt"));
        assertTrue(mgr.isCustomActive());
        assertTrue(Files.isRegularFile(sopDir.resolve("organization-sop.json")));

        // 2. Sandbox sample SOP pack validates and uploads cleanly (including plain-text inequalities)
        SandboxSampleAssets.SamplePayload samplePayload = SandboxSampleAssets.buildSample(
                SandboxSampleAssets.FILE_SAMPLE_SOP, 10099, 8554);
        assertNotNull(samplePayload);
        Map<String, Object> sampleUploaded = mgr.uploadSop(samplePayload.fileName(), samplePayload.bytes());
        assertEquals("custom", sampleUploaded.get("source"));
        assertEquals("sandbox-port-authority-sop",
                ((JsonObject) sampleUploaded.get("pack")).get("packId").getAsString());

        // 3. Upgrade-safe persistence: fresh SopPackManager restores custom SOP from disk
        SopPackManager restarted = new SopPackManager(sopDir, logger);
        restarted.restoreActiveOnStartup();
        assertTrue(restarted.isCustomActive());
        assertEquals("custom", restarted.getActiveSop().get("source"));
        assertEquals("sample-organization-sop.json", restarted.getActiveSop().get("filename"));
        assertEquals("sandbox-port-authority-sop",
                ((JsonObject) restarted.getActiveSop().get("pack")).get("packId").getAsString());

        // 4. Reset removes persisted file and restores default SOP cleanly
        Map<String, Object> afterReset = restarted.resetToDefault();
        assertFalse(restarted.isCustomActive());
        assertEquals("default", afterReset.get("source"));
        assertEquals(Boolean.FALSE, afterReset.get("customUploaded"));
        assertFalse(Files.exists(sopDir.resolve("organization-sop.json")));
    }

    @Test
    public void rejectsXssHtmlOversizeAndInvalidSchemaWhilePreservingActivePack() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sop-security-test-");
        SopPackManager mgr = new SopPackManager(tempRoot.resolve("sop"), LoggerFactory.getLogger(SopPackManagerTest.class));

        // Activate a valid custom SOP with legitimate plain-text inequalities (< 30 s, > 100 cps)
        String validCustom = """
                {
                  "schemaVersion": "1.0",
                  "packId": "port-baseline-v1",
                  "organizationName": "Oak Ridge Training Port",
                  "effectiveDate": "2026-02-01",
                  "revision": "1.2",
                  "scenarios": [
                    {
                      "id": "gamma-spike",
                      "severity": "high",
                      "title": "Gamma Spike > 100 cps (< 30 s hold)",
                      "summary": "Review camera crops and verify background delta.",
                      "triggers": ["Gamma > 100 cps"],
                      "steps": ["Inspect all 5 frames.", "Verify OCR match."],
                      "doNot": ["Do not ignore neutron alerts."]
                    }
                  ]
                }
                """;
        mgr.uploadSop("valid-port-sop.json", validCustom.getBytes(StandardCharsets.UTF_8));
        assertTrue(mgr.isCustomActive());

        // 1. Rejects <script> tag
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop(
                "xss-script.json",
                validCustom.replace("Inspect all 5 frames.", "<script>alert(1)</script>").getBytes(StandardCharsets.UTF_8)));

        // 2. Rejects unclosed <script
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop(
                "xss-unclosed.json",
                validCustom.replace("Inspect all 5 frames.", "<SCRIPT src=evil").getBytes(StandardCharsets.UTF_8)));

        // 3. Rejects arbitrary HTML tags (<img ...>, <b>)
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop(
                "xss-img.json",
                validCustom.replace("Inspect all 5 frames.", "<img src=x onerror=alert(1)>").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop(
                "html-bold.json",
                validCustom.replace("Inspect all 5 frames.", "<b>Inspect</b>").getBytes(StandardCharsets.UTF_8)));

        // 4. Rejects javascript: URI
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop(
                "xss-uri.json",
                validCustom.replace("Inspect all 5 frames.", "javascript:alert(1)").getBytes(StandardCharsets.UTF_8)));

        // 5. Rejects oversized payload (> 256 KiB)
        String padding = "A".repeat(SopPackManager.MAX_SOP_BYTES + 128);
        String oversized = "{\"organizationName\":\"Big Org\",\"notes\":\"" + padding + "\","
                + "\"scenarios\":[{\"id\":\"s1\",\"title\":\"T\",\"steps\":[\"Do X\"]}]}";
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop(
                "too-big.json", oversized.getBytes(StandardCharsets.UTF_8)));

        // 6. Rejects invalid JSON / missing required fields / bad severity / duplicate scenario IDs
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("bad.json", "{not-json".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("arr.json", "[]".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("no-org.json",
                "{\"scenarios\":[{\"id\":\"s1\",\"title\":\"T\",\"steps\":[\"Do X\"]}]}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("empty-sections.json",
                "{\"organizationName\":\"Empty Org\"}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("bad-sev.json",
                "{\"organizationName\":\"Org\",\"scenarios\":[{\"id\":\"s1\",\"severity\":\"bogus\",\"title\":\"T\",\"steps\":[\"Do X\"]}]}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("dup-id.json",
                "{\"organizationName\":\"Org\",\"scenarios\":[{\"id\":\"s1\",\"title\":\"A\",\"steps\":[\"Do A\"]},{\"id\":\"s1\",\"title\":\"B\",\"steps\":[\"Do B\"]}]}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("bad-ext.txt",
                validCustom.getBytes(StandardCharsets.UTF_8)));

        // Previously valid active custom SOP must remain intact after all rejected uploads
        assertTrue(mgr.isCustomActive());
        assertEquals("port-baseline-v1", ((JsonObject) mgr.getActiveSop().get("pack")).get("packId").getAsString());
    }

    @Test
    public void customTrainingFlowRoundTripsDeduplicatesAppliesPrecedenceAndResetsCleanly() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sop-training-flow-test-");
        Path sopDir = tempRoot.resolve("sop");
        var logger = LoggerFactory.getLogger(SopPackManagerTest.class);
        SopPackManager mgr = new SopPackManager(sopDir, logger);

        String customFlowSop = """
                {
                  "schemaVersion": "1.0",
                  "packId": "port-training-flow-v1",
                  "organizationName": "Oak Ridge Training Port",
                  "effectiveDate": "2026-04-01",
                  "revision": "2.0",
                  "scenarios": [
                    {
                      "id": "gamma-spike",
                      "severity": "high",
                      "title": "Gamma Spike Review",
                      "steps": ["Inspect camera frames.", "Verify shipping papers."]
                    }
                  ],
                  "trainingFlow": {
                    "autoHideDisabledFeatures": true,
                    "hiddenLabIds": ["op-5", "sup-3", "op-5"],
                    "promotedSpecialtyLabIds": ["op-5", "op-4", "op-4"],
                    "siteNotesByLabId": {
                      "op-2": "Verify NORM manifest before selecting Code 4 (< 30 s gate hold)."
                    }
                  }
                }
                """;

        Map<String, Object> active = mgr.uploadSop("training-flow-sop.json", customFlowSop.getBytes(StandardCharsets.UTF_8));
        assertEquals(Boolean.TRUE, active.get("trainingFlowCustomized"));

        JsonObject tf = ((JsonObject) active.get("pack")).getAsJsonObject("trainingFlow");
        assertNotNull(tf);
        assertTrue(tf.get("autoHideDisabledFeatures").getAsBoolean());

        // Deduplicated in insertion order
        JsonArray hidden = tf.getAsJsonArray("hiddenLabIds");
        assertEquals(2, hidden.size());
        assertEquals("op-5", hidden.get(0).getAsString());
        assertEquals("sup-3", hidden.get(1).getAsString());

        // Hidden lab "op-5" removed from promotedSpecialtyLabIds; duplicate "op-4" deduplicated
        JsonArray promoted = tf.getAsJsonArray("promotedSpecialtyLabIds");
        assertEquals(1, promoted.size());
        assertEquals("op-4", promoted.get(0).getAsString());

        JsonObject siteNotes = tf.getAsJsonObject("siteNotesByLabId");
        assertEquals("Verify NORM manifest before selecting Code 4 (< 30 s gate hold).",
                siteNotes.get("op-2").getAsString());

        Map<String, Object> summary = mgr.getSummaryJson();
        assertEquals(Boolean.TRUE, summary.get("trainingFlowCustomized"));
        assertEquals(2, summary.get("hiddenLabCount"));
        assertEquals(1, summary.get("promotedLabCount"));

        // Persists across restart cleanly
        SopPackManager restarted = new SopPackManager(sopDir, logger);
        restarted.restoreActiveOnStartup();
        assertTrue(restarted.isCustomActive());
        assertEquals(Boolean.TRUE, restarted.getActiveSop().get("trainingFlowCustomized"));
        assertEquals(2, restarted.getSummaryJson().get("hiddenLabCount"));
        assertEquals(1, restarted.getSummaryJson().get("promotedLabCount"));
        JsonObject restoredTf = ((JsonObject) restarted.getActiveSop().get("pack")).getAsJsonObject("trainingFlow");
        assertEquals("Verify NORM manifest before selecting Code 4 (< 30 s gate hold).",
                restoredTf.getAsJsonObject("siteNotesByLabId").get("op-2").getAsString());

        // Reset restores defaults cleanly
        Map<String, Object> reset = restarted.resetToDefault();
        assertEquals(Boolean.FALSE, reset.get("trainingFlowCustomized"));
        assertEquals(Boolean.FALSE, restarted.getSummaryJson().get("trainingFlowCustomized"));
        assertEquals(0, restarted.getSummaryJson().get("hiddenLabCount"));
        assertEquals(0, restarted.getSummaryJson().get("promotedLabCount"));
    }

    @Test
    public void rejectsInvalidTrainingFlowSchemasLabIdsLimitsAndXssWithoutMutatingActivePack() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sop-tf-validation-test-");
        SopPackManager mgr = new SopPackManager(tempRoot.resolve("sop"), LoggerFactory.getLogger(SopPackManagerTest.class));

        String basePrefix = """
                {
                  "packId": "active-safe-sop",
                  "organizationName": "Safe Port",
                  "scenarios": [{"id": "s1", "title": "Scenario 1", "steps": ["Step 1"]}],
                  "trainingFlow": """;

        // Activate a clean pack first (without trainingFlow -> normalized to defaults)
        String cleanPack = """
                {
                  "packId": "active-safe-sop",
                  "organizationName": "Safe Port",
                  "scenarios": [{"id": "s1", "title": "Scenario 1", "steps": ["Step 1"]}]
                }
                """;
        Map<String, Object> activated = mgr.uploadSop("clean.json", cleanPack.getBytes(StandardCharsets.UTF_8));
        assertEquals(Boolean.FALSE, activated.get("trainingFlowCustomized"));
        assertNotNull(((JsonObject) activated.get("pack")).getAsJsonObject("trainingFlow"));

        // 1. XSS / HTML inside siteNotesByLabId (literal, HTML tags, JS URI, and JSON unicode-escaped)
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("xss1.json",
                (basePrefix + "{\"siteNotesByLabId\":{\"op-2\":\"<script>alert(1)</script>\"}}}").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("xss2.json",
                (basePrefix + "{\"siteNotesByLabId\":{\"op-2\":\"<b>Bold</b> note\"}}}").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("xss3.json",
                (basePrefix + "{\"siteNotesByLabId\":{\"op-2\":\"javascript:alert(1)\"}}}").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("xss4.json",
                (basePrefix + "{\"siteNotesByLabId\":{\"op-2\":\"\\u003cscript\\u003ealert(1)\\u003c/script\\u003e\"}}}").getBytes(StandardCharsets.UTF_8)));

        // 2. hiddenLabIds > 22 (cannot hide all 23 labs)
        StringBuilder twentyThreeLabs = new StringBuilder("[");
        for (int i = 1; i <= 23; i++) {
            if (i > 1) twentyThreeLabs.append(',');
            twentyThreeLabs.append("\"lab-").append(i).append('"');
        }
        twentyThreeLabs.append(']');
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("too-many-hidden.json",
                (basePrefix + "{\"hiddenLabIds\":" + twentyThreeLabs + "}}").getBytes(StandardCharsets.UTF_8)));

        // 3. promotedSpecialtyLabIds > 16
        StringBuilder seventeenLabs = new StringBuilder("[");
        for (int i = 1; i <= 17; i++) {
            if (i > 1) seventeenLabs.append(',');
            seventeenLabs.append("\"spec-").append(i).append('"');
        }
        seventeenLabs.append(']');
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("too-many-promoted.json",
                (basePrefix + "{\"promotedSpecialtyLabIds\":" + seventeenLabs + "}}").getBytes(StandardCharsets.UTF_8)));

        // 4. Invalid lab IDs (path traversal, uppercase, too short, too long)
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("bad-id-1.json",
                (basePrefix + "{\"hiddenLabIds\":[\"../evil\"]}}").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("bad-id-2.json",
                (basePrefix + "{\"promotedSpecialtyLabIds\":[\"OP-4\"]}}").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("bad-id-3.json",
                (basePrefix + "{\"hiddenLabIds\":[\"a\"]}}").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("bad-id-4.json",
                (basePrefix + "{\"siteNotesByLabId\":{\"../evil\":\"Bad key\"}}}").getBytes(StandardCharsets.UTF_8)));

        // 5. Invalid types and note length > 500 or blank
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("bad-tf-type.json",
                (basePrefix + "[]}").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("bad-bool.json",
                (basePrefix + "{\"autoHideDisabledFeatures\":\"true\"}}").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("blank-note.json",
                (basePrefix + "{\"siteNotesByLabId\":{\"op-2\":\"   \"}}}").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadSop("long-note.json",
                (basePrefix + "{\"siteNotesByLabId\":{\"op-2\":\"" + "X".repeat(501) + "\"}}}").getBytes(StandardCharsets.UTF_8)));

        // Active pack must remain completely unchanged after all rejections
        assertTrue(mgr.isCustomActive());
        assertEquals("active-safe-sop", ((JsonObject) mgr.getActiveSop().get("pack")).get("packId").getAsString());
        assertEquals(Boolean.FALSE, mgr.getActiveSop().get("trainingFlowCustomized"));
    }

    @Test
    public void loadsReadOnlyFallbackPropertyWithoutWritingStorageDirAndRejectsWritesOnReadOnlyStorage() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sop-ro-test-");
        Path sopDir = tempRoot.resolve("sop");
        Path hostMountedFile = tempRoot.resolve("academy-host-secret-dir").resolve("academy-org-sop.json");
        Files.createDirectories(hostMountedFile.getParent());

        String academySop = """
                {
                  "packId": "academy-host-sop-v1",
                  "organizationName": "National Radiation Training Academy",
                  "scenarios": [{"id": "neutron-snm", "title": "Academy Neutron Drill", "steps": ["Hold vehicle."]}],
                  "trainingFlow": {
                    "autoHideDisabledFeatures": true,
                    "hiddenLabIds": ["op-5"],
                    "promotedSpecialtyLabIds": ["op-4"],
                    "siteNotesByLabId": {
                      "op-2": "Academy note: review NORM K-40 flatbed frames."
                    }
                  }
                }
                """;
        Files.writeString(hostMountedFile, academySop, StandardCharsets.UTF_8);

        var logger = LoggerFactory.getLogger(SopPackManagerTest.class);
        System.setProperty(SopPackManager.PROP_ORG_SOP_FILE, hostMountedFile.toString());
        try {
            SopPackManager mgr = new SopPackManager(sopDir, logger);
            mgr.restoreActiveOnStartup();

            assertTrue(mgr.isCustomActive());
            Map<String, Object> active = mgr.getActiveSop();
            assertEquals("custom", active.get("source"));
            assertEquals("academy-org-sop.json", active.get("filename"));
            assertFalse("Filename must never leak host path",
                    String.valueOf(active.get("filename")).contains("academy-host-secret-dir"));
            assertEquals(Boolean.TRUE, active.get("trainingFlowCustomized"));
            assertEquals(1, mgr.getSummaryJson().get("hiddenLabCount"));
            assertEquals(1, mgr.getSummaryJson().get("promotedLabCount"));
            assertFalse("Read-only fallback must NOT write into storageDir",
                    Files.exists(sopDir.resolve("organization-sop.json")));
        } finally {
            System.clearProperty(SopPackManager.PROP_ORG_SOP_FILE);
        }

        // Now verify read-only mounted storageDir/organization-sop.json restores cleanly and rejects upload/reset cleanly
        Path roSopDir = tempRoot.resolve("ro-sop-secret-host-path");
        Files.createDirectories(roSopDir);
        Path roActiveFile = roSopDir.resolve("organization-sop.json");
        Files.writeString(roActiveFile, academySop, StandardCharsets.UTF_8);

        boolean posixSupported = roSopDir.getFileSystem().supportedFileAttributeViews().contains("posix");
        if (posixSupported && !"root".equals(System.getProperty("user.name"))) {
            Files.setPosixFilePermissions(roActiveFile, PosixFilePermissions.fromString("r--r--r--"));
            Files.setPosixFilePermissions(roSopDir, PosixFilePermissions.fromString("r-xr-xr-x"));

            SopPackManager roMgr = new SopPackManager(roSopDir, logger);
            roMgr.restoreActiveOnStartup();
            assertTrue("Read-only mounted organization-sop.json must load cleanly on startup", roMgr.isCustomActive());
            assertEquals("academy-host-sop-v1",
                    ((JsonObject) roMgr.getActiveSop().get("pack")).get("packId").getAsString());

            IllegalStateException uploadEx = assertThrows(IllegalStateException.class,
                    () -> roMgr.uploadSop("new.json", academySop.getBytes(StandardCharsets.UTF_8)));
            assertFalse("Error must not leak host path",
                    uploadEx.getMessage().contains("ro-sop-secret-host-path"));
            assertTrue("Active read-only SOP must remain intact after rejected upload", roMgr.isCustomActive());

            IllegalStateException resetEx = assertThrows(IllegalStateException.class, roMgr::resetToDefault);
            assertFalse("Error must not leak host path",
                    resetEx.getMessage().contains("ro-sop-secret-host-path"));
            assertTrue("Active read-only SOP must remain intact after rejected reset", roMgr.isCustomActive());
        }
    }
}
