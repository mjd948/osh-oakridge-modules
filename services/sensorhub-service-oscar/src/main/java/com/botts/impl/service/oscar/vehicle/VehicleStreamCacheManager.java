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
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.AdjudicationSearchCacheSlot;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.CachedOcrObsRecord;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.LaneStreamMetadata;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.LaneTopology;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.MatchMode;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.OcrHotContext;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.OcrMatchSummary;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.OcrSearchCacheSlot;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.RawAdjudicationEntry;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.VehicleIncidentSpec;
import net.opengis.swe.v20.DataBlock;
import org.sensorhub.api.command.ICommandData;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.data.IObsData;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.command.CommandFilter;
import org.sensorhub.api.datastore.command.CommandStatusFilter;
import org.sensorhub.api.datastore.command.CommandStreamFilter;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.VehicleOcrResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-private collaborator managing the rolling 30-day adjudication and vehicle-OCR hot caches,
 * weak-reference database slot pruning, per-stream watermark coalescing, oldest-first bounded
 * eviction, and warm-cache OCR enrichment for {@link VehicleIncidentAggregator}.
 */
final class VehicleStreamCacheManager {

    private VehicleStreamCacheManager() {}

    static RawAdjudicationEntry parseRawAdjudicationStatus(
            ICommandStatus entry,
            String statusKey,
            int seq,
            String cmdStreamKey
    ) {
        if (entry == null || entry.getResult() == null || entry.getResult().getInlineRecords() == null) {
            return null;
        }
        List<DataBlock> blocks = entry.getResult().getInlineRecords().stream().toList();
        if (blocks.isEmpty() || blocks.get(0) == null) {
            return null;
        }
        DataBlock block = blocks.get(0);
        try {
            int isotopeCount = Math.max(0, block.getIntValue(3));
            int fileCountIdx = 5 + isotopeCount;
            int fileCount = Math.max(0, block.getIntValue(fileCountIdx));
            int occIdx = fileCountIdx + 1 + fileCount;
            String occupancyObsId = VehicleIncidentAggregator.nonNull(block.getStringValue(occIdx));
            String vehicleId = VehicleIncidentAggregator.nonNull(block.getStringValue(occIdx + 1));
            if (occupancyObsId.isBlank()) {
                occupancyObsId = "adj-cmd-" + (entry.getCommandID() != null ? entry.getCommandID().toString() : seq);
            }
            return new RawAdjudicationEntry(
                    VehicleIncidentAggregator.nonNull(statusKey),
                    seq,
                    entry.getCommandID(),
                    VehicleIncidentAggregator.nonNull(cmdStreamKey),
                    entry.getReportTime(),
                    block,
                    occupancyObsId,
                    vehicleId
            );
        } catch (Exception ignored) {
            return null;
        }
    }

    static void resolveCommandStreamKeysIntoMap(
            IObsSystemDatabase db,
            Set<BigId> missingCommandIds,
            Map<String, String> targetMap
    ) {
        if (missingCommandIds == null || missingCommandIds.isEmpty() || db.getCommandStore() == null) {
            return;
        }
        if (missingCommandIds.size() == 1) {
            BigId singleId = missingCommandIds.iterator().next();
            try {
                ICommandData cmd = db.getCommandStore().get(singleId);
                if (cmd != null && cmd.getCommandStreamID() != null) {
                    targetMap.put(
                            VehicleIncidentAggregator.bigIdLookupKey(singleId),
                            VehicleIncidentAggregator.bigIdLookupKey(cmd.getCommandStreamID()));
                }
            } catch (Exception ignored) {
            }
            return;
        }
        List<BigId> allIds = new ArrayList<>(missingCommandIds);
        for (int offset = 0; offset < allIds.size(); offset += VehicleIncidentAggregator.DIRECT_CMD_STATUS_CHUNK_SIZE) {
            List<BigId> chunk = allIds.subList(
                    offset, Math.min(allIds.size(), offset + VehicleIncidentAggregator.DIRECT_CMD_STATUS_CHUNK_SIZE));
            try (var cmdEntries = db.getCommandStore().selectEntries(
                    new CommandFilter.Builder().withInternalIDs(chunk).build())) {
                cmdEntries.forEach(kv -> {
                    if (kv != null && kv.getKey() != null && kv.getValue() != null
                            && kv.getValue().getCommandStreamID() != null) {
                        targetMap.put(
                                VehicleIncidentAggregator.bigIdLookupKey(kv.getKey()),
                                VehicleIncidentAggregator.bigIdLookupKey(kv.getValue().getCommandStreamID()));
                    }
                });
            } catch (Exception ignored) {
            }
        }
    }

    static void pruneAdjudicationEntriesBefore(AdjudicationSearchCacheSlot slot, Instant cutoffFloor) {
        if (cutoffFloor == null || slot.allEntries.isEmpty()) {
            return;
        }
        boolean anyExpired = false;
        for (RawAdjudicationEntry e : slot.allEntries) {
            if (e.effectiveTime().isBefore(cutoffFloor)) {
                anyExpired = true;
                break;
            }
        }
        if (!anyExpired) {
            return;
        }
        List<RawAdjudicationEntry> surviving = new ArrayList<>(slot.allEntries.size());
        for (RawAdjudicationEntry e : slot.allEntries) {
            if (!e.effectiveTime().isBefore(cutoffFloor)) {
                surviving.add(e);
            }
        }
        rebuildAdjudicationSlotIndexes(slot, surviving);
    }

    static void evictOldestAdjudicationEntries(AdjudicationSearchCacheSlot slot) {
        int currentSize = slot.allEntries.size();
        if (currentSize <= slot.maxCachedEntries) {
            return;
        }
        slot.allEntries.sort(Comparator.comparing(RawAdjudicationEntry::effectiveTime)
                .thenComparingInt(RawAdjudicationEntry::sequence));
        int targetSize = Math.max(1, slot.maxCachedEntries - Math.max(1, slot.maxCachedEntries / 8));
        if (targetSize >= currentSize) {
            targetSize = slot.maxCachedEntries;
        }
        int evictCount = currentSize - targetSize;
        List<RawAdjudicationEntry> surviving = new ArrayList<>(slot.allEntries.subList(evictCount, currentSize));
        Instant newFloor = surviving.get(0).effectiveTime();
        if (slot.hotWindowStart == null || newFloor.isAfter(slot.hotWindowStart)) {
            slot.hotWindowStart = newFloor;
        }
        rebuildAdjudicationSlotIndexes(slot, surviving);
    }

