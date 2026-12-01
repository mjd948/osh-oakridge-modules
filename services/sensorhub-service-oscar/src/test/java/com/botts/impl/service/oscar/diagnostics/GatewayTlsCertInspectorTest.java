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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.slf4j.LoggerFactory;

import javax.security.auth.x500.X500Principal;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class GatewayTlsCertInspectorTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void evaluatesOkWarningCriticalAndExpiredThresholdsAccurately() {
        Instant now = Instant.parse("2026-11-27T12:00:00Z");

        var ok = GatewayTlsCertInspector.evaluateCertificate(
                stubCert(now.minus(Duration.ofDays(30)), now.plus(Duration.ofDays(120)), "CN=oscar.site", "CN=oscar.site"),
                now);
        assertTrue(ok.available());
        assertEquals(GatewayTlsCertInspector.STATUS_OK, ok.status());
        assertEquals(Long.valueOf(120L), ok.daysRemaining());
        assertTrue(ok.selfSigned());

        var warning = GatewayTlsCertInspector.evaluateCertificate(
                stubCert(now.minus(Duration.ofDays(300)), now.plus(Duration.ofDays(45)), "CN=oscar.site", "CN=Site CA"),
                now);
        assertTrue(warning.available());
        assertEquals(GatewayTlsCertInspector.STATUS_WARNING, warning.status());
        assertEquals(Long.valueOf(45L), warning.daysRemaining());
        assertFalse(warning.selfSigned());

        var critical = GatewayTlsCertInspector.evaluateCertificate(
                stubCert(now.minus(Duration.ofDays(355)), now.plus(Duration.ofDays(7)), "CN=oscar.site", "CN=oscar.site"),
                now);
        assertEquals(GatewayTlsCertInspector.STATUS_CRITICAL, critical.status());
        assertEquals(Long.valueOf(7L), critical.daysRemaining());

        var expired = GatewayTlsCertInspector.evaluateCertificate(
                stubCert(now.minus(Duration.ofDays(400)), now.minus(Duration.ofDays(2)), "CN=oscar.site", "CN=oscar.site"),
                now);
        assertEquals(GatewayTlsCertInspector.STATUS_EXPIRED, expired.status());
        assertTrue(expired.daysRemaining() <= 0L);
    }

    @Test
    public void returnsUnavailableGracefullyWhenCertificateFileIsMissingOrInvalid() throws Exception {
        Path missing = tempFolder.getRoot().toPath().resolve("nonexistent.pem");
        var missingStatus = new GatewayTlsCertInspector(missing, Clock.systemUTC()).inspect();
        assertFalse(missingStatus.available());
        assertEquals(GatewayTlsCertInspector.STATUS_UNAVAILABLE, missingStatus.status());
        assertNull(missingStatus.daysRemaining());

        Path badPem = tempFolder.newFile("bad.pem").toPath();
        Files.writeString(badPem, "not a certificate", StandardCharsets.UTF_8);
        var invalidStatus = new GatewayTlsCertInspector(badPem, Clock.systemUTC()).inspect();
        assertFalse(invalidStatus.available());
        assertEquals(GatewayTlsCertInspector.STATUS_UNAVAILABLE, invalidStatus.status());
    }

    @Test
    public void diagnosticsServletRequiresAuthenticationAndServesTlsStatusJson() throws Exception {
        Path missing = tempFolder.getRoot().toPath().resolve("missing-tls.pem");
        var inspector = new GatewayTlsCertInspector(
                missing, Clock.fixed(Instant.parse("2026-11-27T12:00:00Z"), ZoneOffset.UTC));
        ISensorHub hub = stubHub(Map.of(
                "admin", java.util.List.of("admin"),
                "operator", java.util.List.of("operator"),
                "viewer", java.util.List.of("viewer"),
                "svc-fed-node1", java.util.List.of("operator")
        ));
        var servlet = new SystemDiagnosticsServlet(hub, inspector, LoggerFactory.getLogger(GatewayTlsCertInspectorTest.class));

        ResponseCapture unauth = new ResponseCapture();
        servlet.doGet(stubRequest("/tls-status", null), unauth.proxy());
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, unauth.status);

        // Spoofed/unknown CN principal or federation token must be rejected with 403
        ResponseCapture spoofed = new ResponseCapture();
        servlet.doGet(stubRequest("/tls-status", "CN=admin"), spoofed.proxy());
        assertEquals(HttpServletResponse.SC_FORBIDDEN, spoofed.status);

        ResponseCapture fedToken = new ResponseCapture();
        servlet.doGet(stubRequest("/tls-status", "svc-fed-node1"), fedToken.proxy());
        assertEquals(HttpServletResponse.SC_FORBIDDEN, fedToken.status);

        ResponseCapture okResp = new ResponseCapture();
        servlet.doGet(stubRequest("/tls-status", "operator"), okResp.proxy());
        assertEquals(HttpServletResponse.SC_OK, okResp.status);
        assertEquals("no-store", okResp.headers.get("Cache-Control"));
        assertEquals("nosniff", okResp.headers.get("X-Content-Type-Options"));

        JsonObject json = JsonParser.parseString(okResp.bodyUtf8()).getAsJsonObject();
        assertFalse(json.get("available").getAsBoolean());
        assertEquals(GatewayTlsCertInspector.STATUS_UNAVAILABLE, json.get("status").getAsString());

        ResponseCapture notFound = new ResponseCapture();
        servlet.doGet(stubRequest("/unknown", "operator"), notFound.proxy());
        assertEquals(HttpServletResponse.SC_NOT_FOUND, notFound.status);

        ResponseCapture unauthCert = new ResponseCapture();
        servlet.doGet(stubRequest("/tls-certificate", null), unauthCert.proxy());
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, unauthCert.status);

        ResponseCapture missingCert = new ResponseCapture();
        servlet.doGet(stubRequest("/tls-certificate", "viewer"), missingCert.proxy());
        assertEquals(HttpServletResponse.SC_NOT_FOUND, missingCert.status);
    }

    @Test
    public void exportsRootCaFromChainStripsNonCertMaterialAndSupportsFullChainScope() throws Exception {
        // Generate real self-signed leaf + Root CA PEMs using JDK keytool (always available in JDK 25)
        Path ksCa = tempFolder.getRoot().toPath().resolve("ca.p12");
        Path ksLeaf = tempFolder.getRoot().toPath().resolve("leaf.p12");
        Path caPem = tempFolder.getRoot().toPath().resolve("ca.pem");
        Path leafPem = tempFolder.getRoot().toPath().resolve("leaf.pem");

        runKeytool("-genkeypair", "-alias", "ca", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "365", "-dname", "CN=OSCAR Test Root CA",
                "-ext", "BasicConstraints:critical=ca:true",
                "-keystore", ksCa.toString(), "-storepass", "changeit", "-keypass", "changeit");
        runKeytool("-exportcert", "-rfc", "-alias", "ca",
                "-keystore", ksCa.toString(), "-storepass", "changeit", "-file", caPem.toString());

        runKeytool("-genkeypair", "-alias", "leaf", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "365", "-dname", "CN=oscar.test",
                "-ext", "BasicConstraints=ca:false",
                "-keystore", ksLeaf.toString(), "-storepass", "changeit", "-keypass", "changeit");
        runKeytool("-exportcert", "-rfc", "-alias", "leaf",
                "-keystore", ksLeaf.toString(), "-storepass", "changeit", "-file", leafPem.toString());

        String caContent = Files.readString(caPem, StandardCharsets.UTF_8);
        String leafContent = Files.readString(leafPem, StandardCharsets.UTF_8);

        // Combine leaf + CA + a decoy PRIVATE KEY block to verify private material is NEVER returned
        Path chainFile = tempFolder.getRoot().toPath().resolve("server-chain.crt");
        Files.writeString(chainFile,
                leafContent + "\n-----BEGIN PRIVATE KEY-----\nSECRET_NEVER_EXPOSE\n-----END PRIVATE KEY-----\n" + caContent,
                StandardCharsets.UTF_8);

        var inspector = new GatewayTlsCertInspector(chainFile, Clock.systemUTC());
        var status = inspector.inspect();
        assertTrue(status.available());
        assertTrue(status.downloadAvailable());
        assertTrue(status.trustCertificateIsCa());
        assertEquals(2, status.chainLength());
        assertTrue(status.trustCertificateSubject().contains("OSCAR Test Root CA"));
        assertTrue(status.trustCertificateSha256() != null && status.trustCertificateSha256().length() == 95);

        ISensorHub hub = stubHub(Map.of(
                "operator", java.util.List.of("operator"),
                "viewer", java.util.List.of("viewer")
        ));
        var servlet = new SystemDiagnosticsServlet(hub, inspector, LoggerFactory.getLogger(GatewayTlsCertInspectorTest.class));

        // Default download extracts ONLY the Root CA certificate with CA filename & MIME type
        ResponseCapture caResp = new ResponseCapture();
        servlet.doGet(stubRequest("/tls-certificate", "viewer"), caResp.proxy());
        assertEquals(HttpServletResponse.SC_OK, caResp.status);
        assertEquals("application/x-x509-ca-cert", caResp.contentType);
        assertEquals("attachment; filename=\"oscar-ca-certificate.crt\"", caResp.headers.get("Content-Disposition"));
        assertEquals("true", caResp.headers.get("X-OSCAR-Cert-Is-CA"));
        assertEquals(status.trustCertificateSha256(), caResp.headers.get("X-OSCAR-Cert-SHA256"));
        assertFalse(caResp.bodyUtf8().contains("PRIVATE KEY"));
        assertFalse(caResp.bodyUtf8().contains("SECRET_NEVER_EXPOSE"));
        assertEquals(1, caResp.bodyUtf8().split("BEGIN CERTIFICATE").length - 1);

        // ?scope=chain returns both public certificates without private key material
        ResponseCapture chainResp = new ResponseCapture();
        servlet.doGet(stubRequest("/tls-certificate", "viewer", Map.of("scope", "chain")), chainResp.proxy());
        assertEquals(HttpServletResponse.SC_OK, chainResp.status);
        assertEquals("attachment; filename=\"oscar-https-chain.crt\"", chainResp.headers.get("Content-Disposition"));
        assertFalse(chainResp.bodyUtf8().contains("PRIVATE KEY"));
        assertEquals(2, chainResp.bodyUtf8().split("BEGIN CERTIFICATE").length - 1);

        // Single leaf-only self-signed certificate reports isCa=false and oscar-https-certificate.crt
        var leafInspector = new GatewayTlsCertInspector(leafPem, Clock.systemUTC());
        var leafStatus = leafInspector.inspect();
        assertTrue(leafStatus.available());
        assertFalse(leafStatus.trustCertificateIsCa());
        var leafServlet = new SystemDiagnosticsServlet(hub, leafInspector, LoggerFactory.getLogger(GatewayTlsCertInspectorTest.class));
        ResponseCapture leafResp = new ResponseCapture();
        leafServlet.doGet(stubRequest("/tls-certificate", "operator"), leafResp.proxy());
        assertEquals(HttpServletResponse.SC_OK, leafResp.status);
        assertEquals("attachment; filename=\"oscar-https-certificate.crt\"", leafResp.headers.get("Content-Disposition"));
        assertEquals("false", leafResp.headers.get("X-OSCAR-Cert-Is-CA"));
    }

    private static void runKeytool(String... args) throws Exception {
        String[] cmd = new String[args.length + 1];
        cmd[0] = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        System.arraycopy(args, 0, cmd, 1, args.length);
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = p.waitFor();
        assertEquals("keytool failed: " + output, 0, code);
    }

    private static X509Certificate stubCert(Instant notBefore, Instant notAfter, String subjectDn, String issuerDn) {
        return new X509Certificate() {
            @Override public void checkValidity() {}
            @Override public void checkValidity(Date date) {}
            @Override public int getVersion() { return 3; }
            @Override public BigInteger getSerialNumber() { return BigInteger.ONE; }
            @Override public Principal getIssuerDN() { return getIssuerX500Principal(); }
            @Override public Principal getSubjectDN() { return getSubjectX500Principal(); }
            @Override public X500Principal getSubjectX500Principal() { return new X500Principal(subjectDn); }
            @Override public X500Principal getIssuerX500Principal() { return new X500Principal(issuerDn); }
            @Override public Date getNotBefore() { return Date.from(notBefore); }
            @Override public Date getNotAfter() { return Date.from(notAfter); }
            @Override public byte[] getTBSCertificate() { return new byte[0]; }
            @Override public byte[] getSignature() { return new byte[0]; }
            @Override public String getSigAlgName() { return "SHA256withRSA"; }
            @Override public String getSigAlgOID() { return "1.2.840.113549.1.1.11"; }
            @Override public byte[] getSigAlgParams() { return null; }
            @Override public boolean[] getIssuerUniqueID() { return null; }
            @Override public boolean[] getSubjectUniqueID() { return null; }
            @Override public boolean[] getKeyUsage() { return null; }
            @Override public int getBasicConstraints() { return -1; }
            @Override public byte[] getEncoded() { return new byte[0]; }
            @Override public void verify(PublicKey key) {}
            @Override public void verify(PublicKey key, String sigProvider) {}
            @Override public String toString() { return subjectDn; }
            @Override public PublicKey getPublicKey() { return null; }
            @Override public boolean hasUnsupportedCriticalExtension() { return false; }
            @Override public Set<String> getCriticalExtensionOIDs() { return Set.of(); }
            @Override public Set<String> getNonCriticalExtensionOIDs() { return Set.of(); }
            @Override public byte[] getExtensionValue(String oid) { return null; }
        };
    }

    private static ISensorHub stubHub(Map<String, java.util.Collection<String>> userRoles) {
        ISecurityManager sm = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> {
                    if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1) {
                        String u = (String) args[0];
                        var roles = userRoles.get(u);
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
                                });
                    }
                    return null;
                });
        return (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> "getSecurityManager".equals(method.getName()) ? sm : null);
    }

    private static HttpServletRequest stubRequest(String pathInfo, String username) {
        return stubRequest(pathInfo, username, Map.of());
    }

    private static HttpServletRequest stubRequest(String pathInfo, String username, Map<String, String> params) {
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPathInfo" -> pathInfo;
                    case "getParameter" -> params.get(args[0]);
                    case "getRemoteUser" -> username;
                    case "getUserPrincipal" -> username == null ? null : (Principal) () -> username;
                    default -> null;
                });
    }

    private static final class ResponseCapture {
        int status = 200;
        String contentType;
        final Map<String, String> headers = new HashMap<>();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        HttpServletResponse proxy() {
            ServletOutputStream sos = new ServletOutputStream() {
                @Override public boolean isReady() { return true; }
                @Override public void setWriteListener(WriteListener writeListener) {}
                @Override public void write(int b) { out.write(b); }
            };
            return (HttpServletResponse) Proxy.newProxyInstance(
                    HttpServletResponse.class.getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setStatus" -> { status = (Integer) args[0]; yield null; }
                        case "setContentType" -> { contentType = (String) args[0]; yield null; }
                        case "setHeader" -> { headers.put((String) args[0], (String) args[1]); yield null; }
                        case "getOutputStream" -> sos;
                        default -> null;
                    });
        }

        String bodyUtf8() {
            return out.toString(StandardCharsets.UTF_8);
        }
    }
}
