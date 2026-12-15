/***************************** BEGIN LICENSE BLOCK ***************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2025 the Initial Developer. All Rights Reserved.

 ******************************* END LICENSE BLOCK ***************************/

package com.botts.impl.system.lane;

import com.botts.impl.system.lane.helpers.RpmRecoverySupervisor;


import com.botts.impl.process.d5.occupancy.D5OccupancyProcessConfig;
import com.botts.impl.process.d5.occupancy.D5OccupancyProcessModule;
import com.botts.impl.process.rs350.occupancy.Rs350OccupancyProcessConfig;
import com.botts.impl.process.rs350.occupancy.Rs350OccupancyProcessModule;
import com.botts.impl.sensor.aspect.AspectConfig;
import com.botts.impl.sensor.aspect.AspectSensor;
import com.botts.impl.sensor.aspect.comm.ModbusTCPCommProvider;
import com.botts.impl.sensor.aspect.comm.ModbusTCPCommProviderConfig;
import com.botts.impl.sensor.kromek.d5.D5Sensor;
import com.botts.impl.sensor.rapiscan.EMLConfig;
import com.botts.impl.sensor.rapiscan.RapiscanConfig;
import com.botts.impl.sensor.rapiscan.RapiscanSensor;
import com.botts.impl.sensor.phone.PhonePushSensor;
import com.botts.impl.sensor.rs350.RS350Config;
import com.botts.impl.sensor.rs350.RS350Sensor;
import com.botts.impl.system.lane.helpers.eml.EmlAutoAdjudicationHelper;
import com.botts.impl.system.lane.helpers.ocr.OcrHelper;
import com.botts.impl.system.lane.helpers.webid.WebIdHelper;
import com.botts.impl.system.lane.helpers.webrelay.LaneWebRelayController;
import org.sensorhub.impl.utils.rad.output.N42Output;
import com.botts.impl.system.lane.config.*;
import com.botts.impl.system.lane.helpers.occupancy.OccupancyProcessStarter;
import com.botts.impl.system.lane.helpers.occupancy.OccupancyWrapper;
import com.botts.impl.system.lane.helpers.occupancy.OccupancyStatusOutput;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.data.IDataProducerModule;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.DataStoreException;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.datastore.system.SystemFilter;
import org.sensorhub.api.event.Event;
import org.sensorhub.api.event.EventUtils;
import org.sensorhub.api.module.ModuleConfig;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.sensor.SensorConfig;
import org.sensorhub.api.sensor.SensorException;
import org.sensorhub.api.system.SystemRemovedEvent;
import org.sensorhub.impl.comm.TCPCommProviderConfig;
import org.sensorhub.impl.module.AbstractModule;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.sensor.AbstractSensorModule;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.sensor.SensorSystemConfig;
import org.sensorhub.impl.sensor.ffmpeg.FFMPEGSensorBase;
import org.sensorhub.impl.sensor.ffmpeg.config.FFMPEGConfig;
import org.sensorhub.impl.sensor.ffmpeg.FFMPEGSensor;
import org.sensorhub.impl.system.SystemDatabaseTransactionHandler;
import org.sensorhub.utils.MsgUtils;
import org.vast.util.Asserts;
import org.vast.sensorML.SMLFactory;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Extended functionality of the SensorSystem class unique for Open Source Central Alarm and Response (OSCAR)
 *
 * @author Alex Almanza
 * @author Kyle Fitzpatrick
 * @author Kalyn Stricklin
 * @since March 2025
 */
public class LaneSystem extends SensorSystem implements IAutoStartDispatchStatus {

    private static final String URN_PREFIX = "urn:";
    private static final String LANE_SYSTEM_PREFIX = URN_PREFIX + "osh:system:lane:";
    private static final String RAPISCAN_URI = URN_PREFIX + "osh:sensor:rapiscan";
    private static final String RS350_URI = URN_PREFIX + "osh:sensor:rsi:rs350";
    private static final String D5_URI = URN_PREFIX + "osh:sensor:kromek:d5";
    // Must match PhonePushSensor.UID_PREFIX (urn:osh:sensor:phone:)
    private static final String PHONE_URI = URN_PREFIX + "osh:sensor:phone";
    private static final String ASPECT_URI = URN_PREFIX + "osh:sensor:aspect";
    private static final String PROCESS_URI = URN_PREFIX + "osh:process:occupancy";
    private static final Set<Class<?>> WEBID_SENSORS = Set.of(RS350Sensor.class);
    private static final String DEFAULT_XMLID_PREFIX = "lane";
    public static final String OPERATIONAL_VIEW_KEYWORD_PREFIX = "oscar:view:";
    public static final String EXTENDED_OCCUPANCY_THRESHOLD_KEYWORD_PREFIX = "oscar:extended-occupancy-threshold-min:";
    private static final String OPERATIONAL_VIEW_KEY_PATTERN = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";

    volatile AbstractSensorModule<?> existingRPMModule = null;
    IDataProducerModule<?> occupancyProducer = null;
    Flow.Subscription subscription = null;
    private final Object subscriptionLock = new Object();
    private long subscriptionGeneration = 0;
    private ExecutorService threadPool = null;
    private volatile RpmRecoverySupervisor rpmRecovery = null;
    private volatile boolean destroyed = false;
    private volatile boolean autoStartDispatchComplete;
    private final AtomicBoolean syncingEndpoints = new AtomicBoolean(false);
    /** Guards creating and stopping the occupancy helpers (EML auto-adjudication, WebID, OCR). */
    private final Object occupancyHelperLock = new Object();
    private volatile org.sensorhub.api.datastore.obs.IObsStore laneObsStore;
    Map<String, FFMPEGConfig> ffmpegConfigs = null;
    OccupancyWrapper occupancyWrapper;
    OccupancyStatusOutput occupancyStatusOutput;
    WebIdHelper webIdHelper;
    EmlAutoAdjudicationHelper emlAutoAdjudicationHelper;

    AdjudicationControl adjudicationControl;
    LaneRelayControl laneRelayControl;
    LaneWebRelayController webRelayController;
    WebIdOutput webIdOutput;
    N42Output<?> n42Output;
    VehicleOcrOutput vehicleOcrOutput;
    OcrHelper ocrHelper;

    @Override
    protected void setState(ModuleEvent.ModuleState newState) {
        // SensorSystem publishes STARTED immediately before it synchronously
        // dispatches start to each auto-start child. Keep the separate boundary
        // false across that entire pass so application readiness cannot race it.
        if (newState == ModuleEvent.ModuleState.STARTED) {
            autoStartDispatchComplete = false;
            try {
                super.setState(newState);
            } finally {
                autoStartDispatchComplete = true;
            }
            // Reconcile any child RPM / FFmpeg modules that reached STARTED
            // synchronously during super.setState(STARTED) before the async
            // EventBus subscription delivered their STATE_CHANGED events.
            syncStartedMembersToOccupancyWrapper();
            if (occupancyProducer != null
                    && occupancyProducer.getCurrentState() == ModuleEvent.ModuleState.STARTED) {
                reattachStrandedOccupancyHelpers();
            }
        } else {
            super.setState(newState);
        }
    }

    @Override
    public boolean isAutoStartDispatchComplete() {
        return autoStartDispatchComplete;
    }

    @Override
    public boolean isMemberUnderRecovery(Object member) {
        RpmRecoverySupervisor recovery = rpmRecovery;
        return recovery != null && member != null && member == existingRPMModule && recovery.isRecovering();
    }

