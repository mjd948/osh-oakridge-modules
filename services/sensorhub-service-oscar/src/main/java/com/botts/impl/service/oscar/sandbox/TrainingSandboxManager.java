/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.sandbox;

import com.botts.api.service.bucket.IBucketStore;
import com.botts.impl.service.oscar.Constants;
import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager;
import com.botts.impl.service.oscar.extensions.RuntimeExtensionsManager;
import com.botts.impl.service.oscar.reports.helpers.PdfDocumentBuilder;
import com.botts.impl.service.oscar.reports.helpers.TableGenerator;
import com.botts.impl.service.oscar.update.SystemUpdateHostBridge;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator;
import com.botts.impl.system.lane.AdjudicationControl;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.config.CustomCameraConfig;
import com.botts.impl.system.lane.config.LaneConfig;
import com.botts.impl.system.lane.config.LaneOptionsConfig;
import com.botts.impl.system.lane.config.OcrConfig;
import com.botts.impl.system.lane.config.RapiscanRPMConfig;
import com.botts.impl.system.lane.config.WebRelayConfig;
import com.botts.impl.system.lane.config.WebRelayOperatingMode;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.google.gson.JsonObject;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.command.CommandData;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.common.IdEncoder;
import org.sensorhub.api.data.IDataStreamInfo;
import org.sensorhub.api.data.IObsData;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.DataStoreException;
import org.sensorhub.api.datastore.command.CommandStatusFilter;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.obs.DataStreamKey;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.api.security.IUserRegistry;
import org.sensorhub.api.sensor.PositionConfig;
import org.sensorhub.impl.security.session.BasicSessionAuthenticator;
import org.sensorhub.impl.security.session.OscarIdentityStore;
import org.sensorhub.impl.system.CommandStreamTransactionHandler;
import org.sensorhub.impl.system.SystemDatabaseTransactionHandler;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.eml.EmlRuntimeRegistry;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.slf4j.Logger;

