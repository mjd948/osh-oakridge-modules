/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.system.lane.config.AspectRPMConfig;
import com.botts.impl.system.lane.config.AxisCameraConfig;
import com.botts.impl.system.lane.config.CustomCameraConfig;
import com.botts.impl.system.lane.config.D5RPMConfig;
import com.botts.impl.system.lane.config.FFMpegConfig;
import com.botts.impl.system.lane.config.LaneConfig;
import com.botts.impl.system.lane.config.RPMConfig;
import com.botts.impl.system.lane.config.RS350RPMConfig;
import com.botts.impl.system.lane.config.RapiscanRPMConfig;
import com.botts.impl.system.lane.config.SonyCameraConfig;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import com.google.gson.JsonObject;
import org.sensorhub.api.comm.CommProviderConfig;
import org.sensorhub.api.config.DisplayInfo;
import org.sensorhub.api.module.IModule;
import org.sensorhub.impl.comm.TCPCommProviderConfig;
import org.sensorhub.impl.comm.UDPCommProviderConfig;
import org.sensorhub.impl.module.ModuleRegistry;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reflection-based schema builder for any OpenSensorHub {@code ModuleConfig}
 * class, translating {@link DisplayInfo} annotations and 11-language
 * {@code ConfigMessages*.properties} bundles into a deterministic JSON schema
 * consumed by OSCAR Viewer's generic schema-driven form renderer.
 */
public final class AdminConfigSchemaReflector {

    private static final int MAX_DEPTH = 8;

    private static final Set<String> MOBILE_DETECTOR_HIDDEN_FIELDS = Set.of(
            "laneOptionsConfig",
            "ocrConfig",
            "extendedOccupancyThresholdMinutes",
            "webRelayConfig",
            "location",
            "orientation",
            "subsystems",
            "sensorML",
            "lastUpdated"
    );

    /**
     * Fixed-lane raw internal fields managed automatically by {@code LaneSystem}
     * (child RPM/camera modules are configured via {@code laneOptionsConfig} or
     * inspected directly via the All Modules child-subsystem tree).
     */
    private static final Set<String> FIXED_LANE_HIDDEN_FIELDS = Set.of(
            "subsystems",
            "sensorML",
            "lastUpdated"
    );

    /**
     * Fields on {@code OSCARServiceConfig} whose upload/download workflows are
     * consolidated into dedicated Admin Console tabs (Lanes &amp; CSV, Site
     * Diagram) and Runtime Extensions ({@code /extensions/}). Their live values
     * are preserved server-side on {@code PUT /service}.
     */
    private static final Set<String> OSCAR_SERVICE_CONSOLIDATED_FIELDS = Set.of(
            "spreadsheetConfigPath",
            "emlPluginPath",
            "siteDiagramConfig",
            "deploymentName"
    );

    private static final Set<String> TIERED_ARCHIVE_INVARIANT_FIELDS = Set.of(
            "enabled",
            "storageMode",
            "deleteHotAfterArchive",
            "requireParityReceipt",
            "duckDbMaximumConcurrentSessions",
            "rootDirectory",
            "duckDbTemporaryDirectory"
    );

    private static final Set<String> ALWAYS_HIDDEN_INTERNAL_FIELDS = Set.of(
            "serialVersionUID"
    );

    private static boolean isReadOnlyInvariantField(Class<?> ownerClass, Class<?> declaring, String fieldName) {
        if ((ownerClass == null && declaring == null) || fieldName == null) {
            return false;
        }
        if (ownerClass != null && isReadOnlyInvariantForClass(ownerClass, fieldName)) {
            return true;
        }
        return declaring != null && declaring != ownerClass && isReadOnlyInvariantForClass(declaring, fieldName);
    }

    private static boolean isReadOnlyInvariantForClass(Class<?> targetClass, String fieldName) {
        String className = targetClass.getName();
        if (OSCARServiceConfig.class.isAssignableFrom(targetClass)
                && "delegateObservationLifecycleToDatabase".equals(fieldName)) {
            return true;
        }
        if ("com.botts.impl.service.oscar.retention.StoragePressureRetentionConfig".equals(className)
                && "storagePath".equals(fieldName)) {
            return true;
        }
        if (AdminModuleService.isLockedInfrastructureField(className, fieldName)) {
            return true;
        }
        return "org.sensorhub.impl.datastore.postgis.archive.TieredArchiveConfig".equals(className)
                && TIERED_ARCHIVE_INVARIANT_FIELDS.contains(fieldName);
    }

