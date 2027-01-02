/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2026 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package org.sensorhub.impl.security.session;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.module.IModule;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.api.security.IUserRegistry;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.security.BasicSecurityRealm;
import org.sensorhub.impl.security.BasicSecurityRealmConfig;
import org.sensorhub.impl.security.BasicSecurityRealmConfig.RoleConfig;
import org.sensorhub.impl.security.BasicSecurityRealmConfig.UserConfig;
import org.slf4j.Logger;

/**
 * Persistent, atomic identity and session store for OSCAR (`oscar-identity.json`)
 * synchronized with SensorHub's {@link BasicSecurityRealm}.
 *
 * <p>Stores SHA-256 session digests (surviving browser restarts, host reboots, and
 * {@code oscar upgrade}), per-user passkey credentials, Operational View lane scopes,
 * forced password-change flags, login rate-limiting state, and scoped federation
 * service tokens.</p>
 */
public final class OscarIdentityStore {
    public static final String ROLE_ADMIN = "admin";
    public static final String ROLE_OPERATOR = "operator";
    public static final String ROLE_VIEWER = "viewer";
    /**
     * An OSCAR-MIKE phone's upload account: may post to the {@code mobile} bucket and nothing
     * else. The role and its permissions live in the security realm (see dist config.json); this
     * store only assigns it to local accounts.
     */
    public static final String ROLE_MOBILE_INGEST = "mobile-ingest";
    public static final String FED_SERVICE_USER_PREFIX = "svc-fed-";
    public static final String FED_TOKEN_PREFIX = "oscar_fed_";
    public static final String MOBILE_SERVICE_USER_PREFIX = "svc-mob-";
    public static final String MOBILE_TOKEN_PREFIX = "oscar_mob_";
    public static final String INVITE_TOKEN_PREFIX = "oscar_inv_";
    public static final Pattern MOBILE_LANE_KEY_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");
    public static final int DEFAULT_INVITE_EXPIRY_HOURS = 168; // 7 days
    public static final int MAX_BULK_ENROLL_USERS = 500;

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9._@-]{2,64}$");
    private static final Pattern VIEW_KEY_PATTERN = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$");
    private static final long CHALLENGE_TTL_MILLIS = 5 * 60_000L;
    private static final int MAX_PENDING_CHALLENGES = 512;
    private static final long SESSION_ACCESS_FLUSH_INTERVAL_MILLIS = 5 * 60_000L;
    private static final long RATE_LIMIT_WINDOW_MILLIS = 5 * 60_000L;
    private static final long RATE_LIMIT_COOLDOWN_MILLIS = 60_000L;
    private static final int RATE_LIMIT_MAX_FAILURES = 10;

    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .create();

    public static final class PasskeyRecord {
        public String id;
        public volatile String name;
        public String rpId;
        public String publicKeyCose;
        public int algorithm;
        public String aaguid;
        public List<String> transports = new ArrayList<>();
        public volatile long signCount;
        public boolean backupEligible;
        public volatile boolean backupState;
        public long createdAt;
        public volatile long lastUsedAt;
    }

    public static final class UserProfileRecord {
        public String userId;
        public volatile String displayName;
        public volatile boolean enabled = true;
        public volatile boolean mustChangePassword;
        public volatile String passkeyUserId;
        public volatile List<String> allowedViews = new ArrayList<>();
        public volatile String authSource = "local";
        public volatile String disabledRealmPassword;
        public long createdAt;
        public volatile long lastLoginAt;
        public volatile List<PasskeyRecord> passkeys = new ArrayList<>();
    }

    public static final class PersistedSession {
        public String tokenHash;
        public String username;
        public long createdAt;
        public volatile long lastAccessAt;
        public boolean keepSignedIn;

        public PersistedSession() {
        }

        public PersistedSession(String tokenHash, String username, long now, boolean keepSignedIn) {
            this.tokenHash = tokenHash;
            this.username = username;
            this.createdAt = now;
            this.lastAccessAt = now;
            this.keepSignedIn = keepSignedIn;
        }

        public boolean isExpired(long now, long idleTimeoutMillis, long absoluteTimeoutMillis) {
            if (idleTimeoutMillis > 0 && now - lastAccessAt >= idleTimeoutMillis)
                return true;
            if (absoluteTimeoutMillis > 0 && now - createdAt >= absoluteTimeoutMillis)
                return true;
            return false;
        }
    }

    public static final class FederationTokenRecord {
        public String id;
        public String serviceUserId;
        public String label;
        public String role = ROLE_VIEWER;
        public String tokenSha256;
        public String tokenPrefix;
        public volatile boolean enabled = true;
        public long createdAt;
        public String createdBy;
        public long expiresAt;
        public volatile long lastUsedAt;
    }

    public static final class MobileTokenRecord {
        public String id;
        public String serviceUserId;
        public String label;
        public String laneKey;
        public String tokenSha256;
        public String tokenPrefix;
        public volatile boolean enabled = true;
        public long createdAt;
        public String createdBy;
        public long expiresAt;
        public volatile long lastUsedAt;
    }

    public static final class EnrollmentInviteRecord {
        public String id;
        public String username;
        public String tokenSha256;
        public String tokenPrefix;
        public long createdAt;
        public long expiresAt;
        public String createdBy;
    }

    private static final class PersistedRoot {
        int schemaVersion = 1;
        Map<String, UserProfileRecord> users = new LinkedHashMap<>();
        Map<String, PersistedSession> sessions = new LinkedHashMap<>();
        Map<String, FederationTokenRecord> federationTokens = new LinkedHashMap<>();
        Map<String, MobileTokenRecord> mobileTokens = new LinkedHashMap<>();
        Map<String, EnrollmentInviteRecord> enrollmentInvites = new LinkedHashMap<>();
    }

    public record PendingChallenge(
            String challenge,
            String purpose,
            String username,
            String rpId,
            String redirectTarget,
            boolean keepSignedIn,
            String oidcCodeVerifier,
            String oidcNonce,
            long expiresAt
    ) {}

    private static final class RateBucket {
        int failures;
        long windowStartedAt;
        long blockedUntil;
    }

    public record CreatedFederationToken(FederationTokenRecord metadata, String rawToken) {}

    public record CreatedMobileToken(MobileTokenRecord metadata, String rawToken) {}

    public record CreatedOrResetUserResult(UserProfileRecord profile, String role, String generatedPassword) {}

    public record IssuedEnrollmentInvite(EnrollmentInviteRecord metadata, String rawToken) {}

    public record BulkUserSpec(String username, String displayName, String role, List<String> allowedViews) {}

    public record BulkEnrolledUser(
            UserProfileRecord profile,
            String role,
            boolean createdNew,
            String temporaryPassword,
            String inviteToken,
            long inviteExpiresAt
    ) {}

    public record BulkRowError(int row, String username, String error) {}

    public record BulkEnrollmentOutcome(
            int createdCount,
            int reissuedCount,
            int skippedCount,
            List<BulkEnrolledUser> enrolled,
            List<BulkRowError> errors
    ) {}

    public static final class LocalAccountCollisionException extends SecurityException {
        private static final long serialVersionUID = 1L;

        public LocalAccountCollisionException(String message) {
            super(message);
        }
    }

    public static boolean isFederationServiceUser(String username) {
        return username != null && username.trim().toLowerCase(Locale.ROOT).startsWith(FED_SERVICE_USER_PREFIX);
    }

    public static boolean isMobileServiceUser(String username) {
        return username != null && username.trim().toLowerCase(Locale.ROOT).startsWith(MOBILE_SERVICE_USER_PREFIX);
    }

    public static boolean isInternalServiceUser(String username) {
        return isFederationServiceUser(username) || isMobileServiceUser(username);
    }

    public static boolean isExternalSsoAuthSource(String authSource) {
        if (authSource == null)
            return false;
        String normalized = authSource.trim().toLowerCase(Locale.ROOT);
        return "oidc".equals(normalized) || "tunnel".equals(normalized);
    }

    private final ISensorHub hub;
    private final ISecurityManager securityManager;
    private final Path storeFile;
    private final boolean persistSessions;
    private final Logger log;

    private final Map<String, UserProfileRecord> profiles = new ConcurrentHashMap<>();
    private final Map<String, PersistedSession> sessionsByHash = new ConcurrentHashMap<>();
    private final Map<String, FederationTokenRecord> federationTokensByHash = new ConcurrentHashMap<>();
    private final Map<String, FederationTokenRecord> federationTokensById = new ConcurrentHashMap<>();
    private final Map<String, MobileTokenRecord> mobileTokensByHash = new ConcurrentHashMap<>();
    private final Map<String, MobileTokenRecord> mobileTokensById = new ConcurrentHashMap<>();
    private final Map<String, EnrollmentInviteRecord> enrollmentInvitesByHash = new ConcurrentHashMap<>();
    private final Map<String, PendingChallenge> challenges = new ConcurrentHashMap<>();
    private final Map<String, RateBucket> rateBuckets = new ConcurrentHashMap<>();
    private volatile long lastSessionFlushAt;
    private volatile long diskWriteCount;

    public OscarIdentityStore(ISensorHub hub,
                              ISecurityManager securityManager,
                              Path storeFile,
                              boolean persistSessions,
                              Logger log) {
        this.hub = hub;
        this.securityManager = securityManager;
        this.storeFile = storeFile;
        this.persistSessions = persistSessions;
        this.log = log;
        initialize();
    }

    private synchronized void initialize() {
        ensureDefaultRolesInRealm();
        loadFromDisk();
        reconcileWithSecurityRealm();
    }

    private BasicSecurityRealm findBasicRealm() {
        if (hub == null || hub.getModuleRegistry() == null)
            return null;
        for (IModule<?> mod : hub.getModuleRegistry().getLoadedModules()) {
            if (mod instanceof BasicSecurityRealm realm)
                return realm;
        }
        return null;
    }

    private synchronized void ensureDefaultRolesInRealm() {
        BasicSecurityRealm realm = findBasicRealm();
        if (realm == null || realm.getConfiguration() == null)
            return;

        BasicSecurityRealmConfig cfg = realm.getConfiguration();
        boolean changed = false;

        if (findRole(cfg, ROLE_ADMIN) == null) {
            RoleConfig admin = new RoleConfig();
            admin.roleID = ROLE_ADMIN;
            admin.name = "Administrator";
            admin.description = "Full access to OSCAR Viewer, Users & Access, and SensorHub Admin";
            admin.allow.add("*");
            cfg.roles.add(admin);
            changed = true;
        }

        RoleConfig op = findRole(cfg, ROLE_OPERATOR);
        if (op == null) {
            op = new RoleConfig();
            op.roleID = ROLE_OPERATOR;
            op.name = "Operator";
            op.description = "Monitor lanes, acknowledge alarms, submit adjudications, and generate reports";
            op.allow.add("*");
            op.deny.add("webadmin[*]");
            op.deny.add("csapi[*]/delete");
            op.deny.add("csapi[*]/create/controls");
            op.deny.add("csapi[*]/update/controls");
            op.deny.add("csapi[*]/create/commands/laneRelayControl");
            op.deny.add("bucketservice[*]/put/sitemap");
            op.deny.add("bucketservice[*]/create/sitemap");
            op.deny.add("bucketservice[*]/delete/sitemap");
            op.deny.add("bucketservice[*]/get/spreadsheets");
            op.deny.add("bucketservice[*]/list/spreadsheets");
            op.deny.add("bucketservice[*]/put/spreadsheets");
            op.deny.add("bucketservice[*]/create/spreadsheets");
            op.deny.add("bucketservice[*]/delete/spreadsheets");
            op.deny.add("bucketservice[*]/put/mobile");
            op.deny.add("bucketservice[*]/create/mobile");
            op.deny.add("bucketservice[*]/delete/mobile");
            cfg.roles.add(op);
            changed = true;
        } else {
            changed |= ensureRoleDenies(op,
                    "csapi[*]/create/controls",
                    "csapi[*]/update/controls",
                    "csapi[*]/create/commands/laneRelayControl",
                    "bucketservice[*]/put/sitemap",
                    "bucketservice[*]/create/sitemap",
                    "bucketservice[*]/get/spreadsheets",
                    "bucketservice[*]/list/spreadsheets",
                    "bucketservice[*]/put/mobile",
                    "bucketservice[*]/create/mobile",
                    "bucketservice[*]/delete/mobile");
        }

        RoleConfig viewer = findRole(cfg, ROLE_VIEWER);
        if (viewer == null) {
            viewer = new RoleConfig();
            viewer.roleID = ROLE_VIEWER;
            viewer.name = "Viewer (Read-Only)";
            viewer.description = "Read-only access to live lanes, events, video/waveforms, and existing reports";
            viewer.allow.add("fileserver[*]");
            viewer.allow.add("csapi[*]/get");
            viewer.allow.add("csapi[*]/list");
            viewer.allow.add("csapi[*]/stream");
            viewer.allow.add("bucketservice[*]/get");
            viewer.allow.add("bucketservice[*]/list");
            viewer.deny.add("webadmin[*]");
            viewer.deny.add("csapi[*]/create");
            viewer.deny.add("csapi[*]/update");
            viewer.deny.add("csapi[*]/delete");
            viewer.deny.add("bucketservice[*]/get/spreadsheets");
            viewer.deny.add("bucketservice[*]/list/spreadsheets");
            viewer.deny.add("bucketservice[*]/put");
            viewer.deny.add("bucketservice[*]/create");
            viewer.deny.add("bucketservice[*]/delete");
            cfg.roles.add(viewer);
            changed = true;
        } else {
            changed |= ensureRoleDenies(viewer,
                    "bucketservice[*]/get/spreadsheets",
                    "bucketservice[*]/list/spreadsheets");
        }

        if (findRole(cfg, ROLE_MOBILE_INGEST) == null) {
            RoleConfig mobile = new RoleConfig();
            mobile.roleID = ROLE_MOBILE_INGEST;
            mobile.name = "Mobile Ingest (Phone Upload)";
            mobile.description = "OSCAR-MIKE phones: post live readings and alarm events to the mobile bucket, nothing else";
            mobile.allow.add("bucketservice[*]/create/mobile");
            mobile.allow.add("bucketservice[*]/get/mobile");
            cfg.roles.add(mobile);
            changed = true;
        }

        if (changed) {
            try {
                boolean wasStarted = realm.isStarted();
                if (wasStarted)
                    realm.stop();
                realm.init();
                if (wasStarted)
                    realm.start();
                saveHubConfigurationQuietly();
            } catch (SensorHubException e) {
                log.warn("Could not refresh BasicSecurityRealm after seeding default OSCAR roles", e);
            }
        }
    }

    private static boolean ensureRoleDenies(RoleConfig role, String... requiredDenies) {
        if (role == null || requiredDenies == null) {
            return false;
        }
        if (role.deny == null) {
            role.deny = new ArrayList<>();
        }
        boolean modified = false;
        for (String perm : requiredDenies) {
            if (!role.deny.contains(perm)) {
                role.deny.add(perm);
                modified = true;
            }
        }
        return modified;
    }

    private static RoleConfig findRole(BasicSecurityRealmConfig cfg, String roleId) {
        if (cfg.roles == null)
            return null;
        for (RoleConfig r : cfg.roles) {
            if (roleId.equals(r.roleID))
                return r;
        }
        return null;
    }

    private static UserConfig findRealmUser(BasicSecurityRealmConfig cfg, String userId) {
        if (cfg.users == null)
            return null;
        for (UserConfig u : cfg.users) {
            if (userId.equals(u.userID))
                return u;
        }
        return null;
    }

    private void loadFromDisk() {
        if (storeFile == null || !Files.isRegularFile(storeFile))
            return;
        try {
            String raw = Files.readString(storeFile, StandardCharsets.UTF_8);
            PersistedRoot root = GSON.fromJson(raw, PersistedRoot.class);
            if (root == null)
                return;
            if (root.users != null) {
                for (Map.Entry<String, UserProfileRecord> e : root.users.entrySet()) {
                    UserProfileRecord rec = e.getValue();
                    if (rec == null)
                        continue;
                    if (rec.userId == null)
                        rec.userId = e.getKey();
                    if (rec.passkeyUserId == null || !PasswordHasher.isValidUnpaddedBase64Url(rec.passkeyUserId))
                        rec.passkeyUserId = PasswordHasher.randomBase64Url(32);
                    if (rec.allowedViews == null)
                        rec.allowedViews = new ArrayList<>();
                    if (rec.passkeys == null)
                        rec.passkeys = new ArrayList<>();
                    profiles.put(rec.userId, rec);
                }
            }
            if (persistSessions && root.sessions != null) {
                sessionsByHash.putAll(root.sessions);
            }
            if (root.federationTokens != null) {
                for (FederationTokenRecord tok : root.federationTokens.values()) {
                    if (tok != null && tok.id != null && tok.tokenSha256 != null) {
                        federationTokensById.put(tok.id, tok);
                        federationTokensByHash.put(tok.tokenSha256, tok);
                    }
                }
            }
            if (root.mobileTokens != null) {
                for (MobileTokenRecord tok : root.mobileTokens.values()) {
                    if (tok != null && tok.id != null && tok.tokenSha256 != null && tok.laneKey != null) {
                        mobileTokensById.put(tok.id, tok);
                        mobileTokensByHash.put(tok.tokenSha256, tok);
                    }
                }
            }
            if (root.enrollmentInvites != null) {
                long now = System.currentTimeMillis();
                for (EnrollmentInviteRecord inv : root.enrollmentInvites.values()) {
                    if (inv != null && inv.tokenSha256 != null && inv.username != null && inv.expiresAt > now) {
                        enrollmentInvitesByHash.put(inv.tokenSha256, inv);
                    }
                }
            }
        } catch (Exception e) {
            log.error("Failed to read OSCAR identity store from {}", storeFile, e);
        }
    }

    private synchronized void reconcileWithSecurityRealm() {
        IUserRegistry registry = safeUserRegistry();
        if (registry == null)
            return;
        long now = System.currentTimeMillis();
        boolean dirty = false;
        boolean realmDirty = false;
        Set<String> activeServiceUsers = new LinkedHashSet<>();
        for (FederationTokenRecord tok : federationTokensById.values()) {
            if (tok == null || tok.serviceUserId == null)
                continue;
            boolean expired = tok.expiresAt > 0 && now >= tok.expiresAt;
            if (tok.enabled && !expired) {
                activeServiceUsers.add(tok.serviceUserId);
            } else if (securityManager.getUserInfo(tok.serviceUserId) != null) {
                removeRealmUser(tok.serviceUserId);
                realmDirty = true;
            }
        }
        for (MobileTokenRecord tok : mobileTokensById.values()) {
            if (tok == null || tok.serviceUserId == null)
                continue;
            boolean expired = tok.expiresAt > 0 && now >= tok.expiresAt;
            if (tok.enabled && !expired) {
                activeServiceUsers.add(tok.serviceUserId);
            } else if (securityManager.getUserInfo(tok.serviceUserId) != null) {
                removeRealmUser(tok.serviceUserId);
                realmDirty = true;
            }
        }
        List<String> staleServiceUsers = new ArrayList<>();
        for (IUserInfo user : registry.values()) {
            if (user == null || user.getId() == null)
                continue;
            if (isInternalServiceUser(user.getId())) {
                if (!activeServiceUsers.contains(user.getId())) {
                    staleServiceUsers.add(user.getId());
                }
                continue;
            }
            UserProfileRecord profile = profiles.get(user.getId());
            if (profile == null) {
                profile = new UserProfileRecord();
                profile.userId = user.getId();
                profile.displayName = (user.getName() != null && !user.getName().isBlank())
                        ? user.getName()
                        : user.getId();
                profile.enabled = true;
                profile.mustChangePassword = false;
                profile.passkeyUserId = PasswordHasher.randomBase64Url(32);
                profile.createdAt = now;
                profiles.put(profile.userId, profile);
                dirty = true;
            } else if (!profile.enabled && user.getPassword() != null && !user.getPassword().isEmpty()) {
                // Lock live realm password for disabled accounts so direct MQTT/Basic auth cannot
                // authenticate while preserving the hash for future re-enable.
                profile.disabledRealmPassword = user.getPassword();
                upsertRealmUser(user.getId(), profile.displayName, "", getPrimaryRole(user.getId()));
                dirty = true;
                realmDirty = true;
            }
        }
        for (String staleSvc : staleServiceUsers) {
            removeRealmUser(staleSvc);
            realmDirty = true;
        }
        if (dirty)
            saveToDisk();
        if (realmDirty)
            saveHubConfigurationQuietly();
    }

    private IUserRegistry safeUserRegistry() {
        try {
            return securityManager != null ? securityManager.getUserRegistry() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public synchronized void saveToDisk() {
        if (storeFile == null)
            return;
        try {
            Path parent = storeFile.getParent();
            if (parent != null)
                Files.createDirectories(parent);

            PersistedRoot root = new PersistedRoot();
            List<String> sortedUsers = new ArrayList<>(profiles.keySet());
            sortedUsers.sort(String.CASE_INSENSITIVE_ORDER);
            for (String u : sortedUsers) {
                root.users.put(u, profiles.get(u));
            }
            if (persistSessions) {
                root.sessions.putAll(sessionsByHash);
            }
            for (FederationTokenRecord tok : federationTokensById.values()) {
                root.federationTokens.put(tok.id, tok);
            }
            for (MobileTokenRecord tok : mobileTokensById.values()) {
                root.mobileTokens.put(tok.id, tok);
            }
            long saveNow = System.currentTimeMillis();
            for (EnrollmentInviteRecord inv : enrollmentInvitesByHash.values()) {
                if (inv != null && inv.id != null && inv.expiresAt > saveNow) {
                    root.enrollmentInvites.put(inv.id, inv);
                }
            }

            Path tmp = storeFile.resolveSibling(storeFile.getFileName().toString() + ".tmp");
            Files.writeString(tmp, GSON.toJson(root) + "\n", StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(tmp, EnumSet.of(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystem in Windows local unit tests.
            }
            try {
                Files.move(tmp, storeFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, storeFile, StandardCopyOption.REPLACE_EXISTING);
            }
            lastSessionFlushAt = System.currentTimeMillis();
            diskWriteCount++;
        } catch (IOException e) {
            log.error("Failed to persist OSCAR identity store to {}", storeFile, e);
        }
    }

    long getDiskWriteCountForTesting() {
        return diskWriteCount;
    }

    private void saveHubConfigurationQuietly() {
        if (hub == null || hub.getModuleRegistry() == null)
            return;
        try {
            hub.getModuleRegistry().saveModulesConfiguration();
        } catch (Exception e) {
            log.warn("Could not save SensorHub configuration after user update", e);
        }
    }

    // -------------------------------------------------------------------------
    // Rate Limiting
    // -------------------------------------------------------------------------

    public boolean isRateLimited(String remoteAddr, String username) {
        long now = System.currentTimeMillis();
        return isBucketBlocked(rateBuckets.get("ip:" + safeKey(remoteAddr)), now)
                || (username != null && isBucketBlocked(rateBuckets.get("user:" + safeKey(username.toLowerCase(Locale.ROOT))), now));
    }

    private static boolean isBucketBlocked(RateBucket b, long now) {
        if (b == null)
            return false;
        synchronized (b) {
            return b.blockedUntil > now;
        }
    }

    public void recordAuthFailure(String remoteAddr, String username) {
        long now = System.currentTimeMillis();
        incrementBucket("ip:" + safeKey(remoteAddr), now);
        if (username != null && !username.isBlank()) {
            incrementBucket("user:" + safeKey(username.toLowerCase(Locale.ROOT)), now);
        }
        if (rateBuckets.size() > 2048) {
            rateBuckets.entrySet().removeIf(e -> {
                synchronized (e.getValue()) {
                    return now - e.getValue().windowStartedAt > RATE_LIMIT_WINDOW_MILLIS
                            && e.getValue().blockedUntil <= now;
                }
            });
        }
    }

    private static final long STATELESS_LAST_LOGIN_SAVE_INTERVAL_MILLIS = 300_000L;

    public synchronized void recordAuthSuccess(String remoteAddr, String username) {
        if (username != null) {
            rateBuckets.remove("user:" + safeKey(username.toLowerCase(Locale.ROOT)));
            UserProfileRecord profile = ensureProfileNoSaveLocked(username);
            profile.lastLoginAt = System.currentTimeMillis();
            saveToDisk();
        }
    }

    /**
     * Records a successful stateless authentication (e.g. HTTP Basic API polling) by clearing
     * per-user rate-limit failures without creating a persisted browser session. Throttles
     * {@code lastLoginAt} persistence to avoid rewriting {@code oscar-identity.json} on every
     * short-TTL credential verification.
     */
    public synchronized void recordStatelessAuthSuccess(String remoteAddr, String username) {
        if (username == null)
            return;
        if (securityManager != null && securityManager.getUserInfo(username) == null)
            return;
        UserProfileRecord existing = profiles.get(username);
        if (existing != null && !existing.enabled)
            return;
        rateBuckets.remove("user:" + safeKey(username.toLowerCase(Locale.ROOT)));
        long now = System.currentTimeMillis();
        UserProfileRecord profile = ensureProfileNoSaveLocked(username);
        if (now - profile.lastLoginAt >= STATELESS_LAST_LOGIN_SAVE_INTERVAL_MILLIS) {
            profile.lastLoginAt = now;
            saveToDisk();
        }
    }

    /**
     * Atomically records authentication success (clearing user rate-limit failures and updating
     * {@code lastLoginAt}) and creates the persisted session in a single atomic disk write,
     * eliminating the double-write penalty during login.
     */
    public synchronized String recordAuthSuccessAndCreateSession(
            String remoteAddr,
            String previousRawToken,
            String username,
            boolean keepSignedIn) {
        long now = System.currentTimeMillis();
        if (username != null) {
            rateBuckets.remove("user:" + safeKey(username.toLowerCase(Locale.ROOT)));
            UserProfileRecord profile = ensureProfileNoSaveLocked(username);
            profile.lastLoginAt = now;
        }
        String rawToken = insertSessionLocked(previousRawToken, username, now, keepSignedIn);
        if (username != null || persistSessions) {
            saveToDisk();
        }
        return rawToken;
    }

    private void incrementBucket(String key, long now) {
        RateBucket b = rateBuckets.computeIfAbsent(key, k -> new RateBucket());
        synchronized (b) {
            if (now - b.windowStartedAt > RATE_LIMIT_WINDOW_MILLIS) {
                b.failures = 0;
                b.windowStartedAt = now;
            }
            b.failures++;
            if (b.failures >= RATE_LIMIT_MAX_FAILURES) {
                b.blockedUntil = now + RATE_LIMIT_COOLDOWN_MILLIS;
            }
        }
    }

    private static String safeKey(String raw) {
        return raw == null ? "unknown" : raw.trim();
    }

    // -------------------------------------------------------------------------
    // Sessions (SHA-256 hashed on disk)
    // -------------------------------------------------------------------------

    public static final int MAX_SESSIONS_PER_USER = 64;

    public synchronized String createSession(String previousRawToken, String username, boolean keepSignedIn) {
        String rawToken = insertSessionLocked(previousRawToken, username, System.currentTimeMillis(), keepSignedIn);
        if (persistSessions)
            saveToDisk();
        return rawToken;
    }

    private String insertSessionLocked(String previousRawToken, String username, long now, boolean keepSignedIn) {
        if (previousRawToken != null && !previousRawToken.isEmpty()) {
            sessionsByHash.remove(PasswordHasher.sha256Hex(previousRawToken));
        }
        String rawToken = PasswordHasher.randomBase64Url(32);
        String tokenHash = PasswordHasher.sha256Hex(rawToken);
        sessionsByHash.put(tokenHash, new PersistedSession(tokenHash, username, now, keepSignedIn));
        evictExcessSessionsForUser(username, tokenHash);
        return rawToken;
    }

    private void evictExcessSessionsForUser(String username, String keepTokenHash) {
        if (username == null)
            return;
        List<PersistedSession> userSessions = new ArrayList<>();
        for (PersistedSession s : sessionsByHash.values()) {
            if (username.equals(s.username)) {
                userSessions.add(s);
            }
        }
        if (userSessions.size() <= MAX_SESSIONS_PER_USER)
            return;
        userSessions.sort(Comparator.comparingLong(s -> s.lastAccessAt));
        int toRemove = userSessions.size() - MAX_SESSIONS_PER_USER;
        for (PersistedSession candidate : userSessions) {
            if (toRemove <= 0)
                break;
            if (candidate.tokenHash.equals(keepTokenHash))
                continue;
            if (sessionsByHash.remove(candidate.tokenHash) != null) {
                toRemove--;
            }
        }
    }

    public PersistedSession validateAndTouchSession(String rawToken,
                                                    long idleTimeoutMillis,
                                                    long absoluteTimeoutMillis) {
        if (rawToken == null || rawToken.isEmpty() || rawToken.length() > 256)
            return null;
        String tokenHash = PasswordHasher.sha256Hex(rawToken);
        PersistedSession session = sessionsByHash.get(tokenHash);
        if (session == null)
            return null;

        long now = System.currentTimeMillis();
        if (isInternalServiceUser(session.username)
                || session.isExpired(now, idleTimeoutMillis, absoluteTimeoutMillis)
                || !isUserActive(session.username)) {
            sessionsByHash.remove(tokenHash);
            if (persistSessions)
                saveToDisk();
            return null;
        }

        session.lastAccessAt = now;
        if (persistSessions && now - lastSessionFlushAt >= SESSION_ACCESS_FLUSH_INTERVAL_MILLIS) {
            saveToDisk();
        }
        return session;
    }

    public void removeSession(String rawToken) {
        if (rawToken == null || rawToken.isEmpty())
            return;
        if (sessionsByHash.remove(PasswordHasher.sha256Hex(rawToken)) != null && persistSessions) {
            saveToDisk();
        }
    }

    public int revokeSessionsForUser(String username, String exceptRawToken) {
        String keepHash = (exceptRawToken != null && !exceptRawToken.isEmpty())
                ? PasswordHasher.sha256Hex(exceptRawToken)
                : null;
        int[] removed = {0};
        sessionsByHash.entrySet().removeIf(e -> {
            if (username.equals(e.getValue().username) && !e.getKey().equals(keepHash)) {
                removed[0]++;
                return true;
            }
            return false;
        });
        if (removed[0] > 0 && persistSessions)
            saveToDisk();
        return removed[0];
    }

    public int countActiveSessionsForUser(String username, long idleTimeoutMillis, long absoluteTimeoutMillis) {
        long now = System.currentTimeMillis();
        int count = 0;
        for (PersistedSession s : sessionsByHash.values()) {
            if (username.equals(s.username) && !s.isExpired(now, idleTimeoutMillis, absoluteTimeoutMillis))
                count++;
        }
        return count;
    }

    public void pruneExpiredSessions(long idleTimeoutMillis, long absoluteTimeoutMillis) {
        long now = System.currentTimeMillis();
        boolean removed = sessionsByHash.entrySet().removeIf(entry ->
                isInternalServiceUser(entry.getValue().username)
                        || entry.getValue().isExpired(now, idleTimeoutMillis, absoluteTimeoutMillis)
                        || !isUserActive(entry.getValue().username));
        boolean removedInvites = enrollmentInvitesByHash.entrySet().removeIf(entry ->
                entry.getValue().expiresAt <= now || !isUserActive(entry.getValue().username));
        boolean purgedFedRealm = purgeInactiveFederationRealmUsers(now);
        if ((removed || removedInvites) && persistSessions)
            saveToDisk();
        if (purgedFedRealm)
            saveHubConfigurationQuietly();
    }

    private synchronized boolean purgeInactiveFederationRealmUsers(long now) {
        boolean changed = false;
        for (FederationTokenRecord rec : federationTokensById.values()) {
            if (rec == null || rec.serviceUserId == null)
                continue;
            boolean expired = rec.expiresAt > 0 && now >= rec.expiresAt;
            if ((!rec.enabled || expired) && securityManager != null
                    && securityManager.getUserInfo(rec.serviceUserId) != null) {
                removeRealmUser(rec.serviceUserId);
                changed = true;
            }
        }
        for (MobileTokenRecord rec : mobileTokensById.values()) {
            if (rec == null || rec.serviceUserId == null)
                continue;
            boolean expired = rec.expiresAt > 0 && now >= rec.expiresAt;
            if ((!rec.enabled || expired) && securityManager != null
                    && securityManager.getUserInfo(rec.serviceUserId) != null) {
                removeRealmUser(rec.serviceUserId);
                changed = true;
            }
        }
        return changed;
    }

    public int revokeEnrollmentInvitesForUser(String username) {
        if (username == null || username.isEmpty())
            return 0;
        int[] removed = {0};
        enrollmentInvitesByHash.entrySet().removeIf(entry -> {
            if (username.equals(entry.getValue().username)) {
                removed[0]++;
                return true;
            }
            return false;
        });
        return removed[0];
    }

    public void closeInMemory() {
        challenges.clear();
        if (!persistSessions)
            sessionsByHash.clear();
    }

    // -------------------------------------------------------------------------
    // User Profiles, Roles & Passwords
    // -------------------------------------------------------------------------

    public boolean isUserActive(String username) {
        if (username == null || username.isEmpty())
            return false;
        if (securityManager.getUserInfo(username) == null)
            return false;
        UserProfileRecord profile = profiles.get(username);
        return profile == null || profile.enabled;
    }

    /**
     * Maps a typed sign-in name to the stored account name. Accounts keep the letter case
     * they were created with, but people type them in any case ("mike" for "Mike"). An
     * exact match wins; otherwise the one account whose name differs only in case is used.
     * The input is returned unchanged when no account, or more than one, matches, so the
     * caller fails exactly as before.
     */
    public String resolveUsername(String typed) {
        if (typed == null || typed.isEmpty() || securityManager == null)
            return typed;
        if (securityManager.getUserInfo(typed) != null)
            return typed;
        String match = findCaseInsensitiveUser(typed);
        return match != null ? match : typed;
    }

    /** The one human account whose name equals {@code username} ignoring case, or null. */
    private String findCaseInsensitiveUser(String username) {
        IUserRegistry registry = safeUserRegistry();
        if (registry == null)
            return null;
        String match = null;
        for (String id : registry.keySet()) {
            if (id == null || isInternalServiceUser(id) || !id.equalsIgnoreCase(username))
                continue;
            if (match != null)
                return null;
            match = id;
        }
        return match;
    }

    public synchronized UserProfileRecord ensureProfile(String username) {
        boolean[] mutated = {false};
        UserProfileRecord profile = ensureProfileNoSaveLocked(username, mutated);
        if (mutated[0]) {
            saveToDisk();
        }
        return profile;
    }

    private UserProfileRecord ensureProfileNoSaveLocked(String username) {
        return ensureProfileNoSaveLocked(username, null);
    }

    private UserProfileRecord ensureProfileNoSaveLocked(String username, boolean[] mutated) {
        UserProfileRecord existing = profiles.get(username);
        if (existing != null) {
            if (existing.passkeyUserId == null || !PasswordHasher.isValidUnpaddedBase64Url(existing.passkeyUserId)) {
                existing.passkeyUserId = PasswordHasher.randomBase64Url(32);
                if (mutated != null)
                    mutated[0] = true;
            }
            return existing;
        }
        IUserInfo info = securityManager != null ? securityManager.getUserInfo(username) : null;
        UserProfileRecord created = new UserProfileRecord();
        created.userId = username;
        created.displayName = (info != null && info.getName() != null && !info.getName().isBlank())
                ? info.getName()
                : username;
        created.enabled = true;
        created.mustChangePassword = false;
        created.passkeyUserId = PasswordHasher.randomBase64Url(32);
        created.createdAt = System.currentTimeMillis();
        profiles.put(username, created);
        if (mutated != null)
            mutated[0] = true;
        return created;
    }

    public UserProfileRecord getProfile(String username) {
        return username == null ? null : profiles.get(username);
    }

    public Set<String> getUserRoles(String username) {
        IUserInfo info = securityManager != null ? securityManager.getUserInfo(username) : null;
        if (info == null || info.getRoles() == null)
            return Collections.emptySet();
        return new LinkedHashSet<>(info.getRoles());
    }

    public String getPrimaryRole(String username) {
        Set<String> roles = getUserRoles(username);
        if (roles.contains(ROLE_ADMIN))
            return ROLE_ADMIN;
        if (roles.contains(ROLE_OPERATOR))
            return ROLE_OPERATOR;
        if (roles.contains(ROLE_VIEWER))
            return ROLE_VIEWER;
        return roles.isEmpty() ? ROLE_VIEWER : roles.iterator().next();
    }

    public boolean isAdmin(String username) {
        return getUserRoles(username).contains(ROLE_ADMIN);
    }

    public boolean canAdjudicate(String username) {
        Set<String> roles = getUserRoles(username);
        return roles.contains(ROLE_ADMIN) || roles.contains(ROLE_OPERATOR);
    }

    public static void validateNewPassword(String password) {
        if (password == null || password.length() < 14)
            throw new IllegalArgumentException("Password must be at least 14 characters long");
        if (password.length() > 512)
            throw new IllegalArgumentException("Password must not exceed 512 characters");
    }

    public static List<String> sanitizeAllowedViews(Collection<String> rawViews) {
        if (rawViews == null || rawViews.isEmpty())
            return new ArrayList<>();
        Set<String> unique = new LinkedHashSet<>();
        for (String v : rawViews) {
            if (v == null)
                continue;
            String normalized = v.trim().toLowerCase(Locale.ROOT);
            if (normalized.isEmpty())
                continue;
            if (!VIEW_KEY_PATTERN.matcher(normalized).matches())
                throw new IllegalArgumentException("Invalid Operational View key: " + v);
            unique.add(normalized);
        }
        return new ArrayList<>(unique);
    }

    public static String normalizeRoleFlexible(String role) {
        if (role == null || role.trim().isEmpty())
            return ROLE_OPERATOR;
        String cleaned = role.trim().toLowerCase(Locale.ROOT);
        switch (cleaned) {
            case ROLE_ADMIN:
            case "administrator":
            case "supervisor":
                return ROLE_ADMIN;
            case ROLE_OPERATOR:
            case "op":
            case "adjudicator":
            case "inspector":
                return ROLE_OPERATOR;
            case ROLE_VIEWER:
            case "readonly":
            case "read-only":
            case "auditor":
            case "guest":
                return ROLE_VIEWER;
            default:
                throw new IllegalArgumentException("Role must be admin, operator, or viewer (got '" + role + "')");
        }
    }

    private static String normalizeRole(String role) {
        if (role == null)
            throw new IllegalArgumentException("Role is required");
        return normalizeRoleFlexible(role);
    }

    /**
     * The roles an administrator may give a local account from the Users page: the three
     * built-in roles, or {@link #ROLE_MOBILE_INGEST} for an OSCAR-MIKE phone. Federation tokens,
     * SSO and bulk enrollment keep to the built-in roles ({@link #normalizeRoleFlexible}).
     */
    private String normalizeLocalAccountRole(String role) {
        if (role != null) {
            String cleaned = role.trim().toLowerCase(Locale.ROOT);
            if (ROLE_MOBILE_INGEST.equals(cleaned) || "phone".equals(cleaned) || "phone-upload".equals(cleaned)) {
                BasicSecurityRealm realm = findBasicRealm();
                if (realm != null && realm.getConfiguration() != null
                        && findRole(realm.getConfiguration(), ROLE_MOBILE_INGEST) == null)
                    throw new IllegalArgumentException("This node's security realm has no '" + ROLE_MOBILE_INGEST
                            + "' role, so it cannot take phone uploads. Add the role to config.json first.");
                return ROLE_MOBILE_INGEST;
            }
        }
        return normalizeRole(role);
    }

    /** Whether {@code role} is the phone upload role, whose account cannot use the web UI. */
    public static boolean isPhoneUploadRole(String role) {
        return ROLE_MOBILE_INGEST.equals(role);
    }

    public synchronized CreatedOrResetUserResult createUser(String username,
                                                            String displayName,
                                                            String role,
                                                            Collection<String> allowedViews,
                                                            String explicitPassword,
                                                            boolean mustChangePassword) {
        if (username == null || !USERNAME_PATTERN.matcher(username.trim()).matches())
            throw new IllegalArgumentException("Username must be 2–64 characters using letters, numbers, '.', '_', '@', or '-'");
        String cleanUser = username.trim();
        if (isInternalServiceUser(cleanUser))
            throw new IllegalArgumentException("Prefixes 'svc-fed-' and 'svc-mob-' are reserved for internal service tokens");

        if (securityManager.getUserInfo(cleanUser) != null)
            throw new IllegalArgumentException("User already exists: " + cleanUser);
        String caseVariant = findCaseInsensitiveUser(cleanUser);
        if (caseVariant != null)
            throw new IllegalArgumentException("User already exists: " + caseVariant
                    + " (usernames are not case-sensitive at sign-in)");

        String normalizedRole = normalizeLocalAccountRole(role);
        boolean phoneAccount = isPhoneUploadRole(normalizedRole);
        // A phone only uploads to its lane: operational views do not apply to it.
        List<String> sanitizedViews = phoneAccount ? new ArrayList<>() : sanitizeAllowedViews(allowedViews);
        String generatedPassword = null;
        String rawPassword;
        if (explicitPassword == null || explicitPassword.isBlank()) {
            generatedPassword = PasswordHasher.generateTemporaryPassword();
            rawPassword = generatedPassword;
            mustChangePassword = true;
        } else {
            validateNewPassword(explicitPassword);
            rawPassword = explicitPassword;
        }

        if (phoneAccount) {
            // OSCAR-MIKE signs in with Basic credentials and has no way to change a password, so
            // a forced change would lock the phone out. The admin types this password into the app.
            mustChangePassword = false;
        }

        String hashed = PasswordHasher.hashPassword(rawPassword);
        String cleanDisplay = (displayName == null || displayName.isBlank()) ? cleanUser : displayName.trim();
        if (cleanDisplay.length() > 128)
            cleanDisplay = cleanDisplay.substring(0, 128);

        upsertRealmUser(cleanUser, cleanDisplay, hashed, normalizedRole);

        UserProfileRecord profile = new UserProfileRecord();
        profile.userId = cleanUser;
        profile.displayName = cleanDisplay;
        profile.enabled = true;
        profile.mustChangePassword = mustChangePassword;
        profile.passkeyUserId = PasswordHasher.randomBase64Url(32);
        profile.allowedViews = sanitizedViews;
        profile.authSource = "local";
        profile.createdAt = System.currentTimeMillis();
        profiles.put(cleanUser, profile);
        saveToDisk();
        saveHubConfigurationQuietly();
        return new CreatedOrResetUserResult(profile, normalizedRole, generatedPassword);
    }

    /**
     * Resolves an incoming external SSO username against existing accounts and fails closed
     * with {@link LocalAccountCollisionException} if it collides (case-insensitively) with
     * an existing local OSCAR account (preventing local admin takeover via IdP collision).
     */
    public synchronized String resolveExternalSsoUsernameOrRejectCollision(String username) {
        if (username == null || username.isBlank())
            throw new IllegalArgumentException("External SSO username is required");
        String clean = username.trim();
        if (isInternalServiceUser(clean))
            throw new SecurityException("Internal service usernames cannot authenticate via SSO");

        String resolved = resolveUsername(clean);
        IUserInfo existing = securityManager != null ? securityManager.getUserInfo(resolved) : null;
        if (existing != null) {
            UserProfileRecord currentProfile = profiles.get(resolved);
            if (currentProfile == null || !isExternalSsoAuthSource(currentProfile.authSource)) {
                throw new LocalAccountCollisionException(
                        "External SSO sign-in rejected: username '" + clean
                                + "' collides with an existing local OSCAR account. Sign in locally or use a distinct SSO username.");
            }
            return resolved;
        }
        return clean;
    }

    public synchronized UserProfileRecord provisionOrSyncExternalUser(String username,
                                                                      String displayName,
                                                                      String role,
                                                                      String authSource) {
        if (!isExternalSsoAuthSource(authSource))
            throw new IllegalArgumentException("Unsupported external authSource: " + authSource);
        String canonicalUsername = resolveExternalSsoUsernameOrRejectCollision(username);
        String normalizedRole = normalizeRole(role);
        IUserInfo existing = securityManager.getUserInfo(canonicalUsername);
        String cleanDisplay = (displayName == null || displayName.isBlank()) ? canonicalUsername : displayName.trim();
        if (existing == null) {
            String unguessable = PasswordHasher.hashPassword(PasswordHasher.randomBase64Url(32));
            upsertRealmUser(canonicalUsername, cleanDisplay, unguessable, normalizedRole);
        } else {
            upsertRealmUser(canonicalUsername, cleanDisplay, existing.getPassword(), normalizedRole);
        }
        UserProfileRecord profile = ensureProfile(canonicalUsername);
        if (displayName != null && !displayName.isBlank())
            profile.displayName = cleanDisplay;
        if (existing == null)
            profile.authSource = authSource.trim().toLowerCase(Locale.ROOT);
        saveToDisk();
        saveHubConfigurationQuietly();
        return profile;
    }

    public synchronized UserProfileRecord updateUser(String actorUsername,
                                                     String targetUsername,
                                                     String displayName,
                                                     String role,
                                                     Boolean enabled,
                                                     Collection<String> allowedViews) {
        IUserInfo existing = securityManager.getUserInfo(targetUsername);
        if (existing == null || isInternalServiceUser(targetUsername))
            throw new IllegalArgumentException("User not found: " + targetUsername);

        UserProfileRecord profile = ensureProfile(targetUsername);
        String previousRole = getPrimaryRole(targetUsername);
        String newRole = role != null ? normalizeLocalAccountRole(role) : previousRole;
        boolean newEnabled = enabled != null ? enabled : profile.enabled;

        if (!newEnabled && targetUsername.equals(actorUsername))
            throw new IllegalArgumentException("You cannot disable your own active administrator account");

        boolean wasActiveAdmin = profile.enabled && isAdmin(targetUsername);
        boolean willBeActiveAdmin = newEnabled && ROLE_ADMIN.equals(newRole);
        if (wasActiveAdmin && !willBeActiveAdmin && countActiveAdmins() <= 1)
            throw new IllegalArgumentException("Cannot remove or disable the last active Administrator account");

        String cleanDisplay = (displayName != null && !displayName.isBlank())
                ? displayName.trim()
                : profile.displayName;
        if (cleanDisplay.length() > 128)
            cleanDisplay = cleanDisplay.substring(0, 128);

        String effectiveRealmPassword;
        if (!newEnabled) {
            if (existing.getPassword() != null && !existing.getPassword().isEmpty()) {
                profile.disabledRealmPassword = existing.getPassword();
            }
            effectiveRealmPassword = "";
        } else {
            if ((existing.getPassword() == null || existing.getPassword().isEmpty())
                    && profile.disabledRealmPassword != null && !profile.disabledRealmPassword.isEmpty()) {
                effectiveRealmPassword = profile.disabledRealmPassword;
            } else {
                effectiveRealmPassword = existing.getPassword();
            }
            profile.disabledRealmPassword = null;
        }

        upsertRealmUser(targetUsername, cleanDisplay, effectiveRealmPassword, newRole);
        profile.displayName = cleanDisplay;
        profile.enabled = newEnabled;
        if (allowedViews != null || isPhoneUploadRole(newRole)) {
            profile.allowedViews = ROLE_ADMIN.equals(newRole) || isPhoneUploadRole(newRole) || allowedViews == null
                    ? new ArrayList<>()
                    : sanitizeAllowedViews(allowedViews);
        }
        if (isPhoneUploadRole(newRole)) {
            profile.mustChangePassword = false;
            if (profile.passkeys != null && !profile.passkeys.isEmpty()) {
                profile.passkeys = new ArrayList<>();
            }
            revokeEnrollmentInvitesForUser(targetUsername);
            if (!isPhoneUploadRole(previousRole)) {
                revokeSessionsForUser(targetUsername, null);
            }
        }
        if (!newEnabled) {
            revokeEnrollmentInvitesForUser(targetUsername);
            revokeSessionsForUser(targetUsername, null);
        }
        saveToDisk();
        saveHubConfigurationQuietly();
        return profile;
    }

    public synchronized CreatedOrResetUserResult adminResetPassword(String targetUsername,
                                                                    String explicitPassword,
                                                                    boolean mustChangePassword) {
        IUserInfo existing = securityManager.getUserInfo(targetUsername);
        if (existing == null || isInternalServiceUser(targetUsername))
            throw new IllegalArgumentException("User not found: " + targetUsername);
        UserProfileRecord profile = ensureProfile(targetUsername);
        if (isExternalSsoAuthSource(profile.authSource))
            throw new SecurityException("Cannot set a local password for an external SSO account (" + profile.authSource + ")");

        String generatedPassword = null;
        String rawPassword;
        if (explicitPassword == null || explicitPassword.isBlank()) {
            generatedPassword = PasswordHasher.generateTemporaryPassword();
            rawPassword = generatedPassword;
            mustChangePassword = true;
        } else {
            validateNewPassword(explicitPassword);
            rawPassword = explicitPassword;
        }

        String hashed = PasswordHasher.hashPassword(rawPassword);
        String currentRole = getPrimaryRole(targetUsername);
        if (isPhoneUploadRole(currentRole))
            mustChangePassword = false; // the phone cannot change it; the admin enters it in OSCAR-MIKE
        if (profile.enabled) {
            profile.disabledRealmPassword = null;
            upsertRealmUser(targetUsername, profile.displayName, hashed, currentRole);
        } else {
            profile.disabledRealmPassword = hashed;
            upsertRealmUser(targetUsername, profile.displayName, "", currentRole);
        }
        profile.mustChangePassword = mustChangePassword;
        revokeSessionsForUser(targetUsername, null);
        saveToDisk();
        saveHubConfigurationQuietly();
        return new CreatedOrResetUserResult(profile, currentRole, generatedPassword);
    }

    public boolean consumePendingBreakGlassReset() {
        if (storeFile == null)
            return false;
        Path moduleData = storeFile.getParent();
        if (moduleData == null)
            return false;
        Path reqFile = moduleData.resolve(BreakGlassAdminResetTool.REQUEST_FILENAME);
        if (!Files.isRegularFile(reqFile))
            return false;

        synchronized (this) {
            if (!Files.isRegularFile(reqFile))
                return false;
            String reqId = "";
            try {
                String raw = Files.readString(reqFile, StandardCharsets.UTF_8);
                Files.deleteIfExists(reqFile);
                com.google.gson.JsonObject req = com.google.gson.JsonParser.parseString(raw).getAsJsonObject();
                reqId = BreakGlassAdminResetTool.optStr(req, "requestId");
                String username = BreakGlassAdminResetTool.optStr(req, "username").trim();
                String passwordHash = BreakGlassAdminResetTool.optStr(req, "passwordHash").trim();
                boolean mustChange = req.has("mustChangePassword") && req.get("mustChangePassword").getAsBoolean();
                String hostActor = BreakGlassAdminResetTool.optStr(req, "hostActor").trim();
                if (hostActor.isEmpty())
                    hostActor = "host-admin";

                BreakGlassAdminResetTool.validateTargetUsername(username);
                if (!PasswordHasher.isSupportedPbkdf2Hash(passwordHash))
                    throw new IllegalArgumentException("Break-glass passwordHash must be a valid PBKDF2 hash");

                IUserInfo existing = securityManager != null ? securityManager.getUserInfo(username) : null;
                String targetRole = (existing != null && !"admin".equals(username))
                        ? getPrimaryRole(username)
                        : ROLE_ADMIN;
                UserProfileRecord profile = ensureProfile(username);
                if (existing == null && "admin".equals(username))
                    profile.displayName = "Administrator";

                upsertRealmUser(username, profile.displayName, passwordHash, targetRole);
                profile.enabled = true;
                profile.disabledRealmPassword = null;
                profile.mustChangePassword = mustChange;
                profile.authSource = "local";
                rateBuckets.clear();
                int revoked = revokeSessionsForUser(username, null);
                saveToDisk();
                saveHubConfigurationQuietly();

                String nowIso = java.time.Instant.now().toString();
                BreakGlassAdminResetTool.appendAuditRecord(
                        moduleData.resolve(BreakGlassAdminResetTool.AUDIT_LOG_FILENAME),
                        reqId,
                        username,
                        hostActor,
                        revoked,
                        "live",
                        nowIso);
                if (log != null) {
                    log.warn("[SECURITY BREAK-GLASS] Local password reset applied for user '{}' by '{}' "
                            + "(revoked {} active session(s))", username, hostActor, revoked);
                }

                Map<String, Object> ack = new LinkedHashMap<>();
                ack.put("requestId", reqId);
                ack.put("username", username);
                ack.put("revokedSessions", revoked);
                ack.put("appliedAt", nowIso);
                BreakGlassAdminResetTool.writeAtomic0600(
                        moduleData.resolve(BreakGlassAdminResetTool.ACK_FILENAME),
                        GSON.toJson(ack));
                return true;
            } catch (Exception e) {
                if (log != null) {
                    log.error("Failed processing break-glass password reset request", e);
                }
                if (!reqId.isEmpty()) {
                    try {
                        Map<String, Object> errAck = new LinkedHashMap<>();
                        errAck.put("requestId", reqId);
                        errAck.put("error", e.getMessage() != null ? e.getMessage() : "Reset failed");
                        BreakGlassAdminResetTool.writeAtomic0600(
                                moduleData.resolve(BreakGlassAdminResetTool.ACK_FILENAME),
                                GSON.toJson(errAck));
                    } catch (IOException ignored) {
                    }
                }
                return false;
            }
        }
    }

    public synchronized void changeOwnPassword(String username,
                                               String currentPassword,
                                               String newPassword,
                                               String keepSessionRawToken) {
        if (isInternalServiceUser(username))
            throw new SecurityException("Internal service accounts cannot change passwords");
        if (isPhoneUploadRole(getPrimaryRole(username)))
            throw new SecurityException("Self-service password changes are disabled for mobile-ingest phone upload accounts");
        IUserInfo existing = securityManager.getUserInfo(username);
        if (existing == null)
            throw new IllegalArgumentException("User not found");
        UserProfileRecord profile = ensureProfile(username);
        if (isExternalSsoAuthSource(profile.authSource))
            throw new SecurityException("Local password changes are disabled for external SSO accounts");
        boolean hasCurrent = currentPassword != null && !currentPassword.isEmpty();
        if (!profile.mustChangePassword || hasCurrent) {
            if (!hasCurrent || !PasswordHasher.verifyPassword(existing.getPassword(), currentPassword))
                throw new SecurityException("Current password is incorrect");
        }
        validateNewPassword(newPassword);

        String hashed = PasswordHasher.hashPassword(newPassword);
        upsertRealmUser(username, profile.displayName, hashed, getPrimaryRole(username));
        profile.mustChangePassword = false;
        revokeEnrollmentInvitesForUser(username);
        revokeSessionsForUser(username, keepSessionRawToken);
        saveToDisk();
        saveHubConfigurationQuietly();
    }

    public synchronized void completeForcedPasswordChange(String username,
                                                          String newPassword,
                                                          String keepSessionRawToken) {
        completeForcedPasswordChange(username, null, newPassword, keepSessionRawToken);
    }

    public synchronized void completeForcedPasswordChange(String username,
                                                          String currentPassword,
                                                          String newPassword,
                                                          String keepSessionRawToken) {
        if (isInternalServiceUser(username))
            throw new SecurityException("Internal service accounts cannot change passwords");
        if (isPhoneUploadRole(getPrimaryRole(username)))
            throw new SecurityException("Self-service password changes are disabled for mobile-ingest phone upload accounts");
        IUserInfo existing = securityManager.getUserInfo(username);
        if (existing == null)
            throw new IllegalArgumentException("User not found");
        UserProfileRecord profile = ensureProfile(username);
        if (isExternalSsoAuthSource(profile.authSource))
            throw new SecurityException("Local password changes are disabled for external SSO accounts");
        if (!profile.mustChangePassword) {
            if (currentPassword == null || currentPassword.isEmpty()
                    || !PasswordHasher.verifyPassword(existing.getPassword(), currentPassword)) {
                throw new SecurityException("Current password is required and must be valid");
            }
        } else if (currentPassword != null && !currentPassword.isEmpty()
                && !PasswordHasher.verifyPassword(existing.getPassword(), currentPassword)) {
            throw new SecurityException("Current password is incorrect");
        }
        validateNewPassword(newPassword);

        String hashed = PasswordHasher.hashPassword(newPassword);
        upsertRealmUser(username, profile.displayName, hashed, getPrimaryRole(username));
        profile.mustChangePassword = false;
        revokeEnrollmentInvitesForUser(username);
        revokeSessionsForUser(username, keepSessionRawToken);
        saveToDisk();
        saveHubConfigurationQuietly();
    }

    /**
     * Transparently upgrades a verified local user's legacy password hash (for example
     * PBKDF2-HMAC-SHA1) to PBKDF2-HMAC-SHA256 (310,000 iterations) without disrupting
     * active sessions or requiring user intervention.
     */
    public synchronized boolean upgradePasswordHashIfNeeded(String username, String verifiedPlainPassword) {
        return upgradePasswordHashIfNeeded(username, verifiedPlainPassword, null) != null;
    }

    /**
     * Compare-and-swap variant of {@link #upgradePasswordHashIfNeeded(String, String)} that refuses
     * to overwrite empty/disabled realm passwords, disabled or SSO profiles, or hashes rotated
     * concurrently while verification was in flight.
     *
     * @return the newly persisted PBKDF2-HMAC-SHA256 hash if upgraded, or {@code null} otherwise
     */
    public synchronized String upgradePasswordHashIfNeeded(
            String username, String verifiedPlainPassword, String expectedStoredHash) {
        if (username == null || verifiedPlainPassword == null || verifiedPlainPassword.isEmpty()
                || isInternalServiceUser(username)) {
            return null;
        }
        IUserInfo existing = securityManager != null ? securityManager.getUserInfo(username) : null;
        String currentHash = existing != null ? existing.getPassword() : null;
        if (currentHash == null || currentHash.isEmpty() || !PasswordHasher.needsRehash(currentHash)) {
            return null;
        }
        if (expectedStoredHash != null && !MessageDigest.isEqual(
                expectedStoredHash.getBytes(StandardCharsets.UTF_8),
                currentHash.getBytes(StandardCharsets.UTF_8))) {
            return null;
        }
        UserProfileRecord profile = profiles.get(username);
        if (profile != null && (!profile.enabled || isExternalSsoAuthSource(profile.authSource))) {
            return null;
        }
        if (profile == null) {
            profile = ensureProfile(username);
            if (!profile.enabled || isExternalSsoAuthSource(profile.authSource)) {
                return null;
            }
        }
        String upgraded = PasswordHasher.hashPassword(verifiedPlainPassword);
        upsertRealmUser(username, profile.displayName, upgraded, getPrimaryRole(username));
        saveHubConfigurationQuietly();
        return upgraded;
    }

    public synchronized void deleteUser(String actorUsername, String targetUsername) {
        if (targetUsername == null || targetUsername.equals(actorUsername))
            throw new IllegalArgumentException("You cannot delete your own active account");
        IUserInfo existing = securityManager.getUserInfo(targetUsername);
        if (existing == null || isInternalServiceUser(targetUsername))
            throw new IllegalArgumentException("User not found: " + targetUsername);

        UserProfileRecord profile = profiles.get(targetUsername);
        boolean wasActiveAdmin = (profile == null || profile.enabled) && isAdmin(targetUsername);
        if (wasActiveAdmin && countActiveAdmins() <= 1)
            throw new IllegalArgumentException("Cannot delete the last active Administrator account");

        removeRealmUser(targetUsername);
        profiles.remove(targetUsername);
        revokeEnrollmentInvitesForUser(targetUsername);
        revokeSessionsForUser(targetUsername, null);
        saveToDisk();
        saveHubConfigurationQuietly();
    }

    private int countActiveAdmins() {
        IUserRegistry registry = safeUserRegistry();
        if (registry == null)
            return 0;
        int count = 0;
        for (IUserInfo u : registry.values()) {
            if (u == null || u.getId() == null || isInternalServiceUser(u.getId()))
                continue;
            if (u.getRoles() != null && u.getRoles().contains(ROLE_ADMIN)) {
                UserProfileRecord p = profiles.get(u.getId());
                if (p == null || p.enabled)
                    count++;
            }
        }
        return count;
    }

    private void upsertRealmUser(String userId, String displayName, String encodedPassword, String role) {
        BasicSecurityRealm realm = findBasicRealm();
        ModuleRegistry moduleReg = hub != null ? hub.getModuleRegistry() : null;

        UserConfig userCfg = null;
        if (realm != null && realm.getConfiguration() != null) {
            userCfg = findRealmUser(realm.getConfiguration(), userId);
            if (userCfg == null) {
                userCfg = new UserConfig();
                userCfg.userID = userId;
                realm.getConfiguration().users.add(userCfg);
            }
        } else {
            IUserRegistry existingRegistry = safeUserRegistry();
            IUserInfo existing = existingRegistry != null ? existingRegistry.get(userId) : null;
            if (existing instanceof UserConfig existingCfg) {
                userCfg = existingCfg;
            } else {
                userCfg = new UserConfig();
                userCfg.userID = userId;
            }
        }

        userCfg.name = displayName;
        userCfg.password = encodedPassword;
        if (isBuiltInRole(role)) {
            userCfg.roles.clear();
            userCfg.roles.add(role);
            userCfg.allow.clear();
            userCfg.deny.clear();
            applyRoleFallbackPermissions(userCfg, role);
        } else if (isPhoneUploadRole(role) && !List.of(ROLE_MOBILE_INGEST).equals(userCfg.roles)) {
            // Becoming a phone account: drop every other role and the built-in fallback grants
            // (an operator's "*"), so only the realm's mobile-ingest permissions apply.
            userCfg.roles.clear();
            userCfg.roles.add(role);
            userCfg.allow.clear();
            userCfg.deny.clear();
        } else if (!userCfg.roles.contains(role)) {
            // A custom role (for example the phones' mobile-ingest) carries its own narrow
            // permissions in the realm. Never widen it to the viewer fallback: keep its roles,
            // allow and deny lists exactly as configured.
            userCfg.roles.add(role);
        }
        if (moduleReg != null) {
            userCfg.refreshPermissionLists(moduleReg);
        }

        IUserRegistry registry = safeUserRegistry();
        if (registry != null) {
            registry.put(userId, userCfg);
        }
    }

    private static boolean isBuiltInRole(String role) {
        return ROLE_ADMIN.equals(role) || ROLE_OPERATOR.equals(role) || ROLE_VIEWER.equals(role);
    }

    private static void applyRoleFallbackPermissions(UserConfig userCfg, String role) {
        if (ROLE_ADMIN.equals(role)) {
            userCfg.allow.add("*");
        } else if (ROLE_OPERATOR.equals(role)) {
            userCfg.allow.add("*");
            userCfg.deny.add("webadmin[*]");
            userCfg.deny.add("csapi[*]/delete");
            userCfg.deny.add("csapi[*]/create/controls");
            userCfg.deny.add("csapi[*]/update/controls");
            userCfg.deny.add("csapi[*]/create/commands/laneRelayControl");
            userCfg.deny.add("bucketservice[*]/put/sitemap");
            userCfg.deny.add("bucketservice[*]/create/sitemap");
            userCfg.deny.add("bucketservice[*]/delete/sitemap");
            userCfg.deny.add("bucketservice[*]/get/spreadsheets");
            userCfg.deny.add("bucketservice[*]/list/spreadsheets");
            userCfg.deny.add("bucketservice[*]/put/spreadsheets");
            userCfg.deny.add("bucketservice[*]/create/spreadsheets");
            userCfg.deny.add("bucketservice[*]/delete/spreadsheets");
            userCfg.deny.add("bucketservice[*]/put/mobile");
            userCfg.deny.add("bucketservice[*]/create/mobile");
            userCfg.deny.add("bucketservice[*]/delete/mobile");
        } else {
            userCfg.allow.add("fileserver[*]");
            userCfg.allow.add("csapi[*]/get");
            userCfg.allow.add("csapi[*]/list");
            userCfg.allow.add("csapi[*]/stream");
            userCfg.allow.add("bucketservice[*]/get");
            userCfg.allow.add("bucketservice[*]/list");
            userCfg.deny.add("webadmin[*]");
            userCfg.deny.add("csapi[*]/create");
            userCfg.deny.add("csapi[*]/update");
            userCfg.deny.add("csapi[*]/delete");
            userCfg.deny.add("bucketservice[*]/get/spreadsheets");
            userCfg.deny.add("bucketservice[*]/list/spreadsheets");
            userCfg.deny.add("bucketservice[*]/put");
            userCfg.deny.add("bucketservice[*]/create");
            userCfg.deny.add("bucketservice[*]/delete");
        }
    }

    private void removeRealmUser(String userId) {
        BasicSecurityRealm realm = findBasicRealm();
        if (realm != null && realm.getConfiguration() != null && realm.getConfiguration().users != null) {
            realm.getConfiguration().users.removeIf(u -> userId.equals(u.userID));
        }
        IUserRegistry registry = safeUserRegistry();
        if (registry != null) {
            registry.remove(userId);
        }
    }

    public List<UserProfileRecord> listHumanUsers() {
        reconcileWithSecurityRealm();
        List<UserProfileRecord> out = new ArrayList<>();
        for (UserProfileRecord p : profiles.values()) {
            if (p != null && p.userId != null && !isInternalServiceUser(p.userId)
                    && securityManager.getUserInfo(p.userId) != null) {
                out.add(p);
            }
        }
        out.sort(Comparator.comparing(p -> p.userId, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    // -------------------------------------------------------------------------
    // Passkeys (WebAuthn Credentials)
    // -------------------------------------------------------------------------

    public record PasskeyMatch(UserProfileRecord user, PasskeyRecord credential) {}

    public PasskeyMatch findPasskeyByCredentialId(String credentialId) {
        if (!PasswordHasher.isValidUnpaddedBase64Url(credentialId))
            return null;
        for (UserProfileRecord user : profiles.values()) {
            if (user == null)
                continue;
            List<PasskeyRecord> passkeys = user.passkeys;
            if (passkeys == null)
                continue;
            for (PasskeyRecord pk : passkeys) {
                if (credentialId.equals(pk.id))
                    return new PasskeyMatch(user, pk);
            }
        }
        return null;
    }

    public synchronized PasskeyRecord registerPasskey(String username,
                                                      WebAuthnCodec.VerifiedRegistration verified,
                                                      String customName,
                                                      List<String> transports) {
        if (isPhoneUploadRole(getPrimaryRole(username)))
            throw new SecurityException("Passkeys are not supported for mobile-ingest phone upload accounts");
        if (findPasskeyByCredentialId(verified.credentialId) != null)
            throw new IllegalArgumentException("This passkey credential is already registered");

        UserProfileRecord user = ensureProfile(username);
        long now = System.currentTimeMillis();
        PasskeyRecord rec = new PasskeyRecord();
        rec.id = verified.credentialId;
        String cleanName = (customName != null && !customName.isBlank())
                ? customName.trim()
                : verified.authenticatorLabel;
        if (cleanName.length() > 64)
            cleanName = cleanName.substring(0, 64);
        rec.name = cleanName;
        rec.rpId = verified.rpId;
        rec.publicKeyCose = verified.publicKeyCoseB64Url;
        rec.algorithm = verified.coseAlgorithm;
        rec.aaguid = verified.aaguid;
        if (transports != null) {
            for (String t : transports) {
                if (t != null && t.matches("^[a-z-]{2,20}$"))
                    rec.transports.add(t);
            }
        }
        rec.signCount = verified.signCount;
        rec.backupEligible = verified.backupEligible;
        rec.backupState = verified.backupState;
        rec.createdAt = now;
        rec.lastUsedAt = now;

        List<PasskeyRecord> updatedPasskeys = user.passkeys != null ? new ArrayList<>(user.passkeys) : new ArrayList<>();
        updatedPasskeys.add(rec);
        user.passkeys = updatedPasskeys;
        saveToDisk();
        return rec;
    }

    public synchronized void recordPasskeyAssertion(String username,
                                                    String credentialId,
                                                    WebAuthnCodec.VerifiedAssertion assertion) {
        UserProfileRecord user = profiles.get(username);
        if (user == null || user.passkeys == null)
            return;
        long now = System.currentTimeMillis();
        user.lastLoginAt = now;
        for (PasskeyRecord pk : user.passkeys) {
            if (credentialId.equals(pk.id)) {
                pk.signCount = assertion.signCount;
                pk.backupState = assertion.backupState;
                pk.lastUsedAt = now;
                break;
            }
        }
        saveToDisk();
    }

    public synchronized PasskeyRecord renamePasskey(String username, String credentialId, String newName) {
        if (newName == null || newName.trim().isEmpty() || newName.trim().length() > 64)
            throw new IllegalArgumentException("Passkey name must be between 1 and 64 characters");
        UserProfileRecord user = ensureProfile(username);
        List<PasskeyRecord> passkeys = user.passkeys;
        if (passkeys != null) {
            for (PasskeyRecord pk : passkeys) {
                if (credentialId.equals(pk.id)) {
                    pk.name = newName.trim();
                    saveToDisk();
                    return pk;
                }
            }
        }
        throw new IllegalArgumentException("Passkey not found");
    }

    public synchronized boolean deletePasskey(String username, String credentialId) {
        UserProfileRecord user = ensureProfile(username);
        List<PasskeyRecord> existing = user.passkeys;
        if (existing == null || existing.isEmpty()) {
            return false;
        }
        List<PasskeyRecord> updated = new ArrayList<>(existing);
        boolean removed = updated.removeIf(pk -> credentialId.equals(pk.id));
        if (removed) {
            user.passkeys = updated;
            saveToDisk();
        }
        return removed;
    }

    // -------------------------------------------------------------------------
    // Ephemeral Challenges (WebAuthn & OIDC PKCE)
    // -------------------------------------------------------------------------

    public PendingChallenge createChallenge(String purpose,
                                            String username,
                                            String rpId,
                                            String redirectTarget,
                                            boolean keepSignedIn,
                                            String oidcCodeVerifier,
                                            String oidcNonce) {
        long now = System.currentTimeMillis();
        challenges.entrySet().removeIf(e -> e.getValue().expiresAt() <= now);
        if (challenges.size() >= MAX_PENDING_CHALLENGES) {
            challenges.keySet().stream().findFirst().ifPresent(challenges::remove);
        }
        String token = PasswordHasher.randomBase64Url(32);
        PendingChallenge created = new PendingChallenge(
                token,
                purpose,
                username,
                rpId,
                redirectTarget,
                keepSignedIn,
                oidcCodeVerifier,
                oidcNonce,
                now + CHALLENGE_TTL_MILLIS);
        challenges.put(token, created);
        return created;
    }

    public PendingChallenge consumeChallenge(String token, String expectedPurpose) {
        if (token == null || token.isEmpty())
            return null;
        PendingChallenge removed = challenges.remove(token);
        if (removed == null)
            return null;
        if (removed.expiresAt() <= System.currentTimeMillis())
            return null;
        if (expectedPurpose != null && !expectedPurpose.equals(removed.purpose()))
            return null;
        return removed;
    }

    // -------------------------------------------------------------------------
    // Federation Service Tokens (HTTP Bearer + MQTT Scoped Service User)
    // -------------------------------------------------------------------------

    public synchronized CreatedFederationToken createFederationToken(String label,
                                                                     String role,
                                                                     int expiresInDays,
                                                                     String createdBy) {
        if (label == null || label.trim().isEmpty() || label.trim().length() > 80)
            throw new IllegalArgumentException("Federation token label must be 1–80 characters");
        String normalizedRole = normalizeRole(role);
        if (ROLE_ADMIN.equals(normalizedRole))
            throw new IllegalArgumentException("Federation tokens must be scoped to viewer or operator, never admin");

        String shortId = PasswordHasher.randomHex(6);
        String secret = PasswordHasher.randomBase64Url(32);
        String rawToken = FED_TOKEN_PREFIX + shortId + "_" + secret;
        String serviceUserId = FED_SERVICE_USER_PREFIX + shortId;
        long now = System.currentTimeMillis();

        // Never store the raw oscar_fed_* token hash as the realm password; Bearer auth validates
        // tokenSha256 directly and svc-fed-* accounts must never authenticate via Basic/Form/MQTT.
        upsertRealmUser(
                serviceUserId,
                "Federation: " + label.trim(),
                PasswordHasher.hashPassword(PasswordHasher.randomBase64Url(32)),
                normalizedRole);

        FederationTokenRecord rec = new FederationTokenRecord();
        rec.id = shortId;
        rec.serviceUserId = serviceUserId;
        rec.label = label.trim();
        rec.role = normalizedRole;
        rec.tokenSha256 = PasswordHasher.sha256Hex(rawToken);
        rec.tokenPrefix = FED_TOKEN_PREFIX + shortId + "_...";
        rec.enabled = true;
        rec.createdAt = now;
        rec.createdBy = createdBy;
        rec.expiresAt = expiresInDays > 0 ? now + (expiresInDays * 86_400_000L) : 0L;

        federationTokensById.put(shortId, rec);
        federationTokensByHash.put(rec.tokenSha256, rec);
        saveToDisk();
        saveHubConfigurationQuietly();
        return new CreatedFederationToken(rec, rawToken);
    }

    public FederationTokenRecord authenticateFederationToken(String rawBearerToken) {
        if (rawBearerToken == null || !rawBearerToken.startsWith(FED_TOKEN_PREFIX) || rawBearerToken.length() > 256)
            return null;
        String hash = PasswordHasher.sha256Hex(rawBearerToken);
        FederationTokenRecord rec = federationTokensByHash.get(hash);
        if (rec == null)
            return null;
        long now = System.currentTimeMillis();
        boolean expired = rec.expiresAt > 0 && now >= rec.expiresAt;
        if (!rec.enabled || expired) {
            purgeSingleFederationRealmUser(rec);
            return null;
        }
        if (securityManager.getUserInfo(rec.serviceUserId) == null)
            return null;
        rec.lastUsedAt = now;
        return rec;
    }

    private synchronized void purgeSingleFederationRealmUser(FederationTokenRecord rec) {
        if (rec == null || rec.serviceUserId == null || securityManager == null)
            return;
        if (securityManager.getUserInfo(rec.serviceUserId) != null) {
            removeRealmUser(rec.serviceUserId);
            saveHubConfigurationQuietly();
        }
    }

    public synchronized boolean setFederationTokenEnabled(String id, boolean enabled) {
        FederationTokenRecord rec = federationTokensById.get(id);
        if (rec == null)
            return false;
        rec.enabled = enabled;
        long now = System.currentTimeMillis();
        boolean expired = rec.expiresAt > 0 && now >= rec.expiresAt;
        if (!enabled || expired) {
            removeRealmUser(rec.serviceUserId);
        } else {
            upsertRealmUser(
                    rec.serviceUserId,
                    "Federation: " + (rec.label != null ? rec.label : rec.id),
                    PasswordHasher.hashPassword(PasswordHasher.randomBase64Url(32)),
                    normalizeRole(rec.role));
        }
        saveToDisk();
        saveHubConfigurationQuietly();
        return true;
    }

    public synchronized boolean revokeFederationToken(String id) {
        FederationTokenRecord removed = federationTokensById.remove(id);
        if (removed == null)
            return false;
        federationTokensByHash.remove(removed.tokenSha256);
        removeRealmUser(removed.serviceUserId);
        saveToDisk();
        saveHubConfigurationQuietly();
        return true;
    }

    public List<FederationTokenRecord> listFederationTokens() {
        List<FederationTokenRecord> list = new ArrayList<>(federationTokensById.values());
        list.sort(Comparator.comparingLong((FederationTokenRecord r) -> r.createdAt).reversed());
        return list;
    }

    // -------------------------------------------------------------------------
    // Lane-Bound Mobile Upload Tokens (OSCAR-MIKE Bearer oscar_mob_*)
    // -------------------------------------------------------------------------

    public synchronized CreatedMobileToken createMobileToken(String label,
                                                             String laneKey,
                                                             int expiresInDays,
                                                             String createdBy) {
        if (label == null || label.trim().isEmpty() || label.trim().length() > 80)
            throw new IllegalArgumentException("Mobile token label must be 1–80 characters");
        String normalizedLane = laneKey == null ? "" : laneKey.trim();
        if (normalizedLane.startsWith("urn:osh:system:lane:"))
            normalizedLane = normalizedLane.substring("urn:osh:system:lane:".length());
        if (!MOBILE_LANE_KEY_PATTERN.matcher(normalizedLane).matches())
            throw new IllegalArgumentException("Mobile token laneKey must be 1–64 letters, digits, '.', '_' or '-'");

        String shortId = PasswordHasher.randomHex(6);
        String secret = PasswordHasher.randomBase64Url(32);
        String rawToken = MOBILE_TOKEN_PREFIX + shortId + "_" + secret;
        String serviceUserId = MOBILE_SERVICE_USER_PREFIX + shortId;
        long now = System.currentTimeMillis();

        // Ensure mobile-ingest role exists in realm before provisioning the scoped service user.
        ensureDefaultRolesInRealm();
        upsertRealmUser(
                serviceUserId,
                "Mobile (" + normalizedLane + "): " + label.trim(),
                PasswordHasher.hashPassword(PasswordHasher.randomBase64Url(32)),
                ROLE_MOBILE_INGEST);

        MobileTokenRecord rec = new MobileTokenRecord();
        rec.id = shortId;
        rec.serviceUserId = serviceUserId;
        rec.label = label.trim();
        rec.laneKey = normalizedLane;
        rec.tokenSha256 = PasswordHasher.sha256Hex(rawToken);
        rec.tokenPrefix = MOBILE_TOKEN_PREFIX + shortId + "_...";
        rec.enabled = true;
        rec.createdAt = now;
        rec.createdBy = createdBy;
        rec.expiresAt = expiresInDays > 0 ? now + (expiresInDays * 86_400_000L) : 0L;

        mobileTokensById.put(shortId, rec);
        mobileTokensByHash.put(rec.tokenSha256, rec);
        saveToDisk();
        saveHubConfigurationQuietly();
        return new CreatedMobileToken(rec, rawToken);
    }

    public MobileTokenRecord authenticateMobileToken(String rawBearerToken) {
        if (rawBearerToken == null || !rawBearerToken.startsWith(MOBILE_TOKEN_PREFIX) || rawBearerToken.length() > 256)
            return null;
        String hash = PasswordHasher.sha256Hex(rawBearerToken);
        MobileTokenRecord rec = mobileTokensByHash.get(hash);
        if (rec == null)
            return null;
        if (!java.security.MessageDigest.isEqual(
                rec.tokenSha256.getBytes(StandardCharsets.UTF_8),
                hash.getBytes(StandardCharsets.UTF_8))) {
            return null;
        }
        long now = System.currentTimeMillis();
        boolean expired = rec.expiresAt > 0 && now >= rec.expiresAt;
        if (!rec.enabled || expired) {
            purgeSingleMobileRealmUser(rec);
            return null;
        }
        if (securityManager.getUserInfo(rec.serviceUserId) == null)
            return null;
        rec.lastUsedAt = now;
        return rec;
    }

    private synchronized void purgeSingleMobileRealmUser(MobileTokenRecord rec) {
        if (rec == null || rec.serviceUserId == null || securityManager == null)
            return;
        if (securityManager.getUserInfo(rec.serviceUserId) != null) {
            removeRealmUser(rec.serviceUserId);
            saveHubConfigurationQuietly();
        }
    }

    public synchronized boolean setMobileTokenEnabled(String id, boolean enabled) {
        MobileTokenRecord rec = mobileTokensById.get(id);
        if (rec == null)
            return false;
        rec.enabled = enabled;
        long now = System.currentTimeMillis();
        boolean expired = rec.expiresAt > 0 && now >= rec.expiresAt;
        if (!enabled || expired) {
            removeRealmUser(rec.serviceUserId);
        } else {
            ensureDefaultRolesInRealm();
            upsertRealmUser(
                    rec.serviceUserId,
                    "Mobile (" + rec.laneKey + "): " + (rec.label != null ? rec.label : rec.id),
                    PasswordHasher.hashPassword(PasswordHasher.randomBase64Url(32)),
                    ROLE_MOBILE_INGEST);
        }
        saveToDisk();
        saveHubConfigurationQuietly();
        return true;
    }

    public synchronized boolean revokeMobileToken(String id) {
        MobileTokenRecord removed = mobileTokensById.remove(id);
        if (removed == null)
            return false;
        mobileTokensByHash.remove(removed.tokenSha256);
        removeRealmUser(removed.serviceUserId);
        saveToDisk();
        saveHubConfigurationQuietly();
        return true;
    }

    public List<MobileTokenRecord> listMobileTokens() {
        List<MobileTokenRecord> list = new ArrayList<>(mobileTokensById.values());
        list.sort(Comparator.comparingLong((MobileTokenRecord r) -> r.createdAt).reversed());
        return list;
    }

    public boolean hasActiveMobileTokenForLane(String laneKey) {
        return countActiveMobileTokensForLane(laneKey) > 0;
    }

    public int countActiveMobileTokensForLane(String laneKey) {
        if (laneKey == null || laneKey.isBlank())
            return 0;
        String trimmed = laneKey.trim();
        long now = System.currentTimeMillis();
        int count = 0;
        for (MobileTokenRecord rec : mobileTokensById.values()) {
            if (rec != null && rec.enabled && trimmed.equals(rec.laneKey)
                    && (rec.expiresAt == 0L || now < rec.expiresAt)) {
                count++;
            }
        }
        return count;
    }

    // -------------------------------------------------------------------------
    // One-Time User Enrollment Invites & Bulk Roster Provisioning
    // -------------------------------------------------------------------------

    private IssuedEnrollmentInvite mintEnrollmentInviteUnsaved(String username,
                                                               int expiresInHours,
                                                               String createdBy) {
        int clampedHours = expiresInHours <= 0
                ? DEFAULT_INVITE_EXPIRY_HOURS
                : Math.min(expiresInHours, 24 * 30);
        revokeEnrollmentInvitesForUser(username);

        String shortId = PasswordHasher.randomHex(6);
        String secret = PasswordHasher.randomBase64Url(32);
        String rawToken = INVITE_TOKEN_PREFIX + shortId + "_" + secret;
        long now = System.currentTimeMillis();

        EnrollmentInviteRecord rec = new EnrollmentInviteRecord();
        rec.id = shortId;
        rec.username = username;
        rec.tokenSha256 = PasswordHasher.sha256Hex(rawToken);
        rec.tokenPrefix = INVITE_TOKEN_PREFIX + shortId + "_...";
        rec.createdAt = now;
        rec.expiresAt = now + (clampedHours * 3_600_000L);
        rec.createdBy = createdBy;

        enrollmentInvitesByHash.put(rec.tokenSha256, rec);
        return new IssuedEnrollmentInvite(rec, rawToken);
    }

    public synchronized IssuedEnrollmentInvite issueEnrollmentInvite(String username,
                                                                     int expiresInHours,
                                                                     String createdBy) {
        if (!isUserActive(username) || isInternalServiceUser(username))
            throw new IllegalArgumentException("Active user not found: " + username);
        if (isPhoneUploadRole(getPrimaryRole(username)))
            throw new IllegalArgumentException("Enrollment invites are not supported for mobile-ingest phone upload accounts");
        IssuedEnrollmentInvite issued = mintEnrollmentInviteUnsaved(username, expiresInHours, createdBy);
        saveToDisk();
        return issued;
    }

    public EnrollmentInviteRecord peekValidEnrollmentInvite(String rawToken) {
        if (rawToken == null || !rawToken.startsWith(INVITE_TOKEN_PREFIX) || rawToken.length() > 256)
            return null;
        String hash = PasswordHasher.sha256Hex(rawToken.trim());
        EnrollmentInviteRecord rec = enrollmentInvitesByHash.get(hash);
        if (rec == null)
            return null;
        long now = System.currentTimeMillis();
        if (rec.expiresAt <= now || !isUserActive(rec.username)) {
            return null;
        }
        return rec;
    }

    public synchronized UserProfileRecord consumeInviteWithPassword(String rawToken, String newPassword) {
        EnrollmentInviteRecord inv = peekValidEnrollmentInvite(rawToken);
        if (inv == null)
            throw new SecurityException("Enrollment invite is invalid, expired, or has already been used.");
        validateNewPassword(newPassword);

        String username = inv.username;
        IUserInfo existing = securityManager.getUserInfo(username);
        if (existing == null)
            throw new SecurityException("User account no longer exists.");

        String hashed = PasswordHasher.hashPassword(newPassword);
        UserProfileRecord profile = ensureProfile(username);
        upsertRealmUser(username, profile.displayName, hashed, getPrimaryRole(username));
        profile.mustChangePassword = false;
        profile.lastLoginAt = System.currentTimeMillis();
        revokeEnrollmentInvitesForUser(username);
        saveToDisk();
        saveHubConfigurationQuietly();
        return profile;
    }

    public synchronized UserProfileRecord consumeInviteWithPasskey(String rawToken,
                                                                   WebAuthnCodec.VerifiedRegistration verified,
                                                                   String customName,
                                                                   List<String> transports,
                                                                   String optionalNewPassword) {
        EnrollmentInviteRecord inv = peekValidEnrollmentInvite(rawToken);
        if (inv == null)
            throw new SecurityException("Enrollment invite is invalid, expired, or has already been used.");
        if (findPasskeyByCredentialId(verified.credentialId) != null)
            throw new IllegalArgumentException("This passkey credential is already registered");

        String username = inv.username;
        IUserInfo existing = securityManager.getUserInfo(username);
        if (existing == null)
            throw new SecurityException("User account no longer exists.");

        String passwordHashToSave;
        if (optionalNewPassword != null && !optionalNewPassword.isBlank()) {
            validateNewPassword(optionalNewPassword);
            passwordHashToSave = PasswordHasher.hashPassword(optionalNewPassword);
        } else {
            // Rotate away any one-time temporary password so an unused fallback code cannot be replayed later
            passwordHashToSave = PasswordHasher.hashPassword(PasswordHasher.randomBase64Url(32));
        }

        UserProfileRecord profile = ensureProfile(username);
        upsertRealmUser(username, profile.displayName, passwordHashToSave, getPrimaryRole(username));

        long now = System.currentTimeMillis();
        PasskeyRecord pk = new PasskeyRecord();
        pk.id = verified.credentialId;
        String cleanPkName = (customName != null && !customName.isBlank())
                ? customName.trim()
                : verified.authenticatorLabel;
        if (cleanPkName.length() > 64)
            cleanPkName = cleanPkName.substring(0, 64);
        pk.name = cleanPkName;
        pk.rpId = verified.rpId;
        pk.publicKeyCose = verified.publicKeyCoseB64Url;
        pk.algorithm = verified.coseAlgorithm;
        pk.aaguid = verified.aaguid;
        if (transports != null) {
            for (String t : transports) {
                if (t != null && t.matches("^[a-z-]{2,20}$"))
                    pk.transports.add(t);
            }
        }
        pk.signCount = verified.signCount;
        pk.backupEligible = verified.backupEligible;
        pk.backupState = verified.backupState;
        pk.createdAt = now;
        pk.lastUsedAt = now;

        List<PasskeyRecord> updatedPasskeys = profile.passkeys != null ? new ArrayList<>(profile.passkeys) : new ArrayList<>();
        updatedPasskeys.add(pk);
        profile.passkeys = updatedPasskeys;
        profile.mustChangePassword = false;
        profile.lastLoginAt = now;
        revokeEnrollmentInvitesForUser(username);
        saveToDisk();
        saveHubConfigurationQuietly();
        return profile;
    }

    public static String humanizeUsername(String username) {
        if (username == null || username.isBlank())
            return "";
        String base = username.trim();
        int at = base.indexOf('@');
        if (at > 0)
            base = base.substring(0, at);
        String[] parts = base.split("[._-]+");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty())
                continue;
            if (sb.length() > 0)
                sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1)
                sb.append(part.substring(1));
        }
        return sb.length() > 0 ? sb.toString() : username.trim();
    }

    public synchronized BulkEnrollmentOutcome bulkEnrollUsers(List<BulkUserSpec> specs,
                                                              boolean reissueExisting,
                                                              int inviteExpiresInHours,
                                                              String actorUsername) {
        if (specs == null || specs.isEmpty())
            throw new IllegalArgumentException("At least one user row is required");
        if (specs.size() > MAX_BULK_ENROLL_USERS)
            throw new IllegalArgumentException("Bulk enrollment is limited to " + MAX_BULK_ENROLL_USERS + " users per batch");

        int createdCount = 0;
        int reissuedCount = 0;
        int skippedCount = 0;
        List<BulkEnrolledUser> enrolled = new ArrayList<>();
        List<BulkRowError> errors = new ArrayList<>();
        Set<String> seenInBatch = new LinkedHashSet<>();
        boolean mutated = false;

        int rowNum = 0;
        for (BulkUserSpec spec : specs) {
            rowNum++;
            String rawUser = spec != null && spec.username() != null ? spec.username().trim() : "";
            if (rawUser.isEmpty()) {
                errors.add(new BulkRowError(rowNum, "", "Missing username"));
                continue;
            }
            String lowerKey = rawUser.toLowerCase(Locale.ROOT);
            if (!seenInBatch.add(lowerKey)) {
                errors.add(new BulkRowError(rowNum, rawUser, "Duplicate username in uploaded list"));
                continue;
            }
            if (!USERNAME_PATTERN.matcher(rawUser).matches()) {
                errors.add(new BulkRowError(rowNum, rawUser,
                        "Username must be 2–64 characters using letters, numbers, '.', '_', '@', or '-'"));
                continue;
            }
            if (isInternalServiceUser(lowerKey)) {
                errors.add(new BulkRowError(rowNum, rawUser, "Prefixes 'svc-fed-' and 'svc-mob-' are reserved"));
                continue;
            }

            final String normalizedRole;
            final List<String> sanitizedViews;
            try {
                normalizedRole = normalizeRoleFlexible(spec.role());
                sanitizedViews = ROLE_ADMIN.equals(normalizedRole)
                        ? new ArrayList<>()
                        : sanitizeAllowedViews(spec.allowedViews());
            } catch (IllegalArgumentException ex) {
                errors.add(new BulkRowError(rowNum, rawUser, ex.getMessage()));
                continue;
            }

            String cleanDisplay = (spec.displayName() == null || spec.displayName().isBlank())
                    ? humanizeUsername(rawUser)
                    : spec.displayName().trim();
            if (cleanDisplay.length() > 128)
                cleanDisplay = cleanDisplay.substring(0, 128);

            IUserInfo existing = securityManager.getUserInfo(rawUser);
            if (existing == null) {
                String caseVariant = findCaseInsensitiveUser(rawUser);
                if (caseVariant != null) {
                    errors.add(new BulkRowError(rowNum, rawUser, "User already exists as '" + caseVariant
                            + "' (usernames are not case-sensitive at sign-in)"));
                    continue;
                }
            }
            if (existing != null) {
                if (!reissueExisting) {
                    skippedCount++;
                    continue;
                }
                if (rawUser.equals(actorUsername)) {
                    skippedCount++;
                    continue;
                }
                UserProfileRecord existingProfile = ensureProfile(rawUser);
                boolean wasActiveAdmin = existingProfile.enabled && isAdmin(rawUser);
                if (wasActiveAdmin && !ROLE_ADMIN.equals(normalizedRole) && countActiveAdmins() <= 1) {
                    errors.add(new BulkRowError(rowNum, rawUser, "Cannot demote the last active Administrator"));
                    continue;
                }

                String tempPw = PasswordHasher.generateTemporaryPassword();
                upsertRealmUser(rawUser, cleanDisplay, PasswordHasher.hashPassword(tempPw), normalizedRole);
                existingProfile.displayName = cleanDisplay;
                existingProfile.enabled = true;
                existingProfile.mustChangePassword = true;
                existingProfile.allowedViews = sanitizedViews;
                revokeSessionsForUser(rawUser, null);
                IssuedEnrollmentInvite invite = mintEnrollmentInviteUnsaved(rawUser, inviteExpiresInHours, actorUsername);
                enrolled.add(new BulkEnrolledUser(
                        existingProfile,
                        normalizedRole,
                        false,
                        tempPw,
                        invite.rawToken(),
                        invite.metadata().expiresAt));
                reissuedCount++;
                mutated = true;
                continue;
            }

            String tempPw = PasswordHasher.generateTemporaryPassword();
            upsertRealmUser(rawUser, cleanDisplay, PasswordHasher.hashPassword(tempPw), normalizedRole);

            UserProfileRecord createdProfile = new UserProfileRecord();
            createdProfile.userId = rawUser;
            createdProfile.displayName = cleanDisplay;
            createdProfile.enabled = true;
            createdProfile.mustChangePassword = true;
            createdProfile.passkeyUserId = PasswordHasher.randomBase64Url(32);
            createdProfile.allowedViews = sanitizedViews;
            createdProfile.authSource = "local";
            createdProfile.createdAt = System.currentTimeMillis();
            profiles.put(rawUser, createdProfile);

            IssuedEnrollmentInvite invite = mintEnrollmentInviteUnsaved(rawUser, inviteExpiresInHours, actorUsername);
            enrolled.add(new BulkEnrolledUser(
                    createdProfile,
                    normalizedRole,
                    true,
                    tempPw,
                    invite.rawToken(),
                    invite.metadata().expiresAt));
            createdCount++;
            mutated = true;
        }

        if (mutated) {
            saveToDisk();
            saveHubConfigurationQuietly();
        }
        return new BulkEnrollmentOutcome(createdCount, reissuedCount, skippedCount, enrolled, errors);
    }
}
