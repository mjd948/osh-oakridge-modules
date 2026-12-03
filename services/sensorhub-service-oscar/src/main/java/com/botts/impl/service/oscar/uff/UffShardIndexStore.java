/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.uff;

import com.botts.impl.service.oscar.uff.UffSmbConnector.CachedDirState;
import com.botts.impl.service.oscar.uff.WcoUffModels.UffSearchMatch;
import com.botts.impl.service.oscar.uff.WcoUffModels.UffSummaryRecord;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.sensorhub.impl.utils.rad.eml.EmlArchiveExtractor;
import org.slf4j.Logger;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Monthly partitioned, gzipped NDJSON shard index for Cargo UFF archives beyond 50,000+ scans.
 *
 * <ul>
 *   <li><b>Bounded Steady-State RAM:</b> Retains at most {@code hotSummaryLimit} (default
 *       {@code 50,000}) compact {@link UffSummaryRecord} entries in heap (~15 MiB) while older
 *       monthly shards live on disk ({@code index/shards/<YYYY-MM>.ndjson.gz} and
 *       {@code index/shards/undated.ndjson.gz}) represented in heap solely by a lightweight
 *       {@link ShardHeader} + {@code 32 KiB} {@link UffBloomFilter}.</li>
 *   <li><b>Zero-False-Negative Pruning:</b> Cold disk shards are pruned by UTC scan time window,
 *       scanner ID set, and UUID/trigram Bloom filter (exact, {@code contains} len &gt;= 3, and
 *       1-edit fuzzy OCR len &gt;= 6 via {@code first3 || last3}).</li>
 *   <li><b>Zero-Overhead When Disabled:</b> Creates zero directories, files, or threads until
 *       explicitly persisted while UFF integration is enabled, and cleans up completely in
 *       {@link #deleteAllOnDisk()}.</li>
 *   <li><b>Atomic Durability:</b> Every shard and {@code manifest.json.gz} write uses a
 *       same-directory temporary file with {@code 0600} permissions and {@code ATOMIC_MOVE}.</li>
 * </ul>
 */
public final class UffShardIndexStore {

    public static final int DEFAULT_HOT_SUMMARY_LIMIT = 50_000;
    public static final int MANIFEST_SCHEMA_VERSION = 1;
    public static final String INDEX_DIR_NAME = "index";
    public static final String MANIFEST_FILE_NAME = "manifest.json.gz";
    public static final String SHARDS_DIR_NAME = "shards";
    public static final String SHARD_EXT = ".ndjson.gz";

    private static final Pattern VALID_SHARD_KEY = Pattern.compile("^(?:[0-9]{4}-[0-9]{2}|undated)$");
    private static final Gson NDJSON_GSON = new GsonBuilder().disableHtmlEscaping().create();

    static final Comparator<UffSummaryRecord> NEWEST_SUMMARY_FIRST = Comparator
            .comparingLong(UffSummaryRecord::scanEpochMillis).reversed()
            .thenComparing(Comparator.comparingLong(UffSummaryRecord::archiveMtimeMillis).reversed())
            .thenComparing(UffSummaryRecord::uffUuid);

    static final Comparator<String> SHARD_KEY_NEWEST_FIRST = (a, b) -> {
        boolean aUndated = UffSummaryRecord.UNDATED_SHARD_KEY.equals(a);
        boolean bUndated = UffSummaryRecord.UNDATED_SHARD_KEY.equals(b);
        if (aUndated && bUndated) {
            return 0;
        }
        if (aUndated) {
            return 1;
        }
        if (bUndated) {
            return -1;
        }
        return b.compareTo(a);
    };

    public static final class ShardHeader {
        private final String shardKey;
        private final int count;
        private final long uff2Count;
        private final long uff3Count;
        private final long minScanEpochMs;
        private final long maxScanEpochMs;
        private final Set<String> scanners;
        private final Set<String> parentDirs;
        private final UffBloomFilter bloom;
        private final boolean fullyInHotRam;

        public ShardHeader(
                String shardKey,
                int count,
                long uff2Count,
                long uff3Count,
                long minScanEpochMs,
                long maxScanEpochMs,
                Set<String> scanners,
                Set<String> parentDirs,
                UffBloomFilter bloom,
                boolean fullyInHotRam
        ) {
            this.shardKey = shardKey;
            this.count = count;
            this.uff2Count = uff2Count;
            this.uff3Count = uff3Count;
            this.minScanEpochMs = minScanEpochMs;
            this.maxScanEpochMs = maxScanEpochMs;
            this.scanners = scanners != null ? Collections.unmodifiableSet(new TreeSet<>(scanners)) : Set.of();
            this.parentDirs = parentDirs != null ? Collections.unmodifiableSet(new TreeSet<>(parentDirs)) : Set.of();
            this.bloom = bloom != null ? bloom : UffBloomFilter.matchAll();
            this.fullyInHotRam = fullyInHotRam;
        }

        public String shardKey() { return shardKey; }
        public int count() { return count; }
        public long uff2Count() { return uff2Count; }
        public long uff3Count() { return uff3Count; }
        public long minScanEpochMs() { return minScanEpochMs; }
        public long maxScanEpochMs() { return maxScanEpochMs; }
        public Set<String> scanners() { return scanners; }
        public Set<String> parentDirs() { return parentDirs; }
        public UffBloomFilter bloom() { return bloom; }
        public boolean fullyInHotRam() { return fullyInHotRam; }

        public ShardHeader withFullyInHotRam(boolean fullyHot) {
            if (this.fullyInHotRam == fullyHot) {
                return this;
            }
            return new ShardHeader(
                    shardKey, count, uff2Count, uff3Count, minScanEpochMs, maxScanEpochMs,
                    scanners, parentDirs, bloom, fullyHot
            );
        }

        public boolean hasScannerIgnoreCase(String scannerFilter) {
            for (String s : scanners) {
                if (scannerFilter.equalsIgnoreCase(s)) {
                    return true;
                }
            }
            return false;
        }
    }

    public record SearchOutcome(
            List<UffSearchMatch> matches,
            int totalMatches,
            int diskShardsScanned,
            int diskShardsPrunedByTime,
            int diskShardsPrunedByScanner,
            int diskShardsPrunedByBloom
    ) {}

    private static final class PersistedShardHeader {
        String shardKey;
        int count;
        long uff2Count;
        long uff3Count;
        long minScanEpochMs;
        long maxScanEpochMs;
        List<String> scanners;
        List<String> parentDirs;
        String bloomBase64;
    }

    private static final class PersistedManifest {
        int schemaVersion = MANIFEST_SCHEMA_VERSION;
        String updatedAt = "";
        List<PersistedShardHeader> shards = new ArrayList<>();
        Map<String, CachedDirState> dirStates = new LinkedHashMap<>();
    }

    private static final class IndexSnapshot {
        static final IndexSnapshot EMPTY = new IndexSnapshot(
                Map.of(), Map.of(), List.of(), List.of(), Map.of(), 0, 0L, 0L, List.of(), false);

        final Map<String, UffSummaryRecord> hotByUuid;
        final Map<String, UffSummaryRecord> hotByRelPath;
        final List<UffSummaryRecord> hotRecords;
        final List<ShardHeader> shardHeaders;
        final Map<String, CachedDirState> dirStates;
        final int totalIndexed;
        final long uff2Count;
        final long uff3Count;
        final List<String> allScanners;
        final boolean hasColdShards;

        IndexSnapshot(
                Map<String, UffSummaryRecord> hotByUuid,
                Map<String, UffSummaryRecord> hotByRelPath,
                List<UffSummaryRecord> hotRecords,
                List<ShardHeader> shardHeaders,
                Map<String, CachedDirState> dirStates,
                int totalIndexed,
                long uff2Count,
                long uff3Count,
                List<String> allScanners,
                boolean hasColdShards
        ) {
            this.hotByUuid = hotByUuid;
            this.hotByRelPath = hotByRelPath;
            this.hotRecords = hotRecords;
            this.shardHeaders = shardHeaders;
            this.dirStates = dirStates;
            this.totalIndexed = totalIndexed;
            this.uff2Count = uff2Count;
            this.uff3Count = uff3Count;
            this.allScanners = allScanners;
            this.hasColdShards = hasColdShards;
        }
    }

    private final Path indexDir;
    private final Path manifestFile;
    private final Path shardsDir;
    private final int hotSummaryLimit;
    private final Logger logger;

    private volatile IndexSnapshot snapshot = IndexSnapshot.EMPTY;

    public UffShardIndexStore(Path uffDir, Logger logger) {
        this(uffDir, DEFAULT_HOT_SUMMARY_LIMIT, logger);
    }

    public UffShardIndexStore(Path uffDir, int hotSummaryLimit, Logger logger) {
        if (hotSummaryLimit < 1) {
            throw new IllegalArgumentException("hotSummaryLimit must be positive");
        }
        Objects.requireNonNull(uffDir, "uffDir");
        this.indexDir = uffDir.toAbsolutePath().normalize().resolve(INDEX_DIR_NAME);
        this.manifestFile = indexDir.resolve(MANIFEST_FILE_NAME);
        this.shardsDir = indexDir.resolve(SHARDS_DIR_NAME);
        this.hotSummaryLimit = hotSummaryLimit;
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public Path indexDir() { return indexDir; }
    public Path manifestFile() { return manifestFile; }
    public Path shardsDir() { return shardsDir; }
    public int hotSummaryLimit() { return hotSummaryLimit; }

    public boolean hasManifestOnDisk() {
        return Files.isRegularFile(manifestFile, LinkOption.NOFOLLOW_LINKS);
    }

    public int totalIndexed() { return snapshot.totalIndexed; }
    public int hotIndexedCount() { return snapshot.hotRecords.size(); }
    public int shardCount() { return snapshot.shardHeaders.size(); }
    public long uff2Count() { return snapshot.uff2Count; }
    public long uff3Count() { return snapshot.uff3Count; }
    public List<String> allScanners() { return snapshot.allScanners; }
    public boolean hasColdShards() { return snapshot.hasColdShards; }
    public Map<String, CachedDirState> dirStates() { return snapshot.dirStates; }
    public List<ShardHeader> shardHeaders() { return snapshot.shardHeaders; }

    public Map<String, UffSummaryRecord> snapshotHotByRelativePath() {
        return snapshot.hotByRelPath;
    }

    /**
     * Loads records from cold disk shards that are NOT fully covered by {@code skippedDirs},
     * keyed by {@code relativePath}. Used only during refresh to avoid re-parsing unchanged
     * {@code .uff} archives over SMB when cold directories are walked.
     */
    public Map<String, UffSummaryRecord> loadWalkableColdRecordsByRelativePath(Set<String> skippedDirs) {
        IndexSnapshot snap = this.snapshot;
        if (!snap.hasColdShards) {
            return Map.of();
        }
        Set<String> skipped = skippedDirs != null ? skippedDirs : Set.of();
        Map<String, UffSummaryRecord> byRelPath = new HashMap<>();
        for (ShardHeader header : snap.shardHeaders) {
            if (header.fullyInHotRam()) {
                continue;
            }
            if (!skipped.isEmpty() && !header.parentDirs().isEmpty() && skipped.containsAll(header.parentDirs())) {
                continue;
            }
            try {
                for (UffSummaryRecord rec : readShardRecords(header.shardKey())) {
                    if (rec.relativePath() != null && !rec.relativePath().isEmpty()) {
                        byRelPath.put(rec.relativePath(), rec);
                    }
                }
            } catch (IOException e) {
                logger.warn("Unable to read cold UFF shard '{}' during refresh reuse: {}", header.shardKey(), e.getMessage());
            }
        }
        return byRelPath;
    }

    public void clearMemory() {
        this.snapshot = IndexSnapshot.EMPTY;
    }

    public void deleteAllOnDisk() throws IOException {
        clearMemory();
        if (Files.isDirectory(shardsDir, LinkOption.NOFOLLOW_LINKS)) {
            try (var stream = Files.list(shardsDir)) {
                for (Path child : (Iterable<Path>) stream::iterator) {
                    if (!Files.isSymbolicLink(child) && Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) {
                        Files.deleteIfExists(child);
                    }
                }
            }
            Files.deleteIfExists(shardsDir);
        }
        Files.deleteIfExists(manifestFile);
        if (Files.isDirectory(indexDir, LinkOption.NOFOLLOW_LINKS)) {
            try (var stream = Files.list(indexDir)) {
                for (Path child : (Iterable<Path>) stream::iterator) {
                    if (!Files.isSymbolicLink(child) && Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) {
                        Files.deleteIfExists(child);
                    }
                }
            }
            Files.deleteIfExists(indexDir);
        }
    }

    public boolean loadFromDisk() {
        if (!hasManifestOnDisk()) {
            return false;
        }
        try {
            PersistedManifest manifest;
            try (var in = new GZIPInputStream(new BufferedInputStream(
                    Files.newInputStream(manifestFile, LinkOption.NOFOLLOW_LINKS)));
                 var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                manifest = NDJSON_GSON.fromJson(reader, PersistedManifest.class);
            }
            if (manifest == null || manifest.shards == null) {
                return false;
            }

            List<ShardHeader> loadedHeaders = new ArrayList<>(manifest.shards.size());
            for (PersistedShardHeader ps : manifest.shards) {
                if (ps == null || !isValidShardKey(ps.shardKey) || ps.count <= 0) {
                    continue;
                }
                Path shardPath = shardPathForKey(ps.shardKey);
                if (!Files.isRegularFile(shardPath, LinkOption.NOFOLLOW_LINKS)) {
                    logger.warn("Skipping missing Cargo UFF shard file referenced in manifest: {}", shardPath);
                    continue;
                }
                loadedHeaders.add(new ShardHeader(
                        WcoUffModels.internBounded(ps.shardKey),
                        ps.count,
                        ps.uff2Count,
                        ps.uff3Count,
                        ps.minScanEpochMs,
                        ps.maxScanEpochMs,
                        ps.scanners != null ? new TreeSet<>(ps.scanners) : Set.of(),
                        ps.parentDirs != null ? new TreeSet<>(ps.parentDirs) : Set.of(),
                        UffBloomFilter.fromBase64(ps.bloomBase64),
                        false
                ));
            }
            loadedHeaders.sort((a, b) -> SHARD_KEY_NEWEST_FIRST.compare(a.shardKey(), b.shardKey()));

            List<UffSummaryRecord> hotList = new ArrayList<>(Math.min(hotSummaryLimit, 4096));
            Map<String, UffSummaryRecord> hotByUuid = new LinkedHashMap<>();
            Map<String, UffSummaryRecord> hotByRelPath = new HashMap<>();
            List<ShardHeader> finalHeaders = new ArrayList<>(loadedHeaders.size());

            for (ShardHeader header : loadedHeaders) {
                if (hotList.size() >= hotSummaryLimit) {
                    finalHeaders.add(header.withFullyInHotRam(false));
                    continue;
                }
                List<UffSummaryRecord> shardRecords = readShardRecords(header.shardKey());
                int addedFromShard = 0;
                for (UffSummaryRecord rec : shardRecords) {
                    if (hotList.size() >= hotSummaryLimit) {
                        break;
                    }
                    if (!hotByUuid.containsKey(rec.uffUuid())) {
                        hotList.add(rec);
                        hotByUuid.put(rec.uffUuid(), rec);
                        if (!rec.relativePath().isEmpty()) {
                            hotByRelPath.put(rec.relativePath(), rec);
                        }
                        addedFromShard++;
                    }
                }
                boolean fullyHot = addedFromShard >= shardRecords.size();
                finalHeaders.add(header.withFullyInHotRam(fullyHot));
            }

            hotList.sort(NEWEST_SUMMARY_FIRST);
            Map<String, CachedDirState> loadedDirs = manifest.dirStates != null
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(manifest.dirStates))
                    : Map.of();
            this.snapshot = buildSnapshot(hotList, hotByUuid, hotByRelPath, finalHeaders, loadedDirs);
            return true;
        } catch (Exception e) {
            logger.warn("Ignoring unreadable Cargo UFF sharded index manifest at {}: {}", manifestFile, e.getMessage());
            return false;
        }
    }

    /**
     * Replaces the entire sharded index from {@code allRecords} and persists all shards + manifest
     * atomically. Used for legacy migration, full rebuilds, and unit testing.
     */
    public void replaceAllAndPersist(
            Collection<UffSummaryRecord> allRecords,
            Map<String, CachedDirState> dirStates
    ) throws IOException {
        Map<String, UffSummaryRecord> dedupByUuid = new LinkedHashMap<>();
        if (allRecords != null) {
            for (UffSummaryRecord raw : allRecords) {
                if (raw == null || raw.uffUuid() == null || raw.uffUuid().isEmpty()) {
                    continue;
                }
                UffSummaryRecord rec = raw.compacted();
                UffSummaryRecord existing = dedupByUuid.get(rec.uffUuid());
                if (existing == null || rec.archiveMtimeMillis() >= existing.archiveMtimeMillis()) {
                    dedupByUuid.put(rec.uffUuid(), rec);
                }
            }
        }

        Map<String, List<UffSummaryRecord>> byShard = new LinkedHashMap<>();
        for (UffSummaryRecord rec : dedupByUuid.values()) {
            byShard.computeIfAbsent(rec.shardKey(), k -> new ArrayList<>()).add(rec);
        }

        List<String> sortedKeys = new ArrayList<>(byShard.keySet());
        sortedKeys.sort(SHARD_KEY_NEWEST_FIRST);

        ensureIndexDirs();
        List<ShardHeader> rawHeaders = new ArrayList<>(sortedKeys.size());
        for (String shardKey : sortedKeys) {
            List<UffSummaryRecord> records = byShard.get(shardKey);
            records.sort(NEWEST_SUMMARY_FIRST);
            writeShardAtomically(shardKey, records);
            rawHeaders.add(buildShardHeader(shardKey, records, false));
        }

        Map<String, CachedDirState> cleanDirs = dirStates != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(dirStates))
                : Map.of();

        List<UffSummaryRecord> hotList = new ArrayList<>(Math.min(hotSummaryLimit, dedupByUuid.size()));
        Map<String, UffSummaryRecord> hotByUuid = new LinkedHashMap<>();
        Map<String, UffSummaryRecord> hotByRelPath = new HashMap<>();
        List<ShardHeader> finalHeaders = new ArrayList<>(rawHeaders.size());

        for (ShardHeader header : rawHeaders) {
            if (hotList.size() >= hotSummaryLimit) {
                finalHeaders.add(header.withFullyInHotRam(false));
                continue;
            }
            List<UffSummaryRecord> shardRecords = byShard.get(header.shardKey());
            int added = 0;
            for (UffSummaryRecord rec : shardRecords) {
                if (hotList.size() >= hotSummaryLimit) {
                    break;
                }
                if (!hotByUuid.containsKey(rec.uffUuid())) {
                    hotList.add(rec);
                    hotByUuid.put(rec.uffUuid(), rec);
                    if (!rec.relativePath().isEmpty()) {
                        hotByRelPath.put(rec.relativePath(), rec);
                    }
                    added++;
                }
            }
            finalHeaders.add(header.withFullyInHotRam(added >= shardRecords.size()));
        }

        hotList.sort(NEWEST_SUMMARY_FIRST);
        writeManifestAtomically(finalHeaders, cleanDirs);
        deleteOrphanedShardFiles(new LinkedHashSet<>(sortedKeys));
        this.snapshot = buildSnapshot(hotList, hotByUuid, hotByRelPath, finalHeaders, cleanDirs);
    }

    /**
     * Incrementally commits a refresh combining records from walked directories with untouched
     * records belonging to {@code skippedDirs}, reading and rewriting ONLY shards affected by
     * walked/modified/deleted directories.
     */
    public void commitIncrementalRefresh(
            Collection<UffSummaryRecord> walkedRecords,
            Set<String> skippedDirs,
            Map<String, CachedDirState> nextDirStates
    ) throws IOException {
        IndexSnapshot prev = this.snapshot;
        Set<String> skipped = skippedDirs != null ? skippedDirs : Set.of();
        Map<String, CachedDirState> cleanDirs = nextDirStates != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(nextDirStates))
                : Map.of();

        Map<String, List<UffSummaryRecord>> walkedByShard = new LinkedHashMap<>();
        if (walkedRecords != null) {
            for (UffSummaryRecord raw : walkedRecords) {
                if (raw == null || raw.uffUuid() == null || raw.uffUuid().isEmpty()) {
                    continue;
                }
                UffSummaryRecord rec = raw.compacted();
                walkedByShard.computeIfAbsent(rec.shardKey(), k -> new ArrayList<>()).add(rec);
            }
        }

        Map<String, ShardHeader> prevHeaderByKey = new LinkedHashMap<>();
        for (ShardHeader h : prev.shardHeaders) {
            prevHeaderByKey.put(h.shardKey(), h);
        }

        // Index previous hot records by shardKey for zero-I/O diff & hot refill
        Map<String, List<UffSummaryRecord>> prevHotByShard = new HashMap<>();
        for (UffSummaryRecord rec : prev.hotRecords) {
            prevHotByShard.computeIfAbsent(rec.shardKey(), k -> new ArrayList<>()).add(rec);
        }

        Set<String> allCandidateKeys = new LinkedHashSet<>(prevHeaderByKey.keySet());
        allCandidateKeys.addAll(walkedByShard.keySet());
        List<String> sortedKeys = new ArrayList<>(allCandidateKeys);
        sortedKeys.sort(SHARD_KEY_NEWEST_FIRST);

        ensureIndexDirs();
        List<ShardHeader> updatedHeaders = new ArrayList<>(sortedKeys.size());
        Map<String, List<UffSummaryRecord>> inMemoryShardRecords = new HashMap<>();
        boolean manifestDirty = !cleanDirs.equals(prev.dirStates) || !hasManifestOnDisk();

        for (String shardKey : sortedKeys) {
            ShardHeader prevHeader = prevHeaderByKey.get(shardKey);
            List<UffSummaryRecord> walkedInShard = walkedByShard.getOrDefault(shardKey, List.of());

            // Fast path: shard is completely inside skippedDirs with zero new walked records
            if (prevHeader != null
                    && walkedInShard.isEmpty()
                    && !prevHeader.parentDirs().isEmpty()
                    && skipped.containsAll(prevHeader.parentDirs())
                    && Files.isRegularFile(shardPathForKey(shardKey), LinkOption.NOFOLLOW_LINKS)) {
                updatedHeaders.add(prevHeader);
                continue;
            }

            // Reconcile walked records + retained skipped-dir records for this shard
            Map<String, UffSummaryRecord> mergedByUuid = new LinkedHashMap<>();
            if (prevHeader != null && !skipped.isEmpty() && intersects(prevHeader.parentDirs(), skipped)) {
                List<UffSummaryRecord> prevRecs = prevHeader.fullyInHotRam()
                        ? prevHotByShard.getOrDefault(shardKey, List.of())
                        : readShardRecordsSafe(shardKey);
                for (UffSummaryRecord rec : prevRecs) {
                    if (skipped.contains(rec.parentDir())) {
                        mergedByUuid.put(rec.uffUuid(), rec);
                    }
                }
            }
            for (UffSummaryRecord rec : walkedInShard) {
                UffSummaryRecord existing = mergedByUuid.get(rec.uffUuid());
                if (existing == null || rec.archiveMtimeMillis() >= existing.archiveMtimeMillis()) {
                    mergedByUuid.put(rec.uffUuid(), rec);
                }
            }

            if (mergedByUuid.isEmpty()) {
                if (prevHeader != null) {
                    manifestDirty = true;
                }
                continue;
            }

            List<UffSummaryRecord> finalShardList = new ArrayList<>(mergedByUuid.values());
            finalShardList.sort(NEWEST_SUMMARY_FIRST);

            boolean shardUnchanged = false;
            if (prevHeader != null
                    && prevHeader.fullyInHotRam()
                    && Files.isRegularFile(shardPathForKey(shardKey), LinkOption.NOFOLLOW_LINKS)) {
                List<UffSummaryRecord> prevHotList = prevHotByShard.getOrDefault(shardKey, List.of());
                shardUnchanged = summaryListsMatch(prevHotList, finalShardList);
            }

            if (shardUnchanged) {
                updatedHeaders.add(prevHeader);
                inMemoryShardRecords.put(shardKey, finalShardList);
            } else {
                writeShardAtomically(shardKey, finalShardList);
                updatedHeaders.add(buildShardHeader(shardKey, finalShardList, false));
                inMemoryShardRecords.put(shardKey, finalShardList);
                manifestDirty = true;
            }
        }

        // Build next bounded hot RAM slice (newest hotSummaryLimit records)
        List<UffSummaryRecord> hotList = new ArrayList<>(Math.min(hotSummaryLimit, 4096));
        Map<String, UffSummaryRecord> hotByUuid = new LinkedHashMap<>();
        Map<String, UffSummaryRecord> hotByRelPath = new HashMap<>();
        List<ShardHeader> finalHeaders = new ArrayList<>(updatedHeaders.size());
        Set<String> liveShardKeys = new LinkedHashSet<>(updatedHeaders.size());

        for (ShardHeader header : updatedHeaders) {
            liveShardKeys.add(header.shardKey());
            if (hotList.size() >= hotSummaryLimit) {
                finalHeaders.add(header.withFullyInHotRam(false));
                continue;
            }
            int remaining = hotSummaryLimit - hotList.size();
            List<UffSummaryRecord> sourceRecords = inMemoryShardRecords.get(header.shardKey());
            if (sourceRecords == null) {
                ShardHeader prevHeader = prevHeaderByKey.get(header.shardKey());
                List<UffSummaryRecord> prevHotSlice = prevHotByShard.getOrDefault(header.shardKey(), List.of());
                if (prevHeader != null && (prevHeader.fullyInHotRam() || prevHotSlice.size() >= remaining)) {
                    sourceRecords = prevHotSlice;
                } else {
                    sourceRecords = readShardRecordsSafe(header.shardKey());
                }
            }
            int added = 0;
            for (UffSummaryRecord rec : sourceRecords) {
                if (hotList.size() >= hotSummaryLimit) {
                    break;
                }
                if (!hotByUuid.containsKey(rec.uffUuid())) {
                    hotList.add(rec);
                    hotByUuid.put(rec.uffUuid(), rec);
                    if (!rec.relativePath().isEmpty()) {
                        hotByRelPath.put(rec.relativePath(), rec);
                    }
                    added++;
                }
            }
            finalHeaders.add(header.withFullyInHotRam(added >= header.count()));
        }

        hotList.sort(NEWEST_SUMMARY_FIRST);
        if (manifestDirty) {
            writeManifestAtomically(finalHeaders, cleanDirs);
            deleteOrphanedShardFiles(liveShardKeys);
        }
        this.snapshot = buildSnapshot(hotList, hotByUuid, hotByRelPath, finalHeaders, cleanDirs);
    }

    public UffSummaryRecord findSummaryByUuid(String rawUuid) {
        if (rawUuid == null || rawUuid.isBlank()) {
            return null;
        }
        String uuid = rawUuid.trim().toLowerCase(Locale.ROOT);
        IndexSnapshot snap = this.snapshot;
        UffSummaryRecord hot = snap.hotByUuid.get(uuid);
        if (hot != null) {
            return hot;
        }
        if (!snap.hasColdShards) {
            return null;
        }
        for (ShardHeader header : snap.shardHeaders) {
            if (header.fullyInHotRam() || header.count() <= 0) {
                continue;
            }
            if (!header.bloom().mightContainUuid(uuid)) {
                continue;
            }
            for (UffSummaryRecord rec : readShardRecordsSafe(header.shardKey())) {
                if (uuid.equals(rec.uffUuid())) {
                    return rec;
                }
            }
        }
        return null;
    }

    public SearchOutcome search(
            String extractedUuid,
            String normVehicle,
            String scannerFilter,
            Long refEpochMs,
            int windowMin,
            boolean fuzzy,
            int limit
    ) {
        IndexSnapshot snap = this.snapshot;
        String safeUuid = extractedUuid != null ? extractedUuid : "";
        String safeVehicle = normVehicle != null ? normVehicle : "";
        String safeScanner = scannerFilter != null ? scannerFilter : "";

        int diskScanned = 0;
        int prunedByTime = 0;
        int prunedByScanner = 0;
        int prunedByBloom = 0;

        if (!safeUuid.isEmpty()) {
            UffSummaryRecord exactHot = snap.hotByUuid.get(safeUuid);
            if (exactHot != null) {
                return new SearchOutcome(
                        List.of(exactHot.toSearchMatch(false, exactHot.uffUuid(), refEpochMs)),
                        1, 0, 0, 0, 0
                );
            }
            List<UffSearchMatch> fallbackMatches = new ArrayList<>();
            for (UffSummaryRecord c : snap.hotRecords) {
                if (c.uffUuid().contains(safeUuid)
                        || c.archiveFileName().toLowerCase(Locale.ROOT).contains(safeUuid)) {
                    fallbackMatches.add(c.toSearchMatch(false, c.uffUuid(), refEpochMs));
                }
            }
            if (snap.hasColdShards) {
                for (ShardHeader header : snap.shardHeaders) {
                    if (header.fullyInHotRam() || header.count() <= 0) {
                        continue;
                    }
                    if (!header.bloom().mightContainUuid(safeUuid)) {
                        prunedByBloom++;
                        continue;
                    }
                    diskScanned++;
                    for (UffSummaryRecord rec : readShardRecordsSafe(header.shardKey())) {
                        if (snap.hotByUuid.containsKey(rec.uffUuid())) {
                            continue;
                        }
                        if (safeUuid.equals(rec.uffUuid())) {
                            return new SearchOutcome(
                                    List.of(rec.toSearchMatch(false, rec.uffUuid(), refEpochMs)),
                                    1, diskScanned, prunedByTime, prunedByScanner, prunedByBloom
                            );
                        }
                        if (rec.uffUuid().contains(safeUuid)
                                || rec.archiveFileName().toLowerCase(Locale.ROOT).contains(safeUuid)) {
                            fallbackMatches.add(rec.toSearchMatch(false, rec.uffUuid(), refEpochMs));
                        }
                    }
                }
            }
            int total = fallbackMatches.size();
            List<UffSearchMatch> sliced = total > limit ? List.copyOf(fallbackMatches.subList(0, limit)) : List.copyOf(fallbackMatches);
            return new SearchOutcome(sliced, total, diskScanned, prunedByTime, prunedByScanner, prunedByBloom);
        }

        // Fast O(limit) path for unfiltered newest-first browse
        if (safeVehicle.isEmpty() && safeScanner.isEmpty() && refEpochMs == null) {
            List<UffSearchMatch> matches = new ArrayList<>(Math.min(limit, Math.max(16, snap.hotRecords.size())));
            for (UffSummaryRecord c : snap.hotRecords) {
                if (matches.size() >= limit) {
                    break;
                }
                matches.add(c.toSearchMatch(false, "", null));
            }
            if (matches.size() < limit && snap.hasColdShards) {
                for (ShardHeader header : snap.shardHeaders) {
                    if (matches.size() >= limit) {
                        break;
                    }
                    if (header.fullyInHotRam() || header.count() <= 0) {
                        continue;
                    }
                    diskScanned++;
                    for (UffSummaryRecord rec : readShardRecordsSafe(header.shardKey())) {
                        if (snap.hotByUuid.containsKey(rec.uffUuid())) {
                            continue;
                        }
                        matches.add(rec.toSearchMatch(false, "", null));
                        if (matches.size() >= limit) {
                            break;
                        }
                    }
                }
            }
            return new SearchOutcome(List.copyOf(matches), snap.totalIndexed, diskScanned, 0, 0, 0);
        }

        boolean hasTimeWindow = refEpochMs != null && windowMin > 0;
        long windowMs = hasTimeWindow ? windowMin * 60_000L : 0L;
        long minAllowedMs = hasTimeWindow ? refEpochMs - windowMs : Long.MIN_VALUE;
        long maxAllowedMs = hasTimeWindow ? refEpochMs + windowMs : Long.MAX_VALUE;

        List<UffSearchMatch> matches = new ArrayList<>();
        for (UffSummaryRecord c : snap.hotRecords) {
            UffSearchMatch m = evaluateRecord(c, safeVehicle, safeScanner, refEpochMs, hasTimeWindow, windowMs, fuzzy);
            if (m != null) {
                matches.add(m);
            }
        }

        if (snap.hasColdShards) {
            for (ShardHeader header : snap.shardHeaders) {
                if (header.fullyInHotRam() || header.count() <= 0) {
                    continue;
                }
                if (hasTimeWindow && (header.maxScanEpochMs() < minAllowedMs || header.minScanEpochMs() > maxAllowedMs)) {
                    prunedByTime++;
                    continue;
                }
                if (!safeScanner.isEmpty() && !header.hasScannerIgnoreCase(safeScanner)) {
                    prunedByScanner++;
                    continue;
                }
                if (!safeVehicle.isEmpty() && safeVehicle.length() >= 3) {
                    boolean mightMatch = (fuzzy && safeVehicle.length() >= 6)
                            ? header.bloom().mightContainFuzzyVehicleId(safeVehicle)
                            : header.bloom().mightContainAllTrigrams(safeVehicle);
                    if (!mightMatch) {
                        prunedByBloom++;
                        continue;
                    }
                }
                diskScanned++;
                for (UffSummaryRecord rec : readShardRecordsSafe(header.shardKey())) {
                    if (snap.hotByUuid.containsKey(rec.uffUuid())) {
                        continue;
                    }
                    UffSearchMatch m = evaluateRecord(rec, safeVehicle, safeScanner, refEpochMs, hasTimeWindow, windowMs, fuzzy);
                    if (m != null) {
                        matches.add(m);
                    }
                }
            }
        }

        if (refEpochMs != null) {
            matches.sort(Comparator
                    .comparing((UffSearchMatch m) -> m.fuzzyMatch() ? 1 : 0)
                    .thenComparingLong(m -> m.timeDeltaSeconds() != null ? Math.abs(m.timeDeltaSeconds()) : Long.MAX_VALUE)
                    .thenComparing(Comparator.comparingLong(UffSearchMatch::scanEpochMillis).reversed()));
        } else {
            matches.sort(Comparator
                    .comparing((UffSearchMatch m) -> m.fuzzyMatch() ? 1 : 0)
                    .thenComparing(Comparator.comparingLong(UffSearchMatch::scanEpochMillis).reversed()));
        }

        int totalMatches = matches.size();
        List<UffSearchMatch> sliced = totalMatches > limit
                ? List.copyOf(matches.subList(0, limit))
                : List.copyOf(matches);
        return new SearchOutcome(sliced, totalMatches, diskScanned, prunedByTime, prunedByScanner, prunedByBloom);
    }

    private static UffSearchMatch evaluateRecord(
            UffSummaryRecord c,
            String normVehicle,
            String scannerFilter,
            Long refEpochMs,
            boolean hasTimeWindow,
            long windowMs,
            boolean fuzzy
    ) {
        if (!scannerFilter.isEmpty() && !scannerFilter.equalsIgnoreCase(c.scannerId())) {
            return null;
        }
        if (hasTimeWindow) {
            long deltaMs = Math.abs(c.scanEpochMillis() - refEpochMs);
            if (deltaMs > windowMs) {
                return null;
            }
        }
        boolean isFuzzy = false;
        String matchedId = "";
        if (!normVehicle.isEmpty()) {
            String[] normIds = c.normalizedVehicleIds();
            String[] dispIds = c.displayVehicleIds();
            boolean matched = false;
            if (normIds != null) {
                for (int i = 0; i < normIds.length; i++) {
                    String candNorm = normIds[i];
                    if (candNorm == null) {
                        continue;
                    }
                    String candDisp = (dispIds != null && i < dispIds.length && dispIds[i] != null) ? dispIds[i] : candNorm;
                    if (candNorm.equals(normVehicle) || candNorm.contains(normVehicle)) {
                        matched = true;
                        matchedId = candDisp;
                        isFuzzy = false;
                        break;
                    }
                }
                if (!matched && fuzzy && normVehicle.length() >= 6) {
                    for (int i = 0; i < normIds.length; i++) {
                        String candNorm = normIds[i];
                        if (candNorm == null) {
                            continue;
                        }
                        String candDisp = (dispIds != null && i < dispIds.length && dispIds[i] != null) ? dispIds[i] : candNorm;
                        if (WcoUffParser.isSingleCharOcrFuzzyMatch(normVehicle, candNorm)) {
                            matched = true;
                            matchedId = candDisp;
                            isFuzzy = true;
                            break;
                        }
                    }
                }
            }
            if (!matched) {
                return null;
            }
        }
        return c.toSearchMatch(isFuzzy, matchedId, refEpochMs);
    }

    private static IndexSnapshot buildSnapshot(
            List<UffSummaryRecord> hotList,
            Map<String, UffSummaryRecord> hotByUuid,
            Map<String, UffSummaryRecord> hotByRelPath,
            List<ShardHeader> headers,
            Map<String, CachedDirState> dirStates
    ) {
        int totalIndexed = 0;
        long uff2 = 0L;
        long uff3 = 0L;
        boolean hasCold = false;
        Set<String> scanners = new TreeSet<>();
        for (ShardHeader h : headers) {
            totalIndexed += h.count();
            uff2 += h.uff2Count();
            uff3 += h.uff3Count();
            scanners.addAll(h.scanners());
            if (!h.fullyInHotRam()) {
                hasCold = true;
            }
        }
        return new IndexSnapshot(
                Collections.unmodifiableMap(hotByUuid),
                Collections.unmodifiableMap(hotByRelPath),
                List.copyOf(hotList),
                List.copyOf(headers),
                dirStates,
                totalIndexed,
                uff2,
                uff3,
                List.copyOf(scanners),
                hasCold
        );
    }

    private static ShardHeader buildShardHeader(String shardKey, List<UffSummaryRecord> records, boolean fullyHot) {
        long uff2 = 0L;
        long uff3 = 0L;
        long minEpoch = Long.MAX_VALUE;
        long maxEpoch = Long.MIN_VALUE;
        Set<String> scanners = new TreeSet<>();
        Set<String> parentDirs = new TreeSet<>();
        UffBloomFilter bloom = new UffBloomFilter();

        for (UffSummaryRecord rec : records) {
            if (rec.uffVersion().startsWith("2")) {
                uff2++;
            } else if (rec.uffVersion().startsWith("3")) {
                uff3++;
            }
            long ep = rec.scanEpochMillis();
            if (ep < minEpoch) {
                minEpoch = ep;
            }
            if (ep > maxEpoch) {
                maxEpoch = ep;
            }
            if (!rec.scannerId().isBlank()) {
                scanners.add(rec.scannerId());
            }
            parentDirs.add(rec.parentDir());
            bloom.addSummaryRecord(rec);
        }

        return new ShardHeader(
                WcoUffModels.internBounded(shardKey),
                records.size(),
                uff2,
                uff3,
                minEpoch,
                maxEpoch,
                scanners,
                parentDirs,
                bloom,
                fullyHot
        );
    }

    private List<UffSummaryRecord> readShardRecordsSafe(String shardKey) {
        try {
            return readShardRecords(shardKey);
        } catch (IOException e) {
            logger.warn("Unable to stream Cargo UFF shard '{}': {}", shardKey, e.getMessage());
            return List.of();
        }
    }

    List<UffSummaryRecord> readShardRecords(String shardKey) throws IOException {
        Path path = shardPathForKey(shardKey);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        List<UffSummaryRecord> out = new ArrayList<>();
        try (var in = new GZIPInputStream(new BufferedInputStream(
                Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS), 32 * 1024));
             var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), 32 * 1024)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    UffSummaryRecord rec = NDJSON_GSON.fromJson(line, UffSummaryRecord.class);
                    if (rec != null && rec.uffUuid() != null && !rec.uffUuid().isEmpty()) {
                        out.add(rec.compacted());
                    }
                } catch (Exception ignored) {
                    // Skip malformed line without corrupting the rest of the shard
                }
            }
        }
        return out;
    }

    private void ensureIndexDirs() throws IOException {
        EmlArchiveExtractor.ensurePrivateDirectory(indexDir.getParent());
        EmlArchiveExtractor.ensurePrivateDirectory(indexDir);
        EmlArchiveExtractor.ensurePrivateDirectory(shardsDir);
    }

    private void writeShardAtomically(String shardKey, List<UffSummaryRecord> records) throws IOException {
        Path dest = shardPathForKey(shardKey);
        Path tmp = dest.resolveSibling("." + dest.getFileName() + ".tmp." + System.nanoTime());
        try {
            try (var rawOut = Files.newOutputStream(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                 var gzOut = new GZIPOutputStream(new BufferedOutputStream(rawOut, 32 * 1024));
                 var writer = new BufferedWriter(new OutputStreamWriter(gzOut, StandardCharsets.UTF_8), 32 * 1024)) {
                for (UffSummaryRecord rec : records) {
                    NDJSON_GSON.toJson(rec, UffSummaryRecord.class, writer);
                    writer.write('\n');
                }
                writer.flush();
            }
            moveAtomicallyPrivate(tmp, dest);
        } catch (Exception e) {
            Files.deleteIfExists(tmp);
            throw (e instanceof IOException ioe) ? ioe : new IOException("Failed writing UFF shard " + shardKey, e);
        }
    }

    private void writeManifestAtomically(
            List<ShardHeader> headers,
            Map<String, CachedDirState> dirStates
    ) throws IOException {
        PersistedManifest manifest = new PersistedManifest();
        manifest.schemaVersion = MANIFEST_SCHEMA_VERSION;
        manifest.updatedAt = Instant.now().toString();
        manifest.dirStates = new LinkedHashMap<>(dirStates);
        for (ShardHeader h : headers) {
            PersistedShardHeader ps = new PersistedShardHeader();
            ps.shardKey = h.shardKey();
            ps.count = h.count();
            ps.uff2Count = h.uff2Count();
            ps.uff3Count = h.uff3Count();
            ps.minScanEpochMs = h.minScanEpochMs();
            ps.maxScanEpochMs = h.maxScanEpochMs();
            ps.scanners = new ArrayList<>(h.scanners());
            ps.parentDirs = new ArrayList<>(h.parentDirs());
            ps.bloomBase64 = h.bloom().toBase64();
            manifest.shards.add(ps);
        }

        Path tmp = manifestFile.resolveSibling("." + manifestFile.getFileName() + ".tmp." + System.nanoTime());
        try {
            try (var rawOut = Files.newOutputStream(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                 var gzOut = new GZIPOutputStream(new BufferedOutputStream(rawOut, 32 * 1024));
                 var writer = new BufferedWriter(new OutputStreamWriter(gzOut, StandardCharsets.UTF_8), 32 * 1024)) {
                NDJSON_GSON.toJson(manifest, PersistedManifest.class, writer);
                writer.flush();
            }
            moveAtomicallyPrivate(tmp, manifestFile);
        } catch (Exception e) {
            Files.deleteIfExists(tmp);
            throw (e instanceof IOException ioe) ? ioe : new IOException("Failed writing UFF shard manifest", e);
        }
    }

    private void deleteOrphanedShardFiles(Set<String> liveShardKeys) {
        if (!Files.isDirectory(shardsDir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var stream = Files.list(shardsDir)) {
            for (Path child : (Iterable<Path>) stream::iterator) {
                if (Files.isSymbolicLink(child) || !Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String name = child.getFileName().toString();
                if (!name.endsWith(SHARD_EXT) || name.startsWith(".")) {
                    continue;
                }
                String key = name.substring(0, name.length() - SHARD_EXT.length());
                if (!liveShardKeys.contains(key)) {
                    Files.deleteIfExists(child);
                }
            }
        } catch (IOException ignored) {
        }
    }

    private Path shardPathForKey(String shardKey) {
        if (!isValidShardKey(shardKey)) {
            throw new SecurityException("Invalid UFF shard key: " + shardKey);
        }
        return shardsDir.resolve(shardKey + SHARD_EXT);
    }

    private static boolean isValidShardKey(String key) {
        return key != null && VALID_SHARD_KEY.matcher(key).matches();
    }

    private static boolean intersects(Set<String> a, Set<String> b) {
        for (String s : a) {
            if (b.contains(s)) {
                return true;
            }
        }
        return false;
    }

    private static boolean summaryListsMatch(List<UffSummaryRecord> a, List<UffSummaryRecord> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            UffSummaryRecord x = a.get(i);
            UffSummaryRecord y = b.get(i);
            if (!Objects.equals(x.uffUuid(), y.uffUuid())
                    || !Objects.equals(x.relativePath(), y.relativePath())
                    || x.archiveSizeBytes() != y.archiveSizeBytes()
                    || x.archiveMtimeMillis() != y.archiveMtimeMillis()
                    || x.scanEpochMillis() != y.scanEpochMillis()) {
                return false;
            }
        }
        return true;
    }

    private static void moveAtomicallyPrivate(Path tmp, Path dest) throws IOException {
        try {
            Files.setPosixFilePermissions(tmp, EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException ignored) {
        }
        try {
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
