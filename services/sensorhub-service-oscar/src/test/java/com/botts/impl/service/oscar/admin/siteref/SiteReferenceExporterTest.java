/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin.siteref;

import com.botts.impl.service.oscar.admin.ModuleI18nResolver;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies all 4 progressive logical levels, 50-lane operational view scaling,
 * complete device inventory (RPMs, cameras, WebRelays, mobile, Cargo UFF SMB,
 * generic catch-all sensors), 11-language LTR/RTL HTML rendering, CLI export,
 * and adversarial zero-secret redaction invariants.
 */
public class SiteReferenceExporterTest {

    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-12T20:00:00Z"), ZoneOffset.UTC);

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void collectsAll4LevelsWithZeroLeakedSecretsAndGenericCatchAllSensors() throws Exception {
        Path stateDir = tempFolder.newFolder("state").toPath();
        Path configJson = stateDir.resolve("config.json");
        Path hostHealth = stateDir.resolve("host-health.json");
        Path uffConfig = stateDir.resolve("uff-config.json");

        String secretCamPass = "UltraSecretCamPass!9876";
        String secretWebRelayPass = "WebRelayCtrlPass#4321";
        String secretUserPass = "AdminPortalSecret!555";
        String secretOidc = "oidc-client-secret-topsecret-value-999";
        String secretSmb = "AESGCM_ENCRYPTED_SMB_SECRET_BLOB_XYZ";
        String secretSensorToken = "ThirdPartyBearerTokenValueXYZ98765";

        String configBody = buildMultiLaneAdversarialConfig(
                secretCamPass, secretWebRelayPass, secretUserPass, secretOidc, secretSensorToken);
        Files.writeString(configJson, configBody, StandardCharsets.UTF_8);

        Files.writeString(hostHealth, """
                {
                  "configured": true,
                  "updatedAt": "2026-12-12T19:59:30Z",
                  "osFamily": "linux",
                  "hostOsPrettyName": "Ubuntu 24.04.3 LTS",
                  "hostArchitecture": "x86_64",
                  "hostCpuModel": "AMD Ryzen AI Max+ 395",
                  "hostCpuCores": 32,
                  "hostMemoryTotalBytes": 137438953472,
                  "hostShmBytes": 2147483648,
                  "containerRuntime": "linux-docker",
                  "backupEnabled": true,
                  "backupVerifyPassed": true,
                  "hoursSinceVerifiedBackup": 2.5,
                  "usbBackupTargetLabel": "OSCAR-USB-BACKUP",
                  "usbBackupMode": "continual-hourly",
                  "containerImageTags": {
                    "oscar": "ghcr.io/ornl/oscar:4.5.0",
                    "postgres": "ghcr.io/ornl/oscar-postgis:4.5.0"
                  }
                }
                """, StandardCharsets.UTF_8);

        Files.writeString(uffConfig, """
                {
                  "enabled": true,
                  "sourceType": "smb",
                  "shareUrl": "smb://uffreader:SmbInlinePass999@192.0.2.60/oscar-uff",
                  "subPath": "cargo-scans",
                  "username": "uffreader",
                  "encryptedPassword": "%s",
                  "correlationWindowMinutes": 60,
                  "allowFuzzyOcrMatch": true
                }
                """.formatted(secretSmb), StandardCharsets.UTF_8);

        SiteReferenceCollector.CollectorPaths paths = new SiteReferenceCollector.CollectorPaths(
                stateDir, stateDir, stateDir, hostHealth, stateDir.resolve("missing-ups.json"),
                stateDir.resolve("missing-tls.pem"), uffConfig);
        SiteReferenceCollector collector = new SiteReferenceCollector(FIXED_CLOCK, paths);
        SiteReferenceCollector.CollectedSiteReference collected =
                collector.collectOffline(configJson, Locale.ENGLISH, "4.5.0", "MODE_2_LAN_FEDERATION");

        SiteReferenceModels.SiteReferenceDocument doc = collected.document();
        assertEquals(SiteReferenceModels.SCHEMA_VERSION, doc.schemaVersion());
        assertTrue(doc.redactionVerification().verifiedZeroSecrets());
        assertEquals(0, doc.redactionVerification().leakedSecretPatternsDetected());

        // Level 1: Overview & SVG topology
        assertEquals("Oak Ridge <Script> Portal", doc.level1Overview().siteName());
        assertEquals("4.5.0", doc.level1Overview().oscarVersion());
        assertEquals("MODE_2_LAN_FEDERATION", doc.level1Overview().deploymentMode());
        assertEquals(50, doc.level1Overview().assetCounts().lanes());
        assertEquals(5, doc.level1Overview().assetCounts().operationalViews());
        assertEquals(50, doc.level1Overview().assetCounts().rpms());
        assertEquals(50, doc.level1Overview().assetCounts().cameras());
        assertEquals(1, doc.level1Overview().assetCounts().mobileDetectors());
        assertEquals(1, doc.level1Overview().assetCounts().cargoUffShares());
        assertTrue(doc.level1Overview().topologySvg().contains("role=\"img\""));
        assertTrue(doc.level1Overview().topologySvg().contains("east-gate"));
        assertTrue(doc.level1Overview().topologySvg().contains("pedestrian"));
        assertFalse(doc.level1Overview().topologySvg().contains("<Script>")); // strictly XML-escaped

        // Level 2: 5 operational view groups (10 lanes each)
        assertEquals(5, doc.level2OperationalViews().size());
        for (SiteReferenceModels.OperationalViewGroup g : doc.level2OperationalViews()) {
            assertEquals(10, g.laneCount());
        }

        // Level 3: Devices & generic catch-all sensor
        assertEquals(50, doc.level3DeviceInventory().rpms().size());
        assertEquals(50, doc.level3DeviceInventory().cameras().size());
        SiteReferenceModels.CameraDeviceEntry cam0 = doc.level3DeviceInventory().cameras().get(0);
        assertTrue(cam0.authConfigured());
        assertFalse(cam0.sanitizedStreamUrl().contains("@"));
        assertEquals(1, doc.level3DeviceInventory().webRelays().size());
        assertTrue(doc.level3DeviceInventory().webRelays().get(0).authConfigured());
        assertEquals(1, doc.level3DeviceInventory().cargoUffShares().size());
        assertTrue(doc.level3DeviceInventory().cargoUffShares().get(0).authConfigured());
        assertFalse(doc.level3DeviceInventory().cargoUffShares().get(0).sanitizedSharePath().contains("@"));
        assertTrue(doc.level3DeviceInventory().genericSensorsAndModules().stream()
                .anyMatch(m -> m.name().contains("Weather Station")
                        && m.sanitizedEndpoints().stream().anyMatch(ep -> ep.contains("192.0.2.88:9090"))));

        // Level 4: Host, Storage, Port Matrix, Accounts-by-Role
        assertEquals("Ubuntu 24.04.3 LTS", doc.level4Infrastructure().host().osPrettyName());
        assertEquals(Integer.valueOf(32), doc.level4Infrastructure().host().cpuCores());
        assertEquals("OSCAR-USB-BACKUP", doc.level4Infrastructure().storage().usbBackupTargetLabel());
        assertTrue(doc.level4Infrastructure().portBoundaryMatrix().size() >= 9);
        assertEquals(3, doc.level4Infrastructure().accounts().size());

        // Adversarial Zero-Secret Check across BOTH JSON and HTML in all 11 languages
        String serializedJson = collected.redactedJson().toString();
        List<String> forbiddenSecrets = List.of(
                secretCamPass, secretWebRelayPass, secretUserPass, secretOidc,
                secretSmb, "SmbInlinePass999", secretSensorToken, "camadmin:");
        for (String secret : forbiddenSecrets) {
            assertFalse("Secret leaked into JSON: " + secret, serializedJson.contains(secret));
        }

        for (String lang : ModuleI18nResolver.SUPPORTED_LANG_CODES) {
            Locale loc = Locale.forLanguageTag(lang);
            String html = SiteReferenceHtmlRenderer.renderHtml(doc, loc);
            String expectedDir = ("ar".equals(lang) || "ur".equals(lang)) ? "rtl" : "ltr";
            assertTrue("Missing lang/dir for " + lang,
                    html.contains("<html lang=\"" + lang + "\" dir=\"" + expectedDir + "\">"));
            assertTrue("Missing tear-off Quick-Reference section for " + lang,
                    html.contains("class=\"level-section quick-ref-page\""));
            assertFalse("Unescaped script tag in HTML for " + lang, html.contains("<Script>"));
            assertFalse("External CDN reference forbidden in offline HTML", html.contains("https://fonts.googleapis"));
            for (String secret : forbiddenSecrets) {
                assertFalse("Secret leaked into " + lang + " HTML: " + secret, html.contains(secret));
            }
        }

        // Verify SiteReferenceCli produces identical zero-secret HTML and JSON files
        Path cliHtml = stateDir.resolve("cli-out.html");
        Path cliJson = stateDir.resolve("cli-out.json");
        assertEquals(0, SiteReferenceCli.run(new String[]{
                "--config", configJson.toString(),
                "--host-health", hostHealth.toString(),
                "--uff-config", uffConfig.toString(),
                "--format", "html",
                "--lang", "ar",
                "--output", cliHtml.toString()
        }));
        assertEquals(0, SiteReferenceCli.run(new String[]{
                "--config", configJson.toString(),
                "--host-health", hostHealth.toString(),
                "--uff-config", uffConfig.toString(),
                "--format", "json",
                "--output", cliJson.toString()
        }));
        String cliHtmlBody = Files.readString(cliHtml, StandardCharsets.UTF_8);
        assertTrue(cliHtmlBody.contains("dir=\"rtl\""));
        for (String secret : forbiddenSecrets) {
            assertFalse("Secret leaked via CLI HTML: " + secret, cliHtmlBody.contains(secret));
        }
        String cliJsonBody = Files.readString(cliJson, StandardCharsets.UTF_8);
        for (String secret : forbiddenSecrets) {
            assertFalse("Secret leaked via CLI JSON: " + secret, cliJsonBody.contains(secret));
        }
    }

