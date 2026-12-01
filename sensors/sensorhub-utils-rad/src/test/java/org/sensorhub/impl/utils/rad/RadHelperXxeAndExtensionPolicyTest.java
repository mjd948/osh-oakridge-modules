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
}
