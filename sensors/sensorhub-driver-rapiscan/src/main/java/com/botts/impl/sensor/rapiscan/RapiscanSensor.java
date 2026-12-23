/***************************** BEGIN LICENSE BLOCK ***************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 Copyright (C) 2020-2021 Botts Innovative Research, Inc. All Rights Reserved.

 ******************************* END LICENSE BLOCK ***************************/
package com.botts.impl.sensor.rapiscan;

import com.botts.impl.sensor.rapiscan.control.ManualTamperControl;
import com.botts.impl.sensor.rapiscan.eml.EMLService;
import com.botts.impl.sensor.rapiscan.eml.outputs.EMLAnalysisOutput;
import com.botts.impl.sensor.rapiscan.eml.outputs.EMLContextualOutput;
import com.botts.impl.sensor.rapiscan.eml.outputs.EMLScanContextualOutput;
import com.botts.impl.sensor.rapiscan.output.*;
import org.sensorhub.api.comm.ICommProvider;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.event.IEventListener;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.impl.comm.RobustIPConnection;
import org.sensorhub.impl.comm.RobustIPConnectionConfig;
import org.sensorhub.impl.comm.TCPCommProviderConfig;
import org.sensorhub.impl.module.RobustConnection;
import org.sensorhub.impl.module.RobustConnectionConfig;
import org.sensorhub.impl.sensor.AbstractSensorModule;
import org.sensorhub.impl.utils.rad.dailyfile.DailyFileJournalConnection;
import org.sensorhub.impl.utils.rad.eml.PendingEmlAutoAdjudicationRegistry;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Sensor driver for the ... providing sensor description, output registration,
 * initialization and shutdown of driver and outputs.
 *
 * @author Drew Botts
 * @since Oct 16, 2023
 */
public class RapiscanSensor extends AbstractSensorModule<RapiscanConfig> {

    private static final Logger logger = LoggerFactory.getLogger(RapiscanSensor.class);
    private static final long RECONNECT_CONFIRMATION_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final long NO_RECONNECT_TIMEOUT = Long.MIN_VALUE;

    // Utilities
    private volatile MessageHandler messageHandler;
    private volatile EMLService emlService;
    private DailyFileJournalConnection dailyFileJournal;

    // Connection
    private ICommProvider<?> commProviderModule;

    // Outputs
    private GammaOutput gammaOutput;
    private NeutronOutput neutronOutput;
    private OccupancyOutput<RapiscanSensor> occupancyOutput;
    private LocationOutput locationOutput;
    private TamperOutput tamperOutput;
    private SpeedOutput speedOutput;
    private SetupGammaOutput setupGammaOutput;
    private SetupNeutronOutput setupNeutronOutput;
    private GammaThresholdOutput gammaThresholdOutput;
    private DailyFileOutput dailyFileOutput;
    private ConnectionStatusOutput connectionStatusOutput;

    // Controls
    private ManualTamperControl manualTamperControl;

    private volatile EMLAnalysisOutput emlAnalysisOutput;
    private volatile EMLScanContextualOutput emlScanContextualOutput;
    private volatile EMLContextualOutput emlContextualOutput;

    private ScheduledFuture<?> heartbeatFuture;
    RobustConnection connection;
    private volatile RobustConnectionConfig activeConnectionConfig;
    private volatile boolean isRunning;
    private final AtomicBoolean reconnectPending = new AtomicBoolean();
    private final AtomicBoolean setupGammaSynced = new AtomicBoolean(false);
    private final AtomicBoolean setupNeutronSynced = new AtomicBoolean(false);
    private long reconnectTimeoutObservedAtNanos = NO_RECONNECT_TIMEOUT;
//    private Thread tcpConnectionThread;
    //private static final Object heartbeatLock = new Object();