    private AdminConfigSchemaReflector() {
    }

    public static Set<String> hiddenPreservedFieldsFor(Class<?> configClass) {
        if (configClass == null) {
            return Set.of();
        }
        if (MobileDetectorConfig.class.isAssignableFrom(configClass)) {
            return MOBILE_DETECTOR_HIDDEN_FIELDS;
        }
        if (LaneConfig.class.isAssignableFrom(configClass)) {
            return FIXED_LANE_HIDDEN_FIELDS;
        }
        if (OSCARServiceConfig.class.isAssignableFrom(configClass)) {
            return OSCAR_SERVICE_CONSOLIDATED_FIELDS;
        }
        return Set.of();
    }

    public static Map<String, Object> buildModuleSchema(
            Class<?> configClass,
            Locale locale,
            ModuleRegistry registry
    ) {
        return buildModuleSchema(null, configClass, locale, registry);
    }

    public static Map<String, Object> buildModuleSchema(
            Object configInstance,
            Class<?> configClass,
            Locale locale,
            ModuleRegistry registry
    ) {
        Class<?> effectiveClass = (configInstance != null && (configClass == null || configClass.isAssignableFrom(configInstance.getClass())))
                ? configInstance.getClass()
                : configClass;
        Locale normalized = ModuleI18nResolver.normalizeLocale(locale);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("className", effectiveClass != null ? effectiveClass.getName() : "");
        schema.put("title", effectiveClass != null
                ? ModuleI18nResolver.trConfig(normalized, effectiveClass, "module.name", humanizeName(effectiveClass.getSimpleName()))
                : "");
        schema.put("description", effectiveClass != null
                ? ModuleI18nResolver.trConfig(normalized, effectiveClass, "module.description", "")
                : "");
        schema.put("lang", normalized.getLanguage());
        schema.put("dir", ModuleI18nResolver.textDirection(normalized));
        schema.put("readOnly", effectiveClass != null
                && AdminConfigSecretGuard.isFullyProtectedFromGenericMutation(effectiveClass.getName()));
        schema.put("managedInUsersConsole", effectiveClass != null
                && AdminConfigSecretGuard.isProtectedSecurityConfigClass(effectiveClass.getName()));
        schema.put("fields", effectiveClass != null
                ? introspectFields(effectiveClass, configInstance, normalized, registry, 0, new LinkedHashSet<>(),
                MobileDetectorConfig.class.isAssignableFrom(effectiveClass),
                hiddenPreservedFieldsFor(effectiveClass))
                : List.of());
        return schema;
    }

    private static List<Map<String, Object>> introspectFields(
            Class<?> clazz,
            Object instance,
            Locale locale,
            ModuleRegistry registry,
            int depth,
            Set<Class<?>> activePath,
            boolean isMobileDetectorRoot,
            Set<String> rootHiddenFields
    ) {
        if (clazz == null || depth > MAX_DEPTH || !activePath.add(clazz)) {
            return List.of();
        }
        try {
            List<Field> fields = collectPublicFieldsHierarchy(clazz);
            List<Map<String, Object>> out = new ArrayList<>();
            for (Field field : fields) {
                String name = field.getName();
                if (ALWAYS_HIDDEN_INTERNAL_FIELDS.contains(name)) {
                    continue;
                }
                if (depth == 0 && rootHiddenFields.contains(name)) {
                    continue;
                }
                Map<String, Object> fd = describeField(clazz, field, instance, locale, registry, depth, activePath, isMobileDetectorRoot);
                out.add(fd);
            }
            return out;
        } finally {
            activePath.remove(clazz);
        }
    }

    private static List<Field> collectPublicFieldsHierarchy(Class<?> clazz) {
        List<Class<?>> hierarchy = new ArrayList<>();
        Class<?> cursor = clazz;
        while (cursor != null && cursor != Object.class) {
            hierarchy.add(0, cursor);
            cursor = cursor.getSuperclass();
        }
        Map<String, Field> ordered = new LinkedHashMap<>();
        for (Class<?> level : hierarchy) {
            for (Field field : level.getDeclaredFields()) {
                int mods = field.getModifiers();
                if (!Modifier.isPublic(mods) || Modifier.isStatic(mods) || Modifier.isTransient(mods)) {
                    continue;
                }
                ordered.put(field.getName(), field);
            }
        }
        return new ArrayList<>(ordered.values());
    }

