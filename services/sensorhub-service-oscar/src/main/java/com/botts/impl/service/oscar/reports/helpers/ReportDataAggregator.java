/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2025 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar.reports.helpers;

import com.botts.impl.service.oscar.AdjudicationCodeConfig;
import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator;
import com.botts.impl.system.lane.LaneSystem;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;
import net.opengis.swe.v20.DataArray;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import net.opengis.swe.v20.ScalarComponent;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.command.ICommandStreamInfo;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.common.IdEncoder;
import org.sensorhub.api.data.IDataStreamInfo;
import org.sensorhub.api.data.IObsData;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.command.CommandStreamFilter;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.obs.DataStreamKey;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.datastore.system.SystemFilter;
import org.sensorhub.api.feature.FeatureId;
import org.sensorhub.api.module.IModule;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.IsotopeAnalysis;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.sensorhub.impl.utils.rad.model.WebIdAnalysis;

import java.io.IOException;
import java.io.UncheckedIOException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Summary-counter and single-pass datastore aggregation engine for OSCAR reports.
 * Uses server-side CQL summary-counter pushdown on CQL-capable stores (PostGIS / tiered archive)
 * with single-pass Java fallback on non-CQL stores (H2 / in-memory), while resolving datastreams
 * once per report to preserve exact observation, fault, tamper, EML, isotope, and adjudication counts.
 */
public final class ReportDataAggregator {

    public static final int MAX_PDF_DETAIL_ROWS = 10_000;
    private static final Instant MAX_SAFE_OBS_INSTANT = Instant.parse("2999-12-31T23:59:59Z");
    private static final long PHENOMENON_LOOKBACK_PAD_SECONDS = 86_400L;
    private static final long PHENOMENON_LOOKAHEAD_PAD_SECONDS = 3_600L;
    private static final long SECONDARY_ARTIFACT_LOOKAHEAD_SECONDS = 86_400L * 30L;
    private static final int WEBID_BATCH_CHUNK_SIZE = 512;
    private static final String DEF_N42_REPORT = RADHelper.getRadUri("N42Report");
    private static final String DEF_WEBID_ANALYSIS = RADHelper.getRadUri("WebIDAnalysis");

    private static final String ADJUDICATED_OCCUPANCY_CQL = "adjudicatedIdsCount > 0";
    private static final String EML_NON_THREAT_ALARM_CQL =
            "(" + Utils.anyOccupancyAlarmCQL + ") AND " + ADJUDICATED_OCCUPANCY_CQL
                    + " AND adjudicatedIds = '" + Adjudication.EML_NON_THREAT_MARKER + "'";
    private static final String[] ALL_REPORT_OBSERVED_PROPERTIES = {
            RADHelper.DEF_OCCUPANCY,
            RADHelper.DEF_EML_ANALYSIS,
            RADHelper.DEF_TAMPER,
            RADHelper.DEF_GAMMA,
            RADHelper.DEF_NEUTRON,
            RADHelper.DEF_ALARM,
            RADHelper.DEF_EXTENDED_OCCUPANCY_FAULT,
            RADHelper.DEF_EXTENDED_OCCUPANCY_ALARM_STATE
    };

