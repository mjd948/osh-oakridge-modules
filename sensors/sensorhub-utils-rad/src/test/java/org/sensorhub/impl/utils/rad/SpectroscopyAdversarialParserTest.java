/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package org.sensorhub.impl.utils.rad;

import gov.sandia.specutils.ParserType;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.impl.utils.rad.cambio.CambioConverter;
import org.sensorhub.impl.utils.rad.cambio.CambioException;
import org.sensorhub.impl.utils.rad.output.N42Output;
import org.sensorhub.impl.utils.rad.webid.WebIdAnalyzer;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

/**
 * Adversarial parser tests for IAEA {@code .spe}, ORTEC {@code .chn}, RadComm {@code <RadSamplerData>},
 * {@link CambioConverter} pre-JNI &amp; temp-file boundaries, and {@link WebIdAnalyzer#trimMultiSampleN42}
 * linear-time ReDoS immunity.
 */
public class SpectroscopyAdversarialParserTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void rejectsSpeWithExcessiveChannelsOrLines() {
        // > 65,536 channels
        StringBuilder tooManyChannels = new StringBuilder("$MEAS_TIM:\n60 60\n$DATA:\n0 65536\n");
        for (int i = 0; i < N42Output.MAX_EXPANDED_CHANNELS + 1; i++) {
            tooManyChannels.append("1 ");
            if ((i & 31) == 31) {
                tooManyChannels.append('\n');
            }
        }
        assertThrows(IllegalArgumentException.class, () ->
                WebIdAnalyzer.convertIaeaSpeToN42(tooManyChannels.toString(), "huge-ch.spe"));

