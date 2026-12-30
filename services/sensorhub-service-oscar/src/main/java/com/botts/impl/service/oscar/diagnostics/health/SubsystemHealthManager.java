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

import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.diagnostics.GatewayTlsCertInspector;
import com.botts.impl.service.oscar.diagnostics.GatewayTlsCertInspector.GatewayTlsStatus;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector.UpsStatus;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.ExportPreview;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.ExportRequest;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.SensitiveContext;
import com.botts.impl.service.oscar.diagnostics.health.HostHealthStatusInspector.HostHealthStatus;
import com.botts.impl.service.oscar.diagnostics.health.OperationalAnalyticsEngine.OperationalAnalyticsSnapshot;
import com.botts.impl.service.oscar.diagnostics.health.PeerBaselineNormalizer.DiurnalMatrix;
import com.botts.impl.service.oscar.diagnostics.health.PeerBaselineNormalizer.PeerBaselineResult;
import com.botts.impl.service.oscar.diagnostics.health.PeerBaselineNormalizer.PeerEnvelopePoint;
import com.botts.impl.service.oscar.diagnostics.health.PostMaintenanceVerificationEngine.PostMaintenanceVerification;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthEvaluator.EvaluationResult;
import com.botts.impl.service.oscar.diagnostics.health.MaintenanceHandoffService.HandoffPackageResult;
import com.botts.impl.service.oscar.diagnostics.health.MaintenanceHandoffService.KnownTargetDirectory;
import com.botts.impl.service.oscar.diagnostics.health.MaintenanceHandoffService.PublicKeyInfo;
import com.botts.impl.service.oscar.diagnostics.health.MaintenanceHandoffService.SiteInfo;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AckAction;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AckMetadata;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AnnotationScopeType;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillAction;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.CorrelatedOutageGroup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DisconnectEvent;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.FaultTick;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.FleetMatrixRow;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneMonthSeasonalSummary;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileUnitSummary;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceAnnotation;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceCategory;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.TamperEvent;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRegistry;
import com.botts.impl.service.oscar.diagnostics.health.rules.BuiltInRuleHelpers;
import com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import net.opengis.swe.v20.DataBlock;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.data.DataEvent;
import org.sensorhub.api.data.IStreamingDataInterface;
import org.sensorhub.api.event.EventUtils;
import org.sensorhub.api.module.IModule;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.sensor.AbstractSensorModule;
import org.sensorhub.impl.sensor.ffmpeg.FFMPEGSensorBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Central lifecycle coordinator for OSCAR v4.1.0 Predictive Subsystem Health ("Long-Term Status of Health").
 *
 * <ul>
 *   <li>Passively ingests live SensorHub {@link DataEvent} streams in {@code O(1)} bounded memory
 *       with zero extra polling, zero blocking on hot sensor threads, and zero DuckDB queries.</li>
 *   <li>Persists compressed monthly NDJSON shards and atomic indicator/annotation state via
 *       {@link SubsystemHealthStore}.</li>
 *   <li>Serves all {@code /sensorhub/oscar/diagnostics/*} predictive health REST payloads,
 *       streaming {@code SUBSYSTEM_HEALTH} reports, and support-bundle summaries.</li>
 * </ul>
 */
public final class SubsystemHealthManager {

    public static final int MAX_BATCH_ACKNOWLEDGE_IDS = 100;

    private static final int MAX_RECENT_DISCONNECT_EVENTS = 2_000;
    private static final int MAX_RECENT_TAMPER_EVENTS = 2_000;
    private static final int MAX_FAULT_TICKS_PER_HOUR = 16;

    public record AcknowledgeResult(
            DiagnosticIndicator indicator,
            ServiceAnnotation serviceAnnotation
    ) {}

    public record BatchAcknowledgeResult(
            int requestedCount,
            List<DiagnosticIndicator> updatedIndicators,
            List<ServiceAnnotation> serviceAnnotations,
            List<String> notFoundIds
    ) {}

    private record AnnotationGroupKey(
            AnnotationScopeType scopeType,
            String targetUid,
            String targetLabel
    ) {}

    public record ReportSnapshot(
            Instant generatedAt,
            Instant startUtc,
            Instant endUtc,
            String nodeId,
            String nodeName,
            EvaluationResult evaluation,
            Map<String, List<LaneHourRollup>> laneRollups,
            Map<String, List<MobileHourRollup>> mobileRollups,
            List<HostHourRollup> hostRollups,
            List<ServiceAnnotation> annotations,
            HostHealthStatus hostStatus,
            UpsStatus upsStatus,
            GatewayTlsStatus tlsStatus
    ) {}

    private static final class LiveLaneRuntimeState {
        String laneUid;
        String laneLabel;
        String equipmentFamily = "GENERIC_RPM";
        String driverModel = "";
        String operationalView = "";
        boolean rpmOnline = true;
        boolean cameraOnline = true;
        boolean tamperActive = false;
        long rpmOfflineSinceMs = 0L;
        long cameraOfflineSinceMs = 0L;
        long tamperSinceMs = 0L;
        double emaGammaBg = 0.0;
        double latestGammaThreshold = 0.0;
        long lastGammaHighMs = 0L;
        long lastGammaAlarmMs = 0L;

        // Setup, daily occupancy counter & reboot tracking (SG1..SG3, SN1..SN2, GX)
        Integer lastDailyOccupancyCounter;
        LocalDate lastDailyOccupancyDateUtc;
        LocalDate lastMidnightSetupDateUtc;
        long lastPowerCycleRecordedMs = 0L;
        boolean hasSg1Snapshot = false;
        int sgHighBg;
        int sgLowBg;
        int sgHoldin;
        double sgNSigma;
        boolean hasSg2Snapshot = false;
        String sgDetectors;
        double sgControlLld;
        double sgControlUld;
        boolean hasSg3Snapshot = false;
        double sgSlaveLld;
        double sgSlaveUld;
        int sgBgTime;
        double sgBgSigma;
        boolean hasSn1Snapshot = false;
        int snHighBg;
        double snAlpha;
        double snZMax;
        int snBgTime;
        boolean hasSn2Snapshot = false;
        double snControlLld;
        double snControlUld;
        double snSlaveLld;
        double snSlaveUld;
    }

    private static final class LiveLaneHourAccumulator {
        long bucketHourEpochSec;
        String laneUid;
        String laneLabel;
        String equipmentFamily;
        String driverModel;
        String operationalView;

        final OnlineWelfordAccumulator gammaAcc = new OnlineWelfordAccumulator();
        final P2QuantileEstimator gammaP50 = new P2QuantileEstimator(0.50);
        final P2QuantileEstimator gammaP95 = new P2QuantileEstimator(0.95);
        final OnlineWelfordAccumulator[] gammaChAcc = new OnlineWelfordAccumulator[4];
        final boolean[] gammaChHighSpikeSeen = new boolean[4];
        final boolean[] gammaChLowSpikeSeen = new boolean[4];
        final int[] gammaChBidirectionalSpikes = new int[4];
        boolean hasGammaChannels;

        final OnlineWelfordAccumulator neutronAcc = new OnlineWelfordAccumulator();
        final P2QuantileEstimator neutronP50 = new P2QuantileEstimator(0.50);
        final P2QuantileEstimator neutronP95 = new P2QuantileEstimator(0.95);
        final OnlineWelfordAccumulator[] neutronChAcc = new OnlineWelfordAccumulator[4];
        final int[] neutronChSpikes = new int[4];
        boolean hasNeutronChannels;

        int gammaHighCount;
        int gammaLowCount;
        int neutronHighCount;
        int gammaHighQuickRecoveryCount;
        int subThresholdGammaAlarmCount;
        int bgSuppressionDipCount;
        int masterOnlyGammaInducedNeutronAlarms;

        int occupancyCount;
        int gammaAlarmCount;
        int neutronAlarmCount;
        int gammaAndNeutronAlarmCount;
        int ghostOccupancyLt1s;
        int speedSampleCount;
        int speedMissingOrZero;
        int speedArtifactGt100Count;
        int speedAbove8KphCount;
        final int[] speedHistogramKph = new int[101]; // 1..100 kph

        int tamperTransitionCount;
        int tamperActiveSeconds;
        final P2QuantileEstimator tamperDwellP50 = new P2QuantileEstimator(0.50);
        Double tamperToOfflineMinutes;

        int unexpectedPowerCycleCount;
        int setupConfigChangeCount;
        int detectorDisabledMaskChanged;
        String latestDetectorMask;
        String setupChangeSummary;
        Double controllerClockSkewMinutes;

        int rpmDisconnectCount;
        int rpmOfflineSeconds;
        int cameraDisconnectCount;
        int cameraOfflineSeconds;
        Double nightLowLumaPct;
        int ocrAttemptCount;
        int ocrSuccessCount;
        final P2QuantileEstimator ocrConfP50 = new P2QuantileEstimator(0.50);
        int webrelayErrorCount;
        final List<FaultTick> faultTicks = new ArrayList<>();

        LiveLaneHourAccumulator(long hourSec, LiveLaneRuntimeState meta) {
            this.bucketHourEpochSec = hourSec;
            this.laneUid = meta.laneUid;
            this.laneLabel = meta.laneLabel;
            this.equipmentFamily = meta.equipmentFamily;
            this.driverModel = meta.driverModel;
            this.operationalView = meta.operationalView;
            for (int c = 0; c < 4; c++) {
                gammaChAcc[c] = new OnlineWelfordAccumulator();
                neutronChAcc[c] = new OnlineWelfordAccumulator();
            }
        }

        void addFaultTick(Instant ts, String category, String severity) {
            if (faultTicks.size() < MAX_FAULT_TICKS_PER_HOUR) {
                faultTicks.add(new FaultTick(ts.toString(), category, severity));
            }
        }

        LaneHourRollup toRollup() {
            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = bucketHourEpochSec;
            r.bucketHourUtc = SubsystemHealthModels.hourIso(bucketHourEpochSec);
            r.laneUid = laneUid;
            r.laneLabel = laneLabel;
            r.equipmentFamily = equipmentFamily;
            r.driverModel = driverModel;
            r.operationalView = operationalView;

            r.gammaSampleCount = gammaAcc.count();
            r.gammaBgMean = gammaAcc.mean();
            r.gammaBgP50 = gammaP50.quantile();
            r.gammaBgP95 = gammaP95.quantile();
            r.gammaBgMin = gammaAcc.min();
            r.gammaBgMax = gammaAcc.max();
            r.gammaBgVariance = gammaAcc.sampleVariance();
            r.gammaFanoRatio = gammaAcc.fanoRatio();

            if (hasGammaChannels) {
                r.gammaChannelMeans = new double[4];
                r.gammaChannelMin = new double[4];
                r.gammaChannelMax = new double[4];
                r.gammaChannelFano = new double[4];
                r.gammaChannelBidirectionalSpikes = Arrays.copyOf(gammaChBidirectionalSpikes, 4);
                for (int c = 0; c < 4; c++) {
                    r.gammaChannelMeans[c] = gammaChAcc[c].mean();
                    r.gammaChannelMin[c] = gammaChAcc[c].min();
                    r.gammaChannelMax[c] = gammaChAcc[c].max();
                    r.gammaChannelFano[c] = gammaChAcc[c].fanoRatio();
                }
            }

            r.neutronSampleCount = neutronAcc.count();
            r.neutronBgMean = neutronAcc.mean();
            r.neutronBgP50 = neutronP50.quantile();
            r.neutronBgP95 = neutronP95.quantile();
            r.neutronBgMax = neutronAcc.max();
            r.neutronBgVariance = neutronAcc.sampleVariance();
            r.neutronFanoRatio = neutronAcc.fanoRatio();

            if (hasNeutronChannels) {
                r.neutronChannelMeans = new double[4];
                r.neutronChannelMax = new double[4];
                r.neutronChannelSpikes = Arrays.copyOf(neutronChSpikes, 4);
                for (int c = 0; c < 4; c++) {
                    r.neutronChannelMeans[c] = neutronChAcc[c].mean();
                    r.neutronChannelMax[c] = neutronChAcc[c].max();
                }
            }

            r.gammaHighCount = gammaHighCount;
            r.gammaLowCount = gammaLowCount;
            r.neutronHighCount = neutronHighCount;
            r.gammaHighQuickRecoveryCount = gammaHighQuickRecoveryCount;
            r.subThresholdGammaAlarmCount = subThresholdGammaAlarmCount;
            r.bgSuppressionDipCount = bgSuppressionDipCount;
            r.masterOnlyGammaInducedNeutronAlarms = masterOnlyGammaInducedNeutronAlarms;

            r.occupancyCount = occupancyCount;
            r.gammaAlarmCount = gammaAlarmCount;
            r.neutronAlarmCount = neutronAlarmCount;
            r.gammaAndNeutronAlarmCount = gammaAndNeutronAlarmCount;
            r.ghostOccupancyLt1s = ghostOccupancyLt1s;
            r.speedSampleCount = speedSampleCount;
            r.speedMissingOrZero = speedMissingOrZero;
            r.speedArtifactGt100Count = speedArtifactGt100Count;
            r.speedAbove8KphCount = speedAbove8KphCount;

            int bestBin = -1;
            int bestCnt = 0;
            for (int kph = 1; kph <= 100; kph++) {
                if (speedHistogramKph[kph] > bestCnt) {
                    bestCnt = speedHistogramKph[kph];
                    bestBin = kph;
                }
            }
            r.speedModeKph = bestBin > 0 ? (double) bestBin : null;

            r.tamperTransitionCount = tamperTransitionCount;
            r.tamperActiveSeconds = tamperActiveSeconds;
            r.tamperMedianDwellSec = tamperDwellP50.count() > 0 ? tamperDwellP50.quantile() : null;
            r.tamperToOfflineMinutes = tamperToOfflineMinutes != null ? SubsystemHealthModels.round1(tamperToOfflineMinutes) : null;

            r.unexpectedPowerCycleCount = unexpectedPowerCycleCount;
            r.setupConfigChangeCount = setupConfigChangeCount;
            r.detectorDisabledMaskChanged = detectorDisabledMaskChanged;
            r.latestDetectorMask = latestDetectorMask;
            r.setupChangeSummary = setupChangeSummary;
            r.controllerClockSkewMinutes = controllerClockSkewMinutes != null
                    ? SubsystemHealthModels.round1(controllerClockSkewMinutes) : null;

            r.rpmDisconnectCount = rpmDisconnectCount;
            r.rpmOfflineSeconds = rpmOfflineSeconds;
            r.cameraDisconnectCount = cameraDisconnectCount;
            r.cameraOfflineSeconds = cameraOfflineSeconds;
            r.nightLowLumaPct = nightLowLumaPct;
            r.ocrAttemptCount = ocrAttemptCount;
            r.ocrSuccessCount = ocrSuccessCount;
            r.ocrConfidenceP50 = ocrConfP50.count() > 0 ? ocrConfP50.quantile() : null;
            r.webrelayErrorCount = webrelayErrorCount;
            if (!faultTicks.isEmpty()) {
                r.faultTicks = new ArrayList<>(faultTicks);
            }
            return r;
        }
    }

    private static final class LiveMobileHourAccumulator {
        long bucketHourEpochSec;
        String deviceUid;
        String label;
        String deviceModel;
        String firmwareVersion;
        String equipmentFamily;

        Double batteryMinPct;
        Double batteryMaxPct;
        Double estimatedFullRuntimeMin;
        final P2QuantileEstimator stabP50 = new P2QuantileEstimator(0.50);
        final P2QuantileEstimator stabP95 = new P2QuantileEstimator(0.95);
        int lockLossCount;
        Double k40DriftPct;
        Double fwhmPct;
        Double rtcSkewMaxSec;
        int gpsFixSamples;
        int gpsFixLostSamples;
        int disconnectCount;
        int offlineSeconds;

        LiveMobileHourAccumulator(long hourSec, String uid, String label, String model, String fw) {
            this.bucketHourEpochSec = hourSec;
            this.deviceUid = uid;
            this.label = label;
            this.deviceModel = model;
            this.firmwareVersion = fw;
            this.equipmentFamily = inferMobileFamily(model);
        }

        MobileHourRollup toRollup() {
            MobileHourRollup r = new MobileHourRollup();
            r.bucketHourEpochSec = bucketHourEpochSec;
            r.bucketHourUtc = SubsystemHealthModels.hourIso(bucketHourEpochSec);
            r.deviceUid = deviceUid;
            r.label = label;
            r.deviceModel = deviceModel;
            r.firmwareVersion = firmwareVersion;
            r.equipmentFamily = equipmentFamily;
            r.batteryChargeMinPct = batteryMinPct;
            r.batteryChargeMaxPct = batteryMaxPct;
            r.estimatedFullRuntimeMin = estimatedFullRuntimeMin;
            r.coldStartStabP50Sec = stabP50.count() > 0 ? stabP50.quantile() : null;
            r.coldStartStabP95Sec = stabP95.count() > 0 ? stabP95.quantile() : null;
            r.stabilizationLockLossCount = lockLossCount;
            r.k40PeakDriftPct = k40DriftPct;
            r.energyResolutionFwhmPct = fwhmPct;
            r.rtcClockSkewMaxSec = rtcSkewMaxSec;
            r.gpsFixSamples = gpsFixSamples;
            r.gpsFixLostSamples = gpsFixLostSamples;
            r.disconnectCount = disconnectCount;
            r.offlineSeconds = offlineSeconds;
            return r;
        }
    }

    private static final Gson EXTENSION_GSON = new Gson();

    private record ActiveDiagnosticsExtensionState(
            SubsystemAssessmentRegistry ruleRegistry,
            EquipmentDiagnosticAdvisorRegistry advisorRegistry,
            Set<String> disabledRuleIds,
            Map<String, Map<String, Double>> ruleParameterOverrides
    ) {}

    private final ISensorHub hub;
    private final OSCARServiceConfig oscarConfig;
    private final SubsystemDiagnosticsConfig diagConfig;
    private final SubsystemHealthStore store;
    private final HostHealthStatusInspector hostInspector;
    private final UpsStatusInspector upsInspector;
    private final GatewayTlsCertInspector tlsInspector;
    private final EquipmentDiagnosticAdvisorRegistry defaultAdvisorRegistry;
    private final SubsystemAssessmentRegistry defaultRuleRegistry;
    private volatile ActiveDiagnosticsExtensionState activeExtensionState;
    private final Clock clock;
    private volatile ZoneId seasonalTimeZone = ZoneId.systemDefault();
    private final Logger logger;

    private final Map<String, LiveLaneRuntimeState> laneStates = new ConcurrentHashMap<>();
    private final Map<String, LiveLaneHourAccumulator> liveLaneHours = new ConcurrentHashMap<>();
    private final Map<String, LiveMobileHourAccumulator> liveMobileHours = new ConcurrentHashMap<>();
    private final Object hostAccLock = new Object();
    private HostHourRollup liveHostHour;
    private Long prevCpuThrottleCount;
    private Long prevNicErrors;
    private Long prevNicDropped;
    private Long prevNicCarrierChanges;
    private boolean prevUpsOnBattery;

    private final Deque<DisconnectEvent> recentDisconnects = new ArrayDeque<>();
    private final Deque<TamperEvent> recentTampers = new ArrayDeque<>();

    private final Map<String, Flow.Subscription> subscriptions = new ConcurrentHashMap<>();
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private final SubsystemHealthBackfillWorker backfillWorker;
    private final MaintenanceHandoffService handoffService;
    private final OperatorAssessmentManager operatorAssessmentManager;
    private final Object evalMutationLock = new Object();
    private volatile ScheduledExecutorService scheduler;
    private volatile EvaluationResult latestEvaluation;
    private volatile HostHealthStatus latestHostStatus;
    private volatile UpsStatus latestUpsStatus;
    private volatile GatewayTlsStatus latestTlsStatus;
    private volatile com.botts.impl.service.oscar.diagnostics.StorageMaintenanceHealthInspector storageMaintenanceHealthInspector;

    public void setStorageMaintenanceHealthInspector(
            com.botts.impl.service.oscar.diagnostics.StorageMaintenanceHealthInspector inspector) {
        this.storageMaintenanceHealthInspector = inspector;
    }

    public Map<String, Object> getStorageMaintenancePayload() {
        var inspector = this.storageMaintenanceHealthInspector;
        if (inspector == null) {
            inspector = new com.botts.impl.service.oscar.diagnostics.StorageMaintenanceHealthInspector(
                    hub, null, null, null, clock);
        }
        return inspector.inspect();
    }

    public SubsystemHealthManager(
            ISensorHub hub,
            OSCARServiceConfig oscarConfig,
            Path stateDir,
            Logger logger
    ) throws IOException {
        this(
                hub,
                oscarConfig,
                oscarConfig != null && oscarConfig.subsystemDiagnosticsConfig != null
                        ? oscarConfig.subsystemDiagnosticsConfig
                        : new SubsystemDiagnosticsConfig(),
                stateDir,
                new HostHealthStatusInspector(
                        HostHealthStatusInspector.resolveConfiguredStatusPath(
                                oscarConfig != null && oscarConfig.subsystemDiagnosticsConfig != null
                                        ? oscarConfig.subsystemDiagnosticsConfig.hostHealthStatusPath
                                        : null),
                        Clock.systemUTC()),
                new UpsStatusInspector(),
                new GatewayTlsCertInspector(),
                new EquipmentDiagnosticAdvisorRegistry(),
                Clock.systemUTC(),
                logger
        );
    }

    public SubsystemHealthManager(
            ISensorHub hub,
            OSCARServiceConfig oscarConfig,
            SubsystemDiagnosticsConfig diagConfig,
            Path stateDir,
            HostHealthStatusInspector hostInspector,
            UpsStatusInspector upsInspector,
            GatewayTlsCertInspector tlsInspector,
            EquipmentDiagnosticAdvisorRegistry advisorRegistry,
            Clock clock,
            Logger logger
    ) throws IOException {
        this(
                hub,
                oscarConfig,
                diagConfig,
                stateDir,
                hostInspector,
                upsInspector,
                tlsInspector,
                advisorRegistry,
                clock,
                logger,
                null
        );
    }

    public SubsystemHealthManager(
            ISensorHub hub,
            OSCARServiceConfig oscarConfig,
            SubsystemDiagnosticsConfig diagConfig,
            Path stateDir,
            HostHealthStatusInspector hostInspector,
            UpsStatusInspector upsInspector,
            GatewayTlsCertInspector tlsInspector,
            EquipmentDiagnosticAdvisorRegistry advisorRegistry,
            Clock clock,
            Logger logger,
            SubsystemHealthBackfillWorker.ArchiveSource archiveSourceOverride
    ) throws IOException {
        this(
                hub,
                oscarConfig,
                diagConfig,
                stateDir,
                hostInspector,
                upsInspector,
                tlsInspector,
                advisorRegistry,
                new SubsystemAssessmentRegistry(),
                clock,
                logger,
                archiveSourceOverride
        );
    }

    public SubsystemHealthManager(
            ISensorHub hub,
            OSCARServiceConfig oscarConfig,
            SubsystemDiagnosticsConfig diagConfig,
            Path stateDir,
            HostHealthStatusInspector hostInspector,
            UpsStatusInspector upsInspector,
            GatewayTlsCertInspector tlsInspector,
            EquipmentDiagnosticAdvisorRegistry advisorRegistry,
            SubsystemAssessmentRegistry ruleRegistry,
            Clock clock,
            Logger logger,
            SubsystemHealthBackfillWorker.ArchiveSource archiveSourceOverride
    ) throws IOException {
        this.hub = hub;
        this.oscarConfig = oscarConfig;
        this.diagConfig = diagConfig != null ? diagConfig : new SubsystemDiagnosticsConfig();
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = logger != null ? logger : LoggerFactory.getLogger(SubsystemHealthManager.class);
        this.hostInspector = Objects.requireNonNull(hostInspector, "hostInspector");
        this.upsInspector = Objects.requireNonNull(upsInspector, "upsInspector");
        this.tlsInspector = Objects.requireNonNull(tlsInspector, "tlsInspector");
        this.defaultAdvisorRegistry = Objects.requireNonNull(advisorRegistry, "advisorRegistry");
        this.defaultRuleRegistry = Objects.requireNonNull(ruleRegistry, "ruleRegistry");
        this.activeExtensionState = new ActiveDiagnosticsExtensionState(
                this.defaultRuleRegistry,
                this.defaultAdvisorRegistry,
                Set.of(),
                Map.of()
        );
        this.store = new SubsystemHealthStore(stateDir, this.diagConfig.effectiveHotRingDays(), clock, this.logger);
        this.latestHostStatus = HostHealthStatus.unconfigured(clock.instant(), HostHealthStatusInspector.DEFAULT_STALE_THRESHOLD_SECONDS);
        this.latestUpsStatus = UpsStatus.unconfigured(clock.instant(), UpsStatusInspector.DEFAULT_STALE_THRESHOLD_SECONDS);
        SubsystemHealthBackfillWorker.ArchiveSource effectiveSource = archiveSourceOverride != null
                ? archiveSourceOverride
                : SubsystemHealthBackfillWorker.createDefaultArchiveSource(hub, oscarConfig, clock, this.logger);
        this.backfillWorker = new SubsystemHealthBackfillWorker(
                this, this.store, this.diagConfig, effectiveSource, clock, this.logger);
        this.handoffService = new MaintenanceHandoffService(this.store.rootDir(), this.clock, this.logger);
        this.operatorAssessmentManager = new OperatorAssessmentManager(
                this.hub,
                this.oscarConfig,
                stateDir,
                this::getActiveFaultOrWeatherContext,
                this.clock,
                this.logger
        );
    }

    public SubsystemHealthStore getStore() {
        return store;
    }

    public MaintenanceHandoffService getHandoffService() {
        return handoffService;
    }

    public OperatorAssessmentManager getOperatorAssessmentManager() {
        return operatorAssessmentManager;
    }

    /**
     * Non-blocking {@code O(1)} check of whether the given lane (or site) currently has an active
     * {@code DIAG-*} diagnostic indicator, live RPM offline/tamper condition, or active rainfall
     * washout notice — used to contextualize operator bulk adjudication batches.
     */
    public OperatorAssessmentModels.ActiveFaultOrWeatherContext getActiveFaultOrWeatherContext(String laneUid) {
        EvaluationResult eval = this.latestEvaluation;
        Collection<DiagnosticIndicator> indicators = eval != null
                ? eval.indicators()
                : store.snapshotIndicatorsByKey().values();
        boolean weatherActive = eval != null && eval.activeWeatherNotice() != null;
        List<String> codes = new ArrayList<>();
        if (indicators != null) {
            for (DiagnosticIndicator ind : indicators) {
                if (ind == null || !IndicatorState.ACTIVE.name().equals(ind.state)) {
                    continue;
                }
                if (ind.dtcCode == null || !ind.dtcCode.startsWith("DIAG-")) {
                    continue;
                }
                boolean matchesLane = (laneUid == null || laneUid.isBlank())
                        || laneUid.equals(ind.targetUid)
                        || "SITE".equalsIgnoreCase(ind.targetUid);
                if (matchesLane && !codes.contains(ind.dtcCode)) {
                    codes.add(ind.dtcCode);
                }
            }
        }
        if (laneUid != null && !laneUid.isBlank()) {
            LiveLaneRuntimeState st = laneStates.get(laneUid);
            if (st != null) {
                if (!st.rpmOnline && !codes.contains("DIAG-RPM-OFFLINE")) {
                    codes.add("DIAG-RPM-OFFLINE");
                }
                if (st.tamperActive && !codes.contains("DIAG-TAMPER-ACTIVE")) {
                    codes.add("DIAG-TAMPER-ACTIVE");
                }
            }
        }
        if (!weatherActive && codes.isEmpty()) {
            return OperatorAssessmentModels.ActiveFaultOrWeatherContext.NONE;
        }
        List<String> parts = new ArrayList<>(codes);
        if (weatherActive) {
            parts.add("WEATHER_RAINFALL");
        }
        return new OperatorAssessmentModels.ActiveFaultOrWeatherContext(
                true,
                List.copyOf(codes),
                weatherActive,
                String.join(", ", parts)
        );
    }

    public SubsystemHealthBackfillWorker getBackfillWorker() {
        return backfillWorker;
    }

    public BackfillStatus getBackfillStatus() {
        return backfillWorker.getStatusSnapshot();
    }

    public BackfillStatus controlBackfill(BackfillAction action) {
        return backfillWorker.control(action);
    }

    public EquipmentDiagnosticAdvisorRegistry getAdvisorRegistry() {
        return activeExtensionState.advisorRegistry();
    }

    public SubsystemAssessmentRegistry getRuleRegistry() {
        return activeExtensionState.ruleRegistry();
    }

    public SubsystemDiagnosticsConfig getBaseDiagnosticsConfig() {
        return diagConfig;
    }

    public SubsystemDiagnosticsConfig getEffectiveDiagnosticsConfig() {
        return effectiveConfig(activeExtensionState);
    }

    public ZoneId getSeasonalTimeZone() {
        ZoneId z = seasonalTimeZone;
        return z != null ? z : ZoneId.systemDefault();
    }

    void setSeasonalTimeZone(ZoneId zone) {
        this.seasonalTimeZone = zone != null ? zone : ZoneId.systemDefault();
    }

    /**
     * Atomically activates a validated Runtime Extension Domain #8 ({@code diagnostics})
     * rule/advisor registry and optional disabled-rule / parameter-override overlay, then
     * schedules an immediate non-blocking evaluation refresh.
     */
    public void applyRuntimeExtension(
            SubsystemAssessmentRegistry customRuleRegistry,
            EquipmentDiagnosticAdvisorRegistry customAdvisorRegistry,
            Set<String> disabledRuleIds,
            Map<String, Map<String, Double>> ruleParameterOverrides
    ) {
        SubsystemAssessmentRegistry nextRules = customRuleRegistry != null
                ? customRuleRegistry : defaultRuleRegistry;
        EquipmentDiagnosticAdvisorRegistry nextAdvisors = customAdvisorRegistry != null
                ? customAdvisorRegistry : defaultAdvisorRegistry;
        Set<String> nextDisabled = normalizeExtensionDisabledRuleIds(disabledRuleIds);
        Map<String, Map<String, Double>> nextOverrides = copyExtensionOverrides(ruleParameterOverrides);
        synchronized (evalMutationLock) {
            this.activeExtensionState = new ActiveDiagnosticsExtensionState(
                    nextRules, nextAdvisors, nextDisabled, nextOverrides
            );
            this.latestEvaluation = null;
        }
        triggerAsyncEvaluationRefresh();
    }

    /**
     * Atomically restores shipped built-in Layer 1 assessment rules, Layer 2 advisors, and
     * base {@link SubsystemDiagnosticsConfig} settings, then triggers an immediate non-blocking
     * evaluation refresh.
     */
    public void resetRuntimeExtension() {
        synchronized (evalMutationLock) {
            this.activeExtensionState = new ActiveDiagnosticsExtensionState(
                    defaultRuleRegistry,
                    defaultAdvisorRegistry,
                    Set.of(),
                    Map.of()
            );
            this.latestEvaluation = null;
        }
        triggerAsyncEvaluationRefresh();
    }

    private void triggerAsyncEvaluationRefresh() {
        if (!started.get() || stopRequested.get()) {
            return;
        }
        ScheduledExecutorService exec = this.scheduler;
        if (exec != null && !exec.isShutdown()) {
            try {
                exec.execute(this::safePeriodicTick);
            } catch (RejectedExecutionException ignored) {
                // Service is shutting down concurrently.
            }
        }
    }

    private SubsystemDiagnosticsConfig effectiveConfig(ActiveDiagnosticsExtensionState ext) {
        if (ext == null || (ext.disabledRuleIds().isEmpty() && ext.ruleParameterOverrides().isEmpty())) {
            return diagConfig;
        }
        SubsystemDiagnosticsConfig merged = copyBaseDiagnosticsConfig(diagConfig);

        // Merge disabled rule IDs (base config union runtime extension overlay)
        Set<String> mergedDisabled = new LinkedHashSet<>(diagConfig.parseDisabledRuleIds());
        mergedDisabled.addAll(ext.disabledRuleIds());
        merged.disabledRuleIds = mergedDisabled.isEmpty() ? "" : String.join(",", mergedDisabled);

        // Merge parameter overrides (base config + runtime extension overlay taking precedence)
        Map<String, Map<String, Object>> mergedOverrides = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : diagConfig.parseRuleParameterOverrides().entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isEmpty()) {
                mergedOverrides.put(entry.getKey(), new LinkedHashMap<>(entry.getValue()));
            }
        }
        for (Map.Entry<String, Map<String, Double>> entry : ext.ruleParameterOverrides().entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isEmpty()) {
                Map<String, Object> target = mergedOverrides.computeIfAbsent(entry.getKey(), k -> new LinkedHashMap<>());
                for (Map.Entry<String, Double> p : entry.getValue().entrySet()) {
                    if (p.getKey() != null && p.getValue() != null && Double.isFinite(p.getValue())) {
                        target.put(p.getKey(), p.getValue());
                    }
                }
            }
        }
        merged.ruleParameterOverridesJson = mergedOverrides.isEmpty() ? "" : EXTENSION_GSON.toJson(mergedOverrides);
        return merged;
    }

    private static SubsystemDiagnosticsConfig copyBaseDiagnosticsConfig(SubsystemDiagnosticsConfig src) {
        SubsystemDiagnosticsConfig copy = new SubsystemDiagnosticsConfig();
        if (src == null) {
            return copy;
        }
        copy.enabled = src.enabled;
        copy.hotRingDays = src.hotRingDays;
        copy.evaluationIntervalMinutes = src.evaluationIntervalMinutes;
        copy.flushIntervalMinutes = src.flushIntervalMinutes;
        copy.hostHealthStatusPath = src.hostHealthStatusPath;
        copy.peerNormalizationMinLanes = src.peerNormalizationMinLanes;
        copy.diurnalAmplitudeThresholdPct = src.diurnalAmplitudeThresholdPct;
        copy.gammaAlignmentDivergencePct = src.gammaAlignmentDivergencePct;
        copy.modalSpeedThresholdKph = src.modalSpeedThresholdKph;
        copy.gammaAlarmRateThresholdPct = src.gammaAlarmRateThresholdPct;
        copy.backfillEnabled = src.backfillEnabled;
        copy.backfillMaxMonths = src.backfillMaxMonths;
        copy.backfillInitialDelaySeconds = src.backfillInitialDelaySeconds;
        copy.backfillInterBatchPauseMs = src.backfillInterBatchPauseMs;
        copy.disabledRuleIds = src.disabledRuleIds;
        copy.ruleParameterOverridesJson = src.ruleParameterOverridesJson;
        return copy;
    }

    private static Set<String> normalizeExtensionDisabledRuleIds(Set<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String id : raw) {
            if (id != null && !id.isBlank()) {
                out.add(id.trim().toLowerCase(Locale.ROOT));
            }
        }
        return out.isEmpty() ? Set.of() : Collections.unmodifiableSet(out);
    }

    private static Map<String, Map<String, Double>> copyExtensionOverrides(Map<String, Map<String, Double>> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, Map<String, Double>> out = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Double>> entry : raw.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank() || entry.getValue() == null) {
                continue;
            }
            Map<String, Double> params = new LinkedHashMap<>();
            for (Map.Entry<String, Double> p : entry.getValue().entrySet()) {
                if (p.getKey() != null && !p.getKey().isBlank() && p.getValue() != null && Double.isFinite(p.getValue())) {
                    params.put(p.getKey().trim(), p.getValue());
                }
            }
            if (!params.isEmpty()) {
                out.put(entry.getKey().trim(), Collections.unmodifiableMap(params));
            }
        }
        return out.isEmpty() ? Map.of() : Collections.unmodifiableMap(out);
    }

    public boolean isEnabled() {
        return diagConfig.enabled;
    }

    public void start() {
        if (!diagConfig.enabled || !started.compareAndSet(false, true)) {
            return;
        }
        stopRequested.set(false);
        attachHubSubscriptions();

        ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "OSCAR-subsystem-health");
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            return t;
        });
        if (exec instanceof java.util.concurrent.ScheduledThreadPoolExecutor stpe) {
            stpe.setRemoveOnCancelPolicy(true);
        }
        this.scheduler = exec;

        long periodMin = Math.min(diagConfig.effectiveFlushIntervalMinutes(), diagConfig.effectiveEvaluationIntervalMinutes());
        exec.scheduleWithFixedDelay(this::safePeriodicTick, 0L, Math.max(1L, periodMin), TimeUnit.MINUTES);
        backfillWorker.startAutoIfEnabled();
        operatorAssessmentManager.start();
    }

    EvaluationResult latestEvaluation() {
        return latestEvaluation;
    }

    public void requestStop() {
        stopRequested.set(true);
        backfillWorker.requestStop();
        operatorAssessmentManager.requestStop();
        for (Flow.Subscription sub : subscriptions.values()) {
            try {
                sub.cancel();
            } catch (Throwable ignored) {
            }
        }
        subscriptions.clear();
        ScheduledExecutorService exec = scheduler;
        if (exec != null) {
            exec.shutdown();
        }
    }

    public void awaitStop(long timeout, TimeUnit unit) {
        long totalMs = Math.max(100L, unit.toMillis(Math.max(1L, timeout)));
        long halfMs = Math.max(50L, totalMs / 2L);
        backfillWorker.awaitStop(halfMs, TimeUnit.MILLISECONDS);
        operatorAssessmentManager.awaitStop(halfMs, TimeUnit.MILLISECONDS);
        ScheduledExecutorService exec = scheduler;
        scheduler = null;
        if (exec != null) {
            try {
                if (!exec.awaitTermination(halfMs, TimeUnit.MILLISECONDS)) {
                    exec.shutdownNow();
                }
            } catch (InterruptedException e) {
                exec.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        try {
            commitLiveAccumulatorsToStore();
            store.flushDirtyRollups();
        } catch (Exception e) {
            logger.warn("Best-effort subsystem health rollup flush during stop failed: {}", e.getMessage());
        } finally {
            started.set(false);
        }
    }

    private void safePeriodicTick() {
        if (stopRequested.get()) {
            return;
        }
        try {
            evaluateAndFlushNow();
        } catch (Throwable t) {
            logger.warn("Periodic subsystem health evaluation tick failed: {}", t.getMessage());
        }
        warmOperationalAnalyticsCacheQuietly();
    }

    /**
     * Background pre-warm of the persisted closed-month operational analytics summary cache
     * ({@code operational-analytics-cache.v1.json.gz}) executed outside {@link #evalMutationLock}
     * immediately after initial startup evaluation / seasonal warmup, on UTC month rollovers, and
     * after historical backfill completes.
     */
    void warmOperationalAnalyticsCacheQuietly() {
        if (stopRequested.get()) {
            return;
        }
        try {
            YearMonth lastClosedYm = YearMonth.from(clock.instant().atZone(ZoneOffset.UTC)).minusMonths(1);
            long readsBefore = store.operationalMonthDiskReadCount();
            long t0 = System.nanoTime();
            store.queryLaneMonthlyOperationalSummaries(null, lastClosedYm, stopRequested::get);
            long readsDelta = store.operationalMonthDiskReadCount() - readsBefore;
            if (readsDelta > 0L) {
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
                logger.info("Warmed operational analytics closed-month cache ({} shard(s) summarized in {} ms)",
                        readsDelta, elapsedMs);
            }
        } catch (Throwable t) {
            logger.warn("Background operational analytics cache warmup failed: {}", t.getMessage());
        }
    }

    /**
     * Pre-warms and persists a single newly backfilled closed UTC month in
     * {@code operational-analytics-cache.v1.json.gz} without re-scanning already-cached months.
     */
    void warmOperationalAnalyticsMonthQuietly(String monthKey) {
        if (stopRequested.get() || monthKey == null || monthKey.isBlank()) {
            return;
        }
        try {
            String currentUtcMonth = SubsystemHealthStore.monthKey(clock.instant().getEpochSecond());
            if (monthKey.compareTo(currentUtcMonth) >= 0) {
                return;
            }
            YearMonth ym = YearMonth.parse(monthKey);
            store.queryLaneMonthlyOperationalSummaries(ym, ym, stopRequested::get);
        } catch (Throwable t) {
            logger.warn("Post-backfill operational analytics cache warmup failed for {}: {}", monthKey, t.getMessage());
        }
    }

    /**
     * Triggers an immediate re-evaluation of Layer 1 + Layer 2 diagnostics from current rollups
     * and seeded events (called periodically during and at the end of historical backfill).
     */
    public EvaluationResult evaluateNow() throws IOException {
        return evaluateAndFlushNow();
    }

    /**
     * Synchronously commits in-flight accumulators, samples read-only host/UPS/TLS inspectors,
     * flushes dirty monthly shards, and runs a complete Layer 1 + Layer 2 DTC evaluation.
     */
    public EvaluationResult evaluateAndFlushNow() throws IOException {
        synchronized (evalMutationLock) {
            Instant now = clock.instant();
            pollHostAndPowerSnapshots(now);
            commitLiveAccumulatorsToStore();
            store.flushDirtyRollups();

            long endSec = now.getEpochSecond();
            long laneStartSec = endSec - (180L * 86_400L);
            long startSec = endSec - (30L * 86_400L);
            Map<String, List<LaneHourRollup>> lanes = enrichLaneLabelsFromLiveStates(
                    store.queryLaneRollups(laneStartSec, endSec, null));
            Map<String, List<MobileHourRollup>> mobiles = store.queryMobileRollups(startSec, endSec, null);
            List<HostHourRollup> hostSeries = store.queryHostRollups(startSec, endSec);

            List<DisconnectEvent> disconnects;
            synchronized (recentDisconnects) {
                disconnects = new ArrayList<>(recentDisconnects);
            }
            List<TamperEvent> tampers;
            synchronized (recentTampers) {
                tampers = new ArrayList<>(recentTampers);
            }

            ZoneId seasonalZone = getSeasonalTimeZone();
            Map<String, List<LaneMonthSeasonalSummary>> seasonalSummaries =
                    store.queryLaneMonthlySeasonalSummaries(SubsystemHealthStore.DEFAULT_SEASONAL_MAX_MONTHS, seasonalZone);

            ActiveDiagnosticsExtensionState ext = this.activeExtensionState;
            EvaluationResult eval = SubsystemHealthEvaluator.evaluate(
                    lanes,
                    mobiles,
                    hostSeries,
                    disconnects,
                    tampers,
                    store.snapshotIndicatorsByKey(),
                    latestHostStatus,
                    latestUpsStatus,
                    latestTlsStatus,
                    ext.advisorRegistry(),
                    ext.ruleRegistry(),
                    effectiveConfig(ext),
                    now,
                    seasonalSummaries,
                    seasonalZone
            );
            store.saveIndicators(eval.indicators());
            this.latestEvaluation = eval;
            return eval;
        }
    }

    private void pollHostAndPowerSnapshots(Instant now) {
        HostHealthStatus host = hostInspector.inspect();
        UpsStatus ups = upsInspector.inspect();
        GatewayTlsStatus tls = tlsInspector.inspect();
        this.latestHostStatus = host;
        this.latestUpsStatus = ups;
        this.latestTlsStatus = tls;

        boolean hasExternalHostTelemetry = (host.configured() && host.available())
                || (ups.configured() && ups.available())
                || (tls.available() && tls.daysRemaining() != null);
        if (!hasExternalHostTelemetry && liveHostHour == null) {
            return;
        }

        long hourSec = SubsystemHealthModels.truncateToUtcHourSec(now);
        synchronized (hostAccLock) {
            if (liveHostHour == null || liveHostHour.bucketHourEpochSec != hourSec) {
                if (liveHostHour != null) {
                    store.upsertHostRollup(liveHostHour);
                }
                liveHostHour = new HostHourRollup();
                liveHostHour.bucketHourEpochSec = hourSec;
                liveHostHour.bucketHourUtc = SubsystemHealthModels.hourIso(hourSec);
            }
            if (host.configured() && host.available()) {
                liveHostHour.osFamily = host.osFamily();
                liveHostHour.ssdModel = host.ssdModel();
                liveHostHour.nvmeWearPctUsed = host.nvmeWearPctUsed();
                liveHostHour.nvmeAvailableSparePct = host.nvmeAvailableSparePct();
                liveHostHour.nvmeMediaErrors = host.nvmeMediaErrors();
                liveHostHour.nvmeUnsafeShutdowns = host.nvmeUnsafeShutdowns();
                liveHostHour.nvmeTempCMax = maxNullable(liveHostHour.nvmeTempCMax, host.nvmeTempCMax());
                liveHostHour.nvmeProjectedEnduranceYrs = host.nvmeProjectedEnduranceYrs();
                liveHostHour.usbBackupWearPctUsed = host.usbBackupWearPctUsed();
                liveHostHour.hoursSinceVerifiedBackup = host.hoursSinceVerifiedBackup();
                liveHostHour.backupEnabled = host.backupEnabled();
                liveHostHour.diskUsedPct = host.diskUsedPct();
                liveHostHour.diskUsedBytes = host.diskUsedBytes();
                liveHostHour.diskTotalBytes = host.diskTotalBytes();
                liveHostHour.cpuTempCMax = maxNullable(liveHostHour.cpuTempCMax, host.cpuTempCMax());
                if (host.cpuThermalThrottleCount() != null) {
                    if (prevCpuThrottleCount != null && host.cpuThermalThrottleCount() > prevCpuThrottleCount) {
                        liveHostHour.cpuThermalThrottleDelta += (int) (host.cpuThermalThrottleCount() - prevCpuThrottleCount);
                    }
                    prevCpuThrottleCount = host.cpuThermalThrottleCount();
                    liveHostHour.cpuThermalThrottleCount = host.cpuThermalThrottleCount();
                }
                liveHostHour.nicLinkSpeedMbps = host.nicLinkSpeedMbps();
                if (host.nicRxTxErrors() != null) {
                    if (prevNicErrors != null && host.nicRxTxErrors() > prevNicErrors) {
                        liveHostHour.nicRxTxErrorsDelta += (host.nicRxTxErrors() - prevNicErrors);
                    }
                    prevNicErrors = host.nicRxTxErrors();
                }
                if (host.nicRxDropped() != null) {
                    if (prevNicDropped != null && host.nicRxDropped() > prevNicDropped) {
                        liveHostHour.nicRxDroppedDelta += (host.nicRxDropped() - prevNicDropped);
                    }
                    prevNicDropped = host.nicRxDropped();
                }
                if (host.nicCarrierChanges() != null) {
                    if (prevNicCarrierChanges != null && host.nicCarrierChanges() > prevNicCarrierChanges) {
                        liveHostHour.nicCarrierChangesDelta += (host.nicCarrierChanges() - prevNicCarrierChanges);
                    }
                    prevNicCarrierChanges = host.nicCarrierChanges();
                }
                if (host.ntpOffsetMs() != null) {
                    double absNtp = Math.abs(host.ntpOffsetMs());
                    liveHostHour.ntpMaxOffsetMs = maxNullable(liveHostHour.ntpMaxOffsetMs, absNtp);
                }
                liveHostHour.ntpSynced = host.ntpSynced();
            }

            if (tls.available() && tls.daysRemaining() != null) {
                liveHostHour.tlsCertDaysRemaining = tls.daysRemaining().intValue();
            }

            liveHostHour.upsStatus = ups.status();
            if (ups.configured() && ups.available()) {
                if (ups.onBattery() && !prevUpsOnBattery) {
                    liveHostHour.upsOnBatteryEvents++;
                }
                prevUpsOnBattery = ups.onBattery();
                if (ups.replaceBattery()) {
                    liveHostHour.upsReplaceBattery = true;
                }
                if (ups.inputVoltage() != null) {
                    if (liveHostHour.upsInputVoltageMin == null || ups.inputVoltage() < liveHostHour.upsInputVoltageMin) {
                        liveHostHour.upsInputVoltageMin = ups.inputVoltage();
                    }
                    if (ups.inputVoltage() > 0.0 && ups.inputVoltage() < 105.0) {
                        liveHostHour.upsBrownoutCount++;
                    }
                }
                if (ups.batteryChargePct() != null && ups.batteryChargePct() >= 95.0
                        && ups.batteryRuntimeSeconds() != null && ups.batteryRuntimeSeconds() > 0L) {
                    liveHostHour.upsFullChargeRuntimeMin = ups.batteryRuntimeSeconds() / 60.0;
                }
            }

            // Capture lightweight JVM engine vitals (O(1) MXBean reads)
            try {
                MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
                if (heap != null && heap.getMax() > 0L) {
                    liveHostHour.jvmHeapUsedPct = SubsystemHealthModels.round2((100.0 * heap.getUsed()) / (double) heap.getMax());
                }
                long gcMs = 0L;
                for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
                    if (gc.getCollectionTime() > 0L) {
                        gcMs += gc.getCollectionTime();
                    }
                }
                liveHostHour.jvmGcPauseMs = gcMs;
                liveHostHour.activeThreads = ManagementFactory.getThreadMXBean().getThreadCount();
            } catch (Exception ignored) {
            }
        }
    }

    private void commitLiveAccumulatorsToStore() {
        for (LiveLaneHourAccumulator acc : liveLaneHours.values()) {
            synchronized (acc) {
                store.upsertLaneRollup(acc.toRollup());
            }
        }
        for (LiveMobileHourAccumulator acc : liveMobileHours.values()) {
            synchronized (acc) {
                store.upsertMobileRollup(acc.toRollup());
            }
        }
        synchronized (hostAccLock) {
            if (liveHostHour != null) {
                store.upsertHostRollup(liveHostHour);
            }
        }
    }

    // =========================================================================
    // Live SensorHub EventBus Discovery & Non-Blocking Subscriptions
    // =========================================================================
    private void attachHubSubscriptions() {
        if (hub == null || hub.getModuleRegistry() == null || hub.getEventBus() == null) {
            return;
        }
        scanLoadedSystems();
        hub.getEventBus().newSubscription(ModuleEvent.class)
                .withTopicID(ModuleRegistry.EVENT_GROUP_ID)
                .subscribe(ev -> {
                    if (stopRequested.get()) {
                        return;
                    }
                    if (ev.getType() == ModuleEvent.Type.STATE_CHANGED
                            && ev.getNewState() == ModuleEvent.ModuleState.STARTED) {
                        scanLoadedSystems();
                    }
                })
                .thenAccept(sub -> registerSubscription("module-registry", sub));
    }

    private void scanLoadedSystems() {
        if (hub == null || hub.getModuleRegistry() == null) {
            return;
        }
        Collection<IModule<?>> modules = hub.getModuleRegistry().getLoadedModules();
        if (modules == null) {
            return;
        }
        for (IModule<?> mod : modules) {
            if (mod instanceof MobileDetectorSystem mobile) {
                attachMobileSystem(mobile);
            } else if (mod instanceof LaneSystem lane) {
                attachLaneSystem(lane);
            }
        }
    }

    private void attachLaneSystem(LaneSystem lane) {
        if (lane == null || lane.getUniqueIdentifier() == null) {
            return;
        }
        String laneUid = lane.getUniqueIdentifier();
        String laneLabel = BuiltInRuleHelpers.safeLabel(lane.getName(), laneUid);
        String family = detectLaneEquipmentFamily(lane);
        String opView = extractOperationalView(lane);
        ensureLaneState(laneUid, laneLabel, family, "", opView);

        // Subscribe to lane-level occupancy and vehicleOcr outputs
        subscribeOutputIfPresent(lane.getOutputs().get("occupancy"), "lane-occ:" + laneUid,
                ev -> handleOccupancyDataEvent(laneUid, laneLabel, family, opView, ev));
        subscribeOutputIfPresent(lane.getOutputs().get("vehicleOcr"), "lane-ocr:" + laneUid,
                ev -> handleOcrDataEvent(laneUid, laneLabel, family, opView, ev));
        operatorAssessmentManager.attachLaneSystem(lane);

        // Subscribe to child RPM and Camera member outputs
        for (Object memberObj : lane.getMembers().values()) {
            if (memberObj instanceof FFMPEGSensorBase<?> cam) {
                subscribeOutputIfPresent(cam.getOutputs().get("connectionStatus"), "cam-conn:" + laneUid + ":" + cam.getLocalID(),
                        ev -> handleCameraConnDataEvent(laneUid, laneLabel, family, opView, ev));
            } else if (memberObj instanceof AbstractSensorModule<?> sensor) {
                String sId = sensor.getLocalID();
                subscribeOutputIfPresent(sensor.getOutputs().get("gammaCounts"), "rpm-gamma:" + laneUid + ":" + sId,
                        ev -> handleGammaDataEvent(laneUid, laneLabel, family, opView, ev));
                subscribeOutputIfPresent(sensor.getOutputs().get("neutronCounts"), "rpm-neutron:" + laneUid + ":" + sId,
                        ev -> handleNeutronDataEvent(laneUid, laneLabel, family, opView, ev));
                subscribeOutputIfPresent(sensor.getOutputs().get("tamper"), "rpm-tamper:" + laneUid + ":" + sId,
                        ev -> handleTamperDataEvent(laneUid, laneLabel, family, opView, ev));
                subscribeOutputIfPresent(sensor.getOutputs().get("speed"), "rpm-speed:" + laneUid + ":" + sId,
                        ev -> handleSpeedDataEvent(laneUid, laneLabel, family, opView, ev));
                subscribeOutputIfPresent(sensor.getOutputs().get("connectionStatus"), "rpm-conn:" + laneUid + ":" + sId,
                        ev -> handleRpmConnDataEvent(laneUid, laneLabel, family, opView, ev));
                subscribeOutputIfPresent(sensor.getOutputs().get("setupGamma"), "rpm-setup-gamma:" + laneUid + ":" + sId,
                        ev -> handleSetupGammaDataEvent(laneUid, laneLabel, family, opView, ev));
                subscribeOutputIfPresent(sensor.getOutputs().get("setupNeutron"), "rpm-setup-neutron:" + laneUid + ":" + sId,
                        ev -> handleSetupNeutronDataEvent(laneUid, laneLabel, family, opView, ev));
            }
        }
    }

    private void attachMobileSystem(MobileDetectorSystem mobile) {
        if (mobile == null || mobile.getUniqueIdentifier() == null) {
            return;
        }
        String devUid = mobile.getUniqueIdentifier();
        String label = BuiltInRuleHelpers.safeLabel(mobile.getName(), devUid);
        String model = detectMobileModel(mobile);
        for (Object memberObj : mobile.getMembers().values()) {
            if (memberObj instanceof AbstractSensorModule<?> sensor) {
                subscribeOutputIfPresent(sensor.getOutputs().get("status"), "mob-status:" + devUid,
                        ev -> handleMobileStatusEvent(devUid, label, model, ev));
                subscribeOutputIfPresent(sensor.getOutputs().get("connectionStatus"), "mob-conn:" + devUid,
                        ev -> handleMobileConnEvent(devUid, label, model, ev));
            }
        }
    }

    private void subscribeOutputIfPresent(
            IStreamingDataInterface output,
            String key,
            java.util.function.Consumer<DataEvent> handler
    ) {
        if (output == null || output.getParentProducer() == null
                || output.getParentProducer().getUniqueIdentifier() == null
                || subscriptions.containsKey(key) || hub == null || hub.getEventBus() == null) {
            return;
        }
        String topic = EventUtils.getDataStreamDataTopicID(
                output.getParentProducer().getUniqueIdentifier(), output.getName());
        hub.getEventBus().newSubscription(DataEvent.class)
                .withTopicID(topic)
                .subscribe(ev -> {
                    if (!stopRequested.get()) {
                        try {
                            handler.accept(ev);
                        } catch (Throwable ignored) {
                            // Never throw onto hot EventBus publisher threads.
                        }
                    }
                })
                .thenAccept(sub -> registerSubscription(key, sub));
    }

    private void registerSubscription(String key, Flow.Subscription sub) {
        if (sub == null) {
            return;
        }
        if (stopRequested.get()) {
            sub.cancel();
            return;
        }
        Flow.Subscription prev = subscriptions.put(key, sub);
        if (prev != null && prev != sub) {
            prev.cancel();
        }
        sub.request(Long.MAX_VALUE);
    }

    private void handleGammaDataEvent(String laneUid, String laneLabel, String family, String opView, DataEvent ev) {
        if (ev == null || ev.getRecords() == null) return;
        for (DataBlock rec : ev.getRecords()) {
            if (rec == null || rec.getAtomCount() < 3) continue;
            Instant ts = extractTimestamp(ev, rec);
            String alarmState = safeAtomString(rec, 1);
            double gross = safeAtomDouble(rec, 2);
            double[] ch = null;
            if (rec.getAtomCount() >= 7) {
                ch = new double[]{
                        safeAtomDouble(rec, 3),
                        safeAtomDouble(rec, 4),
                        safeAtomDouble(rec, 5),
                        safeAtomDouble(rec, 6)
                };
            }
            recordGammaSample(laneUid, laneLabel, family, opView, ts, alarmState, gross, ch);
        }
    }

    private void handleNeutronDataEvent(String laneUid, String laneLabel, String family, String opView, DataEvent ev) {
        if (ev == null || ev.getRecords() == null) return;
        for (DataBlock rec : ev.getRecords()) {
            if (rec == null || rec.getAtomCount() < 3) continue;
            Instant ts = extractTimestamp(ev, rec);
            String alarmState = safeAtomString(rec, 1);
            double gross = safeAtomDouble(rec, 2);
            double[] ch = null;
            if (rec.getAtomCount() >= 7) {
                ch = new double[]{
                        safeAtomDouble(rec, 3),
                        safeAtomDouble(rec, 4),
                        safeAtomDouble(rec, 5),
                        safeAtomDouble(rec, 6)
                };
            }
            recordNeutronSample(laneUid, laneLabel, family, opView, ts, alarmState, gross, ch);
        }
    }

    private void handleTamperDataEvent(String laneUid, String laneLabel, String family, String opView, DataEvent ev) {
        if (ev == null || ev.getRecords() == null) return;
        for (DataBlock rec : ev.getRecords()) {
            if (rec == null || rec.getAtomCount() < 2) continue;
            recordTamper(laneUid, laneLabel, family, opView, extractTimestamp(ev, rec), rec.getBooleanValue(1));
        }
    }

    private void handleSpeedDataEvent(String laneUid, String laneLabel, String family, String opView, DataEvent ev) {
        if (ev == null || ev.getRecords() == null) return;
        for (DataBlock rec : ev.getRecords()) {
            if (rec == null || rec.getAtomCount() < 4) continue;
            recordSpeed(laneUid, laneLabel, family, opView, extractTimestamp(ev, rec), safeAtomDouble(rec, 3));
        }
    }

    private void handleRpmConnDataEvent(String laneUid, String laneLabel, String family, String opView, DataEvent ev) {
        if (ev == null || ev.getRecords() == null) return;
        for (DataBlock rec : ev.getRecords()) {
            if (rec == null || rec.getAtomCount() < 2) continue;
            recordRpmConnection(laneUid, laneLabel, family, opView, extractTimestamp(ev, rec), rec.getBooleanValue(1));
        }
    }

    private void handleCameraConnDataEvent(String laneUid, String laneLabel, String family, String opView, DataEvent ev) {
        if (ev == null || ev.getRecords() == null) return;
        for (DataBlock rec : ev.getRecords()) {
            if (rec == null || rec.getAtomCount() < 2) continue;
            recordCameraStatus(laneUid, laneLabel, family, opView, extractTimestamp(ev, rec), rec.getBooleanValue(1), null);
        }
    }

    private void handleSetupGammaDataEvent(String laneUid, String laneLabel, String family, String opView, DataEvent ev) {
        if (ev == null || ev.getRecords() == null) return;
        for (DataBlock rec : ev.getRecords()) {
            if (rec == null || rec.getAtomCount() < 16) continue;
            Instant ts = extractTimestamp(ev, rec);
            int highBg = (int) Math.round(safeAtomDouble(rec, 1));
            int lowBg = (int) Math.round(safeAtomDouble(rec, 2));
            int holdin = (int) Math.round(safeAtomDouble(rec, 4));
            double nSigma = safeAtomDouble(rec, 5);
            String detectors = safeAtomString(rec, 6);
            double cLld = safeAtomDouble(rec, 7);
            double cUld = safeAtomDouble(rec, 8);
            double sLld = safeAtomDouble(rec, 12);
            double sUld = safeAtomDouble(rec, 13);
            int bgTime = (int) Math.round(safeAtomDouble(rec, 14));
            double bgSigma = safeAtomDouble(rec, 15);
            recordSetupGamma(laneUid, laneLabel, family, opView, ts,
                    highBg, lowBg, holdin, nSigma, detectors, cLld, cUld, sLld, sUld, bgTime, bgSigma);
        }
    }

    private void handleSetupNeutronDataEvent(String laneUid, String laneLabel, String family, String opView, DataEvent ev) {
        if (ev == null || ev.getRecords() == null) return;
        for (DataBlock rec : ev.getRecords()) {
            if (rec == null || rec.getAtomCount() < 11) continue;
            Instant ts = extractTimestamp(ev, rec);
            int highBg = (int) Math.round(safeAtomDouble(rec, 1));
            double alpha = safeAtomDouble(rec, 3);
            double zMax = safeAtomDouble(rec, 4);
            int bgTime = (int) Math.round(safeAtomDouble(rec, 6));
            double cLld = safeAtomDouble(rec, 7);
            double cUld = safeAtomDouble(rec, 8);
            double sLld = safeAtomDouble(rec, 9);
            double sUld = safeAtomDouble(rec, 10);
            recordSetupNeutron(laneUid, laneLabel, family, opView, ts,
                    highBg, alpha, zMax, bgTime, cLld, cUld, sLld, sUld);
        }
    }

    private void handleOccupancyDataEvent(String laneUid, String laneLabel, String family, String opView, DataEvent ev) {
        if (ev == null || ev.getRecords() == null) return;
        for (DataBlock rec : ev.getRecords()) {
            if (rec == null || rec.getAtomCount() < 8) continue;
            Instant ts = extractTimestamp(ev, rec);
            int dailyCounter = (int) Math.round(safeAtomDouble(rec, 1));
            double startS = safeAtomDouble(rec, 2);
            double endS = safeAtomDouble(rec, 3);
            double dur = (endS > startS && startS > 0.0) ? (endS - startS) : 3.0;
            boolean gammaAlarm = rec.getBooleanValue(5);
            boolean neutronAlarm = rec.getBooleanValue(6);
            double maxGamma = safeAtomDouble(rec, 7);
            recordOccupancy(laneUid, laneLabel, family, opView, ts, dur, gammaAlarm, neutronAlarm, maxGamma, null, dailyCounter);
        }
    }

    private void handleOcrDataEvent(String laneUid, String laneLabel, String family, String opView, DataEvent ev) {
        if (ev == null || ev.getRecords() == null) return;
        for (DataBlock rec : ev.getRecords()) {
            if (rec == null || rec.getAtomCount() < 5) continue;
            Instant ts = extractTimestamp(ev, rec);
            double conf = safeAtomDouble(rec, 4);
            recordOcrAttempt(laneUid, laneLabel, family, opView, ts, conf > 0.0, conf);
        }
    }

    private void handleMobileStatusEvent(String devUid, String label, String model, DataEvent ev) {
        if (ev == null || ev.getRecords() == null) return;
        for (DataBlock rec : ev.getRecords()) {
            if (rec == null || rec.getAtomCount() < 2) continue;
            Instant ts = extractTimestamp(ev, rec);
            double battPct = safeAtomDouble(rec, 1);
            recordMobileTelemetry(devUid, label, model, "unknown", ts, battPct, null, null, false, null, null, null, null);
        }
    }

    private void handleMobileConnEvent(String devUid, String label, String model, DataEvent ev) {
        if (ev == null || ev.getRecords() == null) return;
        for (DataBlock rec : ev.getRecords()) {
            if (rec == null || rec.getAtomCount() < 2) continue;
            if (!rec.getBooleanValue(1)) {
                LiveMobileHourAccumulator acc = getOrRotateMobileAcc(devUid, label, model, "unknown", extractTimestamp(ev, rec));
                synchronized (acc) {
                    acc.disconnectCount++;
                    acc.offlineSeconds += 30;
                }
            }
        }
    }

    // =========================================================================
    // Public / Deterministic Ingestion APIs (Live + Test + Seeder Parity)
    // =========================================================================
    public void recordGammaSample(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp,
            String alarmState,
            double grossCount,
            double[] channelCounts4
    ) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveLaneRuntimeState st = ensureLaneState(laneUid, laneLabel, equipmentFamily, "", operationalView);
        LiveLaneHourAccumulator acc = getOrRotateLaneAcc(st, ts);
        String stateUpper = alarmState != null ? alarmState.trim().toUpperCase(Locale.ROOT) : "BACKGROUND";

        synchronized (acc) {
            if (stateUpper.contains("GAMMA HIGH")) {
                acc.gammaHighCount++;
                acc.addFaultTick(ts, "GAMMA_HIGH", Severity.ADVISORY.name());
                st.lastGammaHighMs = ts.toEpochMilli();
            } else if (stateUpper.contains("GAMMA LOW")) {
                acc.gammaLowCount++;
                acc.addFaultTick(ts, "GAMMA_LOW", Severity.MAINTENANCE.name());
            } else if (stateUpper.contains("ALARM")) {
                st.lastGammaAlarmMs = ts.toEpochMilli();
            } else {
                // Background sample
                if (Double.isFinite(grossCount) && grossCount >= 0.0) {
                    acc.gammaAcc.accept(grossCount);
                    acc.gammaP50.accept(grossCount);
                    acc.gammaP95.accept(grossCount);

                    // Quick-recovery Gamma High detection (returned within 5% of nominal within 5 min)
                    if (st.lastGammaHighMs > 0L
                            && (ts.toEpochMilli() - st.lastGammaHighMs) <= 300_000L
                            && st.emaGammaBg > 0.0
                            && Math.abs(grossCount - st.emaGammaBg) <= st.emaGammaBg * 0.05) {
                        acc.gammaHighQuickRecoveryCount++;
                        st.lastGammaHighMs = 0L;
                    }

                    // Background suppression dip detection (>=10% below running nominal EMA)
                    if (st.emaGammaBg > 10.0 && grossCount <= st.emaGammaBg * 0.90) {
                        acc.bgSuppressionDipCount++;
                    }
                    if (st.emaGammaBg <= 0.0) {
                        st.emaGammaBg = grossCount;
                    } else if (grossCount > st.emaGammaBg * 0.85 && grossCount < st.emaGammaBg * 1.15) {
                        st.emaGammaBg = 0.95 * st.emaGammaBg + 0.05 * grossCount;
                    }
                }
                if (channelCounts4 != null && channelCounts4.length == 4) {
                    acc.hasGammaChannels = true;
                    for (int c = 0; c < 4; c++) {
                        double v = channelCounts4[c];
                        if (!Double.isFinite(v) || v < 0.0) continue;
                        double prevMean = acc.gammaChAcc[c].mean();
                        long prevCnt = acc.gammaChAcc[c].count();
                        acc.gammaChAcc[c].accept(v);
                        if (prevCnt >= 5 && prevMean > 5.0) {
                            double highThresh = SubsystemHealthEvaluator.gammaBidirectionalHighThreshold(prevMean);
                            double lowThresh = SubsystemHealthEvaluator.gammaBidirectionalLowThreshold(prevMean);
                            if (v > highThresh) acc.gammaChHighSpikeSeen[c] = true;
                            if (v < lowThresh) acc.gammaChLowSpikeSeen[c] = true;
                            if (acc.gammaChHighSpikeSeen[c] && acc.gammaChLowSpikeSeen[c]) {
                                acc.gammaChBidirectionalSpikes[c]++;
                                acc.gammaChHighSpikeSeen[c] = false;
                                acc.gammaChLowSpikeSeen[c] = false;
                            }
                        }
                    }
                }
            }
        }
    }

    public void recordNeutronSample(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp,
            String alarmState,
            double grossCount,
            double[] channelCounts4
    ) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveLaneRuntimeState st = ensureLaneState(laneUid, laneLabel, equipmentFamily, "", operationalView);
        LiveLaneHourAccumulator acc = getOrRotateLaneAcc(st, ts);
        String stateUpper = alarmState != null ? alarmState.trim().toUpperCase(Locale.ROOT) : "BACKGROUND";

        synchronized (acc) {
            if (stateUpper.contains("NEUTRON HIGH")) {
                acc.neutronHighCount++;
            } else if (stateUpper.contains("ALARM")) {
                // Master-pillar RF gamma->neutron crosstalk check
                if (channelCounts4 != null && channelCounts4.length == 4
                        && st.lastGammaAlarmMs > 0L
                        && Math.abs(ts.toEpochMilli() - st.lastGammaAlarmMs) <= 5_000L) {
                    double master = channelCounts4[0] + channelCounts4[1];
                    double slave = channelCounts4[2] + channelCounts4[3];
                    if (master >= 4.0 * Math.max(1.0, slave)) {
                        acc.masterOnlyGammaInducedNeutronAlarms++;
                    }
                }
            } else {
                if (Double.isFinite(grossCount) && grossCount >= 0.0) {
                    acc.neutronAcc.accept(grossCount);
                    acc.neutronP50.accept(grossCount);
                    acc.neutronP95.accept(grossCount);
                }
                if (channelCounts4 != null && channelCounts4.length == 4) {
                    acc.hasNeutronChannels = true;
                    for (int c = 0; c < 4; c++) {
                        double v = channelCounts4[c];
                        if (!Double.isFinite(v) || v < 0.0) continue;
                        acc.neutronChAcc[c].accept(v);
                        double sibSum = 0.0;
                        for (int o = 0; o < 4; o++) {
                            if (o != c) sibSum += Math.max(0.0, channelCounts4[o]);
                        }
                        double sibAvg = sibSum / 3.0;
                        if (v >= SubsystemHealthEvaluator.neutronSingleChannelSpikeThreshold(sibAvg)) {
                            acc.neutronChSpikes[c]++;
                        }
                    }
                }
            }
        }
    }

    public void recordOccupancy(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp,
            double durationSeconds,
            boolean gammaAlarm,
            boolean neutronAlarm,
            double maxGammaCount,
            Double speedKph
    ) {
        recordOccupancy(laneUid, laneLabel, equipmentFamily, operationalView, timestamp,
                durationSeconds, gammaAlarm, neutronAlarm, maxGammaCount, speedKph, null);
    }

    public void recordOccupancy(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp,
            double durationSeconds,
            boolean gammaAlarm,
            boolean neutronAlarm,
            double maxGammaCount,
            Double speedKph,
            Integer dailyOccupancyCounter
    ) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveLaneRuntimeState st = ensureLaneState(laneUid, laneLabel, equipmentFamily, "", operationalView);
        LiveLaneHourAccumulator acc = getOrRotateLaneAcc(st, ts);

        synchronized (acc) {
            acc.occupancyCount++;
            if (gammaAlarm) {
                acc.gammaAlarmCount++;
                st.lastGammaAlarmMs = ts.toEpochMilli();
                // Sub-threshold gamma alarm: peak gamma below nominal alarm threshold (e.g. ema + 4*sqrt(ema))
                double nominalThreshold = st.latestGammaThreshold > 0.0
                        ? st.latestGammaThreshold
                        : (st.emaGammaBg > 0.0 ? st.emaGammaBg + 4.0 * Math.sqrt(st.emaGammaBg) : 0.0);
                if (nominalThreshold > 0.0 && maxGammaCount > 0.0 && maxGammaCount < nominalThreshold) {
                    acc.subThresholdGammaAlarmCount++;
                }
            }
            if (neutronAlarm) {
                acc.neutronAlarmCount++;
            }
            if (gammaAlarm && neutronAlarm) {
                acc.gammaAndNeutronAlarmCount++;
            }
            if (durationSeconds > 0.0 && durationSeconds < 1.0) {
                acc.ghostOccupancyLt1s++;
                acc.addFaultTick(ts, "GHOST_OCC", Severity.ADVISORY.name());
            }
            if (speedKph == null || !Double.isFinite(speedKph) || speedKph <= 0.0) {
                acc.speedMissingOrZero++;
            } else if (speedKph > 100.0) {
                acc.speedArtifactGt100Count++;
            } else {
                int bin = Math.max(1, Math.min(100, (int) Math.round(speedKph)));
                acc.speedHistogramKph[bin]++;
                acc.speedSampleCount++;
                if (speedKph > 8.0) {
                    acc.speedAbove8KphCount++;
                }
            }
            if (dailyOccupancyCounter != null && dailyOccupancyCounter >= 0) {
                trackDailyOccupancyCounter(st, acc, ts, dailyOccupancyCounter);
            }
        }
    }

    /**
     * Passively inspects a raw Rapiscan daily-file CSV line ({@code SG1}, {@code SG2}, {@code SG3},
     * {@code SN1}, {@code SN2}, or {@code GX}) for unexpected power cycles, program-mode parameter edits,
     * disabled detector bitmask changes, and controller midnight rollover clock skew.
     */
    public void recordDailyFileLine(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp,
            String csvLine
    ) {
        if (csvLine == null || csvLine.isBlank()) {
            return;
        }
        String[] tokens = csvLine.split(",");
        if (tokens.length < 2) {
            return;
        }
        String msgType = tokens[0].trim().toUpperCase(Locale.ROOT);
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveLaneRuntimeState st = ensureLaneState(laneUid, laneLabel, equipmentFamily, "", operationalView);
        LiveLaneHourAccumulator acc = getOrRotateLaneAcc(st, ts);

        synchronized (acc) {
            try {
                switch (msgType) {
                    case "SG1" -> {
                        if (tokens.length >= 6) {
                            applySg1Snapshot(st, acc, ts,
                                    Integer.parseInt(tokens[1].trim()),
                                    Integer.parseInt(tokens[2].trim()),
                                    Integer.parseInt(tokens[4].trim()),
                                    Double.parseDouble(tokens[5].trim()));
                        }
                    }
                    case "SG2" -> {
                        if (tokens.length >= 4) {
                            applySg2Snapshot(st, acc, ts,
                                    tokens[1].trim(),
                                    Double.parseDouble(tokens[2].trim()),
                                    Double.parseDouble(tokens[3].trim()));
                        }
                    }
                    case "SG3" -> {
                        if (tokens.length >= 5) {
                            applySg3Snapshot(st, acc, ts,
                                    Double.parseDouble(tokens[1].trim()),
                                    Double.parseDouble(tokens[2].trim()),
                                    Integer.parseInt(tokens[3].trim()),
                                    Double.parseDouble(tokens[4].trim()));
                        }
                    }
                    case "SN1" -> {
                        if (tokens.length >= 7) {
                            applySn1Snapshot(st, acc, ts,
                                    Integer.parseInt(tokens[1].trim()),
                                    Double.parseDouble(tokens[3].trim()),
                                    Double.parseDouble(tokens[4].trim()),
                                    Integer.parseInt(tokens[6].trim()));
                        }
                    }
                    case "SN2" -> {
                        if (tokens.length >= 5) {
                            applySn2Snapshot(st, acc, ts,
                                    Double.parseDouble(tokens[1].trim()),
                                    Double.parseDouble(tokens[2].trim()),
                                    Double.parseDouble(tokens[3].trim()),
                                    Double.parseDouble(tokens[4].trim()));
                        }
                    }
                    case "GX" -> {
                        int counter = Integer.parseInt(tokens[1].trim());
                        trackDailyOccupancyCounter(st, acc, ts, counter);
                    }
                    default -> {
                        // Other daily-file lines (GB, NB, GS, GA, NS, NA, SP, TT, TC) are ingested via typed streams.
                    }
                }
            } catch (NumberFormatException ignored) {
                // Ignore malformed lines without throwing onto live threads.
            }
        }
    }

    public void recordSetupGamma(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp,
            int highBgFault,
            int lowBgFault,
            int occupancyHoldin,
            double nSigma,
            String detectorsMask,
            double controlLld,
            double controlUld,
            double slaveLld,
            double slaveUld,
            int backgroundTime,
            double backgroundSigma
    ) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveLaneRuntimeState st = ensureLaneState(laneUid, laneLabel, equipmentFamily, "", operationalView);
        LiveLaneHourAccumulator acc = getOrRotateLaneAcc(st, ts);
        synchronized (acc) {
            boolean c1 = applySg1Snapshot(st, acc, ts, highBgFault, lowBgFault, occupancyHoldin, nSigma);
            boolean c2 = applySg2Snapshot(st, acc, ts, detectorsMask, controlLld, controlUld);
            boolean c3 = applySg3Snapshot(st, acc, ts, slaveLld, slaveUld, backgroundTime, backgroundSigma);
            if (!c1 && !c2 && !c3) {
                // Timing checks already ran inside the individual apply helpers (deduped within 60s).
            }
        }
    }

    public void recordSetupNeutron(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp,
            int highBgFault,
            double alphaValue,
            double zMaxValue,
            int backgroundTime,
            double controlLld,
            double controlUld,
            double slaveLld,
            double slaveUld
    ) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveLaneRuntimeState st = ensureLaneState(laneUid, laneLabel, equipmentFamily, "", operationalView);
        LiveLaneHourAccumulator acc = getOrRotateLaneAcc(st, ts);
        synchronized (acc) {
            applySn1Snapshot(st, acc, ts, highBgFault, alphaValue, zMaxValue, backgroundTime);
            applySn2Snapshot(st, acc, ts, controlLld, controlUld, slaveLld, slaveUld);
        }
    }

    private void trackDailyOccupancyCounter(
            LiveLaneRuntimeState st,
            LiveLaneHourAccumulator acc,
            Instant ts,
            int counter
    ) {
        LocalDate curDate = ts.atZone(ZoneOffset.UTC).toLocalDate();
        double distMin = minutesFromUtcMidnight(ts);
        if (st.lastDailyOccupancyCounter != null && st.lastDailyOccupancyDateUtc != null) {
            boolean sameDay = curDate.equals(st.lastDailyOccupancyDateUtc);
            // Same-day counter resets reveal unexpected mid-day power cycles (>120 min from UTC midnight)
            // or skewed midnight rollovers (15..120 min from UTC midnight). A new UTC day's first vehicle
            // arriving at e.g. 00:24 UTC with counter=1 is normal light traffic, not controller clock skew.
            if (sameDay && counter < st.lastDailyOccupancyCounter && counter <= 1) {
                if (distMin > 120.0) {
                    recordUnexpectedPowerCycle(st, acc, ts);
                } else if (distMin > 15.0 && st.lastDailyOccupancyCounter >= 2) {
                    acc.controllerClockSkewMinutes = maxNullable(acc.controllerClockSkewMinutes, distMin);
                }
            }
        }
        st.lastDailyOccupancyCounter = counter;
        st.lastDailyOccupancyDateUtc = curDate;
    }

    private boolean applySg1Snapshot(
            LiveLaneRuntimeState st,
            LiveLaneHourAccumulator acc,
            Instant ts,
            int highBg,
            int lowBg,
            int holdin,
            double nSigma
    ) {
        boolean hadBaseline = st.hasSg1Snapshot;
        List<String> diffs = new ArrayList<>();
        if (hadBaseline) {
            if (st.sgHighBg != highBg) diffs.add("GH_fault " + st.sgHighBg + "->" + highBg);
            if (st.sgLowBg != lowBg) diffs.add("GL_fault " + st.sgLowBg + "->" + lowBg);
            if (st.sgHoldin != holdin) diffs.add("holdIn " + st.sgHoldin + "->" + holdin);
            if (Math.abs(st.sgNSigma - nSigma) > 1e-4) {
                diffs.add(String.format(Locale.US, "nSigma %.2f->%.2f", st.sgNSigma, nSigma));
            }
        }
        st.hasSg1Snapshot = true;
        st.sgHighBg = highBg;
        st.sgLowBg = lowBg;
        st.sgHoldin = holdin;
        st.sgNSigma = nSigma;
        return recordSetupTimingAndDiffs(st, acc, ts, hadBaseline, diffs, false);
    }

    private boolean applySg2Snapshot(
            LiveLaneRuntimeState st,
            LiveLaneHourAccumulator acc,
            Instant ts,
            String detectorsMask,
            double cLld,
            double cUld
    ) {
        String normMask = detectorsMask != null ? detectorsMask.trim() : "";
        boolean hadBaseline = st.hasSg2Snapshot;
        boolean maskDropped = false;
        List<String> diffs = new ArrayList<>();
        if (hadBaseline) {
            if (!normMask.isEmpty() && !Objects.equals(st.sgDetectors, normMask)) {
                diffs.add("detectors " + st.sgDetectors + "->" + normMask);
                maskDropped = detectorMaskDroppedActiveChannel(st.sgDetectors, normMask);
            }
            if (Math.abs(st.sgControlLld - cLld) > 1e-4) {
                diffs.add(String.format(Locale.US, "ctrlLLD %.3f->%.3f", st.sgControlLld, cLld));
            }
            if (Math.abs(st.sgControlUld - cUld) > 1e-4) {
                diffs.add(String.format(Locale.US, "ctrlULD %.3f->%.3f", st.sgControlUld, cUld));
            }
        }
        st.hasSg2Snapshot = true;
        if (!normMask.isEmpty()) {
            st.sgDetectors = normMask;
            acc.latestDetectorMask = normMask;
        }
        st.sgControlLld = cLld;
        st.sgControlUld = cUld;
        return recordSetupTimingAndDiffs(st, acc, ts, hadBaseline, diffs, maskDropped);
    }

    private boolean applySg3Snapshot(
            LiveLaneRuntimeState st,
            LiveLaneHourAccumulator acc,
            Instant ts,
            double sLld,
            double sUld,
            int bgTime,
            double bgSigma
    ) {
        boolean hadBaseline = st.hasSg3Snapshot;
        List<String> diffs = new ArrayList<>();
        if (hadBaseline) {
            if (Math.abs(st.sgSlaveLld - sLld) > 1e-4) {
                diffs.add(String.format(Locale.US, "slaveLLD %.3f->%.3f", st.sgSlaveLld, sLld));
            }
            if (Math.abs(st.sgSlaveUld - sUld) > 1e-4) {
                diffs.add(String.format(Locale.US, "slaveULD %.3f->%.3f", st.sgSlaveUld, sUld));
            }
            if (st.sgBgTime != bgTime) diffs.add("gammaBgTime " + st.sgBgTime + "->" + bgTime);
            if (Math.abs(st.sgBgSigma - bgSigma) > 1e-4) {
                diffs.add(String.format(Locale.US, "bgSigma %.2f->%.2f", st.sgBgSigma, bgSigma));
            }
        }
        st.hasSg3Snapshot = true;
        st.sgSlaveLld = sLld;
        st.sgSlaveUld = sUld;
        st.sgBgTime = bgTime;
        st.sgBgSigma = bgSigma;
        return recordSetupTimingAndDiffs(st, acc, ts, hadBaseline, diffs, false);
    }

    private boolean applySn1Snapshot(
            LiveLaneRuntimeState st,
            LiveLaneHourAccumulator acc,
            Instant ts,
            int highBg,
            double alpha,
            double zMax,
            int bgTime
    ) {
        boolean hadBaseline = st.hasSn1Snapshot;
        List<String> diffs = new ArrayList<>();
        if (hadBaseline) {
            if (st.snHighBg != highBg) diffs.add("NH_fault " + st.snHighBg + "->" + highBg);
            if (Math.abs(st.snAlpha - alpha) > 1e-4) {
                diffs.add(String.format(Locale.US, "nAlpha %.2f->%.2f", st.snAlpha, alpha));
            }
            if (Math.abs(st.snZMax - zMax) > 1e-3) {
                diffs.add(String.format(Locale.US, "nZMax %.1f->%.1f", st.snZMax, zMax));
            }
            if (st.snBgTime != bgTime) diffs.add("nBgTime " + st.snBgTime + "->" + bgTime);
        }
        st.hasSn1Snapshot = true;
        st.snHighBg = highBg;
        st.snAlpha = alpha;
        st.snZMax = zMax;
        st.snBgTime = bgTime;
        return recordSetupTimingAndDiffs(st, acc, ts, hadBaseline, diffs, false);
    }

    private boolean applySn2Snapshot(
            LiveLaneRuntimeState st,
            LiveLaneHourAccumulator acc,
            Instant ts,
            double cLld,
            double cUld,
            double sLld,
            double sUld
    ) {
        boolean hadBaseline = st.hasSn2Snapshot;
        List<String> diffs = new ArrayList<>();
        if (hadBaseline) {
            if (Math.abs(st.snControlLld - cLld) > 1e-4) {
                diffs.add(String.format(Locale.US, "nCtrlLLD %.3f->%.3f", st.snControlLld, cLld));
            }
            if (Math.abs(st.snControlUld - cUld) > 1e-4) {
                diffs.add(String.format(Locale.US, "nCtrlULD %.3f->%.3f", st.snControlUld, cUld));
            }
            if (Math.abs(st.snSlaveLld - sLld) > 1e-4) {
                diffs.add(String.format(Locale.US, "nSlaveLLD %.3f->%.3f", st.snSlaveLld, sLld));
            }
            if (Math.abs(st.snSlaveUld - sUld) > 1e-4) {
                diffs.add(String.format(Locale.US, "nSlaveULD %.3f->%.3f", st.snSlaveUld, sUld));
            }
        }
        st.hasSn2Snapshot = true;
        st.snControlLld = cLld;
        st.snControlUld = cUld;
        st.snSlaveLld = sLld;
        st.snSlaveUld = sUld;
        return recordSetupTimingAndDiffs(st, acc, ts, hadBaseline, diffs, false);
    }

    private boolean recordSetupTimingAndDiffs(
            LiveLaneRuntimeState st,
            LiveLaneHourAccumulator acc,
            Instant ts,
            boolean hadBaseline,
            List<String> diffs,
            boolean maskDropped
    ) {
        double distMin = minutesFromUtcMidnight(ts);
        LocalDate curDate = ts.atZone(ZoneOffset.UTC).toLocalDate();
        boolean changed = !diffs.isEmpty();

        if (changed) {
            acc.setupConfigChangeCount++;
            appendSetupSummary(acc, String.join(", ", diffs));
            acc.addFaultTick(ts, maskDropped ? "DETECTOR_MASK_CHANGE" : "SETUP_CHANGE",
                    maskDropped ? Severity.MAINTENANCE.name() : Severity.ADVISORY.name());
        }
        if (maskDropped) {
            acc.detectorDisabledMaskChanged++;
        }

        if (distMin <= 30.0) {
            st.lastMidnightSetupDateUtc = curDate;
            if (distMin > 15.0) {
                acc.controllerClockSkewMinutes = maxNullable(acc.controllerClockSkewMinutes, distMin);
            }
        } else if (distMin <= 120.0 && !changed && !curDate.equals(st.lastMidnightSetupDateUtc)) {
            st.lastMidnightSetupDateUtc = curDate;
            acc.controllerClockSkewMinutes = maxNullable(acc.controllerClockSkewMinutes, distMin);
        } else if (hadBaseline && !changed) {
            // Setup lines re-emitted mid-day without parameter edits -> unexpected controller restart / power cycle
            recordUnexpectedPowerCycle(st, acc, ts);
        }
        return changed;
    }

    private void recordUnexpectedPowerCycle(LiveLaneRuntimeState st, LiveLaneHourAccumulator acc, Instant ts) {
        long nowMs = ts.toEpochMilli();
        if (st.lastPowerCycleRecordedMs > 0L && Math.abs(nowMs - st.lastPowerCycleRecordedMs) <= 60_000L) {
            return;
        }
        st.lastPowerCycleRecordedMs = nowMs;
        acc.unexpectedPowerCycleCount++;
        acc.addFaultTick(ts, "POWER_CYCLE", Severity.ADVISORY.name());
    }

    private static void appendSetupSummary(LiveLaneHourAccumulator acc, String snippet) {
        if (snippet == null || snippet.isBlank()) {
            return;
        }
        if (acc.setupChangeSummary == null || acc.setupChangeSummary.isBlank()) {
            acc.setupChangeSummary = snippet.length() > 160 ? snippet.substring(0, 160) : snippet;
        } else if (!acc.setupChangeSummary.contains(snippet) && acc.setupChangeSummary.length() < 140) {
            String combined = acc.setupChangeSummary + "; " + snippet;
            acc.setupChangeSummary = combined.length() > 160 ? combined.substring(0, 160) : combined;
        }
    }

    private static double minutesFromUtcMidnight(Instant ts) {
        var zdt = ts.atZone(ZoneOffset.UTC);
        double exactMins = (zdt.getHour() * 60.0) + zdt.getMinute() + (zdt.getSecond() / 60.0);
        return Math.min(exactMins, 1440.0 - exactMins);
    }

    private static boolean detectorMaskDroppedActiveChannel(String prevMask, String newMask) {
        if (prevMask == null || newMask == null || prevMask.isBlank() || newMask.isBlank()) {
            return false;
        }
        String p = prevMask.trim();
        String n = newMask.trim();
        if (p.equals(n)) {
            return false;
        }
        int minLen = Math.min(p.length(), n.length());
        for (int i = 0; i < minLen; i++) {
            if (p.charAt(i) == '1' && n.charAt(i) == '0') {
                return true;
            }
        }
        int pOnes = 0;
        int nOnes = 0;
        for (int i = 0; i < p.length(); i++) if (p.charAt(i) == '1') pOnes++;
        for (int i = 0; i < n.length(); i++) if (n.charAt(i) == '1') nOnes++;
        return nOnes < pOnes;
    }

    public void recordSpeed(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp,
            double speedKph
    ) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveLaneRuntimeState st = ensureLaneState(laneUid, laneLabel, equipmentFamily, "", operationalView);
        LiveLaneHourAccumulator acc = getOrRotateLaneAcc(st, ts);
        synchronized (acc) {
            if (!Double.isFinite(speedKph) || speedKph <= 0.0) {
                acc.speedMissingOrZero++;
            } else if (speedKph > 100.0) {
                acc.speedArtifactGt100Count++;
            } else {
                int bin = Math.max(1, Math.min(100, (int) Math.round(speedKph)));
                acc.speedHistogramKph[bin]++;
                acc.speedSampleCount++;
                if (speedKph > 8.0) {
                    acc.speedAbove8KphCount++;
                }
            }
        }
    }

    public void recordTamper(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp,
            boolean tamperActive
    ) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveLaneRuntimeState st = ensureLaneState(laneUid, laneLabel, equipmentFamily, "", operationalView);
        LiveLaneHourAccumulator acc = getOrRotateLaneAcc(st, ts);
        long nowMs = ts.toEpochMilli();

        synchronized (acc) {
            if (tamperActive && !st.tamperActive) {
                st.tamperActive = true;
                st.tamperSinceMs = nowMs;
                acc.tamperTransitionCount++;
                acc.addFaultTick(ts, "TAMPER", Severity.ADVISORY.name());
                recordTamperEvent(new TamperEvent(nowMs, st.laneUid, st.laneLabel, 0L));
            } else if (!tamperActive && st.tamperActive) {
                long dwellSec = st.tamperSinceMs > 0L ? Math.max(1L, (nowMs - st.tamperSinceMs) / 1000L) : 1L;
                st.tamperActive = false;
                st.tamperSinceMs = 0L;
                acc.tamperActiveSeconds += (int) Math.min(3600L, dwellSec);
                acc.tamperDwellP50.accept(dwellSec);
                recordTamperEvent(new TamperEvent(nowMs, st.laneUid, st.laneLabel, dwellSec));
            }
        }
    }

    public void recordRpmConnection(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp,
            boolean connected
    ) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveLaneRuntimeState st = ensureLaneState(laneUid, laneLabel, equipmentFamily, "", operationalView);
        LiveLaneHourAccumulator acc = getOrRotateLaneAcc(st, ts);
        long nowMs = ts.toEpochMilli();

        synchronized (acc) {
            if (!connected && st.rpmOnline) {
                st.rpmOnline = false;
                st.rpmOfflineSinceMs = nowMs;
                acc.rpmDisconnectCount++;
                acc.addFaultTick(ts, "RPM_OFFLINE", Severity.MAINTENANCE.name());
                if (st.tamperActive && st.tamperSinceMs > 0L && nowMs > st.tamperSinceMs) {
                    double elapsedMin = (nowMs - st.tamperSinceMs) / 60_000.0;
                    if (elapsedMin >= 1.0 && elapsedMin <= 720.0) {
                        acc.tamperToOfflineMinutes = acc.tamperToOfflineMinutes == null
                                ? elapsedMin
                                : Math.min(acc.tamperToOfflineMinutes, elapsedMin);
                    }
                }
                recordDisconnectEvent(new DisconnectEvent(nowMs, st.laneUid, st.laneLabel, 1L));
            } else if (connected && !st.rpmOnline) {
                long downSec = st.rpmOfflineSinceMs > 0L ? Math.max(1L, (nowMs - st.rpmOfflineSinceMs) / 1000L) : 1L;
                st.rpmOnline = true;
                st.rpmOfflineSinceMs = 0L;
                acc.rpmOfflineSeconds += (int) Math.min(3600L, downSec);
            }
        }
    }

    public void recordCameraStatus(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp,
            boolean connected,
            Double nightLowLumaPct
    ) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveLaneRuntimeState st = ensureLaneState(laneUid, laneLabel, equipmentFamily, "", operationalView);
        LiveLaneHourAccumulator acc = getOrRotateLaneAcc(st, ts);
        long nowMs = ts.toEpochMilli();

        synchronized (acc) {
            if (!connected && st.cameraOnline) {
                st.cameraOnline = false;
                st.cameraOfflineSinceMs = nowMs;
                acc.cameraDisconnectCount++;
                acc.addFaultTick(ts, "CAMERA_DOWN", Severity.MAINTENANCE.name());
            } else if (connected && !st.cameraOnline) {
                long downSec = st.cameraOfflineSinceMs > 0L ? Math.max(1L, (nowMs - st.cameraOfflineSinceMs) / 1000L) : 1L;
                st.cameraOnline = true;
                st.cameraOfflineSinceMs = 0L;
                acc.cameraOfflineSeconds += (int) Math.min(3600L, downSec);
            }
            if (nightLowLumaPct != null && Double.isFinite(nightLowLumaPct)) {
                acc.nightLowLumaPct = maxNullable(acc.nightLowLumaPct, nightLowLumaPct);
            }
        }
    }

    public void recordOcrAttempt(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp,
            boolean success,
            double confidence
    ) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveLaneRuntimeState st = ensureLaneState(laneUid, laneLabel, equipmentFamily, "", operationalView);
        LiveLaneHourAccumulator acc = getOrRotateLaneAcc(st, ts);
        synchronized (acc) {
            acc.ocrAttemptCount++;
            if (success) {
                acc.ocrSuccessCount++;
            }
            if (Double.isFinite(confidence) && confidence >= 0.0) {
                acc.ocrConfP50.accept(confidence);
            }
        }
    }

    public void recordWebRelayError(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            String operationalView,
            Instant timestamp
    ) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveLaneRuntimeState st = ensureLaneState(laneUid, laneLabel, equipmentFamily, "", operationalView);
        LiveLaneHourAccumulator acc = getOrRotateLaneAcc(st, ts);
        synchronized (acc) {
            acc.webrelayErrorCount++;
        }
    }

    public void recordMobileTelemetry(
            String deviceUid,
            String label,
            String deviceModel,
            String firmwareVersion,
            Instant timestamp,
            Double batteryChargePct,
            Double estimatedFullRuntimeMin,
            Double coldStartStabSec,
            boolean stabilizationLockLost,
            Double k40PeakDriftPct,
            Double energyResolutionFwhmPct,
            Double rtcClockSkewSec,
            Boolean gpsFixValid
    ) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        LiveMobileHourAccumulator acc = getOrRotateMobileAcc(deviceUid, label, deviceModel, firmwareVersion, ts);
        synchronized (acc) {
            if (batteryChargePct != null && Double.isFinite(batteryChargePct)) {
                acc.batteryMinPct = acc.batteryMinPct == null ? batteryChargePct : Math.min(acc.batteryMinPct, batteryChargePct);
                acc.batteryMaxPct = acc.batteryMaxPct == null ? batteryChargePct : Math.max(acc.batteryMaxPct, batteryChargePct);
            }
            if (estimatedFullRuntimeMin != null && Double.isFinite(estimatedFullRuntimeMin)) {
                acc.estimatedFullRuntimeMin = estimatedFullRuntimeMin;
            }
            if (coldStartStabSec != null && Double.isFinite(coldStartStabSec) && coldStartStabSec > 0.0) {
                acc.stabP50.accept(coldStartStabSec);
                acc.stabP95.accept(coldStartStabSec);
            }
            if (stabilizationLockLost) {
                acc.lockLossCount++;
            }
            if (k40PeakDriftPct != null && Double.isFinite(k40PeakDriftPct)) {
                acc.k40DriftPct = k40PeakDriftPct;
            }
            if (energyResolutionFwhmPct != null && Double.isFinite(energyResolutionFwhmPct)) {
                acc.fwhmPct = energyResolutionFwhmPct;
            }
            if (rtcClockSkewSec != null && Double.isFinite(rtcClockSkewSec)) {
                double abs = Math.abs(rtcClockSkewSec);
                acc.rtcSkewMaxSec = acc.rtcSkewMaxSec == null ? abs : Math.max(acc.rtcSkewMaxSec, abs);
            }
            if (gpsFixValid != null) {
                acc.gpsFixSamples++;
                if (!gpsFixValid) {
                    acc.gpsFixLostSamples++;
                }
            }
        }
    }

    public void recordUffSmbTelemetry(Instant timestamp, int errorCount, Double latencyMs) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        long hourSec = SubsystemHealthModels.truncateToUtcHourSec(ts);
        synchronized (hostAccLock) {
            if (liveHostHour == null || liveHostHour.bucketHourEpochSec != hourSec) {
                if (liveHostHour != null) store.upsertHostRollup(liveHostHour);
                liveHostHour = new HostHourRollup();
                liveHostHour.bucketHourEpochSec = hourSec;
                liveHostHour.bucketHourUtc = SubsystemHealthModels.hourIso(hourSec);
            }
            liveHostHour.uffSmbErrorCount += Math.max(0, errorCount);
            if (latencyMs != null && Double.isFinite(latencyMs)) {
                liveHostHour.uffSmbLatencyP95Ms = maxNullable(liveHostHour.uffSmbLatencyP95Ms, latencyMs);
            }
        }
    }

    public void recordTunnelDisconnect(Instant timestamp) {
        Instant ts = timestamp != null ? timestamp : clock.instant();
        long hourSec = SubsystemHealthModels.truncateToUtcHourSec(ts);
        synchronized (hostAccLock) {
            if (liveHostHour == null || liveHostHour.bucketHourEpochSec != hourSec) {
                if (liveHostHour != null) store.upsertHostRollup(liveHostHour);
                liveHostHour = new HostHourRollup();
                liveHostHour.bucketHourEpochSec = hourSec;
                liveHostHour.bucketHourUtc = SubsystemHealthModels.hourIso(hourSec);
            }
            liveHostHour.tunnelDisconnectCount++;
        }
    }

    public void setSandboxUpsOverrideSupplier(Supplier<UpsStatus> supplier) {
        if (TrainingSandboxEnvironment.isSandboxMode()) {
            this.upsInspector.setSandboxOverrideSupplier(supplier);
        }
    }

    /**
     * Returns {@code [activeCount, acknowledgedCount]} across persisted diagnostic indicators
     * so Training Sandbox Lab 2.4 ({@code sup-health}) can verify hands-on maintenance triage.
     */
    public int[] getSandboxIndicatorCounts() {
        Map<String, DiagnosticIndicator> byKey = store.snapshotIndicatorsByKey();
        if (byKey == null || byKey.isEmpty()) {
            return new int[]{0, 0};
        }
        int active = 0;
        int acknowledged = 0;
        for (DiagnosticIndicator ind : byKey.values()) {
            if (ind == null || ind.state == null) {
                continue;
            }
            if (IndicatorState.ACTIVE.name().equals(ind.state)) {
                active++;
            } else if (IndicatorState.SNOOZED.name().equals(ind.state)
                    || IndicatorState.DEFERRED_MAINTENANCE.name().equals(ind.state)
                    || IndicatorState.DISMISSED_AT_BASELINE.name().equals(ind.state)
                    || IndicatorState.RESOLVED.name().equals(ind.state)) {
                acknowledged++;
            }
        }
        return new int[]{active, acknowledged};
    }

    /**
     * Strictly sandbox-only ({@code OSCAR_SANDBOX_MODE=true}) deterministic 24-hour rollup seeder
     * for Supervisor Lab 2.4 ({@code sup-health}). Populates realistic hourly rollups on
     * {@code DemoLane01} and {@code DemoLane02} so the real Layer 1 rules trigger
     * {@code DIAG-GAMMA-ALIGNMENT}, {@code DIAG-GAMMA-HIGH-REPEAT}, and {@code DIAG-CAM-OPTICS-OCR}
     * with genuine sparklines, Bulk Maintenance Triage, and Ed25519 Maintenance Handoff support.
     * Completely inert on operational nodes.
     */
    public int seedSandboxSupervisorDemoHealth(LaneSystem lane1, LaneSystem lane2) {
        if (!TrainingSandboxEnvironment.isSandboxMode()) {
            return 0;
        }
        Instant now = clock.instant();
        long currentHourSec = SubsystemHealthModels.truncateToUtcHourSec(now);

        String lane1Uid = (lane1 != null && lane1.getUniqueIdentifier() != null && !lane1.getUniqueIdentifier().isBlank())
                ? lane1.getUniqueIdentifier()
                : "urn:osh:system:lane:demo-lane-01";
        String lane1Label = (lane1 != null && lane1.getName() != null && !lane1.getName().isBlank())
                ? lane1.getName()
                : "DemoLane01";
        String lane2Uid = (lane2 != null && lane2.getUniqueIdentifier() != null && !lane2.getUniqueIdentifier().isBlank())
                ? lane2.getUniqueIdentifier()
                : "urn:osh:system:lane:demo-lane-02";
        String lane2Label = (lane2 != null && lane2.getName() != null && !lane2.getName().isBlank())
                ? lane2.getName()
                : "DemoLane02";

        for (int h = 24; h >= 1; h--) {
            long hrSec = currentHourSec - (h * 3600L);
            String hrIso = SubsystemHealthModels.hourIso(hrSec);

            // DemoLane01 (north-gate): Ch4 low alignment (-44% across 18 recent hours) + 6 quick-recovery Gamma High faults
            LaneHourRollup r1 = new LaneHourRollup();
            r1.bucketHourEpochSec = hrSec;
            r1.bucketHourUtc = hrIso;
            r1.laneUid = lane1Uid;
            r1.laneLabel = lane1Label;
            r1.equipmentFamily = "RAPISCAN_RPM";
            r1.driverModel = "Rapiscan TSA (Sandbox)";
            r1.operationalView = "north-gate";
            r1.gammaSampleCount = 3600L;
            double ch4 = (h <= 18) ? 82.0 : 144.0;
            r1.gammaChannelMeans = new double[]{145.0, 148.0, 146.0, ch4};
            r1.gammaChannelMin = new double[]{132.0, 134.0, 133.0, ch4 - 10.0};
            r1.gammaChannelMax = new double[]{160.0, 164.0, 162.0, ch4 + 12.0};
            r1.gammaChannelFano = new double[]{1.04, 1.06, 1.05, 1.08};
            r1.gammaBgMean = 145.0 + 148.0 + 146.0 + ch4;
            r1.gammaBgP50 = r1.gammaBgMean;
            r1.gammaBgP95 = r1.gammaBgMean + 24.0;
            r1.gammaBgMin = r1.gammaBgMean - 20.0;
            r1.gammaBgMax = r1.gammaBgMean + 38.0;
            r1.gammaFanoRatio = 1.06;
            r1.neutronSampleCount = 3600L;
            r1.neutronBgMean = 14.2;
            r1.neutronBgP50 = 14.0;
            r1.neutronBgP95 = 18.0;
            r1.neutronBgMax = 21.0;
            r1.neutronFanoRatio = 1.02;
            r1.occupancyCount = 12;
            r1.speedSampleCount = 12;
            r1.speedModeKph = 5.4;
            if (h <= 6) {
                r1.gammaHighCount = 1;
                r1.gammaHighQuickRecoveryCount = 1;
                r1.faultTicks = List.of(new FaultTick(hrIso, "GAMMA_HIGH", "ADVISORY"));
            }
            ingestLaneHourRollup(r1);

            // DemoLane02 (south-gate): balanced gamma channels + RTSP camera disconnect churn (10 drops / 900s offline in 24h)
            LaneHourRollup r2 = new LaneHourRollup();
            r2.bucketHourEpochSec = hrSec;
            r2.bucketHourUtc = hrIso;
            r2.laneUid = lane2Uid;
            r2.laneLabel = lane2Label;
            r2.equipmentFamily = "RAPISCAN_RPM";
            r2.driverModel = "Rapiscan TSA (Sandbox)";
            r2.operationalView = "south-gate";
            r2.gammaSampleCount = 3600L;
            r2.gammaChannelMeans = new double[]{144.0, 146.0, 145.0, 143.0};
            r2.gammaChannelMin = new double[]{131.0, 132.0, 132.0, 130.0};
            r2.gammaChannelMax = new double[]{159.0, 161.0, 160.0, 158.0};
            r2.gammaChannelFano = new double[]{1.03, 1.04, 1.03, 1.05};
            r2.gammaBgMean = 578.0;
            r2.gammaBgP50 = 577.0;
            r2.gammaBgP95 = 602.0;
            r2.gammaBgMin = 556.0;
            r2.gammaBgMax = 615.0;
            r2.gammaFanoRatio = 1.04;
            r2.neutronSampleCount = 3600L;
            r2.neutronBgMean = 13.8;
            r2.neutronBgP50 = 14.0;
            r2.neutronBgP95 = 17.5;
            r2.neutronBgMax = 20.0;
            r2.neutronFanoRatio = 1.01;
            r2.occupancyCount = 10;
            r2.speedSampleCount = 10;
            r2.speedModeKph = 5.1;
            if (h <= 5) {
                r2.cameraDisconnectCount = 2;
                r2.cameraOfflineSeconds = 180;
                r2.faultTicks = List.of(new FaultTick(hrIso, "CAMERA_DISCONNECT", "MAINTENANCE"));
            }
            ingestLaneHourRollup(r2);
        }

        try {
            EvaluationResult eval = evaluateAndFlushNow();
            return eval != null && eval.indicators() != null ? eval.indicators().size() : 0;
        } catch (IOException e) {
            logger.warn("Sandbox supervisor demo health evaluation warning: {}", e.getMessage());
            return 0;
        }
    }

    public void ingestLaneHourRollup(LaneHourRollup rollup) {
        if (rollup == null) return;
        ensureLaneState(rollup.laneUid, rollup.laneLabel, rollup.equipmentFamily, rollup.driverModel, rollup.operationalView);
        store.upsertLaneRollup(rollup);
    }

    public void ingestMobileHourRollup(MobileHourRollup rollup) {
        if (rollup != null) {
            store.upsertMobileRollup(rollup);
        }
    }

    public void ingestHostHourRollup(HostHourRollup rollup) {
        if (rollup != null) {
            store.upsertHostRollup(rollup);
        }
    }

    public void recordDisconnectEvent(DisconnectEvent event) {
        if (event == null) return;
        synchronized (recentDisconnects) {
            recentDisconnects.addLast(event);
            while (recentDisconnects.size() > MAX_RECENT_DISCONNECT_EVENTS) {
                recentDisconnects.removeFirst();
            }
        }
    }

    public void recordTamperEvent(TamperEvent event) {
        if (event == null) return;
        synchronized (recentTampers) {
            recentTampers.addLast(event);
            while (recentTampers.size() > MAX_RECENT_TAMPER_EVENTS) {
                recentTampers.removeFirst();
            }
        }
    }

    /**
     * Merges recent disconnect and tamper events recovered from historical Parquet backfill
     * into the bounded in-memory queues (deduplicated by timestamp + lane UID) so correlated
     * multi-lane dropouts and simultaneous power-loss tampers evaluate accurately right after backfill.
     */
    public void seedBackfilledEvents(
            Collection<DisconnectEvent> disconnects,
            Collection<TamperEvent> tampers
    ) {
        if (disconnects != null && !disconnects.isEmpty()) {
            synchronized (recentDisconnects) {
                Map<String, DisconnectEvent> merged = new LinkedHashMap<>();
                for (DisconnectEvent ev : recentDisconnects) {
                    if (ev != null) {
                        merged.put(ev.epochMillis() + "|" + ev.laneUid(), ev);
                    }
                }
                for (DisconnectEvent ev : disconnects) {
                    if (ev != null) {
                        merged.putIfAbsent(ev.epochMillis() + "|" + ev.laneUid(), ev);
                    }
                }
                List<DisconnectEvent> sorted = new ArrayList<>(merged.values());
                sorted.sort(java.util.Comparator.comparingLong(DisconnectEvent::epochMillis));
                recentDisconnects.clear();
                int start = Math.max(0, sorted.size() - MAX_RECENT_DISCONNECT_EVENTS);
                for (int i = start; i < sorted.size(); i++) {
                    recentDisconnects.addLast(sorted.get(i));
                }
            }
        }
        if (tampers != null && !tampers.isEmpty()) {
            synchronized (recentTampers) {
                Map<String, TamperEvent> merged = new LinkedHashMap<>();
                for (TamperEvent ev : recentTampers) {
                    if (ev != null) {
                        merged.put(ev.epochMillis() + "|" + ev.laneUid(), ev);
                    }
                }
                for (TamperEvent ev : tampers) {
                    if (ev != null) {
                        merged.putIfAbsent(ev.epochMillis() + "|" + ev.laneUid(), ev);
                    }
                }
                List<TamperEvent> sorted = new ArrayList<>(merged.values());
                sorted.sort(java.util.Comparator.comparingLong(TamperEvent::epochMillis));
                recentTampers.clear();
                int start = Math.max(0, sorted.size() - MAX_RECENT_TAMPER_EVENTS);
                for (int i = start; i < sorted.size(); i++) {
                    recentTampers.addLast(sorted.get(i));
                }
            }
        }
    }

    Set<String> snapshotActiveLiveLaneHourKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (LiveLaneHourAccumulator acc : liveLaneHours.values()) {
            synchronized (acc) {
                keys.add(acc.laneUid + "|" + acc.bucketHourEpochSec);
            }
        }
        return keys;
    }

    Set<String> snapshotActiveLiveMobileHourKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (LiveMobileHourAccumulator acc : liveMobileHours.values()) {
            synchronized (acc) {
                keys.add(acc.deviceUid + "|" + acc.bucketHourEpochSec);
            }
        }
        return keys;
    }

    // =========================================================================
    // REST API Payload Builders (Section 4 of v410-health-contract.md)
    // =========================================================================
    public Map<String, Object> getSubsystemsPayload(
            String domainParam,
            String viewParam,
            boolean includeDismissed,
            int windowDaysRaw
    ) {
        EvaluationResult eval = ensureEvaluated();
        int windowDays = Math.max(1, Math.min(365, windowDaysRaw <= 0 ? 30 : windowDaysRaw));
        String domainFilter = (domainParam != null && !domainParam.isBlank() && !"ALL".equalsIgnoreCase(domainParam))
                ? domainParam.trim().toUpperCase(Locale.ROOT)
                : null;
        String viewFilter = (viewParam != null && !viewParam.isBlank() && !"ALL".equalsIgnoreCase(viewParam))
                ? viewParam.trim()
                : null;

        List<DiagnosticIndicator> allIndicators = eval.indicators();
        List<ServiceAnnotation> allAnnotations = store.listAnnotations();
        Map<String, PostMaintenanceVerification> verificationsByAnnId =
                PostMaintenanceVerificationEngine.evaluateAllByAnnotationId(
                        store, allAnnotations, allIndicators, clock.instant());

        List<Map<String, Object>> filteredIndicators = new ArrayList<>();
        int activeMaint = 0;
        int criticalMaint = 0;
        int deferredMaint = 0;
        int advisoryCnt = 0;
        int mobileWarn = 0;
        int hostWarn = 0;
        List<Map<String, Object>> affectedSummary = new ArrayList<>();

        for (DiagnosticIndicator ind : allIndicators) {
            boolean matchesView = matchesOperationalView(viewFilter, ind.operationalView);
            boolean isActive = IndicatorState.ACTIVE.name().equals(ind.state);
            boolean isDeferred = IndicatorState.DEFERRED_MAINTENANCE.name().equals(ind.state);
            if (isActive && matchesView) {
                if (Severity.CRITICAL.name().equals(ind.severity)) {
                    criticalMaint++;
                    activeMaint++;
                } else if (Severity.MAINTENANCE.name().equals(ind.severity)) {
                    activeMaint++;
                } else if (Severity.ADVISORY.name().equals(ind.severity)) {
                    advisoryCnt++;
                }
                if ("MOBILE".equals(ind.subsystemType)) mobileWarn++;
                if ("HOST".equals(ind.domain)) hostWarn++;

                if (Severity.MAINTENANCE.name().equals(ind.severity) || Severity.CRITICAL.name().equals(ind.severity)) {
                    String laneViewLink = (ind.drilldownLinks != null && SubsystemHealthEvaluator.isPerLaneSensorTarget(
                            ind.domain, ind.subsystemType, ind.targetUid, ind.targetLabel))
                            ? ind.drilldownLinks.laneView()
                            : null;
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("type", "MAINTENANCE_DTC");
                    item.put("domain", ind.domain);
                    item.put("subsystemType", ind.subsystemType);
                    item.put("targetUid", ind.targetUid);
                    item.put("label", ind.targetLabel);
                    item.put("severity", ind.severity);
                    item.put("dtcCode", ind.dtcCode);
                    item.put("laneView", laneViewLink);
                    item.put("since", ind.firstSeenAt);
                    affectedSummary.add(item);
                }
            } else if (isDeferred && matchesView) {
                deferredMaint++;
            }

            if (domainFilter != null && !domainFilter.equalsIgnoreCase(ind.domain)) {
                continue;
            }
            if (!matchesView) {
                continue;
            }
            boolean visibleByDefault = isActive || isDeferred;
            if (!includeDismissed && !visibleByDefault) {
                continue;
            }
            Map<String, Object> indMap = ind.toMap();
            ServiceAnnotation matchedAnn = PostMaintenanceVerificationEngine.findLatestMatchingAnnotation(ind, allAnnotations);
            PostMaintenanceVerification matchedVer = matchedAnn != null
                    ? verificationsByAnnId.get(matchedAnn.annotationId)
                    : null;
            if (matchedVer != null) {
                indMap.put("postMaintenanceVerification", matchedVer.toMap());
            }
            filteredIndicators.add(indMap);
        }

        int camerasDown = 0;
        int rpmsOffline = 0;
        int tampersActive = 0;
        for (LiveLaneRuntimeState st : laneStates.values()) {
            if (!matchesOperationalView(viewFilter, st.operationalView)) {
                continue;
            }
            if (!st.cameraOnline) {
                camerasDown++;
                affectedSummary.add(liveIssueItem("CAMERA_DOWN", "SENSORS", "CAMERA", st.laneUid, st.laneLabel, Severity.MAINTENANCE.name(),
                        null, st.cameraOfflineSinceMs));
            }
            if (!st.rpmOnline) {
                rpmsOffline++;
                affectedSummary.add(liveIssueItem("RPM_OFFLINE", "SENSORS", "GAMMA", st.laneUid, st.laneLabel, Severity.CRITICAL.name(),
                        null, st.rpmOfflineSinceMs));
            }
            if (st.tamperActive) {
                tampersActive++;
                affectedSummary.add(liveIssueItem("TAMPER_ACTIVE", "SENSORS", "TAMPER", st.laneUid, st.laneLabel, Severity.CRITICAL.name(),
                        null, st.tamperSinceMs));
            }
        }

        Map<String, Object> exceptionStrip = new LinkedHashMap<>();
        exceptionStrip.put("camerasDown", camerasDown);
        exceptionStrip.put("rpmsOffline", rpmsOffline);
        exceptionStrip.put("tampersActive", tampersActive);
        exceptionStrip.put("activeMaintenanceCount", activeMaint);
        exceptionStrip.put("criticalMaintenanceCount", criticalMaint);
        exceptionStrip.put("deferredMaintenanceCount", deferredMaint);
        exceptionStrip.put("advisoryCount", advisoryCnt);
        exceptionStrip.put("mobileWarningsCount", mobileWarn);
        exceptionStrip.put("hostWarningsCount", hostWarn);
        exceptionStrip.put("affectedSummary", affectedSummary);

        List<Map<String, Object>> outageMaps = new ArrayList<>();
        for (CorrelatedOutageGroup g : eval.correlatedOutageGroups()) {
            outageMaps.add(g.toMap());
        }
        List<Map<String, Object>> mobileMaps = new ArrayList<>();
        for (var m : mergeLoadedMobileUnits(eval.mobileUnits())) {
            mobileMaps.add(m.toMap());
        }
        List<Map<String, Object>> annotationMaps = new ArrayList<>();
        for (ServiceAnnotation a : allAnnotations) {
            Map<String, Object> annMap = a.toMap();
            PostMaintenanceVerification ver = verificationsByAnnId.get(a.annotationId);
            if (ver != null) {
                annMap.put("verification", ver.toMap());
            }
            annotationMaps.add(annMap);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("schemaVersion", 1);
        payload.put("generatedAt", clock.instant().toString());
        payload.put("windowDays", windowDays);
        payload.put("activeWeatherNotice", eval.activeWeatherNotice() != null ? eval.activeWeatherNotice().toMap() : null);
        payload.put("exceptionStrip", exceptionStrip);
        payload.put("fleetMatrix", eval.fleetMatrix().toMap());
        payload.put("correlatedOutageGroups", outageMaps);
        payload.put("mobileUnits", mobileMaps);
        payload.put("hostSnapshot", buildHostSnapshotMap(eval));
        payload.put("indicators", filteredIndicators);
        payload.put("serviceAnnotations", annotationMaps);
        payload.put("advisors", activeExtensionState.advisorRegistry().toDescriptorList());
        payload.put("backfill", getBackfillStatus().toMap());
        payload.put("storageMaintenance", getStorageMaintenancePayload());
        return payload;
    }

    public Map<String, Object> getNationalSummaryPayload() {
        EvaluationResult eval = ensureEvaluated();
        Instant now = clock.instant();
        Instant sevenDaysAgo = now.minus(Duration.ofDays(7));
        int activeMaint = 0;
        int criticalMaint = 0;
        int advisoryCnt = 0;
        int mobileWarn = 0;
        int hostWarn = 0;
        int activeTotalDtcs = 0;
        Set<String> topDtcs = new LinkedHashSet<>();
        Map<String, Integer> activeCountsByDtc = new LinkedHashMap<>();
        Map<String, Integer> recentNewOrRearmedByDtc = new LinkedHashMap<>();
        Map<String, Integer> recentResolvedByDtc = new LinkedHashMap<>();

        for (DiagnosticIndicator ind : eval.indicators()) {
            if (ind == null) {
                continue;
            }
            if (IndicatorState.RESOLVED.name().equals(ind.state)) {
                if (ind.resolvedAt != null && isAfterOrEqual(ind.resolvedAt, sevenDaysAgo)) {
                    recentResolvedByDtc.merge(ind.dtcCode, 1, Integer::sum);
                }
                continue;
            }
            if (!IndicatorState.ACTIVE.name().equals(ind.state)) {
                continue;
            }
            activeTotalDtcs++;
            activeCountsByDtc.merge(ind.dtcCode, 1, Integer::sum);
            boolean risingSignal = (ind.ack != null && ind.ack.rearmCount > 0)
                    || (ind.firstSeenAt != null && isAfterOrEqual(ind.firstSeenAt, sevenDaysAgo));
            if (risingSignal) {
                recentNewOrRearmedByDtc.merge(ind.dtcCode, 1, Integer::sum);
            }
            if (Severity.CRITICAL.name().equals(ind.severity)) {
                criticalMaint++;
                activeMaint++;
                if (topDtcs.size() < 5) topDtcs.add(ind.dtcCode);
            } else if (Severity.MAINTENANCE.name().equals(ind.severity)) {
                activeMaint++;
                if (topDtcs.size() < 5) topDtcs.add(ind.dtcCode);
            } else if (Severity.ADVISORY.name().equals(ind.severity)) {
                advisoryCnt++;
            }
            if ("MOBILE".equals(ind.subsystemType)) mobileWarn++;
            if ("HOST".equals(ind.domain)) hostWarn++;
        }

        int camerasDown = 0;
        int rpmsOffline = 0;
        int tampersActive = 0;
        Map<String, String> familyByLaneUid = new LinkedHashMap<>();
        for (LiveLaneRuntimeState st : laneStates.values()) {
            if (!st.cameraOnline) camerasDown++;
            if (!st.rpmOnline) rpmsOffline++;
            if (st.tamperActive) tampersActive++;
            if (st.laneUid != null && !st.laneUid.isBlank()) {
                familyByLaneUid.put(st.laneUid, normalizePublicEquipmentFamily(st.equipmentFamily));
            }
        }

        long endSec = now.getEpochSecond();
        long start30dSec = endSec - (30L * 86_400L);
        Map<String, List<LaneHourRollup>> lanes30d = store.queryLaneRollups(start30dSec, endSec, null);
        long observedHours30d = 0L;
        long rpmOfflineSec30d = 0L;
        long camOfflineSec30d = 0L;
        for (Map.Entry<String, List<LaneHourRollup>> e : lanes30d.entrySet()) {
            List<LaneHourRollup> series = e.getValue();
            if (series == null || series.isEmpty()) {
                continue;
            }
            LaneHourRollup latest = series.get(series.size() - 1);
            familyByLaneUid.put(e.getKey(), normalizePublicEquipmentFamily(latest.equipmentFamily));
            for (LaneHourRollup r : series) {
                if (r == null) continue;
                observedHours30d++;
                rpmOfflineSec30d += Math.max(0, Math.min(3600, r.rpmOfflineSeconds));
                camOfflineSec30d += Math.max(0, Math.min(3600, r.cameraOfflineSeconds));
            }
        }

        double rpmUptimePct30d = OperationalAnalyticsEngine.computeUptimePct(observedHours30d, rpmOfflineSec30d);
        double cameraUptimePct30d = OperationalAnalyticsEngine.computeUptimePct(observedHours30d, camOfflineSec30d);
        double dtcRatePer1000LaneHours = observedHours30d > 0L
                ? SubsystemHealthModels.round2((activeTotalDtcs * 1000.0) / (double) observedHours30d)
                : 0.0;

        Map<String, Integer> equipmentFamilyCounts = new LinkedHashMap<>();
        for (String fam : familyByLaneUid.values()) {
            equipmentFamilyCounts.merge(fam, 1, Integer::sum);
        }

        List<Map.Entry<String, Integer>> sortedTrends = new ArrayList<>(activeCountsByDtc.entrySet());
        sortedTrends.sort(java.util.Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                .thenComparing(Map.Entry::getKey));
        List<Map<String, Object>> topDtcTrends = new ArrayList<>();
        for (int i = 0; i < Math.min(10, sortedTrends.size()); i++) {
            Map.Entry<String, Integer> e = sortedTrends.get(i);
            String code = e.getKey();
            int count = e.getValue();
            int risingCnt = recentNewOrRearmedByDtc.getOrDefault(code, 0);
            int resolvedCnt = recentResolvedByDtc.getOrDefault(code, 0);
            String direction = resolvedCnt > count
                    ? "FALLING"
                    : (risingCnt > 0 && risingCnt >= resolvedCnt ? "RISING" : "STABLE");
            double rate = observedHours30d > 0L
                    ? SubsystemHealthModels.round2((count * 1000.0) / (double) observedHours30d)
                    : 0.0;
            Map<String, Object> trend = new LinkedHashMap<>();
            trend.put("dtcCode", code);
            trend.put("activeCount", count);
            trend.put("ratePer1000Hours", rate);
            trend.put("trendDirection", direction);
            topDtcTrends.add(trend);
        }

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schemaVersion", 1);
        m.put("generatedAt", now.toString());
        m.put("activeMaintenanceCount", activeMaint);
        m.put("criticalMaintenanceCount", criticalMaint);
        m.put("advisoryCount", advisoryCnt);
        m.put("offlineSubsystemsCount", camerasDown + rpmsOffline);
        m.put("camerasDown", camerasDown);
        m.put("rpmsOffline", rpmsOffline);
        m.put("tampersActive", tampersActive);
        m.put("mobileWarningsCount", mobileWarn);
        m.put("hostWarningsCount", hostWarn);
        m.put("topDtcCodes", new ArrayList<>(topDtcs));
        // Additive v4.2.0 reliability benchmark fields (zero raw telemetry or PII)
        m.put("laneCount", familyByLaneUid.size());
        m.put("observedHours30d", observedHours30d);
        m.put("rpmUptimePct30d", rpmUptimePct30d);
        m.put("cameraUptimePct30d", cameraUptimePct30d);
        m.put("dtcRatePer1000LaneHours", dtcRatePer1000LaneHours);
        m.put("topDtcTrends", topDtcTrends);
        m.put("equipmentFamilyCounts", equipmentFamilyCounts);
        return m;
    }

    public OperationalAnalyticsSnapshot buildOperationalAnalytics(
            Instant startUtc,
            Instant endUtc,
            int windowDaysRaw,
            String granularity,
            Set<String> laneFilter
    ) {
        commitLiveAccumulatorsToStore();
        return OperationalAnalyticsEngine.evaluate(
                store,
                startUtc,
                endUtc,
                windowDaysRaw,
                granularity,
                laneFilter,
                getBackfillStatus(),
                clock.instant()
        );
    }

    public Map<String, Object> getOperationalAnalyticsPayload(
            Instant startUtc,
            Instant endUtc,
            int windowDaysRaw,
            String granularity,
            Set<String> laneFilter
    ) {
        return buildOperationalAnalytics(startUtc, endUtc, windowDaysRaw, granularity, laneFilter).toMap();
    }

    public Map<String, PostMaintenanceVerification> evaluatePostMaintenanceVerifications() {
        EvaluationResult eval = ensureEvaluated();
        return PostMaintenanceVerificationEngine.evaluateAllByAnnotationId(
                store, store.listAnnotations(), eval.indicators(), clock.instant());
    }

    public Map<String, Object> getServiceAnnotationVerificationsPayload() {
        EvaluationResult eval = ensureEvaluated();
        List<ServiceAnnotation> allAnnotations = store.listAnnotations();
        Map<String, PostMaintenanceVerification> byId =
                PostMaintenanceVerificationEngine.evaluateAllByAnnotationId(
                        store, allAnnotations, eval.indicators(), clock.instant());
        List<Map<String, Object>> verifications = new ArrayList<>(allAnnotations.size());
        for (ServiceAnnotation ann : allAnnotations) {
            PostMaintenanceVerification ver = byId.get(ann.annotationId);
            if (ver != null) {
                verifications.add(ver.toEnrichedMap(ann));
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("schemaVersion", PostMaintenanceVerificationEngine.SCHEMA_VERSION);
        payload.put("generatedAt", clock.instant().toString());
        payload.put("verifications", verifications);
        return payload;
    }

    public String getSiteNodeId() {
        return oscarConfig != null && oscarConfig.nodeId != null && !oscarConfig.nodeId.isBlank()
                ? oscarConfig.nodeId.trim()
                : "default";
    }

    public String getSiteNodeName() {
        return oscarConfig != null && oscarConfig.nodeName != null ? oscarConfig.nodeName.trim() : "";
    }

    private static boolean isAfterOrEqual(String isoTimestamp, Instant threshold) {
        if (isoTimestamp == null || isoTimestamp.isBlank() || threshold == null) {
            return false;
        }
        try {
            return !Instant.parse(isoTimestamp.trim()).isBefore(threshold);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String normalizePublicEquipmentFamily(String raw) {
        if (raw == null || raw.isBlank()) {
            return "GENERIC_RPM";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "RAPISCAN_RPM", "TSA_RPM", "ASPECT_RPM", "YANTAR_RPM", "TSM_RPM",
                 "MOBILE_RS350", "MOBILE_KROMEK_D5", "MOBILE_SPECTROSCOPIC",
                 "CAMERA_RTSP", "HOST_SERVER", "UPS_POWER", "NETWORK_SWITCH" -> upper;
            default -> "GENERIC_RPM";
        };
    }

    public Map<String, Object> getLaneTrendsPayload(String laneUidOrLabel, int daysRaw) {
        int days = Math.max(1, Math.min(365, daysRaw <= 0 ? 30 : daysRaw));
        Instant now = clock.instant();
        long endSec = now.getEpochSecond();
        long startSec = endSec - ((long) days * 86_400L);

        ZoneId seasonalZone = getSeasonalTimeZone();
        Map<String, List<LaneMonthSeasonalSummary>> seasonalByLane =
                store.queryLaneMonthlySeasonalSummaries(SubsystemHealthStore.DEFAULT_SEASONAL_MAX_MONTHS, seasonalZone);

        Map<String, List<LaneHourRollup>> allLanes = store.queryLaneRollups(startSec, endSec, null);
        String resolvedUid = resolveLaneUid(laneUidOrLabel, allLanes, seasonalByLane);
        if (resolvedUid == null) {
            return null;
        }
        List<LaneHourRollup> laneSeries = allLanes.getOrDefault(resolvedUid, List.of());
        List<LaneMonthSeasonalSummary> laneSeasonalList = seasonalByLane.getOrDefault(resolvedUid, List.of());
        LaneMonthSeasonalSummary latestSeasonal = !laneSeasonalList.isEmpty()
                ? laneSeasonalList.get(laneSeasonalList.size() - 1) : null;
        LiveLaneRuntimeState st = laneStates.get(resolvedUid);
        String seriesLabel = BuiltInRuleHelpers.resolveLaneLabel(laneSeries, null);
        String seasonalLabel = latestSeasonal != null ? latestSeasonal.laneLabel() : null;
        String liveStateLabel = st != null ? st.laneLabel : null;
        String laneLabel = !seriesLabel.isEmpty() && !BuiltInRuleHelpers.isUrnLabel(seriesLabel)
                ? seriesLabel
                : (seasonalLabel != null && !seasonalLabel.isBlank() && !BuiltInRuleHelpers.isUrnLabel(seasonalLabel)
                ? seasonalLabel.trim()
                : BuiltInRuleHelpers.safeLabel(liveStateLabel, resolvedUid));
        String family = !laneSeries.isEmpty() && laneSeries.get(laneSeries.size() - 1).equipmentFamily != null
                ? laneSeries.get(laneSeries.size() - 1).equipmentFamily
                : (latestSeasonal != null && latestSeasonal.equipmentFamily() != null && !latestSeasonal.equipmentFamily().isBlank()
                ? latestSeasonal.equipmentFamily()
                : (st != null ? st.equipmentFamily : "GENERIC_RPM"));

        ActiveDiagnosticsExtensionState ext = this.activeExtensionState;
        SubsystemDiagnosticsConfig effCfg = effectiveConfig(ext);
        PeerBaselineResult peer = PeerBaselineNormalizer.computePeerBaseline(
                allLanes, effCfg.effectivePeerNormalizationMinLanes());

        Map<String, Map<String, Object>> parsedOverrides = effCfg.parseRuleParameterOverrides();
        int minMonthsForSeasonal = AssessmentContext.resolveInt(
                parsedOverrides,
                BuiltinSubsystemAssessmentRules.RULE_GAMMA_SEASONAL,
                "minMonthsForSeasonal",
                SeasonalAnalysisEngine.DEFAULT_MIN_MONTHS_FOR_SEASONAL,
                6,
                12
        );
        double yoyFanoAbsoluteFloor = AssessmentContext.resolveDouble(
                parsedOverrides,
                BuiltinSubsystemAssessmentRules.RULE_GAMMA_SEASONAL,
                "yoyFanoAbsoluteFloor",
                SeasonalAnalysisEngine.DEFAULT_YOY_FANO_ABSOLUTE_FLOOR,
                1.20,
                5.0
        );
        double yoyFanoDeltaThreshold = AssessmentContext.resolveDouble(
                parsedOverrides,
                BuiltinSubsystemAssessmentRules.RULE_GAMMA_SEASONAL,
                "yoyFanoDeltaThreshold",
                SeasonalAnalysisEngine.DEFAULT_YOY_FANO_DELTA_THRESHOLD,
                0.15,
                2.0
        );
        SeasonalAnalysisEngine.SiteSeasonalPeerContext seasonalPeerCtx =
                SeasonalAnalysisEngine.computeSitePeerContext(
                        seasonalByLane, effCfg.effectivePeerNormalizationMinLanes());
        SeasonalAnalysisEngine.LaneSeasonalAnalysis seasonalAnalysis =
                SeasonalAnalysisEngine.analyzeLane(
                        resolvedUid,
                        seasonalByLane,
                        seasonalPeerCtx,
                        minMonthsForSeasonal,
                        yoyFanoAbsoluteFloor,
                        yoyFanoDeltaThreshold,
                        seasonalZone
                );

        List<Map<String, Object>> seriesMaps = new ArrayList<>(laneSeries.size());
        List<Map<String, Object>> ticks = new ArrayList<>();
        for (LaneHourRollup r : laneSeries) {
            seriesMaps.add(r.toTrendPointMap());
            if (r.faultTicks != null) {
                for (FaultTick t : r.faultTicks) {
                    Map<String, Object> tm = new LinkedHashMap<>();
                    tm.put("timestampUtc", t.timestampUtc());
                    tm.put("category", t.category());
                    tm.put("severity", t.severity());
                    ticks.add(tm);
                }
            }
        }

        List<Map<String, Object>> peerRibbon = new ArrayList<>();
        for (PeerEnvelopePoint pt : peer.siteEnvelopeByHour().values()) {
            peerRibbon.add(pt.toMap());
        }

        DiurnalMatrix diurnal = PeerBaselineNormalizer.buildDiurnalMatrix(laneSeries, Math.min(days, 30));
        EvaluationResult eval = ensureEvaluated();

        List<Map<String, Object>> laneIndicators = new ArrayList<>();
        for (DiagnosticIndicator ind : eval.indicators()) {
            if (resolvedUid.equals(ind.targetUid)) {
                laneIndicators.add(ind.toMap());
            }
        }
        List<Map<String, Object>> laneAnnotations = new ArrayList<>();
        for (ServiceAnnotation ann : store.listAnnotations()) {
            if (resolvedUid.equals(ann.targetUid) || laneLabel.equalsIgnoreCase(ann.targetLabel)) {
                laneAnnotations.add(ann.toMap());
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("schemaVersion", 1);
        payload.put("laneUid", resolvedUid);
        payload.put("laneLabel", laneLabel);
        payload.put("equipmentFamily", family);
        payload.put("days", days);
        payload.put("peerMode", peer.peerMode());
        payload.put("laneSeries", seriesMaps);
        payload.put("sitePeerRibbon", peerRibbon);
        payload.put("diurnalMatrix", diurnal.toMap());
        payload.put("seasonalAnalysis", seasonalAnalysis.toMap());
        payload.put("faultBarcodeTicks", ticks);
        payload.put("serviceAnnotations", laneAnnotations);
        payload.put("indicators", laneIndicators);
        return payload;
    }

    public Map<String, Object> getMobileTrendsPayload(String deviceUidOrLabel, int daysRaw) {
        int days = Math.max(1, Math.min(365, daysRaw <= 0 ? 90 : daysRaw));
        Instant now = clock.instant();
        long endSec = now.getEpochSecond();
        long startSec = endSec - ((long) days * 86_400L);

        Map<String, List<MobileHourRollup>> allMobile = store.queryMobileRollups(startSec, endSec, null);
        String resolvedUid = resolveMobileUid(deviceUidOrLabel, allMobile);
        if (resolvedUid == null) {
            return null;
        }
        List<MobileHourRollup> series = allMobile.getOrDefault(resolvedUid, List.of());
        String label = BuiltInRuleHelpers.resolveMobileLabel(series, resolvedUid);
        String model = !series.isEmpty() && series.get(series.size() - 1).deviceModel != null
                ? series.get(series.size() - 1).deviceModel : "RS-350";

        List<Map<String, Object>> battSeries = new ArrayList<>();
        List<Map<String, Object>> stabSeries = new ArrayList<>();
        List<Map<String, Object>> k40FwhmSeries = new ArrayList<>();
        List<Map<String, Object>> rtcSeries = new ArrayList<>();
        for (MobileHourRollup r : series) {
            String ts = r.bucketHourUtc != null ? r.bucketHourUtc : SubsystemHealthModels.hourIso(r.bucketHourEpochSec);
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("bucketHourUtc", ts);
            b.put("batteryChargeMinPct", r.batteryChargeMinPct);
            b.put("batteryChargeMaxPct", r.batteryChargeMaxPct);
            b.put("estimatedFullRuntimeMin", r.estimatedFullRuntimeMin);
            battSeries.add(b);

            Map<String, Object> s = new LinkedHashMap<>();
            s.put("bucketHourUtc", ts);
            s.put("coldStartStabP50Sec", r.coldStartStabP50Sec);
            s.put("coldStartStabP95Sec", r.coldStartStabP95Sec);
            s.put("stabilizationLockLossCount", r.stabilizationLockLossCount);
            stabSeries.add(s);

            Map<String, Object> k = new LinkedHashMap<>();
            k.put("bucketHourUtc", ts);
            k.put("k40PeakDriftPct", r.k40PeakDriftPct);
            k.put("energyResolutionFwhmPct", r.energyResolutionFwhmPct);
            k40FwhmSeries.add(k);

            Map<String, Object> rt = new LinkedHashMap<>();
            rt.put("bucketHourUtc", ts);
            rt.put("rtcClockSkewMaxSec", r.rtcClockSkewMaxSec);
            rt.put("gpsFixLossPct", SubsystemHealthModels.round2(r.gpsFixLossPct()));
            rtcSeries.add(rt);
        }

        EvaluationResult eval = ensureEvaluated();
        List<Map<String, Object>> mobInd = new ArrayList<>();
        for (DiagnosticIndicator ind : eval.indicators()) {
            if (resolvedUid.equals(ind.targetUid)) mobInd.add(ind.toMap());
        }
        List<Map<String, Object>> mobAnn = new ArrayList<>();
        for (ServiceAnnotation ann : store.listAnnotations()) {
            if (resolvedUid.equals(ann.targetUid) || label.equalsIgnoreCase(ann.targetLabel)) mobAnn.add(ann.toMap());
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("schemaVersion", 1);
        payload.put("deviceUid", resolvedUid);
        payload.put("label", label);
        payload.put("deviceModel", model);
        payload.put("days", days);
        payload.put("batteryRuntimeSeries", battSeries);
        payload.put("stabilizationSeries", stabSeries);
        payload.put("k40AndFwhmSeries", k40FwhmSeries);
        payload.put("rtcSkewSeries", rtcSeries);
        payload.put("serviceAnnotations", mobAnn);
        payload.put("indicators", mobInd);
        return payload;
    }

    public Map<String, Object> getHostTrendsPayload(int daysRaw) {
        int days = Math.max(1, Math.min(365, daysRaw <= 0 ? 30 : daysRaw));
        Instant now = clock.instant();
        long endSec = now.getEpochSecond();
        long startSec = endSec - ((long) days * 86_400L);

        List<HostHourRollup> hostSeries = store.queryHostRollups(startSec, endSec);
        EvaluationResult eval = ensureEvaluated();

        List<Map<String, Object>> smartSeries = new ArrayList<>();
        List<Map<String, Object>> thermalSeries = new ArrayList<>();
        List<Map<String, Object>> upsSeries = new ArrayList<>();
        List<Map<String, Object>> engineSeries = new ArrayList<>();

        for (HostHourRollup r : hostSeries) {
            String ts = r.bucketHourUtc != null ? r.bucketHourUtc : SubsystemHealthModels.hourIso(r.bucketHourEpochSec);
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("bucketHourUtc", ts);
            sm.put("nvmeWearPctUsed", r.nvmeWearPctUsed);
            sm.put("nvmeAvailableSparePct", r.nvmeAvailableSparePct);
            sm.put("nvmeMediaErrors", r.nvmeMediaErrors);
            sm.put("usbBackupWearPctUsed", r.usbBackupWearPctUsed);
            sm.put("diskUsedPct", r.diskUsedPct);
            smartSeries.add(sm);

            Map<String, Object> th = new LinkedHashMap<>();
            th.put("bucketHourUtc", ts);
            th.put("cpuTempCMax", r.cpuTempCMax);
            th.put("cpuThermalThrottleDelta", r.cpuThermalThrottleDelta);
            th.put("nvmeTempCMax", r.nvmeTempCMax);
            thermalSeries.add(th);

            Map<String, Object> up = new LinkedHashMap<>();
            up.put("bucketHourUtc", ts);
            up.put("upsStatus", r.upsStatus);
            up.put("upsOnBatteryEvents", r.upsOnBatteryEvents);
            up.put("upsBrownoutCount", r.upsBrownoutCount);
            up.put("upsFullChargeRuntimeMin", r.upsFullChargeRuntimeMin);
            up.put("upsInputVoltageMin", r.upsInputVoltageMin);
            upsSeries.add(up);

            Map<String, Object> eng = new LinkedHashMap<>();
            eng.put("bucketHourUtc", ts);
            eng.put("jvmHeapUsedPct", r.jvmHeapUsedPct);
            eng.put("jvmGcPauseMs", r.jvmGcPauseMs);
            eng.put("activeThreads", r.activeThreads);
            eng.put("ntpMaxOffsetMs", r.ntpMaxOffsetMs);
            eng.put("nicLinkSpeedMbps", r.nicLinkSpeedMbps);
            engineSeries.add(eng);
        }

        Map<String, Object> diskForecast = new LinkedHashMap<>();
        diskForecast.put("diskUsedPct", latestHostStatus != null ? latestHostStatus.diskUsedPct() : null);
        diskForecast.put("projectedDaysTo85PctDisk", eval.projectedDaysTo85PctDisk());

        List<Map<String, Object>> outages = new ArrayList<>();
        for (CorrelatedOutageGroup g : eval.correlatedOutageGroups()) {
            outages.add(g.toMap());
        }
        List<Map<String, Object>> hostInd = new ArrayList<>();
        for (DiagnosticIndicator ind : eval.indicators()) {
            if ("HOST".equals(ind.domain) || "NETWORK".equals(ind.domain)) {
                hostInd.add(ind.toMap());
            }
        }
        List<Map<String, Object>> hostAnn = new ArrayList<>();
        for (ServiceAnnotation ann : store.listAnnotations()) {
            if ("HOST".equalsIgnoreCase(ann.scopeType) || "NETWORK".equalsIgnoreCase(ann.scopeType)) {
                hostAnn.add(ann.toMap());
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("schemaVersion", 1);
        payload.put("days", days);
        payload.put("hostSnapshot", buildHostSnapshotMap(eval));
        payload.put("smartWearSeries", smartSeries);
        payload.put("cpuThermalSeries", thermalSeries);
        payload.put("upsPowerQualitySeries", upsSeries);
        payload.put("diskForecast", diskForecast);
        payload.put("correlatedOutageBursts", outages);
        payload.put("engineVitalSeries", engineSeries);
        payload.put("serviceAnnotations", hostAnn);
        payload.put("indicators", hostInd);
        return payload;
    }

    public Map<String, Object> getAdvisorsPayload() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schemaVersion", 1);
        m.put("advisors", activeExtensionState.advisorRegistry().toDescriptorList());
        return m;
    }

    public Map<String, Object> getRulesPayload() {
        ActiveDiagnosticsExtensionState ext = this.activeExtensionState;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schemaVersion", 1);
        m.put("generatedAt", clock.instant().toString());
        m.put("rules", ext.ruleRegistry().listRuleDescriptors(effectiveConfig(ext)));
        return m;
    }

    // =========================================================================
    // Acknowledge & Service Annotation Mutations
    // =========================================================================
    public AcknowledgeResult acknowledgeIndicator(
            String indicatorId,
            AckAction action,
            String note,
            String byUser,
            boolean createServiceAnnotation,
            ServiceCategory serviceCategory
    ) throws IOException {
        Objects.requireNonNull(action, "action");
        if (indicatorId == null || indicatorId.isBlank()) {
            return null;
        }
        String normalizedId = indicatorId.trim();
        String cleanNote = sanitizeShortNote(note, 500);
        DiagnosticIndicator target;
        String nowIso;
        synchronized (evalMutationLock) {
            Map<String, DiagnosticIndicator> byKey = store.snapshotIndicatorsByKey();
            target = null;
            for (DiagnosticIndicator ind : byKey.values()) {
                if (normalizedId.equals(ind.indicatorId)) {
                    target = ind;
                    break;
                }
            }
            if (target == null) {
                return null;
            }
            Instant now = clock.instant();
            nowIso = now.toString();
            applyAcknowledgeLocked(target, action, cleanNote, byUser, now, nowIso);
            store.saveIndicators(byKey.values());
            this.latestEvaluation = null; // Force fresh snapshot on next read
        }

        ServiceAnnotation createdAnnotation = null;
        if (createServiceAnnotation) {
            AnnotationScopeType scope = resolveAnnotationScope(target);
            String summary = (cleanNote != null && !cleanNote.isBlank())
                    ? cleanNote
                    : (action.name() + " on " + target.dtcCode + " (" + target.targetLabel + ")");
            createdAnnotation = addServiceAnnotation(
                    scope,
                    target.targetUid,
                    target.targetLabel,
                    nowIso,
                    serviceCategory != null ? serviceCategory : ServiceCategory.OTHER,
                    summary,
                    byUser,
                    List.of(target.indicatorId)
            );
        }
        return new AcknowledgeResult(target, createdAnnotation);
    }

    /**
     * Atomically applies a single acknowledge/triage action across up to
     * {@link #MAX_BATCH_ACKNOWLEDGE_IDS} deduplicated indicator IDs under {@code evalMutationLock},
     * flushing indicators once and optionally creating one grouped {@link ServiceAnnotation}
     * per affected {@code (scopeType, targetUid, targetLabel)} target in a single atomic write.
     */
    public BatchAcknowledgeResult acknowledgeIndicatorsBatch(
            List<String> indicatorIds,
            AckAction action,
            String note,
            String byUser,
            boolean createServiceAnnotation,
            ServiceCategory serviceCategory
    ) throws IOException {
        if (action == null) {
            throw new IllegalArgumentException("Acknowledge action is required");
        }
        List<String> normalizedIds = new ArrayList<>();
        if (indicatorIds != null) {
            Set<String> seen = new LinkedHashSet<>();
            for (String rawId : indicatorIds) {
                if (rawId == null) {
                    continue;
                }
                String trimmed = rawId.trim();
                if (!trimmed.isEmpty() && seen.add(trimmed)) {
                    normalizedIds.add(trimmed);
                }
            }
        }
        if (normalizedIds.isEmpty()) {
            throw new IllegalArgumentException("At least one indicatorId is required");
        }
        if (normalizedIds.size() > MAX_BATCH_ACKNOWLEDGE_IDS) {
            throw new IllegalArgumentException(
                    "Cannot acknowledge more than " + MAX_BATCH_ACKNOWLEDGE_IDS
                            + " indicators per batch (received " + normalizedIds.size() + ")");
        }

        String cleanNote = sanitizeShortNote(note, 500);
        List<DiagnosticIndicator> updatedIndicators = new ArrayList<>();
        List<String> notFoundIds = new ArrayList<>();
        List<ServiceAnnotation> createdAnnotations = new ArrayList<>();

        synchronized (evalMutationLock) {
            Map<String, DiagnosticIndicator> byKey = store.snapshotIndicatorsByKey();
            Map<String, DiagnosticIndicator> byIndicatorId = new HashMap<>(byKey.size() * 2 + 1);
            for (DiagnosticIndicator ind : byKey.values()) {
                if (ind != null && ind.indicatorId != null) {
                    byIndicatorId.put(ind.indicatorId, ind);
                }
            }

            Instant now = clock.instant();
            String nowIso = now.toString();

            for (String id : normalizedIds) {
                DiagnosticIndicator target = byIndicatorId.get(id);
                if (target == null) {
                    notFoundIds.add(id);
                    continue;
                }
                applyAcknowledgeLocked(target, action, cleanNote, byUser, now, nowIso);
                updatedIndicators.add(target);
            }

            if (!updatedIndicators.isEmpty()) {
                store.saveIndicators(byKey.values());
                this.latestEvaluation = null; // Force fresh snapshot on next read

                if (createServiceAnnotation) {
                    Map<AnnotationGroupKey, List<DiagnosticIndicator>> grouped = new LinkedHashMap<>();
                    for (DiagnosticIndicator ind : updatedIndicators) {
                        String uid = ind.targetUid != null ? ind.targetUid.trim() : "";
                        if (uid.isEmpty()) {
                            continue;
                        }
                        String label = (ind.targetLabel != null && !ind.targetLabel.isBlank())
                                ? ind.targetLabel.trim()
                                : uid;
                        AnnotationGroupKey key = new AnnotationGroupKey(resolveAnnotationScope(ind), uid, label);
                        grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(ind);
                    }
                    String effectiveCategory = (serviceCategory != null ? serviceCategory : ServiceCategory.OTHER).name();
                    String effectiveAuthor = (byUser != null && !byUser.isBlank()) ? byUser.trim() : "operator";
                    for (Map.Entry<AnnotationGroupKey, List<DiagnosticIndicator>> entry : grouped.entrySet()) {
                        AnnotationGroupKey key = entry.getKey();
                        List<DiagnosticIndicator> group = entry.getValue();
                        List<String> linkedIds = new ArrayList<>(group.size());
                        Set<String> dtcCodes = new LinkedHashSet<>();
                        for (DiagnosticIndicator ind : group) {
                            linkedIds.add(ind.indicatorId);
                            if (ind.dtcCode != null && !ind.dtcCode.isBlank()) {
                                dtcCodes.add(ind.dtcCode);
                            }
                        }
                        String rawSummary = (cleanNote != null && !cleanNote.isBlank())
                                ? cleanNote
                                : (action.name() + " on " + String.join(", ", dtcCodes) + " (" + key.targetLabel() + ")");
                        String summary = sanitizeShortNote(rawSummary, 500);
                        if (summary == null || summary.isBlank()) {
                            summary = action.name() + " (" + key.targetLabel() + ")";
                        }
                        createdAnnotations.add(new ServiceAnnotation(
                                UUID.randomUUID().toString(),
                                key.scopeType().name(),
                                key.targetUid(),
                                key.targetLabel(),
                                nowIso,
                                effectiveCategory,
                                summary,
                                effectiveAuthor,
                                linkedIds
                        ));
                    }
                    if (!createdAnnotations.isEmpty()) {
                        store.addAnnotations(createdAnnotations);
                    }
                }
            }
        }

        return new BatchAcknowledgeResult(
                normalizedIds.size(),
                List.copyOf(updatedIndicators),
                List.copyOf(createdAnnotations),
                List.copyOf(notFoundIds)
        );
    }

    private void applyAcknowledgeLocked(
            DiagnosticIndicator target,
            AckAction action,
            String sanitizedNote,
            String byUser,
            Instant now,
            String nowIso
    ) {
        applyAcknowledgeWithResolvedAt(target, action, sanitizedNote, byUser, now, nowIso, null);
    }

    static void applyAcknowledgeWithResolvedAt(
            DiagnosticIndicator target,
            AckAction action,
            String sanitizedNote,
            String byUser,
            Instant now,
            String nowIso,
            String resolvedAtIso
    ) {
        AckMetadata ack = target.ack != null ? target.ack : new AckMetadata();
        ack.action = action.name();
        ack.byUser = byUser;
        ack.at = nowIso;
        ack.note = sanitizedNote;

        switch (action) {
            case SNOOZE_24H -> {
                target.state = IndicatorState.SNOOZED.name();
                ack.until = now.plus(Duration.ofHours(24)).toString();
                ack.baselineRate = target.currentRateMetric;
                target.resolvedAt = null;
            }
            case SNOOZE_7D -> {
                target.state = IndicatorState.SNOOZED.name();
                ack.until = now.plus(Duration.ofDays(7)).toString();
                ack.baselineRate = target.currentRateMetric;
                target.resolvedAt = null;
            }
            case SNOOZE_30D -> {
                target.state = IndicatorState.SNOOZED.name();
                ack.until = now.plus(Duration.ofDays(30)).toString();
                ack.baselineRate = target.currentRateMetric;
                target.resolvedAt = null;
            }
            case DEFER_FOR_MAINTENANCE -> {
                target.state = IndicatorState.DEFERRED_MAINTENANCE.name();
                ack.until = null;
                ack.baselineRate = target.currentRateMetric;
                target.resolvedAt = null;
            }
            case DISMISS_AT_BASELINE -> {
                target.state = IndicatorState.DISMISSED_AT_BASELINE.name();
                ack.until = null;
                ack.baselineRate = target.currentRateMetric;
                target.resolvedAt = null;
            }
            case RESOLVE -> {
                target.state = IndicatorState.RESOLVED.name();
                ack.until = null;
                target.resolvedAt = (resolvedAtIso != null && !resolvedAtIso.isBlank()) ? resolvedAtIso : nowIso;
            }
            case REOPEN -> {
                target.state = IndicatorState.ACTIVE.name();
                ack.until = null;
                target.resolvedAt = null;
            }
        }
        target.ack = ack;
    }

    private static AnnotationScopeType resolveAnnotationScope(DiagnosticIndicator target) {
        if ("MOBILE".equals(target.subsystemType)) {
            return AnnotationScopeType.MOBILE;
        }
        if ("HOST".equals(target.domain)) {
            return AnnotationScopeType.HOST;
        }
        if ("NETWORK".equals(target.domain)) {
            return AnnotationScopeType.NETWORK;
        }
        return AnnotationScopeType.LANE;
    }

    public ServiceAnnotation addServiceAnnotation(
            AnnotationScopeType scopeType,
            String targetUid,
            String targetLabel,
            String serviceTimeUtc,
            ServiceCategory category,
            String summary,
            String author,
            List<String> linkedIndicatorIds
    ) throws IOException {
        if (targetUid == null || targetUid.isBlank()) {
            throw new IllegalArgumentException("targetUid is required");
        }
        String cleanSummary = sanitizeShortNote(summary, 500);
        if (cleanSummary == null || cleanSummary.isBlank()) {
            throw new IllegalArgumentException("summary is required");
        }
        String effectiveTime = (serviceTimeUtc != null && !serviceTimeUtc.isBlank())
                ? Instant.parse(serviceTimeUtc.trim()).toString()
                : clock.instant().toString();
        String label = (targetLabel != null && !targetLabel.isBlank()) ? targetLabel.trim() : targetUid.trim();

        ServiceAnnotation ann = new ServiceAnnotation(
                UUID.randomUUID().toString(),
                (scopeType != null ? scopeType : AnnotationScopeType.LANE).name(),
                targetUid.trim(),
                label,
                effectiveTime,
                (category != null ? category : ServiceCategory.OTHER).name(),
                cleanSummary,
                author != null ? author.trim() : "operator",
                linkedIndicatorIds != null ? linkedIndicatorIds : List.of()
        );
        return store.addAnnotation(ann);
    }

    // =========================================================================
    // Maintenance Handoff (Ed25519 Signed Export) & Closed-Loop Service Receipt
    // =========================================================================
    public PublicKeyInfo getHandoffPublicKeyInfo() throws IOException {
        return handoffService.getPublicKeyInfo();
    }

    public Map<String, Object> getHandoffPublicKeyPayload() throws IOException {
        PublicKeyInfo pk = handoffService.getPublicKeyInfo();
        SiteInfo site = buildHandoffSiteInfo(this.latestEvaluation);
        return pk.toMap(site);
    }

    public HandoffPackageResult buildMaintenanceHandoffPackage(
            String format,
            String statusesParam,
            List<String> indicatorIds,
            String operationalView,
            boolean includeHistory
    ) throws IOException {
        EvaluationResult eval = ensureEvaluated();
        SiteInfo site = buildHandoffSiteInfo(eval);
        return handoffService.buildHandoffPackage(
                format,
                statusesParam,
                indicatorIds,
                operationalView,
                includeHistory,
                site,
                eval.indicators(),
                store.listAnnotations()
        );
    }

    public Map<String, Object> importServiceReceipt(
            JsonObject receiptJson,
            boolean dryRun,
            String importedBy
    ) throws IOException {
        KnownTargetDirectory knownTargets = buildKnownTargetDirectory();
        return handoffService.importServiceReceipt(
                receiptJson,
                dryRun,
                importedBy,
                evalMutationLock,
                store,
                knownTargets,
                () -> this.latestEvaluation = null
        );
    }

    private SiteInfo buildHandoffSiteInfo(EvaluationResult eval) {
        String nodeId = (oscarConfig != null && oscarConfig.nodeId != null && !oscarConfig.nodeId.isBlank())
                ? oscarConfig.nodeId.trim()
                : "default";
        String deploymentName = (oscarConfig != null && oscarConfig.nodeName != null && !oscarConfig.nodeName.isBlank())
                ? oscarConfig.nodeName.trim()
                : (!"default".equals(nodeId) ? nodeId : "OSCAR Site");
        String oscarVersion = MaintenanceHandoffService.resolveOscarVersion();

        Set<String> laneUids = new LinkedHashSet<>(laneStates.keySet());
        Set<String> openIssueLaneUids = new LinkedHashSet<>();

        if (eval != null) {
            if (eval.fleetMatrix() != null && eval.fleetMatrix().rows() != null) {
                for (FleetMatrixRow row : eval.fleetMatrix().rows()) {
                    if (row == null || row.targetUid() == null || row.targetUid().isBlank()) {
                        continue;
                    }
                    boolean isMobile = row.equipmentFamily() != null
                            && row.equipmentFamily().toUpperCase(Locale.ROOT).startsWith("MOBILE");
                    if (!isMobile && SubsystemHealthEvaluator.isPerLaneSensorTarget(
                            row.domain(), null, row.targetUid(), row.label())) {
                        laneUids.add(row.targetUid());
                    }
                }
            }
            if (eval.indicators() != null) {
                for (DiagnosticIndicator ind : eval.indicators()) {
                    if (ind == null || ind.targetUid == null || ind.targetUid.isBlank()) {
                        continue;
                    }
                    if (SubsystemHealthEvaluator.isPerLaneSensorTarget(
                            ind.domain, ind.subsystemType, ind.targetUid, ind.targetLabel)) {
                        laneUids.add(ind.targetUid);
                        if (IndicatorState.ACTIVE.name().equals(ind.state)
                                || IndicatorState.DEFERRED_MAINTENANCE.name().equals(ind.state)) {
                            openIssueLaneUids.add(ind.targetUid);
                        }
                    }
                }
            }
        }

        int totalLanes = laneUids.size();
        int onlineLanes = 0;
        int degradedLanes = 0;
        for (String uid : laneUids) {
            LiveLaneRuntimeState st = laneStates.get(uid);
            boolean rpmOnline = (st == null || st.rpmOnline);
            if (rpmOnline) {
                onlineLanes++;
            }
            boolean liveFault = (st != null && (!st.rpmOnline || !st.cameraOnline || st.tamperActive));
            if (liveFault || openIssueLaneUids.contains(uid)) {
                degradedLanes++;
            }
        }
        return new SiteInfo(deploymentName, oscarVersion, nodeId, totalLanes, onlineLanes, degradedLanes);
    }

    private KnownTargetDirectory buildKnownTargetDirectory() {
        KnownTargetDirectory dir = new KnownTargetDirectory();
        for (LiveLaneRuntimeState st : laneStates.values()) {
            if (st != null && st.laneUid != null && !st.laneUid.isBlank()) {
                dir.register(st.laneUid, st.laneLabel, AnnotationScopeType.LANE);
            }
        }
        for (LiveMobileHourAccumulator mob : liveMobileHours.values()) {
            if (mob != null && mob.deviceUid != null && !mob.deviceUid.isBlank()) {
                dir.register(mob.deviceUid, mob.label, AnnotationScopeType.MOBILE);
            }
        }
        EvaluationResult snap = this.latestEvaluation;
        if (snap != null) {
            if (snap.fleetMatrix() != null && snap.fleetMatrix().rows() != null) {
                for (FleetMatrixRow row : snap.fleetMatrix().rows()) {
                    if (row != null && row.targetUid() != null) {
                        AnnotationScopeType scope = (row.equipmentFamily() != null
                                && row.equipmentFamily().toUpperCase(Locale.ROOT).startsWith("MOBILE"))
                                ? AnnotationScopeType.MOBILE
                                : AnnotationScopeType.LANE;
                        dir.register(row.targetUid(), row.label(), scope);
                    }
                }
            }
            if (snap.mobileUnits() != null) {
                for (MobileUnitSummary mu : snap.mobileUnits()) {
                    if (mu != null && mu.deviceUid() != null) {
                        dir.register(mu.deviceUid(), mu.label(), AnnotationScopeType.MOBILE);
                    }
                }
            }
        }
        // Include recent hot-ring rollups so known lanes/mobile units resolve immediately after restart.
        long endSec = clock.instant().getEpochSecond();
        long startSec = endSec - (7L * 86_400L);
        for (Map.Entry<String, List<LaneHourRollup>> e : store.queryLaneRollups(startSec, endSec, null).entrySet()) {
            List<LaneHourRollup> list = e.getValue();
            String label = BuiltInRuleHelpers.resolveLaneLabel(list, e.getKey());
            dir.register(e.getKey(), label, AnnotationScopeType.LANE);
        }
        for (Map.Entry<String, List<MobileHourRollup>> e : store.queryMobileRollups(startSec, endSec, null).entrySet()) {
            List<MobileHourRollup> list = e.getValue();
            String label = BuiltInRuleHelpers.resolveMobileLabel(list, e.getKey());
            dir.register(e.getKey(), label, AnnotationScopeType.MOBILE);
        }
        // Canonical host and network targets.
        dir.register("host:server", "OSCAR Host Server", AnnotationScopeType.HOST);
        dir.register("host:ups", "Host UPS", AnnotationScopeType.HOST);
        dir.register("site:power", "Site Power", AnnotationScopeType.HOST);
        dir.register("site:network", "Site Network", AnnotationScopeType.NETWORK);
        return dir;
    }

    // =========================================================================
    // Voluntary Privacy-Preserving Fleet Reliability Export
    // =========================================================================
    public ExportPreview previewFleetExport(ExportRequest request) {
        ExportRequest normalized = (request != null
                ? request
                : new ExportRequest(90, FleetReliabilityExporter.PSEUDONYM_EPHEMERAL, List.of(), "UNSPECIFIED")).normalized();
        Instant now = clock.instant();
        long endSec = now.getEpochSecond();
        long startSec = endSec - ((long) normalized.windowDays() * 86_400L);

        Map<String, List<LaneHourRollup>> lanes = store.queryLaneRollups(startSec, endSec, null);
        Map<String, List<MobileHourRollup>> mobiles = store.queryMobileRollups(startSec, endSec, null);
        List<HostHourRollup> hosts = store.queryHostRollups(startSec, endSec);
        EvaluationResult eval = ensureEvaluated();
        List<ServiceAnnotation> anns = store.listAnnotations();

        Set<String> laneIds = new LinkedHashSet<>();
        for (Map.Entry<String, List<LaneHourRollup>> e : lanes.entrySet()) {
            laneIds.add(e.getKey());
            if (!e.getValue().isEmpty() && e.getValue().get(0).laneLabel != null) {
                laneIds.add(e.getValue().get(0).laneLabel);
            }
            String resolvedLabel = BuiltInRuleHelpers.resolveLaneLabel(e.getValue(), e.getKey());
            if (!resolvedLabel.isEmpty()) {
                laneIds.add(resolvedLabel);
            }
        }
        for (Map.Entry<String, List<MobileHourRollup>> e : mobiles.entrySet()) {
            laneIds.add(e.getKey());
            if (!e.getValue().isEmpty() && e.getValue().get(0).label != null) {
                laneIds.add(e.getValue().get(0).label);
            }
            String resolvedLabel = BuiltInRuleHelpers.resolveMobileLabel(e.getValue(), e.getKey());
            if (!resolvedLabel.isEmpty()) {
                laneIds.add(resolvedLabel);
            }
        }
        Set<String> freeTexts = new LinkedHashSet<>();
        for (ServiceAnnotation a : anns) {
            if (a.summary != null) freeTexts.add(a.summary);
            if (a.author != null) freeTexts.add(a.author);
        }
        for (DiagnosticIndicator ind : eval.indicators()) {
            if (ind.ack != null) {
                if (ind.ack.note != null) freeTexts.add(ind.ack.note);
                if (ind.ack.byUser != null) freeTexts.add(ind.ack.byUser);
            }
        }

        SensitiveContext sensitive = new SensitiveContext(
                oscarConfig != null ? oscarConfig.nodeId : null,
                oscarConfig != null ? oscarConfig.nodeName : null,
                laneIds,
                freeTexts
        );
        return FleetReliabilityExporter.buildAndVerify(
                normalized,
                now,
                System.getProperty("oscar.version", "4.1.0"),
                store.rootDir().toString(),
                lanes,
                mobiles,
                hosts,
                eval.indicators(),
                anns,
                sensitive
        );
    }

    // =========================================================================
    // Support Bundle & Report Snapshots (Zero DuckDB Scans!)
    // =========================================================================
    public Map<String, Object> buildSupportBundleSnapshot() {
        EvaluationResult eval = ensureEvaluated();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schemaVersion", 1);
        m.put("generatedAt", clock.instant().toString());
        m.put("nationalSummary", getNationalSummaryPayload());
        m.put("hostSnapshot", buildHostSnapshotMap(eval));
        List<Map<String, Object>> active = new ArrayList<>();
        for (DiagnosticIndicator ind : eval.indicators()) {
            if (IndicatorState.ACTIVE.name().equals(ind.state)) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("dtcCode", ind.dtcCode);
                item.put("severity", ind.severity);
                item.put("domain", ind.domain);
                item.put("targetLabel", ind.targetLabel);
                item.put("advisorId", ind.advisorId);
                item.put("ruleId", ind.ruleId);
                item.put("ruleVersion", ind.ruleVersion);
                item.put("occurrenceCount", ind.occurrenceCount);
                item.put("observedText", ind.observedText);
                active.add(item);
            }
        }
        m.put("activeIndicators", active);
        m.put("correlatedOutageGroupCount", eval.correlatedOutageGroups().size());
        m.put("mobileUnitCount", mergeLoadedMobileUnits(eval.mobileUnits()).size());
        ActiveDiagnosticsExtensionState ext = this.activeExtensionState;
        m.put("rules", ext.ruleRegistry().buildSupportBundleSummary(effectiveConfig(ext)));
        m.put("backfill", getBackfillStatus().toMap());
        return m;
    }

    public ReportSnapshot buildReportSnapshot(Instant startUtc, Instant endUtc, String laneUidFilter) {
        Instant end = endUtc != null ? endUtc : clock.instant();
        Instant start = startUtc != null ? startUtc : end.minus(Duration.ofDays(30));
        long s = Math.min(start.getEpochSecond(), end.getEpochSecond());
        long e = Math.max(start.getEpochSecond(), end.getEpochSecond());

        Set<String> allowedLanes = parseLaneScopeSet(laneUidFilter);
        Map<String, List<LaneHourRollup>> allLanes = store.queryLaneRollups(s, e, null);
        Map<String, List<LaneHourRollup>> filteredLanes = new LinkedHashMap<>();
        for (Map.Entry<String, List<LaneHourRollup>> entry : allLanes.entrySet()) {
            if (allowedLanes.isEmpty()
                    || allowedLanes.contains(entry.getKey())
                    || (!entry.getValue().isEmpty() && allowedLanes.contains(entry.getValue().get(0).laneLabel))
                    || allowedLanes.contains(BuiltInRuleHelpers.resolveLaneLabel(entry.getValue(), entry.getKey()))) {
                filteredLanes.put(entry.getKey(), entry.getValue());
            }
        }

        Map<String, List<MobileHourRollup>> mobiles = store.queryMobileRollups(s, e, null);
        List<HostHourRollup> hosts = store.queryHostRollups(s, e);
        EvaluationResult eval = ensureEvaluated();

        return new ReportSnapshot(
                clock.instant(),
                Instant.ofEpochSecond(s),
                Instant.ofEpochSecond(e),
                oscarConfig != null && oscarConfig.nodeId != null ? oscarConfig.nodeId : "default",
                oscarConfig != null && oscarConfig.nodeName != null ? oscarConfig.nodeName : "",
                eval,
                filteredLanes,
                mobiles,
                hosts,
                store.listAnnotations(),
                latestHostStatus,
                latestUpsStatus,
                latestTlsStatus
        );
    }

    // =========================================================================
    // Helpers
    // =========================================================================
    private EvaluationResult ensureEvaluated() {
        EvaluationResult snap = this.latestEvaluation;
        if (snap != null) {
            return snap;
        }
        synchronized (evalMutationLock) {
            snap = this.latestEvaluation;
            if (snap != null) {
                return snap;
            }
            try {
                return evaluateAndFlushNow();
            } catch (IOException e) {
                logger.warn("On-demand subsystem health evaluation encountered I/O error: {}", e.getMessage());
                Instant now = clock.instant();
                long endSec = now.getEpochSecond();
                long laneStartSec = endSec - (180L * 86_400L);
                long startSec = endSec - (30L * 86_400L);
                ActiveDiagnosticsExtensionState ext = this.activeExtensionState;
                ZoneId seasonalZone = getSeasonalTimeZone();
                return SubsystemHealthEvaluator.evaluate(
                        enrichLaneLabelsFromLiveStates(store.queryLaneRollups(laneStartSec, endSec, null)),
                        store.queryMobileRollups(startSec, endSec, null),
                        store.queryHostRollups(startSec, endSec),
                        List.of(),
                        List.of(),
                        store.snapshotIndicatorsByKey(),
                        latestHostStatus,
                        latestUpsStatus,
                        latestTlsStatus,
                        ext.advisorRegistry(),
                        ext.ruleRegistry(),
                        effectiveConfig(ext),
                        now,
                        store.queryLaneMonthlySeasonalSummaries(SubsystemHealthStore.DEFAULT_SEASONAL_MAX_MONTHS, seasonalZone),
                        seasonalZone
                );
            }
        }
    }

    /**
     * Returns the latest host hardware and SCADA telemetry snapshot enriched with
     * disk burn-rate projection, TLS certificate days remaining, and UPS status.
     */
    public Map<String, Object> getHostHealthSnapshot() {
        HostHealthStatus fresh = hostInspector.inspect();
        if (fresh != null) {
            this.latestHostStatus = fresh;
        }
        return buildHostSnapshotMap(this.latestEvaluation);
    }

    private Map<String, Object> buildHostSnapshotMap(EvaluationResult eval) {
        HostHealthStatus h = latestHostStatus != null
                ? latestHostStatus
                : HostHealthStatus.unconfigured(clock.instant(), HostHealthStatusInspector.DEFAULT_STALE_THRESHOLD_SECONDS);
        UpsStatus u = latestUpsStatus != null
                ? latestUpsStatus
                : UpsStatus.unconfigured(clock.instant(), UpsStatusInspector.DEFAULT_STALE_THRESHOLD_SECONDS);
        GatewayTlsStatus tls = latestTlsStatus;

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("configured", h.configured());
        m.put("available", h.available());
        m.put("stale", h.stale());
        m.put("updatedAt", h.updatedAt());
        if (h.osFamily() != null && !h.osFamily().isBlank()) {
            m.put("osFamily", h.osFamily());
        }
        m.put("nvmeWearPctUsed", h.nvmeWearPctUsed());
        m.put("nvmeAvailableSparePct", h.nvmeAvailableSparePct());
        m.put("nvmeMediaErrors", h.nvmeMediaErrors());
        m.put("usbBackupWearPctUsed", h.usbBackupWearPctUsed());
        m.put("hoursSinceVerifiedBackup", h.hoursSinceVerifiedBackup());
        if (h.backupEnabled() != null) {
            m.put("backupEnabled", h.backupEnabled());
        }
        m.put("diskUsedPct", h.diskUsedPct());
        m.put("projectedDaysTo85PctDisk", eval != null ? eval.projectedDaysTo85PctDisk() : null);
        m.put("cpuTempCMax", h.cpuTempCMax());
        synchronized (hostAccLock) {
            m.put("cpuThermalThrottleDelta", liveHostHour != null ? liveHostHour.cpuThermalThrottleDelta : 0);
        }
        m.put("nicLinkSpeedMbps", h.nicLinkSpeedMbps());
        m.put("ntpMaxOffsetMs", h.ntpOffsetMs());
        m.put("tlsCertDaysRemaining", (tls != null && tls.available()) ? tls.daysRemaining() : null);
        m.put("upsStatus", u.status());
        // Additive v4.4.0 (Gelato) SCADA telemetry — omit Windows-only WSL/VHDX keys when null so Linux stays uncluttered
        if (h.inodeUsedPct() != null) {
            m.put("inodeUsedPct", h.inodeUsedPct());
        }
        if (h.inodeUsedCount() != null) {
            m.put("inodeUsedCount", h.inodeUsedCount());
        }
        if (h.inodeTotalCount() != null) {
            m.put("inodeTotalCount", h.inodeTotalCount());
        }
        if (h.maxFlatDirEntries() != null) {
            m.put("maxFlatDirEntries", h.maxFlatDirEntries());
        }
        if (h.backupLastVerifiedAt() != null && !h.backupLastVerifiedAt().isBlank()) {
            m.put("backupLastVerifiedAt", h.backupLastVerifiedAt());
        }
        if (h.backupVerifyPassed() != null) {
            m.put("backupVerifyPassed", h.backupVerifyPassed());
        }
        if (h.backupVerifyMessage() != null && !h.backupVerifyMessage().isBlank()) {
            m.put("backupVerifyMessage", h.backupVerifyMessage());
        }
        if (h.containerRuntime() != null && !h.containerRuntime().isBlank()) {
            m.put("containerRuntime", h.containerRuntime());
        }
        if (h.hostWatchdogActive() != null) {
            m.put("hostWatchdogActive", h.hostWatchdogActive());
        }
        if (h.wslVhdxBytes() != null) {
            m.put("wslVhdxBytes", h.wslVhdxBytes());
        }
        if (h.wslVhdxSparse() != null) {
            m.put("wslVhdxSparse", h.wslVhdxSparse());
        }
        if (h.wslVhdxExt4UsedBytes() != null) {
            m.put("wslVhdxExt4UsedBytes", h.wslVhdxExt4UsedBytes());
        }
        if (h.wslVhdxSlackBytes() != null) {
            m.put("wslVhdxSlackBytes", h.wslVhdxSlackBytes());
        }
        if (h.dockerBackendRssBytes() != null) {
            m.put("dockerBackendRssBytes", h.dockerBackendRssBytes());
        }
        if (h.vmmemWslBytes() != null) {
            m.put("vmmemWslBytes", h.vmmemWslBytes());
        }
        if (h.wslGuestRebootRequired() != null) {
            m.put("wslGuestRebootRequired", h.wslGuestRebootRequired());
        }
        if (h.wslGuestPendingSecurityUpdates() != null) {
            m.put("wslGuestPendingSecurityUpdates", h.wslGuestPendingSecurityUpdates());
        }
        if (h.wslGuestLastPatchedAt() != null && !h.wslGuestLastPatchedAt().isBlank()) {
            m.put("wslGuestLastPatchedAt", h.wslGuestLastPatchedAt());
        }
        if (h.hostBootFreeBytes() != null) {
            m.put("hostBootFreeBytes", h.hostBootFreeBytes());
        }
        if (h.hostBootUsedPct() != null) {
            m.put("hostBootUsedPct", h.hostBootUsedPct());
        }
        if (h.hostOsRebootRequired() != null) {
            m.put("hostOsRebootRequired", h.hostOsRebootRequired());
        }
        if (h.hostOsPendingSecurityUpdates() != null) {
            m.put("hostOsPendingSecurityUpdates", h.hostOsPendingSecurityUpdates());
        }
        if (h.hostOsPendingTotalUpdates() != null) {
            m.put("hostOsPendingTotalUpdates", h.hostOsPendingTotalUpdates());
        }
        if (h.hostOsPendingDockerUpdates() != null) {
            m.put("hostOsPendingDockerUpdates", h.hostOsPendingDockerUpdates());
        }
        if (h.hostOsLastPatchedAt() != null && !h.hostOsLastPatchedAt().isBlank()) {
            m.put("hostOsLastPatchedAt", h.hostOsLastPatchedAt());
        }
        if (h.hostOsAptCacheAgeDays() != null) {
            m.put("hostOsAptCacheAgeDays", h.hostOsAptCacheAgeDays());
        }
        if (h.hostOsLtsEolDate() != null && !h.hostOsLtsEolDate().isBlank()) {
            m.put("hostOsLtsEolDate", h.hostOsLtsEolDate());
        }
        if (h.hostOsDockerHeld() != null) {
            m.put("hostOsDockerHeld", h.hostOsDockerHeld());
        }
        if (h.hostOsTpm2LuksActive() != null) {
            m.put("hostOsTpm2LuksActive", h.hostOsTpm2LuksActive());
        }
        return m;
    }

    private Map<String, List<LaneHourRollup>> enrichLaneLabelsFromLiveStates(Map<String, List<LaneHourRollup>> lanes) {
        if (lanes == null || lanes.isEmpty() || laneStates.isEmpty()) {
            return lanes;
        }
        Map<String, List<LaneHourRollup>> enriched = null;
        for (Map.Entry<String, List<LaneHourRollup>> e : lanes.entrySet()) {
            String uid = e.getKey();
            List<LaneHourRollup> series = e.getValue();
            LiveLaneRuntimeState st = laneStates.get(uid);
            if (series == null || series.isEmpty() || st == null
                    || st.laneLabel == null || st.laneLabel.isBlank()
                    || BuiltInRuleHelpers.isUrnLabel(st.laneLabel)) {
                continue;
            }
            boolean hasPersistedNonUrn = false;
            for (int i = series.size() - 1; i >= 0; i--) {
                LaneHourRollup r = series.get(i);
                if (r != null && r.laneLabel != null && !r.laneLabel.isBlank()
                        && !BuiltInRuleHelpers.isUrnLabel(r.laneLabel)) {
                    hasPersistedNonUrn = true;
                    break;
                }
            }
            if (!hasPersistedNonUrn) {
                if (enriched == null) {
                    enriched = new LinkedHashMap<>(lanes);
                }
                List<LaneHourRollup> copy = new ArrayList<>(series);
                LaneHourRollup latestCopy = SubsystemHealthStore.copyLaneRollup(copy.get(copy.size() - 1));
                latestCopy.laneLabel = st.laneLabel.trim();
                copy.set(copy.size() - 1, latestCopy);
                enriched.put(uid, copy);
            }
        }
        return enriched != null ? enriched : lanes;
    }

    private LiveLaneRuntimeState ensureLaneState(
            String laneUid,
            String laneLabel,
            String family,
            String driverModel,
            String opView
    ) {
        String uid = laneUid != null ? laneUid.trim() : "unknown-lane";
        return laneStates.compute(uid, (k, existing) -> {
            LiveLaneRuntimeState st = existing != null ? existing : new LiveLaneRuntimeState();
            st.laneUid = uid;
            if (laneLabel != null && !laneLabel.isBlank()) {
                String trimmed = laneLabel.trim();
                if (!BuiltInRuleHelpers.isUrnLabel(trimmed)
                        || st.laneLabel == null || st.laneLabel.isBlank()
                        || BuiltInRuleHelpers.isUrnLabel(st.laneLabel)) {
                    st.laneLabel = BuiltInRuleHelpers.safeLabel(trimmed, uid);
                }
            } else if (st.laneLabel == null || st.laneLabel.isBlank()) {
                st.laneLabel = BuiltInRuleHelpers.safeLabel(null, uid);
            }
            if (family != null && !family.isBlank()) st.equipmentFamily = family.trim();
            if (driverModel != null && !driverModel.isBlank()) st.driverModel = driverModel.trim();
            if (opView != null && !opView.isBlank()) st.operationalView = opView.trim();
            return st;
        });
    }

    private LiveLaneHourAccumulator getOrRotateLaneAcc(LiveLaneRuntimeState st, Instant ts) {
        long hourSec = SubsystemHealthModels.truncateToUtcHourSec(ts);
        return liveLaneHours.compute(st.laneUid, (k, existing) -> {
            if (existing == null) {
                return new LiveLaneHourAccumulator(hourSec, st);
            }
            if (existing.bucketHourEpochSec != hourSec) {
                synchronized (existing) {
                    store.upsertLaneRollup(existing.toRollup());
                }
                return new LiveLaneHourAccumulator(hourSec, st);
            }
            return existing;
        });
    }

    private LiveMobileHourAccumulator getOrRotateMobileAcc(
            String deviceUid,
            String label,
            String model,
            String firmware,
            Instant ts
    ) {
        String uid = deviceUid != null ? deviceUid.trim() : "unknown-mobile";
        long hourSec = SubsystemHealthModels.truncateToUtcHourSec(ts);
        return liveMobileHours.compute(uid, (k, existing) -> {
            String cleanLabel = BuiltInRuleHelpers.safeLabel(label, uid);
            if (existing == null) {
                return new LiveMobileHourAccumulator(hourSec, uid, cleanLabel,
                        model != null ? model : "RS-350", firmware != null ? firmware : "unknown");
            }
            if (existing.bucketHourEpochSec != hourSec) {
                synchronized (existing) {
                    store.upsertMobileRollup(existing.toRollup());
                }
                String nextLabel = (label != null && !label.isBlank() && !BuiltInRuleHelpers.isUrnLabel(label))
                        ? label.trim()
                        : BuiltInRuleHelpers.safeLabel(existing.label, uid);
                return new LiveMobileHourAccumulator(hourSec, uid, nextLabel,
                        model != null ? model : existing.deviceModel, firmware != null ? firmware : existing.firmwareVersion);
            }
            return existing;
        });
    }

    private String resolveLaneUid(
            String raw,
            Map<String, List<LaneHourRollup>> rollups,
            Map<String, List<LaneMonthSeasonalSummary>> seasonalByLane
    ) {
        if (raw == null || raw.isBlank()) return null;
        String q = raw.trim();
        if (rollups.containsKey(q) || laneStates.containsKey(q)
                || (seasonalByLane != null && seasonalByLane.containsKey(q))) {
            return q;
        }
        for (Map.Entry<String, List<LaneHourRollup>> e : rollups.entrySet()) {
            if (!e.getValue().isEmpty()) {
                if (q.equalsIgnoreCase(e.getValue().get(0).laneLabel)
                        || q.equalsIgnoreCase(BuiltInRuleHelpers.resolveLaneLabel(e.getValue(), e.getKey()))) {
                    return e.getKey();
                }
            }
        }
        if (seasonalByLane != null) {
            for (Map.Entry<String, List<LaneMonthSeasonalSummary>> e : seasonalByLane.entrySet()) {
                if (!e.getValue().isEmpty()) {
                    String sLabel = e.getValue().get(e.getValue().size() - 1).laneLabel();
                    if (q.equalsIgnoreCase(sLabel)
                            || q.equalsIgnoreCase(BuiltInRuleHelpers.safeLabel(sLabel, e.getKey()))) {
                        return e.getKey();
                    }
                }
            }
        }
        for (LiveLaneRuntimeState st : laneStates.values()) {
            if (q.equalsIgnoreCase(st.laneLabel)
                    || q.equalsIgnoreCase(BuiltInRuleHelpers.safeLabel(st.laneLabel, st.laneUid))) {
                return st.laneUid;
            }
        }
        return null;
    }

    private String resolveMobileUid(String raw, Map<String, List<MobileHourRollup>> rollups) {
        if (raw == null || raw.isBlank()) return null;
        String q = raw.trim();
        if (rollups.containsKey(q)) {
            return q;
        }
        for (Map.Entry<String, List<MobileHourRollup>> e : rollups.entrySet()) {
            if (!e.getValue().isEmpty()) {
                if (q.equalsIgnoreCase(e.getValue().get(0).label)
                        || q.equalsIgnoreCase(BuiltInRuleHelpers.resolveMobileLabel(e.getValue(), e.getKey()))) {
                    return e.getKey();
                }
            }
        }
        return null;
    }

    private static Map<String, Object> liveIssueItem(
            String type, String domain, String subsystemType, String targetUid, String label, String severity, String dtcCode, long sinceMs
    ) {
        String laneViewLink = SubsystemHealthEvaluator.isPerLaneSensorTarget(domain, subsystemType, targetUid, label)
                ? "/lane-view?name=" + java.net.URLEncoder.encode(label, java.nio.charset.StandardCharsets.UTF_8)
                : null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("domain", domain);
        m.put("subsystemType", subsystemType);
        m.put("targetUid", targetUid);
        m.put("label", label);
        m.put("severity", severity);
        m.put("dtcCode", dtcCode);
        m.put("laneView", laneViewLink);
        m.put("since", sinceMs > 0L ? Instant.ofEpochMilli(sinceMs).toString() : null);
        return m;
    }

    private static String detectLaneEquipmentFamily(LaneSystem lane) {
        for (Object member : lane.getMembers().values()) {
            if (member == null) continue;
            String cls = member.getClass().getName().toLowerCase(Locale.ROOT);
            if (cls.contains("rapiscan")) return "RAPISCAN_RPM";
            if (cls.contains("aspect")) return "ASPECT_RPM";
            if (cls.contains("rs350")) return "MOBILE_RS350";
            if (cls.contains("kromek")) return "MOBILE_KROMEK_D5";
        }
        return "GENERIC_RPM";
    }

    private List<MobileUnitSummary> mergeLoadedMobileUnits(List<MobileUnitSummary> evaluatedUnits) {
        List<MobileUnitSummary> merged = new ArrayList<>();
        Set<String> seenUids = new LinkedHashSet<>();
        if (evaluatedUnits != null) {
            for (MobileUnitSummary m : evaluatedUnits) {
                if (m == null) {
                    continue;
                }
                merged.add(m);
                if (m.deviceUid() != null && !m.deviceUid().isBlank()) {
                    seenUids.add(m.deviceUid().trim());
                }
            }
        }
        if (hub != null && hub.getModuleRegistry() != null) {
            Collection<IModule<?>> loaded = hub.getModuleRegistry().getLoadedModules();
            if (loaded != null) {
                for (IModule<?> mod : loaded) {
                    if (!(mod instanceof MobileDetectorSystem mobile)) {
                        continue;
                    }
                    String uid = mobile.getUniqueIdentifier();
                    if ((uid == null || uid.isBlank()) && mobile.getConfiguration() != null) {
                        uid = LaneSystem.resolveConfiguredUniqueIdentifier(mobile.getConfiguration());
                    }
                    if (uid == null || uid.isBlank()) {
                        uid = mobile.getLocalID();
                    }
                    if (uid == null || uid.isBlank() || !seenUids.add(uid.trim())) {
                        continue;
                    }
                    String label = BuiltInRuleHelpers.safeLabel(mobile.getName(), uid);
                    String model = detectMobileModel(mobile);
                    String status = mobile.getCurrentError() != null
                            ? Severity.CRITICAL.name()
                            : (mobile.isStarted() ? Severity.OK.name() : Severity.ADVISORY.name());
                    merged.add(new MobileUnitSummary(
                            uid.trim(),
                            label,
                            model,
                            "live",
                            status,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            0.0,
                            0.0,
                            List.of()
                    ));
                }
            }
        }
        return merged;
    }

    private static String detectMobileModel(MobileDetectorSystem mobile) {
        if (mobile.getMembers() != null) {
            for (Object member : mobile.getMembers().values()) {
                if (member == null) continue;
                String cls = member.getClass().getName().toLowerCase(Locale.ROOT);
                if (cls.contains("rs350")) return "RS-350";
                if (cls.contains("phone")) return "OSCAR-MIKE Phone";
                if (cls.contains("d5")) return "Kromek D5";
                if (cls.contains("d3s")) return "Kromek D3S";
            }
        }
        if (mobile.getConfiguration() instanceof com.botts.impl.system.lane.mobile.config.MobileDetectorConfig mcfg
                && mcfg.detectorConfig instanceof com.botts.impl.system.lane.config.PhoneRPMConfig) {
            return "OSCAR-MIKE Phone";
        }
        return "RS-350";
    }

    private static String inferMobileFamily(String model) {
        if (model == null) return "MOBILE_SPECTROSCOPIC";
        String lower = model.toLowerCase(Locale.ROOT);
        if (lower.contains("rs-350") || lower.contains("rs350")) return "MOBILE_RS350";
        if (lower.contains("d5") || lower.contains("kromek")) return "MOBILE_KROMEK_D5";
        return "MOBILE_SPECTROSCOPIC";
    }

    private static String extractOperationalView(LaneSystem lane) {
        if (lane == null || lane.getConfiguration() == null
                || lane.getConfiguration().operationalViewKeys == null
                || lane.getConfiguration().operationalViewKeys.isEmpty()) {
            return "";
        }
        List<String> keys = new ArrayList<>();
        for (String k : lane.getConfiguration().operationalViewKeys) {
            if (k != null && !k.isBlank()) {
                keys.add(k.trim());
            }
        }
        return String.join(",", keys);
    }

    private static boolean matchesOperationalView(String requestedView, String storedViews) {
        if (requestedView == null || requestedView.isBlank()) {
            return true;
        }
        if (storedViews == null || storedViews.isBlank()) {
            return false;
        }
        for (String part : storedViews.split(",")) {
            if (requestedView.equalsIgnoreCase(part.trim())) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> parseLaneScopeSet(String raw) {
        if (raw == null || raw.isBlank() || "NONE".equalsIgnoreCase(raw.trim())) {
            return Collections.emptySet();
        }
        Set<String> set = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                set.add(trimmed);
            }
        }
        return set;
    }

    private static Instant extractTimestamp(DataEvent ev, DataBlock rec) {
        if (ev != null && ev.getTimeStamp() > 0L) {
            long t = ev.getTimeStamp();
            return t > 10_000_000_000L ? Instant.ofEpochMilli(t) : Instant.ofEpochSecond(t);
        }
        try {
            Instant ts = rec.getTimeStamp(0);
            if (ts != null) return ts;
        } catch (Exception ignored) {
        }
        return Instant.now();
    }

    private static String safeAtomString(DataBlock rec, int idx) {
        try {
            return rec.getStringValue(idx);
        } catch (Exception ignored) {
            return "";
        }
    }

    private static double safeAtomDouble(DataBlock rec, int idx) {
        try {
            return rec.getDoubleValue(idx);
        } catch (Exception ignored) {
            return 0.0;
        }
    }

    private static Double maxNullable(Double a, Double b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.max(a, b);
    }

    private static String sanitizeShortNote(String raw, int maxLen) {
        if (raw == null) return null;
        String cleaned = raw.replaceAll("[\\p{Cntrl}&&[^\\t\\n\\r]]", "").trim();
        if (cleaned.isEmpty()) return null;
        return cleaned.length() > maxLen ? cleaned.substring(0, maxLen) : cleaned;
    }
}