    @Override
    public void doInit() throws SensorHubException {
        super.doInit();

        setupGammaSynced.set(false);
        setupNeutronSynced.set(false);
        if (config != null) {
            if (config.setupGammaConfig == null) {
                config.setupGammaConfig = new SetupGammaConfig();
            }
            if (config.setupNeutronConfig == null) {
                config.setupNeutronConfig = new SetupNeutronConfig();
            }
        }

        RepetitiveWarningFilter.install();

        // Generate identifiers before attempting network connection so offline RPMs
        // still expose a valid system member UID during LaneSystem registration and stop.
        generateUniqueID("urn:osh:sensor:rapiscan:", config != null ? config.serialNumber : null);
        generateXmlID("RAPISCAN_", config != null ? config.serialNumber : null);

        RapiscanThreadPoolManager.getInstance().registerSensor();

        tryConnection();

        // Add outputs
        createOutputs();

        // Add controls
        createControls();

        // Register GammaThresholdOutput as a listener to SetupGammaOutput
        setupGammaOutput.registerListener(gammaThresholdOutput);

        // EML integration
        if(config.emlConfig.emlEnabled){
            createEMLOutputs();
            emlService = new EMLService(this);

            // Register EMLService as a listener to SetupGammaOutput
            setupGammaOutput.registerListener(emlService);
        }
    }


    static TCPCommProviderConfig singleAttemptCommConfig(TCPCommProviderConfig source) {
        TCPCommProviderConfig copy = new TCPCommProviderConfig();
        copy.id = source.id;
        copy.name = source.name;
        copy.description = source.description;
        if (source.moduleClass != null && !source.moduleClass.isBlank()) {
            copy.moduleClass = source.moduleClass;
        }
        copy.autoStart = source.autoStart;
        copy.protocol = source.protocol;
        copy.connection = new RobustIPConnectionConfig();
        if (source.connection != null) {
            copy.connection.connectTimeout = source.connection.connectTimeout;
            copy.connection.reconnectPeriod = source.connection.reconnectPeriod;
            copy.connection.checkReachability = source.connection.checkReachability;
        }
        copy.connection.reconnectAttempts = 1;
        return copy;
    }

    static RobustIPConnectionConfig initialFailFastConnectionConfig(RobustIPConnectionConfig source) {
        RobustIPConnectionConfig failFast = new RobustIPConnectionConfig();
        if (source != null) {
            failFast.connectTimeout = source.connectTimeout;
            failFast.reconnectPeriod = source.reconnectPeriod;
            failFast.checkReachability = source.checkReachability;
        }
        failFast.reconnectAttempts = 0;
        return failFast;
    }

    RobustConnectionConfig getActiveConnectionConfig() {
        return activeConnectionConfig;
    }

