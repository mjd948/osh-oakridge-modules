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
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthEvaluator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.impl.utils.rad.eml.EmlLoadedRuntime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

/**
 * Comprehensive tests for Runtime Extension Domain #8 ({@link DiagnosticsExtensionManager}):
 * built-in defaults, starter template/export parity, strict JSON validation, live hot-reload into
 * {@link SubsystemHealthManager}, upgrade-safe persistence, dynamically compiled SPI {@code .jar}
 * plugins, hybrid {@code .zip} bundles, zip-slip protection, and unsigned JAR kill-switch policy.
 */
public class DiagnosticsExtensionManagerTest {

    private static final Logger LOG = LoggerFactory.getLogger(DiagnosticsExtensionManagerTest.class);
    private static final Instant FIXED_NOW = Instant.parse("2026-12-04T12:00:00Z");

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @After
    public void clearSecurityProperties() {
        System.clearProperty(EmlLoadedRuntime.PROP_DISABLE_UNSIGNED_JARS);
        System.clearProperty(EmlLoadedRuntime.PROP_ALLOWED_EXTENSION_SHA256);
    }

    @Test
    public void defaultStatusTemplateAndExportMatchBuiltinCatalog() throws Exception {
        Path root = tempFolder.newFolder("diag-default").toPath();
        DiagnosticsExtensionManager mgr = new DiagnosticsExtensionManager(root.resolve("ext/diagnostics"), LOG);
        SubsystemHealthManager shm = createHealthManager(root.resolve("state"));
        mgr.bindHealthManager(shm);

        try {
            Map<String, Object> status = mgr.getStatus();
            assertEquals("builtin", status.get("activeSource"));
            assertEquals(Boolean.FALSE, status.get("customActive"));
            assertEquals("builtin", status.get("packageKind"));
            assertEquals(20, status.get("builtinRuleCount"));
            assertEquals(0, status.get("customRuleCount"));
            assertEquals(20, status.get("totalRuleCount"));
            assertEquals(0, status.get("disabledRuleCount"));
            assertEquals(0, status.get("parameterOverrideCount"));
            assertEquals(6, status.get("builtinAdvisorCount"));
            assertEquals(0, status.get("customAdvisorCount"));
            assertEquals(6, status.get("totalAdvisorCount"));
            assertNull(status.get("loadedAt"));
            assertEquals("", status.get("lastError"));

            // Starter template must be valid org.oscar.diagnostics-pack v1 JSON using exact built-in parameter keys
            // and include a complete read-only activeRuleCatalog covering all 20 built-in rules
            String templateJson = mgr.buildStarterTemplateJson();
            JsonObject tplObj = JsonParser.parseString(templateJson).getAsJsonObject();
            assertEquals(DiagnosticsExtensionManager.SCHEMA, tplObj.get("schema").getAsString());
            assertEquals(1, tplObj.get("version").getAsInt());
            assertTrue(tplObj.get("usageNote").getAsString().contains("activeRuleCatalog"));
            JsonObject tplOverrides = tplObj.getAsJsonObject("ruleParameterOverrides");
            assertNotNull(tplOverrides);
            assertEquals(
                    20.0,
                    tplOverrides.getAsJsonObject(BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL)
                            .get("diurnalAmplitudeThresholdPct").getAsDouble(),
                    0.0001
            );
            JsonArray tplCatalog = tplObj.getAsJsonArray("activeRuleCatalog");
            assertNotNull("Starter template must include activeRuleCatalog", tplCatalog);
            assertEquals(20, tplCatalog.size());
            JsonObject tplSeasonal = findCatalogEntry(tplCatalog, BuiltinSubsystemAssessmentRules.RULE_GAMMA_SEASONAL);
            assertNotNull("Starter template activeRuleCatalog must include Rule #20 (seasonal-and-yoy)", tplSeasonal);
            assertEquals("DIAG-GAMMA-SEASONAL", tplSeasonal.get("targetDtc").getAsString());
            assertTrue(tplSeasonal.get("enabled").getAsBoolean());
            assertEquals(6, tplSeasonal.getAsJsonArray("parameters").size());

            // Export must remain delta-only in ruleParameterOverrides ({} on defaults) while exposing all 20
            // active rules + bounds in activeRuleCatalog, and must be directly re-uploadable verbatim
            String exportJson = mgr.exportActivePackJson();
            JsonObject expObj = JsonParser.parseString(exportJson).getAsJsonObject();
            assertEquals(DiagnosticsExtensionManager.SCHEMA, expObj.get("schema").getAsString());
            assertEquals(1, expObj.get("version").getAsInt());
            assertTrue(expObj.get("disabledRuleIds").isJsonArray());
            assertTrue(expObj.get("ruleParameterOverrides").isJsonObject());
            assertEquals("Default export ruleParameterOverrides must stay pure delta (empty)",
                    0, expObj.getAsJsonObject("ruleParameterOverrides").size());
            JsonArray expCatalog = expObj.getAsJsonArray("activeRuleCatalog");
            assertNotNull("Exported pack must include activeRuleCatalog", expCatalog);
            assertEquals(20, expCatalog.size());
            JsonObject expSeasonal = findCatalogEntry(expCatalog, BuiltinSubsystemAssessmentRules.RULE_GAMMA_SEASONAL);
            assertNotNull(expSeasonal);
            assertEquals(6, expSeasonal.getAsJsonArray("parameters").size());

            // Uploading both the starter template and exported pack verbatim (with activeRuleCatalog) must succeed
            Path tplFile = root.resolve("oscar-diagnostics-pack-template.json");
            Files.writeString(tplFile, templateJson, StandardCharsets.UTF_8);
            Map<String, Object> afterTpl = mgr.installFromFile("oscar-diagnostics-pack-template.json", tplFile);
            assertEquals(Boolean.TRUE, afterTpl.get("customActive"));
            assertEquals("json-pack", afterTpl.get("packageKind"));
            assertNotNull(afterTpl.get("loadedAt"));

            Path expFile = root.resolve("oscar-diagnostics-pack-export.json");
            Files.writeString(expFile, exportJson, StandardCharsets.UTF_8);
            Map<String, Object> afterExp = mgr.installFromFile("oscar-diagnostics-pack-export.json", expFile);
            assertEquals(Boolean.TRUE, afterExp.get("customActive"));
            assertEquals(0, afterExp.get("parameterOverrideCount"));

            mgr.resetToDefault();
            assertEquals(Boolean.FALSE, mgr.getStatus().get("customActive"));
        } finally {
            mgr.shutdown();
        }
    }

