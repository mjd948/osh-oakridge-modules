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

import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.AdjudicationHotContext;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.CommandStatusSelection;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.MatchMode;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.OcrHotContext;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.OcrMatchSummary;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.RawAdjudicationEntry;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.VehicleIncidentSpec;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.data.IObsData;
import org.sensorhub.api.database.IDatabaseRegistry;
import org.sensorhub.api.database.IFederatedDatabase;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.command.CommandFilter;
import org.sensorhub.api.datastore.command.CommandStatusFilter;
import org.sensorhub.api.datastore.command.CommandStreamFilter;
import org.sensorhub.api.datastore.command.ICommandStatusStore;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.impl.database.registry.FederatedDatabase;
import org.sensorhub.impl.datastore.mem.InMemoryCommandStatusStore;
import org.sensorhub.impl.utils.rad.model.VehicleOcrResult;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Package-private collaborator for cold adjudication scans, reflective PostgreSQL
 * {@link ICommandStatusStore} pushdown &amp; multi-store merge, cold OCR CQL2 pushdown,
 * and bounded backward time-chunk scans for {@link VehicleIncidentAggregator}.
 */
final class VehicleColdCqlMergeHelper {

    private static final long[] BOUNDED_ADJ_CHUNK_DAYS = {90L, 365L, 1095L};
    private static final long[] BOUNDED_OCR_CHUNK_DAYS = {30L, 90L, 365L};
    private static final long[] BOUNDED_FILTERED_OCR_CHUNK_DAYS = {30L, 90L, 365L, 1095L};
    private static final int MAX_FALLBACK_OCR_CHUNKS_WHEN_COUNT_UNAVAILABLE = 12;

    private static final String RESULT_TEXT_PUSHDOWN_METHOD_NAME = "selectEntriesMatchingResultText";
    private static final String NON_EMPTY_JSON_FIELD_PUSHDOWN_METHOD_NAME = "selectEntriesWithNonEmptyJsonField";
    private static final String NORMALIZED_JSON_FIELD_PUSHDOWN_METHOD_NAME = "selectEntriesMatchingNormalizedJsonField";
    private static final String ADJUDICATION_VEHICLE_ID_JSON_FIELD = "vehicleId";
    private static final int MAX_NON_EMPTY_ADJUDICATION_ROWS = 5_000;

    private static final ClassValue<Optional<Method>> RESULT_TEXT_PUSHDOWN_METHOD_CACHE = new ClassValue<>() {
        @Override
        protected Optional<Method> computeValue(Class<?> type) {
            return lookupCommandStatusPushdownMethod(
                    type,
                    RESULT_TEXT_PUSHDOWN_METHOD_NAME,
                    CommandStatusFilter.class,
                    String.class,
                    boolean.class,
                    int.class);
        }
    };

    private static final ClassValue<Optional<Method>> NON_EMPTY_JSON_FIELD_PUSHDOWN_METHOD_CACHE = new ClassValue<>() {
        @Override
        protected Optional<Method> computeValue(Class<?> type) {
            return lookupCommandStatusPushdownMethod(
                    type,
                    NON_EMPTY_JSON_FIELD_PUSHDOWN_METHOD_NAME,
                    CommandStatusFilter.class,
                    String.class,
                    boolean.class,
                    int.class);
        }
    };

    private static final ClassValue<Optional<Method>> NORMALIZED_JSON_FIELD_PUSHDOWN_METHOD_CACHE = new ClassValue<>() {
        @Override
        protected Optional<Method> computeValue(Class<?> type) {
            return lookupCommandStatusPushdownMethod(
                    type,
                    NORMALIZED_JSON_FIELD_PUSHDOWN_METHOD_NAME,
                    CommandStatusFilter.class,
                    String.class,
                    String.class,
                    boolean.class,
                    int.class);
        }
    };

    private record ResultTextPushdownTarget(
            ICommandStatusStore store,
            Method method,
            CommandStatusFilter filter
    ) {}

    private VehicleColdCqlMergeHelper() {}

    static int countMatchesAtOrAfter(Map<String, Instant> matchedRecencyByObsId, Instant floor) {
        if (matchedRecencyByObsId == null || matchedRecencyByObsId.isEmpty()) {
            return 0;
        }
        if (floor == null) {
            return matchedRecencyByObsId.size();
        }
        int count = 0;
        for (Instant ts : matchedRecencyByObsId.values()) {
            if (ts != null && !ts.isBefore(floor)) {
                count++;
            }
        }
        return count;
    }

    static Instant kthNewestInstant(Map<String, Instant> matchedRecencyByObsId, int k) {
        if (matchedRecencyByObsId == null || k <= 0 || matchedRecencyByObsId.size() < k) {
            return null;
        }
        List<Instant> times = new ArrayList<>(matchedRecencyByObsId.size());
        for (Instant ts : matchedRecencyByObsId.values()) {
            times.add(ts != null ? ts : Instant.EPOCH);
        }
        times.sort(Comparator.reverseOrder());
        return times.get(k - 1);
    }

    static Instant computeBoundedPreHotEnd(Instant widenedEnd, Instant slotHotStart) {
        if (widenedEnd != null && widenedEnd.isBefore(slotHotStart)) {
            return widenedEnd;
        }
        return slotHotStart.isAfter(Instant.EPOCH) ? slotHotStart.minusMillis(1L) : slotHotStart;
    }

    static CommandStatusFilter buildAdjudicationRangeFilter(
            Set<BigId> cmdStreamBigIds,
            Instant effectiveStart,
            Instant effectiveEnd
    ) {
        Instant preIssueStart = VehicleIncidentAggregator.subtractSecondsClamped(effectiveStart, 86_400L);
        Instant preIssueEnd = VehicleIncidentAggregator.addSecondsClamped(effectiveEnd, 3_600L);
        return new CommandStatusFilter.Builder()
                .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                .withReportTimeDuring(effectiveStart, VehicleIncidentAggregator.clampSqlEnd(effectiveEnd))
                .withCommands(new CommandFilter.Builder()
                        .withCommandStreams(cmdStreamBigIds)
                        .withIssueTimeDuring(preIssueStart, preIssueEnd)
                        .build())
                .build();
    }

