/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.botts.api.service.bucket.IBucketStore;
import com.botts.impl.service.oscar.Constants;
import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.diagnostics.SupportBundleRedactor;
import com.botts.impl.service.oscar.eml.EmlPluginHandler;
import com.botts.impl.service.oscar.siteinfo.SiteDiagramConfig;
import com.botts.impl.service.oscar.siteinfo.SitemapDiagramHandler;
import com.botts.impl.service.oscar.spreadsheet.SpreadsheetHandler;
import com.botts.impl.service.oscar.spreadsheet.SpreadsheetParser;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.config.AspectRPMConfig;
import com.botts.impl.system.lane.config.AxisCameraConfig;
import com.botts.impl.system.lane.config.CustomCameraConfig;
import com.botts.impl.system.lane.config.FFMpegConfig;
import com.botts.impl.system.lane.config.LaneConfig;
import com.botts.impl.system.lane.config.LaneOptionsConfig;
import com.botts.impl.system.lane.config.PhoneRPMConfig;
import com.botts.impl.system.lane.config.RPMConfig;
import com.botts.impl.system.lane.config.RS350RPMConfig;
import com.botts.impl.system.lane.config.RapiscanRPMConfig;
import com.botts.impl.system.lane.config.SonyCameraConfig;
import com.botts.impl.system.lane.config.WebRelayConfig;
import com.botts.impl.system.lane.helpers.webrelay.LaneWebRelayController;
import com.botts.impl.system.lane.helpers.webrelay.WebRelayQuadClient;
import com.botts.impl.sensor.phone.PhonePushSensor;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.datastore.DataStoreException;
import org.sensorhub.api.module.IModule;
import org.sensorhub.api.module.ModuleConfig;
import org.sensorhub.api.sensor.ISensorModule;
import org.sensorhub.api.sensor.PositionConfig;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.security.session.BasicSessionAuthenticator;
import org.sensorhub.impl.security.session.OscarIdentityStore;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.sensor.ffmpeg.FFMPEGSensorBase;
import org.sensorhub.impl.sensor.ffmpeg.config.FFMPEGConfig;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Typed domain facade supporting OSCAR Viewer's curated Admin tabs:
 * OSCAR Service settings, Lane management, CSV Lane Spreadsheet sync
 * (export/preview/import), Mobile Detectors (RS-350 / OSCAR-MIKE phone),
 * and Site Diagram upload/bounds/lane pin placement.
 */
public final class AdminLaneAndServiceFacade {

    public static final int MAX_CSV_BYTES = 16 * 1024 * 1024;
    public static final int MAX_SITE_DIAGRAM_BYTES = 32 * 1024 * 1024;

    private final ISensorHub hub;
    private final AdminModuleService moduleService;
    private final Logger logger;

    public AdminLaneAndServiceFacade(ISensorHub hub, AdminModuleService moduleService, Logger logger) {
        this.hub = Objects.requireNonNull(hub, "hub");
        this.moduleService = Objects.requireNonNull(moduleService, "moduleService");
        this.logger = logger;
    }

    // -------------------------------------------------------------------------
    // OSCAR Service
    // -------------------------------------------------------------------------

    public Map<String, Object> getOscarServiceDetail(Locale locale) {
        OSCARServiceModule service = requireOscarService();
        Map<String, Object> detail = moduleService.getModuleDetail(service.getLocalID(), locale);
        EmlPluginHandler emlHandler = service.getEmlPluginHandler();
        if (emlHandler != null) {
            detail.put("emlStatus", emlHandler.getStatus());
        }
        return detail;
    }

    public Map<String, Object> updateOscarService(JsonObject incomingConfig, boolean applyAndRestart, Locale locale)
            throws SensorHubException {
        OSCARServiceModule service = requireOscarService();
        Map<String, Object> detail = moduleService.updateModuleConfig(
                service.getLocalID(), incomingConfig, applyAndRestart, locale);
        try {
            service.republishEffectiveAdjudicationCodes();
        } catch (Exception e) {
            if (logger != null) {
                logger.debug("Could not republish adjudication codes after OSCAR service update: {}", e.getMessage());
            }
        }
        EmlPluginHandler emlHandler = service.getEmlPluginHandler();
        if (emlHandler != null) {
            detail.put("emlStatus", emlHandler.getStatus());
        }
        return detail;
    }

    // -------------------------------------------------------------------------
    // Fixed RPM Lanes
    // -------------------------------------------------------------------------

