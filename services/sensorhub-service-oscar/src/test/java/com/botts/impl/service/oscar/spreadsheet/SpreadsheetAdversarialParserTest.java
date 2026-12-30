/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.spreadsheet;

import com.botts.impl.service.bucket.filesystem.FileSystemBucketStore;
import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.retention.StoragePressureRetentionConfig;
import com.botts.impl.service.oscar.video.VideoRetentionConfig;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.Assert.*;

/**
 * Adversarial parser tests for CSV lane and retention configuration imports
 * ({@link SpreadsheetParser} and {@link SpreadsheetHandler}).
 */
public class SpreadsheetAdversarialParserTest {

    private static final String LEGACY_HEADER =
            "Name,UniqueID,AutoStart,Latitude,Longitude,RPMConfigType,RPMHost,RPMPort,"
                    + "AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,"
                    + "CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void rejectsOversizedCsvExceeding16MiBInParserAndHandler() throws Exception {
        SpreadsheetParser parser = new SpreadsheetParser();
        String giantCsv = LEGACY_HEADER + "\n#" + "X".repeat(SpreadsheetParser.MAX_CSV_BYTES + 1024);
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(giantCsv));

        FileSystemBucketStore store = new FileSystemBucketStore(tmp.newFolder("csv-buckets").toPath());
        SpreadsheetHandler handler = new SpreadsheetHandler(null, store,
                LoggerFactory.getLogger(SpreadsheetAdversarialParserTest.class));
        byte[] giantBytes = new byte[SpreadsheetParser.MAX_CSV_BYTES + 1024];
        java.util.Arrays.fill(giantBytes, (byte) 'A');
        store.putObject(SpreadsheetHandler.SPREADSHEET_BUCKET, "giant.csv",
                new ByteArrayInputStream(giantBytes), Map.of());
        assertFalse("handleFile must reject > 16 MiB CSV cleanly", handler.handleFile("giant.csv"));
    }

    @Test
    public void rejectsExcessiveLanesCamerasLineLengthAndWebRelayDirectives() {
        SpreadsheetParser parser = new SpreadsheetParser();

        // > 500 lanes
        StringBuilder tooManyLanes = new StringBuilder(LEGACY_HEADER).append('\n');
        for (int i = 0; i < SpreadsheetParser.MAX_LANES + 1; i++) {
            tooManyLanes.append("Lane").append(i).append(",uid-").append(i)
                    .append(",false,35.0,-84.0,RS350,127.0.0.1,1601,,,,,,Axis,127.0.0.1,,H264,u,p\n");
        }
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(tooManyLanes.toString()));

        // > 32 camera groups in header
        StringBuilder tooManyCams = new StringBuilder(
                "Name,UniqueID,AutoStart,Latitude,Longitude,RPMConfigType,RPMHost,RPMPort,"
                        + "AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth");
        for (int c = 0; c <= SpreadsheetParser.MAX_CAMERAS_PER_LANE; c++) {
            tooManyCams.append(",CameraType").append(c)
                    .append(",CameraHost").append(c)
                    .append(",CameraPath").append(c)
                    .append(",Codec").append(c)
                    .append(",Username").append(c)
                    .append(",Password").append(c);
        }
        assertThrows(IllegalArgumentException.class, () -> parser.validateHeader(tooManyCams.toString()));

        // > 32 KiB line
        String hugeLine = LEGACY_HEADER + "\n#" + "A".repeat(SpreadsheetParser.MAX_LINE_LENGTH + 1) + "\n";
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(hugeLine));

        // > 10,000 #WEBRELAY directives
        StringBuilder tooManyRelays = new StringBuilder(LEGACY_HEADER).append('\n');
        for (int i = 0; i < SpreadsheetParser.MAX_WEBRELAY_DIRECTIVES + 1; i++) {
            tooManyRelays.append("#WEBRELAY,uid-1,enabled,true\n");
        }
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(tooManyRelays.toString()));
    }

    @Test
    public void rejectsBlankDuplicateControlCharAndOutOfRangeLaneFields() {
        SpreadsheetParser parser = new SpreadsheetParser();

        // Blank Name
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(
                LEGACY_HEADER + "\n,uid-1,false,35.0,-84.0,RS350,127.0.0.1,1601,,,,,,Axis,127.0.0.1,,H264,u,p\n"));

        // Blank UniqueID
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(
                LEGACY_HEADER + "\nLane1,,false,35.0,-84.0,RS350,127.0.0.1,1601,,,,,,Axis,127.0.0.1,,H264,u,p\n"));

        // Duplicate UniqueID within same CSV
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(
                LEGACY_HEADER + "\n"
                        + "Lane1,dup-uid,false,35.0,-84.0,RS350,127.0.0.1,1601,,,,,,Axis,127.0.0.1,,H264,u,p\n"
                        + "Lane2,dup-uid,false,35.0,-84.0,RS350,127.0.0.1,1602,,,,,,Axis,127.0.0.1,,H264,u,p\n"));

        // Control chars / null bytes in Name & UniqueID
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(
                LEGACY_HEADER + "\nLane\0Bad,uid-1,false,35.0,-84.0,RS350,127.0.0.1,1601,,,,,,Axis,127.0.0.1,,H264,u,p\n"));
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(
                LEGACY_HEADER + "\nLane1,uid\u0007bad,false,35.0,-84.0,RS350,127.0.0.1,1601,,,,,,Axis,127.0.0.1,,H264,u,p\n"));

        // Out-of-range lat/lon/NaN/Infinity
        for (String[] coords : new String[][]{
                {"91.0", "-84.0"}, {"-91.0", "-84.0"}, {"35.0", "181.0"}, {"35.0", "-181.0"},
                {"NaN", "-84.0"}, {"Infinity", "-84.0"}, {"35.0", ""}}) {
            String csv = LEGACY_HEADER + "\nLane1,uid-1,false," + coords[0] + "," + coords[1]
                    + ",RS350,127.0.0.1,1601,,,,,,Axis,127.0.0.1,,H264,u,p\n";
            assertThrows("Coords (" + coords[0] + "," + coords[1] + ") must be rejected",
                    IllegalArgumentException.class, () -> parser.deserialize(csv));
        }

        // Out-of-range RPM port (0, -1, 65536) and whitespace in host
        for (String port : new String[]{"0", "-1", "65536"}) {
            String csv = LEGACY_HEADER + "\nLane1,uid-1,false,35.0,-84.0,RS350,127.0.0.1," + port
                    + ",,,,,,Axis,127.0.0.1,,H264,u,p\n";
            assertThrows("Port " + port + " must be rejected",
                    IllegalArgumentException.class, () -> parser.deserialize(csv));
        }
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(
                LEGACY_HEADER + "\nLane1,uid-1,false,35.0,-84.0,RS350,127.0.0.1 bad,1601,,,,,,Axis,127.0.0.1,,H264,u,p\n"));

        // Blank CameraHost0 (regression for old `if (host != null)` bug!)
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(
                LEGACY_HEADER + "\nLane1,uid-1,false,35.0,-84.0,RS350,127.0.0.1,1601,,,,,,Axis,,,H264,u,p\n"));

        // Invalid Aspect address range (negative start or start > end)
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(
                LEGACY_HEADER + "\nLane1,uid-1,false,35.0,-84.0,Aspect,127.0.0.1,502,-1,32,,,,Axis,127.0.0.1,,H264,u,p\n"));
        assertThrows(IllegalArgumentException.class, () -> parser.deserialize(
                LEGACY_HEADER + "\nLane1,uid-1,false,35.0,-84.0,Aspect,127.0.0.1,502,40,10,,,,Axis,127.0.0.1,,H264,u,p\n"));

        // Invalid Rapiscan laneWidth (negative / NaN / Infinity)
        for (String badWidth : new String[]{"-1.5", "NaN", "Infinity"}) {
            assertThrows(IllegalArgumentException.class, () -> parser.deserialize(
                    LEGACY_HEADER + "\nLane1,uid-1,false,35.0,-84.0,Rapiscan,127.0.0.1,1601,,,true,true,"
                            + badWidth + ",Axis,127.0.0.1,,H264,u,p\n"));
        }
    }

    @Test
    public void rejectsInvalidWebRelayDirectivesAndRetentionPolicyBounds() {
        SpreadsheetParser parser = new SpreadsheetParser();
        String baseLane = LEGACY_HEADER + "\nLane1,uid-1,false,35.0,-84.0,RS350,127.0.0.1,1601,,,,,,Axis,127.0.0.1,,H264,u,p\n";

        for (String badDirective : List.of(
                "#WEBRELAY,uid-1,alarmPulseSeconds,0\n",
                "#WEBRELAY,uid-1,alarmPulseSeconds,301\n",
                "#WEBRELAY,uid-1,pollIntervalSeconds,1\n",
                "#WEBRELAY,uid-1,pollIntervalSeconds,301\n",
                "#WEBRELAY,uid-1,primaryPort,0\n",
                "#WEBRELAY,uid-1,primaryPort,70000\n",
                "#WEBRELAY,uid-1,primaryHost,10.0.0.1 evil\n",
                "#WEBRELAY,uid-1,primaryHost,10.0.0.1\0bad\n")) {
            assertThrows("Directive '" + badDirective + "' must be rejected",
                    IllegalArgumentException.class, () -> parser.deserialize(baseLane + badDirective));
        }

        // Verify EVERY closed non-negative/positive retention bound in SpreadsheetHandler.validateRetentionPolicy
        List<Consumer<SpreadsheetParser.RetentionPolicyConfig>> invalidMutations = List.of(
                r -> r.maximumCatchUpHours = 0,
                r -> r.lateArrivalOverlapHours = -1,
                r -> r.lateArrivalScanPeriodMinutes = 0,
                r -> r.lateArrivalCatchUpHours = 0,
                r -> r.reconciliationCatchUpHours = 0,
                r -> r.reconciliationPeriodHours = 0,
                r -> r.occupancyStreamRefreshMinutes = 0,
                r -> r.maintenanceWorkLimit = 0,
                r -> r.metadataReclamationWorkLimit = 0,
                r -> r.sourceRollbackGraceHours = -1,
                r -> r.secondaryFrameRetentionDays = -1,
                r -> r.storagePressureCheckPeriodMinutes = 0,
                r -> r.storagePressureMinimumObjectAgeMinutes = -1,
                r -> r.storagePressureMaximumMediaSetsPerCycle = 0,
                r -> r.storagePressureOcrCropRetentionDays = -1,
                r -> r.dailyFilePurgeWorkLimit = 0,
                r -> r.connectionStatusRetentionHours = -1,
                r -> r.archiveHotRetentionDays = -1,
                r -> r.archiveIntervalMinutes = 0,
                r -> r.archiveMaximumDeletionsPerCycle = 0,
                r -> r.archiveRollbackGraceDays = -1
        );
        for (int i = 0; i < invalidMutations.size(); i++) {
            SpreadsheetParser.RetentionPolicyConfig cfg = new SpreadsheetParser.RetentionPolicyConfig();
            invalidMutations.get(i).accept(cfg);
            assertThrows("Mutation #" + i + " must fail validateRetentionPolicy",
                    IllegalArgumentException.class,
                    () -> SpreadsheetHandler.validateRetentionPolicy(cfg, null, true));
        }
    }

    @Test
    public void atomicValidateBeforePersistLeavesLiveOscarConfigAndParserUnchangedOnFailure() throws Exception {
        OSCARServiceConfig liveConfig = new OSCARServiceConfig();
        liveConfig.videoRetentionConfig = new VideoRetentionConfig();
        liveConfig.videoRetentionConfig.secondaryFrameRetentionDays = 30;
        liveConfig.videoRetentionConfig.jpegQuality = 85;
        liveConfig.storagePressureRetentionConfig = new StoragePressureRetentionConfig();
        liveConfig.storagePressureRetentionConfig.storagePath = "files";

        FileSystemBucketStore store = new FileSystemBucketStore(tmp.newFolder("atomic-csv").toPath());
        SpreadsheetHandler handler = new SpreadsheetHandler(null, store,
                LoggerFactory.getLogger(SpreadsheetAdversarialParserTest.class), liveConfig);
        handler.getParser().getRetentionPolicyConfig().secondaryFrameRetentionDays = 30;
        handler.getParser().getRetentionPolicyConfig().jpegQuality = 85;

        // Valid #RETENTION overrides followed by an invalid lane (blank CameraHost0)
        String mixedInvalidLaneCsv = "#RETENTION,SecondaryFrameRetentionDays,77\n"
                + "#RETENTION,JpegQuality,92\n"
                + LEGACY_HEADER + "\n"
                + "Lane1,uid-1,false,35.0,-84.0,RS350,127.0.0.1,1601,,,,,,Axis,,,H264,u,p\n";

        // Direct parser call must NOT mutate parser.getRetentionPolicyConfig()
        assertThrows(IllegalArgumentException.class, () -> handler.getParser().deserialize(mixedInvalidLaneCsv));
        assertEquals(30, handler.getParser().getRetentionPolicyConfig().secondaryFrameRetentionDays);
        assertEquals(85, handler.getParser().getRetentionPolicyConfig().jpegQuality);

        // Handler importCsvContent must NOT mutate live OSCARServiceConfig or parser retention config
        assertThrows(IllegalArgumentException.class, () -> handler.importCsvContent(mixedInvalidLaneCsv));
        assertEquals(30, liveConfig.videoRetentionConfig.secondaryFrameRetentionDays);
        assertEquals(85, liveConfig.videoRetentionConfig.jpegQuality);
        assertEquals(30, handler.getParser().getRetentionPolicyConfig().secondaryFrameRetentionDays);
        assertEquals(85, handler.getParser().getRetentionPolicyConfig().jpegQuality);

        // Valid lane + invalid #RETENTION bound must also leave live OSCARServiceConfig & parser unchanged
        String mixedInvalidRetentionCsv = "#RETENTION,SecondaryFrameRetentionDays,77\n"
                + "#RETENTION,MaintenanceWorkLimit,-5\n"
                + LEGACY_HEADER + "\n"
                + "Lane1,uid-1,false,35.0,-84.0,RS350,127.0.0.1,1601,,,,,,Axis,127.0.0.1,,H264,u,p\n";
        assertThrows(IllegalArgumentException.class, () -> handler.importCsvContent(mixedInvalidRetentionCsv));
        assertEquals(30, liveConfig.videoRetentionConfig.secondaryFrameRetentionDays);
        assertEquals(30, handler.getParser().getRetentionPolicyConfig().secondaryFrameRetentionDays);
    }

    @Test
    public void sandboxExportForcesValidArchiveEnabledWhileProductionValidatorStaysStrict() throws Exception {
        FileSystemBucketStore store = new FileSystemBucketStore(tmp.newFolder("sandbox-csv-rt").toPath());
        SpreadsheetHandler handler = new SpreadsheetHandler(null, store,
                LoggerFactory.getLogger(SpreadsheetAdversarialParserTest.class), new OSCARServiceConfig());
        handler.getParser().getRetentionPolicyConfig().archiveEnabled = false;

        System.setProperty(com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");
        try {
            handler.syncRetentionPolicyFromModules();
            assertTrue("Sandbox CSV export must emit archiveEnabled=true for valid round-trip",
                    handler.getParser().getRetentionPolicyConfig().archiveEnabled);
            SpreadsheetHandler.validateRetentionPolicy(handler.getParser().getRetentionPolicyConfig(), null, true);

            // Production safety invariant in validateRetentionPolicy() remains strictly enforced
            SpreadsheetParser.RetentionPolicyConfig disabled = new SpreadsheetParser.RetentionPolicyConfig();
            disabled.archiveEnabled = false;
            assertThrows(IllegalArgumentException.class,
                    () -> SpreadsheetHandler.validateRetentionPolicy(disabled, null, true));
        } finally {
            System.clearProperty(com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment.PROP_SANDBOX_MODE);
        }
    }
}