    static void executePreHotOrFallbackScans(
            IObsSystemDatabase db,
            IDatabaseRegistry dbRegistry,
            IObsStore obsStore,
            Instant start,
            Instant end,
            VehicleIncidentSpec spec,
            int cappedLimit,
            AdjudicationHotContext adjHotCtx,
            OcrHotContext ocrHotCtx,
            Map<String, List<RawAdjudicationEntry>> rawAdjudicationsByObsId,
            Set<String> adjMatchedObsIds,
            AtomicBoolean adjHitCap,
            Map<String, OcrMatchSummary> ocrByObsId,
            Map<String, String> ocrLaneByObsId,
            Set<String> ocrMatchedObsIds,
            AtomicLong skippedPreHotOcrCount,
            AtomicBoolean ocrPreHotTruncated,
            Map<String, Instant> matchedRecencyByObsId
    ) {
        boolean isWarmupProbe = "__WARMUP__".equals(spec.rawVehicleId());
        boolean adjNeedsFallback = adjHotCtx.hasStreams() && !adjHotCtx.cacheReady();
        boolean ocrNeedsFallback = ocrHotCtx.hasStreams() && !ocrHotCtx.cacheReady();
        boolean adjNeedsPreHot = adjHotCtx.hasStreams() && adjHotCtx.cacheReady() && !isWarmupProbe
                && (start == null || start.equals(Instant.EPOCH) || start.isBefore(adjHotCtx.slotHotStart()));
        boolean ocrNeedsPreHot = ocrHotCtx.hasStreams() && ocrHotCtx.cacheReady() && !isWarmupProbe
                && (start == null || start.equals(Instant.EPOCH) || start.isBefore(ocrHotCtx.slotHotStart()));

        // If either active store could not serve from its rolling hot cache, execute fallback scans
        // independently without cross-store hot short-circuiting so uncached recent passes are never missed.
        if (adjNeedsFallback || ocrNeedsFallback) {
            if (adjNeedsFallback) {
                scanAdjudicationsFallback(
                        db, dbRegistry, adjHotCtx, start, spec, cappedLimit,
                        rawAdjudicationsByObsId, adjMatchedObsIds, adjHitCap);
            } else if (adjNeedsPreHot) {
                scanAdjudicationsPreHotSinglePass(
                        db, dbRegistry, adjHotCtx, start, spec, cappedLimit,
                        rawAdjudicationsByObsId, adjMatchedObsIds, adjHitCap, matchedRecencyByObsId);
            }
            if (ocrNeedsFallback) {
                scanVehicleOcrFallback(
                        obsStore, ocrHotCtx, start, spec, cappedLimit,
                        ocrByObsId, ocrLaneByObsId, ocrMatchedObsIds,
                        skippedPreHotOcrCount, ocrPreHotTruncated);
            } else if (ocrNeedsPreHot) {
                scanVehicleOcrPreHotStandard(
                        obsStore, ocrHotCtx, start, spec, cappedLimit,
                        ocrByObsId, ocrLaneByObsId, ocrMatchedObsIds,
                        skippedPreHotOcrCount, ocrPreHotTruncated, matchedRecencyByObsId, adjHitCap);
            }
            return;
        }

        if (!adjNeedsPreHot && !ocrNeedsPreHot) {
            return;
        }

        // Case 4 (IS_NOT_EMPTY) and Case 5 (NOT_EQUALS / IS_EMPTY): preserve existing behavior,
        // including IS_NOT_EMPTY non-empty JSON pushdown and metadata-counted OCR truncation.
        boolean isPositiveFilterMode = spec.matchMode() == MatchMode.STARTS_WITH
                || spec.matchMode() == MatchMode.CONTAINS
                || spec.matchMode() == MatchMode.EQUALS;
        if (!isPositiveFilterMode || cappedLimit <= 0) {
            if (adjNeedsPreHot) {
                scanAdjudicationsPreHotSinglePass(
                        db, dbRegistry, adjHotCtx, start, spec, cappedLimit,
                        rawAdjudicationsByObsId, adjMatchedObsIds, adjHitCap, matchedRecencyByObsId);
            }
            if (ocrNeedsPreHot) {
                scanVehicleOcrPreHotStandard(
                        obsStore, ocrHotCtx, start, spec, cappedLimit,
                        ocrByObsId, ocrLaneByObsId, ocrMatchedObsIds,
                        skippedPreHotOcrCount, ocrPreHotTruncated, matchedRecencyByObsId, adjHitCap);
            }
            return;
        }

        // Compute the effective hot-window floor covering all active stores so cross-store
        // hot-first decisions only count matches strictly newer than every pre-hot scan range.
        Instant effectiveHotFloor = null;
        if (adjHotCtx.hasStreams()) {
            effectiveHotFloor = VehicleIncidentAggregator.maxInstant(effectiveHotFloor, adjHotCtx.slotHotStart());
        }
        if (ocrHotCtx.hasStreams()) {
            effectiveHotFloor = VehicleIncidentAggregator.maxInstant(effectiveHotFloor, ocrHotCtx.slotHotStart());
        }
        boolean endCoversHotWindow = effectiveHotFloor != null
                && (end == null || !end.isBefore(effectiveHotFloor));

        int combinedHotMatches = 0;
        if (endCoversHotWindow) {
            for (Instant ts : matchedRecencyByObsId.values()) {
                if (ts != null && !ts.isBefore(effectiveHotFloor) && (end == null || !ts.isAfter(end))) {
                    combinedHotMatches++;
                }
            }
        }

        // Case 1: combined hot matches > cappedLimit -> every pre-hot adjudication and pre-hot OCR
        // read is strictly older than all combinedHotMatches hot passes, and truncated=true is
        // already guaranteed. Skip BOTH pre-hot SQL and pre-hot cold Parquet scans completely!
        if (combinedHotMatches > cappedLimit) {
            return;
        }

        // Case 2: combined hot matches == cappedLimit -> top cappedLimit newest passes are already
        // in RAM; run at most one cheap limit=1 truncation probe per active pre-hot store.
        if (combinedHotMatches == cappedLimit) {
            Set<String> alreadyMatched = matchedRecencyByObsId.keySet();
            if (ocrNeedsPreHot) {
                Instant ocrPreStart = (start == null || start.isBefore(Instant.EPOCH)) ? Instant.EPOCH : start;
                Instant ocrPreEnd = computeBoundedPreHotEnd(ocrHotCtx.widenedEnd(), ocrHotCtx.slotHotStart());
                if (!ocrPreEnd.isBefore(ocrPreStart)
                        && hasMatchingOcrInRange(
                                obsStore, ocrHotCtx.ocrStreamToLane().keySet(),
                                ocrPreStart, ocrPreEnd, spec, alreadyMatched)) {
                    ocrPreHotTruncated.set(true);
                }
            }
            if (adjNeedsPreHot && !ocrPreHotTruncated.get()) {
                Instant adjPreStart = (start == null || start.isBefore(Instant.EPOCH)) ? Instant.EPOCH : start;
                Instant adjPreEnd = computeBoundedPreHotEnd(adjHotCtx.widenedEnd(), adjHotCtx.slotHotStart());
                if (!adjPreEnd.isBefore(adjPreStart)
                        && hasMatchingAdjudicationInRange(
                                db, dbRegistry, adjHotCtx.cmdStreamBigIds(),
                                adjPreStart, adjPreEnd, spec, adjHotCtx.seenCmdKeys(), alreadyMatched)) {
                    adjHitCap.set(true);
                }
            }
            return;
        }

        // Case 3: STARTS_WITH / CONTAINS with 0 < combinedHotMatches < cappedLimit -> hot cache
        // already proved this prefix/substring is active in recent data. When the backing store
        // supports field-scoped JSON pushdown (selectEntriesMatchingNormalizedJsonField), execute
        // ONE single bounded Parallel Seq Scan across [adjPreStart, adjPreEnd] with
        // sqlMaxRows = adjMaxRows + 1 (since commandstatus has no leading reportTime index, 4
        // time-chunked Seq Scans would cost 4x as much). Otherwise fall back to walking pre-hot
        // adjudications backward in expanding time chunks ({90d, 365d, 1095d}).
        boolean isPrefixOrContains = spec.matchMode() == MatchMode.STARTS_WITH
                || spec.matchMode() == MatchMode.CONTAINS;
        if (isPrefixOrContains && combinedHotMatches > 0) {
            Instant adjSatisfiedHorizon = null;
            if (adjNeedsPreHot) {
                Instant adjPreStart = (start == null || start.isBefore(Instant.EPOCH)) ? Instant.EPOCH : start;
                Instant adjPreEnd = computeBoundedPreHotEnd(adjHotCtx.widenedEnd(), adjHotCtx.slotHotStart());
                if (!adjPreEnd.isBefore(adjPreStart)) {
                    CommandStatusFilter preFilter = buildAdjudicationRangeFilter(
                            adjHotCtx.cmdStreamBigIds(), adjPreStart, adjPreEnd);
                    if (supportsFieldScopedJsonPushdown(db, dbRegistry, preFilter)) {
                        scanAdjudicationsPreHotSinglePassWithFilter(
                                db,
                                dbRegistry,
                                adjHotCtx,
                                preFilter,
                                spec,
                                cappedLimit,
                                rawAdjudicationsByObsId,
                                adjMatchedObsIds,
                                adjHitCap,
                                matchedRecencyByObsId
                        );
                        if (cappedLimit > 0 && matchedRecencyByObsId.size() >= cappedLimit) {
                            adjSatisfiedHorizon = kthNewestInstant(matchedRecencyByObsId, cappedLimit);
                        }
                    } else {
                        adjSatisfiedHorizon = scanBoundedFilteredAdjudicationsBackward(
                                db,
                                dbRegistry,
                                adjHotCtx,
                                adjPreStart,
                                adjPreEnd,
                                cappedLimit,
                                spec,
                                rawAdjudicationsByObsId,
                                adjMatchedObsIds,
                                adjHitCap,
                                matchedRecencyByObsId
                        );
                    }
                }
            }
            if (ocrNeedsPreHot) {
                Instant ocrPreStart = (start == null || start.isBefore(Instant.EPOCH)) ? Instant.EPOCH : start;
                Instant ocrPreEnd = computeBoundedPreHotEnd(ocrHotCtx.widenedEnd(), ocrHotCtx.slotHotStart());
                if (!ocrPreEnd.isBefore(ocrPreStart)) {
                    Instant tightenedOcrStart = ocrPreStart;
                    boolean tightenedByAdj = false;
                    if (adjSatisfiedHorizon != null) {
                        Instant kthCutoff = kthNewestInstant(matchedRecencyByObsId, cappedLimit);
                        Instant floorCandidate = kthCutoff != null
                                ? VehicleIncidentAggregator.subtractSecondsClamped(kthCutoff, 3_600L)
                                : adjSatisfiedHorizon;
                        if (floorCandidate.isAfter(ocrPreStart)) {
                            tightenedOcrStart = floorCandidate;
                            tightenedByAdj = true;
                        }
                    }
                    if (!ocrPreEnd.isBefore(tightenedOcrStart)) {
                        scanBoundedFilteredOcrRangeBackward(
                                obsStore,
                                ocrHotCtx.ocrStreamToLane().keySet(),
                                tightenedOcrStart,
                                ocrPreEnd,
                                cappedLimit,
                                spec,
                                ocrHotCtx.ocrStreamToLaneByKey(),
                                ocrByObsId,
                                ocrLaneByObsId,
                                ocrMatchedObsIds,
                                ocrPreHotTruncated,
                                matchedRecencyByObsId,
                                adjHitCap
                        );
                    }
                    if (tightenedByAdj
                            && matchedRecencyByObsId.size() == cappedLimit
                            && !adjHitCap.get()
                            && !ocrPreHotTruncated.get()) {
                        Instant probeEnd = tightenedOcrStart.minusMillis(1L);
                        if (!probeEnd.isBefore(ocrPreStart)
                                && hasMatchingOcrInRange(
                                        obsStore, ocrHotCtx.ocrStreamToLane().keySet(),
                                        ocrPreStart, probeEnd, spec, matchedRecencyByObsId.keySet())) {
                            ocrPreHotTruncated.set(true);
                        }
                    }
                }
            }
            return;
        }

        // combinedHotMatches == 0 (or EQUALS with < cappedLimit hot matches):
        // Execute a single selectCommandStatusesForSpec pre-hot scan for adjudications
        // (bounded at adjMaxRows + 1 for field-scoped STARTS_WITH/CONTAINS, or maxRows = 0 for
        // EQUALS / legacy result-text pushdown) and standard bounded/CQL pre-hot scan for OCR.
        if (adjNeedsPreHot) {
            scanAdjudicationsPreHotSinglePass(
                    db, dbRegistry, adjHotCtx, start, spec, cappedLimit,
                    rawAdjudicationsByObsId, adjMatchedObsIds, adjHitCap, matchedRecencyByObsId);
        }
        if (ocrNeedsPreHot) {
            scanVehicleOcrPreHotStandard(
                    obsStore, ocrHotCtx, start, spec, cappedLimit,
                    ocrByObsId, ocrLaneByObsId, ocrMatchedObsIds,
                    skippedPreHotOcrCount, ocrPreHotTruncated, matchedRecencyByObsId, adjHitCap);
        }
    }

