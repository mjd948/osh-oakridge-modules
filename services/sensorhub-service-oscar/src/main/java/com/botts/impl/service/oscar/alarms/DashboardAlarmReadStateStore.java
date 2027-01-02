package com.botts.impl.service.oscar.alarms;

import com.botts.impl.service.bucket.util.InvalidRequestException;
import com.botts.impl.service.bucket.util.ServiceErrors;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Low-overhead, site-shared per-lane Dashboard alarm read-state store.
 *
 * <p>Reads serve a pre-serialized immutable UTF-8 snapshot and ETag directly from volatile memory
 * without acquiring locks or touching disk. Mutations merge per-lane {@code acknowledgedThroughMs}
 * watermarks and bounded {@code readKeys} sets monotonically, persisting atomically via
 * sibling {@code .partial-} rename so operational views (e.g. {@code north-gate} vs.
 * {@code south-gate}) stay isolated across browsers and workstations.</p>
 */
public final class DashboardAlarmReadStateStore {
    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final int MAX_STORED_LANES = 256;
    public static final int MAX_LANES_PER_REQUEST = 256;
    public static final int MAX_READ_KEYS_PER_LANE = 100;
    public static final int MAX_LANE_ID_LENGTH = 128;
    public static final int MAX_READ_KEY_LENGTH = 256;
    public static final long MAX_FUTURE_CLOCK_SKEW_MS = 300_000L;
    public static final long MAX_READ_KEY_RETENTION_MS = 16L * 24L * 60L * 60L * 1000L;
    public static final long MAX_PERSISTED_FILE_BYTES = 512L * 1024L;
    public static final int TARGET_MAX_SERIALIZED_BYTES = 256 * 1024;
    static final long MAX_LEGACY_LOAD_BYTES = 2L * 1024L * 1024L;
    static final String STATE_FILE_NAME = ".dashboard-read-state.v1.json";