    static void rebuildAdjudicationSlotIndexes(
            AdjudicationSearchCacheSlot slot,
            List<RawAdjudicationEntry> surviving
    ) {
        slot.allEntries.clear();
        slot.allEntries.addAll(surviving);
        slot.seenStatusIds.clear();
        slot.cmdIdToStreamKey.clear();
        for (RawAdjudicationEntry e : surviving) {
            if (!e.statusKey().isEmpty()) {
                slot.seenStatusIds.add(e.statusKey());
            }
            if (e.commandId() != null && !e.cmdStreamKey().isEmpty()) {
                slot.cmdIdToStreamKey.putIfAbsent(
                        VehicleIncidentAggregator.bigIdLookupKey(e.commandId()), e.cmdStreamKey());
            }
        }
    }

    static void ingestAdjudicationBatch(
            IObsSystemDatabase db,
            AdjudicationSearchCacheSlot slot,
            List<Map.Entry<BigId, ICommandStatus>> rawBatch,
            String knownSingleStreamKey
    ) {
        if (rawBatch == null || rawBatch.isEmpty()) {
            return;
        }
        Map<String, String> batchCmdToStreamKey = Map.of();
        if (knownSingleStreamKey == null || knownSingleStreamKey.isEmpty()) {
            Set<BigId> missingCmdIds = new LinkedHashSet<>();
            for (var kv : rawBatch) {
                if (kv != null && kv.getValue() != null && kv.getValue().getCommandID() != null) {
                    String cmdKey = VehicleIncidentAggregator.bigIdLookupKey(kv.getValue().getCommandID());
                    if (!slot.cmdIdToStreamKey.containsKey(cmdKey)) {
                        missingCmdIds.add(kv.getValue().getCommandID());
                    }
                }
            }
            if (!missingCmdIds.isEmpty()) {
                Map<String, String> resolved = new HashMap<>(missingCmdIds.size() * 2);
                resolveCommandStreamKeysIntoMap(db, missingCmdIds, resolved);
                batchCmdToStreamKey = resolved;
            }
        }
        for (var kv : rawBatch) {
            if (kv == null || kv.getValue() == null) {
                continue;
            }
            ICommandStatus status = kv.getValue();
            String cmdKey = status.getCommandID() != null
                    ? VehicleIncidentAggregator.bigIdLookupKey(status.getCommandID())
                    : "";
            String csKey;
            if (knownSingleStreamKey != null && !knownSingleStreamKey.isEmpty()) {
                csKey = knownSingleStreamKey;
            } else if (!cmdKey.isEmpty()) {
                csKey = slot.cmdIdToStreamKey.getOrDefault(cmdKey, batchCmdToStreamKey.getOrDefault(cmdKey, ""));
            } else {
                csKey = "";
            }
            if (!csKey.isEmpty()) {
                Instant rt = status.getReportTime();
                if (rt != null) {
                    slot.watermarkByStreamKey.merge(csKey, rt, (prev, curr) -> curr.isAfter(prev) ? curr : prev);
                }
            }
            String statusKey = kv.getKey() != null
                    ? VehicleIncidentAggregator.bigIdLookupKey(kv.getKey())
                    : ("seq-" + slot.nextSeq);
            if (slot.seenStatusIds.contains(statusKey)) {
                continue;
            }
            RawAdjudicationEntry parsed = parseRawAdjudicationStatus(status, statusKey, slot.nextSeq, csKey);
            if (parsed == null || VehicleIncidentAggregator.normalizeVehicleId(parsed.vehicleId()).isEmpty()) {
                // Automated Code 9999 (EML Non-Threat), Code 9998 (Extended Occupancy), and other
                // blank-vehicleId dispositions never match vehicle-ID queries; skip caching them
                // while keeping watermarkByStreamKey advanced so delta scans never re-read them.
                continue;
            }
            slot.nextSeq++;
            slot.seenStatusIds.add(statusKey);
            if (!cmdKey.isEmpty() && !csKey.isEmpty()) {
                slot.cmdIdToStreamKey.putIfAbsent(cmdKey, csKey);
            }
            slot.allEntries.add(parsed);
            if (slot.allEntries.size() > slot.maxCachedEntries) {
                evictOldestAdjudicationEntries(slot);
            }
        }
    }

    static void scanCommandStatusFilterIntoSlot(
            IObsSystemDatabase db,
            AdjudicationSearchCacheSlot slot,
            CommandStatusFilter filter,
            String knownSingleStreamKey
    ) {
        List<Map.Entry<BigId, ICommandStatus>> batch = new ArrayList<>();
        try (var stream = db.getCommandStatusStore().selectEntries(filter)) {
            var it = stream.iterator();
            while (it.hasNext()) {
                var kv = it.next();
                if (kv == null || kv.getValue() == null) {
                    continue;
                }
                String statusKey = kv.getKey() != null ? VehicleIncidentAggregator.bigIdLookupKey(kv.getKey()) : null;
                if (statusKey != null && slot.seenStatusIds.contains(statusKey)) {
                    continue;
                }
                batch.add(kv);
                if (batch.size() >= 1_024) {
                    ingestAdjudicationBatch(db, slot, batch, knownSingleStreamKey);
                    batch.clear();
                }
            }
        }
        if (!batch.isEmpty()) {
            ingestAdjudicationBatch(db, slot, batch, knownSingleStreamKey);
        }
    }

