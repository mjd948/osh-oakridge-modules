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

import com.botts.impl.service.oscar.OSCARServiceModule;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.datastore.command.CommandFilter;
import org.sensorhub.api.datastore.command.CommandStatusFilter;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.obs.ObsFilter;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;

public class Utils {

    public static String gammaNeutronAlarmCQL = "gammaAlarm = true AND neutronAlarm = true";
    public static String gammaAlarmCQL = "gammaAlarm = true AND neutronAlarm = false";
    public static String neutronAlarmCQL = "gammaAlarm = false AND neutronAlarm = true";
    public static String anyOccupancyAlarmCQL = "gammaAlarm = true OR neutronAlarm = true";
    public static String faultCQL = "alarmState = 'Fault - Neutron High' OR alarmState = 'Fault - Gamma Low' OR alarmState = 'Fault - Gamma High' OR alarmState = 'Fault - Extended Occupancy'";
    public static String gammaFaultCQL = "alarmState = 'Fault - Gamma Low' OR alarmState = 'Fault - Gamma High'";
    public static String gammaHighFaultCQL = "alarmState = 'Fault - Gamma High'";
    public static String gammaLowFaultCQL = "alarmState = 'Fault - Gamma Low'";
    public static String neutronFaultCQL = "alarmState = 'Fault - Neutron High'";
    public static String extendedOccupancyFaultCQL = "alarmState = 'Fault - Extended Occupancy'";
    public static String tamperCQL = "tamperStatus = true";
    public static String emlSuppressedCQL = "result = 'RELEASE' OR result = 1";

    public static long calcEMLAlarmRate(long emlSuppCount, long alarmCount) {
        if (emlSuppCount + alarmCount == 0) {
            return 0;
        }
        return Math.round(calcEMLAlarmRatePct(emlSuppCount, alarmCount));
    }

    public static long calculateAlarmingOccRate(long alarmCount, long occupancyCount) {
        if (occupancyCount == 0) {
            return 0;
        }
        return Math.round(calculateAlarmingOccRatePct(alarmCount, occupancyCount));
    }

    public static double calcEMLAlarmRatePct(long emlSuppCount, long alarmCount) {
        if (emlSuppCount <= 0) {
            return 0.0;
        }
        long denom = Math.max(alarmCount, emlSuppCount);
        if (denom <= 0) {
            return 0.0;
        }
        return (emlSuppCount * 100.0) / denom;
    }

    public static double calculateAlarmingOccRatePct(long alarmCount, long occupancyCount) {
        if (occupancyCount <= 0) {
            return 0.0;
        }
        return (alarmCount * 100.0) / occupancyCount;
    }

    public static String formatPercentage(double percentage) {
        if (!Double.isFinite(percentage) || percentage <= 0.0) {
            return "0.00%";
        }
        return String.format(Locale.US, "%.2f%%", percentage);
    }

    /**
     * Resolves the human-readable site label for PDF report headers, banners, and footers:
     * prefers the configured {@code nodeName} when non-blank, falling back to {@code nodeId}
     * and finally {@code "oscar-node"}. JSON {@code nodeId} fields and report filename slugs
     * continue using the raw {@code nodeId} for backwards compatibility.
     */
    public static String resolveSiteDisplayLabel(OSCARServiceModule module) {
        if (module != null && module.getConfiguration() != null) {
            String nodeName = module.getConfiguration().nodeName;
            if (nodeName != null && !nodeName.isBlank()) {
                return nodeName.trim();
            }
            String nodeId = module.getConfiguration().nodeId;
            if (nodeId != null && !nodeId.isBlank()) {
                return nodeId.trim();
            }
        }
        return "oscar-node";
    }

    public static long countObservations(OSCARServiceModule module, String cqlValue, Instant begin, Instant end, String... observedProperties) {
        return countObservationsForLanes(module, null, cqlValue, begin, end, observedProperties);
    }

