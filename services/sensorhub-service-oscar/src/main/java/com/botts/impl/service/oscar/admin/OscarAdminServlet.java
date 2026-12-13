/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.botts.impl.service.oscar.admin.siteref.SiteReferenceCollector;
import com.botts.impl.service.oscar.admin.siteref.SiteReferenceHtmlRenderer;
import com.botts.impl.service.oscar.security.OscarServletSecurity;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.sensorhub.api.ISensorHub;
import org.slf4j.Logger;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Administrator-only HTTP servlet mounted at {@code /sensorhub/oscar/admin/*}
 * powering OSCAR Viewer's unified {@code /admin} console and built-in
 * Zero-Secret Site Architecture &amp; Network Reference exporter.
 *
 * <p>Security invariants:
 * <ul>
 *   <li>Every endpoint requires an authenticated {@code admin} role user
 *       ({@code svc-fed-*} service accounts are always rejected).</li>
 *   <li>Every state-mutating method ({@code POST}, {@code PUT}, {@code DELETE})
 *       enforces strict CSRF protection ({@code X-Requested-With} header or
 *       same-origin {@code Origin} / {@code Sec-Fetch-Site}).</li>
 *   <li>All JSON and binary upload bodies enforce strict byte caps mapped to
 *       HTTP {@code 413 Payload Too Large}.</li>
 *   <li>All responses emit {@code Cache-Control: no-store},
 *       {@code X-Content-Type-Options: nosniff}, and
 *       {@code Cross-Origin-Resource-Policy: same-origin}.</li>
 * </ul>
 */
public final class OscarAdminServlet extends HttpServlet {

    public static final String ENDPOINT_WILDCARD = "/oscar/admin/*";
    public static final String PUBLIC_SERVLET_PREFIX = "/sensorhub/oscar/admin";

    private static final int MAX_ADMIN_JSON_BYTES = 2 * 1024 * 1024;
    private static final DateTimeFormatter FILE_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);

    private final ISensorHub hub;
    private final AdminModuleService moduleService;
    private final AdminLaneAndServiceFacade facade;
    private final SiteReferenceCollector siteReferenceCollector;
    private final Logger logger;

    public OscarAdminServlet(ISensorHub hub, Logger logger) {
        this(hub, new AdminModuleService(hub, logger), new SiteReferenceCollector(), logger);
    }

    public OscarAdminServlet(
            ISensorHub hub,
            AdminModuleService moduleService,
            SiteReferenceCollector siteReferenceCollector,
            Logger logger
    ) {
        this.hub = Objects.requireNonNull(hub, "hub");
        this.moduleService = Objects.requireNonNull(moduleService, "moduleService");
        this.facade = new AdminLaneAndServiceFacade(hub, moduleService, logger);
        this.siteReferenceCollector = Objects.requireNonNull(siteReferenceCollector, "siteReferenceCollector");
        this.logger = logger;
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!requireAdmin(req, resp)) {
            return;
        }
        String sub = normalizeSubpath(req);
        if (containsUnsafePathTokens(sub)) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid admin request path");
            return;
        }
        Locale locale = resolveLocale(req);

        try {
            if ("/".equals(sub) || "/modules".equals(sub)) {
                sendJson(resp, HttpServletResponse.SC_OK, moduleService.listModules(locale));
                return;
            }
            if ("/module-types".equals(sub)) {
                sendJson(resp, HttpServletResponse.SC_OK, moduleService.listModuleTypes(locale));
                return;
            }
            if (sub.startsWith("/modules/")) {
                String tail = sub.substring("/modules/".length());
                if (tail.endsWith("/readme")) {
                    String id = urlDecodeSegment(tail.substring(0, tail.length() - "/readme".length()));
                    sendJson(resp, HttpServletResponse.SC_OK, moduleService.getModuleReadme(id, locale));
                    return;
                }
                if (!tail.contains("/")) {
                    sendJson(resp, HttpServletResponse.SC_OK,
                            moduleService.getModuleDetail(urlDecodeSegment(tail), locale));
                    return;
                }
            }
            if ("/service".equals(sub)) {
                sendJson(resp, HttpServletResponse.SC_OK, facade.getOscarServiceDetail(locale));
                return;
            }
            if ("/lanes".equals(sub)) {
                sendJson(resp, HttpServletResponse.SC_OK, facade.listLanes(locale));
                return;
            }
            if ("/mobile-detectors".equals(sub)) {
                sendJson(resp, HttpServletResponse.SC_OK, facade.listMobileDetectors(locale));
                return;
            }
            if ("/spreadsheet/export".equals(sub)) {
                byte[] csv = facade.exportSpreadsheetCsv();
                applySecurityHeaders(resp);
                resp.setStatus(HttpServletResponse.SC_OK);
                resp.setContentType("text/csv; charset=UTF-8");
                resp.setHeader("Content-Disposition", "attachment; filename=\"oscar-lanes-config.csv\"");
                resp.setContentLength(csv.length);
                resp.getOutputStream().write(csv);
                return;
            }
            if ("/site-diagram".equals(sub)) {
                sendJson(resp, HttpServletResponse.SC_OK, facade.getSiteDiagramState());
                return;
            }
            if ("/site-reference".equals(sub)) {
                handleSiteReferenceGet(req, resp, locale);
                return;
            }

            sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown admin endpoint: " + sub);
        } catch (Exception e) {
            handleException(resp, e, "Admin GET request failed");
        }
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!requireAdmin(req, resp) || !verifyCsrf(req, resp)) {
            return;
        }
        String sub = normalizeSubpath(req);
        if (containsUnsafePathTokens(sub)) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid admin request path");
            return;
        }
        Locale locale = resolveLocale(req);

        try {
            if ("/modules".equals(sub)) {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                String moduleClass = getStr(body, "moduleClass");
                String name = getStr(body, "name");
                JsonObject cfg = body.has("config") && body.get("config").isJsonObject()
                        ? body.getAsJsonObject("config") : null;
                Boolean autoStart = body.has("autoStart") && body.get("autoStart").isJsonPrimitive()
                        ? body.get("autoStart").getAsBoolean() : null;
                sendJson(resp, HttpServletResponse.SC_CREATED,
                        moduleService.createModule(moduleClass, name, cfg, autoStart, locale));
                return;
            }
            if (sub.startsWith("/modules/")) {
                String tail = sub.substring("/modules/".length());
                int slash = tail.lastIndexOf('/');
                if (slash > 0) {
                    String id = urlDecodeSegment(tail.substring(0, slash));
                    String action = tail.substring(slash + 1);
                    if ("init".equals(action) || "start".equals(action) || "stop".equals(action) || "restart".equals(action)) {
                        sendJson(resp, HttpServletResponse.SC_OK,
                                moduleService.runLifecycleAction(id, action, locale));
                        return;
                    }
                }
            }
            if ("/lanes".equals(sub)) {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                sendJson(resp, HttpServletResponse.SC_CREATED, facade.createLane(body, locale));
                return;
            }
            if ("/mobile-detectors".equals(sub)) {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                sendJson(resp, HttpServletResponse.SC_CREATED, facade.createMobileDetector(body, locale));
                return;
            }
            if ("/spreadsheet/preview".equals(sub)) {
                String csv = readCsvBody(req);
                sendJson(resp, HttpServletResponse.SC_OK, facade.previewSpreadsheetCsv(csv));
                return;
            }
            if ("/spreadsheet/import".equals(sub)) {
                String filename = req.getParameter("filename");
                String csv = readCsvBody(req);
                sendJson(resp, HttpServletResponse.SC_OK, facade.importSpreadsheetCsv(filename, csv));
                return;
            }
            if ("/site-diagram/upload".equals(sub)) {
                String filename = req.getParameter("filename");
                byte[] bytes = readBoundedBytes(req, AdminLaneAndServiceFacade.MAX_SITE_DIAGRAM_BYTES);
                Double lowerLat = parseOptionalDouble(req.getParameter("lowerLat"));
                Double lowerLon = parseOptionalDouble(req.getParameter("lowerLon"));
                Double upperLat = parseOptionalDouble(req.getParameter("upperLat"));
                Double upperLon = parseOptionalDouble(req.getParameter("upperLon"));
                sendJson(resp, HttpServletResponse.SC_OK,
                        facade.uploadSiteDiagram(filename, bytes, lowerLat, lowerLon, upperLat, upperLon));
                return;
            }

            sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown admin POST endpoint: " + sub);
        } catch (Exception e) {
            handleException(resp, e, "Admin POST request failed");
        }
    }

    @Override
    protected void doPut(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!requireAdmin(req, resp) || !verifyCsrf(req, resp)) {
            return;
        }
        String sub = normalizeSubpath(req);
        if (containsUnsafePathTokens(sub)) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid admin request path");
            return;
        }
        Locale locale = resolveLocale(req);

        try {
            if ("/service".equals(sub)) {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                JsonObject cfg = body.has("config") && body.get("config").isJsonObject()
                        ? body.getAsJsonObject("config") : body;
                boolean restart = !body.has("applyAndRestart") || body.get("applyAndRestart").getAsBoolean();
                sendJson(resp, HttpServletResponse.SC_OK, facade.updateOscarService(cfg, restart, locale));
                return;
            }
            if (sub.startsWith("/modules/")) {
                String tail = sub.substring("/modules/".length());
                if (tail.endsWith("/config")) {
                    String id = urlDecodeSegment(tail.substring(0, tail.length() - "/config".length()));
                    JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                    JsonObject cfg = body.has("config") && body.get("config").isJsonObject()
                            ? body.getAsJsonObject("config") : body;
                    boolean restart = !body.has("applyAndRestart") || body.get("applyAndRestart").getAsBoolean();
                    sendJson(resp, HttpServletResponse.SC_OK,
                            moduleService.updateModuleConfig(id, cfg, restart, locale));
                    return;
                }
            }
            if (sub.startsWith("/lanes/")) {
                String id = urlDecodeSegment(sub.substring("/lanes/".length()));
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                sendJson(resp, HttpServletResponse.SC_OK, facade.updateLane(id, body, locale));
                return;
            }
            if (sub.startsWith("/mobile-detectors/")) {
                String id = urlDecodeSegment(sub.substring("/mobile-detectors/".length()));
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                sendJson(resp, HttpServletResponse.SC_OK, facade.updateMobileDetector(id, body, locale));
                return;
            }
            if ("/site-diagram/bounds".equals(sub)) {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                sendJson(resp, HttpServletResponse.SC_OK, facade.updateSiteDiagramBounds(body));
                return;
            }

            sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown admin PUT endpoint: " + sub);
        } catch (Exception e) {
            handleException(resp, e, "Admin PUT request failed");
        }
    }

    @Override
    protected void doDelete(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!requireAdmin(req, resp) || !verifyCsrf(req, resp)) {
            return;
        }
        String sub = normalizeSubpath(req);
        if (containsUnsafePathTokens(sub)) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid admin request path");
            return;
        }

        try {
            if (sub.startsWith("/modules/") && !sub.substring("/modules/".length()).contains("/")) {
                String id = urlDecodeSegment(sub.substring("/modules/".length()));
                sendJson(resp, HttpServletResponse.SC_OK, moduleService.deleteModule(id));
                return;
            }
            if (sub.startsWith("/lanes/") && !sub.substring("/lanes/".length()).contains("/")) {
                String id = urlDecodeSegment(sub.substring("/lanes/".length()));
                sendJson(resp, HttpServletResponse.SC_OK, facade.deleteLane(id));
                return;
            }
            if (sub.startsWith("/mobile-detectors/") && !sub.substring("/mobile-detectors/".length()).contains("/")) {
                String id = urlDecodeSegment(sub.substring("/mobile-detectors/".length()));
                sendJson(resp, HttpServletResponse.SC_OK, facade.deleteMobileDetector(id));
                return;
            }

            sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown admin DELETE endpoint: " + sub);
        } catch (Exception e) {
            handleException(resp, e, "Admin DELETE request failed");
        }
    }

    // -------------------------------------------------------------------------
    // Site Architecture & Network Reference Handler
    // -------------------------------------------------------------------------

    private void handleSiteReferenceGet(HttpServletRequest req, HttpServletResponse resp, Locale locale)
            throws IOException {
        String format = req.getParameter("format");
        String normFormat = (format == null || format.isBlank()) ? "json" : format.trim().toLowerCase(Locale.ROOT);
        if (!"json".equals(normFormat) && !"html".equals(normFormat)) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST,
                    "Unsupported site-reference format (expected 'json' or 'html')");
            return;
        }
        boolean download = "true".equalsIgnoreCase(req.getParameter("download"));

        SiteReferenceCollector.CollectedSiteReference collected =
                siteReferenceCollector.collectLive(hub, locale);
        if (!collected.document().redactionVerification().verifiedZeroSecrets()) {
            sendJsonError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Zero-secret redaction verification failed; export aborted");
            return;
        }

        String ts = FILE_TS.format(Clock.systemUTC().instant());
        String lang = collected.document().lang();
        if ("html".equals(normFormat)) {
            String html = SiteReferenceHtmlRenderer.renderHtml(collected.document(), locale);
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            applySecurityHeaders(resp);
            resp.setHeader("Content-Security-Policy",
                    "default-src 'none'; style-src 'unsafe-inline'; img-src 'self' data:; font-src 'self'");
            resp.setStatus(HttpServletResponse.SC_OK);
            resp.setContentType("text/html; charset=UTF-8");
            if (download) {
                resp.setHeader("Content-Disposition",
                        "attachment; filename=\"oscar-site-reference-" + lang + "-" + ts + ".html\"");
            }
            resp.setContentLength(bytes.length);
            resp.getOutputStream().write(bytes);
            return;
        }

        byte[] bytes = AdminConfigJsonCodec.plainGson().toJson(collected.redactedJson()).getBytes(StandardCharsets.UTF_8);
        applySecurityHeaders(resp);
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.setContentType("application/json; charset=UTF-8");
        if (download) {
            resp.setHeader("Content-Disposition",
                    "attachment; filename=\"oscar-site-reference-" + lang + "-" + ts + ".json\"");
        }
        resp.setContentLength(bytes.length);
        resp.getOutputStream().write(bytes);
    }

    // -------------------------------------------------------------------------
    // Security, Parsing & Response Helpers
    // -------------------------------------------------------------------------

    private boolean requireAdmin(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String username = OscarServletSecurity.resolveUsername(req);
        if (username == null || username.isBlank()) {
            sendJsonError(resp, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required");
            return false;
        }
        if (OscarServletSecurity.isAdmin(hub, req, username)) {
            return true;
        }
        sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Administrator role required");
        return false;
    }

    private static boolean verifyCsrf(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String xrw = req.getHeader("X-Requested-With");
        if (xrw != null && !xrw.isBlank()) {
            return true;
        }
        String secFetch = req.getHeader("Sec-Fetch-Site");
        if ("same-origin".equalsIgnoreCase(secFetch)) {
            return true;
        }
        String origin = req.getHeader("Origin");
        if (origin != null && !origin.isBlank()) {
            try {
                URI originUri = URI.create(origin.trim());
                String hostHeader = req.getHeader("X-Forwarded-Host");
                if (hostHeader == null || hostHeader.isBlank()) {
                    hostHeader = req.getHeader("Host");
                }
                if (hostHeader != null && !hostHeader.isBlank() && originUri.getHost() != null) {
                    String expectedHost = hostHeader.split(",", 2)[0].trim();
                    String originHostPort = originUri.getPort() > 0
                            ? originUri.getHost() + ":" + originUri.getPort()
                            : originUri.getHost();
                    if (originHostPort.equalsIgnoreCase(expectedHost)
                            || originUri.getHost().equalsIgnoreCase(expectedHost.split(":", 2)[0])) {
                        return true;
                    }
                }
            } catch (IllegalArgumentException ignored) {
                // Malformed Origin falls through to 403
            }
        }
        sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN,
                "CSRF validation failed: missing X-Requested-With header or same-origin Origin");
        return false;
    }

    private void handleException(HttpServletResponse resp, Exception e, String fallbackMsg) throws IOException {
        if (e instanceof OscarServletSecurity.PayloadTooLargeException ptle) {
            sendJsonError(resp, OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, ptle.getMessage());
        } else if (e instanceof AdminModuleService.ForbiddenModuleOperationException || e instanceof SecurityException) {
            sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, e.getMessage());
        } else if (e instanceof AdminModuleService.ModuleNotFoundException) {
            sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, e.getMessage());
        } else if (e instanceof IllegalArgumentException) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
        } else if (e instanceof IllegalStateException) {
            sendJsonError(resp, HttpServletResponse.SC_CONFLICT, e.getMessage());
        } else if (e instanceof IOException && resp.isCommitted()) {
            // Client navigated away / aborted connection mid-response; nothing to write
            return;
        } else {
            if (logger != null) {
                logger.warn("{}: {}", fallbackMsg, e.toString());
            }
            if (!resp.isCommitted()) {
                sendJsonError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                        e.getMessage() != null && !e.getMessage().isBlank() ? e.getMessage() : fallbackMsg);
            }
        }
    }

    private static String readCsvBody(HttpServletRequest req) throws IOException {
        String contentType = req.getContentType();
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("application/json")) {
            JsonObject obj = OscarServletSecurity.readBoundedJsonObject(req, AdminLaneAndServiceFacade.MAX_CSV_BYTES);
            JsonElement csvEl = obj.get("csv");
            if (csvEl == null || !csvEl.isJsonPrimitive()) {
                throw new IllegalArgumentException("JSON payload must contain string field 'csv'");
            }
            return csvEl.getAsString();
        }
        byte[] raw = readBoundedBytes(req, AdminLaneAndServiceFacade.MAX_CSV_BYTES);
        return new String(raw, StandardCharsets.UTF_8);
    }

    private static byte[] readBoundedBytes(HttpServletRequest req, int maxBytes) throws IOException {
        long declared = -1L;
        try {
            declared = req.getContentLengthLong();
        } catch (RuntimeException ignored) {
        }
        if (declared > maxBytes) {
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

    private static Locale resolveLocale(HttpServletRequest req) {
        String langParam = req.getParameter("lang");
        if (langParam != null && !langParam.isBlank()) {
            return ModuleI18nResolver.normalizeLocale(langParam);
        }
        String accept = req.getHeader("Accept-Language");
        if (accept != null && !accept.isBlank()) {
            return ModuleI18nResolver.normalizeLocale(accept);
        }
        return Locale.ENGLISH;
    }

    private static String normalizeSubpath(HttpServletRequest req) {
        String path = req.getPathInfo();
        if (path == null || path.isEmpty()) {
            return "/";
        }
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path;
    }

    private static boolean containsUnsafePathTokens(String sub) {
        return sub.contains("..") || sub.contains("\\") || sub.indexOf('\0') >= 0;
    }

    private static String urlDecodeSegment(String seg) {
        return URLDecoder.decode(seg, StandardCharsets.UTF_8).trim();
    }

    private static Double parseOptionalDouble(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            double v = Double.parseDouble(raw.trim());
            if (!Double.isFinite(v)) {
                throw new IllegalArgumentException("Coordinate must be finite");
            }
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid numeric parameter: " + raw);
        }
    }

    private static String getStr(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return "";
        }
        return obj.get(key).getAsString().trim();
    }

    private static void applySecurityHeaders(HttpServletResponse resp) {
        resp.setHeader("Cache-Control", "no-store, no-cache, must-revalidate");
        resp.setHeader("Pragma", "no-cache");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("Cross-Origin-Resource-Policy", "same-origin");
    }

    private static void sendJson(HttpServletResponse resp, int status, Object payload) throws IOException {
        byte[] bytes = AdminConfigJsonCodec.plainGson().toJson(payload).getBytes(StandardCharsets.UTF_8);
        applySecurityHeaders(resp);
        resp.setStatus(status);
        resp.setContentType("application/json; charset=UTF-8");
        resp.setContentLength(bytes.length);
        resp.getOutputStream().write(bytes);
    }

    private static void sendJsonError(HttpServletResponse resp, int status, String message) throws IOException {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("ok", false);
        err.put("status", status);
        err.put("error", message != null ? message : "Request failed");
        sendJson(resp, status, err);
    }
}
