package org.sensorhub.impl.sensor.ffmpeg.controls.hls;

import com.botts.api.service.bucket.IBucketService;
import com.botts.api.service.bucket.IBucketStore;
import com.botts.api.service.bucket.IObjectHandler;
import com.botts.impl.service.bucket.util.InvalidRequestException;
import com.botts.impl.service.bucket.util.RequestContext;
import org.junit.After;
import org.junit.Test;
import org.sensorhub.impl.sensor.ffmpeg.controls.HLSControl;

import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class HlsStreamHandlerTest {

    private static final String STREAM_KEY = "streams/camera/live.m3u8";
    private final List<TestBucketService> services = new ArrayList<>();

    @After
    public void stopSchedulers() {
        services.forEach(TestBucketService::shutdown);
    }

    @Test
    public void authorizedMissingManifestRefreshesOnlyTheVideoStream() throws Exception {
        TestStore store = new TestStore();
        store.exists = false;
        TestBucketService service = service(store);
        TestableHlsStreamHandler handler = new TestableHlsStreamHandler(service, "videos");
        // Disable wall-clock cleanup; this test drives timeout boundaries explicitly.
        service.shutdown();
        handler.addControl(STREAM_KEY, null);
        assertTrue(handler.refreshManifestActivity("videos", STREAM_KEY, 1L));

        InvalidRequestException missing = expectInvalidRequest(() ->
                handler.doGet(context("videos", STREAM_KEY, acceptingResponse())));
        assertEquals(InvalidRequestException.ErrorCode.NOT_FOUND, missing.getErrorCode());
        assertEquals(1, handler.permissionChecks);
        long refreshedAt = handler.getLastAccessMillis(STREAM_KEY);
        assertTrue(refreshedAt > 1L);

        InvalidRequestException otherBucketMissing = expectInvalidRequest(() ->
                handler.doGet(context("archive", STREAM_KEY, acceptingResponse())));
        assertEquals(InvalidRequestException.ErrorCode.NOT_FOUND, otherBucketMissing.getErrorCode());
        assertEquals(2, handler.permissionChecks);
        assertEquals("A request for the same key in another bucket must not refresh HLS activity",
                refreshedAt, handler.getLastAccessMillis(STREAM_KEY));

        handler.cleanupInactiveStreams(refreshedAt + HlsStreamHandler.STREAM_TIMEOUT_MS - 1);
        assertTrue(handler.isActiveStream(STREAM_KEY));

        // Model a manifest request winning a race with a cleanup pass based on the previous
        // deadline: the refreshed activity record must survive that stale cleanup deadline.
        long racedRefresh = refreshedAt + HlsStreamHandler.STREAM_TIMEOUT_MS + 1;
        assertTrue(handler.refreshManifestActivity("videos", STREAM_KEY, racedRefresh));
        handler.cleanupInactiveStreams(refreshedAt + HlsStreamHandler.STREAM_TIMEOUT_MS);
        assertTrue(handler.isActiveStream(STREAM_KEY));
        assertEquals(racedRefresh, handler.getLastAccessMillis(STREAM_KEY));

        handler.cleanupInactiveStreams(racedRefresh + HlsStreamHandler.STREAM_TIMEOUT_MS);
        assertFalse("An unrequested stream must still age out after 30 seconds",
                handler.isActiveStream(STREAM_KEY));
    }

    @Test
    public void closesObjectInputStreamWhenResponseTransferFails() throws Exception {
        TestStore store = new TestStore();
        store.exists = true;
        store.data = new CloseTrackingInputStream(new byte[]{1, 2, 3});
        TestBucketService service = service(store);
        TestableHlsStreamHandler handler = new TestableHlsStreamHandler(service, "videos");
        service.shutdown();

        try {
            handler.doGet(context("videos", STREAM_KEY, failingResponse()));
            fail("Expected the client response write to fail");
        } catch (IOException expected) {
            assertEquals("client disconnected", expected.getMessage());
        }

        assertTrue("The bucket object stream must close when transferTo fails", store.data.closed);
    }

    @Test
    public void emptyManifestIsNotServedAsAReadyPlaylist() throws Exception {
        TestStore store = new TestStore();
        store.exists = true;
        store.data = new CloseTrackingInputStream(new byte[0]);
        TestBucketService service = service(store);
        TestableHlsStreamHandler handler = new TestableHlsStreamHandler(service, "videos");
        service.shutdown();
        handler.addControl(STREAM_KEY, null);

        InvalidRequestException empty = expectInvalidRequest(() ->
                handler.doGet(context("videos", STREAM_KEY, acceptingResponse())));

        assertEquals(InvalidRequestException.ErrorCode.NOT_FOUND, empty.getErrorCode());
        assertEquals(1, handler.permissionChecks);
        assertTrue("An empty-manifest poll should still keep the live stream active",
                handler.isActiveStream(STREAM_KEY));
    }

    @Test
    public void cleanupTaskEndsWithBucketServiceExecutor() throws Exception {
        TestBucketService service = service(new TestStore());

        new TestableHlsStreamHandler(service, "videos");

        assertEquals(1, service.scheduledTaskCount());
        service.shutdown();
        assertTrue(service.awaitTermination());
        assertEquals("The service scheduler must not retain a stopped HLS handler",
                0, service.scheduledTaskCount());
    }

    @Test
    public void retainsSharedStreamAcrossMultipleViewerLeasesUntilLastViewerClosesOrAgesOut() throws Exception {
        TestStore store = new TestStore();
        store.exists = true;
        store.data = new CloseTrackingInputStream("#EXTM3U\n".getBytes());
        TestBucketService service = service(store);
        TestableHlsStreamHandler handler = new TestableHlsStreamHandler(service, "videos");
        service.shutdown();
        handler.addControl(STREAM_KEY, null);

        assertFalse(handler.hasActiveViewers(STREAM_KEY, 1_000L));

        handler.doGet(contextWithHeaders("videos", STREAM_KEY, acceptingResponse(),
                java.util.Map.of(HlsStreamHandler.VIEWER_ID_HEADER, "viewer-a",
                        HlsStreamHandler.VIEWER_STATE_HEADER, HlsStreamHandler.VIEWER_STATE_HEARTBEAT)));
        handler.doGet(contextWithHeaders("videos", STREAM_KEY, acceptingResponse(),
                java.util.Map.of(HlsStreamHandler.VIEWER_ID_HEADER, "viewer-b",
                        HlsStreamHandler.VIEWER_STATE_HEADER, HlsStreamHandler.VIEWER_STATE_HEARTBEAT)));

        long now = System.currentTimeMillis();
        assertTrue(handler.hasActiveViewers(STREAM_KEY, now));

        // Viewer A navigates away; Viewer B must keep the shared stream active.
        handler.doGet(contextWithHeaders("videos", STREAM_KEY, acceptingResponse(),
                java.util.Map.of(HlsStreamHandler.VIEWER_ID_HEADER, "viewer-a",
                        HlsStreamHandler.VIEWER_STATE_HEADER, HlsStreamHandler.VIEWER_STATE_CLOSING)));
        assertTrue("Stream must remain active while viewer-b still holds a lease",
                handler.hasActiveViewers(STREAM_KEY, now + 100L));

        // Out-of-order segment/manifest request from closed viewer-a must not resurrect its lease.
        handler.recordViewerLease("videos", STREAM_KEY, "viewer-a", now + 200L);

        // Viewer B navigates away; active viewers must drop to zero immediately.
        handler.doGet(contextWithHeaders("videos", STREAM_KEY, acceptingResponse(),
                java.util.Map.of(HlsStreamHandler.VIEWER_ID_HEADER, "viewer-b",
                        HlsStreamHandler.VIEWER_STATE_HEADER, HlsStreamHandler.VIEWER_STATE_CLOSING)));
        assertFalse("Stream must report zero active viewers once the last viewer closes",
                handler.hasActiveViewers(STREAM_KEY, now + 300L));

        // Unclosed viewer leases must also expire after VIEWER_LEASE_TTL_MS.
        handler.recordViewerLease("videos", STREAM_KEY, "viewer-c", 10_000L);
        assertTrue(handler.hasActiveViewers(STREAM_KEY, 10_000L + HlsStreamHandler.VIEWER_LEASE_TTL_MS - 1));
        assertFalse(handler.hasActiveViewers(STREAM_KEY, 10_000L + HlsStreamHandler.VIEWER_LEASE_TTL_MS));

        // Closing requests for an unregistered/inactive stream key must not create state
        // that blocks a subsequent registration of that stream.
        String inactiveKey = "streams/inactive-camera/live.m3u8";
        handler.releaseViewerLease("videos", inactiveKey, "viewer-stale", 20_000L);
        handler.addControl(inactiveKey, null);
        handler.recordViewerLease("videos", inactiveKey, "viewer-stale", 20_001L);
        assertTrue("Releasing a lease before a stream is active must not pre-populate closedViewersByStream",
                handler.hasActiveViewers(inactiveKey, 20_002L));
    }

    @Test
    public void normalizesWindowsAndPosixSeparatorsAcrossRegistrationAndRequests() throws Exception {
        String windowsKey = "streams\\camera\\live.m3u8";
        String windowsSegment = "streams\\camera\\seg001.ts";
        String posixSegment = "streams/camera/seg001.ts";

        TestStore store = new TestStore();
        store.exists = true;
        store.data = new CloseTrackingInputStream("#EXTM3U\n".getBytes());
        TestBucketService service = service(store);
        TestableHlsStreamHandler handler = new TestableHlsStreamHandler(service, "videos");
        service.shutdown();

        // Simulate Windows HLSControl registering backslash-delimited keys while HTTP requests use '/'.
        handler.addControl(windowsKey, null);
        assertTrue(handler.isActiveStream(STREAM_KEY));
        assertTrue(handler.isActiveStream(windowsKey));
        assertTrue(handler.refreshManifestActivity("videos", windowsKey, 1L));

        handler.doGet(contextWithHeaders("videos", STREAM_KEY, acceptingResponse(),
                java.util.Map.of(HlsStreamHandler.VIEWER_ID_HEADER, "viewer-win",
                        HlsStreamHandler.VIEWER_STATE_HEADER, HlsStreamHandler.VIEWER_STATE_HEARTBEAT)));
        assertTrue(handler.getLastAccessMillis(STREAM_KEY) > 1L);
        assertTrue(handler.getLastAccessMillis(windowsKey) > 1L);

        long now = System.currentTimeMillis();
        assertTrue(handler.hasActiveViewers(STREAM_KEY, now));
        assertTrue(handler.hasActiveViewers(windowsKey, now));

        // Segment requests in either separator format must resolve back to the registered live.m3u8 stream.
        handler.recordViewerLease("videos", posixSegment, "viewer-ts-posix", now);
        handler.recordViewerLease("videos", windowsSegment, "viewer-ts-win", now);
        handler.releaseViewerLease("videos", STREAM_KEY, "viewer-win", now);
        assertTrue(handler.hasActiveViewers(STREAM_KEY, now + 50L));

        handler.removeControl(windowsKey, null);
        assertFalse(handler.isActiveStream(STREAM_KEY));
        assertFalse(handler.hasActiveViewers(STREAM_KEY, now + 50L));
    }

    @Test
    public void setsNoStoreCacheControlOnBothManifestsAndSegments() throws Exception {
        TestStore store = new TestStore();
        store.exists = true;
        TestBucketService service = service(store);
        TestableHlsStreamHandler handler = new TestableHlsStreamHandler(service, "videos");
        service.shutdown();

        java.util.Map<String, String> manifestHeaders = new java.util.HashMap<>();
        store.data = new CloseTrackingInputStream("#EXTM3U\n".getBytes());
        handler.doGet(context("videos", STREAM_KEY, headerCapturingResponse(manifestHeaders)));
        assertEquals("no-store", manifestHeaders.get("Cache-Control"));

        java.util.Map<String, String> segmentHeaders = new java.util.HashMap<>();
        store.data = new CloseTrackingInputStream(new byte[]{0x47, 0x40, 0x00, 0x10});
        handler.doGet(context("videos", "streams/camera/live0.ts", headerCapturingResponse(segmentHeaders)));
        assertEquals("Live .ts segments must send Cache-Control: no-store to prevent stale restart collisions",
                "no-store", segmentHeaders.get("Cache-Control"));

        java.util.Map<String, String> lowManifestHeaders = new java.util.HashMap<>();
        store.data = new CloseTrackingInputStream("#EXTM3U\n".getBytes());
        handler.doGet(context("videos", "streams/camera/low.m3u8", headerCapturingResponse(lowManifestHeaders)));
        assertEquals("Low-bitrate substream manifest must send Cache-Control: no-store",
                "no-store", lowManifestHeaders.get("Cache-Control"));

        java.util.Map<String, String> lowSegmentHeaders = new java.util.HashMap<>();
        store.data = new CloseTrackingInputStream(new byte[]{0x47, 0x40, 0x00, 0x10});
        handler.doGet(context("videos", "streams/camera/low0.ts", headerCapturingResponse(lowSegmentHeaders)));
        assertEquals("Low-bitrate .ts segments must send Cache-Control: no-store",
                "no-store", lowSegmentHeaders.get("Cache-Control"));
    }

    @Test
    public void servesDynamicMasterPlaylistForDualStreamAndGracefulSingleStreamFallback() throws Exception {
        String masterKey = "streams/camera/master.m3u8";
        TestStore store = new TestStore();
        store.exists = false;
        TestBucketService service = service(store);
        TestableHlsStreamHandler handler = new TestableHlsStreamHandler(service, "videos");
        service.shutdown();

        java.util.concurrent.atomic.AtomicReference<String> renderedPlaylist =
                new java.util.concurrent.atomic.AtomicReference<>(null);
        handler.addControl(masterKey, null, now -> renderedPlaylist.get());
        assertTrue(handler.refreshManifestActivity("videos", masterKey, 1L));

        // 1. Not ready yet (primary waiting for initial keyframe) -> 404,
        //    but activity & viewer lease are still refreshed so hls.js retries keep the stream alive.
        InvalidRequestException notReady = expectInvalidRequest(() ->
                handler.doGet(contextWithHeaders("videos", masterKey, acceptingResponse(),
                        java.util.Map.of(HlsStreamHandler.VIEWER_ID_HEADER, "viewer-abr"))));
        assertEquals(InvalidRequestException.ErrorCode.NOT_FOUND, notReady.getErrorCode());
        assertTrue(handler.getLastAccessMillis(masterKey) > 1L);
        assertTrue(handler.hasActiveViewers(masterKey, System.currentTimeMillis()));

        // 2. Dual-stream master playlist ready -> served dynamically with no-store & HLS MIME type.
        String dualMaster = "#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-INDEPENDENT-SEGMENTS\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1920x1080,NAME=\"High\"\nlive.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=450000,RESOLUTION=640x360,NAME=\"Low\"\nlow.m3u8\n";
        renderedPlaylist.set(dualMaster);
        java.util.Map<String, String> dualHeaders = new java.util.HashMap<>();
        java.io.ByteArrayOutputStream dualBody = new java.io.ByteArrayOutputStream();
        handler.doGet(context("videos", masterKey, bodyAndHeaderCapturingResponse(dualHeaders, dualBody)));
        assertEquals("no-store", dualHeaders.get("Cache-Control"));
        assertEquals(HlsStreamHandler.HLS_PLAYLIST_MIME_TYPE, dualHeaders.get("Content-Type"));
        assertEquals(dualMaster, dualBody.toString(java.nio.charset.StandardCharsets.UTF_8));

        // 3. Graceful single-stream fallback when substream fails -> serves High-only master playlist.
        String highOnlyMaster = "#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-INDEPENDENT-SEGMENTS\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1920x1080,NAME=\"High\"\nlive.m3u8\n";
        renderedPlaylist.set(highOnlyMaster);
        java.util.Map<String, String> fallbackHeaders = new java.util.HashMap<>();
        java.io.ByteArrayOutputStream fallbackBody = new java.io.ByteArrayOutputStream();
        handler.doGet(context("videos", masterKey, bodyAndHeaderCapturingResponse(fallbackHeaders, fallbackBody)));
        assertEquals("no-store", fallbackHeaders.get("Cache-Control"));
        assertEquals(HlsStreamHandler.HLS_PLAYLIST_MIME_TYPE, fallbackHeaders.get("Content-Type"));
        assertEquals(highOnlyMaster, fallbackBody.toString(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    public void refreshesViewerLeaseAndInactivityAcrossAbrVariantPlaylistsAndSegments() throws Exception {
        String masterKey = "streams/camera/master.m3u8";
        String liveKey = "streams/camera/live.m3u8";
        String lowKey = "streams/camera/low.m3u8";
        String liveSeg = "streams/camera/live0.ts";
        String lowSeg = "streams/camera/low0.ts";

        TestStore store = new TestStore();
        store.exists = true;
        store.data = new CloseTrackingInputStream("#EXTM3U\n".getBytes());
        TestBucketService service = service(store);
        TestableHlsStreamHandler handler = new TestableHlsStreamHandler(service, "videos");
        service.shutdown();

        handler.addControl(masterKey, null, now -> "#EXTM3U\n");
        assertEquals(masterKey, handler.resolveStreamKey("videos", masterKey));
        assertEquals(masterKey, handler.resolveStreamKey("videos", liveKey));
        assertEquals(masterKey, handler.resolveStreamKey("videos", lowKey));
        assertEquals(masterKey, handler.resolveStreamKey("videos", liveSeg));
        assertEquals(masterKey, handler.resolveStreamKey("videos", lowSeg));
        assertEquals(masterKey, handler.resolveStreamKey("videos", "streams\\camera\\low42.ts"));

        // Rewind canonical access time, then switch client to low.m3u8 and low0.ts.
        assertTrue(handler.refreshManifestActivity("videos", masterKey, 1L));
        assertEquals(1L, handler.getLastAccessMillis(masterKey));

        store.data = new CloseTrackingInputStream("#EXTM3U\n".getBytes());
        handler.doGet(contextWithHeaders("videos", lowKey, acceptingResponse(),
                java.util.Map.of(HlsStreamHandler.VIEWER_ID_HEADER, "viewer-cellular")));
        long afterLowManifest = handler.getLastAccessMillis(masterKey);
        assertTrue("Fetching low.m3u8 must refresh canonical master.m3u8 activity timer",
                afterLowManifest > 1L);
        assertTrue("Fetching low.m3u8 must record viewer lease on canonical master.m3u8 key",
                handler.hasActiveViewers(masterKey, System.currentTimeMillis()));

        // Rewind again and verify low0.ts segment fetch refreshes BOTH inactivity timer & viewer lease.
        assertTrue(handler.refreshManifestActivity("videos", masterKey, 2L));
        store.data = new CloseTrackingInputStream(new byte[]{0x47, 0x40, 0x00, 0x10});
        handler.doGet(contextWithHeaders("videos", lowSeg, acceptingResponse(),
                java.util.Map.of(HlsStreamHandler.VIEWER_ID_HEADER, "viewer-cellular-2")));
        assertTrue("Fetching low0.ts must refresh canonical master.m3u8 activity timer",
                handler.getLastAccessMillis(masterKey) > 2L);

        // Closing first viewer on live.m3u8 leaves second viewer active on canonical master stream.
        handler.doGet(contextWithHeaders("videos", liveKey, acceptingResponse(),
                java.util.Map.of(HlsStreamHandler.VIEWER_ID_HEADER, "viewer-cellular",
                        HlsStreamHandler.VIEWER_STATE_HEADER, HlsStreamHandler.VIEWER_STATE_CLOSING)));
        assertTrue(handler.hasActiveViewers(masterKey, System.currentTimeMillis()));

        // Closing second viewer on low.m3u8 releases the final lease immediately.
        handler.doGet(contextWithHeaders("videos", lowKey, acceptingResponse(),
                java.util.Map.of(HlsStreamHandler.VIEWER_ID_HEADER, "viewer-cellular-2",
                        HlsStreamHandler.VIEWER_STATE_HEADER, HlsStreamHandler.VIEWER_STATE_CLOSING)));
        assertFalse(handler.hasActiveViewers(masterKey, System.currentTimeMillis()));
    }

    @Test
    public void waitsForWarmingSubstreamOnLowPlaylistAndServes200WithNoStore() throws Exception {
        String masterKey = "streams/camera/master.m3u8";
        String lowKey = "streams/camera/low.m3u8";
        String lowPlaylistBody = "#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.050000,\nlow0.ts\n";

        TestStore store = new TestStore();
        store.exists = false;
        TestBucketService service = service(store);
        TestableHlsStreamHandler handler = new TestableHlsStreamHandler(service, "videos");
        service.shutdown();

        Object stateLock = new Object();
        java.util.concurrent.atomic.AtomicBoolean substreamActive = new java.util.concurrent.atomic.AtomicBoolean(true);
        java.util.concurrent.atomic.AtomicLong observedMaxWaitMs = new java.util.concurrent.atomic.AtomicLong(-1L);
        java.util.concurrent.atomic.AtomicLong accessBeforeWait = new java.util.concurrent.atomic.AtomicLong(-1L);

        handler.addControl(masterKey, null, new HlsStreamHandler.MasterPlaylistRenderer() {
            @Override
            public String renderMasterPlaylist(long nowMillis) {
                return "#EXTM3U\n";
            }

            @Override
            public boolean isSubstreamPending() {
                return substreamActive.get() && !store.exists;
            }

            @Override
            public boolean awaitSubstreamPlaylistReady(long maxWaitMs) {
                observedMaxWaitMs.set(maxWaitMs);
                accessBeforeWait.set(handler.getLastAccessMillis(masterKey));
                long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxWaitMs);
                while (!store.exists && substreamActive.get()) {
                    long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                    if (remainingMs <= 0L) {
                        return false;
                    }
                    synchronized (stateLock) {
                        if (store.exists || !substreamActive.get()) {
                            break;
                        }
                        try {
                            stateLock.wait(Math.min(50L, remainingMs));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return false;
                        }
                    }
                }
                return store.exists;
            }
        });

        assertTrue(handler.refreshManifestActivity("videos", masterKey, 1L));

        Thread substreamPublisher = new Thread(() -> {
            try {
                Thread.sleep(150L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            store.data = new CloseTrackingInputStream(lowPlaylistBody.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            store.exists = true;
            synchronized (stateLock) {
                stateLock.notifyAll();
            }
        });
        substreamPublisher.start();

        java.util.Map<String, String> headers = new java.util.HashMap<>();
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        long startedNanos = System.nanoTime();
        handler.doGet(contextWithHeaders("videos", lowKey, bodyAndHeaderCapturingResponse(headers, body),
                java.util.Map.of(HlsStreamHandler.VIEWER_ID_HEADER, "viewer-low-wait")));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        substreamPublisher.join(2_000L);

        assertEquals(HLSControl.SUBSTREAM_PLAYLIST_WAIT_MS, observedMaxWaitMs.get());
        assertEquals("no-store", headers.get("Cache-Control"));
        assertEquals(HlsStreamHandler.HLS_PLAYLIST_MIME_TYPE, headers.get("Content-Type"));
        assertEquals(lowPlaylistBody, body.toString(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue("Expected low.m3u8 to be served promptly once ready, elapsed=" + elapsedMs + "ms",
                elapsedMs < 2_000L);
        assertTrue("Activity timestamp must be refreshed before waiting for low.m3u8",
                accessBeforeWait.get() > 1L);
        assertTrue("Activity timestamp must be refreshed again after waiting for low.m3u8",
                handler.getLastAccessMillis(masterKey) > accessBeforeWait.get());
        assertTrue("Viewer lease must remain renewed after waiting for low.m3u8",
                handler.hasActiveViewers(masterKey, System.currentTimeMillis()));
    }

    @Test
    public void abortsLowPlaylistWaitPromptlyTo404WhenSubstreamFails() throws Exception {
        String masterKey = "streams/camera/master.m3u8";
        String lowKey = "streams/camera/low.m3u8";

        TestStore store = new TestStore();
        store.exists = false;
        TestBucketService service = service(store);
        TestableHlsStreamHandler handler = new TestableHlsStreamHandler(service, "videos");
        service.shutdown();

        Object stateLock = new Object();
        java.util.concurrent.atomic.AtomicBoolean substreamActive = new java.util.concurrent.atomic.AtomicBoolean(true);
        java.util.concurrent.atomic.AtomicInteger awaitCalls = new java.util.concurrent.atomic.AtomicInteger();

        handler.addControl(masterKey, null, new HlsStreamHandler.MasterPlaylistRenderer() {
            @Override
            public String renderMasterPlaylist(long nowMillis) {
                return "#EXTM3U\n";
            }

            @Override
            public boolean isSubstreamPending() {
                return substreamActive.get() && !store.exists;
            }

            @Override
            public boolean awaitSubstreamPlaylistReady(long maxWaitMs) {
                awaitCalls.incrementAndGet();
                long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxWaitMs);
                while (!store.exists && substreamActive.get()) {
                    long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                    if (remainingMs <= 0L) {
                        return false;
                    }
                    synchronized (stateLock) {
                        if (store.exists || !substreamActive.get()) {
                            break;
                        }
                        try {
                            stateLock.wait(Math.min(100L, remainingMs));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return false;
                        }
                    }
                }
                return store.exists;
            }
        });

        Thread substreamFailer = new Thread(() -> {
            try {
                Thread.sleep(100L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            substreamActive.set(false);
            synchronized (stateLock) {
                stateLock.notifyAll();
            }
        });
        substreamFailer.start();

        long startedNanos = System.nanoTime();
        InvalidRequestException notFound = expectInvalidRequest(() ->
                handler.doGet(contextWithHeaders("videos", lowKey, acceptingResponse(),
                        java.util.Map.of(HlsStreamHandler.VIEWER_ID_HEADER, "viewer-low-fail"))));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
        substreamFailer.join(2_000L);

        assertEquals(InvalidRequestException.ErrorCode.NOT_FOUND, notFound.getErrorCode());
        assertEquals(1, awaitCalls.get());
        assertTrue("Expected prompt 404 abort when substream fails instead of waiting 6.5s, elapsed="
                + elapsedMs + "ms", elapsedMs < 1_500L);
        assertTrue("Viewer lease must remain active so hls.js can immediately fall back to live.m3u8",
                handler.hasActiveViewers(masterKey, System.currentTimeMillis()));

        // Subsequent GET low.m3u8 after substream already failed must return 404 without waiting again.
        InvalidRequestException secondNotFound = expectInvalidRequest(() ->
                handler.doGet(context("videos", lowKey, acceptingResponse())));
        assertEquals(InvalidRequestException.ErrorCode.NOT_FOUND, secondNotFound.getErrorCode());
        assertEquals("Must not wait again once substream is no longer pending", 1, awaitCalls.get());
    }

    @Test
    public void servesRfc8216MpegurlMimeTypeForAllHlsPlaylistsEvenWhenStoreReportsOctetStream() throws Exception {
        TestStore store = new TestStore();
        store.exists = true;
        store.mimeType = "application/octet-stream";
        TestBucketService service = service(store);
        TestableHlsStreamHandler handler = new TestableHlsStreamHandler(service, "videos");
        service.shutdown();

        String masterKey = "streams/camera/master.m3u8";
        handler.addControl(masterKey, null, now -> "#EXTM3U\n#EXT-X-VERSION:6\n");

        // 1. Dynamic master.m3u8
        java.util.Map<String, String> masterHeaders = new java.util.HashMap<>();
        handler.doGet(context("videos", masterKey, headerCapturingResponse(masterHeaders)));
        assertEquals(HlsStreamHandler.HLS_PLAYLIST_MIME_TYPE, masterHeaders.get("Content-Type"));
        assertEquals("no-store", masterHeaders.get("Cache-Control"));

        // 2. Disk-backed live.m3u8
        java.util.Map<String, String> liveHeaders = new java.util.HashMap<>();
        store.data = new CloseTrackingInputStream("#EXTM3U\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        handler.doGet(context("videos", "streams/camera/live.m3u8", headerCapturingResponse(liveHeaders)));
        assertEquals("live.m3u8 must return RFC 8216 MIME type, never application/octet-stream",
                HlsStreamHandler.HLS_PLAYLIST_MIME_TYPE, liveHeaders.get("Content-Type"));
        assertEquals("no-store", liveHeaders.get("Cache-Control"));

        // 3. Disk-backed low.m3u8
        java.util.Map<String, String> lowHeaders = new java.util.HashMap<>();
        store.data = new CloseTrackingInputStream("#EXTM3U\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        handler.doGet(context("videos", "streams/camera/low.m3u8", headerCapturingResponse(lowHeaders)));
        assertEquals("low.m3u8 must return RFC 8216 MIME type, never application/octet-stream",
                HlsStreamHandler.HLS_PLAYLIST_MIME_TYPE, lowHeaders.get("Content-Type"));
        assertEquals("no-store", lowHeaders.get("Cache-Control"));

        // 4. Static master.m3u8 fallback (not dynamically rendered)
        java.util.Map<String, String> staticMasterHeaders = new java.util.HashMap<>();
        store.data = new CloseTrackingInputStream("#EXTM3U\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        handler.doGet(context("videos", "streams/other/master.m3u8", headerCapturingResponse(staticMasterHeaders)));
        assertEquals(HlsStreamHandler.HLS_PLAYLIST_MIME_TYPE, staticMasterHeaders.get("Content-Type"));
        assertEquals("no-store", staticMasterHeaders.get("Cache-Control"));

        // 5. Non-playlist .ts segment continues delegating MIME lookup to the bucket store
        java.util.Map<String, String> segmentHeaders = new java.util.HashMap<>();
        store.data = new CloseTrackingInputStream(new byte[]{0x47, 0x40, 0x00, 0x10});
        handler.doGet(context("videos", "streams/camera/low0.ts", headerCapturingResponse(segmentHeaders)));
        assertEquals("application/octet-stream", segmentHeaders.get("Content-Type"));
        assertEquals("no-store", segmentHeaders.get("Cache-Control"));
    }

    @Test
    public void servesRfc8216MpegurlMimeTypeThroughRealFileSystemBucketStore() throws Exception {
        java.nio.file.Path tempRoot = java.nio.file.Files.createTempDirectory("hls-mime-test-");
        try {
            com.botts.impl.service.bucket.filesystem.FileSystemBucketStore fsStore =
                    new com.botts.impl.service.bucket.filesystem.FileSystemBucketStore(tempRoot);
            fsStore.createBucket("videos");
            byte[] mediaPlaylist = "#EXTM3U\n#EXT-X-VERSION:6\n#EXTINF:4.0,\nseg0.ts\n"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            fsStore.putObject("videos", "streams/cam-5mp/live.m3u8",
                    new ByteArrayInputStream(mediaPlaylist), Collections.emptyMap());
            fsStore.putObject("videos", "streams/cam-5mp/low.m3u8",
                    new ByteArrayInputStream(mediaPlaylist), Collections.emptyMap());

            TestBucketService service = new TestBucketService(fsStore);
            services.add(service);
            TestableHlsStreamHandler handler = new TestableHlsStreamHandler(service, "videos");
            service.shutdown();
            handler.addControl("streams/cam-5mp/master.m3u8", null, now -> "#EXTM3U\n#EXT-X-VERSION:6\n");

            for (String key : List.of(
                    "streams/cam-5mp/master.m3u8",
                    "streams/cam-5mp/live.m3u8",
                    "streams/cam-5mp/low.m3u8")) {
                java.util.Map<String, String> headers = new java.util.HashMap<>();
                handler.doGet(context("videos", key, headerCapturingResponse(headers)));
                assertEquals("Expected RFC 8216 Content-Type for " + key,
                        HlsStreamHandler.HLS_PLAYLIST_MIME_TYPE, headers.get("Content-Type"));
                assertEquals("no-store", headers.get("Cache-Control"));
            }
        } finally {
            try (var walk = java.nio.file.Files.walk(tempRoot)) {
                walk.sorted(java.util.Comparator.reverseOrder())
                        .forEach(p -> {
                            try {
                                java.nio.file.Files.deleteIfExists(p);
                            } catch (IOException ignored) {
                            }
                        });
            }
        }
    }

    private TestBucketService service(TestStore store) {
        TestBucketService service = new TestBucketService(store.proxy());
        services.add(service);
        return service;
    }

    private static RequestContext context(String bucket, String key,
                                          HttpServletResponse response) throws IOException {
        return contextWithHeaders(bucket, key, response, Collections.emptyMap());
    }

    private static RequestContext contextWithHeaders(String bucket, String key,
                                                     HttpServletResponse response,
                                                     java.util.Map<String, String> headers) throws IOException {
        HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> {
                    if ("getHeaderNames".equals(method.getName())) {
                        return Collections.enumeration(headers.keySet());
                    }
                    if ("getHeader".equals(method.getName()) && args != null && args.length == 1) {
                        String requested = String.valueOf(args[0]);
                        for (var entry : headers.entrySet()) {
                            if (entry.getKey().equalsIgnoreCase(requested)) {
                                return entry.getValue();
                            }
                        }
                        return null;
                    }
                    if ("getPathInfo".equals(method.getName())) {
                        return "/" + bucket + "/" + key;
                    }
                    return defaultValue(method.getReturnType());
                });
        return new RequestContext(request, response, null);
    }

    private static HttpServletResponse acceptingResponse() {
        return response(new ServletOutputStream() {
            @Override
            public void write(int value) {
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener listener) {
            }
        });
    }

    private static HttpServletResponse failingResponse() {
        return response(new ServletOutputStream() {
            @Override
            public void write(int value) throws IOException {
                throw new IOException("client disconnected");
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener listener) {
            }
        });
    }

    private static HttpServletResponse headerCapturingResponse(java.util.Map<String, String> capturedHeaders) {
        return bodyAndHeaderCapturingResponse(capturedHeaders, new java.io.ByteArrayOutputStream());
    }

    private static HttpServletResponse bodyAndHeaderCapturingResponse(
            java.util.Map<String, String> capturedHeaders,
            java.io.ByteArrayOutputStream capturedBody) {
        ServletOutputStream output = new ServletOutputStream() {
            @Override
            public void write(int value) {
                capturedBody.write(value);
            }

            @Override
            public void write(byte[] b, int off, int len) {
                capturedBody.write(b, off, len);
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener listener) {
            }
        };
        return (HttpServletResponse) Proxy.newProxyInstance(
                HttpServletResponse.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (proxy, method, args) -> {
                    if ("getOutputStream".equals(method.getName())) {
                        return output;
                    }
                    if ("setHeader".equals(method.getName()) && args != null && args.length == 2) {
                        capturedHeaders.put(String.valueOf(args[0]), String.valueOf(args[1]));
                        return null;
                    }
                    if ("setContentType".equals(method.getName()) && args != null && args.length == 1) {
                        capturedHeaders.put("Content-Type", String.valueOf(args[0]));
                        return null;
                    }
                    if ("setContentLength".equals(method.getName()) && args != null && args.length == 1) {
                        capturedHeaders.put("Content-Length", String.valueOf(args[0]));
                        return null;
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static HttpServletResponse response(ServletOutputStream output) {
        return (HttpServletResponse) Proxy.newProxyInstance(
                HttpServletResponse.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (proxy, method, args) -> "getOutputStream".equals(method.getName())
                        ? output : defaultValue(method.getReturnType()));
    }

    private static InvalidRequestException expectInvalidRequest(IORunnable runnable) throws Exception {
        try {
            runnable.run();
            fail("Expected an InvalidRequestException");
            return null;
        } catch (InvalidRequestException expected) {
            return expected;
        }
    }

    @FunctionalInterface
    private interface IORunnable {
        void run() throws Exception;
    }

    private static final class TestableHlsStreamHandler extends HlsStreamHandler {
        private int permissionChecks;

        private TestableHlsStreamHandler(IBucketService service, String streamBucketName) {
            super(service, streamBucketName);
        }

        @Override
        protected void checkGetPermission(RequestContext ctx, String bucketName) {
            permissionChecks++;
        }
    }

    private static final class TestBucketService implements IBucketService {
        private final IBucketStore store;
        private final ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1);

        private TestBucketService(IBucketStore store) {
            this.store = store;
            scheduler.setRemoveOnCancelPolicy(true);
        }

        @Override
        public IBucketStore getBucketStore() {
            return store;
        }

        @Override
        public String getPublicEndpointUrl() {
            return "/bucket";
        }

        @Override
        public ExecutorService getThreadPool() {
            return scheduler;
        }

        @Override
        public void registerObjectHandler(IObjectHandler handler) {
        }

        @Override
        public void unregisterObjectHandler(IObjectHandler handler) {
        }

        @Override
        public IObjectHandler getObjectHandler(String bucketName, String objectKey) {
            return null;
        }

        @Override
        public IObjectHandler getObjectHandler(String bucketName, String objectKey,
                                               HttpServletRequest request) {
            return null;
        }

        private void shutdown() {
            scheduler.shutdown();
        }

        private int scheduledTaskCount() {
            return scheduler.getQueue().size();
        }

        private boolean awaitTermination() throws InterruptedException {
            return scheduler.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private static final class TestStore implements InvocationHandler {
        private volatile boolean exists;
        private volatile CloseTrackingInputStream data;
        private volatile String mimeType = "application/vnd.apple.mpegurl";

        private IBucketStore proxy() {
            return (IBucketStore) Proxy.newProxyInstance(
                    IBucketStore.class.getClassLoader(),
                    new Class<?>[]{IBucketStore.class}, this);
        }

        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
            switch (method.getName()) {
                case "objectExists":
                    return exists;
                case "getObjectSize":
                    return data != null ? (long) data.available() : 1L;
                case "getObjectMimeType":
                    return mimeType;
                case "getObject":
                    return data;
                default:
                    return defaultValue(method.getReturnType());
            }
        }
    }

    private static final class CloseTrackingInputStream extends ByteArrayInputStream {
        private boolean closed;

        private CloseTrackingInputStream(byte[] data) {
            super(data);
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0F;
        }
        if (type == double.class) {
            return 0D;
        }
        return '\0';
    }
}
