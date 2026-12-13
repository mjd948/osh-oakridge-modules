/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin.siteref;

import java.util.List;
import java.util.Map;

/**
 * Strongly typed 4-level schema for OSCAR's built-in Zero-Secret Site
 * Architecture &amp; Network Reference document (JSON &amp; printable HTML/SVG).
 */
public final class SiteReferenceModels {

    public static final int SCHEMA_VERSION = 1;

    private SiteReferenceModels() {
    }

    public record SiteReferenceDocument(
            int schemaVersion,
            String generatedAt,
            String lang,
            String dir,
            String collectionMode,
            Level1Overview level1Overview,
            List<OperationalViewGroup> level2OperationalViews,
            Level3DeviceInventory level3DeviceInventory,
            Level4Infrastructure level4Infrastructure,
            RedactionVerification redactionVerification
    ) {
    }

    // ---- Level 1: Executive Overview ----

    public record Level1Overview(
            String siteName,
            String nodeId,
            String deploymentName,
            String oscarVersion,
            String deploymentMode,
            String deploymentModeDetail,
            AssetCounts assetCounts,
            HealthPosture healthPosture,
            String topologySvg
    ) {
    }

    public record AssetCounts(
            int lanes,
            int operationalViews,
            int rpms,
            int cameras,
            int webRelaysEnabled,
            int webRelaysTotal,
            int ocrEnabledLanes,
            int mobileDetectors,
            int cargoUffShares,
            int genericModules,
            int totalModules,
            int accountsTotal,
            Map<String, Integer> accountsByRole
    ) {
    }

    public record HealthPosture(
            String overallStatus,
            int modulesRunning,
            int modulesWithErrors,
            String hostStatus,
            String storageStatus,
            String upsStatus,
            String tlsStatus,
            Long tlsDaysRemaining,
            String backupStatus
    ) {
    }

    // ---- Level 2: Operational Views / Gates & Lanes ----

    public record OperationalViewGroup(
            String viewKey,
            int laneCount,
            int rpmCount,
            int cameraCount,
            int webRelayEnabledCount,
            int ocrEnabledCount,
            int onlineCount,
            int faultCount,
            List<LaneOperationalRow> lanes
    ) {
    }

    public record LaneOperationalRow(
            String laneId,
            String laneName,
            String uniqueID,
            String rpmType,
            String rpmEndpoint,
            int cameraCount,
            String cameraSummary,
            boolean webRelayEnabled,
            String webRelayMode,
            Boolean webRelayReachable,
            boolean ocrEnabled,
            boolean emlEnabled,
            String state,
            String operationalHealth
    ) {
    }

    // ---- Level 3: Detailed Network, Sensor & Peripheral Inventory ----

    public record Level3DeviceInventory(
            List<RpmDeviceEntry> rpms,
            List<CameraDeviceEntry> cameras,
            List<WebRelayDeviceEntry> webRelays,
            List<MobileSecondaryEntry> mobileAndSecondary,
            List<CargoUffShareEntry> cargoUffShares,
            List<GenericModuleEntry> genericSensorsAndModules
    ) {
    }

    public record RpmDeviceEntry(
            String moduleId,
            String laneId,
            String laneName,
            List<String> operationalViews,
            String driver,
            String model,
            String host,
            Integer port,
            String protocol,
            boolean emlEnabled,
            boolean enabled,
            boolean autoStart,
            String state,
            String liveStatus,
            String lastError
    ) {
    }

    public record CameraDeviceEntry(
            String cameraId,
            String cameraName,
            String parentLaneId,
            String parentLaneName,
            List<String> operationalViews,
            String driver,
            String cameraType,
            String host,
            Integer port,
            String sanitizedStreamUrl,
            String lowBitrateStreamUrl,
            boolean authConfigured,
            String mediaMtxRelayPath,
            boolean ocrAttached,
            String liveCodec,
            String liveResolution,
            Double liveFps,
            String state,
            String streamingHealth
    ) {
    }

