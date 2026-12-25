/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.extensions;

import com.botts.impl.service.oscar.eml.EmlPluginHandler;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import org.sensorhub.impl.utils.rad.eml.EmlArchiveExtractor;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.ReadOnlyFileSystemException;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Manages upgrade-safe pluggable Organization Standard Operating Procedure (SOP) &amp;
 * Triage Playbook JSON packs stored atomically under
 * {@code <extensionsRoot>/sop/organization-sop.json}.
 *
 * <p>Ships a rich standardized baseline Radiation Portal SOP covering all core operational
 * triage scenarios and all 11 built-in disposition codes so every console immediately renders
 * plain-language guidance out of the box, while allowing Administrators to upload a validated
 * site-specific SOP JSON pack (max {@code 256 KiB}) or reset cleanly back to the default.</p>
 */
public final class SopPackManager {

    public static final String SOP_SCHEMA = "org.oscar.sop-pack";
    public static final String SCHEMA_VERSION = "1.0";
    public static final String DEFAULT_PACK_ID = "default-standard-sop";
    public static final String DEFAULT_ORG_NAME = "Standard Radiation Portal SOP (Default)";
    public static final int MAX_SOP_BYTES = 256 * 1024; // 256 KiB
    public static final String ENV_ORG_SOP_FILE = "OSCAR_ORG_SOP_FILE";
    public static final String PROP_ORG_SOP_FILE = "oscar.org.sop.file";

    private static final String ACTIVE_FILE = "organization-sop.json";
    private static final String META_FILE = ".active-meta.json";
    private static final int MAX_SCENARIOS = 64;
    private static final int MAX_STEPS_PER_SCENARIO = 40;
    private static final int MAX_DISPOSITION_ENTRIES = 64;
    private static final int MAX_CONTACTS = 32;
    private static final int MAX_HIDDEN_LABS = 22;
    private static final int MAX_PROMOTED_LABS = 16;
    private static final int MAX_SITE_NOTES_BY_LAB = 32;
    private static final int MAX_SITE_NOTE_LENGTH = 500;
    private static final Pattern LAB_ID_PATTERN = Pattern.compile("^[a-z0-9-]{2,64}$");

    private static final String READ_ONLY_UPLOAD_MESSAGE =
            "Organization SOP storage is read-only (managed by the host deployment) and cannot be overwritten from the web console.";
    private static final String READ_ONLY_RESET_MESSAGE =
            "Organization SOP storage is read-only (managed by the host deployment) and cannot be reset from the web console.";

    private static final Set<String> VALID_SEVERITIES = Set.of(
            "critical", "high", "medium", "low", "info", "warn", "warning", "error", "urgent"
    );

    // Reject <script, HTML tags like <div> / <img ...> / </script>, HTML comments, script URIs, and inline event handlers
    // while preserving legitimate plain-text inequalities such as "< 30 s" or "> 100 cps".
    private static final Pattern SCRIPT_OPEN_PATTERN = Pattern.compile("(?i)<\\s*(?:/\\s*)?script\\b");
    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("</?[A-Za-z][A-Za-z0-9:-]*(?:\\s[^<>]*)?/?>");
    private static final Pattern HTML_COMMENT_PATTERN = Pattern.compile("<!--|-->");
    private static final Pattern DANGEROUS_URI_PATTERN = Pattern.compile("(?i)(?:javascript|vbscript)\\s*:|data\\s*:\\s*text/html");
    private static final Pattern INLINE_EVENT_HANDLER_PATTERN = Pattern.compile("(?i)\\bon(?:error|load|click|mouseover|focus|blur|input|submit|change|keydown|keyup)\\s*=");

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    public record ActiveSopPack(
            JsonObject document,
            String packId,
            String organizationName,
            String revision,
            String effectiveDate,
            int scenarioCount,
            int dispositionGuidanceCount,
            boolean trainingFlowCustomized,
            int hiddenLabCount,
            int promotedLabCount,
            String filename,
            String sha256,
            String uploadedAt
    ) {}

    private record TrainingFlowSummary(
            boolean customized,
            int hiddenLabCount,
            int promotedLabCount
    ) {}

    private final Path storageDir;
    private final Logger logger;
    private final Object lock = new Object();
    private final JsonObject defaultSopDocument;
    private volatile ActiveSopPack activeCustom;
    private volatile String lastError = "";

    public SopPackManager(Path storageDir, Logger logger) {
        this.storageDir = storageDir.toAbsolutePath().normalize();
        this.logger = logger;
        this.defaultSopDocument = buildDefaultSopDocument();
        if (!Files.exists(this.storageDir)) {
            try {
                EmlArchiveExtractor.ensurePrivateDirectory(this.storageDir);
            } catch (IOException | ReadOnlyFileSystemException | SecurityException e) {
                if (logger != null) {
                    logger.warn("Unable to initialize SOP storage directory {}: {}", this.storageDir, e.getMessage());
                }
            }
        }
    }

    public Path getStorageDir() {
        return storageDir;
    }

    public void restoreActiveOnStartup() {
        synchronized (lock) {
            Path jsonFile = storageDir.resolve(ACTIVE_FILE);
            if (Files.isRegularFile(jsonFile)) {
                restoreFromFile(jsonFile, storageDir.resolve(META_FILE), false);
                return;
            }
            Path fallbackFile = resolveFallbackSopFile();
            if (fallbackFile != null) {
                if (Files.isRegularFile(fallbackFile)) {
                    restoreFromFile(fallbackFile, null, true);
                } else if (logger != null) {
                    logger.warn("Configured Organization SOP fallback file is not a regular file; using shipped default SOP");
                }
            }
        }
    }

    private void restoreFromFile(Path sourceFile, Path metaFile, boolean isReadOnlyFallback) {
        try {
            byte[] bytes = Files.readAllBytes(sourceFile);
            String origName = resolveSafeDisplayFilename(sourceFile);
            String uploadedAt = null;
            if (metaFile != null && Files.isRegularFile(metaFile)) {
                try {
                    JsonObject m = JsonParser.parseString(Files.readString(metaFile, StandardCharsets.UTF_8)).getAsJsonObject();
                    if (m.has("filename") && m.get("filename").isJsonPrimitive()) {
                        origName = m.get("filename").getAsString();
                    } else if (m.has("fileName") && m.get("fileName").isJsonPrimitive()) {
                        origName = m.get("fileName").getAsString();
                    }
                    if (m.has("uploadedAt") && m.get("uploadedAt").isJsonPrimitive()) {
                        uploadedAt = m.get("uploadedAt").getAsString();
                    }
                } catch (Exception metaErr) {
                    if (logger != null) {
                        logger.debug("Ignoring unreadable SOP metadata sidecar: {}", metaErr.getMessage());
                    }
                }
            }
            if (uploadedAt == null || uploadedAt.isBlank()) {
                try {
                    uploadedAt = Files.getLastModifiedTime(sourceFile).toInstant().toString();
                } catch (Exception ignored) {
                    uploadedAt = Instant.now().toString();
                }
            }
            ActiveSopPack restored = parseAndValidate(origName, bytes, uploadedAt);
            this.activeCustom = restored;
            this.lastError = "";
            if (logger != null) {
                logger.info("Restored {} Organization SOP pack '{}' (org='{}', scenarios={}, trainingFlowCustomized={})",
                        isReadOnlyFallback ? "read-only host-mounted" : "custom",
                        restored.packId(),
                        restored.organizationName(),
                        restored.scenarioCount(),
                        restored.trainingFlowCustomized());
            }
        } catch (IllegalArgumentException e) {
            this.activeCustom = null;
            this.lastError = e.getMessage() != null ? e.getMessage() : "Invalid Organization SOP pack";
            if (logger != null) {
                logger.warn("Failed to restore persisted Organization SOP pack (falling back to default): {}",
                        e.getMessage());
            }
        } catch (Exception e) {
            this.activeCustom = null;
            // Never leak host filesystem paths from IOException / AccessDeniedException into user-facing state
            this.lastError = "Unable to read configured Organization SOP pack (falling back to default)";
            if (logger != null) {
                logger.warn("Failed to restore persisted Organization SOP pack (falling back to default): {}",
                        e.getClass().getSimpleName());
            }
        }
    }

