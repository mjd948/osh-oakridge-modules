package org.sensorhub.impl.security.session;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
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
 * OSCAR 4.5 retired the SensorHub admin console, the only place that could make an OSCAR-MIKE
 * phone's {@code mobile-ingest} account. The Users page now can: the account gets only that role
 * (no fallback grants, no operational views) and never a forced password change, which would
 * block the phone's Basic sign-in.
 */
public class PhoneUploadAccountTest
{
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static final String PASSWORD = "PhoneUploadPass!2026";


    @Test
    public void createsPhoneAccountWithOnlyTheUploadRole() throws Exception
    {
        Registry registry = new Registry();
        OscarIdentityStore store = newStore(registry);

        OscarIdentityStore.CreatedOrResetUserResult created = store.createUser(
            "phone1", "Phone 1", "mobile-ingest", List.of("east-gate"), null, true);

        assertEquals(OscarIdentityStore.ROLE_MOBILE_INGEST, created.role());
        assertNotNull("a password is generated for the admin to enter in the app", created.generatedPassword());
        assertFalse("a phone cannot change its password", created.profile().mustChangePassword);
        assertTrue("views do not apply to a phone", created.profile().allowedViews.isEmpty());

        UserConfig realmUser = (UserConfig) registry.get("phone1");
        assertEquals(List.of("mobile-ingest"), realmUser.roles);
        assertTrue("no fallback grants: the realm role carries the permissions", realmUser.allow.isEmpty());
        assertEquals("mobile-ingest", store.getPrimaryRole("phone1"));
        assertFalse(store.canAdjudicate("phone1"));
    }


    @Test
    public void acceptsPhoneAliases() throws Exception
    {
        OscarIdentityStore store = newStore(new Registry());
        assertEquals("mobile-ingest",
            store.createUser("phone2", null, "Phone-Upload", List.of(), PASSWORD, true).role());
    }


    @Test
    public void operatorTurnedPhoneLosesOperatorGrants() throws Exception
    {
        Registry registry = new Registry();
        UserConfig admin = new UserConfig();
        admin.userID = "admin";
        admin.roles.add("admin");
        registry.put("admin", admin);
        OscarIdentityStore store = newStore(registry);
        store.createUser("op1", "Op", "operator", List.of("east-gate"), PASSWORD, false);
        assertTrue(((UserConfig) registry.get("op1")).allow.contains("*"));

        store.updateUser("admin", "op1", null, "mobile-ingest", null, null);

        UserConfig after = (UserConfig) registry.get("op1");
        assertEquals(List.of("mobile-ingest"), after.roles);
        assertTrue("operator's '*' must be gone", after.allow.isEmpty());
        assertTrue(after.deny.isEmpty());
        assertTrue(store.getProfile("op1").allowedViews.isEmpty());

        // and back: the built-in role's grants return
        store.updateUser("admin", "op1", null, "operator", null, null);
        assertEquals(List.of("operator"), ((UserConfig) registry.get("op1")).roles);
        assertTrue(((UserConfig) registry.get("op1")).allow.contains("*"));
    }


    @Test
    public void passwordResetNeverForcesAPhoneToChangeIt() throws Exception
    {
        OscarIdentityStore store = newStore(new Registry());
        store.createUser("phone3", null, "mobile-ingest", List.of(), PASSWORD, false);

        OscarIdentityStore.CreatedOrResetUserResult reset = store.adminResetPassword("phone3", null, true);

        assertNotNull(reset.generatedPassword());
        assertFalse(reset.profile().mustChangePassword);
        assertEquals(java.util.Set.of("mobile-ingest"), store.getUserRoles("phone3"));
    }


    @Test
    public void federationTokensKeepToBuiltInRoles()
    {
        assertThrows(IllegalArgumentException.class, () -> OscarIdentityStore.normalizeRoleFlexible("mobile-ingest"));
    }


    @Test
    public void phoneAccountBlocksInvitesSelfPasswordChangeAndRevokesSessionsOnRoleSwitch() throws Exception
    {
        Registry registry = new Registry();
        UserConfig admin = new UserConfig();
        admin.userID = "admin";
        admin.roles.add("admin");
        registry.put("admin", admin);
        OscarIdentityStore store = newStore(registry);

        store.createUser("phone4", "Phone 4", "mobile-ingest", List.of(), PASSWORD, false);
        assertThrows(IllegalArgumentException.class, () -> store.issueEnrollmentInvite("phone4", 24, "admin"));
        assertThrows(SecurityException.class, () -> store.changeOwnPassword("phone4", PASSWORD, "NewLongPassword!2026", null));

        // Switching an operator to mobile-ingest revokes active sessions and enrollment invites
        store.createUser("op2", "Op 2", "operator", List.of("east-gate"), PASSWORD, false);
        var invite = store.issueEnrollmentInvite("op2", 24, "admin");
        String sessionToken = store.createSession(null, "op2", false);
        assertNotNull(store.peekValidEnrollmentInvite(invite.rawToken()));
        assertNotNull(store.validateAndTouchSession(sessionToken, 3_600_000L, 86_400_000L));

        store.updateUser("admin", "op2", null, "mobile-ingest", null, null);
        assertEquals(null, store.peekValidEnrollmentInvite(invite.rawToken()));
        assertEquals(null, store.validateAndTouchSession(sessionToken, 3_600_000L, 86_400_000L));
    }


    private OscarIdentityStore newStore(Registry registry) throws Exception
    {
        Path storePath = tempFolder.newFile().toPath();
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
            LoggerFactory.getLogger(PhoneUploadAccountTest.class));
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
