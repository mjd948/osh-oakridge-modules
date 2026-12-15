/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.google.gson.ExclusionStrategy;
import com.google.gson.FieldAttributes;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.internal.Streams;
import com.google.gson.internal.bind.JsonTreeReader;
import com.google.gson.internal.bind.JsonTreeWriter;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import org.sensorhub.api.module.IModule;
import org.sensorhub.api.module.ModuleConfig;
import org.sensorhub.impl.datastore.DataStoreFiltersTypeAdapterFactory;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Polymorphic Gson codec matching OpenSensorHub's {@code ModuleConfigJsonFile}
 * {@code objClass} wire format so {@link ModuleConfig} trees (including nested
 * polymorphic RPM, camera, comm, and database sub-configs) round-trip without
 * data loss or custom per-driver serialization boilerplate.
 */
public final class AdminConfigJsonCodec {

    public static final String OBJ_CLASS_FIELD = "objClass";

    private static final List<String> ALLOWED_CONFIG_PACKAGE_PREFIXES = List.of(
            "org.sensorhub.",
            "com.botts.",
            "org.vast.",
            "net.opengis."
    );

    private static final Set<String> DISALLOWED_RUNTIME_CONFIG_CLASSES = Set.of(
            "org.sensorhub.ui.AdminUIModule",
            "org.sensorhub.ui.AdminUIConfig",
            "org.sensorhub.impl.service.video.VideoService",
            "org.sensorhub.impl.service.video.VideoServiceConfig"
    );

    private static final ExclusionStrategy CONFIG_DESERIALIZATION_EXCLUSION = new ExclusionStrategy() {
        @Override
        public boolean shouldSkipField(FieldAttributes f) {
            if (f == null || !f.hasModifier(Modifier.PRIVATE)) {
                return false;
            }
            Class<?> declaring = f.getDeclaringClass();
            return declaring != null && hasAllowedPackagePrefix(declaring.getName());
        }

        @Override
        public boolean shouldSkipClass(Class<?> clazz) {
            return false;
        }
    };

    private static final Gson CONFIG_GSON = new GsonBuilder()
            .setLenient()
            .disableHtmlEscaping()
            .serializeSpecialFloatingPointValues()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ")
            .addDeserializationExclusionStrategy(CONFIG_DESERIALIZATION_EXCLUSION)
            .registerTypeAdapterFactory(new RuntimeObjClassAdapterFactory())
            .registerTypeAdapterFactory(new DataStoreFiltersTypeAdapterFactory())
            .setFieldNamingStrategy(new DataStoreFiltersTypeAdapterFactory.FieldNamingStrategy())
            .create();

    private static final Gson PLAIN_GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .serializeNulls()
            .create();

    private AdminConfigJsonCodec() {
    }

    public static Gson plainGson() {
        return PLAIN_GSON;
    }

    public static JsonObject toJsonObject(Object config) {
        if (config == null) {
            return new JsonObject();
        }
        JsonElement tree = CONFIG_GSON.toJsonTree(config, Object.class);
        if (tree != null && tree.isJsonObject()) {
            return tree.getAsJsonObject();
        }
        return new JsonObject();
    }

    public static <T> T fromJsonObject(JsonObject json, Class<T> targetClass) {
        if (json == null || targetClass == null) {
            throw new IllegalArgumentException("Config JSON and target class are required");
        }
        JsonObject working = json.deepCopy();
        working.remove(AdminConfigSecretGuard.SECRETS_META_KEY);
        working.remove(AdminConfigSecretGuard.CLEAR_SECRETS_KEY);
        if (!working.has(OBJ_CLASS_FIELD)) {
            working.addProperty(OBJ_CLASS_FIELD, targetClass.getName());
        }
        return CONFIG_GSON.fromJson(working, targetClass);
    }

    public static ModuleConfig fromModuleConfigJson(JsonObject json, Class<? extends ModuleConfig> fallbackClass) {
        if (json == null) {
            throw new IllegalArgumentException("Module configuration JSON is required");
        }
        JsonObject working = json.deepCopy();
        working.remove(AdminConfigSecretGuard.SECRETS_META_KEY);
        working.remove(AdminConfigSecretGuard.CLEAR_SECRETS_KEY);
        if (!working.has(OBJ_CLASS_FIELD) && fallbackClass != null) {
            working.addProperty(OBJ_CLASS_FIELD, fallbackClass.getName());
        }
        Object parsed = CONFIG_GSON.fromJson(working, fallbackClass != null ? fallbackClass : ModuleConfig.class);
        if (parsed instanceof ModuleConfig mc) {
            return mc;
        }
        throw new IllegalArgumentException("Configuration JSON does not resolve to a ModuleConfig");
    }

    public static Class<?> resolveClass(String className) throws ClassNotFoundException {
        return resolveClassForInspection(className);
    }

