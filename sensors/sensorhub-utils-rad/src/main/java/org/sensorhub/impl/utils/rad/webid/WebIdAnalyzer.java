package org.sensorhub.impl.utils.rad.webid;

import gov.sandia.specutils.SpecUtilsNativeLoader;
import net.opengis.swe.v20.DataBlock;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.common.IdEncoder;
import org.sensorhub.api.data.IDataProducerModule;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.obs.DataStreamKey;
import org.sensorhub.api.module.IModule;
import org.sensorhub.impl.system.SystemDatabaseTransactionHandler;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.cambio.CambioConverter;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.sensorhub.impl.utils.rad.model.WebIdAnalysis;
import org.sensorhub.impl.utils.rad.output.N42Output;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

public class WebIdAnalyzer {
    private static final Logger logger = LoggerFactory.getLogger(WebIdAnalyzer.class);

    public static final int MAX_SPECTROSCOPY_INPUT_BYTES = 32 * 1024 * 1024;
    public static final int MAX_SPE_LINES = 131_072;
    public static final int MAX_VENDOR_NUCLIDES = 128;
    public static final int MAX_SPE_METADATA_FIELD_LENGTH = 256;
    private static final int MAX_SPE_SECTION_LINES = 1_024;

    private static final String RADDATA_PREFIX = "RADDATA://";
    private static final Set<String> SPECTROSCOPIC_EXTENSIONS = Set.of(
            ".n42", ".spe", ".spc", ".chn", ".pcf", ".cnf", ".tka", ".mca", ".phd", ".lzs", ".mps", ".aram"
    );

    ISensorHub hub;
    WebIdClient webIdClient;
    IdEncoder obsIdEncoder;

    private record VendorNuclide(String name, String category, String confidence) {}

    public WebIdAnalyzer(WebIdClient webIdClient, ISensorHub hub) {
        this.hub = hub;
        this.webIdClient = webIdClient;
        this.obsIdEncoder = hub != null && hub.getIdEncoders() != null ? hub.getIdEncoders().getObsIdEncoder() : null;
    }

    /**
     * Determines whether an uploaded file/payload contains spectroscopic radiation data
     * that should be parsed and published to OSCAR's {@link N42Output}.
     */
    public static boolean isSpectroscopicPayload(String fileName, byte[] data) {
        if (isRadDataQrCodeBytes(data)) {
            return true;
        }
        String lowerName = fileName != null ? fileName.trim().toLowerCase(Locale.ROOT) : "";
        for (String ext : SPECTROSCOPIC_EXTENSIONS) {
            if (lowerName.endsWith(ext)) {
                return true;
            }
        }
        if (lowerName.endsWith(".n42.xml")) {
            return true;
        }
        if (data != null && data.length > 0 && (lowerName.endsWith(".xml") || lowerName.isEmpty())) {
            int probeLen = Math.min(data.length, 4096);
            String head = new String(data, 0, probeLen, StandardCharsets.UTF_8);
            return head.contains("<RadInstrumentData")
                    || head.contains("<N42InstrumentData")
                    || head.contains("<RadSamplerData")
                    || head.contains("$SPEC_REM:")
                    || head.contains("$MEAS_TIM:")
                    || head.contains("$DATA:");
        }
        return false;
    }

    /**
     * Converts (if needed) and publishes spectroscopic foreground/background attachments to the lane's
     * {@link N42Output} datastream so OSCAR's N42 Report section always renders device spectra and alarms.
     *
     * @return {@code true} if at least one spectroscopic part was parsed and published
     */
    public boolean publishLocalN42Report(WebIdRequestContext webIdContext) {
        if (webIdContext == null || webIdContext.laneUid == null || webIdContext.laneUid.isBlank()) {
            return false;
        }

        N42Output<?> n42output = resolveLaneN42Output(webIdContext.laneUid);
        PersistedLaneDataStream detachedStream = (n42output == null)
                ? resolvePersistedLaneDataStream(webIdContext.laneUid, N42Output.SENSOR_OUTPUT_NAME)
                : null;
        if (n42output == null && detachedStream == null) {
            logger.warn("No live or persisted N42Output found on lane {} for spectroscopic upload", webIdContext.laneUid);
            return false;
        }

        String dir = webIdContext.getDirectory() != null ? webIdContext.getDirectory() : "";
        Path objectDir = Path.of(dir);
        String occupancyObsId = webIdContext.occupancyObsId;

        boolean published = false;
        String fgName = webIdContext.hasForegroundFileName()
                ? webIdContext.getForegroundFileName()
                : webIdContext.getObjectKey();
        if (webIdContext.foregroundData != null
                && !isRadDataQrCode(webIdContext.foregroundData)
                && isSpectroscopicPayload(fgName, webIdContext.foregroundData)) {
            published |= publishSinglePartToN42(n42output, detachedStream, webIdContext.foregroundData, fgName, objectDir, occupancyObsId);
        }

        if (webIdContext.backgroundData != null
                && webIdContext.hasBackgroundFileName()
                && !isRadDataQrCode(webIdContext.backgroundData)
                && isSpectroscopicPayload(webIdContext.getBackgroundFileName(), webIdContext.backgroundData)) {
            published |= publishSinglePartToN42(
                    n42output,
                    detachedStream,
                    webIdContext.backgroundData,
                    webIdContext.getBackgroundFileName(),
                    objectDir,
                    occupancyObsId
            );
        }
        return published;
    }

    private boolean publishSinglePartToN42(
            N42Output<?> n42output,
            PersistedLaneDataStream detachedStream,
            byte[] rawBytes,
            String rawFileName,
            Path objectDir,
            String occupancyObsId
    ) {
        String effectiveName = (rawFileName != null && !rawFileName.isBlank())
                ? rawFileName
                : (UUID.randomUUID() + ".n42");
        try {
            String n42Xml = toEnrichedN42Xml(rawBytes, effectiveName);
            if (n42Xml != null && !n42Xml.isBlank()) {
                String storedName = objectDir.toString().isEmpty()
                        ? effectiveName
                        : objectDir.resolve(effectiveName).toString();
                if (n42output != null) {
                    n42output.onNewMessage(n42Xml, storedName, occupancyObsId);
                    return true;
                } else if (detachedStream != null && hub != null) {
                    DataBlock n42Block = N42Output.parseToDataBlock(n42Xml, storedName, occupancyObsId);
                    var txnHandler = new SystemDatabaseTransactionHandler(hub.getEventBus(), detachedStream.writeDb());
                    var dsHandler = txnHandler.getDataStreamHandler(detachedStream.dataStreamId());
                    if (dsHandler != null) {
                        dsHandler.addObs(n42Block);
                        return true;
                    }
                }
            }
        } catch (Throwable e) {
            logger.error("Failed to publish N42 report for spectroscopic file {}", effectiveName, e);
        }
        return false;
    }

    private record PersistedLaneDataStream(IObsSystemDatabase writeDb, BigId dataStreamId) {}

    private PersistedLaneDataStream resolvePersistedLaneDataStream(String laneUid, String outputName) {
        if (hub == null || laneUid == null || laneUid.isBlank() || outputName == null || outputName.isBlank()) {
            return null;
        }
        try {
            IObsSystemDatabase driverDb = hub.getSystemDriverRegistry() != null
                    ? hub.getSystemDriverRegistry().getDatabase(laneUid)
                    : null;
            if (driverDb != null && !driverDb.isReadOnly() && driverDb.isOpen() && driverDb.getObservationStore() != null) {
                BigId dsId = findNewestDataStreamId(driverDb, laneUid, outputName);
                if (dsId != null) {
                    return new PersistedLaneDataStream(driverDb, dsId);
                }
            }
            var dbRegistry = hub.getDatabaseRegistry();
            if (dbRegistry == null) {
                return null;
            }
            var federatedDb = dbRegistry.getFederatedDatabase();
            if (federatedDb == null || federatedDb.getDataStreamStore() == null) {
                return null;
            }
            DataStreamFilter filter = new DataStreamFilter.Builder()
                    .withSystems()
                    .withUniqueIDs(laneUid)
                    .done()
                    .withOutputNames(outputName)
                    .withAllVersions()
                    .build();
            BigId bestId = null;
            IObsSystemDatabase bestDb = null;
            try (var entries = federatedDb.getDataStreamStore().selectEntries(filter)) {
                var iter = entries.iterator();
                while (iter.hasNext()) {
                    var entry = iter.next();
                    BigId candidateId = entry.getKey() != null ? entry.getKey().getInternalID() : null;
                    if (candidateId == null) {
                        continue;
                    }
                    IObsSystemDatabase writeDb = dbRegistry.getObsDatabaseByNum(candidateId.getScope());
                    if (writeDb == null || writeDb.isReadOnly() || !writeDb.isOpen()) {
                        continue;
                    }
                    if (bestId == null
                            || (bestId.getScope() == 0 && candidateId.getScope() > 0)
                            || (candidateId.getScope() == bestId.getScope() && candidateId.compareTo(bestId) > 0)) {
                        bestId = candidateId;
                        bestDb = writeDb;
                    }
                }
            }
            return (bestDb != null && bestId != null) ? new PersistedLaneDataStream(bestDb, bestId) : null;
        } catch (Exception e) {
            logger.error("Failed to resolve persisted {} datastream for lane UID: {}", outputName, laneUid, e);
            return null;
        }
    }