    @Test
    public void jsonPackHotReloadsHealthManagerPersistsAcrossRestartAndResetsCleanly() throws Exception {
        Path root = tempFolder.newFolder("diag-json-lifecycle").toPath();
        Path extDir = root.resolve("ext/diagnostics");
        Path stateDir = root.resolve("state");

        DiagnosticsExtensionManager mgr = new DiagnosticsExtensionManager(extDir, LOG);
        SubsystemHealthManager shm = createHealthManager(stateDir);
        mgr.bindHealthManager(shm);

        try {
            // Seed a lane with ~15% diurnal gamma swing (below default 20%, above 12% override)
            seedDiurnalLane(shm, "lane-15pct", "Lane-15", "RAPISCAN_RPM", 100.0, 110.0);
            SubsystemHealthEvaluator.EvaluationResult baselineEval = shm.evaluateNow();
            assertNull("15% swing must not trigger at default 20% diurnal threshold",
                    findIndicator(baselineEval, DtcCode.DIAG_GAMMA_DIURNAL, "lane-15pct"));

            String packJson = """
                    {
                      "schema": "org.oscar.diagnostics-pack",
                      "version": 1,
                      "packId": "port-coastal-tuning",
                      "packVersion": "2.3.0",
                      "displayName": "Coastal Port Diurnal Tuning",
                      "description": "Tighter diurnal sensitivity and tamper chatter muted during cabinet work.",
                      "disabledRuleIds": [
                        "oscar.builtin.tamper.switch-chatter"
                      ],
                      "ruleParameterOverrides": {
                        "oscar.builtin.gamma.diurnal-oscillation": {
                          "diurnalAmplitudeThresholdPct": 12.0,
                          "minConsecutiveDays": 2
                        }
                      }
                    }
                    """;
            Path packFile = root.resolve("coastal-tuning.json");
            Files.writeString(packFile, packJson, StandardCharsets.UTF_8);

            Map<String, Object> status = mgr.installFromFile("coastal-tuning.json", packFile);
            assertEquals("custom", status.get("activeSource"));
            assertEquals(Boolean.TRUE, status.get("customActive"));
            assertEquals("json-pack", status.get("packageKind"));
            assertEquals("coastal-tuning.json", status.get("fileName"));
            assertEquals("port-coastal-tuning", status.get("packId"));
            assertEquals("2.3.0", status.get("packVersion"));
            assertEquals("Coastal Port Diurnal Tuning", status.get("displayName"));
            assertEquals(20, status.get("builtinRuleCount"));
            assertEquals(0, status.get("customRuleCount"));
            assertEquals(20, status.get("totalRuleCount"));
            assertEquals(1, status.get("disabledRuleCount"));
            assertEquals(List.of(BuiltinSubsystemAssessmentRules.RULE_TAMPER_FLAP), status.get("disabledRuleIds"));
            assertEquals(2, status.get("parameterOverrideCount"));
            assertEquals(List.of(BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL), status.get("overriddenRuleIds"));
            assertNotNull(status.get("loadedAt"));
            assertEquals("", status.get("lastError"));

            // Immediately reflected in GET /diagnostics/rules descriptor payload
            Map<String, Object> diurnalDesc = findRuleDescriptor(shm, BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL);
            assertEquals(Boolean.TRUE, diurnalDesc.get("builtIn"));
            assertEquals("builtin", diurnalDesc.get("source"));
            assertEquals(Boolean.TRUE, diurnalDesc.get("enabled"));
            assertEquals(12.0, findParamEffectiveValue(diurnalDesc, "diurnalAmplitudeThresholdPct"), 0.001);
            assertEquals(2.0, findParamEffectiveValue(diurnalDesc, "minConsecutiveDays"), 0.001);

            Map<String, Object> tamperDesc = findRuleDescriptor(shm, BuiltinSubsystemAssessmentRules.RULE_TAMPER_FLAP);
            assertEquals(Boolean.FALSE, tamperDesc.get("enabled"));

            // Live evaluation immediately honors lowered 12% threshold!
            SubsystemHealthEvaluator.EvaluationResult tunedEval = shm.evaluateNow();
            assertNotNull("Lowered 12% runtime override must trigger DIAG-GAMMA-DIURNAL",
                    findIndicator(tunedEval, DtcCode.DIAG_GAMMA_DIURNAL, "lane-15pct"));

            // Export reflects active delta overrides, disabled rules, and live effective values in activeRuleCatalog
            String activeExportJson = mgr.exportActivePackJson();
            JsonObject exported = JsonParser.parseString(activeExportJson).getAsJsonObject();
            assertEquals("port-coastal-tuning", exported.get("packId").getAsString());
            assertEquals("2.3.0", exported.get("packVersion").getAsString());
            JsonArray expDisabled = exported.getAsJsonArray("disabledRuleIds");
            assertEquals(1, expDisabled.size());
            assertEquals(BuiltinSubsystemAssessmentRules.RULE_TAMPER_FLAP, expDisabled.get(0).getAsString());
            assertEquals(1, exported.getAsJsonObject("ruleParameterOverrides").size());
            assertEquals(12.0, exported.getAsJsonObject("ruleParameterOverrides")
                    .getAsJsonObject(BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL)
                    .get("diurnalAmplitudeThresholdPct").getAsDouble(), 0.001);
            JsonArray activeCatalog = exported.getAsJsonArray("activeRuleCatalog");
            assertEquals(20, activeCatalog.size());
            JsonObject catTamper = findCatalogEntry(activeCatalog, BuiltinSubsystemAssessmentRules.RULE_TAMPER_FLAP);
            assertNotNull(catTamper);
            assertFalse("Disabled rule must show enabled=false in activeRuleCatalog", catTamper.get("enabled").getAsBoolean());
            JsonObject catDiurnal = findCatalogEntry(activeCatalog, BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL);
            assertNotNull(catDiurnal);
            assertTrue(catDiurnal.get("enabled").getAsBoolean());
            JsonObject catDiurnalParam = findCatalogParam(catDiurnal, "diurnalAmplitudeThresholdPct");
            assertNotNull(catDiurnalParam);
            assertEquals(20.0, catDiurnalParam.get("defaultValue").getAsDouble(), 0.001);
            assertEquals(12.0, catDiurnalParam.get("effectiveValue").getAsDouble(), 0.001);
            assertEquals(5.0, catDiurnalParam.get("minValue").getAsDouble(), 0.001);
            assertEquals(80.0, catDiurnalParam.get("maxValue").getAsDouble(), 0.001);

            // Re-uploading the exported active JSON verbatim must preserve overrides and disabled rules cleanly
            Path reuploadFile = root.resolve("reupload-coastal.json");
            Files.writeString(reuploadFile, activeExportJson, StandardCharsets.UTF_8);
            Map<String, Object> afterReupload = mgr.installFromFile("reupload-coastal.json", reuploadFile);
            assertEquals(1, afterReupload.get("disabledRuleCount"));
            assertEquals(2, afterReupload.get("parameterOverrideCount"));

            // Simulate OSCAR restart / upgrade: brand-new manager & healthManager on same extensions dir
            mgr.shutdown();
            DiagnosticsExtensionManager restartedMgr = new DiagnosticsExtensionManager(extDir, LOG);
            SubsystemHealthManager restartedShm = createHealthManager(root.resolve("state-restarted"));
            restartedMgr.bindHealthManager(restartedShm);
            restartedMgr.restoreActiveOnStartup();
            try {
                Map<String, Object> restoredStatus = restartedMgr.getStatus();
                assertEquals(Boolean.TRUE, restoredStatus.get("customActive"));
                assertEquals("port-coastal-tuning", restoredStatus.get("packId"));
                assertEquals(12.0, findParamEffectiveValue(
                        findRuleDescriptor(restartedShm, BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL),
                        "diurnalAmplitudeThresholdPct"), 0.001);
                assertEquals(Boolean.FALSE,
                        findRuleDescriptor(restartedShm, BuiltinSubsystemAssessmentRules.RULE_TAMPER_FLAP).get("enabled"));

                // Reset cleanly restores shipped defaults
                Map<String, Object> afterReset = restartedMgr.resetToDefault();
                assertEquals("builtin", afterReset.get("activeSource"));
                assertEquals(Boolean.FALSE, afterReset.get("customActive"));
                assertEquals("builtin", afterReset.get("packageKind"));
                assertEquals(0, afterReset.get("disabledRuleCount"));
                assertEquals(0, afterReset.get("parameterOverrideCount"));
                assertNull(afterReset.get("loadedAt"));

                assertEquals(20.0, findParamEffectiveValue(
                        findRuleDescriptor(restartedShm, BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL),
                        "diurnalAmplitudeThresholdPct"), 0.001);
                assertEquals(Boolean.TRUE,
                        findRuleDescriptor(restartedShm, BuiltinSubsystemAssessmentRules.RULE_TAMPER_FLAP).get("enabled"));
                assertFalse("Persisted .active-file marker must be deleted on reset",
                        Files.exists(extDir.resolve(".active-file")));
            } finally {
                restartedMgr.shutdown();
            }
        } finally {
            mgr.shutdown();
        }
    }

