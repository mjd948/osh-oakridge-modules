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

package org.sensorhub.impl.utils.rad;

import com.botts.impl.utils.n42.RadInstrumentDataType;
import com.botts.impl.utils.n42.RadInstrumentInformationType;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.impl.utils.rad.eml.EmlLoadedRuntime;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class RadHelperXxeAndExtensionPolicyTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @After
    public void clearPolicyProperties() {
        System.clearProperty(EmlLoadedRuntime.PROP_DISABLE_UNSIGNED_JARS);
        System.clearProperty(EmlLoadedRuntime.PROP_ALLOW_UNSIGNED_EXTENSIONS);
        System.clearProperty(EmlLoadedRuntime.PROP_ALLOWED_EXTENSION_SHA256);
    }

    @Test
    public void c3ValidN42XmlParsesIdenticallyWhileXxePayloadFailsClosed() throws Exception {
        RADHelper helper = new RADHelper();

        // 1. Valid ANSI N42.42 document parses cleanly
        String validN42 = """
                <?xml version="1.0" encoding="UTF-8"?>
                <RadInstrumentData xmlns="http://physics.nist.gov/N42/2011/N42">
                  <RadInstrumentInformation id="RadInst-1">
                    <RadInstrumentManufacturerName>ORNL-Test</RadInstrumentManufacturerName>
                    <RadInstrumentIdentifier>SN-4201</RadInstrumentIdentifier>
                    <RadInstrumentModelName>SpecPro-1</RadInstrumentModelName>
                    <RadInstrumentClassCode>Radionuclide Identifier</RadInstrumentClassCode>
                  </RadInstrumentInformation>
                </RadInstrumentData>
                """;
        RadInstrumentDataType validParsed = helper.getRadInstrumentData(validN42);
        assertNotNull(validParsed);
        RadInstrumentInformationType info = validParsed.getRadInstrumentInformation();
        assertNotNull("Valid N42 RadInstrumentInformation must parse", info);
        assertEquals("ORNL-Test", info.getRadInstrumentManufacturerName());
        assertEquals("SN-4201", info.getRadInstrumentIdentifier());
        assertEquals("SpecPro-1", info.getRadInstrumentModelName());

        // 2. XXE payload attempting to exfiltrate a local file via <!DOCTYPE ... <!ENTITY xxe SYSTEM "file:///...">>
        Path secretFile = tempFolder.newFile("xxe-secret.txt").toPath();
        Files.writeString(secretFile, "TOP_SECRET_CANARY_987654321", StandardCharsets.UTF_8);

        String xxeN42 = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE RadInstrumentData [
                  <!ENTITY xxe SYSTEM "%s">
                ]>
                <RadInstrumentData xmlns="http://physics.nist.gov/N42/2011/N42">
                  <RadInstrumentInformation id="RadInst-1">
                    <RadInstrumentManufacturerName>&xxe;</RadInstrumentManufacturerName>
                    <RadInstrumentIdentifier>SN-XXE</RadInstrumentIdentifier>
                    <RadInstrumentModelName>Exploit</RadInstrumentModelName>
                    <RadInstrumentClassCode>Radionuclide Identifier</RadInstrumentClassCode>
                  </RadInstrumentInformation>
                </RadInstrumentData>
                """.formatted(secretFile.toUri().toString());

        RadInstrumentDataType xxeParsed = helper.getRadInstrumentData(xxeN42);
        assertNotNull(xxeParsed);
        assertNull("XXE DOCTYPE N42 payload must fail closed without parsing instrument info",
                xxeParsed.getRadInstrumentInformation());
    }

    @Test
    public void h10ExtensionJarPolicySupportsKillSwitchAndSha256Allowlist() throws Exception {
        Path jarPath = tempFolder.newFile("unsigned-test-plugin.jar").toPath();
        try (OutputStream fos = Files.newOutputStream(jarPath);
             JarOutputStream jos = new JarOutputStream(fos)) {
            jos.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
            jos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
            jos.putNextEntry(new JarEntry("com/example/Dummy.class"));
            jos.write(new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
            jos.closeEntry();
        }
        String jarSha = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jarPath)));

        // Default allows unsigned JAR (for backwards compatibility with unsigned ERNIE/EML plugins)
        assertFalse(EmlLoadedRuntime.isUnsignedJarExtensionsDisabled());
        EmlLoadedRuntime.verifyJarExtensionPolicy(List.of(jarPath), "unsigned-test-plugin.jar", jarSha);

        // Kill-switch blocks unsigned JAR
        System.setProperty(EmlLoadedRuntime.PROP_DISABLE_UNSIGNED_JARS, "true");
        assertTrue(EmlLoadedRuntime.isUnsignedJarExtensionsDisabled());
        try {
            EmlLoadedRuntime.verifyJarExtensionPolicy(List.of(jarPath), "unsigned-test-plugin.jar", jarSha);
            fail("Expected SecurityException when unsigned JARs are disabled");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().contains("disabled"));
        }

        // Pinning the exact SHA-256 in allowlist permits the pinned JAR even with kill-switch on
        System.setProperty(EmlLoadedRuntime.PROP_ALLOWED_EXTENSION_SHA256, jarSha);
        EmlLoadedRuntime.verifyJarExtensionPolicy(List.of(jarPath), "unsigned-test-plugin.jar", jarSha);

        // Non-matching allowlist rejects JAR even when kill-switch is off
        System.clearProperty(EmlLoadedRuntime.PROP_DISABLE_UNSIGNED_JARS);
        System.setProperty(EmlLoadedRuntime.PROP_ALLOWED_EXTENSION_SHA256,
                "0000000000000000000000000000000000000000000000000000000000000000");
        try {
            EmlLoadedRuntime.verifyJarExtensionPolicy(List.of(jarPath), "unsigned-test-plugin.jar", jarSha);
            fail("Expected SecurityException for non-allowlisted SHA-256");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().contains("allowlist"));
        }
    }

    @Test
    public void tarGzArtifactContainingBytecodeEnforcesJarExtensionPolicy() throws Exception {
        Path tgzPath = tempFolder.newFile("extension-bundle.tar.gz").toPath();
        byte[] classBytes = new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE};
        byte[] header = new byte[512];
        byte[] name = "lib/CustomPlugin.class".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(name, 0, header, 0, name.length);
        System.arraycopy("0000644\0".getBytes(StandardCharsets.US_ASCII), 0, header, 100, 8);
        System.arraycopy("0000000\0".getBytes(StandardCharsets.US_ASCII), 0, header, 108, 8);
        System.arraycopy("0000000\0".getBytes(StandardCharsets.US_ASCII), 0, header, 116, 8);
        System.arraycopy(String.format("%011o\0", classBytes.length).getBytes(StandardCharsets.US_ASCII), 0, header, 124, 12);
        System.arraycopy("00000000000\0".getBytes(StandardCharsets.US_ASCII), 0, header, 136, 12);
        for (int i = 148; i < 156; i++) header[i] = ' ';
        header[156] = '0';
        System.arraycopy("ustar\0".getBytes(StandardCharsets.US_ASCII), 0, header, 257, 6);
        System.arraycopy("00".getBytes(StandardCharsets.US_ASCII), 0, header, 263, 2);
        int sum = 0;
        for (byte b : header) sum += (b & 0xFF);
        System.arraycopy(String.format("%06o\0 ", sum).getBytes(StandardCharsets.US_ASCII), 0, header, 148, 8);

        try (var gos = new java.util.zip.GZIPOutputStream(Files.newOutputStream(tgzPath))) {
            gos.write(header);
            gos.write(classBytes);
            gos.write(new byte[512 - classBytes.length]);
            gos.write(new byte[1024]);
        }

        System.setProperty(EmlLoadedRuntime.PROP_DISABLE_UNSIGNED_JARS, "true");
        try {
            EmlLoadedRuntime.enforceUploadedArtifactJarPolicy("extension-bundle.tar.gz", tgzPath);
            fail("Expected SecurityException for unsigned .tar.gz containing .class bytecode");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().contains("bytecode"));
        }
    }

    @Test
    public void n42CountedZeroesExpansionEnforcesCumulativeChannelCap() {
        com.botts.impl.utils.n42.ChannelDataType cd =
                new com.botts.impl.utils.n42.ChannelDataType();
        cd.setCompressionCode(com.botts.impl.utils.n42.CompressionCodeSimpleType.COUNTED_ZEROES);
        for (int i = 0; i < 20; i++) {
            cd.getValue().add(0.0);
            cd.getValue().add(65536.0);
        }
        List<Double> expanded = org.sensorhub.impl.utils.rad.output.N42Output.expandChannelData(cd);
        assertEquals(org.sensorhub.impl.utils.rad.output.N42Output.MAX_EXPANDED_CHANNELS, expanded.size());
    }
}
