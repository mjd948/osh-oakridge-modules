package com.botts.impl.system.lane;

import com.botts.impl.sensor.rapiscan.RapiscanSensor;
import com.botts.impl.system.lane.config.LaneConfig;
import com.botts.impl.system.lane.config.LaneOptionsConfig;
import com.botts.impl.system.lane.config.RapiscanRPMConfig;
import com.botts.impl.system.lane.helpers.RpmRecoverySupervisorProbe;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabase;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseConfig;
import org.sensorhub.impl.sensor.ffmpeg.FFMPEGSensor;

import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies that stopping and restarting a {@link LaneSystem} without re-running
 * {@code doInit()} (the SensorHub Admin UI Stop -&gt; Start transition) restores
 * the EventBus lifecycle subscription, lane executor thread pool, and
 * {@code OccupancyWrapper} camera/RPM bindings so alarm video clip recording
 * survives lane restarts.
 */
public class LaneSystemStopStartLifecycleTest {

    private SensorHub hub;
    private MVObsSystemDatabase database;
    private Path dbFile;

    @Before
    public void setUp() throws Exception {
        hub = new SensorHub();
        hub.start();
        dbFile = Files.createTempFile("oscar-lane-lifecycle-test-", ".dat");
        MVObsSystemDatabaseConfig dbCfg = new MVObsSystemDatabaseConfig();
        dbCfg.databaseNum = 14;
        dbCfg.storagePath = dbFile.toString();
        database = new MVObsSystemDatabase();
        database.setParentHub(hub);
        database.init(dbCfg);
        database.start();
    }

    @After
    public void tearDown() throws Exception {
        if (database != null) {
            database.stop();
        }
        if (hub != null) {
            hub.stop();
        }
        if (dbFile != null) {
            Files.deleteIfExists(dbFile);
        }
    }

    @Test
    public void stopThenStartRestoresEventSubscriptionExecutorAndOccupancyWrapper() throws Exception {
        LaneConfig cfg = new LaneConfig();
        cfg.id = "lane-50-lifecycle-test";
        cfg.name = "Lane50";
        cfg.uniqueID = "lane-50";
        cfg.autoStart = false;

        java.util.Map<String, org.sensorhub.api.data.IDataProducerModule<?>> extraMembers = new java.util.LinkedHashMap<>();
        LaneSystem lane = new LaneSystem() {
            @Override
            public java.util.Map<String, ? extends org.sensorhub.api.data.IDataProducerModule<?>> getMembers() {
                java.util.Map<String, org.sensorhub.api.data.IDataProducerModule<?>> merged =
                        new java.util.LinkedHashMap<>(super.getMembers());
                merged.putAll(extraMembers);
                return merged;
            }
        };
        lane.setParentHub(hub);
        lane.init(cfg);

        // Attach a minimal non-network RPM child stub so afterStart() wires OccupancyWrapper
        RapiscanSensor rpmStub = new RapiscanSensor();
        lane.existingRPMModule = rpmStub;
        lane.occupancyProducer = rpmStub;

        ExecutorService initialPool = getThreadPool(lane);
        Flow.Subscription initialSub = lane.subscription;
        assertNotNull("doInit() must create lane threadPool", initialPool);
        assertFalse("doInit() threadPool must be active", initialPool.isShutdown());
        assertNotNull("doInit() must establish lane EventBus subscription", initialSub);

        lane.start();
        assertNotNull("start() must create OccupancyWrapper when occupancyProducer is present", lane.getOccupancyWrapper());

        // Stop the lane (Admin UI Stop action) — cancels subscription, shuts down threadPool, clears wrapper
        lane.stop();
        assertNull("doStop() must clear lane EventBus subscription", lane.subscription);
        assertNull("doStop() must clear threadPool", getThreadPool(lane));
        assertNull("doStop() must stop and clear OccupancyWrapper", lane.getOccupancyWrapper());

        // Restart the lane WITHOUT calling init() again (Admin UI Start action)
        lane.start();

        ExecutorService restartedPool = getThreadPool(lane);
        Flow.Subscription restartedSub = lane.subscription;
        assertNotNull("stop -> start must restore lane threadPool", restartedPool);
        assertFalse("restored threadPool must accept tasks", restartedPool.isShutdown());
        assertNotSame("restored threadPool must be a new executor instance", initialPool, restartedPool);
        assertNotNull("stop -> start must restore lane EventBus subscription", restartedSub);
        assertNotSame("restored subscription must be a new EventBus subscription", initialSub, restartedSub);
        assertNotNull("stop -> start must recreate OccupancyWrapper", lane.getOccupancyWrapper());

        // Confirm restored threadPool executes submitted work cleanly
        CountDownLatch poolLatch = new CountDownLatch(1);
        restartedPool.execute(poolLatch::countDown);
        assertTrue("restored threadPool must execute tasks", poolLatch.await(3, TimeUnit.SECONDS));

        // Confirm handleLaneEvent (via restored EventBus subscription) receives a child camera STARTED
        // transition and attaches that camera onto the recreated OccupancyWrapper
        FFMPEGSensor fakeCam = new FFMPEGSensor();
        extraMembers.put("cam-0", fakeCam);
        hub.getEventBus().getPublisher(org.sensorhub.impl.module.ModuleRegistry.EVENT_GROUP_ID)
                .publish(new ModuleEvent(fakeCam, ModuleEvent.ModuleState.STARTED));

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        int attachedCount = 0;
        while (System.nanoTime() < deadline) {
            attachedCount = getAttachedCameraCount(lane.getOccupancyWrapper());
            if (attachedCount > 0) {
                break;
            }
            Thread.sleep(25);
        }
        assertEquals(
                "Restored EventBus subscription must attach child FFmpeg camera onto OccupancyWrapper after stop -> start",
                1,
                attachedCount);

        lane.stop();
    }

