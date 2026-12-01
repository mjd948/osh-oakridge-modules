/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.process.ocr.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlateHeuristicsTest {

    @Test
    void normalizesValidAlphanumericPlates() {
        assertEquals("ABC1234", PlateHeuristics.normalizePlate("ABC-1234").orElse(""));
        assertEquals("7B9421", PlateHeuristics.normalizePlate("7B9 421").orElse(""));
    }

    @Test
    void rejectsTimestampsStopWordsAndIsoContainers() {
        assertTrue(PlateHeuristics.normalizePlate("20261114").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("ABCDEFG").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("CAMERA01").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("CH01").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("CSQU3054383").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("45C1P").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("22G10").isEmpty());
        assertEquals("SRG195", PlateHeuristics.normalizePlate("SRG 195").orElse(""));
        assertEquals("TS2103", PlateHeuristics.normalizePlate("TS2103").orElse(""));
        assertEquals("47BGR9", PlateHeuristics.normalizePlate("47-BGR-9").orElse(""));
        assertEquals("CN677008", PlateHeuristics.normalizePlate("CN 677008").orElse(""));

        // Reject roadside/terminal signage and clipped right-hand container serial fragments
        assertTrue(PlateHeuristics.normalizePlate("101 Ring").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("S101Ring").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("10ing").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("TERMIN10").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("ERMIN10").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("9DANGER").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("K514 097").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("0113024P").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("45G181").isEmpty());

        // Reject container mass/capacity stencils and truncated known-BIC container prefixes
        assertTrue(PlateHeuristics.normalizePlate("50KGS").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("7201LBS").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("32500KG").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("2700CUFT").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("GLDU9617").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("TEMU3287").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("MRSU539E").isEmpty());
        assertTrue(PlateHeuristics.normalizePlate("U2812370").isEmpty());
    }
}
