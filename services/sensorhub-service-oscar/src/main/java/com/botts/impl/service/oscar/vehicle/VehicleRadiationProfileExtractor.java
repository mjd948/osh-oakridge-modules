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

import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.ProfileSample;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.VehiclePassRecord;
import net.opengis.swe.v20.DataArray;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import net.opengis.swe.v20.SimpleComponent;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.data.IDataStreamInfo;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.impl.utils.rad.RADHelper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Package-private collaborator for schema-aware radiation profile extraction (fixed gross/pillar/
 * interval/2-component schemas and variable-length RS350 trailing scalar schemas) and bounded
 * parallel profile loading across matched passes.
 */
final class VehicleRadiationProfileExtractor {

    private static final AtomicInteger PROFILE_WORKER_SEQ = new AtomicInteger(1);
    private static final ExecutorService PROFILE_LOAD_EXECUTOR =
            Executors.newFixedThreadPool(VehicleIncidentAggregator.getProfileLoadParallelism(), runnable -> {
                Thread t = new Thread(runnable, "oscar-vehicle-profile-" + PROFILE_WORKER_SEQ.getAndIncrement());
                t.setDaemon(true);
                return t;
            });

    private VehicleRadiationProfileExtractor() {}

    static void populateRadiationProfiles(
            IObsSystemDatabase db,
            IObsStore obsStore,
            List<VehiclePassRecord> results
    ) {
        if (results == null || results.isEmpty()) {
            return;
        }
        Map<String, Map<String, DetectorStreamSpec>> detectorStreamsByLane = new ConcurrentHashMap<>();
        results.sort(Comparator.comparing(VehiclePassRecord::sortInstant)
                .thenComparing(p -> VehicleIncidentAggregator.nonNull(p.laneUid()))
                .thenComparingInt(VehiclePassRecord::occupancyCount));
        int firstProfileIdx = Math.max(0, results.size() - VehicleIncidentAggregator.MAX_PROFILED_PASSES);
        record ProfileTaskSpec(int index, VehiclePassRecord rec, Instant pStart, Instant pEnd) {}
        List<ProfileTaskSpec> tasks = new ArrayList<>();
        for (int i = firstProfileIdx; i < results.size(); i++) {
            VehiclePassRecord rec = results.get(i);
            if (rec.laneUid() == null || rec.laneUid().isBlank()
                    || rec.startTimeIso().isBlank() || rec.endTimeIso().isBlank()) {
                continue;
            }
            Instant pStart;
            Instant pEnd;
            try {
                pStart = Instant.parse(rec.startTimeIso());
                pEnd = Instant.parse(rec.endTimeIso());
            } catch (Exception ignored) {
                continue;
            }
            detectorStreamsByLane.computeIfAbsent(
                    rec.laneUid(), k -> resolveDetectorStreamsForLane(db, k));
            tasks.add(new ProfileTaskSpec(i, rec, pStart, pEnd));
        }
        if (tasks.size() == 1) {
            ProfileTaskSpec task = tasks.get(0);
            List<ProfileSample> profile = loadRadiationProfileSamples(
                    db, obsStore, task.rec().laneUid(), task.pStart(), task.pEnd(),
                    detectorStreamsByLane);
            if (!profile.isEmpty()) {
                results.set(task.index(), VehicleIncidentAggregator.withRadiationProfile(task.rec(), profile));
            }
        } else if (tasks.size() > 1) {
            List<CompletableFuture<List<ProfileSample>>> futures = new ArrayList<>(tasks.size());
            for (ProfileTaskSpec task : tasks) {
                futures.add(CompletableFuture.supplyAsync(
                        () -> loadRadiationProfileSamples(
                                db, obsStore, task.rec().laneUid(), task.pStart(), task.pEnd(),
                                detectorStreamsByLane),
                        PROFILE_LOAD_EXECUTOR));
            }
            for (int t = 0; t < tasks.size(); t++) {
                try {
                    List<ProfileSample> profile = futures.get(t).get(15, TimeUnit.SECONDS);
                    if (profile != null && !profile.isEmpty()) {
                        ProfileTaskSpec task = tasks.get(t);
                        results.set(task.index(), VehicleIncidentAggregator.withRadiationProfile(task.rec(), profile));
                    }
                } catch (Exception ignored) {
                }
            }
        }
    }

