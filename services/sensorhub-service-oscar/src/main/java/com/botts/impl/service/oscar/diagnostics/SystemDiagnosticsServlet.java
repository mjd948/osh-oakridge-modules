/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2026 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar.diagnostics;

import com.botts.impl.service.oscar.diagnostics.health.FleetBenchmarkAggregator;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.ExportPreview;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.ExportRequest;
import com.botts.impl.service.oscar.diagnostics.health.HostHealthStatusInspector;
import com.botts.impl.service.oscar.diagnostics.health.MaintenanceHandoffService;
import com.botts.impl.service.oscar.diagnostics.health.MaintenanceHandoffService.HandoffPackageResult;
import com.botts.impl.service.oscar.diagnostics.health.MaintenanceHandoffService.PublicKeyInfo;
import com.botts.impl.service.oscar.diagnostics.health.OperationalAnalyticsEngine;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentManager;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.OperatorBackfillStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager.AcknowledgeResult;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager.BatchAcknowledgeResult;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AckAction;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AnnotationScopeType;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillAction;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceAnnotation;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceCategory;
import com.botts.impl.service.oscar.security.OscarServletSecurity;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import org.sensorhub.api.ISensorHub;
import org.slf4j.Logger;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Authenticated diagnostics servlet mounted at {@code /sensorhub/oscar/diagnostics/*}.
 *
 * <ul>
 *   <li>{@code GET /tls-status}: public X.509 expiry status and trust certificate metadata.</li>
 *   <li>{@code GET /tls-certificate}: downloads the public X.509 PEM trust certificate.</li>
 *   <li>{@code GET /ups-status}: read-only host UPS telemetry snapshot.</li>
 *   <li>{@code GET /host-health}: read-only host hardware and SCADA telemetry snapshot.</li>
 *   <li>{@code GET /subsystems}: holistic predictive subsystem health console payload.</li>
 *   <li>{@code GET /national-summary}: lightweight site health rollup (allows federation read accounts).</li>
 *   <li>{@code GET /lanes/{laneUid}/trends}: per-lane peer envelope, diurnal matrix, and fault ticks.</li>
 *   <li>{@code GET /mobile/{deviceUid}/trends}: per-mobile battery, stabilization, K-40/FWHM, and RTC series.</li>
 *   <li>{@code GET /host/trends}: host SMART wear, thermal, UPS power quality, disk forecast, and engine vitals.</li>
 *   <li>{@code GET /advisors}: registered Layer 2 {@code EquipmentDiagnosticAdvisor} plugins.</li>
 *   <li>{@code POST /subsystems/{indicatorId}/acknowledge}: smart re-arming snooze/defer/dismiss/resolve/reopen ({@code operator}/{@code admin}).</li>
 *   <li>{@code POST /subsystems/acknowledge-batch}: atomic bulk multi-select triage (up to 100 indicators) with per-target grouped service annotations ({@code operator}/{@code admin}).</li>
 *   <li>{@code POST /service-annotations}: log maintenance/calibration annotation ({@code operator}/{@code admin}).</li>
 *   <li>{@code POST /fleet-export/preview}, {@code POST /fleet-export/download}: allowlist-only voluntary
 *       privacy-preserving fleet reliability export with automated PII/IP redaction gate ({@code admin}).</li>
 *   <li>{@code POST /backfill}: controls the bounded newest-first historical rollup backfill worker
 *       ({@code start}, {@code pause}, {@code resume}, {@code rebuild}; {@code admin}).</li>
 *   <li>{@code GET /handoff/public-key}: returns site Ed25519 Maintenance Handoff public key (JSON or PEM).</li>
 *   <li>{@code GET /handoff/package}: exports Ed25519-signed Maintenance Handoff package ({@code json}, {@code csv}, or multi-frame {@code qr}).</li>
 *   <li>{@code POST /handoff/import-receipt}: idempotently imports Closed-Loop Service Receipts ({@code org.oscar.service-receipt} v1 JSON or {@code OSCAR-SR:1:} QR; {@code operator}/{@code admin}).</li>
 * </ul>
 */
public final class SystemDiagnosticsServlet extends HttpServlet {

    public static final String ENDPOINT_WILDCARD = "/oscar/diagnostics/*";
    public static final String PUBLIC_SERVLET_PREFIX = "/sensorhub/oscar/diagnostics";

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private static final DateTimeFormatter FILE_TS_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);

    private final ISensorHub hub;
    private final GatewayTlsCertInspector tlsInspector;
    private final UpsStatusInspector upsInspector;
    private final HostHealthStatusInspector hostHealthInspector;
    private final SubsystemHealthManager healthManager;
    private final OperatorAssessmentManager operatorAssessmentManager;
    private final AdjudicationEventRevisionLog adjudicationEventRevisionLog;
    private final Logger logger;

    public SystemDiagnosticsServlet(Logger logger) {
        this(null, new GatewayTlsCertInspector(), new UpsStatusInspector(), null, null, logger);
    }

    public SystemDiagnosticsServlet(ISensorHub hub, Logger logger) {
        this(hub, new GatewayTlsCertInspector(), new UpsStatusInspector(), null, null, logger);
    }

    public SystemDiagnosticsServlet(ISensorHub hub, SubsystemHealthManager healthManager, Logger logger) {
        this(hub, new GatewayTlsCertInspector(), new UpsStatusInspector(), new HostHealthStatusInspector(),
                healthManager, healthManager != null ? healthManager.getOperatorAssessmentManager() : null,
                null, logger);
    }

    public SystemDiagnosticsServlet(
            ISensorHub hub,
            SubsystemHealthManager healthManager,
            AdjudicationEventRevisionLog adjudicationEventRevisionLog,
            Logger logger) {
        this(hub, new GatewayTlsCertInspector(), new UpsStatusInspector(), new HostHealthStatusInspector(),
                healthManager, healthManager != null ? healthManager.getOperatorAssessmentManager() : null,
                adjudicationEventRevisionLog, logger);
    }

    public SystemDiagnosticsServlet(GatewayTlsCertInspector tlsInspector, Logger logger) {
        this(null, tlsInspector, new UpsStatusInspector(), null, null, logger);
    }

    public SystemDiagnosticsServlet(ISensorHub hub, GatewayTlsCertInspector tlsInspector, Logger logger) {
        this(hub, tlsInspector, new UpsStatusInspector(), null, null, logger);
    }

    public SystemDiagnosticsServlet(
            GatewayTlsCertInspector tlsInspector,
            UpsStatusInspector upsInspector,
            Logger logger) {
        this(null, tlsInspector, upsInspector, null, null, logger);
    }

    public SystemDiagnosticsServlet(
            ISensorHub hub,
            GatewayTlsCertInspector tlsInspector,
            UpsStatusInspector upsInspector,
            Logger logger) {
        this(hub, tlsInspector, upsInspector, null, null, logger);
    }

    public SystemDiagnosticsServlet(
            ISensorHub hub,
            GatewayTlsCertInspector tlsInspector,
            UpsStatusInspector upsInspector,
            SubsystemHealthManager healthManager,
            Logger logger) {
        this(hub, tlsInspector, upsInspector, healthManager,
                healthManager != null ? healthManager.getOperatorAssessmentManager() : null, logger);
    }

    public SystemDiagnosticsServlet(
            ISensorHub hub,
            GatewayTlsCertInspector tlsInspector,
            UpsStatusInspector upsInspector,
            SubsystemHealthManager healthManager,
            OperatorAssessmentManager operatorAssessmentManager,
            Logger logger) {
        this(hub, tlsInspector, upsInspector, new HostHealthStatusInspector(), healthManager,
                operatorAssessmentManager, logger);
    }

    public SystemDiagnosticsServlet(
            ISensorHub hub,
            GatewayTlsCertInspector tlsInspector,
            UpsStatusInspector upsInspector,
            HostHealthStatusInspector hostHealthInspector,
            SubsystemHealthManager healthManager,
            OperatorAssessmentManager operatorAssessmentManager,
            Logger logger) {
        this(hub, tlsInspector, upsInspector, hostHealthInspector, healthManager,
                operatorAssessmentManager, null, logger);
    }

    public SystemDiagnosticsServlet(
            ISensorHub hub,
            GatewayTlsCertInspector tlsInspector,
            UpsStatusInspector upsInspector,
            HostHealthStatusInspector hostHealthInspector,
            SubsystemHealthManager healthManager,
            OperatorAssessmentManager operatorAssessmentManager,
            AdjudicationEventRevisionLog adjudicationEventRevisionLog,
            Logger logger) {
        this.hub = hub;
        this.tlsInspector = Objects.requireNonNull(tlsInspector, "tlsInspector");
        this.upsInspector = Objects.requireNonNull(upsInspector, "upsInspector");
        this.hostHealthInspector = Objects.requireNonNull(hostHealthInspector, "hostHealthInspector");
        this.healthManager = healthManager;
        this.operatorAssessmentManager = operatorAssessmentManager != null
                ? operatorAssessmentManager
                : (healthManager != null ? healthManager.getOperatorAssessmentManager() : null);
        this.adjudicationEventRevisionLog = adjudicationEventRevisionLog;
        this.logger = logger;
    }

    public void setSandboxUpsOverrideSupplier(Supplier<UpsStatusInspector.UpsStatus> supplier) {
        this.upsInspector.setSandboxOverrideSupplier(supplier);
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String user = OscarServletSecurity.resolveUsername(req);
        if (user == null || user.isBlank()) {
            sendJsonError(resp, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required");
            return;
        }
        String sub = normalizeSubpath(req);

        // /active-lanes allows interactive OSCAR users AND svc-fed-* federation accounts so
        // /map and active operational panels hide retired/deleted lanes while historical Event Log
        // and Reports retain full historical records.
        if ("/active-lanes".equals(sub)) {
            if (!OscarServletSecurity.hasAnyRole(hub, req, user, OscarServletSecurity.ROLES_ANY_OSCAR_USER)) {
                sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Valid OSCAR user or federation role required");
                return;
            }
            sendJson(resp, HttpServletResponse.SC_OK, buildActiveLanesPayload());
            return;
        }

        // /adjudication-events exposes the bounded in-memory monotonic adjudication revision log
        // so multi-operator dashboards, wallboards, and the Global Active Alarm Banner stay in sync
        // across workstations and automated EML releases with zero database queries.
        if ("/adjudication-events".equals(sub)) {
            if (!OscarServletSecurity.hasAnyRole(hub, req, user, OscarServletSecurity.ROLES_ANY_OSCAR_USER)) {
                sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Valid OSCAR user or federation role required");
                return;
            }
            long since = parseLongParam(req.getParameter("since"), -1L);
            AdjudicationEventRevisionLog.Snapshot snapshot = adjudicationEventRevisionLog != null
                    ? adjudicationEventRevisionLog.snapshotSince(since)
                    : new AdjudicationEventRevisionLog.Snapshot(0L, false, List.of());
            sendJson(resp, HttpServletResponse.SC_OK, snapshot.toPayload());
            return;
        }

        // /national-summary explicitly allows federation svc-fed-* read tokens alongside interactive users.
        if ("/national-summary".equals(sub)) {
            if (!OscarServletSecurity.hasAnyRole(hub, req, user, OscarServletSecurity.ROLES_ANY_OSCAR_USER)) {
                sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Valid OSCAR user or federation role required");
                return;
            }
            if (healthManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Subsystem health diagnostics unavailable");
                return;
            }
            sendJson(resp, HttpServletResponse.SC_OK, healthManager.getNationalSummaryPayload());
            return;
        }

        // /operational-analytics allows interactive OSCAR users AND svc-fed-* federation service accounts.
        if ("/operational-analytics".equals(sub)) {
            if (!OscarServletSecurity.hasAnyRole(hub, req, user, OscarServletSecurity.ROLES_ANY_OSCAR_USER)) {
                sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Valid OSCAR user or federation role required");
                return;
            }
            if (healthManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Subsystem health diagnostics unavailable");
                return;
            }
            try {
                Instant end = parseOptionalInstantParam(req.getParameter("end"), true);
                Instant start = parseOptionalInstantParam(req.getParameter("start"), false);
                int windowDays = OperationalAnalyticsEngine.clampWindowDays(
                        parseIntParam(req.getParameter("windowDays"), OperationalAnalyticsEngine.DEFAULT_WINDOW_DAYS));
                String granularity = req.getParameter("granularity");
                List<String> laneList = new ArrayList<>();
                laneList.addAll(parseCsvQueryParam(req, "laneUID"));
                laneList.addAll(parseCsvQueryParam(req, "laneUIDs"));
                Set<String> laneFilter = new LinkedHashSet<>();
                for (String uid : laneList) {
                    if (uid != null && !uid.isBlank() && !"NONE".equalsIgnoreCase(uid.trim())) {
                        laneFilter.add(uid.trim());
                    }
                }
                sendJson(resp, HttpServletResponse.SC_OK,
                        healthManager.getOperationalAnalyticsPayload(start, end, windowDays, granularity, laneFilter));
                return;
            } catch (IllegalArgumentException | java.time.format.DateTimeParseException badReq) {
                sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, badReq.getMessage());
                return;
            }
        }

        // /operator-assessment requires local admin OR authenticated federation service account (svc-fed-*).
        if ("/operator-assessment".equals(sub)) {
            boolean allowed = OscarServletSecurity.isAdmin(hub, req, user)
                    || (OscarServletSecurity.isFederationServiceAccount(user)
                        && OscarServletSecurity.hasAnyRole(hub, req, user, OscarServletSecurity.ROLES_ANY_OSCAR_USER));
            if (!allowed) {
                sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN,
                        "Administrator or authenticated federation service role required");
                return;
            }
            if (operatorAssessmentManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                        "Operator assessment diagnostics unavailable");
                return;
            }
            try {
                Instant end = parseOptionalInstantParam(req.getParameter("end"), true);
                Instant start = parseOptionalInstantParam(req.getParameter("start"), false);
                if (end == null) {
                    end = Instant.now();
                }
                if (start == null) {
                    int windowDays = Math.max(1, Math.min(3650, parseIntParam(req.getParameter("windowDays"), 30)));
                    start = end.minus(Duration.ofDays(windowDays));
                }
                if (start.isAfter(end)) {
                    sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "start must not be after end");
                    return;
                }
                List<String> laneList = new ArrayList<>();
                laneList.addAll(parseCsvQueryParam(req, "laneUID"));
                laneList.addAll(parseCsvQueryParam(req, "laneUIDs"));
                Set<String> laneFilter = new LinkedHashSet<>();
                for (String uid : laneList) {
                    if (uid != null && !uid.isBlank() && !"NONE".equalsIgnoreCase(uid.trim())) {
                        laneFilter.add(uid.trim());
                    }
                }
                String includeBatchesRaw = req.getParameter("includeBatches");
                boolean includeBatches = includeBatchesRaw == null || !"false".equalsIgnoreCase(includeBatchesRaw.trim());
                sendJson(resp, HttpServletResponse.SC_OK,
                        operatorAssessmentManager.buildAssessment(start, end, laneFilter, includeBatches));
                return;
            } catch (java.time.format.DateTimeParseException badDate) {
                sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST,
                        "Invalid timestamp parameter: " + badDate.getMessage());
                return;
            }
        }

        if (!OscarServletSecurity.hasValidInteractiveUserRole(hub, req, user)) {
            sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Valid OSCAR user role required");
            return;
        }

        // Preserve existing endpoints untouched
        if ("/tls-status".equals(sub)) {
            GatewayTlsCertInspector.GatewayTlsStatus status = tlsInspector.inspect();
            sendJson(resp, HttpServletResponse.SC_OK, status.toMap());
            return;
        }
        if ("/ups-status".equals(sub)) {
            UpsStatusInspector.UpsStatus status = upsInspector.inspect();
            sendJson(resp, HttpServletResponse.SC_OK, status.toMap());
            return;
        }
        if ("/host-health".equals(sub)) {
            Map<String, Object> payload = healthManager != null
                    ? healthManager.getHostHealthSnapshot()
                    : hostHealthInspector.inspect().toMap();
            sendJson(resp, HttpServletResponse.SC_OK, payload);
            return;
        }
        if ("/storage-maintenance".equals(sub)) {
            Map<String, Object> payload = healthManager != null
                    ? healthManager.getStorageMaintenancePayload()
                    : new StorageMaintenanceHealthInspector(hub, null, null).inspect();
            sendJson(resp, HttpServletResponse.SC_OK, payload);
            return;
        }
        if ("/tls-certificate".equals(sub)) {
            boolean fullChain = "chain".equalsIgnoreCase(req.getParameter("scope"));
            var downloadOpt = tlsInspector.exportTrustCertificate(fullChain);
            if (downloadOpt.isEmpty()) {
                sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "HTTPS gateway certificate is unavailable");
                return;
            }
            GatewayTlsCertInspector.TrustCertificateDownload cert = downloadOpt.get();
            byte[] pemBytes = cert.pem().getBytes(StandardCharsets.US_ASCII);
            resp.setStatus(HttpServletResponse.SC_OK);
            resp.setContentType("application/x-x509-ca-cert");
            resp.setHeader("Content-Disposition", "attachment; filename=\"" + cert.filename() + "\"");
            resp.setHeader("Cache-Control", "no-store");
            resp.setHeader("X-Content-Type-Options", "nosniff");
            resp.setHeader("X-OSCAR-Cert-Is-CA", String.valueOf(cert.isCa()));
            if (cert.sha256Fingerprint() != null) {
                resp.setHeader("X-OSCAR-Cert-SHA256", cert.sha256Fingerprint());
            }
            resp.setContentLength(pemBytes.length);
            resp.getOutputStream().write(pemBytes);
            return;
        }

        // Predictive Subsystem Health endpoints
        if ("/subsystems".equals(sub)) {
            if (healthManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Subsystem health diagnostics unavailable");
                return;
            }
            String domain = req.getParameter("domain");
            String view = req.getParameter("view");
            boolean includeDismissed = "true".equalsIgnoreCase(req.getParameter("includeDismissed"));
            int windowDays = parseIntParam(req.getParameter("windowDays"), 30);
            sendJson(resp, HttpServletResponse.SC_OK,
                    healthManager.getSubsystemsPayload(domain, view, includeDismissed, windowDays));
            return;
        }

        if ("/advisors".equals(sub)) {
            if (healthManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Subsystem health diagnostics unavailable");
                return;
            }
            sendJson(resp, HttpServletResponse.SC_OK, healthManager.getAdvisorsPayload());
            return;
        }

        if ("/rules".equals(sub)) {
            if (healthManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Subsystem health diagnostics unavailable");
                return;
            }
            sendJson(resp, HttpServletResponse.SC_OK, healthManager.getRulesPayload());
            return;
        }

        if ("/host/trends".equals(sub)) {
            if (healthManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Subsystem health diagnostics unavailable");
                return;
            }
            int days = parseIntParam(req.getParameter("days"), 30);
            sendJson(resp, HttpServletResponse.SC_OK, healthManager.getHostTrendsPayload(days));
            return;
        }

        if (sub.startsWith("/lanes/") && sub.endsWith("/trends")) {
            if (healthManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Subsystem health diagnostics unavailable");
                return;
            }
            String encodedUid = sub.substring("/lanes/".length(), sub.length() - "/trends".length());
            String laneUid = decodePathSegment(encodedUid);
            if (laneUid == null || laneUid.isBlank()) {
                sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Lane identifier is required");
                return;
            }
            int days = parseIntParam(req.getParameter("days"), 30);
            Map<String, Object> trends = healthManager.getLaneTrendsPayload(laneUid, days);
            if (trends == null) {
                sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown lane: " + laneUid);
                return;
            }
            sendJson(resp, HttpServletResponse.SC_OK, trends);
            return;
        }

        if (sub.startsWith("/mobile/") && sub.endsWith("/trends")) {
            if (healthManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Subsystem health diagnostics unavailable");
                return;
            }
            String encodedUid = sub.substring("/mobile/".length(), sub.length() - "/trends".length());
            String deviceUid = decodePathSegment(encodedUid);
            if (deviceUid == null || deviceUid.isBlank()) {
                sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Mobile device identifier is required");
                return;
            }
            int days = parseIntParam(req.getParameter("days"), 90);
            Map<String, Object> trends = healthManager.getMobileTrendsPayload(deviceUid, days);
            if (trends == null) {
                sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown mobile unit: " + deviceUid);
                return;
            }
            sendJson(resp, HttpServletResponse.SC_OK, trends);
            return;
        }

        if ("/service-annotations/verifications".equals(sub)) {
            if (healthManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Subsystem health diagnostics unavailable");
                return;
            }
            sendJson(resp, HttpServletResponse.SC_OK, healthManager.getServiceAnnotationVerificationsPayload());
            return;
        }

        if ("/handoff/public-key".equals(sub)) {
            if (healthManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Subsystem health diagnostics unavailable");
                return;
            }
            String format = req.getParameter("format");
            try {
                if (format != null && "pem".equalsIgnoreCase(format.trim())) {
                    PublicKeyInfo pk = healthManager.getHandoffPublicKeyInfo();
                    byte[] pemBytes = pk.publicKeyPem().getBytes(StandardCharsets.US_ASCII);
                    resp.setStatus(HttpServletResponse.SC_OK);
                    resp.setContentType("application/x-pem-file; charset=US-ASCII");
                    resp.setHeader("Content-Disposition",
                            "attachment; filename=\"oscar-handoff-pubkey-" + pk.keyId() + ".pem\"");
                    resp.setHeader("Cache-Control", "no-store");
                    resp.setHeader("X-Content-Type-Options", "nosniff");
                    resp.setHeader("X-OSCAR-Key-Id", pk.keyId());
                    resp.setHeader("X-OSCAR-Key-SHA256", pk.keyFingerprintSha256());
                    resp.setContentLength(pemBytes.length);
                    resp.getOutputStream().write(pemBytes);
                    return;
                }
                if (format != null && !format.isBlank() && !"json".equalsIgnoreCase(format.trim())) {
                    sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST,
                            "Unsupported public-key format: " + format.trim());
                    return;
                }
                sendJson(resp, HttpServletResponse.SC_OK, healthManager.getHandoffPublicKeyPayload());
                return;
            } catch (IOException ioe) {
                if (logger != null) {
                    logger.warn("Diagnostics GET /handoff/public-key failed: {}", ioe.getMessage());
                }
                sendJsonError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                        "Unable to load maintenance handoff signing public key");
                return;
            }
        }

        if ("/handoff/package".equals(sub)) {
            if (healthManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Subsystem health diagnostics unavailable");
                return;
            }
            String format = req.getParameter("format");
            String statuses = req.getParameter("statuses");
            List<String> indicatorIds = parseCsvQueryParam(req, "indicatorIds");
            String view = req.getParameter("view");
            String includeHistoryRaw = req.getParameter("includeHistory");
            boolean includeHistory = includeHistoryRaw == null || !"false".equalsIgnoreCase(includeHistoryRaw.trim());
            String downloadRaw = req.getParameter("download");

            try {
                HandoffPackageResult pkg = healthManager.buildMaintenanceHandoffPackage(
                        format, statuses, indicatorIds, view, includeHistory);
                if ("csv".equals(pkg.format())) {
                    byte[] csvBytes = pkg.csvContent().getBytes(StandardCharsets.UTF_8);
                    boolean attach = downloadRaw == null || downloadRaw.isBlank()
                            || "true".equalsIgnoreCase(downloadRaw.trim());
                    resp.setStatus(HttpServletResponse.SC_OK);
                    resp.setContentType("text/csv; charset=UTF-8");
                    if (attach) {
                        resp.setHeader("Content-Disposition",
                                "attachment; filename=\"oscar-maintenance-handoff-" + pkg.handoffId() + ".csv\"");
                    }
                    resp.setHeader("Cache-Control", "no-store");
                    resp.setHeader("X-Content-Type-Options", "nosniff");
                    resp.setHeader("X-OSCAR-Handoff-Id", pkg.handoffId());
                    resp.setHeader("X-OSCAR-Key-Id", pkg.keyId());
                    resp.setHeader("X-OSCAR-Payload-SHA256", pkg.payloadSha256());
                    resp.setContentLength(csvBytes.length);
                    resp.getOutputStream().write(csvBytes);
                    return;
                }

                byte[] jsonBytes = GSON.toJson(pkg.responsePayload()).getBytes(StandardCharsets.UTF_8);
                resp.setStatus(HttpServletResponse.SC_OK);
                resp.setContentType("application/json; charset=UTF-8");
                if (downloadRaw != null && "true".equalsIgnoreCase(downloadRaw.trim())) {
                    String suffix = "qr".equals(pkg.format()) ? "-qr.json" : ".json";
                    resp.setHeader("Content-Disposition",
                            "attachment; filename=\"oscar-maintenance-handoff-" + pkg.handoffId() + suffix + "\"");
                }
                resp.setHeader("Cache-Control", "no-store");
                resp.setHeader("X-Content-Type-Options", "nosniff");
                resp.setHeader("X-OSCAR-Handoff-Id", pkg.handoffId());
                resp.setHeader("X-OSCAR-Key-Id", pkg.keyId());
                resp.setHeader("X-OSCAR-Payload-SHA256", pkg.payloadSha256());
                resp.setContentLength(jsonBytes.length);
                resp.getOutputStream().write(jsonBytes);
                return;
            } catch (IllegalArgumentException badReq) {
                sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, badReq.getMessage());
                return;
            } catch (IOException ioe) {
                if (logger != null) {
                    logger.warn("Diagnostics GET /handoff/package failed: {}", ioe.getMessage());
                }
                sendJsonError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                        "Unable to generate maintenance handoff package");
                return;
            }
        }

        sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown diagnostics endpoint: " + sub);
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String user = OscarServletSecurity.resolveUsername(req);
        if (user == null || user.isBlank()) {
            sendJsonError(resp, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required");
            return;
        }
        String sub = normalizeSubpath(req);

        if ("/operator-assessment/backfill".equals(sub)) {
            if (!OscarServletSecurity.isAdmin(hub, req, user)) {
                sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Administrator role required");
                return;
            }
            if (!verifyCsrfHeaderOrSameOrigin(req, resp)) {
                return;
            }
            if (operatorAssessmentManager == null) {
                sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                        "Operator assessment diagnostics unavailable");
                return;
            }
            try {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req);
                String action = getStringOrNull(body, "action");
                boolean rebuild = getBoolean(body, "rebuild", false)
                        || (action != null && "rebuild".equalsIgnoreCase(action.trim()));
                OperatorBackfillStatus st;
                if (action != null && "status".equalsIgnoreCase(action.trim())) {
                    st = operatorAssessmentManager.getBackfillStatus();
                } else {
                    st = operatorAssessmentManager.startBackfill(rebuild);
                }
                sendJson(resp, HttpServletResponse.SC_OK, st.toMap());
            } catch (OscarServletSecurity.PayloadTooLargeException tooLarge) {
                sendJsonError(resp, OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, tooLarge.getMessage());
            } catch (IllegalArgumentException badReq) {
                sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, badReq.getMessage());
            }
            return;
        }

        if ("/fleet-benchmark/aggregate".equals(sub)) {
            if (!OscarServletSecurity.isAdmin(hub, req, user)) {
                sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Administrator role required");
                return;
            }
            if (!verifyCsrfHeaderOrSameOrigin(req, resp)) {
                return;
            }
            try {
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(
                        req, FleetBenchmarkAggregator.MAX_REQUEST_BYTES);
                if (body == null || !body.has("exports") || !body.get("exports").isJsonArray()) {
                    sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "Request body must contain an 'exports' JSON array");
                    return;
                }
                Map<String, Object> benchmark = FleetBenchmarkAggregator.aggregate(
                        body.getAsJsonArray("exports"), Instant.now());
                sendJson(resp, HttpServletResponse.SC_OK, benchmark);
            } catch (OscarServletSecurity.PayloadTooLargeException tooLarge) {
                sendJsonError(resp, OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, tooLarge.getMessage());
            } catch (FleetBenchmarkAggregator.PrivacyGateRejectedException privacyErr) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("error", privacyErr.getMessage());
                err.put("rejectedExportIndex", privacyErr.exportIndex());
                err.put("privacyChecklist", privacyErr.privacyChecklist().toMap());
                sendJson(resp, 422, err);
            } catch (IllegalArgumentException badReq) {
                sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, badReq.getMessage());
            }
            return;
        }

        if (healthManager == null) {
            sendJsonError(resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Subsystem health diagnostics unavailable");
            return;
        }

        try {
            if ("/subsystems/acknowledge-batch".equals(sub)) {
                if (!OscarServletSecurity.isOperatorOrAdmin(hub, req, user)) {
                    sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Operator or Administrator role required");
                    return;
                }
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req);
                List<String> indicatorIds = getStringList(body, "indicatorIds");
                AckAction action = AckAction.parse(getStringOrNull(body, "action"));
                String note = getStringOrNull(body, "note");
                boolean createAnn = getBoolean(body, "createServiceAnnotation", false);
                ServiceCategory cat = ServiceCategory.parse(getStringOrNull(body, "serviceCategory"));

                BatchAcknowledgeResult res = healthManager.acknowledgeIndicatorsBatch(
                        indicatorIds, action, note, user, createAnn, cat);

                List<Map<String, Object>> indicatorMaps = new ArrayList<>(res.updatedIndicators().size());
                for (DiagnosticIndicator ind : res.updatedIndicators()) {
                    indicatorMaps.add(ind.toMap());
                }
                List<Map<String, Object>> annotationMaps = new ArrayList<>(res.serviceAnnotations().size());
                for (ServiceAnnotation ann : res.serviceAnnotations()) {
                    annotationMaps.add(ann.toMap());
                }

                Map<String, Object> out = new LinkedHashMap<>();
                out.put("requestedCount", res.requestedCount());
                out.put("updatedCount", indicatorMaps.size());
                out.put("notFoundCount", res.notFoundIds().size());
                out.put("indicators", indicatorMaps);
                out.put("serviceAnnotations", annotationMaps);
                out.put("notFoundIds", res.notFoundIds());
                sendJson(resp, HttpServletResponse.SC_OK, out);
                return;
            }

            if (sub.startsWith("/subsystems/") && sub.endsWith("/acknowledge")) {
                if (!OscarServletSecurity.isOperatorOrAdmin(hub, req, user)) {
                    sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Operator or Administrator role required");
                    return;
                }
                String encodedId = sub.substring("/subsystems/".length(), sub.length() - "/acknowledge".length());
                String indicatorId = decodePathSegment(encodedId);
                if (indicatorId == null || indicatorId.isBlank()) {
                    sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, "indicatorId is required");
                    return;
                }
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req);
                AckAction action = AckAction.parse(getStringOrNull(body, "action"));
                String note = getStringOrNull(body, "note");
                boolean createAnn = getBoolean(body, "createServiceAnnotation", false);
                ServiceCategory cat = ServiceCategory.parse(getStringOrNull(body, "serviceCategory"));

                AcknowledgeResult res = healthManager.acknowledgeIndicator(
                        indicatorId, action, note, user, createAnn, cat);
                if (res == null) {
                    sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown indicatorId: " + indicatorId);
                    return;
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("indicator", res.indicator().toMap());
                if (res.serviceAnnotation() != null) {
                    out.put("serviceAnnotation", res.serviceAnnotation().toMap());
                }
                sendJson(resp, HttpServletResponse.SC_OK, out);
                return;
            }

            if ("/service-annotations".equals(sub)) {
                if (!OscarServletSecurity.isOperatorOrAdmin(hub, req, user)) {
                    sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Operator or Administrator role required");
                    return;
                }
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req);
                AnnotationScopeType scope = AnnotationScopeType.parse(getStringOrNull(body, "scopeType"));
                String targetUid = getStringOrNull(body, "targetUid");
                String targetLabel = getStringOrNull(body, "targetLabel");
                String serviceTimeUtc = getStringOrNull(body, "serviceTimeUtc");
                ServiceCategory category = ServiceCategory.parse(getStringOrNull(body, "category"));
                String summary = getStringOrNull(body, "summary");
                List<String> linked = getStringList(body, "linkedIndicatorIds");

                ServiceAnnotation ann = healthManager.addServiceAnnotation(
                        scope, targetUid, targetLabel, serviceTimeUtc, category, summary, user, linked);
                sendJson(resp, HttpServletResponse.SC_CREATED, ann.toMap());
                return;
            }

            if ("/fleet-export/preview".equals(sub) || "/fleet-export/download".equals(sub)) {
                if (!OscarServletSecurity.isAdmin(hub, req, user)) {
                    sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Administrator role required");
                    return;
                }
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req);
                ExportRequest exportReq = new ExportRequest(
                        getInt(body, "windowDays", 90),
                        getStringOrNull(body, "pseudonymMode"),
                        getStringList(body, "climateTags"),
                        getStringOrNull(body, "dailyThroughputTier")
                );
                ExportPreview preview = healthManager.previewFleetExport(exportReq);
                if ("/fleet-export/preview".equals(sub)) {
                    sendJson(resp, HttpServletResponse.SC_OK, preview.toMap());
                    return;
                }
                if (!preview.privacyChecklist().passed()) {
                    Map<String, Object> err = new LinkedHashMap<>();
                    err.put("error", "Fleet reliability export failed automated privacy redaction verification");
                    err.put("privacyChecklist", preview.privacyChecklist().toMap());
                    sendJson(resp, 422, err);
                    return;
                }
                byte[] bytes = GSON.toJson(preview.exportPayload()).getBytes(StandardCharsets.UTF_8);
                String filename = "oscar-fleet-reliability-" + FILE_TS_FORMAT.format(Instant.now()) + ".json";
                resp.setStatus(HttpServletResponse.SC_OK);
                resp.setContentType("application/json; charset=UTF-8");
                resp.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
                resp.setHeader("Cache-Control", "no-store");
                resp.setHeader("X-Content-Type-Options", "nosniff");
                resp.setContentLength(bytes.length);
                resp.getOutputStream().write(bytes);
                return;
            }

            if ("/backfill".equals(sub)) {
                if (!OscarServletSecurity.isAdmin(hub, req, user)) {
                    sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Administrator role required");
                    return;
                }
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(req);
                BackfillAction action = BackfillAction.parse(getStringOrNull(body, "action"));
                BackfillStatus updated = healthManager.controlBackfill(action);
                sendJson(resp, HttpServletResponse.SC_OK, updated.toMap());
                return;
            }

            if ("/handoff/import-receipt".equals(sub)) {
                if (!OscarServletSecurity.isOperatorOrAdmin(hub, req, user)) {
                    sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Operator or Administrator role required");
                    return;
                }
                JsonObject body = OscarServletSecurity.readBoundedJsonObject(
                        req, MaintenanceHandoffService.MAX_IMPORT_REQUEST_BYTES);
                boolean dryRun = resolveDryRunFlag(req, body);
                JsonObject receiptObj = extractServiceReceiptJson(body);
                Map<String, Object> result = healthManager.importServiceReceipt(receiptObj, dryRun, user);
                sendJson(resp, HttpServletResponse.SC_OK, result);
                return;
            }

            sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown diagnostics POST endpoint: " + sub);
        } catch (OscarServletSecurity.PayloadTooLargeException tooLarge) {
            sendJsonError(resp, OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, tooLarge.getMessage());
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException badReq) {
            sendJsonError(resp, HttpServletResponse.SC_BAD_REQUEST, badReq.getMessage());
        } catch (IOException ioe) {
            if (logger != null) {
                logger.warn("Diagnostics POST {} failed: {}", sub, ioe.getMessage());
            }
            sendJsonError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Unable to persist diagnostics update");
        }
    }

    private Map<String, Object> buildActiveLanesPayload() {
        Set<String> activeUids = new LinkedHashSet<>();
        Set<String> activeNames = new LinkedHashSet<>();
        boolean available = false;
        if (hub != null && hub.getModuleRegistry() != null) {
            available = true;
            var loaded = hub.getModuleRegistry().getLoadedModules();
            if (loaded != null) {
                for (var mod : loaded) {
                    if (mod instanceof LaneSystem lane) {
                        String uid = lane.getUniqueIdentifier();
                        if ((uid == null || uid.isBlank()) && lane.getConfiguration() != null) {
                            uid = LaneSystem.resolveConfiguredUniqueIdentifier(lane.getConfiguration());
                        }
                        if (uid != null && !uid.isBlank()) {
                            activeUids.add(uid);
                        }
                        String name = lane.getName();
                        if (name != null && !name.isBlank()) {
                            activeNames.add(name);
                        }
                    } else if (mod instanceof MobileDetectorSystem mobile) {
                        String uid = mobile.getUniqueIdentifier();
                        if ((uid == null || uid.isBlank()) && mobile.getConfiguration() != null) {
                            uid = LaneSystem.resolveConfiguredUniqueIdentifier(mobile.getConfiguration());
                        }
                        if (uid != null && !uid.isBlank()) {
                            activeUids.add(uid);
                        }
                        String name = mobile.getName();
                        if (name != null && !name.isBlank()) {
                            activeNames.add(name);
                        }
                    }
                }
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("available", available);
        payload.put("activeLaneUids", new ArrayList<>(activeUids));
        payload.put("activeLaneNames", new ArrayList<>(activeNames));
        return payload;
    }

    private static String normalizeSubpath(HttpServletRequest req) {
        String pathInfo = req.getPathInfo();
        if (pathInfo == null || pathInfo.isBlank()) {
            return "/";
        }
        String normalized = pathInfo.replace('\\', '/');
        while (normalized.endsWith("/") && normalized.length() > 1) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static String decodePathSegment(String raw) {
        if (raw == null) return null;
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8).trim();
        } catch (IllegalArgumentException ignored) {
            return raw.trim();
        }
    }

    private static int parseIntParam(String raw, int defaultVal) {
        if (raw == null || raw.isBlank()) {
            return defaultVal;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return defaultVal;
        }
    }

    private static long parseLongParam(String raw, long defaultVal) {
        if (raw == null || raw.isBlank()) {
            return defaultVal;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return defaultVal;
        }
    }

    private static Instant parseOptionalInstantParam(String raw, boolean endOfDayIfDateOnly) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() == 10 && trimmed.charAt(4) == '-' && trimmed.charAt(7) == '-') {
            LocalDate date = LocalDate.parse(trimmed);
            return endOfDayIfDateOnly
                    ? date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().minusNanos(1)
                    : date.atStartOfDay(ZoneOffset.UTC).toInstant();
        }
        return OffsetDateTime.parse(trimmed).toInstant();
    }

    private static boolean verifyCsrfHeaderOrSameOrigin(HttpServletRequest req, HttpServletResponse resp)
            throws IOException {
        String xrw = req.getHeader("X-Requested-With");
        if (xrw != null && !xrw.isBlank()) {
            return true;
        }
        String origin = req.getHeader("Origin");
        if (origin != null && !origin.isBlank()) {
            try {
                URI originUri = URI.create(origin);
                String hostHeader = req.getHeader("X-Forwarded-Host");
                if (hostHeader == null || hostHeader.isBlank()) {
                    hostHeader = req.getHeader("Host");
                }
                if (hostHeader != null && originUri.getAuthority() != null
                        && hostHeader.trim().equalsIgnoreCase(originUri.getAuthority().trim())) {
                    return true;
                }
            } catch (Exception ignored) {
            }
        }
        sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN,
                "Missing X-Requested-With header or mismatched Origin on state-changing request");
        return false;
    }

    private static String getStringOrNull(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return null;
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() ? el.getAsString() : null;
    }

    private static boolean getBoolean(JsonObject obj, String key, boolean defaultValue) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return defaultValue;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive()) return defaultValue;
        try {
            return el.getAsBoolean();
        } catch (Exception ignored) {
            return defaultValue;
        }
    }

    private static int getInt(JsonObject obj, String key, int defaultValue) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return defaultValue;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive()) return defaultValue;
        try {
            return el.getAsInt();
        } catch (Exception ignored) {
            return defaultValue;
        }
    }

    private static List<String> getStringList(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonArray()) return List.of();
        List<String> list = new ArrayList<>();
        for (JsonElement el : obj.getAsJsonArray(key)) {
            if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                list.add(el.getAsString());
            }
        }
        return list;
    }

    private static List<String> parseCsvQueryParam(HttpServletRequest req, String name) {
        List<String> out = new ArrayList<>();
        String[] values = null;
        try {
            values = req.getParameterValues(name);
        } catch (RuntimeException ignored) {
            // Minimal test proxies may leave getParameterValues unimplemented.
        }
        if (values != null && values.length > 0) {
            for (String v : values) {
                addCsvTokens(v, out);
            }
        } else {
            addCsvTokens(req.getParameter(name), out);
        }
        return out;
    }

    private static void addCsvTokens(String raw, List<String> out) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
    }

    private static boolean resolveDryRunFlag(HttpServletRequest req, JsonObject body) {
        if (body != null && body.has("dryRun") && !body.get("dryRun").isJsonNull()) {
            JsonElement el = body.get("dryRun");
            if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
                throw new IllegalArgumentException("dryRun must be a boolean");
            }
            return el.getAsBoolean();
        }
        String qp = req.getParameter("dryRun");
        return qp != null && "true".equalsIgnoreCase(qp.trim());
    }

    private static JsonObject extractServiceReceiptJson(JsonObject body) {
        if (body == null || body.entrySet().isEmpty()) {
            throw new IllegalArgumentException("Service receipt request body is required");
        }
        boolean hasReceipt = body.has("receipt") && !body.get("receipt").isJsonNull();
        boolean hasQrFrames = body.has("qrFrames") && !body.get("qrFrames").isJsonNull();
        boolean hasQrTransport = body.has("qrTransport") && !body.get("qrTransport").isJsonNull();
        int sourceCount = (hasReceipt ? 1 : 0) + (hasQrFrames ? 1 : 0) + (hasQrTransport ? 1 : 0);
        if (sourceCount > 1) {
            throw new IllegalArgumentException("Specify only one of receipt, qrFrames, or qrTransport");
        }
        if (hasReceipt) {
            JsonElement el = body.get("receipt");
            if (!el.isJsonObject()) {
                throw new IllegalArgumentException("receipt must be a JSON object");
            }
            return el.getAsJsonObject();
        }
        if (hasQrFrames) {
            JsonElement el = body.get("qrFrames");
            if (!el.isJsonArray()) {
                throw new IllegalArgumentException("qrFrames must be a JSON array of strings");
            }
            JsonArray arr = el.getAsJsonArray();
            List<String> frames = new ArrayList<>(arr.size());
            for (int i = 0; i < arr.size(); i++) {
                JsonElement item = arr.get(i);
                if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("qrFrames[" + i + "] must be a string");
                }
                frames.add(item.getAsString());
            }
            return decodeReceiptQrToJsonObject(frames);
        }
        if (hasQrTransport) {
            JsonElement el = body.get("qrTransport");
            if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("qrTransport must be a string");
            }
            List<String> frames = MaintenanceHandoffService.splitQrTransportLines(el.getAsString());
            return decodeReceiptQrToJsonObject(frames);
        }
        if (body.has("schema") || body.has("receiptId") || body.has("entries")) {
            return body;
        }
        throw new IllegalArgumentException(
                "Request body must contain receipt, qrFrames, qrTransport, or an org.oscar.service-receipt JSON object");
    }

    private static JsonObject decodeReceiptQrToJsonObject(List<String> frames) {
        byte[] decodedBytes = MaintenanceHandoffService.decodeQrFrames(
                MaintenanceHandoffService.RECEIPT_QR_PREFIX, frames);
        String jsonText = new String(decodedBytes, StandardCharsets.UTF_8);
        try {
            JsonElement parsed = JsonParser.parseString(jsonText);
            if (parsed == null || !parsed.isJsonObject()) {
                throw new IllegalArgumentException("Decoded service receipt QR payload must be a JSON object");
            }
            return parsed.getAsJsonObject();
        } catch (JsonSyntaxException jse) {
            throw new IllegalArgumentException("Decoded service receipt QR payload is malformed JSON: " + jse.getMessage(), jse);
        }
    }

    private static void sendJson(HttpServletResponse resp, int statusCode, Object payload) throws IOException {
        byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        resp.setStatus(statusCode);
        resp.setContentType("application/json; charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setContentLength(bytes.length);
        resp.getOutputStream().write(bytes);
    }

    private static void sendJsonError(HttpServletResponse resp, int statusCode, String message) throws IOException {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("error", message);
        sendJson(resp, statusCode, err);
    }
}
