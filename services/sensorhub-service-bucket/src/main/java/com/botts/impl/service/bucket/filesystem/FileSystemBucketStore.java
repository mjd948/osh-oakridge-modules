package com.botts.impl.service.bucket.filesystem;

import com.botts.api.service.bucket.IBucketStore;
import com.botts.impl.service.bucket.util.InvalidRequestException;
import com.botts.impl.service.bucket.util.UploadPolicy;
import org.sensorhub.api.datastore.DataStoreException;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Clock;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public class FileSystemBucketStore implements IBucketStore {

    /**
     * High-cardinality operational buckets whose flat root keys are automatically organized
     * into {@code YYYY/MM/} monthly subdirectories on write while remaining transparently
     * readable via bidirectional dual-read ({@code YYYY/MM/<name>} and legacy flat {@code <name>})
     * for zero-downtime upgrades ({@code ORNL/oscar#255}).
     */
    public static final Set<String> DATE_SHARDED_BUCKETS = Set.of("dailyfiles", "adjudication", "reports");

    /**
     * Maximum object count returned by legacy unpaginated {@link #listObjects(String)} /
     * {@link #listObjects(String, String)} calls so callers can never trigger an unbounded
     * full-bucket heap materialization.
     */
    public static final int MAX_UNBOUNDED_LIST_LIMIT = 10_000;

    /**
     * Hard traversal cap for {@link #getNumObjects(String)} so 10-year buckets cannot stall
     * callers on unbounded recursive directory crawls.
     */
    public static final long MAX_OBJECT_COUNT_SCAN = 100_000L;

    private static final Pattern YEAR_MONTH_PREFIX_PATTERN =
            Pattern.compile("^\\d{4}/(0[1-9]|1[0-2])/.+$");
    private static final Pattern EMBEDDED_ISO_DATE_PATTERN =
            Pattern.compile("(?:^|[^0-9])(\\d{4})-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])(?:$|[^0-9])");
    private static final Pattern YEAR_DIR_PATTERN = Pattern.compile("^\\d{4}$");
    private static final Pattern MONTH_DIR_PATTERN = Pattern.compile("^(0[1-9]|1[0-2])$");

    private static final Map<String, String> MIME_EXTENSION_MAP = Map.ofEntries(
            Map.entry("image/jpeg", ".jpg"),
            Map.entry("image/png", ".png"),
            Map.entry("image/gif", ".gif"),
            Map.entry("video/mp4", ".mp4"),
            Map.entry("application/vnd.apple.mpegurl", ".m3u8"),
            Map.entry("application/pdf", ".pdf"),
            Map.entry("text/plain", ".txt"),
            Map.entry("text/csv", ".csv"),
            Map.entry("application/json", ".json"),
            Map.entry("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", ".xlsx"),
            Map.entry("application/test", ".test")
    );
    private static final Set<PosixFilePermission> DIRECTORY_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
    );
    private static final Set<PosixFilePermission> FILE_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
    );
    private final Path rootDirectory;
    private final long maxFileSizeBytes;
    private final Clock clock;
    private volatile StorageHeadroomGuard storageHeadroomGuard;
    private final Set<Path> durableDirectoryEntries = ConcurrentHashMap.newKeySet();

    public FileSystemBucketStore(Path rootDirectory) throws IOException {
        this(rootDirectory, UploadPolicy.DEFAULT_MAX_FILE_SIZE_MB, Clock.systemUTC());
    }

    public FileSystemBucketStore(Path rootDirectory, long maxFileSizeMb) throws IOException {
        this(rootDirectory, maxFileSizeMb, Clock.systemUTC());
    }

    public FileSystemBucketStore(Path rootDirectory, long maxFileSizeMb, Clock clock) throws IOException {
        this.rootDirectory = Objects.requireNonNull(rootDirectory, "rootDirectory")
                .toAbsolutePath().normalize();
        this.maxFileSizeBytes = UploadPolicy.maxFileSizeBytes(maxFileSizeMb);
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.storageHeadroomGuard = new StorageHeadroomGuard(this.rootDirectory);
        if (!Files.exists(this.rootDirectory)) {
            createDirectories(this.rootDirectory);
        }
        setDirectoryPermissions(this.rootDirectory);
        forceDirectoryEntry(this.rootDirectory);
        durableDirectoryEntries.add(this.rootDirectory);
    }

    public StorageHeadroomGuard getStorageHeadroomGuard() {
        return storageHeadroomGuard;
    }

    public void setStorageHeadroomGuard(StorageHeadroomGuard storageHeadroomGuard) {
        this.storageHeadroomGuard = Objects.requireNonNull(storageHeadroomGuard, "storageHeadroomGuard");
    }

    public static boolean isDateShardedBucket(String bucketName) {
        return bucketName != null && DATE_SHARDED_BUCKETS.contains(bucketName.toLowerCase(Locale.ROOT));
    }

    static boolean isAutoShardableFlatKey(String normalizedKey) {
        return normalizedKey != null
                && !normalizedKey.isBlank()
                && !normalizedKey.startsWith(".")
                && normalizedKey.indexOf('/') < 0
                && normalizedKey.indexOf('\\') < 0;
    }

    static String stripYearMonthPrefixOrNull(String normalizedKey) {
        if (normalizedKey == null || !YEAR_MONTH_PREFIX_PATTERN.matcher(normalizedKey).matches()) {
            return null;
        }
        String rest = normalizedKey.substring(8);
        return (!rest.isEmpty() && rest.indexOf('/') < 0) ? rest : null;
    }

    static String extractEmbeddedYearMonth(String key) {
        if (key == null || key.isEmpty()) {
            return null;
        }
        Matcher matcher = EMBEDDED_ISO_DATE_PATTERN.matcher(key);
        String matched = null;
        while (matcher.find()) {
            matched = matcher.group(1) + "/" + matcher.group(2);
        }
        return matched;
    }

    private String currentYearMonthPrefix() {
        YearMonth ym = YearMonth.now(clock);
        return String.format(Locale.ROOT, "%04d/%02d", ym.getYear(), ym.getMonthValue());
    }

    String resolveShardedWriteKey(String bucketName, String key) {
        if (key == null) {
            return null;
        }
        String normalized = key.replace('\\', '/');
        if (!isDateShardedBucket(bucketName) || !isAutoShardableFlatKey(normalized)) {
            return normalized;
        }
        String embedded = extractEmbeddedYearMonth(normalized);
        String ymPrefix = embedded != null ? embedded : currentYearMonthPrefix();
        return ymPrefix + "/" + normalized;
    }

    private Path getBucketPath(String bucketName) {
        if (bucketName == null || bucketName.isBlank()
                || bucketName.equals(".") || bucketName.equals("..")
                || bucketName.indexOf('/') >= 0 || bucketName.indexOf('\\') >= 0
                || bucketName.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Bucket name must be one non-empty path component");
        }

        Path component = Path.of(bucketName);
        if (component.isAbsolute() || component.getRoot() != null || component.getNameCount() != 1)
            throw new IllegalArgumentException("Bucket name must be one relative path component");
        Path resolved = rootDirectory.resolve(component).normalize();
        if (!resolved.startsWith(rootDirectory) || !rootDirectory.equals(resolved.getParent()))
            throw new IllegalArgumentException("Bucket name must stay within the bucket root");
        return resolved;
    }

    private Path requireConfinedBucketDirectory(String bucketName) throws IOException {
        Path bucketPath = getBucketPath(bucketName);
        if (Files.isSymbolicLink(bucketPath)
                || !Files.isDirectory(bucketPath, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Bucket is not a regular directory: " + bucketName);
        }
        Path realRoot = rootDirectory.toRealPath();
        Path realBucket = bucketPath.toRealPath();
        if (!realRoot.equals(realBucket.getParent()))
            throw new IOException("Bucket escapes the configured root: " + bucketName);
        if (!durableDirectoryEntries.contains(realBucket)) {
            forceDirectory(realBucket.getParent());
            durableDirectoryEntries.add(realBucket);
        }
        return realBucket;
    }

    private Path resolveStoreRelativePath(String relativePath) {
        if (relativePath == null || relativePath.isBlank()
                || relativePath.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Relative object path is required");
        }
        Path relative = Path.of(relativePath.replace('\\', '/'));
        if (relative.isAbsolute() || relative.getRoot() != null)
            throw new IllegalArgumentException("Object path must be relative to the bucket root");
        for (Path component : relative) {
            if (component.toString().equals(".."))
                throw new IllegalArgumentException("Object path must stay within the bucket root");
        }
        Path resolved = rootDirectory.resolve(relative).normalize();
        if (!resolved.startsWith(rootDirectory))
            throw new IllegalArgumentException("Object path must stay within the bucket root");
        return resolved;
    }

    private void createDirectories(Path directory) throws IOException {
        Path normalized = directory.toAbsolutePath().normalize();
        List<Path> missing = new java.util.ArrayList<>();
        Path existing = normalized;
        while (existing != null && Files.notExists(existing, LinkOption.NOFOLLOW_LINKS)) {
            missing.add(existing);
            existing = existing.getParent();
        }
        if (existing == null || !Files.isDirectory(existing, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(existing))
            throw new IOException("Bucket root has no regular existing ancestor: " + normalized);
        if (existing.getParent() != null)
            forceDirectory(existing.getParent());
        for (int index = missing.size() - 1; index >= 0; index--) {
            Path component = missing.get(index);
            Files.createDirectory(component);
            setDirectoryPermissions(component);
            forceDirectory(component.getParent());
            durableDirectoryEntries.add(component);
        }
    }

    private void createObjectParentDirectories(Path bucketPath, Path parent) throws IOException {
        createObjectParentDirectoriesDurably(bucketPath, parent, durableDirectoryEntries,
                FileSystemBucketStore::forceDirectory);
        setDirectoryPermissions(bucketPath);
        Path current = bucketPath;
        Path relativeParent = bucketPath.relativize(parent);
        for (Path segment : relativeParent) {
            current = current.resolve(segment);
            setDirectoryPermissions(current);
        }
    }

    static void createObjectParentDirectoriesDurably(Path bucketPath, Path parent,
                                                      Set<Path> durableEntries,
                                                      DirectoryForcer directoryForcer)
            throws IOException {
        Objects.requireNonNull(durableEntries, "durableEntries");
        Objects.requireNonNull(directoryForcer, "directoryForcer");
        Path root = bucketPath.toAbsolutePath().normalize();
        Path target = parent.toAbsolutePath().normalize();
        if (!target.startsWith(root))
            throw new IOException("Object parent escapes the bucket root: " + target);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(root))
            throw new IOException("Bucket root is linked or not a directory: " + root);

        Path current = root;
        for (Path component : root.relativize(target)) {
            current = current.resolve(component);
            boolean created = false;
            try {
                Files.createDirectory(current);
                created = true;
            } catch (FileAlreadyExistsException ignored) {
                // Validate a concurrent or pre-existing directory below before trusting it.
            }
            if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(current))
                throw new IOException("Object parent is linked or not a directory: " + current);
            if (created || !durableEntries.contains(current)) {
                directoryForcer.force(current.getParent());
                durableEntries.add(current);
            }
        }
    }

    private void forceDirectoryEntry(Path directory) throws IOException {
        if (directory.getParent() != null)
            forceDirectory(directory.getParent());
    }

    private static void forceDirectory(Path directory) throws IOException {
        if (directory == null)
            return;
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (UnsupportedOperationException e) {
            // Directory fsync is unavailable on some supported filesystem/JDK combinations.
        } catch (IOException e) {
            if (!(isWindows() && e instanceof AccessDeniedException))
                throw e;
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
                .startsWith("windows");
    }

    @FunctionalInterface
    interface DirectoryForcer {
        void force(Path directory) throws IOException;
    }

    private void setDirectoryPermissions(Path directory) throws IOException {
        setPermissions(directory, DIRECTORY_PERMISSIONS);
    }

    private void setFilePermissions(Path file) throws IOException {
        setPermissions(file, FILE_PERMISSIONS);
    }

    private void setPermissions(Path path, Set<PosixFilePermission> permissions) throws IOException {
        if (Files.getFileStore(path).supportsFileAttributeView("posix"))
            Files.setPosixFilePermissions(path, permissions);
        else if (!Files.isDirectory(path))
            path.toFile().setExecutable(false, false);
    }

    private Path resolveObjectPath(String bucketName, String key) throws DataStoreException {
        try {
            UploadPolicy.validateObjectKey(key);
            Path realBucketPath = requireConfinedBucketDirectory(bucketName);
            return resolveObjectPathInBucket(realBucketPath, key);
        } catch (IOException | IllegalArgumentException e) {
            throw new DataStoreException("Invalid object key: " + key, e);
        }
    }

    private static Path resolveObjectPathInBucket(Path realBucketPath, String key) throws DataStoreException {
        Path resolved = realBucketPath.resolve(key.replace('\\', '/')).normalize();
        if (!resolved.startsWith(realBucketPath))
            throw new DataStoreException("Object key must stay within the bucket");

        Path parent = resolved.getParent();
        if (parent != null) {
            Path current = realBucketPath;
            Path relativeParent = realBucketPath.relativize(parent);
            for (Path segment : relativeParent) {
                current = current.resolve(segment);
                if (Files.isSymbolicLink(current))
                    throw new DataStoreException("Object path contains a symbolic link");
            }
        }
        if (Files.isSymbolicLink(resolved))
            throw new DataStoreException("Object path is a symbolic link");
        return resolved;
    }

    private static boolean isRegularNonSymlinkFile(Path path) {
        return path != null
                && !Files.isSymbolicLink(path)
                && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Resolves an existing regular non-symlink object inside {@code bucketName}, applying
     * bidirectional {@code YYYY/MM/} dual-read fallback for {@link #DATE_SHARDED_BUCKETS}
     * without crawling flat directories.
     *
     * @return the confined {@link Path} if the object exists, or {@code null} if not found.
     */
    private Path resolveExistingObjectPath(String bucketName, String key) throws DataStoreException {
        if (isPartialObjectKey(key)) {
            return null;
        }
        try {
            UploadPolicy.validateObjectKey(key);
            Path realBucketPath = requireConfinedBucketDirectory(bucketName);
            String normalized = key.replace('\\', '/');

            Path exact = resolveObjectPathInBucket(realBucketPath, normalized);
            if (isRegularNonSymlinkFile(exact)) {
                return exact;
            }
            if (!isDateShardedBucket(bucketName)) {
                return null;
            }

            // Direction 1: caller asked for YYYY/MM/<flat> -> fall back to legacy flat <flat>
            String legacyFlat = stripYearMonthPrefixOrNull(normalized);
            if (legacyFlat != null) {
                Path legacyPath = resolveObjectPathInBucket(realBucketPath, legacyFlat);
                return isRegularNonSymlinkFile(legacyPath) ? legacyPath : null;
            }

            // Direction 2: caller asked for flat <name> -> probe YYYY/MM/<name>
            if (!isAutoShardableFlatKey(normalized)) {
                return null;
            }

            String embeddedYm = extractEmbeddedYearMonth(normalized);
            if (embeddedYm != null) {
                Path candidate = resolveObjectPathInBucket(realBucketPath, embeddedYm + "/" + normalized);
                if (isRegularNonSymlinkFile(candidate)) {
                    return candidate;
                }
            }

            String currentYm = currentYearMonthPrefix();
            if (!currentYm.equals(embeddedYm)) {
                Path candidate = resolveObjectPathInBucket(realBucketPath, currentYm + "/" + normalized);
                if (isRegularNonSymlinkFile(candidate)) {
                    return candidate;
                }
            }

            return probeDateShardedDirectoriesForFlatKey(realBucketPath, normalized, embeddedYm, currentYm);
        } catch (IOException | IllegalArgumentException e) {
            throw new DataStoreException("Invalid object key: " + key, e);
        }
    }

    private static Path probeDateShardedDirectoriesForFlatKey(
            Path realBucketPath,
            String flatKey,
            String alreadyCheckedYm1,
            String alreadyCheckedYm2) throws IOException {
        List<String> years = new ArrayList<>();
        try (DirectoryStream<Path> yearStream = Files.newDirectoryStream(realBucketPath)) {
            for (Path entry : yearStream) {
                String name = entry.getFileName().toString();
                if (YEAR_DIR_PATTERN.matcher(name).matches()
                        && !Files.isSymbolicLink(entry)
                        && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                    years.add(name);
                }
            }
        } catch (NoSuchFileException ignored) {
            return null;
        }
        years.sort(Comparator.reverseOrder());

        for (String year : years) {
            Path yearDir = realBucketPath.resolve(year);
            if (Files.isSymbolicLink(yearDir) || !Files.isDirectory(yearDir, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            List<String> months = new ArrayList<>();
            try (DirectoryStream<Path> monthStream = Files.newDirectoryStream(yearDir)) {
                for (Path entry : monthStream) {
                    String name = entry.getFileName().toString();
                    if (MONTH_DIR_PATTERN.matcher(name).matches()
                            && !Files.isSymbolicLink(entry)
                            && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                        months.add(name);
                    }
                }
            } catch (NoSuchFileException ignored) {
                continue;
            }
            months.sort(Comparator.reverseOrder());

            for (String month : months) {
                String ym = year + "/" + month;
                if (ym.equals(alreadyCheckedYm1) || ym.equals(alreadyCheckedYm2)) {
                    continue;
                }
                Path monthDir = yearDir.resolve(month);
                if (Files.isSymbolicLink(monthDir) || !Files.isDirectory(monthDir, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                Path candidate = monthDir.resolve(flatKey).normalize();
                if (!candidate.startsWith(realBucketPath)) {
                    continue;
                }
                if (isRegularNonSymlinkFile(candidate)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    @Override
    public boolean bucketExists(String bucketName) {
        try {
            requireConfinedBucketDirectory(bucketName);
            return true;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    @Override
    public void createBucket(String bucketName) throws DataStoreException {
        try {
            Path path = getBucketPath(bucketName);
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                requireConfinedBucketDirectory(bucketName);
            } else {
                Files.createDirectory(path);
                requireConfinedBucketDirectory(bucketName);
                setDirectoryPermissions(path);
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new DataStoreException(FAILED_CREATE_BUCKET + bucketName, e);
        }
    }

    @Override
    public void deleteBucket(String bucketName) throws DataStoreException {
        try {
            Path path = getBucketPath(bucketName);
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                Path realBucketPath = requireConfinedBucketDirectory(bucketName);
                Files.walkFileTree(realBucketPath, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE,
                        new SimpleFileVisitor<>() {
                            @Override
                            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                                Files.deleteIfExists(file);
                                return FileVisitResult.CONTINUE;
                            }

                            @Override
                            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                                if (exc != null) {
                                    throw exc;
                                }
                                Files.deleteIfExists(dir);
                                return FileVisitResult.CONTINUE;
                            }
                        });
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new DataStoreException(FAILED_DELETE_BUCKET + bucketName, e);
        }
    }

    @Override
    public List<String> listBuckets() throws DataStoreException {
        try (Stream<Path> stream = Files.list(rootDirectory)) {
            return stream
                    .filter(Files::isDirectory)
                    .map(p -> p.getFileName().toString())
                    .toList();
        } catch (IOException e) {
            throw new DataStoreException(FAILED_LIST_BUCKETS, e);
        }
    }

    @Override
    public long getNumBuckets() {
        try (Stream<Path> stream = Files.list(rootDirectory)) {
            return stream
                    .filter(Files::isDirectory)
                    .count();
        } catch (IOException e) {
            return -1;
        }
    }

    @Override
    public boolean objectExists(String bucketName, String objectName) {
        if (isPartialObjectKey(objectName))
            return false;
        try {
            return resolveExistingObjectPath(bucketName, objectName) != null;
        } catch (DataStoreException e) {
            return false;
        }
    }

    @Override
    public boolean objectExists(String relativePath) {
        if (isPartialObjectKey(relativePath))
            return false;
        if (relativePath == null || relativePath.isBlank())
            return false;
        String normalized = relativePath.replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        int slashIdx = normalized.indexOf('/');
        if (slashIdx > 0 && slashIdx < normalized.length() - 1) {
            String bucketName = normalized.substring(0, slashIdx);
            String objectKey = normalized.substring(slashIdx + 1);
            if (objectExists(bucketName, objectKey)) {
                return true;
            }
        }
        try {
            Path path = resolveStoreRelativePath(relativePath);
            return isRegularNonSymlinkFile(path) && path.toRealPath().startsWith(rootDirectory.toRealPath());
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    @Override
    public String createObject(String bucketName, InputStream data, Map<String, String> metadata) throws DataStoreException {
        try {
            UploadPolicy.validateMetadata(metadata);
        } catch (InvalidRequestException e) {
            throw new DataStoreException("Upload is not allowed", e);
        }

        String uuid = UUID.randomUUID().toString();

        var contentType = metadata != null ? metadata.get("Content-Type") : null;
        if (contentType != null) {
            String ext = MIME_EXTENSION_MAP.get(contentType);
            if (ext != null)
                uuid += ext;
        }

        String effectiveKey = isDateShardedBucket(bucketName)
                ? currentYearMonthPrefix() + "/" + uuid
                : uuid;

        putObject(bucketName, effectiveKey, data, metadata);

        return effectiveKey;
    }

    @Override
    public void putObject(String bucketName, String key, InputStream data, Map<String, String> metadata) throws DataStoreException {
        Path tmp = null;
        try {
            storageHeadroomGuard.checkUploadHeadroom(bucketName, 0L);
            UploadPolicy.validateUpload(key, metadata);
            Path path = getBucketPath(bucketName);
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS))
                throw new DataStoreException(BUCKET_NOT_FOUND, new IllegalArgumentException());
            Path bucketPath = requireConfinedBucketDirectory(bucketName);
            String normalizedKey = key.replace('\\', '/');
            String effectiveKey = resolveShardedWriteKey(bucketName, normalizedKey);
            Path resolved = resolveObjectPathInBucket(bucketPath, effectiveKey);
            // Create parent directories if they don't exist (for nested keys like "subdir/file.txt" or "YYYY/MM/file.csv")
            Path parent = resolved.getParent();
            if (parent != null)
                createObjectParentDirectories(bucketPath, parent);
            // Write into an exclusive sibling .partial-put- temp file (hidden by isPartialObjectKey)
            // and atomically move into place so concurrent uploads of identical filenames never race
            // on Files.copy(..., REPLACE_EXISTING) unlink+CREATE_NEW or delete a concurrent winner.
            Path tempParent = parent != null ? parent : bucketPath;
            tmp = Files.createTempFile(tempParent, ".partial-put-", ".tmp");
            try (InputStream limited = new LimitedInputStream(data);
                 OutputStream out = Files.newOutputStream(tmp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                limited.transferTo(out);
            }
            setFilePermissions(tmp);
            try {
                Files.move(tmp, resolved, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, resolved, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
            if (!effectiveKey.equals(normalizedKey)) {
                Path legacyFlat = resolveObjectPathInBucket(bucketPath, normalizedKey);
                try {
                    if (isRegularNonSymlinkFile(legacyFlat)) {
                        Files.deleteIfExists(legacyFlat);
                    }
                } catch (IOException ignored) {
                    // Concurrent writer may have already cleaned up the legacy flat file.
                }
            }
        } catch (IOException e) {
            throw new DataStoreException(FAILED_PUT_OBJECT + bucketName, e);
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {}
            }
        }
    }

    @Override
    public OutputStream putObject(String bucketName, String key, Map<String, String> metadata) throws DataStoreException {
        Path path = getBucketPath(bucketName);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS))
            throw new DataStoreException(BUCKET_NOT_FOUND, new IllegalArgumentException());
        try {
            storageHeadroomGuard.checkUploadHeadroom(bucketName, 0L);
            UploadPolicy.validateUpload(key, metadata);
            Path bucketPath = requireConfinedBucketDirectory(bucketName);
            String normalizedKey = key.replace('\\', '/');
            String effectiveKey = resolveShardedWriteKey(bucketName, normalizedKey);
            var filePath = resolveObjectPathInBucket(bucketPath, effectiveKey);
            createObjectParentDirectories(bucketPath, filePath.getParent());
            Path staleLegacyFlat = null;
            if (!effectiveKey.equals(normalizedKey)) {
                Path candidateLegacy = resolveObjectPathInBucket(bucketPath, normalizedKey);
                if (isRegularNonSymlinkFile(candidateLegacy)) {
                    staleLegacyFlat = candidateLegacy;
                }
            }
            // Files.newOutputStream atomically creates a missing object and truncates an existing
            // one. Avoid a check-then-create sequence here because concurrent writers could both
            // observe a missing object and one would fail with FileAlreadyExistsException.
            var outputStream = Files.newOutputStream(filePath);
            try {
                setFilePermissions(filePath);
                return new LimitedOutputStream(outputStream, filePath, 0, true, staleLegacyFlat);
            } catch (IOException e) {
                outputStream.close();
                throw e;
            }
        } catch (IOException e) {
            throw new DataStoreException(FAILED_PUT_OBJECT + bucketName, e);
        }
    }

    @Override
    public OutputStream appendObject(String bucketName, String key, Map<String, String> metadata) throws DataStoreException {
        Path path = getBucketPath(bucketName);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS))
            throw new DataStoreException(BUCKET_NOT_FOUND, new IllegalArgumentException());
        try {
            UploadPolicy.validateUpload(key, metadata);
            Path bucketPath = requireConfinedBucketDirectory(bucketName);
            String normalizedKey = key.replace('\\', '/');
            Path exactPath = resolveObjectPathInBucket(bucketPath, normalizedKey);
            Path filePath;
            if (isRegularNonSymlinkFile(exactPath)) {
                // Keep appending in-place to an existing legacy flat file so an active day is never split.
                filePath = exactPath;
            } else {
                String effectiveKey = resolveShardedWriteKey(bucketName, normalizedKey);
                filePath = resolveObjectPathInBucket(bucketPath, effectiveKey);
            }
            if (!Files.exists(filePath, LinkOption.NOFOLLOW_LINKS)) {
                createObjectParentDirectories(bucketPath, filePath.getParent());
                Files.createFile(filePath);
            }
            setFilePermissions(filePath);
            long existingBytes = Files.size(filePath);
            // Never delete on overflow: an appended object (e.g. a daily log) may hold data from earlier writers
            return new LimitedOutputStream(
                    Files.newOutputStream(filePath, StandardOpenOption.CREATE, StandardOpenOption.APPEND),
                    filePath, existingBytes, false, null);
        } catch (IOException e) {
            throw new DataStoreException(FAILED_PUT_OBJECT + bucketName, e);
        }
    }

    @Override
    public InputStream getObject(String bucketName, String key) throws DataStoreException {
        if (isPartialObjectKey(key))
            throw new DataStoreException(OBJECT_NOT_FOUND + bucketName);
        try {
            Path file = resolveExistingObjectPath(bucketName, key);
            if (file == null)
                throw new DataStoreException(OBJECT_NOT_FOUND + bucketName, new IllegalArgumentException());
            return Files.newInputStream(file);
        } catch (IOException e) {
            throw new DataStoreException(FAILED_GET_OBJECT + bucketName, e);
        }
    }

    @Override
    public long getObjectSize(String bucketName, String key) throws DataStoreException {
        if (isPartialObjectKey(key))
            throw new DataStoreException(OBJECT_NOT_FOUND + bucketName);
        Path file = resolveExistingObjectPath(bucketName, key);
        if (file == null)
            throw new DataStoreException(OBJECT_NOT_FOUND + bucketName, new IllegalArgumentException());
        if (!file.toFile().isFile())
            throw new DataStoreException("Object is not readable");
        return file.toFile().length();
    }

    @Override
    public String getObjectMimeType(String bucketName, String key) throws DataStoreException {
        if (isPartialObjectKey(key))
            throw new DataStoreException(OBJECT_NOT_FOUND + bucketName);
        Path path = resolveExistingObjectPath(bucketName, key);
        if (path == null)
            throw new DataStoreException(OBJECT_NOT_FOUND + bucketName, new IllegalArgumentException());

        try {
            String lowerKey = key.toLowerCase(Locale.ROOT);
            if (lowerKey.endsWith(".xlsx"))
                return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            if (lowerKey.endsWith(".m3u8"))
                return "application/vnd.apple.mpegurl";

            String mimeType = Files.probeContentType(path);
            if (mimeType != null)
                return mimeType;

            for (Map.Entry<String, String> entry : MIME_EXTENSION_MAP.entrySet()) {
                String mime = entry.getKey();
                String extension = entry.getValue();
                if (lowerKey.endsWith(extension))
                    return mime;
            }

            return "application/octet-stream";
        } catch (IOException e) {
            throw new DataStoreException("Unable to resolve mime type", e);
        }
    }

    @Override
    public void deleteObject(String bucketName, String key) throws DataStoreException {
        try {
            Path exact = resolveObjectPath(bucketName, key);
            boolean deletedExact = Files.deleteIfExists(exact);
            if (isDateShardedBucket(bucketName)) {
                Path fallback = resolveExistingObjectPath(bucketName, key);
                if (fallback != null && (!deletedExact || !fallback.equals(exact))) {
                    Files.deleteIfExists(fallback);
                }
            }
        } catch (IOException e) {
            throw new DataStoreException(FAILED_DELETE_OBJECT + bucketName, e);
        }
    }

    @Override
    public List<String> listObjects(String bucketName) throws DataStoreException {
        return listObjectsPage(bucketName, "", "", "", MAX_UNBOUNDED_LIST_LIMIT).keys();
    }

    @Override
    public List<String> listObjects(String bucketName, String keyPrefix) throws DataStoreException {
        return listObjects(bucketName, keyPrefix, "", MAX_UNBOUNDED_LIST_LIMIT);
    }

    @Override
    public List<String> listObjects(String bucketName, String keyPrefix, String keySuffix, int limit)
            throws DataStoreException {
        if (limit < 1)
            throw new IllegalArgumentException("Object listing limit must be positive");
        try {
            Path bucketPath = getBucketPath(bucketName);
            if (!Files.exists(bucketPath, LinkOption.NOFOLLOW_LINKS))
                throw new DataStoreException(BUCKET_NOT_FOUND, new IllegalArgumentException());
            Path realBucketPath = requireConfinedBucketDirectory(bucketName);

            String normalizedPrefix = keyPrefix == null ? "" : keyPrefix.replace('\\', '/');
            while (normalizedPrefix.endsWith("/"))
                normalizedPrefix = normalizedPrefix.substring(0, normalizedPrefix.length() - 1);
            String normalizedSuffix = keySuffix == null ? "" : keySuffix.replace('\\', '/');
            if (normalizedPrefix.isEmpty()) {
                return listObjectsPage(bucketName, "", normalizedSuffix, "", limit).keys();
            }

            Path prefixPath = resolveObjectPathInBucket(realBucketPath, normalizedPrefix);
            if (!Files.exists(prefixPath, LinkOption.NOFOLLOW_LINKS)) {
                Path dualReadFile = resolveExistingObjectPath(bucketName, normalizedPrefix);
                if (dualReadFile != null && normalizedPrefix.endsWith(normalizedSuffix)) {
                    return List.of(realBucketPath.relativize(dualReadFile).toString().replace('\\', '/'));
                }
                return List.of();
            }
            if (Files.isSymbolicLink(prefixPath)) {
                return List.of();
            }
            if (!Files.isDirectory(prefixPath, LinkOption.NOFOLLOW_LINKS)) {
                if (!objectExists(bucketName, normalizedPrefix)
                        || !normalizedPrefix.endsWith(normalizedSuffix))
                    return List.of();
                return List.of(normalizedPrefix);
            }

            return listObjectsPage(bucketName, normalizedPrefix + "/", normalizedSuffix, "", limit).keys();
        } catch (IOException e) {
            throw new DataStoreException(FAILED_LIST_OBJECTS + bucketName, e);
        }
    }

    private record WalkEntry(Path path, String relKey, String sortKey, boolean directory) {}

    @Override
    public ObjectListingPage listObjectsPage(String bucketName, String keyPrefix, String keySuffix,
                                             String afterCursor, int limit) throws DataStoreException {
        if (limit < 1)
            throw new IllegalArgumentException("Object listing limit must be positive");
        try {
            Path bucketPath = getBucketPath(bucketName);
            if (!Files.exists(bucketPath, LinkOption.NOFOLLOW_LINKS))
                throw new DataStoreException(BUCKET_NOT_FOUND, new IllegalArgumentException());
            Path realBucketPath = requireConfinedBucketDirectory(bucketName);

            String normalizedPrefix = normalizeListingPrefix(keyPrefix);
            String normalizedSuffix = keySuffix == null ? "" : keySuffix.replace('\\', '/');
            String normalizedCursor = afterCursor == null ? "" : afterCursor.replace('\\', '/');

            String startDirRel = "";
            int lastSlash = normalizedPrefix.lastIndexOf('/');
            if (lastSlash > 0) {
                startDirRel = normalizedPrefix.substring(0, lastSlash);
            }
            Path startDir = resolveConfinedListingDirectory(realBucketPath, startDirRel);
            if (startDir == null) {
                return new ObjectListingPage(List.of(), false, null);
            }

            int collectCap = limit == Integer.MAX_VALUE ? Integer.MAX_VALUE : limit + 1;
            List<String> collected = new ArrayList<>(Math.min(collectCap, 1024));
            walkLexicographicalPage(
                    startDir, startDirRel, normalizedPrefix, normalizedSuffix, normalizedCursor, collectCap, collected);

            boolean truncated = collected.size() > limit;
            List<String> pageKeys = truncated
                    ? List.copyOf(collected.subList(0, limit))
                    : List.copyOf(collected);
            String nextCursor = truncated && !pageKeys.isEmpty()
                    ? pageKeys.get(pageKeys.size() - 1)
                    : null;
            return new ObjectListingPage(pageKeys, truncated, nextCursor);
        } catch (IllegalArgumentException e) {
            throw new DataStoreException("Invalid listing prefix: " + keyPrefix, e);
        } catch (IOException e) {
            throw new DataStoreException(FAILED_LIST_OBJECTS + bucketName, e);
        }
    }

    @Override
    public List<String> listSubPrefixes(String bucketName, String keyPrefix) throws DataStoreException {
        try {
            Path bucketPath = getBucketPath(bucketName);
            if (!Files.exists(bucketPath, LinkOption.NOFOLLOW_LINKS))
                throw new DataStoreException(BUCKET_NOT_FOUND, new IllegalArgumentException());
            Path realBucketPath = requireConfinedBucketDirectory(bucketName);

            String normalizedPrefix = normalizeListingPrefix(keyPrefix);
            while (normalizedPrefix.endsWith("/")) {
                normalizedPrefix = normalizedPrefix.substring(0, normalizedPrefix.length() - 1);
            }
            Path dir = resolveConfinedListingDirectory(realBucketPath, normalizedPrefix);
            if (dir == null) {
                return List.of();
            }

            List<String> subPrefixes = new ArrayList<>();
            try (Stream<Path> children = Files.list(dir)) {
                for (Path child : (Iterable<Path>) children::iterator) {
                    if (Files.isSymbolicLink(child) || !Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    String name = child.getFileName().toString();
                    String rel = normalizedPrefix.isEmpty() ? name : (normalizedPrefix + "/" + name);
                    subPrefixes.add(rel + "/");
                }
            }
            subPrefixes.sort(Comparator.naturalOrder());
            return List.copyOf(subPrefixes);
        } catch (IllegalArgumentException e) {
            throw new DataStoreException("Invalid listing prefix: " + keyPrefix, e);
        } catch (IOException e) {
            throw new DataStoreException(FAILED_LIST_OBJECTS + bucketName, e);
        }
    }

    private static String normalizeListingPrefix(String rawPrefix) {
        if (rawPrefix == null || rawPrefix.isEmpty()) {
            return "";
        }
        if (rawPrefix.indexOf('\0') >= 0 || rawPrefix.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Listing prefix contains illegal control characters");
        }
        String norm = rawPrefix.replace('\\', '/');
        if (norm.startsWith("/")) {
            throw new IllegalArgumentException("Listing prefix must be relative to the bucket root");
        }
        for (String seg : norm.split("/")) {
            if ("..".equals(seg) || ".".equals(seg)) {
                throw new IllegalArgumentException("Listing prefix must not contain path traversal segments");
            }
        }
        return norm;
    }

    private static Path resolveConfinedListingDirectory(Path realBucketPath, String relativeDir) throws IOException {
        if (relativeDir == null || relativeDir.isEmpty()) {
            return realBucketPath;
        }
        Path current = realBucketPath;
        for (String segment : relativeDir.split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            current = current.resolve(segment);
            if (!current.normalize().startsWith(realBucketPath)) {
                throw new IllegalArgumentException("Listing directory escapes bucket root");
            }
            if (Files.isSymbolicLink(current) || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
        }
        return current;
    }

    private static void walkLexicographicalPage(
            Path dir,
            String dirRel,
            String prefix,
            String suffix,
            String cursor,
            int collectCap,
            List<String> collected
    ) throws IOException {
        if (collected.size() >= collectCap) {
            return;
        }
        if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }

        // Enumerate raw entry names via DirectoryStream without invoking per-entry lstat()
        // across potentially hundreds of thousands of sibling directories (e.g. Year-10
        // retained-media/v1/events/<eventId>/). Only lstat() the entries we actually visit
        // after lexicographical sorting and cursor/prefix pruning.
        List<String> names = new ArrayList<>();
        try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                String name = child.getFileName().toString();
                String childRel = dirRel.isEmpty() ? name : (dirRel + "/" + name);
                String dirKey = childRel + "/";
                if (!prefix.isEmpty()
                        && !childRel.startsWith(prefix)
                        && !dirKey.startsWith(prefix)
                        && !prefix.startsWith(dirKey)) {
                    continue;
                }
                if (!cursor.isEmpty()
                        && !cursor.startsWith(dirKey)
                        && dirKey.compareTo(cursor) <= 0
                        && childRel.compareTo(cursor) <= 0) {
                    continue;
                }
                names.add(name);
            }
        } catch (NoSuchFileException vanishedDir) {
            return;
        }

        names.sort(Comparator.naturalOrder());

        int i = 0;
        int n = names.size();
        while (i < n && collected.size() < collectCap) {
            // Preserve exact sortKey ordering ("foo.txt" < "foo/" because '.' (46) < '/' (47)):
            // whenever subsequent names share names[i] as a prefix followed by a character < '/',
            // resolve attributes for just that tiny prefix cluster and sort by exact sortKey.
            String baseName = names.get(i);
            int clusterEnd = i + 1;
            while (clusterEnd < n) {
                String candidate = names.get(clusterEnd);
                if (candidate.startsWith(baseName)
                        && candidate.length() > baseName.length()
                        && candidate.charAt(baseName.length()) < '/') {
                    clusterEnd++;
                } else {
                    break;
                }
            }

            if (clusterEnd == i + 1) {
                WalkEntry entry = resolveWalkEntry(dir, dirRel, baseName, prefix, suffix, cursor);
                if (entry != null) {
                    visitWalkEntry(entry, prefix, suffix, cursor, collectCap, collected);
                }
            } else {
                List<WalkEntry> cluster = new ArrayList<>(clusterEnd - i);
                for (int k = i; k < clusterEnd; k++) {
                    WalkEntry entry = resolveWalkEntry(dir, dirRel, names.get(k), prefix, suffix, cursor);
                    if (entry != null) {
                        cluster.add(entry);
                    }
                }
                cluster.sort(Comparator.comparing(WalkEntry::sortKey));
                for (WalkEntry entry : cluster) {
                    if (collected.size() >= collectCap) {
                        return;
                    }
                    visitWalkEntry(entry, prefix, suffix, cursor, collectCap, collected);
                }
            }
            i = clusterEnd;
        }
    }

    private static WalkEntry resolveWalkEntry(
            Path dir,
            String dirRel,
            String name,
            String prefix,
            String suffix,
            String cursor
    ) throws IOException {
        Path child = dir.resolve(name);
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException vanished) {
            return null;
        }
        if (attrs.isSymbolicLink()) {
            return null;
        }
        String childRel = dirRel.isEmpty() ? name : (dirRel + "/" + name);
        if (attrs.isDirectory()) {
            String dirKey = childRel + "/";
            if (!prefix.isEmpty() && !dirKey.startsWith(prefix) && !prefix.startsWith(dirKey)) {
                return null;
            }
            if (!cursor.isEmpty() && !cursor.startsWith(dirKey) && dirKey.compareTo(cursor) <= 0) {
                return null;
            }
            return new WalkEntry(child, childRel, dirKey, true);
        }
        if (attrs.isRegularFile()) {
            if (isPartialObjectKey(childRel)) {
                return null;
            }
            if (!prefix.isEmpty() && !childRel.startsWith(prefix)) {
                return null;
            }
            if (!suffix.isEmpty() && !childRel.endsWith(suffix)) {
                return null;
            }
            if (!cursor.isEmpty() && childRel.compareTo(cursor) <= 0) {
                return null;
            }
            return new WalkEntry(child, childRel, childRel, false);
        }
        return null;
    }

    private static void visitWalkEntry(
            WalkEntry entry,
            String prefix,
            String suffix,
            String cursor,
            int collectCap,
            List<String> collected
    ) throws IOException {
        if (entry.directory()) {
            walkLexicographicalPage(entry.path(), entry.relKey(), prefix, suffix, cursor, collectCap, collected);
        } else {
            collected.add(entry.relKey());
        }
    }

    @Override
    public long getNumObjects(String bucketName) {
        try {
            Path path = getBucketPath(bucketName);
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS))
                return -1;
            Path realBucketPath = requireConfinedBucketDirectory(bucketName);
            AtomicLong count = new AtomicLong();
            Files.walkFileTree(realBucketPath, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                            if (attrs.isSymbolicLink()) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            if (!attrs.isSymbolicLink() && attrs.isRegularFile()) {
                                String relKey = realBucketPath.relativize(file).toString().replace('\\', '/');
                                if (!isPartialObjectKey(relKey)) {
                                    if (count.incrementAndGet() >= MAX_OBJECT_COUNT_SCAN) {
                                        return FileVisitResult.TERMINATE;
                                    }
                                }
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            return FileVisitResult.CONTINUE;
                        }
                    });
            return count.get();
        } catch (IOException | IllegalArgumentException e) {
            return -1;
        }
    }

    @Override
    public String getResourceURI(String bucketName, String key) throws DataStoreException {
        if (!bucketExists(bucketName))
            throw new DataStoreException(BUCKET_NOT_FOUND);
        Path existing = resolveExistingObjectPath(bucketName, key);
        if (existing == null)
            throw new DataStoreException(OBJECT_NOT_FOUND + bucketName);
        return existing.toString();
    }

    @Override
    public String getWritableResourceURI(String bucketName, String key) throws DataStoreException {
        if (!bucketExists(bucketName))
            throw new DataStoreException(BUCKET_NOT_FOUND);

        try {
            UploadPolicy.validateUpload(key, Map.of());
            Path bucketPath = requireConfinedBucketDirectory(bucketName);
            String effectiveKey = resolveShardedWriteKey(bucketName, key);
            Path objectPath = resolveObjectPathInBucket(bucketPath, effectiveKey);
            Path parent = objectPath.getParent();
            if (parent != null)
                createObjectParentDirectories(bucketPath, parent);
            return objectPath.toString();
        } catch (IOException e) {
            throw new DataStoreException(FAILED_PUT_OBJECT + bucketName, e);
        }
    }

    @Override
    public String getRelativeResourceURI(String bucketName, String key) throws DataStoreException {
        if (!bucketExists(bucketName))
            throw new DataStoreException(BUCKET_NOT_FOUND);
        Path existing = resolveExistingObjectPath(bucketName, key);
        if (existing == null)
            throw new DataStoreException(OBJECT_NOT_FOUND + bucketName);
        try {
            Path realBucketPath = requireConfinedBucketDirectory(bucketName);
            String relKey = realBucketPath.relativize(existing).toString().replace('\\', '/');
            // This value is consumed as a web resource path, even on Windows hosts.
            return bucketName + "/" + relKey;
        } catch (IOException e) {
            throw new DataStoreException(OBJECT_NOT_FOUND + bucketName, e);
        }
    }

    private static boolean isPartialObjectKey(String key) {
        if (key == null)
            return false;
        String normalized = key.replace('\\', '/');
        return normalized.contains(".partial-") || normalized.endsWith(".partial");
    }


    private class LimitedInputStream extends FilterInputStream {

        private long bytesRead;

        LimitedInputStream(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int read = super.read();
            if (read != -1)
                countBytes(1);
            return read;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int read = super.read(b, off, len);
            if (read > 0)
                countBytes(read);
            return read;
        }

        private void countBytes(long count) throws IOException {
            bytesRead += count;
            if (bytesRead > maxFileSizeBytes)
                throw new IOException("File size exceeds maximum allowed: " +
                        (maxFileSizeBytes / (1024 * 1024)) + "MB");
        }
    }

    private class LimitedOutputStream extends FilterOutputStream {

        private final Path filePath;
        private final boolean deleteOnOverflow;
        private final Path staleLegacyFlatPath;
        private long bytesWritten;

        LimitedOutputStream(OutputStream out, Path filePath) {
            this(out, filePath, 0, true, null);
        }

        LimitedOutputStream(OutputStream out, Path filePath, long initialBytes, boolean deleteOnOverflow, Path staleLegacyFlatPath) {
            super(out);
            this.filePath = filePath;
            this.bytesWritten = initialBytes;
            this.deleteOnOverflow = deleteOnOverflow;
            this.staleLegacyFlatPath = staleLegacyFlatPath;
        }

        @Override
        public void write(int b) throws IOException {
            countBytes(1);
            super.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            countBytes(len);
            out.write(b, off, len);
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } finally {
                if (deleteOnOverflow && bytesWritten > maxFileSizeBytes) {
                    Files.deleteIfExists(filePath);
                } else if (Files.exists(filePath)) {
                    setFilePermissions(filePath);
                    if (staleLegacyFlatPath != null && !staleLegacyFlatPath.equals(filePath)) {
                        Files.deleteIfExists(staleLegacyFlatPath);
                    }
                }
            }
        }

        private void countBytes(long count) throws IOException {
            bytesWritten += count;
            if (bytesWritten > maxFileSizeBytes)
                throw new IOException("File size exceeds maximum allowed: " +
                        (maxFileSizeBytes / (1024 * 1024)) + "MB");
        }
    }

}