import java.awt.Color;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Orchestrates the ephemeral OSCAR Hands-On Training Sandbox &amp; Guided Academy
 * when {@code OSCAR_SANDBOX_MODE=true}.
 *
 * <p>Outside sandbox mode ({@link TrainingSandboxEnvironment#isSandboxMode()} == {@code false}),
 * {@link #start()} is a zero-allocation no-op with zero threads and zero open sockets,
 * while {@link #getHostControlBridge()} remains available to administrators in the
 * {@code Help (?)} launcher.</p>
 */
public final class TrainingSandboxManager implements Closeable {

    public static final String PROP_WORK_DIR = "oscar.sandbox.workDir";
    public static final String TRACK_OPERATOR = "operator";
    public static final String TRACK_SUPERVISOR = "supervisor";
    public static final String TRACK_ADMINISTRATOR = "administrator";
    public static final String TRACK_SPECIALTY = "specialty";
    public static final int MAX_PRESENCE_ENTRIES = 128;
    public static final int MAX_PRESENCE_PARTICIPANTS = 8;
    static final String FALLBACK_OSCAR_VERSION = "4.6.5";

    private static final Map<String, String> CANONICAL_LAB_TITLES = Map.ofEntries(
            Map.entry("op-0", "OSCAR Fundamentals, Roles, Sign-In & Shift Ergonomics"),
            Map.entry("op-1", "Live Lane Monitoring, Status of Health & Fault Triage"),
            Map.entry("op-lane-map", "Live Lane Waveforms, Accessibility Plots, Site Map & Mobile Patrols"),
            Map.entry("op-2", "Priority Alarm Queue, Shared Read State & Disposition Codes (1-11)"),
            Map.entry("op-3", "NORM (Code 9999), Extended Occupancy (Code 9998) & Neutron Safety"),
            Map.entry("sup-1", "Operational Views (north-gate / south-gate) & Multi-Pass Correlation"),
            Map.entry("sup-audit", "Deep Event Auditing, Bulk Adjudication, Spectroscopy & Legal Holds"),
            Map.entry("sup-2", "All 9 Report Types, 3 Scopes & UpSet SNM Co-Occurrence Analytics"),
            Map.entry("sup-health", "Predictive Subsystem Health, Bulk Maintenance Triage & Fleet Diagnostics"),
            Map.entry("adm-1", "Manual Lane, Rapiscan RPM, Site Diagram & Loopback RTSP Setup"),
            Map.entry("adm-2", "1-Click Bulk Lane Spreadsheet Import (config.csv)"),
            Map.entry("adm-3", "Users, RBAC View Scoping, Bulk QR Invites, Passkeys & SSO"),
            Map.entry("adm-backup-dr", "Zero-Downtime USB NVMe Backups, Restore & Hardware Replacement"),
            Map.entry("adm-lifecycle", "Zero-Login Updates, Release Channels, UPS Protection & 10-Year Storage"),
            Map.entry("op-5", "16-Bit WCO UFF Cargo X-Ray & HEMD Material Inspection"),
            Map.entry("op-4", "Container OCR, Secondary Spectroscopy (.n42) & Offline QR Transfer"),
            Map.entry("adm-mobile-detectors", "Configure & Monitor Mobile Radiation Detectors (RS-350 & OSCAR-MIKE Phone)"),
            Map.entry("adm-5", "Per-Lane Physical RPM Lights & Sound (WebRelay-Quad)"),
            Map.entry("adm-eml-ocr", "EML Plugins, Per-Lane OCR, Extended Occupancy & CAS RPM Proxy"),
            Map.entry("sup-federation", "Multi-Node Federation & Cross-Site Vehicle Investigation"),
            Map.entry("adm-4", "Runtime Extensions (.pmtiles Maps, Policy Packs, Org SOP, Cargo NII & Predictive Maintenance)"),
            Map.entry("op-custom-dashboards", "Custom Widget Dashboards & Low-Bandwidth Tablet/Mobile Video (ABR)"),
            Map.entry("spec-ups-offline", "UPS Power-Loss Alerts, Controlled Shutdown & Offline Fail-Safe Drill")
    );

    public record CertificateReceipt(byte[] pdfBytes, String sha256Digest, Map<String, Object> receiptJson) {}

    private record MysteryDrillState(
            String drillId,
            String scenario,
            int laneSlot,
            List<Integer> acceptedCodes,
            boolean secondaryInspectionRecommended,
            String rationale,
            long startedEpochMs
    ) {}

    private static final Pattern PRESENCE_TAB_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{8,64}$");
    private static final Pattern CHANGELOG_HEADING_PATTERN = Pattern.compile(
            "^##\\s+([0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z.-]+)?)\\b");
    private static final Map<String, Object> INACTIVE_SANDBOX_STATUS = Map.of("sandboxMode", Boolean.FALSE);

    public record CompletedLabRecord(
            String trackId,
            String labId,
            String canonicalId,
            String labTitle,
            String status
    ) {
        public CompletedLabRecord(String trackId, String labId, String labTitle, String status) {
            this(trackId, labId, labId, labTitle, status);
        }

        public String effectiveCanonicalId() {
            return (canonicalId != null && !canonicalId.isBlank()) ? canonicalId : labId;
        }
    }
    public record PresenceRecord(String tabId, String username, String activeTrack, long lastSeenEpochMs) {}

    private final ISensorHub hub;
    private final OSCARServiceModule oscarModule;
    private final RuntimeExtensionsManager extensionsManager;
    private final Logger log;
    private final SandboxHostControlBridge hostControlBridge;

    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicLong commandSeq = new AtomicLong(900_000L);
    private final AtomicLong presenceTouchSeq = new AtomicLong(0L);
    private final Object stageLock = new Object();
    private final Object presenceLock = new Object();

    private volatile ConcurrentHashMap<String, PresenceRecord> presenceRegistry;
    private volatile ConcurrentHashMap<String, Long> presenceOrder;

    private Path workDir;
    private Path uffShareDir;
    private final Object uffInitLock = new Object();
    private volatile boolean uffSharePopulated = false;
    private SandboxRapiscanLoopbackServer rapiscan1;
    private SandboxRapiscanLoopbackServer rapiscan2;
    private SandboxWebRelayLoopbackServer webrelay1;
    private SandboxWebRelayLoopbackServer webrelay2;
    private SandboxRs350LoopbackServer rs350Walker;
    private SandboxRtspCameraStreamer cameraStreamer;
    private ExecutorService backgroundSeeder;
    private volatile String activeTrack = TRACK_OPERATOR;
    private volatile String stageStatusMessage = "Ready";
    private volatile boolean stagingInProgress = false;
    private volatile Set<String> initialLocalUserIds = Set.of();

    // Strictly in-memory sandbox drills (zero DB writes, zero host mutations, zero prod overhead)
    private volatile UpsStatusInspector.UpsStatus simulatedUpsStatus = null;
    private volatile String simulatedUpsState = "unconfigured";
    private volatile boolean upsDrillTriggered = false;
    private final Object mysteryLock = new Object();
    private volatile MysteryDrillState activeMysteryDrill = null;
    private volatile String lastMysteryScenario = null;
    private final AtomicLong mysteryDrillsCompleted = new AtomicLong(0L);

    public TrainingSandboxManager(
            ISensorHub hub,
            OSCARServiceModule oscarModule,
            RuntimeExtensionsManager extensionsManager,
            Logger log
    ) {
        this.hub = hub;
        this.oscarModule = oscarModule;
        this.extensionsManager = extensionsManager;
        this.log = log;
        this.hostControlBridge = new SandboxHostControlBridge(log);
    }

    public SandboxHostControlBridge getHostControlBridge() {
        return hostControlBridge;
    }

    public synchronized void start() {
        if (!TrainingSandboxEnvironment.isSandboxMode()) {
            return;
        }
        if (!started.compareAndSet(false, true)) {
            return;
        }

        getOrInitPresenceRegistry();

        if (System.getProperty("oscar.sandbox.extendedOccupancySeconds") == null) {
            System.setProperty("oscar.sandbox.extendedOccupancySeconds", "8");
        }

        try {
            this.workDir = resolveWorkDir();
            Files.createDirectories(this.workDir);

            // Install deterministic educational EML assessor unless an external archive is already loaded
            EmlRuntimeRegistry emlReg = EmlRuntimeRegistry.forHub(hub);
            if (!emlReg.isLoaded()) {
                emlReg.installInMemoryAlgorithm("oscar-sandbox-eml-assessor.jar", new SandboxEmlTrainingAlgorithm());
            }

            int reqPort1 = Integer.getInteger("oscar.sandbox.rapiscanPort1", TrainingSandboxEnvironment.DEFAULT_RAPISCAN_PORT_1);
            int reqPort2 = Integer.getInteger("oscar.sandbox.rapiscanPort2", TrainingSandboxEnvironment.DEFAULT_RAPISCAN_PORT_2);
            this.rapiscan1 = new SandboxRapiscanLoopbackServer(reqPort1, "DemoLane01", log);
            this.rapiscan1.start();
            this.rapiscan2 = new SandboxRapiscanLoopbackServer(reqPort2, "DemoLane02", log);
            this.rapiscan2.start();

            int wrPort1 = Integer.getInteger("oscar.sandbox.webRelayPort1", TrainingSandboxEnvironment.DEFAULT_WEBRELAY_PORT_1);
            int wrPort2 = Integer.getInteger("oscar.sandbox.webRelayPort2", TrainingSandboxEnvironment.DEFAULT_WEBRELAY_PORT_2);
            this.webrelay1 = new SandboxWebRelayLoopbackServer(wrPort1, "DemoLane01-WebRelay", log);
            this.webrelay1.start();
            this.webrelay2 = new SandboxWebRelayLoopbackServer(wrPort2, "DemoLane02-WebRelay", log);
            this.webrelay2.start();

            int rs350Port = Integer.getInteger("oscar.sandbox.rs350Port", TrainingSandboxEnvironment.DEFAULT_RS350_PORT);
            this.rs350Walker = new SandboxRs350LoopbackServer(rs350Port, "PatrolRS350", log);
            this.rs350Walker.start();

            this.initialLocalUserIds = snapshotLocalUserIds();

            boolean skipRtsp = Boolean.getBoolean("oscar.sandbox.skipRtsp");
            if (!skipRtsp) {
                int rtspPort = Integer.getInteger("oscar.sandbox.rtspPort", TrainingSandboxEnvironment.DEFAULT_RTSP_PORT);
                this.cameraStreamer = new SandboxRtspCameraStreamer(workDir.resolve("camera"), rtspPort, log);
                this.cameraStreamer.start();
            }

            // Defer heavy 3x 2048x600 Beer-Lambert UFF 3.0 synthesis off synchronous start()
            // into backgroundSeeder right before enableSandboxUffSampleShare() so HTTP readiness is faster.
            this.uffShareDir = workDir.resolve("uff-share");

            this.backgroundSeeder = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "oscar-sandbox-track-stager");
                t.setDaemon(true);
                return t;
            });

            if (!Boolean.getBoolean("oscar.sandbox.skipAutoStage")) {
                String initialTrack = System.getenv("OSCAR_SANDBOX_INITIAL_TRACK");
                String targetTrack = (initialTrack != null && !initialTrack.isBlank())
                        ? initialTrack.trim().toLowerCase(Locale.ROOT)
                        : TRACK_OPERATOR;
                backgroundSeeder.submit(() -> {
                    try {
                        Thread.sleep(100L);
                        stageTrack(targetTrack);
                    } catch (Exception e) {
                        log.warn("Initial sandbox track staging encountered an issue: {}", e.getMessage());
                    }
                });
            }

            log.info("OSCAR Hands-On Training Sandbox active (RPM1=127.0.0.1:{}, RPM2=127.0.0.1:{}, RS350=127.0.0.1:{}, UFF={})",
                    rapiscan1.getListeningPort(), rapiscan2.getListeningPort(), rs350Walker.getListeningPort(), uffShareDir);
        } catch (Exception e) {
            log.error("Failed initializing TrainingSandboxManager", e);
        }
    }

    private static Path resolveWorkDir() {
        String override = System.getProperty(PROP_WORK_DIR);
        if (override != null && !override.isBlank()) {
            return Paths.get(override.trim()).toAbsolutePath().normalize();
        }
        return Paths.get("/var/lib/oscar/sandbox-tutorial");
    }

    public int getRapiscanPort1() {
        return rapiscan1 != null ? rapiscan1.getListeningPort() : TrainingSandboxEnvironment.DEFAULT_RAPISCAN_PORT_1;
    }

    public int getRapiscanPort2() {
        return rapiscan2 != null ? rapiscan2.getListeningPort() : TrainingSandboxEnvironment.DEFAULT_RAPISCAN_PORT_2;
    }

    public int getRtspPort() {
        return cameraStreamer != null ? cameraStreamer.getRtspPort() : TrainingSandboxEnvironment.DEFAULT_RTSP_PORT;
    }

    public int getWebRelayPort1() {
        return webrelay1 != null ? webrelay1.getListeningPort() : TrainingSandboxEnvironment.DEFAULT_WEBRELAY_PORT_1;
    }

    public int getWebRelayPort2() {
        return webrelay2 != null ? webrelay2.getListeningPort() : TrainingSandboxEnvironment.DEFAULT_WEBRELAY_PORT_2;
    }

    public int getRs350Port() {
        return rs350Walker != null ? rs350Walker.getListeningPort() : TrainingSandboxEnvironment.DEFAULT_RS350_PORT;
    }

    SandboxRs350LoopbackServer getRs350LoopbackServer() {
        return rs350Walker;
    }

    public Map<String, Object> getSandboxActiveStatus() {
        if (!TrainingSandboxEnvironment.isSandboxMode()) {
            return INACTIVE_SANDBOX_STATUS;
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sandboxMode", true);
        boolean academyMode = TrainingSandboxEnvironment.isAcademyMode();
        out.put("academyMode", academyMode);
        out.put("sessionMode", academyMode ? "dedicated" : "shared");
        if (academyMode) {
            String academyOwner = TrainingSandboxEnvironment.getAcademyOwner();
            if (academyOwner != null && !academyOwner.isEmpty()) {
                out.put("academyOwner", academyOwner);
            }
            out.put("idleTtlMinutes", TrainingSandboxEnvironment.getAcademyIdleTtlMinutes());
            String controlBase = TrainingSandboxEnvironment.getAcademyControlBase();
            if (controlBase != null && !controlBase.isEmpty()) {
                out.put("academyControlBase", controlBase);
            }
        }
        out.put("presence", getPresenceSnapshot());
        out.put("watermark", TrainingSandboxEnvironment.WATERMARK_TEXT);
        out.put("activeTrack", activeTrack);
        out.put("stagingInProgress", stagingInProgress);
        out.put("busyOccupancy",
                (rapiscan1 != null && rapiscan1.isBusyOccupancy())
                        || (rapiscan2 != null && rapiscan2.isBusyOccupancy()));
        out.put("stageStatusMessage", stageStatusMessage);
        long startedEpoch = TrainingSandboxEnvironment.getStartedEpochSeconds();
        long envExpires = TrainingSandboxEnvironment.getExpiresEpochSeconds();
        JsonObject bridgeStatus = hostControlBridge != null ? hostControlBridge.readStatus() : null;
        long bridgeExpires = extractBridgeExpiresEpochSeconds(bridgeStatus);
        long effectiveExpires = Math.max(envExpires, bridgeExpires);
        long effectiveRemaining = Math.max(0L, effectiveExpires - Instant.now().getEpochSecond());
        int effectiveTtl = (int) Math.max(
                TrainingSandboxEnvironment.getTtlMinutes(),
                Math.max(1L, Math.round((effectiveExpires - startedEpoch) / 60.0)));
        boolean canExtend = bridgeStatus != null
                && bridgeStatus.has("agentActive")
                && bridgeStatus.get("agentActive").isJsonPrimitive()
                && bridgeStatus.get("agentActive").getAsBoolean();
        out.put("startedEpochSeconds", startedEpoch);
        out.put("expiresEpochSeconds", effectiveExpires);
        out.put("remainingSeconds", effectiveRemaining);
        out.put("ttlMinutes", effectiveTtl);
        out.put("canExtend", canExtend);
        out.put("archiveEnabled", false);

        Map<String, Object> endpoints = new LinkedHashMap<>();
        endpoints.put("rapiscanHost", "127.0.0.1");
        endpoints.put("rapiscanPort1", getRapiscanPort1());
        endpoints.put("rapiscanPort2", getRapiscanPort2());
        endpoints.put("cameraType", "Custom");
        endpoints.put("cameraHost", "127.0.0.1:" + getRtspPort());
        endpoints.put("cameraPath1", "/tutorial-cam");
        endpoints.put("cameraPath2", "/tutorial-cam-2");
        endpoints.put("rtspUrl1", "rtsp://127.0.0.1:" + getRtspPort() + "/tutorial-cam");
        endpoints.put("rtspLive", cameraStreamer != null && cameraStreamer.isRtspLive());
        endpoints.put("containerId1", TrainingSandboxEnvironment.CONTAINER_1);
        endpoints.put("containerId2", TrainingSandboxEnvironment.CONTAINER_2);
        endpoints.put("plate1", TrainingSandboxEnvironment.PLATE_1);
        endpoints.put("platePassenger", SandboxRtspCameraStreamer.PASSENGER_CAR_PLATE);
        endpoints.put("webRelayHost", "127.0.0.1");
        endpoints.put("webRelayPort1", getWebRelayPort1());
        endpoints.put("webRelayPort2", getWebRelayPort2());
        endpoints.put("rs350Host", "127.0.0.1");
        endpoints.put("rs350Port", getRs350Port());
        endpoints.put("localUffSamplePath", uffShareDir != null ? uffShareDir.toString() : "/var/lib/oscar/sandbox-tutorial/uff-share");
        out.put("loopbackEndpoints", endpoints);

        out.put("samples", SandboxSampleAssets.listAvailableSamples());
        out.put("verification", buildVerificationSnapshot());
        return out;
    }

    /**
     * Records or clears an in-memory browser presence heartbeat for the active Training Sandbox.
     * Strictly in-memory with zero disk/SQL writes and hard-bounded to {@value #MAX_PRESENCE_ENTRIES} tabs.
     */
    public Map<String, Object> recordPresence(
            String tabId,
            String username,
            String activeTrack,
            boolean leaving
    ) {
        requireSandboxActive();
        if (tabId == null || !PRESENCE_TAB_ID_PATTERN.matcher(tabId).matches()) {
            throw new IllegalArgumentException(
                    "Invalid or missing tabId (expected 8-64 characters matching [A-Za-z0-9._-])");
        }
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("Authenticated username is required");
        }
        String cleanUser = username.trim();
        String normalizedTrack = normalizePresenceTrack(activeTrack);
        ConcurrentHashMap<String, PresenceRecord> reg = getOrInitPresenceRegistry();
        if (reg == null) {
            throw new IllegalStateException(
                    "This endpoint is only active inside the ephemeral Training Sandbox (OSCAR_SANDBOX_MODE=true).");
        }

        long now = System.currentTimeMillis();
        long ttlMs = TrainingSandboxEnvironment.getPresenceTtlMs();
        synchronized (presenceLock) {
            pruneExpiredPresence(reg, presenceOrder, now, ttlMs);
            if (leaving) {
                PresenceRecord existing = reg.get(tabId);
                if (existing != null && cleanUser.equals(existing.username())) {
                    reg.remove(tabId, existing);
                    if (presenceOrder != null) {
                        presenceOrder.remove(tabId);
                    }
                }
            } else {
                if (!reg.containsKey(tabId)) {
                    while (reg.size() >= MAX_PRESENCE_ENTRIES) {
                        String oldestKey = findOldestPresenceKey(reg, presenceOrder);
                        if (oldestKey == null) {
                            break;
                        }
                        reg.remove(oldestKey);
                        if (presenceOrder != null) {
                            presenceOrder.remove(oldestKey);
                        }
                    }
                }
                reg.put(tabId, new PresenceRecord(tabId, cleanUser, normalizedTrack, now));
                if (presenceOrder != null) {
                    presenceOrder.put(tabId, presenceTouchSeq.incrementAndGet());
                }
            }
        }
        return buildPresenceSnapshot(reg, now, ttlMs);
    }

    /**
     * Returns a deterministic snapshot of active browser tabs and authenticated participants
     * currently attached to this sandbox instance, pruning stale entries first.
     */
    public Map<String, Object> getPresenceSnapshot() {
        long ttlMs = TrainingSandboxEnvironment.getPresenceTtlMs();
        if (!TrainingSandboxEnvironment.isSandboxMode()) {
            return buildEmptyPresenceSnapshot(ttlMs);
        }
        ConcurrentHashMap<String, PresenceRecord> reg = getOrInitPresenceRegistry();
        if (reg == null) {
            return buildEmptyPresenceSnapshot(ttlMs);
        }
        long now = System.currentTimeMillis();
        return buildPresenceSnapshot(reg, now, ttlMs);
    }

    private ConcurrentHashMap<String, PresenceRecord> getOrInitPresenceRegistry() {
        if (!TrainingSandboxEnvironment.isSandboxMode()) {
            return null;
        }
        ConcurrentHashMap<String, PresenceRecord> reg = presenceRegistry;
        if (reg == null) {
            synchronized (presenceLock) {
                reg = presenceRegistry;
                if (reg == null) {
                    presenceOrder = new ConcurrentHashMap<>();
                    reg = new ConcurrentHashMap<>();
                    presenceRegistry = reg;
                }
            }
        }
        return reg;
    }

    private Map<String, Object> buildPresenceSnapshot(
            ConcurrentHashMap<String, PresenceRecord> reg,
            long now,
            long ttlMs
    ) {
        final class UserPresenceAgg {
            int browserCount;
            String activeTrack;
            long trackSeenEpochMs = Long.MIN_VALUE;
            String trackTabId = "";
        }

        List<PresenceRecord> activeRecords;
        synchronized (presenceLock) {
            pruneExpiredPresence(reg, presenceOrder, now, ttlMs);
            activeRecords = new ArrayList<>(reg.values());
        }

        TreeMap<String, UserPresenceAgg> byUser = new TreeMap<>(
                Comparator.comparing((String s) -> s.toLowerCase(Locale.ROOT))
                        .thenComparing(Comparator.naturalOrder()));

        for (PresenceRecord rec : activeRecords) {
            if (rec == null || rec.username() == null || rec.username().isBlank()) {
                continue;
            }
            UserPresenceAgg agg = byUser.computeIfAbsent(rec.username(), k -> new UserPresenceAgg());
            agg.browserCount++;
            if (rec.activeTrack() != null
                    && (rec.lastSeenEpochMs() > agg.trackSeenEpochMs
                    || (rec.lastSeenEpochMs() == agg.trackSeenEpochMs
                    && rec.tabId().compareTo(agg.trackTabId) > 0))) {
                agg.activeTrack = rec.activeTrack();
                agg.trackSeenEpochMs = rec.lastSeenEpochMs();
                agg.trackTabId = rec.tabId();
            }
        }

        List<Map<String, Object>> participants = new ArrayList<>(Math.min(byUser.size(), MAX_PRESENCE_PARTICIPANTS));
        int added = 0;
        for (Map.Entry<String, UserPresenceAgg> entry : byUser.entrySet()) {
            if (added >= MAX_PRESENCE_PARTICIPANTS) {
                break;
            }
            Map<String, Object> participant = new LinkedHashMap<>();
            participant.put("username", entry.getKey());
            participant.put("browserCount", entry.getValue().browserCount);
            participant.put("activeTrack", entry.getValue().activeTrack);
            participants.add(participant);
            added++;
        }

        int distinctUsers = byUser.size();
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("sessionMode", TrainingSandboxEnvironment.isAcademyMode() ? "dedicated" : "shared");
        snap.put("activeBrowsers", activeRecords.size());
        snap.put("activeUsers", distinctUsers);
        snap.put("participants", participants);
        snap.put("truncatedParticipants", Math.max(0, distinctUsers - MAX_PRESENCE_PARTICIPANTS));
        snap.put("ttlSeconds", (int) Math.max(1L, ttlMs / 1000L));
        return snap;
    }

    private static Map<String, Object> buildEmptyPresenceSnapshot(long ttlMs) {
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("sessionMode", TrainingSandboxEnvironment.isAcademyMode() ? "dedicated" : "shared");
        snap.put("activeBrowsers", 0);
        snap.put("activeUsers", 0);
        snap.put("participants", List.of());
        snap.put("truncatedParticipants", 0);
        snap.put("ttlSeconds", (int) Math.max(1L, ttlMs / 1000L));
        return snap;
    }

    private static void pruneExpiredPresence(
            Map<String, PresenceRecord> reg,
            Map<String, Long> orderMap,
            long nowEpochMs,
            long ttlMs
    ) {
        var it = reg.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, PresenceRecord> entry = it.next();
            PresenceRecord rec = entry.getValue();
            if (rec == null || (nowEpochMs - rec.lastSeenEpochMs()) > ttlMs) {
                it.remove();
                if (orderMap != null) {
                    orderMap.remove(entry.getKey());
                }
            }
        }
    }

    private static String findOldestPresenceKey(
            Map<String, PresenceRecord> reg,
            Map<String, Long> orderMap
    ) {
        String oldestKey = null;
        long oldestSeen = Long.MAX_VALUE;
        long oldestSeq = Long.MAX_VALUE;
        for (Map.Entry<String, PresenceRecord> entry : reg.entrySet()) {
            PresenceRecord rec = entry.getValue();
            long seen = rec != null ? rec.lastSeenEpochMs() : Long.MIN_VALUE;
            long seq = (orderMap != null)
                    ? orderMap.getOrDefault(entry.getKey(), Long.MIN_VALUE)
                    : Long.MIN_VALUE;
            if (oldestKey == null
                    || seen < oldestSeen
                    || (seen == oldestSeen && seq < oldestSeq)
                    || (seen == oldestSeen && seq == oldestSeq && entry.getKey().compareTo(oldestKey) < 0)) {
                oldestKey = entry.getKey();
                oldestSeen = seen;
                oldestSeq = seq;
            }
        }
        return oldestKey;
    }

    private static String normalizePresenceTrack(String rawTrack) {
        if (rawTrack == null || rawTrack.isBlank()) {
            return null;
        }
        String norm = rawTrack.trim().toLowerCase(Locale.ROOT);
        if (TRACK_OPERATOR.equals(norm)
                || TRACK_SUPERVISOR.equals(norm)
                || TRACK_ADMINISTRATOR.equals(norm)
                || TRACK_SPECIALTY.equals(norm)) {
            return norm;
        }
        return null;
    }

    /**
     * Returns the current in-memory sandbox UPS simulation status for Lab S.9 ({@code spec-ups-offline}),
     * or {@code null} when no UPS simulation drill is active or outside sandbox mode.
     */
    public UpsStatusInspector.UpsStatus getSimulatedUpsStatus() {
        if (!TrainingSandboxEnvironment.isSandboxMode()) {
            return null;
        }
        UpsStatusInspector.UpsStatus current = this.simulatedUpsStatus;
        if (current == null) {
            return null;
        }
        String nowIso = Instant.now().toString();
        return new UpsStatusInspector.UpsStatus(
                current.configured(),
                current.available(),
                false,
                current.staleThresholdSeconds(),
                0L,
                current.status(),
                current.driver(),
                current.upsName(),
                current.model(),
                current.rawStatus(),
                current.onBattery(),
                current.lowBattery(),
                current.replaceBattery(),
                current.overload(),
                current.shutdownInProgress(),
                current.batteryChargePct(),
                current.batteryRuntimeSeconds(),
                current.loadPct(),
                current.inputVoltage(),
                current.shutdownPolicy(),
                nowIso,
                nowIso,
                current.message()
        );
    }

    public Map<String, Object> injectScenario(String scenario, Integer laneSlot) {
        requireSandboxActive();
        String normScenario = scenario == null ? "" : scenario.trim().toLowerCase(Locale.ROOT);
        if ("stage_webrelay_demo".equals(normScenario)) {
            return stageLoopbackWebRelayDemoLane();
        }
        if ("ups_on_battery".equals(normScenario)
                || "ups_low_battery".equals(normScenario)
                || "ups_restore".equals(normScenario)) {
            return injectUpsSimulationScenario(normScenario);
        }
        if ("seed_health_demo".equals(normScenario)) {
            return injectSupervisorHealthDemo();
        }
        if ("mystery_triage".equals(normScenario)) {
            return injectMysteryTriageScenario(laneSlot);
        }
        int slot = (laneSlot != null && laneSlot == 2) ? 2 : 1;
        SandboxRapiscanLoopbackServer target = (slot == 2) ? rapiscan2 : rapiscan1;
        if (target == null) {
            throw new IllegalStateException("Sandbox Rapiscan loopback emulator is not started.");
        }
        boolean isFaultOnly = "fault_gamma_high".equals(normScenario)
                || "fault_tamper".equals(normScenario)
                || "clear_faults".equals(normScenario);
        SandboxRtspCameraStreamer.VehicleProfile vehicleProfile =
                SandboxRtspCameraStreamer.resolveVehicleProfileForScenario(normScenario);
        boolean extendedHold = "extended_occupancy".equals(normScenario) || "extended_9998".equals(normScenario);
        if (!isFaultOnly && cameraStreamer != null && !target.isBusyOccupancy()) {
            cameraStreamer.triggerLaneTransit(slot, vehicleProfile, extendedHold);
        }
        String message = target.injectScenarioAsync(scenario);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put("scenario", scenario);
        res.put("laneSlot", slot);
        if (!isFaultOnly) {
            res.put("vehicleProfile", vehicleProfile.name());
            res.put("estimatedDurationSeconds", extendedHold ? 10 : 4);
            res.put("busyOccupancy", true);
        }
        res.put("message", message);
        return res;
    }

    private Map<String, Object> stageLoopbackWebRelayDemoLane() {
        try {
            LaneSystem targetLane = null;
            if (hub != null && hub.getModuleRegistry() != null) {
                var existing = hub.getModuleRegistry().getLoadedModules(LaneSystem.class);
                if (existing != null) {
                    for (LaneSystem candidate : existing) {
                        if (!(candidate instanceof MobileDetectorSystem)) {
                            targetLane = candidate;
                            break;
                        }
                    }
                }
            }
            if (targetLane == null) {
                targetLane = ensureSandboxLaneLoaded(
                        "DemoLane01",
                        "demo-lane-01",
                        List.of("north-gate"),
                        35.9312,
                        -84.3100,
                        getRapiscanPort1(),
                        "/tutorial-cam",
                        true);
                waitForRpmClientConnected(rapiscan1, 5_000L);
            }
            LaneConfig lcfg = targetLane.getConfiguration();
            WebRelayConfig wr = new WebRelayConfig();
            wr.enabled = true;
            wr.mode = WebRelayOperatingMode.AUTO;
            wr.primaryHost = "127.0.0.1";
            wr.primaryPort = getWebRelayPort1();
            wr.ancillaryEnabled = true;
            wr.ancillaryHost = "127.0.0.1";
            wr.ancillaryPort = getWebRelayPort2();
            wr.suppressExtendedOccupancyGamma = true;
            wr.soundOnNeutronAlarm = true;
            wr.alarmPulseSeconds = 10;
            wr.pollIntervalSeconds = 10;
            lcfg.webRelayConfig = wr;
            targetLane.refreshWebRelayRuntime();
            if (targetLane.getWebRelayController() != null) {
                targetLane.getWebRelayController().pollAndReconcileNow();
            }
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("ok", true);
            res.put("scenario", "stage_webrelay_demo");
            res.put("laneSlot", 1);
            res.put("message", "Staged " + targetLane.getName()
                    + " with live loopback WebRelay-Quad (Primary 127.0.0.1:" + getWebRelayPort1()
                    + ", Ancillary 127.0.0.1:" + getWebRelayPort2() + ", AUTO mode armed R1=1, R2=1).");
            return res;
        } catch (Exception e) {
            throw new IllegalStateException("Failed staging loopback WebRelay demo lane: " + e.getMessage(), e);
        }
    }

    private Map<String, Object> injectUpsSimulationScenario(String normScenario) {
        Instant now = Instant.now();
        String nowIso = now.toString();
        UpsStatusInspector.ShutdownPolicy policy = new UpsStatusInspector.ShutdownPolicy(true, 20, 300, false);
        UpsStatusInspector.UpsStatus next;
        String message;
        switch (normScenario) {
            case "ups_on_battery" -> {
                next = new UpsStatusInspector.UpsStatus(
                        true, true, false, UpsStatusInspector.DEFAULT_STALE_THRESHOLD_SECONDS, 0L,
                        UpsStatusInspector.STATUS_ON_BATTERY,
                        "sandbox-ups-sim", "oscar-sandbox-ups", "OSCAR Virtual Smart-UPS 1500VA (Training Drill)",
                        "OB DISCHRG", true, false, false, false, false,
                        74.0, 1080L, 28.0, 0.0, policy, nowIso, nowIso,
                        "Training Sandbox drill: simulated AC mains power loss (running on battery backup)."
                );
                this.simulatedUpsState = "on_battery";
                this.upsDrillTriggered = true;
                message = "Simulated UPS AC power loss (ON_BATTERY, 74% charge, 18 min runtime).";
            }
            case "ups_low_battery" -> {
                next = new UpsStatusInspector.UpsStatus(
                        true, true, false, UpsStatusInspector.DEFAULT_STALE_THRESHOLD_SECONDS, 0L,
                        UpsStatusInspector.STATUS_LOW_BATTERY,
                        "sandbox-ups-sim", "oscar-sandbox-ups", "OSCAR Virtual Smart-UPS 1500VA (Training Drill)",
                        "OB LB DISCHRG", true, true, false, false, true,
                        14.0, 165L, 31.0, 0.0, policy, nowIso, nowIso,
                        "Training Sandbox drill: simulated critical low battery — controlled PostgreSQL CHECKPOINT & graceful shutdown countdown active (non-destructive simulation)."
                );
                this.simulatedUpsState = "low_battery";
                this.upsDrillTriggered = true;
                message = "Simulated UPS critical low battery (LOW_BATTERY, 14% charge, graceful shutdown countdown active).";
            }
            default -> {
                next = new UpsStatusInspector.UpsStatus(
                        true, true, false, UpsStatusInspector.DEFAULT_STALE_THRESHOLD_SECONDS, 0L,
                        UpsStatusInspector.STATUS_ONLINE,
                        "sandbox-ups-sim", "oscar-sandbox-ups", "OSCAR Virtual Smart-UPS 1500VA (Training Drill)",
                        "OL CHRG", false, false, false, false, false,
                        98.0, 2640L, 24.0, 120.4, policy, nowIso, nowIso,
                        "Training Sandbox drill: simulated AC utility power restored (UPS online & recharging)."
                );
                this.simulatedUpsState = "online";
                this.upsDrillTriggered = true;
                message = "Simulated UPS AC power restored (ONLINE, 98% charge, 120.4 V input).";
            }
        }
        this.simulatedUpsStatus = next;
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put("scenario", normScenario);
        res.put("upsStatus", next.toMap());
        res.put("message", message);
        return res;
    }

    private Map<String, Object> injectSupervisorHealthDemo() {
        SubsystemHealthManager healthMgr = oscarModule != null ? oscarModule.getSubsystemHealthManager() : null;
        if (healthMgr == null) {
            throw new IllegalStateException("Predictive Subsystem Health Manager is not initialized.");
        }
        LaneSystem lane1 = findLoadedLaneByName("DemoLane01");
        LaneSystem lane2 = findLoadedLaneByName("DemoLane02");
        int count = healthMgr.seedSandboxSupervisorDemoHealth(lane1, lane2);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put("scenario", "seed_health_demo");
        res.put("indicatorCount", count);
        res.put("message", "Seeded synthetic 24-hour subsystem health telemetry (" + count
                + " active diagnostic indicators across DemoLane01 and DemoLane02).");
        return res;
    }

    private Map<String, Object> injectMysteryTriageScenario(Integer laneSlot) {
        int slot = (laneSlot != null && laneSlot == 2) ? 2 : 1;
        SandboxRapiscanLoopbackServer target = (slot == 2) ? rapiscan2 : rapiscan1;
        if (target == null) {
            throw new IllegalStateException("Sandbox Rapiscan loopback emulator is not started.");
        }
        List<String> pool = List.of("gamma_alarm", "medical_alarm", "norm_eml", "neutron_alarm");
        List<String> candidates = new ArrayList<>();
        for (String s : pool) {
            if (!s.equals(lastMysteryScenario)) {
                candidates.add(s);
            }
        }
        String chosen = candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
        lastMysteryScenario = chosen;

        return startMysteryTriageDrill(chosen, slot, target);
    }

    Map<String, Object> injectMysteryTriageScenarioForTesting(String forcedScenario, Integer laneSlot) {
        requireSandboxActive();
        int slot = (laneSlot != null && laneSlot == 2) ? 2 : 1;
        SandboxRapiscanLoopbackServer target = (slot == 2) ? rapiscan2 : rapiscan1;
        if (target == null) {
            throw new IllegalStateException("Sandbox Rapiscan loopback emulator is not started.");
        }
        target.quiesceAndResetSilently();
        String chosen = (forcedScenario == null || forcedScenario.isBlank())
                ? "gamma_alarm"
                : forcedScenario.trim().toLowerCase(Locale.ROOT);
        lastMysteryScenario = chosen;
        return startMysteryTriageDrill(chosen, slot, target);
    }

    void quiesceLoopbackServersForTesting() {
        if (rapiscan1 != null) {
            rapiscan1.quiesceAndResetSilently();
        }
        if (rapiscan2 != null) {
            rapiscan2.quiesceAndResetSilently();
        }
    }

    private Map<String, Object> startMysteryTriageDrill(
            String chosen,
            int slot,
            SandboxRapiscanLoopbackServer target
    ) {
        List<Integer> acceptedCodes;
        boolean secRec;
        String rationale;
        switch (chosen) {
            case "medical_alarm" -> {
                acceptedCodes = List.of(3);
                secRec = true;
                rationale = "Medical Isotope (Code 3): Passenger vehicle carrying a recent radiopharmaceutical patient (Tc-99m/I-131). Confirm documentation during secondary screening.";
            }
            case "norm_eml" -> {
                acceptedCodes = List.of(4, 9999);
                secRec = false;
                rationale = "NORM / EML Non-Threat (Code 4 or 9999) — distributed naturally occurring radiation cleared by EML or verified as NORM.";
            }
            case "neutron_alarm" -> {
                acceptedCodes = List.of(1);
                secRec = true;
                rationale = "Contraband / SNM Alert (Code 1): Concurrent neutron + gamma detection requires immediate secondary inspection and supervisor escalation per SOP.";
            }
            default -> {
                acceptedCodes = List.of(1, 2, 5);
                secRec = true;
                rationale = "Gamma Alarm / High-Z Container Anomaly (Code 1, 2, or 5) — inspect telemetry, waveform, and secondary findings before release.";
            }
        }

        SandboxRtspCameraStreamer.VehicleProfile vehicleProfile =
                SandboxRtspCameraStreamer.resolveVehicleProfileForScenario(chosen);
        if (cameraStreamer != null && !target.isBusyOccupancy()) {
            cameraStreamer.triggerLaneTransit(slot, vehicleProfile, false);
        }
        target.injectScenarioAsync(chosen);

        String drillId = "mys-" + UUID.randomUUID().toString().substring(0, 8);
        synchronized (mysteryLock) {
            activeMysteryDrill = new MysteryDrillState(
                    drillId, chosen, slot, acceptedCodes, secRec, rationale, System.currentTimeMillis());
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put("scenario", "mystery_triage");
        res.put("drillId", drillId);
        res.put("laneSlot", slot);
        res.put("hidden", true);
        res.put("message", "Blind Mystery Alarm injected on DemoLane0" + slot
                + " — review live telemetry, video, and cargo indicators, adjudicate, then check your grade.");
        return res;
    }

    /**
     * Grades the trainee's chosen Disposition Code and Secondary Inspection status against
     * the currently active blind Mystery Alarm Triage Drill (strictly in-memory, zero DB/LMS).
     */
    public Map<String, Object> gradeMysteryTriage(
            String drillId,
            Integer chosenCode,
            String secondaryInspectionStatus
    ) {
        requireSandboxActive();
        MysteryDrillState drill;
        synchronized (mysteryLock) {
            drill = activeMysteryDrill;
            if (drill == null) {
                throw new IllegalStateException("No active Mystery Alarm Triage drill. Inject one first.");
            }
            if (drillId != null && !drillId.isBlank() && !drill.drillId().equals(drillId.trim())) {
                throw new IllegalArgumentException("Mystery drill ID mismatch; start a fresh drill.");
            }
            activeMysteryDrill = null;
        }
        if (chosenCode == null) {
            throw new IllegalArgumentException("adjudicationCode is required to grade the Mystery Alarm drill.");
        }
        boolean codeMatch = drill.acceptedCodes().contains(chosenCode);
        String normSec = secondaryInspectionStatus == null ? "" : secondaryInspectionStatus.trim().toUpperCase(Locale.ROOT);
        boolean performedSec = "REQUESTED".equals(normSec) || "COMPLETED".equals(normSec) || "REQUIRED".equals(normSec);
        boolean secondaryMatch = !drill.secondaryInspectionRecommended() || performedSec;
        boolean passed = codeMatch && secondaryMatch;
        mysteryDrillsCompleted.incrementAndGet();

        String sopOrg = "Standard Radiation Portal SOP";
        if (extensionsManager != null && extensionsManager.getSopPackManager() != null) {
            Object orgObj = extensionsManager.getSopPackManager().getSummaryJson().get("organizationName");
            if (orgObj != null && !String.valueOf(orgObj).isBlank()) {
                sopOrg = String.valueOf(orgObj);
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("drillId", drill.drillId());
        out.put("revealedScenario", drill.scenario());
        out.put("chosenCode", chosenCode);
        out.put("acceptedCodes", drill.acceptedCodes());
        out.put("codeMatch", codeMatch);
        out.put("secondaryInspectionRecommended", drill.secondaryInspectionRecommended());
        out.put("secondaryInspectionStatus", normSec.isEmpty() ? "NONE" : normSec);
        out.put("secondaryMatch", secondaryMatch);
        out.put("passed", passed);
        out.put("sopOrganization", sopOrg);
        out.put("rationale", drill.rationale());
        out.put("completedCount", mysteryDrillsCompleted.get());
        return out;
    }

    private LaneSystem findLoadedLaneByName(String name) {
        if (hub == null || hub.getModuleRegistry() == null || name == null) {
            return null;
        }
        var loaded = hub.getModuleRegistry().getLoadedModules(LaneSystem.class);
        if (loaded == null) {
            return null;
        }
        for (LaneSystem lane : loaded) {
            if (lane != null && !(lane instanceof MobileDetectorSystem)
                    && name.equalsIgnoreCase(lane.getName())) {
                return lane;
            }
        }
        return null;
    }

    public Map<String, Object> stageTrack(String rawTrack) throws Exception {
        requireSandboxActive();
        String track = rawTrack == null ? TRACK_OPERATOR : rawTrack.trim().toLowerCase(Locale.ROOT);
        if (!Set.of(TRACK_OPERATOR, TRACK_SUPERVISOR, TRACK_ADMINISTRATOR, TRACK_SPECIALTY).contains(track)) {
            throw new IllegalArgumentException("Unsupported training track: " + rawTrack);
        }

        synchronized (stageLock) {
            stagingInProgress = true;
            activeTrack = track;
            stageStatusMessage = "Staging " + track + " environment...";
            try {
                // Quiesce loopback Rapiscan servers silently BEFORE tearing down lanes so no
                // trailing GX or delayed clear_faults TCP frames race with datastream deletion.
                if (rapiscan1 != null) {
                    rapiscan1.quiesceAndResetSilently();
                }
                if (rapiscan2 != null) {
                    rapiscan2.quiesceAndResetSilently();
                }

                switch (track) {
                    case TRACK_ADMINISTRATOR -> {
                        removeAllLanes();
                        if (extensionsManager != null && extensionsManager.getCargoUffManager() != null) {
                            extensionsManager.getCargoUffManager().resetToDisabled();
                        }
                        stageStatusMessage = "Administrator blank-slate ready (0 lanes configured). Loopback Rapiscan 127.0.0.1:"
                                + getRapiscanPort1() + ", RS-350 127.0.0.1:" + getRs350Port()
                                + ", and RTSP 127.0.0.1:" + getRtspPort() + "/tutorial-cam are online.";
                    }
                    case TRACK_OPERATOR -> {
                        removeAllLanes();
                        enableSandboxUffSampleShare();
                        LaneSystem lane1 = ensureSandboxLaneLoaded(
                                "DemoLane01",
                                "demo-lane-01",
                                List.of("north-gate"),
                                35.9312,
                                -84.3100,
                                getRapiscanPort1(),
                                "/tutorial-cam",
                                true);
                        waitForRpmClientConnected(rapiscan1, 6_000L);
                        // Trigger one initial Gamma Alarm asynchronously so the Operator Queue has a live event ready
                        if (rapiscan1 != null && !rapiscan1.isBusyOccupancy()) {
                            if (cameraStreamer != null) {
                                cameraStreamer.triggerLaneTransit(1, false);
                            }
                            rapiscan1.injectScenarioAsync("gamma_alarm");
                        }
                        stageStatusMessage = "Gatehouse Operator track staged: "
                                + (lane1 != null ? lane1.getName() : "DemoLane01")
                                + " online with live radiation, RTSP video, OCR, and Cargo NII samples.";
                    }
                    case TRACK_SUPERVISOR -> {
                        removeAllLanes();
                        enableSandboxUffSampleShare();
                        LaneSystem lane1 = ensureSandboxLaneLoaded(
                                "DemoLane01",
                                "demo-lane-01",
                                List.of("north-gate"),
                                35.9312,
                                -84.3100,
                                getRapiscanPort1(),
                                "/tutorial-cam",
                                true);
                        LaneSystem lane2 = ensureSandboxLaneLoaded(
                                "DemoLane02",
                                "demo-lane-02",
                                List.of("south-gate"),
                                35.9288,
                                -84.3075,
                                getRapiscanPort2(),
                                "/tutorial-cam-2",
                                true);
                        waitForRpmClientConnected(rapiscan1, 6_000L);
                        waitForRpmClientConnected(rapiscan2, 6_000L);
                        seedSupervisorMultiCategoryDataset(lane1, lane2);
                        SubsystemHealthManager healthMgr = oscarModule != null
                                ? oscarModule.getSubsystemHealthManager()
                                : null;
                        if (healthMgr != null) {
                            healthMgr.seedSandboxSupervisorDemoHealth(lane1, lane2);
                        }
                        stageStatusMessage = "Supervisor & Analyst track staged: 2 Operational View lanes (`north-gate`, `south-gate`) with multi-category SNM/Medical/NORM/EML history and predictive health indicators.";
                    }
                    case TRACK_SPECIALTY -> {
                        enableSandboxUffSampleShare();
                        if (findLoadedLaneByName("DemoLane01") == null) {
                            LaneSystem lane1 = ensureSandboxLaneLoaded(
                                    "DemoLane01",
                                    "demo-lane-01",
                                    List.of("north-gate"),
                                    35.9312,
                                    -84.3100,
                                    getRapiscanPort1(),
                                    "/tutorial-cam",
                                    true);
                            if (lane1 != null) {
                                waitForRpmClientConnected(rapiscan1, 6_000L);
                            }
                        }
                        stageStatusMessage = "Specialty & Site Extensions track ready: DemoLane01, loopback WebRelay, RS-350, Cargo NII, and UPS drills available.";
                    }
                }
            } finally {
                stagingInProgress = false;
            }
        }
        return getSandboxActiveStatus();
    }

    private void ensureLocalUffSampleSharePopulated() {
        if (uffSharePopulated || workDir == null) {
            return;
        }
        synchronized (uffInitLock) {
            if (uffSharePopulated) {
                return;
            }
            try {
                this.uffShareDir = SandboxSampleAssets.populateLocalUffSampleShare(workDir);
                this.uffSharePopulated = true;
            } catch (Exception e) {
                log.debug("Unable to populate sandbox local UFF sample share: {}", e.getMessage());
            }
        }
    }

    private void enableSandboxUffSampleShare() {
        ensureLocalUffSampleSharePopulated();
        if (extensionsManager == null || extensionsManager.getCargoUffManager() == null || uffShareDir == null) {
            return;
        }
        try {
            extensionsManager.getCargoUffManager().updateConfig(
                    true,
                    "local",
                    "",
                    "",
                    uffShareDir.toString(),
                    "",
                    "",
                    null,
                    false,
                    120,
                    true);
        } catch (Exception e) {
            log.debug("Unable to pre-enable sandbox local UFF directory: {}", e.getMessage());
        }
    }

    private void removeAllLanes() {
        if (hub == null || hub.getModuleRegistry() == null) {
            return;
        }
        var reg = hub.getModuleRegistry();
        Map<String, LaneSystem> byId = new LinkedHashMap<>();
        Collection<LaneSystem> loadedLanes = reg.getLoadedModules(LaneSystem.class);
        if (loadedLanes != null) {
            for (LaneSystem lane : loadedLanes) {
                if (lane != null && lane.getLocalID() != null) {
                    byId.put(lane.getLocalID(), lane);
                }
            }
        }
        Collection<MobileDetectorSystem> loadedMobiles = reg.getLoadedModules(MobileDetectorSystem.class);
        if (loadedMobiles != null) {
            for (MobileDetectorSystem mobile : loadedMobiles) {
                if (mobile != null && mobile.getLocalID() != null) {
                    byId.putIfAbsent(mobile.getLocalID(), mobile);
                }
            }
        }

        // Phase 1: Stop every lane first so all TCP/RTSP/EventBus producers halt cleanly
        // before any database observations or datastreams are removed.
        for (Map.Entry<String, LaneSystem> entry : byId.entrySet()) {
            LaneSystem lane = entry.getValue();
            try {
                if (lane.isStarted()) {
                    reg.stopModule(entry.getKey());
                    lane.waitForState(ModuleEvent.ModuleState.STOPPED, 5_000L);
                }
            } catch (Exception e) {
                log.warn("Failed stopping sandbox lane {} before teardown: {}", lane.getName(), e.getMessage());
            }
        }

        // Phase 2: Destroy each stopped lane cleanly.
        for (Map.Entry<String, LaneSystem> entry : byId.entrySet()) {
            LaneSystem lane = entry.getValue();
            try {
                reg.destroyModule(entry.getKey());
            } catch (Exception e) {
                log.warn("Failed removing sandbox lane {}: {}", lane.getName(), e.getMessage());
            }
        }
    }

    private LaneSystem ensureSandboxLaneLoaded(
            String name,
            String uniqueId,
            List<String> views,
            double lat,
            double lon,
            int rpmPort,
            String camPath,
            boolean enableOcr
    ) throws Exception {
        if (hub == null || hub.getModuleRegistry() == null) {
            return null;
        }
        var reg = hub.getModuleRegistry();
        for (LaneSystem existing : reg.getLoadedModules(LaneSystem.class)) {
            if (uniqueId.equals(existing.getConfiguration().uniqueID)) {
                return existing;
            }
        }

        LaneConfig cfg = new LaneConfig();
        cfg.id = UUID.randomUUID().toString();
        cfg.moduleClass = LaneSystem.class.getCanonicalName();
        cfg.name = name;
        cfg.uniqueID = uniqueId;
        cfg.autoStart = true;
        cfg.autoDelete = true;
        cfg.operationalViewKeys = new ArrayList<>(views);

        PositionConfig.LLALocation loc = new PositionConfig.LLALocation();
        loc.lat = lat;
        loc.lon = lon;
        cfg.location = loc;

        RapiscanRPMConfig rpm = new RapiscanRPMConfig();
        rpm.remoteHost = "127.0.0.1";
        rpm.remotePort = rpmPort;
        rpm.emlConfig = new RapiscanRPMConfig.EMLConfig();
        rpm.emlConfig.emlEnabled = true;
        rpm.emlConfig.isCollimated = true;
        rpm.emlConfig.laneWidth = 4.8;

        cfg.laneOptionsConfig = new LaneOptionsConfig();
        cfg.laneOptionsConfig.rpmConfig = rpm;

        if (cameraStreamer != null && cameraStreamer.isRtspLive()) {
            CustomCameraConfig cam = new CustomCameraConfig();
            cam.remoteHost = "127.0.0.1:" + cameraStreamer.getRtspPort();
            cam.streamPath = camPath;
            cam.username = "";
            cam.password = "";
            cfg.laneOptionsConfig.ffmpegConfig = new ArrayList<>(List.of(cam));
        }

        cfg.ocrConfig = new OcrConfig();
        cfg.ocrConfig.enabled = enableOcr && (cameraStreamer != null && cameraStreamer.isRtspLive());
        cfg.ocrConfig.alarmsOnly = false;
        cfg.ocrConfig.framesPerVideo = 4;

        var loaded = (LaneSystem) reg.loadModule(cfg);
        if (!loaded.isStarted()) {
            reg.startModule(cfg.id);
        }
        loaded.waitForState(ModuleEvent.ModuleState.STARTED, 10_000L);
        return loaded;
    }

    private static void waitForRpmClientConnected(SandboxRapiscanLoopbackServer server, long timeoutMs) {
        if (server == null) {
            return;
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (server.getConnectedClientCount() > 0) {
                return;
            }
            try {
                Thread.sleep(120L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void seedSupervisorMultiCategoryDataset(LaneSystem lane1, LaneSystem lane2) {
        if (lane1 == null || rapiscan1 == null) {
            return;
        }
        try {
            // Inject rapid deterministic passes on Lane 1 & Lane 2, then submit structured adjudications
            // so UpSet SNM / Medical / NORM charts and Multi-Pass Vehicle Incident search are populated!
            int beforeCount = countTotalOccupancies();
            if (cameraStreamer != null) {
                cameraStreamer.triggerLaneTransit(1, false);
                cameraStreamer.triggerLaneTransit(2, false);
            }
            rapiscan1.injectScenarioAsync("gamma_alarm");
            if (rapiscan2 != null) {
                rapiscan2.injectScenarioAsync("neutron_alarm");
            }
            waitForOccupancyCountAtLeast(beforeCount + 2, 10_000L);

            int secondBase = countTotalOccupancies();
            if (cameraStreamer != null) {
                cameraStreamer.triggerLaneTransit(1, SandboxRtspCameraStreamer.VehicleProfile.BULK_CARGO_NORM, false);
                cameraStreamer.triggerLaneTransit(2, SandboxRtspCameraStreamer.VehicleProfile.CONTAINER_TRUCK, false);
            }
            rapiscan1.injectScenarioAsync("norm_eml");
            if (rapiscan2 != null) {
                rapiscan2.injectScenarioAsync("gamma_neutron_alarm");
            }
            waitForOccupancyCountAtLeast(secondBase + 2, 10_000L);

            // Adjudicate the un-adjudicated alarms with SNM (U-235 + Cs-137), SNM (Pu), and Medical (Tc-99m)
            // plus multi-pass container ID SCFU8572724 across both gates!
            IObsSystemDatabase db = hub.getDatabaseRegistry().getFederatedDatabase();
            IdEncoder obsEncoder = hub.getIdEncoders().getObsIdEncoder();
            List<UnadjudicatedAlarmRef> pending = findUnadjudicatedAlarms(db, obsEncoder);

            List<String> idx0FilePaths = seedSupervisorSampleN42Attachment();

            int idx = 0;
            for (UnadjudicatedAlarmRef ref : pending) {
                LaneSystem owner = (lane2 != null
                        && (ref.systemUid.contains("demo-lane-02") || ref.systemUid.contains("tutorial-lane-02")))
                        ? lane2
                        : lane1;
                if (idx == 0) {
                    submitSeededAdjudication(
                            owner,
                            ref.encodedObsId,
                            1,
                            List.of("U-235", "Cs-137"),
                            Adjudication.SecondaryInspectionStatus.COMPLETED,
                            idx0FilePaths,
                            TrainingSandboxEnvironment.CONTAINER_1,
                            "Training seed: Confirmed shielded SNM + Industrial co-occurrence at North Gate.");
                } else if (idx == 1) {
                    submitSeededAdjudication(
                            owner,
                            ref.encodedObsId,
                            1,
                            List.of("Pu"),
                            Adjudication.SecondaryInspectionStatus.COMPLETED,
                            List.of(),
                            TrainingSandboxEnvironment.CONTAINER_1,
                            "Training seed: Secondary gate confirmation pass for multi-pass vehicle correlation.");
                } else if (idx == 2) {
                    submitSeededAdjudication(
                            owner,
                            ref.encodedObsId,
                            3,
                            List.of("Tc"),
                            Adjudication.SecondaryInspectionStatus.COMPLETED,
                            List.of(),
                            TrainingSandboxEnvironment.PLATE_2,
                            "Training seed: Verified radiopharmaceutical outpatient passenger.");
                }
                idx++;
            }

            // Leave 2 fresh un-adjudicated alarms (1 on DemoLane01/north-gate, 1 on DemoLane02/south-gate)
            // so Bulk Adjudication (Lab 2.2) and priority queue demos have >= 2 live alarms ready
            if (cameraStreamer != null) {
                cameraStreamer.triggerLaneTransit(1, false);
                if (rapiscan2 != null) {
                    cameraStreamer.triggerLaneTransit(2, false);
                }
            }
            rapiscan1.injectScenarioAsync("gamma_alarm");
            if (rapiscan2 != null) {
                rapiscan2.injectScenarioAsync("gamma_alarm");
            }
        } catch (Exception e) {
            log.debug("Supervisor dataset seeding completed with warning: {}", e.getMessage());
        }
    }

    private List<String> seedSupervisorSampleN42Attachment() {
        if (oscarModule == null || oscarModule.getBucketService() == null
                || oscarModule.getBucketService().getBucketStore() == null) {
            return List.of();
        }
        try {
            IBucketStore store = oscarModule.getBucketService().getBucketStore();
            if (!store.bucketExists(Constants.ADJUDICATION_BUCKET)) {
                store.createBucket(Constants.ADJUDICATION_BUCKET);
            }
            String key = "sandbox-seed-cs137-co60.n42";
            byte[] n42Bytes = SandboxSampleAssets.buildSampleN42Xml().getBytes(StandardCharsets.UTF_8);
            store.putObject(
                    Constants.ADJUDICATION_BUCKET,
                    key,
                    new ByteArrayInputStream(n42Bytes),
                    Map.of("Content-Type", "application/xml"));
            String relUri = store.getRelativeResourceURI(Constants.ADJUDICATION_BUCKET, key);
            if (relUri != null && !relUri.isBlank()) {
                return List.of(relUri);
            }
            return List.of(Constants.ADJUDICATION_BUCKET + "/" + key);
        } catch (Exception e) {
            log.debug("Failed seeding sandbox .n42 spectrum attachment: {}", e.getMessage());
            return List.of();
        }
    }

    private record UnadjudicatedAlarmRef(String encodedObsId, String systemUid) {}

    private List<UnadjudicatedAlarmRef> findUnadjudicatedAlarms(IObsSystemDatabase db, IdEncoder obsEncoder) {
        List<UnadjudicatedAlarmRef> list = new ArrayList<>();
        if (db == null || db.getObservationStore() == null || obsEncoder == null) {
            return list;
        }
        var obsStore = db.getObservationStore();
        try (var entries = obsStore.selectEntries(new ObsFilter.Builder()
                .withDataStreams(new DataStreamFilter.Builder()
                        .withObservedProperties(RADHelper.getRadUri("Occupancy"))
                        .build())
                .build())) {
            entries.forEach(entry -> {
                IObsData obs = entry.getValue();
                IDataStreamInfo ds = obsStore.getDataStreams().get(new DataStreamKey(obs.getDataStreamID()));
                if (ds == null) {
                    return;
                }
                Occupancy occ = OccupancyExtended.readOccupancy(ds.getRecordStructure(), obs.getResult());
                if ((occ.hasGammaAlarm() || occ.hasNeutronAlarm())
                        && (occ.getAdjudicatedIds() == null || occ.getAdjudicatedIds().isEmpty())) {
                    list.add(new UnadjudicatedAlarmRef(
                            obsEncoder.encodeID(entry.getKey()),
                            ds.getSystemID() != null ? ds.getSystemID().getUniqueID() : ""));
                }
            });
        }
        return list;
    }

    private void submitSeededAdjudication(
            LaneSystem lane,
            String encodedObsId,
            int code,
            List<String> isotopes,
            Adjudication.SecondaryInspectionStatus secStatus,
            List<String> filePaths,
            String vehicleId,
            String feedback
    ) {
        if (lane == null || lane.getCommandInputs() == null) {
            return;
        }
        var ctrl = lane.getCommandInputs().get(AdjudicationControl.NAME);
        if (!(ctrl instanceof AdjudicationControl adjControl)) {
            return;
        }
        try {
            Adjudication adj = new Adjudication.Builder()
                    .adjudicationCode(code)
                    .isotopes(isotopes)
                    .secondaryInspectionStatus(secStatus)
                    .filePaths(filePaths != null ? filePaths : List.of())
                    .occupancyObsId(encodedObsId)
                    .vehicleId(vehicleId)
                    .feedback(feedback)
                    .build();
            IObsSystemDatabase db = hub != null && hub.getDatabaseRegistry() != null
                    ? hub.getDatabaseRegistry().getFederatedDatabase()
                    : null;
            CommandStreamTransactionHandler cmdTxn = null;
            if (db != null && hub.getEventBus() != null) {
                var sysTxnHandler = new SystemDatabaseTransactionHandler(hub.getEventBus(), db);
                cmdTxn = sysTxnHandler.getCommandStreamHandler(
                        lane.getUniqueIdentifier(), AdjudicationControl.NAME);
            }
            if (cmdTxn != null) {
                CommandData cmd = new CommandData.Builder()
                        .withSender("sandbox-supervisor")
                        .withCommandStream(cmdTxn.getCommandStreamKey().getInternalID())
                        .withParams(Adjudication.fromAdjudication(adj))
                        .build();
                cmdTxn.submitCommand(
                        commandSeq.incrementAndGet(),
                        cmd,
                        10,
                        TimeUnit.SECONDS).get(10, TimeUnit.SECONDS);
            } else {
                CommandData cmd = new CommandData.Builder()
                        .withId(org.sensorhub.api.common.BigId.fromLong(0, commandSeq.incrementAndGet()))
                        .withCommandStream(BigIdHelper.zeroBigId())
                        .withSender("sandbox-supervisor")
                        .withParams(Adjudication.fromAdjudication(adj))
                        .build();
                adjControl.submitCommand(cmd).get(5, TimeUnit.SECONDS);
            }
        } catch (Exception e) {
            log.debug("Seeded adjudication skipped: {}", e.getMessage());
        }
    }

    private static final class BigIdHelper {
        static org.sensorhub.api.common.BigId zeroBigId() {
            return org.sensorhub.api.common.BigId.fromLong(0, 1L);
        }
    }

    private int countTotalOccupancies() {
        try {
            IObsSystemDatabase db = hub.getDatabaseRegistry().getFederatedDatabase();
            if (db == null || db.getObservationStore() == null) {
                return 0;
            }
            return (int) db.getObservationStore().countMatchingEntries(new ObsFilter.Builder()
                    .withDataStreams(new DataStreamFilter.Builder()
                            .withObservedProperties(RADHelper.getRadUri("Occupancy"))
                            .build())
                    .build());
        } catch (Exception e) {
            return 0;
        }
    }

    private void waitForOccupancyCountAtLeast(int target, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (countTotalOccupancies() >= target) {
                return;
            }
            try {
                Thread.sleep(200L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Computes live, outcome-based verification metrics directly from OSCAR's real
     * module registry, federated observation store, command status store, bucket store,
     * and runtime extensions manager so the Training Coach auto-verifies real actions.
     */
    public Map<String, Object> buildVerificationSnapshot() {
        Map<String, Object> v = new LinkedHashMap<>();
        int configuredLanes = 0;
        int startedLanes = 0;
        int lanesWithCamera = 0;
        int lanesWithOcr = 0;
        int webRelayConfigured = 0;
        int webRelayOnline = 0;
        int mobileDetectorCount = 0;
        int onlineMobileDetectorCount = 0;
        Set<MobileDetectorSystem> seenMobile = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        Set<String> viewKeys = new HashSet<>();

        if (hub != null && hub.getModuleRegistry() != null) {
            Collection<MobileDetectorSystem> directMobiles =
                    hub.getModuleRegistry().getLoadedModules(MobileDetectorSystem.class);
            if (directMobiles != null) {
                for (MobileDetectorSystem mobile : directMobiles) {
                    if (mobile != null && seenMobile.add(mobile)) {
                        mobileDetectorCount++;
                        if (mobile.isStarted()) {
                            onlineMobileDetectorCount++;
                        }
                    }
                }
            }
            Collection<LaneSystem> loadedLanes = hub.getModuleRegistry().getLoadedModules(LaneSystem.class);
            if (loadedLanes != null) {
                for (LaneSystem lane : loadedLanes) {
                    if (lane == null) {
                        continue;
                    }
                    configuredLanes++;
                    if (lane.isStarted()) {
                        startedLanes++;
                    }
                    if (lane instanceof MobileDetectorSystem mobile && seenMobile.add(mobile)) {
                        mobileDetectorCount++;
                        if (mobile.isStarted()) {
                            onlineMobileDetectorCount++;
                        }
                    }
                    LaneConfig lcfg = lane.getConfiguration();
                    if (lcfg != null) {
                        if (lcfg.laneOptionsConfig != null
                                && lcfg.laneOptionsConfig.ffmpegConfig != null
                                && !lcfg.laneOptionsConfig.ffmpegConfig.isEmpty()) {
                            lanesWithCamera++;
                        }
                        if (lcfg.ocrConfig != null && lcfg.ocrConfig.enabled) {
                            lanesWithOcr++;
                        }
                        if (lcfg.webRelayConfig != null && lcfg.webRelayConfig.enabled) {
                            webRelayConfigured++;
                            var wrCtrl = lane.getWebRelayController();
                            if (wrCtrl != null && wrCtrl.getStatusSnapshot().primaryState().online()) {
                                webRelayOnline++;
                            }
                        }
                        if (lcfg.operationalViewKeys != null) {
                            viewKeys.addAll(lcfg.operationalViewKeys);
                        }
                    }
                }
            }
        }

        long totalOccupancies = 0;
        long gammaAlarms = 0;
        long neutronAlarms = 0;
        long code9999Count = 0;
        long code9998Count = 0;
        long operatorAdjudicatedCount = 0;
        long adjudicatedWithIsotopeOrFileCount = 0;
        long adjudicatedWithVehicleIdCount = 0;
        Map<String, Integer> vehiclePassCounts = new HashMap<>();

        try {
            IObsSystemDatabase db = hub != null && hub.getDatabaseRegistry() != null
                    ? hub.getDatabaseRegistry().getFederatedDatabase()
                    : null;
            if (db != null && db.getObservationStore() != null) {
                var obsStore = db.getObservationStore();
                List<IObsData> list;
                try (var obsStream = obsStore.select(new ObsFilter.Builder()
                        .withDataStreams(new DataStreamFilter.Builder()
                                .withObservedProperties(RADHelper.getRadUri("Occupancy"))
                                .build())
                        .build())) {
                    list = obsStream.toList();
                }
                for (IObsData obs : list) {
                    IDataStreamInfo ds = obsStore.getDataStreams().get(new DataStreamKey(obs.getDataStreamID()));
                    if (ds == null) {
                        continue;
                    }
                    Occupancy occ = OccupancyExtended.readOccupancy(ds.getRecordStructure(), obs.getResult());
                    if (occ == null) {
                        continue;
                    }
                    totalOccupancies++;
                    if (occ.hasGammaAlarm()) {
                        gammaAlarms++;
                    }
                    if (occ.hasNeutronAlarm()) {
                        neutronAlarms++;
                    }
                    if (occ.getAdjudicatedIds() != null) {
                        boolean has9999 = occ.getAdjudicatedIds().contains(Adjudication.EML_NON_THREAT_MARKER)
                                || occ.getAdjudicatedIds().contains("code:9999");
                        boolean has9998 = occ.getAdjudicatedIds().contains(Adjudication.EXTENDED_OCCUPANCY_GAMMA_MARKER)
                                || occ.getAdjudicatedIds().contains("code:9998");
                        if (has9999) {
                            code9999Count++;
                        }
                        if (has9998) {
                            code9998Count++;
                        }
                        boolean humanAdj = occ.getAdjudicatedIds().stream()
                                .anyMatch(id -> id != null && !id.isBlank() && !Adjudication.isSyntheticMarker(id));
                        if (humanAdj) {
                            operatorAdjudicatedCount++;
                        }
                    }
                }
            }

            if (db != null && db.getCommandStatusStore() != null) {
                var statuses = db.getCommandStatusStore().select(new CommandStatusFilter.Builder()
                        .withStatus(ICommandStatus.CommandStatusCode.COMPLETED)
                        .build()).toList();
                for (ICommandStatus st : statuses) {
                    if (st.getResult() == null || st.getResult().getInlineRecords() == null) {
                        continue;
                    }
                    for (var rec : st.getResult().getInlineRecords()) {
                        if (rec == null || rec.getAtomCount() < 6) {
                            continue;
                        }
                        try {
                            String sender = rec.getStringValue(0);
                            if ("EML".equalsIgnoreCase(sender) || "AUTO".equalsIgnoreCase(sender)) {
                                continue;
                            }
                            int isoCount = rec.getIntValue(3);
                            int secIdx = 4 + Math.max(0, isoCount);
                            int fileCount = rec.getIntValue(secIdx + 1);
                            int vehIdx = secIdx + 2 + Math.max(0, fileCount) + 1;
                            if (isoCount > 0 || fileCount > 0) {
                                adjudicatedWithIsotopeOrFileCount++;
                            }
                            if (vehIdx < rec.getAtomCount()) {
                                String rawVeh = rec.getStringValue(vehIdx);
                                String normVeh = VehicleIncidentAggregator.normalizeVehicleId(rawVeh);
                                if (!normVeh.isEmpty()) {
                                    adjudicatedWithVehicleIdCount++;
                                    vehiclePassCounts.merge(normVeh, 1, Integer::sum);
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.debug("Verification snapshot query partial: {}", e.getMessage());
        }

        int multiPassVehicles = (int) vehiclePassCounts.values().stream().filter(c -> c >= 2).count();

        int generatedReports = 0;
        int uploadedAdjFiles = 0;
        try {
            if (oscarModule != null && oscarModule.getBucketService() != null
                    && oscarModule.getBucketService().getBucketStore() != null) {
                var store = oscarModule.getBucketService().getBucketStore();
                if (store.bucketExists(Constants.REPORT_BUCKET)) {
                    generatedReports = countBucketObjectsBounded(store, Constants.REPORT_BUCKET, Objects::nonNull);
                }
                if (store.bucketExists(Constants.ADJUDICATION_BUCKET)) {
                    uploadedAdjFiles = countBucketObjectsBounded(store, Constants.ADJUDICATION_BUCKET,
                            k -> k != null && (k.endsWith(".n42") || k.endsWith(".uff") || k.endsWith(".uffref.json")));
                }
            }
        } catch (Exception ignored) {
        }

        boolean offlineMapActive = false;
        boolean policyPackActive = false;
        boolean sopPackActive = false;
        boolean uffEnabled = false;
        int uffIndexedCount = 0;
        if (extensionsManager != null) {
            try {
                Map<String, Object> mapInfo = extensionsManager.getOfflineMapManager().getPublicActiveMapInfo("/sensorhub/oscar/extensions");
                offlineMapActive = Boolean.TRUE.equals(mapInfo.get("active"));
            } catch (Exception ignored) {
            }
            try {
                Map<String, Object> polInfo = extensionsManager.getPolicyPackManager().getStatus(List.of());
                policyPackActive = Boolean.TRUE.equals(polInfo.get("customActive"));
            } catch (Exception ignored) {
            }
            try {
                sopPackActive = extensionsManager.getSopPackManager().isCustomActive();
            } catch (Exception ignored) {
            }
            try {
                Map<String, Object> uffInfo = extensionsManager.getCargoUffManager().getPublicActiveInfo();
                uffEnabled = Boolean.TRUE.equals(uffInfo.get("enabled"));
                Object ic = uffInfo.get("indexedCount");
                if (ic instanceof Number n) {
                    uffIndexedCount = n.intValue();
                }
            } catch (Exception ignored) {
            }
        }

        boolean activeFaultOrTamper = (rapiscan1 != null && rapiscan1.hasActiveFaultOrTamper())
                || (rapiscan2 != null && rapiscan2.hasActiveFaultOrTamper());

        int practiceUserOrTokenCount = countPracticeUsersAndTokens();
        int healthActiveIndicatorCount = 0;
        int healthAcknowledgedCount = 0;
        if (oscarModule != null && oscarModule.getSubsystemHealthManager() != null) {
            int[] counts = oscarModule.getSubsystemHealthManager().getSandboxIndicatorCounts();
            healthActiveIndicatorCount = counts[0];
            healthAcknowledgedCount = counts[1];
        }
        boolean upsConfigured = upsDrillTriggered || simulatedUpsStatus != null;

        v.put("configuredLaneCount", configuredLanes);
        v.put("onlineLaneCount", startedLanes);
        v.put("lanesWithCameraCount", lanesWithCamera);
        v.put("lanesWithOcrCount", lanesWithOcr);
        v.put("operationalViewCount", viewKeys.size());
        v.put("operationalViews", viewKeys.stream().sorted().toList());
        v.put("totalOccupancies", totalOccupancies);
        v.put("gammaAlarmCount", gammaAlarms);
        v.put("neutronAlarmCount", neutronAlarms);
        v.put("emlCode9999Count", code9999Count);
        v.put("extendedCode9998Count", code9998Count);
        v.put("activeFaultOrTamper", activeFaultOrTamper);
        v.put("operatorAdjudicatedCount", operatorAdjudicatedCount);
        v.put("adjudicatedWithEvidenceCount", adjudicatedWithIsotopeOrFileCount + uploadedAdjFiles);
        v.put("adjudicatedWithVehicleIdCount", adjudicatedWithVehicleIdCount);
        v.put("multiPassVehicleCount", multiPassVehicles);
        v.put("generatedReportCount", generatedReports);
        v.put("offlineMapActive", offlineMapActive);
        v.put("policyPackActive", policyPackActive);
        v.put("sopPackActive", sopPackActive);
        v.put("cargoUffEnabled", uffEnabled);
        v.put("cargoUffIndexedCount", uffIndexedCount);
        v.put("webRelayConfiguredCount", webRelayConfigured);
        v.put("webRelayOnlineCount", webRelayOnline);
        v.put("mobileDetectorCount", mobileDetectorCount);
        v.put("onlineMobileDetectorCount", onlineMobileDetectorCount);
        v.put("mobileDetectorConfigured", onlineMobileDetectorCount > 0);
        v.put("practiceUserOrTokenCount", practiceUserOrTokenCount);
        v.put("upsConfigured", upsConfigured);
        v.put("upsDrillTriggered", upsDrillTriggered);
        v.put("simulatedUpsState", simulatedUpsState);
        v.put("healthActiveIndicatorCount", healthActiveIndicatorCount);
        v.put("healthAcknowledgedCount", healthAcknowledgedCount);
        v.put("mysteryDrillsCompletedCount", mysteryDrillsCompleted.get());
        v.put("mysteryDrillActive", activeMysteryDrill != null);
        return v;
    }

    private Set<String> snapshotLocalUserIds() {
        Set<String> ids = new HashSet<>();
        try {
            ISecurityManager sm = hub != null ? hub.getSecurityManager() : null;
            IUserRegistry reg = sm != null ? sm.getUserRegistry() : null;
            if (reg != null) {
                for (IUserInfo u : reg.values()) {
                    if (u != null && u.getId() != null && !u.getId().isBlank()) {
                        ids.add(u.getId().trim().toLowerCase(Locale.ROOT));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return Set.copyOf(ids);
    }

    private int countPracticeUsersAndTokens() {
        OscarIdentityStore idStore = hub != null ? BasicSessionAuthenticator.activeIdentityStoreForHub(hub) : null;
        return countPracticeUsersAndTokens(idStore);
    }

    int countPracticeUsersAndTokens(OscarIdentityStore idStore) {
        int count = 0;
        try {
            Set<String> excludedIds = new HashSet<>(initialLocalUserIds != null ? initialLocalUserIds : Set.of());
            excludedIds.add("@academy-system");
            String academyOwner = TrainingSandboxEnvironment.getAcademyOwner();
            if (academyOwner != null && !academyOwner.isBlank()) {
                excludedIds.add(academyOwner.trim().toLowerCase(Locale.ROOT));
            }

            Map<String, String> authSourceByLowerUser = new HashMap<>();
            if (idStore != null) {
                List<OscarIdentityStore.UserProfileRecord> humanUsers = idStore.listHumanUsers();
                if (humanUsers != null) {
                    for (OscarIdentityStore.UserProfileRecord rec : humanUsers) {
                        if (rec != null && rec.userId != null && !rec.userId.isBlank() && rec.authSource != null) {
                            authSourceByLowerUser.put(rec.userId.trim().toLowerCase(Locale.ROOT), rec.authSource);
                        }
                    }
                }
            }

            ISecurityManager sm = hub != null ? hub.getSecurityManager() : null;
            IUserRegistry reg = sm != null ? sm.getUserRegistry() : null;
            if (reg != null) {
                for (IUserInfo u : reg.values()) {
                    if (u == null || u.getId() == null || u.getId().isBlank()) {
                        continue;
                    }
                    String rawId = u.getId().trim();
                    String normId = rawId.toLowerCase(Locale.ROOT);
                    if (excludedIds.contains(normId)) {
                        continue;
                    }
                    String authSource = authSourceByLowerUser.get(normId);
                    if (authSource == null && idStore != null) {
                        OscarIdentityStore.UserProfileRecord prof = idStore.getProfile(rawId);
                        if (prof == null) {
                            prof = idStore.getProfile(normId);
                        }
                        if (prof != null) {
                            authSource = prof.authSource;
                        }
                    }
                    if (isExcludedExternalSsoAuthSource(authSource)) {
                        continue;
                    }
                    count++;
                }
            }
            if (idStore != null) {
                var fedTokens = idStore.listFederationTokens();
                if (fedTokens != null) {
                    count += fedTokens.size();
                }
                var mobTokens = idStore.listMobileTokens();
                if (mobTokens != null) {
                    count += mobTokens.size();
                }
            }
        } catch (Exception ignored) {
        }
        return count;
    }

    static boolean isExcludedExternalSsoAuthSource(String authSource) {
        if (authSource == null || authSource.isBlank()) {
            return false;
        }
        if (OscarIdentityStore.isExternalSsoAuthSource(authSource)) {
            return true;
        }
        String norm = authSource.trim().toLowerCase(Locale.ROOT);
        return "trusted-header".equals(norm)
                || "oidc".equals(norm)
                || "academy".equals(norm)
                || "header".equals(norm);
    }

    /**
     * Generates a crisp 1-page vector PDF Training Completion Checklist using
     * Apache PDFBox 3 + embedded Noto Sans so trainees or supervisors can save an
     * offline training record before the ephemeral sandbox is flushed.
     */
    public byte[] renderCompletionCertificatePdf(
            String traineeName,
            List<CompletedLabRecord> completedLabs
    ) throws IOException {
        return renderCompletionCertificatePdf(traineeName, null, completedLabs);
    }

    /**
     * Generates a crisp 1-page vector PDF Training Completion Checklist with live OSCAR
     * version resolution, Academy owner / authenticated-user trainee name fallback, and
     * clean Markdown backtick stripping on all lab titles.
     */
    public byte[] renderCompletionCertificatePdf(
            String traineeName,
            String authenticatedUser,
            List<CompletedLabRecord> completedLabs
    ) throws IOException {
        return buildCompletionCertificateReceipt(traineeName, authenticatedUser, completedLabs).pdfBytes();
    }

    /**
     * Builds the canonical PDFBox Training Completion Record alongside a tamper-evident
     * SHA-256 verification digest and JSON provenance receipt. Uses Noto-Sans-safe
     * canonical English lab titles when non-Latin/non-European scripts (e.g., zh/hi/ar/bn/ur)
     * are submitted so PDFBox never produces {@code ???????} placeholders while keeping the
     * JAR free of 25+ MiB CJK/Indic/Arabic fonts.
     */
    public CertificateReceipt buildCompletionCertificateReceipt(
            String traineeName,
            String authenticatedUser,
            List<CompletedLabRecord> completedLabs
    ) throws IOException {
        return buildCompletionCertificateReceipt(traineeName, authenticatedUser, completedLabs, 0);
    }

    /**
     * Builds the canonical PDFBox Training Completion Record alongside a tamper-evident
     * SHA-256 verification digest and JSON provenance receipt. Uses Noto-Sans-safe
     * canonical English lab titles when non-Latin/non-European scripts (e.g., zh/hi/ar/bn/ur)
     * are submitted so PDFBox never produces {@code ???????} placeholders while keeping the
     * JAR free of 25+ MiB CJK/Indic/Arabic fonts.
     */
    public CertificateReceipt buildCompletionCertificateReceipt(
            String traineeName,
            String authenticatedUser,
            List<CompletedLabRecord> completedLabs,
            int totalVisibleLabs
    ) throws IOException {
        String rawTrainee = resolveTraineeName(traineeName, authenticatedUser).replace("`", "").trim();
        String safeTrainee = isPdfBoxNotoSansSafe(rawTrainee) ? rawTrainee : "OSCAR Trainee";
        if (safeTrainee.isEmpty()) {
            safeTrainee = "OSCAR Trainee";
        }
        String liveVersion = resolveLiveOscarVersion();
        String recordTitle = "OSCAR " + liveVersion + " Hands-On Training Completion Record";
        List<CompletedLabRecord> rows = completedLabs == null
                ? List.of()
                : completedLabs.stream().filter(Objects::nonNull).toList();
        String nodeId = (oscarModule != null && oscarModule.getConfiguration() != null
                && oscarModule.getConfiguration().nodeId != null)
                ? oscarModule.getConfiguration().nodeId
                : "oscar-sandbox";

        Map<String, Object> snap = buildVerificationSnapshot();
        long verifiedLabs = rows.stream()
                .filter(r -> "verified".equalsIgnoreCase(r.status()))
                .count();
        long manualLabs = rows.stream()
                .filter(r -> "completed".equalsIgnoreCase(r.status()))
                .count();
        long completedLabCount = verifiedLabs + manualLabs;
        int visibleLabCount = totalVisibleLabs > 0
                ? Math.max(totalVisibleLabs, rows.size())
                : Math.max(rows.size(), 1);
        long serverVerifiedSignals = countServerVerifiedLabs(rows, snap);

        String orgSopName = "Standard Radiation Portal SOP (Default)";
        String orgSopRevision = "1.0";
        String trainingFlowSummary = "Standard 23-lab curriculum";
        if (extensionsManager != null && extensionsManager.getSopPackManager() != null) {
            try {
                Map<String, Object> sopSummary = extensionsManager.getSopPackManager().getSummaryJson();
                String candidateOrg = sanitizePdfLabText(String.valueOf(sopSummary.getOrDefault("organizationName", orgSopName)));
                if (isPdfBoxNotoSansSafe(candidateOrg) && !"-".equals(candidateOrg)) {
                    orgSopName = candidateOrg;
                }
                String candidateRev = sanitizePdfLabText(String.valueOf(sopSummary.getOrDefault("revision", orgSopRevision)));
                if (isPdfBoxNotoSansSafe(candidateRev) && !"-".equals(candidateRev)) {
                    orgSopRevision = candidateRev;
                }
                if (Boolean.TRUE.equals(sopSummary.get("trainingFlowCustomized"))) {
                    Object hidden = sopSummary.getOrDefault("hiddenLabCount", 0);
                    Object promoted = sopSummary.getOrDefault("promotedLabCount", 0);
                    trainingFlowSummary = "Custom SOP flow (" + hidden + " hidden, " + promoted + " promoted)";
                }
            } catch (Exception ignored) {
            }
        }

        Instant startedAt = Instant.ofEpochSecond(TrainingSandboxEnvironment.getStartedEpochSeconds());
        Instant now = Instant.now();

        List<List<String>> tableRows = new ArrayList<>();
        StringBuilder digestInput = new StringBuilder(512);
        digestInput.append("oscar=").append(liveVersion)
                .append("|node=").append(nodeId)
                .append("|trainee=").append(safeTrainee)
                .append("|started=").append(startedAt.getEpochSecond())
                .append("|generated=").append(now.getEpochSecond())
                .append("|verified=").append(verifiedLabs).append('/').append(visibleLabCount)
                .append("|serverCrossChecked=").append(serverVerifiedSignals)
                .append("|sop=").append(orgSopName).append('@').append(orgSopRevision)
                .append("|occ=").append(snap.getOrDefault("totalOccupancies", 0))
                .append("|adj=").append(snap.getOrDefault("operatorAdjudicatedCount", 0))
                .append("|rep=").append(snap.getOrDefault("generatedReportCount", 0));

        if (rows.isEmpty()) {
            tableRows.add(List.of(
                    formatPdfTrackLabel(activeTrack),
                    "SANDBOX-SESSION",
                    "Interactive Sandbox Exploration",
                    "COMPLETED"));
            digestInput.append("|row=SANDBOX-SESSION:COMPLETED");
        } else {
            for (CompletedLabRecord r : rows) {
                String trackCell = formatPdfTrackLabel(r.trackId());
                String labIdCell = sanitizePdfTrackOrId(r.labId());
                String canonicalKey = sanitizePdfTrackOrId(r.effectiveCanonicalId());
                String titleCell = resolvePdfSafeLabTitle(canonicalKey, r.labTitle());
                String statusCell = sanitizePdfStatus(r.status());
                tableRows.add(List.of(trackCell, labIdCell, titleCell, statusCell));
                digestInput.append("|row=").append(labIdCell).append(':').append(statusCell);
            }
        }

        String sha256Digest = computeSha256Hex(digestInput.toString());
        String shortDigest = sha256Digest.substring(0, 16);

        ByteArrayOutputStream out = new ByteArrayOutputStream(32_768);
        try (PdfDocumentBuilder pdf = new PdfDocumentBuilder(
                recordTitle,
                nodeId,
                PdfDocumentBuilder.Orientation.PORTRAIT)) {

            pdf.drawReportBanner(new PdfDocumentBuilder.HeaderMetadata(
                    recordTitle,
                    nodeId,
                    "Trainee: " + safeTrainee + "  |  SOP: " + orgSopName + " (rev " + orgSopRevision + ")",
                    TrainingSandboxEnvironment.WATERMARK_TEXT + "  |  SHA-256: " + shortDigest,
                    startedAt,
                    now
            ));

            String completedLabsSubtitle;
            if (manualLabs > 0) {
                completedLabsSubtitle = verifiedLabs + " auto-verified | " + manualLabs + " completed";
            } else if (serverVerifiedSignals > 0) {
                completedLabsSubtitle = verifiedLabs + " auto-verified | " + serverVerifiedSignals + " server-checked";
            } else if (verifiedLabs > 0) {
                completedLabsSubtitle = verifiedLabs + " auto-verified";
            } else {
                completedLabsSubtitle = trainingFlowSummary;
            }

            pdf.drawKpiCards(List.of(
                    new PdfDocumentBuilder.KpiCard(
                            "Completed Labs",
                            completedLabCount + " / " + visibleLabCount,
                            completedLabsSubtitle,
                            PdfDocumentBuilder.ACCENT_GREEN),
                    new PdfDocumentBuilder.KpiCard(
                            "Practice Occupancies",
                            String.valueOf(snap.getOrDefault("totalOccupancies", 0)),
                            "Loopback Rapiscan + RTSP",
                            PdfDocumentBuilder.ACCENT_SKY),
                    new PdfDocumentBuilder.KpiCard(
                            "Adjudications",
                            String.valueOf(snap.getOrDefault("operatorAdjudicatedCount", 0)),
                            "Code 9999: " + snap.getOrDefault("emlCode9999Count", 0)
                                    + " | 9998: " + snap.getOrDefault("extendedCode9998Count", 0),
                            PdfDocumentBuilder.ACCENT_BLUE),
                    new PdfDocumentBuilder.KpiCard(
                            "Practice Reports",
                            String.valueOf(snap.getOrDefault("generatedReportCount", 0)),
                            "Ephemeral Sandbox Storage",
                            new Color(217, 119, 6))
            ));

            pdf.drawSectionHeader(
                    "Completed Training Modules & Outcome Verification",
                    "SOP: " + orgSopName + " (rev " + orgSopRevision + ") · " + trainingFlowSummary
                            + " · Digest: sha256:" + sha256Digest,
                    72f);

            new TableGenerator().drawTable(
                    pdf,
                    List.of(
                            new TableGenerator.ColumnSpec("Track", 0.18f, TableGenerator.Align.LEFT, true),
                            new TableGenerator.ColumnSpec("Lab ID", 0.16f, TableGenerator.Align.LEFT),
                            new TableGenerator.ColumnSpec("Training Module", 0.48f, TableGenerator.Align.LEFT),
                            new TableGenerator.ColumnSpec("Status", 0.18f, TableGenerator.Align.CENTER, true)),
                    tableRows,
                    false,
                    8.6f);

            pdf.finishAndSave(out);
        }

        Map<String, Object> receiptJson = new LinkedHashMap<>();
        receiptJson.put("schema", "org.oscar.training-completion-receipt");
        receiptJson.put("schemaVersion", "1.0");
        receiptJson.put("oscarVersion", liveVersion);
        receiptJson.put("nodeId", nodeId);
        receiptJson.put("traineeName", safeTrainee);
        receiptJson.put("startedAt", startedAt.toString());
        receiptJson.put("generatedAt", now.toString());
        receiptJson.put("completedLabs", completedLabCount);
        receiptJson.put("verifiedLabs", verifiedLabs);
        receiptJson.put("visibleLabCount", visibleLabCount);
        receiptJson.put("serverCrossCheckedLabs", serverVerifiedSignals);
        receiptJson.put("orgSopName", orgSopName);
        receiptJson.put("orgSopRevision", orgSopRevision);
        receiptJson.put("trainingFlowSummary", trainingFlowSummary);
        receiptJson.put("sha256", sha256Digest);
        receiptJson.put("verification", snap);
        return new CertificateReceipt(out.toByteArray(), sha256Digest, receiptJson);
    }

    private static long countServerVerifiedLabs(List<CompletedLabRecord> rows, Map<String, Object> snap) {
        if (rows == null || rows.isEmpty() || snap == null) {
            return 0L;
        }
        long matched = 0L;
        for (CompletedLabRecord r : rows) {
            if (r == null || !"verified".equalsIgnoreCase(r.status())) {
                continue;
            }
            String id = sanitizePdfTrackOrId(r.effectiveCanonicalId()).toLowerCase(Locale.ROOT);
            boolean confirmed = switch (id) {
                case "op-1", "op-lane-map" -> longVal(snap, "onlineLaneCount") >= 1;
                case "op-2" -> longVal(snap, "operatorAdjudicatedCount") >= 1;
                case "op-3" -> longVal(snap, "emlCode9999Count") >= 1 || longVal(snap, "extendedCode9998Count") >= 1;
                case "op-4" -> longVal(snap, "adjudicatedWithEvidenceCount") >= 1 || longVal(snap, "lanesWithOcrCount") >= 1;
                case "op-5" -> Boolean.TRUE.equals(snap.get("cargoUffEnabled")) && longVal(snap, "cargoUffIndexedCount") >= 1;
                case "sup-1" -> longVal(snap, "operationalViewCount") >= 2 || longVal(snap, "multiPassVehicleCount") >= 1;
                case "sup-2" -> longVal(snap, "generatedReportCount") >= 1;
                case "sup-health" -> longVal(snap, "healthAcknowledgedCount") >= 1 || longVal(snap, "healthActiveIndicatorCount") >= 1;
                case "adm-1", "adm-2" -> longVal(snap, "configuredLaneCount") >= 1;
                case "adm-3" -> longVal(snap, "practiceUserOrTokenCount") >= 1;
                case "adm-4" -> Boolean.TRUE.equals(snap.get("offlineMapActive"))
                        || Boolean.TRUE.equals(snap.get("policyPackActive"))
                        || Boolean.TRUE.equals(snap.get("sopPackActive"));
                case "adm-5" -> longVal(snap, "webRelayConfiguredCount") >= 1;
                case "adm-mobile-detectors" -> Boolean.TRUE.equals(snap.get("mobileDetectorConfigured"));
                case "spec-ups-offline" -> Boolean.TRUE.equals(snap.get("upsDrillTriggered"));
                default -> false;
            };
            if (confirmed) {
                matched++;
            }
        }
        return matched;
    }

    private static long longVal(Map<String, Object> snap, String key) {
        Object val = snap.get(key);
        return val instanceof Number n ? n.longValue() : 0L;
    }

    static boolean isPdfBoxNotoSansSafe(String text) {
        if (text == null || text.isEmpty()) {
            return true;
        }
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp < 0x20 || cp == 0x7F) {
                continue;
            }
            // NotoSans-Regular.ttf embedded in PdfDocumentBuilder supports Latin, Greek, Cyrillic,
            // and general punctuation/symbols; non-European scripts (Arabic, Devanagari, Bengali, CJK)
            // fall back to '?' in PDFBox, so detect them cleanly and substitute canonical English titles.
            boolean supported = (cp <= 0x052F) // Basic Latin, Latin-1/Ext, Greek, Cyrillic
                    || (cp >= 0x1E00 && cp <= 0x2BFF); // Latin Extended Additional, General Punctuation, Arrows, Symbols
            if (!supported) {
                return false;
            }
        }
        return true;
    }

    static String resolvePdfSafeLabTitle(String cleanLabId, String rawTitle) {
        String cleaned = sanitizePdfLabText(rawTitle);
        if (!"-".equals(cleaned) && isPdfBoxNotoSansSafe(cleaned)) {
            return cleaned;
        }
        String key = cleanLabId == null ? "" : cleanLabId.trim().toLowerCase(Locale.ROOT);
        String canonical = CANONICAL_LAB_TITLES.get(key);
        if (canonical != null) {
            return canonical;
        }
        return key.isEmpty() || "-".equals(key)
                ? "OSCAR Hands-On Training Module"
                : "OSCAR Hands-On Training Module (" + key + ")";
    }

    private static String formatPdfTrackLabel(String rawTrackId) {
        String key = sanitizePdfTrackOrId(rawTrackId).toLowerCase(Locale.ROOT);
        return switch (key) {
            case "operator" -> "Operator Core";
            case "supervisor" -> "Supervisor Core";
            case "administrator" -> "Admin Core";
            case "specialty" -> "Optional Specialty";
            default -> sanitizePdfTrackOrId(rawTrackId);
        };
    }

    private static String sanitizePdfTrackOrId(String raw) {
        String cleaned = sanitizePdfLabText(raw);
        if (isPdfBoxNotoSansSafe(cleaned)) {
            return cleaned;
        }
        String ascii = cleaned.replaceAll("[^A-Za-z0-9._:/ -]", "").trim();
        return ascii.isEmpty() ? "-" : ascii;
    }

    private static String sanitizePdfStatus(String raw) {
        String cleaned = sanitizePdfLabText(raw);
        if ("-".equals(cleaned)) {
            return "COMPLETED";
        }
        if (isPdfBoxNotoSansSafe(cleaned)) {
            return cleaned.toUpperCase(Locale.ROOT);
        }
        return "COMPLETED";
    }

    private static String computeSha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * Resolves the live OSCAR version for Training Completion Record PDF headers from
     * system properties, {@code OSCAR_VERSION}, changelog headings, or package metadata,
     * falling back to {@value #FALLBACK_OSCAR_VERSION} only when unset.
     */
    static String resolveLiveOscarVersion() {
        String propCurrent = cleanVersionCandidate(System.getProperty(SystemUpdateHostBridge.PROP_CURRENT_VERSION));
        if (propCurrent != null) {
            return propCurrent;
        }
        String propVer = cleanVersionCandidate(System.getProperty("oscar.version"));
        if (propVer != null) {
            return propVer;
        }
        String envVer = cleanVersionCandidate(System.getenv("OSCAR_VERSION"));
        if (envVer != null) {
            return envVer;
        }
        for (String candidate : new String[]{"/opt/oscar/changelog.md", "changelog.md"}) {
            Path p = Paths.get(candidate);
            if (Files.isRegularFile(p)) {
                try (BufferedReader br = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        Matcher m = CHANGELOG_HEADING_PATTERN.matcher(line.trim());
                        if (m.find()) {
                            String found = cleanVersionCandidate(m.group(1));
                            if (found != null) {
                                return found;
                            }
                        }
                    }
                } catch (IOException ignored) {
                }
            }
        }
        Package pkg = TrainingSandboxManager.class.getPackage();
        if (pkg != null) {
            String implVer = cleanVersionCandidate(pkg.getImplementationVersion());
            if (implVer != null) {
                return implVer;
            }
        }
        return FALLBACK_OSCAR_VERSION;
    }

    private static String cleanVersionCandidate(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > 1
                && (trimmed.charAt(0) == 'v' || trimmed.charAt(0) == 'V')
                && Character.isDigit(trimmed.charAt(1))) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.isEmpty() || "local".equalsIgnoreCase(trimmed)) {
            return null;
        }
        return trimmed;
    }

    static String resolveTraineeName(String requestedTraineeName, String authenticatedUser) {
        String trimmed = requestedTraineeName == null ? "" : requestedTraineeName.trim();
        if (!trimmed.isEmpty() && !"OSCAR Trainee".equalsIgnoreCase(trimmed)) {
            return trimmed;
        }
        String academyOwner = TrainingSandboxEnvironment.getAcademyOwner();
        if (academyOwner != null && !academyOwner.isBlank()) {
            return academyOwner.trim();
        }
        String ownerProp = System.getProperty(TrainingSandboxEnvironment.PROP_ACADEMY_OWNER);
        if (ownerProp != null && !ownerProp.isBlank()) {
            String clean = ownerProp.trim();
            return clean.length() > 128 ? clean.substring(0, 128) : clean;
        }
        String ownerEnv = System.getenv(TrainingSandboxEnvironment.ENV_ACADEMY_OWNER);
        if (ownerEnv != null && !ownerEnv.isBlank()) {
            String clean = ownerEnv.trim();
            return clean.length() > 128 ? clean.substring(0, 128) : clean;
        }
        if (authenticatedUser != null && !authenticatedUser.isBlank()) {
            return authenticatedUser.trim();
        }
        return "OSCAR Trainee";
    }

    static String sanitizePdfLabText(String raw) {
        if (raw == null) {
            return "-";
        }
        String cleaned = raw.replace("`", "").replaceAll("\\s{2,}", " ").trim();
        return cleaned.isEmpty() ? "-" : cleaned;
    }

    private static long extractBridgeExpiresEpochSeconds(JsonObject bridgeStatus) {
        if (bridgeStatus == null) {
            return 0L;
        }
        if (bridgeStatus.has("expiresEpochSeconds") && bridgeStatus.get("expiresEpochSeconds").isJsonPrimitive()) {
            try {
                long epoch = bridgeStatus.get("expiresEpochSeconds").getAsLong();
                if (epoch > 1_700_000_000L) {
                    return epoch;
                }
            } catch (Exception ignored) {
            }
        }
        if (bridgeStatus.has("expiresAt") && bridgeStatus.get("expiresAt").isJsonPrimitive()) {
            try {
                String iso = bridgeStatus.get("expiresAt").getAsString();
                if (iso != null && !iso.isBlank()) {
                    long epoch = Instant.parse(iso.trim()).getEpochSecond();
                    if (epoch > 1_700_000_000L) {
                        return epoch;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return 0L;
    }

    private static void requireSandboxActive() {
        if (!TrainingSandboxEnvironment.isSandboxMode()) {
            throw new IllegalStateException("This endpoint is only active inside the ephemeral Training Sandbox (OSCAR_SANDBOX_MODE=true).");
        }
    }

    @Override
    public synchronized void close() {
        ConcurrentHashMap<String, PresenceRecord> reg = presenceRegistry;
        if (reg != null) {
            synchronized (presenceLock) {
                reg.clear();
                if (presenceOrder != null) {
                    presenceOrder.clear();
                }
            }
        }
        if (!started.compareAndSet(true, false)) {
            return;
        }
        if (backgroundSeeder != null) {
            backgroundSeeder.shutdownNow();
            backgroundSeeder = null;
        }
        if (cameraStreamer != null) {
            cameraStreamer.close();
            cameraStreamer = null;
        }
        if (webrelay1 != null) {
            webrelay1.close();
            webrelay1 = null;
        }
        if (webrelay2 != null) {
            webrelay2.close();
            webrelay2 = null;
        }
        if (rs350Walker != null) {
            rs350Walker.close();
            rs350Walker = null;
        }
        if (rapiscan1 != null) {
            rapiscan1.close();
            rapiscan1 = null;
        }
        if (rapiscan2 != null) {
            rapiscan2.close();
            rapiscan2 = null;
        }
    }

    private static final int SANDBOX_BUCKET_LIST_PAGE_SIZE = 1_000;
    private static final int SANDBOX_BUCKET_LIST_MAX_PAGES = 100;

    private static int countBucketObjectsBounded(
            IBucketStore store,
            String bucketName,
            Predicate<String> filter
    ) throws DataStoreException {
        int count = 0;
        String cursor = "";
        for (int pageNum = 0; pageNum < SANDBOX_BUCKET_LIST_MAX_PAGES; pageNum++) {
            IBucketStore.ObjectListingPage page = store.listObjectsPage(
                    bucketName, "", cursor, SANDBOX_BUCKET_LIST_PAGE_SIZE);
            if (page == null || page.keys() == null || page.keys().isEmpty()) {
                break;
            }
            for (String key : page.keys()) {
                if (filter.test(key)) {
                    count++;
                }
            }
            if (!page.truncated() || page.nextCursor() == null || page.nextCursor().equals(cursor)) {
                break;
            }
            cursor = page.nextCursor();
        }
        return count;
    }
}
