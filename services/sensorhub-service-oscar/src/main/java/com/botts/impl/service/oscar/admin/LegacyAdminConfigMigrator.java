/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Idempotent, atomic migration utility that strips retired Vaadin 8
 * {@code org.sensorhub.ui.AdminUIConfig} / {@code org.sensorhub.ui.AdminUIModule}
 * entries from an OSCAR {@code config.json} before SensorHub's
 * {@code ModuleConfigJsonFile} attempts to load removed classes.
 *
 * <p>Preserves {@code deploymentName} onto {@code OSCARServiceConfig} when missing,
 * writes a {@code 0600} timestamped {@code .bak} copy before mutating, and exits
 * cleanly with zero modifications if the file is already Vaadin-free.</p>
 */
public final class LegacyAdminConfigMigrator {

    public static final String LEGACY_ADMIN_UI_CONFIG = "org.sensorhub.ui.AdminUIConfig";
    public static final String LEGACY_ADMIN_UI_MODULE = "org.sensorhub.ui.AdminUIModule";
    public static final String OSCAR_SERVICE_CONFIG = "com.botts.impl.service.oscar.OSCARServiceConfig";

    private static final Gson PRETTY_GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    private static final DateTimeFormatter TS_FMT =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss", java.util.Locale.ROOT).withZone(ZoneOffset.UTC);

    public record MigrationResult(
            boolean modified,
            int removedEntries,
            boolean migratedDeploymentName,
            Path backupPath
    ) {}

    private LegacyAdminConfigMigrator() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1 || args[0] == null || args[0].isBlank()) {
            System.err.println("Usage: LegacyAdminConfigMigrator <path-to-config.json>");
            System.exit(2);
            return;
        }
        Path configPath = Path.of(args[0]).toAbsolutePath().normalize();
        MigrationResult res = migrateIfNeeded(configPath, Clock.systemUTC());
        if (res.modified()) {
            System.out.printf(
                    "Migrated %s: removed %d legacy AdminUIModule entry(ies) (backup: %s)%n",
                    configPath, res.removedEntries(), res.backupPath()
            );
        }
    }

    public static MigrationResult migrateIfNeeded(Path configPath, Clock clock) throws IOException {
        if (configPath == null || !Files.exists(configPath, LinkOption.NOFOLLOW_LINKS)) {
            return new MigrationResult(false, 0, false, null);
        }
        if (Files.isSymbolicLink(configPath) || !Files.isRegularFile(configPath, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Refusing to migrate non-regular or symlinked config file: " + configPath);
        }

        String raw = Files.readString(configPath, StandardCharsets.UTF_8);
        JsonElement parsed = JsonParser.parseString(raw);
        if (parsed == null || !parsed.isJsonArray()) {
            return new MigrationResult(false, 0, false, null);
        }

        JsonArray modules = parsed.getAsJsonArray();
        JsonArray filtered = new JsonArray(modules.size());
        int removed = 0;
        String legacyDeploymentName = null;
        JsonObject oscarServiceObj = null;

        for (JsonElement elem : modules) {
            if (!elem.isJsonObject()) {
                filtered.add(elem);
                continue;
            }
            JsonObject obj = elem.getAsJsonObject();
            String objClass = getString(obj, "objClass");
            String modClass = getString(obj, "moduleClass");
            if (LEGACY_ADMIN_UI_CONFIG.equals(objClass) || LEGACY_ADMIN_UI_MODULE.equals(modClass)) {
                removed++;
                String dn = getString(obj, "deploymentName");
                if (dn != null && !dn.isBlank() && legacyDeploymentName == null) {
                    legacyDeploymentName = dn.trim();
                }
                continue;
            }
            if (OSCAR_SERVICE_CONFIG.equals(objClass)) {
                oscarServiceObj = obj;
            }
            filtered.add(obj);
        }

        if (removed == 0) {
            return new MigrationResult(false, 0, false, null);
        }

        boolean migratedDeploymentName = false;
        if (oscarServiceObj != null && legacyDeploymentName != null) {
            String currentDn = getString(oscarServiceObj, "deploymentName");
            if (currentDn == null || currentDn.isBlank()) {
                oscarServiceObj.addProperty("deploymentName", legacyDeploymentName);
                migratedDeploymentName = true;
            }
        }

        String ts = TS_FMT.format(clock != null ? clock.instant() : Clock.systemUTC().instant());
        Path parent = configPath.getParent();
        Path backupPath = parent.resolve(configPath.getFileName().toString() + ".bak." + ts);
        Files.copy(configPath, backupPath, StandardCopyOption.REPLACE_EXISTING);
        restrictOwnerOnly(backupPath);

        Path tmp = parent.resolve(configPath.getFileName().toString() + ".tmp." + ts);
        String formatted = PRETTY_GSON.toJson(filtered) + "\n";
        Files.writeString(tmp, formatted, StandardCharsets.UTF_8);
        restrictOwnerOnly(tmp);
        try {
            Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING);
        }
        restrictOwnerOnly(configPath);
        return new MigrationResult(true, removed, migratedDeploymentName, backupPath);
    }

    private static String getString(JsonObject obj, String key) {
        if (obj != null && obj.has(key) && obj.get(key).isJsonPrimitive()) {
            return obj.get(key).getAsString();
        }
        return null;
    }

    private static void restrictOwnerOnly(Path path) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystem fallback
            path.toFile().setReadable(false, false);
            path.toFile().setWritable(false, false);
            path.toFile().setReadable(true, true);
            path.toFile().setWritable(true, true);
        }
    }
}