    static AdjudicationHotContext scanAdjudicationsHotCache(
            IObsSystemDatabase db,
            Set<String> candidateLanes,
            LaneTopology laneTopology,
            Instant start,
            Instant end,
            VehicleIncidentSpec spec,
            Instant nowWall,
            Map<String, List<RawAdjudicationEntry>> rawAdjudicationsByObsId,
            Map<String, String> cmdStreamToLaneByKey,
            Map<String, Set<BigId>> cmdStreamIdsByLaneUid,
            Set<String> adjMatchedObsIds,
            Map<String, Instant> matchedRecencyByObsId
    ) {
        if (db.getCommandStatusStore() == null || db.getCommandStore() == null || candidateLanes.isEmpty()) {
            return AdjudicationHotContext.EMPTY;
        }
        Set<BigId> cmdStreamBigIds = new LinkedHashSet<>();
        try (var csEntries = db.getCommandStore().getCommandStreams().selectEntries(
                new CommandStreamFilter.Builder()
                        .withSystems().withUniqueIDs(candidateLanes).includeMembers(true).done()
                        .build())) {
            csEntries.forEach(entry -> {
                if (entry.getKey() != null
                        && VehicleIncidentAggregator.isAdjudicationCommandStream(entry.getValue())
                        && entry.getValue().getSystemID() != null) {
                    BigId csId = entry.getKey().getInternalID();
                    if (csId != null) {
                        cmdStreamBigIds.add(csId);
                        String sysUid = entry.getValue().getSystemID().getUniqueID();
                        String resolvedLaneUid = VehicleIncidentAggregator.resolveOwningLaneUid(sysUid, laneTopology);
                        String effectiveLaneUid = !resolvedLaneUid.isBlank() ? resolvedLaneUid : sysUid;
                        String k = VehicleIncidentAggregator.bigIdLookupKey(csId);
                        cmdStreamToLaneByKey.put(k, effectiveLaneUid);
                        if (effectiveLaneUid != null && !effectiveLaneUid.isBlank()) {
                            cmdStreamIdsByLaneUid.computeIfAbsent(effectiveLaneUid, ignored -> new LinkedHashSet<>()).add(csId);
                        }
                        if (sysUid != null && !sysUid.isBlank()) {
                            cmdStreamIdsByLaneUid.computeIfAbsent(sysUid, ignored -> new LinkedHashSet<>()).add(csId);
                        }
                    }
                }
            });
        } catch (Exception ignored) {
        }
        if (cmdStreamBigIds.isEmpty()) {
            return AdjudicationHotContext.EMPTY;
        }

        Instant widenedEnd = end != null ? VehicleIncidentAggregator.addSecondsClamped(end, 86_400L * 30L) : null;

        String cacheKey = String.valueOf(System.identityHashCode(db));
        if (VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.size() > VehicleIncidentAggregator.MAX_DB_CACHE_SLOTS) {
            VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.entrySet().removeIf(e -> e.getValue().dbRef.get() == null);
            if (VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.size() > VehicleIncidentAggregator.MAX_DB_CACHE_SLOTS) {
                VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.clear();
            }
        }
        AdjudicationSearchCacheSlot slot = VehicleIncidentAggregator.ADJ_CACHE_BY_KEY.compute(cacheKey, (k, existing) ->
                (existing == null || existing.dbRef.get() != db) ? new AdjudicationSearchCacheSlot(db) : existing);

        Instant anchorEnd = (end != null
                && end.isBefore(VehicleIncidentAggregator.MAX_SAFE_SQL_INSTANT)
                && end.isAfter(nowWall))
                ? end
                : nowWall;
        Instant warmupReportEnd = VehicleIncidentAggregator.addSecondsClamped(anchorEnd, 86_400L * 31L);
        Instant rollingFloor = VehicleIncidentAggregator.subtractSecondsClamped(
                nowWall.minus(VehicleIncidentAggregator.HOT_CACHE_WINDOW),
                VehicleIncidentAggregator.HOT_CACHE_BOUNDARY_SLACK.getSeconds());

        List<RawAdjudicationEntry> snapshotEntries = null;
        Instant slotHotStart = null;
        boolean cacheReady = false;
        synchronized (slot) {
            try {
                if (slot.hotWindowStart == null) {
                    slot.hotWindowStart = rollingFloor;
                } else if (rollingFloor.isAfter(slot.hotWindowStart.plusSeconds(
                        VehicleIncidentAggregator.ACTIVE_WATERMARK_COALESCE_SECONDS))) {
                    slot.hotWindowStart = rollingFloor;
                    pruneAdjudicationEntriesBefore(slot, slot.hotWindowStart);
                }

                Set<BigId> unseenStreamIds = new LinkedHashSet<>();
                Set<BigId> emptyWarmedStreamIds = new LinkedHashSet<>();
                Map<BigId, Instant> activeWarmedStreams = new LinkedHashMap<>();
                for (BigId csId : cmdStreamBigIds) {
                    String csKey = VehicleIncidentAggregator.bigIdLookupKey(csId);
                    if (!slot.loadedStreamKeys.contains(csKey)) {
                        unseenStreamIds.add(csId);
                    } else {
                        Instant wm = slot.watermarkByStreamKey.get(csKey);
                        if (wm == null) {
                            emptyWarmedStreamIds.add(csId);
                        } else {
                            activeWarmedStreams.put(csId, wm);
                        }
                    }
                }

                Instant warmupIssueStart = VehicleIncidentAggregator.subtractSecondsClamped(slot.hotWindowStart, 3_600L);
                if (!unseenStreamIds.isEmpty()) {
                    String singleKey = unseenStreamIds.size() == 1
                            ? VehicleIncidentAggregator.bigIdLookupKey(unseenStreamIds.iterator().next())
                            : null;
                    CommandStatusFilter unseenFilter = new CommandStatusFilter.Builder()
                            .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                            .withReportTimeDuring(slot.hotWindowStart, warmupReportEnd)
                            .withCommands(new CommandFilter.Builder()
                                    .withCommandStreams(unseenStreamIds)
                                    .withIssueTimeDuring(warmupIssueStart, warmupReportEnd)
                                    .build())
                            .build();
                    scanCommandStatusFilterIntoSlot(db, slot, unseenFilter, singleKey);
                    for (BigId csId : unseenStreamIds) {
                        slot.loadedStreamKeys.add(VehicleIncidentAggregator.bigIdLookupKey(csId));
                    }
                }

                if (!emptyWarmedStreamIds.isEmpty()) {
                    String singleKey = emptyWarmedStreamIds.size() == 1
                            ? VehicleIncidentAggregator.bigIdLookupKey(emptyWarmedStreamIds.iterator().next())
                            : null;
                    CommandStatusFilter emptyFilter = new CommandStatusFilter.Builder()
                            .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                            .withReportTimeDuring(slot.hotWindowStart, warmupReportEnd)
                            .withCommands(new CommandFilter.Builder()
                                    .withCommandStreams(emptyWarmedStreamIds)
                                    .withIssueTimeDuring(warmupIssueStart, warmupReportEnd)
                                    .build())
                            .build();
                    scanCommandStatusFilterIntoSlot(db, slot, emptyFilter, singleKey);
                }

                if (!activeWarmedStreams.isEmpty()) {
                    Instant maxWm = Instant.EPOCH;
                    for (Instant wm : activeWarmedStreams.values()) {
                        if (wm.isAfter(maxWm)) {
                            maxWm = wm;
                        }
                    }
                    Instant baseEnd = maxWm.isAfter(anchorEnd) ? maxWm : anchorEnd;
                    Instant deltaEnd = VehicleIncidentAggregator.addSecondsClamped(baseEnd, 86_400L * 31L);
                    Instant recentCutoff = VehicleIncidentAggregator.subtractSecondsClamped(
                            maxWm, VehicleIncidentAggregator.ACTIVE_WATERMARK_COALESCE_SECONDS);

                    Set<BigId> recentStreams = new LinkedHashSet<>();
                    Instant minRecentWm = null;
                    Map<BigId, Instant> idleStreams = new LinkedHashMap<>();
                    for (Map.Entry<BigId, Instant> e : activeWarmedStreams.entrySet()) {
                        Instant wm = e.getValue();
                        if (!wm.isBefore(recentCutoff)) {
                            recentStreams.add(e.getKey());
                            if (minRecentWm == null || wm.isBefore(minRecentWm)) {
                                minRecentWm = wm;
                            }
                        } else {
                            idleStreams.put(e.getKey(), wm);
                        }
                    }

                    if (!recentStreams.isEmpty() && minRecentWm != null) {
                        Instant deltaStart = VehicleIncidentAggregator.subtractSecondsClamped(minRecentWm, 120L);
                        Instant deltaIssueStart = VehicleIncidentAggregator.subtractSecondsClamped(deltaStart, 86_400L);
                        String singleKey = recentStreams.size() == 1
                                ? VehicleIncidentAggregator.bigIdLookupKey(recentStreams.iterator().next())
                                : null;
                        CommandStatusFilter deltaFilter = new CommandStatusFilter.Builder()
                                .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                                .withCommands(new CommandFilter.Builder()
                                        .withCommandStreams(recentStreams)
                                        .withIssueTimeDuring(deltaIssueStart, deltaEnd)
                                        .build())
                                .withReportTimeDuring(deltaStart, deltaEnd)
                                .build();
                        scanCommandStatusFilterIntoSlot(db, slot, deltaFilter, singleKey);
                    }

                    for (Map.Entry<BigId, Instant> idle : idleStreams.entrySet()) {
                        Instant idleStart = idle.getValue().plusMillis(1L);
                        if (idleStart.isAfter(deltaEnd)) {
                            continue;
                        }
                        Instant idleIssueStart = VehicleIncidentAggregator.subtractSecondsClamped(idleStart, 86_400L);
                        String singleKey = VehicleIncidentAggregator.bigIdLookupKey(idle.getKey());
                        CommandStatusFilter idleFilter = new CommandStatusFilter.Builder()
                                .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                                .withCommands(new CommandFilter.Builder()
                                        .withCommandStreams(Set.of(idle.getKey()))
                                        .withIssueTimeDuring(idleIssueStart, deltaEnd)
                                        .build())
                                .withReportTimeDuring(idleStart, deltaEnd)
                                .build();
                        scanCommandStatusFilterIntoSlot(db, slot, idleFilter, singleKey);
                    }
                }

                snapshotEntries = new ArrayList<>(slot.allEntries);
                slotHotStart = slot.hotWindowStart;
                cacheReady = true;
            } catch (Exception ignored) {
                snapshotEntries = null;
                cacheReady = false;
            }
        }

        if (cacheReady && snapshotEntries != null && slotHotStart != null) {
            Set<String> seenCmdKeys = new HashSet<>();
            for (RawAdjudicationEntry parsed : snapshotEntries) {
                if (!parsed.cmdStreamKey().isEmpty() && !cmdStreamToLaneByKey.containsKey(parsed.cmdStreamKey())) {
                    continue;
                }
                Instant rt = parsed.reportTime();
                if (start != null && rt != null && rt.isBefore(start)) {
                    continue;
                }
                if (widenedEnd != null && rt != null && rt.isAfter(widenedEnd)) {
                    continue;
                }
                if (parsed.commandId() != null) {
                    seenCmdKeys.add(VehicleIncidentAggregator.bigIdLookupKey(parsed.commandId()));
                }
                rawAdjudicationsByObsId.computeIfAbsent(parsed.occupancyObsId(), k -> new ArrayList<>())
                        .add(parsed);
                String normVehicle = VehicleIncidentAggregator.normalizeVehicleId(parsed.vehicleId());
                if (spec.matchMode().matches(normVehicle, spec.normalizedVehicleId())) {
                    adjMatchedObsIds.add(parsed.occupancyObsId());
                    if (matchedRecencyByObsId != null) {
                        matchedRecencyByObsId.merge(
                                parsed.occupancyObsId(), parsed.effectiveTime(), VehicleIncidentAggregator::maxInstant);
                    }
                }
            }
            return new AdjudicationHotContext(cmdStreamBigIds, widenedEnd, true, slotHotStart, seenCmdKeys);
        }

        return new AdjudicationHotContext(cmdStreamBigIds, widenedEnd, false, null, Set.of());
    }