    public static long countObservationsForLanes(OSCARServiceModule module, String laneUIDs, String cqlValue,
                                                 Instant begin, Instant end, String... observedProperties) {
        DataStreamFilter.Builder dataStreamFilter = new DataStreamFilter.Builder()
                .withObservedProperties(observedProperties);

        String[] scopedLaneUIDs = parseLaneUIDs(laneUIDs);
        if (scopedLaneUIDs.length > 0) {
            dataStreamFilter.withSystems()
                    .withUniqueIDs(scopedLaneUIDs)
                    .includeMembers(true)
                    .done();
        }

        ObsFilter.Builder builder = new ObsFilter.Builder()
                .withDataStreams(dataStreamFilter.build());
        applyResultAndPaddedPhenomenonTime(builder, begin, end);

        if (cqlValue != null && !cqlValue.isBlank()) {
            builder.withCQLFilter(cqlValue);
        }

        return module.getParentHub().getDatabaseRegistry().getFederatedDatabase().getObservationStore().countMatchingEntries(builder.build());
    }

    private static final Instant MAX_SAFE_COMMAND_INSTANT = Instant.parse("2999-12-31T23:59:59Z");
    private static final long PHENOMENON_LOOKBACK_PAD_SECONDS = 86_400L;
    private static final long PHENOMENON_LOOKAHEAD_PAD_SECONDS = 3_600L;

    private static void applyResultAndPaddedPhenomenonTime(ObsFilter.Builder builder, Instant begin, Instant end) {
        if (begin != null && end != null) {
            builder.withResultTimeDuring(begin, end);
            Instant phenStart = begin.isBefore(Instant.EPOCH.plusSeconds(PHENOMENON_LOOKBACK_PAD_SECONDS))
                    ? Instant.EPOCH
                    : begin.minusSeconds(PHENOMENON_LOOKBACK_PAD_SECONDS);
            Instant phenEnd = end.isAfter(MAX_SAFE_COMMAND_INSTANT.minusSeconds(PHENOMENON_LOOKAHEAD_PAD_SECONDS))
                    ? (end.isAfter(MAX_SAFE_COMMAND_INSTANT) ? MAX_SAFE_COMMAND_INSTANT : end)
                    : end.plusSeconds(PHENOMENON_LOOKAHEAD_PAD_SECONDS);
            builder.withPhenomenonTimeDuring(phenStart, phenEnd);
        }
    }

    private static CommandFilter buildDateBoundedLaneCommandFilter(String laneUID, Instant begin, Instant end) {
        CommandFilter.Builder cmdFilter = new CommandFilter.Builder()
                .withSystems().withUniqueIDs(laneUID).done();
        if (begin != null && end != null) {
            Instant issueStart = begin.isBefore(Instant.EPOCH.plusSeconds(86_400L))
                    ? Instant.EPOCH
                    : begin.minusSeconds(86_400L);
            Instant issueEnd = end.isAfter(MAX_SAFE_COMMAND_INSTANT.minusSeconds(3_600L))
                    ? (end.isAfter(MAX_SAFE_COMMAND_INSTANT) ? MAX_SAFE_COMMAND_INSTANT : end)
                    : end.plusSeconds(3_600L);
            cmdFilter.withIssueTimeDuring(issueStart, issueEnd);
        }
        return cmdFilter.build();
    }

    public static long countStatusResults(String laneUID, OSCARServiceModule module, Predicate<ICommandStatus> valuePredicate, Instant begin, Instant end) {
        CommandStatusFilter.Builder statusFilter = new CommandStatusFilter.Builder()
                .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                .withValuePredicate(valuePredicate)
                .withCommands(buildDateBoundedLaneCommandFilter(laneUID, begin, end));
        if (begin != null && end != null) {
            statusFilter.withReportTimeDuring(begin, end);
        }
        try (var stream = module.getParentHub().getDatabaseRegistry().getFederatedDatabase()
                .getCommandStatusStore().select(statusFilter.build())) {
            return stream.count();
        }
    }