    @Test
    public void unreachableRpmFastFailsInitLeavingLaneStartedAndEligibleForRecoverySupervisor() throws Exception {
        int closedPort;
        try (ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = ss.getLocalPort();
        }

        LaneConfig cfg = new LaneConfig();
        cfg.id = "lane-offline-rpm";
        cfg.name = "LaneOff1";
        cfg.uniqueID = "lane-off-1";
        cfg.autoStart = true;
        cfg.laneOptionsConfig = new LaneOptionsConfig();
        RapiscanRPMConfig rpmCfg = new RapiscanRPMConfig();
        rpmCfg.remoteHost = "127.0.0.1";
        rpmCfg.remotePort = closedPort;
        cfg.laneOptionsConfig.rpmConfig = rpmCfg;

        LaneSystem lane = new LaneSystem();
        lane.setParentHub(hub);
        long t0 = System.nanoTime();
        lane.init(cfg);
        lane.start();
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

        try {
            assertTrue("Lane with unreachable RPM must settle quickly (< 3000ms), took " + elapsedMs + "ms",
                    elapsedMs < 3_000L);
            assertEquals(ModuleEvent.ModuleState.STARTED, lane.getCurrentState());
            assertTrue("autoStartDispatchComplete must be true", lane.isAutoStartDispatchComplete());
            assertNotNull("Lane must expose child RPM sensor", lane.getRpmSensor());
            assertEquals(ModuleEvent.ModuleState.LOADED, lane.getRpmSensor().getCurrentState());
            assertNotNull("Failed RPM child must carry its connection error", lane.getRpmSensor().getCurrentError());
            assertFalse(lane.getRpmSensor().isConnected());
            assertTrue("RpmRecoverySupervisor must still consider failed auto-start RPM eligible for recovery",
                    RpmRecoverySupervisorProbe.needsRecovery(lane.getRpmSensor()));
        } finally {
            lane.stop();
        }
    }

    private static ExecutorService getThreadPool(LaneSystem lane) throws Exception {
        Field f = LaneSystem.class.getDeclaredField("threadPool");
        f.setAccessible(true);
        return (ExecutorService) f.get(lane);
    }

    private static int getAttachedCameraCount(com.botts.impl.system.lane.helpers.occupancy.OccupancyWrapper wrapper)
            throws Exception {
        Field f = com.botts.impl.system.lane.helpers.occupancy.OccupancyWrapper.class.getDeclaredField("cameras");
        f.setAccessible(true);
        List<?> cameras = (List<?>) f.get(wrapper);
        return cameras != null ? cameras.size() : 0;
    }
}