    @Test
    public void rejectsInvalidJsonPacksWithoutMutatingActiveState() throws Exception {
        Path root = tempFolder.newFolder("diag-invalid-json").toPath();
        DiagnosticsExtensionManager mgr = new DiagnosticsExtensionManager(root.resolve("ext/diagnostics"), LOG);
        SubsystemHealthManager shm = createHealthManager(root.resolve("state"));
        mgr.bindHealthManager(shm);

        try {
            // Activate a known-good baseline pack first so we can verify active state is never mutated on rejection
            Path goodFile = root.resolve("good.json");
            Files.writeString(goodFile, """
                    {
                      "schema": "org.oscar.diagnostics-pack",
                      "version": 1,
                      "packId": "known-good",
                      "ruleParameterOverrides": {
                        "oscar.builtin.gamma.diurnal-oscillation": {
                          "diurnalAmplitudeThresholdPct": 15.0
                        }
                      }
                    }
                    """, StandardCharsets.UTF_8);
            mgr.installFromFile("good.json", goodFile);
            assertEquals("known-good", mgr.getStatus().get("packId"));

            List<String[]> invalidCases = List.of(
                    new String[]{"malformed.json", "{not valid json"},
                    new String[]{"wrong-schema.json", "{\"schema\":\"org.other.pack\",\"version\":1}"},
                    new String[]{"wrong-version.json", "{\"schema\":\"org.oscar.diagnostics-pack\",\"version\":2}"},
                    new String[]{"string-version.json", "{\"schema\":\"org.oscar.diagnostics-pack\",\"version\":\"1\"}"},
                    new String[]{"non-string-disabled.json", "{\"schema\":\"org.oscar.diagnostics-pack\",\"version\":1,\"disabledRuleIds\":[123]}"},
                    new String[]{"blank-disabled.json", "{\"schema\":\"org.oscar.diagnostics-pack\",\"version\":1,\"disabledRuleIds\":[\"  \"]}"},
                    new String[]{"unknown-rule.json", "{\"schema\":\"org.oscar.diagnostics-pack\",\"version\":1,\"ruleParameterOverrides\":{\"nonexistent.rule.id\":{\"foo\":1.0}}}"},
                    new String[]{"unknown-param.json", "{\"schema\":\"org.oscar.diagnostics-pack\",\"version\":1,\"ruleParameterOverrides\":{\"oscar.builtin.gamma.diurnal-oscillation\":{\"unknownParam\":12.0}}}"},
                    new String[]{"string-value.json", "{\"schema\":\"org.oscar.diagnostics-pack\",\"version\":1,\"ruleParameterOverrides\":{\"oscar.builtin.gamma.diurnal-oscillation\":{\"diurnalAmplitudeThresholdPct\":\"12.0\"}}}"},
                    new String[]{"bool-value.json", "{\"schema\":\"org.oscar.diagnostics-pack\",\"version\":1,\"ruleParameterOverrides\":{\"oscar.builtin.gamma.diurnal-oscillation\":{\"diurnalAmplitudeThresholdPct\":true}}}"},
                    new String[]{"below-min.json", "{\"schema\":\"org.oscar.diagnostics-pack\",\"version\":1,\"ruleParameterOverrides\":{\"oscar.builtin.gamma.diurnal-oscillation\":{\"diurnalAmplitudeThresholdPct\":1.0}}}"},
                    new String[]{"above-max.json", "{\"schema\":\"org.oscar.diagnostics-pack\",\"version\":1,\"ruleParameterOverrides\":{\"oscar.builtin.gamma.diurnal-oscillation\":{\"diurnalAmplitudeThresholdPct\":99.0}}}"},
                    new String[]{"fractional-int.json", "{\"schema\":\"org.oscar.diagnostics-pack\",\"version\":1,\"ruleParameterOverrides\":{\"oscar.builtin.gamma.diurnal-oscillation\":{\"minConsecutiveDays\":2.5}}}"}
            );

            for (String[] tc : invalidCases) {
                Path badFile = root.resolve(tc[0]);
                Files.writeString(badFile, tc[1], StandardCharsets.UTF_8);
                assertThrows("Expected IllegalArgumentException for " + tc[0],
                        IllegalArgumentException.class,
                        () -> mgr.installFromFile(tc[0], badFile));

                // Previously active good pack must remain intact!
                Map<String, Object> stillActive = mgr.getStatus();
                assertEquals("Active pack must remain unchanged after rejecting " + tc[0],
                        "known-good", stillActive.get("packId"));
                assertEquals(Boolean.TRUE, stillActive.get("customActive"));
                assertEquals(15.0, findParamEffectiveValue(
                        findRuleDescriptor(shm, BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL),
                        "diurnalAmplitudeThresholdPct"), 0.001);
            }
        } finally {
            mgr.shutdown();
        }
    }

