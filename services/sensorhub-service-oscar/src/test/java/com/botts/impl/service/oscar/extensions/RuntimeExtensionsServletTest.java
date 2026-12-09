/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.extensions;

import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.diagnostics.GatewayTlsCertInspector;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector;
import com.botts.impl.service.oscar.diagnostics.health.HostHealthStatusInspector;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemDiagnosticsConfig;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.eml.EmlPluginHandler;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.After;
import org.junit.Test;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.slf4j.LoggerFactory;

import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.Principal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class RuntimeExtensionsServletTest {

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
    public void enforcesRbacServesPmTilesRangesPersistsAcrossUpgradeAndPublishesPolicyPacks() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-ext-servlet-test-");
        Path extDir = tempRoot.resolve("extensions");
        Path mapsArchiveDir = tempRoot.resolve("archive-maps");
        Path emlDir = tempRoot.resolve("eml-plugin");

        ISensorHub hub = buildMockHub(Map.of(
                "admin", List.of("admin"),
                "operator1", List.of("operator")
        ));
        var logger = LoggerFactory.getLogger(RuntimeExtensionsServletTest.class);
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        EmlPluginHandler emlHandler = new EmlPluginHandler(hub, logger, cfg, emlDir);
        AtomicInteger republishCalls = new AtomicInteger();

        RuntimeExtensionsManager manager = new RuntimeExtensionsManager(
                hub, cfg, emlHandler, logger, extDir, mapsArchiveDir, republishCalls::incrementAndGet);
        RuntimeExtensionsServlet servlet = new RuntimeExtensionsServlet(hub, manager, logger);

        // 1. Operator is forbidden from admin /status and /maps/upload, but allowed on /maps/active
        MockResp opStatus = invoke(servlet, "GET", "/status", "operator1", Map.of(), null, Map.of());
        assertEquals(403, opStatus.status);

        MockResp opActiveInitial = invoke(servlet, "GET", "/maps/active", "operator1", Map.of(), null, Map.of());
        assertEquals(200, opActiveInitial.status);
        JsonObject activeInitJson = JsonParser.parseString(opActiveInitial.bodyString()).getAsJsonObject();
        assertFalse(activeInitJson.get("active").getAsBoolean());

        // 2. Admin uploads a valid PMTiles v3 archive
        byte[] pmTilesPayload = buildSyntheticPmTilesV3((byte) 1, 2, 14, -85.5, 35.0, -83.0, 36.8);
        MockResp uploadMap = invoke(
                servlet,
                "POST",
                "/maps/upload",
                "admin",
                Map.of("filename", "east-tn-region.pmtiles", "displayName", "East Tennessee Offline Vector"),
                pmTilesPayload,
                Map.of("X-Requested-With", "OSCAR-Viewer")
        );
        assertEquals(200, uploadMap.status);
        JsonObject statusAfterMap = JsonParser.parseString(uploadMap.bodyString()).getAsJsonObject();
        assertTrue(statusAfterMap.getAsJsonObject("maps").get("customActive").getAsBoolean());

        // 3. Operator can read /maps/active and issue RFC 9110 Range requests (HTTP 206) against /maps/tiles/...
        MockResp opActiveCustom = invoke(servlet, "GET", "/maps/active", "operator1", Map.of(), null, Map.of());
        assertEquals(200, opActiveCustom.status);
        JsonObject activeMapJson = JsonParser.parseString(opActiveCustom.bodyString()).getAsJsonObject();
        assertTrue(activeMapJson.get("active").getAsBoolean());
        assertEquals("mvt", activeMapJson.get("tileType").getAsString());
        assertEquals(14, activeMapJson.get("maxZoom").getAsInt());

        MockResp rangeResp = invoke(
                servlet,
                "GET",
                "/maps/tiles/east-tn-region.pmtiles",
                "operator1",
                Map.of(),
                null,
                Map.of("Range", "bytes=0-126")
        );
        assertEquals(206, rangeResp.status);
        assertEquals(127, rangeResp.body.toByteArray().length);
        assertEquals("bytes 0-126/" + pmTilesPayload.length, rangeResp.headers.get("Content-Range"));

        // 4. Admin uploads an Agency Policy Pack and verifies live republish callback + effective codes
        String policyJson = """
                {
                  "packId": "port-customs-v2",
                  "version": "2.0.0",
                  "agencyName": "Port Secondary Inspection",
                  "codes": [
                    { "code": 201, "label": "Cleared Medical Radiopharmaceutical" },
                    { "code": 202, "label": "Cleared Ceramic Tile NORM" }
                  ],
                  "operatorChecklist": ["Verify manifest match"]
                }
                """;
        MockResp policyResp = invoke(
                servlet,
                "POST",
                "/policy-packs/upload",
                "admin",
                Map.of("filename", "port-customs-v2.json"),
                policyJson.getBytes(StandardCharsets.UTF_8),
                Map.of("X-Requested-With", "OSCAR-Viewer")
        );
        assertEquals(200, policyResp.status);
        assertEquals(1, republishCalls.get());
        assertEquals(2, manager.getEffectiveCustomAdjudicationCodes().size());

        // 4b. Private key upload on /trusted-certs/upload returns HTTP 400 (invalid client payload)
        byte[] fakePrivateKey = ("-----BEGIN PRIVATE KEY-----\ndGVzdA==\n-----END PRIVATE KEY-----\n")
                .getBytes(StandardCharsets.UTF_8);
        MockResp badKeyResp = invoke(
                servlet,
                "POST",
                "/trusted-certs/upload",
                "admin",
                Map.of("filename", "rejected-key.pem"),
                fakePrivateKey,
                Map.of("X-Requested-With", "OSCAR-Viewer")
        );
        assertEquals(400, badKeyResp.status);

        // 4c. PolicyPackManager.resolveSafeTempDir creates a private child dir under oscar.data.tmpdir (never chmods /tmp)
        String prevDataTmp = System.getProperty("oscar.data.tmpdir");
        try {
            Path sharedParent = extDir.getParent().resolve("shared-tmp");
            Files.createDirectories(sharedParent);
            System.setProperty("oscar.data.tmpdir", sharedParent.toString());
            Path resolved = PolicyPackManager.resolveSafeTempDir(extDir);
            assertEquals(sharedParent.toAbsolutePath().normalize().resolve("oscar-ext-staging"), resolved);
            assertTrue(Files.isDirectory(resolved));
        } finally {
            if (prevDataTmp == null) {
                System.clearProperty("oscar.data.tmpdir");
            } else {
                System.setProperty("oscar.data.tmpdir", prevDataTmp);
            }
        }

        // 5. Simulate an OSCAR version upgrade: instantiate a brand-new RuntimeExtensionsManager on the same state dirs
        RuntimeExtensionsManager upgradedManager = new RuntimeExtensionsManager(
                hub, cfg, emlHandler, logger, extDir, mapsArchiveDir, republishCalls::incrementAndGet);
        upgradedManager.restoreAllOnStartup();
        assertEquals(2, upgradedManager.getEffectiveCustomAdjudicationCodes().size());
        assertEquals(Boolean.TRUE, upgradedManager.getOfflineMapManager().getPublicActiveMapInfo("/sensorhub/oscar/extensions").get("active"));

        // 6. Starter template downloads succeed + OCR/Spectroscopy non-null Instant loadedAt serialize cleanly on JDK 21
        MockResp ocrTpl = invoke(servlet, "GET", "/templates/ocr-pack.zip", "admin", Map.of(), null, Map.of());
        assertEquals(200, ocrTpl.status);
        assertTrue(ocrTpl.body.toByteArray().length > 100);

        String ocrRulesJson = "{\"ruleSetId\":\"jdk21-instant-check\",\"minLength\":3,\"maxLength\":10}";
        MockResp ocrUpload = invoke(
                servlet,
                "POST",
                "/ocr/upload",
                "admin",
                Map.of("filename", "rules.json"),
                ocrRulesJson.getBytes(StandardCharsets.UTF_8),
                Map.of("X-Requested-With", "OSCAR-Viewer")
        );
        assertEquals(200, ocrUpload.status);
        JsonObject ocrUpBody = JsonParser.parseString(ocrUpload.bodyString()).getAsJsonObject();
        assertTrue(ocrUpBody.getAsJsonObject("ocr").get("loadedAt").getAsString().contains("T"));

        String specJson = "{\"schemaVersion\":1,\"libraryId\":\"test-lib\",\"isotopes\":[{\"name\":\"Cs-137\",\"category\":\"Industrial\",\"energiesKeV\":[661.7]}]}";
        MockResp specUpload = invoke(
                servlet,
                "POST",
                "/spectroscopy/upload",
                "admin",
                Map.of("filename", "isotopes.json"),
                specJson.getBytes(StandardCharsets.UTF_8),
                Map.of("X-Requested-With", "OSCAR-Viewer")
        );
        assertEquals(200, specUpload.status);
        JsonObject specUpBody = JsonParser.parseString(specUpload.bodyString()).getAsJsonObject();
        assertTrue(specUpBody.getAsJsonObject("spectroscopy").get("loadedAt").getAsString().contains("T"));

        invoke(servlet, "POST", "/ocr/action", "admin", Map.of(), "{\"action\":\"reset\"}".getBytes(StandardCharsets.UTF_8), Map.of("X-Requested-With", "OSCAR-Viewer"));
        invoke(servlet, "POST", "/spectroscopy/action", "admin", Map.of(), "{\"action\":\"reset\"}".getBytes(StandardCharsets.UTF_8), Map.of("X-Requested-With", "OSCAR-Viewer"));

        // 7. Reset returns cleanly to shipped defaults
        MockResp resetMap = invoke(
                servlet,
                "POST",
                "/maps/action",
                "admin",
                Map.of(),
                "{\"action\":\"reset\"}".getBytes(StandardCharsets.UTF_8),
                Map.of("X-Requested-With", "OSCAR-Viewer")
        );
        assertEquals(200, resetMap.status);
        assertEquals(Boolean.FALSE, manager.getOfflineMapManager().getPublicActiveMapInfo("/sensorhub/oscar/extensions").get("active"));

        // 8. Cargo UFF save-config and refresh return HTTP 200 immediately with async indexing flags
        Path uffDir = Files.createDirectories(tempRoot.resolve("uff-local-share"));
        String saveUffJson = "{\"action\":\"save-config\",\"enabled\":true,\"sourceType\":\"local\",\"localPath\":\""
                + uffDir.toString().replace("\\", "\\\\") + "\"}";
        MockResp saveUff = invoke(
                servlet,
                "POST",
                "/uff/action",
                "admin",
                Map.of(),
                saveUffJson.getBytes(StandardCharsets.UTF_8),
                Map.of("X-Requested-With", "OSCAR-Viewer")
        );
        assertEquals(200, saveUff.status);
        JsonObject saveUffObj = JsonParser.parseString(saveUff.bodyString()).getAsJsonObject().getAsJsonObject("uff");
        assertTrue(saveUffObj.get("enabled").getAsBoolean());
        assertTrue(saveUffObj.get("indexing").getAsBoolean());
        assertTrue(saveUffObj.get("refreshInProgress").getAsBoolean());

        MockResp refreshUff = invoke(
                servlet,
                "POST",
                "/uff/action",
                "admin",
                Map.of(),
                "{\"action\":\"refresh\"}".getBytes(StandardCharsets.UTF_8),
                Map.of("X-Requested-With", "OSCAR-Viewer")
        );
        assertEquals(200, refreshUff.status);
        JsonObject refreshUffObj = JsonParser.parseString(refreshUff.bodyString()).getAsJsonObject().getAsJsonObject("uff");
        assertTrue(refreshUffObj.get("indexing").getAsBoolean());

        manager.shutdown();
        upgradedManager.shutdown();
    }

    @Test
    public void diagnosticsExtensionEndpointsEnforceRbacCsrfTemplateExportUploadValidationAndReset() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-ext-diag-servlet-test-");
        Path extDir = tempRoot.resolve("extensions");
        Path mapsArchiveDir = tempRoot.resolve("archive-maps");
        Path emlDir = tempRoot.resolve("eml-plugin");
        Path stateDir = tempRoot.resolve("health-state");

        ISensorHub hub = buildMockHub(Map.of(
                "admin", List.of("admin"),
                "operator1", List.of("operator")
        ));
        var logger = LoggerFactory.getLogger(RuntimeExtensionsServletTest.class);
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        EmlPluginHandler emlHandler = new EmlPluginHandler(hub, logger, cfg, emlDir);

        SubsystemDiagnosticsConfig diagCfg = new SubsystemDiagnosticsConfig();
        diagCfg.backfillEnabled = false;
        java.time.Clock clock = java.time.Clock.fixed(
                java.time.Instant.parse("2026-12-04T12:00:00Z"), java.time.ZoneOffset.UTC);
        SubsystemHealthManager healthManager = new SubsystemHealthManager(
                null, cfg, diagCfg, stateDir,
                new HostHealthStatusInspector(stateDir.resolve("missing-host.json"), clock),
                new UpsStatusInspector(stateDir.resolve("missing-ups.json"), clock),
                new GatewayTlsCertInspector(stateDir.resolve("missing-cert.pem"), clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock, logger, null);

        RuntimeExtensionsManager manager = new RuntimeExtensionsManager(
                hub, cfg, emlHandler, logger, extDir, mapsArchiveDir, () -> {});
        manager.bindSubsystemHealthManager(healthManager);
        RuntimeExtensionsServlet servlet = new RuntimeExtensionsServlet(hub, manager, logger);

        try {
            // 1. Unauthenticated requests -> 401
            assertEquals(401, invoke(servlet, "GET", "/templates/diagnostics-pack.json", null, Map.of(), null, Map.of()).status);
            assertEquals(401, invoke(servlet, "GET", "/diagnostics/export", null, Map.of(), null, Map.of()).status);
            assertEquals(401, invoke(servlet, "POST", "/diagnostics/upload", null, Map.of("fileName", "p.json"), "{}".getBytes(StandardCharsets.UTF_8), Map.of("X-Requested-With", "OSCAR-Viewer")).status);
            assertEquals(401, invoke(servlet, "POST", "/diagnostics/action", null, Map.of(), "{\"action\":\"reset\"}".getBytes(StandardCharsets.UTF_8), Map.of("X-Requested-With", "OSCAR-Viewer")).status);

            // 2. Non-admin operator requests -> 403
            assertEquals(403, invoke(servlet, "GET", "/templates/diagnostics-pack.json", "operator1", Map.of(), null, Map.of()).status);
            assertEquals(403, invoke(servlet, "GET", "/diagnostics/export", "operator1", Map.of(), null, Map.of()).status);
            assertEquals(403, invoke(servlet, "POST", "/diagnostics/upload", "operator1", Map.of("fileName", "p.json"), "{}".getBytes(StandardCharsets.UTF_8), Map.of("X-Requested-With", "OSCAR-Viewer")).status);
            assertEquals(403, invoke(servlet, "POST", "/diagnostics/action", "operator1", Map.of(), "{\"action\":\"reset\"}".getBytes(StandardCharsets.UTF_8), Map.of("X-Requested-With", "OSCAR-Viewer")).status);

            // 3. Cross-origin admin POST without X-Requested-With header -> 403 CSRF rejection
            Map<String, String> crossOriginHeaders = Map.of("Origin", "https://evil.example", "Sec-Fetch-Site", "cross-site");
            assertEquals(403, invoke(servlet, "POST", "/diagnostics/upload", "admin", Map.of("fileName", "p.json"), "{}".getBytes(StandardCharsets.UTF_8), crossOriginHeaders).status);
            assertEquals(403, invoke(servlet, "POST", "/diagnostics/action", "admin", Map.of(), "{\"action\":\"reset\"}".getBytes(StandardCharsets.UTF_8), crossOriginHeaders).status);

            // 4. Admin GET /status includes built-in diagnostics status (20 rules / 6 advisors)
            MockResp initStatus = invoke(servlet, "GET", "/status", "admin", Map.of(), null, Map.of());
            assertEquals(200, initStatus.status);
            JsonObject diagInit = JsonParser.parseString(initStatus.bodyString()).getAsJsonObject().getAsJsonObject("diagnostics");
            assertNotNull(diagInit);
            assertEquals("builtin", diagInit.get("activeSource").getAsString());
            assertFalse(diagInit.get("customActive").getAsBoolean());
            assertEquals("builtin", diagInit.get("packageKind").getAsString());
            assertEquals(20, diagInit.get("builtinRuleCount").getAsInt());
            assertEquals(20, diagInit.get("totalRuleCount").getAsInt());
            assertEquals(6, diagInit.get("builtinAdvisorCount").getAsInt());
            assertEquals(6, diagInit.get("totalAdvisorCount").getAsInt());

            // 5. Template & Export downloads return proper Content-Disposition attachments + valid JSON with 20-rule catalog
            MockResp tplResp = invoke(servlet, "GET", "/templates/diagnostics-pack.json", "admin", Map.of(), null, Map.of());
            assertEquals(200, tplResp.status);
            assertEquals("attachment; filename=\"oscar-diagnostics-pack-template.json\"", tplResp.headers.get("Content-Disposition"));
            JsonObject tplJson = JsonParser.parseString(tplResp.bodyString()).getAsJsonObject();
            assertEquals(DiagnosticsExtensionManager.SCHEMA, tplJson.get("schema").getAsString());
            assertEquals(1, tplJson.get("version").getAsInt());
            assertEquals(20, tplJson.getAsJsonArray("activeRuleCatalog").size());

            MockResp initExpResp = invoke(servlet, "GET", "/diagnostics/export", "admin", Map.of(), null, Map.of());
            assertEquals(200, initExpResp.status);
            assertEquals("attachment; filename=\"oscar-diagnostics-pack.json\"", initExpResp.headers.get("Content-Disposition"));
            JsonObject initExpJson = JsonParser.parseString(initExpResp.bodyString()).getAsJsonObject();
            assertEquals(DiagnosticsExtensionManager.SCHEMA, initExpJson.get("schema").getAsString());
            assertEquals(1, initExpJson.get("version").getAsInt());
            assertEquals(0, initExpJson.getAsJsonObject("ruleParameterOverrides").size());
            assertEquals(20, initExpJson.getAsJsonArray("activeRuleCatalog").size());

            // 5b. Verbatim round-trip import of EVERY downloadable template across OCR, Spectroscopy, Policy Packs & Diagnostics
            MockResp ocrTpl = invoke(servlet, "GET", "/templates/ocr-pack.zip", "admin", Map.of(), null, Map.of());
            assertEquals(200, ocrTpl.status);
            assertEquals(200, invoke(servlet, "POST", "/ocr/upload", "admin",
                    Map.of("fileName", "oscar-ocr-pack-template.zip"), ocrTpl.body.toByteArray(),
                    Map.of("X-Requested-With", "OSCAR-Viewer")).status);
            assertEquals(200, invoke(servlet, "POST", "/ocr/action", "admin", Map.of(),
                    "{\"action\":\"reset\"}".getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "OSCAR-Viewer")).status);

            MockResp isoTpl = invoke(servlet, "GET", "/templates/isotope-library.json", "admin", Map.of(), null, Map.of());
            assertEquals(200, isoTpl.status);
            assertEquals(200, invoke(servlet, "POST", "/spectroscopy/upload", "admin",
                    Map.of("fileName", "oscar-isotope-library-template.json"), isoTpl.body.toByteArray(),
                    Map.of("X-Requested-With", "OSCAR-Viewer")).status);
            assertEquals(200, invoke(servlet, "POST", "/spectroscopy/action", "admin", Map.of(),
                    "{\"action\":\"reset\"}".getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "OSCAR-Viewer")).status);

            MockResp polTpl = invoke(servlet, "GET", "/templates/policy-pack.json", "admin", Map.of(), null, Map.of());
            assertEquals(200, polTpl.status);
            assertEquals(200, invoke(servlet, "POST", "/policy-packs/upload", "admin",
                    Map.of("fileName", "oscar-policy-pack-template.json"), polTpl.body.toByteArray(),
                    Map.of("X-Requested-With", "OSCAR-Viewer")).status);
            MockResp polExp = invoke(servlet, "GET", "/policy-packs/export", "admin", Map.of(), null, Map.of());
            assertEquals(200, polExp.status);
            assertEquals(200, invoke(servlet, "POST", "/policy-packs/upload", "admin",
                    Map.of("fileName", "oscar-policy-pack.json"), polExp.body.toByteArray(),
                    Map.of("X-Requested-With", "OSCAR-Viewer")).status);
            assertEquals(200, invoke(servlet, "POST", "/policy-packs/action", "admin", Map.of(),
                    "{\"action\":\"reset\"}".getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "OSCAR-Viewer")).status);

            assertEquals(200, invoke(servlet, "POST", "/diagnostics/upload", "admin",
                    Map.of("fileName", "oscar-diagnostics-pack-template.json"), tplResp.body.toByteArray(),
                    Map.of("X-Requested-With", "OSCAR-Viewer")).status);
            assertEquals(200, invoke(servlet, "POST", "/diagnostics/upload", "admin",
                    Map.of("fileName", "oscar-diagnostics-pack.json"), initExpResp.body.toByteArray(),
                    Map.of("X-Requested-With", "OSCAR-Viewer")).status);
            assertEquals(200, invoke(servlet, "POST", "/diagnostics/action", "admin", Map.of(),
                    "{\"action\":\"reset\"}".getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "OSCAR-Viewer")).status);

            // 6. Admin upload valid JSON pack using camelCase ?fileName=... parameter
            String customPack = """
                    {
                      "schema": "org.oscar.diagnostics-pack",
                      "version": 1,
                      "packId": "servlet-tuned-v1",
                      "packVersion": "1.1.0",
                      "displayName": "Servlet Tuned Pack",
                      "disabledRuleIds": ["oscar.builtin.tamper.switch-chatter"],
                      "ruleParameterOverrides": {
                        "oscar.builtin.gamma.diurnal-oscillation": {
                          "diurnalAmplitudeThresholdPct": 13.5
                        }
                      }
                    }
                    """;
            MockResp uploadResp = invoke(
                    servlet, "POST", "/diagnostics/upload", "admin",
                    Map.of("fileName", "servlet-tuned-v1.json"),
                    customPack.getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "OSCAR-Viewer")
            );
            assertEquals(200, uploadResp.status);
            JsonObject diagAfter = JsonParser.parseString(uploadResp.bodyString()).getAsJsonObject().getAsJsonObject("diagnostics");
            assertEquals("custom", diagAfter.get("activeSource").getAsString());
            assertTrue(diagAfter.get("customActive").getAsBoolean());
            assertEquals("json-pack", diagAfter.get("packageKind").getAsString());
            assertEquals("servlet-tuned-v1", diagAfter.get("packId").getAsString());
            assertEquals(1, diagAfter.get("disabledRuleCount").getAsInt());
            assertEquals(1, diagAfter.get("parameterOverrideCount").getAsInt());
            assertTrue(diagAfter.get("loadedAt").getAsString().contains("T"));

            // Export now reflects active overrides and disabled rule
            MockResp activeExpResp = invoke(servlet, "GET", "/diagnostics/export", "admin", Map.of(), null, Map.of());
            assertEquals(200, activeExpResp.status);
            JsonObject activeExpJson = JsonParser.parseString(activeExpResp.bodyString()).getAsJsonObject();
            assertEquals("servlet-tuned-v1", activeExpJson.get("packId").getAsString());
            assertEquals(13.5, activeExpJson.getAsJsonObject("ruleParameterOverrides")
                    .getAsJsonObject(BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL)
                    .get("diurnalAmplitudeThresholdPct").getAsDouble(), 0.001);

            // 7. Out-of-bounds parameter upload using lowercase ?filename=... returns 400 and preserves active pack
            String outOfBounds = """
                    {
                      "schema": "org.oscar.diagnostics-pack",
                      "version": 1,
                      "ruleParameterOverrides": {
                        "oscar.builtin.gamma.diurnal-oscillation": {
                          "diurnalAmplitudeThresholdPct": 500.0
                        }
                      }
                    }
                    """;
            MockResp badResp = invoke(
                    servlet, "POST", "/diagnostics/upload", "admin",
                    Map.of("filename", "bad-bounds.json"),
                    outOfBounds.getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "OSCAR-Viewer")
            );
            assertEquals(400, badResp.status);
            assertEquals("servlet-tuned-v1", manager.getDiagnosticsExtensionManager().getStatus().get("packId"));

            // 8. Unsupported action -> 400; reset action -> 200 restoring defaults
            MockResp badAction = invoke(
                    servlet, "POST", "/diagnostics/action", "admin", Map.of(),
                    "{\"action\":\"bogus\"}".getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "OSCAR-Viewer")
            );
            assertEquals(400, badAction.status);

            MockResp resetResp = invoke(
                    servlet, "POST", "/diagnostics/action", "admin", Map.of(),
                    "{\"action\":\"reset\"}".getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "OSCAR-Viewer")
            );
            assertEquals(200, resetResp.status);
            JsonObject diagReset = JsonParser.parseString(resetResp.bodyString()).getAsJsonObject().getAsJsonObject("diagnostics");
            assertEquals("builtin", diagReset.get("activeSource").getAsString());
            assertFalse(diagReset.get("customActive").getAsBoolean());
            assertEquals(0, diagReset.get("parameterOverrideCount").getAsInt());
            assertEquals(0, diagReset.get("disabledRuleCount").getAsInt());
        } finally {
            manager.shutdown();
        }
    }

    @Test
    public void sopExtensionEndpointsEnforceRbacJsonAndMultipartUploadsTemplateAndReset() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-ext-sop-servlet-test-");
        Path extDir = tempRoot.resolve("extensions");
        Path mapsArchiveDir = tempRoot.resolve("archive-maps");
        Path emlDir = tempRoot.resolve("eml-plugin");

        ISensorHub hub = buildMockHub(Map.of(
                "admin", List.of("admin"),
                "operator1", List.of("operator"),
                "viewer1", List.of("viewer"),
                "svc-fed-site1", List.of("viewer")
        ));
        var logger = LoggerFactory.getLogger(RuntimeExtensionsServletTest.class);
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        EmlPluginHandler emlHandler = new EmlPluginHandler(hub, logger, cfg, emlDir);

        RuntimeExtensionsManager manager = new RuntimeExtensionsManager(
                hub, cfg, emlHandler, logger, extDir, mapsArchiveDir, () -> {});
        RuntimeExtensionsServlet servlet = new RuntimeExtensionsServlet(hub, manager, logger);

        try {
            // 1. Unauthenticated -> 401; federation service account -> 403
            assertEquals(401, invoke(servlet, "GET", "/sop", null, Map.of(), null, Map.of()).status);
            assertEquals(403, invoke(servlet, "GET", "/sop", "svc-fed-site1", Map.of(), null, Map.of()).status);

            // 2. All authenticated roles (viewer, operator, admin) can GET /sop and GET /sop/template
            for (String user : List.of("viewer1", "operator1", "admin")) {
                MockResp sopGet = invoke(servlet, "GET", "/sop", user, Map.of(), null, Map.of());
                assertEquals("Expected 200 GET /sop for " + user, 200, sopGet.status);
                JsonObject sopJson = JsonParser.parseString(sopGet.bodyString()).getAsJsonObject();
                assertEquals("default", sopJson.get("source").getAsString());
                assertFalse(sopJson.get("customUploaded").getAsBoolean());
                assertFalse(sopJson.get("trainingFlowCustomized").getAsBoolean());
                assertEquals(6, sopJson.getAsJsonObject("pack").getAsJsonArray("scenarios").size());
                assertEquals(11, sopJson.getAsJsonObject("pack").getAsJsonArray("dispositionGuidance").size());
                JsonObject defaultTf = sopJson.getAsJsonObject("pack").getAsJsonObject("trainingFlow");
                assertNotNull(defaultTf);
                assertFalse(defaultTf.get("autoHideDisabledFeatures").getAsBoolean());
                JsonObject siteFeatures = sopJson.getAsJsonObject("siteFeatures");
                assertNotNull("GET /sop must include siteFeatures for " + user, siteFeatures);
                assertFalse(siteFeatures.get("cargoUffEnabled").getAsBoolean());
                assertEquals("siteFeatures must not expose extra sensitive keys", 1, siteFeatures.size());

                MockResp tplGet = invoke(servlet, "GET", "/sop/template", user, Map.of(), null, Map.of());
                assertEquals("Expected 200 GET /sop/template for " + user, 200, tplGet.status);
                assertEquals("attachment; filename=\"oscar-sop-pack-template.json\"",
                        tplGet.headers.get("Content-Disposition"));
                JsonObject tplJson = JsonParser.parseString(tplGet.bodyString()).getAsJsonObject();
                assertNotNull(tplJson.getAsJsonObject("trainingFlow"));
                assertFalse(tplJson.getAsJsonObject("trainingFlow").get("autoHideDisabledFeatures").getAsBoolean());
            }

            // 3. Admin GET /status inventory includes "sop" summary
            MockResp invResp = invoke(servlet, "GET", "/status", "admin", Map.of(), null, Map.of());
            assertEquals(200, invResp.status);
            JsonObject sopSummary = JsonParser.parseString(invResp.bodyString()).getAsJsonObject().getAsJsonObject("sop");
            assertNotNull(sopSummary);
            assertEquals("default", sopSummary.get("source").getAsString());
            assertEquals(6, sopSummary.get("scenarioCount").getAsInt());
            assertEquals(11, sopSummary.get("dispositionGuidanceCount").getAsInt());
            assertFalse(sopSummary.get("trainingFlowCustomized").getAsBoolean());
            assertEquals(0, sopSummary.get("hiddenLabCount").getAsInt());
            assertEquals(0, sopSummary.get("promotedLabCount").getAsInt());

            // 4. Viewer and Operator cannot POST /sop, DELETE /sop, or POST /sop/reset -> 403
            byte[] validJsonBytes = """
                    {
                      "schemaVersion": "1.0",
                      "packId": "site-alpha-sop",
                      "organizationName": "Port Alpha Security Command",
                      "effectiveDate": "2026-03-01",
                      "revision": "2.0",
                      "scenarios": [
                        {
                          "id": "neutron-snm",
                          "severity": "critical",
                          "title": "Port Alpha Neutron Protocol",
                          "summary": "Immediate gate lockdown and RSO dispatch.",
                          "triggers": ["Neutron alarm"],
                          "steps": ["Hold vehicle at gate.", "Call RSO Ext. 5000."],
                          "doNot": ["Never bulk clear Neutron alarms."]
                        }
                      ]
                    }
                    """.getBytes(StandardCharsets.UTF_8);

            for (String nonAdmin : List.of("viewer1", "operator1")) {
                assertEquals(403, invoke(servlet, "POST", "/sop", nonAdmin, Map.of("filename", "custom.json"),
                        validJsonBytes, Map.of("X-Requested-With", "OSCAR-Viewer", "Content-Type", "application/json")).status);
                assertEquals(403, invoke(servlet, "DELETE", "/sop", nonAdmin, Map.of(), null,
                        Map.of("X-Requested-With", "OSCAR-Viewer")).status);
                assertEquals(403, invoke(servlet, "POST", "/sop/reset", nonAdmin, Map.of(), null,
                        Map.of("X-Requested-With", "OSCAR-Viewer")).status);
            }

            // 5. Cross-origin Admin write without CSRF header rejected -> 403
            Map<String, String> crossOrigin = Map.of(
                    "Origin", "https://evil.example",
                    "Sec-Fetch-Site", "cross-site",
                    "Content-Type", "application/json");
            assertEquals(403, invoke(servlet, "POST", "/sop", "admin", Map.of(), validJsonBytes, crossOrigin).status);
            assertEquals(403, invoke(servlet, "DELETE", "/sop", "admin", Map.of(), null, crossOrigin).status);

            // 6. Admin POST /sop with application/json succeeds and is visible to Viewer
            MockResp jsonUpload = invoke(
                    servlet, "POST", "/sop", "admin",
                    Map.of("fileName", "port-alpha-sop.json"),
                    validJsonBytes,
                    Map.of("X-Requested-With", "OSCAR-Viewer", "Content-Type", "application/json"));
            assertEquals(200, jsonUpload.status);
            JsonObject jsonUpObj = JsonParser.parseString(jsonUpload.bodyString()).getAsJsonObject();
            assertEquals("custom", jsonUpObj.get("source").getAsString());
            assertTrue(jsonUpObj.get("customUploaded").getAsBoolean());
            assertEquals("port-alpha-sop.json", jsonUpObj.get("filename").getAsString());

            MockResp viewerAfterUpload = invoke(servlet, "GET", "/sop", "viewer1", Map.of(), null, Map.of());
            assertEquals(200, viewerAfterUpload.status);
            assertEquals("Port Alpha Security Command",
                    JsonParser.parseString(viewerAfterUpload.bodyString()).getAsJsonObject()
                            .getAsJsonObject("pack").get("organizationName").getAsString());

            // 7. Admin POST /sop with multipart/form-data succeeds
            String boundary = "----OscarSopBoundary987654";
            String multipartPayload = "--" + boundary + "\r\n"
                    + "Content-Disposition: form-data; name=\"file\"; filename=\"multipart-port-sop.json\"\r\n"
                    + "Content-Type: application/json\r\n\r\n"
                    + new String(validJsonBytes, StandardCharsets.UTF_8).replace("Port Alpha Security Command", "Multipart Port Command")
                    + "\r\n--" + boundary + "--\r\n";
            MockResp mpUpload = invoke(
                    servlet, "POST", "/sop", "admin",
                    Map.of(),
                    multipartPayload.getBytes(StandardCharsets.UTF_8),
                    Map.of(
                            "X-Requested-With", "OSCAR-Viewer",
                            "Content-Type", "multipart/form-data; boundary=" + boundary
                    ));
            assertEquals(200, mpUpload.status);
            JsonObject mpObj = JsonParser.parseString(mpUpload.bodyString()).getAsJsonObject();
            assertEquals("multipart-port-sop.json", mpObj.get("filename").getAsString());
            assertEquals("Multipart Port Command",
                    mpObj.getAsJsonObject("pack").get("organizationName").getAsString());

            // 8. Admin XSS upload -> 400; Oversize (>256 KiB) -> 413; active pack preserved
            byte[] xssBytes = new String(validJsonBytes, StandardCharsets.UTF_8)
                    .replace("Hold vehicle at gate.", "<script>alert(1)</script>")
                    .getBytes(StandardCharsets.UTF_8);
            assertEquals(400, invoke(servlet, "POST", "/sop", "admin", Map.of(), xssBytes,
                    Map.of("X-Requested-With", "OSCAR-Viewer", "Content-Type", "application/json")).status);

            byte[] oversized = ("{\"organizationName\":\"Big\",\"notes\":\"" + "X".repeat(SopPackManager.MAX_SOP_BYTES + 64) + "\"}")
                    .getBytes(StandardCharsets.UTF_8);
            assertEquals(413, invoke(servlet, "POST", "/sop", "admin", Map.of(), oversized,
                    Map.of("X-Requested-With", "OSCAR-Viewer", "Content-Type", "application/json")).status);
            assertTrue(manager.getSopPackManager().isCustomActive());

            // 9. Admin DELETE /sop resets to default
            MockResp delResp = invoke(servlet, "DELETE", "/sop", "admin", Map.of(), null,
                    Map.of("X-Requested-With", "OSCAR-Viewer"));
            assertEquals(200, delResp.status);
            JsonObject delObj = JsonParser.parseString(delResp.bodyString()).getAsJsonObject();
            assertEquals("default", delObj.get("source").getAsString());
            assertNotNull(delObj.getAsJsonObject("siteFeatures"));
            assertFalse(manager.getSopPackManager().isCustomActive());

            // 10. Admin re-uploads and resets via POST /sop/reset
            assertEquals(200, invoke(servlet, "POST", "/sop", "admin", Map.of(), validJsonBytes,
                    Map.of("X-Requested-With", "OSCAR-Viewer", "Content-Type", "application/json")).status);
            assertTrue(manager.getSopPackManager().isCustomActive());
            MockResp postReset = invoke(servlet, "POST", "/sop/reset", "admin", Map.of(), null,
                    Map.of("X-Requested-With", "OSCAR-Viewer"));
            assertEquals(200, postReset.status);
            assertNotNull(JsonParser.parseString(postReset.bodyString()).getAsJsonObject().getAsJsonObject("siteFeatures"));
            assertFalse(manager.getSopPackManager().isCustomActive());
        } finally {
            manager.shutdown();
        }
    }

    @Test
    public void sopTrainingFlowEndpointsEnrichSiteFeaturesAndRejectInvalidPayloadsAndReadOnlyWrites() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-ext-sop-tf-servlet-test-");
        Path extDir = tempRoot.resolve("extensions");
        Path mapsArchiveDir = tempRoot.resolve("archive-maps");
        Path emlDir = tempRoot.resolve("eml-plugin");
        Path uffShareDir = Files.createDirectories(tempRoot.resolve("secret-uff-local-dir"));

        ISensorHub hub = buildMockHub(Map.of(
                "admin", List.of("admin"),
                "operator1", List.of("operator"),
                "viewer1", List.of("viewer")
        ));
        var logger = LoggerFactory.getLogger(RuntimeExtensionsServletTest.class);
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        EmlPluginHandler emlHandler = new EmlPluginHandler(hub, logger, cfg, emlDir);

        RuntimeExtensionsManager manager = new RuntimeExtensionsManager(
                hub, cfg, emlHandler, logger, extDir, mapsArchiveDir, () -> {});
        RuntimeExtensionsServlet servlet = new RuntimeExtensionsServlet(hub, manager, logger);

        try {
            // 1. Enable local Cargo UFF share and verify GET /sop reports siteFeatures.cargoUffEnabled=true
            //    to viewer/operator/admin while NEVER leaking localPath or SMB credentials
            manager.getCargoUffManager().updateConfig(
                    true, "local", "", "", uffShareDir.toString(), "", "", null, false, 60, true);

            for (String user : List.of("viewer1", "operator1", "admin")) {
                MockResp sopGet = invoke(servlet, "GET", "/sop", user, Map.of(), null, Map.of());
                assertEquals(200, sopGet.status);
                String body = sopGet.bodyString();
                assertFalse("GET /sop must never leak Cargo UFF filesystem paths",
                        body.contains("secret-uff-local-dir"));
                JsonObject sopJson = JsonParser.parseString(body).getAsJsonObject();
                JsonObject sf = sopJson.getAsJsonObject("siteFeatures");
                assertNotNull(sf);
                assertTrue("Expected siteFeatures.cargoUffEnabled=true for " + user,
                        sf.get("cargoUffEnabled").getAsBoolean());
                assertEquals(1, sf.size());
            }

            // 2. Upload custom SOP with trainingFlow -> 200 with trainingFlowCustomized=true & siteFeatures
            String tfSopJson = """
                    {
                      "schemaVersion": "1.0",
                      "packId": "port-tf-v1",
                      "organizationName": "Oak Ridge Port Training",
                      "scenarios": [
                        {
                          "id": "gamma-point-source",
                          "severity": "high",
                          "title": "Primary Gamma Check",
                          "steps": ["Inspect all 5 frames.", "Check manifest."]
                        }
                      ],
                      "trainingFlow": {
                        "autoHideDisabledFeatures": true,
                        "hiddenLabIds": ["op-5"],
                        "promotedSpecialtyLabIds": ["op-4", "op-5"],
                        "siteNotesByLabId": {
                          "op-2": "Verify NORM manifest before closing."
                        }
                      }
                    }
                    """;
            MockResp uploadResp = invoke(
                    servlet, "POST", "/sop", "admin",
                    Map.of("filename", "port-tf.json"),
                    tfSopJson.getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "OSCAR-Viewer", "Content-Type", "application/json"));
            assertEquals(200, uploadResp.status);
            JsonObject upObj = JsonParser.parseString(uploadResp.bodyString()).getAsJsonObject();
            assertTrue(upObj.get("trainingFlowCustomized").getAsBoolean());
            assertTrue(upObj.getAsJsonObject("siteFeatures").get("cargoUffEnabled").getAsBoolean());
            JsonObject tf = upObj.getAsJsonObject("pack").getAsJsonObject("trainingFlow");
            assertEquals(1, tf.getAsJsonArray("hiddenLabIds").size());
            assertEquals("op-5", tf.getAsJsonArray("hiddenLabIds").get(0).getAsString());
            assertEquals(1, tf.getAsJsonArray("promotedSpecialtyLabIds").size());
            assertEquals("op-4", tf.getAsJsonArray("promotedSpecialtyLabIds").get(0).getAsString());
            assertEquals("Verify NORM manifest before closing.",
                    tf.getAsJsonObject("siteNotesByLabId").get("op-2").getAsString());

            // 3. Admin GET /status reports summary counts
            MockResp statusResp = invoke(servlet, "GET", "/status", "admin", Map.of(), null, Map.of());
            assertEquals(200, statusResp.status);
            JsonObject sopSummary = JsonParser.parseString(statusResp.bodyString()).getAsJsonObject().getAsJsonObject("sop");
            assertTrue(sopSummary.get("trainingFlowCustomized").getAsBoolean());
            assertEquals(1, sopSummary.get("hiddenLabCount").getAsInt());
            assertEquals(1, sopSummary.get("promotedLabCount").getAsInt());

            // 4. Reject XSS in siteNotesByLabId -> 400; invalid labId -> 400; >22 hiddenLabIds -> 400
            String xssNote = tfSopJson.replace("Verify NORM manifest before closing.", "<script>alert(1)</script>");
            assertEquals(400, invoke(servlet, "POST", "/sop", "admin", Map.of(),
                    xssNote.getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "OSCAR-Viewer", "Content-Type", "application/json")).status);

            String badLabId = tfSopJson.replace("\"op-5\"", "\"../evil\"");
            assertEquals(400, invoke(servlet, "POST", "/sop", "admin", Map.of(),
                    badLabId.getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "OSCAR-Viewer", "Content-Type", "application/json")).status);

            StringBuilder tooManyHidden = new StringBuilder("[");
            for (int i = 1; i <= 23; i++) {
                if (i > 1) tooManyHidden.append(',');
                tooManyHidden.append("\"lab-").append(i).append('"');
            }
            tooManyHidden.append(']');
            String overLimit = tfSopJson.replace("[\"op-5\"]", tooManyHidden.toString());
            assertEquals(400, invoke(servlet, "POST", "/sop", "admin", Map.of(),
                    overLimit.getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "OSCAR-Viewer", "Content-Type", "application/json")).status);

            // Active pack remains untouched
            assertEquals("port-tf-v1",
                    ((JsonObject) manager.getSopPackManager().getActiveSop().get("pack")).get("packId").getAsString());

            // 5. Read-only mounted SOP directory returns 409 Conflict on POST /sop and DELETE /sop without leaking paths
            Path sopDir = extDir.resolve("sop");
            boolean posixSupported = sopDir.getFileSystem().supportedFileAttributeViews().contains("posix");
            if (posixSupported && !"root".equals(System.getProperty("user.name"))) {
                Files.setPosixFilePermissions(sopDir.resolve("organization-sop.json"), PosixFilePermissions.fromString("r--r--r--"));
                Files.setPosixFilePermissions(sopDir, PosixFilePermissions.fromString("r-xr-xr-x"));

                MockResp roPost = invoke(servlet, "POST", "/sop", "admin", Map.of(),
                        tfSopJson.getBytes(StandardCharsets.UTF_8),
                        Map.of("X-Requested-With", "OSCAR-Viewer", "Content-Type", "application/json"));
                assertEquals(409, roPost.status);
                assertFalse(roPost.bodyString().contains(extDir.toString()));

                MockResp roDel = invoke(servlet, "DELETE", "/sop", "admin", Map.of(), null,
                        Map.of("X-Requested-With", "OSCAR-Viewer"));
                assertEquals(409, roDel.status);
                assertFalse(roDel.bodyString().contains(extDir.toString()));
                assertTrue(manager.getSopPackManager().isCustomActive());

                // Restore writable permissions for final reset check
                Files.setPosixFilePermissions(sopDir, PosixFilePermissions.fromString("rwx------"));
                Files.setPosixFilePermissions(sopDir.resolve("organization-sop.json"), PosixFilePermissions.fromString("rw-------"));
            }

            // 6. Reset clears custom trainingFlow and preserves siteFeatures
            MockResp delResp = invoke(servlet, "DELETE", "/sop", "admin", Map.of(), null,
                    Map.of("X-Requested-With", "OSCAR-Viewer"));
            assertEquals(200, delResp.status);
            JsonObject delObj = JsonParser.parseString(delResp.bodyString()).getAsJsonObject();
            assertFalse(delObj.get("trainingFlowCustomized").getAsBoolean());
            assertTrue(delObj.getAsJsonObject("siteFeatures").get("cargoUffEnabled").getAsBoolean());
        } finally {
            manager.shutdown();
        }
    }

    static byte[] buildSyntheticPmTilesV3(
            byte tileType,
            int minZoom,
            int maxZoom,
            double minLon,
            double minLat,
            double maxLon,
            double maxLat
    ) {
        byte[] out = new byte[256];
        ByteBuffer le = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        byte[] magic = "PMTiles".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, out, 0, magic.length);
        out[7] = 3; // PMTiles v3
        le.putLong(8, 127L); // rootDirOffset
        le.putLong(16, 32L); // rootDirBytes
        le.putLong(24, 159L); // jsonMetadataOffset
        le.putLong(32, 2L); // jsonMetadataBytes
        le.putLong(40, 161L); // leafDirsOffset
        le.putLong(48, 0L); // leafDirsBytes
        le.putLong(56, 161L); // tileDataOffset
        le.putLong(64, 64L); // tileDataBytes
        le.putLong(72, 42L); // addressedTilesCount
        le.putLong(80, 42L); // tileEntriesCount
        le.putLong(88, 42L); // tileContentsCount
        out[96] = 1; // clustered
        out[97] = 2; // internalCompression = gzip
        out[98] = 2; // tileCompression = gzip
        out[99] = tileType;
        out[100] = (byte) minZoom;
        out[101] = (byte) maxZoom;
        le.putInt(102, (int) Math.round(minLon * 1e7));
        le.putInt(106, (int) Math.round(minLat * 1e7));
        le.putInt(110, (int) Math.round(maxLon * 1e7));
        le.putInt(114, (int) Math.round(maxLat * 1e7));
        out[118] = (byte) ((minZoom + maxZoom) / 2);
        le.putInt(119, (int) Math.round(((minLon + maxLon) / 2.0) * 1e7));
        le.putInt(123, (int) Math.round(((minLat + maxLat) / 2.0) * 1e7));
        return out;
    }

    private static ISensorHub buildMockHub(Map<String, Collection<String>> userRoles) {
        ISecurityManager sm = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> {
                    if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1) {
                        String u = (String) args[0];
                        Collection<String> roles = userRoles.get(u);
                        if (roles == null) {
                            return null;
                        }
                        return (IUserInfo) Proxy.newProxyInstance(
                                IUserInfo.class.getClassLoader(),
                                new Class<?>[]{IUserInfo.class},
                                (up, um, ua) -> switch (um.getName()) {
                                    case "getId" -> u;
                                    case "getRoles" -> roles;
                                    default -> null;
                                }
                        );
                    }
                    return null;
                }
        );
        return (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSecurityManager" -> sm;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == (args != null && args.length > 0 ? args[0] : null);
                    case "toString" -> "MockSensorHub";
                    default -> null;
                }
        );
    }

    private static final class MockResp {
        int status = 200;
        final Map<String, String> headers = new LinkedHashMap<>();
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        final StringWriter writerBuf = new StringWriter();

        String bodyString() {
            return body.size() > 0
                    ? body.toString(StandardCharsets.UTF_8)
                    : writerBuf.toString();
        }
    }

    private static MockResp invoke(
            RuntimeExtensionsServlet servlet,
            String httpMethod,
            String pathInfo,
            String username,
            Map<String, String> params,
            byte[] requestBytes,
            Map<String, String> reqHeaders
    ) throws Exception {
        byte[] payload = requestBytes == null ? new byte[0] : requestBytes;
        ByteArrayInputStream bais = new ByteArrayInputStream(payload);
        ServletInputStream sis = new ServletInputStream() {
            @Override public boolean isFinished() { return bais.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener(ReadListener readListener) {}
            @Override public int read() { return bais.read(); }
            @Override public int read(byte[] b, int off, int len) { return bais.read(b, off, len); }
        };

        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMethod" -> httpMethod;
                    case "getPathInfo" -> pathInfo;
                    case "getContextPath" -> "/sensorhub";
                    case "getServletPath" -> "/oscar/extensions";
                    case "getRemoteUser" -> username;
                    case "getUserPrincipal" -> username == null ? null : (Principal) () -> username;
                    case "getParameter" -> params.get((String) args[0]);
                    case "getContentType" -> {
                        for (var e : reqHeaders.entrySet()) {
                            if (e.getKey().equalsIgnoreCase("Content-Type")) {
                                yield e.getValue();
                            }
                        }
                        yield null;
                    }
                    case "getContentLengthLong" -> (long) payload.length;
                    case "getHeader" -> {
                        String k = (String) args[0];
                        for (var e : reqHeaders.entrySet()) {
                            if (e.getKey().equalsIgnoreCase(k)) {
                                yield e.getValue();
                            }
                        }
                        yield null;
                    }
                    case "getInputStream" -> sis;
                    default -> null;
                }
        );

        MockResp out = new MockResp();
        ServletOutputStream sos = new ServletOutputStream() {
            @Override public boolean isReady() { return true; }
            @Override public void setWriteListener(WriteListener writeListener) {}
            @Override public void write(int b) { out.body.write(b); }
            @Override public void write(byte[] b, int off, int len) { out.body.write(b, off, len); }
        };
        PrintWriter pw = new PrintWriter(out.writerBuf);

        HttpServletResponse resp = (HttpServletResponse) Proxy.newProxyInstance(
                HttpServletResponse.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "setStatus" -> out.status = (Integer) args[0];
                        case "sendError" -> out.status = (Integer) args[0];
                        case "setHeader" -> out.headers.put((String) args[0], (String) args[1]);
                        case "setContentType" -> out.headers.put("Content-Type", (String) args[0]);
                        case "setContentLength" -> out.headers.put("Content-Length", String.valueOf(args[0]));
                        case "getOutputStream" -> { return sos; }
                        case "getWriter" -> { return pw; }
                    }
                    return null;
                }
        );

        if ("GET".equals(httpMethod)) {
            servlet.doGet(req, resp);
        } else if ("POST".equals(httpMethod)) {
            servlet.doPost(req, resp);
        } else if ("DELETE".equals(httpMethod)) {
            servlet.doDelete(req, resp);
        } else if ("HEAD".equals(httpMethod)) {
            servlet.doHead(req, resp);
        }
        return out;
    }
}
