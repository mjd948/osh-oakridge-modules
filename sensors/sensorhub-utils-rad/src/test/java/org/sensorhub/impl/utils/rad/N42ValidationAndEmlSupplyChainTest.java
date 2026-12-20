package org.sensorhub.impl.utils.rad;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.impl.utils.rad.eml.EmlLoadedRuntime;
import org.sensorhub.impl.utils.rad.eml.EmlRuntimeStatus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.Base64;
import java.util.HexFormat;

import static org.junit.Assert.*;

public class N42ValidationAndEmlSupplyChainTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @After
    public void clearSystemProperties() {
        System.clearProperty(EmlLoadedRuntime.PROP_EML_ALLOWED_SHA256);
        System.clearProperty(EmlLoadedRuntime.PROP_ALLOWED_EXTENSION_SHA256);
        System.clearProperty(EmlLoadedRuntime.PROP_EML_SIGNING_PUBKEY);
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
}
