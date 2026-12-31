package com.botts.impl.sensor.rapiscan;


import com.botts.impl.sensor.rapiscan.output.SetupGammaOutput;
import com.botts.impl.sensor.rapiscan.output.SetupNeutronOutput;
import com.opencsv.CSVReader;
import com.opencsv.exceptions.CsvException;
import org.sensorhub.impl.utils.rad.eml.EmlEvaluationResult;
import org.sensorhub.impl.utils.rad.eml.PendingEmlAutoAdjudicationRegistry;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.Occupancy;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class MessageHandler {
    private static final long STOP_WARNING_MILLIS = 2_000L;
    private static final String[] EMPTY_TOKENS = new String[0];
    static final int MAX_LINE_LENGTH = 65_536;
    static final int MAX_OCCUPANCY_BATCH_SIZE = 20_000;
    private static final int MAX_BACKGROUND_TOKENS = 64;
    private static final String OVERSIZED_LINE_SENTINEL = "\u0000OVERSIZED";

    private final RapiscanSensor parentSensor;

    Boolean currentOccupancy = false;
    Boolean isGammaAlarm = false;
    Boolean isNeutronAlarm = false;
    long occupancyStartTime;
    long occupancyEndTime;
    private boolean gammaBatchCapWarned;
    private boolean neutronBatchCapWarned;

    final static String ALARM = "Alarm";
    final static String BACKGROUND = "Background";
    final static String SCAN = "Scan";
    final static String FAULT_GH = "Fault - Gamma High";
    final static String FAULT_GL = "Fault - Gamma Low";
    final static String FAULT_NH = "Fault - Neutron High";

    String[] setupGamma1;
    String[] setupGamma2;
    String[] setupNeutron1;

    LinkedList<String[]> gammaScanRunningSumBatch;

    LinkedList<Integer> occupancyGammaBatch;
    LinkedList<Integer> occupancyNeutronBatch;

    int neutronMax;
    int gammaMax;
    private volatile double latestNeutronBackgroundCps = Double.NaN;

    private volatile long timeSinceLastMessage;

    private final InputStream msgIn;
    private volatile Thread messageReaderThread;
    private final AtomicBoolean hasStarted = new AtomicBoolean(false);
    private final AtomicBoolean isRunning = new AtomicBoolean(false);
    private final CountDownLatch readerStopped = new CountDownLatch(1);
    private volatile BoundedLineReader lineReader;

    public long getTimeSinceLastMessage() {
        long now = System.currentTimeMillis();
        return (now - timeSinceLastMessage);
    }

    public MessageHandler(InputStream msgIn, RapiscanSensor parentSensor) {
        this.parentSensor = parentSensor;
        this.msgIn = msgIn;

        gammaScanRunningSumBatch = new LinkedList<>();
        occupancyGammaBatch = new LinkedList<>();
        occupancyNeutronBatch = new LinkedList<>();

        timeSinceLastMessage = System.currentTimeMillis();

        start();
    }

    public synchronized void start() {
        if (!hasStarted.compareAndSet(false, true)) {
            parentSensor.getLogger().warn("MessageHandler already running");
            return;
        }

        isRunning.set(true);
        lineReader = new BoundedLineReader(new InputStreamReader(msgIn, StandardCharsets.UTF_8));

        try {
            RapiscanThreadPoolManager.getInstance().submitMessageReader(() -> {
                messageReaderThread = Thread.currentThread();
                parentSensor.getLogger().debug("Message reader started for sensor {}", parentSensor.getUniqueIdentifier());

                try {
                    String msgLine;
                    while (isRunning.get() && !Thread.currentThread().isInterrupted()) {
                        try {
                            msgLine = lineReader.readBoundedLine(MAX_LINE_LENGTH);
                        } catch (IOException e) {
                            if (isRunning.get()) {
                                parentSensor.getLogger().error("Error reading RPM message", e);
                            }
                            break;
                        }

                        if (msgLine == null) {
                            break;
                        }
                        if (OVERSIZED_LINE_SENTINEL.equals(msgLine)) {
                            if (isRunning.get()) {
                                parentSensor.getLogger().warn(
                                        "Skipping RPM line exceeding {} character limit for sensor {}",
                                        MAX_LINE_LENGTH, parentSensor.getUniqueIdentifier());
                            }
                            continue;
                        }
                        if (msgLine.isEmpty())
                            continue;

                        // Daily-file phenomenon time and Occupancy.startTime share this exact
                        // millisecond correlation key. Record receipt before durable journal I/O
                        // so a slow append cannot make the heartbeat mistake healthy RPM traffic
                        // for a dead connection and start an unnecessary reconnect.
                        long receivedAtMillis = System.currentTimeMillis();
                        timeSinceLastMessage = receivedAtMillis;
                        Instant receivedAt = Instant.ofEpochMilli(receivedAtMillis);
                        var journal = parentSensor.getDailyFileJournal();
                        if (journal != null) {
                            try {
                                // Audit capture happens before CSV parsing or any output publication.
                                journal.append(msgLine, receivedAt);
                            } catch (IOException e) {
                                parentSensor.getLogger().error("Unable to append raw RPM line to daily-file journal", e);
                                if (journal.isRequired())
                                    throw e;
                            }
                        }

                        try {
                            String[] tokens = splitCsvLine(msgLine);

                            if (tokens.length > 0 && isRunning.get()) {
                                if (journal == null || journal.shouldPublishLegacyObservation())
                                    parentSensor.getDailyFileOutput().onNewMessage(msgLine, receivedAt);
                                onNewMainChar(tokens[0], tokens, receivedAt);
                            }
                        } catch (Exception e) {
                            if (isRunning.get()) {
                                parentSensor.getLogger().error("Error processing RPM message: {}", msgLine, e);
                            }
                        }
                    }
                } catch (Exception e) {
                    if (isRunning.get()) {
                        parentSensor.getLogger().error("Fatal error in message reader", e);
                    }
                } finally {
                    isRunning.set(false);
                    closeReader();
                    messageReaderThread = null;
                    readerStopped.countDown();
                    // Clear any stop-triggered interrupt status before returning this shared
                    // Rapiscan-MessageReader worker thread to RapiscanThreadPoolManager.
                    Thread.interrupted();
                    parentSensor.getLogger().debug("Message reader exiting for sensor {}", parentSensor.getUniqueIdentifier());
                }
            });
        } catch (RuntimeException e) {
            isRunning.set(false);
            readerStopped.countDown();
            closeInput();
            closeReader();
            throw e;
        }
    }

    private void closeInput() {
        try {
            // Close the raw stream so a blocked socket read unblocks immediately while
            // letting any already-buffered complete line drain cleanly to the journal.
            msgIn.close();
        } catch (IOException e) {
            parentSensor.getLogger().debug("Error closing RPM input stream", e);
        }
    }

    private void closeReader() {
        BoundedLineReader reader = lineReader;
        if (reader != null) {
            try {
                reader.close();
            } catch (IOException e) {
                parentSensor.getLogger().debug("Error closing RPM message reader", e);
            }
        }
    }

    public synchronized void requestStop() {
        if (!hasStarted.get()) {
            return;
        }

        parentSensor.getLogger().debug("Stopping MessageHandler for sensor {}", parentSensor.getUniqueIdentifier());
        isRunning.set(false);
        closeInput();
    }

    public synchronized void awaitStop() throws IOException {
        awaitStop(STOP_WARNING_MILLIS);
    }

    synchronized void awaitStop(long warningMillis) throws IOException {
        if (!hasStarted.get())
            return;

        if (warningMillis < 2)
            throw new IllegalArgumentException("Rapiscan stop warning interval must be at least 2 ms");

        long deadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(warningMillis);
        try {
            long gracefulNanos = TimeUnit.MILLISECONDS.toNanos(warningMillis / 2);
            if (!readerStopped.await(gracefulNanos, TimeUnit.NANOSECONDS)) {
                Thread activeReader = messageReaderThread;
                if (activeReader != null)
                    activeReader.interrupt();
            }
            long remaining = deadlineNanos - System.nanoTime();
            if (readerStopped.getCount() != 0 &&
                    (remaining <= 0 || !readerStopped.await(remaining, TimeUnit.NANOSECONDS))) {
                // A reader can be inside a non-interruptible durable journal append while a
                // loaded Windows deployment is reconnecting many lanes. Closing the writer or
                // reporting a clean stop here would lose the final accepted line; throwing leaves
                // AbstractModule in STOPPING and makes the automatic reconnect fail permanently.
                // Keep the module honestly STOPPING until that append drains, then let doStop()
                // close the writer before the replacement reader is started.
                parentSensor.getLogger().warn(
                        "Rapiscan message reader is still draining after {} ms; " +
                                "waiting before closing the daily-file journal",
                        warningMillis);
                readerStopped.await();
            }
        } catch (InterruptedException e) {
            Thread activeReader = messageReaderThread;
            if (activeReader != null)
                activeReader.interrupt();
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while stopping Rapiscan message reader", e);
        }
    }

    public void stop() throws IOException {
        requestStop();
        awaitStop();
    }

    static final class BoundedLineReader implements AutoCloseable {
        private final Reader in;
        private final char[] buffer = new char[8192];
        private int pos;
        private int len;
        private boolean skipNextLf;

        BoundedLineReader(Reader in) {
            this.in = in;
        }

        String readBoundedLine(int maxLength) throws IOException {
            StringBuilder sb = new StringBuilder(128);
            boolean sawChar = false;
            boolean exceeded = false;
            while (true) {
                if (pos >= len) {
                    int n = in.read(buffer, 0, buffer.length);
                    if (n == -1) {
                        skipNextLf = false;
                        if (!sawChar) {
                            return null;
                        }
                        return exceeded ? OVERSIZED_LINE_SENTINEL : sb.toString();
                    }
                    pos = 0;
                    len = n;
                }
                while (pos < len) {
                    char ch = buffer[pos++];
                    if (skipNextLf) {
                        skipNextLf = false;
                        if (ch == '\n') {
                            continue;
                        }
                    }
                    sawChar = true;
                    if (ch == '\n') {
                        return exceeded ? OVERSIZED_LINE_SENTINEL : sb.toString();
                    }
                    if (ch == '\r') {
                        skipNextLf = true;
                        return exceeded ? OVERSIZED_LINE_SENTINEL : sb.toString();
                    }
                    if (!exceeded) {
                        if (sb.length() >= maxLength) {
                            exceeded = true;
                            sb.setLength(0);
                        } else {
                            sb.append(ch);
                        }
                    }
                }
            }
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    private static int parseNonNegativeInt(String token) {
        int val = Integer.parseInt(token.trim());
        if (val < 0) {
            throw new IllegalArgumentException("Negative count value is not allowed: " + val);
        }
        return val;
    }

    private static int parseAndSum4NonNegativeChannels(String[] csvLine) {
        if (csvLine == null || csvLine.length < 5) {
            throw new IllegalArgumentException("Expected at least 5 CSV tokens for 4-channel RPM frame");
        }
        long sum = 0L;
        for (int i = 1; i <= 4; i++) {
            sum += parseNonNegativeInt(csvLine[i]);
        }
        return (int) Math.min(sum, Integer.MAX_VALUE);
    }

    private static boolean isValidBackgroundLine(String[] csvLine) {
        if (csvLine == null || csvLine.length < 5 || csvLine.length > MAX_BACKGROUND_TOKENS) {
            return false;
        }
        try {
            for (int i = 1; i < csvLine.length; i++) {
                parseNonNegativeInt(csvLine[i]);
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean isEmlActive() {
        var cfg = parentSensor.getConfiguration();
        return cfg != null && cfg.emlConfig != null && cfg.emlConfig.emlEnabled
                && parentSensor.getEmlService() != null;
    }

    public int[] getGammaForegroundCountsPerSecond() {
        int size = gammaScanRunningSumBatch.size();

        if (size != 5) {
            return null;
        }

        long[] totals = new long[4];

        for (String[] line : gammaScanRunningSumBatch) {
            for (int i = 0; i < 4; i++) {
                totals[i] += parseNonNegativeInt(line[i + 1]);
            }
        }

        int[] gammaForegroundCountsPerSecond = new int[4];
        for (int i = 0; i < 4; i++) {
            gammaForegroundCountsPerSecond[i] = (int) Math.min(totals[i], Integer.MAX_VALUE);
        }
        return gammaForegroundCountsPerSecond;
    }

    void onNewMainChar(String mainChar, String[] csvLine) {
        onNewMainChar(mainChar, csvLine, Instant.now());
    }

    void onNewMainChar(String mainChar, String[] csvLine, Instant receivedAt) {
        long receivedAtMillis = receivedAt.toEpochMilli();

        // Add scan data for EML service. Background and other data gives EML context, so we must show EML everything until end of occupancy
        if (isEmlActive() && !mainChar.equals("GB") && !mainChar.equals("NB")) {
            var eml = parentSensor.getEmlService();
            if (eml != null) {
                eml.addScanDataLine(csvLine);
            }
        }

        switch (mainChar) {
            // ------------------- NOT OCCUPIED
            case "GB" -> {
                if (!isValidBackgroundLine(csvLine)) {
                    parentSensor.getLogger().warn("Ignoring malformed gamma background frame");
                    break;
                }
                parentSensor.getGammaOutput().onNewMessage(csvLine, System.currentTimeMillis(), BACKGROUND, null);

                // Send latest Gamma Background to threshold calculator and EML service
                parentSensor.getGammaThresholdOutput().onNewBackground(csvLine);

                if (isEmlActive()) {
                    var eml = parentSensor.getEmlService();
                    if (eml != null) {
                        eml.setLatestGammaBackground(csvLine);
                    }
                }
                break;
            }
            case "GH" -> {
                parentSensor.getGammaOutput().onNewMessage(csvLine, System.currentTimeMillis(), FAULT_GH, null);
            }
            case "GL" -> {
                parentSensor.getGammaOutput().onNewMessage(csvLine, System.currentTimeMillis(), FAULT_GL, null);
            }
            case "NB" -> {
                if (!isValidBackgroundLine(csvLine)) {
                    parentSensor.getLogger().warn("Ignoring malformed neutron background frame");
                    break;
                }
                latestNeutronBackgroundCps = parseAndSum4NonNegativeChannels(csvLine);
                parentSensor.getNeutronOutput().onNewMessage(csvLine, System.currentTimeMillis(), BACKGROUND);

                if (isEmlActive()) {
                    var eml = parentSensor.getEmlService();
                    if (eml != null) {
                        eml.setLatestNeutronBackground(csvLine);
                    }
                }
            }
            case "NH" -> {
                parentSensor.getNeutronOutput().onNewMessage(csvLine, System.currentTimeMillis(), FAULT_NH);
            }

            // --------------- OCCUPIED
            case "GA" -> {
                int gamma = parseAndSum4NonNegativeChannels(csvLine);
                gammaScanRunningSumBatch.addLast(csvLine);
                if (!currentOccupancy) {
                    occupancyStartTime = receivedAtMillis;
                    currentOccupancy = true;
                }

                if (occupancyGammaBatch.size() < MAX_OCCUPANCY_BATCH_SIZE) {
                    occupancyGammaBatch.addLast(gamma);
                } else if (!gammaBatchCapWarned) {
                    gammaBatchCapWarned = true;
                    parentSensor.getLogger().warn(
                            "Occupancy gamma batch reached {} sample limit; retaining existing window samples",
                            MAX_OCCUPANCY_BATCH_SIZE);
                }

                var counts = getGammaForegroundCountsPerSecond();
                if (counts != null) {
                    parentSensor.getGammaThresholdOutput().onNewForeground(counts);
                    parentSensor.getGammaOutput().onNewMessage(csvLine, System.currentTimeMillis(), ALARM, counts);
                }

                isGammaAlarm = true;
            }

            case "GS" -> {
                int gamma = parseAndSum4NonNegativeChannels(csvLine);
                gammaScanRunningSumBatch.addLast(csvLine);

                //usually the foreground value will switch to "GA" in an alarm state
                if (!currentOccupancy) {
                    occupancyStartTime = receivedAtMillis;
                    currentOccupancy = true;
                }
                if (occupancyGammaBatch.size() < MAX_OCCUPANCY_BATCH_SIZE) {
                    occupancyGammaBatch.addLast(gamma);
                } else if (!gammaBatchCapWarned) {
                    gammaBatchCapWarned = true;
                    parentSensor.getLogger().warn(
                            "Occupancy gamma batch reached {} sample limit; retaining existing window samples",
                            MAX_OCCUPANCY_BATCH_SIZE);
                }

                var counts = getGammaForegroundCountsPerSecond();
                if (counts != null) {
                    parentSensor.getGammaThresholdOutput().onNewForeground(counts);
                    parentSensor.getGammaOutput().onNewMessage(csvLine, System.currentTimeMillis(), SCAN, counts);
                }
            }

            case "NA" -> {
                int neutron = parseAndSum4NonNegativeChannels(csvLine);
                if (!currentOccupancy) {
                    occupancyStartTime = receivedAtMillis;
                    currentOccupancy = true;
                }
                if (occupancyNeutronBatch.size() < MAX_OCCUPANCY_BATCH_SIZE) {
                    occupancyNeutronBatch.addLast(neutron);
                } else if (!neutronBatchCapWarned) {
                    neutronBatchCapWarned = true;
                    parentSensor.getLogger().warn(
                            "Occupancy neutron batch reached {} sample limit; retaining existing window samples",
                            MAX_OCCUPANCY_BATCH_SIZE);
                }
                parentSensor.getNeutronOutput().onNewMessage(csvLine, System.currentTimeMillis(), ALARM);

                isNeutronAlarm = true;
            }

            case "NS" -> {
                int neutron = parseAndSum4NonNegativeChannels(csvLine);
                if (!currentOccupancy) {
                    occupancyStartTime = receivedAtMillis;
                    currentOccupancy = true;
                }
                if (occupancyNeutronBatch.size() < MAX_OCCUPANCY_BATCH_SIZE) {
                    occupancyNeutronBatch.addLast(neutron);
                } else if (!neutronBatchCapWarned) {
                    neutronBatchCapWarned = true;
                    parentSensor.getLogger().warn(
                            "Occupancy neutron batch reached {} sample limit; retaining existing window samples",
                            MAX_OCCUPANCY_BATCH_SIZE);
                }
                parentSensor.getNeutronOutput().onNewMessage(csvLine, System.currentTimeMillis(), SCAN);

            }

            case "GX" -> {
                if (csvLine.length < 3) {
                    throw new IllegalArgumentException("Malformed GX frame: expected at least 3 fields");
                }
                int parsedOccCount = parseNonNegativeInt(csvLine[1]);
                // Per PNNL TSA VM-250 protocol, GX field 2 carries cumulative neutron counts
                // since midnight (not neutron background rate). Validate/warn on negative or
                // non-finite values, while populating Occupancy.neutronBackground from the
                // latest 4-channel NB background count rate (cps), defaulting to 0.0 when no
                // valid NB frame has been observed yet.
                double gxCumulativeNeutron = Double.parseDouble(csvLine[2].trim());
                if (!Double.isFinite(gxCumulativeNeutron) || gxCumulativeNeutron < 0.0) {
                    parentSensor.getLogger().warn("Clamping invalid GX cumulative neutron count value: {}", csvLine[2]);
                }
                double cachedNb = latestNeutronBackgroundCps;
                double rawNeutronBg = (Double.isFinite(cachedNb) && cachedNb >= 0.0) ? cachedNb : 0.0;

                int gammaBatchSize = occupancyGammaBatch.size();
                int neutronBatchSize = occupancyNeutronBatch.size();
                if ((gammaBatchSize > 50 && neutronBatchSize == 0)
                        || (neutronBatchSize > 50 && gammaBatchSize == 0)
                        || (gammaBatchSize > 0 && neutronBatchSize > 0
                            && Math.abs(gammaBatchSize - neutronBatchSize) > Math.max(50, 4 * Math.min(gammaBatchSize, neutronBatchSize)))) {
                    parentSensor.getLogger().warn(
                            "Occupancy batch size mismatch on GX for sensor {}: gammaSamples={}, neutronSamples={}",
                            parentSensor.getUniqueIdentifier(), gammaBatchSize, neutronBatchSize);
                }

                occupancyEndTime = receivedAtMillis;
                gammaMax = getGammaMax(occupancyGammaBatch);
                neutronMax = getNeutronMax(occupancyNeutronBatch);
                boolean hadGammaAlarm = Boolean.TRUE.equals(isGammaAlarm);
                boolean hadNeutronAlarm = Boolean.TRUE.equals(isNeutronAlarm);

                Occupancy occupancy = new Occupancy.Builder()
                        .occupancyCount(parsedOccCount)
                        .startTime(occupancyStartTime/1000d)
                        .endTime(occupancyEndTime/1000d)
                        .samplingTime(receivedAtMillis/1000d)
                        .neutronBackground(rawNeutronBg)
                        .gammaAlarm(hadGammaAlarm)
                        .neutronAlarm(hadNeutronAlarm)
                        .maxGammaCount(gammaMax)
                        .maxNeutronCount(neutronMax)
                        .build();

                currentOccupancy = false;
                isGammaAlarm = false;
                isNeutronAlarm = false;
                gammaBatchCapWarned = false;
                neutronBatchCapWarned = false;

                gammaScanRunningSumBatch.clear();
                //clear max batches for next occupancy
                occupancyNeutronBatch.clear();
                occupancyGammaBatch.clear();

                Optional<EmlEvaluationResult> emlEvaluation = Optional.empty();
                var eml = parentSensor.getEmlService();
                if (isEmlActive() && eml != null) {
                    emlEvaluation = eml.processCurrentOccupancy();
                    if (emlEvaluation.isPresent()) {
                        EmlEvaluationResult eval = emlEvaluation.get();
                        if (hadGammaAlarm && !hadNeutronAlarm && eval.isAutoReleaseNonThreat()) {
                            occupancy.addAdjudicatedId(Adjudication.EML_NON_THREAT_MARKER);
                            occupancy.recordAdjudicationCode(Adjudication.EML_NON_THREAT_CODE);
                            PendingEmlAutoAdjudicationRegistry.register(
                                    parentSensor.getUniqueIdentifier(),
                                    occupancy.getSamplingTime(),
                                    occupancy.getOccupancyCount(),
                                    eval);
                        }
                    }
                }

                parentSensor.getOccupancyOutput().setData(occupancy);

                if (emlEvaluation.isPresent()) {
                    EmlEvaluationResult eval = emlEvaluation.get();
                    if (parentSensor.getEmlScanContextualOutput() != null)
                        parentSensor.getEmlScanContextualOutput().handleScanContextualMessage(eval);
                    if (parentSensor.getEmlContextualOutput() != null)
                        parentSensor.getEmlContextualOutput().handleContextualMessage(eval);
                    if (parentSensor.getEmlAnalysisOutput() != null)
                        parentSensor.getEmlAnalysisOutput().handleAnalysisMessage(eval);
                }
            }

            // -------------------- OTHER STATE
            case "TC" -> parentSensor.getTamperOutput().onNewMessage(false);

            case "TT" -> parentSensor.getTamperOutput().onNewMessage(true);

            case "SP" -> parentSensor.getSpeedOutput().onNewMessage(csvLine);

            case "SG1" -> {
                setupGamma1 = csvLine;
                parentSensor.onSetupGamma1Received(csvLine);
            }

            case "SG2" -> {
                setupGamma2 = csvLine;
                parentSensor.onSetupGamma2Received(csvLine);
            }

            case "SG3" -> {
                SetupGammaOutput setupGammaOut = parentSensor.getSetupGammaOutput();
                if (setupGammaOut != null
                        && setupGamma1 != null && setupGamma1.length >= 6
                        && setupGamma2 != null && setupGamma2.length >= 7) {
                    setupGammaOut.onNewMessage(setupGamma1, setupGamma2, csvLine);
                } else {
                    parentSensor.onSetupGamma3Received(csvLine);
                }
                setupGamma1 = null;
                setupGamma2 = null;
            }

            case "SN1" -> {
                setupNeutron1 = csvLine;
                parentSensor.onSetupNeutron1Received(csvLine);
            }

            case "SN2" -> {
                SetupNeutronOutput setupNeutronOut = parentSensor.getSetupNeutronOutput();
                if (setupNeutronOut != null && setupNeutron1 != null && setupNeutron1.length >= 7) {
                    setupNeutronOut.onNewMessage(setupNeutron1, csvLine);
                } else {
                    parentSensor.onSetupNeutron2Received(csvLine);
                }
                setupNeutron1 = null;
            }
        }

        if (gammaScanRunningSumBatch.size() > 4) {
            gammaScanRunningSumBatch.removeFirst();
        }
    }

    private int getGammaMax(List<Integer> gammaBatch) {
        if (gammaBatch == null || gammaBatch.size() < 5) {
            return 0;
        }

        int windowSize = 5;
        long currentSum = 0L;
        long maxSum;

        for (int i = 0; i < windowSize; i++) {
            currentSum += Math.max(0, gammaBatch.get(i));
        }
        maxSum = currentSum;

        for (int i = windowSize; i < gammaBatch.size(); i++) {
            currentSum += Math.max(0, gammaBatch.get(i)) - Math.max(0, gammaBatch.get(i - windowSize));
            if (currentSum > maxSum) {
                maxSum = currentSum;
            }
        }

        return (int) Math.min(maxSum, Integer.MAX_VALUE);
    }

    /**
     * Fast-path ASCII CSV line splitter for 250-500 Hz RPM frames.
     *
     * <p>Standard Rapiscan lines are unquoted, comma-separated tokens (for example
     * {@code GA,123,456,789,321}). Scanning directly with {@link String#indexOf(int, int)}
     * eliminates per-line {@code StringReader}, 16 KiB {@code BufferedReader}, and
     * {@code CSVReader} allocations while delegating any line containing quotes,
     * backslash escapes, or embedded line breaks to {@link CSVReader} for exact
     * RFC-4180 / OpenCSV parity (including malformed-quote exception semantics).</p>
     */
    static String[] splitCsvLine(String line) throws IOException {
        if (line == null || line.isEmpty()) {
            return EMPTY_TOKENS;
        }
        int len = line.length();
        int fieldCount = 1;
        for (int i = 0; i < len; i++) {
            char c = line.charAt(i);
            if (c == ',') {
                fieldCount++;
            } else if (c == '"' || c == '\\' || c == '\n' || c == '\r') {
                return parseCsvLineWithOpenCsv(line);
            }
        }
        if (fieldCount == 1) {
            return new String[]{line};
        }
        String[] tokens = new String[fieldCount];
        int tokenIndex = 0;
        int start = 0;
        int comma = line.indexOf(',');
        while (comma >= 0) {
            tokens[tokenIndex++] = line.substring(start, comma);
            start = comma + 1;
            comma = line.indexOf(',', start);
        }
        tokens[tokenIndex] = line.substring(start);
        return tokens;
    }

    private static String[] parseCsvLineWithOpenCsv(String line) throws IOException {
        try (CSVReader csvReader = new CSVReader(new StringReader(line))) {
            List<String[]> rows = csvReader.readAll();
            if (rows.isEmpty() || rows.get(0) == null) {
                return EMPTY_TOKENS;
            }
            return rows.get(0);
        } catch (CsvException e) {
            throw new IOException("Malformed CSV line", e);
        }
    }

    static int getNeutronMax(List<Integer> neutronBatch) {
        if (neutronBatch == null || neutronBatch.isEmpty()) {
            return 0;
        }
        return Collections.max(neutronBatch);
    }

}
