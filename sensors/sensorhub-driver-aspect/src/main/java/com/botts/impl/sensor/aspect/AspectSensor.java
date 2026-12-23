/***************************** BEGIN LICENSE BLOCK ***************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 Copyright (C) 2020-2021 Botts Innovative Research, Inc. All Rights Reserved.
 ******************************* END LICENSE BLOCK ***************************/
package com.botts.impl.sensor.aspect;


import com.botts.impl.sensor.aspect.comm.IModbusTCPCommProvider;
import com.botts.impl.sensor.aspect.comm.ModbusTCPCommProviderConfig;
import com.botts.impl.sensor.aspect.output.*;
import com.botts.impl.sensor.aspect.registers.DeviceDescriptionRegisters;
import com.ghgande.j2mod.modbus.ModbusException;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.event.IEventListener;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.impl.comm.RobustIPConnectionConfig;
import org.sensorhub.impl.module.RobustConnection;
import org.sensorhub.impl.module.RobustConnectionConfig;
import org.sensorhub.impl.sensor.AbstractSensorModule;
import org.sensorhub.impl.utils.rad.dailyfile.DailyFileJournalConnection;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.ConnectException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Sensor driver for the Aspect sensor providing sensor description, output registration,
 * initialization and shutdown of the driver and outputs.
 *
 * @author Michael Elmore
 * @since December 2023
 */
public class AspectSensor extends AbstractSensorModule<AspectConfig> {
    private static final Logger log = LoggerFactory.getLogger(AspectSensor.class);

    IModbusTCPCommProvider<?> commProviderModule;

    MessageHandler messageHandler;
    DailyFileJournalConnection dailyFileJournal;

    GammaOutput gammaOutput;
    NeutronOutput neutronOutput;
    OccupancyOutput<AspectSensor> occupancyOutput;
    SpeedOutput speedOutput;
    SensorLocationOutput sensorLocationOutput;
    DailyFileOutput dailyFileOutput;
    ConnectionStatusOutput connectionStatusOutput;

    public int laneID;
    public int primaryDeviceAddress = -1;

    RobustConnection connection;
    private volatile RobustConnectionConfig activeConnectionConfig;
    private boolean isRunning;
    private Thread tcpConnectionThread;
    //private static final Object heartbeatLock = new Object();

    @Override
    public void doInit() throws SensorHubException {
        super.doInit();

        // Generate identifiers before attempting network connection so offline RPMs
        // still expose a valid system member UID during LaneSystem registration and stop.
        generateUniqueID("urn:osh:sensor:aspect:", config != null ? config.serialNumber : null);
        generateXmlID("Aspect", config != null ? config.serialNumber : null);

        // connect to aspect rpm
        tryConnection();

        laneID = config.laneId;

        // add outputs
        createOutputs();
    }

    public void createOutputs(){
        // Initialize outputs
        gammaOutput = new GammaOutput(this);
        addOutput(gammaOutput, false);
        gammaOutput.init();

        neutronOutput = new NeutronOutput(this);
        addOutput(neutronOutput, false);
        neutronOutput.init();

        occupancyOutput = new OccupancyOutput(this);
        addOutput(occupancyOutput, false);

        speedOutput = new SpeedOutput(this);
        addOutput(speedOutput, false);
        speedOutput.init();

        sensorLocationOutput = new SensorLocationOutput(this);
        sensorLocationOutput.init();

        dailyFileOutput = new DailyFileOutput(this);
        addOutput(dailyFileOutput, false);
        dailyFileOutput.init();

        connectionStatusOutput = new ConnectionStatusOutput(this);
        addOutput(connectionStatusOutput, false);
        connectionStatusOutput.init();
    }