    public void tryConnection() throws SensorHubException {
        logger.debug("Attempting to connect to RPM...");

        if (config.commSettings == null) throw new SensorHubException("No communication settings specified");

        RobustIPConnectionConfig runtimeConnectionCfg = config.commSettings.connection;
        RobustIPConnectionConfig initialConnectionCfg = initialFailFastConnectionConfig(runtimeConnectionCfg);
        activeConnectionConfig = initialConnectionCfg;

        connection = new RobustIPConnection(this, initialConnectionCfg, "Radiation Portal Monitor - Rapiscan") {

            @Override
            public boolean tryConnect() throws IOException {
                ICommProvider<?> candidate = null;
                AtomicReference<Throwable> startError = new AtomicReference<>();
                IEventListener errorCapture = evt -> {
                    if (evt instanceof ModuleEvent me && me.getType() == ModuleEvent.Type.ERROR && me.getError() != null) {
                        startError.compareAndSet(null, me.getError());
                    }
                };
                try {
                    var moduleReg = getParentHub().getModuleRegistry();

                    candidate = (ICommProvider<?>) moduleReg.loadSubModule(
                            singleAttemptCommConfig(config.commSettings), true);
                    candidate.registerListener(errorCapture);
                    try {
                        candidate.start();
                    } finally {
                        candidate.unregisterListener(errorCapture);
                    }

                    if (!candidate.isStarted()) {
                        Throwable cause = startError.get();
                        if (cause == null) {
                            cause = candidate.getCurrentError();
                        }
                        throw cause != null
                                ? new SensorHubException("Comm Provider failed to start. Check communication settings.", cause)
                                : new SensorHubException("Comm Provider failed to start. Check communication settings.");
                    }

                    commProviderModule = candidate;
                    return true;

                } catch (Exception e) {
                    if (candidate != null) {
                        try {
                            if (candidate.isStarted()) {
                                candidate.stop();
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    reportError("Cannot connect to Rapiscan Radiation Portal Monitor", e, true);
                    return false;
                }
            }
        };
        connection.waitForConnection();
        if (runtimeConnectionCfg != null) {
            connection.updateConfig(runtimeConnectionCfg);
            activeConnectionConfig = runtimeConnectionCfg;
        }
    }


    public synchronized void initMsgHandler() throws SensorHubException, IOException{
        MessageHandler previous = messageHandler;
        if (previous != null) {
            messageHandler = null;
            previous.requestStop();
            previous.awaitStop();
        }

        // Connect to input stream
        InputStream msgIn = new BufferedInputStream(commProviderModule.getInputStream());
        messageHandler = new MessageHandler(msgIn, this);
    }

    private void connectDailyFileJournal() throws SensorHubException {
        if (dailyFileJournal != null)
            return;
        // Lightweight lifecycle tests and specialized embedders may start a sensor before a
        // persisted module configuration is attached. Preserve that established start contract;
        // normal configured modules still use the fail-closed journal policy below.
        if (config == null) {
            getLogger().debug("Skipping daily-file journal binding because no sensor configuration is attached");
            return;
        }
        String laneId = getParentSystemUID();
        if (laneId == null || laneId.isBlank())
            laneId = "urn:oscar:lane:" + config.laneID;
        dailyFileJournal = DailyFileJournalConnection.connect(getParentHub(), laneId,
                config.dailyFileJournal, getLogger());
    }

    public void createEMLOutputs(){
        emlContextualOutput = new EMLContextualOutput(this);
        addOutput(emlContextualOutput, false);
        emlContextualOutput.init();

        emlScanContextualOutput = new EMLScanContextualOutput(this);
        addOutput(emlScanContextualOutput, false);
        emlScanContextualOutput.init();

        emlAnalysisOutput = new EMLAnalysisOutput(this);
        addOutput(emlAnalysisOutput, false);
        emlAnalysisOutput.init();
    }

    public void createOutputs(){
        gammaOutput = new GammaOutput(this);
        addOutput(gammaOutput, false);
        gammaOutput.init();

        neutronOutput = new NeutronOutput(this);
        addOutput(neutronOutput, false);
        neutronOutput.init();

        occupancyOutput = new OccupancyOutput<>(this);
        addOutput(occupancyOutput, false);

        locationOutput = new LocationOutput(this);
        locationOutput.init();

        tamperOutput = new TamperOutput(this);
        addOutput(tamperOutput, false);
        tamperOutput.init();

        speedOutput = new SpeedOutput(this);
        addOutput(speedOutput, false);
        speedOutput.init();

        gammaThresholdOutput = new GammaThresholdOutput(this);
        addOutput(gammaThresholdOutput, false);
        gammaThresholdOutput.init();

        dailyFileOutput = new DailyFileOutput(this);
        addOutput(dailyFileOutput, false);
        dailyFileOutput.init();

        setupGammaOutput = new SetupGammaOutput(this);
        addOutput(setupGammaOutput, false);
        setupGammaOutput.init();

        setupNeutronOutput = new SetupNeutronOutput(this);
        addOutput(setupNeutronOutput, false);
        setupNeutronOutput.init();

        connectionStatusOutput = new ConnectionStatusOutput(this);
        addOutput(connectionStatusOutput,false);
        connectionStatusOutput.init();
    }

    public void createControls() {
        manualTamperControl = new ManualTamperControl(this);
        addControlInput(manualTamperControl);
    }


    @Override
    protected void doStart() throws SensorHubException {

        if (connection != null && config != null && config.commSettings != null
                && config.commSettings.connection != null) {
            connection.updateConfig(config.commSettings.connection);
            activeConnectionConfig = config.commSettings.connection;
        }
        connection.waitForConnection();
        connectDailyFileJournal();

        // A newly established RPM connection starts from a known, non-tamper
        // baseline. Publish it before the reader starts so a TT received from
        // the RPM immediately afterwards always wins. doStart() also runs
        // after RobustConnection reconnects the module.
        getTamperOutput().onConnected();

        try{
            initMsgHandler();
        }catch(IOException e){
            throw new SensorHubException("Error initializing message handler ", e);
        }
    }


    @Override
    protected void afterStart() {
        // Begin heartbeat check
        reconnectPending.set(false);
        resetReconnectTimeoutConfirmation();
        isRunning = true;
        heartbeatFuture = RapiscanThreadPoolManager.getInstance().scheduleHeartbeat(
                this::heartbeatCheck,
                0,
                1,
                TimeUnit.SECONDS
        );
//        tcpConnectionThread = new Thread(this::heartbeat);
//        tcpConnectionThread.start();
    }

    @Override
    public boolean isConnected(){
        if(connection == null) return false;

        return connection.isConnected();
    }

    @Override
    public void doStop() throws SensorHubException {
        logger.info("Stopping RapiscanSensor {}...", getUniqueIdentifier());

        isRunning = false;
        resetReconnectTimeoutConfirmation();

        if (heartbeatFuture != null) {
            heartbeatFuture.cancel(true);
            heartbeatFuture = null;
        }

        MessageHandler activeHandler = messageHandler;
        if (activeHandler != null)
            activeHandler.requestStop();

        SensorHubException stopFailure = null;
        if (connection != null) {
            try {
                connection.cancel();
            } catch (Exception e) {
                stopFailure = new SensorHubException(
                        "Unable to cancel the Rapiscan connection", e);
            }
        }

        if (commProviderModule != null) {
            try {
                if (commProviderModule.isStarted()) {
                    commProviderModule.stop();
                }
            } catch (Exception e) {
                SensorHubException providerFailure = new SensorHubException(
                        "Unable to stop the Rapiscan communication provider", e);
                if (stopFailure == null)
                    stopFailure = providerFailure;
                else
                    stopFailure.addSuppressed(providerFailure);
            } finally {
                commProviderModule = null;
            }
        }

        boolean sourceStopped = true;
        if (activeHandler != null) {
            try {
                activeHandler.awaitStop();
                messageHandler = null;
            } catch (IOException e) {
                sourceStopped = false;
                SensorHubException readerFailure = new SensorHubException(
                        "Rapiscan reader did not stop before journal close", e);
                if (stopFailure == null)
                    stopFailure = readerFailure;
                else
                    stopFailure.addSuppressed(readerFailure);
            }
        }

        if (sourceStopped && dailyFileJournal != null) {
            try {
                dailyFileJournal.close();
                dailyFileJournal = null;
            } catch (IOException e) {
                SensorHubException writerFailure = new SensorHubException(
                        "Unable to close the Rapiscan daily-file writer", e);
                if (stopFailure == null)
                    stopFailure = writerFailure;
                else
                    stopFailure.addSuppressed(writerFailure);
            }
        }

        try {
            RapiscanThreadPoolManager.getInstance().unregisterSensor();
        } catch (RuntimeException e) {
            SensorHubException unregisterFailure = new SensorHubException(
                    "Unable to unregister the Rapiscan sensor", e);
            if (stopFailure == null)
                stopFailure = unregisterFailure;
            else
                stopFailure.addSuppressed(unregisterFailure);
        }

        PendingEmlAutoAdjudicationRegistry.clearProducer(getUniqueIdentifier());
        if (emlService != null) {
            emlService.clearOccupancyList();
        }

        RapiscanConfigSaver.flushNow(this);

        if (stopFailure != null)
            throw stopFailure;

        logger.info("RapiscanSensor {} stopped successfully", getUniqueIdentifier());
    }

    @Override
    public void cleanup() throws SensorHubException {
        if (emlService != null) {
            emlService.close();
            emlService = null;
        }
        super.cleanup();
    }


    @Override
    public void setConfiguration(RapiscanConfig config) {
        super.setConfiguration(config);
        setupGammaSynced.set(false);
        setupNeutronSynced.set(false);
        if (config != null) {
            if (config.setupGammaConfig == null) {
                config.setupGammaConfig = new SetupGammaConfig();
            }
            if (config.setupNeutronConfig == null) {
                config.setupNeutronConfig = new SetupNeutronConfig();
            }
            if (config.serialNumber != null && !config.serialNumber.isBlank()) {
                generateUniqueID("urn:osh:sensor:rapiscan:", config.serialNumber);
                generateXmlID("RAPISCAN_", config.serialNumber);
            }
        }
    }

    @Override
    public synchronized void updateConfig(RapiscanConfig config) throws SensorHubException {
        super.updateConfig(config);

        if (locationOutput != null && config != null) {
            locationOutput.setLocationOutput(config.getLocation());
        }

        boolean emlEnabled = config != null && config.emlConfig != null && config.emlConfig.emlEnabled;
        if (emlEnabled) {
            if (emlContextualOutput == null || emlScanContextualOutput == null || emlAnalysisOutput == null) {
                createEMLOutputs();
            }
            if (emlService == null) {
                EMLService created = new EMLService(this);
                emlService = created;
                if (setupGammaOutput != null) {
                    setupGammaOutput.registerListener(created);
                }
            } else if (config.setupGammaConfig != null) {
                emlService.updateErnieSetup(
                        config.setupGammaConfig.intervals,
                        config.setupGammaConfig.occupancyHoldin);
            }
        } else if (emlService != null) {
            EMLService previous = emlService;
            emlService = null;
            if (setupGammaOutput != null) {
                setupGammaOutput.unregisterListener(previous);
            }
            previous.close();
        }
    }

    public void onSetupGamma1Received(String[] sg1) {
        if (config == null || sg1 == null || sg1.length < 6) {
            return;
        }
        if (config.setupGammaConfig == null) {
            config.setupGammaConfig = new SetupGammaConfig();
        }
        boolean changed = config.setupGammaConfig.applySetupGamma1(sg1);
        propagateGammaRuntimeSettings(config.setupGammaConfig);
        if (changed) {
            RapiscanConfigSaver.scheduleSave(this);
        }
    }

    public void onSetupGamma2Received(String[] sg2) {
        if (config == null || sg2 == null || sg2.length < 7) {
            return;
        }
        if (config.setupGammaConfig == null) {
            config.setupGammaConfig = new SetupGammaConfig();
        }
        boolean changed = config.setupGammaConfig.applySetupGamma2(sg2);
        if (changed) {
            RapiscanConfigSaver.scheduleSave(this);
        }
    }

    public void onSetupGamma3Received(String[] sg3) {
        if (config == null || sg3 == null || sg3.length < 6) {
            return;
        }
        if (config.setupGammaConfig == null) {
            config.setupGammaConfig = new SetupGammaConfig();
        }
        boolean changed = config.setupGammaConfig.applySetupGamma3(sg3);
        boolean firstSync = setupGammaSynced.compareAndSet(false, true);
        if (changed || firstSync) {
            RapiscanConfigSaver.scheduleSave(this);
        }
    }

    public void onSetupGammaReceived(String[] sg1, String[] sg2, String[] sg3) {
        if (config == null) {
            return;
        }
        if (config.setupGammaConfig == null) {
            config.setupGammaConfig = new SetupGammaConfig();
        }
        boolean changed = config.setupGammaConfig.applyFromStream(sg1, sg2, sg3);
        boolean firstSync = setupGammaSynced.compareAndSet(false, true);
        propagateGammaRuntimeSettings(config.setupGammaConfig);
        if (changed || firstSync) {
            RapiscanConfigSaver.scheduleSave(this);
        }
    }

    public void onSetupNeutron1Received(String[] sn1) {
        if (config == null || sn1 == null || sn1.length < 7) {
            return;
        }
        if (config.setupNeutronConfig == null) {
            config.setupNeutronConfig = new SetupNeutronConfig();
        }
        boolean changed = config.setupNeutronConfig.applySetupNeutron1(sn1);
        if (changed) {
            RapiscanConfigSaver.scheduleSave(this);
        }
    }

    public void onSetupNeutron2Received(String[] sn2) {
        if (config == null || sn2 == null || sn2.length < 5) {
            return;
        }
        if (config.setupNeutronConfig == null) {
            config.setupNeutronConfig = new SetupNeutronConfig();
        }
        boolean changed = config.setupNeutronConfig.applySetupNeutron2(sn2);
        boolean firstSync = setupNeutronSynced.compareAndSet(false, true);
        if (changed || firstSync) {
            RapiscanConfigSaver.scheduleSave(this);
        }
    }

    public void onSetupNeutronReceived(String[] sn1, String[] sn2) {
        if (config == null) {
            return;
        }
        if (config.setupNeutronConfig == null) {
            config.setupNeutronConfig = new SetupNeutronConfig();
        }
        boolean changed = config.setupNeutronConfig.applyFromStream(sn1, sn2);
        boolean firstSync = setupNeutronSynced.compareAndSet(false, true);
        if (changed || firstSync) {
            RapiscanConfigSaver.scheduleSave(this);
        }
    }

    private void propagateGammaRuntimeSettings(SetupGammaConfig gammaCfg) {
        if (gammaThresholdOutput != null) {
            gammaThresholdOutput.setNSigma(gammaCfg.nsigma);
        }
        if (emlService != null) {
            emlService.updateErnieSetup(gammaCfg.intervals, gammaCfg.occupancyHoldin);
        }
    }

    public EMLService getEmlService() {
        return this.emlService;
    }

    public GammaOutput getGammaOutput() {
        return gammaOutput;
    }

    public NeutronOutput getNeutronOutput() {
        return neutronOutput;
    }

    public OccupancyOutput<RapiscanSensor> getOccupancyOutput() {
        return occupancyOutput;
    }

    public TamperOutput getTamperOutput() {
        return tamperOutput;
    }

    public SpeedOutput getSpeedOutput() {
        return speedOutput;
    }

    public SetupGammaOutput getSetupGammaOutput() {
        return setupGammaOutput;
    }

    public SetupNeutronOutput getSetupNeutronOutput() {
        return setupNeutronOutput;
    }

    public GammaThresholdOutput getGammaThresholdOutput() {
        return gammaThresholdOutput;
    }

    public EMLAnalysisOutput getEmlAnalysisOutput() {
        return emlAnalysisOutput;
    }

    public EMLScanContextualOutput getEmlScanContextualOutput() {
        return emlScanContextualOutput;
    }

    public EMLContextualOutput getEmlContextualOutput() {
        return emlContextualOutput;
    }

    public DailyFileOutput getDailyFileOutput() {
        return dailyFileOutput;
    }

    DailyFileJournalConnection getDailyFileJournal() {
        return dailyFileJournal;
    }

    public ConnectionStatusOutput getConnectionStatusOutput() {return connectionStatusOutput;}

    public ManualTamperControl getManualTamperControl() {
        return manualTamperControl;
    }

    public void heartbeatCheck() {
        if (!isRunning)
            return;

        try {
            if (messageHandler == null)
                return;

            long timeSinceMsg = messageHandler.getTimeSinceLastMessage();
            boolean isReceivingMsg = timeSinceMsg < config.commSettings.connection.reconnectPeriod;

            if (connectionStatusOutput != null) {
                connectionStatusOutput.onNewMessage(isReceivingMsg);
            }

            long reconnectTimeout = config.commSettings.connection.connectTimeout;
            if (isReceivingMsg || timeSinceMsg <= reconnectTimeout) {
                resetReconnectTimeoutConfirmation();
                return;
            }

            // Scheduled fixed-rate heartbeats can run late during JVM or host startup stalls and
            // then execute their missed ticks back-to-back. Require the timeout to remain true for
            // one real second before restarting this module, so one delayed tick cannot trigger a
            // synchronized reconnect storm across every lane.
            if (!reconnectTimeoutConfirmed(System.nanoTime()))
                return;

            if (isRunning && connection != null && reconnectPending.compareAndSet(false, true)) {
                logger.warn("Connection timeout persisted after {}ms; attempting reconnect", timeSinceMsg);
                try {
                    connection.reconnect();
                } catch (Exception e) {
                    reconnectPending.set(false);
                    resetReconnectTimeoutConfirmation();
                    logger.error("Reconnect failed", e);
                }
            }

        } catch (Exception e) {
            if (isRunning) {
                logger.error("Error during heartbeat check", e);
            }
        }
    }

    synchronized boolean reconnectTimeoutConfirmed(long nowNanos) {
        if (reconnectTimeoutObservedAtNanos == NO_RECONNECT_TIMEOUT) {
            reconnectTimeoutObservedAtNanos = nowNanos;
            return false;
        }
        return nowNanos - reconnectTimeoutObservedAtNanos >= RECONNECT_CONFIRMATION_NANOS;
    }

    synchronized void resetReconnectTimeoutConfirmation() {
        reconnectTimeoutObservedAtNanos = NO_RECONNECT_TIMEOUT;
    }
}
