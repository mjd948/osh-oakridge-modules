/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin.siteref;

import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.admin.AdminConfigJsonCodec;
import com.botts.impl.service.oscar.admin.AdminLaneAndServiceFacade;
import com.botts.impl.service.oscar.admin.ModuleI18nResolver;
import com.botts.impl.service.oscar.admin.siteref.SiteReferenceModels.*;
import com.botts.impl.service.oscar.diagnostics.GatewayTlsCertInspector;
import com.botts.impl.service.oscar.diagnostics.SupportBundleRedactor;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector;
import com.botts.impl.service.oscar.diagnostics.health.HostHealthStatusInspector;
import com.botts.impl.service.oscar.extensions.RuntimeExtensionsManager;
import com.botts.impl.service.oscar.uff.CargoUffManager;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.config.AspectRPMConfig;
import com.botts.impl.system.lane.config.FFMpegConfig;
import com.botts.impl.system.lane.config.LaneConfig;
import com.botts.impl.system.lane.config.RPMConfig;
import com.botts.impl.system.lane.config.RapiscanRPMConfig;
import com.botts.impl.system.lane.config.WebRelayConfig;
import com.botts.impl.system.lane.helpers.webrelay.LaneWebRelayController;
import com.botts.impl.system.lane.helpers.webrelay.WebRelayQuadClient;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.database.IDatabase;
import org.sensorhub.api.module.IModule;
import org.sensorhub.api.module.ModuleConfig;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.processing.IProcessModule;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.api.security.IUserRegistry;
import org.sensorhub.api.sensor.ISensorModule;
import org.sensorhub.api.service.IServiceModule;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.sensor.ffmpeg.FFMPEGSensorBase;
import org.sensorhub.impl.sensor.ffmpeg.config.FFMPEGConfig;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Authoritative collector for OSCAR's built-in Zero-Secret Site Architecture
 * &amp; Network Reference document across all 4 progressive logical levels.
 *
 * <p>Architectural invariants strictly honored:
 * <ul>
 *   <li><b>Zero DuckDB sessions and zero SQL queries</b> on every call.</li>
 *   <li><b>Zero {@code docker.sock} access</b>: reads only read-only host/UPS/TLS files.</li>
 *   <li><b>Zero live network probes</b>: reads cached in-memory state only (&lt;50 ms even at 50 lanes).</li>
 *   <li><b>Zero secret exposure</b>: passes the entire serialized document through
 *       {@link SupportBundleRedactor} and runs a post-redaction secret pattern check.</li>
 * </ul>
 */
public final class SiteReferenceCollector {

    private static final long MAX_OFFLINE_CONFIG_BYTES = 16L * 1024L * 1024L;
    private static final String UNASSIGNED_VIEW = "unassigned";

    private static final String DEFAULT_WEBRELAY_CHANNEL_MAP =
            "R1: Gamma Red Light + Sounder | R2: Neutron Blue Light | R3: Alarm Pulse | R4: Aux/Tamper";

    // Adversarial leak detector verifying no unredacted credentials survive into the final output.
    private static final Pattern LEAKED_URI_USERINFO = Pattern.compile(
            "(?i)\\b(?:rtsp|rtsps|http|https|smb|jdbc:postgresql|postgresql|postgres)://[^/\\s\"'<>?#]+:[^/\\s\"'<>?#]+@");
    private static final Pattern LEAKED_PEM_KEY = Pattern.compile(
            "-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----");
    private static final Pattern LEAKED_BEARER = Pattern.compile(
            "(?i)\\bAuthorization\\s*:\\s*(?:Bearer|Basic)\\s+(?!\\[REDACTED\\])[A-Za-z0-9+/=._-]{8,}");
    private static final Pattern LEAKED_OSCAR_TOKEN = Pattern.compile(
            "\\boscar_(?:fed|inv)_[A-Za-z0-9]{4,32}_[A-Za-z0-9_-]{4,}(?![A-Za-z0-9_-])");
    private static final Pattern LEAKED_SESSION_COOKIE = Pattern.compile(
            "(?i)\\b(?:OSCAR_SESSION|JSESSIONID)\\s*=\\s*(?!\\[REDACTED\\])[^;\\s\"',]+");
    private static final Pattern LEAKED_QUERY_SECRET = Pattern.compile(
            "(?i)[?&][A-Za-z0-9_.-]*(?:password|passwd|pwd|token|api[_-]?key|secret)=(?!\\[REDACTED\\])[^&\\s\"'#]+");
    private static final Pattern LEAKED_PASSWORD_FIELD = Pattern.compile(
            "(?i)\"(?:password|password_?hash|client_?secret|encrypted_?password|private_?key|secret_?key|passphrase|auth_?key|shared_?secret|signing_?key|encryption_?key|hmac_?key|smb_?password|webrelay_?password)\"\\s*:\\s*\"(?!\\[REDACTED\\]|\\s*\")[^\"]+\"");

    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .serializeNulls()
            .create();

    public record CollectorPaths(
            Path stateDir,
            Path archiveDir,
            Path logDir,
            Path hostHealthStatusFile,
            Path upsStatusFile,
            Path tlsCertFile,
            Path uffConfigFile
    ) {
        public static CollectorPaths defaults() {
            Path state = Path.of(System.getProperty("oscar.state.dir", ".")).toAbsolutePath().normalize();
            Path archive = Path.of(System.getProperty("oscar.archive.dir", "/var/lib/oscar/archive"));
            Path logs = Path.of(System.getProperty("oscar.log.dir", "/var/log/oscar"));
            return new CollectorPaths(
                    state,
                    archive,
                    logs,
                    HostHealthStatusInspector.resolveConfiguredStatusPath(null),
                    UpsStatusInspector.resolveConfiguredStatusPath(),
                    GatewayTlsCertInspector.resolveConfiguredCertPath(),
                    state.resolve("uff").resolve("uff-config.json")
            );
        }
    }

    public record CollectedSiteReference(
            SiteReferenceDocument document,
            JsonObject redactedJson
    ) {
    }

    private final Clock clock;
    private final CollectorPaths paths;

    public SiteReferenceCollector() {
        this(Clock.systemUTC(), CollectorPaths.defaults());
    }

