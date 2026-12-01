/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.process.ocr.domain;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class Iso6346Test {

    @Test
    void computesAndValidatesStandardCheckDigit() {
        assertEquals(3, Iso6346.computeCheckDigit("CSQU305438"));
        assertTrue(Iso6346.isValid("CSQU3054383"));
        assertFalse(Iso6346.isValid("CSQU3054384"));
    }

    @Test
    void coercesAmbiguousLettersAndDigitsByPosition() {
        Optional<Iso6346.Match> match = Iso6346.extractBest("CS0U 3O5438 3");
        assertTrue(match.isPresent());
        assertEquals("CSQU3054383", match.get().compact());
        assertEquals("CSQU 305438 3", match.get().formatted());
        assertTrue(match.get().checksumValid());
        assertFalse(match.get().checkDigitRepaired());
    }

    @Test
    void stripsBurnedInTimestampsBeforeContainerExtraction() {
        Optional<Iso6346.Match> match = Iso6346.extractBest("2026-11-14 00:25:12 CSQU 305438 3 CAM01");
        assertTrue(match.isPresent());
        assertEquals("CSQU3054383", match.get().compact());
        assertTrue(match.get().checksumValid());
    }

    @Test
    void repairsMissingBoxedCheckDigitWhenTenCharPrefixReadCleanly() {
        Optional<Iso6346.Match> match = Iso6346.extractBest("CSQU 305438");
        assertTrue(match.isPresent());
        assertEquals("CSQU3054383", match.get().compact());
        assertTrue(match.get().checksumValid());
        assertTrue(match.get().checkDigitRepaired());
    }

    @Test
    void rejectsDigitCoercedCategoryWhenCheckDigitDoesNotValidate() {
        // '0' at position 3 would coerce to 'U', and check digit '9' is wrong (expected '4'):
        // must be rejected so random alphanumeric strings do not masquerade as containers.
        Optional<Iso6346.Match> match = Iso6346.extractBest("ABC01234569");
        assertTrue(match.isEmpty());
    }

    @Test
    void repairsSingleCharBicOwnerConfusionAgainstPrintedCheckDigitWithoutOverwritingSerialErrors() {
        // Printed check digit validates unique BIC owner neighbor: C->G, A->R, M->N, W->M
        assertEquals("EGHU9179570", Iso6346.extractBest("ECHU 917957 0").orElseThrow().compact());
        assertFalse(Iso6346.extractBest("ECHU 917957 0").orElseThrow().checkDigitRepaired());

        assertEquals("PGRU4136576", Iso6346.extractBest("PCRU413657 6").orElseThrow().compact());
        assertEquals("MRKU5229117", Iso6346.extractBest("MAKU 5229117").orElseThrow().compact());
        assertEquals("CSNU7993584", Iso6346.extractBest("CSMU 799358 4").orElseThrow().compact());
        assertEquals("MSKU6956025", Iso6346.extractBest("WSKU 6956025").orElseThrow().compact());
        assertEquals("ECBU4571357", Iso6346.extractBest("45 ECBU 1457135 7").orElseThrow().compact());

        // Serial digit misread with a printed 11th check digit must NOT overwrite the 11th digit
        Optional<Iso6346.Match> serialMisread = Iso6346.extractBest("NYKU1632774");
        assertTrue(serialMisread.isPresent());
        assertEquals("NYKU1632774", serialMisread.get().compact());
        assertFalse(serialMisread.get().checksumValid());

        // Serial digit misread as category letter 'Z' right after a known BIC prefix ("TGHU")
        // must NOT slide 1 char into "GHUZ..." and synthesize a phantom check digit
        Optional<Iso6346.Match> shiftedBicMisread = Iso6346.extractBest("TGHU Z87487 5");
        assertTrue(shiftedBicMisread.isPresent());
        assertEquals("TGHU2874875", shiftedBicMisread.get().compact());
        assertFalse(shiftedBicMisread.get().checksumValid());

        Optional<Iso6346.Match> shiftedBicExtended = Iso6346.extractBest("TGHU Z87487 5 I");
        assertTrue(shiftedBicExtended.isPresent());
        assertEquals("TGHU2874875", shiftedBicExtended.get().compact());
        assertFalse(shiftedBicExtended.get().checksumValid());

        // Leading noise character before a known BIC prefix still extracts the valid container ID
        Optional<Iso6346.Match> leadingNoise = Iso6346.extractBest("XTGHU 887674 3");
        assertTrue(leadingNoise.isPresent());
        assertEquals("TGHU8876743", leadingNoise.get().compact());
        assertTrue(leadingNoise.get().checksumValid());
        assertFalse(leadingNoise.get().checkDigitRepaired());
    }

    @Test
    void stripsPhoneNumbersMaxGrossStencilsAndTrailingIsoSizeCodes() {
        assertTrue(Iso6346.extractBest("Tel: +31 (0)10-820 0700").isEmpty());
        assertTrue(Iso6346.extractBest("MAX.GROSS 1480KG").isEmpty());
        assertTrue(Iso6346.extractBest("MAXCROSS3.488S").isEmpty());

        // Trailing 45G1 size code must not append '4' as a bogus 11th check digit
        Optional<Iso6346.Match> withSizeStencil = Iso6346.extractBest("OOCU 817116 45G1");
        assertTrue(withSizeStencil.isPresent());
        assertEquals("OOCU8171166", withSizeStencil.get().compact());
        assertTrue(withSizeStencil.get().checkDigitRepaired());

        // Burned-in Axis/Bosch English month-day-year camera OSD banners must NEVER collapse
        // into phantom container IDs like DAPR1520265 ("ed Apr 15 17:15:41 2026").
        assertTrue(Iso6346.extractBest("ed Apr 15 17:15:41 2026").isEmpty());
        assertTrue(Iso6346.extractBest("Wed Apr 15 17:15:41 2026").isEmpty());
        assertTrue(Iso6346.extractBest("L102 TOP CAM 2026-03-28 23:42:29").isEmpty());
        assertTrue(Iso6346.extractBest("L105 Top Cam 2026-03-28 08:04:08 AM").isEmpty());
        assertTrue(Iso6346.extractBest("MAX, GROSS 31.480").isEmpty());
        assertTrue(Iso6346.extractBest("MAXI GROSS 30480 kg").isEmpty());
        assertTrue(Iso6346.extractBest("HAMMAR 267145 9").isEmpty());
    }
}
