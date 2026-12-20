package com.botts.impl.service.bucket;

import org.sensorhub.api.security.IPermission;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.module.ModuleSecurity;
import org.sensorhub.impl.security.ItemPermission;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class BucketSecurity extends ModuleSecurity {

    private final Map<String, BucketPermissions> bucketPermissions;

    public final IPermission api_get;
    public final IPermission api_put;
    public final IPermission api_delete;
    public final IPermission api_create;
    public final IPermission api_list;

    public class BucketPermissions {
        public IPermission get;
        public IPermission put;
        public IPermission delete;
        public IPermission create;
        public IPermission list;
    }

    public BucketSecurity(BucketService module, Collection<String> buckets, boolean enable) {
        super(module, "bucketservice", enable);

        this.bucketPermissions = new ConcurrentHashMap<>();

        this.api_get = new ItemPermission(rootPerm, "get");
        this.api_put = new ItemPermission(rootPerm, "put");
        this.api_delete = new ItemPermission(rootPerm, "delete");
        this.api_create = new ItemPermission(rootPerm, "create");
        this.api_list = new ItemPermission(rootPerm, "list");

        buckets.forEach(this::addBucket);

        module.getParentHub().getSecurityManager().registerModulePermissions(rootPerm);
    }

    public void addBucket(String bucket) {
        bucketPermissions.computeIfAbsent(bucket, this::createBucketPermissions);
    }

    private BucketPermissions createBucketPermissions(String bucket) {
        BucketPermissions perms = new BucketPermissions();
        perms.get = new ItemPermission(this.api_get, bucket);
        perms.create = new ItemPermission(this.api_create, bucket);
        perms.delete = new ItemPermission(this.api_delete, bucket);
        perms.put = new ItemPermission(this.api_put, bucket);
        perms.list = new ItemPermission(this.api_list, bucket);
        return perms;
    }

    public Map<String, BucketPermissions> getBucketPermissions() {
        return bucketPermissions;
    }

    public BucketPermissions getBucketPermission(String bucket) {
        return bucketPermissions.get(bucket);
    }

    public boolean isCurrentUserAdmin() {
        if (!enable || !isAccessControlEnabled()) {
            return true;
        }
        IUserInfo user = getCurrentUser();
        if (user == null || user.getRoles() == null) {
            return false;
        }
        String userId = user.getId();
        if (userId != null) {
            String lowerId = userId.trim().toLowerCase(java.util.Locale.ROOT);
            if (lowerId.startsWith("svc-fed-") || lowerId.startsWith("svc-mob-")) {
                return false;
            }
        }
        for (String role : user.getRoles()) {
            if (role != null && ("admin".equalsIgnoreCase(role.trim())
                    || "role_admin".equalsIgnoreCase(role.trim())
                    || "administrator".equalsIgnoreCase(role.trim())
                    || "*".equals(role.trim()))) {
                return true;
            }
        }
        return false;
    }

    public void requireAdmin(String action) {
        if (!enable || !isAccessControlEnabled()) {
            return;
        }
        IUserInfo user = getCurrentUser();
        if (user == null) {
            throw new SecurityException("Administrator privileges required for " + action + ": No user specified");
        }
        if (!isCurrentUserAdmin()) {
            throw new SecurityException("User " + user.getId() + " lacks Administrator role required for " + action);
        }
    }

    public void checkParentPermission(IPermission permission, String bucket) {

    }

}