    public SiteReferenceCollector(Clock clock, CollectorPaths paths) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.paths = Objects.requireNonNull(paths, "paths");
    }

    // -------------------------------------------------------------------------
    // Live JVM Collection Mode
    // -------------------------------------------------------------------------

    public CollectedSiteReference collectLive(ISensorHub hub, Locale locale) {
        Objects.requireNonNull(hub, "hub");
        Locale normLocale = ModuleI18nResolver.normalizeLocale(locale);
        ModuleRegistry registry = hub.getModuleRegistry();
        OSCARServiceModule oscar = registry != null ? registry.getModuleByType(OSCARServiceModule.class) : null;
        OSCARServiceConfig oscarCfg = oscar != null ? oscar.getConfiguration() : null;

        String siteName = firstNonBlank(
                oscarCfg != null ? oscarCfg.nodeName : null,
                oscarCfg != null ? oscarCfg.deploymentName : null,
                "OSCAR Deployment");
        String nodeId = oscarCfg != null ? safe(oscarCfg.nodeId) : "";
        String deploymentName = oscarCfg != null ? safe(oscarCfg.deploymentName) : "";
        String oscarVersion = resolveOscarVersion(deploymentName);

        // Collect devices across all loaded modules
        List<RpmDeviceEntry> rpms = new ArrayList<>();
        List<CameraDeviceEntry> cameras = new ArrayList<>();
        List<WebRelayDeviceEntry> webRelays = new ArrayList<>();
        List<MobileSecondaryEntry> mobileAndSecondary = new ArrayList<>();
        List<CargoUffShareEntry> cargoShares = new ArrayList<>();
        List<GenericModuleEntry> genericModules = new ArrayList<>();
        Map<String, List<LaneOperationalRow>> viewRows = new LinkedHashMap<>();

        int laneCount = 0;
        int ocrEnabledLanes = 0;
        int webRelaysEnabled = 0;
        int modulesRunning = 0;
        int modulesWithErrors = 0;
        int totalModules = 0;

        Set<String> handledModuleIds = new LinkedHashSet<>();

        if (registry != null && registry.getLoadedModules() != null) {
            List<IModule<?>> sorted = new ArrayList<>(registry.getLoadedModules());
            sorted.sort(Comparator.comparing(m -> safe(m.getName()), String.CASE_INSENSITIVE_ORDER));
            totalModules = sorted.size();

            for (IModule<?> mod : sorted) {
                if (mod == null) {
                    continue;
                }
                if (mod.getCurrentState() == ModuleEvent.ModuleState.STARTED) {
                    modulesRunning++;
                }
                if (mod.getCurrentError() != null) {
                    modulesWithErrors++;
                }

                if (mod instanceof MobileDetectorSystem mobile) {
                    handledModuleIds.add(mobile.getLocalID());
                    mobileAndSecondary.add(extractLiveMobileDetector(mobile));
                } else if (mod instanceof LaneSystem lane) {
                    handledModuleIds.add(lane.getLocalID());
                    laneCount++;
                    LaneConfig lc = lane.getConfiguration();
                    if (lc != null && lc.ocrConfig != null && lc.ocrConfig.enabled) {
                        ocrEnabledLanes++;
                    }
                    if (lc != null && lc.webRelayConfig != null && lc.webRelayConfig.enabled) {
                        webRelaysEnabled++;
                    }
                    collectLiveLane(lane, rpms, cameras, webRelays, viewRows);
                }
            }

            // WebID API root if configured on OSCARServiceConfig
            if (oscarCfg != null && oscarCfg.webIdApiRoot != null && !oscarCfg.webIdApiRoot.isBlank()) {
                SupportBundleRedactor.SanitizedUri webIdUri =
                        SupportBundleRedactor.stripUriUserinfo(oscarCfg.webIdApiRoot.trim());
                mobileAndSecondary.add(new MobileSecondaryEntry(
                        oscar.getLocalID(),
                        "WebID Isotope Identification Service",
                        "secondary",
                        "WebIdClient",
                        "WebID REST API",
                        extractUriHost(webIdUri.url()),
                        extractUriPort(webIdUri.url()),
                        webIdUri.url(),
                        false,
                        List.of(),
                        oscar.getCurrentState() != null ? oscar.getCurrentState().name() : "UNKNOWN",
                        null
                ));
            }

            // Cargo UFF SMB/Local share (live from CargoUffManager)
            if (oscar != null && oscar.getRuntimeExtensionsManager() != null) {
                RuntimeExtensionsManager ext = oscar.getRuntimeExtensionsManager();
                CargoUffManager uff = ext.getCargoUffManager();
                if (uff != null) {
                    CargoUffShareEntry entry = extractLiveCargoUff(uff);
                    if (entry != null) {
                        cargoShares.add(entry);
                    }
                }
            }

            // Generic ModuleRegistry Catch-All for EVERY other loaded module
            for (IModule<?> mod : sorted) {
                if (mod == null || handledModuleIds.contains(mod.getLocalID())) {
                    continue;
                }
                genericModules.add(extractLiveGenericModule(mod));
            }
        }

        // Accounts by role (usernames + roles ONLY — never passwords/hashes/tokens)
        List<AccountRoleEntry> accounts = collectLiveAccounts(hub);

        // Storage & Archive settings from loaded modules
        StorageConfigSummary storageCfg = extractLiveStorageConfig(registry, oscarCfg);

        // Deployment Mode inference
        DeploymentModeInfo modeInfo = inferDeploymentMode(registry, oscarCfg, accounts);

        return assembleAndVerify(
                "live",
                normLocale,
                siteName,
                nodeId,
                deploymentName,
                oscarVersion,
                modeInfo,
                laneCount,
                ocrEnabledLanes,
                webRelaysEnabled,
                totalModules,
                modulesRunning,
                modulesWithErrors,
                rpms,
                cameras,
                webRelays,
                mobileAndSecondary,
                cargoShares,
                genericModules,
                viewRows,
                accounts,
                storageCfg,
                oscarCfg
        );
    }

    // -------------------------------------------------------------------------
    // Offline config.json Collection Mode (CLI / Container Stopped)
    // -------------------------------------------------------------------------

    public CollectedSiteReference collectOffline(
            Path configJsonPath,
            Locale locale,
            String versionOverride,
            String deploymentModeOverride
    ) throws IOException {
        Objects.requireNonNull(configJsonPath, "configJsonPath");
        if (Files.isSymbolicLink(configJsonPath)
                || !Files.isRegularFile(configJsonPath, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Configuration file does not exist or is not a regular file: " + configJsonPath);
        }
        long size = Files.size(configJsonPath);
        if (size <= 0L || size > MAX_OFFLINE_CONFIG_BYTES) {
            throw new IOException("Configuration file size (" + size + " bytes) exceeds 16 MiB bound");
        }
        String raw = Files.readString(configJsonPath, StandardCharsets.UTF_8);
        JsonElement parsed = JsonParser.parseString(raw);
        if (parsed == null || !parsed.isJsonArray()) {
            throw new IOException("config.json must be a JSON array of module configurations");
        }
        JsonArray modules = parsed.getAsJsonArray();
        Locale normLocale = ModuleI18nResolver.normalizeLocale(locale);

        String siteName = "OSCAR Deployment";
        String nodeId = "";
        String deploymentName = "";
        String webIdApiRoot = "";
        boolean hasOidc = false;
        boolean hasFedAccounts = false;

        List<RpmDeviceEntry> rpms = new ArrayList<>();
        List<CameraDeviceEntry> cameras = new ArrayList<>();
        List<WebRelayDeviceEntry> webRelays = new ArrayList<>();
        List<MobileSecondaryEntry> mobileAndSecondary = new ArrayList<>();
        List<CargoUffShareEntry> cargoShares = new ArrayList<>();
        List<GenericModuleEntry> genericModules = new ArrayList<>();
        Map<String, List<LaneOperationalRow>> viewRows = new LinkedHashMap<>();
        List<AccountRoleEntry> accounts = new ArrayList<>();

        StorageConfigSummary storageCfg = new StorageConfigSummary();
        int laneCount = 0;
        int ocrEnabledLanes = 0;
        int webRelaysEnabled = 0;
        int totalModules = 0;

        for (JsonElement el : modules) {
            if (el == null || !el.isJsonObject()) {
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            totalModules++;
            String objClass = getStr(obj, "objClass");
            String modClass = getStr(obj, "moduleClass");
            String modId = getStr(obj, "id");
            String modName = getStr(obj, "name");
            boolean autoStart = getBool(obj, "autoStart", false);

            if (objClass.endsWith(".OSCARServiceConfig") || modClass.endsWith(".OSCARServiceModule")) {
                nodeId = getStr(obj, "nodeId");
                deploymentName = getStr(obj, "deploymentName");
                siteName = firstNonBlank(getStr(obj, "nodeName"), deploymentName, siteName);
                webIdApiRoot = getStr(obj, "webIdApiRoot");
                extractOfflineVideoRetention(obj, storageCfg);
                genericModules.add(buildOfflineGenericModule(obj, "oscar"));
            } else if (objClass.endsWith(".MobileDetectorConfig") || modClass.endsWith(".MobileDetectorSystem")) {
                mobileAndSecondary.add(extractOfflineMobileDetector(obj));
            } else if (objClass.endsWith(".LaneConfig") || modClass.endsWith(".LaneSystem")) {
                laneCount++;
                if (obj.has("ocrConfig") && obj.get("ocrConfig").isJsonObject()
                        && getBool(obj.getAsJsonObject("ocrConfig"), "enabled", false)) {
                    ocrEnabledLanes++;
                }
                if (obj.has("webRelayConfig") && obj.get("webRelayConfig").isJsonObject()
                        && getBool(obj.getAsJsonObject("webRelayConfig"), "enabled", false)) {
                    webRelaysEnabled++;
                }
                collectOfflineLane(obj, rpms, cameras, webRelays, viewRows);
            } else if (objClass.endsWith(".BasicSecurityRealmConfig")) {
                extractOfflineAccounts(obj, accounts);
                genericModules.add(buildOfflineGenericModule(obj, "security"));
            } else if (objClass.endsWith(".BasicSessionConfig")) {
                if (getBool(obj, "oidcEnabled", false)) {
                    hasOidc = true;
                }
                genericModules.add(buildOfflineGenericModule(obj, "security"));
            } else {
                extractOfflineArchiveSettings(obj, storageCfg);
                String cat = classifyCategoryByClassName(modClass, objClass);
                genericModules.add(buildOfflineGenericModule(obj, cat));
            }
        }

        if (!webIdApiRoot.isBlank()) {
            SupportBundleRedactor.SanitizedUri uri = SupportBundleRedactor.stripUriUserinfo(webIdApiRoot);
            mobileAndSecondary.add(new MobileSecondaryEntry(
                    "oscar-service",
                    "WebID Isotope Identification Service",
                    "secondary",
                    "WebIdClient",
                    "WebID REST API",
                    extractUriHost(uri.url()),
                    extractUriPort(uri.url()),
                    uri.url(),
                    false,
                    List.of(),
                    "CONFIGURED",
                    null
            ));
        }

        // Offline uff-config.json if present
        CargoUffShareEntry offlineUff = readOfflineCargoUff(paths.uffConfigFile());
        if (offlineUff != null) {
            cargoShares.add(offlineUff);
        }

        for (AccountRoleEntry acc : accounts) {
            if ("federation".equals(acc.accountType())) {
                hasFedAccounts = true;
                break;
            }
        }

        String oscarVersion = firstNonBlank(versionOverride, resolveOscarVersion(deploymentName));
        DeploymentModeInfo modeInfo = resolveDeploymentModeOverride(deploymentModeOverride, hasOidc, hasFedAccounts);

        return assembleAndVerify(
                "offline-config",
                normLocale,
                siteName,
                nodeId,
                deploymentName,
                oscarVersion,
                modeInfo,
                laneCount,
                ocrEnabledLanes,
                webRelaysEnabled,
                totalModules,
                0,
                0,
                rpms,
                cameras,
                webRelays,
                mobileAndSecondary,
                cargoShares,
                genericModules,
                viewRows,
                accounts,
                storageCfg,
                null
        );
    }

    // -------------------------------------------------------------------------
    // Assembly, SVG Generation & Mandatory Zero-Secret Verification
    // -------------------------------------------------------------------------

    private CollectedSiteReference assembleAndVerify(
            String collectionMode,
            Locale normLocale,
            String siteName,
            String nodeId,
            String deploymentName,
            String oscarVersion,
            DeploymentModeInfo modeInfo,
            int laneCount,
            int ocrEnabledLanes,
            int webRelaysEnabled,
            int totalModules,
            int modulesRunning,
            int modulesWithErrors,
            List<RpmDeviceEntry> rpms,
            List<CameraDeviceEntry> cameras,
            List<WebRelayDeviceEntry> webRelays,
            List<MobileSecondaryEntry> mobileAndSecondary,
            List<CargoUffShareEntry> cargoShares,
            List<GenericModuleEntry> genericModules,
            Map<String, List<LaneOperationalRow>> viewRows,
            List<AccountRoleEntry> accounts,
            StorageConfigSummary storageCfg,
            OSCARServiceConfig oscarCfg
    ) {
        // Build Level 2 view groups sorted deterministically (unassigned last)
        List<OperationalViewGroup> level2 = buildOperationalViewGroups(viewRows);

        // Role counts
        Map<String, Integer> accountsByRole = new LinkedHashMap<>();
        accountsByRole.put("admin", 0);
        accountsByRole.put("operator", 0);
        accountsByRole.put("viewer", 0);
        accountsByRole.put("federation", 0);
        for (AccountRoleEntry acc : accounts) {
            if ("federation".equals(acc.accountType())) {
                accountsByRole.merge("federation", 1, Integer::sum);
            } else {
                for (String role : acc.roles()) {
                    String r = role.toLowerCase(Locale.ROOT);
                    accountsByRole.merge(r, 1, Integer::sum);
                }
            }
        }

        int namedViewCount = (int) level2.stream().filter(g -> !UNASSIGNED_VIEW.equals(g.viewKey())).count();
        AssetCounts counts = new AssetCounts(
                laneCount,
                namedViewCount,
                rpms.size(),
                cameras.size(),
                webRelaysEnabled,
                webRelays.size(),
                ocrEnabledLanes,
                (int) mobileAndSecondary.stream().filter(m -> "mobile".equals(m.category())).count(),
                cargoShares.size(),
                genericModules.size(),
                totalModules,
                accounts.size(),
                accountsByRole
        );

        // Inspect read-only Host Health, UPS, TLS, Filesystems (zero docker.sock, zero SQL)
        HostHealthStatusInspector hostInspector = new HostHealthStatusInspector(paths.hostHealthStatusFile(), clock);
        HostHealthStatusInspector.HostHealthStatus hostHealth = hostInspector.inspect();
        Map<String, Object> extHost = hostInspector.inspectExtendedHostMetadata();
        UpsStatusInspector.UpsStatus upsStatus = new UpsStatusInspector(paths.upsStatusFile(), clock).inspect();
        GatewayTlsCertInspector.GatewayTlsStatus tlsStatus =
                new GatewayTlsCertInspector(paths.tlsCertFile(), clock).inspect();

        Map<String, FilesystemUsage> filesystems = new LinkedHashMap<>();
        filesystems.put("stateDir", inspectFilesystem(paths.stateDir()));
        filesystems.put("filesDir", inspectFilesystem(paths.stateDir().resolve("files")));
        filesystems.put("archiveDir", inspectFilesystem(paths.archiveDir()));
        filesystems.put("logDir", inspectFilesystem(paths.logDir()));

        String hostPosture = !hostHealth.configured() ? "UNCONFIGURED"
                : hostHealth.stale() ? "STALE" : "OK";
        String storagePosture = computeStoragePosture(filesystems);
        String backupPosture = computeBackupPosture(hostHealth);
        String overallPosture = computeOverallPosture(modulesWithErrors, storagePosture, upsStatus.status(), tlsStatus.status());

        HealthPosture posture = new HealthPosture(
                overallPosture,
                modulesRunning,
                modulesWithErrors,
                hostPosture,
                storagePosture,
                upsStatus.status(),
                tlsStatus.status(),
                tlsStatus.daysRemaining(),
                backupPosture
        );

        Level1Overview level1 = new Level1Overview(
                siteName,
                nodeId,
                deploymentName,
                oscarVersion,
                modeInfo.code(),
                modeInfo.detail(),
                counts,
                posture,
                ""
        );

        Level3DeviceInventory level3 = new Level3DeviceInventory(
                rpms,
                cameras,
                webRelays,
                mobileAndSecondary,
                cargoShares,
                genericModules
        );

        HostEnvironment hostEnv = buildHostEnvironment(hostHealth, extHost);
        StorageAndProtection storage = buildStorageAndProtection(
                storageCfg, oscarCfg, filesystems, hostHealth, extHost, upsStatus, tlsStatus, backupPosture);
        List<PortBoundaryEntry> portMatrix = buildPortBoundaryMatrix(modeInfo.code(), !cargoShares.isEmpty(), webRelaysEnabled > 0);
        QuickReference quickRef = new QuickReference(
                "https://<site-host>/",
                "https://<site-host>/admin/",
                "https://<site-host>/health/",
                "https://<site-host>/users/",
                "./oscar.sh status",
                "./oscar.sh site-reference --format html --output site-reference.html",
                "./oscar.sh support-bundle",
                "./oscar.sh backup"
        );

        Level4Infrastructure level4 = new Level4Infrastructure(
                hostEnv,
                storage,
                portMatrix,
                accounts,
                accountsByRole,
                quickRef
        );

        String generatedAt = clock.instant().toString();
        SiteReferenceDocument draftDoc = new SiteReferenceDocument(
                SiteReferenceModels.SCHEMA_VERSION,
                generatedAt,
                normLocale.getLanguage(),
                ModuleI18nResolver.textDirection(normLocale),
                collectionMode,
                level1,
                level2,
                level3,
                level4,
                new RedactionVerification(true, 0, 0, true)
        );

        // Mandatory final pass through SupportBundleRedactor + adversarial pattern verification
        SupportBundleRedactor.RedactionStats stats = new SupportBundleRedactor.RedactionStats();
        JsonObject rawTree = GSON.toJsonTree(draftDoc).getAsJsonObject();
        JsonElement redactedEl = SupportBundleRedactor.redactJson(rawTree, stats);
        JsonObject redactedObj = redactedEl != null && redactedEl.isJsonObject()
                ? redactedEl.getAsJsonObject()
                : new JsonObject();

        // Generate topology SVG exclusively from post-redaction document fields so no unredacted
        // label or view key can bypass SupportBundleRedactor into the inline SVG output.
        SiteReferenceDocument postRedactionDoc = GSON.fromJson(redactedObj, SiteReferenceDocument.class);
        Level1Overview redactedL1 = postRedactionDoc != null ? postRedactionDoc.level1Overview() : null;
        List<OperationalViewGroup> redactedL2 = postRedactionDoc != null ? postRedactionDoc.level2OperationalViews() : level2;
        String topologySvg = SiteTopologySvgGenerator.generate(
                redactedL1 != null ? redactedL1.siteName() : siteName,
                redactedL1 != null ? redactedL1.oscarVersion() : oscarVersion,
                redactedL1 != null ? redactedL1.deploymentMode() : modeInfo.code(),
                redactedL1 != null && redactedL1.assetCounts() != null ? redactedL1.assetCounts() : counts,
                redactedL2 != null ? redactedL2 : level2,
                normLocale);
        if (redactedObj.has("level1Overview") && redactedObj.get("level1Overview").isJsonObject()) {
            redactedObj.getAsJsonObject("level1Overview").addProperty("topologySvg", topologySvg);
        }

        int leakedCount = countLeakedSecretPatterns(GSON.toJson(redactedObj));
        RedactionVerification verification = new RedactionVerification(
                true,
                stats.totalRedactions(),
                leakedCount,
                leakedCount == 0
        );
        redactedObj.add("redactionVerification", GSON.toJsonTree(verification));

        SiteReferenceDocument finalDoc = GSON.fromJson(redactedObj, SiteReferenceDocument.class);
        return new CollectedSiteReference(finalDoc, redactedObj);
    }

    // -------------------------------------------------------------------------
    // Live Device Extractors
    // -------------------------------------------------------------------------

    private static void collectLiveLane(
            LaneSystem lane,
            List<RpmDeviceEntry> rpms,
            List<CameraDeviceEntry> cameras,
            List<WebRelayDeviceEntry> webRelays,
            Map<String, List<LaneOperationalRow>> viewRows
    ) {
        LaneConfig lc = lane.getConfiguration();
        String laneId = safe(lane.getLocalID());
        String laneName = safe(lane.getName());
        String uniqueId = lc != null ? safe(lc.uniqueID) : "";
        List<String> views = (lc != null && lc.operationalViewKeys != null && !lc.operationalViewKeys.isEmpty())
                ? lc.operationalViewKeys.stream().filter(v -> v != null && !v.isBlank()).map(String::trim).toList()
                : List.of();
        String laneState = lane.getCurrentState() != null ? lane.getCurrentState().name() : "UNKNOWN";

        // 1) RPM extraction
        RPMConfig rpmCfg = lc != null && lc.laneOptionsConfig != null ? lc.laneOptionsConfig.rpmConfig : null;
        IModule<?> rpmMember = findRpmMember(lane);
        String rpmType = AdminLaneAndServiceFacade.describeRpmType(rpmCfg);
        boolean emlEnabled = rpmCfg instanceof RapiscanRPMConfig rap && rap.emlConfig != null && rap.emlConfig.emlEnabled;
        String rpmHost = rpmCfg != null ? safe(rpmCfg.remoteHost) : "";
        Integer rpmPort = rpmCfg != null && rpmCfg.remotePort > 0 ? rpmCfg.remotePort : null;
        String rpmProtocol = rpmCfg instanceof AspectRPMConfig ? "Modbus TCP" : "TCP";
        String rpmState = rpmMember != null && rpmMember.getCurrentState() != null
                ? rpmMember.getCurrentState().name() : laneState;
        Throwable rpmErr = rpmMember != null ? rpmMember.getCurrentError() : lane.getCurrentError();
        String rpmLiveStatus = rpmErr != null ? "FAULT"
                : (rpmMember != null && rpmMember.isStarted()) || lane.isStarted() ? "ONLINE" : "STOPPED";

        if (rpmCfg != null || rpmMember != null) {
            rpms.add(new RpmDeviceEntry(
                    rpmMember != null ? safe(rpmMember.getLocalID()) : laneId,
                    laneId,
                    laneName,
                    views,
                    rpmMember != null ? rpmMember.getClass().getSimpleName() : rpmType,
                    rpmType,
                    rpmHost,
                    rpmPort,
                    rpmProtocol,
                    emlEnabled,
                    lc == null || lc.autoStart,
                    lc != null && lc.autoStart,
                    rpmState,
                    rpmLiveStatus,
                    rpmErr != null ? SupportBundleRedactor.redactText(safe(rpmErr.getMessage()), null) : null
            ));
        }

        // 2) Cameras extraction (both LaneOptionsConfig AND live child FFMPEGSensorBase instances)
        List<FFMPEGSensorBase<?>> liveCams = new ArrayList<>();
        if (lane.getMembers() != null) {
            for (var member : lane.getMembers().values()) {
                if (member instanceof FFMPEGSensorBase<?> cam) {
                    liveCams.add(cam);
                }
            }
        }
        boolean laneOcrEnabled = lc != null && lc.ocrConfig != null && lc.ocrConfig.enabled;
        List<String> ocrCamAllowlist = (lc != null && lc.ocrConfig != null && lc.ocrConfig.cameraUids != null)
                ? lc.ocrConfig.cameraUids : List.of();

        List<FFMpegConfig> configuredCams = (lc != null && lc.laneOptionsConfig != null && lc.laneOptionsConfig.ffmpegConfig != null)
                ? lc.laneOptionsConfig.ffmpegConfig : List.of();
        int camTotal = Math.max(configuredCams.size(), liveCams.size());
        List<String> camSummaryParts = new ArrayList<>();

        for (int i = 0; i < camTotal; i++) {
            FFMpegConfig cfgCam = i < configuredCams.size() ? configuredCams.get(i) : null;
            FFMPEGSensorBase<?> liveCam = i < liveCams.size() ? liveCams.get(i) : null;

            String camId = liveCam != null ? safe(liveCam.getLocalID()) : laneId + "-cam-" + i;
            String camName = liveCam != null && !safe(liveCam.getName()).isBlank()
                    ? liveCam.getName()
                    : laneName + " Camera " + (i + 1);
            String camType = cfgCam != null ? AdminLaneAndServiceFacade.describeCameraType(cfgCam) : "FFMPEG";
            String driver = liveCam != null ? liveCam.getClass().getSimpleName() : "FFMPEGSensor";

            String rawConnUrl = "";
            if (liveCam != null && liveCam.getConfiguration() instanceof FFMPEGConfig fCfg && fCfg.connection != null) {
                rawConnUrl = safe(fCfg.connection.connectionString);
            }
            if (rawConnUrl.isBlank() && cfgCam != null) {
                String path = AdminLaneAndServiceFacade.extractCameraStreamPath(cfgCam);
                String host = safe(cfgCam.remoteHost);
                if (!host.isBlank()) {
                    rawConnUrl = host.contains("://") ? host : "rtsp://" + host + (path.startsWith("/") ? path : "/" + path);
                }
            }

            SupportBundleRedactor.SanitizedUri sanitizedStream = SupportBundleRedactor.stripUriUserinfo(rawConnUrl);
            SupportBundleRedactor.SanitizedUri sanitizedLow =
                    SupportBundleRedactor.stripUriUserinfo(cfgCam != null ? cfgCam.lowBitrateStreamPath : null);
            boolean authConfigured = sanitizedStream.authConfigured()
                    || sanitizedLow.authConfigured()
                    || (cfgCam != null && cfgCam.password != null && !cfgCam.password.isEmpty());

            String camHost = firstNonBlank(
                    extractUriHost(sanitizedStream.url()),
                    cfgCam != null ? SupportBundleRedactor.stripUriUserinfo(cfgCam.remoteHost).url() : null);
            Integer camPort = extractUriPort(sanitizedStream.url());
            if (camPort == null && sanitizedStream.url().toLowerCase(Locale.ROOT).startsWith("rtsp://")) {
                camPort = 554;
            }
            String relayPath = liveCam != null ? liveCam.getActiveMediaMtxRelayPath() : null;
            String liveCodec = liveCam != null ? liveCam.getLiveVideoCodec() : null;
            int[] liveDims = liveCam != null ? liveCam.getLiveVideoDimensions() : null;
            String liveRes = (liveDims != null && liveDims.length >= 2 && liveDims[0] > 0 && liveDims[1] > 0)
                    ? liveDims[0] + "x" + liveDims[1] : null;
            Double liveFps = liveCam != null ? liveCam.getLiveVideoFps() : null;
            String camState = liveCam != null && liveCam.getCurrentState() != null
                    ? liveCam.getCurrentState().name() : laneState;
            String streamHealth = liveCam == null ? "CONFIGURED"
                    : liveCam.getCurrentError() != null ? "FAULT"
                    : liveCam.isStarted() ? "STREAMING" : "STOPPED";
            String camUid = liveCam != null ? safe(liveCam.getUniqueIdentifier()) : "";
            boolean ocrAttached = laneOcrEnabled
                    && (ocrCamAllowlist.isEmpty() || ocrCamAllowlist.contains(camUid));

            cameras.add(new CameraDeviceEntry(
                    camId,
                    camName,
                    laneId,
                    laneName,
                    views,
                    driver,
                    camType,
                    camHost,
                    camPort,
                    sanitizedStream.url(),
                    sanitizedLow.url(),
                    authConfigured,
                    relayPath,
                    ocrAttached,
                    liveCodec,
                    liveRes,
                    liveFps,
                    camState,
                    streamHealth
            ));
            camSummaryParts.add(camType + (camHost.isBlank() ? "" : "@" + camHost));
        }

        // 3) WebRelay extraction
        WebRelayConfig wr = lc != null ? lc.webRelayConfig : null;
        boolean wrEnabled = wr != null && wr.enabled;
        String wrMode = wr != null && wr.mode != null ? wr.mode.name() : "AUTO";
        Boolean wrPrimaryReachable = null;
        Long wrLatencyMs = null;
        Boolean wrAncillaryReachable = null;
        LaneWebRelayController wrController = lane.getWebRelayController();
        if (wrController != null) {
            LaneWebRelayController.ControllerStatusSnapshot snap = wrController.getStatusSnapshot();
            if (snap != null) {
                WebRelayQuadClient.RelayStateSnapshot p = snap.primaryState();
                if (p != null) {
                    wrPrimaryReachable = p.online();
                    wrLatencyMs = p.latencyMs();
                }
                WebRelayQuadClient.RelayStateSnapshot a = snap.ancillaryState();
                if (a != null && snap.ancillaryEnabled()) {
                    wrAncillaryReachable = a.online();
                }
            }
        }
        if (wr != null && (wr.enabled || (wr.primaryHost != null && !wr.primaryHost.isBlank()))) {
            webRelays.add(new WebRelayDeviceEntry(
                    laneId,
                    laneName,
                    views,
                    wr.enabled,
                    wrMode,
                    safe(wr.primaryHost),
                    wr.primaryPort > 0 ? wr.primaryPort : WebRelayConfig.DEFAULT_PORT,
                    wr.ancillaryEnabled,
                    safe(wr.ancillaryHost),
                    wr.ancillaryPort > 0 ? wr.ancillaryPort : WebRelayConfig.DEFAULT_PORT,
                    DEFAULT_WEBRELAY_CHANNEL_MAP,
                    "PASS_THROUGH on OSCAR shutdown/loss",
                    wr.password != null && !wr.password.isEmpty(),
                    wrPrimaryReachable,
                    wrLatencyMs,
                    wrAncillaryReachable
            ));
        }

        // 4) Level 2 operational row per view (or unassigned)
        String health = (lane.getCurrentError() != null || "FAULT".equals(rpmLiveStatus))
                ? "FAULT"
                : lane.isStarted() ? "ONLINE" : "STOPPED";
        String rpmEndpoint = rpmHost.isBlank() ? "-" : (rpmPort != null ? rpmHost + ":" + rpmPort : rpmHost);
        LaneOperationalRow row = new LaneOperationalRow(
                laneId,
                laneName,
                uniqueId,
                rpmType,
                rpmEndpoint,
                camTotal,
                String.join(", ", camSummaryParts),
                wrEnabled,
                wrEnabled ? wrMode : "DISABLED",
                wrPrimaryReachable,
                laneOcrEnabled,
                emlEnabled,
                laneState,
                health
        );
        if (views.isEmpty()) {
            viewRows.computeIfAbsent(UNASSIGNED_VIEW, k -> new ArrayList<>()).add(row);
        } else {
            for (String v : views) {
                viewRows.computeIfAbsent(v, k -> new ArrayList<>()).add(row);
            }
        }
    }

    private static MobileSecondaryEntry extractLiveMobileDetector(MobileDetectorSystem mobile) {
        MobileDetectorConfig cfg = mobile.getConfiguration();
        RPMConfig det = cfg != null ? cfg.detectorConfig : null;
        if (det == null && cfg != null && cfg.laneOptionsConfig != null) {
            det = cfg.laneOptionsConfig.rpmConfig;
        }
        String host = det != null ? safe(det.remoteHost) : "";
        Integer port = det != null && det.remotePort > 0 ? det.remotePort : null;
        String endpoint = host.isBlank() ? "" : (port != null ? host + ":" + port : host);
        Throwable err = mobile.getCurrentError();
        return new MobileSecondaryEntry(
                safe(mobile.getLocalID()),
                safe(mobile.getName()),
                "mobile",
                mobile.getClass().getSimpleName(),
                AdminLaneAndServiceFacade.describeRpmType(det),
                host,
                port,
                endpoint,
                true,
                cfg != null && cfg.operationalViewKeys != null ? new ArrayList<>(cfg.operationalViewKeys) : List.of(),
                mobile.getCurrentState() != null ? mobile.getCurrentState().name() : "UNKNOWN",
                err != null ? SupportBundleRedactor.redactText(safe(err.getMessage()), null) : null
        );
    }

    private static CargoUffShareEntry extractLiveCargoUff(CargoUffManager uff) {
        Map<String, Object> status = uff.getAdminStatus();
        if (status == null || status.isEmpty()) {
            return null;
        }
        boolean enabled = Boolean.TRUE.equals(status.get("enabled"));
        String sourceType = status.get("sourceType") != null ? status.get("sourceType").toString() : "smb";
        String rawShareUrl = status.get("shareUrl") != null ? status.get("shareUrl").toString() : "";
        String localPath = status.get("localPath") != null ? status.get("localPath").toString() : "";
        String subPath = status.get("subPath") != null ? status.get("subPath").toString() : "";
        if (!enabled && rawShareUrl.isBlank() && localPath.isBlank()) {
            return null;
        }
        SupportBundleRedactor.SanitizedUri sanitized = SupportBundleRedactor.stripUriUserinfo(rawShareUrl);
        String shareDisplay = "local".equalsIgnoreCase(sourceType) ? localPath : sanitized.url();
        String host = "local".equalsIgnoreCase(sourceType) ? "localhost" : extractSmbHost(shareDisplay);
        boolean authConfigured = Boolean.TRUE.equals(status.get("hasPassword"))
                || Boolean.TRUE.equals(status.get("passwordConfigured"))
                || sanitized.authConfigured();
        int corrMin = status.get("correlationWindowMinutes") instanceof Number n ? n.intValue() : 60;
        boolean fuzzy = !Boolean.FALSE.equals(status.get("allowFuzzyOcrMatch"));
        Integer indexedCount = status.get("indexedCount") instanceof Number n ? n.intValue() : null;
        String indexHealth = status.get("lastError") != null && !status.get("lastError").toString().isBlank()
                ? "ERROR"
                : enabled ? "HEALTHY" : "DISABLED";
        return new CargoUffShareEntry(
                enabled,
                sourceType,
                "local".equalsIgnoreCase(sourceType) ? "Local Filesystem" : "SMBv2/SMBv3",
                host,
                shareDisplay,
                subPath,
                authConfigured,
                corrMin,
                fuzzy,
                indexHealth,
                indexedCount
        );
    }

    private static GenericModuleEntry extractLiveGenericModule(IModule<?> mod) {
        ModuleConfig cfg = mod.getConfiguration();
        JsonObject cfgJson = cfg != null ? AdminConfigJsonCodec.toJsonObject(cfg) : new JsonObject();
        List<String> endpoints = extractSanitizedEndpointsFromJson(cfgJson);
        Throwable err = mod.getCurrentError();
        return new GenericModuleEntry(
                safe(mod.getLocalID()),
                safe(mod.getName()),
                classifyCategoryByModule(mod),
                mod.getClass().getName(),
                cfg != null ? cfg.getClass().getName() : "",
                cfg != null && cfg.autoStart,
                cfg != null && cfg.autoStart,
                mod.getCurrentState() != null ? mod.getCurrentState().name() : "UNKNOWN",
                err != null ? SupportBundleRedactor.redactText(safe(err.getMessage()), null) : null,
                endpoints
        );
    }

    private static List<AccountRoleEntry> collectLiveAccounts(ISensorHub hub) {
        List<AccountRoleEntry> out = new ArrayList<>();
        ISecurityManager sm = hub.getSecurityManager();
        if (sm == null) {
            return out;
        }
        try {
            IUserRegistry userReg = sm.getUserRegistry();
            if (userReg == null) {
                return out;
            }
            List<IUserInfo> users = new ArrayList<>(userReg.values());
            users.sort(Comparator.comparing(u -> safe(u.getId()), String.CASE_INSENSITIVE_ORDER));
            for (IUserInfo user : users) {
                if (user == null || user.getId() == null || user.getId().isBlank()) {
                    continue;
                }
                String username = user.getId().trim();
                List<String> roles = user.getRoles() != null
                        ? user.getRoles().stream().filter(Objects::nonNull).map(String::trim).sorted().toList()
                        : List.of();
                String acctType = username.toLowerCase(Locale.ROOT).startsWith("svc-fed-")
                        ? "federation" : "interactive";
                out.add(new AccountRoleEntry(
                        username,
                        safe(user.getName()),
                        roles,
                        acctType
                ));
            }
        } catch (IllegalStateException ignored) {
            // No user registry active
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // Offline JSON Extractors
    // -------------------------------------------------------------------------

    private static void collectOfflineLane(
            JsonObject laneObj,
            List<RpmDeviceEntry> rpms,
            List<CameraDeviceEntry> cameras,
            List<WebRelayDeviceEntry> webRelays,
            Map<String, List<LaneOperationalRow>> viewRows
    ) {
        String laneId = getStr(laneObj, "id");
        String laneName = getStr(laneObj, "name");
        String uniqueId = getStr(laneObj, "uniqueID");
        boolean autoStart = getBool(laneObj, "autoStart", true);
        List<String> views = getStringList(laneObj, "operationalViewKeys");

        JsonObject opts = laneObj.has("laneOptionsConfig") && laneObj.get("laneOptionsConfig").isJsonObject()
                ? laneObj.getAsJsonObject("laneOptionsConfig") : null;

        // RPM
        JsonObject rpmObj = opts != null && opts.has("rpmConfig") && opts.get("rpmConfig").isJsonObject()
                ? opts.getAsJsonObject("rpmConfig") : null;
        String rpmType = rpmObj != null ? shortClassName(getStr(rpmObj, "objClass")) : "NONE";
        String rpmHost = rpmObj != null ? getStr(rpmObj, "remoteHost") : "";
        Integer rpmPort = rpmObj != null ? getIntOrNull(rpmObj, "remotePort") : null;
        boolean emlEnabled = rpmObj != null && rpmObj.has("emlConfig") && rpmObj.get("emlConfig").isJsonObject()
                && getBool(rpmObj.getAsJsonObject("emlConfig"), "emlEnabled", false);
        if (rpmObj != null) {
            rpms.add(new RpmDeviceEntry(
                    laneId + "-rpm",
                    laneId,
                    laneName,
                    views,
                    rpmType,
                    normalizeRpmModelName(rpmType),
                    rpmHost,
                    rpmPort,
                    rpmType.contains("Aspect") ? "Modbus TCP" : "TCP",
                    emlEnabled,
                    autoStart,
                    autoStart,
                    "CONFIGURED",
                    "OFFLINE",
                    null
            ));
        }

        // Cameras
        boolean ocrEnabled = laneObj.has("ocrConfig") && laneObj.get("ocrConfig").isJsonObject()
                && getBool(laneObj.getAsJsonObject("ocrConfig"), "enabled", false);
        List<String> camSummaryParts = new ArrayList<>();
        int camCount = 0;
        if (opts != null && opts.has("ffmpegConfig") && opts.get("ffmpegConfig").isJsonArray()) {
            JsonArray arr = opts.getAsJsonArray("ffmpegConfig");
            for (int i = 0; i < arr.size(); i++) {
                JsonElement el = arr.get(i);
                if (el == null || !el.isJsonObject()) {
                    continue;
                }
                camCount++;
                JsonObject cam = el.getAsJsonObject();
                String camClass = shortClassName(getStr(cam, "objClass"));
                String camHost = getStr(cam, "remoteHost");
                String rawPath = getStr(cam, "streamPath");
                String rawUrl = camHost.isBlank() ? rawPath
                        : (camHost.contains("://") ? camHost : "rtsp://" + camHost + (rawPath.startsWith("/") || rawPath.isBlank() ? rawPath : "/" + rawPath));
                SupportBundleRedactor.SanitizedUri sanitizedStream = SupportBundleRedactor.stripUriUserinfo(rawUrl);
                SupportBundleRedactor.SanitizedUri sanitizedLow =
                        SupportBundleRedactor.stripUriUserinfo(getStr(cam, "lowBitrateStreamPath"));
                boolean authConfigured = sanitizedStream.authConfigured()
                        || sanitizedLow.authConfigured()
                        || !getStr(cam, "password").isBlank();
                String sanitizedCamHost = firstNonBlank(
                        extractUriHost(sanitizedStream.url()),
                        SupportBundleRedactor.stripUriUserinfo(camHost).url());
                cameras.add(new CameraDeviceEntry(
                        laneId + "-cam-" + i,
                        laneName + " Camera " + (i + 1),
                        laneId,
                        laneName,
                        views,
                        "FFMPEGSensor",
                        normalizeCameraModelName(camClass),
                        sanitizedCamHost,
                        extractUriPort(sanitizedStream.url()),
                        sanitizedStream.url(),
                        sanitizedLow.url(),
                        authConfigured,
                        null,
                        ocrEnabled,
                        null,
                        null,
                        null,
                        "CONFIGURED",
                        "OFFLINE"
                ));
                camSummaryParts.add(normalizeCameraModelName(camClass) + (sanitizedCamHost.isBlank() ? "" : "@" + sanitizedCamHost));
            }
        }

        // WebRelay
        JsonObject wr = laneObj.has("webRelayConfig") && laneObj.get("webRelayConfig").isJsonObject()
                ? laneObj.getAsJsonObject("webRelayConfig") : null;
        boolean wrEnabled = wr != null && getBool(wr, "enabled", false);
        String wrMode = wr != null ? firstNonBlank(getStr(wr, "mode"), "AUTO") : "AUTO";
        if (wr != null && (wrEnabled || !getStr(wr, "primaryHost").isBlank())) {
            webRelays.add(new WebRelayDeviceEntry(
                    laneId,
                    laneName,
                    views,
                    wrEnabled,
                    wrMode,
                    getStr(wr, "primaryHost"),
                    getIntOrDefault(wr, "primaryPort", WebRelayConfig.DEFAULT_PORT),
                    getBool(wr, "ancillaryEnabled", false),
                    getStr(wr, "ancillaryHost"),
                    getIntOrDefault(wr, "ancillaryPort", WebRelayConfig.DEFAULT_PORT),
                    DEFAULT_WEBRELAY_CHANNEL_MAP,
                    "PASS_THROUGH on OSCAR shutdown/loss",
                    !getStr(wr, "password").isBlank(),
                    null,
                    null,
                    null
            ));
        }

        String rpmEndpoint = rpmHost.isBlank() ? "-" : (rpmPort != null ? rpmHost + ":" + rpmPort : rpmHost);
        LaneOperationalRow row = new LaneOperationalRow(
                laneId,
                laneName,
                uniqueId,
                normalizeRpmModelName(rpmType),
                rpmEndpoint,
                camCount,
                String.join(", ", camSummaryParts),
                wrEnabled,
                wrEnabled ? wrMode : "DISABLED",
                null,
                ocrEnabled,
                emlEnabled,
                "CONFIGURED",
                "OFFLINE"
        );
        if (views.isEmpty()) {
            viewRows.computeIfAbsent(UNASSIGNED_VIEW, k -> new ArrayList<>()).add(row);
        } else {
            for (String v : views) {
                viewRows.computeIfAbsent(v, k -> new ArrayList<>()).add(row);
            }
        }
    }

    private static MobileSecondaryEntry extractOfflineMobileDetector(JsonObject obj) {
        JsonObject det = obj.has("detectorConfig") && obj.get("detectorConfig").isJsonObject()
                ? obj.getAsJsonObject("detectorConfig") : null;
        String model = det != null ? normalizeRpmModelName(shortClassName(getStr(det, "objClass"))) : "MOBILE";
        String host = det != null ? getStr(det, "remoteHost") : "";
        Integer port = det != null ? getIntOrNull(det, "remotePort") : null;
        return new MobileSecondaryEntry(
                getStr(obj, "id"),
                getStr(obj, "name"),
                "mobile",
                "MobileDetectorSystem",
                model,
                host,
                port,
                host.isBlank() ? "" : (port != null ? host + ":" + port : host),
                true,
                getStringList(obj, "operationalViewKeys"),
                "CONFIGURED",
                null
        );
    }

    private static void extractOfflineAccounts(JsonObject realmObj, List<AccountRoleEntry> out) {
        if (!realmObj.has("users") || !realmObj.get("users").isJsonArray()) {
            return;
        }
        for (JsonElement el : realmObj.getAsJsonArray("users")) {
            if (el == null || !el.isJsonObject()) {
                continue;
            }
            JsonObject u = el.getAsJsonObject();
            String username = getStr(u, "id");
            if (username.isBlank()) {
                continue;
            }
            List<String> roles = getStringList(u, "roles");
            String acctType = username.toLowerCase(Locale.ROOT).startsWith("svc-fed-")
                    ? "federation" : "interactive";
            out.add(new AccountRoleEntry(username, getStr(u, "name"), roles, acctType));
        }
    }

    private static CargoUffShareEntry readOfflineCargoUff(Path uffConfigPath) {
        if (uffConfigPath == null || Files.isSymbolicLink(uffConfigPath)
                || !Files.isRegularFile(uffConfigPath, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            if (Files.size(uffConfigPath) > 256 * 1024L) {
                return null;
            }
            JsonElement parsed = JsonParser.parseString(Files.readString(uffConfigPath, StandardCharsets.UTF_8));
            if (parsed == null || !parsed.isJsonObject()) {
                return null;
            }
            JsonObject obj = parsed.getAsJsonObject();
            boolean enabled = getBool(obj, "enabled", false);
            String sourceType = firstNonBlank(getStr(obj, "sourceType"), "smb");
            String shareUrl = getStr(obj, "shareUrl");
            String localPath = getStr(obj, "localPath");
            if (!enabled && shareUrl.isBlank() && localPath.isBlank()) {
                return null;
            }
            SupportBundleRedactor.SanitizedUri sanitized = SupportBundleRedactor.stripUriUserinfo(shareUrl);
            String shareDisplay = "local".equalsIgnoreCase(sourceType) ? localPath : sanitized.url();
            return new CargoUffShareEntry(
                    enabled,
                    sourceType,
                    "local".equalsIgnoreCase(sourceType) ? "Local Filesystem" : "SMBv2/SMBv3",
                    "local".equalsIgnoreCase(sourceType) ? "localhost" : extractSmbHost(shareDisplay),
                    shareDisplay,
                    getStr(obj, "subPath"),
                    !getStr(obj, "encryptedPassword").isBlank() || sanitized.authConfigured(),
                    getIntOrDefault(obj, "correlationWindowMinutes", 60),
                    getBool(obj, "allowFuzzyOcrMatch", true),
                    enabled ? "CONFIGURED" : "DISABLED",
                    null
            );
        } catch (Exception ignored) {
            return null;
        }
    }

    private static GenericModuleEntry buildOfflineGenericModule(JsonObject obj, String category) {
        return new GenericModuleEntry(
                getStr(obj, "id"),
                getStr(obj, "name"),
                category,
                getStr(obj, "moduleClass"),
                getStr(obj, "objClass"),
                getBool(obj, "autoStart", false),
                getBool(obj, "autoStart", false),
                "CONFIGURED",
                null,
                extractSanitizedEndpointsFromJson(obj)
        );
    }

    // -------------------------------------------------------------------------
    // Generic Endpoint Discovery & Infrastructure Builders
    // -------------------------------------------------------------------------

    static List<String> extractSanitizedEndpointsFromJson(JsonObject root) {
        Set<String> endpoints = new LinkedHashSet<>();
        collectEndpointsRecursive(root, 0, endpoints);
        return new ArrayList<>(endpoints);
    }

    private static void collectEndpointsRecursive(JsonObject obj, int depth, Set<String> out) {
        if (obj == null || depth > 5 || out.size() >= 12) {
            return;
        }
        String host = firstNonBlank(getStr(obj, "remoteHost"), getStr(obj, "host"), getStr(obj, "hostname"));
        Integer port = getIntOrNull(obj, "remotePort");
        if (port == null) {
            port = getIntOrNull(obj, "port");
        }
        if (port == null) {
            port = getIntOrNull(obj, "httpPort");
        }
        if (!host.isBlank()) {
            out.add(port != null && port > 0 ? host + ":" + port : host);
        }

        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            String key = entry.getKey();
            JsonElement val = entry.getValue();
            if (val == null || val.isJsonNull()) {
                continue;
            }
            if (SupportBundleRedactor.isSensitiveKeyName(key) || SupportBundleRedactor.isSecretFileKeyName(key)) {
                continue;
            }
            if (val.isJsonPrimitive() && val.getAsJsonPrimitive().isString()) {
                String lowerKey = key.toLowerCase(Locale.ROOT);
                if (lowerKey.contains("url") || lowerKey.contains("uri")
                        || lowerKey.contains("connectionstring") || lowerKey.contains("endpoint")
                        || lowerKey.contains("apiroot") || lowerKey.contains("issuer")) {
                    String raw = val.getAsString().trim();
                    if (!raw.isEmpty() && (raw.contains("://") || raw.startsWith("/"))) {
                        out.add(SupportBundleRedactor.stripUriUserinfo(raw).url());
                    }
                }
            } else if (val.isJsonObject()) {
                collectEndpointsRecursive(val.getAsJsonObject(), depth + 1, out);
            } else if (val.isJsonArray()) {
                JsonArray arr = val.getAsJsonArray();
                for (int i = 0; i < Math.min(arr.size(), 16); i++) {
                    if (arr.get(i) != null && arr.get(i).isJsonObject()) {
                        collectEndpointsRecursive(arr.get(i).getAsJsonObject(), depth + 1, out);
                    }
                }
            }
        }
    }

    private static List<OperationalViewGroup> buildOperationalViewGroups(
            Map<String, List<LaneOperationalRow>> viewRows
    ) {
        List<String> keys = new ArrayList<>(viewRows.keySet());
        keys.sort((a, b) -> {
            if (UNASSIGNED_VIEW.equals(a)) {
                return 1;
            }
            if (UNASSIGNED_VIEW.equals(b)) {
                return -1;
            }
            return a.compareToIgnoreCase(b);
        });
        List<OperationalViewGroup> groups = new ArrayList<>(keys.size());
        for (String key : keys) {
            List<LaneOperationalRow> rows = viewRows.get(key);
            rows.sort(Comparator.comparing(LaneOperationalRow::laneName, String.CASE_INSENSITIVE_ORDER));
            int rpmCount = 0;
            int camCount = 0;
            int wrCount = 0;
            int ocrCount = 0;
            int onlineCount = 0;
            int faultCount = 0;
            for (LaneOperationalRow r : rows) {
                if (!"NONE".equals(r.rpmType())) {
                    rpmCount++;
                }
                camCount += r.cameraCount();
                if (r.webRelayEnabled()) {
                    wrCount++;
                }
                if (r.ocrEnabled()) {
                    ocrCount++;
                }
                if ("ONLINE".equals(r.operationalHealth())) {
                    onlineCount++;
                } else if ("FAULT".equals(r.operationalHealth())) {
                    faultCount++;
                }
            }
            groups.add(new OperationalViewGroup(
                    key, rows.size(), rpmCount, camCount, wrCount, ocrCount, onlineCount, faultCount, rows));
        }
        return groups;
    }

    private static HostEnvironment buildHostEnvironment(
            HostHealthStatusInspector.HostHealthStatus health,
            Map<String, Object> ext
    ) {
        String osPretty = firstNonBlank(
                ext.get("hostOsPrettyName") instanceof String s ? s : null,
                health.osFamily(),
                System.getProperty("os.name") + " " + System.getProperty("os.version"));
        String arch = firstNonBlank(
                ext.get("hostArchitecture") instanceof String s ? s : null,
                System.getProperty("os.arch"));
        String runtimeMode = firstNonBlank(
                health.containerRuntime(),
                System.getenv("OSCAR_RUNTIME_MODE"),
                "docker");
        String cpuModel = ext.get("hostCpuModel") instanceof String s ? s : null;
        Integer cpuCores = ext.get("hostCpuCores") instanceof Number n
                ? n.intValue() : Runtime.getRuntime().availableProcessors();
        Long memTotal = ext.get("hostMemoryTotalBytes") instanceof Number n ? n.longValue() : null;
        Long shmBytes = ext.get("hostShmBytes") instanceof Number n ? n.longValue() : inspectShmBytes();

        @SuppressWarnings("unchecked")
        Map<String, String> tags = ext.get("containerImageTags") instanceof Map<?, ?> m
                ? (Map<String, String>) m : Map.of();

        String status = !health.configured() ? "UNCONFIGURED"
                : health.stale() ? "STALE" : "OK";
        return new HostEnvironment(
                osPretty,
                arch,
                runtimeMode,
                cpuModel,
                cpuCores,
                memTotal,
                shmBytes,
                status,
                health.configured() && !health.stale(),
                tags
        );
    }

    private static StorageAndProtection buildStorageAndProtection(
            StorageConfigSummary cfg,
            OSCARServiceConfig oscarCfg,
            Map<String, FilesystemUsage> filesystems,
            HostHealthStatusInspector.HostHealthStatus hostHealth,
            Map<String, Object> ext,
            UpsStatusInspector.UpsStatus ups,
            GatewayTlsCertInspector.GatewayTlsStatus tls,
            String backupPosture
    ) {
        Integer videoDays = cfg.videoRetentionDays;
        Boolean frameRet = cfg.frameRetentionEnabled;
        Integer frameCount = cfg.frameRetentionCount;
        Integer secFrameDays = cfg.secondaryFrameRetentionDays;
        Integer spTrig = cfg.storagePressureTriggerPct;
        Integer spTarg = cfg.storagePressureTargetPct;

        if (oscarCfg != null) {
            if (oscarCfg.videoRetentionConfig != null) {
                videoDays = oscarCfg.videoRetentionConfig.timeToRetention;
                frameRet = oscarCfg.videoRetentionConfig.enableFrameRetention;
                frameCount = oscarCfg.videoRetentionConfig.frameRetentionCount;
                secFrameDays = oscarCfg.videoRetentionConfig.secondaryFrameRetentionDays;
            }
            if (oscarCfg.storagePressureRetentionConfig != null) {
                spTrig = oscarCfg.storagePressureRetentionConfig.triggerUsagePercent;
                spTarg = oscarCfg.storagePressureRetentionConfig.targetUsagePercent;
            }
        }

        return new StorageAndProtection(
                "PostgreSQL 19 + PostGIS",
                firstNonBlank(cfg.storageMode, "PARQUET_PRIMARY"),
                cfg.hotRetentionDays,
                cfg.parquetPrimaryDelayMinutes,
                videoDays,
                frameRet,
                frameCount,
                secFrameDays,
                spTrig,
                spTarg,
                filesystems,
                backupPosture,
                ext.get("usbBackupTargetLabel") instanceof String s ? s : null,
                ext.get("usbBackupMode") instanceof String s ? s : null,
                ups.status(),
                ups.model(),
                ups.batteryChargePct(),
                tls.status(),
                tls.daysRemaining(),
                tls.selfSigned()
        );
    }

    private static List<PortBoundaryEntry> buildPortBoundaryMatrix(
            String deploymentMode,
            boolean hasCargoUff,
            boolean hasWebRelay
    ) {
        List<PortBoundaryEntry> rows = new ArrayList<>();
        rows.add(new PortBoundaryEntry("Nginx HTTPS Gateway", 443, "TCP/TLS 1.3", "Inbound", "LAN / Operator Subnet",
                "OSCAR Viewer, /admin, /health, /users, ConSys & HLS APIs"));
        rows.add(new PortBoundaryEntry("Nginx HTTPS Gateway (Alt)", 8443, "TCP/TLS 1.3", "Inbound", "LAN / Non-root Deployments",
                "Optional non-privileged HTTPS port when 443 is reserved"));
        rows.add(new PortBoundaryEntry("OSCAR OpenSensorHub HTTP", 8282, "TCP/HTTP", "Internal Only", "Container Bridge / Loopback",
                "Backend API & servlets proxied exclusively behind Nginx TLS"));
        rows.add(new PortBoundaryEntry("PostgreSQL 19 + PostGIS", 5432, "TCP", "Internal Only", "Docker Internal Network",
                "Hot-tier observation store & system registry (never host-exposed)"));
        rows.add(new PortBoundaryEntry("MediaMTX RTSP Sidecar", 8554, "TCP/RTSP", "Loopback Only", "127.0.0.1 inside OSCAR container",
                "Shared single-pull camera relay for live HLS & recording"));
        rows.add(new PortBoundaryEntry("Training Sandbox (Opt-in)", 8444, "TCP/TLS", "Inbound (When Enabled)", "Admin/Trainee Subnet",
                "Isolated ephemeral training portal (zero production DB/archive access)"));
        rows.add(new PortBoundaryEntry("RPM Portal Monitors", 1601, "TCP / Modbus 502", "Outbound", "Field Sensor VLAN",
                "Rapiscan (1601), Aspect (502), RS-350/Kromek TCP detector streams"));
        rows.add(new PortBoundaryEntry("IP Cameras (RTSP)", 554, "TCP/RTSP", "Outbound", "Camera VLAN",
                "On-demand & occupancy-triggered H.264/MJPEG camera streams"));
        if (hasWebRelay) {
            rows.add(new PortBoundaryEntry("ControlByWeb WebRelay-Quad", 80, "TCP/HTTP", "Outbound", "Field Sensor VLAN",
                    "Physical RPM pillar lights, sounder & pass-through fail-safe control"));
        }
        if (hasCargoUff) {
            rows.add(new PortBoundaryEntry("Cargo NII UFF NAS Share", 445, "TCP/SMBv2-v3", "Outbound", "Cargo Scanner VLAN",
                    "Read-only WCO UFF 2.0/3.0.0 archive indexing & progressive 16-bit X-ray streaming"));
        }
        if ("MODE_2_LAN_FEDERATION".equals(deploymentMode) || "MODE_3_ZERO_TRUST".equals(deploymentMode)) {
            rows.add(new PortBoundaryEntry("Multi-Site Federation / OIDC", 443, "TCP/TLS 1.3", "Outbound", "Enterprise WAN / Zero-Trust Tunnel",
                    "Read-only national statistics rollup & optional OIDC SSO provider"));
        }
        return rows;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    public static int countLeakedSecretPatterns(String serializedJson) {
        if (serializedJson == null || serializedJson.isEmpty()) {
            return 0;
        }
        int count = 0;
        if (LEAKED_URI_USERINFO.matcher(serializedJson).find()) {
            count++;
        }
        if (LEAKED_PEM_KEY.matcher(serializedJson).find()) {
            count++;
        }
        if (LEAKED_BEARER.matcher(serializedJson).find()) {
            count++;
        }
        if (LEAKED_OSCAR_TOKEN.matcher(serializedJson).find()) {
            count++;
        }
        if (LEAKED_SESSION_COOKIE.matcher(serializedJson).find()) {
            count++;
        }
        if (LEAKED_QUERY_SECRET.matcher(serializedJson).find()) {
            count++;
        }
        if (LEAKED_PASSWORD_FIELD.matcher(serializedJson).find()) {
            count++;
        }
        return count;
    }

    private static IModule<?> findRpmMember(LaneSystem lane) {
        if (lane.getMembers() == null) {
            return null;
        }
        for (var member : lane.getMembers().values()) {
            if (member == null || member instanceof FFMPEGSensorBase<?>) {
                continue;
            }
            String cls = member.getClass().getName();
            if (cls.contains("rapiscan") || cls.contains("aspect") || cls.contains("rs350") || cls.contains("kromek")) {
                return member;
            }
        }
        return null;
    }

    private record DeploymentModeInfo(String code, String detail) {}

    private static DeploymentModeInfo inferDeploymentMode(
            ModuleRegistry registry,
            OSCARServiceConfig oscarCfg,
            List<AccountRoleEntry> accounts
    ) {
        boolean hasOidc = false;
        if (registry != null && registry.getLoadedModules() != null) {
            for (IModule<?> mod : registry.getLoadedModules()) {
                ModuleConfig cfg = mod.getConfiguration();
                if (cfg != null && cfg.getClass().getName().endsWith(".BasicSessionConfig")) {
                    JsonObject json = AdminConfigJsonCodec.toJsonObject(cfg);
                    if (getBool(json, "oidcEnabled", false)) {
                        hasOidc = true;
                    }
                }
            }
        }
        boolean hasFed = accounts.stream().anyMatch(a -> "federation".equals(a.accountType()));
        String envMode = System.getenv("OSCAR_DEPLOYMENT_MODE");
        return resolveDeploymentModeOverride(envMode, hasOidc, hasFed);
    }

    private static DeploymentModeInfo resolveDeploymentModeOverride(String override, boolean hasOidc, boolean hasFed) {
        if (override != null && !override.isBlank()) {
            String norm = override.trim().toUpperCase(Locale.ROOT);
            if (norm.contains("3") || norm.contains("ZERO_TRUST") || norm.contains("HUB")) {
                return new DeploymentModeInfo("MODE_3_ZERO_TRUST", "Mode 3: Zero-Trust Federation Hub with Offline Fail-Safe");
            }
            if (norm.contains("2") || norm.contains("LAN") || norm.contains("FEDERATION")) {
                return new DeploymentModeInfo("MODE_2_LAN_FEDERATION", "Mode 2: LAN Multi-Site Federation & OIDC");
            }
        }
        if (hasOidc || hasFed) {
            return new DeploymentModeInfo("MODE_2_LAN_FEDERATION", "Mode 2: LAN Multi-Site Federation / OIDC Active");
        }
        return new DeploymentModeInfo("MODE_1_AIR_GAPPED", "Mode 1: Air-Gapped / Standalone Site");
    }

    private static final class StorageConfigSummary {
        String storageMode = "PARQUET_PRIMARY";
        Integer hotRetentionDays;
        Integer parquetPrimaryDelayMinutes;
        Integer videoRetentionDays;
        Boolean frameRetentionEnabled;
        Integer frameRetentionCount;
        Integer secondaryFrameRetentionDays;
        Integer storagePressureTriggerPct;
        Integer storagePressureTargetPct;
    }

    private static StorageConfigSummary extractLiveStorageConfig(ModuleRegistry registry, OSCARServiceConfig oscarCfg) {
        StorageConfigSummary s = new StorageConfigSummary();
        if (registry != null && registry.getLoadedModules() != null) {
            for (IModule<?> mod : registry.getLoadedModules()) {
                ModuleConfig cfg = mod.getConfiguration();
                if (cfg == null) {
                    continue;
                }
                String cls = cfg.getClass().getName();
                if (cls.endsWith(".SystemDriverDatabaseConfig") || cls.endsWith(".OscarTieredObsSystemDatabaseConfig")) {
                    JsonObject json = AdminConfigJsonCodec.toJsonObject(cfg);
                    extractOfflineArchiveSettings(json, s);
                }
            }
        }
        return s;
    }

    private static void extractOfflineVideoRetention(JsonObject oscarObj, StorageConfigSummary s) {
        if (oscarObj.has("videoRetentionConfig") && oscarObj.get("videoRetentionConfig").isJsonObject()) {
            JsonObject vr = oscarObj.getAsJsonObject("videoRetentionConfig");
            s.videoRetentionDays = getIntOrNull(vr, "timeToRetention");
            s.frameRetentionEnabled = getBool(vr, "enableFrameRetention", true);
            s.frameRetentionCount = getIntOrNull(vr, "frameRetentionCount");
            s.secondaryFrameRetentionDays = getIntOrNull(vr, "secondaryFrameRetentionDays");
        }
        if (oscarObj.has("storagePressureRetentionConfig") && oscarObj.get("storagePressureRetentionConfig").isJsonObject()) {
            JsonObject sp = oscarObj.getAsJsonObject("storagePressureRetentionConfig");
            s.storagePressureTriggerPct = getIntOrNull(sp, "triggerUsagePercent");
            s.storagePressureTargetPct = getIntOrNull(sp, "targetUsagePercent");
        }
    }

    private static void extractOfflineArchiveSettings(JsonObject obj, StorageConfigSummary s) {
        JsonObject archive = null;
        if (obj.has("archive") && obj.get("archive").isJsonObject()) {
            archive = obj.getAsJsonObject("archive");
        } else if (obj.has("dbConfig") && obj.get("dbConfig").isJsonObject()) {
            JsonObject dbCfg = obj.getAsJsonObject("dbConfig");
            if (dbCfg.has("archive") && dbCfg.get("archive").isJsonObject()) {
                archive = dbCfg.getAsJsonObject("archive");
            }
        }
        if (archive != null) {
            String mode = getStr(archive, "storageMode");
            if (!mode.isBlank()) {
                s.storageMode = mode;
            }
            s.hotRetentionDays = getIntOrNull(archive, "hotRetentionDays");
            s.parquetPrimaryDelayMinutes = getIntOrNull(archive, "parquetPrimaryArchiveDelayMinutes");
        }
    }

    private static FilesystemUsage inspectFilesystem(Path path) {
        if (path == null) {
            return new FilesystemUsage("", false, null, null, null);
        }
        boolean exists = Files.exists(path);
        if (!exists) {
            return new FilesystemUsage(path.toString(), false, null, null, null);
        }
        try {
            FileStore fs = Files.getFileStore(path);
            long total = fs.getTotalSpace();
            long usable = fs.getUsableSpace();
            Double usedPct = total > 0L
                    ? Math.round((((double) (total - usable) / (double) total) * 100.0) * 10.0) / 10.0
                    : null;
            return new FilesystemUsage(path.toString(), true, total, usable, usedPct);
        } catch (IOException ignored) {
            return new FilesystemUsage(path.toString(), true, null, null, null);
        }
    }

    private static Long inspectShmBytes() {
        Path shm = Path.of("/dev/shm");
        if (!Files.exists(shm)) {
            return null;
        }
        try {
            return Files.getFileStore(shm).getTotalSpace();
        } catch (IOException ignored) {
            return null;
        }
    }

    private static String computeStoragePosture(Map<String, FilesystemUsage> fsMap) {
        double maxPct = -1.0;
        for (FilesystemUsage u : fsMap.values()) {
            if (u != null && u.usedPercent() != null && u.usedPercent() > maxPct) {
                maxPct = u.usedPercent();
            }
        }
        if (maxPct < 0.0) {
            return "UNKNOWN";
        }
        if (maxPct >= 90.0) {
            return "CRITICAL";
        }
        if (maxPct >= 80.0) {
            return "WARNING";
        }
        return "OK";
    }

    private static String computeBackupPosture(HostHealthStatusInspector.HostHealthStatus health) {
        if (!health.configured() || health.backupEnabled() == null) {
            return "UNCONFIGURED";
        }
        if (!Boolean.TRUE.equals(health.backupEnabled())) {
            return "DISABLED";
        }
        if (Boolean.FALSE.equals(health.backupVerifyPassed())) {
            return "WARNING";
        }
        if (health.hoursSinceVerifiedBackup() != null && health.hoursSinceVerifiedBackup() > 48.0) {
            return "STALE";
        }
        return "OK";
    }

    private static String computeOverallPosture(
            int modulesWithErrors,
            String storagePosture,
            String upsStatus,
            String tlsStatus
    ) {
        if ("CRITICAL".equals(storagePosture) || "EXPIRED".equals(tlsStatus)
                || "LOW_BATTERY".equals(upsStatus) || "SHUTTING_DOWN".equals(upsStatus)) {
            return "CRITICAL";
        }
        if (modulesWithErrors > 0 || "WARNING".equals(storagePosture)
                || "WARNING".equals(tlsStatus) || "CRITICAL".equals(tlsStatus)
                || "ON_BATTERY".equals(upsStatus)) {
            return "WARNING";
        }
        return "OK";
    }

    private static String resolveOscarVersion(String deploymentName) {
        String envVer = firstNonBlank(
                System.getProperty("oscar.version"),
                System.getenv("OSCAR_VERSION"));
        if (envVer != null) {
            return envVer;
        }
        Package pkg = OSCARServiceModule.class.getPackage();
        String implVer = pkg != null ? pkg.getImplementationVersion() : null;
        if (implVer != null && implVer.matches("^\\d+\\.\\d+\\.\\d+.*")) {
            return implVer;
        }
        return "4.5.0";
    }

    private static String classifyCategoryByModule(IModule<?> mod) {
        if (mod instanceof OSCARServiceModule) {
            return "oscar";
        }
        if (mod instanceof IUserRegistry || mod.getClass().getName().contains(".security.")) {
            return "security";
        }
        if (mod instanceof IDatabase || mod.getClass().getName().contains(".database.")) {
            return "storage";
        }
        if (mod instanceof ISensorModule) {
            return "sensors";
        }
        if (mod instanceof IProcessModule) {
            return "processes";
        }
        if (mod instanceof IServiceModule) {
            return "services";
        }
        return "other";
    }

    private static String classifyCategoryByClassName(String modClass, String objClass) {
        String c = (safe(modClass) + " " + safe(objClass)).toLowerCase(Locale.ROOT);
        if (c.contains("security") || c.contains("session")) {
            return "security";
        }
        if (c.contains("database") || c.contains("datastore") || c.contains("postgis")) {
            return "storage";
        }
        if (c.contains(".sensor.")) {
            return "sensors";
        }
        if (c.contains(".process.")) {
            return "processes";
        }
        if (c.contains(".service.")) {
            return "services";
        }
        return "other";
    }

    private static String extractUriHost(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        try {
            URI u = URI.create(url.trim());
            return u.getHost() != null ? u.getHost() : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    private static Integer extractUriPort(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            URI u = URI.create(url.trim());
            return u.getPort() > 0 ? u.getPort() : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String extractSmbHost(String sharePath) {
        if (sharePath == null || sharePath.isBlank()) {
            return "";
        }
        String trimmed = sharePath.trim();
        if (trimmed.startsWith("\\\\") || trimmed.startsWith("//")) {
            String rest = trimmed.substring(2);
            int sep = Math.min(
                    rest.indexOf('\\') >= 0 ? rest.indexOf('\\') : rest.length(),
                    rest.indexOf('/') >= 0 ? rest.indexOf('/') : rest.length());
            return rest.substring(0, sep);
        }
        return extractUriHost(trimmed);
    }

    private static String normalizeRpmModelName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "NONE";
        }
        if (raw.contains("Rapiscan")) return "RAPISCAN";
        if (raw.contains("Aspect")) return "ASPECT";
        if (raw.contains("RS350")) return "RS350";
        if (raw.contains("D5")) return "KROMEK_D5";
        if (raw.contains("PhoneRPMConfig")) return "OSCAR_MIKE_PHONE";
        return raw;
    }

    private static String normalizeCameraModelName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "FFMPEG";
        }
        if (raw.contains("Axis")) return "AXIS";
        if (raw.contains("Sony")) return "SONY";
        if (raw.contains("Custom")) return "CUSTOM";
        return raw;
    }

    private static String shortClassName(String fqn) {
        if (fqn == null || fqn.isBlank()) {
            return "";
        }
        int dot = fqn.lastIndexOf('.');
        return dot >= 0 ? fqn.substring(dot + 1) : fqn;
    }

    private static String getStr(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return "";
        }
        return obj.get(key).getAsString().trim();
    }

    private static boolean getBool(JsonObject obj, String key, boolean fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return fallback;
        }
        try {
            return obj.get(key).getAsBoolean();
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static Integer getIntOrNull(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return null;
        }
        try {
            return obj.get(key).getAsInt();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int getIntOrDefault(JsonObject obj, String key, int fallback) {
        Integer v = getIntOrNull(obj, key);
        return v != null ? v : fallback;
    }

    private static List<String> getStringList(JsonObject obj, String key) {
        List<String> list = new ArrayList<>();
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonArray()) {
            return list;
        }
        for (JsonElement el : obj.getAsJsonArray(key)) {
            if (el != null && el.isJsonPrimitive()) {
                String v = el.getAsString().trim();
                if (!v.isEmpty()) {
                    list.add(v);
                }
            }
        }
        return list;
    }

    private static String firstNonBlank(String... candidates) {
        if (candidates == null) {
            return "";
        }
        for (String c : candidates) {
            if (c != null && !c.isBlank()) {
                return c.trim();
            }
        }
        return "";
    }

    private static String safe(String v) {
        return v != null ? v : "";
    }
}