    static boolean hasAllowedPackagePrefix(String className) {
        if (className == null || className.isBlank() || className.length() > 256) {
            return false;
        }
        for (int i = 0; i < className.length(); i++) {
            char c = className.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                return false;
            }
        }
        for (String prefix : ALLOWED_CONFIG_PACKAGE_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    static Class<?> resolveClassForInspection(String className) throws ClassNotFoundException {
        if (!hasAllowedPackagePrefix(className)) {
            throw new IllegalArgumentException("Unsupported configuration class: " + className);
        }
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl == null) {
            cl = AdminConfigJsonCodec.class.getClassLoader();
        }
        return Class.forName(className, false, cl);
    }

    static Class<?> resolveAllowedDeserializationClass(String className, Class<?> expectedRawType)
            throws ClassNotFoundException {
        if (!hasAllowedPackagePrefix(className)) {
            throw new IllegalArgumentException("Unsupported configuration class: " + className);
        }
        if (DISALLOWED_RUNTIME_CONFIG_CLASSES.contains(className)
                || isProtectedSecurityClassName(className)) {
            throw new IllegalArgumentException("Configuration class cannot be instantiated via admin JSON: " + className);
        }
        Class<?> runtimeClass = resolveClassForInspection(className);
        if (runtimeClass.isInterface()
                || Modifier.isAbstract(runtimeClass.getModifiers())
                || runtimeClass.isAnnotation()
                || runtimeClass.isArray()
                || runtimeClass.isPrimitive()
                || Throwable.class.isAssignableFrom(runtimeClass)
                || IModule.class.isAssignableFrom(runtimeClass)
                || ClassLoader.class.isAssignableFrom(runtimeClass)) {
            throw new IllegalArgumentException("Disallowed configuration runtime type: " + className);
        }
        if (expectedRawType != null
                && expectedRawType != Object.class
                && !expectedRawType.isAssignableFrom(runtimeClass)) {
            throw new IllegalArgumentException(
                    "Configuration class " + className + " is not assignable to " + expectedRawType.getName());
        }
        return runtimeClass;
    }

    private static boolean isProtectedSecurityClassName(String className) {
        if (AdminConfigSecretGuard.isFullyProtectedFromGenericMutation(className)) {
            return true;
        }
        int dollar = className.indexOf('$');
        if (dollar > 0) {
            String outer = className.substring(0, dollar);
            return AdminConfigSecretGuard.isFullyProtectedFromGenericMutation(outer);
        }
        return false;
    }

    private static final class RuntimeObjClassAdapterFactory implements TypeAdapterFactory {

        RuntimeObjClassAdapterFactory() {
        }

        @Override
        public <R> TypeAdapter<R> create(final Gson gson, final TypeToken<R> type) {
            final Class<?> expectedRawType = type.getRawType();
            return new TypeAdapter<R>() {
                @Override
                public R read(JsonReader in) throws IOException {
                    JsonElement jsonElement = Streams.parse(in);
                    TypeAdapter<R> delegate = gson.getDelegateAdapter(RuntimeObjClassAdapterFactory.this, type);
                    if (jsonElement != null && jsonElement.isJsonObject()) {
                        JsonObject obj = jsonElement.getAsJsonObject();
                        JsonElement typeField = obj.remove(OBJ_CLASS_FIELD);
                        if (typeField != null && typeField.isJsonPrimitive() && typeField.getAsJsonPrimitive().isString()) {
                            String runtimeTypeName = typeField.getAsString();
                            try {
                                @SuppressWarnings("unchecked")
                                Class<R> runtimeClass = (Class<R>) resolveAllowedDeserializationClass(
                                        runtimeTypeName, expectedRawType);
                                delegate = gson.getDelegateAdapter(
                                        RuntimeObjClassAdapterFactory.this, TypeToken.get(runtimeClass));
                            } catch (ClassNotFoundException e) {
                                throw new IllegalArgumentException(
                                        "Unsupported configuration class: " + runtimeTypeName, e);
                            }
                        }
                    }
                    JsonReader jsonReader = new JsonTreeReader(jsonElement);
                    jsonReader.setLenient(true);
                    return delegate.read(jsonReader);
                }

                @Override
                public void write(JsonWriter out, R value) throws IOException {
                    @SuppressWarnings("unchecked")
                    Class<R> runtimeClass = (Class<R>) value.getClass();
                    TypeAdapter<R> delegate = gson.getDelegateAdapter(
                            RuntimeObjClassAdapterFactory.this, TypeToken.get(runtimeClass));
                    JsonTreeWriter treeWriter = new JsonTreeWriter();
                    treeWriter.setLenient(true);
                    treeWriter.setSerializeNulls(false);
                    delegate.write(treeWriter, value);
                    JsonElement elt = treeWriter.get();
                    if (elt != null && elt.isJsonObject()) {
                        JsonObject obj = elt.getAsJsonObject();
                        JsonObject ordered = new JsonObject();
                        ordered.add(OBJ_CLASS_FIELD, new JsonPrimitive(runtimeClass.getName()));
                        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                            ordered.add(entry.getKey(), entry.getValue());
                        }
                        elt = ordered;
                    }
                    Streams.write(elt, out);
                }
            }.nullSafe();
        }
    }
}
