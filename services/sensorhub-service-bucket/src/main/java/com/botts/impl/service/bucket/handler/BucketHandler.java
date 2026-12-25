package com.botts.impl.service.bucket.handler;

import com.botts.api.service.bucket.IBucketService;
import com.botts.api.service.bucket.IBucketStore;
import com.botts.api.service.bucket.IObjectHandler;
import com.botts.api.service.bucket.IResourceHandler;
import com.botts.impl.service.bucket.BucketSecurity;
import com.botts.impl.service.bucket.util.RequestContext;
import com.botts.impl.service.bucket.util.ServiceErrors;
import org.sensorhub.api.datastore.DataStoreException;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * Routes {@code /buckets[/<bucket>[/<object>]]} to the object handlers.
 *
 * <p>A request that names a bucket is authorized by that bucket's own permission
 * ({@code bucketservice[*]/get/<bucket>}, {@code …/create/<bucket>}, {@code …/put/<bucket>}), not
 * the service-wide one, so a role can be limited to one bucket (the phone's {@code mobile-ingest}
 * role, for example). A service-wide permission still implies every bucket's. A bucket with no
 * registered permissions needs the service-wide permission, so a limited user cannot learn
 * whether it exists.</p>
 */
public class BucketHandler implements IResourceHandler {

    public static final Set<String> PROTECTED_SYSTEM_BUCKETS = Set.of(
            "sitemap",
            "spreadsheets",
            "adjudication",
            "reports",
            "dailyfiles",
            "mobile"
    );

    public static final Set<String> HIGH_CARDINALITY_INTERNAL_BUCKETS = Set.of(
            "videos",
            "dailyfiles",
            "ocr"
    );

    public static final int DEFAULT_LIST_LIMIT = 1_000;
    public static final int MAX_LIST_LIMIT = 10_000;
    public static final int HIGH_CARDINALITY_MAX_LIST_LIMIT = 2_000;

    IBucketStore bucketStore;
    IBucketService service;

    public BucketHandler(IBucketService service) {
        this.service = service;
        this.bucketStore = service.getBucketStore();
    }

    @Override
    public void doGet(RequestContext ctx) throws IOException {
        var sec = ctx.getSecurityHandler();

        // Only handle /buckets at this level
        if (!ctx.hasBucketName()) {
            sec.checkPermission(sec.api_list);
            listBuckets(ctx);
        } else {
            var bucketName = ctx.getBucketName();
            checkBucketPermission(sec, bucketName, sec.api_get,
                    ctx.hasObjectKey() ? perms -> perms.get : perms -> perms.list);
            if ("spreadsheets".equalsIgnoreCase(bucketName)) {
                sec.requireAdmin("accessing spreadsheets bucket");
            }
            if (ctx.hasObjectKey()) {
                var objectHandler = service.getObjectHandler(bucketName, ctx.getObjectKey(), ctx.getRequest());
                objectHandler.doGet(ctx);
            } else {
                listObjects(ctx);
            }
        }
    }

    private void listBuckets(RequestContext ctx) throws IOException {
        try {
            var buckets = bucketStore.listBuckets();
            var json = ctx.getJsonWriter();
            json.beginArray();
            for (var bucket : buckets)
                json.value(ctx.getResourceURL(bucket));
            json.endArray();
            json.flush();
            json.close();
        } catch (DataStoreException e) {
            throw ServiceErrors.internalError(IBucketStore.FAILED_LIST_BUCKETS);
        }
    }

