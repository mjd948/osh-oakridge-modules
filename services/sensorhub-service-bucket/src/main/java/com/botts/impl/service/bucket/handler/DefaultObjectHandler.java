package com.botts.impl.service.bucket.handler;

import com.botts.api.service.bucket.IBucketStore;
import com.botts.api.service.bucket.IObjectHandler;
import com.botts.impl.service.bucket.BucketSecurity;
import com.botts.impl.service.bucket.util.IngestRateLimiter;
import com.botts.impl.service.bucket.util.RequestContext;
import com.botts.impl.service.bucket.util.ServiceErrors;
import com.botts.impl.service.bucket.util.UploadPolicy;
import org.sensorhub.api.datastore.DataStoreException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.regex.Pattern;

public class DefaultObjectHandler implements IObjectHandler {

    private static final Logger logger = LoggerFactory.getLogger(DefaultObjectHandler.class);
    /** Non-admin bucket write limit: 30 writes/minute sustained, burst 20 per principal+bucket. */
    private static final double NON_ADMIN_WRITES_PER_SECOND = 0.5;
    private static final double NON_ADMIN_WRITE_BURST = 20.0;

    protected final IBucketStore bucketStore;
    private final MultipartHandler multipartHandler;
    private final IngestRateLimiter nonAdminWriteLimiter;

    public DefaultObjectHandler(IBucketStore bucketStore) {
        this(bucketStore, UploadPolicy.DEFAULT_MAX_FILE_SIZE_BYTES);
    }

    public DefaultObjectHandler(IBucketStore bucketStore, long maxFileSizeBytes) {
        this(bucketStore, maxFileSizeBytes, new IngestRateLimiter(NON_ADMIN_WRITES_PER_SECOND, NON_ADMIN_WRITE_BURST));
    }

    protected DefaultObjectHandler(IBucketStore bucketStore, long maxFileSizeBytes, IngestRateLimiter nonAdminWriteLimiter) {
        this.bucketStore = bucketStore;
        this.multipartHandler = new MultipartHandler(bucketStore, maxFileSizeBytes);
        this.nonAdminWriteLimiter = nonAdminWriteLimiter != null
                ? nonAdminWriteLimiter
                : new IngestRateLimiter(NON_ADMIN_WRITES_PER_SECOND, NON_ADMIN_WRITE_BURST);
    }

    protected void enforceNonAdminWriteRateLimit(RequestContext ctx, String bucketName) throws IOException {
        if (ctx == null) {
            return;
        }
        BucketSecurity sec = ctx.getSecurityHandler();
        if (sec != null && sec.isCurrentUserAdmin()) {
            return;
        }
        String principal = ctx.getRequest() != null ? ctx.getRequest().getRemoteUser() : null;
        if (principal == null || principal.isBlank()) {
            principal = ctx.getRequest() != null && ctx.getRequest().getRemoteAddr() != null
                    ? ctx.getRequest().getRemoteAddr()
                    : "anonymous";
        }
        String key = principal.trim() + "|" + (bucketName != null ? bucketName : "");
        IngestRateLimiter.Decision decision = nonAdminWriteLimiter.tryAcquire(key);
        if (!decision.allowed()) {
            if (decision.shouldLogWarning()) {
                logger.warn("Rate-limited non-admin bucket writes for principal '{}' on bucket '{}' (retryAfter={}s)",
                        principal, bucketName, decision.retryAfterSeconds());
            }
            throw ServiceErrors.tooManyRequests(
                    "Too many upload requests to bucket '" + bucketName + "'; retry after "
                            + decision.retryAfterSeconds() + "s",
                    decision.retryAfterSeconds());
        }
    }

    @Override
    public void doGet(RequestContext ctx) throws IOException, SecurityException {
        var bucketName = ctx.getBucketName();
        var objectKey = ctx.getObjectKey();
        var sec = ctx.getSecurityHandler();
        sec.checkPermission(sec.getBucketPermission(bucketName).get);

        boolean objectExists = bucketStore.objectExists(bucketName, objectKey);
        if (!objectExists)
            throw ServiceErrors.notFound(objectKey + " in bucket " + bucketName);

        String mimeType;
        try {
            mimeType = bucketStore.getObjectMimeType(bucketName, objectKey);
        } catch (DataStoreException e) {
            throw ServiceErrors.internalError(IBucketStore.UNABLE_DETERMINE_MIME_TYPE + objectKey);
        }

        if (mimeType == null || mimeType.isBlank())
            throw ServiceErrors.internalError(IBucketStore.UNABLE_DETERMINE_MIME_TYPE + objectKey);

        try {
            HttpServletResponse response = ctx.getResponse();
            response.setContentType(mimeType);
            response.setHeader("X-Content-Type-Options", "nosniff");
            boolean activeScriptable = UploadPolicy.isActiveScriptableContent(objectKey, mimeType);
            if (activeScriptable) {
                response.setHeader("Content-Security-Policy", UploadPolicy.SANDBOX_CSP);
                response.setHeader("Content-Disposition",
                        "attachment; filename=\"" + safeDownloadFileName(objectKey) + "\"");
            } else if (isAttachmentRequested(ctx, objectKey)) {
                response.setHeader("Content-Disposition",
                        "attachment; filename=\"" + safeDownloadFileName(objectKey) + "\"");
            }
            long size = bucketStore.getObjectSize(bucketName, objectKey);
            if (size >= 0L) {
                response.setContentLengthLong(size);
                // Also expose exact uncompressed byte size in a header that survives reverse-proxy
                // gzip compression (where Nginx strips Content-Length in favor of chunked encoding).
                response.setHeader("X-OSCAR-Object-Size", Long.toString(size));
            }
            try (InputStream objectData = bucketStore.getObject(bucketName, objectKey)) {
                objectData.transferTo(response.getOutputStream());
            }
        } catch (DataStoreException e) {
            throw ServiceErrors.internalError(IBucketStore.FAILED_GET_OBJECT + bucketName);
        }
    }

