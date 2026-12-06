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
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import org.junit.Test;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.command.CommandResult;
import org.sensorhub.api.command.CommandStatus;
import org.sensorhub.api.command.CommandStreamInfo;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.command.ICommandStreamInfo;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.common.IdEncoder;
import org.sensorhub.api.common.IdEncoders;
import org.sensorhub.api.data.DataStreamInfo;
import org.sensorhub.api.data.IDataStreamInfo;
import org.sensorhub.api.data.IObsData;
import org.sensorhub.api.data.ObsData;
import org.sensorhub.api.database.IDatabaseRegistry;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.command.CommandFilter;
import org.sensorhub.api.datastore.command.CommandStatusFilter;
import org.sensorhub.api.datastore.command.CommandStreamKey;
import org.sensorhub.api.datastore.command.EmptyCommandStatusStore;
import org.sensorhub.api.datastore.command.ICommandStatusStore;
import org.sensorhub.api.datastore.command.ICommandStore;
import org.sensorhub.api.datastore.command.ICommandStreamStore;
import org.sensorhub.api.datastore.obs.DataStreamKey;
import org.sensorhub.api.datastore.obs.EmptyObsStore;
import org.sensorhub.api.datastore.obs.IDataStreamStore;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.datastore.system.ISystemDescStore;
import org.sensorhub.api.feature.FeatureId;
import org.sensorhub.impl.database.registry.FederatedDatabase;
import org.sensorhub.impl.datastore.mem.InMemorySystemStateDatabase;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;
import org.vast.data.TextEncodingImpl;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for Year-10 zero-index adjudication result-text pushdown in
 * {@link VehicleIncidentAggregator}.
 */
public class VehicleIncidentAggregatorTest {

    private record PushdownInvocation(
            CommandStatusFilter filter,
            String normalizedAlnumToken,
            boolean orderedNewestFirst,
            int maxRows
    ) {}

    private record FieldScopedPushdownInvocation(
            CommandStatusFilter filter,
            String jsonFieldName,
            String normalizedAlnumToken,
            boolean orderedNewestFirst,
            int maxRows
    ) {}

    /**
     * Simulates upgraded {@code PostgisCommandStatusStore} exposing BOTH field-scoped
     * {@code selectEntriesMatchingNormalizedJsonField} and legacy
     * {@code selectEntriesMatchingResultText} pushdown methods, enforcing newest-first ordering
     * and {@code maxRows}, while failing loudly on {@code isEmpty()} / {@code getNumRecords()}.
     */
    public static final class FieldScopedPushdownCommandStatusStore extends EmptyCommandStatusStore {
        final Map<BigId, ICommandStatus> statuses = new LinkedHashMap<>();
        final List<FieldScopedPushdownInvocation> fieldScopedInvocations = new ArrayList<>();
        final List<PushdownInvocation> resultTextInvocations = new ArrayList<>();
        final List<CommandStatusFilter> fallbackSelectFilters = new ArrayList<>();
        final List<AtomicBoolean> fieldScopedStreamClosedFlags = new ArrayList<>();
        final List<AtomicBoolean> resultTextStreamClosedFlags = new ArrayList<>();
        boolean throwOnFieldScopedPushdown = false;
        boolean throwOnResultTextPushdown = false;
        boolean throwOnSelectEntries = false;

        public Stream<Map.Entry<BigId, ICommandStatus>> selectEntriesMatchingNormalizedJsonField(
                CommandStatusFilter filter,
                String jsonFieldName,
                String normalizedAlnumToken,
                boolean orderedNewestFirst,
                int maxRows
        ) {
            fieldScopedInvocations.add(new FieldScopedPushdownInvocation(
                    filter, jsonFieldName, normalizedAlnumToken, orderedNewestFirst, maxRows));
            if (throwOnFieldScopedPushdown) {
                throw new IllegalStateException("Simulated field-scoped pushdown failure");
            }
            AtomicBoolean closed = new AtomicBoolean(false);
            fieldScopedStreamClosedFlags.add(closed);
            var comparator = java.util.Comparator.<Map.Entry<BigId, ICommandStatus>, Instant>comparing(
                    e -> e.getValue().getReportTime() != null ? e.getValue().getReportTime() : Instant.EPOCH);
            if (orderedNewestFirst) {
                comparator = comparator.reversed();
            }
            Stream<Map.Entry<BigId, ICommandStatus>> s = filterByTime(filter).stream()
                    .filter(e -> matchesNormalizedVehicleIdField(e.getValue(), jsonFieldName, normalizedAlnumToken))
                    .sorted(comparator);
            if (maxRows > 0) {
                s = s.limit(maxRows);
            }
            return s.toList().stream().onClose(() -> closed.set(true));
        }

        public Stream<Map.Entry<BigId, ICommandStatus>> selectEntriesMatchingResultText(
                CommandStatusFilter filter,
                String normalizedAlnumToken,
                boolean orderedNewestFirst,
                int maxRows
        ) {
            resultTextInvocations.add(new PushdownInvocation(filter, normalizedAlnumToken, orderedNewestFirst, maxRows));
            if (throwOnResultTextPushdown) {
                throw new IllegalStateException("Simulated result-text pushdown failure");
            }
            AtomicBoolean closed = new AtomicBoolean(false);
            resultTextStreamClosedFlags.add(closed);
            var comparator = java.util.Comparator.<Map.Entry<BigId, ICommandStatus>, Instant>comparing(
                    e -> e.getValue().getReportTime() != null ? e.getValue().getReportTime() : Instant.EPOCH);
            if (orderedNewestFirst) {
                comparator = comparator.reversed();
            }
            Stream<Map.Entry<BigId, ICommandStatus>> s = filterByTime(filter).stream()
                    .filter(e -> PushdownCapableCommandStatusStore.matchesSupersetResultText(e.getValue(), normalizedAlnumToken))
                    .sorted(comparator);
            if (maxRows > 0) {
                s = s.limit(maxRows);
            }
            return s.toList().stream().onClose(() -> closed.set(true));
        }

        @Override
        public Stream<Map.Entry<BigId, ICommandStatus>> selectEntries(
                CommandStatusFilter filter,
                Set<CommandStatusField> fields
        ) {
            fallbackSelectFilters.add(filter);
            if (throwOnSelectEntries) {
                throw new IllegalStateException("Simulated hot-cache warmup failure");
            }
            return filterByTime(filter).stream();
        }

        @Override
        public boolean isEmpty() {
            throw new AssertionError("PostGIS-like store must never have isEmpty() called");
        }

        @Override
        public long getNumRecords() {
            throw new AssertionError("PostGIS-like store must never have getNumRecords() called");
        }

