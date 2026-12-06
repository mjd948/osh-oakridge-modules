package com.botts.impl.service.oscar.vehicle;

import com.botts.impl.service.bucket.BucketService;
import com.botts.impl.service.bucket.BucketServiceConfig;
import com.botts.impl.service.oscar.Descriptor;
import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.OSCARSystem;
import com.botts.impl.service.oscar.reports.RequestReportControl;
import com.botts.impl.service.oscar.reports.helpers.EventReportType;
import com.botts.impl.service.oscar.reports.helpers.ReportCmdType;
import com.botts.impl.service.oscar.reports.helpers.ReportFormat;
import com.botts.impl.service.oscar.reports.types.VehicleIncidentReport;
import com.botts.impl.service.oscar.siteinfo.SiteDiagramConfig;
import com.botts.impl.system.lane.AdjudicationControl;
import com.botts.impl.system.lane.LaneSystem;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.command.CommandData;
import org.sensorhub.api.command.CommandResult;
import org.sensorhub.api.command.CommandStatus;
import org.sensorhub.api.command.CommandStreamInfo;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.data.DataStreamInfo;
import org.sensorhub.api.data.ObsData;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.feature.FeatureId;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.service.IHttpServer;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseConfig;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseDescriptor;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.security.BasicSecurityRealmConfig;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.service.HttpServer;
import org.sensorhub.impl.service.HttpServerConfig;
import org.sensorhub.impl.system.wrapper.SystemWrapper;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.IsotopeAnalysis;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.sensorhub.impl.utils.rad.model.VehicleOcrResult;
import org.sensorhub.impl.utils.rad.model.WebIdAnalysis;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;
import org.vast.data.TextEncodingImpl;
import org.vast.sensorML.SMLHelper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.*;

public class VehicleIncidentSearchAndReportTest {

    private static final String USER = "incident-operator";
    private static final String PASSWORD = "test-password";

    @Rule
    public TemporaryFolder tempDir = new TemporaryFolder();

    private SensorHub hub;
    private ModuleRegistry reg;
    private BucketService bucketService;
    private OSCARServiceModule oscarModule;
    private RequestReportControl reportControl;
    private IObsSystemDatabase db;
    private Path dbFile;
    private String bucketEndpoint;

    @Before
    public void setUp() throws Exception {
        hub = new SensorHub();
        hub.start();
        reg = hub.getModuleRegistry();

        BasicSecurityRealmConfig realmConfig = new BasicSecurityRealmConfig();
        realmConfig.id = UUID.randomUUID().toString();
        realmConfig.autoStart = true;
        BasicSecurityRealmConfig.UserConfig user = new BasicSecurityRealmConfig.UserConfig();
        user.userID = USER;
        user.name = USER;
        user.password = PASSWORD;
        realmConfig.users.add(user);
        reg.loadModule(realmConfig).waitForState(ModuleEvent.ModuleState.STARTED, 5_000);

        HttpServerConfig httpConfig = new HttpServerConfig();
        httpConfig.id = UUID.randomUUID().toString();
        httpConfig.autoStart = true;
        httpConfig.httpPort = freePort();
        httpConfig.authMethod = HttpServerConfig.AuthMethod.BASIC;
        IHttpServer<?> httpServer = (HttpServer) reg.loadModule(httpConfig);
        assertTrue(httpServer.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        dbFile = tempDir.newFile("vehicle-incident-test.db").toPath();
        Files.deleteIfExists(dbFile);
        MVObsSystemDatabaseConfig dbConfig = (MVObsSystemDatabaseConfig) reg.createModuleConfig(new MVObsSystemDatabaseDescriptor());
        dbConfig.id = UUID.randomUUID().toString();
        dbConfig.databaseNum = 43;
        dbConfig.storagePath = dbFile.toString();
        var dbModule = reg.loadModule(dbConfig);
        dbModule.init();
        dbModule.start();
        db = (IObsSystemDatabase) dbModule;

        BucketServiceConfig bucketConfig = (BucketServiceConfig) reg.createModuleConfig(new com.botts.impl.service.bucket.Descriptor());
        bucketConfig.fileStoreRootDir = tempDir.newFolder("buckets").getAbsolutePath();
        bucketConfig.initialBuckets = new ArrayList<>(List.of("reports", "videos", "sitemap", "adjudication"));
        bucketConfig.security.requireAuth = true;
        bucketConfig.security.enableAccessControl = false;
        bucketService = (BucketService) reg.loadModule(bucketConfig);
        reg.startModule(bucketService.getLocalID());
        assertTrue(bucketService.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));
        bucketEndpoint = httpServer.getPublicEndpointUrl(bucketConfig.endPoint);

        OSCARServiceConfig oscarConfig = (OSCARServiceConfig) reg.createModuleConfig(new Descriptor());
        oscarConfig.autoStart = true;
        oscarConfig.nodeId = "primary-gate-node";
        oscarConfig.databaseID = dbModule.getLocalID();
        oscarConfig.siteDiagramConfig = new SiteDiagramConfig();
        oscarModule = (OSCARServiceModule) reg.loadModule(oscarConfig);
        reg.startModule(oscarModule.getLocalID());
        assertTrue(oscarModule.waitForState(ModuleEvent.ModuleState.STARTED, 10_000));

        OSCARSystem system = oscarModule.getOSCARSystem();
        reportControl = (RequestReportControl) system.getCommandInputs().get(RequestReportControl.NAME);
        assertNotNull(reportControl);
    }

    @After
    public void tearDown() throws Exception {
        if (hub != null) {
            hub.stop();
        }
        if (dbFile != null) {
            Files.deleteIfExists(dbFile);
        }
    }

    @Test
    public void correlatesMultiPassRescanAndRs350SpectroscopicSopPlusFederatedIncidentReport() throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();

