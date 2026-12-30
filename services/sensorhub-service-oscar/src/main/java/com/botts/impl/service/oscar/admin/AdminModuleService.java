/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.diagnostics.SupportBundleRedactor;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.config.FFMpegConfig;
import com.botts.impl.system.lane.config.LaneConfig;
import com.botts.impl.system.lane.config.PhoneRPMConfig;
import com.botts.impl.system.lane.config.RPMConfig;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.database.IDatabase;
import org.sensorhub.api.module.IModule;
import org.sensorhub.api.module.IModuleProvider;
import org.sensorhub.api.module.ModuleConfig;
import org.sensorhub.api.module.ModuleConfigBase;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.processing.IProcessModule;
import org.sensorhub.api.security.IUserRegistry;
import org.sensorhub.api.sensor.ISensorModule;
import org.sensorhub.api.service.IServiceModule;
import org.sensorhub.api.system.ISystemDriver;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.sensor.SensorSystemConfig;
import org.sensorhub.impl.sensor.ffmpeg.FFMPEGSensorBase;
import org.sensorhub.impl.sensor.ffmpeg.config.FFMPEGConfig;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Core backend service managing OpenSensorHub module inventory, schema-driven
 * configuration reads/updates with strict secret masking and preservation,
 * module lifecycle transitions, creation/deletion, and localized 11-language
 * module documentation for OSCAR Viewer's unified {@code /admin} console.
 */
public final class AdminModuleService {

    private static final long LIFECYCLE_TIMEOUT_MS = 15_000L;
    private static final long START_SETTLE_TIMEOUT_MS = 2_500L;