    @Test
    public void dynamicallyCompiledSpiJarHotLoadsCustomRuleAndAdvisorAndUnloadsOnReset() throws Exception {
        Path root = tempFolder.newFolder("diag-spi-jar").toPath();
        Path extDir = root.resolve("ext/diagnostics");
        DiagnosticsExtensionManager mgr = new DiagnosticsExtensionManager(extDir, LOG);
        SubsystemHealthManager shm = createHealthManager(root.resolve("state"));
        mgr.bindHealthManager(shm);

        try {
            // 1. Empty JAR (no SPI providers, no diagnostics-rules.json) must be rejected cleanly
            Path emptyJar = root.resolve("empty-plugin.jar");
            buildEmptyJar(emptyJar);
            assertThrows(IllegalArgumentException.class, () -> mgr.installFromFile("empty-plugin.jar", emptyJar));
            assertEquals(Boolean.FALSE, mgr.getStatus().get("customActive"));

            // 2. Compile a real SPI JAR containing 1 custom SubsystemAssessmentRule + 1 custom EquipmentDiagnosticAdvisor
            //    PLUS a bundled diagnostics-rules.json overriding the custom rule's own parameter!
            String bundledRulesJson = """
                    {
                      "schema": "org.oscar.diagnostics-pack",
                      "version": 1,
                      "packId": "acme-portal-spi-pack",
                      "packVersion": "1.4.0",
                      "displayName": "Acme Portal Custom Diagnostics SPI",
                      "ruleParameterOverrides": {
                        "acme.ext.gamma.custom-diurnal": {
                          "customSwingPct": 11.5
                        }
                      }
                    }
                    """;
            Path spiJar = buildCompiledDiagnosticsSpiJar(root.resolve("spi-build"), "acme-diagnostics-spi.jar", bundledRulesJson);

            Map<String, Object> status = mgr.installFromFile("acme-diagnostics-spi.jar", spiJar);
            assertEquals("custom", status.get("activeSource"));
            assertEquals(Boolean.TRUE, status.get("customActive"));
            assertEquals("spi-jar", status.get("packageKind"));
            assertEquals("acme-portal-spi-pack", status.get("packId"));
            assertEquals("1.4.0", status.get("packVersion"));
            assertEquals(20, status.get("builtinRuleCount"));
            assertEquals(1, status.get("customRuleCount"));
            assertEquals(21, status.get("totalRuleCount"));
            assertEquals(List.of("acme.ext.gamma.custom-diurnal"), status.get("customRuleIds"));
            assertEquals(6, status.get("builtinAdvisorCount"));
            assertEquals(1, status.get("customAdvisorCount"));
            assertEquals(7, status.get("totalAdvisorCount"));
            assertEquals(List.of("acme-custom-portal-advisor"), status.get("customAdvisorIds"));
            assertEquals(1, status.get("parameterOverrideCount"));
            assertEquals(List.of("acme.ext.gamma.custom-diurnal"), status.get("overriddenRuleIds"));

            // Verify SubsystemHealthManager GET /diagnostics/rules marks custom rule builtIn=false, source="extension"
            // and honors bundled diagnostics-rules.json override on custom rule parameter!
            Map<String, Object> customRuleDesc = findRuleDescriptor(shm, "acme.ext.gamma.custom-diurnal");
            assertEquals(Boolean.FALSE, customRuleDesc.get("builtIn"));
            assertEquals("extension", customRuleDesc.get("source"));
            assertEquals(11.5, findParamEffectiveValue(customRuleDesc, "customSwingPct"), 0.001);

            Map<String, Object> builtinRuleDesc = findRuleDescriptor(shm, BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL);
            assertEquals(Boolean.TRUE, builtinRuleDesc.get("builtIn"));
            assertEquals("builtin", builtinRuleDesc.get("source"));

            // Verify SubsystemHealthManager GET /diagnostics/advisors marks custom advisor builtIn=false, source="extension"
            Map<String, Object> customAdvDesc = findAdvisorDescriptor(shm, "acme-custom-portal-advisor");
            assertEquals(Boolean.FALSE, customAdvDesc.get("builtIn"));
            assertEquals("extension", customAdvDesc.get("source"));

            Map<String, Object> builtinAdvDesc = findAdvisorDescriptor(shm, "rapiscan-rpm");
            assertEquals(Boolean.TRUE, builtinAdvDesc.get("builtIn"));
            assertEquals("builtin", builtinAdvDesc.get("source"));

            // Reset cleanly unloads URLClassLoader and restores 20 rules / 6 advisors
            Map<String, Object> afterReset = mgr.resetToDefault();
            assertEquals(Boolean.FALSE, afterReset.get("customActive"));
            assertEquals(20, afterReset.get("totalRuleCount"));
            assertEquals(0, afterReset.get("customRuleCount"));
            assertEquals(6, afterReset.get("totalAdvisorCount"));
            assertEquals(0, afterReset.get("customAdvisorCount"));
            assertEquals(20, shm.getRuleRegistry().rules().size());
            assertEquals(6, shm.getAdvisorRegistry().advisors().size());
        } finally {
            mgr.shutdown();
        }
    }

