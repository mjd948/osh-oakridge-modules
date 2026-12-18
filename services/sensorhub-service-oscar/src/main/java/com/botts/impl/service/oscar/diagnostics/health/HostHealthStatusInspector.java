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

package com.botts.impl.service.oscar.diagnostics.health;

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
import java.util.Map;
import java.util.Objects;

/**
 * Inspects the read-only host health telemetry snapshot mounted at
 * {@code /run/oscar-host-health/status.json} (NVMe/USB SMART wear, thermal throttling,
 * NIC link speed &amp; errors, NTP offset, backup recency, and disk utilization) with
 * zero {@code docker.sock} access, {@link LinkOption#NOFOLLOW_LINKS}, a strict
 * {@code 128 KiB} byte cap, and a {@code 15 min} staleness threshold.
 */
public final class HostHealthStatusInspector {

    public static final Path DEFAULT_STATUS_PATH = Path.of("/run/oscar-host-health/status.json");
    public static final String STATUS_PATH_SYSPROP = "oscar.host.health.status.path";
    public static final String STATUS_PATH_ENV = "OSCAR_HOST_HEALTH_STATUS_FILE";

    public static final long DEFAULT_STALE_THRESHOLD_SECONDS = 900L;
    public static final int MAX_STATUS_FILE_BYTES = 128 * 1024;