    public record WebRelayDeviceEntry(
            String laneId,
            String laneName,
            List<String> operationalViews,
            boolean enabled,
            String mode,
            String primaryHost,
            int primaryPort,
            boolean ancillaryEnabled,
            String ancillaryHost,
            int ancillaryPort,
            String channelMap,
            String failSafeMode,
            boolean authConfigured,
            Boolean primaryReachable,
            Long primaryLatencyMs,
            Boolean ancillaryReachable
    ) {
    }

    public record MobileSecondaryEntry(
            String moduleId,
            String name,
            String category,
            String driver,
            String model,
            String host,
            Integer port,
            String sanitizedEndpoint,
            boolean gpsLocationEnabled,
            List<String> operationalViews,
            String state,
            String lastError
    ) {
    }

    public record CargoUffShareEntry(
            boolean enabled,
            String sourceType,
            String protocol,
            String sanitizedHost,
            String sanitizedSharePath,
            String subPath,
            boolean authConfigured,
            int correlationWindowMinutes,
            boolean allowFuzzyOcrMatch,
            String indexHealth,
            Integer indexedFileCount
    ) {
    }

    public record GenericModuleEntry(
            String moduleId,
            String name,
            String category,
            String moduleClass,
            String configClass,
            boolean enabled,
            boolean autoStart,
            String state,
            String lastError,
            List<String> sanitizedEndpoints
    ) {
    }

    // ---- Level 4: Infrastructure, Storage, Port Boundary & Quick Reference ----

    public record Level4Infrastructure(
            HostEnvironment host,
            StorageAndProtection storage,
            List<PortBoundaryEntry> portBoundaryMatrix,
            List<AccountRoleEntry> accounts,
            Map<String, Integer> accountsByRole,
            QuickReference quickReference
    ) {
    }

    public record HostEnvironment(
            String osPrettyName,
            String architecture,
            String runtimeMode,
            String cpuModel,
            Integer cpuCores,
            Long memoryTotalBytes,
            Long shmBytes,
            String hostHealthStatus,
            Boolean hostHealthFresh,
            Map<String, String> containerImageTags
    ) {
    }

    public record StorageAndProtection(
            String databaseEngine,
            String storageMode,
            Integer hotRetentionDays,
            Integer parquetPrimaryDelayMinutes,
            Integer videoRetentionDays,
            Boolean frameRetentionEnabled,
            Integer frameRetentionCount,
            Integer secondaryFrameRetentionDays,
            Integer storagePressureTriggerPct,
            Integer storagePressureTargetPct,
            Map<String, FilesystemUsage> filesystems,
            String usbBackupStatus,
            String usbBackupTargetLabel,
            String usbBackupMode,
            String upsStatus,
            String upsModel,
            Double upsBatteryPct,
            String tlsStatus,
            Long tlsDaysRemaining,
            Boolean tlsSelfSigned
    ) {
    }

    public record FilesystemUsage(
            String path,
            boolean exists,
            Long totalBytes,
            Long usableBytes,
            Double usedPercent
    ) {
    }

    public record PortBoundaryEntry(
            String service,
            int port,
            String protocol,
            String direction,
            String networkBoundary,
            String purpose
    ) {
    }

    public record AccountRoleEntry(
            String username,
            String displayName,
            List<String> roles,
            String accountType
    ) {
    }

    public record QuickReference(
            String viewerUrl,
            String adminUrl,
            String healthUrl,
            String usersUrl,
            String cliStatusCommand,
            String cliSiteReferenceCommand,
            String cliSupportBundleCommand,
            String cliBackupCommand
    ) {
    }

    public record RedactionVerification(
            boolean applied,
            int totalRedactions,
            int leakedSecretPatternsDetected,
            boolean verifiedZeroSecrets
    ) {
    }
}