    private static final ExecutorService ADMIN_LIFECYCLE_EXEC = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "oscar-admin-lifecycle");
        t.setDaemon(true);
        return t;
    });

    private static final Set<String> NON_STOPPABLE_RUNTIME_MODULES = Set.of(
            "org.sensorhub.impl.service.HttpServer",
            "org.sensorhub.impl.security.BasicSecurityRealm",
            "org.sensorhub.impl.security.session.BasicSessionAuthModule"
    );

    private static final Set<String> RETIRED_LEGACY_MODULE_CLASSES = Set.of(
            "org.sensorhub.ui.AdminUIModule",
            "org.sensorhub.ui.AdminUIConfig",
            "org.sensorhub.impl.service.video.VideoService",
            "org.sensorhub.impl.service.video.VideoServiceConfig"
    );

    private static final Map<String, Set<String>> LOCKED_INFRASTRUCTURE_FIELDS = Map.ofEntries(
            Map.entry("org.sensorhub.impl.service.HttpServerConfig", Set.of(
                    "xmlConfigFile",
                    "staticDocsRootDir",
                    "staticDocsRootUrl",
                    "servletsRootUrl",
                    "authMethod",
                    "keyStorePath",
                    "keyStorePassword",
                    "keyAlias",
                    "trustStorePath",
                    "trustStorePassword",
                    "securityConfig",
                    "httpPort",
                    "httpsPort"
            )),
            Map.entry("com.botts.impl.service.fileserver.FileServerConfig", Set.of(
                    "staticDocsRootDir",
                    "staticDocsRootUrl",
                    "securityConfig",
                    "endPoint"
            )),
            Map.entry("com.botts.impl.service.bucket.BucketServiceConfig", Set.of(
                    "fileStoreRootDir",
                    "security",
                    "securityConfig",
                    "endPoint"
            )),
            Map.entry("com.botts.impl.service.dailyfile.DailyFileJournalServiceConfig", Set.of(
                    "rootDirectory",
                    "journalDirectory",
                    "publicationDirectory"
            )),
            Map.entry("org.sensorhub.impl.database.system.SystemDriverDatabaseConfig", Set.of(
                    "storagePath"
            )),
            Map.entry("org.sensorhub.impl.datastore.postgis.database.OscarTieredObsSystemDatabaseConfig", Set.of(
                    "storagePath",
                    "dbHost",
                    "dbPort",
                    "dbName",
                    "login",
                    "password"
            )),
            Map.entry("org.sensorhub.impl.datastore.postgis.archive.TieredArchiveConfig", Set.of(
                    "rootDirectory",
                    "duckDbTemporaryDirectory"
            )),
            Map.entry("com.botts.impl.service.oscar.retention.StoragePressureRetentionConfig", Set.of(
                    "storagePath"
            )),
            Map.entry("org.sensorhub.impl.service.consys.ConSysApiServiceConfig", Set.of(
                    "security",
                    "securityConfig",
                    "endPoint"
            )),
            Map.entry("org.sensorhub.impl.service.consys.mqtt.ConSysApiMqttServiceConfig", Set.of(
                    "security",
                    "securityConfig",
                    "endPoint"
            )),
            Map.entry("org.sensorhub.impl.service.hivemq.MqttServerConfig", Set.of(
                    "security",
                    "securityConfig"
            ))
    );

    private static final Map<String, Set<String>> IMMUTABLE_AFTER_CREATE_FIELDS = Map.of(
            LaneConfig.class.getName(), Set.of("uniqueID"),
            MobileDetectorConfig.class.getName(), Set.of("uniqueID")
    );

    static boolean isLockedInfrastructureField(String configClassName, String fieldName) {
        if (configClassName == null || fieldName == null) {
            return false;
        }
        Set<String> locked = LOCKED_INFRASTRUCTURE_FIELDS.get(configClassName);
        return locked != null && locked.contains(fieldName);
    }

    static List<String> lockedInfrastructureFieldsFor(String configClassName) {
        if (configClassName == null) {
            return List.of();
        }
        Set<String> locked = LOCKED_INFRASTRUCTURE_FIELDS.get(configClassName);
        if (locked == null || locked.isEmpty()) {
            return List.of();
        }
        List<String> sorted = new ArrayList<>(locked);
        sorted.sort(String::compareTo);
        return sorted;
    }

    static List<String> lockedEditFieldsFor(String configClassName) {
        if (configClassName == null) {
            return List.of();
        }
        Set<String> combined = new TreeSet<>();
        Set<String> infra = LOCKED_INFRASTRUCTURE_FIELDS.get(configClassName);
        if (infra != null) {
            combined.addAll(infra);
        }
        Set<String> immutable = IMMUTABLE_AFTER_CREATE_FIELDS.get(configClassName);
        if (immutable != null) {
            combined.addAll(immutable);
        }
        return combined.isEmpty() ? List.of() : new ArrayList<>(combined);
    }

    static String classifyCautionTier(IModule<?> mod, String modClassName, String cfgClassName) {
        if (mod instanceof OSCARServiceModule) {
            return "service";
        }
        if (LOCKED_INFRASTRUCTURE_FIELDS.containsKey(cfgClassName)
                || AdminConfigSecretGuard.isProtectedCoreSingletonModule(modClassName)
                || AdminConfigSecretGuard.isProtectedSecurityConfigClass(cfgClassName)
                || NON_STOPPABLE_RUNTIME_MODULES.contains(modClassName)) {
            return "infrastructure";
        }
        String cat = classifyCategory(mod);
        if ("storage".equals(cat) || "security".equals(cat) || "services".equals(cat)) {
            return "infrastructure";
        }
        return "none";
    }

    JsonObject snapshotModuleConfigJsonSafe(String moduleId) {
        try {
            ResolvedModule resolved = resolveLoadedOrSubsystemModule(moduleId);
            ModuleConfig cfg = resolved.module().getConfiguration();
            return cfg != null ? AdminConfigJsonCodec.toJsonObject(cfg) : new JsonObject();
        } catch (Exception ignored) {
            return null;
        }
    }

    String resolveModuleNameSafe(String moduleId) {
        try {
            return safeString(resolveLoadedOrSubsystemModule(moduleId).module().getName());
        } catch (Exception ignored) {
            return moduleId != null ? moduleId : "";
        }
    }

    String resolveModuleConfigClassSafe(String moduleId) {
        try {
            ModuleConfig cfg = resolveLoadedOrSubsystemModule(moduleId).module().getConfiguration();
            return cfg != null ? cfg.getClass().getSimpleName() : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    /**
     * Internal child-only processing modules managed automatically by {@code LaneSystem}
     * and {@code MobileDetectorSystem} — never provisioned standalone via Add Module.
     */
    private static final Set<String> INTERNAL_CHILD_ONLY_PROCESS_CLASSES = Set.of(
            "com.botts.impl.process.d5.occupancy.D5OccupancyProcessModule",
            "com.botts.impl.process.rs350.occupancy.Rs350OccupancyProcessModule",
            "com.botts.impl.process.occupancy.OccupancyProcessModule",
            "org.sensorhub.impl.process.video.FFmpegDecoderProcess",
            "org.sensorhub.impl.process.video.transcoder.FFmpegTranscoderProcess",
            // An OSCAR-MIKE phone driver only works inside its Mobile Detector System, which creates it
            "com.botts.impl.sensor.phone.PhonePushSensor"
    );

    public static final class ModuleNotFoundException extends RuntimeException {
        public ModuleNotFoundException(String message) {
            super(message);
        }
    }

    public static final class ForbiddenModuleOperationException extends SecurityException {
        public ForbiddenModuleOperationException(String message) {
            super(message);
        }
    }

    private final ISensorHub hub;
    private final Logger logger;
    private final ConcurrentHashMap<String, AtomicLong> moduleLifecycleGen = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> moduleLifecycleLocks = new ConcurrentHashMap<>();
    private volatile long startSettleTimeoutMs = START_SETTLE_TIMEOUT_MS;

    public AdminModuleService(ISensorHub hub, Logger logger) {
        this.hub = Objects.requireNonNull(hub, "hub");
        this.logger = logger;
    }

    void setStartSettleTimeoutMsForTesting(long timeoutMs) {
        this.startSettleTimeoutMs = Math.max(10L, timeoutMs);
    }

    public ModuleRegistry requireRegistry() {
        ModuleRegistry registry = hub.getModuleRegistry();
        if (registry == null) {
            throw new IllegalStateException("SensorHub ModuleRegistry is unavailable");
        }
        return registry;
    }

    public Map<String, Object> listModules(Locale locale) {
        Locale normLocale = ModuleI18nResolver.normalizeLocale(locale);
        ModuleRegistry registry = requireRegistry();
        Collection<IModule<?>> loaded = registry.getLoadedModules();

        List<Map<String, Object>> items = new ArrayList<>();
        Map<String, Integer> countsByCategory = new LinkedHashMap<>();
        int runningCount = 0;
        int errorCount = 0;

        if (loaded != null) {
            List<IModule<?>> sorted = new ArrayList<>(loaded);
            sorted.sort(Comparator
                    .comparing((IModule<?> m) -> categorySortRank(classifyCategory(m)))
                    .thenComparing(m -> safeString(m.getName()), String.CASE_INSENSITIVE_ORDER));
            for (IModule<?> mod : sorted) {
                if (mod == null) {
                    continue;
                }
                Map<String, Object> summary = summarizeModule(mod, normLocale);
                items.add(summary);
                String cat = (String) summary.get("category");
                countsByCategory.merge(cat, 1, Integer::sum);
                if (mod.getCurrentState() == ModuleEvent.ModuleState.STARTED) {
                    runningCount++;
                }
                if (mod.getCurrentError() != null) {
                    errorCount++;
                }
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("lang", normLocale.getLanguage());
        result.put("dir", ModuleI18nResolver.textDirection(normLocale));
        result.put("totalCount", items.size());
        result.put("runningCount", runningCount);
        result.put("errorCount", errorCount);
        result.put("countsByCategory", countsByCategory);
        result.put("modules", items);
        return result;
    }

    public record ResolvedModule(IModule<?> module, SensorSystem parentSystem) {
    }

    public Map<String, Object> getModuleDetail(String moduleId, Locale locale) {
        Locale normLocale = ModuleI18nResolver.normalizeLocale(locale);
        ResolvedModule resolved = resolveLoadedOrSubsystemModule(moduleId);
        IModule<?> module = resolved.module();
        ModuleConfig cfg = module.getConfiguration();
        Class<?> configClass = cfg != null ? cfg.getClass() : null;
        String configClassName = configClass != null ? configClass.getName() : "";

        JsonObject rawJson = cfg != null ? AdminConfigJsonCodec.toJsonObject(cfg) : new JsonObject();
        JsonObject sanitizedConfig = AdminConfigSecretGuard.sanitizeConfigForRead(rawJson, configClass);
        Map<String, Object> schema = AdminConfigSchemaReflector.buildModuleSchema(
                cfg, configClass, normLocale, requireRegistry());

        Map<String, Object> detail = summarizeModule(module, normLocale);
        if (resolved.parentSystem() != null) {
            detail.put("parentModuleId", resolved.parentSystem().getLocalID());
            detail.put("parentModuleName", safeString(resolved.parentSystem().getName()));
            detail.put("canDelete", false);
        }
        detail.put("readOnly", AdminConfigSecretGuard.isFullyProtectedFromGenericMutation(configClassName));
        detail.put("managedInUsersConsole", AdminConfigSecretGuard.isProtectedSecurityConfigClass(configClassName));
        detail.put("config", sanitizedConfig);
        detail.put("schema", schema);
        return detail;
    }

    public Map<String, Object> updateModuleConfig(
            String moduleId,
            JsonObject incomingConfig,
            boolean applyAndRestart,
            Locale locale
    ) throws SensorHubException {
        return updateModuleConfig(moduleId, incomingConfig, applyAndRestart, locale, null);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public Map<String, Object> updateModuleConfig(
            String moduleId,
            JsonObject incomingConfig,
            boolean applyAndRestart,
            Locale locale,
            Consumer<IModule<?>> onDelayedSettle
    ) throws SensorHubException {
        if (incomingConfig == null) {
            throw new IllegalArgumentException("Field 'config' must be a JSON object");
        }
        ModuleRegistry registry = requireRegistry();
        ResolvedModule resolved = resolveLoadedOrSubsystemModule(moduleId);
        IModule module = resolved.module();
        SensorSystem parentSystem = resolved.parentSystem();
        ModuleConfig existingConfig = (ModuleConfig) module.getConfiguration();
        if (existingConfig == null) {
            throw new IllegalStateException("Module has no editable configuration: " + moduleId);
        }

        String configClassName = existingConfig.getClass().getName();
        if (AdminConfigSecretGuard.isFullyProtectedFromGenericMutation(configClassName)) {
            throw new ForbiddenModuleOperationException(
                    "Security realm users and roles must be managed via /users (/sensorhub/auth/admin/*)");
        }

        JsonObject existingRaw = AdminConfigJsonCodec.toJsonObject(existingConfig);
        JsonObject safeIncoming = incomingConfig.deepCopy();

        // Reject variable-expansion tokens (${...}) in any client-supplied config string.
        rejectVariableExpansionTokens(safeIncoming, "");

        // Preserve immutable identity fields unless explicitly kept consistent.
        safeIncoming.addProperty("id", existingConfig.id);
        safeIncoming.addProperty("moduleClass", existingConfig.moduleClass);
        safeIncoming.addProperty(AdminConfigJsonCodec.OBJ_CLASS_FIELD, configClassName);

        // Unconditionally preserve schema-hidden / consolidated fields (such as LaneConfig.subsystems
        // or OSCARServiceConfig.siteDiagramConfig / emlPluginPath / spreadsheetConfigPath) from live
        // state so generic PUT requests can never overwrite or inject them.
        for (String hiddenKey : AdminConfigSchemaReflector.hiddenPreservedFieldsFor(existingConfig.getClass())) {
            if (existingRaw.has(hiddenKey)) {
                safeIncoming.add(hiddenKey, existingRaw.get(hiddenKey).deepCopy());
            } else {
                safeIncoming.remove(hiddenKey);
            }
        }

        // Server-side lock filesystem and security-critical infrastructure fields while keeping
        // benign fields (name, autoStart, tuning/timeouts) editable.
        enforceLockedInfrastructureFields(existingRaw, safeIncoming, configClassName);

        // Enforce fields that may be set at module creation time (e.g. Lane/Mobile uniqueID)
        // but must remain immutable on subsequent updates so datastreams stay correlated.
        enforceImmutableAfterCreateFields(existingRaw, safeIncoming, configClassName);

        // For BasicSessionConfig, strip any incoming secret mutations so OIDC/session secrets stay exclusively in /users.
        if (AdminConfigSecretGuard.isSessionSecurityConfigClass(configClassName)) {
            stripSecretFieldsFromIncoming(safeIncoming, existingConfig.getClass());
        }

        JsonObject merged = AdminConfigSecretGuard.mergePreservingSecrets(
                existingRaw, safeIncoming, existingConfig.getClass());

        ModuleConfig updatedConfig = AdminConfigJsonCodec.fromModuleConfigJson(merged, existingConfig.getClass());
        updatedConfig.id = existingConfig.id;
        updatedConfig.moduleClass = existingConfig.moduleClass;

        // Validate domain and PARQUET_PRIMARY/DuckDB storage invariants BEFORE stopping
        // the live module or writing config.json so invalid settings return HTTP 400 cleanly.
        validateModuleConfigBeforeApply(updatedConfig, existingRaw, merged, registry);

        boolean wasStarted = module.isStarted();
        boolean isHttpOrAuth = NON_STOPPABLE_RUNTIME_MODULES.contains(module.getClass().getName());

        if (parentSystem != null) {
            if (applyAndRestart && wasStarted) {
                stopQuietly(module);
            }
            module.setConfiguration(updatedConfig);
            syncSubsystemConfigToParent(parentSystem, updatedConfig);
            registry.saveConfiguration(parentSystem.getConfiguration());
            if (applyAndRestart) {
                reinitAndMaybeStartBounded(
                        registry, moduleId, module, parentSystem,
                        wasStarted || updatedConfig.autoStart, onDelayedSettle);
            }
        } else if (applyAndRestart && !isHttpOrAuth) {
            if (wasStarted) {
                stopTopLevelQuietly(registry, moduleId);
            }
            module.setConfiguration(updatedConfig);
            registry.saveConfiguration(updatedConfig);
            reinitAndMaybeStartBounded(
                    registry, moduleId, module, null,
                    wasStarted || updatedConfig.autoStart, onDelayedSettle);
            // Self-brick protection: if OSCARServiceModule failed to restart with updatedConfig,
            // immediately roll back to existingConfig so OscarAdminServlet and all OSCAR servlets stay online.
            if (module instanceof OSCARServiceModule && (wasStarted || updatedConfig.autoStart)
                    && (!module.isStarted() || module.getCurrentError() != null)) {
                String cause = safeErrorMessage(module.getCurrentError());
                module.setConfiguration(existingConfig);
                registry.saveConfiguration(existingConfig);
                reinitAndMaybeStartBounded(registry, moduleId, module, null, true, null);
                throw new IllegalArgumentException(
                        "OSCAR Service configuration rejected and rolled back: "
                                + (cause != null ? cause : "module failed to start"));
            }
        } else {
            module.setConfiguration(updatedConfig);
            registry.saveConfiguration(updatedConfig);
        }

        if (logger != null) {
            logger.info("Updated configuration for module {} ({}) [applyAndRestart={}, subsystem={}]",
                    updatedConfig.name, moduleId, applyAndRestart && !isHttpOrAuth, parentSystem != null);
        }
        return getModuleDetail(moduleId, locale);
    }

    public Map<String, Object> runLifecycleAction(String moduleId, String action, Locale locale)
            throws SensorHubException {
        return runLifecycleAction(moduleId, action, locale, null);
    }

    public Map<String, Object> runLifecycleAction(
            String moduleId,
            String action,
            Locale locale,
            Consumer<IModule<?>> onDelayedSettle
    ) throws SensorHubException {
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("Lifecycle action is required (init, start, stop, restart)");
        }
        ModuleRegistry registry = requireRegistry();
        ResolvedModule resolved = resolveLoadedOrSubsystemModule(moduleId);
        IModule<?> module = resolved.module();
        SensorSystem parentSystem = resolved.parentSystem();
        String normalizedAction = action.trim().toLowerCase(Locale.ROOT);
        String moduleClassName = module.getClass().getName();

        if (("stop".equals(normalizedAction) || "restart".equals(normalizedAction))
                && NON_STOPPABLE_RUNTIME_MODULES.contains(moduleClassName)) {
            throw new ForbiddenModuleOperationException(
                    "Core HTTP and authentication modules cannot be stopped or restarted from the web console");
        }
        if ("stop".equals(normalizedAction) && module instanceof OSCARServiceModule) {
            throw new ForbiddenModuleOperationException(
                    "OSCAR Service Module cannot be stopped from the web console (use Restart instead)");
        }

        if (parentSystem != null) {
            switch (normalizedAction) {
                case "init" -> reinitAndMaybeStartBounded(registry, moduleId, module, parentSystem, false, onDelayedSettle);
                case "start" -> reinitAndMaybeStartBounded(registry, moduleId, module, parentSystem, true, onDelayedSettle);
                case "stop" -> {
                    bumpLifecycleGeneration(moduleId);
                    stopQuietly(module);
                }
                case "restart" -> {
                    bumpLifecycleGeneration(moduleId);
                    if (module.isStarted()) {
                        stopQuietly(module);
                    }
                    reinitAndMaybeStartBounded(registry, moduleId, module, parentSystem, true, onDelayedSettle);
                }
                default -> throw new IllegalArgumentException(
                        "Unsupported lifecycle action: " + action + " (expected init, start, stop, or restart)");
            }
        } else {
            switch (normalizedAction) {
                case "init" -> reinitAndMaybeStartBounded(registry, moduleId, module, null, false, onDelayedSettle);
                case "start" -> reinitAndMaybeStartBounded(registry, moduleId, module, null, true, onDelayedSettle);
                case "stop" -> {
                    bumpLifecycleGeneration(moduleId);
                    stopTopLevelQuietly(registry, moduleId);
                }
                case "restart" -> {
                    bumpLifecycleGeneration(moduleId);
                    if (module.isStarted()) {
                        stopTopLevelQuietly(registry, moduleId);
                    }
                    reinitAndMaybeStartBounded(registry, moduleId, module, null, true, onDelayedSettle);
                }
                default -> throw new IllegalArgumentException(
                        "Unsupported lifecycle action: " + action + " (expected init, start, stop, or restart)");
            }
        }

        if (logger != null) {
            logger.info("Executed module lifecycle action '{}' on {} ({})", normalizedAction, module.getName(), moduleId);
        }
        return summarizeModule(resolveLoadedOrSubsystemModule(moduleId).module(), ModuleI18nResolver.normalizeLocale(locale));
    }

    public Map<String, Object> deleteModule(String moduleId) throws SensorHubException {
        ModuleRegistry registry = requireRegistry();
        IModule<?> module = requireLoadedModule(moduleId);
        String moduleClassName = module.getClass().getName();
        String moduleName = safeString(module.getName());

        if (AdminConfigSecretGuard.isProtectedCoreSingletonModule(moduleClassName)
                || NON_STOPPABLE_RUNTIME_MODULES.contains(moduleClassName)) {
            throw new ForbiddenModuleOperationException(
                    "Core OSCAR infrastructure module cannot be deleted: " + moduleName);
        }

        // Invalidate any in-flight async init/start for this module before destroying it
        // so an offline-device connect thread cannot re-register or spawn recovery timers after deletion.
        bumpLifecycleGeneration(moduleId);
        registry.destroyModule(moduleId);
        registry.saveModulesConfiguration();
        unregisterSystemDriverQuietly(module);

        // Also schedule a serialized post-destroy cleanup behind any currently blocked init() call
        // so that if an offline socket unwinds seconds later, all child threads are cleaned up immediately.
        Object lock = moduleLifecycleLocks.get(moduleId);
        if (lock != null) {
            CompletableFuture.runAsync(() -> {
                synchronized (lock) {
                    cleanupOrphanedModule(module);
                }
                moduleLifecycleLocks.remove(moduleId, lock);
                moduleLifecycleGen.remove(moduleId);
            }, ADMIN_LIFECYCLE_EXEC);
        } else {
            moduleLifecycleGen.remove(moduleId);
        }
        if (logger != null) {
            logger.info("Deleted module {} ({})", moduleName, moduleId);
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put("deletedId", moduleId);
        res.put("deletedName", moduleName);
        return res;
    }

    public Map<String, Object> listModuleTypes(Locale locale) {
        Locale normLocale = ModuleI18nResolver.normalizeLocale(locale);
        ModuleRegistry registry = requireRegistry();
        Collection<IModuleProvider> providers = registry.getInstalledModuleTypes();
        List<Map<String, Object>> types = new ArrayList<>();

        if (providers != null) {
            for (IModuleProvider provider : providers) {
                if (provider == null) {
                    continue;
                }
                Class<?> modClass = provider.getModuleClass();
                Class<?> cfgClass = provider.getModuleConfigClass();
                String modClassName = modClass != null ? modClass.getName() : "";
                String cfgClassName = cfgClass != null ? cfgClass.getName() : "";
                if (isBlockedFromGenericCreate(modClass, modClassName, cfgClassName)) {
                    continue;
                }

                Map<String, Object> item = new LinkedHashMap<>();
                item.put("moduleClass", modClassName);
                item.put("configClass", cfgClassName);
                item.put("name", ModuleI18nResolver.trConfig(normLocale, cfgClass, "module.name",
                        safeString(provider.getModuleName())));
                item.put("description", ModuleI18nResolver.trConfig(normLocale, cfgClass, "module.description",
                        safeString(provider.getModuleDescription())));
                item.put("version", safeString(provider.getModuleVersion()));
                item.put("provider", safeString(provider.getProviderName()));
                item.put("category", classifyCategoryByClass(modClass));
                item.put("hasReadme", ModuleI18nResolver.hasReadme(cfgClass));
                types.add(item);
            }
        }

        types.sort(Comparator
                .comparing((Map<String, Object> t) -> categorySortRank((String) t.get("category")))
                .thenComparing(t -> (String) t.get("name"), String.CASE_INSENSITIVE_ORDER));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("lang", normLocale.getLanguage());
        result.put("dir", ModuleI18nResolver.textDirection(normLocale));
        result.put("count", types.size());
        result.put("types", types);
        return result;
    }

    public Map<String, Object> createModule(
            String moduleClass,
            String name,
            JsonObject initialConfig,
            Boolean autoStart,
            Locale locale
    ) throws SensorHubException {
        return createModule(moduleClass, name, initialConfig, autoStart, locale, null);
    }

    public Map<String, Object> createModule(
            String moduleClass,
            String name,
            JsonObject initialConfig,
            Boolean autoStart,
            Locale locale,
            Consumer<IModule<?>> onDelayedSettle
    ) throws SensorHubException {
        if (moduleClass == null || moduleClass.isBlank()) {
            throw new IllegalArgumentException("Field 'moduleClass' is required");
        }
        String trimmedClass = moduleClass.trim();
        if (RETIRED_LEGACY_MODULE_CLASSES.contains(trimmedClass)) {
            throw new ForbiddenModuleOperationException("Legacy module class is no longer supported: " + trimmedClass);
        }
        if (isBlockedFromGenericCreate(null, trimmedClass, trimmedClass)) {
            throw new ForbiddenModuleOperationException(
                    "Module type cannot be created via generic Add Module (managed by OSCAR architecture): "
                            + trimmedClass);
        }

        ModuleRegistry registry = requireRegistry();
        IModuleProvider matchedProvider = null;
        Collection<IModuleProvider> providers = registry.getInstalledModuleTypes();
        if (providers != null) {
            for (IModuleProvider p : providers) {
                if (p != null && p.getModuleClass() != null && trimmedClass.equals(p.getModuleClass().getName())) {
                    matchedProvider = p;
                    break;
                }
            }
        }
        if (matchedProvider == null) {
            throw new IllegalArgumentException("Unknown or uninstalled module class: " + trimmedClass);
        }
        Class<?> configClass = matchedProvider.getModuleConfigClass();
        Class<?> providerModClass = matchedProvider.getModuleClass();
        String cfgClsName = configClass != null ? configClass.getName() : "";
        if (isBlockedFromGenericCreate(providerModClass, trimmedClass, cfgClsName)) {
            throw new ForbiddenModuleOperationException(
                    "Module type cannot be created via generic Add Module (managed by OSCAR architecture): "
                            + trimmedClass);
        }

        ModuleConfigBase baseCfg = registry.createModuleConfig(matchedProvider);
        if (!(baseCfg instanceof ModuleConfig template)) {
            throw new IllegalArgumentException("Module provider does not produce a top-level ModuleConfig");
        }

        if (template.id == null || template.id.isBlank()) {
            template.id = UUID.randomUUID().toString();
        }
        if (name != null && !name.isBlank()) {
            template.name = name.trim();
        } else if (template.name == null || template.name.isBlank()) {
            template.name = matchedProvider.getModuleName();
        }
        if (autoStart != null) {
            template.autoStart = autoStart;
        }

        if (name != null && containsVariableExpansion(name)) {
            throw new IllegalArgumentException("Variable expansion syntax (${...}) is not allowed in module name");
        }
        ModuleConfig finalConfig = template;
        JsonObject templateJson = null;
        JsonObject merged = null;
        if (initialConfig != null && !initialConfig.entrySet().isEmpty()) {
            rejectVariableExpansionTokens(initialConfig, "");
            templateJson = AdminConfigJsonCodec.toJsonObject(template);
            merged = templateJson.deepCopy();
            Set<String> hiddenFields = AdminConfigSchemaReflector.hiddenPreservedFieldsFor(template.getClass());
            String templateClassName = template.getClass().getName();
            for (Map.Entry<String, JsonElement> entry : initialConfig.entrySet()) {
                String key = entry.getKey();
                if ("id".equals(key) || "moduleClass".equals(key) || AdminConfigJsonCodec.OBJ_CLASS_FIELD.equals(key)
                        || AdminConfigSecretGuard.SECRETS_META_KEY.equals(key)
                        || AdminConfigSecretGuard.CLEAR_SECRETS_KEY.equals(key)
                        || hiddenFields.contains(key)
                        || isLockedInfrastructureField(templateClassName, key)) {
                    continue;
                }
                merged.add(key, entry.getValue().deepCopy());
            }
            if (name != null && !name.isBlank()) {
                merged.addProperty("name", name.trim());
            }
            if (autoStart != null) {
                merged.addProperty("autoStart", autoStart);
            }
            enforceLockedInfrastructureFields(templateJson, merged, templateClassName);
            finalConfig = AdminConfigJsonCodec.fromModuleConfigJson(merged, template.getClass());
            finalConfig.id = template.id;
            finalConfig.moduleClass = template.moduleClass;
        }
        validateModuleConfigBeforeApply(finalConfig, templateJson, merged, registry);

        boolean requestedAutoStart = finalConfig.autoStart;
        // Load without letting ModuleRegistry spawn an untracked async init/start thread;
        // persist the user's requested autoStart flag, then drive init/start through our
        // generation-tracked bounded lifecycle pipeline so rapid edits or deletes never race.
        finalConfig.autoStart = false;
        IModule<?> loaded = registry.loadModuleAsync(finalConfig, null);
        finalConfig.autoStart = requestedAutoStart;
        registry.saveConfiguration(finalConfig);
        if (requestedAutoStart) {
            reinitAndMaybeStartBounded(registry, loaded.getLocalID(), loaded, null, true, onDelayedSettle);
        }
        if (logger != null) {
            logger.info("Created module {} ({}) of type {} [state={}]",
                    finalConfig.name, finalConfig.id, trimmedClass, loaded.getCurrentState());
        }
        return getModuleDetail(loaded.getLocalID(), locale);
    }

    public Map<String, Object> getModuleReadme(String moduleId, Locale locale) {
        Locale normLocale = ModuleI18nResolver.normalizeLocale(locale);
        IModule<?> module = resolveLoadedOrSubsystemModule(moduleId).module();
        ModuleConfig cfg = module.getConfiguration();
        Class<?> cfgClass = cfg != null ? cfg.getClass() : module.getClass();

        ModuleI18nResolver.ModuleReadme readme = ModuleI18nResolver.loadReadme(cfgClass, normLocale);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("moduleId", module.getLocalID());
        out.put("moduleName", safeString(module.getName()));
        out.put("configClass", cfgClass.getName());
        if (readme == null) {
            out.put("available", false);
            out.put("markdown", "");
            out.put("lang", normLocale.getLanguage());
            out.put("dir", ModuleI18nResolver.textDirection(normLocale));
        } else {
            out.put("available", true);
            out.put("markdown", readme.markdown());
            out.put("lang", readme.resolvedLang());
            out.put("dir", readme.direction());
        }
        return out;
    }

    public ResolvedModule resolveLoadedOrSubsystemModule(String moduleId) {
        if (moduleId == null || moduleId.isBlank()) {
            throw new IllegalArgumentException("Module ID is required");
        }
        String trimmed = moduleId.trim();
        ModuleRegistry registry = requireRegistry();
        IModule<?> topLevel = registry.getLoadedModuleById(trimmed);
        if (topLevel != null) {
            return new ResolvedModule(topLevel, null);
        }
        Collection<IModule<?>> loaded = registry.getLoadedModules();
        if (loaded != null) {
            for (IModule<?> mod : loaded) {
                if (mod instanceof SensorSystem sys && sys.getMembers() != null) {
                    for (var child : sys.getMembers().values()) {
                        if (child != null && trimmed.equals(child.getLocalID())) {
                            return new ResolvedModule(child, sys);
                        }
                    }
                }
            }
        }
        throw new ModuleNotFoundException("Module not found: " + moduleId);
    }

    private static void syncSubsystemConfigToParent(SensorSystem parentSystem, ModuleConfig updatedChildConfig) {
        if (parentSystem == null || updatedChildConfig == null || updatedChildConfig.id == null) {
            return;
        }
        SensorSystemConfig parentCfg = parentSystem.getConfiguration();
        if (parentCfg == null || parentCfg.subsystems == null) {
            return;
        }
        List<SensorSystemConfig.SystemMember> copy = new ArrayList<>(parentCfg.subsystems);
        for (SensorSystemConfig.SystemMember member : copy) {
            if (member != null && member.config != null && updatedChildConfig.id.equals(member.config.id)) {
                member.config = updatedChildConfig;
                break;
            }
        }
        parentCfg.subsystems = copy;
    }

    public IModule<?> requireLoadedModule(String moduleId) {
        if (moduleId == null || moduleId.isBlank()) {
            throw new IllegalArgumentException("Module ID is required");
        }
        IModule<?> module = requireRegistry().getLoadedModuleById(moduleId.trim());
        if (module == null) {
            throw new ModuleNotFoundException("Module not found: " + moduleId);
        }
        return module;
    }

    public Map<String, Object> summarizeModule(IModule<?> mod, Locale locale) {
        ModuleConfig cfg = mod.getConfiguration();
        Class<?> cfgClass = cfg != null ? cfg.getClass() : null;
        String cfgClassName = cfgClass != null ? cfgClass.getName() : "";
        String modClassName = mod.getClass().getName();
        Throwable err = mod.getCurrentError();

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", mod.getLocalID());
        map.put("name", safeString(mod.getName()));
        map.put("moduleClass", modClassName);
        map.put("configClass", cfgClassName);
        map.put("category", classifyCategory(mod));
        map.put("state", mod.getCurrentState() != null ? mod.getCurrentState().name() : "UNKNOWN");
        map.put("started", mod.isStarted());
        map.put("initialized", mod.isInitialized());
        map.put("autoStart", cfg != null && cfg.autoStart);
        String topErr = err != null ? safeErrorMessage(err) : null;
        if (topErr == null && mod instanceof FFMPEGSensorBase<?> ffmpegCam) {
            topErr = activeCameraConnectionError(ffmpegCam);
        }
        map.put("lastError", topErr);
        map.put("statusMessage", safeStatusMessage(mod.getStatusMessage()));
        map.put("hasReadme", ModuleI18nResolver.hasReadme(cfgClass));
        map.put("isProtectedSecurityModule", AdminConfigSecretGuard.isProtectedSecurityConfigClass(cfgClassName));
        map.put("isProtectedCoreModule", AdminConfigSecretGuard.isProtectedCoreSingletonModule(modClassName));
        map.put("cautionTier", classifyCautionTier(mod, modClassName, cfgClassName));
        map.put("lockedFields", lockedEditFieldsFor(cfgClassName));
        map.put("canStop", !NON_STOPPABLE_RUNTIME_MODULES.contains(modClassName)
                && !(mod instanceof OSCARServiceModule));
        map.put("canDelete", !AdminConfigSecretGuard.isProtectedCoreSingletonModule(modClassName)
                && !NON_STOPPABLE_RUNTIME_MODULES.contains(modClassName));
        map.put("localizedTypeName", cfgClass != null
                ? ModuleI18nResolver.trConfig(locale, cfgClass, "module.name", mod.getClass().getSimpleName())
                : mod.getClass().getSimpleName());
        map.put("localizedDescription", cfgClass != null
                ? ModuleI18nResolver.trConfig(locale, cfgClass, "module.description", "")
                : "");

        if (mod instanceof SensorSystem system) {
            List<Map<String, Object>> children = new ArrayList<>();
            if (system.getMembers() != null) {
                for (var entry : system.getMembers().entrySet()) {
                    var child = entry.getValue();
                    if (child == null) {
                        continue;
                    }
                    Map<String, Object> childMap = new LinkedHashMap<>();
                    childMap.put("memberKey", entry.getKey());
                    childMap.put("id", child.getLocalID());
                    childMap.put("name", safeString(child.getName()));
                    childMap.put("moduleClass", child.getClass().getName());
                    childMap.put("state", child.getCurrentState() != null ? child.getCurrentState().name() : "UNKNOWN");
                    childMap.put("started", child.isStarted());
                    childMap.put("connected", child instanceof ISensorModule<?> s ? s.isConnected() : null);
                    String childErr = child.getCurrentError() != null ? safeErrorMessage(child.getCurrentError()) : null;
                    if (childErr == null && child instanceof FFMPEGSensorBase<?> ffmpegCam) {
                        childErr = activeCameraConnectionError(ffmpegCam);
                    }
                    childMap.put("lastError", childErr);
                    childMap.put("statusMessage", safeStatusMessage(child.getStatusMessage()));
                    children.add(childMap);
                }
            }
            map.put("subsystems", children);
            map.put("subsystemsCount", children.size());
        }
        return map;
    }

    static String activeCameraConnectionError(FFMPEGSensorBase<?> cam) {
        if (cam == null || cam.isConnected()) {
            return null;
        }
        ModuleEvent.ModuleState state = cam.getCurrentState();
        if (state == ModuleEvent.ModuleState.STOPPED
                || state == ModuleEvent.ModuleState.STOPPING
                || state == ModuleEvent.ModuleState.LOADED) {
            return null;
        }
        if (state == null && !cam.isStarted()) {
            return null;
        }
        return safeStatusMessage(cam.getLastConnectionError());
    }

    static String classifyCategory(IModule<?> mod) {
        if (mod == null) {
            return "other";
        }
        if (mod instanceof OSCARServiceModule) {
            return "oscar";
        }
        if (mod instanceof MobileDetectorSystem) {
            return "mobile";
        }
        if (mod instanceof LaneSystem) {
            return "lanes";
        }
        return classifyCategoryByClass(mod.getClass());
    }

    static String classifyCategoryByClass(Class<?> modClass) {
        if (modClass == null) {
            return "other";
        }
        String name = modClass.getName();
        if (OSCARServiceModule.class.isAssignableFrom(modClass)) {
            return "oscar";
        }
        if (MobileDetectorSystem.class.isAssignableFrom(modClass)) {
            return "mobile";
        }
        if (LaneSystem.class.isAssignableFrom(modClass)) {
            return "lanes";
        }
        if (IUserRegistry.class.isAssignableFrom(modClass) || name.contains(".security.")) {
            return "security";
        }
        if (IDatabase.class.isAssignableFrom(modClass) || name.contains(".database.") || name.contains(".datastore.")) {
            return "storage";
        }
        if (ISensorModule.class.isAssignableFrom(modClass)) {
            return "sensors";
        }
        if (IProcessModule.class.isAssignableFrom(modClass)) {
            return "processes";
        }
        if (IServiceModule.class.isAssignableFrom(modClass)) {
            return "services";
        }
        return "other";
    }

    private static int categorySortRank(String category) {
        if (category == null) {
            return 99;
        }
        return switch (category) {
            case "oscar" -> 0;
            case "lanes" -> 1;
            case "mobile" -> 2;
            case "sensors" -> 3;
            case "processes" -> 4;
            case "storage" -> 5;
            case "services" -> 6;
            case "security" -> 7;
            default -> 8;
        };
    }

    private static void stripSecretFieldsFromIncoming(JsonObject obj, Class<?> configClass) {
        if (obj == null) {
            return;
        }
        obj.remove(AdminConfigSecretGuard.CLEAR_SECRETS_KEY);
        List<String> keysToRemove = new ArrayList<>();
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            String key = entry.getKey();
            if (AdminConfigSecretGuard.isSecretKeyName(key)) {
                keysToRemove.add(key);
            } else if (entry.getValue() != null && entry.getValue().isJsonObject()) {
                stripSecretFieldsFromIncoming(entry.getValue().getAsJsonObject(), null);
            }
        }
        for (String key : keysToRemove) {
            obj.remove(key);
        }
    }

    private static final int MAX_ERROR_CAUSE_DEPTH = 16;
    private static final int MAX_ERROR_MESSAGE_CHARS = 300;

    static String safeErrorMessage(Throwable err) {
        if (err == null) {
            return null;
        }
        List<Throwable> chain = new ArrayList<>();
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable cursor = err;
        while (cursor != null && chain.size() < MAX_ERROR_CAUSE_DEPTH && visited.add(cursor)) {
            chain.add(cursor);
            cursor = cursor.getCause();
        }

        int rootIdx = -1;
        for (int i = chain.size() - 1; i >= 0; i--) {
            Throwable t = chain.get(i);
            String msg = cleanOneLine(t.getMessage());
            if (t instanceof UnknownHostException) {
                rootIdx = i;
                break;
            }
            if (msg != null && !isGenericWrapperMessage(msg)) {
                rootIdx = i;
                break;
            }
            if (msg == null && isSpecificExceptionType(t)) {
                rootIdx = i;
                break;
            }
        }

        String formatted;
        if (rootIdx >= 0) {
            Throwable root = chain.get(rootIdx);
            String rawRootMsg = cleanOneLine(root.getMessage());
            String rootText;
            if (root instanceof UnknownHostException) {
                rootText = rawRootMsg != null ? "UnknownHostException: " + rawRootMsg : "UnknownHostException";
            } else {
                rootText = rawRootMsg != null ? rawRootMsg : root.getClass().getSimpleName();
            }

            String context = null;
            for (int i = rootIdx - 1; i >= 0; i--) {
                String candidate = cleanOneLine(chain.get(i).getMessage());
                if (candidate != null && !isGenericWrapperMessage(candidate)) {
                    context = candidate;
                    break;
                }
            }

            if (context != null && !context.equalsIgnoreCase(rootText)) {
                if (root instanceof UnknownHostException && rawRootMsg != null && context.contains(rawRootMsg)) {
                    formatted = context + " (UnknownHostException)";
                } else if (!context.toLowerCase(Locale.ROOT).contains(rootText.toLowerCase(Locale.ROOT))) {
                    formatted = context + ": " + rootText;
                } else {
                    formatted = context;
                }
            } else {
                formatted = rootText;
            }
        } else {
            String fallback = null;
            for (int i = chain.size() - 1; i >= 0; i--) {
                String m = cleanOneLine(chain.get(i).getMessage());
                if (m != null) {
                    fallback = m;
                    break;
                }
            }
            formatted = fallback != null ? fallback : err.getClass().getSimpleName();
        }

        String redacted = SupportBundleRedactor.redactText(formatted, null);
        if (redacted.length() > MAX_ERROR_MESSAGE_CHARS) {
            return redacted.substring(0, MAX_ERROR_MESSAGE_CHARS - 3) + "...";
        }
        return redacted;
    }

    static String safeStatusMessage(String status) {
        String cleaned = cleanOneLine(status);
        if (cleaned == null) {
            return null;
        }
        String redacted = SupportBundleRedactor.redactText(cleaned, null);
        if (redacted.length() > MAX_ERROR_MESSAGE_CHARS) {
            return redacted.substring(0, MAX_ERROR_MESSAGE_CHARS - 3) + "...";
        }
        return redacted;
    }

    private static String cleanOneLine(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        StringBuilder sb = new StringBuilder(raw.length());
        boolean prevSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t') {
                if (!prevSpace) {
                    sb.append(' ');
                    prevSpace = true;
                }
            } else if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
                prevSpace = (c == ' ');
            }
        }
        String trimmed = sb.toString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isGenericWrapperMessage(String msg) {
        String lower = msg.trim().toLowerCase(Locale.ROOT);
        return lower.isEmpty()
                || lower.startsWith("error during module initialization")
                || lower.startsWith("error during module startup")
                || lower.startsWith("cannot initialize module")
                || lower.startsWith("cannot start module")
                || lower.startsWith("cannot stop module")
                || lower.startsWith("cannot load module")
                || lower.startsWith("cannot update module configuration")
                || lower.startsWith("internal module error")
                || lower.startsWith("error connecting to remote endpoint")
                || lower.startsWith("comm provider failed to start")
                || lower.startsWith("maximum number of connection attempts reached");
    }

    private static boolean isSpecificExceptionType(Throwable t) {
        if (t == null) {
            return false;
        }
        Class<?> cls = t.getClass();
        return cls != Exception.class
                && cls != RuntimeException.class
                && cls != SensorHubException.class
                && cls != Throwable.class;
    }

    private long bumpLifecycleGeneration(String moduleId) {
        return moduleLifecycleGen.computeIfAbsent(moduleId, k -> new AtomicLong(0L)).incrementAndGet();
    }

    private boolean isCurrentLifecycle(
            ModuleRegistry registry,
            String moduleId,
            IModule<?> module,
            SensorSystem parentSystem,
            long expectedGen
    ) {
        AtomicLong gen = moduleLifecycleGen.get(moduleId);
        if (gen == null || gen.get() != expectedGen) {
            return false;
        }
        return isModuleStillLoaded(registry, moduleId, module, parentSystem);
    }

    private static boolean isModuleStillLoaded(
            ModuleRegistry registry,
            String moduleId,
            IModule<?> module,
            SensorSystem parentSystem
    ) {
        if (registry == null || module == null || moduleId == null) {
            return false;
        }
        if (parentSystem == null) {
            return registry.getLoadedModuleById(moduleId) == module;
        }
        if (registry.getLoadedModuleById(parentSystem.getLocalID()) != parentSystem) {
            return false;
        }
        return parentSystem.getMembers() != null && parentSystem.getMembers().values().contains(module);
    }

    private void reinitAndMaybeStartBounded(
            ModuleRegistry registry,
            String moduleId,
            IModule<?> module,
            SensorSystem parentSystem,
            boolean shouldStart,
            Consumer<IModule<?>> onDelayedSettle
    ) {
        final long gen = bumpLifecycleGeneration(moduleId);
        final Object lock = moduleLifecycleLocks.computeIfAbsent(moduleId, k -> new Object());
        CompletableFuture<Void> task = CompletableFuture.runAsync(() -> {
            synchronized (lock) {
                if (!isCurrentLifecycle(registry, moduleId, module, parentSystem, gen)) {
                    if (!isModuleStillLoaded(registry, moduleId, module, parentSystem)) {
                        cleanupOrphanedModule(module);
                    }
                    return;
                }
                try {
                    module.init();
                    if (!isCurrentLifecycle(registry, moduleId, module, parentSystem, gen)) {
                        if (!isModuleStillLoaded(registry, moduleId, module, parentSystem)) {
                            cleanupOrphanedModule(module);
                        }
                        return;
                    }
                    if (shouldStart) {
                        module.start();
                        if (!isModuleStillLoaded(registry, moduleId, module, parentSystem)) {
                            cleanupOrphanedModule(module);
                        }
                    }
                } catch (Exception e) {
                    if (!isModuleStillLoaded(registry, moduleId, module, parentSystem)) {
                        cleanupOrphanedModule(module);
                        return;
                    }
                    if (logger != null) {
                        logger.warn("Async re-init/start for module {} ({}) reported: {}",
                                module.getName(), module.getLocalID(), e.getMessage());
                    }
                }
            }
        }, ADMIN_LIFECYCLE_EXEC);
        long settleTimeoutMs = (module instanceof OSCARServiceModule)
                ? LIFECYCLE_TIMEOUT_MS
                : startSettleTimeoutMs;
        try {
            task.get(settleTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ignored) {
            // Module continues initializing/connecting asynchronously; config is already safely persisted
            if (onDelayedSettle != null) {
                task.whenCompleteAsync((v, ex) -> {
                    if (!isCurrentLifecycle(registry, moduleId, module, parentSystem, gen)) {
                        return;
                    }
                    try {
                        onDelayedSettle.accept(module);
                    } catch (Exception callbackErr) {
                        if (logger != null) {
                            logger.debug("Delayed settle callback failed for module {}: {}",
                                    moduleId, callbackErr.getMessage());
                        }
                    }
                }, ADMIN_LIFECYCLE_EXEC);
            }
        } catch (Exception ignored) {
            // Reported via module.getCurrentError() and logged above
        }
    }

    private void cleanupOrphanedModule(IModule<?> module) {
        if (module == null) {
            return;
        }
        try {
            module.stop();
        } catch (Exception ignored) {
            // Best-effort orphan teardown
        }
        try {
            module.cleanup();
        } catch (Exception ignored) {
            // Best-effort orphan teardown
        }
        unregisterSystemDriverQuietly(module);
    }

    private void unregisterSystemDriverQuietly(IModule<?> module) {
        if (module instanceof ISystemDriver driver && hub.getSystemDriverRegistry() != null) {
            try {
                hub.getSystemDriverRegistry().unregister(driver);
            } catch (Exception ignored) {
                // Already unregistered
            }
        }
    }

    private static void awaitStateQuietly(IModule<?> module, ModuleEvent.ModuleState target, long timeoutMs) {
        if (module == null || target == null) {
            return;
        }
        try {
            module.waitForState(target, timeoutMs);
        } catch (Exception ignored) {
            // Device/socket may still be initializing in the background; state is reported honestly to UI
        }
    }

    private void stopTopLevelQuietly(ModuleRegistry registry, String moduleId) {
        try {
            registry.stopModule(moduleId, LIFECYCLE_TIMEOUT_MS);
        } catch (Exception e) {
            if (logger != null) {
                logger.warn("Bounded stop for module {} did not settle cleanly before update: {}", moduleId, e.getMessage());
            }
        }
    }

    private void stopQuietly(IModule<?> module) {
        try {
            module.stop();
        } catch (Exception e) {
            if (logger != null) {
                logger.warn("Stop for subsystem {} threw: {}", module.getLocalID(), e.getMessage());
            }
        }
    }

    static boolean isBlockedFromGenericCreate(Class<?> modClass, String modClassName, String cfgClassName) {
        if (RETIRED_LEGACY_MODULE_CLASSES.contains(modClassName)
                || RETIRED_LEGACY_MODULE_CLASSES.contains(cfgClassName)) {
            return true;
        }
        if (AdminConfigSecretGuard.isFullyProtectedFromGenericMutation(cfgClassName)) {
            return true;
        }
        if (AdminConfigSecretGuard.isProtectedCoreSingletonModule(modClassName)) {
            return true;
        }
        if (INTERNAL_CHILD_ONLY_PROCESS_CLASSES.contains(modClassName)) {
            return true;
        }
        // Obsolete pre-Parquet H2 / un-tiered PostGIS and singleton tiered PostGIS databases are
        // provisioned by OSCAR deployment automation, never added ad-hoc from the web console.
        if (modClass != null && IDatabase.class.isAssignableFrom(modClass)) {
            return true;
        }
        return modClassName != null && (modClassName.contains(".datastore.h2.")
                || modClassName.contains(".datastore.postgis."));
    }

    static void validateModuleConfigBeforeApply(ModuleConfig cfg) {
        validateModuleConfigBeforeApply(cfg, null, null, null);
    }

    static void validateModuleConfigBeforeApply(
            ModuleConfig cfg,
            JsonObject existingRaw,
            JsonObject mergedRaw,
            ModuleRegistry registry
    ) {
        if (cfg == null) {
            return;
        }
        if (cfg instanceof OSCARServiceConfig oscarCfg) {
            oscarCfg.getCustomAdjudicationCodeValues();
            if (oscarCfg.nodeId != null && oscarCfg.nodeId.isBlank()) {
                throw new IllegalArgumentException("OSCAR Service nodeId must not be blank");
            }
            if (!oscarCfg.delegateObservationLifecycleToDatabase && hasActiveParquetPrimaryDatabase(registry)) {
                throw new IllegalArgumentException(
                        "delegateObservationLifecycleToDatabase cannot be disabled while PARQUET_PRIMARY tiered storage is active");
            }
        } else if (cfg instanceof LaneConfig laneCfg) {
            if (laneCfg.name == null || laneCfg.name.isBlank()) {
                throw new IllegalArgumentException("Lane name is required");
            }
            if (laneCfg.name.length() > 12) {
                throw new IllegalArgumentException("Lane name must be 12 or fewer characters");
            }
            if (laneCfg instanceof MobileDetectorConfig mobileCfg && mobileCfg.detectorConfig != null) {
                validateRpmEndpoint(mobileCfg.detectorConfig);
            }
            if (laneCfg.laneOptionsConfig != null) {
                if (laneCfg.laneOptionsConfig.rpmConfig != null) {
                    validateRpmEndpoint(laneCfg.laneOptionsConfig.rpmConfig);
                }
                if (laneCfg.laneOptionsConfig.ffmpegConfig != null) {
                    for (FFMpegConfig cam : laneCfg.laneOptionsConfig.ffmpegConfig) {
                        if (cam != null) {
                            validateEndpointHost("Camera remoteHost", cam.remoteHost);
                        }
                    }
                }
            }
        } else if (cfg instanceof FFMPEGConfig ffmpegCfg) {
            if (ffmpegCfg.connection != null) {
                validateEndpointHost("Camera connectionString", ffmpegCfg.connection.connectionString);
            }
        } else {
            validateCommSettingsIfPresent(cfg);
        }
        if (mergedRaw != null) {
            JsonObject mergedArchive = findArchiveObject(mergedRaw);
            if (mergedArchive != null) {
                validateTieredArchiveInvariantsJson(findArchiveObject(existingRaw), mergedArchive);
            }
        }
    }

    private static void validateRpmEndpoint(RPMConfig rpm) {
        if (rpm == null || rpm instanceof PhoneRPMConfig) {
            return;
        }
        validateEndpointHost("RPM remoteHost", rpm.remoteHost);
        if (rpm.remotePort < 1 || rpm.remotePort > 65535) {
            throw new IllegalArgumentException("RPM remotePort must be between 1 and 65535");
        }
    }

    private static void validateEndpointHost(String fieldLabel, String host) {
        if (host == null || host.isEmpty()) {
            return;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c <= 0x20 || c == 0x7F || Character.isWhitespace(c) || Character.isISOControl(c)) {
                throw new IllegalArgumentException(fieldLabel + " must not contain whitespace or control characters");
            }
        }
    }

    private static void validateCommSettingsIfPresent(ModuleConfig cfg) {
        try {
            Field commField = findPublicField(cfg.getClass(), "commSettings");
            if (commField == null) {
                return;
            }
            Object commSettings = commField.get(cfg);
            if (commSettings == null) {
                return;
            }
            Field protoField = findPublicField(commSettings.getClass(), "protocol");
            if (protoField == null) {
                return;
            }
            Object protocol = protoField.get(commSettings);
            if (protocol == null) {
                return;
            }
            Field hostField = findPublicField(protocol.getClass(), "remoteHost");
            if (hostField != null && hostField.get(protocol) instanceof String remoteHost) {
                validateEndpointHost("remoteHost", remoteHost);
            }
            Field portField = findPublicField(protocol.getClass(), "remotePort");
            if (portField != null && portField.get(protocol) instanceof Number portNum) {
                int port = portNum.intValue();
                if (port < 1 || port > 65535) {
                    throw new IllegalArgumentException("remotePort must be between 1 and 65535");
                }
            }
        } catch (IllegalAccessException ignored) {
            // Public fields only; unreachable for non-accessible types
        }
    }

    private static Field findPublicField(Class<?> cls, String name) {
        try {
            return cls.getField(name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static JsonObject findArchiveObject(JsonObject root) {
        if (root == null) {
            return null;
        }
        if (root.has("archive") && root.get("archive").isJsonObject()) {
            return root.getAsJsonObject("archive");
        }
        if (root.has("dbConfig") && root.get("dbConfig").isJsonObject()) {
            JsonObject nested = root.getAsJsonObject("dbConfig");
            if (nested.has("archive") && nested.get("archive").isJsonObject()) {
                return nested.getAsJsonObject("archive");
            }
        }
        return null;
    }

    static void validateTieredArchiveInvariantsJson(JsonObject existingArchive, JsonObject archive) {
        if (archive == null) {
            return;
        }
        if (archive.has("archive") && archive.get("archive").isJsonObject()) {
            archive = archive.getAsJsonObject("archive");
        }
        if (existingArchive != null && existingArchive.has("archive") && existingArchive.get("archive").isJsonObject()) {
            existingArchive = existingArchive.getAsJsonObject("archive");
        }
        if (archive.has("enabled") && archive.get("enabled").isJsonPrimitive() && !archive.get("enabled").getAsBoolean()) {
            throw new IllegalArgumentException("Tiered Parquet archive cannot be disabled from the web console");
        }
        boolean existingParquetPrimary = existingArchive == null
                || !existingArchive.has("storageMode")
                || "PARQUET_PRIMARY".equals(existingArchive.get("storageMode").getAsString());
        if (existingParquetPrimary && archive.has("storageMode") && archive.get("storageMode").isJsonPrimitive()) {
            String mode = archive.get("storageMode").getAsString();
            if (!"PARQUET_PRIMARY".equals(mode)) {
                throw new IllegalArgumentException(
                        "Storage mode cannot be downgraded away from PARQUET_PRIMARY from the web console: " + mode);
            }
        }
        if (archive.has("deleteHotAfterArchive") && archive.get("deleteHotAfterArchive").isJsonPrimitive()
                && !archive.get("deleteHotAfterArchive").getAsBoolean()) {
            throw new IllegalArgumentException("deleteHotAfterArchive cannot be disabled under PARQUET_PRIMARY storage");
        }
        if (archive.has("requireParityReceipt") && archive.get("requireParityReceipt").isJsonPrimitive()
                && !archive.get("requireParityReceipt").getAsBoolean()) {
            throw new IllegalArgumentException("requireParityReceipt cannot be disabled from the web console");
        }
        if (archive.has("duckDbMaximumConcurrentSessions") && archive.get("duckDbMaximumConcurrentSessions").isJsonPrimitive()) {
            int maxSessions = archive.get("duckDbMaximumConcurrentSessions").getAsInt();
            if (maxSessions < 1 || maxSessions > 2) {
                throw new IllegalArgumentException(
                        "duckDbMaximumConcurrentSessions must be between 1 and 2 to enforce OSCAR's memory ceiling");
            }
        }
    }

    private static boolean hasActiveParquetPrimaryDatabase(ModuleRegistry registry) {
        if (registry == null || registry.getLoadedModules() == null) {
            return false;
        }
        for (IModule<?> mod : registry.getLoadedModules()) {
            if (mod == null || mod.getConfiguration() == null) {
                continue;
            }
            String cls = mod.getConfiguration().getClass().getName();
            if (cls.endsWith("OscarTieredObsSystemDatabaseConfig")) {
                return true;
            }
            if (cls.endsWith("SystemDriverDatabaseConfig")) {
                try {
                    JsonObject raw = AdminConfigJsonCodec.toJsonObject(mod.getConfiguration());
                    JsonObject arch = findArchiveObject(raw);
                    if (arch != null && arch.has("storageMode")
                            && "PARQUET_PRIMARY".equals(arch.get("storageMode").getAsString())) {
                        return true;
                    }
                } catch (Exception ignored) {
                    // Best-effort check
                }
            }
        }
        return false;
    }

    static boolean containsVariableExpansion(String value) {
        return value != null && value.contains("${");
    }

    static void rejectVariableExpansionTokens(JsonElement element, String path) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            if (containsVariableExpansion(element.getAsString())) {
                String loc = (path == null || path.isEmpty()) ? "configuration" : "field '" + path + "'";
                throw new IllegalArgumentException(
                        "Variable expansion syntax (${...}) is not permitted in " + loc);
            }
            return;
        }
        if (element.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                String key = entry.getKey();
                if (AdminConfigSecretGuard.SECRETS_META_KEY.equals(key)
                        || AdminConfigSecretGuard.CLEAR_SECRETS_KEY.equals(key)) {
                    continue;
                }
                String childPath = (path == null || path.isEmpty()) ? key : path + "." + key;
                rejectVariableExpansionTokens(entry.getValue(), childPath);
            }
            return;
        }
        if (element.isJsonArray()) {
            JsonArray arr = element.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                rejectVariableExpansionTokens(arr.get(i), path + "[" + i + "]");
            }
        }
    }

    static void enforceLockedInfrastructureFields(
            JsonObject existingObj,
            JsonObject incomingObj,
            String defaultClassName
    ) {
        if (incomingObj == null) {
            return;
        }
        String effectiveClass = extractObjClass(existingObj);
        if (effectiveClass == null || effectiveClass.isBlank()) {
            effectiveClass = defaultClassName;
        }
        if (effectiveClass != null && LOCKED_INFRASTRUCTURE_FIELDS.containsKey(effectiveClass)) {
            String incomingClass = extractObjClass(incomingObj);
            if (incomingClass != null && !incomingClass.isBlank() && !effectiveClass.equals(incomingClass)) {
                throw new IllegalArgumentException(
                        "Infrastructure configuration class cannot be changed via the web console: " + effectiveClass);
            }
            Set<String> lockedKeys = LOCKED_INFRASTRUCTURE_FIELDS.get(effectiveClass);
            for (String lockedKey : lockedKeys) {
                JsonElement prevVal = existingObj != null ? existingObj.get(lockedKey) : null;
                if (incomingObj.has(lockedKey)) {
                    JsonElement inVal = incomingObj.get(lockedKey);
                    if (!jsonValuesEquivalentForLockedField(lockedKey, prevVal, inVal)) {
                        String simpleName = effectiveClass.substring(effectiveClass.lastIndexOf('.') + 1);
                        throw new IllegalArgumentException(
                                "Field '" + lockedKey + "' on " + simpleName
                                        + " is host-managed and cannot be modified via the web console");
                    }
                }
                if (prevVal != null) {
                    incomingObj.add(lockedKey, prevVal.deepCopy());
                } else {
                    incomingObj.remove(lockedKey);
                }
            }
        }

        if (existingObj != null) {
            for (Map.Entry<String, JsonElement> entry : existingObj.entrySet()) {
                String key = entry.getKey();
                if (AdminConfigSecretGuard.SECRETS_META_KEY.equals(key)
                        || AdminConfigSecretGuard.CLEAR_SECRETS_KEY.equals(key)) {
                    continue;
                }
                JsonElement prevChild = entry.getValue();
                if (prevChild == null || !prevChild.isJsonObject()) {
                    continue;
                }
                String nestedDefault = extractObjClass(prevChild.getAsJsonObject());
                if (nestedDefault == null && "storagePressureRetentionConfig".equals(key)) {
                    nestedDefault = "com.botts.impl.service.oscar.retention.StoragePressureRetentionConfig";
                } else if (nestedDefault == null && "archive".equals(key)) {
                    nestedDefault = "org.sensorhub.impl.datastore.postgis.archive.TieredArchiveConfig";
                }
                JsonElement inChild = incomingObj.get(key);
                if (inChild != null && inChild.isJsonObject()) {
                    enforceLockedInfrastructureFields(
                            prevChild.getAsJsonObject(), inChild.getAsJsonObject(), nestedDefault);
                } else if (incomingObj.has(key) && nestedDefault != null
                        && LOCKED_INFRASTRUCTURE_FIELDS.containsKey(nestedDefault)) {
                    throw new IllegalArgumentException(
                            "Host-managed configuration section '" + key + "' cannot be cleared via the web console");
                }
            }
        }
    }

    static void enforceImmutableAfterCreateFields(
            JsonObject existingObj,
            JsonObject incomingObj,
            String defaultClassName
    ) {
        if (incomingObj == null) {
            return;
        }
        String effectiveClass = extractObjClass(existingObj);
        if (effectiveClass == null || effectiveClass.isBlank()) {
            effectiveClass = defaultClassName;
        }
        if (effectiveClass == null) {
            return;
        }
        Set<String> immutableKeys = IMMUTABLE_AFTER_CREATE_FIELDS.get(effectiveClass);
        if (immutableKeys == null || immutableKeys.isEmpty()) {
            return;
        }
        for (String immutableKey : immutableKeys) {
            JsonElement prevVal = existingObj != null ? existingObj.get(immutableKey) : null;
            if (incomingObj.has(immutableKey)) {
                JsonElement inVal = incomingObj.get(immutableKey);
                if (!jsonValuesEquivalentForLockedField(immutableKey, prevVal, inVal)) {
                    String simpleName = effectiveClass.substring(effectiveClass.lastIndexOf('.') + 1);
                    throw new IllegalArgumentException(
                            "Field '" + immutableKey + "' on " + simpleName
                                    + " is immutable after creation and cannot be modified via the web console");
                }
            }
            if (prevVal != null) {
                incomingObj.add(immutableKey, prevVal.deepCopy());
            } else {
                incomingObj.remove(immutableKey);
            }
        }
    }

    private static String extractObjClass(JsonObject obj) {
        if (obj == null || !obj.has(AdminConfigJsonCodec.OBJ_CLASS_FIELD)) {
            return null;
        }
        JsonElement el = obj.get(AdminConfigJsonCodec.OBJ_CLASS_FIELD);
        return (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString())
                ? el.getAsString().trim()
                : null;
    }

    private static boolean jsonValuesEquivalentForLockedField(String fieldName, JsonElement prev, JsonElement incoming) {
        if (isJsonEmptyOrNull(prev) && isJsonEmptyOrNull(incoming)) {
            return true;
        }
        // Secret locked fields (e.g. keyStorePassword, db password) are blanked on GET;
        // submitting blank/redacted back means "unchanged".
        if (AdminConfigSecretGuard.isSecretKeyName(fieldName) && isJsonEmptyOrNull(incoming)) {
            return true;
        }
        if (prev == null || incoming == null) {
            return false;
        }
        if (prev.isJsonPrimitive() && incoming.isJsonPrimitive()) {
            if (prev.getAsJsonPrimitive().isString() && incoming.getAsJsonPrimitive().isString()) {
                return prev.getAsString().equals(incoming.getAsString());
            }
            return prev.equals(incoming);
        }
        return prev.equals(incoming);
    }

    private static boolean isJsonEmptyOrNull(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return true;
        }
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String s = el.getAsString();
            return s.isEmpty() || com.botts.impl.service.oscar.diagnostics.SupportBundleRedactor.REDACTED.equals(s);
        }
        return false;
    }

    private static String safeString(String value) {
        return value != null ? value : "";
    }
}
