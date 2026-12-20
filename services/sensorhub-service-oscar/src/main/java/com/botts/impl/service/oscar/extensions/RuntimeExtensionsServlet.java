/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.extensions;

import com.botts.impl.service.oscar.security.OscarServletSecurity;
import org.sensorhub.impl.security.session.OscarSettingsAuditLog;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import org.sensorhub.api.ISensorHub;
import org.slf4j.Logger;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Authenticated HTTP servlet mounted at {@code /sensorhub/oscar/extensions/*}.
 *
 * <ul>
 *   <li>Read-only active basemap metadata ({@code GET /maps/active}), PMTiles byte-range
 *       streaming ({@code GET|HEAD /maps/tiles/<file.pmtiles>}), and Organization SOP
 *       triage playbooks ({@code GET /sop}, {@code GET /sop/template}) are accessible to all
 *       authenticated OSCAR users ({@code admin}, {@code operator}, {@code viewer}).</li>
 *   <li>All status, template, export, upload, activation, and reset-to-default operations
 *       require an authenticated {@code admin} role plus same-origin / {@code X-Requested-With}
 *       CSRF protection on state-changing requests.</li>
 * </ul>
 */
public final class RuntimeExtensionsServlet extends HttpServlet {

    public static final String ENDPOINT_WILDCARD = "/oscar/extensions/*";
    public static final String PUBLIC_SERVLET_PREFIX = "/sensorhub/oscar/extensions";
    private static final int MULTIPART_OVERHEAD_BYTES = 64 * 1024;
    private static final Pattern MULTIPART_BOUNDARY_PATTERN =
            Pattern.compile("(?i)boundary=(?:\"([^\"]+)\"|([^;\\s]+))");
    private static final Pattern CONTENT_DISPOSITION_FILENAME_PATTERN =
            Pattern.compile("(?i)filename=\"([^\"]+)\"|filename=([^;\\s]+)");
    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .registerTypeAdapter(
                    java.time.Instant.class,
                    (com.google.gson.JsonSerializer<java.time.Instant>) (src, typeOfSrc, ctx) ->
                            src == null ? com.google.gson.JsonNull.INSTANCE : new com.google.gson.JsonPrimitive(src.toString()))
            .create();

    private final ISensorHub hub;
    private final RuntimeExtensionsManager manager;
    private final Logger logger;

    public RuntimeExtensionsServlet(ISensorHub hub, RuntimeExtensionsManager manager, Logger logger) {
        this.hub = hub;
        this.manager = manager;
        this.logger = logger;
    }

    @Override
    protected void doHead(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String sub = normalizeSubpath(req);
        if (sub.startsWith("/maps/tiles/")) {
            if (!requireAuthenticatedUser(req, resp)) {
                return;
            }
            String rawFile = URLDecoder.decode(sub.substring("/maps/tiles/".length()), StandardCharsets.UTF_8);
            manager.getOfflineMapManager().servePmTilesBytes(rawFile, req, resp);
            return;
        }
        resp.sendError(HttpServletResponse.SC_NOT_FOUND);
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String sub = normalizeSubpath(req);

        // Authenticated viewer/operator/admin map endpoints
        if ("/maps/active".equals(sub)) {
            if (!requireAuthenticatedUser(req, resp)) {
                return;
            }
            sendJson(resp, HttpServletResponse.SC_OK,
                    manager.getOfflineMapManager().getPublicActiveMapInfo(resolvePublicPrefix(req)));
            return;
        }
        if (sub.startsWith("/maps/tiles/")) {
            if (!requireAuthenticatedUser(req, resp)) {
                return;
            }
            String rawFile = URLDecoder.decode(sub.substring("/maps/tiles/".length()), StandardCharsets.UTF_8);
            manager.getOfflineMapManager().servePmTilesBytes(rawFile, req, resp);
            return;
        }

        // Authenticated viewer/operator/admin Cargo UFF read endpoints
        if ("/uff/active".equals(sub)) {
            if (!requireAuthenticatedUser(req, resp)) {
                return;
            }
            sendJson(resp, HttpServletResponse.SC_OK, manager.getCargoUffManager().getPublicActiveInfo());
            return;
        }
        if ("/uff/search".equals(sub)) {
            if (!requireAuthenticatedUser(req, resp)) {
                return;
            }
            String nearTime = req.getParameter("nearTime");
            if (nearTime == null || nearTime.isBlank()) {
                nearTime = req.getParameter("targetTimestamp");
            }
            sendJson(resp, HttpServletResponse.SC_OK, manager.getCargoUffManager().search(
                    req.getParameter("uffId"),
                    req.getParameter("vehicleId"),
                    req.getParameter("scannerId"),
                    nearTime,
                    parseIntOrNull(req.getParameter("windowMinutes")),
                    parseBoolOrNull(req.getParameter("fuzzy")),
                    parseIntOrNull(req.getParameter("limit"))
            ));
            return;
        }
        if ("/uff/case".equals(sub)) {
            if (!requireAuthenticatedUser(req, resp)) {
                return;
            }
            try {
                sendJson(resp, HttpServletResponse.SC_OK, manager.getCargoUffManager().getCaseMetadata(
                        req.getParameter("uffUuid"),
                        req.getParameter("bucketKey")
                ));
            } catch (IllegalArgumentException | SecurityException iae) {
                sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, iae.getMessage());
            } catch (IOException ioe) {
                sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, ioe.getMessage());
            }
            return;
        }
        if ("/uff/entry".equals(sub)) {
            if (!requireAuthenticatedUser(req, resp)) {
                return;
            }
            try {
                manager.getCargoUffManager().streamEntryToResponse(
                        req.getParameter("uffUuid"),
                        req.getParameter("bucketKey"),
                        req.getParameter("entry"),
                        req,
                        resp
                );
            } catch (SecurityException se) {
                sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, se.getMessage());
            } catch (IOException ioe) {
                if (!resp.isCommitted()) {
                    sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, ioe.getMessage());
                }
            }
            return;
        }

        // Authenticated viewer/operator/admin Organization SOP read & template endpoints
        if ("/sop".equals(sub)) {
            if (!requireAuthenticatedUser(req, resp)) {
                return;
            }
            sendJson(resp, HttpServletResponse.SC_OK, manager.getActiveSopPack());
            return;
        }
        if ("/sop/template".equals(sub)) {
            if (!requireAuthenticatedUser(req, resp)) {
                return;
            }
            sendDownload(resp, "application/json;charset=utf-8", "oscar-sop-pack-template.json",
                    manager.buildSopPackTemplateJson().getBytes(StandardCharsets.UTF_8));
            return;
        }

        // All remaining GET endpoints require Administrator role
        if (!requireAdminUser(req, resp)) {
            return;
        }

        if (sub.isEmpty() || "/".equals(sub) || "/status".equals(sub)) {
            sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(resolvePublicPrefix(req)));
            return;
        }
        if ("/eml".equals(sub)) {
            sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(resolvePublicPrefix(req)).get("eml"));
            return;
        }

        if ("/policy-packs/export".equals(sub)) {
            byte[] bytes = manager.getPolicyPackManager()
                    .exportCurrentPolicyJson(manager.getEffectiveCustomAdjudicationCodes())
                    .getBytes(StandardCharsets.UTF_8);
            sendDownload(resp, "application/json;charset=utf-8", "oscar-policy-pack.json", bytes);
            return;
        }
        if ("/diagnostics/export".equals(sub)) {
            byte[] bytes = manager.exportCurrentDiagnosticsPackJson().getBytes(StandardCharsets.UTF_8);
            sendDownload(resp, "application/json;charset=utf-8", "oscar-diagnostics-pack.json", bytes);
            return;
        }

        if ("/templates/ocr-pack.zip".equals(sub)) {
            sendDownload(resp, "application/zip", "oscar-ocr-pack-template.zip", manager.buildOcrStarterTemplateZip());
            return;
        }
        if ("/templates/isotope-library.json".equals(sub)) {
            sendDownload(resp, "application/json;charset=utf-8", "oscar-isotope-library-template.json",
                    manager.buildIsotopeLibraryTemplateJson().getBytes(StandardCharsets.UTF_8));
            return;
        }
        if ("/templates/policy-pack.json".equals(sub)) {
            sendDownload(resp, "application/json;charset=utf-8", "oscar-policy-pack-template.json",
                    manager.buildPolicyPackTemplateJson().getBytes(StandardCharsets.UTF_8));
            return;
        }
        if ("/templates/diagnostics-pack.json".equals(sub)) {
            sendDownload(resp, "application/json;charset=utf-8", "oscar-diagnostics-pack-template.json",
                    manager.buildDiagnosticsPackTemplateJson().getBytes(StandardCharsets.UTF_8));
            return;
        }
        if ("/templates/sop-pack.json".equals(sub)) {
            sendDownload(resp, "application/json;charset=utf-8", "oscar-sop-pack-template.json",
                    manager.buildSopPackTemplateJson().getBytes(StandardCharsets.UTF_8));
            return;
        }

        sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown runtime extensions endpoint: " + sub);
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String sub = normalizeSubpath(req);
        if ("/uff/stage-adjudication".equals(sub)) {
            if (!requireOperatorOrAdminUser(req, resp) || !requireCsrfHeader(req, resp)) {
                return;
            }
            try {
                JsonObject body = readJsonBody(req);
                String uffUuid = getString(body, "uffUuid");
                sendJson(resp, HttpServletResponse.SC_OK, manager.getCargoUffManager().stageForAdjudication(uffUuid));
            } catch (OscarServletSecurity.PayloadTooLargeException ptle) {
                sendJsonError(resp, OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, ptle.getMessage());
            } catch (IllegalArgumentException | SecurityException e) {
                sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
            } catch (Exception e) {
                logger.warn("Cargo UFF stage-adjudication failed: {}", e.getMessage());
                sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST,
                        e.getMessage() != null ? e.getMessage() : "Unable to stage Cargo UFF package");
            }
            return;
        }

        if (!requireAdminUser(req, resp) || !requireCsrfHeader(req, resp)) {
            return;
        }
        String prefix = resolvePublicPrefix(req);

        try {
            switch (sub) {
                case "/ocr/upload" -> {
                    String fn = requireFileName(req);
                    manager.uploadOcrPackage(fn, req.getInputStream());
                    auditExtension(req, "extension", "ocr_upload", "OcrExtension", fn, "Uploaded Vehicle OCR package '" + fn + "'");
                    sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                }
                case "/ocr/action" -> {
                    JsonObject body = readJsonBody(req);
                    String action = getString(body, "action");
                    if ("reset".equals(action)) {
                        manager.resetOcrToDefault();
                        auditExtension(req, "extension", "ocr_reset", "OcrExtension", "ocr", "Reset Vehicle OCR runtime to default");
                        sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                    } else {
                        sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Unsupported OCR action: " + action);
                    }
                }
                case "/maps/upload" -> {
                    String fn = requireFileName(req);
                    String displayName = req.getParameter("displayName");
                    boolean defaultBasemap = !"false".equalsIgnoreCase(req.getParameter("defaultBasemap"));
                    manager.getOfflineMapManager().uploadAndActivate(
                            fn, displayName, defaultBasemap, req.getInputStream(), prefix);
                    auditExtension(req, "extension", "map_upload", "OfflineMapPack", fn, "Uploaded and activated offline map pack '" + fn + "'");
                    sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                }
                case "/maps/action" -> {
                    JsonObject body = readJsonBody(req);
                    String action = getString(body, "action");
                    switch (action) {
                        case "reset" -> manager.getOfflineMapManager().resetToDefault(prefix);
                        case "activate" -> manager.getOfflineMapManager().activateExisting(
                                getString(body, "fileName"),
                                body.has("defaultBasemap") && body.get("defaultBasemap").isJsonPrimitive()
                                        ? body.get("defaultBasemap").getAsBoolean()
                                        : null,
                                getString(body, "displayName"),
                                prefix);
                        case "set-default" -> manager.getOfflineMapManager().setDefaultBasemap(
                                body.has("defaultBasemap") && body.get("defaultBasemap").getAsBoolean(),
                                prefix);
                        case "delete-pack" -> manager.getOfflineMapManager().deleteStoredPack(
                                getString(body, "fileName"), prefix);
                        default -> {
                            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Unsupported maps action: " + action);
                            return;
                        }
                    }
                    auditExtension(req, "extension", "map_" + action, "OfflineMapPack", getString(body, "fileName"),
                            "Offline map action '" + action + "'");
                    sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                }
                case "/spectroscopy/upload" -> {
                    String fn = requireFileName(req);
                    String mode = req.getParameter("executionMode");
                    manager.uploadSpectroscopyPackage(fn, mode, req.getInputStream());
                    auditExtension(req, "extension", "spectroscopy_upload", "SpectroscopyExtension", fn,
                            "Uploaded spectroscopy library '" + fn + "'");
                    sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                }
                case "/spectroscopy/action" -> {
                    JsonObject body = readJsonBody(req);
                    String action = getString(body, "action");
                    if ("reset".equals(action)) {
                        manager.resetSpectroscopyToDefault();
                    } else if ("set-mode".equals(action)) {
                        manager.setSpectroscopyMode(getString(body, "executionMode"));
                    } else {
                        sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Unsupported spectroscopy action: " + action);
                        return;
                    }
                    auditExtension(req, "extension", "spectroscopy_" + action, "SpectroscopyExtension", "spectroscopy",
                            "Spectroscopy action '" + action + "'");
                    sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                }
                case "/trusted-certs/upload" -> {
                    String fn = requireFileName(req);
                    manager.uploadTrustedCertificate(fn, req.getInputStream());
                    auditExtension(req, "security", "trusted_cert_upload", "TrustedCertificate", fn,
                            "Uploaded trusted CA certificate '" + fn + "'");
                    sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                }
                case "/trusted-certs/action" -> {
                    JsonObject body = readJsonBody(req);
                    String action = getString(body, "action");
                    if ("reset".equals(action)) {
                        manager.resetTrustedCertificatesToDefault();
                    } else if ("delete-cert".equals(action)) {
                        manager.deleteTrustedCertificate(getString(body, "fileName"));
                    } else {
                        sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Unsupported trusted-certs action: " + action);
                        return;
                    }
                    auditExtension(req, "security", "trusted_cert_" + action, "TrustedCertificate",
                            getString(body, "fileName"), "Trusted certificate action '" + action + "'");
                    sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                }
                case "/policy-packs/upload" -> {
                    String fn = requireFileName(req);
                    manager.uploadPolicyPack(fn, req.getInputStream());
                    auditExtension(req, "extension", "policy_pack_upload", "PolicyPack", fn,
                            "Uploaded adjudication/policy pack '" + fn + "'");
                    sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                }
                case "/policy-packs/action" -> {
                    JsonObject body = readJsonBody(req);
                    String action = getString(body, "action");
                    if ("reset".equals(action)) {
                        manager.resetPolicyPack();
                    } else {
                        sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Unsupported policy-packs action: " + action);
                        return;
                    }
                    auditExtension(req, "extension", "policy_pack_reset", "PolicyPack", "policy-pack",
                            "Reset policy pack to default");
                    sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                }
                case "/diagnostics/upload" -> {
                    String fn = requireFileName(req);
                    manager.uploadDiagnosticsPackage(fn, req.getInputStream());
                    auditExtension(req, "extension", "diagnostics_upload", "DiagnosticsPack", fn,
                            "Uploaded predictive diagnostics pack '" + fn + "'");
                    sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                }
                case "/diagnostics/action" -> {
                    JsonObject body = readJsonBody(req);
                    String action = getString(body, "action");
                    if ("reset".equals(action)) {
                        manager.resetDiagnosticsToDefault();
                        auditExtension(req, "extension", "diagnostics_reset", "DiagnosticsPack", "diagnostics",
                                "Reset predictive diagnostics rules to default");
                        sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                    } else {
                        sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Unsupported diagnostics action: " + action);
                    }
                }
                case "/sop", "/sop/upload" -> {
                    UploadedSopPayload sopUpload = readSopUploadPayload(req);
                    Map<String, Object> activeSop = manager.uploadSopPack(sopUpload.fileName(), sopUpload.bytes());
                    auditExtension(req, "sop", "update", "OrganizationSopPack", sopUpload.fileName(),
                            "Updated Organization SOP pack '" + sopUpload.fileName() + "'");
                    sendJson(resp, HttpServletResponse.SC_OK, activeSop);
                }
                case "/sop/reset" -> {
                    Map<String, Object> resetSop = manager.resetSopPack();
                    auditExtension(req, "sop", "reset", "OrganizationSopPack", "sop",
                            "Reset Organization SOP pack to built-in default");
                    sendJson(resp, HttpServletResponse.SC_OK, resetSop);
                }
                case "/sop/action" -> {
                    JsonObject body = readJsonBody(req);
                    String action = getString(body, "action");
                    if ("reset".equals(action)) {
                        Map<String, Object> resetSop = manager.resetSopPack();
                        auditExtension(req, "sop", "reset", "OrganizationSopPack", "sop",
                                "Reset Organization SOP pack to built-in default");
                        sendJson(resp, HttpServletResponse.SC_OK, resetSop);
                    } else {
                        sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Unsupported SOP action: " + action);
                    }
                }
                case "/eml/upload" -> {
                    String fn = requireFileName(req);
                    String sig = req.getHeader("X-OSCAR-EML-Signature");
                    if (sig == null || sig.isBlank()) {
                        sig = req.getParameter("signature");
                    }
                    manager.uploadEmlPlugin(fn, req.getInputStream(), sig);
                    auditExtension(req, "extension", "eml_upload", "EmlPlugin", fn,
                            "Uploaded external EML plugin archive '" + fn + "'");
                    sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                }
                case "/eml/action" -> {
                    JsonObject body = readJsonBody(req);
                    String action = getString(body, "action");
                    if ("reset".equals(action) || "unload".equals(action)) {
                        manager.unloadEmlPlugin();
                    } else {
                        sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Unsupported EML action: " + action);
                        return;
                    }
                    auditExtension(req, "extension", "eml_" + action, "EmlPlugin", "eml",
                            "Unloaded/reset external EML plugin");
                    sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                }
                case "/uff/action" -> {
                    JsonObject body = readJsonBody(req);
                    String action = getString(body, "action");
                    switch (action) {
                        case "save-config" -> {
                            boolean enabled = body.has("enabled") && body.get("enabled").isJsonPrimitive()
                                    && body.get("enabled").getAsBoolean();
                            boolean clearPassword = body.has("clearPassword") && body.get("clearPassword").isJsonPrimitive()
                                    && body.get("clearPassword").getAsBoolean();
                            String rawPass = body.has("password") && body.get("password").isJsonPrimitive()
                                    ? body.get("password").getAsString()
                                    : null;
                            Integer winMin = body.has("correlationWindowMinutes") && body.get("correlationWindowMinutes").isJsonPrimitive()
                                    ? body.get("correlationWindowMinutes").getAsInt()
                                    : null;
                            Boolean fuzzy = body.has("allowFuzzyOcrMatch") && body.get("allowFuzzyOcrMatch").isJsonPrimitive()
                                    ? body.get("allowFuzzyOcrMatch").getAsBoolean()
                                    : null;
                            Map<String, Object> uffStatus = manager.getCargoUffManager().updateConfigAsync(
                                    enabled,
                                    getString(body, "sourceType"),
                                    getString(body, "shareUrl"),
                                    getString(body, "subPath"),
                                    getString(body, "localPath"),
                                    getString(body, "domain"),
                                    getString(body, "username"),
                                    rawPass,
                                    clearPassword,
                                    winMin,
                                    fuzzy
                            );
                            auditExtension(req, "extension", "uff_save_config", "CargoUffConfig", "cargo-uff",
                                    "Updated Cargo UFF configuration (enabled=" + enabled + ", source=" + getString(body, "sourceType") + ")");
                            Map<String, Object> fullStatus = manager.getFullStatus(prefix);
                            fullStatus.put("uff", uffStatus);
                            sendJson(resp, HttpServletResponse.SC_OK, fullStatus);
                        }
                        case "test-connection" -> {
                            String rawPass = body.has("password") && body.get("password").isJsonPrimitive()
                                    ? body.get("password").getAsString()
                                    : null;
                            Map<String, Object> testResult = manager.getCargoUffManager().testConnection(
                                    getString(body, "sourceType"),
                                    getString(body, "shareUrl"),
                                    body.has("subPath") ? getString(body, "subPath") : null,
                                    getString(body, "localPath"),
                                    body.has("domain") ? getString(body, "domain") : null,
                                    body.has("username") ? getString(body, "username") : null,
                                    rawPass
                            );
                            sendJson(resp, HttpServletResponse.SC_OK, testResult);
                        }
                        case "refresh" -> {
                            boolean triggered = manager.getCargoUffManager().triggerAsyncRefresh(true);
                            Map<String, Object> fullStatus = manager.getFullStatus(prefix);
                            fullStatus.put("uff", manager.getCargoUffManager().getAdminStatus(triggered));
                            sendJson(resp, HttpServletResponse.SC_OK, fullStatus);
                        }
                        case "reset" -> {
                            manager.getCargoUffManager().resetToDisabled();
                            auditExtension(req, "extension", "uff_reset", "CargoUffConfig", "cargo-uff",
                                    "Reset Cargo UFF configuration to disabled");
                            sendJson(resp, HttpServletResponse.SC_OK, manager.getFullStatus(prefix));
                        }
                        default -> sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Unsupported UFF action: " + action);
                    }
                }
                default -> sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown runtime extensions action path: " + sub);
            }
        } catch (OscarServletSecurity.PayloadTooLargeException ptle) {
            sendJsonError(resp, OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, ptle.getMessage());
        } catch (SecurityException se) {
            logger.warn("Security policy rejected runtime extension upload on {}: {}", sub, se.getMessage());
            int status = "/trusted-certs/upload".equals(sub)
                    ? HttpServletResponse.SC_BAD_REQUEST
                    : HttpServletResponse.SC_FORBIDDEN;
            sendJsonError(resp, status, se.getMessage());
        } catch (IllegalArgumentException iae) {
            logger.warn("Invalid runtime extension request on {}: {}", sub, iae.getMessage());
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, iae.getMessage());
        } catch (IllegalStateException ise) {
            logger.warn("Runtime extension state rejected request on {}: {}", sub, ise.getMessage());
            sendJsonError(resp, HttpServletResponse.SC_CONFLICT, ise.getMessage());
        } catch (Exception e) {
            logger.error("Runtime extension operation failed on {}: {}", sub, e.getMessage(), e);
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST,
                    e.getMessage() != null ? e.getMessage() : "Extension validation failed");
        }
    }

    @Override
    protected void doDelete(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String sub = normalizeSubpath(req);
        if ("/sop".equals(sub)) {
            if (!requireAdminUser(req, resp) || !requireCsrfHeader(req, resp)) {
                return;
            }
            try {
                Map<String, Object> resetSop = manager.resetSopPack();
                auditExtension(req, "sop", "reset", "OrganizationSopPack", "sop",
                        "Reset Organization SOP pack to built-in default (DELETE /sop)");
                sendJson(resp, HttpServletResponse.SC_OK, resetSop);
            } catch (SecurityException se) {
                logger.warn("Security policy rejected SOP reset on DELETE /sop: {}", se.getMessage());
                sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, se.getMessage());
            } catch (IllegalStateException ise) {
                logger.warn("SOP reset rejected on DELETE /sop: {}", ise.getMessage());
                sendJsonError(resp, HttpServletResponse.SC_CONFLICT, ise.getMessage());
            } catch (Exception e) {
                logger.error("Failed resetting Organization SOP pack on DELETE /sop: {}", e.getMessage(), e);
                sendJsonError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                        e.getMessage() != null ? e.getMessage() : "Unable to reset Organization SOP pack");
            }
            return;
        }
        sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown runtime extensions DELETE endpoint: " + sub);
    }

    private static void auditExtension(
            HttpServletRequest req,
            String category,
            String action,
            String targetType,
            String targetId,
            String summary
    ) {
        String actor = OscarServletSecurity.resolveUsername(req);
        String authMode = req.getHeader("X-Oscar-Tunnel-Secret") != null ? "trusted-tunnel" : "session";
        String clientIp = req.getHeader("X-Forwarded-For");
        if (clientIp == null || clientIp.isBlank()) {
            clientIp = req.getRemoteAddr();
        } else if (clientIp.contains(",")) {
            clientIp = clientIp.substring(0, clientIp.indexOf(',')).trim();
        }
        OscarSettingsAuditLog.defaultLog().recordSimple(
                actor, authMode, clientIp, category, action, targetType, targetId, targetId,
                HttpServletResponse.SC_OK, summary
        );
    }

    private record UploadedSopPayload(String fileName, byte[] bytes) {}

    private static UploadedSopPayload readSopUploadPayload(HttpServletRequest req) throws IOException {
        String contentType = req.getContentType();
        if (contentType == null || contentType.isBlank()) {
            contentType = req.getHeader("Content-Type");
        }
        String fallbackName = optionalFileName(req, "organization-sop.json");

        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("multipart/form-data")) {
            Matcher bm = MULTIPART_BOUNDARY_PATTERN.matcher(contentType);
            if (!bm.find()) {
                throw new IllegalArgumentException("Missing multipart/form-data boundary parameter");
            }
            String boundary = bm.group(1) != null ? bm.group(1) : bm.group(2);
            if (boundary == null || boundary.isBlank()) {
                throw new IllegalArgumentException("Invalid empty multipart/form-data boundary");
            }
            byte[] rawBody = readBoundedBytes(req, SopPackManager.MAX_SOP_BYTES + MULTIPART_OVERHEAD_BYTES);
            return extractMultipartSopFile(rawBody, boundary, fallbackName);
        }

        byte[] rawJson = readBoundedBytes(req, SopPackManager.MAX_SOP_BYTES);
        return new UploadedSopPayload(fallbackName, rawJson);
    }

    private static UploadedSopPayload extractMultipartSopFile(
            byte[] rawBody,
            String boundary,
            String fallbackName
    ) {
        String rawLatin1 = new String(rawBody, StandardCharsets.ISO_8859_1);
        String delimiter = "--" + boundary;
        int pos = rawLatin1.indexOf(delimiter);
        if (pos < 0) {
            throw new IllegalArgumentException("Malformed multipart/form-data payload (boundary not found)");
        }

        UploadedSopPayload fallbackJsonCandidate = null;
        while (pos >= 0) {
            int partStart = pos + delimiter.length();
            if (partStart + 2 <= rawLatin1.length() && rawLatin1.startsWith("--", partStart)) {
                break; // Closing boundary
            }
            if (rawLatin1.startsWith("\r\n", partStart)) {
                partStart += 2;
            } else if (partStart < rawLatin1.length() && rawLatin1.charAt(partStart) == '\n') {
                partStart += 1;
            }

            int nextBoundary = rawLatin1.indexOf(delimiter, partStart);
            if (nextBoundary < 0) {
                break;
            }
            int partEnd = nextBoundary;
            if (partEnd >= 2 && rawLatin1.charAt(partEnd - 2) == '\r' && rawLatin1.charAt(partEnd - 1) == '\n') {
                partEnd -= 2;
            } else if (partEnd >= 1 && rawLatin1.charAt(partEnd - 1) == '\n') {
                partEnd -= 1;
            }

            int headerSplit = rawLatin1.indexOf("\r\n\r\n", partStart);
            int headerSepLen = 4;
            if (headerSplit < 0 || headerSplit >= partEnd) {
                headerSplit = rawLatin1.indexOf("\n\n", partStart);
                headerSepLen = 2;
            }
            if (headerSplit >= partStart && headerSplit + headerSepLen <= partEnd) {
                String headersBlock = rawLatin1.substring(partStart, headerSplit);
                int bodyStart = headerSplit + headerSepLen;
                byte[] partBytes = Arrays.copyOfRange(rawBody, bodyStart, partEnd);

                Matcher fnMatcher = CONTENT_DISPOSITION_FILENAME_PATTERN.matcher(headersBlock);
                if (fnMatcher.find()) {
                    String fn = fnMatcher.group(1) != null ? fnMatcher.group(1) : fnMatcher.group(2);
                    String resolvedName = (fn != null && !fn.isBlank()) ? fn.trim() : fallbackName;
                    return new UploadedSopPayload(resolvedName, partBytes);
                }
                if (fallbackJsonCandidate == null && partBytes.length > 0) {
                    String trimmed = new String(partBytes, StandardCharsets.UTF_8).trim();
                    if (trimmed.startsWith("{")) {
                        fallbackJsonCandidate = new UploadedSopPayload(fallbackName, partBytes);
                    }
                }
            }
            pos = nextBoundary;
        }

        if (fallbackJsonCandidate != null) {
            return fallbackJsonCandidate;
        }
        throw new IllegalArgumentException("Multipart SOP upload did not contain a JSON file part");
    }

    private static byte[] readBoundedBytes(HttpServletRequest req, int maxBytes) throws IOException {
        long declaredLen = -1L;
        try {
            declaredLen = req.getContentLengthLong();
        } catch (RuntimeException ignored) {
            // Proxy stubs may leave getContentLengthLong unimplemented
        }
        if (declaredLen > maxBytes) {
            throw new OscarServletSecurity.PayloadTooLargeException(maxBytes);
        }
        InputStream in = req.getInputStream();
        if (in == null) {
            return new byte[0];
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            total += n;
            if (total > maxBytes) {
                throw new OscarServletSecurity.PayloadTooLargeException(maxBytes);
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String optionalFileName(HttpServletRequest req, String fallback) {
        String fn = req.getParameter("filename");
        if (fn == null || fn.isBlank()) {
            fn = req.getParameter("fileName");
        }
        if (fn == null || fn.isBlank()) {
            fn = req.getHeader("X-File-Name");
        }
        return (fn != null && !fn.isBlank()) ? fn.trim() : fallback;
    }

    private boolean requireAuthenticatedUser(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String user = OscarServletSecurity.resolveUsername(req);
        if (user == null || user.isBlank()) {
            sendJsonError(resp, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required");
            return false;
        }
        if (!OscarServletSecurity.hasValidInteractiveUserRole(hub, req, user)) {
            sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Valid OSCAR user role required");
            return false;
        }
        return true;
    }

    private boolean requireOperatorOrAdminUser(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String user = OscarServletSecurity.resolveUsername(req);
        if (user == null || user.isBlank()) {
            sendJsonError(resp, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required");
            return false;
        }
        if (!OscarServletSecurity.isOperatorOrAdmin(hub, req, user)) {
            sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN,
                    "Operator or Administrator role is required to stage Cargo UFF adjudication files.");
            return false;
        }
        return true;
    }

    private static Integer parseIntOrNull(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Boolean parseBoolOrNull(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        if ("true".equalsIgnoreCase(s.trim())) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(s.trim())) return Boolean.FALSE;
        return null;
    }

    private boolean requireAdminUser(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String user = OscarServletSecurity.resolveUsername(req);
        if (user == null || user.isBlank()) {
            sendJsonError(resp, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required");
            return false;
        }
        if (!OscarServletSecurity.isAdmin(hub, req, user)) {
            sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN,
                    "Administrator role is required to manage OSCAR runtime extensions.");
            return false;
        }
        return true;
    }

    private static boolean requireCsrfHeader(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String xrw = req.getHeader("X-Requested-With");
        String secFetchSite = req.getHeader("Sec-Fetch-Site");
        if ("OSCAR-Viewer".equals(xrw) || "XMLHttpRequest".equalsIgnoreCase(xrw)) {
            return true;
        }
        if (secFetchSite != null && Set.of("same-origin", "none").contains(secFetchSite.trim().toLowerCase())) {
            return true;
        }
        // Allow non-browser CLI/API clients that do not send Origin/Sec-Fetch-Site headers
        if (req.getHeader("Origin") == null && secFetchSite == null) {
            return true;
        }
        sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN,
                "Cross-origin state-changing request rejected (missing X-Requested-With: OSCAR-Viewer header).");
        return false;
    }

    private static String requireFileName(HttpServletRequest req) {
        String fn = req.getParameter("filename");
        if (fn == null || fn.isBlank()) {
            fn = req.getParameter("fileName");
        }
        if (fn == null || fn.isBlank()) {
            fn = req.getHeader("X-File-Name");
        }
        if (fn == null || fn.isBlank()) {
            throw new IllegalArgumentException("Missing 'filename' query parameter or 'X-File-Name' header");
        }
        return fn.trim();
    }

    private static JsonObject readJsonBody(HttpServletRequest req) throws IOException {
        return OscarServletSecurity.readBoundedJsonObject(req);
    }

    private static String getString(JsonObject obj, String key) {
        if (obj != null && obj.has(key) && obj.get(key).isJsonPrimitive()) {
            return obj.get(key).getAsString().trim();
        }
        return "";
    }

    private static String normalizeSubpath(HttpServletRequest req) {
        String info = req.getPathInfo();
        if (info == null || info.isBlank()) {
            return "";
        }
        String norm = info.replace('\\', '/');
        while (norm.length() > 1 && norm.endsWith("/")) {
            norm = norm.substring(0, norm.length() - 1);
        }
        return norm;
    }

    private static String resolvePublicPrefix(HttpServletRequest req) {
        String ctx = req.getContextPath() == null ? "" : req.getContextPath();
        String sp = req.getServletPath() == null ? "" : req.getServletPath();
        String combined = (ctx + sp).replaceAll("/+$", "");
        return combined.isEmpty() ? PUBLIC_SERVLET_PREFIX : combined;
    }

    private static void sendDownload(HttpServletResponse resp, String contentType, String fileName, byte[] payload) throws IOException {
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.setContentType(contentType);
        resp.setContentLength(payload.length);
        resp.setHeader("Content-Disposition", "attachment; filename=\"" + fileName + "\"");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.getOutputStream().write(payload);
        resp.getOutputStream().flush();
    }

    private static void sendJson(HttpServletResponse resp, int status, Object payload) throws IOException {
        byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        resp.setStatus(status);
        resp.setContentType("application/json;charset=utf-8");
        resp.setContentLength(bytes.length);
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.getOutputStream().write(bytes);
        resp.getOutputStream().flush();
    }

    private static void sendJsonError(HttpServletResponse resp, int status, String message) throws IOException {
        sendJson(resp, status, Map.of("error", message == null ? "Request failed" : message));
    }
}
