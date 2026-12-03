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

package com.botts.impl.service.oscar.reports.helpers;

import com.botts.impl.service.oscar.OSCARServiceModule;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import org.geotools.api.filter.Filter;
import org.junit.Test;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.command.ICommandResult;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.common.IdEncoder;
import org.sensorhub.api.common.IdEncoders;
import org.sensorhub.api.data.DataStreamInfo;
import org.sensorhub.api.data.IDataStreamInfo;
import org.sensorhub.api.data.IObsData;
import org.sensorhub.api.data.ObsData;
import org.sensorhub.api.database.IDatabaseRegistry;
import org.sensorhub.api.database.IFederatedDatabase;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.command.ICommandStatusStore;
import org.sensorhub.api.datastore.obs.DataStreamKey;
import org.sensorhub.api.datastore.obs.EmptyObsStore;
import org.sensorhub.api.datastore.obs.IDataStreamStore;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.datastore.system.ISystemDescStore;
import org.sensorhub.api.feature.FeatureId;
import org.sensorhub.api.system.ISystemWithDesc;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.IsotopeAnalysis;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.WebIdAnalysis;
import org.sensorhub.impl.utils.rad.output.N42Output;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;
import org.vast.data.TextEncodingImpl;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies CQL summary-counter pushdown, single-batched {@code DataStreamStore} resolution,
 * and zero-observation short-circuiting in {@link ReportDataAggregator} against a CQL-capable
 * tiered observation store.
 */
public class ReportDataAggregatorPushdownTest {

    private record CountKey(BigId dsId, String cql) {}

    /** Concrete store whose class name simulates a CQL-capable tiered PostGIS store. */
    private static final class TieredCqlTestObsStore extends EmptyObsStore {
        private final IDataStreamStore dsStore;
        private final Map<BigId, IDataStreamInfo> streams;
        private final Map<CountKey, Long> counts;
        private final List<IObsData> streamedObservations;
        private final Map<BigId, IObsData> streamedEntryObservations;
        private final List<ObsFilter> capturedSelectFilters;
        private final List<ObsFilter> capturedCountFilters;
        private final AtomicInteger selectCalls;
        private final AtomicInteger countCalls;
        private final AtomicInteger getCalls;

        private TieredCqlTestObsStore(
                IDataStreamStore dsStore,
                Map<BigId, IDataStreamInfo> streams,
                Map<CountKey, Long> counts,
                List<IObsData> streamedObservations,
                Map<BigId, IObsData> streamedEntryObservations,
                List<ObsFilter> capturedSelectFilters,
                List<ObsFilter> capturedCountFilters,
                AtomicInteger selectCalls,
                AtomicInteger countCalls,
                AtomicInteger getCalls) {
            this.dsStore = dsStore;
            this.streams = streams;
            this.counts = counts;
            this.streamedObservations = streamedObservations;
            this.streamedEntryObservations = streamedEntryObservations;
            this.capturedSelectFilters = capturedSelectFilters;
            this.capturedCountFilters = capturedCountFilters;
            this.selectCalls = selectCalls;
            this.countCalls = countCalls;
            this.getCalls = getCalls;
        }

        @Override
        public IDataStreamStore getDataStreams() {
            return dsStore;
        }

        @Override
        public Stream<IObsData> select(ObsFilter filter) {
            selectCalls.incrementAndGet();
            capturedSelectFilters.add(filter);
            if (!streamedObservations.isEmpty()) {
                return streamedObservations.stream();
            }
            if (!streamedEntryObservations.isEmpty()) {
                return filterEntries(filter).map(Map.Entry::getValue);
            }
            throw new AssertionError("CQL summary-counter pushdown should not stream raw observations");
        }

        @Override
        public Stream<Map.Entry<BigId, IObsData>> selectEntries(ObsFilter filter, Set<IObsStore.ObsField> fields) {
            selectCalls.incrementAndGet();
            capturedSelectFilters.add(filter);
            return filterEntries(filter);
        }

        @Override
        public IObsData get(Object key) {
            getCalls.incrementAndGet();
            return streamedEntryObservations.get(key);
        }

        private Stream<Map.Entry<BigId, IObsData>> filterEntries(ObsFilter filter) {
            Collection<BigId> dsIds = filter != null && filter.getDataStreamFilter() != null
                    ? filter.getDataStreamFilter().getInternalIDs()
                    : null;
            Collection<BigId> obsIds = filter != null ? filter.getInternalIDs() : null;
            var resultTime = filter != null ? filter.getResultTime() : null;
            return streamedEntryObservations.entrySet().stream()
                    .filter(e -> obsIds == null || obsIds.contains(e.getKey()))
                    .filter(e -> dsIds == null || dsIds.contains(e.getValue().getDataStreamID()))
                    .filter(e -> {
                        if (resultTime == null || e.getValue().getResultTime() == null) {
                            return true;
                        }
                        Instant rt = e.getValue().getResultTime();
                        return !rt.isBefore(resultTime.getMin()) && !rt.isAfter(resultTime.getMax());
                    });
        }

        @Override
        public long countMatchingEntries(ObsFilter filter) {
            countCalls.incrementAndGet();
            capturedCountFilters.add(filter);
            String cql = normalizeCql(filter.getCQLFilter());
            Collection<BigId> dsIds = filter.getDataStreamFilter() != null
                    && filter.getDataStreamFilter().getInternalIDs() != null
                    ? filter.getDataStreamFilter().getInternalIDs()
                    : streams.keySet();
            long sum = 0L;
            for (BigId id : dsIds) {
                sum += counts.getOrDefault(new CountKey(id, cql), 0L);
            }
            return sum;
        }

        private static String normalizeCql(Filter filter) {
            return filter == null ? "<ALL>" : filter.toString();
        }
    }

