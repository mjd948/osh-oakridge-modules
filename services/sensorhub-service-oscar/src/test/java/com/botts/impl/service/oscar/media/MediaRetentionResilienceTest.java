package com.botts.impl.service.oscar.media;

import com.botts.impl.service.bucket.filesystem.FileSystemBucketStore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class MediaRetentionResilienceTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void legacyManifestWithActiveHoldAndNullPlacedAtNormalizesToCreatedAt() throws Exception {
        Path root = temporary.newFolder("buckets").toPath();
        FileSystemBucketStore buckets = new FileSystemBucketStore(root);
        buckets.createBucket(MediaSetStore.VIDEO_BUCKET);
        MediaSetStore store = new MediaSetStore(buckets);

        MediaSetStore.Identity id = new MediaSetStore.Identity(
                "0jnqr6sg3s",
                "urn:osh:system:lane:lane-17",
                "urn:osh:sensor:ffmpeg:lane:lane-17:0");
        String manifestKey = store.manifestKey(id);
        Path manifestPath = root.resolve(MediaSetStore.VIDEO_BUCKET).resolve(manifestKey);
        Files.createDirectories(manifestPath.getParent());

        String sha = "a".repeat(64);
        String legacyJson = "{"
                + "\"schemaVersion\":1,"
                + "\"mediaSetId\":\"" + id.mediaSetId() + "\","
                + "\"eventId\":\"" + id.eventId() + "\","
                + "\"laneUid\":\"" + id.laneUid() + "\","
                + "\"cameraUid\":\"" + id.cameraUid() + "\","
                + "\"createdAt\":\"2019-08-11T16:15:00Z\","
                + "\"jpegQuality\":85,"
                + "\"lifecycleState\":\"AVAILABLE\","
                + "\"hold\":{\"active\":true,\"reason\":\"Active evidentiary retention hold\"},"
                + "\"source\":{\"objectKey\":\"videos/clips/c.mp4\",\"sha256\":\"" + sha + "\","
                + "\"bytes\":1024,\"codec\":\"h264\",\"durationMicros\":1000000,"
                + "\"rollbackDeleteAfter\":\"2019-08-12T16:15:00Z\",\"state\":\"DELETED\"},"
                + "\"assets\":["
                + assetJson("FIRST", store.frameKey(id, 1), sha, 0) + ","
                + assetJson("QUARTER", store.frameKey(id, 2), sha, 10) + ","
                + assetJson("MIDDLE", store.frameKey(id, 3), sha, 20) + ","
                + assetJson("THREE_QUARTERS", store.frameKey(id, 4), sha, 30) + ","
                + assetJson("LAST", store.frameKey(id, 5), sha, 40)
                + "]}";
        Files.writeString(manifestPath, legacyJson, StandardCharsets.UTF_8);

        MediaManifest parsed = store.readManifest(manifestKey);
        assertTrue(parsed.isHeld());
        assertEquals("Active evidentiary retention hold", parsed.hold().reason());
        assertEquals(Instant.parse("2019-08-11T16:15:00Z"), parsed.hold().placedAt());
    }

    @Test
    public void duplicateMaintenanceShardFilesSelfHealInsteadOfCrashing() throws Exception {
        Path root = temporary.newFolder("buckets-dup").toPath();
        FileSystemBucketStore buckets = new FileSystemBucketStore(root);
        buckets.createBucket(MediaSetStore.VIDEO_BUCKET);
        MediaSetStore store = new MediaSetStore(buckets);

        MediaSetStore.Identity id = new MediaSetStore.Identity(
                "evt-dup-1",
                "urn:osh:system:lane:lane-26",
                "urn:osh:sensor:ffmpeg:lane:lane-26:0");

        // Plant duplicate maintenance jobs across two shards (66 and 67)
        Path shard66 = root.resolve(MediaSetStore.VIDEO_BUCKET)
                .resolve("retained-media/v1/maintenance/source_lifecycle/66/" + id.mediaSetId() + ".json");
        Path shard67 = root.resolve(MediaSetStore.VIDEO_BUCKET)
                .resolve("retained-media/v1/maintenance/source_lifecycle/67/" + id.mediaSetId() + ".json");
        Files.createDirectories(shard66.getParent());
        Files.createDirectories(shard67.getParent());
        String jobJson = "{\"schemaVersion\":1,\"kind\":\"SOURCE_LIFECYCLE\",\"eventId\":\"evt-dup-1\","
                + "\"laneUid\":\"urn:osh:system:lane:lane-26\","
                + "\"cameraUid\":\"urn:osh:sensor:ffmpeg:lane:lane-26:0\","
                + "\"sourceObjectKey\":\"videos/clips/c.mp4\","
                + "\"dueAt\":\"2026-12-12T06:00:00Z\",\"attempts\":0}";
        Files.writeString(shard66, jobJson, StandardCharsets.UTF_8);
        Files.writeString(shard67, jobJson, StandardCharsets.UTF_8);

        // Enqueuing maintenance for the same identity must self-heal without throwing IOException
        MediaMaintenanceJob nextJob = new MediaMaintenanceJob(
                MediaMaintenanceJob.CURRENT_SCHEMA_VERSION,
                MediaMaintenanceJob.Kind.SOURCE_LIFECYCLE,
                id.eventId(),
                id.laneUid(),
                id.cameraUid(),
                "videos/clips/c.mp4",
                Instant.parse("2026-12-16T00:00:00Z"),
                1);
        store.enqueueMaintenance(nextJob);
        int remaining = (Files.exists(shard66) ? 1 : 0) + (Files.exists(shard67) ? 1 : 0);
        assertEquals("Only one canonical maintenance shard file should remain after reconciliation", 1, remaining);
    }

    private static String assetJson(String pos, String key, String sha, int ordinal) {
        return "{\"position\":\"" + pos + "\",\"objectKey\":\"" + key + "\","
                + "\"contentType\":\"image/jpeg\",\"sha256\":\"" + sha + "\","
                + "\"bytes\":100,\"width\":640,\"height\":360,"
                + "\"sourceFrameOrdinal\":" + ordinal + ",\"sourcePts\":0,\"sourcePtsSeconds\":0.0,"
                + "\"state\":\"PUBLISHED\"}";
    }
}