    private static BigId findNewestDataStreamId(IObsSystemDatabase db, String laneUid, String outputName) {
        DataStreamFilter filter = new DataStreamFilter.Builder()
                .withSystems()
                .withUniqueIDs(laneUid)
                .done()
                .withOutputNames(outputName)
                .withAllVersions()
                .build();
        try (var keys = db.getObservationStore().getDataStreams().selectKeys(filter)) {
            BigId best = null;
            var iter = keys.iterator();
            while (iter.hasNext()) {
                BigId id = iter.next().getInternalID();
                if (id != null && (best == null || id.compareTo(best) > 0)) {
                    best = id;
                }
            }
            return best;
        }
    }

    private IObsSystemDatabase resolveWritableLaneDatabase(String laneUid, BigId fallbackObsId) {
        if (hub == null) {
            return null;
        }
        if (laneUid != null && !laneUid.isBlank() && hub.getSystemDriverRegistry() != null) {
            IObsSystemDatabase driverDb = hub.getSystemDriverRegistry().getDatabase(laneUid);
            if (driverDb != null && !driverDb.isReadOnly() && driverDb.isOpen()) {
                return driverDb;
            }
        }
        var dbRegistry = hub.getDatabaseRegistry();
        if (dbRegistry == null) {
            return null;
        }
        if (fallbackObsId != null) {
            IObsSystemDatabase scoped = dbRegistry.getObsDatabaseByNum(fallbackObsId.getScope());
            if (scoped != null && !scoped.isReadOnly() && scoped.isOpen()) {
                return scoped;
            }
        }
        PersistedLaneDataStream occOrWebId = resolvePersistedLaneDataStream(laneUid, "webIdAnalysis");
        if (occOrWebId != null) {
            return occOrWebId.writeDb();
        }
        return null;
    }