    private static Path resolveFallbackSopFile() {
        String configured = System.getProperty(PROP_ORG_SOP_FILE);
        if (configured == null || configured.isBlank()) {
            configured = System.getenv(ENV_ORG_SOP_FILE);
        }
        if (configured == null || configured.isBlank()) {
            return null;
        }
        try {
            return Path.of(configured.trim()).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static String resolveSafeDisplayFilename(Path sourceFile) {
        Path fileNamePath = sourceFile != null ? sourceFile.getFileName() : null;
        if (fileNamePath == null) {
            return ACTIVE_FILE;
        }
        String candidate = EmlPluginHandler.sanitizeOrNull(fileNamePath.toString());
        if (candidate == null || !candidate.toLowerCase(Locale.ROOT).endsWith(".json")) {
            return ACTIVE_FILE;
        }
        return candidate;
    }

    public boolean isCustomActive() {
        return activeCustom != null;
    }

    /**
     * Returns the active SOP document combined with source and upload metadata.
     * Exposes both top-level SOP fields and a nested {@code pack} object so both
     * direct REST consumers and OSCAR Viewer's {@code DefaultSopPack} normalizer work
     * without translation glue.
     */
    public Map<String, Object> getActiveSop() {
        synchronized (lock) {
            ActiveSopPack custom = activeCustom;
            boolean isCustom = custom != null;
            JsonObject doc = isCustom ? custom.document().deepCopy() : defaultSopDocument.deepCopy();

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("source", isCustom ? "custom" : "default");
            out.put("activeSource", isCustom ? "custom" : "builtin");
            out.put("customUploaded", isCustom);
            out.put("customActive", isCustom);
            out.put("trainingFlowCustomized", isCustom && custom.trainingFlowCustomized());
            out.put("uploadedAt", isCustom ? custom.uploadedAt() : null);
            out.put("loadedAt", isCustom ? custom.uploadedAt() : null);
            out.put("filename", isCustom ? custom.filename() : null);
            out.put("fileName", isCustom ? custom.filename() : null);
            out.put("sha256", isCustom ? custom.sha256() : null);
            out.put("backendSupported", true);
            out.put("lastError", lastError);
            out.put("pack", doc);

            // Mirror core SOP keys at top level for direct inspection by API consumers
            for (var entry : doc.entrySet()) {
                if (!out.containsKey(entry.getKey())) {
                    out.put(entry.getKey(), entry.getValue());
                }
            }
            return out;
        }
    }

    /**
     * Returns a compact inventory summary suitable for {@code GET /sensorhub/oscar/extensions}.
     */
    public Map<String, Object> getSummaryJson() {
        synchronized (lock) {
            ActiveSopPack custom = activeCustom;
            boolean isCustom = custom != null;
            JsonObject doc = isCustom ? custom.document() : defaultSopDocument;

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("source", isCustom ? "custom" : "default");
            out.put("activeSource", isCustom ? "custom" : "builtin");
            out.put("customUploaded", isCustom);
            out.put("customActive", isCustom);
            out.put("packId", isCustom ? custom.packId() : getOptString(doc, "packId", DEFAULT_PACK_ID));
            out.put("organizationName", isCustom ? custom.organizationName() : getOptString(doc, "organizationName", DEFAULT_ORG_NAME));
            out.put("revision", isCustom ? custom.revision() : getOptString(doc, "revision", "1.0"));
            out.put("effectiveDate", isCustom ? custom.effectiveDate() : getOptString(doc, "effectiveDate", "2026-01-01"));
            out.put("scenarioCount", isCustom ? custom.scenarioCount() : arraySize(doc, "scenarios"));
            out.put("dispositionGuidanceCount", isCustom ? custom.dispositionGuidanceCount() : arraySize(doc, "dispositionGuidance"));
            out.put("trainingFlowCustomized", isCustom && custom.trainingFlowCustomized());
            out.put("hiddenLabCount", isCustom ? custom.hiddenLabCount() : 0);
            out.put("promotedLabCount", isCustom ? custom.promotedLabCount() : 0);
            out.put("filename", isCustom ? custom.filename() : null);
            out.put("fileName", isCustom ? custom.filename() : null);
            out.put("sha256", isCustom ? custom.sha256() : null);
            out.put("uploadedAt", isCustom ? custom.uploadedAt() : null);
            out.put("loadedAt", isCustom ? custom.uploadedAt() : null);
            out.put("lastError", lastError);
            return out;
        }
    }

    /**
     * Returns a clean, self-contained starter Organization SOP template JSON that
     * organizations can customize and upload back verbatim.
     */
    public String getTemplateJson() {
        JsonObject tpl = defaultSopDocument.deepCopy();
        tpl.addProperty("packId", "site-organization-sop-v1");
        tpl.addProperty("organizationName", "Your Port / Facility Organization Name");
        tpl.addProperty("siteName", "Primary Screening Facility (Replace with Site Name)");
        tpl.addProperty("revision", "1.0");
        tpl.addProperty("effectiveDate", Instant.now().toString().substring(0, 10));
        tpl.addProperty("notes",
                "Customize contactEscalation, contacts, scenarios, doNot warnings, dispositionGuidance examples, "
                        + "and trainingFlow rules, then upload via Runtime Extensions -> Organization SOP.");
        return GSON.toJson(tpl) + "\n";
    }

    /**
     * Validates and atomically persists a custom Organization SOP JSON pack under
     * {@code <extensionsRoot>/sop/organization-sop.json}.
     */
    public Map<String, Object> uploadSop(String filename, byte[] bytes) throws IOException {
        String safeName = sanitizeFilename(filename);
        try {
            ActiveSopPack parsed = parseAndValidate(safeName, bytes, Instant.now().toString());
            String canonicalJson = GSON.toJson(parsed.document()) + "\n";
            byte[] canonicalBytes = canonicalJson.getBytes(StandardCharsets.UTF_8);
            if (canonicalBytes.length > MAX_SOP_BYTES) {
                throw new IllegalArgumentException(
                        "SOP pack exceeds maximum allowed size of " + MAX_SOP_BYTES + " bytes (256 KiB)");
            }

            synchronized (lock) {
                Path activeFile = storageDir.resolve(ACTIVE_FILE);
                if (isStorageReadOnly(activeFile)) {
                    throw new IllegalStateException(READ_ONLY_UPLOAD_MESSAGE);
                }
                Path tmpFile = null;
                Path metaTmp = null;
                try {
                    if (!Files.exists(storageDir)) {
                        EmlArchiveExtractor.ensurePrivateDirectory(storageDir);
                    }
                    tmpFile = storageDir.resolve(ACTIVE_FILE + ".tmp." + System.nanoTime());
                    Files.write(tmpFile, canonicalBytes);
                    moveAtomically(tmpFile, activeFile);
                    tmpFile = null;

                    JsonObject meta = new JsonObject();
                    meta.addProperty("filename", parsed.filename());
                    meta.addProperty("fileName", parsed.filename());
                    meta.addProperty("uploadedAt", parsed.uploadedAt());
                    meta.addProperty("sha256", parsed.sha256());
                    metaTmp = storageDir.resolve(META_FILE + ".tmp." + System.nanoTime());
                    Files.writeString(metaTmp, GSON.toJson(meta) + "\n", StandardCharsets.UTF_8);
                    moveAtomically(metaTmp, storageDir.resolve(META_FILE));
                    metaTmp = null;

                    this.activeCustom = parsed;
                    this.lastError = "";
                } catch (ReadOnlyFileSystemException rofe) {
                    cleanupTempQuietly(tmpFile);
                    cleanupTempQuietly(metaTmp);
                    throw new IllegalStateException(READ_ONLY_UPLOAD_MESSAGE);
                } catch (IOException ioe) {
                    cleanupTempQuietly(tmpFile);
                    cleanupTempQuietly(metaTmp);
                    if (isReadOnlyOrAccessDenied(ioe)) {
                        throw new IllegalStateException(READ_ONLY_UPLOAD_MESSAGE);
                    }
                    throw ioe;
                }
            }
            if (logger != null) {
                logger.info("Activated custom Organization SOP pack '{}' (org='{}', file='{}', scenarios={}, trainingFlowCustomized={})",
                        parsed.packId(), parsed.organizationName(), parsed.filename(), parsed.scenarioCount(),
                        parsed.trainingFlowCustomized());
            }
            return getActiveSop();
        } catch (IllegalArgumentException | SecurityException | IllegalStateException e) {
            this.lastError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            throw e;
        }
    }

    /**
     * Removes any uploaded custom SOP pack and restores the shipped default baseline SOP.
     */
    public Map<String, Object> resetToDefault() throws IOException {
        synchronized (lock) {
            Path activeFile = storageDir.resolve(ACTIVE_FILE);
            if (isStorageReadOnly(activeFile)) {
                this.lastError = READ_ONLY_RESET_MESSAGE;
                throw new IllegalStateException(READ_ONLY_RESET_MESSAGE);
            }
            try {
                Files.deleteIfExists(activeFile);
                Files.deleteIfExists(storageDir.resolve(META_FILE));
            } catch (ReadOnlyFileSystemException rofe) {
                this.lastError = READ_ONLY_RESET_MESSAGE;
                throw new IllegalStateException(READ_ONLY_RESET_MESSAGE);
            } catch (IOException ioe) {
                if (isReadOnlyOrAccessDenied(ioe)) {
                    this.lastError = READ_ONLY_RESET_MESSAGE;
                    throw new IllegalStateException(READ_ONLY_RESET_MESSAGE);
                }
                throw ioe;
            }
            this.activeCustom = null;
            this.lastError = "";
        }
        if (logger != null) {
            logger.info("Reset Organization SOP pack to shipped Standard Radiation Portal SOP (Default)");
        }
        return getActiveSop();
    }

    private boolean isStorageReadOnly(Path activeFile) {
        if (Files.exists(storageDir) && !Files.isWritable(storageDir)) {
            return true;
        }
        return Files.exists(activeFile) && !Files.isWritable(activeFile);
    }

    private static String sanitizeFilename(String raw) {
        if (raw == null || raw.isBlank()) {
            return ACTIVE_FILE;
        }
        String safe = EmlPluginHandler.sanitizeOrNull(raw);
        if (safe == null) {
            throw new IllegalArgumentException("Invalid SOP pack filename: " + raw);
        }
        if (!safe.toLowerCase(Locale.ROOT).endsWith(".json")) {
            throw new IllegalArgumentException("Organization SOP pack must be a .json file: " + safe);
        }
        return safe;
    }

    private static ActiveSopPack parseAndValidate(String safeFilename, byte[] bytes, String uploadedAt) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("SOP pack payload is empty");
        }
        if (bytes.length > MAX_SOP_BYTES) {
            throw new IllegalArgumentException(
                    "SOP pack exceeds maximum allowed size (" + bytes.length + " bytes; limit is 256 KiB)");
        }

        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("SOP pack JSON must not contain NUL bytes");
        }
        rejectUnsafeMarkup("SOP payload", text);

