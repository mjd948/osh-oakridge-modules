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

package com.botts.impl.service.oscar.diagnostics;

import com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Inspects the read-only host UPS telemetry snapshot mounted at
 * {@code /run/oscar-ups/status.json} so operators and support bundles observe
 * live power-source transitions, battery headroom, staleness, and imminent
 * controlled-shutdown events with zero idle background threads or host-agent
 * coupling when UPS monitoring is unconfigured.
 */
public final class UpsStatusInspector {

    public static final Path DEFAULT_STATUS_PATH = Path.of("/run/oscar-ups/status.json");
    public static final String STATUS_PATH_SYSPROP = "oscar.ups.status.path";
    public static final String STATUS_PATH_ENV = "OSCAR_UPS_STATUS_FILE";

    public static final long DEFAULT_STALE_THRESHOLD_SECONDS = 90L;
    public static final int MAX_STATUS_FILE_BYTES = 64 * 1024;

    public static final String STATUS_ONLINE = "ONLINE";
    public static final String STATUS_ON_BATTERY = "ON_BATTERY";
    public static final String STATUS_LOW_BATTERY = "LOW_BATTERY";
    public static final String STATUS_SHUTTING_DOWN = "SHUTTING_DOWN";
    public static final String STATUS_COMMS_LOST = "COMMS_LOST";
    public static final String STATUS_STALE = "STALE";
    public static final String STATUS_UNCONFIGURED = "UNCONFIGURED";

