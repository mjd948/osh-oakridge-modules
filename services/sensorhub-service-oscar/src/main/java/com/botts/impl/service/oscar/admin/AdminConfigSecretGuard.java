/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.botts.impl.service.oscar.diagnostics.SupportBundleRedactor;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.sensorhub.api.config.DisplayInfo;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Enforces the Admin REST API secret masking, secret preservation, and
 * security-module protection invariants:
 *
 * <ul>
 *   <li>Never exposes raw passwords, tokens, private keys, secret file contents,
 *       or URI {@code user:pass@} credentials in {@code GET} responses.</li>
 *   <li>Reports masked sentinels ({@code hasSecret: true}) via a structured
 *       {@code __secrets} metadata map alongside empty field strings.</li>
 *   <li>On {@code PUT}, preserves existing live secret values when incoming fields
 *       are omitted or blank unless explicitly named in {@code __clearSecrets}.</li>
 *   <li>Blocks generic config mutation of {@code BasicSecurityRealmConfig} and
 *       secret fields of {@code BasicSessionConfig} (managed exclusively via
 *       {@code /users} and {@code /sensorhub/auth/admin/*}).</li>
 * </ul>
 */
public final class AdminConfigSecretGuard {

    public static final String SECRETS_META_KEY = "__secrets";
    public static final String CLEAR_SECRETS_KEY = "__clearSecrets";

    private static final Set<String> ENDPOINT_BINDING_KEYS = Set.of(
            "remoteHost",
            "primaryHost",
            "ancillaryHost",
            "host",
            "hostname",
            "url",
            "uri",
            "connectionString",
            "endpoint",
            "streamPath",
            "shareUrl",
            "serverUrl",
            "baseUrl",
            "remotePort",
            "primaryPort",
            "ancillaryPort",
            "port"
    );

    private static final Set<String> PROTECTED_READ_ONLY_CONFIG_CLASSES = Set.of(
            "org.sensorhub.impl.security.BasicSecurityRealmConfig",
            "org.sensorhub.impl.security.session.BasicSessionConfig"
    );

    private static final Set<String> PROTECTED_SESSION_CONFIG_CLASSES = Set.of(
            "org.sensorhub.impl.security.session.BasicSessionConfig"
    );

    private static final Set<String> PROTECTED_CORE_MODULE_CLASSES = Set.of(
            "org.sensorhub.impl.service.HttpServer",
            "org.sensorhub.impl.security.BasicSecurityRealm",
            "org.sensorhub.impl.security.session.BasicSessionAuthModule",
            "com.botts.impl.service.oscar.OSCARServiceModule",
            "com.botts.impl.service.fileserver.FileServer",
            "org.sensorhub.impl.database.system.SystemDriverDatabase",
            "com.botts.impl.service.bucket.BucketService",
            "com.botts.impl.service.dailyfile.DailyFileJournalService",
            "org.sensorhub.impl.service.consys.ConSysApiService"
    );

    private AdminConfigSecretGuard() {
    }

    public static boolean isProtectedSecurityConfigClass(String className) {
        return className != null && (PROTECTED_READ_ONLY_CONFIG_CLASSES.contains(className)
                || PROTECTED_SESSION_CONFIG_CLASSES.contains(className));
    }

    public static boolean isFullyProtectedFromGenericMutation(String className) {
        return className != null && PROTECTED_READ_ONLY_CONFIG_CLASSES.contains(className);
    }

    public static boolean isSessionSecurityConfigClass(String className) {
        return className != null && PROTECTED_SESSION_CONFIG_CLASSES.contains(className);
    }

    public static boolean isProtectedCoreSingletonModule(String moduleClass) {
        return moduleClass != null && PROTECTED_CORE_MODULE_CLASSES.contains(moduleClass);
    }

    public static boolean isSecretField(Field field) {
        if (field == null) {
            return false;
        }
        DisplayInfo.FieldType ft = field.getAnnotation(DisplayInfo.FieldType.class);
        if (ft != null && ft.value() == DisplayInfo.FieldType.Type.PASSWORD) {
            return true;
        }
        return isSecretKeyName(field.getName());
    }

    public static boolean isSecretKeyName(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        return SupportBundleRedactor.isSensitiveKeyName(key)
                || SupportBundleRedactor.isSecretFileKeyName(key);
    }

    /**
     * Produces a sanitized copy of a serialized module config JSON tree where every
     * secret field is blanked and recorded in {@code __secrets.<dotPath> = { hasSecret: true }}.
     * Also strips embedded URI {@code user:pass@} credentials from URL string values.
     */
    public static JsonObject sanitizeConfigForRead(JsonObject rawConfig, Class<?> configClass) {
        if (rawConfig == null) {
            return new JsonObject();
        }
        Map<String, Boolean> secretPresence = new LinkedHashMap<>();
        JsonObject sanitized = sanitizeObject(rawConfig, configClass, "", secretPresence);
        JsonObject secretsObj = new JsonObject();
        for (Map.Entry<String, Boolean> e : secretPresence.entrySet()) {
            JsonObject meta = new JsonObject();
            meta.addProperty("hasSecret", e.getValue());
            secretsObj.add(e.getKey(), meta);
        }
        sanitized.add(SECRETS_META_KEY, secretsObj);
        return sanitized;
    }

    private static JsonObject sanitizeObject(
            JsonObject input,
            Class<?> declaredClass,
            String pathPrefix,
            Map<String, Boolean> secretPresence
    ) {
        Class<?> effectiveClass = resolveRuntimeClass(input, declaredClass);
        JsonObject out = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : input.entrySet()) {
            String key = entry.getKey();
            if (SECRETS_META_KEY.equals(key) || CLEAR_SECRETS_KEY.equals(key)) {
                continue;
            }
            JsonElement val = entry.getValue();
            String dotPath = pathPrefix.isEmpty() ? key : pathPrefix + "." + key;
            Field field = findPublicField(effectiveClass, key);
            boolean secret = isSecretField(field) || isSecretKeyName(key);

            if (secret) {
                boolean hasValue = val != null && !val.isJsonNull()
                        && (!val.isJsonPrimitive() || !val.getAsJsonPrimitive().isString()
                        || !val.getAsString().isEmpty());
                if (hasValue) {
                    secretPresence.put(dotPath, true);
                }
                out.addProperty(key, "");
            } else if (val == null || val.isJsonNull()) {
                out.add(key, JsonNull.INSTANCE);
            } else if (val.isJsonObject()) {
                Class<?> childClass = field != null ? field.getType() : null;
                out.add(key, sanitizeObject(val.getAsJsonObject(), childClass, dotPath, secretPresence));
            } else if (val.isJsonArray()) {
                out.add(key, sanitizeArray(val.getAsJsonArray(), dotPath, secretPresence));
            } else if (val.isJsonPrimitive() && val.getAsJsonPrimitive().isString()) {
                String rawStr = val.getAsString();
                SupportBundleRedactor.SanitizedUri uri = SupportBundleRedactor.stripUriUserinfo(rawStr);
                if (uri.authConfigured()) {
                    secretPresence.put(dotPath, true);
                    out.addProperty(key, uri.url());
                } else {
                    out.addProperty(key, SupportBundleRedactor.redactText(rawStr, null));
                }
            } else {
                out.add(key, val.deepCopy());
            }
        }
        return out;
    }

    private static JsonArray sanitizeArray(
            JsonArray input,
            String pathPrefix,
            Map<String, Boolean> secretPresence
    ) {
        JsonArray out = new JsonArray(input.size());
        for (int i = 0; i < input.size(); i++) {
            JsonElement item = input.get(i);
            String elemPath = pathPrefix + "[" + i + "]";
            if (item == null || item.isJsonNull()) {
                out.add(JsonNull.INSTANCE);
            } else if (item.isJsonObject()) {
                out.add(sanitizeObject(item.getAsJsonObject(), null, elemPath, secretPresence));
            } else if (item.isJsonArray()) {
                out.add(sanitizeArray(item.getAsJsonArray(), elemPath, secretPresence));
            } else if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                SupportBundleRedactor.SanitizedUri uri = SupportBundleRedactor.stripUriUserinfo(item.getAsString());
                if (uri.authConfigured()) {
                    secretPresence.put(elemPath, true);
                    out.add(uri.url());
                } else {
                    out.add(SupportBundleRedactor.redactText(item.getAsString(), null));
                }
            } else {
                out.add(item.deepCopy());
            }
        }
        return out;
    }

    /**
     * Merges an incoming client-submitted JSON configuration against the existing
     * live serialized JSON so omitted/empty secret fields (and stripped URI credentials)
     * are preserved unless explicitly listed in {@code __clearSecrets}.
     */
    public static JsonObject mergePreservingSecrets(
            JsonObject existingRaw,
            JsonObject incoming,
            Class<?> configClass
    ) {
        if (incoming == null) {
            return existingRaw != null ? existingRaw.deepCopy() : new JsonObject();
        }
        Set<String> clearSecrets = extractClearSecrets(incoming);
        return mergeObject(existingRaw, incoming, configClass, "", clearSecrets);
    }

    private static Set<String> extractClearSecrets(JsonObject incoming) {
        Set<String> result = new LinkedHashSet<>();
        if (incoming.has(CLEAR_SECRETS_KEY) && incoming.get(CLEAR_SECRETS_KEY).isJsonArray()) {
            for (JsonElement el : incoming.getAsJsonArray(CLEAR_SECRETS_KEY)) {
                if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                    String path = el.getAsString().trim();
                    if (!path.isEmpty()) {
                        result.add(path);
                    }
                }
            }
        }
        return result;
    }

    private static JsonObject mergeObject(
            JsonObject existing,
            JsonObject incoming,
            Class<?> declaredClass,
            String pathPrefix,
            Set<String> clearSecrets
    ) {
        Class<?> effectiveClass = resolveRuntimeClass(incoming, declaredClass);
        JsonObject out = new JsonObject();
        boolean endpointChanged = hasEndpointBindingChanged(existing, incoming);

        // Preserve any secret fields from existing that the client omitted completely,
        // unless a sibling endpoint changed (prevents forwarding a stored credential to a new host).
        if (existing != null && !endpointChanged) {
            for (Map.Entry<String, JsonElement> entry : existing.entrySet()) {
                String key = entry.getKey();
                if (!incoming.has(key) && !SECRETS_META_KEY.equals(key) && !CLEAR_SECRETS_KEY.equals(key)) {
                    String dotPath = pathPrefix.isEmpty() ? key : pathPrefix + "." + key;
                    Field field = findPublicField(effectiveClass, key);
                    if ((isSecretField(field) || isSecretKeyName(key)) && !clearSecrets.contains(dotPath)) {
                        out.add(key, entry.getValue().deepCopy());
                    }
                }
            }
        }

        for (Map.Entry<String, JsonElement> entry : incoming.entrySet()) {
            String key = entry.getKey();
            if (SECRETS_META_KEY.equals(key) || CLEAR_SECRETS_KEY.equals(key)) {
                continue;
            }
            JsonElement inVal = entry.getValue();
            JsonElement prevVal = existing != null ? existing.get(key) : null;
            String dotPath = pathPrefix.isEmpty() ? key : pathPrefix + "." + key;
            Field field = findPublicField(effectiveClass, key);
            boolean secret = isSecretField(field) || isSecretKeyName(key);

            if (secret) {
                if (clearSecrets.contains(dotPath)) {
                    out.addProperty(key, "");
                } else if (isBlankOrNull(inVal)) {
                    if (!endpointChanged && prevVal != null && !prevVal.isJsonNull()) {
                        out.add(key, prevVal.deepCopy());
                    } else {
                        out.addProperty(key, "");
                    }
                } else {
                    out.add(key, inVal.deepCopy());
                }
            } else if (inVal == null || inVal.isJsonNull()) {
                out.add(key, JsonNull.INSTANCE);
            } else if (inVal.isJsonObject()) {
                JsonObject prevObj = (prevVal != null && prevVal.isJsonObject()) ? prevVal.getAsJsonObject() : null;
                Class<?> childClass = field != null ? field.getType() : null;
                out.add(key, mergeObject(prevObj, inVal.getAsJsonObject(), childClass, dotPath, clearSecrets));
            } else if (inVal.isJsonArray()) {
                JsonArray prevArr = (prevVal != null && prevVal.isJsonArray()) ? prevVal.getAsJsonArray() : null;
                out.add(key, mergeArray(prevArr, inVal.getAsJsonArray(), dotPath, clearSecrets));
            } else if (inVal.isJsonPrimitive() && inVal.getAsJsonPrimitive().isString()
                    && prevVal != null && prevVal.isJsonPrimitive() && prevVal.getAsJsonPrimitive().isString()) {
                // If previous string was a URL with userinfo and incoming matches the stripped URL,
                // keep the original credentialed URL unless explicitly cleared or redirected.
                String prevStr = prevVal.getAsString();
                String inStr = inVal.getAsString();
                SupportBundleRedactor.SanitizedUri prevUri = SupportBundleRedactor.stripUriUserinfo(prevStr);
                if (!endpointChanged && prevUri.authConfigured() && prevUri.url().equals(inStr) && !clearSecrets.contains(dotPath)) {
                    out.addProperty(key, prevStr);
                } else {
                    out.addProperty(key, inStr);
                }
            } else {
                out.add(key, inVal.deepCopy());
            }
        }
        return out;
    }

    private static boolean hasEndpointBindingChanged(JsonObject existing, JsonObject incoming) {
        if (existing == null || incoming == null) {
            return false;
        }
        for (String key : ENDPOINT_BINDING_KEYS) {
            if (!incoming.has(key) && !existing.has(key)) {
                continue;
            }
            if (!incoming.has(key)) {
                // Omitted in partial patch; not explicitly redirected.
                continue;
            }
            String prevNorm = normalizeEndpointValue(existing.get(key));
            String inNorm = normalizeEndpointValue(incoming.get(key));
            if (!prevNorm.equals(inNorm)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeEndpointValue(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return "";
        }
        if (el.isJsonPrimitive()) {
            JsonPrimitive prim = el.getAsJsonPrimitive();
            if (prim.isString()) {
                String raw = prim.getAsString().trim();
                if (raw.isEmpty()) {
                    return "";
                }
                return SupportBundleRedactor.stripUriUserinfo(raw).url().trim();
            }
            return prim.getAsString().trim();
        }
        return el.toString();
    }

    private static JsonArray mergeArray(
            JsonArray existing,
            JsonArray incoming,
            String pathPrefix,
            Set<String> clearSecrets
    ) {
        JsonArray out = new JsonArray(incoming.size());
        boolean[] claimed = existing != null ? new boolean[existing.size()] : new boolean[0];
        for (int i = 0; i < incoming.size(); i++) {
            JsonElement inItem = incoming.get(i);
            String elemPath = pathPrefix + "[" + i + "]";
            if (inItem == null || inItem.isJsonNull()) {
                out.add(JsonNull.INSTANCE);
            } else if (inItem.isJsonObject()) {
                JsonObject inObj = inItem.getAsJsonObject();
                JsonObject prevObj = matchExistingArrayObject(existing, claimed, inObj, i);
                out.add(mergeObject(prevObj, inObj, null, elemPath, clearSecrets));
            } else if (inItem.isJsonArray()) {
                JsonElement prevItem = (existing != null && i < existing.size() && !claimed[i]) ? existing.get(i) : null;
                if (prevItem != null) {
                    claimed[i] = true;
                }
                JsonArray prevArr = (prevItem != null && prevItem.isJsonArray()) ? prevItem.getAsJsonArray() : null;
                out.add(mergeArray(prevArr, inItem.getAsJsonArray(), elemPath, clearSecrets));
            } else if (inItem.isJsonPrimitive() && inItem.getAsJsonPrimitive().isString()) {
                JsonElement prevItem = (existing != null && i < existing.size() && !claimed[i]) ? existing.get(i) : null;
                if (prevItem != null && prevItem.isJsonPrimitive() && prevItem.getAsJsonPrimitive().isString()) {
                    claimed[i] = true;
                    SupportBundleRedactor.SanitizedUri prevUri = SupportBundleRedactor.stripUriUserinfo(prevItem.getAsString());
                    if (prevUri.authConfigured() && prevUri.url().equals(inItem.getAsString()) && !clearSecrets.contains(elemPath)) {
                        out.add(prevItem.getAsString());
                    } else {
                        out.add(inItem.getAsString());
                    }
                } else {
                    out.add(inItem.getAsString());
                }
            } else {
                out.add(inItem.deepCopy());
            }
        }
        return out;
    }

    private static JsonObject matchExistingArrayObject(
            JsonArray existing,
            boolean[] claimed,
            JsonObject incoming,
            int fallbackIndex
    ) {
        if (existing == null || existing.size() == 0) {
            return null;
        }
        String inIdentity = stableObjectIdentity(incoming);
        if (inIdentity != null) {
            for (int j = 0; j < existing.size(); j++) {
                if (claimed[j]) {
                    continue;
                }
                JsonElement cand = existing.get(j);
                if (cand != null && cand.isJsonObject()) {
                    String candIdentity = stableObjectIdentity(cand.getAsJsonObject());
                    if (inIdentity.equals(candIdentity)) {
                        claimed[j] = true;
                        return cand.getAsJsonObject();
                    }
                }
            }
            return null;
        }
        if (fallbackIndex < existing.size() && !claimed[fallbackIndex]) {
            JsonElement cand = existing.get(fallbackIndex);
            if (cand != null && cand.isJsonObject()) {
                claimed[fallbackIndex] = true;
                return cand.getAsJsonObject();
            }
        }
        return null;
    }

    private static String stableObjectIdentity(JsonObject obj) {
        if (obj == null) {
            return null;
        }
        String id = nonBlankString(obj, "id");
        if (id != null) {
            return "id:" + id;
        }
        String objClass = nonBlankString(obj, AdminConfigJsonCodec.OBJ_CLASS_FIELD);
        String host = firstNonBlankEndpoint(obj);
        String streamPath = nonBlankString(obj, "streamPath");
        if (host != null || streamPath != null) {
            return "ep:" + (objClass != null ? objClass : "")
                    + "|" + (host != null ? host : "")
                    + "|" + (streamPath != null ? streamPath : "");
        }
        String username = nonBlankString(obj, "username");
        if (username != null) {
            return "user:" + username;
        }
        return null;
    }

    private static String firstNonBlankEndpoint(JsonObject obj) {
        for (String key : new String[]{"remoteHost", "primaryHost", "host", "hostname", "url", "uri", "connectionString", "endpoint", "shareUrl"}) {
            if (obj.has(key)) {
                String norm = normalizeEndpointValue(obj.get(key));
                if (!norm.isEmpty()) {
                    return norm;
                }
            }
        }
        return null;
    }

    private static String nonBlankString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return null;
        }
        String val = obj.get(key).getAsString().trim();
        return val.isEmpty() ? null : val;
    }

    private static boolean isBlankOrNull(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return true;
        }
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String s = el.getAsString();
            return s.isEmpty() || SupportBundleRedactor.REDACTED.equals(s);
        }
        return false;
    }

    private static Class<?> resolveRuntimeClass(JsonObject obj, Class<?> fallback) {
        if (obj != null && obj.has("objClass") && obj.get("objClass").isJsonPrimitive()) {
            String name = obj.get("objClass").getAsString();
            if (name != null && !name.isBlank()) {
                try {
                    return AdminConfigJsonCodec.resolveClassForInspection(name);
                } catch (ClassNotFoundException | IllegalArgumentException ignored) {
                    // Fall back to declared type
                }
            }
        }
        return fallback;
    }

    private static Field findPublicField(Class<?> clazz, String name) {
        if (clazz == null || name == null) {
            return null;
        }
        Class<?> cursor = clazz;
        while (cursor != null && cursor != Object.class) {
            try {
                Field f = cursor.getDeclaredField(name);
                if (Modifier.isPublic(f.getModifiers()) && !Modifier.isStatic(f.getModifiers())) {
                    return f;
                }
            } catch (NoSuchFieldException ignored) {
                // Walk superclass
            }
            cursor = cursor.getSuperclass();
        }
        return null;
    }
}
