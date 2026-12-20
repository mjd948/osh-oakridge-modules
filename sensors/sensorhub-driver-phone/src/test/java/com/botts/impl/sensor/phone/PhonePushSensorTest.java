package com.botts.impl.sensor.phone;

import net.opengis.swe.v20.DataComponent;
import net.opengis.swe.v20.DataRecord;
import net.opengis.swe.v20.Vector;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.data.ObsEvent;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.event.EventUtils;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.database.system.SystemDriverDatabaseConfig;
import org.sensorhub.impl.database.system.SystemDriverDatabaseDescriptor;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseConfig;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseDescriptor;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

/** The phone driver in a running hub with an H2 database, as a lane would run it. */
public class PhonePushSensorTest {

    static final Instant T0 = Instant.parse("2026-11-26T12:00:00Z");

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private SensorHub hub;
    private ModuleRegistry registry;
    private PhonePushSensor phone;
    private final AtomicLong now = new AtomicLong(T0.toEpochMilli());

    @Before
    public void setUp() throws Exception {
        hub = new SensorHub();
        hub.start();
        registry = hub.getModuleRegistry();

        var dbConfig = (SystemDriverDatabaseConfig) registry.createModuleConfig(new SystemDriverDatabaseDescriptor());
        var mv = (MVObsSystemDatabaseConfig) registry.createModuleConfig(new MVObsSystemDatabaseDescriptor());
        mv.storagePath = tmp.newFile("phone.dat").getAbsolutePath();
        dbConfig.dbConfig = mv;
        dbConfig.systemUIDs = Set.of("*");
        dbConfig.databaseNum = 2;
        dbConfig.autoStart = true;
        assertTrue(registry.loadModule(dbConfig).waitForState(ModuleEvent.ModuleState.STARTED, 10_000));

        PhonePushConfig config = new PhonePushConfig();
        config.id = UUID.randomUUID().toString();
        config.name = "Phone 1";
        config.moduleClass = PhonePushSensor.class.getCanonicalName();
        config.serialNumber = "phone-1";
        config.autoStart = true;
        phone = (PhonePushSensor) registry.loadModule(config);
        assertTrue(phone.waitForState(ModuleEvent.ModuleState.STARTED, 10_000));
        phone.setClock(now::get);
        waitFor("phone datastreams registered", () -> dataStreamCount("occupancy") == 1);
    }

    @After
    public void tearDown() {
        if (hub != null)
            hub.stop();
    }

    @Test
    public void uidAndOutputsFollowTheLaneConventions() {
        assertEquals("urn:osh:sensor:phone:phone-1", phone.getUniqueIdentifier());
        assertEquals("phone-1", phone.laneKey());
        assertEquals("phone-1", PhonePushSensor.laneKeyOf("urn:osh:system:lane:phone-1"));
        assertEquals(Set.of("gammaCounts", "neutronCounts", "location", "connectionStatus", "status",
                "dailyFile", "occupancy"), phone.getOutputs().keySet());
    }

    @Test
    public void schemasCarryTheDefinitionsTheViewerKeysOn() {
        DataRecord gamma = (DataRecord) phone.getOutputs().get("gammaCounts").getRecordDescription();
        assertEquals(RADHelper.DEF_ALARM, gamma.getComponent("alarmState").getDefinition());
        assertEquals(RADHelper.DEF_GAMMA, gamma.getComponent("gammaGrossCount").getDefinition());
        assertNotNull(gamma.getComponent("dose"));
        assertNotNull(gamma.getComponent("alarmLevel"));

        DataRecord neutron = (DataRecord) phone.getOutputs().get("neutronCounts").getRecordDescription();
        assertEquals(RADHelper.DEF_ALARM, neutron.getComponent("alarmState").getDefinition());
        assertEquals(RADHelper.DEF_NEUTRON, neutron.getComponent("neutronGrossCount").getDefinition());

        DataRecord location = (DataRecord) phone.getOutputs().get("location").getRecordDescription();
        assertEquals("location", location.getName());
        assertEquals(RADHelper.getRadUri("location-output"), location.getDefinition());
        assertNotNull(location.getComponent("samplingTime"));
        DataComponent lla = location.getComponent("sensorLocation");
        assertTrue(lla instanceof Vector);
        assertEquals(3, lla.getComponentCount());

        DataRecord status = (DataRecord) phone.getOutputs().get("connectionStatus").getRecordDescription();
        assertEquals(RADHelper.getRadUri("ConnectionStatus"), status.getComponent("isConnected").getDefinition());

        DataRecord daily = (DataRecord) phone.getOutputs().get("dailyFile").getRecordDescription();
        assertNotNull(daily.getComponent("isOccupied"));
        assertNotNull(daily.getComponent("occupancyStartTime"));
        assertNotNull(daily.getComponent("isAlarming"));

        DataComponent occupancy = phone.getOutputs().get("occupancy").getRecordDescription();
        assertEquals("occupancy", occupancy.getName());
        assertEquals(RADHelper.getRadUri("Occupancy"), occupancy.getDefinition());
        assertTrue(OccupancyExtended.isExtendedSchema(occupancy));
        assertNotNull(occupancy.getComponent(OccupancyExtended.LATITUDE_FIELD_NAME));
        assertNotNull(occupancy.getComponent(OccupancyExtended.LONGITUDE_FIELD_NAME));
    }