    static ModbusTCPCommProviderConfig singleAttemptCommConfig(ModbusTCPCommProviderConfig source) {
        ModbusTCPCommProviderConfig copy = new ModbusTCPCommProviderConfig();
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
        if (config.commSettings == null) throw new SensorHubException("No communication settings specified");

        RobustIPConnectionConfig runtimeConnectionCfg = config.commSettings.connection;
        RobustIPConnectionConfig initialConnectionCfg = initialFailFastConnectionConfig(runtimeConnectionCfg);
        activeConnectionConfig = initialConnectionCfg;

        connection = new RobustConnection(this, initialConnectionCfg, "Radiation Portal Monitor - Aspect") {
            @Override
            public boolean tryConnect() throws IOException {
                IModbusTCPCommProvider<?> candidate = null;
                AtomicReference<Throwable> startError = new AtomicReference<>();
                IEventListener errorCapture = evt -> {
                    if (evt instanceof ModuleEvent me && me.getType() == ModuleEvent.Type.ERROR && me.getError() != null) {
                        startError.compareAndSet(null, me.getError());
                    }
                };
                try {
                    if (config.commSettings == null) throw new SensorHubException("No communication settings specified");

                    var moduleReg = getParentHub().getModuleRegistry();

                    candidate = (IModbusTCPCommProvider<?>) moduleReg.loadSubModule(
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
                    reportError("Cannot connect to Aspect Radiation Portal Monitor", e, true);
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


    public void initMsgHandler() throws SensorHubException, IOException{
//        if(commProviderModule == null || !commProviderModule.isStarted()){
//            throw new SensorHubException("Comm provider is not initialized or not started");
//        }

        var deviceDescriptionRegisters = new DeviceDescriptionRegisters(commProviderModule.getConnection());
        getLogger().info("Attempting device search...");
        for(int i = config.commSettings.protocol.addressRange.from; i < config.commSettings.protocol.addressRange.to; i++) {
            try{
                getLogger().info("Scanning for devices. Current address: #{}", i);
                deviceDescriptionRegisters.readRegisters(i);
                primaryDeviceAddress = i;
                getLogger().info("Found device at address #" + i);
                break;
            } catch (Exception e) {
                if(primaryDeviceAddress != -1 || i == config.commSettings.protocol.addressRange.to - 1)
                    throw new ConnectException("No devices found");
            }
        }
        if (primaryDeviceAddress == -1) {
            throw new ConnectException("No devices found");
        }

        try {
            deviceDescriptionRegisters.readRegisters(primaryDeviceAddress);
        } catch (ModbusException e) {
            throw new RuntimeException(e);
        }

        // Start message handler
        messageHandler = new MessageHandler(this, primaryDeviceAddress);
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

        try{
            initMsgHandler();
        } catch (IOException e) {
            throw new SensorHubException("Error initializing message handler ", e);
        }

    }

    @Override
    protected void afterStart() {
        // Begin heartbeat check
        tcpConnectionThread = new Thread(this::heartbeat);
        isRunning = true;
        tcpConnectionThread.start();
    }

    @Override
    public void doStop() throws SensorHubException {
        isRunning = false;
        MessageHandler activeHandler = messageHandler;
        if (activeHandler != null)
            activeHandler.requestStop();
        if(tcpConnectionThread != null) {
            tcpConnectionThread.interrupt();
            tcpConnectionThread = null;
        }
        // cancel reconnection loop
        SensorHubException stopFailure = null;
        if(connection != null){
            try {
                connection.cancel();
            } catch (Exception e) {
                stopFailure = new SensorHubException(
                        "Unable to cancel the Aspect connection", e);
            }
        }

        // stop comm module
        if (commProviderModule != null) {
            try {
                commProviderModule.stop();
            } catch (Exception e) {
                SensorHubException providerFailure = new SensorHubException(
                        "Unable to stop the Aspect communication provider", e);
                if (stopFailure == null)
                    stopFailure = providerFailure;
                else
                    stopFailure.addSuppressed(providerFailure);
            } finally {
                commProviderModule = null;
            }
        }

        if (activeHandler != null) {
            try {
                activeHandler.awaitStop();
                messageHandler = null;
            } catch (IOException e) {
                SensorHubException readerFailure = new SensorHubException(
                        "Aspect reader did not stop before journal close", e);
                if (stopFailure != null)
                    readerFailure.addSuppressed(stopFailure);
                throw readerFailure;
            }
        }

        if (dailyFileJournal != null) {
            try {
                dailyFileJournal.close();
                dailyFileJournal = null;
            } catch (IOException e) {
                SensorHubException writerFailure = new SensorHubException(
                        "Unable to close the Aspect daily-file writer", e);
                if (stopFailure == null)
                    stopFailure = writerFailure;
                else
                    stopFailure.addSuppressed(writerFailure);
            }
        }
        if (stopFailure != null)
            throw stopFailure;
    }

    private void connectDailyFileJournal() throws SensorHubException {
        if (dailyFileJournal != null)
            return;
        String laneId = getParentSystemUID();
        if (laneId == null || laneId.isBlank())
            laneId = "urn:oscar:lane:" + config.laneId;
        dailyFileJournal = DailyFileJournalConnection.connect(getParentHub(), laneId,
                config.dailyFileJournal, getLogger());
    }

    DailyFileJournalConnection getDailyFileJournal() {
        return dailyFileJournal;
    }

    public void checkConnection(){
        // if connection is lost then reconnect in here !!!
        if(!commProviderModule.getConnection().isConnected()){
            reportStatus("Aspect connection lost. Trying to reconnect...");
            connection.reconnect();
        }
    }

    @Override
    public boolean isConnected(){
        if(connection == null) return false;

        return connection.isConnected();
    }

    public ConnectionStatusOutput getConnectionStatusOutput() {return connectionStatusOutput;}
    public DailyFileOutput getDailyFileOutput() {
        return dailyFileOutput;
    }
    public GammaOutput getGammaOutput() {
        return gammaOutput;
    }
    public NeutronOutput getNeutronOutput() {
        return neutronOutput;
    }
    public OccupancyOutput<AspectSensor> getOccupancyOutput() {
        return occupancyOutput;
    }
    public SpeedOutput getSpeedOutput() {
        return speedOutput;
    }


//    @Override
//    public void run() {
//
//        long waitPeriod = -1;
//        synchronized (this) {
//            while (isRunning) {
//                try{
//                    long timeSinceMsg = messageHandler.getTimeSinceLastMessage();
//
//                    boolean isReceivingMsg = timeSinceMsg < config.commSettings.connection.reconnectPeriod;
//                    if(isReceivingMsg){
//                        this.connectionStatusOutput.onNewMessage(true);
//                        waitPeriod = -1;
//                    }
//                    else {
//                        this.connectionStatusOutput.onNewMessage(false);
//
//                        if(waitPeriod == -1) waitPeriod = System.currentTimeMillis();
//
//                        long timeDisconnected = System.currentTimeMillis() - waitPeriod;
//
//                        if(timeDisconnected > 5000){
//                            connection.cancel();
//                            connection.reconnect();
//                            waitPeriod = -1;
//                        }
//                    }
//
//                    Thread.sleep(1000);
//                }catch(Exception e){
//                    log.debug("Error during connection check, "+ e);
//                }
//
//            }
//        }
//    }


    public void heartbeat() {

        while (isRunning) {
            if(messageHandler.getTimeSinceLastMessage() < config.commSettings.connection.reconnectPeriod) {

                this.connectionStatusOutput.onNewMessage(true);
            }
            else {
                this.connectionStatusOutput.onNewMessage(false);

                checkConnection();
            }
            try {
                Thread.sleep(1000);
            } catch (Exception e) {
                logger.debug("Couldn't sleep");
            }
        }
    }
}