        private List<Map.Entry<BigId, ICommandStatus>> filterByTime(CommandStatusFilter filter) {
            var reportTime = filter != null ? filter.getReportTime() : null;
            List<Map.Entry<BigId, ICommandStatus>> out = new ArrayList<>();
            for (Map.Entry<BigId, ICommandStatus> entry : statuses.entrySet()) {
                Instant rt = entry.getValue().getReportTime();
                if (reportTime != null && rt != null) {
                    if (reportTime.getMin() != null && rt.isBefore(reportTime.getMin())) {
                        continue;
                    }
                    if (reportTime.getMax() != null && rt.isAfter(reportTime.getMax())) {
                        continue;
                    }
                }
                out.add(entry);
            }
            return out;
        }

        private static boolean matchesNormalizedVehicleIdField(
                ICommandStatus status,
                String jsonFieldName,
                String token
        ) {
            if (!"vehicleId".equals(jsonFieldName)
                    || status == null
                    || status.getResult() == null
                    || status.getResult().getInlineRecords() == null) {
                return false;
            }
            for (DataBlock block : status.getResult().getInlineRecords()) {
                if (block == null) {
                    continue;
                }
                try {
                    int isotopeCount = Math.max(0, block.getIntValue(3));
                    int fileCountIdx = 5 + isotopeCount;
                    int fileCount = Math.max(0, block.getIntValue(fileCountIdx));
                    int occIdx = fileCountIdx + 1 + fileCount;
                    String vehicleId = block.getStringValue(occIdx + 1);
                    String norm = VehicleIncidentAggregator.normalizeVehicleId(vehicleId);
                    if (!norm.isEmpty() && norm.contains(token)) {
                        return true;
                    }
                } catch (Exception ignored) {
                }
            }
            return false;
        }
    }

    /**
     * Simulates {@code PostgisCommandStatusStore} exposing the reflective
     * {@code selectEntriesMatchingResultText} pushdown fast path, while failing loudly if any
     * caller ever invokes {@code isEmpty()} or {@code getNumRecords()} (which execute
     * {@code SELECT COUNT(*)} on PostgreSQL).
     */
    public static final class PushdownCapableCommandStatusStore extends EmptyCommandStatusStore {
        final Map<BigId, ICommandStatus> statuses = new LinkedHashMap<>();
        final List<PushdownInvocation> pushdownInvocations = new ArrayList<>();
        final List<CommandStatusFilter> fallbackSelectFilters = new ArrayList<>();
        final List<AtomicBoolean> pushdownStreamClosedFlags = new ArrayList<>();
        boolean throwOnPushdown = false;
        boolean throwOnSelectEntries = false;

        public Stream<Map.Entry<BigId, ICommandStatus>> selectEntriesMatchingResultText(
                CommandStatusFilter filter,
                String normalizedAlnumToken,
                boolean orderedNewestFirst,
                int maxRows
        ) {
            pushdownInvocations.add(new PushdownInvocation(filter, normalizedAlnumToken, orderedNewestFirst, maxRows));
            if (throwOnPushdown) {
                throw new IllegalStateException("Simulated pushdown failure");
            }
            AtomicBoolean closed = new AtomicBoolean(false);
            pushdownStreamClosedFlags.add(closed);
            // Simulate SQL ILIKE '%token%' superset matching on result text so Java post-validation
            // is also exercised.
            List<Map.Entry<BigId, ICommandStatus>> matching = filterByTime(filter).stream()
                    .filter(e -> matchesSupersetResultText(e.getValue(), normalizedAlnumToken))
                    .toList();
            return matching.stream().onClose(() -> closed.set(true));
        }

        @Override
        public Stream<Map.Entry<BigId, ICommandStatus>> selectEntries(
                CommandStatusFilter filter,
                Set<CommandStatusField> fields
        ) {
            fallbackSelectFilters.add(filter);
            if (throwOnSelectEntries) {
                throw new IllegalStateException("Simulated hot-cache warmup failure");
            }
            return filterByTime(filter).stream();
        }

        @Override
        public boolean isEmpty() {
            throw new AssertionError("PostGIS-like store must never have isEmpty() called");
        }

        @Override
        public long getNumRecords() {
            throw new AssertionError("PostGIS-like store must never have getNumRecords() called");
        }

        private List<Map.Entry<BigId, ICommandStatus>> filterByTime(CommandStatusFilter filter) {
            var reportTime = filter != null ? filter.getReportTime() : null;
            List<Map.Entry<BigId, ICommandStatus>> out = new ArrayList<>();
            for (Map.Entry<BigId, ICommandStatus> entry : statuses.entrySet()) {
                Instant rt = entry.getValue().getReportTime();
                if (reportTime != null && rt != null) {
                    if (reportTime.getMin() != null && rt.isBefore(reportTime.getMin())) {
                        continue;
                    }
                    if (reportTime.getMax() != null && rt.isAfter(reportTime.getMax())) {
                        continue;
                    }
                }
                out.add(entry);
            }
            return out;
        }

        private static boolean matchesSupersetResultText(ICommandStatus status, String token) {
            if (status == null || status.getResult() == null || status.getResult().getInlineRecords() == null) {
                return false;
            }
            StringBuilder raw = new StringBuilder();
            for (DataBlock db : status.getResult().getInlineRecords()) {
                for (int i = 0; i < db.getAtomCount(); i++) {
                    String s = db.getStringValue(i);
                    if (s != null) {
                        raw.append(s);
                    }
                }
            }
            String norm = VehicleIncidentAggregator.normalizeVehicleId(raw.toString());
            return norm.contains(token);
        }
    }

    /** Plain command-status store that does NOT expose {@code selectEntriesMatchingResultText}. */
    private static final class PlainCommandStatusStore extends EmptyCommandStatusStore {
        final Map<BigId, ICommandStatus> statuses = new LinkedHashMap<>();
        final AtomicInteger selectCalls = new AtomicInteger();

        @Override
        public Stream<Map.Entry<BigId, ICommandStatus>> selectEntries(
                CommandStatusFilter filter,
                Set<CommandStatusField> fields
        ) {
            selectCalls.incrementAndGet();
            return statuses.entrySet().stream();
        }
    }