    private static final class Fixture {
        final OSCARServiceModule module;
        final AtomicInteger dataStreamSelectCalls = new AtomicInteger(0);
        final AtomicInteger obsSelectCalls = new AtomicInteger(0);
        final AtomicInteger obsCountCalls = new AtomicInteger(0);
        final AtomicInteger obsGetCalls = new AtomicInteger(0);
        final Map<BigId, IDataStreamInfo> streams = new LinkedHashMap<>();
        final Map<BigId, BigId> parentBySystemId = new HashMap<>();
        final Map<BigId, String> uidBySystemId = new HashMap<>();
        final Map<CountKey, Long> counts = new HashMap<>();
        final List<IObsData> streamedObservations = new ArrayList<>();
        final Map<BigId, IObsData> streamedEntryObservations = new LinkedHashMap<>();
        final List<ObsFilter> capturedSelectFilters = new ArrayList<>();
        final List<ObsFilter> capturedCountFilters = new ArrayList<>();
        final List<ICommandStatus> commandStatuses = new ArrayList<>();

        Fixture() {
            IDataStreamStore dsStore = (IDataStreamStore) Proxy.newProxyInstance(
                    IDataStreamStore.class.getClassLoader(),
                    new Class<?>[]{IDataStreamStore.class},
                    (proxy, method, args) -> {
                        if ("selectEntries".equals(method.getName())) {
                            dataStreamSelectCalls.incrementAndGet();
                            return streams.entrySet().stream()
                                    .map(e -> (Map.Entry<DataStreamKey, IDataStreamInfo>)
                                            new AbstractMap.SimpleImmutableEntry<>(new DataStreamKey(e.getKey()), e.getValue()));
                        }
                        if ("get".equals(method.getName()) && args != null && args.length == 1) {
                            return streams.get(((DataStreamKey) args[0]).getInternalID());
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });

            ISystemDescStore sysStore = (ISystemDescStore) Proxy.newProxyInstance(
                    ISystemDescStore.class.getClassLoader(),
                    new Class<?>[]{ISystemDescStore.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getParent" -> parentBySystemId.get((BigId) args[0]);
                        case "getCurrentVersion" -> {
                            String uid = uidBySystemId.get((BigId) args[0]);
                            if (uid == null)
                                yield null;
                            yield (ISystemWithDesc) Proxy.newProxyInstance(
                                    ISystemWithDesc.class.getClassLoader(),
                                    new Class<?>[]{ISystemWithDesc.class},
                                    (p, m, a) -> "getUniqueIdentifier".equals(m.getName()) ? uid : null);
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });

            ICommandStatusStore cmdStatusStore = (ICommandStatusStore) Proxy.newProxyInstance(
                    ICommandStatusStore.class.getClassLoader(),
                    new Class<?>[]{ICommandStatusStore.class},
                    (proxy, method, args) -> "select".equals(method.getName())
                            ? commandStatuses.stream()
                            : null);

            TieredCqlTestObsStore obsStore = new TieredCqlTestObsStore(
                    dsStore, streams, counts, streamedObservations, streamedEntryObservations,
                    capturedSelectFilters, capturedCountFilters,
                    obsSelectCalls, obsCountCalls, obsGetCalls);

            IFederatedDatabase db = (IFederatedDatabase) Proxy.newProxyInstance(
                    IFederatedDatabase.class.getClassLoader(),
                    new Class<?>[]{IFederatedDatabase.class, IObsSystemDatabase.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getDatabaseNum" -> 1;
                        case "getObservationStore" -> obsStore;
                        case "getDataStreamStore" -> dsStore;
                        case "getSystemDescStore" -> sysStore;
                        case "getCommandStatusStore" -> cmdStatusStore;
                        default -> null;
                    });

            IDatabaseRegistry registry = (IDatabaseRegistry) Proxy.newProxyInstance(
                    IDatabaseRegistry.class.getClassLoader(),
                    new Class<?>[]{IDatabaseRegistry.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getFederatedDatabase" -> db;
                        case "getObsSystemDatabases" -> List.of(db);
                        default -> null;
                    });

            IdEncoder obsEncoder = (IdEncoder) Proxy.newProxyInstance(
                    IdEncoder.class.getClassLoader(),
                    new Class<?>[]{IdEncoder.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "encodeID" -> "obs-" + ((BigId) args[0]).getIdAsLong();
                        case "decodeID" -> {
                            String enc = (String) args[0];
                            if (enc != null && enc.startsWith("obs-")) {
                                yield BigId.fromLong(1, Long.parseLong(enc.substring(4)));
                            }
                            yield null;
                        }
                        default -> null;
                    });

            IdEncoders idEncoders = (IdEncoders) Proxy.newProxyInstance(
                    IdEncoders.class.getClassLoader(),
                    new Class<?>[]{IdEncoders.class},
                    (proxy, method, args) -> "getObsIdEncoder".equals(method.getName()) ? obsEncoder : null);

            ISensorHub hub = (ISensorHub) Proxy.newProxyInstance(
                    ISensorHub.class.getClassLoader(),
                    new Class<?>[]{ISensorHub.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getDatabaseRegistry" -> registry;
                        case "getIdEncoders" -> idEncoders;
                        default -> null;
                    });

            this.module = new OSCARServiceModule();
            this.module.setParentHub(hub);
        }

        void registerLaneWithChildRpm(BigId laneSysId, String laneUid, BigId rpmSysId, String rpmUid) {
            uidBySystemId.put(laneSysId, laneUid);
            uidBySystemId.put(rpmSysId, rpmUid);
            parentBySystemId.put(rpmSysId, laneSysId);
        }

        void addStream(BigId dsId, BigId ownerSysId, String ownerUid, String name, DataComponent struct) {
            IDataStreamInfo info = new DataStreamInfo.Builder()
                    .withName(name)
                    .withSystem(new FeatureId(ownerSysId, ownerUid))
                    .withRecordDescription(struct)
                    .withRecordEncoding(new TextEncodingImpl(",", "\n"))
                    .build();
            streams.put(dsId, info);
        }

        void setCount(BigId dsId, String cql, long value) {
            try {
                Filter parsed = (cql == null || cql.isBlank()) ? null : ObsFilter.parseCqlFilter(cql);
                counts.put(new CountKey(dsId, TieredCqlTestObsStore.normalizeCql(parsed)), value);
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid test CQL: " + cql, e);
            }
        }
    }

    private static DataComponent occupancyStruct() {
        return new OccupancyOutput<>(new SensorSystem()).getRecordDescription();
    }

    private static DataComponent tamperStruct() {
        RADHelper h = new RADHelper();
        return h.createRecord()
                .name("tamper")
                .addField("samplingTime", h.createPrecisionTimeStamp())
                .addField("tamperStatus", h.createTamperStatus())
                .build();
    }

    private static DataComponent faultStruct() {
        RADHelper h = new RADHelper();
        return h.createRecord()
                .name("gamma")
                .addField("samplingTime", h.createPrecisionTimeStamp())
                .addField("alarmState", h.createCategory()
                        .name("alarmState")
                        .definition(RADHelper.DEF_ALARM)
                        .build())
                .build();
    }

    @Test
    public void aggregateScopeMetricsUsesSummaryCounterPushdownWithSingleDataStreamQuery() {
        Fixture f = new Fixture();
        BigId lane1Sys = BigId.fromLong(1, 10L);
        BigId rpm1Sys = BigId.fromLong(1, 11L);
        String lane1Uid = "urn:osh:system:lane:Lane1";
        f.registerLaneWithChildRpm(lane1Sys, lane1Uid, rpm1Sys, "urn:osh:sensor:rapiscan:Lane1");

        BigId occDs = BigId.fromLong(1, 100L);
        BigId tamperDs = BigId.fromLong(1, 101L);
        BigId faultDs = BigId.fromLong(1, 102L);
        f.addStream(occDs, rpm1Sys, "urn:osh:sensor:rapiscan:Lane1", OccupancyOutput.NAME, occupancyStruct());
        f.addStream(tamperDs, rpm1Sys, "urn:osh:sensor:rapiscan:Lane1", "tamper", tamperStruct());
        f.addStream(faultDs, rpm1Sys, "urn:osh:sensor:rapiscan:Lane1", "gamma", faultStruct());

        String emlCql = "(" + Utils.anyOccupancyAlarmCQL + ") AND adjudicatedIdsCount > 0 AND adjudicatedIds = '"
                + Adjudication.EML_NON_THREAT_MARKER + "'";
        f.setCount(occDs, null, 1200L);
        f.setCount(occDs, Utils.anyOccupancyAlarmCQL, 15L);
        f.setCount(occDs, Utils.gammaAlarmCQL, 10L);
        f.setCount(occDs, Utils.neutronAlarmCQL, 3L);
        f.setCount(occDs, Utils.gammaNeutronAlarmCQL, 2L);
        f.setCount(occDs, "adjudicatedIdsCount > 0", 7L);
        f.setCount(occDs, emlCql, 4L);
        f.setCount(tamperDs, Utils.tamperCQL, 2L);
        f.setCount(faultDs, Utils.faultCQL, 6L);
        f.setCount(faultDs, Utils.gammaHighFaultCQL, 2L);
        f.setCount(faultDs, Utils.gammaLowFaultCQL, 1L);
        f.setCount(faultDs, Utils.neutronFaultCQL, 1L);
        f.setCount(faultDs, Utils.extendedOccupancyFaultCQL, 2L);

        assertTrue(ReportDataAggregator.supportsCqlCountPushdown(f.module, Set.of(occDs)));

        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        Instant end = Instant.parse("2026-12-31T23:59:59Z");
        ReportDataAggregator.ObservationMetrics metrics =
                ReportDataAggregator.aggregateScopeMetrics(f.module, lane1Uid, start, end);

        assertEquals("Scoped report must resolve all datastreams in one query", 1, f.dataStreamSelectCalls.get());
        assertEquals("CQL summary-counter pushdown must stream zero raw observations", 0, f.obsSelectCalls.get());
        assertEquals(1200L, metrics.totalOccupancies);
        assertEquals(10L, metrics.gammaAlarm);
        assertEquals(3L, metrics.neutronAlarm);
        assertEquals(2L, metrics.gammaNeutronAlarm);
        assertEquals(4L, metrics.emlSuppressed);
        assertEquals(2L, metrics.tamper);
        assertEquals(2L, metrics.gammaHighFault);
        assertEquals(1L, metrics.gammaLowFault);
        assertEquals(1L, metrics.neutronHighFault);
        assertEquals(2L, metrics.extendedOccupancyFault);
    }

    @Test
    public void aggregateMetricsByLaneBatchesDataStreamResolutionAcrossLanesAndSkipsQuietLanes() {
        Fixture f = new Fixture();
        String lane1 = "urn:osh:system:lane:Lane1";
        String lane2 = "urn:osh:system:lane:Lane2";
        String lane3 = "urn:osh:system:lane:Lane3";

        f.registerLaneWithChildRpm(BigId.fromLong(1, 10L), lane1, BigId.fromLong(1, 11L), "urn:osh:sensor:rapiscan:Lane1");
        f.registerLaneWithChildRpm(BigId.fromLong(1, 20L), lane2, BigId.fromLong(1, 21L), "urn:osh:sensor:rapiscan:Lane2");
        f.registerLaneWithChildRpm(BigId.fromLong(1, 30L), lane3, BigId.fromLong(1, 31L), "urn:osh:sensor:rapiscan:Lane3");

        BigId occ1 = BigId.fromLong(1, 100L);
        BigId occ2 = BigId.fromLong(1, 200L);
        BigId occ3 = BigId.fromLong(1, 300L);
        BigId fault1 = BigId.fromLong(1, 102L);
        BigId fault2 = BigId.fromLong(1, 202L);

        f.addStream(occ1, BigId.fromLong(1, 11L), "urn:osh:sensor:rapiscan:Lane1", OccupancyOutput.NAME, occupancyStruct());
        f.addStream(occ2, BigId.fromLong(1, 21L), "urn:osh:sensor:rapiscan:Lane2", OccupancyOutput.NAME, occupancyStruct());
        f.addStream(occ3, BigId.fromLong(1, 31L), "urn:osh:sensor:rapiscan:Lane3", OccupancyOutput.NAME, occupancyStruct());
        f.addStream(fault1, BigId.fromLong(1, 11L), "urn:osh:sensor:rapiscan:Lane1", "gamma", faultStruct());
        f.addStream(fault2, BigId.fromLong(1, 21L), "urn:osh:sensor:rapiscan:Lane2", "gamma", faultStruct());

        // Lane 1 active; Lane 2 has occupancies but zero alarms/faults; Lane 3 completely quiet.
        f.setCount(occ1, null, 50L);
        f.setCount(occ1, Utils.anyOccupancyAlarmCQL, 3L);
        f.setCount(occ1, Utils.gammaAlarmCQL, 2L);
        f.setCount(occ1, Utils.neutronAlarmCQL, 1L);
        f.setCount(occ1, Utils.gammaNeutronAlarmCQL, 0L);
        f.setCount(occ1, "adjudicatedIdsCount > 0", 0L);
        f.setCount(occ2, null, 80L);
        f.setCount(occ3, null, 0L);
        f.setCount(fault1, Utils.faultCQL, 1L);
        f.setCount(fault1, Utils.gammaHighFaultCQL, 1L);

        Instant start = Instant.parse("2026-06-01T00:00:00Z");
        Instant end = Instant.parse("2026-06-30T23:59:59Z");
        Map<String, ReportDataAggregator.ObservationMetrics> byLane =
                ReportDataAggregator.aggregateMetricsByLane(f.module, List.of(lane1, lane2, lane3), start, end);

        assertEquals("Batched lane aggregation must execute 1 DataStreamStore query across all lanes",
                1, f.dataStreamSelectCalls.get());
        assertEquals("CQL summary-counter pushdown must stream zero raw observations",
                0, f.obsSelectCalls.get());

        assertEquals(50L, byLane.get(lane1).totalOccupancies);
        assertEquals(2L, byLane.get(lane1).gammaAlarm);
        assertEquals(1L, byLane.get(lane1).neutronAlarm);
        assertEquals(1L, byLane.get(lane1).gammaHighFault);

        assertEquals(80L, byLane.get(lane2).totalOccupancies);
        assertEquals(0L, byLane.get(lane2).gammaAlarm);
        assertEquals(0L, byLane.get(lane2).gammaHighFault);

        assertEquals(0L, byLane.get(lane3).totalOccupancies);
    }

    @Test
    public void aggregateDailyEventMetricsShortCircuitsZeroWindowsWithoutStreamingOrRepeatedMetadataLookups() {
        Fixture f = new Fixture();
        String lane1 = "urn:osh:system:lane:Lane1";
        f.registerLaneWithChildRpm(BigId.fromLong(1, 10L), lane1, BigId.fromLong(1, 11L), "urn:osh:sensor:rapiscan:Lane1");

        BigId occ1 = BigId.fromLong(1, 100L);
        BigId fault1 = BigId.fromLong(1, 102L);
        BigId tamper1 = BigId.fromLong(1, 103L);
        f.addStream(occ1, BigId.fromLong(1, 11L), "urn:osh:sensor:rapiscan:Lane1", OccupancyOutput.NAME, occupancyStruct());
        f.addStream(fault1, BigId.fromLong(1, 11L), "urn:osh:sensor:rapiscan:Lane1", "gamma", faultStruct());
        f.addStream(tamper1, BigId.fromLong(1, 11L), "urn:osh:sensor:rapiscan:Lane1", "tamper", tamperStruct());

        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        Instant end = Instant.parse("2026-01-31T23:59:59Z");

        Map<String, ReportDataAggregator.ObservationMetrics> alarmDays =
                ReportDataAggregator.aggregateDailyEventMetrics(
                        f.module, lane1, start, end, EventReportType.ALARMS_OCCUPANCIES);
        assertEquals(31, alarmDays.size());
        assertEquals("Daily event report must resolve datastreams once for all 31 days",
                1, f.dataStreamSelectCalls.get());
        assertEquals("Zero-count window must skip observation streaming completely",
                0, f.obsSelectCalls.get());

        Map<String, ReportDataAggregator.ObservationMetrics> sohDays =
                ReportDataAggregator.aggregateDailyEventMetrics(
                        f.module, lane1, start, end, EventReportType.SOH);
        assertEquals(31, sohDays.size());
        assertEquals(2, f.dataStreamSelectCalls.get());
        assertEquals(0, f.obsSelectCalls.get());
    }

    @Test
    public void aggregateDailyEventMetricsTenYearRangeUsesSinglePassWithPhenomenonTimeBounds() {
        Fixture f = new Fixture();
        String lane1 = "urn:osh:system:lane:Lane1";
        f.registerLaneWithChildRpm(BigId.fromLong(1, 10L), lane1, BigId.fromLong(1, 11L), "urn:osh:sensor:rapiscan:Lane1");

        BigId occ1 = BigId.fromLong(1, 100L);
        f.addStream(occ1, BigId.fromLong(1, 11L), "urn:osh:sensor:rapiscan:Lane1", OccupancyOutput.NAME, occupancyStruct());
        f.setCount(occ1, null, 4L);

        Instant day1 = Instant.parse("2026-01-01T12:00:00Z");
        Instant day2 = Instant.parse("2030-07-04T08:15:00Z");
        Instant day3 = Instant.parse("2035-12-31T23:45:00Z");
        f.streamedObservations.add(buildOccupancyObs(occ1, day1, false, false, List.of()));
        f.streamedObservations.add(buildOccupancyObs(occ1, day1.plusSeconds(300), true, false, List.of()));
        f.streamedObservations.add(buildOccupancyObs(occ1, day2, true, true, List.of(Adjudication.EML_NON_THREAT_MARKER)));
        f.streamedObservations.add(buildOccupancyObs(occ1, day3, false, true, List.of()));

        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        Instant end = Instant.parse("2036-01-01T00:00:00Z");
        Map<String, ReportDataAggregator.ObservationMetrics> days =
                ReportDataAggregator.aggregateDailyEventMetrics(
                        f.module, lane1, start, end, EventReportType.ALARMS_OCCUPANCIES);

        assertEquals("10-year UTC range (including 2028 & 2032 leap days) spans 3652 days", 3652, days.size());
        assertEquals("Must not execute 3,652 per-day count queries; only 1 whole-window count pre-check",
                1, f.obsCountCalls.get());
        assertEquals("Must execute exactly 1 range scan over [start, end]", 1, f.obsSelectCalls.get());
        assertEquals(1, f.capturedSelectFilters.size());

        ObsFilter captured = f.capturedSelectFilters.get(0);
        assertNotNull("Filter must include resultTime range", captured.getResultTime());
        assertEquals(start, captured.getResultTime().getMin());
        assertEquals(end, captured.getResultTime().getMax());
        assertNotNull("Filter must include padded phenomenonTime bounds for Parquet partition pruning",
                captured.getPhenomenonTime());
        assertEquals(start.minus(Duration.ofHours(24)), captured.getPhenomenonTime().getMin());
        assertEquals(end.plus(Duration.ofHours(1)), captured.getPhenomenonTime().getMax());

        ReportDataAggregator.ObservationMetrics d1 = days.get("2026-01-01");
        assertEquals(2L, d1.totalOccupancies);
        assertEquals(1L, d1.gammaAlarm);
        assertEquals(0L, d1.neutronAlarm);
        assertEquals(0L, d1.gammaNeutronAlarm);
        assertEquals(0L, d1.emlSuppressed);

        ReportDataAggregator.ObservationMetrics d2 = days.get("2030-07-04");
        assertEquals(1L, d2.totalOccupancies);
        assertEquals(1L, d2.gammaNeutronAlarm);
        assertEquals(1L, d2.emlSuppressed);

        ReportDataAggregator.ObservationMetrics d3 = days.get("2035-12-31");
        assertEquals(1L, d3.totalOccupancies);
        assertEquals(1L, d3.neutronAlarm);
    }

    @Test
    public void aggregateAdjudicationsForLaneStreamsWithDetailCapAndPreservesExactSummaryCounts() {
        Fixture f = new Fixture();
        String lane1 = "urn:osh:system:lane:Lane1";
        Instant base = Instant.parse("2026-03-01T00:00:00Z");

        for (int i = 0; i < 25; i++) {
            int code = (i % 2 == 0) ? 4 : 3;
            List<String> isotopes = (i % 2 == 0) ? List.of("K") : List.of("I-131");
            String secondary = (i < 10) ? "COMPLETED" : "NONE";
            List<String> files = (i < 6) ? List.of("dailyfiles/spec-" + i + ".n42") : List.of();
            f.commandStatuses.add(buildAdjudicationStatus(
                    base.plusSeconds(i * 60L),
                    "operator1",
                    "Review #" + i,
                    code,
                    isotopes,
                    secondary,
                    files,
                    "obs-" + i,
                    "CONT" + i));
        }

        // PDF mode: detailRows capped at 5 (+ 1 truncation notice row), structuredRecords skipped
        ReportDataAggregator.AdjudicationLaneSummary pdfSummary =
                ReportDataAggregator.aggregateAdjudicationsForLane(
                        f.module, lane1, base.minusSeconds(60), base.plusSeconds(3600), 5, true, false);

        assertEquals(25L, pdfSummary.totalRecords());
        assertEquals(Long.valueOf(13L), pdfSummary.countsByCode().get(4));
        assertEquals(Long.valueOf(12L), pdfSummary.countsByCode().get(3));
        assertEquals(Long.valueOf(13L), pdfSummary.isotopeCountsBySymbol().get("K"));
        assertEquals(Long.valueOf(12L), pdfSummary.isotopeCountsBySymbol().get("I-131"));
        assertEquals(10L, pdfSummary.secondaryCompletedCount());
        assertEquals(6L, pdfSummary.spectroscopicSecondaryCount());
        assertTrue(pdfSummary.detailRowsTruncated());
        assertEquals(20L, pdfSummary.omittedDetailRowCount());
        assertEquals("5 retained detail rows + 1 overflow notice row", 6, pdfSummary.detailRows().size());
        assertEquals("Truncated", pdfSummary.detailRows().get(5).get("Adjudication Code"));
        String overflowFeedback = pdfSummary.detailRows().get(5).get("Feedback");
        assertTrue("Overflow notice should direct operator to CSV/JSON/XLSX",
                overflowFeedback.contains("CSV, JSON, or XLSX"));
        assertFalse("Overflow notice must replace legacy 'memory exhaustion' wording",
                overflowFeedback.contains("memory exhaustion"));
        assertTrue("PDF mode must not buffer duplicate structuredRecords", pdfSummary.structuredRecords().isEmpty());

        // maxDetailRows == 0 must NEVER silently become unlimited when includeDetailMaps == false
        ReportDataAggregator.AdjudicationLaneSummary zeroCapSummary =
                ReportDataAggregator.aggregateAdjudicationsForLane(
                        f.module, lane1, base.minusSeconds(60), base.plusSeconds(3600), 0, false, true);
        assertEquals(25L, zeroCapSummary.totalRecords());
        assertTrue("maxDetailRows=0 must mark truncated when records exist", zeroCapSummary.detailRowsTruncated());
        assertEquals(25L, zeroCapSummary.omittedDetailRowCount());
        assertTrue("maxDetailRows=0 must retain zero structuredRecords", zeroCapSummary.structuredRecords().isEmpty());

        // Explicit negative maxDetailRows (< 0) retains all structuredRecords without detailRows maps
        ReportDataAggregator.AdjudicationLaneSummary uncappedSummary =
                ReportDataAggregator.aggregateAdjudicationsForLane(
                        f.module, lane1, base.minusSeconds(60), base.plusSeconds(3600), -1, false, true);

        assertEquals(25L, uncappedSummary.totalRecords());
        assertFalse(uncappedSummary.detailRowsTruncated());
        assertEquals(0L, uncappedSummary.omittedDetailRowCount());
        assertTrue("Export mode must not buffer duplicate detailRows maps", uncappedSummary.detailRows().isEmpty());
        assertEquals(25, uncappedSummary.structuredRecords().size());
    }

    @Test
    public void streamAdjudicationsForLaneStreamsUncappedRecordsAndPropagatesIoException() throws Exception {
        Fixture f = new Fixture();
        String lane1 = "urn:osh:system:lane:Lane1";
        Instant base = Instant.parse("2026-04-01T00:00:00Z");

        for (int i = 0; i < 30; i++) {
            f.commandStatuses.add(buildAdjudicationStatus(
                    base.plusSeconds(i * 30L),
                    "op-stream",
                    "Streamed #" + i,
                    4,
                    List.of("K"),
                    i < 5 ? "COMPLETED" : "NONE",
                    i < 2 ? List.of("dailyfiles/spec-" + i + ".spe") : List.of(),
                    "obs-" + i,
                    "VEH-" + i));
        }

        List<Integer> seenSequences = new ArrayList<>();
        ReportDataAggregator.AdjudicationLaneSummary summary =
                ReportDataAggregator.streamAdjudicationsForLane(
                        f.module,
                        lane1,
                        base.minusSeconds(60),
                        base.plusSeconds(3600),
                        rec -> seenSequences.add(rec.sequenceNumber())
                );

        assertEquals(30L, summary.totalRecords());
        assertEquals(5L, summary.secondaryCompletedCount());
        assertEquals(2L, summary.spectroscopicSecondaryCount());
        assertEquals(30, seenSequences.size());
        assertEquals(Integer.valueOf(1), seenSequences.get(0));
        assertEquals(Integer.valueOf(30), seenSequences.get(29));
        assertTrue("Streaming helper must keep detailRows empty (O(1) heap)", summary.detailRows().isEmpty());
        assertTrue("Streaming helper must keep structuredRecords empty (O(1) heap)", summary.structuredRecords().isEmpty());

        boolean caughtIo = false;
        try {
            ReportDataAggregator.streamAdjudicationsForLane(
                    f.module, lane1, base.minusSeconds(60), base.plusSeconds(3600),
                    rec -> {
                        if (rec.sequenceNumber() == 3) {
                            throw new IOException("simulated disk write failure");
                        }
                    });
        } catch (IOException expected) {
            caughtIo = expected.getMessage().contains("simulated disk write failure");
        }
        assertTrue("streamAdjudicationsForLane must propagate IOException from consumer", caughtIo);
    }

    @Test
    public void aggregateMetricsByLaneUsesSingleScopeWideEmlPreCheckAcrossFiftyLanes() {
        Fixture f = new Fixture();
        List<String> lanes = new ArrayList<>(50);
        for (int i = 1; i <= 50; i++) {
            String laneUid = "urn:osh:system:lane:Lane" + i;
            String rpmUid = "urn:osh:sensor:rapiscan:Lane" + i;
            BigId laneSys = BigId.fromLong(1, 1_000L + i);
            BigId rpmSys = BigId.fromLong(1, 2_000L + i);
            BigId occDs = BigId.fromLong(1, 3_000L + i);
            f.registerLaneWithChildRpm(laneSys, laneUid, rpmSys, rpmUid);
            f.addStream(occDs, rpmSys, rpmUid, OccupancyOutput.NAME, occupancyStruct());
            f.setCount(occDs, null, 200L);
            f.setCount(occDs, Utils.anyOccupancyAlarmCQL, 10L);
            f.setCount(occDs, Utils.gammaAlarmCQL, 10L);
            f.setCount(occDs, Utils.neutronAlarmCQL, 0L);
            f.setCount(occDs, Utils.gammaNeutronAlarmCQL, 0L);
            // Every lane has human-adjudicated alarms, but EML Non-Threat is 0 across the site
            f.setCount(occDs, "adjudicatedIdsCount > 0", 5L);
            lanes.add(laneUid);
        }

        Instant start = Instant.parse("2026-07-01T00:00:00Z");
        Instant end = Instant.parse("2026-07-31T23:59:59Z");
        Map<String, ReportDataAggregator.ObservationMetrics> byLane =
                ReportDataAggregator.aggregateMetricsByLane(f.module, lanes, start, end);

        assertEquals(50, byLane.size());
        for (String laneUid : lanes) {
            assertEquals(200L, byLane.get(laneUid).totalOccupancies);
            assertEquals(10L, byLane.get(laneUid).gammaAlarm);
            assertEquals(0L, byLane.get(laneUid).emlSuppressed);
        }

        long emlNonThreatQueries = f.capturedCountFilters.stream()
                .filter(flt -> flt.getCQLFilter() != null
                        && flt.getCQLFilter().toString().contains(Adjudication.EML_NON_THREAT_MARKER))
                .count();
        assertEquals(
                "Scope-wide EML_NON_THREAT pre-check must execute once instead of 50 per-lane queries when count == 0",
                1L,
                emlNonThreatQueries
        );
    }

    @Test
    public void aggregateUpSetCoOccurrenceEnforcesPhenomenonTimeBoundsPreScansWebIdAndStreamsUncappedSnm() throws Exception {
        Fixture f = new Fixture();
        String lane1 = "urn:osh:system:lane:Lane1";
        BigId laneSys = BigId.fromLong(1, 10L);
        BigId rpmSys = BigId.fromLong(1, 11L);
        f.registerLaneWithChildRpm(laneSys, lane1, rpmSys, "urn:osh:sensor:rapiscan:Lane1");

        BigId occDs = BigId.fromLong(1, 100L);
        BigId webIdDs = BigId.fromLong(1, 101L);
        BigId n42Ds = BigId.fromLong(1, 102L);
        f.addStream(occDs, rpmSys, "urn:osh:sensor:rapiscan:Lane1", OccupancyOutput.NAME, occupancyStruct());
        f.addStream(webIdDs, laneSys, lane1, "webIdAnalysis", new RADHelper().createWebIdRecord());
        f.addStream(n42Ds, laneSys, lane1, "n42Report", new N42Output<>(new SensorSystem()).getRecordDescription());

        Instant start = Instant.parse("2026-05-01T00:00:00Z");
        Instant end = Instant.parse("2026-05-02T00:00:00Z");

        // 1. Zero alarming occupancies short-circuits all observation scans after 1 DataStreamStore lookup + 1 count check
        ReportDataAggregator.UpSetCoOccurrenceData emptyUpSet =
                ReportDataAggregator.aggregateUpSetCoOccurrence(f.module, List.of(lane1), start, end, null);
        assertEquals(0L, emptyUpSet.totalAlarmingOccupancies());
        assertEquals(1, f.dataStreamSelectCalls.get());
        assertEquals("Zero alarming occupancies must skip all observation scans", 0, f.obsSelectCalls.get());
        assertEquals(0, f.obsGetCalls.get());

        // 2. Populate > 10,000 adjudications with rare SNM U-235 at record #10,005 plus in-window & out-of-window WebIDs
        f.dataStreamSelectCalls.set(0);
        f.obsSelectCalls.set(0);
        f.obsGetCalls.set(0);
        f.capturedSelectFilters.clear();

        BigId occKey = BigId.fromLong(1, 9001L);
        BigId inWindowWebIdKey = BigId.fromLong(1, 9002L);
        BigId outOfWindowWebIdKey = BigId.fromLong(1, 9003L);
        Instant occTime = start.plusSeconds(3600);

        WebIdAnalysis inWindowWebId = new WebIdAnalysis.Builder()
                .sampleTime(occTime.plusSeconds(10))
                .isotopes(List.of(new IsotopeAnalysis.Builder()
                        .name("I-131")
                        .type("Medical")
                        .confidence(0.95f)
                        .confidenceStr("High")
                        .countRate(120.0f)
                        .build()))
                .isotopeString("I-131")
                .drf("TestDRF")
                .estimatedDose(0.1)
                .chi2(1.0)
                .errorMessage("")
                .analysisWarnings(List.of())
                .occupancyObsId("obs-9001")
                .build();
        f.streamedEntryObservations.put(inWindowWebIdKey, new ObsData.Builder()
                .withDataStream(webIdDs)
                .withPhenomenonTime(occTime.plusSeconds(10))
                .withResultTime(occTime.plusSeconds(10))
                .withResult(WebIdAnalysis.fromWebIdAnalysis(inWindowWebId))
                .build());

        // Out-of-window WebID (60 days after window end -> missed by 30d pre-scan, resolved via batched withInternalIDs)
        Instant outOfWindowTime = end.plus(Duration.ofDays(60));
        WebIdAnalysis outOfWindowWebId = new WebIdAnalysis.Builder()
                .sampleTime(outOfWindowTime)
                .isotopes(List.of(new IsotopeAnalysis.Builder()
                        .name("Cs-137")
                        .type("Industrial")
                        .confidence(0.97f)
                        .confidenceStr("High")
                        .countRate(210.0f)
                        .build()))
                .isotopeString("Cs-137")
                .drf("TestDRF")
                .estimatedDose(0.2)
                .chi2(1.1)
                .errorMessage("")
                .analysisWarnings(List.of())
                .occupancyObsId("obs-9001")
                .build();
        f.streamedEntryObservations.put(outOfWindowWebIdKey, new ObsData.Builder()
                .withDataStream(webIdDs)
                .withPhenomenonTime(outOfWindowTime)
                .withResultTime(outOfWindowTime)
                .withResult(WebIdAnalysis.fromWebIdAnalysis(outOfWindowWebId))
                .build());

        double occSec = occTime.toEpochMilli() / 1000.0;
        Occupancy alarmingOcc = new Occupancy.Builder()
                .samplingTime(occSec)
                .occupancyCount(1)
                .startTime(occSec - 5.0)
                .endTime(occSec)
                .neutronBackground(1.0)
                .gammaAlarm(true)
                .neutronAlarm(false)
                .maxGammaCount(2500)
                .maxNeutronCount(2)
                .adjudicatedIds(List.of())
                .videoPaths(List.of())
                .webIdObsIds(List.of("obs-9002", "obs-9003"))
                .build();
        f.streamedEntryObservations.put(occKey, new ObsData.Builder()
                .withDataStream(occDs)
                .withPhenomenonTime(occTime.minusSeconds(5))
                .withResultTime(occTime)
                .withResult(Occupancy.fromOccupancy(alarmingOcc))
                .build());
        f.setCount(occDs, Utils.anyOccupancyAlarmCQL, 1L);

        // 10,004 non-SNM adjudications followed by 1 rare SNM (U-235) at record #10,005!
        for (int i = 0; i < 10_004; i++) {
            f.commandStatuses.add(buildAdjudicationStatus(
                    start.plusSeconds(10), "op", "NORM", 4, List.of("K"), "NONE", List.of(), "obs-other-" + i, ""));
        }
        f.commandStatuses.add(buildAdjudicationStatus(
                occTime.plusSeconds(30), "supervisor", "Confirmed SNM", 1, List.of("U-235"), "COMPLETED",
                List.of(), "obs-9001", "TRK-SNM"));

        ReportDataAggregator.UpSetCoOccurrenceData upSet =
                ReportDataAggregator.aggregateUpSetCoOccurrence(f.module, List.of(lane1), start, end, null);

        assertEquals("UpSet must resolve Occupancy/N42/WebID datastreams in 1 query", 1, f.dataStreamSelectCalls.get());
        assertEquals("UpSet must execute zero per-occupancy N+1 obsStore.get() calls", 0, f.obsGetCalls.get());
        assertEquals(1L, upSet.totalAlarmingOccupancies());

        // Verify Design Invariant #3: every time-range ObsFilter (non-internal-ID) has padded phenomenonTime bounds
        List<ObsFilter> rangeFilters = f.capturedSelectFilters.stream()
                .filter(flt -> flt.getInternalIDs() == null || flt.getInternalIDs().isEmpty())
                .toList();
        assertEquals("Expected N42, WebID pre-scan, and Occupancy range scans", 3, rangeFilters.size());
        for (ObsFilter rangeFilter : rangeFilters) {
            assertNotNull("Every UpSet observation scan must include padded phenomenonTime bounds",
                    rangeFilter.getPhenomenonTime());
        }
        long batchedIdLookups = f.capturedSelectFilters.stream()
                .filter(flt -> flt.getInternalIDs() != null && flt.getInternalIDs().contains(outOfWindowWebIdKey))
                .count();
        assertEquals("Out-of-window WebID must resolve via batched internal-ID query", 1L, batchedIdLookups);

        Map<String, Long> setTotals = new LinkedHashMap<>();
        for (ReportDataAggregator.UpSetSetTotal st : upSet.sets()) {
            setTotals.put(st.name(), st.count());
        }
        assertEquals("Gamma alarm must be recorded", Long.valueOf(1L), setTotals.get("Gamma"));
        assertEquals("SNM adjudication beyond 10,000 rows must NEVER be dropped", Long.valueOf(1L), setTotals.get("SNM"));
        assertEquals("In-window WebID Medical isotope must be resolved from pre-scan", Long.valueOf(1L), setTotals.get("Medical"));
        assertEquals("Out-of-window WebID Industrial isotope must be resolved from batched fallback", Long.valueOf(1L), setTotals.get("Industrial"));
    }

    @Test
    public void utilsCountObservationsEnforcesPaddedPhenomenonTimeBounds() {
        Fixture f = new Fixture();
        String lane1 = "urn:osh:system:lane:Lane1";
        Instant start = Instant.parse("2026-08-01T00:00:00Z");
        Instant end = Instant.parse("2026-08-02T00:00:00Z");

        Utils.countObservationsForLanes(f.module, lane1, Utils.gammaAlarmCQL, start, end, RADHelper.DEF_OCCUPANCY);
        Utils.countObservationsFromLane(lane1, f.module, Utils.gammaAlarmCQL, start, end, RADHelper.DEF_OCCUPANCY);

        assertEquals(2, f.capturedCountFilters.size());
        for (ObsFilter flt : f.capturedCountFilters) {
            assertNotNull("Utils count helper must set resultTime", flt.getResultTime());
            assertNotNull("Utils count helper must set padded phenomenonTime (Design Invariant #3)",
                    flt.getPhenomenonTime());
            assertEquals(start.minus(Duration.ofHours(24)), flt.getPhenomenonTime().getMin());
            assertEquals(end.plus(Duration.ofHours(1)), flt.getPhenomenonTime().getMax());
        }
    }

    private static IObsData buildOccupancyObs(
            BigId dsId, Instant resultTime, boolean gammaAlarm, boolean neutronAlarm, List<String> adjudicatedIds) {
        double sec = resultTime.toEpochMilli() / 1000.0;
        Occupancy occ = new Occupancy.Builder()
                .samplingTime(sec)
                .occupancyCount(1)
                .startTime(sec - 5.0)
                .endTime(sec)
                .neutronBackground(1.0)
                .gammaAlarm(gammaAlarm)
                .neutronAlarm(neutronAlarm)
                .maxGammaCount(gammaAlarm ? 500 : 10)
                .maxNeutronCount(neutronAlarm ? 20 : 1)
                .adjudicatedIds(adjudicatedIds)
                .videoPaths(List.of())
                .webIdObsIds(List.of())
                .build();
        DataBlock block = Occupancy.fromOccupancy(occ);
        return new ObsData.Builder()
                .withDataStream(dsId)
                .withPhenomenonTime(resultTime.minusSeconds(5))
                .withResultTime(resultTime)
                .withResult(block)
                .build();
    }

    private static ICommandStatus buildAdjudicationStatus(
            Instant reportTime,
            String username,
            String feedback,
            int code,
            List<String> isotopes,
            String secondaryStatus,
            List<String> filePaths,
            String occupancyObsId,
            String vehicleId) {
        List<Object> atoms = new ArrayList<>();
        atoms.add(username);
        atoms.add(feedback);
        atoms.add(code);
        atoms.add(isotopes.size());
        atoms.addAll(isotopes);
        atoms.add(secondaryStatus);
        atoms.add(filePaths.size());
        atoms.addAll(filePaths);
        atoms.add(occupancyObsId);
        atoms.add(vehicleId);

        DataBlock block = (DataBlock) Proxy.newProxyInstance(
                DataBlock.class.getClassLoader(),
                new Class<?>[]{DataBlock.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getStringValue" -> String.valueOf(atoms.get((Integer) args[0]));
                    case "getIntValue" -> ((Number) atoms.get((Integer) args[0])).intValue();
                    case "getAtomCount" -> atoms.size();
                    default -> null;
                });

        ICommandResult result = (ICommandResult) Proxy.newProxyInstance(
                ICommandResult.class.getClassLoader(),
                new Class<?>[]{ICommandResult.class},
                (proxy, method, args) -> "getInlineRecords".equals(method.getName()) ? List.of(block) : null);

        return (ICommandStatus) Proxy.newProxyInstance(
                ICommandStatus.class.getClassLoader(),
                new Class<?>[]{ICommandStatus.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getReportTime" -> reportTime;
                    case "getResult" -> result;
                    case "getStatusCode" -> ICommandStatus.CommandStatusCode.COMPLETED;
                    default -> null;
                });
    }
}