    @Test
    public void liveBatchesPublishAndRetriesAreDropped() throws Exception {
        PhoneLiveBatch batch = PhoneLiveBatch.parse(PhoneLiveBatchTest.PHONE_BODY);
        now.set(Instant.parse("2026-11-26T12:00:03Z").toEpochMilli());

        var first = phone.ingestLive(batch);
        assertEquals(3, first.accepted());
        assertEquals(0, first.dropped());
        assertTrue(phone.isConnected());

        var retry = phone.ingestLive(batch);
        assertEquals("a retried batch adds nothing", 0, retry.accepted());
        assertEquals(3, retry.dropped());

        var gamma = phone.getOutputs().get("gammaCounts").getLatestRecord();
        assertEquals("the last sample with a rate", "Alarm", gamma.getStringValue(1));
        assertEquals(910, gamma.getIntValue(2));

        var location = phone.getOutputs().get("location").getLatestRecord();
        assertEquals(35.9311, location.getDoubleValue(1), 1e-9);
        assertEquals(-84.3107, location.getDoubleValue(2), 1e-9);

        var daily = phone.getOutputs().get("dailyFile").getLatestRecord();
        assertTrue(daily.getBooleanValue(1));
        assertEquals("occupied since the first alarming sample",
                Instant.parse("2026-11-26T12:00:01Z").toEpochMilli() / 1000.0, daily.getDoubleValue(2), 1e-6);

        var phoneStatus = phone.getOutputs().get("status").getLatestRecord();
        assertEquals("D3S", phoneStatus.getStringValue(3));

        // a sample from far ahead of this node's clock is dropped
        var ahead = new PhoneLiveBatch(1, null, null, List.of(sample(Instant.ofEpochMilli(now.get()).plusSeconds(301), 5.0, false)));
        assertEquals(1, phone.ingestLive(ahead).dropped());

        waitFor("gamma observations stored", () -> obsCount("gammaCounts") == 2);
        waitFor("neutron observations stored", () -> obsCount("neutronCounts") == 2);
        waitFor("one fix stored", () -> obsCount("location") == 1);
    }

    @Test
    public void farFutureFixTimestampDoesNotPoisonLocationOrWedgeTracking() throws Exception {
        now.set(Instant.parse("2026-11-26T12:00:03Z").toEpochMilli());
        Instant t1 = Instant.parse("2026-11-26T12:00:01Z");
        var initialFix = new PhoneLiveBatch.Fix(35.9311, -84.3107, 250.0, 4.0, t1);
        assertEquals(1, phone.ingestLive(new PhoneLiveBatch(1, null, null,
                List.of(new PhoneLiveBatch.Sample(t1, 10.0, null, null, null, false, "NONE", null, initialFix)))).accepted());
        assertEquals(35.9311, phone.getOutputs().get("location").getLatestRecord().getDoubleValue(1), 1e-9);

        // Far-future fix.t (2099) must be ignored without latching lastFixMillis
        Instant t2 = Instant.parse("2026-11-26T12:00:02Z");
        var poisonedFix = new PhoneLiveBatch.Fix(10.0, 20.0, 0.0, 5.0, Instant.parse("2099-01-01T00:00:00Z"));
        assertEquals(1, phone.ingestLive(new PhoneLiveBatch(1, null, null,
                List.of(new PhoneLiveBatch.Sample(t2, 12.0, null, null, null, false, "NONE", null, poisonedFix)))).accepted());
        assertEquals(35.9311, phone.getOutputs().get("location").getLatestRecord().getDoubleValue(1), 1e-9);

        // Subsequent normal fix must still publish cleanly
        Instant t3 = Instant.parse("2026-11-26T12:00:03Z");
        var goodFix = new PhoneLiveBatch.Fix(35.9322, -84.3118, 250.0, 4.0, t3);
        assertEquals(1, phone.ingestLive(new PhoneLiveBatch(1, null, null,
                List.of(new PhoneLiveBatch.Sample(t3, 13.0, null, null, null, false, "NONE", null, goodFix)))).accepted());
        assertEquals(35.9322, phone.getOutputs().get("location").getLatestRecord().getDoubleValue(1), 1e-9);
    }