    @Override
    protected void doInit() throws SensorHubException {
        validateOperationalViewKeys();
        validateExtendedOccupancyThreshold();
        cancelLaneEventSubscription();
        shutdownThreadPool();
        ensureThreadPool();
        ffmpegConfigs = new HashMap<>();
        // Re-init replaces the wrapper, so cancel the outgoing one's event-bus
        // subscriptions first — dropping the reference alone would leave an
        // orphan listening for occupancies and recording alongside its
        // replacement.
        if (occupancyWrapper != null)
            occupancyWrapper.stop();
        occupancyWrapper = null;
        existingRPMModule = null;
        occupancyProducer = null;

        // generate unique ID
        if (config.uniqueID != null && !config.uniqueID.equals(AUTO_ID)) {
            if (config.uniqueID.startsWith(URN_PREFIX)) {
                this.uniqueID = config.uniqueID;
                String suffix = config.uniqueID.replace(URN_PREFIX, "");
                generateXmlID(DEFAULT_XMLID_PREFIX, suffix);
            } else {
                this.uniqueID = createLaneUID(config.uniqueID);
                generateXmlID(DEFAULT_XMLID_PREFIX, config.uniqueID);
            }
        }

        // Synchronously detach any offline fallback receiver for this lane before
        // live registration subscribes to adjudicationControl on the EventBus.
        releaseOfflineAdjudicationFallback();

        // Ensure name is at most 12 characters
        if (config.name.length() > 12)
            throw new SensorHubException("Lane name must be 12 or less characters", new IllegalArgumentException("Module name must be 12 or less characters"));

        // Check state members too in case config hasn't been updated
        for (var member : getMembers().values()) {
            if (member instanceof RapiscanSensor || member instanceof AspectSensor || member instanceof PhonePushSensor) {
                // these produce occupancies natively (a phone posts its own alarm events)
                existingRPMModule = (AbstractSensorModule<?>) member;
                occupancyProducer = (IDataProducerModule<?>) member;
            } else if (member instanceof FFMPEGSensor) {
                ffmpegConfigs.put(member.getLocalID(), ((FFMPEGSensor) member).getConfiguration());

            // Want to be able to handle both RS350/D5 and their processes.
            } else if (member instanceof RS350Sensor || member instanceof D5Sensor) {
                existingRPMModule = (AbstractSensorModule<?>) member;
            } else if (member instanceof Rs350OccupancyProcessModule || member instanceof D5OccupancyProcessModule) {
                occupancyProducer = (IDataProducerModule<?>) member;
            }
        }

        // Bidirectional synchronization between LaneOptionsConfig and child sensor ModuleConfigs
        reconcileLaneEndpoints();

        webIdOutput = new WebIdOutput(this);
        addOutput(webIdOutput, false);

        n42Output = new N42Output<>(this);
        addOutput(n42Output, false);

        occupancyStatusOutput = new OccupancyStatusOutput(this);
        occupancyStatusOutput.setExtendedOccupancyThresholdMinutes(getExtendedOccupancyThresholdMinutes());
        addOutput(occupancyStatusOutput, false);

        // OCR is strictly opt-in: disabled lanes register no vehicleOcr datastream
        if (getConfiguration().ocrConfig != null && getConfiguration().ocrConfig.enabled) {
            vehicleOcrOutput = new VehicleOcrOutput(this);
            addOutput(vehicleOcrOutput, false);
        } else {
            vehicleOcrOutput = null;
        }

        adjudicationControl = new AdjudicationControl(this);
        addControlInput(adjudicationControl);

        if (getConfiguration().webRelayConfig != null && getConfiguration().webRelayConfig.enabled) {
            laneRelayControl = new LaneRelayControl(this);
            addControlInput(laneRelayControl);
        } else {
            laneRelayControl = null;
        }

        String statusMsg = "Note: ";
        if (existingRPMModule == null)
            statusMsg += "No RPM driver found in lane.\n";
        if (!statusMsg.equalsIgnoreCase("Note: "))
            reportStatus(statusMsg);

        boolean rpmFailedToInit = false;

        // Init modules all modules except process module as it requires other modules to be started
        for (var module: getMembers().values()) {
            if (destroyed) {
                break;
            }
            if (module != null && module instanceof AbstractSensorModule<?>) {
                try {
                    var state = module.getCurrentState();
                    if (state == ModuleEvent.ModuleState.INITIALIZING) {
                        module.waitForState(ModuleEvent.ModuleState.INITIALIZED, 10000);
                    } else if (state != ModuleEvent.ModuleState.INITIALIZED
                            && state != ModuleEvent.ModuleState.STARTING
                            && state != ModuleEvent.ModuleState.STARTED) {
                        module.init();
                    }
                }
                catch (Exception e) {
                    // If RPM fails to initialize, then don't load process module
                    if (module instanceof RapiscanSensor || module instanceof AspectSensor
                            || module instanceof RS350Sensor || module instanceof D5Sensor
                            || module instanceof PhonePushSensor)
                        rpmFailedToInit = true;
                    getLogger().error("Cannot initialize system component {}", MsgUtils.moduleString(module), e);
                }
            }
        }

        if (destroyed) {
            stopRpmRecovery();
            cancelLaneEventSubscription();
            shutdownThreadPool();
            throw new SensorHubException("Lane module has been destroyed");
        }

        ensureLaneEventSubscription();
    }

    @Override
    protected void updateSensorDescription() {
        synchronized (sensorDescLock) {
            super.updateSensorDescription();

            String defUri = getSystemDefinitionUri();
            if (defUri != null && sensorDescription != null) {
                sensorDescription.setDefinition(defUri);
            }

            if (config == null)
                return;

            var keywords = new SMLFactory().newKeywordList();
            if (getConfiguration().operationalViewKeys != null) {
                getConfiguration().operationalViewKeys.stream()
                        .filter(Objects::nonNull)
                        .map(String::trim)
                        .filter(key -> key.matches(OPERATIONAL_VIEW_KEY_PATTERN))
                        .distinct()
                        .sorted()
                        .map(key -> OPERATIONAL_VIEW_KEYWORD_PREFIX + key)
                        .forEach(keywords::addKeyword);
            }
            if (isExtendedOccupancyMonitoringEnabled()) {
                keywords.addKeyword(EXTENDED_OCCUPANCY_THRESHOLD_KEYWORD_PREFIX + getExtendedOccupancyThresholdMinutes());
            }
            if (getConfiguration().webRelayConfig != null && getConfiguration().webRelayConfig.enabled) {
                keywords.addKeyword("oscar:webrelay-enabled:true");
            }
            contributeAdditionalKeywords(keywords);

            if (keywords.getNumKeywords() > 0)
                sensorDescription.addKeywords(keywords);
        }
    }

    protected boolean isExtendedOccupancyMonitoringEnabled() {
        return true;
    }

    protected String getSystemDefinitionUri() {
        return null;
    }

    protected void contributeAdditionalKeywords(net.opengis.sensorml.v20.KeywordList keywords) {
    }

    public int getExtendedOccupancyThresholdMinutes() {
        if (config == null || getConfiguration().extendedOccupancyThresholdMinutes <= 0) {
            return LaneConfig.DEFAULT_EXTENDED_OCCUPANCY_THRESHOLD_MINUTES;
        }
        return Math.min(
                LaneConfig.MAX_EXTENDED_OCCUPANCY_THRESHOLD_MINUTES,
                getConfiguration().extendedOccupancyThresholdMinutes);
    }