    static void scanAdjudicationsPreHotSinglePass(
            IObsSystemDatabase db,
            IDatabaseRegistry dbRegistry,
            AdjudicationHotContext adjHotCtx,
            Instant start,
            VehicleIncidentSpec spec,
            int cappedLimit,
            Map<String, List<RawAdjudicationEntry>> rawAdjudicationsByObsId,
            Set<String> adjMatchedObsIds,
            AtomicBoolean adjHitCap,
            Map<String, Instant> matchedRecencyByObsId
    ) {
        Instant effectiveStart = (start == null || start.isBefore(Instant.EPOCH)) ? Instant.EPOCH : start;
        Instant effectiveEnd = (adjHotCtx.widenedEnd() != null && adjHotCtx.widenedEnd().isBefore(adjHotCtx.slotHotStart()))
                ? adjHotCtx.widenedEnd()
                : adjHotCtx.slotHotStart();
        if (effectiveEnd.isBefore(effectiveStart)) {
            return;
        }
        CommandStatusFilter preFilter = buildAdjudicationRangeFilter(
                adjHotCtx.cmdStreamBigIds(), effectiveStart, effectiveEnd);
        scanAdjudicationsPreHotSinglePassWithFilter(
                db, dbRegistry, adjHotCtx, preFilter, spec, cappedLimit,
                rawAdjudicationsByObsId, adjMatchedObsIds, adjHitCap, matchedRecencyByObsId);
    }

    static void scanAdjudicationsPreHotSinglePassWithFilter(
            IObsSystemDatabase db,
            IDatabaseRegistry dbRegistry,
            AdjudicationHotContext adjHotCtx,
            CommandStatusFilter preFilter,
            VehicleIncidentSpec spec,
            int cappedLimit,
            Map<String, List<RawAdjudicationEntry>> rawAdjudicationsByObsId,
            Set<String> adjMatchedObsIds,
            AtomicBoolean adjHitCap,
            Map<String, Instant> matchedRecencyByObsId
    ) {
        String singleStreamKey = adjHotCtx.cmdStreamBigIds().size() == 1
                ? VehicleIncidentAggregator.bigIdLookupKey(adjHotCtx.cmdStreamBigIds().iterator().next())
                : "";
        boolean boundRowCap = supportsNonEmptyJsonFieldPushdown(spec)
                || supportsBoundedFieldScopedTokenScan(db, dbRegistry, preFilter, spec, cappedLimit);
        int adjMaxRows = boundRowCap
                ? computeNonEmptyAdjudicationRowCap(cappedLimit)
                : 0;
        int sqlMaxRows = adjMaxRows > 0 ? adjMaxRows + 1 : 0;
        int preSeq = 1;
        int returnedRows = 0;
        CommandStatusSelection selection = selectCommandStatusesForSpec(
                db, dbRegistry, preFilter, spec, sqlMaxRows);
        try (var stream = selection.stream()) {
            var it = stream.iterator();
            while (it.hasNext()) {
                ICommandStatus st = it.next();
                if (selection.isBoundedRowCapPushdown() && adjMaxRows > 0 && returnedRows >= adjMaxRows) {
                    if (adjHitCap != null) {
                        adjHitCap.set(true);
                    }
                    break;
                }
                returnedRows++;
                RawAdjudicationEntry parsed = VehicleStreamCacheManager.parseRawAdjudicationStatus(
                        st, "pre-" + preSeq, preSeq, singleStreamKey);
                preSeq++;
                if (parsed == null) {
                    continue;
                }
                String normVehicle = VehicleIncidentAggregator.normalizeVehicleId(parsed.vehicleId());
                if (normVehicle.isEmpty()) {
                    continue;
                }
                if (parsed.commandId() != null
                        && !adjHotCtx.seenCmdKeys().add(VehicleIncidentAggregator.bigIdLookupKey(parsed.commandId()))) {
                    continue;
                }
                rawAdjudicationsByObsId.computeIfAbsent(parsed.occupancyObsId(), k -> new ArrayList<>())
                        .add(parsed);
                if (spec.matchMode().matches(normVehicle, spec.normalizedVehicleId())) {
                    adjMatchedObsIds.add(parsed.occupancyObsId());
                    if (matchedRecencyByObsId != null) {
                        matchedRecencyByObsId.merge(
                                parsed.occupancyObsId(), parsed.effectiveTime(), VehicleIncidentAggregator::maxInstant);
                    }
                }
            }
        }
    }

    static Instant scanBoundedFilteredAdjudicationsBackward(
            IObsSystemDatabase db,
            IDatabaseRegistry dbRegistry,
            AdjudicationHotContext adjHotCtx,
            Instant rangeStart,
            Instant rangeEnd,
            int cappedLimit,
            VehicleIncidentSpec spec,
            Map<String, List<RawAdjudicationEntry>> rawAdjudicationsByObsId,
            Set<String> adjMatchedObsIds,
            AtomicBoolean adjHitCap,
            Map<String, Instant> matchedRecencyByObsId
    ) {
        if (rangeStart == null || rangeEnd == null || rangeEnd.isBefore(rangeStart)) {
            return null;
        }
        String singleStreamKey = adjHotCtx.cmdStreamBigIds().size() == 1
                ? VehicleIncidentAggregator.bigIdLookupKey(adjHotCtx.cmdStreamBigIds().iterator().next())
                : "";
        Instant chunkEnd = rangeEnd;
        int chunkIndex = 0;
        int preSeq = 1;
        while (!chunkEnd.isBefore(rangeStart)) {
            Instant chunkStart;
            if (chunkIndex < BOUNDED_ADJ_CHUNK_DAYS.length) {
                Instant proposedStart = VehicleIncidentAggregator.subtractSecondsClamped(
                        chunkEnd, BOUNDED_ADJ_CHUNK_DAYS[chunkIndex] * 86_400L);
                chunkStart = proposedStart.isBefore(rangeStart) ? rangeStart : proposedStart;
                if (chunkStart.equals(chunkEnd) && chunkStart.isAfter(rangeStart)) {
                    chunkStart = rangeStart;
                }
            } else {
                chunkStart = rangeStart;
            }

            CommandStatusFilter chunkFilter = buildAdjudicationRangeFilter(
                    adjHotCtx.cmdStreamBigIds(), chunkStart, chunkEnd);
            CommandStatusSelection selection = selectCommandStatusesForSpec(
                    db, dbRegistry, chunkFilter, spec, 0);
            try (var stream = selection.stream()) {
                var it = stream.iterator();
                while (it.hasNext()) {
                    ICommandStatus st = it.next();
                    RawAdjudicationEntry parsed = VehicleStreamCacheManager.parseRawAdjudicationStatus(
                            st, "pre-" + preSeq, preSeq, singleStreamKey);
                    preSeq++;
                    if (parsed == null) {
                        continue;
                    }
                    String normVehicle = VehicleIncidentAggregator.normalizeVehicleId(parsed.vehicleId());
                    if (normVehicle.isEmpty()) {
                        continue;
                    }
                    if (parsed.commandId() != null
                            && !adjHotCtx.seenCmdKeys().add(VehicleIncidentAggregator.bigIdLookupKey(parsed.commandId()))) {
                        continue;
                    }
                    rawAdjudicationsByObsId.computeIfAbsent(parsed.occupancyObsId(), k -> new ArrayList<>())
                            .add(parsed);
                    if (spec.matchMode().matches(normVehicle, spec.normalizedVehicleId())) {
                        adjMatchedObsIds.add(parsed.occupancyObsId());
                        matchedRecencyByObsId.merge(
                                parsed.occupancyObsId(), parsed.effectiveTime(), VehicleIncidentAggregator::maxInstant);
                    }
                }
            }

            if (!chunkStart.isAfter(rangeStart)) {
                break;
            }

            Instant remainingEnd = chunkStart.minusMillis(1L);
            if (remainingEnd.isBefore(rangeStart)) {
                break;
            }

            int matchesAtOrAfterChunkStart = countMatchesAtOrAfter(matchedRecencyByObsId, chunkStart);
            if (matchesAtOrAfterChunkStart > cappedLimit) {
                return chunkStart;
            }
            if (matchesAtOrAfterChunkStart == cappedLimit) {
                if (matchedRecencyByObsId.size() <= cappedLimit
                        && hasMatchingAdjudicationInRange(
                                db, dbRegistry, adjHotCtx.cmdStreamBigIds(),
                                rangeStart, remainingEnd, spec, adjHotCtx.seenCmdKeys(),
                                matchedRecencyByObsId.keySet())) {
                    if (adjHitCap != null) {
                        adjHitCap.set(true);
                    }
                }
                return chunkStart;
            }

            chunkEnd = remainingEnd;
            chunkIndex++;
        }
        return null;
    }

    static boolean matchesAdjudicationStatusForSpec(
            ICommandStatus status,
            VehicleIncidentSpec spec,
            Set<String> seenCmdKeys,
            Set<String> alreadyMatchedObsIds
    ) {
        RawAdjudicationEntry parsed = VehicleStreamCacheManager.parseRawAdjudicationStatus(status, "probe", 0, "");
        if (parsed == null) {
            return false;
        }
        if (parsed.commandId() != null && seenCmdKeys != null
                && seenCmdKeys.contains(VehicleIncidentAggregator.bigIdLookupKey(parsed.commandId()))) {
            return false;
        }
        if (alreadyMatchedObsIds != null && alreadyMatchedObsIds.contains(parsed.occupancyObsId())) {
            return false;
        }
        String normVehicle = VehicleIncidentAggregator.normalizeVehicleId(parsed.vehicleId());
        if (normVehicle.isEmpty()) {
            return false;
        }
        return spec.matchMode().matches(normVehicle, spec.normalizedVehicleId());
    }