    private void listObjects(RequestContext ctx) throws IOException {
        String bucketName = ctx.getBucketName();
        boolean highCardinality = HIGH_CARDINALITY_INTERNAL_BUCKETS.contains(bucketName.toLowerCase(Locale.ROOT));

        String rawPrefix = ctx.getRequest().getParameter("prefix");
        String prefix = rawPrefix == null ? "" : rawPrefix.trim().replace('\\', '/');
        if (!prefix.isEmpty() && !isValidListingPrefix(prefix)) {
            throw ServiceErrors.badRequest("Invalid prefix parameter");
        }
        if (highCardinality && prefix.isEmpty()) {
            throw ServiceErrors.badRequest(
                    "Unscoped listing is disabled for internal high-volume bucket '" + bucketName
                            + "'; supply ?prefix=...&limit=... or use the dedicated query API");
        }

        int maxLimit = highCardinality ? HIGH_CARDINALITY_MAX_LIST_LIMIT : MAX_LIST_LIMIT;
        int limit = parseListLimit(ctx.getRequest().getParameter("limit"), DEFAULT_LIST_LIMIT, maxLimit);
        boolean envelope = parseEnvelopeFlag(ctx.getRequest().getParameter("envelope"));
        String rawCursor = ctx.getRequest().getParameter("cursor");
        String cursor = rawCursor == null ? "" : rawCursor.trim().replace('\\', '/');
        if (!cursor.isEmpty() && (cursor.indexOf('\0') >= 0 || cursor.chars().anyMatch(Character::isISOControl))) {
            throw ServiceErrors.badRequest("Invalid cursor parameter");
        }

        try {
            IBucketStore.ObjectListingPage page = bucketStore.listObjectsPage(bucketName, prefix, cursor, limit);
            HttpServletResponse resp = ctx.getResponse();
            resp.setHeader("X-OSCAR-Truncated", String.valueOf(page.truncated()));
            resp.setHeader("X-OSCAR-Limit", String.valueOf(limit));
            String nextCursor = (page.truncated() && page.nextCursor() != null) ? page.nextCursor() : null;
            String nextUrl = null;
            if (nextCursor != null) {
                String safeCursor = nextCursor.replace("\r", "").replace("\n", "");
                if (!safeCursor.contains("\r") && !safeCursor.contains("\n") && isSafeHeaderValue(safeCursor)) {
                    resp.setHeader("X-OSCAR-Next-Cursor", safeCursor);
                }
                nextUrl = buildNextPageUrl(ctx.getRequest().getRequestURL().toString(), prefix, nextCursor, limit, envelope);
                if (nextUrl != null) {
                    String safeNextUrl = nextUrl.replace("\r", "").replace("\n", "");
                    if (!safeNextUrl.contains("\r") && !safeNextUrl.contains("\n") && isSafeLinkTarget(safeNextUrl)) {
                        resp.setHeader("Link", "<" + safeNextUrl + ">; rel=\"next\"");
                    }
                }
            }

            var json = ctx.getJsonWriter();
            if (envelope) {
                json.setSerializeNulls(true);
                json.beginObject();
                json.name("items");
                json.beginArray();
                for (var obj : page.keys()) {
                    json.value(ctx.getResourceURL(obj));
                }
                json.endArray();
                json.name("truncated").value(page.truncated());
                json.name("limit").value(limit);
                json.name("nextCursor");
                if (nextCursor != null) {
                    json.value(nextCursor);
                } else {
                    json.nullValue();
                }
                json.name("nextUrl");
                if (nextUrl != null) {
                    json.value(nextUrl);
                } else {
                    json.nullValue();
                }
                json.endObject();
            } else {
                json.beginArray();
                for (var obj : page.keys()) {
                    json.value(ctx.getResourceURL(obj));
                }
                json.endArray();
            }
            json.flush();
            json.close();
        } catch (DataStoreException e) {
            throw ServiceErrors.internalError(IBucketStore.FAILED_LIST_OBJECTS);
        }
    }

    private static boolean parseEnvelopeFlag(String rawEnvelope)
            throws com.botts.impl.service.bucket.util.InvalidRequestException {
        if (rawEnvelope == null || rawEnvelope.isBlank()) {
            return false;
        }
        String trimmed = rawEnvelope.trim();
        if ("true".equalsIgnoreCase(trimmed) || "1".equals(trimmed)) {
            return true;
        }
        if ("false".equalsIgnoreCase(trimmed) || "0".equals(trimmed)) {
            return false;
        }
        throw ServiceErrors.badRequest("envelope must be 'true', 'false', '1', or '0'");
    }

