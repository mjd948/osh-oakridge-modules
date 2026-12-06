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

package com.botts.impl.service.oscar.diagnostics.health;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shared domain enums, bounded hourly rollup schemas, live event records, and REST/report DTOs
 * for OSCAR v4.1.0 Predictive Subsystem Health ("Long-Term Status of Health").
 */
public final class SubsystemHealthModels {

    private SubsystemHealthModels() {
    }

    public enum DiagnosticDomain {
        SENSORS,
        NETWORK,
        HOST
    }

    public enum Severity {
        OK(0),
        ADVISORY(1),
        MAINTENANCE(2),
        CRITICAL(3);

        private final int rank;

        Severity(int rank) {
            this.rank = rank;
        }

        public int rank() {
            return rank;
        }

        public static Severity max(Severity a, Severity b) {
            if (a == null) {
                return b != null ? b : OK;
            }
            if (b == null) {
                return a;
            }
            return a.rank >= b.rank ? a : b;
        }
    }

    public enum SubsystemType {
        GAMMA,
        NEUTRON,
        TAMPER,
        OCCUPANCY,
        CAMERA,
        MOBILE,
        NETWORK,
        STORAGE,
        UPS
    }

    public enum IndicatorState {
        ACTIVE,
        DEFERRED_MAINTENANCE,
        SNOOZED,
        DISMISSED_AT_BASELINE,
        RESOLVED
    }

    public enum AckAction {
        SNOOZE_24H,
        SNOOZE_7D,
        SNOOZE_30D,
        DEFER_FOR_MAINTENANCE,
        DISMISS_AT_BASELINE,
        RESOLVE,
        REOPEN;

        public static AckAction parse(String raw) {
            if (raw == null || raw.isBlank()) {
                throw new IllegalArgumentException("Acknowledge action is required");
            }
            return AckAction.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        }
    }

    public enum AnnotationScopeType {
        LANE,
        MOBILE,
        NETWORK,
        HOST;

