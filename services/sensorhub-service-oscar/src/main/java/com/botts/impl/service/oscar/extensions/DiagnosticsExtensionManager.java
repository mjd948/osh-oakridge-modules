/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.extensions;

import com.botts.impl.service.oscar.diagnostics.health.SubsystemDiagnosticsConfig;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisor;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRegistry;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.eml.EmlPluginHandler;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.sensorhub.impl.utils.rad.eml.EmlArchiveExtractor;
import org.sensorhub.impl.utils.rad.eml.EmlLoadedRuntime;
import org.slf4j.Logger;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Manages upgrade-safe Runtime Extension Domain #8 ({@code diagnostics} — Predictive Maintenance
 * Rules &amp; Advisors) persisted under {@code <extensionsRoot>/diagnostics/}
 * ({@code /var/lib/oscar/extensions/diagnostics/} in Docker).
 *
 * <p>Supports three hot-swappable package formats with zero downtime and 1-click reset to shipped defaults:
 * <ul>
 *   <li>{@code .json} ({@code packageKind = "json-pack"}, max 1 MiB): schema
 *       {@code "org.oscar.diagnostics-pack"} v1 overriding rule parameters and/or disabling rules.</li>
 *   <li>{@code .jar} ({@code packageKind = "spi-jar"}, max 32 MiB): isolated {@link URLClassLoader}
 *       loading custom {@link SubsystemAssessmentRule} and/or {@link EquipmentDiagnosticAdvisor} SPI
 *       plugins via {@link ServiceLoader}, plus an optional root {@code diagnostics-rules.json}.</li>
 *   <li>{@code .zip} ({@code packageKind = "hybrid-zip"}, max 32 MiB): bundle combining
 *       {@code diagnostics-rules.json} and/or SPI plugin {@code .jar} archive(s) with zip-slip and
 *       zip-bomb protection.</li>
 * </ul>
 */
public final class DiagnosticsExtensionManager {

    public static final String SCHEMA = "org.oscar.diagnostics-pack";
    public static final int SCHEMA_VERSION = 1;
    public static final String BUNDLED_RULES_FILE_NAME = "diagnostics-rules.json";
    public static final long MAX_JSON_BYTES = 1L * 1024L * 1024L;
    public static final long MAX_ARCHIVE_BYTES = 32L * 1024L * 1024L;

    public static final String KIND_BUILTIN = "builtin";
    public static final String KIND_JSON_PACK = "json-pack";
    public static final String KIND_SPI_JAR = "spi-jar";
    public static final String KIND_HYBRID_ZIP = "hybrid-zip";

    private static final int MAX_ZIP_ENTRIES = 2_048;
    private static final long MAX_ZIP_UNPACKED_BYTES = 64L * 1024L * 1024L;
    private static final String ACTIVE_MARKER = ".active-file";
    private static final int MAX_PACK_ID_LEN = 128;
    private static final int MAX_PACK_VERSION_LEN = 64;
    private static final int MAX_DISPLAY_NAME_LEN = 128;
    private static final int MAX_DESCRIPTION_LEN = 512;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final AtomicLong STAGING_SEQ = new AtomicLong();

    private record ParsedRulesPack(
            String packId,
            String packVersion,
            String displayName,
            String description,
            Set<String> disabledRuleIds,
            Map<String, Map<String, Double>> ruleParameterOverrides
    ) {}

    private record ActiveDiagnosticsExtension(
            String packageKind,
            String fileName,
            String sha256,
            String packId,
            String packVersion,
            String displayName,
            String description,
            SubsystemAssessmentRegistry ruleRegistry,
            EquipmentDiagnosticAdvisorRegistry advisorRegistry,
            Set<String> disabledRuleIds,
            Map<String, Map<String, Double>> ruleParameterOverrides,
            List<String> customRuleIds,
            List<String> customAdvisorIds,
            String loadedAt,
            URLClassLoader classLoader,
            Path runtimeStagingDir
    ) implements AutoCloseable {
        @Override
        public void close() {
            if (classLoader != null) {
                try {
                    classLoader.close();
                } catch (IOException ignored) {
                }
            }
            if (runtimeStagingDir != null) {
                EmlArchiveExtractor.deleteRecursivelyQuietly(runtimeStagingDir);
            }
        }
    }

    private final Path storageDir;
    private final Logger logger;
    private final Object lock = new Object();

    private volatile SubsystemHealthManager healthManager;
    private volatile ActiveDiagnosticsExtension activeExtension;
    private volatile String lastError = "";

    public DiagnosticsExtensionManager(Path storageDir, Logger logger) {
        this.storageDir = storageDir.toAbsolutePath().normalize();
        this.logger = logger;
        try {
            EmlArchiveExtractor.ensurePrivateDirectory(this.storageDir);
        } catch (IOException e) {
            logger.warn("Unable to initialize diagnostics extension storage directory {}: {}",
                    this.storageDir, e.getMessage());
        }
    }