    private void validateExtendedOccupancyThreshold() throws SensorHubException {
        if (getConfiguration() == null)
            return;
        int configured = getConfiguration().extendedOccupancyThresholdMinutes;
        if (configured == 0) {
            getConfiguration().extendedOccupancyThresholdMinutes = LaneConfig.DEFAULT_EXTENDED_OCCUPANCY_THRESHOLD_MINUTES;
            return;
        }
        if (configured < LaneConfig.MIN_EXTENDED_OCCUPANCY_THRESHOLD_MINUTES
                || configured > LaneConfig.MAX_EXTENDED_OCCUPANCY_THRESHOLD_MINUTES) {
            throw new SensorHubException(
                    "Extended occupancy threshold must be between "
                            + LaneConfig.MIN_EXTENDED_OCCUPANCY_THRESHOLD_MINUTES
                            + " and "
                            + LaneConfig.MAX_EXTENDED_OCCUPANCY_THRESHOLD_MINUTES
                            + " minutes: "
                            + configured);
        }
    }

    private void validateOperationalViewKeys() throws SensorHubException {
        if (getConfiguration().operationalViewKeys == null) {
            getConfiguration().operationalViewKeys = new ArrayList<>();
            return;
        }

        var normalizedKeys = new TreeSet<String>();
        for (var configuredKey : getConfiguration().operationalViewKeys) {
            var key = configuredKey == null ? "" : configuredKey.trim();
            if (!key.matches(OPERATIONAL_VIEW_KEY_PATTERN)) {
                throw new SensorHubException("Operational view keys must be 1-63 lowercase letters, numbers, or hyphens and cannot begin or end with a hyphen: " + configuredKey);
            }
            normalizedKeys.add(key);
        }
        getConfiguration().operationalViewKeys = new ArrayList<>(normalizedKeys);
    }

    public N42Output<?> getN42Output() {
        return this.n42Output;
    }

    public OccupancyStatusOutput getOccupancyStatusOutput() {
        return occupancyStatusOutput;
    }

    public OccupancyWrapper getOccupancyWrapper() {
        return occupancyWrapper;
    }

    public LaneWebRelayController getWebRelayController() {
        return webRelayController;
    }

    public synchronized void refreshWebRelayRuntime() {
        WebRelayConfig wrCfg = getConfiguration() != null ? getConfiguration().webRelayConfig : null;
        if (wrCfg == null) {
            wrCfg = new WebRelayConfig();
            if (getConfiguration() != null) {
                getConfiguration().webRelayConfig = wrCfg;
            }
        }
        var state = getCurrentState();
        boolean runtimeActive = state == ModuleEvent.ModuleState.STARTING
                || state == ModuleEvent.ModuleState.STARTED
                || state == ModuleEvent.ModuleState.INITIALIZED;
        if (sensorDescription != null) {
            updateSensorDescription();
        }
        if (!runtimeActive || !wrCfg.enabled) {
            if (webRelayController != null) {
                webRelayController.close();
                webRelayController = null;
            }
            return;
        }
        if (laneRelayControl == null) {
            laneRelayControl = new LaneRelayControl(this);
            if (!getCommandInputs().containsKey(LaneRelayControl.NAME)) {
                addControlInput(laneRelayControl);
            }
        }
        if (webRelayController == null) {
            webRelayController = new LaneWebRelayController(this, occupancyProducer, wrCfg);
        } else {
            webRelayController.reconfigure(wrCfg, occupancyProducer);
        }
    }

    private FFMPEGSensorBase<?> createFFmpegModule(FFMPEGConfig ffmpegConfig) throws SensorHubException {
        // Get ffmpeg submodule with the same unique serial num
        // If there is a module registered for this serial number, then the driver was already registered
        var ffmpegModuleOpt = getMembers().values().stream().filter(
                module -> (
                        module instanceof FFMPEGSensor && ((FFMPEGSensor) module).getConfiguration().serialNumber.equals(ffmpegConfig.serialNumber)
                )
        ).findFirst();

        // Register the new module
        if (ffmpegModuleOpt.isEmpty()) {
            return (FFMPEGSensorBase<?>) registerSubmodule(ffmpegConfig);
        } else { // If there is already a module registered, then update the config
            FFMPEGSensor module = (FFMPEGSensor) ffmpegModuleOpt.get();
            ffmpegConfig.id = module.getLocalID();
            module.updateConfig(ffmpegConfig);
            return module;
        }
    }

    @Override
    protected void beforeInit() throws SensorHubException {
        if (destroyed) {
            throw new SensorHubException("Lane module has been destroyed");
        }
        removeOccupancyProcess();
        super.beforeInit();
    }

    @Override
    protected void beforeStart() throws SensorHubException {
        if (destroyed) {
            throw new SensorHubException("Lane module has been destroyed");
        }
        // Restore executor and EventBus lifecycle subscription on stop -> start
        // transitions (which bypass doInit()) before child RPM/camera modules
        // start so OccupancyWrapper receives child STARTED transitions.
        ensureThreadPool();
        ensureLaneEventSubscription();
        // Re-assert release on stop -> start transitions (which bypass doInit())
        // right before super.beforeStart() registers live control inputs on the EventBus.
        releaseOfflineAdjudicationFallback();
        removeOccupancyProcess();
        super.beforeStart();
    }

    /**
     * Resolves the canonical lane system UID from a {@link SensorSystemConfig} before
     * {@link #doInit()} has populated {@code uniqueID}.
     */
    public static String resolveConfiguredUniqueIdentifier(SensorSystemConfig config) {
        if (config == null || config.uniqueID == null || config.uniqueID.isBlank() || AUTO_ID.equals(config.uniqueID)) {
            return null;
        }
        return config.uniqueID.startsWith(URN_PREFIX)
                ? config.uniqueID
                : LANE_SYSTEM_PREFIX + config.uniqueID;
    }

    private void releaseOfflineAdjudicationFallback() {
        if (!hasParentHub()) {
            return;
        }
        String uid = getUniqueIdentifier();
        if (uid == null || uid.isBlank()) {
            uid = resolveConfiguredUniqueIdentifier(config);
        }
        if (uid == null || uid.isBlank()) {
            return;
        }
        var hub = getParentHub();
        AdjudicationControl.notifyOfflineReleaseHooks(hub, uid);
        if (hub.getModuleRegistry() != null) {
            var loaded = hub.getModuleRegistry().getLoadedModules();
            if (loaded != null) {
                for (var module : loaded) {
                    if (module instanceof IOfflineAdjudicationController controller) {
                        try {
                            controller.releaseOfflineAdjudication(uid);
                        } catch (Throwable t) {
                            getLogger().debug("Ignoring offline adjudication controller release failure for {}: {}",
                                    uid, t.getMessage());
                        }
                    }
                }
            }
        }
    }

    private void removeOccupancyProcess() throws SensorHubException {
        for (var member : new ArrayList<>(this.getMembers().values())) {
            if (member instanceof Rs350OccupancyProcessModule || member instanceof D5OccupancyProcessModule) {
                this.removeSubSystem(member.getConfiguration().id);
            }
        }
    }