        JsonElement rootEl;
        try {
            rootEl = JsonParser.parseString(text);
        } catch (JsonSyntaxException e) {
            throw new IllegalArgumentException("Invalid SOP pack JSON syntax: " + e.getMessage(), e);
        }
        if (rootEl == null || !rootEl.isJsonObject()) {
            throw new IllegalArgumentException("SOP pack JSON must have a top-level JSON object");
        }
        JsonObject root = rootEl.getAsJsonObject();
        validateNoHtmlRecursively("root", root, 0);

        String orgName = requireStringField(root, "organizationName", 200);
        String packId = getOptString(root, "packId", "custom-organization-sop");
        if (packId.length() > 120) {
            throw new IllegalArgumentException("SOP 'packId' exceeds 120 characters");
        }
        String schemaVersion = getOptString(root, "schemaVersion", SCHEMA_VERSION);
        String revision = getOptString(root, "revision", "1.0");
        String effectiveDate = getOptString(root, "effectiveDate", Instant.now().toString().substring(0, 10));

        // Validate optional top-level scalar strings
        validateOptionalString(root, "schema", 120);
        validateOptionalString(root, "siteName", 200);
        validateOptionalString(root, "summary", 2000);
        validateOptionalString(root, "notes", 2000);

        int scenarioCount = validateScenarios(root);
        int dispCount = validateDispositionGuidance(root);
        validateContacts(root);
        validateContactEscalation(root);
        TrainingFlowSummary trainingFlow = validateTrainingFlow(root);

        if (scenarioCount == 0 && dispCount == 0 && !trainingFlow.customized()) {
            throw new IllegalArgumentException(
                    "SOP pack JSON must include at least one valid entry in 'scenarios', 'dispositionGuidance', or customized 'trainingFlow'");
        }

        // Ensure canonical metadata keys are present on normalized document
        if (!root.has("schema")) {
            root.addProperty("schema", SOP_SCHEMA);
        }
        if (!root.has("version")) {
            root.addProperty("version", 1);
        }
        if (!root.has("schemaVersion")) {
            root.addProperty("schemaVersion", schemaVersion);
        }
        if (!root.has("packId")) {
            root.addProperty("packId", packId);
        }
        if (!root.has("revision")) {
            root.addProperty("revision", revision);
        }
        if (!root.has("effectiveDate")) {
            root.addProperty("effectiveDate", effectiveDate);
        }

