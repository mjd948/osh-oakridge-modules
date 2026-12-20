package com.botts.impl.service.oscar.mobile;

import com.botts.impl.sensor.phone.PhonePushSensor;
import com.botts.impl.service.bucket.BucketService;
import com.botts.impl.service.bucket.BucketServiceConfig;
import com.botts.impl.service.oscar.Descriptor;
import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.siteinfo.SiteDiagramConfig;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.config.PhoneRPMConfig;
import com.botts.impl.system.lane.mobile.MobileDetectorDescriptor;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.service.IHttpServer;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.database.system.SystemDriverDatabaseConfig;
import org.sensorhub.impl.database.system.SystemDriverDatabaseDescriptor;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseConfig;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseDescriptor;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.security.BasicSecurityRealmConfig;
import org.sensorhub.impl.service.HttpServer;
import org.sensorhub.impl.service.HttpServerConfig;
import org.sensorhub.impl.service.consys.ConSysApiServiceConfig;
import org.sensorhub.impl.service.consys.ConSysApiServiceDescriptor;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.sensorhub.impl.utils.rad.output.N42Output;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

/**
 * The phone upload endpoint end to end, in one process: a security realm with a phone account
 * limited to the {@code mobile} bucket, the HTTP server, bucket service, Connected Systems API,
 * an H2 database, the OSCAR service (which registers {@link MobileIngestHandler}) and two phone
 * lanes. Requests go over HTTP as the phone sends them.
 */
public class MobileIngestIntegrationTests {

    private static final String PHONE_USER = "mike-phone";
    private static final String OTHER_USER = "spare-phone";
    private static final String FIXTURE = "/phone/phone-d3s-alarm-4096.n42";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private SensorHub hub;
    private ModuleRegistry registry;
    private IHttpServer<?> httpServer;
    private String bucketsUrl;
    private BucketService bucketService;
    private MobileDetectorSystem lane;
    private MobileDetectorSystem webIdLane;
    private PhonePushSensor phone;
    private final HttpClient client = HttpClient.newHttpClient();

