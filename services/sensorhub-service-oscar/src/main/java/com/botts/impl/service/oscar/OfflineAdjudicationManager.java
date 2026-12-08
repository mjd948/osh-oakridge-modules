/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 Copyright (C) 2026 Oak Ridge National Laboratory. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar;

import com.botts.impl.system.lane.AdjudicationControl;
import com.botts.impl.system.lane.AdjudicationControl.AdjudicationAuditEvent;
import com.botts.impl.system.lane.AdjudicationControl.AdjudicationAuditListener;
import com.botts.impl.system.lane.LaneSystem;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.command.CommandEvent;
import org.sensorhub.api.command.CommandStatus;
import org.sensorhub.api.command.ICommandStreamInfo;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.database.IDatabase;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.command.CommandStreamFilter;
import org.sensorhub.api.datastore.command.CommandStreamKey;
import org.sensorhub.api.datastore.obs.IObsStore;
import org.sensorhub.api.event.EventUtils;
import org.sensorhub.api.event.IEventBus;
import org.sensorhub.api.module.IModule;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.module.ModuleEvent.ModuleState;
import org.sensorhub.api.system.ISystemDriver;
import org.sensorhub.api.system.ISystemGroupDriver;
import org.sensorhub.api.system.SystemDisabledEvent;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.sensor.SensorSystemConfig;
import org.sensorhub.impl.system.CommandStreamTransactionHandler;
import org.sensorhub.impl.system.SystemDatabaseTransactionHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vast.util.TimeExtent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * Maintains lightweight fallback command receivers for persisted {@code adjudicationControl}
 * command streams whose parent system has no active or starting driver module (such as
 * stopped/maintenance RPM lanes, retired historical lanes, or docked/offline mobile detectors
 * like RS-350 and Kromek D5).
 *
 * <p>Every fallback adjudication runs through {@link AdjudicationControl}'s shared stateless
 * execution pipeline on virtual threads so code validation, per-observation striped locking,
 * schema-aware {@code OccupancyExtended} mutation, {@code OperatorAssessmentManager} audit
 * notifications, and inline {@code adjudicationResult} construction are 100% identical to live
 * {@link AdjudicationControl} submissions.
 *
 * <p>To guarantee zero {@code IllegalStateException("A command receiver is already connected")}
 * collisions when a live lane initializes or starts, {@link #releaseSystem(String)} detaches
 * the fallback receiver synchronously before {@code SystemDriverTransactionHandler} subscribes
 * (invoked both directly from {@link LaneSystem} lifecycle hooks and on {@link ModuleEvent}
 * state transitions).
 */
public final class OfflineAdjudicationManager {

    private static final long RELEASE_SUPPRESS_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final long CANCEL_SUBSCRIBE_WAIT_MS = 2_000L;
    private static final long STOPPED_SUBSCRIBER_DRAIN_MS = 500L;

    private record StreamCandidate(
            String systemUid,
            CommandStreamKey csKey,
            ICommandStreamInfo csInfo,
            IObsSystemDatabase writeDb
    ) {}

    private static final class FallbackHandle {
        final String systemUid;
        final String dataTopic;
        final BigId commandStreamId;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final CompletableFuture<Flow.Subscription> subscriptionFuture = new CompletableFuture<>();
        volatile Flow.Subscription subscription;

        FallbackHandle(String systemUid, String dataTopic, BigId commandStreamId) {
            this.systemUid = systemUid;
            this.dataTopic = dataTopic;
            this.commandStreamId = commandStreamId;
        }

        void onSubscribed(Flow.Subscription sub) {
            this.subscription = sub;
            this.subscriptionFuture.complete(sub);
            if (cancelled.get()) {
                try {
                    sub.cancel();
                } catch (Throwable ignored) {
                }
                return;
            }
            sub.request(AdjudicationControl.MAX_CONCURRENT_ADJUDICATION_COMMANDS);
        }

        void requestOne() {
            if (cancelled.get()) {
                return;
            }
            Flow.Subscription sub = this.subscription;
            if (sub != null) {
                try {
                    sub.request(1);
                } catch (Throwable ignored) {
                }
            }
        }

        void cancelAndAwait(IEventBus eventBus) {
            cancelled.set(true);
            Flow.Subscription sub = this.subscription;
            if (sub == null) {
                try {
                    sub = subscriptionFuture.get(CANCEL_SUBSCRIBE_WAIT_MS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    sub = this.subscription;
                } catch (Exception ignored) {
                    sub = this.subscription;
                }
            }
            if (sub != null) {
                try {
                    sub.cancel();
                } catch (Throwable ignored) {
                }
            }
            // SubmissionPublisher.BufferedSubscription.cancel() marks CLOSED asynchronously on
            // EventBus's executor. Wait briefly until EventBus observes 0 subscribers on dataTopic
            // so a live SystemDriverTransactionHandler.connectControlInput() immediately following
            // releaseSystem() never sees a stale count > 0 and throws IllegalStateException.
            if (eventBus != null && dataTopic != null && eventBus.getNumberOfSubscribers(dataTopic) > 0) {
                long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CANCEL_SUBSCRIBE_WAIT_MS);
                while (eventBus.getNumberOfSubscribers(dataTopic) > 0 && System.nanoTime() < deadline) {
                    LockSupport.parkNanos(250_000L);
                    if (Thread.interrupted()) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
    }

    private final ISensorHub hub;
    private final Logger logger;
    private final CopyOnWriteArrayList<AdjudicationAuditListener> auditListeners = new CopyOnWriteArrayList<>();
    private final Object lifecycleLock = new Object();
    private final Map<String, FallbackHandle> activeReceivers = new HashMap<>();
    private final Map<String, Long> releaseSuppressUntilNanos = new ConcurrentHashMap<>();
    private final Set<String> recentlyStoppedSystems = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private final AtomicBoolean reconcileScheduled = new AtomicBoolean(false);
    private final AtomicBoolean reconcilePending = new AtomicBoolean(false);
    private final Consumer<String> releaseHook = this::releaseSystem;

    private volatile Flow.Subscription moduleEventSub;
    private volatile Flow.Subscription systemEventSub;

    public OfflineAdjudicationManager(ISensorHub hub, Logger logger) {
        this.hub = Objects.requireNonNull(hub, "hub must not be null");
        this.logger = logger != null ? logger : LoggerFactory.getLogger(OfflineAdjudicationManager.class);
    }

    public void addAuditListener(AdjudicationAuditListener listener) {
        if (listener != null) {
            auditListeners.addIfAbsent(listener);
        }
    }

    public void removeAuditListener(AdjudicationAuditListener listener) {
        if (listener != null) {
            auditListeners.remove(listener);
        }
    }

    public void start() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        stopped.set(false);
        releaseSuppressUntilNanos.clear();
        recentlyStoppedSystems.clear();

        AdjudicationControl.registerOfflineReleaseHook(hub, releaseHook);
        subscribeLifecycleEvents();
        reconcileOfflineStreams();
    }

    public void stop() {
        stopped.set(true);
        AdjudicationControl.unregisterOfflineReleaseHook(hub, releaseHook);

        Flow.Subscription modSub = moduleEventSub;
        moduleEventSub = null;
        cancelQuietly(modSub);

        Flow.Subscription sysSub = systemEventSub;
        systemEventSub = null;
        cancelQuietly(sysSub);

        List<FallbackHandle> toCancel;
        synchronized (lifecycleLock) {
            toCancel = new ArrayList<>(activeReceivers.values());
            activeReceivers.clear();
            releaseSuppressUntilNanos.clear();
            recentlyStoppedSystems.clear();
        }
        IEventBus eventBus = hub.getEventBus();
        for (FallbackHandle handle : toCancel) {
            handle.cancelAndAwait(eventBus);
        }
        started.set(false);
    }

    /**
     * Synchronously cancels and awaits detachment of any active fallback receiver for
     * {@code systemUid} so a live driver starting up never collides on the EventBus topic.
     */
    public void releaseSystem(String systemUid) {
        if (systemUid == null || systemUid.isBlank()) {
            return;
        }
        FallbackHandle removed;
        synchronized (lifecycleLock) {
            if (!stopped.get()) {
                releaseSuppressUntilNanos.put(systemUid, System.nanoTime() + RELEASE_SUPPRESS_NANOS);
            }
            removed = activeReceivers.remove(systemUid);
        }
        if (removed != null) {
            removed.cancelAndAwait(hub.getEventBus());
            logger.debug("Released offline adjudication fallback receiver for starting system {}", systemUid);
        }
    }

    /**
     * Scans persisted {@code adjudicationControl} streams across the federated database and
     * reconciles fallback receivers: detaches streams whose live driver became active or whose
     * stream disappeared, and attaches fallback receivers for offline/stopped/retired streams.
     */
    public void reconcileOfflineStreams() {
        if (stopped.get() || hub.getEventBus() == null) {
            return;
        }

        Map<String, StreamCandidate> discovered = discoverAdjudicationStreams();
        List<FallbackHandle> staleToCancel = new ArrayList<>();

        synchronized (lifecycleLock) {
            if (stopped.get()) {
                return;
            }
            var it = activeReceivers.entrySet().iterator();
            while (it.hasNext()) {
                var entry = it.next();
                String uid = entry.getKey();
                FallbackHandle existing = entry.getValue();
                StreamCandidate candidate = discovered.get(uid);
                if (candidate == null
                        || isActivelyManagedByDriver(uid)
                        || isReleaseSuppressed(uid)
                        || !Objects.equals(existing.commandStreamId, candidate.csKey().getInternalID())) {
                    it.remove();
                    staleToCancel.add(existing);
                }
            }
        }

        IEventBus eventBus = hub.getEventBus();
        for (FallbackHandle stale : staleToCancel) {
            stale.cancelAndAwait(eventBus);
        }

        for (StreamCandidate candidate : discovered.values()) {
            if (stopped.get()) {
                return;
            }
            if (isActivelyManagedByDriver(candidate.systemUid()) || isReleaseSuppressed(candidate.systemUid())) {
                continue;
            }
            if (recentlyStoppedSystems.remove(candidate.systemUid())) {
                awaitStoppedSubscriberDrain(eventBus, candidate.systemUid(),
                        EventUtils.getCommandDataTopicID(candidate.csInfo()));
            }
            String laneName = resolveSystemName(candidate.writeDb(), candidate.systemUid());
            attachFallbackIfEligible(candidate, laneName);
        }
    }

    public boolean isAttached(String systemUid) {
        if (systemUid == null || systemUid.isBlank()) {
            return false;
        }
        synchronized (lifecycleLock) {
            return activeReceivers.containsKey(systemUid);
        }
    }

    public int getAttachedCount() {
        synchronized (lifecycleLock) {
            return activeReceivers.size();
        }
    }

    private void subscribeLifecycleEvents() {
        IEventBus eventBus = hub.getEventBus();
        if (eventBus == null) {
            return;
        }

        eventBus.newSubscription(ModuleEvent.class)
                .withTopicID(ModuleRegistry.EVENT_GROUP_ID)
                .subscribe(this::handleModuleEvent)
                .thenAccept(sub -> {
                    if (stopped.get()) {
                        cancelQuietly(sub);
                    } else {
                        Flow.Subscription prev = moduleEventSub;
                        moduleEventSub = sub;
                        if (prev != null && prev != sub) {
                            cancelQuietly(prev);
                        }
                        sub.request(Long.MAX_VALUE);
                    }
                });

        eventBus.newSubscription(SystemDisabledEvent.class)
                .withTopicID(EventUtils.getSystemRegistryTopicID())
                .subscribe(this::handleSystemDisabledEvent)
                .thenAccept(sub -> {
                    if (stopped.get()) {
                        cancelQuietly(sub);
                    } else {
                        Flow.Subscription prev = systemEventSub;
                        systemEventSub = sub;
                        if (prev != null && prev != sub) {
                            cancelQuietly(prev);
                        }
                        sub.request(Long.MAX_VALUE);
                    }
                });
    }

    private void handleModuleEvent(ModuleEvent ev) {
        if (ev == null || stopped.get()) {
            return;
        }
        IModule<?> module = ev.getModule();
        if (module == null) {
            return;
        }
        ModuleEvent.Type type = ev.getType();
        if (module instanceof ISystemDriver driver) {
            if (type == ModuleEvent.Type.STATE_CHANGED) {
                ModuleState newState = ev.getNewState();
                if (newState == ModuleState.INITIALIZING
                        || newState == ModuleState.INITIALIZED
                        || newState == ModuleState.STARTING) {
                    for (String uid : resolveDriverUids(driver)) {
                        releaseSystem(uid);
                    }
                } else if (newState == ModuleState.STOPPED
                        || (newState == ModuleState.LOADED && module.getCurrentError() != null)) {
                    for (String uid : resolveDriverUids(driver)) {
                        releaseSuppressUntilNanos.remove(uid);
                        recentlyStoppedSystems.add(uid);
                    }
                    scheduleReconcile();
                }
            } else if (type == ModuleEvent.Type.UNLOADED || type == ModuleEvent.Type.DELETED) {
                for (String uid : resolveDriverUids(driver)) {
                    releaseSuppressUntilNanos.remove(uid);
                    recentlyStoppedSystems.add(uid);
                }
                scheduleReconcile();
            }
        } else if (module instanceof IDatabase
                && type == ModuleEvent.Type.STATE_CHANGED
                && ev.getNewState() == ModuleState.STARTED) {
            scheduleReconcile();
        }
    }

    private void handleSystemDisabledEvent(SystemDisabledEvent ev) {
        if (ev == null || stopped.get()) {
            return;
        }
        String uid = ev.getSystemUID();
        if (uid != null && !uid.isBlank()) {
            releaseSuppressUntilNanos.remove(uid);
            recentlyStoppedSystems.add(uid);
        }
        scheduleReconcile();
    }

    private void awaitStoppedSubscriberDrain(IEventBus eventBus, String systemUid, String dataTopic) {
        if (eventBus == null || dataTopic == null || eventBus.getNumberOfSubscribers(dataTopic) <= 0) {
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STOPPED_SUBSCRIBER_DRAIN_MS);
        while (!stopped.get()
                && !isActivelyManagedByDriver(systemUid)
                && eventBus.getNumberOfSubscribers(dataTopic) > 0
                && System.nanoTime() < deadline) {
            LockSupport.parkNanos(250_000L);
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private void scheduleReconcile() {
        if (stopped.get()) {
            return;
        }
        reconcilePending.set(true);
        if (reconcileScheduled.compareAndSet(false, true)) {
            AdjudicationControl.getAdjudicationExecutor().execute(() -> {
                try {
                    while (!stopped.get() && reconcilePending.getAndSet(false)) {
                        reconcileOfflineStreams();
                    }
                } catch (Throwable t) {
                    logger.warn("Offline adjudication reconciliation failed: {}", t.getMessage());
                } finally {
                    reconcileScheduled.set(false);
                    if (!stopped.get() && reconcilePending.get()) {
                        scheduleReconcile();
                    }
                }
            });
        }
    }

    private Map<String, StreamCandidate> discoverAdjudicationStreams() {
        Map<String, StreamCandidate> candidates = new LinkedHashMap<>();
        var dbRegistry = hub.getDatabaseRegistry();
        if (dbRegistry == null) {
            return candidates;
        }
        var federatedDb = dbRegistry.getFederatedDatabase();
        if (federatedDb == null || federatedDb.getCommandStreamStore() == null) {
            return candidates;
        }

        var filter = new CommandStreamFilter.Builder()
                .withControlInputNames(AdjudicationControl.NAME)
                .withAllVersions()
                .build();

        try (var entries = federatedDb.getCommandStreamStore().selectEntries(filter)) {
            entries.forEach(entry -> {
                CommandStreamKey csKey = entry.getKey();
                ICommandStreamInfo csInfo = entry.getValue();
                if (csKey == null || csKey.getInternalID() == null || csInfo == null) {
                    return;
                }
                if (!AdjudicationControl.NAME.equals(csInfo.getControlInputName())) {
                    return;
                }
                var sysId = csInfo.getSystemID();
                if (sysId == null || sysId.getUniqueID() == null || sysId.getUniqueID().isBlank()) {
                    return;
                }
                String systemUid = sysId.getUniqueID();
                IObsSystemDatabase writeDb = dbRegistry.getObsDatabaseByNum(csKey.getInternalID().getScope());
                if (writeDb == null || writeDb.isReadOnly() || !writeDb.isOpen()) {
                    return;
                }
                StreamCandidate candidate = new StreamCandidate(systemUid, csKey, csInfo, writeDb);
                candidates.merge(systemUid, candidate, OfflineAdjudicationManager::preferNewerCandidate);
            });
        } catch (Exception e) {
            logger.warn("Could not scan persisted adjudicationControl streams: {}", e.getMessage());
        }
        return candidates;
    }

    private static StreamCandidate preferNewerCandidate(StreamCandidate existing, StreamCandidate incoming) {
        int existingScope = existing.csKey().getInternalID().getScope();
        int incomingScope = incoming.csKey().getInternalID().getScope();
        if (existingScope == 0 && incomingScope > 0) {
            return incoming;
        }
        if (incomingScope == 0 && existingScope > 0) {
            return existing;
        }

        TimeExtent existingVt = existing.csInfo().getValidTime();
        TimeExtent incomingVt = incoming.csInfo().getValidTime();
        boolean existingCurrent = existingVt != null && existingVt.endsNow();
        boolean incomingCurrent = incomingVt != null && incomingVt.endsNow();
        if (incomingCurrent != existingCurrent) {
            return incomingCurrent ? incoming : existing;
        }

        Instant existingBegin = existingVt != null ? existingVt.begin() : Instant.MIN;
        Instant incomingBegin = incomingVt != null ? incomingVt.begin() : Instant.MIN;
        int cmpBegin = incomingBegin.compareTo(existingBegin);
        if (cmpBegin != 0) {
            return cmpBegin > 0 ? incoming : existing;
        }

        return incoming.csKey().getInternalID().compareTo(existing.csKey().getInternalID()) > 0
                ? incoming
                : existing;
    }

    private void attachFallbackIfEligible(StreamCandidate candidate, String laneName) {
        String systemUid = candidate.systemUid();
        String dataTopic = EventUtils.getCommandDataTopicID(candidate.csInfo());
        IEventBus eventBus = hub.getEventBus();
        if (eventBus == null) {
            return;
        }

        synchronized (lifecycleLock) {
            if (stopped.get()
                    || activeReceivers.containsKey(systemUid)
                    || isActivelyManagedByDriver(systemUid)
                    || isReleaseSuppressed(systemUid)
                    || eventBus.getNumberOfSubscribers(dataTopic) > 0) {
                return;
            }

            var txHandler = new SystemDatabaseTransactionHandler(eventBus, candidate.writeDb());
            CommandStreamTransactionHandler csHandler =
                    txHandler.getCommandStreamHandler(candidate.csKey().getInternalID());
            if (csHandler == null) {
                return;
            }

            FallbackHandle handle = new FallbackHandle(systemUid, dataTopic, candidate.csKey().getInternalID());
            try {
                csHandler.connectCommandReceiver(
                        createFallbackSubscriber(handle, candidate, csHandler, laneName),
                        AdjudicationControl.ADJUDICATION_ACK_TIMEOUT_MS);
                activeReceivers.put(systemUid, handle);
                logger.info("Attached offline adjudication fallback receiver for system {} (stream={})",
                        systemUid, candidate.csKey().getInternalID());
            } catch (IllegalStateException liveDriverRacedIn) {
                handle.cancelled.set(true);
                handle.subscriptionFuture.cancel(false);
                logger.debug("Skipping offline adjudication fallback for {} (receiver already connected): {}",
                        systemUid, liveDriverRacedIn.getMessage());
            } catch (Exception e) {
                handle.cancelled.set(true);
                handle.subscriptionFuture.cancel(false);
                logger.warn("Unable to attach offline adjudication fallback for {}: {}", systemUid, e.getMessage());
            }
        }
    }

    private Flow.Subscriber<CommandEvent> createFallbackSubscriber(
            FallbackHandle handle,
            StreamCandidate candidate,
            CommandStreamTransactionHandler csHandler,
            String laneName) {
        String systemUid = candidate.systemUid();
        IObsSystemDatabase streamWriteDb = candidate.writeDb();

        return new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription sub) {
                handle.onSubscribed(sub);
            }

            @Override
            public void onNext(CommandEvent event) {
                if (event == null || event.getCommand() == null) {
                    handle.requestOne();
                    return;
                }
                AdjudicationControl.executeAdjudicationAsync(
                        hub,
                        event.getCommand(),
                        systemUid,
                        laneName,
                        code -> AdjudicationControl.isAdjudicationCodeSupported(hub, code),
                        obsId -> resolveObsStore(obsId, streamWriteDb, systemUid),
                        obsId -> resolveObsStore(obsId, streamWriteDb, systemUid),
                        null,
                        null,
                        OfflineAdjudicationManager.this::notifyAuditListeners,
                        logger
                ).thenAccept(status -> {
                    try {
                        csHandler.sendStatus(event.getCorrelationID(), status);
                    } finally {
                        handle.requestOne();
                    }
                }).exceptionally(ex -> {
                    logger.error("Error executing offline adjudication command for {}", systemUid, ex);
                    try {
                        csHandler.sendStatus(
                                event.getCorrelationID(),
                                CommandStatus.failed(event.getCommand().getID(), "Internal error processing command"));
                    } catch (Throwable sendEx) {
                        logger.warn("Failed to publish error status for offline adjudication on {}: {}",
                                systemUid, sendEx.getMessage());
                    } finally {
                        handle.requestOne();
                    }
                    return null;
                });
            }

            @Override
            public void onError(Throwable throwable) {
                logger.warn("Offline adjudication receiver error for {}: {}", systemUid, throwable.getMessage());
            }

            @Override
            public void onComplete() {
                // EventBus completed subscription; nothing further to do.
            }
        };
    }

    private IObsStore resolveObsStore(BigId decodedObsId, IObsSystemDatabase streamWriteDb, String systemUid) {
        if (decodedObsId != null && hub.getDatabaseRegistry() != null) {
            IObsSystemDatabase byScope = hub.getDatabaseRegistry().getObsDatabaseByNum(decodedObsId.getScope());
            if (byScope != null && !byScope.isReadOnly() && byScope.getObservationStore() != null) {
                return byScope.getObservationStore();
            }
        }
        if (hub.getSystemDriverRegistry() != null && systemUid != null) {
            IObsSystemDatabase mapped = hub.getSystemDriverRegistry().getDatabase(systemUid);
            if (mapped != null && !mapped.isReadOnly() && mapped.getObservationStore() != null) {
                return mapped.getObservationStore();
            }
        }
        if (streamWriteDb != null && !streamWriteDb.isReadOnly() && streamWriteDb.getObservationStore() != null) {
            return streamWriteDb.getObservationStore();
        }
        return null;
    }

    private String resolveSystemName(IObsSystemDatabase writeDb, String systemUid) {
        try {
            if (writeDb != null && writeDb.getSystemDescStore() != null) {
                var desc = writeDb.getSystemDescStore().getCurrentVersion(systemUid);
                if (desc != null && desc.getName() != null && !desc.getName().isBlank()) {
                    return desc.getName();
                }
            }
            var dbRegistry = hub.getDatabaseRegistry();
            if (dbRegistry != null && dbRegistry.getFederatedDatabase() != null
                    && dbRegistry.getFederatedDatabase().getSystemDescStore() != null) {
                var desc = dbRegistry.getFederatedDatabase().getSystemDescStore().getCurrentVersion(systemUid);
                if (desc != null && desc.getName() != null && !desc.getName().isBlank()) {
                    return desc.getName();
                }
            }
        } catch (Exception ignored) {
            // Fall back to system UID below.
        }
        return systemUid;
    }

    private void notifyAuditListeners(AdjudicationAuditEvent event) {
        if (event == null || auditListeners.isEmpty()) {
            return;
        }
        for (AdjudicationAuditListener listener : auditListeners) {
            try {
                listener.onAdjudicationRecorded(event);
            } catch (Throwable t) {
                logger.debug("Ignoring offline adjudication audit listener failure: {}", t.getMessage());
            }
        }
    }

    private boolean isReleaseSuppressed(String systemUid) {
        Long until = releaseSuppressUntilNanos.get(systemUid);
        if (until == null) {
            return false;
        }
        if (System.nanoTime() < until) {
            return true;
        }
        releaseSuppressUntilNanos.remove(systemUid, until);
        return false;
    }

    boolean isActivelyManagedByDriver(String systemUid) {
        if (systemUid == null || systemUid.isBlank()) {
            return false;
        }
        if (hub.getSystemDriverRegistry() != null && hub.getSystemDriverRegistry().isRegistered(systemUid)) {
            return true;
        }
        var moduleRegistry = hub.getModuleRegistry();
        if (moduleRegistry == null) {
            return false;
        }
        Collection<IModule<?>> loaded = moduleRegistry.getLoadedModules();
        if (loaded == null) {
            return false;
        }
        for (IModule<?> mod : loaded) {
            if (mod instanceof ISystemDriver driver) {
                if (matchesActiveDriver(mod, driver, systemUid)) {
                    return true;
                }
                if (driver instanceof ISystemGroupDriver<?> group) {
                    for (var member : group.getMembers().values()) {
                        if (member instanceof IModule<?> memberMod
                                && member instanceof ISystemDriver memberDriver
                                && matchesActiveDriver(memberMod, memberDriver, systemUid)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean matchesActiveDriver(IModule<?> mod, ISystemDriver driver, String systemUid) {
        return isDriverActiveOrStarting(mod) && resolveDriverUids(driver).contains(systemUid);
    }

    static boolean isDriverActiveOrStarting(IModule<?> mod) {
        if (mod == null) {
            return false;
        }
        ModuleState state = mod.getCurrentState();
        if (state == ModuleState.INITIALIZING
                || state == ModuleState.INITIALIZED
                || state == ModuleState.STARTING
                || state == ModuleState.STARTED
                || state == ModuleState.STOPPING) {
            return true;
        }
        return state == ModuleState.LOADED
                && mod.getCurrentError() == null
                && mod.getConfiguration() != null
                && mod.getConfiguration().autoStart;
    }

    private static Set<String> resolveDriverUids(ISystemDriver driver) {
        Set<String> uids = new LinkedHashSet<>(2);
        if (driver == null) {
            return uids;
        }
        String liveUid = driver.getUniqueIdentifier();
        if (liveUid != null && !liveUid.isBlank()) {
            uids.add(liveUid);
        }
        if (driver instanceof LaneSystem lane) {
            String configured = LaneSystem.resolveConfiguredUniqueIdentifier(lane.getConfiguration());
            if (configured != null && !configured.isBlank()) {
                uids.add(configured);
            }
        } else if (driver instanceof SensorSystem sys) {
            SensorSystemConfig cfg = sys.getConfiguration();
            if (cfg != null && cfg.uniqueID != null && !cfg.uniqueID.isBlank()
                    && !SensorSystem.AUTO_ID.equals(cfg.uniqueID)) {
                uids.add(cfg.uniqueID.startsWith("urn:")
                        ? cfg.uniqueID
                        : "urn:osh:system:" + cfg.uniqueID);
            }
        }
        if (driver instanceof ISystemGroupDriver<?> group) {
            for (var member : group.getMembers().values()) {
                if (member != null && member != driver) {
                    String memberUid = member.getUniqueIdentifier();
                    if (memberUid != null && !memberUid.isBlank()) {
                        uids.add(memberUid);
                    }
                }
            }
        }
        return uids;
    }

    private static void cancelQuietly(Flow.Subscription sub) {
        if (sub != null) {
            try {
                sub.cancel();
            } catch (Throwable ignored) {
            }
        }
    }
}
