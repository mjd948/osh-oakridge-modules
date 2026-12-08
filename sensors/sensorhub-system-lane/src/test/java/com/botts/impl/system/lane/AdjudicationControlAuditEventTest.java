package com.botts.impl.system.lane;

import net.opengis.swe.v20.DataComponent;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.sensorhub.api.command.CommandData;
import org.sensorhub.api.command.CommandStreamInfo;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.data.DataStreamInfo;
import org.sensorhub.api.data.ObsData;
import org.sensorhub.api.feature.FeatureId;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabase;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseConfig;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.system.wrapper.SystemWrapper;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;
import org.vast.data.TextEncodingImpl;
import org.vast.sensorML.SMLHelper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class AdjudicationControlAuditEventTest {

    private SensorHub hub;
    private MVObsSystemDatabase database;
    private Path dbFile;

    @Before
    public void setUp() throws Exception {
        hub = new SensorHub();
        hub.start();
        dbFile = Files.createTempFile("oscar-adj-audit-test-", ".dat");
        MVObsSystemDatabaseConfig dbCfg = new MVObsSystemDatabaseConfig();
        dbCfg.databaseNum = 12;
        dbCfg.storagePath = dbFile.toString();
        database = new MVObsSystemDatabase();
        database.setParentHub(hub);
        database.init(dbCfg);
        database.start();
    }

    @After
    public void tearDown() throws Exception {
        if (database != null) {
            database.stop();
        }
        if (hub != null) {
            hub.stop();
        }
        if (dbFile != null) {
            Files.deleteIfExists(dbFile);
        }
    }

    @Test
    public void publishesInitialVsFollowUpAuditEventsAndIsolatesListenerExceptions() throws Exception {
        String laneUid = "urn:osh:system:lane-audit-1";
        var sml = new SMLHelper();
        var desc = sml.createPhysicalSystem().uniqueID(laneUid).name("Lane01").build();
        BigId sysId = database.getSystemDescStore().add(new SystemWrapper(desc)).getInternalID();

        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        BigId dsId = database.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(sysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        LaneSystem lane = new LaneSystem() {
            @Override
            public String getUniqueIdentifier() {
                return laneUid;
            }

            @Override
            public String getName() {
                return "Lane01";
            }
        };
        lane.setParentHub(hub);
        AdjudicationControl control = new AdjudicationControl(lane);
        control.setObsStore(database.getObservationStore());
        hub.getSystemDriverRegistry().registerDatabase(laneUid, database);

        BigId cmdStreamId = database.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(sysId, laneUid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(control.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(control.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build()).getInternalID();

        List<AdjudicationControl.AdjudicationAuditEvent> captured = new CopyOnWriteArrayList<>();
        // Register a throwing listener first to confirm adjudication never fails due to audit listener bugs
        control.addAuditListener(ev -> {
            throw new IllegalStateException("simulated listener failure");
        });
        control.addAuditListener(captured::add);

        // Occupancy with only synthetic marker pre-stamped must still treat first real command as isInitial=true
        Occupancy occ = new Occupancy.Builder()
                .samplingTime(1_760_000_000.0)
                .occupancyCount(1)
                .startTime(1_760_000_000.0)
                .endTime(1_760_000_010.0)
                .gammaAlarm(true)
                .neutronAlarm(true)
                .adjudicatedIds(List.of(Adjudication.EML_NON_THREAT_MARKER))
                .build();
        BigId obsKey = database.getObservationStore().add(new ObsData.Builder()
                .withDataStream(dsId)
                .withPhenomenonTime(Instant.ofEpochSecond(1_760_000_000L))
                .withResult(Occupancy.fromOccupancy(occ))
                .build());
        String encodedObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(obsKey);

        Adjudication initialAdj = new Adjudication.Builder()
                .feedback(Adjudication.appendProvenanceMetadata("Initial triage",
                        new Adjudication.ProvenanceMetadata(Adjudication.SubmissionMode.EVENT_DETAILS, null, null, 14.0)))
                .adjudicationCode(6)
                .isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.REQUESTED)
                .filePaths(List.of())
                .occupancyObsId(encodedObsId)
                .vehicleId("TRK-500")
                .build();

        ICommandStatus s1 = control.submitCommand(new CommandData.Builder()
                .withId(BigId.fromLong(12, 1))
                .withSender("op_alice")
                .withCommandStream(cmdStreamId)
                .withParams(Adjudication.fromAdjudication(initialAdj))
                .build()).get();
        assertEquals(ICommandStatus.CommandStatusCode.COMPLETED, s1.getStatusCode());

        Adjudication followUpAdj = new Adjudication.Builder()
                .feedback(Adjudication.appendProvenanceMetadata("Supervisor revised to NORM",
                        new Adjudication.ProvenanceMetadata(Adjudication.SubmissionMode.EVENT_DETAILS, null, null, 32.0)))
                .adjudicationCode(4)
                .isotopes(List.of("K"))
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.COMPLETED)
                .filePaths(List.of())
                .occupancyObsId(encodedObsId)
                .vehicleId("TRK-500")
                .build();

        ICommandStatus s2 = control.submitCommand(new CommandData.Builder()
                .withId(BigId.fromLong(12, 2))
                .withSender("sup_bob")
                .withCommandStream(cmdStreamId)
                .withParams(Adjudication.fromAdjudication(followUpAdj))
                .build()).get();
        assertEquals(ICommandStatus.CommandStatusCode.COMPLETED, s2.getStatusCode());

        assertEquals(2, captured.size());

        AdjudicationControl.AdjudicationAuditEvent ev1 = captured.get(0);
        assertEquals(laneUid, ev1.laneUid());
        assertEquals("Lane01", ev1.laneName());
        assertEquals("op_alice", ev1.username());
        assertTrue(ev1.isInitial());
        assertNull(ev1.priorAdjudicationCode());
        assertTrue(ev1.hasGammaAlarm());
        assertTrue(ev1.hasNeutronAlarm());
        assertEquals(Instant.ofEpochSecond(1_760_000_010L), ev1.occupancyEndTime());
        assertNotNull(ev1.adjudicationTime());
        assertEquals(6, ev1.adjudication().getAdjudicationCode());

        AdjudicationControl.AdjudicationAuditEvent ev2 = captured.get(1);
        assertEquals("sup_bob", ev2.username());
        assertFalse(ev2.isInitial());
        assertEquals(Integer.valueOf(6), ev2.priorAdjudicationCode());
        assertEquals(4, ev2.adjudication().getAdjudicationCode());
    }

    @Test
    public void commandAckTimeoutIsExtendedForColdArchiveAdjudications() throws Exception {
        assertEquals(25_000L, AdjudicationControl.ADJUDICATION_ACK_TIMEOUT_MS);

        LaneSystem lane = new LaneSystem();
        lane.setParentHub(hub);
        AdjudicationControl control = new AdjudicationControl(lane);

        assertEquals(25_000L, control.getCommandAckTimeoutMs());

        // When built against osh-core #18+, verify interface virtual dispatch returns 25_000L.
        try {
            var method = org.sensorhub.api.command.IStreamingControlInterface.class
                    .getMethod("getCommandAckTimeoutMs");
            assertEquals(Long.valueOf(25_000L), method.invoke(control));
        } catch (NoSuchMethodException ignoredOnOlderOshCorePin) {
            // Older osh-core pin before PR #18 does not declare the default interface hook yet.
        }
    }
}
