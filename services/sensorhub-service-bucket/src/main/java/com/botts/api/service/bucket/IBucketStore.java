package com.botts.api.service.bucket;

import org.sensorhub.api.datastore.DataStoreException;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

public interface IBucketStore {

    record ObjectListingPage(List<String> keys, boolean truncated, String nextCursor) {}

    String BUCKET_NOT_FOUND = "Bucket not found";
    String FAILED_CREATE_BUCKET = "Failed to create bucket ";
    String FAILED_DELETE_BUCKET = "Failed to delete bucket ";
    String FAILED_GET_BUCKET = "Failed to get bucket ";
    String FAILED_LIST_BUCKETS = "Failed to list buckets";

    String OBJECT_NOT_FOUND = "Object not found in bucket ";
    String FAILED_CREATE_OBJECT = "Failed to create object in bucket ";
    String FAILED_PUT_OBJECT = "Failed to put object in bucket ";
    String FAILED_DELETE_OBJECT = "Failed to delete object in bucket ";
    String FAILED_GET_OBJECT = "Failed to get object from bucket ";
    String FAILED_LIST_OBJECTS = "Failed to list objects in bucket ";

    String UNABLE_DETERMINE_MIME_TYPE = "Unable to determine mime type for object ";


    // Buckets
    boolean bucketExists(String bucketName);

    void createBucket(String bucketName) throws DataStoreException;

    void deleteBucket(String bucketName) throws DataStoreException;

    List<String> listBuckets() throws DataStoreException;

    long getNumBuckets();

    // Objects

    boolean objectExists(String bucketName, String objectName);

    boolean objectExists(String relativePath);

    String createObject(String bucketName, InputStream data, Map<String, String> metadata) throws DataStoreException;

    void putObject(String bucketName, String key, InputStream data, Map<String, String> metadata) throws DataStoreException;

    OutputStream putObject(String bucketName, String key, Map<String, String> metadata) throws DataStoreException;

    /**
     * Opens an object for appending. The object is created if it does not exist and is never truncated.
     * Each write is checked against the store's maximum object size (seeded with the current object size).
     */
    OutputStream appendObject(String bucketName, String key, Map<String, String> metadata) throws DataStoreException;

    InputStream getObject(String bucketName, String key) throws DataStoreException;

    long getObjectSize(String bucketName, String key) throws DataStoreException;

    String getObjectMimeType(String bucketName, String key) throws DataStoreException;

    void deleteObject(String bucketName, String key) throws DataStoreException;

    List<String> listObjects(String bucketName) throws DataStoreException;

    /**
     * Lists objects whose normalized key starts with {@code keyPrefix}.
     *
     * <p>The default keeps third-party stores source-compatible. Stores that can constrain their
     * native listing should override this method so callers do not have to walk an entire bucket.
     * Returned keys are still relative to the bucket, exactly like {@link #listObjects(String)}.</p>
     */
    default List<String> listObjects(String bucketName, String keyPrefix) throws DataStoreException {
        String normalizedPrefix = keyPrefix == null ? "" : keyPrefix.replace('\\', '/');
        return listObjects(bucketName).stream()
                .filter(key -> key.replace('\\', '/').startsWith(normalizedPrefix))
                .toList();
    }

    /**
     * Lists at most {@code limit} objects under a prefix whose normalized keys end in a suffix.
     * Filesystem/object stores should override this so traversal itself stops at the limit; the
     * default preserves compatibility for third-party implementations.
     */
    default List<String> listObjects(String bucketName, String keyPrefix, String keySuffix,
                                     int limit) throws DataStoreException {
        if (limit < 1)
            throw new IllegalArgumentException("Object listing limit must be positive");
        String normalizedSuffix = keySuffix == null ? "" : keySuffix.replace('\\', '/');
        return listObjects(bucketName, keyPrefix).stream()
                .filter(key -> key.replace('\\', '/').endsWith(normalizedSuffix))
                .limit(limit)
                .toList();
    }

