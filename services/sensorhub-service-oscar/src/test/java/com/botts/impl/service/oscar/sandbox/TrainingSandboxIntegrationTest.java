/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.sandbox;

import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.eml.EmlPluginHandler;
import com.botts.impl.service.oscar.extensions.PmTilesHeader;
import com.botts.impl.service.oscar.extensions.RuntimeExtensionsManager;
import com.botts.impl.service.oscar.spreadsheet.SpreadsheetHandler;
import com.botts.impl.service.oscar.spreadsheet.SpreadsheetParser;
import com.botts.impl.service.oscar.update.SystemUpdateHostBridge;
import com.botts.impl.service.oscar.uff.UffSeekableSource;
import com.botts.impl.service.oscar.uff.UffZipReader;
import com.botts.impl.service.oscar.uff.WcoUffModels;
import com.botts.impl.service.oscar.uff.WcoUffParser;
import com.botts.impl.system.lane.config.LaneConfig;
import com.botts.impl.system.lane.config.RS350RPMConfig;
import com.botts.impl.system.lane.helpers.webrelay.WebRelayQuadClient;
import com.botts.impl.system.lane.mobile.MobileDetectorDescriptor;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.After;
import org.junit.Test;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.api.security.IUserRegistry;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.security.session.OscarIdentityStore;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.eml.EmlEvaluationResult;
import org.sensorhub.impl.utils.rad.eml.EmlLaneParameters;
import org.slf4j.LoggerFactory;

import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;

public class TrainingSandboxIntegrationTest {

    private Path tempRoot;