    record DetectorStreamSpec(
            BigId streamId,
            int fixedGammaAtomIdx,
            int fixedNeutronAtomIdx,
            int[] fallbackGammaPillarIdxs,
            int[] fallbackGammaIntervalIdxs,
            int[] fallbackNeutronPillarIdxs,
            int trailingGammaOffsetFromEnd,
            int trailingNeutronOffsetFromEnd
    ) {
        int extractGamma(DataBlock block) {
            if (block == null) {
                return 0;
            }
            int atomCount = block.getAtomCount();
            if (fixedGammaAtomIdx >= 0 && fixedGammaAtomIdx < atomCount) {
                int gross = safeNonNegativeCount(block, fixedGammaAtomIdx);
                if (gross > 0) {
                    return gross;
                }
                if (fallbackGammaPillarIdxs.length > 0) {
                    int pillarSum = sumAtoms(block, fallbackGammaPillarIdxs, atomCount);
                    if (pillarSum > 0) {
                        return pillarSum;
                    }
                }
                if (fallbackGammaIntervalIdxs.length > 0) {
                    return sumAtoms(block, fallbackGammaIntervalIdxs, atomCount);
                }
                return 0;
            }
            if (trailingGammaOffsetFromEnd > 0 && atomCount > trailingGammaOffsetFromEnd) {
                return safeNonNegativeCount(block, atomCount - trailingGammaOffsetFromEnd);
            }
            return 0;
        }

        int extractNeutron(DataBlock block) {
            if (block == null) {
                return 0;
            }
            int atomCount = block.getAtomCount();
            if (fixedNeutronAtomIdx >= 0 && fixedNeutronAtomIdx < atomCount) {
                int gross = safeNonNegativeCount(block, fixedNeutronAtomIdx);
                if (gross > 0 || fallbackNeutronPillarIdxs.length == 0) {
                    return gross;
                }
                return sumAtoms(block, fallbackNeutronPillarIdxs, atomCount);
            }
            if (trailingNeutronOffsetFromEnd > 0 && atomCount > trailingNeutronOffsetFromEnd) {
                return safeNonNegativeCount(block, atomCount - trailingNeutronOffsetFromEnd);
            }
            return 0;
        }
    }