    private static Map<String, Object> describeField(
            Class<?> ownerClass,
            Field field,
            Object parentInstance,
            Locale locale,
            ModuleRegistry registry,
            int depth,
            Set<Class<?>> activePath,
            boolean isMobileDetectorRoot
    ) {
        String name = field.getName();
        Class<?> declaring = field.getDeclaringClass();
        DisplayInfo di = field.getAnnotation(DisplayInfo.class);
        String fallbackLabel = (di != null && !di.label().isBlank()) ? di.label() : humanizeName(name);
        String fallbackDesc = (di != null && !di.desc().isBlank()) ? di.desc() : "";

        String label = ModuleI18nResolver.trConfig(locale, declaring, name + ".label", fallbackLabel);
        String desc = ModuleI18nResolver.trConfig(locale, declaring, name + ".description", fallbackDesc);

        Map<String, Object> fd = new LinkedHashMap<>();
        fd.put("name", name);
        fd.put("label", label);
        fd.put("description", desc);
        fd.put("required", field.isAnnotationPresent(DisplayInfo.Required.class));
        boolean secret = AdminConfigSecretGuard.isSecretField(field);
        fd.put("secret", secret);
        fd.put("readOnly", "id".equals(name) || "moduleClass".equals(name)
                || isReadOnlyInvariantField(ownerClass, declaring, name));

        DisplayInfo.FieldType fieldTypeAnn = field.getAnnotation(DisplayInfo.FieldType.class);
        if (fieldTypeAnn != null) {
            fd.put("fieldType", fieldTypeAnn.value().name());
        }
        DisplayInfo.ValueRange rangeAnn = field.getAnnotation(DisplayInfo.ValueRange.class);
        if (rangeAnn != null) {
            fd.put("min", rangeAnn.min());
            fd.put("max", rangeAnn.max());
        }
        DisplayInfo.TextInfo textAnn = field.getAnnotation(DisplayInfo.TextInfo.class);
        if (textAnn != null) {
            fd.put("minLength", textAnn.minSize());
            fd.put("maxLength", textAnn.maxSize());
            if (!textAnn.regex().isBlank()) {
                fd.put("pattern", textAnn.regex());
            }
        }

        Class<?> type = field.getType();
        if (secret) {
            fd.put("type", "password");
        } else if (type == boolean.class || type == Boolean.class) {
            fd.put("type", "boolean");
        } else if (type == int.class || type == Integer.class || type == long.class || type == Long.class
                || type == short.class || type == Short.class) {
            fd.put("type", "integer");
        } else if (type == double.class || type == Double.class || type == float.class || type == Float.class) {
            fd.put("type", "number");
        } else if (type.isEnum()) {
            fd.put("type", "enum");
            List<Map<String, String>> options = new ArrayList<>();
            for (Object constant : type.getEnumConstants()) {
                String enumName = ((Enum<?>) constant).name();
                String optLabel = ModuleI18nResolver.trConfig(locale, type, "value." + enumName, enumName);
                options.add(Map.of("value", enumName, "label", optLabel));
            }
            fd.put("options", options);
        } else if (type == String.class) {
            if (fieldTypeAnn != null && fieldTypeAnn.value() == DisplayInfo.FieldType.Type.MODULE_ID) {
                fd.put("type", "moduleId");
                fd.put("options", resolveModuleIdOptions(field, registry));
            } else if (fieldTypeAnn != null && fieldTypeAnn.value() == DisplayInfo.FieldType.Type.TEXT) {
                fd.put("type", "textarea");
            } else {
                fd.put("type", "string");
            }
        } else if (Collection.class.isAssignableFrom(type)) {
            describeCollectionOrArrayField(fd, extractGenericArg(field.getGenericType(), 0), locale, registry, depth, activePath);
        } else if (type.isArray()) {
            describeCollectionOrArrayField(fd, type.getComponentType(), locale, registry, depth, activePath);
        } else if (Map.class.isAssignableFrom(type)) {
            fd.put("type", "map");
            Class<?> valClass = extractGenericArg(field.getGenericType(), 1);
            String valueType = classifyScalarValueType(valClass);
            fd.put("valueType", valueType);
            if ("complex".equals(valueType)) {
                fd.put("readOnly", true);
            }
        } else if (!type.isPrimitive() && !type.getName().startsWith("java.")) {
            Class<?> effectiveObjectClass = type;
            Object nestedInstance = null;
            if (parentInstance != null) {
                try {
                    nestedInstance = field.get(parentInstance);
                    if (nestedInstance != null && type.isAssignableFrom(nestedInstance.getClass())) {
                        effectiveObjectClass = nestedInstance.getClass();
                    }
                } catch (IllegalAccessException | RuntimeException ignored) {
                    nestedInstance = null;
                }
            }
            fd.put("type", "object");
            fd.put("objectClass", effectiveObjectClass.getName());
            boolean mobileDetectorField = isMobileDetectorRoot && "detectorConfig".equals(name);
            List<Map<String, Object>> subtypes = resolvePolymorphicSubtypes(type, mobileDetectorField, locale, registry, depth + 1, activePath);
            if (!subtypes.isEmpty()) {
                fd.put("polymorphicTypes", subtypes);
            } else {
                fd.put("fields", introspectFields(effectiveObjectClass, nestedInstance, locale, registry, depth + 1, activePath, false, Set.of()));
            }
        } else {
            fd.put("type", "string");
        }
        return fd;
    }