    /**
     * Lists a deterministic, lexicographically ordered page of up to {@code limit} object keys
     * starting strictly after {@code afterCursor} and matching {@code keyPrefix}.
     */
    default ObjectListingPage listObjectsPage(String bucketName, String keyPrefix,
                                              String afterCursor, int limit) throws DataStoreException {
        return listObjectsPage(bucketName, keyPrefix, "", afterCursor, limit);
    }

    /**
     * Lists a deterministic, lexicographically ordered page of up to {@code limit} object keys
     * starting strictly after {@code afterCursor} and matching both {@code keyPrefix} and
     * {@code keySuffix}. Stores should override this to avoid materializing entire buckets.
     */
    default ObjectListingPage listObjectsPage(String bucketName, String keyPrefix, String keySuffix,
                                              String afterCursor, int limit) throws DataStoreException {
        if (limit < 1)
            throw new IllegalArgumentException("Object listing limit must be positive");
        String normalizedPrefix = keyPrefix == null ? "" : keyPrefix.replace('\\', '/');
        String normalizedSuffix = keySuffix == null ? "" : keySuffix.replace('\\', '/');
        String normalizedCursor = afterCursor == null ? "" : afterCursor.replace('\\', '/');
        long cap = limit == Integer.MAX_VALUE ? Long.MAX_VALUE : (long) limit + 1L;
        List<String> matching = listObjects(bucketName, normalizedPrefix).stream()
                .map(key -> key.replace('\\', '/'))
                .filter(key -> normalizedPrefix.isEmpty() || key.startsWith(normalizedPrefix))
                .filter(key -> normalizedSuffix.isEmpty() || key.endsWith(normalizedSuffix))
                .filter(key -> normalizedCursor.isEmpty() || key.compareTo(normalizedCursor) > 0)
                .sorted()
                .limit(cap)
                .toList();
        boolean truncated = matching.size() > limit;
        List<String> pageKeys = truncated ? List.copyOf(matching.subList(0, limit)) : List.copyOf(matching);
        String nextCursor = truncated && !pageKeys.isEmpty() ? pageKeys.get(pageKeys.size() - 1) : null;
        return new ObjectListingPage(pageKeys, truncated, nextCursor);
    }

    /**
     * Lists immediate child directory prefixes (with trailing {@code '/'}) directly under
     * {@code keyPrefix}, sorted lexicographically ascending. Filesystem stores should override
     * this with a single-level directory listing so callers can walk date-partitioned subtrees
     * without listing an entire bucket.
     */
    default List<String> listSubPrefixes(String bucketName, String keyPrefix) throws DataStoreException {
        String normalizedPrefix = keyPrefix == null ? "" : keyPrefix.replace('\\', '/');
        if (!normalizedPrefix.isEmpty() && !normalizedPrefix.endsWith("/")) {
            normalizedPrefix = normalizedPrefix + "/";
        }
        TreeSet<String> prefixes = new TreeSet<>();
        for (String key : listObjects(bucketName, normalizedPrefix)) {
            String norm = key.replace('\\', '/');
            if (!norm.startsWith(normalizedPrefix))
                continue;
            int slash = norm.indexOf('/', normalizedPrefix.length());
            if (slash > normalizedPrefix.length()) {
                prefixes.add(norm.substring(0, slash + 1));
            }
        }
        return List.copyOf(prefixes);
    }

    long getNumObjects(String bucketName);

    String getResourceURI(String bucketName, String key) throws DataStoreException;

    /**
     * Returns a validated URI that an internal producer may use to create an object directly.
     * The bucket and parent directories are prepared, but the object itself is deliberately not
     * created. This prevents callers such as streaming muxers from exposing an empty placeholder
     * before they have produced a complete resource.
     */
    default String getWritableResourceURI(String bucketName, String key) throws DataStoreException {
        throw new DataStoreException("Direct writable resource URIs are not supported by this bucket store");
    }

    String getRelativeResourceURI(String bucketName, String key) throws DataStoreException;
}
