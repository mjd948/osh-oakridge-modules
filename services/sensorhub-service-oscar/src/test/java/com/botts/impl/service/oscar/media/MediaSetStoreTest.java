package com.botts.impl.service.oscar.media;

import com.botts.impl.service.bucket.filesystem.FileSystemBucketStore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import javax.imageio.ImageIO;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies resilient retained-media manifest deserialization and canonical serialization in
 * {@link MediaSetStore} / {@link MediaManifest}.
 */
public class MediaSetStoreTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void readsLegacyAvailableSourceStateAliasAndWritesCanonicalPreservedForRollback() throws Exception {
        Path root = temporaryFolder.newFolder("media-source-state-alias").toPath();
        FileSystemBucketStore bucketStore = new FileSystemBucketStore(root);
        bucketStore.createBucket(MediaSetStore.VIDEO_BUCKET);
        MediaSetStore store = new MediaSetStore(bucketStore);
        MediaSetStore.Identity identity = new MediaSetStore.Identity(
                "evt-yr10-legacy", "urn:osh:system:lane:Lane1", "urn:osh:sensor:ffmpeg:lane:Lane1:0");

        String sha = "a".repeat(64);
        String manifestKey = store.manifestKey(identity);
        String legacyJson = """
                {
                  "schemaVersion": 1,
                  "mediaSetId": "%s",
                  "eventId": "%s",
                  "laneUid": "%s",
                  "cameraUid": "%s",
                  "createdAt": "2026-01-15T12:00:00Z",
                  "jpegQuality": 85,
                  "lifecycleState": "AVAILABLE",
                  "hold": {
                    "active": false,
                    "reason": "",
                    "placedAt": null
                  },
                  "source": {
                    "objectKey": "clips/lane1/clip.mp4",
                    "sha256": "%s",
                    "bytes": 65536,
                    "codec": "h264",
                    "durationMicros": 5000000,
                    "rollbackDeleteAfter": "2026-01-16T12:00:00Z",
                    "state": "AVAILABLE"
                  },
                  "assets": [
                    { "position": "FIRST", "objectKey": "%s", "contentType": "image/jpeg", "sha256": "%s", "bytes": 1000, "width": 640, "height": 360, "sourceFrameOrdinal": 0, "sourcePts": 0, "sourcePtsSeconds": 0.0, "state": "PUBLISHED" },
                    { "position": "QUARTER", "objectKey": "%s", "contentType": "image/jpeg", "sha256": "%s", "bytes": 1000, "width": 640, "height": 360, "sourceFrameOrdinal": 1, "sourcePts": 1, "sourcePtsSeconds": 1.0, "state": "PUBLISHED" },
                    { "position": "MIDDLE", "objectKey": "%s", "contentType": "image/jpeg", "sha256": "%s", "bytes": 1000, "width": 640, "height": 360, "sourceFrameOrdinal": 2, "sourcePts": 2, "sourcePtsSeconds": 2.0, "state": "PUBLISHED" },
                    { "position": "THREE_QUARTERS", "objectKey": "%s", "contentType": "image/jpeg", "sha256": "%s", "bytes": 1000, "width": 640, "height": 360, "sourceFrameOrdinal": 3, "sourcePts": 3, "sourcePtsSeconds": 3.0, "state": "PUBLISHED" },
                    { "position": "LAST", "objectKey": "%s", "contentType": "image/jpeg", "sha256": "%s", "bytes": 1000, "width": 640, "height": 360, "sourceFrameOrdinal": 4, "sourcePts": 4, "sourcePtsSeconds": 4.0, "state": "PUBLISHED" }
                  ]
                }
                """.formatted(
                identity.mediaSetId(),
                identity.eventId(),
                identity.laneUid(),
                identity.cameraUid(),
                sha,
                store.frameKey(identity, 1), sha,
                store.frameKey(identity, 2), sha,
                store.frameKey(identity, 3), sha,
                store.frameKey(identity, 4), sha,
                store.frameKey(identity, 5), sha
        );

        Path manifestPath = Path.of(bucketStore.getWritableResourceURI(MediaSetStore.VIDEO_BUCKET, manifestKey));
        Files.createDirectories(manifestPath.getParent());
        Files.writeString(manifestPath, legacyJson, StandardCharsets.UTF_8);

