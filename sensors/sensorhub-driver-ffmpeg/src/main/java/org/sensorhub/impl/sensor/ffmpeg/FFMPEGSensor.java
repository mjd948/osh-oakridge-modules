/***************************** BEGIN LICENSE BLOCK ***************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 Copyright (C) 2021 Botts Innovative Research, Inc. All Rights Reserved.

 ******************************* END LICENSE BLOCK ***************************/
package org.sensorhub.impl.sensor.ffmpeg;

import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.impl.sensor.ffmpeg.config.FFMPEGConfig;
import org.sensorhub.mpegts.MpegTsProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Sensor driver that can read video data that is compatible with FFMPEG.
 *
 *
 * @author Drew Botts
 * @since Feb. 2023
 */
public class FFMPEGSensor extends FFMPEGSensorBase<FFMPEGConfig> {

    /** Debug logger */
    private static final Logger logger = LoggerFactory.getLogger(FFMPEGSensor.class);

    static final long DEFAULT_RECONNECT_PERIOD_MS = 2_000L;
    static final long MAX_RECONNECT_BACKOFF_MS = 60_000L;
    static final long STABLE_CONNECTION_RESET_MS = 30_000L;
    static final int RECONNECT_LOG_BURST_LIMIT = 3;
    static final long RECONNECT_LOG_MIN_INTERVAL_MS = 60_000L;
    static final long POST_CONNECT_STATUS_CONFIRMATION_DELAY_MS = 1_500L;

    private final Object reconnectLock = new Object();
    private Thread streamMonitorThread;
    private ScheduledExecutorService reconnectExecutor;
    private ScheduledFuture<?> reconnectTask;
    private ScheduledFuture<?> connectionStatusHeartbeatTask;
    private ScheduledFuture<?> postConnectStatusTask;
    private boolean reconnectEnabled;
    private int currentReconnect;
    private int reconnectBackoffStep;
    private long connectedAtNanos;
    private boolean hasConnectedTimestamp;
    private int reconnectNoticeBurstCount;
    private int suppressedReconnectNotices;
    private long lastReconnectNoticeNanos;
    private boolean hasLastReconnectNotice;
    private long lastScheduledReconnectDelayMs;
    private int emittedReconnectNoticeCount;
    private int heartbeatTickCount;
    long postConnectStatusDelayMs = POST_CONNECT_STATUS_CONFIRMATION_DELAY_MS;
    long maxReconnectBackoffMs = MAX_RECONNECT_BACKOFF_MS;
    long stableConnectionResetMs = STABLE_CONNECTION_RESET_MS;
    long reconnectLogMinIntervalMs = RECONNECT_LOG_MIN_INTERVAL_MS;
    LongSupplier nanoClock = System::nanoTime;

    @Override
    protected void doInit() throws SensorHubException {
        disableReconnect();
        super.doInit();
        synchronized (reconnectLock) {
            currentReconnect = 0;
            resetFlapContainmentStateLocked();
        }

        // We need the background thread here since we start reading the video data immediately in order to determine
        // the video size.
        setupExecutor();

    }
    
    @Override
    protected void doStart() throws SensorHubException {
        super.doStart();
        enableReconnect();
        // Start up the background thread if it's not already going. Normally doInit() will have just been called, so
        // this is redundant (but harmless). But if the user has stopped the sensor and re-started it, then this call
        // is necessary.
        setupExecutor();

        // Make sure the stream is already open. (If the sensor has been previously started, then stopped, then the
        // stream won't be open.)

        // Clear any status left by a previous run before attempting to open the
        // source. Online is published only after both openStream() and startStream()
        // complete successfully.
        publishConnectionStatus(false);
        try {
            openStream();
            configureVideoOutputAfterOpen();
            configureStreamControlsAfterOpen();
            if (streamInterfacesDeferred) {
                registerRecoveredInterfaces();
                streamInterfacesDeferred = false;
            }

            // Some preliminary data was read from the stream in doInit(), but this call makes it start processing all
            // the frames.
            startStream();
        } catch (SensorHubException e) {
            boolean shouldRecord;
            synchronized (reconnectLock) {
                shouldRecord = reconnectEnabled;
            }
            if (shouldRecord) {
                recordConnectionError(e);
            }
            discardFailedStream();
            scheduleReconnect(e);
            return;
        }
        synchronized (reconnectLock) {
            if (!reconnectEnabled) {
                discardFailedStream();
                return;
            }
            currentReconnect = 0;
            connectedAtNanos = nanoClock.getAsLong();
            hasConnectedTimestamp = true;
        }
        publishConnectionStatus(true);
        schedulePostConnectStatusConfirmation();

        startStreamMonitor(mpegTsProcessor);
    }

