package com.botts.impl.service.oscar.spreadsheet;

import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.retention.StoragePressureRetentionConfig;
import com.botts.impl.service.oscar.video.VideoRetentionConfig;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.config.*;
import org.sensorhub.api.sensor.PositionConfig;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class SpreadsheetParser {

    public static final int MAX_CSV_BYTES = 16 * 1024 * 1024;
    public static final int MAX_LANES = 500;
    public static final int MAX_CAMERAS_PER_LANE = 32;
    public static final int MAX_WEBRELAY_DIRECTIVES = 10_000;
    public static final int MAX_LINE_LENGTH = 32_768;

    public static class RetentionPolicyConfig {
        public int timeToRetentionDays = 0;
        public int videoQueryPeriodMinutes = 1;
        public int maximumCatchUpHours = 6;
        public int lateArrivalOverlapHours = 24;
        public int lateArrivalScanPeriodMinutes = 360;
        public int lateArrivalCatchUpHours = 2;
        public int reconciliationCatchUpHours = 24;
        public int reconciliationPeriodHours = 24;
        public int occupancyStreamRefreshMinutes = 15;
        public int maintenanceWorkLimit = 200;
        public int metadataReclamationWorkLimit = 200;
        public boolean enableFrameRetention = true;
        public int frameRetentionCount = 5;
        public int jpegQuality = 85;
        public int sourceRollbackGraceHours = 24;
        public boolean enableSecondaryFramePruning = true;
        public int secondaryFrameRetentionDays = 30;

        public int storagePressureTriggerUsagePercent = 85;
        public int storagePressureTargetUsagePercent = 80;
        public int storagePressureCheckPeriodMinutes = 1;
        public int storagePressureMinimumObjectAgeMinutes = 10;
        public int storagePressureMaximumMediaSetsPerCycle = 200;
        public String storagePressureStoragePath = "files";
        public int storagePressureOcrCropRetentionDays = 365;

        public boolean delegateObservationLifecycleToDatabase = true;
        public int dailyFilePurgeWorkLimit = 50;
        public int connectionStatusRetentionHours = 1;

        public String dailyFileObservationMode = "LATEST";
        public int sealedJournalRetentionDays = 30;
        public boolean requireBackupBeforeSealedJournalDeletion = false;

        public boolean archiveEnabled = true;
        public String archiveStorageMode = "PARQUET_PRIMARY";
        public int archiveHotRetentionDays = 2;
        public int archiveParquetPrimaryDelayMinutes = 5;
        public int archiveImmutableStageWindowMinutes = 30;
        public int archiveMaximumFutureSkewMinutes = 5;
        public int archiveParquetPrimaryIntervalMinutes = 1;
        public int archiveMaximumStagePartitionsPerCycle = 8;
        public int archiveIntervalMinutes = 60;
        public int archiveMaximumGenerationsPerCycle = 2;
        public int archiveMaximumVerificationsPerCycle = 2;
        public int archiveMaximumDeletionsPerCycle = 2;
        public int archiveMaximumCycleMinutes = 15;
        public int archiveRollbackGraceDays = 3;
        public boolean archiveDeleteHotAfterArchive = true;

        public void applyRow(Map<String, String> row) {
            if (row == null)
                return;
            for (var entry : row.entrySet()) {
                applyKeyValue(entry.getKey(), entry.getValue());
            }
        }

        public void applyKeyValue(String key, String rawValue) {
            if (key == null || rawValue == null || rawValue.isBlank())
                return;
            String value = rawValue.trim();
            switch (key.trim()) {
                case SchemaV1.TIME_TO_RETENTION_DAYS, "timeToRetention" ->
                        timeToRetentionDays = Integer.parseInt(value);
                case SchemaV1.VIDEO_QUERY_PERIOD_MINUTES, "videoQueryPeriod" ->
                        videoQueryPeriodMinutes = Integer.parseInt(value);
                case SchemaV1.MAXIMUM_CATCH_UP_HOURS, "maximumCatchUpHours" ->
                        maximumCatchUpHours = Integer.parseInt(value);
                case SchemaV1.LATE_ARRIVAL_OVERLAP_HOURS, "lateArrivalOverlapHours" ->
                        lateArrivalOverlapHours = Integer.parseInt(value);
                case SchemaV1.LATE_ARRIVAL_SCAN_PERIOD_MINUTES, "lateArrivalScanPeriodMinutes" ->
                        lateArrivalScanPeriodMinutes = Integer.parseInt(value);
                case SchemaV1.LATE_ARRIVAL_CATCH_UP_HOURS, "lateArrivalCatchUpHours" ->
                        lateArrivalCatchUpHours = Integer.parseInt(value);
                case SchemaV1.RECONCILIATION_CATCH_UP_HOURS, "reconciliationCatchUpHours" ->
                        reconciliationCatchUpHours = Integer.parseInt(value);
                case SchemaV1.RECONCILIATION_PERIOD_HOURS, "reconciliationPeriodHours" ->
                        reconciliationPeriodHours = Integer.parseInt(value);
                case SchemaV1.OCCUPANCY_STREAM_REFRESH_MINUTES, "occupancyStreamRefreshMinutes" ->
                        occupancyStreamRefreshMinutes = Integer.parseInt(value);
                case SchemaV1.MAINTENANCE_WORK_LIMIT, "maintenanceWorkLimit" ->
                        maintenanceWorkLimit = Integer.parseInt(value);
                case SchemaV1.METADATA_RECLAMATION_WORK_LIMIT, "metadataReclamationWorkLimit" ->
                        metadataReclamationWorkLimit = Integer.parseInt(value);
                case SchemaV1.ENABLE_FRAME_RETENTION, "enableFrameRetention" ->
                        enableFrameRetention = Boolean.parseBoolean(value);
                case SchemaV1.FRAME_RETENTION_COUNT, "frameRetentionCount" ->
                        frameRetentionCount = Integer.parseInt(value);
                case SchemaV1.JPEG_QUALITY, "jpegQuality" ->
                        jpegQuality = Integer.parseInt(value);
                case SchemaV1.SOURCE_ROLLBACK_GRACE_HOURS, "sourceRollbackGraceHours" ->
                        sourceRollbackGraceHours = Integer.parseInt(value);
                case SchemaV1.ENABLE_SECONDARY_FRAME_PRUNING, "enableSecondaryFramePruning" ->
                        enableSecondaryFramePruning = Boolean.parseBoolean(value);
                case SchemaV1.SECONDARY_FRAME_RETENTION_DAYS, "secondaryFrameRetentionDays" ->
                        secondaryFrameRetentionDays = Integer.parseInt(value);
                case SchemaV1.STORAGE_PRESSURE_TRIGGER_USAGE_PERCENT, "triggerUsagePercent" ->
                        storagePressureTriggerUsagePercent = Integer.parseInt(value);
                case SchemaV1.STORAGE_PRESSURE_TARGET_USAGE_PERCENT, "targetUsagePercent" ->
                        storagePressureTargetUsagePercent = Integer.parseInt(value);
                case SchemaV1.STORAGE_PRESSURE_CHECK_PERIOD_MINUTES, "checkPeriodMinutes" ->
                        storagePressureCheckPeriodMinutes = Integer.parseInt(value);
                case SchemaV1.STORAGE_PRESSURE_MINIMUM_OBJECT_AGE_MINUTES, "minimumObjectAgeMinutes" ->
                        storagePressureMinimumObjectAgeMinutes = Integer.parseInt(value);
                case SchemaV1.STORAGE_PRESSURE_MAXIMUM_MEDIA_SETS_PER_CYCLE, "maximumMediaSetsPerCycle" ->
                        storagePressureMaximumMediaSetsPerCycle = Integer.parseInt(value);
                case SchemaV1.STORAGE_PRESSURE_STORAGE_PATH, "storagePath" ->
                        storagePressureStoragePath = value;
                case "ocrCropRetentionDays" ->
                        storagePressureOcrCropRetentionDays = Integer.parseInt(value);
                case SchemaV1.DELEGATE_OBSERVATION_LIFECYCLE_TO_DATABASE, "delegateObservationLifecycleToDatabase" ->
                        delegateObservationLifecycleToDatabase = Boolean.parseBoolean(value);
                case SchemaV1.DAILY_FILE_PURGE_WORK_LIMIT, "dailyFilePurgeWorkLimit" ->
                        dailyFilePurgeWorkLimit = Integer.parseInt(value);
                case SchemaV1.CONNECTION_STATUS_RETENTION_HOURS, "connectionStatusRetentionHours" ->
                        connectionStatusRetentionHours = Integer.parseInt(value);
                case SchemaV1.DAILY_FILE_OBSERVATION_MODE, "dailyFileObservationMode" ->
                        dailyFileObservationMode = value;
                case SchemaV1.SEALED_JOURNAL_RETENTION_DAYS, "sealedJournalRetentionDays" ->
                        sealedJournalRetentionDays = Integer.parseInt(value);
                case SchemaV1.REQUIRE_BACKUP_BEFORE_SEALED_JOURNAL_DELETION, "requireBackupBeforeSealedJournalDeletion" ->
                        requireBackupBeforeSealedJournalDeletion = Boolean.parseBoolean(value);
                case SchemaV1.ARCHIVE_ENABLED, "archiveEnabled" ->
                        archiveEnabled = Boolean.parseBoolean(value);
                case SchemaV1.ARCHIVE_STORAGE_MODE, "archiveStorageMode" ->
                        archiveStorageMode = value;
                case SchemaV1.ARCHIVE_HOT_RETENTION_DAYS, "hotRetentionDays" ->
                        archiveHotRetentionDays = Integer.parseInt(value);
                case SchemaV1.ARCHIVE_PARQUET_PRIMARY_DELAY_MINUTES, "parquetPrimaryArchiveDelayMinutes" ->
                        archiveParquetPrimaryDelayMinutes = Integer.parseInt(value);
                case SchemaV1.ARCHIVE_IMMUTABLE_STAGE_WINDOW_MINUTES, "immutableStageWindowMinutes" ->
                        archiveImmutableStageWindowMinutes = Integer.parseInt(value);
                case SchemaV1.ARCHIVE_MAXIMUM_FUTURE_SKEW_MINUTES, "maximumFuturePhenomenonSkewMinutes" ->
                        archiveMaximumFutureSkewMinutes = Integer.parseInt(value);
                case SchemaV1.ARCHIVE_PARQUET_PRIMARY_INTERVAL_MINUTES, "parquetPrimaryIntervalMinutes" ->
                        archiveParquetPrimaryIntervalMinutes = Integer.parseInt(value);
                case SchemaV1.ARCHIVE_MAXIMUM_STAGE_PARTITIONS_PER_CYCLE, "maximumStagePartitionsPerCycle" ->
                        archiveMaximumStagePartitionsPerCycle = Integer.parseInt(value);
                case SchemaV1.ARCHIVE_INTERVAL_MINUTES, "intervalMinutes" ->
                        archiveIntervalMinutes = Integer.parseInt(value);
                case SchemaV1.ARCHIVE_MAXIMUM_GENERATIONS_PER_CYCLE, "maximumGenerationsPerCycle" ->
                        archiveMaximumGenerationsPerCycle = Integer.parseInt(value);
                case SchemaV1.ARCHIVE_MAXIMUM_VERIFICATIONS_PER_CYCLE, "maximumVerificationsPerCycle" ->
                        archiveMaximumVerificationsPerCycle = Integer.parseInt(value);
                case SchemaV1.ARCHIVE_MAXIMUM_DELETIONS_PER_CYCLE, "maximumDeletionsPerCycle" ->
                        archiveMaximumDeletionsPerCycle = Integer.parseInt(value);
                case SchemaV1.ARCHIVE_MAXIMUM_CYCLE_MINUTES, "maximumCycleMinutes" ->
                        archiveMaximumCycleMinutes = Integer.parseInt(value);
                case SchemaV1.ARCHIVE_ROLLBACK_GRACE_DAYS, "rollbackGraceDays" ->
                        archiveRollbackGraceDays = Integer.parseInt(value);
                case SchemaV1.ARCHIVE_DELETE_HOT_AFTER_ARCHIVE, "deleteHotAfterArchive" ->
                        archiveDeleteHotAfterArchive = Boolean.parseBoolean(value);
                default -> {
                    // Non-retention column
                }
            }
        }

        public void applyToOscarConfig(OSCARServiceConfig oscarConfig) {
            if (oscarConfig == null)
                return;
            if (oscarConfig.videoRetentionConfig == null)
                oscarConfig.videoRetentionConfig = new VideoRetentionConfig();
            oscarConfig.videoRetentionConfig.timeToRetention = timeToRetentionDays;
            oscarConfig.videoRetentionConfig.videoQueryPeriod = videoQueryPeriodMinutes;
            oscarConfig.videoRetentionConfig.maximumCatchUpHours = maximumCatchUpHours;
            oscarConfig.videoRetentionConfig.lateArrivalOverlapHours = lateArrivalOverlapHours;
            oscarConfig.videoRetentionConfig.lateArrivalScanPeriodMinutes = lateArrivalScanPeriodMinutes;
            oscarConfig.videoRetentionConfig.lateArrivalCatchUpHours = lateArrivalCatchUpHours;
            oscarConfig.videoRetentionConfig.reconciliationCatchUpHours = reconciliationCatchUpHours;
            oscarConfig.videoRetentionConfig.reconciliationPeriodHours = reconciliationPeriodHours;
            oscarConfig.videoRetentionConfig.occupancyStreamRefreshMinutes = occupancyStreamRefreshMinutes;
            oscarConfig.videoRetentionConfig.maintenanceWorkLimit = maintenanceWorkLimit;
            oscarConfig.videoRetentionConfig.metadataReclamationWorkLimit = metadataReclamationWorkLimit;
            oscarConfig.videoRetentionConfig.enableFrameRetention = enableFrameRetention;
            oscarConfig.videoRetentionConfig.frameRetentionCount = frameRetentionCount;
            oscarConfig.videoRetentionConfig.jpegQuality = jpegQuality;
            oscarConfig.videoRetentionConfig.sourceRollbackGraceHours = sourceRollbackGraceHours;
            oscarConfig.videoRetentionConfig.enableSecondaryFramePruning = enableSecondaryFramePruning;
            oscarConfig.videoRetentionConfig.secondaryFrameRetentionDays = secondaryFrameRetentionDays;

            if (oscarConfig.storagePressureRetentionConfig == null)
                oscarConfig.storagePressureRetentionConfig = new StoragePressureRetentionConfig();
            oscarConfig.storagePressureRetentionConfig.triggerUsagePercent = storagePressureTriggerUsagePercent;
            oscarConfig.storagePressureRetentionConfig.targetUsagePercent = storagePressureTargetUsagePercent;
            oscarConfig.storagePressureRetentionConfig.checkPeriodMinutes = storagePressureCheckPeriodMinutes;
            oscarConfig.storagePressureRetentionConfig.minimumObjectAgeMinutes = storagePressureMinimumObjectAgeMinutes;
            oscarConfig.storagePressureRetentionConfig.maximumMediaSetsPerCycle = storagePressureMaximumMediaSetsPerCycle;
            oscarConfig.storagePressureRetentionConfig.storagePath = storagePressureStoragePath;
            oscarConfig.storagePressureRetentionConfig.ocrCropRetentionDays = storagePressureOcrCropRetentionDays;

            oscarConfig.delegateObservationLifecycleToDatabase = delegateObservationLifecycleToDatabase;
            oscarConfig.dailyFilePurgeWorkLimit = dailyFilePurgeWorkLimit;
            oscarConfig.connectionStatusRetentionHours = connectionStatusRetentionHours;
        }

        public void readFromOscarConfig(OSCARServiceConfig oscarConfig) {
            if (oscarConfig == null)
                return;
            if (oscarConfig.videoRetentionConfig != null) {
                VideoRetentionConfig v = oscarConfig.videoRetentionConfig;
                timeToRetentionDays = v.timeToRetention;
                videoQueryPeriodMinutes = v.videoQueryPeriod;
                maximumCatchUpHours = v.maximumCatchUpHours;
                lateArrivalOverlapHours = v.lateArrivalOverlapHours;
                lateArrivalScanPeriodMinutes = v.lateArrivalScanPeriodMinutes;
                lateArrivalCatchUpHours = v.lateArrivalCatchUpHours;
                reconciliationCatchUpHours = v.reconciliationCatchUpHours;
                reconciliationPeriodHours = v.reconciliationPeriodHours;
                occupancyStreamRefreshMinutes = v.occupancyStreamRefreshMinutes;
                maintenanceWorkLimit = v.maintenanceWorkLimit;
                metadataReclamationWorkLimit = v.metadataReclamationWorkLimit;
                enableFrameRetention = v.enableFrameRetention;
                frameRetentionCount = v.frameRetentionCount;
                jpegQuality = v.jpegQuality;
                sourceRollbackGraceHours = v.sourceRollbackGraceHours;
                enableSecondaryFramePruning = v.enableSecondaryFramePruning;
                secondaryFrameRetentionDays = v.secondaryFrameRetentionDays;
            }
            if (oscarConfig.storagePressureRetentionConfig != null) {
                StoragePressureRetentionConfig s = oscarConfig.storagePressureRetentionConfig;
                storagePressureTriggerUsagePercent = s.triggerUsagePercent;
                storagePressureTargetUsagePercent = s.targetUsagePercent;
                storagePressureCheckPeriodMinutes = s.checkPeriodMinutes;
                storagePressureMinimumObjectAgeMinutes = s.minimumObjectAgeMinutes;
                storagePressureMaximumMediaSetsPerCycle = s.maximumMediaSetsPerCycle;
                if (s.storagePath != null && !s.storagePath.isBlank())
                    storagePressureStoragePath = s.storagePath;
                storagePressureOcrCropRetentionDays = s.ocrCropRetentionDays;
            }
            delegateObservationLifecycleToDatabase = oscarConfig.delegateObservationLifecycleToDatabase;
            dailyFilePurgeWorkLimit = oscarConfig.dailyFilePurgeWorkLimit;
            connectionStatusRetentionHours = oscarConfig.connectionStatusRetentionHours;
        }
    }

    SchemaV1 schema;
    String[] headers;
    String DELIMITER = ",";
    private RetentionPolicyConfig retentionPolicyConfig = new RetentionPolicyConfig();

    public SpreadsheetParser() {
        schema = new SchemaV1();
    }

    public RetentionPolicyConfig getRetentionPolicyConfig() {
        return retentionPolicyConfig;
    }

    public void setRetentionPolicyConfig(RetentionPolicyConfig retentionPolicyConfig) {
        this.retentionPolicyConfig = Objects.requireNonNull(retentionPolicyConfig, "retentionPolicyConfig");
    }

    public void validateHeader(String headerLine) throws IllegalArgumentException {
        if (headerLine == null)
            throw new IllegalArgumentException("Spreadsheet must include a header row");
        if (headerLine.length() > MAX_LINE_LENGTH)
            throw new IllegalArgumentException("CSV header line exceeds maximum permitted length (" + MAX_LINE_LENGTH + " chars)");

        String[] values = headerLine.split(DELIMITER, -1);

        boolean hasOperationalViews = values.length > 5 && Objects.equals(values[5], SchemaV1.OPERATIONAL_VIEWS);
        String[] mainHeaders;
        if (!hasOperationalViews) {
            mainHeaders = SchemaV1.LEGACY_MAIN_HEADERS;
        } else if (values.length > SchemaV1.V3_10_MAIN_HEADERS.length
                && Objects.equals(values[SchemaV1.V3_10_MAIN_HEADERS.length], SchemaV1.CAMERA_TYPE_0)) {
            mainHeaders = SchemaV1.V3_10_MAIN_HEADERS;
        } else {
            mainHeaders = SchemaV1.MAIN_HEADERS;
        }

        int cameraColumnCount = values.length - mainHeaders.length;
        boolean hasSubstreamColumn = values.length > mainHeaders.length + SchemaV1.CAMERA_HEADERS.length
                && isSubstreamCameraHeader(values[mainHeaders.length + SchemaV1.CAMERA_HEADERS.length], 0);
        int cameraGroupWidth = SchemaV1.CAMERA_HEADERS.length + (hasSubstreamColumn ? 1 : 0);

        // Ensure extra headers in groups of 6 (or 7 when optional LowBitrateStreamPathX/SubstreamPathX is present)
        if (cameraColumnCount < cameraGroupWidth
                || cameraColumnCount % cameraGroupWidth != 0) {
            throw new IllegalArgumentException(
                    "Extra cameras must be configured as " +
                            "[CameraTypeX, CameraHostX, CameraPathX, CodecX, UsernameX, PasswordX" +
                            (hasSubstreamColumn ? ", LowBitrateStreamPathX" : "") + "] " +
                            "with X sequential starting at 0"
            );
        }

        // Validate fixed headers
        for (int i = 0; i < mainHeaders.length; i++) {
            String current = values[i];
            String expected = mainHeaders[i];
            if (!Objects.equals(current, expected)) {
                throw new IllegalArgumentException("Expected: " + expected + " Got: " + current);
            }
        }

        // Validate camera headers
        int numCameraGroups = cameraColumnCount / cameraGroupWidth;
        if (numCameraGroups > MAX_CAMERAS_PER_LANE) {
            throw new IllegalArgumentException(
                    "CSV header exceeds maximum permitted camera groups per lane (" + MAX_CAMERAS_PER_LANE + ")");
        }
        for (int camIndex = 0; camIndex < numCameraGroups; camIndex++) {
            int groupBase = mainHeaders.length + camIndex * cameraGroupWidth;
            for (int j = 0; j < SchemaV1.CAMERA_HEADERS.length; j++) {
                String expected = SchemaV1.CAMERA_HEADERS[j].replace("0", String.valueOf(camIndex));
                String actual = values[groupBase + j];
                if (!Objects.equals(expected, actual)) {
                    throw new IllegalArgumentException(
                            "Expected camera header: " + expected + " Got: " + actual
                    );
                }
            }
            if (hasSubstreamColumn) {
                String actual = values[groupBase + SchemaV1.CAMERA_HEADERS.length];
                if (!isSubstreamCameraHeader(actual, camIndex)) {
                    throw new IllegalArgumentException(
                            "Expected camera header: " + SchemaV1.CAMERA_LOW_BITRATE_PATH + camIndex
                                    + " Got: " + actual
                    );
                }
            }
        }

        headers = values;
    }

    private static boolean isSubstreamCameraHeader(String header, int camIndex) {
        if (header == null) {
            return false;
        }
        String trimmed = header.trim();
        if (trimmed.equalsIgnoreCase(SchemaV1.CAMERA_LOW_BITRATE_PATH + camIndex)
                || trimmed.equalsIgnoreCase(SchemaV1.CAMERA_SUBSTREAM_PATH + camIndex)) {
            return true;
        }
        return camIndex == 0
                && (trimmed.equalsIgnoreCase(SchemaV1.CAMERA_LOW_BITRATE_PATH)
                        || trimmed.equalsIgnoreCase(SchemaV1.CAMERA_SUBSTREAM_PATH));
    }

    public Map<String, String> toMap(String line) {
        String[] values = line.split(DELIMITER, -1);
        Map<String, String> result = new LinkedHashMap<>();

        if (values.length != headers.length)
            throw new IllegalArgumentException("Values must match headers");

        for (int i = 0; i < values.length; i++)
            result.put(headers[i], values[i].trim());

        return result;
    }

    public List<LaneConfig> deserialize(String csv) throws IOException {
        if (csv == null) {
            throw new IllegalArgumentException("Spreadsheet CSV content is required");
        }
        if (csv.length() > MAX_CSV_BYTES || csv.getBytes(StandardCharsets.UTF_8).length > MAX_CSV_BYTES) {
            throw new IllegalArgumentException("CSV file exceeds maximum allowed size of " + MAX_CSV_BYTES + " bytes");
        }
        List<LaneConfig> lanes = new ArrayList<>();
        Set<String> seenUniqueIds = new HashSet<>();
        Map<String, Map<String, String>> webRelayDirectivesByUid = new LinkedHashMap<>();
        int webRelayDirectiveCount = 0;
        RetentionPolicyConfig parsedRetention = new RetentionPolicyConfig();
        String[] previousHeaders = this.headers;
        boolean succeeded = false;
        try (BufferedReader reader = new BufferedReader(new StringReader(csv))) {
            String headerLine = null;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.length() > MAX_LINE_LENGTH) {
                    throw new IllegalArgumentException(
                            "CSV line exceeds maximum permitted length (" + MAX_LINE_LENGTH + " chars)");
                }
                String trimmed = line.trim();
                if (trimmed.isEmpty())
                    continue;
                if (trimmed.startsWith("#RETENTION,") || trimmed.startsWith("RetentionPolicy,")) {
                    String[] parts = trimmed.split(DELIMITER, 3);
                    if (parts.length >= 3) {
                        rejectControlChars(parts[1], "retention directive key");
                        rejectControlChars(parts[2], "retention directive value");
                        parsedRetention.applyKeyValue(parts[1], parts[2]);
                    }
                    continue;
                }
                if (trimmed.startsWith("#WEBRELAY,")) {
                    if (++webRelayDirectiveCount > MAX_WEBRELAY_DIRECTIVES) {
                        throw new IllegalArgumentException(
                                "CSV exceeds maximum permitted #WEBRELAY directives (" + MAX_WEBRELAY_DIRECTIVES + ")");
                    }
                    String[] parts = trimmed.split(DELIMITER, 4);
                    if (parts.length >= 4) {
                        String uidKey = parts[1].trim();
                        String propKey = parts[2].trim();
                        String propVal = parts[3].trim();
                        rejectControlChars(uidKey, "WebRelay lane identifier");
                        rejectControlChars(propKey, "WebRelay property key");
                        rejectControlChars(propVal, "WebRelay property value");
                        webRelayDirectivesByUid
                                .computeIfAbsent(uidKey, k -> new LinkedHashMap<>())
                                .put(propKey, propVal);
                    }
                    continue;
                }
                if (trimmed.startsWith("#"))
                    continue;
                if (headerLine == null) {
                    headerLine = line;
                    validateHeader(headerLine);
                    continue;
                }

                if (lanes.size() >= MAX_LANES) {
                    throw new IllegalArgumentException(
                            "CSV exceeds maximum permitted lane count (" + MAX_LANES + ")");
                }
                Map<String, String> row = toMap(line);
                parsedRetention.applyRow(row);
                LaneConfig laneConfig = deserializeLane(row);
                if (!seenUniqueIds.add(laneConfig.uniqueID)) {
                    throw new IllegalArgumentException("Duplicate lane UniqueID in CSV: " + laneConfig.uniqueID);
                }
                lanes.add(laneConfig);
            }
            if (headerLine == null)
                validateHeader(null);

            if (!webRelayDirectivesByUid.isEmpty()) {
                for (LaneConfig lane : lanes) {
                    Map<String, String> props = webRelayDirectivesByUid.get(lane.uniqueID);
                    if (props == null && lane.name != null) {
                        props = webRelayDirectivesByUid.get(lane.name);
                    }
                    if (props != null) {
                        applyWebRelayDirectives(lane, props);
                    }
                }
            }

            // Commit parsed retention policy only after the entire CSV validates cleanly
            this.retentionPolicyConfig = parsedRetention;
            succeeded = true;
            return lanes;
        } finally {
            if (!succeeded) {
                this.headers = previousHeaders;
            }
        }
    }

    private static void applyWebRelayDirectives(LaneConfig lane, Map<String, String> props) {
        if (lane.webRelayConfig == null) {
            lane.webRelayConfig = new WebRelayConfig();
        }
        WebRelayConfig wr = lane.webRelayConfig;
        for (var entry : props.entrySet()) {
            String k = entry.getKey();
            String v = entry.getValue();
            if (v == null) continue;
            rejectControlChars(v, "WebRelay " + k);
            switch (k) {
                case "enabled" -> wr.enabled = Boolean.parseBoolean(v);
                case "mode" -> {
                    if (!v.isEmpty()) {
                        wr.mode = WebRelayOperatingMode.valueOf(v.toUpperCase(Locale.ROOT));
                    }
                }
                case "primaryHost" -> {
                    if (!v.isEmpty()) {
                        validateHostToken(v, "WebRelay primaryHost");
                    }
                    wr.primaryHost = v;
                }
                case "primaryPort" -> {
                    if (!v.isEmpty()) {
                        int port = Integer.parseInt(v);
                        if (port < 1 || port > 65535) {
                            throw new IllegalArgumentException("WebRelay primaryPort must be between 1 and 65535: " + port);
                        }
                        wr.primaryPort = port;
                    }
                }
                case "ancillaryEnabled" -> wr.ancillaryEnabled = Boolean.parseBoolean(v);
                case "ancillaryHost" -> {
                    if (!v.isEmpty()) {
                        validateHostToken(v, "WebRelay ancillaryHost");
                    }
                    wr.ancillaryHost = v;
                }
                case "ancillaryPort" -> {
                    if (!v.isEmpty()) {
                        int port = Integer.parseInt(v);
                        if (port < 1 || port > 65535) {
                            throw new IllegalArgumentException("WebRelay ancillaryPort must be between 1 and 65535: " + port);
                        }
                        wr.ancillaryPort = port;
                    }
                }
                case "username" -> wr.username = v;
                case "password" -> wr.password = v;
                case "alarmPulseSeconds" -> {
                    if (!v.isEmpty()) {
                        int pulse = Integer.parseInt(v);
                        if (pulse < WebRelayConfig.MIN_ALARM_PULSE_SECONDS
                                || pulse > WebRelayConfig.MAX_ALARM_PULSE_SECONDS) {
                            throw new IllegalArgumentException("WebRelay alarmPulseSeconds must be between "
                                    + WebRelayConfig.MIN_ALARM_PULSE_SECONDS + " and "
                                    + WebRelayConfig.MAX_ALARM_PULSE_SECONDS + ": " + pulse);
                        }
                        wr.alarmPulseSeconds = pulse;
                    }
                }
                case "suppressExtendedOccupancyGamma" -> wr.suppressExtendedOccupancyGamma = Boolean.parseBoolean(v);
                case "soundOnNeutronAlarm" -> wr.soundOnNeutronAlarm = Boolean.parseBoolean(v);
                case "pollIntervalSeconds" -> {
                    if (!v.isEmpty()) {
                        int poll = Integer.parseInt(v);
                        if (poll < WebRelayConfig.MIN_POLL_INTERVAL_SECONDS
                                || poll > WebRelayConfig.MAX_POLL_INTERVAL_SECONDS) {
                            throw new IllegalArgumentException("WebRelay pollIntervalSeconds must be between "
                                    + WebRelayConfig.MIN_POLL_INTERVAL_SECONDS + " and "
                                    + WebRelayConfig.MAX_POLL_INTERVAL_SECONDS + ": " + poll);
                        }
                        wr.pollIntervalSeconds = poll;
                    }
                }
                default -> {
                    // Ignore unknown future keys
                }
            }
        }
    }

    public LaneConfig deserializeLane(Map<String, String> row) {

        LaneConfig laneConfig = new LaneConfig();
        laneConfig.moduleClass = LaneSystem.class.getCanonicalName();
        laneConfig.id = UUID.randomUUID().toString();
        String name = row.get(SchemaV1.NAME);
        String uniqueID = row.get(SchemaV1.UID);
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Lane Name must not be blank");
        }
        if (uniqueID == null || uniqueID.isBlank()) {
            throw new IllegalArgumentException("Lane UniqueID must not be blank");
        }
        rejectControlChars(name, "Lane Name");
        rejectControlChars(uniqueID, "Lane UniqueID");
        laneConfig.name = name;
        laneConfig.uniqueID = uniqueID;
        laneConfig.autoStart = Boolean.parseBoolean(row.get(SchemaV1.AUTO_START));

        String autoDelete = row.get(SchemaV1.AUTO_DELETE);
        if (autoDelete != null && !autoDelete.isBlank())
            laneConfig.autoDelete = Boolean.parseBoolean(autoDelete);

        String operationalViews = row.get(SchemaV1.OPERATIONAL_VIEWS);
        if (operationalViews != null && !operationalViews.isBlank()) {
            rejectControlChars(operationalViews, "OperationalViews");
            laneConfig.operationalViewKeys = Arrays.stream(operationalViews.split(";"))
                    .map(String::trim)
                    .filter(value -> !value.isBlank())
                    .distinct()
                    .toList();
        }

        String latStr = row.get(SchemaV1.LATITUDE);
        String lonStr = row.get(SchemaV1.LONGITUDE);
        boolean hasLat = latStr != null && !latStr.isBlank();
        boolean hasLon = lonStr != null && !lonStr.isBlank();
        if (hasLat != hasLon) {
            throw new IllegalArgumentException("Both Latitude and Longitude must be provided together");
        }
        if (hasLat) {
            double lat = Double.parseDouble(latStr);
            double lon = Double.parseDouble(lonStr);
            if (!Double.isFinite(lat) || lat < -90.0 || lat > 90.0) {
                throw new IllegalArgumentException("Latitude must be finite and within [-90, 90]: " + latStr);
            }
            if (!Double.isFinite(lon) || lon < -180.0 || lon > 180.0) {
                throw new IllegalArgumentException("Longitude must be finite and within [-180, 180]: " + lonStr);
            }
            PositionConfig.LLALocation location = new PositionConfig.LLALocation();
            location.lat = lat;
            location.lon = lon;
            laneConfig.location = location;
        }

        laneConfig.laneOptionsConfig = new LaneOptionsConfig();

        var rpmType = row.get(SchemaV1.RPM_TYPE);
        RPMConfig rpmConfig = null;
        if (rpmType != null && !rpmType.isBlank())
            rpmConfig = deserializeRPM(row);

        int camIndex = 0;
        ArrayList<FFMpegConfig> ffMpegConfigs = new ArrayList<>();
        while (row.containsKey("CameraType" + camIndex)) {
            if (camIndex >= MAX_CAMERAS_PER_LANE) {
                throw new IllegalArgumentException(
                        "Lane exceeds maximum permitted cameras (" + MAX_CAMERAS_PER_LANE + ")");
            }
            String cameraType = row.get("CameraType" + camIndex);
            if (cameraType == null || cameraType.isBlank()) {
                camIndex++;
                continue;
            }

            FFMpegConfig ffMpegConfig = deserializeCamera(row, camIndex++);
            if (ffMpegConfig != null)
                ffMpegConfigs.add(ffMpegConfig);
        }

        if (rpmConfig != null)
            laneConfig.laneOptionsConfig.rpmConfig = rpmConfig;
        if (!ffMpegConfigs.isEmpty())
            laneConfig.laneOptionsConfig.ffmpegConfig = ffMpegConfigs;
        return laneConfig;

    }

    public RPMConfig deserializeRPM(Map<String, String> row) {
        RPMConfig rpmConfig = null;

        var rpmType = row.get(SchemaV1.RPM_TYPE);
        if (rpmType == null || rpmType.isBlank()) {
            return null;
        }
        if (rpmType.equalsIgnoreCase("Aspect")) {
            rpmConfig = new AspectRPMConfig();
            rpmConfig.remoteHost = requireValidHost(row.get(SchemaV1.RPM_HOST), "RPM remoteHost");
            rpmConfig.remotePort = parseValidPort(row.get(SchemaV1.RPM_PORT), "RPM remotePort");
            int from = Integer.parseInt(row.get(SchemaV1.ASPECT_ADDRESS_START));
            int to = Integer.parseInt(row.get(SchemaV1.ASPECT_ADDRESS_END));
            if (from < 0 || from > to) {
                throw new IllegalArgumentException(
                        "Invalid Aspect addressRange (must satisfy 0 <= from <= to): from=" + from + ", to=" + to);
            }
            ((AspectRPMConfig) rpmConfig).addressRange.from = from;
            ((AspectRPMConfig) rpmConfig).addressRange.to = to;
        } else if (rpmType.equalsIgnoreCase("Rapiscan")) {
            rpmConfig = new RapiscanRPMConfig();
            rpmConfig.remoteHost = requireValidHost(row.get(SchemaV1.RPM_HOST), "RPM remoteHost");
            rpmConfig.remotePort = parseValidPort(row.get(SchemaV1.RPM_PORT), "RPM remotePort");
            var eml = ((RapiscanRPMConfig) rpmConfig).emlConfig = new RapiscanRPMConfig.EMLConfig();
            eml.emlEnabled = Boolean.parseBoolean(row.get(SchemaV1.EML_ENABLED));
            eml.isCollimated = row.get(SchemaV1.EML_COLLIMATED) != null && Boolean.parseBoolean(row.get(SchemaV1.EML_COLLIMATED));
            String laneWidthRaw = row.get(SchemaV1.LANE_WIDTH);
            double laneWidth = (laneWidthRaw == null || laneWidthRaw.isBlank()) ? 0.0 : Double.parseDouble(laneWidthRaw);
            if (!Double.isFinite(laneWidth) || laneWidth < 0.0) {
                throw new IllegalArgumentException("Rapiscan laneWidth must be finite and non-negative: " + laneWidthRaw);
            }
            eml.laneWidth = laneWidth;
        } else if (rpmType.equalsIgnoreCase("RS350")) {
            rpmConfig = new RS350RPMConfig();
            rpmConfig.remoteHost = requireValidHost(row.get(SchemaV1.RPM_HOST), "RPM remoteHost");
            rpmConfig.remotePort = parseValidPort(row.get(SchemaV1.RPM_PORT), "RPM remotePort");
        } else {
            throw new IllegalArgumentException("Unsupported RPMConfigType: " + rpmType);
        }

        return rpmConfig;
    }

    public FFMpegConfig deserializeCamera(Map<String, String> row, int camIndex) {
        FFMpegConfig ffMpegConfig = null;

        String cameraType = row.get(SchemaV1.CAMERA_TYPE + camIndex);
        if (cameraType == null)
            return null;

        if (cameraType.equalsIgnoreCase("Custom")) {
            ffMpegConfig = new CustomCameraConfig();
            ffMpegConfig.password = row.get(SchemaV1.CAMERA_PASSWORD + camIndex) == null ? "" : row.get(SchemaV1.CAMERA_PASSWORD + camIndex);
            ffMpegConfig.username = row.get(SchemaV1.CAMERA_USERNAME + camIndex) == null ? "" : row.get(SchemaV1.CAMERA_USERNAME + camIndex);
            String streamPath = row.get(SchemaV1.CAMERA_PATH + camIndex);
            rejectControlChars(streamPath, "camera streamPath");
            ((CustomCameraConfig) ffMpegConfig).streamPath = streamPath;
        } else if (cameraType.equalsIgnoreCase("Axis")) {
            ffMpegConfig = new AxisCameraConfig();
            ffMpegConfig.username = row.get(SchemaV1.CAMERA_USERNAME + camIndex) == null ? "" : row.get(SchemaV1.CAMERA_USERNAME + camIndex);
            ffMpegConfig.password = row.get(SchemaV1.CAMERA_PASSWORD + camIndex) == null ? "" : row.get(SchemaV1.CAMERA_PASSWORD + camIndex);
            var codec = row.get(SchemaV1.CODEC + camIndex);
            if (codec == null || (codec.equalsIgnoreCase("h264") || codec.equalsIgnoreCase("h.264")))
                ((AxisCameraConfig) ffMpegConfig).streamPath = AxisCameraConfig.CodecEndpoint.H264;
            else if (codec.equalsIgnoreCase("mjpeg") || codec.equalsIgnoreCase("jpeg"))
                ((AxisCameraConfig) ffMpegConfig).streamPath = AxisCameraConfig.CodecEndpoint.MJPEG;
        } else if (cameraType.equalsIgnoreCase("Sony")) {
            ffMpegConfig = new SonyCameraConfig();
            ffMpegConfig.username = row.get(SchemaV1.CAMERA_USERNAME + camIndex);
            ffMpegConfig.password = row.get(SchemaV1.CAMERA_PASSWORD + camIndex);
        }

        if (ffMpegConfig == null)
            return null;

        String host = row.get(SchemaV1.CAMERA_HOST + camIndex);
        ffMpegConfig.remoteHost = requireValidHost(host, "camera host address");

        String lowBitratePath = findCameraSubstreamPath(row, camIndex);
        if (lowBitratePath != null && !lowBitratePath.isBlank()) {
            rejectControlChars(lowBitratePath, "camera lowBitrateStreamPath");
            ffMpegConfig.lowBitrateStreamPath = lowBitratePath.trim();
        }

        return ffMpegConfig;
    }

    private static void rejectControlChars(String value, String fieldName) {
        if (value == null) {
            return;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException("Control character rejected in " + fieldName);
            }
        }
    }

    private static String requireValidHost(String rawHost, String fieldName) {
        if (rawHost == null || rawHost.isBlank()) {
            throw new IllegalArgumentException("Must specify " + fieldName);
        }
        String trimmed = rawHost.trim();
        validateHostToken(trimmed, fieldName);
        return trimmed;
    }

    private static void validateHostToken(String host, String fieldName) {
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c < 0x20 || c == 0x7F || Character.isWhitespace(c)) {
                throw new IllegalArgumentException("Invalid whitespace or control character in " + fieldName);
            }
        }
    }

    private static int parseValidPort(String rawPort, String fieldName) {
        if (rawPort == null || rawPort.isBlank()) {
            throw new IllegalArgumentException("Must specify " + fieldName);
        }
        int port = Integer.parseInt(rawPort.trim());
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException(fieldName + " must be between 1 and 65535: " + port);
        }
        return port;
    }

    private static String findCameraSubstreamPath(Map<String, String> row, int camIndex) {
        if (row == null || row.isEmpty()) {
            return null;
        }
        for (var entry : row.entrySet()) {
            if (isSubstreamCameraHeader(entry.getKey(), camIndex)) {
                String value = entry.getValue();
                if (value != null && !value.isBlank()) {
                    return value;
                }
            }
        }
        return null;
    }


    public String serialize(Collection<LaneConfig> lanes) {
        int maxCameras = Math.max(1, lanes.stream()
                .mapToInt(lane -> lane.laneOptionsConfig == null || lane.laneOptionsConfig.ffmpegConfig == null
                        ? 0
                        : lane.laneOptionsConfig.ffmpegConfig.size())
                .max()
                .orElse(0));

        boolean includeSubstreamColumn = lanes.stream()
                .filter(lane -> lane.laneOptionsConfig != null && lane.laneOptionsConfig.ffmpegConfig != null)
                .flatMap(lane -> lane.laneOptionsConfig.ffmpegConfig.stream())
                .anyMatch(cam -> cam != null && cam.lowBitrateStreamPath != null && !cam.lowBitrateStreamPath.isBlank());

        StringBuilder builder = new StringBuilder()
                .append(String.join(DELIMITER, schema.getHeaders(maxCameras, includeSubstreamColumn)))
                .append("\n");

        lanes.forEach(lane -> {
                builder.append(serializeLane(lane, maxCameras, includeSubstreamColumn));
                builder.append("\n");
        });

        for (LaneConfig lane : lanes) {
            if (lane.webRelayConfig != null && (lane.webRelayConfig.enabled
                    || (lane.webRelayConfig.primaryHost != null && !lane.webRelayConfig.primaryHost.isBlank()))) {
                WebRelayConfig wr = lane.webRelayConfig;
                String uid = lane.uniqueID != null && !lane.uniqueID.isBlank() ? lane.uniqueID : lane.name;
                appendWebRelayDirective(builder, uid, "enabled", wr.enabled);
                appendWebRelayDirective(builder, uid, "mode", wr.mode != null ? wr.mode.name() : "AUTO");
                appendWebRelayDirective(builder, uid, "primaryHost", wr.primaryHost);
                appendWebRelayDirective(builder, uid, "primaryPort", wr.primaryPort);
                appendWebRelayDirective(builder, uid, "ancillaryEnabled", wr.ancillaryEnabled);
                appendWebRelayDirective(builder, uid, "ancillaryHost", wr.ancillaryHost);
                appendWebRelayDirective(builder, uid, "ancillaryPort", wr.ancillaryPort);
                appendWebRelayDirective(builder, uid, "username", wr.username);
                appendWebRelayDirective(builder, uid, "alarmPulseSeconds", wr.alarmPulseSeconds);
                appendWebRelayDirective(builder, uid, "suppressExtendedOccupancyGamma", wr.suppressExtendedOccupancyGamma);
                appendWebRelayDirective(builder, uid, "soundOnNeutronAlarm", wr.soundOnNeutronAlarm);
                appendWebRelayDirective(builder, uid, "pollIntervalSeconds", wr.pollIntervalSeconds);
            }
        }

        return builder.toString();
    }

    private void appendWebRelayDirective(StringBuilder sb, String uid, String key, Object val) {
        sb.append("#WEBRELAY").append(DELIMITER)
                .append(uid != null ? uid : "").append(DELIMITER)
                .append(key).append(DELIMITER)
                .append(val != null ? String.valueOf(val) : "")
                .append("\n");
    }

    public String serializeLane(LaneConfig lane, int maxCameras) {
        return serializeLane(lane, maxCameras, false);
    }

    public String serializeLane(LaneConfig lane, int maxCameras, boolean includeSubstreamColumn) {
        List<String> r = new LinkedList<>();
        // Lane stuff
        addToRow(r, lane.name);
        addToRow(r, lane.uniqueID);
        addToRow(r, lane.autoStart);

        var loc = lane.location;
        if (loc != null) {
            addToRow(r, loc.lat);
            addToRow(r, loc.lon);
        } else
            addNullsToRow(r, 2);

        addToRow(r, String.join(";", lane.operationalViewKeys == null ? List.of() : lane.operationalViewKeys));

        var opts = lane.laneOptionsConfig;
        var rpm = opts == null ? null : opts.rpmConfig;
        List<FFMpegConfig> cameras = opts == null || opts.ffmpegConfig == null
                ? List.of()
                : opts.ffmpegConfig;
        if (rpm != null) {
            if (rpm instanceof AspectRPMConfig aspect) {
                addToRow(r, "Aspect");
                addToRow(r, aspect.remoteHost);
                addToRow(r, aspect.remotePort);
                addToRow(r, aspect.addressRange.from);
                addToRow(r, aspect.addressRange.to);
                // Add empty vals for EML
                addNullsToRow(r, 3);
            } else if (rpm instanceof RapiscanRPMConfig rapiscan) {
                addToRow(r, "Rapiscan");
                addToRow(r, rapiscan.remoteHost);
                addToRow(r, rapiscan.remotePort);
                // Aspect start & end
                addNullsToRow(r, 2);
                var eml = rapiscan.emlConfig;
                if (eml != null) {
                    addToRow(r, eml.emlEnabled);
                    addToRow(r, eml.isCollimated);
                    addToRow(r, eml.laneWidth);
                } else
                    addNullsToRow(r, 3);
            } else if (rpm instanceof RS350RPMConfig rs350) {
                addToRow(r, "RS350");
                addToRow(r, rs350.remoteHost);
                addToRow(r, rs350.remotePort);
                // Aspect start/end and EML columns
                addNullsToRow(r, 5);
            }
        } else {
            addNullsToRow(r, 8);
        }

        // Lane and node retention policies
        addToRow(r, lane.autoDelete);
        RetentionPolicyConfig retention = retentionPolicyConfig != null
                ? retentionPolicyConfig : new RetentionPolicyConfig();
        addToRow(r, retention.timeToRetentionDays);
        addToRow(r, retention.videoQueryPeriodMinutes);
        addToRow(r, retention.maximumCatchUpHours);
        addToRow(r, retention.lateArrivalOverlapHours);
        addToRow(r, retention.lateArrivalScanPeriodMinutes);
        addToRow(r, retention.lateArrivalCatchUpHours);
        addToRow(r, retention.reconciliationCatchUpHours);
        addToRow(r, retention.reconciliationPeriodHours);
        addToRow(r, retention.occupancyStreamRefreshMinutes);
        addToRow(r, retention.maintenanceWorkLimit);
        addToRow(r, retention.metadataReclamationWorkLimit);
        addToRow(r, retention.enableFrameRetention);
        addToRow(r, retention.frameRetentionCount);
        addToRow(r, retention.jpegQuality);
        addToRow(r, retention.sourceRollbackGraceHours);
        addToRow(r, retention.enableSecondaryFramePruning);
        addToRow(r, retention.secondaryFrameRetentionDays);
        addToRow(r, retention.storagePressureTriggerUsagePercent);
        addToRow(r, retention.storagePressureTargetUsagePercent);
        addToRow(r, retention.storagePressureCheckPeriodMinutes);
        addToRow(r, retention.storagePressureMinimumObjectAgeMinutes);
        addToRow(r, retention.storagePressureMaximumMediaSetsPerCycle);
        addToRow(r, retention.storagePressureStoragePath);
        addToRow(r, retention.delegateObservationLifecycleToDatabase);
        addToRow(r, retention.dailyFilePurgeWorkLimit);
        addToRow(r, retention.connectionStatusRetentionHours);
        addToRow(r, retention.dailyFileObservationMode);
        addToRow(r, retention.sealedJournalRetentionDays);
        addToRow(r, retention.requireBackupBeforeSealedJournalDeletion);
        addToRow(r, retention.archiveEnabled);
        addToRow(r, retention.archiveStorageMode);
        addToRow(r, retention.archiveHotRetentionDays);
        addToRow(r, retention.archiveParquetPrimaryDelayMinutes);
        addToRow(r, retention.archiveImmutableStageWindowMinutes);
        addToRow(r, retention.archiveMaximumFutureSkewMinutes);
        addToRow(r, retention.archiveParquetPrimaryIntervalMinutes);
        addToRow(r, retention.archiveMaximumStagePartitionsPerCycle);
        addToRow(r, retention.archiveIntervalMinutes);
        addToRow(r, retention.archiveMaximumGenerationsPerCycle);
        addToRow(r, retention.archiveMaximumVerificationsPerCycle);
        addToRow(r, retention.archiveMaximumDeletionsPerCycle);
        addToRow(r, retention.archiveMaximumCycleMinutes);
        addToRow(r, retention.archiveRollbackGraceDays);
        addToRow(r, retention.archiveDeleteHotAfterArchive);

        // Add header and vals for default camera
        for (int i = 0; i < maxCameras; i++) {
            if (cameras.size() > i) {
                var cam = cameras.get(i);

                if (cam instanceof CustomCameraConfig custom) {
                    addToRow(r, "Custom");
                    addToRow(r, custom.remoteHost);
                    addToRow(r, custom.streamPath);
                    addToRow(r, null);
                    addToRow(r, custom.username);
                    addToRow(r, custom.password);
                } else if (cam instanceof AxisCameraConfig axis) {
                    addToRow(r, "Axis");
                    addToRow(r, axis.remoteHost);
                    addToRow(r, null);
                    if (axis.streamPath == AxisCameraConfig.CodecEndpoint.H264) {
                        addToRow(r, "H264");
                    } else if (axis.streamPath == AxisCameraConfig.CodecEndpoint.MJPEG) {
                        addToRow(r, "MJPEG");
                    }
                    addToRow(r, axis.username);
                    addToRow(r, axis.password);
                } else if (cam instanceof SonyCameraConfig sony) {
                    addToRow(r, "Sony");
                    addToRow(r, sony.remoteHost);
                    addNullsToRow(r, 2);
                    addToRow(r, sony.username);
                    addToRow(r, sony.password);
                }
                if (includeSubstreamColumn) {
                    addToRow(r, cam != null ? cam.lowBitrateStreamPath : null);
                }
            } else {
                addNullsToRow(r, SchemaV1.CAMERA_HEADERS.length + (includeSubstreamColumn ? 1 : 0));
            }
        }

        return String.join(DELIMITER, r);
    }

    private void addToRow(List<String> row, Object item) {
        if (item != null)
            row.add(String.valueOf(item));
        else
            row.add("");
    }

    private void addNullsToRow(List<String> row, int numVals) {
        for (int i = 0; i < numVals; i++)
            addToRow(row, null);
    }
}