    static void pruneOcrRecordsBefore(OcrSearchCacheSlot slot, Instant cutoffFloor) {
        if (cutoffFloor == null || slot.allRecords.isEmpty()) {
            return;
        }
        boolean anyExpired = false;
        for (CachedOcrObsRecord rec : slot.allRecords) {
            if (rec.effectiveTime().isBefore(cutoffFloor)) {
                anyExpired = true;
                break;
            }
        }
        if (!anyExpired) {
            return;
        }
        List<CachedOcrObsRecord> surviving = new ArrayList<>(slot.allRecords.size());
        for (CachedOcrObsRecord rec : slot.allRecords) {
            if (!rec.effectiveTime().isBefore(cutoffFloor)) {
                surviving.add(rec);
            }
        }
        rebuildOcrSlotIndexes(slot, surviving);
    }

    static void evictOldestOcrRecords(OcrSearchCacheSlot slot) {
        int currentSize = slot.allRecords.size();
        if (currentSize <= slot.maxCachedEntries) {
            return;
        }
        slot.allRecords.sort(Comparator.comparing(CachedOcrObsRecord::effectiveTime));
        int targetSize = Math.max(1, slot.maxCachedEntries - Math.max(1, slot.maxCachedEntries / 8));
        if (targetSize >= currentSize) {
            targetSize = slot.maxCachedEntries;
        }
        int evictCount = currentSize - targetSize;
        List<CachedOcrObsRecord> surviving = new ArrayList<>(slot.allRecords.subList(evictCount, currentSize));
        Instant newFloor = surviving.get(0).effectiveTime();
        if (slot.hotWindowStart == null || newFloor.isAfter(slot.hotWindowStart)) {
            slot.hotWindowStart = newFloor;
        }
        rebuildOcrSlotIndexes(slot, surviving);
    }

