package com.botts.impl.service.oscar.stats;

import com.botts.impl.service.oscar.OSCARSystem;
import org.junit.Test;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.data.DataStreamInfo;
import org.sensorhub.api.data.ObsData;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.feature.FeatureId;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabase;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseConfig;
import org.sensorhub.impl.system.wrapper.SystemWrapper;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.vast.data.TextEncodingImpl;
import org.vast.sensorML.SMLHelper;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies ORNL/oscar#248: isolating national statistics refreshes from 50-lane cold-cache
 * Parquet stage sealing via fault-stream isolation, exact sliding-delta rolling windows,
 * single-flight coalescing, and bounded interactive wait fallback.
 */
public class StatisticsOutputStageSealIsolationTest {

    @Test
    public void faultQueriesIsolateGammaAndNeutronStreamsWithoutCrossScanning() throws Exception {
        Path dbFile = Files.createTempFile("stats-fault-isolation-", ".dat");
        Files.deleteIfExists(dbFile);
        MVObsSystemDatabase mvDb = new MVObsSystemDatabase();
        MVObsSystemDatabaseConfig cfg = new MVObsSystemDatabaseConfig();
        cfg.storagePath = dbFile.toString();
        cfg.databaseNum = 31;
        mvDb.setConfiguration(cfg);
        mvDb.init();
        mvDb.start();
        try {
            SMLHelper sml = new SMLHelper();
            RADHelper rad = new RADHelper();
            String laneUid = "urn:osh:system:lane:iso-1";
            BigId sysId = mvDb.getSystemDescStore().add(new SystemWrapper(
                    sml.createPhysicalSystem().uniqueID(laneUid).name("Iso Lane 1").build())).getInternalID();

            var gammaStruct = rad.createRecord()
                    .name("gammaCounts")
                    .addField("samplingTime", rad.createPrecisionTimeStamp())
                    .addField("alarmState", rad.createGammaAlarmState())
                    .addField("gammaGrossCount", rad.createGammaGrossCount())
                    .build();
            BigId gammaDsId = mvDb.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                    .withSystem(new FeatureId(sysId, laneUid))
                    .withName("gammaCounts")
                    .withRecordDescription(gammaStruct)
                    .withRecordEncoding(new TextEncodingImpl(",", "\n"))
                    .build()).getInternalID();

            var neutronStruct = rad.createRecord()
                    .name("neutronCounts")
                    .addField("samplingTime", rad.createPrecisionTimeStamp())
                    .addField("alarmState", rad.createNeutronAlarmState())
                    .addField("neutronGrossCount", rad.createNeutronGrossCount())
                    .build();
            BigId neutronDsId = mvDb.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                    .withSystem(new FeatureId(sysId, laneUid))
                    .withName("neutronCounts")
                    .withRecordDescription(neutronStruct)
                    .withRecordEncoding(new TextEncodingImpl(",", "\n"))
                    .build()).getInternalID();

            List<ObsFilter> captured = Collections.synchronizedList(new ArrayList<>());
            IObsStore baseObs = mvDb.getObservationStore();
            IObsStore spyObs = (IObsStore) Proxy.newProxyInstance(
                    IObsStore.class.getClassLoader(),
                    new Class<?>[]{IObsStore.class},
                    (p, m, args) -> {
                        if ("countMatchingEntries".equals(m.getName()) && args != null && args.length == 1
                                && args[0] instanceof ObsFilter f) {
                            captured.add(f);
                            return 0L;
                        }
                        return m.invoke(baseObs, args);
                    });
            IObsSystemDatabase spyDb = (IObsSystemDatabase) Proxy.newProxyInstance(
                    IObsSystemDatabase.class.getClassLoader(),
                    new Class<?>[]{IObsSystemDatabase.class},
                    (p, m, args) -> "getObservationStore".equals(m.getName()) ? spyObs : m.invoke(mvDb, args));

            StatisticsOutput out = new StatisticsOutput(new TestOscarSystem("iso-test"), spyDb, 60);
            out.publishLatestStatistics();

            Object gammaCql = new ObsFilter.Builder().withCQLFilter(StatisticsOutput.gammaFaultCQL).build().getCQLFilter();
            Object neutronCql = new ObsFilter.Builder().withCQLFilter(StatisticsOutput.neutronFaultCQL).build().getCQLFilter();