    @Test
    public void supportsResultTextPushdownAllowsPositiveAlnumModesAndExcludesNegativeAndEmptyModes() {
        assertTrue(VehicleIncidentAggregator.supportsResultTextPushdown(
                spec("MSCU 123456-5", VehicleIncidentAggregator.MatchMode.EQUALS)));
        assertTrue(VehicleIncidentAggregator.supportsResultTextPushdown(
                spec("123456", VehicleIncidentAggregator.MatchMode.CONTAINS)));
        assertTrue(VehicleIncidentAggregator.supportsResultTextPushdown(
                spec("MSCU", VehicleIncidentAggregator.MatchMode.STARTS_WITH)));

        assertFalse(VehicleIncidentAggregator.supportsResultTextPushdown(
                spec("MSCU1234565", VehicleIncidentAggregator.MatchMode.NOT_EQUALS)));
        assertFalse(VehicleIncidentAggregator.supportsResultTextPushdown(
                spec("MSCU1234565", VehicleIncidentAggregator.MatchMode.IS_EMPTY)));
        assertFalse(VehicleIncidentAggregator.supportsResultTextPushdown(
                spec("MSCU1234565", VehicleIncidentAggregator.MatchMode.IS_NOT_EMPTY)));
        assertFalse(VehicleIncidentAggregator.supportsResultTextPushdown(
                spec("---", VehicleIncidentAggregator.MatchMode.EQUALS)));
        assertFalse(VehicleIncidentAggregator.supportsResultTextPushdown(null));

        assertTrue(VehicleIncidentAggregator.supportsNonEmptyJsonFieldPushdown(
                spec("", VehicleIncidentAggregator.MatchMode.IS_NOT_EMPTY)));
        assertTrue(VehicleIncidentAggregator.supportsNonEmptyJsonFieldPushdown(
                spec("MSCU1234565", VehicleIncidentAggregator.MatchMode.IS_NOT_EMPTY)));
        assertFalse(VehicleIncidentAggregator.supportsNonEmptyJsonFieldPushdown(
                spec("MSCU1234565", VehicleIncidentAggregator.MatchMode.EQUALS)));
        assertFalse(VehicleIncidentAggregator.supportsNonEmptyJsonFieldPushdown(
                spec("", VehicleIncidentAggregator.MatchMode.IS_EMPTY)));
        assertFalse(VehicleIncidentAggregator.supportsNonEmptyJsonFieldPushdown(null));

        assertEquals(0, VehicleIncidentAggregator.computeNonEmptyAdjudicationRowCap(0));
        assertEquals(66, VehicleIncidentAggregator.computeNonEmptyAdjudicationRowCap(2));
        assertEquals(100, VehicleIncidentAggregator.computeNonEmptyAdjudicationRowCap(25));
        assertEquals(4_000, VehicleIncidentAggregator.computeNonEmptyAdjudicationRowCap(1_000));
        assertEquals(5_000, VehicleIncidentAggregator.computeNonEmptyAdjudicationRowCap(2_000));
    }

    @Test
    public void preHotScanUsesResultTextPushdownForPositiveModesAndSkipsForNotEquals() throws Exception {
        PreHotFixture fx = new PreHotFixture(true);

        // Pre-hot historical events (2 years old, well before 30-day HOT_CACHE_WINDOW)
        Instant yr8 = Instant.now().minusSeconds(86_400L * 730L);
        fx.addPreHotPass("obs-exact", "MSCU 123456-5", yr8);
        // Superset false positive for SQL ILIKE '%MSCU1234565%' that EQUALS must reject in Java
        fx.addPreHotPass("obs-superset", "XMSCU1234565Y", yr8.plusSeconds(120));
        fx.addPreHotPass("obs-other", "HLXU 999999-0", yr8.plusSeconds(240));

        // 1. EQUALS (normalized vehicle ID) invokes pushdown with orderedNewestFirst=true, maxRows=0
        VehicleIncidentAggregator.LocalPassSelection equalsRes = VehicleIncidentAggregator.collectLocalNodePasses(
                fx.module,
                fx.db,
                "node-1",
                "Node 1",
                spec("mscu-1234565", VehicleIncidentAggregator.MatchMode.EQUALS),
                Instant.EPOCH,
                Instant.now(),
                200);
        assertEquals(1, equalsRes.passes().size());
        assertEquals(0, equalsRes.preTruncatedCount());
        assertEquals("obs-exact", equalsRes.passes().get(0).occupancyObsId());

        assertEquals("Pre-hot EQUALS query must invoke selectEntriesMatchingResultText once",
                1, fx.pushdownStore.pushdownInvocations.size());
        PushdownInvocation eqCall = fx.pushdownStore.pushdownInvocations.get(0);
        assertEquals("MSCU1234565", eqCall.normalizedAlnumToken());
        assertTrue("Pushdown must request orderedNewestFirst=true", eqCall.orderedNewestFirst());
        assertEquals("Pushdown must pass maxRows=0 so totalMatchedBeforeLimit stays exact", 0, eqCall.maxRows());
        assertTrue("Returned pushdown stream must be closed by try-with-resources",
                fx.pushdownStore.pushdownStreamClosedFlags.get(0).get());

        // 2. CONTAINS invokes pushdown and matches both obs-exact and obs-superset (exact total with cappedLimit=1)
        int pushdownsBeforeContains = fx.pushdownStore.pushdownInvocations.size();
        VehicleIncidentAggregator.LocalPassSelection containsRes = VehicleIncidentAggregator.collectLocalNodePasses(
                fx.module,
                fx.db,
                "node-1",
                "Node 1",
                spec("123456", VehicleIncidentAggregator.MatchMode.CONTAINS),
                Instant.EPOCH,
                Instant.now(),
                1);
        assertEquals(1, containsRes.passes().size());
        assertEquals("Unbounded maxRows=0 must preserve exact preTruncatedCount for totalMatchedBeforeLimit",
                1, containsRes.preTruncatedCount());
        assertEquals(pushdownsBeforeContains + 1, fx.pushdownStore.pushdownInvocations.size());
        assertEquals("123456", fx.pushdownStore.pushdownInvocations.get(pushdownsBeforeContains).normalizedAlnumToken());
        assertEquals(0, fx.pushdownStore.pushdownInvocations.get(pushdownsBeforeContains).maxRows());
        assertTrue(fx.pushdownStore.pushdownStreamClosedFlags.get(pushdownsBeforeContains).get());

        // 3. STARTS_WITH invokes pushdown and matches only obs-exact (not XMSCU1234565Y)
        int pushdownsBeforeStartsWith = fx.pushdownStore.pushdownInvocations.size();
        VehicleIncidentAggregator.LocalPassSelection startsWithRes = VehicleIncidentAggregator.collectLocalNodePasses(
                fx.module,
                fx.db,
                "node-1",
                "Node 1",
                spec("MSCU", VehicleIncidentAggregator.MatchMode.STARTS_WITH),
                Instant.EPOCH,
                Instant.now(),
                200);
        assertEquals(1, startsWithRes.passes().size());
        assertEquals("obs-exact", startsWithRes.passes().get(0).occupancyObsId());
        assertEquals(pushdownsBeforeStartsWith + 1, fx.pushdownStore.pushdownInvocations.size());
        assertTrue(fx.pushdownStore.pushdownStreamClosedFlags.get(pushdownsBeforeStartsWith).get());

        // 4. NOT_EQUALS skips pushdown completely and falls back to select(preFilter)
        int pushdownsBeforeNotEquals = fx.pushdownStore.pushdownInvocations.size();
        int fallbacksBeforeNotEquals = fx.pushdownStore.fallbackSelectFilters.size();
        VehicleIncidentAggregator.LocalPassSelection notEqualsRes = VehicleIncidentAggregator.collectLocalNodePasses(
                fx.module,
                fx.db,
                "node-1",
                "Node 1",
                spec("MSCU1234565", VehicleIncidentAggregator.MatchMode.NOT_EQUALS),
                Instant.EPOCH,
                Instant.now(),
                200);
        assertEquals(2, notEqualsRes.passes().size());
        assertEquals("NOT_EQUALS must never invoke selectEntriesMatchingResultText",
                pushdownsBeforeNotEquals, fx.pushdownStore.pushdownInvocations.size());
        assertTrue("NOT_EQUALS must fall back to select(preFilter)",
                fx.pushdownStore.fallbackSelectFilters.size() > fallbacksBeforeNotEquals);
    }