    @Override
    protected void afterStart() throws SensorHubException {
        super.afterStart();
        startRpmRecovery();
        if (existingRPMModule instanceof RS350Sensor rs350Module) {
            var processConfig = createOccupancyProcessConfig(rs350Module);
            occupancyProducer = (IDataProducerModule<?>) registerSubmodule(processConfig);
            if (rs350Module.getCurrentState() == ModuleEvent.ModuleState.STARTED
                    && occupancyProducer instanceof Rs350OccupancyProcessModule rs350Process) {
                rs350Process.getConfiguration().systemUID = rs350Module.getUniqueIdentifier();
                occupancyProducer.init();
                OccupancyProcessStarter.startIfStranded(occupancyProducer, isStarted(),
                        autoStartDispatchComplete, threadPool, getLogger());
            }
        } else if (existingRPMModule instanceof D5Sensor d5Module) {
            var processConfig = createOccupancyProcessConfig(d5Module);
            occupancyProducer = (IDataProducerModule<?>) registerSubmodule(processConfig);
            if (d5Module.getCurrentState() == ModuleEvent.ModuleState.STARTED
                    && occupancyProducer instanceof D5OccupancyProcessModule d5Process) {
                d5Process.getConfiguration().systemUID = d5Module.getUniqueIdentifier();
                occupancyProducer.init();
                OccupancyProcessStarter.startIfStranded(occupancyProducer, isStarted(),
                        autoStartDispatchComplete, threadPool, getLogger());
            }
        } else {
            occupancyProducer = existingRPMModule;
        }
        if (occupancyWrapper != null) {
            occupancyWrapper.stop();
            occupancyWrapper = null;
        }
        if (occupancyProducer != null) {
            occupancyWrapper = new OccupancyWrapper(getParentHub(), occupancyProducer, occupancyStatusOutput);
            occupancyWrapper.setExtendedOccupancyThresholdMinutes(getExtendedOccupancyThresholdMinutes());
            occupancyWrapper.setExtendedOccupancyMonitoringEnabled(isExtendedOccupancyMonitoringEnabled());
            syncStartedMembersToOccupancyWrapper();
            //occupancyWrapper.videoNamePrefix = BASE_VIDEO_DIRECTORY + "lane" + getConfiguration().groupID + "/";
        }

        var db = getParentHub().getSystemDriverRegistry().getDatabase(getUniqueIdentifier());
        if (db == null) {
            getLogger().error("Cannot get database for lane {}", getUniqueIdentifier());
            return;
        }
        var obsStore = db.getObservationStore();
        if (obsStore == null) {
            getLogger().error("Cannot get obs store for lane {}", getUniqueIdentifier());
            return;
        }
        adjudicationControl.setObsStore(obsStore);
        laneObsStore = obsStore;

        synchronized (occupancyHelperLock) {
            attachEmlHelper();
            attachWebIdHelper();
            attachOcrHelper();
        }

        refreshWebRelayRuntime();
    }

    // The occupancy helpers bind to the occupancy producer when they are created. Call these
    // under occupancyHelperLock.

    private void attachEmlHelper() {
        if (emlAutoAdjudicationHelper != null) {
            emlAutoAdjudicationHelper.stop();
            emlAutoAdjudicationHelper = null;
        }
        if (occupancyProducer != null && laneObsStore != null) {
            emlAutoAdjudicationHelper = new EmlAutoAdjudicationHelper(this, occupancyProducer, laneObsStore);
        }
    }

    /**
     * Whether {@link EmlAutoAdjudicationHelper} should be (re-)attached once the occupancy
     * producer has initialized its UID (including RS-350 occupancy processes, whose UID is
     * assigned asynchronously during {@code doInit()} so extended-occupancy auto-adjudication
     * can bind once the process reaches {@code STARTED}).
     */
    private boolean emlReattachExpected() {
        return occupancyProducer != null
                && occupancyProducer.getUniqueIdentifier() != null
                && !occupancyProducer.getUniqueIdentifier().isBlank();
    }

    private boolean webIdExpected() {
        return existingRPMModule != null && WEBID_SENSORS.contains(existingRPMModule.getClass());
    }

    private void attachWebIdHelper() {
        if (webIdHelper != null) {
            webIdHelper.stop();
        }
        webIdHelper = webIdExpected() ? new WebIdHelper(this, occupancyProducer) : null;
    }

    private boolean ocrExpected() {
        var ocrConfig = getConfiguration().ocrConfig;
        return ocrConfig != null && ocrConfig.enabled && vehicleOcrOutput != null && occupancyProducer != null;
    }

    private void attachOcrHelper() {
        if (ocrHelper != null) {
            ocrHelper.stop();
            ocrHelper = null;
        }
        if (ocrExpected()) {
            ocrHelper = new OcrHelper(this, occupancyProducer, vehicleOcrOutput, getConfiguration().ocrConfig);
        }
    }

    /**
     * Re-attaches occupancy helpers that gave up because the occupancy producer was not running
     * when the lane started. WebIdHelper waits 5 s and OcrHelper 10 s for it to reach STARTED, and
     * both give up at once if it is in error, which is where a detector offline at boot leaves an
     * RPM. EmlAutoAdjudicationHelper does nothing without a producer UID (re-attached on portal
     * lanes only, see {@link #emlReattachExpected()}). A detector that comes up later
     * (RpmRecoverySupervisor, operator restart) therefore left the lane without WebID analysis or
     * vehicle OCR until the next node restart. Runs on the lane executor once the
     * lane's auto-start pass is over; a helper that is attached or still waiting is left alone.
     */
    private void reattachStrandedOccupancyHelpers() {
        if (!isStarted() || !autoStartDispatchComplete || laneObsStore == null)
            return;
        var pool = threadPool;
        if (pool == null || pool.isShutdown())
            return;
        try {
            pool.execute(() -> {
                synchronized (occupancyHelperLock) {
                    if (!isStarted() || occupancyProducer == null)
                        return;
                    List<String> reattached = new ArrayList<>();
                    if (emlReattachExpected()
                            && (emlAutoAdjudicationHelper == null || !emlAutoAdjudicationHelper.isAttached())) {
                        attachEmlHelper();
                        reattached.add("EML auto-adjudication");
                    }
                    if (webIdExpected() && (webIdHelper == null || !webIdHelper.isAttachedOrStarting())) {
                        attachWebIdHelper();
                        reattached.add("WebID");
                    }
                    if (ocrExpected() && (ocrHelper == null || !ocrHelper.isAttachedOrStarting())) {
                        attachOcrHelper();
                        reattached.add("vehicle OCR");
                    }
                    if (!reattached.isEmpty())
                        getLogger().info("Re-attached {} after the occupancy source of lane {} started late",
                                String.join(", ", reattached), getName());
                }
            });
        } catch (RejectedExecutionException e) {
            // The lane is stopping; its next start creates the helpers again.
        }
    }

    protected void doStop() throws SensorHubException {
        stopRpmRecovery();
        cancelLaneEventSubscription();
        shutdownThreadPool();
        if (webRelayController != null) {
            webRelayController.close();
            webRelayController = null;
        }
        synchronized (occupancyHelperLock) {
            if (emlAutoAdjudicationHelper != null) {
                emlAutoAdjudicationHelper.stop();
                emlAutoAdjudicationHelper = null;
            }
            if (ocrHelper != null) {
                ocrHelper.stop();
                ocrHelper = null;
            }
        }
        super.doStop();
        synchronized (occupancyHelperLock) {
            if (webIdHelper != null) {
                webIdHelper.stop();
            }
        }
        if (occupancyProducer != null && occupancyProducer != existingRPMModule) {
            removeSubSystem(occupancyProducer.getConfiguration().id);
        }
        if (occupancyWrapper != null) {
            occupancyWrapper.removeRpmSensor();
            occupancyWrapper = null;
        }
    }