    static boolean hasMatchingAdjudicationInRange(
            IObsSystemDatabase db,
            IDatabaseRegistry dbRegistry,
            Set<BigId> cmdStreamBigIds,
            Instant rangeStart,
            Instant rangeEnd,
            VehicleIncidentSpec spec,
            Set<String> seenCmdKeys,
            Set<String> alreadyMatchedObsIds
    ) {
        if (db == null || db.getCommandStatusStore() == null || cmdStreamBigIds == null || cmdStreamBigIds.isEmpty()
                || rangeStart == null || rangeEnd == null || rangeEnd.isBefore(rangeStart)) {
            return false;
        }
        CommandStatusFilter probeFilter = buildAdjudicationRangeFilter(cmdStreamBigIds, rangeStart, rangeEnd);
        CommandStatusSelection selection = selectCommandStatusesForSpec(db, dbRegistry, probeFilter, spec, 1);
        boolean sawFalsePositivePushdownRow = false;
        try (var stream = selection.stream()) {
            var it = stream.iterator();
            while (it.hasNext()) {
                ICommandStatus st = it.next();
                if (matchesAdjudicationStatusForSpec(st, spec, seenCmdKeys, alreadyMatchedObsIds)) {
                    return true;
                }
                if (selection.isTokenPushdown()) {
                    sawFalsePositivePushdownRow = true;
                    break;
                }
            }
        } catch (Exception ignored) {
            return true;
        }
        if (!sawFalsePositivePushdownRow) {
            return false;
        }

        // Rare fallback when the newest SQL superset row was a false positive (e.g., substring hit
        // for STARTS_WITH/EQUALS or duplicate obsId). When field-scoped JSON pushdown is active,
        // execute ONE single Parallel Seq Scan across [rangeStart, rangeEnd] (stopping immediately
        // on the first genuine match) instead of multiple time-chunked Seq Scans.
        if (selection.fieldScopedPushdown()) {
            CommandStatusSelection fullSel = selectCommandStatusesForSpec(db, dbRegistry, probeFilter, spec, 0);
            try (var stream = fullSel.stream()) {
                var it = stream.iterator();
                while (it.hasNext()) {
                    if (matchesAdjudicationStatusForSpec(it.next(), spec, seenCmdKeys, alreadyMatchedObsIds)) {
                        return true;
                    }
                }
            } catch (Exception ignored) {
                return true;
            }
            return false;
        }

        // Legacy result::text fallback without field-scoped JSON pushdown: walk backward in
        // expanding chunks and stop immediately on the first genuine match.
        Instant chunkEnd = rangeEnd;
        int chunkIndex = 0;
        while (!chunkEnd.isBefore(rangeStart)) {
            Instant chunkStart;
            if (chunkIndex < BOUNDED_ADJ_CHUNK_DAYS.length) {
                Instant proposedStart = VehicleIncidentAggregator.subtractSecondsClamped(
                        chunkEnd, BOUNDED_ADJ_CHUNK_DAYS[chunkIndex] * 86_400L);
                chunkStart = proposedStart.isBefore(rangeStart) ? rangeStart : proposedStart;
                if (chunkStart.equals(chunkEnd) && chunkStart.isAfter(rangeStart)) {
                    chunkStart = rangeStart;
                }
            } else {
                chunkStart = rangeStart;
            }
            CommandStatusFilter chunkFilter = buildAdjudicationRangeFilter(cmdStreamBigIds, chunkStart, chunkEnd);
            CommandStatusSelection chunkSel = selectCommandStatusesForSpec(db, dbRegistry, chunkFilter, spec, 0);
            try (var stream = chunkSel.stream()) {
                var it = stream.iterator();
                while (it.hasNext()) {
                    if (matchesAdjudicationStatusForSpec(it.next(), spec, seenCmdKeys, alreadyMatchedObsIds)) {
                        return true;
                    }
                }
            } catch (Exception ignored) {
                return true;
            }
            if (!chunkStart.isAfter(rangeStart)) {
                break;
            }
            chunkEnd = chunkStart.minusMillis(1L);
            chunkIndex++;
        }
        return false;
    }

    static void scanAdjudicationsFallback(
            IObsSystemDatabase db,
            IDatabaseRegistry dbRegistry,
            AdjudicationHotContext adjHotCtx,
            Instant start,
            VehicleIncidentSpec spec,
            int cappedLimit,
            Map<String, List<RawAdjudicationEntry>> rawAdjudicationsByObsId,
            Set<String> adjMatchedObsIds,
            AtomicBoolean adjHitCap
    ) {
        CommandFilter.Builder fallbackCmdFilter = new CommandFilter.Builder()
                .withCommandStreams(adjHotCtx.cmdStreamBigIds());
        CommandStatusFilter.Builder statusFilter = new CommandStatusFilter.Builder()
                .withStatus(ICommandStatus.CommandStatusCode.COMPLETED);
        if (start != null && adjHotCtx.widenedEnd() != null) {
            Instant safeEnd = VehicleIncidentAggregator.clampSqlEnd(adjHotCtx.widenedEnd());
            fallbackCmdFilter.withIssueTimeDuring(
                    VehicleIncidentAggregator.subtractSecondsClamped(start, 86_400L),
                    VehicleIncidentAggregator.addSecondsClamped(safeEnd, 3_600L));
            statusFilter.withReportTimeDuring(start, safeEnd);
        }
        statusFilter.withCommands(fallbackCmdFilter.build());

        CommandStatusFilter fallbackFilter = statusFilter.build();
        String singleStreamKey = adjHotCtx.cmdStreamBigIds().size() == 1
                ? VehicleIncidentAggregator.bigIdLookupKey(adjHotCtx.cmdStreamBigIds().iterator().next())
                : "";
        boolean boundRowCap = supportsNonEmptyJsonFieldPushdown(spec)
                || supportsBoundedFieldScopedTokenScan(db, dbRegistry, fallbackFilter, spec, cappedLimit);
        int adjMaxRows = boundRowCap
                ? computeNonEmptyAdjudicationRowCap(cappedLimit)
                : 0;
        int sqlMaxRows = adjMaxRows > 0 ? adjMaxRows + 1 : 0;
        int seq = 1;
        int returnedRows = 0;
        CommandStatusSelection selection = selectCommandStatusesForSpec(
                db, dbRegistry, fallbackFilter, spec, sqlMaxRows);
        try (var stream = selection.stream()) {
            var it = stream.iterator();
            while (it.hasNext()) {
                ICommandStatus st = it.next();
                if (selection.isBoundedRowCapPushdown() && adjMaxRows > 0 && returnedRows >= adjMaxRows) {
                    if (adjHitCap != null) {
                        adjHitCap.set(true);
                    }
                    break;
                }
                returnedRows++;
                RawAdjudicationEntry parsed = VehicleStreamCacheManager.parseRawAdjudicationStatus(
                        st, "fb-" + seq, seq, singleStreamKey);
                seq++;
                if (parsed == null || VehicleIncidentAggregator.normalizeVehicleId(parsed.vehicleId()).isEmpty()) {
                    continue;
                }
                rawAdjudicationsByObsId.computeIfAbsent(parsed.occupancyObsId(), k -> new ArrayList<>())
                        .add(parsed);
                String normVehicle = VehicleIncidentAggregator.normalizeVehicleId(parsed.vehicleId());
                if (spec.matchMode().matches(normVehicle, spec.normalizedVehicleId())) {
                    adjMatchedObsIds.add(parsed.occupancyObsId());
                }
            }
        }
    }

    private static Optional<Method> lookupCommandStatusPushdownMethod(
            Class<?> type,
            String methodName,
            Class<?>... parameterTypes
    ) {
        try {
            Method method = type.getMethod(methodName, parameterTypes);
            if (!Stream.class.isAssignableFrom(method.getReturnType())) {
                return Optional.empty();
            }
            if (!Modifier.isPublic(method.getDeclaringClass().getModifiers())) {
                method.trySetAccessible();
            }
            return Optional.of(method);
        } catch (NoSuchMethodException | SecurityException e) {
            return Optional.empty();
        }
    }

    static boolean supportsResultTextPushdown(VehicleIncidentSpec spec) {
        if (spec == null || spec.matchMode() == null) {
            return false;
        }
        String token = VehicleIncidentAggregator.normalizeVehicleId(spec.normalizedVehicleId());
        if (token.isEmpty()) {
            return false;
        }
        return switch (spec.matchMode()) {
            case EQUALS, CONTAINS, STARTS_WITH -> true;
            case NOT_EQUALS, IS_EMPTY, IS_NOT_EMPTY -> false;
        };
    }

    static boolean supportsNonEmptyJsonFieldPushdown(VehicleIncidentSpec spec) {
        return spec != null && spec.matchMode() == MatchMode.IS_NOT_EMPTY;
    }

    static boolean supportsFieldScopedJsonPushdown(
            IObsSystemDatabase db,
            IDatabaseRegistry dbRegistry,
            CommandStatusFilter filter
    ) {
        if (db == null || db.getCommandStatusStore() == null) {
            return false;
        }
        List<ResultTextPushdownTarget> targets = resolvePushdownTargets(
                db, dbRegistry, filter, VehicleColdCqlMergeHelper::findSelectEntriesMatchingNormalizedJsonFieldMethod);
        return targets != null && !targets.isEmpty();
    }

    static boolean supportsBoundedFieldScopedTokenScan(
            IObsSystemDatabase db,
            IDatabaseRegistry dbRegistry,
            CommandStatusFilter filter,
            VehicleIncidentSpec spec,
            int cappedLimit
    ) {
        if (cappedLimit <= 0 || !supportsResultTextPushdown(spec)) {
            return false;
        }
        boolean isPrefixOrContains = spec.matchMode() == MatchMode.STARTS_WITH
                || spec.matchMode() == MatchMode.CONTAINS;
        return isPrefixOrContains && supportsFieldScopedJsonPushdown(db, dbRegistry, filter);
    }

