package com.botts.impl.service.oscar.diagnostics;

import com.botts.impl.service.bucket.BucketService;
import com.botts.impl.service.bucket.BucketServiceConfig;
import com.botts.impl.service.oscar.Constants;
import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.service.IHttpServer;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.security.BasicSecurityRealmConfig;
import org.sensorhub.impl.service.HttpServer;
import org.sensorhub.impl.service.HttpServerConfig;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.*;

public class SupportBundleHandlerTest {
    private static final String USER = "support-operator";
    private static final String PASSWORD = "operator-test-password";
    private static final String BUNDLE_PATH =
            "/" + Constants.REPORT_BUCKET + "/" + SupportBundleHandler.OBJECT_KEY;

    private static final String SYNTHETIC_ADMIN_HASH = "$pbkdf2-sha256$600000$SuperSecretHashValue999";
    private static final String SYNTHETIC_RTSP_CRED = "cam_admin:UltraSecretCamPass42";
    private static final String SYNTHETIC_BEARER = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.SecretPayloadToken999";
    private static final String SYNTHETIC_SESSION = "s3ss10n_t0k3n_abcdef1234567890";
    private static final String SYNTHETIC_DB_PASS = "PostgresSuperSecretDbPass88";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private ISensorHub hub;
    private BucketService bucketService;
    private Path stateDir;
    private Path logDir;
    private Path configFile;
    private Path archiveDir;
    private Path readinessMarker;
    private String endpoint;

