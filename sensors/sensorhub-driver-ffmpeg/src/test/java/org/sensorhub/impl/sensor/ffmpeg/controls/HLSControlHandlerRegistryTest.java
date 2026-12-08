package org.sensorhub.impl.sensor.ffmpeg.controls;

import com.botts.api.service.bucket.IBucketService;
import com.botts.api.service.bucket.IBucketStore;
import com.botts.api.service.bucket.IObjectHandler;
import org.junit.Test;
import org.sensorhub.impl.sensor.ffmpeg.controls.hls.HlsStreamHandler;

import javax.servlet.http.HttpServletRequest;
import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class HLSControlHandlerRegistryTest {

    @Test
    public void concurrentControlsShareOneHandlerPerBucketService() throws Exception {
        TestBucketService firstService = new TestBucketService();
        TestBucketService recreatedService = new TestBucketService();
        ExecutorService callers = Executors.newFixedThreadPool(50);

        try {
            CountDownLatch ready = new CountDownLatch(50);
            CountDownLatch start = new CountDownLatch(1);
            Set<HlsStreamHandler> resolvedHandlers = ConcurrentHashMap.newKeySet();
            @SuppressWarnings("unchecked")
            Future<HlsStreamHandler>[] futures = new Future[50];

            for (int index = 0; index < futures.length; index++) {
                futures[index] = callers.submit(() -> {
                    ready.countDown();
                    start.await();
                    HlsStreamHandler handler = HLSControl.resolveHlsHandler(firstService);
                    resolvedHandlers.add(handler);
                    return handler;
                });
            }

            ready.await(10, TimeUnit.SECONDS);
            start.countDown();
            for (Future<HlsStreamHandler> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }

            assertEquals(1, resolvedHandlers.size());
            assertEquals(1, firstService.registrationCount.get());

            HlsStreamHandler replacement = HLSControl.resolveHlsHandler(recreatedService);
            assertNotSame(resolvedHandlers.iterator().next(), replacement);
            assertEquals(1, recreatedService.registrationCount.get());
        } finally {
            callers.shutdownNow();
            firstService.shutdown();
            recreatedService.shutdown();
        }
    }

    @Test
    public void hlsAndFileControlsUseDedicatedDaemonExecutorsOutsideCommonPool() throws Exception {
        var hlsField = HLSControl.class.getDeclaredField("HLS_CONTROL_EXECUTOR");
        hlsField.setAccessible(true);
        ExecutorService hlsExecutor = (ExecutorService) hlsField.get(null);

        var fileField = FileControl.class.getDeclaredField("FILE_CONTROL_EXECUTOR");
        fileField.setAccessible(true);
        ExecutorService fileExecutor = (ExecutorService) fileField.get(null);

        assertNotSame(hlsExecutor, fileExecutor);
        String hlsThreadName = hlsExecutor.submit(() -> Thread.currentThread().getName()).get(5, TimeUnit.SECONDS);
        String fileThreadName = fileExecutor.submit(() -> Thread.currentThread().getName()).get(5, TimeUnit.SECONDS);
        org.junit.Assert.assertTrue(hlsThreadName.startsWith("OSCAR-hls-control-"));
        org.junit.Assert.assertTrue(fileThreadName.startsWith("OSCAR-file-control-"));
    }

    @Test
    public void listMatchingHlsObjectsScopesCleanupToStreamDirectoryWithoutFullBucketWalk() throws Exception {
        AtomicInteger fullBucketCalls = new AtomicInteger();
        AtomicInteger pagedCalls = new AtomicInteger();
        IBucketStore scopedStore = (IBucketStore) Proxy.newProxyInstance(
                IBucketStore.class.getClassLoader(),
                new Class<?>[]{IBucketStore.class},
                (proxy, method, args) -> {
                    if ("listObjects".equals(method.getName())) {
                        fullBucketCalls.incrementAndGet();
                        throw new AssertionError("Unbounded listObjects must not be called for HLS cleanup");
                    }
                    if ("listObjectsPage".equals(method.getName()) && args != null && args.length == 4) {
                        int call = pagedCalls.incrementAndGet();
                        assertEquals("videos", args[0]);
                        assertEquals("streams/urn-osh-sensor-ffmpeg-lane-01-0/", args[1]);
                        assertEquals(500, args[3]);
                        if (call == 1) {
                            assertEquals("", args[2]);
                            return new IBucketStore.ObjectListingPage(
                                    java.util.List.of(
                                            "streams/urn-osh-sensor-ffmpeg-lane-01-0/live.m3u8",
                                            "streams/urn-osh-sensor-ffmpeg-lane-01-0/live0.ts",
                                            "streams/urn-osh-sensor-ffmpeg-lane-01-0/low.m3u8",
                                            "streams/urn-osh-sensor-ffmpeg-lane-01-0/low0.ts"
                                    ),
                                    true,
                                    "streams/urn-osh-sensor-ffmpeg-lane-01-0/low0.ts"
                            );
                        }
                        assertEquals("streams/urn-osh-sensor-ffmpeg-lane-01-0/low0.ts", args[2]);
                        return new IBucketStore.ObjectListingPage(
                                java.util.List.of(
                                        "streams/urn-osh-sensor-ffmpeg-lane-01-0/live1.ts",
                                        "streams/urn-osh-sensor-ffmpeg-lane-01-0/low.m3u8.tmp",
                                        "streams/urn-osh-sensor-ffmpeg-lane-01-0/master.m3u8",
                                        "streams/urn-osh-sensor-ffmpeg-lane-01-0/unrelated.mp4"
                                ),
                                false,
                                null
                        );
                    }
                    return defaultValue(method.getReturnType());
                });

        var matched = HLSControl.listMatchingHlsObjects(
                scopedStore, "videos", "streams/urn-osh-sensor-ffmpeg-lane-01-0/master.m3u8");
        assertEquals(0, fullBucketCalls.get());
        assertEquals(2, pagedCalls.get());
        assertEquals(java.util.List.of(
                "streams/urn-osh-sensor-ffmpeg-lane-01-0/live.m3u8",
                "streams/urn-osh-sensor-ffmpeg-lane-01-0/live0.ts",
                "streams/urn-osh-sensor-ffmpeg-lane-01-0/low.m3u8",
                "streams/urn-osh-sensor-ffmpeg-lane-01-0/low0.ts",
                "streams/urn-osh-sensor-ffmpeg-lane-01-0/live1.ts",
                "streams/urn-osh-sensor-ffmpeg-lane-01-0/low.m3u8.tmp",
                "streams/urn-osh-sensor-ffmpeg-lane-01-0/master.m3u8"
        ), matched);

        // Also verify top-level streamName (streamParent == null) uses prefix-scoped listObjectsPage, NEVER listObjects(bucket)!
        AtomicInteger topLevelPagedCalls = new AtomicInteger();
        IBucketStore topLevelStore = (IBucketStore) Proxy.newProxyInstance(
                IBucketStore.class.getClassLoader(),
                new Class<?>[]{IBucketStore.class},
                (proxy, method, args) -> {
                    if ("listObjects".equals(method.getName())) {
                        throw new AssertionError("Unbounded listObjects must NEVER be called even when streamParent is null");
                    }
                    if ("listObjectsPage".equals(method.getName()) && args != null && args.length == 4) {
                        topLevelPagedCalls.incrementAndGet();
                        assertEquals("videos", args[0]);
                        assertEquals("live", args[1]);
                        assertEquals("", args[2]);
                        assertEquals(500, args[3]);
                        return new IBucketStore.ObjectListingPage(
                                java.util.List.of("live.m3u8", "live0.ts"),
                                false,
                                null
                        );
                    }
                    return defaultValue(method.getReturnType());
                });

        var topMatched = HLSControl.listMatchingHlsObjects(topLevelStore, "videos", "live.m3u8");
        assertEquals(1, topLevelPagedCalls.get());
        assertEquals(java.util.List.of("live.m3u8", "live0.ts"), topMatched);
    }

    @Test
    public void formatsRfc8216MasterPlaylistImmediatelyWithoutSubstreamHoldback() {
        // 1. Dual-stream RFC 8216 formatting with measured bitrates and dimensions
        String dual = HLSControl.formatMasterPlaylist(
                3_200_000L, 1920, 1080,
                true, 380_000L, 640, 360);
        assertEquals(
                "#EXTM3U\n"
                        + "#EXT-X-VERSION:6\n"
                        + "#EXT-X-INDEPENDENT-SEGMENTS\n"
                        + "#EXT-X-STREAM-INF:BANDWIDTH=3200000,RESOLUTION=1920x1080,NAME=\"High\"\n"
                        + "live.m3u8\n"
                        + "#EXT-X-STREAM-INF:BANDWIDTH=380000,RESOLUTION=640x360,NAME=\"Low\"\n"
                        + "low.m3u8\n",
                dual);

        // 2. Default bandwidth fallbacks (2500000 / 450000) and omitted RESOLUTION when unknown
        String defaultsOnly = HLSControl.formatMasterPlaylist(0L, 0, 0, true, 0L, 0, 0);
        assertTrue(defaultsOnly.contains("#EXT-X-STREAM-INF:BANDWIDTH=2500000,NAME=\"High\"\nlive.m3u8\n"));
        assertTrue(defaultsOnly.contains("#EXT-X-STREAM-INF:BANDWIDTH=450000,NAME=\"Low\"\nlow.m3u8\n"));
        assertFalse(defaultsOnly.contains("RESOLUTION="));

        // 3. Single-variant High-only fallback
        String highOnly = HLSControl.formatMasterPlaylist(2_500_000L, 1280, 720, false, 0L, 0, 0);
        assertTrue(highOnly.contains("live.m3u8"));
        assertFalse(highOnly.contains("low.m3u8"));
        assertFalse(highOnly.contains("NAME=\"Low\""));

        // 4. Instant master playlist state machine (zero 404 holdback once primaryReady is true)
        assertNull("Primary not ready must return null (HTTP 404)",
                HLSControl.renderMasterPlaylistState(false, false, true,
                        0L, 1920, 1080, 0L, 0, 0));

        // Primary ready + warming substream (not yet probed) -> return immediately with High + Low
        String warmingUnprobed = HLSControl.renderMasterPlaylistState(true, false, true,
                2_400_000L, 1920, 1080, 0L, 0, 0);
        assertNotNull("Primary ready + pending substream must return master.m3u8 immediately (0ms holdback)",
                warmingUnprobed);
        assertTrue(warmingUnprobed.contains("#EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1920x1080,NAME=\"High\"\nlive.m3u8\n"));
        assertTrue(warmingUnprobed.contains("#EXT-X-STREAM-INF:BANDWIDTH=450000,NAME=\"Low\"\nlow.m3u8\n"));

        // Primary ready + warming substream with probed dimensions (e.g. slow-GOP 640x352 camera)
        String warmingProbed = HLSControl.renderMasterPlaylistState(true, false, true,
                2_400_000L, 1920, 1080, 0L, 640, 352);
        assertNotNull(warmingProbed);
        assertTrue(warmingProbed.contains("#EXT-X-STREAM-INF:BANDWIDTH=450000,RESOLUTION=640x352,NAME=\"Low\"\nlow.m3u8\n"));

        // Both primary and substream ready -> High + Low with measured bitrates and dimensions
        String bothReady = HLSControl.renderMasterPlaylistState(true, true, false,
                2_400_000L, 1920, 1080, 168_000L, 640, 352);
        assertNotNull(bothReady);
        assertTrue(bothReady.contains("BANDWIDTH=2400000,RESOLUTION=1920x1080,NAME=\"High\"\nlive.m3u8\n"));
        assertTrue(bothReady.contains("BANDWIDTH=168000,RESOLUTION=640x352,NAME=\"Low\"\nlow.m3u8\n"));

        // Substream failed/stopped/unconfigured -> omit Low immediately, serve High only
        String failedSubstream = HLSControl.renderMasterPlaylistState(true, false, false,
                2_400_000L, 1920, 1080, 0L, 0, 0);
        assertNotNull("When substream is not pending and not ready, serve High-only master immediately",
                failedSubstream);
        assertTrue(failedSubstream.contains("live.m3u8"));
        assertFalse(failedSubstream.contains("low.m3u8"));
        assertFalse(failedSubstream.contains("NAME=\"Low\""));
    }

    @Test
    public void awaitSubstreamPlaylistReadyWaitsForSlowGopAndAbortsImmediatelyOnFailureOrInterrupt() throws Exception {
        assertEquals(6_500L, HLSControl.SUBSTREAM_PLAYLIST_WAIT_MS);

        Object stateLock = new Object();
        AtomicBoolean ready = new AtomicBoolean(true);
        AtomicBoolean active = new AtomicBoolean(true);

        // 1. Already ready -> returns true immediately with 0 wait.
        assertTrue(HLSControl.awaitSubstreamPlaylistReady(
                stateLock, ready::get, active::get, HLSControl.SUBSTREAM_PLAYLIST_WAIT_MS, 50L));

        // 2. Playlist arrives asynchronously during wait -> returns true promptly.
        ready.set(false);
        active.set(true);
        Thread publisher = new Thread(() -> {
            try {
                Thread.sleep(120L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            ready.set(true);
        });
        publisher.start();
        long publishStartNanos = System.nanoTime();
        boolean becameReady = HLSControl.awaitSubstreamPlaylistReady(
                stateLock, ready::get, active::get, HLSControl.SUBSTREAM_PLAYLIST_WAIT_MS, 50L);
        long publishElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - publishStartNanos);
        publisher.join(2_000L);
        assertTrue("Expected wait to succeed as soon as low.m3u8 became ready", becameReady);
        assertTrue("Expected prompt wakeup once playlist appeared, elapsed=" + publishElapsedMs + "ms",
                publishElapsedMs < 1_500L);

        // 3. Substream fails/stops during wait -> wakes via stateLock.notifyAll() and aborts immediately.
        ready.set(false);
        active.set(true);
        Thread failer = new Thread(() -> {
            try {
                Thread.sleep(80L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            active.set(false);
            synchronized (stateLock) {
                stateLock.notifyAll();
            }
        });
        failer.start();
        long failStartNanos = System.nanoTime();
        boolean afterFailure = HLSControl.awaitSubstreamPlaylistReady(
                stateLock, ready::get, active::get, HLSControl.SUBSTREAM_PLAYLIST_WAIT_MS, 100L);
        long failElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - failStartNanos);
        failer.join(2_000L);
        assertFalse("Expected wait to abort when substream failed", afterFailure);
        assertTrue("Expected immediate abort on substream failure instead of full timeout, elapsed="
                + failElapsedMs + "ms", failElapsedMs < 1_000L);

        // 4. Timeout expiry when substream never publishes -> returns false cleanly.
        ready.set(false);
        active.set(true);
        assertFalse(HLSControl.awaitSubstreamPlaylistReady(
                stateLock, ready::get, active::get, 100L, 25L));

        // 5. Thread interruption -> restores interrupt flag and returns false cleanly.
        Thread.currentThread().interrupt();
        try {
            assertFalse(HLSControl.awaitSubstreamPlaylistReady(
                    stateLock, ready::get, active::get, HLSControl.SUBSTREAM_PLAYLIST_WAIT_MS, 50L));
            assertTrue("Interrupt flag must be restored when wait is interrupted",
                    Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private static final class TestBucketService implements IBucketService {
        private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        private final AtomicInteger registrationCount = new AtomicInteger();
        private final IBucketStore store = (IBucketStore) Proxy.newProxyInstance(
                IBucketStore.class.getClassLoader(),
                new Class<?>[]{IBucketStore.class},
                (proxy, method, args) -> defaultValue(method.getReturnType()));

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
            registrationCount.incrementAndGet();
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