    static int computeNonEmptyAdjudicationRowCap(int cappedLimit) {
        if (cappedLimit <= 0) {
            return 0;
        }
        return Math.min(Math.max(cappedLimit * 4, cappedLimit + 64), MAX_NON_EMPTY_ADJUDICATION_ROWS);
    }

    static Stream<ICommandStatus> selectCommandStatusesForSpec(
            IObsSystemDatabase db,
            IDatabaseRegistry dbRegistry,
            CommandStatusFilter filter,
            VehicleIncidentSpec spec
    ) {
        return selectCommandStatusesForSpec(db, dbRegistry, filter, spec, 0).stream();
    }

    static CommandStatusSelection selectCommandStatusesForSpec(
            IObsSystemDatabase db,
            IDatabaseRegistry dbRegistry,
            CommandStatusFilter filter,
            VehicleIncidentSpec spec,
            int maxRows
    ) {
        ICommandStatusStore primaryStore = db != null ? db.getCommandStatusStore() : null;
        if (primaryStore == null) {
            return new CommandStatusSelection(Stream.empty(), false);
        }
        if (supportsResultTextPushdown(spec)) {
            int effectiveMaxRows = Math.max(0, maxRows);
            String normalizedAlnumToken = VehicleIncidentAggregator.normalizeVehicleId(spec.normalizedVehicleId());
            List<ResultTextPushdownTarget> fieldTargets = resolvePushdownTargets(
                    db, dbRegistry, filter, VehicleColdCqlMergeHelper::findSelectEntriesMatchingNormalizedJsonFieldMethod);
            boolean attemptedFieldScoped = fieldTargets != null && !fieldTargets.isEmpty();
            if (attemptedFieldScoped) {
                Stream<ICommandStatus> pushed = invokeNormalizedJsonFieldPushdown(
                        fieldTargets, ADJUDICATION_VEHICLE_ID_JSON_FIELD, normalizedAlnumToken, effectiveMaxRows);
                if (pushed != null) {
                    return new CommandStatusSelection(pushed, false, false, true, effectiveMaxRows > 0);
                }
            }
            List<ResultTextPushdownTarget> resultTextTargets = resolvePushdownTargets(
                    db, dbRegistry, filter, VehicleColdCqlMergeHelper::findSelectEntriesMatchingResultTextMethod);
            if (resultTextTargets != null && !resultTextTargets.isEmpty()) {
                // If field-scoped pushdown was attempted with a row cap (adjMaxRows + 1) and failed
                // at runtime, do not pass that cap to result::text pushdown (which can produce
                // non-vehicleId false positives); keep maxRows = 1 for existence probes only.
                int fallbackMaxRows = attemptedFieldScoped && effectiveMaxRows > 1 ? 0 : effectiveMaxRows;
                Stream<ICommandStatus> pushed = invokeCommandStatusPushdown(
                        resultTextTargets, normalizedAlnumToken, fallbackMaxRows);
                if (pushed != null) {
                    return new CommandStatusSelection(pushed, false, true);
                }
            }
        } else if (supportsNonEmptyJsonFieldPushdown(spec)) {
            int effectiveMaxRows = Math.max(0, maxRows);
            List<ResultTextPushdownTarget> targets = resolvePushdownTargets(
                    db, dbRegistry, filter, VehicleColdCqlMergeHelper::findSelectEntriesWithNonEmptyJsonFieldMethod);
            if (targets != null && !targets.isEmpty()) {
                Stream<ICommandStatus> pushed = invokeCommandStatusPushdown(
                        targets, ADJUDICATION_VEHICLE_ID_JSON_FIELD, effectiveMaxRows);
                if (pushed != null) {
                    return new CommandStatusSelection(pushed, effectiveMaxRows > 0);
                }
            }
        }
        return new CommandStatusSelection(primaryStore.select(filter), false);
    }

    private static List<ResultTextPushdownTarget> resolvePushdownTargets(
            IObsSystemDatabase db,
            IDatabaseRegistry dbRegistry,
            CommandStatusFilter filter,
            Function<Class<?>, Method> methodResolver
    ) {
        ICommandStatusStore directStore = db.getCommandStatusStore();
        if (directStore != null) {
            Method directMethod = methodResolver.apply(directStore.getClass());
            if (directMethod != null) {
                return List.of(new ResultTextPushdownTarget(directStore, directMethod, filter));
            }
        }

        Collection<IObsSystemDatabase> obsDbs = extractUnderlyingObsDatabases(db, dbRegistry);
        if (obsDbs == null || obsDbs.isEmpty()) {
            return null;
        }

        List<ResultTextPushdownTarget> targets = new ArrayList<>();
        for (IObsSystemDatabase subDb : obsDbs) {
            if (subDb == null) {
                continue;
            }
            ICommandStatusStore subStore = subDb.getCommandStatusStore();
            if (isKnownEmptyCommandStatusStore(subStore)) {
                continue;
            }
            CommandStatusFilter scopedFilter = scopeFilterForDatabase(filter, subDb);
            if (scopedFilter == null) {
                continue;
            }
            Method pushdownMethod = methodResolver.apply(subStore.getClass());
            if (pushdownMethod == null) {
                return null;
            }
            targets.add(new ResultTextPushdownTarget(subStore, pushdownMethod, scopedFilter));
        }
        return targets.isEmpty() ? null : targets;
    }