    @Override
    public void cleanup() throws SensorHubException {
        destroyed = true;
        stopRpmRecovery();
        cancelLaneEventSubscription();
        shutdownThreadPool();
        if (webRelayController != null) {
            webRelayController.close();
            webRelayController = null;
        }
        synchronized (occupancyHelperLock) {
            if (emlAutoAdjudicationHelper != null) {
                emlAutoAdjudicationHelper.stop();
                emlAutoAdjudicationHelper = null;
            }
            if (ocrHelper != null) {
                ocrHelper.stop();
                ocrHelper = null;
            }
        }
        super.cleanup();

        // Auto delete lane data if specified
        if (getConfiguration() != null && getConfiguration().autoDelete) {
            String laneUID = getUniqueIdentifier();
            if (laneUID == null && config != null && config.uniqueID != null
                    && !config.uniqueID.isBlank() && !AUTO_ID.equals(config.uniqueID)) {
                laneUID = config.uniqueID.startsWith(URN_PREFIX)
                        ? config.uniqueID
                        : createLaneUID(config.uniqueID);
            }
            if (laneUID != null && hasParentHub() && getParentHub().getSystemDriverRegistry() != null) {
                IObsSystemDatabase db = getParentHub().getSystemDriverRegistry().getDatabase(laneUID);
                if (db != null) {
                    // Remove lane if nothing else
                    List<String> removalList = new ArrayList<>(List.of(laneUID));
                    // Remove lane (and process) from database
                    deleteSystemsFromDatabase(removalList);
                }
            }
        }

    }

    private void ensureLaneEventSubscription() {
        if (!hasParentHub() || getParentHub().getEventBus() == null) {
            return;
        }
        final long generation;
        synchronized (subscriptionLock) {
            if (subscription != null) {
                return;
            }
            generation = ++subscriptionGeneration;
        }

        var future = getParentHub().getEventBus().newSubscription()
            // TODO: osh-core needs to use EventUtils for module topic IDs
            .withTopicID(EventUtils.getSystemRegistryTopicID(), ModuleRegistry.EVENT_GROUP_ID)
            .subscribe(this::handleLaneEvent)
            .thenAccept(newSubscription -> {
                synchronized (subscriptionLock) {
                    if (generation != subscriptionGeneration) {
                        newSubscription.cancel();
                        return;
                    }

                    subscription = newSubscription;
                    newSubscription.request(Long.MAX_VALUE);
                    getLogger().info("Started module subscription to {}", getLocalID());
                }
            });

        try {
            future.toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            getLogger().debug("Lane event subscription completing asynchronously for {}: {}",
                    getLocalID(), e.getMessage());
        }
    }

    private void syncStartedMembersToOccupancyWrapper() {
        OccupancyWrapper wrapper = this.occupancyWrapper;
        if (wrapper == null) {
            return;
        }
        for (var member : getMembers().values()) {
            if (member instanceof FFMPEGSensorBase<?> cam
                    && cam.getCurrentState() == ModuleEvent.ModuleState.STARTED) {
                wrapper.addFFmpegSensor(cam);
            }
        }
        if (occupancyProducer != null
                && occupancyProducer.getCurrentState() == ModuleEvent.ModuleState.STARTED) {
            wrapper.start();
        }
    }

    private void cancelLaneEventSubscription() {
        synchronized (subscriptionLock) {
            subscriptionGeneration++;
            if (subscription != null) {
                subscription.cancel();
                subscription = null;
            }
        }
    }

    private synchronized void startRpmRecovery() {
        stopRpmRecovery();
        if (destroyed) {
            return;
        }
        // RpmRecoverySupervisor.needsRecovery also skips push drivers (a phone that goes quiet
        // is offline, not failed), so a phone lane's RPM is never restarted by it
        rpmRecovery = new RpmRecoverySupervisor(() -> existingRPMModule,
                () -> !destroyed && getCurrentState() == ModuleEvent.ModuleState.STARTED, getLogger());
        rpmRecovery.start(getName());
    }

    private synchronized void stopRpmRecovery() {
        if (rpmRecovery != null) {
            rpmRecovery.close();
            rpmRecovery = null;
        }
    }

    private synchronized void ensureThreadPool() {
        if (threadPool == null || threadPool.isShutdown()) {
            threadPool = Executors.newSingleThreadExecutor();
        }
    }

    private synchronized void shutdownThreadPool() {
        if (threadPool != null) {
            threadPool.shutdownNow();
            threadPool = null;
        }
    }

    private String createLaneUID(String suffix) {
        return LANE_SYSTEM_PREFIX + suffix;
    }

    private synchronized void deleteSystemsFromDatabase(List<String> systemUIDs) {
        // Delete the system data. Use for-loop in case of different databases
        for (String sysUID : systemUIDs) {
            IObsSystemDatabase obsDatabase = getParentHub().getSystemDriverRegistry().getDatabase(sysUID);
            if (obsDatabase == null)
                return;

            var sysFilter = new SystemFilter.Builder()
                    .withUniqueIDs(sysUID)
                    .includeMembers(true)
                    .build();
            var dsFilter = new DataStreamFilter.Builder()
                    .withSystems(sysFilter)
                    .build();

            java.util.Set<org.sensorhub.api.common.BigId> dsIds;
            try (var keys = obsDatabase.getDataStreamStore().selectKeys(dsFilter)) {
                dsIds = keys
                        .map(org.sensorhub.api.resource.ResourceKey::getInternalID)
                        .collect(java.util.stream.Collectors.toSet());
            }

            // Delete old observations first (by explicit datastream IDs when resolved so no
            // orphaned rows survive datastream removal and trigger null-schema reads)
            if (!dsIds.isEmpty()) {
                obsDatabase.getObservationStore().removeEntries(new ObsFilter.Builder()
                        .withDataStreams(dsIds)
                        .build());
            } else {
                obsDatabase.getObservationStore().removeEntries(new ObsFilter.Builder()
                        .withDataStreams()
                        .withSystems(sysFilter)
                        .done()
                        .build());
            }
            // Delete old data streams
            obsDatabase.getDataStreamStore().removeEntries(dsFilter);

            // Delete old systems
            obsDatabase.getSystemDescStore().removeEntries(sysFilter);
        }
    }

    private AbstractModule<?> registerSubmodule(ModuleConfig config) throws SensorHubException {
        var newMember = new SensorSystemConfig.SystemMember();
        newMember.config = config;
        var newSubmodule = (AbstractModule<?>) addSubsystem(newMember);

        // Wait for loaded module, then notify listeners of config changed. QOL for admin UI
        threadPool.execute(() -> {
            try {
                newSubmodule.waitForState(ModuleEvent.ModuleState.LOADED, 10000);
            } catch (SensorHubException e) {
                throw new RuntimeException(e);
            }
            eventHandler.publish(new ModuleEvent(this, ModuleEvent.Type.CONFIG_CHANGED));
        });

        return newSubmodule;
    }

