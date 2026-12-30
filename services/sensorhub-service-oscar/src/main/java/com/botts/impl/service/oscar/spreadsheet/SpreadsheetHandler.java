/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2025 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar.spreadsheet;

import com.botts.api.service.bucket.IBucketStore;
import com.botts.impl.service.oscar.IFileHandler;
import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.config.LaneConfig;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.datastore.DataStoreException;
import org.sensorhub.api.module.IModule;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.impl.module.ModuleRegistry;
import org.slf4j.Logger;
import org.vast.util.Asserts;

import java.io.*;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.Objects;

public class SpreadsheetHandler implements IFileHandler {

    ModuleRegistry reg;
    SpreadsheetParser parser;
    IBucketStore store;
    Logger logger;
    OSCARServiceConfig oscarConfig;

    public static String SPREADSHEET_BUCKET = "spreadsheets";
    public static String CONFIG_KEY = "config.csv";

    public SpreadsheetHandler(ModuleRegistry reg, IBucketStore bucketStore, Logger logger) {
        this(reg, bucketStore, logger, null);
    }

    public SpreadsheetHandler(ModuleRegistry reg, IBucketStore bucketStore, Logger logger, OSCARServiceConfig oscarConfig) {
        this.reg = reg;
        this.store = Asserts.checkNotNull(bucketStore);
        this.logger = logger;
        this.oscarConfig = oscarConfig;
        if (!store.bucketExists(SPREADSHEET_BUCKET)) {
            try {
                store.createBucket(SPREADSHEET_BUCKET);
            } catch (DataStoreException e) {
                logger.error("Unable to create bucket for spreadsheet config", e);
            }
        }
        this.parser = new SpreadsheetParser();
    }

    public SpreadsheetParser getParser() {
        return parser;
    }

    @Override
    public OutputStream handleUpload(String filename) throws DataStoreException {
        return store.putObject(SPREADSHEET_BUCKET, filename, Collections.emptyMap());
    }

    @Override
    public boolean handleFile(String filename) {
        // Check file got saved successfully
        if (!store.objectExists(SPREADSHEET_BUCKET, filename))
            return false;
        try (InputStream stream = store.getObject(SPREADSHEET_BUCKET, filename)) {
            handleCSV(readBoundedCsv(stream, SpreadsheetParser.MAX_CSV_BYTES));
        } catch (IOException | SensorHubException | IllegalArgumentException e) {
            logger.error("Could not load config file {}: {}", filename, e.getMessage());
            return false;
        }
        return true;
    }

