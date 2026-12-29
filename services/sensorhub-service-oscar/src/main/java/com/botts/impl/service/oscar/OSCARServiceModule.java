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

package com.botts.impl.service.oscar;

import com.botts.api.service.bucket.IBucketService;
import com.botts.api.service.bucket.IBucketStore;
import com.botts.impl.service.oscar.admin.OscarAdminServlet;
import com.botts.impl.service.oscar.alarms.DashboardAlarmReadStateHandler;
import com.botts.impl.service.oscar.vehicle.VehicleSearchHandler;
import com.botts.impl.service.oscar.dailyfile.DailyFileSliceHandler;
import com.botts.impl.service.oscar.diagnostics.SupportBundleHandler;
import com.botts.impl.service.oscar.diagnostics.AdjudicationEventRevisionLog;
import com.botts.impl.service.oscar.diagnostics.SystemDiagnosticsServlet;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager;
import com.botts.impl.service.oscar.eml.EmlPluginHandler;
import com.botts.impl.service.oscar.extensions.RuntimeExtensionsManager;
import com.botts.impl.service.oscar.extensions.RuntimeExtensionsServlet;
import com.botts.impl.service.oscar.hostadmin.HostAdminServlet;
import com.botts.impl.service.oscar.sandbox.TrainingSandboxManager;
import com.botts.impl.service.oscar.sandbox.TrainingSandboxServlet;
import com.botts.impl.service.oscar.update.SystemUpdateServlet;
import com.botts.impl.service.oscar.webrelay.LaneWebRelayServlet;
import com.botts.impl.service.oscar.purge.DatabasePurger;
import com.botts.impl.service.oscar.retention.StoragePressureRetention;
import com.botts.impl.service.oscar.reports.RequestReportControl;
import com.botts.impl.service.oscar.siteinfo.SiteInfoOutput;
import com.botts.impl.service.oscar.siteinfo.SitemapDiagramHandler;
import com.botts.impl.service.oscar.spreadsheet.SpreadsheetHandler;
import com.botts.impl.service.oscar.stats.StatisticsControl;
import com.botts.impl.service.oscar.stats.StatisticsOutput;
import com.botts.impl.service.oscar.video.VideoRetention;
import com.botts.impl.service.oscar.media.MediaResourceHandler;
import com.botts.impl.service.oscar.media.MediaSetStore;
import com.botts.impl.system.lane.IOfflineAdjudicationController;
import org.sensorhub.impl.utils.rad.interfaces.IWebIdProvider;
import org.sensorhub.impl.utils.rad.interfaces.IAdjudicationCodeProvider;
import org.sensorhub.impl.utils.rad.dailyfile.IDailyFileJournalService;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.sensorhub.impl.utils.rad.webid.WebIdClient;
import com.botts.impl.service.oscar.webid.WebIdResourceHandler;
import com.botts.impl.service.oscar.mobile.MobileIngestHandler;
import org.eclipse.jetty.http.MimeTypes;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.handler.ContextHandler;
import org.eclipse.jetty.server.handler.ResourceHandler;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.data.IObsData;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.obs.DataStreamKey;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.impl.module.AbstractModule;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.service.HttpServer;
import net.opengis.swe.v20.DataComponent;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class OSCARServiceModule extends AbstractModule<OSCARServiceConfig>
        implements IWebIdProvider, IAdjudicationCodeProvider, IOfflineAdjudicationController {
    static final long STOP_BUDGET_NANOS = TimeUnit.SECONDS.toNanos(8);
    static final long BUCKET_SERVICE_WAIT_TIMEOUT_MS = TimeUnit.SECONDS.toMillis(60);
    static final long BUCKET_SERVICE_ACTIVE_START_EXTENSION_MS = TimeUnit.SECONDS.toMillis(60);
    static final long BUCKET_SERVICE_POLL_SLICE_MS = 200L;

    SiteInfoOutput siteInfoOutput;
    AdjudicationCodesOutput adjudicationCodesOutput;
    RequestReportControl reportControl;
    StatisticsOutput statsOutput;
    StatisticsControl statsControl;
    OSCARSystem system;

    SitemapDiagramHandler sitemapDiagramHandler;
    IBucketService bucketService;
    IBucketStore bucketStore;

    SpreadsheetHandler spreadsheetHandler;
    EmlPluginHandler emlPluginHandler;
    RuntimeExtensionsManager runtimeExtensionsManager;
    RuntimeExtensionsServlet runtimeExtensionsServlet;
    TrainingSandboxManager trainingSandboxManager;
    TrainingSandboxServlet trainingSandboxServlet;
    SystemUpdateServlet systemUpdateServlet;
    HostAdminServlet hostAdminServlet;
    LaneWebRelayServlet laneWebRelayServlet;
    SystemDiagnosticsServlet systemDiagnosticsServlet;
    AdjudicationEventRevisionLog adjudicationEventRevisionLog;
    com.botts.impl.system.lane.AdjudicationControl.AdjudicationAuditListener adjudicationRevisionListener;
    OscarAdminServlet oscarAdminServlet;
    SubsystemHealthManager subsystemHealthManager;
    HttpServer extensionsHttpServer;
    VideoRetention videoRetention;
    DatabasePurger databasePurger;
    AdjudicationCodeMarkerBackfill adjudicationCodeBackfill;
    StoragePressureRetention storagePressureRetention;
    WebIdResourceHandler webIdResourceHandler;
    MobileIngestHandler mobileIngestHandler;
    MediaResourceHandler mediaResourceHandler;
    DailyFileSliceHandler dailyFileSliceHandler;
    DashboardAlarmReadStateHandler dashboardAlarmReadStateHandler;
    VehicleSearchHandler vehicleSearchHandler;
    SupportBundleHandler supportBundleHandler;
    MediaSetStore retainedMediaStore;
    ApplicationReadiness applicationReadiness;
    volatile OfflineAdjudicationManager offlineAdjudicationManager;
    volatile Flow.Subscription staticGuideMimeSubscription;
    volatile boolean staticGuideMimeStopped;
    volatile boolean stoppingRequested;

    @Override
    protected void doInit() throws SensorHubException {
        super.doInit();
        stoppingRequested = false;

        try {
            config.getCustomAdjudicationCodeValues();
        } catch (IllegalArgumentException e) {
            throw new SensorHubException("Invalid custom disposition code configuration", e);
        }

        // State-aware readiness wait for Bucket Service (tolerates > 10s cold-disk startup)
        this.bucketService = resolveBucketServiceReady();
        this.bucketStore = this.bucketService.getBucketStore();

        emlPluginHandler = new EmlPluginHandler(getParentHub(), getLogger(), config);
        emlPluginHandler.restoreConfiguredOrActivePlugin(config.emlPluginPath);

        runtimeExtensionsManager = new RuntimeExtensionsManager(
                getParentHub(),
                config,
                emlPluginHandler,
                getLogger(),
                this::republishEffectiveAdjudicationCodes,
                () -> this.bucketStore
        );
        runtimeExtensionsManager.restoreAllOnStartup();

        trainingSandboxManager = new TrainingSandboxManager(
                getParentHub(),
                this,
                runtimeExtensionsManager,
                getLogger()
        );

        spreadsheetHandler = new SpreadsheetHandler(getParentHub().getModuleRegistry(), bucketStore, getLogger(), config);
        if (config.spreadsheetConfigPath != null && !config.spreadsheetConfigPath.isEmpty())
            spreadsheetHandler.handleFile(config.spreadsheetConfigPath);

        system = new OSCARSystem(config.nodeId, config.nodeName);

        createOutputs();
        createControls();

        sitemapDiagramHandler = new SitemapDiagramHandler(getBucketService(), siteInfoOutput, this);

        if (getConfiguration().videoRetentionConfig != null) {
            int frameCount = getConfiguration().videoRetentionConfig.enableFrameRetention ? getConfiguration().videoRetentionConfig.frameRetentionCount : 0;
            Duration secondaryFrameRetention = getConfiguration().videoRetentionConfig.enableSecondaryFramePruning
                    ? Duration.ofDays(getConfiguration().videoRetentionConfig.secondaryFrameRetentionDays)
                    : null;
            videoRetention = new VideoRetention(getParentHub(),
                    bucketStore,
                    Duration.ofMinutes(getConfiguration().videoRetentionConfig.videoQueryPeriod),
                    Duration.ofDays(getConfiguration().videoRetentionConfig.timeToRetention),
                    frameCount,
                    getConfiguration().videoRetentionConfig.jpegQuality,
                    Duration.ofHours(getConfiguration().videoRetentionConfig.sourceRollbackGraceHours),
                    secondaryFrameRetention,
                    Duration.ofHours(getConfiguration().videoRetentionConfig.maximumCatchUpHours),
                    getConfiguration().videoRetentionConfig.maintenanceWorkLimit,
                    Duration.ofHours(getConfiguration().videoRetentionConfig.lateArrivalOverlapHours),
                    Duration.ofMinutes(
                            getConfiguration().videoRetentionConfig.lateArrivalScanPeriodMinutes),
                    Duration.ofHours(
                            getConfiguration().videoRetentionConfig.lateArrivalCatchUpHours),
                    Duration.ofHours(
                            getConfiguration().videoRetentionConfig.reconciliationCatchUpHours),
                    Duration.ofHours(
                            getConfiguration().videoRetentionConfig.reconciliationPeriodHours),
                    Duration.ofMinutes(
                            getConfiguration().videoRetentionConfig.occupancyStreamRefreshMinutes),
                    getConfiguration().videoRetentionConfig.metadataReclamationWorkLimit);
        } else {
            videoRetention = null;
            logger.info("No video retention config set.");
        }
        retainedMediaStore = videoRetention != null
                ? videoRetention.getMediaStore() : createMediaStore();

        if (getConfiguration().storagePressureRetentionConfig != null) {
            storagePressureRetention = new StoragePressureRetention(bucketStore,
                    retainedMediaStore, getConfiguration().storagePressureRetentionConfig,
                    this::isOperatorAdjudicatedOccupancy, getLogger());
        } else {
            storagePressureRetention = null;
            logger.info("No storage pressure retention config set.");
        }

        try {
            java.nio.file.Path stateDir = java.nio.file.Path.of(System.getProperty("oscar.state.dir", "."))
                    .toAbsolutePath().normalize();
            subsystemHealthManager = new SubsystemHealthManager(getParentHub(), config, stateDir, getLogger());
            if (trainingSandboxManager != null
                    && com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment.isSandboxMode()) {
                subsystemHealthManager.setSandboxUpsOverrideSupplier(trainingSandboxManager::getSimulatedUpsStatus);
            }
            subsystemHealthManager.setStorageMaintenanceHealthInspector(
                    new com.botts.impl.service.oscar.diagnostics.StorageMaintenanceHealthInspector(
                            getParentHub(),
                            () -> storagePressureRetention,
                            () -> videoRetention));
            if (runtimeExtensionsManager != null) {
                runtimeExtensionsManager.bindSubsystemHealthManager(subsystemHealthManager);
                runtimeExtensionsManager.restoreDiagnosticsOnStartup();
            }
        } catch (java.io.IOException e) {
            getLogger().warn("Could not initialize predictive subsystem health manager: {}", e.getMessage());
            subsystemHealthManager = null;
        }

        system.updateSensorDescription();
    }

    public void createOutputs(){
        adjudicationCodesOutput = new AdjudicationCodesOutput(system);
        system.addOutput(adjudicationCodesOutput, false);

        siteInfoOutput = new SiteInfoOutput(system);
        system.addOutput(siteInfoOutput, false);

        IObsSystemDatabase database = null;
        if (config.databaseID != null && !config.databaseID.isBlank()) {
            try {
                database = (IObsSystemDatabase) getParentHub().getModuleRegistry().getModuleById(config.databaseID);
            } catch (SensorHubException e) {
                getLogger().warn("No database configured for OSCAR service");
                database = null;
            }
        }

        if (database == null)
            database = getParentHub().getDatabaseRegistry().getFederatedDatabase();

        statsOutput = new StatisticsOutput(system, database, config.statsFrequencyMinutes);
        system.addOutput(statsOutput, false);
    }

    public void createControls(){
        reportControl = new RequestReportControl(system, this);
        system.addControlInput(reportControl);

        statsControl = new StatisticsControl(system);
        system.addControlInput(statsControl);
    }

    @Override
    protected void doStart() throws SensorHubException {
        super.doStart();
        stoppingRequested = false;

        if (!isBucketServiceReady(this.bucketService) || this.bucketStore == null) {
            this.bucketService = resolveBucketServiceReady();
            this.bucketStore = this.bucketService.getBucketStore();
        }

        registerSystemAndPublishCodes();

        if (config.databaseID != null && !config.databaseID.isBlank()) {
            var module = getParentHub().getModuleRegistry().getModuleById(config.databaseID);

            if (config.delegateObservationLifecycleToDatabase)
                getLogger().info("High-volume observation lifecycle is delegated to the configured database; "
                        + "OSCAR will retain manifest-gated daily-file and connection-status maintenance");
            if (databasePurger == null)
                databasePurger = new DatabasePurger((IObsSystemDatabase) module, bucketStore, 5,
                        getParentHub().getModuleRegistry().getModuleByType(IDailyFileJournalService.class),
                        config.delegateObservationLifecycleToDatabase,
                        config.dailyFilePurgeWorkLimit,
                        config.connectionStatusRetentionHours);
            databasePurger.start();

            if (adjudicationCodeBackfill == null) {
                adjudicationCodeBackfill = new AdjudicationCodeMarkerBackfill(
                        (IObsSystemDatabase) module,
                        getParentHub().getIdEncoders().getObsIdEncoder(),
                        getLogger());
            }
            adjudicationCodeBackfill.start();
        }

        String effectiveWebIdApiRoot = (config.webIdApiRoot != null && !config.webIdApiRoot.isBlank())
                ? config.webIdApiRoot.trim()
                : OSCARServiceConfig.DEFAULT_WEBID_API_ROOT;
        WebIdClient webIdClient = new WebIdClient(effectiveWebIdApiRoot);
        // Phone uploads (/buckets/mobile/...). Registered before the WebID handler so it wins the
        // routing of every mobile-bucket request.
        try {
            bucketService.ensureBucketRegistered(MobileIngestHandler.BUCKET);
            mobileIngestHandler = new MobileIngestHandler(bucketStore, getParentHub(), webIdClient);
            bucketService.registerObjectHandler(mobileIngestHandler);
        } catch (org.sensorhub.api.datastore.DataStoreException e) {
            throw new SensorHubException("Unable to initialize the phone upload handler", e);
        }
        webIdResourceHandler = new WebIdResourceHandler(bucketStore, getParentHub(), webIdClient);
        bucketService.registerObjectHandler(webIdResourceHandler);
        mediaResourceHandler = new MediaResourceHandler(retainedMediaStore);
        bucketService.registerObjectHandler(mediaResourceHandler);
        try {
            bucketService.ensureBucketRegistered(DatabasePurger.DAILY_FILES_BUCKET);
            dailyFileSliceHandler = new DailyFileSliceHandler(
                    bucketStore,
                    this::resolveSliceDatabase,
                    () -> getParentHub().getModuleRegistry().getModuleByType(IDailyFileJournalService.class));
            bucketService.registerObjectHandler(dailyFileSliceHandler);
        } catch (org.sensorhub.api.datastore.DataStoreException e) {
            throw new SensorHubException("Unable to initialize daily-file slice handler", e);
        }
        try {
            bucketService.ensureBucketRegistered(Constants.ADJUDICATION_BUCKET);
            dashboardAlarmReadStateHandler = new DashboardAlarmReadStateHandler(bucketStore, getLogger());
            bucketService.registerObjectHandler(dashboardAlarmReadStateHandler);
            vehicleSearchHandler = new VehicleSearchHandler(bucketStore, this);
            bucketService.registerObjectHandler(vehicleSearchHandler);
        } catch (org.sensorhub.api.datastore.DataStoreException e) {
            throw new SensorHubException("Unable to initialize adjudication bucket object handlers", e);
        }
        try {
            bucketService.ensureBucketRegistered(Constants.REPORT_BUCKET);
            supportBundleHandler = new SupportBundleHandler(getParentHub(), config, subsystemHealthManager, getLogger());
            bucketService.registerObjectHandler(supportBundleHandler);
        } catch (org.sensorhub.api.datastore.DataStoreException e) {
            throw new SensorHubException("Unable to initialize support bundle handler", e);
        }

        statsOutput.start();

        if (config.siteDiagramConfig != null && config.siteDiagramConfig.siteDiagramPath != null &&
                !config.siteDiagramConfig.siteDiagramPath.isBlank()) {
            if (!sitemapDiagramHandler.handleFile(
                    config.siteDiagramConfig.siteDiagramPath, config.siteDiagramConfig))
                getLogger().warn("Unable to activate configured site diagram {}",
                        config.siteDiagramConfig.siteDiagramPath);
        } else {
            refreshSiteDiagram();
        }

        if (videoRetention != null)
            videoRetention.start();

        if (storagePressureRetention != null)
            storagePressureRetention.start();

        if (trainingSandboxManager != null)
            trainingSandboxManager.start();

        if (subsystemHealthManager != null)
            subsystemHealthManager.start();

        startAdjudicationRevisionTracking();
        startOfflineAdjudicationManager();

        deployRuntimeExtensionsServlet();
        startStaticGuideMimeRegistration();
        startApplicationReadiness();
    }

    @Override
    protected void doStop() throws SensorHubException {
        stoppingRequested = true;
        long deadline = System.nanoTime() + STOP_BUDGET_NANOS;
        SensorHubException failure = null;
        // Withdraw readiness before stopping any service. This prevents a second
        // administrative lifecycle operation from observing a partially stopping
        // application as ready.
        failure = runStopStep(failure, "application readiness", this::stopApplicationReadiness);
        failure = runStopStep(failure, "base OSCAR module", this::stopBaseModule);
        failure = runStopStep(failure, "adjudication revision tracker", this::stopAdjudicationRevisionTracking);
        failure = runStopStep(failure, "offline adjudication manager", this::stopOfflineAdjudicationManager);

        // Cancellation must be broadcast before waiting for any one worker. A JDBC call can
        // legitimately take the whole bounded stop interval to acknowledge cancellation. If the
        // workers were stopped serially, that first wait would leave every later service running
        // and give it an already-expired deadline. The request phase is deliberately non-blocking;
        // the await phase below remains truthful and shares this one module-registry-safe deadline.
        failure = runStopStep(failure, "report worker stop request",
                this::requestReportControlStop);
        failure = runStopStep(failure, "statistics output stop request",
                this::requestStatisticsOutputStop);
        failure = runStopStep(failure, "database purger stop request",
                this::requestDatabasePurgerStop);
        failure = runStopStep(failure, "adjudication code backfill stop request",
                this::requestAdjudicationCodeBackfillStop);
        failure = runStopStep(failure, "video retention stop request",
                this::requestVideoRetentionStop);
        failure = runStopStep(failure, "storage-pressure retention stop request",
                this::requestStoragePressureRetentionStop);
        failure = runStopStep(failure, "subsystem health manager stop request",
                this::requestSubsystemHealthStop);

        failure = runStopStep(failure, "report worker",
                () -> awaitReportControlStop(deadline));
        failure = runStopStep(failure, "statistics output",
                () -> awaitStatisticsOutputStop(deadline));
        failure = runStopStep(failure, "database purger",
                () -> awaitDatabasePurgerStop(deadline));
        failure = runStopStep(failure, "adjudication code backfill",
                () -> awaitAdjudicationCodeBackfillStop(deadline));
        failure = runStopStep(failure, "video retention",
                () -> awaitVideoRetentionStop(deadline));
        failure = runStopStep(failure, "storage-pressure retention",
                () -> awaitStoragePressureRetentionStop(deadline));
        failure = runStopStep(failure, "subsystem health manager",
                () -> awaitSubsystemHealthStop(deadline));
        failure = runStopStep(failure, "phone upload object handler", this::unregisterMobileIngestHandler);
        failure = runStopStep(failure, "Web ID object handler", this::unregisterWebIdHandler);
        failure = runStopStep(failure, "retained-media object handler", this::unregisterMediaHandler);
        failure = runStopStep(failure, "daily-file slice object handler", this::unregisterDailyFileSliceHandler);
        failure = runStopStep(failure, "dashboard alarm read-state object handler",
                this::unregisterDashboardAlarmReadStateHandler);
        failure = runStopStep(failure, "vehicle search object handler",
                this::unregisterVehicleSearchHandler);
        failure = runStopStep(failure, "support bundle object handler",
                this::unregisterSupportBundleHandler);
        failure = runStopStep(failure, "runtime extensions servlet",
                this::undeployRuntimeExtensionsServlet);
        failure = runStopStep(failure, "runtime extensions manager",
                this::stopRuntimeExtensionsManager);
        failure = runStopStep(failure, "training sandbox manager",
                this::stopTrainingSandboxManager);
        failure = runStopStep(failure, "static guide MIME registration",
                this::stopStaticGuideMimeRegistration);
        failure = runStopStep(failure, "OSCAR system registration", this::unregisterSystem);
        if (failure != null)
            throw failure;
    }

    protected void registerSystemAndPublishCodes() throws SensorHubException {
        var registry = getParentHub().getSystemDriverRegistry();
        // Select the target database before registering any output listeners.
        if (config.databaseID != null && !config.databaseID.isBlank()) {
            var database = (IObsSystemDatabase) getParentHub().getModuleRegistry().getModuleById(config.databaseID);
            var current = registry.getDatabase(system.getUniqueIdentifier());
            if (current == null)
                registry.registerDatabase(system.getUniqueIdentifier(), database);
            else if (current != database)
                throw new SensorHubException("OSCAR system is already mapped to a different database");
        }

        awaitSystemRegistration(registry.register(system));
        republishEffectiveAdjudicationCodes();
    }

    public synchronized void republishEffectiveAdjudicationCodes() {
        if (adjudicationCodesOutput == null) {
            return;
        }
        purgePriorAdjudicationCodesObservations();
        adjudicationCodesOutput.publish(getEffectiveCustomAdjudicationCodes());
    }

    public java.util.List<AdjudicationCodeConfig> getEffectiveCustomAdjudicationCodes() {
        if (runtimeExtensionsManager != null) {
            return runtimeExtensionsManager.getEffectiveCustomAdjudicationCodes();
        }
        return (config != null && config.customAdjudicationCodes != null)
                ? config.customAdjudicationCodes
                : java.util.List.of();
    }

    private void purgePriorAdjudicationCodesObservations() {
        try {
            IObsSystemDatabase db = resolveSliceDatabase();
            if (db != null && db.getObservationStore() != null && db.getDataStreamStore() != null) {
                java.util.Set<BigId> streamIds;
                try (var keys = db.getDataStreamStore()
                        .selectKeys(new DataStreamFilter.Builder()
                                .withOutputNames(AdjudicationCodesOutput.NAME)
                                .build())) {
                    streamIds = keys
                            .map(org.sensorhub.api.resource.ResourceKey::getInternalID)
                            .collect(java.util.stream.Collectors.toSet());
                }
                if (!streamIds.isEmpty()) {
                    db.getObservationStore().removeEntries(new ObsFilter.Builder()
                            .withDataStreams(streamIds)
                            .build());
                }
            }
        } catch (Exception e) {
            getLogger().debug("Could not prune prior adjudicationCodes observations before publishing current codes", e);
        }
    }

    long bucketServiceWaitTimeoutMs() {
        return BUCKET_SERVICE_WAIT_TIMEOUT_MS;
    }

    long bucketServiceActiveStartExtensionMs() {
        return BUCKET_SERVICE_ACTIVE_START_EXTENSION_MS;
    }

    long bucketServicePollSliceMs() {
        return BUCKET_SERVICE_POLL_SLICE_MS;
    }

    private static boolean isActivelyBootingBucketCandidate(org.sensorhub.api.module.IModule<?> mod) {
        if (mod == null || mod.getCurrentError() != null) {
            return false;
        }
        ModuleEvent.ModuleState state = mod.getCurrentState();
        return state == ModuleEvent.ModuleState.INITIALIZING
                || state == ModuleEvent.ModuleState.INITIALIZED
                || state == ModuleEvent.ModuleState.STARTING
                || (state == ModuleEvent.ModuleState.LOADED
                        && mod.getConfiguration() != null
                        && mod.getConfiguration().autoStart);
    }

    private static boolean isBucketServiceReady(IBucketService service) {
        if (service == null || service.getBucketStore() == null) {
            return false;
        }
        if (service instanceof org.sensorhub.api.module.IModule<?> mod) {
            return mod.isStarted();
        }
        return true;
    }

    IBucketService resolveBucketServiceReady() throws SensorHubException {
        if (isBucketServiceReady(this.bucketService)) {
            return this.bucketService;
        }
        var registry = getParentHub() != null ? getParentHub().getModuleRegistry() : null;
        if (registry == null) {
            throw new SensorHubException("Could not find this OSH node's Bucket Service: module registry unavailable");
        }

        getLogger().info("Checking that a bucket service is loaded...");
        CompletableFuture<IBucketService> waitFuture =
                registry.waitForModuleType(IBucketService.class, ModuleEvent.ModuleState.STARTED);
        long sliceMs = Math.max(10L, bucketServicePollSliceMs());
        long deadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, bucketServiceWaitTimeoutMs()));
        boolean grantedActiveBootExtension = false;

        try {
            while (true) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new SensorHubException("Interrupted while waiting for Bucket Service");
                }
                if (stoppingRequested || getCurrentState() == ModuleEvent.ModuleState.STOPPING) {
                    throw new SensorHubException("OSCAR service stopped while waiting for Bucket Service");
                }

                var candidates = registry.getLoadedModules(IBucketService.class);
                boolean anyCandidateActivelyStarting = false;
                Throwable terminalCandidateError = null;
                if (candidates != null && !candidates.isEmpty()) {
                    for (IBucketService candidate : candidates) {
                        if (candidate instanceof org.sensorhub.api.module.IModule<?> mod) {
                            if (mod.getCurrentState() == ModuleEvent.ModuleState.STARTED
                                    && candidate.getBucketStore() != null) {
                                return candidate;
                            }
                            Throwable err = mod.getCurrentError();
                            if (err != null && mod.getCurrentState() != ModuleEvent.ModuleState.STARTING
                                    && mod.getCurrentState() != ModuleEvent.ModuleState.INITIALIZING) {
                                terminalCandidateError = err;
                            } else if (isActivelyBootingBucketCandidate(mod)) {
                                anyCandidateActivelyStarting = true;
                            }
                        } else if (isBucketServiceReady(candidate)) {
                            return candidate;
                        }
                    }
                    if (terminalCandidateError != null && !anyCandidateActivelyStarting) {
                        throw new SensorHubException(
                                "Bucket Service failed before OSCAR service could attach",
                                terminalCandidateError);
                    }
                }

                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    long extMs = bucketServiceActiveStartExtensionMs();
                    if (!grantedActiveBootExtension && anyCandidateActivelyStarting && extMs > 0L) {
                        grantedActiveBootExtension = true;
                        deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(extMs);
                        remainingNanos = deadlineNanos - System.nanoTime();
                        getLogger().warn(
                                "Bucket Service is still initializing or starting; extending readiness wait by {} ms",
                                extMs);
                    } else {
                        throw new SensorHubException("Could not find this OSH node's Bucket Service");
                    }
                }

                long waitMillis = Math.max(1L, Math.min(sliceMs, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
                try {
                    IBucketService started = waitFuture.get(waitMillis, TimeUnit.MILLISECONDS);
                    if (started != null && started.getBucketStore() != null) {
                        return started;
                    }
                } catch (TimeoutException expectedSliceTimeout) {
                    // Continue state-aware polling until deadline, stop, or interruption.
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SensorHubException("Interrupted while waiting for Bucket Service", e);
                } catch (ExecutionException e) {
                    throw new SensorHubException("Could not find this OSH node's Bucket Service", e.getCause());
                }
            }
        } finally {
            waitFuture.cancel(false);
        }
    }

    protected void unregisterSystem() throws SensorHubException {
        if (system != null)
            awaitSystemRegistration(getParentHub().getSystemDriverRegistry().unregister(system));
    }

    private void awaitSystemRegistration(CompletableFuture<?> operation) throws SensorHubException {
        try {
            operation.get(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SensorHubException("Interrupted while registering OSCAR system", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new SensorHubException("Could not complete OSCAR system registration", e);
        }
    }

    private SensorHubException runStopStep(SensorHubException aggregate,
                                           String description,
                                           StopAction action) {
        try {
            action.run();
            return aggregate;
        } catch (Throwable error) {
            getLogger().error("Could not stop {}", description, error);
            SensorHubException stepFailure = new SensorHubException(
                    "Could not stop " + description, error);
            if (aggregate == null)
                return stepFailure;
            aggregate.addSuppressed(stepFailure);
            return aggregate;
        }
    }

    void stopBaseModule() throws SensorHubException {
        super.doStop();
    }

    void startApplicationReadiness() throws SensorHubException {
        applicationReadiness = new ApplicationReadiness(
                () -> getParentHub().getModuleRegistry().getLoadedModules(),
                ApplicationReadiness.DEFAULT_MARKER,
                ApplicationReadiness.DEFAULT_POLL_MILLIS,
                getLogger());
        try {
            applicationReadiness.start();
        } catch (java.io.IOException error) {
            applicationReadiness = null;
            throw new SensorHubException("Could not start OSCAR application readiness", error);
        }
    }

    void stopApplicationReadiness() throws java.io.IOException {
        if (applicationReadiness == null)
            return;
        try {
            applicationReadiness.close();
        } finally {
            applicationReadiness = null;
        }
    }

    void requestReportControlStop() {
        if (reportControl != null)
            reportControl.requestStop();
    }

    void requestStatisticsOutputStop() {
        if (statsOutput != null)
            statsOutput.requestStop();
    }

    void requestDatabasePurgerStop() {
        if (databasePurger != null)
            databasePurger.requestStop();
    }

    void requestAdjudicationCodeBackfillStop() {
        if (adjudicationCodeBackfill != null)
            adjudicationCodeBackfill.requestStop();
    }

    void requestVideoRetentionStop() {
        if (videoRetention != null)
            videoRetention.requestStop();
    }

    void requestStoragePressureRetentionStop() {
        if (storagePressureRetention != null)
            storagePressureRetention.requestStop();
    }

    void requestSubsystemHealthStop() {
        if (subsystemHealthManager != null)
            subsystemHealthManager.requestStop();
    }

    void awaitReportControlStop(long deadline) {
        if (reportControl != null)
            reportControl.awaitStop(remainingStopNanos(deadline), TimeUnit.NANOSECONDS);
    }

    void awaitStatisticsOutputStop(long deadline) {
        if (statsOutput != null)
            statsOutput.awaitStop(remainingStopNanos(deadline), TimeUnit.NANOSECONDS);
    }

    void awaitDatabasePurgerStop(long deadline) throws SensorHubException {
        if (databasePurger == null)
            return;
        databasePurger.awaitStop(remainingStopNanos(deadline), TimeUnit.NANOSECONDS);
        databasePurger = null;
    }

    void awaitAdjudicationCodeBackfillStop(long deadline) {
        if (adjudicationCodeBackfill == null)
            return;
        adjudicationCodeBackfill.awaitStop(remainingStopNanos(deadline), TimeUnit.NANOSECONDS);
        adjudicationCodeBackfill = null;
    }

    void awaitVideoRetentionStop(long deadline) {
        if (videoRetention != null)
            videoRetention.awaitStop(remainingStopNanos(deadline), TimeUnit.NANOSECONDS);
    }

    void awaitStoragePressureRetentionStop(long deadline) {
        if (storagePressureRetention != null)
            storagePressureRetention.awaitStop(remainingStopNanos(deadline), TimeUnit.NANOSECONDS);
    }

    void awaitSubsystemHealthStop(long deadline) {
        if (subsystemHealthManager != null)
            subsystemHealthManager.awaitStop(remainingStopNanos(deadline), TimeUnit.NANOSECONDS);
    }

    private static long remainingStopNanos(long deadline) {
        return Math.max(1L, deadline - System.nanoTime());
    }

    void unregisterMobileIngestHandler() {
        if (mobileIngestHandler == null)
            return;
        bucketService.unregisterObjectHandler(mobileIngestHandler);
        mobileIngestHandler.close();
        mobileIngestHandler = null;
    }

    void unregisterWebIdHandler() {
        if (webIdResourceHandler == null)
            return;
        bucketService.unregisterObjectHandler(webIdResourceHandler);
        webIdResourceHandler = null;
    }

    void unregisterMediaHandler() {
        if (mediaResourceHandler == null)
            return;
        bucketService.unregisterObjectHandler(mediaResourceHandler);
        mediaResourceHandler = null;
    }

    void unregisterDailyFileSliceHandler() {
        if (dailyFileSliceHandler == null)
            return;
        bucketService.unregisterObjectHandler(dailyFileSliceHandler);
        dailyFileSliceHandler = null;
    }

    void unregisterDashboardAlarmReadStateHandler() {
        if (dashboardAlarmReadStateHandler == null)
            return;
        bucketService.unregisterObjectHandler(dashboardAlarmReadStateHandler);
        dashboardAlarmReadStateHandler = null;
    }

    void unregisterVehicleSearchHandler() {
        if (vehicleSearchHandler == null)
            return;
        bucketService.unregisterObjectHandler(vehicleSearchHandler);
        vehicleSearchHandler = null;
    }

    void unregisterSupportBundleHandler() {
        if (supportBundleHandler == null)
            return;
        bucketService.unregisterObjectHandler(supportBundleHandler);
        supportBundleHandler = null;
    }

    private IObsSystemDatabase resolveSliceDatabase() {
        if (config != null && config.databaseID != null && !config.databaseID.isBlank()) {
            try {
                var module = getParentHub().getModuleRegistry().getModuleById(config.databaseID);
                if (module instanceof IObsSystemDatabase db)
                    return db;
            } catch (SensorHubException ignored) {
                // Fall back to federated database below.
            }
        }
        return getParentHub() != null && getParentHub().getDatabaseRegistry() != null
                ? getParentHub().getDatabaseRegistry().getFederatedDatabase() : null;
    }

    private boolean isOperatorAdjudicatedOccupancy(String encodedObsId) {
        if (encodedObsId == null || encodedObsId.isBlank() || getParentHub() == null)
            return false;
        try {
            var encoders = getParentHub().getIdEncoders();
            if (encoders == null || encoders.getObsIdEncoder() == null)
                return false;
            BigId obsBigId = encoders.getObsIdEncoder().decodeID(encodedObsId);
            IObsSystemDatabase db = resolveSliceDatabase();
            if (obsBigId == null || db == null || db.getObservationStore() == null)
                return false;
            IObsData obs = db.getObservationStore().get(obsBigId);
            if (obs == null || obs.getResult() == null)
                return false;
            var ds = db.getObservationStore().getDataStreams().get(new DataStreamKey(obs.getDataStreamID()));
            if (ds == null)
                return false;
            DataComponent struct = ds.getRecordStructure();
            if (struct == null || !java.util.Objects.equals(RADHelper.getRadUri("Occupancy"), struct.getDefinition()))
                return false;
            Occupancy occ = OccupancyExtended.readOccupancy(struct, obs.getResult());
            if (occ == null || occ.getAdjudicatedIds() == null || occ.getAdjudicatedIds().isEmpty())
                return false;
            for (String marker : occ.getAdjudicatedIds()) {
                if (marker == null || marker.isBlank())
                    continue;
                if (Adjudication.EML_NON_THREAT_MARKER.equals(marker)
                        || "code:9999".equals(marker)
                        || Adjudication.EXTENDED_OCCUPANCY_GAMMA_MARKER.equals(marker)
                        || "code:9998".equals(marker)) {
                    continue;
                }
                return true;
            }
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }

    @FunctionalInterface
    private interface StopAction {
        void run() throws Exception;
    }

    private MediaSetStore createMediaStore() throws SensorHubException {
        try {
            Duration secondaryFrameRetention = config != null && config.videoRetentionConfig != null
                    && config.videoRetentionConfig.enableSecondaryFramePruning
                    ? Duration.ofDays(config.videoRetentionConfig.secondaryFrameRetentionDays)
                    : null;
            return new MediaSetStore(bucketStore, secondaryFrameRetention);
        } catch (org.sensorhub.api.datastore.DataStoreException e) {
            throw new SensorHubException("Unable to initialize retained-media storage", e);
        }
    }

    private void refreshSiteDiagram() {
        long currTime = System.currentTimeMillis();
        java.util.List<org.sensorhub.api.data.IObsData> obsList;
        try (var query = getParentHub().getDatabaseRegistry().getFederatedDatabase().getObservationStore().select(new ObsFilter.Builder()
                .withDataStreams(new DataStreamFilter.Builder()
                        .withOutputNames(SiteInfoOutput.NAME)
                        .build())
                .withLatestResult()
                .withLimit(1)
                .build())) {
            obsList = query.toList();
        }
        if (obsList.isEmpty())
            return;

        var res = obsList.get(0).getResult();

        siteInfoOutput.setData(res);
        System.out.println("Site diagram refreshed in " +  (System.currentTimeMillis() - currTime) + "ms");
    }

    public SitemapDiagramHandler getSitemapDiagramHandler() {
        return sitemapDiagramHandler;
    }

    public OSCARSystem getOSCARSystem() {
        return system;
    }

    public IBucketService getBucketService() {
        return bucketService;
    }

    public SpreadsheetHandler getSpreadsheetHandler() {
        return spreadsheetHandler;
    }

    public synchronized EmlPluginHandler getEmlPluginHandler() {
        if (emlPluginHandler == null && getParentHub() != null) {
            emlPluginHandler = new EmlPluginHandler(getParentHub(), getLogger(), config);
            if (config != null) {
                emlPluginHandler.restoreConfiguredOrActivePlugin(config.emlPluginPath);
            }
        }
        return emlPluginHandler;
    }

    public WebIdResourceHandler getWebIdResourceHandler() { return webIdResourceHandler; }

    @Override
    public WebIdClient getWebIdClient() { return webIdResourceHandler.getWebIdClient(); }

    static void registerStaticGuideMimeMappings(MimeTypes mimeTypes) {
        if (mimeTypes == null)
            return;
        mimeTypes.addMimeMapping("vtt", "text/vtt;charset=utf-8");
        mimeTypes.addMimeMapping("srt", "text/plain;charset=utf-8");
        mimeTypes.addMimeMapping("mp4", "video/mp4");
    }

    private void startStaticGuideMimeRegistration() {
        staticGuideMimeStopped = false;
        ensureStaticGuideMimeTypes();
        if (staticGuideMimeSubscription == null && getParentHub() != null && getParentHub().getEventBus() != null) {
            getParentHub().getEventBus().newSubscription(ModuleEvent.class)
                    .withTopicID(ModuleRegistry.EVENT_GROUP_ID)
                    .subscribe(moduleEvent -> {
                        if (moduleEvent.getType() == ModuleEvent.Type.STATE_CHANGED
                                && moduleEvent.getNewState() == ModuleEvent.ModuleState.STARTED) {
                            ensureStaticGuideMimeTypes();
                        }
                    })
                    .thenAccept(sub -> {
                        if (staticGuideMimeStopped) {
                            sub.cancel();
                        } else {
                            staticGuideMimeSubscription = sub;
                            sub.request(Long.MAX_VALUE);
                            ensureStaticGuideMimeTypes();
                        }
                    });
        }
    }

    private void stopStaticGuideMimeRegistration() {
        staticGuideMimeStopped = true;
        Flow.Subscription sub = staticGuideMimeSubscription;
        staticGuideMimeSubscription = null;
        if (sub != null) {
            sub.cancel();
        }
    }

    private void ensureStaticGuideMimeTypes() {
        if (getParentHub() == null || getParentHub().getModuleRegistry() == null)
            return;
        HttpServer httpServer = getParentHub().getModuleRegistry().getModuleByType(HttpServer.class);
        if (httpServer == null || httpServer.getJettyServer() == null)
            return;
        Handler[] contextHandlers = httpServer.getJettyServer().getChildHandlersByClass(ContextHandler.class);
        if (contextHandlers != null) {
            for (Handler handler : contextHandlers) {
                if (handler instanceof ContextHandler contextHandler) {
                    registerStaticGuideMimeMappings(contextHandler.getMimeTypes());
                }
            }
        }
        Handler[] resourceHandlers = httpServer.getJettyServer().getChildHandlersByClass(ResourceHandler.class);
        if (resourceHandlers != null) {
            for (Handler handler : resourceHandlers) {
                if (handler instanceof ResourceHandler resourceHandler && resourceHandler.getMimeTypes() != null) {
                    registerStaticGuideMimeMappings(resourceHandler.getMimeTypes());
                }
            }
        }
    }

    public RuntimeExtensionsManager getRuntimeExtensionsManager() {
        return runtimeExtensionsManager;
    }

    public TrainingSandboxManager getTrainingSandboxManager() {
        return trainingSandboxManager;
    }

    public SubsystemHealthManager getSubsystemHealthManager() {
        return subsystemHealthManager;
    }

    public com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentManager getOperatorAssessmentManager() {
        return subsystemHealthManager != null ? subsystemHealthManager.getOperatorAssessmentManager() : null;
    }

    void startAdjudicationRevisionTracking() {
        if (adjudicationEventRevisionLog == null) {
            adjudicationEventRevisionLog = new AdjudicationEventRevisionLog();
        }
        if (hasParentHub() && adjudicationRevisionListener == null) {
            adjudicationRevisionListener = adjudicationEventRevisionLog::record;
            com.botts.impl.system.lane.AdjudicationControl.registerHubAuditListener(
                    getParentHub(), adjudicationRevisionListener);
        }
    }

    void stopAdjudicationRevisionTracking() {
        var listener = adjudicationRevisionListener;
        adjudicationRevisionListener = null;
        if (listener != null && hasParentHub()) {
            com.botts.impl.system.lane.AdjudicationControl.unregisterHubAuditListener(
                    getParentHub(), listener);
        }
    }

    public AdjudicationEventRevisionLog getAdjudicationEventRevisionLog() {
        return adjudicationEventRevisionLog;
    }

    public OfflineAdjudicationManager getOfflineAdjudicationManager() {
        return offlineAdjudicationManager;
    }

    void startOfflineAdjudicationManager() {
        if (!hasParentHub()) {
            return;
        }
        OfflineAdjudicationManager manager = offlineAdjudicationManager;
        if (manager == null) {
            manager = new OfflineAdjudicationManager(getParentHub(), getLogger());
            manager.addAuditListener(event -> {
                var assessmentManager = getOperatorAssessmentManager();
                if (assessmentManager != null) {
                    assessmentManager.recordLiveAdjudication(event);
                }
            });
            offlineAdjudicationManager = manager;
        }
        manager.start();
    }

    void stopOfflineAdjudicationManager() {
        OfflineAdjudicationManager manager = offlineAdjudicationManager;
        offlineAdjudicationManager = null;
        if (manager != null) {
            manager.stop();
        }
    }

    @Override
    public void releaseOfflineAdjudication(String systemUid) {
        OfflineAdjudicationManager manager = offlineAdjudicationManager;
        if (manager != null) {
            manager.releaseSystem(systemUid);
        }
    }

    private void deployRuntimeExtensionsServlet() {
        if (runtimeExtensionsManager == null || getParentHub() == null || getParentHub().getModuleRegistry() == null) {
            return;
        }
        try {
            HttpServer server = getParentHub().getModuleRegistry().getModuleByType(HttpServer.class);
            if (server == null) {
                server = getParentHub().getModuleRegistry()
                        .waitForModuleType(HttpServer.class, ModuleEvent.ModuleState.STARTED)
                        .get(5, TimeUnit.SECONDS);
            }
            if (server != null && server.isStarted()) {
                runtimeExtensionsServlet = new RuntimeExtensionsServlet(
                        getParentHub(), runtimeExtensionsManager, getLogger());
                server.deployServlet(runtimeExtensionsServlet, RuntimeExtensionsServlet.ENDPOINT_WILDCARD);
                server.addServletSecurity(RuntimeExtensionsServlet.ENDPOINT_WILDCARD, true);
                if (trainingSandboxManager != null) {
                    trainingSandboxServlet = new TrainingSandboxServlet(
                            getParentHub(), trainingSandboxManager, getLogger());
                    server.deployServlet(trainingSandboxServlet, TrainingSandboxServlet.ENDPOINT_WILDCARD);
                    server.addServletSecurity(TrainingSandboxServlet.ENDPOINT_WILDCARD, true);
                }
                laneWebRelayServlet = new LaneWebRelayServlet(getParentHub(), getLogger());
                server.deployServlet(laneWebRelayServlet, LaneWebRelayServlet.ENDPOINT_WILDCARD);
                server.addServletSecurity(LaneWebRelayServlet.ENDPOINT_WILDCARD, true);
                systemUpdateServlet = new SystemUpdateServlet(getParentHub(), getLogger());
                server.deployServlet(systemUpdateServlet, SystemUpdateServlet.ENDPOINT_WILDCARD);
                server.addServletSecurity(SystemUpdateServlet.ENDPOINT_WILDCARD, true);
                hostAdminServlet = new HostAdminServlet(getParentHub(), getLogger());
                server.deployServlet(hostAdminServlet, HostAdminServlet.ENDPOINT_WILDCARD);
                server.addServletSecurity(HostAdminServlet.ENDPOINT_WILDCARD, true);
                systemDiagnosticsServlet = new SystemDiagnosticsServlet(
                        getParentHub(), subsystemHealthManager, adjudicationEventRevisionLog, getLogger());
                if (trainingSandboxManager != null
                        && com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment.isSandboxMode()) {
                    systemDiagnosticsServlet.setSandboxUpsOverrideSupplier(trainingSandboxManager::getSimulatedUpsStatus);
                }
                server.deployServlet(systemDiagnosticsServlet, SystemDiagnosticsServlet.ENDPOINT_WILDCARD);
                server.addServletSecurity(SystemDiagnosticsServlet.ENDPOINT_WILDCARD, true);
                oscarAdminServlet = new OscarAdminServlet(getParentHub(), getLogger());
                server.deployServlet(oscarAdminServlet, OscarAdminServlet.ENDPOINT_WILDCARD);
                server.addServletSecurity(OscarAdminServlet.ENDPOINT_WILDCARD, true);
                extensionsHttpServer = server;
            }
        } catch (Exception e) {
            getLogger().debug("HTTP server not active when deploying runtime extensions servlet: {}", e.getMessage());
        }
    }

    void undeployRuntimeExtensionsServlet() {
        HttpServer server = extensionsHttpServer;
        RuntimeExtensionsServlet servlet = runtimeExtensionsServlet;
        TrainingSandboxServlet sbServlet = trainingSandboxServlet;
        LaneWebRelayServlet wrServlet = laneWebRelayServlet;
        SystemUpdateServlet updServlet = systemUpdateServlet;
        HostAdminServlet haServlet = hostAdminServlet;
        SystemDiagnosticsServlet diagServlet = systemDiagnosticsServlet;
        OscarAdminServlet admServlet = oscarAdminServlet;
        extensionsHttpServer = null;
        runtimeExtensionsServlet = null;
        trainingSandboxServlet = null;
        laneWebRelayServlet = null;
        systemUpdateServlet = null;
        hostAdminServlet = null;
        systemDiagnosticsServlet = null;
        oscarAdminServlet = null;
        if (server != null && server.isStarted()) {
            if (servlet != null) {
                server.undeployServlet(servlet);
                servlet.destroy();
            }
            if (sbServlet != null) {
                server.undeployServlet(sbServlet);
                sbServlet.destroy();
            }
            if (wrServlet != null) {
                server.undeployServlet(wrServlet);
                wrServlet.destroy();
            }
            if (updServlet != null) {
                server.undeployServlet(updServlet);
                updServlet.destroy();
            }
            if (haServlet != null) {
                server.undeployServlet(haServlet);
                haServlet.destroy();
            }
            if (diagServlet != null) {
                server.undeployServlet(diagServlet);
                diagServlet.destroy();
            }
            if (admServlet != null) {
                server.undeployServlet(admServlet);
                admServlet.destroy();
            }
        }
    }

    void stopRuntimeExtensionsManager() {
        RuntimeExtensionsManager mgr = runtimeExtensionsManager;
        if (mgr != null) {
            mgr.shutdown();
        }
    }

    void stopTrainingSandboxManager() {
        TrainingSandboxManager sb = trainingSandboxManager;
        if (sb != null) {
            sb.close();
        }
    }

    @Override
    public boolean isCustomAdjudicationCode(int code) {
        for (AdjudicationCodeConfig entry : getEffectiveCustomAdjudicationCodes()) {
            if (entry != null && entry.code == code) {
                return true;
            }
        }
        return false;
    }
}