    private void handleLaneEvent(Event e) {
        // TODO: Handle events for video drivers, RPM drivers, and process module
        // TODO: If lane is not saved to config, then delete database data and process?
        if (e instanceof SystemRemovedEvent event) {
            // Signifies that a subsystem was removed from the lane
            if (event.getParentGroupUID() != null && event.getParentGroupUID().equals(getUniqueIdentifier())) {

                // If RPM is removed, nullify local object
                if (event.getSystemUID().contains(RAPISCAN_URI)
                        || event.getSystemUID().contains(ASPECT_URI)
                        || event.getSystemUID().contains(RS350_URI)
                        || event.getSystemUID().contains(D5_URI)
                        || event.getSystemUID().contains(PHONE_URI)) {
                    if (occupancyWrapper != null)
                        occupancyWrapper.removeRpmSensor();
                    existingRPMModule = null;
                    occupancyProducer = null;
                }
            }

        }

        else if (e instanceof ModuleEvent event) {
            // Module STATE_CHANGED events
            if (event.getType() == ModuleEvent.Type.STATE_CHANGED) {

                if (event.getModule() == occupancyProducer) {
                    if (event.getNewState() == ModuleEvent.ModuleState.STARTED) {
                        if (occupancyWrapper != null)
                            occupancyWrapper.start();
                        refreshWebRelayRuntime();
                        reattachStrandedOccupancyHelpers();
                    } else if (event.getNewState() == ModuleEvent.ModuleState.STOPPING) {
                        if (occupancyWrapper != null)
                            occupancyWrapper.stop();
                    }
                }

                else if (event.getModule() instanceof FFMPEGSensor ffmpegDriver && getMembers().containsValue(ffmpegDriver)) {
                    var state = event.getNewState();
                    if (state == ModuleEvent.ModuleState.LOADED) {
                        if(!ffmpegConfigs.containsKey(ffmpegDriver.getLocalID()))
                            ffmpegConfigs.put(ffmpegDriver.getLocalID(), ffmpegDriver.getConfiguration());
                    }

                    if (state == ModuleEvent.ModuleState.STARTED) {
                        if (occupancyWrapper != null)
                            occupancyWrapper.addFFmpegSensor(ffmpegDriver);
                    } else {
                        if (occupancyWrapper != null)
                            occupancyWrapper.removeFFmpegSensor(ffmpegDriver);
                    }
                }

                else if ((event.getModule() instanceof RapiscanSensor
                        || event.getModule() instanceof AspectSensor
                        || event.getModule() instanceof RS350Sensor
                        || event.getModule() instanceof D5Sensor
                        || event.getModule() instanceof PhonePushSensor)
                && getMembers().containsValue(event.getModule())) {
                    var state = event.getNewState();

                    if (state == ModuleEvent.ModuleState.STARTED) {
                        if (occupancyProducer != existingRPMModule && occupancyProducer != null) {
                            try {
                                if (occupancyProducer instanceof Rs350OccupancyProcessModule rs350Process) {
                                    rs350Process.getConfiguration().systemUID = existingRPMModule.getUniqueIdentifier();
                                } else if (occupancyProducer instanceof D5OccupancyProcessModule d5Process) {
                                    d5Process.getConfiguration().systemUID = existingRPMModule.getUniqueIdentifier();
                                }
                                occupancyProducer.init();
                            } catch (SensorHubException ex) {
                                throw new RuntimeException(ex);
                            }
                            OccupancyProcessStarter.startIfStranded(occupancyProducer, isStarted(),
                                    autoStartDispatchComplete, threadPool, getLogger());
                        }
                        if (occupancyWrapper != null && occupancyProducer != null)
                            occupancyWrapper.setRpmSensor((IDataProducerModule<?>) occupancyProducer);
                    } else {
                        if (occupancyWrapper != null)
                            occupancyWrapper.removeRpmSensor();
                    }
                }
            }

            else if (event.getType().equals(ModuleEvent.Type.CONFIG_CHANGED)) {
                if (Objects.equals(event.getModule(), this)) {
                    int thresholdMinutes = getExtendedOccupancyThresholdMinutes();
                    if (occupancyStatusOutput != null) {
                        occupancyStatusOutput.setExtendedOccupancyThresholdMinutes(thresholdMinutes);
                    }
                    if (occupancyWrapper != null) {
                        occupancyWrapper.setExtendedOccupancyThresholdMinutes(thresholdMinutes);
                    }
                    refreshWebRelayRuntime();
                    updateSensorDescription();
                    if (isStarted() && !syncingEndpoints.get() && threadPool != null && !threadPool.isShutdown()) {
                        threadPool.execute(() -> {
                            try {
                                reconcileLaneEndpoints();
                            } catch (SensorHubException ex) {
                                getLogger().error("Failed to synchronize lane endpoints after configuration change", ex);
                            }
                        });
                    }
                }

                // Child FFmpeg camera config changed in Admin UI or API -> sync back to LaneOptionsConfig
                if (event.getModule() instanceof FFMPEGSensor ffmpegDriver) {
                    if (ffmpegDriver.getParentSystem() == null || !ffmpegDriver.getParentSystem().equals(this))
                        return;

                    var newConfig = ffmpegDriver.getConfiguration();
                    ffmpegConfigs.put(ffmpegDriver.getLocalID(), newConfig);
                    syncSubsystemConfigReference(ffmpegDriver);

                    if (!syncingEndpoints.get()) {
                        syncChildCameraToLaneOptions(ffmpegDriver, newConfig);
                    }
                }

                // Child RPM config changed in Admin UI or API -> sync back to LaneOptionsConfig
                if ((event.getModule() instanceof RapiscanSensor
                        || event.getModule() instanceof AspectSensor
                        || event.getModule() instanceof RS350Sensor
                        || event.getModule() instanceof D5Sensor
                        || event.getModule() instanceof PhonePushSensor)
                        && getMembers().containsValue(event.getModule())) {
                    var rpmModule = (AbstractSensorModule<?>) event.getModule();
                    syncSubsystemConfigReference(rpmModule);
                    if (!syncingEndpoints.get()) {
                        syncChildRpmToLaneOptions(rpmModule);
                    }
                }
            }

            else if (event.getType().equals(ModuleEvent.Type.ERROR)) {
                // If lane fails to load, then perform some magic
                if (Objects.equals(event.getModule(), this)) {
                    // Check for SensorException
                    if (event.getError() != null && event.getError() instanceof SensorHubException hubException
                    && hubException.getCause() instanceof SensorException sensorException) {
                        // Check for driver failed to register error
                        if (sensorException.getCause() instanceof NullPointerException) {
                            // Find prev UID and delete from database
                            IObsSystemDatabase database = null;
                            if (getUniqueIdentifier() != null)
                                database = getParentHub().getSystemDriverRegistry().getDatabase(getUniqueIdentifier());
                            long systemAndMembers = 0;
                            if (database != null) {
                                try (var systemStream = database.getSystemDescStore().select(
                                        new SystemFilter.Builder().withUniqueIDs(getUniqueIdentifier()).includeMembers(true).build())) {
                                    systemAndMembers = systemStream.count();
                                }
                            }
                            // Only delete from database if lane doesn't have children
                            if (systemAndMembers == 1) {
                                var transactionHandler = new SystemDatabaseTransactionHandler(getParentHub().getEventBus(), database);
                                try {
                                    transactionHandler.getSystemHandler(getUniqueIdentifier()).delete(true);
                                } catch (DataStoreException ex) {
                                    getLogger().error("Failed to remove system from database: {}", ex.getMessage());
                                }
                            }
                        }

                        // Check for illegal state (command receiver already connected, etc.)
                        if (sensorException.getCause() instanceof IllegalStateException) {
                            // TODO: Add fix. Current fix is restarting OSH
                        }

                    }
                }
            }

        }
    }

