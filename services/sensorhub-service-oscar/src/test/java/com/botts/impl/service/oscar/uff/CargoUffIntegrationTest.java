/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.uff;

import com.botts.impl.service.bucket.filesystem.FileSystemBucketStore;
import com.botts.impl.service.oscar.uff.UffSmbConnector.CachedDirState;
import com.botts.impl.service.oscar.uff.UffSmbConnector.ParsedSmbEndpoint;
import com.botts.impl.service.oscar.uff.UffSmbConnector.RemoteUffFileEntry;
import com.botts.impl.service.oscar.uff.UffSmbConnector.SmbSessionHandle;
import com.botts.impl.service.oscar.uff.UffSmbConnector.UffDiscoveryResult;
import com.botts.impl.service.oscar.uff.WcoUffModels.UffCaseMetadata;
import com.botts.impl.service.oscar.uff.WcoUffModels.UffSearchMatch;
import com.hierynomus.mserref.NtStatus;
import com.hierynomus.mssmb2.SMB2MessageCommandCode;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.protocol.transport.TransportException;
import com.hierynomus.smbj.common.SMBRuntimeException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketException;
import java.nio.channels.ClosedChannelException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class CargoUffIntegrationTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void defaultDisabledAndParsesUff2AndUff3WithFuzzyOcrAndStaging() throws Exception {
        Path tempDir = tempFolder.getRoot().toPath();
        Path uffStateDir = tempDir.resolve("extensions/uff");
        Path bucketDir = tempDir.resolve("buckets");
        Files.createDirectories(bucketDir);
        FileSystemBucketStore bucketStore = new FileSystemBucketStore(bucketDir);

        CargoUffManager manager = new CargoUffManager(
                uffStateDir,
                LoggerFactory.getLogger(CargoUffIntegrationTest.class),
                () -> bucketStore
        );
        manager.restoreOnStartup();

        Map<String, Object> initial = manager.getPublicActiveInfo();
        assertEquals(Boolean.FALSE, initial.get("enabled"));
        assertFalse("Disabled CargoUffManager must create zero directories or files",
                Files.exists(uffStateDir));
        assertFalse("Disabled CargoUffManager must spawn zero OSCAR-uff-indexer threads",
                Thread.getAllStackTraces().keySet().stream()
                        .anyMatch(t -> "OSCAR-uff-indexer".equals(t.getName()) && t.isAlive()));

        // Build synthetic commercial NAS folder layout: 2026/11/20/<ScannerID>/<uuid>.uff
        Path nasRoot = tempDir.resolve("nas-share/2026/11/20");
        Path lane1 = nasRoot.resolve("EAGLE-P60-LANE01");
        Path lane2 = nasRoot.resolve("VACIS-M6500-03");
        Files.createDirectories(lane1);
        Files.createDirectories(lane2);

        String uuidSparse = "67c041a5-3500-415a-b571-1e805de813f5";
        String uuidTier3 = "772e9494-96b1-433b-902e-fb39a864edc6";

        writeSampleUff2Sparse(lane1.resolve(uuidSparse + ".uff"), uuidSparse);
        writeSampleUff3Full(lane2.resolve(uuidTier3 + ".uff"), uuidTier3, "MSMU648419B"); // 1-char OCR noise: 3 -> B!

        Map<String, Object> status = manager.updateConfig(
                true,
                "local",
                "",
                "",
                tempDir.resolve("nas-share").toString(),
                "",
                "",
                "SuperSecretReadOnlyPass!",
                false,
                60,
                true
        );
        assertEquals(Boolean.TRUE, status.get("enabled"));
        assertEquals(2, status.get("indexedCount"));
        assertEquals(1L, status.get("uff2Count"));
        assertEquals(1L, status.get("uff3Count"));
        assertEquals(Boolean.TRUE, status.get("passwordConfigured"));
        String persistedJson = Files.readString(uffStateDir.resolve("uff-config.json"), StandardCharsets.UTF_8);
        assertFalse("Plaintext password must never be persisted", persistedJson.contains("SuperSecretReadOnlyPass!"));

        // 1. Omnibox UUID / Windows UNC path lookup for Tier-1 Sparse scan
        @SuppressWarnings("unchecked")
        List<UffSearchMatch> byUnc = (List<UffSearchMatch>) manager.search(
                "\\\\nas.port.local\\uff\\2026\\11\\20\\EAGLE-P60-LANE01\\" + uuidSparse + ".uff",
                null, null, null, null, null, null
        ).get("matches");
        assertEquals(1, byUnc.size());
        assertEquals(uuidSparse, byUnc.get(0).uffUuid());
        assertEquals("2.0", byUnc.get(0).uffVersion());

        // 2. 1-Character OCR Fuzzy Correlation (querying exact ground-truth MSMU6484193 matches scanner OCR MSMU648419B)
        @SuppressWarnings("unchecked")
        List<UffSearchMatch> fuzzyMatches = (List<UffSearchMatch>) manager.search(
                null, "MSMU 648419-3", null, null, 0, true, 10
        ).get("matches");
        assertEquals(1, fuzzyMatches.size());
        assertEquals(uuidTier3, fuzzyMatches.get(0).uffUuid());
        assertTrue(fuzzyMatches.get(0).fuzzyMatch());
        assertEquals("MSMU648419B", fuzzyMatches.get(0).matchedIdentifier());
        assertTrue(fuzzyMatches.get(0).hasManifestPdf());
        assertTrue(fuzzyMatches.get(0).hasRadiationN42());
        assertEquals(1, fuzzyMatches.get(0).annotationCount());

        // 3. Zero-download adjudication staging extracts .uffref.json + manifest PDF + .n42 into bucketStore
        Map<String, Object> staged = manager.stageForAdjudication(uuidTier3);
        assertEquals(Boolean.TRUE, staged.get("ok"));
        String refKey = (String) staged.get("referenceKey");
        assertNotNull(refKey);
        assertFalse(((String) staged.get("manifestUri")).isEmpty());
        assertFalse(((String) staged.get("n42Uri")).isEmpty());
        assertFalse(((String) staged.get("n42ContentBase64")).isEmpty());

        // Re-inspecting via .uffref.json bucket key resolves the full UFF 3.0 metadata cleanly
        UffCaseMetadata viaRef = manager.getCaseMetadata(null, refKey);
        assertEquals(uuidTier3, viaRef.uffUuid());
        assertEquals("6802.93", viaRef.declaration().hsCode());
        assertEquals(1, viaRef.xrayFiles().size());

        // 4. Reset returns cleanly to disabled with zero indexed state and removes sharded index dir
        Map<String, Object> afterReset = manager.resetToDisabled();
        assertEquals(Boolean.FALSE, afterReset.get("enabled"));
        assertEquals(0, afterReset.get("indexedCount"));
        assertFalse("resetToDisabled must delete sharded index directory",
                Files.exists(uffStateDir.resolve("index")));
    }

    @Test
    public void newestFirstDiscoveryConfigurableCapShardedCacheTelemetryAndLazyReloadWorkCleanly() throws Exception {
        // 1. Cap resolution default (500,000) + clamping [1, 2_000_000]
        String prevProp = System.getProperty(UffSmbConnector.PROP_MAX_INDEXED_FILES);
        try {
            System.clearProperty(UffSmbConnector.PROP_MAX_INDEXED_FILES);
            assertEquals(500_000, UffSmbConnector.resolveMaxDiscoveredFiles());
            assertEquals(UffSmbConnector.DEFAULT_MAX_DISCOVERED_FILES, UffSmbConnector.resolveMaxDiscoveredFiles());
            System.setProperty(UffSmbConnector.PROP_MAX_INDEXED_FILES, "0");
            assertEquals(UffSmbConnector.MIN_DISCOVERED_FILES, UffSmbConnector.resolveMaxDiscoveredFiles());
            System.setProperty(UffSmbConnector.PROP_MAX_INDEXED_FILES, "50");
            assertEquals(50, UffSmbConnector.resolveMaxDiscoveredFiles());
            System.setProperty(UffSmbConnector.PROP_MAX_INDEXED_FILES, "9999999");
            assertEquals(UffSmbConnector.MAX_DISCOVERED_FILES_UPPER, UffSmbConnector.resolveMaxDiscoveredFiles());
            System.setProperty(UffSmbConnector.PROP_MAX_INDEXED_FILES, "75000");
            assertEquals(75_000, UffSmbConnector.resolveMaxDiscoveredFiles());
        } finally {
            if (prevProp == null) {
                System.clearProperty(UffSmbConnector.PROP_MAX_INDEXED_FILES);
            } else {
                System.setProperty(UffSmbConnector.PROP_MAX_INDEXED_FILES, prevProp);
            }
        }

        // 2. Newest-first directory traversal (2026/12 before 2022/01) + honest truncation & discoveredTotal
        Path tempDir = tempFolder.getRoot().toPath();
        Path nasRoot = tempDir.resolve("newest-first-nas");
        Path dir2022 = Files.createDirectories(nasRoot.resolve("2022/01/SCAN-A"));
        Path dir2025 = Files.createDirectories(nasRoot.resolve("2025/06/SCAN-A"));
        Path dir2026 = Files.createDirectories(nasRoot.resolve("2026/12/SCAN-A"));

        String u1 = "11111111-1111-4111-8111-111111111111";
        String u2 = "22222222-2222-4222-8222-222222222222";
        String u3 = "33333333-3333-4333-8333-333333333333";
        String u4 = "44444444-4444-4444-8444-444444444444";
        writeSampleUff2Sparse(dir2022.resolve(u1 + ".uff"), u1, "2022-01-15T10:00:00Z");
        writeSampleUff3Full(dir2025.resolve(u2 + ".uff"), u2, "MSMU648419B", "2025-06-15T10:00:00Z");
        writeSampleUff2Sparse(dir2026.resolve(u3 + ".uff"), u3, "2026-12-01T10:00:00Z");
        writeSampleUff2Sparse(dir2026.resolve(u4 + ".uff"), u4, "2026-12-01T11:00:00Z");

        UffSmbConnector.UffDiscoveryResult capped = UffSmbConnector.discoverLocalUffFiles(nasRoot, 3);
        assertTrue("Cap of 3 across 4 archives must report truncated=true", capped.truncated());
        assertEquals(3, capped.entries().size());
        assertEquals(3, capped.maxFilesLimit());
        assertTrue("discoveredTotal must be >= maxFilesLimit + 1 when truncated",
                capped.discoveredTotal() >= capped.maxFilesLimit() + 1);
        assertTrue("2026/12 archives must be discovered before older 2022/01 archives",
                capped.entries().get(0).relativePath().startsWith("2026/12/"));
        assertTrue(capped.entries().get(1).relativePath().startsWith("2026/12/"));
        assertTrue(capped.entries().get(2).relativePath().startsWith("2025/06/"));
        assertFalse("Oldest 2022 archive must be excluded when capped at 3",
                capped.entries().stream().anyMatch(e -> e.relativePath().startsWith("2022/")));

        UffSmbConnector.UffDiscoveryResult exactCap = UffSmbConnector.discoverLocalUffFiles(nasRoot, 4);
        assertFalse("Exact cap of 4 across 4 archives must NOT report truncated", exactCap.truncated());
        assertEquals(4, exactCap.discoveredTotal());

        // 3. Sharded persistence (index/manifest.json.gz + shards/*.ndjson.gz), telemetry, and lazy LRU reload
        Path uffStateDir = tempDir.resolve("sharded-uff-state");
        CargoUffManager manager = new CargoUffManager(
                uffStateDir,
                LoggerFactory.getLogger(CargoUffIntegrationTest.class),
                () -> null,
                2 // only newest 2 summaries stay in hot RAM; 2025-06 and 2022-01 live on cold disk shards!
        );
        try {
            Map<String, Object> syncStatus = manager.updateConfig(
                    true, "local", "", "", nasRoot.toString(), "", "", null, false, 60, true);
            assertEquals(4, syncStatus.get("indexedCount"));
            assertEquals(2, syncStatus.get("hotIndexedCount"));
            assertEquals(3, syncStatus.get("shardCount"));
            assertEquals(Boolean.FALSE, syncStatus.get("truncated"));
            assertEquals(4, syncStatus.get("discoveredTotal"));
            assertTrue("Sharded manifest must be persisted at index/manifest.json.gz",
                    Files.isRegularFile(uffStateDir.resolve("index/manifest.json.gz")));
            assertTrue(Files.isRegularFile(uffStateDir.resolve("index/shards/2026-12.ndjson.gz")));
            assertTrue(Files.isRegularFile(uffStateDir.resolve("index/shards/2025-06.ndjson.gz")));
            assertTrue(Files.isRegularFile(uffStateDir.resolve("index/shards/2022-01.ndjson.gz")));

            // Verify search() telemetry: totalMatches, resultsLimit, resultsTruncated, lastRefreshAt, etc.
            Map<String, Object> limitedSearch = manager.search(null, null, null, null, null, null, 2);
            @SuppressWarnings("unchecked")
            List<UffSearchMatch> pageMatches = (List<UffSearchMatch>) limitedSearch.get("matches");
            assertEquals(2, pageMatches.size());
            assertEquals(4, limitedSearch.get("totalMatches"));
            assertEquals(2, limitedSearch.get("resultsLimit"));
            assertEquals(Boolean.TRUE, limitedSearch.get("resultsTruncated"));
            assertEquals(4, limitedSearch.get("totalIndexed"));
            assertEquals(Boolean.FALSE, limitedSearch.get("truncated"));
            assertEquals(4, limitedSearch.get("discoveredTotal"));
            assertEquals(UffSmbConnector.resolveMaxDiscoveredFiles(), limitedSearch.get("maxIndexedFiles"));
            assertNotNull(limitedSearch.get("indexing"));
            assertFalse(((String) limitedSearch.get("lastRefreshAt")).isEmpty());
            assertEquals("", limitedSearch.get("lastError"));

            // Verify testConnection() includes truncated, discoveredTotal, maxIndexedFiles
            Map<String, Object> connRes = manager.testConnection("local", "", "", nasRoot.toString(), "", "", null);
            assertEquals(Boolean.TRUE, connRes.get("ok"));
            assertEquals(Boolean.FALSE, connRes.get("truncated"));
            assertEquals(4, connRes.get("discoveredTotal"));
            assertEquals(UffSmbConnector.resolveMaxDiscoveredFiles(), connRes.get("maxIndexedFiles"));

            // Verify lazy getCaseMetadata reload from cold disk shard after LRU clear
            manager.clearMetadataLruForTest();
            assertEquals(0, manager.metadataLruSize());
            UffCaseMetadata lazyLoaded = manager.getCaseMetadata(u2, null);
            assertEquals(u2, lazyLoaded.uffUuid());
            assertEquals("6802.93", lazyLoaded.declaration().hsCode());
            assertEquals(1, lazyLoaded.xrayFiles().size());
            assertEquals(1, lazyLoaded.annotations().size());
            assertEquals("Lazy load must populate 256-entry metadata LRU", 1, manager.metadataLruSize());

            // Reload from sharded index on fresh manager without touching NAS
            CargoUffManager reloaded = new CargoUffManager(
                    uffStateDir,
                    LoggerFactory.getLogger(CargoUffIntegrationTest.class),
                    () -> null,
                    2
            );
            reloaded.restoreOnStartup();
            assertEquals(4, reloaded.getAdminStatus().get("indexedCount"));
            assertEquals(2, reloaded.getAdminStatus().get("hotIndexedCount"));

            // Async config update returns immediately and completes on background daemon thread
            Map<String, Object> asyncStatus = reloaded.updateConfigAsync(
                    true, "local", "", "", nasRoot.toString(), "", "", null, false, 60, true);
            assertEquals(Boolean.TRUE, asyncStatus.get("enabled"));
            assertEquals(Boolean.TRUE, asyncStatus.get("indexing"));
            assertEquals(Boolean.TRUE, asyncStatus.get("refreshInProgress"));

            long deadline = System.currentTimeMillis() + 5_000L;
            while (reloaded.isIndexingInProgress() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L);
            }
            assertFalse("Background async UFF refresh should finish promptly", reloaded.isIndexingInProgress());
            assertEquals(4, reloaded.getAdminStatus().get("indexedCount"));
            reloaded.shutdown();
        } finally {
            manager.shutdown();
        }
    }

    @Test
    public void parsesSmbUncAndUriVariantsAndVerifiesLiveLabSmbIfAvailable() throws Exception {
        Path tempDir = tempFolder.getRoot().toPath();
        UffSmbConnector.ParsedSmbEndpoint unc = UffSmbConnector.parseSmbTarget(
                "\\\\192.168.0.60\\oscar-uff\\smb-date-archive", "");
        assertEquals("192.168.0.60", unc.host());
        assertEquals(445, unc.port());
        assertEquals("oscar-uff", unc.shareName());
        assertEquals("smb-date-archive", unc.subPath());

        UffSmbConnector.ParsedSmbEndpoint smbUri = UffSmbConnector.parseSmbTarget(
                "smb://192.168.0.60:445/oscar-uff", "smb-hot-drop");
        assertEquals("192.168.0.60", smbUri.host());
        assertEquals("oscar-uff", smbUri.shareName());
        assertEquals("smb-hot-drop", smbUri.subPath());

        // If running on Nimo with local lab SMB credentials present, exercise live SMBv3!
        Path passFile = Paths.get(System.getProperty("user.home"), ".config/oscar-uff-smb/smb.pass");
        if (Files.isRegularFile(passFile)) {
            String pass = Files.readString(passFile, StandardCharsets.UTF_8).trim();
            CargoUffManager mgr = new CargoUffManager(
                    tempDir.resolve("live-smb"),
                    LoggerFactory.getLogger(CargoUffIntegrationTest.class),
                    () -> null
            );
            Map<String, Object> testRes = mgr.testConnection(
                    "smb",
                    "\\\\127.0.0.1\\oscar-uff",
                    "smb-date-archive",
                    "",
                    "WORKGROUP",
                    "nii_reader",
                    pass
            );
            assertEquals(Boolean.TRUE, testRes.get("ok"));
            assertEquals(160, testRes.get("discoveredUffCount"));
        }
    }

    @Test
    public void fatalSmbTransportFailureDistinguishesSessionDropFromSingleArchiveErrors() {
        // Fatal SMB transport / session / share closures
        assertTrue(CargoUffManager.isFatalSmbTransportFailure(
                new IOException("Failed opening SMB UFF file 'a.uff': DiskShare has already been closed",
                        new SMBRuntimeException("DiskShare has already been closed"))));
        assertTrue(CargoUffManager.isFatalSmbTransportFailure(
                new IOException("SMB read failed", new TransportException(new SocketException("Connection reset")))));
        assertTrue(CargoUffManager.isFatalSmbTransportFailure(
                new IOException("Broken transport", new ClosedChannelException())));
        assertTrue(CargoUffManager.isFatalSmbTransportFailure(
                new IOException("Write error: Broken pipe")));
        assertTrue(CargoUffManager.isFatalSmbTransportFailure(
                new IOException("Session has been closed")));
        assertTrue(CargoUffManager.isFatalSmbTransportFailure(
                new IOException("Wrapped TransportException during read")));
        assertTrue(CargoUffManager.isFatalSmbTransportFailure(
                new IOException("Session deleted", new SMBApiException(
                        NtStatus.STATUS_USER_SESSION_DELETED.getValue(),
                        SMB2MessageCommandCode.SMB2_CREATE,
                        "STATUS_USER_SESSION_DELETED",
                        null))));
        assertTrue(CargoUffManager.isFatalSmbTransportFailure(
                new IOException("Network name deleted", new SMBApiException(
                        NtStatus.STATUS_NETWORK_NAME_DELETED.getValue(),
                        SMB2MessageCommandCode.SMB2_CREATE,
                        "STATUS_NETWORK_NAME_DELETED",
                        null))));

        IOException withSuppressedDrop = new IOException("Read error");
        withSuppressedDrop.addSuppressed(new SMBRuntimeException("DiskShare has already been closed"));
        assertTrue(CargoUffManager.isFatalSmbTransportFailure(withSuppressedDrop));

        // Non-fatal single-file corrupt archive or per-file SMB access/not-found errors
        assertFalse(CargoUffManager.isFatalSmbTransportFailure(null));
        assertFalse(CargoUffManager.isFatalSmbTransportFailure(
                new ZipException("invalid END header (bad central directory offset)")));
        assertFalse(CargoUffManager.isFatalSmbTransportFailure(
                new IOException("Missing required <UFF> XML manifest inside archive")));
        assertFalse(CargoUffManager.isFatalSmbTransportFailure(
                new IOException("Failed opening SMB UFF file 'missing.uff'", new SMBApiException(
                        NtStatus.STATUS_OBJECT_NAME_NOT_FOUND.getValue(),
                        SMB2MessageCommandCode.SMB2_CREATE,
                        "STATUS_OBJECT_NAME_NOT_FOUND",
                        null))));
        assertFalse(CargoUffManager.isFatalSmbTransportFailure(
                new IOException("Failed opening SMB UFF file 'locked.uff'", new SMBApiException(
                        NtStatus.STATUS_ACCESS_DENIED.getValue(),
                        SMB2MessageCommandCode.SMB2_CREATE,
                        "STATUS_ACCESS_DENIED",
                        null))));
    }

    @Test
    public void smbRefreshFailsClosedOnTransportDropSkipsMalformedFileAndExposesLiveDiscoveredTotal() throws Exception {
        Path tempDir = tempFolder.getRoot().toPath();
        Path stagingFiles = Files.createDirectories(tempDir.resolve("smb-backing/2026/11/20/SCAN-A"));

        String uuid1 = "aaaaaaaa-1111-4111-8111-111111111111";
        String uuid2 = "bbbbbbbb-2222-4222-8222-222222222222";
        String uuidBad = "cccccccc-3333-4333-8333-333333333333";
        String uuid4 = "dddddddd-4444-4444-8444-444444444444";

        Path goodFile1 = stagingFiles.resolve(uuid1 + ".uff");
        Path goodFile2 = stagingFiles.resolve(uuid2 + ".uff");
        Path corruptFile = stagingFiles.resolve(uuidBad + ".uff");
        Path goodFile4 = stagingFiles.resolve(uuid4 + ".uff");
        writeSampleUff2Sparse(goodFile1, uuid1, "2026-11-20T10:00:00Z");
        writeSampleUff2Sparse(goodFile2, uuid2, "2026-11-20T11:00:00Z");
        Files.writeString(corruptFile, "NOT A VALID ZIP ARCHIVE PAYLOAD", StandardCharsets.UTF_8);
        writeSampleUff2Sparse(goodFile4, uuid4, "2026-11-20T12:00:00Z");

        String dirKey = "2026/11/20/SCAN-A";
        RemoteUffFileEntry e1 = new RemoteUffFileEntry(
                goodFile1.getFileName().toString(), dirKey + "/" + goodFile1.getFileName(),
                Files.size(goodFile1), 1_700_000_000_000L);
        RemoteUffFileEntry eBad = new RemoteUffFileEntry(
                corruptFile.getFileName().toString(), dirKey + "/" + corruptFile.getFileName(),
                Files.size(corruptFile), 1_700_000_001_000L);
        RemoteUffFileEntry e2 = new RemoteUffFileEntry(
                goodFile2.getFileName().toString(), dirKey + "/" + goodFile2.getFileName(),
                Files.size(goodFile2), 1_700_000_002_000L);
        RemoteUffFileEntry e4 = new RemoteUffFileEntry(
                goodFile4.getFileName().toString(), dirKey + "/" + goodFile4.getFileName(),
                Files.size(goodFile4), 1_700_000_003_000L);

        Map<String, CachedDirState> observedDirs = Map.of(
                dirKey, new CachedDirState(1_700_000_000_000L, 1_700_000_000_000L, false, 3, System.currentTimeMillis())
        );

        // 1. Single malformed .uff file is skipped safely AND discoveredTotal is exposed BEFORE loop ends
        AtomicInteger discoveredTotalSeenMidLoop = new AtomicInteger(-1);
        CargoUffManager[] healthyMgrHolder = new CargoUffManager[1];
        CargoUffManager.SmbOperations singleCorruptOps = new CargoUffManager.SmbOperations() {
            @Override
            public SmbSessionHandle connect(ParsedSmbEndpoint endpoint, String domain, String username, String password) {
                return new SmbSessionHandle(null, null, null, null, endpoint);
            }

            @Override
            public UffDiscoveryResult discover(
                    SmbSessionHandle handle,
                    int maxFiles,
                    Map<String, CachedDirState> prevDirs,
                    boolean force,
                    long nowMs) {
                return new UffDiscoveryResult(
                        List.of(e1, eBad, e2), false, maxFiles, 3, observedDirs, Set.of(), Set.of("", dirKey));
            }

            @Override
            public UffSeekableSource openFile(SmbSessionHandle handle, RemoteUffFileEntry entry) throws IOException {
                if (discoveredTotalSeenMidLoop.get() < 0) {
                    Object liveDiscovered = healthyMgrHolder[0].getPublicActiveInfo().get("discoveredTotal");
                    discoveredTotalSeenMidLoop.set(liveDiscovered instanceof Number n ? n.intValue() : -1);
                }
                return UffSeekableSource.fromLocalPath(stagingFiles.resolve(entry.fileName()));
            }
        };

        CargoUffManager healthyMgr = new CargoUffManager(
                tempDir.resolve("uff-smb-corrupt-skip"),
                LoggerFactory.getLogger(CargoUffIntegrationTest.class),
                () -> null,
                UffShardIndexStore.DEFAULT_HOT_SUMMARY_LIMIT,
                singleCorruptOps
        );
        healthyMgrHolder[0] = healthyMgr;
        try {
            Map<String, Object> status = healthyMgr.updateConfig(
                    true, "smb", "smb://nas.example.test/oscar-uff", "", "", "", "reader", "pass", false, 60, true);
            assertEquals("discoveredTotal must be updated immediately after discovery before per-file parsing completes",
                    3, discoveredTotalSeenMidLoop.get());
            assertEquals("Single malformed .uff must be skipped while healthy siblings index cleanly",
                    2, status.get("indexedCount"));
            assertEquals("", status.get("lastError"));
            assertTrue("Healthy refresh must commit observedDirStates",
                    healthyMgr.shardStore().dirStates().containsKey(dirKey));
        } finally {
            healthyMgr.shutdown();
        }

        // 2. Mid-loop SMB transport/session drop aborts immediately without poisoning observedDirStates
        AtomicInteger openAttempts = new AtomicInteger(0);
        CargoUffManager.SmbOperations droppingOps = new CargoUffManager.SmbOperations() {
            @Override
            public SmbSessionHandle connect(ParsedSmbEndpoint endpoint, String domain, String username, String password) {
                return new SmbSessionHandle(null, null, null, null, endpoint);
            }

            @Override
            public UffDiscoveryResult discover(
                    SmbSessionHandle handle,
                    int maxFiles,
                    Map<String, CachedDirState> prevDirs,
                    boolean force,
                    long nowMs) {
                return new UffDiscoveryResult(
                        List.of(e1, e2, eBad, e4), false, maxFiles, 4, observedDirs, Set.of(), Set.of("", dirKey));
            }

            @Override
            public UffSeekableSource openFile(SmbSessionHandle handle, RemoteUffFileEntry entry) throws IOException {
                int attempt = openAttempts.incrementAndGet();
                if (attempt == 1) {
                    return UffSeekableSource.fromLocalPath(goodFile1);
                }
                throw new IOException(
                        "Failed opening SMB UFF file '" + entry.relativePath() + "': DiskShare has already been closed",
                        new SMBRuntimeException("DiskShare has already been closed"));
            }
        };

        CargoUffManager droppingMgr = new CargoUffManager(
                tempDir.resolve("uff-smb-transport-drop"),
                LoggerFactory.getLogger(CargoUffIntegrationTest.class),
                () -> null,
                UffShardIndexStore.DEFAULT_HOT_SUMMARY_LIMIT,
                droppingOps
        );
        try {
            IOException thrown = assertThrows(IOException.class, () -> droppingMgr.updateConfig(
                    true, "smb", "smb://nas.example.test/oscar-uff", "", "", "", "reader", "pass", false, 60, true));
            assertTrue(thrown.getMessage().contains("DiskShare has already been closed"));
            assertEquals("Refresh loop must abort immediately on fatal SMB transport failure instead of looping",
                    2, openAttempts.get());
            assertTrue("observedDirStates must NOT be poisoned after an aborted SMB refresh",
                    droppingMgr.shardStore().dirStates().isEmpty());
            assertEquals("Partial aborted refresh must not commit truncated index state",
                    0, droppingMgr.shardStore().totalIndexed());
            String lastError = (String) droppingMgr.getAdminStatus().get("lastError");
            assertNotNull(lastError);
            assertTrue("lastError must surface the SMB transport failure",
                    lastError.contains("DiskShare has already been closed"));
            assertEquals("Live discoveredTotal must already be exposed even if indexing later aborts",
                    4, droppingMgr.getPublicActiveInfo().get("discoveredTotal"));
        } finally {
            droppingMgr.shutdown();
        }
    }

    private static void writeSampleUff2Sparse(Path dest, String uffUuid) throws IOException {
        writeSampleUff2Sparse(dest, uffUuid, "2026-11-20T13:47:46Z");
    }

    private static void writeSampleUff2Sparse(Path dest, String uffUuid, String scanTimestamp) throws IOException {
        String scanEv = "763a3f4d-8da3-4f21-9f7b-a8db6594e75b";
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <UFF>
                  <Target>
                    <EventId>3e3bf3d7-9f51-418f-a249-4243ee446d10</EventId>
                    <InspectionSystem>
                      <Identifier>EAGLE-P60-LANE01</Identifier>
                      <Manufacturer>Rapiscan</Manufacturer>
                      <ModelName>Eagle P60</ModelName>
                    </InspectionSystem>
                    <TimeStamp>%s</TimeStamp>
                    <Vehicle>
                      <Container><Position>0</Position><ContainerNum/></Container>
                      <FrontPlateNum/>
                    </Vehicle>
                  </Target>
                  <Scan>
                    <EventId>%s</EventId>
                    <TimeStamp>%s</TimeStamp>
                    <XRayFile>
                      <URI>xray1.tif</URI>
                      <Type>X-ray</Type>
                      <Modality>Transmission</Modality>
                      <HorizontalPixelSize>4.0</HorizontalPixelSize>
                      <VerticalPixelSize>4.0</VerticalPixelSize>
                      <HEMDInfo><HEMDFileURI>hemd1.png</HEMDFileURI></HEMDInfo>
                    </XRayFile>
                  </Scan>
                </UFF>
                """.formatted(scanTimestamp, scanEv, scanTimestamp);

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            putEntry(zos, "version", "2.0".getBytes(StandardCharsets.UTF_8));
            putEntry(zos, uffUuid + ".xml", xml.getBytes(StandardCharsets.UTF_8));
            putEntry(zos, "preview.jpg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9});
            putEntry(zos, "event-" + scanEv + "/xray1.tif", new byte[]{0x49, 0x49, 0x2A, 0x00});
            putEntry(zos, "event-" + scanEv + "/hemd1.png", new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});
        }
        Files.write(dest, bos.toByteArray());
    }

    private static void writeSampleUff3Full(Path dest, String uffUuid, String ocrContainer) throws IOException {
        writeSampleUff3Full(dest, uffUuid, ocrContainer, "2026-11-20T14:12:00Z");
    }

    private static void writeSampleUff3Full(Path dest, String uffUuid, String ocrContainer, String scanTimestamp) throws IOException {
        String targetEv = "ebd115b0-dcce-4a71-b23e-8f0f51cbb854";
        String scanEv = "8d31a0b4-423a-45e0-bb29-b7456215cea3";
        String targetDir = "event" + targetEv.replace("-", "");
        String scanDir = "event" + scanEv.replace("-", "");
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <UFF xmlns="http://tempuri.org/UFF3.0.xsd">
                  <Id>%s</Id>
                  <Target>
                    <EventId>%s</EventId>
                    <InspectionSystem>
                      <Identifier>VACIS-M6500-03</Identifier>
                      <Manufacturer>Leidos</Manufacturer>
                      <ModelName>VACIS M6500</ModelName>
                    </InspectionSystem>
                    <TimeStamp>%s</TimeStamp>
                    <Vehicle>
                      <Container>
                        <Position>0</Position>
                        <ContainerNum/>
                        <Weight>15768</Weight>
                        <Length>40</Length>
                        <Declaration>
                          <CustomsId>US-CBP-TEST</CustomsId>
                          <GoodsDescription>
                            <HSCode>6802.93</HSCode>
                            <Description>Polished Granite Architectural Slabs</Description>
                          </GoodsDescription>
                        </Declaration>
                      </Container>
                    </Vehicle>
                    <Document>
                      <FileId>5f32e97b-e482-4edd-b023-ede6a3f33358</FileId>
                      <URI>Manifest-1-5f32e97b.pdf</URI>
                      <Type>Manifest</Type>
                    </Document>
                  </Target>
                  <Scan>
                    <EventId>%s</EventId>
                    <TimeStamp>%s</TimeStamp>
                    <OcrResult>
                      <OcrType>CCR</OcrType>
                      <Value>%s</Value>
                      <Confidence>0.91</Confidence>
                    </OcrResult>
                    <OutputFile>
                      <FileId>dafb4ff3-2800-4e1a-852e-1684424b1471</FileId>
                      <URI>RadiationDetection-1-dafb4ff3.n42</URI>
                      <Type>RadiationDetection</Type>
                    </OutputFile>
                    <XRayFile>
                      <FileId>32f80438-6270-41fd-98bf-8e919e522ca9</FileId>
                      <URI>Xray-TX-LeftRight-1.tif</URI>
                      <Type>X-ray</Type>
                      <Modality>TX</Modality>
                      <Energy>6</Energy>
                      <Energy>4</Energy>
                      <HorizontalPixelSize>4.0</HorizontalPixelSize>
                      <VerticalPixelSize>4.0</VerticalPixelSize>
                      <HEMDInfo>
                        <HEMDFileURI>HEMD-TX-LeftRight-1.png</HEMDFileURI>
                        <HEMDMap>
                          <ZMap><Name>Organic</Name><PaletteStart>1</PaletteStart><PaletteEnd>11</PaletteEnd><EffectiveZStart>6</EffectiveZStart><EffectiveZEnd>10</EffectiveZEnd></ZMap>
                          <ZMap><Name>Intermediate</Name><PaletteStart>12</PaletteStart><PaletteEnd>20</PaletteEnd><EffectiveZStart>11</EffectiveZStart><EffectiveZEnd>18</EffectiveZEnd></ZMap>
                          <ZMap><Name>Inorganic</Name><PaletteStart>21</PaletteStart><PaletteEnd>30</PaletteEnd><EffectiveZStart>21</EffectiveZStart><EffectiveZEnd>82</EffectiveZEnd></ZMap>
                        </HEMDMap>
                      </HEMDInfo>
                    </XRayFile>
                  </Scan>
                  <Analysis>
                    <Assessment>Automated</Assessment>
                    <Result>Anomaly</Result>
                    <Annotation>
                      <AnnotationId>ann-1</AnnotationId>
                      <Description>High-Density Attenuation Block</Description>
                      <Confidence>96</Confidence>
                      <Shape>Rectangle</Shape>
                      <BoundingBox><Top>0.35</Top><Left>0.50</Left><Bottom>0.65</Bottom><Right>0.62</Right></BoundingBox>
                    </Annotation>
                  </Analysis>
                </UFF>
                """.formatted(uffUuid, targetEv, scanTimestamp, scanEv, scanTimestamp, ocrContainer);

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            putEntry(zos, "version", "3.0".getBytes(StandardCharsets.UTF_8));
            putEntry(zos, uffUuid + ".xml", xml.getBytes(StandardCharsets.UTF_8));
            putEntry(zos, "preview.jpg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9});
            putEntry(zos, targetDir + "/Manifest-1-5f32e97b.pdf", "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.UTF_8));
            putEntry(zos, scanDir + "/RadiationDetection-1-dafb4ff3.n42", "<RadInstrumentData/>".getBytes(StandardCharsets.UTF_8));
            putEntry(zos, scanDir + "/Xray-TX-LeftRight-1.tif", new byte[]{0x49, 0x49, 0x2A, 0x00});
            putEntry(zos, scanDir + "/HEMD-TX-LeftRight-1.png", new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});
        }
        Files.write(dest, bos.toByteArray());
    }

    @Test
    public void adaptiveFreshnessTtlPacesLargeSharesAndExposesInitialIndexingFlag() throws Exception {
        Path tempDir = tempFolder.getRoot().toPath();
        Path uffStateDir = tempDir.resolve("extensions/uff-adaptive");
        Path nasRoot = tempDir.resolve("nas-adaptive/2026/11/20/SCANNER-01");
        Files.createDirectories(nasRoot);
        String uuid = "11111111-2222-3333-4444-555555555555";
        writeSampleUff2Sparse(nasRoot.resolve(uuid + ".uff"), uuid);

        CargoUffManager manager = new CargoUffManager(
                uffStateDir,
                LoggerFactory.getLogger(CargoUffIntegrationTest.class),
                () -> null
        );
        manager.updateConfig(
                true, "local", "", "", tempDir.resolve("nas-adaptive").toString(),
                "", "", null, false, 60, true
        );
        try {
            // Fast / small shares keep the 15s floor
            manager.setLastRefreshTimingForTest(System.currentTimeMillis(), 0L);
            assertEquals(15_000L, manager.effectiveFreshnessTtlMs());
            manager.setLastRefreshTimingForTest(System.currentTimeMillis(), 2_000L);
            assertEquals(15_000L, manager.effectiveFreshnessTtlMs());

            // Slow 55k-file SMB shares scale 4x (14s -> 56s, 25s -> 100s) and cap at 120s
            manager.setLastRefreshTimingForTest(System.currentTimeMillis(), 14_000L);
            assertEquals(56_000L, manager.effectiveFreshnessTtlMs());
            manager.setLastRefreshTimingForTest(System.currentTimeMillis(), 25_000L);
            assertEquals(100_000L, manager.effectiveFreshnessTtlMs());
            manager.setLastRefreshTimingForTest(System.currentTimeMillis(), 40_000L);
            assertEquals(120_000L, manager.effectiveFreshnessTtlMs());

            // 30s after a 20s refresh (effective TTL = 80s), non-forced async refresh is suppressed
            long thirtySecAgo = System.currentTimeMillis() - 30_000L;
            manager.setLastRefreshTimingForTest(thirtySecAgo, 20_000L);
            assertFalse("Refresh within 80s adaptive TTL must be skipped", manager.triggerAsyncRefresh(false));

            // Status & search payloads preserve indexing/refreshInProgress and expose initialIndexing=false once indexed
            Map<String, Object> pub = manager.getPublicActiveInfo();
            assertEquals(Boolean.FALSE, pub.get("initialIndexing"));
            assertTrue(pub.containsKey("indexing"));
            assertTrue(pub.containsKey("refreshInProgress"));

            Map<String, Object> admin = manager.getAdminStatus(true);
            assertEquals(Boolean.TRUE, admin.get("indexing"));
            assertEquals(Boolean.TRUE, admin.get("refreshInProgress"));
            assertEquals("Indexed share undergoing incremental refresh is NOT initialIndexing",
                    Boolean.FALSE, admin.get("initialIndexing"));

            Map<String, Object> searchResp = manager.search(uuid, null, null, null, null, null, null);
            assertEquals(Boolean.FALSE, searchResp.get("initialIndexing"));
            assertTrue(searchResp.containsKey("indexing"));
        } finally {
            manager.shutdown();
        }
    }

    private static void putEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        ZipEntry ze = new ZipEntry(name);
        zos.putNextEntry(ze);
        zos.write(data);
        zos.closeEntry();
    }
}