        public static AnnotationScopeType parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return LANE;
            }
            return AnnotationScopeType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        }
    }

    public enum ServiceCategory {
        HARDWARE_REPLACE,
        CALIBRATION,
        CLEANING_ALIGNMENT,
        NETWORK_FIX,
        FIRMWARE_UPDATE,
        OTHER;

        public static ServiceCategory parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return OTHER;
            }
            return ServiceCategory.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        }
    }

    /**
     * Complete catalog of 20 OSCAR v4.1+ Predictive Subsystem Health Diagnostic Trouble Codes (DTCs).
     */
    public enum DtcCode {
        DIAG_GAMMA_DIURNAL("DIAG-GAMMA-DIURNAL", DiagnosticDomain.SENSORS, Severity.MAINTENANCE, SubsystemType.GAMMA),
        DIAG_GAMMA_DRIFT("DIAG-GAMMA-DRIFT", DiagnosticDomain.SENSORS, Severity.ADVISORY, SubsystemType.GAMMA),
        DIAG_GAMMA_ALIGNMENT("DIAG-GAMMA-ALIGNMENT", DiagnosticDomain.SENSORS, Severity.MAINTENANCE, SubsystemType.GAMMA),
        DIAG_GAMMA_HV_SHORT("DIAG-GAMMA-HV-SHORT", DiagnosticDomain.SENSORS, Severity.MAINTENANCE, SubsystemType.GAMMA),
        DIAG_GAMMA_SUPPRESSION("DIAG-GAMMA-SUPPRESSION", DiagnosticDomain.SENSORS, Severity.ADVISORY, SubsystemType.GAMMA),
        DIAG_GAMMA_HIGH_REPEAT("DIAG-GAMMA-HIGH-REPEAT", DiagnosticDomain.SENSORS, Severity.ADVISORY, SubsystemType.GAMMA),
        DIAG_NEUTRON_CORONA("DIAG-NEUTRON-CORONA", DiagnosticDomain.SENSORS, Severity.MAINTENANCE, SubsystemType.NEUTRON),
        DIAG_NEUTRON_DRIFT("DIAG-NEUTRON-DRIFT", DiagnosticDomain.SENSORS, Severity.ADVISORY, SubsystemType.NEUTRON),
        DIAG_RF_GAMMA_NEUTRON("DIAG-RF-GAMMA-NEUTRON", DiagnosticDomain.SENSORS, Severity.MAINTENANCE, SubsystemType.NEUTRON),
        DIAG_WEATHER_RAINFALL("DIAG-WEATHER-RAINFALL", DiagnosticDomain.SENSORS, Severity.ADVISORY, SubsystemType.GAMMA),
        DIAG_TAMPER_FLAP("DIAG-TAMPER-FLAP", DiagnosticDomain.SENSORS, Severity.ADVISORY, SubsystemType.TAMPER),
        DIAG_POWER_LOSS_TAMPER("DIAG-POWER-LOSS-TAMPER", DiagnosticDomain.HOST, Severity.CRITICAL, SubsystemType.UPS),
        DIAG_OCC_SPEED_ANOMALY("DIAG-OCC-SPEED-ANOMALY", DiagnosticDomain.SENSORS, Severity.ADVISORY, SubsystemType.OCCUPANCY),
        DIAG_CAM_OPTICS_OCR("DIAG-CAM-OPTICS-OCR", DiagnosticDomain.SENSORS, Severity.MAINTENANCE, SubsystemType.CAMERA),
        DIAG_MOBILE_STAB_BATT("DIAG-MOBILE-STAB-BATT", DiagnosticDomain.SENSORS, Severity.ADVISORY, SubsystemType.MOBILE),
        DIAG_NET_CORRELATED_DROP("DIAG-NET-CORRELATED-DROP", DiagnosticDomain.NETWORK, Severity.MAINTENANCE, SubsystemType.NETWORK),
        DIAG_HOST_STORAGE_THERMAL("DIAG-HOST-STORAGE-THERMAL", DiagnosticDomain.HOST, Severity.MAINTENANCE, SubsystemType.STORAGE),
        DIAG_UPS_POWER_QUALITY("DIAG-UPS-POWER-QUALITY", DiagnosticDomain.HOST, Severity.MAINTENANCE, SubsystemType.UPS),
        DIAG_CONFIG_OR_REBOOT("DIAG-CONFIG-OR-REBOOT", DiagnosticDomain.SENSORS, Severity.ADVISORY, SubsystemType.GAMMA),
        DIAG_GAMMA_SEASONAL("DIAG-GAMMA-SEASONAL", DiagnosticDomain.SENSORS, Severity.ADVISORY, SubsystemType.GAMMA);

        private final String code;
        private final DiagnosticDomain domain;
        private final Severity defaultSeverity;
        private final SubsystemType subsystemType;

        DtcCode(String code, DiagnosticDomain domain, Severity defaultSeverity, SubsystemType subsystemType) {
            this.code = code;
            this.domain = domain;
            this.defaultSeverity = defaultSeverity;
            this.subsystemType = subsystemType;
        }

        public String code() {
            return code;
        }

        public DiagnosticDomain domain() {
            return domain;
        }

        public Severity defaultSeverity() {
            return defaultSeverity;
        }

        public SubsystemType subsystemType() {
            return subsystemType;
        }

        public static DtcCode fromCode(String code) {
            if (code == null) {
                return null;
            }
            String norm = code.trim().toUpperCase(Locale.ROOT);
            for (DtcCode dtc : values()) {
                if (dtc.code.equals(norm) || dtc.name().equals(norm)) {
                    return dtc;
                }
            }
            return null;
        }
    }

    public static long truncateToUtcHourSec(Instant instant) {
        long epochSec = instant != null ? instant.getEpochSecond() : 0L;
        return Math.floorDiv(epochSec, 3600L) * 3600L;
    }

    public static String hourIso(long bucketHourEpochSec) {
        return Instant.ofEpochSecond(bucketHourEpochSec).toString();
    }

    public record FaultTick(
            String timestampUtc,
            String category,
            String severity
    ) {}

    public record DisconnectEvent(
            long epochMillis,
            String laneUid,
            String laneLabel,
            long durationSeconds
    ) {}

    public record TamperEvent(
            long epochMillis,
            String laneUid,
            String laneLabel,
            long dwellSeconds
    ) {}

    /**
     * Compact, bounded hourly lane rollup persisted as one line inside
     * {@code <stateDir>/subsystem-health/rollups/lanes/YYYY-MM.ndjson.gz}.
     */
    public static final class LaneHourRollup {
        public long bucketHourEpochSec;
        public String bucketHourUtc;
        public String laneUid;
        public String laneLabel;
        public String equipmentFamily;
        public String driverModel;
        public String operationalView;

        // Gamma totals
        public long gammaSampleCount;
        public double gammaBgMean;
        public double gammaBgP50;
        public double gammaBgP95;
        public double gammaBgMin;
        public double gammaBgMax;
        public double gammaBgVariance;
        public double gammaFanoRatio;

        // Optional 4-channel gamma arrays (g1..g4)
        public double[] gammaChannelMeans;
        public double[] gammaChannelMin;
        public double[] gammaChannelMax;
        public double[] gammaChannelFano;
        public int[] gammaChannelBidirectionalSpikes;

        // Neutron totals
        public long neutronSampleCount;
        public double neutronBgMean;
        public double neutronBgP50;
        public double neutronBgP95;
        public double neutronBgMax;
        public double neutronBgVariance;
        public double neutronFanoRatio;

        // Optional 4-channel neutron arrays (n1..n4)
        public double[] neutronChannelMeans;
        public double[] neutronChannelMax;
        public int[] neutronChannelSpikes;

        // Faults, background suppression & crosstalk
        public int gammaHighCount;
        public int gammaLowCount;
        public int neutronHighCount;
        public int gammaHighQuickRecoveryCount;
        public int subThresholdGammaAlarmCount;
        public int bgSuppressionDipCount;
        public int masterOnlyGammaInducedNeutronAlarms;

        // Occupancy & speed
        public int occupancyCount;
        public int gammaAlarmCount;
        public int neutronAlarmCount;
        public int gammaAndNeutronAlarmCount;
        public int ghostOccupancyLt1s;
        public int speedSampleCount;
        public int speedMissingOrZero;
        public int speedArtifactGt100Count;
        public int speedAbove8KphCount;
        public Double speedModeKph;

        // Tamper & backup-battery survival during AC outage
        public int tamperTransitionCount;
        public int tamperActiveSeconds;
        public Double tamperMedianDwellSec;
        public Double tamperToOfflineMinutes;

        // Setup / controller reboot, parameter change, detector-mask & clock-skew observables
        public int unexpectedPowerCycleCount;
        public int setupConfigChangeCount;
        public int detectorDisabledMaskChanged;
        public String latestDetectorMask;
        public String setupChangeSummary;
        public Double controllerClockSkewMinutes;

        // Availability, camera, OCR & WebRelay
        public int rpmDisconnectCount;
        public int rpmOfflineSeconds;
        public int cameraDisconnectCount;
        public int cameraOfflineSeconds;
        public Double nightLowLumaPct;
        public int ocrAttemptCount;
        public int ocrSuccessCount;
        public Double ocrConfidenceP50;
        public int webrelayErrorCount;

        // Bounded fault tick summary for trend barcode (max 16 per lane-hour)
        public List<FaultTick> faultTicks;

        public LaneHourRollup() {
        }

        public double speedMissingRatio() {
            if (occupancyCount <= 0) {
                return 0.0;
            }
            return Math.min(1.0, Math.max(0.0, (double) speedMissingOrZero / (double) occupancyCount));
        }

        public Map<String, Object> toTrendPointMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("bucketHourUtc", bucketHourUtc != null ? bucketHourUtc : hourIso(bucketHourEpochSec));
            map.put("gammaBgMean", round2(gammaBgMean));
            map.put("gammaBgP50", round2(gammaBgP50));
            map.put("gammaBgP95", round2(gammaBgP95));
            map.put("gammaFanoRatio", round3(gammaFanoRatio));
            if (gammaChannelMeans != null && gammaChannelMeans.length == 4) {
                map.put("gammaChannelMeans", toRoundedList(gammaChannelMeans));
            }
            map.put("neutronBgMean", round3(neutronBgMean));
            if (neutronChannelMeans != null && neutronChannelMeans.length == 4) {
                map.put("neutronChannelMeans", toRoundedList(neutronChannelMeans));
            }
            map.put("occupancyCount", occupancyCount);
            map.put("gammaAlarmCount", gammaAlarmCount);
            map.put("neutronAlarmCount", neutronAlarmCount);
            map.put("speedModeKph", speedModeKph != null ? round1(speedModeKph) : null);
            map.put("speedMissingRatio", round3(speedMissingRatio()));
            map.put("tamperTransitionCount", tamperTransitionCount);
            map.put("gammaHighCount", gammaHighCount);
            map.put("rpmOfflineSeconds", rpmOfflineSeconds);
            map.put("cameraOfflineSeconds", cameraOfflineSeconds);
            map.put("ocrConfidenceP50", ocrConfidenceP50 != null ? round3(ocrConfidenceP50) : null);
            return map;
        }
    }

    /**
     * Lightweight, immutable monthly seasonal summary (~200 bytes/entry per lane-month) cached per
     * closed {@code YYYY-MM.ndjson.gz} shard so 10-year (120-month) multi-year seasonal and
     * Year-over-Year stability diagnostics run in {@code O(1)} RAM without loading raw hourly rollups.
     */
    public record LaneMonthSeasonalSummary(
            String monthKey,
            int year,
            int monthOfYear,
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String driverModel,
            String operationalView,
            int cleanHourCount,
            Double gammaBgMedian,
            double[] gammaChannelMedians,
            int quietHourCount,
            Double quietGammaBgMedian,
            Double quietGammaFanoMedian,
            int peakHourCount,
            Double peakGammaBgMedian,
            Double peakGammaFanoMedian,
            Double peakToQuietDeltaPct,
            Double gammaFanoMedian,
            Double worstChannelFanoMedian,
            Integer worstChannelIndex,
            int neutronHourCount,
            Double neutronBgMedian,
            Double neutronFanoMedian
    ) {
        public LaneMonthSeasonalSummary {
            gammaChannelMedians = gammaChannelMedians != null ? gammaChannelMedians.clone() : null;
        }

        public LaneMonthSeasonalSummary(
                String monthKey,
                int year,
                int monthOfYear,
                String laneUid,
                String laneLabel,
                int cleanHourCount,
                Double gammaBgMedian,
                double[] gammaChannelMedians,
                int quietHourCount,
                Double quietGammaBgMedian,
                Double quietGammaFanoMedian,
                int peakHourCount,
                Double peakGammaBgMedian,
                Double peakGammaFanoMedian,
                Double peakToQuietDeltaPct,
                Double gammaFanoMedian,
                Double worstChannelFanoMedian,
                Integer worstChannelIndex,
                int neutronHourCount,
                Double neutronBgMedian,
                Double neutronFanoMedian
        ) {
            this(
                    monthKey,
                    year,
                    monthOfYear,
                    laneUid,
                    laneLabel,
                    "GENERIC_RPM",
                    null,
                    null,
                    cleanHourCount,
                    gammaBgMedian,
                    gammaChannelMedians,
                    quietHourCount,
                    quietGammaBgMedian,
                    quietGammaFanoMedian,
                    peakHourCount,
                    peakGammaBgMedian,
                    peakGammaFanoMedian,
                    peakToQuietDeltaPct,
                    gammaFanoMedian,
                    worstChannelFanoMedian,
                    worstChannelIndex,
                    neutronHourCount,
                    neutronBgMedian,
                    neutronFanoMedian
            );
        }

        @Override
        public double[] gammaChannelMedians() {
            return gammaChannelMedians != null ? gammaChannelMedians.clone() : null;
        }
    }

    /**
     * Compact, immutable monthly operational analytics summary persisted per closed
     * {@code YYYY-MM.ndjson.gz} shard inside {@code operational-analytics-cache.v1.json.gz} so
     * 10-year (120-month) throughput, alarm, SLA uptime, 24x7 shift heatmap, and speed compliance
     * analytics run in sub-100ms and {@code O(1)} heap memory without hydrating raw hourly shards.
     */
    public record LaneMonthOperationalSummary(
            String monthKey,
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            int hourCount,
            int occupancyCount,
            int gammaAlarmCount,
            int neutronAlarmCount,
            int gammaAndNeutronAlarmCount,
            int ghostOccupancyLt1s,
            int gammaHighCount,
            int gammaLowCount,
            int neutronHighCount,
            int tamperTransitionCount,
            long rpmOfflineSeconds,
            long cameraOfflineSeconds,
            int rpmDisconnectCount,
            int cameraDisconnectCount,
            int speedSampleCount,
            int speedMissingOrZero,
            int speedArtifactGt100Count,
            int speedAbove8KphCount,
            int speedModalAbove8KphSampleCount,
            int speedLegacyFallbackAbove8KphCount,
            int speedExactBucketCount,
            int speedLegacyFallbackBucketCount,
            Map<Integer, Integer> speedModeHistogram,
            int[] dowHourOccupancies,
            int[] dowHourAlarms
    ) {
        public LaneMonthOperationalSummary {
            if (speedModeHistogram != null && !speedModeHistogram.isEmpty()) {
                Map<Integer, Integer> copy = new LinkedHashMap<>();
                for (Map.Entry<Integer, Integer> e : speedModeHistogram.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null
                            && e.getKey() >= 1 && e.getKey() <= 100 && e.getValue() > 0) {
                        copy.put(e.getKey(), e.getValue());
                    }
                }
                speedModeHistogram = Collections.unmodifiableMap(copy);
            } else {
                speedModeHistogram = Map.of();
            }
            dowHourOccupancies = dowHourOccupancies != null && dowHourOccupancies.length == 168
                    ? dowHourOccupancies.clone()
                    : new int[168];
            dowHourAlarms = dowHourAlarms != null && dowHourAlarms.length == 168
                    ? dowHourAlarms.clone()
                    : new int[168];
        }

        @Override
        public int[] dowHourOccupancies() {
            return dowHourOccupancies.clone();
        }

        @Override
        public int[] dowHourAlarms() {
            return dowHourAlarms.clone();
        }
    }

    /**
     * Compact hourly rollup for mobile spectroscopic units (RS-350, Kromek D5, etc.).
     */
    public static final class MobileHourRollup {
        public long bucketHourEpochSec;
        public String bucketHourUtc;
        public String deviceUid;
        public String label;
        public String deviceModel;
        public String firmwareVersion;
        public String equipmentFamily;

        public Double batteryChargeMinPct;
        public Double batteryChargeMaxPct;
        public Double estimatedFullRuntimeMin;
        public Double coldStartStabP50Sec;
        public Double coldStartStabP95Sec;
        public int stabilizationLockLossCount;
        public Double k40PeakDriftPct;
        public Double energyResolutionFwhmPct;
        public Double rtcClockSkewMaxSec;
        public int gpsFixSamples;
        public int gpsFixLostSamples;
        public int disconnectCount;
        public int offlineSeconds;

        public MobileHourRollup() {
        }

        public double gpsFixLossPct() {
            if (gpsFixSamples <= 0) {
                return 0.0;
            }
            return (100.0 * gpsFixLostSamples) / (double) gpsFixSamples;
        }
    }

    /**
     * Compact hourly rollup for host server SMART, thermal, disk, NIC, NTP, TLS, UPS,
     * Cargo UFF SMB, tunnel/peer health, and JVM engine vitals.
     */
    public static final class HostHourRollup {
        public long bucketHourEpochSec;
        public String bucketHourUtc;
        public String osFamily;
        public String ssdModel;

        public Double nvmeWearPctUsed;
        public Double nvmeAvailableSparePct;
        public Long nvmeMediaErrors;
        public Long nvmeUnsafeShutdowns;
        public Double nvmeTempCMax;
        public Double nvmeProjectedEnduranceYrs;
        public Double usbBackupWearPctUsed;
        public Double hoursSinceVerifiedBackup;
        public Boolean backupEnabled;

        public Double diskUsedPct;
        public Long diskUsedBytes;
        public Long diskTotalBytes;

        public Double cpuTempCMax;
        public int cpuThermalThrottleDelta;
        public Long cpuThermalThrottleCount;

        public Integer nicLinkSpeedMbps;
        public long nicRxTxErrorsDelta;
        public long nicRxDroppedDelta;
        public long nicCarrierChangesDelta;
        public Double ntpMaxOffsetMs;
        public Boolean ntpSynced;
        public Integer tlsCertDaysRemaining;

        public String upsStatus;
        public int upsOnBatteryEvents;
        public int upsBrownoutCount;
        public boolean upsReplaceBattery;
        public Double upsFullChargeRuntimeMin;
        public Double upsInputVoltageMin;

        public int uffSmbErrorCount;
        public Double uffSmbLatencyP95Ms;
        public int tunnelDisconnectCount;

        public Double jvmHeapUsedPct;
        public Long jvmGcPauseMs;
        public Integer activeThreads;

        public HostHourRollup() {
        }
    }

    public static final class AckMetadata {
        public String action;
        public String byUser;
        public String at;
        public String until;
        public String note;
        public Double baselineRate;
        public int rearmCount;

        public AckMetadata() {
        }

        public AckMetadata(
                String action,
                String byUser,
                String at,
                String until,
                String note,
                Double baselineRate,
                int rearmCount
        ) {
            this.action = action;
            this.byUser = byUser;
            this.at = at;
            this.until = until;
            this.note = note;
            this.baselineRate = baselineRate;
            this.rearmCount = rearmCount;
        }

        public AckMetadata copy() {
            return new AckMetadata(action, byUser, at, until, note, baselineRate, rearmCount);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("action", action);
            m.put("byUser", byUser);
            m.put("at", at);
            m.put("until", until);
            m.put("note", note);
            m.put("baselineRate", baselineRate);
            m.put("rearmCount", rearmCount);
            return m;
        }
    }

    public record SparklineSeries(
            List<String> timestamps,
            List<Double> laneValues,
            List<Double> siteMedianValues
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("timestamps", timestamps != null ? timestamps : List.of());
            m.put("laneValues", laneValues != null ? laneValues : List.of());
            m.put("siteMedianValues", siteMedianValues != null ? siteMedianValues : List.of());
            return m;
        }
    }

    public record DrilldownLinks(String laneView, String eventLog) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("laneView", laneView);
            m.put("eventLog", eventLog);
            return m;
        }
    }

    /**
     * Full Diagnostic Indicator DTO matching Section 4.1 of {@code v410-health-contract.md}.
     */
    public static final class DiagnosticIndicator {
        public String indicatorId;
        public String dtcCode;
        public String domain;
        public String severity;
        public String subsystemType;
        public String targetUid;
        public String targetLabel;
        public String operationalView;
        public String equipmentFamily;
        public String advisorId;
        public String ruleId;
        public String ruleVersion;
        public String state;
        public String firstSeenAt;
        public String lastSeenAt;
        public String resolvedAt;
        public int occurrenceCount;
        public int windowDays;
        public double currentRateMetric;
        public Map<String, Object> metrics = new LinkedHashMap<>();
        public String observedText;
        public String operatorImpact;
        public List<String> possibleCauses = new ArrayList<>();
        public List<String> recommendedChecks = new ArrayList<>();
        public String reachbackNotes;
        public List<String> referenceTags = new ArrayList<>();
        public AckMetadata ack = new AckMetadata();
        public SparklineSeries sparkline;
        public List<String> recentFaultTimestamps = new ArrayList<>();
        public DrilldownLinks drilldownLinks;

        public DiagnosticIndicator() {
        }

        public String key() {
            return dtcCode + "|" + targetUid;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("indicatorId", indicatorId);
            m.put("dtcCode", dtcCode);
            m.put("domain", domain);
            m.put("severity", severity);
            m.put("subsystemType", subsystemType);
            m.put("targetUid", targetUid);
            m.put("targetLabel", targetLabel);
            m.put("equipmentFamily", equipmentFamily);
            m.put("advisorId", advisorId);
            m.put("ruleId", ruleId);
            m.put("ruleVersion", ruleVersion);
            m.put("state", state);
            m.put("firstSeenAt", firstSeenAt);
            m.put("lastSeenAt", lastSeenAt);
            m.put("resolvedAt", resolvedAt);
            m.put("occurrenceCount", occurrenceCount);
            m.put("windowDays", windowDays);
            m.put("currentRateMetric", round3(currentRateMetric));
            m.put("metrics", metrics != null ? metrics : Map.of());
            m.put("observedText", observedText);
            m.put("operatorImpact", operatorImpact);
            m.put("possibleCauses", possibleCauses != null ? possibleCauses : List.of());
            m.put("recommendedChecks", recommendedChecks != null ? recommendedChecks : List.of());
            m.put("reachbackNotes", reachbackNotes);
            m.put("referenceTags", referenceTags != null ? referenceTags : List.of());
            m.put("ack", (ack != null ? ack : new AckMetadata()).toMap());
            if (sparkline != null) {
                m.put("sparkline", sparkline.toMap());
            } else {
                m.put("sparkline", new SparklineSeries(List.of(), List.of(), List.of()).toMap());
            }
            m.put("recentFaultTimestamps", recentFaultTimestamps != null ? recentFaultTimestamps : List.of());
            if (drilldownLinks != null) {
                m.put("drilldownLinks", drilldownLinks.toMap());
            } else {
                m.put("drilldownLinks", new DrilldownLinks(null, null).toMap());
            }
            return m;
        }
    }

    /**
     * Technician / maintenance service annotation persisted atomically in {@code annotations.v1.json}.
     */
    public static final class ServiceAnnotation {
        public String annotationId;
        public String scopeType;
        public String targetUid;
        public String targetLabel;
        public String serviceTimeUtc;
        public String category;
        public String summary;
        public String author;
        public List<String> linkedIndicatorIds = new ArrayList<>();

        public ServiceAnnotation() {
        }

        public ServiceAnnotation(
                String annotationId,
                String scopeType,
                String targetUid,
                String targetLabel,
                String serviceTimeUtc,
                String category,
                String summary,
                String author,
                List<String> linkedIndicatorIds
        ) {
            this.annotationId = annotationId;
            this.scopeType = scopeType;
            this.targetUid = targetUid;
            this.targetLabel = targetLabel;
            this.serviceTimeUtc = serviceTimeUtc;
            this.category = category;
            this.summary = summary;
            this.author = author;
            this.linkedIndicatorIds = linkedIndicatorIds != null
                    ? new ArrayList<>(linkedIndicatorIds)
                    : new ArrayList<>();
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("annotationId", annotationId);
            m.put("scopeType", scopeType);
            m.put("targetUid", targetUid);
            m.put("targetLabel", targetLabel);
            m.put("serviceTimeUtc", serviceTimeUtc);
            m.put("category", category);
            m.put("summary", summary);
            m.put("author", author);
            m.put("linkedIndicatorIds", linkedIndicatorIds != null ? linkedIndicatorIds : List.of());
            return m;
        }
    }

    public record CorrelatedOutageGroup(
            String groupId,
            String occurredAt,
            List<String> affectedLaneUids,
            List<String> affectedLaneLabels,
            long durationSeconds,
            String summary,
            int windowSeconds
    ) {
        public CorrelatedOutageGroup(
                String groupId,
                String occurredAt,
                List<String> affectedLaneUids,
                List<String> affectedLaneLabels,
                long durationSeconds,
                String summary
        ) {
            this(groupId, occurredAt, affectedLaneUids, affectedLaneLabels, durationSeconds, summary, 3);
        }

        public Map<String, Object> toMap() {
            List<String> safeUids = affectedLaneUids != null ? affectedLaneUids : List.of();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("groupId", groupId);
            m.put("occurredAt", occurredAt);
            m.put("affectedLaneUids", safeUids);
            m.put("affectedLaneLabels", affectedLaneLabels != null ? affectedLaneLabels : List.of());
            m.put("affectedLaneCount", safeUids.size());
            m.put("windowSeconds", windowSeconds > 0 ? windowSeconds : 3);
            m.put("durationSeconds", durationSeconds);
            m.put("summary", summary);
            return m;
        }
    }

    public record WeatherNotice(
            String dtcCode,
            String startedAt,
            String lastSeenAt,
            int affectedLanesCount,
            double peakRisePct,
            double decayHours,
            String summary,
            String secondaryInspectionNote
    ) {
        public WeatherNotice(
                String dtcCode,
                String startedAt,
                String lastSeenAt,
                int affectedLanesCount,
                String summary,
                String secondaryInspectionNote
        ) {
            this(dtcCode, startedAt, lastSeenAt, affectedLanesCount, 0.0, 0.0, summary, secondaryInspectionNote);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dtcCode", dtcCode);
            m.put("startedAt", startedAt);
            m.put("lastSeenAt", lastSeenAt);
            m.put("affectedLanesCount", affectedLanesCount);
            m.put("peakRisePct", round1(peakRisePct));
            m.put("decayHours", round1(decayHours));
            m.put("summary", summary);
            m.put("secondaryInspectionNote", secondaryInspectionNote);
            return m;
        }
    }

    public record FleetMatrixRow(
            String targetUid,
            String label,
            String domain,
            String equipmentFamily,
            String operationalView,
            List<String> dailyStates
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("targetUid", targetUid);
            m.put("label", label);
            m.put("domain", domain);
            m.put("equipmentFamily", equipmentFamily);
            m.put("dailyStates", dailyStates != null ? dailyStates : List.of());
            return m;
        }
    }

    public record FleetMatrix(List<String> days, List<FleetMatrixRow> rows) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("days", days != null ? days : List.of());
            List<Map<String, Object>> rowMaps = new ArrayList<>();
            if (rows != null) {
                for (FleetMatrixRow r : rows) {
                    rowMaps.add(r.toMap());
                }
            }
            m.put("rows", rowMaps);
            return m;
        }
    }

    public record MobileUnitSummary(
            String deviceUid,
            String label,
            String deviceModel,
            String firmwareVersion,
            String status,
            Double estimatedFullRuntimeMin,
            Double batteryDecayMinPer30d,
            Double coldStartStabP50Sec,
            Double coldStartStabP95Sec,
            Double k40PeakDriftPct,
            Double energyResolutionFwhmPct,
            Double rtcClockSkewMaxSec,
            Double gpsFixLossPct,
            List<Double> runtimeSparkline
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("deviceUid", deviceUid);
            m.put("label", label);
            m.put("deviceModel", deviceModel);
            m.put("firmwareVersion", firmwareVersion);
            m.put("status", status);
            m.put("estimatedFullRuntimeMin", estimatedFullRuntimeMin != null ? round1(estimatedFullRuntimeMin) : null);
            m.put("batteryDecayMinPer30d", batteryDecayMinPer30d != null ? round2(batteryDecayMinPer30d) : null);
            m.put("coldStartStabP50Sec", coldStartStabP50Sec != null ? round1(coldStartStabP50Sec) : null);
            m.put("coldStartStabP95Sec", coldStartStabP95Sec != null ? round1(coldStartStabP95Sec) : null);
            m.put("k40PeakDriftPct", k40PeakDriftPct != null ? round2(k40PeakDriftPct) : null);
            m.put("energyResolutionFwhmPct", energyResolutionFwhmPct != null ? round2(energyResolutionFwhmPct) : null);
            m.put("rtcClockSkewMaxSec", rtcClockSkewMaxSec != null ? round2(rtcClockSkewMaxSec) : null);
            m.put("gpsFixLossPct", gpsFixLossPct != null ? round2(gpsFixLossPct) : 0.0);
            m.put("runtimeSparkline", runtimeSparkline != null ? runtimeSparkline : List.of());
            return m;
        }
    }

    public enum BackfillState {
        IDLE,
        RUNNING,
        PAUSED,
        COMPLETED,
        FAILED,
        DISABLED
    }

    public enum BackfillAction {
        START,
        PAUSE,
        RESUME,
        REBUILD;

        public static BackfillAction parse(String raw) {
            if (raw == null || raw.isBlank()) {
                throw new IllegalArgumentException("Backfill action is required (start, pause, resume, rebuild)");
            }
            String norm = raw.trim().toUpperCase(Locale.ROOT);
            for (BackfillAction a : values()) {
                if (a.name().equals(norm)) {
                    return a;
                }
            }
            throw new IllegalArgumentException("Invalid backfill action '" + raw + "' (expected start, pause, resume, or rebuild)");
        }
    }

    /**
     * Progress and checkpoint summary for the bounded, newest-first historical rollup backfill worker,
     * surfaced on {@code GET /sensorhub/oscar/diagnostics/subsystems} and returned by
     * {@code POST /sensorhub/oscar/diagnostics/backfill}.
     */
    public static final class BackfillStatus {
        public String state = BackfillState.IDLE.name();
        public boolean enabled = true;
        public boolean newestFirst = true;
        public String currentMonth;
        public String oldestArchiveMonth;
        public String newestArchiveMonth;
        public int monthsCompleted;
        public int monthsTotal;
        public double percentComplete;
        public long observationsScanned;
        public long rollupsWritten;
        public String startedAt;
        public String updatedAt;
        public String completedAt;
        public String lastError;

        public BackfillStatus() {
        }

        public static double computePercentComplete(String state, int monthsCompleted, int monthsTotal) {
            if (monthsTotal > 0) {
                int clampedDone = Math.max(0, Math.min(monthsCompleted, monthsTotal));
                return round1((100.0 * clampedDone) / (double) monthsTotal);
            }
            return BackfillState.COMPLETED.name().equals(state) ? 100.0 : 0.0;
        }

        public void refreshPercentComplete() {
            this.percentComplete = computePercentComplete(this.state, this.monthsCompleted, this.monthsTotal);
        }

        public BackfillStatus copy() {
            BackfillStatus c = new BackfillStatus();
            c.state = this.state;
            c.enabled = this.enabled;
            c.newestFirst = this.newestFirst;
            c.currentMonth = this.currentMonth;
            c.oldestArchiveMonth = this.oldestArchiveMonth;
            c.newestArchiveMonth = this.newestArchiveMonth;
            c.monthsCompleted = this.monthsCompleted;
            c.monthsTotal = this.monthsTotal;
            c.percentComplete = computePercentComplete(this.state, this.monthsCompleted, this.monthsTotal);
            c.observationsScanned = this.observationsScanned;
            c.rollupsWritten = this.rollupsWritten;
            c.startedAt = this.startedAt;
            c.updatedAt = this.updatedAt;
            c.completedAt = this.completedAt;
            c.lastError = this.lastError;
            return c;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("state", state != null ? state : BackfillState.IDLE.name());
            m.put("enabled", enabled);
            m.put("newestFirst", newestFirst);
            m.put("currentMonth", currentMonth);
            m.put("oldestArchiveMonth", oldestArchiveMonth);
            m.put("newestArchiveMonth", newestArchiveMonth);
            m.put("monthsCompleted", Math.max(0, monthsCompleted));
            m.put("monthsTotal", Math.max(0, monthsTotal));
            m.put("percentComplete", computePercentComplete(state, monthsCompleted, monthsTotal));
            m.put("observationsScanned", Math.max(0L, observationsScanned));
            m.put("rollupsWritten", Math.max(0L, rollupsWritten));
            m.put("startedAt", startedAt);
            m.put("updatedAt", updatedAt);
            m.put("completedAt", completedAt);
            m.put("lastError", lastError);
            return m;
        }
    }

    public static double round1(double v) {
        return Double.isFinite(v) ? Math.round(v * 10.0) / 10.0 : 0.0;
    }

    public static double round2(double v) {
        return Double.isFinite(v) ? Math.round(v * 100.0) / 100.0 : 0.0;
    }

    public static double round3(double v) {
        return Double.isFinite(v) ? Math.round(v * 1000.0) / 1000.0 : 0.0;
    }

    public static List<Double> toRoundedList(double[] arr) {
        if (arr == null) {
            return Collections.emptyList();
        }
        List<Double> out = new ArrayList<>(arr.length);
        for (double v : arr) {
            out.add(round2(v));
        }
        return out;
    }
}
