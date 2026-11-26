package com.botts.impl.system.lane.mobile;

import com.botts.impl.process.d5.occupancy.D5OccupancyProcessModule;
import com.botts.impl.process.rs350.occupancy.Rs350OccupancyProcessModule;
import com.botts.impl.sensor.phone.PhoneEvent;
import com.botts.impl.sensor.phone.PhoneLiveBatch;
import com.botts.impl.sensor.phone.PhonePushConfig;
import com.botts.impl.sensor.phone.PhonePushSensor;
import com.botts.impl.system.lane.config.PhoneRPMConfig;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import net.opengis.swe.v20.DataBlock;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.data.DataEvent;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.database.system.SystemDriverDatabaseConfig;
import org.sensorhub.impl.database.system.SystemDriverDatabaseDescriptor;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseConfig;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseDescriptor;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

/** A Mobile Detector System whose detector is an OSCAR-MIKE phone, in a running hub. */
public class MobilePhoneLaneTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private SensorHub hub;
    private ModuleRegistry registry;
    private MobileDetectorSystem lane;
    private PhonePushSensor phone;

    @Before
    public void setUp() throws Exception {
        hub = new SensorHub();
        hub.start();
        registry = hub.getModuleRegistry();

        var dbConfig = (SystemDriverDatabaseConfig) registry.createModuleConfig(new SystemDriverDatabaseDescriptor());
        var mv = (MVObsSystemDatabaseConfig) registry.createModuleConfig(new MVObsSystemDatabaseDescriptor());
        mv.storagePath = tmp.newFile("lane.dat").getAbsolutePath();
        dbConfig.dbConfig = mv;
        dbConfig.systemUIDs = Set.of("*");
        dbConfig.databaseNum = 2;
        dbConfig.autoStart = true;
        assertTrue(registry.loadModule(dbConfig).waitForState(ModuleEvent.ModuleState.STARTED, 10_000));

        var config = (MobileDetectorConfig) registry.createModuleConfig(new MobileDetectorDescriptor());
        config.uniqueID = "phone-7";
        config.name = "Phone 7";
        config.autoStart = true;
        PhoneRPMConfig detector = new PhoneRPMConfig();
        detector.silenceTimeoutSeconds = 2;
        detector.allowedUsers.add("mike-phone");
        config.detectorConfig = detector;

        lane = (MobileDetectorSystem) registry.loadModule(config);
        assertTrue(lane.waitForState(ModuleEvent.ModuleState.STARTED, 15_000));
        waitFor("phone driver created", () -> phoneMember() != null);
        phone = phoneMember();
        assertTrue(phone.waitForState(ModuleEvent.ModuleState.STARTED, 10_000));
        waitFor("occupancy wrapper attached", () -> lane.getOccupancyWrapper() != null);
    }

    @After
    public void tearDown() {
        if (hub != null)
            hub.stop();
    }

    private PhonePushSensor phoneMember() {
        for (var member : lane.getMembers().values())
            if (member instanceof PhonePushSensor p)
                return p;
        return null;
    }

    @Test
    public void aPhoneLaneMakesAPhoneDriverWithNoEndpointAndNoOccupancyProcess() {
        assertEquals("urn:osh:system:lane:phone-7", lane.getUniqueIdentifier());
        assertEquals("urn:osh:sensor:phone:phone-7", phone.getUniqueIdentifier());
        assertEquals(lane.getUniqueIdentifier(), phone.laneUid());

        PhonePushConfig child = phone.getConfiguration();
        assertEquals("phone-7", child.serialNumber);
        assertEquals("settings pushed down from the lane", 2, child.silenceTimeoutSeconds);
        assertEquals(List.of("mike-phone"), child.allowedUsers);

        PhoneRPMConfig parent = (PhoneRPMConfig) lane.getConfiguration().detectorConfig;
        assertNull("no host is synced into or out of a phone lane", parent.remoteHost);
        assertEquals(0, parent.remotePort);

        for (var member : lane.getMembers().values())
            assertFalse("a phone needs no occupancy process: " + member.getName(),
                    member instanceof Rs350OccupancyProcessModule || member instanceof D5OccupancyProcessModule);
        assertFalse(lane.getOccupancyWrapper().isExtendedOccupancyMonitoringEnabled());
    }

    @Test
    public void anElevenMinuteAlarmRaisesNoExtendedOccupancy() throws Exception {
        List<DataBlock> statuses = new CopyOnWriteArrayList<>();
        lane.getOccupancyStatusOutput().registerListener(e -> {
            if (e instanceof DataEvent de)
                statuses.add(de.getRecords()[0]);
        });

        Instant start = Instant.now().minusSeconds(12 * 60);
        // the wrapper subscribes asynchronously: wait for it to see an idle sample first
        long[] step = {0};
        waitFor("lane follows the phone's dailyFile", () -> {
            phone.ingestLive(new PhoneLiveBatch(1, null, null,
                    List.of(sample(start.minusSeconds(60).plusMillis(++step[0]), false))));
            sleep(100);
            return !statuses.isEmpty();
        });

        List<PhoneLiveBatch.Sample> alarm = new ArrayList<>();
        for (int s = 0; s <= 11 * 60; s += 10)
            alarm.add(sample(start.plusSeconds(s), true));
        Instant end = start.plusSeconds(11 * 60 + 10);
        alarm.add(sample(end, false));
        var result = phone.ingestLive(new PhoneLiveBatch(1, null, null, alarm));
        assertEquals(alarm.size(), result.accepted());

        waitFor("occupancy opened and closed", () -> statuses.stream().anyMatch(b -> b.getBooleanValue(1))
                && !statuses.get(statuses.size() - 1).getBooleanValue(1));
        for (DataBlock b : statuses)
            assertFalse("no extended-occupancy fault on a mobile lane", b.getBooleanValue(4));

        PhoneEvent evt = PhoneEvent.parse("{\"v\":1,\"eventId\":\"20261126T120000Z-0eee\",\"startTime\":\"" + start
                + "\",\"endTime\":\"" + end + "\",\"alarmKind\":\"GAMMA\",\"maxGammaCps\":640}");
        String obsId = phone.insertOccupancy(evt);
        sleep(1_000);
        var db = hub.getSystemDriverRegistry().getDatabase(phone.getUniqueIdentifier());
        OccupancyExtended occ = OccupancyExtended.toOccupancy(
                db.getObservationStore().get(hub.getIdEncoders().getObsIdEncoder().decodeID(obsId)).getResult());
        assertEquals(11 * 60 + 10, occ.getEndTime() - occ.getStartTime(), 0.01);
        assertFalse("never auto-adjudicated as Code 9998",
                occ.getAdjudicatedIds().contains(Adjudication.EXTENDED_OCCUPANCY_GAMMA_MARKER));
        assertTrue(occ.getAdjudicatedIds().isEmpty());
    }

    @Test
    public void aSilentPhoneGoesOfflineAndIsNeverRestarted() {
        phone.ingestLive(new PhoneLiveBatch(1, null, null, List.of(sample(Instant.now(), false))));
        assertTrue(phone.isConnected());
        waitFor("silence watchdog", () -> !phone.isConnected());

        assertEquals(ModuleEvent.ModuleState.STARTED, phone.getCurrentState());
        assertNull(phone.getCurrentError());
        assertFalse(RpmRecoverySupervisorAccess.needsRecovery(phone));
        assertFalse(lane.isMemberUnderRecovery(phone));
        assertEquals(ModuleEvent.ModuleState.STARTED, lane.getCurrentState());
    }

    private static PhoneLiveBatch.Sample sample(Instant t, boolean alarm) {
        return new PhoneLiveBatch.Sample(t, alarm ? 640.0 : 120.0, null, null, null, alarm,
                alarm ? PhoneLiveBatch.KIND_GAMMA : PhoneLiveBatch.KIND_NONE, null, null);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void waitFor(String what, BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline)
                fail("Timed out waiting for " + what);
            sleep(50);
        }
    }

    /** RpmRecoverySupervisor.needsRecovery is package-private to its helpers package. */
    static final class RpmRecoverySupervisorAccess {
        static boolean needsRecovery(PhonePushSensor module) {
            return com.botts.impl.system.lane.helpers.RpmRecoverySupervisorProbe.needsRecovery(module);
        }
    }
}