    static void rebuildOcrSlotIndexes(OcrSearchCacheSlot slot, List<CachedOcrObsRecord> surviving) {
        slot.allRecords.clear();
        slot.allRecords.addAll(surviving);
        slot.seenObsIds.clear();
        slot.byNormValue.clear();
        slot.bestByOccObsId.clear();
        for (CachedOcrObsRecord rec : surviving) {
            if (!rec.obsKeyStr().isEmpty()) {
                slot.seenObsIds.add(rec.obsKeyStr());
            }
            slot.byNormValue.computeIfAbsent(rec.summary().normalizedValue(), k -> new ArrayList<>()).add(rec);
            CachedOcrObsRecord prevBest = slot.bestByOccObsId.get(rec.occObsId());
            if (prevBest == null || rec.summary().confidence() >= prevBest.summary().confidence()) {
                slot.bestByOccObsId.put(rec.occObsId(), rec);
            }
        }
    }

    static void ingestCachedOcrRecord(OcrSearchCacheSlot slot, BigId obsKey, IObsData obs) {
        if (obs == null || obs.getResult() == null) {
            return;
        }
        String dsKey = VehicleIncidentAggregator.bigIdLookupKey(obs.getDataStreamID());
        if (!dsKey.isEmpty()) {
            Instant rt = obs.getResultTime() != null ? obs.getResultTime() : obs.getPhenomenonTime();
            if (rt != null) {
                slot.watermarkByStreamKey.merge(dsKey, rt, (prev, curr) -> curr.isAfter(prev) ? curr : prev);
            }
        }
        String keyStr = obsKey != null ? VehicleIncidentAggregator.bigIdLookupKey(obsKey) : null;
        if (keyStr != null && slot.seenObsIds.contains(keyStr)) {
            return;
        }
        try {
            VehicleOcrResult ocr = VehicleOcrResult.toVehicleOcrResult(obs.getResult());
            String occObsId = VehicleIncidentAggregator.nonNull(ocr.getOccupancyObsId()).trim();
            if (occObsId.isEmpty()) {
                return;
            }
            if (keyStr != null) {
                slot.seenObsIds.add(keyStr);
            }
            String candNorm = !ocr.getNormalizedValue().isBlank()
                    ? VehicleIncidentAggregator.normalizeVehicleId(ocr.getNormalizedValue())
                    : VehicleIncidentAggregator.normalizeVehicleId(ocr.getValue());
            OcrMatchSummary summary = VehicleIncidentAggregator.toOcrSummary(ocr, candNorm);
            CachedOcrObsRecord rec = new CachedOcrObsRecord(
                    keyStr != null ? keyStr : "",
                    occObsId,
                    summary,
                    dsKey,
                    obs.getPhenomenonTime(),
                    obs.getResultTime()
            );
            slot.allRecords.add(rec);
            slot.byNormValue.computeIfAbsent(candNorm, k -> new ArrayList<>()).add(rec);
            CachedOcrObsRecord prevBest = slot.bestByOccObsId.get(occObsId);
            if (prevBest == null || summary.confidence() >= prevBest.summary().confidence()) {
                slot.bestByOccObsId.put(occObsId, rec);
            }
            if (slot.allRecords.size() > slot.maxCachedEntries) {
                evictOldestOcrRecords(slot);
            }
        } catch (Exception ignored) {
        }
    }

    static void scanOcrFilterIntoSlot(IObsStore obsStore, OcrSearchCacheSlot slot, ObsFilter filter) {
        try (var stream = obsStore.selectEntries(filter)) {
            stream.forEach(kv -> {
                if (kv != null) {
                    ingestCachedOcrRecord(slot, kv.getKey(), kv.getValue());
                }
            });
        }
    }

