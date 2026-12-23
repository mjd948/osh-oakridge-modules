package org.sensorhub.impl.sensor.ffmpeg;

import net.opengis.swe.v20.DataBlock;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.data.DataEvent;
import org.sensorhub.api.data.IStreamingDataInterface;
import org.sensorhub.impl.sensor.ffmpeg.config.FFMPEGConfig;
import org.sensorhub.impl.utils.rad.RADHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class FFMPEGSensorReconnectTest {

    private static final String CONNECTION_STATUS_OUTPUT = "connectionStatus";

    private TestFFMPEGSensor sensor;

    @Before
    public void setUp() {
        sensor = new TestFFMPEGSensor();
        FFMPEGConfig config = new FFMPEGConfig();
        config.connection.connectionString = "test://camera";
        config.output.useVideoFrames = true;
        config.connectionConfig.reconnectAttempts = 10;
        config.connectionConfig.reconnectPeriod = 60_000;
        sensor.setConfiguration(config);
    }

    @After
    public void tearDown() throws SensorHubException {
        sensor.doStop();
    }

    @Test
    public void duplicateReconnectRequestsShareOneDelayedAttempt() {
        sensor.enableReconnect();
        sensor.scheduleReconnect(new Exception("stream unavailable"));
        sensor.scheduleReconnect(new Exception("duplicate failure"));

        assertEquals(1, sensor.getReconnectAttemptCount());
        assertTrue(sensor.isReconnectPending());
    }

    @Test
    public void initialOpenFailureStillInitializesWithExplicitOfflineStatus() throws SensorHubException {
        sensor.failOpen = true;

        sensor.doInit();

        IStreamingDataInterface output = sensor.getOutputs().get(CONNECTION_STATUS_OUTPUT);
        assertNotNull("Connection-status output must be registered before opening the source", output);
        assertSame(sensor.connectionStatusOutput, output);
        assertEquals(RADHelper.getRadUri("ConnectionStatus"),
                output.getRecordDescription().getComponent("isConnected").getDefinition());
        assertEquals(FFMPEGSensorBase.CONNECTION_STATUS_HEARTBEAT_PERIOD_SECONDS,
                output.getAverageSamplingPeriod(), 0.0);
        assertTrue("Stream controls must be configured even while the camera is Offline",
                sensor.streamControlConfigurationAttempted);
        assertConnectionStatus(false);
    }

    @Test
    public void successfulStartClearsStaleOnlineBeforeOpenThenPublishesOnline() throws SensorHubException {
        initializeWithUnavailableSource();
        sensor.publishConnectionStatus(true);
        assertConnectionStatus(true);

        sensor.failOpen = false;
        sensor.doStart();

        assertEquals(Boolean.FALSE, sensor.connectionStatusObservedAtOpen);
        assertEquals(Boolean.FALSE, sensor.connectionStatusObservedAtStart);
        assertTrue("Video outputs must be configured after the recovered source opens",
                sensor.videoOutputConfigurationAttempted);
        assertTrue("Stream controls must be configured after the recovered source opens",
                sensor.streamControlConfigurationAttempted);
        assertTrue("Outputs created after recovery must refresh the system registry",
                sensor.recoveredInterfacesRegistered);
        assertConnectionStatus(true);
    }

    @Test
    public void failedStartReplacesStaleOnlineWithOffline() throws SensorHubException {
        initializeWithUnavailableSource();
        sensor.publishConnectionStatus(true);
        assertConnectionStatus(true);

        sensor.failOpen = true;
        sensor.doStart();

        assertEquals(Boolean.FALSE, sensor.connectionStatusObservedAtOpen);
        assertConnectionStatus(false);
        assertTrue(sensor.isReconnectPending());
    }

    @Test
    public void streamStartupFailureNeverPublishesOnline() throws SensorHubException {
        initializeWithUnavailableSource();
        sensor.publishConnectionStatus(true);

        sensor.failOpen = false;
        sensor.failStart = true;
        sensor.doStart();

        assertEquals(Boolean.FALSE, sensor.connectionStatusObservedAtOpen);
        assertEquals(Boolean.FALSE, sensor.connectionStatusObservedAtStart);
        assertConnectionStatus(false);
        assertTrue(sensor.isReconnectPending());
    }

    @Test
    public void reconnectAndStopBothReplaceOnlineWithOffline() throws SensorHubException {
        initializeWithUnavailableSource();

        sensor.publishConnectionStatus(true);
        sensor.enableReconnect();
        sensor.scheduleReconnect(new Exception("stream lost"));
        assertConnectionStatus(false);

        sensor.publishConnectionStatus(true);
        sensor.doStop();
        assertConnectionStatus(false);
    }

    @Test
    public void connectionStatusHeartbeatRepublishesCurrentState() throws SensorHubException {
        initializeWithUnavailableSource();
        IStreamingDataInterface output = sensor.getOutputs().get(CONNECTION_STATUS_OUTPUT);
        List<Boolean> emittedStates = new ArrayList<>();
        output.registerListener(event -> {
            if (event instanceof DataEvent) {
                DataEvent dataEvent = (DataEvent) event;
                emittedStates.add(dataEvent.getRecords()[0].getBooleanValue(1));
            }
        });

        sensor.publishConnectionStatus(true);
        sensor.publishConnectionStatusHeartbeat();
        sensor.publishConnectionStatus(false);
        sensor.publishConnectionStatusHeartbeat();

        assertEquals(List.of(true, true, false, false), emittedStates);
        assertConnectionStatus(false);
    }

    @Test
    public void connectionStatusHeartbeatStartsOnceAndStopsWithReconnectLifecycle() {
        sensor.enableReconnect();
        assertTrue(sensor.isConnectionStatusHeartbeatPending());
        ScheduledFuture<?> scheduledHeartbeat = sensor.getConnectionStatusHeartbeatTask();

        sensor.enableReconnect();
        assertTrue(sensor.isConnectionStatusHeartbeatPending());
        assertSame("Repeated enable must not create another heartbeat task",
                scheduledHeartbeat, sensor.getConnectionStatusHeartbeatTask());

        sensor.disableReconnect();
        assertFalse(sensor.isConnectionStatusHeartbeatPending());
        assertTrue("Disabling reconnect must cancel the heartbeat task", scheduledHeartbeat.isCancelled());
    }

    @Test
    public void scheduledReconnectRecoversStreamInPlaceWithoutModuleRestart() throws Exception {
        initializeWithUnavailableSource();
        sensor.getConfiguration().connectionConfig.reconnectPeriod = 25;
        sensor.failOpen = true;
        sensor.doStart();
        assertConnectionStatus(false);
        assertTrue(sensor.isReconnectPending());

        sensor.failOpen = false;
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            DataBlock latest = sensor.getOutputs().get(CONNECTION_STATUS_OUTPUT).getLatestRecord();
            if (latest != null && latest.getBooleanValue(1)) {
                break;
            }
            Thread.sleep(15L);
        }

        assertConnectionStatus(true);
        assertEquals(0, sensor.getReconnectAttemptCount());
        assertTrue(sensor.recoveredInterfacesRegistered);
    }

    @Test
    public void restartResetsHeartbeatTickCounterAndPublishesPostStartOnlineConfirmation() throws Exception {
        initializeWithUnavailableSource();
        sensor.postConnectStatusDelayMs = 40L;
        sensor.failOpen = false;
        sensor.doStart();

        // Advance the background tick counter into its coalesced window before restarting.
        sensor.runConnectionStatusHeartbeat();
        sensor.runConnectionStatusHeartbeat();

        sensor.doStop();
        assertConnectionStatus(false);

        sensor.doStart();
        assertConnectionStatus(true);

        // Attach listener AFTER doStart() returns, modeling DefaultSystemRegistry's
        // asynchronous datastream subscription after a LaneSystem Apply Changes restart.
        IStreamingDataInterface output = sensor.getOutputs().get(CONNECTION_STATUS_OUTPUT);
        List<Boolean> lateSubscriberStates = java.util.Collections.synchronizedList(new ArrayList<>());
        output.registerListener(event -> {
            if (event instanceof DataEvent) {
                DataEvent dataEvent = (DataEvent) event;
                lateSubscriberStates.add(dataEvent.getRecords()[0].getBooleanValue(1));
            }
        });

        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline && lateSubscriberStates.isEmpty()) {
            Thread.sleep(15L);
        }
        assertTrue("Late subscriber after restart must receive post-connect Online confirmation",
                lateSubscriberStates.contains(Boolean.TRUE));

        // Verify the periodic heartbeat tick counter was also reset to 0 on restart
        // so tick #1 emits immediately rather than waiting 29 ticks (14.5 minutes).
        int countBeforeFirstTick = lateSubscriberStates.size();
        sensor.runConnectionStatusHeartbeat();
        assertEquals("First periodic heartbeat tick after restart must publish immediately",
                countBeforeFirstTick + 1, lateSubscriberStates.size());
        sensor.runConnectionStatusHeartbeat();
        assertEquals("Second periodic heartbeat tick must remain coalesced",
                countBeforeFirstTick + 1, lateSubscriberStates.size());
    }

    @Test
    public void disconnectCancelsPendingPostStartConfirmation() throws Exception {
        initializeWithUnavailableSource();
        sensor.postConnectStatusDelayMs = 80L;
        sensor.failOpen = false;
        sensor.doStart();
        assertConnectionStatus(true);

        sensor.scheduleReconnect(new Exception("stream dropped right after connect"));
        assertConnectionStatus(false);

        Thread.sleep(160L);
        assertConnectionStatus(false);
    }

    @Test
    public void reconnectUsesBoundedExponentialBackoffUpToCap() {
        sensor.getConfiguration().connectionConfig.reconnectPeriod = 2_000;
        sensor.getConfiguration().connectionConfig.reconnectAttempts = -1;
        sensor.maxReconnectBackoffMs = 60_000L;
        long[] clockNanos = {0L};
        sensor.nanoClock = () -> clockNanos[0];

        assertEquals(2_000L, FFMPEGSensor.computeBoundedBackoffDelayMs(2_000L, 0, 60_000L));
        assertEquals(4_000L, FFMPEGSensor.computeBoundedBackoffDelayMs(2_000L, 1, 60_000L));
        assertEquals(8_000L, FFMPEGSensor.computeBoundedBackoffDelayMs(2_000L, 2, 60_000L));
        assertEquals(16_000L, FFMPEGSensor.computeBoundedBackoffDelayMs(2_000L, 3, 60_000L));
        assertEquals(32_000L, FFMPEGSensor.computeBoundedBackoffDelayMs(2_000L, 4, 60_000L));
        assertEquals(60_000L, FFMPEGSensor.computeBoundedBackoffDelayMs(2_000L, 5, 60_000L));
        assertEquals(60_000L, FFMPEGSensor.computeBoundedBackoffDelayMs(2_000L, 30, 60_000L));

        sensor.enableReconnect();
        sensor.failOpen = true;
        sensor.attemptStreamReconnect();
        assertEquals(2_000L, sensor.getLastScheduledReconnectDelayMs());
        assertEquals(1, sensor.getReconnectBackoffStep());
    }

    @Test
    public void flappingCameraPreservesBackoffUntilStableConnectionWindowElapses() throws Exception {
        initializeWithUnavailableSource();
        sensor.getConfiguration().connectionConfig.reconnectPeriod = 20;
        sensor.getConfiguration().connectionConfig.reconnectAttempts = -1;
        sensor.maxReconnectBackoffMs = 160L;
        sensor.stableConnectionResetMs = 30_000L;
        long[] clockNanos = {1_000_000_000L};
        sensor.nanoClock = () -> clockNanos[0];

        // Connect cleanly at t = 1s
        sensor.failOpen = false;
        sensor.doStart();
        assertConnectionStatus(true);

        // Flap #1 after 5s (< 30s stability window): backoff = 20ms (step 0 -> 1)
        clockNanos[0] += java.util.concurrent.TimeUnit.SECONDS.toNanos(5L);
        sensor.scheduleReconnect(new Exception("flap-1"));
        assertEquals(20L, sensor.getLastScheduledReconnectDelayMs());
        assertEquals(1, sensor.getReconnectBackoffStep());
        waitUntilConnected();

        // Flap #2 after 5s (< 30s stability window): backoff MUST double to 40ms (step 1 -> 2)
        clockNanos[0] += java.util.concurrent.TimeUnit.SECONDS.toNanos(5L);
        sensor.scheduleReconnect(new Exception("flap-2"));
        assertEquals(40L, sensor.getLastScheduledReconnectDelayMs());
        assertEquals(2, sensor.getReconnectBackoffStep());
        waitUntilConnected();

        // Flap #3 after 5s (< 30s stability window): backoff MUST double to 80ms (step 2 -> 3)
        clockNanos[0] += java.util.concurrent.TimeUnit.SECONDS.toNanos(5L);
        sensor.scheduleReconnect(new Exception("flap-3"));
        assertEquals(80L, sensor.getLastScheduledReconnectDelayMs());
        assertEquals(3, sensor.getReconnectBackoffStep());
        waitUntilConnected();

        // Stay connected for 35s (>= 30s stability window), then disconnect: backoff MUST reset to 20ms!
        clockNanos[0] += java.util.concurrent.TimeUnit.SECONDS.toNanos(35L);
        sensor.scheduleReconnect(new Exception("post-stable-drop"));
        assertEquals(20L, sensor.getLastScheduledReconnectDelayMs());
        assertEquals(1, sensor.getReconnectBackoffStep());
    }

    private void waitUntilConnected() throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            DataBlock latest = sensor.getOutputs().get(CONNECTION_STATUS_OUTPUT).getLatestRecord();
            if (latest != null && latest.getBooleanValue(1) && !sensor.isReconnectPending()) {
                return;
            }
            Thread.sleep(10L);
        }
        assertConnectionStatus(true);
        assertFalse("Reconnect task should have completed", sensor.isReconnectPending());
    }

    @Test
    public void repeatedReconnectNoticesAreRateLimitedAndReportSuppressedCount() throws Exception {
        initializeWithUnavailableSource();
        sensor.getConfiguration().connectionConfig.reconnectPeriod = 15;
        sensor.getConfiguration().connectionConfig.reconnectAttempts = -1;
        sensor.maxReconnectBackoffMs = 30L;
        sensor.reconnectLogMinIntervalMs = 60_000L;
        long[] clockNanos = {0L};
        sensor.nanoClock = () -> clockNanos[0];

        sensor.failOpen = true;
        sensor.doStart();

        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline && sensor.getReconnectAttemptCount() < 6) {
            Thread.sleep(10L);
        }

        assertTrue("Expected at least 6 reconnect attempts", sensor.getReconnectAttemptCount() >= 6);
        assertEquals("Only the initial burst of 3 notices should be emitted within the rate-limit window",
                FFMPEGSensor.RECONNECT_LOG_BURST_LIMIT, sensor.getEmittedReconnectNoticeCount());
        assertTrue("Subsequent reconnect notices must be suppressed",
                sensor.getSuppressedReconnectNoticeCount() >= 3);

        // Advance synthetic clock beyond reconnectLogMinIntervalMs and observe next notice emitted
        clockNanos[0] += java.util.concurrent.TimeUnit.SECONDS.toNanos(61L);
        int attemptsBefore = sensor.getReconnectAttemptCount();
        long noticeDeadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < noticeDeadline && sensor.getReconnectAttemptCount() == attemptsBefore) {
            Thread.sleep(10L);
        }
        assertEquals("Notice should resume once rate-limit interval elapses",
                FFMPEGSensor.RECONNECT_LOG_BURST_LIMIT + 1, sensor.getEmittedReconnectNoticeCount());
        assertEquals("Suppressed notice counter should reset after summary emission",
                0, sensor.getSuppressedReconnectNoticeCount());
    }

    @Test
    public void capturesRedactedConnectionErrorAcrossInitStartReconnectAndClearsOnOnline() throws Exception {
        sensor.getConfiguration().connectionConfig.reconnectAttempts = -1;
        sensor.failOpen = true;
        sensor.openErrorMessage = "Failed to connect rtsp://camadmin:P@ss!Secret@192.0.2.50:554/live?token=tok_secret_99";

        // 1. doInit() captures redacted error without failing module init
        sensor.doInit();
        String initErr = sensor.getLastConnectionError();
        assertNotNull("doInit failure must record lastConnectionError", initErr);
        assertFalse("RTSP username must be stripped", initErr.contains("camadmin"));
        assertFalse("RTSP password must be stripped", initErr.contains("P@ss!Secret"));
        assertFalse("Query token must be redacted", initErr.contains("tok_secret_99"));
        assertTrue("Host and path must remain visible: " + initErr,
                initErr.contains("rtsp://192.0.2.50:554/live"));

        // 2. doStart() updates error while keeping unlimited reconnect active
        sensor.openErrorMessage = "RTSP 401 Unauthorized on rtsp://user:OtherPass@192.0.2.50:554/stream";
        sensor.doStart();
        String startErr = sensor.getLastConnectionError();
        assertNotNull(startErr);
        assertFalse(startErr.contains("OtherPass"));
        assertTrue(startErr.contains("401 Unauthorized"));
        assertTrue(startErr.contains("rtsp://192.0.2.50:554/stream"));
        assertTrue("Unlimited reconnect must remain pending", sensor.isReconnectPending());

        // 3. attemptStreamReconnect() updates error on failed reconnect
        sensor.openErrorMessage = "Connection refused rtsp://user:ReconnectPass@192.0.2.50:554/stream";
        sensor.attemptStreamReconnect();
        String reconnectErr = sensor.getLastConnectionError();
        assertNotNull(reconnectErr);
        assertFalse(reconnectErr.contains("ReconnectPass"));
        assertTrue(reconnectErr.contains("Connection refused"));

        // 4. Successful connection clears lastConnectionError
        sensor.failOpen = false;
        sensor.attemptStreamReconnect();
        assertConnectionStatus(true);
        assertNull("Successful online transition must clear lastConnectionError", sensor.getLastConnectionError());
    }

    @Test
    public void doStopClearsLastConnectionErrorAndSuppressesPostDisableReconnectError() throws SensorHubException {
        sensor.getConfiguration().connectionConfig.reconnectAttempts = -1;
        sensor.getConfiguration().connectionConfig.reconnectPeriod = 60_000;
        sensor.failOpen = true;
        sensor.openErrorMessage = "RTSP 503 Service Unavailable on rtsp://192.0.2.50:554/stream";

        sensor.doInit();
        sensor.doStart();
        assertNotNull("Expected recorded connection error while offline", sensor.getLastConnectionError());

        sensor.doStop();
        assertNull("doStop() must clear stale lastConnectionError", sensor.getLastConnectionError());

        // A racing reconnect attempt after disableReconnect() must not re-populate lastConnectionError.
        sensor.attemptStreamReconnect();
        assertNull("Reconnect attempt after stop must not repopulate lastConnectionError",
                sensor.getLastConnectionError());

        // A concurrent stop/disableReconnect() while doStart() is inside openStream() must neither
        // repopulate lastConnectionError on failure nor publish Online on late completion.
        sensor.onBeforeOpen = sensor::disableReconnect;
        sensor.failOpen = true;
        sensor.doStart();
        assertNull("doStart() failure after concurrent stop must not repopulate lastConnectionError",
                sensor.getLastConnectionError());

        sensor.failOpen = false;
        sensor.doStart();
        assertConnectionStatus(false);
        sensor.onBeforeOpen = null;
    }

    private void initializeWithUnavailableSource() throws SensorHubException {
        sensor.failOpen = true;
        sensor.doInit();
        assertConnectionStatus(false);
    }

    private void assertConnectionStatus(boolean expected) {
        IStreamingDataInterface output = sensor.getOutputs().get(CONNECTION_STATUS_OUTPUT);
        assertNotNull("Connection-status output is not registered", output);
        DataBlock latestRecord = output.getLatestRecord();
        assertNotNull("Connection-status output has no current observation", latestRecord);
        assertEquals(expected, latestRecord.getBooleanValue(1));
    }

    private static class TestFFMPEGSensor extends FFMPEGSensor {
        boolean failOpen;
        boolean failStart;
        Runnable onBeforeOpen;
        String openErrorMessage = "source unavailable";
        Boolean connectionStatusObservedAtOpen;
        Boolean connectionStatusObservedAtStart;
        boolean videoOutputConfigurationAttempted;
        boolean streamControlConfigurationAttempted;
        boolean recoveredInterfacesRegistered;

        @Override
        protected void openStream() throws SensorHubException {
            if (onBeforeOpen != null) {
                onBeforeOpen.run();
            }
            connectionStatusObservedAtOpen = currentConnectionStatus();
            if (failOpen)
                throw new SensorHubException(openErrorMessage);
        }

        @Override
        protected void startStream() throws SensorHubException {
            connectionStatusObservedAtStart = currentConnectionStatus();
            if (failStart)
                throw new SensorHubException("stream startup failed");
        }

        @Override
        protected void configureVideoOutputAfterOpen() {
            if (!failOpen)
                videoOutputConfigurationAttempted = true;
        }

        @Override
        protected void configureStreamControlsAfterOpen() {
            streamControlConfigurationAttempted = true;
        }

        @Override
        protected void registerRecoveredInterfaces() {
            recoveredInterfacesRegistered = true;
        }

        @Override
        protected void stopStream() {
            // No native FFmpeg processor is used by these lifecycle tests.
        }

        private Boolean currentConnectionStatus() {
            if (connectionStatusOutput == null || connectionStatusOutput.getLatestRecord() == null)
                return null;
            return connectionStatusOutput.getLatestRecord().getBooleanValue(1);
        }
    }
}
