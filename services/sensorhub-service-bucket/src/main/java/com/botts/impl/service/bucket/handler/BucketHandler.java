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
            "dailyfiles"
    );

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
        try {
            var objects = bucketStore.listObjects(ctx.getBucketName());
            var json = ctx.getJsonWriter();
            json.beginArray();
            for (var obj : objects)
                json.value(ctx.getResourceURL(obj));
            json.endArray();
            json.flush();
            json.close();
        } catch (DataStoreException e) {
            throw ServiceErrors.internalError(IBucketStore.FAILED_LIST_OBJECTS);
        }
    }

    // Don't allow creation of buckets with no bucket name from /buckets
    @Override
    public void doPost(RequestContext ctx) throws IOException {
        var sec = ctx.getSecurityHandler();
        var bucketName = ctx.getBucketName();

        if (ctx.hasBucketName()) {
            checkBucketPermission(sec, bucketName, sec.api_create, perms -> perms.create);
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
                ctx.getResponse().setHeader("Location", ctx.getRequest().getRequestURL().toString());
            } catch (DataStoreException e) {
                throw ServiceErrors.internalError(IBucketStore.FAILED_CREATE_BUCKET + bucketName);
            }
        } else {
            checkBucketPermission(sec, bucketName, sec.api_put, perms -> perms.put);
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
            var objectHandler = service.getObjectHandler(bucketName, ctx.getObjectKey(), ctx.getRequest());
            objectHandler.doDelete(ctx);
        }
    }

}
