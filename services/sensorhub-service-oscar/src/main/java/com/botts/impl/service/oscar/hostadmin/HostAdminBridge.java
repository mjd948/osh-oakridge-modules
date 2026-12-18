/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.hostadmin;

import com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import org.slf4j.Logger;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Schema-validated file-queue bridge between authenticated OSCAR Administrator
 * sessions ({@code /sensorhub/oscar/host-admin/*}) and the detached host-side
 * {@code oscar-host-admin} agent ({@code oscar-host-admin.sh} on Ubuntu 24.04/26.04 LTS /
 * {@code oscar-host-admin.ps1} on Windows 11 + WSL 2).
 *
 * <p>Security invariants:</p>
 * <ul>
 *   <li>Zero {@code docker.sock} access and zero {@code Runtime.exec}/{@code ProcessBuilder}
 *       execution inside the unprivileged {@code oscar} container.</li>
 *   <li>Strictly allowlists 19 day-to-day operational actions and refuses all host-CLI-only
 *       destructive/bootstrap actions.</li>
 *   <li>Rejects symbolic links, bounded-reads all status/result files, and writes queue and
 *       ephemeral secret files atomically with {@code 0600} permissions.</li>
 *   <li>Extracts {@code authKey} for {@code remote-access-enroll} exclusively into
 *       {@code secrets/<requestId>.key} ({@code 0600}) before moving {@code request.json}
 *       into place, stripping {@code authKey} from {@code request.json}, HTTP responses,
 *       and all log/error messages.</li>
 * </ul>
 */
public final class HostAdminBridge {

    public static final String PROP_CONTROL_DIR = "oscar.hostAdmin.controlDir";
    public static final String ENV_CONTROL_DIR = "OSCAR_HOST_ADMIN_CONTROL_DIR";
    public static final String DEFAULT_IPC_ROOT = "/run/oscar-host-ipc";
    public static final String IPC_CONTROL_SUBDIR = "host-admin-control";
    public static final String DEFAULT_IPC_CONTROL_DIR = DEFAULT_IPC_ROOT + "/" + IPC_CONTROL_SUBDIR;
    public static final String DEFAULT_CONTROL_DIR = "/var/lib/oscar/.moduledata/host-admin-control";
    public static final String PROP_GUI_ENABLED = "oscar.hostAdmin.guiEnabled";
    public static final String ENV_GUI_ENABLED = "OSCAR_GUI_HOST_ADMIN";

    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_STATUS_BYTES = 1024 * 1024; // 1 MiB
    public static final int MAX_RESULT_BYTES = 512 * 1024; // 512 KiB
    public static final int MAX_REQUEST_BYTES = 64 * 1024; // 64 KiB
    public static final long STALE_HEARTBEAT_SECONDS = 90L;
    public static final long PENDING_REQUEST_EXPIRY_SECONDS = 15L * 60L; // 15 minutes
    public static final int MAX_AUTH_KEY_LENGTH = 512;
    public static final int MAX_SAN_ENTRIES = 16;

    public static final String ACTION_WSL_VHDX_COMPACT = "wsl-vhdx-compact";
    public static final String ACTION_OS_PATCH_CHECK = "os-patch-check";
    public static final String ACTION_OS_PATCH_APPLY = "os-patch-apply";
    public static final String ACTION_OS_PATCH_EXPORT_MANIFEST = "os-patch-export-manifest";
    public static final int MAX_WAIT_FOR_IDLE_SECONDS = 3600;

    public static final List<String> SUPPORTED_ACTIONS = List.of(
            "ups-status",
            "ups-configure",
            "ups-disable",
            "ups-dry-run",
            "tls-refresh",
            "archive-status",
            "archive-verify",
            "archive-hold-list",
            "archive-hold-create",
            "archive-hold-release",
            "host-check",
            "host-health-refresh",
            "container-logs",
            "discover-devices",
            "remote-access-status",
            "remote-access-enroll",
            "rpm-proxy-status",
            "rpm-proxy-restart",
            "rpm-proxy-stop",
            ACTION_WSL_VHDX_COMPACT,
            ACTION_OS_PATCH_CHECK,
            ACTION_OS_PATCH_APPLY,
            ACTION_OS_PATCH_EXPORT_MANIFEST
    );

    public static final Set<String> WINDOWS_ONLY_ACTIONS = Set.of(ACTION_WSL_VHDX_COMPACT);
    public static final Set<String> LINUX_ONLY_ACTIONS = Set.of(
            ACTION_OS_PATCH_CHECK,
            ACTION_OS_PATCH_APPLY,
            ACTION_OS_PATCH_EXPORT_MANIFEST
    );

    private static final Set<String> SUPPORTED_ACTION_SET = Set.copyOf(SUPPORTED_ACTIONS);

    public static final Set<String> HOST_CLI_ONLY_ACTIONS = Set.of(
            "init",
            "prepare-host",
            "create-autoinstall-usb",
            "firstboot-wizard",
            "wizard",
            "reset-admin-password",
            "identify-nics",
            "stage-site-network",
            "apply-site-network",
            "rollback-network",
            "stop",
            "restore",
            "usb-backup",
            "continual-backup",
            "archive-purge",
            "archive-dry-run",
            "ups-shutdown"
    );

    private static final Set<String> UPS_DRIVERS = Set.of("auto", "nut", "apcupsd", "sysfs", "win32");
    private static final Set<String> LOG_SERVICES = Set.of("oscar", "postgres", "gateway");

    public static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern UPS_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9._:@/-]{1,64}$");
    private static final Pattern SAN_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{1,253}$");
    private static final Pattern STORE_KEY_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");
    private static final Pattern IFACE_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{1,32}$");
    private static final Pattern DOMAIN_PATTERN = Pattern.compile("^[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?$");
    private static final Pattern SERVICE_SLUG_PATTERN = Pattern.compile("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$");
    private static final Pattern LOGIN_URL_PATTERN = Pattern.compile(
            "^https://[A-Za-z0-9._:-]+(/[A-Za-z0-9._~/%-]*)?$");
    private static final Pattern AUTH_KEY_PATTERN = Pattern.compile("^[\\x21-\\x7E]{1,512}$");
    private static final String FORBIDDEN_REASON_CHARS = "`$;|&<>\\'\"!*?{}[]~";

    private static final Set<PosixFilePermission> PERMS_0600 = PosixFilePermissions.fromString("rw-------");
    private static final Set<PosixFilePermission> PERMS_0700 = PosixFilePermissions.fromString("rwx------");
    private static final boolean POSIX_SUPPORTED = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");

    private static final Gson GSON_COMPACT = new GsonBuilder().disableHtmlEscaping().create();

    private final Path controlDir;
    private final Path resultsDir;
    private final Path secretsDir;
    private final Clock clock;
    private final Logger log;

    /**
     * Thrown when a new host-admin request cannot be queued because another action is
     * currently executing ({@code status.json busy == true}) or a non-expired
     * {@code request.json} is still pending pickup. Mapped to HTTP {@code 409 Conflict}.
     */
    public static final class ConflictException extends IllegalStateException {
        public ConflictException(String message) {
            super(message);
        }
    }

    private record ValidatedAction(String action, Map<String, Object> canonicalParams, String ephemeralAuthKey) {
    }

    public HostAdminBridge(Logger log) {
        this(resolveDefaultControlDir(), Clock.systemUTC(), log);
    }

    public HostAdminBridge(Path controlDir, Logger log) {
        this(controlDir, Clock.systemUTC(), log);
    }

    public HostAdminBridge(Path controlDir, Clock clock, Logger log) {
        this.controlDir = Objects.requireNonNull(controlDir, "controlDir").toAbsolutePath().normalize();
        this.resultsDir = this.controlDir.resolve("results");
        this.secretsDir = this.controlDir.resolve("secrets");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.log = log;
    }

    private static Path resolveDefaultControlDir() {
        return resolveControlDir(
                System.getProperty(PROP_CONTROL_DIR),
                System.getenv(ENV_CONTROL_DIR),
                Paths.get(DEFAULT_IPC_ROOT),
                Paths.get(DEFAULT_CONTROL_DIR));
    }

    public static Path resolveControlDir(
            String propOverride,
            String envOverride,
            Path ipcRoot,
            Path legacyFallback) {
        if (propOverride != null && !propOverride.isBlank()) {
            return Paths.get(propOverride.trim());
        }
        if (envOverride != null && !envOverride.isBlank()) {
            return Paths.get(envOverride.trim());
        }
        if (ipcRoot != null) {
            Path ipcCandidate = ipcRoot.resolve(IPC_CONTROL_SUBDIR);
            if (isRegularNonSymlinkDirectory(ipcRoot, ipcCandidate)) {
                return ipcCandidate;
            }
        }
        return legacyFallback;
    }

    private static boolean isRegularNonSymlinkDirectory(Path ipcRoot, Path candidate) {
        return Files.isDirectory(ipcRoot, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(ipcRoot)
                && Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(candidate);
    }

    public Path getControlDir() {
        return controlDir;
    }

    public Path getResultsDir() {
        return resultsDir;
    }

    public Path getSecretsDir() {
        return secretsDir;
    }

    public boolean isGuiEnabledByConfig() {
        String prop = System.getProperty(PROP_GUI_ENABLED);
        if (prop != null && !prop.isBlank()) {
            return isEnabledFlagValue(prop);
        }
        String env = System.getenv(ENV_GUI_ENABLED);
        if (env != null && !env.isBlank()) {
            return isEnabledFlagValue(env);
        }
        return true;
    }

    private static boolean isEnabledFlagValue(String raw) {
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return !"false".equals(trimmed) && !"disabled".equals(trimmed) && !"0".equals(trimmed);
    }

    public boolean isHostAdminEnabled() {
        return !TrainingSandboxEnvironment.isSandboxMode() && isGuiEnabledByConfig();
    }

    public void assertHostAdminEnabled() {
        if (TrainingSandboxEnvironment.isSandboxMode()) {
            throw new SecurityException(
                    "Host administration bridge is disabled inside the disposable :8444 Training Sandbox.");
        }
        if (!isGuiEnabledByConfig()) {
            throw new SecurityException(
                    "Host administration bridge is disabled by host configuration (OSCAR_GUI_HOST_ADMIN=disabled).");
        }
    }

    /**
     * Reads and merges {@code status.json} with runtime container policy flags
     * ({@code sandboxMode}, {@code hostAdminEnabled}, {@code staleHeartbeat},
     * and the authoritative 19-action allowlist).
     *
     * <p>If {@code status.json} does not exist yet or is rejected (e.g. symlinked or oversized),
     * returns a graceful {@code agentActive: false} payload without leaking symlink target contents.</p>
     */
    public JsonObject readStatus() {
        boolean sandboxMode = TrainingSandboxEnvironment.isSandboxMode();
        boolean hostAdminEnabled = !sandboxMode && isGuiEnabledByConfig();

        JsonObject raw = readRawStatusFile();
        boolean agentActive = raw != null && optBoolean(raw, "agentActive", false);
        String hostOs = optNullableString(raw, "hostOs");
        String hostArch = optNullableString(raw, "hostArch");
        String oscarVersion = optNullableString(raw, "oscarVersion");
        String lastHeartbeatUtc = optNullableString(raw, "lastHeartbeatUtc");
        boolean staleHeartbeat = isHeartbeatStale(lastHeartbeatUtc);
        boolean busy = raw != null && optBoolean(raw, "busy", false);
        String activeRequestId = optNullableString(raw, "activeRequestId");
        String activeAction = optNullableString(raw, "activeAction");

        if (!busy) {
            JsonObject pending = readPendingRequestIfFresh();
            if (pending != null) {
                busy = true;
                activeRequestId = optNullableString(pending, "requestId");
                activeAction = optNullableString(pending, "action");
            }
        }

        JsonObject out = new JsonObject();
        out.addProperty("schemaVersion", SCHEMA_VERSION);
        out.addProperty("agentActive", agentActive);
        addNullableString(out, "hostOs", hostOs);
        addNullableString(out, "hostArch", hostArch);
        addNullableString(out, "oscarVersion", oscarVersion);
        addNullableString(out, "lastHeartbeatUtc", lastHeartbeatUtc);
        out.addProperty("staleHeartbeat", staleHeartbeat);
        out.addProperty("sandboxMode", sandboxMode);
        out.addProperty("hostAdminEnabled", hostAdminEnabled);
        out.addProperty("busy", busy);
        addNullableString(out, "activeRequestId", activeRequestId);
        addNullableString(out, "activeAction", activeAction);

        boolean isWindowsHost = hostOs != null && "windows".equalsIgnoreCase(hostOs.trim());
        boolean isLinuxHost = hostOs != null && "linux".equalsIgnoreCase(hostOs.trim());
        JsonArray supported = new JsonArray();
        for (String act : SUPPORTED_ACTIONS) {
            if (WINDOWS_ONLY_ACTIONS.contains(act) && !isWindowsHost) {
                continue;
            }
            if (LINUX_ONLY_ACTIONS.contains(act) && !isLinuxHost) {
                continue;
            }
            supported.add(act);
        }
        out.add("supportedActions", supported);

        if (raw != null && raw.has("recentTasks") && raw.get("recentTasks").isJsonArray()) {
            out.add("recentTasks", raw.getAsJsonArray("recentTasks").deepCopy());
        } else {
            out.add("recentTasks", new JsonArray());
        }

        if (raw != null && raw.has("latestByAction") && raw.get("latestByAction").isJsonObject()) {
            out.add("latestByAction", raw.getAsJsonObject("latestByAction").deepCopy());
        } else {
            out.add("latestByAction", new JsonObject());
        }

        return out;
    }

    /**
     * Validates an administrator action request and atomically queues it for the
     * detached host agent via {@code <controlDir>/request.json}.
     *
     * <p>For {@code remote-access-enroll}, writes {@code authKey} atomically ({@code 0600})
     * to {@code <controlDir>/secrets/<requestId>.key} BEFORE moving {@code request.json} into
     * place, and completely strips {@code authKey} from {@code request.json} and the returned
     * acknowledgement payload.</p>
     */
    public synchronized JsonObject queueAction(String rawAction, JsonObject rawParams, String username)
            throws IOException {
        assertHostAdminEnabled();

        ValidatedAction validated = validateActionAndParams(rawAction, rawParams);

        if (Files.isSymbolicLink(controlDir)) {
            throw new SecurityException("Refusing to write into symlinked host-admin control directory.");
        }
        Path requestFile = controlDir.resolve("request.json");
        if (Files.isSymbolicLink(requestFile)) {
            throw new SecurityException("Refusing to overwrite symlinked host-admin request.json.");
        }
        Path statusFile = controlDir.resolve("status.json");
        if (Files.isSymbolicLink(statusFile)) {
            throw new SecurityException("Refusing to read symlinked host-admin status.json.");
        }

        JsonObject currentStatus = readRawStatusFile();
        if (WINDOWS_ONLY_ACTIONS.contains(validated.action())) {
            String hostOs = optNullableString(currentStatus, "hostOs");
            if (hostOs != null && !hostOs.isBlank() && !"windows".equalsIgnoreCase(hostOs.trim())) {
                throw new IllegalArgumentException(
                        "Action '" + validated.action() + "' is only supported on Windows WSL 2 hosts.");
            }
        }
        if (LINUX_ONLY_ACTIONS.contains(validated.action())) {
            String hostOs = optNullableString(currentStatus, "hostOs");
            if (hostOs != null && !hostOs.isBlank() && !"linux".equalsIgnoreCase(hostOs.trim())) {
                throw new IllegalArgumentException(
                        "Action '" + validated.action() + "' is only supported on Ubuntu/Linux hosts.");
            }
        }
        if (currentStatus != null && optBoolean(currentStatus, "busy", false)) {
            String runningAction = optNullableString(currentStatus, "activeAction");
            String suffix = (runningAction != null && !runningAction.isBlank())
                    ? " (" + runningAction + ")"
                    : "";
            throw new ConflictException(
                    "Another host administration task is currently running" + suffix
                            + ". Wait for completion before queuing another action.");
        }

        if (isPendingRequestFresh(requestFile)) {
            throw new ConflictException(
                    "A host administration request is already queued and awaiting host agent pickup.");
        }

        String requestId = UUID.randomUUID().toString();
        String requestedBy = sanitizeUsername(username);
        String requestedAtUtc = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString();

        Map<String, Object> requestPayload = new LinkedHashMap<>();
        requestPayload.put("schemaVersion", SCHEMA_VERSION);
        requestPayload.put("requestId", requestId);
        requestPayload.put("action", validated.action());
        requestPayload.put("requestedBy", requestedBy);
        requestPayload.put("requestedAtUtc", requestedAtUtc);
        requestPayload.put("params", validated.canonicalParams());

        byte[] requestBytes = (GSON_COMPACT.toJson(requestPayload) + "\n").getBytes(StandardCharsets.UTF_8);
        if (requestBytes.length > MAX_REQUEST_BYTES) {
            throw new IllegalArgumentException("Serialized host-admin request exceeds 64 KiB limit.");
        }

        ensureSafeDirectory(controlDir, false);

        Path secretFile = null;
        if (validated.ephemeralAuthKey() != null) {
            ensureSafeDirectory(secretsDir, true);
            secretFile = secretsDir.resolve(requestId + ".key");
            assertWithinDirectory(secretsDir, secretFile);
            byte[] secretBytes = validated.ephemeralAuthKey().getBytes(StandardCharsets.UTF_8);
            try {
                writeAtomicFile0600(secretsDir, secretFile, secretBytes, true);
            } finally {
                java.util.Arrays.fill(secretBytes, (byte) 0);
            }
        }

        try {
            writeAtomicFile0600(controlDir, requestFile, requestBytes, false);
        } catch (IOException | RuntimeException e) {
            if (secretFile != null) {
                shredAndDeleteQuietly(secretFile);
            }
            throw e;
        }

        if (log != null) {
            log.info("Queued host-admin action '{}' (requestId={}, requestedBy={})",
                    validated.action(), requestId, requestedBy);
        }

        JsonObject accepted = new JsonObject();
        accepted.addProperty("requestId", requestId);
        accepted.addProperty("action", validated.action());
        accepted.addProperty("state", "QUEUED");
        accepted.addProperty("requestedBy", requestedBy);
        accepted.addProperty("requestedAtUtc", requestedAtUtc);
        return accepted;
    }

    /**
     * Reads {@code <controlDir>/results/<requestId>.json} after validating {@code requestId}
     * as a strict UUID and refusing symbolic links and files exceeding 512 KiB.
     *
     * <p>If no result file exists yet, inspects {@code request.json} and returns a
     * {@code QUEUED} task object when {@code request.json} matches {@code requestId};
     * otherwise returns {@code null}.</p>
     */
    public JsonObject readResult(String requestId) throws IOException {
        if (requestId == null || !UUID_PATTERN.matcher(requestId).matches()) {
            throw new IllegalArgumentException("Invalid requestId format (expected canonical UUID).");
        }
        if (Files.isSymbolicLink(controlDir)) {
            throw new SecurityException("Refusing to read symlinked host-admin control directory.");
        }
        if (Files.isSymbolicLink(resultsDir)) {
            throw new SecurityException("Refusing to read symlinked host-admin results directory.");
        }

        Path resultFile = resultsDir.resolve(requestId + ".json").normalize();
        assertWithinDirectory(resultsDir, resultFile);

        if (Files.isSymbolicLink(resultFile)) {
            throw new SecurityException("Refusing to read symlinked host-admin result file.");
        }
        if (Files.exists(resultFile, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(resultFile, LinkOption.NOFOLLOW_LINKS)) {
                throw new SecurityException("Refusing to read non-regular host-admin result file.");
            }
            String raw = readBoundedRegularFileUtf8(resultFile, MAX_RESULT_BYTES);
            try {
                JsonElement parsed = JsonParser.parseString(raw);
                if (parsed == null || !parsed.isJsonObject()) {
                    throw new IOException("Host-admin result file is not a JSON object.");
                }
                return parsed.getAsJsonObject();
            } catch (JsonSyntaxException jse) {
                throw new IOException("Malformed host-admin result JSON: " + jse.getMessage(), jse);
            }
        }

        JsonObject pending = readPendingRequestRaw();
        if (pending != null && requestId.equals(optNullableString(pending, "requestId"))) {
            JsonObject queued = new JsonObject();
            queued.addProperty("schemaVersion", SCHEMA_VERSION);
            queued.addProperty("requestId", requestId);
            String act = optNullableString(pending, "action");
            if (act != null) {
                queued.addProperty("action", act);
            }
            queued.addProperty("state", "QUEUED");
            String by = optNullableString(pending, "requestedBy");
            if (by != null) {
                queued.addProperty("requestedBy", by);
            }
            String at = optNullableString(pending, "requestedAtUtc");
            if (at != null) {
                queued.addProperty("requestedAtUtc", at);
            }
            return queued;
        }

        return null;
    }

    /**
     * Requests cancellation of an in-flight or wait-for-idle queued host-admin task
     * (such as {@code wsl-vhdx-compact} waiting for an active backup/storage lock).
     *
     * <p>Writes an atomic {@code 0600} non-symlink sentinel
     * {@code <controlDir>/cancel-<requestId>.flag}. Intentionally permitted while
     * {@code busy == true} so operators can withdraw a waiting task cleanly before
     * OSCAR shutdown begins.</p>
     */
    public synchronized JsonObject requestCancel(String requestId, String username) throws IOException {
        assertHostAdminEnabled();
        if (requestId == null || !UUID_PATTERN.matcher(requestId).matches()) {
            throw new IllegalArgumentException("Invalid requestId format (expected canonical UUID).");
        }
        if (Files.isSymbolicLink(controlDir)) {
            throw new SecurityException("Refusing to write into symlinked host-admin control directory.");
        }
        ensureSafeDirectory(controlDir, false);

        Path cancelFile = controlDir.resolve("cancel-" + requestId + ".flag").normalize();
        assertWithinDirectory(controlDir, cancelFile);
        if (Files.isSymbolicLink(cancelFile)) {
            throw new SecurityException("Refusing to overwrite symlinked host-admin cancel file.");
        }

        String requestedBy = sanitizeUsername(username);
        String requestedAtUtc = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("schemaVersion", SCHEMA_VERSION);
        payload.put("requestId", requestId);
        payload.put("requestedBy", requestedBy);
        payload.put("requestedAtUtc", requestedAtUtc);
        byte[] bytes = (GSON_COMPACT.toJson(payload) + "\n").getBytes(StandardCharsets.UTF_8);
        writeAtomicFile0600(controlDir, cancelFile, bytes, false);

        if (log != null) {
            log.info("Requested cancellation of host-admin task (requestId={}, requestedBy={})",
                    requestId, requestedBy);
        }

        JsonObject out = new JsonObject();
        out.addProperty("requestId", requestId);
        out.addProperty("cancelRequested", true);
        out.addProperty("requestedBy", requestedBy);
        out.addProperty("requestedAtUtc", requestedAtUtc);
        return out;
    }

    private ValidatedAction validateActionAndParams(String rawAction, JsonObject rawParams) {
        if (rawAction == null || rawAction.isBlank()) {
            throw new IllegalArgumentException("Host administration 'action' is required.");
        }
        String action = rawAction;
        if (HOST_CLI_ONLY_ACTIONS.contains(action)) {
            throw new IllegalArgumentException(
                    "Action '" + sanitizeForError(action)
                            + "' is restricted to the host CLI and cannot be triggered over the GUI bridge.");
        }
        if (!SUPPORTED_ACTION_SET.contains(action)) {
            throw new IllegalArgumentException(
                    "Unsupported host administration action: '" + sanitizeForError(action) + "'.");
        }

        JsonObject params = rawParams != null ? rawParams : new JsonObject();

        return switch (action) {
            case "ups-status",
                 "ups-disable",
                 "ups-dry-run",
                 "archive-status",
                 "archive-verify",
                 "archive-hold-list",
                 "remote-access-status",
                 "rpm-proxy-status",
                 "rpm-proxy-restart",
                 "rpm-proxy-stop" -> {
                assertAllowedKeys(params, Set.of());
                yield new ValidatedAction(action, Collections.emptyMap(), null);
            }
            case "ups-configure" -> validateUpsConfigure(params);
            case "tls-refresh" -> validateTlsRefresh(params);
            case "archive-hold-create" -> validateArchiveHoldCreate(params);
            case "archive-hold-release" -> validateArchiveHoldRelease(params);
            case "host-check" -> validateHostCheck(params);
            case "host-health-refresh" -> validateHostHealthRefresh(params);
            case "container-logs" -> validateContainerLogs(params);
            case "discover-devices" -> validateDiscoverDevices(params);
            case "remote-access-enroll" -> validateRemoteAccessEnroll(params);
            case ACTION_WSL_VHDX_COMPACT -> validateWslVhdxCompact(params);
            case ACTION_OS_PATCH_CHECK -> validateOsPatchCheck(params);
            case ACTION_OS_PATCH_APPLY -> validateOsPatchApply(params);
            case ACTION_OS_PATCH_EXPORT_MANIFEST -> {
                assertAllowedKeys(params, Set.of());
                yield new ValidatedAction(ACTION_OS_PATCH_EXPORT_MANIFEST, Collections.emptyMap(), null);
            }
            default -> throw new IllegalArgumentException(
                    "Unsupported host administration action: '" + sanitizeForError(action) + "'.");
        };
    }

    private static ValidatedAction validateWslVhdxCompact(JsonObject params) {
        assertAllowedKeys(params, Set.of("confirm", "waitForIdleSeconds"));
        String confirm = requireExactString(
                params, "confirm", "confirm must equal 'COMPACT' to authorize WSL 2 VHDX compaction.");
        if (!"COMPACT".equals(confirm)) {
            throw new IllegalArgumentException(
                    "confirm must equal 'COMPACT' to authorize WSL 2 VHDX compaction.");
        }
        int waitForIdleSeconds = 0;
        if (params.has("waitForIdleSeconds") && !params.get("waitForIdleSeconds").isJsonNull()) {
            waitForIdleSeconds = requireExactInt(
                    params,
                    "waitForIdleSeconds",
                    0,
                    MAX_WAIT_FOR_IDLE_SECONDS,
                    "waitForIdleSeconds must be an integer between 0 and " + MAX_WAIT_FOR_IDLE_SECONDS + ".");
        }
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("confirm", "COMPACT");
        canonical.put("waitForIdleSeconds", waitForIdleSeconds);
        return new ValidatedAction(ACTION_WSL_VHDX_COMPACT, canonical, null);
    }

    private static ValidatedAction validateOsPatchCheck(JsonObject params) {
        assertAllowedKeys(params, Set.of("refreshApt"));
        boolean refreshApt = true;
        if (params.has("refreshApt") && !params.get("refreshApt").isJsonNull()) {
            refreshApt = requireExactBoolean(params, "refreshApt", "refreshApt must be a boolean.");
        }
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("refreshApt", refreshApt);
        return new ValidatedAction(ACTION_OS_PATCH_CHECK, canonical, null);
    }

    private static ValidatedAction validateOsPatchApply(JsonObject params) {
        assertAllowedKeys(params, Set.of(
                "confirm",
                "includeDocker",
                "includeDockerMajor",
                "rebootIfRequired",
                "ackTpm2RecoveryKey",
                "waitForIdleSeconds"
        ));
        String confirm = requireExactString(
                params, "confirm", "confirm must equal 'PATCH' to authorize planned Ubuntu OS patching.");
        if (!"PATCH".equals(confirm)) {
            throw new IllegalArgumentException(
                    "confirm must equal 'PATCH' to authorize planned Ubuntu OS patching.");
        }
        boolean includeDocker = true;
        if (params.has("includeDocker") && !params.get("includeDocker").isJsonNull()) {
            includeDocker = requireExactBoolean(params, "includeDocker", "includeDocker must be a boolean.");
        }
        boolean includeDockerMajor = false;
        if (params.has("includeDockerMajor") && !params.get("includeDockerMajor").isJsonNull()) {
            includeDockerMajor = requireExactBoolean(params, "includeDockerMajor", "includeDockerMajor must be a boolean.");
        }
        boolean rebootIfRequired = false;
        if (params.has("rebootIfRequired") && !params.get("rebootIfRequired").isJsonNull()) {
            rebootIfRequired = requireExactBoolean(params, "rebootIfRequired", "rebootIfRequired must be a boolean.");
        }
        boolean ackTpm2RecoveryKey = false;
        if (params.has("ackTpm2RecoveryKey") && !params.get("ackTpm2RecoveryKey").isJsonNull()) {
            ackTpm2RecoveryKey = requireExactBoolean(params, "ackTpm2RecoveryKey", "ackTpm2RecoveryKey must be a boolean.");
        }
        int waitForIdleSeconds = 600;
        if (params.has("waitForIdleSeconds") && !params.get("waitForIdleSeconds").isJsonNull()) {
            waitForIdleSeconds = requireExactInt(
                    params,
                    "waitForIdleSeconds",
                    0,
                    MAX_WAIT_FOR_IDLE_SECONDS,
                    "waitForIdleSeconds must be an integer between 0 and " + MAX_WAIT_FOR_IDLE_SECONDS + ".");
        }
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("confirm", "PATCH");
        canonical.put("includeDocker", includeDocker);
        canonical.put("includeDockerMajor", includeDockerMajor);
        canonical.put("rebootIfRequired", rebootIfRequired);
        canonical.put("ackTpm2RecoveryKey", ackTpm2RecoveryKey);
        canonical.put("waitForIdleSeconds", waitForIdleSeconds);
        return new ValidatedAction(ACTION_OS_PATCH_APPLY, canonical, null);
    }

    private static ValidatedAction validateUpsConfigure(JsonObject params) {
        assertAllowedKeys(params, Set.of(
                "driver",
                "minBatteryPct",
                "minRuntimeSeconds",
                "autoShutdown",
                "poweroffHost",
                "powerOffHost",
                "upsName"
        ));

        String driver = requireExactString(params, "driver", "driver must be one of: auto, nut, apcupsd, sysfs, win32.");
        if (!UPS_DRIVERS.contains(driver)) {
            throw new IllegalArgumentException("driver must be one of: auto, nut, apcupsd, sysfs, win32.");
        }

        int minBatteryPct = requireExactInt(
                params, "minBatteryPct", 10, 80, "minBatteryPct must be an integer between 10 and 80.");
        int minRuntimeSeconds = requireExactInt(
                params, "minRuntimeSeconds", 60, 3600, "minRuntimeSeconds must be an integer between 60 and 3600.");
        boolean autoShutdown = requireExactBoolean(params, "autoShutdown", "autoShutdown must be a boolean.");

        boolean hasLower = params.has("poweroffHost") && !params.get("poweroffHost").isJsonNull();
        boolean hasCamel = params.has("powerOffHost") && !params.get("powerOffHost").isJsonNull();
        boolean poweroffHost;
        if (hasLower && hasCamel) {
            boolean lowerVal = requireExactBoolean(params, "poweroffHost", "poweroffHost must be a boolean.");
            boolean camelVal = requireExactBoolean(params, "powerOffHost", "powerOffHost must be a boolean.");
            if (lowerVal != camelVal) {
                throw new IllegalArgumentException("Conflicting poweroffHost and powerOffHost values.");
            }
            poweroffHost = lowerVal;
        } else if (hasLower) {
            poweroffHost = requireExactBoolean(params, "poweroffHost", "poweroffHost must be a boolean.");
        } else if (hasCamel) {
            poweroffHost = requireExactBoolean(params, "powerOffHost", "poweroffHost must be a boolean.");
        } else {
            throw new IllegalArgumentException("poweroffHost must be a boolean.");
        }

        String upsName = optionalExactString(params, "upsName", "upsName must be a string.");
        if (upsName != null && !upsName.isEmpty()) {
            if (upsName.startsWith("-") || !UPS_NAME_PATTERN.matcher(upsName).matches()) {
                throw new IllegalArgumentException(
                        "upsName must match ^[A-Za-z0-9._:@/-]{1,64}$ and not start with '-'.");
            }
        } else {
            upsName = null;
        }

        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("driver", driver);
        canonical.put("minBatteryPct", minBatteryPct);
        canonical.put("minRuntimeSeconds", minRuntimeSeconds);
        canonical.put("autoShutdown", autoShutdown);
        canonical.put("poweroffHost", poweroffHost);
        if (upsName != null) {
            canonical.put("upsName", upsName);
        }
        return new ValidatedAction("ups-configure", canonical, null);
    }

    private static ValidatedAction validateTlsRefresh(JsonObject params) {
        assertAllowedKeys(params, Set.of("sanList"));
        Map<String, Object> canonical = new LinkedHashMap<>();
        if (params.has("sanList") && !params.get("sanList").isJsonNull()) {
            JsonElement el = params.get("sanList");
            if (!el.isJsonArray()) {
                throw new IllegalArgumentException("sanList must be an array of DNS/IP strings.");
            }
            JsonArray arr = el.getAsJsonArray();
            if (arr.size() > MAX_SAN_ENTRIES) {
                throw new IllegalArgumentException("sanList must contain at most 16 entries.");
            }
            List<String> validatedSans = new ArrayList<>(arr.size());
            for (JsonElement item : arr) {
                if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException(
                            "Each sanList entry must match ^[A-Za-z0-9._:-]{1,253}$ and not start with '-'.");
                }
                String san = item.getAsString();
                if (san.startsWith("-") || san.contains("..") || !SAN_PATTERN.matcher(san).matches()) {
                    throw new IllegalArgumentException(
                            "Each sanList entry must match ^[A-Za-z0-9._:-]{1,253}$ and not start with '-'.");
                }
                validatedSans.add(san);
            }
            canonical.put("sanList", validatedSans);
        }
        return new ValidatedAction("tls-refresh", canonical, null);
    }

    private static ValidatedAction validateArchiveHoldCreate(JsonObject params) {
        assertAllowedKeys(params, Set.of("storeKey", "idScope", "generation", "reason"));

        String storeKey = requireExactString(
                params, "storeKey", "storeKey must match ^[A-Za-z0-9._:-]{1,128}$ and not start with '-'.");
        if (storeKey.startsWith("-") || !STORE_KEY_PATTERN.matcher(storeKey).matches()) {
            throw new IllegalArgumentException(
                    "storeKey must match ^[A-Za-z0-9._:-]{1,128}$ and not start with '-'.");
        }

        int idScope = requireExactInt(
                params, "idScope", 0, Integer.MAX_VALUE, "idScope must be a non-negative 32-bit integer.");

        String generation = requireExactString(params, "generation", "generation must be a valid UUID.");
        if (!UUID_PATTERN.matcher(generation).matches()) {
            throw new IllegalArgumentException("generation must be a valid UUID.");
        }

        String rawReason = requireExactString(
                params, "reason", "reason must be 1..200 printable characters without control characters or shell metacharacters.");
        for (int i = 0; i < rawReason.length(); i++) {
            char ch = rawReason.charAt(i);
            if (ch < 0x20 || ch == 0x7F
                    || Character.isISOControl(ch)
                    || Character.getType(ch) == Character.FORMAT
                    || FORBIDDEN_REASON_CHARS.indexOf(ch) >= 0) {
                throw new IllegalArgumentException(
                        "reason must be 1..200 printable characters without control characters or shell metacharacters.");
            }
        }
        String reason = rawReason.trim();
        if (reason.isEmpty() || reason.length() > 200 || reason.startsWith("-")) {
            throw new IllegalArgumentException(
                    "reason must be 1..200 printable characters without control characters or shell metacharacters.");
        }

        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("storeKey", storeKey);
        canonical.put("idScope", idScope);
        canonical.put("generation", generation);
        canonical.put("reason", reason);
        return new ValidatedAction("archive-hold-create", canonical, null);
    }

    private static ValidatedAction validateArchiveHoldRelease(JsonObject params) {
        assertAllowedKeys(params, Set.of("holdId"));
        String holdId = requireExactString(params, "holdId", "holdId must be a valid UUID.");
        if (!UUID_PATTERN.matcher(holdId).matches()) {
            throw new IllegalArgumentException("holdId must be a valid UUID.");
        }
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("holdId", holdId);
        return new ValidatedAction("archive-hold-release", canonical, null);
    }

    private static ValidatedAction validateHostCheck(JsonObject params) {
        assertAllowedKeys(params, Set.of("allowDhcp"));
        Map<String, Object> canonical = new LinkedHashMap<>();
        if (params.has("allowDhcp") && !params.get("allowDhcp").isJsonNull()) {
            boolean allowDhcp = requireExactBoolean(params, "allowDhcp", "allowDhcp must be a boolean.");
            canonical.put("allowDhcp", allowDhcp);
        }
        return new ValidatedAction("host-check", canonical, null);
    }

    private static ValidatedAction validateHostHealthRefresh(JsonObject params) {
        assertAllowedKeys(params, Set.of("ensureInstalled"));
        Map<String, Object> canonical = new LinkedHashMap<>();
        if (params.has("ensureInstalled") && !params.get("ensureInstalled").isJsonNull()) {
            boolean ensureInstalled = requireExactBoolean(
                    params, "ensureInstalled", "ensureInstalled must be a boolean.");
            canonical.put("ensureInstalled", ensureInstalled);
        }
        return new ValidatedAction("host-health-refresh", canonical, null);
    }

    private static ValidatedAction validateContainerLogs(JsonObject params) {
        assertAllowedKeys(params, Set.of("service", "tail"));
        String service = requireExactString(params, "service", "service must be one of: oscar, postgres, gateway.");
        if (!LOG_SERVICES.contains(service)) {
            throw new IllegalArgumentException("service must be one of: oscar, postgres, gateway.");
        }
        int tail = 100;
        if (params.has("tail") && !params.get("tail").isJsonNull()) {
            tail = requireExactInt(params, "tail", 1, 200, "tail must be an integer between 1 and 200.");
        }
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("service", service);
        canonical.put("tail", tail);
        return new ValidatedAction("container-logs", canonical, null);
    }

    private static ValidatedAction validateDiscoverDevices(JsonObject params) {
        assertAllowedKeys(params, Set.of("interfaceName"));
        Map<String, Object> canonical = new LinkedHashMap<>();
        String iface = optionalExactString(
                params, "interfaceName", "interfaceName must match ^[A-Za-z0-9._:-]{1,32}$ and not start with '-'.");
        if (iface != null && !iface.isEmpty()) {
            if (iface.startsWith("-") || !IFACE_PATTERN.matcher(iface).matches()) {
                throw new IllegalArgumentException(
                        "interfaceName must match ^[A-Za-z0-9._:-]{1,32}$ and not start with '-'.");
            }
            canonical.put("interfaceName", iface);
        }
        return new ValidatedAction("discover-devices", canonical, null);
    }

    private static ValidatedAction validateRemoteAccessEnroll(JsonObject params) {
        assertAllowedKeys(params, Set.of("domain", "service", "loginUrl", "authKey"));

        String domain = requireExactString(params, "domain", "domain must be a valid DNS hostname.");
        if (domain.contains("..") || !DOMAIN_PATTERN.matcher(domain).matches()) {
            throw new IllegalArgumentException("domain must be a valid DNS hostname.");
        }

        String service = requireExactString(
                params, "service", "service must be a lowercase DNS slug (1..63 chars).");
        if (!SERVICE_SLUG_PATTERN.matcher(service).matches()) {
            throw new IllegalArgumentException("service must be a lowercase DNS slug (1..63 chars).");
        }

        String loginUrl = optionalExactString(params, "loginUrl", "loginUrl must be a valid https:// URL.");
        if (loginUrl != null && !loginUrl.isEmpty()) {
            if (!LOGIN_URL_PATTERN.matcher(loginUrl).matches()) {
                throw new IllegalArgumentException("loginUrl must be a valid https:// URL.");
            }
        } else {
            loginUrl = null;
        }

        // Validate authKey strictly without ever echoing it in exceptions, logs, or request.json.
        String authKey = requireExactString(
                params,
                "authKey",
                "authKey is required and must be 1..512 printable ASCII characters without whitespace or control characters.");
        if (authKey.length() > MAX_AUTH_KEY_LENGTH || !AUTH_KEY_PATTERN.matcher(authKey).matches()) {
            throw new IllegalArgumentException(
                    "authKey must be 1..512 printable ASCII characters without whitespace or control characters.");
        }

        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("domain", domain);
        canonical.put("service", service);
        if (loginUrl != null) {
            canonical.put("loginUrl", loginUrl);
        }
        return new ValidatedAction("remote-access-enroll", canonical, authKey);
    }

    private JsonObject readRawStatusFile() {
        if (Files.isSymbolicLink(controlDir)) {
            if (log != null) {
                log.warn("Rejected symlinked host-admin control directory: {}", controlDir);
            }
            return null;
        }
        Path statusFile = controlDir.resolve("status.json");
        if (Files.isSymbolicLink(statusFile)) {
            if (log != null) {
                log.warn("Rejected symlinked host-admin status.json");
            }
            return null;
        }
        if (!Files.isRegularFile(statusFile, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            String raw = readBoundedRegularFileUtf8(statusFile, MAX_STATUS_BYTES);
            JsonElement parsed = JsonParser.parseString(raw);
            if (parsed != null && parsed.isJsonObject()) {
                return parsed.getAsJsonObject();
            }
        } catch (Exception e) {
            if (log != null) {
                log.warn("Failed reading host-admin status.json: {}", e.getMessage());
            }
        }
        return null;
    }

    private JsonObject readPendingRequestRaw() {
        if (Files.isSymbolicLink(controlDir)) {
            return null;
        }
        Path requestFile = controlDir.resolve("request.json");
        if (Files.isSymbolicLink(requestFile) || !Files.isRegularFile(requestFile, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            String raw = readBoundedRegularFileUtf8(requestFile, MAX_REQUEST_BYTES);
            JsonElement parsed = JsonParser.parseString(raw);
            if (parsed != null && parsed.isJsonObject()) {
                return parsed.getAsJsonObject();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private JsonObject readPendingRequestIfFresh() {
        Path requestFile = controlDir.resolve("request.json");
        if (!isPendingRequestFresh(requestFile)) {
            return null;
        }
        return readPendingRequestRaw();
    }

    private boolean isPendingRequestFresh(Path requestFile) {
        if (Files.isSymbolicLink(requestFile)) {
            return false;
        }
        if (!Files.exists(requestFile, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (!Files.isRegularFile(requestFile, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }

        Instant now = clock.instant();
        JsonObject pending = readPendingRequestRaw();
        String requestedAtRaw = optNullableString(pending, "requestedAtUtc");
        if (requestedAtRaw != null && !requestedAtRaw.isBlank()) {
            try {
                Instant requestedAt = Instant.parse(requestedAtRaw.trim());
                Duration age = Duration.between(requestedAt, now);
                return age.compareTo(Duration.ofSeconds(PENDING_REQUEST_EXPIRY_SECONDS)) < 0;
            } catch (DateTimeParseException ignored) {
            }
        }
        try {
            Instant mtime = Files.getLastModifiedTime(requestFile, LinkOption.NOFOLLOW_LINKS).toInstant();
            Duration age = Duration.between(mtime, now);
            return age.compareTo(Duration.ofSeconds(PENDING_REQUEST_EXPIRY_SECONDS)) < 0;
        } catch (IOException ignored) {
            return true;
        }
    }

    private boolean isHeartbeatStale(String lastHeartbeatUtc) {
        if (lastHeartbeatUtc == null || lastHeartbeatUtc.isBlank()) {
            return true;
        }
        try {
            Instant hb = Instant.parse(lastHeartbeatUtc.trim());
            Duration age = Duration.between(hb, clock.instant());
            return age.compareTo(Duration.ofSeconds(STALE_HEARTBEAT_SECONDS)) > 0;
        } catch (DateTimeParseException e) {
            return true;
        }
    }

    private static void ensureSafeDirectory(Path dir, boolean restricted0700) throws IOException {
        if (Files.isSymbolicLink(dir)) {
            throw new SecurityException("Refusing to use symlinked host-admin directory.");
        }
        if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                throw new SecurityException("Host-admin path exists and is not a directory.");
            }
        } else {
            if (restricted0700 && POSIX_SUPPORTED) {
                FileAttribute<Set<PosixFilePermission>> attrs = PosixFilePermissions.asFileAttribute(PERMS_0700);
                if (dir.getParent() != null) {
                    Files.createDirectories(dir.getParent());
                }
                if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        Files.createDirectory(dir, attrs);
                    } catch (java.nio.file.FileAlreadyExistsException ignored) {
                        // Created concurrently by host agent; symlink/directory checks below still apply.
                    }
                }
            } else {
                Files.createDirectories(dir);
            }
        }
        if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new SecurityException("Refusing to use symlinked or non-directory host-admin path.");
        }
        if (restricted0700 && POSIX_SUPPORTED) {
            try {
                Files.setPosixFilePermissions(dir, PERMS_0700);
            } catch (UnsupportedOperationException ignored) {
            }
        }
    }

    private static void writeAtomicFile0600(Path dir, Path targetFile, byte[] content, boolean zeroOnFailure)
            throws IOException {
        if (Files.isSymbolicLink(dir)) {
            throw new SecurityException("Refusing to write into symlinked directory.");
        }
        if (Files.isSymbolicLink(targetFile)) {
            throw new SecurityException("Refusing to overwrite symlinked file.");
        }
        assertWithinDirectory(dir, targetFile);

        Path tmpFile = dir.resolve("." + targetFile.getFileName() + ".tmp." + UUID.randomUUID());
        boolean created = false;
        try {
            if (POSIX_SUPPORTED) {
                Files.createFile(tmpFile, PosixFilePermissions.asFileAttribute(PERMS_0600));
            } else {
                Files.createFile(tmpFile);
            }
            created = true;
            try (FileChannel ch = FileChannel.open(
                    tmpFile,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buf = ByteBuffer.wrap(content);
                while (buf.hasRemaining()) {
                    ch.write(buf);
                }
                ch.force(true);
            }
            if (POSIX_SUPPORTED) {
                try {
                    Files.setPosixFilePermissions(tmpFile, PERMS_0600);
                } catch (UnsupportedOperationException ignored) {
                }
            }
            if (Files.isSymbolicLink(targetFile)) {
                throw new SecurityException("Refusing to overwrite symlinked file.");
            }
            Files.move(tmpFile, targetFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            created = false;
        } finally {
            if (created) {
                if (zeroOnFailure) {
                    shredAndDeleteQuietly(tmpFile);
                } else {
                    try {
                        Files.deleteIfExists(tmpFile);
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    private static void shredAndDeleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            if (!Files.isSymbolicLink(file) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                long size = Files.size(file);
                if (size > 0 && size <= 4096) {
                    byte[] zeros = new byte[(int) size];
                    try (FileChannel ch = FileChannel.open(
                            file,
                            StandardOpenOption.WRITE,
                            LinkOption.NOFOLLOW_LINKS)) {
                        ch.write(ByteBuffer.wrap(zeros), 0L);
                        ch.force(true);
                    }
                }
            }
        } catch (IOException ignored) {
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
        }
    }

    private static String readBoundedRegularFileUtf8(Path file, int maxBytes) throws IOException {
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new SecurityException("Refusing to read symlinked or non-regular file.");
        }
        long declaredSize = Files.size(file);
        if (declaredSize > maxBytes) {
            throw new IOException("File exceeds maximum allowed size of " + maxBytes + " bytes.");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(Math.max(declaredSize, 256L), maxBytes));
        byte[] buf = new byte[8192];
        int total = 0;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("File exceeded maximum allowed size of " + maxBytes + " bytes.");
                }
                out.write(buf, 0, n);
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void assertWithinDirectory(Path baseDir, Path childPath) {
        Path normBase = baseDir.toAbsolutePath().normalize();
        Path normChild = childPath.toAbsolutePath().normalize();
        if (!normChild.startsWith(normBase) || normChild.equals(normBase)) {
            throw new SecurityException("Path escapes host-admin control directory boundary.");
        }
    }

    private static void assertAllowedKeys(JsonObject params, Set<String> allowed) {
        List<String> extra = new ArrayList<>();
        for (String key : params.keySet()) {
            if (!allowed.contains(key)) {
                extra.add(sanitizeForError(key));
            }
        }
        if (!extra.isEmpty()) {
            Collections.sort(extra);
            throw new IllegalArgumentException("Unexpected parameter(s): " + String.join(", ", extra) + ".");
        }
    }

    private static String requireExactString(JsonObject obj, String key, String errorMsg) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            throw new IllegalArgumentException(errorMsg);
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(errorMsg);
        }
        return el.getAsString();
    }

    private static String optionalExactString(JsonObject obj, String key, String errorMsg) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(errorMsg);
        }
        return el.getAsString();
    }

    private static boolean requireExactBoolean(JsonObject obj, String key, String errorMsg) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            throw new IllegalArgumentException(errorMsg);
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(errorMsg);
        }
        return el.getAsBoolean();
    }

    private static int requireExactInt(JsonObject obj, String key, int min, int max, String errorMsg) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            throw new IllegalArgumentException(errorMsg);
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive()) {
            throw new IllegalArgumentException(errorMsg);
        }
        JsonPrimitive prim = el.getAsJsonPrimitive();
        if (!prim.isNumber()) {
            throw new IllegalArgumentException(errorMsg);
        }
        String rawNum = prim.getAsString();
        if (rawNum == null || rawNum.isEmpty()
                || rawNum.indexOf('.') >= 0
                || rawNum.indexOf('e') >= 0
                || rawNum.indexOf('E') >= 0) {
            throw new IllegalArgumentException(errorMsg);
        }
        int parsed;
        try {
            parsed = Integer.parseInt(rawNum);
        } catch (NumberFormatException nfe) {
            throw new IllegalArgumentException(errorMsg);
        }
        if (parsed < min || parsed > max) {
            throw new IllegalArgumentException(errorMsg);
        }
        return parsed;
    }

    private static String sanitizeUsername(String username) {
        if (username == null) {
            return "admin";
        }
        StringBuilder sb = new StringBuilder(Math.min(username.length(), 128));
        for (int i = 0; i < username.length() && sb.length() < 128; i++) {
            char ch = username.charAt(i);
            if (ch >= 0x20 && ch != 0x7F && !Character.isISOControl(ch)) {
                sb.append(ch);
            }
        }
        String cleaned = sb.toString().trim();
        return cleaned.isEmpty() ? "admin" : cleaned;
    }

    private static String sanitizeForError(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), 64));
        for (int i = 0; i < raw.length() && sb.length() < 64; i++) {
            char ch = raw.charAt(i);
            if (ch >= 0x20 && ch != 0x7F && !Character.isISOControl(ch)) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String optNullableString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return null;
        }
        return el.getAsString();
    }

    private static boolean optBoolean(JsonObject obj, String key, boolean def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return def;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            return def;
        }
        return el.getAsBoolean();
    }

    private static void addNullableString(JsonObject obj, String key, String value) {
        if (value == null) {
            obj.add(key, JsonNull.INSTANCE);
        } else {
            obj.addProperty(key, value);
        }
    }
}