    private static void describeCollectionOrArrayField(
            Map<String, Object> fd,
            Class<?> elemClass,
            Locale locale,
            ModuleRegistry registry,
            int depth,
            Set<Class<?>> activePath
    ) {
        fd.put("type", "array");
        if (elemClass == String.class) {
            fd.put("itemType", "string");
        } else if (elemClass == boolean.class || elemClass == Boolean.class) {
            fd.put("itemType", "boolean");
        } else if (elemClass == int.class || elemClass == Integer.class
                || elemClass == long.class || elemClass == Long.class
                || elemClass == short.class || elemClass == Short.class) {
            fd.put("itemType", "integer");
        } else if (elemClass == double.class || elemClass == Double.class
                || elemClass == float.class || elemClass == Float.class) {
            fd.put("itemType", "number");
        } else if (elemClass != null && elemClass.isEnum()) {
            fd.put("itemType", "enum");
            List<Map<String, String>> options = new ArrayList<>();
            for (Object constant : elemClass.getEnumConstants()) {
                String enumName = ((Enum<?>) constant).name();
                String optLabel = ModuleI18nResolver.trConfig(locale, elemClass, "value." + enumName, enumName);
                options.add(Map.of("value", enumName, "label", optLabel));
            }
            fd.put("options", options);
        } else if (elemClass != null && elemClass != Object.class && !elemClass.getName().startsWith("java.")) {
            fd.put("itemType", "object");
            fd.put("itemClass", elemClass.getName());
            List<Map<String, Object>> subtypes = resolvePolymorphicSubtypes(elemClass, false, locale, registry, depth + 1, activePath);
            if (!subtypes.isEmpty()) {
                fd.put("polymorphicTypes", subtypes);
            } else {
                fd.put("itemFields", introspectFields(elemClass, null, locale, registry, depth + 1, activePath, false, Set.of()));
            }
        } else {
            fd.put("itemType", "string");
        }
    }

    private static String classifyScalarValueType(Class<?> valClass) {
        if (valClass == null || valClass == String.class) {
            return "string";
        }
        if (valClass == boolean.class || valClass == Boolean.class) {
            return "boolean";
        }
        if (valClass == int.class || valClass == Integer.class
                || valClass == long.class || valClass == Long.class
                || valClass == short.class || valClass == Short.class) {
            return "integer";
        }
        if (valClass == double.class || valClass == Double.class
                || valClass == float.class || valClass == Float.class) {
            return "number";
        }
        return "complex";
    }

