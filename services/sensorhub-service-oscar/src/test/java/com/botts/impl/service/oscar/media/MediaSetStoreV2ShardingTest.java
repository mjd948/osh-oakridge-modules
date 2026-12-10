/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2026 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar.media;

import com.botts.impl.service.bucket.filesystem.FileSystemBucketStore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@code ORNL/oscar#255} {@link MediaSetStore} v2 compact {@code YYYY/MM/}
 * event layout (40% fewer per-set directory inodes), transparent {@code v1} dual-read fallback,
 * and 2-hex-char prefix sharding ({@code 00/}..{@code ff/}) for {@code pressure-queue/items}
 * and {@code catalog-queue/items} with legacy top-level drain fallback.
 */
public class MediaSetStoreV2ShardingTest {

    private static final Instant FIXED_TIME = Instant.parse("2026-12-09T14:30:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_TIME, ZoneOffset.UTC);

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void newMediaSetsUseCompactV2YearMonthLayoutWithFortyPercentFewerDirectoryInodes() throws Exception {
        Path root = tmp.newFolder("media-v2").toPath();
        CountingListBucketStore bucketStore = new CountingListBucketStore(root);
        bucketStore.createBucket(MediaSetStore.VIDEO_BUCKET);
        MediaSetStore store = new MediaSetStore(bucketStore, Duration.ofDays(30), FIXED_CLOCK);

        MediaSetStore.Identity id = new MediaSetStore.Identity("evt-v2-001", "urn:osh:lane:1", "urn:osh:cam:1");
        publishCompleteSet(bucketStore, store, id, "clips/cam1/clip-1.mp4", FIXED_TIME);

        String manifestKey = store.manifestKey(id);
        assertTrue("Manifest key must use v2 YYYY/MM layout: " + manifestKey,
                manifestKey.startsWith("retained-media/v2/events/2026/12/"));
        assertFalse("v2 layout must eliminate lanes/ wrapper folder", manifestKey.contains("/lanes/"));
        assertFalse("v2 layout must eliminate cameras/ wrapper folder", manifestKey.contains("/cameras/"));

        // Verify per-event directory inode count: v2 has 3 dirs (<event>/<lane>/<cam>) vs 5 in v1 (40% reduction)
        Path monthDir = root.resolve("videos/retained-media/v2/events/2026/12");
        long v2PerSetDirs;
        try (var stream = Files.walk(monthDir)) {
            v2PerSetDirs = stream.filter(Files::isDirectory).count() - 1; // exclude monthDir itself
        }
        assertEquals("v2 layout must use exactly 3 per-set directory inodes (40% reduction vs v1's 5)",
                3L, v2PerSetDirs);

        assertEquals("Direct publish and lookup must perform zero bucketStore.listObjects calls",
                0, bucketStore.listCalls.get());
        Optional<MediaManifest> found = store.findManifest(id);
        assertTrue(found.isPresent());
        assertEquals(id.mediaSetId(), found.get().mediaSetId());
        assertEquals(0, bucketStore.listCalls.get());

        List<MediaSetStore.ManifestEntry> byEvent = store.findEvent(id.eventId());
        assertEquals(1, byEvent.size());
        assertEquals(manifestKey, byEvent.get(0).manifestKey());
    }

    @Test
    public void transparentV1DualReadMixedCursorPaginationPruneAndDeleteWorkWithoutMigration() throws Exception {
        Path root = tmp.newFolder("media-mixed").toPath();
        FileSystemBucketStore bucketStore = new FileSystemBucketStore(root);
        bucketStore.createBucket(MediaSetStore.VIDEO_BUCKET);
        MediaSetStore store = new MediaSetStore(bucketStore, Duration.ofDays(30), FIXED_CLOCK);

        // Seed a legacy v1 media set directly in retained-media/v1/events/.../lanes/.../cameras/...
        MediaSetStore.Identity v1Id = new MediaSetStore.Identity("evt-legacy-v1", "urn:osh:lane:1", "urn:osh:cam:1");
        String v1Base = store.v1BaseKey(v1Id);
        byte[] jpeg = validBaselineJpeg();
        byte[] sourceBytes = "mp4-v1".getBytes(StandardCharsets.UTF_8);
        String v1SourceKey = "clips/cam1/legacy-v1.mp4";
        bucketStore.putObject(MediaSetStore.VIDEO_BUCKET, v1SourceKey,
                new ByteArrayInputStream(sourceBytes), Map.of("Content-Type", "video/mp4"));

        List<MediaManifest.Asset> v1Assets = new ArrayList<>();
        for (MediaManifest.FramePosition pos : MediaManifest.FramePosition.values()) {
            int idx = pos.ordinal() + 1;
            String frameKey = v1Base + String.format("/frame-%02d.jpg", idx);
            bucketStore.putObject(MediaSetStore.VIDEO_BUCKET, frameKey,
                    new ByteArrayInputStream(jpeg), Map.of("Content-Type", "image/jpeg"));
            v1Assets.add(new MediaManifest.Asset(pos, frameKey, "image/jpeg",
                    MediaSetStore.sha256(jpeg), jpeg.length, 4, 4,
                    pos.ordinal(), pos.ordinal(), pos.ordinal(), MediaManifest.AssetState.PUBLISHED));
        }
        MediaManifest v1Manifest = new MediaManifest(
                MediaManifest.CURRENT_SCHEMA_VERSION, v1Id.mediaSetId(),
                v1Id.eventId(), v1Id.laneUid(), v1Id.cameraUid(),
                FIXED_TIME.minusSeconds(3600), 85,
                MediaManifest.LifecycleState.AVAILABLE, MediaManifest.Hold.none(),
                new MediaManifest.Source("videos/" + v1SourceKey, MediaSetStore.sha256(sourceBytes),
                        sourceBytes.length, "h264", 5,
                        Instant.EPOCH, MediaManifest.SourceState.PRESERVED_FOR_ROLLBACK),
                v1Assets);
        // Because v1 directory now exists on disk, baseKey(v1Id) stays in v1 in-place!
        assertEquals(v1Base, store.baseKey(v1Id));
        store.publishManifest(v1Id, v1Manifest);

        // Publish a new v2 media set alongside it
        MediaSetStore.Identity v2Id = new MediaSetStore.Identity("evt-new-v2", "urn:osh:lane:2", "urn:osh:cam:2");
        publishCompleteSet(bucketStore, store, v2Id, "clips/cam2/new-v2.mp4", FIXED_TIME);

        // Fresh store instance (empty in-memory cache) reads BOTH v1 and v2 seamlessly
        MediaSetStore reopened = new MediaSetStore(bucketStore, Duration.ofDays(30), FIXED_CLOCK);
        assertTrue(reopened.findManifest(v1Id).isPresent());
        assertTrue(reopened.findManifest(v2Id).isPresent());
        assertEquals(1, reopened.findEvent(v1Id.eventId()).size());
        assertEquals(1, reopened.findEvent(v2Id.eventId()).size());

        // Cursor pagination across v1 -> v2 returns both monotonically with limit=1
        List<MediaSetStore.ManifestEntry> page1 = reopened.listManifests("", 1);
        assertEquals(1, page1.size());
        assertTrue(page1.get(0).manifestKey().startsWith(MediaSetStore.ROOT_PREFIX));

        List<MediaSetStore.ManifestEntry> page2 = reopened.listManifests(page1.get(0).manifestKey(), 1);
        assertEquals(1, page2.size());
        assertTrue(page2.get(0).manifestKey().startsWith(MediaSetStore.V2_ROOT_PREFIX));

        List<MediaSetStore.ManifestEntry> page3 = reopened.listManifests(page2.get(0).manifestKey(), 1);
        assertTrue(page3.isEmpty());

        // Full listManifests returns both
        assertEquals(2, reopened.listManifests().size());

        // Secondary-frame pruning and deletion work cleanly on legacy v1 set
        long prunedBytes = reopened.pruneSecondaryFrames(page1.get(0));
        assertTrue(prunedBytes > 0L);
        assertEquals(1L, reopened.findManifest(v1Id).orElseThrow().assets().stream()
                .filter(a -> a.state() == MediaManifest.AssetState.PUBLISHED).count());

        long deletedBytes = reopened.deleteMediaSet(new MediaSetStore.ManifestEntry(
                page1.get(0).manifestKey(), reopened.findManifest(v1Id).orElseThrow()));
        assertTrue(deletedBytes > 0L);
        assertTrue(reopened.findManifest(v1Id).isEmpty());
        assertTrue(reopened.findManifest(v2Id).isPresent());
    }

    @Test
    public void queueItemsUseTwoHexCharShardsAndTransparentlyDrainLegacyTopLevelItems() throws Exception {
        Path root = tmp.newFolder("media-queues").toPath();
        FileSystemBucketStore bucketStore = new FileSystemBucketStore(root);
        bucketStore.createBucket(MediaSetStore.VIDEO_BUCKET);
        MediaSetStore store = new MediaSetStore(bucketStore, Duration.ofDays(30), FIXED_CLOCK);

        // Verify deterministic 00..ff sharding format
        assertEquals("retained-media/v1/pressure-queue/items/00/0000000000000000000.json",
                MediaSetStore.pressureItemKey(0));
        assertEquals("retained-media/v1/pressure-queue/items/ff/0000000000000000255.json",
                MediaSetStore.pressureItemKey(255));
        assertEquals("retained-media/v1/pressure-queue/items/00/0000000000000000256.json",
                MediaSetStore.pressureItemKey(256));
        assertEquals("retained-media/v1/catalog-queue/items/1a/0000000000000000026.json",
                MediaSetStore.catalogItemKey(26));

        MediaSetStore.Identity id0 = new MediaSetStore.Identity("evt-q-0", "urn:osh:lane:1", "urn:osh:cam:1");
        MediaSetStore.Identity id1 = new MediaSetStore.Identity("evt-q-1", "urn:osh:lane:1", "urn:osh:cam:1");
        publishCompleteSet(bucketStore, store, id0, "clips/cam1/q0.mp4", FIXED_TIME);
        publishCompleteSet(bucketStore, store, id1, "clips/cam1/q1.mp4", FIXED_TIME);

        // Newly written items live in 00/ and 01/ shard dirs
        Path shardedPressure0 = root.resolve("videos").resolve(MediaSetStore.pressureItemKey(0));
        Path shardedCatalog0 = root.resolve("videos").resolve(MediaSetStore.catalogItemKey(0));
        Path shardedPressure1 = root.resolve("videos").resolve(MediaSetStore.pressureItemKey(1));
        assertTrue(Files.isRegularFile(shardedPressure0));
        assertTrue(Files.isRegularFile(shardedCatalog0));
        assertTrue(Files.isRegularFile(shardedPressure1));

        // Relocate sequence 0 back to pre-v4.4.0 flat top-level paths to test legacy drain fallback
        Path legacyPressure0 = root.resolve("videos").resolve(MediaSetStore.legacyPressureItemKey(0));
        Path legacyCatalog0 = root.resolve("videos").resolve(MediaSetStore.legacyCatalogItemKey(0));
        Files.move(shardedPressure0, legacyPressure0);
        Files.move(shardedCatalog0, legacyCatalog0);

        MediaSetStore reopened = new MediaSetStore(bucketStore, Duration.ofDays(30), FIXED_CLOCK);
        MediaSetStore.PressureQueueEntry pHead = reopened.inspectPressureHead().orElseThrow();
        assertTrue(pHead.currentMembership());
        assertEquals(id0, pHead.job().orElseThrow().identity());
        reopened.completePressureEntry(pHead);
        assertFalse("Legacy top-level pressure queue item must be deleted on completion",
                Files.exists(legacyPressure0));

        MediaSetStore.CatalogQueueEntry cHead = reopened.inspectCatalogHead().orElseThrow();
        assertTrue(cHead.currentMembership());
        assertEquals(id0, cHead.job().orElseThrow().identity());
        reopened.completeCatalogEntry(cHead);
        assertFalse("Legacy top-level catalog queue item must be deleted on completion",
                Files.exists(legacyCatalog0));

        // Next entries (sequence 1) continue draining seamlessly from shard 01/
        assertEquals(id1, reopened.inspectPressureHead().orElseThrow().job().orElseThrow().identity());
        assertEquals(id1, reopened.inspectCatalogHead().orElseThrow().job().orElseThrow().identity());
    }

    private static void publishCompleteSet(FileSystemBucketStore bucketStore, MediaSetStore store,
                                           MediaSetStore.Identity id, String sourceKey, Instant createdAt)
            throws Exception {
        byte[] sourceBytes = ("mp4-" + id.eventId()).getBytes(StandardCharsets.UTF_8);
        bucketStore.putObject(MediaSetStore.VIDEO_BUCKET, sourceKey,
                new ByteArrayInputStream(sourceBytes), Map.of("Content-Type", "video/mp4"));
        byte[] jpeg = validBaselineJpeg();
        List<MediaManifest.Asset> assets = new ArrayList<>();
        for (MediaManifest.FramePosition pos : MediaManifest.FramePosition.values()) {
            MediaSetStore.PublishedAsset published = store.publishFrame(id, pos.ordinal() + 1, jpeg);
            assets.add(new MediaManifest.Asset(pos, published.objectKey(), "image/jpeg",
                    published.sha256(), published.bytes(), published.width(), published.height(),
                    pos.ordinal(), pos.ordinal(), pos.ordinal(), MediaManifest.AssetState.PUBLISHED));
        }
        MediaManifest manifest = new MediaManifest(
                MediaManifest.CURRENT_SCHEMA_VERSION, id.mediaSetId(),
                id.eventId(), id.laneUid(), id.cameraUid(),
                createdAt, 85,
                MediaManifest.LifecycleState.AVAILABLE, MediaManifest.Hold.none(),
                new MediaManifest.Source("videos/" + sourceKey, MediaSetStore.sha256(sourceBytes),
                        sourceBytes.length, "h264", 5,
                        createdAt.plusSeconds(3600), MediaManifest.SourceState.PRESERVED_FOR_ROLLBACK),
                assets);
        store.publishManifest(id, manifest);
    }

    private static byte[] validBaselineJpeg() throws Exception {
        BufferedImage img = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, "jpg", out));
        return out.toByteArray();
    }

    private static final class CountingListBucketStore extends FileSystemBucketStore {
        final AtomicInteger listCalls = new AtomicInteger();

        CountingListBucketStore(Path root) throws Exception {
            super(root);
        }

        @Override
        public List<String> listObjects(String bucketName) throws org.sensorhub.api.datastore.DataStoreException {
            listCalls.incrementAndGet();
            return super.listObjects(bucketName);
        }

        @Override
        public List<String> listObjects(String bucketName, String keyPrefix)
                throws org.sensorhub.api.datastore.DataStoreException {
            listCalls.incrementAndGet();
            return super.listObjects(bucketName, keyPrefix);
        }

        @Override
        public List<String> listObjects(String bucketName, String keyPrefix, String keySuffix, int limit)
                throws org.sensorhub.api.datastore.DataStoreException {
            listCalls.incrementAndGet();
            return super.listObjects(bucketName, keyPrefix, keySuffix, limit);
        }

        @Override
        public ObjectListingPage listObjectsPage(String bucketName, String keyPrefix, String keySuffix,
                                                 String afterCursor, int limit)
                throws org.sensorhub.api.datastore.DataStoreException {
            listCalls.incrementAndGet();
            return super.listObjectsPage(bucketName, keyPrefix, keySuffix, afterCursor, limit);
        }
    }
}
