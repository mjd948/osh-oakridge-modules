package com.botts.impl.service.oscar;

import com.botts.impl.service.oscar.reports.helpers.ReportDataAggregator;
import org.junit.After;
import org.junit.Test;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.data.DataStreamInfo;
import org.sensorhub.api.data.ObsData;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.feature.FeatureId;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabase;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseConfig;
import org.sensorhub.impl.system.wrapper.SystemWrapper;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.sensorhub.impl.utils.rad.output.N42Output;
import org.sensorhub.impl.utils.rad.webid.WebIdAnalyzer;
import org.sensorhub.impl.utils.rad.webid.WebIdRequestContext;
import org.vast.data.TextEncodingImpl;
import org.vast.sensorML.SMLHelper;
import org.vast.util.TimeExtent;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies ORNL/oscar#261: N42 local report publication and report aggregation work
 * seamlessly for retired/unloaded historical lanes with zero active-lane-only filters.
 */
public class RetiredLaneN42Test {

    private ISensorHub hub;
    private Path dbFile;

    @After
    public void tearDown() throws Exception {
        if (hub != null) {
            hub.stop();
            hub = null;
        }
        if (dbFile != null) {
            Files.deleteIfExists(dbFile);
        }
    }

    @Test
    public void retiredHistoricalLanePersistsN42ReportAndAppearsInReportDiscovery() throws Exception {
        hub = new SensorHub();
        hub.start();

        dbFile = Files.createTempFile("oscar-retired-n42-", ".dat");
        Files.deleteIfExists(dbFile);
        MVObsSystemDatabaseConfig dbCfg = new MVObsSystemDatabaseConfig();
        dbCfg.autoStart = true;
        dbCfg.storagePath = dbFile.toString();
        dbCfg.databaseNum = 12;
        dbCfg.moduleClass = MVObsSystemDatabase.class.getCanonicalName();
        MVObsSystemDatabase db = (MVObsSystemDatabase) hub.getModuleRegistry().loadModule(dbCfg);
        hub.getModuleRegistry().startModule(db.getLocalID());

        // Seed a retired historical lane (never loaded as a live module, closed historical validTime)
        String retiredLaneUid = "urn:osh:system:lane:retired-99";
        Instant retiredBegin = Instant.now().minus(10, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        Instant retiredEnd = Instant.now().minus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);

        SMLHelper sml = new SMLHelper();
        SystemWrapper retiredSys = new SystemWrapper(
                sml.createPhysicalSystem()
                        .uniqueID(retiredLaneUid)
                        .name("Retired Lane 99")
                        .build());
        retiredSys.defaultToValidTime(TimeExtent.period(retiredBegin, retiredEnd));
        BigId sysId = db.getSystemDescStore().add(retiredSys).getInternalID();

        // Register persisted occupancy & n42Report datastreams for the retired lane
        var occStruct = OccupancyExtended.createExtendedRecordStructure();
        BigId occDsId = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(sysId, retiredLaneUid))
                .withName("occupancy")
                .withValidTime(TimeExtent.period(retiredBegin, retiredEnd))
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl(",", "\n"))
                .build()).getInternalID();

        // Build N42 schema via detached N42Output helper
        N42Output<?> schemaHelper = new N42Output<>(
                (org.sensorhub.api.data.IDataProducerModule<?>) java.lang.reflect.Proxy.newProxyInstance(
                        org.sensorhub.api.data.IDataProducerModule.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.data.IDataProducerModule.class},
                        (p, m, a) -> null));
        BigId n42DsId = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(sysId, retiredLaneUid))
                .withName(N42Output.SENSOR_OUTPUT_NAME)
                .withValidTime(TimeExtent.period(retiredBegin, retiredEnd))
                .withRecordDescription(schemaHelper.getRecordDescription())
                .withRecordEncoding(schemaHelper.getRecommendedEncoding())
                .build()).getInternalID();

        Instant eventTime = retiredBegin.plus(1, ChronoUnit.DAYS);
        var occ = (OccupancyExtended) new OccupancyExtended.Builder()
                .samplingTime(eventTime.getEpochSecond())
                .occupancyCount(1)
                .startTime(eventTime.minusSeconds(5).getEpochSecond())
                .endTime(eventTime.getEpochSecond())
                .gammaAlarm(true)
                .neutronAlarm(false)
                .maxGammaCount(1800)
                .maxNeutronCount(2)
                .build();
        BigId occObsId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDsId)
                .withPhenomenonTime(eventTime)
                .withResultTime(eventTime)
                .withResult(OccupancyExtended.fromOccupancy(occ))
                .build());
        String encodedOccId = hub.getIdEncoders().getObsIdEncoder().encodeID(occObsId);

        String minimalN42 = """
                <?xml version="1.0" encoding="UTF-8"?>
                <RadInstrumentData xmlns="http://physics.nist.gov/N42/2011/N42">
                  <RadInstrumentInformation id="RI1">
                    <RadInstrumentManufacturerName>Test</RadInstrumentManufacturerName>
                    <RadInstrumentModelName>RIID-Retired</RadInstrumentModelName>
                    <RadInstrumentClassCode>Radionuclide Identifier</RadInstrumentClassCode>
                  </RadInstrumentInformation>
                  <RadMeasurement id="M1">
                    <MeasurementClassCode>Foreground</MeasurementClassCode>
                    <StartDateTime>2026-10-01T12:00:00Z</StartDateTime>
                    <RealTimeDuration>PT30S</RealTimeDuration>
                    <Spectrum id="S1">
                      <LiveTimeDuration>PT29S</LiveTimeDuration>
                      <ChannelData>10 20 30 40</ChannelData>
                    </Spectrum>
                  </RadMeasurement>
                  <AnalysisResults id="AR1">
                    <RadAlarm id="RA1">
                      <RadAlarmCategoryCode>Medical</RadAlarmCategoryCode>
                      <RadAlarmDescription>I-131</RadAlarmDescription>
                    </RadAlarm>
                  </AnalysisResults>
                </RadInstrumentData>
                """;

        WebIdAnalyzer analyzer = new WebIdAnalyzer(null, hub);
        WebIdRequestContext ctx = WebIdRequestContext.builder()
                .bucketName("adjudication")
                .objectKey("retired_lane_spec.n42")
                .laneUid(retiredLaneUid)
                .occupancyObsId(encodedOccId)
                .foregroundFile("retired_lane_spec.n42", minimalN42.getBytes(StandardCharsets.UTF_8))
                .webIdEnabled(false)
                .build();

        // Publish N42 report while ZERO live LaneSystem modules are loaded
        analyzer.publishLocalN42Report(ctx);

        // Verify the N42 observation was persisted to the retired lane's n42Report datastream
        List<org.sensorhub.api.data.IObsData> stored;
        try (var stream = db.getObservationStore().select(
                new ObsFilter.Builder().withDataStreams(Set.of(n42DsId)).build())) {
            stored = stream.toList();
        }
        assertEquals("Retired lane must persist uploaded N42 report observation", 1, stored.size());
        assertNotNull(stored.get(0).getResult());

        // Verify ReportDataAggregator discovers retired historical lanes with closed validTimes
        OSCARServiceModule stubOscar = new OSCARServiceModule();
        stubOscar.setParentHub(hub);
        List<String> discoveredLanes = ReportDataAggregator.resolveTargetLaneUIDs(stubOscar, null);
        assertTrue("All-lanes report discovery must include retired historical lane " + retiredLaneUid
                + " (found: " + discoveredLanes + ")", discoveredLanes.contains(retiredLaneUid));
        var labels = ReportDataAggregator.resolveLaneDisplayLabels(stubOscar, List.of(retiredLaneUid), false);
        assertFalse(labels.isEmpty());
        assertTrue(labels.get(retiredLaneUid).contains("Retired Lane 99"));
    }
}