        String sha256 = computeSha256Hex(bytes);
        String ts = (uploadedAt != null && !uploadedAt.isBlank()) ? uploadedAt : Instant.now().toString();
        return new ActiveSopPack(
                root,
                packId,
                orgName,
                revision,
                effectiveDate,
                scenarioCount,
                dispCount,
                trainingFlow.customized(),
                trainingFlow.hiddenLabCount(),
                trainingFlow.promotedLabCount(),
                safeFilename,
                sha256,
                ts
        );
    }

    private static int validateScenarios(JsonObject root) {
        if (!root.has("scenarios") || root.get("scenarios").isJsonNull()) {
            return 0;
        }
        if (!root.get("scenarios").isJsonArray()) {
            throw new IllegalArgumentException("SOP 'scenarios' must be a JSON array");
        }
        JsonArray arr = root.getAsJsonArray("scenarios");
        if (arr.size() > MAX_SCENARIOS) {
            throw new IllegalArgumentException("SOP 'scenarios' exceeds maximum count (" + MAX_SCENARIOS + ")");
        }
        Set<String> seenIds = new LinkedHashSet<>();
        for (int i = 0; i < arr.size(); i++) {
            JsonElement el = arr.get(i);
            if (el == null || !el.isJsonObject()) {
                throw new IllegalArgumentException("Scenario at index " + i + " must be a JSON object");
            }
            JsonObject sc = el.getAsJsonObject();
            String id = requireStringField(sc, "id", 80);
            if (!seenIds.add(id)) {
                throw new IllegalArgumentException("Duplicate SOP scenario id: " + id);
            }
            requireStringField(sc, "title", 240);
            if (sc.has("severity") && !sc.get("severity").isJsonNull()) {
                if (!sc.get("severity").isJsonPrimitive() || !sc.get("severity").getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("Scenario '" + id + "' field 'severity' must be a string");
                }
                String sev = sc.get("severity").getAsString().trim().toLowerCase(Locale.ROOT);
                if (!VALID_SEVERITIES.contains(sev)) {
                    throw new IllegalArgumentException(
                            "Scenario '" + id + "' has invalid severity '" + sev + "' (expected critical, high, medium, low, or info)");
                }
            }
            validateOptionalString(sc, "summary", 2000);
            validateOptionalString(sc, "trigger", 1000);
            validateOptionalString(sc, "escalation", 1000);
            validateOptionalStringArray(sc, "triggers", "Scenario '" + id + "'", 20);
            validateRequiredNonEmptyStringArray(sc, "steps", "Scenario '" + id + "'", MAX_STEPS_PER_SCENARIO);
            validateOptionalStringArray(sc, "doNot", "Scenario '" + id + "'", 20);

            if (sc.has("recommendedCodes") && !sc.get("recommendedCodes").isJsonNull()) {
                if (!sc.get("recommendedCodes").isJsonArray()) {
                    throw new IllegalArgumentException("Scenario '" + id + "' field 'recommendedCodes' must be an array");
                }
                for (JsonElement codeEl : sc.getAsJsonArray("recommendedCodes")) {
                    if (codeEl == null || !codeEl.isJsonPrimitive() || !codeEl.getAsJsonPrimitive().isNumber()) {
                        throw new IllegalArgumentException(
                                "Scenario '" + id + "' field 'recommendedCodes' must contain numeric disposition codes");
                    }
                }
            }

            // Ensure trigger string is populated if caller provided triggers[] array
            if ((!sc.has("trigger") || sc.get("trigger").isJsonNull())
                    && sc.has("triggers") && sc.get("triggers").isJsonArray()
                    && !sc.getAsJsonArray("triggers").isEmpty()) {
                StringBuilder joined = new StringBuilder();
                for (JsonElement t : sc.getAsJsonArray("triggers")) {
                    if (!joined.isEmpty()) {
                        joined.append(" | ");
                    }
                    joined.append(t.getAsString().trim());
                }
                sc.addProperty("trigger", joined.toString());
            }
        }
        return arr.size();
    }

    private static int validateDispositionGuidance(JsonObject root) {
        if (!root.has("dispositionGuidance") || root.get("dispositionGuidance").isJsonNull()) {
            return 0;
        }
        if (!root.get("dispositionGuidance").isJsonArray()) {
            throw new IllegalArgumentException("SOP 'dispositionGuidance' must be a JSON array");
        }
        JsonArray arr = root.getAsJsonArray("dispositionGuidance");
        if (arr.size() > MAX_DISPOSITION_ENTRIES) {
            throw new IllegalArgumentException(
                    "SOP 'dispositionGuidance' exceeds maximum count (" + MAX_DISPOSITION_ENTRIES + ")");
        }
        Set<Integer> seenCodes = new LinkedHashSet<>();
        for (int i = 0; i < arr.size(); i++) {
            JsonElement el = arr.get(i);
            if (el == null || !el.isJsonObject()) {
                throw new IllegalArgumentException("dispositionGuidance entry at index " + i + " must be a JSON object");
            }
            JsonObject d = el.getAsJsonObject();
            if (!d.has("code") || !d.get("code").isJsonPrimitive() || !d.get("code").getAsJsonPrimitive().isNumber()) {
                throw new IllegalArgumentException("dispositionGuidance entry at index " + i + " must have a numeric 'code'");
            }
            int code = d.get("code").getAsInt();
            if (code < 1 || code > 99_999) {
                throw new IllegalArgumentException("dispositionGuidance code out of range (1..99999): " + code);
            }
            if (!seenCodes.add(code)) {
                throw new IllegalArgumentException("Duplicate dispositionGuidance code: " + code);
            }
            requireStringField(d, "label", 200);
            requireStringField(d, "whenToUse", 1000);
            validateOptionalString(d, "group", 120);
            validateOptionalString(d, "example", 1000);
            validateOptionalString(d, "doNotConfuseWith", 1000);
        }
        return arr.size();
    }

    private static void validateContacts(JsonObject root) {
        if (!root.has("contacts") || root.get("contacts").isJsonNull()) {
            return;
        }
        if (!root.get("contacts").isJsonArray()) {
            throw new IllegalArgumentException("SOP 'contacts' must be a JSON array");
        }
        JsonArray arr = root.getAsJsonArray("contacts");
        if (arr.size() > MAX_CONTACTS) {
            throw new IllegalArgumentException("SOP 'contacts' exceeds maximum count (" + MAX_CONTACTS + ")");
        }
        for (int i = 0; i < arr.size(); i++) {
            JsonElement el = arr.get(i);
            if (el == null || !el.isJsonObject()) {
                throw new IllegalArgumentException("SOP contact at index " + i + " must be a JSON object");
            }
            JsonObject c = el.getAsJsonObject();
            requireStringField(c, "role", 160);
            validateOptionalString(c, "channel", 240);
            validateOptionalString(c, "whenToContact", 600);
        }
    }

    private static void validateContactEscalation(JsonObject root) {
        if (!root.has("contactEscalation") || root.get("contactEscalation").isJsonNull()) {
            return;
        }
        JsonElement el = root.get("contactEscalation");
        if (!el.isJsonObject() && !el.isJsonArray() && !(el.isJsonPrimitive() && el.getAsJsonPrimitive().isString())) {
            throw new IllegalArgumentException("SOP 'contactEscalation' must be a string, object, or array");
        }
    }

    private static TrainingFlowSummary validateTrainingFlow(JsonObject root) {
        if (!root.has("trainingFlow") || root.get("trainingFlow").isJsonNull()) {
            root.add("trainingFlow", buildDefaultTrainingFlow());
            return new TrainingFlowSummary(false, 0, 0);
        }
        JsonElement tfEl = root.get("trainingFlow");
        if (!tfEl.isJsonObject()) {
            throw new IllegalArgumentException("SOP 'trainingFlow' must be a JSON object");
        }
        JsonObject tf = tfEl.getAsJsonObject();

        boolean autoHide = false;
        if (tf.has("autoHideDisabledFeatures") && !tf.get("autoHideDisabledFeatures").isJsonNull()) {
            JsonElement autoEl = tf.get("autoHideDisabledFeatures");
            if (!autoEl.isJsonPrimitive() || !autoEl.getAsJsonPrimitive().isBoolean()) {
                throw new IllegalArgumentException("SOP 'trainingFlow.autoHideDisabledFeatures' must be a boolean");
            }
            autoHide = autoEl.getAsBoolean();
        }

        Set<String> hiddenSet = validateLabIdArray(tf, "hiddenLabIds", MAX_HIDDEN_LABS);
        Set<String> promotedSet = validateLabIdArray(tf, "promotedSpecialtyLabIds", MAX_PROMOTED_LABS);
        // Hidden labs always take precedence over promoted specialty labs.
        promotedSet.removeAll(hiddenSet);

        JsonObject normalizedNotes = new JsonObject();
        if (tf.has("siteNotesByLabId") && !tf.get("siteNotesByLabId").isJsonNull()) {
            JsonElement notesEl = tf.get("siteNotesByLabId");
            if (!notesEl.isJsonObject()) {
                throw new IllegalArgumentException("SOP 'trainingFlow.siteNotesByLabId' must be a JSON object");
            }
            JsonObject notesObj = notesEl.getAsJsonObject();
            if (notesObj.size() > MAX_SITE_NOTES_BY_LAB) {
                throw new IllegalArgumentException(
                        "SOP 'trainingFlow.siteNotesByLabId' exceeds maximum count (" + MAX_SITE_NOTES_BY_LAB + ")");
            }
            for (var entry : notesObj.entrySet()) {
                String labId = entry.getKey();
                if (labId == null || !LAB_ID_PATTERN.matcher(labId).matches()) {
                    throw new IllegalArgumentException(
                            "Invalid lab ID key in 'trainingFlow.siteNotesByLabId': '" + labId + "'");
                }
                JsonElement noteValEl = entry.getValue();
                if (noteValEl == null || !noteValEl.isJsonPrimitive() || !noteValEl.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException(
                            "SOP 'trainingFlow.siteNotesByLabId." + labId + "' must be a non-empty string");
                }
                String noteVal = noteValEl.getAsString().trim();
                if (noteVal.isEmpty()) {
                    throw new IllegalArgumentException(
                            "SOP 'trainingFlow.siteNotesByLabId." + labId + "' must not be blank");
                }
                if (noteVal.length() > MAX_SITE_NOTE_LENGTH) {
                    throw new IllegalArgumentException(
                            "SOP 'trainingFlow.siteNotesByLabId." + labId + "' exceeds " + MAX_SITE_NOTE_LENGTH + " characters");
                }
                normalizedNotes.addProperty(labId, noteVal);
            }
        }

        JsonObject normalized = new JsonObject();
        normalized.addProperty("autoHideDisabledFeatures", autoHide);
        normalized.add("hiddenLabIds", toJsonStringArray(hiddenSet));
        normalized.add("promotedSpecialtyLabIds", toJsonStringArray(promotedSet));
        normalized.add("siteNotesByLabId", normalizedNotes);
        root.add("trainingFlow", normalized);

        boolean customized = autoHide
                || !hiddenSet.isEmpty()
                || !promotedSet.isEmpty()
                || normalizedNotes.size() > 0;
        return new TrainingFlowSummary(customized, hiddenSet.size(), promotedSet.size());
    }

    private static Set<String> validateLabIdArray(JsonObject tf, String fieldName, int maxItems) {
        Set<String> result = new LinkedHashSet<>();
        if (!tf.has(fieldName) || tf.get(fieldName).isJsonNull()) {
            return result;
        }
        JsonElement el = tf.get(fieldName);
        if (!el.isJsonArray()) {
            throw new IllegalArgumentException("SOP 'trainingFlow." + fieldName + "' must be a JSON array");
        }
        JsonArray arr = el.getAsJsonArray();
        if (arr.size() > maxItems) {
            throw new IllegalArgumentException(
                    "SOP 'trainingFlow." + fieldName + "' exceeds maximum count (" + maxItems + ")");
        }
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException(
                        "SOP 'trainingFlow." + fieldName + "[" + i + "]' must be a non-empty string");
            }
            String labId = item.getAsString().trim();
            if (labId.isEmpty() || !LAB_ID_PATTERN.matcher(labId).matches()) {
                throw new IllegalArgumentException(
                        "Invalid lab ID in 'trainingFlow." + fieldName + "[" + i + "]': '" + labId + "'");
            }
            result.add(labId);
        }
        return result;
    }

    private static JsonArray toJsonStringArray(Set<String> items) {
        JsonArray arr = new JsonArray();
        for (String item : items) {
            arr.add(item);
        }
        return arr;
    }

    private static JsonObject buildDefaultTrainingFlow() {
        JsonObject tf = new JsonObject();
        tf.addProperty("autoHideDisabledFeatures", false);
        tf.add("hiddenLabIds", new JsonArray());
        tf.add("promotedSpecialtyLabIds", new JsonArray());
        tf.add("siteNotesByLabId", new JsonObject());
        return tf;
    }

    private static void validateNoHtmlRecursively(String path, JsonElement el, int depth) {
        if (depth > 16) {
            throw new IllegalArgumentException("SOP pack JSON nesting depth exceeds maximum limit (16)");
        }
        if (el == null || el.isJsonNull()) {
            return;
        }
        if (el.isJsonPrimitive()) {
            JsonPrimitive prim = el.getAsJsonPrimitive();
            if (prim.isString()) {
                rejectUnsafeMarkup(path, prim.getAsString());
            }
        } else if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                validateNoHtmlRecursively(path + "[" + i + "]", arr.get(i), depth + 1);
            }
        } else if (el.isJsonObject()) {
            for (var entry : el.getAsJsonObject().entrySet()) {
                rejectUnsafeMarkup(path + "." + entry.getKey(), entry.getKey());
                validateNoHtmlRecursively(path + "." + entry.getKey(), entry.getValue(), depth + 1);
            }
        }
    }

    private static void rejectUnsafeMarkup(String fieldPath, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        if (SCRIPT_OPEN_PATTERN.matcher(value).find()
                || HTML_TAG_PATTERN.matcher(value).find()
                || HTML_COMMENT_PATTERN.matcher(value).find()
                || DANGEROUS_URI_PATTERN.matcher(value).find()
                || INLINE_EVENT_HANDLER_PATTERN.matcher(value).find()) {
            throw new IllegalArgumentException(
                    "Rejected disallowed HTML/script markup in SOP field '" + fieldPath + "'");
        }
    }

    private static String requireStringField(JsonObject obj, String key, int maxLen) {
        if (!obj.has(key) || !obj.get(key).isJsonPrimitive() || !obj.get(key).getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("SOP JSON missing required string field '" + key + "'");
        }
        String val = obj.get(key).getAsString().trim();
        if (val.isEmpty()) {
            throw new IllegalArgumentException("SOP JSON field '" + key + "' must not be blank");
        }
        if (val.length() > maxLen) {
            throw new IllegalArgumentException("SOP JSON field '" + key + "' exceeds " + maxLen + " characters");
        }
        return val;
    }

    private static void validateOptionalString(JsonObject obj, String key, int maxLen) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return;
        }
        if (!obj.get(key).isJsonPrimitive() || !obj.get(key).getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("SOP JSON field '" + key + "' must be a string");
        }
        String val = obj.get(key).getAsString();
        if (val.length() > maxLen) {
            throw new IllegalArgumentException("SOP JSON field '" + key + "' exceeds " + maxLen + " characters");
        }
    }

    private static void validateRequiredNonEmptyStringArray(JsonObject obj, String key, String owner, int maxItems) {
        if (!obj.has(key) || !obj.get(key).isJsonArray()) {
            throw new IllegalArgumentException(owner + " must include a non-empty '" + key + "' string array");
        }
        JsonArray arr = obj.getAsJsonArray(key);
        if (arr.isEmpty()) {
            throw new IllegalArgumentException(owner + " field '" + key + "' must not be empty");
        }
        validateStringArrayElements(arr, owner + "." + key, maxItems);
    }

    private static void validateOptionalStringArray(JsonObject obj, String key, String owner, int maxItems) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return;
        }
        if (!obj.get(key).isJsonArray()) {
            throw new IllegalArgumentException(owner + " field '" + key + "' must be a JSON array of strings");
        }
        validateStringArrayElements(obj.getAsJsonArray(key), owner + "." + key, maxItems);
    }

    private static void validateStringArrayElements(JsonArray arr, String path, int maxItems) {
        if (arr.size() > maxItems) {
            throw new IllegalArgumentException(path + " exceeds maximum count (" + maxItems + ")");
        }
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()
                    || item.getAsString().trim().isEmpty()) {
                throw new IllegalArgumentException(path + "[" + i + "] must be a non-empty string");
            }
            if (item.getAsString().length() > 1000) {
                throw new IllegalArgumentException(path + "[" + i + "] exceeds 1000 characters");
            }
        }
    }

    private static String getOptString(JsonObject obj, String key, String fallback) {
        if (obj != null && obj.has(key) && obj.get(key).isJsonPrimitive()) {
            String v = obj.get(key).getAsString().trim();
            if (!v.isEmpty()) {
                return v;
            }
        }
        return fallback;
    }

    private static int arraySize(JsonObject obj, String key) {
        if (obj != null && obj.has(key) && obj.get(key).isJsonArray()) {
            return obj.getAsJsonArray(key).size();
        }
        return 0;
    }

    private static String computeSha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    private static void moveAtomically(Path src, Path dst) throws IOException {
        try {
            Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void cleanupTempQuietly(Path tmp) {
        if (tmp == null) {
            return;
        }
        try {
            Files.deleteIfExists(tmp);
        } catch (Exception ignored) {
        }
    }

    private static boolean isReadOnlyOrAccessDenied(IOException ioe) {
        if (ioe instanceof AccessDeniedException) {
            return true;
        }
        if (ioe instanceof FileSystemException fse) {
            String reason = fse.getReason();
            if (reason != null) {
                String lower = reason.toLowerCase(Locale.ROOT);
                if (lower.contains("read-only")
                        || lower.contains("read only")
                        || lower.contains("permission denied")
                        || lower.contains("access is denied")
                        || lower.contains("operation not permitted")
                        || lower.contains("device or resource busy")) {
                    return true;
                }
            }
        }
        String msg = ioe.getMessage();
        if (msg != null) {
            String lower = msg.toLowerCase(Locale.ROOT);
            return lower.contains("read-only")
                    || lower.contains("read only")
                    || lower.contains("permission denied")
                    || lower.contains("access is denied")
                    || lower.contains("operation not permitted")
                    || lower.contains("device or resource busy");
        }
        return false;
    }

    private static JsonObject buildDefaultSopDocument() {
        JsonObject root = new JsonObject();
        root.addProperty("schema", SOP_SCHEMA);
        root.addProperty("version", 1);
        root.addProperty("schemaVersion", SCHEMA_VERSION);
        root.addProperty("packId", DEFAULT_PACK_ID);
        root.addProperty("organizationName", DEFAULT_ORG_NAME);
        root.addProperty("siteName", "Default Operational Baseline (Replace with Site SOP)");
        root.addProperty("effectiveDate", "2026-01-01");
        root.addProperty("revision", "1.0");
        root.addProperty("summary",
                "Standardized plain-language radiation portal triage procedures shipped with OSCAR. "
                        + "Administrators can upload a custom Organization SOP (.json) under Runtime Extensions "
                        + "to customize escalation contacts, triage steps, and local disposition code guidance.");

        JsonObject escalation = new JsonObject();
        escalation.addProperty("shiftSupervisor", "Gatehouse Lead / Shift Supervisor Desk (Primary Radio)");
        escalation.addProperty("secondaryInspection", "Secondary Inspection Bay / Radiation Safety Officer (RSO)");
        escalation.addProperty("maintenance", "Site Maintenance Technician / NMT Handoff Desk");
        escalation.addProperty("reachback", "National Reachback Operations Desk (Phone or Air-Gapped QR Transfer)");
        root.add("contactEscalation", escalation);

        JsonArray contacts = new JsonArray();
        contacts.add(contactObj(
                "Shift Supervisor / Gatehouse Lead",
                "Primary Gatehouse Radio / Shift Desk Extension",
                "Any Neutron or Gamma+Neutron alarm, shielded/suspicious cargo, unresolved primary alarm, or lane cabinet tamper."));
        contacts.add(contactObj(
                "Secondary Inspection / Radiation Safety Officer (RSO)",
                "Secondary Inspection Bay Hotline / RSO On-Call",
                "Vehicle diverted for handheld RIID (.n42) spectroscopy, Cargo X-Ray High-Z verification, or confirmed Code 1/2 Real Alarm."));
        contacts.add(contactObj(
                "Site Maintenance Technician / NMT Support",
                "Maintenance Dispatch / NMT Handoff Package",
                "Persistent Gamma High/Low or Neutron High faults, offline RPM/camera streams, or predictive diagnostics alerts on /health."));
        contacts.add(contactObj(
                "Reachback / National Operations Desk",
                "Reachback Phone / Air-Gapped QR Alarm Transfer",
                "Unidentified or SNM isotope spectra (U-235, Pu-239), High-Z shielded anomalies, or cross-site multi-pass escalations."));
        root.add("contacts", contacts);

        JsonArray scenarios = new JsonArray();
        scenarios.add(scenarioObj(
                "neutron-snm",
                "critical",
                "Neutron or Gamma+Neutron Alarm (Potential SNM)",
                "Highest-priority radiation alarm indicating possible Special Nuclear Material (SNM) or an unshielded neutron source. OSCAR never auto-clears Neutron alarms.",
                List.of(
                        "Dashboard top-priority row with Status = Neutron or Gamma & Neutron",
                        "Global red Active Alarm Banner reporting Neutron counts above background"
                ),
                List.of(
                        "Hold the vehicle immediately at the gate or escort directly to Secondary Inspection following site security posture.",
                        "Notify the Shift Supervisor and Radiation Safety Officer (RSO) immediately — never clear a Neutron alarm solo.",
                        "Open Event Details to verify max neutron count rate, neutron background, 5-frame camera sequence, and any correlated Cargo X-Ray (WCO UFF) High-Z shielding.",
                        "Keep Secondary Inspection set to Requested until handheld neutron/RIID survey and .n42 spectroscopy verification complete.",
                        "Attach the secondary .n42 spectrum, tag confirmed isotopes, enter complete shift notes, and submit the verified Disposition Code with supervisor sign-off."
                ),
                List.of(
                        "Do NOT bulk-adjudicate or clear a Neutron alarm without verified secondary handheld neutron/RIID measurements.",
                        "Do NOT classify a Neutron alarm as NORM (Code 4) or Medical Isotope (Code 3) — neither emits neutrons.",
                        "Do NOT release the vehicle if simultaneous Gamma suppression (dense shielding) accompanies Neutron counts."
                ),
                List.of(1, 2, 5, 7),
                "Mandatory immediate escalation to Shift Supervisor, RSO, and Reachback Operations Desk."
        ));

        scenarios.add(scenarioObj(
                "gamma-point-source",
                "high",
                "Localized Gamma Point-Source Alarm (Primary Review & Secondary Diversion)",
                "Actionable gamma-only alarm appearing bold in the Dashboard queue. Inspect video, count shape, OCR identity, and cargo manifest before deciding to clear or divert.",
                List.of(
                        "Dashboard active alarm row with Status = Gamma (unadjudicated)",
                        "Sharp localized gamma spike in one or two detector panels rather than uniform cargo elevation"
                ),
                List.of(
                        "Click the bold alarm row on Dashboard (/) to open Event Preview or full Event Details.",
                        "Review all 5 retained camera frames (frame-01 through frame-05) and confirm the exact vehicle, container, or pedestrian.",
                        "Inspect the gamma count curve against background (NSIGMA) and check whether the peak is localized (possible point source or medical patient) or broad and uniform (possible NORM).",
                        "Confirm OCR-suggested Container ID / License Plate, check Multi-Pass Vehicle History, and inspect correlated Cargo X-Ray (WCO UFF) when enabled.",
                        "If verified innocent (Medical Code 3, NORM Code 4, or Declared Shipment Code 5), submit the matching Disposition Code and shift notes; otherwise set Secondary Inspection = Requested and divert the vehicle."
                ),
                List.of(
                        "Do NOT click Acknowledge and walk away — Acknowledge only clears the unread bold indicator and never adjudicates the alarm.",
                        "Do NOT select Code 6 (Physical Inspection Negative) or Code 7 (RIID Background Only) without completing the corresponding secondary check.",
                        "Do NOT release a vehicle showing an unexplained High-Z X-ray shielding anomaly without secondary inspection."
                ),
                List.of(1, 2, 3, 4, 5, 6, 7),
                "Divert to Secondary Inspection / notify Shift Supervisor whenever source identity cannot be confirmed at primary."
        ));

        scenarios.add(scenarioObj(
                "norm-and-extended",
                "medium",
                "NORM Cargo (Code 4), Medical Pass (Code 3), EML Auto-Release (Code 9999) & Extended Occupancy (Code 9998)",
                "Distinguish routine innocent NORM/medical transits and stalled-vehicle holds from real threats while auditing OSCAR automated adjudications.",
                List.of(
                        "Uniform 4-panel gamma elevation across bulk cargo (potash K-40, granite, ceramic tile, cat litter)",
                        "Passenger vehicle with recent medical nuclear imaging patient (e.g., Tc-99m, I-131)",
                        "Automated Code 9999 (EML Non-Threat) or Code 9998 (Extended Occupancy Gamma) row in Events"
                ),
                List.of(
                        "For bulk cargo with uniform gamma profile, verify shipping manifest and vehicle visuals (e.g., flatbed masonry/fertilizer) before recording Code 4 (NORM Found).",
                        "For passenger vehicles where the driver or passenger reports a recent medical isotope procedure, follow local privacy/verification procedure and record Code 3 (Medical Isotope Found).",
                        "For licensed, placarded radioactive transport with valid transport documents, record Code 5 (Declared Shipment of Radioactive Material) — never Code 4 or False Alarm.",
                        "For Code 9998 Extended Occupancy holds, verify on Live Lane View that traffic cleared and no Neutron trigger occurred; audit Code 9999/9998 rows periodically in Events."
                ),
                List.of(
                        "Do NOT confuse Code 4 (unregulated natural NORM) with Code 5 (declared/licensed radioactive shipment) or Code 6/7 (false alarm — no material present).",
                        "Do NOT ignore recurring Extended Occupancy faults on an empty lane — misaligned occupancy beams can mask real transits.",
                        "Do NOT override a Neutron escalation as NORM or Extended Occupancy."
                ),
                List.of(3, 4, 5, 9999, 9998),
                "Escalate to Secondary Inspection if manifest, vehicle type, or spatial count profile contradicts benign NORM or medical expectations."
        ));

        scenarios.add(scenarioObj(
                "detector-fault-offline",
                "high",
                "Detector Fault (GH / GL / NH), Offline Lane, or Cabinet Tamper (TT)",
                "A faulted, tampered, or offline portal cannot reliably screen traffic. Check Status of Health (/health) and protect lane screening integrity immediately.",
                List.of(
                        "Red Fault - Gamma High (GH), Gamma Low (GL), or Neutron High (NH) indicator",
                        "Tamper: Active (TT) enclosure alert or Offline RPM / Camera status on /health"
                ),
                List.of(
                        "Open Status of Health (/health) immediately to verify which lane and subsystem (RPM, camera, tamper switch, or host) is impacted.",
                        "Treat passes through a faulted or offline portal as UNVERIFIED until health returns to normal; divert traffic to an operational lane where possible.",
                        "For Cabinet Tamper (TT), physically inspect the detector enclosure and notify the Shift Supervisor before clearing tamper.",
                        "Review Maintenance Issues (/health?tab=issues) for plain-language diagnostic causes and recommended checks, then Defer to Maintenance or export an NMT Handoff package."
                ),
                List.of(
                        "Do NOT remotely clear a Cabinet Tamper (TT) without physical verification that the cabinet is intact and authorized.",
                        "Do NOT mark a hardware failure Resolved before a technician physically completes the repair — use Defer to Maintenance."
                ),
                List.of(9, 10),
                "Notify Shift Supervisor immediately on Tamper (record Code 10 if unauthorized) and dispatch Site Maintenance / NMT for detector faults."
        ));

        scenarios.add(scenarioObj(
                "ups-power-loss",
                "critical",
                "Facility UPS Power Loss & Graceful Controlled Shutdown",
                "Protect ongoing alarm screening and prevent database/Parquet corruption when utility power fails and the server transitions to UPS battery.",
                List.of(
                        "Global red or amber UPS Power-Loss Banner across OSCAR Viewer",
                        "UPS On Battery / Low Battery warning in Status of Health (/health?tab=infrastructure)"
                ),
                List.of(
                        "Check remaining UPS battery charge and estimated runtime in Status of Health (/health?tab=infrastructure).",
                        "Complete and submit any open adjudications immediately before battery reaches the configured controlled-shutdown threshold.",
                        "Allow OSCAR's automated UPS shutdown daemon to execute PostgreSQL CHECKPOINT and clean container shutdown when battery becomes critical.",
                        "Notify Site Facilities and Shift Supervisor to activate backup generator power or manual handheld screening protocols."
                ),
                List.of(
                        "Do NOT pull power cables or force-reset the OSCAR host while controlled UPS shutdown is running.",
                        "Do NOT leave critical Neutron/SNM adjudications unsubmitted in browser drafts during an active power outage."
                ),
                List.of(1, 2, 11),
                "Alert Site Facilities / Electrical Maintenance and Shift Supervisor immediately upon sustained utility power loss."
        ));

        scenarios.add(scenarioObj(
                "hub-network-offline",
                "medium",
                "Federation Hub / WAN / OIDC Outage & Offline Fail-Safe Operations",
                "Keep primary gatehouse screening, adjudication, and reachback handoff uninterrupted when WAN links, VPN tunnels, or central SSO go offline.",
                List.of(
                        "Federation Hub / remote node unreachable or OIDC SSO login unavailable",
                        "WAN outage banner or secondary reachback server unreachable"
                ),
                List.of(
                        "Continue local gatehouse screening uninterrupted — OSCAR stores all observations, video, and adjudications locally on the site server.",
                        "Sign in using your local OSCAR username/password or offline FIDO2 Passkey if central Federation Hub OIDC SSO is unreachable.",
                        "To share priority alarm packets with reachback or secondary booths without network connectivity, export an offline QR code or .oscar-alarm.json bundle via Alarm Transfer (/alarm-transfer).",
                        "Once network connectivity returns, verify remote node sync status on Status of Health (/health)."
                ),
                List.of(
                        "Do NOT halt lane screening or wait for cloud/Hub SSO recovery during an active alarm — local authentication works 100% offline.",
                        "Do NOT email raw unredacted screenshots over personal devices when OSCAR's built-in Alarm Transfer bundle is available."
                ),
                List.of(1, 2, 11),
                "Notify Site IT / Network Operations and Shift Supervisor if WAN or Federation Hub outage persists."
        ));
        root.add("scenarios", scenarios);

        JsonArray disp = new JsonArray();
        disp.add(dispositionObj(
                1, "Real Alarm", "Code 1: Contraband Found",
                "Secondary inspection confirmed illicit, undeclared, or prohibited radioactive/nuclear material (e.g., SNM or contraband source).",
                "Handheld RIID confirmed unmanifested U-235, Pu-239, or concealed Cs-137 source inside commercial cargo.",
                "Never use for legally declared/licensed shipments (Code 5) or verified benign natural cargo (Code 4)."
        ));
        disp.add(dispositionObj(
                2, "Real Alarm", "Code 2: Other (Real Alarm)",
                "Confirmed real radioactive source or high-suspicion shielded/undeclared industrial anomaly requiring security/RSO action outside Code 1.",
                "Undeclared industrial radiography source (Ir-192/Co-60) or dense shielded High-Z cargo anomaly held for RSO/reachback resolution.",
                "Distinct from Code 6 (Physical Inspection Negative) — NEVER downgrade shielded or suspicious cargo to a False Alarm."
        ));
        disp.add(dispositionObj(
                3, "Innocent Alarm", "Code 3: Medical Isotope Found",
                "Gamma-only alarm verified as a driver, passenger, or patient recently treated with a diagnostic or therapeutic radiopharmaceutical.",
                "Passenger sedan driver (plate MED42) with recent Tc-99m cardiac stress test or I-131 thyroid therapy confirmed by secondary check.",
                "Never use if Neutron counts are elevated or the source is located in commercial cargo rather than a person."
        ));
        disp.add(dispositionObj(
                4, "Innocent Alarm", "Code 4: NORM Found",
                "Gamma alarm confirmed as Naturally Occurring Radioactive Material (unregulated benign natural isotopes in bulk commercial cargo).",
                "Flatbed or container carrying potash fertilizer (K-40), granite slabs, ceramic tile, or kitty litter matching uniform gamma profile and manifest.",
                "Clearly distinct from Code 5 (licensed/declared radioactive shipment), Code 6 (physical inspection negative — no material present), and Code 7 (RIID background only)."
        ));
        disp.add(dispositionObj(
                5, "Innocent Alarm", "Code 5: Declared Shipment of Radioactive Material",
                "Authorized, properly manifested and placarded commercial, medical, or industrial radioactive shipment verified against transport paperwork.",
                "Licensed radiopharmaceutical courier or manifested industrial gauge carrying valid UN transport papers and DOT/ADR placards.",
                "Clearly distinct from Code 4 (unregulated natural NORM) and Codes 6–8 (False Alarm — real radioactive material IS present, just authorized and declared)."
        ));
        disp.add(dispositionObj(
                6, "False Alarm", "Code 6: Physical Inspection Negative",
                "Thorough physical secondary inspection of the vehicle and cargo confirmed NO radioactive source and NO undeclared shielding explaining the alarm.",
                "Inspected empty flatbed or opened van thoroughly verified with zero source and zero shielded compartments after a transient portal spike.",
                "Do NOT confuse with shielded/suspicious cargo (use Code 2 Real Alarm or escalate!) and do NOT use if dense cargo could not be inspected."
        ));
        disp.add(dispositionObj(
                7, "False Alarm", "Code 7: RIID/ASP Indicates Background Only",
                "Secondary handheld RIID or spectroscopic portal measured strictly ambient background with no elevated isotope signature across the vehicle.",
                "Rain/radon washout or momentary detector noise where a completed handheld RIID sweep confirms ambient background only.",
                "Requires an actual completed RIID/ASP measurement — do NOT use for unresolved alarms where no secondary scan occurred (escalate or log Code 11 with incident notes)."
        ));
        disp.add(dispositionObj(
                8, "False Alarm", "Code 8: Other (False Alarm)",
                "Confirmed false alarm caused by an identified non-source factor outside Codes 6 and 7.",
                "Adjacent-lane cross-talk from a verified medical isotope vehicle passing the neighboring portal at the same second.",
                "Document the verified non-source cause explicitly in shift notes."
        ));
        disp.add(dispositionObj(
                9, "Test/Maintenance", "Code 9: Authorized Test, Maintenance, or Training Activity",
                "Scheduled detector calibration, check-source verification, technician service work, or authorized operator training drill.",
                "Maintenance technician walking a logged check source through Lane 01 during scheduled preventive maintenance.",
                "Never select without confirmed authorization from the Shift Supervisor or active maintenance work order."
        ));
        disp.add(dispositionObj(
                10, "Tamper/Fault", "Code 10: Unauthorized Activity",
                "Unauthorized opening of a detector cabinet, physical tampering, or deliberate interference with portal screening equipment.",
                "Cabinet tamper switch (TT) triggered with no scheduled maintenance ticket on file.",
                "Use Code 9 for authorized technician cabinet access; notify security and Shift Supervisor immediately for Code 10."
        ));
        disp.add(dispositionObj(
                11, "Other", "Code 11: Other",
                "Exceptional or unresolved cases not covered by Codes 1–10 (for example, external agency follow-up or drive-off incident when no custom 101+ code applies).",
                "Vehicle departed lane before secondary diversion; security broadcast issued and supervisor incident ticket logged.",
                "Always include full explanatory notes and supervisor/incident references — never leave shift notes blank."
        ));
        root.add("dispositionGuidance", disp);
        root.add("trainingFlow", buildDefaultTrainingFlow());

        root.addProperty("notes",
                "Administrators can customize every scenario, contact channel, disposition guidance entry, and trainingFlow rule by "
                        + "uploading an Organization SOP Pack (.json) in Runtime Extensions -> Organization SOP.");
        return root;
    }

    private static JsonObject contactObj(String role, String channel, String whenToContact) {
        JsonObject c = new JsonObject();
        c.addProperty("role", role);
        c.addProperty("channel", channel);
        c.addProperty("whenToContact", whenToContact);
        return c;
    }

    private static JsonObject scenarioObj(
            String id,
            String severity,
            String title,
            String summary,
            List<String> triggers,
            List<String> steps,
            List<String> doNot,
            List<Integer> recommendedCodes,
            String escalation
    ) {
        JsonObject sc = new JsonObject();
        sc.addProperty("id", id);
        sc.addProperty("severity", severity);
        sc.addProperty("title", title);
        sc.addProperty("summary", summary);
        sc.addProperty("trigger", String.join(" | ", triggers));
        JsonArray trigArr = new JsonArray();
        for (String t : triggers) {
            trigArr.add(t);
        }
        sc.add("triggers", trigArr);
        JsonArray stepsArr = new JsonArray();
        for (String s : steps) {
            stepsArr.add(s);
        }
        sc.add("steps", stepsArr);
        JsonArray doNotArr = new JsonArray();
        for (String d : doNot) {
            doNotArr.add(d);
        }
        sc.add("doNot", doNotArr);
        JsonArray codesArr = new JsonArray();
        for (Integer c : recommendedCodes) {
            codesArr.add(c);
        }
        sc.add("recommendedCodes", codesArr);
        sc.addProperty("escalation", escalation);
        return sc;
    }

    private static JsonObject dispositionObj(
            int code,
            String group,
            String label,
            String whenToUse,
            String example,
            String doNotConfuseWith
    ) {
        JsonObject d = new JsonObject();
        d.addProperty("code", code);
        d.addProperty("group", group);
        d.addProperty("label", label);
        d.addProperty("whenToUse", whenToUse);
        d.addProperty("example", example);
        d.addProperty("doNotConfuseWith", doNotConfuseWith);
        return d;
    }
}