    void enableReconnect() {
        synchronized (reconnectLock) {
            reconnectEnabled = true;
            if (reconnectExecutor == null || reconnectExecutor.isShutdown()) {
                reconnectExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "ffmpeg-reconnect-" + getLocalID());
                    thread.setDaemon(true);
                    return thread;
                });
            }
            if (connectionStatusHeartbeatTask == null || connectionStatusHeartbeatTask.isDone()) {
                heartbeatTickCount = 0;
                connectionStatusHeartbeatTask = reconnectExecutor.scheduleAtFixedRate(
                        this::runConnectionStatusHeartbeat,
                        CONNECTION_STATUS_HEARTBEAT_PERIOD_SECONDS,
                        CONNECTION_STATUS_HEARTBEAT_PERIOD_SECONDS,
                        TimeUnit.SECONDS);
            }
        }
    }

    /**
     * Republishes the current status shortly after stream startup completes so
     * asynchronous datastream consumers registered by {@code DefaultSystemRegistry}
     * after a module/lane restart always persist the post-start {@code Online}
     * transition without waiting for the 15-minute background heartbeat cadence.
     */
    private void schedulePostConnectStatusConfirmation() {
        synchronized (reconnectLock) {
            if (!reconnectEnabled || reconnectExecutor == null || reconnectExecutor.isShutdown())
                return;
            if (postConnectStatusTask != null)
                postConnectStatusTask.cancel(false);
            long delayMs = Math.max(10L, postConnectStatusDelayMs);
            postConnectStatusTask = reconnectExecutor.schedule(() -> {
                synchronized (reconnectLock) {
                    postConnectStatusTask = null;
                    if (!reconnectEnabled)
                        return;
                    try {
                        publishConnectionStatusHeartbeat();
                    } catch (Exception e) {
                        logger.warn("Unable to publish post-connect FFmpeg connection-status confirmation", e);
                    }
                }
            }, delayMs, TimeUnit.MILLISECONDS);
        }
    }

    void runConnectionStatusHeartbeat() {
        synchronized (reconnectLock) {
            if (!reconnectEnabled)
                return;
            // State transitions (connect/disconnect) publish immediately via
            // publishConnectionStatus(boolean). Coalesce unchanged background
            // heartbeats to once every 30 ticks (15 minutes) so every 30-minute
            // stage partition receives a fresh status sample without writing
            // 400 redundant rows per minute across 200 cameras.
            if ((++heartbeatTickCount % 30) != 1)
                return;

            try {
                publishConnectionStatusHeartbeat();
            } catch (Exception e) {
                // Scheduled executors suppress future invocations when a task throws.
                logger.warn("Unable to publish FFmpeg connection-status heartbeat", e);
            }
        }
    }

    void scheduleReconnect(Exception cause) {
        synchronized (reconnectLock) {
            if (postConnectStatusTask != null) {
                postConnectStatusTask.cancel(false);
                postConnectStatusTask = null;
            }
        }
        publishConnectionStatus(false);
        final int attempt;
        final int maxAttempts;
        final long delayMillis;
        final String statusNotice;

        synchronized (reconnectLock) {
            if (!reconnectEnabled || (reconnectTask != null && !reconnectTask.isDone()))
                return;

            long nowNanos = nanoClock.getAsLong();
            if (hasConnectedTimestamp) {
                long uptimeMs = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, nowNanos - connectedAtNanos));
                connectedAtNanos = 0L;
                hasConnectedTimestamp = false;
                if (uptimeMs >= Math.max(0L, stableConnectionResetMs)) {
                    resetFlapContainmentStateLocked();
                }
            }

            maxAttempts = config.connectionConfig.reconnectAttempts;
            if (maxAttempts == 0 || (maxAttempts > 0 && currentReconnect >= maxAttempts)) {
                reconnectEnabled = false;
                reportStatus("Failed to connect after " + currentReconnect + " attempts.");
                if (cause != null)
                    reportError("Video input stream is unavailable", cause);
                stopAfterReconnectFailure();
                return;
            }

            attempt = ++currentReconnect;
            long baseDelayMillis = config.connectionConfig.reconnectPeriod > 0
                    ? config.connectionConfig.reconnectPeriod
                    : DEFAULT_RECONNECT_PERIOD_MS;
            delayMillis = computeBoundedBackoffDelayMs(baseDelayMillis, reconnectBackoffStep, maxReconnectBackoffMs);
            reconnectBackoffStep = Math.min(reconnectBackoffStep + 1, 30);
            lastScheduledReconnectDelayMs = delayMillis;

            String attemptLimit = maxAttempts < 0 ? "unlimited" : Integer.toString(maxAttempts);
            statusNotice = formatRateLimitedReconnectNoticeLocked(attempt, attemptLimit, delayMillis, nowNanos);

            reconnectTask = reconnectExecutor.schedule(() -> {
                synchronized (reconnectLock) {
                    reconnectTask = null;
                    if (!reconnectEnabled)
                        return;
                }

                attemptStreamReconnect();
            }, delayMillis, TimeUnit.MILLISECONDS);
        }

        if (statusNotice != null) {
            reportStatus(statusNotice);
            logger.warn("Camera {} reconnect scheduled: {}", getLocalID(), statusNotice);
        } else {
            logger.debug("Camera {} reconnect attempt {} scheduled in {} ms (rate-limited status)",
                    getLocalID(), attempt, delayMillis);
        }
    }

    static long computeBoundedBackoffDelayMs(long baseDelayMillis, int backoffStep, long maxBackoffMillis) {
        long safeBase = Math.max(1L, baseDelayMillis);
        long safeCap = Math.max(safeBase, maxBackoffMillis);
        int shift = Math.max(0, Math.min(backoffStep, 30));
        if (safeBase >= (safeCap >> shift)) {
            return safeCap;
        }
        return Math.min(safeCap, safeBase << shift);
    }

    private String formatRateLimitedReconnectNoticeLocked(
            int attempt, String attemptLimit, long delayMillis, long nowNanos) {
        boolean withinBurst = reconnectNoticeBurstCount < RECONNECT_LOG_BURST_LIMIT;
        long elapsedSinceLastMs = !hasLastReconnectNotice
                ? Long.MAX_VALUE
                : TimeUnit.NANOSECONDS.toMillis(Math.max(0L, nowNanos - lastReconnectNoticeNanos));
        boolean intervalElapsed = elapsedSinceLastMs >= Math.max(0L, reconnectLogMinIntervalMs);
        if (!withinBurst && !intervalElapsed) {
            suppressedReconnectNotices++;
            return null;
        }

        int suppressed = suppressedReconnectNotices;
        suppressedReconnectNotices = 0;
        reconnectNoticeBurstCount++;
        lastReconnectNoticeNanos = nowNanos;
        hasLastReconnectNotice = true;
        emittedReconnectNoticeCount++;

        String baseMessage = "Reconnect attempt " + attempt + "/" + attemptLimit + " in " + delayMillis + " ms";
        if (suppressed > 0) {
            return baseMessage + " (suppressed " + suppressed + " repeated reconnect notices)";
        }
        return baseMessage;
    }

    private void resetFlapContainmentStateLocked() {
        reconnectBackoffStep = 0;
        connectedAtNanos = 0L;
        hasConnectedTimestamp = false;
        reconnectNoticeBurstCount = 0;
        suppressedReconnectNotices = 0;
        lastReconnectNoticeNanos = 0L;
        hasLastReconnectNotice = false;
    }

    void attemptStreamReconnect() {
        synchronized (reconnectLock) {
            if (!reconnectEnabled)
                return;
        }

        try {
            stopStream();
            synchronized (reconnectLock) {
                if (!reconnectEnabled)
                    return;
            }
            setupExecutor();
            openStream();
            configureVideoOutputAfterOpen();
            configureStreamControlsAfterOpen();
            if (streamInterfacesDeferred) {
                registerRecoveredInterfaces();
                streamInterfacesDeferred = false;
            }
            startStream();
        } catch (Exception e) {
            boolean shouldRecord;
            synchronized (reconnectLock) {
                shouldRecord = reconnectEnabled;
            }
            if (shouldRecord) {
                recordConnectionError(e);
            }
            discardFailedStream();
            scheduleReconnect(e);
            return;
        }

        synchronized (reconnectLock) {
            if (!reconnectEnabled) {
                discardFailedStream();
                return;
            }
            currentReconnect = 0;
            connectedAtNanos = nanoClock.getAsLong();
            hasConnectedTimestamp = true;
        }
        publishConnectionStatus(true);
        schedulePostConnectStatusConfirmation();
        reportStatus("Connected to video input stream.");
        startStreamMonitor(mpegTsProcessor);
    }

    @Override
    protected boolean shouldRetainStreamLeaseOnFailure() {
        synchronized (reconnectLock) {
            return reconnectEnabled;
        }
    }

    private void stopAfterReconnectFailure() {
        try {
            getParentHub().getModuleRegistry().stopModuleAsync(this);
        } catch (SensorHubException e) {
            logger.error("Unable to stop FFmpeg module after reconnect attempts were exhausted", e);
        }
    }

    private void startStreamMonitor(MpegTsProcessor processor) {
        synchronized (reconnectLock) {
            if (!reconnectEnabled || processor == null)
                return;

            if (streamMonitorThread != null)
                streamMonitorThread.interrupt();

            streamMonitorThread = new Thread(() -> waitAndReconnect(processor),
                    "ffmpeg-stream-monitor-" + getLocalID());
            streamMonitorThread.setDaemon(true);
            streamMonitorThread.start();
        }
    }

    private void waitAndReconnect(MpegTsProcessor processor) {
        try {
            processor.join();
        } catch (InterruptedException e) {
            logger.debug("FFmpeg stream monitor interrupted.");
            Thread.currentThread().interrupt();
            return;
        }

        synchronized (reconnectLock) {
            if (!reconnectEnabled || processor != mpegTsProcessor)
                return;
            streamMonitorThread = null;
        }
        scheduleReconnect(null);
    }

    void disableReconnect() {
        Thread monitor;
        ScheduledExecutorService executor;
        ScheduledFuture<?> heartbeatTask;
        ScheduledFuture<?> postConnectTask;
        synchronized (reconnectLock) {
            reconnectEnabled = false;
            heartbeatTickCount = 0;
            resetFlapContainmentStateLocked();
            if (reconnectTask != null) {
                reconnectTask.cancel(true);
                reconnectTask = null;
            }
            postConnectTask = postConnectStatusTask;
            postConnectStatusTask = null;
            heartbeatTask = connectionStatusHeartbeatTask;
            connectionStatusHeartbeatTask = null;
            monitor = streamMonitorThread;
            streamMonitorThread = null;
            executor = reconnectExecutor;
            reconnectExecutor = null;
        }

        if (postConnectTask != null)
            postConnectTask.cancel(true);
        if (heartbeatTask != null)
            heartbeatTask.cancel(true);
        if (monitor != null)
            monitor.interrupt();
        if (executor != null)
            executor.shutdownNow();
    }

    @Override
    public void doStop() throws SensorHubException {
        disableReconnect();
        super.doStop();
    }

    int getReconnectAttemptCount() {
        synchronized (reconnectLock) {
            return currentReconnect;
        }
    }

    int getReconnectBackoffStep() {
        synchronized (reconnectLock) {
            return reconnectBackoffStep;
        }
    }

    long getLastScheduledReconnectDelayMs() {
        synchronized (reconnectLock) {
            return lastScheduledReconnectDelayMs;
        }
    }

    int getEmittedReconnectNoticeCount() {
        synchronized (reconnectLock) {
            return emittedReconnectNoticeCount;
        }
    }

    int getSuppressedReconnectNoticeCount() {
        synchronized (reconnectLock) {
            return suppressedReconnectNotices;
        }
    }

    boolean isReconnectPending() {
        synchronized (reconnectLock) {
            return reconnectTask != null && !reconnectTask.isDone();
        }
    }

    boolean isConnectionStatusHeartbeatPending() {
        synchronized (reconnectLock) {
            return connectionStatusHeartbeatTask != null && !connectionStatusHeartbeatTask.isDone();
        }
    }

    ScheduledFuture<?> getConnectionStatusHeartbeatTask() {
        synchronized (reconnectLock) {
            return connectionStatusHeartbeatTask;
        }
    }
}