    @Before
    public void setUp() throws Exception {
        hub = new SensorHub();
        hub.start();
        registry = hub.getModuleRegistry();

        BasicSecurityRealmConfig realm = new BasicSecurityRealmConfig();
        realm.id = UUID.randomUUID().toString();
        realm.autoStart = true;
        realm.roles.add(role("admin", "*"));
        realm.roles.add(role("mobile-ingest", "bucketservice[*]/create/mobile", "bucketservice[*]/get/mobile"));
        realm.users.add(user("admin", "admin"));
        realm.users.add(user(PHONE_USER, "mobile-ingest"));
        realm.users.add(user(OTHER_USER, "mobile-ingest"));
        assertTrue(registry.loadModule(realm).waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        HttpServerConfig http = new HttpServerConfig();
        http.id = UUID.randomUUID().toString();
        http.autoStart = true;
        http.httpPort = freePort();
        http.authMethod = HttpServerConfig.AuthMethod.BASIC;
        httpServer = (HttpServer) registry.loadModule(http);
        assertTrue(httpServer.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        var dbConfig = (SystemDriverDatabaseConfig) registry.createModuleConfig(new SystemDriverDatabaseDescriptor());
        var mv = (MVObsSystemDatabaseConfig) registry.createModuleConfig(new MVObsSystemDatabaseDescriptor());
        mv.storagePath = tmp.newFile("mobile.dat").getAbsolutePath();
        dbConfig.dbConfig = mv;
        dbConfig.systemUIDs = Set.of("*");
        dbConfig.databaseNum = 2;
        dbConfig.autoStart = true;
        assertTrue(registry.loadModule(dbConfig).waitForState(ModuleEvent.ModuleState.STARTED, 10_000));

        BucketServiceConfig buckets = (BucketServiceConfig) registry.createModuleConfig(new com.botts.impl.service.bucket.Descriptor());
        buckets.autoStart = true;
        buckets.fileStoreRootDir = tmp.newFolder("buckets").getAbsolutePath();
        buckets.initialBuckets = List.of("webid-uploads");
        buckets.security.requireAuth = true;
        buckets.security.enableAccessControl = true;
        bucketService = (BucketService) registry.loadModule(buckets);
        assertTrue(bucketService.waitForState(ModuleEvent.ModuleState.STARTED, 10_000));
        bucketsUrl = httpServer.getPublicEndpointUrl(buckets.endPoint);

        ConSysApiServiceConfig consys = (ConSysApiServiceConfig) registry.createModuleConfig(new ConSysApiServiceDescriptor());
        consys.autoStart = true;
        consys.security.requireAuth = true;
        consys.security.enableAccessControl = true;
        assertTrue(registry.loadModule(consys).waitForState(ModuleEvent.ModuleState.STARTED, 10_000));

        OSCARServiceConfig oscar = (OSCARServiceConfig) registry.createModuleConfig(new Descriptor());
        oscar.autoStart = true;
        oscar.siteDiagramConfig = new SiteDiagramConfig();
        oscar.nodeId = "test-node-id";
        oscar.webIdApiRoot = "http://127.0.0.1:9/api/v1"; // nothing listens: Web-ID is unreachable
        OSCARServiceModule oscarModule = (OSCARServiceModule) registry.loadModule(oscar);
        assertTrue(oscarModule.waitForState(ModuleEvent.ModuleState.STARTED, 15_000));

        lane = startPhoneLane("mike-phone", "Mike phone", PHONE_USER, false);
        startPhoneLane("spare-phone", "Spare phone", OTHER_USER, false);
        webIdLane = startPhoneLane("webid-phone", "Web-ID phone", PHONE_USER, true);
        phone = phoneOf(lane);
        waitFor("phone datastreams registered", () -> dataStreams(phone.getUniqueIdentifier(), "occupancy") == 1);
    }

    @After
    public void tearDown() {
        if (hub != null)
            hub.stop();
    }

    // ----------------------------------------------------------------- live

    @Test
    public void liveUploadsCreateObservationsAndRetriesAreDropped() throws Exception {
        Instant t = Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(5);
        String body = liveBody(t);

        HttpResponse<String> first = send(PHONE_USER, "POST", "/mobile/mike-phone/live", "application/json", body.getBytes(StandardCharsets.UTF_8));
        assertEquals(first.body(), 200, first.statusCode());
        JsonObject reply = json(first);
        assertEquals(3, reply.get("accepted").getAsInt());
        assertEquals(0, reply.get("dropped").getAsInt());
        assertEquals("urn:osh:system:lane:mike-phone", reply.get("laneUid").getAsString());
        assertNotNull(Instant.parse(reply.get("serverTime").getAsString()));

        JsonObject retry = json(send(PHONE_USER, "POST", "/mobile/mike-phone/live", "application/json", body.getBytes(StandardCharsets.UTF_8)));
        assertEquals(0, retry.get("accepted").getAsInt());
        assertEquals(3, retry.get("dropped").getAsInt());

        waitFor("gamma observations stored", () -> observations(phone.getUniqueIdentifier(), "gammaCounts") == 3);
        waitFor("a fix stored", () -> observations(phone.getUniqueIdentifier(), "location") == 1);

        JsonObject status = json(send(PHONE_USER, "GET", "/mobile/mike-phone", null, null));
        assertEquals("urn:osh:system:lane:mike-phone", status.get("laneUid").getAsString());
        assertTrue(status.get("started").getAsBoolean());
        assertTrue(status.get("connected").getAsBoolean());

        // the WebID handler's query parameters do not steal a mobile request
        HttpResponse<String> withWebIdParams = send(PHONE_USER, "POST",
                "/mobile/mike-phone/live?webIdEnabled=true&laneUid=x&occupancyObsId=y", "application/json",
                liveBody(t.plusSeconds(3)).getBytes(StandardCharsets.UTF_8));
        assertEquals(200, withWebIdParams.statusCode());
        assertEquals(3, json(withWebIdParams).get("accepted").getAsInt());

        assertEquals(400, send(PHONE_USER, "POST", "/mobile/mike-phone/live", "application/json",
                "{\"v\":9,\"samples\":[]}".getBytes(StandardCharsets.UTF_8)).statusCode());
        byte[] huge = new byte[MobileIngestHandler.MAX_LIVE_BYTES + 1];
        assertEquals(413, send(PHONE_USER, "POST", "/mobile/mike-phone/live", "application/json", huge).statusCode());
    }

    // ----------------------------------------------------------------- events

    @Test
    public void anEventBecomesAnOccupancyWithItsSpectrumAndRetriesAreIdempotent() throws Exception {
        byte[] n42 = fixture();
        String eventId = "20261126T120005Z-3f2a";
        String event = eventJson(eventId, "912.4");

        HttpResponse<String> first = postEvent(PHONE_USER, "mike-phone", event, eventId, n42);
        assertEquals(first.body(), 201, first.statusCode());
        JsonObject reply = json(first);
        assertEquals("linked", reply.get("status").getAsString());
        assertEquals("urn:osh:system:lane:mike-phone", reply.get("laneUid").getAsString());
        assertEquals("attached", reply.get("n42").getAsString());
        assertEquals("off", reply.get("webId").getAsString());
        String obsId = reply.get("occupancyObsId").getAsString();
        assertFalse(obsId.isBlank());

        // the occupancy, at the alarm position
        IObsSystemDatabase db = hub.getSystemDriverRegistry().getDatabase(phone.getUniqueIdentifier());
        var stored = db.getObservationStore().get(hub.getIdEncoders().getObsIdEncoder().decodeID(obsId));
        assertNotNull(stored);
        OccupancyExtended occ = OccupancyExtended.toOccupancy(stored.getResult());
        assertTrue(occ.hasGammaAlarm());
        assertEquals(35.9311, occ.getLatitude(), 1e-9);
        assertEquals(-84.3107, occ.getLongitude(), 1e-9);

        // the n42Report carries the same occupancy ID, one foreground and one background
        N42Output<?> n42Output = ((LaneSystem) lane).getN42Output();
        var latest = n42Output.getLatestRecord();
        assertEquals(obsId, latest.getStringValue(2));
        assertEquals("one foreground", 1, latest.getIntValue(3));
        waitFor("n42Report stored", () -> observations(lane.getUniqueIdentifier(), N42Output.SENSOR_OUTPUT_NAME) == 1);

        // the raw file is kept in the bucket
        assertTrue(Files.exists(bucketRoot().resolve("mobile/mike-phone/events/" + eventId + ".n42")));

        // a retry of the same event: 200 and the same body, nothing inserted again
        HttpResponse<String> retry = postEvent(PHONE_USER, "mike-phone", event, eventId, n42);
        assertEquals(200, retry.statusCode());
        assertEquals(reply, json(retry));
        assertEquals(1, observations(phone.getUniqueIdentifier(), "occupancy"));

        // the same ID with different content is refused
        HttpResponse<String> conflict = postEvent(PHONE_USER, "mike-phone", eventJson(eventId, "999.0"), eventId, n42);
        assertEquals(409, conflict.statusCode());
        assertEquals("conflict", json(conflict).get("status").getAsString());

        // the node's record of it
        JsonObject record = json(send(PHONE_USER, "GET", "/mobile/mike-phone/event/" + eventId, null, null));
        assertEquals("linked", record.get("status").getAsString());
        assertEquals(obsId, record.get("occupancyObsId").getAsString());
        assertEquals(404, send(PHONE_USER, "GET", "/mobile/mike-phone/event/20261126T000000Z-0000", null, null).statusCode());
    }

    @Test
    public void aCounterEventHasNoSpectrum() throws Exception {
        String eventId = "20261126T130000Z-0001";
        String event = "{\"v\":1,\"eventId\":\"" + eventId + "\",\"startTime\":\"2026-11-26T13:00:00.000Z\","
                + "\"endTime\":\"2026-11-26T13:00:09.000Z\",\"alarmKind\":\"NEUTRON\",\"alarmLevel\":4,"
                + "\"maxGammaCps\":null,\"nuclides\":[],\"webId\":{\"enabled\":false,\"drf\":null}}";
        HttpResponse<String> reply = postEvent(PHONE_USER, "mike-phone", event, eventId, null);
        assertEquals(reply.body(), 201, reply.statusCode());
        assertEquals("none", json(reply).get("n42").getAsString());

        var db = hub.getSystemDriverRegistry().getDatabase(phone.getUniqueIdentifier());
        var occ = OccupancyExtended.toOccupancy(db.getObservationStore()
                .get(hub.getIdEncoders().getObsIdEncoder().decodeID(json(reply).get("occupancyObsId").getAsString())).getResult());
        assertTrue(occ.hasNeutronAlarm());
        assertEquals("Neutron", occ.getAlarmCategory());
        assertFalse("no position known", occ.hasLocation());
    }

    @Test
    public void aRetryAfterACrashResumesWithoutASecondOccupancy() throws Exception {
        String eventId = "20261126T120005Z-3f2a";
        String event = eventJson(eventId, "912.4");
        // the first try stored the occupancy, then died before the ledger recorded it
        String inserted = phone.insertOccupancy(com.botts.impl.sensor.phone.PhoneEvent.parse(event));
        var entry = new MobileEventLedger.Entry();
        entry.eventId = eventId;
        entry.laneKey = "mike-phone";
        entry.contentHash = com.botts.impl.sensor.phone.PhoneEvent.parse(event).contentHash();
        entry.status = MobileEventLedger.STATUS_RECEIVED;
        new MobileEventLedger(bucketService.getBucketStore()).put(entry);

        HttpResponse<String> retry = postEvent(PHONE_USER, "mike-phone", event, eventId, fixture());
        assertEquals(retry.body(), 201, retry.statusCode());
        assertEquals(inserted, json(retry).get("occupancyObsId").getAsString());
        assertEquals(1, observations(phone.getUniqueIdentifier(), "occupancy"));
    }

    @Test
    public void autoWebIdRunsOffTheRequestAndStillAttachesTheSpectrum() throws Exception {
        String eventId = "20261126T150000Z-0bee";
        HttpResponse<String> reply = postEvent(PHONE_USER, "webid-phone", eventJson(eventId, "912.4"), eventId, fixture());
        assertEquals(reply.body(), 201, reply.statusCode());
        assertEquals("queued", json(reply).get("n42").getAsString());
        assertEquals("queued", json(reply).get("webId").getAsString());
        String obsId = json(reply).get("occupancyObsId").getAsString();

        waitFor("Web-ID finished", () -> {
            try {
                var record = json(send(PHONE_USER, "GET", "/mobile/webid-phone/event/" + eventId, null, null));
                return !"queued".equals(record.get("webId").getAsString());
            } catch (Exception e) {
                return false;
            }
        });
        var record = json(send(PHONE_USER, "GET", "/mobile/webid-phone/event/" + eventId, null, null));
        assertEquals("Web-ID is unreachable here", "failed", record.get("webId").getAsString());
        assertEquals("attached", record.get("n42").getAsString());
        assertEquals("the retry body stays the first reply", json(reply), record.getAsJsonObject("reply"));
        assertEquals(obsId, ((LaneSystem) webIdLane).getN42Output().getLatestRecord().getStringValue(2));
    }

    // ----------------------------------------------------------------- permissions

    @Test
    public void aPhoneAccountReachesOnlyItsOwnLane() throws Exception {
        byte[] live = liveBody(Instant.now().minusSeconds(2)).getBytes(StandardCharsets.UTF_8);

        assertEquals("another phone's lane", 403, send(PHONE_USER, "GET", "/mobile/spare-phone", null, null).statusCode());
        assertEquals("another phone's lane", 403,
                send(PHONE_USER, "POST", "/mobile/spare-phone/live", "application/json", live).statusCode());
        assertEquals("another bucket", 403,
                send(PHONE_USER, "POST", "/webid-uploads", "text/plain", "x".getBytes(StandardCharsets.UTF_8)).statusCode());
        assertEquals("another bucket", 403, send(PHONE_USER, "GET", "/webid-uploads/x.n42", null, null).statusCode());
        assertEquals("no listing of the mobile bucket", 403, send(PHONE_USER, "GET", "/mobile", null, null).statusCode());

        HttpResponse<String> api = client.send(HttpRequest.newBuilder(URI.create(httpServer.getPublicEndpointUrl("/api/systems")))
                .header("Authorization", basic(PHONE_USER)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals("the Connected Systems API", 403, api.statusCode());

        assertEquals("no such lane", 404, send(PHONE_USER, "GET", "/mobile/nobody", null, null).statusCode());
        HttpResponse<String> anonymous = client.send(HttpRequest.newBuilder(URI.create(bucketsUrl + "/mobile/mike-phone"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(401, anonymous.statusCode());
        assertEquals(200, send(OTHER_USER, "GET", "/mobile/spare-phone", null, null).statusCode());
    }

    @Test
    public void hardenedBoundsRejectDeleteClientWebIdOverrideOversizedAndNestedEventAndCrossSitePost() throws Exception {
        // DELETE on mobile bucket uploads must be rejected (405) even for admin
        HttpResponse<String> del = client.send(HttpRequest.newBuilder(URI.create(bucketsUrl + "/mobile/mike-phone/events/foo.json"))
                .header("Authorization", basic("admin"))
                .DELETE().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(405, del.statusCode());

        // Client webId.enabled=true must NOT override lane autoWebId=false
        String eventId = "20261126T160000Z-0c01";
        String clientWebIdJson = eventJson(eventId, "612.0").replace("\"enabled\":false", "\"enabled\":true");
        HttpResponse<String> reply = postEvent(PHONE_USER, "mike-phone", clientWebIdJson, eventId, fixture());
        assertEquals(reply.body(), 201, reply.statusCode());
        assertEquals("off", json(reply).get("webId").getAsString());
        assertEquals("attached", json(reply).get("n42").getAsString());

        // Oversized event JSON (> 64 KiB) rejected with 413
        String bigPad = "x".repeat(70 * 1024);
        String bigJson = "{\"v\":1,\"eventId\":\"20261126T160500Z-0c02\",\"startTime\":\"2026-11-26T16:05:00Z\",\"endTime\":\"2026-11-26T16:05:10Z\",\"alarmKind\":\"GAMMA\",\"pad\":\"" + bigPad + "\"}";
        HttpResponse<String> tooBig = postEvent(PHONE_USER, "mike-phone", bigJson, null, null);
        assertEquals(413, tooBig.statusCode());

        // Deeply nested event JSON (> 16 levels) rejected with 400
        String nested = "{\"a\":".repeat(20) + "1" + "}".repeat(20);
        String deepJson = "{\"v\":1,\"eventId\":\"20261126T160600Z-0c03\",\"startTime\":\"2026-11-26T16:06:00Z\",\"endTime\":\"2026-11-26T16:06:10Z\",\"alarmKind\":\"GAMMA\",\"extra\":" + nested + "}";
        HttpResponse<String> tooDeep = postEvent(PHONE_USER, "mike-phone", deepJson, null, null);
        assertEquals(400, tooDeep.statusCode());

        // Cross-site browser POST rejected with 403
        byte[] live = liveBody(Instant.now().minusSeconds(1)).getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> crossSite = client.send(HttpRequest.newBuilder(URI.create(bucketsUrl + "/mobile/mike-phone/live"))
                .header("Authorization", basic(PHONE_USER))
                .header("Content-Type", "application/json")
                .header("Sec-Fetch-Site", "cross-site")
                .POST(HttpRequest.BodyPublishers.ofByteArray(live)).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, crossSite.statusCode());
    }

    @Test
    public void failClosedUnpairedLaneAndXxePrePersistRejectionAndRateLimit429() throws Exception {
        // 1. Fail-closed unpaired lane (empty allowedUsers -> 403 even for mobile-ingest and admin Basic users)
        startPhoneLane("unpaired-phone", "Unpaired", null, false);
        assertEquals("unpaired lane rejects mobile-ingest user", 403,
                send(PHONE_USER, "GET", "/mobile/unpaired-phone", null, null).statusCode());
        assertEquals("unpaired lane rejects admin Basic user without bound token", 403,
                send("admin", "GET", "/mobile/unpaired-phone", null, null).statusCode());

        // 2. XXE N42 payload rejected with 400 BEFORE persisting any file or occupancy
        String xxeEventId = "20261126T170000Z-xxe1";
        byte[] xxeN42 = ("<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>\n"
                + "<RadInstrumentData><Remark>&xxe;</Remark></RadInstrumentData>").getBytes(StandardCharsets.UTF_8);
        long obsBefore = observations(phone.getUniqueIdentifier(), "occupancy");
        HttpResponse<String> xxeReply = postEvent(PHONE_USER, "mike-phone", eventJson(xxeEventId, "700.0"), xxeEventId, xxeN42);
        assertEquals("XXE N42 must be rejected with 400", 400, xxeReply.statusCode());
        assertFalse("XXE N42 must NOT be written to disk",
                Files.exists(bucketRoot().resolve("mobile/mike-phone/events/" + xxeEventId + ".n42")));
        assertFalse("XXE event JSON must NOT be written to ledger",
                Files.exists(bucketRoot().resolve("mobile/mike-phone/events/" + xxeEventId + ".json")));
        assertEquals("XXE event must NOT insert occupancy", obsBefore, observations(phone.getUniqueIdentifier(), "occupancy"));

        // 3. Burst beyond event limiter (burst=15) triggers 429 Too Many Requests + Retry-After header
        int saw429 = 0;
        String retryAfter = null;
        for (int i = 0; i < 18; i++) {
            String eid = String.format("20261126T1800%02dZ-r%03d", i, i);
            HttpResponse<String> resp = postEvent(PHONE_USER, "mike-phone",
                    "{\"v\":1,\"eventId\":\"" + eid + "\",\"startTime\":\"2026-11-26T18:00:00Z\","
                            + "\"endTime\":\"2026-11-26T18:00:05Z\",\"alarmKind\":\"GAMMA\"}",
                    null, null);
            if (resp.statusCode() == 429) {
                saw429++;
                retryAfter = resp.headers().firstValue("Retry-After").orElse(null);
                break;
            }
        }
        assertTrue("rapid event burst must hit 429 Too Many Requests", saw429 > 0);
        assertNotNull("429 response must include Retry-After header", retryAfter);
        assertTrue("Retry-After must be positive integer", Integer.parseInt(retryAfter.trim()) >= 1);
    }

    // ----------------------------------------------------------------- helpers

    private MobileDetectorSystem startPhoneLane(String uniqueId, String name, String allowedUser, boolean autoWebId) throws Exception {
        var config = (MobileDetectorConfig) registry.createModuleConfig(new MobileDetectorDescriptor());
        config.uniqueID = uniqueId;
        config.name = name;
        config.autoStart = true;
        PhoneRPMConfig detector = new PhoneRPMConfig();
        if (allowedUser != null && !allowedUser.isBlank()) {
            detector.allowedUsers.add(allowedUser);
        }
        detector.autoWebId = autoWebId;
        config.detectorConfig = detector;
        var system = (MobileDetectorSystem) registry.loadModule(config);
        assertTrue(system.waitForState(ModuleEvent.ModuleState.STARTED, 15_000));
        waitFor(name + " phone driver started", () -> {
            PhonePushSensor p = phoneOf(system);
            return p != null && p.isStarted();
        });
        return system;
    }

    private static PhonePushSensor phoneOf(MobileDetectorSystem system) {
        for (var member : system.getMembers().values())
            if (member instanceof PhonePushSensor p)
                return p;
        return null;
    }

    private DataStreamFilter streams(String systemUid, String output) {
        return new DataStreamFilter.Builder()
                .withSystems().withUniqueIDs(systemUid).done()
                .withOutputNames(output)
                .build();
    }

    private long dataStreams(String systemUid, String output) {
        IObsSystemDatabase db = hub.getSystemDriverRegistry().getDatabase(systemUid);
        return db.getDataStreamStore().countMatchingEntries(streams(systemUid, output));
    }

    private long observations(String systemUid, String output) {
        IObsSystemDatabase db = hub.getSystemDriverRegistry().getDatabase(systemUid);
        return db.getObservationStore().countMatchingEntries(
                new ObsFilter.Builder().withDataStreams(streams(systemUid, output)).build());
    }

    private static String liveBody(Instant t) {
        return "{\"v\":1,\"device\":{\"appVersion\":\"0.9.3\",\"batteryPct\":81},"
                + "\"detector\":{\"kind\":\"d3s\",\"manufacturer\":\"Kromek\",\"model\":\"D3S\",\"serial\":\"SGM900001\","
                + "\"firmware\":\"2.1\",\"batteryPct\":64,\"neutronCapable\":true,\"spectrum\":true,\"channels\":4096},"
                + "\"samples\":["
                + sampleJson(t, 150.0, false, true) + ","
                + sampleJson(t.plusSeconds(1), 900.0, true, false) + ","
                + sampleJson(t.plusSeconds(2), 140.0, false, false) + "]}";
    }

    private static String sampleJson(Instant t, double gCps, boolean alarm, boolean fix) {
        return "{\"t\":\"" + t + "\",\"gCps\":" + gCps + ",\"nCps\":0.2,\"doseUSvh\":0.08,"
                + "\"alarm\":{\"active\":" + alarm + ",\"kind\":\"" + (alarm ? "GAMMA" : "NONE") + "\",\"level\":null}"
                + (fix ? ",\"fix\":{\"lat\":35.9311,\"lon\":-84.3107,\"alt\":260.0,\"hAcc\":4.0,\"t\":\"" + t + "\"}" : "")
                + "}";
    }

    private static String eventJson(String eventId, String maxGamma) {
        return "{\"v\":1,\"eventId\":\"" + eventId + "\",\"startTime\":\"2026-11-26T12:00:05.000Z\","
                + "\"endTime\":\"2026-11-26T12:00:47.000Z\",\"alarmKind\":\"GAMMA\",\"alarmLevel\":null,"
                + "\"maxGammaCps\":" + maxGamma + ",\"maxNeutronCps\":0.5,\"neutronBackgroundCps\":0.117,\"maxDoseUSvh\":0.95,"
                + "\"peakSigma\":14.2,\"alarmFix\":{\"lat\":35.9311,\"lon\":-84.3107},\"model\":\"D3S\",\"serial\":\"SGM900001\","
                + "\"identification\":\"Cs-137\",\"nuclides\":[{\"name\":\"Cs-137\",\"category\":\"Industrial\",\"confidence\":90.0}],"
                + "\"webId\":{\"enabled\":false,\"drf\":\"Kromek-D3S\"}}";
    }

    /** The multipart body OSCAR-MIKE's OscarClient.multipart() writes. */
    private HttpResponse<String> postEvent(String user, String laneKey, String event, String eventId, byte[] n42) throws Exception {
        String boundary = "oscarmike-" + UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        line(out, "--" + boundary);
        line(out, "Content-Disposition: form-data; name=\"event\"");
        line(out, "Content-Type: application/json; charset=utf-8");
        line(out, "");
        line(out, event);
        if (n42 != null) {
            line(out, "--" + boundary);
            line(out, "Content-Disposition: form-data; name=\"foreground\"; filename=\"" + eventId + ".n42\"");
            line(out, "Content-Type: application/xml");
            line(out, "");
            out.write(n42);
            line(out, "");
        }
        line(out, "--" + boundary + "--");
        return send(user, "POST", "/mobile/" + laneKey + "/event", "multipart/form-data; boundary=" + boundary, out.toByteArray());
    }

    private static void line(ByteArrayOutputStream out, String s) {
        out.writeBytes((s + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> send(String user, String method, String path, String contentType, byte[] body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(bucketsUrl + path))
                .header("Authorization", basic(user))
                .header("Accept", "application/json");
        if (contentType != null)
            builder.header("Content-Type", contentType);
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject json(HttpResponse<String> response) {
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private Path bucketRoot() {
        return tmp.getRoot().toPath().resolve("buckets");
    }

    private static byte[] fixture() throws Exception {
        try (InputStream in = MobileIngestIntegrationTests.class.getResourceAsStream(FIXTURE)) {
            assertNotNull("missing " + FIXTURE, in);
            return in.readAllBytes();
        }
    }

    private static String basic(String user) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + user + "-pw").getBytes(StandardCharsets.UTF_8));
    }

    private static BasicSecurityRealmConfig.RoleConfig role(String id, String... allow) {
        var role = new BasicSecurityRealmConfig.RoleConfig();
        role.roleID = id;
        role.name = id;
        role.allow.addAll(List.of(allow));
        return role;
    }

    private static BasicSecurityRealmConfig.UserConfig user(String id, String role) {
        var user = new BasicSecurityRealmConfig.UserConfig();
        user.userID = id;
        user.name = id;
        user.password = id + "-pw";
        user.roles.add(role);
        return user;
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void waitFor(String what, BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline)
                fail("Timed out waiting for " + what);
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("interrupted");
            }
        }
    }
}
