package com.botts.impl.sensor.rapiscan;

import com.botts.impl.sensor.rapiscan.output.TamperOutput;
import org.junit.Test;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.comm.TCPCommProviderConfig;
import org.sensorhub.impl.module.RobustConnection;
import org.sensorhub.impl.module.RobustConnectionConfig;

import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.sensorhub.api.common.SensorHubException;

public class RapiscanSensorConnectionLifecycleTest {

    @Test
    public void offlineInitFailureStillAssignsNonNullUniqueIdentifier() {
        var config = new RapiscanConfig();
        config.id = "lane-01-rpm";
        config.serialNumber = "lane-01";
        var sensor = new RapiscanSensor() {
            @Override
            public void tryConnection() throws SensorHubException {
                throw new SensorHubException("Simulated offline RPM");
            }
        };
        sensor.setConfiguration(config);

        try {
            sensor.doInit();
            fail("Expected offline tryConnection to throw SensorHubException");
        } catch (SensorHubException expected) {
            assertEquals("urn:osh:sensor:rapiscan:lane-01", sensor.getUniqueIdentifier());
            assertNotNull(sensor.getUniqueIdentifier());
        }
    }

    @Test
    public void publishesClearBeforeStartingNewConnectionReader() throws Exception {
        var sensor = new RecordingSensor();
        sensor.connection = new RobustConnection(sensor, new RobustConnectionConfig(), "test RPM") {
            @Override
            public boolean tryConnect() {
                return true;
            }

            @Override
            public void waitForConnection() {
                sensor.events.add("connected");
            }
        };

        sensor.doStart();
        sensor.doStart();

        assertEquals(List.of(
                "connected", "tamper:false", "reader-started",
                "connected", "tamper:false", "reader-started"
        ), sensor.events);
    }

    @Test
    public void oneLateHeartbeatCannotTriggerFleetReconnect() {
        var sensor = new RapiscanSensor();
        long firstLateCheck = TimeUnit.SECONDS.toNanos(30);

        assertFalse(sensor.reconnectTimeoutConfirmed(firstLateCheck));
        assertFalse(sensor.reconnectTimeoutConfirmed(
                firstLateCheck + TimeUnit.MILLISECONDS.toNanos(999)));
        assertTrue(sensor.reconnectTimeoutConfirmed(
                firstLateCheck + TimeUnit.SECONDS.toNanos(1)));

        sensor.resetReconnectTimeoutConfirmation();
        assertFalse(sensor.reconnectTimeoutConfirmed(
                firstLateCheck + TimeUnit.SECONDS.toNanos(20)));
    }

    @Test
    public void initialConnectFailsFastOnConnectionRefusedWithoutRetryAmplificationAndPreservesRuntimeConfig()
            throws Exception {
        int closedPort;
        try (ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = ss.getLocalPort();
        }

        SensorHub hub = new SensorHub();
        hub.start();
        try {
            RapiscanConfig cfg = new RapiscanConfig();
            cfg.id = "rapiscan-fast-fail";
            cfg.name = "Lane01 - RPM";
            cfg.moduleClass = RapiscanSensor.class.getCanonicalName();
            cfg.serialNumber = "lane-01";
            cfg.commSettings = new TCPCommProviderConfig();
            cfg.commSettings.protocol.remoteHost = "127.0.0.1";
            cfg.commSettings.protocol.remotePort = closedPort;
            cfg.commSettings.connection.connectTimeout = 5_000;
            cfg.commSettings.connection.reconnectAttempts = 10;
            cfg.commSettings.connection.reconnectPeriod = 10_000;
            cfg.commSettings.connection.checkReachability = false;

            TCPCommProviderConfig single = RapiscanSensor.singleAttemptCommConfig(cfg.commSettings);
            assertEquals(1, single.connection.reconnectAttempts);
            assertEquals(5_000, single.connection.connectTimeout);
            assertEquals("Original comm config must not be mutated", 10, cfg.commSettings.connection.reconnectAttempts);

            RapiscanSensor sensor = (RapiscanSensor) hub.getModuleRegistry().loadModule(cfg);
            long t0 = System.nanoTime();
            sensor.init();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

            assertTrue("Expected fast-fail < 2000ms on ECONNREFUSED, took " + elapsedMs + "ms", elapsedMs < 2_000L);
            assertEquals(ModuleEvent.ModuleState.LOADED, sensor.getCurrentState());
            assertNotNull("Failed init must record error", sensor.getCurrentError());
            assertTrue("Cause chain must preserve ConnectException/Connection refused: " + sensor.getCurrentError(),
                    hasCause(sensor.getCurrentError(), ConnectException.class));
            assertEquals("Configured runtime reconnectAttempts must remain 10",
                    10, cfg.commSettings.connection.reconnectAttempts);
        } finally {
            hub.stop();
        }
    }