    private static boolean isAttachmentRequested(RequestContext ctx, String objectKey) {
        if (objectKey != null && objectKey.toLowerCase().endsWith(".xlsx")) {
            return true;
        }
        if (ctx == null || ctx.getRequest() == null) {
            return false;
        }
        String dl = ctx.getRequest().getParameter("download");
        return "1".equals(dl) || "true".equalsIgnoreCase(dl);
    }

    private static String safeDownloadFileName(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return "download";
        }
        String normalized = objectKey.replace('\\', '/');
        int slashIdx = normalized.lastIndexOf('/');
        String base = slashIdx >= 0 ? normalized.substring(slashIdx + 1) : normalized;
        String sanitized = base.replaceAll("[^A-Za-z0-9._-]", "_");
        return sanitized.isBlank() ? "download" : sanitized;
    }

    @Override
    public void doPost(RequestContext ctx) throws IOException, SecurityException {
        // /buckets/{bucketName}
        var bucketName = ctx.getBucketName();
        var sec = ctx.getSecurityHandler();
        sec.checkPermission(sec.getBucketPermission(bucketName).create);
        enforceNonAdminWriteRateLimit(ctx, bucketName);

        if (ctx.hasObjectKey())
            throw ServiceErrors.unsupportedOperation("You can only create an object from the root of a bucket");

        if (ctx.isMultipartRequest()) {
            multipartHandler.handleMultipartPost(ctx);
            return;
        }

        if (ctx.getHeaders().get("Content-Type") == null)
            throw ServiceErrors.badRequest("Content-Type header is required");
        UploadPolicy.validateMetadata(ctx.getHeaders());

        String newObjectKey;
        try (InputStream data = ctx.getRequest().getInputStream()) {
            newObjectKey = bucketStore.createObject(bucketName, data, ctx.getHeaders());
        } catch (DataStoreException e) {
            ServiceErrors.rethrowIfClientError(e);
            throw ServiceErrors.internalError(IBucketStore.FAILED_CREATE_OBJECT + bucketName);
        }

        if (newObjectKey == null)
            throw ServiceErrors.internalError(IBucketStore.FAILED_CREATE_OBJECT + bucketName);

        ctx.getResponse().setStatus(HttpServletResponse.SC_CREATED);
        String createdLocation = ctx.getRelativeResourcePath(newObjectKey).replace("\r", "").replace("\n", "");
        if (createdLocation.startsWith("/") && !createdLocation.startsWith("//") && !createdLocation.contains("://")) {
            ctx.getResponse().setHeader("Location", createdLocation);
        }
    }

    // /buckets/{bucketName}/{newOrExistingObjectKey}
    @Override
    public void doPut(RequestContext ctx) throws IOException, SecurityException {
        var bucketName = ctx.getBucketName();
        var objectKey = ctx.getObjectKey();
        var sec = ctx.getSecurityHandler();
        sec.checkPermission(sec.getBucketPermission(bucketName).put);
        enforceNonAdminWriteRateLimit(ctx, bucketName);

        if (ctx.isMultipartRequest()) {
            multipartHandler.handleMultipartPut(ctx);
            return;
        }

        UploadPolicy.validateUpload(objectKey, ctx.getHeaders());

        // Original raw stream upload behavior
        int successStatus = bucketStore.objectExists(bucketName, objectKey) ?
                HttpServletResponse.SC_OK : HttpServletResponse.SC_CREATED;

        try (InputStream data = ctx.getRequest().getInputStream()) {
            bucketStore.putObject(bucketName, objectKey, data, ctx.getHeaders());
        } catch (DataStoreException e) {
            ServiceErrors.rethrowIfClientError(e);
            throw ServiceErrors.internalError(IBucketStore.FAILED_PUT_OBJECT + bucketName);
        }

        ctx.getResponse().setStatus(successStatus);
        String putLocation = ctx.getRelativeResourcePath(objectKey).replace("\r", "").replace("\n", "");
        if (putLocation.startsWith("/") && !putLocation.startsWith("//") && !putLocation.contains("://")) {
            ctx.getResponse().setHeader("Location", putLocation);
        }
    }

    // /buckets/{bucketName}/{objectKey}
    @Override
    public void doDelete(RequestContext ctx) throws IOException, SecurityException {
        var bucketName = ctx.getBucketName();
        var objectKey = ctx.getObjectKey();
        var sec = ctx.getSecurityHandler();
        sec.checkPermission(sec.getBucketPermission(bucketName).delete);

        try {
            bucketStore.deleteObject(bucketName, objectKey);
        } catch (DataStoreException e) {
            throw ServiceErrors.internalError(IBucketStore.FAILED_DELETE_OBJECT + bucketName);
        }
    }

    @Override
    public String getObjectPattern() {
        return Pattern.compile(".*").pattern();
    }
}