    private static String buildMultiLaneAdversarialConfig(
            String camPass,
            String wrPass,
            String userPass,
            String oidcSecret,
            String sensorToken
    ) {
        JsonArray root = new JsonArray();

        // OSCAR Service
        JsonObject oscar = new JsonObject();
        oscar.addProperty("objClass", "com.botts.impl.service.oscar.OSCARServiceConfig");
        oscar.addProperty("id", "oscar-svc");
        oscar.addProperty("name", "OSCAR Service");
        oscar.addProperty("moduleClass", "com.botts.impl.service.oscar.OSCARServiceModule");
        oscar.addProperty("nodeId", "ORNL-LAB-01");
        oscar.addProperty("nodeName", "Oak Ridge <Script> Portal");
        oscar.addProperty("deploymentName", "OSCAR 4.5.0");
        oscar.addProperty("webIdApiRoot", "https://webid.example.test/api");
        oscar.addProperty("autoStart", true);
        root.add(oscar);

        // Security Realm with users + passwords (passwords MUST NOT appear in output)
        JsonObject realm = new JsonObject();
        realm.addProperty("objClass", "org.sensorhub.impl.security.BasicSecurityRealmConfig");
        realm.addProperty("id", "sec-realm");
        realm.addProperty("name", "Users");
        realm.addProperty("moduleClass", "org.sensorhub.impl.security.BasicSecurityRealm");
        JsonArray users = new JsonArray();
        users.add(makeUser("admin", "Site Admin", userPass, List.of("admin")));
        users.add(makeUser("operator1", "Gate Operator", userPass, List.of("operator")));
        users.add(makeUser("svc-fed-hq", "National Hub", userPass, List.of("viewer")));
        realm.add("users", users);
        root.add(realm);

        // Session Auth with OIDC clientSecret (MUST NOT appear)
        JsonObject session = new JsonObject();
        session.addProperty("objClass", "org.sensorhub.impl.security.session.BasicSessionConfig");
        session.addProperty("id", "sec-session");
        session.addProperty("name", "Session Auth");
        session.addProperty("moduleClass", "org.sensorhub.impl.security.session.BasicSessionAuthModule");
        session.addProperty("oidcEnabled", true);
        session.addProperty("oidcClientSecret", oidcSecret);
        root.add(session);

        // 50 lanes across 5 disjoint operational views
        String[] views = {"east-gate", "west-gate", "north-gate", "south-gate", "pedestrian"};
        for (int i = 1; i <= 50; i++) {
            JsonObject lane = new JsonObject();
            lane.addProperty("objClass", "com.botts.impl.system.lane.config.LaneConfig");
            lane.addProperty("id", "lane-" + i);
            lane.addProperty("name", String.format("Lane %02d", i));
            lane.addProperty("uniqueID", String.format("urn:osh:system:lane:%02d", i));
            lane.addProperty("moduleClass", "com.botts.impl.system.lane.LaneSystem");
            lane.addProperty("autoStart", true);

            JsonArray vk = new JsonArray();
            vk.add(views[(i - 1) / 10]);
            lane.add("operationalViewKeys", vk);

            JsonObject opts = new JsonObject();
            JsonObject rpm = new JsonObject();
            rpm.addProperty("objClass", "com.botts.impl.system.lane.config.RapiscanRPMConfig");
            rpm.addProperty("remoteHost", "192.0.2." + (100 + i));
            rpm.addProperty("remotePort", 1600 + i);
            opts.add("rpmConfig", rpm);

            JsonArray cams = new JsonArray();
            JsonObject cam = new JsonObject();
            cam.addProperty("objClass", "com.botts.impl.system.lane.config.CustomCameraConfig");
            cam.addProperty("remoteHost", "rtsp://camadmin:" + camPass + "@192.0.2.200:554/cam_" + i);
            cam.addProperty("streamPath", "/cam_" + i);
            cam.addProperty("username", "camadmin");
            cam.addProperty("password", camPass);
            cams.add(cam);
            opts.add("ffmpegConfig", cams);
            lane.add("laneOptionsConfig", opts);

            JsonObject ocr = new JsonObject();
            ocr.addProperty("enabled", i <= 5);
            lane.add("ocrConfig", ocr);

            if (i == 1) {
                JsonObject wr = new JsonObject();
                wr.addProperty("enabled", true);
                wr.addProperty("mode", "AUTO");
                wr.addProperty("primaryHost", "192.0.2.92");
                wr.addProperty("primaryPort", 80);
                wr.addProperty("password", wrPass);
                lane.add("webRelayConfig", wr);
            }
            root.add(lane);
        }

        // Mobile Detector
        JsonObject mobile = new JsonObject();
        mobile.addProperty("objClass", "com.botts.impl.system.lane.mobile.config.MobileDetectorConfig");
        mobile.addProperty("id", "mobile-1");
        mobile.addProperty("name", "Backpack RS-350 Alpha");
        mobile.addProperty("moduleClass", "com.botts.impl.system.lane.mobile.MobileDetectorSystem");
        JsonObject det = new JsonObject();
        det.addProperty("objClass", "com.botts.impl.system.lane.config.RS350RPMConfig");
        det.addProperty("remoteHost", "192.0.2.250");
        det.addProperty("remotePort", 8000);
        mobile.add("detectorConfig", det);
        root.add(mobile);

        // Generic third-party sensor module (catch-all test)
        JsonObject generic = new JsonObject();
        generic.addProperty("objClass", "com.example.sensor.CustomWeatherConfig");
        generic.addProperty("id", "weather-1");
        generic.addProperty("name", "Perimeter Weather Station");
        generic.addProperty("moduleClass", "com.example.sensor.CustomWeatherDriver");
        generic.addProperty("remoteHost", "192.0.2.88");
        generic.addProperty("remotePort", 9090);
        generic.addProperty("apiToken", sensorToken);
        generic.addProperty("autoStart", true);
        root.add(generic);

        return root.toString();
    }

    private static JsonObject makeUser(String id, String name, String pass, List<String> roles) {
        JsonObject u = new JsonObject();
        u.addProperty("id", id);
        u.addProperty("name", name);
        u.addProperty("password", pass);
        JsonArray r = new JsonArray();
        for (String role : roles) {
            r.add(role);
        }
        u.add("roles", r);
        return u;
    }
}