    public static boolean isSupportedUploadName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return false;
        }
        String lower = fileName.trim().toLowerCase(Locale.ROOT);
        return lower.endsWith(".json") || lower.endsWith(".jar") || lower.endsWith(".zip");
    }

    public static long maxUploadBytesForName(String fileName) {
        if (fileName != null && fileName.trim().toLowerCase(Locale.ROOT).endsWith(".json")) {
            return MAX_JSON_BYTES;
        }
        return MAX_ARCHIVE_BYTES;
    }

    public Path getStorageDir() {
        return storageDir;
    }

    /**
     * Binds the live {@link SubsystemHealthManager} so startup restore, uploads, and resets
     * hot-swap Layer 1 assessment rules, Layer 2 advisors, and parameter overrides atomically.
     */
    public void bindHealthManager(SubsystemHealthManager healthManager) {
        synchronized (lock) {
            this.healthManager = healthManager;
            ActiveDiagnosticsExtension current = this.activeExtension;
            if (healthManager != null && current != null) {
                applyToHealthManager(healthManager, current);
            }
        }
    }

    /**
     * Restores any persisted custom diagnostics pack/plugin from {@code extensions/diagnostics/.active-file}.
     * Safe and idempotent to invoke both during early extension startup and again once
     * {@link SubsystemHealthManager} has been initialized.
     */
    public void restoreActiveOnStartup() {
        synchronized (lock) {
            String rawActiveName = readMarker(storageDir.resolve(ACTIVE_MARKER));
            if (rawActiveName == null) {
                return;
            }
            String safeName = EmlPluginHandler.sanitizeOrNull(rawActiveName);
            if (safeName == null || !isSupportedUploadName(safeName)) {
                logger.warn("Ignoring invalid persisted diagnostics extension marker '{}' in {}", rawActiveName, storageDir);
                this.lastError = "Invalid persisted diagnostics extension marker";
                return;
            }
            Path file = storageDir.resolve(safeName);
            if (!Files.isRegularFile(file)) {
                logger.warn("Persisted custom diagnostics extension '{}' missing from {}; keeping built-in defaults",
                        safeName, storageDir);
                return;
            }
            try {
                String sha256 = sha256Hex(file);
                ActiveDiagnosticsExtension existing = this.activeExtension;
                if (existing != null
                        && safeName.equals(existing.fileName())
                        && sha256.equals(existing.sha256())) {
                    if (this.healthManager != null) {
                        applyToHealthManager(this.healthManager, existing);
                    }
                    return;
                }

                ActiveDiagnosticsExtension restored = loadAndValidatePackage(safeName, file, sha256);
                ActiveDiagnosticsExtension retired = this.activeExtension;
                this.activeExtension = restored;
                this.lastError = "";
                if (this.healthManager != null) {
                    applyToHealthManager(this.healthManager, restored);
                }
                if (retired != null) {
                    retired.close();
                }
                logger.info("Restored persisted diagnostics extension '{}' (kind={}, customRules={}, customAdvisors={}, overrides={})",
                        safeName, restored.packageKind(), restored.customRuleIds().size(),
                        restored.customAdvisorIds().size(), countParameterOverrides(restored.ruleParameterOverrides()));
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                this.lastError = msg;
                logger.error("Failed restoring persisted diagnostics extension '{}': {}", safeName, msg);
            }
        }
    }

    /**
     * Validates, stages, persists atomically, and hot-activates a diagnostics extension package
     * ({@code .json}, {@code .jar}, or {@code .zip}). On any validation or security error, prior
     * active state and disk contents remain completely untouched.
     */
    public Map<String, Object> installFromFile(String rawFileName, Path uploadedFile) throws Exception {
        String safeName = EmlPluginHandler.sanitizeOrNull(rawFileName);
        if (safeName == null || !isSupportedUploadName(safeName)) {
            String msg = "Unsupported diagnostics package file type (expected .json, .jar, or .zip): " + rawFileName;
            this.lastError = msg;
            throw new IllegalArgumentException(msg);
        }
        if (uploadedFile == null || !Files.isRegularFile(uploadedFile)) {
            String msg = "Uploaded diagnostics package does not exist: " + safeName;
            this.lastError = msg;
            throw new IllegalArgumentException(msg);
        }
        long maxBytes = maxUploadBytesForName(safeName);
        long size = Files.size(uploadedFile);
        if (size <= 0L || size > maxBytes) {
            String limitLabel = (maxBytes == MAX_JSON_BYTES) ? "1 MiB" : "32 MiB";
            String msg = "Invalid diagnostics package size (" + size + " bytes; limit is " + limitLabel + ")";
            this.lastError = msg;
            throw new IllegalArgumentException(msg);
        }

        String sha256 = sha256Hex(uploadedFile);
        ActiveDiagnosticsExtension loaded;
        try {
            loaded = loadAndValidatePackage(safeName, uploadedFile, sha256);
        } catch (Exception e) {
            this.lastError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            throw e;
        }

        synchronized (lock) {
            try {
                EmlArchiveExtractor.ensurePrivateDirectory(storageDir);
                Path stagingPersist = storageDir.resolve("." + safeName + ".uploading." + System.nanoTime());
                Path dest = storageDir.resolve(safeName);
                try {
                    Files.copy(uploadedFile, stagingPersist, StandardCopyOption.REPLACE_EXISTING);
                    moveAtomically(stagingPersist, dest);
                } catch (Exception e) {
                    Files.deleteIfExists(stagingPersist);
                    throw e;
                }
                writeMarker(storageDir.resolve(ACTIVE_MARKER), safeName);
                pruneOtherFiles(storageDir, safeName);

                ActiveDiagnosticsExtension retired = this.activeExtension;
                this.activeExtension = loaded;
                this.lastError = "";

                if (this.healthManager != null) {
                    applyToHealthManager(this.healthManager, loaded);
                }
                if (retired != null) {
                    retired.close();
                }

                logger.info("Activated diagnostics extension '{}' (kind={}, packId={}, customRules={}, customAdvisors={}, overrides={})",
                        safeName, loaded.packageKind(), loaded.packId(), loaded.customRuleIds().size(),
                        loaded.customAdvisorIds().size(), countParameterOverrides(loaded.ruleParameterOverrides()));
                return getStatus();
            } catch (Exception e) {
                loaded.close();
                this.lastError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                throw e;
            }
        }
    }

    /**
     * Resets diagnostics rules, advisors, and overrides to OSCAR's shipped defaults, deletes
     * persisted extension files, and closes any loaded plugin {@link URLClassLoader}.
     */
    public Map<String, Object> resetToDefault() throws IOException {
        synchronized (lock) {
            Files.deleteIfExists(storageDir.resolve(ACTIVE_MARKER));
            pruneOtherFiles(storageDir, null);

            ActiveDiagnosticsExtension retired = this.activeExtension;
            this.activeExtension = null;
            this.lastError = "";

            if (this.healthManager != null) {
                this.healthManager.resetRuntimeExtension();
            }
            if (retired != null) {
                retired.close();
            }
            logger.info("Reset predictive diagnostics extension to shipped built-in defaults ({} rules, {} advisors)",
                    SubsystemAssessmentRegistry.BUILTIN_RULE_IDS.size(),
                    EquipmentDiagnosticAdvisorRegistry.BUILTIN_ADVISOR_IDS.size());
            return getStatus();
        }
    }

    /**
     * Closes any active extension {@link URLClassLoader} and deletes its temporary runtime staging
     * copy when the owning OSCAR service stops. Persisted files under {@code extensions/diagnostics/}
     * remain intact for the next startup restore.
     */
    public void shutdown() {
        synchronized (lock) {
            ActiveDiagnosticsExtension retired = this.activeExtension;
            this.activeExtension = null;
            if (retired != null) {
                retired.close();
            }
        }
    }

    public Map<String, Object> getStatus() {
        synchronized (lock) {
            ActiveDiagnosticsExtension ext = this.activeExtension;
            int builtinRuleCount = SubsystemAssessmentRegistry.BUILTIN_RULE_IDS.size();
            int builtinAdvisorCount = EquipmentDiagnosticAdvisorRegistry.BUILTIN_ADVISOR_IDS.size();

            Map<String, Object> m = new LinkedHashMap<>();
            if (ext == null) {
                SubsystemHealthManager hm = this.healthManager;
                SubsystemAssessmentRegistry reg = hm != null ? hm.getRuleRegistry() : new SubsystemAssessmentRegistry();
                EquipmentDiagnosticAdvisorRegistry advReg = hm != null ? hm.getAdvisorRegistry() : new EquipmentDiagnosticAdvisorRegistry();
                List<String> baseDisabled = List.of();
                int baseOverrideCount = 0;
                List<String> baseOverriddenRules = List.of();
                if (hm != null && hm.getBaseDiagnosticsConfig() != null) {
                    SubsystemDiagnosticsConfig baseCfg = hm.getBaseDiagnosticsConfig();
                    baseDisabled = new ArrayList<>(baseCfg.parseDisabledRuleIds());
                    Map<String, Map<String, Object>> baseOv = baseCfg.parseRuleParameterOverrides();
                    List<String> ovRules = new ArrayList<>();
                    for (Map.Entry<String, Map<String, Object>> e : baseOv.entrySet()) {
                        if (e.getValue() != null && !e.getValue().isEmpty()) {
                            ovRules.add(e.getKey());
                            baseOverrideCount += e.getValue().size();
                        }
                    }
                    baseOverriddenRules = ovRules;
                }

                m.put("activeSource", "builtin");
                m.put("customActive", false);
                m.put("packageKind", KIND_BUILTIN);
                m.put("fileName", "");
                m.put("sha256", "");
                m.put("packId", "");
                m.put("packVersion", "");
                m.put("displayName", "");
                m.put("description", "");
                m.put("builtinRuleCount", builtinRuleCount);
                m.put("customRuleCount", 0);
                m.put("totalRuleCount", reg.rules().size());
                m.put("disabledRuleCount", baseDisabled.size());
                m.put("disabledRuleIds", baseDisabled);
                m.put("parameterOverrideCount", baseOverrideCount);
                m.put("overriddenRuleIds", baseOverriddenRules);
                m.put("customRuleIds", List.of());
                m.put("builtinAdvisorCount", builtinAdvisorCount);
                m.put("customAdvisorCount", 0);
                m.put("totalAdvisorCount", advReg.advisors().size());
                m.put("customAdvisorIds", List.of());
                m.put("loadedAt", null);
                m.put("lastError", lastError);
                return m;
            }

            List<String> disabledIds = new ArrayList<>(ext.disabledRuleIds());
            List<String> overriddenRuleIds = new ArrayList<>(ext.ruleParameterOverrides().keySet());
            int overrideCount = countParameterOverrides(ext.ruleParameterOverrides());

            m.put("activeSource", "custom");
            m.put("customActive", true);
            m.put("packageKind", ext.packageKind());
            m.put("fileName", ext.fileName());
            m.put("sha256", ext.sha256());
            m.put("packId", ext.packId());
            m.put("packVersion", ext.packVersion());
            m.put("displayName", ext.displayName());
            m.put("description", ext.description());
            m.put("builtinRuleCount", builtinRuleCount);
            m.put("customRuleCount", ext.customRuleIds().size());
            m.put("totalRuleCount", ext.ruleRegistry().rules().size());
            m.put("disabledRuleCount", disabledIds.size());
            m.put("disabledRuleIds", disabledIds);
            m.put("parameterOverrideCount", overrideCount);
            m.put("overriddenRuleIds", overriddenRuleIds);
            m.put("customRuleIds", ext.customRuleIds());
            m.put("builtinAdvisorCount", builtinAdvisorCount);
            m.put("customAdvisorCount", ext.customAdvisorIds().size());
            m.put("totalAdvisorCount", ext.advisorRegistry().advisors().size());
            m.put("customAdvisorIds", ext.customAdvisorIds());
            m.put("loadedAt", ext.loadedAt());
            m.put("lastError", lastError);
            return m;
        }
    }

    private static final String PACK_USAGE_NOTE =
            "Keep ruleParameterOverrides and disabledRuleIds as deltas (only rules you intentionally customize or disable) "
                    + "so future OSCAR upgrades inherit new defaults automatically. "
                    + "The read-only activeRuleCatalog below lists every active rule, its current effective values, and valid [minValue, maxValue] bounds; "
                    + "it is ignored on upload.";

    /**
     * Generates a ready-to-edit {@code org.oscar.diagnostics-pack} v1 starter template with
     * sample delta overrides plus a read-only {@code activeRuleCatalog} dynamically populated
     * from all built-in rules in {@link SubsystemAssessmentRegistry}.
     */
    public String buildStarterTemplateJson() {
        SubsystemAssessmentRegistry defaultRegistry = new SubsystemAssessmentRegistry();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", SCHEMA);
        doc.put("version", SCHEMA_VERSION);
        doc.put("packId", "site-predictive-diagnostics-v1");
        doc.put("packVersion", "1.0.0");
        doc.put("displayName", "Site Predictive Maintenance Rule Pack");
        doc.put("description", "Upgrade-safe OSCAR predictive maintenance threshold overrides and disabled rules. Edit parameter values within each rule's declared bounds and upload via Runtime Extensions -> Predictive Maintenance.");
        doc.put("usageNote", PACK_USAGE_NOTE);
        doc.put("disabledRuleIds", List.of());

        Map<String, Object> overrides = new LinkedHashMap<>();

        Map<String, Object> diurnal = new LinkedHashMap<>();
        diurnal.put("diurnalAmplitudeThresholdPct", 20.0);
        diurnal.put("minConsecutiveDays", 3);
        overrides.put("oscar.builtin.gamma.diurnal-oscillation", diurnal);

        Map<String, Object> drift = new LinkedHashMap<>();
        drift.put("shortTermShiftThresholdPct", 15.0);
        drift.put("longTermRampThresholdPct", 8.0);
        overrides.put("oscar.builtin.gamma.baseline-drift", drift);

        Map<String, Object> occSpeed = new LinkedHashMap<>();
        occSpeed.put("modalSpeedThresholdKph", 16.0);
        occSpeed.put("gammaAlarmRateThresholdPct", 3.0);
        overrides.put("oscar.builtin.occupancy.speed-and-alarm-anomaly", occSpeed);

        Map<String, Object> ctrl = new LinkedHashMap<>();
        ctrl.put("siteRolloverMinLanes", 3);
        ctrl.put("clockSkewMinutesThreshold", 15.0);
        overrides.put("oscar.builtin.controller.config-and-reboot", ctrl);

        doc.put("ruleParameterOverrides", overrides);
        doc.put("activeRuleCatalog", buildActiveRuleCatalog(defaultRegistry, Set.of(), Map.of()));
        return GSON.toJson(doc) + "\n";
    }

    /**
     * Exports a valid {@code org.oscar.diagnostics-pack} v1 JSON document reflecting currently
     * active delta rule parameter overrides and disabled rules, paired with a read-only
     * {@code activeRuleCatalog} covering every active rule (built-in and custom SPI) with its
     * live enabled state, effective values, defaults, bounds, units, and descriptions.
     */
    public String exportActivePackJson() {
        synchronized (lock) {
            ActiveDiagnosticsExtension ext = this.activeExtension;
            SubsystemHealthManager hm = this.healthManager;
            SubsystemAssessmentRegistry effectiveRegistry = ext != null
                    ? ext.ruleRegistry()
                    : (hm != null ? hm.getRuleRegistry() : new SubsystemAssessmentRegistry());

            Set<String> disabledOut = new LinkedHashSet<>();
            Map<String, Map<String, Object>> overridesOut = new LinkedHashMap<>();

            // Start from base SubsystemDiagnosticsConfig overrides (only valid known numeric rules/params)
            if (hm != null && hm.getBaseDiagnosticsConfig() != null) {
                SubsystemDiagnosticsConfig baseCfg = hm.getBaseDiagnosticsConfig();
                for (String rawDisabled : baseCfg.parseDisabledRuleIds()) {
                    disabledOut.add(canonicalizeRuleIdCase(rawDisabled, effectiveRegistry));
                }
                for (Map.Entry<String, Map<String, Object>> entry : baseCfg.parseRuleParameterOverrides().entrySet()) {
                    SubsystemAssessmentRule rule = effectiveRegistry.findRuleById(entry.getKey());
                    if (rule == null || entry.getValue() == null) {
                        continue;
                    }
                    Map<String, RuleParameterDescriptor> descByName = indexParameterDescriptors(rule);
                    for (Map.Entry<String, Object> p : entry.getValue().entrySet()) {
                        RuleParameterDescriptor desc = descByName.get(p.getKey());
                        if (desc == null || !(p.getValue() instanceof Number n)) {
                            continue;
                        }
                        double val = n.doubleValue();
                        if (!Double.isFinite(val)) {
                            continue;
                        }
                        if (desc.minValue() != null) val = Math.max(desc.minValue(), val);
                        if (desc.maxValue() != null) val = Math.min(desc.maxValue(), val);
                        overridesOut.computeIfAbsent(rule.ruleId(), k -> new LinkedHashMap<>())
                                .put(desc.name(), formatExportParamValue(desc, val));
                    }
                }
            }

            // Overlay active runtime extension disabled rules and parameter overrides
            if (ext != null) {
                disabledOut.addAll(ext.disabledRuleIds());
                for (Map.Entry<String, Map<String, Double>> entry : ext.ruleParameterOverrides().entrySet()) {
                    SubsystemAssessmentRule rule = effectiveRegistry.findRuleById(entry.getKey());
                    Map<String, RuleParameterDescriptor> descByName = rule != null
                            ? indexParameterDescriptors(rule) : Map.of();
                    for (Map.Entry<String, Double> p : entry.getValue().entrySet()) {
                        RuleParameterDescriptor desc = descByName.get(p.getKey());
                        Object formatted = desc != null
                                ? formatExportParamValue(desc, p.getValue())
                                : p.getValue();
                        overridesOut.computeIfAbsent(entry.getKey(), k -> new LinkedHashMap<>())
                                .put(p.getKey(), formatted);
                    }
                }
            }

            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("schema", SCHEMA);
            doc.put("version", SCHEMA_VERSION);
            doc.put("packId", ext != null && !ext.packId().isBlank() ? ext.packId() : "oscar-site-diagnostics-pack");
            doc.put("packVersion", ext != null && !ext.packVersion().isBlank() ? ext.packVersion() : "1.0.0");
            doc.put("displayName", ext != null && !ext.displayName().isBlank()
                    ? ext.displayName() : "OSCAR Site Predictive Maintenance Pack");
            doc.put("description", ext != null && !ext.description().isBlank()
                    ? ext.description() : "Exported effective OSCAR predictive maintenance rule parameter overrides and disabled rules.");
            doc.put("usageNote", PACK_USAGE_NOTE);
            doc.put("disabledRuleIds", new ArrayList<>(disabledOut));
            doc.put("ruleParameterOverrides", overridesOut);
            doc.put("activeRuleCatalog", buildActiveRuleCatalog(effectiveRegistry, disabledOut, overridesOut));
            return GSON.toJson(doc) + "\n";
        }
    }

    private static List<Map<String, Object>> buildActiveRuleCatalog(
            SubsystemAssessmentRegistry registry,
            Set<String> disabledRuleIds,
            Map<String, Map<String, Object>> effectiveOverrides
    ) {
        Set<String> disabledLower = new LinkedHashSet<>();
        if (disabledRuleIds != null) {
            for (String id : disabledRuleIds) {
                if (id != null && !id.isBlank()) {
                    disabledLower.add(id.trim().toLowerCase(Locale.ROOT));
                }
            }
        }

        List<Map<String, Object>> catalog = new ArrayList<>();
        for (SubsystemAssessmentRule rule : registry.rules()) {
            String ruleId = rule.ruleId();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("ruleId", ruleId);
            entry.put("targetDtc", rule.targetDtc() != null ? rule.targetDtc().code() : "");
            entry.put("displayName", rule.displayName());
            entry.put("description", rule.description());
            entry.put("source", SubsystemAssessmentRegistry.BUILTIN_RULE_IDS.contains(ruleId) ? "builtin" : "extension");
            entry.put("enabled", !disabledLower.contains(ruleId.trim().toLowerCase(Locale.ROOT)));

            Map<String, Object> ruleOverrides = effectiveOverrides != null ? effectiveOverrides.get(ruleId) : null;
            List<Map<String, Object>> params = new ArrayList<>();
            List<RuleParameterDescriptor> descriptors = rule.parameterDescriptors();
            if (descriptors != null) {
                for (RuleParameterDescriptor desc : descriptors) {
                    if (desc == null) {
                        continue;
                    }
                    Object effVal = (ruleOverrides != null && ruleOverrides.containsKey(desc.name()))
                            ? ruleOverrides.get(desc.name())
                            : desc.defaultValue();
                    params.add(desc.toMap(effVal));
                }
            }
            entry.put("parameters", params);
            catalog.add(entry);
        }
        return catalog;
    }

    // =========================================================================
    // Package Loading & Validation (.json, .jar, .zip)
    // =========================================================================

    private ActiveDiagnosticsExtension loadAndValidatePackage(
            String safeName,
            Path file,
            String sha256
    ) throws Exception {
        String lower = safeName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".json")) {
            return loadJsonPack(safeName, file, sha256);
        }
        if (lower.endsWith(".jar")) {
            return loadSpiJar(safeName, file, sha256);
        }
        if (lower.endsWith(".zip")) {
            return loadHybridZip(safeName, file, sha256);
        }
        throw new IllegalArgumentException("Unsupported diagnostics extension file type: " + safeName);
    }

    private ActiveDiagnosticsExtension loadJsonPack(
            String safeName,
            Path jsonFile,
            String sha256
    ) throws Exception {
        long size = Files.size(jsonFile);
        if (size <= 0L || size > MAX_JSON_BYTES) {
            throw new IllegalArgumentException("Diagnostics JSON pack size invalid (" + size + " bytes; limit is 1 MiB)");
        }
        byte[] bytes = Files.readAllBytes(jsonFile);
        SubsystemAssessmentRegistry defaultRuleReg = new SubsystemAssessmentRegistry();
        EquipmentDiagnosticAdvisorRegistry defaultAdvisorReg = new EquipmentDiagnosticAdvisorRegistry();
        ParsedRulesPack parsed = parseAndValidateRulesJson(safeName, bytes, defaultRuleReg);

        return new ActiveDiagnosticsExtension(
                KIND_JSON_PACK,
                safeName,
                sha256,
                parsed.packId(),
                parsed.packVersion(),
                parsed.displayName(),
                parsed.description(),
                defaultRuleReg,
                defaultAdvisorReg,
                parsed.disabledRuleIds(),
                parsed.ruleParameterOverrides(),
                List.of(),
                List.of(),
                Instant.now().toString(),
                null,
                null
        );
    }

    private ActiveDiagnosticsExtension loadSpiJar(
            String safeName,
            Path jarFile,
            String sha256
    ) throws Exception {
        enforceJarOrZipPolicySafely(safeName, jarFile);
        byte[] bundledRulesBytes = inspectArchiveEntriesAndReadOptionalRootRules(jarFile, safeName);

        Path safeTmp = PolicyPackManager.resolveSafeTempDir(storageDir);
        Path runtimeDir = Files.createTempDirectory(safeTmp, "oscar-diag-jar-" + STAGING_SEQ.incrementAndGet() + "-");
        URLClassLoader cl = null;
        try {
            EmlArchiveExtractor.ensurePrivateDirectory(runtimeDir);
            Path stagedJar = runtimeDir.resolve("plugin.jar");
            Files.copy(jarFile, stagedJar, StandardCopyOption.REPLACE_EXISTING);

            cl = new URLClassLoader(
                    new URL[]{stagedJar.toUri().toURL()},
                    SubsystemAssessmentRegistry.class.getClassLoader()
            );

            DiscoveredSpiPlugins plugins = discoverSpiPlugins(cl, safeName);
            SubsystemAssessmentRegistry effectiveRuleReg = plugins.customRules().isEmpty()
                    ? new SubsystemAssessmentRegistry()
                    : SubsystemAssessmentRegistry.withExtensionRules(plugins.customRules());
            EquipmentDiagnosticAdvisorRegistry effectiveAdvisorReg = plugins.customAdvisors().isEmpty()
                    ? new EquipmentDiagnosticAdvisorRegistry()
                    : EquipmentDiagnosticAdvisorRegistry.withExtensionAdvisors(plugins.customAdvisors());

            ParsedRulesPack parsedRules = null;
            if (bundledRulesBytes != null) {
                parsedRules = parseAndValidateRulesJson(BUNDLED_RULES_FILE_NAME, bundledRulesBytes, effectiveRuleReg);
            }

            if (plugins.customRuleIds().isEmpty()
                    && plugins.customAdvisorIds().isEmpty()
                    && parsedRules == null) {
                throw new IllegalArgumentException(
                        "Diagnostics JAR '" + safeName + "' contains no custom SubsystemAssessmentRule, "
                                + "EquipmentDiagnosticAdvisor, or bundled " + BUNDLED_RULES_FILE_NAME);
            }

            // If JAR contained only bundled diagnostics-rules.json with zero Java SPI plugins,
            // close the classloader and delete staged JAR immediately.
            boolean keepClassLoader = !plugins.customRules().isEmpty() || !plugins.customAdvisors().isEmpty();
            if (!keepClassLoader) {
                cl.close();
                cl = null;
                EmlArchiveExtractor.deleteRecursivelyQuietly(runtimeDir);
                runtimeDir = null;
            }

            JarManifestMeta manifestMeta = readJarManifestMeta(jarFile);
            String fallbackPackId = stripExtension(safeName);
            String packId = parsedRules != null ? parsedRules.packId() : sanitizeMeta(fallbackPackId, MAX_PACK_ID_LEN, "custom-diagnostics-jar");
            String packVersion = parsedRules != null ? parsedRules.packVersion()
                    : sanitizeMeta(manifestMeta.version(), MAX_PACK_VERSION_LEN, "1.0.0");
            String displayName = parsedRules != null ? parsedRules.displayName()
                    : sanitizeMeta(manifestMeta.title(), MAX_DISPLAY_NAME_LEN, packId);
            String description = parsedRules != null ? parsedRules.description()
                    : buildAutoSpiDescription(plugins.customRuleIds().size(), plugins.customAdvisorIds().size());

            return new ActiveDiagnosticsExtension(
                    KIND_SPI_JAR,
                    safeName,
                    sha256,
                    packId,
                    packVersion,
                    displayName,
                    description,
                    effectiveRuleReg,
                    effectiveAdvisorReg,
                    parsedRules != null ? parsedRules.disabledRuleIds() : Set.of(),
                    parsedRules != null ? parsedRules.ruleParameterOverrides() : Map.of(),
                    plugins.customRuleIds(),
                    plugins.customAdvisorIds(),
                    Instant.now().toString(),
                    cl,
                    runtimeDir
            );
        } catch (Throwable t) {
            if (cl != null) {
                try {
                    cl.close();
                } catch (IOException ignored) {
                }
            }
            if (runtimeDir != null) {
                EmlArchiveExtractor.deleteRecursivelyQuietly(runtimeDir);
            }
            if (t instanceof Exception ex) {
                throw ex;
            }
            throw new IllegalArgumentException("Failed to load diagnostics SPI JAR '" + safeName + "': " + t.getMessage(), t);
        }
    }

    private ActiveDiagnosticsExtension loadHybridZip(
            String safeName,
            Path zipFile,
            String sha256
    ) throws Exception {
        enforceJarOrZipPolicySafely(safeName, zipFile);

        Path safeTmp = PolicyPackManager.resolveSafeTempDir(storageDir);
        Path runtimeDir = Files.createTempDirectory(safeTmp, "oscar-diag-zip-" + STAGING_SEQ.incrementAndGet() + "-");
        URLClassLoader cl = null;
        try {
            EmlArchiveExtractor.ensurePrivateDirectory(runtimeDir);
            Path extractDir = runtimeDir.resolve("extracted");
            EmlArchiveExtractor.ensurePrivateDirectory(extractDir);

            extractZipSafelyBounded(zipFile, safeName, extractDir);

            // Collect plugin JARs inside ZIP (excluding -sources.jar / -javadoc.jar)
            List<Path> extractedJars = new ArrayList<>();
            try (Stream<Path> walk = Files.walk(extractDir, 4)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> {
                            String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                            return n.endsWith(".jar")
                                    && !n.endsWith("-sources.jar")
                                    && !n.endsWith("-javadoc.jar");
                        })
                        .sorted(Comparator.comparing(p -> extractDir.relativize(p).toString()))
                        .forEach(extractedJars::add);
            }

            // Locate top-level / shallowest diagnostics-rules.json inside ZIP
            Path rulesJsonPath;
            try (Stream<Path> walk = Files.walk(extractDir, 4)) {
                rulesJsonPath = walk.filter(Files::isRegularFile)
                        .filter(p -> BUNDLED_RULES_FILE_NAME.equalsIgnoreCase(p.getFileName().toString()))
                        .min(Comparator.comparingInt(Path::getNameCount)
                                .thenComparing(p -> extractDir.relativize(p).toString()))
                        .orElse(null);
            }

            byte[] rulesBytes = null;
            if (rulesJsonPath != null) {
                long rulesSize = Files.size(rulesJsonPath);
                if (rulesSize <= 0L || rulesSize > MAX_JSON_BYTES) {
                    throw new IllegalArgumentException(
                            BUNDLED_RULES_FILE_NAME + " in '" + safeName + "' exceeds 1 MiB limit (" + rulesSize + " bytes)");
                }
                rulesBytes = Files.readAllBytes(rulesJsonPath);
            }

            DiscoveredSpiPlugins plugins = new DiscoveredSpiPlugins(List.of(), List.of(), List.of(), List.of());
            if (!extractedJars.isEmpty()) {
                for (Path innerJar : extractedJars) {
                    byte[] jarRules = inspectArchiveEntriesAndReadOptionalRootRules(
                            innerJar, innerJar.getFileName().toString());
                    if (rulesBytes == null && jarRules != null) {
                        rulesBytes = jarRules;
                    }
                }
                EmlLoadedRuntime.verifyJarExtensionPolicy(extractedJars, safeName, sha256);

                URL[] urls = new URL[extractedJars.size()];
                for (int i = 0; i < extractedJars.size(); i++) {
                    urls[i] = extractedJars.get(i).toUri().toURL();
                }
                cl = new URLClassLoader(urls, SubsystemAssessmentRegistry.class.getClassLoader());
                plugins = discoverSpiPlugins(cl, safeName);
            }

            SubsystemAssessmentRegistry effectiveRuleReg = plugins.customRules().isEmpty()
                    ? new SubsystemAssessmentRegistry()
                    : SubsystemAssessmentRegistry.withExtensionRules(plugins.customRules());
            EquipmentDiagnosticAdvisorRegistry effectiveAdvisorReg = plugins.customAdvisors().isEmpty()
                    ? new EquipmentDiagnosticAdvisorRegistry()
                    : EquipmentDiagnosticAdvisorRegistry.withExtensionAdvisors(plugins.customAdvisors());

            ParsedRulesPack parsedRules = null;
            if (rulesBytes != null) {
                parsedRules = parseAndValidateRulesJson(BUNDLED_RULES_FILE_NAME, rulesBytes, effectiveRuleReg);
            }

            if (plugins.customRuleIds().isEmpty()
                    && plugins.customAdvisorIds().isEmpty()
                    && parsedRules == null) {
                throw new IllegalArgumentException(
                        "Diagnostics ZIP bundle '" + safeName + "' contains neither " + BUNDLED_RULES_FILE_NAME
                                + " nor any custom SubsystemAssessmentRule / EquipmentDiagnosticAdvisor SPI JAR plugins");
            }

            boolean keepClassLoader = !plugins.customRules().isEmpty() || !plugins.customAdvisors().isEmpty();
            if (!keepClassLoader) {
                if (cl != null) {
                    cl.close();
                    cl = null;
                }
                EmlArchiveExtractor.deleteRecursivelyQuietly(runtimeDir);
                runtimeDir = null;
            }

            String fallbackPackId = stripExtension(safeName);
            String packId = parsedRules != null ? parsedRules.packId()
                    : sanitizeMeta(fallbackPackId, MAX_PACK_ID_LEN, "custom-diagnostics-zip");
            String packVersion = parsedRules != null ? parsedRules.packVersion() : "1.0.0";
            String displayName = parsedRules != null ? parsedRules.displayName() : packId;
            String description = parsedRules != null ? parsedRules.description()
                    : buildAutoSpiDescription(plugins.customRuleIds().size(), plugins.customAdvisorIds().size());

            return new ActiveDiagnosticsExtension(
                    KIND_HYBRID_ZIP,
                    safeName,
                    sha256,
                    packId,
                    packVersion,
                    displayName,
                    description,
                    effectiveRuleReg,
                    effectiveAdvisorReg,
                    parsedRules != null ? parsedRules.disabledRuleIds() : Set.of(),
                    parsedRules != null ? parsedRules.ruleParameterOverrides() : Map.of(),
                    plugins.customRuleIds(),
                    plugins.customAdvisorIds(),
                    Instant.now().toString(),
                    cl,
                    runtimeDir
            );
        } catch (Throwable t) {
            if (cl != null) {
                try {
                    cl.close();
                } catch (IOException ignored) {
                }
            }
            if (runtimeDir != null) {
                EmlArchiveExtractor.deleteRecursivelyQuietly(runtimeDir);
            }
            if (t instanceof Exception ex) {
                throw ex;
            }
            throw new IllegalArgumentException("Failed to load diagnostics ZIP bundle '" + safeName + "': " + t.getMessage(), t);
        }
    }

    // =========================================================================
    // Strict org.oscar.diagnostics-pack v1 JSON Validator
    // =========================================================================

    private static ParsedRulesPack parseAndValidateRulesJson(
            String sourceLabel,
            byte[] jsonBytes,
            SubsystemAssessmentRegistry effectiveRuleRegistry
    ) {
        String text = new String(jsonBytes, StandardCharsets.UTF_8);
        JsonElement rootEl;
        try {
            rootEl = JsonParser.parseString(text);
        } catch (JsonParseException jpe) {
            throw new IllegalArgumentException("Malformed diagnostics pack JSON (" + sourceLabel + "): " + jpe.getMessage(), jpe);
        }
        if (rootEl == null || !rootEl.isJsonObject()) {
            throw new IllegalArgumentException("Diagnostics pack JSON must have an object root");
        }
        JsonObject root = rootEl.getAsJsonObject();

        // 1. Strict schema check
        if (!root.has("schema") || !root.get("schema").isJsonPrimitive() || !root.get("schema").getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Diagnostics pack JSON must declare string \"schema\": \"" + SCHEMA + "\"");
        }
        String schema = root.get("schema").getAsString().trim();
        if (!SCHEMA.equals(schema)) {
            throw new IllegalArgumentException("Unsupported diagnostics pack schema '" + schema
                    + "' (expected '" + SCHEMA + "')");
        }

        // 2. Strict version check (exact integer 1)
        if (!root.has("version") || !root.get("version").isJsonPrimitive() || !root.get("version").getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Diagnostics pack JSON must declare numeric \"version\": " + SCHEMA_VERSION);
        }
        double verDouble = root.get("version").getAsDouble();
        if (!Double.isFinite(verDouble) || Math.rint(verDouble) != verDouble || (int) verDouble != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported diagnostics pack version '"
                    + root.get("version").getAsString() + "' (expected " + SCHEMA_VERSION + ")");
        }

        // 3. Optional string metadata (strict type check + sanitization)
        String fallbackPackId = sanitizeMeta(stripExtension(sourceLabel), MAX_PACK_ID_LEN, "custom-diagnostics-pack");
        String packId = sanitizeMeta(readOptionalStringField(root, "packId"), MAX_PACK_ID_LEN, fallbackPackId);
        String packVersion = sanitizeMeta(readOptionalStringField(root, "packVersion"), MAX_PACK_VERSION_LEN, "1.0.0");
        String displayName = sanitizeMeta(readOptionalStringField(root, "displayName"), MAX_DISPLAY_NAME_LEN, packId);
        String description = sanitizeMeta(readOptionalStringField(root, "description"), MAX_DESCRIPTION_LEN, "");

        // 4. Optional disabledRuleIds (must be array of non-blank strings)
        Set<String> disabledRuleIds = new LinkedHashSet<>();
        if (root.has("disabledRuleIds") && !root.get("disabledRuleIds").isJsonNull()) {
            JsonElement disabledEl = root.get("disabledRuleIds");
            if (!disabledEl.isJsonArray()) {
                throw new IllegalArgumentException("Field 'disabledRuleIds' must be an array of rule ID strings");
            }
            JsonArray arr = disabledEl.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                JsonElement item = arr.get(i);
                if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("disabledRuleIds[" + i + "] must be a non-empty string");
                }
                String rawId = item.getAsString().trim();
                if (rawId.isEmpty()) {
                    throw new IllegalArgumentException("disabledRuleIds[" + i + "] must not be blank");
                }
                disabledRuleIds.add(canonicalizeRuleIdCase(rawId, effectiveRuleRegistry));
            }
        }

        // 5. Optional ruleParameterOverrides (strict ruleId, paramKey, finite numeric, [min, max] bounds)
        Map<String, Map<String, Double>> validatedOverrides = new LinkedHashMap<>();
        if (root.has("ruleParameterOverrides") && !root.get("ruleParameterOverrides").isJsonNull()) {
            JsonElement ovEl = root.get("ruleParameterOverrides");
            if (!ovEl.isJsonObject()) {
                throw new IllegalArgumentException("Field 'ruleParameterOverrides' must be a JSON object");
            }
            for (Map.Entry<String, JsonElement> ruleEntry : ovEl.getAsJsonObject().entrySet()) {
                String ruleId = ruleEntry.getKey() != null ? ruleEntry.getKey().trim() : "";
                if (ruleId.isEmpty()) {
                    throw new IllegalArgumentException("ruleParameterOverrides contains a blank ruleId key");
                }
                SubsystemAssessmentRule rule = effectiveRuleRegistry.findRuleById(ruleId);
                if (rule == null) {
                    throw new IllegalArgumentException(
                            "Unknown ruleId in ruleParameterOverrides: '" + ruleId + "' (not present in active rule set)");
                }
                JsonElement paramObjEl = ruleEntry.getValue();
                if (paramObjEl == null || !paramObjEl.isJsonObject()) {
                    throw new IllegalArgumentException(
                            "ruleParameterOverrides['" + ruleId + "'] must be a JSON object mapping parameter keys to numbers");
                }

                Map<String, RuleParameterDescriptor> descByName = indexParameterDescriptors(rule);
                Map<String, Double> ruleParams = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> pEntry : paramObjEl.getAsJsonObject().entrySet()) {
                    String paramKey = pEntry.getKey() != null ? pEntry.getKey().trim() : "";
                    RuleParameterDescriptor desc = descByName.get(paramKey);
                    if (desc == null) {
                        throw new IllegalArgumentException(
                                "Unknown parameter '" + paramKey + "' for rule '" + ruleId + "'");
                    }
                    JsonElement rawVal = pEntry.getValue();
                    if (rawVal == null || !rawVal.isJsonPrimitive() || !rawVal.getAsJsonPrimitive().isNumber()) {
                        throw new IllegalArgumentException(
                                "Parameter '" + paramKey + "' on rule '" + ruleId + "' must be a finite numeric value");
                    }
                    JsonPrimitive prim = rawVal.getAsJsonPrimitive();
                    double val;
                    try {
                        val = prim.getAsDouble();
                    } catch (NumberFormatException nfe) {
                        throw new IllegalArgumentException(
                                "Parameter '" + paramKey + "' on rule '" + ruleId + "' is not a valid number");
                    }
                    if (!Double.isFinite(val)) {
                        throw new IllegalArgumentException(
                                "Parameter '" + paramKey + "' on rule '" + ruleId + "' must be a finite number");
                    }
                    if (RuleParameterDescriptor.TYPE_INT.equals(desc.type()) && Math.rint(val) != val) {
                        throw new IllegalArgumentException(
                                "Parameter '" + paramKey + "' on rule '" + ruleId + "' requires an integer value (got " + val + ")");
                    }
                    if (desc.minValue() != null && val < desc.minValue()) {
                        throw new IllegalArgumentException(
                                "Parameter '" + paramKey + "' on rule '" + ruleId + "' value " + val
                                        + " is below declared minimum " + desc.minValue());
                    }
                    if (desc.maxValue() != null && val > desc.maxValue()) {
                        throw new IllegalArgumentException(
                                "Parameter '" + paramKey + "' on rule '" + ruleId + "' value " + val
                                        + " exceeds declared maximum " + desc.maxValue());
                    }
                    ruleParams.put(paramKey, val);
                }
                if (!ruleParams.isEmpty()) {
                    validatedOverrides.put(rule.ruleId(), Collections.unmodifiableMap(ruleParams));
                }
            }
        }

        return new ParsedRulesPack(
                packId,
                packVersion,
                displayName,
                description,
                Collections.unmodifiableSet(disabledRuleIds),
                Collections.unmodifiableMap(validatedOverrides)
        );
    }

    // =========================================================================
    // ServiceLoader SPI Discovery & Archive Safety Helpers
    // =========================================================================

    private record DiscoveredSpiPlugins(
            List<SubsystemAssessmentRule> customRules,
            List<String> customRuleIds,
            List<EquipmentDiagnosticAdvisor> customAdvisors,
            List<String> customAdvisorIds
    ) {}

    private static DiscoveredSpiPlugins discoverSpiPlugins(URLClassLoader cl, String sourceLabel) {
        List<SubsystemAssessmentRule> rules = new ArrayList<>();
        Set<String> customRuleIds = new LinkedHashSet<>();
        List<EquipmentDiagnosticAdvisor> advisors = new ArrayList<>();
        Set<String> customAdvisorIds = new LinkedHashSet<>();

        ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(cl);
        try {
            ServiceLoader<SubsystemAssessmentRule> ruleLoader = ServiceLoader.load(SubsystemAssessmentRule.class, cl);
            Iterator<SubsystemAssessmentRule> ruleIt = ruleLoader.iterator();
            while (ruleIt.hasNext()) {
                SubsystemAssessmentRule rule = ruleIt.next();
                if (rule == null || rule.getClass().getClassLoader() != cl) {
                    continue;
                }
                if (rule.ruleId() == null || rule.ruleId().isBlank() || rule.targetDtc() == null) {
                    throw new IllegalArgumentException("Custom SubsystemAssessmentRule "
                            + rule.getClass().getName() + " returned blank ruleId or null targetDtc");
                }
                String id = rule.ruleId().trim();
                rules.add(rule);
                if (!SubsystemAssessmentRegistry.BUILTIN_RULE_IDS.contains(id)) {
                    customRuleIds.add(id);
                }
            }

            ServiceLoader<EquipmentDiagnosticAdvisor> advLoader = ServiceLoader.load(EquipmentDiagnosticAdvisor.class, cl);
            Iterator<EquipmentDiagnosticAdvisor> advIt = advLoader.iterator();
            while (advIt.hasNext()) {
                EquipmentDiagnosticAdvisor advisor = advIt.next();
                if (advisor == null || advisor.getClass().getClassLoader() != cl) {
                    continue;
                }
                if (advisor.advisorId() == null || advisor.advisorId().isBlank()) {
                    throw new IllegalArgumentException("Custom EquipmentDiagnosticAdvisor "
                            + advisor.getClass().getName() + " returned blank advisorId");
                }
                String id = advisor.advisorId().trim();
                advisors.add(advisor);
                if (!EquipmentDiagnosticAdvisorRegistry.BUILTIN_ADVISOR_IDS.contains(id)) {
                    customAdvisorIds.add(id);
                }
            }
        } catch (ServiceConfigurationError | LinkageError err) {
            throw new IllegalArgumentException(
                    "Failed loading diagnostics SPI provider from '" + sourceLabel + "': " + err.getMessage(), err);
        } finally {
            Thread.currentThread().setContextClassLoader(prevTccl);
        }

        return new DiscoveredSpiPlugins(
                List.copyOf(rules),
                List.copyOf(customRuleIds),
                List.copyOf(advisors),
                List.copyOf(customAdvisorIds)
        );
    }

    private static void enforceJarOrZipPolicySafely(String safeName, Path file) throws IOException {
        try {
            EmlLoadedRuntime.enforceUploadedArtifactJarPolicy(safeName, file);
        } catch (ZipException ze) {
            throw new IllegalArgumentException("Invalid ZIP/JAR archive '" + safeName + "': " + ze.getMessage(), ze);
        }
    }

    /**
     * Strictly verifies a JAR/ZIP archive has valid ZIP structure, zero zip-slip entries,
     * bounded entry count, and bounded unpacked total size; returns the UTF-8 bytes of a
     * root {@code diagnostics-rules.json} entry if present.
     */
    private static byte[] inspectArchiveEntriesAndReadOptionalRootRules(
            Path archivePath,
            String label
    ) throws IOException {
        byte[] rootRules = null;
        int entryCount = 0;
        long totalUnpacked = 0L;
        byte[] drainBuf = new byte[16_384];

        try (ZipFile zf = new ZipFile(archivePath.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (++entryCount > MAX_ZIP_ENTRIES) {
                    throw new IllegalArgumentException(
                            "Archive '" + label + "' exceeds maximum entry limit (" + MAX_ZIP_ENTRIES + ")");
                }
                String rawName = entry.getName();
                validateArchiveEntryPath(rawName, label);
                if (entry.isDirectory()) {
                    continue;
                }
                String normalized = rawName.replace('\\', '/');
                boolean isRootRules = BUNDLED_RULES_FILE_NAME.equalsIgnoreCase(normalized);
                ByteArrayOutputStream rulesCapture = isRootRules ? new ByteArrayOutputStream() : null;
                long entryBytes = 0L;
                try (InputStream is = zf.getInputStream(entry)) {
                    int n;
                    while ((n = is.read(drainBuf)) >= 0) {
                        entryBytes += n;
                        totalUnpacked += n;
                        if (totalUnpacked > MAX_ZIP_UNPACKED_BYTES) {
                            throw new IllegalArgumentException(
                                    "Archive '" + label + "' exceeds maximum unpacked size ("
                                            + (MAX_ZIP_UNPACKED_BYTES / (1024L * 1024L)) + " MiB)");
                        }
                        if (rulesCapture != null) {
                            if (entryBytes > MAX_JSON_BYTES) {
                                throw new IllegalArgumentException(
                                        "Bundled " + BUNDLED_RULES_FILE_NAME + " in '" + label + "' exceeds 1 MiB limit");
                            }
                            rulesCapture.write(drainBuf, 0, n);
                        }
                    }
                }
                if (rulesCapture != null && rootRules == null) {
                    rootRules = rulesCapture.toByteArray();
                }
            }
        } catch (ZipException ze) {
            throw new IllegalArgumentException("Invalid ZIP/JAR archive '" + label + "': " + ze.getMessage(), ze);
        }
        return rootRules;
    }

    private static void extractZipSafelyBounded(Path zipFile, String label, Path extractRoot) throws IOException {
        Path normalizedRoot = extractRoot.toAbsolutePath().normalize();
        int entryCount = 0;
        long totalBytes = 0L;
        byte[] buf = new byte[16_384];

        try (InputStream fis = Files.newInputStream(zipFile);
             BufferedInputStream bis = new BufferedInputStream(fis);
             ZipInputStream zis = new ZipInputStream(bis, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (++entryCount > MAX_ZIP_ENTRIES) {
                    throw new IllegalArgumentException(
                            "Archive '" + label + "' exceeds maximum entry limit (" + MAX_ZIP_ENTRIES + ")");
                }
                String rawName = entry.getName();
                validateArchiveEntryPath(rawName, label);
                String norm = rawName.replace('\\', '/');
                if (shouldSkipArchiveMetadataEntry(norm)) {
                    zis.closeEntry();
                    continue;
                }
                Path dest = normalizedRoot.resolve(norm).normalize();
                if (!dest.startsWith(normalizedRoot)) {
                    throw new SecurityException("Unsafe archive entry name in '" + label + "': " + rawName);
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(dest);
                } else {
                    Files.createDirectories(dest.getParent());
                    try (OutputStream out = Files.newOutputStream(dest)) {
                        int n;
                        while ((n = zis.read(buf)) >= 0) {
                            totalBytes += n;
                            if (totalBytes > MAX_ZIP_UNPACKED_BYTES) {
                                throw new IllegalArgumentException(
                                        "Archive '" + label + "' exceeds maximum unpacked size ("
                                                + (MAX_ZIP_UNPACKED_BYTES / (1024L * 1024L)) + " MiB)");
                            }
                            out.write(buf, 0, n);
                        }
                    }
                }
                zis.closeEntry();
            }
        } catch (ZipException ze) {
            throw new IllegalArgumentException("Invalid ZIP archive '" + label + "': " + ze.getMessage(), ze);
        }
    }

    private static void validateArchiveEntryPath(String entryName, String archiveLabel) {
        if (entryName == null || entryName.isEmpty()
                || entryName.indexOf('\0') >= 0
                || entryName.startsWith("/")
                || entryName.startsWith("\\")
                || entryName.contains("..")) {
            throw new SecurityException("Unsafe archive entry name in '" + archiveLabel + "': " + entryName);
        }
        String norm = entryName.replace('\\', '/');
        if (norm.length() >= 2 && norm.charAt(1) == ':') {
            throw new SecurityException("Unsafe archive entry drive path in '" + archiveLabel + "': " + entryName);
        }
    }

    private static boolean shouldSkipArchiveMetadataEntry(String normalizedName) {
        if (normalizedName == null || normalizedName.isBlank()) {
            return true;
        }
        if (normalizedName.startsWith("__MACOSX/") || normalizedName.contains("/__MACOSX/")) {
            return true;
        }
        int slash = normalizedName.lastIndexOf('/');
        String base = slash >= 0 ? normalizedName.substring(slash + 1) : normalizedName;
        return base.startsWith("._");
    }

    private record JarManifestMeta(String title, String version) {}

    private static JarManifestMeta readJarManifestMeta(Path jarPath) {
        try (JarFile jf = new JarFile(jarPath.toFile(), false)) {
            Manifest mf = jf.getManifest();
            if (mf != null && mf.getMainAttributes() != null) {
                Attributes attrs = mf.getMainAttributes();
                String title = attrs.getValue(Attributes.Name.IMPLEMENTATION_TITLE);
                if (title == null || title.isBlank()) {
                    title = attrs.getValue("Bundle-Name");
                }
                String ver = attrs.getValue(Attributes.Name.IMPLEMENTATION_VERSION);
                if (ver == null || ver.isBlank()) {
                    ver = attrs.getValue("Bundle-Version");
                }
                return new JarManifestMeta(title, ver);
            }
        } catch (IOException ignored) {
        }
        return new JarManifestMeta(null, null);
    }

    private static void applyToHealthManager(
            SubsystemHealthManager hm,
            ActiveDiagnosticsExtension ext
    ) {
        hm.applyRuntimeExtension(
                ext.ruleRegistry(),
                ext.advisorRegistry(),
                ext.disabledRuleIds(),
                ext.ruleParameterOverrides()
        );
    }

    // =========================================================================
    // Formatting, Metadata & Atomic File Utilities
    // =========================================================================

    private static Map<String, RuleParameterDescriptor> indexParameterDescriptors(SubsystemAssessmentRule rule) {
        Map<String, RuleParameterDescriptor> map = new LinkedHashMap<>();
        List<RuleParameterDescriptor> descriptors = rule.parameterDescriptors();
        if (descriptors != null) {
            for (RuleParameterDescriptor d : descriptors) {
                if (d != null && d.name() != null && !d.name().isBlank()) {
                    map.put(d.name().trim(), d);
                }
            }
        }
        return map;
    }

    private static Object formatExportParamValue(RuleParameterDescriptor desc, double val) {
        if (RuleParameterDescriptor.TYPE_INT.equals(desc.type())) {
            return (int) Math.round(val);
        }
        return val;
    }

    private static String canonicalizeRuleIdCase(String rawId, SubsystemAssessmentRegistry registry) {
        String trimmed = rawId.trim();
        if (registry != null) {
            for (SubsystemAssessmentRule r : registry.rules()) {
                if (r.ruleId().equalsIgnoreCase(trimmed)) {
                    return r.ruleId();
                }
            }
        }
        return trimmed;
    }

    private static String readOptionalStringField(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Field '" + key + "' must be a string");
        }
        return el.getAsString();
    }

    private static String sanitizeMeta(String raw, int maxLen, String fallback) {
        if (raw == null) {
            return fallback;
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
        boolean prevSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '<' || c == '>') {
                continue;
            }
            // Strip Unicode bidirectional override/control characters
            if ((c >= '\u202A' && c <= '\u202E') || (c >= '\u2066' && c <= '\u2069')) {
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (!prevSpace && sb.length() > 0) {
                    sb.append(' ');
                    prevSpace = true;
                }
            } else {
                sb.append(c);
                prevSpace = false;
            }
            if (sb.length() >= maxLen) {
                break;
            }
        }
        String cleaned = sb.toString().trim();
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    private static String buildAutoSpiDescription(int customRuleCount, int customAdvisorCount) {
        return "Custom diagnostics SPI extension (" + customRuleCount
                + (customRuleCount == 1 ? " rule" : " rules") + ", "
                + customAdvisorCount + (customAdvisorCount == 1 ? " advisor" : " advisors") + ")";
    }

    private static int countParameterOverrides(Map<String, Map<String, Double>> overrides) {
        int count = 0;
        if (overrides != null) {
            for (Map<String, Double> params : overrides.values()) {
                if (params != null) {
                    count += params.size();
                }
            }
        }
        return count;
    }

    private static String stripExtension(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "custom-diagnostics-pack";
        }
        int dot = fileName.lastIndexOf('.');
        String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
        return stem.isBlank() ? "custom-diagnostics-pack" : stem;
    }

    private static String sha256Hex(Path path) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65_536];
        try (InputStream in = Files.newInputStream(path)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                md.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static String readMarker(Path marker) {
        if (!Files.isRegularFile(marker)) {
            return null;
        }
        try {
            String raw = Files.readString(marker, StandardCharsets.UTF_8).trim();
            return raw.isEmpty() ? null : raw;
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeMarker(Path marker, String value) throws IOException {
        Path tmp = marker.resolveSibling(marker.getFileName().toString() + ".tmp");
        Files.writeString(tmp, value + "\n", StandardCharsets.UTF_8);
        moveAtomically(tmp, marker);
    }

    private static void pruneOtherFiles(Path dir, String keepFileName) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                String n = p.getFileName().toString();
                if (n.startsWith(".")) {
                    continue;
                }
                if (keepFileName == null || !n.equals(keepFileName)) {
                    Files.deleteIfExists(p);
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void moveAtomically(Path src, Path dst) throws IOException {
        try {
            Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