    // suppressed : RPM Gamma Alert = true but the EML Gamma Alert = false (release)
    // so count how many times the RPM had a true alarm but the EML decided it was false

    public static long countObservationsFromLane(String laneUID, OSCARServiceModule module, String cqlValue, Instant begin, Instant end, String... observedProperties) {
        ObsFilter.Builder builder = new ObsFilter.Builder()
                .withDataStreams(new DataStreamFilter.Builder()
                        .withSystems().withUniqueIDs(laneUID).includeMembers(true).done()
                        .withObservedProperties(observedProperties)
                        .build());
        applyResultAndPaddedPhenomenonTime(builder, begin, end);

        if (cqlValue != null && !cqlValue.isBlank()) {
            builder.withCQLFilter(cqlValue);
        }

        return module.getParentHub().getDatabaseRegistry().getFederatedDatabase().getObservationStore().countMatchingEntries(builder.build());
    }

    /**
     * @deprecated Executes one datastore count query per day in the requested window.
     *             Use {@link ReportDataAggregator#aggregateDailyEventMetrics} for single-pass
     *             date-bounded aggregation across multi-year windows.
     */
    @Deprecated
    public static Map<Instant, Long> countObservationsByDay(OSCARServiceModule module, String cqlValue, Instant startDate, Instant endDate, String... observedProperties) {
        return countObservationsByDayForLanes(module, null, cqlValue, startDate, endDate, observedProperties);
    }

    /**
     * @deprecated Executes one datastore count query per day in the requested window.
     *             Use {@link ReportDataAggregator#aggregateDailyEventMetrics} for single-pass
     *             date-bounded aggregation across multi-year windows.
     */
    @Deprecated
    public static Map<Instant, Long> countObservationsByDayForLanes(OSCARServiceModule module, String laneUIDs,
                                                                    String cqlValue, Instant startDate,
                                                                    Instant endDate, String... observedProperties) {
        Map<Instant, Long> result = new LinkedHashMap<>();

        var start = startDate;
        var end = endDate;

        while (start.isBefore(end)) {
            Instant currentDay = start;
            Instant endOfCurrentDay = currentDay.plus(1, ChronoUnit.DAYS);

            if (endOfCurrentDay.isAfter(end)) {
                endOfCurrentDay = end;
            }

            long count = countObservationsForLanes(
                    module, laneUIDs, cqlValue, currentDay, endOfCurrentDay, observedProperties);

            result.put(currentDay, count);

            start = endOfCurrentDay;
        }

        return result;
    }

    public static String[] parseLaneUIDs(String laneUIDs) {
        if (laneUIDs == null || laneUIDs.isBlank() || laneUIDs.equals("NONE")) {
            return new String[0];
        }

        return Arrays.stream(laneUIDs.split(","))
                .map(String::trim)
                .filter(value -> !value.isBlank() && !value.equalsIgnoreCase("NONE"))
                .distinct()
                .toArray(String[]::new);
    }

    public static Stream<ICommandStatus> streamCommandStatus(OSCARServiceModule module, String laneUID, Instant begin, Instant end) {
        CommandStatusFilter.Builder statusFilter = new CommandStatusFilter.Builder()
                .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                .withCommands(buildDateBoundedLaneCommandFilter(laneUID, begin, end));
        if (begin != null && end != null) {
            statusFilter.withReportTimeDuring(begin, end);
        }
        return module.getParentHub().getDatabaseRegistry().getFederatedDatabase()
                .getCommandStatusStore().select(statusFilter.build());
    }

    public static Iterator<ICommandStatus> queryCommandStatus(OSCARServiceModule module, String laneUID, Instant begin, Instant end) {
        try (var stream = streamCommandStatus(module, laneUID, begin, end)) {
            return stream.toList().iterator();
        }
    }
}