    @Test
    public void successfulInitRestoresRuntimeReconnectConfig() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            Thread acceptor = new Thread(() -> {
                try (Socket ignored = server.accept()) {
                    Thread.sleep(200L);
                } catch (Exception ignored) {
                }
            }, "rapiscan-accept-test");
            acceptor.setDaemon(true);
            acceptor.start();

            SensorHub hub = new SensorHub();
            hub.start();
            try {
                RapiscanConfig cfg = new RapiscanConfig();
                cfg.id = "rapiscan-runtime-restore";
                cfg.name = "Lane02 - RPM";
                cfg.moduleClass = RapiscanSensor.class.getCanonicalName();
                cfg.serialNumber = "lane-02";
                cfg.commSettings = new TCPCommProviderConfig();
                cfg.commSettings.protocol.remoteHost = "127.0.0.1";
                cfg.commSettings.protocol.remotePort = server.getLocalPort();
                cfg.commSettings.connection.connectTimeout = 2_000;
                cfg.commSettings.connection.reconnectAttempts = 10;
                cfg.commSettings.connection.reconnectPeriod = 10_000;
                cfg.commSettings.connection.checkReachability = false;

                RapiscanSensor sensor = (RapiscanSensor) hub.getModuleRegistry().loadModule(cfg);
                sensor.init();
                assertEquals(ModuleEvent.ModuleState.INITIALIZED, sensor.getCurrentState());
                assertEquals("Runtime reconnect config must be restored after initial connect",
                        10, sensor.getActiveConnectionConfig().reconnectAttempts);
                assertEquals(10_000, sensor.getActiveConnectionConfig().reconnectPeriod);
                sensor.stop();
            } finally {
                hub.stop();
            }
        }
    }

    @Test
    public void initialConnectPreservesUnknownHostExceptionWithoutSecondaryNpe() throws Exception {
        SensorHub hub = new SensorHub();
        hub.start();
        try {
            RapiscanConfig cfg = new RapiscanConfig();
            cfg.id = "rapiscan-nxdomain";
            cfg.name = "Lane03 - RPM";
            cfg.moduleClass = RapiscanSensor.class.getCanonicalName();
            cfg.serialNumber = "lane-03";
            cfg.commSettings = new TCPCommProviderConfig();
            cfg.commSettings.protocol.remoteHost = "nonexistent-rpm.invalid";
            cfg.commSettings.protocol.remotePort = 1601;
            cfg.commSettings.connection.connectTimeout = 2_000;
            cfg.commSettings.connection.reconnectAttempts = 10;
            cfg.commSettings.connection.reconnectPeriod = 10_000;
            cfg.commSettings.connection.checkReachability = false;

            RapiscanSensor sensor = (RapiscanSensor) hub.getModuleRegistry().loadModule(cfg);
            long t0 = System.nanoTime();
            sensor.init();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

            assertTrue("NXDOMAIN must fail fast without retry amplification, took " + elapsedMs + "ms",
                    elapsedMs < 5_000L);
            assertEquals(ModuleEvent.ModuleState.LOADED, sensor.getCurrentState());
            assertNotNull(sensor.getCurrentError());
            assertTrue("Cause chain must preserve UnknownHostException instead of stop() NPE",
                    hasCause(sensor.getCurrentError(), UnknownHostException.class));
        } finally {
            hub.stop();
        }
    }

    private static boolean hasCause(Throwable err, Class<? extends Throwable> expected) {
        Throwable cur = err;
        int depth = 0;
        while (cur != null && depth++ < 16) {
            if (expected.isInstance(cur)) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static class RecordingSensor extends RapiscanSensor {
        private final List<String> events = new ArrayList<>();
        private final RecordingTamperOutput tamperOutput = new RecordingTamperOutput(this, events);

        @Override
        public TamperOutput getTamperOutput() {
            return tamperOutput;
        }

        @Override
        public void initMsgHandler() {
            events.add("reader-started");
        }
    }

    private static class RecordingTamperOutput extends TamperOutput {
        private final List<String> events;

        private RecordingTamperOutput(RapiscanSensor parentSensor, List<String> events) {
            super(parentSensor);
            this.events = events;
        }

        @Override
        public void onNewMessage(boolean tamperState) {
            events.add("tamper:" + tamperState);
        }
    }
}