    @Test
    public void federatedDatabaseUnwrapsPushdownStoreSkippingEmptyAndInMemoryStoresWithoutCountStar() throws Exception {
        PushdownCapableCommandStatusStore pgStore = new PushdownCapableCommandStatusStore();
        Instant yr5 = Instant.now().minusSeconds(86_400L * 1800L);
        ICommandStatus matchStatus = buildAdjudicationStatus(BigId.fromLong(3, 101L), "obs-fed-1", "TEMU 765432-1", yr5);
        ICommandStatus otherStatus = buildAdjudicationStatus(BigId.fromLong(3, 102L), "obs-fed-2", "HLXU 111111-1", yr5.plusSeconds(60));
        pgStore.statuses.put(BigId.fromLong(3, 1L), matchStatus);
        pgStore.statuses.put(BigId.fromLong(3, 2L), otherStatus);

        InMemorySystemStateDatabase emptyInMemoryDb = new InMemorySystemStateDatabase(0);
        IObsSystemDatabase emptyApiDb = stubObsDb(1, new EmptyCommandStatusStore());
        IObsSystemDatabase emptyImplDb = stubObsDb(2, new org.sensorhub.impl.datastore.command.EmptyCommandStatusStore());
        IObsSystemDatabase pgDb = stubObsDb(3, pgStore);

        List<IObsSystemDatabase> registered = List.of(emptyInMemoryDb, emptyApiDb, emptyImplDb, pgDb);
        IDatabaseRegistry registry = mockRegistry(registered, null);
        FederatedDatabase fedDb = new FederatedDatabase(registry);
        IDatabaseRegistry registryWithFed = mockRegistry(registered, fedDb);

        CommandStatusFilter filter = new CommandStatusFilter.Builder()
                .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                .withCommands(new CommandFilter.Builder()
                        .withCommandStreams(BigId.fromLong(3, 10L))
                        .build())
                .build();

        // Via public IDatabaseRegistry path
        List<ICommandStatus> results1;
        try (Stream<ICommandStatus> s = VehicleIncidentAggregator.selectCommandStatusesForSpec(
                fedDb, registryWithFed, filter, spec("TEMU7654321", VehicleIncidentAggregator.MatchMode.EQUALS))) {
            results1 = s.toList();
        }
        assertEquals(1, results1.size());
        assertEquals(1, pgStore.pushdownInvocations.size());
        assertEquals("TEMU7654321", pgStore.pushdownInvocations.get(0).normalizedAlnumToken());
        assertTrue(pgStore.pushdownInvocations.get(0).orderedNewestFirst());
        assertEquals(0, pgStore.pushdownInvocations.get(0).maxRows());
        assertTrue(pgStore.pushdownStreamClosedFlags.get(0).get());
        assertTrue("Fallback select() must not be called when pushdown succeeds",
                pgStore.fallbackSelectFilters.isEmpty());

        // Via FederatedDatabase reflective getAllObsDatabases() path when dbRegistry == null
        List<ICommandStatus> results2;
        try (Stream<ICommandStatus> s = VehicleIncidentAggregator.selectCommandStatusesForSpec(
                fedDb, null, filter, spec("TEMU7654321", VehicleIncidentAggregator.MatchMode.EQUALS))) {
            results2 = s.toList();
        }
        assertEquals(1, results2.size());
        assertEquals(2, pgStore.pushdownInvocations.size());
        assertTrue(pgStore.pushdownStreamClosedFlags.get(1).get());
    }

    @Test
    public void fallsBackCleanlyWhenStoreLacksPushdownOrPushdownThrowsOrFederatedHasMixedStores() throws Exception {
        // 1. Plain store without selectEntriesMatchingResultText falls back cleanly in pre-hot scan
        PreHotFixture plainFx = new PreHotFixture(false);
        Instant yr6 = Instant.now().minusSeconds(86_400L * 2190L);
        plainFx.addPreHotPass("obs-plain", "CMAU 444555-6", yr6);

        VehicleIncidentAggregator.LocalPassSelection plainRes = VehicleIncidentAggregator.collectLocalNodePasses(
                plainFx.module,
                plainFx.db,
                "node-1",
                "Node 1",
                spec("CMAU4445556", VehicleIncidentAggregator.MatchMode.EQUALS),
                Instant.EPOCH,
                Instant.now(),
                200);
        assertEquals(1, plainRes.passes().size());
        assertEquals("obs-plain", plainRes.passes().get(0).occupancyObsId());
        assertTrue("Plain store must serve pre-hot scan via select()", plainFx.plainStore.selectCalls.get() >= 1);

        // 2. Store whose pushdown method throws falls back seamlessly to select(filter)
        PushdownCapableCommandStatusStore flakyStore = new PushdownCapableCommandStatusStore();
        flakyStore.throwOnPushdown = true;
        flakyStore.statuses.put(
                BigId.fromLong(5, 1L),
                buildAdjudicationStatus(BigId.fromLong(5, 50L), "obs-flaky", "MSCU 888888-8", yr6));
        IObsSystemDatabase flakyDb = stubObsDb(5, flakyStore);
        CommandStatusFilter filter = new CommandStatusFilter.Builder()
                .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                .build();
        List<ICommandStatus> fallbackOut;
        try (Stream<ICommandStatus> s = VehicleIncidentAggregator.selectCommandStatusesForSpec(
                flakyDb, null, filter, spec("MSCU8888888", VehicleIncidentAggregator.MatchMode.EQUALS))) {
            fallbackOut = s.toList();
        }
        assertEquals(1, fallbackOut.size());
        assertEquals(1, flakyStore.pushdownInvocations.size());
        assertEquals("Failed pushdown must fall back to select(filter)", 1, flakyStore.fallbackSelectFilters.size());

        // 3. Mixed FederatedDatabase (1 pushdown store + 1 plain store both active) falls back cleanly
        PushdownCapableCommandStatusStore pgStore = new PushdownCapableCommandStatusStore();
        pgStore.statuses.put(
                BigId.fromLong(6, 1L),
                buildAdjudicationStatus(BigId.fromLong(6, 61L), "obs-mix-pg", "MSCU 777777-7", yr6));
        PlainCommandStatusStore legacyStore = new PlainCommandStatusStore();
        legacyStore.statuses.put(
                BigId.fromLong(7, 1L),
                buildAdjudicationStatus(BigId.fromLong(7, 71L), "obs-mix-legacy", "MSCU 777777-7", yr6.plusSeconds(10)));

        List<IObsSystemDatabase> mixedDbs = List.of(stubObsDb(6, pgStore), stubObsDb(7, legacyStore));
        IDatabaseRegistry mixedReg = mockRegistry(mixedDbs, null);
        FederatedDatabase mixedFedDb = new FederatedDatabase(mixedReg);

        List<ICommandStatus> mixedOut;
        try (Stream<ICommandStatus> s = VehicleIncidentAggregator.selectCommandStatusesForSpec(
                mixedFedDb, null, filter, spec("MSCU7777777", VehicleIncidentAggregator.MatchMode.EQUALS))) {
            mixedOut = s.toList();
        }
        assertEquals("Mixed federated fallback must return rows from both backing stores", 2, mixedOut.size());
        assertEquals("Mixed federated stores must NOT run partial pushdown", 0, pgStore.pushdownInvocations.size());
        assertEquals(1, pgStore.fallbackSelectFilters.size());
        assertEquals(1, legacyStore.selectCalls.get());
    }