    @Before
    public void setUp() throws Exception {
        hub = new SensorHub();
        hub.start();
        ModuleRegistry registry = hub.getModuleRegistry();

        BasicSecurityRealmConfig realmConfig = new BasicSecurityRealmConfig();
        realmConfig.id = UUID.randomUUID().toString();
        realmConfig.autoStart = true;
        BasicSecurityRealmConfig.UserConfig user = new BasicSecurityRealmConfig.UserConfig();
        user.userID = USER;
        user.name = USER;
        user.password = PASSWORD;
        user.roles.add("operator");
        realmConfig.users.add(user);

        BasicSecurityRealmConfig.UserConfig viewer = new BasicSecurityRealmConfig.UserConfig();
        viewer.userID = "support-viewer";
        viewer.name = "support-viewer";
        viewer.password = PASSWORD;
        viewer.roles.add("viewer");
        realmConfig.users.add(viewer);

        BasicSecurityRealmConfig.UserConfig fedSvc = new BasicSecurityRealmConfig.UserConfig();
        fedSvc.userID = "svc-fed-node01";
        fedSvc.name = "svc-fed-node01";
        fedSvc.password = PASSWORD;
        fedSvc.roles.add("operator");
        realmConfig.users.add(fedSvc);

        registry.loadModule(realmConfig).waitForState(ModuleEvent.ModuleState.STARTED, 5_000);

        HttpServerConfig httpConfig = new HttpServerConfig();
        httpConfig.id = UUID.randomUUID().toString();
        httpConfig.autoStart = true;
        httpConfig.httpPort = freePort();
        httpConfig.authMethod = HttpServerConfig.AuthMethod.BASIC;
        IHttpServer<?> httpServer = (HttpServer) registry.loadModule(httpConfig);
        assertTrue(httpServer.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        stateDir = temporaryFolder.newFolder("oscar-state").toPath();
        logDir = Files.createDirectories(stateDir.resolve("logs"));
        archiveDir = Files.createDirectories(temporaryFolder.newFolder("oscar-archive").toPath());
        readinessMarker = stateDir.resolve("oscar-ready");
        Files.writeString(readinessMarker, "ready\n", StandardCharsets.UTF_8);

        // Seed synthetic config.json containing secrets, secret file paths, RTSP credentials, and safe keys
        configFile = stateDir.resolve("config.json");
        Files.writeString(configFile, """
                [
                  {
                    "objClass": "org.sensorhub.impl.security.session.BasicSessionConfig",
                    "cookieName": "OSCAR_SESSION",
                    "secureCookie": true
                  },
                  {
                    "objClass": "org.sensorhub.ui.AdminUIConfig",
                    "deploymentName": "OSCAR 3.11.0"
                  },
                  {
                    "objClass": "org.sensorhub.impl.security.BasicSecurityRealmConfig",
                    "users": [
                      {
                        "id": "admin",
                        "password": "%s"
                      }
                    ]
                  },
                  {
                    "objClass": "org.sensorhub.impl.database.system.SystemDriverDatabaseConfig",
                    "dbConfig": {
                      "url": "postgres:5432",
                      "password": "",
                      "passwordFile": "/run/secrets/oscar_db_password"
                    }
                  },
                  {
                    "objClass": "com.botts.impl.driver.ffmpeg.FFMPEGConfig",
                    "streamPath": "rtsp://%s@192.168.10.50:554/axis-media/media.amp?token=QuerySecret777"
                  }
                ]
                """.formatted(SYNTHETIC_ADMIN_HASH, SYNTHETIC_RTSP_CRED), StandardCharsets.UTF_8);

        // Seed primary rolling log + module log with realistic errors and embedded credentials
        StringBuilder primaryLog = new StringBuilder();
        for (int i = 1; i <= 150; i++) {
            primaryLog.append("2026-11-13 21:00:00.000 INFO  com.botts.Test [main] - Heartbeat line ")
                    .append(i).append('\n');
        }
        primaryLog.append("2026-11-13 21:05:01.120 WARN  com.botts.Camera [cam-1] - Reconnecting to rtsp://")
                .append(SYNTHETIC_RTSP_CRED).append("@192.168.10.50:554/stream1\n");
        primaryLog.append("2026-11-13 21:05:02.340 ERROR com.botts.Auth [http-1] - Failed upstream call Authorization: Bearer ")
                .append(SYNTHETIC_BEARER).append(" Cookie: OSCAR_SESSION=").append(SYNTHETIC_SESSION)
                .append(" db_password=").append(SYNTHETIC_DB_PASS)
                .append(" token=InlineTokenSecret555")
                .append(" contact=operator.jane@ornl.gov\n");
        Files.writeString(logDir.resolve("oscar.log"), primaryLog.toString(), StandardCharsets.UTF_8);

        Path laneModuleLogDir = Files.createDirectories(stateDir.resolve(".moduledata").resolve("lane-50"));
        Files.writeString(laneModuleLogDir.resolve("log.txt"),
                "2026-11-13 21:06:00.000 ERROR [lane-50] - Upstream URL https://user1:SecretUrlPass@rpm50.local/status?api_key=Key9999\n",
                StandardCharsets.UTF_8);

        Path bucketRoot = Files.createDirectories(stateDir.resolve("files"));
        BucketServiceConfig bucketConfig = new BucketServiceConfig();
        bucketConfig.id = UUID.randomUUID().toString();
        bucketConfig.autoStart = true;
        bucketConfig.fileStoreRootDir = bucketRoot.toAbsolutePath().toString();
        bucketConfig.initialBuckets = List.of(Constants.REPORT_BUCKET);
        bucketConfig.security.requireAuth = true;
        bucketConfig.security.enableAccessControl = false;
        bucketService = (BucketService) registry.loadModule(bucketConfig);
        assertTrue(bucketService.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        OSCARServiceConfig oscarConfig = new OSCARServiceConfig();
        oscarConfig.nodeId = "site-alpha";

        Clock fixedClock = Clock.fixed(Instant.parse("2026-11-13T22:00:00Z"), ZoneOffset.UTC);
        SupportBundleHandler.DiagnosticPaths paths = new SupportBundleHandler.DiagnosticPaths(
                stateDir, logDir, configFile, archiveDir, readinessMarker);
        bucketService.ensureBucketRegistered(Constants.REPORT_BUCKET);
        bucketService.registerObjectHandler(new SupportBundleHandler(
                hub,
                oscarConfig,
                paths,
                fixedClock,
                LoggerFactory.getLogger(SupportBundleHandlerTest.class)));

        endpoint = httpServer.getPublicEndpointUrl(bucketConfig.endPoint);
    }

    @After
    public void tearDown() {
        if (hub != null)
            hub.stop();
    }

    @Test
    public void requiresAuthEnforcesReadOnlyPreservesReportFilesAndScrubsAllSecrets() throws Exception {
        HttpClient client = HttpClient.newHttpClient();

        // 1. Unauthenticated requests are rejected with 401
        HttpResponse<byte[]> unauth = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + BUNDLE_PATH))
                .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(401, unauth.statusCode());

        // 1b. Viewer role and federation service accounts are forbidden (403)
        String viewerAuth = "Basic " + Base64.getEncoder()
                .encodeToString(("support-viewer:" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        assertEquals(403, client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + BUNDLE_PATH))
                .header("Authorization", viewerAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofByteArray()).statusCode());

        String fedAuth = "Basic " + Base64.getEncoder()
                .encodeToString(("svc-fed-node01:" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        assertEquals(403, client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + BUNDLE_PATH))
                .header("Authorization", fedAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofByteArray()).statusCode());

        // 2. Write/delete methods on support-bundle are rejected with 405
        assertEquals(405, client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + BUNDLE_PATH))
                .header("Authorization", basicAuthorization())
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(405, client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + BUNDLE_PATH))
                .header("Authorization", basicAuthorization())
                .DELETE()
                .build(), HttpResponse.BodyHandlers.ofString()).statusCode());

        // 3. Invalid tailLines query parameter returns 400
        assertEquals(400, client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + BUNDLE_PATH + "?tailLines=not-a-number"))
                .header("Authorization", basicAuthorization())
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString()).statusCode());

        // 4. Normal report uploads/downloads in /buckets/reports remain completely unaffected
        HttpResponse<String> putReport = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/reports/daily-summary.csv"))
                .header("Authorization", basicAuthorization())
                .header("Content-Type", "text/csv")
                .PUT(HttpRequest.BodyPublishers.ofString("lane,alarms\nLane50,2\n"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(putReport.statusCode() >= 200 && putReport.statusCode() < 300);

        HttpResponse<String> getReport = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/reports/daily-summary.csv"))
                .header("Authorization", basicAuthorization())
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, getReport.statusCode());
        assertEquals("lane,alarms\nLane50,2\n", getReport.body());

        // 5. Authenticated GET /buckets/reports/support-bundle?tailLines=100 returns valid redacted ZIP
        HttpResponse<byte[]> bundleResp = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + BUNDLE_PATH + "?tailLines=100"))
                .header("Authorization", basicAuthorization())
                .GET()
                .build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, bundleResp.statusCode());
        assertEquals("application/zip", bundleResp.headers().firstValue("Content-Type").orElse(""));
        assertEquals("nosniff", bundleResp.headers().firstValue("X-Content-Type-Options").orElse(""));
        assertEquals("same-origin", bundleResp.headers().firstValue("Cross-Origin-Resource-Policy").orElse(""));
        assertEquals("no-store", bundleResp.headers().firstValue("Cache-Control").orElse(""));
        assertTrue(bundleResp.headers().firstValue("Content-Disposition").orElse("")
                .contains("oscar-backend-support-20261113T220000Z.zip"));
        assertTrue(bundleResp.body().length > 0 && bundleResp.body().length <= SupportBundleHandler.MAX_ZIP_BYTES);

        Map<String, String> entries = unzipUtf8Entries(bundleResp.body());
        assertEquals("summary.json should be the first ZIP entry",
                "summary.json", entries.keySet().iterator().next());
        assertTrue(entries.containsKey("summary.json"));
        assertTrue(entries.containsKey("redaction-report.json"));
        assertTrue(entries.containsKey("backend/modules.json"));
        assertTrue(entries.containsKey("backend/jvm-diagnostics.json"));
        assertTrue(entries.containsKey("backend/storage-summary.json"));
        assertTrue(entries.containsKey("backend/ups-status.json"));
        assertTrue(entries.containsKey("backend/config.redacted.json"));
        assertTrue(entries.containsKey("backend/oscar.log"));
        assertTrue(entries.containsKey("backend/module-logs/lane-50.log"));

        JsonObject upsJson = JsonParser.parseString(entries.get("backend/ups-status.json")).getAsJsonObject();
        assertTrue(upsJson.has("configured"));
        assertTrue(upsJson.has("status"));
        JsonObject storageJson = JsonParser.parseString(entries.get("backend/storage-summary.json")).getAsJsonObject();
        assertTrue(storageJson.has("ups"));

        // Verify zero secret leakage anywhere across all archive entries
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            String text = entry.getValue();
            assertFalse("Admin hash leaked in " + entry.getKey(), text.contains(SYNTHETIC_ADMIN_HASH));
            assertFalse("RTSP credentials leaked in " + entry.getKey(), text.contains(SYNTHETIC_RTSP_CRED));
            assertFalse("Bearer token leaked in " + entry.getKey(), text.contains(SYNTHETIC_BEARER));
            assertFalse("Session cookie leaked in " + entry.getKey(), text.contains(SYNTHETIC_SESSION));
            assertFalse("DB password leaked in " + entry.getKey(), text.contains(SYNTHETIC_DB_PASS));
            assertFalse("Standalone token leaked in " + entry.getKey(), text.contains("InlineTokenSecret555"));
            assertFalse("Query secret leaked in " + entry.getKey(), text.contains("QuerySecret777"));
            assertFalse("Module URL password leaked in " + entry.getKey(), text.contains("SecretUrlPass"));
            assertFalse("Module API key leaked in " + entry.getKey(), text.contains("Key9999"));
            assertFalse("Unmasked email leaked in " + entry.getKey(), text.contains("operator.jane@ornl.gov"));
            assertFalse("Raw secret file path leaked in " + entry.getKey(),
                    text.contains("/run/secrets/oscar_db_password"));
        }

        // Verify safe metadata and expected structure remain intact
        String redactedConfig = entries.get("backend/config.redacted.json");
        assertTrue(redactedConfig.contains("\"OSCAR_SESSION\""));
        assertTrue(redactedConfig.contains(SupportBundleRedactor.REDACTED_SECRET_FILE));
        assertTrue(redactedConfig.contains("rtsp://[REDACTED]@192.168.10.50:554/axis-media/media.amp?token=[REDACTED]"));

        String oscarLog = entries.get("backend/oscar.log");
        long lineCount = oscarLog.lines().count();
        assertEquals("tailLines=100 should bound captured primary log lines", 100L, lineCount);
        assertTrue(oscarLog.contains("o***@ornl.gov"));

        JsonObject summary = JsonParser.parseString(entries.get("summary.json")).getAsJsonObject();
        assertEquals("backend", summary.get("bundleSource").getAsString());
        assertEquals("3.11.0", summary.get("oscarVersion").getAsString());
        assertEquals("site-alpha", summary.get("nodeId").getAsString());
        assertFalse("Normal support bundle must report bundleTruncated=false",
                summary.get("bundleTruncated").getAsBoolean());
        assertEquals(0, summary.getAsJsonArray("omittedEntries").size());
        assertEquals(SupportBundleHandler.MAX_ZIP_BYTES, summary.get("maxZipBytes").getAsInt());
        assertEquals(1, summary.get("moduleLogFilesAvailable").getAsInt());
        assertEquals(1, summary.get("moduleLogFilesIncluded").getAsInt());
        assertTrue(summary.get("contendedThreadsTotal").getAsInt() >= 0);
        assertTrue(summary.get("contendedThreadsIncluded").getAsInt() >= 0);
        assertFalse(summary.get("primaryLogTruncatedByByteCap").getAsBoolean());
        assertEquals(100, summary.get("tailLinesRequested").getAsInt());
        assertEquals(100, summary.get("tailLinesEffective").getAsInt());
        assertEquals(1, summary.getAsJsonObject("logs").get("errorLineCount").getAsInt());
        assertEquals(1, summary.getAsJsonObject("logs").get("warnLineCount").getAsInt());
        assertTrue(summary.getAsJsonObject("redaction").get("totalRedactions").getAsInt() >= 8);
        assertTrue(summary.getAsJsonObject("storage").has("ups"));
    }

    @Test
    public void reportsHonestBundleTruncationOmittedEntriesAndSubCapMetadataInSummary() throws Exception {
        // 1. Seed 13 module logs (> MAX_MODULE_LOG_FILES = 10) so module log sub-cap triggers
        Path modRoot = Files.createDirectories(stateDir.resolve(".moduledata"));
        for (int i = 1; i <= 13; i++) {
            Path dir = Files.createDirectories(modRoot.resolve(String.format("extra-mod-%02d", i)));
            Files.writeString(dir.resolve("log.txt"),
                    "2026-11-13 21:10:00.000 INFO [extra-mod-" + i + "] - Line from module " + i + "\n",
                    StandardCharsets.UTF_8);
        }

        // 2. Seed a large incompressible primary log so we can deterministically exercise:
        //    (a) primaryLogTruncatedByByteCap with a small read byte cap
        //    (b) ZIP truncation + omittedEntries with a tight maxZipBytes cap while keeping summary.json first!
        java.util.Random rng = new java.util.Random(42L);
        StringBuilder bigLog = new StringBuilder();
        byte[] raw = new byte[120];
        for (int i = 0; i < 300; i++) {
            rng.nextBytes(raw);
            bigLog.append("2026-11-13 21:20:00.000 INFO [bulk] - ")
                    .append(Base64.getEncoder().encodeToString(raw))
                    .append('\n');
        }
        Files.writeString(logDir.resolve("oscar.log"), bigLog.toString(), StandardCharsets.UTF_8);

        OSCARServiceConfig oscarConfig = new OSCARServiceConfig();
        oscarConfig.nodeId = "site-trunc-test";
        Clock fixedClock = Clock.fixed(Instant.parse("2026-11-13T22:00:00Z"), ZoneOffset.UTC);
        SupportBundleHandler.DiagnosticPaths paths = new SupportBundleHandler.DiagnosticPaths(
                stateDir, logDir, configFile, archiveDir, readinessMarker);
        SupportBundleHandler handler = new SupportBundleHandler(
                hub, oscarConfig, paths, fixedClock, LoggerFactory.getLogger(SupportBundleHandlerTest.class));

        // 2a. Byte-capped primary log + clamped tailLines (requested 50000 -> effective 10000) + module sub-cap
        byte[] subCappedZip = handler.buildBundleZip(
                fixedClock.instant(),
                50_000,
                SupportBundleHandler.clampTailLines(50_000),
                SupportBundleHandler.MAX_ZIP_BYTES,
                4_096 // tiny 4 KiB read cap across ~60 KiB file -> fewer than 10_000 lines fit
        );
        Map<String, String> subCapEntries = unzipUtf8Entries(subCappedZip);
        assertEquals("summary.json", subCapEntries.keySet().iterator().next());
        JsonObject subSummary = JsonParser.parseString(subCapEntries.get("summary.json")).getAsJsonObject();
        assertFalse(subSummary.get("bundleTruncated").getAsBoolean());
        assertEquals(0, subSummary.getAsJsonArray("omittedEntries").size());
        assertEquals(50_000, subSummary.get("tailLinesRequested").getAsInt());
        assertEquals(SupportBundleHandler.MAX_TAIL_LINES, subSummary.get("tailLinesEffective").getAsInt());
        assertTrue("Primary log shorter than tailLinesEffective due to byte cap must report primaryLogTruncatedByByteCap=true",
                subSummary.get("primaryLogTruncatedByByteCap").getAsBoolean());
        assertEquals("13 extra + 1 original lane-50 module logs = 14 available",
                14, subSummary.get("moduleLogFilesAvailable").getAsInt());
        assertEquals("At most MAX_MODULE_LOG_FILES (10) module logs included",
                SupportBundleHandler.MAX_MODULE_LOG_FILES, subSummary.get("moduleLogFilesIncluded").getAsInt());

        // 2b. Tight maxZipBytes budget forces omitting large incompressible backend/oscar.log while
        //     NEVER omitting summary.json and accurately recording bundleTruncated & omittedEntries!
        int tightBudgetBytes = 16 * 1024;
        byte[] truncatedZip = handler.buildBundleZip(
                fixedClock.instant(),
                2_500,
                2_500,
                tightBudgetBytes,
                SupportBundleHandler.MAX_PRIMARY_LOG_READ_BYTES
        );
        assertTrue("Final ZIP must stay within maxZipBytes (" + truncatedZip.length + " <= " + tightBudgetBytes + ")",
                truncatedZip.length <= tightBudgetBytes);
        Map<String, String> truncEntries = unzipUtf8Entries(truncatedZip);
        assertEquals("summary.json must remain the FIRST entry even when truncated",
                "summary.json", truncEntries.keySet().iterator().next());

        JsonObject truncSummary = JsonParser.parseString(truncEntries.get("summary.json")).getAsJsonObject();
        assertTrue("Truncated ZIP must report bundleTruncated=true",
                truncSummary.get("bundleTruncated").getAsBoolean());
        assertEquals(tightBudgetBytes, truncSummary.get("maxZipBytes").getAsInt());
        var omittedJson = truncSummary.getAsJsonArray("omittedEntries");
        assertTrue("omittedEntries must list omitted oversized entry", omittedJson.size() >= 1);
        List<String> omittedNames = new java.util.ArrayList<>();
        omittedJson.forEach(e -> omittedNames.add(e.getAsString()));
        assertTrue("Large incompressible backend/oscar.log must appear in omittedEntries",
                omittedNames.contains("backend/oscar.log"));
        for (String omitted : omittedNames) {
            assertFalse("Omitted entry must not exist in ZIP: " + omitted, truncEntries.containsKey(omitted));
        }
        long actualModLogsInZip = truncEntries.keySet().stream()
                .filter(k -> k.startsWith("backend/module-logs/"))
                .count();
        assertEquals("moduleLogFilesIncluded must equal actual module logs present in final ZIP",
                actualModLogsInZip, truncSummary.get("moduleLogFilesIncluded").getAsLong());
    }

    @Test
    public void embedsConfiguredUpsStatusInDedicatedEntryAndSummaryWithRedaction() throws Exception {
        Path upsFile = temporaryFolder.newFile("bundle-ups-status.json").toPath();
        Files.writeString(upsFile, """
                {
                  "configured": true,
                  "status": "ON_BATTERY",
                  "driver": "nut",
                  "upsName": "site-ups",
                  "model": "APC Smart-UPS 3000",
                  "onBattery": true,
                  "batteryChargePct": 72.5,
                  "batteryRuntimeSeconds": 1140,
                  "updatedAt": "2026-11-13T21:59:45Z",
                  "message": "Alert sent to ops@ornl.gov with token=UpsSecretToken999"
                }
                """, StandardCharsets.UTF_8);

        String prev = System.getProperty(UpsStatusInspector.STATUS_PATH_SYSPROP);
        try {
            System.setProperty(UpsStatusInspector.STATUS_PATH_SYSPROP, upsFile.toString());
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<byte[]> resp = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(endpoint + BUNDLE_PATH + "?tailLines=100"))
                    .header("Authorization", basicAuthorization())
                    .GET()
                    .build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, resp.statusCode());
            Map<String, String> entries = unzipUtf8Entries(resp.body());
            assertTrue(entries.containsKey("backend/ups-status.json"));

            String upsText = entries.get("backend/ups-status.json");
            assertFalse("Secret token in UPS message must be redacted", upsText.contains("UpsSecretToken999"));
            assertFalse("Email in UPS message must be masked", upsText.contains("ops@ornl.gov"));

            JsonObject upsJson = JsonParser.parseString(upsText).getAsJsonObject();
            assertTrue(upsJson.get("configured").getAsBoolean());
            assertEquals(UpsStatusInspector.STATUS_ON_BATTERY, upsJson.get("status").getAsString());
            assertEquals("APC Smart-UPS 3000", upsJson.get("model").getAsString());

            JsonObject summary = JsonParser.parseString(entries.get("summary.json")).getAsJsonObject();
            JsonObject summaryUps = summary.getAsJsonObject("storage").getAsJsonObject("ups");
            assertTrue(summaryUps.get("configured").getAsBoolean());
            assertEquals(UpsStatusInspector.STATUS_ON_BATTERY, summaryUps.get("status").getAsString());
        } finally {
            if (prev == null) {
                System.clearProperty(UpsStatusInspector.STATUS_PATH_SYSPROP);
            } else {
                System.setProperty(UpsStatusInspector.STATUS_PATH_SYSPROP, prev);
            }
        }
    }

    @Test
    public void embedsAdminSettingsAuditLogWithRedaction() throws Exception {
        Path stateDir = temporaryFolder.newFolder("audit-state").toPath();
        String prevState = System.getProperty("oscar.state.dir");
        try {
            System.setProperty("oscar.state.dir", stateDir.toString());
            org.sensorhub.impl.security.session.OscarSettingsAuditLog.defaultLog().record(
                    "admin",
                    "session",
                    "192.0.2.42",
                    "lane",
                    "update",
                    "LaneConfig",
                    "lane-7",
                    "Lane 7",
                    "success",
                    200,
                    List.of(new org.sensorhub.impl.security.session.OscarSettingsAuditLog.FieldChange(
                            "laneName", "Old Lane", "Lane 7")),
                    "Updated lane settings for admin@ornl.gov token=AuditBundleSecret123"
            );

            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<byte[]> resp = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(endpoint + BUNDLE_PATH + "?tailLines=100"))
                    .header("Authorization", basicAuthorization())
                    .GET()
                    .build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, resp.statusCode());
            Map<String, String> entries = unzipUtf8Entries(resp.body());
            assertTrue("Bundle must include backend/admin-settings-audit.jsonl",
                    entries.containsKey("backend/admin-settings-audit.jsonl"));
            String auditText = entries.get("backend/admin-settings-audit.jsonl");
            assertTrue(auditText.contains("\"category\":\"lane\""));
            assertTrue(auditText.contains("\"targetName\":\"Lane 7\""));
            assertFalse("Raw token must not leak into support bundle audit entry",
                    auditText.contains("AuditBundleSecret123"));
            assertFalse("Email must be masked by SupportBundleRedactor",
                    auditText.contains("admin@ornl.gov"));
        } finally {
            if (prevState == null) {
                System.clearProperty("oscar.state.dir");
            } else {
                System.setProperty("oscar.state.dir", prevState);
            }
        }
    }

    private static Map<String, String> unzipUtf8Entries(byte[] zipBytes) throws Exception {
        Map<String, String> map = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                map.put(entry.getName(), new String(zis.readAllBytes(), StandardCharsets.UTF_8));
                zis.closeEntry();
            }
        }
        return map;
    }

    private static String basicAuthorization() {
        return "Basic " + Base64.getEncoder().encodeToString(
                (USER + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    @Test
    public void rateLimitsRepeatedSupportBundleDownloadsPerUser() {
        java.util.concurrent.atomic.AtomicLong epochMillis =
                new java.util.concurrent.atomic.AtomicLong(Instant.parse("2026-12-15T12:00:00Z").toEpochMilli());
        Clock mutableClock = new Clock() {
            @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(epochMillis.get()); }
        };
        SupportBundleHandler handler = new SupportBundleHandler(
                new SensorHub(),
                new OSCARServiceConfig(),
                SupportBundleHandler.DiagnosticPaths.defaults(),
                mutableClock,
                LoggerFactory.getLogger(SupportBundleHandlerTest.class));

        for (int i = 0; i < SupportBundleHandler.MAX_DOWNLOADS_PER_MINUTE; i++) {
            assertTrue("Request " + i + " within budget must succeed", handler.allowDownload("admin", null));
        }
        assertFalse("Request exceeding per-minute budget must be rate-limited",
                handler.allowDownload("admin", null));
        assertTrue("Different user must have independent rate-limit bucket",
                handler.allowDownload("operator1", null));

        // Advance past the 60s sliding window and confirm downloads resume cleanly
        epochMillis.addAndGet(SupportBundleHandler.RATE_LIMIT_WINDOW_MILLIS + 1_000L);
        assertTrue("Request after window expiry must succeed", handler.allowDownload("admin", null));
    }
}
