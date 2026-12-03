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

import com.botts.impl.service.oscar.security.OscarServletSecurity;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.sensorhub.api.ISensorHub;
import org.slf4j.Logger;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Authenticated, read-only diagnostics servlet mounted at
 * {@code /sensorhub/oscar/diagnostics/*}.
 *
 * <ul>
 *   <li>{@code GET /tls-status}: returns public X.509 expiry status and trust
 *       certificate metadata for the HTTPS gateway certificate without exposing
 *       any private key material.</li>
 *   <li>{@code GET /tls-certificate}: downloads the public X.509 PEM certificate
 *       needed for client OS/browser HTTPS trust (extracting the Root CA when a
 *       CA-signed chain is configured, or the leaf certificate otherwise; pass
 *       {@code ?scope=chain} for the full public PEM chain).</li>
 *   <li>{@code GET /ups-status}: returns host UPS power, battery, freshness, and
 *       graceful-shutdown policy telemetry from the read-only host status snapshot
 *       (never returns HTTP 500 when UPS monitoring is unconfigured).</li>
 * </ul>
 */
public final class SystemDiagnosticsServlet extends HttpServlet {

    public static final String ENDPOINT_WILDCARD = "/oscar/diagnostics/*";
    public static final String PUBLIC_SERVLET_PREFIX = "/sensorhub/oscar/diagnostics";

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final ISensorHub hub;
    private final GatewayTlsCertInspector tlsInspector;
    private final UpsStatusInspector upsInspector;
    private final Logger logger;

    public SystemDiagnosticsServlet(Logger logger) {
        this(null, new GatewayTlsCertInspector(), new UpsStatusInspector(), logger);
    }

    public SystemDiagnosticsServlet(ISensorHub hub, Logger logger) {
        this(hub, new GatewayTlsCertInspector(), new UpsStatusInspector(), logger);
    }

    public SystemDiagnosticsServlet(GatewayTlsCertInspector tlsInspector, Logger logger) {
        this(null, tlsInspector, new UpsStatusInspector(), logger);
    }

    public SystemDiagnosticsServlet(ISensorHub hub, GatewayTlsCertInspector tlsInspector, Logger logger) {
        this(hub, tlsInspector, new UpsStatusInspector(), logger);
    }

    public SystemDiagnosticsServlet(
            GatewayTlsCertInspector tlsInspector,
            UpsStatusInspector upsInspector,
            Logger logger) {
        this(null, tlsInspector, upsInspector, logger);
    }

    public SystemDiagnosticsServlet(
            ISensorHub hub,
            GatewayTlsCertInspector tlsInspector,
            UpsStatusInspector upsInspector,
            Logger logger) {
        this.hub = hub;
        this.tlsInspector = Objects.requireNonNull(tlsInspector, "tlsInspector");
        this.upsInspector = Objects.requireNonNull(upsInspector, "upsInspector");
        this.logger = logger;
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String user = OscarServletSecurity.resolveUsername(req);
        if (user == null || user.isBlank()) {
            sendJsonError(resp, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required");
            return;
        }
        if (!OscarServletSecurity.hasValidInteractiveUserRole(hub, req, user)) {
            sendJsonError(resp, HttpServletResponse.SC_FORBIDDEN, "Valid OSCAR user role required");
            return;
        }
        String sub = normalizeSubpath(req);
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
        sendJsonError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown diagnostics endpoint: " + sub);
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