    @Test
    public void cacheUnavailableFallbackPathAlsoUsesResultTextPushdown() throws Exception {
        PreHotFixture fx = new PreHotFixture(true);
        fx.pushdownStore.throwOnSelectEntries = true; // forces cacheReady = false in scanAdjudicationsSinglePass
        Instant yr3 = Instant.now().minusSeconds(86_400L * 1095L);
        fx.addPreHotPass("obs-fallback-pushdown", "MSCU 555666-7", yr3);

        VehicleIncidentAggregator.LocalPassSelection res = VehicleIncidentAggregator.collectLocalNodePasses(
                fx.module,
                fx.db,
                "node-1",
                "Node 1",
                spec("MSCU5556667", VehicleIncidentAggregator.MatchMode.EQUALS),
                Instant.EPOCH,
                Instant.now(),
                200);
        assertEquals(1, res.passes().size());
        assertEquals("obs-fallback-pushdown", res.passes().get(0).occupancyObsId());
        assertEquals("Cache-unavailable fallback must still invoke selectEntriesMatchingResultText",
                1, fx.pushdownStore.pushdownInvocations.size());
        assertEquals("MSCU5556667", fx.pushdownStore.pushdownInvocations.get(0).normalizedAlnumToken());
        assertTrue(fx.pushdownStore.pushdownInvocations.get(0).orderedNewestFirst());
        assertEquals(0, fx.pushdownStore.pushdownInvocations.get(0).maxRows());
        assertTrue(fx.pushdownStore.pushdownStreamClosedFlags.get(0).get());
    }

    @Test
    public void fieldScopedNormalizedJsonPushdownPreferredOverResultTextForPositiveModes() throws Exception {
        FieldScopedPushdownCommandStatusStore fieldStore = new FieldScopedPushdownCommandStatusStore();
        PreHotFixture fx = new PreHotFixture(fieldStore);

        Instant yr7 = Instant.now().minusSeconds(86_400L * 2555L);
        fx.addPreHotPass("obs-olu-1", "OLU0 123456-7", yr7);
        fx.addPreHotPass("obs-olu-mid", "XOLU0 999999-1", yr7.plusSeconds(120));
        // Feedback mentions "OLU0" while vehicleId is unrelated -> field-scoped pushdown ignores it
        fx.addPreHotPassWithFeedback("obs-false-pos", "HLXU 888888-0", "Note: OLU0 false positive in feedback", yr7.plusSeconds(240));

        // 1. EQUALS prefers selectEntriesMatchingNormalizedJsonField("vehicleId", token, true, 0)
        //    with ZERO calls to selectEntriesMatchingResultText
        VehicleIncidentAggregator.LocalPassSelection eqRes = VehicleIncidentAggregator.collectLocalNodePasses(
                fx.module,
                fx.db,
                "node-1",
                "Node 1",
                spec("olu0-1234567", VehicleIncidentAggregator.MatchMode.EQUALS),
                Instant.EPOCH,
                Instant.now(),
                200);
        assertEquals(1, eqRes.passes().size());
        assertEquals(0, eqRes.preTruncatedCount());
        assertEquals("obs-olu-1", eqRes.passes().get(0).occupancyObsId());
        assertEquals("EQUALS must prefer selectEntriesMatchingNormalizedJsonField",
                1, fieldStore.fieldScopedInvocations.size());
        assertEquals("EQUALS must make 0 calls to legacy selectEntriesMatchingResultText",
                0, fieldStore.resultTextInvocations.size());
        FieldScopedPushdownInvocation eqCall = fieldStore.fieldScopedInvocations.get(0);
        assertEquals("vehicleId", eqCall.jsonFieldName());
        assertEquals("OLU01234567", eqCall.normalizedAlnumToken());
        assertTrue(eqCall.orderedNewestFirst());
        assertEquals("EQUALS must pass maxRows=0", 0, eqCall.maxRows());
        assertTrue(fieldStore.fieldScopedStreamClosedFlags.get(0).get());

        // 2. CONTAINS prefers selectEntriesMatchingNormalizedJsonField with bounded maxRows = adjMaxRows + 1
        //    and preserves exact totalMatched when total matches < adjMaxRows
        int callsBeforeContains = fieldStore.fieldScopedInvocations.size();
        int expectedCapForLimit1 = VehicleIncidentAggregator.computeNonEmptyAdjudicationRowCap(1);
        VehicleIncidentAggregator.LocalPassSelection containsRes = VehicleIncidentAggregator.collectLocalNodePasses(
                fx.module,
                fx.db,
                "node-1",
                "Node 1",
                spec("OLU0", VehicleIncidentAggregator.MatchMode.CONTAINS),
                Instant.EPOCH,
                Instant.now(),
                1);
        assertEquals(1, containsRes.passes().size());
        assertEquals("Exact preTruncatedCount preserved when total matches (2) < adjMaxRows",
                1, containsRes.preTruncatedCount());
        assertEquals("obs-olu-mid", containsRes.passes().get(0).occupancyObsId());
        assertEquals(callsBeforeContains + 1, fieldStore.fieldScopedInvocations.size());
        assertEquals(0, fieldStore.resultTextInvocations.size());
        FieldScopedPushdownInvocation containsCall = fieldStore.fieldScopedInvocations.get(callsBeforeContains);
        assertEquals("vehicleId", containsCall.jsonFieldName());
        assertEquals("OLU0", containsCall.normalizedAlnumToken());
        assertTrue(containsCall.orderedNewestFirst());
        assertEquals(expectedCapForLimit1 + 1, containsCall.maxRows());
        assertTrue(fieldStore.fieldScopedStreamClosedFlags.get(callsBeforeContains).get());

        // 3. STARTS_WITH prefers selectEntriesMatchingNormalizedJsonField with bounded maxRows = adjMaxRows + 1
        //    and filters out substring-only match in Java
        int callsBeforeSw = fieldStore.fieldScopedInvocations.size();
        int expectedCapForLimit200 = VehicleIncidentAggregator.computeNonEmptyAdjudicationRowCap(200);
        VehicleIncidentAggregator.LocalPassSelection swRes = VehicleIncidentAggregator.collectLocalNodePasses(
                fx.module,
                fx.db,
                "node-1",
                "Node 1",
                spec("OLU0", VehicleIncidentAggregator.MatchMode.STARTS_WITH),
                Instant.EPOCH,
                Instant.now(),
                200);
        assertEquals(1, swRes.passes().size());
        assertEquals(0, swRes.preTruncatedCount());
        assertEquals("obs-olu-1", swRes.passes().get(0).occupancyObsId());
        assertEquals(callsBeforeSw + 1, fieldStore.fieldScopedInvocations.size());
        assertEquals(0, fieldStore.resultTextInvocations.size());
        FieldScopedPushdownInvocation swCall = fieldStore.fieldScopedInvocations.get(callsBeforeSw);
        assertEquals("vehicleId", swCall.jsonFieldName());
        assertEquals("OLU0", swCall.normalizedAlnumToken());
        assertTrue(swCall.orderedNewestFirst());
        assertEquals(expectedCapForLimit200 + 1, swCall.maxRows());
        assertTrue(fieldStore.fieldScopedStreamClosedFlags.get(callsBeforeSw).get());

        // 4. NOT_EQUALS skips both pushdown methods and falls back to selectEntries
        int callsBeforeNeq = fieldStore.fieldScopedInvocations.size();
        int fallbacksBeforeNeq = fieldStore.fallbackSelectFilters.size();
        VehicleIncidentAggregator.LocalPassSelection neqRes = VehicleIncidentAggregator.collectLocalNodePasses(
                fx.module,
                fx.db,
                "node-1",
                "Node 1",
                spec("OLU01234567", VehicleIncidentAggregator.MatchMode.NOT_EQUALS),
                Instant.EPOCH,
                Instant.now(),
                200);
        assertEquals(2, neqRes.passes().size());
        assertEquals(callsBeforeNeq, fieldStore.fieldScopedInvocations.size());
        assertEquals(0, fieldStore.resultTextInvocations.size());
        assertTrue(fieldStore.fallbackSelectFilters.size() > fallbacksBeforeNeq);
    }

