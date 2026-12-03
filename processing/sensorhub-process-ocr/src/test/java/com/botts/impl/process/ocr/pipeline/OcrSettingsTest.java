/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.process.ocr.pipeline;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OcrSettingsTest {
    private OcrSettings settings(double rotationThreshold) {
        return new OcrSettings(Path.of("models/ocr"), true, true, 6,
                0.50, 0.60, 0, 0, rotationThreshold);
    }

    @Test
    void preservesDefaultForExistingCallersAndBoundsConfiguredThreshold() {
        assertEquals(0.85, new OcrSettings(Path.of("models/ocr"), 6, 0.50, 0, 0)
                .uprightContainerConfidence());
        assertEquals(0.93, settings(0.93).uprightContainerConfidence());
        assertEquals(0.0, settings(-1).uprightContainerConfidence());
        assertEquals(1.0, settings(2).uprightContainerConfidence());
        assertEquals(0.85, settings(Double.NaN).uprightContainerConfidence());
        assertEquals(0.85, settings(Double.POSITIVE_INFINITY).uprightContainerConfidence());
    }
}