    public record HostHealthStatus(
            boolean configured,
            boolean available,
            boolean stale,
            long staleThresholdSeconds,
            Long ageSeconds,
            String updatedAt,
            String checkedAt,
            String osFamily,
            String ssdModel,
            Double nvmeWearPctUsed,
            Double nvmeAvailableSparePct,
            Long nvmeMediaErrors,
            Long nvmeUnsafeShutdowns,
            Double nvmeTempCMax,
            Double nvmeProjectedEnduranceYrs,
            Double usbBackupWearPctUsed,
            Double hoursSinceVerifiedBackup,
            Boolean backupEnabled,
            Double diskUsedPct,
            Long diskUsedBytes,
            Long diskTotalBytes,
            Double cpuTempCMax,
            Long cpuThermalThrottleCount,
            Integer nicLinkSpeedMbps,
            Long nicRxTxErrors,
            Long nicRxDropped,
            Long nicCarrierChanges,
            Double ntpOffsetMs,
            Boolean ntpSynced,
            String message,
            Double inodeUsedPct,
            Long inodeUsedCount,
            Long inodeTotalCount,
            Long maxFlatDirEntries,
            String backupLastVerifiedAt,
            Boolean backupVerifyPassed,
            String backupVerifyMessage,
            String containerRuntime,
            Long wslVhdxBytes,
            Boolean wslVhdxSparse,
            Long dockerBackendRssBytes,
            Long vmmemWslBytes,
            Boolean hostWatchdogActive,
            Long wslVhdxExt4UsedBytes,
            Long wslVhdxSlackBytes,
            Boolean wslGuestRebootRequired,
            Integer wslGuestPendingSecurityUpdates,
            String wslGuestLastPatchedAt,
            Long hostBootFreeBytes,
            Double hostBootUsedPct,
            Boolean hostOsRebootRequired,
            Integer hostOsPendingSecurityUpdates,
            Integer hostOsPendingTotalUpdates,
            Integer hostOsPendingDockerUpdates,
            String hostOsLastPatchedAt,
            Integer hostOsAptCacheAgeDays,
            String hostOsLtsEolDate,
            Boolean hostOsDockerHeld,
            Boolean hostOsTpm2LuksActive
    ) {
        /** Backward-compatible 48-argument constructor (sets v4.5.17 Linux OS patch & /boot fields to null). */
        public HostHealthStatus(
                boolean configured,
                boolean available,
                boolean stale,
                long staleThresholdSeconds,
                Long ageSeconds,
                String updatedAt,
                String checkedAt,
                String osFamily,
                String ssdModel,
                Double nvmeWearPctUsed,
                Double nvmeAvailableSparePct,
                Long nvmeMediaErrors,
                Long nvmeUnsafeShutdowns,
                Double nvmeTempCMax,
                Double nvmeProjectedEnduranceYrs,
                Double usbBackupWearPctUsed,
                Double hoursSinceVerifiedBackup,
                Boolean backupEnabled,
                Double diskUsedPct,
                Long diskUsedBytes,
                Long diskTotalBytes,
                Double cpuTempCMax,
                Long cpuThermalThrottleCount,
                Integer nicLinkSpeedMbps,
                Long nicRxTxErrors,
                Long nicRxDropped,
                Long nicCarrierChanges,
                Double ntpOffsetMs,
                Boolean ntpSynced,
                String message,
                Double inodeUsedPct,
                Long inodeUsedCount,
                Long inodeTotalCount,
                Long maxFlatDirEntries,
                String backupLastVerifiedAt,
                Boolean backupVerifyPassed,
                String backupVerifyMessage,
                String containerRuntime,
                Long wslVhdxBytes,
                Boolean wslVhdxSparse,
                Long dockerBackendRssBytes,
                Long vmmemWslBytes,
                Boolean hostWatchdogActive,
                Long wslVhdxExt4UsedBytes,
                Long wslVhdxSlackBytes,
                Boolean wslGuestRebootRequired,
                Integer wslGuestPendingSecurityUpdates,
                String wslGuestLastPatchedAt
        ) {
            this(
                    configured, available, stale, staleThresholdSeconds, ageSeconds,
                    updatedAt, checkedAt, osFamily, ssdModel,
                    nvmeWearPctUsed, nvmeAvailableSparePct, nvmeMediaErrors,
                    nvmeUnsafeShutdowns, nvmeTempCMax, nvmeProjectedEnduranceYrs,
                    usbBackupWearPctUsed, hoursSinceVerifiedBackup, backupEnabled,
                    diskUsedPct, diskUsedBytes, diskTotalBytes,
                    cpuTempCMax, cpuThermalThrottleCount,
                    nicLinkSpeedMbps, nicRxTxErrors, nicRxDropped, nicCarrierChanges,
                    ntpOffsetMs, ntpSynced, message,
                    inodeUsedPct, inodeUsedCount, inodeTotalCount, maxFlatDirEntries,
                    backupLastVerifiedAt, backupVerifyPassed, backupVerifyMessage,
                    containerRuntime, wslVhdxBytes, wslVhdxSparse,
                    dockerBackendRssBytes, vmmemWslBytes, hostWatchdogActive,
                    wslVhdxExt4UsedBytes, wslVhdxSlackBytes,
                    wslGuestRebootRequired, wslGuestPendingSecurityUpdates, wslGuestLastPatchedAt,
                    null, null, null, null, null, null, null, null, null, null, null
            );
        }
        /** Backward-compatible 45-argument constructor (sets v4.4.5 WSL guest maintenance fields to null). */
        public HostHealthStatus(
                boolean configured,
                boolean available,
                boolean stale,
                long staleThresholdSeconds,
                Long ageSeconds,
                String updatedAt,
                String checkedAt,
                String osFamily,
                String ssdModel,
                Double nvmeWearPctUsed,
                Double nvmeAvailableSparePct,
                Long nvmeMediaErrors,
                Long nvmeUnsafeShutdowns,
                Double nvmeTempCMax,
                Double nvmeProjectedEnduranceYrs,
                Double usbBackupWearPctUsed,
                Double hoursSinceVerifiedBackup,
                Boolean backupEnabled,
                Double diskUsedPct,
                Long diskUsedBytes,
                Long diskTotalBytes,
                Double cpuTempCMax,
                Long cpuThermalThrottleCount,
                Integer nicLinkSpeedMbps,
                Long nicRxTxErrors,
                Long nicRxDropped,
                Long nicCarrierChanges,
                Double ntpOffsetMs,
                Boolean ntpSynced,
                String message,
                Double inodeUsedPct,
                Long inodeUsedCount,
                Long inodeTotalCount,
                Long maxFlatDirEntries,
                String backupLastVerifiedAt,
                Boolean backupVerifyPassed,
                String backupVerifyMessage,
                String containerRuntime,
                Long wslVhdxBytes,
                Boolean wslVhdxSparse,
                Long dockerBackendRssBytes,
                Long vmmemWslBytes,
                Boolean hostWatchdogActive,
                Long wslVhdxExt4UsedBytes,
                Long wslVhdxSlackBytes
        ) {
            this(
                    configured, available, stale, staleThresholdSeconds, ageSeconds,
                    updatedAt, checkedAt, osFamily, ssdModel,
                    nvmeWearPctUsed, nvmeAvailableSparePct, nvmeMediaErrors,
                    nvmeUnsafeShutdowns, nvmeTempCMax, nvmeProjectedEnduranceYrs,
                    usbBackupWearPctUsed, hoursSinceVerifiedBackup, backupEnabled,
                    diskUsedPct, diskUsedBytes, diskTotalBytes,
                    cpuTempCMax, cpuThermalThrottleCount,
                    nicLinkSpeedMbps, nicRxTxErrors, nicRxDropped, nicCarrierChanges,
                    ntpOffsetMs, ntpSynced, message,
                    inodeUsedPct, inodeUsedCount, inodeTotalCount, maxFlatDirEntries,
                    backupLastVerifiedAt, backupVerifyPassed, backupVerifyMessage,
                    containerRuntime, wslVhdxBytes, wslVhdxSparse,
                    dockerBackendRssBytes, vmmemWslBytes, hostWatchdogActive,
                    wslVhdxExt4UsedBytes, wslVhdxSlackBytes,
                    null, null, null
            );
        }

        /** Backward-compatible 43-argument constructor (sets v4.4.3+ VHDX ext4/slack and guest fields to null). */
        public HostHealthStatus(
                boolean configured,
                boolean available,
                boolean stale,
                long staleThresholdSeconds,
                Long ageSeconds,
                String updatedAt,
                String checkedAt,
                String osFamily,
                String ssdModel,
                Double nvmeWearPctUsed,
                Double nvmeAvailableSparePct,
                Long nvmeMediaErrors,
                Long nvmeUnsafeShutdowns,
                Double nvmeTempCMax,
                Double nvmeProjectedEnduranceYrs,
                Double usbBackupWearPctUsed,
                Double hoursSinceVerifiedBackup,
                Boolean backupEnabled,
                Double diskUsedPct,
                Long diskUsedBytes,
                Long diskTotalBytes,
                Double cpuTempCMax,
                Long cpuThermalThrottleCount,
                Integer nicLinkSpeedMbps,
                Long nicRxTxErrors,
                Long nicRxDropped,
                Long nicCarrierChanges,
                Double ntpOffsetMs,
                Boolean ntpSynced,
                String message,
                Double inodeUsedPct,
                Long inodeUsedCount,
                Long inodeTotalCount,
                Long maxFlatDirEntries,
                String backupLastVerifiedAt,
                Boolean backupVerifyPassed,
                String backupVerifyMessage,
                String containerRuntime,
                Long wslVhdxBytes,
                Boolean wslVhdxSparse,
                Long dockerBackendRssBytes,
                Long vmmemWslBytes,
                Boolean hostWatchdogActive
        ) {
            this(
                    configured, available, stale, staleThresholdSeconds, ageSeconds,
                    updatedAt, checkedAt, osFamily, ssdModel,
                    nvmeWearPctUsed, nvmeAvailableSparePct, nvmeMediaErrors,
                    nvmeUnsafeShutdowns, nvmeTempCMax, nvmeProjectedEnduranceYrs,
                    usbBackupWearPctUsed, hoursSinceVerifiedBackup, backupEnabled,
                    diskUsedPct, diskUsedBytes, diskTotalBytes,
                    cpuTempCMax, cpuThermalThrottleCount,
                    nicLinkSpeedMbps, nicRxTxErrors, nicRxDropped, nicCarrierChanges,
                    ntpOffsetMs, ntpSynced, message,
                    inodeUsedPct, inodeUsedCount, inodeTotalCount, maxFlatDirEntries,
                    backupLastVerifiedAt, backupVerifyPassed, backupVerifyMessage,
                    containerRuntime, wslVhdxBytes, wslVhdxSparse,
                    dockerBackendRssBytes, vmmemWslBytes, hostWatchdogActive,
                    null, null
            );
        }

        /** Backward-compatible 30-argument constructor (sets v4.4.0+ extended SCADA fields to null). */
        public HostHealthStatus(
                boolean configured,
                boolean available,
                boolean stale,
                long staleThresholdSeconds,
                Long ageSeconds,
                String updatedAt,
                String checkedAt,
                String osFamily,
                String ssdModel,
                Double nvmeWearPctUsed,
                Double nvmeAvailableSparePct,
                Long nvmeMediaErrors,
                Long nvmeUnsafeShutdowns,
                Double nvmeTempCMax,
                Double nvmeProjectedEnduranceYrs,
                Double usbBackupWearPctUsed,
                Double hoursSinceVerifiedBackup,
                Boolean backupEnabled,
                Double diskUsedPct,
                Long diskUsedBytes,
                Long diskTotalBytes,
                Double cpuTempCMax,
                Long cpuThermalThrottleCount,
                Integer nicLinkSpeedMbps,
                Long nicRxTxErrors,
                Long nicRxDropped,
                Long nicCarrierChanges,
                Double ntpOffsetMs,
                Boolean ntpSynced,
                String message
        ) {
            this(
                    configured, available, stale, staleThresholdSeconds, ageSeconds,
                    updatedAt, checkedAt, osFamily, ssdModel,
                    nvmeWearPctUsed, nvmeAvailableSparePct, nvmeMediaErrors,
                    nvmeUnsafeShutdowns, nvmeTempCMax, nvmeProjectedEnduranceYrs,
                    usbBackupWearPctUsed, hoursSinceVerifiedBackup, backupEnabled,
                    diskUsedPct, diskUsedBytes, diskTotalBytes,
                    cpuTempCMax, cpuThermalThrottleCount,
                    nicLinkSpeedMbps, nicRxTxErrors, nicRxDropped, nicCarrierChanges,
                    ntpOffsetMs, ntpSynced, message,
                    null, null, null, null, null, null, null, null, null, null, null, null, null
            );
        }

        public static HostHealthStatus unconfigured(Instant checkedAt, long staleThresholdSeconds) {
            return new HostHealthStatus(
                    false,
                    false,
                    false,
                    staleThresholdSeconds,
                    null,
                    null,
                    checkedAt.toString(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null
            );
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("configured", configured);
            map.put("available", available);
            map.put("stale", stale);
            map.put("updatedAt", updatedAt);
            map.put("checkedAt", checkedAt);
            if (ageSeconds != null) {
                map.put("ageSeconds", ageSeconds);
            }
            if (osFamily != null) {
                map.put("osFamily", osFamily);
            }
            if (ssdModel != null) {
                map.put("ssdModel", ssdModel);
            }
            map.put("nvmeWearPctUsed", nvmeWearPctUsed);
            map.put("nvmeAvailableSparePct", nvmeAvailableSparePct);
            map.put("nvmeMediaErrors", nvmeMediaErrors);
            if (nvmeUnsafeShutdowns != null) {
                map.put("nvmeUnsafeShutdowns", nvmeUnsafeShutdowns);
            }
            if (nvmeTempCMax != null) {
                map.put("nvmeTempCMax", nvmeTempCMax);
            }
            if (nvmeProjectedEnduranceYrs != null) {
                map.put("nvmeProjectedEnduranceYrs", nvmeProjectedEnduranceYrs);
            }
            map.put("usbBackupWearPctUsed", usbBackupWearPctUsed);
            map.put("hoursSinceVerifiedBackup", hoursSinceVerifiedBackup);
            if (backupEnabled != null) {
                map.put("backupEnabled", backupEnabled);
            }
            map.put("diskUsedPct", diskUsedPct);
            if (diskUsedBytes != null) {
                map.put("diskUsedBytes", diskUsedBytes);
            }
            if (diskTotalBytes != null) {
                map.put("diskTotalBytes", diskTotalBytes);
            }
            map.put("cpuTempCMax", cpuTempCMax);
            if (cpuThermalThrottleCount != null) {
                map.put("cpuThermalThrottleCount", cpuThermalThrottleCount);
            }
            map.put("nicLinkSpeedMbps", nicLinkSpeedMbps);
            if (nicRxTxErrors != null) {
                map.put("nicRxTxErrors", nicRxTxErrors);
            }
            if (nicRxDropped != null) {
                map.put("nicRxDropped", nicRxDropped);
            }
            if (nicCarrierChanges != null) {
                map.put("nicCarrierChanges", nicCarrierChanges);
            }
            map.put("ntpMaxOffsetMs", ntpOffsetMs);
            if (ntpSynced != null) {
                map.put("ntpSynced", ntpSynced);
            }
            if (message != null && !message.isBlank()) {
                map.put("message", message);
            }
            if (inodeUsedPct != null) {
                map.put("inodeUsedPct", inodeUsedPct);
            }
            if (inodeUsedCount != null) {
                map.put("inodeUsedCount", inodeUsedCount);
            }
            if (inodeTotalCount != null) {
                map.put("inodeTotalCount", inodeTotalCount);
            }
            if (maxFlatDirEntries != null) {
                map.put("maxFlatDirEntries", maxFlatDirEntries);
            }
            if (backupLastVerifiedAt != null && !backupLastVerifiedAt.isBlank()) {
                map.put("backupLastVerifiedAt", backupLastVerifiedAt);
            }
            if (backupVerifyPassed != null) {
                map.put("backupVerifyPassed", backupVerifyPassed);
            }
            if (backupVerifyMessage != null && !backupVerifyMessage.isBlank()) {
                map.put("backupVerifyMessage", backupVerifyMessage);
            }
            if (containerRuntime != null && !containerRuntime.isBlank()) {
                map.put("containerRuntime", containerRuntime);
            }
            if (wslVhdxBytes != null) {
                map.put("wslVhdxBytes", wslVhdxBytes);
            }
            if (wslVhdxSparse != null) {
                map.put("wslVhdxSparse", wslVhdxSparse);
            }
            if (wslVhdxExt4UsedBytes != null) {
                map.put("wslVhdxExt4UsedBytes", wslVhdxExt4UsedBytes);
            }
            if (wslVhdxSlackBytes != null) {
                map.put("wslVhdxSlackBytes", wslVhdxSlackBytes);
            }
            if (dockerBackendRssBytes != null) {
                map.put("dockerBackendRssBytes", dockerBackendRssBytes);
            }
            if (vmmemWslBytes != null) {
                map.put("vmmemWslBytes", vmmemWslBytes);
            }
            if (hostWatchdogActive != null) {
                map.put("hostWatchdogActive", hostWatchdogActive);
            }
            if (wslGuestRebootRequired != null) {
                map.put("wslGuestRebootRequired", wslGuestRebootRequired);
            }
            if (wslGuestPendingSecurityUpdates != null) {
                map.put("wslGuestPendingSecurityUpdates", wslGuestPendingSecurityUpdates);
            }
            if (wslGuestLastPatchedAt != null && !wslGuestLastPatchedAt.isBlank()) {
                map.put("wslGuestLastPatchedAt", wslGuestLastPatchedAt);
            }
            if (hostBootFreeBytes != null) {
                map.put("hostBootFreeBytes", hostBootFreeBytes);
            }
            if (hostBootUsedPct != null) {
                map.put("hostBootUsedPct", hostBootUsedPct);
            }
            if (hostOsRebootRequired != null) {
                map.put("hostOsRebootRequired", hostOsRebootRequired);
            }
            if (hostOsPendingSecurityUpdates != null) {
                map.put("hostOsPendingSecurityUpdates", hostOsPendingSecurityUpdates);
            }
            if (hostOsPendingTotalUpdates != null) {
                map.put("hostOsPendingTotalUpdates", hostOsPendingTotalUpdates);
            }
            if (hostOsPendingDockerUpdates != null) {
                map.put("hostOsPendingDockerUpdates", hostOsPendingDockerUpdates);
            }
            if (hostOsLastPatchedAt != null && !hostOsLastPatchedAt.isBlank()) {
                map.put("hostOsLastPatchedAt", hostOsLastPatchedAt);
            }
            if (hostOsAptCacheAgeDays != null) {
                map.put("hostOsAptCacheAgeDays", hostOsAptCacheAgeDays);
            }
            if (hostOsLtsEolDate != null && !hostOsLtsEolDate.isBlank()) {
                map.put("hostOsLtsEolDate", hostOsLtsEolDate);
            }
            if (hostOsDockerHeld != null) {
                map.put("hostOsDockerHeld", hostOsDockerHeld);
            }
            if (hostOsTpm2LuksActive != null) {
                map.put("hostOsTpm2LuksActive", hostOsTpm2LuksActive);
            }
            return map;
        }
    }

    private final Path statusPath;
    private final Clock clock;
    private final long staleThresholdSeconds;

    public HostHealthStatusInspector() {
        this(resolveConfiguredStatusPath(null), Clock.systemUTC(), DEFAULT_STALE_THRESHOLD_SECONDS);
    }

    public HostHealthStatusInspector(Path statusPath, Clock clock) {
        this(statusPath, clock, DEFAULT_STALE_THRESHOLD_SECONDS);
    }

    public HostHealthStatusInspector(Path statusPath, Clock clock, long staleThresholdSeconds) {
        if (staleThresholdSeconds <= 0L) {
            throw new IllegalArgumentException("staleThresholdSeconds must be positive");
        }
        this.statusPath = statusPath;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.staleThresholdSeconds = staleThresholdSeconds;
    }

    public static Path resolveConfiguredStatusPath(String configOverridePath) {
        if (configOverridePath != null && !configOverridePath.isBlank()) {
            return Path.of(configOverridePath.trim());
        }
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

    public HostHealthStatus inspect() {
        Instant checkedAt = clock.instant();
        if (statusPath == null) {
            return HostHealthStatus.unconfigured(checkedAt, staleThresholdSeconds);
        }
        try {
            if (Files.isSymbolicLink(statusPath)
                    || !Files.isRegularFile(statusPath, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isReadable(statusPath)) {
                return HostHealthStatus.unconfigured(checkedAt, staleThresholdSeconds);
            }
            long size = Files.size(statusPath);
            if (size <= 0L || size > MAX_STATUS_FILE_BYTES) {
                return HostHealthStatus.unconfigured(checkedAt, staleThresholdSeconds);
            }
            byte[] raw = readBoundedNoFollow(statusPath, MAX_STATUS_FILE_BYTES);
            if (raw == null || raw.length == 0) {
                return HostHealthStatus.unconfigured(checkedAt, staleThresholdSeconds);
            }
            JsonElement parsed = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            if (parsed == null || !parsed.isJsonObject()) {
                return HostHealthStatus.unconfigured(checkedAt, staleThresholdSeconds);
            }
            return evaluateSnapshot(parsed.getAsJsonObject(), checkedAt, staleThresholdSeconds);
        } catch (Exception ignored) {
            return HostHealthStatus.unconfigured(checkedAt, staleThresholdSeconds);
        }
    }

    /**
     * Reads optional non-secret extended host hardware/runtime metadata published by
     * {@code oscar-host-health.{sh,ps1}} in the same bounded {@code status.json} file
     * (zero {@code docker.sock}, {@code NOFOLLOW_LINKS}, {@code <= 128 KiB}).
     */
    public Map<String, Object> inspectExtendedHostMetadata() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (statusPath == null) {
            return out;
        }
        try {
            if (Files.isSymbolicLink(statusPath)
                    || !Files.isRegularFile(statusPath, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isReadable(statusPath)) {
                return out;
            }
            long size = Files.size(statusPath);
            if (size <= 0L || size > MAX_STATUS_FILE_BYTES) {
                return out;
            }
            byte[] raw = readBoundedNoFollow(statusPath, MAX_STATUS_FILE_BYTES);
            if (raw == null || raw.length == 0) {
                return out;
            }
            JsonElement parsed = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            if (parsed == null || !parsed.isJsonObject()) {
                return out;
            }
            JsonObject root = parsed.getAsJsonObject();
            putIfPresent(out, "hostOsPrettyName", getStringOrNull(root, "hostOsPrettyName"));
            putIfPresent(out, "hostArchitecture", getStringOrNull(root, "hostArchitecture"));
            putIfPresent(out, "hostCpuModel", getStringOrNull(root, "hostCpuModel"));
            putIfPresent(out, "hostCpuCores", getIntOrNull(root, "hostCpuCores"));
            putIfPresent(out, "hostMemoryTotalBytes", getLongOrNull(root, "hostMemoryTotalBytes"));
            putIfPresent(out, "hostShmBytes", getLongOrNull(root, "hostShmBytes"));
            putIfPresent(out, "usbBackupTargetLabel", getStringOrNull(root, "usbBackupTargetLabel"));
            putIfPresent(out, "usbBackupMode", getStringOrNull(root, "usbBackupMode"));
            if (root.has("containerImageTags") && root.get("containerImageTags").isJsonObject()) {
                Map<String, String> tags = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("containerImageTags").entrySet()) {
                    if (e.getValue() != null && e.getValue().isJsonPrimitive()) {
                        String v = e.getValue().getAsString().trim();
                        if (!v.isEmpty()) {
                            tags.put(e.getKey(), v);
                        }
                    }
                }
                if (!tags.isEmpty()) {
                    out.put("containerImageTags", tags);
                }
            }
        } catch (Exception ignored) {
            // Best-effort read-only host metadata
        }
        return out;
    }

    private static void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    static HostHealthStatus evaluateSnapshot(JsonObject root, Instant checkedAt, long staleThresholdSeconds) {
        if (root == null) {
            return HostHealthStatus.unconfigured(checkedAt, staleThresholdSeconds);
        }
        if (root.has("configured") && !getBoolean(root, "configured", true)) {
            return HostHealthStatus.unconfigured(checkedAt, staleThresholdSeconds);
        }

        String updatedAt = getStringOrNull(root, "updatedAt");
        boolean stale;
        Long ageSeconds;
        String message = null;
        Instant updatedInstant = parseInstantOrNull(updatedAt);
        if (updatedInstant == null) {
            stale = true;
            ageSeconds = null;
            message = "Host health telemetry timestamp is missing or unparseable";
        } else {
            long rawAge = Duration.between(updatedInstant, checkedAt).getSeconds();
            ageSeconds = Math.max(0L, rawAge);
            stale = rawAge > staleThresholdSeconds;
            if (stale) {
                message = "Host health telemetry is stale (last update " + ageSeconds
                        + "s ago; threshold " + staleThresholdSeconds + "s)";
            }
        }

        Long wslVhdxBytes = getLongOrNull(root, "wslVhdxBytes");
        Long wslVhdxExt4UsedBytes = getLongOrNull(root, "wslVhdxExt4UsedBytes");
        Long wslVhdxSlackBytes = getLongOrNull(root, "wslVhdxSlackBytes");
        if (wslVhdxSlackBytes == null && wslVhdxBytes != null && wslVhdxExt4UsedBytes != null) {
            wslVhdxSlackBytes = Math.max(0L, wslVhdxBytes - wslVhdxExt4UsedBytes);
        }
        Boolean wslGuestRebootRequired = getBooleanOrNull(root, "wslGuestRebootRequired");
        Integer rawGuestPendingSec = getIntOrNull(root, "wslGuestPendingSecurityUpdates");
        Integer wslGuestPendingSecurityUpdates = (rawGuestPendingSec != null && rawGuestPendingSec >= 0)
                ? rawGuestPendingSec
                : null;
        String wslGuestLastPatchedAt = getStringOrNull(root, "wslGuestLastPatchedAt");
        Long hostBootFreeBytes = getLongOrNull(root, "hostBootFreeBytes");
        Double hostBootUsedPct = getDoubleOrNull(root, "hostBootUsedPct");
        Boolean hostOsRebootRequired = getBooleanOrNull(root, "hostOsRebootRequired");
        Integer rawHostSec = getIntOrNull(root, "hostOsPendingSecurityUpdates");
        Integer hostOsPendingSecurityUpdates = (rawHostSec != null && rawHostSec >= 0) ? rawHostSec : null;
        Integer rawHostTotal = getIntOrNull(root, "hostOsPendingTotalUpdates");
        Integer hostOsPendingTotalUpdates = (rawHostTotal != null && rawHostTotal >= 0) ? rawHostTotal : null;
        Integer rawHostDocker = getIntOrNull(root, "hostOsPendingDockerUpdates");
        Integer hostOsPendingDockerUpdates = (rawHostDocker != null && rawHostDocker >= 0) ? rawHostDocker : null;
        String hostOsLastPatchedAt = getStringOrNull(root, "hostOsLastPatchedAt");
        Integer rawCacheAge = getIntOrNull(root, "hostOsAptCacheAgeDays");
        Integer hostOsAptCacheAgeDays = (rawCacheAge != null && rawCacheAge >= 0) ? rawCacheAge : null;
        String hostOsLtsEolDate = getStringOrNull(root, "hostOsLtsEolDate");
        Boolean hostOsDockerHeld = getBooleanOrNull(root, "hostOsDockerHeld");
        Boolean hostOsTpm2LuksActive = getBooleanOrNull(root, "hostOsTpm2LuksActive");

        return new HostHealthStatus(
                true,
                true,
                stale,
                staleThresholdSeconds,
                ageSeconds,
                updatedAt,
                checkedAt.toString(),
                getStringOrNull(root, "osFamily"),
                getStringOrNull(root, "ssdModel"),
                getDoubleOrNull(root, "nvmeWearPctUsed"),
                getDoubleOrNull(root, "nvmeAvailableSparePct"),
                getLongOrNull(root, "nvmeMediaErrors"),
                getLongOrNull(root, "nvmeUnsafeShutdowns"),
                getDoubleOrNull(root, "nvmeTempCMax"),
                getDoubleOrNull(root, "nvmeProjectedEnduranceYrs"),
                getDoubleOrNull(root, "usbBackupWearPctUsed"),
                getDoubleOrNull(root, "hoursSinceVerifiedBackup"),
                getBooleanOrNull(root, "backupEnabled"),
                getDoubleOrNull(root, "diskUsedPct"),
                getLongOrNull(root, "diskUsedBytes"),
                getLongOrNull(root, "diskTotalBytes"),
                getDoubleOrNull(root, "cpuTempCMax"),
                getLongOrNull(root, "cpuThermalThrottleCount"),
                getIntOrNull(root, "nicLinkSpeedMbps"),
                getLongOrNull(root, "nicRxTxErrors"),
                getLongOrNull(root, "nicRxDropped"),
                getLongOrNull(root, "nicCarrierChanges"),
                getDoubleOrNull(root, "ntpOffsetMs"),
                getBooleanOrNull(root, "ntpSynced"),
                message,
                getDoubleOrNull(root, "inodeUsedPct"),
                getLongOrNull(root, "inodeUsedCount"),
                getLongOrNull(root, "inodeTotalCount"),
                getLongOrNull(root, "maxFlatDirEntries"),
                getStringOrNull(root, "backupLastVerifiedAt"),
                getBooleanOrNull(root, "backupVerifyPassed"),
                getStringOrNull(root, "backupVerifyMessage"),
                getStringOrNull(root, "containerRuntime"),
                wslVhdxBytes,
                getBooleanOrNull(root, "wslVhdxSparse"),
                getLongOrNull(root, "dockerBackendRssBytes"),
                getLongOrNull(root, "vmmemWslBytes"),
                getBooleanOrNull(root, "hostWatchdogActive"),
                wslVhdxExt4UsedBytes,
                wslVhdxSlackBytes,
                wslGuestRebootRequired,
                wslGuestPendingSecurityUpdates,
                wslGuestLastPatchedAt,
                hostBootFreeBytes,
                hostBootUsedPct,
                hostOsRebootRequired,
                hostOsPendingSecurityUpdates,
                hostOsPendingTotalUpdates,
                hostOsPendingDockerUpdates,
                hostOsLastPatchedAt,
                hostOsAptCacheAgeDays,
                hostOsLtsEolDate,
                hostOsDockerHeld,
                hostOsTpm2LuksActive
        );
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
        Boolean b = getBooleanOrNull(obj, key);
        return b != null ? b : defaultValue;
    }

    private static Boolean getBooleanOrNull(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive()) {
            return null;
        }
        try {
            var prim = el.getAsJsonPrimitive();
            if (prim.isBoolean()) {
                return prim.getAsBoolean();
            }
            if (prim.isString()) {
                return Boolean.parseBoolean(prim.getAsString().trim());
            }
            return null;
        } catch (Exception ignored) {
            return null;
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