        // Primary Gross-Counting Lane 1
        String lane1Uid = "urn:osh:system:lane:lane-1";
        BigId lane1SysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(lane1Uid).name("Primary Lane 1").build())).getInternalID();

        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent grossOccStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        BigId lane1OccDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(lane1SysId, lane1Uid))
                .withName("occupancy")
                .withRecordDescription(grossOccStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        DataComponent ocrStruct = rad.createVehicleOcrRecord();
        BigId lane1OcrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(lane1SysId, lane1Uid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        // Secondary Spectroscopic RS350 Lane 2
        String lane2Uid = "urn:osh:system:lane:rs350-secondary";
        BigId lane2SysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(lane2Uid).name("RS350 Secondary").build())).getInternalID();

        DataComponent extOccStruct = OccupancyExtended.createExtendedRecordStructure();
        BigId lane2OccDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(lane2SysId, lane2Uid))
                .withName("occupancy")
                .withRecordDescription(extOccStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        DataComponent webIdStruct = rad.createWebIdRecord();
        BigId lane2WebIdDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(lane2SysId, lane2Uid))
                .withName("webIdAnalysis")
                .withRecordDescription(webIdStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        LaneSystem dummyLane = new LaneSystem();
        dummyLane.setParentHub(hub);
        AdjudicationControl adjControl = new AdjudicationControl(dummyLane) {};
        Method createResultMethod = AdjudicationControl.class.getDeclaredMethod(
                "createResultData", Adjudication.class, String.class);
        createResultMethod.setAccessible(true);

        BigId lane1CmdStream = db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(lane1SysId, lane1Uid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(adjControl.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(adjControl.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        BigId lane2CmdStream = db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(lane2SysId, lane2Uid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(adjControl.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(adjControl.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant baseTime = Instant.parse("2026-11-14T14:00:00Z");

        // Pass #1: Primary Lane 1 Gamma Alarm with automated camera OCR only (still open/unadjudicated!)
        Instant pass1Start = baseTime.plusSeconds(60);
        Instant pass1End = pass1Start.plusSeconds(6);
        Occupancy pass1Occ = new Occupancy.Builder()
                .samplingTime(pass1End.getEpochSecond())
                .occupancyCount(101)
                .startTime(pass1Start.getEpochSecond())
                .endTime(pass1End.getEpochSecond())
                .gammaAlarm(true)
                .neutronAlarm(false)
                .maxGammaCount(2480)
                .maxNeutronCount(14)
                .videoPaths(List.of("videos/lane1_occ101.mp4"))
                .build();
        BigId pass1BigId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(lane1OccDs)
                .withPhenomenonTime(pass1Start)
                .withResultTime(pass1End)
                .withResult(Occupancy.fromOccupancy(pass1Occ))
                .build());
        String pass1ObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(pass1BigId);

        VehicleOcrResult pass1Ocr = new VehicleOcrResult.Builder()
                .sampleTime(pass1End)
                .occupancyObsId(pass1ObsId)
                .idType(VehicleOcrResult.ID_TYPE_CONTAINER)
                .value("MSCU 123456-5")
                .normalizedValue("MSCU1234565")
                .checksumValid(true)
                .confidence(0.96f)
                .readCount(4)
                .cameraUid("urn:osh:sensor:cam1")
                .frameTime(pass1Start.plusSeconds(3))
                .evidenceImagePath("ocr/lane1_occ101.jpg")
                .build();
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(lane1OcrDs)
                .withPhenomenonTime(pass1End)
                .withResultTime(pass1End)
                .withResult(VehicleOcrResult.createDataBlock(ocrStruct, pass1Ocr))
                .build());

        // Pass #2: Confirmation Re-Scan on Primary Lane 1 (+4m 30s later), adjudicated by operator with lowercase/hyphenated ID
        Instant pass2Start = baseTime.plusSeconds(330);
        Instant pass2End = pass2Start.plusSeconds(7);
        Occupancy pass2Occ = new Occupancy.Builder()
                .samplingTime(pass2End.getEpochSecond())
                .occupancyCount(104)
                .startTime(pass2Start.getEpochSecond())
                .endTime(pass2End.getEpochSecond())
                .gammaAlarm(true)
                .neutronAlarm(false)
                .maxGammaCount(2510)
                .maxNeutronCount(15)
                .adjudicatedIds(List.of("code:2"))
                .build();
        BigId pass2BigId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(lane1OccDs)
                .withPhenomenonTime(pass2Start)
                .withResultTime(pass2End)
                .withResult(Occupancy.fromOccupancy(pass2Occ))
                .build());
        String pass2ObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(pass2BigId);

        Adjudication pass2Adj = new Adjudication.Builder()
                .feedback("Confirmation re-scan repeated gamma alarm; routing to RS350 secondary")
                .adjudicationCode(2)
                .isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.REQUESTED)
                .filePaths(List.of())
                .occupancyObsId(pass2ObsId)
                .vehicleId("mscu-1234565")
                .build();
        recordCompletedAdjudication(lane1CmdStream, adjControl, createResultMethod, pass2Adj, "gate-op1", pass2End.plusSeconds(30));

        // Pass #3: RS350 Spectroscopic Secondary Lane 2 (+16m later) with WebID Cs-137 identification
        Instant pass3Start = baseTime.plusSeconds(1020);
        Instant pass3End = pass3Start.plusSeconds(18);
        WebIdAnalysis webId = new WebIdAnalysis.Builder()
                .sampleTime(pass3End.plusSeconds(2))
                .isotopes(List.of(new IsotopeAnalysis.Builder()
                        .name("Cs-137")
                        .type("Industrial")
                        .confidence(0.98f)
                        .confidenceStr("High")
                        .countRate(412.5f)
                        .build()))
                .isotopeString("Cs-137")
                .drf("RS350-Portal")
                .estimatedDose(0.38)
                .chi2(1.12)
                .errorMessage("")
                .analysisWarnings(List.of())
                .occupancyObsId("pending")
                .build();
        BigId webIdBigId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(lane2WebIdDs)
                .withPhenomenonTime(pass3End.plusSeconds(2))
                .withResultTime(pass3End.plusSeconds(2))
                .withResult(WebIdAnalysis.fromWebIdAnalysis(webId))
                .build());
        String webIdObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(webIdBigId);

        OccupancyExtended pass3Occ = (OccupancyExtended) new OccupancyExtended.Builder()
                .alarmCategory("Gamma-Isotope")
                .samplingTime(pass3End.getEpochSecond())
                .occupancyCount(19)
                .startTime(pass3Start.getEpochSecond())
                .endTime(pass3End.getEpochSecond())
                .gammaAlarm(true)
                .neutronAlarm(false)
                .maxGammaCount(3190)
                .maxNeutronCount(13)
                .adjudicatedIds(List.of("code:5"))
                .webIdObsIds(List.of(webIdObsId))
                .build();
        BigId pass3BigId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(lane2OccDs)
                .withPhenomenonTime(pass3Start)
                .withResultTime(pass3End)
                .withResult(OccupancyExtended.fromOccupancy(pass3Occ))
                .build());
        String pass3ObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(pass3BigId);

        Adjudication pass3Adj = new Adjudication.Builder()
                .feedback("Manifest verified for Cs-137 industrial gauge")
                .adjudicationCode(5)
                .isotopes(List.of("Cesium137"))
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.COMPLETED)
                .filePaths(List.of("/buckets/adjudication/manifest-123456.pdf"))
                .occupancyObsId(pass3ObsId)
                .vehicleId("MSCU 123456 5")
                .build();
        recordCompletedAdjudication(lane2CmdStream, adjControl, createResultMethod, pass3Adj, "sec-inspector", pass3End.plusSeconds(45));

        // Unrelated vehicle pass to verify search isolation
        Instant otherStart = baseTime.plusSeconds(500);
        Occupancy otherOcc = new Occupancy.Builder()
                .samplingTime(otherStart.plusSeconds(5).getEpochSecond())
                .occupancyCount(105)
                .startTime(otherStart.getEpochSecond())
                .endTime(otherStart.plusSeconds(5).getEpochSecond())
                .gammaAlarm(true)
                .maxGammaCount(1800)
                .build();
        BigId otherBigId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(lane1OccDs)
                .withPhenomenonTime(otherStart)
                .withResultTime(otherStart.plusSeconds(5))
                .withResult(Occupancy.fromOccupancy(otherOcc))
                .build());
        String otherObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(otherBigId);
        Adjudication otherAdj = new Adjudication.Builder()
                .feedback("NORM tile shipment")
                .adjudicationCode(4)
                .isotopes(List.of("Potassium"))
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId(otherObsId)
                .vehicleId("TRK-8800")
                .build();
        recordCompletedAdjudication(lane1CmdStream, adjControl, createResultMethod, otherAdj, "gate-op1", otherStart.plusSeconds(20));

        HttpClient client = HttpClient.newHttpClient();

        // 1. Verify authentication & read-only enforcement on /buckets/adjudication/vehicle-search
        HttpResponse<String> unauth = client.send(HttpRequest.newBuilder()
                .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search?vehicleId=MSCU1234565"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(401, unauth.statusCode());

        HttpResponse<String> postResp = client.send(HttpRequest.newBuilder()
                .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search"))
                .header("Authorization", basicAuth())
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(405, postResp.statusCode());

        // 2. Verify normalized exact search correlates all 3 passes (OCR-only Pass #1, Re-Scan Pass #2, RS350 Pass #3)
        String encodedQuery = URLEncoder.encode("mscu 123456-5", StandardCharsets.UTF_8);
        HttpResponse<String> searchResp = client.send(HttpRequest.newBuilder()
                .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search?vehicleId=" + encodedQuery + "&matchMode=equals"))
                .header("Authorization", basicAuth())
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, searchResp.statusCode());
        assertEquals("nosniff", searchResp.headers().firstValue("X-Content-Type-Options").orElse(""));

        JsonObject searchJson = JsonParser.parseString(searchResp.body()).getAsJsonObject();
        assertEquals("MSCU1234565", searchJson.get("normalizedVehicleId").getAsString());
        assertEquals(3, searchJson.get("totalMatched").getAsInt());

        JsonObject summary = searchJson.getAsJsonObject("summary");
        assertEquals(3, summary.get("totalPasses").getAsInt());
        assertEquals(3, summary.get("alarmingPasses").getAsInt());
        assertEquals(1, summary.get("openAlarmPasses").getAsInt());
        assertEquals(1, summary.get("spectroscopicPasses").getAsInt());
        assertEquals(2, summary.get("distinctLanes").getAsInt());

        JsonArray passes = searchJson.getAsJsonArray("passes");
        assertEquals(3, passes.size());
        assertEquals(pass1ObsId, passes.get(0).getAsJsonObject().get("occupancyObsId").getAsString());
        assertEquals("ocr", passes.get(0).getAsJsonObject().get("vehicleIdSource").getAsString());
        assertEquals("Gross-Counting", passes.get(0).getAsJsonObject().get("systemType").getAsString());

        assertEquals(pass2ObsId, passes.get(1).getAsJsonObject().get("occupancyObsId").getAsString());

        // 2b. Verify bounded isNotEmpty search preserves totalMatched=4, sets truncated=true,
        // and returns the 2 newest passes in chronological ascending order without scanning cold occupancies beyond limit
        HttpResponse<String> boundedWildcardResp = client.send(HttpRequest.newBuilder()
                .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search?matchMode=isNotEmpty&limit=2"))
                .header("Authorization", basicAuth())
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, boundedWildcardResp.statusCode());
        JsonObject boundedWildcardJson = JsonParser.parseString(boundedWildcardResp.body()).getAsJsonObject();
        assertEquals(4, boundedWildcardJson.get("totalMatched").getAsInt());
        assertTrue(boundedWildcardJson.get("truncated").getAsBoolean());
        JsonArray boundedPasses = boundedWildcardJson.getAsJsonArray("passes");
        assertEquals(2, boundedPasses.size());
        assertEquals("TRK-8800", boundedPasses.get(0).getAsJsonObject().get("vehicleId").getAsString());
        assertEquals(otherObsId, boundedPasses.get(0).getAsJsonObject().get("occupancyObsId").getAsString());
        assertEquals("MSCU 123456 5", boundedPasses.get(1).getAsJsonObject().get("vehicleId").getAsString());
        assertEquals("MSCU1234565", boundedPasses.get(1).getAsJsonObject().get("normalizedVehicleId").getAsString());
        assertEquals(pass3ObsId, boundedPasses.get(1).getAsJsonObject().get("occupancyObsId").getAsString());
        assertEquals("adjudication", passes.get(1).getAsJsonObject().get("vehicleIdSource").getAsString());

        assertEquals(pass3ObsId, passes.get(2).getAsJsonObject().get("occupancyObsId").getAsString());
        assertEquals("RS350 Spectroscopic", passes.get(2).getAsJsonObject().get("systemType").getAsString());
        assertEquals("Gamma-Isotope", passes.get(2).getAsJsonObject().get("alarmCategoryCode").getAsString());
        assertTrue(passes.get(2).getAsJsonObject().getAsJsonArray("confirmedIsotopes").toString().contains("Cs-137"));

        // 3. Verify VEHICLE_INCIDENT report in all 4 formats INCLUDING a federated remote pass bundle!
        String envelopeJson = """
                {
                  "vehicleId": "MSCU 123456-5",
                  "matchMode": "equals",
                  "federatedPasses": [
                    {
                      "nodeId": "federated-exit-node",
                      "nodeName": "South Exit Portal",
                      "laneUid": "urn:osh:system:lane:south-exit-1",
                      "laneName": "South Exit Lane 1",
                      "occupancyObsId": "remote-obs-77",
                      "occupancyCount": 77,
                      "systemType": "Gross-Counting",
                      "startTime": "2026-11-14T14:28:00Z",
                      "endTime": "2026-11-14T14:28:06Z",
                      "samplingTime": "2026-11-14T14:28:06Z",
                      "durationSeconds": 6.0,
                      "gammaAlarm": true,
                      "neutronAlarm": false,
                      "maxGammaCount": 2390,
                      "maxNeutronCount": 12,
                      "vehicleId": "MSCU 123456-5",
                      "normalizedVehicleId": "MSCU1234565",
                      "vehicleIdSource": "both",
                      "adjudications": [
                        {
                          "timeUtc": "2026-11-14T14:28:35Z",
                          "username": "exit-supervisor",
                          "adjudicationCode": 5,
                          "dispositionLabel": "Code 5: Declared Shipment of Radioactive Material",
                          "dispositionGroup": "Innocent Alarm",
                          "secondaryInspectionStatus": "COMPLETED",
                          "vehicleId": "MSCU 123456-5",
                          "isotopes": ["Cesium137"],
                          "summary": "Cleared against primary gate RS350 inspection"
                        }
                      ]
                    }
                  ]
                }
                """;

        DataComponent cmdDesc = reportControl.getCommandDescription().copy();
        Instant winStart = baseTime;
        Instant winEnd = baseTime.plusSeconds(3600);

        // PDF
        String pdfPath = submitReport(cmdDesc, 401, ReportCmdType.VEHICLE_INCIDENT_PDF, winStart, winEnd, envelopeJson);
        assertTrue(pdfPath.endsWith(".pdf"));
        assertTrue(pdfPath.contains("veh-mscu1234565-"));
        try (InputStream in = readReportObject(pdfPath);
             PDDocument doc = Loader.loadPDF(in.readAllBytes())) {
            assertEquals(792f, doc.getPage(0).getMediaBox().getWidth(), 0.5f);
            String pdfText = new PDFTextStripper().getText(doc);
            assertTrue(pdfText.contains("Vehicle Incident Report"));
            assertTrue(pdfText.contains("Vehicle ID: MSCU 123456-5"));
            assertTrue(pdfText.contains("Primary Lane 1"));
            assertTrue(pdfText.contains("RS350 Secondary"));
            assertTrue(pdfText.contains("South Exit Lane 1"));
            assertTrue(pdfText.contains("Cs-137 (High)"));
        }

        // CSV
        String csvPath = submitReport(cmdDesc, 402, ReportCmdType.VEHICLE_INCIDENT_CSV, winStart, winEnd, envelopeJson);
        assertTrue(csvPath.endsWith(".csv"));
        try (InputStream in = readReportObject(csvPath)) {
            String csv = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(csv.contains("Pass #,Node ID,Lane Name,Lane UID,System Type"));
            assertTrue(csv.contains("primary-gate-node"));
            assertTrue(csv.contains("federated-exit-node"));
            assertTrue(csv.contains("RS350 Spectroscopic"));
        }

        // JSON
        String jsonPath = submitReport(cmdDesc, 403, ReportCmdType.VEHICLE_INCIDENT_JSON, winStart, winEnd, envelopeJson);
        assertTrue(jsonPath.endsWith(".json"));
        try (InputStream in = readReportObject(jsonPath)) {
            JsonObject reportJson = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals("VEHICLE_INCIDENT", reportJson.get("reportType").getAsString());
            assertEquals(4, reportJson.getAsJsonObject("summary").get("totalPasses").getAsInt());
            assertEquals(2, reportJson.getAsJsonObject("summary").get("distinctNodes").getAsInt());
            assertEquals(4, reportJson.getAsJsonArray("passes").size());
        }

        // XLSX
        String xlsxPath = submitReport(cmdDesc, 404, ReportCmdType.VEHICLE_INCIDENT_XLSX, winStart, winEnd, envelopeJson);
        assertTrue(xlsxPath.endsWith(".xlsx"));
        try (InputStream in = readReportObject(xlsxPath);
             ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(in.readAllBytes()), StandardCharsets.UTF_8)) {
            Map<String, String> entries = new HashMap<>();
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                entries.put(ze.getName(), new String(zis.readAllBytes(), StandardCharsets.UTF_8));
            }
            assertTrue(entries.get("xl/workbook.xml").contains("Vehicle Passes"));
            assertTrue(entries.get("xl/workbook.xml").contains("Adjudication &amp; OCR Chain"));
            assertTrue(entries.get("xl/workbook.xml").contains("Incident Summary"));
            assertTrue(entries.get("xl/worksheets/sheet1.xml").contains("federated-exit-node"));
        }
    }

    @Test
    public void denseMultiPassChartLabelsStayInsideCardAndResolveMemberSensorLanesAndNoisyOcr() throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();

        // Register parent LaneSystem (Lane 41) and child Rapiscan sensor (urn:osh:sensor:rapiscan:lane-41)
        String parentLaneUid = "urn:osh:system:lane:lane-41";
        BigId parentLaneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(parentLaneUid).name("Lane 41").build())).getInternalID();

        String childRapiscanUid = "urn:osh:sensor:rapiscan:lane-41";
        BigId childRapiscanSysId = db.getSystemDescStore().add(parentLaneSysId, new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(childRapiscanUid).name("Rapiscan RPM 41").build())).getInternalID();

        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent grossOccStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        BigId rapiscanOccDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(childRapiscanSysId, childRapiscanUid))
                .withName("occupancy")
                .withRecordDescription(grossOccStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        DataComponent ocrStruct = rad.createVehicleOcrRecord();
        BigId laneOcrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(parentLaneSysId, parentLaneUid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant baseTime = Instant.parse("2026-11-14T18:00:00Z");
        for (int i = 0; i < 31; i++) {
            Instant pStart = baseTime.plusSeconds(i * 120L);
            Instant pEnd = pStart.plusSeconds(8L);
            Occupancy occ = new Occupancy.Builder()
                    .samplingTime(pEnd.getEpochSecond())
                    .occupancyCount(880 + i)
                    .startTime(pStart.getEpochSecond())
                    .endTime(pEnd.getEpochSecond())
                    .gammaAlarm(i != 1)
                    .neutronAlarm(i % 7 == 3)
                    .maxGammaCount(i == 1 ? 120 : 860 + (i % 6) * 10)
                    .maxNeutronCount(i % 7 == 3 ? 58 + i : 4)
                    .build();
            BigId occBigId = db.getObservationStore().add(new ObsData.Builder()
                    .withDataStream(rapiscanOccDs)
                    .withPhenomenonTime(pStart)
                    .withResultTime(pEnd)
                    .withResult(Occupancy.fromOccupancy(occ))
                    .build());
            String occObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(occBigId);

            // Include noisy shipping-line logo text ("tex TGBU355853") on Pass #3
            String rawOcrText = (i == 2) ? "tex TGBU355853" : "TGBU 355853-7";
            VehicleOcrResult ocr = new VehicleOcrResult.Builder()
                    .sampleTime(pEnd)
                    .occupancyObsId(occObsId)
                    .idType(VehicleOcrResult.ID_TYPE_CONTAINER)
                    .value(rawOcrText)
                    .normalizedValue("TGBU3558537")
                    .checksumValid(true)
                    .confidence(0.95f)
                    .readCount(2)
                    .cameraUid("urn:osh:sensor:ffmpeg:lane:lane-41:0")
                    .frameTime(pStart.plusSeconds(2))
                    .build();
            db.getObservationStore().add(new ObsData.Builder()
                    .withDataStream(laneOcrDs)
                    .withPhenomenonTime(pEnd)
                    .withResultTime(pEnd)
                    .withResult(VehicleOcrResult.createDataBlock(ocrStruct, ocr))
                    .build());
        }

        // Scoped query by parent LaneSystem UID must resolve all 31 child-sensor occupancies
        String specJson = """
                {
                  "vehicleId": "TGBU3558537",
                  "matchMode": "equals",
                  "laneUID": "urn:osh:system:lane:lane-41"
                }
                """;
        DataComponent cmdDesc = reportControl.getCommandDescription().copy();
        String pdfPath = submitReport(
                cmdDesc, 501, ReportCmdType.VEHICLE_INCIDENT_PDF, baseTime.minusSeconds(60), baseTime.plusSeconds(7200), specJson);

        record PositionedSpan(int page, String text, float minX, float minY, float maxY) {}
        List<PositionedSpan> spans = new ArrayList<>();

        try (InputStream in = readReportObject(pdfPath);
             PDDocument doc = Loader.loadPDF(in.readAllBytes())) {
            String fullText = new PDFTextStripper().getText(doc);
            assertTrue(fullText.contains("Lane 41"));
            assertTrue(fullText.contains("TGBU 355853-7"));
            assertTrue(fullText.contains("Camera 0 (lane-41)"));
            assertFalse("Raw child Rapiscan URN should resolve to Lane 41", fullText.contains("urn:osh:sensor:rapiscan:lane-41"));
            assertFalse("Raw FFmpeg camera URN should be formatted cleanly", fullText.contains("urn:osh:sensor:ffmpeg:lane:lane-41:0"));
            assertFalse("Extraneous shipping-line OCR prefix 'tex ' should be stripped", fullText.contains("tex TGBU"));

            for (int p = 1; p <= doc.getNumberOfPages(); p++) {
                final int pageNum = p;
                PDFTextStripper posStripper = new PDFTextStripper() {
                    @Override
                    protected void writeString(String text, List<TextPosition> textPositions) throws IOException {
                        if (text != null && !text.isBlank() && textPositions != null && !textPositions.isEmpty()) {
                            float minX = Float.MAX_VALUE;
                            float minY = Float.MAX_VALUE;
                            float maxY = -Float.MAX_VALUE;
                            for (TextPosition tp : textPositions) {
                                float x = tp.getTextMatrix().getTranslateX();
                                float y = tp.getTextMatrix().getTranslateY();
                                minX = Math.min(minX, x);
                                minY = Math.min(minY, y);
                                maxY = Math.max(maxY, y);
                            }
                            spans.add(new PositionedSpan(pageNum, text.trim(), minX, minY, maxY));
                        }
                        super.writeString(text, textPositions);
                    }
                };
                posStripper.setStartPage(p);
                posStripper.setEndPage(p);
                posStripper.getText(doc);
            }
        }

        PositionedSpan xAxisTitle = spans.stream()
                .filter(s -> s.text().contains("Chronological Vehicle Pass"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing 'Chronological Vehicle Pass' axis title"));

        List<PositionedSpan> rotatedPassTicks = spans.stream()
                .filter(s -> s.page() == xAxisTitle.page() && s.text().startsWith("Pass #") && s.text().contains("("))
                .toList();
        assertFalse("Expected rotated Pass # category ticks on chart page", rotatedPassTicks.isEmpty());

        for (PositionedSpan tick : rotatedPassTicks) {
            assertTrue("Rotated tick '" + tick.text() + "' crossed left card margin: minX=" + tick.minX(),
                    tick.minX() >= 38f);
            assertTrue("Rotated tick '" + tick.text() + "' overlapped X-axis title: tick.minY="
                            + tick.minY() + " vs xAxisTitle.maxY=" + xAxisTitle.maxY(),
                    tick.minY() >= xAxisTitle.maxY() + 6f);
            assertTrue("Rotated tick '" + tick.text() + "' sloped downward instead of upward-right: minY="
                            + tick.minY() + ", maxY=" + tick.maxY(),
                    tick.maxY() > tick.minY() + 8f);
        }

        spans.stream()
                .filter(s -> s.page() == xAxisTitle.page()
                        && s.text().contains("Adjudication, Camera OCR & Spectroscopic Chain"))
                .findFirst()
                .ifPresent(nextHeader -> assertTrue(
                        "Section 3 header overlapped chart card: nextHeader.maxY="
                                + nextHeader.maxY() + " vs xAxisTitle.minY=" + xAxisTitle.minY(),
                        nextHeader.maxY() <= xAxisTitle.minY() - 14f));
    }

    @Test
    public void grossCountingCompletedSecondaryWithUploadedSpectrumCountsAsSpectroscopicSecondary() throws Exception {
        var sml = new SMLHelper();
        String laneUid = "urn:osh:system:lane:gross-sec-lane";
        BigId laneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name("Gross Secondary Lane").build())).getInternalID();

        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent grossOccStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(grossOccStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        LaneSystem dummyLane = new LaneSystem();
        dummyLane.setParentHub(hub);
        AdjudicationControl adjControl = new AdjudicationControl(dummyLane) {};
        Method createResultMethod = AdjudicationControl.class.getDeclaredMethod(
                "createResultData", Adjudication.class, String.class);
        createResultMethod.setAccessible(true);

        BigId cmdStream = db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(adjControl.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(adjControl.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant baseTime = Instant.parse("2026-11-15T10:00:00Z");
        Instant occStart = baseTime.plusSeconds(30);
        Instant occEnd = occStart.plusSeconds(6);
        Occupancy occ = new Occupancy.Builder()
                .samplingTime(occEnd.getEpochSecond())
                .occupancyCount(301)
                .startTime(occStart.getEpochSecond())
                .endTime(occEnd.getEpochSecond())
                .gammaAlarm(true)
                .neutronAlarm(false)
                .maxGammaCount(2940)
                .maxNeutronCount(11)
                .adjudicatedIds(List.of("code:3"))
                .build();
        BigId occBigId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDs)
                .withPhenomenonTime(occStart)
                .withResultTime(occEnd)
                .withResult(Occupancy.fromOccupancy(occ))
                .build());
        String occObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(occBigId);

        // Completed secondary inspection with uploaded .spe + .n42 attachments (no webIdObsIds on Occupancy)
        Adjudication adj = new Adjudication.Builder()
                .feedback("Handheld RIID secondary inspection confirmed I-131 patient")
                .adjudicationCode(3)
                .isotopes(List.of("Iodine131"))
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.COMPLETED)
                .filePaths(List.of(
                        "/buckets/adjudication/nimo-evidence.txt",
                        "/buckets/adjudication/secondary-scan-i131.spe"
                ))
                .occupancyObsId(occObsId)
                .vehicleId("MED-VAN-404")
                .build();
        recordCompletedAdjudication(cmdStream, adjControl, createResultMethod, adj, "sec-op", occEnd.plusSeconds(20));

        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<String> searchResp = client.send(HttpRequest.newBuilder()
                .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search?vehicleId=MED-VAN-404&matchMode=equals"))
                .header("Authorization", basicAuth())
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, searchResp.statusCode());

        JsonObject searchJson = JsonParser.parseString(searchResp.body()).getAsJsonObject();
        JsonObject summary = searchJson.getAsJsonObject("summary");
        assertEquals(1, summary.get("totalPasses").getAsInt());
        assertEquals(1, summary.get("alarmingPasses").getAsInt());
        assertEquals(1, summary.get("spectroscopicPasses").getAsInt());

        DataComponent cmdDesc = reportControl.getCommandDescription().copy();
        String adjJsonPath = submitReport(
                cmdDesc,
                405,
                ReportCmdType.ADJUDICATION_JSON,
                baseTime,
                baseTime.plusSeconds(600),
                laneUid
        );
        try (InputStream in = readReportObject(adjJsonPath)) {
            JsonObject adjReportJson = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject adjSummary = adjReportJson.getAsJsonObject("summary");
            assertEquals(1L, adjSummary.get("secondaryInspectionsCompleted").getAsLong());
            assertEquals(1L, adjSummary.get("spectroscopicSecondaries").getAsLong());
        }
    }

    @Test
    public void extractsSchemaAwareRadiationProfilesAcrossRapiscanAspectAndRs350AndSupportsProfileOnlyFastPath() throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();

        // 1. Rapiscan lane (11-atom GammaOutput + 7-atom NeutronOutput with String alarmState at atom 1)
        String rapLaneUid = "urn:osh:system:lane:rapiscan-prof-lane";
        BigId rapLaneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(rapLaneUid).name("Rapiscan Profile Lane").build())).getInternalID();
        String rapChildUid = "urn:osh:sensor:rapiscan:rapiscan-prof-lane";
        BigId rapChildSysId = db.getSystemDescStore().add(rapLaneSysId, new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(rapChildUid).name("Rapiscan Sensor").build())).getInternalID();

        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent grossOccStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        BigId rapOccDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(rapChildSysId, rapChildUid))
                .withName("occupancy")
                .withRecordDescription(grossOccStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        DataComponent rapGammaStruct = rad.createRecord()
                .name("gammaCounts")
                .definition(RADHelper.getRadUri("Gamma"))
                .addField("samplingTime", rad.createPrecisionTimeStamp())
                .addField("alarmState", rad.createGammaAlarmState())
                .addField("gammaGrossCount", rad.createGammaGrossCount())
                .addField("gammaCount1", rad.createGammaCount(1))
                .addField("gammaCount2", rad.createGammaCount(2))
                .addField("gammaCount3", rad.createGammaCount(3))
                .addField("gammaCount4", rad.createGammaCount(4))
                .addField("gammaCountPerInterval1", rad.createGammaCountPerInterval(1))
                .addField("gammaCountPerInterval2", rad.createGammaCountPerInterval(2))
                .addField("gammaCountPerInterval3", rad.createGammaCountPerInterval(3))
                .addField("gammaCountPerInterval4", rad.createGammaCountPerInterval(4))
                .build();
        BigId rapGammaDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(rapChildSysId, rapChildUid))
                .withName("gammaCounts")
                .withRecordDescription(rapGammaStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        DataComponent rapNeutronStruct = rad.createRecord()
                .name("neutronCounts")
                .definition(RADHelper.getRadUri("neutron-counts"))
                .addField("samplingTime", rad.createPrecisionTimeStamp())
                .addField("alarmState", rad.createNeutronAlarmState())
                .addField("neutronGrossCount", rad.createNeutronGrossCount())
                .addField("neutronCount1", rad.createNeutronCount(1))
                .addField("neutronCount2", rad.createNeutronCount(2))
                .addField("neutronCount3", rad.createNeutronCount(3))
                .addField("neutronCount4", rad.createNeutronCount(4))
                .build();
        BigId rapNeutronDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(rapChildSysId, rapChildUid))
                .withName("neutronCounts")
                .withRecordDescription(rapNeutronStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        // 2. Aspect lane (5-atom GammaOutput with String alarmState at atom 1 and background/variance at atoms 3..4)
        String aspLaneUid = "urn:osh:system:lane:aspect-prof-lane";
        BigId aspLaneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(aspLaneUid).name("Aspect Profile Lane").build())).getInternalID();
        BigId aspOccDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(aspLaneSysId, aspLaneUid))
                .withName("occupancy")
                .withRecordDescription(grossOccStruct.copy())
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        DataComponent aspGammaStruct = rad.createRecord()
                .name("gammaCounts")
                .definition(RADHelper.getRadUri("Gamma"))
                .addField("samplingTime", rad.createPrecisionTimeStamp())
                .addField("alarmState", rad.createGammaAlarmState())
                .addField("gammaGrossCount", rad.createGammaGrossCount())
                .addField("gammaBackground", rad.createGammaBackground())
                .addField("gammaVariance", rad.createGammaVariance())
                .build();
        BigId aspGammaDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(aspLaneSysId, aspLaneUid))
                .withName("gammaCounts")
                .withRecordDescription(aspGammaStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        // 3. RS350 lane (variable-length ForegroundOutput + BackgroundOutput that must be excluded)
        String rsLaneUid = "urn:osh:system:lane:rs350-prof-lane";
        BigId rsLaneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(rsLaneUid).name("RS350 Profile Lane").build())).getInternalID();
        BigId rsOccDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(rsLaneSysId, rsLaneUid))
                .withName("occupancy")
                .withRecordDescription(OccupancyExtended.createExtendedRecordStructure())
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        DataComponent rsFgStruct = rad.createRecord()
                .name("foregroundReport")
                .definition(RADHelper.getRadUri("ForegroundReport"))
                .addField("samplingTime", rad.createPrecisionTimeStamp())
                .addField("duration", rad.createDuration())
                .addField("linearSpectrumCount", rad.createArraySize("linearSpectrumCount", "linearSpectrumCount", "Linear Spectrum Count"))
                .addField("linearSpectrum", rad.createLinearSpectrum())
                .addField("compressedSpectrumCount", rad.createArraySize("compressedSpectrumCount", "compressedSpectrumCount", "Compressed Spectrum Count"))
                .addField("compressedSpectrum", rad.createCompressedSpectrum())
                .addField("gammaGrossCount", rad.createGammaGrossCount())
                .addField("neutronGrossCount", rad.createNeutronGrossCount())
                .addField("doseRate", rad.createDoseUSVh())
                .build();
        BigId rsFgDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(rsLaneSysId, rsLaneUid))
                .withName("foregroundReport")
                .withRecordDescription(rsFgStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        DataComponent rsBgStruct = rsFgStruct.copy();
        rsBgStruct.setName("backgroundReport");
        rsBgStruct.setDefinition(RADHelper.getRadUri("BackgroundReport"));
        BigId rsBgDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(rsLaneSysId, rsLaneUid))
                .withName("backgroundReport")
                .withRecordDescription(rsBgStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant t0 = Instant.parse("2026-11-16T18:00:00Z");

        // Rapiscan Occupancy + 2 detector samples (sample 0: interval-only GS tick; sample 1: full Alarm 884 G / 19 N)
        Occupancy rapOcc = new Occupancy.Builder()
                .samplingTime(t0.plusSeconds(4).getEpochSecond())
                .occupancyCount(501)
                .startTime(t0.getEpochSecond())
                .endTime(t0.plusSeconds(4).getEpochSecond())
                .gammaAlarm(true)
                .neutronAlarm(true)
                .maxGammaCount(884)
                .maxNeutronCount(19)
                .build();
        String rapObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(
                db.getObservationStore().add(new ObsData.Builder()
                        .withDataStream(rapOccDs)
                        .withPhenomenonTime(t0)
                        .withResultTime(t0.plusSeconds(4))
                        .withResult(Occupancy.fromOccupancy(rapOcc))
                        .build()));

        DataBlock rapG0 = rapGammaStruct.createDataBlock();
        rapG0.setTimeStamp(0, t0.plusSeconds(1));
        rapG0.setStringValue(1, "Scan");
        rapG0.setIntValue(2, 0);
        rapG0.setIntValue(7, 50);
        rapG0.setIntValue(8, 52);
        rapG0.setIntValue(9, 48);
        rapG0.setIntValue(10, 50);
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(rapGammaDs)
                .withPhenomenonTime(t0.plusSeconds(1))
                .withResultTime(t0.plusSeconds(1))
                .withResult(rapG0)
                .build());

        DataBlock rapG1 = rapGammaStruct.createDataBlock();
        rapG1.setTimeStamp(0, t0.plusSeconds(2));
        rapG1.setStringValue(1, "Alarm");
        rapG1.setIntValue(2, 884);
        rapG1.setIntValue(3, 220);
        rapG1.setIntValue(4, 222);
        rapG1.setIntValue(5, 221);
        rapG1.setIntValue(6, 221);
        rapG1.setIntValue(7, 55);
        rapG1.setIntValue(8, 56);
        rapG1.setIntValue(9, 55);
        rapG1.setIntValue(10, 55);
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(rapGammaDs)
                .withPhenomenonTime(t0.plusSeconds(2))
                .withResultTime(t0.plusSeconds(2))
                .withResult(rapG1)
                .build());

        DataBlock rapN1 = rapNeutronStruct.createDataBlock();
        rapN1.setLongValue(0, t0.plusSeconds(2).getEpochSecond());
        rapN1.setStringValue(1, "Alarm");
        rapN1.setIntValue(2, 19);
        rapN1.setIntValue(3, 5);
        rapN1.setIntValue(4, 5);
        rapN1.setIntValue(5, 5);
        rapN1.setIntValue(6, 4);
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(rapNeutronDs)
                .withPhenomenonTime(t0.plusSeconds(2))
                .withResultTime(t0.plusSeconds(2))
                .withResult(rapN1)
                .build());

        // Aspect Occupancy + sample (640 gross count; background=180.5 & variance=12.4 must NOT be summed)
        Instant t1 = t0.plusSeconds(60);
        Occupancy aspOcc = new Occupancy.Builder()
                .samplingTime(t1.plusSeconds(4).getEpochSecond())
                .occupancyCount(601)
                .startTime(t1.getEpochSecond())
                .endTime(t1.plusSeconds(4).getEpochSecond())
                .gammaAlarm(true)
                .maxGammaCount(640)
                .build();
        String aspObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(
                db.getObservationStore().add(new ObsData.Builder()
                        .withDataStream(aspOccDs)
                        .withPhenomenonTime(t1)
                        .withResultTime(t1.plusSeconds(4))
                        .withResult(Occupancy.fromOccupancy(aspOcc))
                        .build()));

        DataBlock aspG = aspGammaStruct.createDataBlock();
        aspG.setDoubleValue(0, t1.plusSeconds(2).getEpochSecond());
        aspG.setStringValue(1, "Alarm");
        aspG.setIntValue(2, 640);
        aspG.setDoubleValue(3, 180.5);
        aspG.setDoubleValue(4, 12.4);
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(aspGammaDs)
                .withPhenomenonTime(t1.plusSeconds(2))
                .withResultTime(t1.plusSeconds(2))
                .withResult(aspG)
                .build());

        // RS350 Occupancy + variable-length ForegroundOutput (3190 G / 17 N) + BackgroundOutput (99999 must be ignored)
        Instant t2 = t0.plusSeconds(120);
        OccupancyExtended rsOcc = (OccupancyExtended) new OccupancyExtended.Builder()
                .alarmCategory("Gamma-Isotope")
                .samplingTime(t2.plusSeconds(6).getEpochSecond())
                .occupancyCount(701)
                .startTime(t2.getEpochSecond())
                .endTime(t2.plusSeconds(6).getEpochSecond())
                .gammaAlarm(true)
                .neutronAlarm(true)
                .maxGammaCount(3190)
                .maxNeutronCount(17)
                .build();
        String rsObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(
                db.getObservationStore().add(new ObsData.Builder()
                        .withDataStream(rsOccDs)
                        .withPhenomenonTime(t2)
                        .withResultTime(t2.plusSeconds(6))
                        .withResult(OccupancyExtended.fromOccupancy(rsOcc))
                        .build()));

        DataBlock rsFgBlock = buildRs350SpectrumBlock(rsFgStruct, t2.plusSeconds(3), 8, 4, 3190.0, 17.0, 0.42);
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(rsFgDs)
                .withPhenomenonTime(t2.plusSeconds(3))
                .withResultTime(t2.plusSeconds(3))
                .withResult(rsFgBlock)
                .build());

        DataBlock rsBgBlock = buildRs350SpectrumBlock(rsBgStruct, t2.plusSeconds(3), 8, 4, 99999.0, 999.0, 9.9);
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(rsBgDs)
                .withPhenomenonTime(t2.plusSeconds(3))
                .withResultTime(t2.plusSeconds(3))
                .withResult(rsBgBlock)
                .build());

        // Exercise profileOnlyObsIds fast-path with empty vehicleId
        HttpClient client = HttpClient.newHttpClient();
        String joinedObsIds = String.join(",", rapObsId, aspObsId, rsObsId);
        HttpResponse<String> fastResp = client.send(HttpRequest.newBuilder()
                .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search?profileOnlyObsIds="
                        + URLEncoder.encode(joinedObsIds, StandardCharsets.UTF_8)))
                .header("Authorization", basicAuth())
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, fastResp.statusCode());

        JsonObject fastJson = JsonParser.parseString(fastResp.body()).getAsJsonObject();
        JsonArray fastPasses = fastJson.getAsJsonArray("passes");
        assertEquals(3, fastPasses.size());

        JsonArray rapProfile = fastPasses.get(0).getAsJsonObject().getAsJsonArray("radiationProfile");
        assertEquals(2, rapProfile.size());
        assertEquals(200, rapProfile.get(0).getAsJsonObject().get("gammaCounts").getAsInt());
        assertEquals(884, rapProfile.get(1).getAsJsonObject().get("gammaCounts").getAsInt());
        assertEquals(19, rapProfile.get(1).getAsJsonObject().get("neutronCounts").getAsInt());

        JsonArray aspProfile = fastPasses.get(1).getAsJsonObject().getAsJsonArray("radiationProfile");
        assertEquals(1, aspProfile.size());
        assertEquals(640, aspProfile.get(0).getAsJsonObject().get("gammaCounts").getAsInt());

        JsonArray rsProfile = fastPasses.get(2).getAsJsonObject().getAsJsonArray("radiationProfile");
        assertEquals(1, rsProfile.size());
        assertEquals(3190, rsProfile.get(0).getAsJsonObject().get("gammaCounts").getAsInt());
        assertEquals(17, rsProfile.get(0).getAsJsonObject().get("neutronCounts").getAsInt());
    }

    @Test
    public void dynamicOcrStreamAdditionScansOnlyNewStreamAndScopesLaneQueriesWithoutFullRescan() throws Exception {
        var parallelismField = VehicleIncidentAggregator.class.getDeclaredField("PROFILE_LOAD_PARALLELISM");
        parallelismField.setAccessible(true);
        assertTrue("Profile loader parallelism must stay <= 2 to honor DuckDB session cap",
                parallelismField.getInt(null) <= 2);

        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        DataComponent ocrStruct = rad.createVehicleOcrRecord();

        LaneSystem dummyLane = new LaneSystem();
        dummyLane.setParentHub(hub);
        AdjudicationControl adjControl = new AdjudicationControl(dummyLane) {};
        Method createResultMethod = AdjudicationControl.class.getDeclaredMethod(
                "createResultData", Adjudication.class, String.class);
        createResultMethod.setAccessible(true);

        String lane41Uid = "urn:osh:system:lane:lane-41";
        BigId lane41SysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(lane41Uid).name("Lane 41").build())).getInternalID();
        BigId lane41OccDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(lane41SysId, lane41Uid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId lane41OcrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(lane41SysId, lane41Uid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId lane41CmdStream = db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(lane41SysId, lane41Uid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(adjControl.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(adjControl.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        String lane42Uid = "urn:osh:system:lane:lane-42";
        BigId lane42SysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(lane42Uid).name("Lane 42").build())).getInternalID();
        BigId lane42OccDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(lane42SysId, lane42Uid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId lane42OcrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(lane42SysId, lane42Uid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId lane42CmdStream = db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(lane42SysId, lane42Uid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(adjControl.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(adjControl.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant t0 = Instant.now().minus(java.time.Duration.ofDays(2))
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        String occ41Id = addSimpleOccupancyAndOcr(
                lane41OccDs, lane41OcrDs, ocrStruct, 4101, t0, "CSQU3054383");
        String occ42Id = addSimpleOccupancyAndOcr(
                lane42OccDs, lane42OcrDs, ocrStruct, 4201, t0.plusSeconds(30), "HLXU8123450");

        Adjudication adj42 = new Adjudication.Builder()
                .feedback("Secondary manifest check")
                .adjudicationCode(4)
                .isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId(occ42Id)
                .vehicleId("HLXU8123450")
                .build();
        recordCompletedAdjudication(lane42CmdStream, adjControl, createResultMethod, adj42, "gate-op", t0.plusSeconds(40));

        // Wrap IObsSystemDatabase + IObsStore to record every selectEntries / select ObsFilter
        List<org.sensorhub.api.datastore.obs.ObsFilter> recordedObsFilters = new ArrayList<>();
        List<org.sensorhub.api.datastore.obs.ObsFilter> recordedSelectEntriesFilters = new ArrayList<>();
        org.sensorhub.api.datastore.obs.IObsStore realObsStore = db.getObservationStore();
        org.sensorhub.api.datastore.obs.IObsStore instrumentedObsStore =
                (org.sensorhub.api.datastore.obs.IObsStore) java.lang.reflect.Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.obs.IObsStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.obs.IObsStore.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if (("selectEntries".equals(name) || "select".equals(name))
                                    && args != null && args.length == 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f) {
                                recordedObsFilters.add(f);
                                if ("selectEntries".equals(name)) {
                                    recordedSelectEntriesFilters.add(f);
                                }
                            }
                            return method.invoke(realObsStore, args);
                        });
        IObsSystemDatabase instrumentedDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> {
                    if ("getObservationStore".equals(method.getName())) {
                        return instrumentedObsStore;
                    }
                    return method.invoke(db, args);
                });

        // 1. Initial node-wide warmup loads lane 41 and lane 42 once
        var allSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "", "", VehicleIncidentAggregator.MatchMode.IS_NOT_EMPTY, "", false, List.of());
        var warmResult = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate", allSpec, null, null, 200);
        assertEquals(2, warmResult.passes().size());

        // 2. Scoped lane queries reuse the node-wide cache with zero unbounded IObsStore scans
        recordedObsFilters.clear();
        var lane41OnlySpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "", "", VehicleIncidentAggregator.MatchMode.IS_NOT_EMPTY, lane41Uid, false, List.of());
        var lane41Result = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate", lane41OnlySpec, null, null, 200);
        assertEquals(1, lane41Result.passes().size());
        assertEquals(occ41Id, lane41Result.passes().get(0).occupancyObsId());
        assertEquals("CSQU3054383", lane41Result.passes().get(0).normalizedVehicleId());
        for (var f : recordedObsFilters) {
            if (f.getInternalIDs() == null) {
                assertNotNull("Scoped query on warm cache must never issue an unbounded stream scan",
                        f.getResultTime());
            }
        }

        var lane42OnlySpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "", "", VehicleIncidentAggregator.MatchMode.IS_NOT_EMPTY, lane42Uid, false, List.of());
        var lane42Result = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate", lane42OnlySpec, null, null, 200);
        assertEquals(1, lane42Result.passes().size());
        assertEquals(occ42Id, lane42Result.passes().get(0).occupancyObsId());
        assertEquals("HLXU8123450", lane42Result.passes().get(0).normalizedVehicleId());

        // 3. Dynamically add Lane 50 with a brand-new vehicleOcr stream (2 hot rows) + 1 new row on Lane 41
        String lane50Uid = "urn:osh:system:lane:lane-50";
        BigId lane50SysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(lane50Uid).name("Lane 50").build())).getInternalID();
        BigId lane50OccDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(lane50SysId, lane50Uid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId lane50OcrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(lane50SysId, lane50Uid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId lane50CmdStream = db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(lane50SysId, lane50Uid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(adjControl.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(adjControl.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        String occ50A = addSimpleOccupancyAndOcr(
                lane50OccDs, lane50OcrDs, ocrStruct, 5001, t0.plusSeconds(120), "MAEU9988776");
        String occ50B = addSimpleOccupancyAndOcr(
                lane50OccDs, lane50OcrDs, ocrStruct, 5002, t0.plusSeconds(150), "TGHU4455660");
        String occ41New = addSimpleOccupancyAndOcr(
                lane41OccDs, lane41OcrDs, ocrStruct, 4102, t0.plusSeconds(180), "OOLU7766554");

        Adjudication adj50 = new Adjudication.Builder()
                .feedback("New lane 50 clearance")
                .adjudicationCode(4)
                .isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId(occ50B)
                .vehicleId("TGHU4455660")
                .build();
        recordCompletedAdjudication(lane50CmdStream, adjControl, createResultMethod, adj50, "gate-op", t0.plusSeconds(160));

        recordedObsFilters.clear();
        recordedSelectEntriesFilters.clear();
        var afterLane50Result = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate", allSpec, null, null, 200);
        assertEquals(5, afterLane50Result.passes().size());

        List<org.sensorhub.api.datastore.obs.ObsFilter> unboundedStreamScans = recordedObsFilters.stream()
                .filter(f -> f.getInternalIDs() == null && f.getResultTime() == null && f.getPhenomenonTime() == null)
                .toList();
        assertEquals("Zero unbounded OCR stream scans may run during warmup or dynamic stream addition",
                0, unboundedStreamScans.size());

        List<org.sensorhub.api.datastore.obs.ObsFilter> hotWarmupScans = recordedSelectEntriesFilters.stream()
                .filter(f -> f.getInternalIDs() == null
                        && f.getResultTime() != null
                        && java.time.Duration.between(f.getResultTime().getMin(), f.getResultTime().getMax()).toDays() >= 29)
                .toList();
        assertEquals("Exactly one 30-day hot-window warmup scan should run for newly added Lane 50 only",
                1, hotWarmupScans.size());
        var scannedDsIds = hotWarmupScans.get(0).getDataStreamFilter().getInternalIDs();
        assertEquals("30-day hot-window warmup scan must target ONLY newly added Lane 50 stream, never previously warmed streams",
                java.util.Set.of(lane50OcrDs), scannedDsIds);

        // Verify exact match on both newly added Lane 50 and incrementally updated Lane 41, plus HTTP lanes filter
        var exact50Spec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "MAEU9988776", "MAEU9988776", VehicleIncidentAggregator.MatchMode.EQUALS, "", false, List.of());
        var exact50 = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate", exact50Spec, null, null, 200);
        assertEquals(1, exact50.passes().size());
        assertEquals(occ50A, exact50.passes().get(0).occupancyObsId());

        var exact41DeltaSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "OOLU7766554", "OOLU7766554", VehicleIncidentAggregator.MatchMode.EQUALS, "", false, List.of());
        var exact41Delta = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate", exact41DeltaSpec, null, null, 200);
        assertEquals(1, exact41Delta.passes().size());
        assertEquals(occ41New, exact41Delta.passes().get(0).occupancyObsId());

        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<String> httpScoped = client.send(HttpRequest.newBuilder()
                .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search?matchMode=isNotEmpty&laneUIDs="
                        + URLEncoder.encode(lane50Uid, StandardCharsets.UTF_8)))
                .header("Authorization", basicAuth())
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, httpScoped.statusCode());
        JsonObject httpScopedJson = JsonParser.parseString(httpScoped.body()).getAsJsonObject();
        assertEquals(2, httpScopedJson.get("totalMatched").getAsInt());
    }

    @Test
    public void rollingHotOcrWindowAndColdCqlMergeServeMultiYearSearchesAndEvictOldestWithoutWipingCache() throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        DataComponent ocrStruct = rad.createVehicleOcrRecord();

        String laneUid = "urn:osh:system:lane:multiyear-ocr-lane";
        BigId laneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name("Multi-Year OCR Lane").build())).getInternalID();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId ocrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Instant ancientStart = now.minus(java.time.Duration.ofDays(420));
        Instant historicalStart = now.minus(java.time.Duration.ofDays(75));
        Instant recentStart = now.minus(java.time.Duration.ofDays(3));

        // 1. Pre-hot-window historical transits (> 30d ago: 420d and 75d)
        String ancientObsId = addSimpleOccupancyAndOcr(
                occDs, ocrDs, ocrStruct, 7001, ancientStart, "MSCU7766550");
        // Lower-confidence duplicate read on ancientObsId to verify highest-confidence deduplication on cold CQL merge
        VehicleOcrResult lowConfAncient = new VehicleOcrResult.Builder()
                .sampleTime(ancientStart.plusSeconds(4))
                .occupancyObsId(ancientObsId)
                .idType(VehicleOcrResult.ID_TYPE_CONTAINER)
                .value("MSCU 776655-0")
                .normalizedValue("MSCU7766550")
                .checksumValid(true)
                .confidence(0.61f)
                .readCount(1)
                .cameraUid("urn:osh:sensor:cam-test")
                .frameTime(ancientStart.plusSeconds(1))
                .build();
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(ocrDs)
                .withPhenomenonTime(ancientStart.plusSeconds(4))
                .withResultTime(ancientStart.plusSeconds(4))
                .withResult(VehicleOcrResult.createDataBlock(ocrStruct, lowConfAncient))
                .build());

        String historicalObsId = addSimpleOccupancyAndOcr(
                occDs, ocrDs, ocrStruct, 7002, historicalStart, "MSCU7766550");
        addSimpleOccupancyAndOcr(
                occDs, ocrDs, ocrStruct, 7003, historicalStart.plusSeconds(120), "ZIMU1122334");
        String singleCharHistoricalObsId = addSimpleOccupancyAndOcr(
                occDs, ocrDs, ocrStruct, 7004, historicalStart.plusSeconds(240), "Q");

        // 2. Recent hot-window transits (< 30d ago)
        String recentObsId = addSimpleOccupancyAndOcr(
                occDs, ocrDs, ocrStruct, 8001, recentStart, "MSCU7766550");
        addSimpleOccupancyAndOcr(
                occDs, ocrDs, ocrStruct, 8002, recentStart.plusSeconds(60), "TCNU4400112");
        addSimpleOccupancyAndOcr(
                occDs, ocrDs, ocrStruct, 8003, recentStart.plusSeconds(120), "OOLU5500228");

        List<org.sensorhub.api.datastore.obs.ObsFilter> coldSelectFilters = new ArrayList<>();
        org.sensorhub.api.datastore.obs.IObsStore realObsStore = db.getObservationStore();
        org.sensorhub.api.datastore.obs.IObsStore instrumentedObsStore =
                (org.sensorhub.api.datastore.obs.IObsStore) java.lang.reflect.Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.obs.IObsStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.obs.IObsStore.class},
                        (proxy, method, args) -> {
                            if ("select".equals(method.getName())
                                    && args != null && args.length == 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f
                                    && f.getInternalIDs() == null) {
                                coldSelectFilters.add(f);
                            }
                            return method.invoke(realObsStore, args);
                        });
        IObsSystemDatabase instrumentedDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> {
                    if ("getObservationStore".equals(method.getName())) {
                        return instrumentedObsStore;
                    }
                    return method.invoke(db, args);
                });

        String cacheKey = String.valueOf(System.identityHashCode(instrumentedDb));

        // 3. 30-day search warms ONLY the 30-day hot window and issues ZERO cold obsStore.select calls
        var equalsSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "MSCU 776655-0", "MSCU7766550", VehicleIncidentAggregator.MatchMode.EQUALS, "", false, List.of());
        var hot30dResult = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule,
                instrumentedDb,
                "primary-gate-node",
                "Primary Gate",
                equalsSpec,
                now.minus(java.time.Duration.ofDays(30)),
                now.plusSeconds(60),
                200);
        assertEquals(1, hot30dResult.passes().size());
        assertEquals(recentObsId, hot30dResult.passes().get(0).occupancyObsId());
        assertEquals("30-day search must be served 100% from hot cache with 0 cold select calls",
                0, coldSelectFilters.size());

        VehicleIncidentAggregator.OcrSearchCacheSlot ocrSlot = VehicleIncidentAggregator.OCR_CACHE_BY_KEY.get(cacheKey);
        assertNotNull(ocrSlot);
        assertEquals("Warmup must load only the 3 recent (<30d) OCR records, never 420d/75d cold history",
                3, ocrSlot.allRecords.size());

        // Subsequent 7-day STARTS_WITH search also hits 100% hot cache with 0 cold select calls
        var startsWithSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "MSCU77", "MSCU77", VehicleIncidentAggregator.MatchMode.STARTS_WITH, "", false, List.of());
        var hot7dResult = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule,
                instrumentedDb,
                "primary-gate-node",
                "Primary Gate",
                startsWithSpec,
                now.minus(java.time.Duration.ofDays(7)),
                now.plusSeconds(60),
                200);
        assertEquals(1, hot7dResult.passes().size());
        assertEquals(recentObsId, hot7dResult.passes().get(0).occupancyObsId());
        assertEquals(0, coldSelectFilters.size());

        // 4. All-Time / multi-year EQUALS, STARTS_WITH, CONTAINS, and 1-char EQUALS merge hot cache + bounded pre-hot CQL2
        coldSelectFilters.clear();
        var allTimeEquals = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                equalsSpec, Instant.EPOCH, now.plusSeconds(60), 200);
        assertEquals(3, allTimeEquals.passes().size());
        List<String> matchedIds = allTimeEquals.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue(matchedIds.containsAll(List.of(ancientObsId, historicalObsId, recentObsId)));
        VehicleIncidentAggregator.VehiclePassRecord ancientPass = allTimeEquals.passes().stream()
                .filter(p -> ancientObsId.equals(p.occupancyObsId()))
                .findFirst()
                .orElseThrow();
        assertEquals("Highest confidence OCR read must win on cold deduplication",
                0.95f, ancientPass.ocr().confidence(), 0.001f);
        assertEquals("Exactly 1 pre-hot-window cold CQL select should execute", 1, coldSelectFilters.size());
        assertEquals(ocrSlot.hotWindowStart, coldSelectFilters.get(0).getResultTime().getMax());
        assertNotNull("Cold pre-window EQUALS filter must carry CQL2 pushdown", coldSelectFilters.get(0).getCQLFilter());
        assertTrue(coldSelectFilters.get(0).getCQLFilter().toString().contains("MSCU7766550"));

        coldSelectFilters.clear();
        var allTimeStartsWith = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                startsWithSpec, Instant.EPOCH, now.plusSeconds(60), 200);
        assertEquals(3, allTimeStartsWith.passes().size());
        assertFalse("Bounded pre-hot STARTS_WITH scan must execute chunked CQL2 queries", coldSelectFilters.isEmpty());
        assertTrue("Bounded pre-hot STARTS_WITH scan must short-circuit once no older records remain",
                coldSelectFilters.size() <= 4);
        for (var f : coldSelectFilters) {
            assertNotNull("Every bounded STARTS_WITH chunk must carry CQL2 pushdown", f.getCQLFilter());
            assertTrue(f.getCQLFilter().toString().contains("MSCU77"));
        }

        coldSelectFilters.clear();
        var containsSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "776655", "776655", VehicleIncidentAggregator.MatchMode.CONTAINS, "", false, List.of());
        var allTimeContains = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                containsSpec, Instant.EPOCH, now.plusSeconds(60), 200);
        assertEquals(3, allTimeContains.passes().size());
        assertFalse("Bounded pre-hot CONTAINS scan must execute chunked CQL2 queries", coldSelectFilters.isEmpty());
        assertTrue("Bounded pre-hot CONTAINS scan must short-circuit once no older records remain",
                coldSelectFilters.size() <= 4);
        for (var f : coldSelectFilters) {
            assertNotNull("Every bounded CONTAINS chunk must carry CQL2 pushdown", f.getCQLFilter());
            assertTrue(f.getCQLFilter().toString().contains("776655"));
        }

        coldSelectFilters.clear();
        var oneCharEqualsSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "Q", "Q", VehicleIncidentAggregator.MatchMode.EQUALS, "", false, List.of());
        var oneCharResult = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                oneCharEqualsSpec, Instant.EPOCH, now.plusSeconds(60), 200);
        assertEquals(1, oneCharResult.passes().size());
        assertEquals(singleCharHistoricalObsId, oneCharResult.passes().get(0).occupancyObsId());
        assertNotNull("1-character EQUALS must push down normalizedValue = 'Q'", coldSelectFilters.get(0).getCQLFilter());

        // 5. Bounded oldest-first eviction advances hotWindowStart without wiping recent cache entries
        Instant initialHotStart = ocrSlot.hotWindowStart;
        synchronized (ocrSlot) {
            ocrSlot.maxCachedEntries = 4;
        }
        String newestTargetObsId = addSimpleOccupancyAndOcr(
                occDs, ocrDs, ocrStruct, 8010, now.minusSeconds(180), "MSCU7766550");
        addSimpleOccupancyAndOcr(
                occDs, ocrDs, ocrStruct, 8011, now.minusSeconds(120), "EVIC1000001");
        String veryLatestObsId = addSimpleOccupancyAndOcr(
                occDs, ocrDs, ocrStruct, 8012, now.minusSeconds(60), "EVIC2000002");

        // Trigger incremental delta ingestion + oldest-first eviction via a 5-minute hot query
        var latestSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "EVIC2000002", "EVIC2000002", VehicleIncidentAggregator.MatchMode.EQUALS, "", false, List.of());
        var latestHot = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                latestSpec, now.minusSeconds(100), now.plusSeconds(60), 200);
        assertEquals(1, latestHot.passes().size());
        assertEquals(veryLatestObsId, latestHot.passes().get(0).occupancyObsId());

        assertTrue("Eviction must retain recent entries instead of wiping the cache",
                !ocrSlot.allRecords.isEmpty() && ocrSlot.allRecords.size() <= 4);
        assertTrue("hotWindowStart must advance monotonically to the oldest surviving hot record",
                ocrSlot.hotWindowStart.isAfter(initialHotStart));
        assertNotNull("Newest record must remain indexed in bestByOccObsId",
                ocrSlot.bestByOccObsId.get(veryLatestObsId));

        // All-Time search after eviction seamlessly merges newly evicted records (< hotWindowStart) + hot records
        var postEvictAllTime = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                equalsSpec, Instant.EPOCH, now.plusSeconds(60), 200);
        assertEquals(4, postEvictAllTime.passes().size());
        List<String> postEvictIds = postEvictAllTime.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue(postEvictIds.containsAll(List.of(ancientObsId, historicalObsId, recentObsId, newestTargetObsId)));
    }

    @Test
    public void highVolumeEmlCode9999AutoAdjudicationsNeverBloatCacheAndMaterializeDirectCommandIds() throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        DataComponent ocrStruct = rad.createVehicleOcrRecord();

        LaneSystem dummyLane = new LaneSystem();
        dummyLane.setParentHub(hub);
        AdjudicationControl adjControl = new AdjudicationControl(dummyLane) {};
        Method createResultMethod = AdjudicationControl.class.getDeclaredMethod(
                "createResultData", Adjudication.class, String.class);
        createResultMethod.setAccessible(true);

        String laneUid = "urn:osh:system:lane:eml-scale-lane";
        BigId laneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name("EML Scale Lane").build())).getInternalID();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId ocrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId cmdStream = db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(adjControl.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(adjControl.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Instant bulkBase = now.minus(java.time.Duration.ofDays(2));

        // 1. Insert 150 automated Code 9999 (EML Non-Threat, vehicleId="") + 10 Code 9998 (vehicleId="") records
        String sampleEmlFeedback = "Automated EML release " + Adjudication.EML_METADATA_PREFIX
                + "{\"result\":\"RELEASE\",\"overallSourceType\":\"NORM\",\"probabilityNORM\":0.952,\"probabilityThreat\":0.009}";
        Instant latestBulkReportTime = bulkBase;
        for (int i = 0; i < 160; i++) {
            Instant rt = bulkBase.plusSeconds(i * 10L);
            latestBulkReportTime = rt;
            int code = (i % 16 == 0)
                    ? Adjudication.EXTENDED_OCCUPANCY_GAMMA_CODE
                    : Adjudication.EML_NON_THREAT_CODE;
            String sender = (code == Adjudication.EXTENDED_OCCUPANCY_GAMMA_CODE)
                    ? Adjudication.EXTENDED_OCCUPANCY_AUTO_ADJUDICATOR_USERNAME
                    : Adjudication.EML_AUTO_ADJUDICATOR_USERNAME;
            Adjudication autoAdj = new Adjudication.Builder()
                    .feedback(code == Adjudication.EML_NON_THREAT_CODE ? sampleEmlFeedback : "Extended occupancy auto-adj")
                    .adjudicationCode(code)
                    .isotopes(List.of())
                    .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                    .filePaths(List.of())
                    .occupancyObsId("synthetic-eml-occ-" + i)
                    .vehicleId("")
                    .build();
            recordCompletedAdjudication(cmdStream, adjControl, createResultMethod, autoAdj, sender, rt);
        }

        // 2. Insert 1 operator adjudication with a non-empty vehicleId ("TRK-5501")
        Adjudication taggedAdj = new Adjudication.Builder()
                .feedback("Tagged commercial truck")
                .adjudicationCode(6)
                .isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId("tagged-occ-1")
                .vehicleId("TRK-5501")
                .build();
        recordCompletedAdjudication(cmdStream, adjControl, createResultMethod, taggedAdj, "gate-op", bulkBase.plusSeconds(2000));

        // 3. Target Pass B (historical >30d ago): OCR-matched occupancy with a blank-vehicleId operator Code 4 adjudication
        Instant histPassStart = now.minus(java.time.Duration.ofDays(65));
        Instant histPassEnd = histPassStart.plusSeconds(6);
        BigId histOccBigId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDs)
                .withPhenomenonTime(histPassStart)
                .withResultTime(histPassEnd)
                .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                        .samplingTime(histPassEnd.getEpochSecond())
                        .occupancyCount(9101)
                        .startTime(histPassStart.getEpochSecond())
                        .endTime(histPassEnd.getEpochSecond())
                        .gammaAlarm(true)
                        .maxGammaCount(2150)
                        .build()))
                .build());
        String histPassObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(histOccBigId);

        Adjudication histBlankVehicleAdj = new Adjudication.Builder()
                .feedback("Manifest verified potash shipment")
                .adjudicationCode(4)
                .isotopes(List.of("Potassium"))
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId(histPassObsId)
                .vehicleId("")
                .build();
        BigId histCmdKey = recordCompletedAdjudicationWithKey(
                cmdStream, adjControl, createResultMethod, histBlankVehicleAdj, "gate-op", histPassEnd.plusSeconds(25));
        String encodedHistCmdId = hub.getIdEncoders().getCommandIdEncoder().encodeID(histCmdKey);
        db.getObservationStore().put(histOccBigId, new ObsData.Builder()
                .withDataStream(occDs)
                .withPhenomenonTime(histPassStart)
                .withResultTime(histPassEnd)
                .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                        .samplingTime(histPassEnd.getEpochSecond())
                        .occupancyCount(9101)
                        .startTime(histPassStart.getEpochSecond())
                        .endTime(histPassEnd.getEpochSecond())
                        .gammaAlarm(true)
                        .maxGammaCount(2150)
                        .adjudicatedIds(List.of(encodedHistCmdId, "code:4"))
                        .build()))
                .build());
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(ocrDs)
                .withPhenomenonTime(histPassEnd)
                .withResultTime(histPassEnd)
                .withResult(VehicleOcrResult.createDataBlock(ocrStruct, new VehicleOcrResult.Builder()
                        .sampleTime(histPassEnd)
                        .occupancyObsId(histPassObsId)
                        .idType(VehicleOcrResult.ID_TYPE_CONTAINER)
                        .value("CMAU 908070-3")
                        .normalizedValue("CMAU9080703")
                        .checksumValid(true)
                        .confidence(0.96f)
                        .readCount(3)
                        .cameraUid("urn:osh:sensor:cam-eml")
                        .frameTime(histPassStart.plusSeconds(2))
                        .build()))
                .build());

        // 4. Target Pass A (recent <30d): OCR-matched occupancy with Code 9999 EML Non-Threat auto-adjudication (vehicleId="")
        Instant emlPassStart = now.minusSeconds(1800);
        Instant emlPassEnd = emlPassStart.plusSeconds(5);
        BigId emlOccBigId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDs)
                .withPhenomenonTime(emlPassStart)
                .withResultTime(emlPassEnd)
                .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                        .samplingTime(emlPassEnd.getEpochSecond())
                        .occupancyCount(9202)
                        .startTime(emlPassStart.getEpochSecond())
                        .endTime(emlPassEnd.getEpochSecond())
                        .gammaAlarm(true)
                        .maxGammaCount(1980)
                        .adjudicatedIds(List.of(Adjudication.EML_NON_THREAT_MARKER))
                        .build()))
                .build());
        String emlPassObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(emlOccBigId);

        String targetEmlFeedback = "EML automatic non-threat release " + Adjudication.EML_METADATA_PREFIX
                + "{\"result\":\"RELEASE\",\"overallSourceType\":\"NORM\",\"probabilityNORM\":0.965,\"probabilityThreat\":0.011}";
        Adjudication targetEmlAdj = new Adjudication.Builder()
                .feedback(targetEmlFeedback)
                .adjudicationCode(Adjudication.EML_NON_THREAT_CODE)
                .isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId(emlPassObsId)
                .vehicleId("")
                .build();
        Instant emlAdjReportTime = emlPassEnd.plusSeconds(2);
        BigId emlCmdKey = recordCompletedAdjudicationWithKey(
                cmdStream, adjControl, createResultMethod, targetEmlAdj,
                Adjudication.EML_AUTO_ADJUDICATOR_USERNAME, emlAdjReportTime);
        String encodedEmlCmdId = hub.getIdEncoders().getCommandIdEncoder().encodeID(emlCmdKey);

        // Update occupancy with encoded commandId + code:9999 marker exactly as AdjudicationControl does
        db.getObservationStore().put(emlOccBigId, new ObsData.Builder()
                .withDataStream(occDs)
                .withPhenomenonTime(emlPassStart)
                .withResultTime(emlPassEnd)
                .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                        .samplingTime(emlPassEnd.getEpochSecond())
                        .occupancyCount(9202)
                        .startTime(emlPassStart.getEpochSecond())
                        .endTime(emlPassEnd.getEpochSecond())
                        .gammaAlarm(true)
                        .maxGammaCount(1980)
                        .adjudicatedIds(List.of(Adjudication.EML_NON_THREAT_MARKER, encodedEmlCmdId, "code:9999"))
                        .build()))
                .build());
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(ocrDs)
                .withPhenomenonTime(emlPassEnd)
                .withResultTime(emlPassEnd)
                .withResult(VehicleOcrResult.createDataBlock(ocrStruct, new VehicleOcrResult.Builder()
                        .sampleTime(emlPassEnd)
                        .occupancyObsId(emlPassObsId)
                        .idType(VehicleOcrResult.ID_TYPE_CONTAINER)
                        .value("CMAU 908070-3")
                        .normalizedValue("CMAU9080703")
                        .checksumValid(true)
                        .confidence(0.98f)
                        .readCount(4)
                        .cameraUid("urn:osh:sensor:cam-eml")
                        .frameTime(emlPassStart.plusSeconds(2))
                        .build()))
                .build());

        // Instrument CommandStatusStore to inspect filters and pre-cap AdjudicationSearchCacheSlot to 10 entries
        List<org.sensorhub.api.datastore.command.CommandStatusFilter> recordedStatusFilters = new ArrayList<>();
        org.sensorhub.api.datastore.command.ICommandStatusStore realStatusStore = db.getCommandStatusStore();
        org.sensorhub.api.datastore.command.ICommandStatusStore instrumentedStatusStore =
                (org.sensorhub.api.datastore.command.ICommandStatusStore) java.lang.reflect.Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.command.ICommandStatusStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.command.ICommandStatusStore.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if (("selectEntries".equals(name) || "select".equals(name))
                                    && args != null && args.length >= 1
                                    && args[0] instanceof org.sensorhub.api.datastore.command.CommandStatusFilter f) {
                                recordedStatusFilters.add(f);
                            }
                            return method.invoke(realStatusStore, args);
                        });
        IObsSystemDatabase instrumentedDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> {
                    if ("getCommandStatusStore".equals(method.getName())) {
                        return instrumentedStatusStore;
                    }
                    return method.invoke(db, args);
                });

        String adjCacheKey = String.valueOf(System.identityHashCode(instrumentedDb));
        var preSlot = new VehicleIncidentAggregator.AdjudicationSearchCacheSlot(instrumentedDb);
        preSlot.maxCachedEntries = 10;
        VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.put(adjCacheKey, preSlot);

        var searchSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "CMAU 908070-3", "CMAU9080703", VehicleIncidentAggregator.MatchMode.EQUALS, "", false, List.of());
        var searchResult = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                searchSpec, Instant.EPOCH, now.plusSeconds(60), 200);

        // Verify AdjudicationSearchCacheSlot excluded all 161+ blank-vehicleId rows while advancing stream watermark
        assertEquals("Only the single non-empty-vehicleId adjudication should occupy AdjudicationSearchCacheSlot",
                1, preSlot.allEntries.size());
        assertEquals("TRK-5501", preSlot.allEntries.get(0).vehicleId());
        assertEquals(1, preSlot.seenStatusIds.size());
        final Instant expectedBulkWatermark = latestBulkReportTime;
        assertTrue("Stream watermark must still advance to the latest blank-vehicleId Code 9999 reportTime",
                preSlot.watermarkByStreamKey.values().stream()
                        .anyMatch(wm -> !wm.isBefore(emlAdjReportTime) && !wm.isBefore(expectedBulkWatermark)));

        // Verify direct commandId batch lookup materialized both blank-vehicleId adjudications (Code 4 + Code 9999 EML)
        List<org.sensorhub.api.datastore.command.CommandStatusFilter> directIdLookups = recordedStatusFilters.stream()
                .filter(f -> f.getCommandFilter() != null && f.getCommandFilter().getInternalIDs() != null)
                .toList();
        assertEquals("Both matched occupancies' adjudications must be fetched in a single batched internal-ID query",
                1, directIdLookups.size());
        assertEquals(
                java.util.Set.of(histCmdKey.toString(), emlCmdKey.toString()),
                directIdLookups.get(0).getCommandFilter().getInternalIDs().stream()
                        .map(Object::toString)
                        .collect(java.util.stream.Collectors.toSet()));

        assertEquals(2, searchResult.passes().size());
        VehicleIncidentAggregator.VehiclePassRecord matHist = searchResult.passes().stream()
                .filter(p -> histPassObsId.equals(p.occupancyObsId()))
                .findFirst()
                .orElseThrow();
        assertEquals("ocr", matHist.vehicleIdSource());
        assertEquals(1, matHist.adjudications().size());
        assertEquals(4, matHist.latestAdjudication().adjudicationCode());
        assertTrue(matHist.confirmedIsotopes().contains("Potassium"));

        VehicleIncidentAggregator.VehiclePassRecord matEml = searchResult.passes().stream()
                .filter(p -> emlPassObsId.equals(p.occupancyObsId()))
                .findFirst()
                .orElseThrow();
        assertEquals("ocr", matEml.vehicleIdSource());
        assertTrue("EML auto-released flag must be true", matEml.emlAutoReleased());
        assertFalse("EML auto-released pass must not be counted as an open alarm", matEml.isOpenAlarm());
        assertEquals(1, matEml.adjudications().size());
        assertEquals(Adjudication.EML_NON_THREAT_CODE, matEml.latestAdjudication().adjudicationCode());
        assertEquals("9999 (EML Non-Threat)", matEml.latestAdjudication().dispositionLabel());
        assertEquals("RELEASE", matEml.emlDecision());
        assertEquals("NORM", matEml.emlSourceType());
        assertNotNull(matEml.emlNormProbPct());
        assertEquals(96.5, matEml.emlNormProbPct(), 0.01);
        assertNotNull(matEml.emlThreatProbPct());
        assertEquals(1.1, matEml.emlThreatProbPct(), 0.01);

        // Also verify HTTP /adjudication/vehicle-search JSON summary reflects emlAutoReleasePasses=1, openAlarmPasses=0
        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<String> httpResp = client.send(HttpRequest.newBuilder()
                .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search?vehicleId=CMAU9080703&matchMode=equals"))
                .header("Authorization", basicAuth())
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, httpResp.statusCode());
        JsonObject httpJson = JsonParser.parseString(httpResp.body()).getAsJsonObject();
        assertEquals(2, httpJson.get("totalMatched").getAsInt());
        JsonObject summary = httpJson.getAsJsonObject("summary");
        assertEquals(1, summary.get("emlAutoReleasePasses").getAsInt());
        assertEquals(0, summary.get("openAlarmPasses").getAsInt());

        // Also verify Utils.countStatusResults and Utils.queryCommandStatus date-bounded issueTime pushdown via ADJUDICATION_JSON report
        DataComponent cmdDesc = reportControl.getCommandDescription().copy();
        String adjReportPath = submitReport(
                cmdDesc,
                601,
                ReportCmdType.ADJUDICATION_JSON,
                bulkBase.minusSeconds(60),
                now.plusSeconds(60),
                laneUid
        );
        try (InputStream in = readReportObject(adjReportPath)) {
            JsonObject adjReportJson = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals(162L, adjReportJson.getAsJsonObject("summary").get("totalRecords").getAsLong());
        }
    }

    @Test
    public void vehicleIncidentReportDisclosesLocalAndFederatedTruncationAndCapsPdfChartTo60Passes() throws Exception {
        Instant winStart = Instant.parse("2026-11-01T00:00:00Z");
        Instant winEnd = Instant.parse("2026-11-30T23:59:59Z");

        // Build 505 federated passes (> MAX_FEDERATED_PASSES = 500) to trigger federated truncation (5 omitted)
        StringBuilder fedJson = new StringBuilder(128_000);
        fedJson.append("{\"vehicleId\":\"MSCU 765432-1\",\"matchMode\":\"equals\",\"federatedPasses\":[");
        for (int i = 0; i < 505; i++) {
            if (i > 0) {
                fedJson.append(',');
            }
            Instant passStart = winStart.plusSeconds(300L * (i + 1));
            Instant passEnd = passStart.plusSeconds(6L);
            fedJson.append("{\"nodeId\":\"fed-node-1\",\"nodeName\":\"North Gate\",\"laneUid\":\"urn:osh:system:lane:north-1\",")
                    .append("\"laneName\":\"North Lane 1\",\"occupancyObsId\":\"fed-obs-").append(i).append("\",")
                    .append("\"occupancyCount\":").append(i + 1).append(",\"systemType\":\"Gross-Counting\",")
                    .append("\"startTime\":\"").append(passStart).append("\",\"endTime\":\"").append(passEnd).append("\",")
                    .append("\"samplingTime\":\"").append(passEnd).append("\",\"durationSeconds\":6.0,")
                    .append("\"gammaAlarm\":true,\"neutronAlarm\":false,\"maxGammaCount\":").append(1800 + (i % 400))
                    .append(",\"maxNeutronCount\":").append(8 + (i % 5))
                    .append(",\"vehicleId\":\"MSCU 765432-1\",\"normalizedVehicleId\":\"MSCU7654321\",\"vehicleIdSource\":\"ocr\"}");
        }
        fedJson.append("]}");
        String truncatedEnvelope = fedJson.toString();

        VehicleIncidentAggregator.VehicleIncidentSpec parsedSpec =
                VehicleIncidentAggregator.parseRequestSpec(truncatedEnvelope);
        assertEquals(VehicleIncidentAggregator.MAX_FEDERATED_PASSES, parsedSpec.federatedPasses().size());
        assertTrue("505 federated passes must flag federatedTruncated=true", parsedSpec.federatedTruncated());
        assertEquals("505 - 500 must report 5 omitted remote passes", 5, parsedSpec.federatedOmittedCount());

        // 1. PDF with maxResults=70 triggers BOTH local truncation (70 of 500) + federated truncation (5 omitted) + 60-pass chart cap
        ByteArrayOutputStream pdfOut = new ByteArrayOutputStream();
        new VehicleIncidentReport(pdfOut, winStart, winEnd, truncatedEnvelope, ReportFormat.PDF, oscarModule, 70)
                .generate();
        try (PDDocument doc = Loader.loadPDF(pdfOut.toByteArray())) {
            String pdfText = new PDFTextStripper().getText(doc);
            assertTrue("Truncated PDF must display amber match-limit warning title",
                    pdfText.contains("MATCH LIMIT REACHED"));
            assertTrue("Warning must disclose total matched before limit (500)", pdfText.contains("500"));
            assertTrue("Warning must disclose federated remote passes omitted (5)",
                    pdfText.contains("5 additional remote passes omitted"));
            assertTrue("Per-Pass Peak Radiation chart must cap to most recent 60 passes with clear subtitle",
                    pdfText.contains("Showing most recent 60 of 70 passes (Pass #11 - #70)"));
        }

        // 2. XLSX Incident Summary must include Total Matched Before Limit, Truncated=Yes, and Federated Passes Omitted
        ByteArrayOutputStream xlsxOut = new ByteArrayOutputStream();
        new VehicleIncidentReport(xlsxOut, winStart, winEnd, truncatedEnvelope, ReportFormat.XLSX, oscarModule, 70)
                .generate();
        Map<String, String> xlsxParts = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(xlsxOut.toByteArray()), StandardCharsets.UTF_8)) {
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                xlsxParts.put(ze.getName(), new String(zis.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        String summarySheetXml = xlsxParts.get("xl/worksheets/sheet3.xml");
        assertNotNull("Expected Incident Summary worksheet at sheet3.xml", summarySheetXml);
        assertTrue(summarySheetXml.contains("Total Matched Before Limit"));
        assertTrue(summarySheetXml.contains("<v>500</v>"));
        assertTrue(summarySheetXml.contains("Truncated"));
        assertTrue(summarySheetXml.contains("<t>Yes</t>"));
        assertTrue(summarySheetXml.contains("Federated Passes Omitted"));
        assertTrue(summarySheetXml.contains("<v>5</v>"));

        // 3. JSON payload discloses both local and federated truncation metadata
        ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
        new VehicleIncidentReport(jsonOut, winStart, winEnd, truncatedEnvelope, ReportFormat.JSON, oscarModule, 70)
                .generate();
        JsonObject jsonRoot = JsonParser.parseString(jsonOut.toString(StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(500, jsonRoot.get("totalMatched").getAsInt());
        assertTrue(jsonRoot.get("truncated").getAsBoolean());
        assertTrue(jsonRoot.get("federatedTruncated").getAsBoolean());
        assertEquals(5, jsonRoot.get("federatedOmittedCount").getAsInt());
        assertEquals(70, jsonRoot.getAsJsonArray("passes").size());

        // 4. Non-truncated report omits match-limit warning banner and marks Truncated=No in XLSX
        String smallEnvelope = """
                {
                  "vehicleId": "MSCU 765432-1",
                  "matchMode": "equals",
                  "federatedPasses": [
                    {
                      "nodeId": "fed-node-1",
                      "nodeName": "North Gate",
                      "laneUid": "urn:osh:system:lane:north-1",
                      "laneName": "North Lane 1",
                      "occupancyObsId": "fed-small-1",
                      "occupancyCount": 1,
                      "systemType": "Gross-Counting",
                      "startTime": "2026-11-05T10:00:00Z",
                      "endTime": "2026-11-05T10:00:06Z",
                      "samplingTime": "2026-11-05T10:00:06Z",
                      "durationSeconds": 6.0,
                      "gammaAlarm": true,
                      "neutronAlarm": false,
                      "maxGammaCount": 1950,
                      "maxNeutronCount": 10,
                      "vehicleId": "MSCU 765432-1",
                      "normalizedVehicleId": "MSCU7654321",
                      "vehicleIdSource": "ocr"
                    }
                  ]
                }
                """;
        ByteArrayOutputStream smallPdfOut = new ByteArrayOutputStream();
        new VehicleIncidentReport(smallPdfOut, winStart, winEnd, smallEnvelope, ReportFormat.PDF, oscarModule, 100)
                .generate();
        try (PDDocument doc = Loader.loadPDF(smallPdfOut.toByteArray())) {
            String smallText = new PDFTextStripper().getText(doc);
            assertFalse("Non-truncated PDF must not show match-limit warning",
                    smallText.contains("MATCH LIMIT REACHED"));
        }

        ByteArrayOutputStream smallXlsxOut = new ByteArrayOutputStream();
        new VehicleIncidentReport(smallXlsxOut, winStart, winEnd, smallEnvelope, ReportFormat.XLSX, oscarModule, 100)
                .generate();
        Map<String, String> smallParts = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(smallXlsxOut.toByteArray()), StandardCharsets.UTF_8)) {
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                smallParts.put(ze.getName(), new String(zis.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        String smallSummaryXml = smallParts.get("xl/worksheets/sheet3.xml");
        assertTrue(smallSummaryXml.contains("Total Matched Before Limit"));
        assertTrue(smallSummaryXml.contains("<t>No</t>"));
        assertFalse(smallSummaryXml.contains("Federated Passes Omitted"));
    }

    /**
     * Simulates {@code PostgisCommandStatusStore} exposing reflective
     * {@code selectEntriesWithNonEmptyJsonField} pushdown while failing loudly on
     * {@code isEmpty()} / {@code getNumRecords()} (which run {@code SELECT COUNT(*)}).
     */
    public static final class NonEmptyJsonFieldPushdownStatusStore
            extends org.sensorhub.api.datastore.command.EmptyCommandStatusStore {
        record NonEmptyCall(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter,
                String jsonFieldName,
                boolean orderedNewestFirst,
                int maxRows
        ) {}

        final Map<BigId, ICommandStatus> statuses = new java.util.LinkedHashMap<>();
        final List<NonEmptyCall> pushdownCalls = new ArrayList<>();
        final List<org.sensorhub.api.datastore.command.CommandStatusFilter> fallbackSelectFilters = new ArrayList<>();
        final List<java.util.concurrent.atomic.AtomicBoolean> streamClosedFlags = new ArrayList<>();
        boolean throwOnPushdown = false;

        public java.util.stream.Stream<Map.Entry<BigId, ICommandStatus>> selectEntriesWithNonEmptyJsonField(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter,
                String jsonFieldName,
                boolean orderedNewestFirst,
                int maxRows
        ) {
            pushdownCalls.add(new NonEmptyCall(filter, jsonFieldName, orderedNewestFirst, maxRows));
            if (throwOnPushdown) {
                throw new IllegalStateException("Simulated non-empty JSON pushdown failure");
            }
            var closed = new java.util.concurrent.atomic.AtomicBoolean(false);
            streamClosedFlags.add(closed);
            var comparator = java.util.Comparator.<Map.Entry<BigId, ICommandStatus>, Instant>comparing(
                    e -> e.getValue().getReportTime() != null ? e.getValue().getReportTime() : Instant.EPOCH);
            if (orderedNewestFirst) {
                comparator = comparator.reversed();
            }
            java.util.stream.Stream<Map.Entry<BigId, ICommandStatus>> s = filterByTime(filter).stream()
                    .filter(e -> hasNonEmptyVehicleId(e.getValue()))
                    .sorted(comparator);
            if (maxRows > 0) {
                s = s.limit(maxRows);
            }
            return s.toList().stream().onClose(() -> closed.set(true));
        }

        @Override
        public java.util.stream.Stream<Map.Entry<BigId, ICommandStatus>> selectEntries(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter,
                java.util.Set<CommandStatusField> fields
        ) {
            fallbackSelectFilters.add(filter);
            return filterByTime(filter).stream();
        }

        @Override
        public boolean isEmpty() {
            throw new AssertionError("PostGIS-like store must never have isEmpty() called");
        }

        @Override
        public long getNumRecords() {
            throw new AssertionError("PostGIS-like store must never have getNumRecords() called");
        }

        private List<Map.Entry<BigId, ICommandStatus>> filterByTime(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter
        ) {
            var reportTime = filter != null ? filter.getReportTime() : null;
            List<Map.Entry<BigId, ICommandStatus>> out = new ArrayList<>();
            for (Map.Entry<BigId, ICommandStatus> entry : statuses.entrySet()) {
                Instant rt = entry.getValue().getReportTime();
                if (reportTime != null && rt != null) {
                    if (reportTime.getMin() != null && rt.isBefore(reportTime.getMin())) {
                        continue;
                    }
                    if (reportTime.getMax() != null && rt.isAfter(reportTime.getMax())) {
                        continue;
                    }
                }
                out.add(entry);
            }
            return out;
        }

        private static boolean hasNonEmptyVehicleId(ICommandStatus status) {
            if (status == null || status.getResult() == null || status.getResult().getInlineRecords() == null) {
                return false;
            }
            for (DataBlock block : status.getResult().getInlineRecords()) {
                if (block != null && block.getAtomCount() > 0) {
                    String last = block.getStringValue(block.getAtomCount() - 1);
                    if (last != null && !last.trim().isEmpty()) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    @Test
    public void isNotEmptyAdjudicationPushdownDispatchesDirectlyAndViaFederatedDbEnforcesCapAndFallsBackCleanly() throws Exception {
        var sml = new SMLHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        LaneSystem dummyLane = new LaneSystem();
        dummyLane.setParentHub(hub);
        AdjudicationControl adjControl = new AdjudicationControl(dummyLane) {};
        Method createResultMethod = AdjudicationControl.class.getDeclaredMethod(
                "createResultData", Adjudication.class, String.class);
        createResultMethod.setAccessible(true);

        String laneUid = "urn:osh:system:lane:nonempty-pushdown-lane";
        BigId laneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name("NonEmpty Pushdown Lane").build())).getInternalID();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId cmdStream = db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(adjControl.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(adjControl.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Instant twoYearsAgo = now.minus(java.time.Duration.ofDays(730));

        NonEmptyJsonFieldPushdownStatusStore pushdownStore = new NonEmptyJsonFieldPushdownStatusStore();
        List<String> expectedNewest25 = new ArrayList<>();
        // 120 pre-hot non-empty-vehicleId adjudications (> cappedLimit * 4 = 100) + 20 blank-vehicleId Code 9999 rows
        for (int i = 0; i < 120; i++) {
            Instant passStart = twoYearsAgo.plusSeconds(i * 600L);
            Instant passEnd = passStart.plusSeconds(5);
            BigId occBigId = db.getObservationStore().add(new ObsData.Builder()
                    .withDataStream(occDs)
                    .withPhenomenonTime(passStart)
                    .withResultTime(passEnd)
                    .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                            .samplingTime(passEnd.getEpochSecond())
                            .occupancyCount(3000 + i)
                            .startTime(passStart.getEpochSecond())
                            .endTime(passEnd.getEpochSecond())
                            .gammaAlarm(true)
                            .maxGammaCount(2100)
                            .build()))
                    .build());
            String occObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(occBigId);
            if (i >= 95) {
                expectedNewest25.add(occObsId);
            }
            Adjudication adj = new Adjudication.Builder()
                    .feedback("Historical commercial pass #" + i)
                    .adjudicationCode(4)
                    .isotopes(List.of())
                    .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                    .filePaths(List.of())
                    .occupancyObsId(occObsId)
                    .vehicleId(String.format("TRKU%07d", i + 1))
                    .build();
            DataBlock resBlock = (DataBlock) createResultMethod.invoke(adjControl, adj, "gate-op");
            BigId cmdKey = BigId.fromLong(43, 50_000L + i);
            pushdownStore.statuses.put(
                    BigId.fromLong(43, 60_000L + i),
                    new CommandStatus.Builder()
                            .withCommand(cmdKey)
                            .withReportTime(passEnd.plusSeconds(15))
                            .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                            .withResult(CommandResult.withData(resBlock))
                            .build());
        }
        for (int i = 0; i < 20; i++) {
            Instant rt = twoYearsAgo.plusSeconds(120 * 600L + i * 30L);
            Adjudication blankAdj = new Adjudication.Builder()
                    .feedback("Auto EML non-threat")
                    .adjudicationCode(Adjudication.EML_NON_THREAT_CODE)
                    .isotopes(List.of())
                    .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                    .filePaths(List.of())
                    .occupancyObsId("blank-occ-" + i)
                    .vehicleId("")
                    .build();
            DataBlock resBlock = (DataBlock) createResultMethod.invoke(adjControl, blankAdj, "eml");
            pushdownStore.statuses.put(
                    BigId.fromLong(43, 70_000L + i),
                    new CommandStatus.Builder()
                            .withCommand(BigId.fromLong(43, 75_000L + i))
                            .withReportTime(rt)
                            .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                            .withResult(CommandResult.withData(resBlock))
                            .build());
        }

        IObsSystemDatabase directPushdownDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> {
                    if ("getCommandStatusStore".equals(method.getName())) {
                        return pushdownStore;
                    }
                    return method.invoke(db, args);
                });

        var isNotEmptySpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "", "", VehicleIncidentAggregator.MatchMode.IS_NOT_EMPTY, "", false, List.of());
        int limit = 25;
        var directResult = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, directPushdownDb, "primary-gate-node", "Primary Gate",
                isNotEmptySpec, Instant.EPOCH, now.plusSeconds(60), limit);

        assertEquals("Direct IS_NOT_EMPTY pre-hot scan must dispatch selectEntriesWithNonEmptyJsonField once",
                1, pushdownStore.pushdownCalls.size());
        var call = pushdownStore.pushdownCalls.get(0);
        assertEquals("vehicleId", call.jsonFieldName());
        assertTrue("Pushdown must request orderedNewestFirst=true", call.orderedNewestFirst());
        assertEquals("Pushdown maxRows must equal cappedLimit * 4 + 1 (101) for limit=25",
                limit * 4 + 1, call.maxRows());
        assertTrue("Pushdown stream must be closed via try-with-resources",
                pushdownStore.streamClosedFlags.get(0).get());
        assertEquals(limit, directResult.passes().size());
        assertTrue("Hitting adjMaxRows cap must guarantee truncated (totalMatched > limit)",
                directResult.passes().size() + directResult.preTruncatedCount() > limit);
        List<String> returnedIds = directResult.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue("Returned 25 passes must be the 25 newest pre-hot passes",
                returnedIds.containsAll(expectedNewest25));

        // 1b. Verify adjHitCap still guarantees truncated=true when >adjMaxRows rows collapse onto <= cappedLimit occupancies
        NonEmptyJsonFieldPushdownStatusStore collapsedStore = new NonEmptyJsonFieldPushdownStatusStore();
        for (int i = 0; i < 110; i++) {
            String obsId = expectedNewest25.get(i % 10);
            Adjudication adj = new Adjudication.Builder()
                    .feedback("Repeated adjudication #" + i)
                    .adjudicationCode(4)
                    .isotopes(List.of())
                    .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                    .filePaths(List.of())
                    .occupancyObsId(obsId)
                    .vehicleId("COLL00000" + (i % 10))
                    .build();
            DataBlock resBlock = (DataBlock) createResultMethod.invoke(adjControl, adj, "gate-op");
            collapsedStore.statuses.put(
                    BigId.fromLong(43, 80_000L + i),
                    new CommandStatus.Builder()
                            .withCommand(BigId.fromLong(43, 85_000L + i))
                            .withReportTime(twoYearsAgo.plusSeconds(i * 30L))
                            .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                            .withResult(CommandResult.withData(resBlock))
                            .build());
        }
        IObsSystemDatabase collapsedDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> "getCommandStatusStore".equals(method.getName())
                        ? collapsedStore
                        : method.invoke(db, args));
        var collapsedResult = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, collapsedDb, "primary-gate-node", "Primary Gate",
                isNotEmptySpec, Instant.EPOCH, now.plusSeconds(60), limit);
        assertEquals(10, collapsedResult.passes().size());
        assertTrue("Hitting adjMaxRows cap with <= limit distinct occupancies must still guarantee totalMatched > limit",
                collapsedResult.passes().size() + collapsedResult.preTruncatedCount() > limit);

        // 2. Verify FederatedDatabase unwrapping with 2 pushdown stores + empty/in-memory stores (no COUNT(*))
        NonEmptyJsonFieldPushdownStatusStore fedStoreOld = new NonEmptyJsonFieldPushdownStatusStore();
        NonEmptyJsonFieldPushdownStatusStore fedStoreNew = new NonEmptyJsonFieldPushdownStatusStore();
        Instant yr5 = now.minus(java.time.Duration.ofDays(1825));
        Instant yr2 = now.minus(java.time.Duration.ofDays(730));
        for (int i = 0; i < 6; i++) {
            Adjudication oldAdj = new Adjudication.Builder()
                    .feedback("Yr5 adj " + i).adjudicationCode(4).isotopes(List.of())
                    .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                    .filePaths(List.of()).occupancyObsId("old-occ-" + i).vehicleId("OLDU000000" + i).build();
            DataBlock oldBlock = (DataBlock) createResultMethod.invoke(adjControl, oldAdj, "op");
            fedStoreOld.statuses.put(BigId.fromLong(3, 100L + i), new CommandStatus.Builder()
                    .withCommand(BigId.fromLong(3, 200L + i)).withReportTime(yr5.plusSeconds(i * 60L))
                    .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                    .withResult(CommandResult.withData(oldBlock)).build());

            Adjudication newAdj = new Adjudication.Builder()
                    .feedback("Yr2 adj " + i).adjudicationCode(4).isotopes(List.of())
                    .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                    .filePaths(List.of()).occupancyObsId("new-occ-" + i).vehicleId("NEWU000000" + i).build();
            DataBlock newBlock = (DataBlock) createResultMethod.invoke(adjControl, newAdj, "op");
            fedStoreNew.statuses.put(BigId.fromLong(4, 100L + i), new CommandStatus.Builder()
                    .withCommand(BigId.fromLong(4, 200L + i)).withReportTime(yr2.plusSeconds(i * 60L))
                    .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                    .withResult(CommandResult.withData(newBlock)).build());
        }

        org.sensorhub.impl.datastore.mem.InMemorySystemStateDatabase emptyInMemDb =
                new org.sensorhub.impl.datastore.mem.InMemorySystemStateDatabase(0);
        IObsSystemDatabase emptyApiDb = stubCommandStatusOnlyDb(1,
                new org.sensorhub.api.datastore.command.EmptyCommandStatusStore());
        IObsSystemDatabase fedDbOld = stubCommandStatusOnlyDb(3, fedStoreOld);
        IObsSystemDatabase fedDbNew = stubCommandStatusOnlyDb(4, fedStoreNew);
        List<IObsSystemDatabase> registered = List.of(emptyInMemDb, emptyApiDb, fedDbOld, fedDbNew);
        org.sensorhub.api.database.IDatabaseRegistry regWithoutFed = mockCommandDbRegistry(registered, null);
        org.sensorhub.impl.database.registry.FederatedDatabase fedDb =
                new org.sensorhub.impl.database.registry.FederatedDatabase(regWithoutFed);
        org.sensorhub.api.database.IDatabaseRegistry regWithFed = mockCommandDbRegistry(registered, fedDb);

        var fedFilter = new org.sensorhub.api.datastore.command.CommandStatusFilter.Builder()
                .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                .withCommands(new org.sensorhub.api.datastore.command.CommandFilter.Builder()
                        .withCommandStreams(BigId.fromLong(3, 10L), BigId.fromLong(4, 10L))
                        .build())
                .build();
        List<ICommandStatus> mergedRows;
        var fedSelection = VehicleIncidentAggregator.selectCommandStatusesForSpec(
                fedDb, regWithFed, fedFilter, isNotEmptySpec, 8);
        assertTrue("Federated pushdown must report boundedNonEmptyPushdown=true when maxRows > 0",
                fedSelection.boundedNonEmptyPushdown());
        try (var s = fedSelection.stream()) {
            mergedRows = s.toList();
        }
        assertEquals("Federated merge must respect maxRows=8 across both stores", 8, mergedRows.size());
        assertEquals(1, fedStoreOld.pushdownCalls.size());
        assertEquals(1, fedStoreNew.pushdownCalls.size());
        assertEquals(8, fedStoreOld.pushdownCalls.get(0).maxRows());
        assertEquals(8, fedStoreNew.pushdownCalls.get(0).maxRows());
        assertTrue(fedStoreOld.streamClosedFlags.get(0).get());
        assertTrue(fedStoreNew.streamClosedFlags.get(0).get());
        // First 6 merged rows must be the 6 newer Year-2 rows (sorted newest-first), followed by the 2 newest Year-5 rows
        for (int i = 0; i < 6; i++) {
            assertTrue("Row " + i + " must come from newer Year-2 store",
                    !mergedRows.get(i).getReportTime().isBefore(yr2));
        }
        assertTrue("Row 6 must be newest row from older Year-5 store",
                mergedRows.get(6).getReportTime().equals(yr5.plusSeconds(5 * 60L)));
        assertTrue("Row 7 must be second-newest row from older Year-5 store",
                mergedRows.get(7).getReportTime().equals(yr5.plusSeconds(4 * 60L)));

        // 3. Graceful fallback when store lacks selectEntriesWithNonEmptyJsonField (real H2 db) or pushdown throws
        Adjudication plainAdj = new Adjudication.Builder()
                .feedback("Plain fallback pass").adjudicationCode(4).isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of()).occupancyObsId(expectedNewest25.get(0)).vehicleId("PLNU1234567").build();
        recordCompletedAdjudication(cmdStream, adjControl, createResultMethod, plainAdj, "gate-op", twoYearsAgo.plusSeconds(99));
        var plainFallbackRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, db, "primary-gate-node", "Primary Gate",
                isNotEmptySpec, Instant.EPOCH, now.plusSeconds(60), 25);
        assertEquals("Store lacking selectEntriesWithNonEmptyJsonField must fall back cleanly to select(filter)",
                1, plainFallbackRes.passes().size());
        assertEquals("PLNU1234567", plainFallbackRes.passes().get(0).normalizedVehicleId());

        pushdownStore.throwOnPushdown = true;
        pushdownStore.fallbackSelectFilters.clear();
        var throwingFallbackSel = VehicleIncidentAggregator.selectCommandStatusesForSpec(
                directPushdownDb, null,
                new org.sensorhub.api.datastore.command.CommandStatusFilter.Builder()
                        .withStatus(ICommandStatus.CommandStatusCode.COMPLETED).build(),
                isNotEmptySpec, 101);
        assertFalse("Throwing pushdown must fall back with boundedNonEmptyPushdown=false",
                throwingFallbackSel.boundedNonEmptyPushdown());
        try (var s = throwingFallbackSel.stream()) {
            assertEquals(140, s.count());
        }
        assertEquals(1, pushdownStore.fallbackSelectFilters.size());
    }

    @Test
    public void isNotEmptyWithHotCacheSatisfyingLimitSkipsColdOcrSelectAndCountsPreHotViaMetadata() throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        DataComponent ocrStruct = rad.createVehicleOcrRecord();

        String laneUid = "urn:osh:system:lane:bounded-hot-ocr-lane";
        BigId laneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name("Bounded Hot OCR Lane").build())).getInternalID();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId ocrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

        // 50 pre-hot passes strictly before the 30-day hot cache window (45..94 days ago)
        for (int i = 0; i < 50; i++) {
            Instant preTime = now.minus(java.time.Duration.ofDays(45L + i));
            addSimpleOccupancyAndOcr(
                    occDs, ocrDs, ocrStruct, 4000 + i, preTime, String.format("PREU%07d", i + 1));
        }
        // 2 recent hot-window passes (2 days ago and 1 day ago)
        String hotOlderObsId = addSimpleOccupancyAndOcr(
                occDs, ocrDs, ocrStruct, 5001, now.minus(java.time.Duration.ofDays(2)), "HOTU0000001");
        String hotNewestObsId = addSimpleOccupancyAndOcr(
                occDs, ocrDs, ocrStruct, 5002, now.minus(java.time.Duration.ofDays(1)), "HOTU0000002");

        List<org.sensorhub.api.datastore.obs.ObsFilter> coldSelectFilters = new ArrayList<>();
        List<org.sensorhub.api.datastore.obs.ObsFilter> countMatchingFilters = new ArrayList<>();
        org.sensorhub.api.datastore.obs.IObsStore realObsStore = db.getObservationStore();
        org.sensorhub.api.datastore.obs.IObsStore instrumentedObsStore =
                (org.sensorhub.api.datastore.obs.IObsStore) java.lang.reflect.Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.obs.IObsStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.obs.IObsStore.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("select".equals(name)
                                    && args != null && args.length == 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f
                                    && f.getInternalIDs() == null) {
                                coldSelectFilters.add(f);
                            } else if ("countMatchingEntries".equals(name)
                                    && args != null && args.length == 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f) {
                                countMatchingFilters.add(f);
                            }
                            return method.invoke(realObsStore, args);
                        });
        IObsSystemDatabase instrumentedDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> {
                    if ("getObservationStore".equals(method.getName())) {
                        return instrumentedObsStore;
                    }
                    return method.invoke(db, args);
                });

        var isNotEmptySpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "", "", VehicleIncidentAggregator.MatchMode.IS_NOT_EMPTY, "", false, List.of());
        var localSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                isNotEmptySpec, Instant.EPOCH, now.plusSeconds(60), 2);

        String cacheKey = String.valueOf(System.identityHashCode(instrumentedDb));
        VehicleIncidentAggregator.OcrSearchCacheSlot ocrSlot = VehicleIncidentAggregator.OCR_CACHE_BY_KEY.get(cacheKey);
        assertNotNull(ocrSlot);

        assertEquals("Zero cold obsStore.select() calls may run when hot cache already satisfies limit=2",
                0, coldSelectFilters.size());
        assertEquals("Exactly one countMatchingEntries() call must count [EPOCH, slotHotStart)",
                1, countMatchingFilters.size());
        assertEquals(Instant.EPOCH, countMatchingFilters.get(0).getResultTime().getMin());
        assertEquals(ocrSlot.hotWindowStart.minusMillis(1L), countMatchingFilters.get(0).getResultTime().getMax());
        assertEquals(2, localSel.passes().size());
        assertEquals(50, localSel.preTruncatedCount());
        assertEquals(52, localSel.passes().size() + localSel.preTruncatedCount());
        List<String> localIds = localSel.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue(localIds.containsAll(List.of(hotOlderObsId, hotNewestObsId)));

        // Also verify end-to-end HTTP /adjudication/vehicle-search?matchMode=isNotEmpty&limit=2
        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<String> httpResp = client.send(HttpRequest.newBuilder()
                .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search?matchMode=isNotEmpty&limit=2"))
                .header("Authorization", basicAuth())
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, httpResp.statusCode());
        JsonObject json = JsonParser.parseString(httpResp.body()).getAsJsonObject();
        assertEquals(52, json.get("totalMatched").getAsInt());
        assertTrue(json.get("truncated").getAsBoolean());
        JsonArray passes = json.getAsJsonArray("passes");
        assertEquals(2, passes.size());
        assertEquals(hotOlderObsId, passes.get(0).getAsJsonObject().get("occupancyObsId").getAsString());
        assertEquals(hotNewestObsId, passes.get(1).getAsJsonObject().get("occupancyObsId").getAsString());

        // Also verify countMatchingEntries failure falls back to a bounded limit=1 probe (never unbounded select) and still flags truncated
        List<org.sensorhub.api.datastore.obs.ObsFilter> throwingCountSelectFilters = new ArrayList<>();
        org.sensorhub.api.datastore.obs.IObsStore throwingCountObsStore =
                (org.sensorhub.api.datastore.obs.IObsStore) java.lang.reflect.Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.obs.IObsStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.obs.IObsStore.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("countMatchingEntries".equals(name)) {
                                throw new IllegalStateException("Simulated metadata count failure");
                            }
                            if ("select".equals(name)
                                    && args != null && args.length == 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f
                                    && f.getInternalIDs() == null) {
                                throwingCountSelectFilters.add(f);
                            }
                            return method.invoke(realObsStore, args);
                        });
        IObsSystemDatabase throwingCountDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> "getObservationStore".equals(method.getName())
                        ? throwingCountObsStore
                        : method.invoke(db, args));
        var fallbackProbeSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, throwingCountDb, "primary-gate-node", "Primary Gate",
                isNotEmptySpec, Instant.EPOCH, now.plusSeconds(60), 2);
        assertEquals(2, fallbackProbeSel.passes().size());
        assertTrue("Count failure fallback probe must guarantee totalMatched > limit (truncated=true)",
                fallbackProbeSel.passes().size() + fallbackProbeSel.preTruncatedCount() > 2);
        assertEquals("Count failure fallback must run exactly one limit=1 probe", 1, throwingCountSelectFilters.size());
        assertEquals(1L, throwingCountSelectFilters.get(0).getLimit());
    }

    @Test
    public void isNotEmptyWithInsufficientHotMatchesWalksBackwardChunksStopsEarlyAndCountsOlderRange() throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        DataComponent ocrStruct = rad.createVehicleOcrRecord();

        String laneUid = "urn:osh:system:lane:chunked-cold-ocr-lane";
        BigId laneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name("Chunked Cold OCR Lane").build())).getInternalID();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId ocrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

        // 2 passes in hot cache (< 30d)
        String hot1 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 6001, now.minus(java.time.Duration.ofDays(1)), "HOTC0000001");
        String hot2 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 6002, now.minus(java.time.Duration.ofDays(2)), "HOTC0000002");

        // 4 passes in recent pre-hot chunks (Chunk 1: 30d [30..60d ago], Chunk 2: 90d [60..150d ago])
        String mid1 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 6003, now.minus(java.time.Duration.ofDays(40)), "MIDC0000001");
        String mid2 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 6004, now.minus(java.time.Duration.ofDays(48)), "MIDC0000002");
        String mid3 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 6005, now.minus(java.time.Duration.ofDays(80)), "MIDC0000003");
        addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 6006, now.minus(java.time.Duration.ofDays(105)), "MIDC0000004");

        // 6 older Year-1 passes (400..650 days ago) — must NEVER be scanned via obsStore.select()
        for (int i = 0; i < 6; i++) {
            addSimpleOccupancyAndOcr(
                    occDs, ocrDs, ocrStruct, 6100 + i,
                    now.minus(java.time.Duration.ofDays(400L + i * 50L)),
                    String.format("OLDC%07d", i + 1));
        }

        List<org.sensorhub.api.datastore.obs.ObsFilter> coldSelectFilters = new ArrayList<>();
        List<org.sensorhub.api.datastore.obs.ObsFilter> countMatchingFilters = new ArrayList<>();
        org.sensorhub.api.datastore.obs.IObsStore realObsStore = db.getObservationStore();
        org.sensorhub.api.datastore.obs.IObsStore instrumentedObsStore =
                (org.sensorhub.api.datastore.obs.IObsStore) java.lang.reflect.Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.obs.IObsStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.obs.IObsStore.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("select".equals(name)
                                    && args != null && args.length == 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f
                                    && f.getInternalIDs() == null) {
                                coldSelectFilters.add(f);
                            } else if ("countMatchingEntries".equals(name)
                                    && args != null && args.length == 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f) {
                                countMatchingFilters.add(f);
                            }
                            return method.invoke(realObsStore, args);
                        });
        IObsSystemDatabase instrumentedDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> {
                    if ("getObservationStore".equals(method.getName())) {
                        return instrumentedObsStore;
                    }
                    return method.invoke(db, args);
                });

        var isNotEmptySpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "", "", VehicleIncidentAggregator.MatchMode.IS_NOT_EMPTY, "", false, List.of());
        var localSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                isNotEmptySpec, Instant.EPOCH, now.plusSeconds(60), 5);

        assertEquals("Backward scan must stop after Chunk 1 (30d) and Chunk 2 (90d) once >= 5 matches are found",
                2, coldSelectFilters.size());
        Instant yearOneCutoff = now.minus(java.time.Duration.ofDays(200));
        for (var f : coldSelectFilters) {
            assertTrue("Year-1 cold chunks must never be scanned once limit=5 is reached: min="
                    + f.getResultTime().getMin(),
                    f.getResultTime().getMin().isAfter(yearOneCutoff));
        }
        assertEquals("Remaining older Year-1 interval must be counted via a single countMatchingEntries() call",
                1, countMatchingFilters.size());
        assertEquals(Instant.EPOCH, countMatchingFilters.get(0).getResultTime().getMin());
        assertTrue(countMatchingFilters.get(0).getResultTime().getMax()
                .isBefore(coldSelectFilters.get(1).getResultTime().getMin()));

        assertEquals(5, localSel.passes().size());
        assertEquals("1 dropped from 6 scanned + 6 counted in Year-1 = 7 preTruncatedCount",
                7, localSel.preTruncatedCount());
        assertEquals(12, localSel.passes().size() + localSel.preTruncatedCount());
        List<String> returnedIds = localSel.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue("Returned 5 passes must be the 5 newest (hot1, hot2, mid1, mid2, mid3)",
                returnedIds.containsAll(List.of(hot1, hot2, mid1, mid2, mid3)));

        // Also verify HTTP endpoint reports totalMatched=12, truncated=true, passes.size()=5
        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<String> httpResp = client.send(HttpRequest.newBuilder()
                .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search?matchMode=isNotEmpty&limit=5"))
                .header("Authorization", basicAuth())
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, httpResp.statusCode());
        JsonObject json = JsonParser.parseString(httpResp.body()).getAsJsonObject();
        assertEquals(12, json.get("totalMatched").getAsInt());
        assertTrue(json.get("truncated").getAsBoolean());
        assertEquals(5, json.getAsJsonArray("passes").size());

        // Also verify cache-unavailable fallback path (selectEntries throws on warmup) still runs bounded backward scan!
        List<org.sensorhub.api.datastore.obs.ObsFilter> fallbackSelectFilters = new ArrayList<>();
        List<org.sensorhub.api.datastore.obs.ObsFilter> fallbackCountFilters = new ArrayList<>();
        org.sensorhub.api.datastore.obs.IObsStore failingWarmupObsStore =
                (org.sensorhub.api.datastore.obs.IObsStore) java.lang.reflect.Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.obs.IObsStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.obs.IObsStore.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("selectEntries".equals(name)
                                    && args != null && args.length >= 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f
                                    && f.getInternalIDs() == null) {
                                throw new IllegalStateException("Simulated OCR hot-cache warmup failure");
                            }
                            if ("select".equals(name)
                                    && args != null && args.length == 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f
                                    && f.getInternalIDs() == null) {
                                fallbackSelectFilters.add(f);
                            } else if ("countMatchingEntries".equals(name)
                                    && args != null && args.length == 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f) {
                                fallbackCountFilters.add(f);
                            }
                            return method.invoke(realObsStore, args);
                        });
        IObsSystemDatabase failingWarmupDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> {
                    if ("getObservationStore".equals(method.getName())) {
                        return failingWarmupObsStore;
                    }
                    return method.invoke(db, args);
                });
        var fallbackSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, failingWarmupDb, "primary-gate-node", "Primary Gate",
                isNotEmptySpec, Instant.EPOCH, now.plusSeconds(60), 5);
        assertEquals(5, fallbackSel.passes().size());
        assertEquals(12, fallbackSel.passes().size() + fallbackSel.preTruncatedCount());
        assertEquals(1, fallbackCountFilters.size());
        for (var f : fallbackSelectFilters) {
            assertTrue("Cache-unavailable fallback must also skip Year-1 chunks once limit=5 is met",
                    f.getResultTime().getMin().isAfter(yearOneCutoff));
        }
    }

    @Test
    public void startsWithAndContainsWithHotCacheExceedingLimitSkipColdOcrSelectCompletely() throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        DataComponent ocrStruct = rad.createVehicleOcrRecord();

        String laneUid = "urn:osh:system:lane:bounded-filtered-hot-lane";
        BigId laneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name("Bounded Filtered Hot Lane").build())).getInternalID();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId ocrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

        // 20 pre-hot OOLU passes strictly before the 30-day hot cache window (45..64 days ago)
        for (int i = 0; i < 20; i++) {
            addSimpleOccupancyAndOcr(
                    occDs, ocrDs, ocrStruct, 7000 + i,
                    now.minus(java.time.Duration.ofDays(45L + i)),
                    String.format("OOLU%07d", 100 + i));
        }
        // 4 recent hot-window OOLU passes (4, 3, 2, 1 days ago) — strictly > limit=2
        addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 7101, now.minus(java.time.Duration.ofDays(4)), "OOLU0000001");
        addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 7102, now.minus(java.time.Duration.ofDays(3)), "OOLU0000002");
        String hotOlderNewest = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 7103, now.minus(java.time.Duration.ofDays(2)), "OOLU0000003");
        String hotNewest = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 7104, now.minus(java.time.Duration.ofDays(1)), "OOLU0000004");

        // Also seed 3 hot + 5 pre-hot exact-match passes (offset timestamps so H2 series keys stay distinct)
        for (int i = 0; i < 5; i++) {
            addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 7200 + i,
                    now.minus(java.time.Duration.ofDays(50L + i)).plusSeconds(300), "EQQU7777777");
        }
        addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 7210, now.minus(java.time.Duration.ofDays(5)).plusSeconds(300), "EQQU7777777");
        String eqHot2 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 7211, now.minus(java.time.Duration.ofDays(2)).plusSeconds(300), "EQQU7777777");
        String eqHot1 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 7212, now.minus(java.time.Duration.ofDays(1)).plusSeconds(300), "EQQU7777777");

        List<org.sensorhub.api.datastore.obs.ObsFilter> coldSelectFilters = new ArrayList<>();
        org.sensorhub.api.datastore.obs.IObsStore realObsStore = db.getObservationStore();
        org.sensorhub.api.datastore.obs.IObsStore instrumentedObsStore =
                (org.sensorhub.api.datastore.obs.IObsStore) java.lang.reflect.Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.obs.IObsStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.obs.IObsStore.class},
                        (proxy, method, args) -> {
                            if ("select".equals(method.getName())
                                    && args != null && args.length == 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f
                                    && f.getInternalIDs() == null) {
                                coldSelectFilters.add(f);
                            }
                            return method.invoke(realObsStore, args);
                        });
        IObsSystemDatabase instrumentedDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> "getObservationStore".equals(method.getName())
                        ? instrumentedObsStore
                        : method.invoke(db, args));

        // 1. STARTS_WITH with 4 hot matches > limit=2 -> ZERO pre-hot obsStore.select() calls
        var startsWithSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "OOLU", "OOLU", VehicleIncidentAggregator.MatchMode.STARTS_WITH, "", false, List.of());
        var swSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                startsWithSpec, Instant.EPOCH, now.plusSeconds(60), 2);
        assertEquals("STARTS_WITH must run 0 cold obsStore.select() calls when hot cache holds > limit matches",
                0, coldSelectFilters.size());
        assertEquals(2, swSel.passes().size());
        assertTrue("preTruncatedCount must be > 0 so truncated=true", swSel.preTruncatedCount() > 0);
        List<String> swIds = swSel.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue("Returned 2 passes must be the 2 newest hot OOLU passes",
                swIds.containsAll(List.of(hotOlderNewest, hotNewest)));

        // 2. CONTAINS with 4 hot matches > limit=2 -> ZERO pre-hot obsStore.select() calls
        var containsSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "000000", "000000", VehicleIncidentAggregator.MatchMode.CONTAINS, "", false, List.of());
        var containsSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                containsSpec, Instant.EPOCH, now.plusSeconds(60), 2);
        assertEquals("CONTAINS must run 0 cold obsStore.select() calls when hot cache holds > limit matches",
                0, coldSelectFilters.size());
        assertEquals(2, containsSel.passes().size());
        assertTrue("preTruncatedCount must be > 0 so truncated=true", containsSel.preTruncatedCount() > 0);
        List<String> containsIds = containsSel.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue("Returned 2 passes must be the 2 newest hot matches",
                containsIds.containsAll(List.of(hotOlderNewest, hotNewest)));

        // 3. EQUALS with 3 hot matches > limit=2 -> ZERO pre-hot obsStore.select() calls
        var equalsSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "EQQU7777777", "EQQU7777777", VehicleIncidentAggregator.MatchMode.EQUALS, "", false, List.of());
        var eqSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                equalsSpec, Instant.EPOCH, now.plusSeconds(60), 2);
        assertEquals("EQUALS must run 0 cold obsStore.select() calls when hot cache holds > limit matches",
                0, coldSelectFilters.size());
        assertEquals(2, eqSel.passes().size());
        assertTrue("preTruncatedCount must be > 0 so truncated=true", eqSel.preTruncatedCount() > 0);
        List<String> eqIds = eqSel.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue(eqIds.containsAll(List.of(eqHot2, eqHot1)));

        // 4. Verify end-to-end HTTP responses report truncated=true and newest 2 passes in chronological order
        HttpClient client = HttpClient.newHttpClient();
        for (String query : List.of("vehicleId=OOLU&matchMode=startsWith&limit=2", "vehicleId=000000&matchMode=contains&limit=2")) {
            HttpResponse<String> httpResp = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search?" + query))
                    .header("Authorization", basicAuth())
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, httpResp.statusCode());
            JsonObject json = JsonParser.parseString(httpResp.body()).getAsJsonObject();
            assertTrue("Expected truncated=true for " + query, json.get("truncated").getAsBoolean());
            JsonArray passes = json.getAsJsonArray("passes");
            assertEquals(2, passes.size());
            assertEquals(hotOlderNewest, passes.get(0).getAsJsonObject().get("occupancyObsId").getAsString());
            assertEquals(hotNewest, passes.get(1).getAsJsonObject().get("occupancyObsId").getAsString());
        }
    }

    @Test
    public void startsWithWithHotCacheExactlyMatchingLimitRunsLimitOneProbeForTruncation() throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        DataComponent ocrStruct = rad.createVehicleOcrRecord();

        String laneUid = "urn:osh:system:lane:exact-limit-probe-lane";
        BigId laneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name("Exact Limit Probe Lane").build())).getInternalID();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId ocrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

        // Seed exactly 2 hot PRBU passes (== limit=2) and 5 pre-hot NON-matching MSCU passes
        String hot1 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 8001, now.minus(java.time.Duration.ofDays(2)), "PRBU0000001");
        String hot2 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 8002, now.minus(java.time.Duration.ofDays(1)), "PRBU0000002");
        for (int i = 0; i < 5; i++) {
            addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 8010 + i,
                    now.minus(java.time.Duration.ofDays(45L + i)), String.format("MSCU%07d", i + 1));
        }

        // 1. CQL-aware store (modeling OscarTieredObsStore / PostGIS): single limit=1 probe -> truncated=false
        List<org.sensorhub.api.datastore.obs.ObsFilter> cqlProbeFiltersNoMatch = new ArrayList<>();
        IObsSystemDatabase cqlAwareDbNoMatch = wrapDbWithCqlAwareOcrSelect(db, cqlProbeFiltersNoMatch);
        var startsWithPrbu = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "PRBU", "PRBU", VehicleIncidentAggregator.MatchMode.STARTS_WITH, "", false, List.of());

        var noOlderSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, cqlAwareDbNoMatch, "primary-gate-node", "Primary Gate",
                startsWithPrbu, Instant.EPOCH, now.plusSeconds(60), 2);
        assertEquals("Exactly one limit=1 CQL probe must run when hot matches == limit",
                1, cqlProbeFiltersNoMatch.size());
        assertEquals(1L, cqlProbeFiltersNoMatch.get(0).getLimit());
        assertNotNull("Probe filter must carry CQL pushdown", cqlProbeFiltersNoMatch.get(0).getCQLFilter());
        assertEquals(2, noOlderSel.passes().size());
        assertEquals("No older PRBU match exists -> preTruncatedCount must be 0 (truncated=false)",
                0, noOlderSel.preTruncatedCount());

        // Verify HTTP endpoint against real H2 (even though H2 ignores CQL and pre-hot MSCU rows exist!) -> truncated=false
        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<String> httpNoOlder = client.send(HttpRequest.newBuilder()
                .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search?vehicleId=PRBU&matchMode=startsWith&limit=2"))
                .header("Authorization", basicAuth())
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, httpNoOlder.statusCode());
        JsonObject jsonNoOlder = JsonParser.parseString(httpNoOlder.body()).getAsJsonObject();
        assertFalse("Must report truncated=false when no older matching PRBU pass exists",
                jsonNoOlder.get("truncated").getAsBoolean());
        assertEquals(2, jsonNoOlder.getAsJsonArray("passes").size());

        // 2. Now add 1 older matching PRBU pass (60 days ago) -> single limit=1 CQL probe sets truncated=true
        addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 8099, now.minus(java.time.Duration.ofDays(60)), "PRBU0000099");

        List<org.sensorhub.api.datastore.obs.ObsFilter> cqlProbeFiltersWithMatch = new ArrayList<>();
        IObsSystemDatabase cqlAwareDbWithMatch = wrapDbWithCqlAwareOcrSelect(db, cqlProbeFiltersWithMatch);
        var withOlderSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, cqlAwareDbWithMatch, "primary-gate-node", "Primary Gate",
                startsWithPrbu, Instant.EPOCH, now.plusSeconds(60), 2);
        assertEquals("Exactly one limit=1 CQL probe must run when hot matches == limit and older match exists",
                1, cqlProbeFiltersWithMatch.size());
        assertEquals(1L, cqlProbeFiltersWithMatch.get(0).getLimit());
        assertNotNull("Probe filter must carry CQL pushdown", cqlProbeFiltersWithMatch.get(0).getCQLFilter());
        assertEquals(2, withOlderSel.passes().size());
        assertTrue("Older PRBU match exists -> preTruncatedCount must be >= 1 (truncated=true)",
                withOlderSel.preTruncatedCount() >= 1);

        // Verify HTTP endpoint against real H2 now reports truncated=true and returns the 2 newest PRBU passes
        HttpResponse<String> httpWithOlder = client.send(HttpRequest.newBuilder()
                .uri(URI.create(bucketEndpoint + "/adjudication/vehicle-search?vehicleId=PRBU&matchMode=startsWith&limit=2"))
                .header("Authorization", basicAuth())
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, httpWithOlder.statusCode());
        JsonObject jsonWithOlder = JsonParser.parseString(httpWithOlder.body()).getAsJsonObject();
        assertTrue("Must report truncated=true once an older PRBU match exists",
                jsonWithOlder.get("truncated").getAsBoolean());
        JsonArray passes = jsonWithOlder.getAsJsonArray("passes");
        assertEquals(2, passes.size());
        assertEquals(hot1, passes.get(0).getAsJsonObject().get("occupancyObsId").getAsString());
        assertEquals(hot2, passes.get(1).getAsJsonObject().get("occupancyObsId").getAsString());
    }

    @Test
    public void startsWithWithInsufficientHotMatchesWalksBackwardChunksWithCqlAndStopsEarly() throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        DataComponent ocrStruct = rad.createVehicleOcrRecord();

        String laneUid = "urn:osh:system:lane:chunked-filtered-ocr-lane";
        BigId laneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name("Chunked Filtered OCR Lane").build())).getInternalID();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId ocrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

        // 2 hot CHKU passes (< 30d)
        String hot1 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9001, now.minus(java.time.Duration.ofDays(1)), "CHKU0000001");
        String hot2 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9002, now.minus(java.time.Duration.ofDays(2)), "CHKU0000002");

        // 4 mid CHKU passes across Chunk 0 (30..60d) and Chunk 1 (60..150d) + non-matching noise
        String mid1 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9003, now.minus(java.time.Duration.ofDays(40)), "CHKU0000003");
        String mid2 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9004, now.minus(java.time.Duration.ofDays(48)), "CHKU0000004");
        String mid3 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9005, now.minus(java.time.Duration.ofDays(80)), "CHKU0000005");
        addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9006, now.minus(java.time.Duration.ofDays(105)), "CHKU0000006");
        addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9007, now.minus(java.time.Duration.ofDays(42)), "ZZZZ9999999");

        // 6 older multi-year CHKU passes (400..1150 days ago) — must NEVER be scanned once limit=5 is met
        for (int i = 0; i < 6; i++) {
            addSimpleOccupancyAndOcr(
                    occDs, ocrDs, ocrStruct, 9100 + i,
                    now.minus(java.time.Duration.ofDays(400L + i * 150L)),
                    String.format("CHKU%07d", 100 + i));
        }

        List<org.sensorhub.api.datastore.obs.ObsFilter> coldSelectFilters = new ArrayList<>();
        IObsSystemDatabase instrumentedDb = wrapDbWithCqlAwareOcrSelect(db, coldSelectFilters);

        var startsWithSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "CHKU", "CHKU", VehicleIncidentAggregator.MatchMode.STARTS_WITH, "", false, List.of());

        // 1. limit=5: 2 hot + 2 in Chunk 0 + 2 in Chunk 1 = 6 > 5 -> stops after 2 chunks without scanning older years
        var localSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                startsWithSpec, Instant.EPOCH, now.plusSeconds(60), 5);
        assertEquals("Backward scan must stop after Chunk 0 (30d) and Chunk 1 (90d) once > 5 matches are found",
                2, coldSelectFilters.size());
        Instant yearOneCutoff = now.minus(java.time.Duration.ofDays(200));
        for (var f : coldSelectFilters) {
            assertNotNull("Every backward chunk filter must apply CQL pushdown", f.getCQLFilter());
            assertTrue("Older multi-year chunks must never be scanned once limit=5 is met: min="
                    + f.getResultTime().getMin(),
                    f.getResultTime().getMin().isAfter(yearOneCutoff));
        }
        assertEquals(5, localSel.passes().size());
        assertTrue("preTruncatedCount must be >= 1 so truncated=true", localSel.preTruncatedCount() >= 1);
        List<String> returnedIds = localSel.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue("Returned 5 passes must be the 5 newest (hot1, hot2, mid1, mid2, mid3)",
                returnedIds.containsAll(List.of(hot1, hot2, mid1, mid2, mid3)));

        // 2. Exact boundary tie after Chunk 0 (limit=4: 2 hot + 2 in Chunk 0 == 4) -> Chunk 0 + single limit=1 probe only
        coldSelectFilters.clear();
        var tieSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "primary-gate-node", "Primary Gate",
                startsWithSpec, Instant.EPOCH, now.plusSeconds(60), 4);
        assertEquals("Exact tie after Chunk 0 must run Chunk 0 scan + 1 limit=1 probe (2 calls total)",
                2, coldSelectFilters.size());
        assertTrue("First call is Chunk 0 scan", coldSelectFilters.get(0).getResultTime().getMin().isAfter(yearOneCutoff));
        assertNotNull(coldSelectFilters.get(0).getCQLFilter());
        assertEquals("Second call must be a limit=1 probe on remaining older range",
                1L, coldSelectFilters.get(1).getLimit());
        assertNotNull(coldSelectFilters.get(1).getCQLFilter());
        assertEquals(4, tieSel.passes().size());
        assertTrue("Probe finds older CHKU match -> preTruncatedCount >= 1 (truncated=true)",
                tieSel.preTruncatedCount() >= 1);

        // 3. Cache-unavailable fallback path (selectEntries throws on warmup) also bounds STARTS_WITH backward chunks
        List<org.sensorhub.api.datastore.obs.ObsFilter> fallbackSelectFilters = new ArrayList<>();
        org.sensorhub.api.datastore.obs.IObsStore realObsStore = db.getObservationStore();
        org.sensorhub.api.datastore.obs.IObsStore failingWarmupObsStore =
                (org.sensorhub.api.datastore.obs.IObsStore) java.lang.reflect.Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.obs.IObsStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.obs.IObsStore.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("selectEntries".equals(name)
                                    && args != null && args.length >= 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f
                                    && f.getInternalIDs() == null) {
                                throw new IllegalStateException("Simulated OCR hot-cache warmup failure");
                            }
                            if ("select".equals(name)
                                    && args != null && args.length == 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f
                                    && f.getInternalIDs() == null) {
                                fallbackSelectFilters.add(f);
                            }
                            return method.invoke(realObsStore, args);
                        });
        IObsSystemDatabase failingWarmupDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> "getObservationStore".equals(method.getName())
                        ? failingWarmupObsStore
                        : method.invoke(db, args));
        var fallbackSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, failingWarmupDb, "primary-gate-node", "Primary Gate",
                startsWithSpec, Instant.EPOCH, now.plusSeconds(60), 5);
        assertEquals(5, fallbackSel.passes().size());
        assertTrue(fallbackSel.preTruncatedCount() >= 1);
        assertFalse(fallbackSelectFilters.isEmpty());
        for (var f : fallbackSelectFilters) {
            assertNotNull("Cache-unavailable fallback chunks must carry CQL pushdown", f.getCQLFilter());
            assertTrue("Cache-unavailable fallback must also skip older multi-year chunks once limit=5 is met",
                    f.getResultTime().getMin().isAfter(yearOneCutoff));
        }
    }

    /**
     * Simulates {@code PostgisCommandStatusStore} exposing reflective
     * {@code selectEntriesMatchingResultText} pushdown with newest-first ordering and
     * {@code maxRows} enforcement, while failing loudly on {@code isEmpty()} / {@code getNumRecords()}.
     */
    public static final class ResultTextPushdownStatusStore
            extends org.sensorhub.api.datastore.command.EmptyCommandStatusStore {
        record ResultTextCall(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter,
                String normalizedAlnumToken,
                boolean orderedNewestFirst,
                int maxRows
        ) {}

        final Map<BigId, ICommandStatus> statuses = new java.util.LinkedHashMap<>();
        final List<ResultTextCall> pushdownCalls = new ArrayList<>();
        final List<org.sensorhub.api.datastore.command.CommandStatusFilter> selectEntryFilters = new ArrayList<>();
        final List<java.util.concurrent.atomic.AtomicBoolean> streamClosedFlags = new ArrayList<>();

        public java.util.stream.Stream<Map.Entry<BigId, ICommandStatus>> selectEntriesMatchingResultText(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter,
                String normalizedAlnumToken,
                boolean orderedNewestFirst,
                int maxRows
        ) {
            pushdownCalls.add(new ResultTextCall(filter, normalizedAlnumToken, orderedNewestFirst, maxRows));
            var closed = new java.util.concurrent.atomic.AtomicBoolean(false);
            streamClosedFlags.add(closed);
            var comparator = java.util.Comparator.<Map.Entry<BigId, ICommandStatus>, Instant>comparing(
                    e -> e.getValue().getReportTime() != null ? e.getValue().getReportTime() : Instant.EPOCH);
            if (orderedNewestFirst) {
                comparator = comparator.reversed();
            }
            java.util.stream.Stream<Map.Entry<BigId, ICommandStatus>> s = filterByTime(filter).stream()
                    .filter(e -> matchesSupersetResultText(e.getValue(), normalizedAlnumToken))
                    .sorted(comparator);
            if (maxRows > 0) {
                s = s.limit(maxRows);
            }
            return s.toList().stream().onClose(() -> closed.set(true));
        }

        @Override
        public java.util.stream.Stream<Map.Entry<BigId, ICommandStatus>> selectEntries(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter,
                java.util.Set<CommandStatusField> fields
        ) {
            selectEntryFilters.add(filter);
            return filterByTime(filter).stream();
        }

        @Override
        public boolean isEmpty() {
            throw new AssertionError("PostGIS-like store must never have isEmpty() called");
        }

        @Override
        public long getNumRecords() {
            throw new AssertionError("PostGIS-like store must never have getNumRecords() called");
        }

        private List<Map.Entry<BigId, ICommandStatus>> filterByTime(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter
        ) {
            var reportTime = filter != null ? filter.getReportTime() : null;
            List<Map.Entry<BigId, ICommandStatus>> out = new ArrayList<>();
            for (Map.Entry<BigId, ICommandStatus> entry : statuses.entrySet()) {
                Instant rt = entry.getValue().getReportTime();
                if (reportTime != null && rt != null) {
                    if (reportTime.getMin() != null && rt.isBefore(reportTime.getMin())) {
                        continue;
                    }
                    if (reportTime.getMax() != null && rt.isAfter(reportTime.getMax())) {
                        continue;
                    }
                }
                out.add(entry);
            }
            return out;
        }

        private static boolean matchesSupersetResultText(ICommandStatus status, String token) {
            if (status == null || status.getResult() == null || status.getResult().getInlineRecords() == null) {
                return false;
            }
            StringBuilder raw = new StringBuilder();
            for (DataBlock block : status.getResult().getInlineRecords()) {
                for (int i = 0; i < block.getAtomCount(); i++) {
                    String s = block.getStringValue(i);
                    if (s != null) {
                        raw.append(s);
                    }
                }
            }
            return VehicleIncidentAggregator.normalizeVehicleId(raw.toString()).contains(token);
        }
    }

    @Test
    public void combinedHotMatchesExceedingLimitSkipBothPreHotAdjudicationAndColdOcrScans() throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        DataComponent ocrStruct = rad.createVehicleOcrRecord();
        LaneSystem dummyLane = new LaneSystem();
        dummyLane.setParentHub(hub);
        AdjudicationControl adjControl = new AdjudicationControl(dummyLane) {};
        Method createResultMethod = AdjudicationControl.class.getDeclaredMethod(
                "createResultData", Adjudication.class, String.class);
        createResultMethod.setAccessible(true);

        String laneUid = "urn:osh:system:lane:hot-first-combined-lane";
        BigId laneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name("Hot-First Combined Lane").build())).getInternalID();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId ocrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(adjControl.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(adjControl.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build());

        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        ResultTextPushdownStatusStore pushdownStore = new ResultTextPushdownStatusStore();
        long statusSeq = 90_000L;

        // Seed 20 pre-hot OOLU passes (60..800 days ago) across BOTH adjudications and OCR
        for (int i = 0; i < 20; i++) {
            Instant passTime = now.minus(java.time.Duration.ofDays(60L + i * 35L));
            String code = String.format("OOLU%07d", 1000 + i);
            String occObsId = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9500 + i, passTime, code);
            Adjudication adj = new Adjudication.Builder()
                    .feedback("Historical OOLU pass #" + i)
                    .adjudicationCode(4)
                    .isotopes(List.of())
                    .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                    .filePaths(List.of())
                    .occupancyObsId(occObsId)
                    .vehicleId(code)
                    .build();
            DataBlock resBlock = (DataBlock) createResultMethod.invoke(adjControl, adj, "gate-op");
            pushdownStore.statuses.put(
                    BigId.fromLong(43, statusSeq),
                    new CommandStatus.Builder()
                            .withCommand(BigId.fromLong(43, statusSeq + 100_000L))
                            .withReportTime(passTime.plusSeconds(20))
                            .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                            .withResult(CommandResult.withData(resBlock))
                            .build());
            statusSeq++;
        }

        // Seed 4 hot matches across the union (hotAdj ∪ hotOcr): 2 OCR-only + 2 Adjudication-only (> limit=3!)
        String hotOcrOlder = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9601,
                now.minus(java.time.Duration.ofDays(4)), "OOLU0000001");
        String hotOcrNewer = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9602,
                now.minus(java.time.Duration.ofDays(2)), "OOLU0000002");

        Instant hotAdjOlderTime = now.minus(java.time.Duration.ofDays(3));
        BigId hotAdjOlderOccId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDs)
                .withPhenomenonTime(hotAdjOlderTime)
                .withResultTime(hotAdjOlderTime.plusSeconds(5))
                .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                        .samplingTime(hotAdjOlderTime.plusSeconds(5).getEpochSecond())
                        .occupancyCount(9603)
                        .startTime(hotAdjOlderTime.getEpochSecond())
                        .endTime(hotAdjOlderTime.plusSeconds(5).getEpochSecond())
                        .gammaAlarm(true)
                        .maxGammaCount(2050)
                        .build()))
                .build());
        String hotAdjOlder = hub.getIdEncoders().getObsIdEncoder().encodeID(hotAdjOlderOccId);
        pushdownStore.statuses.put(
                BigId.fromLong(43, statusSeq),
                new CommandStatus.Builder()
                        .withCommand(BigId.fromLong(43, statusSeq + 100_000L))
                        .withReportTime(hotAdjOlderTime.plusSeconds(15))
                        .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                        .withResult(CommandResult.withData((DataBlock) createResultMethod.invoke(
                                adjControl,
                                new Adjudication.Builder()
                                        .feedback("Hot adj older")
                                        .adjudicationCode(4)
                                        .isotopes(List.of())
                                        .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                                        .filePaths(List.of())
                                        .occupancyObsId(hotAdjOlder)
                                        .vehicleId("OOLU 000000-3")
                                        .build(),
                                "gate-op")))
                        .build());
        statusSeq++;

        Instant hotAdjNewestTime = now.minus(java.time.Duration.ofDays(1));
        BigId hotAdjNewestOccId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDs)
                .withPhenomenonTime(hotAdjNewestTime)
                .withResultTime(hotAdjNewestTime.plusSeconds(5))
                .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                        .samplingTime(hotAdjNewestTime.plusSeconds(5).getEpochSecond())
                        .occupancyCount(9604)
                        .startTime(hotAdjNewestTime.getEpochSecond())
                        .endTime(hotAdjNewestTime.plusSeconds(5).getEpochSecond())
                        .gammaAlarm(true)
                        .maxGammaCount(2150)
                        .build()))
                .build());
        String hotAdjNewest = hub.getIdEncoders().getObsIdEncoder().encodeID(hotAdjNewestOccId);
        pushdownStore.statuses.put(
                BigId.fromLong(43, statusSeq),
                new CommandStatus.Builder()
                        .withCommand(BigId.fromLong(43, statusSeq + 100_000L))
                        .withReportTime(hotAdjNewestTime.plusSeconds(15))
                        .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                        .withResult(CommandResult.withData((DataBlock) createResultMethod.invoke(
                                adjControl,
                                new Adjudication.Builder()
                                        .feedback("Hot adj newest")
                                        .adjudicationCode(4)
                                        .isotopes(List.of())
                                        .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                                        .filePaths(List.of())
                                        .occupancyObsId(hotAdjNewest)
                                        .vehicleId("OOLU 000000-4")
                                        .build(),
                                "gate-op")))
                        .build());
        statusSeq++;

        // Also seed 3 hot EQUALS matches (2 OCR + 1 Adj = 3 > limit=2) + 5 pre-hot EQUALS passes
        for (int i = 0; i < 5; i++) {
            Instant t = now.minus(java.time.Duration.ofDays(90L + i * 30L)).plusSeconds(180);
            String occId = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9700 + i, t, "EXAC1122334");
            pushdownStore.statuses.put(
                    BigId.fromLong(43, statusSeq),
                    new CommandStatus.Builder()
                            .withCommand(BigId.fromLong(43, statusSeq + 100_000L))
                            .withReportTime(t.plusSeconds(20))
                            .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                            .withResult(CommandResult.withData((DataBlock) createResultMethod.invoke(
                                    adjControl,
                                    new Adjudication.Builder()
                                            .feedback("Pre-hot exact")
                                            .adjudicationCode(4).isotopes(List.of())
                                            .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                                            .filePaths(List.of()).occupancyObsId(occId).vehicleId("EXAC 112233-4").build(),
                                    "gate-op")))
                            .build());
            statusSeq++;
        }
        addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9750,
                now.minus(java.time.Duration.ofDays(5)).plusSeconds(180), "EXAC1122334");
        String eqHot2 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9751,
                now.minus(java.time.Duration.ofDays(2)).plusSeconds(180), "EXAC1122334");
        Instant eqHot1Time = now.minus(java.time.Duration.ofDays(1)).plusSeconds(180);
        BigId eqHot1OccId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDs)
                .withPhenomenonTime(eqHot1Time)
                .withResultTime(eqHot1Time.plusSeconds(5))
                .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                        .samplingTime(eqHot1Time.plusSeconds(5).getEpochSecond())
                        .occupancyCount(9752)
                        .startTime(eqHot1Time.getEpochSecond())
                        .endTime(eqHot1Time.plusSeconds(5).getEpochSecond())
                        .gammaAlarm(true)
                        .maxGammaCount(1990)
                        .build()))
                .build());
        String eqHot1 = hub.getIdEncoders().getObsIdEncoder().encodeID(eqHot1OccId);
        pushdownStore.statuses.put(
                BigId.fromLong(43, statusSeq),
                new CommandStatus.Builder()
                        .withCommand(BigId.fromLong(43, statusSeq + 100_000L))
                        .withReportTime(eqHot1Time.plusSeconds(15))
                        .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                        .withResult(CommandResult.withData((DataBlock) createResultMethod.invoke(
                                adjControl,
                                new Adjudication.Builder()
                                        .feedback("Hot exact adj")
                                        .adjudicationCode(4).isotopes(List.of())
                                        .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                                        .filePaths(List.of()).occupancyObsId(eqHot1).vehicleId("EXAC 112233-4").build(),
                                "gate-op")))
                        .build());

        List<org.sensorhub.api.datastore.obs.ObsFilter> coldOcrSelects = new ArrayList<>();
        IObsSystemDatabase cqlOcrDb = wrapDbWithCqlAwareOcrSelect(db, coldOcrSelects);
        IObsSystemDatabase combinedDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> "getCommandStatusStore".equals(method.getName())
                        ? pushdownStore
                        : method.invoke(cqlOcrDb, args));

        // 1. STARTS_WITH: 4 combined hot matches (2 OCR + 2 Adj) > limit=3 -> 0 pre-hot adj & 0 pre-hot OCR calls
        var swSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "OOLU", "OOLU", VehicleIncidentAggregator.MatchMode.STARTS_WITH, "", false, List.of());
        var swRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                swSpec, Instant.EPOCH, now.plusSeconds(60), 3);

        String cacheKey = String.valueOf(System.identityHashCode(combinedDb));
        var adjSlot = VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.get(cacheKey);
        assertNotNull(adjSlot);

        assertEquals("STARTS_WITH must execute 0 pre-hot adjudication pushdown calls when combined hot > limit",
                0, pushdownStore.pushdownCalls.size());
        long preHotFallbackAdjCalls = pushdownStore.selectEntryFilters.stream()
                .filter(f -> f != null && f.getReportTime() != null && f.getReportTime().getMin() != null
                        && f.getReportTime().getMin().isBefore(adjSlot.hotWindowStart))
                .count();
        assertEquals("STARTS_WITH must execute 0 pre-hot adjudication selectEntries calls when combined hot > limit",
                0L, preHotFallbackAdjCalls);
        assertEquals("STARTS_WITH must execute 0 cold OCR select calls when combined hot > limit",
                0, coldOcrSelects.size());
        assertEquals(3, swRes.passes().size());
        assertTrue("preTruncatedCount must be > 0 so truncated=true", swRes.preTruncatedCount() > 0);
        List<String> swIds = swRes.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue("Returned 3 passes must be the 3 newest across hotAdj ∪ hotOcr",
                swIds.containsAll(List.of(hotAdjOlder, hotOcrNewer, hotAdjNewest)));
        assertFalse("Oldest hot pass must be truncated out of top 3", swIds.contains(hotOcrOlder));

        // 2. CONTAINS: 4 combined hot matches > limit=3 -> 0 pre-hot adj & 0 pre-hot OCR calls
        var containsSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "000000", "000000", VehicleIncidentAggregator.MatchMode.CONTAINS, "", false, List.of());
        var containsRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                containsSpec, Instant.EPOCH, now.plusSeconds(60), 3);
        assertEquals("CONTAINS must execute 0 pre-hot adjudication pushdown calls when combined hot > limit",
                0, pushdownStore.pushdownCalls.size());
        assertEquals("CONTAINS must execute 0 cold OCR select calls when combined hot > limit",
                0, coldOcrSelects.size());
        assertEquals(3, containsRes.passes().size());
        assertTrue(containsRes.preTruncatedCount() > 0);

        // 3. EQUALS: 3 combined hot matches (2 OCR + 1 Adj) > limit=2 -> 0 pre-hot adj & 0 pre-hot OCR calls
        var equalsSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "EXAC 112233-4", "EXAC1122334", VehicleIncidentAggregator.MatchMode.EQUALS, "", false, List.of());
        var eqRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                equalsSpec, Instant.EPOCH, now.plusSeconds(60), 2);
        assertEquals("EQUALS must execute 0 pre-hot adjudication pushdown calls when combined hot > limit",
                0, pushdownStore.pushdownCalls.size());
        assertEquals("EQUALS must execute 0 cold OCR select calls when combined hot > limit",
                0, coldOcrSelects.size());
        assertEquals(2, eqRes.passes().size());
        assertTrue(eqRes.preTruncatedCount() > 0);
        List<String> eqIds = eqRes.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue(eqIds.containsAll(List.of(eqHot2, eqHot1)));

        // 4. Exact tie (limit=4 == 4 combined hot OOLU matches): OCR limit=1 probe finds older match ->
        // skips pre-hot adjudication probe completely (0 adj pushdown calls) and sets truncated=true!
        var tieWithOcrRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                swSpec, Instant.EPOCH, now.plusSeconds(60), 4);
        assertEquals(4, tieWithOcrRes.passes().size());
        assertTrue(tieWithOcrRes.preTruncatedCount() >= 1);
        assertEquals("Exact tie should run 1 limit=1 OCR probe", 1, coldOcrSelects.size());
        assertEquals(1L, coldOcrSelects.get(0).getLimit());
        assertEquals("When OCR limit=1 probe already proved truncation, pre-hot adj probe must be skipped",
                0, pushdownStore.pushdownCalls.size());

        // 5. Exact tie where NO older OCR match exists, ONLY an older Adjudication match exists ->
        // runs 1 bounded maxRows=1 adjudication pushdown probe and sets truncated=true!
        Instant adjOnlyHotTime = now.minus(java.time.Duration.ofDays(2)).plusSeconds(500);
        BigId adjOnlyHotOccId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDs).withPhenomenonTime(adjOnlyHotTime).withResultTime(adjOnlyHotTime.plusSeconds(5))
                .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                        .samplingTime(adjOnlyHotTime.plusSeconds(5).getEpochSecond()).occupancyCount(9801)
                        .startTime(adjOnlyHotTime.getEpochSecond()).endTime(adjOnlyHotTime.plusSeconds(5).getEpochSecond())
                        .gammaAlarm(true).maxGammaCount(2000).build()))
                .build());
        String adjOnlyHot = hub.getIdEncoders().getObsIdEncoder().encodeID(adjOnlyHotOccId);
        pushdownStore.statuses.put(
                BigId.fromLong(43, ++statusSeq),
                new CommandStatus.Builder()
                        .withCommand(BigId.fromLong(43, statusSeq + 100_000L))
                        .withReportTime(adjOnlyHotTime.plusSeconds(15))
                        .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                        .withResult(CommandResult.withData((DataBlock) createResultMethod.invoke(
                                adjControl,
                                new Adjudication.Builder().feedback("Tie hot adj").adjudicationCode(4).isotopes(List.of())
                                        .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                                        .filePaths(List.of()).occupancyObsId(adjOnlyHot).vehicleId("TIEA0000001").build(),
                                "gate-op")))
                        .build());

        Instant adjOnlyPreHotTime = now.minus(java.time.Duration.ofDays(120)).plusSeconds(500);
        BigId adjOnlyPreHotOccId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDs).withPhenomenonTime(adjOnlyPreHotTime).withResultTime(adjOnlyPreHotTime.plusSeconds(5))
                .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                        .samplingTime(adjOnlyPreHotTime.plusSeconds(5).getEpochSecond()).occupancyCount(9802)
                        .startTime(adjOnlyPreHotTime.getEpochSecond()).endTime(adjOnlyPreHotTime.plusSeconds(5).getEpochSecond())
                        .gammaAlarm(true).maxGammaCount(2000).build()))
                .build());
        String adjOnlyPreHot = hub.getIdEncoders().getObsIdEncoder().encodeID(adjOnlyPreHotOccId);
        pushdownStore.statuses.put(
                BigId.fromLong(43, ++statusSeq),
                new CommandStatus.Builder()
                        .withCommand(BigId.fromLong(43, statusSeq + 100_000L))
                        .withReportTime(adjOnlyPreHotTime.plusSeconds(15))
                        .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                        .withResult(CommandResult.withData((DataBlock) createResultMethod.invoke(
                                adjControl,
                                new Adjudication.Builder().feedback("Tie pre-hot adj").adjudicationCode(4).isotopes(List.of())
                                        .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                                        .filePaths(List.of()).occupancyObsId(adjOnlyPreHot).vehicleId("TIEA0000099").build(),
                                "gate-op")))
                        .build());

        // Clear cached slot so newly inserted hot adj is picked up on fresh warmup
        VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.remove(cacheKey);
        coldOcrSelects.clear();
        pushdownStore.pushdownCalls.clear();
        var tieAdjOnlySpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "TIEA", "TIEA", VehicleIncidentAggregator.MatchMode.STARTS_WITH, "", false, List.of());
        var tieAdjRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                tieAdjOnlySpec, Instant.EPOCH, now.plusSeconds(60), 1);
        assertEquals(1, tieAdjRes.passes().size());
        assertEquals(adjOnlyHot, tieAdjRes.passes().get(0).occupancyObsId());
        assertTrue("Older adjudication match must set truncated (preTruncatedCount >= 1)",
                tieAdjRes.preTruncatedCount() >= 1);
        assertEquals("Exact tie with no older OCR match must run 1 bounded maxRows=1 adj pushdown probe",
                1, pushdownStore.pushdownCalls.size());
        assertEquals(1, pushdownStore.pushdownCalls.get(0).maxRows());
        assertTrue(pushdownStore.streamClosedFlags.get(pushdownStore.streamClosedFlags.size() - 1).get());
    }

    @Test
    public void activePrefixWithPartialHotMatchesWalksAdjudicationTimeChunksAndStopsBeforeMultiYearTail() throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        DataComponent ocrStruct = rad.createVehicleOcrRecord();
        LaneSystem dummyLane = new LaneSystem();
        dummyLane.setParentHub(hub);
        AdjudicationControl adjControl = new AdjudicationControl(dummyLane) {};
        Method createResultMethod = AdjudicationControl.class.getDeclaredMethod(
                "createResultData", Adjudication.class, String.class);
        createResultMethod.setAccessible(true);

        String laneUid = "urn:osh:system:lane:chunked-adj-pushdown-lane";
        BigId laneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name("Chunked Adj Pushdown Lane").build())).getInternalID();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId ocrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(adjControl.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(adjControl.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build());

        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        ResultTextPushdownStatusStore pushdownStore = new ResultTextPushdownStatusStore();

        java.util.function.BiFunction<Instant, String, String> seedAdjOnlyPass = (passTime, vehicleCode) -> {
            try {
                BigId occBigId = db.getObservationStore().add(new ObsData.Builder()
                        .withDataStream(occDs)
                        .withPhenomenonTime(passTime)
                        .withResultTime(passTime.plusSeconds(5))
                        .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                                .samplingTime(passTime.plusSeconds(5).getEpochSecond())
                                .occupancyCount((int) (passTime.getEpochSecond() % 100_000L))
                                .startTime(passTime.getEpochSecond())
                                .endTime(passTime.plusSeconds(5).getEpochSecond())
                                .gammaAlarm(true)
                                .maxGammaCount(2100)
                                .build()))
                        .build());
                String encObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(occBigId);
                Adjudication adj = new Adjudication.Builder()
                        .feedback("Chunked adj " + vehicleCode)
                        .adjudicationCode(4).isotopes(List.of())
                        .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                        .filePaths(List.of()).occupancyObsId(encObsId).vehicleId(vehicleCode).build();
                DataBlock resBlock = (DataBlock) createResultMethod.invoke(adjControl, adj, "gate-op");
                long seq = pushdownStore.statuses.size() + 200_000L;
                pushdownStore.statuses.put(
                        BigId.fromLong(43, seq),
                        new CommandStatus.Builder()
                                .withCommand(BigId.fromLong(43, seq + 500_000L))
                                .withReportTime(passTime.plusSeconds(15))
                                .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                                .withResult(CommandResult.withData(resBlock))
                                .build());
                return encObsId;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };

        // 2 hot matches (< 30d): 0 < 2 < limit=5
        String hot1 = seedAdjOnlyPass.apply(now.minus(java.time.Duration.ofDays(1)), "OLU00000001");
        String hot2 = seedAdjOnlyPass.apply(now.minus(java.time.Duration.ofDays(3)), "OLU00000002");

        // 4 pre-hot adjudication matches inside Chunk 0 (90d: days 45..100 ago) + 1 OCR-only match at day 40 ago
        String ocrMidDay40 = addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9910,
                now.minus(java.time.Duration.ofDays(40)), "OLU00000099");
        String adjMidDay50 = seedAdjOnlyPass.apply(now.minus(java.time.Duration.ofDays(50)), "OLU00000003");
        String adjMidDay70 = seedAdjOnlyPass.apply(now.minus(java.time.Duration.ofDays(70)), "OLU00000004");
        seedAdjOnlyPass.apply(now.minus(java.time.Duration.ofDays(85)), "OLU00000005");
        seedAdjOnlyPass.apply(now.minus(java.time.Duration.ofDays(100)), "OLU00000006");

        // 8 multi-year historical passes (400..2500 days ago) across BOTH adj and OCR — must NEVER be scanned!
        for (int i = 0; i < 8; i++) {
            Instant ancient = now.minus(java.time.Duration.ofDays(400L + i * 300L));
            seedAdjOnlyPass.apply(ancient, String.format("OLU0%07d", 500 + i));
            addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9950 + i, ancient.plusSeconds(60),
                    String.format("OLU0%07d", 600 + i));
        }

        List<org.sensorhub.api.datastore.obs.ObsFilter> coldOcrSelects = new ArrayList<>();
        IObsSystemDatabase cqlOcrDb = wrapDbWithCqlAwareOcrSelect(db, coldOcrSelects);
        IObsSystemDatabase combinedDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> "getCommandStatusStore".equals(method.getName())
                        ? pushdownStore
                        : method.invoke(cqlOcrDb, args));

        Instant multiYearCutoff = now.minus(java.time.Duration.ofDays(200));

        // 1. STARTS_WITH "OLU0" with limit=5:
        //    Adj stops after Chunk 0 (90d: 2 hot + 4 adj = 6 > 5) without scanning Years 1..7,
        //    and tightened OCR scan still picks up the newer day-40 OCR-only pass without scanning Years 1..7!
        var swSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "OLU0", "OLU0", VehicleIncidentAggregator.MatchMode.STARTS_WITH, "", false, List.of());
        var swRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                swSpec, Instant.EPOCH, now.plusSeconds(60), 5);

        assertEquals("Pre-hot adjudication scan must stop after Chunk 0 (90d) once > 5 matches are found",
                1, pushdownStore.pushdownCalls.size());
        assertEquals("Chunk 0 pushdown must pass maxRows=0", 0, pushdownStore.pushdownCalls.get(0).maxRows());
        assertTrue("Pre-hot adjudication Chunk 0 must not scan older multi-year ranges: min="
                        + pushdownStore.pushdownCalls.get(0).filter().getReportTime().getMin(),
                pushdownStore.pushdownCalls.get(0).filter().getReportTime().getMin().isAfter(multiYearCutoff));
        assertFalse("Tightened OCR scan must inspect recent pre-hot window to catch newer day-40 OCR pass",
                coldOcrSelects.isEmpty());
        for (var f : coldOcrSelects) {
            assertTrue("Tightened OCR scan must NEVER scan multi-year tail: min=" + f.getResultTime().getMin(),
                    f.getResultTime().getMin().isAfter(multiYearCutoff));
        }

        assertEquals(5, swRes.passes().size());
        assertTrue("preTruncatedCount must be >= 1 (truncated=true)", swRes.preTruncatedCount() >= 1);
        List<String> returnedIds = swRes.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue("Top 5 newest passes must include hot1, hot2, day-40 OCR pass, day-50 adj, and day-70 adj",
                returnedIds.containsAll(List.of(hot1, hot2, ocrMidDay40, adjMidDay50, adjMidDay70)));

        // 2. CONTAINS "LU000" with exact tie after Chunk 0 (limit=6: 2 hot + 4 adj in Chunk 0 == 6):
        //    Chunk 0 scan (maxRows=0) + 1 bounded maxRows=1 pushdown probe on remaining older range!
        pushdownStore.pushdownCalls.clear();
        coldOcrSelects.clear();
        var containsSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "LU000", "LU000", VehicleIncidentAggregator.MatchMode.CONTAINS, "", false, List.of());
        var tieRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                containsSpec, Instant.EPOCH, now.plusSeconds(60), 6);
        assertEquals("Exact tie after Chunk 0 must run Chunk 0 (maxRows=0) + 1 bounded probe (maxRows=1)",
                2, pushdownStore.pushdownCalls.size());
        assertEquals(0, pushdownStore.pushdownCalls.get(0).maxRows());
        assertTrue(pushdownStore.pushdownCalls.get(0).filter().getReportTime().getMin().isAfter(multiYearCutoff));
        assertEquals(1, pushdownStore.pushdownCalls.get(1).maxRows());
        assertEquals(6, tieRes.passes().size());
        assertTrue("Probe finding older match must keep preTruncatedCount >= 1", tieRes.preTruncatedCount() >= 1);
    }

    /**
     * Simulates upgraded {@code PostgisCommandStatusStore} exposing BOTH field-scoped
     * {@code selectEntriesMatchingNormalizedJsonField} and legacy
     * {@code selectEntriesMatchingResultText} pushdown methods with newest-first ordering and
     * {@code maxRows} enforcement, while failing loudly on {@code isEmpty()} / {@code getNumRecords()}.
     */
    public static final class NormalizedJsonFieldPushdownStatusStore
            extends org.sensorhub.api.datastore.command.EmptyCommandStatusStore {
        record FieldScopedCall(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter,
                String jsonFieldName,
                String normalizedAlnumToken,
                boolean orderedNewestFirst,
                int maxRows
        ) {}

        record ResultTextCall(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter,
                String normalizedAlnumToken,
                boolean orderedNewestFirst,
                int maxRows
        ) {}

        final Map<BigId, ICommandStatus> statuses = new java.util.LinkedHashMap<>();
        final List<FieldScopedCall> fieldScopedCalls = new ArrayList<>();
        final List<ResultTextCall> resultTextCalls = new ArrayList<>();
        final List<org.sensorhub.api.datastore.command.CommandStatusFilter> selectEntryFilters = new ArrayList<>();
        final List<java.util.concurrent.atomic.AtomicBoolean> streamClosedFlags = new ArrayList<>();

        public java.util.stream.Stream<Map.Entry<BigId, ICommandStatus>> selectEntriesMatchingNormalizedJsonField(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter,
                String jsonFieldName,
                String normalizedAlnumToken,
                boolean orderedNewestFirst,
                int maxRows
        ) {
            fieldScopedCalls.add(new FieldScopedCall(
                    filter, jsonFieldName, normalizedAlnumToken, orderedNewestFirst, maxRows));
            var closed = new java.util.concurrent.atomic.AtomicBoolean(false);
            streamClosedFlags.add(closed);
            var comparator = java.util.Comparator.<Map.Entry<BigId, ICommandStatus>, Instant>comparing(
                    e -> e.getValue().getReportTime() != null ? e.getValue().getReportTime() : Instant.EPOCH);
            if (orderedNewestFirst) {
                comparator = comparator.reversed();
            }
            java.util.stream.Stream<Map.Entry<BigId, ICommandStatus>> s = filterByTime(filter).stream()
                    .filter(e -> matchesNormalizedVehicleIdField(e.getValue(), jsonFieldName, normalizedAlnumToken))
                    .sorted(comparator);
            if (maxRows > 0) {
                s = s.limit(maxRows);
            }
            return s.toList().stream().onClose(() -> closed.set(true));
        }

        public java.util.stream.Stream<Map.Entry<BigId, ICommandStatus>> selectEntriesMatchingResultText(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter,
                String normalizedAlnumToken,
                boolean orderedNewestFirst,
                int maxRows
        ) {
            resultTextCalls.add(new ResultTextCall(filter, normalizedAlnumToken, orderedNewestFirst, maxRows));
            var closed = new java.util.concurrent.atomic.AtomicBoolean(false);
            streamClosedFlags.add(closed);
            var comparator = java.util.Comparator.<Map.Entry<BigId, ICommandStatus>, Instant>comparing(
                    e -> e.getValue().getReportTime() != null ? e.getValue().getReportTime() : Instant.EPOCH);
            if (orderedNewestFirst) {
                comparator = comparator.reversed();
            }
            java.util.stream.Stream<Map.Entry<BigId, ICommandStatus>> s = filterByTime(filter).stream()
                    .filter(e -> ResultTextPushdownStatusStore.matchesSupersetResultText(e.getValue(), normalizedAlnumToken))
                    .sorted(comparator);
            if (maxRows > 0) {
                s = s.limit(maxRows);
            }
            return s.toList().stream().onClose(() -> closed.set(true));
        }

        @Override
        public java.util.stream.Stream<Map.Entry<BigId, ICommandStatus>> selectEntries(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter,
                java.util.Set<CommandStatusField> fields
        ) {
            selectEntryFilters.add(filter);
            return filterByTime(filter).stream();
        }

        @Override
        public boolean isEmpty() {
            throw new AssertionError("PostGIS-like store must never have isEmpty() called");
        }

        @Override
        public long getNumRecords() {
            throw new AssertionError("PostGIS-like store must never have getNumRecords() called");
        }

        private List<Map.Entry<BigId, ICommandStatus>> filterByTime(
                org.sensorhub.api.datastore.command.CommandStatusFilter filter
        ) {
            var reportTime = filter != null ? filter.getReportTime() : null;
            List<Map.Entry<BigId, ICommandStatus>> out = new ArrayList<>();
            for (Map.Entry<BigId, ICommandStatus> entry : statuses.entrySet()) {
                Instant rt = entry.getValue().getReportTime();
                if (reportTime != null && rt != null) {
                    if (reportTime.getMin() != null && rt.isBefore(reportTime.getMin())) {
                        continue;
                    }
                    if (reportTime.getMax() != null && rt.isAfter(reportTime.getMax())) {
                        continue;
                    }
                }
                out.add(entry);
            }
            return out;
        }

        private static boolean matchesNormalizedVehicleIdField(
                ICommandStatus status,
                String jsonFieldName,
                String token
        ) {
            if (!"vehicleId".equals(jsonFieldName)
                    || status == null
                    || status.getResult() == null
                    || status.getResult().getInlineRecords() == null) {
                return false;
            }
            for (DataBlock block : status.getResult().getInlineRecords()) {
                if (block == null) {
                    continue;
                }
                try {
                    int isotopeCount = Math.max(0, block.getIntValue(3));
                    int fileCountIdx = 5 + isotopeCount;
                    int fileCount = Math.max(0, block.getIntValue(fileCountIdx));
                    int occIdx = fileCountIdx + 1 + fileCount;
                    String vehicleId = block.getStringValue(occIdx + 1);
                    String norm = VehicleIncidentAggregator.normalizeVehicleId(vehicleId);
                    if (!norm.isEmpty() && norm.contains(token)) {
                        return true;
                    }
                } catch (Exception ignored) {
                }
            }
            return false;
        }
    }

    @Test
    public void fieldScopedNormalizedJsonPushdownRunsSingleBoundedScanForPartialHotMatchesAndLimitOneProbeOnExactTie()
            throws Exception {
        var sml = new SMLHelper();
        RADHelper rad = new RADHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        DataComponent ocrStruct = rad.createVehicleOcrRecord();
        LaneSystem dummyLane = new LaneSystem();
        dummyLane.setParentHub(hub);
        AdjudicationControl adjControl = new AdjudicationControl(dummyLane) {};
        Method createResultMethod = AdjudicationControl.class.getDeclaredMethod(
                "createResultData", Adjudication.class, String.class);
        createResultMethod.setAccessible(true);

        String laneUid = "urn:osh:system:lane:field-scoped-pushdown-lane";
        BigId laneSysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name("Field-Scoped Pushdown Lane").build())).getInternalID();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId ocrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(laneSysId, laneUid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(adjControl.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(adjControl.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build());

        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        NormalizedJsonFieldPushdownStatusStore fieldStore = new NormalizedJsonFieldPushdownStatusStore();

        java.util.function.BiFunction<Instant, String[], String> seedAdjPass = (passTime, fields) -> {
            String vehicleCode = fields[0];
            String feedback = fields[1];
            try {
                BigId occBigId = db.getObservationStore().add(new ObsData.Builder()
                        .withDataStream(occDs)
                        .withPhenomenonTime(passTime)
                        .withResultTime(passTime.plusSeconds(5))
                        .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                                .samplingTime(passTime.plusSeconds(5).getEpochSecond())
                                .occupancyCount((int) (Math.abs(passTime.getEpochSecond()) % 100_000L))
                                .startTime(passTime.getEpochSecond())
                                .endTime(passTime.plusSeconds(5).getEpochSecond())
                                .gammaAlarm(true)
                                .maxGammaCount(2100)
                                .build()))
                        .build());
                String encObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(occBigId);
                Adjudication adj = new Adjudication.Builder()
                        .feedback(feedback)
                        .adjudicationCode(4).isotopes(List.of())
                        .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                        .filePaths(List.of()).occupancyObsId(encObsId).vehicleId(vehicleCode).build();
                DataBlock resBlock = (DataBlock) createResultMethod.invoke(adjControl, adj, "gate-op");
                long seq = fieldStore.statuses.size() + 300_000L;
                fieldStore.statuses.put(
                        BigId.fromLong(43, seq),
                        new CommandStatus.Builder()
                                .withCommand(BigId.fromLong(43, seq + 600_000L))
                                .withReportTime(passTime.plusSeconds(15))
                                .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                                .withResult(CommandResult.withData(resBlock))
                                .build());
                return encObsId;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };

        // Scenario A: 2 hot OLU0 passes (< 30d) + 8 pre-hot OLU0 passes spanning 90d..2500d ago (total 10 < adjMaxRows)
        // plus 10 non-matching rows whose feedback contains "OLU0" (would false-positive under result::text!).
        String hotOlu1 = seedAdjPass.apply(now.minus(java.time.Duration.ofDays(1)), new String[]{"OLU00000001", "Hot 1"});
        String hotOlu2 = seedAdjPass.apply(now.minus(java.time.Duration.ofDays(3)), new String[]{"OLU00000002", "Hot 2"});
        List<String> preHotOluIds = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Instant ts = now.minus(java.time.Duration.ofDays(90L + i * 330L));
            preHotOluIds.add(seedAdjPass.apply(ts, new String[]{String.format("OLU0%07d", 100 + i), "Pre-hot OLU0 #" + i}));
            seedAdjPass.apply(ts.plusSeconds(60), new String[]{String.format("HLXU%07d", 900 + i), "Feedback mentions OLU0 noise"});
        }
        // Seed ancient OCR-only OLU0 passes (> 1500d ago) to confirm OCR tightening when top-5 are already satisfied
        for (int i = 0; i < 3; i++) {
            addSimpleOccupancyAndOcr(occDs, ocrDs, ocrStruct, 9850 + i,
                    now.minus(java.time.Duration.ofDays(1500L + i * 200L)),
                    String.format("OLU0%07d", 800 + i));
        }

        // Scenario B: 2 hot CAP0 passes + 75 pre-hot CAP0 passes (> adjMaxRows = computeNonEmptyAdjudicationRowCap(3) = 67)
        String hotCap1 = seedAdjPass.apply(now.minus(java.time.Duration.ofDays(2)), new String[]{"CAP00000001", "Hot cap 1"});
        String hotCap2 = seedAdjPass.apply(now.minus(java.time.Duration.ofDays(4)), new String[]{"CAP00000002", "Hot cap 2"});
        String newestPreHotCap = null;
        for (int i = 0; i < 75; i++) {
            Instant ts = now.minus(java.time.Duration.ofDays(45L + i * 10L));
            String id = seedAdjPass.apply(ts, new String[]{String.format("CAP0%07d", 100 + i), "Pre-hot cap #" + i});
            if (i == 0) {
                newestPreHotCap = id;
            }
        }

        // Scenario B2: 2 hot DUPL passes + 70 pre-hot DUPL re-adjudications on the SAME single occupancy
        // so targetObsIds.size() == 3 <= limit=3, verifying adjHitCap still forces truncated=true!
        seedAdjPass.apply(now.minus(java.time.Duration.ofDays(2)).plusSeconds(90), new String[]{"DUPL0000001", "Hot dup 1"});
        seedAdjPass.apply(now.minus(java.time.Duration.ofDays(5)).plusSeconds(90), new String[]{"DUPL0000002", "Hot dup 2"});
        Instant dupTime = now.minus(java.time.Duration.ofDays(80));
        BigId dupOccBigId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDs).withPhenomenonTime(dupTime).withResultTime(dupTime.plusSeconds(5))
                .withResult(Occupancy.fromOccupancy(new Occupancy.Builder()
                        .samplingTime(dupTime.plusSeconds(5).getEpochSecond()).occupancyCount(9899)
                        .startTime(dupTime.getEpochSecond()).endTime(dupTime.plusSeconds(5).getEpochSecond())
                        .gammaAlarm(true).maxGammaCount(2100).build()))
                .build());
        String dupOccId = hub.getIdEncoders().getObsIdEncoder().encodeID(dupOccBigId);
        for (int i = 0; i < 70; i++) {
            Adjudication dupAdj = new Adjudication.Builder()
                    .feedback("Repeated adjudication #" + i)
                    .adjudicationCode(4).isotopes(List.of())
                    .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                    .filePaths(List.of()).occupancyObsId(dupOccId).vehicleId("DUPL0000099").build();
            DataBlock dupBlock = (DataBlock) createResultMethod.invoke(adjControl, dupAdj, "gate-op");
            long seq = fieldStore.statuses.size() + 300_000L;
            fieldStore.statuses.put(
                    BigId.fromLong(43, seq),
                    new CommandStatus.Builder()
                            .withCommand(BigId.fromLong(43, seq + 600_000L))
                            .withReportTime(dupTime.plusSeconds(15 + i * 10L))
                            .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                            .withResult(CommandResult.withData(dupBlock))
                            .build());
        }

        // Scenario C: Exact tie (1 hot TIEB + 1 older substring false positive + 1 older genuine TIEB)
        String hotTie = seedAdjPass.apply(now.minus(java.time.Duration.ofDays(2)).plusSeconds(180),
                new String[]{"TIEB0000001", "Hot tie"});
        seedAdjPass.apply(now.minus(java.time.Duration.ofDays(120)).plusSeconds(180),
                new String[]{"TIEB0000099", "Pre-hot tie"});

        // Scenario C2: Exact tie where newest pre-hot row is substring-only (not STARTS_WITH), followed by genuine older match
        String hotTieFp = seedAdjPass.apply(now.minus(java.time.Duration.ofDays(2)).plusSeconds(240),
                new String[]{"TIEF0000001", "Hot tie fp"});
        seedAdjPass.apply(now.minus(java.time.Duration.ofDays(60)).plusSeconds(240),
                new String[]{"XTIEF0000088", "Pre-hot substring false positive"});
        seedAdjPass.apply(now.minus(java.time.Duration.ofDays(240)).plusSeconds(240),
                new String[]{"TIEF0000099", "Pre-hot genuine tie"});

        List<org.sensorhub.api.datastore.obs.ObsFilter> coldOcrSelects = new ArrayList<>();
        IObsSystemDatabase cqlOcrDb = wrapDbWithCqlAwareOcrSelect(db, coldOcrSelects);
        IObsSystemDatabase combinedDb = (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> "getCommandStatusStore".equals(method.getName())
                        ? fieldStore
                        : method.invoke(cqlOcrDb, args));

        // 1. CONTAINS "OLU0" with limit=200 (0 < 2 hot < 200):
        //    Executes EXACTLY 1 bounded field-scoped call (maxRows = adjMaxRows + 1 = 801) across the
        //    full pre-hot range (NOT 4 chunks!), 0 result-text calls, exact totalMatched=13 (10 adj + 3 OCR)!
        var containsOlu = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "OLU0", "OLU0", VehicleIncidentAggregator.MatchMode.CONTAINS, "", false, List.of());
        var olu200Res = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                containsOlu, Instant.EPOCH, now.plusSeconds(60), 200);
        int expectedCap200 = VehicleIncidentAggregator.computeNonEmptyAdjudicationRowCap(200);
        assertEquals("Field-scoped CONTAINS must issue exactly 1 pre-hot call instead of 4 time chunks",
                1, fieldStore.fieldScopedCalls.size());
        assertEquals("Legacy selectEntriesMatchingResultText must never be called",
                0, fieldStore.resultTextCalls.size());
        var olu200Call = fieldStore.fieldScopedCalls.get(0);
        assertEquals("vehicleId", olu200Call.jsonFieldName());
        assertEquals("OLU0", olu200Call.normalizedAlnumToken());
        assertTrue(olu200Call.orderedNewestFirst());
        assertEquals(expectedCap200 + 1, olu200Call.maxRows());
        assertEquals("Single field-scoped scan must cover full [Instant.EPOCH, preHotEnd] range",
                Instant.EPOCH, olu200Call.filter().getReportTime().getMin());
        assertTrue(fieldStore.streamClosedFlags.get(fieldStore.streamClosedFlags.size() - 1).get());
        assertEquals("Exact totalMatched (2 hot + 8 pre-hot adj + 3 pre-hot OCR = 13) must be preserved",
                13, olu200Res.passes().size());
        assertEquals(0, olu200Res.preTruncatedCount());

        // 2. STARTS_WITH "OLU0" with limit=5 (0 < 2 hot < 5):
        //    Executes EXACTLY 1 bounded field-scoped call (maxRows = computeNonEmptyAdjudicationRowCap(5) + 1 = 70),
        //    0 result-text calls, tightens OCR scan to skip ancient 1500d+ OCR shards, and returns top 5 newest!
        fieldStore.fieldScopedCalls.clear();
        coldOcrSelects.clear();
        var swOlu = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "OLU0", "OLU0", VehicleIncidentAggregator.MatchMode.STARTS_WITH, "", false, List.of());
        var olu5Res = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                swOlu, Instant.EPOCH, now.plusSeconds(60), 5);
        int expectedCap5 = VehicleIncidentAggregator.computeNonEmptyAdjudicationRowCap(5);
        assertEquals(1, fieldStore.fieldScopedCalls.size());
        assertEquals(0, fieldStore.resultTextCalls.size());
        assertEquals("vehicleId", fieldStore.fieldScopedCalls.get(0).jsonFieldName());
        assertEquals("OLU0", fieldStore.fieldScopedCalls.get(0).normalizedAlnumToken());
        assertTrue(fieldStore.fieldScopedCalls.get(0).orderedNewestFirst());
        assertEquals(expectedCap5 + 1, fieldStore.fieldScopedCalls.get(0).maxRows());
        assertEquals(5, olu5Res.passes().size());
        assertEquals("Exact preTruncatedCount from 10 total adj matches minus limit 5",
                5, olu5Res.preTruncatedCount());
        List<String> olu5Ids = olu5Res.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue(olu5Ids.containsAll(List.of(hotOlu1, hotOlu2, preHotOluIds.get(0), preHotOluIds.get(1), preHotOluIds.get(2))));
        Instant ancientOcrCutoff = now.minus(java.time.Duration.ofDays(1200));
        for (var f : coldOcrSelects) {
            assertTrue("Tightened OCR scan must not scan ancient 1500d+ shards once top-5 adj horizon is known",
                    f.getResultTime().getMin().isAfter(ancientOcrCutoff));
        }

        // 3. CONTAINS "CAP0" with limit=3 hitting adjMaxRows cap (75 pre-hot > adjMaxRows=67):
        //    Executes 1 bounded call (maxRows = 68), returns top 3 newest, and sets truncated=true!
        fieldStore.fieldScopedCalls.clear();
        var containsCap = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "CAP0", "CAP0", VehicleIncidentAggregator.MatchMode.CONTAINS, "", false, List.of());
        var capRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                containsCap, Instant.EPOCH, now.plusSeconds(60), 3);
        int expectedCap3 = VehicleIncidentAggregator.computeNonEmptyAdjudicationRowCap(3);
        assertEquals(1, fieldStore.fieldScopedCalls.size());
        assertEquals(0, fieldStore.resultTextCalls.size());
        assertEquals(expectedCap3 + 1, fieldStore.fieldScopedCalls.get(0).maxRows());
        assertTrue(fieldStore.fieldScopedCalls.get(0).orderedNewestFirst());
        assertEquals(3, capRes.passes().size());
        assertTrue("Hitting adjMaxRows cap must set truncated (preTruncatedCount > 0)",
                capRes.preTruncatedCount() > 0);
        List<String> capIds = capRes.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue("Top 3 newest CAP0 passes must include both hot passes and newest pre-hot pass",
                capIds.containsAll(List.of(hotCap1, hotCap2, newestPreHotCap)));

        // 3b. CONTAINS "DUPL" with limit=3 where 70 pre-hot rows hit adjMaxRows on 1 distinct obsId:
        //     adjHitCap must STILL guarantee truncated=true (preTruncatedCount >= 1)!
        fieldStore.fieldScopedCalls.clear();
        var containsDupl = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "DUPL", "DUPL", VehicleIncidentAggregator.MatchMode.CONTAINS, "", false, List.of());
        var duplRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                containsDupl, Instant.EPOCH, now.plusSeconds(60), 3);
        assertEquals(1, fieldStore.fieldScopedCalls.size());
        assertEquals(expectedCap3 + 1, fieldStore.fieldScopedCalls.get(0).maxRows());
        assertEquals(3, duplRes.passes().size());
        assertTrue("Hitting adjMaxRows cap must set preTruncatedCount >= 1 even when distinct obsIds <= limit",
                duplRes.preTruncatedCount() >= 1);

        // 4. Exact tie (combinedHotMatches == cappedLimit == 1): passes maxRows=1 to field-scoped pushdown!
        fieldStore.fieldScopedCalls.clear();
        var swTie = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "TIEB", "TIEB", VehicleIncidentAggregator.MatchMode.STARTS_WITH, "", false, List.of());
        var tieRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                swTie, Instant.EPOCH, now.plusSeconds(60), 1);
        assertEquals(1, tieRes.passes().size());
        assertEquals(hotTie, tieRes.passes().get(0).occupancyObsId());
        assertTrue("Older TIEB adjudication must set preTruncatedCount >= 1", tieRes.preTruncatedCount() >= 1);
        assertEquals("Exact tie must issue 1 field-scoped probe with maxRows=1",
                1, fieldStore.fieldScopedCalls.size());
        assertEquals(0, fieldStore.resultTextCalls.size());
        assertEquals("vehicleId", fieldStore.fieldScopedCalls.get(0).jsonFieldName());
        assertEquals("TIEB", fieldStore.fieldScopedCalls.get(0).normalizedAlnumToken());
        assertTrue(fieldStore.fieldScopedCalls.get(0).orderedNewestFirst());
        assertEquals(1, fieldStore.fieldScopedCalls.get(0).maxRows());

        // 4b. Exact tie where newest pre-hot row is a substring-only false positive for STARTS_WITH:
        //     limit=1 probe sees false positive, falls back to ONE single field-scoped scan (maxRows=0),
        //     NOT 4 multi-chunk scans, and finds the genuine older match!
        fieldStore.fieldScopedCalls.clear();
        var swTieFp = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "TIEF", "TIEF", VehicleIncidentAggregator.MatchMode.STARTS_WITH, "", false, List.of());
        var tieFpRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                swTieFp, Instant.EPOCH, now.plusSeconds(60), 1);
        assertEquals(1, tieFpRes.passes().size());
        assertEquals(hotTieFp, tieFpRes.passes().get(0).occupancyObsId());
        assertTrue("Genuine older TIEF match past substring false positive must set preTruncatedCount >= 1",
                tieFpRes.preTruncatedCount() >= 1);
        assertEquals("False-positive probe must run limit=1 probe + 1 single field-scoped scan (2 calls total)",
                2, fieldStore.fieldScopedCalls.size());
        assertEquals(1, fieldStore.fieldScopedCalls.get(0).maxRows());
        assertEquals(0, fieldStore.fieldScopedCalls.get(1).maxRows());
        assertEquals(0, fieldStore.resultTextCalls.size());

        // 5. Combined hot matches > cappedLimit (2 hot OLU0 > limit=1): 0 pre-hot adj calls!
        fieldStore.fieldScopedCalls.clear();
        var hotOnlyRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                swOlu, Instant.EPOCH, now.plusSeconds(60), 1);
        assertEquals(1, hotOnlyRes.passes().size());
        assertEquals(hotOlu1, hotOnlyRes.passes().get(0).occupancyObsId());
        assertTrue(hotOnlyRes.preTruncatedCount() >= 1);
        assertEquals("Hot-satisfied query must issue 0 field-scoped pre-hot calls",
                0, fieldStore.fieldScopedCalls.size());
        assertEquals(0, fieldStore.resultTextCalls.size());

        // 6. EQUALS pre-hot search passes maxRows=0 to field-scoped pushdown (0 result-text calls)!
        fieldStore.fieldScopedCalls.clear();
        var eqSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "OLU00000105", "OLU00000105", VehicleIncidentAggregator.MatchMode.EQUALS, "", false, List.of());
        var eqRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, combinedDb, "primary-gate-node", "Primary Gate",
                eqSpec, Instant.EPOCH, now.plusSeconds(60), 5);
        assertEquals(1, eqRes.passes().size());
        assertEquals(preHotOluIds.get(5), eqRes.passes().get(0).occupancyObsId());
        assertEquals(1, fieldStore.fieldScopedCalls.size());
        assertEquals(0, fieldStore.resultTextCalls.size());
        assertEquals("vehicleId", fieldStore.fieldScopedCalls.get(0).jsonFieldName());
        assertEquals("OLU00000105", fieldStore.fieldScopedCalls.get(0).normalizedAlnumToken());
        assertTrue(fieldStore.fieldScopedCalls.get(0).orderedNewestFirst());
        assertEquals("EQUALS must pass maxRows=0", 0, fieldStore.fieldScopedCalls.get(0).maxRows());
    }

    private static IObsSystemDatabase wrapDbWithCqlAwareOcrSelect(
            IObsSystemDatabase baseDb,
            List<org.sensorhub.api.datastore.obs.ObsFilter> recordedColdSelects
    ) {
        org.sensorhub.api.datastore.obs.IObsStore realObsStore = baseDb.getObservationStore();
        org.sensorhub.api.datastore.obs.IObsStore cqlObsStore =
                (org.sensorhub.api.datastore.obs.IObsStore) java.lang.reflect.Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.obs.IObsStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.obs.IObsStore.class},
                        (proxy, method, args) -> {
                            if ("select".equals(method.getName())
                                    && args != null && args.length == 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f
                                    && f.getInternalIDs() == null) {
                                recordedColdSelects.add(f);
                                if (f.getCQLFilter() != null) {
                                    // Emulate PostGIS/Parquet CQL pushdown before applying filter.getLimit()
                                    org.geotools.api.filter.Filter cqlFilter = f.getCQLFilter();
                                    org.sensorhub.api.datastore.obs.ObsFilter unbounded =
                                            org.sensorhub.api.datastore.obs.ObsFilter.Builder.from(f)
                                                    .withLimit(Long.MAX_VALUE)
                                                    .build();
                                    java.util.stream.Stream<org.sensorhub.api.data.IObsData> raw = realObsStore.select(unbounded);
                                    java.util.stream.Stream<org.sensorhub.api.data.IObsData> filtered = raw.filter(obs -> {
                                        if (obs == null || obs.getResult() == null) {
                                            return false;
                                        }
                                        try {
                                            VehicleOcrResult ocr = VehicleOcrResult.toVehicleOcrResult(obs.getResult());
                                            String norm = VehicleIncidentAggregator.normalizeVehicleId(
                                                    ocr.getNormalizedValue() != null && !ocr.getNormalizedValue().isBlank()
                                                            ? ocr.getNormalizedValue()
                                                            : ocr.getValue());
                                            if (cqlFilter instanceof org.geotools.api.filter.PropertyIsLike like) {
                                                String pattern = like.getLiteral();
                                                if (pattern == null) {
                                                    return false;
                                                }
                                                if (pattern.startsWith("%") && pattern.endsWith("%") && pattern.length() >= 2) {
                                                    return norm.contains(pattern.substring(1, pattern.length() - 1));
                                                }
                                                if (pattern.endsWith("%")) {
                                                    return norm.startsWith(pattern.substring(0, pattern.length() - 1));
                                                }
                                                return norm.equals(pattern);
                                            }
                                            if (cqlFilter instanceof org.geotools.api.filter.PropertyIsEqualTo eq) {
                                                Object lit = eq.getExpression2() != null ? eq.getExpression2().evaluate(null) : null;
                                                return lit != null && norm.equals(lit.toString());
                                            }
                                            return true;
                                        } catch (Exception ignored) {
                                            return false;
                                        }
                                    });
                                    return f.getLimit() < Long.MAX_VALUE ? filtered.limit(f.getLimit()) : filtered;
                                }
                            }
                            return method.invoke(realObsStore, args);
                        });
        return (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> "getObservationStore".equals(method.getName())
                        ? cqlObsStore
                        : method.invoke(baseDb, args));
    }

    private static IObsSystemDatabase stubCommandStatusOnlyDb(
            int dbNum,
            org.sensorhub.api.datastore.command.ICommandStatusStore cmdStatusStore
    ) {
        org.sensorhub.api.datastore.command.ICommandStore cmdStore =
                (org.sensorhub.api.datastore.command.ICommandStore) java.lang.reflect.Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.command.ICommandStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.command.ICommandStore.class},
                        (proxy, method, args) -> "getStatusReports".equals(method.getName()) ? cmdStatusStore : null);
        return (IObsSystemDatabase) java.lang.reflect.Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getDatabaseNum" -> dbNum;
                    case "getCommandStore" -> cmdStore;
                    case "getCommandStatusStore" -> cmdStatusStore;
                    default -> null;
                });
    }

    private static org.sensorhub.api.database.IDatabaseRegistry mockCommandDbRegistry(
            List<IObsSystemDatabase> obsDbs,
            org.sensorhub.impl.database.registry.FederatedDatabase fedDb
    ) {
        Map<Integer, IObsSystemDatabase> byNum = new java.util.LinkedHashMap<>();
        for (IObsSystemDatabase d : obsDbs) {
            if (d != null && d.getDatabaseNum() != null) {
                byNum.put(d.getDatabaseNum(), d);
            }
        }
        return (org.sensorhub.api.database.IDatabaseRegistry) java.lang.reflect.Proxy.newProxyInstance(
                org.sensorhub.api.database.IDatabaseRegistry.class.getClassLoader(),
                new Class<?>[]{org.sensorhub.api.database.IDatabaseRegistry.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getObsSystemDatabases" -> obsDbs;
                    case "getObsDatabaseByNum" -> byNum.get((Integer) args[0]);
                    case "getFederatedDatabase" -> fedDb;
                    default -> null;
                });
    }

    private String addSimpleOccupancyAndOcr(
            BigId occDs,
            BigId ocrDs,
            DataComponent ocrStruct,
            int occCount,
            Instant start,
            String containerCode
    ) {
        Instant end = start.plusSeconds(5);
        Occupancy occ = new Occupancy.Builder()
                .samplingTime(end.getEpochSecond())
                .occupancyCount(occCount)
                .startTime(start.getEpochSecond())
                .endTime(end.getEpochSecond())
                .gammaAlarm(true)
                .maxGammaCount(1900)
                .build();
        BigId occBigId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDs)
                .withPhenomenonTime(start)
                .withResultTime(end)
                .withResult(Occupancy.fromOccupancy(occ))
                .build());
        String encodedObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(occBigId);

        VehicleOcrResult ocr = new VehicleOcrResult.Builder()
                .sampleTime(end)
                .occupancyObsId(encodedObsId)
                .idType(VehicleOcrResult.ID_TYPE_CONTAINER)
                .value(containerCode)
                .normalizedValue(containerCode)
                .checksumValid(true)
                .confidence(0.95f)
                .readCount(3)
                .cameraUid("urn:osh:sensor:cam-test")
                .frameTime(start.plusSeconds(2))
                .evidenceImagePath("ocr/" + occCount + ".jpg")
                .build();
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(ocrDs)
                .withPhenomenonTime(end)
                .withResultTime(end)
                .withResult(VehicleOcrResult.createDataBlock(ocrStruct, ocr))
                .build());
        return encodedObsId;
    }

    private static DataBlock buildRs350SpectrumBlock(
            DataComponent struct,
            Instant ts,
            int linLen,
            int cmpLen,
            double gammaGross,
            double neutronGross,
            double doseRate
    ) {
        DataComponent copy = struct.copy();
        DataBlock block = copy.createDataBlock();
        block.updateAtomCount();
        copy.setData(block);
        int idx = 0;
        block.setLongValue(idx++, ts.getEpochSecond());
        block.setDoubleValue(idx++, 1.0);
        block.setIntValue(idx++, linLen);
        ((org.vast.data.DataArrayImpl) copy.getComponent("linearSpectrum")).updateSize();
        block.updateAtomCount();
        for (int i = 0; i < linLen; i++) {
            block.setDoubleValue(idx++, 10.0 + i);
        }
        block.setIntValue(idx++, cmpLen);
        ((org.vast.data.DataArrayImpl) copy.getComponent("compressedSpectrum")).updateSize();
        block.updateAtomCount();
        for (int i = 0; i < cmpLen; i++) {
            block.setDoubleValue(idx++, 5.0 + i);
        }
        block.setDoubleValue(idx++, gammaGross);
        block.setDoubleValue(idx++, neutronGross);
        block.setDoubleValue(idx, doseRate);
        return block;
    }

    private void recordCompletedAdjudication(
            BigId cmdStreamId,
            AdjudicationControl adjControl,
            Method createResultMethod,
            Adjudication adj,
            String sender,
            Instant reportTime
    ) throws Exception {
        recordCompletedAdjudicationWithKey(cmdStreamId, adjControl, createResultMethod, adj, sender, reportTime);
    }

    private BigId recordCompletedAdjudicationWithKey(
            BigId cmdStreamId,
            AdjudicationControl adjControl,
            Method createResultMethod,
            Adjudication adj,
            String sender,
            Instant reportTime
    ) throws Exception {
        BigId cmdKey = db.getCommandStore().add(new CommandData.Builder()
                .withCommandStream(cmdStreamId)
                .withIssueTime(reportTime.minusSeconds(2))
                .withSender(sender)
                .withParams(Adjudication.fromAdjudication(adj))
                .build());
        DataBlock resBlock = (DataBlock) createResultMethod.invoke(adjControl, adj, sender);
        db.getCommandStatusStore().add(new CommandStatus.Builder()
                .withCommand(cmdKey)
                .withReportTime(reportTime)
                .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                .withResult(CommandResult.withData(resBlock))
                .build());
        return cmdKey;
    }

    private String submitReport(
            DataComponent cmdDesc,
            int cmdId,
            ReportCmdType type,
            Instant start,
            Instant end,
            String spec
    ) throws Exception {
        DataBlock block = cmdDesc.createDataBlock();
        block.setStringValue(0, type.name());
        block.setTimeStamp(1, start);
        block.setTimeStamp(2, end);
        block.setStringValue(3, spec);
        block.setStringValue(4, EventReportType.NONE.name());
        ICommandStatus res = reportControl.submitCommand(new CommandData(cmdId, block)).get();
        assertEquals(ICommandStatus.CommandStatusCode.ACCEPTED, res.getStatusCode());
        return res.getResult().getInlineRecords().stream().findFirst().orElseThrow().getStringValue();
    }

    private InputStream readReportObject(String resPath) throws Exception {
        String key = resPath.startsWith("reports/") ? resPath.substring("reports/".length()) : resPath;
        return oscarModule.getBucketService().getBucketStore().getObject("reports", key);
    }

    private static String basicAuth() {
        String raw = USER + ":" + PASSWORD;
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