        // Reading a manifest with source.state="AVAILABLE" succeeds cleanly and maps to PRESERVED_FOR_ROLLBACK
        MediaManifest parsed = store.readManifest(manifestKey);
        assertEquals(MediaManifest.SourceState.PRESERVED_FOR_ROLLBACK, parsed.source().state());
        assertEquals(MediaManifest.LifecycleState.AVAILABLE, parsed.lifecycleState());
        assertEquals(identity.mediaSetId(), parsed.mediaSetId());

        // Writing a manifest still emits canonical "PRESERVED_FOR_ROLLBACK" (never "AVAILABLE")
        MediaSetStore.Identity writeId = new MediaSetStore.Identity(
                "evt-yr10-canonical", "urn:osh:system:lane:Lane1", "urn:osh:sensor:ffmpeg:lane:Lane1:0");
        String sourceKey = "clips/lane1/canonical.mp4";
        byte[] sourceBytes = "synthetic-mp4-source-payload".getBytes(StandardCharsets.UTF_8);
        Path sourcePath = Path.of(bucketStore.getWritableResourceURI(MediaSetStore.VIDEO_BUCKET, sourceKey));
        Files.createDirectories(sourcePath.getParent());
        Files.write(sourcePath, sourceBytes);
        String sourceSha = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(sourceBytes));

        ByteArrayOutputStream jpegOut = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "jpg", jpegOut));
        byte[] minimalJpeg = jpegOut.toByteArray();
        MediaSetStore.PublishedAsset f1 = store.publishFrame(writeId, 1, minimalJpeg);
        MediaSetStore.PublishedAsset f2 = store.publishFrame(writeId, 2, minimalJpeg);
        MediaSetStore.PublishedAsset f3 = store.publishFrame(writeId, 3, minimalJpeg);
        MediaSetStore.PublishedAsset f4 = store.publishFrame(writeId, 4, minimalJpeg);
        MediaSetStore.PublishedAsset f5 = store.publishFrame(writeId, 5, minimalJpeg);
        MediaManifest canonical = new MediaManifest(
                MediaManifest.CURRENT_SCHEMA_VERSION,
                writeId.mediaSetId(),
                writeId.eventId(),
                writeId.laneUid(),
                writeId.cameraUid(),
                Instant.parse("2026-01-15T12:00:00Z"),
                85,
                MediaManifest.LifecycleState.AVAILABLE,
                MediaManifest.Hold.none(),
                new MediaManifest.Source(
                        sourceKey,
                        sourceSha,
                        sourceBytes.length,
                        "h264",
                        5_000_000L,
                        Instant.parse("2026-01-16T12:00:00Z"),
                        MediaManifest.SourceState.PRESERVED_FOR_ROLLBACK),
                List.of(
                        asset(MediaManifest.FramePosition.FIRST, f1, 0),
                        asset(MediaManifest.FramePosition.QUARTER, f2, 1),
                        asset(MediaManifest.FramePosition.MIDDLE, f3, 2),
                        asset(MediaManifest.FramePosition.THREE_QUARTERS, f4, 3),
                        asset(MediaManifest.FramePosition.LAST, f5, 4)
                )
        );
        store.publishManifest(writeId, canonical);

        Path writtenPath = Path.of(bucketStore.getWritableResourceURI(
                MediaSetStore.VIDEO_BUCKET, store.manifestKey(writeId)));
        String writtenJson = Files.readString(writtenPath, StandardCharsets.UTF_8);
        assertTrue("Serialized manifest must emit canonical PRESERVED_FOR_ROLLBACK source state",
                writtenJson.contains("\"state\": \"PRESERVED_FOR_ROLLBACK\""));
        int sourceIdx = writtenJson.indexOf("\"source\"");
        int assetsIdx = writtenJson.indexOf("\"assets\"");
        String sourceBlock = writtenJson.substring(sourceIdx, assetsIdx);
        assertFalse("Serialized source block must not emit legacy AVAILABLE alias",
                sourceBlock.contains("\"AVAILABLE\""));
        assertEquals(MediaManifest.SourceState.PRESERVED_FOR_ROLLBACK,
                store.readManifest(store.manifestKey(writeId)).source().state());
    }

    private static MediaManifest.Asset asset(
            MediaManifest.FramePosition position,
            MediaSetStore.PublishedAsset published,
            long ordinal
    ) {
        return new MediaManifest.Asset(
                position,
                published.objectKey(),
                "image/jpeg",
                published.sha256(),
                published.bytes(),
                16,
                16,
                ordinal,
                ordinal,
                ordinal,
                MediaManifest.AssetState.PUBLISHED
        );
    }
}