    private static String readBoundedCsv(InputStream stream, int maxBytes) throws IOException {
        if (stream == null) {
            throw new IOException("CSV stream is unavailable");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = stream.read(buf)) >= 0) {
            if (n > maxBytes - total) {
                throw new IllegalArgumentException(
                        "CSV file exceeds maximum allowed size of " + maxBytes + " bytes");
            }
            out.write(buf, 0, n);
            total += n;
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    /**
     * Parses, validates, and imports a lane/retention CSV strictly in memory
     * without writing raw credential-bearing CSV content to the buckets store.
     */
    public void importCsvContent(String csvData) throws IOException, SensorHubException {
        handleCSV(csvData);
    }

    @Override
    public boolean isValidFileType(String fileName, String mimeType) {
        if (fileName == null || fileName.isBlank()) {
            return false;
        }
        String trimmed = fileName.trim();
        if (trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("..")) {
            return false;
        }
        if (!trimmed.toLowerCase(java.util.Locale.ROOT).endsWith(".csv")) {
            return false;
        }
        if (mimeType == null || mimeType.isBlank()) {
            return true;
        }
        String lowerMime = mimeType.trim().toLowerCase(java.util.Locale.ROOT);
        int semi = lowerMime.indexOf(';');
        if (semi >= 0) {
            lowerMime = lowerMime.substring(0, semi).trim();
        }
        return "text/csv".equals(lowerMime)
                || "application/csv".equals(lowerMime)
                || "application/vnd.ms-excel".equals(lowerMime)
                || "text/plain".equals(lowerMime);
    }

    public InputStream getDownloadStream() {
        // Check that we have lanes
        var lanes = reg.getLoadedModules(LaneSystem.class);
        if (lanes == null || lanes.isEmpty())
            return null;
        var laneConfigs = lanes.stream().map(LaneSystem::getConfiguration).toList();
        if (laneConfigs.isEmpty())
            return null;
        syncRetentionPolicyFromModules();
        // Serialize current config to CSV strictly in memory without mutating bucket state on read
        var serialized = parser.serialize(laneConfigs);
        return new ByteArrayInputStream(serialized.getBytes(StandardCharsets.UTF_8));
    }

    private void handleCSV(String csvData) throws IOException, SensorHubException {
        // Atomic validate-before-persist: parse ALL lanes and validate ALL retention fields
        // in an isolated staging parser BEFORE mutating live parser state, OSCARServiceConfig,
        // archive configs, or loading any lanes.
        SpreadsheetParser stagingParser = new SpreadsheetParser();
        Collection<LaneConfig> lanes = stagingParser.deserialize(csvData);
        SpreadsheetParser.RetentionPolicyConfig validatedRetention = stagingParser.getRetentionPolicyConfig();
        validateRetentionPolicy(validatedRetention, resolveOscarConfig(), hasActiveTieredArchive(reg));
        parser.setRetentionPolicyConfig(validatedRetention);
        applyRetentionPolicyToModules();
        loadModules(lanes);
    }

    public static boolean hasActiveTieredArchive(ModuleRegistry registry) {
        if (registry == null || registry.getLoadedModules() == null) {
            return false;
        }
        for (IModule<?> module : registry.getLoadedModules()) {
            Object cfg = module != null ? module.getConfiguration() : null;
            if (cfg == null) {
                continue;
            }
            String className = cfg.getClass().getName();
            if ("org.sensorhub.impl.datastore.postgis.database.OscarTieredObsSystemDatabaseConfig".equals(className)) {
                return true;
            }
            if ("org.sensorhub.impl.database.system.SystemDriverDatabaseConfig".equals(className)) {
                Object dbConfig = getFieldValue(cfg, "dbConfig");
                if (dbConfig != null && getFieldValue(dbConfig, "archive") != null) {
                    return true;
                }
            }
        }
        return false;
    }

    public static void validateRetentionPolicy(
            SpreadsheetParser.RetentionPolicyConfig retention,
            OSCARServiceConfig existingOscarConfig,
            boolean tieredArchiveActive
    ) {
        if (retention == null) {
            return;
        }
        if (!retention.archiveEnabled) {
            throw new IllegalArgumentException("CSV retention policy cannot disable PARQUET_PRIMARY cold archiving");
        }
        if (retention.archiveStorageMode == null
                || !"PARQUET_PRIMARY".equalsIgnoreCase(retention.archiveStorageMode.trim())) {
            throw new IllegalArgumentException(
                    "CSV retention policy must keep archiveStorageMode=PARQUET_PRIMARY (got: "
                            + retention.archiveStorageMode + ")");
        }
        if (!retention.archiveDeleteHotAfterArchive) {
            throw new IllegalArgumentException(
                    "CSV retention policy cannot disable deleteHotAfterArchive under PARQUET_PRIMARY storage");
        }
        if (tieredArchiveActive && !retention.delegateObservationLifecycleToDatabase) {
            throw new IllegalArgumentException(
                    "CSV retention policy cannot disable delegateObservationLifecycleToDatabase while PARQUET_PRIMARY is active");
        }
        if (retention.storagePressureStoragePath != null && !retention.storagePressureStoragePath.isBlank()) {
            String candidate = retention.storagePressureStoragePath.trim();
            if (candidate.indexOf('\0') >= 0 || candidate.contains("..") || containsControlChar(candidate)) {
                throw new IllegalArgumentException("Invalid storagePressureStoragePath in CSV retention policy");
            }
            String existingPath = (existingOscarConfig != null && existingOscarConfig.storagePressureRetentionConfig != null
                    && existingOscarConfig.storagePressureRetentionConfig.storagePath != null)
                    ? existingOscarConfig.storagePressureRetentionConfig.storagePath.trim()
                    : "";
            if (!existingPath.isEmpty() && !existingPath.equals(candidate)) {
                throw new IllegalArgumentException(
                        "CSV retention policy cannot modify host-managed storagePressureRetention.storagePath");
            }
        }
        if (retention.dailyFileObservationMode != null && containsControlChar(retention.dailyFileObservationMode)) {
            throw new IllegalArgumentException("Invalid dailyFileObservationMode in CSV retention policy");
        }
        if (retention.timeToRetentionDays < 0) {
            throw new IllegalArgumentException("timeToRetentionDays must be zero or positive");
        }
        if (retention.videoQueryPeriodMinutes < 1) {
            throw new IllegalArgumentException("videoQueryPeriodMinutes must be at least 1");
        }
        if (retention.maximumCatchUpHours < 1) {
            throw new IllegalArgumentException("maximumCatchUpHours must be at least 1");
        }
        if (retention.lateArrivalOverlapHours < 0) {
            throw new IllegalArgumentException("lateArrivalOverlapHours must be zero or positive");
        }
        if (retention.lateArrivalScanPeriodMinutes < 1) {
            throw new IllegalArgumentException("lateArrivalScanPeriodMinutes must be at least 1");
        }
        if (retention.lateArrivalCatchUpHours < 1) {
            throw new IllegalArgumentException("lateArrivalCatchUpHours must be at least 1");
        }
        if (retention.reconciliationCatchUpHours < 1) {
            throw new IllegalArgumentException("reconciliationCatchUpHours must be at least 1");
        }
        if (retention.reconciliationPeriodHours < 1) {
            throw new IllegalArgumentException("reconciliationPeriodHours must be at least 1");
        }
        if (retention.occupancyStreamRefreshMinutes < 1) {
            throw new IllegalArgumentException("occupancyStreamRefreshMinutes must be at least 1");
        }
        if (retention.maintenanceWorkLimit < 1) {
            throw new IllegalArgumentException("maintenanceWorkLimit must be at least 1");
        }
        if (retention.metadataReclamationWorkLimit < 1) {
            throw new IllegalArgumentException("metadataReclamationWorkLimit must be at least 1");
        }
        if (retention.frameRetentionCount < 0) {
            throw new IllegalArgumentException("frameRetentionCount must be zero or positive");
        }
        if (retention.jpegQuality < 1 || retention.jpegQuality > 100) {
            throw new IllegalArgumentException("jpegQuality must be between 1 and 100");
        }
        if (retention.sourceRollbackGraceHours < 0) {
            throw new IllegalArgumentException("sourceRollbackGraceHours must be zero or positive");
        }
        if (retention.secondaryFrameRetentionDays < 0) {
            throw new IllegalArgumentException("secondaryFrameRetentionDays must be zero or positive");
        }
        if (retention.storagePressureTriggerUsagePercent < 1 || retention.storagePressureTriggerUsagePercent > 99) {
            throw new IllegalArgumentException("storagePressureTriggerUsagePercent must be between 1 and 99");
        }
        if (retention.storagePressureTargetUsagePercent < 0 || retention.storagePressureTargetUsagePercent > 98
                || retention.storagePressureTargetUsagePercent >= retention.storagePressureTriggerUsagePercent) {
            throw new IllegalArgumentException(
                    "storagePressureTargetUsagePercent must be in [0, 98] and strictly below triggerUsagePercent");
        }
        if (retention.storagePressureCheckPeriodMinutes < 1) {
            throw new IllegalArgumentException("storagePressureCheckPeriodMinutes must be at least 1");
        }
        if (retention.storagePressureMinimumObjectAgeMinutes < 0) {
            throw new IllegalArgumentException("storagePressureMinimumObjectAgeMinutes must be zero or positive");
        }
        if (retention.storagePressureMaximumMediaSetsPerCycle < 1) {
            throw new IllegalArgumentException("storagePressureMaximumMediaSetsPerCycle must be at least 1");
        }
        if (retention.storagePressureOcrCropRetentionDays < 0) {
            throw new IllegalArgumentException("storagePressureOcrCropRetentionDays must be zero or positive");
        }
        if (retention.dailyFilePurgeWorkLimit < 1) {
            throw new IllegalArgumentException("dailyFilePurgeWorkLimit must be at least 1");
        }
        if (retention.connectionStatusRetentionHours < 0) {
            throw new IllegalArgumentException("connectionStatusRetentionHours must be zero or positive");
        }
        if (retention.sealedJournalRetentionDays < 0) {
            throw new IllegalArgumentException("sealedJournalRetentionDays must be zero or positive");
        }
        if (retention.archiveHotRetentionDays < 0) {
            throw new IllegalArgumentException("archiveHotRetentionDays must be zero or positive");
        }
        if (retention.archiveParquetPrimaryDelayMinutes < 1) {
            throw new IllegalArgumentException("archiveParquetPrimaryDelayMinutes must be at least 1");
        }
        if (retention.archiveImmutableStageWindowMinutes < 1
                || retention.archiveImmutableStageWindowMinutes > 60
                || (1440 % retention.archiveImmutableStageWindowMinutes) != 0) {
            throw new IllegalArgumentException(
                    "archiveImmutableStageWindowMinutes must be in [1, 60] and divide 1440 evenly");
        }
        if (retention.archiveMaximumFutureSkewMinutes < 0 || retention.archiveMaximumFutureSkewMinutes > 15) {
            throw new IllegalArgumentException("archiveMaximumFutureSkewMinutes must be between 0 and 15");
        }
        if (retention.archiveParquetPrimaryIntervalMinutes < 1
                || retention.archiveMaximumStagePartitionsPerCycle < 1
                || retention.archiveIntervalMinutes < 1
                || retention.archiveMaximumGenerationsPerCycle < 1
                || retention.archiveMaximumVerificationsPerCycle < 1
                || retention.archiveMaximumDeletionsPerCycle < 1
                || retention.archiveMaximumCycleMinutes < 1) {
            throw new IllegalArgumentException("Archive cycle limits and intervals must be at least 1");
        }
        if (retention.archiveRollbackGraceDays < 0) {
            throw new IllegalArgumentException("archiveRollbackGraceDays must be zero or positive");
        }
    }

    private static boolean containsControlChar(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private OSCARServiceConfig resolveOscarConfig() {
        if (oscarConfig != null)
            return oscarConfig;
        if (reg == null)
            return null;
        var modules = reg.getLoadedModules(OSCARServiceModule.class);
        if (modules != null && !modules.isEmpty())
            return modules.iterator().next().getConfiguration();
        return null;
    }

    void syncRetentionPolicyFromModules() {
        SpreadsheetParser.RetentionPolicyConfig retention = parser.getRetentionPolicyConfig();
        retention.readFromOscarConfig(resolveOscarConfig());
        if (reg != null) {
            for (IModule<?> module : reg.getLoadedModules()) {
                Object cfg = module.getConfiguration();
                if (cfg == null)
                    continue;
                String className = cfg.getClass().getName();
                if ("com.botts.impl.service.dailyfile.DailyFileJournalServiceConfig".equals(className)) {
                    readDailyFileConfig(cfg, retention);
                } else if ("org.sensorhub.impl.database.system.SystemDriverDatabaseConfig".equals(className)) {
                    Object dbConfig = getFieldValue(cfg, "dbConfig");
                    if (dbConfig != null)
                        readArchiveConfig(getFieldValue(dbConfig, "archive"), retention);
                } else if ("org.sensorhub.impl.datastore.postgis.database.OscarTieredObsSystemDatabaseConfig".equals(className)) {
                    readArchiveConfig(getFieldValue(cfg, "archive"), retention);
                }
            }
        }
        if (TrainingSandboxEnvironment.isSandboxMode()) {
            retention.archiveEnabled = true;
        }
    }

    void applyRetentionPolicyToModules() {
        SpreadsheetParser.RetentionPolicyConfig retention = parser.getRetentionPolicyConfig();
        OSCARServiceConfig oscarCfg = resolveOscarConfig();
        validateRetentionPolicy(retention, oscarCfg, hasActiveTieredArchive(reg));
        String preservedStoragePath = (oscarCfg != null && oscarCfg.storagePressureRetentionConfig != null)
                ? oscarCfg.storagePressureRetentionConfig.storagePath
                : null;
        retention.applyToOscarConfig(oscarCfg);
        if (oscarCfg != null && oscarCfg.storagePressureRetentionConfig != null && preservedStoragePath != null) {
            oscarCfg.storagePressureRetentionConfig.storagePath = preservedStoragePath;
        }
        if (reg == null)
            return;
        for (IModule<?> module : reg.getLoadedModules()) {
            Object cfg = module.getConfiguration();
            if (cfg == null)
                continue;
            String className = cfg.getClass().getName();
            if ("com.botts.impl.service.dailyfile.DailyFileJournalServiceConfig".equals(className)) {
                writeDailyFileConfig(cfg, retention);
            } else if ("org.sensorhub.impl.database.system.SystemDriverDatabaseConfig".equals(className)) {
                Object dbConfig = getFieldValue(cfg, "dbConfig");
                if (dbConfig != null)
                    writeArchiveConfig(getFieldValue(dbConfig, "archive"), retention);
            } else if ("org.sensorhub.impl.datastore.postgis.database.OscarTieredObsSystemDatabaseConfig".equals(className)) {
                writeArchiveConfig(getFieldValue(cfg, "archive"), retention);
            }
        }
    }

    private static void readDailyFileConfig(Object cfg, SpreadsheetParser.RetentionPolicyConfig retention) {
        Object mode = getFieldValue(cfg, "dailyFileObservationMode");
        if (mode != null)
            retention.dailyFileObservationMode = mode.toString();
        Object days = getFieldValue(cfg, "sealedJournalRetentionDays");
        if (days instanceof Number number)
            retention.sealedJournalRetentionDays = number.intValue();
        Object backup = getFieldValue(cfg, "requireBackupBeforeSealedJournalDeletion");
        if (backup instanceof Boolean bool)
            retention.requireBackupBeforeSealedJournalDeletion = bool;
    }

    private static void writeDailyFileConfig(Object cfg, SpreadsheetParser.RetentionPolicyConfig retention) {
        setEnumFieldValue(cfg, "dailyFileObservationMode", retention.dailyFileObservationMode);
        setFieldValue(cfg, "sealedJournalRetentionDays", retention.sealedJournalRetentionDays);
        setFieldValue(cfg, "requireBackupBeforeSealedJournalDeletion", retention.requireBackupBeforeSealedJournalDeletion);
    }

    private static void readArchiveConfig(Object archive, SpreadsheetParser.RetentionPolicyConfig retention) {
        if (archive == null)
            return;
        if (getFieldValue(archive, "enabled") instanceof Boolean b)
            retention.archiveEnabled = b;
        Object mode = getFieldValue(archive, "storageMode");
        if (mode != null)
            retention.archiveStorageMode = mode.toString();
        if (getFieldValue(archive, "hotRetentionDays") instanceof Number n)
            retention.archiveHotRetentionDays = n.intValue();
        if (getFieldValue(archive, "parquetPrimaryArchiveDelayMinutes") instanceof Number n)
            retention.archiveParquetPrimaryDelayMinutes = n.intValue();
        if (getFieldValue(archive, "immutableStageWindowMinutes") instanceof Number n)
            retention.archiveImmutableStageWindowMinutes = n.intValue();
        if (getFieldValue(archive, "maximumFuturePhenomenonSkewMinutes") instanceof Number n)
            retention.archiveMaximumFutureSkewMinutes = n.intValue();
        if (getFieldValue(archive, "parquetPrimaryIntervalMinutes") instanceof Number n)
            retention.archiveParquetPrimaryIntervalMinutes = n.intValue();
        if (getFieldValue(archive, "maximumStagePartitionsPerCycle") instanceof Number n)
            retention.archiveMaximumStagePartitionsPerCycle = n.intValue();
        if (getFieldValue(archive, "intervalMinutes") instanceof Number n)
            retention.archiveIntervalMinutes = n.intValue();
        if (getFieldValue(archive, "maximumGenerationsPerCycle") instanceof Number n)
            retention.archiveMaximumGenerationsPerCycle = n.intValue();
        if (getFieldValue(archive, "maximumVerificationsPerCycle") instanceof Number n)
            retention.archiveMaximumVerificationsPerCycle = n.intValue();
        if (getFieldValue(archive, "maximumDeletionsPerCycle") instanceof Number n)
            retention.archiveMaximumDeletionsPerCycle = n.intValue();
        if (getFieldValue(archive, "maximumCycleMinutes") instanceof Number n)
            retention.archiveMaximumCycleMinutes = n.intValue();
        if (getFieldValue(archive, "rollbackGraceDays") instanceof Number n)
            retention.archiveRollbackGraceDays = n.intValue();
        if (getFieldValue(archive, "deleteHotAfterArchive") instanceof Boolean b)
            retention.archiveDeleteHotAfterArchive = b;
    }

    private static void writeArchiveConfig(Object archive, SpreadsheetParser.RetentionPolicyConfig retention) {
        if (archive == null)
            return;
        boolean effectiveEnabled = !TrainingSandboxEnvironment.isSandboxMode() && retention.archiveEnabled;
        setFieldValue(archive, "enabled", effectiveEnabled);
        setEnumFieldValue(archive, "storageMode", retention.archiveStorageMode);
        setFieldValue(archive, "hotRetentionDays", retention.archiveHotRetentionDays);
        setFieldValue(archive, "parquetPrimaryArchiveDelayMinutes", retention.archiveParquetPrimaryDelayMinutes);
        setFieldValue(archive, "immutableStageWindowMinutes", retention.archiveImmutableStageWindowMinutes);
        setFieldValue(archive, "maximumFuturePhenomenonSkewMinutes", retention.archiveMaximumFutureSkewMinutes);
        setFieldValue(archive, "parquetPrimaryIntervalMinutes", retention.archiveParquetPrimaryIntervalMinutes);
        setFieldValue(archive, "maximumStagePartitionsPerCycle", retention.archiveMaximumStagePartitionsPerCycle);
        setFieldValue(archive, "intervalMinutes", retention.archiveIntervalMinutes);
        setFieldValue(archive, "maximumGenerationsPerCycle", retention.archiveMaximumGenerationsPerCycle);
        setFieldValue(archive, "maximumVerificationsPerCycle", retention.archiveMaximumVerificationsPerCycle);
        setFieldValue(archive, "maximumDeletionsPerCycle", retention.archiveMaximumDeletionsPerCycle);
        setFieldValue(archive, "maximumCycleMinutes", retention.archiveMaximumCycleMinutes);
        setFieldValue(archive, "rollbackGraceDays", retention.archiveRollbackGraceDays);
        setFieldValue(archive, "deleteHotAfterArchive", retention.archiveDeleteHotAfterArchive);
    }

    private static Object getFieldValue(Object target, String fieldName) {
        try {
            Field field = target.getClass().getField(fieldName);
            return field.get(target);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private static void setFieldValue(Object target, String fieldName, Object value) {
        try {
            Field field = target.getClass().getField(fieldName);
            field.set(target, value);
        } catch (ReflectiveOperationException ignored) {
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void setEnumFieldValue(Object target, String fieldName, String enumConstant) {
        if (enumConstant == null || enumConstant.isBlank())
            return;
        try {
            Field field = target.getClass().getField(fieldName);
            Class<?> type = field.getType();
            if (type.isEnum()) {
                field.set(target, Enum.valueOf((Class<Enum>) type, enumConstant.trim().toUpperCase()));
            }
        } catch (ReflectiveOperationException | IllegalArgumentException ignored) {
        }
    }

    public void loadModules(Collection<LaneConfig> laneConfigs) throws SensorHubException {
        // Filter out lanes with existing UIDs
        var existingLanes = reg.getLoadedModules(LaneSystem.class);
        var newLanes = laneConfigs.stream()
                .filter(laneConfig ->
                        existingLanes.stream().noneMatch(existingLane ->
                                Objects.equals(existingLane.getConfiguration().uniqueID, laneConfig.uniqueID)
                        )
                )
                .toList();

        for (var config : newLanes) {
            try {
                reg.loadModuleAsync(config, (event) -> {
                    if (event instanceof ModuleEvent moduleEvent) {
                        if (moduleEvent.getType() == ModuleEvent.Type.ERROR) {
                            if (moduleEvent.getError() != null) {
                                if (moduleEvent.getModule() != null && moduleEvent.getModule().getName() != null) {
                                    logger.warn("Could not import module: {}", moduleEvent.getModule().getName(), moduleEvent.getError());
                                } else {
                                    logger.warn("Could not import module", moduleEvent.getError());
                                }
                            } else {
                                logger.warn("Could not import module");
                            }
                        }
                    }
                });
            } catch (SensorHubException e) {
                logger.warn("Could not import module {}", config.name);
            }
        }

        logger.info("{} new lanes were loaded", newLanes.size());
    }

}
