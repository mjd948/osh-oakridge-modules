package org.sensorhub.impl.utils.rad;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.impl.utils.rad.eml.EmlArchiveExtractor;
import org.sensorhub.impl.utils.rad.eml.EmlLoadedRuntime;
import org.sensorhub.impl.utils.rad.eml.EmlRuntimeStatus;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSigner;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class N42ValidationAndEmlSupplyChainTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @After
    public void clearSystemProperties() {
        System.clearProperty(EmlLoadedRuntime.PROP_EML_ALLOWED_SHA256);
        System.clearProperty(EmlLoadedRuntime.PROP_ALLOWED_EXTENSION_SHA256);
        System.clearProperty(EmlLoadedRuntime.PROP_EML_SIGNING_PUBKEY);
        System.clearProperty(EmlLoadedRuntime.PROP_DISABLE_UNSIGNED_JARS);
        System.clearProperty(EmlLoadedRuntime.PROP_EML_TRUSTED_CERT_SHA256);
    }

    @Test
    public void validateN42XmlAcceptsValidN42AndRejectsXxeHtmlMalformedAndDeepNesting() {
        String valid2012 = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<RadInstrumentData xmlns=\"http://physics.nist.gov/N42/2011/N42\"><Remark>ok</Remark></RadInstrumentData>";
        RADHelper.validateN42Xml(valid2012.getBytes(StandardCharsets.UTF_8));

        // UTF-8 BOM + N42-2006 root
        byte[] bom = new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] body2006 = "<N42InstrumentData><Measurement/></N42InstrumentData>".getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[bom.length + body2006.length];
        System.arraycopy(bom, 0, withBom, 0, bom.length);
        System.arraycopy(body2006, 0, withBom, bom.length, body2006.length);
        RADHelper.validateN42Xml(withBom);

        // XXE / DOCTYPE must be rejected before persistence
        String xxe = "<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>\n"
                + "<RadInstrumentData><Remark>&xxe;</Remark></RadInstrumentData>";
        assertThrows(IllegalArgumentException.class,
                () -> RADHelper.validateN42Xml(xxe.getBytes(StandardCharsets.UTF_8)));

        // Non-N42 root element (HTML/SVG polyglot) must be rejected
        String svgPolyglot = "<svg xmlns=\"http://www.w3.org/2000/svg\"><!-- <RadInstrumentData> --><script>alert(1)</script></svg>";
        assertThrows(IllegalArgumentException.class,
                () -> RADHelper.validateN42Xml(svgPolyglot.getBytes(StandardCharsets.UTF_8)));

        // Truncated / malformed XML must be rejected
        String truncated = "<RadInstrumentData><Remark>unclosed";
        assertThrows(IllegalArgumentException.class,
                () -> RADHelper.validateN42Xml(truncated.getBytes(StandardCharsets.UTF_8)));

        // Excessive XML nesting (> 64) must be rejected
        StringBuilder deep = new StringBuilder("<RadInstrumentData>");
        for (int i = 0; i < 70; i++) deep.append("<a>");
        deep.append("x");
        for (int i = 0; i < 70; i++) deep.append("</a>");
        deep.append("</RadInstrumentData>");
        assertThrows(IllegalArgumentException.class,
                () -> RADHelper.validateN42Xml(deep.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void validateSpectroscopicXmlAcceptsRadSamplerDataAndEnforcesSameSecurityGuards() {
        String sycloneXml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<RadSamplerData xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\">"
                + "<PileUpRejectionOn>true</PileUpRejectionOn><Neutrons>1</Neutrons>"
                + "</RadSamplerData>";
        // Secondary inspection / WebID accepts RadComm Syclone <RadSamplerData>
        RADHelper.validateSpectroscopicXml(sycloneXml.getBytes(StandardCharsets.UTF_8));
        // Strict phone-ingest validateN42Xml still rejects non-N42 roots
        assertThrows(IllegalArgumentException.class,
                () -> RADHelper.validateN42Xml(sycloneXml.getBytes(StandardCharsets.UTF_8)));

        // XXE / DOCTYPE inside <RadSamplerData> must still fail closed
        String sycloneXxe = "<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>\n"
                + "<RadSamplerData><Note>&xxe;</Note></RadSamplerData>";
        assertThrows(IllegalArgumentException.class,
                () -> RADHelper.validateSpectroscopicXml(sycloneXxe.getBytes(StandardCharsets.UTF_8)));

        // Arbitrary HTML/SVG roots must still fail closed
        String htmlPayload = "<html><body><script>alert(1)</script></body></html>";
        assertThrows(IllegalArgumentException.class,
                () -> RADHelper.validateSpectroscopicXml(htmlPayload.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void emlSupplyChainPolicyEnforcesSha256AllowlistAndEd25519Signatures() throws Exception {
        Path archive = tmp.newFile("custom-eml.zip").toPath();
        byte[] payload = "fake-eml-archive-bytes-v4520".getBytes(StandardCharsets.UTF_8);
        Files.write(archive, payload);
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));

        // 1. Default mode: audit-only
        assertEquals(EmlRuntimeStatus.MODE_AUDIT_ONLY,
                EmlLoadedRuntime.verifyEmlArchiveSupplyChainPolicy(archive, "custom-eml.zip", sha256));

        // 2. SHA-256 allowlist enforcement
        System.setProperty(EmlLoadedRuntime.PROP_EML_ALLOWED_SHA256,
                "0000000000000000000000000000000000000000000000000000000000000000");
        assertThrows(SecurityException.class,
                () -> EmlLoadedRuntime.verifyEmlArchiveSupplyChainPolicy(archive, "custom-eml.zip", sha256));

        System.setProperty(EmlLoadedRuntime.PROP_EML_ALLOWED_SHA256, sha256);
        assertEquals(EmlRuntimeStatus.MODE_SHA256_ALLOWLIST,
                EmlLoadedRuntime.verifyEmlArchiveSupplyChainPolicy(archive, "custom-eml.zip", sha256));
        System.clearProperty(EmlLoadedRuntime.PROP_EML_ALLOWED_SHA256);

        // 3. Detached Ed25519 signature verification
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        KeyPair kp = kpg.generateKeyPair();
        String pem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(kp.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
        Path pubKeyFile = tmp.newFile("eml-pubkey.pem").toPath();
        Files.writeString(pubKeyFile, pem, StandardCharsets.UTF_8);
        System.setProperty(EmlLoadedRuntime.PROP_EML_SIGNING_PUBKEY, pubKeyFile.toString());

        // Missing .sig file fails closed
        assertThrows(SecurityException.class,
                () -> EmlLoadedRuntime.verifyEmlArchiveSupplyChainPolicy(archive, "custom-eml.zip", sha256));

        // Valid detached Ed25519 signature succeeds
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(kp.getPrivate());
        signer.update(payload);
        byte[] sigBytes = signer.sign();
        Path sigFile = archive.resolveSibling(archive.getFileName().toString() + ".sig");
        Files.writeString(sigFile, Base64.getEncoder().encodeToString(sigBytes), StandardCharsets.UTF_8);
        assertEquals(EmlRuntimeStatus.MODE_ED25519_SIGNED,
                EmlLoadedRuntime.verifyEmlArchiveSupplyChainPolicy(archive, "custom-eml.zip", sha256));

        // Tampered archive bytes fail closed
        Files.write(archive, "tampered-eml-archive-bytes".getBytes(StandardCharsets.UTF_8));
        assertThrows(SecurityException.class,
                () -> EmlLoadedRuntime.verifyEmlArchiveSupplyChainPolicy(archive, "custom-eml.zip", null));
    }

    @Test
    public void xmlPreScanRejectsDoctypeAndEntityAcrossUtf8MixedCasePaddingAndUtf16() throws Exception {
        byte[] validUtf8 = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><vm250Analysis><model/></vm250Analysis>"
                .getBytes(StandardCharsets.UTF_8);
        EmlArchiveExtractor.rejectXmlEntityDeclarations(validUtf8, "vm250Analysis.xml");

        byte[] validUtf16Le = ("<?xml version=\"1.0\" encoding=\"UTF-16LE\"?><laneDatabase/>")
                .getBytes(StandardCharsets.UTF_16LE);
        byte[] bomLe = new byte[]{(byte) 0xFF, (byte) 0xFE};
        byte[] validUtf16WithBom = new byte[bomLe.length + validUtf16Le.length];
        System.arraycopy(bomLe, 0, validUtf16WithBom, 0, bomLe.length);
        System.arraycopy(validUtf16Le, 0, validUtf16WithBom, bomLe.length, validUtf16Le.length);
        EmlArchiveExtractor.rejectXmlEntityDeclarations(validUtf16WithBom, "vm250LaneDatabase.xml");

        // Mixed-case DOCTYPE after > 16KB of comment padding must still be rejected
        String padded = "<!-- " + "a".repeat(20_000) + " -->\n<!dOcTyPe foo SYSTEM \"http://127.0.0.1/\"><root/>";
        assertThrows(IOException.class,
                () -> EmlArchiveExtractor.rejectXmlEntityDeclarations(padded.getBytes(StandardCharsets.UTF_8), "padded.xml"));

        // Whitespace between <! and ENTITY must be rejected
        String spacedEntity = "<!  ENTITY secret SYSTEM \"file:///etc/passwd\"><root/>";
        assertThrows(IOException.class,
                () -> EmlArchiveExtractor.rejectXmlEntityDeclarations(spacedEntity.getBytes(StandardCharsets.UTF_8), "entity.xml"));

        // UTF-16LE with BOM containing DOCTYPE must be rejected
        byte[] evilUtf16Body = "<?xml version=\"1.0\"?><!DOCTYPE x><vm250Analysis/>".getBytes(StandardCharsets.UTF_16LE);
        byte[] evilUtf16Bom = new byte[bomLe.length + evilUtf16Body.length];
        System.arraycopy(bomLe, 0, evilUtf16Bom, 0, bomLe.length);
        System.arraycopy(evilUtf16Body, 0, evilUtf16Bom, bomLe.length, evilUtf16Body.length);
        assertThrows(IOException.class,
                () -> EmlArchiveExtractor.rejectXmlEntityDeclarations(evilUtf16Bom, "utf16-bom.xml"));

        // BOM-less UTF-16LE containing ENTITY must also be rejected
        byte[] evilBomlessUtf16 = "<?xml version=\"1.0\"?><!ENTITY x SYSTEM \"file:///etc/hosts\"><root/>"
                .getBytes(StandardCharsets.UTF_16LE);
        assertThrows(IOException.class,
                () -> EmlArchiveExtractor.rejectXmlEntityDeclarations(evilBomlessUtf16, "utf16-bomless.xml"));
    }

    @Test
    public void jarSignerPolicyRejectsUnpinnedSelfSignedJarsAndAcceptsPinnedCertFingerprints() throws Exception {
        Path unsignedJar = tmp.newFile("unsigned-ext.jar").toPath();
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(unsignedJar))) {
            zos.putNextEntry(new ZipEntry("example/Dummy.class"));
            zos.write(new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
            zos.closeEntry();
        }

        // Unsigned JAR rejected when unsigned extensions are disabled
        System.setProperty(EmlLoadedRuntime.PROP_DISABLE_UNSIGNED_JARS, "true");
        assertThrows(SecurityException.class,
                () -> EmlLoadedRuntime.verifyJarExtensionPolicy(List.of(unsignedJar), "unsigned-ext.jar", null));

        // Build a self-signed JAR using the JDK's keytool + jarsigner
        Path signedJar = tmp.newFile("self-signed-ext.jar").toPath();
        Files.copy(unsignedJar, signedJar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Path keystore = tmp.getRoot().toPath().resolve("test-signer.p12");
        String javaBin = Path.of(System.getProperty("java.home"), "bin").toString();
        runJdkTool(Path.of(javaBin, "keytool").toString(),
                "-genkeypair", "-alias", "exttest", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "30", "-storetype", "PKCS12",
                "-keystore", keystore.toString(),
                "-storepass", "changeit", "-keypass", "changeit",
                "-dname", "CN=OSCAR Test Signer, O=ORNL");
        runJdkTool(Path.of(javaBin, "jarsigner").toString(),
                "-keystore", keystore.toString(),
                "-storepass", "changeit", "-keypass", "changeit",
                signedJar.toString(), "exttest");

        // Extract both the X.509 DER SHA-256 and SPKI SHA-256 from the signed JAR
        X509Certificate signerCert = extractFirstSignerCert(signedJar);
        assertNotNull("Signed JAR must carry an X.509 code signer certificate", signerCert);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        String certDerSha256 = HexFormat.of().formatHex(md.digest(signerCert.getEncoded()));
        md.reset();
        String certSpkiSha256 = HexFormat.of().formatHex(md.digest(signerCert.getPublicKey().getEncoded()));

        // Arbitrary self-signed JAR MUST fail closed when disableUnsigned=true and no trust anchor is pinned
        assertThrows(SecurityException.class,
                () -> EmlLoadedRuntime.verifyJarExtensionPolicy(List.of(signedJar), "self-signed-ext.jar", null));

        // Mismatched certificate fingerprint MUST fail closed
        System.setProperty(EmlLoadedRuntime.PROP_EML_TRUSTED_CERT_SHA256,
                "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff");
        assertThrows(SecurityException.class,
                () -> EmlLoadedRuntime.verifyJarExtensionPolicy(List.of(signedJar), "self-signed-ext.jar", null));

        // Unsigned JAR MUST still fail closed even when trusted cert fingerprint is configured
        System.setProperty(EmlLoadedRuntime.PROP_EML_TRUSTED_CERT_SHA256, certDerSha256);
        assertThrows(SecurityException.class,
                () -> EmlLoadedRuntime.verifyJarExtensionPolicy(List.of(unsignedJar), "unsigned-ext.jar", null));

        // Signed JAR matching pinned X.509 certificate DER SHA-256 MUST pass
        EmlLoadedRuntime.verifyJarExtensionPolicy(List.of(signedJar), "self-signed-ext.jar", null);

        // Signed JAR matching pinned SPKI SHA-256 MUST also pass
        System.setProperty(EmlLoadedRuntime.PROP_EML_TRUSTED_CERT_SHA256, certSpkiSha256);
        EmlLoadedRuntime.verifyJarExtensionPolicy(List.of(signedJar), "self-signed-ext.jar", null);
    }

    private static void runJdkTool(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rc = p.waitFor();
        assertEquals("JDK tool failed (" + String.join(" ", cmd) + "): " + out, 0, rc);
    }

    private static X509Certificate extractFirstSignerCert(Path jarPath) throws Exception {
        byte[] buf = new byte[4096];
        try (JarFile jf = new JarFile(jarPath.toFile(), true)) {
            Enumeration<JarEntry> entries = jf.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                try (InputStream is = jf.getInputStream(entry)) {
                    while (is.read(buf) >= 0) {
                        // verify digests
                    }
                }
                CodeSigner[] signers = entry.getCodeSigners();
                if (signers != null) {
                    for (CodeSigner cs : signers) {
                        for (Certificate c : cs.getSignerCertPath().getCertificates()) {
                            if (c instanceof X509Certificate x509) {
                                return x509;
                            }
                        }
                    }
                }
            }
        }
        return null;
    }
}
