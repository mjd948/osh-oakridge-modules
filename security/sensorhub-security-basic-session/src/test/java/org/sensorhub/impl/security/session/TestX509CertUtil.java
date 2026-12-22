/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package org.sensorhub.impl.security.session;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.List;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * Pure-Java ASN.1 DER X.509 v3 certificate generator for unit tests (ECDSA P-256).
 * Avoids external {@code openssl}/{@code keytool} subprocesses so tests run identically
 * on Linux, macOS, and Windows with dynamic validity windows.
 */
final class TestX509CertUtil {

    private static final DateTimeFormatter UTC_TIME_FMT =
            DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'").withZone(ZoneOffset.UTC);

    // OIDs in DER value bytes (without tag/len)
    private static final byte[] OID_ECDSA_SHA256 = {0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 0x04, 0x03, 0x02};
    private static final byte[] OID_CN = {0x55, 0x04, 0x03};
    private static final byte[] OID_ORG = {0x55, 0x04, 0x0a};
    private static final byte[] OID_BASIC_CONSTRAINTS = {0x55, 0x1d, 0x13};
    private static final byte[] OID_KEY_USAGE = {0x55, 0x1d, 0x0f};
    private static final byte[] OID_SAN = {0x55, 0x1d, 0x11};

    private static final SecureRandom RNG = new SecureRandom();

    private TestX509CertUtil() {
    }

    static KeyPair generateEcKeyPair() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        return kpg.generateKeyPair();
    }

    static X509Certificate issueCert(
            String issuerCn,
            String issuerOrg,
            PrivateKey issuerKey,
            String subjectCn,
            String subjectOrg,
            PublicKey subjectPubKey,
            boolean isCa,
            List<String> sanDnsNames,
            List<byte[]> sanIps,
            Instant notBefore,
            Instant notAfter) throws Exception {
        byte[] serial = derInteger(new BigInteger(63, RNG).abs().add(BigInteger.ONE));
        byte[] algId = derSequence(derOid(OID_ECDSA_SHA256));
        byte[] issuerName = derName(issuerCn, issuerOrg);
        byte[] subjectName = derName(subjectCn, subjectOrg);
        byte[] validity = derSequence(derUtcTime(notBefore), derUtcTime(notAfter));
        byte[] spki = subjectPubKey.getEncoded();

        ByteArrayOutputStream exts = new ByteArrayOutputStream();
        // BasicConstraints (critical)
        byte[] bcVal = isCa
                ? derSequence(new byte[]{0x01, 0x01, (byte) 0xff})
                : derSequence();
        exts.write(derExtension(OID_BASIC_CONSTRAINTS, true, bcVal));

        // KeyUsage (critical): CA -> keyCertSign|cRLSign (0x06, 1 unused bit); Leaf -> digitalSignature (0x80, 7 unused bits)
        byte[] kuVal = isCa
                ? new byte[]{0x03, 0x02, 0x01, 0x06}
                : new byte[]{0x03, 0x02, 0x07, (byte) 0x80};
        exts.write(derExtension(OID_KEY_USAGE, true, kuVal));

        // SubjectAltName (non-critical)
        if ((sanDnsNames != null && !sanDnsNames.isEmpty()) || (sanIps != null && !sanIps.isEmpty())) {
            ByteArrayOutputStream sanEntries = new ByteArrayOutputStream();
            if (sanDnsNames != null) {
                for (String dns : sanDnsNames) {
                    sanEntries.write(derTag(0x82, dns.getBytes(StandardCharsets.US_ASCII)));
                }
            }
            if (sanIps != null) {
                for (byte[] ip : sanIps) {
                    sanEntries.write(derTag(0x87, ip));
                }
            }
            exts.write(derExtension(OID_SAN, false, derTag(0x30, sanEntries.toByteArray())));
        }

        byte[] tbs = derSequence(
                derTag(0xa0, derInteger(BigInteger.TWO)), // version v3 (2)
                serial,
                algId,
                issuerName,
                validity,
                subjectName,
                spki,
                derTag(0xa3, derTag(0x30, exts.toByteArray()))
        );

        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(issuerKey);
        sig.update(tbs);
        byte[] sigBytes = sig.sign();

        byte[] certDer = derSequence(tbs, algId, derBitString(sigBytes));
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        return (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(certDer));
    }

    static String toPem(X509Certificate cert) throws Exception {
        return "-----BEGIN CERTIFICATE-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                        .encodeToString(cert.getEncoded())
                + "\n-----END CERTIFICATE-----\n";
    }

    static SSLContext serverSslContext(PrivateKey leafKey, X509Certificate... chain) throws Exception {
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        ks.setKeyEntry("server", leafKey, "changeit".toCharArray(), chain);
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "changeit".toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, RNG);
        return ctx;
    }

    private static byte[] derName(String cn, String org) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (org != null && !org.isEmpty()) {
            out.writeBytes(derSet(derSequence(derOid(OID_ORG), derUtf8(org))));
        }
        if (cn != null && !cn.isEmpty()) {
            out.writeBytes(derSet(derSequence(derOid(OID_CN), derUtf8(cn))));
        }
        return derTag(0x30, out.toByteArray());
    }

    private static byte[] derExtension(byte[] oid, boolean critical, byte[] valueDer) {
        if (critical) {
            return derSequence(derOid(oid), new byte[]{0x01, 0x01, (byte) 0xff}, derOctetString(valueDer));
        }
        return derSequence(derOid(oid), derOctetString(valueDer));
    }

    private static byte[] derSequence(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.writeBytes(p);
        }
        return derTag(0x30, out.toByteArray());
    }

    private static byte[] derSet(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.writeBytes(p);
        }
        return derTag(0x31, out.toByteArray());
    }

    private static byte[] derOid(byte[] oidBytes) {
        return derTag(0x06, oidBytes);
    }

    private static byte[] derUtf8(String s) {
        return derTag(0x0c, s.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] derUtcTime(Instant instant) {
        return derTag(0x17, UTC_TIME_FMT.format(instant).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] derInteger(BigInteger value) {
        return derTag(0x02, value.toByteArray());
    }

    private static byte[] derOctetString(byte[] content) {
        return derTag(0x04, content);
    }

    private static byte[] derBitString(byte[] content) {
        byte[] body = new byte[content.length + 1];
        body[0] = 0; // 0 unused bits
        System.arraycopy(content, 0, body, 1, content.length);
        return derTag(0x03, body);
    }

    private static byte[] derTag(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(content.length + 6);
        out.write(tag);
        int len = content.length;
        if (len < 128) {
            out.write(len);
        } else if (len < 256) {
            out.write(0x81);
            out.write(len);
        } else if (len < 65536) {
            out.write(0x82);
            out.write((len >>> 8) & 0xff);
            out.write(len & 0xff);
        } else {
            out.write(0x83);
            out.write((len >>> 16) & 0xff);
            out.write((len >>> 8) & 0xff);
            out.write(len & 0xff);
        }
        out.writeBytes(content);
        return out.toByteArray();
    }
}