    static OcrHotContext scanVehicleOcrHotCache(
            IObsSystemDatabase db,
            IObsStore obsStore,
            String[] explicitLanes,
            Set<String> allowedLaneFilter,
            LaneTopology laneTopology,
            Instant start,
            Instant end,
            VehicleIncidentSpec spec,
            Instant nowWall,
            Map<String, OcrMatchSummary> ocrByObsId,
            Map<String, String> ocrLaneByObsId,
            Set<String> ocrMatchedObsIds,
            Map<String, Instant> matchedRecencyByObsId
    ) {
        Map<BigId, String> ocrStreamToLane = VehicleIncidentAggregator.findVehicleOcrStreams(
                db, explicitLanes, allowedLaneFilter, laneTopology);
        if (ocrStreamToLane.isEmpty()) {
            return OcrHotContext.EMPTY;
        }
        Map<String, String> ocrStreamToLaneByKey = new HashMap<>(ocrStreamToLane.size() * 2);
        for (Map.Entry<BigId, String> e : ocrStreamToLane.entrySet()) {
            ocrStreamToLaneByKey.put(VehicleIncidentAggregator.bigIdLookupKey(e.getKey()), e.getValue());
        }

        Instant widenedStart = start != null ? VehicleIncidentAggregator.subtractSecondsClamped(start, 3_600L) : null;
        Instant widenedEnd = end != null ? VehicleIncidentAggregator.addSecondsClamped(end, 120L) : null;

        // Per-database bounded rolling hot-window cache with per-stream watermarks so enabling OCR on
        // a new lane, restarting after years of operation, or running 15m..30d searches never scans
        // multi-year cold Parquet archives on warmup.
        String cacheKey = String.valueOf(System.identityHashCode(db));
        if (VehicleIncidentAggregator.OCR_CACHE_BY_KEY.size() > VehicleIncidentAggregator.MAX_DB_CACHE_SLOTS) {
            VehicleIncidentAggregator.OCR_CACHE_BY_KEY.entrySet().removeIf(e -> e.getValue().dbRef.get() == null);
            if (VehicleIncidentAggregator.OCR_CACHE_BY_KEY.size() > VehicleIncidentAggregator.MAX_DB_CACHE_SLOTS) {
                VehicleIncidentAggregator.OCR_CACHE_BY_KEY.clear();
            }
        }
        OcrSearchCacheSlot slot = VehicleIncidentAggregator.OCR_CACHE_BY_KEY.compute(cacheKey, (k, existing) ->
                (existing == null || existing.dbRef.get() != db) ? new OcrSearchCacheSlot(db) : existing);

        Instant anchorEnd = (end != null
                && end.isBefore(VehicleIncidentAggregator.MAX_SAFE_SQL_INSTANT)
                && end.isAfter(nowWall))
                ? end
                : nowWall;
        Instant warmupEnd = VehicleIncidentAggregator.addSecondsClamped(anchorEnd, 3_600L);
        Instant rollingFloor = VehicleIncidentAggregator.subtractSecondsClamped(
                nowWall.minus(VehicleIncidentAggregator.HOT_CACHE_WINDOW),
                VehicleIncidentAggregator.HOT_CACHE_BOUNDARY_SLACK.getSeconds());

        List<CachedOcrObsRecord> candidates = null;
        Instant slotHotStart = null;
        boolean cacheReady = false;
        synchronized (slot) {
            try {
                if (slot.hotWindowStart == null) {
                    slot.hotWindowStart = rollingFloor;
                } else if (rollingFloor.isAfter(slot.hotWindowStart.plusSeconds(
                        VehicleIncidentAggregator.ACTIVE_WATERMARK_COALESCE_SECONDS))) {
                    slot.hotWindowStart = rollingFloor;
                    pruneOcrRecordsBefore(slot, slot.hotWindowStart);
                }

                Set<BigId> unseenStreamIds = new LinkedHashSet<>();
                Set<BigId> emptyWarmedStreamIds = new LinkedHashSet<>();
                Map<BigId, Instant> activeWarmedStreams = new LinkedHashMap<>();
                for (BigId dsId : ocrStreamToLane.keySet()) {
                    String dsKey = VehicleIncidentAggregator.bigIdLookupKey(dsId);
                    if (!slot.loadedStreamKeys.contains(dsKey)) {
                        unseenStreamIds.add(dsId);
                    } else {
                        Instant wm = slot.watermarkByStreamKey.get(dsKey);
                        if (wm == null) {
                            emptyWarmedStreamIds.add(dsId);
                        } else {
                            activeWarmedStreams.put(dsId, wm);
                        }
                    }
                }

                Instant hotPhenStart = VehicleIncidentAggregator.subtractSecondsClamped(slot.hotWindowStart, 3_600L);
                if (!unseenStreamIds.isEmpty()) {
                    ObsFilter unseenFilter = new ObsFilter.Builder()
                            .withDataStreams(unseenStreamIds)
                            .withPhenomenonTimeDuring(hotPhenStart, warmupEnd)
                            .withResultTimeDuring(slot.hotWindowStart, warmupEnd)
                            .build();
                    scanOcrFilterIntoSlot(obsStore, slot, unseenFilter);
                    for (BigId dsId : unseenStreamIds) {
                        slot.loadedStreamKeys.add(VehicleIncidentAggregator.bigIdLookupKey(dsId));
                    }
                }

                if (!emptyWarmedStreamIds.isEmpty()) {
                    ObsFilter emptyFilter = new ObsFilter.Builder()
                            .withDataStreams(emptyWarmedStreamIds)
                            .withPhenomenonTimeDuring(hotPhenStart, warmupEnd)
                            .withResultTimeDuring(slot.hotWindowStart, warmupEnd)
                            .build();
                    scanOcrFilterIntoSlot(obsStore, slot, emptyFilter);
                }

                if (!activeWarmedStreams.isEmpty()) {
                    Instant maxWm = Instant.EPOCH;
                    for (Instant wm : activeWarmedStreams.values()) {
                        if (wm.isAfter(maxWm)) {
                            maxWm = wm;
                        }
                    }
                    Instant baseEnd = maxWm.isAfter(anchorEnd) ? maxWm : anchorEnd;
                    Instant deltaEnd = VehicleIncidentAggregator.addSecondsClamped(baseEnd, 3_600L);
                    Instant recentCutoff = VehicleIncidentAggregator.subtractSecondsClamped(
                            maxWm, VehicleIncidentAggregator.ACTIVE_WATERMARK_COALESCE_SECONDS);

                    Set<BigId> recentStreams = new LinkedHashSet<>();
                    Instant minRecentWm = null;
                    Map<BigId, Instant> idleStreams = new LinkedHashMap<>();
                    for (Map.Entry<BigId, Instant> e : activeWarmedStreams.entrySet()) {
                        Instant wm = e.getValue();
                        if (!wm.isBefore(recentCutoff)) {
                            recentStreams.add(e.getKey());
                            if (minRecentWm == null || wm.isBefore(minRecentWm)) {
                                minRecentWm = wm;
                            }
                        } else {
                            idleStreams.put(e.getKey(), wm);
                        }
                    }

                    if (!recentStreams.isEmpty() && minRecentWm != null) {
                        Instant deltaStart = VehicleIncidentAggregator.subtractSecondsClamped(minRecentWm, 120L);
                        Instant deltaPhenStart = VehicleIncidentAggregator.subtractSecondsClamped(deltaStart, 3_600L);
                        ObsFilter deltaFilter = new ObsFilter.Builder()
                                .withDataStreams(recentStreams)
                                .withPhenomenonTimeDuring(deltaPhenStart, deltaEnd)
                                .withResultTimeDuring(deltaStart, deltaEnd)
                                .build();
                        scanOcrFilterIntoSlot(obsStore, slot, deltaFilter);
                    }

                    for (Map.Entry<BigId, Instant> idle : idleStreams.entrySet()) {
                        Instant idleStart = idle.getValue().plusMillis(1L);
                        if (idleStart.isAfter(deltaEnd)) {
                            continue;
                        }
                        Instant idlePhenStart = VehicleIncidentAggregator.subtractSecondsClamped(idleStart, 3_600L);
                        ObsFilter idleFilter = new ObsFilter.Builder()
                                .withDataStreams(Set.of(idle.getKey()))
                                .withPhenomenonTimeDuring(idlePhenStart, deltaEnd)
                                .withResultTimeDuring(idleStart, deltaEnd)
                                .build();
                        scanOcrFilterIntoSlot(obsStore, slot, idleFilter);
                    }
                }

                if (spec.matchMode() == MatchMode.EQUALS) {
                    List<CachedOcrObsRecord> exact = slot.byNormValue.get(
                            VehicleIncidentAggregator.normalizeVehicleId(spec.normalizedVehicleId()));
                    candidates = exact != null ? new ArrayList<>(exact) : List.of();
                } else {
                    candidates = new ArrayList<>(slot.allRecords);
                }
                slotHotStart = slot.hotWindowStart;
                cacheReady = true;
            } catch (Exception ignored) {
                candidates = null;
                cacheReady = false;
            }
        }

        if (cacheReady && candidates != null && slotHotStart != null) {
            if (widenedEnd == null || !widenedEnd.isBefore(slotHotStart)) {
                for (CachedOcrObsRecord rec : candidates) {
                    String laneUid = ocrStreamToLaneByKey.get(rec.dsKey());
                    if (laneUid == null) {
                        continue;
                    }
                    Instant pt = rec.phenomenonTime();
                    Instant rt = rec.resultTime();
                    if (widenedStart != null && pt != null && pt.isBefore(widenedStart)) {
                        continue;
                    }
                    if (widenedEnd != null && pt != null && pt.isAfter(widenedEnd)) {
                        continue;
                    }
                    if (start != null && rt != null && rt.isBefore(start)) {
                        continue;
                    }
                    if (widenedEnd != null && rt != null && rt.isAfter(widenedEnd)) {
                        continue;
                    }
                    String candNorm = rec.summary().normalizedValue();
                    if (!spec.matchMode().matches(candNorm, spec.normalizedVehicleId())) {
                        continue;
                    }
                    String occObsId = rec.occObsId();
                    OcrMatchSummary prev = ocrByObsId.get(occObsId);
                    if (prev == null || rec.summary().confidence() >= prev.confidence()) {
                        ocrByObsId.put(occObsId, rec.summary());
                    }
                    if (!laneUid.isBlank()) {
                        ocrLaneByObsId.putIfAbsent(occObsId, laneUid);
                    }
                    ocrMatchedObsIds.add(occObsId);
                    if (matchedRecencyByObsId != null) {
                        matchedRecencyByObsId.merge(
                                occObsId, rec.effectiveTime(), VehicleIncidentAggregator::maxInstant);
                    }
                }
            }
            return new OcrHotContext(
                    ocrStreamToLane, ocrStreamToLaneByKey, widenedStart, widenedEnd, warmupEnd, true, slotHotStart);
        }

        return new OcrHotContext(
                ocrStreamToLane, ocrStreamToLaneByKey, widenedStart, widenedEnd, warmupEnd, false, null);
    }