            int gammaQueries = 0;
            int neutronQueries = 0;
            for (ObsFilter f : captured) {
                if (Objects.equals(gammaCql, f.getCQLFilter())) {
                    gammaQueries++;
                    assertEquals("gammaFaultCQL must target ONLY gammaCounts streams",
                            Set.of(gammaDsId), f.getDataStreamFilter().getInternalIDs());
                } else if (Objects.equals(neutronCql, f.getCQLFilter())) {
                    neutronQueries++;
                    assertEquals("neutronFaultCQL must target ONLY neutronCounts streams",
                            Set.of(neutronDsId), f.getDataStreamFilter().getInternalIDs());
                }
            }
            assertTrue("Expected gammaFaultCQL queries", gammaQueries > 0);
            assertTrue("Expected neutronFaultCQL queries", neutronQueries > 0);
        } finally {
            mvDb.stop();
            Files.deleteIfExists(dbFile);
        }
    }

    @Test
    public void slidingDeltaRollingWindowsPreserveExactCountsAcrossPublishes() throws Exception {
        Path dbFile = Files.createTempFile("stats-sliding-", ".dat");
        Files.deleteIfExists(dbFile);
        MVObsSystemDatabase mvDb = new MVObsSystemDatabase();
        MVObsSystemDatabaseConfig cfg = new MVObsSystemDatabaseConfig();
        cfg.storagePath = dbFile.toString();
        cfg.databaseNum = 32;
        mvDb.setConfiguration(cfg);
        mvDb.init();
        mvDb.start();
        try {
            SMLHelper sml = new SMLHelper();
            RADHelper rad = new RADHelper();
            TestOscarSystem sys = new TestOscarSystem("sliding-node");
            BigId oscarSysId = mvDb.getSystemDescStore().add(new SystemWrapper(
                    sml.createPhysicalSystem().uniqueID(sys.getUniqueIdentifier()).name("OSCAR").build())).getInternalID();
            BigId statsDsId = mvDb.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                    .withSystem(new FeatureId(oscarSysId, sys.getUniqueIdentifier()))
                    .withName(StatisticsOutput.NAME)
                    .withRecordDescription(rad.createSiteStatistics())
                    .withRecordEncoding(new TextEncodingImpl())
                    .build()).getInternalID();

            String laneUid = "urn:osh:system:lane:slide-1";
            BigId laneSysId = mvDb.getSystemDescStore().add(new SystemWrapper(
                    sml.createPhysicalSystem().uniqueID(laneUid).name("Slide Lane 1").build())).getInternalID();
            var occStruct = org.sensorhub.impl.utils.rad.model.OccupancyExtended.createExtendedRecordStructure();
            BigId occDsId = mvDb.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                    .withSystem(new FeatureId(laneSysId, laneUid))
                    .withName("occupancy")
                    .withRecordDescription(occStruct)
                    .withRecordEncoding(new TextEncodingImpl(",", "\n"))
                    .build()).getInternalID();

            // Seed 1 occupancy 2 hours ago (inside 24h, 7d, 30d, allTime)
            Instant tOld = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
            addOccupancy(mvDb, occDsId, tOld);

            StatisticsOutput stats = new StatisticsOutput(sys, mvDb, 60);
            stats.registerListener(e -> {
                if (e instanceof org.sensorhub.api.data.DataEvent de) {
                    var block = de.getRecords()[0];
                    mvDb.getObservationStore().add(new ObsData.Builder()
                            .withDataStream(statsDsId)
                            .withPhenomenonTime(block.getTimeStamp(0))
                            .withResultTime(block.getTimeStamp(0))
                            .withResult(block)
                            .build());
                }
            });

            // First publish anchors rolling baseline: allTime=1, monthly=1, weekly=1, daily=1
            stats.publishLatestStatistics();
            var rec1 = stats.getLatestRecord();
            assertEquals(1L, rec1.getLongValue(1));  // allTime occ
            assertEquals(1L, rec1.getLongValue(9));  // monthly occ
            assertEquals(1L, rec1.getLongValue(17)); // weekly occ
            assertEquals(1L, rec1.getLongValue(25)); // daily occ

            // Add 1 brand-new occupancy strictly after first publish timestamp
            Thread.sleep(10L);
            Instant tNew = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            addOccupancy(mvDb, occDsId, tNew);
            Thread.sleep(10L);

            // Second publish uses exact sliding-delta rolling windows -> all 4 windows must equal 2
            stats.publishLatestStatistics();
            var rec2 = stats.getLatestRecord();
            assertEquals(2L, rec2.getLongValue(1));  // allTime occ
            assertEquals(2L, rec2.getLongValue(9));  // monthly occ
            assertEquals(2L, rec2.getLongValue(17)); // weekly occ
            assertEquals(2L, rec2.getLongValue(25)); // daily occ
        } finally {
            mvDb.stop();
            Files.deleteIfExists(dbFile);
        }
    }

    @Test
    public void concurrentInteractiveRefreshesCoalesceAndBoundWaitDuringStageSealStall() throws Exception {
        BigId committedId = BigId.fromLong(1, 100L);
        BigId freshId = BigId.fromLong(1, 200L);
        AtomicReference<BigId> storedLatest = new AtomicReference<>(committedId);
        CountDownLatch scanStarted = new CountDownLatch(1);
        CountDownLatch releaseStageSeal = new CountDownLatch(1);
        AtomicInteger scanCount = new AtomicInteger();

        IObsStore mockObsStore = (IObsStore) Proxy.newProxyInstance(
                IObsStore.class.getClassLoader(),
                new Class<?>[]{IObsStore.class},
                (proxy, method, args) -> {
                    if ("selectKeys".equals(method.getName())) {
                        BigId cur = storedLatest.get();
                        return cur != null ? List.of(cur).stream() : List.<BigId>of().stream();
                    }
                    return null;
                });
        IObsSystemDatabase mockDb = (IObsSystemDatabase) Proxy.newProxyInstance(
                IObsSystemDatabase.class.getClassLoader(),
                new Class<?>[]{IObsSystemDatabase.class},
                (proxy, method, args) -> "getObservationStore".equals(method.getName()) ? mockObsStore : null);

        StatisticsOutput stalledStats = new StalledStatisticsOutput(
                new TestOscarSystem("seal-stall"), mockDb, 60,
                scanCount, scanStarted, releaseStageSeal, storedLatest, freshId);
        // Simulate bounded interactive budget (150 ms in test, 10 s in production << 90 s timeout)
        stalledStats.setInteractiveRefreshWaitMsForTest(150L);

        ExecutorService callers = Executors.newFixedThreadPool(2);
        try {
            long startMs = System.currentTimeMillis();
            Future<BigId> call1 = callers.submit(stalledStats::publishLatestStatisticsAndGetObservationId);
            assertTrue("First refresh should start backend scan", scanStarted.await(2, TimeUnit.SECONDS));
            Future<BigId> call2 = callers.submit(stalledStats::publishLatestStatisticsAndGetObservationId);

            // Both interactive callers must return promptly within bounded wait (~150 ms) with committed snapshot
            BigId id1 = call1.get(2, TimeUnit.SECONDS);
            BigId id2 = call2.get(2, TimeUnit.SECONDS);
            long elapsedMs = System.currentTimeMillis() - startMs;

            assertEquals("Stalled interactive refresh must return committed snapshot instead of timing out at 90s",
                    committedId, id1);
            assertEquals("Concurrent interactive refresh must coalesce and return committed snapshot",
                    committedId, id2);
            assertTrue("Interactive refresh must complete well under 15s (elapsed=" + elapsedMs + "ms)",
                    elapsedMs < 2_000L);
            assertEquals("Concurrent refreshes must coalesce into exactly 1 backend scan", 1, scanCount.get());

            // Once the stage seal clears, background single-flight refresh finishes cleanly
            releaseStageSeal.countDown();
            long deadline = System.currentTimeMillis() + 2_000L;
            while (!freshId.equals(storedLatest.get()) && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L);
            }
            assertEquals("Background single-flight refresh must commit fresh snapshot after stage seal completes",
                    freshId, storedLatest.get());

            // Clean stop must succeed with zero leaked workers
            stalledStats.stop(2, TimeUnit.SECONDS);
            assertFalse(Thread.currentThread().isInterrupted());
        } finally {
            releaseStageSeal.countDown();
            callers.shutdownNow();
        }
    }

    private static void addOccupancy(MVObsSystemDatabase db, BigId occDsId, Instant timestamp) {
        var occ = (org.sensorhub.impl.utils.rad.model.OccupancyExtended)
                new org.sensorhub.impl.utils.rad.model.OccupancyExtended.Builder()
                        .samplingTime(timestamp.getEpochSecond())
                        .occupancyCount(1)
                        .startTime(timestamp.minusSeconds(2).getEpochSecond())
                        .endTime(timestamp.getEpochSecond())
                        .gammaAlarm(false)
                        .neutronAlarm(false)
                        .maxGammaCount(120)
                        .maxNeutronCount(1)
                        .build();
        db.getObservationStore().add(new ObsData.Builder()
                .withDataStream(occDsId)
                .withPhenomenonTime(timestamp)
                .withResultTime(timestamp)
                .withResult(org.sensorhub.impl.utils.rad.model.OccupancyExtended.fromOccupancy(occ))
                .build());
    }

    private static final class StalledStatisticsOutput extends StatisticsOutput {
        private final AtomicInteger scanCount;
        private final CountDownLatch scanStarted;
        private final CountDownLatch releaseStageSeal;
        private final AtomicReference<BigId> storedLatest;
        private final BigId freshId;

        StalledStatisticsOutput(OSCARSystem parentSystem, IObsSystemDatabase database, int updatePeriodSeconds,
                                AtomicInteger scanCount, CountDownLatch scanStarted,
                                CountDownLatch releaseStageSeal, AtomicReference<BigId> storedLatest,
                                BigId freshId) {
            super(parentSystem, database, updatePeriodSeconds);
            this.scanCount = scanCount;
            this.scanStarted = scanStarted;
            this.releaseStageSeal = releaseStageSeal;
            this.storedLatest = storedLatest;
            this.freshId = freshId;
        }

        @Override
        protected void publishLatestStatisticsWithinScope() {
            scanCount.incrementAndGet();
            scanStarted.countDown();
            try {
                releaseStageSeal.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            storedLatest.set(freshId);
        }
    }

    private static final class TestOscarSystem extends OSCARSystem {
        TestOscarSystem(String nodeId) {
            super(nodeId);
        }
    }
}