        // > 131,072 lines
        StringBuilder tooManyLines = new StringBuilder("$MEAS_TIM:\n60 60\n$DATA:\n0 1\n");
        for (int i = 0; i < WebIdAnalyzer.MAX_SPE_LINES + 5; i++) {
            tooManyLines.append('\n');
        }
        tooManyLines.append("10\n20\n");
        assertThrows(IllegalArgumentException.class, () ->
                WebIdAnalyzer.convertIaeaSpeToN42(tooManyLines.toString(), "huge-lines.spe"));
    }

    @Test
    public void rejectsNonFiniteAndNegativeSpeValuesAndNeverEmitsPtInfinityS() throws Exception {
        for (String badVal : new String[]{"Infinity", "-Infinity", "NaN", "-5"}) {
            String badDataSpe = "$MEAS_TIM:\n60 60\n$DATA:\n0 2\n10\n" + badVal + "\n20\n";
            assertThrows("Channel value '" + badVal + "' must be rejected",
                    IllegalArgumentException.class,
                    () -> WebIdAnalyzer.convertIaeaSpeToN42(badDataSpe, "bad-data.spe"));
        }

        // $MEAS_TIM: Infinity / NaN must fall back cleanly and NEVER emit PTInfinityS / PTNaNS
        String infTimSpe = "$MEAS_TIM:\nInfinity NaN\n$DATA:\n0 2\n5\n10\n15\n";
        String n42 = WebIdAnalyzer.convertIaeaSpeToN42(infTimSpe, "inf-tim.spe");
        assertNotNull(n42);
        assertFalse("Must never emit PTInfinityS", n42.contains("PTInfinityS"));
        assertFalse("Must never emit PTNaNS", n42.contains("PTNaNS"));
        assertTrue(n42.contains("<RealTimeDuration>PT60.000S</RealTimeDuration>"));
        assertTrue(n42.contains("<LiveTimeDuration>PT60.000S</LiveTimeDuration>"));
        RADHelper.validateN42Xml(n42.getBytes(StandardCharsets.UTF_8));

        // Non-finite / negative FLIR neutron and dose values rejected
        String badFlirNeutron = "$MEAS_TIM:\n60 60\n$DATA:\n0 1\n10\n20\n$FLIR_NEUTRON_SWMM:\n60\n-3.5\n";
        assertThrows(IllegalArgumentException.class, () ->
                WebIdAnalyzer.convertIaeaSpeToN42(badFlirNeutron, "bad-flir-n.spe"));

        String badFlirDose = "$MEAS_TIM:\n60 60\n$DATA:\n0 1\n10\n20\n$FLIR_DOSE_RATE_SWMM:\n10\nInfinity\n";
        assertThrows(IllegalArgumentException.class, () ->
                WebIdAnalyzer.convertIaeaSpeToN42(badFlirDose, "bad-flir-d.spe"));
    }

    @Test
    public void capsFlirNuclidesAndEscapesXmlMetacharactersInSpecId() throws Exception {
        StringBuilder flirBomb = new StringBuilder();
        flirBomb.append("$SPEC_ID:\nSN<evil>&\"'").append("X".repeat(500)).append("\n");
        flirBomb.append("$MEAS_TIM:\n60 60\n$DATA:\n0 2\n10\n20\n30\n");
        flirBomb.append("$FLIR_ANALYSIS_RESULTS:\n100000\n");
        for (int i = 0; i < 400; i++) {
            flirBomb.append("Cs-137-").append(i).append("\nIND\nAlarm\n99.5\n");
        }

        WebIdAnalyzer analyzer = new WebIdAnalyzer(null, null);
        String n42 = analyzer.toEnrichedN42Xml(flirBomb.toString().getBytes(StandardCharsets.UTF_8), "flir-100k.spe");
        assertNotNull(n42);
        RADHelper.validateN42Xml(n42.getBytes(StandardCharsets.UTF_8));

        assertFalse("Unescaped <evil> must never appear in N42 XML", n42.contains("<evil>"));
        assertTrue(n42.contains("&lt;evil&gt;"));

        int nuclideCount = countOccurrences(n42, "<Nuclide>");
        assertTrue("FLIR nuclides must be capped at <= 128, got " + nuclideCount,
                nuclideCount > 0 && nuclideCount <= WebIdAnalyzer.MAX_VENDOR_NUCLIDES);
    }

    @Test
    public void rejectsAdversarialRadSamplerDataXmlAndOversizedToEnrichedN42() {
        String xxeSampler = "<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE RadSamplerData [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>\n"
                + "<RadSamplerData><ChannelDataString>10 20</ChannelDataString><SerialNumber>&xxe;</SerialNumber></RadSamplerData>";
        assertThrows(IllegalArgumentException.class, () -> WebIdAnalyzer.convertRadSamplerDataToN42(xxeSampler));

        WebIdAnalyzer analyzer = new WebIdAnalyzer(null, null);
        assertThrows(IllegalArgumentException.class, () ->
                analyzer.toEnrichedN42Xml(xxeSampler.getBytes(StandardCharsets.UTF_8), "syclone.xml"));

        StringBuilder oversizedChannels = new StringBuilder("<RadSamplerData><ChannelDataString>");
        for (int i = 0; i < N42Output.MAX_EXPANDED_CHANNELS + 1; i++) {
            oversizedChannels.append("1 ");
        }
        oversizedChannels.append("</ChannelDataString></RadSamplerData>");
        assertThrows(IllegalArgumentException.class, () ->
                WebIdAnalyzer.convertRadSamplerDataToN42(oversizedChannels.toString()));

        String nonFiniteSampler = "<RadSamplerData><ChannelDataString>10 Infinity 20</ChannelDataString></RadSamplerData>";
        assertThrows(IllegalArgumentException.class, () ->
                WebIdAnalyzer.convertRadSamplerDataToN42(nonFiniteSampler));

        StringBuilder manyIsotopes = new StringBuilder("<RadSamplerData><ChannelDataString>10 20 30</ChannelDataString>");
        for (int i = 0; i < 300; i++) {
            manyIsotopes.append("<IsotopeData><IsotopeName>Iso-").append(i).append("</IsotopeName></IsotopeData>");
        }
        manyIsotopes.append("</RadSamplerData>");
        String converted = WebIdAnalyzer.convertRadSamplerDataToN42(manyIsotopes.toString());
        assertNotNull(converted);
        assertEquals(WebIdAnalyzer.MAX_VENDOR_NUCLIDES, countOccurrences(converted, "<Nuclide>"));

        byte[] oversized = new byte[WebIdAnalyzer.MAX_SPECTROSCOPY_INPUT_BYTES + 1];
        assertThrows(IllegalArgumentException.class, () -> analyzer.toEnrichedN42Xml(oversized, "too-big.n42"));
    }

    @Test
    public void validatesOrtecChnBinaryHeaderAndPreJniGates() throws Exception {
        // 1. Valid ORTEC CHN (1024 channels -> 32 + 4096 bytes)
        byte[] validChn = buildOrtecChn((short) -1, 1024, 32 + 4 * 1024);
        CambioConverter.validateOrtecChnBytes(validChn);

        // 2. Truncated (< 32 bytes)
        assertThrows(IllegalArgumentException.class, () -> CambioConverter.validateOrtecChnBytes(new byte[16]));

        // 3. Bad magic type != -1
        byte[] badMagic = buildOrtecChn((short) 0, 1024, 32 + 4 * 1024);
        assertThrows(IllegalArgumentException.class, () -> CambioConverter.validateOrtecChnBytes(badMagic));

        // 4. Zero channels
        byte[] zeroChannels = buildOrtecChn((short) -1, 0, 64);
        assertThrows(IllegalArgumentException.class, () -> CambioConverter.validateOrtecChnBytes(zeroChannels));

        // 5. Declared channel count exceeds actual file length
        byte[] lengthMismatch = buildOrtecChn((short) -1, 1024, 100);
        assertThrows(IllegalArgumentException.class, () -> CambioConverter.validateOrtecChnBytes(lengthMismatch));

        // 6. Pre-JNI validation catches XML XXE disguised as .spe and malformed .chn before touching native SpecUtils
        File xxeFile = tmp.newFile("disguised.spe");
        Files.writeString(xxeFile.toPath(),
                "  <?xml version=\"1.0\"?><!DOCTYPE RadInstrumentData [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
                        + "<RadInstrumentData/>",
                StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () ->
                CambioConverter.validateInputFileBeforeJni(xxeFile, ParserType.Auto));

        CambioConverter converter = new CambioConverter();
        assertThrows(CambioException.class, () -> converter.readSpectrumInfo(xxeFile));

        File badChnFile = tmp.newFile("corrupt.chn");
        Files.write(badChnFile.toPath(), lengthMismatch);
        assertThrows(CambioException.class, () -> converter.readSpectrumInfo(badChnFile, ParserType.Chn));
    }

    @Test
    public void cambioCreateTempFileRejectsOversizedStreamsAndTraversalExtensions() throws Exception {
        CambioConverter converter = new CambioConverter();

        // Traversal, separator, null-byte, and overly long extensions must be rejected
        for (String badName : new String[]{
                "evil.spe/../../etc/passwd",
                "evil.spe\\..\\pwn",
                "evil.abcdefghi",
                "evil.n42\0txt",
                "../../etc/passwd",
                "foo.."}) {
            assertThrows("Filename '" + badName + "' must be rejected",
                    IOException.class,
                    () -> converter.createTempFile(new ByteArrayInputStream("abc".getBytes(StandardCharsets.UTF_8)), badName));
        }

        // Oversized stream (> 32 MiB) must abort cleanly without writing unbounded temp files
        InputStream giantStream = new InputStream() {
            private long remaining = CambioConverter.MAX_INPUT_BYTES + 4096L;

            @Override
            public int read() {
                if (remaining <= 0) return -1;
                remaining--;
                return 'A';
            }

            @Override
            public int read(byte[] b, int off, int len) {
                if (remaining <= 0) return -1;
                int n = (int) Math.min(len, remaining);
                remaining -= n;
                return n;
            }
        };
        assertThrows(IOException.class, () -> converter.createTempFile(giantStream, "giant.spe"));
    }

    @Test
    public void trimMultiSampleN42IsLinearTimeAgainstUnclosedTagReDoS() {
        String unclosedGroups = "<RadInstrumentData>" + "<RadMeasurementGroup ".repeat(5_000) + "</RadInstrumentData>";
        String unclosedGroupsClosedGt = "<RadInstrumentData>" + "<RadMeasurementGroup>".repeat(5_000) + "</RadInstrumentData>";
        String unclosedDerived = "<RadInstrumentData>" + "<DerivedData ".repeat(5_000) + "</RadInstrumentData>";
        String unclosedMeas = "<RadInstrumentData>" + "<RadMeasurement ".repeat(5_000) + "</RadInstrumentData>";

        long startNs = System.nanoTime();
        assertNotNull(WebIdAnalyzer.trimMultiSampleN42(unclosedGroups));
        assertNotNull(WebIdAnalyzer.trimMultiSampleN42(unclosedGroupsClosedGt));
        assertNotNull(WebIdAnalyzer.trimMultiSampleN42(unclosedDerived));
        assertNotNull(WebIdAnalyzer.trimMultiSampleN42(unclosedMeas));
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        assertTrue("Linear-time trimMultiSampleN42 must complete in < 100ms, took " + elapsedMs + "ms",
                elapsedMs < 100L);
    }

    private static byte[] buildOrtecChn(short type, int numChannels, int totalBytes) {
        byte[] data = new byte[Math.max(totalBytes, 32)];
        ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        bb.putShort(0, type);
        bb.putShort(30, (short) (numChannels & 0xFFFF));
        return data;
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }
}