    @Test
    public void silenceShowsThePhoneOfflineWithoutFailingTheModule() {
        phone.ingestLive(new PhoneLiveBatch(1, null, null, List.of(sample(T0, 100.0, true))));
        assertTrue(phone.isConnected());

        now.addAndGet(29_000);
        phone.checkSilence();
        assertTrue(phone.isConnected());

        now.addAndGet(2_000);
        phone.checkSilence();
        assertFalse(phone.isConnected());
        assertFalse(phone.getOutputs().get("connectionStatus").getLatestRecord().getBooleanValue(1));
        assertFalse("an unclosed alarm ends with the silence",
                phone.getOutputs().get("dailyFile").getLatestRecord().getBooleanValue(1));

        assertEquals(ModuleEvent.ModuleState.STARTED, phone.getCurrentState());
        assertNull("silence is not a module error", phone.getCurrentError());

        phone.ingestLive(new PhoneLiveBatch(1, null, null, List.of(sample(T0.plusSeconds(40), 100.0, false))));
        assertTrue(phone.isConnected());
    }

    @Test
    public void occupanciesAreInsertedSynchronouslyAndFoundAgain() throws Exception {
        CountDownLatch published = new CountDownLatch(1);
        hub.getEventBus().newSubscription().withEventType(ObsEvent.class)
                .withTopicID(EventUtils.getDataStreamDataTopicID(phone.getUniqueIdentifier(), "occupancy"))
                .subscribe(e -> published.countDown())
                .thenAccept(s -> s.request(Long.MAX_VALUE))
                .get(5, TimeUnit.SECONDS);

        PhoneEvent evt = PhoneEvent.parse(PhoneEventTest.PHONE_EVENT);
        String obsId = phone.insertOccupancy(evt);
        assertNotNull(obsId);
        assertTrue("the insert raises the ObsEvent live subscribers rely on", published.await(5, TimeUnit.SECONDS));

        IObsSystemDatabase db = hub.getSystemDriverRegistry().getDatabase(phone.getUniqueIdentifier());
        var stored = db.getObservationStore().get(hub.getIdEncoders().getObsIdEncoder().decodeID(obsId));
        assertNotNull(stored);
        assertEquals(evt.endTime(), stored.getPhenomenonTime());
        OccupancyExtended occ = OccupancyExtended.toOccupancy(stored.getResult());
        assertTrue(occ.hasGammaAlarm());
        assertFalse(occ.hasNeutronAlarm());
        assertEquals("Gamma", occ.getAlarmCategory());
        assertEquals(35.9311, occ.getLatitude(), 1e-9);
        assertEquals(-84.3107, occ.getLongitude(), 1e-9);
        assertEquals(912, occ.getMaxGammaCount());
        assertEquals(evt.startTime().toEpochMilli() / 1000.0, occ.getStartTime(), 1e-6);
        assertTrue(occ.getAdjudicatedIds().isEmpty());

        assertEquals(obsId, phone.findOccupancyObsId(evt.startTime(), evt.endTime()));
        assertNull(phone.findOccupancyObsId(evt.startTime().plusSeconds(1), evt.endTime()));

        PhoneEvent neutron = PhoneEvent.parse(PhoneEventTest.PHONE_EVENT
                .replace("20261126T120005Z-3f2a", "20261126T121000Z-0002")
                .replace("\"GAMMA\"", "\"NEUTRON\"")
                .replace("12:00:47", "12:10:47"));
        OccupancyExtended n = OccupancyExtended.toOccupancy(db.getObservationStore()
                .get(hub.getIdEncoders().getObsIdEncoder().decodeID(phone.insertOccupancy(neutron))).getResult());
        assertTrue(n.hasNeutronAlarm());
        assertFalse(n.hasGammaAlarm());
        assertEquals("Neutron", n.getAlarmCategory());
        assertEquals("second occupancy of the day", 2, n.getOccupancyCount());
    }

    @Test
    public void emptyAllowedUsersFailsClosedUntilExplicitUserConfigured() {
        assertFalse(phone.hasAllowedUsers());
        assertFalse(phone.allowsUser("anyone"));
        assertFalse(phone.allowsUser("admin"));
        phone.getConfiguration().allowedUsers = new ArrayList<>(List.of("mike-phone"));
        assertTrue(phone.hasAllowedUsers());
        assertTrue(phone.allowsUser("mike-phone"));
        assertTrue(phone.allowsUser("MIKE-PHONE"));
        assertFalse(phone.allowsUser("someone-else"));
        assertFalse(phone.allowsUser(null));
        assertFalse(phone.allowsUser("   "));
    }

