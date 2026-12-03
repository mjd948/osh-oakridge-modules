/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.uff;

import com.botts.impl.service.oscar.uff.WcoUffModels.DeclarationInfo;
import com.botts.impl.service.oscar.uff.WcoUffModels.UffCaseMetadata;
import com.botts.impl.service.oscar.uff.WcoUffModels.UffSummaryRecord;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class UffShardIndexStoreTest {

    private static final Logger LOG = LoggerFactory.getLogger(UffShardIndexStoreTest.class);
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void shardsAcrossMonthsWithHotLimitTenAndSupportsExactContainsFuzzyAndTimePruning() throws Exception {
        Path uffDir = tempFolder.newFolder("uff-sharded").toPath();
        UffShardIndexStore store = new UffShardIndexStore(uffDir, 10, LOG);

        // Zero files/dirs created before first persist
        assertFalse(Files.exists(store.indexDir()));

        List<UffSummaryRecord> records = new ArrayList<>();

        // 12 newest records in 2026-11 (top 10 go to hot RAM, 2 spill into cold 2026-11 shard)
        for (int i = 0; i < 12; i++) {
            long ts = Instant.parse("2026-11-20T10:00:00Z").plusSeconds(i * 600L).toEpochMilli();
            String uuid = String.format("00000000-0000-4000-8000-%012d", 100 + i);
            records.add(summary(uuid, "3.0", "2026/11/20/SCAN-NOV/" + uuid + ".uff",
                    "SCAN-NOV", Instant.ofEpochMilli(ts).toString(), ts,
                    "NOVU1000" + String.format("%03d", i)));
        }

        // 6 records in 2025-07 (entirely on disk shard)
        String coldExactUuid = "22222222-3333-4444-8555-666666666666";
        long julyBase = Instant.parse("2025-07-15T12:00:00Z").toEpochMilli();
        records.add(summary(coldExactUuid, "2.0", "2025/07/15/SCAN-JUL/" + coldExactUuid + ".uff",
                "SCAN-JUL", "2025-07-15T12:00:00Z", julyBase, "MSMU648419B"));
        for (int i = 1; i < 6; i++) {
            long ts = julyBase + i * 300_000L;
            String uuid = String.format("22222222-3333-4444-8555-%012d", 200 + i);
            records.add(summary(uuid, "2.0", "2025/07/15/SCAN-JUL/" + uuid + ".uff",
                    "SCAN-JUL", Instant.ofEpochMilli(ts).toString(), ts,
                    "JULU5500" + String.format("%03d", i)));
        }

        // 6 records in 2024-03 (entirely on disk shard) — includes targets for first-3 & last-3 fuzzy mutations
        String coldFrontMutUuid = "33333333-4444-4555-8666-777777777771";
        String coldBackMutUuid = "33333333-4444-4555-8666-777777777772";
        String coldDelUuid = "33333333-4444-4555-8666-777777777773";
        long marBase = Instant.parse("2024-03-10T08:00:00Z").toEpochMilli();
        records.add(summary(coldFrontMutUuid, "3.0", "2024/03/10/SCAN-MAR/" + coldFrontMutUuid + ".uff",
                "SCAN-MAR", "2024-03-10T08:00:00Z", marBase, "CMAU9876543"));
        records.add(summary(coldBackMutUuid, "3.0", "2024/03/10/SCAN-MAR/" + coldBackMutUuid + ".uff",
                "SCAN-MAR", "2024-03-10T08:10:00Z", marBase + 600_000L, "HLXU1234568"));
        records.add(summary(coldDelUuid, "3.0", "2024/03/10/SCAN-MAR/" + coldDelUuid + ".uff",
                "SCAN-MAR", "2024-03-10T08:20:00Z", marBase + 1_200_000L, "TEMU778899"));
        for (int i = 3; i < 6; i++) {
            long ts = marBase + i * 600_000L;
            String uuid = String.format("33333333-4444-4555-8666-%012d", 300 + i);
            records.add(summary(uuid, "3.0", "2024/03/10/SCAN-MAR/" + uuid + ".uff",
                    "SCAN-MAR", Instant.ofEpochMilli(ts).toString(), ts,
                    "MARU3300" + String.format("%03d", i)));
        }

        // 2 undated records (scanEpochMillis == 0 -> shards/undated.ndjson.gz)
        String undatedUuid = "44444444-5555-4666-8777-888888888881";
        records.add(summary(undatedUuid, "2.0", "legacy/" + undatedUuid + ".uff",
                "SCAN-LEG", "", 0L, "LEGU9998887"));
        records.add(summary("44444444-5555-4666-8777-888888888882", "2.0", "legacy/other.uff",
                "SCAN-LEG", "", 0L, "LEGU1112223"));

        store.replaceAllAndPersist(records, Map.of());

        assertEquals(26, store.totalIndexed());
        assertEquals(10, store.hotIndexedCount());
        assertEquals(4, store.shardCount()); // 2026-11, 2025-07, 2024-03, undated
        assertTrue(Files.isRegularFile(store.manifestFile()));
        assertTrue(Files.isRegularFile(store.shardsDir().resolve("2026-11.ndjson.gz")));
        assertTrue(Files.isRegularFile(store.shardsDir().resolve("2025-07.ndjson.gz")));
        assertTrue(Files.isRegularFile(store.shardsDir().resolve("2024-03.ndjson.gz")));
        assertTrue(Files.isRegularFile(store.shardsDir().resolve("undated.ndjson.gz")));

        // 1. Exact UUID lookup on cold disk shards (early return on 1st match + Bloom pruning on older shards)
        UffShardIndexStore.SearchOutcome byUuid = store.search(coldExactUuid, "", "", null, 0, true, 10);
        assertEquals(1, byUuid.totalMatches());
        assertEquals(coldExactUuid, byUuid.matches().get(0).uffUuid());
        assertEquals("Should short-circuit after scanning only the matching cold shard", 1, byUuid.diskShardsScanned());

        UffShardIndexStore.SearchOutcome byUndatedUuid = store.search(undatedUuid, "", "", null, 0, true, 10);
        assertEquals(1, byUndatedUuid.totalMatches());
        assertEquals(undatedUuid, byUndatedUuid.matches().get(0).uffUuid());
        assertEquals("Should scan only the undated shard for undatedUuid", 1, byUndatedUuid.diskShardsScanned());
        assertTrue("Non-matching cold shards should be pruned by UUID Bloom filter",
                byUndatedUuid.diskShardsPrunedByBloom() >= 2);
        assertNotNull(store.findSummaryByUuid(coldExactUuid));
        assertNotNull(store.findSummaryByUuid(undatedUuid));

        // 2. Substring contains lookup (len >= 3) on cold disk shard
        UffShardIndexStore.SearchOutcome contains = store.search("", "64841", "", null, 0, false, 10);
        assertEquals(1, contains.totalMatches());
        assertEquals(coldExactUuid, contains.matches().get(0).uffUuid());
        assertFalse(contains.matches().get(0).fuzzyMatch());
        assertTrue("Contains len >= 3 should prune non-matching shards via trigram Bloom",
                contains.diskShardsPrunedByBloom() >= 2);

        // 3. 1-edit fuzzy OCR lookups across cold disk shards (mutation in first 3, last 3, insertion/deletion)
        // 3a. Mutation in LAST char: query MSMU6484193 vs stored MSMU648419B (first3 "MSM" intact)
        UffShardIndexStore.SearchOutcome fuzzyLast = store.search("", "MSMU6484193", "", null, 0, true, 10);
        assertEquals(1, fuzzyLast.totalMatches());
        assertEquals(coldExactUuid, fuzzyLast.matches().get(0).uffUuid());
        assertTrue(fuzzyLast.matches().get(0).fuzzyMatch());

        // 3b. Mutation in FIRST char: query GMAU9876543 vs stored CMAU9876543 (last3 "543" intact)
        UffShardIndexStore.SearchOutcome fuzzyFirst = store.search("", "GMAU9876543", "", null, 0, true, 10);
        assertEquals(1, fuzzyFirst.totalMatches());
        assertEquals(coldFrontMutUuid, fuzzyFirst.matches().get(0).uffUuid());
        assertTrue(fuzzyFirst.matches().get(0).fuzzyMatch());

        // 3c. Mutation in LAST 3 chars: query HLXU123456B vs stored HLXU1234568 (first3 "HLX" intact)
        UffShardIndexStore.SearchOutcome fuzzyBack = store.search("", "HLXU123456B", "", null, 0, true, 10);
        assertEquals(1, fuzzyBack.totalMatches());
        assertEquals(coldBackMutUuid, fuzzyBack.matches().get(0).uffUuid());
        assertTrue(fuzzyBack.matches().get(0).fuzzyMatch());

        // 3d. 1-char extra check digit in query: query TEMU7788990 vs stored TEMU778899 (first3 "TEM" intact)
        UffShardIndexStore.SearchOutcome fuzzyLenDiff = store.search("", "TEMU7788990", "", null, 0, true, 10);
        assertEquals(1, fuzzyLenDiff.totalMatches());
        assertEquals(coldDelUuid, fuzzyLenDiff.matches().get(0).uffUuid());
        assertTrue(fuzzyLenDiff.matches().get(0).fuzzyMatch());

        // 4. Time-window shard pruning (60-minute window around 2025-07-15T12:00:00Z prunes 2026-11, 2024-03, undated)
        UffShardIndexStore.SearchOutcome timeWindow = store.search("", "", "", julyBase, 60, false, 20);
        assertEquals(6, timeWindow.totalMatches());
        assertEquals("Only the overlapping 2025-07 cold shard should be opened from disk",
                1, timeWindow.diskShardsScanned());
        assertEquals("2026-11, 2024-03, and undated cold shards must be pruned by time window",
                3, timeWindow.diskShardsPrunedByTime());

        // 5. Persistence & reload across fresh restart
        UffShardIndexStore reloaded = new UffShardIndexStore(uffDir, 10, LOG);
        assertTrue(reloaded.loadFromDisk());
        assertEquals(26, reloaded.totalIndexed());
        assertEquals(10, reloaded.hotIndexedCount());
        assertEquals(4, reloaded.shardCount());
        assertEquals(List.of("SCAN-JUL", "SCAN-LEG", "SCAN-MAR", "SCAN-NOV"), reloaded.allScanners());
        assertEquals(coldFrontMutUuid, reloaded.findSummaryByUuid(coldFrontMutUuid).uffUuid());
        assertEquals(1, reloaded.search("", "GMAU9876543", "", null, 0, true, 10).totalMatches());
    }

    @Test
    public void migratesLegacyIndexCacheGzOnStartupAndDeletesLegacyFile() throws Exception {
        Path root = tempFolder.newFolder("legacy-migration").toPath();
        Path uffDir = Files.createDirectories(root.resolve("uff-state"));
        Path nasDir = Files.createDirectories(root.resolve("nas-share"));

        // Write enabled uff-config.json
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("enabled", true);
        cfg.put("sourceType", "local");
        cfg.put("localPath", nasDir.toString());
        cfg.put("correlationWindowMinutes", 60);
        cfg.put("allowFuzzyOcrMatch", true);
        Files.writeString(uffDir.resolve("uff-config.json"), GSON.toJson(cfg), StandardCharsets.UTF_8);

        // Write legacy index-cache.json.gz with 2 records from different months
        String u1 = "aaaa1111-1111-4111-8111-111111111111";
        String u2 = "bbbb2222-2222-4222-8222-222222222222";
        List<Map<String, Object>> legacyEntries = List.of(
                legacyEntry("2024/05/SCAN1/" + u1 + ".uff", u1, "2.0", "SCAN1", "2024-05-10T10:00:00Z", "MSCU1112223"),
                legacyEntry("2026/09/SCAN2/" + u2 + ".uff", u2, "3.0", "SCAN2", "2026-09-20T14:00:00Z", "HLXU9998881")
        );
        Path legacyGz = uffDir.resolve("index-cache.json.gz");
        try (var out = new GZIPOutputStream(Files.newOutputStream(legacyGz))) {
            out.write(GSON.toJson(legacyEntries).getBytes(StandardCharsets.UTF_8));
        }

        CargoUffManager manager = new CargoUffManager(uffDir, LOG, () -> null, 1);
        manager.restoreOnStartup();
        try {
            assertEquals(2, manager.getAdminStatus().get("indexedCount"));
            assertEquals(2, manager.shardStore().shardCount());
            assertTrue("Sharded manifest.json.gz must be created after migration",
                    Files.isRegularFile(uffDir.resolve("index/manifest.json.gz")));
            assertTrue(Files.isRegularFile(uffDir.resolve("index/shards/2024-05.ndjson.gz")));
            assertTrue(Files.isRegularFile(uffDir.resolve("index/shards/2026-09.ndjson.gz")));
            assertFalse("Legacy index-cache.json.gz should be removed after atomic migration",
                    Files.exists(legacyGz));

            // Search cold 2024-05 shard directly via migrated sharded store (hotSummaryLimit == 1)
            assertEquals(u1, manager.shardStore().findSummaryByUuid(u1).uffUuid());
            UffShardIndexStore.SearchOutcome migratedSearch = manager.shardStore().search(
                    "", "MSCU1112223", "", null, 0, false, 10);
            assertEquals(1, migratedSearch.totalMatches());
            assertEquals(u1, migratedSearch.matches().get(0).uffUuid());
        } finally {
            manager.shutdown();
        }
    }

    @Test
    public void incrementalDirectoryMtimeSkipsUnchangedOldLeafDirsAndForceRescans() throws Exception {
        Path root = tempFolder.newFolder("incremental-mtime").toPath();
        Path nasRoot = Files.createDirectories(root.resolve("nas-share"));
        Path oldLeafDir = Files.createDirectories(nasRoot.resolve("2024/03/15/SCAN-OLD"));
        Path recentLeafDir = Files.createDirectories(nasRoot.resolve("2026/12/01/SCAN-NEW"));

        String oldUuid = "55555555-1111-4111-8111-111111111111";
        String newUuid = "66666666-2222-4222-8222-222222222222";
        writeMinimalUff(oldLeafDir.resolve(oldUuid + ".uff"), oldUuid, "SCAN-OLD", "2024-03-15T10:00:00Z", "OLDU1234567");
        writeMinimalUff(recentLeafDir.resolve(newUuid + ".uff"), newUuid, "SCAN-NEW", "2026-12-01T10:00:00Z", "NEWU7654321");

        // Backdate the old leaf directory mtime to > 48h in the past
        long nowMs = Instant.parse("2026-12-01T18:00:00Z").toEpochMilli();
        long oldMtimeMs = nowMs - (72L * 3600_000L);
        Files.setLastModifiedTime(oldLeafDir, FileTime.fromMillis(oldMtimeMs));
        Files.setLastModifiedTime(recentLeafDir, FileTime.fromMillis(nowMs - 3600_000L));

        Path uffDir = root.resolve("uff-state");
        CargoUffManager manager = new CargoUffManager(uffDir, LOG, () -> null, 1);
        try {
            // Configure enabled (initial force refresh indexes both)
            manager.updateConfig(true, "local", "", "", nasRoot.toString(), "", "", null, false, 60, true);
            assertEquals(2, manager.getAdminStatus().get("indexedCount"));

            // Refresh at t0 (forced) to anchor CachedDirState.lastFullVerifyMs = nowMs
            manager.refreshIndex(true, nowMs);
            assertEquals(0, manager.lastRefreshSkippedDirs());
            assertEquals("Unchanged archives must not be re-parsed on forced walk", 0, manager.lastRefreshParsedCount());
            assertTrue(manager.shardStore().dirStates().containsKey("2024/03/15/SCAN-OLD"));

            // Incremental non-forced refresh 1 minute later (> 15s freshness TTL, < 6h full verify TTL):
            // old leaf dir (depth 4 >= 2, mtime < now - 24h, not today/yesterday) MUST be skipped!
            manager.refreshIndex(false, nowMs + 60_000L);
            assertTrue("Unchanged old leaf directory must be skipped on non-forced refresh",
                    manager.lastRefreshSkippedDirs() >= 1);
            assertEquals(0, manager.lastRefreshParsedCount());
            assertEquals(2, manager.getAdminStatus().get("indexedCount"));
            assertNotNull("Skipped cold archive must remain searchable",
                    manager.shardStore().findSummaryByUuid(oldUuid));

            // Forced refresh 2 minutes later MUST walk everything (0 skipped dirs)
            manager.refreshIndex(true, nowMs + 120_000L);
            assertEquals("force=true must walk every directory without skipping", 0, manager.lastRefreshSkippedDirs());
            assertEquals(0, manager.lastRefreshParsedCount());
            assertEquals(2, manager.getAdminStatus().get("indexedCount"));

            // After 6h full-verify TTL expires, even non-forced refresh must re-walk old leaf dir
            manager.refreshIndex(false, nowMs + (7L * 3600_000L));
            assertEquals("Expired 6h full-verify TTL must re-walk leaf dir", 0, manager.lastRefreshSkippedDirs());
            assertEquals(2, manager.getAdminStatus().get("indexedCount"));
        } finally {
            manager.shutdown();
        }
    }

    private static UffSummaryRecord summary(
            String uuid,
            String version,
            String relPath,
            String scannerId,
            String scanTs,
            long scanEpochMs,
            String containerId
    ) {
        return new UffSummaryRecord(
                uuid,
                version,
                uuid + ".uff",
                relPath,
                2048L,
                scanEpochMs > 0 ? scanEpochMs : 1_700_000_000_000L,
                scannerId,
                "Leidos",
                "VACIS",
                scanTs,
                scanEpochMs,
                containerId,
                "",
                new String[]{containerId},
                new String[]{containerId},
                "6802.93",
                "Test Cargo",
                12000.0,
                UffSummaryRecord.FLAG_HAS_PREVIEW,
                (short) 0,
                "Clear"
        ).compacted();
    }

    private static Map<String, Object> legacyEntry(
            String relPath,
            String uuid,
            String version,
            String scannerId,
            String scanTs,
            String containerId
    ) {
        long epochMs = Instant.parse(scanTs).toEpochMilli();
        UffCaseMetadata meta = new UffCaseMetadata(
                uuid, version, uuid + ".uff", relPath, 1024L, epochMs,
                scannerId, "Leidos", "VACIS", "SN1", "CASE1", "US", null, null,
                scanTs, epochMs, 1000L, containerId, "", "Truck", 12000.0, null, 40,
                List.of(containerId), List.of(containerId), List.of(),
                new DeclarationInfo("C1", "", "", "", "", "8504.40", "Electronics", "KG", 100.0),
                "", 0L, List.of(), List.of(), "", "Clear", "", "", List.of(), "preview.jpg", 128L
        );
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("relativePath", relPath);
        rec.put("sizeBytes", 1024L);
        rec.put("mtimeMillis", epochMs);
        rec.put("metadata", meta);
        return rec;
    }

    private static void writeMinimalUff(
            Path dest,
            String uuid,
            String scannerId,
            String timestampIso,
            String containerNum
    ) throws IOException {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <UFF xmlns="http://tempuri.org/UFF3.0.xsd">
                  <Id>%s</Id>
                  <Target>
                    <EventId>11111111-1111-4111-8111-111111111111</EventId>
                    <InspectionSystem><Identifier>%s</Identifier></InspectionSystem>
                    <TimeStamp>%s</TimeStamp>
                    <Vehicle><Container><ContainerNum>%s</ContainerNum></Container></Vehicle>
                  </Target>
                  <Scan>
                    <EventId>22222222-2222-4222-8222-222222222222</EventId>
                    <TimeStamp>%s</TimeStamp>
                  </Scan>
                </UFF>
                """.formatted(uuid, scannerId, timestampIso, containerNum, timestampIso);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            zos.putNextEntry(new ZipEntry("version"));
            zos.write("3.0".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry(uuid + ".xml"));
            zos.write(xml.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        Files.write(dest, bos.toByteArray());
    }
}
