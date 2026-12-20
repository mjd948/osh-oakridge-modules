package com.botts.impl.service.bucket.util;

import com.botts.impl.service.bucket.filesystem.StorageHeadroomGuard;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

public class IngestRateLimiterAndHeadroomTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void rateLimiterEnforcesBurstRefillRetryAfterAndBoundedKeys() {
        AtomicLong nowNanos = new AtomicLong(1_000_000_000L);
        IngestRateLimiter limiter = new IngestRateLimiter(0.5, 3.0, 20, nowNanos::get);

        assertTrue(limiter.tryAcquire("user1|lane1").allowed());
        assertTrue(limiter.tryAcquire("user1|lane1").allowed());
        assertTrue(limiter.tryAcquire("user1|lane1").allowed());

        // 4th immediate call rejected with Retry-After >= 2s (0.5 req/s) and first warning logged
        IngestRateLimiter.Decision denied1 = limiter.tryAcquire("user1|lane1");
        assertFalse(denied1.allowed());
        assertTrue("retryAfter should be >= 2s", denied1.retryAfterSeconds() >= 2);
        assertTrue("first denial triggers warning", denied1.shouldLogWarning());

        // Immediate repeated denial suppresses log spam
        IngestRateLimiter.Decision denied2 = limiter.tryAcquire("user1|lane1");
        assertFalse(denied2.allowed());
        assertFalse("repeated denial within 60s suppresses warning", denied2.shouldLogWarning());

        // Advance 2 seconds -> 1 token refilled
        nowNanos.addAndGet(2_000_000_000L);
        assertTrue(limiter.tryAcquire("user1|lane1").allowed());
        assertFalse(limiter.tryAcquire("user1|lane1").allowed());

        // High-cardinality flood must stay strictly bounded <= maxKeys
        for (int i = 0; i < 100; i++) {
            nowNanos.addAndGet(1_000_000L);
            limiter.tryAcquire("flood-" + i);
        }
        assertTrue("tracked keys bounded to maxKeys", limiter.trackedKeyCount() <= 20);
    }

    @Test
    public void headroomGuardBlocksUntrustedBucketsWith507AndExemptsInternalBuckets() throws Exception {
        Path dir = tmp.newFolder("buckets").toPath();
        // Volume: 100 GiB total, 1.5 GiB usable (< 2 GiB floor and < 5% floor)
        long total = 100L * 1024L * 1024L * 1024L;
        long lowUsable = 1536L * 1024L * 1024L;
        StorageHeadroomGuard lowGuard = new StorageHeadroomGuard(
                dir,
                p -> new StorageHeadroomGuard.DiskSpaceSnapshot(total, lowUsable),
                2048L,
                5
        );

        // Guarded external buckets fail closed with HTTP 507 (INSUFFICIENT_STORAGE)
        for (String guarded : new String[] {"mobile", "webid", "webid-uploads", "sitemap", "adjudication"}) {
            InvalidRequestException ex = assertThrows(InvalidRequestException.class,
                    () -> lowGuard.checkUploadHeadroom(guarded, 1024L));
            assertEquals(InvalidRequestException.ErrorCode.INSUFFICIENT_STORAGE, ex.getErrorCode());
        }

        // Critical internal telemetry buckets are exempt
        for (String exempt : new String[] {"dailyfiles", "videos", "reports", "ocr", "retained-media"}) {
            lowGuard.checkUploadHeadroom(exempt, 1024L);
        }

        // Sufficient headroom (10 GiB free on 100 GiB disk -> 10% > 5% and > 2 GiB) passes cleanly
        StorageHeadroomGuard okGuard = new StorageHeadroomGuard(
                dir,
                p -> new StorageHeadroomGuard.DiskSpaceSnapshot(total, 10L * 1024L * 1024L * 1024L),
                2048L,
                5
        );
        okGuard.checkUploadHeadroom("mobile", 1024L);
    }
}
