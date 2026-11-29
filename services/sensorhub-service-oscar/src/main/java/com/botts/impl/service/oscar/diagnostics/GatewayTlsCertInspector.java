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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Inspects the public HTTPS gateway X.509 certificate mounted read-only at
 * {@code /run/secrets/tls_certificate.pem} (never reads private key material)
 * so operators receive proactive renewal alerts before a multi-year self-signed
 * or site-issued certificate expires.
 */
public final class GatewayTlsCertInspector {

    public static final Path DEFAULT_CERT_PATH = Path.of("/run/secrets/tls_certificate.pem");
    public static final String CERT_PATH_SYSPROP = "oscar.gateway.tls.cert.path";
    public static final String CERT_PATH_ENV = "OSCAR_GATEWAY_TLS_CERT_FILE";

    public static final long WARNING_DAYS_THRESHOLD = 60L;
    public static final long CRITICAL_DAYS_THRESHOLD = 14L;

    public static final String STATUS_OK = "OK";
    public static final String STATUS_WARNING = "WARNING";
    public static final String STATUS_CRITICAL = "CRITICAL";
    public static final String STATUS_EXPIRED = "EXPIRED";
    public static final String STATUS_UNAVAILABLE = "UNAVAILABLE";

    private static final long MAX_CERT_BYTES = 128L * 1024L;
    private static final Pattern PEM_CERT_BLOCK = Pattern.compile(
            "-----BEGIN CERTIFICATE-----[\\s\\S]*?-----END CERTIFICATE-----");

    public record TrustCertificateDownload(
            String pem,
            String filename,
            boolean isCa,
            String subject,
            String sha256Fingerprint,
            int chainLength
    ) {
    }

    public record GatewayTlsStatus(
            boolean available,
            String status,
            Long daysRemaining,
            String notBefore,
            String notAfter,
            String subject,
            String issuer,
            boolean selfSigned,
            boolean downloadAvailable,
            boolean trustCertificateIsCa,
            String trustCertificateSubject,
            String trustCertificateSha256,
            int chainLength
    ) {
        public GatewayTlsStatus(
                boolean available,
                String status,
                Long daysRemaining,
                String notBefore,
                String notAfter,
                String subject,
                String issuer,
                boolean selfSigned
        ) {
            this(available, status, daysRemaining, notBefore, notAfter, subject, issuer, selfSigned,
                    available, false, subject, null, available ? 1 : 0);
        }

        public static GatewayTlsStatus unavailable() {
            return new GatewayTlsStatus(false, STATUS_UNAVAILABLE, null, null, null, null, null, false,
                    false, false, null, null, 0);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("available", available);
            map.put("status", status);
            if (daysRemaining != null) {
                map.put("daysRemaining", daysRemaining);
            }
            if (notBefore != null) {
                map.put("notBefore", notBefore);
            }
            if (notAfter != null) {
                map.put("notAfter", notAfter);
            }
            if (subject != null) {
                map.put("subject", subject);
            }
            if (issuer != null) {
                map.put("issuer", issuer);
            }
            if (available) {
                map.put("selfSigned", selfSigned);
                map.put("downloadAvailable", downloadAvailable);
                map.put("trustCertificateIsCa", trustCertificateIsCa);
                if (trustCertificateSubject != null) {
                    map.put("trustCertificateSubject", trustCertificateSubject);
                }
                if (trustCertificateSha256 != null) {
                    map.put("trustCertificateSha256", trustCertificateSha256);
                }
                map.put("chainLength", chainLength);
            }
            return map;
        }
    }

    private final Path certPath;
    private final Clock clock;

    public GatewayTlsCertInspector() {
        this(resolveConfiguredCertPath(), Clock.systemUTC());
    }

