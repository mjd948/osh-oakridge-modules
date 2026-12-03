/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.system.lane;

import com.botts.impl.system.lane.config.LaneConfig;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.impl.module.ModuleConfigJsonFile;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class OcrConfigurationTest {
    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void savesLaneThresholdAndDefaultsOlderConfigurationsWithoutTheField() throws Exception {
        Path configFile = temporaryFolder.newFile("config.json").toPath();
        Files.writeString(configFile, "[]");
        LaneConfig lane = new LaneConfig();
        lane.id = "ocr-config-test";
        lane.ocrConfig.uprightContainerConfidence = 0.93;
        ModuleConfigJsonFile repository = new ModuleConfigJsonFile(configFile.toString(), false);
        repository.add(lane);
        repository.commit();

        LaneConfig reloaded = (LaneConfig) new ModuleConfigJsonFile(configFile.toString(), false).get(lane.id);
        assertEquals(0.93, reloaded.ocrConfig.uprightContainerConfidence, 0.0);
        LaneConfig cloned = (LaneConfig) reloaded.clone();
        assertEquals(0.93, cloned.ocrConfig.uprightContainerConfidence, 0.0);
        cloned.ocrConfig.uprightContainerConfidence = 0.71;
        assertEquals(0.93, reloaded.ocrConfig.uprightContainerConfidence, 0.0);

        String saved = Files.readString(configFile);
        assertTrue(saved.contains("\"uprightContainerConfidence\""));
        Files.writeString(configFile, saved.replaceAll(",?\\s*\"uprightContainerConfidence\"\\s*:\\s*0\\.93", ""));
        LaneConfig upgraded = (LaneConfig) new ModuleConfigJsonFile(configFile.toString(), false).get(lane.id);
        assertEquals(0.85, upgraded.ocrConfig.uprightContainerConfidence, 0.0);
    }
}