    static int safeNonNegativeCount(DataBlock block, int atomIdx) {
        try {
            double v = block.getDoubleValue(atomIdx);
            if (Double.isFinite(v) && v >= 0.0 && v < 100_000_000.0) {
                return (int) Math.round(v);
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    static int sumAtoms(DataBlock block, int[] indices, int atomCount) {
        int sum = 0;
        for (int idx : indices) {
            if (idx >= 0 && idx < atomCount) {
                sum += safeNonNegativeCount(block, idx);
            }
        }
        return sum;
    }

    static List<ProfileSample> loadRadiationProfileSamples(
            IObsSystemDatabase db,
            IObsStore obsStore,
            String laneUid,
            Instant startInst,
            Instant endInst,
            Map<String, Map<String, DetectorStreamSpec>> detectorStreamsByLane
    ) {
        Instant qStart = startInst.minusMillis(1_000L);
        Instant qEnd = endInst.plusMillis(2_000L);
        if (qEnd.toEpochMilli() - qStart.toEpochMilli() > 600_000L) {
            qEnd = qStart.plusSeconds(600L);
        }
        Instant rEnd = qEnd.isAfter(Instant.MAX.minusSeconds(60L)) ? qEnd : qEnd.plusSeconds(60L);
        Map<String, DetectorStreamSpec> specsByDsKey = detectorStreamsByLane.computeIfAbsent(
                laneUid, k -> resolveDetectorStreamsForLane(db, k));
        if (specsByDsKey.isEmpty()) {
            return List.of();
        }

        Set<BigId> streamIds = new LinkedHashSet<>(specsByDsKey.size());
        for (DetectorStreamSpec spec : specsByDsKey.values()) {
            streamIds.add(spec.streamId());
        }

        Map<Long, int[]> countsByBucketMs = new LinkedHashMap<>();
        int combinedLimit = VehicleIncidentAggregator.MAX_PROFILE_SAMPLES_PER_PASS * Math.max(1, streamIds.size());
        try (var obsStream = obsStore.select(new ObsFilter.Builder()
                .withDataStreams(streamIds)
                .withPhenomenonTimeDuring(qStart, qEnd)
                .withResultTimeDuring(qStart, rEnd)
                .withLimit(combinedLimit)
                .build())) {
            obsStream.forEach(obs -> {
                if (obs == null || obs.getPhenomenonTime() == null || obs.getResult() == null) {
                    return;
                }
                DetectorStreamSpec spec = specsByDsKey.get(
                        VehicleIncidentAggregator.bigIdLookupKey(obs.getDataStreamID()));
                if (spec == null) {
                    return;
                }
                long ts = obs.getPhenomenonTime().toEpochMilli();
                int[] bucket = countsByBucketMs.computeIfAbsent(ts, k -> new int[]{0, 0});
                int g = spec.extractGamma(obs.getResult());
                if (g > bucket[0]) {
                    bucket[0] = g;
                }
                int n = spec.extractNeutron(obs.getResult());
                if (n > bucket[1]) {
                    bucket[1] = n;
                }
            });
        } catch (Exception ignored) {
        }

        if (countsByBucketMs.isEmpty()) {
            return List.of();
        }
        List<Long> sortedTs = new ArrayList<>(countsByBucketMs.keySet());
        Collections.sort(sortedTs);
        long baseMs = startInst.toEpochMilli();
        List<ProfileSample> samples = new ArrayList<>(
                Math.min(sortedTs.size(), VehicleIncidentAggregator.MAX_PROFILE_SAMPLES_PER_PASS));
        for (int i = 0; i < sortedTs.size()
                && samples.size() < VehicleIncidentAggregator.MAX_PROFILE_SAMPLES_PER_PASS; i++) {
            long ts = sortedTs.get(i);
            int[] pair = countsByBucketMs.get(ts);
            double offsetSec = Math.round(((ts - baseMs) / 1000.0) * 1000.0) / 1000.0;
            samples.add(new ProfileSample(ts, offsetSec, pair[0], pair[1]));
        }
        return List.copyOf(samples);
    }

    static Map<String, DetectorStreamSpec> resolveDetectorStreamsForLane(
            IObsSystemDatabase db,
            String laneUid
    ) {
        if (db == null || db.getDataStreamStore() == null || laneUid == null || laneUid.isBlank()) {
            return Map.of();
        }
        Map<String, DetectorStreamSpec> out = new LinkedHashMap<>();
        try (var stream = db.getDataStreamStore().selectEntries(new DataStreamFilter.Builder()
                .withSystems().withUniqueIDs(laneUid).includeMembers(true).done()
                .withObservedProperties(RADHelper.DEF_GAMMA, RADHelper.DEF_NEUTRON)
                .build())) {
            stream.forEach(entry -> {
                if (entry == null || entry.getKey() == null || entry.getKey().getInternalID() == null) {
                    return;
                }
                BigId dsId = entry.getKey().getInternalID();
                DetectorStreamSpec spec = inspectDetectorStream(dsId, entry.getValue());
                if (spec != null) {
                    out.put(VehicleIncidentAggregator.bigIdLookupKey(dsId), spec);
                }
            });
        } catch (Exception ignored) {
        }
        return Map.copyOf(out);
    }

    static DetectorStreamSpec inspectDetectorStream(BigId streamId, IDataStreamInfo info) {
        if (streamId == null || info == null) {
            return null;
        }
        String outputName = VehicleIncidentAggregator.nonNull(info.getOutputName()).trim().toLowerCase(Locale.ROOT);
        if (outputName.contains("background")
                || outputName.contains("n42")
                || outputName.contains("setup")
                || outputName.contains("occupancy")
                || outputName.contains("alarm")
                || outputName.contains("tamper")) {
            return null;
        }
        DataComponent struct = info.getRecordStructure();
        if (struct == null || struct.getComponentCount() <= 1) {
            return null;
        }
        String structDef = VehicleIncidentAggregator.nonNull(struct.getDefinition()).trim();
        if (structDef.toLowerCase(Locale.ROOT).contains("background")
                || structDef.toLowerCase(Locale.ROOT).contains("n42")
                || structDef.toLowerCase(Locale.ROOT).contains("setup")) {
            return null;
        }

        int count = struct.getComponentCount();
        boolean hasVariableArray = false;
        for (int i = 0; i < count; i++) {
            DataComponent child = struct.getComponent(i);
            if (child instanceof DataArray || !(child instanceof SimpleComponent)) {
                hasVariableArray = true;
                break;
            }
        }

        if (!hasVariableArray) {
            int fixedGammaIdx = -1;
            int fixedNeutronIdx = -1;
            List<Integer> gammaPillars = new ArrayList<>(4);
            List<Integer> gammaIntervals = new ArrayList<>(4);
            List<Integer> neutronPillars = new ArrayList<>(4);

            for (int i = 0; i < count; i++) {
                DataComponent child = struct.getComponent(i);
                if (child == null) {
                    continue;
                }
                String def = VehicleIncidentAggregator.nonNull(child.getDefinition()).trim();
                String name = VehicleIncidentAggregator.nonNull(child.getName()).trim().toLowerCase(Locale.ROOT);
                if (RADHelper.DEF_GAMMA.equals(def) || "gammagrosscount".equals(name)) {
                    fixedGammaIdx = i;
                } else if (RADHelper.DEF_NEUTRON.equals(def) || "neutrongrosscount".equals(name)) {
                    fixedNeutronIdx = i;
                } else if (name.startsWith("gammacountperinterval")) {
                    gammaIntervals.add(i);
                } else if (name.startsWith("gammacount") && name.length() <= "gammacount4".length()) {
                    gammaPillars.add(i);
                } else if (name.startsWith("neutroncount") && name.length() <= "neutroncount4".length()) {
                    neutronPillars.add(i);
                }
            }

            if (fixedGammaIdx < 0 && fixedNeutronIdx < 0 && count == 2) {
                if (outputName.contains("gamma") || RADHelper.DEF_GAMMA.equals(structDef)) {
                    fixedGammaIdx = 1;
                } else if (outputName.contains("neutron") || RADHelper.DEF_NEUTRON.equals(structDef)) {
                    fixedNeutronIdx = 1;
                }
            }
            if (fixedGammaIdx < 0 && fixedNeutronIdx < 0) {
                return null;
            }
            return new DetectorStreamSpec(
                    streamId,
                    fixedGammaIdx,
                    fixedNeutronIdx,
                    gammaPillars.stream().mapToInt(Integer::intValue).toArray(),
                    gammaIntervals.stream().mapToInt(Integer::intValue).toArray(),
                    neutronPillars.stream().mapToInt(Integer::intValue).toArray(),
                    -1,
                    -1
            );
        }

        // Variable-length DataRecord with trailing scalar summary fields (e.g., RS350 ForegroundOutput)
        int trailingGammaOffset = -1;
        int trailingNeutronOffset = -1;
        for (int i = count - 1; i >= 0; i--) {
            DataComponent child = struct.getComponent(i);
            if (!(child instanceof SimpleComponent) || child instanceof DataArray) {
                break;
            }
            int offsetFromEnd = count - i;
            String def = VehicleIncidentAggregator.nonNull(child.getDefinition()).trim();
            String name = VehicleIncidentAggregator.nonNull(child.getName()).trim().toLowerCase(Locale.ROOT);
            if (RADHelper.DEF_GAMMA.equals(def) || "gammagrosscount".equals(name)) {
                trailingGammaOffset = offsetFromEnd;
            } else if (RADHelper.DEF_NEUTRON.equals(def) || "neutrongrosscount".equals(name)) {
                trailingNeutronOffset = offsetFromEnd;
            }
        }
        if (trailingGammaOffset < 0 && trailingNeutronOffset < 0) {
            return null;
        }
        return new DetectorStreamSpec(
                streamId,
                -1,
                -1,
                new int[0],
                new int[0],
                new int[0],
                trailingGammaOffset,
                trailingNeutronOffset
        );
    }
}
