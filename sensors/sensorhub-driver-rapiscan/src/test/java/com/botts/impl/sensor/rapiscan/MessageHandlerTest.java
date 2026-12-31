package com.botts.impl.sensor.rapiscan;

import com.botts.impl.sensor.rapiscan.output.DailyFileOutput;
import com.botts.impl.sensor.rapiscan.output.GammaOutput;
import com.botts.impl.sensor.rapiscan.output.TamperOutput;
import com.opencsv.CSVReader;
import org.junit.Test;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class MessageHandlerTest {

    @Test
    public void startsOneReaderAndStopsBlockedRead() throws Exception {
        var input = new BlockingInputStream();
        var handler = new MessageHandler(input, configuredSensor());

        assertTrue("reader did not start", input.readStarted.await(2, TimeUnit.SECONDS));

        handler.start();
        handler.stop();

        assertTrue(input.closed.getCount() == 0);
        assertTrue("reader did not exit", input.readStopped.await(2, TimeUnit.SECONDS));
        assertEquals(1, input.readCalls.get());
        assertEquals(1, input.maxConcurrentReaders.get());
        assertEquals(0, input.activeReaders.get());
    }

    @Test
    public void rpmTamperMessageOverridesConnectionClearBaseline() throws Exception {
        var sensor = new RecordingSensor();
        sensor.setConfiguration(new RapiscanConfig());
        sensor.tamperOutput.onConnected();

        // The deliberately incomplete SP message fails in the recording
        // sensor, but must not prevent the following tamper transition.
        var input = new ByteArrayInputStream("SP\nTT\n".getBytes(StandardCharsets.UTF_8));
        var handler = new MessageHandler(input, sensor);

        assertTrue("TT message was not processed", sensor.tamperOutput.tamperReceived.await(2, TimeUnit.SECONDS));
        handler.stop();

        assertEquals(List.of(false, true), sensor.tamperOutput.states);
    }

    @Test
    public void endOfStreamStopsWithoutRestartingReader() throws Exception {
        var input = new CountingEofInputStream();
        var handler = new MessageHandler(input, configuredSensor());

        assertTrue("EOF was not read", input.eofRead.await(2, TimeUnit.SECONDS));
        Thread.sleep(50);
        handler.stop();

        assertEquals(1, input.readCalls.get());
    }

    @Test
    public void occupancySummaryAllowsConnectionBeforeFirstNeutronSample() {
        assertEquals(0, MessageHandler.getNeutronMax(List.of()));
        assertEquals(17, MessageHandler.getNeutronMax(List.of(4, 17, 9)));
    }

    @Test
    public void receivedDailyTimestampIsExactOccupancyStartCorrelationKey() throws Exception {
        var sensor = new RecordingSensor();
        sensor.setConfiguration(new RapiscanConfig());
        var handler = new MessageHandler(new ByteArrayInputStream(new byte[0]), sensor);
        Instant start = Instant.parse("2026-10-18T10:00:00.123Z");
        Instant end = start.plusSeconds(1);

        handler.onNewMainChar("GS", new String[]{"GS", "1", "2", "3", "4"}, start);
        handler.onNewMainChar("GX", new String[]{"GX", "7", "9000"}, end);
        handler.stop();

        Occupancy occupancy = sensor.occupancyOutput.lastOccupancy;
        assertTrue(occupancy != null);
        assertEquals(start.toEpochMilli(), Math.round(occupancy.getStartTime() * 1_000.0));
        assertEquals(end.toEpochMilli(), Math.round(occupancy.getEndTime() * 1_000.0));
    }

    @Test
    public void occupancyNeutronBackgroundUsesLatestNbCpsInsteadOfGxCumulativeCount() throws Exception {
        var sensor = new RecordingSensor();
        sensor.setConfiguration(new RapiscanConfig());
        var handler = new MessageHandler(new ByteArrayInputStream(new byte[0]), sensor);
        try {
            Instant t0 = Instant.parse("2026-10-18T12:00:00Z");
            handler.onNewMainChar("NB", new String[]{"NB", "1", "2", "1", "1"}, t0);
            handler.onNewMainChar("GS", new String[]{"GS", "10", "20", "30", "40"}, t0.plusMillis(200));
            // Per TSA VM-250 protocol, GX field 2 is cumulative midnight neutron counts (e.g. 159340)
            handler.onNewMainChar("GX", new String[]{"GX", "42", "159340"}, t0.plusSeconds(2));

            Occupancy occ1 = sensor.occupancyOutput.lastOccupancy;
            assertTrue(occ1 != null);
            assertEquals(5.0, occ1.getNeutronBackground(), 1e-9);

            // Subsequent malformed NB must NOT overwrite the last valid NB cps
            handler.onNewMainChar("NB", new String[]{"NB", "-1", "2", "1", "1"}, t0.plusSeconds(3));
            handler.onNewMainChar("GS", new String[]{"GS", "10", "20", "30", "40"}, t0.plusSeconds(4));
            handler.onNewMainChar("GX", new String[]{"GX", "43", "160500"}, t0.plusSeconds(5));
            Occupancy occ2 = sensor.occupancyOutput.lastOccupancy;
            assertTrue(occ2 != null);
            assertEquals(5.0, occ2.getNeutronBackground(), 1e-9);
        } finally {
            handler.stop();
        }
    }

    @Test
    public void splitCsvLineMatchesOpenCsvAcrossRapiscanAspectAndEdgeCases() throws Exception {
        String[] sampleLines = {
                // Standard Rapiscan RPM frame types (250-500 Hz hot path)
                "GA,123,456,789,321",
                "GB,00123,00456,00789,00321,123456",
                "GH,99999,99999,99999,99999",
                "GL,00001,00001,00001,00001",
                "GS,100,200,300,400",
                "GX,42,1500",
                "NA,12,14,15,16",
                "NB,0001,0002,0001,0002",
                "NH,500,500,500,500",
                "NS,2,3,1,4",
                "TC,111111,111111,111111,111111",
                "TT,111111,111111,111111,111111",
                "SP,12.5,0",
                "SP",
                "SG1,000525,000070,06,12,08.3,P,00-32-23.236,03-32-23.236",
                "SG2,1110,0.072,0.460,02,1010,T,00-32-23.258,03-32-23.258",
                "SG3,0.071,0.459,030,002,1.12.0,00-32-23.258,03-32-23.258",
                "SN1,000065,04,0005,1350,02,180,00-32-23.264,03-32-23.264",
                "SN2,0.512,5.120,0.515,5.150,PP,00-32-23.302,03-32-23.302",
                // Aspect 14-field daily-file CSV format
                "123456,1,1,4321,118.5,14.25,0,9,1.75,0.5,77,4,5400,3",
                // Trailing/consecutive empty fields and whitespace preservation
                "GA,1,2,",
                "GA,,2,",
                ",",
                "   ",
                "SP, 12.34 , 56.78 ",
                // Quoted and escaped RFC-4180 / OpenCSV fallback edge cases
                "\"GA\",1,2,3,4",
                "GA,\"1,2\",3,4",
                "\"a\"\"b\",c,\"d\"",
                "GA,1\\,2,3"
        };

        for (String line : sampleLines) {
            String[] expected;
            try (CSVReader ref = new CSVReader(new StringReader(line))) {
                List<String[]> rows = ref.readAll();
                expected = rows.isEmpty() ? new String[0] : rows.get(0);
            }
            assertArrayEquals("Tokenization mismatch for line: [" + line + "]",
                    expected, MessageHandler.splitCsvLine(line));
        }

        assertArrayEquals(new String[0], MessageHandler.splitCsvLine(""));
        assertArrayEquals(new String[0], MessageHandler.splitCsvLine(null));
        assertThrows("Malformed unterminated quote must still fail via CSVReader fallback",
                IOException.class,
                () -> MessageHandler.splitCsvLine("\"unterminated,quote"));
    }

    @Test
    public void splitCsvLineHandlesOpenCsv5QuotedEscapedAndMalformedInputs() throws Exception {
        assertArrayEquals(
                new String[]{"GA", "12,34", "56\"78", "90"},
                MessageHandler.splitCsvLine("\"GA\",\"12,34\",\"56\"\"78\",90"));
        assertArrayEquals(
                new String[]{"SG1", "line1\nline2", "ok"},
                MessageHandler.splitCsvLine("SG1,\"line1\nline2\",ok"));
        assertArrayEquals(
                new String[]{"GB", "a,b", "c"},
                MessageHandler.splitCsvLine("GB,a\\,b,c"));
        IOException malformed = assertThrows(
                IOException.class,
                () -> MessageHandler.splitCsvLine("GA,\"unclosed"));
        assertTrue("Expected OpenCSV CsvException cause or IOException message",
                malformed.getCause() instanceof com.opencsv.exceptions.CsvException
                        || malformed.getMessage() != null);
    }

    private RapiscanSensor configuredSensor() {
        var sensor = new RapiscanSensor();
        sensor.setConfiguration(new RapiscanConfig());
        return sensor;
    }

    private static class RecordingSensor extends RapiscanSensor {
        private final RecordingTamperOutput tamperOutput = new RecordingTamperOutput(this);
        private final RecordingDailyFileOutput dailyFileOutput = new RecordingDailyFileOutput(this);
        private final RecordingGammaOutput gammaOutput = new RecordingGammaOutput(this);
        private final RecordingNeutronOutput neutronOutput = new RecordingNeutronOutput(this);
        private final RecordingOccupancyOutput occupancyOutput = new RecordingOccupancyOutput(this);

        @Override
        public TamperOutput getTamperOutput() {
            return tamperOutput;
        }

        @Override
        public DailyFileOutput getDailyFileOutput() {
            return dailyFileOutput;
        }

        @Override
        public GammaOutput getGammaOutput() {
            return gammaOutput;
        }

        @Override
        public com.botts.impl.sensor.rapiscan.output.NeutronOutput getNeutronOutput() {
            return neutronOutput;
        }

        @Override
        public OccupancyOutput<RapiscanSensor> getOccupancyOutput() {
            return occupancyOutput;
        }
    }

    private static class RecordingGammaOutput extends GammaOutput {
        private RecordingGammaOutput(RapiscanSensor parentSensor) {
            super(parentSensor);
        }

        @Override
        public void onNewMessage(String[] csvString, long timeStamp, String alarmState,
                                 int[] foregroundCountsPerSecond) {
            // Timestamp correlation is under test, not gamma publication.
        }
    }

    private static class RecordingNeutronOutput extends com.botts.impl.sensor.rapiscan.output.NeutronOutput {
        private RecordingNeutronOutput(RapiscanSensor parentSensor) {
            super(parentSensor);
        }

        @Override
        public void onNewMessage(String[] csvString, long timeStamp, String alarmState) {
            // Background cps capture is under test, not neutron datablock publication.
        }
    }

    private static class RecordingOccupancyOutput extends OccupancyOutput<RapiscanSensor> {
        private volatile Occupancy lastOccupancy;

        private RecordingOccupancyOutput(RapiscanSensor parentSensor) {
            super(parentSensor);
        }

        @Override
        public void setData(Occupancy occupancy) {
            lastOccupancy = occupancy;
        }
    }

    private static class RecordingTamperOutput extends TamperOutput {
        private final List<java.lang.Boolean> states = new CopyOnWriteArrayList<>();
        private final CountDownLatch tamperReceived = new CountDownLatch(1);

        private RecordingTamperOutput(RapiscanSensor parentSensor) {
            super(parentSensor);
        }

        @Override
        public void onNewMessage(boolean tamperState) {
            states.add(tamperState);
            if (tamperState) {
                tamperReceived.countDown();
            }
        }
    }

    private static class RecordingDailyFileOutput extends DailyFileOutput {
        private RecordingDailyFileOutput(RapiscanSensor parentSensor) {
            super(parentSensor);
        }

        @Override
        public void onNewMessage(String csvString) {
            // The routing behavior is under test, not persistence.
        }

        @Override
        public void onNewMessage(String csvString, java.time.Instant timestamp) {
            // The production reader deliberately supplies the journal timestamp to the legacy
            // observation too, so midnight partitioning cannot split one received record.
        }
    }

    private static class BlockingInputStream extends InputStream {
        private final CountDownLatch readStarted = new CountDownLatch(1);
        private final CountDownLatch readStopped = new CountDownLatch(1);
        private final CountDownLatch closed = new CountDownLatch(1);
        private final AtomicInteger readCalls = new AtomicInteger();
        private final AtomicInteger activeReaders = new AtomicInteger();
        private final AtomicInteger maxConcurrentReaders = new AtomicInteger();

        @Override
        public int read() throws IOException {
            readCalls.incrementAndGet();
            int active = activeReaders.incrementAndGet();
            maxConcurrentReaders.accumulateAndGet(active, Math::max);
            readStarted.countDown();

            try {
                if (!closed.await(5, TimeUnit.SECONDS)) {
                    throw new IOException("test input was not closed");
                }
                return -1;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("reader interrupted", e);
            } finally {
                activeReaders.decrementAndGet();
                readStopped.countDown();
            }
        }

        @Override
        public void close() {
            closed.countDown();
        }
    }

    private static class CountingEofInputStream extends InputStream {
        private final AtomicInteger readCalls = new AtomicInteger();
        private final CountDownLatch eofRead = new CountDownLatch(1);

        @Override
        public int read() {
            readCalls.incrementAndGet();
            eofRead.countDown();
            return -1;
        }
    }
}
