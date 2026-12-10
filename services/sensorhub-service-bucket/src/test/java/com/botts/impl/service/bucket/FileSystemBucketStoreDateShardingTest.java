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

package com.botts.impl.service.bucket;

import com.botts.impl.service.bucket.filesystem.FileSystemBucketStore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@code ORNL/oscar#255} date-sharded {@code YYYY/MM/} bucket layout,
 * bidirectional dual-read fallback, symlink rejection, and bounded non-crawl operations in
 * {@link FileSystemBucketStore}.
 */
public class FileSystemBucketStoreDateShardingTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-12-09T15:00:00Z"), ZoneOffset.UTC);

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void autoShardsFlatWritesInHighCardinalityBucketsAndSupportsBidirectionalDualRead() throws Exception {
        Path root = tmp.newFolder("buckets").toPath();
        FileSystemBucketStore store = new FileSystemBucketStore(root, 50, FIXED_CLOCK);
        store.createBucket("dailyfiles");
        store.createBucket("adjudication");
        store.createBucket("reports");
        store.createBucket("sitemap");

        // 1. Embedded ISO date routes to that exact YYYY/MM/
        store.putObject("dailyfiles", "lane01_2025-07-19.csv",
                bytes("row1\n"), Map.of("Content-Type", "text/csv"));
        assertTrue(Files.isRegularFile(root.resolve("dailyfiles/2025/07/lane01_2025-07-19.csv")));
        assertFalse(Files.exists(root.resolve("dailyfiles/lane01_2025-07-19.csv")));

        // Flat read transparently resolves sharded copy
        assertTrue(store.objectExists("dailyfiles", "lane01_2025-07-19.csv"));
        assertTrue(store.objectExists("dailyfiles/lane01_2025-07-19.csv"));
        assertEquals("row1\n", readUtf8(store, "dailyfiles", "lane01_2025-07-19.csv"));
        assertEquals("dailyfiles/2025/07/lane01_2025-07-19.csv",
                store.getRelativeResourceURI("dailyfiles", "lane01_2025-07-19.csv"));
        assertEquals(root.resolve("dailyfiles/2025/07/lane01_2025-07-19.csv").toRealPath().toString(),
                store.getResourceURI("dailyfiles", "lane01_2025-07-19.csv"));

        // 2. Non-date flat keys use current UTC clock YYYY/MM/
        store.putObject("adjudication", "evidence-note.txt",
                bytes("verified"), Map.of("Content-Type", "text/plain"));
        assertTrue(Files.isRegularFile(root.resolve("adjudication/2026/12/evidence-note.txt")));
        assertTrue(store.objectExists("adjudication", "evidence-note.txt"));
        assertEquals("verified", readUtf8(store, "adjudication", "evidence-note.txt"));

        // 3. createObject in sharded bucket returns YYYY/MM/<uuid>.ext
        String createdKey = store.createObject("reports", bytes("pdf-data"),
                Map.of("Content-Type", "application/pdf"));
        assertTrue("Expected YYYY/MM/ prefix on created report key: " + createdKey,
                createdKey.startsWith("2026/12/") && createdKey.endsWith(".pdf"));
        assertTrue(Files.isRegularFile(root.resolve("reports").resolve(createdKey)));

        // 4. Reverse direction dual-read: pre-v4.4.0 flat file readable by both flat AND YYYY/MM/ key
        Path legacyReport = root.resolve("reports/legacy-report.txt");
        Files.writeString(legacyReport, "pre-upgrade-report", StandardCharsets.UTF_8);
        assertTrue(store.objectExists("reports", "legacy-report.txt"));
        assertTrue(store.objectExists("reports", "2026/12/legacy-report.txt"));
        assertEquals("pre-upgrade-report", readUtf8(store, "reports", "2026/12/legacy-report.txt"));

        // 5. Non-sharded buckets, dot-anchors, and explicit subdirs stay untouched
        store.putObject("sitemap", "diagram.png", bytes("png"), Map.of("Content-Type", "image/png"));
        assertTrue(Files.isRegularFile(root.resolve("sitemap/diagram.png")));

        store.putObject("dailyfiles", "2026-12-01/file-1.txt", bytes("explicit"),
                Map.of("Content-Type", "text/plain"));
        assertTrue(Files.isRegularFile(root.resolve("dailyfiles/2026-12-01/file-1.txt")));

        Path anchorPath = Path.of(store.getWritableResourceURI("dailyfiles", ".oscar-dailyfiles-path-anchor"));
        assertEquals(root.resolve("dailyfiles").toRealPath(), anchorPath.getParent().toRealPath());
    }

    @Test
    public void overwriteClearsStaleLegacyFlatCopyAndAppendPreservesActiveLegacyFlatFile() throws Exception {
        Path root = tmp.newFolder("buckets-overwrite").toPath();
        FileSystemBucketStore store = new FileSystemBucketStore(root, 50, FIXED_CLOCK);
        store.createBucket("adjudication");
        store.createBucket("dailyfiles");

        // Overwrite via InputStream removes stale legacy flat copy
        Path legacyAdj = root.resolve("adjudication/case-42.txt");
        Files.writeString(legacyAdj, "old-flat", StandardCharsets.UTF_8);
        store.putObject("adjudication", "case-42.txt", bytes("new-sharded"),
                Map.of("Content-Type", "text/plain"));
        assertFalse("Stale legacy flat file must be removed after sharded overwrite", Files.exists(legacyAdj));
        assertTrue(Files.isRegularFile(root.resolve("adjudication/2026/12/case-42.txt")));
        assertEquals("new-sharded", readUtf8(store, "adjudication", "case-42.txt"));

        // Overwrite via OutputStream also removes stale legacy flat copy on close
        Path legacyAdj2 = root.resolve("adjudication/case-43.txt");
        Files.writeString(legacyAdj2, "old-flat-2", StandardCharsets.UTF_8);
        try (OutputStream out = store.putObject("adjudication", "case-43.txt", Map.of("Content-Type", "text/plain"))) {
            out.write("new-sharded-2".getBytes(StandardCharsets.UTF_8));
        }
        assertFalse(Files.exists(legacyAdj2));
        assertEquals("new-sharded-2", readUtf8(store, "adjudication", "case-43.txt"));

        // Append on existing legacy flat file keeps appending in-place without splitting day
        Path activeLegacyDaily = root.resolve("dailyfiles/rpm01_2026-12-09.csv");
        Files.writeString(activeLegacyDaily, "L1\n", StandardCharsets.UTF_8);
        try (OutputStream out = store.appendObject("dailyfiles", "rpm01_2026-12-09.csv",
                Map.of("Content-Type", "text/csv"))) {
            out.write("L2\n".getBytes(StandardCharsets.UTF_8));
        }
        assertEquals("L1\nL2\n", Files.readString(activeLegacyDaily, StandardCharsets.UTF_8));
        assertFalse(Files.exists(root.resolve("dailyfiles/2026/12/rpm01_2026-12-09.csv")));

        // Delete removes sharded file even when addressed by flat key
        store.deleteObject("adjudication", "case-42.txt");
        assertFalse(store.objectExists("adjudication", "case-42.txt"));
        assertFalse(Files.exists(root.resolve("adjudication/2026/12/case-42.txt")));
    }

    @Test
    public void dualReadAndNonWalkDeleteBucketRejectAndSkipSymlinks() throws Exception {
        Path root = tmp.newFolder("buckets-sym").toPath();
        Path outside = tmp.newFolder("outside").toPath();
        Path secret = outside.resolve("secret.txt");
        Files.writeString(secret, "do-not-read-or-delete", StandardCharsets.UTF_8);

        FileSystemBucketStore store = new FileSystemBucketStore(root, 50, FIXED_CLOCK);
        store.createBucket("reports");
        Path monthDir = Files.createDirectories(root.resolve("reports/2026/11"));
        Path linkFile = monthDir.resolve("secret.txt");
        try {
            Files.createSymbolicLink(linkFile, secret);
        } catch (UnsupportedOperationException | IOException e) {
            return; // Platform does not permit symlink creation
        }

        assertFalse("Dual-read must ignore symlinked target inside YYYY/MM/",
                store.objectExists("reports", "secret.txt"));
        assertEquals(0L, store.getNumObjects("reports"));
        assertEquals(List.of(), store.listObjects("reports"));

        // Deleting bucket must delete only the symlink itself, never the outside target file
        store.deleteBucket("reports");
        assertFalse(store.bucketExists("reports"));
        assertEquals("do-not-read-or-delete", Files.readString(secret, StandardCharsets.UTF_8));
    }

    private static ByteArrayInputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String readUtf8(FileSystemBucketStore store, String bucket, String key) throws Exception {
        try (InputStream in = store.getObject(bucket, key)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
