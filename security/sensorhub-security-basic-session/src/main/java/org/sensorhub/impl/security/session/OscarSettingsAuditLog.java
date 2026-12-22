/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package org.sensorhub.impl.security.session;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * Low-overhead, strictly bounded append-only JSONL audit log for OSCAR
 * administrative configuration, user/role, extension, host-admin, update, and
 * security changes.
 *
 * <p>Architectural invariants:
 * <ul>
 *   <li>Zero PostgreSQL tables/indexes and zero DuckDB usage.</li>
 *   <li>Strictly size-bounded disk footprint ({@value #DEFAULT_MAX_FILE_BYTES} bytes
 *       active + {@value #DEFAULT_MAX_ROTATED_FILES} rotated files = {@code <= 10 MiB}
 *       lifetime cap across 10-year operation).</li>
 *   <li>Fail-closed secret redaction: sensitive keys, URI credentials, PEM blocks,
 *       and token prefixes are always emitted as {@code "[REDACTED]"}.</li>
 *   <li>POSIX {@code 0600} permissions and {@code NOFOLLOW_LINKS} symlink guards.</li>
 * </ul>
 */
public final class OscarSettingsAuditLog {

    private static final Logger LOG = LoggerFactory.getLogger(OscarSettingsAuditLog.class);

    public static final String AUDIT_FILENAME = "oscar-settings-audit.jsonl";
    public static final long DEFAULT_MAX_FILE_BYTES = 2L * 1024L * 1024L;
    public static final int DEFAULT_MAX_ROTATED_FILES = 4;
    public static final int MAX_LINE_BYTES = 8 * 1024;
    public static final int MAX_VALUE_CHARS = 160;
    public static final int MAX_SUMMARY_CHARS = 320;
    public static final int MAX_CHANGES_PER_EVENT = 32;
    public static final int DEFAULT_QUERY_LIMIT = 100;
    public static final int MAX_QUERY_LIMIT = 500;
    public static final int DEFAULT_SUPPORT_BUNDLE_MAX_BYTES = 256 * 1024;
    public static final String REDACTED = "[REDACTED]";

    private static final DateTimeFormatter ID_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);

    private static final Gson COMPACT_GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final SecureRandom RNG = new SecureRandom();

    private static final ConcurrentHashMap<Path, ReentrantLock> FILE_LOCKS = new ConcurrentHashMap<>();

    private static final Set<String> IGNORED_DIFF_KEYS = Set.of(
            "hasSecret",
            "lastUpdated",
            "objClass",
            "@class"
    );

    private static final Pattern SENSITIVE_SEGMENT_PATTERN = Pattern.compile(
            "(?i)(password|passwd|secret|token|api[_-]?key|private[_-]?key|passphrase|credential"
                    + "|authorization|cookie|hash|salt|keystore|truststore|hmac|signing[_-]?key"
                    + "|backup[_-]?key|bearer|access[_-]?key|auth[_-]?header|client[_-]?secret)"
    );

    private static final Pattern URI_USERINFO_PATTERN = Pattern.compile(
            "[a-zA-Z][a-zA-Z0-9+.-]*://[^\\s/@]+:[^\\s/@]*@"
    );

    private static final Pattern SECRET_VALUE_PATTERN = Pattern.compile(
            "(?i)(-----BEGIN\\s+[A-Z0-9 ]*KEY-----|-----BEGIN\\s+CERTIFICATE-----"
                    + "|\\boscar_fed_[A-Za-z0-9._-]+"
                    + "|\\boscar_mob_[A-Za-z0-9._-]+"
                    + "|\\boscar_inv_[A-Za-z0-9._-]+"
                    + "|\\btskey-[A-Za-z0-9._-]+"
                    + "|\\bgh[pousr]_[A-Za-z0-9_]+"
                    + "|^\\s*(?:Bearer|Basic)\\s+\\S+)"
    );

    private static final Pattern INLINE_AUTH_HEADER_PATTERN = Pattern.compile(
            "(?i)\\b(Bearer|Basic)\\s+\\S+"
    );

    private static final Object SIEM_HOOK_LOCK = new Object();
    private static volatile java.util.function.Consumer<AuditRecord> siemForwarder = null;

    private static final Set<PosixFilePermission> FILE_MODE_0600 = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
    );

    private static final Set<PosixFilePermission> DIR_MODE_0700 = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
    );

    public record FieldChange(String field, String before, String after) {
    }

    public static final class AuditRecord {
        public String id;
        public String ts;
        public String actor;
        public String authMode;
        public String clientIp;
        public String category;
        public String action;
        public String targetType;
        public String targetId;
        public String targetName;
        public String outcome;
        public int httpStatus;
        public List<String> changedFields;
        public List<FieldChange> changes;
        public String summary;
    }

    public record QueryResult(
            List<AuditRecord> entries,
            int totalMatched,
            int totalScanned,
            long activeFileBytes,
            long totalDiskBytes,
            long maxTotalBytes,
            int rotatedFiles,
            boolean truncated
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("entries", entries);
            map.put("returned", entries.size());
            map.put("totalMatched", totalMatched);
            map.put("totalScanned", totalScanned);
            map.put("activeFileBytes", activeFileBytes);
            map.put("totalDiskBytes", totalDiskBytes);
            map.put("maxTotalBytes", maxTotalBytes);
            map.put("rotatedFiles", rotatedFiles);
            map.put("maxRotatedFiles", DEFAULT_MAX_ROTATED_FILES);
            map.put("appendOnly", true);
            map.put("truncated", truncated);
            return map;
        }
    }

    private final Path auditFile;
    private final long maxFileBytes;
    private final int maxRotatedFiles;
    private final Clock clock;

    public OscarSettingsAuditLog(Path auditFile) {
        this(auditFile, DEFAULT_MAX_FILE_BYTES, DEFAULT_MAX_ROTATED_FILES, Clock.systemUTC());
    }

    public OscarSettingsAuditLog(Path auditFile, long maxFileBytes, int maxRotatedFiles, Clock clock) {
        this.auditFile = Objects.requireNonNull(auditFile, "auditFile").toAbsolutePath().normalize();
        this.maxFileBytes = Math.max(4096L, maxFileBytes);
        this.maxRotatedFiles = Math.max(1, Math.min(10, maxRotatedFiles));
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public static Path defaultAuditFile() {
        Path stateDir = Path.of(System.getProperty("oscar.state.dir", ".")).toAbsolutePath().normalize();
        return stateDir.resolve(".moduledata").resolve(AUDIT_FILENAME);
    }

    public static void setSiemForwarder(java.util.function.Consumer<AuditRecord> forwarder) {
        synchronized (SIEM_HOOK_LOCK) {
            siemForwarder = forwarder;
        }
    }

    static void clearSiemForwarderIfMatches(java.util.function.Consumer<AuditRecord> expected) {
        synchronized (SIEM_HOOK_LOCK) {
            if (siemForwarder == expected) {
                siemForwarder = null;
            }
        }
    }

    static java.util.function.Consumer<AuditRecord> getSiemForwarderForTesting() {
        return siemForwarder;
    }

    public static OscarSettingsAuditLog defaultLog() {
        return new OscarSettingsAuditLog(defaultAuditFile());
    }

    public Path getAuditFile() {
        return auditFile;
    }

    public long getMaxTotalBytes() {
        return maxFileBytes * (1L + maxRotatedFiles);
    }

    /**
     * Records one administrative settings/lifecycle change safely to the bounded
     * append-only JSONL audit file. Never throws on I/O failures so operational
     * actions are never disrupted by logging errors.
     */
    public AuditRecord record(
            String actor,
            String authMode,
            String clientIp,
            String category,
            String action,
            String targetType,
            String targetId,
            String targetName,
            String outcome,
            int httpStatus,
            List<FieldChange> changes,
            String summary
    ) {
        AuditRecord rec = new AuditRecord();
        Instant now = clock.instant();
        rec.id = ID_TS.format(now) + "-" + randomHex(8);
        rec.ts = now.toString();
        rec.actor = cleanScalar(actor, 96, "unknown");
        rec.authMode = cleanScalar(authMode, 32, "session");
        rec.clientIp = cleanScalar(clientIp, 64, "");
        rec.category = cleanScalar(category, 40, "system");
        rec.action = cleanScalar(action, 48, "update");
        rec.targetType = cleanScalar(targetType, 64, "");
        rec.targetId = cleanScalar(targetId, 128, "");
        rec.targetName = sanitizeDisplayValue("targetName", targetName, 160);
        rec.outcome = cleanScalar(outcome, 24, httpStatus >= 200 && httpStatus < 400 ? "success" : "error");
        rec.httpStatus = httpStatus;

        List<FieldChange> safeChanges = sanitizeChanges(changes);
        if (!safeChanges.isEmpty()) {
            List<String> fieldNames = new ArrayList<>(safeChanges.size());
            for (FieldChange fc : safeChanges) {
                fieldNames.add(fc.field());
            }
            rec.changedFields = fieldNames;
            rec.changes = safeChanges;
        } else {
            rec.changedFields = List.of();
            rec.changes = List.of();
        }
        rec.summary = sanitizeDisplayValue("summary", summary, MAX_SUMMARY_CHARS);

        String line = serializeBoundedLine(rec);
        appendLineSafely(line);
        java.util.function.Consumer<AuditRecord> forwarder = siemForwarder;
        if (forwarder != null) {
            try {
                forwarder.accept(rec);
            } catch (Exception e) {
                LOG.debug("SIEM audit forwarder skipped record {}: {}", rec.id, e.getMessage());
            }
        }
        return rec;
    }

    /**
     * Convenience wrapper for recording a simple action without field diffs.
     */
    public AuditRecord recordSimple(
            String actor,
            String authMode,
            String clientIp,
            String category,
            String action,
            String targetType,
            String targetId,
            String targetName,
            int httpStatus,
            String summary
    ) {
        String outcome = httpStatus == 401 || httpStatus == 403 ? "denied"
                : (httpStatus >= 200 && httpStatus < 400 ? "success" : "error");
        return record(actor, authMode, clientIp, category, action, targetType, targetId, targetName,
                outcome, httpStatus, List.of(), summary);
    }

    /**
     * Queries the audit log newest-first across the active and rotated files.
     */
    public QueryResult query(
            int limit,
            int offset,
            String categoryFilter,
            String actorFilter,
            String actionFilter,
            String searchQuery
    ) {
        int clampedLimit = Math.max(1, Math.min(MAX_QUERY_LIMIT, limit <= 0 ? DEFAULT_QUERY_LIMIT : limit));
        int clampedOffset = Math.max(0, offset);
        String normCat = canonicalizeCategoryFilter(normalizeFilter(categoryFilter));
        String normActor = normalizeFilter(actorFilter);
        String normAction = normalizeFilter(actionFilter);
        String normQ = normalizeFilter(searchQuery);

        ReentrantLock lock = lockFor(auditFile);
        lock.lock();
        try {
            List<Path> orderedFiles = collectOrderedFilesLocked();
            long activeBytes = safeFileSize(auditFile);
            long totalDiskBytes = 0L;
            int rotatedCount = 0;
            for (Path p : orderedFiles) {
                long sz = safeFileSize(p);
                totalDiskBytes += sz;
                if (!p.equals(auditFile)) {
                    rotatedCount++;
                }
            }

            List<AuditRecord> page = new ArrayList<>(Math.min(clampedLimit, 128));
            int totalMatched = 0;
            int totalScanned = 0;

            for (Path file : orderedFiles) {
                List<String> lines = readLinesNewestFirst(file);
                for (String raw : lines) {
                    if (raw == null || raw.isBlank()) {
                        continue;
                    }
                    totalScanned++;
                    AuditRecord rec = parseRecord(raw);
                    if (rec == null) {
                        continue;
                    }
                    if (!matches(rec, normCat, normActor, normAction, normQ)) {
                        continue;
                    }
                    if (totalMatched >= clampedOffset && page.size() < clampedLimit) {
                        page.add(rec);
                    }
                    totalMatched++;
                }
            }

            boolean truncated = totalMatched > clampedOffset + page.size();
            return new QueryResult(
                    page,
                    totalMatched,
                    totalScanned,
                    activeBytes,
                    totalDiskBytes,
                    getMaxTotalBytes(),
                    rotatedCount,
                    truncated
            );
        } finally {
            lock.unlock();
        }
    }

    /**
     * Reads up to {@code maxBytes} of the most recent JSONL audit lines (in chronological
     * order) for inclusion in a Support Bundle archive.
     */
    public String readRecentForSupportBundle(int maxBytes) {
        int budget = Math.max(4096, Math.min(1024 * 1024, maxBytes <= 0 ? DEFAULT_SUPPORT_BUNDLE_MAX_BYTES : maxBytes));
        ReentrantLock lock = lockFor(auditFile);
        lock.lock();
        try {
            List<Path> orderedFiles = collectOrderedFilesLocked();
            Deque<String> collected = new ArrayDeque<>();
            int used = 0;
            outer:
            for (Path file : orderedFiles) {
                for (String line : readLinesNewestFirst(file)) {
                    if (line == null || line.isBlank()) {
                        continue;
                    }
                    int len = line.getBytes(StandardCharsets.UTF_8).length + 1;
                    if (used + len > budget) {
                        break outer;
                    }
                    collected.addFirst(line);
                    used += len;
                }
            }
            if (collected.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder(used + 16);
            for (String line : collected) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Computes a bounded, strictly redacted list of scalar/structural field diffs
     * between two configuration JSON snapshots.
     */
    public static List<FieldChange> computeJsonDiff(JsonObject before, JsonObject after) {
        if (before == null && after == null) {
            return List.of();
        }
        List<FieldChange> out = new ArrayList<>();
        diffObjects("", before != null ? before : new JsonObject(), after != null ? after : new JsonObject(), 0, out);
        return out;
    }

    /**
     * Formats query results as RFC 4180 CSV with strict spreadsheet formula neutralization.
     */
    public static String formatCsv(List<AuditRecord> entries) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("timestamp,id,actor,authMode,clientIp,category,action,targetType,targetId,targetName,outcome,httpStatus,changedFields,summary\n");
        if (entries != null) {
            for (AuditRecord r : entries) {
                if (r == null) {
                    continue;
                }
                String fields = (r.changedFields != null && !r.changedFields.isEmpty())
                        ? String.join("; ", r.changedFields)
                        : "";
                sb.append(csvCell(r.ts)).append(',')
                        .append(csvCell(r.id)).append(',')
                        .append(csvCell(r.actor)).append(',')
                        .append(csvCell(r.authMode)).append(',')
                        .append(csvCell(r.clientIp)).append(',')
                        .append(csvCell(r.category)).append(',')
                        .append(csvCell(r.action)).append(',')
                        .append(csvCell(r.targetType)).append(',')
                        .append(csvCell(r.targetId)).append(',')
                        .append(csvCell(r.targetName)).append(',')
                        .append(csvCell(r.outcome)).append(',')
                        .append(r.httpStatus).append(',')
                        .append(csvCell(fields)).append(',')
                        .append(csvCell(r.summary)).append('\n');
            }
        }
        return sb.toString();
    }

    public static boolean isSensitiveFieldPath(String fieldPath) {
        if (fieldPath == null || fieldPath.isBlank()) {
            return false;
        }
        return SENSITIVE_SEGMENT_PATTERN.matcher(fieldPath).find();
    }

    public static String sanitizeDisplayValue(String fieldPath, String value, int maxChars) {
        if (value == null) {
            return "";
        }
        if (isSensitiveFieldPath(fieldPath)) {
            return value.isEmpty() ? "" : REDACTED;
        }
        String cleaned = stripControlChars(value).trim();
        if (cleaned.isEmpty()) {
            return "";
        }
        if (SECRET_VALUE_PATTERN.matcher(cleaned).find()) {
            return REDACTED;
        }
        if (URI_USERINFO_PATTERN.matcher(cleaned).find()) {
            cleaned = URI_USERINFO_PATTERN.matcher(cleaned).replaceAll(match -> {
                String m = match.group();
                int idx = m.indexOf("://");
                return (idx > 0 ? m.substring(0, idx + 3) : "") + REDACTED + "@";
            });
        }
        if (cleaned.length() > maxChars) {
            return cleaned.substring(0, Math.max(0, maxChars - 3)) + "...";
        }
        return cleaned;
    }

    /**
     * Redacts inline secrets (OSCAR federation/mobile/invite tokens, PEM headers,
     * Authorization header tokens, GitHub/Tailscale tokens, and URI credentials)
     * in place while preserving surrounding operational context for SIEM emission.
     */
    static String redactInlineSecrets(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String redacted = SECRET_VALUE_PATTERN.matcher(value).replaceAll(REDACTED);
        redacted = INLINE_AUTH_HEADER_PATTERN.matcher(redacted).replaceAll("$1 " + REDACTED);
        if (URI_USERINFO_PATTERN.matcher(redacted).find()) {
            redacted = URI_USERINFO_PATTERN.matcher(redacted).replaceAll(match -> {
                String m = match.group();
                int idx = m.indexOf("://");
                return (idx > 0 ? m.substring(0, idx + 3) : "") + REDACTED + "@";
            });
        }
        return redacted;
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private static void diffObjects(String prefix, JsonObject before, JsonObject after, int depth, List<FieldChange> out) {
        if (depth > 6 || out.size() >= MAX_CHANGES_PER_EVENT) {
            return;
        }
        Set<String> keys = new LinkedHashSet<>();
        keys.addAll(before.keySet());
        keys.addAll(after.keySet());
        for (String key : keys) {
            if (out.size() >= MAX_CHANGES_PER_EVENT) {
                return;
            }
            if (IGNORED_DIFF_KEYS.contains(key)) {
                continue;
            }
            String path = prefix.isEmpty() ? key : prefix + "." + key;
            JsonElement bv = before.get(key);
            JsonElement av = after.get(key);
            if (Objects.equals(bv, av)) {
                continue;
            }
            if (isSensitiveFieldPath(path)) {
                String bMask = isNonEmptyJson(bv) ? REDACTED : "";
                String aMask = isNonEmptyJson(av) ? REDACTED : "";
                if (!bMask.equals(aMask) || !Objects.equals(bv, av)) {
                    out.add(new FieldChange(path, bMask.isEmpty() ? "(unset)" : REDACTED,
                            aMask.isEmpty() ? "(cleared)" : REDACTED));
                }
                continue;
            }
            if (bv != null && bv.isJsonObject() && av != null && av.isJsonObject()) {
                diffObjects(path, bv.getAsJsonObject(), av.getAsJsonObject(), depth + 1, out);
                continue;
            }
            String bStr = summarizeElement(path, bv);
            String aStr = summarizeElement(path, av);
            if (!Objects.equals(bStr, aStr) || bStr.contains(REDACTED) || aStr.contains(REDACTED)) {
                out.add(new FieldChange(path, bStr, aStr));
            }
        }
    }

    private static boolean isNonEmptyJson(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return false;
        }
        if (el.isJsonPrimitive()) {
            return !el.getAsString().isBlank();
        }
        if (el.isJsonArray()) {
            return !el.getAsJsonArray().isEmpty();
        }
        if (el.isJsonObject()) {
            return !el.getAsJsonObject().entrySet().isEmpty();
        }
        return false;
    }

    private static String summarizeElement(String path, JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return "";
        }
        if (el.isJsonPrimitive()) {
            JsonPrimitive p = el.getAsJsonPrimitive();
            return sanitizeDisplayValue(path, p.isString() ? p.getAsString() : p.toString(), MAX_VALUE_CHARS);
        }
        if (el.isJsonArray()) {
            int sz = el.getAsJsonArray().size();
            if (sz == 0) {
                return "[]";
            }
            // Show small primitive arrays cleanly (e.g., allowedViews, roles)
            if (sz <= 8) {
                List<String> items = new ArrayList<>(sz);
                boolean allPrim = true;
                for (JsonElement item : el.getAsJsonArray()) {
                    if (item != null && item.isJsonPrimitive()) {
                        items.add(sanitizeDisplayValue(path, item.getAsString(), 40));
                    } else {
                        allPrim = false;
                        break;
                    }
                }
                if (allPrim) {
                    return sanitizeDisplayValue(path, "[" + String.join(", ", items) + "]", MAX_VALUE_CHARS);
                }
            }
            return "[" + sz + " items]";
        }
        if (el.isJsonObject()) {
            return "{" + el.getAsJsonObject().size() + " fields}";
        }
        return "";
    }

    private static List<FieldChange> sanitizeChanges(List<FieldChange> changes) {
        if (changes == null || changes.isEmpty()) {
            return List.of();
        }
        List<FieldChange> out = new ArrayList<>(Math.min(changes.size(), MAX_CHANGES_PER_EVENT));
        for (FieldChange fc : changes) {
            if (fc == null || fc.field() == null || fc.field().isBlank()) {
                continue;
            }
            if (out.size() >= MAX_CHANGES_PER_EVENT) {
                break;
            }
            String field = cleanScalar(fc.field(), 120, "");
            if (field.isEmpty()) {
                continue;
            }
            String before = sanitizeDisplayValue(field, fc.before(), MAX_VALUE_CHARS);
            String after = sanitizeDisplayValue(field, fc.after(), MAX_VALUE_CHARS);
            out.add(new FieldChange(field, before, after));
        }
        return out;
    }

    private static String serializeBoundedLine(AuditRecord rec) {
        String json = COMPACT_GSON.toJson(rec);
        if (json.getBytes(StandardCharsets.UTF_8).length <= MAX_LINE_BYTES) {
            return json;
        }
        // Trim per-field diffs if a record ever nears the 8 KiB line cap while preserving changedFields
        if (rec.changes != null && !rec.changes.isEmpty()) {
            List<FieldChange> shrunk = new ArrayList<>(Math.min(rec.changes.size(), 8));
            for (int i = 0; i < Math.min(rec.changes.size(), 8); i++) {
                FieldChange fc = rec.changes.get(i);
                shrunk.add(new FieldChange(fc.field(), truncate(fc.before(), 48), truncate(fc.after(), 48)));
            }
            rec.changes = shrunk;
            json = COMPACT_GSON.toJson(rec);
            if (json.getBytes(StandardCharsets.UTF_8).length <= MAX_LINE_BYTES) {
                return json;
            }
        }
        rec.changes = List.of();
        rec.summary = truncate(rec.summary, 160);
        return COMPACT_GSON.toJson(rec);
    }

    private void appendLineSafely(String jsonLine) {
        ReentrantLock lock = lockFor(auditFile);
        lock.lock();
        try {
            Path parent = auditFile.getParent();
            if (parent != null) {
                if (Files.exists(parent, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(parent)) {
                    LOG.warn("Refusing to write admin settings audit log through symlinked directory: {}", parent);
                    return;
                }
                if (!Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(parent);
                    setPosixPermissionsQuietly(parent, DIR_MODE_0700);
                }
            }
            if (Files.exists(auditFile, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(auditFile)) {
                LOG.warn("Refusing to append admin settings audit log to symlink: {}", auditFile);
                return;
            }

            long lineBytes = jsonLine.getBytes(StandardCharsets.UTF_8).length + 1L;
            long existingBytes = safeFileSize(auditFile);
            if (existingBytes > 0L && existingBytes + lineBytes > maxFileBytes) {
                rotateLocked();
            }

            boolean created = !Files.exists(auditFile, LinkOption.NOFOLLOW_LINKS);
            try (BufferedWriter writer = Files.newBufferedWriter(
                    auditFile,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND,
                    StandardOpenOption.WRITE
            )) {
                writer.write(jsonLine);
                writer.write('\n');
            }
            if (created) {
                setPosixPermissionsQuietly(auditFile, FILE_MODE_0600);
            }
        } catch (IOException e) {
            LOG.warn("Failed to append OSCAR settings audit entry: {}", e.getMessage());
        } finally {
            lock.unlock();
        }
    }

    private void rotateLocked() throws IOException {
        Path oldest = rotatedPath(maxRotatedFiles);
        if (Files.exists(oldest, LinkOption.NOFOLLOW_LINKS)) {
            Files.deleteIfExists(oldest);
        }
        for (int i = maxRotatedFiles - 1; i >= 1; i--) {
            Path src = rotatedPath(i);
            Path dst = rotatedPath(i + 1);
            if (Files.exists(src, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(src)) {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
                setPosixPermissionsQuietly(dst, FILE_MODE_0600);
            }
        }
        if (Files.exists(auditFile, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(auditFile)) {
            Path first = rotatedPath(1);
            Files.move(auditFile, first, StandardCopyOption.REPLACE_EXISTING);
            setPosixPermissionsQuietly(first, FILE_MODE_0600);
        }
    }

    private Path rotatedPath(int index) {
        return auditFile.resolveSibling(auditFile.getFileName().toString() + "." + index);
    }

    private List<Path> collectOrderedFilesLocked() {
        List<Path> files = new ArrayList<>(1 + maxRotatedFiles);
        if (Files.isRegularFile(auditFile, LinkOption.NOFOLLOW_LINKS)) {
            files.add(auditFile);
        }
        for (int i = 1; i <= maxRotatedFiles; i++) {
            Path p = rotatedPath(i);
            if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                files.add(p);
            }
        }
        return files;
    }

    private static List<String> readLinesNewestFirst(Path file) {
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    lines.add(line);
                }
            }
        } catch (IOException e) {
            LOG.warn("Failed reading OSCAR settings audit file {}: {}", file.getFileName(), e.getMessage());
            return List.of();
        }
        Collections.reverse(lines);
        return lines;
    }

    private static AuditRecord parseRecord(String line) {
        try {
            JsonElement parsed = JsonParser.parseString(line);
            if (!parsed.isJsonObject()) {
                return null;
            }
            return COMPACT_GSON.fromJson(parsed, AuditRecord.class);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean matches(AuditRecord r, String cat, String actor, String action, String q) {
        if (cat != null && (r.category == null || !r.category.toLowerCase(Locale.ROOT).equals(cat))) {
            return false;
        }
        if (actor != null && (r.actor == null || !r.actor.toLowerCase(Locale.ROOT).contains(actor))) {
            return false;
        }
        if (action != null && (r.action == null || !r.action.toLowerCase(Locale.ROOT).contains(action))) {
            return false;
        }
        if (q != null) {
            StringBuilder hay = new StringBuilder(256);
            appendLower(hay, r.actor);
            appendLower(hay, r.category);
            appendLower(hay, r.action);
            appendLower(hay, r.targetType);
            appendLower(hay, r.targetId);
            appendLower(hay, r.targetName);
            appendLower(hay, r.outcome);
            appendLower(hay, r.summary);
            if (r.changedFields != null) {
                for (String f : r.changedFields) {
                    appendLower(hay, f);
                }
            }
            return hay.indexOf(q) >= 0;
        }
        return true;
    }

    private static void appendLower(StringBuilder sb, String s) {
        if (s != null && !s.isEmpty()) {
            sb.append(' ').append(s.toLowerCase(Locale.ROOT));
        }
    }

    private static String normalizeFilter(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim().toLowerCase(Locale.ROOT);
        return t.isEmpty() || "all".equals(t) ? null : t;
    }

    private static String canonicalizeCategoryFilter(String normalizedCategory) {
        if (normalizedCategory == null) {
            return null;
        }
        return switch (normalizedCategory) {
            case "users" -> "user";
            case "extensions" -> "extension";
            case "system_update" -> "update";
            case "federation" -> "token";
            default -> normalizedCategory;
        };
    }

    private static String csvCell(String raw) {
        String s = raw == null ? "" : stripControlChars(raw);
        if (!s.isEmpty()) {
            char first = s.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@') {
                s = "'" + s;
            }
        }
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    private static String cleanScalar(String raw, int maxChars, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String cleaned = stripControlChars(raw).trim();
        if (cleaned.isEmpty()) {
            return fallback;
        }
        return truncate(cleaned, maxChars);
    }

    private static String stripControlChars(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t') {
                sb.append(' ');
            } else if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String truncate(String s, int maxChars) {
        if (s == null || s.length() <= maxChars) {
            return s == null ? "" : s;
        }
        return s.substring(0, Math.max(0, maxChars - 3)) + "...";
    }

    private static long safeFileSize(Path path) {
        try {
            return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) ? Files.size(path) : 0L;
        } catch (IOException ignored) {
            return 0L;
        }
    }

    private static void setPosixPermissionsQuietly(Path path, Set<PosixFilePermission> perms) {
        try {
            Files.setPosixFilePermissions(path, perms);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystem (e.g., Windows host test)
        }
    }

    private static ReentrantLock lockFor(Path path) {
        return FILE_LOCKS.computeIfAbsent(path, ignored -> new ReentrantLock());
    }

    private static String randomHex(int chars) {
        byte[] bytes = new byte[(chars + 1) / 2];
        RNG.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.substring(0, chars);
    }
}