    @SuppressWarnings("unchecked")
    private static Collection<IObsSystemDatabase> extractUnderlyingObsDatabases(
            IObsSystemDatabase db,
            IDatabaseRegistry dbRegistry
    ) {
        if (db instanceof IFederatedDatabase && dbRegistry != null && db == dbRegistry.getFederatedDatabase()) {
            Collection<IObsSystemDatabase> registered = dbRegistry.getObsSystemDatabases();
            if (registered != null) {
                return registered;
            }
        }
        if (db instanceof FederatedDatabase) {
            try {
                Method m = FederatedDatabase.class.getDeclaredMethod("getAllObsDatabases");
                m.trySetAccessible();
                Object res = m.invoke(db);
                if (res instanceof Collection<?> col) {
                    return (Collection<IObsSystemDatabase>) col;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        return null;
    }

    private static boolean isKnownEmptyCommandStatusStore(ICommandStatusStore store) {
        // O(1) in-memory checks only: NEVER call isEmpty() or getNumRecords() on PostGIS stores,
        // which execute SELECT COUNT(*) against the full historical command-status table.
        // Use exact class checks for EmptyCommandStatusStore so concrete subclasses overriding
        // selectEntries (e.g., store adapters or test doubles) are never misclassified as empty.
        if (store == null
                || store.getClass() == org.sensorhub.api.datastore.command.EmptyCommandStatusStore.class
                || store.getClass() == org.sensorhub.impl.datastore.command.EmptyCommandStatusStore.class) {
            return true;
        }
        return store instanceof InMemoryCommandStatusStore && store.isEmpty();
    }

    private static CommandStatusFilter scopeFilterForDatabase(CommandStatusFilter filter, IObsSystemDatabase subDb) {
        if (filter == null || filter.getCommandFilter() == null) {
            return filter;
        }
        CommandStreamFilter csFilter = filter.getCommandFilter().getCommandStreamFilter();
        if (csFilter == null) {
            return filter;
        }
        Collection<BigId> streamIds = csFilter.getInternalIDs();
        if (streamIds == null || streamIds.isEmpty()) {
            return filter;
        }
        Integer dbNum;
        try {
            dbNum = subDb.getDatabaseNum();
        } catch (UnsupportedOperationException e) {
            return filter;
        }
        if (dbNum == null) {
            return filter;
        }
        int targetScope = dbNum;
        List<BigId> matchingIds = new ArrayList<>(streamIds.size());
        for (BigId id : streamIds) {
            if (id != null && id.getScope() == targetScope) {
                matchingIds.add(id);
            }
        }
        if (matchingIds.isEmpty()) {
            return null;
        }
        if (matchingIds.size() == streamIds.size()) {
            return filter;
        }
        CommandFilter scopedCmdFilter = CommandFilter.Builder.from(filter.getCommandFilter())
                .withCommandStreams(matchingIds)
                .build();
        return CommandStatusFilter.Builder.from(filter)
                .withCommands(scopedCmdFilter)
                .build();
    }

    private static Method findSelectEntriesMatchingResultTextMethod(Class<?> storeClass) {
        return storeClass != null ? RESULT_TEXT_PUSHDOWN_METHOD_CACHE.get(storeClass).orElse(null) : null;
    }

    private static Method findSelectEntriesWithNonEmptyJsonFieldMethod(Class<?> storeClass) {
        return storeClass != null ? NON_EMPTY_JSON_FIELD_PUSHDOWN_METHOD_CACHE.get(storeClass).orElse(null) : null;
    }

    private static Method findSelectEntriesMatchingNormalizedJsonFieldMethod(Class<?> storeClass) {
        return storeClass != null ? NORMALIZED_JSON_FIELD_PUSHDOWN_METHOD_CACHE.get(storeClass).orElse(null) : null;
    }

    @SuppressWarnings("unchecked")
    private static Stream<ICommandStatus> invokeCommandStatusPushdown(
            List<ResultTextPushdownTarget> targets,
            String filterArg,
            int maxRows
    ) {
        int effectiveMaxRows = Math.max(0, maxRows);
        List<Stream<Map.Entry<BigId, ICommandStatus>>> opened = new ArrayList<>(targets.size());
        try {
            for (ResultTextPushdownTarget target : targets) {
                Object raw = target.method().invoke(
                        target.store(),
                        target.filter(),
                        filterArg,
                        true,
                        effectiveMaxRows);
                if (!(raw instanceof Stream<?> stream)) {
                    closeAllQuietly(opened);
                    return null;
                }
                opened.add((Stream<Map.Entry<BigId, ICommandStatus>>) stream);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            closeAllQuietly(opened);
            return null;
        }
        return mergePushdownStreams(opened, effectiveMaxRows);
    }

    @SuppressWarnings("unchecked")
    private static Stream<ICommandStatus> invokeNormalizedJsonFieldPushdown(
            List<ResultTextPushdownTarget> targets,
            String jsonFieldName,
            String normalizedAlnumToken,
            int maxRows
    ) {
        int effectiveMaxRows = Math.max(0, maxRows);
        List<Stream<Map.Entry<BigId, ICommandStatus>>> opened = new ArrayList<>(targets.size());
        try {
            for (ResultTextPushdownTarget target : targets) {
                Object raw = target.method().invoke(
                        target.store(),
                        target.filter(),
                        jsonFieldName,
                        normalizedAlnumToken,
                        true,
                        effectiveMaxRows);
                if (!(raw instanceof Stream<?> stream)) {
                    closeAllQuietly(opened);
                    return null;
                }
                opened.add((Stream<Map.Entry<BigId, ICommandStatus>>) stream);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            closeAllQuietly(opened);
            return null;
        }
        return mergePushdownStreams(opened, effectiveMaxRows);
    }

    private static Stream<ICommandStatus> mergePushdownStreams(
            List<Stream<Map.Entry<BigId, ICommandStatus>>> opened,
            int effectiveMaxRows
    ) {
        if (opened.size() == 1) {
            Stream<ICommandStatus> single = opened.get(0)
                    .filter(Objects::nonNull)
                    .map(Map.Entry::getValue)
                    .filter(Objects::nonNull);
            return effectiveMaxRows > 0 ? single.limit(effectiveMaxRows) : single;
        }

        if (effectiveMaxRows <= 0) {
            return opened.stream()
                    .flatMap(s -> s.filter(Objects::nonNull).map(Map.Entry::getValue).filter(Objects::nonNull))
                    .onClose(() -> closeAllQuietly(opened));
        }

        List<Iterator<ICommandStatus>> iterators = new ArrayList<>(opened.size());
        ICommandStatus[] heads = new ICommandStatus[opened.size()];
        try {
            for (int i = 0; i < opened.size(); i++) {
                Iterator<ICommandStatus> it = opened.get(i)
                        .filter(Objects::nonNull)
                        .map(Map.Entry::getValue)
                        .filter(Objects::nonNull)
                        .iterator();
                iterators.add(it);
                if (it.hasNext()) {
                    heads[i] = it.next();
                }
            }
        } catch (RuntimeException e) {
            closeAllQuietly(opened);
            return null;
        }

        Iterator<ICommandStatus> merged = new Iterator<>() {
            int emitted = 0;

            private int newestHeadIndex() {
                int best = -1;
                Instant bestTime = null;
                for (int i = 0; i < heads.length; i++) {
                    ICommandStatus cand = heads[i];
                    if (cand == null) {
                        continue;
                    }
                    Instant rt = cand.getReportTime();
                    if (best == -1) {
                        best = i;
                        bestTime = rt;
                    } else if (rt != null && (bestTime == null || rt.isAfter(bestTime))) {
                        best = i;
                        bestTime = rt;
                    }
                }
                return best;
            }

            @Override
            public boolean hasNext() {
                return emitted < effectiveMaxRows && newestHeadIndex() >= 0;
            }

            @Override
            public ICommandStatus next() {
                int idx = newestHeadIndex();
                if (emitted >= effectiveMaxRows || idx < 0) {
                    throw new NoSuchElementException();
                }
                ICommandStatus out = heads[idx];
                Iterator<ICommandStatus> it = iterators.get(idx);
                heads[idx] = it.hasNext() ? it.next() : null;
                emitted++;
                return out;
            }
        };

        return StreamSupport.stream(
                        Spliterators.spliteratorUnknownSize(
                                merged, Spliterator.ORDERED | Spliterator.NONNULL),
                        false)
                .onClose(() -> closeAllQuietly(opened));
    }

    private static void closeAllQuietly(List<Stream<Map.Entry<BigId, ICommandStatus>>> streams) {
        for (Stream<Map.Entry<BigId, ICommandStatus>> s : streams) {
            if (s != null) {
                try {
                    s.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    // ---- Cold OCR CQL2 Pushdown & Bounded Backward Scans ----

    static void applyOcrCqlPushdown(ObsFilter.Builder filterBuilder, VehicleIncidentSpec spec) {
        String normQuery = VehicleIncidentAggregator.normalizeVehicleId(spec.normalizedVehicleId());
        if (normQuery.isEmpty()) {
            return;
        }
        switch (spec.matchMode()) {
            case EQUALS -> filterBuilder.withCQLFilter("normalizedValue = '" + normQuery + "'");
            case STARTS_WITH -> {
                if (normQuery.length() >= 2) {
                    filterBuilder.withCQLFilter("normalizedValue LIKE '" + normQuery + "%'");
                }
            }
            case CONTAINS -> {
                if (normQuery.length() >= 2) {
                    filterBuilder.withCQLFilter("normalizedValue LIKE '%" + normQuery + "%'");
                }
            }
            default -> {
            }
        }
    }

    static void collectMatchingOcrFromStore(
            IObsStore obsStore,
            ObsFilter filter,
            VehicleIncidentSpec spec,
            Map<String, String> ocrStreamToLaneByKey,
            Map<String, OcrMatchSummary> ocrByObsId,
            Map<String, String> ocrLaneByObsId,
            Set<String> ocrMatchedObsIds,
            Map<String, Instant> matchedRecencyByObsId
    ) {
        try (var stream = obsStore.select(filter)) {
            stream.forEach(obs -> {
                if (obs == null || obs.getResult() == null) {
                    return;
                }
                try {
                    VehicleOcrResult ocr = VehicleOcrResult.toVehicleOcrResult(obs.getResult());
                    String occObsId = VehicleIncidentAggregator.nonNull(ocr.getOccupancyObsId()).trim();
                    if (occObsId.isEmpty()) {
                        return;
                    }
                    String candNorm = !ocr.getNormalizedValue().isBlank()
                            ? VehicleIncidentAggregator.normalizeVehicleId(ocr.getNormalizedValue())
                            : VehicleIncidentAggregator.normalizeVehicleId(ocr.getValue());
                    if (!spec.matchMode().matches(candNorm, spec.normalizedVehicleId())) {
                        return;
                    }
                    OcrMatchSummary summary = VehicleIncidentAggregator.toOcrSummary(ocr, candNorm);
                    OcrMatchSummary prev = ocrByObsId.get(occObsId);
                    if (prev == null || summary.confidence() >= prev.confidence()) {
                        ocrByObsId.put(occObsId, summary);
                    }
                    String laneUid = ocrStreamToLaneByKey.getOrDefault(
                            VehicleIncidentAggregator.bigIdLookupKey(obs.getDataStreamID()), "");
                    if (!laneUid.isBlank()) {
                        ocrLaneByObsId.putIfAbsent(occObsId, laneUid);
                    }
                    ocrMatchedObsIds.add(occObsId);
                    if (matchedRecencyByObsId != null) {
                        Instant obsTime = obs.getResultTime() != null
                                ? obs.getResultTime()
                                : (obs.getPhenomenonTime() != null ? obs.getPhenomenonTime() : Instant.EPOCH);
                        matchedRecencyByObsId.merge(occObsId, obsTime, VehicleIncidentAggregator::maxInstant);
                    }
                } catch (Exception ignored) {
                }
            });
        }
    }

    static ObsFilter.Builder buildOcrTimeRangeFilterBuilder(
            Set<BigId> ocrStreamIds,
            Instant resultStart,
            Instant resultEnd
    ) {
        Instant phenStart = VehicleIncidentAggregator.subtractSecondsClamped(resultStart, 3_600L);
        Instant phenEnd = VehicleIncidentAggregator.addSecondsClamped(resultEnd, 120L);
        return new ObsFilter.Builder()
                .withDataStreams(ocrStreamIds)
                .withPhenomenonTimeDuring(phenStart, phenEnd)
                .withResultTimeDuring(resultStart, VehicleIncidentAggregator.clampSqlEnd(resultEnd));
    }

    static Long tryCountOcrObservationsInRange(
            IObsStore obsStore,
            Set<BigId> ocrStreamIds,
            Instant resultStart,
            Instant resultEnd
    ) {
        if (obsStore == null || ocrStreamIds == null || ocrStreamIds.isEmpty()
                || resultStart == null || resultEnd == null || resultEnd.isBefore(resultStart)) {
            return 0L;
        }
        ObsFilter countFilter = buildOcrTimeRangeFilterBuilder(ocrStreamIds, resultStart, resultEnd).build();
        try {
            long count = obsStore.countMatchingEntries(countFilter);
            return Math.max(0L, count);
        } catch (Exception ignored) {
            return null;
        }
    }

    static void countOcrObservationsInRange(
            IObsStore obsStore,
            Set<BigId> ocrStreamIds,
            Instant resultStart,
            Instant resultEnd,
            AtomicLong skippedOcrCount,
            AtomicBoolean ocrRangeTruncated
    ) {
        if (obsStore == null || ocrStreamIds == null || ocrStreamIds.isEmpty()
                || resultStart == null || resultEnd == null || resultEnd.isBefore(resultStart)) {
            return;
        }
        ObsFilter.Builder filterBuilder = buildOcrTimeRangeFilterBuilder(ocrStreamIds, resultStart, resultEnd);
        try {
            long count = obsStore.countMatchingEntries(filterBuilder.build());
            if (count > 0L && skippedOcrCount != null) {
                skippedOcrCount.addAndGet(count);
            }
            return;
        } catch (Exception ignored) {
            // Fall back to a bounded 1-row probe so a count failure never causes an unbounded
            // scan or falsely reports truncated=false.
        }
        ObsFilter probeFilter = buildOcrTimeRangeFilterBuilder(ocrStreamIds, resultStart, resultEnd)
                .withLimit(1L)
                .build();
        try (var probe = obsStore.select(probeFilter)) {
            if (probe.findFirst().isPresent() && ocrRangeTruncated != null) {
                ocrRangeTruncated.set(true);
            }
        } catch (Exception ignored) {
            if (ocrRangeTruncated != null) {
                ocrRangeTruncated.set(true);
            }
        }
    }

    static void scanBoundedOcrRangeBackward(
            IObsStore obsStore,
            Set<BigId> ocrStreamIds,
            Instant rangeStart,
            Instant rangeEnd,
            int cappedLimit,
            VehicleIncidentSpec spec,
            Map<String, String> ocrStreamToLaneByKey,
            Map<String, OcrMatchSummary> ocrByObsId,
            Map<String, String> ocrLaneByObsId,
            Set<String> ocrMatchedObsIds,
            AtomicLong skippedOcrCount,
            AtomicBoolean ocrRangeTruncated
    ) {
        if (rangeStart == null || rangeEnd == null || rangeEnd.isBefore(rangeStart) || ocrStreamIds.isEmpty()) {
            return;
        }
        if (ocrMatchedObsIds.size() >= cappedLimit) {
            countOcrObservationsInRange(
                    obsStore, ocrStreamIds, rangeStart, rangeEnd, skippedOcrCount, ocrRangeTruncated);
            return;
        }

        Instant chunkEnd = rangeEnd;
        int chunkIndex = 0;
        while (!chunkEnd.isBefore(rangeStart)) {
            long chunkDays = chunkIndex < BOUNDED_OCR_CHUNK_DAYS.length
                    ? BOUNDED_OCR_CHUNK_DAYS[chunkIndex]
                    : 365L;
            Instant proposedStart = VehicleIncidentAggregator.subtractSecondsClamped(chunkEnd, chunkDays * 86_400L);
            Instant chunkStart = proposedStart.isBefore(rangeStart) ? rangeStart : proposedStart;
            if (chunkStart.equals(chunkEnd) && chunkStart.isAfter(rangeStart)) {
                chunkStart = rangeStart;
            }

            int matchedBefore = ocrMatchedObsIds.size();
            ObsFilter chunkFilter = buildOcrTimeRangeFilterBuilder(ocrStreamIds, chunkStart, chunkEnd).build();
            collectMatchingOcrFromStore(
                    obsStore,
                    chunkFilter,
                    spec,
                    ocrStreamToLaneByKey,
                    ocrByObsId,
                    ocrLaneByObsId,
                    ocrMatchedObsIds,
                    null
            );

            if (!chunkStart.isAfter(rangeStart)) {
                break;
            }

            Instant remainingEnd = chunkStart.minusMillis(1L);
            if (remainingEnd.isBefore(rangeStart)) {
                break;
            }

            if (ocrMatchedObsIds.size() >= cappedLimit) {
                countOcrObservationsInRange(
                        obsStore, ocrStreamIds, rangeStart, remainingEnd, skippedOcrCount, ocrRangeTruncated);
                break;
            }

            if (ocrMatchedObsIds.size() == matchedBefore) {
                Long remainingCount = tryCountOcrObservationsInRange(
                        obsStore, ocrStreamIds, rangeStart, remainingEnd);
                if (remainingCount != null && remainingCount <= 0L) {
                    break;
                }
                if (remainingCount == null && chunkIndex + 1 >= MAX_FALLBACK_OCR_CHUNKS_WHEN_COUNT_UNAVAILABLE) {
                    ObsFilter tailFilter = buildOcrTimeRangeFilterBuilder(
                            ocrStreamIds, rangeStart, remainingEnd).build();
                    collectMatchingOcrFromStore(
                            obsStore,
                            tailFilter,
                            spec,
                            ocrStreamToLaneByKey,
                            ocrByObsId,
                            ocrLaneByObsId,
                            ocrMatchedObsIds,
                            null
                    );
                    break;
                }
            }

            chunkEnd = remainingEnd;
            chunkIndex++;
        }
    }

    static boolean matchesOcrObsForSpec(
            IObsData obs,
            VehicleIncidentSpec spec,
            Set<String> alreadyMatchedObsIds
    ) {
        if (obs == null || obs.getResult() == null) {
            return false;
        }
        try {
            VehicleOcrResult ocr = VehicleOcrResult.toVehicleOcrResult(obs.getResult());
            String occObsId = VehicleIncidentAggregator.nonNull(ocr.getOccupancyObsId()).trim();
            if (occObsId.isEmpty()) {
                return false;
            }
            if (alreadyMatchedObsIds != null && alreadyMatchedObsIds.contains(occObsId)) {
                return false;
            }
            String candNorm = !ocr.getNormalizedValue().isBlank()
                    ? VehicleIncidentAggregator.normalizeVehicleId(ocr.getNormalizedValue())
                    : VehicleIncidentAggregator.normalizeVehicleId(ocr.getValue());
            return spec.matchMode().matches(candNorm, spec.normalizedVehicleId());
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean hasMatchingOcrInRange(
            IObsStore obsStore,
            Set<BigId> ocrStreamIds,
            Instant rangeStart,
            Instant rangeEnd,
            VehicleIncidentSpec spec,
            Set<String> alreadyMatchedObsIds
    ) {
        if (obsStore == null || ocrStreamIds == null || ocrStreamIds.isEmpty()
                || rangeStart == null || rangeEnd == null || rangeEnd.isBefore(rangeStart)) {
            return false;
        }
        ObsFilter.Builder probeBuilder = buildOcrTimeRangeFilterBuilder(ocrStreamIds, rangeStart, rangeEnd);
        applyOcrCqlPushdown(probeBuilder, spec);
        ObsFilter cqlProbeFilter = probeBuilder.withLimit(1L).build();
        if (cqlProbeFilter.getCQLFilter() != null) {
            try (var probe = obsStore.select(cqlProbeFilter)) {
                var first = probe.findFirst();
                if (first.isEmpty()) {
                    return false;
                }
                if (matchesOcrObsForSpec(first.get(), spec, alreadyMatchedObsIds)) {
                    return true;
                }
            } catch (Exception ignored) {
                return true;
            }
        }
        ObsFilter predicateProbeFilter = buildOcrTimeRangeFilterBuilder(ocrStreamIds, rangeStart, rangeEnd)
                .withValuePredicate(obs -> matchesOcrObsForSpec(obs, spec, alreadyMatchedObsIds))
                .withLimit(1L)
                .build();
        try (var probe = obsStore.select(predicateProbeFilter)) {
            return probe.findFirst().isPresent();
        } catch (Exception ignored) {
            return true;
        }
    }

    static void scanBoundedFilteredOcrRangeBackward(
            IObsStore obsStore,
            Set<BigId> ocrStreamIds,
            Instant rangeStart,
            Instant rangeEnd,
            int cappedLimit,
            VehicleIncidentSpec spec,
            Map<String, String> ocrStreamToLaneByKey,
            Map<String, OcrMatchSummary> ocrByObsId,
            Map<String, String> ocrLaneByObsId,
            Set<String> ocrMatchedObsIds,
            AtomicBoolean ocrRangeTruncated,
            Map<String, Instant> matchedRecencyByObsId,
            AtomicBoolean adjHitCap
    ) {
        if (rangeStart == null || rangeEnd == null || rangeEnd.isBefore(rangeStart) || ocrStreamIds.isEmpty()) {
            return;
        }
        Map<String, Instant> effectiveRecency = matchedRecencyByObsId != null
                ? matchedRecencyByObsId
                : new HashMap<>();
        int matchesAtOrAfterRangeEnd = countMatchesAtOrAfter(effectiveRecency, rangeEnd);
        if (matchesAtOrAfterRangeEnd > cappedLimit) {
            return;
        }
        if (matchesAtOrAfterRangeEnd == cappedLimit) {
            if (effectiveRecency.size() <= cappedLimit
                    && (adjHitCap == null || !adjHitCap.get())
                    && hasMatchingOcrInRange(
                            obsStore, ocrStreamIds, rangeStart, rangeEnd, spec, effectiveRecency.keySet())
                    && ocrRangeTruncated != null) {
                ocrRangeTruncated.set(true);
            }
            return;
        }

        Instant chunkEnd = rangeEnd;
        int chunkIndex = 0;
        while (!chunkEnd.isBefore(rangeStart)) {
            long chunkDays = chunkIndex < BOUNDED_FILTERED_OCR_CHUNK_DAYS.length
                    ? BOUNDED_FILTERED_OCR_CHUNK_DAYS[chunkIndex]
                    : 1095L;
            Instant proposedStart = VehicleIncidentAggregator.subtractSecondsClamped(chunkEnd, chunkDays * 86_400L);
            Instant chunkStart = proposedStart.isBefore(rangeStart) ? rangeStart : proposedStart;
            if (chunkStart.equals(chunkEnd) && chunkStart.isAfter(rangeStart)) {
                chunkStart = rangeStart;
            }

            int matchedBefore = ocrMatchedObsIds.size();
            ObsFilter.Builder chunkFilterBuilder = buildOcrTimeRangeFilterBuilder(ocrStreamIds, chunkStart, chunkEnd);
            applyOcrCqlPushdown(chunkFilterBuilder, spec);
            collectMatchingOcrFromStore(
                    obsStore,
                    chunkFilterBuilder.build(),
                    spec,
                    ocrStreamToLaneByKey,
                    ocrByObsId,
                    ocrLaneByObsId,
                    ocrMatchedObsIds,
                    effectiveRecency
            );

            if (!chunkStart.isAfter(rangeStart)) {
                break;
            }

            Instant remainingEnd = chunkStart.minusMillis(1L);
            if (remainingEnd.isBefore(rangeStart)) {
                break;
            }

            int matchesAtOrAfterChunkStart = countMatchesAtOrAfter(effectiveRecency, chunkStart);
            if (matchesAtOrAfterChunkStart > cappedLimit) {
                break;
            }
            if (matchesAtOrAfterChunkStart == cappedLimit) {
                if (effectiveRecency.size() <= cappedLimit
                        && (adjHitCap == null || !adjHitCap.get())
                        && hasMatchingOcrInRange(
                                obsStore, ocrStreamIds, rangeStart, remainingEnd, spec, effectiveRecency.keySet())
                        && ocrRangeTruncated != null) {
                    ocrRangeTruncated.set(true);
                }
                break;
            }

            if (ocrMatchedObsIds.size() == matchedBefore) {
                Long remainingCount = tryCountOcrObservationsInRange(
                        obsStore, ocrStreamIds, rangeStart, remainingEnd);
                if (remainingCount != null && remainingCount <= 0L) {
                    break;
                }
                if (remainingCount == null && chunkIndex + 1 >= MAX_FALLBACK_OCR_CHUNKS_WHEN_COUNT_UNAVAILABLE) {
                    ObsFilter.Builder tailFilterBuilder = buildOcrTimeRangeFilterBuilder(
                            ocrStreamIds, rangeStart, remainingEnd);
                    applyOcrCqlPushdown(tailFilterBuilder, spec);
                    collectMatchingOcrFromStore(
                            obsStore,
                            tailFilterBuilder.build(),
                            spec,
                            ocrStreamToLaneByKey,
                            ocrByObsId,
                            ocrLaneByObsId,
                            ocrMatchedObsIds,
                            effectiveRecency
                    );
                    break;
                }
            }

            chunkEnd = remainingEnd;
            chunkIndex++;
        }
    }

    static void scanVehicleOcrPreHotStandard(
            IObsStore obsStore,
            OcrHotContext ocrHotCtx,
            Instant start,
            VehicleIncidentSpec spec,
            int cappedLimit,
            Map<String, OcrMatchSummary> ocrByObsId,
            Map<String, String> ocrLaneByObsId,
            Set<String> ocrMatchedObsIds,
            AtomicLong skippedPreHotOcrCount,
            AtomicBoolean ocrPreHotTruncated,
            Map<String, Instant> matchedRecencyByObsId,
            AtomicBoolean adjHitCap
    ) {
        Instant slotHotStart = ocrHotCtx.slotHotStart();
        Instant widenedEnd = ocrHotCtx.widenedEnd();
        Instant effectivePreStart = (start == null || start.isBefore(Instant.EPOCH)) ? Instant.EPOCH : start;
        boolean boundedWildcard = spec.matchMode() == MatchMode.IS_NOT_EMPTY && cappedLimit > 0;
        boolean boundedPrefixOrContains = (spec.matchMode() == MatchMode.STARTS_WITH
                || spec.matchMode() == MatchMode.CONTAINS) && cappedLimit > 0;
        boolean hotSatisfiedEquals = spec.matchMode() == MatchMode.EQUALS
                && cappedLimit > 0
                && ocrMatchedObsIds.size() >= cappedLimit;
        boolean boundedFiltered = boundedPrefixOrContains || hotSatisfiedEquals;
        Instant effectivePreEnd;
        if (widenedEnd != null && widenedEnd.isBefore(slotHotStart)) {
            effectivePreEnd = widenedEnd;
        } else if ((boundedWildcard || boundedFiltered) && slotHotStart.isAfter(Instant.EPOCH)) {
            effectivePreEnd = slotHotStart.minusMillis(1L);
        } else {
            effectivePreEnd = slotHotStart;
        }
        if (effectivePreEnd.isBefore(effectivePreStart)) {
            return;
        }
        if (boundedWildcard) {
            scanBoundedOcrRangeBackward(
                    obsStore,
                    ocrHotCtx.ocrStreamToLane().keySet(),
                    effectivePreStart,
                    effectivePreEnd,
                    cappedLimit,
                    spec,
                    ocrHotCtx.ocrStreamToLaneByKey(),
                    ocrByObsId,
                    ocrLaneByObsId,
                    ocrMatchedObsIds,
                    skippedPreHotOcrCount,
                    ocrPreHotTruncated
            );
        } else if (boundedFiltered) {
            scanBoundedFilteredOcrRangeBackward(
                    obsStore,
                    ocrHotCtx.ocrStreamToLane().keySet(),
                    effectivePreStart,
                    effectivePreEnd,
                    cappedLimit,
                    spec,
                    ocrHotCtx.ocrStreamToLaneByKey(),
                    ocrByObsId,
                    ocrLaneByObsId,
                    ocrMatchedObsIds,
                    ocrPreHotTruncated,
                    matchedRecencyByObsId,
                    adjHitCap
            );
        } else {
            Instant prePhenStart = VehicleIncidentAggregator.subtractSecondsClamped(effectivePreStart, 3_600L);
            Instant prePhenEnd = VehicleIncidentAggregator.addSecondsClamped(effectivePreEnd, 120L);
            ObsFilter.Builder preFilterBuilder = new ObsFilter.Builder()
                    .withDataStreams(ocrHotCtx.ocrStreamToLane().keySet())
                    .withPhenomenonTimeDuring(prePhenStart, prePhenEnd)
                    .withResultTimeDuring(effectivePreStart, VehicleIncidentAggregator.clampSqlEnd(effectivePreEnd));
            applyOcrCqlPushdown(preFilterBuilder, spec);
            collectMatchingOcrFromStore(
                    obsStore,
                    preFilterBuilder.build(),
                    spec,
                    ocrHotCtx.ocrStreamToLaneByKey(),
                    ocrByObsId,
                    ocrLaneByObsId,
                    ocrMatchedObsIds,
                    matchedRecencyByObsId
            );
        }
    }

    static void scanVehicleOcrFallback(
            IObsStore obsStore,
            OcrHotContext ocrHotCtx,
            Instant start,
            VehicleIncidentSpec spec,
            int cappedLimit,
            Map<String, OcrMatchSummary> ocrByObsId,
            Map<String, String> ocrLaneByObsId,
            Set<String> ocrMatchedObsIds,
            AtomicLong skippedPreHotOcrCount,
            AtomicBoolean ocrPreHotTruncated
    ) {
        Instant widenedStart = ocrHotCtx.widenedStart();
        Instant widenedEnd = ocrHotCtx.widenedEnd();
        Instant warmupEnd = ocrHotCtx.warmupEnd();
        if (spec.matchMode() == MatchMode.IS_NOT_EMPTY && cappedLimit > 0) {
            Instant fallbackStart = (start == null || start.isBefore(Instant.EPOCH)) ? Instant.EPOCH : start;
            Instant fallbackEnd = widenedEnd != null ? VehicleIncidentAggregator.clampSqlEnd(widenedEnd) : warmupEnd;
            if (!fallbackEnd.isBefore(fallbackStart)) {
                scanBoundedOcrRangeBackward(
                        obsStore,
                        ocrHotCtx.ocrStreamToLane().keySet(),
                        fallbackStart,
                        fallbackEnd,
                        cappedLimit,
                        spec,
                        ocrHotCtx.ocrStreamToLaneByKey(),
                        ocrByObsId,
                        ocrLaneByObsId,
                        ocrMatchedObsIds,
                        skippedPreHotOcrCount,
                        ocrPreHotTruncated
                );
            }
            return;
        }

        if ((spec.matchMode() == MatchMode.STARTS_WITH || spec.matchMode() == MatchMode.CONTAINS) && cappedLimit > 0) {
            Instant fallbackStart = (start == null || start.isBefore(Instant.EPOCH)) ? Instant.EPOCH : start;
            Instant fallbackEnd = widenedEnd != null ? VehicleIncidentAggregator.clampSqlEnd(widenedEnd) : warmupEnd;
            if (!fallbackEnd.isBefore(fallbackStart)) {
                scanBoundedFilteredOcrRangeBackward(
                        obsStore,
                        ocrHotCtx.ocrStreamToLane().keySet(),
                        fallbackStart,
                        fallbackEnd,
                        cappedLimit,
                        spec,
                        ocrHotCtx.ocrStreamToLaneByKey(),
                        ocrByObsId,
                        ocrLaneByObsId,
                        ocrMatchedObsIds,
                        ocrPreHotTruncated,
                        null,
                        null
                );
            }
            return;
        }

        ObsFilter.Builder filterBuilder = new ObsFilter.Builder()
                .withDataStreams(ocrHotCtx.ocrStreamToLane().keySet());
        if (widenedStart != null && widenedEnd != null) {
            filterBuilder.withPhenomenonTimeDuring(widenedStart, widenedEnd);
            filterBuilder.withResultTimeDuring(start, VehicleIncidentAggregator.clampSqlEnd(widenedEnd));
        }
        applyOcrCqlPushdown(filterBuilder, spec);
        collectMatchingOcrFromStore(
                obsStore,
                filterBuilder.build(),
                spec,
                ocrHotCtx.ocrStreamToLaneByKey(),
                ocrByObsId,
                ocrLaneByObsId,
                ocrMatchedObsIds,
                null
        );
    }
}