    @Test
    public void federatedNormalizedJsonFieldPushdownMergesNewestFirstAndFallsBackToResultTextWhenMissingOrFailing()
            throws Exception {
        FieldScopedPushdownCommandStatusStore storeA = new FieldScopedPushdownCommandStatusStore();
        FieldScopedPushdownCommandStatusStore storeB = new FieldScopedPushdownCommandStatusStore();
        Instant yr4 = Instant.now().minusSeconds(86_400L * 1460L);

        storeA.statuses.put(BigId.fromLong(3, 1L),
                buildAdjudicationStatus(BigId.fromLong(3, 101L), "obs-a-old", "OLU0 000001-1", yr4));
        storeA.statuses.put(BigId.fromLong(3, 2L),
                buildAdjudicationStatus(BigId.fromLong(3, 102L), "obs-a-new", "OLU0 000002-2", yr4.plusSeconds(300)));
        storeB.statuses.put(BigId.fromLong(4, 1L),
                buildAdjudicationStatus(BigId.fromLong(4, 201L), "obs-b-mid", "OLU0 000003-3", yr4.plusSeconds(200)));
        storeB.statuses.put(BigId.fromLong(4, 2L),
                buildAdjudicationStatus(BigId.fromLong(4, 202L), "obs-b-newest", "OLU0 000004-4", yr4.plusSeconds(400)));

        InMemorySystemStateDatabase emptyMemDb = new InMemorySystemStateDatabase(0);
        IObsSystemDatabase emptyApiDb = stubObsDb(1, new EmptyCommandStatusStore());
        IObsSystemDatabase dbA = stubObsDb(3, storeA);
        IObsSystemDatabase dbB = stubObsDb(4, storeB);

        List<IObsSystemDatabase> registered = List.of(emptyMemDb, emptyApiDb, dbA, dbB);
        IDatabaseRegistry regBase = mockRegistry(registered, null);
        FederatedDatabase fedDb = new FederatedDatabase(regBase);
        IDatabaseRegistry regWithFed = mockRegistry(registered, fedDb);

        CommandStatusFilter filter = new CommandStatusFilter.Builder()
                .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                .build();

        assertTrue(VehicleIncidentAggregator.supportsFieldScopedJsonPushdown(fedDb, regWithFed, filter));

        VehicleIncidentAggregator.CommandStatusSelection sel = VehicleIncidentAggregator.selectCommandStatusesForSpec(
                fedDb, regWithFed, filter, spec("OLU0", VehicleIncidentAggregator.MatchMode.CONTAINS), 3);
        assertTrue(sel.fieldScopedPushdown());
        assertTrue(sel.boundedFieldScopedPushdown());
        assertFalse(sel.resultTextPushdown());
        assertFalse(sel.boundedNonEmptyPushdown());

        List<ICommandStatus> merged;
        try (Stream<ICommandStatus> s = sel.stream()) {
            merged = s.toList();
        }
        assertEquals(3, merged.size());
        assertEquals(yr4.plusSeconds(400), merged.get(0).getReportTime());
        assertEquals(yr4.plusSeconds(300), merged.get(1).getReportTime());
        assertEquals(yr4.plusSeconds(200), merged.get(2).getReportTime());
        assertEquals(1, storeA.fieldScopedInvocations.size());
        assertEquals(1, storeB.fieldScopedInvocations.size());
        assertEquals("vehicleId", storeA.fieldScopedInvocations.get(0).jsonFieldName());
        assertEquals("vehicleId", storeB.fieldScopedInvocations.get(0).jsonFieldName());
        assertEquals(3, storeA.fieldScopedInvocations.get(0).maxRows());
        assertEquals(3, storeB.fieldScopedInvocations.get(0).maxRows());
        assertEquals(0, storeA.resultTextInvocations.size());
        assertEquals(0, storeB.resultTextInvocations.size());
        assertTrue(storeA.fieldScopedStreamClosedFlags.get(0).get());
        assertTrue(storeB.fieldScopedStreamClosedFlags.get(0).get());

        // Runtime failure in selectEntriesMatchingNormalizedJsonField falls back cleanly to
        // selectEntriesMatchingResultText with maxRows=0 (never truncating result::text on row cap)
        storeA.throwOnFieldScopedPushdown = true;
        VehicleIncidentAggregator.CommandStatusSelection fallbackSel =
                VehicleIncidentAggregator.selectCommandStatusesForSpec(
                        dbA, null, filter, spec("OLU0", VehicleIncidentAggregator.MatchMode.CONTAINS), 70);
        assertFalse(fallbackSel.fieldScopedPushdown());
        assertTrue(fallbackSel.resultTextPushdown());
        List<ICommandStatus> fallbackRows;
        try (Stream<ICommandStatus> s = fallbackSel.stream()) {
            fallbackRows = s.toList();
        }
        assertEquals(2, fallbackRows.size());
        assertEquals(1, storeA.resultTextInvocations.size());
        assertEquals("Fallback to result::text after field-scoped failure must clear row cap (>1)",
                0, storeA.resultTextInvocations.get(0).maxRows());
        assertTrue(storeA.resultTextStreamClosedFlags.get(0).get());
        storeA.throwOnFieldScopedPushdown = false;

        // Mixed FederatedDatabase (1 field-scoped store + 1 legacy result-text-only store)
        // falls back cleanly to selectEntriesMatchingResultText across BOTH stores
        PushdownCapableCommandStatusStore legacyStore = new PushdownCapableCommandStatusStore();
        legacyStore.statuses.put(BigId.fromLong(5, 1L),
                buildAdjudicationStatus(BigId.fromLong(5, 301L), "obs-legacy", "OLU0 000005-5", yr4.plusSeconds(500)));
        List<IObsSystemDatabase> mixedDbs = List.of(dbA, stubObsDb(5, legacyStore));
        FederatedDatabase mixedFed = new FederatedDatabase(mockRegistry(mixedDbs, null));
        IDatabaseRegistry mixedReg = mockRegistry(mixedDbs, mixedFed);

        assertFalse("Mixed federated stores where one lacks selectEntriesMatchingNormalizedJsonField must report false",
                VehicleIncidentAggregator.supportsFieldScopedJsonPushdown(mixedFed, mixedReg, filter));
        int fieldCallsBeforeMixed = storeA.fieldScopedInvocations.size();
        int textCallsBeforeMixed = storeA.resultTextInvocations.size();
        VehicleIncidentAggregator.CommandStatusSelection mixedSel =
                VehicleIncidentAggregator.selectCommandStatusesForSpec(
                        mixedFed, mixedReg, filter, spec("OLU0", VehicleIncidentAggregator.MatchMode.CONTAINS), 0);
        assertFalse(mixedSel.fieldScopedPushdown());
        assertTrue(mixedSel.resultTextPushdown());
        List<ICommandStatus> mixedRows;
        try (Stream<ICommandStatus> s = mixedSel.stream()) {
            mixedRows = s.toList();
        }
        assertEquals(3, mixedRows.size());
        assertEquals("Mixed federated stores must not invoke field-scoped pushdown partially",
                fieldCallsBeforeMixed, storeA.fieldScopedInvocations.size());
        assertEquals(textCallsBeforeMixed + 1, storeA.resultTextInvocations.size());
        assertEquals(1, legacyStore.pushdownInvocations.size());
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

    private static AdjudicationControl createTestAdjudicationControl() {
        IdEncoder dummyEncoder = new IdEncoder() {
            @Override
            public String encodeID(BigId internalID) {
                return "obs-" + internalID.getIdAsLong();
            }

            @Override
            public BigId decodeID(String encodedID) {
                return null;
            }
        };
        IdEncoders dummyEncoders = (IdEncoders) Proxy.newProxyInstance(
                IdEncoders.class.getClassLoader(),
                new Class<?>[]{IdEncoders.class},
                (proxy, method, args) -> dummyEncoder);
        ISensorHub dummyHub = (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> "getIdEncoders".equals(method.getName()) ? dummyEncoders : null);
        LaneSystem lane = new LaneSystem() {
            @Override
            public ISensorHub getParentHub() {
                return dummyHub;
            }
        };
        return new AdjudicationControl(lane) {};
    }

    private static ICommandStatus buildAdjudicationStatus(
            BigId commandId,
            String occupancyObsId,
            String vehicleId,
            Instant reportTime
    ) throws Exception {
        return buildAdjudicationStatus(commandId, occupancyObsId, vehicleId, "Verified transit", reportTime);
    }

    private static ICommandStatus buildAdjudicationStatus(
            BigId commandId,
            String occupancyObsId,
            String vehicleId,
            String feedback,
            Instant reportTime
    ) throws Exception {
        AdjudicationControl adjControl = createTestAdjudicationControl();
        Method createResult = AdjudicationControl.class.getDeclaredMethod(
                "createResultData", Adjudication.class, String.class);
        createResult.setAccessible(true);
        Adjudication adj = new Adjudication.Builder()
                .feedback(feedback)
                .adjudicationCode(1)
                .isotopes(List.of())
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.NONE)
                .filePaths(List.of())
                .occupancyObsId(occupancyObsId)
                .vehicleId(vehicleId)
                .build();
        DataBlock resBlock = (DataBlock) createResult.invoke(adjControl, adj, "operator");
        return new CommandStatus.Builder()
                .withCommand(commandId)
                .withReportTime(reportTime)
                .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                .withResult(CommandResult.withData(resBlock))
                .build();
    }