    public record ShutdownPolicy(
            boolean autoShutdownEnabled,
            Integer minBatteryPct,
            Integer minRuntimeSeconds,
            boolean powerOffHost
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("autoShutdownEnabled", autoShutdownEnabled);
            if (minBatteryPct != null) {
                map.put("minBatteryPct", minBatteryPct);
            }
            if (minRuntimeSeconds != null) {
                map.put("minRuntimeSeconds", minRuntimeSeconds);
            }
            map.put("powerOffHost", powerOffHost);
            return map;
        }
    }

    public record UpsStatus(
            boolean configured,
            boolean available,
            boolean stale,
            long staleThresholdSeconds,
            Long ageSeconds,
            String status,
            String driver,
            String upsName,
            String model,
            String rawStatus,
            boolean onBattery,
            boolean lowBattery,
            boolean replaceBattery,
            boolean overload,
            boolean shutdownInProgress,
            Double batteryChargePct,
            Long batteryRuntimeSeconds,
            Double loadPct,
            Double inputVoltage,
            ShutdownPolicy shutdownPolicy,
            String updatedAt,
            String checkedAt,
            String message
    ) {
        public static UpsStatus unconfigured(Instant checkedAt, long staleThresholdSeconds) {
            return new UpsStatus(
                    false,
                    false,
                    false,
                    staleThresholdSeconds,
                    null,
                    STATUS_UNCONFIGURED,
                    null,
                    null,
                    null,
                    null,
                    false,
                    false,
                    false,
                    false,
                    false,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    checkedAt.toString(),
                    null
            );
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("configured", configured);
            map.put("available", available);
            map.put("stale", stale);
            if (configured) {
                map.put("staleThresholdSeconds", staleThresholdSeconds);
            }
            if (ageSeconds != null) {
                map.put("ageSeconds", ageSeconds);
            }
            map.put("status", status);
            if (configured) {
                if (driver != null) {
                    map.put("driver", driver);
                }
                if (upsName != null) {
                    map.put("upsName", upsName);
                }
                if (model != null) {
                    map.put("model", model);
                }
                if (rawStatus != null) {
                    map.put("rawStatus", rawStatus);
                }
                map.put("onBattery", onBattery);
                map.put("lowBattery", lowBattery);
                map.put("replaceBattery", replaceBattery);
                map.put("overload", overload);
                map.put("shutdownInProgress", shutdownInProgress);
                if (batteryChargePct != null) {
                    map.put("batteryChargePct", batteryChargePct);
                }
                if (batteryRuntimeSeconds != null) {
                    map.put("batteryRuntimeSeconds", batteryRuntimeSeconds);
                }
                if (loadPct != null) {
                    map.put("loadPct", loadPct);
                }
                if (inputVoltage != null) {
                    map.put("inputVoltage", inputVoltage);
                }
                if (shutdownPolicy != null) {
                    map.put("shutdownPolicy", shutdownPolicy.toMap());
                }
                if (updatedAt != null) {
                    map.put("updatedAt", updatedAt);
                }
            }
            if (checkedAt != null) {
                map.put("checkedAt", checkedAt);
            }
            if (message != null && !message.isBlank()) {
                map.put("message", message);
            }
            return map;
        }
    }

    private final Path statusPath;
    private final Clock clock;
    private final long staleThresholdSeconds;
    private volatile Supplier<UpsStatus> sandboxOverrideSupplier;

    public UpsStatusInspector() {
        this(resolveConfiguredStatusPath(), Clock.systemUTC(), DEFAULT_STALE_THRESHOLD_SECONDS);
    }

    public UpsStatusInspector(Path statusPath, Clock clock) {
        this(statusPath, clock, DEFAULT_STALE_THRESHOLD_SECONDS);
    }

    public UpsStatusInspector(Path statusPath, Clock clock, long staleThresholdSeconds) {
        if (staleThresholdSeconds <= 0L) {
            throw new IllegalArgumentException("staleThresholdSeconds must be positive");
        }
        this.statusPath = statusPath;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.staleThresholdSeconds = staleThresholdSeconds;
    }

    public static Path resolveConfiguredStatusPath() {
        String sys = System.getProperty(STATUS_PATH_SYSPROP);
        if (sys != null && !sys.isBlank()) {
            return Path.of(sys.trim());
        }
        String env = System.getenv(STATUS_PATH_ENV);
        if (env != null && !env.isBlank()) {
            return Path.of(env.trim());
        }
        return DEFAULT_STATUS_PATH;
    }

    /**
     * Registers an optional in-memory UPS telemetry override active strictly inside
     * {@code OSCAR_SANDBOX_MODE=true} for Lab S.9 power-loss drills. Completely inert
     * on operational deployments ({@link TrainingSandboxEnvironment#isSandboxMode()} == {@code false}).
     */
    public void setSandboxOverrideSupplier(Supplier<UpsStatus> supplier) {
        this.sandboxOverrideSupplier = supplier;
    }

    public UpsStatus inspect() {
        if (TrainingSandboxEnvironment.isSandboxMode()) {
            Supplier<UpsStatus> supplier = this.sandboxOverrideSupplier;
            if (supplier != null) {
                UpsStatus simulated = supplier.get();
                if (simulated != null) {
                    return simulated;
                }
            }
        }
        Instant checkedAt = clock.instant();
        if (statusPath == null) {
            return UpsStatus.unconfigured(checkedAt, staleThresholdSeconds);
        }
        try {
            if (!Files.isRegularFile(statusPath, LinkOption.NOFOLLOW_LINKS) || !Files.isReadable(statusPath)) {
                return UpsStatus.unconfigured(checkedAt, staleThresholdSeconds);
            }
            long size = Files.size(statusPath);
            if (size <= 0L || size > MAX_STATUS_FILE_BYTES) {
                return UpsStatus.unconfigured(checkedAt, staleThresholdSeconds);
            }
            byte[] raw = readBoundedNoFollow(statusPath, MAX_STATUS_FILE_BYTES);
            if (raw == null || raw.length == 0) {
                return UpsStatus.unconfigured(checkedAt, staleThresholdSeconds);
            }

            JsonElement parsed = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            if (parsed == null || !parsed.isJsonObject()) {
                return UpsStatus.unconfigured(checkedAt, staleThresholdSeconds);
            }
            return evaluateSnapshot(parsed.getAsJsonObject(), checkedAt, staleThresholdSeconds);
        } catch (Exception ignored) {
            return UpsStatus.unconfigured(checkedAt, staleThresholdSeconds);
        }
    }

    static UpsStatus evaluateSnapshot(JsonObject root, Instant checkedAt, long staleThresholdSeconds) {
        if (root == null) {
            return UpsStatus.unconfigured(checkedAt, staleThresholdSeconds);
        }
        boolean configured = getBoolean(root, "configured", false);
        if (!configured) {
            return UpsStatus.unconfigured(checkedAt, staleThresholdSeconds);
        }

        String driver = getStringOrNull(root, "driver");
        String upsName = getStringOrNull(root, "upsName");
        String model = getStringOrNull(root, "model");
        String rawStatus = getStringOrNull(root, "rawStatus");
        String rawStateField = getStringOrNull(root, "status");
        if (rawStateField == null) {
            rawStateField = getStringOrNull(root, "state");
        }

        boolean onBattery = getBoolean(root, "onBattery", false);
        boolean lowBattery = getBoolean(root, "lowBattery", false);
        boolean replaceBattery = getBoolean(root, "replaceBattery", false);
        boolean overload = getBoolean(root, "overload", false);
        boolean shutdownInProgress = getBoolean(root, "shutdownInProgress", false);

        Double batteryChargePct = getDoubleOrNull(root, "batteryChargePct");
        Long batteryRuntimeSeconds = getLongOrNull(root, "batteryRuntimeSeconds");
        Double loadPct = getDoubleOrNull(root, "loadPct");
        Double inputVoltage = getDoubleOrNull(root, "inputVoltage");

        ShutdownPolicy shutdownPolicy = parseShutdownPolicy(root.get("shutdownPolicy"));
        String updatedAt = getStringOrNull(root, "updatedAt");
        String message = getStringOrNull(root, "message");

        String status = normalizeStatus(rawStateField, rawStatus, onBattery, lowBattery, shutdownInProgress);
        if (STATUS_SHUTTING_DOWN.equals(status)) {
            shutdownInProgress = true;
        } else if (STATUS_LOW_BATTERY.equals(status)) {
            lowBattery = true;
            onBattery = true;
        } else if (STATUS_ON_BATTERY.equals(status)) {
            onBattery = true;
        }

        boolean stale;
        Long ageSeconds;
        Instant updatedInstant = parseInstantOrNull(updatedAt);
        if (updatedInstant == null) {
            stale = true;
            ageSeconds = null;
        } else {
            long rawAge = Duration.between(updatedInstant, checkedAt).getSeconds();
            ageSeconds = Math.max(0L, rawAge);
            stale = rawAge > staleThresholdSeconds;
        }

        if (stale && !STATUS_SHUTTING_DOWN.equals(status)) {
            status = STATUS_STALE;
            if (ageSeconds != null) {
                message = "UPS telemetry is stale (last update " + ageSeconds
                        + "s ago; threshold " + staleThresholdSeconds + "s)";
            } else {
                message = "UPS telemetry timestamp is missing or unparseable";
            }
        }

        return new UpsStatus(
                true,
                true,
                stale,
                staleThresholdSeconds,
                ageSeconds,
                status,
                driver,
                upsName,
                model,
                rawStatus,
                onBattery,
                lowBattery,
                replaceBattery,
                overload,
                shutdownInProgress,
                batteryChargePct,
                batteryRuntimeSeconds,
                loadPct,
                inputVoltage,
                shutdownPolicy,
                updatedAt,
                checkedAt.toString(),
                message
        );
    }

    private static String normalizeStatus(
            String rawStateField,
            String rawStatus,
            boolean onBattery,
            boolean lowBattery,
            boolean shutdownInProgress
    ) {
        if (shutdownInProgress) {
            return STATUS_SHUTTING_DOWN;
        }
        String mapped = mapStatusToken(rawStateField);
        if (STATUS_SHUTTING_DOWN.equals(mapped)) {
            return STATUS_SHUTTING_DOWN;
        }
        if (STATUS_COMMS_LOST.equals(mapped)) {
            return STATUS_COMMS_LOST;
        }
        if (lowBattery || STATUS_LOW_BATTERY.equals(mapped)) {
            return STATUS_LOW_BATTERY;
        }
        if (onBattery || STATUS_ON_BATTERY.equals(mapped)) {
            return STATUS_ON_BATTERY;
        }
        if (mapped != null) {
            return mapped;
        }
        // Fallback: infer from NUT/APC rawStatus tokens if explicit status field was omitted
        if (rawStatus != null && !rawStatus.isBlank()) {
            String upper = rawStatus.toUpperCase(Locale.ROOT);
            if (upper.contains("FSD")) {
                return STATUS_SHUTTING_DOWN;
            }
            if (upper.contains("COMMLOST") || upper.contains("NOCOMM")) {
                return STATUS_COMMS_LOST;
            }
            if (upper.contains("LB")) {
                return STATUS_LOW_BATTERY;
            }
            if (upper.contains("OB")) {
                return STATUS_ON_BATTERY;
            }
            if (upper.contains("OL")) {
                return STATUS_ONLINE;
            }
        }
        return STATUS_ONLINE;
    }

    private static String mapStatusToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        return switch (norm) {
            case "ONLINE", "OL", "OK" -> STATUS_ONLINE;
            case "ON_BATTERY", "ONBATT", "ONBATTERY", "OB" -> STATUS_ON_BATTERY;
            case "LOW_BATTERY", "LOWBATT", "LOWBATTERY", "LB" -> STATUS_LOW_BATTERY;
            case "SHUTTING_DOWN", "SHUTDOWN", "FSD" -> STATUS_SHUTTING_DOWN;
            case "COMMS_LOST", "COMMLOST", "COMM_LOST", "NOCOMM", "OFFLINE" -> STATUS_COMMS_LOST;
            case "STALE" -> STATUS_STALE;
            case "UNCONFIGURED" -> STATUS_UNCONFIGURED;
            default -> null;
        };
    }

    private static ShutdownPolicy parseShutdownPolicy(JsonElement elem) {
        if (elem == null || !elem.isJsonObject()) {
            return null;
        }
        JsonObject obj = elem.getAsJsonObject();
        boolean autoShutdownEnabled = getBoolean(obj, "autoShutdownEnabled", false);
        Integer minBatteryPct = getIntOrNull(obj, "minBatteryPct");
        Integer minRuntimeSeconds = getIntOrNull(obj, "minRuntimeSeconds");
        boolean powerOffHost = getBoolean(obj, "powerOffHost", false);
        return new ShutdownPolicy(autoShutdownEnabled, minBatteryPct, minRuntimeSeconds, powerOffHost);
    }

    private static byte[] readBoundedNoFollow(Path path, int maxBytes) throws IOException {
        try (InputStream in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(4096, maxBytes));
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) {
                    return null;
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static Instant parseInstantOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String getStringOrNull(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive()) {
            return null;
        }
        try {
            String val = el.getAsString().trim();
            return val.isEmpty() ? null : val;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean getBoolean(JsonObject obj, String key, boolean defaultValue) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return defaultValue;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive()) {
            return defaultValue;
        }
        try {
            var prim = el.getAsJsonPrimitive();
            if (prim.isBoolean()) {
                return prim.getAsBoolean();
            }
            if (prim.isString()) {
                return Boolean.parseBoolean(prim.getAsString().trim());
            }
            return defaultValue;
        } catch (Exception ignored) {
            return defaultValue;
        }
    }

    private static Double getDoubleOrNull(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive()) {
            return null;
        }
        try {
            double v = el.getAsDouble();
            return Double.isFinite(v) ? v : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Long getLongOrNull(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive()) {
            return null;
        }
        try {
            if (el.getAsJsonPrimitive().isNumber()) {
                double d = el.getAsDouble();
                if (!Double.isFinite(d)) {
                    return null;
                }
                return Math.round(d);
            }
            return Long.parseLong(el.getAsString().trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Integer getIntOrNull(JsonObject obj, String key) {
        Long val = getLongOrNull(obj, key);
        if (val == null || val < Integer.MIN_VALUE || val > Integer.MAX_VALUE) {
            return null;
        }
        return val.intValue();
    }
}