    @Test
    public void hybridZipLoadsJarAndRulesAndRejectsZipSlipAndKillSwitch() throws Exception {
        Path root = tempFolder.newFolder("diag-hybrid-zip").toPath();
        DiagnosticsExtensionManager mgr = new DiagnosticsExtensionManager(root.resolve("ext/diagnostics"), LOG);
        SubsystemHealthManager shm = createHealthManager(root.resolve("state"));
        mgr.bindHealthManager(shm);

        try {
            Path spiJar = buildCompiledDiagnosticsSpiJar(root.resolve("spi-build"), "plugin-inner.jar", null);
            String rulesJson = """
                    {
                      "schema": "org.oscar.diagnostics-pack",
                      "version": 1,
                      "packId": "hybrid-fleet-bundle",
                      "packVersion": "3.0.0",
                      "displayName": "Hybrid Fleet Diagnostics Bundle",
                      "disabledRuleIds": [
                        "oscar.builtin.gamma.high-fault-repeat"
                      ],
                      "ruleParameterOverrides": {
                        "oscar.builtin.gamma.diurnal-oscillation": {
                          "diurnalAmplitudeThresholdPct": 14.0
                        },
                        "acme.ext.gamma.custom-diurnal": {
                          "customSwingPct": 13.0
                        }
                      }
                    }
                    """;

            Path hybridZip = root.resolve("hybrid-bundle.zip");
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(hybridZip), StandardCharsets.UTF_8)) {
                zos.putNextEntry(new ZipEntry("diagnostics-rules.json"));
                zos.write(rulesJson.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();

                zos.putNextEntry(new ZipEntry("plugins/plugin-inner.jar"));
                zos.write(Files.readAllBytes(spiJar));
                zos.closeEntry();
            }

            Map<String, Object> status = mgr.installFromFile("hybrid-bundle.zip", hybridZip);
            assertEquals(Boolean.TRUE, status.get("customActive"));
            assertEquals("hybrid-zip", status.get("packageKind"));
            assertEquals("hybrid-fleet-bundle", status.get("packId"));
            assertEquals(1, status.get("customRuleCount"));
            assertEquals(21, status.get("totalRuleCount"));
            assertEquals(1, status.get("customAdvisorCount"));
            assertEquals(7, status.get("totalAdvisorCount"));
            assertEquals(1, status.get("disabledRuleCount"));
            assertEquals(2, status.get("parameterOverrideCount"));

            assertEquals(14.0, findParamEffectiveValue(
                    findRuleDescriptor(shm, BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL),
                    "diurnalAmplitudeThresholdPct"), 0.001);
            assertEquals(13.0, findParamEffectiveValue(
                    findRuleDescriptor(shm, "acme.ext.gamma.custom-diurnal"),
                    "customSwingPct"), 0.001);

            // Zip-slip archive MUST be rejected with SecurityException without mutating active state!
            Path zipSlip = root.resolve("evil-zipslip.zip");
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipSlip), StandardCharsets.UTF_8)) {
                zos.putNextEntry(new ZipEntry("../../escape.txt"));
                zos.write("malicious".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
            assertThrows(SecurityException.class, () -> mgr.installFromFile("evil-zipslip.zip", zipSlip));
            assertEquals("hybrid-fleet-bundle", mgr.getStatus().get("packId"));

            // Unsigned JAR kill-switch rejects unsigned JAR/ZIP bytecode but still allows pure JSON packs!
            System.setProperty(EmlLoadedRuntime.PROP_DISABLE_UNSIGNED_JARS, "true");
            assertThrows(SecurityException.class, () -> mgr.installFromFile("plugin-inner.jar", spiJar));
            assertThrows(SecurityException.class, () -> mgr.installFromFile("hybrid-bundle.zip", hybridZip));

            Path pureJson = root.resolve("pure-data-only.json");
            Files.writeString(pureJson, mgr.buildStarterTemplateJson(), StandardCharsets.UTF_8);
            Map<String, Object> jsonAllowed = mgr.installFromFile("pure-data-only.json", pureJson);
            assertEquals(Boolean.TRUE, jsonAllowed.get("customActive"));
            assertEquals("json-pack", jsonAllowed.get("packageKind"));

            mgr.resetToDefault();
            assertEquals(20, shm.getRuleRegistry().rules().size());
            assertEquals(6, shm.getAdvisorRegistry().advisors().size());
        } finally {
            mgr.shutdown();
        }
    }

    // =========================================================================
    // Dynamic Java Compiler Helper for Real SPI JAR Testing
    // =========================================================================

    private static Path buildCompiledDiagnosticsSpiJar(
            Path workDir,
            String jarFileName,
            String optionalRootRulesJson
    ) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull("JDK JavaCompiler must be available for SPI JAR compilation tests", compiler);

        Path srcDir = Files.createDirectories(workDir.resolve("src/com/acme/oscar/diag"));
        Path classesDir = Files.createDirectories(workDir.resolve("classes"));

        String ruleSource = """
                package com.acme.oscar.diag;

                import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
                import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
                import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
                import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
                import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
                import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;
                import java.util.List;

                public final class AcmeCustomDiurnalRule implements SubsystemAssessmentRule {
                    @Override public String ruleId() { return "acme.ext.gamma.custom-diurnal"; }
                    @Override public String version() { return "1.2.0"; }
                    @Override public String displayName() { return "Acme Custom Diurnal Detector"; }
                    @Override public String description() { return "Dynamically loaded custom SPI diurnal detector."; }
                    @Override public DtcCode targetDtc() { return DtcCode.DIAG_GAMMA_DIURNAL; }
                    @Override public int priority() { return 40; }
                    @Override public List<String> supportedFamilies() { return List.of("ACME_RPM"); }
                    @Override public boolean supports(EquipmentProfile profile) {
                        return profile != null && "ACME_RPM".equalsIgnoreCase(profile.equipmentFamily());
                    }
                    @Override public List<RuleParameterDescriptor> parameterDescriptors() {
                        return List.of(RuleParameterDescriptor.ofDouble(
                                "customSwingPct", 16.0, 5.0, 50.0, "%", "Custom diurnal swing threshold"));
                    }
                    @Override public List<TriggeredAssessment> evaluate(AssessmentContext ctx) {
                        return List.of();
                    }
                }
                """;

        String advisorSource = """
                package com.acme.oscar.diag;

                import com.botts.impl.service.oscar.diagnostics.health.advisor.AdvisorGuidance;
                import com.botts.impl.service.oscar.diagnostics.health.advisor.DiagnosticContext;
                import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisor;
                import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
                import java.util.List;
                import java.util.Optional;

                public final class AcmeCustomPortalAdvisor implements EquipmentDiagnosticAdvisor {
                    @Override public String advisorId() { return "acme-custom-portal-advisor"; }
                    @Override public String displayName() { return "Acme Custom Portal Advisor"; }
                    @Override public List<String> supportedFamilies() { return List.of("ACME_RPM"); }
                    @Override public int priority() { return 40; }
                    @Override public boolean supports(EquipmentProfile profile) {
                        return profile != null && "ACME_RPM".equalsIgnoreCase(profile.equipmentFamily());
                    }
                    @Override public Optional<AdvisorGuidance> advise(DiagnosticContext ctx) {
                        return Optional.of(new AdvisorGuidance(
                                advisorId(),
                                "Acme custom impact notice",
                                List.of("Acme sensor drift"),
                                List.of("Inspect Acme detector module"),
                                null,
                                List.of("ACME-DOC-1")
                        ));
                    }
                }
                """;

        Path ruleJava = srcDir.resolve("AcmeCustomDiurnalRule.java");
        Path advJava = srcDir.resolve("AcmeCustomPortalAdvisor.java");
        Files.writeString(ruleJava, ruleSource, StandardCharsets.UTF_8);
        Files.writeString(advJava, advisorSource, StandardCharsets.UTF_8);

        String classpath = System.getProperty("java.class.path");
        try (StandardJavaFileManager fm = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            var units = fm.getJavaFileObjectsFromPaths(List.of(ruleJava, advJava));
            List<String> opts = List.of("-classpath", classpath, "-d", classesDir.toString());
            ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
            boolean ok = compiler.getTask(
                    new java.io.OutputStreamWriter(errBuf, StandardCharsets.UTF_8),
                    fm, null, opts, null, units).call();
            assertTrue("Compilation of test SPI classes failed: " + errBuf.toString(StandardCharsets.UTF_8), ok);
        }

        Path jarPath = workDir.resolve(jarFileName);
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        mf.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_TITLE, "Acme Diagnostics SPI");
        mf.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_VERSION, "1.2.0");

        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarPath), mf)) {
            try (Stream<Path> walk = Files.walk(classesDir)) {
                for (Path p : walk.filter(Files::isRegularFile).toList()) {
                    String rel = classesDir.relativize(p).toString().replace(File.separatorChar, '/');
                    jos.putNextEntry(new JarEntry(rel));
                    jos.write(Files.readAllBytes(p));
                    jos.closeEntry();
                }
            }
            jos.putNextEntry(new JarEntry(
                    "META-INF/services/com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule"));
            jos.write("com.acme.oscar.diag.AcmeCustomDiurnalRule\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();

            jos.putNextEntry(new JarEntry(
                    "META-INF/services/com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisor"));
            jos.write("com.acme.oscar.diag.AcmeCustomPortalAdvisor\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();

            if (optionalRootRulesJson != null) {
                jos.putNextEntry(new JarEntry(DiagnosticsExtensionManager.BUNDLED_RULES_FILE_NAME));
                jos.write(optionalRootRulesJson.getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
        }
        return jarPath;
    }

    private static void buildEmptyJar(Path jarPath) throws IOException {
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarPath), mf)) {
            jos.putNextEntry(new JarEntry("README.txt"));
            jos.write("Not a diagnostics plugin\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
    }

    private static SubsystemHealthManager createHealthManager(Path stateDir) throws IOException {
        Clock clock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        SubsystemDiagnosticsConfig cfg = new SubsystemDiagnosticsConfig();
        cfg.backfillEnabled = false;
        return new SubsystemHealthManager(
                null,
                new OSCARServiceConfig(),
                cfg,
                stateDir,
                new HostHealthStatusInspector(stateDir.resolve("missing-host.json"), clock),
                new UpsStatusInspector(stateDir.resolve("missing-ups.json"), clock),
                new GatewayTlsCertInspector(stateDir.resolve("missing-cert.pem"), clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LOG,
                null
        );
    }

    private static void seedDiurnalLane(
            SubsystemHealthManager shm,
            String uid,
            String label,
            String family,
            double baseGamma,
            double peakGamma
    ) {
        long endHour = FIXED_NOW.getEpochSecond();
        double delta = peakGamma - baseGamma;
        for (int h = 120; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            int hr = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();
            boolean afternoon = (hr >= 14 && hr <= 17);
            double g = afternoon ? peakGamma : baseGamma;
            double baseCh = baseGamma / 4.0;
            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = ts;
            r.bucketHourUtc = SubsystemHealthModels.hourIso(ts);
            r.laneUid = uid;
            r.laneLabel = label;
            r.equipmentFamily = family;
            r.gammaSampleCount = 3600;
            r.gammaBgMean = g;
            r.gammaBgP50 = g;
            r.gammaBgP95 = g * 1.03;
            r.gammaBgMin = g * 0.97;
            r.gammaBgMax = g * 1.04;
            r.gammaFanoRatio = 1.05;
            r.gammaChannelMeans = afternoon
                    ? new double[]{baseCh, baseCh + delta / 2.0, baseCh, baseCh + delta / 2.0}
                    : new double[]{baseCh, baseCh, baseCh, baseCh};
            r.neutronSampleCount = 3600;
            r.neutronBgMean = 1.4;
            shm.ingestLaneHourRollup(r);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> findRuleDescriptor(SubsystemHealthManager shm, String ruleId) {
        List<Map<String, Object>> rules = (List<Map<String, Object>>) shm.getRulesPayload().get("rules");
        return rules.stream()
                .filter(r -> ruleId.equals(r.get("ruleId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing rule descriptor: " + ruleId));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> findAdvisorDescriptor(SubsystemHealthManager shm, String advisorId) {
        List<Map<String, Object>> advisors = (List<Map<String, Object>>) shm.getAdvisorsPayload().get("advisors");
        return advisors.stream()
                .filter(a -> advisorId.equals(a.get("advisorId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing advisor descriptor: " + advisorId));
    }

    @SuppressWarnings("unchecked")
    private static double findParamEffectiveValue(Map<String, Object> ruleDesc, String paramName) {
        List<Map<String, Object>> params = (List<Map<String, Object>>) ruleDesc.get("parameters");
        return params.stream()
                .filter(p -> paramName.equals(p.get("name")))
                .findFirst()
                .map(p -> ((Number) p.get("effectiveValue")).doubleValue())
                .orElseThrow(() -> new AssertionError("Missing parameter " + paramName + " on " + ruleDesc.get("ruleId")));
    }

    private static DiagnosticIndicator findIndicator(
            SubsystemHealthEvaluator.EvaluationResult res,
            DtcCode code,
            String targetUid
    ) {
        for (DiagnosticIndicator ind : res.indicators()) {
            if (code.code().equals(ind.dtcCode) && targetUid.equals(ind.targetUid)) {
                return ind;
            }
        }
        return null;
    }

    private static JsonObject findCatalogEntry(JsonArray catalog, String ruleId) {
        for (int i = 0; i < catalog.size(); i++) {
            JsonObject obj = catalog.get(i).getAsJsonObject();
            if (ruleId.equals(obj.get("ruleId").getAsString())) {
                return obj;
            }
        }
        return null;
    }

    private static JsonObject findCatalogParam(JsonObject ruleEntry, String paramName) {
        JsonArray params = ruleEntry.getAsJsonArray("parameters");
        for (int i = 0; i < params.size(); i++) {
            JsonObject p = params.get(i).getAsJsonObject();
            if (paramName.equals(p.get("name").getAsString())) {
                return p;
            }
        }
        return null;
    }
}
