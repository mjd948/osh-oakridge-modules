/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.security;

import com.botts.impl.service.bucket.util.UploadPolicy;
import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.diagnostics.SupportBundleRedactor;
import com.botts.impl.service.oscar.eml.EmlPluginHandler;
import com.botts.impl.service.oscar.extensions.OfflineMapManager;
import com.botts.impl.service.oscar.extensions.PolicyPackManager;
import com.botts.impl.service.oscar.extensions.RuntimeExtensionsManager;
import com.botts.impl.service.oscar.extensions.RuntimeExtensionsServlet;
import com.botts.impl.service.oscar.sandbox.SandboxHostControlBridge;
import com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment;
import com.botts.impl.service.oscar.sandbox.TrainingSandboxManager;
import com.botts.impl.service.oscar.sandbox.TrainingSandboxServlet;
import com.botts.impl.service.oscar.uff.CargoUffManager;
import com.botts.impl.service.oscar.uff.UffSmbConnector;
import com.botts.impl.service.oscar.update.SystemUpdateHostBridge;
import com.botts.impl.service.oscar.update.SystemUpdateReleaseChecker;
import com.botts.impl.service.oscar.update.SystemUpdateServlet;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hierynomus.smbj.SmbConfig;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.utils.rad.eml.EmlLoadedRuntime;
import org.slf4j.LoggerFactory;

import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

/**
 * Security hardening regression tests for {@code sensorhub-service-oscar}:
 * C-1, H-2, H-7, H-10, H-11, L-5, M-1, M-2, and M-6.
 */
public class OscarServiceSecurityHardeningTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @After
    public void cleanupProperties() {
        System.clearProperty(EmlLoadedRuntime.PROP_DISABLE_UNSIGNED_JARS);
        System.clearProperty(EmlLoadedRuntime.PROP_ALLOWED_EXTENSION_SHA256);
        System.clearProperty(UffSmbConnector.PROP_SMB_REQUIRE_SIGNING);
        System.clearProperty(UffSmbConnector.PROP_SMB_ENCRYPT_DATA);
        System.clearProperty("oscar.data.tmpdir");
        System.clearProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE);
        System.clearProperty(SandboxHostControlBridge.PROP_CONTROL_DIR);
    }

    @Test
    public void c1L5H11EnforcesRoleValidationRemovesHardcodedAdminAndCapsJsonBodies() throws Exception {
        Path root = tempFolder.newFolder("servlet-sec").toPath();
        Path controlDir = Files.createDirectories(root.resolve("sandbox-control"));
        Path updateDir = Files.createDirectories(root.resolve("update-control"));
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "false");
        System.setProperty(SandboxHostControlBridge.PROP_CONTROL_DIR, controlDir.toString());

        ISensorHub hub = buildMockHub(Map.of(
                "real-admin", List.of("admin"),
                "operator1", List.of("operator"),
                "admin", List.of("operator"), // username "admin" WITHOUT admin role (L-5!)
                "svc-fed-hub1", List.of("admin")
        ));
        var logger = LoggerFactory.getLogger(OscarServiceSecurityHardeningTest.class);
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        RuntimeExtensionsManager extMgr = new RuntimeExtensionsManager(
                hub, cfg, new EmlPluginHandler(hub, logger, cfg, root.resolve("eml")),
                logger, root.resolve("ext"), root.resolve("maps"), () -> {});
        RuntimeExtensionsServlet extServlet = new RuntimeExtensionsServlet(hub, extMgr, logger);

        // C-1: Spoofed/unknown CN principal and federation tokens rejected with 403 on GET /maps/active
        assertEquals(403, invoke(extServlet, "GET", "/maps/active", "CN=admin", false, Map.of(), null, Map.of()).status);
        assertEquals(403, invoke(extServlet, "GET", "/maps/active", "svc-fed-hub1", false, Map.of(), null, Map.of()).status);
        assertEquals(200, invoke(extServlet, "GET", "/maps/active", "operator1", false, Map.of(), null, Map.of()).status);

        // H-11: Oversize JSON (> 64 KiB) returns 413 Payload Too Large on RuntimeExtensionsServlet
        byte[] oversize = ("{\"action\":\"reset\",\"pad\":\"" + "x".repeat(70_000) + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        assertEquals(413, invoke(extServlet, "POST", "/maps/action", "real-admin", true, Map.of(),
                oversize, Map.of("X-Requested-With", "OSCAR-Viewer")).status);

        // TrainingSandboxServlet: C-1 unknown principal + L-5 username="admin" without admin role + H-11 413
        try (TrainingSandboxManager sbMgr = new TrainingSandboxManager(hub, null, extMgr, logger)) {
            sbMgr.start();
            TrainingSandboxServlet sbServlet = new TrainingSandboxServlet(hub, sbMgr, logger);
            assertEquals(403, invoke(sbServlet, "GET", "/active", "CN=admin", false, Map.of(), null, Map.of()).status);
            assertEquals(403, invoke(sbServlet, "GET", "/host", "svc-fed-hub1", false, Map.of(), null, Map.of()).status);

            // L-5: username="admin" holding only "operator" role must NOT get canStopOrReset=true or execute stop
            MockResp adminWithoutRole = invoke(sbServlet, "POST", "/host", "admin", false, Map.of(),
                    "{\"action\":\"stop\"}".getBytes(StandardCharsets.UTF_8),
                    Map.of("X-Requested-With", "XMLHttpRequest"));
            assertEquals(403, adminWithoutRole.status);

            // H-11: Oversize JSON body on /host returns 413
            MockResp sbOversize = invoke(sbServlet, "POST", "/host", "real-admin", true, Map.of(),
                    oversize, Map.of("X-Requested-With", "XMLHttpRequest"));
            assertEquals(413, sbOversize.status);
        }

        // SystemUpdateServlet: L-5 username="admin" without admin role -> 403; H-11 oversize JSON -> 413
        SystemUpdateHostBridge bridge = new SystemUpdateHostBridge(updateDir, logger);
        SystemUpdateReleaseChecker checker = new SystemUpdateReleaseChecker("http://127.0.0.1:1/ORNL/oscar", logger);
        SystemUpdateServlet updServlet = new SystemUpdateServlet(hub, bridge, checker, logger);

        assertEquals(403, invoke(updServlet, "GET", "/status", "admin", false, Map.of(), null, Map.of()).status);
        assertEquals(403, invoke(updServlet, "GET", "/status", "svc-fed-hub1", false, Map.of(), null, Map.of()).status);
        assertEquals(200, invoke(updServlet, "GET", "/status", "real-admin", true, Map.of(), null, Map.of()).status);
        assertEquals(413, invoke(updServlet, "POST", "/check", "real-admin", true, Map.of(),
                oversize, Map.of("X-Requested-With", "XMLHttpRequest")).status);
    }

    @Test
    public void h2CargoUffStreamsActiveEntriesSandboxedAsAttachmentWhileKeepingImagesInline() throws Exception {
        Path root = tempFolder.newFolder("uff-h2").toPath();
        Path nasDir = Files.createDirectories(root.resolve("nas-share"));
        String uuid = "11223344-5566-4777-8888-99aabbccddee";

        // Create UFF zip containing XML, N42, SVG, and JPG preview
        Path uffFile = nasDir.resolve(uuid + ".uff");
        String uffXml = "<?xml version=\"1.0\"?><UFF><Target><EventId>e1</EventId>"
                + "<InspectionSystem><Identifier>SCAN-1</Identifier></InspectionSystem>"
                + "<TimeStamp>2026-11-29T12:00:00Z</TimeStamp><Vehicle/></Target><Scan><EventId>s1</EventId>"
                + "<TimeStamp>2026-11-29T12:00:01Z</TimeStamp></Scan></UFF>";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            writeZipEntry(zos, "version", "3.0".getBytes(StandardCharsets.UTF_8));
            writeZipEntry(zos, uuid + ".xml", uffXml.getBytes(StandardCharsets.UTF_8));
            writeZipEntry(zos, "spectrum.n42", "<RadInstrumentData><script xmlns='http://www.w3.org/1999/xhtml'>alert(1)</script></RadInstrumentData>".getBytes(StandardCharsets.UTF_8));
            writeZipEntry(zos, "overlay.svg", "<svg xmlns='http://www.w3.org/2000/svg' onload='alert(1)'/>".getBytes(StandardCharsets.UTF_8));
            writeZipEntry(zos, "preview.jpg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9});
        }
        Files.write(uffFile, bos.toByteArray());

        CargoUffManager mgr = new CargoUffManager(root.resolve("uff-state"),
                LoggerFactory.getLogger(OscarServiceSecurityHardeningTest.class), () -> null);
        mgr.updateConfig(true, "local", "", "", nasDir.toString(), "", "", null, false, 60, true);

        for (String activeEntry : List.of(uuid + ".xml", "spectrum.n42", "overlay.svg")) {
            MockResp resp = new MockResp();
            mgr.streamEntryToResponse(uuid, null, activeEntry, stubGetReq(), resp.proxy());
            assertEquals(200, resp.status);
            assertEquals("nosniff", resp.headers.get("X-Content-Type-Options"));
            assertEquals("Active UFF entry " + activeEntry + " must emit sandbox CSP",
                    UploadPolicy.SANDBOX_CSP, resp.headers.get("Content-Security-Policy"));
            String disp = resp.headers.get("Content-Disposition");
            assertNotNull("Active UFF entry " + activeEntry + " must emit Content-Disposition attachment", disp);
            assertTrue(disp.startsWith("attachment; filename=\""));
        }

        MockResp jpgResp = new MockResp();
        mgr.streamEntryToResponse(uuid, null, "preview.jpg", stubGetReq(), jpgResp.proxy());
        assertEquals(200, jpgResp.status);
        assertEquals("nosniff", jpgResp.headers.get("X-Content-Type-Options"));
        assertNull("Benign JPEG preview should stay inline without sandbox CSP", jpgResp.headers.get("Content-Security-Policy"));
        assertNull("Benign JPEG preview should stay inline without attachment disposition", jpgResp.headers.get("Content-Disposition"));
    }

    @Test
    public void h7OfflineMapManagerSanitizesDisplayNameOnStoreLoadAndReturn() throws Exception {
        Path root = tempFolder.newFolder("maps-h7").toPath();
        OfflineMapManager mgr = new OfflineMapManager(
                root.resolve("maps-state"), root.resolve("maps-archive"),
                LoggerFactory.getLogger(OscarServiceSecurityHardeningTest.class));

        String rawPayload = "<img src=x onerror=alert(1)>East\u0000\u202E  Tennessee\nPort  " + "A".repeat(200);
        byte[] pmTiles = buildMinimalPmTiles();
        Map<String, Object> adminStatus = mgr.uploadAndActivate(
                "east-tn.pmtiles", rawPayload, true, new ByteArrayInputStream(pmTiles), "/sensorhub/oscar/extensions");

        String cleaned = (String) adminStatus.get("displayName");
        assertNotNull(cleaned);
        assertFalse("Angle brackets must be stripped", cleaned.contains("<") || cleaned.contains(">"));
        assertFalse("Null/control/bidi chars must be stripped", cleaned.contains("\u0000") || cleaned.contains("\u202E") || cleaned.contains("\n"));
        assertTrue("Display name must be capped at 128 chars", cleaned.length() <= OfflineMapManager.MAX_DISPLAY_NAME_LENGTH);
        assertTrue("Safe text content must remain intact", cleaned.contains("East Tennessee Port"));

        // Verify persisted state reloads sanitized even if .active.json were tampered on disk
        Path marker = root.resolve("maps-state/.active.json");
        String tampered = Files.readString(marker, StandardCharsets.UTF_8)
                .replace(cleaned, "<script>alert(1)</script>Region");
        Files.writeString(marker, tampered, StandardCharsets.UTF_8);

        OfflineMapManager reloaded = new OfflineMapManager(
                root.resolve("maps-state"), root.resolve("maps-archive"),
                LoggerFactory.getLogger(OscarServiceSecurityHardeningTest.class));
        reloaded.restoreActiveOnStartup();
        String reloadedDisplay = (String) reloaded.getPublicActiveMapInfo("/sensorhub/oscar/extensions").get("displayName");
        assertFalse(reloadedDisplay.contains("<") || reloadedDisplay.contains(">"));
    }

    @Test
    public void h10RuntimeExtensionsServletRejectsUnsignedJarUploadsWhenKillSwitchEnabled() throws Exception {
        Path root = tempFolder.newFolder("ext-h10").toPath();
        System.setProperty(EmlLoadedRuntime.PROP_DISABLE_UNSIGNED_JARS, "true");

        ISensorHub hub = buildMockHub(Map.of("admin", List.of("admin")));
        var logger = LoggerFactory.getLogger(OscarServiceSecurityHardeningTest.class);
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        EmlPluginHandler emlHandler = new EmlPluginHandler(hub, logger, cfg, root.resolve("eml"));
        RuntimeExtensionsManager mgr = new RuntimeExtensionsManager(
                hub, cfg, emlHandler, logger, root.resolve("ext"), root.resolve("maps"), () -> {});
        RuntimeExtensionsServlet servlet = new RuntimeExtensionsServlet(hub, mgr, logger);

        byte[] unsignedJar = buildUnsignedJarBytes();

        for (String path : List.of("/ocr/upload", "/spectroscopy/upload", "/eml/upload", "/diagnostics/upload")) {
            MockResp resp = invoke(
                    servlet,
                    "POST",
                    path,
                    "admin",
                    true,
                    Map.of("filename", "untrusted-plugin.jar"),
                    unsignedJar,
                    Map.of("X-Requested-With", "OSCAR-Viewer"));
            assertEquals("Expected 403 Forbidden for unsigned JAR on " + path + ": " + resp.bodyString(),
                    403, resp.status);
        }
    }

    @Test
    public void m1SupportBundleRedactorScrubsOscarTokensAndCompoundKeysWhilePreservingSafeMetadata() {
        SupportBundleRedactor.RedactionStats stats = new SupportBundleRedactor.RedactionStats();
        String rawText = "fed=oscar_fed_ab12cd34_SuperSecretBody9876 "
                + "inv=oscar_inv_ef56gh78_InviteSecretBody4321 "
                + "oidcClientSecret=OidcSuperSecret123 "
                + "trustedTunnelSharedSecret=\"TunnelSecret456\" "
                + "smbPassword=SmbPass789 "
                + "-Djavax.net.ssl.keyStorePassword=KeystorePass999 "
                + "currentPassword=OldPass111 "
                + "mustChangePassword=true "
                + "oidcHasClientSecret=true "
                + "trustedTunnelHasSharedSecret=false "
                + "passwordConfigured=true "
                + "tokenPrefix=ab12cd34";

        String scrubbed = SupportBundleRedactor.redactText(rawText, stats);
        assertFalse(scrubbed.contains("SuperSecretBody9876"));
        assertFalse(scrubbed.contains("InviteSecretBody4321"));
        assertFalse(scrubbed.contains("OidcSuperSecret123"));
        assertFalse(scrubbed.contains("TunnelSecret456"));
        assertFalse(scrubbed.contains("SmbPass789"));
        assertFalse(scrubbed.contains("KeystorePass999"));
        assertFalse(scrubbed.contains("OldPass111"));

        // Benign metadata keys must remain intact!
        assertTrue(scrubbed.contains("mustChangePassword=true"));
        assertTrue(scrubbed.contains("oidcHasClientSecret=true"));
        assertTrue(scrubbed.contains("trustedTunnelHasSharedSecret=false"));
        assertTrue(scrubbed.contains("passwordConfigured=true"));
        assertTrue(scrubbed.contains("tokenPrefix=ab12cd34"));
        assertTrue(stats.totalRedactions() >= 7);

        JsonObject json = JsonParser.parseString("""
                {
                  "oidcClientSecret": "OidcSecretVal",
                  "trustedTunnelSharedSecret": "TunnelSecretVal",
                  "passwordHash": "PBKDF2WithHmacSHA256:310000:abc:def",
                  "mustChangePassword": true,
                  "oidcHasClientSecret": true,
                  "trustedTunnelHasSharedSecret": true,
                  "passwordConfigured": true,
                  "tokenPrefix": "ab12cd34"
                }
                """).getAsJsonObject();
        JsonObject redacted = SupportBundleRedactor.redactJson(json, new SupportBundleRedactor.RedactionStats()).getAsJsonObject();
        assertEquals(SupportBundleRedactor.REDACTED, redacted.get("oidcClientSecret").getAsString());
        assertEquals(SupportBundleRedactor.REDACTED, redacted.get("trustedTunnelSharedSecret").getAsString());
        assertEquals(SupportBundleRedactor.REDACTED, redacted.get("passwordHash").getAsString());
        assertTrue(redacted.get("mustChangePassword").getAsBoolean());
        assertTrue(redacted.get("oidcHasClientSecret").getAsBoolean());
        assertTrue(redacted.get("trustedTunnelHasSharedSecret").getAsBoolean());
        assertTrue(redacted.get("passwordConfigured").getAsBoolean());
        assertEquals("ab12cd34", redacted.get("tokenPrefix").getAsString());
    }

    @Test
    public void m2CargoUffBlocksSavedPasswordReuseAcrossHosts() throws Exception {
        Path root = tempFolder.newFolder("uff-m2").toPath();
        CargoUffManager mgr = new CargoUffManager(root.resolve("uff-state"),
                LoggerFactory.getLogger(OscarServiceSecurityHardeningTest.class), () -> null);

        // Store an encrypted SMB password while disabled (does not connect)
        mgr.updateConfig(false, "smb", "\\\\192.0.2.10\\oscar-uff", "", "", "", "nii_reader",
                "SecretNasPass!", false, 60, true);

        // 1. Testing a DIFFERENT SMB host/port/share without supplying password must be rejected!
        for (String attackerShare : List.of("\\\\198.51.100.99\\oscar-uff", "\\\\192.0.2.10:1445\\oscar-uff", "\\\\192.0.2.10\\other-share")) {
            try {
                mgr.testConnection("smb", attackerShare, "", "", "", "nii_reader", null);
                fail("Expected saved password reuse rejection for " + attackerShare);
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().toLowerCase().contains("password"));
            }
        }

        // Changing shareUrl in updateConfig without supplying or clearing password must also fail!
        try {
            mgr.updateConfig(false, "smb", "\\\\198.51.100.99\\oscar-uff", "", "", "", "nii_reader",
                    null, false, 60, true);
            fail("Expected updateConfig to reject changing SMB host while reusing saved password");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().toLowerCase().contains("password"));
        }
    }

    @Test
    public void m2CargoUffRejectsSymlinkedEtcRoot() throws Exception {
        org.junit.Assume.assumeTrue("This check requires a POSIX /etc directory",
                java.io.File.separatorChar == '/' && Files.isDirectory(Path.of("/etc")));
        Path root = tempFolder.newFolder("uff-m2-etc").toPath();
        Path symlinkToEtc = root.resolve("harmless-link-etc");
        createSymlinkOrSkip(symlinkToEtc, Path.of("/etc"));
        assertThrows(SecurityException.class,
                () -> UffSmbConnector.validateSafeLocalRoot(symlinkToEtc.toString()));
    }

    @Test
    public void m2CargoUffRejectsSecretsRoot() throws Exception {
        Path root = tempFolder.newFolder("uff-m2-direct").toPath();
        Path secretsDir = Files.createDirectories(root.resolve("secrets"));
        assertThrows(SecurityException.class,
                () -> UffSmbConnector.validateSafeLocalRoot(secretsDir.toString()));
    }

    @Test
    public void m2CargoUffRejectsSymlinkedSecretsRoot() throws Exception {
        Path root = tempFolder.newFolder("uff-m2-secrets").toPath();
        Path secretsDir = Files.createDirectories(root.resolve("secrets"));
        Path symlinkToSecrets = root.resolve("harmless-link-secrets");
        createSymlinkOrSkip(symlinkToSecrets, secretsDir);
        assertThrows(SecurityException.class,
                () -> UffSmbConnector.validateSafeLocalRoot(symlinkToSecrets.toString()));
    }

    @Test
    public void m2CargoUffEnforcesSmbSigningAndSupportsEncryption() {
        // Authenticated SMB sessions require signing by default; opt-out and encryption flags work.
        SmbConfig defaultAuthCfg = UffSmbConnector.buildSmbConfig(true);
        assertTrue("Authenticated SMB must require signing by default", defaultAuthCfg.isSigningRequired());
        assertFalse(defaultAuthCfg.isEncryptData());

        SmbConfig guestCfg = UffSmbConnector.buildSmbConfig(false);
        assertFalse("Guest SMB should not fail on signing", guestCfg.isSigningRequired());

        System.setProperty(UffSmbConnector.PROP_SMB_REQUIRE_SIGNING, "false");
        System.setProperty(UffSmbConnector.PROP_SMB_ENCRYPT_DATA, "true");
        SmbConfig customCfg = UffSmbConnector.buildSmbConfig(true);
        assertFalse(customCfg.isSigningRequired());
        assertTrue(customCfg.isEncryptData());
    }

    private static void createSymlinkOrSkip(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException e) {
            org.junit.Assume.assumeNoException("Symbolic links are unavailable", e);
        } catch (IOException e) {
            if (java.io.File.separatorChar != '\\')
                throw e;
            org.junit.Assume.assumeNoException("Symbolic links are unavailable", e);
        }
    }

    @Test
    public void m6PolicyPackManagerUsesOscarDataTmpDirInsteadOfJavaIoTmpdir() throws Exception {
        Path root = tempFolder.newFolder("policy-m6").toPath();
        Path dataTmp = root.resolve("private-data-tmp");
        System.setProperty("oscar.data.tmpdir", dataTmp.toString());

        Path resolved = PolicyPackManager.resolveSafeTempDir(root.resolve("policy-storage"));
        assertEquals(dataTmp.resolve("oscar-ext-staging").toAbsolutePath().normalize(), resolved);
        assertTrue(Files.isDirectory(resolved));

        // Verify zip policy extraction succeeds using the private temp dir
        PolicyPackManager mgr = new PolicyPackManager(root.resolve("policy-storage"),
                LoggerFactory.getLogger(OscarServiceSecurityHardeningTest.class), () -> {});
        Path zipFile = root.resolve("custom-policy.zip");
        String policyJson = "{\"packId\":\"tmp-test\",\"version\":\"1.0.0\",\"codes\":[{\"code\":301,\"label\":\"Test Code\"}]}";
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipFile))) {
            writeZipEntry(zos, "policy.json", policyJson.getBytes(StandardCharsets.UTF_8));
        }
        Map<String, Object> status = mgr.installFromFile("custom-policy.zip", zipFile, List.of());
        assertEquals(Boolean.TRUE, status.get("customActive"));

        // When oscar.data.tmpdir is unset, falls back to storageDir/.tmp (never java.io.tmpdir)
        System.clearProperty("oscar.data.tmpdir");
        Path fallback = PolicyPackManager.resolveSafeTempDir(root.resolve("policy-storage"));
        assertEquals(root.resolve("policy-storage/.tmp").toAbsolutePath().normalize(), fallback);
    }

    private static void writeZipEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(data);
        zos.closeEntry();
    }

    private static byte[] buildUnsignedJarBytes() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (JarOutputStream jos = new JarOutputStream(baos)) {
            jos.putNextEntry(new JarEntry("com/example/Untrusted.class"));
            jos.write(new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
            jos.closeEntry();
        }
        return baos.toByteArray();
    }

    private static byte[] buildMinimalPmTiles() {
        byte[] out = new byte[256];
        ByteBuffer le = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        byte[] magic = "PMTiles".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, out, 0, magic.length);
        out[7] = 3;
        le.putLong(8, 127L);
        le.putLong(16, 32L);
        le.putLong(24, 159L);
        le.putLong(32, 2L);
        le.putLong(40, 161L);
        le.putLong(48, 0L);
        le.putLong(56, 161L);
        le.putLong(64, 64L);
        le.putLong(72, 1L);
        le.putLong(80, 1L);
        le.putLong(88, 1L);
        out[96] = 1;
        out[97] = 2;
        out[98] = 2;
        out[99] = 1;
        out[100] = 1;
        out[101] = 10;
        le.putInt(102, (int) Math.round(-85.0 * 1e7));
        le.putInt(106, (int) Math.round(35.0 * 1e7));
        le.putInt(110, (int) Math.round(-83.0 * 1e7));
        le.putInt(114, (int) Math.round(36.0 * 1e7));
        out[118] = 5;
        le.putInt(119, (int) Math.round(-84.0 * 1e7));
        le.putInt(123, (int) Math.round(35.5 * 1e7));
        return out;
    }

    private static ISensorHub buildMockHub(Map<String, Collection<String>> userRoles) {
        ISecurityManager sm = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> {
                    if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1) {
                        String u = (String) args[0];
                        Collection<String> roles = userRoles.get(u);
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
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSecurityManager" -> sm;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == (args != null && args.length > 0 ? args[0] : null);
                    case "toString" -> "MockSecurityHub";
                    default -> null;
                });
    }

    private static HttpServletRequest stubGetReq() {
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMethod" -> "GET";
                    case "getHeader" -> null;
                    default -> null;
                });
    }

    private static final class MockResp {
        int status = 200;
        final Map<String, String> headers = new LinkedHashMap<>();
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        final StringWriter writerBuf = new StringWriter();

        String bodyString() {
            return body.size() > 0 ? body.toString(StandardCharsets.UTF_8) : writerBuf.toString();
        }

        HttpServletResponse proxy() {
            ServletOutputStream sos = new ServletOutputStream() {
                @Override public boolean isReady() { return true; }
                @Override public void setWriteListener(WriteListener writeListener) {}
                @Override public void write(int b) { body.write(b); }
                @Override public void write(byte[] b, int off, int len) { body.write(b, off, len); }
            };
            PrintWriter pw = new PrintWriter(writerBuf);
            return (HttpServletResponse) Proxy.newProxyInstance(
                    HttpServletResponse.class.getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "setStatus" -> status = (Integer) args[0];
                            case "sendError" -> status = (Integer) args[0];
                            case "setHeader" -> headers.put((String) args[0], (String) args[1]);
                            case "setContentType" -> headers.put("Content-Type", (String) args[0]);
                            case "setContentLength" -> headers.put("Content-Length", String.valueOf(args[0]));
                            case "setContentLengthLong" -> headers.put("Content-Length", String.valueOf(args[0]));
                            case "isCommitted" -> { return false; }
                            case "getOutputStream" -> { return sos; }
                            case "getWriter" -> { return pw; }
                        }
                        return null;
                    });
        }
    }

    private static MockResp invoke(
            HttpServlet servlet,
            String httpMethod,
            String pathInfo,
            String username,
            boolean isAdminRole,
            Map<String, String> params,
            byte[] requestBytes,
            Map<String, String> reqHeaders
    ) throws Exception {
        byte[] payload = requestBytes == null ? new byte[0] : requestBytes;
        ByteArrayInputStream bais = new ByteArrayInputStream(payload);
        ServletInputStream sis = new ServletInputStream() {
            @Override public boolean isFinished() { return bais.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener(ReadListener readListener) {}
            @Override public int read() { return bais.read(); }
            @Override public int read(byte[] b, int off, int len) { return bais.read(b, off, len); }
        };
        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMethod" -> httpMethod;
                    case "getPathInfo" -> pathInfo;
                    case "getContextPath" -> "/sensorhub";
                    case "getServletPath" -> "/oscar";
                    case "getRemoteUser" -> username;
                    case "getUserPrincipal" -> username == null ? null : (Principal) () -> username;
                    case "isUserInRole" -> "admin".equals(args[0]) && isAdminRole;
                    case "getContentLengthLong" -> (long) payload.length;
                    case "getContentLength" -> payload.length;
                    case "getParameter" -> params.get((String) args[0]);
                    case "getHeader" -> {
                        String k = (String) args[0];
                        for (var e : reqHeaders.entrySet()) {
                            if (e.getKey().equalsIgnoreCase(k)) {
                                yield e.getValue();
                            }
                        }
                        yield null;
                    }
                    case "getInputStream" -> sis;
                    default -> null;
                });
        MockResp out = new MockResp();
        servlet.service(req, out.proxy());
        return out;
    }
}