    private static List<Map<String, Object>> resolvePolymorphicSubtypes(
            Class<?> baseType,
            boolean mobileOnly,
            Locale locale,
            ModuleRegistry registry,
            int depth,
            Set<Class<?>> activePath
    ) {
        List<Class<?>> candidates = new ArrayList<>();
        if (RPMConfig.class.equals(baseType)) {
            if (mobileOnly) {
                candidates.addAll(MobileDetectorSystem.SUPPORTED_DETECTOR_CONFIGS);
            } else {
                candidates.add(RapiscanRPMConfig.class);
                candidates.add(AspectRPMConfig.class);
                candidates.add(RS350RPMConfig.class);
                candidates.add(D5RPMConfig.class);
            }
        } else if (FFMpegConfig.class.equals(baseType)) {
            candidates.add(SonyCameraConfig.class);
            candidates.add(AxisCameraConfig.class);
            candidates.add(CustomCameraConfig.class);
        } else if (CommProviderConfig.class.isAssignableFrom(baseType)
                && Modifier.isAbstract(baseType.getModifiers())) {
            candidates.add(TCPCommProviderConfig.class);
            candidates.add(UDPCommProviderConfig.class);
            try {
                candidates.add(Class.forName("com.botts.impl.sensor.aspect.comm.ModbusTCPCommProviderConfig"));
            } catch (ClassNotFoundException ignored) {
                // Optional driver
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>(candidates.size());
        for (Class<?> sub : candidates) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("className", sub.getName());
            String label = ModuleI18nResolver.trConfig(locale, sub, "type.name", humanizeName(sub.getSimpleName()));
            entry.put("label", label);
            List<Map<String, Object>> subFields = introspectFields(sub, null, locale, registry, depth, activePath, false, Set.of());
            Set<String> unused = mobileOnly ? MobileDetectorSystem.unusedDetectorFields(sub) : Set.of();
            if (!unused.isEmpty()) {
                subFields = new ArrayList<>(subFields);
                subFields.removeIf(f -> unused.contains(String.valueOf(f.get("name"))));
            }
            entry.put("fields", subFields);
            JsonObject defaultCfg = buildDefaultSubtypeConfig(sub);
            if (defaultCfg != null) {
                unused.forEach(defaultCfg::remove);
                entry.put("defaultConfig", defaultCfg);
            }
            out.add(entry);
        }
        return out;
    }

    private static JsonObject buildDefaultSubtypeConfig(Class<?> sub) {
        try {
            Object instance = sub.getDeclaredConstructor().newInstance();
            JsonObject raw = AdminConfigJsonCodec.toJsonObject(instance);
            JsonObject sanitized = AdminConfigSecretGuard.sanitizeConfigForRead(raw, sub);
            sanitized.remove(AdminConfigSecretGuard.SECRETS_META_KEY);
            sanitized.addProperty(AdminConfigJsonCodec.OBJ_CLASS_FIELD, sub.getName());
            return sanitized;
        } catch (Exception ignored) {
            JsonObject fallback = new JsonObject();
            fallback.addProperty(AdminConfigJsonCodec.OBJ_CLASS_FIELD, sub.getName());
            return fallback;
        }
    }

    private static List<Map<String, String>> resolveModuleIdOptions(Field field, ModuleRegistry registry) {
        if (registry == null) {
            return List.of();
        }
        DisplayInfo.ModuleType modType = field.getAnnotation(DisplayInfo.ModuleType.class);
        Class<?> requiredType = modType != null ? modType.value() : IModule.class;
        List<Map<String, String>> options = new ArrayList<>();
        for (IModule<?> mod : registry.getLoadedModules()) {
            if (mod == null || mod.getConfiguration() == null) {
                continue;
            }
            if (requiredType == null || requiredType.isInstance(mod)) {
                String id = mod.getLocalID() != null ? mod.getLocalID() : mod.getConfiguration().id;
                String name = mod.getName() != null ? mod.getName() : id;
                if (id != null && !id.isBlank()) {
                    options.add(Map.of("value", id, "label", name + " (" + id + ")"));
                }
            }
        }
        return options;
    }

    private static Class<?> extractGenericArg(Type genericType, int index) {
        if (genericType instanceof ParameterizedType pt) {
            Type[] args = pt.getActualTypeArguments();
            if (index < args.length && args[index] instanceof Class<?> c) {
                return c;
            }
        }
        return null;
    }

    static String humanizeName(String camelCase) {
        if (camelCase == null || camelCase.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(camelCase.length() + 8);
        for (int i = 0; i < camelCase.length(); i++) {
            char ch = camelCase.charAt(i);
            if (i == 0) {
                sb.append(Character.toUpperCase(ch));
            } else if (Character.isUpperCase(ch) && i > 0
                    && (Character.isLowerCase(camelCase.charAt(i - 1))
                    || (i + 1 < camelCase.length() && Character.isLowerCase(camelCase.charAt(i + 1))))) {
                sb.append(' ').append(ch);
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }
}
