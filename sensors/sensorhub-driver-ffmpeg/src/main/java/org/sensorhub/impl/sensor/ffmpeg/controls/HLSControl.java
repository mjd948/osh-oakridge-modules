package org.sensorhub.impl.sensor.ffmpeg.controls;

import com.botts.api.service.bucket.IBucketService;
import com.botts.api.service.bucket.IBucketStore;
import net.opengis.swe.v20.*;
import org.bytedeco.ffmpeg.global.avcodec;
import org.sensorhub.api.command.*;
import org.sensorhub.api.datastore.DataStoreException;
import org.sensorhub.impl.sensor.AbstractSensorControl;
import org.sensorhub.impl.sensor.ffmpeg.FFMPEGSensorBase;
import org.sensorhub.impl.sensor.ffmpeg.MediaMtxSidecarManager;
import org.sensorhub.impl.sensor.ffmpeg.config.FFMPEGConfig;
import org.sensorhub.impl.sensor.ffmpeg.controls.hls.HlsStreamHandler;
import org.sensorhub.impl.sensor.ffmpeg.outputs.FileOutput;
import org.sensorhub.mpegts.DeliveryMode;
import org.sensorhub.mpegts.MpegTsProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vast.swe.SWEHelper;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

public class HLSControl<FFmpegConfigType extends FFMPEGConfig> extends AbstractSensorControl<FFMPEGSensorBase<FFmpegConfigType>> implements FFmpegControl, IStreamingControlInterfaceWithResult, HlsStreamHandler.MasterPlaylistRenderer {
    public static final String SENSOR_CONTROL_NAME = "ffmpegHlsControl";
    private static final String SENSOR_CONTROL_LABEL = "FFmpeg HLS Control";
    public static final String CMD_START_STREAM = "startStream";
    public static final String CMD_END_STREAM = "endStream";
    public static final String STREAM_CONTROL = "streamControl";
    //public static final String VIDEO_BUCKET = Constants.VIDEO_BUCKET;
    public static final String VIDEO_BUCKET = "videos";
    public static final String PRIMARY_PLAYLIST_NAME = HlsStreamHandler.PRIMARY_PLAYLIST_NAME;
    public static final String LOW_PLAYLIST_NAME = HlsStreamHandler.LOW_PLAYLIST_NAME;
    public static final String MASTER_PLAYLIST_NAME = HlsStreamHandler.MASTER_PLAYLIST_NAME;

    /**
     * Maximum duration a {@code GET .../low.m3u8} request will wait for an on-demand ABR substream
     * to connect, probe, and publish its first keyframe-aligned segment (covering hardware IP
     * cameras with 4+ second substream GOP intervals while aborting immediately on failure/stop).
     */
    public static final long SUBSTREAM_PLAYLIST_WAIT_MS = 6_500L;
    private static final long SUBSTREAM_PLAYLIST_POLL_INTERVAL_MS = 50L;
    static final long DEFAULT_HIGH_BANDWIDTH_BPS = 2_500_000L;
    static final long DEFAULT_LOW_BANDWIDTH_BPS = 450_000L;
    static final long HIGH_BANDWIDTH_FLOOR_720P_BPS = 1_200_000L;
    static final long HIGH_BANDWIDTH_FLOOR_1080P_BPS = 2_000_000L;
    static final long HIGH_BANDWIDTH_FLOOR_QHD_PLUS_BPS = 3_000_000L;
    static final long MIN_HIGH_OVER_LOW_BANDWIDTH_GAP_BPS = 100_000L;
    private static final long MIN_SUBSTREAM_CONNECT_TIMEOUT_MS = 2_000L;
    private static final long MAX_SUBSTREAM_CONNECT_TIMEOUT_MS = 5_000L;
    private static final long SUBSTREAM_STOP_WAIT_MS = 5_000L;

    private final IBucketStore bucketStore;
    private final HlsStreamHandler hlsHandler;
    private static final Map<IBucketService, WeakReference<HlsStreamHandler>> HLS_HANDLERS =
            new WeakHashMap<>();
    DataRecord commandData;
    DataRecord resultData;
    String fileName = "";
    Path filePath = Paths.get(VIDEO_BUCKET);
    private final FileOutput<?> fileOutput;
    private final Object substreamStateLock = new Object();
    private volatile boolean forceStopPending = false;
    private volatile String primaryPlaylistKey = "";
    private volatile String lowPlaylistKey = "";
    private volatile boolean dualStreamActive = false;
    private volatile SubstreamSession activeSubstream = null;