    public static final DateTimeFormatter UTC_DATE_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    public static final DateTimeFormatter UTC_DATETIME_SHORT_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);

    public static final Map<String, String> STANDARD_ISOTOPES;

    static {
        Map<String, String> map = new LinkedHashMap<>();
        // Special Nuclear Material & Actinides
        map.put("Np", "Neptunium");
        map.put("Pu", "Plutonium");
        map.put("U-233", "Uranium233");
        map.put("U-235", "Uranium235");
        map.put("U-238", "Uranium238");
        map.put("Am", "Americium");
        map.put("Cf", "Californium");
        // Industrial
        map.put("Ba", "Barium");
        map.put("Bi", "Bismuth");
        map.put("Co-57", "Cobalt57");
        map.put("Co-60", "Cobalt60");
        map.put("Cs-134", "Cesium134");
        map.put("Cs-137", "Cesium137");
        map.put("Eu", "Europium");
        map.put("Ir", "Iridium");
        map.put("Mn", "Manganese");
        map.put("Na", "Sodium");
        map.put("Se", "Selenium");
        map.put("Sr", "Strontium");
        // Medical
        map.put("F", "Fluorine");
        map.put("Ga", "Gallium");
        map.put("I-123", "Iodine123");
        map.put("I-131", "Iodine131");
        map.put("In", "Indium");
        map.put("Pd", "Palladium");
        map.put("Tc", "Technetium");
        map.put("Xe", "Xenon");
        // NORM & Unknown
        map.put("K", "Potassium");
        map.put("Ra", "Radium");
        map.put("Th", "Thorium");
        map.put("Unk", "Unknown");
        STANDARD_ISOTOPES = Collections.unmodifiableMap(map);
    }

    public record DispositionCodeSpec(int code, String label, String group) {}

    private static final List<DispositionCodeSpec> BUILTIN_DISPOSITION_CODES = List.of(
            new DispositionCodeSpec(0, "", "Other"),
            new DispositionCodeSpec(1, "Code 1: Contraband Found", "Real Alarm"),
            new DispositionCodeSpec(2, "Code 2: Other", "Real Alarm"),
            new DispositionCodeSpec(3, "Code 3: Medical Isotope Found", "Innocent Alarm"),
            new DispositionCodeSpec(4, "Code 4: NORM Found", "Innocent Alarm"),
            new DispositionCodeSpec(5, "Code 5: Declared Shipment of Radioactive Material", "Innocent Alarm"),
            new DispositionCodeSpec(6, "Code 6: Physical Inspection Negative", "False Alarm"),
            new DispositionCodeSpec(7, "Code 7: RIID/ASP Indicates Background Only", "False Alarm"),
            new DispositionCodeSpec(8, "Code 8: Other", "False Alarm"),
            new DispositionCodeSpec(9, "Code 9: Authorized Test, Maintenance, or Training Activity", "Test/Maintenance"),
            new DispositionCodeSpec(10, "Code 10: Unauthorized Activity", "Tamper/Fault"),
            new DispositionCodeSpec(11, "Code 11: Other", "Other")
    );

    public static final class ObservationMetrics {
        public long gammaAlarm;
        public long neutronAlarm;
        public long gammaNeutronAlarm;
        public long emlSuppressed;
        public long totalOccupancies;
        public long tamper;
        public long gammaHighFault;
        public long gammaLowFault;
        public long neutronHighFault;
        public long extendedOccupancyFault;

        public long totalAlarms() {
            return gammaAlarm + neutronAlarm + gammaNeutronAlarm;
        }

        public long totalFaultsAndTamper() {
            return tamper + gammaHighFault + gammaLowFault + neutronHighFault + extendedOccupancyFault;
        }

        public double alarmOccupancyRatePct() {
            return Utils.calculateAlarmingOccRatePct(totalAlarms(), totalOccupancies);
        }

        public double emlAlarmRatePct() {
            return Utils.calcEMLAlarmRatePct(emlSuppressed, totalAlarms());
        }

        public void add(ObservationMetrics other) {
            if (other == null) {
                return;
            }
            this.gammaAlarm += other.gammaAlarm;
            this.neutronAlarm += other.neutronAlarm;
            this.gammaNeutronAlarm += other.gammaNeutronAlarm;
            this.emlSuppressed += other.emlSuppressed;
            this.totalOccupancies += other.totalOccupancies;
            this.tamper += other.tamper;
            this.gammaHighFault += other.gammaHighFault;
            this.gammaLowFault += other.gammaLowFault;
            this.neutronHighFault += other.neutronHighFault;
            this.extendedOccupancyFault += other.extendedOccupancyFault;
        }
    }

    public record AdjudicationDetailRecord(
            String laneUid,
            int sequenceNumber,
            String timeUtcIso,
            String timeUtcDisplay,
            String username,
            int adjudicationCode,
            String dispositionLabel,
            String dispositionGroup,
            List<String> isotopes,
            String secondaryInspectionStatus,
            String vehicleId,
            String occupancyObsId,
            String operatorFeedback,
            String formattedSummary,
            String emlDecision,
            String emlSourceType,
            Double emlNormProbPct,
            Double emlNonEmittingProbPct,
            Double emlThreatProbPct,
            Integer emlVehicleClass,
            Double emlVehicleLengthMeters,
            List<String> filePaths,
            String submissionMode,
            String bulkBatchId,
            Integer bulkBatchSize,
            Double dwellSec
    ) {
        public AdjudicationDetailRecord(
                String laneUid,
                int sequenceNumber,
                String timeUtcIso,
                String timeUtcDisplay,
                String username,
                int adjudicationCode,
                String dispositionLabel,
                String dispositionGroup,
                List<String> isotopes,
                String secondaryInspectionStatus,
                String vehicleId,
                String occupancyObsId,
                String operatorFeedback,
                String formattedSummary,
                String emlDecision,
                String emlSourceType,
                Double emlNormProbPct,
                Double emlNonEmittingProbPct,
                Double emlThreatProbPct,
                Integer emlVehicleClass,
                Double emlVehicleLengthMeters,
                List<String> filePaths
        ) {
            this(
                    laneUid, sequenceNumber, timeUtcIso, timeUtcDisplay, username,
                    adjudicationCode, dispositionLabel, dispositionGroup, isotopes,
                    secondaryInspectionStatus, vehicleId, occupancyObsId, operatorFeedback,
                    formattedSummary, emlDecision, emlSourceType, emlNormProbPct,
                    emlNonEmittingProbPct, emlThreatProbPct, emlVehicleClass,
                    emlVehicleLengthMeters, filePaths, "", "", null, null
            );
        }
    }

    public record AdjudicationLaneSummary(
            String laneUid,
            long totalRecords,
            List<DispositionCodeSpec> dispositionSpecs,
            Map<Integer, Long> countsByCode,
            Map<String, Long> isotopeCountsBySymbol,
            List<Map<String, String>> detailRows,
            List<AdjudicationDetailRecord> structuredRecords,
            long secondaryCompletedCount,
            long spectroscopicSecondaryCount,
            boolean detailRowsTruncated,
            long omittedDetailRowCount
    ) {
        public AdjudicationLaneSummary(
                String laneUid,
                long totalRecords,
                List<DispositionCodeSpec> dispositionSpecs,
                Map<Integer, Long> countsByCode,
                Map<String, Long> isotopeCountsBySymbol,
                List<Map<String, String>> detailRows,
                List<AdjudicationDetailRecord> structuredRecords
        ) {
            this(
                    laneUid,
                    totalRecords,
                    dispositionSpecs,
                    countsByCode,
                    isotopeCountsBySymbol,
                    detailRows,
                    structuredRecords,
                    countSecondaryCompleted(structuredRecords),
                    countSpectroscopicSecondary(structuredRecords),
                    false,
                    0L
            );
        }

        private static long countSecondaryCompleted(List<AdjudicationDetailRecord> records) {
            if (records == null || records.isEmpty()) {
                return 0L;
            }
            long count = 0L;
            for (AdjudicationDetailRecord rec : records) {
                if (rec != null && "COMPLETED".equalsIgnoreCase(rec.secondaryInspectionStatus())) {
                    count++;
                }
            }
            return count;
        }

        private static long countSpectroscopicSecondary(List<AdjudicationDetailRecord> records) {
            if (records == null || records.isEmpty()) {
                return 0L;
            }
            long count = 0L;
            for (AdjudicationDetailRecord rec : records) {
                if (isSpectroscopicSecondaryRecord(rec)) {
                    count++;
                }
            }
            return count;
        }
    }

    private record OccupancyIndices(int gammaIdx, int neutronIdx, int adjCountIdx) {}

    private ReportDataAggregator() {}

    public static List<String> resolveTargetLaneUIDs(OSCARServiceModule module, String laneUIDs) {
        String[] parsed = Utils.parseLaneUIDs(laneUIDs);
        if (parsed.length > 0) {
            return List.of(parsed);
        }
        Set<String> discovered = new LinkedHashSet<>();
        if (module != null && module.getParentHub() != null && module.getParentHub().getModuleRegistry() != null) {
            for (IModule<?> mod : module.getParentHub().getModuleRegistry().getLoadedModules()) {
                if (mod instanceof LaneSystem lane && lane.getUniqueIdentifier() != null && !lane.getUniqueIdentifier().isBlank()) {
                    discovered.add(lane.getUniqueIdentifier().trim());
                }
            }
        }
        // Also discover stopped, offline, or historically decommissioned lanes persisted in the
        // federated database so "All Lanes" LANE, ADJUDICATION, ADJUDICATION_DETAILS, and UpSet
        // reports never silently drop historical lane data when modules are stopped or retired.
        IObsSystemDatabase db = getDatabase(module);
        if (db != null) {
            Set<String> historicalLanes = new LinkedHashSet<>();
            Map<BigId, String> rootCache = new HashMap<>();
            if (db.getDataStreamStore() != null) {
                DataStreamFilter laneDsFilter = new DataStreamFilter.Builder()
                        .withObservedProperties(ALL_REPORT_OBSERVED_PROPERTIES)
                        .withCurrentVersion()
                        .build();
                try (var dsStream = db.getDataStreamStore().select(laneDsFilter)) {
                    dsStream.forEach(ds -> {
                        if (ds == null) {
                            return;
                        }
                        String rootUid = resolveTopLevelSystemUid(db, ds.getSystemID(), rootCache);
                        if (rootUid != null && !discovered.contains(rootUid)) {
                            historicalLanes.add(rootUid);
                        }
                    });
                } catch (RuntimeException ignored) {
                    // Preserve active module discovery on partial mock databases
                }
            }
            if (db.getCommandStreamStore() != null) {
                CommandStreamFilter adjCsFilter = new CommandStreamFilter.Builder()
                        .withControlInputNames("adjudicationControl")
                        .withCurrentVersion()
                        .build();
                try (var csStream = db.getCommandStreamStore().select(adjCsFilter)) {
                    csStream.forEach(cs -> {
                        if (cs == null) {
                            return;
                        }
                        String rootUid = resolveTopLevelSystemUid(db, cs.getSystemID(), rootCache);
                        if (rootUid != null && !discovered.contains(rootUid)) {
                            historicalLanes.add(rootUid);
                        }
                    });
                } catch (RuntimeException ignored) {
                    // Preserve active module discovery on partial mock databases
                }
            }
            if (!historicalLanes.isEmpty()) {
                List<String> sortedHistorical = new ArrayList<>(historicalLanes);
                Collections.sort(sortedHistorical);
                discovered.addAll(sortedHistorical);
            }
        }
        return new ArrayList<>(discovered);
    }

    private static String resolveTopLevelSystemUid(
            IObsSystemDatabase db,
            FeatureId sysId,
            Map<BigId, String> rootCache
    ) {
        if (sysId == null) {
            return null;
        }
        BigId internalId = sysId.getInternalID();
        if (internalId == null || BigId.NONE.equals(internalId) || db == null || db.getSystemDescStore() == null) {
            String direct = sysId.getUniqueID();
            return (direct != null && !direct.isBlank()) ? direct.trim() : null;
        }
        if (rootCache.containsKey(internalId)) {
            return rootCache.get(internalId);
        }
        List<BigId> visited = new ArrayList<>(4);
        BigId cur = internalId;
        BigId rootId = internalId;
        for (int depth = 0; depth < 8 && cur != null && !BigId.NONE.equals(cur); depth++) {
            if (rootCache.containsKey(cur)) {
                String cached = rootCache.get(cur);
                for (BigId v : visited) {
                    rootCache.put(v, cached);
                }
                return cached;
            }
            visited.add(cur);
            rootId = cur;
            BigId parent = db.getSystemDescStore().getParent(cur);
            if (parent == null || parent.equals(cur) || BigId.NONE.equals(parent)) {
                break;
            }
            cur = parent;
        }
        String rootUid = resolveSystemUidByInternalId(db, rootId);
        if ((rootUid == null || rootUid.isBlank()) && sysId.getUniqueID() != null && !sysId.getUniqueID().isBlank()) {
            rootUid = sysId.getUniqueID().trim();
        }
        if (rootUid != null) {
            rootUid = rootUid.trim();
        }
        for (BigId v : visited) {
            rootCache.put(v, rootUid);
        }
        return rootUid;
    }

    /**
     * Resolves human-readable lane labels alongside UIDs while always preserving the full UID text.
     */
    public static Map<String, String> resolveLaneDisplayLabels(OSCARServiceModule module, Iterable<String> laneUIDs, boolean multiline) {
        Map<String, String> uidToName = new HashMap<>();
        if (module != null && module.getParentHub() != null && module.getParentHub().getModuleRegistry() != null) {
            for (IModule<?> mod : module.getParentHub().getModuleRegistry().getLoadedModules()) {
                if (mod instanceof LaneSystem lane && lane.getUniqueIdentifier() != null) {
                    String name = lane.getName();
                    if (name != null && !name.isBlank()) {
                        uidToName.put(lane.getUniqueIdentifier().trim(), name.trim());
                    }
                }
            }
        }
        if (laneUIDs != null) {
            Set<String> missingUids = new LinkedHashSet<>();
            for (String uid : laneUIDs) {
                if (uid != null && !uid.isBlank() && !uidToName.containsKey(uid.trim())) {
                    missingUids.add(uid.trim());
                }
            }
            IObsSystemDatabase db = missingUids.isEmpty() ? null : getDatabase(module);
            if (db != null && db.getSystemDescStore() != null) {
                try (var sysStream = db.getSystemDescStore().select(
                        new SystemFilter.Builder().withUniqueIDs(missingUids).withCurrentVersion().build())) {
                    sysStream.forEach(sys -> {
                        if (sys != null && sys.getUniqueIdentifier() != null
                                && sys.getName() != null && !sys.getName().isBlank()) {
                            uidToName.putIfAbsent(sys.getUniqueIdentifier().trim(), sys.getName().trim());
                        }
                    });
                } catch (RuntimeException ignored) {
                    // Best-effort friendly label enrichment for stopped/historical lanes
                }
            }
        }

        Map<String, String> labels = new LinkedHashMap<>();
        if (laneUIDs != null) {
            for (String uid : laneUIDs) {
                if (uid == null || uid.isBlank()) {
                    continue;
                }
                String trimmed = uid.trim();
                String friendly = uidToName.get(trimmed);
                if (friendly != null && !friendly.equalsIgnoreCase(trimmed)) {
                    labels.put(trimmed, multiline ? (friendly + "\n" + trimmed) : (friendly + " (" + trimmed + ")"));
                } else {
                    labels.put(trimmed, trimmed);
                }
            }
        }
        return labels;
    }

    public static String buildBannerScopeSummary(OSCARServiceModule module, String laneUIDs) {
        String[] scoped = Utils.parseLaneUIDs(laneUIDs);
        if (scoped.length == 0) {
            List<String> allConfigured = resolveTargetLaneUIDs(module, null);
            if (allConfigured.isEmpty()) {
                return "Scope: All Site Lanes";
            }
            return "Scope: All Configured Site Lanes (" + allConfigured.size()
                    + (allConfigured.size() == 1 ? " lane)" : " lanes)");
        }
        Map<String, String> labels = resolveLaneDisplayLabels(module, List.of(scoped), false);
        List<String> items = new ArrayList<>(labels.values());
        if (items.size() <= 4) {
            return "Lanes: " + String.join(", ", items);
        }
        List<String> head = items.subList(0, 4);
        return "Lanes (" + items.size() + " selected): " + String.join(", ", head)
                + " (+" + (items.size() - 4) + " additional lanes)";
    }

    /**
     * Site/scope metrics aggregation (used by RDS Site Report).
     * Resolves all scoped datastreams in one query and pushes exact summary-counter
     * predicates to PostGIS / tiered archive stores, falling back to single-pass Java
     * streaming on stores that do not evaluate CQL in {@code countMatchingEntries}.
     */
    public static ObservationMetrics aggregateScopeMetrics(
            OSCARServiceModule module,
            String laneUIDs,
            Instant start,
            Instant end
    ) {
        ObservationMetrics metrics = new ObservationMetrics();
        IObsSystemDatabase db = getDatabase(module);
        if (db == null || db.getObservationStore() == null) {
            return metrics;
        }
        String[] scopedLanes = Utils.parseLaneUIDs(laneUIDs);
        ScopedReportStreams streams = resolveScopedReportStreams(db, scopedLanes);

        // 1. Occupancy total + alarm breakdown (gamma, neutron, gamma+neutron, EML non-threat)
        if (!streams.occStreams().isEmpty()) {
            if (supportsCqlCountPushdown(module, streams.occStreams())) {
                metrics.totalOccupancies = countWithCql(db, streams.occStreams(), start, end, null);
                if (metrics.totalOccupancies > 0L
                        && countWithCql(db, streams.occStreams(), start, end, Utils.anyOccupancyAlarmCQL) > 0L) {
                    metrics.gammaAlarm = countWithCql(db, streams.occStreams(), start, end, Utils.gammaAlarmCQL);
                    metrics.neutronAlarm = countWithCql(db, streams.occStreams(), start, end, Utils.neutronAlarmCQL);
                    metrics.gammaNeutronAlarm = countWithCql(db, streams.occStreams(), start, end, Utils.gammaNeutronAlarmCQL);
                    if (countWithCql(db, streams.occStreams(), start, end, ADJUDICATED_OCCUPANCY_CQL) > 0L) {
                        metrics.emlSuppressed = countWithCql(db, streams.occStreams(), start, end, EML_NON_THREAT_ALARM_CQL);
                    }
                }
            } else {
                metrics.totalOccupancies = countOccupancies(module, db,
                        buildObsFilter(streams.occStreams(), start, end, null));
                if (metrics.totalOccupancies > 0L) {
                    try (Stream<IObsData> stream = db.getObservationStore().select(
                            buildObsFilter(streams.occStreams(), start, end, Utils.anyOccupancyAlarmCQL))) {
                        stream.forEach(obs -> {
                            if (obs == null || obs.getResult() == null) {
                                return;
                            }
                            OccupancyIndices idx = streams.occIndices().getOrDefault(
                                    obs.getDataStreamID(), new OccupancyIndices(5, 6, 9));
                            DataBlock block = obs.getResult();
                            boolean g = safeBoolean(block, idx.gammaIdx());
                            boolean n = safeBoolean(block, idx.neutronIdx());
                            if (g && n) {
                                metrics.gammaNeutronAlarm++;
                            } else if (g) {
                                metrics.gammaAlarm++;
                            } else if (n) {
                                metrics.neutronAlarm++;
                            }
                            if ((g || n) && hasEmlNonThreatMarker(block, idx)) {
                                metrics.emlSuppressed++;
                            }
                        });
                    }
                }
            }
        }

        // 2. Fallback for standalone legacy DEF_EML_ANALYSIS streams only when present and occupancy markers are absent
        if (metrics.emlSuppressed == 0L && !streams.emlStreams().isEmpty()) {
            if (supportsCqlCountPushdown(module, streams.emlStreams())) {
                metrics.emlSuppressed = countWithCql(db, streams.emlStreams(), start, end, Utils.emlSuppressedCQL);
            } else {
                try (Stream<IObsData> stream = db.getObservationStore().select(
                        buildObsFilter(streams.emlStreams(), start, end, Utils.emlSuppressedCQL))) {
                    stream.forEach(obs -> {
                        if (obs == null || obs.getResult() == null) {
                            return;
                        }
                        int rIdx = streams.emlResultIdx().getOrDefault(obs.getDataStreamID(), 0);
                        String res = safeString(obs.getResult(), rIdx);
                        if ("RELEASE".equalsIgnoreCase(res) || "1".equals(res)) {
                            metrics.emlSuppressed++;
                        }
                    });
                }
            }
        }

        // 3. Tamper count with CQL summary-counter pushdown
        if (!streams.tamperStreams().isEmpty()) {
            if (supportsCqlCountPushdown(module, streams.tamperStreams())) {
                metrics.tamper = countWithCql(db, streams.tamperStreams(), start, end, Utils.tamperCQL);
            } else {
                try (Stream<IObsData> stream = db.getObservationStore().select(
                        buildObsFilter(streams.tamperStreams(), start, end, Utils.tamperCQL))) {
                    stream.forEach(obs -> {
                        if (obs == null || obs.getResult() == null) {
                            return;
                        }
                        int tIdx = streams.tamperStatusIdx().getOrDefault(obs.getDataStreamID(), 1);
                        if (safeBoolean(obs.getResult(), tIdx)) {
                            metrics.tamper++;
                        }
                    });
                }
            }
        }

        // 4. Gamma, Neutron & Extended Occupancy faults via summary-counter pushdown
        if (!streams.faultStreams().isEmpty()) {
            if (supportsCqlCountPushdown(module, streams.faultStreams())) {
                if (countWithCql(db, streams.faultStreams(), start, end, Utils.faultCQL) > 0L) {
                    metrics.gammaHighFault = countWithCql(db, streams.faultStreams(), start, end, Utils.gammaHighFaultCQL);
                    metrics.gammaLowFault = countWithCql(db, streams.faultStreams(), start, end, Utils.gammaLowFaultCQL);
                    metrics.neutronHighFault = countWithCql(db, streams.faultStreams(), start, end, Utils.neutronFaultCQL);
                    metrics.extendedOccupancyFault = countWithCql(db, streams.faultStreams(), start, end, Utils.extendedOccupancyFaultCQL);
                }
            } else {
                try (Stream<IObsData> stream = db.getObservationStore().select(
                        buildObsFilter(streams.faultStreams(), start, end, Utils.faultCQL))) {
                    stream.forEach(obs -> {
                        if (obs == null || obs.getResult() == null) {
                            return;
                        }
                        int alarmIdx = streams.faultStateIdx().getOrDefault(obs.getDataStreamID(), 1);
                        String state = safeString(obs.getResult(), alarmIdx);
                        classifyFaultState(state, metrics);
                    });
                }
            }
        }

        return metrics;
    }

    /**
     * Per-lane metrics aggregation across all requested lanes (used by Lane Report).
     * Resolves all target-lane datastreams in one batched {@code DataStreamStore} query
     * and pushes summary-counter counts on CQL-capable stores.
     */
    public static Map<String, ObservationMetrics> aggregateMetricsByLane(
            OSCARServiceModule module,
            List<String> targetLanes,
            Instant start,
            Instant end
    ) {
        Map<String, ObservationMetrics> perLane = new LinkedHashMap<>();
        if (targetLanes == null || targetLanes.isEmpty()) {
            return perLane;
        }
        for (String laneUid : targetLanes) {
            perLane.put(laneUid, new ObservationMetrics());
        }

        IObsSystemDatabase db = getDatabase(module);
        if (db == null || db.getObservationStore() == null || db.getDataStreamStore() == null) {
            return perLane;
        }

        Set<String> targetLaneSet = new LinkedHashSet<>(targetLanes);
        Map<BigId, String> systemToLaneCache = new HashMap<>();

        Map<BigId, String> occStreamToLane = new HashMap<>();
        Map<String, Set<BigId>> occStreamsByLane = new LinkedHashMap<>();
        Map<BigId, OccupancyIndices> occIndices = new HashMap<>();
        Map<BigId, String> emlStreamToLane = new HashMap<>();
        Map<String, Set<BigId>> emlStreamsByLane = new LinkedHashMap<>();
        Map<BigId, Integer> emlResultIdx = new HashMap<>();
        Map<BigId, String> tamperStreamToLane = new HashMap<>();
        Map<String, Set<BigId>> tamperStreamsByLane = new LinkedHashMap<>();
        Map<BigId, Integer> tamperStatusIdx = new HashMap<>();
        Map<BigId, String> faultStreamToLane = new HashMap<>();
        Map<String, Set<BigId>> faultStreamsByLane = new LinkedHashMap<>();
        Map<BigId, Integer> faultStateIdx = new HashMap<>();

        DataStreamFilter batchedDsFilter = buildScopedDataStreamFilter(
                targetLanes.toArray(new String[0]), ALL_REPORT_OBSERVED_PROPERTIES);
        try (var entries = db.getDataStreamStore().selectEntries(batchedDsFilter)) {
            entries.forEach(entry -> {
                BigId dsId = entry.getKey().getInternalID();
                IDataStreamInfo dsInfo = entry.getValue();
                if (dsId == null || dsInfo == null) {
                    return;
                }
                String laneUid = resolveTargetLaneUid(db, dsInfo.getSystemID(), targetLaneSet, systemToLaneCache);
                if (laneUid == null && targetLaneSet.size() == 1) {
                    laneUid = targetLaneSet.iterator().next();
                }
                if (laneUid == null || !perLane.containsKey(laneUid)) {
                    return;
                }
                DataComponent struct = dsInfo.getRecordStructure();
                if (containsDefinition(struct, RADHelper.DEF_OCCUPANCY)) {
                    occStreamToLane.put(dsId, laneUid);
                    occStreamsByLane.computeIfAbsent(laneUid, k -> new LinkedHashSet<>()).add(dsId);
                    occIndices.put(dsId, extractOccupancyIndices(struct));
                }
                if (containsDefinition(struct, RADHelper.DEF_EML_ANALYSIS)) {
                    emlStreamToLane.put(dsId, laneUid);
                    emlStreamsByLane.computeIfAbsent(laneUid, k -> new LinkedHashSet<>()).add(dsId);
                    emlResultIdx.put(dsId, findLeadingScalarIndex(struct, c -> "result".equalsIgnoreCase(c.getName()), 0));
                }
                if (containsDefinition(struct, RADHelper.DEF_TAMPER)) {
                    tamperStreamToLane.put(dsId, laneUid);
                    tamperStreamsByLane.computeIfAbsent(laneUid, k -> new LinkedHashSet<>()).add(dsId);
                    tamperStatusIdx.put(dsId, findLeadingScalarIndex(
                            struct, c -> RADHelper.DEF_TAMPER.equalsIgnoreCase(c.getDefinition()) || "tamperStatus".equalsIgnoreCase(c.getName()), 1));
                }
                if (containsDefinition(struct, RADHelper.DEF_GAMMA)
                        || containsDefinition(struct, RADHelper.DEF_NEUTRON)
                        || containsDefinition(struct, RADHelper.DEF_ALARM)
                        || containsDefinition(struct, RADHelper.DEF_EXTENDED_OCCUPANCY_FAULT)
                        || containsDefinition(struct, RADHelper.DEF_EXTENDED_OCCUPANCY_ALARM_STATE)) {
                    faultStreamToLane.put(dsId, laneUid);
                    faultStreamsByLane.computeIfAbsent(laneUid, k -> new LinkedHashSet<>()).add(dsId);
                    faultStateIdx.put(dsId, extractAlarmStateIndex(struct));
                }
            });
        }

        // 1. Occupancy totals + alarm breakdown per lane
        if (!occStreamToLane.isEmpty()) {
            if (supportsCqlCountPushdown(module, occStreamToLane.keySet())) {
                for (Map.Entry<String, Set<BigId>> laneEntry : occStreamsByLane.entrySet()) {
                    ObservationMetrics m = perLane.get(laneEntry.getKey());
                    if (m != null) {
                        m.totalOccupancies = countWithCql(db, laneEntry.getValue(), start, end, null);
                    }
                }
                if (countWithCql(db, occStreamToLane.keySet(), start, end, Utils.anyOccupancyAlarmCQL) > 0L) {
                    boolean scopeHasAdjudicated =
                            countWithCql(db, occStreamToLane.keySet(), start, end, ADJUDICATED_OCCUPANCY_CQL) > 0L;
                    long scopeEmlSuppressedRemaining = scopeHasAdjudicated
                            ? countWithCql(db, occStreamToLane.keySet(), start, end, EML_NON_THREAT_ALARM_CQL)
                            : 0L;
                    for (Map.Entry<String, Set<BigId>> laneEntry : occStreamsByLane.entrySet()) {
                        ObservationMetrics m = perLane.get(laneEntry.getKey());
                        Set<BigId> laneOccStreams = laneEntry.getValue();
                        if (m == null || m.totalOccupancies == 0L || laneOccStreams.isEmpty()) {
                            continue;
                        }
                        if (countWithCql(db, laneOccStreams, start, end, Utils.anyOccupancyAlarmCQL) > 0L) {
                            m.gammaAlarm = countWithCql(db, laneOccStreams, start, end, Utils.gammaAlarmCQL);
                            m.neutronAlarm = countWithCql(db, laneOccStreams, start, end, Utils.neutronAlarmCQL);
                            m.gammaNeutronAlarm = countWithCql(db, laneOccStreams, start, end, Utils.gammaNeutronAlarmCQL);
                            if (scopeEmlSuppressedRemaining > 0L) {
                                if (occStreamsByLane.size() == 1) {
                                    m.emlSuppressed = scopeEmlSuppressedRemaining;
                                    scopeEmlSuppressedRemaining = 0L;
                                } else if (countWithCql(db, laneOccStreams, start, end, ADJUDICATED_OCCUPANCY_CQL) > 0L) {
                                    m.emlSuppressed = countWithCql(db, laneOccStreams, start, end, EML_NON_THREAT_ALARM_CQL);
                                    scopeEmlSuppressedRemaining = Math.max(0L, scopeEmlSuppressedRemaining - m.emlSuppressed);
                                }
                            }
                        }
                    }
                }
            } else {
                for (Map.Entry<BigId, String> occDs : occStreamToLane.entrySet()) {
                    ObservationMetrics m = perLane.get(occDs.getValue());
                    if (m != null) {
                        m.totalOccupancies += countOccupancies(module, db,
                                buildObsFilter(Set.of(occDs.getKey()), start, end, null));
                    }
                }

                try (Stream<IObsData> stream = db.getObservationStore().select(
                        buildObsFilter(occStreamToLane.keySet(), start, end, Utils.anyOccupancyAlarmCQL))) {
                    stream.forEach(obs -> {
                        if (obs == null || obs.getResult() == null) {
                            return;
                        }
                        String laneUid = occStreamToLane.get(obs.getDataStreamID());
                        ObservationMetrics m = perLane.get(laneUid);
                        if (m == null) {
                            return;
                        }
                        OccupancyIndices idx = occIndices.getOrDefault(obs.getDataStreamID(), new OccupancyIndices(5, 6, 9));
                        DataBlock block = obs.getResult();
                        boolean g = safeBoolean(block, idx.gammaIdx());
                        boolean n = safeBoolean(block, idx.neutronIdx());
                        if (g && n) {
                            m.gammaNeutronAlarm++;
                        } else if (g) {
                            m.gammaAlarm++;
                        } else if (n) {
                            m.neutronAlarm++;
                        }
                        if ((g || n) && hasEmlNonThreatMarker(block, idx)) {
                            m.emlSuppressed++;
                        }
                    });
                }
            }
        }

        // 2. Legacy EML Suppressed fallback across lanes that have standalone DEF_EML_ANALYSIS streams
        if (!emlStreamToLane.isEmpty()) {
            Set<String> lanesAlreadyWithOccEml = new HashSet<>();
            for (Map.Entry<String, ObservationMetrics> e : perLane.entrySet()) {
                if (e.getValue().emlSuppressed > 0L) {
                    lanesAlreadyWithOccEml.add(e.getKey());
                }
            }
            if (supportsCqlCountPushdown(module, emlStreamToLane.keySet())) {
                if (countWithCql(db, emlStreamToLane.keySet(), start, end, Utils.emlSuppressedCQL) > 0L) {
                    for (Map.Entry<String, Set<BigId>> laneEntry : emlStreamsByLane.entrySet()) {
                        String laneUid = laneEntry.getKey();
                        if (lanesAlreadyWithOccEml.contains(laneUid)) {
                            continue;
                        }
                        ObservationMetrics m = perLane.get(laneUid);
                        if (m != null) {
                            m.emlSuppressed = countWithCql(db, laneEntry.getValue(), start, end, Utils.emlSuppressedCQL);
                        }
                    }
                }
            } else {
                Set<BigId> fallbackEmlStreams = new LinkedHashSet<>();
                for (Map.Entry<BigId, String> e : emlStreamToLane.entrySet()) {
                    if (!lanesAlreadyWithOccEml.contains(e.getValue())) {
                        fallbackEmlStreams.add(e.getKey());
                    }
                }
                if (!fallbackEmlStreams.isEmpty()) {
                    try (Stream<IObsData> stream = db.getObservationStore().select(
                            buildObsFilter(fallbackEmlStreams, start, end, Utils.emlSuppressedCQL))) {
                        stream.forEach(obs -> {
                            if (obs == null || obs.getResult() == null) {
                                return;
                            }
                            String laneUid = emlStreamToLane.get(obs.getDataStreamID());
                            if (lanesAlreadyWithOccEml.contains(laneUid)) {
                                return;
                            }
                            ObservationMetrics m = perLane.get(laneUid);
                            if (m != null) {
                                int rIdx = emlResultIdx.getOrDefault(obs.getDataStreamID(), 0);
                                String res = safeString(obs.getResult(), rIdx);
                                if ("RELEASE".equalsIgnoreCase(res) || "1".equals(res)) {
                                    m.emlSuppressed++;
                                }
                            }
                        });
                    }
                }
            }
        }

        // 3. Tamper counts across target lanes
        if (!tamperStreamToLane.isEmpty()) {
            if (supportsCqlCountPushdown(module, tamperStreamToLane.keySet())) {
                if (countWithCql(db, tamperStreamToLane.keySet(), start, end, Utils.tamperCQL) > 0L) {
                    for (Map.Entry<String, Set<BigId>> laneEntry : tamperStreamsByLane.entrySet()) {
                        ObservationMetrics m = perLane.get(laneEntry.getKey());
                        if (m != null) {
                            m.tamper = countWithCql(db, laneEntry.getValue(), start, end, Utils.tamperCQL);
                        }
                    }
                }
            } else {
                try (Stream<IObsData> stream = db.getObservationStore().select(
                        buildObsFilter(tamperStreamToLane.keySet(), start, end, Utils.tamperCQL))) {
                    stream.forEach(obs -> {
                        if (obs == null || obs.getResult() == null) {
                            return;
                        }
                        String laneUid = tamperStreamToLane.get(obs.getDataStreamID());
                        ObservationMetrics m = perLane.get(laneUid);
                        if (m != null) {
                            int tIdx = tamperStatusIdx.getOrDefault(obs.getDataStreamID(), 1);
                            if (safeBoolean(obs.getResult(), tIdx)) {
                                m.tamper++;
                            }
                        }
                    });
                }
            }
        }

        // 4. Fault counts across target lanes
        if (!faultStreamToLane.isEmpty()) {
            if (supportsCqlCountPushdown(module, faultStreamToLane.keySet())) {
                if (countWithCql(db, faultStreamToLane.keySet(), start, end, Utils.faultCQL) > 0L) {
                    for (Map.Entry<String, Set<BigId>> laneEntry : faultStreamsByLane.entrySet()) {
                        ObservationMetrics m = perLane.get(laneEntry.getKey());
                        Set<BigId> laneFaultStreams = laneEntry.getValue();
                        if (m == null || laneFaultStreams.isEmpty()) {
                            continue;
                        }
                        if (countWithCql(db, laneFaultStreams, start, end, Utils.faultCQL) > 0L) {
                            m.gammaHighFault = countWithCql(db, laneFaultStreams, start, end, Utils.gammaHighFaultCQL);
                            m.gammaLowFault = countWithCql(db, laneFaultStreams, start, end, Utils.gammaLowFaultCQL);
                            m.neutronHighFault = countWithCql(db, laneFaultStreams, start, end, Utils.neutronFaultCQL);
                            m.extendedOccupancyFault = countWithCql(db, laneFaultStreams, start, end, Utils.extendedOccupancyFaultCQL);
                        }
                    }
                }
            } else {
                try (Stream<IObsData> stream = db.getObservationStore().select(
                        buildObsFilter(faultStreamToLane.keySet(), start, end, Utils.faultCQL))) {
                    stream.forEach(obs -> {
                        if (obs == null || obs.getResult() == null) {
                            return;
                        }
                        String laneUid = faultStreamToLane.get(obs.getDataStreamID());
                        ObservationMetrics m = perLane.get(laneUid);
                        if (m != null) {
                            int aIdx = faultStateIdx.getOrDefault(obs.getDataStreamID(), 1);
                            String state = safeString(obs.getResult(), aIdx);
                            classifyFaultState(state, m);
                        }
                    });
                }
            }
        }

        return perLane;
    }

    /**
     * Daily UTC calendar-day aggregation for Event Report (ALARMS, ALARMS_OCCUPANCIES, SOH).
     * Resolves scoped datastreams once and uses whole-window summary pre-checks on CQL-capable
     * stores to skip empty alarm/fault/tamper/occupancy scans cleanly.
     */
    public static Map<String, ObservationMetrics> aggregateDailyEventMetrics(
            OSCARServiceModule module,
            String laneUIDs,
            Instant start,
            Instant end,
            EventReportType eventType
    ) {
        Map<LocalDate, ObservationMetrics> byUtcDate = seedUtcDayBuckets(start, end);
        IObsSystemDatabase db = getDatabase(module);
        if (db != null && db.getObservationStore() != null) {
            String[] scopedLanes = Utils.parseLaneUIDs(laneUIDs);
            ScopedReportStreams streams = resolveScopedReportStreams(db, scopedLanes);
            if (eventType == EventReportType.ALARMS || eventType == EventReportType.ALARMS_OCCUPANCIES) {
                boolean includeAllOccupancies = (eventType == EventReportType.ALARMS_OCCUPANCIES);
                Set<BigId> occStreams = streams.occStreams();
                boolean occCqlPushdown = !occStreams.isEmpty() && supportsCqlCountPushdown(module, occStreams);
                long occEmlSuppressedTotal = 0L;

                if (includeAllOccupancies && !occStreams.isEmpty()) {
                    boolean hasAnyOccupancies = !occCqlPushdown
                            || countWithCql(db, occStreams, start, end, null) > 0L;
                    if (hasAnyOccupancies) {
                        long[] occEmlHolder = {0L};
                        try (Stream<IObsData> stream = db.getObservationStore().select(
                                buildObsFilter(occStreams, start, end, null))) {
                            stream.forEach(obs -> {
                                if (obs == null || obs.getResultTime() == null) {
                                    return;
                                }
                                LocalDate day = LocalDate.ofInstant(obs.getResultTime(), ZoneOffset.UTC);
                                ObservationMetrics m = byUtcDate.computeIfAbsent(day, d -> new ObservationMetrics());
                                m.totalOccupancies++;
                                DataBlock block = obs.getResult();
                                if (block == null) {
                                    return;
                                }
                                OccupancyIndices idx = streams.occIndices().getOrDefault(
                                        obs.getDataStreamID(), new OccupancyIndices(5, 6, 9));
                                boolean g = safeBoolean(block, idx.gammaIdx());
                                boolean n = safeBoolean(block, idx.neutronIdx());
                                if (g && n) {
                                    m.gammaNeutronAlarm++;
                                } else if (g) {
                                    m.gammaAlarm++;
                                } else if (n) {
                                    m.neutronAlarm++;
                                }
                                if ((g || n) && hasEmlNonThreatMarker(block, idx)) {
                                    m.emlSuppressed++;
                                    occEmlHolder[0]++;
                                }
                            });
                        }
                        occEmlSuppressedTotal = occEmlHolder[0];
                    }
                } else if (!occStreams.isEmpty()) {
                    boolean hasWindowAlarms = !occCqlPushdown
                            || countWithCql(db, occStreams, start, end, Utils.anyOccupancyAlarmCQL) > 0L;
                    if (hasWindowAlarms) {
                        long[] occEmlHolder = {0L};
                        try (Stream<IObsData> stream = db.getObservationStore().select(
                                buildObsFilter(occStreams, start, end, Utils.anyOccupancyAlarmCQL))) {
                            stream.forEach(obs -> {
                                if (obs == null || obs.getResult() == null || obs.getResultTime() == null) {
                                    return;
                                }
                                LocalDate day = LocalDate.ofInstant(obs.getResultTime(), ZoneOffset.UTC);
                                ObservationMetrics m = byUtcDate.computeIfAbsent(day, d -> new ObservationMetrics());
                                OccupancyIndices idx = streams.occIndices().getOrDefault(
                                        obs.getDataStreamID(), new OccupancyIndices(5, 6, 9));
                                DataBlock block = obs.getResult();
                                boolean g = safeBoolean(block, idx.gammaIdx());
                                boolean n = safeBoolean(block, idx.neutronIdx());
                                if (g && n) {
                                    m.gammaNeutronAlarm++;
                                } else if (g) {
                                    m.gammaAlarm++;
                                } else if (n) {
                                    m.neutronAlarm++;
                                }
                                if ((g || n) && hasEmlNonThreatMarker(block, idx)) {
                                    m.emlSuppressed++;
                                    occEmlHolder[0]++;
                                }
                            });
                        }
                        occEmlSuppressedTotal = occEmlHolder[0];
                    }
                }

                if (occEmlSuppressedTotal == 0L && !streams.emlStreams().isEmpty()) {
                    boolean hasWindowEml = !supportsCqlCountPushdown(module, streams.emlStreams())
                            || countWithCql(db, streams.emlStreams(), start, end, Utils.emlSuppressedCQL) > 0L;
                    if (hasWindowEml) {
                        try (Stream<IObsData> stream = db.getObservationStore().select(
                                buildObsFilter(streams.emlStreams(), start, end, Utils.emlSuppressedCQL))) {
                            stream.forEach(obs -> {
                                if (obs == null || obs.getResult() == null || obs.getResultTime() == null) {
                                    return;
                                }
                                int rIdx = streams.emlResultIdx().getOrDefault(obs.getDataStreamID(), 0);
                                String res = safeString(obs.getResult(), rIdx);
                                if ("RELEASE".equalsIgnoreCase(res) || "1".equals(res)) {
                                    LocalDate day = LocalDate.ofInstant(obs.getResultTime(), ZoneOffset.UTC);
                                    byUtcDate.computeIfAbsent(day, d -> new ObservationMetrics()).emlSuppressed++;
                                }
                            });
                        }
                    }
                }
            } else if (eventType == EventReportType.SOH) {
                if (!streams.faultStreams().isEmpty()) {
                    boolean hasWindowFaults = !supportsCqlCountPushdown(module, streams.faultStreams())
                            || countWithCql(db, streams.faultStreams(), start, end, Utils.faultCQL) > 0L;
                    if (hasWindowFaults) {
                        try (Stream<IObsData> stream = db.getObservationStore().select(
                                buildObsFilter(streams.faultStreams(), start, end, Utils.faultCQL))) {
                            stream.forEach(obs -> {
                                if (obs == null || obs.getResult() == null || obs.getResultTime() == null) {
                                    return;
                                }
                                int aIdx = streams.faultStateIdx().getOrDefault(obs.getDataStreamID(), 1);
                                String state = safeString(obs.getResult(), aIdx);
                                LocalDate day = LocalDate.ofInstant(obs.getResultTime(), ZoneOffset.UTC);
                                classifyFaultState(state, byUtcDate.computeIfAbsent(day, d -> new ObservationMetrics()));
                            });
                        }
                    }
                }

                if (!streams.tamperStreams().isEmpty()) {
                    boolean hasWindowTamper = !supportsCqlCountPushdown(module, streams.tamperStreams())
                            || countWithCql(db, streams.tamperStreams(), start, end, Utils.tamperCQL) > 0L;
                    if (hasWindowTamper) {
                        try (Stream<IObsData> stream = db.getObservationStore().select(
                                buildObsFilter(streams.tamperStreams(), start, end, Utils.tamperCQL))) {
                            stream.forEach(obs -> {
                                if (obs == null || obs.getResult() == null || obs.getResultTime() == null) {
                                    return;
                                }
                                int tIdx = streams.tamperStatusIdx().getOrDefault(obs.getDataStreamID(), 1);
                                if (safeBoolean(obs.getResult(), tIdx)) {
                                    LocalDate day = LocalDate.ofInstant(obs.getResultTime(), ZoneOffset.UTC);
                                    byUtcDate.computeIfAbsent(day, d -> new ObservationMetrics()).tamper++;
                                }
                            });
                        }
                    }
                }
            }
        }

        // Convert to chronological yyyy-MM-dd LinkedHashMap
        List<LocalDate> sortedDays = new ArrayList<>(byUtcDate.keySet());
        Collections.sort(sortedDays);
        Map<String, ObservationMetrics> out = new LinkedHashMap<>(sortedDays.size());
        for (LocalDate d : sortedDays) {
            out.put(d.toString(), byUtcDate.get(d));
        }
        return out;
    }

    @FunctionalInterface
    public interface AdjudicationRecordConsumer {
        void accept(AdjudicationDetailRecord record) throws IOException;
    }

    /**
     * Streams completed adjudications for a single lane directly from {@code CommandStatusStore}
     * via {@link Iterator} at {@code O(1)} heap with zero row cap, invoking {@code consumer}
     * (when non-null) for every parsed record and returning exact {@code O(1)} summary counters.
     */
    public static AdjudicationLaneSummary streamAdjudicationsForLane(
            OSCARServiceModule module,
            String laneUid,
            Instant start,
            Instant end,
            AdjudicationRecordConsumer consumer
    ) throws IOException {
        return streamAdjudicationsInternal(module, laneUid, start, end, consumer, null);
    }

    /**
     * Single-pass {@code O(1)}-heap streaming aggregation of adjudication summary counters plus
     * compact 7-bit UpSet source-category masks (zero row cap, zero {@code detailRows} or
     * {@code structuredRecords} heap buffering).
     */
    public static AdjudicationLaneSummary streamAdjudicationSummaryAndUpSetMasks(
            OSCARServiceModule module,
            String laneUid,
            Instant start,
            Instant end,
            UpSetAdjudicationMasks upSetMasksOut
    ) {
        try {
            return streamAdjudicationsInternal(module, laneUid, start, end, null, upSetMasksOut);
        } catch (IOException e) {
            throw new UncheckedIOException("Unexpected IOException while streaming adjudication masks", e);
        }
    }

    private static AdjudicationLaneSummary streamAdjudicationsInternal(
            OSCARServiceModule module,
            String laneUid,
            Instant start,
            Instant end,
            AdjudicationRecordConsumer consumer,
            UpSetAdjudicationMasks upSetMasksOut
    ) throws IOException {
        Map<Integer, DispositionCodeSpec> specByCode = buildDispositionCodeSpecs(module);
        Map<Integer, Long> countsByCode = new LinkedHashMap<>();
        for (Integer code : specByCode.keySet()) {
            countsByCode.put(code, 0L);
        }

        Map<String, Long> isotopeCounts = new LinkedHashMap<>();
        for (String symbol : STANDARD_ISOTOPES.keySet()) {
            isotopeCounts.put(symbol, 0L);
        }

        long totalRecords = 0L;
        long secondaryCompleted = 0L;
        long spectroscopicSecondary = 0L;
        int seq = 1;

        if (module != null && module.getParentHub() != null && laneUid != null && !laneUid.isBlank()) {
            try (Stream<ICommandStatus> statusStream = Utils.streamCommandStatus(module, laneUid, start, end)) {
                Iterator<ICommandStatus> statusIt = statusStream.iterator();
                while (statusIt.hasNext()) {
                    ICommandStatus entry = statusIt.next();
                    if (entry == null || entry.getResult() == null || entry.getResult().getInlineRecords() == null) {
                        continue;
                    }
                    Iterator<DataBlock> blockIt = entry.getResult().getInlineRecords().iterator();
                    if (!blockIt.hasNext()) {
                        continue;
                    }
                    DataBlock block = blockIt.next();
                    if (block == null) {
                        continue;
                    }

                    AdjudicationDetailRecord parsedRecord = null;
                    try {
                        int index = 0;
                        String username = nonNull(block.getStringValue(index++));
                        String feedback = nonNull(block.getStringValue(index++));
                        int code = block.getIntValue(index++);
                        int isotopeCount = Math.max(0, block.getIntValue(index++));

                        List<String> recordIsotopes = new ArrayList<>(isotopeCount);
                        for (int i = 0; i < isotopeCount; i++) {
                            String iso = nonNull(block.getStringValue(index++));
                            if (!iso.isBlank()) {
                                recordIsotopes.add(iso);
                            }
                        }

                        String secondaryStatus = nonNull(block.getStringValue(index++));
                        int fileCount = Math.max(0, block.getIntValue(index++));
                        List<String> filePaths = new ArrayList<>(fileCount);
                        boolean hasSpecFile = false;
                        for (int i = 0; i < fileCount; i++) {
                            String fp = nonNull(block.getStringValue(index++));
                            if (!fp.isBlank()) {
                                filePaths.add(fp);
                                if (!hasSpecFile && isSpectroscopicFilePath(fp)) {
                                    hasSpecFile = true;
                                }
                            }
                        }

                        String occupancyObsId = nonNull(block.getStringValue(index++));
                        String vehicleId = nonNull(block.getStringValue(index));

                        totalRecords++;
                        if ("COMPLETED".equalsIgnoreCase(secondaryStatus)) {
                            secondaryCompleted++;
                            if (hasSpecFile) {
                                spectroscopicSecondary++;
                            }
                        }

                        if (!specByCode.containsKey(code)) {
                            String dynamicLabel = "Code " + code + ": Custom Disposition";
                            specByCode.put(code, new DispositionCodeSpec(code, dynamicLabel, "Custom"));
                        }
                        countsByCode.merge(code, 1L, Long::sum);

                        for (String recordedIso : recordIsotopes) {
                            String normalizedKey = normalizeIsotopeSymbol(recordedIso);
                            if (!normalizedKey.isEmpty()) {
                                isotopeCounts.merge(normalizedKey, 1L, Long::sum);
                            }
                        }

                        if (upSetMasksOut != null) {
                            String emlSourceType = extractEmlSourceTypeFast(feedback);
                            int mask = buildMaskFromAdjudicationFields(code, recordIsotopes, emlSourceType);
                            upSetMasksOut.recordRaw(occupancyObsId, mask);
                        }

                        if (consumer != null) {
                            DispositionCodeSpec matchedSpec = specByCode.get(code);
                            String formattedCode = (matchedSpec != null && !matchedSpec.label().isBlank())
                                    ? ((code == Adjudication.EML_NON_THREAT_CODE || code == Adjudication.EXTENDED_OCCUPANCY_GAMMA_CODE)
                                        ? (code + " (" + matchedSpec.label() + ")")
                                        : matchedSpec.label())
                                    : String.valueOf(code);

                            String reportTimeStr = entry.getReportTime() != null
                                    ? UTC_DATETIME_SHORT_FMT.format(entry.getReportTime())
                                    : "-";
                            String reportTimeIso = entry.getReportTime() != null
                                    ? DateTimeFormatter.ISO_INSTANT.format(entry.getReportTime())
                                    : "";

                            int currentSeq = seq++;
                            Adjudication.ParsedFeedback parsedProv = Adjudication.parseFeedbackProvenance(feedback);
                            Adjudication.SubmissionMode effectiveMode = Adjudication.resolveEffectiveSubmissionMode(
                                    parsedProv.provenance(), code, username);
                            ParsedEmlFeedback parsedEml = parseEmlFeedback(parsedProv.cleanText());
                            parsedRecord = new AdjudicationDetailRecord(
                                    laneUid,
                                    currentSeq,
                                    reportTimeIso,
                                    reportTimeStr,
                                    username.isEmpty() ? "-" : username,
                                    code,
                                    formattedCode,
                                    matchedSpec != null ? matchedSpec.group() : "Other",
                                    List.copyOf(recordIsotopes),
                                    secondaryStatus.isEmpty() ? "-" : secondaryStatus,
                                    vehicleId.isEmpty() ? "-" : vehicleId,
                                    occupancyObsId.isEmpty() ? "-" : occupancyObsId,
                                    parsedEml.operatorNotes(),
                                    TableGenerator.formatAdjudicationFeedback(parsedProv.cleanText()),
                                    parsedEml.emlDecision(),
                                    parsedEml.emlSourceType(),
                                    parsedEml.normProbPct(),
                                    parsedEml.nonEmittingProbPct(),
                                    parsedEml.threatProbPct(),
                                    parsedEml.vehicleClass(),
                                    parsedEml.vehicleLengthMeters(),
                                    List.copyOf(filePaths),
                                    effectiveMode.name(),
                                    parsedProv.provenance().batchId() != null ? parsedProv.provenance().batchId() : "",
                                    parsedProv.provenance().batchSize(),
                                    parsedProv.provenance().dwellSec()
                            );
                        }
                    } catch (RuntimeException ignored) {
                        // Skip malformed command status records safely without aborting the report
                        continue;
                    }

                    if (parsedRecord != null) {
                        consumer.accept(parsedRecord);
                    }
                }
            }
        }

        return new AdjudicationLaneSummary(
                laneUid,
                totalRecords,
                new ArrayList<>(specByCode.values()),
                countsByCode,
                isotopeCounts,
                List.of(),
                List.of(),
                secondaryCompleted,
                spectroscopicSecondary,
                false,
                0L
        );
    }

    private static Map<Integer, DispositionCodeSpec> buildDispositionCodeSpecs(OSCARServiceModule module) {
        Map<Integer, DispositionCodeSpec> specByCode = new LinkedHashMap<>();
        for (DispositionCodeSpec builtin : BUILTIN_DISPOSITION_CODES) {
            specByCode.put(builtin.code(), builtin);
        }

        // Include administrator-configured and policy-pack custom disposition codes (> 11)
        if (module != null) {
            List<AdjudicationCodeConfig> customSorted = new ArrayList<>(module.getEffectiveCustomAdjudicationCodes());
            customSorted.removeIf(Objects::isNull);
            customSorted.sort(Comparator.comparingInt(c -> c.code));
            for (AdjudicationCodeConfig custom : customSorted) {
                if (custom.code > 11
                        && custom.code != Adjudication.EXTENDED_OCCUPANCY_GAMMA_CODE
                        && custom.code != Adjudication.EML_NON_THREAT_CODE
                        && custom.label != null
                        && !custom.label.isBlank()) {
                    String fullLabel = custom.label.trim().startsWith("Code ")
                            ? custom.label.trim()
                            : ("Code " + custom.code + ": " + custom.label.trim());
                    specByCode.put(custom.code, new DispositionCodeSpec(custom.code, fullLabel, "Custom"));
                }
            }
        }

        specByCode.put(
                Adjudication.EXTENDED_OCCUPANCY_GAMMA_CODE,
                new DispositionCodeSpec(Adjudication.EXTENDED_OCCUPANCY_GAMMA_CODE, "Extended Occupancy Gamma Alarm", "Automated")
        );
        specByCode.put(
                Adjudication.EML_NON_THREAT_CODE,
                new DispositionCodeSpec(Adjudication.EML_NON_THREAT_CODE, "EML Non-Threat", "Automated")
        );
        return specByCode;
    }

    /**
     * Converts a parsed {@link AdjudicationDetailRecord} into the 12-field display map expected
     * by {@link TableGenerator#drawAdjudicationDetailsTable}.
     */
    public static Map<String, String> toPdfDetailRowMap(AdjudicationDetailRecord rec) {
        List<String> isotopes = rec.isotopes() != null ? rec.isotopes() : List.of();
        List<String> files = rec.filePaths() != null ? rec.filePaths() : List.of();
        String formattedIsotopes = isotopes.isEmpty()
                ? "None (0)"
                : String.join(", ", isotopes) + " (" + isotopes.size() + ")";
        String formattedFiles = files.isEmpty()
                ? "None (0)"
                : String.join(", ", files) + " (" + files.size() + ")";

        Map<String, String> row = new LinkedHashMap<>();
        row.put("#", String.valueOf(rec.sequenceNumber()));
        row.put("Time (UTC)", rec.timeUtcDisplay());
        row.put("Username", rec.username());
        String displayFeedback = rec.formattedSummary();
        String provTag = formatProvenanceTag(rec);
        if (!provTag.isEmpty()) {
            displayFeedback = (displayFeedback == null || displayFeedback.isBlank() || "-".equals(displayFeedback))
                    ? provTag
                    : (displayFeedback + "\n" + provTag);
        }
        row.put("Feedback", displayFeedback);
        row.put("Adjudication Code", rec.dispositionLabel());
        row.put("Isotope Count", String.valueOf(isotopes.size()));
        row.put("Isotopes", formattedIsotopes);
        row.put("Secondary Inspection Status", rec.secondaryInspectionStatus());
        row.put("File Path Count", String.valueOf(files.size()));
        row.put("File Paths", formattedFiles);
        row.put("Occupancy Obs ID", rec.occupancyObsId());
        row.put("Vehicle ID", rec.vehicleId());
        row.put("Submission Mode", rec.submissionMode() != null ? rec.submissionMode() : "");
        row.put("Bulk Batch", formatBulkBatchLabel(rec));
        return row;
    }

    public static String formatBulkBatchLabel(AdjudicationDetailRecord rec) {
        if (rec == null || rec.bulkBatchId() == null || rec.bulkBatchId().isBlank()) {
            return "";
        }
        if (rec.bulkBatchSize() != null && rec.bulkBatchSize() > 0) {
            return rec.bulkBatchId() + " (" + rec.bulkBatchSize() + ")";
        }
        return rec.bulkBatchId();
    }

    private static String formatProvenanceTag(AdjudicationDetailRecord rec) {
        if (rec == null || rec.submissionMode() == null || rec.submissionMode().isBlank()) {
            return "";
        }
        String mode = rec.submissionMode();
        if (Adjudication.SubmissionMode.LEGACY_UNCLASSIFIED.name().equals(mode)
                || Adjudication.SubmissionMode.EML_AUTO.name().equals(mode)
                || Adjudication.SubmissionMode.EXT_OCC_AUTO.name().equals(mode)) {
            return "";
        }
        String batch = formatBulkBatchLabel(rec);
        if (!batch.isEmpty()) {
            return "[" + mode + " · Batch " + batch + "]";
        }
        return "[" + mode + "]";
    }

    /**
     * Single-pass CommandStatusStore aggregation per lane for Adjudication Report.
     * Includes built-in codes (0-11), configured custom disposition codes (>11), and automated EML Non-Threat (9999).
     */
    public static AdjudicationLaneSummary aggregateAdjudicationsForLane(
            OSCARServiceModule module,
            String laneUid,
            Instant start,
            Instant end
    ) {
        return aggregateAdjudicationsForLane(module, laneUid, start, end, MAX_PDF_DETAIL_ROWS, true, true);
    }

    /**
     * Single-pass CommandStatusStore aggregation per lane with explicit detail-row retention bounds.
     *
     * @param maxDetailRows maximum number of detail rows / structured records to retain in memory:
     *                      {@code > 0} enforces an exact row cap, {@code 0} retains zero detail rows
     *                      (never interpreted as unlimited — any encountered records are counted as
     *                      omitted when {@code includeDetailMaps} or {@code includeStructuredRecords}
     *                      is {@code true}), and {@code < 0} retains all records without a cap
     *                      (prefer {@link #streamAdjudicationsForLane} for uncapped streaming exports).
     */
    public static AdjudicationLaneSummary aggregateAdjudicationsForLane(
            OSCARServiceModule module,
            String laneUid,
            Instant start,
            Instant end,
            int maxDetailRows,
            boolean includeDetailMaps,
            boolean includeStructuredRecords
    ) {
        if (!includeDetailMaps && !includeStructuredRecords) {
            try {
                return streamAdjudicationsForLane(module, laneUid, start, end, null);
            } catch (IOException e) {
                throw new UncheckedIOException("Unexpected IOException while aggregating adjudication counters", e);
            }
        }

        List<Map<String, String>> detailRows = includeDetailMaps ? new ArrayList<>() : List.of();
        List<AdjudicationDetailRecord> structuredRecords = includeStructuredRecords ? new ArrayList<>() : List.of();
        boolean unlimited = maxDetailRows < 0;
        int retainedDetailCount = 0;
        long omittedDetailRows = 0L;

        AdjudicationLaneSummary baseSummary;
        try {
            if (maxDetailRows == 0) {
                baseSummary = streamAdjudicationsForLane(module, laneUid, start, end, null);
                omittedDetailRows = baseSummary.totalRecords();
            } else {
                int[] retainedHolder = {0};
                long[] omittedHolder = {0L};
                baseSummary = streamAdjudicationsForLane(module, laneUid, start, end, rec -> {
                    if (!unlimited && retainedHolder[0] >= maxDetailRows) {
                        omittedHolder[0]++;
                        return;
                    }
                    retainedHolder[0]++;
                    if (includeDetailMaps) {
                        detailRows.add(toPdfDetailRowMap(rec));
                    }
                    if (includeStructuredRecords) {
                        structuredRecords.add(rec);
                    }
                });
                retainedDetailCount = retainedHolder[0];
                omittedDetailRows = omittedHolder[0];
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Unexpected IOException while aggregating adjudications", e);
        }

        boolean truncated = omittedDetailRows > 0L;
        if (truncated && includeDetailMaps) {
            Map<String, String> overflowRow = new LinkedHashMap<>();
            overflowRow.put("#", "...");
            overflowRow.put("Time (UTC)", "-");
            overflowRow.put("Username", "-");
            overflowRow.put("Adjudication Code", "Truncated");
            overflowRow.put("Isotope Count", "-");
            overflowRow.put("Isotopes", "-");
            overflowRow.put("Secondary Inspection Status", "-");
            overflowRow.put("Feedback", "Showing first " + retainedDetailCount + " of " + baseSummary.totalRecords()
                    + " adjudication records (" + omittedDetailRows
                    + " additional records omitted from PDF display; export CSV, JSON, or XLSX for the complete dataset. "
                    + "KPI and disposition counts reflect all " + baseSummary.totalRecords() + " records).");
            overflowRow.put("File Path Count", "-");
            overflowRow.put("File Paths", "-");
            overflowRow.put("Occupancy Obs ID", "-");
            overflowRow.put("Vehicle ID", "-");
            detailRows.add(overflowRow);
        }

        return new AdjudicationLaneSummary(
                laneUid,
                baseSummary.totalRecords(),
                baseSummary.dispositionSpecs(),
                baseSummary.countsByCode(),
                baseSummary.isotopeCountsBySymbol(),
                detailRows,
                structuredRecords,
                baseSummary.secondaryCompletedCount(),
                baseSummary.spectroscopicSecondaryCount(),
                truncated,
                omittedDetailRows
        );
    }

    private static String extractEmlSourceTypeFast(String rawFeedback) {
        if (rawFeedback == null || rawFeedback.isEmpty()) {
            return "";
        }
        String stripped = Adjudication.parseFeedbackProvenance(rawFeedback).cleanText();
        int markerIdx = stripped.indexOf(Adjudication.EML_METADATA_PREFIX);
        if (markerIdx < 0) {
            return "";
        }
        String jsonPart = stripped.substring(markerIdx + Adjudication.EML_METADATA_PREFIX.length()).trim();
        try {
            JsonElement parsed = JsonParser.parseString(jsonPart);
            if (!parsed.isJsonObject()) {
                return "";
            }
            return getJsonString(parsed.getAsJsonObject(), "overallSourceType");
        } catch (Exception e) {
            return "";
        }
    }

    private record ParsedEmlFeedback(
            String operatorNotes,
            String emlDecision,
            String emlSourceType,
            Double normProbPct,
            Double nonEmittingProbPct,
            Double threatProbPct,
            Integer vehicleClass,
            Double vehicleLengthMeters
    ) {}

    private static ParsedEmlFeedback parseEmlFeedback(String rawFeedback) {
        if (rawFeedback == null || rawFeedback.isBlank()) {
            return new ParsedEmlFeedback("", "", "", null, null, null, null, null);
        }
        String stripped = Adjudication.parseFeedbackProvenance(rawFeedback).cleanText();
        if (stripped.isBlank()) {
            return new ParsedEmlFeedback("", "", "", null, null, null, null, null);
        }
        int markerIdx = stripped.indexOf(Adjudication.EML_METADATA_PREFIX);
        if (markerIdx < 0) {
            return new ParsedEmlFeedback(stripped.trim(), "", "", null, null, null, null, null);
        }
        String notes = stripped.substring(0, markerIdx).trim();
        String jsonPart = stripped.substring(markerIdx + Adjudication.EML_METADATA_PREFIX.length()).trim();
        try {
            JsonElement parsed = JsonParser.parseString(jsonPart);
            if (!parsed.isJsonObject()) {
                return new ParsedEmlFeedback(notes, "", "", null, null, null, null, null);
            }
            JsonObject obj = parsed.getAsJsonObject();
            String decision = getJsonString(obj, "result");
            if (decision.isEmpty()) {
                decision = getJsonString(obj, "emlDecision");
            }
            String sourceType = getJsonString(obj, "overallSourceType");
            Double pNorm = getJsonPct(obj, "probabilityNORM");
            Double pNonEmit = getJsonPct(obj, "probabilityNonEmitting");
            Double pThreat = getJsonPct(obj, "probabilityThreat");
            Integer vClass = getJsonInt(obj, "vehicleClass");
            Double vLen = getJsonDouble(obj, "vehicleLength");
            return new ParsedEmlFeedback(notes, decision, sourceType, pNorm, pNonEmit, pThreat, vClass, vLen);
        } catch (Exception e) {
            return new ParsedEmlFeedback(notes, "", "", null, null, null, null, null);
        }
    }

    private static String getJsonString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return "";
        }
        try {
            return obj.get(key).getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static Double getJsonDouble(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        try {
            double v = obj.get(key).getAsDouble();
            return Double.isFinite(v) ? v : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static Double getJsonPct(JsonObject obj, String key) {
        Double v = getJsonDouble(obj, key);
        return v == null ? null : v * 100.0;
    }

    private static Integer getJsonInt(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return null;
        }
    }

    private static Map<LocalDate, ObservationMetrics> seedUtcDayBuckets(Instant start, Instant end) {
        Map<LocalDate, ObservationMetrics> buckets = new LinkedHashMap<>();
        if (start == null || end == null) {
            return buckets;
        }
        LocalDate firstDay = LocalDate.ofInstant(start, ZoneOffset.UTC);
        Instant inclusiveEnd = end.isAfter(start) ? end.minusNanos(1L) : start;
        LocalDate lastDay = LocalDate.ofInstant(inclusiveEnd, ZoneOffset.UTC);

        LocalDate cur = firstDay;
        while (!cur.isAfter(lastDay)) {
            buckets.put(cur, new ObservationMetrics());
            cur = cur.plusDays(1L);
        }
        return buckets;
    }

    private static DataStreamFilter buildScopedDataStreamFilter(String[] scopedLanes, String... observedProperties) {
        DataStreamFilter.Builder dsb = new DataStreamFilter.Builder()
                .withObservedProperties(observedProperties);
        if (scopedLanes != null && scopedLanes.length > 0) {
            dsb.withSystems()
                    .withUniqueIDs(scopedLanes)
                    .includeMembers(true)
                    .done();
        }
        return dsb.build();
    }

    private static void classifyFaultState(String alarmState, ObservationMetrics metrics) {
        if (alarmState == null || metrics == null) {
            return;
        }
        switch (alarmState) {
            case "Fault - Gamma High" -> metrics.gammaHighFault++;
            case "Fault - Gamma Low" -> metrics.gammaLowFault++;
            case "Fault - Neutron High" -> metrics.neutronHighFault++;
            case "Fault - Extended Occupancy" -> metrics.extendedOccupancyFault++;
            default -> {
                // Non-fault foreground states ignored
            }
        }
    }

    private record ScopedReportStreams(
            Set<BigId> occStreams,
            Map<BigId, OccupancyIndices> occIndices,
            Set<BigId> emlStreams,
            Map<BigId, Integer> emlResultIdx,
            Set<BigId> tamperStreams,
            Map<BigId, Integer> tamperStatusIdx,
            Set<BigId> faultStreams,
            Map<BigId, Integer> faultStateIdx
    ) {}

    private static ScopedReportStreams resolveScopedReportStreams(IObsSystemDatabase db, String[] scopedLanes) {
        Set<BigId> occStreams = new LinkedHashSet<>();
        Map<BigId, OccupancyIndices> occIndices = new HashMap<>();
        Set<BigId> emlStreams = new LinkedHashSet<>();
        Map<BigId, Integer> emlResultIdx = new HashMap<>();
        Set<BigId> tamperStreams = new LinkedHashSet<>();
        Map<BigId, Integer> tamperStatusIdx = new HashMap<>();
        Set<BigId> faultStreams = new LinkedHashSet<>();
        Map<BigId, Integer> faultStateIdx = new HashMap<>();

        if (db == null || db.getDataStreamStore() == null) {
            return new ScopedReportStreams(
                    occStreams, occIndices, emlStreams, emlResultIdx,
                    tamperStreams, tamperStatusIdx, faultStreams, faultStateIdx);
        }

        DataStreamFilter allFilter = buildScopedDataStreamFilter(scopedLanes, ALL_REPORT_OBSERVED_PROPERTIES);
        try (var entries = db.getDataStreamStore().selectEntries(allFilter)) {
            entries.forEach(entry -> {
                BigId dsId = entry.getKey().getInternalID();
                IDataStreamInfo dsInfo = entry.getValue();
                if (dsId == null || dsInfo == null) {
                    return;
                }
                DataComponent struct = dsInfo.getRecordStructure();
                if (containsDefinition(struct, RADHelper.DEF_OCCUPANCY)) {
                    occStreams.add(dsId);
                    occIndices.put(dsId, extractOccupancyIndices(struct));
                }
                if (containsDefinition(struct, RADHelper.DEF_EML_ANALYSIS)) {
                    emlStreams.add(dsId);
                    emlResultIdx.put(dsId, findLeadingScalarIndex(struct, c -> "result".equalsIgnoreCase(c.getName()), 0));
                }
                if (containsDefinition(struct, RADHelper.DEF_TAMPER)) {
                    tamperStreams.add(dsId);
                    tamperStatusIdx.put(dsId, findLeadingScalarIndex(
                            struct, c -> RADHelper.DEF_TAMPER.equalsIgnoreCase(c.getDefinition()) || "tamperStatus".equalsIgnoreCase(c.getName()), 1));
                }
                if (containsDefinition(struct, RADHelper.DEF_GAMMA)
                        || containsDefinition(struct, RADHelper.DEF_NEUTRON)
                        || containsDefinition(struct, RADHelper.DEF_ALARM)
                        || containsDefinition(struct, RADHelper.DEF_EXTENDED_OCCUPANCY_FAULT)
                        || containsDefinition(struct, RADHelper.DEF_EXTENDED_OCCUPANCY_ALARM_STATE)) {
                    faultStreams.add(dsId);
                    faultStateIdx.put(dsId, extractAlarmStateIndex(struct));
                }
            });
        }
        return new ScopedReportStreams(
                occStreams, occIndices, emlStreams, emlResultIdx,
                tamperStreams, tamperStatusIdx, faultStreams, faultStateIdx);
    }

    static ObsFilter buildObsFilter(Collection<BigId> streamIds, Instant start, Instant end, String cql) {
        ObsFilter.Builder builder = new ObsFilter.Builder()
                .withDataStreams(streamIds);
        if (start != null && end != null) {
            builder.withResultTimeDuring(start, end);
            Instant phenStart = start.isBefore(Instant.EPOCH.plusSeconds(PHENOMENON_LOOKBACK_PAD_SECONDS))
                    ? Instant.EPOCH
                    : start.minusSeconds(PHENOMENON_LOOKBACK_PAD_SECONDS);
            Instant phenEnd = end.isAfter(MAX_SAFE_OBS_INSTANT.minusSeconds(PHENOMENON_LOOKAHEAD_PAD_SECONDS))
                    ? (end.isAfter(MAX_SAFE_OBS_INSTANT) ? MAX_SAFE_OBS_INSTANT : end)
                    : end.plusSeconds(PHENOMENON_LOOKAHEAD_PAD_SECONDS);
            builder.withPhenomenonTimeDuring(phenStart, phenEnd);
        }
        if (cql != null && !cql.isBlank()) {
            builder.withCQLFilter(cql);
        }
        return builder.build();
    }

    private static long countWithCql(
            IObsSystemDatabase db,
            Collection<BigId> streamIds,
            Instant start,
            Instant end,
            String cql
    ) {
        if (db == null || db.getObservationStore() == null || streamIds == null || streamIds.isEmpty()) {
            return 0L;
        }
        return db.getObservationStore().countMatchingEntries(buildObsFilter(streamIds, start, end, cql));
    }

    static boolean supportsCqlCountPushdown(OSCARServiceModule module, Collection<BigId> streamIds) {
        if (module == null || module.getParentHub() == null || module.getParentHub().getDatabaseRegistry() == null) {
            return false;
        }
        var obsDatabases = module.getParentHub().getDatabaseRegistry().getObsSystemDatabases();
        if (obsDatabases == null || obsDatabases.isEmpty()) {
            return false;
        }
        Map<Integer, IObsStore> storeByScope = new HashMap<>();
        for (var database : obsDatabases) {
            if (database != null && database.getObservationStore() != null && database.getDatabaseNum() != null) {
                storeByScope.put(database.getDatabaseNum(), database.getObservationStore());
            }
        }
        if (streamIds != null && !streamIds.isEmpty() && !storeByScope.isEmpty()) {
            boolean matchedAnyScope = false;
            Set<Integer> seenScopes = new HashSet<>();
            for (BigId id : streamIds) {
                if (id == null) {
                    continue;
                }
                int scope = id.getScope();
                if (!seenScopes.add(scope)) {
                    continue;
                }
                IObsStore scopedStore = storeByScope.get(scope);
                if (scopedStore != null) {
                    matchedAnyScope = true;
                    if (!isCqlCapableObsStore(scopedStore)) {
                        return false;
                    }
                }
            }
            if (matchedAnyScope) {
                return true;
            }
        }
        boolean checkedAny = false;
        for (var database : obsDatabases) {
            if (database != null && database.getObservationStore() != null) {
                checkedAny = true;
                if (!isCqlCapableObsStore(database.getObservationStore())) {
                    return false;
                }
            }
        }
        return checkedAny;
    }

    private static boolean isCqlCapableObsStore(IObsStore store) {
        if (store == null) {
            return false;
        }
        String fqcn = store.getClass().getName();
        return fqcn.startsWith("org.sensorhub.impl.datastore.postgis.")
                || fqcn.contains("Postgis")
                || fqcn.contains("Tiered");
    }

    private static String resolveTargetLaneUid(
            IObsSystemDatabase db,
            FeatureId sysId,
            Set<String> targetLaneSet,
            Map<BigId, String> systemToLaneCache
    ) {
        if (sysId == null) {
            return null;
        }
        String directUid = sysId.getUniqueID();
        if (directUid != null && targetLaneSet.contains(directUid)) {
            if (sysId.getInternalID() != null && !BigId.NONE.equals(sysId.getInternalID())) {
                systemToLaneCache.put(sysId.getInternalID(), directUid);
            }
            return directUid;
        }
        BigId internalId = sysId.getInternalID();
        if (internalId == null || BigId.NONE.equals(internalId) || db.getSystemDescStore() == null) {
            return null;
        }
        if (systemToLaneCache.containsKey(internalId)) {
            return systemToLaneCache.get(internalId);
        }
        List<BigId> visited = new ArrayList<>(4);
        BigId cur = internalId;
        String resolved = null;
        for (int depth = 0; depth < 8 && cur != null && !BigId.NONE.equals(cur); depth++) {
            if (systemToLaneCache.containsKey(cur)) {
                resolved = systemToLaneCache.get(cur);
                break;
            }
            visited.add(cur);
            String curUid = resolveSystemUidByInternalId(db, cur);
            if (curUid != null && targetLaneSet.contains(curUid)) {
                resolved = curUid;
                break;
            }
            BigId parent = db.getSystemDescStore().getParent(cur);
            if (parent == null || parent.equals(cur) || BigId.NONE.equals(parent)) {
                break;
            }
            cur = parent;
        }
        for (BigId id : visited) {
            systemToLaneCache.put(id, resolved);
        }
        return resolved;
    }

    private static String resolveSystemUidByInternalId(IObsSystemDatabase db, BigId systemId) {
        if (db == null || db.getSystemDescStore() == null || systemId == null) {
            return null;
        }
        var current = db.getSystemDescStore().getCurrentVersion(systemId);
        if (current != null && current.getUniqueIdentifier() != null && !current.getUniqueIdentifier().isBlank()) {
            return current.getUniqueIdentifier();
        }
        try (var historical = db.getSystemDescStore().select(
                new SystemFilter.Builder().withInternalIDs(systemId).withAllVersions().withLimit(1).build())) {
            return historical
                    .map(sys -> sys.getUniqueIdentifier())
                    .filter(uid -> uid != null && !uid.isBlank())
                    .findFirst()
                    .orElse(null);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static IObsSystemDatabase getDatabase(OSCARServiceModule module) {
        if (module == null || module.getParentHub() == null || module.getParentHub().getDatabaseRegistry() == null) {
            return null;
        }
        return module.getParentHub().getDatabaseRegistry().getFederatedDatabase();
    }

    private static long countOccupancies(OSCARServiceModule module, IObsSystemDatabase db, ObsFilter filter) {
        if (db == null || db.getObservationStore() == null) {
            return 0L;
        }
        if (hasMvObsStore(module)) {
            try (var keys = db.getObservationStore().selectKeys(filter)) {
                return keys.count();
            }
        }
        return db.getObservationStore().countMatchingEntries(filter);
    }

    private static boolean hasMvObsStore(OSCARServiceModule module) {
        if (module == null || module.getParentHub() == null || module.getParentHub().getDatabaseRegistry() == null) {
            return false;
        }
        for (var database : module.getParentHub().getDatabaseRegistry().getObsSystemDatabases()) {
            if (database != null && database.getObservationStore() != null
                    && database.getObservationStore().getClass().getSimpleName().startsWith("MV")) {
                return true;
            }
        }
        return false;
    }

    private static DataComponent getRecordStructure(IObsSystemDatabase db, BigId dataStreamId) {
        if (db == null || dataStreamId == null || db.getDataStreamStore() == null) {
            return null;
        }
        IDataStreamInfo info = db.getDataStreamStore().get(new DataStreamKey(dataStreamId));
        return info != null ? info.getRecordStructure() : null;
    }

    private static OccupancyIndices resolveOccupancyIndices(IObsSystemDatabase db, BigId dsId) {
        return extractOccupancyIndices(getRecordStructure(db, dsId));
    }

    private static OccupancyIndices extractOccupancyIndices(DataComponent struct) {
        int gIdx = findLeadingScalarIndex(struct, c -> "gammaAlarm".equalsIgnoreCase(c.getName()), 5);
        int nIdx = findLeadingScalarIndex(struct, c -> "neutronAlarm".equalsIgnoreCase(c.getName()), 6);
        int adjCountIdx = findLeadingScalarIndex(
                struct,
                c -> c.getName() != null
                        && c.getName().toLowerCase(Locale.ROOT).contains("adjudicat")
                        && c.getName().toLowerCase(Locale.ROOT).contains("count"),
                9
        );
        return new OccupancyIndices(gIdx, nIdx, adjCountIdx);
    }

    private static boolean hasEmlNonThreatMarker(DataBlock block, OccupancyIndices idx) {
        if (block == null || idx == null || idx.adjCountIdx() < 0) {
            return false;
        }
        int count = safeInt(block, idx.adjCountIdx());
        if (count <= 0 || count > 256) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            String marker = safeString(block, idx.adjCountIdx() + 1 + i);
            if (Adjudication.EML_NON_THREAT_MARKER.equalsIgnoreCase(marker)) {
                return true;
            }
        }
        return false;
    }

    private static int resolveAlarmStateIndex(IObsSystemDatabase db, BigId dsId) {
        return extractAlarmStateIndex(getRecordStructure(db, dsId));
    }

    private static int extractAlarmStateIndex(DataComponent struct) {
        return findLeadingScalarIndex(
                struct,
                c -> RADHelper.DEF_ALARM.equalsIgnoreCase(c.getDefinition())
                        || RADHelper.DEF_EXTENDED_OCCUPANCY_ALARM_STATE.equalsIgnoreCase(c.getDefinition())
                        || (c.getName() != null && c.getName().toLowerCase().contains("alarmstate")),
                1
        );
    }

    private static int findLeadingScalarIndex(DataComponent struct, Predicate<DataComponent> matcher, int fallbackIndex) {
        if (struct == null) {
            return fallbackIndex;
        }
        int atomIndex = 0;
        int count = struct.getComponentCount();
        for (int i = 0; i < count; i++) {
            DataComponent child = struct.getComponent(i);
            if (child == null) {
                continue;
            }
            if (matcher.test(child)) {
                return atomIndex;
            }
            if (child instanceof DataArray) {
                // Stop before variable-size arrays; all scalar alarm/status fields reside in the leading header
                break;
            }
            if (child instanceof ScalarComponent) {
                atomIndex++;
            } else {
                atomIndex += Math.max(1, child.getComponentCount());
            }
        }
        return fallbackIndex;
    }

    private static boolean containsDefinition(DataComponent comp, String targetDefinition) {
        if (comp == null || targetDefinition == null) {
            return false;
        }
        if (targetDefinition.equalsIgnoreCase(comp.getDefinition())) {
            return true;
        }
        int count = comp.getComponentCount();
        for (int i = 0; i < count; i++) {
            if (containsDefinition(comp.getComponent(i), targetDefinition)) {
                return true;
            }
        }
        return false;
    }

    private static boolean safeBoolean(DataBlock block, int idx) {
        try {
            return block != null && idx >= 0 && block.getBooleanValue(idx);
        } catch (Exception e) {
            return false;
        }
    }

    private static int safeInt(DataBlock block, int idx) {
        try {
            return block != null && idx >= 0 && idx < block.getAtomCount() ? block.getIntValue(idx) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static String safeString(DataBlock block, int idx) {
        try {
            return block != null && idx >= 0 ? block.getStringValue(idx) : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== UpSet Co-Occurrence & Canonical Nuclide Normalization ====================

    public static final int UPSET_BIT_GAMMA = 1;       // 1 << 0
    public static final int UPSET_BIT_NORM = 2;        // 1 << 1
    public static final int UPSET_BIT_UNKNOWN = 4;     // 1 << 2
    public static final int UPSET_BIT_INDUSTRIAL = 8;  // 1 << 3
    public static final int UPSET_BIT_MEDICAL = 16;    // 1 << 4
    public static final int UPSET_BIT_SNM = 32;        // 1 << 5
    public static final int UPSET_BIT_NEUTRON = 64;    // 1 << 6

    public static final List<String> UPSET_CANONICAL_SETS = List.of(
            "Gamma",
            "NORM",
            "Unknown",
            "Industrial",
            "Medical",
            "SNM",
            "Neutron"
    );

    public record UpSetSetTotal(String name, long count, boolean snm) {}

    public record UpSetIntersection(
            List<String> activeSets,
            long count,
            boolean snmPresent,
            double percentOfTotal
    ) {}

    public record UpSetCoOccurrenceData(
            long totalAlarmingOccupancies,
            List<UpSetSetTotal> sets,
            List<UpSetIntersection> intersections
    ) {
        public static UpSetCoOccurrenceData empty() {
            List<UpSetSetTotal> zeroSets = new ArrayList<>(UPSET_CANONICAL_SETS.size());
            for (String s : UPSET_CANONICAL_SETS) {
                zeroSets.add(new UpSetSetTotal(s, 0L, "SNM".equals(s)));
            }
            return new UpSetCoOccurrenceData(0L, zeroSets, List.of());
        }
    }

    /**
     * Normalizes operator UI selections (e.g. "Europium152", "Iodine131", "Potassium"),
     * Sandia WebID strings (e.g. "I131", "Ba133", "K40"), and RIID N42/SPE strings
     * (e.g. "I-131", "Iodine 131", "Unk-634") to canonical {@link #STANDARD_ISOTOPES} keys.
     */
    public static String normalizeIsotopeSymbol(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        for (Map.Entry<String, String> std : STANDARD_ISOTOPES.entrySet()) {
            if (trimmed.equalsIgnoreCase(std.getKey()) || trimmed.equalsIgnoreCase(std.getValue())) {
                return std.getKey();
            }
        }
        String compact = trimmed.replaceAll("[\\s_-]+", "").toLowerCase(Locale.ROOT);
        if (compact.isEmpty() || "none".equals(compact) || "background".equals(compact) || "nothing".equals(compact)) {
            return "";
        }
        if (compact.startsWith("unk")) return "Unk";
        if (compact.startsWith("u233") || compact.startsWith("uranium233")) return "U-233";
        if (compact.startsWith("u235") || compact.startsWith("uranium235") || compact.startsWith("heu")) return "U-235";
        if (compact.startsWith("u238") || compact.startsWith("uranium238") || compact.startsWith("du") || compact.startsWith("leu") || compact.startsWith("unat") || "uranium".equals(compact) || "u".equals(compact)) return "U-238";
        if (compact.startsWith("pu") || compact.startsWith("plutonium") || compact.startsWith("wgpu") || compact.startsWith("rgpu")) return "Pu";
        if (compact.startsWith("np") || compact.startsWith("neptunium")) return "Np";
        if (compact.startsWith("am241") || compact.startsWith("am") && compact.matches("am\\d*") || compact.startsWith("americium")) return "Am";
        if (compact.startsWith("cf") || compact.startsWith("californium")) return "Cf";
        if (compact.startsWith("co57") || compact.startsWith("cobalt57")) return "Co-57";
        if (compact.startsWith("co60") || compact.startsWith("cobalt60")) return "Co-60";
        if (compact.startsWith("cs134") || compact.startsWith("cesium134") || compact.startsWith("caesium134")) return "Cs-134";
        if (compact.startsWith("cs137") || compact.startsWith("cesium137") || compact.startsWith("caesium137")) return "Cs-137";
        if (compact.startsWith("eu152") || compact.startsWith("eu154") || compact.startsWith("europium")) return "Eu";
        if (compact.startsWith("ba133") || compact.startsWith("barium")) return "Ba";
        if (compact.startsWith("bi207") || compact.startsWith("bi212") || compact.startsWith("bi214") || compact.startsWith("bismuth")) return "Bi";
        if (compact.startsWith("ir192") || compact.startsWith("iridium")) return "Ir";
        if (compact.startsWith("mn54") || compact.startsWith("manganese")) return "Mn";
        if (compact.startsWith("na22") || compact.startsWith("na24") || compact.startsWith("sodium")) return "Na";
        if (compact.startsWith("se75") || compact.startsWith("selenium")) return "Se";
        if (compact.startsWith("sr90") || compact.startsWith("strontium")) return "Sr";
        if (compact.startsWith("i123") || compact.startsWith("iodine123")) return "I-123";
        if (compact.startsWith("i125") || compact.startsWith("iodine125")) return "I-125";
        if (compact.startsWith("i131") || compact.startsWith("iodine131") || "iodine".equals(compact)) return "I-131";
        if (compact.startsWith("f18") || compact.startsWith("fluorine")) return "F";
        if (compact.startsWith("ga67") || compact.startsWith("ga68") || compact.startsWith("gallium")) return "Ga";
        if (compact.startsWith("in111") || compact.startsWith("indium")) return "In";
        if (compact.startsWith("pd103") || compact.startsWith("palladium")) return "Pd";
        if (compact.startsWith("tc99") || compact.startsWith("technetium")) return "Tc";
        if (compact.startsWith("tl201") || compact.startsWith("thallium")) return "Tl-201";
        if (compact.startsWith("lu177") || compact.startsWith("lutetium")) return "Lu-177";
        if (compact.startsWith("ho166") || compact.startsWith("holmium")) return "Ho-166m";
        if (compact.startsWith("xe133") || compact.startsWith("xenon")) return "Xe";
        if (compact.startsWith("k40") || compact.startsWith("potassium") || "k".equals(compact)) return "K";
        if (compact.startsWith("ra226") || compact.startsWith("radium")) return "Ra";
        if (compact.startsWith("th232") || compact.startsWith("th228") || compact.startsWith("thorium")) return "Th";
        return trimmed;
    }

    /**
     * Classifies an isotope symbol, WebID type, or RS350 category string into the 5 source-category
     * bits ({@code SNM}, {@code Industrial}, {@code Medical}, {@code NORM}, {@code Unknown}).
     */
    public static int classifySourceCategoryBits(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return 0;
        }
        String upper = rawToken.trim().toUpperCase(Locale.ROOT);
        if ("SNM".equals(upper) || upper.contains("SPECIAL NUCLEAR") || "NUCLEAR".equals(upper)) {
            return UPSET_BIT_SNM;
        }
        if ("MEDICAL".equals(upper) || "MED".equals(upper) || upper.contains("USAGE:MED")) {
            return UPSET_BIT_MEDICAL;
        }
        if ("INDUSTRIAL".equals(upper) || "IND".equals(upper) || upper.contains("USAGE:IND")) {
            return UPSET_BIT_INDUSTRIAL;
        }
        if ("NORM".equals(upper) || upper.contains("NATURAL")) {
            return UPSET_BIT_NORM;
        }
        if ("UNKNOWN".equals(upper) || "UNK".equals(upper)) {
            return UPSET_BIT_UNKNOWN;
        }

        String sym = normalizeIsotopeSymbol(rawToken);
        return switch (sym) {
            case "Np", "Pu", "U-233", "U-235", "U-238", "Am", "Cf" -> UPSET_BIT_SNM;
            case "Ba", "Co-57", "Co-60", "Cs-134", "Cs-137", "Eu", "Ir", "Mn", "Na", "Se", "Sr" -> UPSET_BIT_INDUSTRIAL;
            case "F", "Ga", "I-123", "I-125", "I-131", "In", "Pd", "Tc", "Tl-201", "Lu-177", "Ho-166m", "Xe" -> UPSET_BIT_MEDICAL;
            case "K", "Ra", "Th", "Bi" -> UPSET_BIT_NORM;
            case "Unk" -> UPSET_BIT_UNKNOWN;
            default -> 0;
        };
    }

    private static int classifyDispositionCodeBits(int code) {
        return switch (code) {
            case 3 -> UPSET_BIT_MEDICAL;
            case 4, Adjudication.EML_NON_THREAT_CODE -> UPSET_BIT_NORM;
            case 5 -> UPSET_BIT_INDUSTRIAL;
            case 2, 11 -> UPSET_BIT_UNKNOWN;
            default -> 0;
        };
    }

    /**
     * Compact 7-bit UpSet source-category mask accumulator collected during single-pass
     * adjudication streaming without buffering {@code detailRows} or {@code structuredRecords}.
     */
    public static final class UpSetAdjudicationMasks {
        private final Map<String, Integer> maskByOccId = new HashMap<>();
        private final long[] fallbackNoOccIdCounts = new long[128];
        private boolean hasAnyRecords;

        public void accept(AdjudicationDetailRecord rec) {
            if (rec == null) {
                return;
            }
            recordRaw(rec.occupancyObsId(), buildMaskFromAdjudicationRecord(rec));
        }

        void recordRaw(String occupancyObsId, int mask) {
            hasAnyRecords = true;
            if (occupancyObsId != null && !occupancyObsId.isBlank() && !"-".equals(occupancyObsId)) {
                maskByOccId.merge(occupancyObsId.trim(), mask, (a, b) -> a | b);
            } else {
                int fallbackMask = (mask | UPSET_BIT_GAMMA) & 0x7F;
                if (fallbackMask > 0) {
                    fallbackNoOccIdCounts[fallbackMask]++;
                }
            }
        }

        public boolean isEmpty() {
            return !hasAnyRecords;
        }

        Integer getMaskForOccupancy(String encodedOccId) {
            return encodedOccId != null ? maskByOccId.get(encodedOccId) : null;
        }

        long applyFallbackTo(long[] countsByMask) {
            long added = 0L;
            for (int rawMask : maskByOccId.values()) {
                int m = (rawMask | UPSET_BIT_GAMMA) & 0x7F;
                if (m > 0 && m < countsByMask.length) {
                    countsByMask[m]++;
                    added++;
                }
            }
            for (int m = 1; m < fallbackNoOccIdCounts.length && m < countsByMask.length; m++) {
                long c = fallbackNoOccIdCounts[m];
                if (c > 0L) {
                    countsByMask[m] += c;
                    added += c;
                }
            }
            return added;
        }
    }

    private record DeferredWebIdOccupancy(int baseMask, List<BigId> unresolvedWebIds) {}

    /**
     * Single-pass O(N) bitmask aggregation of occupancy alarm & source-category co-occurrences
     * across {@code Gamma}, {@code NORM}, {@code Unknown}, {@code Industrial}, {@code Medical},
     * {@code SNM}, and {@code Neutron}. Uses a fixed {@code long[128]} counter array (~1 KB heap)
     * and streams all adjudications uncapped into compact 7-bit masks so rare SNM events beyond
     * 10,000 rows are never dropped.
     */
    public static UpSetCoOccurrenceData aggregateUpSetCoOccurrence(
            OSCARServiceModule module,
            List<String> targetLanes,
            Instant start,
            Instant end,
            Map<String, AdjudicationLaneSummary> preloadedSummaries
    ) {
        if (module == null) {
            return UpSetCoOccurrenceData.empty();
        }
        List<String> lanes = normalizeLaneUidList(targetLanes);
        List<String> adjLookupLanes = resolveUpSetAdjudicationLanes(module, lanes);
        UpSetAdjudicationMasks adjMasks = new UpSetAdjudicationMasks();

        for (String laneUid : adjLookupLanes) {
            AdjudicationLaneSummary s = (preloadedSummaries != null) ? preloadedSummaries.get(laneUid) : null;
            if (s != null
                    && !s.detailRowsTruncated()
                    && s.structuredRecords() != null
                    && s.structuredRecords().size() == s.totalRecords()) {
                for (AdjudicationDetailRecord rec : s.structuredRecords()) {
                    adjMasks.accept(rec);
                }
            } else {
                streamAdjudicationSummaryAndUpSetMasks(module, laneUid, start, end, adjMasks);
            }
        }

        return aggregateUpSetCoOccurrenceWithMasks(module, lanes, start, end, adjMasks);
    }

    /**
     * Single-pass O(N) UpSet co-occurrence aggregation using pre-collected streaming
     * {@link UpSetAdjudicationMasks} (eliminates duplicate {@code CommandStatusStore} scans
     * and avoids buffering adjudication detail lists on heap).
     */
    public static UpSetCoOccurrenceData aggregateUpSetCoOccurrenceWithMasks(
            OSCARServiceModule module,
            List<String> targetLanes,
            Instant start,
            Instant end,
            UpSetAdjudicationMasks precollectedMasks
    ) {
        if (module == null) {
            return UpSetCoOccurrenceData.empty();
        }
        List<String> lanes = normalizeLaneUidList(targetLanes);
        UpSetAdjudicationMasks adjMasks = precollectedMasks != null ? precollectedMasks : new UpSetAdjudicationMasks();

        long[] countsByMask = new long[128];
        long totalOccupancies = 0L;

        IObsSystemDatabase db = getDatabase(module);
        IdEncoder obsIdEncoder = (module.getParentHub() != null && module.getParentHub().getIdEncoders() != null)
                ? module.getParentHub().getIdEncoders().getObsIdEncoder()
                : null;

        if (db != null && db.getObservationStore() != null && db.getDataStreamStore() != null) {
            String[] scopedArray = lanes.toArray(new String[0]);
            Set<BigId> occStreams = new LinkedHashSet<>();
            Set<BigId> n42Streams = new LinkedHashSet<>();
            Set<BigId> webIdStreams = new LinkedHashSet<>();
            Map<BigId, DataComponent> structCache = new HashMap<>();
            Map<BigId, OccupancyIndices> idxCache = new HashMap<>();

            // Single DataStreamStore.selectEntries lookup across Occupancy, N42Report, and WebIDAnalysis
            DataStreamFilter batchedDsFilter = buildScopedDataStreamFilter(
                    scopedArray, RADHelper.DEF_OCCUPANCY, DEF_N42_REPORT, DEF_WEBID_ANALYSIS);
            try (var dsEntries = db.getDataStreamStore().selectEntries(batchedDsFilter)) {
                dsEntries.forEach(entry -> {
                    BigId dsId = entry.getKey().getInternalID();
                    IDataStreamInfo dsInfo = entry.getValue();
                    if (dsId == null || dsInfo == null) {
                        return;
                    }
                    DataComponent struct = dsInfo.getRecordStructure();
                    if (struct != null) {
                        structCache.put(dsId, struct);
                    }
                    if (containsDefinition(struct, RADHelper.DEF_OCCUPANCY)) {
                        occStreams.add(dsId);
                        idxCache.put(dsId, extractOccupancyIndices(struct));
                    }
                    if (containsDefinition(struct, DEF_N42_REPORT)) {
                        n42Streams.add(dsId);
                    }
                    if (containsDefinition(struct, DEF_WEBID_ANALYSIS)) {
                        webIdStreams.add(dsId);
                    }
                });
            }

            // Short-circuit immediately when there are no alarming occupancies in the window
            boolean hasAlarmingOccupancies = false;
            if (!occStreams.isEmpty()) {
                if (supportsCqlCountPushdown(module, occStreams)) {
                    hasAlarmingOccupancies =
                            countWithCql(db, occStreams, start, end, Utils.anyOccupancyAlarmCQL) > 0L;
                } else {
                    hasAlarmingOccupancies =
                            countOccupancies(module, db, buildObsFilter(occStreams, start, end, null)) > 0L;
                }
            }

            if (hasAlarmingOccupancies) {
                Instant artifactEnd = computeSecondaryArtifactEnd(end);

                // 1. Pre-index device-level N42Report classifications with bounded phenomenonTime
                //    and a single prototype copy per datastream outside the row loop.
                Map<String, Integer> n42MaskByOccId = new HashMap<>();
                if (!n42Streams.isEmpty()) {
                    try {
                        Map<BigId, DataComponent> n42WorkingCopies = new HashMap<>();
                        ObsFilter n42Filter = buildObsFilter(n42Streams, start, artifactEnd, null);
                        try (var n42Stream = db.getObservationStore().select(n42Filter)) {
                            n42Stream.forEach(n42Obs -> {
                                if (n42Obs == null || n42Obs.getResult() == null) {
                                    return;
                                }
                                try {
                                    DataComponent n42Struct = n42WorkingCopies.computeIfAbsent(
                                            n42Obs.getDataStreamID(),
                                            dsId -> {
                                                DataComponent proto = structCache.computeIfAbsent(
                                                        dsId, id -> getRecordStructure(db, id));
                                                return proto != null ? proto.copy() : null;
                                            });
                                    if (n42Struct == null) {
                                        return;
                                    }
                                    n42Struct.setData(n42Obs.getResult());
                                    DataComponent occIdComp = n42Struct.getComponent("occupancyObsId");
                                    String occId = (occIdComp != null && occIdComp.getData() != null)
                                            ? occIdComp.getData().getStringValue()
                                            : null;
                                    if (occId == null || occId.isBlank()) {
                                        return;
                                    }
                                    int n42Bits = 0;
                                    DataComponent alarmsComp = n42Struct.getComponent("alarmReports");
                                    if (alarmsComp instanceof DataArray alarmsArr) {
                                        int count = alarmsArr.getComponentCount();
                                        for (int ai = 0; ai < count; ai++) {
                                            DataComponent elem = alarmsArr.getComponent(ai);
                                            if (elem == null) {
                                                continue;
                                            }
                                            DataComponent catComp = elem.getComponent("alarmCategoryCode");
                                            if (catComp == null) {
                                                catComp = elem.getComponent("alarmCategory");
                                            }
                                            DataComponent descComp = elem.getComponent("alarmDescription");
                                            if (catComp != null && catComp.getData() != null) {
                                                n42Bits |= classifySourceCategoryBits(catComp.getData().getStringValue());
                                            }
                                            if (descComp != null && descComp.getData() != null) {
                                                String desc = descComp.getData().getStringValue();
                                                if (desc != null) {
                                                    for (String token : desc.split("[,():;/]+")) {
                                                        String t = token.trim();
                                                        if (!t.isEmpty() && !t.equalsIgnoreCase("Isotope")
                                                                && !t.startsWith("Confidence")) {
                                                            n42Bits |= classifySourceCategoryBits(t);
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    if (n42Bits != 0) {
                                        n42MaskByOccId.merge(occId.trim(), n42Bits, (a, b) -> a | b);
                                    }
                                } catch (Exception ignored) {
                                }
                            });
                        }
                    } catch (Exception ignored) {
                    }
                }

                // 2. Pre-scan WebIDAnalysis observations with bounded phenomenonTime to eliminate N+1 obsStore.get calls
                Map<BigId, Integer> webIdMaskByObsId = new HashMap<>();
                if (!webIdStreams.isEmpty()) {
                    try {
                        ObsFilter webIdFilter = buildObsFilter(webIdStreams, start, artifactEnd, null);
                        try (var webIdStream = db.getObservationStore().selectEntries(webIdFilter)) {
                            webIdStream.forEach(entry -> {
                                if (entry != null && entry.getKey() != null && entry.getValue() != null) {
                                    webIdMaskByObsId.put(entry.getKey(), extractWebIdSourceBits(entry.getValue()));
                                }
                            });
                        }
                    } catch (Exception ignored) {
                    }
                }

                // 3. Stream alarming occupancies with bounded phenomenonTime (Design Invariant #3)
                ObsFilter occFilter = buildObsFilter(occStreams, start, end, Utils.anyOccupancyAlarmCQL);
                List<DeferredWebIdOccupancy> pendingOutOfWindowWebIds = new ArrayList<>();
                Set<BigId> missingWebIds = new LinkedHashSet<>();
                long[] totalHolder = {0L};

                try (var stream = db.getObservationStore().selectEntries(occFilter)) {
                    stream.forEach(entry -> {
                        if (entry == null || entry.getValue() == null || entry.getValue().getResult() == null) {
                            return;
                        }
                        BigId obsKeyId = entry.getKey();
                        IObsData obs = entry.getValue();
                        DataComponent struct = structCache.computeIfAbsent(
                                obs.getDataStreamID(), dsId -> getRecordStructure(db, dsId));
                        OccupancyIndices idx = idxCache.computeIfAbsent(
                                obs.getDataStreamID(), dsId -> extractOccupancyIndices(struct));
                        DataBlock block = obs.getResult();
                        boolean g = safeBoolean(block, idx.gammaIdx());
                        boolean n = safeBoolean(block, idx.neutronIdx());
                        if (!g && !n) {
                            return;
                        }

                        int mask = 0;
                        if (g) mask |= UPSET_BIT_GAMMA;
                        if (n) mask |= UPSET_BIT_NEUTRON;

                        if (hasEmlNonThreatMarker(block, idx)) {
                            mask |= UPSET_BIT_NORM;
                        }

                        List<BigId> unresolvedForRow = null;
                        try {
                            Occupancy occ = OccupancyExtended.readOccupancy(struct, block);
                            if (occ instanceof OccupancyExtended ext
                                    && ext.getAlarmCategory() != null
                                    && !ext.getAlarmCategory().isBlank()) {
                                for (String part : ext.getAlarmCategory().split("[,;/+]")) {
                                    mask |= classifySourceCategoryBits(part);
                                }
                            }
                            if (obsIdEncoder != null && occ.getWebIdObsIds() != null && !occ.getWebIdObsIds().isEmpty()) {
                                for (String webIdEncoded : occ.getWebIdObsIds()) {
                                    if (webIdEncoded == null || webIdEncoded.isBlank()) {
                                        continue;
                                    }
                                    try {
                                        BigId webIdBig = obsIdEncoder.decodeID(webIdEncoded);
                                        if (webIdBig == null) {
                                            continue;
                                        }
                                        Integer cachedBits = webIdMaskByObsId.get(webIdBig);
                                        if (cachedBits != null) {
                                            mask |= cachedBits;
                                        } else {
                                            if (unresolvedForRow == null) {
                                                unresolvedForRow = new ArrayList<>(2);
                                            }
                                            unresolvedForRow.add(webIdBig);
                                            missingWebIds.add(webIdBig);
                                        }
                                    } catch (Exception ignored) {
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        }

                        if (obsIdEncoder != null && obsKeyId != null) {
                            try {
                                String encodedOccId = obsIdEncoder.encodeID(obsKeyId);
                                Integer adjBits = adjMasks.getMaskForOccupancy(encodedOccId);
                                if (adjBits != null) {
                                    mask |= adjBits;
                                }
                                Integer n42Bits = n42MaskByOccId.get(encodedOccId);
                                if (n42Bits != null) {
                                    mask |= n42Bits;
                                }
                            } catch (Exception ignored) {
                            }
                        }

                        if (unresolvedForRow != null) {
                            pendingOutOfWindowWebIds.add(new DeferredWebIdOccupancy(mask, unresolvedForRow));
                        } else if (mask > 0 && mask < countsByMask.length) {
                            countsByMask[mask]++;
                            totalHolder[0]++;
                        }
                    });
                }
                totalOccupancies = totalHolder[0];

                // 4. Batched 512-ID fallback for rare out-of-window WebID references
                if (!pendingOutOfWindowWebIds.isEmpty()) {
                    if (!missingWebIds.isEmpty()) {
                        List<BigId> missingList = new ArrayList<>(missingWebIds);
                        for (int offset = 0; offset < missingList.size(); offset += WEBID_BATCH_CHUNK_SIZE) {
                            List<BigId> chunk = missingList.subList(
                                    offset, Math.min(missingList.size(), offset + WEBID_BATCH_CHUNK_SIZE));
                            try (var batchEntries = db.getObservationStore().selectEntries(
                                    new ObsFilter.Builder().withInternalIDs(chunk).build())) {
                                batchEntries.forEach(entry -> {
                                    if (entry != null && entry.getKey() != null && entry.getValue() != null) {
                                        webIdMaskByObsId.put(entry.getKey(), extractWebIdSourceBits(entry.getValue()));
                                    }
                                });
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    for (DeferredWebIdOccupancy deferred : pendingOutOfWindowWebIds) {
                        int finalMask = deferred.baseMask();
                        for (BigId webId : deferred.unresolvedWebIds()) {
                            finalMask |= webIdMaskByObsId.getOrDefault(webId, 0);
                        }
                        if (finalMask > 0 && finalMask < countsByMask.length) {
                            countsByMask[finalMask]++;
                            totalOccupancies++;
                        }
                    }
                }
            }
        }

        // Fallback when adjudications exist without matching occupancy observations (e.g. standalone command tests)
        if (totalOccupancies == 0L && !adjMasks.isEmpty()) {
            totalOccupancies = adjMasks.applyFallbackTo(countsByMask);
        }

        return finalizeUpSetData(countsByMask, totalOccupancies);
    }

    private static List<String> normalizeLaneUidList(List<String> targetLanes) {
        List<String> lanes = new ArrayList<>();
        if (targetLanes != null) {
            for (String uid : targetLanes) {
                if (uid != null && !uid.isBlank()) {
                    lanes.add(uid.trim());
                }
            }
        }
        return lanes;
    }

    private static List<String> resolveUpSetAdjudicationLanes(OSCARServiceModule module, List<String> lanes) {
        if (!lanes.isEmpty()) {
            return lanes;
        }
        return resolveTargetLaneUIDs(module, null);
    }

    private static Instant computeSecondaryArtifactEnd(Instant end) {
        if (end == null) {
            return null;
        }
        if (end.isAfter(MAX_SAFE_OBS_INSTANT.minusSeconds(SECONDARY_ARTIFACT_LOOKAHEAD_SECONDS))) {
            return end.isAfter(MAX_SAFE_OBS_INSTANT) ? MAX_SAFE_OBS_INSTANT : end;
        }
        return end.plusSeconds(SECONDARY_ARTIFACT_LOOKAHEAD_SECONDS);
    }

    private static int extractWebIdSourceBits(IObsData webObs) {
        if (webObs == null || webObs.getResult() == null) {
            return 0;
        }
        int bits = 0;
        try {
            WebIdAnalysis wa = WebIdAnalysis.toWebIdAnalysis(webObs.getResult());
            if (wa != null && wa.getIsotopes() != null) {
                for (IsotopeAnalysis iso : wa.getIsotopes()) {
                    if (iso != null) {
                        bits |= classifySourceCategoryBits(iso.getName());
                        bits |= classifySourceCategoryBits(iso.getType());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return bits;
    }

    /**
     * Builds UpSet co-occurrence data directly from resolved vehicle incident passes.
     */
    public static UpSetCoOccurrenceData buildUpSetFromVehiclePasses(
            List<VehicleIncidentAggregator.VehiclePassRecord> passes
    ) {
        if (passes == null || passes.isEmpty()) {
            return UpSetCoOccurrenceData.empty();
        }
        long[] countsByMask = new long[128];
        long total = 0L;

        for (VehicleIncidentAggregator.VehiclePassRecord pass : passes) {
            if (pass == null || !pass.isAlarming()) {
                continue;
            }
            int mask = 0;
            if (pass.gammaAlarm()) mask |= UPSET_BIT_GAMMA;
            if (pass.neutronAlarm()) mask |= UPSET_BIT_NEUTRON;
            if (pass.emlAutoReleased()) mask |= UPSET_BIT_NORM;
            if (pass.alarmCategoryCode() != null && !pass.alarmCategoryCode().isBlank()) {
                for (String tok : pass.alarmCategoryCode().split("[,;/+]")) {
                    mask |= classifySourceCategoryBits(tok);
                }
            }
            if (pass.confirmedIsotopes() != null) {
                for (String iso : pass.confirmedIsotopes()) {
                    mask |= classifySourceCategoryBits(iso);
                }
            }
            if (pass.adjudications() != null) {
                for (AdjudicationDetailRecord rec : pass.adjudications()) {
                    mask |= buildMaskFromAdjudicationRecord(rec);
                }
            }
            if (mask == 0) {
                mask = UPSET_BIT_GAMMA;
            }
            countsByMask[mask & 0x7F]++;
            total++;
        }

        return finalizeUpSetData(countsByMask, total);
    }

    private static int buildMaskFromAdjudicationRecord(AdjudicationDetailRecord rec) {
        if (rec == null) {
            return 0;
        }
        return buildMaskFromAdjudicationFields(rec.adjudicationCode(), rec.isotopes(), rec.emlSourceType());
    }

    private static int buildMaskFromAdjudicationFields(int adjudicationCode, List<String> isotopes, String emlSourceType) {
        int isoBits = 0;
        if (isotopes != null) {
            for (String iso : isotopes) {
                isoBits |= classifySourceCategoryBits(iso);
            }
        }
        int mask = isoBits;
        if (emlSourceType != null && !emlSourceType.isBlank()) {
            mask |= classifySourceCategoryBits(emlSourceType);
        }
        int codeBits = classifyDispositionCodeBits(adjudicationCode);
        if (codeBits == UPSET_BIT_INDUSTRIAL && isoBits != 0) {
            // Declared shipment with explicit medical/SNM/NORM isotope keeps the explicit isotope category
        } else {
            mask |= codeBits;
        }
        if (adjudicationCode == 1 && (mask & (UPSET_BIT_SNM | UPSET_BIT_INDUSTRIAL | UPSET_BIT_MEDICAL | UPSET_BIT_NORM)) == 0) {
            mask |= UPSET_BIT_UNKNOWN;
        }
        return mask;
    }

    public static UpSetCoOccurrenceData finalizeUpSetData(long[] countsByMask, long totalOccupancies) {
        if (totalOccupancies <= 0L) {
            return UpSetCoOccurrenceData.empty();
        }

        long[] setTotals = new long[UPSET_CANONICAL_SETS.size()];
        for (int mask = 1; mask < 128; mask++) {
            long c = countsByMask[mask];
            if (c <= 0L) {
                continue;
            }
            for (int bit = 0; bit < UPSET_CANONICAL_SETS.size(); bit++) {
                if ((mask & (1 << bit)) != 0) {
                    setTotals[bit] += c;
                }
            }
        }

        List<Integer> sortedSetIndices = new ArrayList<>(UPSET_CANONICAL_SETS.size());
        for (int i = 0; i < UPSET_CANONICAL_SETS.size(); i++) {
            sortedSetIndices.add(i);
        }
        sortedSetIndices.sort((a, b) -> {
            boolean aPop = setTotals[a] > 0L;
            boolean bPop = setTotals[b] > 0L;
            if (aPop != bPop) {
                return aPop ? -1 : 1;
            }
            int cmp = Long.compare(setTotals[b], setTotals[a]);
            if (cmp != 0) {
                return cmp;
            }
            if ((a == 5) != (b == 5)) {
                return a == 5 ? -1 : 1;
            }
            return Integer.compare(a, b);
        });

        List<UpSetSetTotal> orderedSets = new ArrayList<>(UPSET_CANONICAL_SETS.size());
        for (int idx : sortedSetIndices) {
            String name = UPSET_CANONICAL_SETS.get(idx);
            orderedSets.add(new UpSetSetTotal(name, setTotals[idx], idx == 5));
        }

        List<UpSetIntersection> intersections = new ArrayList<>();
        for (int mask = 1; mask < 128; mask++) {
            long c = countsByMask[mask];
            if (c <= 0L) {
                continue;
            }
            List<String> active = new ArrayList<>();
            for (int idx : sortedSetIndices) {
                if ((mask & (1 << idx)) != 0) {
                    active.add(UPSET_CANONICAL_SETS.get(idx));
                }
            }
            boolean snmPresent = (mask & UPSET_BIT_SNM) != 0;
            double pct = (c * 100.0) / totalOccupancies;
            intersections.add(new UpSetIntersection(active, c, snmPresent, pct));
        }

        intersections.sort((a, b) -> {
            int cmp = Long.compare(b.count(), a.count());
            if (cmp != 0) {
                return cmp;
            }
            if (a.snmPresent() != b.snmPresent()) {
                return a.snmPresent() ? -1 : 1;
            }
            return Integer.compare(b.activeSets().size(), a.activeSets().size());
        });

        return new UpSetCoOccurrenceData(totalOccupancies, orderedSets, intersections);
    }

    public static void writeUpSetJson(JsonWriter jw, UpSetCoOccurrenceData data) throws IOException {
        UpSetCoOccurrenceData safe = data != null ? data : UpSetCoOccurrenceData.empty();
        jw.name("upSetCoOccurrence").beginObject();
        jw.name("totalOccupancies").value(safe.totalAlarmingOccupancies());
        jw.name("sets").beginArray();
        for (UpSetSetTotal set : safe.sets()) {
            jw.beginObject();
            jw.name("name").value(set.name());
            jw.name("count").value(set.count());
            jw.name("snm").value(set.snm());
            jw.endObject();
        }
        jw.endArray();
        jw.name("intersections").beginArray();
        for (UpSetIntersection inter : safe.intersections()) {
            int mask = 0;
            for (String s : inter.activeSets()) {
                int bitIdx = UPSET_CANONICAL_SETS.indexOf(s);
                if (bitIdx >= 0) {
                    mask |= (1 << bitIdx);
                }
            }
            jw.beginObject();
            jw.name("mask").value(mask);
            jw.name("sets").beginArray();
            for (String s : inter.activeSets()) {
                jw.value(s);
            }
            jw.endArray();
            jw.name("activeSets").beginArray();
            for (String s : inter.activeSets()) {
                jw.value(s);
            }
            jw.endArray();
            jw.name("label").value(String.join(" + ", inter.activeSets()));
            jw.name("count").value(inter.count());
            jw.name("snmPresent").value(inter.snmPresent());
            jw.name("percentPct").value(XlsxWorkbookWriter.roundTwoDecimals(inter.percentOfTotal()));
            jw.endObject();
        }
        jw.endArray();
        jw.endObject();
    }

    public static XlsxWorkbookWriter.SheetSpec buildUpSetXlsxSheet(UpSetCoOccurrenceData data) {
        UpSetCoOccurrenceData safe = data != null ? data : UpSetCoOccurrenceData.empty();
        List<List<XlsxWorkbookWriter.CellValue>> rows = new ArrayList<>(safe.intersections().size());
        int rank = 1;
        for (UpSetIntersection inter : safe.intersections()) {
            rows.add(List.of(
                    XlsxWorkbookWriter.CellValue.integer(rank++),
                    XlsxWorkbookWriter.CellValue.text(String.join(" + ", inter.activeSets())),
                    XlsxWorkbookWriter.CellValue.integer(inter.activeSets().size()),
                    XlsxWorkbookWriter.CellValue.text(inter.snmPresent() ? "YES (SNM)" : "No"),
                    XlsxWorkbookWriter.CellValue.integer(inter.count()),
                    XlsxWorkbookWriter.CellValue.decimal(inter.percentOfTotal())
            ));
        }
        return new XlsxWorkbookWriter.SheetSpec(
                "Alarm Co-Occurrence",
                List.of("Rank", "Alarm & Category Combination", "Category Count", "SNM Present", "Occupancies", "Percent (%)"),
                List.of(10.0, 38.0, 16.0, 16.0, 16.0, 14.0),
                rows,
                true
        );
    }

    private static final String[] SPECTROSCOPIC_FILE_SUFFIXES = {
            ".spe", ".n42", ".n42.xml", ".xml", ".spc", ".chn",
            ".pcf", ".cnf", ".tka", ".mca", ".phd", ".lzs", ".mps", ".aram"
    };

    public static boolean isSpectroscopicFilePath(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        int end = path.length();
        int qIdx = path.indexOf('?');
        if (qIdx >= 0 && qIdx < end) {
            end = qIdx;
        }
        int hIdx = path.indexOf('#');
        if (hIdx >= 0 && hIdx < end) {
            end = hIdx;
        }
        while (end > 0 && Character.isWhitespace(path.charAt(end - 1))) {
            end--;
        }
        int start = 0;
        while (start < end && Character.isWhitespace(path.charAt(start))) {
            start++;
        }
        int len = end - start;
        if (len < 4) {
            return false;
        }
        for (String suffix : SPECTROSCOPIC_FILE_SUFFIXES) {
            int sLen = suffix.length();
            if (len > sLen && path.regionMatches(true, end - sLen, suffix, 0, sLen)) {
                return true;
            }
        }
        if (len > 15 && path.regionMatches(true, end - 4, ".txt", 0, 4)) {
            int slashIdx = Math.max(path.lastIndexOf('/', end - 1), path.lastIndexOf('\\', end - 1));
            int nameStart = slashIdx >= start ? slashIdx + 1 : start;
            return (end - nameStart) > 15 && path.regionMatches(true, nameStart, "foreground-", 0, 11);
        }
        return false;
    }

    public static boolean hasSpectroscopicAttachment(AdjudicationDetailRecord rec) {
        if (rec == null || rec.filePaths() == null || rec.filePaths().isEmpty()) {
            return false;
        }
        for (String fp : rec.filePaths()) {
            if (isSpectroscopicFilePath(fp)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isSpectroscopicSecondaryRecord(AdjudicationDetailRecord rec) {
        if (rec == null) {
            return false;
        }
        return "COMPLETED".equalsIgnoreCase(rec.secondaryInspectionStatus())
                && hasSpectroscopicAttachment(rec);
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
