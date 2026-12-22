/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2026 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar.vehicle;

import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.system.lane.AdjudicationControl;
import com.botts.impl.system.lane.LaneSystem;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.command.CommandData;
import org.sensorhub.api.command.CommandResult;
import org.sensorhub.api.command.CommandStatus;
import org.sensorhub.api.command.CommandStreamInfo;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.data.DataStreamInfo;
import org.sensorhub.api.data.ObsData;
import org.sensorhub.api.database.IDatabaseRegistry;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.command.CommandStatusFilter;
import org.sensorhub.api.datastore.command.EmptyCommandStatusStore;
import org.sensorhub.api.datastore.command.ICommandStatusStore;
import org.sensorhub.api.datastore.command.ICommandStore;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.feature.FeatureId;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.database.registry.FederatedDatabase;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseConfig;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseDescriptor;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.system.wrapper.SystemWrapper;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.sensorhub.impl.utils.rad.model.VehicleOcrResult;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;
import org.vast.data.TextEncodingImpl;
import org.vast.sensorML.SMLHelper;

import java.io.StringWriter;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.Assert.*;

/**
 * Pre-decomposition characterization tests locking down {@link VehicleIncidentAggregator}'s
 * cache eviction, weak-ref slot pruning, watermark coalescing, hot-window boundary slack,
 * radiation profile schema variants &amp; caps, cold CQL2 merge edge cases, multi-store
 * pushdown stream cleanup, SQL timestamp clamping, and JSON/federated codec contracts.
 */
public class VehicleIncidentAggregatorCharacterizationTest {

    private static final Instant MAX_SAFE_SQL_INSTANT = Instant.parse("2999-12-31T23:59:59Z");

    @Rule
    public TemporaryFolder tempDir = new TemporaryFolder();

    private SensorHub hub;
    private IObsSystemDatabase db;
    private OSCARServiceModule oscarModule;
    private AdjudicationControl adjControl;
    private Method createResultMethod;
    private final List<String> cacheKeysToClean = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        hub = new SensorHub();
        hub.start();
        var reg = hub.getModuleRegistry();

        Path dbFile = tempDir.newFile("vehicle-char-test.db").toPath();
        Files.deleteIfExists(dbFile);
        MVObsSystemDatabaseConfig dbConfig = (MVObsSystemDatabaseConfig) reg.createModuleConfig(
                new MVObsSystemDatabaseDescriptor());
        dbConfig.id = UUID.randomUUID().toString();
        dbConfig.databaseNum = 51;
        dbConfig.storagePath = dbFile.toString();
        var dbModule = reg.loadModule(dbConfig);
        dbModule.init();
        dbModule.start();
        db = (IObsSystemDatabase) dbModule;

        oscarModule = new OSCARServiceModule() {
            @Override
            public ISensorHub getParentHub() {
                return hub;
            }
        };

