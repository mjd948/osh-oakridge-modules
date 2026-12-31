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
            // Valid preceding NB,1,1,1,1 provides real 4.0 cps neutron background regardless of negative GX field 2
            assertEquals(4.0, sensor.getOccupancyOutput().getLatestRecord().getDoubleValue(4), 1e-9);
        } finally {
            try {
                handler.stop();
            } catch (Exception ignored) {
            }
        }
    }

    @Test
    public void gxWithNegativeFieldAndNoPriorNbClampsNeutronBackgroundToZero() throws Exception {
        RapiscanConfig cfg = new RapiscanConfig();
        cfg.serialNumber = "test-bounds-no-nb";
        cfg.emlConfig.emlEnabled = false;

        RapiscanSensor sensor = new RapiscanSensor();
        sensor.setConfiguration(cfg);
        sensor.createOutputs();

        MessageHandler handler = new MessageHandler(new java.io.ByteArrayInputStream(new byte[0]), sensor);
        try {
            Instant t0 = Instant.now();
            handler.onNewMainChar("GS", new String[]{"GS", "10", "10", "10", "10"}, t0);
            java.util.concurrent.CountDownLatch published = new java.util.concurrent.CountDownLatch(1);
            sensor.getOccupancyOutput().registerListener(e -> published.countDown());
            handler.onNewMainChar("GX", new String[]{"GX", "1", "-500"}, t0.plusSeconds(1));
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

    @Test
    public void gammaScanRunningSumBatchStaysStrictlyBoundedOverSustainedOccupancies() throws Exception {
        RapiscanConfig cfg = new RapiscanConfig();
        cfg.serialNumber = "test-bounds-window";
        cfg.emlConfig.emlEnabled = false;

        RapiscanSensor sensor = new RapiscanSensor();
        sensor.setConfiguration(cfg);
        sensor.createOutputs();

        MessageHandler handler = new MessageHandler(new java.io.ByteArrayInputStream(new byte[0]), sensor);
        try {
            java.util.concurrent.atomic.AtomicInteger lastGross = new java.util.concurrent.atomic.AtomicInteger(-1);
            sensor.getGammaOutput().registerListener(e -> {
                if (e instanceof org.sensorhub.api.data.DataEvent de && de.getRecords() != null && de.getRecords().length > 0) {
                    lastGross.set(de.getRecords()[0].getIntValue(2));
                }
            });
            Instant t0 = Instant.now();
            handler.onNewMainChar("GB", new String[]{"GB", "100", "100", "100", "100"}, t0);
            for (int i = 0; i < 25_000; i++) {
                String code = (i % 2 == 0) ? "GS" : "GA";
                handler.onNewMainChar(code, new String[]{code, "10", "20", "30", "40"}, t0.plusMillis(i * 200L));
                assertTrue("Sliding 5-tick foreground window must stay bounded at <= 4 after publish",
                        handler.gammaScanRunningSumBatch.size() <= 4);
            }
            // Latest gamma output carries the 5-tick rolling sum (5 * (10+20+30+40) = 500 CPS)
            assertEquals(500, lastGross.get());
        } finally {
            try {
                handler.stop();
            } catch (Exception ignored) {
            }
        }
    }

    @Test
    public void setupNeutronConfigAndOutputRejectMalformedAndNonFiniteFramesSafely() {
        SetupNeutronConfig cfg = new SetupNeutronConfig();
        assertEquals(50, cfg.highBackgroundFault);
        assertEquals(4.0, cfg.alphaValue, 1e-9);
        assertEquals(0.504, cfg.controlLowLevelDiscriminator, 1e-9);

        // Non-numeric / placeholder / NaN / Infinity SN1 and SN2 must return false without mutating config
        assertFalse(cfg.applySetupNeutron1(new String[]{"SN1", "PLACEHOLDER", "3", "4.0", "1200.0", "1", "120"}));
        assertFalse(cfg.applySetupNeutron1(new String[]{"SN1", "60", "3", "NaN", "1200.0", "1", "120"}));
        assertFalse(cfg.applySetupNeutron1(new String[]{"SN1", "60", "3", "4.0", "Infinity", "1", "120"}));
        assertFalse(cfg.applySetupNeutron1(new String[]{"SN1", null, "3", "4.0", "1200.0", "1", "120"}));
        assertFalse(cfg.applySetupNeutron2(new String[]{"SN2", "bad", "5.04", "0.504", "5.04"}));
        assertFalse(cfg.applySetupNeutron2(new String[]{"SN2", "0.504", "NaN", "0.504", "5.04"}));
        assertFalse(cfg.applySetupNeutron2(new String[]{"SN2", "0.504", "5.04", null, "5.04"}));
        assertEquals(50, cfg.highBackgroundFault);
        assertEquals(4.0, cfg.alphaValue, 1e-9);
        assertEquals(0.504, cfg.controlLowLevelDiscriminator, 1e-9);

        // Valid frames still apply cleanly
        assertTrue(cfg.applySetupNeutron1(new String[]{"SN1", "75", "4", "4.5", "1300.0", "2", "180"}));
        assertTrue(cfg.applySetupNeutron2(new String[]{"SN2", "0.6", "5.1", "0.7", "5.2"}));
        assertEquals(75, cfg.highBackgroundFault);
        assertEquals(4.5, cfg.alphaValue, 1e-9);
        assertEquals(0.6, cfg.controlLowLevelDiscriminator, 1e-9);

        // SetupNeutronOutput must ignore malformed/non-finite frames without throwing
        RapiscanConfig sensorCfg = new RapiscanConfig();
        sensorCfg.serialNumber = "test-sn-bounds";
        sensorCfg.emlConfig.emlEnabled = false;
        RapiscanSensor sensor = new RapiscanSensor();
        sensor.setConfiguration(sensorCfg);
        com.botts.impl.sensor.rapiscan.output.SetupNeutronOutput out =
                new com.botts.impl.sensor.rapiscan.output.SetupNeutronOutput(sensor);
        out.init();
        out.onNewMessage(
                new String[]{"SN1", "not-an-int", "3", "4.0", "1200.0", "1", "120"},
                new String[]{"SN2", "0.5", "5.0", "0.5", "5.0"});
        assertNull("Malformed SN1 must not publish a record", out.getLatestRecord());
        out.onNewMessage(
                new String[]{"SN1", "50", "3", "4.0", "1200.0", "1", "120"},
                new String[]{"SN2", "NaN", "5.0", "0.5", "5.0"});
        assertNull("Non-finite SN2 must not publish a record", out.getLatestRecord());

        out.onNewMessage(
                new String[]{"SN1", "50", "3", "4.0", "1200.0", "1", "120"},
                new String[]{"SN2", "0.5", "5.0", "0.5", "5.0"});
        assertNotNull("Valid SN1+SN2 must publish cleanly", out.getLatestRecord());
    }
}