    // If an RPM doesn't produce occupancies, we want to connect it to the process that
    // converts its outputs to an Occupancy.
    private ModuleConfig createOccupancyProcessConfig(AbstractSensorModule<?> parentRpm) {
        ModuleConfig config = null;

        if (parentRpm instanceof RS350Sensor) {
            var rs350Config = new Rs350OccupancyProcessConfig();
            rs350Config.serialNumber = getConfiguration().uniqueID;
            rs350Config.moduleClass = Rs350OccupancyProcessModule.class.getCanonicalName();
            rs350Config.name = getConfiguration().name + " - Occupancy";
            rs350Config.autoStart = true;
            config = rs350Config;
        } else if (parentRpm instanceof D5Sensor) {
            var d5Config = new D5OccupancyProcessConfig();
            d5Config.serialNumber = getConfiguration().uniqueID;
            d5Config.moduleClass = D5OccupancyProcessModule.class.getCanonicalName();
            d5Config.name = getConfiguration().name + " - Occupancy";
            d5Config.autoStart = true;
            config = d5Config;
        }
        return config;
    }

    private SensorConfig createRPMConfig(RPMConfig rpmConfig) {
        Asserts.checkNotNull(rpmConfig.remoteHost);

        SensorConfig config = null;

        if(rpmConfig instanceof AspectRPMConfig aspectRPMConfig){
            AspectConfig aspectConfig = new AspectConfig();
            aspectConfig.serialNumber = getConfiguration().uniqueID;
            aspectConfig.moduleClass = AspectSensor.class.getCanonicalName();

            // Setup communication config
            var comm = aspectConfig.commSettings = new ModbusTCPCommProviderConfig();
            comm.protocol.remoteHost = aspectRPMConfig.remoteHost;
            comm.protocol.remotePort = aspectRPMConfig.remotePort;

            comm.protocol.addressRange.from = aspectRPMConfig.addressRange.from;
            comm.protocol.addressRange.to = aspectRPMConfig.addressRange.to;
            // Update connection timeout to be 5 seconds instead of 3 seconds by default
            comm.connection.connectTimeout = 5000;
            comm.connection.reconnectAttempts = 10;
            comm.moduleClass = ModbusTCPCommProvider.class.getCanonicalName();
            config = aspectConfig;
        } else if(rpmConfig instanceof RapiscanRPMConfig rapiscanRPMConfig){
            RapiscanConfig rapiscanConfig = new RapiscanConfig();
            rapiscanConfig.serialNumber = getConfiguration().uniqueID;
            rapiscanConfig.moduleClass = RapiscanSensor.class.getCanonicalName();

            // add eml for rapiscan
            if (rapiscanRPMConfig.emlConfig != null) {
                var eml = rapiscanConfig.emlConfig = new EMLConfig();
                eml.emlEnabled = rapiscanRPMConfig.emlConfig.emlEnabled;
                eml.isCollimated = rapiscanRPMConfig.emlConfig.isCollimated;
                eml.laneWidth = rapiscanRPMConfig.emlConfig.laneWidth;
            }

            // Setup communication config
            var comm = rapiscanConfig.commSettings = new TCPCommProviderConfig();
            comm.protocol.remoteHost = rapiscanRPMConfig.remoteHost;
            comm.protocol.remotePort = rapiscanRPMConfig.remotePort;
            // Update connection timeout to be 5 seconds instead of 3 seconds by default
            comm.connection.connectTimeout = 5000;
            comm.connection.reconnectAttempts = 10;

            config = rapiscanConfig;
        } else if (rpmConfig instanceof RS350RPMConfig rS350RPMConfig){
            RS350Config rs350Config = new RS350Config();
            rs350Config.serialNumber = getConfiguration().uniqueID;
            rs350Config.moduleClass = RS350Sensor.class.getCanonicalName();

            var comm = rs350Config.commSettings = new TCPCommProviderConfig();

            comm.protocol.remoteHost = rS350RPMConfig.remoteHost;
            comm.protocol.remotePort = rS350RPMConfig.remotePort;
            comm.connection.connectTimeout = 5000;
            comm.connection.reconnectAttempts = 10;

            config = rs350Config;
        } else{
            reportError("RPM Config specified is invalid, config must be of type AspectRPMConfig, RapiscanRPMConfig or RS350RPMConfig", new IllegalArgumentException());
        }

        config.name = getConfiguration().name + " - RPM";
        config.autoStart = true;

        return config;
    }
    
    private FFMPEGConfig createFFmpegConfig(FFMpegConfig ffmpegConfig, int videoIndex) {
        return LaneEndpointSync.createInitialFFmpegChildConfig(getConfiguration(), ffmpegConfig, videoIndex);
    }

    static String normalizeStreamPath(String path, String fallbackPath) {
        String candidate = (path == null || path.isBlank()) ? fallbackPath : path.trim();
        if (candidate == null || candidate.isEmpty()) {
            return "/";
        }
        int index = 0;
        while (index < candidate.length() && candidate.charAt(index) == '/') {
            index++;
        }
        return "/" + candidate.substring(index);
    }