    private N42Output<?> resolveLaneN42Output(String laneUid) {
        if (hub == null || hub.getModuleRegistry() == null || laneUid == null || laneUid.isBlank()) {
            return null;
        }
        try {
            for (IModule<?> module : hub.getModuleRegistry().getLoadedModules()) {
                if (module instanceof IDataProducerModule<?> producer && module.isStarted()) {
                    try {
                        if (laneUid.equals(producer.getUniqueIdentifier())) {
                            var out = producer.getOutputs().get(N42Output.SENSOR_OUTPUT_NAME);
                            if (out instanceof N42Output<?> n42) {
                                return n42;
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception e) {
            logger.error("Failed to resolve lane N42Output for UID: {}", laneUid, e);
        }
        return null;
    }

    public WebIdAnalysis processWebIdRequest(WebIdRequestContext webIdContext) {
        // Always publish local N42 spectrum & device alarm report first
        publishLocalN42Report(webIdContext);
        return analyzeWithoutLocalPublish(webIdContext);
    }

    /**
     * Runs isotope identification (custom override, remote WebID, or custom fallback) without
     * re-publishing the local N42 report, for callers that already invoked
     * {@link #publishLocalN42Report(WebIdRequestContext)} directly.
     */
    public WebIdAnalysis analyzeWithoutLocalPublish(WebIdRequestContext webIdContext) {
        SpectroscopyRuntimeRegistry specRegistry = SpectroscopyRuntimeRegistry.forHub(hub);
        if (specRegistry.isOverrideModeActive()) {
            logger.info("Custom spectroscopy extension active in override mode; evaluating locally for {}",
                    webIdContext.getForegroundFileName());
            return processCustomSpectroscopyAnalysis(webIdContext, specRegistry);
        }

        WebIdAnalysis analysis = null;
        boolean reachable = webIdClient != null && webIdClient.isReachable();
        logger.info("WebID reachability check: client={}, reachable={}", webIdClient != null ? "present" : "null", reachable);
        if (reachable) {
            analysis = processWebIdAnalysis(webIdContext);
        } else {
            logger.info("WebID unreachable; local N42 report published for (objectKey={}, foregroundFileName={})",
                    webIdContext.getObjectKey(), webIdContext.getForegroundFileName());
        }

        if ((analysis == null || analysis.hasError()) && specRegistry.isCustomLoaded()) {
            logger.info("Falling back to custom spectroscopy extension '{}' for {}",
                    specRegistry.getStatus().algorithmId(), webIdContext.getForegroundFileName());
            WebIdAnalysis customResult = processCustomSpectroscopyAnalysis(webIdContext, specRegistry);
            if (customResult != null) {
                analysis = customResult;
            }
        }
        return analysis;
    }

    private WebIdAnalysis processCustomSpectroscopyAnalysis(
            WebIdRequestContext webIdContext,
            SpectroscopyRuntimeRegistry specRegistry
    ) {
        try {
            if (webIdContext == null || webIdContext.foregroundData == null) {
                return null;
            }
            String fgName = webIdContext.hasForegroundFileName()
                    ? webIdContext.getForegroundFileName()
                    : webIdContext.getObjectKey();
            String enrichedXml = null;
            if (!isRadDataQrCode(webIdContext.foregroundData)) {
                try {
                    enrichedXml = toEnrichedN42Xml(webIdContext.foregroundData, fgName);
                } catch (Throwable ignored) {
                }
            }
            SpectroscopyAnalysisInput input = new SpectroscopyAnalysisInput(
                    webIdContext.foregroundData,
                    fgName,
                    webIdContext.backgroundData,
                    webIdContext.getBackgroundFileName(),
                    enrichedXml,
                    webIdContext.drf,
                    webIdContext.synthesizeBackground
            );
            WebIdAnalysis analysis = specRegistry.evaluate(input);
            if (analysis == null) {
                return null;
            }
            return persistAndLinkWebIdAnalysis(webIdContext, analysis);
        } catch (Exception e) {
            logger.error("Custom spectroscopy extension analysis failed", e);
            return null;
        }
    }

    private WebIdAnalysis processWebIdAnalysis(WebIdRequestContext webIdContext) {
        try {
            if (webIdContext.foregroundData == null) {
                throw new IllegalArgumentException("Foreground data is null");
            }

            boolean isQrCodeData = isRadDataQrCode(webIdContext.foregroundData);
            String fgName = webIdContext.hasForegroundFileName()
                    ? webIdContext.getForegroundFileName()
                    : webIdContext.getObjectKey();

            WebIdAnalysis analysis = analyzeWithSmartFallback(webIdContext, fgName, isQrCodeData);
            if (analysis == null) {
                return null;
            }
            return persistAndLinkWebIdAnalysis(webIdContext, analysis);
        } catch (Exception e) {
            logger.error("WebId analysis processing failed", e);
            return null;
        }
    }

    private WebIdAnalysis persistAndLinkWebIdAnalysis(WebIdRequestContext webIdContext, WebIdAnalysis analysis) {
        analysis.setSampleTime(Instant.now());
        analysis.setOccupancyObsId(webIdContext.occupancyObsId != null ? webIdContext.occupancyObsId : "");

        // Insert WebId observation into lane database (supports both active and retired/stopped lanes)
        String encodedWebIdObsId = null;
        if (webIdContext.laneUid != null && !webIdContext.laneUid.isBlank() && hub != null && obsIdEncoder != null) {
            try {
                PersistedLaneDataStream webIdStream = resolvePersistedLaneDataStream(webIdContext.laneUid, "webIdAnalysis");
                if (webIdStream == null) {
                    logger.error("No webIdAnalysis datastream found for lane: {}", webIdContext.laneUid);
                    return analysis;
                }

                DataBlock webIdDataBlock = WebIdAnalysis.fromWebIdAnalysis(analysis);

                var txnHandler = new SystemDatabaseTransactionHandler(hub.getEventBus(), webIdStream.writeDb());
                var dsHandler = txnHandler.getDataStreamHandler(webIdStream.dataStreamId());
                if (dsHandler == null) {
                    logger.error("No writable datastream handler for webIdAnalysis on lane: {}", webIdContext.laneUid);
                    return analysis;
                }
                var obsId = dsHandler.addObs(webIdDataBlock);

                encodedWebIdObsId = obsIdEncoder.encodeID(obsId);
                logger.info("WebId analysis observation stored with ID: {}", encodedWebIdObsId);
            } catch (Exception e) {
                logger.error("Failed to insert WebId observation into lane database", e);
            }
        }

        // Attach WebId obs ID to occupancy observation
        if (encodedWebIdObsId != null
                && webIdContext.occupancyObsId != null
                && !webIdContext.occupancyObsId.isBlank()
                && webIdContext.laneUid != null
                && hub != null
                && obsIdEncoder != null) {
            try {
                BigId decodedOccObsId = obsIdEncoder.decodeID(webIdContext.occupancyObsId);
                var laneDb = resolveWritableLaneDatabase(webIdContext.laneUid, decodedOccObsId);
                if (laneDb == null) {
                    logger.error("No database found for lane UID when updating occupancy: {}", webIdContext.laneUid);
                    return analysis;
                }

                var obsStore = laneDb.getObservationStore();
                var obs = obsStore.get(decodedOccObsId);
                if (obs == null) {
                    logger.error("Occupancy observation not found for ID: {}", webIdContext.occupancyObsId);
                    return analysis;
                }

                var dsInfo = obsStore.getDataStreams().get(new DataStreamKey(obs.getDataStreamID()));
                var occupancyRecord = dsInfo != null ? dsInfo.getRecordStructure() : null;

                var occupancy = OccupancyExtended.readOccupancy(occupancyRecord, obs.getResult());
                occupancy.addWebIdObsId(encodedWebIdObsId);

                DataBlock newOccupancyResult = OccupancyExtended.writeOccupancy(occupancyRecord, occupancy);
                obs.getResult().setUnderlyingObject(newOccupancyResult.getUnderlyingObject());
                obs.getResult().updateAtomCount();

                obsStore.put(decodedOccObsId, obs);
                logger.info("Occupancy observation {} updated with WebId obs ID: {}", webIdContext.occupancyObsId, encodedWebIdObsId);
            } catch (Exception e) {
                logger.error("Failed to update occupancy observation with WebId obs ID", e);
            }
        }

        return analysis;
    }

    private WebIdAnalysis analyzeWithSmartFallback(
            WebIdRequestContext webIdContext,
            String fgName,
            boolean isQrCodeData
    ) throws Exception {
        byte[] fgPayload = webIdContext.foregroundData;
        String rawText = isQrCodeData ? "" : new String(fgPayload, StandardCharsets.UTF_8);

        // RadComm Syclone <RadSamplerData> is proprietary XML not natively parsed by Sandia WebID; convert upfront
        if (!isQrCodeData && rawText.contains("<RadSamplerData")) {
            String converted = convertRadSamplerDataToN42(rawText);
            if (converted != null) {
                fgPayload = converted.getBytes(StandardCharsets.UTF_8);
            }
        }

        byte[] bgPayload = webIdContext.backgroundData;
        if (bgPayload != null && !isN42_2012(bgPayload)) {
            try {
                String bgXml = toEnrichedN42Xml(bgPayload, webIdContext.getBackgroundFileName());
                if (bgXml != null) {
                    bgPayload = bgXml.getBytes(StandardCharsets.UTF_8);
                }
            } catch (Throwable ignored) {
            }
        }

        // Sandia WebID prohibits synthesizeBackground=true when an explicit background file is provided
        boolean synthBg = bgPayload == null && webIdContext.synthesizeBackground;
        String requestedDrf = (webIdContext.drf != null && !webIdContext.drf.isBlank())
                ? webIdContext.drf.trim()
                : "auto";
        boolean autoDrfRequested = "auto".equalsIgnoreCase(requestedDrf);

        WebIdAnalysis firstAttempt = null;
        Exception firstException = null;
        try {
            firstAttempt = webIdClient.analyze(buildRequest(fgPayload, bgPayload, requestedDrf, synthBg));
            if (firstAttempt != null && firstAttempt.getAnalysisError() == 0) {
                logger.info("WebID analysis succeeded on initial attempt (drf={})", firstAttempt.getDrf());
                return firstAttempt;
            }
        } catch (Exception e) {
            firstException = e;
            if (isQrCodeData) {
                throw new IOException("WebID analysis failed for QR code data", e);
            }
        }

        if (isQrCodeData) {
            return firstAttempt;
        }

        String errMsg = firstAttempt != null && firstAttempt.getErrorMessage() != null
                ? firstAttempt.getErrorMessage()
                : (firstException != null && firstException.getMessage() != null ? firstException.getMessage() : "");
        String lowerErr = errMsg.toLowerCase(Locale.ROOT);
        logger.info("WebID initial attempt incomplete (err={}), attempting smart N42/DRF fallback", errMsg);

        // When Sandia WebID natively parses an IAEA .spe file except for unknown DRF (e.g. GR1-1 / SNIPER GN),
        // retry the original .spe payload with our inferred DRF first before converting to synthetic N42.
        if (autoDrfRequested && lowerErr.contains("detector type") && isIaeaSpeText(rawText)) {
            String speDrf = inferFallbackDrf(fgName, rawText, "");
            try {
                WebIdAnalysis speDrfAttempt = webIdClient.analyze(buildRequest(webIdContext.foregroundData, bgPayload, speDrf, synthBg));
                if (speDrfAttempt != null && speDrfAttempt.getAnalysisError() == 0) {
                    logger.info("WebID raw .spe retry succeeded with inferred DRF={}", speDrf);
                    return speDrfAttempt;
                }
            } catch (Exception ignored) {
            }
        }

        String n42Xml;
        try {
            n42Xml = toEnrichedN42Xml(webIdContext.foregroundData, fgName);
        } catch (Throwable convErr) {
            if (firstAttempt != null) {
                return firstAttempt;
            }
            if (firstException != null) {
                throw firstException;
            }
            throw new IOException("Spectroscopic conversion failed", convErr);
        }

        boolean retrySynthBg = synthBg;
        if (lowerErr.contains("more than one foreground") || countRadMeasurements(n42Xml) > 2) {
            n42Xml = trimMultiSampleN42(n42Xml);
        }
        boolean hasEmbeddedBg = n42Xml.contains("<MeasurementClassCode>Background</MeasurementClassCode>");
        if (bgPayload == null) {
            retrySynthBg = !hasEmbeddedBg;
        }

        String retryDrf = requestedDrf;
        if (autoDrfRequested && (lowerErr.contains("detector type")
                || lowerErr.contains("failed to parse")
                || rawText.contains("<RadSamplerData"))) {
            retryDrf = inferFallbackDrf(fgName, rawText, n42Xml);
        }

        byte[] retryFgBytes = n42Xml.getBytes(StandardCharsets.UTF_8);
        WebIdAnalysis retryAttempt = webIdClient.analyze(buildRequest(retryFgBytes, bgPayload, retryDrf, retrySynthBg));
        if (retryAttempt != null && retryAttempt.getAnalysisError() != 0 && autoDrfRequested) {
            String retryErr = retryAttempt.getErrorMessage() != null
                    ? retryAttempt.getErrorMessage().toLowerCase(Locale.ROOT)
                    : "";
            if (retryErr.contains("detector type")) {
                String fallbackDrf = inferFallbackDrf(fgName, rawText, n42Xml);
                String nextDrf = fallbackDrf.equals(retryDrf) ? "2x2/NaI" : fallbackDrf;
                retryAttempt = webIdClient.analyze(buildRequest(retryFgBytes, bgPayload, nextDrf, retrySynthBg));
            }
        }
        return retryAttempt != null ? retryAttempt : firstAttempt;
    }

    private static WebIdRequest buildRequest(byte[] fg, byte[] bg, String drf, boolean synthBg) {
        WebIdRequest.Builder builder = new WebIdRequest.Builder()
                .foreground(new ByteArrayInputStream(fg))
                .synthesizeBackground(synthBg);
        if (bg != null) {
            builder.background(new ByteArrayInputStream(bg));
        }
        if (drf != null && !drf.isBlank() && !"auto".equalsIgnoreCase(drf.trim())) {
            builder.drf(drf.trim());
        }
        return builder.build();
    }

    /**
     * Converts any supported spectroscopic payload into sanitized ANSI N42.42-2012 XML while preserving
     * vendor-embedded nuclide identifications (such as FLIR {@code $FLIR_ANALYSIS_RESULTS:} in {@code .spe}
     * and RadComm Syclone {@code <RadSamplerData><IdentificationData><Isotopes>} in {@code .xml}).
     */
    public String toEnrichedN42Xml(byte[] rawBytes, String fileName) throws Exception {
        if (rawBytes == null || rawBytes.length == 0) {
            return null;
        }
        if (rawBytes.length > MAX_SPECTROSCOPY_INPUT_BYTES) {
            throw new IllegalArgumentException("Spectroscopy payload exceeds maximum allowed size of "
                    + MAX_SPECTROSCOPY_INPUT_BYTES + " bytes");
        }
        boolean xmlValidated = false;
        if (CambioConverter.looksLikeXml(rawBytes)) {
            RADHelper.validateSpectroscopicXml(rawBytes);
            xmlValidated = true;
        }
        String rawText = new String(rawBytes, StandardCharsets.UTF_8);
        if (isN42_2012Text(rawText)) {
            if (!xmlValidated) {
                RADHelper.validateSpectroscopicXml(rawBytes);
            }
            return N42Output.sanitizeN42Xml(rawText);
        }
        if (rawText.contains("<RadSamplerData")) {
            if (!xmlValidated) {
                RADHelper.validateSpectroscopicXml(rawBytes);
            }
            String converted = convertRadSamplerDataToN42(rawText);
            if (converted != null) {
                return N42Output.sanitizeN42Xml(converted);
            }
        }

        List<VendorNuclide> vendorNuclides = extractFlirSpeNuclides(rawText);
        String sourceFileName = (fileName != null && !fileName.isBlank())
                ? fileName
                : (UUID.randomUUID() + ".spe");

        String sanitized = null;
        if (SpecUtilsNativeLoader.isAvailable()) {
            try {
                byte[] n42Bytes = new CambioConverter().convertToN42(new ByteArrayInputStream(rawBytes), sourceFileName);
                sanitized = N42Output.sanitizeN42Xml(new String(n42Bytes, StandardCharsets.UTF_8));
            } catch (Throwable cambioErr) {
                if (!isIaeaSpeText(rawText)) {
                    throw cambioErr instanceof Exception ex ? ex : new IOException("Cambio conversion failed", cambioErr);
                }
                logger.debug("Cambio conversion unavailable/failed for {}; using pure-Java IAEA SPE converter", sourceFileName);
            }
        }

        if (sanitized == null) {
            if (isIaeaSpeText(rawText)) {
                String convertedSpe = convertIaeaSpeToN42(rawText, sourceFileName);
                if (convertedSpe != null) {
                    sanitized = N42Output.sanitizeN42Xml(convertedSpe);
                }
            }
            if (sanitized == null) {
                // Trigger standard CambioConverter exception message when neither JNI nor pure-Java SPE applies
                byte[] n42Bytes = new CambioConverter().convertToN42(new ByteArrayInputStream(rawBytes), sourceFileName);
                sanitized = N42Output.sanitizeN42Xml(new String(n42Bytes, StandardCharsets.UTF_8));
            }
        }

        if (!vendorNuclides.isEmpty() && !sanitized.contains("<Nuclide>")) {
            sanitized = injectVendorNuclidesIntoN42(sanitized, vendorNuclides);
        }
        return sanitized;
    }

    static boolean isIaeaSpeText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return text.contains("$DATA:")
                && (text.contains("$MEAS_TIM:")
                || text.contains("$SPEC_REM:")
                || text.contains("$SPEC_ID:")
                || text.contains("$DEVICE_ID:")
                || text.contains("$DATE_MEA:"));
    }

    private static final List<DateTimeFormatter> SPE_DATE_FORMATTERS = List.of(
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("M/d/yyyy h:mm:ss a").toFormatter(Locale.US),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("M/d/yyyy H:mm:ss").toFormatter(Locale.US),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("d-M-yyyy H:mm:ss").toFormatter(Locale.US),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("M-d-yyyy H:mm:ss").toFormatter(Locale.US),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("yyyy-MM-dd H:mm:ss").toFormatter(Locale.US)
    );

    /**
     * Validates an uploaded {@code .spe} payload prior to persistence: enforces size cap,
     * XML-smuggling rejection, line-count cap ({@value #MAX_SPE_LINES}), and when IAEA ASCII
     * {@code .spe} markers are present, validates channel count ({@code <= 65,536}) and numeric finiteness.
     */
    public static void validateIaeaSpeBytes(byte[] rawBytes) {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new IllegalArgumentException("SPE payload is empty");
        }
        if (rawBytes.length > MAX_SPECTROSCOPY_INPUT_BYTES) {
            throw new IllegalArgumentException("SPE payload exceeds maximum allowed size of "
                    + MAX_SPECTROSCOPY_INPUT_BYTES + " bytes");
        }
        if (CambioConverter.looksLikeXml(rawBytes)) {
            RADHelper.validateSpectroscopicXml(rawBytes);
            return;
        }
        int lineCount = 1;
        for (byte b : rawBytes) {
            if (b == '\n' && ++lineCount > MAX_SPE_LINES) {
                throw new IllegalArgumentException("SPE payload exceeds maximum allowed line count (" + MAX_SPE_LINES + ")");
            }
        }
        String text = new String(rawBytes, StandardCharsets.UTF_8);
        if (isIaeaSpeText(text)) {
            convertIaeaSpeToN42(text, "upload.spe");
        }
    }

    /**
     * Pure-Java converter for IAEA ASCII {@code .spe} spectra (Kromek GR1, FLIR identiFINDER R300,
     * Ortec/ Detective / SNIPER-GN gamma & neutron {@code .spe}, etc.) so Linux/Docker deployments
     * work seamlessly even when the platform-specific SpecUtils JNI library is absent.
     */
    public static String convertIaeaSpeToN42(String speText, String fileName) {
        if (!isIaeaSpeText(speText)) {
            return null;
        }
        if (speText.length() > MAX_SPECTROSCOPY_INPUT_BYTES) {
            throw new IllegalArgumentException("IAEA .spe payload exceeds maximum allowed size");
        }
        String normalizedText = speText.charAt(0) == '\uFEFF' ? speText.substring(1) : speText;
        String[] lines = normalizedText.split("\\r?\\n", MAX_SPE_LINES + 2);
        if (lines.length > MAX_SPE_LINES) {
            throw new IllegalArgumentException("IAEA .spe file exceeds maximum allowed line count (" + MAX_SPE_LINES + ")");
        }

        String manufacturer = "RIID";
        String model = "Spectrometer";
        String serial = "SPE-1";
        String detKind = "NaI";
        String startIso = DateTimeFormatter.ISO_INSTANT.format(Instant.now());
        double liveSec = 60.0;
        double realSec = 60.0;
        String coeffValues = null;
        List<Double> channels = new ArrayList<>(1024);
        double flirNeutronCounts = Double.NaN;
        double flirMeanDoseUsvh = Double.NaN;
        boolean backgroundClass = false;

        String lowerFile = fileName != null ? fileName.toLowerCase(Locale.ROOT) : "";
        boolean neutronSpectrumFile = lowerFile.endsWith("-neutron.spe") || lowerFile.contains("_neutron.spe");

        for (int i = 0; i < lines.length; i++) {
            String tag = lines[i].trim();
            if (tag.isEmpty() || !tag.startsWith("$")) {
                continue;
            }
            String upperTag = tag.toUpperCase(Locale.ROOT);
            switch (upperTag) {
                case "$SPEC_REM:", "$SPEC_ID:", "$APPLICATION_ID:", "$DEVICE_ID:" -> {
                    List<String> sec = readSpeSectionLines(lines, i + 1);
                    String joined = String.join(" ", sec);
                    String lower = joined.toLowerCase(Locale.ROOT);
                    if (lower.contains("background")) {
                        backgroundClass = true;
                    }
                    if ("$SPEC_ID:".equals(upperTag) && lower.endsWith("-neutron")) {
                        neutronSpectrumFile = true;
                    }
                    if (lower.contains("gr-1") || lower.contains("gr1") || lower.contains("kromek") || lower.contains("sab3r")) {
                        manufacturer = "Kromek";
                        model = "GR1";
                        detKind = "CZT";
                    } else if (lower.contains("r300") || lower.contains("identifinder")) {
                        manufacturer = "FLIR";
                        model = "identiFINDER R300";
                        detKind = "CZT";
                    } else if (lower.contains("sniper")) {
                        manufacturer = "SNIPER";
                        model = "SNIPER-GN";
                        detKind = "CsI";
                    }
                    for (String s : sec) {
                        String st = sanitizeSpeField(s);
                        if (st.startsWith("SN#")) {
                            String candidate = sanitizeSpeField(st.substring(3));
                            if (!candidate.isEmpty()) {
                                serial = candidate;
                            }
                        } else if ("$SPEC_ID:".equals(upperTag) && !st.isEmpty()) {
                            serial = st;
                        }
                    }
                }
                case "$FLIR_SPECTRUM_TYPE:" -> {
                    List<String> sec = readSpeSectionLines(lines, i + 1);
                    for (String s : sec) {
                        if (s.toLowerCase(Locale.ROOT).contains("background")) {
                            backgroundClass = true;
                        }
                    }
                }
                case "$DATE_MEA:" -> {
                    List<String> sec = readSpeSectionLines(lines, i + 1);
                    if (!sec.isEmpty()) {
                        String parsedIso = parseSpeDateToIso(sec.get(0));
                        if (parsedIso != null) {
                            startIso = parsedIso;
                        }
                    }
                }
                case "$MEAS_TIM:" -> {
                    List<String> sec = readSpeSectionLines(lines, i + 1);
                    if (!sec.isEmpty()) {
                        String[] parts = sec.get(0).trim().split("\\s+");
                        if (parts.length >= 1) {
                            liveSec = parsePositiveDouble(parts[0], liveSec);
                            realSec = parts.length >= 2 ? parsePositiveDouble(parts[1], liveSec) : liveSec;
                        }
                    }
                }
                case "$RT:" -> {
                    List<String> sec = readSpeSectionLines(lines, i + 1);
                    if (!sec.isEmpty()) {
                        realSec = parsePositiveDouble(sec.get(0).trim(), realSec);
                    }
                }
                case "$ENER_FIT:", "$SPEC_CAL:", "$MCA_CAL:" -> {
                    List<String> sec = readSpeSectionLines(lines, i + 1);
                    List<Double> nums = new ArrayList<>();
                    for (String s : sec) {
                        for (String tok : s.trim().split("\\s+")) {
                            try {
                                double val = Double.parseDouble(tok);
                                if (!Double.isFinite(val)) {
                                    throw new IllegalArgumentException("Non-finite energy calibration value in IAEA .spe data");
                                }
                                nums.add(val);
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                    // Note: $MCA_CAL: first line can be polynomial order integer (e.g. "2" or "3")
                    if ("$MCA_CAL:".equals(upperTag) && nums.size() >= 3 && (nums.get(0) == 2.0 || nums.get(0) == 3.0)) {
                        nums = nums.subList(1, nums.size());
                    }
                    if (nums.size() >= 2) {
                        double c0 = nums.get(0);
                        double c1 = nums.get(1);
                        double c2 = nums.size() >= 3 ? nums.get(2) : 0.0;
                        if (Double.isFinite(c0) && Double.isFinite(c1) && Double.isFinite(c2) && Math.abs(c1) > 1e-9) {
                            coeffValues = c0 + " " + c1 + " " + c2;
                        }
                    }
                }
                case "$FLIR_NEUTRON_SWMM:" -> {
                    List<String> sec = readSpeSectionLines(lines, i + 1);
                    if (sec.size() >= 2) {
                        try {
                            double parsed = Double.parseDouble(sec.get(1).trim());
                            if (!Double.isFinite(parsed) || parsed < 0.0) {
                                throw new IllegalArgumentException("Invalid non-finite or negative FLIR neutron count");
                            }
                            flirNeutronCounts = parsed;
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
                case "$FLIR_DOSE_RATE_SWMM:" -> {
                    List<String> sec = readSpeSectionLines(lines, i + 1);
                    if (sec.size() >= 2) {
                        try {
                            double samples = Double.parseDouble(sec.get(0).trim());
                            double sumDose = Double.parseDouble(sec.get(1).trim());
                            if (!Double.isFinite(samples) || !Double.isFinite(sumDose) || samples < 0.0 || sumDose < 0.0) {
                                throw new IllegalArgumentException("Invalid non-finite or negative FLIR dose rate");
                            }
                            if (samples > 0.0) {
                                double mean = sumDose / samples;
                                if (!Double.isFinite(mean) || mean < 0.0) {
                                    throw new IllegalArgumentException("Invalid non-finite FLIR mean dose rate");
                                }
                                flirMeanDoseUsvh = mean;
                            }
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
                case "$DATA:" -> {
                    if (i + 1 < lines.length) {
                        // i+1 holds "firstChannel lastChannel" (e.g. "0 1023" or "0 4096")
                        int cursor = i + 2;
                        while (cursor < lines.length) {
                            String dl = lines[cursor].trim();
                            if (dl.startsWith("$")) {
                                break;
                            }
                            if (!dl.isEmpty()) {
                                for (String tok : dl.split("\\s+")) {
                                    try {
                                        double v = Double.parseDouble(tok);
                                        if (!Double.isFinite(v) || v < 0.0) {
                                            throw new IllegalArgumentException(
                                                    "Invalid non-finite or negative channel count in IAEA .spe data: " + tok);
                                        }
                                        if (channels.size() >= N42Output.MAX_EXPANDED_CHANNELS) {
                                            throw new IllegalArgumentException(
                                                    "IAEA .spe channel count exceeds maximum of " + N42Output.MAX_EXPANDED_CHANNELS);
                                        }
                                        channels.add(v);
                                    } catch (NumberFormatException ignored) {
                                    }
                                }
                            }
                            cursor++;
                        }
                        i = cursor - 1;
                    }
                }
                default -> {
                }
            }
        }

        if (channels.isEmpty()) {
            return null;
        }

        if (lowerFile.contains("sniper") && "RIID".equals(manufacturer)) {
            manufacturer = "SNIPER";
            model = "SNIPER-GN";
            detKind = "CsI";
        } else if ((lowerFile.contains("gr1") || lowerFile.contains("gr-1")) && "RIID".equals(manufacturer)) {
            manufacturer = "Kromek";
            model = "GR1";
            detKind = "CZT";
        } else if (lowerFile.contains("r300") && "RIID".equals(manufacturer)) {
            manufacturer = "FLIR";
            model = "identiFINDER R300";
            detKind = "CZT";
        }

        manufacturer = sanitizeSpeField(manufacturer);
        model = sanitizeSpeField(model);
        serial = sanitizeSpeField(serial);
        detKind = sanitizeSpeField(detKind);

        if (coeffValues == null) {
            coeffValues = channels.size() >= 4000 ? "0.0 0.7324219 0.0" : "0.0 3.0 0.0";
        }

        double channelSum = 0.0;
        StringBuilder chSb = new StringBuilder(channels.size() * 4);
        for (int idx = 0; idx < channels.size(); idx++) {
            if (idx > 0) {
                chSb.append(' ');
            }
            double v = channels.get(idx);
            channelSum += v;
            if (!Double.isFinite(channelSum)) {
                throw new IllegalArgumentException("Channel count sum overflowed finite double range in IAEA .spe data");
            }
            if (v == Math.rint(v) && v <= Long.MAX_VALUE) {
                chSb.append((long) v);
            } else {
                chSb.append(v);
            }
        }

        double gammaCounts = neutronSpectrumFile ? 0.0 : channelSum;
        double neutronCounts = neutronSpectrumFile
                ? channelSum
                : (Double.isNaN(flirNeutronCounts) ? 0.0 : flirNeutronCounts);
        String classCode = backgroundClass ? "Background" : "Foreground";
        String realDurIso = String.format(Locale.US, "PT%.3fS", realSec);
        String liveDurIso = String.format(Locale.US, "PT%.3fS", liveSec);

        StringBuilder sb = new StringBuilder(chSb.length() + 2048);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<RadInstrumentData xmlns=\"http://physics.nist.gov/N42/2011/N42\">\n");
        sb.append("  <RadInstrumentInformation id=\"RadInst-1\">\n");
        sb.append("    <RadInstrumentManufacturerName>").append(escapeXml(manufacturer)).append("</RadInstrumentManufacturerName>\n");
        sb.append("    <RadInstrumentIdentifier>").append(escapeXml(serial)).append("</RadInstrumentIdentifier>\n");
        sb.append("    <RadInstrumentModelName>").append(escapeXml(model)).append("</RadInstrumentModelName>\n");
        sb.append("    <RadInstrumentClassCode>Radionuclide Identifier</RadInstrumentClassCode>\n");
        sb.append("    <RadInstrumentVersion>\n");
        sb.append("      <RadInstrumentComponentName>Firmware</RadInstrumentComponentName>\n");
        sb.append("      <RadInstrumentComponentVersion>1.0</RadInstrumentComponentVersion>\n");
        sb.append("    </RadInstrumentVersion>\n");
        sb.append("  </RadInstrumentInformation>\n");
        sb.append("  <RadDetectorInformation id=\"GammaDet-1\">\n");
        sb.append("    <RadDetectorCategoryCode>Gamma</RadDetectorCategoryCode>\n");
        sb.append("    <RadDetectorKindCode>").append(escapeXml(detKind)).append("</RadDetectorKindCode>\n");
        sb.append("  </RadDetectorInformation>\n");
        sb.append("  <RadDetectorInformation id=\"NeutronDet-1\">\n");
        sb.append("    <RadDetectorCategoryCode>Neutron</RadDetectorCategoryCode>\n");
        sb.append("    <RadDetectorKindCode>He3</RadDetectorKindCode>\n");
        sb.append("  </RadDetectorInformation>\n");
        sb.append("  <EnergyCalibration id=\"EnergyCal-1\">\n");
        sb.append("    <CoefficientValues>").append(escapeXml(coeffValues)).append("</CoefficientValues>\n");
        sb.append("  </EnergyCalibration>\n");
        sb.append("  <RadMeasurement id=\"Meas-1\">\n");
        sb.append("    <MeasurementClassCode>").append(classCode).append("</MeasurementClassCode>\n");
        sb.append("    <StartDateTime>").append(escapeXml(startIso)).append("</StartDateTime>\n");
        sb.append("    <RealTimeDuration>").append(realDurIso).append("</RealTimeDuration>\n");
        sb.append("    <Spectrum id=\"Spec-1\" radDetectorInformationReference=\"GammaDet-1\" energyCalibrationReference=\"EnergyCal-1\">\n");
        sb.append("      <LiveTimeDuration>").append(liveDurIso).append("</LiveTimeDuration>\n");
        sb.append("      <ChannelData>").append(chSb).append("</ChannelData>\n");
        sb.append("    </Spectrum>\n");
        sb.append("    <GrossCounts id=\"GrossGamma-1\" radDetectorInformationReference=\"GammaDet-1\">\n");
        sb.append("      <LiveTimeDuration>").append(liveDurIso).append("</LiveTimeDuration>\n");
        sb.append("      <CountData>").append(String.format(Locale.US, "%.1f", gammaCounts)).append("</CountData>\n");
        sb.append("    </GrossCounts>\n");
        sb.append("    <GrossCounts id=\"GrossNeutron-1\" radDetectorInformationReference=\"NeutronDet-1\">\n");
        sb.append("      <LiveTimeDuration>").append(liveDurIso).append("</LiveTimeDuration>\n");
        sb.append("      <CountData>").append(String.format(Locale.US, "%.1f", neutronCounts)).append("</CountData>\n");
        sb.append("    </GrossCounts>\n");
        if (Double.isFinite(flirMeanDoseUsvh) && flirMeanDoseUsvh >= 0.0) {
            sb.append("    <DoseRate id=\"DoseRate-1\" radDetectorInformationReference=\"GammaDet-1\">\n");
            sb.append("      <DoseRateValue>").append(String.format(Locale.US, "%.4f", flirMeanDoseUsvh)).append("</DoseRateValue>\n");
            sb.append("    </DoseRate>\n");
        }
        sb.append("  </RadMeasurement>\n");
        sb.append("</RadInstrumentData>\n");
        return sb.toString();
    }

    private static String sanitizeSpeField(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_SPE_METADATA_FIELD_LENGTH));
        for (int i = 0; i < raw.length() && sb.length() < MAX_SPE_METADATA_FIELD_LENGTH; i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    private static List<String> readSpeSectionLines(String[] lines, int startIdx) {
        List<String> out = new ArrayList<>();
        for (int idx = startIdx; idx < lines.length && out.size() < MAX_SPE_SECTION_LINES; idx++) {
            String trimmed = lines[idx].trim();
            if (trimmed.startsWith("$")) {
                break;
            }
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static double parsePositiveDouble(String raw, double fallback) {
        try {
            double v = Double.parseDouble(raw);
            return (Double.isFinite(v) && v > 0.0) ? v : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String parseSpeDateToIso(String rawDate) {
        if (rawDate == null || rawDate.isBlank()) {
            return null;
        }
        String cleaned = rawDate.replaceAll("[\\u00A0\\u202F\\s]+", " ").trim();
        for (DateTimeFormatter fmt : SPE_DATE_FORMATTERS) {
            try {
                LocalDateTime ldt = LocalDateTime.parse(cleaned, fmt);
                return DateTimeFormatter.ISO_INSTANT.format(ldt.toInstant(ZoneOffset.UTC));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static boolean isN42_2012(byte[] data) {
        if (data == null || data.length == 0) {
            return false;
        }
        int len = Math.min(data.length, 4096);
        return isN42_2012Text(new String(data, 0, len, StandardCharsets.UTF_8));
    }

    private static boolean isN42_2012Text(String text) {
        return text != null
                && text.contains("<RadInstrumentData")
                && text.contains("http://physics.nist.gov/N42/2011/N42");
    }

    private static List<VendorNuclide> extractFlirSpeNuclides(String speText) {
        List<VendorNuclide> nuclides = new ArrayList<>();
        if (speText == null || !speText.contains("$FLIR_ANALYSIS_RESULTS:")) {
            return nuclides;
        }
        String[] lines = speText.split("\\r?\\n", MAX_SPE_LINES + 2);
        int limit = Math.min(lines.length, MAX_SPE_LINES);
        for (int i = 0; i < limit; i++) {
            if ("$FLIR_ANALYSIS_RESULTS:".equalsIgnoreCase(lines[i].trim())) {
                if (i + 1 >= limit) {
                    break;
                }
                int count;
                try {
                    count = Integer.parseInt(lines[i + 1].trim());
                } catch (NumberFormatException e) {
                    break;
                }
                if (count <= 0) {
                    break;
                }
                int cappedCount = Math.min(count, MAX_VENDOR_NUCLIDES);
                int cursor = i + 2;
                for (int n = 0; n < cappedCount && cursor < limit && nuclides.size() < MAX_VENDOR_NUCLIDES; n++) {
                    String name = sanitizeSpeField(lines[cursor++]);
                    if (name.startsWith("$")) {
                        break;
                    }
                    String cat = cursor < limit && !lines[cursor].trim().startsWith("$") ? sanitizeSpeField(lines[cursor++]) : "";
                    String sev = cursor < limit && !lines[cursor].trim().startsWith("$") ? sanitizeSpeField(lines[cursor++]) : "";
                    String conf = cursor < limit && !lines[cursor].trim().startsWith("$") ? sanitizeSpeField(lines[cursor++]) : "";
                    if (!name.isEmpty() && !"none".equalsIgnoreCase(name)) {
                        String mergedCat = !cat.isEmpty() ? cat : sev;
                        nuclides.add(new VendorNuclide(name, mergedCat, conf));
                    }
                }
                break;
            }
        }
        return nuclides;
    }

    private static String injectVendorNuclidesIntoN42(String n42Xml, List<VendorNuclide> nuclides) {
        if (n42Xml == null || nuclides == null || nuclides.isEmpty()) {
            return n42Xml;
        }
        int closeIdx = n42Xml.lastIndexOf("</RadInstrumentData>");
        if (closeIdx < 0) {
            return n42Xml;
        }
        StringBuilder block = new StringBuilder();
        block.append("  <AnalysisResults id=\"VendorEmbeddedAnalysis\">\n");
        block.append("    <NuclideAnalysisResults>\n");
        int emitted = 0;
        for (VendorNuclide vn : nuclides) {
            if (emitted >= MAX_VENDOR_NUCLIDES) {
                break;
            }
            block.append("      <Nuclide>\n");
            block.append("        <NuclideIdentifiedIndicator>true</NuclideIdentifiedIndicator>\n");
            block.append("        <NuclideName>").append(escapeXml(vn.name())).append("</NuclideName>\n");
            if (vn.confidence() != null && !vn.confidence().isBlank()) {
                String confTrim = vn.confidence().trim();
                boolean emittedNumeric = false;
                try {
                    double numeric = Double.parseDouble(confTrim);
                    if (Double.isFinite(numeric)) {
                        block.append("        <NuclideIDConfidenceValue>").append(numeric).append("</NuclideIDConfidenceValue>\n");
                        emittedNumeric = true;
                    }
                } catch (NumberFormatException ignored) {
                }
                if (!emittedNumeric) {
                    block.append("        <NuclideIDConfidenceDescription>").append(escapeXml(confTrim)).append("</NuclideIDConfidenceDescription>\n");
                }
            }
            if (vn.category() != null && !vn.category().isBlank()) {
                block.append("        <NuclideCategoryDescription>").append(escapeXml(vn.category().trim())).append("</NuclideCategoryDescription>\n");
            }
            block.append("      </Nuclide>\n");
            emitted++;
        }
        block.append("    </NuclideAnalysisResults>\n");
        block.append("  </AnalysisResults>\n");
        return n42Xml.substring(0, closeIdx) + block + n42Xml.substring(closeIdx);
    }

    /**
     * Converts RadComm Syclone {@code <RadSamplerData>} XML into valid ANSI N42.42-2012 XML
     * preserving channel spectrum, quadratic energy calibration, neutron counts, duration, and isotope IDs.
     */
    public static String convertRadSamplerDataToN42(String xml) {
        if (xml == null || !xml.contains("<RadSamplerData")) {
            return null;
        }
        if (xml.length() > MAX_SPECTROSCOPY_INPUT_BYTES) {
            throw new IllegalArgumentException("RadSamplerData XML exceeds maximum allowed size");
        }
        RADHelper.validateSpectroscopicXml(xml.getBytes(StandardCharsets.UTF_8));

        String channelData = extractSimpleXmlTag(xml, "ChannelDataString");
        if (channelData == null || channelData.isBlank()) {
            return null;
        }
        String trimmedChannelData = channelData.trim();
        String[] tokens = trimmedChannelData.split("\\s+");
        if (tokens.length > N42Output.MAX_EXPANDED_CHANNELS) {
            throw new IllegalArgumentException("RadSamplerData channel count (" + tokens.length
                    + ") exceeds maximum of " + N42Output.MAX_EXPANDED_CHANNELS);
        }
        double gammaSum = 0.0;
        for (String tok : tokens) {
            try {
                double v = Double.parseDouble(tok);
                if (!Double.isFinite(v) || v < 0.0) {
                    throw new IllegalArgumentException("Invalid non-finite or negative channel count in RadSamplerData: " + tok);
                }
                gammaSum += v;
                if (!Double.isFinite(gammaSum)) {
                    throw new IllegalArgumentException("Channel count sum overflowed finite range in RadSamplerData");
                }
            } catch (NumberFormatException ignored) {
            }
        }

        String rawDateTime = extractSimpleXmlTag(xml, "DateTime");
        String startIso = DateTimeFormatter.ISO_INSTANT.format(Instant.now());
        if (rawDateTime != null && !rawDateTime.isBlank()) {
            String dt = sanitizeSpeField(rawDateTime);
            if (!dt.isEmpty()) {
                startIso = (dt.endsWith("Z") || hasIsoOffsetSuffix(dt)) ? dt : (dt + "Z");
            }
        }

        double acqSec = 60.0;
        String rawAcq = extractSimpleXmlTag(xml, "AcquisitionTime");
        if (rawAcq != null && !rawAcq.isBlank()) {
            acqSec = parsePositiveDouble(rawAcq.trim(), acqSec);
        }

        double neutrons = 0.0;
        String rawNeutrons = extractSimpleXmlTag(xml, "Neutrons");
        if (rawNeutrons != null && !rawNeutrons.isBlank()) {
            try {
                double parsed = Double.parseDouble(rawNeutrons.trim());
                if (!Double.isFinite(parsed) || parsed < 0.0) {
                    throw new IllegalArgumentException("Invalid non-finite or negative neutron count in RadSamplerData");
                }
                neutrons = parsed;
            } catch (NumberFormatException ignored) {
            }
        }

        String serial = sanitizeSpeField(extractSimpleXmlTag(xml, "SerialNumber"));
        if (serial.isEmpty()) {
            serial = "Syclone";
        }

        // Syclone EnergyCalibrationCoefficients: E(ch) = C + B*ch + A*ch^2 -> N42 CoefficientValues: C B A
        String coeffValues = "0.0 3.0 0.0";
        String calBlock = extractSimpleXmlTag(xml, "EnergyCalibrationCoefficients");
        if (calBlock != null) {
            String aStr = extractSimpleXmlTag(calBlock, "A");
            String bStr = extractSimpleXmlTag(calBlock, "B");
            String cStr = extractSimpleXmlTag(calBlock, "C");
            if (bStr != null && cStr != null) {
                try {
                    double bVal = Double.parseDouble(bStr.trim());
                    double cVal = Double.parseDouble(cStr.trim());
                    double aVal = (aStr != null && !aStr.isBlank()) ? Double.parseDouble(aStr.trim()) : 0.0;
                    if (!Double.isFinite(aVal) || !Double.isFinite(bVal) || !Double.isFinite(cVal)) {
                        throw new IllegalArgumentException("Non-finite calibration coefficients in RadSamplerData");
                    }
                    coeffValues = cVal + " " + bVal + " " + aVal;
                } catch (NumberFormatException ignored) {
                }
            }
        }

        List<VendorNuclide> nuclides = new ArrayList<>();
        String openIsoTag = "<IsotopeData>";
        String closeIsoTag = "</IsotopeData>";
        int isoPos = 0;
        while (nuclides.size() < MAX_VENDOR_NUCLIDES) {
            int start = xml.indexOf(openIsoTag, isoPos);
            if (start < 0) {
                break;
            }
            int bodyStart = start + openIsoTag.length();
            int end = xml.indexOf(closeIsoTag, bodyStart);
            if (end < 0) {
                break;
            }
            String block = xml.substring(bodyStart, end);
            String isoName = sanitizeSpeField(extractSimpleXmlTag(block, "IsotopeName"));
            String snr = sanitizeSpeField(extractSimpleXmlTag(block, "SNR"));
            String type = sanitizeSpeField(extractSimpleXmlTag(block, "TYPE"));
            if (!isoName.isEmpty()) {
                nuclides.add(new VendorNuclide(isoName, type, snr));
            }
            isoPos = end + closeIsoTag.length();
        }

        String durationIso = String.format(Locale.US, "PT%.3fS", acqSec);
        StringBuilder sb = new StringBuilder(trimmedChannelData.length() + 2048);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<RadInstrumentData xmlns=\"http://physics.nist.gov/N42/2011/N42\">\n");
        sb.append("  <RadInstrumentInformation id=\"RadInst-1\">\n");
        sb.append("    <RadInstrumentManufacturerName>RadComm</RadInstrumentManufacturerName>\n");
        sb.append("    <RadInstrumentIdentifier>").append(escapeXml(serial)).append("</RadInstrumentIdentifier>\n");
        sb.append("    <RadInstrumentModelName>Syclone</RadInstrumentModelName>\n");
        sb.append("    <RadInstrumentClassCode>Radionuclide Identifier</RadInstrumentClassCode>\n");
        sb.append("    <RadInstrumentVersion>\n");
        sb.append("      <RadInstrumentComponentName>Firmware</RadInstrumentComponentName>\n");
        sb.append("      <RadInstrumentComponentVersion>1.0</RadInstrumentComponentVersion>\n");
        sb.append("    </RadInstrumentVersion>\n");
        sb.append("  </RadInstrumentInformation>\n");
        sb.append("  <RadDetectorInformation id=\"GammaDet-1\">\n");
        sb.append("    <RadDetectorCategoryCode>Gamma</RadDetectorCategoryCode>\n");
        sb.append("    <RadDetectorKindCode>NaI</RadDetectorKindCode>\n");
        sb.append("  </RadDetectorInformation>\n");
        sb.append("  <RadDetectorInformation id=\"NeutronDet-1\">\n");
        sb.append("    <RadDetectorCategoryCode>Neutron</RadDetectorCategoryCode>\n");
        sb.append("    <RadDetectorKindCode>He3</RadDetectorKindCode>\n");
        sb.append("  </RadDetectorInformation>\n");
        sb.append("  <EnergyCalibration id=\"EnergyCal-1\">\n");
        sb.append("    <CoefficientValues>").append(escapeXml(coeffValues)).append("</CoefficientValues>\n");
        sb.append("  </EnergyCalibration>\n");
        sb.append("  <RadMeasurement id=\"Meas-1\">\n");
        sb.append("    <MeasurementClassCode>Foreground</MeasurementClassCode>\n");
        sb.append("    <StartDateTime>").append(escapeXml(startIso)).append("</StartDateTime>\n");
        sb.append("    <RealTimeDuration>").append(durationIso).append("</RealTimeDuration>\n");
        sb.append("    <Spectrum id=\"Spec-1\" radDetectorInformationReference=\"GammaDet-1\" energyCalibrationReference=\"EnergyCal-1\">\n");
        sb.append("      <LiveTimeDuration>").append(durationIso).append("</LiveTimeDuration>\n");
        sb.append("      <ChannelData>").append(escapeXml(trimmedChannelData)).append("</ChannelData>\n");
        sb.append("    </Spectrum>\n");
        sb.append("    <GrossCounts id=\"GrossGamma-1\" radDetectorInformationReference=\"GammaDet-1\">\n");
        sb.append("      <LiveTimeDuration>").append(durationIso).append("</LiveTimeDuration>\n");
        sb.append("      <CountData>").append(String.format(Locale.US, "%.1f", gammaSum)).append("</CountData>\n");
        sb.append("    </GrossCounts>\n");
        sb.append("    <GrossCounts id=\"GrossNeutron-1\" radDetectorInformationReference=\"NeutronDet-1\">\n");
        sb.append("      <LiveTimeDuration>").append(durationIso).append("</LiveTimeDuration>\n");
        sb.append("      <CountData>").append(String.format(Locale.US, "%.1f", neutrons)).append("</CountData>\n");
        sb.append("    </GrossCounts>\n");
        sb.append("  </RadMeasurement>\n");
        sb.append("</RadInstrumentData>\n");

        String built = sb.toString();
        if (!nuclides.isEmpty()) {
            built = injectVendorNuclidesIntoN42(built, nuclides);
        }
        return built;
    }

    private static String extractSimpleXmlTag(String xml, String tagName) {
        if (xml == null || tagName == null || tagName.isEmpty()) {
            return null;
        }
        String open = "<" + tagName + ">";
        int start = xml.indexOf(open);
        if (start < 0) {
            return null;
        }
        int bodyStart = start + open.length();
        String close = "</" + tagName + ">";
        int end = xml.indexOf(close, bodyStart);
        return end >= 0 ? xml.substring(bodyStart, end) : null;
    }

    private static boolean hasIsoOffsetSuffix(String s) {
        int len = s.length();
        if (len < 6) {
            return false;
        }
        char sign = s.charAt(len - 6);
        return (sign == '+' || sign == '-')
                && Character.isDigit(s.charAt(len - 5))
                && Character.isDigit(s.charAt(len - 4))
                && s.charAt(len - 3) == ':'
                && Character.isDigit(s.charAt(len - 2))
                && Character.isDigit(s.charAt(len - 1));
    }

    private static boolean isXmlNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '.' || c == ':';
    }

    private static int countRadMeasurements(String n42Xml) {
        if (n42Xml == null || n42Xml.isEmpty()) {
            return 0;
        }
        String openPrefix = "<RadMeasurement";
        String closeTag = "</RadMeasurement>";
        int len = n42Xml.length();
        int pos = 0;
        int nextGt = -1;
        int count = 0;
        while (pos < len) {
            int start = n42Xml.indexOf(openPrefix, pos);
            if (start < 0) {
                break;
            }
            int afterName = start + openPrefix.length();
            if (afterName < len && isXmlNameChar(n42Xml.charAt(afterName))) {
                pos = afterName;
                continue;
            }
            if (nextGt < afterName) {
                nextGt = n42Xml.indexOf('>', afterName);
                if (nextGt < 0) {
                    break;
                }
            }
            int nextLt = n42Xml.indexOf('<', afterName);
            if (nextLt >= 0 && nextLt < nextGt) {
                pos = nextLt;
                continue;
            }
            if (n42Xml.charAt(nextGt - 1) == '/') {
                pos = nextGt + 1;
                continue;
            }
            int closeIdx = n42Xml.indexOf(closeTag, nextGt + 1);
            if (closeIdx < 0) {
                break;
            }
            count++;
            pos = closeIdx + closeTag.length();
        }
        return count;
    }

    private static String filterForegroundAndBackgroundMeasurements(String n42Xml) {
        String openPrefix = "<RadMeasurement";
        String closeTag = "</RadMeasurement>";
        int len = n42Xml.length();
        StringBuilder out = new StringBuilder(len);
        int pos = 0;
        int nextGt = -1;
        while (pos < len) {
            int start = n42Xml.indexOf(openPrefix, pos);
            if (start < 0) {
                out.append(n42Xml, pos, len);
                break;
            }
            int afterName = start + openPrefix.length();
            if (afterName < len && isXmlNameChar(n42Xml.charAt(afterName))) {
                out.append(n42Xml, pos, afterName);
                pos = afterName;
                continue;
            }
            if (nextGt < afterName) {
                nextGt = n42Xml.indexOf('>', afterName);
                if (nextGt < 0) {
                    out.append(n42Xml, pos, len);
                    break;
                }
            }
            int nextLt = n42Xml.indexOf('<', afterName);
            if (nextLt >= 0 && nextLt < nextGt) {
                out.append(n42Xml, pos, nextLt);
                pos = nextLt;
                continue;
            }
            if (n42Xml.charAt(nextGt - 1) == '/') {
                out.append(n42Xml, pos, nextGt + 1);
                pos = nextGt + 1;
                continue;
            }
            int closeIdx = n42Xml.indexOf(closeTag, nextGt + 1);
            if (closeIdx < 0) {
                out.append(n42Xml, pos, len);
                break;
            }
            int blockEnd = closeIdx + closeTag.length();
            out.append(n42Xml, pos, start);
            String block = n42Xml.substring(start, blockEnd);
            if (block.contains("<MeasurementClassCode>Foreground</MeasurementClassCode>")
                    || block.contains("<MeasurementClassCode>Background</MeasurementClassCode>")) {
                out.append(block);
            }
            pos = blockEnd;
        }
        return out.toString();
    }

    private static String stripXmlElementBlocks(String xml, String tagName) {
        String openPrefix = "<" + tagName;
        String closeTag = "</" + tagName + ">";
        int len = xml.length();
        StringBuilder out = new StringBuilder(len);
        int pos = 0;
        int nextGt = -1;
        while (pos < len) {
            int start = xml.indexOf(openPrefix, pos);
            if (start < 0) {
                out.append(xml, pos, len);
                break;
            }
            int afterName = start + openPrefix.length();
            if (afterName < len && isXmlNameChar(xml.charAt(afterName))) {
                out.append(xml, pos, afterName);
                pos = afterName;
                continue;
            }
            if (nextGt < afterName) {
                nextGt = xml.indexOf('>', afterName);
                if (nextGt < 0) {
                    out.append(xml, pos, len);
                    break;
                }
            }
            int nextLt = xml.indexOf('<', afterName);
            if (nextLt >= 0 && nextLt < nextGt) {
                out.append(xml, pos, nextLt);
                pos = nextLt;
                continue;
            }
            if (xml.charAt(nextGt - 1) == '/') {
                out.append(xml, pos, start);
                pos = nextGt + 1;
                continue;
            }
            int closeIdx = xml.indexOf(closeTag, nextGt + 1);
            if (closeIdx < 0) {
                out.append(xml, pos, len);
                break;
            }
            out.append(xml, pos, start);
            pos = closeIdx + closeTag.length();
        }
        return out.toString();
    }

    private static String stripXmlAttribute(String xml, String attrName) {
        String needle = attrName + "=\"";
        int len = xml.length();
        StringBuilder out = new StringBuilder(len);
        int pos = 0;
        while (pos < len) {
            int idx = xml.indexOf(needle, pos);
            if (idx < 0) {
                out.append(xml, pos, len);
                break;
            }
            int wsStart = idx;
            while (wsStart > pos && Character.isWhitespace(xml.charAt(wsStart - 1))) {
                wsStart--;
            }
            if (wsStart == idx) {
                out.append(xml, pos, idx + needle.length());
                pos = idx + needle.length();
                continue;
            }
            int endQuote = xml.indexOf('"', idx + needle.length());
            if (endQuote < 0) {
                out.append(xml, pos, len);
                break;
            }
            out.append(xml, pos, wsStart);
            pos = endQuote + 1;
        }
        return out.toString();
    }

    public static String trimMultiSampleN42(String n42Xml) {
        if (n42Xml == null || n42Xml.isBlank()) {
            return n42Xml;
        }
        String cleaned = filterForegroundAndBackgroundMeasurements(n42Xml);
        cleaned = stripXmlElementBlocks(cleaned, "RadMeasurementGroup");
        cleaned = stripXmlAttribute(cleaned, "radMeasurementGroupReferences");
        cleaned = stripXmlAttribute(cleaned, "derivedDataReferences");
        cleaned = stripXmlElementBlocks(cleaned, "DerivedData");
        return cleaned;
    }

    public static String inferFallbackDrf(String fileName, String rawText, String n42Xml) {
        String combined = ((fileName != null ? fileName : "") + "\n"
                + (rawText != null ? rawText.substring(0, Math.min(rawText.length(), 4000)) : "") + "\n"
                + (n42Xml != null ? n42Xml.substring(0, Math.min(n42Xml.length(), 4000)) : ""))
                .toLowerCase(Locale.ROOT);

        if (combined.contains("gr-1") || combined.contains("gr1") || combined.contains("kromek")) {
            return "Kromek-GR1-CZT";
        }
        if (combined.contains("r300")) {
            return "IdentiFINDER-R300";
        }
        if (combined.contains("srm50lab") || combined.contains("srm-") || combined.contains("labr")) {
            return "IdentiFINDER-LaBr3";
        }
        if (combined.contains("r225")) {
            return "IdentiFINDER-NG";
        }
        if (combined.contains("symetrica") || combined.contains("verifinder")
                || combined.contains("sn12n") || combined.contains("sn23n")
                || combined.contains("s100") || combined.contains("s200")) {
            return "Verifinder";
        }
        if (combined.contains("sniper") || combined.contains("csi")) {
            return "1x1/CsI Side";
        }
        return "2x2/NaI";
    }

    private static String escapeXml(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    private boolean isRadDataQrCode(byte[] data) {
        return isRadDataQrCodeBytes(data);
    }

    private static boolean isRadDataQrCodeBytes(byte[] data) {
        if (data == null || data.length < RADDATA_PREFIX.length()) {
            return false;
        }
        String prefix = new String(data, 0, RADDATA_PREFIX.length(), StandardCharsets.UTF_8);
        return RADDATA_PREFIX.equals(prefix);
    }
}