    static void enrichMissingOcrForMatchedOccupancies(
            IObsSystemDatabase db,
            IObsStore obsStore,
            String[] explicitLanes,
            LaneTopology laneTopology,
            Instant start,
            Instant end,
            Set<String> targetObsIds,
            Map<String, IObsData> loadedOccupancies,
            Map<String, Occupancy> parsedOccupancies,
            Map<String, LaneStreamMetadata> occStreamByDsKey,
            Map<String, OcrMatchSummary> ocrByObsId
    ) {
        Set<String> missingOcrObsIds = new LinkedHashSet<>(targetObsIds);
        missingOcrObsIds.removeAll(ocrByObsId.keySet());
        if (missingOcrObsIds.isEmpty() || missingOcrObsIds.size() > VehicleIncidentAggregator.MAX_PROFILED_PASSES) {
            return;
        }

        Set<String> scopedLanes = new LinkedHashSet<>();
        Instant minOccStart = null;
        Instant maxOccEnd = null;
        boolean hasUnloadedObsId = false;

        for (String obsId : missingOcrObsIds) {
            IObsData occObs = loadedOccupancies.get(obsId);
            Occupancy occ = parsedOccupancies.get(obsId);
            if (occObs == null) {
                hasUnloadedObsId = true;
                continue;
            }
            LaneStreamMetadata meta = occStreamByDsKey.get(
                    VehicleIncidentAggregator.bigIdLookupKey(occObs.getDataStreamID()));
            if (meta != null && meta.laneUid() != null && !meta.laneUid().isBlank()) {
                scopedLanes.add(meta.laneUid());
            } else {
                hasUnloadedObsId = true;
            }
            Instant occStart = occ != null
                    ? VehicleIncidentAggregator.epochSecondsToInstant(occ.getStartTime(), occObs.getPhenomenonTime())
                    : occObs.getPhenomenonTime();
            Instant occEnd = occ != null
                    ? VehicleIncidentAggregator.epochSecondsToInstant(occ.getEndTime(), occObs.getResultTime())
                    : occObs.getResultTime();
            if (occStart != null && (minOccStart == null || occStart.isBefore(minOccStart))) {
                minOccStart = occStart;
            }
            if (occEnd != null && (maxOccEnd == null || occEnd.isAfter(maxOccEnd))) {
                maxOccEnd = occEnd;
            }
        }

        String[] effectiveLanes = (!hasUnloadedObsId && !scopedLanes.isEmpty())
                ? scopedLanes.toArray(String[]::new)
                : explicitLanes;
        Set<String> allowedLanes = (!hasUnloadedObsId && !scopedLanes.isEmpty()) ? scopedLanes : null;
        Map<BigId, String> ocrStreamToLane = VehicleIncidentAggregator.findVehicleOcrStreams(
                db, effectiveLanes, allowedLanes, laneTopology);
        if (ocrStreamToLane.isEmpty()) {
            return;
        }

        // Satisfy any missing OCR summaries from the warm node-wide OCR cache first.
        OcrSearchCacheSlot warmSlot = VehicleIncidentAggregator.OCR_CACHE_BY_KEY.get(
                String.valueOf(System.identityHashCode(db)));
        if (warmSlot != null) {
            Set<String> allowedDsKeys = new LinkedHashSet<>();
            for (BigId dsId : ocrStreamToLane.keySet()) {
                allowedDsKeys.add(VehicleIncidentAggregator.bigIdLookupKey(dsId));
            }
            Instant warmHotFloor = null;
            boolean allAllowedStreamsWarmed = false;
            synchronized (warmSlot) {
                warmHotFloor = warmSlot.hotWindowStart;
                allAllowedStreamsWarmed = warmHotFloor != null
                        && !allowedDsKeys.isEmpty()
                        && warmSlot.loadedStreamKeys.containsAll(allowedDsKeys);
                if (!warmSlot.bestByOccObsId.isEmpty()) {
                    var iter = missingOcrObsIds.iterator();
                    while (iter.hasNext()) {
                        String obsId = iter.next();
                        CachedOcrObsRecord cached = warmSlot.bestByOccObsId.get(obsId);
                        if (cached != null && allowedDsKeys.contains(cached.dsKey())) {
                            ocrByObsId.put(obsId, cached.summary());
                            iter.remove();
                        }
                    }
                }
            }
            // If every candidate OCR stream was already refreshed in the warm hot window and a
            // missing occupancy occurred strictly inside that hot window, its absence from
            // warmSlot.bestByOccObsId proves no OCR record exists — skip a redundant store query.
            if (allAllowedStreamsWarmed && !missingOcrObsIds.isEmpty()) {
                Instant hotCoveredFloor = VehicleIncidentAggregator.addSecondsClamped(warmHotFloor, 60L);
                var iter = missingOcrObsIds.iterator();
                while (iter.hasNext()) {
                    String obsId = iter.next();
                    IObsData occObs = loadedOccupancies.get(obsId);
                    if (occObs == null) {
                        continue;
                    }
                    Occupancy occ = parsedOccupancies.get(obsId);
                    Instant occStart = occ != null
                            ? VehicleIncidentAggregator.epochSecondsToInstant(
                                    occ.getStartTime(), occObs.getPhenomenonTime())
                            : occObs.getPhenomenonTime();
                    if (occStart != null && !occStart.isBefore(hotCoveredFloor)) {
                        iter.remove();
                    }
                }
            }
            if (missingOcrObsIds.isEmpty()) {
                return;
            }
        }

        List<String> safeClauses = new ArrayList<>();
        for (String obsId : missingOcrObsIds) {
            if (obsId != null && obsId.matches("^[A-Za-z0-9_-]{3,64}$")) {
                safeClauses.add("occupancyObsId = '" + obsId + "'");
            }
        }
        if (safeClauses.isEmpty()) {
            return;
        }
        ObsFilter.Builder fb = new ObsFilter.Builder()
                .withDataStreams(ocrStreamToLane.keySet())
                .withCQLFilter(String.join(" OR ", safeClauses));
        Instant effStart = (!hasUnloadedObsId && minOccStart != null) ? minOccStart : start;
        Instant effEnd = (!hasUnloadedObsId && maxOccEnd != null) ? maxOccEnd : end;
        if (effStart != null && effEnd != null) {
            Instant widenedStart = effStart.isBefore(Instant.MIN.plusSeconds(60L)) ? effStart : effStart.minusSeconds(60L);
            Instant widenedEnd = effEnd.isAfter(Instant.MAX.minusSeconds(300L)) ? effEnd : effEnd.plusSeconds(300L);
            fb.withPhenomenonTimeDuring(widenedStart, widenedEnd);
            fb.withResultTimeDuring(widenedStart, widenedEnd);
        }
        try (var stream = obsStore.select(fb.build())) {
            stream.forEach(obs -> {
                if (obs == null || obs.getResult() == null) {
                    return;
                }
                try {
                    VehicleOcrResult ocr = VehicleOcrResult.toVehicleOcrResult(obs.getResult());
                    String occObsId = VehicleIncidentAggregator.nonNull(ocr.getOccupancyObsId()).trim();
                    if (!missingOcrObsIds.contains(occObsId)) {
                        return;
                    }
                    String candNorm = !ocr.getNormalizedValue().isBlank()
                            ? VehicleIncidentAggregator.normalizeVehicleId(ocr.getNormalizedValue())
                            : VehicleIncidentAggregator.normalizeVehicleId(ocr.getValue());
                    OcrMatchSummary summary = VehicleIncidentAggregator.toOcrSummary(ocr, candNorm);
                    OcrMatchSummary prev = ocrByObsId.get(occObsId);
                    if (prev == null || summary.confidence() >= prev.confidence()) {
                        ocrByObsId.put(occObsId, summary);
                    }
                } catch (Exception ignored) {
                }
            });
        } catch (Exception ignored) {
        }
    }
}