        LaneSystem dummyLane = new LaneSystem();
        dummyLane.setParentHub(hub);
        adjControl = new AdjudicationControl(dummyLane) {};
        createResultMethod = AdjudicationControl.class.getDeclaredMethod(
                "createResultData", Adjudication.class, String.class);
        createResultMethod.setAccessible(true);
    }

    @After
    public void tearDown() throws Exception {
        for (String key : cacheKeysToClean) {
            VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.remove(key);
            VehicleIncidentAggregator.OCR_CACHE_BY_KEY.remove(key);
        }
        cacheKeysToClean.clear();
        if (db != null) {
            String key = String.valueOf(System.identityHashCode(db));
            VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.remove(key);
            VehicleIncidentAggregator.OCR_CACHE_BY_KEY.remove(key);
        }
        if (hub != null) {
            hub.stop();
        }
    }

    @Test
    public void adjudicationCacheEvictionAdvancesHotWindowAndRebuildsIndexes() throws Exception {
        LaneHandles lane = createLane("urn:osh:system:lane:evict-lane", "Evict Lane");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        List<String> expectedObsIds = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Instant passTime = now.minusSeconds(3600L * (6 - i));
            String vehId = "EVCT000000" + i;
            String obsId = addOccupancy(lane.occDs, 100 + i, passTime, 1200);
            expectedObsIds.add(obsId);
            addCompletedAdjudication(lane.cmdStream, obsId, vehId, passTime.plusSeconds(15));
        }

        String dbKey = String.valueOf(System.identityHashCode(db));
        cacheKeysToClean.add(dbKey);
        var preSlot = new VehicleIncidentAggregator.AdjudicationSearchCacheSlot(db);
        preSlot.maxCachedEntries = 4;
        VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.put(dbKey, preSlot);

        Instant initialRollingFloor = now.minus(VehicleIncidentAggregator.HOT_CACHE_WINDOW).minus(Duration.ofHours(2));
        var isNotEmptySpec = spec("", VehicleIncidentAggregator.MatchMode.IS_NOT_EMPTY);

        // 1-day query warms hot cache and triggers oldest-first eviction at maxCachedEntries=4
        var recentSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, db, "node-1", "Node 1",
                isNotEmptySpec, now.minus(Duration.ofDays(1)), now.plusSeconds(120), 200);

        assertTrue("Eviction must keep cache bounded at or below maxCachedEntries=4",
                preSlot.allEntries.size() > 0 && preSlot.allEntries.size() <= 4);
        assertEquals("seenStatusIds must be rebuilt to match surviving entries",
                preSlot.allEntries.size(), preSlot.seenStatusIds.size());
        assertNotNull(preSlot.hotWindowStart);
        assertTrue("Eviction must advance hotWindowStart monotonically past initial rolling floor",
                preSlot.hotWindowStart.isAfter(initialRollingFloor));
        assertTrue("Newest entry must survive eviction",
                preSlot.allEntries.stream().anyMatch(e -> "EVCT0000005".equals(e.vehicleId())));

        // Even after eviction, recent query merged pre-hot (< advanced hotWindowStart) + hot entries
        assertEquals("Query spanning evicted + hot timestamps must return all 6 passes",
                6, recentSel.passes().size());
        List<String> returnedIds = recentSel.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue(returnedIds.containsAll(expectedObsIds));
    }

    @Test
    public void weakRefDbSlotPruningAndHotBoundarySlackAndWatermarkCoalescing() throws Exception {
        LaneHandles activeLane = createLane("urn:osh:system:lane:active-wm", "Active Lane");
        LaneHandles idleLane = createLane("urn:osh:system:lane:idle-wm", "Idle Lane");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        // Record at now - 30d - 1h is OUTSIDE 30d HOT_CACHE_WINDOW but INSIDE 2h HOT_CACHE_BOUNDARY_SLACK
        Instant insideSlackTime = now.minus(VehicleIncidentAggregator.HOT_CACHE_WINDOW).minus(Duration.ofHours(1));
        String slackObsId = addOccupancy(activeLane.occDs, 201, insideSlackTime, 1500);
        addOcr(activeLane.ocrDs, slackObsId, "SLCK1111111", insideSlackTime.plusSeconds(3));
        addCompletedAdjudication(activeLane.cmdStream, slackObsId, "SLCK1111111", insideSlackTime.plusSeconds(10));

        // Active stream watermark at now - 30m; idle stream watermark at now - 8h (> 6h ACTIVE_WATERMARK_COALESCE_SECONDS)
        Instant activeTime = now.minus(Duration.ofMinutes(30));
        String activeObsId = addOccupancy(activeLane.occDs, 202, activeTime, 1600);
        addOcr(activeLane.ocrDs, activeObsId, "ACTV2222222", activeTime.plusSeconds(3));
        addCompletedAdjudication(activeLane.cmdStream, activeObsId, "ACTV2222222", activeTime.plusSeconds(10));

        Instant idleTime = now.minus(Duration.ofHours(8));
        String idleObsId = addOccupancy(idleLane.occDs, 203, idleTime, 1700);
        addOcr(idleLane.ocrDs, idleObsId, "IDLE3333333", idleTime.plusSeconds(3));
        addCompletedAdjudication(idleLane.cmdStream, idleObsId, "IDLE3333333", idleTime.plusSeconds(10));

        // Seed 18 dead weak-ref DB slots (> MAX_DB_CACHE_SLOTS = 16) plus 1 live strong-ref slot
        IObsSystemDatabase liveDummyDb = stubCommandOnlyDb(99, new EmptyCommandStatusStore());
        String liveKey = "char-live-dummy-" + System.identityHashCode(liveDummyDb);
        cacheKeysToClean.add(liveKey);
        VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.put(liveKey,
                new VehicleIncidentAggregator.AdjudicationSearchCacheSlot(liveDummyDb));
        VehicleIncidentAggregator.OCR_CACHE_BY_KEY.put(liveKey,
                new VehicleIncidentAggregator.OcrSearchCacheSlot(liveDummyDb));
        for (int i = 0; i < 18; i++) {
            String deadAdjKey = "char-dead-adj-" + i;
            String deadOcrKey = "char-dead-ocr-" + i;
            cacheKeysToClean.add(deadAdjKey);
            cacheKeysToClean.add(deadOcrKey);
            VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.put(deadAdjKey,
                    new VehicleIncidentAggregator.AdjudicationSearchCacheSlot(null));
            VehicleIncidentAggregator.OCR_CACHE_BY_KEY.put(deadOcrKey,
                    new VehicleIncidentAggregator.OcrSearchCacheSlot(null));
        }

        List<CommandStatusFilter> cmdFilters = new CopyOnWriteArrayList<>();
        List<ObsFilter> obsFilters = new CopyOnWriteArrayList<>();
        IObsSystemDatabase instrumentedDb = wrapRecordingFilters(db, cmdFilters, obsFilters);
        String instKey = String.valueOf(System.identityHashCode(instrumentedDb));
        cacheKeysToClean.add(instKey);

        // Call 1: Warmup both caches + trigger weak-ref pruning
        var allSpec = spec("", VehicleIncidentAggregator.MatchMode.IS_NOT_EMPTY);
        var warmupRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "node-1", "Node 1",
                allSpec, now.minus(Duration.ofDays(30)).minus(Duration.ofHours(2)), now.plusSeconds(60), 200);
        assertEquals(3, warmupRes.passes().size());

        // Weak-ref dead slots pruned; live strong-ref slot preserved
        assertFalse("Dead adjudication weak-ref slot must be pruned when > MAX_DB_CACHE_SLOTS",
                VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.containsKey("char-dead-adj-0"));
        assertFalse("Dead OCR weak-ref slot must be pruned when > MAX_DB_CACHE_SLOTS",
                VehicleIncidentAggregator.OCR_CACHE_BY_KEY.containsKey("char-dead-ocr-0"));
        assertTrue("Live strong-ref adjudication slot must survive dead-slot pruning",
                VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.containsKey(liveKey));
        assertTrue("Live strong-ref OCR slot must survive dead-slot pruning",
                VehicleIncidentAggregator.OCR_CACHE_BY_KEY.containsKey(liveKey));

        // Verify HOT_CACHE_BOUNDARY_SLACK (~2h below 30d window) captured the 30d+1h old entry during warmup
        var adjSlot = VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.get(instKey);
        var ocrSlot = VehicleIncidentAggregator.OCR_CACHE_BY_KEY.get(instKey);
        assertNotNull(adjSlot);
        assertNotNull(ocrSlot);
        Instant expectedSlackFloor = now.minus(VehicleIncidentAggregator.HOT_CACHE_WINDOW).minus(Duration.ofHours(2));
        assertTrue("Adj hotWindowStart must include 2h HOT_CACHE_BOUNDARY_SLACK",
                Math.abs(Duration.between(expectedSlackFloor, adjSlot.hotWindowStart).getSeconds()) <= 60);
        assertTrue("OCR hotWindowStart must include 2h HOT_CACHE_BOUNDARY_SLACK",
                Math.abs(Duration.between(expectedSlackFloor, ocrSlot.hotWindowStart).getSeconds()) <= 60);
        assertTrue("30d+1h adjudication inside 2h slack must be cached in hot slot",
                adjSlot.allEntries.stream().anyMatch(e -> "SLCK1111111".equals(e.vehicleId())));
        assertTrue("30d+1h OCR inside 2h slack must be cached in hot slot",
                ocrSlot.allRecords.stream().anyMatch(r -> "SLCK1111111".equals(r.summary().normalizedValue())));

        // Call 2: Incremental delta scan must coalesce active stream (within 6h) separately from idle stream (>6h behind)
        cmdFilters.clear();
        obsFilters.clear();
        var deltaRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "node-1", "Node 1",
                spec("ACTV2222222", VehicleIncidentAggregator.MatchMode.EQUALS),
                now.minus(Duration.ofHours(24)), now.plusSeconds(60), 200);
        assertEquals(1, deltaRes.passes().size());

        // Expect 2 adjudication delta filters: one for active stream near activeTime-120s, one isolated for idle stream at idleTime+1ms
        List<CommandStatusFilter> adjDeltaFilters = cmdFilters.stream()
                .filter(f -> f.getCommandFilter() != null
                        && f.getCommandFilter().getCommandStreamFilter() != null
                        && f.getReportTime() != null)
                .toList();
        assertEquals("Active and >6h-idle adjudication streams must run as separate delta scans",
                2, adjDeltaFilters.size());
        boolean sawActiveAdjDelta = adjDeltaFilters.stream().anyMatch(f ->
                f.getCommandFilter().getCommandStreamFilter().getInternalIDs().contains(activeLane.cmdStream)
                        && !f.getCommandFilter().getCommandStreamFilter().getInternalIDs().contains(idleLane.cmdStream)
                        && Math.abs(Duration.between(activeTime.plusSeconds(10).minusSeconds(120),
                        f.getReportTime().getMin()).getSeconds()) <= 5);
        boolean sawIdleAdjDelta = adjDeltaFilters.stream().anyMatch(f ->
                f.getCommandFilter().getCommandStreamFilter().getInternalIDs().contains(idleLane.cmdStream)
                        && !f.getCommandFilter().getCommandStreamFilter().getInternalIDs().contains(activeLane.cmdStream)
                        && f.getReportTime().getMin().equals(idleTime.plusSeconds(10).plusMillis(1)));
        assertTrue("Active adjudication stream delta must start at minRecentWm - 120s without pulling back to idle stream",
                sawActiveAdjDelta);
        assertTrue("Idle adjudication stream (>6h behind) must scan from idleWm + 1ms in isolation",
                sawIdleAdjDelta);

        // Same coalescing split for OCR streams
        List<ObsFilter> ocrDeltaFilters = obsFilters.stream()
                .filter(f -> f.getDataStreamFilter() != null
                        && f.getDataStreamFilter().getInternalIDs() != null
                        && (f.getDataStreamFilter().getInternalIDs().contains(activeLane.ocrDs)
                        || f.getDataStreamFilter().getInternalIDs().contains(idleLane.ocrDs))
                        && f.getResultTime() != null)
                .toList();
        assertEquals("Active and >6h-idle OCR streams must run as separate delta scans",
                2, ocrDeltaFilters.size());
        boolean sawActiveOcrDelta = ocrDeltaFilters.stream().anyMatch(f ->
                f.getDataStreamFilter().getInternalIDs().contains(activeLane.ocrDs)
                        && !f.getDataStreamFilter().getInternalIDs().contains(idleLane.ocrDs)
                        && Math.abs(Duration.between(activeTime.plusSeconds(3).minusSeconds(120),
                        f.getResultTime().getMin()).getSeconds()) <= 5);
        boolean sawIdleOcrDelta = ocrDeltaFilters.stream().anyMatch(f ->
                f.getDataStreamFilter().getInternalIDs().contains(idleLane.ocrDs)
                        && !f.getDataStreamFilter().getInternalIDs().contains(activeLane.ocrDs)
                        && f.getResultTime().getMin().equals(idleTime.plusSeconds(3).plusMillis(1)));
        assertTrue("Active OCR stream delta must start at minRecentWm - 120s", sawActiveOcrDelta);
        assertTrue("Idle OCR stream (>6h behind) must scan from idleWm + 1ms in isolation", sawIdleOcrDelta);

        // Call 3: Rolling-floor pruning when rollingFloor advances > ACTIVE_WATERMARK_COALESCE_SECONDS past slot.hotWindowStart
        Instant expiredTime = now.minus(VehicleIncidentAggregator.HOT_CACHE_WINDOW).minus(Duration.ofHours(7));
        synchronized (adjSlot) {
            adjSlot.hotWindowStart = now.minus(VehicleIncidentAggregator.HOT_CACHE_WINDOW).minus(Duration.ofHours(9));
            adjSlot.allEntries.add(new VehicleIncidentAggregator.RawAdjudicationEntry(
                    "expired-status-1", 99999, BigId.fromLong(51, 99999L),
                    "51:99999", expiredTime, null, "obs-expired", "EXPR9999999"));
            adjSlot.seenStatusIds.add("expired-status-1");
        }
        synchronized (ocrSlot) {
            ocrSlot.hotWindowStart = now.minus(VehicleIncidentAggregator.HOT_CACHE_WINDOW).minus(Duration.ofHours(9));
            var expiredSummary = new VehicleIncidentAggregator.OcrMatchSummary(
                    "EXPR9999999", "EXPR9999999", "container", 0.9f, true, 1, "cam", expiredTime.toString(), "");
            var expiredRec = new VehicleIncidentAggregator.CachedOcrObsRecord(
                    "expired-ocr-1", "obs-expired", expiredSummary, "51:99999", expiredTime, expiredTime);
            ocrSlot.allRecords.add(expiredRec);
            ocrSlot.seenObsIds.add("expired-ocr-1");
            ocrSlot.byNormValue.computeIfAbsent("EXPR9999999", k -> new ArrayList<>()).add(expiredRec);
            ocrSlot.bestByOccObsId.put("obs-expired", expiredRec);
        }

        VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, instrumentedDb, "node-1", "Node 1",
                spec("ACTV2222222", VehicleIncidentAggregator.MatchMode.EQUALS),
                now.minus(Duration.ofHours(24)), now.plusSeconds(60), 200);

        assertFalse("Expired adjudication older than rollingFloor must be pruned",
                adjSlot.seenStatusIds.contains("expired-status-1"));
        assertFalse("Expired OCR record older than rollingFloor must be pruned from all indexes",
                ocrSlot.seenObsIds.contains("expired-ocr-1")
                        || ocrSlot.byNormValue.containsKey("EXPR9999999")
                        || ocrSlot.bestByOccObsId.containsKey("obs-expired"));
        assertTrue("Rolling-floor advance must snap hotWindowStart forward",
                adjSlot.hotWindowStart.isAfter(expiredTime) && ocrSlot.hotWindowStart.isAfter(expiredTime));
    }

    @Test
    public void radiationProfileSchemaVariantsSanitizationRejectionAndCaps() throws Exception {
        RADHelper rad = new RADHelper();
        Instant t0 = Instant.parse("2026-10-01T10:00:00Z");

        // Lane 1: Fixed double schema with gross, pillar, interval fallbacks + rejected sibling streams
        LaneHandles fixedLane = createLane("urn:osh:system:lane:prof-fixed", "Fixed Profile Lane");
        DataComponent fixedStruct = rad.createRecord()
                .name("gammaNeutronFixed")
                .addField("samplingTime", rad.createPrecisionTimeStamp())
                .addField("gammaGrossCount", rad.createQuantity().definition(RADHelper.DEF_GAMMA).build())
                .addField("neutronGrossCount", rad.createQuantity().definition(RADHelper.DEF_NEUTRON).build())
                .addField("gammaCount1", rad.createQuantity().build())
                .addField("gammaCount2", rad.createQuantity().build())
                .addField("gammaCountPerInterval1", rad.createQuantity().build())
                .addField("gammaCountPerInterval2", rad.createQuantity().build())
                .addField("neutronCount1", rad.createQuantity().build())
                .addField("neutronCount2", rad.createQuantity().build())
                .build();
        BigId fixedDs = addDetectorDataStream(fixedLane, "detectorCounts", fixedStruct);

        // Rejected sibling streams on Lane 1 that MUST NEVER contribute to radiationProfile
        List<String> rejectedOutputNames = List.of(
                "backgroundCounts", "n42Spectrum", "setupParams", "occupancyMirror", "alarmState", "tamperStatus");
        List<BigId> rejectedStreams = new ArrayList<>();
        for (String badName : rejectedOutputNames) {
            DataComponent badStruct = rad.createRecord()
                    .name(badName)
                    .addField("samplingTime", rad.createPrecisionTimeStamp())
                    .addField("gammaGrossCount", rad.createQuantity().definition(RADHelper.DEF_GAMMA).build())
                    .build();
            rejectedStreams.add(addDetectorDataStream(fixedLane, badName, badStruct));
        }
        // Also reject by record structure definition containing "Background"
        DataComponent bgDefStruct = rad.createRecord()
                .name("cleanName")
                .definition(RADHelper.getRadUri("BackgroundReport"))
                .addField("samplingTime", rad.createPrecisionTimeStamp())
                .addField("gammaGrossCount", rad.createQuantity().definition(RADHelper.DEF_GAMMA).build())
                .build();
        rejectedStreams.add(addDetectorDataStream(fixedLane, "cleanName", bgDefStruct));

        String fixedObsId = addOccupancy(fixedLane.occDs, 301, t0, 500);
        addOcr(fixedLane.ocrDs, fixedObsId, "PROF1111111", t0.plusSeconds(10));

        // Sample 1 (+1s): Gross counts win over pillar/interval
        addFixedDetectorObs(fixedDs, fixedStruct, t0.plusSeconds(1), 500, 12, 10, 10, 5, 5, 1, 1);
        // Sample 2 (+2s): Gross=0 -> pillar sum wins (40+45=85 gamma, 3+4=7 neutron)
        addFixedDetectorObs(fixedDs, fixedStruct, t0.plusSeconds(2), 0, 0, 40, 45, 5, 5, 3, 4);
        // Sample 3 (+3s): Gross=0, pillars=0 -> gamma interval fallback (15+17=32)
        addFixedDetectorObs(fixedDs, fixedStruct, t0.plusSeconds(3), 0, 0, 0, 0, 15, 17, 0, 0);
        // Sample 4 (+4s): Sanitization: NaN & negative -> 0
        addFixedDetectorObs(fixedDs, fixedStruct, t0.plusSeconds(4), Double.NaN, -42.0, 0, 0, 0, 0, 0, 0);
        // Sample 5 (+5s): Sanitization: +Infinity & >= 1e8 boundary -> 0
        addFixedDetectorObs(fixedDs, fixedStruct, t0.plusSeconds(5), Double.POSITIVE_INFINITY, 100_000_000.0, 0, 0, 0, 0, 0, 0);
        // Sample 6 (+6s): Sanitization: 99_999_999.0 (< 1e8) valid!
        addFixedDetectorObs(fixedDs, fixedStruct, t0.plusSeconds(6), 99_999_999.0, 25.0, 0, 0, 0, 0, 0, 0);

        // Emit poisoned 99999 counts on every rejected stream at t0+1s..t0+6s
        for (BigId badDs : rejectedStreams) {
            DataComponent badStruct = db.getDataStreamStore().get(
                    new org.sensorhub.api.datastore.obs.DataStreamKey(badDs)).getRecordStructure();
            DataBlock blk = badStruct.createDataBlock();
            blk.setTimeStamp(0, t0.plusSeconds(1));
            blk.setDoubleValue(1, 99999.0);
            db.getObservationStore().add(new ObsData.Builder()
                    .withDataStream(badDs)
                    .withPhenomenonTime(t0.plusSeconds(1))
                    .withResultTime(t0.plusSeconds(1))
                    .withResult(blk)
                    .build());
        }

        // Lane 2: 2-component stream fallback by output name ("gammaOnly" & "neutronOnly")
        LaneHandles twoCompLane = createLane("urn:osh:system:lane:prof-twocomp", "Two-Comp Lane");
        DataComponent twoCompGamma = rad.createRecord()
                .name("gammaOnly")
                .definition(RADHelper.DEF_GAMMA)
                .addField("samplingTime", rad.createPrecisionTimeStamp())
                .addField("reading", rad.createQuantity().definition(RADHelper.DEF_GAMMA).build())
                .build();
        DataComponent twoCompNeutron = rad.createRecord()
                .name("neutronOnly")
                .definition(RADHelper.DEF_NEUTRON)
                .addField("samplingTime", rad.createPrecisionTimeStamp())
                .addField("reading", rad.createQuantity().definition(RADHelper.DEF_NEUTRON).build())
                .build();
        BigId twoCompGammaDs = addDetectorDataStream(twoCompLane, "gammaOnly", twoCompGamma);
        BigId twoCompNeutronDs = addDetectorDataStream(twoCompLane, "neutronOnly", twoCompNeutron);
        String twoCompObsId = addOccupancy(twoCompLane.occDs, 302, t0.plusSeconds(30), 321);
        addOcr(twoCompLane.ocrDs, twoCompObsId, "PROF1111111", t0.plusSeconds(35));
        DataBlock g2 = twoCompGamma.createDataBlock();
        g2.setTimeStamp(0, t0.plusSeconds(32));
        g2.setDoubleValue(1, 321.0);
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(twoCompGammaDs)
                .withPhenomenonTime(t0.plusSeconds(32))
                .withResultTime(t0.plusSeconds(32))
                .withResult(g2)
                .build());
        DataBlock n2 = twoCompNeutron.createDataBlock();
        n2.setTimeStamp(0, t0.plusSeconds(32));
        n2.setDoubleValue(1, 14.0);
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(twoCompNeutronDs)
                .withPhenomenonTime(t0.plusSeconds(32))
                .withResultTime(t0.plusSeconds(32))
                .withResult(n2)
                .build());

        // Lane 3: Variable-length RS350 DataArray + trailing scalars
        LaneHandles rsLane = createLane("urn:osh:system:lane:prof-rs350", "RS350 Lane");
        DataComponent rsStruct = rad.createRecord()
                .name("foregroundReport")
                .definition(RADHelper.getRadUri("ForegroundReport"))
                .addField("samplingTime", rad.createPrecisionTimeStamp())
                .addField("duration", rad.createDuration())
                .addField("linearSpectrumCount", rad.createArraySize("linearSpectrumCount", "linearSpectrumCount", "Linear Count"))
                .addField("linearSpectrum", rad.createLinearSpectrum())
                .addField("compressedSpectrumCount", rad.createArraySize("compressedSpectrumCount", "compressedSpectrumCount", "Compressed Count"))
                .addField("compressedSpectrum", rad.createCompressedSpectrum())
                .addField("gammaGrossCount", rad.createGammaGrossCount())
                .addField("neutronGrossCount", rad.createNeutronGrossCount())
                .addField("doseRate", rad.createDoseUSVh())
                .build();
        BigId rsDs = addDetectorDataStream(rsLane, "foregroundReport", rsStruct);
        String rsObsId = addOccupancy(rsLane.occDs, 303, t0.plusSeconds(60), 2450);
        addOcr(rsLane.ocrDs, rsObsId, "PROF1111111", t0.plusSeconds(65));
        DataBlock rsBlock = buildRs350Block(rsStruct, t0.plusSeconds(62), 6, 3, 2450.0, 19.0, 0.35);
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(rsDs)
                .withPhenomenonTime(t0.plusSeconds(62))
                .withResultTime(t0.plusSeconds(62))
                .withResult(rsBlock)
                .build());

        // Query Lane 1..3 with includeProfiles=true
        var profSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "PROF1111111", "PROF1111111", VehicleIncidentAggregator.MatchMode.EQUALS, "", true, List.of());
        var profSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, db, "node-1", "Node 1",
                profSpec, t0.minusSeconds(10), t0.plusSeconds(120), 200);
        assertEquals(3, profSel.passes().size());

        // Assert Lane 1 fixed/pillar/interval/sanitization/rejection
        var fixedPass = profSel.passes().stream()
                .filter(p -> fixedObsId.equals(p.occupancyObsId())).findFirst().orElseThrow();
        assertEquals(6, fixedPass.radiationProfile().size());
        assertEquals(500, fixedPass.radiationProfile().get(0).gammaCounts());
        assertEquals(12, fixedPass.radiationProfile().get(0).neutronCounts());
        assertEquals(85, fixedPass.radiationProfile().get(1).gammaCounts());
        assertEquals(7, fixedPass.radiationProfile().get(1).neutronCounts());
        assertEquals(32, fixedPass.radiationProfile().get(2).gammaCounts());
        assertEquals(0, fixedPass.radiationProfile().get(2).neutronCounts());
        assertEquals("NaN gamma must clamp to 0", 0, fixedPass.radiationProfile().get(3).gammaCounts());
        assertEquals("Negative neutron must clamp to 0", 0, fixedPass.radiationProfile().get(3).neutronCounts());
        assertEquals("+Infinity gamma must clamp to 0", 0, fixedPass.radiationProfile().get(4).gammaCounts());
        assertEquals(">= 1e8 neutron must clamp to 0", 0, fixedPass.radiationProfile().get(4).neutronCounts());
        assertEquals("99_999_999 (< 1e8) must be preserved", 99_999_999, fixedPass.radiationProfile().get(5).gammaCounts());
        assertEquals(25, fixedPass.radiationProfile().get(5).neutronCounts());

        // Assert Lane 2 two-component fallback
        var twoCompPass = profSel.passes().stream()
                .filter(p -> twoCompObsId.equals(p.occupancyObsId())).findFirst().orElseThrow();
        assertEquals(1, twoCompPass.radiationProfile().size());
        assertEquals(321, twoCompPass.radiationProfile().get(0).gammaCounts());
        assertEquals(14, twoCompPass.radiationProfile().get(0).neutronCounts());

        // Assert Lane 3 RS350 variable-array trailing scalars
        var rsPass = profSel.passes().stream()
                .filter(p -> rsObsId.equals(p.occupancyObsId())).findFirst().orElseThrow();
        assertEquals(1, rsPass.radiationProfile().size());
        assertEquals(2450, rsPass.radiationProfile().get(0).gammaCounts());
        assertEquals(19, rsPass.radiationProfile().get(0).neutronCounts());

        // Lane 4: Test MAX_PROFILE_SAMPLES_PER_PASS (240) and MAX_PROFILED_PASSES (16) caps
        LaneHandles capLane = createLane("urn:osh:system:lane:prof-cap", "Cap Lane");
        DataComponent capStruct = rad.createRecord()
                .name("capGamma")
                .addField("samplingTime", rad.createPrecisionTimeStamp())
                .addField("gammaGrossCount", rad.createGammaGrossCount())
                .build();
        BigId capDs = addDetectorDataStream(capLane, "capGamma", capStruct);

        Instant capBase = Instant.parse("2026-10-02T10:00:00Z");
        List<String> capObsIds = new ArrayList<>();
        for (int p = 0; p < 20; p++) {
            Instant pStart = capBase.plusSeconds(p * 100L);
            String obsId = addOccupancyWithDuration(capLane.occDs, 400 + p, pStart, 60, 1000 + p);
            capObsIds.add(obsId);
            addOcr(capLane.ocrDs, obsId, "CAPS2222222", pStart.plusSeconds(10));
            if (p == 19) {
                // Newest pass emits 270 samples (> MAX_PROFILE_SAMPLES_PER_PASS=240)
                for (int s = 0; s < 270; s++) {
                    Instant ts = pStart.plusMillis(s * 200L);
                    DataBlock b = capStruct.createDataBlock();
                    b.setTimeStamp(0, ts);
                    b.setIntValue(1, 100 + s);
                    db.getObservationStore().add(new ObsData.Builder()
                            .withDataStream(capDs)
                            .withPhenomenonTime(ts)
                            .withResultTime(ts)
                            .withResult(b)
                            .build());
                }
            } else {
                DataBlock b = capStruct.createDataBlock();
                b.setTimeStamp(0, pStart.plusSeconds(2));
                b.setIntValue(1, 200 + p);
                db.getObservationStore().add(new ObsData.Builder()
                        .withDataStream(capDs)
                        .withPhenomenonTime(pStart.plusSeconds(2))
                        .withResultTime(pStart.plusSeconds(2))
                        .withResult(b)
                        .build());
            }
        }

        var capSpec = new VehicleIncidentAggregator.VehicleIncidentSpec(
                "CAPS2222222", "CAPS2222222", VehicleIncidentAggregator.MatchMode.EQUALS, "", true, List.of());
        var capSel = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, db, "node-1", "Node 1",
                capSpec, capBase.minusSeconds(10), capBase.plusSeconds(3000), 200);
        assertEquals(20, capSel.passes().size());

        long profiledCount = capSel.passes().stream()
                .filter(p -> p.radiationProfile() != null && !p.radiationProfile().isEmpty())
                .count();
        assertEquals("Only latest MAX_PROFILED_PASSES (16) passes may receive profiles",
                VehicleIncidentAggregator.MAX_PROFILED_PASSES, profiledCount);

        // Oldest 4 passes must have empty radiationProfile
        for (int i = 0; i < 4; i++) {
            String oldId = capObsIds.get(i);
            var oldPass = capSel.passes().stream()
                    .filter(p -> oldId.equals(p.occupancyObsId())).findFirst().orElseThrow();
            assertTrue("Oldest passes beyond MAX_PROFILED_PASSES must skip profile load",
                    oldPass.radiationProfile().isEmpty());
        }
        // Newest pass must be capped at MAX_PROFILE_SAMPLES_PER_PASS (240)
        String newestCapId = capObsIds.get(19);
        var newestCapPass = capSel.passes().stream()
                .filter(p -> newestCapId.equals(p.occupancyObsId())).findFirst().orElseThrow();
        assertEquals("Single pass radiation profile must cap at MAX_PROFILE_SAMPLES_PER_PASS (240)",
                VehicleIncidentAggregator.MAX_PROFILE_SAMPLES_PER_PASS, newestCapPass.radiationProfile().size());
    }

    @Test
    public void coldCqlMergeEdgeCasesPunctuationModesAndSqlInstantClamping() throws Exception {
        LaneHandles lane = createLane("urn:osh:system:lane:cql-edge", "CQL Edge Lane");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant coldTime = now.minus(Duration.ofDays(400));

        // Seed 3 historical cold passes (> 30d old)
        String obsKeep = addOccupancy(lane.occDs, 501, coldTime, 1100);
        addOcr(lane.ocrDs, obsKeep, "MSCU1234565", coldTime.plusSeconds(3));

        // Pass whose OCR says KEEP9999999, but authoritative adjudication overrides vehicleId to EXCL1111111
        String obsOverridden = addOccupancy(lane.occDs, 502, coldTime.plusSeconds(60), 1200);
        addOcr(lane.ocrDs, obsOverridden, "KEEP9999999", coldTime.plusSeconds(63));
        addCompletedAdjudication(lane.cmdStream, obsOverridden, "EXCL1111111", coldTime.plusSeconds(70));

        // Single-char vehicle ID
        String obsSingle = addOccupancy(lane.occDs, 503, coldTime.plusSeconds(120), 1300);
        addOcr(lane.ocrDs, obsSingle, "Q", coldTime.plusSeconds(123));

        List<CommandStatusFilter> cmdFilters = new CopyOnWriteArrayList<>();
        List<ObsFilter> obsFilters = new CopyOnWriteArrayList<>();
        IObsSystemDatabase wrappedDb = wrapRecordingFiltersWithCqlSupport(db, cmdFilters, obsFilters);
        String wrappedKey = String.valueOf(System.identityHashCode(wrappedDb));
        cacheKeysToClean.add(wrappedKey);

        // 1. Punctuation-only queries normalize to "" and skip pushdown
        assertFalse(VehicleIncidentAggregator.supportsResultTextPushdown(
                spec("---", VehicleIncidentAggregator.MatchMode.EQUALS)));
        assertFalse(VehicleIncidentAggregator.supportsResultTextPushdown(
                spec(" !@# ", VehicleIncidentAggregator.MatchMode.STARTS_WITH)));
        assertFalse(VehicleIncidentAggregator.supportsResultTextPushdown(
                spec("...", VehicleIncidentAggregator.MatchMode.CONTAINS)));

        obsFilters.clear();
        var punctRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, wrappedDb, "node-1", "Node 1",
                spec("---", VehicleIncidentAggregator.MatchMode.EQUALS),
                Instant.EPOCH, now.plusSeconds(60), 200);
        assertEquals(0, punctRes.passes().size());
        assertTrue("Punctuation-only query must never emit a CQL filter on OCR store",
                obsFilters.stream().noneMatch(f -> f.getCQLFilter() != null));

        // 2. 1-character STARTS_WITH and CONTAINS skip OCR CQL LIKE pushdown (<2 chars), while 1-char EQUALS pushes down
        obsFilters.clear();
        var oneCharSw = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, wrappedDb, "node-1", "Node 1",
                spec("M", VehicleIncidentAggregator.MatchMode.STARTS_WITH),
                Instant.EPOCH, now.plusSeconds(60), 200);
        assertEquals(1, oneCharSw.passes().size());
        assertEquals(obsKeep, oneCharSw.passes().get(0).occupancyObsId());
        assertTrue("1-char STARTS_WITH must NOT emit CQL LIKE filter",
                obsFilters.stream().noneMatch(f -> f.getCQLFilter() != null));

        obsFilters.clear();
        var oneCharContains = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, wrappedDb, "node-1", "Node 1",
                spec("Q", VehicleIncidentAggregator.MatchMode.CONTAINS),
                Instant.EPOCH, now.plusSeconds(60), 200);
        assertEquals(1, oneCharContains.passes().size());
        assertEquals(obsSingle, oneCharContains.passes().get(0).occupancyObsId());
        assertTrue("1-char CONTAINS must NOT emit CQL LIKE filter",
                obsFilters.stream().noneMatch(f -> f.getCQLFilter() != null));

        obsFilters.clear();
        var oneCharEq = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, wrappedDb, "node-1", "Node 1",
                spec("Q", VehicleIncidentAggregator.MatchMode.EQUALS),
                Instant.EPOCH, now.plusSeconds(60), 200);
        assertEquals(1, oneCharEq.passes().size());
        assertTrue("1-char EQUALS MUST push down normalizedValue = 'Q'",
                obsFilters.stream().anyMatch(f -> f.getCQLFilter() != null
                        && f.getCQLFilter().toString().contains("Q")));

        // 3. IS_EMPTY skips pushdown and returns empty selection
        assertFalse(VehicleIncidentAggregator.supportsResultTextPushdown(
                spec("", VehicleIncidentAggregator.MatchMode.IS_EMPTY)));
        assertFalse(VehicleIncidentAggregator.supportsNonEmptyJsonFieldPushdown(
                spec("", VehicleIncidentAggregator.MatchMode.IS_EMPTY)));
        var emptyRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, wrappedDb, "node-1", "Node 1",
                spec("", VehicleIncidentAggregator.MatchMode.IS_EMPTY),
                Instant.EPOCH, now.plusSeconds(60), 200);
        assertTrue(emptyRes.passes().isEmpty());

        // 4. NOT_EQUALS skips OCR CQL pushdown AND excludes passes whose authoritative adjudication equals query
        obsFilters.clear();
        var neqRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, wrappedDb, "node-1", "Node 1",
                spec("EXCL1111111", VehicleIncidentAggregator.MatchMode.NOT_EQUALS),
                Instant.EPOCH, now.plusSeconds(60), 200);
        assertTrue("NOT_EQUALS must NOT emit OCR CQL pushdown",
                obsFilters.stream().noneMatch(f -> f.getCQLFilter() != null));
        List<String> neqObsIds = neqRes.passes().stream()
                .map(VehicleIncidentAggregator.VehiclePassRecord::occupancyObsId)
                .toList();
        assertTrue("Non-excluded cold passes must remain", neqObsIds.containsAll(List.of(obsKeep, obsSingle)));
        assertFalse("Authoritative adjudication vehicleId override must exclude obsOverridden from NOT_EQUALS",
                neqObsIds.contains(obsOverridden));

        // 5. MAX_SAFE_SQL_INSTANT & Instant.EPOCH clamping under extreme Instant.MIN / Instant.MAX bounds
        cmdFilters.clear();
        obsFilters.clear();
        var extremeRes = VehicleIncidentAggregator.collectLocalNodePasses(
                oscarModule, wrappedDb, "node-1", "Node 1",
                spec("MSCU1234565", VehicleIncidentAggregator.MatchMode.EQUALS),
                Instant.MIN, Instant.MAX, 200);
        assertEquals(1, extremeRes.passes().size());
        assertEquals(obsKeep, extremeRes.passes().get(0).occupancyObsId());

        for (ObsFilter f : obsFilters) {
            if (f.getResultTime() != null) {
                if (f.getResultTime().getMin() != null) {
                    assertFalse("ObsFilter resultTime min must be >= EPOCH",
                            f.getResultTime().getMin().isBefore(Instant.EPOCH));
                }
                if (f.getResultTime().getMax() != null) {
                    assertFalse("ObsFilter resultTime max must be <= MAX_SAFE_SQL_INSTANT",
                            f.getResultTime().getMax().isAfter(MAX_SAFE_SQL_INSTANT));
                }
            }
            if (f.getPhenomenonTime() != null && f.getPhenomenonTime().getMax() != null) {
                assertFalse("ObsFilter phenomenonTime max must be <= MAX_SAFE_SQL_INSTANT",
                        f.getPhenomenonTime().getMax().isAfter(MAX_SAFE_SQL_INSTANT));
            }
        }
        for (CommandStatusFilter f : cmdFilters) {
            if (f.getReportTime() != null) {
                if (f.getReportTime().getMin() != null) {
                    assertFalse("CommandStatusFilter reportTime min must be >= EPOCH",
                            f.getReportTime().getMin().isBefore(Instant.EPOCH));
                }
                if (f.getReportTime().getMax() != null) {
                    assertFalse("CommandStatusFilter reportTime max must be <= MAX_SAFE_SQL_INSTANT",
                            f.getReportTime().getMax().isAfter(MAX_SAFE_SQL_INSTANT));
                }
            }
        }
    }

    @Test
    public void multiStorePushdownClosesAlreadyOpenedStreamsOnErrorOrNonStreamReturn() throws Exception {
        Instant t = Instant.now().minus(Duration.ofDays(500)).truncatedTo(ChronoUnit.SECONDS);
        ICommandStatus st1 = buildAdjudicationStatus(BigId.fromLong(61, 1L), "obs-s1", "MSCU 111111-1", t);
        ICommandStatus st2 = buildAdjudicationStatus(BigId.fromLong(62, 1L), "obs-s2", "MSCU 222222-2", t.plusSeconds(60));

        // Case A: Store 1 opens field-scoped stream, Store 2 throws during field-scoped pushdown -> Store 1 stream MUST be closed
        TrackingPushdownStore storeA1 = new TrackingPushdownStore(BigId.fromLong(61, 10L), st1);
        TrackingPushdownStore storeA2 = new TrackingPushdownStore(BigId.fromLong(62, 10L), st2);
        storeA2.throwOnFieldScoped = true;

        List<IObsSystemDatabase> dbsA = List.of(stubCommandOnlyDb(61, storeA1), stubCommandOnlyDb(62, storeA2));
        FederatedDatabase fedA = new FederatedDatabase(mockRegistry(dbsA, null));
        IDatabaseRegistry regA = mockRegistry(dbsA, fedA);
        CommandStatusFilter filter = new CommandStatusFilter.Builder()
                .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                .build();

        VehicleIncidentAggregator.CommandStatusSelection selA = VehicleIncidentAggregator.selectCommandStatusesForSpec(
                fedA, regA, filter, spec("MSCU", VehicleIncidentAggregator.MatchMode.CONTAINS), 10);
        assertFalse("Failed field-scoped pushdown must fall back", selA.fieldScopedPushdown());
        assertTrue("Fallback should succeed via result-text pushdown", selA.resultTextPushdown());
        assertEquals(1, storeA1.fieldScopedClosedFlags.size());
        assertTrue("Already-opened stream from Store 1 MUST be closed when Store 2 throws",
                storeA1.fieldScopedClosedFlags.get(0).get());
        List<ICommandStatus> rowsA;
        try (Stream<ICommandStatus> s = selA.stream()) {
            rowsA = s.toList();
        }
        assertEquals(2, rowsA.size());
        assertTrue(storeA1.resultTextClosedFlags.get(0).get());
        assertTrue(storeA2.resultTextClosedFlags.get(0).get());

        // Case B: Store 1 opens result-text stream, Store 2 returns null (non-Stream) -> Store 1 stream MUST be closed & fall back to select()
        TrackingPushdownStore storeB1 = new TrackingPushdownStore(BigId.fromLong(63, 10L), st1);
        TrackingPushdownStore storeB2 = new TrackingPushdownStore(BigId.fromLong(64, 10L), st2);
        storeB1.throwOnFieldScoped = true; // bypass field-scoped so result-text is exercised
        storeB2.returnNullOnResultText = true;

        List<IObsSystemDatabase> dbsB = List.of(stubCommandOnlyDb(63, storeB1), stubCommandOnlyDb(64, storeB2));
        FederatedDatabase fedB = new FederatedDatabase(mockRegistry(dbsB, null));
        IDatabaseRegistry regB = mockRegistry(dbsB, fedB);

        VehicleIncidentAggregator.CommandStatusSelection selB = VehicleIncidentAggregator.selectCommandStatusesForSpec(
                fedB, regB, filter, spec("MSCU", VehicleIncidentAggregator.MatchMode.CONTAINS), 10);
        assertFalse(selB.fieldScopedPushdown());
        assertFalse(selB.resultTextPushdown());
        assertEquals(1, storeB1.resultTextClosedFlags.size());
        assertTrue("Already-opened result-text stream from Store 1 MUST be closed when Store 2 returns null",
                storeB1.resultTextClosedFlags.get(0).get());
        List<ICommandStatus> rowsB;
        try (Stream<ICommandStatus> s = selB.stream()) {
            rowsB = s.toList();
        }
        assertEquals(2, rowsB.size());

        // Case C: Store 2 stream throws during iterator() initialization inside bounded mergePushdownStreams -> BOTH streams closed
        TrackingPushdownStore storeC1 = new TrackingPushdownStore(BigId.fromLong(65, 10L), st1);
        TrackingPushdownStore storeC2 = new TrackingPushdownStore(BigId.fromLong(66, 10L), st2);
        storeC2.throwOnFieldScopedIterator = true;

        List<IObsSystemDatabase> dbsC = List.of(stubCommandOnlyDb(65, storeC1), stubCommandOnlyDb(66, storeC2));
        FederatedDatabase fedC = new FederatedDatabase(mockRegistry(dbsC, null));
        IDatabaseRegistry regC = mockRegistry(dbsC, fedC);

        VehicleIncidentAggregator.CommandStatusSelection selC = VehicleIncidentAggregator.selectCommandStatusesForSpec(
                fedC, regC, filter, spec("MSCU", VehicleIncidentAggregator.MatchMode.CONTAINS), 5);
        assertFalse(selC.fieldScopedPushdown());
        assertTrue(selC.resultTextPushdown());
        assertTrue("Store 1 stream MUST be closed when Store 2 iterator() fails during merge init",
                storeC1.fieldScopedClosedFlags.get(0).get());
        assertTrue("Store 2 stream MUST also be closed when its iterator() fails during merge init",
                storeC2.fieldScopedClosedFlags.get(0).get());
        try (Stream<ICommandStatus> s = selC.stream()) {
            assertEquals(2, s.toList().size());
        }
    }

    @Test
    public void jsonPayloadAndFederatedPassParsingPreserveSchemaAndCaps() throws Exception {
        assertEquals("MSCU1234565", VehicleIncidentAggregator.normalizeVehicleId("mscu 123456-5"));
        assertEquals("MSCU 123456-5", VehicleIncidentAggregator.formatVehicleIdDisplay("mscu1234565", "MSCU1234565"));
        assertEquals("TRK-5501", VehicleIncidentAggregator.formatVehicleIdDisplay("TRK-5501", "TRK5501"));

        // Envelope exceeding MAX_FEDERATED_PASSES must truncate and set metadata flag
        StringBuilder sb = new StringBuilder();
        sb.append("{\"vehicleId\":\"MSCU1234565\",\"matchMode\":\"EQUALS\",\"includeProfiles\":true,\"federatedPasses\":[");
        int totalPasses = VehicleIncidentAggregator.MAX_FEDERATED_PASSES + 5;
        for (int i = 0; i < totalPasses; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"nodeId\":\"remote-1\",\"laneUid\":\"urn:osh:lane:r1\",\"occupancyObsId\":\"obs-")
                    .append(i)
                    .append("\",\"occupancyCount\":").append(i + 1)
                    .append(",\"startTime\":\"2026-10-01T10:00:00Z\",\"endTime\":\"2026-10-01T10:00:10Z\"")
                    .append(",\"vehicleId\":\"MSCU 123456-5\"}");
        }
        sb.append("]}");

        JsonObject root = JsonParser.parseString(sb.toString()).getAsJsonObject();
        var parsedMeta = VehicleIncidentAggregator.parseFederatedPassesWithMetadata(root.getAsJsonArray("federatedPasses"));
        assertTrue("Federated array > MAX_FEDERATED_PASSES must flag federatedTruncated=true",
                parsedMeta.federatedTruncated());
        assertEquals(5, parsedMeta.federatedOmittedCount());
        assertEquals(VehicleIncidentAggregator.MAX_FEDERATED_PASSES, parsedMeta.passes().size());

        // writeJsonPayload round-trip preserves summary + pass fields
        VehicleIncidentAggregator.VehiclePassRecord samplePass = new VehicleIncidentAggregator.VehiclePassRecord(
                "local-node", "Local Gate", false, "urn:osh:lane:1", "Lane 1", "ds-1", "obs-99", 99,
                VehicleIncidentAggregator.SYSTEM_TYPE_GROSS,
                "2026-10-01T10:00:00Z", "2026-10-01T10:00:08Z", "2026-10-01T10:00:08Z", 8.0,
                true, false, "Gamma", "Gamma Alarm", false,
                1850, 12, 2.5,
                "MSCU 123456-5", "MSCU1234565", "adjudication",
                new VehicleIncidentAggregator.OcrMatchSummary(
                        "MSCU 123456-5", "MSCU1234565", "container", 0.94f, true, 4,
                        "cam-1", "2026-10-01T10:00:03Z", "ocr/99.jpg"),
                List.of(),
                null,
                "", "", null, null,
                List.of(),
                List.of("K-40"),
                List.of("https://example.local/video.mp4"),
                List.of(new VehicleIncidentAggregator.ProfileSample(1790848801000L, 1.0, 1850, 12))
        );
        VehicleIncidentAggregator.VehicleIncidentData data = new VehicleIncidentAggregator.VehicleIncidentData(
                "local-node", "Local Gate", "MSCU 123456-5", "MSCU1234565", "MSCU 123456-5",
                VehicleIncidentAggregator.MatchMode.EQUALS, "All Lanes",
                Instant.parse("2026-10-01T00:00:00Z"), Instant.parse("2026-10-02T00:00:00Z"),
                List.of(samplePass), 1, false, 1, 1, 0, 0, 1, 1,
                List.of("K-40"), "Open / Unadjudicated (1)", "Open", false, 0
        );

        StringWriter sw = new StringWriter();
        try (JsonWriter jw = new JsonWriter(sw)) {
            VehicleIncidentAggregator.writeJsonPayload(jw, data, true);
        }
        JsonObject out = JsonParser.parseString(sw.toString()).getAsJsonObject();
        assertEquals("VEHICLE_INCIDENT", out.get("reportType").getAsString());
        assertEquals("MSCU1234565", out.get("normalizedVehicleId").getAsString());
        JsonArray passes = out.getAsJsonArray("passes");
        assertEquals(1, passes.size());
        JsonObject p0 = passes.get(0).getAsJsonObject();
        assertEquals("obs-99", p0.get("occupancyObsId").getAsString());
        assertEquals(1, p0.getAsJsonArray("radiationProfile").size());
        assertEquals(1850, p0.getAsJsonArray("radiationProfile").get(0).getAsJsonObject().get("gammaCounts").getAsInt());
    }

    // ---- Test fixture helpers ----

    private record LaneHandles(String laneUid, BigId sysId, BigId occDs, BigId ocrDs, BigId cmdStream) {}

    private LaneHandles createLane(String laneUid, String laneName) throws Exception {
        SMLHelper sml = new SMLHelper();
        RADHelper rad = new RADHelper();
        @SuppressWarnings({"rawtypes", "unchecked"})
        DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
        DataComponent ocrStruct = rad.createVehicleOcrRecord();

        BigId sysId = db.getSystemDescStore().add(new SystemWrapper(
                sml.createPhysicalSystem().uniqueID(laneUid).name(laneName).build())).getInternalID();
        BigId occDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(sysId, laneUid))
                .withName("occupancy")
                .withRecordDescription(occStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId ocrDs = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(sysId, laneUid))
                .withName("vehicleOcr")
                .withRecordDescription(ocrStruct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        BigId cmdStream = db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                .withSystem(new FeatureId(sysId, laneUid))
                .withName(AdjudicationControl.NAME)
                .withRecordDescription(adjControl.getCommandDescription())
                .withRecordEncoding(new TextEncodingImpl())
                .withResultDescription(adjControl.getResultDescription())
                .withResultEncoding(new TextEncodingImpl())
                .build()).getInternalID();
        return new LaneHandles(laneUid, sysId, occDs, ocrDs, cmdStream);
    }

    private BigId addDetectorDataStream(LaneHandles lane, String outputName, DataComponent struct) throws Exception {
        return db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                .withSystem(new FeatureId(lane.sysId, lane.laneUid))
                .withName(outputName)
                .withRecordDescription(struct)
                .withRecordEncoding(new TextEncodingImpl())
                .build()).getInternalID();
    }

    private String addOccupancy(BigId occDs, int occCount, Instant start, int maxGamma) {
        return addOccupancyWithDuration(occDs, occCount, start, 8, maxGamma);
    }

    private String addOccupancyWithDuration(BigId occDs, int occCount, Instant start, long durationSec, int maxGamma) {
        Instant end = start.plusSeconds(durationSec);
        Occupancy occ = new Occupancy.Builder()
                .samplingTime(end.getEpochSecond())
                .occupancyCount(occCount)
                .startTime(start.getEpochSecond())
                .endTime(end.getEpochSecond())
                .gammaAlarm(true)
                .maxGammaCount(maxGamma)
                .build();
        BigId occId = db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDs)
                .withPhenomenonTime(start)
                .withResultTime(end)
                .withResult(Occupancy.fromOccupancy(occ))
                .build());
        return hub.getIdEncoders().getObsIdEncoder().encodeID(occId);
    }

    private void addOcr(BigId ocrDs, String encodedObsId, String value, Instant ts) {
        DataComponent ocrStruct = new RADHelper().createVehicleOcrRecord();
        VehicleOcrResult ocr = new VehicleOcrResult.Builder()
                .sampleTime(ts)
                .occupancyObsId(encodedObsId)
                .idType(VehicleOcrResult.ID_TYPE_CONTAINER)
                .value(value)
                .normalizedValue(VehicleIncidentAggregator.normalizeVehicleId(value))
                .checksumValid(true)
                .confidence(0.95f)
                .readCount(3)
                .cameraUid("urn:osh:sensor:cam-char")
                .frameTime(ts.minusSeconds(1))
                .evidenceImagePath("ocr/char.jpg")
                .build();
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(ocrDs)
                .withPhenomenonTime(ts)
                .withResultTime(ts)
                .withResult(VehicleOcrResult.createDataBlock(ocrStruct, ocr))
                .build());
    }

    private void addCompletedAdjudication(
            BigId cmdStream,
            String occupancyObsId,
            String vehicleId,
            Instant reportTime
    ) throws Exception {
        Adjudication adj = new Adjudication.Builder()
                .feedback("Characterization disposition")
                .adjudicationCode(1)
                .isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId(occupancyObsId)
                .vehicleId(vehicleId)
                .build();
        BigId cmdKey = db.getCommandStore().add(new CommandData.Builder()
                .withCommandStream(cmdStream)
                .withIssueTime(reportTime.minusSeconds(2))
                .withSender("operator")
                .withParams(Adjudication.fromAdjudication(adj))
                .build());
        DataBlock resBlock = (DataBlock) createResultMethod.invoke(adjControl, adj, "operator");
        db.getCommandStatusStore().add(new CommandStatus.Builder()
                .withCommand(cmdKey)
                .withReportTime(reportTime)
                .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                .withResult(CommandResult.withData(resBlock))
                .build());
    }

    private void addFixedDetectorObs(
            BigId dsId,
            DataComponent struct,
            Instant ts,
            double gammaGross,
            double neutronGross,
            double gP1,
            double gP2,
            double gI1,
            double gI2,
            double nP1,
            double nP2
    ) {
        DataBlock b = struct.createDataBlock();
        b.setTimeStamp(0, ts);
        b.setDoubleValue(1, gammaGross);
        b.setDoubleValue(2, neutronGross);
        b.setDoubleValue(3, gP1);
        b.setDoubleValue(4, gP2);
        b.setDoubleValue(5, gI1);
        b.setDoubleValue(6, gI2);
        b.setDoubleValue(7, nP1);
        b.setDoubleValue(8, nP2);
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(dsId)
                .withPhenomenonTime(ts)
                .withResultTime(ts)
                .withResult(b)
                .build());
    }

    private static DataBlock buildRs350Block(
            DataComponent struct,
            Instant ts,
            int linLen,
            int cmpLen,
            double gammaGross,
            double neutronGross,
            double doseRate
    ) {
        DataComponent copy = struct.copy();
        DataBlock block = copy.createDataBlock();
        block.updateAtomCount();
        copy.setData(block);
        int idx = 0;
        block.setLongValue(idx++, ts.getEpochSecond());
        block.setDoubleValue(idx++, 1.0);
        block.setIntValue(idx++, linLen);
        ((org.vast.data.DataArrayImpl) copy.getComponent("linearSpectrum")).updateSize();
        block.updateAtomCount();
        for (int i = 0; i < linLen; i++) {
            block.setDoubleValue(idx++, 10.0 + i);
        }
        block.setIntValue(idx++, cmpLen);
        ((org.vast.data.DataArrayImpl) copy.getComponent("compressedSpectrum")).updateSize();
        block.updateAtomCount();
        for (int i = 0; i < cmpLen; i++) {
            block.setDoubleValue(idx++, 5.0 + i);
        }
        block.setDoubleValue(idx++, gammaGross);
        block.setDoubleValue(idx++, neutronGross);
        block.setDoubleValue(idx, doseRate);
        return block;
    }

    private ICommandStatus buildAdjudicationStatus(
            BigId commandId,
            String occupancyObsId,
            String vehicleId,
            Instant reportTime
    ) throws Exception {
        Adjudication adj = new Adjudication.Builder()
                .feedback("Verified")
                .adjudicationCode(1)
                .isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId(occupancyObsId)
                .vehicleId(vehicleId)
                .build();
        DataBlock resBlock = (DataBlock) createResultMethod.invoke(adjControl, adj, "operator");
        return new CommandStatus.Builder()
                .withCommand(commandId)
                .withReportTime(reportTime)
                .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                .withResult(CommandResult.withData(resBlock))
                .build();
    }

    private static VehicleIncidentAggregator.VehicleIncidentSpec spec(
            String rawVehicleId,
            VehicleIncidentAggregator.MatchMode mode
    ) {
        return new VehicleIncidentAggregator.VehicleIncidentSpec(
                rawVehicleId,
                VehicleIncidentAggregator.normalizeVehicleId(rawVehicleId),
                mode,
                "",
                false,
                List.of());
    }

    private static IObsSystemDatabase wrapRecordingFilters(
            IObsSystemDatabase baseDb,
            List<CommandStatusFilter> cmdFilters,
            List<ObsFilter> obsFilters
    ) {
        ICommandStatusStore realStatusStore = baseDb.getCommandStatusStore();
        IObsStore realObsStore = baseDb.getObservationStore();
        ICommandStatusStore recStatusStore = (ICommandStatusStore) Proxy.newProxyInstance(
                ICommandStatusStore.class.getClassLoader(),
                new Class<?>[]{ICommandStatusStore.class},
                (proxy, method, args) -> {
                    if (("selectEntries".equals(method.getName()) || "select".equals(method.getName()))
                            && args != null && args.length >= 1 && args[0] instanceof CommandStatusFilter f) {
                        cmdFilters.add(f);
                    }
                    return method.invoke(realStatusStore, args);
                });
        IObsStore recObsStore = (IObsStore) Proxy.newProxyInstance(
                IObsStore.class.getClassLoader(),
                new Class<?>[]{IObsStore.class},
                (proxy, method, args) -> {
                    if (("selectEntries".equals(method.getName()) || "select".equals(method.getName()))
                            && args != null && args.length >= 1 && args[0] instanceof ObsFilter f) {
                        obsFilters.add(f);
                    }
                    return method.invoke(realObsStore, args);
                });
        return (IObsSystemDatabase) Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getCommandStatusStore" -> recStatusStore;
                    case "getObservationStore" -> recObsStore;
                    default -> method.invoke(baseDb, args);
                });
    }

    private static IObsSystemDatabase wrapRecordingFiltersWithCqlSupport(
            IObsSystemDatabase baseDb,
            List<CommandStatusFilter> cmdFilters,
            List<ObsFilter> obsFilters
    ) {
        ICommandStatusStore realStatusStore = baseDb.getCommandStatusStore();
        IObsStore realObsStore = baseDb.getObservationStore();
        ICommandStatusStore recStatusStore = (ICommandStatusStore) Proxy.newProxyInstance(
                ICommandStatusStore.class.getClassLoader(),
                new Class<?>[]{ICommandStatusStore.class},
                (proxy, method, args) -> {
                    if (("selectEntries".equals(method.getName()) || "select".equals(method.getName()))
                            && args != null && args.length >= 1 && args[0] instanceof CommandStatusFilter f) {
                        cmdFilters.add(f);
                    }
                    return method.invoke(realStatusStore, args);
                });
        IObsStore recObsStore = (IObsStore) Proxy.newProxyInstance(
                IObsStore.class.getClassLoader(),
                new Class<?>[]{IObsStore.class},
                (proxy, method, args) -> {
                    if (("selectEntries".equals(method.getName()) || "select".equals(method.getName()))
                            && args != null && args.length >= 1 && args[0] instanceof ObsFilter f) {
                        obsFilters.add(f);
                        if (f.getCQLFilter() != null && "select".equals(method.getName())) {
                            // Rebuild ObsFilter without CQL before delegating to H2 MVStore and emulate normalizedValue filter
                            ObsFilter.Builder strippedBuilder = new ObsFilter.Builder();
                            if (f.getDataStreamFilter() != null && f.getDataStreamFilter().getInternalIDs() != null) {
                                strippedBuilder.withDataStreams(f.getDataStreamFilter().getInternalIDs());
                            }
                            if (f.getPhenomenonTime() != null) {
                                strippedBuilder.withPhenomenonTime(f.getPhenomenonTime());
                            }
                            if (f.getResultTime() != null) {
                                strippedBuilder.withResultTime(f.getResultTime());
                            }
                            if (f.getLimit() < Long.MAX_VALUE) {
                                strippedBuilder.withLimit(f.getLimit());
                            }
                            ObsFilter stripped = strippedBuilder.build();
                            String cql = f.getCQLFilter().toString();
                            Stream<org.sensorhub.api.data.IObsData> base = realObsStore.select(stripped);
                            return base.filter(obs -> matchesSimpleNormalizedValueCql(obs, cql));
                        }
                    }
                    return method.invoke(realObsStore, args);
                });
        return (IObsSystemDatabase) Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getCommandStatusStore" -> recStatusStore;
                    case "getObservationStore" -> recObsStore;
                    default -> method.invoke(baseDb, args);
                });
    }

    private static boolean matchesSimpleNormalizedValueCql(org.sensorhub.api.data.IObsData obs, String cql) {
        if (obs == null || obs.getResult() == null) {
            return false;
        }
        try {
            VehicleOcrResult ocr = VehicleOcrResult.toVehicleOcrResult(obs.getResult());
            String norm = !ocr.getNormalizedValue().isBlank()
                    ? VehicleIncidentAggregator.normalizeVehicleId(ocr.getNormalizedValue())
                    : VehicleIncidentAggregator.normalizeVehicleId(ocr.getValue());
            int q1 = cql.indexOf('\'');
            int q2 = cql.lastIndexOf('\'');
            if (q1 < 0 || q2 <= q1) {
                return true;
            }
            String pattern = cql.substring(q1 + 1, q2);
            if (cql.contains("LIKE")) {
                if (pattern.startsWith("%") && pattern.endsWith("%")) {
                    return norm.contains(pattern.substring(1, pattern.length() - 1));
                }
                if (pattern.endsWith("%")) {
                    return norm.startsWith(pattern.substring(0, pattern.length() - 1));
                }
                return norm.equals(pattern);
            }
            return norm.equals(pattern);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static IObsSystemDatabase stubCommandOnlyDb(int dbNum, ICommandStatusStore cmdStatusStore) {
        ICommandStore cmdStore = (ICommandStore) Proxy.newProxyInstance(
                ICommandStore.class.getClassLoader(),
                new Class<?>[]{ICommandStore.class},
                (proxy, method, args) -> "getStatusReports".equals(method.getName()) ? cmdStatusStore : null);
        return (IObsSystemDatabase) Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getDatabaseNum" -> dbNum;
                    case "getCommandStore" -> cmdStore;
                    case "getCommandStatusStore" -> cmdStatusStore;
                    default -> null;
                });
    }

    private static IDatabaseRegistry mockRegistry(
            List<IObsSystemDatabase> obsDbs,
            FederatedDatabase fedDb
    ) {
        Map<Integer, IObsSystemDatabase> byNum = new LinkedHashMap<>();
        for (IObsSystemDatabase d : obsDbs) {
            if (d != null && d.getDatabaseNum() != null) {
                byNum.put(d.getDatabaseNum(), d);
            }
        }
        return (IDatabaseRegistry) Proxy.newProxyInstance(
                IDatabaseRegistry.class.getClassLoader(),
                new Class<?>[]{IDatabaseRegistry.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getObsSystemDatabases" -> obsDbs;
                    case "getObsDatabaseByNum" -> byNum.get((Integer) args[0]);
                    case "getFederatedDatabase" -> fedDb;
                    default -> null;
                });
    }

    /**
     * Test double tracking stream {@code onClose} invocations and supporting simulated failures,
     * non-Stream returns, and iterator initialization exceptions.
     */
    public static final class TrackingPushdownStore extends EmptyCommandStatusStore {
        final Map<BigId, ICommandStatus> statuses = new LinkedHashMap<>();
        final List<AtomicBoolean> fieldScopedClosedFlags = new ArrayList<>();
        final List<AtomicBoolean> resultTextClosedFlags = new ArrayList<>();
        boolean throwOnFieldScoped = false;
        boolean throwOnFieldScopedIterator = false;
        boolean returnNullOnResultText = false;

        TrackingPushdownStore(BigId id, ICommandStatus status) {
            statuses.put(id, status);
        }

        public Stream<Map.Entry<BigId, ICommandStatus>> selectEntriesMatchingNormalizedJsonField(
                CommandStatusFilter filter,
                String jsonFieldName,
                String normalizedAlnumToken,
                boolean orderedNewestFirst,
                int maxRows
        ) {
            if (throwOnFieldScoped) {
                throw new IllegalStateException("Simulated field-scoped error");
            }
            AtomicBoolean closed = new AtomicBoolean(false);
            fieldScopedClosedFlags.add(closed);
            if (throwOnFieldScopedIterator) {
                @SuppressWarnings("unchecked")
                Stream<Map.Entry<BigId, ICommandStatus>> throwingStream = (Stream<Map.Entry<BigId, ICommandStatus>>) Proxy.newProxyInstance(
                        Stream.class.getClassLoader(),
                        new Class<?>[]{Stream.class},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "filter", "map" -> proxy;
                            case "iterator" -> throw new IllegalStateException("Simulated iterator init failure");
                            case "close" -> {
                                closed.set(true);
                                yield null;
                            }
                            default -> null;
                        });
                return throwingStream;
            }
            return statuses.entrySet().stream()
                    .sorted(Comparator.comparing(
                            (Map.Entry<BigId, ICommandStatus> e) -> e.getValue().getReportTime()).reversed())
                    .toList()
                    .stream()
                    .onClose(() -> closed.set(true));
        }

        public Stream<Map.Entry<BigId, ICommandStatus>> selectEntriesMatchingResultText(
                CommandStatusFilter filter,
                String normalizedAlnumToken,
                boolean orderedNewestFirst,
                int maxRows
        ) {
            if (returnNullOnResultText) {
                return null;
            }
            AtomicBoolean closed = new AtomicBoolean(false);
            resultTextClosedFlags.add(closed);
            return statuses.entrySet().stream()
                    .toList()
                    .stream()
                    .onClose(() -> closed.set(true));
        }

        @Override
        public Stream<Map.Entry<BigId, ICommandStatus>> selectEntries(
                CommandStatusFilter filter,
                Set<CommandStatusField> fields
        ) {
            return statuses.entrySet().stream();
        }
    }
}