    @After
    public void cleanup() throws Exception {
        System.clearProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE);
        System.clearProperty(TrainingSandboxEnvironment.PROP_ACADEMY_MODE);
        System.clearProperty(TrainingSandboxEnvironment.PROP_ACADEMY_OWNER);
        System.clearProperty(TrainingSandboxManager.PROP_WORK_DIR);
        System.clearProperty(SandboxHostControlBridge.PROP_CONTROL_DIR);
        System.clearProperty(SystemUpdateHostBridge.PROP_CURRENT_VERSION);
        System.clearProperty("oscar.version");
        System.clearProperty("oscar.sandbox.rapiscanPort1");
        System.clearProperty("oscar.sandbox.rapiscanPort2");
        System.clearProperty("oscar.sandbox.webRelayPort1");
        System.clearProperty("oscar.sandbox.webRelayPort2");
        System.clearProperty("oscar.sandbox.rs350Port");
        System.clearProperty("oscar.sandbox.skipRtsp");
        System.clearProperty("oscar.sandbox.skipAutoStage");
        if (tempRoot != null && Files.exists(tempRoot)) {
            Files.walk(tempRoot)
                    .sorted((a, b) -> b.getNameCount() - a.getNameCount())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                        }
                    });
        }
    }

    @Test
    public void operationalNodeBlocksSandboxEndpointsWhileExposingAdminHostLauncher() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sandbox-prod-test-");
        Path controlDir = tempRoot.resolve("sandbox-control");
        Files.createDirectories(controlDir);
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "false");
        System.setProperty(SandboxHostControlBridge.PROP_CONTROL_DIR, controlDir.toString());

        ISensorHub hub = buildMockHub(Map.of(
                "admin", List.of("admin"),
                "operator1", List.of("operator")
        ));
        var logger = LoggerFactory.getLogger(TrainingSandboxIntegrationTest.class);
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        RuntimeExtensionsManager extMgr = new RuntimeExtensionsManager(
                hub,
                cfg,
                new EmlPluginHandler(hub, logger, cfg, tempRoot.resolve("eml")),
                logger,
                tempRoot.resolve("ext"),
                tempRoot.resolve("maps"),
                () -> {});

        try (TrainingSandboxManager manager = new TrainingSandboxManager(hub, null, extMgr, logger)) {
            manager.start();
            TrainingSandboxServlet servlet = new TrainingSandboxServlet(hub, manager, logger);

            // 1. Operational mode returns fast {"sandboxMode": false}
            MockResp active = invoke(servlet, "GET", "/active", "operator1", Map.of(), null);
            assertEquals(200, active.status);
            JsonObject activeJson = JsonParser.parseString(active.bodyString()).getAsJsonObject();
            assertFalse(activeJson.get("sandboxMode").getAsBoolean());

            // 2. Simulation endpoints strictly blocked outside sandbox mode
            MockResp blockedInject = invoke(
                    servlet,
                    "POST",
                    "/inject",
                    "admin",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"scenario\":\"gamma_alarm\"}".getBytes(StandardCharsets.UTF_8));
            assertEquals(403, blockedInject.status);

            MockResp blockedSample = invoke(servlet, "GET", "/samples/tutorial-1-lane.csv", "admin", Map.of(), null);
            assertEquals(403, blockedSample.status);

            // 3. Host bridge allows authenticated status + idempotent start, while reserving stop/reset for Admin
            MockResp unauthHost = invoke(servlet, "GET", "/host", null, Map.of(), null);
            assertEquals(401, unauthHost.status);

            MockResp opHost = invoke(servlet, "GET", "/host", "operator1", Map.of(), null);
            assertEquals(200, opHost.status);
            JsonObject opHostJson = JsonParser.parseString(opHost.bodyString()).getAsJsonObject();
            assertFalse(opHostJson.get("canStopOrReset").getAsBoolean());

            MockResp adminHostNoAgent = invoke(servlet, "GET", "/host", "admin", Map.of(), null);
            assertEquals(200, adminHostNoAgent.status);
            JsonObject hostInit = JsonParser.parseString(adminHostNoAgent.bodyString()).getAsJsonObject();
            assertFalse(hostInit.get("agentActive").getAsBoolean());
            assertTrue(hostInit.get("canStopOrReset").getAsBoolean());
            assertTrue(hostInit.get("linuxStartCommand").getAsString().contains("oscar.sh sandbox start"));

            Files.writeString(
                    controlDir.resolve("status.json"),
                    "{\"agentActive\":true,\"sandboxRunning\":false,\"httpsPort\":8444,\"ttlMinutes\":120}",
                    StandardCharsets.UTF_8);

            // Operator can start (TTL clamped to 120m), but cannot stop or reset
            MockResp opStartReq = invoke(
                    servlet,
                    "POST",
                    "/host",
                    "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"action\":\"start\",\"httpsPort\":9444,\"ttlMinutes\":300}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, opStartReq.status);
            assertTrue(Files.isRegularFile(controlDir.resolve("request.json")));
            String queuedOp = Files.readString(controlDir.resolve("request.json"), StandardCharsets.UTF_8);
            assertTrue(queuedOp.contains("\"action\":\"start\""));
            assertTrue(queuedOp.contains("\"httpsPort\":8444"));
            assertTrue(queuedOp.contains("\"ttlMinutes\":120"));

            Files.deleteIfExists(controlDir.resolve("request.json"));
            Files.writeString(
                    controlDir.resolve("status.json"),
                    "{\"agentActive\":true,\"sandboxRunning\":true,\"httpsPort\":8444,\"ttlMinutes\":120,\"expiresAt\":\"2026-11-22T02:00:00Z\"}",
                    StandardCharsets.UTF_8);

            // Idempotent start when already running does NOT overwrite request.json or reset active work
            MockResp noopStart = invoke(
                    servlet,
                    "POST",
                    "/host",
                    "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"action\":\"start\"}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, noopStart.status);
            assertFalse(Files.exists(controlDir.resolve("request.json")));
            JsonObject noopJson = JsonParser.parseString(noopStart.bodyString()).getAsJsonObject();
            assertEquals("noop-already-running", noopJson.getAsJsonObject("activeJob").get("requestId").getAsString());

            MockResp opStopBlocked = invoke(
                    servlet,
                    "POST",
                    "/host",
                    "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"action\":\"stop\"}".getBytes(StandardCharsets.UTF_8));
            assertEquals(403, opStopBlocked.status);

            MockResp opResetBlocked = invoke(
                    servlet,
                    "POST",
                    "/host",
                    "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"action\":\"reset\"}".getBytes(StandardCharsets.UTF_8));
            assertEquals(403, opResetBlocked.status);

            MockResp adminStopReq = invoke(
                    servlet,
                    "POST",
                    "/host",
                    "admin",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"action\":\"stop\"}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, adminStopReq.status);
            assertTrue(Files.isRegularFile(controlDir.resolve("request.json")));
            String queuedStop = Files.readString(controlDir.resolve("request.json"), StandardCharsets.UTF_8);
            assertTrue(queuedStop.contains("\"action\":\"stop\""));
        }
    }

    @Test
    public void sampleAssetsValidateAgainstSpreadsheetPmTilesAndWcoUff3Parsers() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sandbox-samples-test-");

        assertEquals("SCFU8572724", TrainingSandboxEnvironment.CONTAINER_1);
        assertEquals("RSTU2402941", TrainingSandboxEnvironment.CONTAINER_2);
        assertEquals("SWT03", TrainingSandboxEnvironment.PLATE_1);
        assertEquals("M50M1", TrainingSandboxEnvironment.PLATE_2);

        // 1. Tutorial 1-lane CSV parses cleanly with archiveEnabled=true and passes strict retention validation
        SandboxSampleAssets.SamplePayload csvPayload = SandboxSampleAssets.buildSample(
                SandboxSampleAssets.FILE_TUTORIAL_CSV, 10099, 8554);
        assertNotNull(csvPayload);
        SpreadsheetParser parser = new SpreadsheetParser();
        List<LaneConfig> parsedLanes = parser.deserialize(new String(csvPayload.bytes(), StandardCharsets.UTF_8));
        assertEquals(1, parsedLanes.size());
        assertEquals("DemoLane01", parsedLanes.get(0).name);
        assertTrue(parsedLanes.get(0).name.length() <= 12);
        assertTrue(parser.getRetentionPolicyConfig().archiveEnabled);
        SpreadsheetHandler.validateRetentionPolicy(parser.getRetentionPolicyConfig(), null, true);

        // 1b. JNI H.264 synthetic moving tractor-trailer MP4 encodes cleanly with zero external CLI ffmpeg binary
        Path testMp4 = tempRoot.resolve("jni-container-test.mp4");
        SandboxRtspCameraStreamer.encodeSyntheticContainerMp4(
                testMp4,
                TrainingSandboxEnvironment.CONTAINER_1,
                TrainingSandboxEnvironment.PLATE_1,
                "DEMOLANE01 · NORTH GATE",
                SandboxRtspCameraStreamer.LANE1_CONTAINER_COLOR);
        assertTrue(Files.isRegularFile(testMp4));
        assertTrue("Expected non-trivial 75-frame H.264 MP4 payload", Files.size(testMp4) > 24_576L);

        // 2. Minimal PMTiles v3 archive passes strict header & bounds validation
        SandboxSampleAssets.SamplePayload pmPayload = SandboxSampleAssets.buildSample(
                SandboxSampleAssets.FILE_SAMPLE_PMTILES, 10099, 8554);
        assertNotNull(pmPayload);
        PmTilesHeader header = PmTilesHeader.parseHeaderBytes(pmPayload.bytes(), pmPayload.bytes().length);
        assertEquals(3, header.specVersion());
        assertEquals("png", header.tileType());

        // 2b. Sample Policy Pack JSON ships localized labels for all 11 OSCAR languages
        SandboxSampleAssets.SamplePayload policyPayload = SandboxSampleAssets.buildSample(
                SandboxSampleAssets.FILE_SAMPLE_POLICY, 10099, 8554);
        assertNotNull(policyPayload);
        String policyJson = new String(policyPayload.bytes(), StandardCharsets.UTF_8);
        for (String lang : List.of("en", "es", "fr", "el", "zh", "hi", "ar", "bn", "pt", "ru", "ur")) {
            assertTrue("Sample policy pack missing language " + lang, policyJson.contains("\"" + lang + "\":"));
        }

        // 3. WCO UFF 3.0 full-truck archive parses via UffZipReader + WcoUffParser with X-ray + HEMD + Manifest + N42 + OCR + Annotation
        Path uffDir = SandboxSampleAssets.populateLocalUffSampleShare(tempRoot);
        Path exactUff = uffDir.resolve(SandboxSampleAssets.UFF_UUID_EXACT + ".uff");
        Path normUff = uffDir.resolve(SandboxSampleAssets.UFF_UUID_NORM + ".uff");
        Path fuzzyUff = uffDir.resolve(SandboxSampleAssets.UFF_UUID_FUZZY + ".uff");
        assertTrue(Files.isRegularFile(exactUff));
        assertTrue(Files.isRegularFile(normUff));
        assertTrue(Files.isRegularFile(fuzzyUff));
        try (UffSeekableSource src = UffSeekableSource.fromLocalPath(exactUff)) {
            UffZipReader zip = UffZipReader.open(src);
            WcoUffModels.UffCaseMetadata meta = WcoUffParser.parseArchiveMetadata(
                    zip, exactUff.getFileName().toString(), exactUff.getFileName().toString(), Files.size(exactUff), System.currentTimeMillis());
            assertEquals(SandboxSampleAssets.UFF_UUID_EXACT, meta.uffUuid());
            assertEquals("3.0", meta.uffVersion());
            assertFalse("Expected embedded Trade Manifest PDF", meta.manifestEntryPath().isEmpty());
            assertEquals(1, meta.radiationFiles().size());
            assertEquals(2, meta.ocrResults().size());
            assertEquals(1, meta.xrayFiles().size());
            assertFalse(meta.xrayFiles().get(0).hemdEntryPath().isEmpty());
            assertEquals(4, meta.xrayFiles().get(0).zMaps().size());
            assertEquals(1, meta.annotations().size());
            assertTrue("Expected normalized [0..1] annotation bounds", meta.annotations().get(0).left() > 0.70 && meta.annotations().get(0).right() < 0.85);
            assertTrue(meta.allNormalizedVehicleIds().contains(TrainingSandboxEnvironment.CONTAINER_1));
            assertTrue(meta.allNormalizedVehicleIds().contains(TrainingSandboxEnvironment.PLATE_1));
        }

        String qaDirProp = System.getProperty("oscar.sandbox.exportQaDir");
        if (qaDirProp != null && !qaDirProp.isBlank()) {
            Path qaDir = java.nio.file.Paths.get(qaDirProp);
            Files.createDirectories(qaDir);
            Files.copy(testMp4, qaDir.resolve("lane1-transit-scfu8572724.mp4"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.copy(exactUff, qaDir.resolve("sample-cargo-uff3-scfu8572724.uff"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Test
    public void sandboxModeStreamsRapiscanClassifyNormAndGeneratesWatermarkedCompletionPdf() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sandbox-active-test-");
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");
        System.setProperty(TrainingSandboxManager.PROP_WORK_DIR, tempRoot.resolve("work").toString());
        System.setProperty("oscar.sandbox.rapiscanPort1", "0");
        System.setProperty("oscar.sandbox.rapiscanPort2", "0");
        System.setProperty("oscar.sandbox.webRelayPort1", "0");
        System.setProperty("oscar.sandbox.webRelayPort2", "0");
        System.setProperty("oscar.sandbox.skipRtsp", "true");
        System.setProperty("oscar.sandbox.skipAutoStage", "true");

        ISensorHub hub = buildMockHub(Map.of("operator1", List.of("operator")));
        var logger = LoggerFactory.getLogger(TrainingSandboxIntegrationTest.class);
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        cfg.nodeId = "sandbox-test-node";
        RuntimeExtensionsManager extMgr = new RuntimeExtensionsManager(
                hub,
                cfg,
                new EmlPluginHandler(hub, logger, cfg, tempRoot.resolve("eml")),
                logger,
                tempRoot.resolve("ext"),
                tempRoot.resolve("maps"),
                () -> {});

        try (TrainingSandboxManager manager = new TrainingSandboxManager(hub, null, extMgr, logger)) {
            manager.start();
            TrainingSandboxServlet servlet = new TrainingSandboxServlet(hub, manager, logger);

            // 1. Connect TCP client to loopback Rapiscan #1 and verify handshake + gamma_alarm injection
            int port = manager.getRapiscanPort1();
            assertTrue(port > 0);
            try (Socket client = new Socket("127.0.0.1", port)) {
                client.setSoTimeout(5_000);
                BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                List<String> initial = new ArrayList<>();
                for (int i = 0; i < 6; i++) {
                    initial.add(reader.readLine());
                }
                assertTrue(initial.stream().anyMatch(l -> l != null && l.startsWith("SG1,")));
                assertTrue(initial.stream().anyMatch(l -> l != null && l.startsWith("SN1,")));

                MockResp injectResp = invoke(
                        servlet,
                        "POST",
                        "/inject",
                        "operator1",
                        Map.of("X-Requested-With", "XMLHttpRequest"),
                        "{\"scenario\":\"gamma_alarm\",\"laneSlot\":1}".getBytes(StandardCharsets.UTF_8));
                assertEquals(200, injectResp.status);

                List<String> occupancyLines = new ArrayList<>();
                long deadline = System.currentTimeMillis() + 6_000L;
                while (System.currentTimeMillis() < deadline) {
                    String line = reader.readLine();
                    if (line == null) {
                        break;
                    }
                    occupancyLines.add(line);
                    if (line.startsWith("GX,")) {
                        break;
                    }
                }
                assertTrue(occupancyLines.stream().anyMatch(l -> l.startsWith("GA,")));
                assertTrue(occupancyLines.stream().anyMatch(l -> l.startsWith("GX,")));

                // Verify fault_tamper + clear_faults broadcasts TT followed by TC + clean GB/NB restoration
                MockResp tamperResp = invoke(
                        servlet,
                        "POST",
                        "/inject",
                        "operator1",
                        Map.of("X-Requested-With", "XMLHttpRequest"),
                        "{\"scenario\":\"fault_tamper\",\"laneSlot\":1}".getBytes(StandardCharsets.UTF_8));
                assertEquals(200, tamperResp.status);

                MockResp clearResp = invoke(
                        servlet,
                        "POST",
                        "/inject",
                        "operator1",
                        Map.of("X-Requested-With", "XMLHttpRequest"),
                        "{\"scenario\":\"clear_faults\",\"laneSlot\":1}".getBytes(StandardCharsets.UTF_8));
                assertEquals(200, clearResp.status);

                List<String> faultLines = new ArrayList<>();
                long clearDeadline = System.currentTimeMillis() + 2_500L;
                int clearConfirmations = 0;
                while (System.currentTimeMillis() < clearDeadline && clearConfirmations < 2) {
                    String line = reader.readLine();
                    if (line == null) {
                        break;
                    }
                    faultLines.add(line);
                    if ("TC".equals(line.trim())) {
                        clearConfirmations++;
                    }
                }
                assertTrue(faultLines.contains("TT"));
                assertTrue("Expected initial + confirmation TC frames on clear_faults", clearConfirmations >= 2);
                assertTrue(faultLines.stream().anyMatch(l -> l.startsWith("GB,186,190,188,186")));

                // Verify SandboxEmlTrainingAlgorithm keeps asymmetric gamma_alarm as INVESTIGATE,
                // while uniform 4-panel NORM cargo auto-releases as RELEASE (Code 9999)
                SandboxEmlTrainingAlgorithm eml = new SandboxEmlTrainingAlgorithm();
                EmlLaneParameters params = new EmlLaneParameters("DemoLane01", 1, true, 4.8, 5, 1);
                EmlEvaluationResult threatEval = eml.evaluate(params, occupancyLines);
                assertNotNull(threatEval);
                assertFalse(threatEval.isAutoReleaseNonThreat());

                List<String> normLines = List.of(
                        "NB,1,0,1,0",
                        "GB,186,190,188,186",
                        "GS,39,40,39,38",
                        "GA,128,132,130,126",
                        "GA,129,131,130,127",
                        "GA,130,132,129,128",
                        "GA,128,131,130,127",
                        "GA,127,130,129,126",
                        "GA,128,131,130,128",
                        "GX,102,1000");
                EmlEvaluationResult normEval = eml.evaluate(params, normLines);
                assertNotNull(normEval);
                assertTrue(normEval.isAutoReleaseNonThreat());
            }

            // 1b. Verify SandboxWebRelayLoopbackServer responds to WebRelayQuadClient (Lab 3.5)
            int wrPort = manager.getWebRelayPort1();
            assertTrue(wrPort > 0);
            WebRelayQuadClient wrClient = new WebRelayQuadClient();
            WebRelayQuadClient.EndpointSpec wrEndpoint = new WebRelayQuadClient.EndpointSpec("127.0.0.1", wrPort, "", "");
            var initSnap = wrClient.readState(wrEndpoint);
            assertTrue(initSnap.online());
            assertTrue(initSnap.isPassThrough());
            var armedSnap = wrClient.setArmedIntercept(wrEndpoint);
            assertTrue(armedSnap.isArmedIntercept());
            var pulseSnap = wrClient.pulseIndicators(wrEndpoint, true, false, 1);
            assertTrue(pulseSnap.isGammaIndicatorActive());
            assertFalse(pulseSnap.isNeutronIndicatorActive());
            var passSnap = wrClient.setPassThrough(wrEndpoint);
            assertTrue(passSnap.isPassThrough());

            // 2. Render 1-page PDF Training Completion Certificate and verify watermark text
            String certBody = """
                    {
                      "traineeName": "Alex Gatehouse",
                      "completedLabs": [
                        {"trackId": "operator", "labId": "op-1", "title": "Priority Queue & 5-Frame Adjudication", "status": "verified"},
                        {"trackId": "operator", "labId": "op-2", "title": "NORM Code 9999 vs Neutron Safety", "status": "verified"}
                      ]
                    }
                    """;
            MockResp certResp = invoke(
                    servlet,
                    "POST",
                    "/certificate",
                    "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    certBody.getBytes(StandardCharsets.UTF_8));
            assertEquals(200, certResp.status);
            assertEquals("application/pdf", certResp.contentType);
            byte[] pdfBytes = certResp.body.toByteArray();
            assertTrue(pdfBytes.length > 1000);
            try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
                assertEquals(1, doc.getNumberOfPages());
                String text = new PDFTextStripper().getText(doc);
                assertTrue(text.contains("TRAINING SANDBOX"));
                assertTrue(text.contains("Alex Gatehouse"));
                assertTrue(text.contains("Priority Queue"));
            }
        }
    }

    @Test
    public void sandboxRs350LoopbackStreamsValidStxEtxN42FramesAndReportsMobileDetectorConfigured() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sandbox-rs350-test-");
        var logger = LoggerFactory.getLogger(TrainingSandboxIntegrationTest.class);

        // 1. Strictly inert outside OSCAR_SANDBOX_MODE=true (never binds any port)
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "false");
        try (SandboxRs350LoopbackServer inert = new SandboxRs350LoopbackServer(0, "InertWalker", logger)) {
            inert.start();
            assertFalse("Expected RS-350 loopback server to stay inert outside sandbox mode", inert.isRunning());
        }

        // 2. Occupy a loopback port to verify collision-safe ephemeral port fallback
        try (ServerSocket occupiedSocket = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            int occupiedPort = occupiedSocket.getLocalPort();
            System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");
            System.setProperty(TrainingSandboxManager.PROP_WORK_DIR, tempRoot.resolve("work").toString());
            System.setProperty("oscar.sandbox.rapiscanPort1", "0");
            System.setProperty("oscar.sandbox.rapiscanPort2", "0");
            System.setProperty("oscar.sandbox.webRelayPort1", "0");
            System.setProperty("oscar.sandbox.webRelayPort2", "0");
            System.setProperty("oscar.sandbox.rs350Port", String.valueOf(occupiedPort));
            System.setProperty("oscar.sandbox.skipRtsp", "true");
            System.setProperty("oscar.sandbox.skipAutoStage", "true");

            SensorHub realHub = new SensorHub();
            realHub.start();
            try {
                OSCARServiceConfig cfg = new OSCARServiceConfig();
                cfg.nodeId = "sandbox-rs350-node";
                RuntimeExtensionsManager extMgr = new RuntimeExtensionsManager(
                        realHub,
                        cfg,
                        new EmlPluginHandler(realHub, logger, cfg, tempRoot.resolve("eml")),
                        logger,
                        tempRoot.resolve("ext"),
                        tempRoot.resolve("maps"),
                        () -> {});

                try (TrainingSandboxManager manager = new TrainingSandboxManager(realHub, null, extMgr, logger)) {
                    manager.start();
                    TrainingSandboxServlet servlet = new TrainingSandboxServlet(realHub, manager, logger);

                    int rs350Port = manager.getRs350Port();
                    assertTrue(rs350Port > 0);
                    assertNotEquals("Expected fallback port when requested port is busy", occupiedPort, rs350Port);

                    // 3. Read live STX..ETX frames over TCP and unmarshal via RADHelper + namespace-aware DOM
                    RADHelper radHelper = new RADHelper();
                    try (Socket sock = new Socket("127.0.0.1", rs350Port)) {
                        sock.setSoTimeout(5_000);
                        InputStream in = sock.getInputStream();

                        String frame1Xml = readSingleStxEtxFrame(in);
                        String frame2Xml = readSingleStxEtxFrame(in);
                        assertNotNull(radHelper.getRadInstrumentData(frame1Xml));
                        assertNotNull(radHelper.getRadInstrumentData(frame2Xml));

                        Document dom1 = parseXmlDom(frame1Xml);
                        Document dom2 = parseXmlDom(frame2Xml);
                        assertEquals(SandboxRs350LoopbackServer.N42_NAMESPACE, dom1.getDocumentElement().getNamespaceURI());
                        assertEquals("WALKER1", firstTagText(dom1, "RadInstrumentIdentifier"));
                        assertEquals("RS-350", firstTagText(dom1, "RadInstrumentModelName"));

                        NodeList spectra1 = dom1.getElementsByTagNameNS(SandboxRs350LoopbackServer.N42_NAMESPACE, "Spectrum");
                        assertTrue("Initial bootstrap frame must carry Background + Foreground spectra", spectra1.getLength() >= 4);
                        String fgLinChannels = firstSpectrumChannelDataById(dom1, "FgLin");
                        String fgCmpChannels = firstSpectrumChannelDataById(dom1, "FgCmp");
                        assertEquals(1024, fgLinChannels.trim().split("\\s+").length);
                        assertEquals(256, fgCmpChannels.trim().split("\\s+").length);

                        double lat1 = Double.parseDouble(firstTagText(dom1, "LatitudeValue"));
                        double lon1 = Double.parseDouble(firstTagText(dom1, "LongitudeValue"));
                        double lat2 = Double.parseDouble(firstTagText(dom2, "LatitudeValue"));
                        double lon2 = Double.parseDouble(firstTagText(dom2, "LongitudeValue"));
                        assertTrue(lat1 > 35.92);
                        assertTrue(lon1 < -84.30);
                        boolean moved = Math.abs(lat2 - lat1) > 1e-6 || Math.abs(lon2 - lon1) > 1e-6;
                        assertTrue("Expected walker GPS position to advance across 1 Hz frames", moved);
                    }

                    // 4. Verify Cs-137 hotspot frame emits <DerivedData> + <AnalysisResults><RadAlarm> and unmarshals cleanly
                    SandboxRs350LoopbackServer walkerServer = manager.getRs350LoopbackServer();
                    assertNotNull(walkerServer);
                    String hotspotXml = walkerServer.buildDocumentXml(
                            SandboxRs350LoopbackServer.HOTSPOT_LAT,
                            SandboxRs350LoopbackServer.HOTSPOT_LON,
                            96.0,
                            false,
                            Instant.parse("2026-10-18T12:00:05Z"));
                    assertNotNull(radHelper.getRadInstrumentData(hotspotXml));
                    Document alarmDom = parseXmlDom(hotspotXml);
                    assertEquals("Alarm", firstTagText(alarmDom, "Remark"));
                    assertEquals("Gamma", firstTagText(alarmDom, "RadAlarmCategoryCode"));
                    assertEquals("Cs-137", firstTagText(alarmDom, "RadAlarmDescription"));

                    // 5. Verify mobileDetectorConfigured is false before adding/starting MobileDetectorSystem,
                    // remains false when loaded unstarted, and becomes true once MobileDetectorSystem is started
                    MockResp beforeResp = invoke(servlet, "GET", "/active", "admin", Map.of(), null);
                    assertEquals(200, beforeResp.status);
                    JsonObject beforeVer = JsonParser.parseString(beforeResp.bodyString())
                            .getAsJsonObject()
                            .getAsJsonObject("verification");
                    assertFalse(beforeVer.get("mobileDetectorConfigured").getAsBoolean());
                    assertEquals(0, beforeVer.get("mobileDetectorCount").getAsInt());

                    var reg = realHub.getModuleRegistry();
                    MobileDetectorConfig mobileCfg = (MobileDetectorConfig) reg.createModuleConfig(new MobileDetectorDescriptor());
                    mobileCfg.id = UUID.randomUUID().toString();
                    mobileCfg.name = "PatrolRS350";
                    mobileCfg.uniqueID = "patrol-rs350";
                    mobileCfg.autoStart = false;
                    RS350RPMConfig rs350Cfg = new RS350RPMConfig();
                    rs350Cfg.remoteHost = "127.0.0.1";
                    rs350Cfg.remotePort = rs350Port;
                    mobileCfg.detectorConfig = rs350Cfg;

                    MobileDetectorSystem mobile = (MobileDetectorSystem) reg.loadModule(mobileCfg);
                    MockResp loadedNotStartedResp = invoke(servlet, "GET", "/active", "admin", Map.of(), null);
                    JsonObject loadedVer = JsonParser.parseString(loadedNotStartedResp.bodyString())
                            .getAsJsonObject()
                            .getAsJsonObject("verification");
                    assertFalse("Unstarted MobileDetectorSystem must not prematurely verify lab",
                            loadedVer.get("mobileDetectorConfigured").getAsBoolean());
                    assertEquals(1, loadedVer.get("mobileDetectorCount").getAsInt());

                    reg.startModule(mobileCfg.id);
                    assertTrue(mobile.waitForState(ModuleEvent.ModuleState.STARTED, 10_000L));

                    MockResp startedResp = invoke(servlet, "GET", "/active", "admin", Map.of(), null);
                    JsonObject startedJson = JsonParser.parseString(startedResp.bodyString()).getAsJsonObject();
                    JsonObject startedVer = startedJson.getAsJsonObject("verification");
                    assertTrue("Started MobileDetectorSystem must report mobileDetectorConfigured=true",
                            startedVer.get("mobileDetectorConfigured").getAsBoolean());
                    assertEquals(1, startedVer.get("onlineMobileDetectorCount").getAsInt());
                    assertEquals(rs350Port, startedJson.getAsJsonObject("loopbackEndpoints").get("rs350Port").getAsInt());

                    // 6. SubsystemHealthManager immediately includes newly loaded MobileDetectorSystem in mobileUnits
                    Path healthStateDir = tempRoot.resolve("mobile-health-state");
                    Files.createDirectories(healthStateDir);
                    var mobileHealthMgr = new com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager(
                            realHub, cfg, healthStateDir, logger);
                    Map<String, Object> healthPayload = mobileHealthMgr.getSubsystemsPayload(null, null, false, 30);
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> mobileUnits = (List<Map<String, Object>>) healthPayload.get("mobileUnits");
                    assertNotNull(mobileUnits);
                    assertEquals("Expected newly loaded PatrolRS350 immediately in mobileUnits", 1, mobileUnits.size());
                    assertEquals("PatrolRS350", mobileUnits.get(0).get("label"));
                    assertEquals("RS-350", mobileUnits.get(0).get("deviceModel"));
                }
            } finally {
                realHub.stop();
            }
        }
    }

    @Test
    public void hostControlBridgeSupportsBoundedExtendForAllUsersAndBlocksLifecycleActionsInsideSandbox() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sandbox-extend-test-");
        Path controlDir = tempRoot.resolve("sandbox-control");
        Files.createDirectories(controlDir);

        long nowSec = java.time.Instant.now().getEpochSecond();
        long initialExpiry = nowSec + 3600L;
        String runningStatus = "{\"agentActive\":true,\"sandboxRunning\":true,\"httpsPort\":8444,\"ttlMinutes\":120,\"expiresEpochSeconds\":" + initialExpiry + "}";
        Files.writeString(controlDir.resolve("status.json"), runningStatus, StandardCharsets.UTF_8);

        var logger = LoggerFactory.getLogger(TrainingSandboxIntegrationTest.class);
        SandboxHostControlBridge bridge = new SandboxHostControlBridge(controlDir, logger);

        // Non-admin user on operational console can submit extend (clamped to 120 minutes)
        JsonObject extendBody = new JsonObject();
        extendBody.addProperty("action", "extend");
        extendBody.addProperty("extendMinutes", 300);
        JsonObject queued = bridge.submitAction(extendBody, "operator1", false);
        assertEquals("QUEUED", queued.getAsJsonObject("activeJob").get("state").getAsString());
        String reqRaw = Files.readString(controlDir.resolve("request.json"), StandardCharsets.UTF_8);
        JsonObject reqJson = JsonParser.parseString(reqRaw).getAsJsonObject();
        assertEquals("extend", reqJson.get("action").getAsString());
        assertEquals(120, reqJson.get("extendMinutes").getAsInt());

        // Inside sandbox mode, stop/reset/start must be rejected, while extend remains allowed
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");
        System.setProperty(SandboxHostControlBridge.PROP_CONTROL_DIR, controlDir.toString());
        try {
            JsonObject stopBody = new JsonObject();
            stopBody.addProperty("action", "stop");
            boolean blocked = false;
            try {
                bridge.submitAction(stopBody, "admin", true);
            } catch (SecurityException expected) {
                blocked = true;
            }
            assertTrue("stop must be rejected inside sandbox mode", blocked);

            // Simulate host updating status.json with extended expiry (+2h)
            long extendedExpiry = nowSec + 10_800L;
            Files.writeString(
                    controlDir.resolve("status.json"),
                    "{\"agentActive\":true,\"sandboxRunning\":true,\"httpsPort\":8444,\"ttlMinutes\":240,\"expiresEpochSeconds\":" + extendedExpiry + "}",
                    StandardCharsets.UTF_8);

            ISensorHub hub = buildMockHub(Map.of("operator1", List.of("operator")));
            TrainingSandboxManager manager = new TrainingSandboxManager(hub, null, null, logger);
            Map<String, Object> activeStatus = manager.getSandboxActiveStatus();
            assertEquals(Boolean.TRUE, activeStatus.get("canExtend"));
            assertTrue(((Number) activeStatus.get("expiresEpochSeconds")).longValue() >= extendedExpiry);
            assertTrue(((Number) activeStatus.get("remainingSeconds")).longValue() > 9_000L);
        } finally {
            System.clearProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE);
            System.clearProperty(SandboxHostControlBridge.PROP_CONTROL_DIR);
        }
    }

    @Test
    public void cameraStreamerRendersAndEncodesThreeVisuallyDistinctVehicleProfiles() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sandbox-vehicles-test-");

        // 1. Verify scenario-to-vehicle-profile synchronization
        assertEquals(SandboxRtspCameraStreamer.VehicleProfile.CONTAINER_TRUCK,
                SandboxRtspCameraStreamer.resolveVehicleProfileForScenario("gamma_alarm"));
        assertEquals(SandboxRtspCameraStreamer.VehicleProfile.CONTAINER_TRUCK,
                SandboxRtspCameraStreamer.resolveVehicleProfileForScenario("neutron_alarm"));
        assertEquals(SandboxRtspCameraStreamer.VehicleProfile.CONTAINER_TRUCK,
                SandboxRtspCameraStreamer.resolveVehicleProfileForScenario("extended_9998"));
        assertEquals(SandboxRtspCameraStreamer.VehicleProfile.CONTAINER_TRUCK,
                SandboxRtspCameraStreamer.resolveVehicleProfileForScenario("extended_occupancy"));
        assertEquals(SandboxRtspCameraStreamer.VehicleProfile.CONTAINER_TRUCK,
                SandboxRtspCameraStreamer.resolveVehicleProfileForScenario(null));
        assertEquals(SandboxRtspCameraStreamer.VehicleProfile.BULK_CARGO_NORM,
                SandboxRtspCameraStreamer.resolveVehicleProfileForScenario("norm_9999"));
        assertEquals(SandboxRtspCameraStreamer.VehicleProfile.BULK_CARGO_NORM,
                SandboxRtspCameraStreamer.resolveVehicleProfileForScenario("norm_eml"));
        assertEquals(SandboxRtspCameraStreamer.VehicleProfile.PASSENGER_CAR,
                SandboxRtspCameraStreamer.resolveVehicleProfileForScenario("clean_pass"));
        assertEquals(SandboxRtspCameraStreamer.VehicleProfile.PASSENGER_CAR,
                SandboxRtspCameraStreamer.resolveVehicleProfileForScenario("medical_alarm"));

        // 2. Render mid-portal frames for all 3 profiles at 1280x720 and assert strong visual distinctness
        java.awt.image.BufferedImage truckFrame = SandboxRtspCameraStreamer.renderPortalSceneFrame(
                36, 75,
                TrainingSandboxEnvironment.CONTAINER_1, TrainingSandboxEnvironment.PLATE_1,
                "DEMOLANE01 · NORTH GATE",
                SandboxRtspCameraStreamer.LANE1_CONTAINER_COLOR, SandboxRtspCameraStreamer.LANE1_CAB_COLOR,
                SandboxRtspCameraStreamer.VehicleProfile.CONTAINER_TRUCK, 1, false);
        java.awt.image.BufferedImage bulkFrame = SandboxRtspCameraStreamer.renderPortalSceneFrame(
                36, 75,
                SandboxRtspCameraStreamer.NORM_CARGO_LABEL, TrainingSandboxEnvironment.PLATE_1,
                "DEMOLANE01 · NORTH GATE",
                SandboxRtspCameraStreamer.BULK_NORM_BLOCK_COLOR, SandboxRtspCameraStreamer.BULK_NORM_CAB_COLOR,
                SandboxRtspCameraStreamer.VehicleProfile.BULK_CARGO_NORM, 3, false);
        java.awt.image.BufferedImage carFrame = SandboxRtspCameraStreamer.renderPortalSceneFrame(
                30, 60,
                "", SandboxRtspCameraStreamer.PASSENGER_CAR_PLATE,
                "DEMOLANE01 · NORTH GATE",
                SandboxRtspCameraStreamer.PASSENGER_CAR_BODY_COLOR, SandboxRtspCameraStreamer.PASSENGER_CAR_TRIM_COLOR,
                SandboxRtspCameraStreamer.VehicleProfile.PASSENGER_CAR, 4, false);

        assertEquals(SandboxRtspCameraStreamer.WIDTH, truckFrame.getWidth());
        assertEquals(SandboxRtspCameraStreamer.HEIGHT, truckFrame.getHeight());
        assertEquals(SandboxRtspCameraStreamer.WIDTH, bulkFrame.getWidth());
        assertEquals(SandboxRtspCameraStreamer.HEIGHT, bulkFrame.getHeight());
        assertEquals(SandboxRtspCameraStreamer.WIDTH, carFrame.getWidth());
        assertEquals(SandboxRtspCameraStreamer.HEIGHT, carFrame.getHeight());

        double diffTruckVsBulk = fractionDifferingPixels(truckFrame, bulkFrame);
        double diffTruckVsCar = fractionDifferingPixels(truckFrame, carFrame);
        double diffBulkVsCar = fractionDifferingPixels(bulkFrame, carFrame);
        assertTrue("Expected CONTAINER_TRUCK and BULK_CARGO_NORM to differ visually (>=15%), got " + diffTruckVsBulk,
                diffTruckVsBulk >= 0.15);
        assertTrue("Expected CONTAINER_TRUCK and PASSENGER_CAR to differ visually (>=18%), got " + diffTruckVsCar,
                diffTruckVsCar >= 0.18);
        assertTrue("Expected BULK_CARGO_NORM and PASSENGER_CAR to differ visually (>=15%), got " + diffBulkVsCar,
                diffBulkVsCar >= 0.15);

        // 3. Encode MP4 clips for BULK_CARGO_NORM and PASSENGER_CAR via in-process JNI H.264 encoder
        Path bulkMp4 = tempRoot.resolve("bulk-norm-test.mp4");
        Path carMp4 = tempRoot.resolve("passenger-car-test.mp4");
        SandboxRtspCameraStreamer.encodeSyntheticVehicleMp4(
                bulkMp4, SandboxRtspCameraStreamer.VehicleProfile.BULK_CARGO_NORM,
                SandboxRtspCameraStreamer.NORM_CARGO_LABEL, TrainingSandboxEnvironment.PLATE_1,
                "DEMOLANE01 · NORTH GATE", SandboxRtspCameraStreamer.BULK_NORM_BLOCK_COLOR);
        SandboxRtspCameraStreamer.encodeSyntheticVehicleMp4(
                carMp4, SandboxRtspCameraStreamer.VehicleProfile.PASSENGER_CAR,
                "", SandboxRtspCameraStreamer.PASSENGER_CAR_PLATE,
                "DEMOLANE01 · NORTH GATE", SandboxRtspCameraStreamer.PASSENGER_CAR_BODY_COLOR);

        assertTrue(Files.isRegularFile(bulkMp4) && Files.size(bulkMp4) > 20_000L);
        assertTrue(Files.isRegularFile(carMp4) && Files.size(carMp4) > 16_000L);
    }

    @Test
    public void medicalAlarmSopVerificationAndPdfDynamicVersionBackticksAndOwnerFallback() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sandbox-v439-test-");
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");
        System.setProperty(TrainingSandboxManager.PROP_WORK_DIR, tempRoot.resolve("work").toString());
        System.setProperty("oscar.sandbox.rapiscanPort1", "0");
        System.setProperty("oscar.sandbox.rapiscanPort2", "0");
        System.setProperty("oscar.sandbox.webRelayPort1", "0");
        System.setProperty("oscar.sandbox.webRelayPort2", "0");
        System.setProperty("oscar.sandbox.rs350Port", "0");
        System.setProperty("oscar.sandbox.skipRtsp", "true");
        System.setProperty("oscar.sandbox.skipAutoStage", "true");

        ISensorHub hub = buildMockHub(Map.of(
                "admin", List.of("admin"),
                "operator1", List.of("operator")
        ));
        var logger = LoggerFactory.getLogger(TrainingSandboxIntegrationTest.class);
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        cfg.nodeId = "sandbox-v439-node";
        RuntimeExtensionsManager extMgr = new RuntimeExtensionsManager(
                hub,
                cfg,
                new EmlPluginHandler(hub, logger, cfg, tempRoot.resolve("eml")),
                logger,
                tempRoot.resolve("ext"),
                tempRoot.resolve("maps"),
                () -> {});

        try (TrainingSandboxManager manager = new TrainingSandboxManager(hub, null, extMgr, logger)) {
            manager.start();
            TrainingSandboxServlet servlet = new TrainingSandboxServlet(hub, manager, logger);

            // 1. Sample SOP asset is listed, downloadable, and toggles verification.sopPackActive
            assertTrue(SandboxSampleAssets.listAvailableSamples().stream()
                    .anyMatch(s -> SandboxSampleAssets.FILE_SAMPLE_SOP.equals(s.get("fileName"))));
            MockResp sopSampleResp = invoke(servlet, "GET", "/samples/" + SandboxSampleAssets.FILE_SAMPLE_SOP, "operator1", Map.of(), null);
            assertEquals(200, sopSampleResp.status);

            assertEquals(Boolean.FALSE, manager.buildVerificationSnapshot().get("sopPackActive"));
            extMgr.uploadSopPack(SandboxSampleAssets.FILE_SAMPLE_SOP, sopSampleResp.body.toByteArray());
            assertEquals(Boolean.TRUE, manager.buildVerificationSnapshot().get("sopPackActive"));
            extMgr.resetSopPack();
            assertEquals(Boolean.FALSE, manager.buildVerificationSnapshot().get("sopPackActive"));

            // 2. medical_alarm scenario injects PASSENGER_CAR visual, emits GA+GX (no NA), and stays INVESTIGATE for Code 3
            try (Socket client = new Socket("127.0.0.1", manager.getRapiscanPort1())) {
                client.setSoTimeout(5_000);
                BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                for (int i = 0; i < 6; i++) {
                    reader.readLine();
                }

                MockResp medResp = invoke(
                        servlet, "POST", "/inject", "operator1",
                        Map.of("X-Requested-With", "XMLHttpRequest"),
                        "{\"scenario\":\"medical_alarm\",\"laneSlot\":1}".getBytes(StandardCharsets.UTF_8));
                assertEquals(200, medResp.status);
                JsonObject medJson = JsonParser.parseString(medResp.bodyString()).getAsJsonObject();
                assertEquals("PASSENGER_CAR", medJson.get("vehicleProfile").getAsString());

                List<String> lines = new ArrayList<>();
                long deadline = System.currentTimeMillis() + 6_000L;
                while (System.currentTimeMillis() < deadline) {
                    String line = reader.readLine();
                    if (line == null) {
                        break;
                    }
                    lines.add(line);
                    if (line.startsWith("GX,")) {
                        break;
                    }
                }
                assertTrue("Expected gamma alarm slices for medical_alarm", lines.stream().anyMatch(l -> l.startsWith("GA,")));
                assertFalse("Expected zero neutron alarm slices for medical_alarm", lines.stream().anyMatch(l -> l.startsWith("NA,")));
                assertTrue("Expected GX end marker for medical_alarm", lines.stream().anyMatch(l -> l.startsWith("GX,")));

                SandboxEmlTrainingAlgorithm eml = new SandboxEmlTrainingAlgorithm();
                EmlEvaluationResult eval = eml.evaluate(new EmlLaneParameters("DemoLane01", 1, true, 4.8, 5, 1), lines);
                assertNotNull(eval);
                assertFalse("medical_alarm must stay in operator queue (INVESTIGATE) for Code 3 practice",
                        eval.isAutoReleaseNonThreat());
            }

            // 3. PDF completion record uses dynamic live OSCAR version (never hardcoded 4.0.0),
            // strips raw Markdown backticks, and fills academyOwner / authenticated username when blank or default
            System.clearProperty(SystemUpdateHostBridge.PROP_CURRENT_VERSION);
            System.clearProperty("oscar.version");
            String resolvedDefaultVersion = TrainingSandboxManager.resolveLiveOscarVersion();
            assertNotNull(resolvedDefaultVersion);
            assertFalse(resolvedDefaultVersion.isBlank());
            assertNotEquals("4.0.0", resolvedDefaultVersion);
            String envVer = System.getenv("OSCAR_VERSION");
            if ((envVer == null || envVer.isBlank() || "local".equalsIgnoreCase(envVer.trim()))
                    && !Files.isRegularFile(java.nio.file.Paths.get("/opt/oscar/changelog.md"))
                    && !Files.isRegularFile(java.nio.file.Paths.get("changelog.md"))) {
                assertEquals("4.6.5", resolvedDefaultVersion);
            }

            System.setProperty(SystemUpdateHostBridge.PROP_CURRENT_VERSION, "v4.4.2");
            System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_MODE, "true");
            System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_OWNER, "academy.jane");
            String backtickCertBody = """
                    {
                      "traineeName": "OSCAR Trainee",
                      "completedLabs": [
                        {"trackId": "operator", "labId": "`op-2`", "title": "Inject `norm_eml` & Verify `Code 9999` on `/event-log`", "status": "verified"}
                      ]
                    }
                    """;
            MockResp ownerCertResp = invoke(
                    servlet, "POST", "/certificate", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    backtickCertBody.getBytes(StandardCharsets.UTF_8));
            assertEquals(200, ownerCertResp.status);
            try (PDDocument doc = Loader.loadPDF(ownerCertResp.body.toByteArray())) {
                String text = new PDFTextStripper().getText(doc);
                assertTrue("Expected dynamic version 4.4.2 in PDF header, got:\n" + text,
                        text.contains("OSCAR 4.4.2 Hands-On Training Completion Record"));
                assertFalse("Must never contain hardcoded 4.0.0 header",
                        text.contains("OSCAR 4.0.0 Hands-On Training Completion Record"));
                assertTrue("Expected Academy owner pre-filled on PDF", text.contains("academy.jane"));
                assertTrue("Expected stripped lab title text", text.contains("Inject norm_eml"));
                assertFalse("Expected zero raw Markdown backticks in PDF text", text.contains("`"));
            }

            // 4. Without Academy owner, blank traineeName falls back to authenticated user ("operator1")
            System.clearProperty(TrainingSandboxEnvironment.PROP_ACADEMY_MODE);
            System.clearProperty(TrainingSandboxEnvironment.PROP_ACADEMY_OWNER);
            MockResp authFallbackCert = invoke(
                    servlet, "POST", "/certificate", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"traineeName\":\"\",\"completedLabs\":[]}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, authFallbackCert.status);
            try (PDDocument doc = Loader.loadPDF(authFallbackCert.body.toByteArray())) {
                String text = new PDFTextStripper().getText(doc);
                assertTrue("Expected authenticated user fallback on PDF", text.contains("operator1"));
            }

            // 5. Filtered 22-lab completion list (e.g., op-5 Cargo UFF hidden by org trainingFlow) uses
            //    exact visible lab count denominator ("20 / 22", never hardcoded "23") with zero backticks
            StringBuilder filtered22 = new StringBuilder("{\"traineeName\":\"Port Trainee\",\"completedLabs\":[");
            for (int i = 1; i <= 22; i++) {
                if (i > 1) filtered22.append(',');
                String status = (i <= 20) ? "verified" : "pending";
                filtered22.append("{\"trackId\":\"operator\",\"labId\":\"lab-").append(i)
                        .append("\",\"title\":\"Module `").append(i).append("` Verification\",\"status\":\"")
                        .append(status).append("\"}");
            }
            filtered22.append("]}");
            MockResp filteredCertResp = invoke(
                    servlet, "POST", "/certificate", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    filtered22.toString().getBytes(StandardCharsets.UTF_8));
            assertEquals(200, filteredCertResp.status);
            try (PDDocument doc = Loader.loadPDF(filteredCertResp.body.toByteArray())) {
                String text = new PDFTextStripper().getText(doc);
                assertTrue("Expected visible denominator '20 / 22' in PDF, got:\n" + text,
                        text.contains("20 / 22"));
                assertFalse("PDF must never hardcode '/ 23' when 22 visible labs were submitted",
                        text.contains("/ 23"));
                assertFalse("Expected zero Markdown backticks in filtered 22-lab PDF", text.contains("`"));
            }
        }
    }

    @Test
    public void rapiscanQuiesceAndResetSilentlyCancelsActiveOccupancyWithoutTrailingGx() throws Exception {
        var logger = LoggerFactory.getLogger(TrainingSandboxIntegrationTest.class);
        try (SandboxRapiscanLoopbackServer server = new SandboxRapiscanLoopbackServer(0, "lane1-quiesce", logger)) {
            server.start();
            try (Socket client = new Socket("127.0.0.1", server.getListeningPort())) {
                client.setSoTimeout(700);
                BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                for (int i = 0; i < 6; i++) {
                    reader.readLine();
                }

                // Start a long extended_occupancy (65s) and wait for the first GS slice
                server.injectScenarioAsync("extended_9998");
                boolean sawGs = false;
                long waitGsDeadline = System.currentTimeMillis() + 3_000L;
                while (System.currentTimeMillis() < waitGsDeadline) {
                    String line = reader.readLine();
                    if (line != null && line.startsWith("GS,")) {
                        sawGs = true;
                        break;
                    }
                }
                assertTrue("Expected extended_9998 occupancy to start streaming GS slices", sawGs);

                // Quiesce silently (as stageTrack does before removing lanes) — must abort without emitting GX
                server.quiesceAndResetSilently();
                assertFalse("Expected busyOccupancy cleared after quiesceAndResetSilently", server.isBusyOccupancy());
                assertFalse("Expected fault/tamper cleared after quiesceAndResetSilently", server.hasActiveFaultOrTamper());

                List<String> postQuiesceLines = new ArrayList<>();
                long drainDeadline = System.currentTimeMillis() + 500L;
                while (System.currentTimeMillis() < drainDeadline) {
                    try {
                        String line = reader.readLine();
                        if (line == null) {
                            break;
                        }
                        postQuiesceLines.add(line);
                    } catch (java.net.SocketTimeoutException ignored) {
                        break;
                    }
                }
                assertFalse("quiesceAndResetSilently must NOT emit a trailing GX completion record during teardown: " + postQuiesceLines,
                        postQuiesceLines.stream().anyMatch(l -> l.startsWith("GX,")));
            }
        }
    }

    @Test
    public void specialtyTrackUpsDrillMysteryTriageAndNonLatinCertificateProvenanceWorkEndToEnd() throws Exception {
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");
        System.setProperty("oscar.sandbox.skipAutoStage", "true");
        System.setProperty("oscar.sandbox.skipRtsp", "true");
        System.setProperty("oscar.sandbox.rapiscanPort1", "0");
        System.setProperty("oscar.sandbox.rapiscanPort2", "0");
        System.setProperty("oscar.sandbox.webRelayPort1", "0");
        System.setProperty("oscar.sandbox.webRelayPort2", "0");
        System.setProperty("oscar.sandbox.rs350Port", "0");

        ISensorHub mockHub = buildMockHub(Map.of(
                "operator1", List.of("operator"),
                "admin", List.of("admin")));
        var testLog = LoggerFactory.getLogger(TrainingSandboxIntegrationTest.class);
        tempRoot = Files.createTempDirectory("sandbox-v464-test");
        System.setProperty(TrainingSandboxManager.PROP_WORK_DIR, tempRoot.toString());
        try (TrainingSandboxManager manager = new TrainingSandboxManager(mockHub, null, null, testLog)) {
            manager.start();
            TrainingSandboxServlet servlet = new TrainingSandboxServlet(mockHub, manager, testLog);

            // 1. Specialty track is accepted cleanly in both /stage-track and /presence (zero HTTP 400)
            MockResp stageSpec = invoke(
                    servlet, "POST", "/stage-track", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"track\":\"specialty\"}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, stageSpec.status);
            assertEquals("specialty", JsonParser.parseString(stageSpec.bodyString()).getAsJsonObject().get("activeTrack").getAsString());

            MockResp presSpec = invoke(
                    servlet, "POST", "/presence", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"tabId\":\"tab-specialty-01\",\"activeTrack\":\"specialty\"}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, presSpec.status);
            assertEquals("specialty", JsonParser.parseString(presSpec.bodyString()).getAsJsonObject()
                    .getAsJsonArray("participants").get(0).getAsJsonObject().get("activeTrack").getAsString());

            // 2. UPS power-loss drill wires cleanly through UpsStatusInspector with zero host mutations
            com.botts.impl.service.oscar.diagnostics.UpsStatusInspector upsInspector =
                    new com.botts.impl.service.oscar.diagnostics.UpsStatusInspector(null, java.time.Clock.systemUTC());
            upsInspector.setSandboxOverrideSupplier(manager::getSimulatedUpsStatus);
            assertEquals("UNCONFIGURED", upsInspector.inspect().status());

            MockResp onBatt = invoke(servlet, "POST", "/inject", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"scenario\":\"ups_on_battery\"}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, onBatt.status);
            assertEquals("ON_BATTERY", upsInspector.inspect().status());
            assertTrue(upsInspector.inspect().onBattery());

            MockResp lowBatt = invoke(servlet, "POST", "/inject", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"scenario\":\"ups_low_battery\"}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, lowBatt.status);
            assertEquals("LOW_BATTERY", upsInspector.inspect().status());
            assertTrue(upsInspector.inspect().lowBattery());
            assertTrue(upsInspector.inspect().shutdownInProgress());

            MockResp restore = invoke(servlet, "POST", "/inject", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"scenario\":\"ups_restore\"}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, restore.status);
            assertEquals("ONLINE", upsInspector.inspect().status());
            assertFalse(upsInspector.inspect().onBattery());

            // 3. Blind Mystery Alarm Triage Drill hides scenario on inject and grades/reveals on /mystery-grade
            MockResp mysInject = invoke(servlet, "POST", "/inject", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"scenario\":\"mystery_triage\",\"laneSlot\":1}".getBytes(StandardCharsets.UTF_8));
            assertEquals(200, mysInject.status);
            JsonObject mysJson = JsonParser.parseString(mysInject.bodyString()).getAsJsonObject();
            assertTrue(mysJson.get("hidden").getAsBoolean());
            String drillId = mysJson.get("drillId").getAsString();
            assertFalse(mysJson.has("revealedScenario"));

            MockResp mysGrade = invoke(servlet, "POST", "/mystery-grade", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    ("{\"drillId\":\"" + drillId + "\",\"adjudicationCode\":1,\"secondaryInspectionStatus\":\"COMPLETED\"}")
                            .getBytes(StandardCharsets.UTF_8));
            assertEquals(200, mysGrade.status);
            JsonObject gradeJson = JsonParser.parseString(mysGrade.bodyString()).getAsJsonObject();
            assertTrue(gradeJson.get("ok").getAsBoolean());
            assertTrue(gradeJson.has("revealedScenario"));
            assertEquals(1L, gradeJson.get("completedCount").getAsLong());

            // 4. Non-Latin (zh/hi/ar/bn/ur) completion PDF substitutes canonical English titles (zero '????')
            //    and emits a 64-hex SHA-256 provenance digest in header + PDF body + JSON receipt
            String nonLatinCertBody = """
                    {
                      "traineeName": "张伟 / أحمد",
                      "completedLabs": [
                        {"trackId": "operator", "labId": "op-1", "title": "实时车道监控与健康状态", "status": "verified"},
                        {"trackId": "operator", "labId": "op-2", "title": "قائمة الإنذارات ذات الأولوية", "status": "verified"},
                        {"trackId": "supervisor", "labId": "sup-health", "title": "भविष्यसूचक उपप्रणाली स्वास्थ्य", "status": "verified"},
                        {"trackId": "specialty", "labId": "spec-ups-offline", "title": "ইউপিএস পাওয়ার লস ড্রিল", "status": "verified"}
                      ]
                    }
                    """;
            MockResp pdfResp = invoke(servlet, "POST", "/certificate", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    nonLatinCertBody.getBytes(StandardCharsets.UTF_8));
            assertEquals(200, pdfResp.status);
            String digestHeader = pdfResp.headers.get("X-OSCAR-Certificate-SHA256");
            assertNotNull("Expected X-OSCAR-Certificate-SHA256 header", digestHeader);
            assertEquals(64, digestHeader.length());
            try (PDDocument doc = Loader.loadPDF(pdfResp.body.toByteArray())) {
                String text = new PDFTextStripper().getText(doc);
                assertFalse("PDF must never contain '???' missing-glyph corruption:\n" + text, text.contains("???"));
                assertTrue("Expected canonical English fallback for op-1:\n" + text,
                        text.contains("Live Lane Monitoring"));
                assertTrue("Expected canonical English fallback for spec-ups-offline:\n" + text,
                        text.contains("UPS Power-Loss Alerts"));
                assertTrue("Expected SHA-256 provenance digest in PDF:\n" + text,
                        text.contains(digestHeader.substring(0, 16)));
            }

            MockResp jsonReceiptResp = invoke(servlet, "POST", "/certificate", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    "{\"traineeName\":\"Port Trainee\",\"format\":\"json\",\"completedLabs\":[{\"trackId\":\"specialty\",\"labId\":\"spec-ups-offline\",\"title\":\"UPS Drill\",\"status\":\"verified\"}]}"
                            .getBytes(StandardCharsets.UTF_8));
            assertEquals(200, jsonReceiptResp.status);
            JsonObject receiptJson = JsonParser.parseString(jsonReceiptResp.bodyString()).getAsJsonObject();
            assertEquals("org.oscar.training-completion-receipt", receiptJson.get("schema").getAsString());
            assertEquals(64, receiptJson.get("sha256").getAsString().length());
            assertEquals(1L, receiptJson.get("serverCrossCheckedLabs").getAsLong());

            // 5. Supervisor demo health seeder produces >= 3 real DTCs (DIAG-GAMMA-ALIGNMENT, DIAG-GAMMA-HIGH-REPEAT, DIAG-CAM-OPTICS-OCR)
            Path healthStateDir = tempRoot.resolve("sandbox-health-demo");
            Files.createDirectories(healthStateDir);
            com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager healthMgr =
                    new com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager(
                            mockHub, new com.botts.impl.service.oscar.OSCARServiceConfig(), healthStateDir, testLog);
            int seededCount = healthMgr.seedSandboxSupervisorDemoHealth(null, null);
            assertTrue("Expected >= 3 seeded sandbox health indicators, got " + seededCount, seededCount >= 3);
            int[] counts = healthMgr.getSandboxIndicatorCounts();
            assertTrue("Expected >= 3 active indicators, got " + counts[0], counts[0] >= 3);
            var payload = healthMgr.getSubsystemsPayload(null, null, false, 30);
            String jsonDump = new com.google.gson.Gson().toJson(payload);
            assertTrue("Expected DIAG-GAMMA-ALIGNMENT in seeded health", jsonDump.contains("DIAG-GAMMA-ALIGNMENT"));
            assertTrue("Expected DIAG-GAMMA-HIGH-REPEAT in seeded health", jsonDump.contains("DIAG-GAMMA-HIGH-REPEAT"));
            assertTrue("Expected DIAG-CAM-OPTICS-OCR in seeded health", jsonDump.contains("DIAG-CAM-OPTICS-OCR"));
        }
    }

    @Test
    public void phase0FixesVerifyMysteryCodes4And5CanonicalCertificateOfflineMapSsoUsersAndInjectDuration() throws Exception {
        tempRoot = Files.createTempDirectory("oscar-sandbox-phase0-test-");
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");
        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_MODE, "true");
        System.setProperty(TrainingSandboxEnvironment.PROP_ACADEMY_OWNER, "academy.trainee");
        System.setProperty(TrainingSandboxManager.PROP_WORK_DIR, tempRoot.resolve("work").toString());
        System.setProperty("oscar.sandbox.rapiscanPort1", "0");
        System.setProperty("oscar.sandbox.rapiscanPort2", "0");
        System.setProperty("oscar.sandbox.webRelayPort1", "0");
        System.setProperty("oscar.sandbox.webRelayPort2", "0");
        System.setProperty("oscar.sandbox.rs350Port", "0");
        System.setProperty("oscar.sandbox.skipRtsp", "true");
        System.setProperty("oscar.sandbox.skipAutoStage", "true");

        var logger = LoggerFactory.getLogger(TrainingSandboxIntegrationTest.class);
        Map<String, IUserInfo> liveUsers = new LinkedHashMap<>();
        liveUsers.put("admin", buildUserInfo("admin", List.of("admin")));
        liveUsers.put("operator1", buildUserInfo("operator1", List.of("operator")));

        IUserRegistry mockUserReg = (IUserRegistry) Proxy.newProxyInstance(
                TrainingSandboxIntegrationTest.class.getClassLoader(),
                new Class<?>[]{IUserRegistry.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "values" -> new ArrayList<>(liveUsers.values());
                    case "get" -> liveUsers.get(args[0]);
                    case "containsKey" -> liveUsers.containsKey(args[0]);
                    case "size" -> liveUsers.size();
                    default -> null;
                });

        ISecurityManager mockSec = (ISecurityManager) Proxy.newProxyInstance(
                TrainingSandboxIntegrationTest.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUserInfo" -> liveUsers.get(args[0]);
                    case "getUserRegistry" -> mockUserReg;
                    default -> null;
                });

        ISensorHub hub = (ISensorHub) Proxy.newProxyInstance(
                TrainingSandboxIntegrationTest.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSecurityManager" -> mockSec;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "MockPhase0Hub";
                    default -> null;
                });

        OSCARServiceConfig cfg = new OSCARServiceConfig();
        cfg.nodeId = "sandbox-phase0-node";
        RuntimeExtensionsManager extMgr = new RuntimeExtensionsManager(
                hub,
                cfg,
                new EmlPluginHandler(hub, logger, cfg, tempRoot.resolve("eml")),
                logger,
                tempRoot.resolve("ext"),
                tempRoot.resolve("maps"),
                () -> {});
        OscarIdentityStore idStore = new OscarIdentityStore(hub, mockSec, tempRoot.resolve("identity.json"), false, logger);

        try (TrainingSandboxManager manager = new TrainingSandboxManager(hub, null, extMgr, logger)) {
            manager.start();
            TrainingSandboxServlet servlet = new TrainingSandboxServlet(hub, manager, logger);

            // 1. Lab 3.3 phantom pre-verification: @academy-system, academyOwner, and external SSO users are excluded;
            //    only genuinely added local practice users increment practiceUserOrTokenCount.
            liveUsers.put("@academy-system", buildUserInfo("@academy-system", List.of("admin")));
            liveUsers.put("academy.trainee", buildUserInfo("academy.trainee", List.of("admin")));
            liveUsers.put("sso.trusted", buildUserInfo("sso.trusted", List.of("operator")));
            idStore.ensureProfile("sso.trusted").authSource = "trusted-header";
            liveUsers.put("sso.oidc", buildUserInfo("sso.oidc", List.of("operator")));
            idStore.ensureProfile("sso.oidc").authSource = "oidc";
            liveUsers.put("sso.academy", buildUserInfo("sso.academy", List.of("operator")));
            idStore.ensureProfile("sso.academy").authSource = "academy";
            liveUsers.put("sso.header", buildUserInfo("sso.header", List.of("operator")));
            idStore.ensureProfile("sso.header").authSource = "header";
            assertEquals("Academy & external SSO accounts must not pre-verify Lab 3.3",
                    0, manager.countPracticeUsersAndTokens(idStore));

            liveUsers.put("practice_op2", buildUserInfo("practice_op2", List.of("operator")));
            idStore.ensureProfile("practice_op2").authSource = "local";
            assertEquals("Locally created practice user must verify Lab 3.3",
                    1, manager.countPracticeUsersAndTokens(idStore));

            // 2. Lab S.7 offlineMapActive uses mapInfo.get("active") (not stale "available")
            assertEquals(Boolean.FALSE, manager.buildVerificationSnapshot().get("offlineMapActive"));
            SandboxSampleAssets.SamplePayload pmPayload = SandboxSampleAssets.buildSample(
                    SandboxSampleAssets.FILE_SAMPLE_PMTILES, 10099, 8554);
            extMgr.getOfflineMapManager().uploadAndActivate(
                    SandboxSampleAssets.FILE_SAMPLE_PMTILES,
                    "Sandbox Map",
                    true,
                    new ByteArrayInputStream(pmPayload.bytes()),
                    "/sensorhub/oscar/extensions");
            assertEquals(Boolean.TRUE, manager.buildVerificationSnapshot().get("offlineMapActive"));

            // 3. P0 #3 Mystery Triage disposition codes 4 & 5 fixed:
            //    norm_eml accepts 4 & 9999 (rejects 5); gamma_alarm accepts 1, 2, 5 (rejects 4).
            String normDrillId1 = (String) manager.injectMysteryTriageScenarioForTesting("norm_eml", 1).get("drillId");
            Map<String, Object> normCode4 = manager.gradeMysteryTriage(normDrillId1, 4, "NONE");
            assertEquals(Boolean.TRUE, normCode4.get("passed"));
            assertEquals(List.of(4, 9999), normCode4.get("acceptedCodes"));

            String normDrillId2 = (String) manager.injectMysteryTriageScenarioForTesting("norm_eml", 1).get("drillId");
            Map<String, Object> normCode5 = manager.gradeMysteryTriage(normDrillId2, 5, "NONE");
            assertEquals(Boolean.FALSE, normCode5.get("passed"));

            for (int validGammaCode : List.of(1, 2, 5)) {
                String gId = (String) manager.injectMysteryTriageScenarioForTesting("gamma_alarm", 1).get("drillId");
                Map<String, Object> gRes = manager.gradeMysteryTriage(gId, validGammaCode, "REQUESTED");
                assertEquals("Expected gamma_alarm to accept Code " + validGammaCode, Boolean.TRUE, gRes.get("passed"));
                assertEquals(List.of(1, 2, 5), gRes.get("acceptedCodes"));
                assertFalse("gamma_alarm rationale must not mention non-existent NII radiograph",
                        String.valueOf(gRes.get("rationale")).contains("NII radiograph"));
            }
            String gId4 = (String) manager.injectMysteryTriageScenarioForTesting("gamma_alarm", 1).get("drillId");
            Map<String, Object> gammaCode4 = manager.gradeMysteryTriage(gId4, 4, "REQUESTED");
            assertEquals("Expected gamma_alarm to reject Code 4 (NORM)", Boolean.FALSE, gammaCode4.get("passed"));

            // 4. Lab 1.5 injectScenario returns estimatedDurationSeconds + busyOccupancy for vehicle passes
            manager.quiesceLoopbackServersForTesting();
            Map<String, Object> gammaInject = manager.injectScenario("gamma_alarm", 1);
            assertEquals(4, gammaInject.get("estimatedDurationSeconds"));
            assertEquals(Boolean.TRUE, gammaInject.get("busyOccupancy"));
            manager.quiesceLoopbackServersForTesting();
            Map<String, Object> extInject = manager.injectScenario("extended_9998", 1);
            assertEquals(10, extInject.get("estimatedDurationSeconds"));
            assertEquals(Boolean.TRUE, extInject.get("busyOccupancy"));
            manager.quiesceLoopbackServersForTesting();
            Map<String, Object> faultInject = manager.injectScenario("fault_gamma_high", 1);
            assertFalse(faultInject.containsKey("estimatedDurationSeconds"));

            // 5. Certificate carries display labId + canonicalId, cross-checks server signals via canonicalId,
            //    resolves non-Latin titles via canonicalId, honors totalVisibleLabs, and avoids header overlap.
            manager.injectScenario("ups_on_battery", 1);
            String certJsonReq = """
                    {
                      "traineeName": "Port Operator",
                      "totalVisibleLabs": 23,
                      "format": "json",
                      "completedLabs": [
                        {"trackId": "specialty", "labId": "S.7", "canonicalId": "adm-4", "title": "运行时扩展地图", "status": "verified"},
                        {"trackId": "specialty", "labId": "S.9", "canonicalId": "spec-ups-offline", "title": "UPS 断电演练", "status": "verified"}
                      ]
                    }
                    """;
            MockResp jsonReceipt = invoke(servlet, "POST", "/certificate", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    certJsonReq.getBytes(StandardCharsets.UTF_8));
            assertEquals(200, jsonReceipt.status);
            JsonObject receiptObj = JsonParser.parseString(jsonReceipt.bodyString()).getAsJsonObject();
            assertEquals(2L, receiptObj.get("verifiedLabs").getAsLong());
            assertEquals(23, receiptObj.get("visibleLabCount").getAsInt());
            assertEquals(2L, receiptObj.get("serverCrossCheckedLabs").getAsLong());

            String certPdfReq = certJsonReq.replace("\"format\": \"json\",", "");
            MockResp pdfResp = invoke(servlet, "POST", "/certificate", "operator1",
                    Map.of("X-Requested-With", "XMLHttpRequest"),
                    certPdfReq.getBytes(StandardCharsets.UTF_8));
            assertEquals(200, pdfResp.status);
            try (PDDocument doc = Loader.loadPDF(pdfResp.body.toByteArray())) {
                String text = new PDFTextStripper().getText(doc);
                assertTrue("Expected '2 / 23' visible labs denominator:\n" + text, text.contains("2 / 23"));
                assertTrue("Expected display labId S.7:\n" + text, text.contains("S.7"));
                assertTrue("Expected canonical title for adm-4:\n" + text, text.contains("Runtime Extensions"));
                assertTrue("Expected canonical title for spec-ups-offline:\n" + text, text.contains("UPS Power-Loss Alerts"));
                assertTrue("Expected unbroken single-line title:\n" + text,
                        text.contains("Hands-On Training Completion Record"));
                assertTrue("Expected Generated timestamp on dedicated line:\n" + text, text.contains("Generated:"));
                assertFalse("Must never contain missing-glyph corruption:\n" + text, text.contains("???"));
            }
        }
    }

    private static double fractionDifferingPixels(java.awt.image.BufferedImage a, java.awt.image.BufferedImage b) {
        int w = Math.min(a.getWidth(), b.getWidth());
        int h = Math.min(a.getHeight(), b.getHeight());
        int step = 4;
        long total = 0;
        long diff = 0;
        for (int y = 44; y < h; y += step) { // skip top telemetry bar
            for (int x = 0; x < w; x += step) {
                total++;
                int rgbA = a.getRGB(x, y);
                int rgbB = b.getRGB(x, y);
                int dr = Math.abs(((rgbA >> 16) & 0xFF) - ((rgbB >> 16) & 0xFF));
                int dg = Math.abs(((rgbA >> 8) & 0xFF) - ((rgbB >> 8) & 0xFF));
                int db = Math.abs((rgbA & 0xFF) - (rgbB & 0xFF));
                if (dr + dg + db > 24) {
                    diff++;
                }
            }
        }
        return total == 0 ? 0.0 : (double) diff / (double) total;
    }

    private static String readSingleStxEtxFrame(InputStream in) throws IOException {
        int ch;
        do {
            ch = in.read();
            if (ch == -1) {
                throw new IOException("EOF before STX (0x02)");
            }
        } while (ch != SandboxRs350LoopbackServer.STX);

        ByteArrayOutputStream buf = new ByteArrayOutputStream(8_192);
        while (true) {
            ch = in.read();
            if (ch == -1) {
                throw new IOException("EOF before ETX (0x03)");
            }
            if (ch == SandboxRs350LoopbackServer.ETX) {
                break;
            }
            buf.write(ch);
        }
        return buf.toString(StandardCharsets.UTF_8);
    }

    private static Document parseXmlDom(String xml) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        return dbf.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
    }

    private static String firstTagText(Document doc, String localName) {
        NodeList nodes = doc.getElementsByTagNameNS(SandboxRs350LoopbackServer.N42_NAMESPACE, localName);
        if (nodes.getLength() == 0) {
            return "";
        }
        return nodes.item(0).getTextContent().trim();
    }

    private static String firstSpectrumChannelDataById(Document doc, String spectrumId) {
        NodeList nodes = doc.getElementsByTagNameNS(SandboxRs350LoopbackServer.N42_NAMESPACE, "Spectrum");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            if (spectrumId.equals(el.getAttribute("id"))) {
                NodeList ch = el.getElementsByTagNameNS(SandboxRs350LoopbackServer.N42_NAMESPACE, "ChannelData");
                if (ch.getLength() > 0) {
                    return ch.item(0).getTextContent();
                }
            }
        }
        return "";
    }

    private static ISensorHub buildMockHub(Map<String, List<String>> userRoles) {
        ISecurityManager sec = (ISecurityManager) Proxy.newProxyInstance(
                TrainingSandboxIntegrationTest.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> {
                    if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1) {
                        String u = (String) args[0];
                        List<String> roles = userRoles.get(u);
                        if (roles == null) {
                            return null;
                        }
                        return buildUserInfo(u, roles);
                    }
                    return null;
                });

        return (ISensorHub) Proxy.newProxyInstance(
                TrainingSandboxIntegrationTest.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSecurityManager" -> sec;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "MockSensorHub";
                    default -> null;
                });
    }

    private static IUserInfo buildUserInfo(String username, Collection<String> roles) {
        return (IUserInfo) Proxy.newProxyInstance(
                TrainingSandboxIntegrationTest.class.getClassLoader(),
                new Class<?>[]{IUserInfo.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId", "getName" -> username;
                    case "getRoles" -> roles;
                    default -> null;
                });
    }

    private static final class MockResp {
        int status = 200;
        String contentType;
        final Map<String, String> headers = new LinkedHashMap<>();
        final ByteArrayOutputStream body = new ByteArrayOutputStream();

        String bodyString() {
            return body.toString(StandardCharsets.UTF_8);
        }
    }

    private static MockResp invoke(
            TrainingSandboxServlet servlet,
            String method,
            String pathInfo,
            String remoteUser,
            Map<String, String> headers,
            byte[] bodyBytes
    ) throws Exception {
        byte[] payload = bodyBytes == null ? new byte[0] : bodyBytes;
        MockResp mockResp = new MockResp();

        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(
                TrainingSandboxIntegrationTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "getMethod" -> method;
                    case "getPathInfo" -> pathInfo;
                    case "getContextPath" -> "/sensorhub";
                    case "getServletPath" -> "/oscar/sandbox";
                    case "getRemoteUser" -> remoteUser;
                    case "getUserPrincipal" -> remoteUser == null ? null : (Principal) () -> remoteUser;
                    case "isUserInRole" -> "admin".equalsIgnoreCase(remoteUser) && "admin".equals(args[0]);
                    case "getHeader" -> {
                        String key = (String) args[0];
                        for (var e : headers.entrySet()) {
                            if (e.getKey().equalsIgnoreCase(key)) {
                                yield e.getValue();
                            }
                        }
                        yield null;
                    }
                    case "getInputStream" -> new ServletInputStream() {
                        private final ByteArrayInputStream in = new ByteArrayInputStream(payload);
                        @Override public boolean isFinished() { return in.available() == 0; }
                        @Override public boolean isReady() { return true; }
                        @Override public void setReadListener(ReadListener readListener) {}
                        @Override public int read() { return in.read(); }
                        @Override public int read(byte[] b, int off, int len) { return in.read(b, off, len); }
                    };
                    case "getContentLength" -> payload.length;
                    case "getContentLengthLong" -> (long) payload.length;
                    default -> null;
                });

        StringWriter writerBuf = new StringWriter();
        PrintWriter printWriter = new PrintWriter(writerBuf);
        HttpServletResponse resp = (HttpServletResponse) Proxy.newProxyInstance(
                TrainingSandboxIntegrationTest.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "setStatus" -> { mockResp.status = (Integer) args[0]; yield null; }
                    case "getStatus" -> mockResp.status;
                    case "sendError" -> { mockResp.status = (Integer) args[0]; yield null; }
                    case "setContentType" -> { mockResp.contentType = (String) args[0]; yield null; }
                    case "getContentType" -> mockResp.contentType;
                    case "setHeader", "addHeader" -> { mockResp.headers.put((String) args[0], (String) args[1]); yield null; }
                    case "getHeader" -> mockResp.headers.get((String) args[0]);
                    case "setContentLength", "setContentLengthLong" -> null;
                    case "isCommitted" -> false;
                    case "getOutputStream" -> new ServletOutputStream() {
                        @Override public boolean isReady() { return true; }
                        @Override public void setWriteListener(WriteListener writeListener) {}
                        @Override public void write(int b) { mockResp.body.write(b); }
                        @Override public void write(byte[] b, int off, int len) { mockResp.body.write(b, off, len); }
                    };
                    case "getWriter" -> printWriter;
                    default -> null;
                });

        servlet.service(req, resp);
        printWriter.flush();
        if (mockResp.body.size() == 0 && writerBuf.getBuffer().length() > 0) {
            mockResp.body.write(writerBuf.toString().getBytes(StandardCharsets.UTF_8));
        }
        return mockResp;
    }
}
