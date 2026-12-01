package org.sensorhub.impl.security.session;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentSkipListMap;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.security.IPermissionPath;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.api.security.IUserRegistry;
import org.sensorhub.impl.security.BasicSecurityRealmConfig.UserConfig;
import org.slf4j.LoggerFactory;

/**
 * The sign-in password re-hash (ORNL 4.0.2) rewrites the realm user. A user whose role is not
 * admin/operator/viewer, such as the phones' {@code mobile-ingest}, must keep its own narrow
 * permissions instead of being widened to the viewer fallback (read on every bucket and on the
 * CS API).
 */
public class CustomRoleRehashTest
{
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static final String PASSWORD = "PhoneUploadPass!2026";


    @Test
    public void rehashKeepsCustomRolePermissions() throws Exception
    {
        Registry registry = new Registry();
        UserConfig phone = new UserConfig();
        phone.userID = "phone1";
        phone.name = "Phone 1";
        phone.password = PasswordHasher.hashLegacySha1(PASSWORD, 10);
        phone.roles.add("mobile-ingest");
        phone.allow.add("bucketservice[*]/create/mobile");
        phone.allow.add("bucketservice[*]/get/mobile");
        phone.deny.add("webadmin[*]");
        registry.put("phone1", phone);

        OscarIdentityStore store = newStore(registry);
        assertTrue("legacy hash should be upgraded", store.upgradePasswordHashIfNeeded("phone1", PASSWORD));

        UserConfig after = (UserConfig) registry.get("phone1");
        assertFalse("hash must be upgraded", PasswordHasher.needsRehash(after.password));
        assertTrue(PasswordHasher.verifyPassword(after.password, PASSWORD));
        assertEquals(List.of("mobile-ingest"), after.roles);
        assertEquals(List.of("bucketservice[*]/create/mobile", "bucketservice[*]/get/mobile"), after.allow);
        assertEquals(List.of("webadmin[*]"), after.deny);
        assertFalse("must not gain viewer read on every bucket", after.allow.contains("bucketservice[*]/get"));
        assertFalse("must not gain CS API read", after.allow.contains("csapi[*]/get"));
    }


    @Test
    public void rehashStillAppliesBuiltInRoleFallback() throws Exception
    {
        Registry registry = new Registry();
        UserConfig viewer = new UserConfig();
        viewer.userID = "viewer1";
        viewer.name = "Viewer";
        viewer.password = PasswordHasher.hashLegacySha1(PASSWORD, 10);
        viewer.roles.add("viewer");
        registry.put("viewer1", viewer);

        OscarIdentityStore store = newStore(registry);
        assertTrue(store.upgradePasswordHashIfNeeded("viewer1", PASSWORD));

        UserConfig after = (UserConfig) registry.get("viewer1");
        assertEquals(List.of("viewer"), after.roles);
        assertTrue(after.allow.contains("bucketservice[*]/get"));
        assertTrue(after.deny.contains("bucketservice[*]/create"));
    }


    private OscarIdentityStore newStore(Registry registry) throws Exception
    {
        Path storePath = tempFolder.newFile("identity.json").toPath();
        Files.deleteIfExists(storePath);
        ISecurityManager securityManager = (ISecurityManager) Proxy.newProxyInstance(
            ISecurityManager.class.getClassLoader(),
            new Class<?>[] {ISecurityManager.class},
            (proxy, method, args) -> {
                if ("getUserRegistry".equals(method.getName()))
                    return registry;
                if ("getUserInfo".equals(method.getName()))
                    return registry.get(args[0]);
                if ("isAccessControlEnabled".equals(method.getName()))
                    return true;
                return null;
            });
        return new OscarIdentityStore(null, securityManager, storePath, false,
            LoggerFactory.getLogger(CustomRoleRehashTest.class));
    }


    private static final class Registry extends ConcurrentSkipListMap<String, IUserInfo> implements IUserRegistry
    {
        @Override
        public void addAllowPermissions(String id, Collection<IPermissionPath> permissions) {}

        @Override
        public void addDenyPermissions(String id, Collection<IPermissionPath> permissions) {}

        @Override
        public void removeAllowPermissions(String id, Collection<IPermissionPath> permissions) {}

        @Override
        public void removeDenyPermissions(String id, Collection<IPermissionPath> permissions) {}
    }
}
