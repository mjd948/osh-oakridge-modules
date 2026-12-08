/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 Copyright (C) 2026 Oak Ridge National Laboratory. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar;

import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentManager;
import com.botts.impl.system.lane.AdjudicationControl;
import com.botts.impl.system.lane.AdjudicationControl.AdjudicationAuditEvent;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.config.LaneConfig;
import net.opengis.swe.v20.DataComponent;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.command.CommandData;
import org.sensorhub.api.command.CommandStreamInfo;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.command.ICommandStatus.CommandStatusCode;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.data.DataStreamInfo;
import org.sensorhub.api.data.ObsData;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.command.CommandStatusFilter;
import org.sensorhub.api.event.EventUtils;
import org.sensorhub.api.feature.FeatureId;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseConfig;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseDescriptor;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.system.SystemDatabaseTransactionHandler;
import org.sensorhub.impl.system.wrapper.SystemWrapper;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;
import org.slf4j.LoggerFactory;
import org.vast.data.TextEncodingImpl;
import org.vast.sensorML.SMLHelper;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public class OfflineAdjudicationManagerTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    private SensorHub hub;
    private IObsSystemDatabase database;
    private OfflineAdjudicationManager manager;
    private OperatorAssessmentManager assessmentManager;
    private final AtomicLong correlationIds = new AtomicLong(1000L);

    @Before
    public void setUp() throws Exception {
        hub = new SensorHub();
        hub.start();

        var reg = hub.getModuleRegistry();
        var dbConfig = (MVObsSystemDatabaseConfig) reg.createModuleConfig(new MVObsSystemDatabaseDescriptor());
        dbConfig.id = "offline-adj-test-db";
        dbConfig.databaseNum = 15;
        dbConfig.storagePath = tempFolder.getRoot().toPath().resolve("offline-adj-test.dat").toString();
        var dbModule = reg.loadModule(dbConfig);
        dbModule.init();
        dbModule.start();
        database = (IObsSystemDatabase) dbModule;
    }

    @After
    public void tearDown() throws Exception {
        if (manager != null) {
            manager.stop();
        }
        if (assessmentManager != null) {
            assessmentManager.requestStop();
            assessmentManager.awaitStop(5, TimeUnit.SECONDS);
        }
        if (hub != null) {
            hub.stop();
        }
    }

    @Test
    public void adjudicatesHistoricalOfflineLaneEndToEndAndNotifiesOperatorAssessment() throws Exception {
        String laneUid = "urn:osh:system:lane:historical-09";
        String laneName = "HistLane09";
        BigId sysId = persistSystem(laneUid, laneName);
        BigId occDsId = persistStandardOccupancyStream(sysId, laneUid);
        BigId csId = persistAdjudicationControlStream(sysId, laneUid);

        Instant occStart = Instant.parse("2026-11-10T10:00:00Z");
        Instant occEnd = Instant.parse("2026-11-10T10:00:08Z");
        Occupancy occ = new Occupancy.Builder()
                .samplingTime(occStart.getEpochSecond())
                .occupancyCount(11)
                .startTime(occStart.getEpochSecond())
                .endTime(occEnd.getEpochSecond())
                .gammaAlarm(true)
                .neutronAlarm(true)
                .maxGammaCount(3200)
                .maxNeutronCount(18)
                .build();
        BigId obsKey = database.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDsId)
                .withPhenomenonTime(occStart)
                .withResult(Occupancy.fromOccupancy(occ))
                .build());
        String encodedObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(obsKey);

        Path stateDir = tempFolder.newFolder("operator-assessment-state").toPath();
        assessmentManager = new OperatorAssessmentManager(
                hub,
                new OSCARServiceConfig(),
                stateDir,
                Clock.systemUTC(),
                LoggerFactory.getLogger(OfflineAdjudicationManagerTest.class));
        assessmentManager.start();

        List<AdjudicationAuditEvent> captured = new CopyOnWriteArrayList<>();
        manager = new OfflineAdjudicationManager(hub, LoggerFactory.getLogger(OfflineAdjudicationManagerTest.class));
        manager.addAuditListener(assessmentManager::recordLiveAdjudication);
        manager.addAuditListener(captured::add);
        manager.start();

        String dataTopic = EventUtils.getCommandDataTopicID(laneUid, AdjudicationControl.NAME);
        assertTrue("Fallback receiver must attach to historical offline lane", manager.isAttached(laneUid));
        assertEquals(1, hub.getEventBus().getNumberOfSubscribers(dataTopic));

        // 1. Submit initial adjudication via federated SystemDatabaseTransactionHandler (same path as ConSys CommandHandler).
        Adjudication initialAdj = new Adjudication.Builder()
                .feedback(Adjudication.appendProvenanceMetadata(
                        "Offline lane neutron review",
                        new Adjudication.ProvenanceMetadata(Adjudication.SubmissionMode.BULK_UI, "batch-off-1", 3, 9.5)))
                .adjudicationCode(6)
                .isotopes(List.of("Cf252"))
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.REQUESTED)
                .filePaths(List.of("/adjudication/offline-1.n42"))
                .occupancyObsId(encodedObsId)
                .vehicleId("TRK-OFF-1")
                .build();

        ICommandStatus status1 = submitViaFederatedTxHandler(csId, "op_offline", initialAdj);
        assertEquals(CommandStatusCode.COMPLETED, status1.getStatusCode());
        assertNotNull(status1.getCommandID());
        assertNotEquals(BigId.NONE, status1.getCommandID());

        var summary1 = AdjudicationControl.extractCompletedResultSummary(status1);
        assertTrue("Inline adjudicationResult must be populated on COMPLETED status", summary1.isPresent());
        assertEquals(encodedObsId, summary1.get().occupancyObsId());
        assertEquals(6, summary1.get().adjudicationCode());

        // Verify command and COMPLETED status were both persisted in writeDb.
        // CommandStreamTransactionHandler.sendStatus publishes the EventBus status (unblocking
        // submitCommand) immediately before persisting the status record to commandStatusStore.
        assertNotNull("Command must be persisted in command store",
                database.getCommandStore().get(status1.getCommandID()));
        awaitCondition(() -> {
            try (var stStream = database.getCommandStatusStore().select(
                    new CommandStatusFilter.Builder().withCommands(status1.getCommandID()).build())) {
                return stStream.anyMatch(s -> s.getStatusCode() == CommandStatusCode.COMPLETED
                        && AdjudicationControl.extractCompletedResultSummary(s).isPresent());
            }
        }, 5_000L, "COMPLETED status must be persisted in command status store");

        // Verify occupancy was mutated with command ID and code marker.
        String encodedCmd1 = hub.getIdEncoders().getCommandIdEncoder().encodeID(status1.getCommandID());
        Occupancy afterFirst = Occupancy.toOccupancy(database.getObservationStore().get(obsKey).getResult());
        assertEquals(List.of(encodedCmd1, "code:6"), afterFirst.getAdjudicatedIds());

        // Verify audit listener + OperatorAssessmentManager (including Neutron bulk guardrails).
        assertEquals(1, captured.size());
        AdjudicationAuditEvent ev1 = captured.get(0);
        assertEquals(laneUid, ev1.laneUid());
        assertEquals(laneName, ev1.laneName());
        assertEquals("op_offline", ev1.username());
        assertTrue(ev1.isInitial());
        assertNull(ev1.priorAdjudicationCode());
        assertTrue(ev1.hasGammaAlarm());
        assertTrue(ev1.hasNeutronAlarm());

        Instant now = Instant.now();
        var assessment = assessmentManager.buildAssessmentSnapshot(
                now.minusSeconds(3600), now.plusSeconds(3600), null, true);
        assertEquals(1L, assessment.summary().totalActions());
        assertEquals(1L, assessment.summary().totalNeutronActions());
        assertEquals(1L, assessment.summary().totalNeutronBulkCount());
        assertEquals(1L, assessment.summary().totalBulkBatches());
        assertEquals(1, assessment.operators().size());
        assertEquals("op_offline", assessment.operators().get(0).username());

        // 2. Follow-up supervisor re-adjudication on the same offline occupancy.
        Adjudication followUpAdj = new Adjudication.Builder()
                .feedback("Supervisor confirmed NORM")
                .adjudicationCode(4)
                .isotopes(List.of("K40"))
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.COMPLETED)
                .filePaths(List.of())
                .occupancyObsId(encodedObsId)
                .vehicleId("TRK-OFF-1")
                .build();

        ICommandStatus status2 = submitViaFederatedTxHandler(csId, "sup_offline", followUpAdj);
        assertEquals(CommandStatusCode.COMPLETED, status2.getStatusCode());
        String encodedCmd2 = hub.getIdEncoders().getCommandIdEncoder().encodeID(status2.getCommandID());
        Occupancy afterSecond = Occupancy.toOccupancy(database.getObservationStore().get(obsKey).getResult());
        assertEquals(List.of(encodedCmd1, encodedCmd2, "code:4"), afterSecond.getAdjudicatedIds());

        assertEquals(2, captured.size());
        assertFalse(captured.get(1).isInitial());
        assertEquals(Integer.valueOf(6), captured.get(1).priorAdjudicationCode());

        // 3. Unknown adjudication code fails cleanly without modifying occupancy.
        Adjudication unknownCodeAdj = new Adjudication.Builder()
                .feedback("Invalid code")
                .adjudicationCode(999)
                .isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId(encodedObsId)
                .vehicleId("TRK-OFF-1")
                .build();
        ICommandStatus failedStatus = submitViaFederatedTxHandler(csId, "op_offline", unknownCodeAdj);
        assertEquals(CommandStatusCode.FAILED, failedStatus.getStatusCode());
        assertTrue(failedStatus.getMessage().contains("Unknown adjudication code: 999"));

        // 4. Custom disposition code from IAdjudicationCodeProvider (OSCARServiceModule) is accepted offline.
        OSCARServiceConfig oscarCfg = new OSCARServiceConfig();
        oscarCfg.moduleClass = OSCARServiceModule.class.getName();
        AdjudicationCodeConfig customCode = new AdjudicationCodeConfig();
        customCode.code = 42;
        customCode.label = "Custom offline code";
        oscarCfg.customAdjudicationCodes.add(customCode);
        hub.getModuleRegistry().loadModule(oscarCfg);

        Adjudication customAdj = new Adjudication.Builder()
                .feedback("Custom offline disposition")
                .adjudicationCode(42)
                .isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId(encodedObsId)
                .vehicleId("TRK-OFF-1")
                .build();
        ICommandStatus customStatus = submitViaFederatedTxHandler(csId, "sup_offline", customAdj);
        assertEquals(CommandStatusCode.COMPLETED, customStatus.getStatusCode());
        Occupancy afterCustom = Occupancy.toOccupancy(database.getObservationStore().get(obsKey).getResult());
        assertEquals(java.util.OptionalInt.of(42), afterCustom.getLatestAdjudicationCode());
    }

    @Test
    public void adjudicatesDockedOfflineMobileDetectorExtendedOccupancySchema() throws Exception {
        String mobileUid = "urn:osh:system:lane:rs350-backpack-01";
        BigId sysId = persistSystem(mobileUid, "RS350-01");

        DataComponent extendedRecord = OccupancyExtended.createExtendedRecordStructure();
        BigId occDsId = database.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(sysId, mobileUid))
                .withName("occupancy")
                .withRecordDescription(extendedRecord)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId csId = persistAdjudicationControlStream(sysId, mobileUid);

        OccupancyExtended mobileOcc = (OccupancyExtended) new OccupancyExtended.Builder()
                .alarmCategory("Gamma-Neutron")
                .samplingTime(1_760_100_000.0)
                .occupancyCount(3)
                .startTime(1_760_100_000.0)
                .endTime(1_760_100_006.0)
                .gammaAlarm(true)
                .neutronAlarm(true)
                .build();
        BigId obsKey = database.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDsId)
                .withPhenomenonTime(Instant.ofEpochSecond(1_760_100_000L))
                .withResult(OccupancyExtended.fromOccupancy(mobileOcc))
                .build());
        String encodedObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(obsKey);

        manager = new OfflineAdjudicationManager(hub, LoggerFactory.getLogger(OfflineAdjudicationManagerTest.class));
        manager.start();

        assertTrue(manager.isAttached(mobileUid));

        Adjudication adj = new Adjudication.Builder()
                .feedback("Docked RS-350 alarm review")
                .adjudicationCode(1)
                .isotopes(List.of("Cs137"))
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.COMPLETED)
                .filePaths(List.of())
                .occupancyObsId(encodedObsId)
                .vehicleId("MOBILE-UNIT")
                .build();
        ICommandStatus status = submitViaFederatedTxHandler(csId, "mobile_op", adj);
        assertEquals(CommandStatusCode.COMPLETED, status.getStatusCode());

        OccupancyExtended updated = OccupancyExtended.toOccupancy(database.getObservationStore().get(obsKey).getResult());
        String encodedCmd = hub.getIdEncoders().getCommandIdEncoder().encodeID(status.getCommandID());
        assertEquals("Gamma-Neutron", updated.getAlarmCategory());
        assertEquals(List.of(encodedCmd, "code:1"), updated.getAdjudicatedIds());
    }

    @Test
    public void liveLaneStartStopRestartHandoffZeroCollisionAndReattachesCleanly() throws Exception {
        String suffix = "handoff01";
        String laneUid = "urn:osh:system:lane:" + suffix;
        hub.getSystemDriverRegistry().registerDatabase(laneUid, database);

        BigId sysId = persistSystem(laneUid, "Handoff01");
        BigId occDsId = persistStandardOccupancyStream(sysId, laneUid);
        BigId csId = persistAdjudicationControlStream(sysId, laneUid);

        Occupancy occ = new Occupancy.Builder()
                .samplingTime(1_760_200_000.0)
                .occupancyCount(5)
                .startTime(1_760_200_000.0)
                .endTime(1_760_200_004.0)
                .gammaAlarm(true)
                .build();
        BigId obsKey = database.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDsId)
                .withPhenomenonTime(Instant.ofEpochSecond(1_760_200_000L))
                .withResult(Occupancy.fromOccupancy(occ))
                .build());
        String encodedObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(obsKey);

        List<AdjudicationAuditEvent> offlineEvents = new CopyOnWriteArrayList<>();
        manager = new OfflineAdjudicationManager(hub, LoggerFactory.getLogger(OfflineAdjudicationManagerTest.class));
        manager.addAuditListener(offlineEvents::add);
        manager.start();

        String dataTopic = EventUtils.getCommandDataTopicID(laneUid, AdjudicationControl.NAME);
        String statusTopic = EventUtils.getCommandStatusTopicID(laneUid, AdjudicationControl.NAME);
        assertTrue("Fallback must attach while no LaneSystem is active", manager.isAttached(laneUid));
        assertEquals(1, hub.getEventBus().getNumberOfSubscribers(dataTopic));

        // Load a real LaneSystem in LOADED (autoStart=false) state, then init + start.
        LaneConfig laneCfg = new LaneConfig();
        laneCfg.id = UUID.randomUUID().toString();
        laneCfg.moduleClass = LaneSystem.class.getName();
        laneCfg.uniqueID = suffix;
        laneCfg.name = "Handoff01";
        laneCfg.autoStart = false;

        LaneSystem lane = (LaneSystem) hub.getModuleRegistry().loadModule(laneCfg);
        assertNotNull(lane);

        lane.init();
        assertNull("Lane init must not encounter any error", lane.getCurrentError());
        assertFalse("Fallback must synchronously detach when LaneSystem initializes", manager.isAttached(laneUid));

        lane.start();
        assertNull("Lane start must succeed with zero IllegalStateException receiver collision",
                lane.getCurrentError());
        assertTrue("Lane must reach STARTED state", lane.isStarted());
        assertFalse(manager.isAttached(laneUid));
        assertEquals("Live LaneSystem must be the sole command receiver",
                1, hub.getEventBus().getNumberOfSubscribers(dataTopic));

        // Submit adjudication while lane is LIVE — must be handled by live AdjudicationControl, not fallback.
        List<AdjudicationAuditEvent> liveEvents = new CopyOnWriteArrayList<>();
        lane.getAdjudicationControl().addAuditListener(liveEvents::add);

        ICommandStatus liveStatus = submitViaFederatedTxHandler(csId, "live_op", new Adjudication.Builder()
                .feedback("Live lane adjudication")
                .adjudicationCode(3)
                .isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId(encodedObsId)
                .vehicleId("LIVE-1")
                .build());
        assertEquals(CommandStatusCode.COMPLETED, liveStatus.getStatusCode());
        assertEquals("Live AdjudicationControl must handle live command", 1, liveEvents.size());
        assertEquals("Offline fallback must not fire while live lane is running", 0, offlineEvents.size());

        // Stop the live lane -> fallback must automatically re-attach after STOPPED.
        lane.stop();
        assertFalse(lane.isStarted());
        awaitCondition(() -> manager.isAttached(laneUid), 5_000L,
                "Offline fallback should re-attach after LaneSystem stops");
        assertEquals(1, hub.getEventBus().getNumberOfSubscribers(dataTopic));

        // Adjudicate while the lane is STOPPED -> handled by OfflineAdjudicationManager.
        ICommandStatus offlineStatus = submitViaFederatedTxHandler(csId, "offline_op", new Adjudication.Builder()
                .feedback("Maintenance-window offline adjudication")
                .adjudicationCode(4)
                .isotopes(List.of("K40"))
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.COMPLETED)
                .filePaths(List.of())
                .occupancyObsId(encodedObsId)
                .vehicleId("LIVE-1")
                .build());
        assertEquals(CommandStatusCode.COMPLETED, offlineStatus.getStatusCode());
        assertEquals(1, offlineEvents.size());
        assertEquals(Integer.valueOf(3), offlineEvents.get(0).priorAdjudicationCode());

        // Restart lane directly from STOPPED -> STARTING -> STARTED (bypasses doInit(), exercises beforeStart() hook!).
        lane.start();
        assertNull("Lane restart from STOPPED must succeed with zero IllegalStateException",
                lane.getCurrentError());
        assertTrue(lane.isStarted());
        assertFalse(manager.isAttached(laneUid));
        assertEquals(1, hub.getEventBus().getNumberOfSubscribers(dataTopic));

        // Final cleanup: stop lane, then stop manager -> zero leaked subscribers on data or status topic.
        lane.stop();
        awaitCondition(() -> manager.isAttached(laneUid), 5_000L,
                "Fallback should re-attach after second stop");
        manager.stop();
        assertEquals(0, manager.getAttachedCount());
        assertEquals("Data topic must have 0 subscribers after manager.stop()",
                0, hub.getEventBus().getNumberOfSubscribers(dataTopic));
        awaitCondition(() -> hub.getEventBus().getNumberOfSubscribers(statusTopic) == 0,
                2_000L, "Status topic must have 0 subscribers after manager.stop()");
    }

    @Test
    public void skipsAutoStartingAndInitializedDriversAndCleansUpOnStop() throws Exception {
        String retiredUid = "urn:osh:system:lane:retired99";
        String autoStartSuffix = "autostart02";
        String autoStartUid = "urn:osh:system:lane:" + autoStartSuffix;
        String initializedSuffix = "initonly03";
        String initializedUid = "urn:osh:system:lane:" + initializedSuffix;

        persistAdjudicationControlStream(persistSystem(retiredUid, "Retired99"), retiredUid);
        persistAdjudicationControlStream(persistSystem(autoStartUid, "AutoStart02"), autoStartUid);
        persistAdjudicationControlStream(persistSystem(initializedUid, "InitOnly03"), initializedUid);

        // Simulate a lane in LOADED(autoStart=true) state (not yet started) by loading with autoStart=false
        // then toggling autoStart=true on its config before manager.start().
        LaneConfig autoCfg = new LaneConfig();
        autoCfg.id = UUID.randomUUID().toString();
        autoCfg.moduleClass = LaneSystem.class.getName();
        autoCfg.uniqueID = autoStartSuffix;
        autoCfg.name = "AutoStart02";
        autoCfg.autoStart = false;
        LaneSystem autoLane = (LaneSystem) hub.getModuleRegistry().loadModule(autoCfg);
        autoLane.getConfiguration().autoStart = true;

        // Simulate a lane in INITIALIZED state.
        LaneConfig initCfg = new LaneConfig();
        initCfg.id = UUID.randomUUID().toString();
        initCfg.moduleClass = LaneSystem.class.getName();
        initCfg.uniqueID = initializedSuffix;
        initCfg.name = "InitOnly03";
        initCfg.autoStart = false;
        LaneSystem initLane = (LaneSystem) hub.getModuleRegistry().loadModule(initCfg);
        initLane.init();

        manager = new OfflineAdjudicationManager(hub, LoggerFactory.getLogger(OfflineAdjudicationManagerTest.class));
        manager.start();

        assertTrue("Retired offline lane must receive fallback receiver", manager.isAttached(retiredUid));
        assertFalse("LOADED(autoStart=true) lane must not be hijacked by fallback", manager.isAttached(autoStartUid));
        assertFalse("INITIALIZED lane must not be hijacked by fallback", manager.isAttached(initializedUid));
        assertEquals(1, manager.getAttachedCount());

        String retiredDataTopic = EventUtils.getCommandDataTopicID(retiredUid, AdjudicationControl.NAME);
        manager.stop();
        assertEquals(0, manager.getAttachedCount());
        assertEquals(0, hub.getEventBus().getNumberOfSubscribers(retiredDataTopic));
    }

    @Test
    public void oscarServiceModuleWiresOfflineAdjudicationManagerAndOperatorAssessment() throws Exception {
        String laneUid = "urn:osh:system:lane:svc-wire-01";
        BigId sysId = persistSystem(laneUid, "SvcWire01");
        BigId occDsId = persistStandardOccupancyStream(sysId, laneUid);
        BigId csId = persistAdjudicationControlStream(sysId, laneUid);

        Occupancy occ = new Occupancy.Builder()
                .samplingTime(1_760_300_000.0)
                .occupancyCount(1)
                .startTime(1_760_300_000.0)
                .endTime(1_760_300_005.0)
                .gammaAlarm(true)
                .build();
        BigId obsKey = database.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDsId)
                .withPhenomenonTime(Instant.ofEpochSecond(1_760_300_000L))
                .withResult(Occupancy.fromOccupancy(occ))
                .build());
        String encodedObsId = hub.getIdEncoders().getObsIdEncoder().encodeID(obsKey);

        Path stateDir = tempFolder.newFolder("svc-wire-assessment-state").toPath();
        assessmentManager = new OperatorAssessmentManager(
                hub,
                new OSCARServiceConfig(),
                stateDir,
                Clock.systemUTC(),
                LoggerFactory.getLogger(OfflineAdjudicationManagerTest.class));
        assessmentManager.start();

        OSCARServiceModule oscarModule = new OSCARServiceModule() {
            @Override
            public OperatorAssessmentManager getOperatorAssessmentManager() {
                return assessmentManager;
            }
        };
        oscarModule.setParentHub(hub);
        oscarModule.startOfflineAdjudicationManager();
        try {
            assertNotNull(oscarModule.getOfflineAdjudicationManager());
            assertTrue(oscarModule.getOfflineAdjudicationManager().isAttached(laneUid));

            ICommandStatus status = submitViaFederatedTxHandler(csId, "svc_op", new Adjudication.Builder()
                    .feedback("Service-wired offline adjudication")
                    .adjudicationCode(2)
                    .isotopes(List.of())
                    .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                    .filePaths(List.of())
                    .occupancyObsId(encodedObsId)
                    .vehicleId("SVC-1")
                    .build());
            assertEquals(CommandStatusCode.COMPLETED, status.getStatusCode());

            Instant now = Instant.now();
            var snapshot = assessmentManager.buildAssessmentSnapshot(
                    now.minusSeconds(3600), now.plusSeconds(3600), null, false);
            assertEquals(1L, snapshot.summary().totalActions());
            assertEquals("svc_op", snapshot.operators().get(0).username());

            // Verify IOfflineAdjudicationController.releaseOfflineAdjudication detaches synchronously.
            oscarModule.releaseOfflineAdjudication(laneUid);
            assertFalse(oscarModule.getOfflineAdjudicationManager().isAttached(laneUid));
        } finally {
            oscarModule.stopOfflineAdjudicationManager();
            assertNull(oscarModule.getOfflineAdjudicationManager());
        }
    }

    private BigId persistSystem(String uid, String name) throws Exception {
        var sml = new SMLHelper();
        var desc = sml.createPhysicalSystem().uniqueID(uid).name(name).build();
        return database.getSystemDescStore().add(new SystemWrapper(desc)).getInternalID();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private BigId persistStandardOccupancyStream(BigId sysId, String sysUid) throws Exception {
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        return database.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(sysId, sysUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
    }

    private BigId persistAdjudicationControlStream(BigId sysId, String sysUid) throws Exception {
        RADHelper rad = new RADHelper();
        DataComponent cmdRecord = rad.createAdjudicationRecord();
        // Matches SystemTransactionHandler.addOrUpdateCommandStream(AdjudicationControl.NAME, ...)
        // which sets recordStructure.name = controlInputName ("adjudicationControl").
        cmdRecord.setName(AdjudicationControl.NAME);
        return database.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(sysId, sysUid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(cmdRecord)
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(AdjudicationControl.createResultStructure())
                .withResultEncoding(new TextEncodingImpl())
                .build()).getInternalID();
    }

    private ICommandStatus submitViaFederatedTxHandler(BigId csId, String sender, Adjudication adj) throws Exception {
        var federatedDb = hub.getDatabaseRegistry().getFederatedDatabase();
        var txHandler = new SystemDatabaseTransactionHandler(hub.getEventBus(), federatedDb);
        var csHandler = txHandler.getCommandStreamHandler(csId);
        assertNotNull("CommandStreamTransactionHandler must resolve via federated DB", csHandler);

        var cmd = new CommandData.Builder()
                .withCommandStream(csId)
                .withSender(sender)
                .withParams(Adjudication.fromAdjudication(adj))
                .build();
        return csHandler.submitCommand(correlationIds.incrementAndGet(), cmd, 10, TimeUnit.SECONDS)
                .get(10, TimeUnit.SECONDS);
    }

    private static void awaitCondition(BooleanSupplier condition, long timeoutMs, String failureMsg)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L);
        }
        assertTrue(failureMsg, condition.getAsBoolean());
    }
}
