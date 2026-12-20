package org.sensorhub.impl.security.session;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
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
 * Tests stateless, lane-bound, SHA-256-hashed {@code oscar_mob_*} device upload tokens.
 */
public class MobileTokenAuthTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void createsAuthenticatesScopesDisablesAndRevokesMobileTokens() throws Exception {
        Registry registry = new Registry();
        Path storePath = tempFolder.newFile("identity-store.json").toPath();
        Files.deleteIfExists(storePath);
        OscarIdentityStore store = newStore(registry, storePath);

        OscarIdentityStore.CreatedMobileToken created = store.createMobileToken(
                "Field Phone 1", "mike-phone", 90, "admin");
        assertNotNull(created);
        assertTrue("token must carry oscar_mob_ prefix",
                created.rawToken().startsWith(OscarIdentityStore.MOBILE_TOKEN_PREFIX));
        assertEquals("mike-phone", created.metadata().laneKey);
        assertTrue(created.metadata().enabled);
        assertTrue(created.metadata().expiresAt > created.metadata().createdAt);
        assertTrue(OscarIdentityStore.isMobileServiceUser(created.metadata().serviceUserId));
        assertTrue(OscarIdentityStore.isInternalServiceUser(created.metadata().serviceUserId));
        assertTrue(store.hasActiveMobileTokenForLane("mike-phone"));
        assertEquals(1, store.countActiveMobileTokensForLane("mike-phone"));
        assertFalse(store.hasActiveMobileTokenForLane("other-lane"));

        // Raw secret must NEVER be persisted to disk (only SHA-256 hash)
        String onDisk = Files.readString(storePath);
        assertFalse("raw mobile token must not appear in persisted store", onDisk.contains(created.rawToken()));
        assertTrue("token prefix is stored for operator visibility", onDisk.contains(created.metadata().tokenPrefix));

        // Service user registered with mobile-ingest role only (no '*' fallback)
        UserConfig svcUser = (UserConfig) registry.get(created.metadata().serviceUserId);
        assertNotNull(svcUser);
        assertTrue(svcUser.roles.contains(OscarIdentityStore.ROLE_MOBILE_INGEST));
        assertTrue(svcUser.allow.isEmpty());

        // Authenticating with exact token succeeds and touches lastUsedAt
        OscarIdentityStore.MobileTokenRecord authed = store.authenticateMobileToken(created.rawToken());
        assertNotNull(authed);
        assertEquals("mike-phone", authed.laneKey);
        assertTrue(authed.lastUsedAt > 0L);

        // Wrong token fails closed
        assertNull(store.authenticateMobileToken(created.rawToken() + "x"));
        assertNull(store.authenticateMobileToken("oscar_fed_123456_notamobiletoken"));

        // Internal service users cannot enroll, adjudicate, or self-change passwords
        assertFalse(store.canAdjudicate(created.metadata().serviceUserId));
        assertThrows(IllegalArgumentException.class,
                () -> store.issueEnrollmentInvite(created.metadata().serviceUserId, 24, "admin"));

        // Disable stops authentication immediately and drops active count
        store.setMobileTokenEnabled(created.metadata().id, false);
        assertNull(store.authenticateMobileToken(created.rawToken()));
        assertEquals(0, store.countActiveMobileTokensForLane("mike-phone"));

        // Re-enable restores authentication
        store.setMobileTokenEnabled(created.metadata().id, true);
        assertNotNull(store.authenticateMobileToken(created.rawToken()));
        assertEquals(1, store.countActiveMobileTokensForLane("mike-phone"));

        // Reload from disk preserves hashed token and lane binding
        OscarIdentityStore reloaded = newStore(registry, storePath);
        OscarIdentityStore.MobileTokenRecord afterReload = reloaded.authenticateMobileToken(created.rawToken());
        assertNotNull(afterReload);
        assertEquals("mike-phone", afterReload.laneKey);

        // Revoke removes token and cleans up synthetic realm service user
        assertTrue(reloaded.revokeMobileToken(created.metadata().id));
        assertNull(reloaded.authenticateMobileToken(created.rawToken()));
        assertNull(registry.get(created.metadata().serviceUserId));
        assertFalse(reloaded.hasActiveMobileTokenForLane("mike-phone"));
    }

    @Test
    public void rejectsInvalidLaneKeys() throws Exception {
        Path storePath = tempFolder.newFile("identity-store-invalid.json").toPath();
        Files.deleteIfExists(storePath);
        OscarIdentityStore store = newStore(new Registry(), storePath);

        assertThrows(IllegalArgumentException.class,
                () -> store.createMobileToken("Bad", "../escape", 30, "admin"));
        assertThrows(IllegalArgumentException.class,
                () -> store.createMobileToken("Bad", "", 30, "admin"));
        assertThrows(IllegalArgumentException.class,
                () -> store.createMobileToken("Bad", "lane/sub", 30, "admin"));
    }

    private OscarIdentityStore newStore(Registry registry, Path storePath) {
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
        return new OscarIdentityStore(null, securityManager, storePath, true,
                LoggerFactory.getLogger(MobileTokenAuthTest.class));
    }

    private static final class Registry extends ConcurrentSkipListMap<String, IUserInfo> implements IUserRegistry {
        @Override public void addAllowPermissions(String id, Collection<IPermissionPath> permissions) {}
        @Override public void addDenyPermissions(String id, Collection<IPermissionPath> permissions) {}
        @Override public void removeAllowPermissions(String id, Collection<IPermissionPath> permissions) {}
        @Override public void removeDenyPermissions(String id, Collection<IPermissionPath> permissions) {}
    }
}