    private void reconcileLaneEndpoints() throws SensorHubException {
        if (getConfiguration() == null) {
            return;
        }
        if (getConfiguration().laneOptionsConfig == null) {
            getConfiguration().laneOptionsConfig = new LaneOptionsConfig();
        }
        boolean configDirty = false;
        syncingEndpoints.set(true);
        try {
            var opts = getConfiguration().laneOptionsConfig;
            if (getConfiguration() instanceof com.botts.impl.system.lane.mobile.config.MobileDetectorConfig mobileCfg) {
                if (mobileCfg.detectorConfig != null) {
                    opts.rpmConfig = mobileCfg.detectorConfig;
                }
                opts.ffmpegConfig = new ArrayList<>();
            }

            // 1. Reconcile RPM configuration bidirectionally
            SensorConfig existingRpmCfg = existingRPMModule != null
                    ? (SensorConfig) existingRPMModule.getConfiguration()
                    : null;
            var rpmResult = LaneEndpointSync.reconcileRpm(getConfiguration(), opts.rpmConfig, existingRpmCfg);
            configDirty |= rpmResult.metadataUpdated();
            if (rpmResult.action() == LaneEndpointSync.SyncAction.REGISTER_NEW_CHILD) {
                existingRPMModule = (AbstractSensorModule<?>) registerSubmodule(rpmResult.childConfig());
                if (existingRPMModule instanceof RapiscanSensor || existingRPMModule instanceof AspectSensor
                        || existingRPMModule instanceof PhonePushSensor) {
                    occupancyProducer = (IDataProducerModule<?>) existingRPMModule;
                }
                configDirty = true;
            } else if (rpmResult.action() == LaneEndpointSync.SyncAction.UPDATE_CHILD && existingRPMModule != null) {
                SensorConfig updatedChild = rpmResult.childConfig();
                updatedChild.id = existingRPMModule.getLocalID();
                if (!existingRPMModule.getClass().getCanonicalName().equals(updatedChild.moduleClass)) {
                    removeSubSystem(existingRPMModule.getLocalID());
                    existingRPMModule = (AbstractSensorModule<?>) registerSubmodule(updatedChild);
                } else {
                    @SuppressWarnings({"unchecked", "rawtypes"})
                    AbstractSensorModule rawRpm = existingRPMModule;
                    rawRpm.updateConfig(updatedChild);
                    syncSubsystemConfigReference(existingRPMModule);
                }
                if (existingRPMModule instanceof RapiscanSensor || existingRPMModule instanceof AspectSensor
                        || existingRPMModule instanceof PhonePushSensor) {
                    occupancyProducer = (IDataProducerModule<?>) existingRPMModule;
                }
                configDirty = true;
            } else if (rpmResult.action() == LaneEndpointSync.SyncAction.UPDATE_PARENT) {
                opts.rpmConfig = rpmResult.simpleConfig();
                if (getConfiguration() instanceof com.botts.impl.system.lane.mobile.config.MobileDetectorConfig mobileCfg) {
                    mobileCfg.detectorConfig = opts.rpmConfig;
                }
                configDirty = true;
            }

            // 2. Backfill any orphan child FFMPEGSensors into LaneOptionsConfig.ffmpegConfig
            if (opts.ffmpegConfig == null) {
                opts.ffmpegConfig = new ArrayList<>();
            }
            for (var member : getMembers().values()) {
                if (member instanceof FFMPEGSensor camSensor) {
                    int camIdx = LaneEndpointSync.parseCameraIndexFromSerial(camSensor.getConfiguration().serialNumber);
                    if (camIdx >= opts.ffmpegConfig.size() && camIdx >= 0) {
                        while (opts.ffmpegConfig.size() <= camIdx) {
                            opts.ffmpegConfig.add(null);
                        }
                        opts.ffmpegConfig.set(
                                camIdx,
                                LaneEndpointSync.applyChildToSimpleCameraConfig(camSensor.getConfiguration(), null));
                        configDirty = true;
                    }
                }
            }

            // 3. Reconcile every camera slot bidirectionally
            for (int i = 0; i < opts.ffmpegConfig.size(); i++) {
                FFMpegConfig simpleCam = opts.ffmpegConfig.get(i);
                if (simpleCam == null) {
                    continue;
                }
                FFMPEGSensor existingCam = findFFmpegMemberForIndex(i);
                var camResult = LaneEndpointSync.reconcileCamera(
                        getConfiguration(),
                        i,
                        simpleCam,
                        existingCam != null ? existingCam.getConfiguration() : null);
                configDirty |= camResult.metadataUpdated();

                if (camResult.action() == LaneEndpointSync.SyncAction.REGISTER_NEW_CHILD) {
                    var createdCam = (FFMPEGSensor) registerSubmodule(camResult.childConfig());
                    ffmpegConfigs.put(createdCam.getLocalID(), createdCam.getConfiguration());
                    configDirty = true;
                } else if (camResult.action() == LaneEndpointSync.SyncAction.UPDATE_CHILD && existingCam != null) {
                    FFMPEGConfig updatedChild = camResult.childConfig();
                    updatedChild.id = existingCam.getLocalID();
                    existingCam.updateConfig(updatedChild);
                    syncSubsystemConfigReference(existingCam);
                    ffmpegConfigs.put(existingCam.getLocalID(), existingCam.getConfiguration());
                    configDirty = true;
                } else if (camResult.action() == LaneEndpointSync.SyncAction.UPDATE_PARENT) {
                    opts.ffmpegConfig.set(i, camResult.simpleConfig());
                    configDirty = true;
                }
            }
        } finally {
            syncingEndpoints.set(false);
        }

        if (configDirty) {
            persistLaneConfigurationSafely();
        }
    }

    private void syncChildCameraToLaneOptions(FFMPEGSensor ffmpegDriver, FFMPEGConfig childConfig) {
        if (getConfiguration() == null || childConfig == null) {
            return;
        }
        syncingEndpoints.set(true);
        try {
            if (getConfiguration().laneOptionsConfig == null) {
                getConfiguration().laneOptionsConfig = new LaneOptionsConfig();
            }
            if (getConfiguration().laneOptionsConfig.ffmpegConfig == null) {
                getConfiguration().laneOptionsConfig.ffmpegConfig = new ArrayList<>();
            }
            var camList = getConfiguration().laneOptionsConfig.ffmpegConfig;
            int idx = LaneEndpointSync.parseCameraIndexFromSerial(childConfig.serialNumber);
            if (idx < 0) {
                idx = findMemberCameraOrdinal(ffmpegDriver);
            }
            if (idx < 0) {
                idx = 0;
            }
            while (camList.size() <= idx) {
                camList.add(null);
            }
            FFMpegConfig updatedSimple = LaneEndpointSync.applyChildToSimpleCameraConfig(childConfig, camList.get(idx));
            camList.set(idx, updatedSimple);
            persistLaneConfigurationSafely();
        } finally {
            syncingEndpoints.set(false);
        }
    }

    private void syncChildRpmToLaneOptions(AbstractSensorModule<?> rpmModule) {
        if (getConfiguration() == null || rpmModule == null) {
            return;
        }
        syncingEndpoints.set(true);
        try {
            if (getConfiguration().laneOptionsConfig == null) {
                getConfiguration().laneOptionsConfig = new LaneOptionsConfig();
            }
            var existingSimple = getConfiguration().laneOptionsConfig.rpmConfig;
            getConfiguration().laneOptionsConfig.rpmConfig = LaneEndpointSync.extractSimpleRpmConfig(
                    (SensorConfig) rpmModule.getConfiguration(),
                    existingSimple);
            if (getConfiguration() instanceof com.botts.impl.system.lane.mobile.config.MobileDetectorConfig mobileCfg) {
                mobileCfg.detectorConfig = getConfiguration().laneOptionsConfig.rpmConfig;
            }
            persistLaneConfigurationSafely();
        } finally {
            syncingEndpoints.set(false);
        }
    }

    private FFMPEGSensor findFFmpegMemberForIndex(int videoIndex) {
        String expectedSerial = LaneEndpointSync.cameraSerialNumber(getConfiguration().uniqueID, videoIndex);
        String rawExpectedSerial = "lane:" + getConfiguration().uniqueID + ":" + videoIndex;
        for (var member : getMembers().values()) {
            if (member instanceof FFMPEGSensor cam && cam.getConfiguration() != null) {
                String serial = cam.getConfiguration().serialNumber;
                if (Objects.equals(serial, expectedSerial) || Objects.equals(serial, rawExpectedSerial)) {
                    return cam;
                }
            }
        }
        return null;
    }

    private int findMemberCameraOrdinal(FFMPEGSensor target) {
        int ordinal = 0;
        for (var member : getMembers().values()) {
            if (member instanceof FFMPEGSensor cam) {
                if (cam == target || Objects.equals(cam.getLocalID(), target.getLocalID())) {
                    return ordinal;
                }
                ordinal++;
            }
        }
        return -1;
    }

    private void syncSubsystemConfigReference(AbstractModule<?> childModule) {
        if (getConfiguration() == null || getConfiguration().subsystems == null || childModule == null) {
            return;
        }
        String localId = childModule.getLocalID();
        for (var sub : getConfiguration().subsystems) {
            if (sub != null && sub.config != null && Objects.equals(sub.config.id, localId)) {
                sub.config = childModule.getConfiguration();
                return;
            }
        }
    }

    private void persistLaneConfigurationSafely() {
        try {
            if (getParentHub() == null || getConfiguration() == null || getConfiguration().id == null) {
                return;
            }
            var registry = getParentHub().getModuleRegistry();
            if (registry != null && registry.getLoadedModuleById(getConfiguration().id) != null) {
                registry.saveConfiguration(getConfiguration());
            }
        } catch (Exception e) {
            getLogger().debug("Skipping immediate config repository commit for lane {}: {}",
                    getLocalID(), e.getMessage());
        }
    }

    public AdjudicationControl getAdjudicationControl() {
        return adjudicationControl;
    }

    @Override
    public LaneConfig getConfiguration() {
        return (LaneConfig) this.config;
    }
}