    public Map<String, Object> listLanes(Locale locale) {
        Locale normLocale = ModuleI18nResolver.normalizeLocale(locale);
        ModuleRegistry registry = moduleService.requireRegistry();
        Collection<LaneSystem> allLanes = registry.getLoadedModules(LaneSystem.class);
        List<Map<String, Object>> laneItems = new ArrayList<>();
        Set<String> allViews = new LinkedHashSet<>();

        if (allLanes != null) {
            List<LaneSystem> sorted = allLanes.stream()
                    .filter(l -> l != null && !(l instanceof MobileDetectorSystem))
                    .sorted(Comparator.comparing(l -> safeString(l.getName()), String.CASE_INSENSITIVE_ORDER))
                    .toList();
            for (LaneSystem lane : sorted) {
                Map<String, Object> summary = summarizeLane(lane, normLocale);
                laneItems.add(summary);
                LaneConfig cfg = lane.getConfiguration();
                if (cfg != null && cfg.operationalViewKeys != null) {
                    for (String view : cfg.operationalViewKeys) {
                        if (view != null && !view.isBlank()) {
                            allViews.add(view.trim());
                        }
                    }
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lang", normLocale.getLanguage());
        out.put("dir", ModuleI18nResolver.textDirection(normLocale));
        out.put("count", laneItems.size());
        out.put("operationalViews", new ArrayList<>(allViews));
        out.put("lanes", laneItems);
        return out;
    }

    public Map<String, Object> createLane(JsonObject body, Locale locale) throws SensorHubException {
        return createLane(body, locale, null);
    }

    public Map<String, Object> createLane(
            JsonObject body,
            Locale locale,
            Consumer<IModule<?>> onDelayedSettle
    ) throws SensorHubException {
        if (body == null) {
            throw new IllegalArgumentException("Lane payload is required");
        }
        JsonObject configObj = body.has("config") && body.get("config").isJsonObject()
                ? body.getAsJsonObject("config").deepCopy()
                : body.deepCopy();
        String name = extractString(body, "name");
        if (name.isBlank()) {
            name = extractString(configObj, "name");
        }
        if (name.isBlank()) {
            throw new IllegalArgumentException("Lane name is required");
        }
        Boolean autoStart = body.has("autoStart") && body.get("autoStart").isJsonPrimitive()
                ? body.get("autoStart").getAsBoolean()
                : Boolean.TRUE;

        if (!configObj.has("uniqueID") || configObj.get("uniqueID").isJsonNull()
                || configObj.get("uniqueID").getAsString().isBlank()) {
            String slug = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
            if (slug.isEmpty()) {
                slug = UUID.randomUUID().toString().substring(0, 8);
            }
            configObj.addProperty("uniqueID", "urn:osh:system:lane:" + slug);
        }

        Map<String, Object> created = moduleService.createModule(
                LaneSystem.class.getName(), name, configObj, autoStart, locale, onDelayedSettle);
        String createdId = (String) created.get("id");
        LaneSystem lane = requireFixedLane(createdId);
        Map<String, Object> res = summarizeLane(lane, ModuleI18nResolver.normalizeLocale(locale));
        res.put("module", created);
        return res;
    }

    public Map<String, Object> updateLane(String laneId, JsonObject body, Locale locale) throws SensorHubException {
        return updateLane(laneId, body, locale, null);
    }

    public Map<String, Object> updateLane(
            String laneId,
            JsonObject body,
            Locale locale,
            Consumer<IModule<?>> onDelayedSettle
    ) throws SensorHubException {
        LaneSystem lane = requireFixedLane(laneId);
        JsonObject configObj = body != null && body.has("config") && body.get("config").isJsonObject()
                ? body.getAsJsonObject("config")
                : body;
        boolean applyAndRestart = body == null
                || !body.has("applyAndRestart")
                || body.get("applyAndRestart").getAsBoolean();

        Map<String, Object> updatedDetail = moduleService.updateModuleConfig(
                lane.getLocalID(), configObj, applyAndRestart, locale, onDelayedSettle);
        LaneSystem refreshed = requireFixedLane(laneId);
        Map<String, Object> res = summarizeLane(refreshed, ModuleI18nResolver.normalizeLocale(locale));
        res.put("module", updatedDetail);
        return res;
    }

    public Map<String, Object> deleteLane(String laneId) throws SensorHubException {
        LaneSystem lane = requireFixedLane(laneId);
        return moduleService.deleteModule(lane.getLocalID());
    }

    // -------------------------------------------------------------------------
    // Mobile Detectors (RS-350 / Kromek D5 / OSCAR-MIKE phone)
    // -------------------------------------------------------------------------

    public Map<String, Object> listMobileDetectors(Locale locale) {
        Locale normLocale = ModuleI18nResolver.normalizeLocale(locale);
        ModuleRegistry registry = moduleService.requireRegistry();
        Collection<MobileDetectorSystem> loaded = registry.getLoadedModules(MobileDetectorSystem.class);
        List<Map<String, Object>> items = new ArrayList<>();

        if (loaded != null) {
            List<MobileDetectorSystem> sorted = loaded.stream()
                    .filter(Objects::nonNull)
                    .sorted(Comparator.comparing(m -> safeString(m.getName()), String.CASE_INSENSITIVE_ORDER))
                    .toList();
            for (MobileDetectorSystem mobile : sorted) {
                items.add(summarizeMobileDetector(mobile, normLocale));
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lang", normLocale.getLanguage());
        out.put("dir", ModuleI18nResolver.textDirection(normLocale));
        out.put("count", items.size());
        out.put("mobileDetectors", items);
        return out;
    }

    public Map<String, Object> createMobileDetector(JsonObject body, Locale locale) throws SensorHubException {
        return createMobileDetector(body, locale, null);
    }

    public Map<String, Object> createMobileDetector(
            JsonObject body,
            Locale locale,
            Consumer<IModule<?>> onDelayedSettle
    ) throws SensorHubException {
        if (body == null) {
            throw new IllegalArgumentException("Mobile detector payload is required");
        }
        JsonObject configObj = body.has("config") && body.get("config").isJsonObject()
                ? body.getAsJsonObject("config").deepCopy()
                : body.deepCopy();
        String name = extractString(body, "name");
        if (name.isBlank()) {
            name = extractString(configObj, "name");
        }
        if (name.isBlank()) {
            throw new IllegalArgumentException("Mobile detector name is required");
        }
        validateMobileDetectorConfigJson(configObj);
        if (!configObj.has("uniqueID") || configObj.get("uniqueID").isJsonNull()
                || configObj.get("uniqueID").getAsString().isBlank()) {
            // OSCAR-MIKE lane keys are at most 64 characters (PhonePushSensor.LANE_KEY).
            // Build the slug linearly to avoid polynomial regex backtracking on untrusted names.
            StringBuilder slugBuilder = new StringBuilder(Math.min(name.length(), 64));
            boolean prevDash = true;
            for (int i = 0; i < name.length() && slugBuilder.length() < 64; i++) {
                char c = Character.toLowerCase(name.charAt(i));
                if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                    slugBuilder.append(c);
                    prevDash = false;
                } else if (!prevDash) {
                    slugBuilder.append('-');
                    prevDash = true;
                }
            }
            while (slugBuilder.length() > 0 && slugBuilder.charAt(slugBuilder.length() - 1) == '-') {
                slugBuilder.setLength(slugBuilder.length() - 1);
            }
            String slug = slugBuilder.toString();
            if (slug.isEmpty()) {
                slug = UUID.randomUUID().toString().substring(0, 8);
            }
            configObj.addProperty("uniqueID", "urn:osh:system:lane:" + slug);
        }
        Boolean autoStart = body.has("autoStart") && body.get("autoStart").isJsonPrimitive()
                ? body.get("autoStart").getAsBoolean()
                : Boolean.TRUE;

        Map<String, Object> created = moduleService.createModule(
                MobileDetectorSystem.class.getName(), name, configObj, autoStart, locale, onDelayedSettle);
        String createdId = (String) created.get("id");
        MobileDetectorSystem mobile = requireMobileDetector(createdId);
        Map<String, Object> res = summarizeMobileDetector(mobile, ModuleI18nResolver.normalizeLocale(locale));
        res.put("module", created);
        return res;
    }

    public Map<String, Object> updateMobileDetector(String moduleId, JsonObject body, Locale locale)
            throws SensorHubException {
        return updateMobileDetector(moduleId, body, locale, null);
    }

    public Map<String, Object> updateMobileDetector(
            String moduleId,
            JsonObject body,
            Locale locale,
            Consumer<IModule<?>> onDelayedSettle
    ) throws SensorHubException {
        MobileDetectorSystem mobile = requireMobileDetector(moduleId);
        JsonObject configObj = body != null && body.has("config") && body.get("config").isJsonObject()
                ? body.getAsJsonObject("config")
                : body;
        validateMobileDetectorConfigJson(configObj);
        boolean applyAndRestart = body == null
                || !body.has("applyAndRestart")
                || body.get("applyAndRestart").getAsBoolean();

        Map<String, Object> updatedDetail = moduleService.updateModuleConfig(
                mobile.getLocalID(), configObj, applyAndRestart, locale, onDelayedSettle);
        MobileDetectorSystem refreshed = requireMobileDetector(moduleId);
        Map<String, Object> res = summarizeMobileDetector(refreshed, ModuleI18nResolver.normalizeLocale(locale));
        res.put("module", updatedDetail);
        return res;
    }

    public Map<String, Object> deleteMobileDetector(String moduleId) throws SensorHubException {
        MobileDetectorSystem mobile = requireMobileDetector(moduleId);
        return moduleService.deleteModule(mobile.getLocalID());
    }

    // -------------------------------------------------------------------------
    // CSV Lane Spreadsheet Export / Dry-Run Preview / Import
    // -------------------------------------------------------------------------

    public byte[] exportSpreadsheetCsv() throws IOException {
        OSCARServiceModule oscar = requireOscarService();
        SpreadsheetHandler handler = oscar.getSpreadsheetHandler();
        if (handler == null) {
            throw new IllegalStateException("Spreadsheet handler is unavailable");
        }
        try (InputStream in = handler.getDownloadStream()) {
            if (in == null) {
                throw new IllegalStateException("No lanes are configured to export");
            }
            return in.readAllBytes();
        }
    }

    public Map<String, Object> previewSpreadsheetCsv(String csvContent) throws IOException {
        if (csvContent == null || csvContent.isBlank()) {
            throw new IllegalArgumentException("CSV content is empty");
        }
        if (csvContent.getBytes(StandardCharsets.UTF_8).length > MAX_CSV_BYTES) {
            throw new IllegalArgumentException("CSV file exceeds maximum allowed size of 16 MiB");
        }

        ModuleRegistry registry = moduleService.requireRegistry();
        SpreadsheetParser dryParser = new SpreadsheetParser();
        Collection<LaneConfig> parsedLanes = dryParser.deserialize(csvContent);

        Set<String> existingUids = new LinkedHashSet<>();
        Collection<LaneSystem> loaded = registry.getLoadedModules(LaneSystem.class);
        if (loaded != null) {
            for (LaneSystem lane : loaded) {
                if (lane != null && lane.getConfiguration() != null && lane.getConfiguration().uniqueID != null) {
                    existingUids.add(lane.getConfiguration().uniqueID);
                }
            }
        }

        List<Map<String, Object>> newLanes = new ArrayList<>();
        List<Map<String, Object>> skippedLanes = new ArrayList<>();
        for (LaneConfig cfg : parsedLanes) {
            if (cfg == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", safeString(cfg.name));
            row.put("uniqueID", safeString(cfg.uniqueID));
            row.put("operationalViewKeys", cfg.operationalViewKeys != null ? cfg.operationalViewKeys : List.of());
            row.put("rpmType", describeRpmType(cfg.laneOptionsConfig != null ? cfg.laneOptionsConfig.rpmConfig : null));
            row.put("rpmHost", cfg.laneOptionsConfig != null && cfg.laneOptionsConfig.rpmConfig != null
                    ? safeString(cfg.laneOptionsConfig.rpmConfig.remoteHost) : "");
            row.put("cameraCount", cfg.laneOptionsConfig != null && cfg.laneOptionsConfig.ffmpegConfig != null
                    ? cfg.laneOptionsConfig.ffmpegConfig.size() : 0);
            if (existingUids.contains(cfg.uniqueID)) {
                skippedLanes.add(row);
            } else {
                newLanes.add(row);
            }
        }

        OSCARServiceModule oscar = findOscarService();
        SpreadsheetHandler.validateRetentionPolicy(
                dryParser.getRetentionPolicyConfig(),
                oscar != null ? oscar.getConfiguration() : null,
                SpreadsheetHandler.hasActiveTieredArchive(registry)
        );
        SpreadsheetParser.RetentionPolicyConfig currentRetention = new SpreadsheetParser.RetentionPolicyConfig();
        if (oscar != null && oscar.getConfiguration() != null) {
            currentRetention.readFromOscarConfig(oscar.getConfiguration());
        }
        List<Map<String, Object>> retentionDiff = computeRetentionDiff(
                currentRetention, dryParser.getRetentionPolicyConfig());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("valid", true);
        out.put("totalRows", parsedLanes.size());
        out.put("newLaneCount", newLanes.size());
        out.put("skippedLaneCount", skippedLanes.size());
        out.put("newLanes", newLanes);
        out.put("skippedLanes", skippedLanes);
        out.put("retentionChanges", retentionDiff);
        return out;
    }

    public Map<String, Object> importSpreadsheetCsv(String filename, String csvContent)
            throws IOException, SensorHubException {
        Map<String, Object> preview = previewSpreadsheetCsv(csvContent);
        OSCARServiceModule oscar = requireOscarService();
        SpreadsheetHandler handler = oscar.getSpreadsheetHandler();
        if (handler == null) {
            throw new IllegalStateException("Spreadsheet handler is unavailable");
        }
        String safeName = sanitizeFilename(filename, SpreadsheetHandler.CONFIG_KEY);
        if (!safeName.toLowerCase(Locale.ROOT).endsWith(".csv")) {
            safeName = safeName + ".csv";
        }
        // Parse and apply strictly in memory without persisting raw credential-bearing CSVs into the buckets store.
        handler.importCsvContent(csvContent);
        moduleService.requireRegistry().saveModulesConfiguration();

        Map<String, Object> res = new LinkedHashMap<>(preview);
        res.put("ok", true);
        res.put("storedFilename", safeName);
        res.put("importedCount", preview.get("newLaneCount"));
        return res;
    }

    // -------------------------------------------------------------------------
    // Site Diagram
    // -------------------------------------------------------------------------

    public Map<String, Object> getSiteDiagramState() {
        OSCARServiceModule oscar = requireOscarService();
        OSCARServiceConfig cfg = oscar.getConfiguration();
        SiteDiagramConfig sd = cfg != null ? cfg.siteDiagramConfig : null;

        String diagramPath = sd != null && sd.siteDiagramPath != null ? sd.siteDiagramPath.trim() : "";
        String imageUrl = "";
        if (!diagramPath.isEmpty() && oscar.getBucketService() != null && oscar.getBucketService().getBucketStore() != null) {
            IBucketStore store = oscar.getBucketService().getBucketStore();
            if (store.objectExists(Constants.SITE_MAP_BUCKET, diagramPath)) {
                try {
                    imageUrl = "/sensorhub/buckets/" + store.getRelativeResourceURI(Constants.SITE_MAP_BUCKET, diagramPath);
                } catch (DataStoreException ignored) {
                    imageUrl = "/sensorhub/buckets/" + Constants.SITE_MAP_BUCKET + "/" + diagramPath;
                }
            }
        }

        List<Map<String, Object>> lanePins = new ArrayList<>();
        Collection<LaneSystem> lanes = moduleService.requireRegistry().getLoadedModules(LaneSystem.class);
        if (lanes != null) {
            lanes.stream()
                    .filter(l -> l != null && !(l instanceof MobileDetectorSystem))
                    .sorted(Comparator.comparing(l -> safeString(l.getName()), String.CASE_INSENSITIVE_ORDER))
                    .forEach(lane -> {
                        LaneConfig lc = lane.getConfiguration();
                        Map<String, Object> pin = new LinkedHashMap<>();
                        pin.put("laneId", lane.getLocalID());
                        pin.put("name", safeString(lane.getName()));
                        pin.put("uniqueID", lc != null ? safeString(lc.uniqueID) : "");
                        if (lc != null && lc.location != null) {
                            pin.put("lat", lc.location.lat);
                            pin.put("lon", lc.location.lon);
                            pin.put("alt", lc.location.alt);
                        } else {
                            pin.put("lat", null);
                            pin.put("lon", null);
                            pin.put("alt", null);
                        }
                        lanePins.add(pin);
                    });
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("siteDiagramPath", diagramPath);
        out.put("imageUrl", imageUrl);
        out.put("hasValidBounds", SitemapDiagramHandler.hasValidBounds(sd));
        out.put("lowerLeftBound", sd != null && sd.siteLowerLeftBound != null
                ? Map.of("lat", sd.siteLowerLeftBound.lat, "lon", sd.siteLowerLeftBound.lon) : null);
        out.put("upperRightBound", sd != null && sd.siteUpperRightBound != null
                ? Map.of("lat", sd.siteUpperRightBound.lat, "lon", sd.siteUpperRightBound.lon) : null);
        out.put("lanePins", lanePins);
        return out;
    }

    public Map<String, Object> updateSiteDiagramBounds(JsonObject body) throws SensorHubException {
        if (body == null) {
            throw new IllegalArgumentException("Site diagram bounds payload is required");
        }
        OSCARServiceModule oscar = requireOscarService();
        OSCARServiceConfig cfg = oscar.getConfiguration();
        if (cfg.siteDiagramConfig == null) {
            cfg.siteDiagramConfig = new SiteDiagramConfig();
        }
        SiteDiagramConfig next = new SiteDiagramConfig();
        next.siteDiagramPath = cfg.siteDiagramConfig.siteDiagramPath;

        JsonObject lowerObj = body.has("lowerLeftBound") && body.get("lowerLeftBound").isJsonObject()
                ? body.getAsJsonObject("lowerLeftBound") : null;
        JsonObject upperObj = body.has("upperRightBound") && body.get("upperRightBound").isJsonObject()
                ? body.getAsJsonObject("upperRightBound") : null;
        if (lowerObj != null && upperObj != null) {
            next.siteLowerLeftBound = new SiteDiagramConfig.LatLonLocation();
            next.siteLowerLeftBound.lat = requireFiniteDouble(lowerObj, "lat");
            next.siteLowerLeftBound.lon = requireFiniteDouble(lowerObj, "lon");
            next.siteUpperRightBound = new SiteDiagramConfig.LatLonLocation();
            next.siteUpperRightBound.lat = requireFiniteDouble(upperObj, "lat");
            next.siteUpperRightBound.lon = requireFiniteDouble(upperObj, "lon");
            if (!SitemapDiagramHandler.hasValidBounds(next)) {
                throw new IllegalArgumentException(
                        "Invalid site diagram bounds: lower-left latitude and longitude must be strictly less than upper-right");
            }
            cfg.siteDiagramConfig.siteLowerLeftBound = next.siteLowerLeftBound;
            cfg.siteDiagramConfig.siteUpperRightBound = next.siteUpperRightBound;
        }

        if (body.has("lanePins") && body.get("lanePins").isJsonArray()) {
            applyLanePins(body.getAsJsonArray("lanePins"));
        }

        if (cfg.siteDiagramConfig.siteDiagramPath != null
                && !cfg.siteDiagramConfig.siteDiagramPath.isBlank()
                && SitemapDiagramHandler.hasValidBounds(cfg.siteDiagramConfig)
                && oscar.getSitemapDiagramHandler() != null) {
            oscar.getSitemapDiagramHandler().handleFile(cfg.siteDiagramConfig.siteDiagramPath, cfg.siteDiagramConfig);
        }

        moduleService.requireRegistry().saveConfiguration(cfg);
        return getSiteDiagramState();
    }

    public Map<String, Object> uploadSiteDiagram(
            String filename,
            byte[] imageBytes,
            Double lowerLat,
            Double lowerLon,
            Double upperLat,
            Double upperLon
    ) throws IOException, SensorHubException {
        if (imageBytes == null || imageBytes.length == 0) {
            throw new IllegalArgumentException("Image file payload is empty");
        }
        if (imageBytes.length > MAX_SITE_DIAGRAM_BYTES) {
            throw new IllegalArgumentException("Site diagram image exceeds maximum allowed size of 32 MiB");
        }
        String safeName = SitemapDiagramHandler.normalizeFileName(sanitizeFilename(filename, "site-diagram.png"));
        OSCARServiceModule oscar = requireOscarService();
        SitemapDiagramHandler handler = oscar.getSitemapDiagramHandler();
        if (handler == null) {
            throw new IllegalStateException("Site diagram handler is unavailable");
        }
        if (!handler.isValidFileType(safeName, "")) {
            throw new IllegalArgumentException("Only .png, .jpg, and .jpeg site diagram images are supported");
        }
        if (!SitemapDiagramHandler.hasMatchingImageMagicBytes(safeName, imageBytes)) {
            throw new IllegalArgumentException("Uploaded file content does not match its PNG or JPEG filename extension");
        }

        OSCARServiceConfig cfg = oscar.getConfiguration();
        if (cfg.siteDiagramConfig == null) {
            cfg.siteDiagramConfig = new SiteDiagramConfig();
        }
        if (lowerLat != null && lowerLon != null && upperLat != null && upperLon != null) {
            SiteDiagramConfig.LatLonLocation ll = new SiteDiagramConfig.LatLonLocation();
            ll.lat = lowerLat;
            ll.lon = lowerLon;
            SiteDiagramConfig.LatLonLocation ur = new SiteDiagramConfig.LatLonLocation();
            ur.lat = upperLat;
            ur.lon = upperLon;
            SiteDiagramConfig candidate = new SiteDiagramConfig();
            candidate.siteLowerLeftBound = ll;
            candidate.siteUpperRightBound = ur;
            if (!SitemapDiagramHandler.hasValidBounds(candidate)) {
                throw new IllegalArgumentException("Invalid site diagram bounding coordinates");
            }
            cfg.siteDiagramConfig.siteLowerLeftBound = ll;
            cfg.siteDiagramConfig.siteUpperRightBound = ur;
        }

        try (OutputStream out = handler.handleUpload(safeName)) {
            out.write(imageBytes);
        } catch (DataStoreException e) {
            throw new IOException("Unable to store site diagram image: " + e.getMessage(), e);
        }

        cfg.siteDiagramConfig.siteDiagramPath = safeName;
        if (SitemapDiagramHandler.hasValidBounds(cfg.siteDiagramConfig)) {
            handler.handleFile(safeName, cfg.siteDiagramConfig);
        }
        moduleService.requireRegistry().saveConfiguration(cfg);
        return getSiteDiagramState();
    }

    // -------------------------------------------------------------------------
    // Internal Summaries & Helpers
    // -------------------------------------------------------------------------

    private Map<String, Object> summarizeLane(LaneSystem lane, Locale locale) {
        LaneConfig cfg = lane.getConfiguration();
        JsonObject rawJson = cfg != null ? AdminConfigJsonCodec.toJsonObject(cfg) : new JsonObject();
        JsonObject sanitized = AdminConfigSecretGuard.sanitizeConfigForRead(rawJson, LaneConfig.class);

        Map<String, Object> map = moduleService.summarizeModule(lane, locale);
        map.put("uniqueID", cfg != null ? safeString(cfg.uniqueID) : "");
        map.put("operationalViewKeys", cfg != null && cfg.operationalViewKeys != null
                ? new ArrayList<>(cfg.operationalViewKeys) : List.of());
        map.put("extendedOccupancyThresholdMinutes", cfg != null
                ? cfg.extendedOccupancyThresholdMinutes : LaneConfig.DEFAULT_EXTENDED_OCCUPANCY_THRESHOLD_MINUTES);
        map.put("autoDelete", cfg != null && cfg.autoDelete);

        if (cfg != null && cfg.location != null) {
            map.put("location", Map.of(
                    "lat", cfg.location.lat,
                    "lon", cfg.location.lon,
                    "alt", cfg.location.alt
            ));
        } else {
            map.put("location", null);
        }

        RPMConfig rpmCfg = cfg != null && cfg.laneOptionsConfig != null ? cfg.laneOptionsConfig.rpmConfig : null;
        Map<String, Object> rpmSummary = new LinkedHashMap<>();
        rpmSummary.put("type", describeRpmType(rpmCfg));
        rpmSummary.put("configClass", rpmCfg != null ? rpmCfg.getClass().getName() : "");
        rpmSummary.put("remoteHost", rpmCfg != null
                ? SupportBundleRedactor.stripUriUserinfo(safeString(rpmCfg.remoteHost)).url() : "");
        rpmSummary.put("remotePort", rpmCfg != null ? rpmCfg.remotePort : null);
        if (rpmCfg instanceof RapiscanRPMConfig rap && rap.emlConfig != null) {
            rpmSummary.put("emlEnabled", rap.emlConfig.emlEnabled);
            rpmSummary.put("isCollimated", rap.emlConfig.isCollimated);
            rpmSummary.put("laneWidth", rap.emlConfig.laneWidth);
        }
        if (rpmCfg instanceof AspectRPMConfig asp && asp.addressRange != null) {
            rpmSummary.put("addressFrom", asp.addressRange.from);
            rpmSummary.put("addressTo", asp.addressRange.to);
        }
        ISensorModule<?> liveRpm = findLiveRpmMember(lane);
        if (liveRpm != null) {
            rpmSummary.put("moduleId", liveRpm.getLocalID());
            rpmSummary.put("state", liveRpm.getCurrentState() != null ? liveRpm.getCurrentState().name() : "UNKNOWN");
            rpmSummary.put("started", liveRpm.isStarted());
            rpmSummary.put("connected", liveRpm.isConnected());
            rpmSummary.put("lastError", AdminModuleService.safeErrorMessage(liveRpm.getCurrentError()));
            rpmSummary.put("statusMessage", AdminModuleService.safeStatusMessage(liveRpm.getStatusMessage()));
            rpmSummary.put("recovering", lane.isMemberUnderRecovery(liveRpm));
        }
        map.put("rpm", rpmSummary);

        List<Map<String, Object>> cameras = new ArrayList<>();
        if (cfg != null && cfg.laneOptionsConfig != null && cfg.laneOptionsConfig.ffmpegConfig != null) {
            int idx = 0;
            for (FFMpegConfig camCfg : cfg.laneOptionsConfig.ffmpegConfig) {
                if (camCfg == null) {
                    continue;
                }
                Map<String, Object> cam = new LinkedHashMap<>();
                cam.put("index", idx++);
                cam.put("type", describeCameraType(camCfg));
                cam.put("configClass", camCfg.getClass().getName());
                cam.put("remoteHost", SupportBundleRedactor.stripUriUserinfo(safeString(camCfg.remoteHost)).url());
                cam.put("streamPath", extractCameraStreamPath(camCfg));
                cam.put("lowBitrateStreamPath", SupportBundleRedactor.stripUriUserinfo(camCfg.lowBitrateStreamPath).url());
                cam.put("bufferSize", camCfg.bufferSize);
                cam.put("username", safeString(camCfg.username));
                cam.put("hasPassword", camCfg.password != null && !camCfg.password.isEmpty());
                cameras.add(cam);
            }
        }
        enrichCamerasWithLiveFfmpegMetrics(lane, cameras);
        map.put("cameras", cameras);

        map.put("ocrConfig", cfg != null && cfg.ocrConfig != null
                ? AdminConfigJsonCodec.plainGson().toJsonTree(cfg.ocrConfig) : null);
        map.put("webRelay", summarizeWebRelay(lane, cfg != null ? cfg.webRelayConfig : null));
        map.put("config", sanitized);
        return map;
    }

    private Map<String, Object> summarizeMobileDetector(MobileDetectorSystem mobile, Locale locale) {
        MobileDetectorConfig cfg = mobile.getConfiguration();
        JsonObject rawJson = cfg != null ? AdminConfigJsonCodec.toJsonObject(cfg) : new JsonObject();
        JsonObject sanitized = AdminConfigSecretGuard.sanitizeConfigForRead(rawJson, MobileDetectorConfig.class);

        Map<String, Object> map = moduleService.summarizeModule(mobile, locale);
        map.put("uniqueID", cfg != null ? safeString(cfg.uniqueID) : "");
        map.put("operationalViewKeys", cfg != null && cfg.operationalViewKeys != null
                ? new ArrayList<>(cfg.operationalViewKeys) : List.of());
        RPMConfig det = cfg != null ? cfg.detectorConfig : null;
        if (det == null && cfg != null && cfg.laneOptionsConfig != null) {
            det = cfg.laneOptionsConfig.rpmConfig;
        }
        Map<String, Object> detMap = new LinkedHashMap<>();
        detMap.put("type", describeRpmType(det));
        detMap.put("configClass", det != null ? det.getClass().getName() : "");
        detMap.put("remoteHost", det != null
                ? SupportBundleRedactor.stripUriUserinfo(safeString(det.remoteHost)).url() : "");
        detMap.put("remotePort", det != null ? det.remotePort : null);
        if (det instanceof PhoneRPMConfig phoneCfg && cfg.uniqueID != null) {
            // What to type into OSCAR-MIKE: the lane key, and the upload address it makes.
            String laneKey = PhonePushSensor.laneKeyOf(cfg.uniqueID);
            detMap.put("laneKey", laneKey);
            detMap.put("uploadPath", "/sensorhub/buckets/mobile/" + laneKey);
            boolean hasAllowedUsers = phoneCfg.allowedUsers != null
                    && phoneCfg.allowedUsers.stream().anyMatch(u -> u != null && !u.isBlank());
            OscarIdentityStore idStore = BasicSessionAuthenticator.activeIdentityStoreForHub(hub);
            int activeTokenCount = idStore != null ? idStore.countActiveMobileTokensForLane(laneKey) : 0;
            detMap.put("hasAllowedUsers", hasAllowedUsers);
            detMap.put("activeTokenCount", activeTokenCount);
            detMap.put("paired", hasAllowedUsers || activeTokenCount > 0);
        } else {
            ISensorModule<?> liveDet = findLiveRpmMember(mobile);
            if (liveDet != null && !(liveDet instanceof PhonePushSensor)) {
                detMap.put("moduleId", liveDet.getLocalID());
                detMap.put("state", liveDet.getCurrentState() != null ? liveDet.getCurrentState().name() : "UNKNOWN");
                detMap.put("started", liveDet.isStarted());
                detMap.put("connected", liveDet.isConnected());
                detMap.put("lastError", AdminModuleService.safeErrorMessage(liveDet.getCurrentError()));
                detMap.put("statusMessage", AdminModuleService.safeStatusMessage(liveDet.getStatusMessage()));
                detMap.put("recovering", mobile.isMemberUnderRecovery(liveDet));
            }
        }
        map.put("detector", detMap);
        map.put("config", sanitized);
        return map;
    }

    private static ISensorModule<?> findLiveRpmMember(LaneSystem lane) {
        if (lane == null) {
            return null;
        }
        ISensorModule<?> rpm = lane.getRpmSensor();
        if (rpm != null) {
            return rpm;
        }
        if (lane.getMembers() != null) {
            for (var member : lane.getMembers().values()) {
                if (member instanceof ISensorModule<?> sensor && !(member instanceof FFMPEGSensorBase<?>)) {
                    return sensor;
                }
            }
        }
        return null;
    }

    record StartupWarningReport(List<String> failureReasons, boolean stillInitializing) {
        boolean hasFailures() {
            return failureReasons != null && !failureReasons.isEmpty();
        }

        boolean hasWarnings() {
            return hasFailures() || stillInitializing;
        }
    }

    /**
     * Collects top-level or child RPM/detector/camera connection errors and in-flight
     * initialization/startup warnings from a lane, mobile-detector, or module summary.
     */
    public static List<String> collectStartupWarnings(Map<String, Object> summary) {
        StartupWarningReport report = inspectStartupWarnings(summary, false);
        List<String> out = new ArrayList<>(report.failureReasons());
        if (report.stillInitializing()) {
            out.add("Device connection still initializing");
        }
        return out;
    }

    static StartupWarningReport inspectStartupWarnings(Map<String, Object> summary, boolean expectStarted) {
        if (summary == null || summary.isEmpty()) {
            return new StartupWarningReport(List.of(), false);
        }
        List<String> failures = new ArrayList<>();
        boolean stillInitializing = false;
        Set<String> seenModuleIds = new LinkedHashSet<>();

        String topState = asNonBlankString(summary.get("state"));
        if (isInFlightState(topState)) {
            stillInitializing = true;
        }
        String topErr = asNonBlankString(summary.get("lastError"));
        if (topErr != null) {
            failures.add(topErr);
        }

        Object rpmObj = summary.get("rpm");
        if (rpmObj instanceof Map<?, ?> rpm) {
            String rpmId = asNonBlankString(rpm.get("moduleId"));
            if (rpmId != null) {
                seenModuleIds.add(rpmId);
            }
            if (isInFlightState(asNonBlankString(rpm.get("state")))) {
                stillInitializing = true;
            }
            String rpmErr = asNonBlankString(rpm.get("lastError"));
            if (rpmErr != null) {
                failures.add("RPM: " + rpmErr);
            }
        }

        Object detObj = summary.get("detector");
        if (detObj instanceof Map<?, ?> det) {
            String detId = asNonBlankString(det.get("moduleId"));
            if (detId != null) {
                seenModuleIds.add(detId);
            }
            if (isInFlightState(asNonBlankString(det.get("state")))) {
                stillInitializing = true;
            }
            String detErr = asNonBlankString(det.get("lastError"));
            if (detErr != null) {
                failures.add("Detector: " + detErr);
            }
        }

        Object camsObj = summary.get("cameras");
        if (camsObj instanceof List<?> cams) {
            for (int i = 0; i < cams.size(); i++) {
                Object elem = cams.get(i);
                if (!(elem instanceof Map<?, ?> cam)) {
                    continue;
                }
                String camId = asNonBlankString(cam.get("moduleId"));
                if (camId != null) {
                    seenModuleIds.add(camId);
                }
                if (isInFlightState(asNonBlankString(cam.get("state")))) {
                    stillInitializing = true;
                }
                String camErr = asNonBlankString(cam.get("lastError"));
                if (camErr != null) {
                    String camLabel = asNonBlankString(cam.get("moduleName"));
                    if (camLabel == null) {
                        camLabel = "Camera " + (i + 1);
                    }
                    failures.add(camLabel + ": " + camErr);
                }
            }
        }

        Object subsObj = summary.get("subsystems");
        if (subsObj instanceof List<?> subs) {
            for (Object elem : subs) {
                if (!(elem instanceof Map<?, ?> sub)) {
                    continue;
                }
                String subId = asNonBlankString(sub.get("id"));
                if (subId != null && !seenModuleIds.add(subId)) {
                    continue;
                }
                if (isInFlightState(asNonBlankString(sub.get("state")))) {
                    stillInitializing = true;
                }
                String subErr = asNonBlankString(sub.get("lastError"));
                if (subErr != null) {
                    String subName = asNonBlankString(sub.get("name"));
                    failures.add((subName != null ? subName : "Subsystem") + ": " + subErr);
                }
            }
        }

        if (expectStarted && !stillInitializing && failures.isEmpty()
                && topState != null && !"STARTED".equalsIgnoreCase(topState)
                && ("INITIALIZED".equalsIgnoreCase(topState) || "LOADED".equalsIgnoreCase(topState))) {
            stillInitializing = true;
        }

        return new StartupWarningReport(List.copyOf(failures), stillInitializing);
    }

    static List<String> collectLiveModuleFailureReasons(IModule<?> module) {
        List<String> failures = new ArrayList<>();
        if (module == null) {
            return failures;
        }
        String topErr = AdminModuleService.safeErrorMessage(module.getCurrentError());
        if (topErr == null && module instanceof FFMPEGSensorBase<?> cam) {
            topErr = AdminModuleService.activeCameraConnectionError(cam);
        }
        if (topErr != null) {
            failures.add(topErr);
        }
        if (module instanceof SensorSystem sys && sys.getMembers() != null) {
            for (var child : sys.getMembers().values()) {
                if (child == null) {
                    continue;
                }
                String childErr = AdminModuleService.safeErrorMessage(child.getCurrentError());
                if (childErr == null && child instanceof FFMPEGSensorBase<?> cam) {
                    childErr = AdminModuleService.activeCameraConnectionError(cam);
                }
                if (childErr != null) {
                    String label = safeString(child.getName());
                    failures.add((label.isBlank() ? "Subsystem" : label) + ": " + childErr);
                }
            }
        }
        return failures;
    }

    private static boolean isInFlightState(String state) {
        return "INITIALIZING".equalsIgnoreCase(state) || "STARTING".equalsIgnoreCase(state);
    }

    private static String asNonBlankString(Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    private static void enrichCamerasWithLiveFfmpegMetrics(LaneSystem lane, List<Map<String, Object>> cameras) {
        if (lane.getMembers() == null) {
            return;
        }
        List<FFMPEGSensorBase<?>> liveCameras = new ArrayList<>();
        for (var member : lane.getMembers().values()) {
            if (member instanceof FFMPEGSensorBase<?> cam) {
                liveCameras.add(cam);
            }
        }
        for (int i = 0; i < cameras.size(); i++) {
            Map<String, Object> cam = cameras.get(i);
            FFMPEGSensorBase<?> match = i < liveCameras.size() ? liveCameras.get(i) : null;
            if (match != null) {
                cam.put("moduleId", match.getLocalID());
                cam.put("moduleName", safeString(match.getName()));
                cam.put("state", match.getCurrentState() != null ? match.getCurrentState().name() : "UNKNOWN");
                cam.put("connected", match.isConnected());
                String camError = AdminModuleService.safeErrorMessage(match.getCurrentError());
                if (camError == null) {
                    camError = AdminModuleService.activeCameraConnectionError(match);
                }
                cam.put("lastError", camError);
                cam.put("statusMessage", AdminModuleService.safeStatusMessage(match.getStatusMessage()));
                cam.put("mediaMtxRelayPath", match.getActiveMediaMtxRelayPath());
                cam.put("liveCodec", match.getLiveVideoCodec());
                int[] dims = match.getLiveVideoDimensions();
                cam.put("liveResolution", (dims != null && dims.length >= 2 && dims[0] > 0 && dims[1] > 0)
                        ? dims[0] + "x" + dims[1] : null);
                cam.put("liveFps", match.getLiveVideoFps());
                if (match.getConfiguration() instanceof FFMPEGConfig fCfg && fCfg.connection != null) {
                    SupportBundleRedactor.SanitizedUri sanitized =
                            SupportBundleRedactor.stripUriUserinfo(fCfg.connection.connectionString);
                    cam.put("sanitizedStreamUrl", sanitized.url());
                    cam.put("authConfigured", sanitized.authConfigured()
                            || Boolean.TRUE.equals(cam.get("hasPassword")));
                }
            }
        }
    }

    private static Map<String, Object> summarizeWebRelay(LaneSystem lane, WebRelayConfig cfg) {
        Map<String, Object> out = new LinkedHashMap<>();
        boolean enabled = cfg != null && cfg.enabled;
        out.put("enabled", enabled);
        out.put("mode", cfg != null && cfg.mode != null ? cfg.mode.name() : "AUTO");
        out.put("primaryHost", cfg != null
                ? SupportBundleRedactor.stripUriUserinfo(safeString(cfg.primaryHost)).url() : "");
        out.put("primaryPort", cfg != null ? cfg.primaryPort : WebRelayConfig.DEFAULT_PORT);
        out.put("ancillaryEnabled", cfg != null && cfg.ancillaryEnabled);
        out.put("ancillaryHost", cfg != null
                ? SupportBundleRedactor.stripUriUserinfo(safeString(cfg.ancillaryHost)).url() : "");
        out.put("ancillaryPort", cfg != null ? cfg.ancillaryPort : WebRelayConfig.DEFAULT_PORT);
        out.put("hasPassword", cfg != null && cfg.password != null && !cfg.password.isEmpty());
        out.put("alarmPulseSeconds", cfg != null ? cfg.alarmPulseSeconds : WebRelayConfig.DEFAULT_ALARM_PULSE_SECONDS);
        out.put("suppressExtendedOccupancyGamma", cfg == null || cfg.suppressExtendedOccupancyGamma);
        out.put("soundOnNeutronAlarm", cfg != null && cfg.soundOnNeutronAlarm);

        LaneWebRelayController controller = lane.getWebRelayController();
        if (controller != null) {
            LaneWebRelayController.ControllerStatusSnapshot snap = controller.getStatusSnapshot();
            if (snap != null) {
                WebRelayQuadClient.RelayStateSnapshot p = snap.primaryState();
                out.put("primaryReachable", p != null && p.online());
                out.put("primaryLatencyMs", p != null ? p.latencyMs() : null);
                out.put("manualLatchActive", snap.manualLatchActive());
                out.put("lastActionSummary", safeString(snap.lastActionSummary()));
            }
        }
        return out;
    }

    private void applyLanePins(JsonArray pins) throws SensorHubException {
        ModuleRegistry registry = moduleService.requireRegistry();
        for (JsonElement elem : pins) {
            if (elem == null || !elem.isJsonObject()) {
                continue;
            }
            JsonObject pin = elem.getAsJsonObject();
            String laneId = extractString(pin, "laneId");
            if (laneId.isBlank()) {
                continue;
            }
            IModule<?> mod = registry.getLoadedModuleById(laneId);
            if (!(mod instanceof LaneSystem lane) || lane instanceof MobileDetectorSystem) {
                continue;
            }
            LaneConfig lc = lane.getConfiguration();
            if (lc == null) {
                continue;
            }
            double lat = requireFiniteDouble(pin, "lat");
            double lon = requireFiniteDouble(pin, "lon");
            if (Math.abs(lat) > 90.0 || Math.abs(lon) > 180.0) {
                throw new IllegalArgumentException("Lane pin coordinates out of range for lane " + lane.getName());
            }
            if (lc.location == null) {
                lc.location = new PositionConfig.LLALocation();
            }
            lc.location.lat = lat;
            lc.location.lon = lon;
            if (pin.has("alt") && pin.get("alt").isJsonPrimitive() && pin.get("alt").getAsJsonPrimitive().isNumber()) {
                double alt = pin.get("alt").getAsDouble();
                if (Double.isFinite(alt)) {
                    lc.location.alt = alt;
                }
            }
            registry.saveConfiguration(lc);
        }
    }

    static void validateMobileDetectorConfigJson(JsonObject configObj) {
        if (configObj == null) {
            return;
        }
        JsonElement detEl = configObj.get("detectorConfig");
        if (detEl != null && detEl.isJsonObject()) {
            JsonElement objClass = detEl.getAsJsonObject().get(AdminConfigJsonCodec.OBJ_CLASS_FIELD);
            if (objClass != null && objClass.isJsonPrimitive()) {
                String cls = objClass.getAsString();
                if (!MobileDetectorSystem.isSupportedDetectorConfig(cls)) {
                    throw new IllegalArgumentException(
                            "Mobile Detector supports RS-350 or OSCAR-MIKE phone detectors only");
                }
                // A phone dials in, so drop the inherited endpoint fields it does not use.
                MobileDetectorSystem.SUPPORTED_DETECTOR_CONFIGS.stream()
                        .filter(c -> c.getName().equals(cls))
                        .findFirst()
                        .ifPresent(c -> MobileDetectorSystem.unusedDetectorFields(c)
                                .forEach(detEl.getAsJsonObject()::remove));
            }
        }
    }

    private LaneSystem requireFixedLane(String laneId) {
        IModule<?> mod = moduleService.requireLoadedModule(laneId);
        if (!(mod instanceof LaneSystem lane) || mod instanceof MobileDetectorSystem) {
            throw new AdminModuleService.ModuleNotFoundException("Fixed lane not found: " + laneId);
        }
        return lane;
    }

    private MobileDetectorSystem requireMobileDetector(String moduleId) {
        IModule<?> mod = moduleService.requireLoadedModule(moduleId);
        if (!(mod instanceof MobileDetectorSystem mobile)) {
            throw new AdminModuleService.ModuleNotFoundException("Mobile detector not found: " + moduleId);
        }
        return mobile;
    }

    private OSCARServiceModule requireOscarService() {
        OSCARServiceModule service = findOscarService();
        if (service == null) {
            throw new IllegalStateException("OSCAR Service Module is not loaded");
        }
        return service;
    }

    private OSCARServiceModule findOscarService() {
        ModuleRegistry registry = moduleService.requireRegistry();
        return registry.getModuleByType(OSCARServiceModule.class);
    }

    public static String describeRpmType(RPMConfig cfg) {
        if (cfg == null) {
            return "NONE";
        }
        if (cfg instanceof RapiscanRPMConfig) {
            return "RAPISCAN";
        }
        if (cfg instanceof AspectRPMConfig) {
            return "ASPECT";
        }
        if (cfg instanceof RS350RPMConfig) {
            return "RS350";
        }
        if (cfg instanceof PhoneRPMConfig) {
            return "OSCAR_MIKE_PHONE";
        }
        return cfg.getClass().getSimpleName();
    }

    public static String describeCameraType(FFMpegConfig cfg) {
        if (cfg instanceof AxisCameraConfig) {
            return "AXIS";
        }
        if (cfg instanceof SonyCameraConfig) {
            return "SONY";
        }
        if (cfg instanceof CustomCameraConfig) {
            return "CUSTOM";
        }
        return cfg != null ? cfg.getClass().getSimpleName() : "UNKNOWN";
    }

    public static String extractCameraStreamPath(FFMpegConfig cfg) {
        if (cfg instanceof AxisCameraConfig axis) {
            return axis.streamPath != null ? axis.streamPath.getPath() : "";
        }
        if (cfg instanceof CustomCameraConfig custom) {
            return SupportBundleRedactor.stripUriUserinfo(custom.streamPath).url();
        }
        if (cfg instanceof SonyCameraConfig) {
            return "/media/video1";
        }
        return "";
    }

    private static List<Map<String, Object>> computeRetentionDiff(
            SpreadsheetParser.RetentionPolicyConfig current,
            SpreadsheetParser.RetentionPolicyConfig next
    ) {
        List<Map<String, Object>> diffs = new ArrayList<>();
        if (current == null || next == null) {
            return diffs;
        }
        JsonObject curJson = AdminConfigJsonCodec.plainGson().toJsonTree(current).getAsJsonObject();
        JsonObject nextJson = AdminConfigJsonCodec.plainGson().toJsonTree(next).getAsJsonObject();
        for (String key : nextJson.keySet()) {
            JsonElement curVal = curJson.get(key);
            JsonElement nextVal = nextJson.get(key);
            if (!Objects.equals(curVal, nextVal)) {
                Map<String, Object> change = new LinkedHashMap<>();
                change.put("field", key);
                change.put("current", curVal);
                change.put("proposed", nextVal);
                diffs.add(change);
            }
        }
        return diffs;
    }

    private static String sanitizeFilename(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String base = raw.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        base = base.replaceAll("[^A-Za-z0-9._-]", "_").trim();
        while (base.startsWith(".")) {
            base = base.substring(1);
        }
        return base.isEmpty() ? fallback : base;
    }

    private static double requireFiniteDouble(JsonObject obj, String field) {
        if (obj == null || !obj.has(field) || !obj.get(field).isJsonPrimitive()
                || !obj.get(field).getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Numeric field '" + field + "' is required");
        }
        double val = obj.get(field).getAsDouble();
        if (!Double.isFinite(val)) {
            throw new IllegalArgumentException("Field '" + field + "' must be finite");
        }
        return val;
    }

    private static String extractString(JsonObject obj, String field) {
        if (obj == null || !obj.has(field) || obj.get(field).isJsonNull() || !obj.get(field).isJsonPrimitive()) {
            return "";
        }
        return obj.get(field).getAsString().trim();
    }

    private static String safeString(String value) {
        return value != null ? value : "";
    }
}