    public GatewayTlsCertInspector(Path certPath, Clock clock) {
        this.certPath = certPath;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public static Path resolveConfiguredCertPath() {
        String sys = System.getProperty(CERT_PATH_SYSPROP);
        if (sys != null && !sys.isBlank()) {
            return Path.of(sys.trim());
        }
        String env = System.getenv(CERT_PATH_ENV);
        if (env != null && !env.isBlank()) {
            return Path.of(env.trim());
        }
        return DEFAULT_CERT_PATH;
    }

    private List<X509Certificate> readCertificateChain() {
        if (certPath == null) {
            return List.of();
        }
        try {
            if (!Files.isRegularFile(certPath, LinkOption.NOFOLLOW_LINKS) || !Files.isReadable(certPath)) {
                return List.of();
            }
            long size = Files.size(certPath);
            if (size <= 0L || size > MAX_CERT_BYTES) {
                return List.of();
            }
            byte[] raw = Files.readAllBytes(certPath);
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            String text = new String(raw, StandardCharsets.ISO_8859_1);
            Matcher m = PEM_CERT_BLOCK.matcher(text);
            List<X509Certificate> chain = new ArrayList<>();
            while (m.find()) {
                byte[] block = m.group().getBytes(StandardCharsets.US_ASCII);
                try (InputStream in = new ByteArrayInputStream(block)) {
                    Certificate parsed = factory.generateCertificate(in);
                    if (parsed instanceof X509Certificate x509) {
                        chain.add(x509);
                    }
                }
            }
            if (!chain.isEmpty()) {
                return chain;
            }
            // Fallback for DER-encoded binary X.509 certificate
            try (InputStream in = new ByteArrayInputStream(raw)) {
                Collection<? extends Certificate> parsed = factory.generateCertificates(in);
                if (parsed == null || parsed.isEmpty()) {
                    return List.of();
                }
                for (Certificate c : parsed) {
                    if (c instanceof X509Certificate x509) {
                        chain.add(x509);
                    }
                }
                return chain;
            }
        } catch (Exception ignored) {
            return List.of();
        }
    }

    public GatewayTlsStatus inspect() {
        List<X509Certificate> chain = readCertificateChain();
        if (chain.isEmpty()) {
            return GatewayTlsStatus.unavailable();
        }
        return evaluateCertificateChain(chain, clock.instant());
    }

    /**
     * Extracts public PEM certificate bytes safe for client device trust import
     * (re-encoded strictly from parsed X.509 DER bytes so private-key or non-cert
     * material can never be returned).
     *
     * @param fullChain when {@code true}, returns the complete public certificate
     *                  chain; when {@code false}, returns the recommended Root CA
     *                  certificate (if present in the chain) or the leaf server cert.
     */
    public Optional<TrustCertificateDownload> exportTrustCertificate(boolean fullChain) {
        List<X509Certificate> chain = readCertificateChain();
        if (chain.isEmpty()) {
            return Optional.empty();
        }
        X509Certificate trustCert = selectTrustCertificate(chain);
        boolean isCa = isCaCertificate(trustCert);
        String sha256 = sha256Fingerprint(trustCert);
        String trustSubject = trustCert.getSubjectX500Principal() != null
                ? trustCert.getSubjectX500Principal().getName()
                : "";
        try {
            StringBuilder pem = new StringBuilder();
            if (fullChain) {
                for (X509Certificate c : chain) {
                    appendPem(pem, c);
                }
            } else {
                appendPem(pem, trustCert);
            }
            String filename = fullChain
                    ? "oscar-https-chain.crt"
                    : (isCa ? "oscar-ca-certificate.crt" : "oscar-https-certificate.crt");
            return Optional.of(new TrustCertificateDownload(
                    pem.toString(), filename, isCa, trustSubject, sha256, chain.size()));
        } catch (CertificateEncodingException ignored) {
            return Optional.empty();
        }
    }

    public static GatewayTlsStatus evaluateCertificate(X509Certificate cert, Instant now) {
        if (cert == null) {
            return GatewayTlsStatus.unavailable();
        }
        return evaluateCertificateChain(List.of(cert), now);
    }

    public static GatewayTlsStatus evaluateCertificateChain(List<X509Certificate> chain, Instant now) {
        if (chain == null || chain.isEmpty()) {
            return GatewayTlsStatus.unavailable();
        }
        X509Certificate cert = chain.get(0);
        if (cert == null || cert.getNotAfter() == null) {
            return GatewayTlsStatus.unavailable();
        }
        Instant effectiveNow = now != null ? now : Instant.now();
        Instant notBefore = cert.getNotBefore() != null ? cert.getNotBefore().toInstant() : null;
        Instant notAfter = cert.getNotAfter().toInstant();

        long secondsRemaining = Duration.between(effectiveNow, notAfter).getSeconds();
        long daysRemaining = secondsRemaining <= 0L
                ? Math.floorDiv(secondsRemaining, 86_400L)
                : secondsRemaining / 86_400L;

        String status;
        if (secondsRemaining <= 0L) {
            status = STATUS_EXPIRED;
        } else if (daysRemaining < CRITICAL_DAYS_THRESHOLD) {
            status = STATUS_CRITICAL;
        } else if (daysRemaining < WARNING_DAYS_THRESHOLD) {
            status = STATUS_WARNING;
        } else {
            status = STATUS_OK;
        }

        String subject = cert.getSubjectX500Principal() != null ? cert.getSubjectX500Principal().getName() : "";
        String issuer = cert.getIssuerX500Principal() != null ? cert.getIssuerX500Principal().getName() : "";
        boolean selfSigned = !subject.isEmpty() && subject.equals(issuer);

        X509Certificate trustCert = selectTrustCertificate(chain);
        boolean trustIsCa = isCaCertificate(trustCert);
        String trustSubject = trustCert.getSubjectX500Principal() != null
                ? trustCert.getSubjectX500Principal().getName()
                : subject;
        String trustSha256 = sha256Fingerprint(trustCert);

        return new GatewayTlsStatus(
                true,
                status,
                daysRemaining,
                notBefore != null ? notBefore.toString() : null,
                notAfter.toString(),
                subject,
                issuer,
                selfSigned,
                true,
                trustIsCa,
                trustSubject,
                trustSha256,
                chain.size());
    }

    public static X509Certificate selectTrustCertificate(List<X509Certificate> chain) {
        X509Certificate rootCa = null;
        for (X509Certificate c : chain) {
            if (isCaCertificate(c)) {
                rootCa = c;
            }
        }
        return rootCa != null ? rootCa : chain.get(0);
    }

    public static boolean isCaCertificate(X509Certificate cert) {
        return cert != null && cert.getBasicConstraints() >= 0;
    }

    public static String sha256Fingerprint(X509Certificate cert) {
        if (cert == null) {
            return null;
        }
        try {
            byte[] der = cert.getEncoded();
            if (der == null || der.length == 0) {
                return null;
            }
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(der);
            StringBuilder sb = new StringBuilder(digest.length * 3);
            for (int i = 0; i < digest.length; i++) {
                if (i > 0) {
                    sb.append(':');
                }
                sb.append(String.format("%02X", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void appendPem(StringBuilder sb, X509Certificate cert) throws CertificateEncodingException {
        Base64.Encoder encoder = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII));
        sb.append("-----BEGIN CERTIFICATE-----\n");
        sb.append(encoder.encodeToString(cert.getEncoded()));
        sb.append("\n-----END CERTIFICATE-----\n");
    }
}
