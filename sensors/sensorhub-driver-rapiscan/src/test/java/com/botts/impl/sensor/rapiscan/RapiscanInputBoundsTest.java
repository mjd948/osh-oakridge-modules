package com.botts.impl.sensor.rapiscan;

import com.botts.impl.sensor.rapiscan.output.GammaThresholdOutput;
import org.junit.Test;

import java.io.StringReader;
import java.time.Instant;
import java.util.List;

import static org.junit.Assert.*;

public class RapiscanInputBoundsTest {

    @Test
    public void readBoundedLineHandlesNormalAndOversizedLines() throws Exception {
        String input = "GB,10,20,30,40\r\n"
                + "A".repeat(40) + "\n"
                + "GS,1,2,3,4\n"
                + "GX,1,2500";
        try (MessageHandler.BoundedLineReader reader = new MessageHandler.BoundedLineReader(new StringReader(input))) {
            assertEquals("GB,10,20,30,40", reader.readBoundedLine(32));
            // Second line exceeds max length 32 and must be skipped cleanly without losing line 3
            String oversized = reader.readBoundedLine(32);
            assertNotNull(oversized);
            assertTrue(oversized.contains("OVERSIZED"));
            assertEquals("GS,1,2,3,4", reader.readBoundedLine(32));
            assertEquals("GX,1,2500", reader.readBoundedLine(32));
            assertNull(reader.readBoundedLine(32));
        }
    }

    @Test
    public void gammaThresholdRejectsInvalidNSigmaValues() {
        RapiscanConfig cfg = new RapiscanConfig();
        cfg.setupGammaConfig = new SetupGammaConfig();
        cfg.setupGammaConfig.nsigma = 7.0;

        RapiscanSensor sensor = new RapiscanSensor();
        sensor.setConfiguration(cfg);
        GammaThresholdOutput output = new GammaThresholdOutput(sensor);
        output.init();
        assertEquals(7.0, output.getNSigma(), 1e-9);

        output.setNSigma(Double.NaN);
        assertEquals(7.0, output.getNSigma(), 1e-9);
        output.setNSigma(Double.POSITIVE_INFINITY);
        assertEquals(7.0, output.getNSigma(), 1e-9);
        output.setNSigma(-1.0);
        assertEquals(7.0, output.getNSigma(), 1e-9);
        output.setNSigma(5000.0);
        assertEquals(7.0, output.getNSigma(), 1e-9);

        output.setNSigma(5.5);
        assertEquals(5.5, output.getNSigma(), 1e-9);
    }

    @Test
    public void setupGammaConfigRejectsInvalidNSigma() {
        SetupGammaConfig cfg = new SetupGammaConfig();
        for (String bad : List.of("NaN", "Infinity", "-2.5", "2000.0")) {
            try {
                cfg.applySetupGamma1(new String[]{"SG1", "500", "5", "5", "10", bad});
                fail("Expected IllegalArgumentException for nSigma=" + bad);
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("nSigma"));
            }
        }
        assertTrue(cfg.applySetupGamma1(new String[]{"SG1", "500", "5", "5", "10", "6.25"}));
        assertEquals(6.25, cfg.nsigma, 1e-9);
    }

    @Test
    public void messageHandlerValidatesBeforeAppendingAndHandlesNullEmlService() throws Exception {
        RapiscanConfig cfg = new RapiscanConfig();
        cfg.serialNumber = "test-bounds-1";
        cfg.emlConfig.emlEnabled = true;

        RapiscanSensor sensor = new RapiscanSensor();
        sensor.setConfiguration(cfg);
        sensor.createOutputs();

        // Construct handler with empty stream so reader exits immediately; emlService stays null
        MessageHandler handler = new MessageHandler(new java.io.ByteArrayInputStream(new byte[0]), sensor);
        try {
            // Malformed GA frame must fail validation before appending to running-sum batch
            try {
                handler.onNewMainChar("GA", new String[]{"GA", "10", "bad"}, Instant.now());
                fail("Expected exception on malformed GA frame");
            } catch (IllegalArgumentException expected) {
                assertEquals(0, handler.gammaScanRunningSumBatch.size());
                assertEquals(0, handler.occupancyGammaBatch.size());
            }

            // Negative neutron count must be rejected
            try {
                handler.onNewMainChar("NA", new String[]{"NA", "-5", "1", "2", "3"}, Instant.now());
                fail("Expected exception on negative neutron count");
            } catch (IllegalArgumentException expected) {
                assertEquals(0, handler.occupancyNeutronBatch.size());
            }

            // Valid GB, NB, 5x GS, and GX with emlEnabled=true and null emlService must not NPE
            Instant t0 = Instant.now();
            handler.onNewMainChar("GB", new String[]{"GB", "100", "100", "100", "100"}, t0);
            handler.onNewMainChar("NB", new String[]{"NB", "1", "1", "1", "1"}, t0);
            for (int i = 0; i < 5; i++) {
                handler.onNewMainChar("GS", new String[]{"GS", "500000000", "500000000", "500000000", "500000000"}, t0.plusMillis(i * 200L));
            }
            // Saturation prevents 32-bit negative wraparound on extreme counts
            assertTrue(handler.occupancyGammaBatch.getLast() > 0);

            java.util.concurrent.CountDownLatch published = new java.util.concurrent.CountDownLatch(1);
            sensor.getOccupancyOutput().registerListener(e -> published.countDown());
            handler.onNewMainChar("GX", new String[]{"GX", "1", "-500"}, t0.plusSeconds(2));
            assertEquals(0, handler.occupancyGammaBatch.size());
            assertTrue("Expected OccupancyOutput to publish asynchronously",
                    published.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertNotNull(sensor.getOccupancyOutput().getLatestRecord());
            assertEquals(0.0, sensor.getOccupancyOutput().getLatestRecord().getDoubleValue(4), 1e-9);
        } finally {
            try {
                handler.stop();
            } catch (Exception ignored) {
            }
        }
    }
}
