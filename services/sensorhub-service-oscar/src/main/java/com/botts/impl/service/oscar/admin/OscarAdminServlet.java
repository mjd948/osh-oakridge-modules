/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.botts.impl.service.oscar.admin.siteref.SiteReferenceCollector;
import com.botts.impl.service.oscar.admin.siteref.SiteReferenceHtmlRenderer;
import com.botts.impl.service.oscar.diagnostics.SupportBundleRedactor;
import com.botts.impl.service.oscar.security.OscarServletSecurity;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.module.IModule;
import org.sensorhub.impl.security.session.OscarSettingsAuditLog;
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
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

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
    static final int SPREADSHEET_EXPORT_MAX_REQUESTS_PER_MINUTE = 20;
    private static final long SPREADSHEET_EXPORT_WINDOW_MILLIS = 60_000L;
    private static final int MAX_EXPORT_RATE_TRACKERS = 1_024;
    private static final DateTimeFormatter FILE_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);

    private final ISensorHub hub;
    private final AdminModuleService moduleService;
    private final AdminLaneAndServiceFacade facade;
    private final SiteReferenceCollector siteReferenceCollector;
    private final OscarSettingsAuditLog auditLog;
    private final Logger logger;
    private final Clock clock;
    private final Map<String, Deque<Long>> spreadsheetExportTimestamps = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Deque<Long>> eldest) {
            return size() > MAX_EXPORT_RATE_TRACKERS;
        }
    };

    public OscarAdminServlet(ISensorHub hub, Logger logger) {
        this(hub, new AdminModuleService(hub, logger), new SiteReferenceCollector(),
                OscarSettingsAuditLog.defaultLog(), logger, Clock.systemUTC());
    }

    public OscarAdminServlet(
            ISensorHub hub,
            AdminModuleService moduleService,
            SiteReferenceCollector siteReferenceCollector,
            Logger logger
    ) {
        this(hub, moduleService, siteReferenceCollector, OscarSettingsAuditLog.defaultLog(), logger, Clock.systemUTC());
    }

    OscarAdminServlet(
            ISensorHub hub,
            AdminModuleService moduleService,
            SiteReferenceCollector siteReferenceCollector,
            Logger logger,
            Clock clock
    ) {
        this(hub, moduleService, siteReferenceCollector, OscarSettingsAuditLog.defaultLog(), logger, clock);
    }

    OscarAdminServlet(
            ISensorHub hub,
            AdminModuleService moduleService,
            SiteReferenceCollector siteReferenceCollector,
            OscarSettingsAuditLog auditLog,
            Logger logger,
            Clock clock
    ) {
        this.hub = Objects.requireNonNull(hub, "hub");
        this.moduleService = Objects.requireNonNull(moduleService, "moduleService");
        this.facade = new AdminLaneAndServiceFacade(hub, moduleService, logger);
        this.siteReferenceCollector = Objects.requireNonNull(siteReferenceCollector, "siteReferenceCollector");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
        this.logger = logger;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    private boolean allowSpreadsheetExport(HttpServletRequest req) {
        String key = req.getRemoteUser() != null && !req.getRemoteUser().isBlank()
                ? "user:" + req.getRemoteUser()
                : "ip:" + (req.getRemoteAddr() != null ? req.getRemoteAddr() : "unknown");
        long now = clock.millis();
        long cutoff = now - SPREADSHEET_EXPORT_WINDOW_MILLIS;
        synchronized (spreadsheetExportTimestamps) {
            Deque<Long> window = spreadsheetExportTimestamps.computeIfAbsent(key, k -> new ArrayDeque<>());
            while (!window.isEmpty() && window.peekFirst() <= cutoff) {
                window.pollFirst();
            }
            if (window.size() >= SPREADSHEET_EXPORT_MAX_REQUESTS_PER_MINUTE) {
                return false;
            }
            window.addLast(now);
            return true;
        }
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
                if (!allowSpreadsheetExport(req)) {
                    resp.setHeader("Retry-After", "60");
                    sendJsonError(resp, 429, "Spreadsheet export rate limit exceeded; try again shortly");
                    return;
                }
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
            if ("/audit-log".equals(sub)) {
                handleAuditLogGet(req, resp);
                return;
            }

            sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown admin endpoint: " + sub);
        } catch (Exception e) {
            handleException(req, resp, e, "Admin GET request failed");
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
            if ("/audit-log".equals(sub)) {
                resp.setHeader("Allow", "GET");
                sendJsonError(resp, HttpServletResponse.SC_METHOD_NOT_ALLOWED,
                        "Admin settings audit log is strictly append-only");
                return;
            }
            if ("/modules".equals(sub)) {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                String moduleClass = getStr(body, "moduleClass");
                String name = getStr(body, "name");
                JsonObject cfg = body.has("config") && body.get("config").isJsonObject()
                        ? body.getAsJsonObject("config") : null;
                Boolean autoStart = body.has("autoStart") && body.get("autoStart").isJsonPrimitive()
                        ? body.get("autoStart").getAsBoolean() : null;
                AuditContext auditCtx = captureAuditContext(req);
                DelayedStartupAuditor delayedAuditor = new DelayedStartupAuditor(
                        auditCtx, "module", moduleClass, null);
                Map<String, Object> created = moduleService.createModule(
                        moduleClass, name, cfg, autoStart, locale, delayedAuditor);
                boolean expectStarted = Boolean.TRUE.equals(created.get("autoStart"));
                AdminLaneAndServiceFacade.StartupWarningReport warnings =
                        AdminLaneAndServiceFacade.inspectStartupWarnings(created, expectStarted);
                String baseSummary = "Created module '" + strObj(created.get("name"))
                        + "' (" + simpleClass(moduleClass) + ")";
                recordAudit(auditCtx, "module", "create", moduleClass,
                        strObj(created.get("id")), strObj(created.get("name")),
                        warnings.hasWarnings() ? "warning" : "success",
                        HttpServletResponse.SC_CREATED, List.of(),
                        formatAuditSummaryWithWarnings(baseSummary, warnings));
                finalizeDelayedAuditor(delayedAuditor, warnings);
                sendJson(resp, HttpServletResponse.SC_CREATED, created);
                return;
            }
            if (sub.startsWith("/modules/")) {
                String tail = sub.substring("/modules/".length());
                int slash = tail.lastIndexOf('/');
                if (slash > 0) {
                    String id = urlDecodeSegment(tail.substring(0, slash));
                    String action = tail.substring(slash + 1);
                    if ("init".equals(action) || "start".equals(action) || "stop".equals(action) || "restart".equals(action)) {
                        String modName = moduleService.resolveModuleNameSafe(id);
                        String cfgType = moduleService.resolveModuleConfigClassSafe(id);
                        boolean isStartupAction = !"stop".equals(action);
                        AuditContext auditCtx = captureAuditContext(req);
                        DelayedStartupAuditor delayedAuditor = isStartupAction
                                ? new DelayedStartupAuditor(auditCtx, "module", cfgType, id)
                                : null;
                        Map<String, Object> result = moduleService.runLifecycleAction(
                                id, action, locale, delayedAuditor);
                        String baseSummary = "Executed lifecycle action '" + action + "' on module '" + modName + "'";
                        if (isStartupAction) {
                            boolean expectStarted = "start".equals(action) || "restart".equals(action);
                            AdminLaneAndServiceFacade.StartupWarningReport warnings =
                                    AdminLaneAndServiceFacade.inspectStartupWarnings(result, expectStarted);
                            recordAudit(auditCtx, "module", action, cfgType, id, modName,
                                    warnings.hasWarnings() ? "warning" : "success",
                                    HttpServletResponse.SC_OK, List.of(),
                                    formatAuditSummaryWithWarnings(baseSummary, warnings));
                            finalizeDelayedAuditor(delayedAuditor, warnings);
                        } else {
                            recordAudit(auditCtx, "module", action, cfgType, id, modName,
                                    "success", HttpServletResponse.SC_OK, List.of(), baseSummary);
                        }
                        sendJson(resp, HttpServletResponse.SC_OK, result);
                        return;
                    }
                }
            }
            if ("/lanes".equals(sub)) {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                AuditContext auditCtx = captureAuditContext(req);
                DelayedStartupAuditor delayedAuditor = new DelayedStartupAuditor(
                        auditCtx, "lane", "LaneConfig", null);
                Map<String, Object> created = facade.createLane(body, locale, delayedAuditor);
                boolean expectStarted = Boolean.TRUE.equals(created.get("autoStart"));
                AdminLaneAndServiceFacade.StartupWarningReport warnings =
                        AdminLaneAndServiceFacade.inspectStartupWarnings(created, expectStarted);
                String baseSummary = "Created lane '" + strObj(created.get("name")) + "'";
                recordAudit(auditCtx, "lane", "create", "LaneConfig",
                        strObj(created.get("id")), strObj(created.get("name")),
                        warnings.hasWarnings() ? "warning" : "success",
                        HttpServletResponse.SC_CREATED, List.of(),
                        formatAuditSummaryWithWarnings(baseSummary, warnings));
                finalizeDelayedAuditor(delayedAuditor, warnings);
                sendJson(resp, HttpServletResponse.SC_CREATED, created);
                return;
            }
            if ("/mobile-detectors".equals(sub)) {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                AuditContext auditCtx = captureAuditContext(req);
                DelayedStartupAuditor delayedAuditor = new DelayedStartupAuditor(
                        auditCtx, "mobile_detector", "MobileDetectorConfig", null);
                Map<String, Object> created = facade.createMobileDetector(body, locale, delayedAuditor);
                boolean expectStarted = Boolean.TRUE.equals(created.get("autoStart"));
                AdminLaneAndServiceFacade.StartupWarningReport warnings =
                        AdminLaneAndServiceFacade.inspectStartupWarnings(created, expectStarted);
                String baseSummary = "Created mobile detector '" + strObj(created.get("name")) + "'";
                recordAudit(auditCtx, "mobile_detector", "create", "MobileDetectorConfig",
                        strObj(created.get("id")), strObj(created.get("name")),
                        warnings.hasWarnings() ? "warning" : "success",
                        HttpServletResponse.SC_CREATED, List.of(),
                        formatAuditSummaryWithWarnings(baseSummary, warnings));
                finalizeDelayedAuditor(delayedAuditor, warnings);
                sendJson(resp, HttpServletResponse.SC_CREATED, created);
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
                Map<String, Object> imported = facade.importSpreadsheetCsv(filename, csv);
                recordAudit(req, "lane", "import_csv", "LaneSpreadsheet",
                        filename != null && !filename.isBlank() ? filename : "lanes.csv",
                        filename != null && !filename.isBlank() ? filename : "lanes.csv",
                        HttpServletResponse.SC_OK, List.of(),
                        "Imported lane CSV configuration (" + strObj(imported.get("lanesCreated")) + " created, "
                                + strObj(imported.get("lanesUpdated")) + " updated)");
                sendJson(resp, HttpServletResponse.SC_OK, imported);
                return;
            }
            if ("/site-diagram/upload".equals(sub)) {
                String filename = req.getParameter("filename");
                byte[] bytes = readBoundedBytes(req, AdminLaneAndServiceFacade.MAX_SITE_DIAGRAM_BYTES);
                Double lowerLat = parseOptionalDouble(req.getParameter("lowerLat"));
                Double lowerLon = parseOptionalDouble(req.getParameter("lowerLon"));
                Double upperLat = parseOptionalDouble(req.getParameter("upperLat"));
                Double upperLon = parseOptionalDouble(req.getParameter("upperLon"));
                Map<String, Object> uploaded = facade.uploadSiteDiagram(
                        filename, bytes, lowerLat, lowerLon, upperLat, upperLon);
                recordAudit(req, "site_diagram", "upload", "SiteDiagramConfig",
                        "site-diagram", filename != null && !filename.isBlank() ? filename : "site-diagram",
                        HttpServletResponse.SC_OK, List.of(),
                        "Uploaded site diagram '" + (filename != null ? filename : "image") + "' (" + bytes.length + " bytes)");
                sendJson(resp, HttpServletResponse.SC_OK, uploaded);
                return;
            }

            sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown admin POST endpoint: " + sub);
        } catch (Exception e) {
            handleException(req, resp, e, "Admin POST request failed");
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
            if ("/audit-log".equals(sub)) {
                resp.setHeader("Allow", "GET");
                sendJsonError(resp, HttpServletResponse.SC_METHOD_NOT_ALLOWED,
                        "Admin settings audit log is strictly append-only");
                return;
            }
            if ("/service".equals(sub)) {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                JsonObject cfg = body.has("config") && body.get("config").isJsonObject()
                        ? body.getAsJsonObject("config") : body;
                boolean restart = !body.has("applyAndRestart") || body.get("applyAndRestart").getAsBoolean();
                Map<String, Object> beforeDetail = null;
                try {
                    beforeDetail = facade.getOscarServiceDetail(locale);
                } catch (Exception ignored) {
                }
                String svcId = beforeDetail != null ? strObj(beforeDetail.get("id")) : "oscar-service";
                JsonObject beforeJson = beforeDetail != null ? moduleService.snapshotModuleConfigJsonSafe(svcId) : null;
                Map<String, Object> updated = facade.updateOscarService(cfg, restart, locale);
                JsonObject afterJson = moduleService.snapshotModuleConfigJsonSafe(strObj(updated.get("id")));
                List<OscarSettingsAuditLog.FieldChange> diffs = OscarSettingsAuditLog.computeJsonDiff(beforeJson, afterJson);
                recordAudit(req, "service", "update", "OSCARServiceConfig",
                        strObj(updated.get("id")), strObj(updated.get("name")),
                        HttpServletResponse.SC_OK, diffs,
                        "Updated OSCAR Service settings (" + diffs.size() + " field(s) changed, restart=" + restart + ")");
                sendJson(resp, HttpServletResponse.SC_OK, updated);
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
                    JsonObject beforeJson = moduleService.snapshotModuleConfigJsonSafe(id);
                    String cfgType = moduleService.resolveModuleConfigClassSafe(id);
                    AuditContext auditCtx = captureAuditContext(req);
                    DelayedStartupAuditor delayedAuditor = restart
                            ? new DelayedStartupAuditor(auditCtx, "module", cfgType, id)
                            : null;
                    Map<String, Object> updated = moduleService.updateModuleConfig(
                            id, cfg, restart, locale, delayedAuditor);
                    JsonObject afterJson = moduleService.snapshotModuleConfigJsonSafe(id);
                    List<OscarSettingsAuditLog.FieldChange> diffs = OscarSettingsAuditLog.computeJsonDiff(beforeJson, afterJson);
                    String modName = strObj(updated.get("name"));
                    String baseSummary = "Updated module '" + modName + "' configuration ("
                            + diffs.size() + " field(s) changed, restart=" + restart + ")";
                    if (restart) {
                        boolean expectStarted = Boolean.TRUE.equals(updated.get("autoStart"));
                        AdminLaneAndServiceFacade.StartupWarningReport warnings =
                                AdminLaneAndServiceFacade.inspectStartupWarnings(updated, expectStarted);
                        recordAudit(auditCtx, "module", "update_config", cfgType, id, modName,
                                warnings.hasWarnings() ? "warning" : "success",
                                HttpServletResponse.SC_OK, diffs,
                                formatAuditSummaryWithWarnings(baseSummary, warnings));
                        finalizeDelayedAuditor(delayedAuditor, warnings);
                    } else {
                        recordAudit(auditCtx, "module", "update_config", cfgType, id, modName,
                                "success", HttpServletResponse.SC_OK, diffs, baseSummary);
                    }
                    sendJson(resp, HttpServletResponse.SC_OK, updated);
                    return;
                }
            }
            if (sub.startsWith("/lanes/")) {
                String id = urlDecodeSegment(sub.substring("/lanes/".length()));
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                boolean applyAndRestart = !body.has("applyAndRestart") || body.get("applyAndRestart").getAsBoolean();
                JsonObject beforeJson = moduleService.snapshotModuleConfigJsonSafe(id);
                AuditContext auditCtx = captureAuditContext(req);
                DelayedStartupAuditor delayedAuditor = applyAndRestart
                        ? new DelayedStartupAuditor(auditCtx, "lane", "LaneConfig", id)
                        : null;
                Map<String, Object> updated = facade.updateLane(id, body, locale, delayedAuditor);
                JsonObject afterJson = moduleService.snapshotModuleConfigJsonSafe(id);
                List<OscarSettingsAuditLog.FieldChange> diffs = OscarSettingsAuditLog.computeJsonDiff(beforeJson, afterJson);
                String laneName = strObj(updated.get("name"));
                String baseSummary = "Updated lane '" + laneName + "' (" + diffs.size() + " field(s) changed)";
                if (applyAndRestart) {
                    boolean expectStarted = Boolean.TRUE.equals(updated.get("autoStart"));
                    AdminLaneAndServiceFacade.StartupWarningReport warnings =
                            AdminLaneAndServiceFacade.inspectStartupWarnings(updated, expectStarted);
                    recordAudit(auditCtx, "lane", "update", "LaneConfig", id, laneName,
                            warnings.hasWarnings() ? "warning" : "success",
                            HttpServletResponse.SC_OK, diffs,
                            formatAuditSummaryWithWarnings(baseSummary, warnings));
                    finalizeDelayedAuditor(delayedAuditor, warnings);
                } else {
                    recordAudit(auditCtx, "lane", "update", "LaneConfig", id, laneName,
                            "success", HttpServletResponse.SC_OK, diffs, baseSummary);
                }
                sendJson(resp, HttpServletResponse.SC_OK, updated);
                return;
            }
            if (sub.startsWith("/mobile-detectors/")) {
                String id = urlDecodeSegment(sub.substring("/mobile-detectors/".length()));
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                boolean applyAndRestart = !body.has("applyAndRestart") || body.get("applyAndRestart").getAsBoolean();
                JsonObject beforeJson = moduleService.snapshotModuleConfigJsonSafe(id);
                AuditContext auditCtx = captureAuditContext(req);
                DelayedStartupAuditor delayedAuditor = applyAndRestart
                        ? new DelayedStartupAuditor(auditCtx, "mobile_detector", "MobileDetectorConfig", id)
                        : null;
                Map<String, Object> updated = facade.updateMobileDetector(id, body, locale, delayedAuditor);
                JsonObject afterJson = moduleService.snapshotModuleConfigJsonSafe(id);
                List<OscarSettingsAuditLog.FieldChange> diffs = OscarSettingsAuditLog.computeJsonDiff(beforeJson, afterJson);
                String detName = strObj(updated.get("name"));
                String baseSummary = "Updated mobile detector '" + detName + "' (" + diffs.size() + " field(s) changed)";
                if (applyAndRestart) {
                    boolean expectStarted = Boolean.TRUE.equals(updated.get("autoStart"));
                    AdminLaneAndServiceFacade.StartupWarningReport warnings =
                            AdminLaneAndServiceFacade.inspectStartupWarnings(updated, expectStarted);
                    recordAudit(auditCtx, "mobile_detector", "update", "MobileDetectorConfig", id, detName,
                            warnings.hasWarnings() ? "warning" : "success",
                            HttpServletResponse.SC_OK, diffs,
                            formatAuditSummaryWithWarnings(baseSummary, warnings));
                    finalizeDelayedAuditor(delayedAuditor, warnings);
                } else {
                    recordAudit(auditCtx, "mobile_detector", "update", "MobileDetectorConfig", id, detName,
                            "success", HttpServletResponse.SC_OK, diffs, baseSummary);
                }
                sendJson(resp, HttpServletResponse.SC_OK, updated);
                return;
            }
            if ("/site-diagram/bounds".equals(sub)) {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req, MAX_ADMIN_JSON_BYTES);
                Map<String, Object> updated = facade.updateSiteDiagramBounds(body);
                recordAudit(req, "site_diagram", "update_bounds", "SiteDiagramConfig",
                        "site-diagram", "Site Diagram", HttpServletResponse.SC_OK,
                        OscarSettingsAuditLog.computeJsonDiff(new JsonObject(), body),
                        "Updated site diagram geographic bounds");
                sendJson(resp, HttpServletResponse.SC_OK, updated);
                return;
            }

            sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown admin PUT endpoint: " + sub);
        } catch (Exception e) {
            handleException(req, resp, e, "Admin PUT request failed");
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
            if ("/audit-log".equals(sub)) {
                resp.setHeader("Allow", "GET");
                sendJsonError(resp, HttpServletResponse.SC_METHOD_NOT_ALLOWED,
                        "Admin settings audit log is strictly append-only");
                return;
            }
            if (sub.startsWith("/modules/") && !sub.substring("/modules/".length()).contains("/")) {
                String id = urlDecodeSegment(sub.substring("/modules/".length()));
                String modName = moduleService.resolveModuleNameSafe(id);
                String cfgType = moduleService.resolveModuleConfigClassSafe(id);
                Map<String, Object> deleted = moduleService.deleteModule(id);
                recordAudit(req, "module", "delete", cfgType, id, modName,
                        HttpServletResponse.SC_OK, List.of(),
                        "Deleted module '" + modName + "' (" + id + ")");
                sendJson(resp, HttpServletResponse.SC_OK, deleted);
                return;
            }
            if (sub.startsWith("/lanes/") && !sub.substring("/lanes/".length()).contains("/")) {
                String id = urlDecodeSegment(sub.substring("/lanes/".length()));
                String laneName = moduleService.resolveModuleNameSafe(id);
                Map<String, Object> deleted = facade.deleteLane(id);
                recordAudit(req, "lane", "delete", "LaneConfig", id, laneName,
                        HttpServletResponse.SC_OK, List.of(),
                        "Deleted lane '" + laneName + "' (" + id + ")");
                sendJson(resp, HttpServletResponse.SC_OK, deleted);
                return;
            }
            if (sub.startsWith("/mobile-detectors/") && !sub.substring("/mobile-detectors/".length()).contains("/")) {
                String id = urlDecodeSegment(sub.substring("/mobile-detectors/".length()));
                String detName = moduleService.resolveModuleNameSafe(id);
                Map<String, Object> deleted = facade.deleteMobileDetector(id);
                recordAudit(req, "mobile_detector", "delete", "MobileDetectorConfig", id, detName,
                        HttpServletResponse.SC_OK, List.of(),
                        "Deleted mobile detector '" + detName + "' (" + id + ")");
                sendJson(resp, HttpServletResponse.SC_OK, deleted);
                return;
            }

            sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown admin DELETE endpoint: " + sub);
        } catch (Exception e) {
            handleException(req, resp, e, "Admin DELETE request failed");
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
    // Admin Settings Audit Log Handler (Strictly Append-Only / Read-Only)
    // -------------------------------------------------------------------------

    private void handleAuditLogGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        int limit = parseIntParam(req.getParameter("limit"), OscarSettingsAuditLog.DEFAULT_QUERY_LIMIT,
                1, OscarSettingsAuditLog.MAX_QUERY_LIMIT);
        int offset = parseIntParam(req.getParameter("offset"), 0, 0, 100_000);
        String category = req.getParameter("category");
        String actor = req.getParameter("actor");
        String action = req.getParameter("action");
        String q = req.getParameter("q");
        String format = req.getParameter("format");
        String normFormat = (format == null || format.isBlank()) ? "json" : format.trim().toLowerCase(Locale.ROOT);
        if (!"json".equals(normFormat) && !"csv".equals(normFormat)) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST,
                    "Unsupported audit-log format (expected 'json' or 'csv')");
            return;
        }
        boolean download = "true".equalsIgnoreCase(req.getParameter("download"));
        OscarSettingsAuditLog.QueryResult result = auditLog.query(limit, offset, category, actor, action, q);
        String ts = FILE_TS.format(clock.instant());

        if ("csv".equals(normFormat)) {
            byte[] csvBytes = OscarSettingsAuditLog.formatCsv(result.entries()).getBytes(StandardCharsets.UTF_8);
            applySecurityHeaders(resp);
            resp.setStatus(HttpServletResponse.SC_OK);
            resp.setContentType("text/csv; charset=UTF-8");
            if (download) {
                resp.setHeader("Content-Disposition",
                        "attachment; filename=\"oscar-settings-audit-" + ts + ".csv\"");
            }
            resp.setContentLength(csvBytes.length);
            resp.getOutputStream().write(csvBytes);
            return;
        }

        byte[] jsonBytes = AdminConfigJsonCodec.plainGson().toJson(result.toMap()).getBytes(StandardCharsets.UTF_8);
        applySecurityHeaders(resp);
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.setContentType("application/json; charset=UTF-8");
        if (download) {
            resp.setHeader("Content-Disposition",
                    "attachment; filename=\"oscar-settings-audit-" + ts + ".json\"");
        }
        resp.setContentLength(jsonBytes.length);
        resp.getOutputStream().write(jsonBytes);
    }

    private record AuditContext(String actor, String authMode, String clientIp) {
    }

    private record FailureAuditTarget(String category, String action, String targetType, String targetId, String targetName) {
    }

    private AuditContext captureAuditContext(HttpServletRequest req) {
        String actor = OscarServletSecurity.resolveUsername(req);
        String authMode = req.getHeader("X-Oscar-Tunnel-Secret") != null ? "trusted-tunnel" : "session";
        String clientIp = firstHeaderValue(req.getHeader("X-Forwarded-For"));
        if (clientIp == null || clientIp.isBlank()) {
            clientIp = req.getRemoteAddr();
        }
        return new AuditContext(actor, authMode, clientIp);
    }

    private static String defaultOutcomeForStatus(int httpStatus) {
        return httpStatus == 401 || httpStatus == 403 ? "denied"
                : (httpStatus >= 200 && httpStatus < 400 ? "success" : "error");
    }

    private void recordAudit(
            HttpServletRequest req,
            String category,
            String action,
            String targetType,
            String targetId,
            String targetName,
            int httpStatus,
            List<OscarSettingsAuditLog.FieldChange> changes,
            String summary
    ) {
        recordAudit(req, category, action, targetType, targetId, targetName,
                defaultOutcomeForStatus(httpStatus), httpStatus, changes, summary);
    }

    private void recordAudit(
            HttpServletRequest req,
            String category,
            String action,
            String targetType,
            String targetId,
            String targetName,
            String outcome,
            int httpStatus,
            List<OscarSettingsAuditLog.FieldChange> changes,
            String summary
    ) {
        recordAudit(captureAuditContext(req), category, action, targetType, targetId, targetName,
                outcome, httpStatus, changes, summary);
    }

    private void recordAudit(
            AuditContext ctx,
            String category,
            String action,
            String targetType,
            String targetId,
            String targetName,
            String outcome,
            int httpStatus,
            List<OscarSettingsAuditLog.FieldChange> changes,
            String summary
    ) {
        String resolvedOutcome = (outcome == null || outcome.isBlank())
                ? defaultOutcomeForStatus(httpStatus)
                : outcome;
        String safeSummary = SupportBundleRedactor.redactText(summary, null);
        auditLog.record(ctx.actor(), ctx.authMode(), ctx.clientIp(), category, action, targetType, targetId, targetName,
                resolvedOutcome, httpStatus, changes, safeSummary);
    }

    private static String formatAuditSummaryWithWarnings(
            String baseSummary,
            AdminLaneAndServiceFacade.StartupWarningReport warnings
    ) {
        if (warnings == null || !warnings.hasWarnings()) {
            return baseSummary;
        }
        if (warnings.stillInitializing() && !warnings.hasFailures()) {
            return baseSummary + " (saved; device connection still initializing)";
        }
        String joined = SupportBundleRedactor.redactText(String.join("; ", warnings.failureReasons()), null);
        if (warnings.stillInitializing()) {
            return baseSummary + " (saved; device connection still initializing; " + joined + ")";
        }
        return baseSummary + " (warning: " + joined + ")";
    }

    private static void finalizeDelayedAuditor(
            DelayedStartupAuditor delayedAuditor,
            AdminLaneAndServiceFacade.StartupWarningReport warnings
    ) {
        if (delayedAuditor == null) {
            return;
        }
        if (warnings != null && warnings.stillInitializing()) {
            delayedAuditor.arm();
        } else {
            delayedAuditor.disarm();
        }
    }

    private final class DelayedStartupAuditor implements Consumer<IModule<?>> {
        private final AuditContext ctx;
        private final String category;
        private final String targetType;
        private final String fallbackTargetId;
        private final AtomicReference<IModule<?>> settledModule = new AtomicReference<>();
        private final AtomicBoolean armed = new AtomicBoolean(false);
        private final AtomicBoolean disarmed = new AtomicBoolean(false);
        private final AtomicBoolean emitted = new AtomicBoolean(false);

        DelayedStartupAuditor(AuditContext ctx, String category, String targetType, String fallbackTargetId) {
            this.ctx = ctx;
            this.category = category;
            this.targetType = targetType;
            this.fallbackTargetId = fallbackTargetId;
        }

        @Override
        public void accept(IModule<?> module) {
            settledModule.set(module);
            if (armed.get() && !disarmed.get()) {
                emitIfFailed(module);
            }
        }

        void arm() {
            if (disarmed.get()) {
                return;
            }
            armed.set(true);
            IModule<?> alreadySettled = settledModule.get();
            if (alreadySettled != null) {
                emitIfFailed(alreadySettled);
            }
        }

        void disarm() {
            disarmed.set(true);
        }

        private void emitIfFailed(IModule<?> module) {
            if (module == null || !emitted.compareAndSet(false, true)) {
                return;
            }
            List<String> failures = AdminLaneAndServiceFacade.collectLiveModuleFailureReasons(module);
            if (failures.isEmpty()) {
                return;
            }
            String targetId = module.getLocalID() != null && !module.getLocalID().isBlank()
                    ? module.getLocalID()
                    : (fallbackTargetId != null ? fallbackTargetId : "");
            String targetName = module.getName() != null && !module.getName().isBlank()
                    ? module.getName()
                    : targetId;
            String joined = String.join("; ", failures);
            String summary = "Background startup failed for '" + targetName + "': " + joined;
            recordAudit(ctx, category, "startup_failed", targetType, targetId, targetName,
                    "error", 0, List.of(), summary);
        }
    }

    private static int parseIntParam(String raw, int fallback, int min, int max) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String strObj(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static String simpleClass(String fqcn) {
        if (fqcn == null || fqcn.isBlank()) {
            return "";
        }
        int dot = fqcn.lastIndexOf('.');
        return dot >= 0 ? fqcn.substring(dot + 1) : fqcn;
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
        String secFetch = req.getHeader("Sec-Fetch-Site");
        boolean hasSameOriginProof = false;
        if (secFetch != null && !secFetch.isBlank()) {
            String trimmedSfs = secFetch.trim();
            if (!"same-origin".equalsIgnoreCase(trimmedSfs) && !"none".equalsIgnoreCase(trimmedSfs)) {
                sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN,
                        "CSRF validation failed: cross-site requests are not permitted");
                return false;
            }
            if ("same-origin".equalsIgnoreCase(trimmedSfs)) {
                hasSameOriginProof = true;
            }
        }

        String origin = req.getHeader("Origin");
        if (origin != null) {
            String trimmedOrigin = origin.trim();
            if (trimmedOrigin.isEmpty() || "null".equalsIgnoreCase(trimmedOrigin)
                    || !isStrictSameOrigin(req, trimmedOrigin)) {
                sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN,
                        "CSRF validation failed: Origin mismatch");
                return false;
            }
            hasSameOriginProof = true;
        }

        String xrw = req.getHeader("X-Requested-With");
        if (xrw != null && !xrw.isBlank()) {
            hasSameOriginProof = true;
        }

        if (hasSameOriginProof) {
            return true;
        }

        sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN,
                "CSRF validation failed: missing X-Requested-With header or same-origin Origin");
        return false;
    }

    private static boolean isStrictSameOrigin(HttpServletRequest req, String originHeader) {
        String normalizedOrigin = normalizeOrigin(originHeader);
        if (normalizedOrigin == null) {
            return false;
        }
        String expectedOrigin = buildExpectedOrigin(req);
        return expectedOrigin != null && expectedOrigin.equals(normalizedOrigin);
    }

    private static String buildExpectedOrigin(HttpServletRequest req) {
        String proto = firstHeaderValue(req.getHeader("X-Forwarded-Proto"));
        if (proto == null || proto.isBlank()) {
            proto = req.getScheme();
        }
        if (proto == null || proto.isBlank()) {
            proto = req.isSecure() ? "https" : "http";
        }
        proto = proto.toLowerCase(Locale.ROOT);
        if (!"http".equals(proto) && !"https".equals(proto)) {
            return null;
        }

        String hostHeader = firstHeaderValue(req.getHeader("X-Forwarded-Host"));
        if (hostHeader == null || hostHeader.isBlank()) {
            hostHeader = firstHeaderValue(req.getHeader("Host"));
        }
        if (hostHeader != null && !hostHeader.isBlank()) {
            return normalizeOrigin(proto + "://" + hostHeader);
        }

        String serverName = req.getServerName();
        if (serverName == null || serverName.isBlank()) {
            return null;
        }
        int port = req.getServerPort();
        String hostPart = serverName.contains(":") && !serverName.startsWith("[")
                ? "[" + serverName + "]" : serverName;
        String candidate = port > 0 ? proto + "://" + hostPart + ":" + port : proto + "://" + hostPart;
        return normalizeOrigin(candidate);
    }

    private static String normalizeOrigin(String rawOrigin) {
        if (rawOrigin == null || rawOrigin.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(rawOrigin.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || host.isBlank()) {
                return null;
            }
            if (uri.getUserInfo() != null) {
                return null;
            }
            if ((uri.getRawPath() != null && !uri.getRawPath().isEmpty())
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                return null;
            }
            String normScheme = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(normScheme) && !"https".equals(normScheme)) {
                return null;
            }
            int port = uri.getPort();
            boolean defaultPort = port < 0
                    || ("https".equals(normScheme) && port == 443)
                    || ("http".equals(normScheme) && port == 80);
            String normHost = host.toLowerCase(Locale.ROOT);
            String hostPart = normHost.contains(":") && !normHost.startsWith("[")
                    ? "[" + normHost + "]" : normHost;
            return normScheme + "://" + hostPart + (defaultPort ? "" : ":" + port);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String firstHeaderValue(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        int comma = raw.indexOf(',');
        return (comma >= 0 ? raw.substring(0, comma) : raw).trim();
    }

    private static boolean isResponseCommitted(HttpServletResponse resp) {
        if (resp == null) {
            return false;
        }
        try {
            return resp.isCommitted();
        } catch (NullPointerException ignored) {
            return false;
        }
    }

    private void handleException(
            HttpServletRequest req,
            HttpServletResponse resp,
            Exception e,
            String fallbackMsg
    ) throws IOException {
        if (e instanceof IOException && isResponseCommitted(resp)) {
            // Client navigated away / aborted connection mid-response; nothing to write
            return;
        }
        final int status;
        final String message;
        if (e instanceof OscarServletSecurity.PayloadTooLargeException ptle) {
            status = OscarServletSecurity.SC_PAYLOAD_TOO_LARGE;
            message = ptle.getMessage();
        } else if (e instanceof AdminModuleService.ForbiddenModuleOperationException || e instanceof SecurityException) {
            status = HttpServletResponse.SC_FORBIDDEN;
            message = e.getMessage();
        } else if (e instanceof AdminModuleService.ModuleNotFoundException) {
            status = HttpServletResponse.SC_NOT_FOUND;
            message = e.getMessage();
        } else if (e instanceof IllegalArgumentException) {
            status = HttpServletResponse.SC_BAD_REQUEST;
            message = e.getMessage();
        } else if (e instanceof IllegalStateException) {
            status = HttpServletResponse.SC_CONFLICT;
            message = e.getMessage();
        } else {
            if (logger != null) {
                logger.warn("{}: {}", fallbackMsg, e.toString());
            }
            status = HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
            message = e.getMessage() != null && !e.getMessage().isBlank() ? e.getMessage() : fallbackMsg;
        }

        if (req != null && isMutatingMethod(req.getMethod())) {
            String auditMsg = AdminModuleService.safeErrorMessage(e);
            if (auditMsg == null || auditMsg.isBlank()) {
                auditMsg = SupportBundleRedactor.redactText(
                        message != null && !message.isBlank() ? message : fallbackMsg, null);
            }
            FailureAuditTarget target = resolveFailureAuditTarget(req);
            String outcome = (status == HttpServletResponse.SC_UNAUTHORIZED || status == HttpServletResponse.SC_FORBIDDEN)
                    ? "denied" : "error";
            recordAudit(req, target.category(), target.action(), target.targetType(),
                    target.targetId(), target.targetName(), outcome, status, List.of(),
                    fallbackMsg + ": " + auditMsg);
        }

        if (!isResponseCommitted(resp)) {
            sendJsonError(resp, status, SupportBundleRedactor.redactText(
                    message != null && !message.isBlank() ? message : fallbackMsg, null));
        }
    }

    private static boolean isMutatingMethod(String method) {
        return "POST".equalsIgnoreCase(method)
                || "PUT".equalsIgnoreCase(method)
                || "DELETE".equalsIgnoreCase(method);
    }

    private FailureAuditTarget resolveFailureAuditTarget(HttpServletRequest req) {
        String method = req.getMethod() != null ? req.getMethod().toUpperCase(Locale.ROOT) : "POST";
        String sub = normalizeSubpath(req);
        if ("/lanes".equals(sub)) {
            return new FailureAuditTarget("lane", "create", "LaneConfig", "", "");
        }
        if (sub.startsWith("/lanes/")) {
            String id = urlDecodeSegment(sub.substring("/lanes/".length()));
            String action = "DELETE".equals(method) ? "delete" : "update";
            return new FailureAuditTarget("lane", action, "LaneConfig", id, moduleService.resolveModuleNameSafe(id));
        }
        if ("/mobile-detectors".equals(sub)) {
            return new FailureAuditTarget("mobile_detector", "create", "MobileDetectorConfig", "", "");
        }
        if (sub.startsWith("/mobile-detectors/")) {
            String id = urlDecodeSegment(sub.substring("/mobile-detectors/".length()));
            String action = "DELETE".equals(method) ? "delete" : "update";
            return new FailureAuditTarget("mobile_detector", action, "MobileDetectorConfig", id,
                    moduleService.resolveModuleNameSafe(id));
        }
        if ("/modules".equals(sub)) {
            return new FailureAuditTarget("module", "create", "ModuleConfig", "", "");
        }
        if (sub.startsWith("/modules/")) {
            String tail = sub.substring("/modules/".length());
            if (tail.endsWith("/config")) {
                String id = urlDecodeSegment(tail.substring(0, tail.length() - "/config".length()));
                return new FailureAuditTarget("module", "update_config",
                        moduleService.resolveModuleConfigClassSafe(id), id, moduleService.resolveModuleNameSafe(id));
            }
            int slash = tail.lastIndexOf('/');
            if (slash > 0) {
                String id = urlDecodeSegment(tail.substring(0, slash));
                String action = tail.substring(slash + 1);
                return new FailureAuditTarget("module", action,
                        moduleService.resolveModuleConfigClassSafe(id), id, moduleService.resolveModuleNameSafe(id));
            }
            String id = urlDecodeSegment(tail);
            String action = "DELETE".equals(method) ? "delete" : "update";
            return new FailureAuditTarget("module", action,
                    moduleService.resolveModuleConfigClassSafe(id), id, moduleService.resolveModuleNameSafe(id));
        }
        if ("/service".equals(sub)) {
            return new FailureAuditTarget("service", "update", "OSCARServiceConfig", "oscar-service", "OSCAR Service");
        }
        if ("/spreadsheet/import".equals(sub)) {
            return new FailureAuditTarget("lane", "import_csv", "LaneSpreadsheet", "lanes.csv", "lanes.csv");
        }
        if ("/spreadsheet/preview".equals(sub)) {
            return new FailureAuditTarget("lane", "preview_csv", "LaneSpreadsheet", "lanes.csv", "lanes.csv");
        }
        if ("/site-diagram/upload".equals(sub)) {
            return new FailureAuditTarget("site_diagram", "upload", "SiteDiagramConfig", "site-diagram", "Site Diagram");
        }
        if ("/site-diagram/bounds".equals(sub)) {
            return new FailureAuditTarget("site_diagram", "update_bounds", "SiteDiagramConfig", "site-diagram", "Site Diagram");
        }
        return new FailureAuditTarget("admin", method.toLowerCase(Locale.ROOT), "AdminEndpoint", sub, sub);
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