    private static IObsSystemDatabase stubObsDb(int dbNum, ICommandStatusStore cmdStatusStore) {
        ICommandStore cmdStore = (ICommandStore) Proxy.newProxyInstance(
                ICommandStore.class.getClassLoader(),
                new Class<?>[]{ICommandStore.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getStatusReports" -> cmdStatusStore;
                    default -> null;
                });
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

    private static final class PreHotFixture {
        final String laneUid = "urn:osh:system:lane:lane-1";
        final BigId laneSysId = BigId.fromLong(1, 10L);
        final BigId occDsId = BigId.fromLong(1, 20L);
        final BigId cmdStreamId = BigId.fromLong(1, 30L);
        final PushdownCapableCommandStatusStore pushdownStore;
        final FieldScopedPushdownCommandStatusStore fieldScopedStore;
        final PlainCommandStatusStore plainStore;
        final ICommandStatusStore activeStatusStore;
        final Map<BigId, IObsData> obsById = new LinkedHashMap<>();
        final Map<String, BigId> obsIdByEncoded = new LinkedHashMap<>();
        final Map<BigId, String> encodedByObsId = new LinkedHashMap<>();
        final IObsSystemDatabase db;
        final OSCARServiceModule module;
        long nextSeq = 100L;

        PreHotFixture(boolean pushdownEnabled) {
            this(pushdownEnabled ? new PushdownCapableCommandStatusStore() : new PlainCommandStatusStore());
        }

        PreHotFixture(ICommandStatusStore statusStore) {
            this.pushdownStore = statusStore instanceof PushdownCapableCommandStatusStore ps ? ps : null;
            this.fieldScopedStore = statusStore instanceof FieldScopedPushdownCommandStatusStore fs ? fs : null;
            this.plainStore = statusStore instanceof PlainCommandStatusStore pl ? pl : null;
            this.activeStatusStore = statusStore;

            @SuppressWarnings({"rawtypes", "unchecked"})
            DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
            IDataStreamInfo occDsInfo = new DataStreamInfo.Builder()
                    .withSystem(new FeatureId(laneSysId, laneUid))
                    .withName("occupancy")
                    .withRecordDescription(occStruct)
                    .withRecordEncoding(new TextEncodingImpl())
                    .build();

            IDataStreamStore dsStore = (IDataStreamStore) Proxy.newProxyInstance(
                    IDataStreamStore.class.getClassLoader(),
                    new Class<?>[]{IDataStreamStore.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "selectEntries" -> Stream.<Map.Entry<DataStreamKey, IDataStreamInfo>>of(
                                new AbstractMap.SimpleImmutableEntry<>(new DataStreamKey(occDsId), occDsInfo));
                        case "get" -> occDsId.equals(((DataStreamKey) args[0]).getInternalID()) ? occDsInfo : null;
                        default -> Stream.empty();
                    });

            IObsStore obsStore = new EmptyObsStore() {
                @Override
                public IDataStreamStore getDataStreams() {
                    return dsStore;
                }

                @Override
                public IObsData get(Object key) {
                    return obsById.get(key);
                }

                @Override
                public Stream<Map.Entry<BigId, IObsData>> selectEntries(ObsFilter filter, Set<ObsField> fields) {
                    Collection<BigId> ids = filter != null ? filter.getInternalIDs() : null;
                    if (ids != null) {
                        return obsById.entrySet().stream().filter(e -> ids.contains(e.getKey()));
                    }
                    return Stream.empty();
                }
            };

            AdjudicationControl adjControl = createTestAdjudicationControl();
            ICommandStreamInfo adjStreamInfo = new CommandStreamInfo.Builder()
                    .withSystem(new FeatureId(laneSysId, laneUid))
                    .withName(AdjudicationControl.NAME)
                    .withRecordDescription(adjControl.getCommandDescription())
                    .withRecordEncoding(new TextEncodingImpl())
                    .withResultDescription(adjControl.getResultDescription())
                    .withResultEncoding(new TextEncodingImpl())
                    .build();

            ICommandStreamStore cmdStreamStore = (ICommandStreamStore) Proxy.newProxyInstance(
                    ICommandStreamStore.class.getClassLoader(),
                    new Class<?>[]{ICommandStreamStore.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "selectEntries" -> Stream.<Map.Entry<CommandStreamKey, ICommandStreamInfo>>of(
                                new AbstractMap.SimpleImmutableEntry<>(new CommandStreamKey(cmdStreamId), adjStreamInfo));
                        case "get" -> cmdStreamId.equals(((CommandStreamKey) args[0]).getInternalID()) ? adjStreamInfo : null;
                        default -> Stream.empty();
                    });

            ICommandStore cmdStore = (ICommandStore) Proxy.newProxyInstance(
                    ICommandStore.class.getClassLoader(),
                    new Class<?>[]{ICommandStore.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getCommandStreams" -> cmdStreamStore;
                        case "getStatusReports" -> activeStatusStore;
                        default -> null;
                    });

            ISystemDescStore sysStore = (ISystemDescStore) Proxy.newProxyInstance(
                    ISystemDescStore.class.getClassLoader(),
                    new Class<?>[]{ISystemDescStore.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "selectEntries", "select" -> Stream.empty();
                        default -> null;
                    });

            this.db = (IObsSystemDatabase) Proxy.newProxyInstance(
                    IObsSystemDatabase.class.getClassLoader(),
                    new Class<?>[]{IObsSystemDatabase.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getDatabaseNum" -> 1;
                        case "getObservationStore" -> obsStore;
                        case "getDataStreamStore" -> dsStore;
                        case "getCommandStore" -> cmdStore;
                        case "getCommandStreamStore" -> cmdStreamStore;
                        case "getCommandStatusStore" -> activeStatusStore;
                        case "getSystemDescStore" -> sysStore;
                        default -> null;
                    });

            IdEncoder obsEncoder = new IdEncoder() {
                @Override
                public String encodeID(BigId internalID) {
                    return encodedByObsId.getOrDefault(internalID, "obs-" + internalID.getIdAsLong());
                }

                @Override
                public BigId decodeID(String encodedID) {
                    return obsIdByEncoded.get(encodedID);
                }
            };
            IdEncoder simpleEncoder = new IdEncoder() {
                @Override
                public String encodeID(BigId internalID) {
                    return "id-" + internalID.getIdAsLong();
                }

                @Override
                public BigId decodeID(String encodedID) {
                    return null;
                }
            };
            IdEncoders encoders = (IdEncoders) Proxy.newProxyInstance(
                    IdEncoders.class.getClassLoader(),
                    new Class<?>[]{IdEncoders.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getObsIdEncoder" -> obsEncoder;
                        case "getDataStreamIdEncoder", "getCommandIdEncoder",
                                "getCommandStreamIdEncoder", "getSystemIdEncoder" -> simpleEncoder;
                        default -> simpleEncoder;
                    });
            IDatabaseRegistry registry = mockRegistry(List.of(db), null);
            ISensorHub hub = (ISensorHub) Proxy.newProxyInstance(
                    ISensorHub.class.getClassLoader(),
                    new Class<?>[]{ISensorHub.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getIdEncoders" -> encoders;
                        case "getDatabaseRegistry" -> registry;
                        case "getModuleRegistry" -> (ModuleRegistry) null;
                        default -> null;
                    });

            this.module = new OSCARServiceModule() {
                @Override
                public ISensorHub getParentHub() {
                    return hub;
                }
            };
        }

        void addPreHotPass(String encodedObsId, String vehicleId, Instant when) throws Exception {
            addPreHotPassWithFeedback(encodedObsId, vehicleId, "Verified transit", when);
        }

        void addPreHotPassWithFeedback(
                String encodedObsId,
                String vehicleId,
                String feedback,
                Instant when
        ) throws Exception {
            long seq = nextSeq++;
            BigId obsId = BigId.fromLong(1, seq);
            obsIdByEncoded.put(encodedObsId, obsId);
            encodedByObsId.put(obsId, encodedObsId);

            Occupancy occ = new Occupancy.Builder()
                    .occupancyCount((int) seq)
                    .startTime(when.getEpochSecond())
                    .endTime(when.plusSeconds(12).getEpochSecond())
                    .gammaAlarm(true)
                    .neutronAlarm(false)
                    .maxGammaCount(2100)
                    .maxNeutronCount(10)
                    .adjudicatedIds(List.of("code:1"))
                    .build();
            obsById.put(obsId, new ObsData.Builder()
                    .withDataStream(occDsId)
                    .withPhenomenonTime(when)
                    .withResultTime(when.plusSeconds(12))
                    .withResult(Occupancy.fromOccupancy(occ))
                    .build());

            BigId cmdId = BigId.fromLong(1, 10_000L + seq);
            ICommandStatus status = buildAdjudicationStatus(
                    cmdId, encodedObsId, vehicleId, feedback, when.plusSeconds(20));
            BigId statusId = BigId.fromLong(1, 20_000L + seq);
            if (pushdownStore != null) {
                pushdownStore.statuses.put(statusId, status);
            } else if (fieldScopedStore != null) {
                fieldScopedStore.statuses.put(statusId, status);
            } else {
                plainStore.statuses.put(statusId, status);
            }
        }
    }
}