    private static final Logger logger = LoggerFactory.getLogger(HLSControl.class);
    private static final int MAX_HLS_CONTROL_THREADS = 16;
    private static final AtomicInteger HLS_THREAD_COUNTER = new AtomicInteger();
    private static final AtomicInteger HLS_SUBSTREAM_THREAD_COUNTER = new AtomicInteger();
    private static final ExecutorService HLS_CONTROL_EXECUTOR = createHlsControlExecutor();
    private static final ExecutorService HLS_SUBSTREAM_EXECUTOR = createHlsSubstreamExecutor();

    private static ExecutorService createHlsControlExecutor() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                MAX_HLS_CONTROL_THREADS,
                MAX_HLS_CONTROL_THREADS,
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                runnable -> {
                    Thread thread = new Thread(runnable, "OSCAR-hls-control-" + HLS_THREAD_COUNTER.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private static ExecutorService createHlsSubstreamExecutor() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                MAX_HLS_CONTROL_THREADS,
                MAX_HLS_CONTROL_THREADS,
                30L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                runnable -> {
                    Thread thread = new Thread(runnable, "OSCAR-hls-substream-" + HLS_SUBSTREAM_THREAD_COUNTER.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    public HLSControl(FFMPEGSensorBase<FFmpegConfigType> sensor, FileOutput<?> fileOutput) throws DataStoreException {
        super(SENSOR_CONTROL_NAME, sensor);

        this.fileOutput = fileOutput;


        IBucketService bucketService = sensor.getParentHub().getModuleRegistry()
                .getModuleByType(IBucketService.class);
        bucketStore = bucketService.getBucketStore();
        hlsHandler = resolveHlsHandler(bucketService);

        boolean videosBucketExists = bucketStore.bucketExists(VIDEO_BUCKET);
        if (!videosBucketExists) {
            bucketStore.createBucket(VIDEO_BUCKET);
        }
    }

    /**
     * Resolves exactly one handler per live bucket-service instance. Weak keys and values avoid
     * retaining a stopped hub/service through this process-wide registry, while synchronization
     * makes initialization atomic when many camera modules are constructed concurrently.
     */
    static HlsStreamHandler resolveHlsHandler(IBucketService service) {
        synchronized (HLS_HANDLERS) {
            WeakReference<HlsStreamHandler> reference = HLS_HANDLERS.get(service);
            HlsStreamHandler handler = reference != null ? reference.get() : null;
            if (handler == null) {
                handler = new HlsStreamHandler(service, VIDEO_BUCKET);
                service.registerObjectHandler(handler);
                HLS_HANDLERS.put(service, new WeakReference<>(handler));
            }
            return handler;
        }
    }

    @Override
    public FileOutput<?> getFileOutput() {
        return this.fileOutput;
    }

    public void init() {
        SWEHelper fac = new SWEHelper();

        commandData = fac.createRecord()
                .name(getName())
                .label(SENSOR_CONTROL_LABEL)
                .addField(STREAM_CONTROL, fac.createCategory()
                        .label("Stream Command")
                        .addAllowedValues(CMD_START_STREAM, CMD_END_STREAM)
                        .definition(SWEHelper.getPropertyUri("StreamControl"))
                        .build())
                .build();

        resultData = fac.createRecord().name("result")
                .addField("streamPath", fac.createText())
                .build();
    }


    @Override
    public DataComponent getCommandDescription() {
        return commandData;
    }

    /**
     * Marks the current HLS output for unconditional teardown on the next {@link #CMD_END_STREAM},
     * bypassing active-viewer retention during module shutdown or inactivity timeout cleanup.
     */
    public void prepareForceStop() {
        this.forceStopPending = true;
    }

    /**
     * Unconditionally tears down any active on-demand ABR substream session (for sensor stop / re-init
     * safety nets when {@link #CMD_END_STREAM} could not run to completion).
     */
    public void forceCleanupSubstream() {
        stopSubstreamSession();
    }

    @Override
    public String renderMasterPlaylist(long nowMillis) {
        if (!dualStreamActive || !fileOutput.isWriting() || fileOutput.hasWriteFailure()) {
            return null;
        }
        String pKey = this.primaryPlaylistKey;
        if (!isPlaylistReady(bucketStore, VIDEO_BUCKET, pKey)) {
            return null;
        }

        SubstreamSession sub = this.activeSubstream;
        String lKey = this.lowPlaylistKey;
        boolean lowReady = sub != null
                && sub.isHealthy()
                && isPlaylistReady(bucketStore, VIDEO_BUCKET, lKey);
        boolean substreamPending = sub != null && sub.isPending() && !lowReady;

        return renderMasterPlaylistState(
                true,
                lowReady,
                substreamPending,
                fileOutput.getEstimatedBitrateBps(),
                fileOutput.getVideoWidth(),
                fileOutput.getVideoHeight(),
                sub != null ? sub.getEstimatedBitrateBps() : 0L,
                sub != null ? sub.getVideoWidth() : 0,
                sub != null ? sub.getVideoHeight() : 0);
    }

    @Override
    public boolean isSubstreamPending() {
        SubstreamSession sub = this.activeSubstream;
        if (!dualStreamActive || sub == null || !sub.isPending()) {
            return false;
        }
        return !isPlaylistReady(bucketStore, VIDEO_BUCKET, this.lowPlaylistKey);
    }

    @Override
    public boolean awaitSubstreamPlaylistReady(long maxWaitMs) {
        return awaitSubstreamPlaylistReady(
                substreamStateLock,
                () -> isPlaylistReady(bucketStore, VIDEO_BUCKET, this.lowPlaylistKey),
                this::isSubstreamActiveForWait,
                maxWaitMs,
                SUBSTREAM_PLAYLIST_POLL_INTERVAL_MS);
    }

    private boolean isSubstreamActiveForWait() {
        SubstreamSession sub = this.activeSubstream;
        return dualStreamActive && sub != null && sub.isPending();
    }

    static boolean awaitSubstreamPlaylistReady(
            Object stateLock,
            BooleanSupplier playlistReady,
            BooleanSupplier substreamActive,
            long maxWaitMs,
            long pollIntervalMs) {
        if (playlistReady.getAsBoolean()) {
            return true;
        }
        if (maxWaitMs <= 0L || !substreamActive.getAsBoolean()) {
            return false;
        }
        long clampedPollMs = Math.max(1L, Math.min(pollIntervalMs, 100L));
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxWaitMs);
        while (true) {
            if (playlistReady.getAsBoolean()) {
                return true;
            }
            if (!substreamActive.getAsBoolean()) {
                return false;
            }
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                return false;
            }
            long waitMs = Math.min(clampedPollMs, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
            boolean activeInsideLock;
            synchronized (stateLock) {
                activeInsideLock = substreamActive.getAsBoolean();
                if (activeInsideLock) {
                    try {
                        stateLock.wait(waitMs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
            }
            if (!activeInsideLock) {
                return false;
            }
        }
    }

    private void notifySubstreamStateChanged() {
        synchronized (substreamStateLock) {
            substreamStateLock.notifyAll();
        }
    }

    static String renderMasterPlaylistState(
            boolean primaryReady,
            boolean lowReady,
            boolean substreamPending,
            long highBitrateBps,
            int highWidth,
            int highHeight,
            long lowBitrateBps,
            int lowWidth,
            int lowHeight) {
        if (!primaryReady) {
            return null;
        }
        return formatMasterPlaylist(
                highBitrateBps,
                highWidth,
                highHeight,
                lowReady || substreamPending,
                lowBitrateBps,
                lowWidth,
                lowHeight);
    }

    /**
     * Returns a resolution-aware minimum {@code BANDWIDTH} floor (in bits/sec) for the High variant
     * in {@code master.m3u8}. Slow-GOP high-resolution cameras can report an artificially low early
     * bitrate sample before their first full GOP cycle completes; enforcing a pixel-area floor keeps
     * HLS ABR clients from misestimating High-variant cost and prematurely switching down to Low.
     */
    static long highBandwidthFloorBps(int width, int height) {
        if (width <= 0 || height <= 0) {
            return 0L;
        }
        long pixels = (long) width * (long) height;
        if (pixels >= 2560L * 1440L) {
            return HIGH_BANDWIDTH_FLOOR_QHD_PLUS_BPS;
        }
        if (pixels >= 1920L * 1080L) {
            return HIGH_BANDWIDTH_FLOOR_1080P_BPS;
        }
        if (pixels >= 1280L * 720L) {
            return HIGH_BANDWIDTH_FLOOR_720P_BPS;
        }
        return 0L;
    }

    static String formatMasterPlaylist(
            long highBitrateBps,
            int highWidth,
            int highHeight,
            boolean includeLowVariant,
            long lowBitrateBps,
            int lowWidth,
            int lowHeight) {
        long lowBw = lowBitrateBps > 0 ? lowBitrateBps : DEFAULT_LOW_BANDWIDTH_BPS;
        long baseHighBw = highBitrateBps > 0 ? highBitrateBps : DEFAULT_HIGH_BANDWIDTH_BPS;
        long highBw = Math.max(baseHighBw, highBandwidthFloorBps(highWidth, highHeight));
        if (includeLowVariant && highBw <= lowBw) {
            highBw = lowBw <= Long.MAX_VALUE - MIN_HIGH_OVER_LOW_BANDWIDTH_GAP_BPS
                    ? lowBw + MIN_HIGH_OVER_LOW_BANDWIDTH_GAP_BPS
                    : Long.MAX_VALUE;
        }
        StringBuilder playlist = new StringBuilder(256);
        playlist.append("#EXTM3U\n");
        playlist.append("#EXT-X-VERSION:6\n");
        playlist.append("#EXT-X-INDEPENDENT-SEGMENTS\n");
        playlist.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(highBw);
        if (highWidth > 0 && highHeight > 0) {
            playlist.append(",RESOLUTION=").append(highWidth).append('x').append(highHeight);
        }
        playlist.append(",NAME=\"High\"\n");
        playlist.append(PRIMARY_PLAYLIST_NAME).append('\n');

        if (includeLowVariant) {
            playlist.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(lowBw);
            if (lowWidth > 0 && lowHeight > 0) {
                playlist.append(",RESOLUTION=").append(lowWidth).append('x').append(lowHeight);
            }
            playlist.append(",NAME=\"Low\"\n");
            playlist.append(LOW_PLAYLIST_NAME).append('\n');
        }
        return playlist.toString();
    }

    private static boolean isPlaylistReady(IBucketStore store, String bucketName, String objectKey) {
        if (store == null || objectKey == null || objectKey.isBlank()) {
            return false;
        }
        try {
            return store.objectExists(bucketName, objectKey) && store.getObjectSize(bucketName, objectKey) > 0;
        } catch (DataStoreException e) {
            return false;
        }
    }

    private String resolveConfiguredLowBitrateUrl() {
        var cfg = parentSensor != null ? parentSensor.getConfiguration() : null;
        if (cfg == null || cfg.connection == null || cfg.connection.lowBitrateConnectionString == null) {
            return null;
        }
        String trimmed = cfg.connection.lowBitrateConnectionString.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private void resetActiveStreamState() {
        fileName = "";
        primaryPlaylistKey = "";
        lowPlaylistKey = "";
        dualStreamActive = false;
        notifySubstreamStateChanged();
    }

    private void stopSubstreamSession() {
        SubstreamSession session = this.activeSubstream;
        this.activeSubstream = null;
        notifySubstreamStateChanged();
        if (session != null) {
            session.stop();
        }
    }

    @Override
    public CompletableFuture<ICommandStatus> submitCommand(ICommandData command) {
        return CompletableFuture.supplyAsync(() -> executeCommand(command), HLS_CONTROL_EXECUTOR);
    }

    private synchronized ICommandStatus executeCommand(ICommandData command) {
            boolean commandStatus = true;
            boolean reportFileName = false;
            String failureMessage = null;
            //DataRecord commandData = this.commandData.copy();
            //commandData.setData(command.getParams());
            var selected = command.getParams().getStringValue();

            if (selected == null) {
                commandStatus = false;
                failureMessage = "No stream command was selected";
            }

            else if (selected.equals(CMD_START_STREAM)) {
                if (fileOutput.isWriting() && !fileOutput.hasWriteFailure()) {
                    commandStatus = true;
                    reportFileName = true;
                }
                else {
                    if (fileOutput.isWriting() && fileOutput.hasWriteFailure()) {
                        try {
                            closeActiveHlsOutput();
                        } catch (Exception ignored) {
                            // Best-effort cleanup of broken output before attempting a fresh start.
                        } finally {
                            stopSubstreamSession();
                            cleanupHlsResources(fileName);
                            resetActiveStreamState();
                            forceStopPending = false;
                        }
                    }
                    if (!parentSensor.isStreamReady()) {
                        commandStatus = false;
                        failureMessage = "Video input stream is not available";
                    } else {
                        String lowBitrateUrl = resolveConfiguredLowBitrateUrl();
                        boolean useDualStream = lowBitrateUrl != null;
                        String sanitizedUid = parentSensor.getUniqueIdentifier().replace(':', '-');
                        String streamDir = "streams/" + sanitizedUid;
                        String primaryKey = streamDir + "/" + PRIMARY_PLAYLIST_NAME;
                        String lowKey = streamDir + "/" + LOW_PLAYLIST_NAME;
                        String canonicalKey = useDualStream
                                ? (streamDir + "/" + MASTER_PLAYLIST_NAME)
                                : primaryKey;
                        filePath = Paths.get("streams", sanitizedUid,
                                useDualStream ? MASTER_PLAYLIST_NAME : PRIMARY_PLAYLIST_NAME);
                        fileName = canonicalKey;
                        forceStopPending = false;
                        try {
                            // Remove artifacts left by an interrupted prior stream, then prepare a
                            // validated filesystem target without creating a zero-byte manifest.
                            // The HLS muxer publishes its first real playlist atomically after it has
                            // completed a keyframe-aligned media segment.
                            stopSubstreamSession();
                            cleanupHlsResources(canonicalKey);
                            String primaryUri = bucketStore.getWritableResourceURI(VIDEO_BUCKET, primaryKey);
                            this.fileOutput.openFile(primaryUri);
                            this.primaryPlaylistKey = primaryKey;
                            this.lowPlaylistKey = useDualStream ? lowKey : "";
                            this.dualStreamActive = useDualStream;

                            if (useDualStream) {
                                launchSubstreamBestEffort(lowBitrateUrl, lowKey);
                            }

                            hlsHandler.addControl(canonicalKey, this);
                            this.parentSensor.reportStatus("Writing video stream: " + canonicalKey);
                            reportFileName = true;
                            commandStatus = true;
                            //fileOutput.publish(uri);
                        } catch (Exception e) {
                            logger.error("Exception while opening HLS output", e);
                            if (fileOutput.isWriting()) {
                                try {
                                    closeActiveHlsOutput();
                                } catch (Exception ignored) {
                                }
                            }
                            stopSubstreamSession();
                            cleanupHlsResources(canonicalKey);
                            resetActiveStreamState();
                            commandStatus = false;
                            failureMessage = "Unable to start HLS stream: " + e.getMessage();
                        }
                    }
                }
            } else if (selected.equals(CMD_END_STREAM)) {
                String closingFileName = fileName;
                boolean forced = forceStopPending;
                if (!fileOutput.isWriting()) {
                    stopSubstreamSession();
                    forceStopPending = false;
                    commandStatus = false;
                    failureMessage = "HLS stream is not active";
                } else if (!forced && !fileOutput.hasWriteFailure() && hlsHandler.hasActiveViewers(closingFileName)) {
                    // Another operator still holds an active viewer lease on this shared HLS
                    // playlist; keep FFmpeg muxing until the last viewer leaves or ages out.
                    commandStatus = true;
                    reportFileName = false;
                } else {
                    try {
                        // A user can navigate away before the first keyframe reaches the HLS
                        // muxer. That is a successful cancellation, not an empty-recording
                        // failure. Close at the listener's generation boundary so callbacks
                        // accepted by this stream cannot leak into a rapid restart. Real write,
                        // trailer, and native cleanup failures still propagate from cancelFile.
                        closeActiveHlsOutput();
                        stopSubstreamSession();
                        this.parentSensor.reportStatus("Closing video stream: " + closingFileName);
                        commandStatus = true;
                        reportFileName = false;
                    } catch (Exception e) {
                        logger.error("Exception while closing HLS output", e);
                        commandStatus = false;
                        failureMessage = "Unable to stop HLS stream: " + e.getMessage();
                    } finally {
                        // FileOutput has already stopped writing even when trailer/close reports an
                        // error. Always tear down any substream, unregister the handler, and remove
                        // all manifests/segments so a failed close cannot leave stale artifacts.
                        stopSubstreamSession();
                        cleanupHlsResources(closingFileName);
                        resetActiveStreamState();
                        forceStopPending = false;
                    }
                }
            } else {
                commandStatus = false;
                failureMessage = "Unsupported stream command: " + selected;
            }

            CommandStatus.Builder status = new CommandStatus.Builder()
                    .withCommand(command.getID())
                    .withStatusCode(commandStatus ? ICommandStatus.CommandStatusCode.ACCEPTED : ICommandStatus.CommandStatusCode.FAILED);
            if (failureMessage != null)
                status.withMessage(failureMessage);
            if (commandStatus && reportFileName) {
                // The manifest is intentionally absent until FFmpeg completes its first media
                // segment, so an existence-checking URI lookup cannot be used here. The object
                // key was already validated by getWritableResourceURI before the stream opened.
                resultData.renewDataBlock();
                resultData.getData().setStringValue(VIDEO_BUCKET + "/" + fileName);
                ICommandResult result = CommandResult.withData(resultData.getData());
                status.withResult(result);
            }
            return status.build();
    }

    private void launchSubstreamBestEffort(String lowBitrateUrl, String lowKey) {
        try {
            String lowUri = bucketStore.getWritableResourceURI(VIDEO_BUCKET, lowKey);
            var cfg = parentSensor.getConfiguration();
            boolean useTcp = cfg != null && cfg.connection != null && cfg.connection.useTCP;
            long connectTimeoutMs = cfg != null && cfg.connectionConfig != null
                    ? cfg.connectionConfig.connectTimeout : 4_500L;
            SubstreamSession session = new SubstreamSession(
                    lowBitrateUrl, lowKey, lowUri, useTcp, connectTimeoutMs, parentSensor);
            this.activeSubstream = session;
            notifySubstreamStateChanged();
            session.startAsync();
        } catch (Exception e) {
            notifySubstreamStateChanged();
            logger.warn("Unable to launch low-bandwidth HLS substream for {} ({}); continuing with primary stream only",
                    lowKey, MediaMtxSidecarManager.redactCredentials(lowBitrateUrl), e);
        }
    }

    private void closeActiveHlsOutput() throws Exception {
        var processor = this.parentSensor.getProcessor();
        if (processor == null) {
            this.fileOutput.cancelFile();
        } else {
            processor.executeAfterPendingVideoData(fileOutput, () -> {
                fileOutput.cancelFile();
                return null;
            });
        }
    }

    private void cleanupHlsResources(String streamName) {
        if (streamName == null || streamName.isBlank()) {
            return;
        }

        hlsHandler.removeControl(streamName, this);
        try {
            var matchingObjects = listMatchingHlsObjects(bucketStore, VIDEO_BUCKET, streamName);
            for (String hlsFile : matchingObjects) {
                bucketStore.deleteObject(VIDEO_BUCKET, hlsFile);
            }
        } catch (Exception cleanupError) {
            logger.warn("Exception during HLS cleanup for {}", streamName, cleanupError);
        }
    }

    private static final int HLS_LIST_PAGE_SIZE = 500;
    private static final int HLS_LIST_MAX_PAGES = 200;

    static List<String> listMatchingHlsObjects(
            IBucketStore bucketStore, String bucketName, String streamName) throws DataStoreException {
        if (bucketStore == null || streamName == null || streamName.isBlank()) {
            return List.of();
        }
        String normalizedStreamName = streamName.trim().replace('\\', '/');
        while (normalizedStreamName.startsWith("/")) {
            normalizedStreamName = normalizedStreamName.substring(1);
        }
        if (normalizedStreamName.isEmpty()) {
            return List.of();
        }
        int lastSlash = normalizedStreamName.lastIndexOf('/');
        String streamPrefix;
        if (lastSlash > 0) {
            // Scope cleanup to the entire stream directory (streams/<uid>/) so primary live.*,
            // low-bandwidth substream low.*, master.m3u8, and FFmpeg temp_file artifacts are all
            // removed without ever scanning outside this camera's HLS directory.
            streamPrefix = normalizedStreamName.substring(0, lastSlash + 1);
        } else {
            int extensionIndex = normalizedStreamName.lastIndexOf('.');
            streamPrefix = (extensionIndex > 0)
                    ? normalizedStreamName.substring(0, extensionIndex)
                    : normalizedStreamName;
        }
        if (streamPrefix.isEmpty()) {
            return List.of();
        }

        List<String> matched = new ArrayList<>();
        String cursor = "";
        for (int pageNum = 0; pageNum < HLS_LIST_MAX_PAGES; pageNum++) {
            IBucketStore.ObjectListingPage page = bucketStore.listObjectsPage(
                    bucketName, streamPrefix, cursor, HLS_LIST_PAGE_SIZE);
            if (page == null || page.keys() == null || page.keys().isEmpty()) {
                break;
            }
            for (String key : page.keys()) {
                if (key == null) {
                    continue;
                }
                String normalizedKey = key.replace('\\', '/');
                if (normalizedKey.startsWith(streamPrefix) && isHlsArtifactKey(normalizedKey)) {
                    matched.add(key);
                }
            }
            if (!page.truncated() || page.nextCursor() == null || page.nextCursor().equals(cursor)) {
                break;
            }
            cursor = page.nextCursor();
        }
        return List.copyOf(matched);
    }

    private static boolean isHlsArtifactKey(String normalizedKey) {
        String lower = normalizedKey.toLowerCase(Locale.ROOT);
        return lower.endsWith(".m3u8")
                || lower.endsWith(".ts")
                || lower.endsWith(".m3u8.tmp")
                || lower.endsWith(".ts.tmp");
    }

    /**
     * Isolated, on-demand low-bandwidth RTSP substream session opened only while live HLS viewing
     * is active. Never performs server-side software transcoding (packet-copy H.264 only) and
     * never blocks or fails the primary high-bitrate stream.
     */
    private final class SubstreamSession {
        private final String rawSubstreamUrl;
        private final String lowPlaylistKey;
        private final String lowPlaylistUri;
        private final boolean useTcp;
        private final long connectTimeoutMs;
        private final FFMPEGSensorBase<FFmpegConfigType> sensor;
        private final String mediaMtxLeaseId = "hls-sub-" + UUID.randomUUID();
        private final AtomicBoolean startupClaimed = new AtomicBoolean(false);
        private final CountDownLatch initFinished = new CountDownLatch(1);
        private final Object teardownLock = new Object();

        private volatile boolean stopped = false;
        private volatile boolean failed = false;
        private volatile boolean started = false;
        private volatile boolean cleanedUp = false;
        private volatile MpegTsProcessor processor;
        private volatile FileOutput<FFmpegConfigType> subFileOutput;
        private volatile Future<?> startupFuture;

        SubstreamSession(
                String rawSubstreamUrl,
                String lowPlaylistKey,
                String lowPlaylistUri,
                boolean useTcp,
                long connectTimeoutMs,
                FFMPEGSensorBase<FFmpegConfigType> sensor) {
            this.rawSubstreamUrl = rawSubstreamUrl;
            this.lowPlaylistKey = lowPlaylistKey;
            this.lowPlaylistUri = lowPlaylistUri;
            this.useTcp = useTcp;
            this.connectTimeoutMs = connectTimeoutMs;
            this.sensor = sensor;
        }

        void startAsync() {
            this.startupFuture = HLS_SUBSTREAM_EXECUTOR.submit(this::runStartup);
        }

        private void runStartup() {
            if (!startupClaimed.compareAndSet(false, true)) {
                return;
            }
            boolean keepRunning = false;
            try {
                if (stopped) {
                    return;
                }
                long boundedTimeoutMs = Math.max(
                        MIN_SUBSTREAM_CONNECT_TIMEOUT_MS,
                        Math.min(connectTimeoutMs > 0 ? connectTimeoutMs : 4_500L, MAX_SUBSTREAM_CONNECT_TIMEOUT_MS));
                String resolvedUrl = MediaMtxSidecarManager.getInstance()
                        .acquireStream(mediaMtxLeaseId, rawSubstreamUrl, boundedTimeoutMs);
                if (stopped) {
                    return;
                }

                MpegTsProcessor localProc = new MpegTsProcessor(resolvedUrl, 0, false, useTcp);
                localProc.setTimeout(TimeUnit.MILLISECONDS.toMicros(boundedTimeoutMs));
                localProc.setFrameBuffer(0);
                this.processor = localProc;
                if (stopped) {
                    localProc.stopProcessingStream();
                    return;
                }

                if (!localProc.openStream()) {
                    throw new IOException("Unable to open low-bandwidth substream "
                            + MediaMtxSidecarManager.redactCredentials(rawSubstreamUrl));
                }
                if (stopped) {
                    localProc.stopProcessingStream();
                    return;
                }

                localProc.queryEmbeddedStreams();
                if (!localProc.hasVideoStream()) {
                    throw new IOException("Low-bandwidth substream has no usable video stream");
                }
                if (localProc.getCodecId() != avcodec.AV_CODEC_ID_H264) {
                    throw new IOException("Low-bandwidth substream codec (" + localProc.getCodecName()
                            + ") is not H.264; software transcoding is disabled for ABR substreams");
                }
                if (stopped) {
                    localProc.stopProcessingStream();
                    return;
                }

                FileOutput<FFmpegConfigType> localOut = new FileOutput<>(
                        sensor, "HLSSubstreamOutput", DeliveryMode.LIVE_ONLY);
                this.subFileOutput = localOut;
                localProc.addVideoDataBufferListener(localOut);
                localProc.processStream();
                if (stopped) {
                    localProc.stopProcessingStream();
                    return;
                }

                localOut.openFile(lowPlaylistUri, localProc);
                if (stopped) {
                    localProc.stopProcessingStream();
                    return;
                }

                this.started = true;
                keepRunning = true;
                logger.info("Started on-demand low-bandwidth HLS substream {} ({}x{})",
                        lowPlaylistKey, localOut.getVideoWidth(), localOut.getVideoHeight());
            } catch (Exception e) {
                if (!stopped) {
                    failed = true;
                    logger.warn("Low-bandwidth HLS substream {} failed ({}); continuing with primary stream only",
                            lowPlaylistKey, MediaMtxSidecarManager.redactCredentials(rawSubstreamUrl), e);
                }
            } finally {
                if (!keepRunning && !stopped) {
                    failed = true;
                }
                initFinished.countDown();
                notifySubstreamStateChanged();
                if (!keepRunning) {
                    // Clear interrupt status if stop() cancelled startupFuture so join/cleanup completes cleanly.
                    Thread.interrupted();
                    teardownResources();
                }
            }
        }

        void stop() {
            stopped = true;
            notifySubstreamStateChanged();
            boolean claimedBeforeStart = startupClaimed.compareAndSet(false, true);
            MpegTsProcessor proc = this.processor;
            if (proc != null) {
                proc.stopProcessingStream();
            }
            Future<?> future = this.startupFuture;
            if (future != null && !future.isDone()) {
                future.cancel(true);
            }
            if (!claimedBeforeStart) {
                try {
                    if (!initFinished.await(SUBSTREAM_STOP_WAIT_MS, TimeUnit.MILLISECONDS)) {
                        logger.warn("Timed out waiting for HLS substream {} startup to exit before teardown",
                                lowPlaylistKey);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            teardownResources();
        }

        private void teardownResources() {
            synchronized (teardownLock) {
                if (cleanedUp) {
                    return;
                }
                cleanedUp = true;

                FileOutput<?> localOut = this.subFileOutput;
                MpegTsProcessor localProc = this.processor;

                if (localOut != null && localOut.isWriting()) {
                    try {
                        if (localProc != null) {
                            localProc.executeAfterPendingVideoData(localOut, () -> {
                                localOut.cancelFile();
                                return null;
                            });
                        } else {
                            localOut.cancelFile();
                        }
                    } catch (Exception e) {
                        logger.debug("Error cancelling HLS substream FileOutput for {}", lowPlaylistKey, e);
                        try {
                            localOut.cancelFile();
                        } catch (Exception ignored) {
                        }
                    }
                }

                if (localProc != null) {
                    try {
                        localProc.stopProcessingStream();
                        if (localProc.isAlive()) {
                            localProc.join(SUBSTREAM_STOP_WAIT_MS);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } catch (Exception e) {
                        logger.debug("Error stopping HLS substream processor for {}", lowPlaylistKey, e);
                    } finally {
                        try {
                            localProc.closeStream();
                        } catch (Exception e) {
                            logger.debug("Error closing HLS substream processor for {}", lowPlaylistKey, e);
                        }
                    }
                }

                try {
                    MediaMtxSidecarManager.getInstance().releaseStream(mediaMtxLeaseId);
                } catch (Exception e) {
                    logger.debug("Error releasing MediaMTX lease for HLS substream {}", lowPlaylistKey, e);
                }

                this.subFileOutput = null;
                this.processor = null;
            }
        }

        boolean isHealthy() {
            MpegTsProcessor localProc = this.processor;
            FileOutput<?> localOut = this.subFileOutput;
            return started
                    && !stopped
                    && !failed
                    && localProc != null
                    && localProc.isStreamOpen()
                    && localProc.isAlive()
                    && localOut != null
                    && localOut.isWriting()
                    && !localOut.hasWriteFailure();
        }

        boolean isFailed() {
            return failed;
        }

        boolean isStopped() {
            return stopped;
        }

        boolean isPending() {
            if (failed || stopped) {
                return false;
            }
            return !started || isHealthy();
        }

        int getVideoWidth() {
            FileOutput<?> localOut = this.subFileOutput;
            return localOut != null ? localOut.getVideoWidth() : 0;
        }

        int getVideoHeight() {
            FileOutput<?> localOut = this.subFileOutput;
            return localOut != null ? localOut.getVideoHeight() : 0;
        }

        long getEstimatedBitrateBps() {
            FileOutput<?> localOut = this.subFileOutput;
            return localOut != null ? localOut.getEstimatedBitrateBps() : 0L;
        }
    }

    @Override
    public DataComponent getResultDescription() {
        return resultData;
    }
}