    private static final Set<PosixFilePermission> OWNER_RW_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
    );
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final Path stateDirectory;
    private final Path stateFile;
    private final Clock clock;
    private final Logger logger;
    private final ReentrantLock writeLock = new ReentrantLock(true);

    private long revision;
    private String updatedAt;
    private final LinkedHashMap<String, MutableLaneState> lanes = new LinkedHashMap<>();
    private volatile CachedSnapshot currentSnapshot;

    public record LaneStateView(long acknowledgedThroughMs, List<String> readKeys) {}

    public record StatePayload(
            int schemaVersion,
            long revision,
            String updatedAt,
            Map<String, LaneStateView> lanes
    ) {}

    public record CachedSnapshot(long revision, String etag, byte[] jsonBytes, StatePayload payload) {}

    public record LaneUpdate(
            Boolean acknowledgeAll,
            Long acknowledgedThroughMs,
            List<String> readKeys,
            List<String> removeReadKeys
    ) {
        public LaneUpdate(Boolean acknowledgeAll, Long acknowledgedThroughMs, List<String> readKeys) {
            this(acknowledgeAll, acknowledgedThroughMs, readKeys, null);
        }
    }

    private static final class MutableLaneState {
        long acknowledgedThroughMs;
        final LinkedHashSet<String> readKeys = new LinkedHashSet<>();

        MutableLaneState(long acknowledgedThroughMs, Iterable<String> initialKeys) {
            this.acknowledgedThroughMs = Math.max(0L, acknowledgedThroughMs);
            if (initialKeys != null) {
                for (String key : initialKeys) {
                    if (key != null && !key.isBlank()) {
                        addBoundedKey(key);
                    }
                }
            }
        }

        boolean addBoundedKey(String key) {
            boolean existed = readKeys.remove(key);
            readKeys.add(key);
            boolean evicted = false;
            while (readKeys.size() > MAX_READ_KEYS_PER_LANE) {
                var iterator = readKeys.iterator();
                if (!iterator.hasNext())
                    break;
                String oldest = iterator.next();
                iterator.remove();
                evicted = true;
                // Keep t:/o: pairs atomic during FIFO eviction so an immediately-following paired
                // o: key is never orphaned at the head of the lane list.
                if (oldest != null && oldest.startsWith("t:") && iterator.hasNext()) {
                    String next = iterator.next();
                    if (next != null && next.startsWith("o:")) {
                        iterator.remove();
                    }
                }
            }
            return !existed || evicted;
        }

        boolean pruneCoveredAndStaleKeys(long nowMs) {
            if (readKeys.isEmpty()) {
                return false;
            }
            long retentionFloorMs = nowMs > MAX_READ_KEY_RETENTION_MS ? nowMs - MAX_READ_KEY_RETENTION_MS : 0L;
            long cutoffMs = Math.max(acknowledgedThroughMs, retentionFloorMs);
            if (cutoffMs <= 0L) {
                return false;
            }
            List<String> kept = new ArrayList<>(readKeys.size());
            boolean changed = false;
            boolean previousTemporalPruned = false;
            for (String key : readKeys) {
                if (key.startsWith("t:")) {
                    Long tsMs = parseTemporalReadKeyTimestampMs(key);
                    if (tsMs != null && tsMs <= cutoffMs) {
                        changed = true;
                        previousTemporalPruned = true;
                        continue;
                    }
                    kept.add(key);
                    previousTemporalPruned = false;
                } else if (key.startsWith("o:") && previousTemporalPruned) {
                    // Paired observation key immediately following a pruned temporal key must be
                    // removed together so clients never see orphaned o: keys and fall back to
                    // expensive reconciliation scans.
                    changed = true;
                    previousTemporalPruned = false;
                } else {
                    kept.add(key);
                    previousTemporalPruned = false;
                }
            }
            if (changed) {
                readKeys.clear();
                readKeys.addAll(kept);
            }
            return changed;
        }

        int evictOldestKeys(int targetEvictions) {
            int removed = 0;
            while (removed < targetEvictions && !readKeys.isEmpty()) {
                var iterator = readKeys.iterator();
                String first = iterator.next();
                iterator.remove();
                removed++;
                // If we evicted a temporal key and its immediately following paired o: key sits next,
                // evict the pair together so no orphaned o: key remains.
                if (first.startsWith("t:") && iterator.hasNext()) {
                    String next = iterator.next();
                    if (next.startsWith("o:")) {
                        iterator.remove();
                        removed++;
                    }
                }
            }
            return removed;
        }

        LaneStateView toImmutableView() {
            return new LaneStateView(
                    acknowledgedThroughMs,
                    Collections.unmodifiableList(new ArrayList<>(readKeys)));
        }
    }

    public DashboardAlarmReadStateStore(Path stateDirectory) throws IOException {
        this(stateDirectory, Clock.systemUTC(), LoggerFactory.getLogger(DashboardAlarmReadStateStore.class));
    }

    public DashboardAlarmReadStateStore(Path stateDirectory, Clock clock, Logger logger) throws IOException {
        Objects.requireNonNull(stateDirectory, "stateDirectory");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = logger != null ? logger : LoggerFactory.getLogger(DashboardAlarmReadStateStore.class);

        Path normalizedDir = stateDirectory.toAbsolutePath().normalize();
        if (!Files.isDirectory(normalizedDir, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(normalizedDir)) {
            throw new IOException("Dashboard alarm read-state directory is not a regular directory");
        }
        this.stateDirectory = normalizedDir.toRealPath();
        this.stateFile = this.stateDirectory.resolve(STATE_FILE_NAME);
        cleanupAbandonedPartials();
        loadInitialState();
    }

    public CachedSnapshot getSnapshot() {
        return currentSnapshot;
    }

    public CachedSnapshot applyJsonUpdate(String rawJson) throws IOException {
        Map<String, LaneUpdate> parsedUpdates = parseAndValidateRequest(rawJson);
        return applyUpdates(parsedUpdates);
    }

    public CachedSnapshot applyUpdates(Map<String, LaneUpdate> updates) throws IOException {
        Objects.requireNonNull(updates, "updates");
        if (updates.size() > MAX_LANES_PER_REQUEST) {
            throw ServiceErrors.badRequest("Too many lanes in dashboard read-state update");
        }

        // Pre-validate every lane identifier and read key before acquiring the write lock.
        Map<String, ValidatedLaneUpdate> validated = new LinkedHashMap<>(updates.size());
        for (Map.Entry<String, LaneUpdate> entry : updates.entrySet()) {
            String laneId = validateLaneId(entry.getKey());
            LaneUpdate raw = entry.getValue();
            if (raw == null) {
                throw ServiceErrors.badRequest("Lane update entry must be an object: " + laneId);
            }
            boolean ackAll = Boolean.TRUE.equals(raw.acknowledgeAll());
            Long ackThrough = raw.acknowledgedThroughMs();
            if (ackThrough != null && ackThrough < 0L) {
                throw ServiceErrors.badRequest("acknowledgedThroughMs must be non-negative");
            }
            List<String> keys = new ArrayList<>();
            if (raw.readKeys() != null) {
                if (raw.readKeys().size() > MAX_READ_KEYS_PER_LANE) {
                    throw ServiceErrors.badRequest(
                            "readKeys per lane must not exceed " + MAX_READ_KEYS_PER_LANE);
                }
                for (String key : raw.readKeys()) {
                    keys.add(validateReadKey(key));
                }
            }
            List<String> removeKeys = new ArrayList<>();
            if (raw.removeReadKeys() != null) {
                if (raw.removeReadKeys().size() > MAX_READ_KEYS_PER_LANE) {
                    throw ServiceErrors.badRequest(
                            "removeReadKeys per lane must not exceed " + MAX_READ_KEYS_PER_LANE);
                }
                for (String key : raw.removeReadKeys()) {
                    removeKeys.add(validateReadKey(key));
                }
            }
            validated.put(laneId, new ValidatedLaneUpdate(ackAll, ackThrough, keys, removeKeys));
        }

        if (validated.isEmpty()) {
            return currentSnapshot;
        }

        writeLock.lock();
        try {
            long nowMs = Math.max(0L, clock.millis());
            long maxAllowedWatermark = nowMs + MAX_FUTURE_CLOCK_SKEW_MS;
            boolean mutated = false;

            for (Map.Entry<String, ValidatedLaneUpdate> entry : validated.entrySet()) {
                String laneId = entry.getKey();
                ValidatedLaneUpdate update = entry.getValue();

                MutableLaneState state = lanes.remove(laneId);
                boolean isNewLane = (state == null);
                if (isNewLane) {
                    state = new MutableLaneState(0L, List.of());
                }

                long beforeAckMs = state.acknowledgedThroughMs;
                List<String> beforeKeys = new ArrayList<>(state.readKeys);

                long targetAckMs = state.acknowledgedThroughMs;
                if (update.acknowledgeAll) {
                    long candidate = nowMs;
                    if (update.acknowledgedThroughMs != null) {
                        candidate = Math.max(candidate,
                                Math.min(update.acknowledgedThroughMs, maxAllowedWatermark));
                    }
                    targetAckMs = Math.max(targetAckMs, candidate);
                } else if (update.acknowledgedThroughMs != null) {
                    long clamped = Math.min(update.acknowledgedThroughMs, maxAllowedWatermark);
                    targetAckMs = Math.max(targetAckMs, clamped);
                }

                if (targetAckMs > state.acknowledgedThroughMs) {
                    state.acknowledgedThroughMs = targetAckMs;
                }

                if (update.acknowledgeAll && !state.readKeys.isEmpty()) {
                    // Advancing a lane's acknowledge-all watermark covers all prior alarms on that
                    // lane; prune older per-event keys while retaining any keys explicitly supplied
                    // in this request so payload size stays bounded across multi-week uptime.
                    state.readKeys.clear();
                }

                if (!update.removeReadKeys.isEmpty() && !state.readKeys.isEmpty()) {
                    for (String key : update.removeReadKeys) {
                        state.readKeys.remove(key);
                    }
                }

                for (String key : update.readKeys) {
                    state.addBoundedKey(key);
                }

                // Prune any temporal keys (and immediately paired o: keys) already covered by
                // acknowledgedThroughMs or older than the 16-day retention horizon.
                state.pruneCoveredAndStaleKeys(nowMs);

                if (state.acknowledgedThroughMs != beforeAckMs
                        || !beforeKeys.equals(new ArrayList<>(state.readKeys))) {
                    mutated = true;
                }

                if (!isNewLane || state.acknowledgedThroughMs > 0L || !state.readKeys.isEmpty()) {
                    lanes.put(laneId, state);
                }

                while (lanes.size() > MAX_STORED_LANES) {
                    var oldest = lanes.entrySet().iterator();
                    if (!oldest.hasNext())
                        break;
                    oldest.next();
                    oldest.remove();
                    mutated = true;
                }
            }

            // Periodically sweep stale keys across untouched lanes if the cached payload is growing.
            CachedSnapshot existingSnapshot = this.currentSnapshot;
            if (existingSnapshot != null && existingSnapshot.jsonBytes().length > TARGET_MAX_SERIALIZED_BYTES / 2) {
                for (MutableLaneState laneState : lanes.values()) {
                    if (laneState.pruneCoveredAndStaleKeys(nowMs)) {
                        mutated = true;
                    }
                }
            }

            if (!mutated) {
                return currentSnapshot;
            }

            long nextRevision = revision + 1L;
            String nextUpdatedAt = Instant.ofEpochMilli(nowMs).toString();
            CachedSnapshot nextSnapshot = buildCompactedSnapshot(nextRevision, nextUpdatedAt, lanes, nowMs);
            persistAtomically(nextSnapshot.jsonBytes());
            this.revision = nextRevision;
            this.updatedAt = nextUpdatedAt;
            this.currentSnapshot = nextSnapshot;
            return nextSnapshot;
        } finally {
            writeLock.unlock();
        }
    }

    private record ValidatedLaneUpdate(
            boolean acknowledgeAll,
            Long acknowledgedThroughMs,
            List<String> readKeys,
            List<String> removeReadKeys
    ) {}

    private static Map<String, LaneUpdate> parseAndValidateRequest(String rawJson) throws InvalidRequestException {
        if (rawJson == null || rawJson.isBlank()) {
            throw ServiceErrors.badRequest("Request body must be a non-empty JSON object");
        }
        JsonElement rootElement;
        try {
            rootElement = JsonParser.parseString(rawJson);
        } catch (JsonSyntaxException e) {
            throw ServiceErrors.invalidPayload("Malformed JSON in dashboard read-state update");
        }
        if (rootElement == null || !rootElement.isJsonObject()) {
            throw ServiceErrors.badRequest("Dashboard read-state update must be a JSON object");
        }
        JsonObject root = rootElement.getAsJsonObject();
        JsonElement lanesElement = root.get("lanes");
        if (lanesElement == null || !lanesElement.isJsonObject()) {
            throw ServiceErrors.badRequest("Dashboard read-state update requires a 'lanes' object");
        }

        JsonObject lanesObject = lanesElement.getAsJsonObject();
        if (lanesObject.size() > MAX_LANES_PER_REQUEST) {
            throw ServiceErrors.badRequest("Too many lanes in dashboard read-state update");
        }

        Map<String, LaneUpdate> result = new LinkedHashMap<>(lanesObject.size());
        for (Map.Entry<String, JsonElement> entry : lanesObject.entrySet()) {
            String laneId = entry.getKey();
            JsonElement value = entry.getValue();
            if (value == null || !value.isJsonObject()) {
                throw ServiceErrors.badRequest("Lane update must be an object for lane: " + laneId);
            }
            JsonObject laneObj = value.getAsJsonObject();

            Boolean ackAll = null;
            if (laneObj.has("acknowledgeAll") && !laneObj.get("acknowledgeAll").isJsonNull()) {
                JsonElement el = laneObj.get("acknowledgeAll");
                if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
                    throw ServiceErrors.badRequest("acknowledgeAll must be a boolean");
                }
                ackAll = el.getAsBoolean();
            }

            Long ackThrough = null;
            if (laneObj.has("acknowledgedThroughMs") && !laneObj.get("acknowledgedThroughMs").isJsonNull()) {
                ackThrough = parseEpochMillisField(laneObj.get("acknowledgedThroughMs"), "acknowledgedThroughMs");
            }

            List<String> readKeys = parseKeyListField(laneObj, "readKeys");
            List<String> removeReadKeys = parseKeyListField(laneObj, "removeReadKeys");

            result.put(laneId, new LaneUpdate(ackAll, ackThrough, readKeys, removeReadKeys));
        }
        return result;
    }

    private static List<String> parseKeyListField(JsonObject laneObj, String fieldName) throws InvalidRequestException {
        if (!laneObj.has(fieldName) || laneObj.get(fieldName).isJsonNull()) {
            return null;
        }
        JsonElement el = laneObj.get(fieldName);
        if (!el.isJsonArray()) {
            throw ServiceErrors.badRequest(fieldName + " must be an array of strings");
        }
        var arr = el.getAsJsonArray();
        if (arr.size() > MAX_READ_KEYS_PER_LANE) {
            throw ServiceErrors.badRequest(
                    fieldName + " per lane must not exceed " + MAX_READ_KEYS_PER_LANE);
        }
        List<String> keys = new ArrayList<>(arr.size());
        for (JsonElement item : arr) {
            if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                throw ServiceErrors.badRequest("Each " + fieldName + " entry must be a string");
            }
            keys.add(item.getAsString());
        }
        return keys;
    }

    static Long parseTemporalReadKeyTimestampMs(String key) {
        if (key == null || !key.startsWith("t:")) {
            return null;
        }
        int lastPipe = key.lastIndexOf('|');
        if (lastPipe < 0) {
            return null;
        }
        int secondLastPipe = key.lastIndexOf('|', lastPipe - 1);
        String endPart = key.substring(lastPipe + 1).trim();
        Long endMs = tryParseIsoMillis(endPart);
        if (endMs != null) {
            return endMs;
        }
        if (secondLastPipe >= 0) {
            String startPart = key.substring(secondLastPipe + 1, lastPipe).trim();
            return tryParseIsoMillis(startPart);
        }
        return null;
    }

    private static Long tryParseIsoMillis(String value) {
        if (value == null || value.isEmpty() || value.indexOf('T') < 0) {
            return null;
        }
        try {
            return Instant.parse(value).toEpochMilli();
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(value).toInstant().toEpochMilli();
            } catch (DateTimeParseException ignoredOffset) {
                return null;
            }
        }
    }

    private static long parseEpochMillisField(JsonElement element, String fieldName) throws InvalidRequestException {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw ServiceErrors.badRequest(fieldName + " must be a finite integer");
        }
        double asDouble = element.getAsDouble();
        if (!Double.isFinite(asDouble) || asDouble < 0d || asDouble > 4_102_444_800_000d
                || Math.floor(asDouble) != asDouble) {
            throw ServiceErrors.badRequest(fieldName + " must be a valid epoch millisecond timestamp");
        }
        return (long) asDouble;
    }

    static String validateLaneId(String raw) throws InvalidRequestException {
        if (raw == null) {
            throw ServiceErrors.badRequest("Lane identifier is required");
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_LANE_ID_LENGTH) {
            throw ServiceErrors.badRequest("Lane identifier must be 1.." + MAX_LANE_ID_LENGTH + " characters");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (Character.isISOControl(ch)) {
                throw ServiceErrors.badRequest("Lane identifier contains invalid control characters");
            }
        }
        return trimmed;
    }

    static String validateReadKey(String raw) throws InvalidRequestException {
        if (raw == null) {
            throw ServiceErrors.badRequest("Read key must not be null");
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_READ_KEY_LENGTH) {
            throw ServiceErrors.badRequest("Read key must be 1.." + MAX_READ_KEY_LENGTH + " characters");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (Character.isISOControl(ch)) {
                throw ServiceErrors.badRequest("Read key contains invalid control characters");
            }
        }
        return trimmed;
    }

    private void cleanupAbandonedPartials() {
        try (var stream = Files.list(stateDirectory)) {
            stream.filter(path -> {
                String name = path.getFileName().toString();
                return name.startsWith(STATE_FILE_NAME + ".partial-");
            }).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    logger.debug("Could not remove stale dashboard read-state temp file {}", path, e);
                }
            });
        } catch (IOException e) {
            logger.debug("Could not scan dashboard read-state directory for stale temp files", e);
        }
    }

    private void loadInitialState() {
        this.revision = 0L;
        this.updatedAt = Instant.EPOCH.toString();
        this.lanes.clear();

        long nowMs = Math.max(0L, clock.millis());
        boolean loadedFromDisk = false;
        long originalFileBytes = 0L;
        boolean compactedOnLoad = false;

        if (Files.exists(stateFile, LinkOption.NOFOLLOW_LINKS)) {
            try {
                if (Files.isSymbolicLink(stateFile)
                        || !Files.isRegularFile(stateFile, LinkOption.NOFOLLOW_LINKS)) {
                    logger.warn("Ignoring non-regular dashboard alarm read-state file {}", stateFile);
                } else {
                    originalFileBytes = Files.size(stateFile);
                    if (originalFileBytes > MAX_LEGACY_LOAD_BYTES) {
                        logger.warn("Ignoring oversized dashboard alarm read-state file ({} bytes)", originalFileBytes);
                    } else {
                        String raw = Files.readString(stateFile, StandardCharsets.UTF_8);
                        compactedOnLoad = restoreFromPersistedJson(raw, nowMs);
                        loadedFromDisk = true;
                    }
                }
            } catch (Exception e) {
                logger.warn("Could not load persisted dashboard alarm read state; starting clean: {}",
                        e.getMessage());
                this.revision = 0L;
                this.updatedAt = Instant.EPOCH.toString();
                this.lanes.clear();
            }
        }

        CachedSnapshot snapshot = buildCompactedSnapshot(this.revision, this.updatedAt, this.lanes, nowMs);
        if (loadedFromDisk && (compactedOnLoad || originalFileBytes > TARGET_MAX_SERIALIZED_BYTES
                || snapshot.jsonBytes().length < originalFileBytes / 2)) {
            this.revision = Math.max(1L, this.revision + 1L);
            this.updatedAt = Instant.ofEpochMilli(nowMs).toString();
            snapshot = buildCompactedSnapshot(this.revision, this.updatedAt, this.lanes, nowMs);
            try {
                persistAtomically(snapshot.jsonBytes());
                logger.info("Compacted persisted dashboard alarm read-state on startup ({} -> {} bytes, rev={})",
                        originalFileBytes, snapshot.jsonBytes().length, this.revision);
            } catch (IOException e) {
                logger.warn("Could not persist compacted dashboard alarm read-state on startup: {}", e.getMessage());
            }
        }
        this.currentSnapshot = snapshot;
    }

    private boolean restoreFromPersistedJson(String raw, long nowMs) throws InvalidRequestException {
        JsonElement element = JsonParser.parseString(raw);
        if (element == null || !element.isJsonObject()) {
            throw new IllegalArgumentException("Persisted state is not a JSON object");
        }
        JsonObject root = element.getAsJsonObject();
        int schema = root.has("schemaVersion") && root.get("schemaVersion").isJsonPrimitive()
                ? root.get("schemaVersion").getAsInt() : 0;
        if (schema != CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported schemaVersion: " + schema);
        }
        long loadedRevision = root.has("revision") && root.get("revision").isJsonPrimitive()
                ? Math.max(0L, root.get("revision").getAsLong()) : 0L;
        String loadedUpdatedAt = root.has("updatedAt") && root.get("updatedAt").isJsonPrimitive()
                ? root.get("updatedAt").getAsString() : Instant.EPOCH.toString();

        boolean compacted = false;
        LinkedHashMap<String, MutableLaneState> loadedLanes = new LinkedHashMap<>();
        if (root.has("lanes") && root.get("lanes").isJsonObject()) {
            JsonObject lanesObj = root.get("lanes").getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : lanesObj.entrySet()) {
                if (loadedLanes.size() >= MAX_STORED_LANES) {
                    compacted = true;
                    break;
                }
                String laneId = validateLaneId(entry.getKey());
                if (entry.getValue() == null || !entry.getValue().isJsonObject())
                    continue;
                JsonObject laneObj = entry.getValue().getAsJsonObject();
                long ackMs = 0L;
                if (laneObj.has("acknowledgedThroughMs") && laneObj.get("acknowledgedThroughMs").isJsonPrimitive()) {
                    ackMs = Math.max(0L, laneObj.get("acknowledgedThroughMs").getAsLong());
                }
                List<String> keys = new ArrayList<>();
                if (laneObj.has("readKeys") && laneObj.get("readKeys").isJsonArray()) {
                    var rawArr = laneObj.get("readKeys").getAsJsonArray();
                    if (rawArr.size() > MAX_READ_KEYS_PER_LANE) {
                        compacted = true;
                    }
                    for (JsonElement item : rawArr) {
                        if (item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                            String candidate = item.getAsString().trim();
                            if (!candidate.isEmpty()
                                    && candidate.length() <= MAX_READ_KEY_LENGTH
                                    && candidate.chars().noneMatch(Character::isISOControl)) {
                                keys.add(candidate);
                            }
                        }
                    }
                }
                MutableLaneState laneState = new MutableLaneState(ackMs, keys);
                if (laneState.pruneCoveredAndStaleKeys(nowMs)) {
                    compacted = true;
                }
                loadedLanes.put(laneId, laneState);
            }
        }

        this.revision = loadedRevision;
        this.updatedAt = loadedUpdatedAt;
        this.lanes.putAll(loadedLanes);
        return compacted;
    }

    private static CachedSnapshot buildCompactedSnapshot(long revision,
                                                         String updatedAt,
                                                         Map<String, MutableLaneState> sourceLanes,
                                                         long nowMs) {
        CachedSnapshot snapshot = buildSnapshot(revision, updatedAt, sourceLanes);
        if (snapshot.jsonBytes().length <= TARGET_MAX_SERIALIZED_BYTES) {
            return snapshot;
        }
        // First sweep any stale/covered keys across all lanes before evicting live keys.
        for (MutableLaneState laneState : sourceLanes.values()) {
            laneState.pruneCoveredAndStaleKeys(nowMs);
        }
        snapshot = buildSnapshot(revision, updatedAt, sourceLanes);
        // Enforce a hard total serialized byte cap safely below MAX_PERSISTED_FILE_BYTES (512 KB)
        // by trimming oldest readKeys from the largest lanes while preserving acknowledgedThroughMs.
        while (snapshot.jsonBytes().length > TARGET_MAX_SERIALIZED_BYTES) {
            int maxKeys = 0;
            for (MutableLaneState laneState : sourceLanes.values()) {
                if (laneState.readKeys.size() > maxKeys) {
                    maxKeys = laneState.readKeys.size();
                }
            }
            if (maxKeys == 0) {
                break;
            }
            int threshold = Math.max(1, maxKeys / 2);
            int evictedTotal = 0;
            for (MutableLaneState laneState : sourceLanes.values()) {
                int count = laneState.readKeys.size();
                if (count >= threshold) {
                    int drop = Math.max(2, count / 4);
                    evictedTotal += laneState.evictOldestKeys(drop);
                }
            }
            if (evictedTotal == 0) {
                break;
            }
            snapshot = buildSnapshot(revision, updatedAt, sourceLanes);
        }
        return snapshot;
    }

    private static CachedSnapshot buildSnapshot(long revision,
                                                String updatedAt,
                                                Map<String, MutableLaneState> sourceLanes) {
        Map<String, LaneStateView> immutableLanes = new LinkedHashMap<>(sourceLanes.size());
        for (Map.Entry<String, MutableLaneState> entry : sourceLanes.entrySet()) {
            immutableLanes.put(entry.getKey(), entry.getValue().toImmutableView());
        }
        StatePayload payload = new StatePayload(
                CURRENT_SCHEMA_VERSION,
                revision,
                updatedAt,
                Collections.unmodifiableMap(immutableLanes));
        byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        String etag = "\"rev-" + revision + "\"";
        return new CachedSnapshot(revision, etag, bytes, payload);
    }

    private void persistAtomically(byte[] jsonBytes) throws IOException {
        Path tempFile = stateDirectory.resolve(
                STATE_FILE_NAME + ".partial-" + UUID.randomUUID());
        try {
            try (FileChannel channel = FileChannel.open(
                    tempFile,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE)) {
                setOwnerReadWritePermissions(tempFile);
                ByteBuffer buffer = ByteBuffer.wrap(jsonBytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            try {
                Files.move(tempFile, stateFile,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tempFile, stateFile, StandardCopyOption.REPLACE_EXISTING);
            }
            setOwnerReadWritePermissions(stateFile);
            forceParentDirectory();
        } finally {
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException ignored) {
                // Best-effort cleanup if move failed before replacing tempFile.
            }
        }
    }

    private static void setOwnerReadWritePermissions(Path path) {
        try {
            Files.setPosixFilePermissions(path, OWNER_RW_PERMISSIONS);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystems (e.g., Windows NTFS) manage ACLs separately.
        }
    }

    private void forceParentDirectory() {
        try (FileChannel dirChannel = FileChannel.open(stateDirectory, StandardOpenOption.READ)) {
            dirChannel.force(true);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Windows and certain virtual filesystems do not support opening directories for fsync.
        }
    }
}