    @Test
    public void dailyOccupancyCountSurvivesRestartAndInterleavedBackfill() throws Exception {
        // Insert two occupancies today (T0 = 2026-11-26)
        PhoneEvent first = PhoneEvent.parse(PhoneEventTest.PHONE_EVENT);
        String obs1 = phone.insertOccupancy(first);
        PhoneEvent second = PhoneEvent.parse(PhoneEventTest.PHONE_EVENT
                .replace("20261126T120005Z-3f2a", "20261126T120500Z-0002")
                .replace("12:00:47", "12:05:47"));
        String obs2 = phone.insertOccupancy(second);
        IObsSystemDatabase db = hub.getSystemDriverRegistry().getDatabase(phone.getUniqueIdentifier());
        assertEquals(1, OccupancyExtended.toOccupancy(db.getObservationStore()
                .get(hub.getIdEncoders().getObsIdEncoder().decodeID(obs1)).getResult()).getOccupancyCount());
        assertEquals(2, OccupancyExtended.toOccupancy(db.getObservationStore()
                .get(hub.getIdEncoders().getObsIdEncoder().decodeID(obs2)).getResult()).getOccupancyCount());

        // Interleaved prior-day backfill must not reset today's counter
        PhoneEvent yesterday = PhoneEvent.parse(PhoneEventTest.PHONE_EVENT
                .replace("20261126T120005Z-3f2a", "20261125T090000Z-0001")
                .replace("2026-11-26T12:00:05", "2026-11-25T09:00:05")
                .replace("2026-11-26T12:00:47", "2026-11-25T09:00:47"));
        String obsY = phone.insertOccupancy(yesterday);
        assertEquals(1, OccupancyExtended.toOccupancy(db.getObservationStore()
                .get(hub.getIdEncoders().getObsIdEncoder().decodeID(obsY)).getResult()).getOccupancyCount());

        // Simulate a fresh PhonePushSensor instance after restart (reloaded against the same DB)
        PhonePushConfig freshCfg = new PhonePushConfig();
        freshCfg.id = UUID.randomUUID().toString();
        freshCfg.name = "Phone 1 Reloaded";
        freshCfg.moduleClass = PhonePushSensor.class.getCanonicalName();
        freshCfg.serialNumber = "phone-1";
        freshCfg.autoStart = true;
        phone.stop();
        registry.destroyModule(phone.getLocalID());
        phone = (PhonePushSensor) registry.loadModule(freshCfg);
        assertTrue(phone.waitForState(ModuleEvent.ModuleState.STARTED, 10_000));
        phone.setClock(now::get);

        PhoneEvent thirdToday = PhoneEvent.parse(PhoneEventTest.PHONE_EVENT
                .replace("20261126T120005Z-3f2a", "20261126T121500Z-0003")
                .replace("12:00:47", "12:15:47"));
        String obs3 = phone.insertOccupancy(thirdToday);
        assertEquals("count continues after restart on the same UTC day", 3, OccupancyExtended.toOccupancy(
                db.getObservationStore().get(hub.getIdEncoders().getObsIdEncoder().decodeID(obs3)).getResult())
                .getOccupancyCount());
    }

    static PhoneLiveBatch.Sample sample(Instant t, Double gCps, boolean alarm) {
        return new PhoneLiveBatch.Sample(t, gCps, null, null, null, alarm,
                alarm ? PhoneLiveBatch.KIND_GAMMA : PhoneLiveBatch.KIND_NONE, null, null);
    }

    private long dataStreamCount(String output) {
        IObsSystemDatabase db = hub.getSystemDriverRegistry().getDatabase(phone.getUniqueIdentifier());
        return db.getDataStreamStore().countMatchingEntries(new DataStreamFilter.Builder()
                .withSystems().withUniqueIDs(phone.getUniqueIdentifier()).done()
                .withOutputNames(output)
                .build());
    }

    private long obsCount(String output) {
        IObsSystemDatabase db = hub.getSystemDriverRegistry().getDatabase(phone.getUniqueIdentifier());
        return db.getObservationStore().countMatchingEntries(new ObsFilter.Builder()
                .withDataStreams(new DataStreamFilter.Builder()
                        .withSystems().withUniqueIDs(phone.getUniqueIdentifier()).done()
                        .withOutputNames(output)
                        .build())
                .build());
    }

    static void waitFor(String what, BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 10_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline)
                fail("Timed out waiting for " + what);
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("Interrupted waiting for " + what);
            }
        }
    }
}