    private static String buildNextPageUrl(
            String baseUrl,
            String prefix,
            String nextCursor,
            int limit,
            boolean envelope
    ) {
        if (baseUrl == null || baseUrl.isBlank() || !isSafeLinkTarget(baseUrl)) {
            return null;
        }
        List<String> params = new ArrayList<>(4);
        if (prefix != null && !prefix.isEmpty()) {
            params.add("prefix=" + urlEncodeQueryValue(prefix));
        }
        params.add("cursor=" + urlEncodeQueryValue(nextCursor));
        params.add("limit=" + limit);
        if (envelope) {
            params.add("envelope=true");
        }
        return baseUrl + "?" + String.join("&", params);
    }

    private static String urlEncodeQueryValue(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static boolean isSafeHeaderValue(String value) {
        return value != null && value.indexOf('\r') < 0 && value.indexOf('\n') < 0
                && value.chars().noneMatch(Character::isISOControl);
    }

    private static boolean isSafeLinkTarget(String url) {
        return isSafeHeaderValue(url) && url.indexOf('<') < 0 && url.indexOf('>') < 0;
    }

    private static boolean isValidListingPrefix(String prefix) {
        if (prefix.startsWith("/") || prefix.indexOf('\0') >= 0 || prefix.chars().anyMatch(Character::isISOControl)) {
            return false;
        }
        for (String seg : prefix.split("/")) {
            if ("..".equals(seg) || ".".equals(seg)) {
                return false;
            }
        }
        return true;
    }

    private static int parseListLimit(String rawLimit, int defaultLimit, int maxLimit)
            throws com.botts.impl.service.bucket.util.InvalidRequestException {
        if (rawLimit == null || rawLimit.isBlank()) {
            return defaultLimit;
        }
        try {
            int parsed = Integer.parseInt(rawLimit.trim());
            if (parsed < 1) {
                throw ServiceErrors.badRequest("limit must be a positive integer");
            }
            return Math.min(parsed, maxLimit);
        } catch (NumberFormatException e) {
            throw ServiceErrors.badRequest("limit must be a valid integer");
        }
    }

    // Don't allow creation of buckets with no bucket name from /buckets
    @Override
    public void doPost(RequestContext ctx) throws IOException {
        var sec = ctx.getSecurityHandler();
        var bucketName = ctx.getBucketName();

        if (ctx.hasBucketName()) {
            checkBucketPermission(sec, bucketName, sec.api_create, perms -> perms.create);
            if ("spreadsheets".equalsIgnoreCase(bucketName) || "sitemap".equalsIgnoreCase(bucketName)) {
                sec.requireAdmin("uploading to " + bucketName + " bucket");
            }
            // Use overloaded method that considers request parameters for handler selection
            var objectHandler = service.getObjectHandler(bucketName, ctx.getObjectKey(), ctx.getRequest());
            objectHandler.doPost(ctx);
        } else {
            sec.checkPermission(sec.api_create);
            throw ServiceErrors.unsupportedOperation("Creating bucket via POST is not currently supported");
        }
    }

    @Override
    public void doPut(RequestContext ctx) throws IOException {
        var sec = ctx.getSecurityHandler();

        if (!ctx.hasBucketName()) {
            sec.checkPermission(sec.api_put);
            throw ServiceErrors.unsupportedOperation("PUT requires /buckets/{nonExistingBucket}");
        }

        var bucketName = ctx.getBucketName();

        if (!ctx.hasObjectKey()) {
            // creating a bucket stays a service-wide operation, and since ORNL 4.0.2 admin-only
            sec.checkPermission(sec.api_put);
            sec.requireAdmin("creating bucket '" + bucketName + "'");
            boolean bucketExists = bucketStore.bucketExists(bucketName);
            if (bucketExists)
                throw ServiceErrors.unsupportedOperation("Updating existing buckets is not currently supported");

            try {
                bucketStore.createBucket(bucketName);
                // Add permissions for this bucket
                sec.addBucket(bucketName);
                ctx.getResponse().setStatus(HttpServletResponse.SC_CREATED);
                String location = ctx.getRelativeRequestPath().replace("\r", "").replace("\n", "");
                if (location.startsWith("/") && !location.startsWith("//") && !location.contains("://")) {
                    ctx.getResponse().setHeader("Location", location);
                }
            } catch (DataStoreException e) {
                throw ServiceErrors.internalError(IBucketStore.FAILED_CREATE_BUCKET + bucketName);
            }
        } else {
            checkBucketPermission(sec, bucketName, sec.api_put, perms -> perms.put);
            if ("spreadsheets".equalsIgnoreCase(bucketName) || "sitemap".equalsIgnoreCase(bucketName)) {
                sec.requireAdmin("writing to " + bucketName + " bucket");
            }
            var objectHandler = service.getObjectHandler(bucketName, ctx.getObjectKey(), ctx.getRequest());
            objectHandler.doPut(ctx);
        }
    }

    /**
     * Authorizes a request on a named bucket by that bucket's own permission, then checks that
     * the bucket exists. A bucket without registered permissions needs the service-wide
     * permission first; it is then reported missing (404) or, if it exists, forbidden (403).
     */
    private void checkBucketPermission(BucketSecurity sec, String bucketName,
                                       org.sensorhub.api.security.IPermission serviceWide,
                                       Function<BucketSecurity.BucketPermissions, org.sensorhub.api.security.IPermission> pick)
            throws IOException {
        var bucketPerms = sec.getBucketPermission(bucketName);
        if (bucketPerms == null) {
            sec.checkPermission(serviceWide);
            if (!bucketStore.bucketExists(bucketName))
                throw ServiceErrors.notFound(bucketName);
            throw ServiceErrors.forbidden(bucketName);
        }
        sec.checkPermission(pick.apply(bucketPerms));
        if (!bucketStore.bucketExists(bucketName))
            throw ServiceErrors.notFound(bucketName);
    }

    @Override
    public void doDelete(RequestContext ctx) throws IOException {
        var sec = ctx.getSecurityHandler();
        sec.checkPermission(sec.api_delete);

        if (!ctx.hasBucketName())
            throw ServiceErrors.badRequest("Must specify a bucket to delete");

        var bucketName = ctx.getBucketName();
        if (!bucketStore.bucketExists(bucketName))
            throw ServiceErrors.notFound(bucketName);

        var bucketPerms = sec.getBucketPermission(bucketName);
        if (bucketPerms == null)
            throw ServiceErrors.forbidden(bucketName);
        sec.checkPermission(bucketPerms.delete);

        if (!ctx.hasObjectKey()) {
            if (PROTECTED_SYSTEM_BUCKETS.contains(bucketName.toLowerCase(Locale.ROOT)) && !sec.isCurrentUserAdmin()) {
                throw ServiceErrors.forbidden("Protected system bucket cannot be deleted: " + bucketName);
            }
            sec.requireAdmin("deleting bucket '" + bucketName + "'");
            try {
                bucketStore.deleteBucket(bucketName);
            } catch (DataStoreException e) {
                throw ServiceErrors.internalError(IBucketStore.FAILED_DELETE_BUCKET + bucketName);
            }
        } else {
            if ("spreadsheets".equalsIgnoreCase(bucketName) || "sitemap".equalsIgnoreCase(bucketName)) {
                sec.requireAdmin("deleting from " + bucketName + " bucket");
            }
            var objectHandler = service.getObjectHandler(bucketName, ctx.getObjectKey(), ctx.getRequest());
            objectHandler.doDelete(ctx);
        }
    }

}
