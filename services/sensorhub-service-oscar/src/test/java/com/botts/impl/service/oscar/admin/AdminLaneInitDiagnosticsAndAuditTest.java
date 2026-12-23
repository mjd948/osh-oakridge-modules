/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.botts.impl.sensor.rapiscan.RapiscanSensor;
import com.botts.impl.sensor.rs350.RS350Sensor;
import com.botts.impl.service.oscar.admin.siteref.SiteReferenceCollector;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.config.AspectRPMConfig;
import com.botts.impl.system.lane.config.CustomCameraConfig;
import com.botts.impl.system.lane.config.LaneConfig;
import com.botts.impl.system.lane.config.LaneOptionsConfig;
import com.botts.impl.system.lane.config.PhoneRPMConfig;
import com.botts.impl.system.lane.config.RS350RPMConfig;
import com.botts.impl.system.lane.config.RapiscanRPMConfig;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.data.IDataProducerModule;
import org.sensorhub.api.module.IModule;
import org.sensorhub.api.module.IModuleConfigRepository;
import org.sensorhub.api.module.IModuleProvider;
import org.sensorhub.api.module.ModuleConfig;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabase;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseConfig;
import org.sensorhub.impl.module.AbstractModule;
import org.sensorhub.impl.module.ModuleClassFinder;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.security.session.OscarSettingsAuditLog;
import org.sensorhub.impl.sensor.ffmpeg.FFMPEGSensor;
import org.sensorhub.impl.sensor.ffmpeg.config.FFMPEGConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Tests for ORNL/oscar#319 backend improvements:
 * <ul>
 *   <li>Unwrapped, credential-redacted {@link AdminModuleService#safeErrorMessage(Throwable)}</li>
 *   <li>Structural host/port validation without blocking unreachable/LAN/loopback endpoints</li>
 *   <li>Live RPM, mobile RS-350, camera, and subsystem diagnostic fields in Admin summaries</li>
 *   <li>Honest {@code warning} audit outcomes, one-shot delayed {@code startup_failed} emission,
 *       generation cancellation, and {@code 4xx}/{@code 5xx} mutation audit recording</li>
 * </ul>
 */
public class AdminLaneInitDiagnosticsAndAuditTest {

    private static final Logger LOG = LoggerFactory.getLogger(AdminLaneInitDiagnosticsAndAuditTest.class);
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-22T15:00:00Z"), ZoneOffset.UTC);

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    private SensorHub activeHub;
    private MVObsSystemDatabase activeDb;
    private Path activeDbFile;

    @After
    public void tearDown() throws Exception {
        if (activeDb != null) {
            try {
                activeDb.stop();
            } catch (Exception ignored) {
            }
            activeDb = null;
        }
        if (activeHub != null) {
            try {
                activeHub.stop();
            } catch (Exception ignored) {
            }
            activeHub = null;
        }
        if (activeDbFile != null) {
            Files.deleteIfExists(activeDbFile);
            activeDbFile = null;
        }
    }

    @Test
    public void safeErrorMessageUnwrapsGenericWrappersPreservesSpecificRootCausesAndRedactsSecrets() {
        Throwable refused = new SensorHubException(
                "Error during module initialization",
                new ConnectException("Connection refused"));
        assertEquals("Connection refused", AdminModuleService.safeErrorMessage(refused));

        Throwable timedOut = new SensorHubException(
                "Error during module startup",
                new SocketTimeoutException("Connect timed out"));
        assertEquals("Connect timed out", AdminModuleService.safeErrorMessage(timedOut));

        Throwable unknownHost = new SensorHubException(
                "Error during module initialization",
                new UnknownHostException("bad-rpm.example.invalid"));
        String unknownMsg = AdminModuleService.safeErrorMessage(unknownHost);
        assertTrue("Expected UnknownHostException in unwrapped message: " + unknownMsg,
                unknownMsg.contains("UnknownHostException") && unknownMsg.contains("bad-rpm.example.invalid"));

        // Full OSH Rapiscan chain: skips generic wrappers, preserves endpoint context + root cause
        Throwable fullTcpChain = new SensorHubException(
                "Cannot initialize module ",
                new SensorHubException(
                        "Cannot connect to Rapiscan Radiation Portal Monitor",
                        new SensorHubException(
                                "Comm Provider failed to start. Check communication settings.",
                                new SensorHubException(
                                        "Cannot start module ",
                                        new SensorHubException(
                                                "Cannot connect to remote host 192.0.2.99:9999 via TCP",
                                                new ConnectException("Connection refused"))))));
        String unwrapped = AdminModuleService.safeErrorMessage(fullTcpChain);
        assertTrue("Expected TCP host/port + Connection refused, got: " + unwrapped,
                unwrapped.contains("192.0.2.99:9999") && unwrapped.contains("Connection refused"));
        assertFalse("Generic init wrapper must be stripped", unwrapped.contains("Cannot initialize module"));

        // Credential redaction
        Throwable secretErr = new SensorHubException(
                "Error during module startup",
                new IOException("Stream failed for rtsp://camuser:TopSecret!99@192.0.2.10:554/live?token=secret_tok"));
        String redacted = AdminModuleService.safeErrorMessage(secretErr);
        assertFalse("RTSP password must never survive redaction", redacted.contains("TopSecret!99"));
        assertFalse("Query token must never survive redaction", redacted.contains("secret_tok"));
        assertTrue("Redacted marker must be present", redacted.contains("[REDACTED]"));

        // Cycle safety
        RuntimeException cyclic = new RuntimeException("Cycle root") {
            @Override
            public synchronized Throwable getCause() {
                return this;
            }
        };
        assertEquals("Cycle root", AdminModuleService.safeErrorMessage(cyclic));
    }

    @Test
    public void structuralValidationRejectsBadSyntaxAndInvalidPortsWhileAllowingLanAndLoopbackHosts() {
        // 1. Valid LAN, loopback, IPv6, and unresolvable hostnames with valid ports must PASS
        for (String validHost : List.of("127.0.0.1", "localhost", "10.0.0.5", "172.16.10.20",
                "192.168.1.50", "192.0.2.99", "offline-rpm.invalid")) {
            LaneConfig valid = new LaneConfig();
            valid.name = "Lane1";
            valid.laneOptionsConfig = new LaneOptionsConfig();
            RapiscanRPMConfig rpm = new RapiscanRPMConfig();
            rpm.remoteHost = validHost;
            rpm.remotePort = 1601;
            valid.laneOptionsConfig.rpmConfig = rpm;
            AdminModuleService.validateModuleConfigBeforeApply(valid);
        }

        // 2. Whitespace and control characters in remoteHost must FAIL
        for (String badHost : List.of("192.0.2.1 80", "bad host", "192.0.2.1\r\n", "192.0.2.1\u0000", " 192.0.2.1")) {
            LaneConfig bad = new LaneConfig();
            bad.name = "Lane1";
            bad.laneOptionsConfig = new LaneOptionsConfig();
            RapiscanRPMConfig rpm = new RapiscanRPMConfig();
            rpm.remoteHost = badHost;
            rpm.remotePort = 1601;
            bad.laneOptionsConfig.rpmConfig = rpm;
            assertThrows("Expected rejection for bad host: " + badHost,
                    IllegalArgumentException.class,
                    () -> AdminModuleService.validateModuleConfigBeforeApply(bad));
        }

        // 3. Invalid remotePort (<1 or >65535) on non-phone RPMConfig must FAIL
        for (int badPort : new int[]{0, -1, 65536, 99999}) {
            LaneConfig bad = new LaneConfig();
            bad.name = "Lane1";
            bad.laneOptionsConfig = new LaneOptionsConfig();
            AspectRPMConfig rpm = new AspectRPMConfig();
            rpm.remoteHost = "192.0.2.10";
            rpm.remotePort = badPort;
            bad.laneOptionsConfig.rpmConfig = rpm;
            assertThrows("Expected rejection for port " + badPort,
                    IllegalArgumentException.class,
                    () -> AdminModuleService.validateModuleConfigBeforeApply(bad));
        }

        // 4. Mobile RS-350 bad port fails, while OSCAR-MIKE PhoneRPMConfig with port=0 passes
        MobileDetectorConfig badRs350 = new MobileDetectorConfig();
        badRs350.name = "MobRS1";
        RS350RPMConfig rs = new RS350RPMConfig();
        rs.remoteHost = "192.0.2.20";
        rs.remotePort = 0;
        badRs350.detectorConfig = rs;
        assertThrows(IllegalArgumentException.class,
                () -> AdminModuleService.validateModuleConfigBeforeApply(badRs350));

        MobileDetectorConfig validPhone = new MobileDetectorConfig();
        validPhone.name = "Phone1";
        PhoneRPMConfig phone = new PhoneRPMConfig();
        phone.remoteHost = null;
        phone.remotePort = 0;
        validPhone.detectorConfig = phone;
        AdminModuleService.validateModuleConfigBeforeApply(validPhone);

        // 5. Camera remoteHost whitespace fails
        LaneConfig badCamLane = new LaneConfig();
        badCamLane.name = "LaneCam";
        badCamLane.laneOptionsConfig = new LaneOptionsConfig();
        CustomCameraConfig cam = new CustomCameraConfig();
        cam.remoteHost = "192.0.2.50:554 bad";
        badCamLane.laneOptionsConfig.ffmpegConfig = List.of(cam);
        assertThrows(IllegalArgumentException.class,
                () -> AdminModuleService.validateModuleConfigBeforeApply(badCamLane));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void laneAndMobileSummariesExposeLiveRpmCameraAndSubsystemDiagnostics() {
        // Stub RPM sensor in LOADED + error state
        RapiscanSensor stubRpm = new RapiscanSensor() {
            @Override public String getLocalID() { return "rpm-child-1"; }
            @Override public String getName() { return "Lane1 - RPM"; }
            @Override public ModuleEvent.ModuleState getCurrentState() { return ModuleEvent.ModuleState.LOADED; }
            @Override public boolean isStarted() { return false; }
            @Override public boolean isConnected() { return false; }
            @Override public Throwable getCurrentError() {
                return new SensorHubException("Cannot initialize module ",
                        new SensorHubException("Cannot connect to remote host 192.0.2.99:9999 via TCP",
                                new ConnectException("Connection refused")));
            }
            @Override public String getStatusMessage() { return "Attempting to connect to RPM (1/1)"; }
        };

        // Stub FFmpeg camera in STARTED + offline state with redacted lastConnectionError
        FFMPEGSensor stubCam = new FFMPEGSensor() {
            {
                FFMPEGConfig fc = new FFMPEGConfig();
                fc.id = "cam-child-1";
                fc.name = "Lane1 - Video 0";
                fc.connection.connectionString = "rtsp://admin:CamSecret!@192.0.2.50:554/stream";
                setConfiguration(fc);
                recordConnectionError(new SensorHubException(
                        "RTSP camera source is unavailable or not ready: rtsp://admin:CamSecret!@192.0.2.50:554/stream"));
            }
            @Override public ModuleEvent.ModuleState getCurrentState() { return ModuleEvent.ModuleState.STARTED; }
            @Override public boolean isStarted() { return true; }
            @Override public boolean isConnected() { return false; }
            @Override public String getStatusMessage() { return "Reconnect attempt 1/unlimited in 2000 ms"; }
        };

        LaneConfig laneCfg = new LaneConfig();
        laneCfg.id = "lane-diag-1";
        laneCfg.name = "Lane1";
        laneCfg.uniqueID = "urn:osh:system:lane:lane1";
        laneCfg.autoStart = true;
        laneCfg.laneOptionsConfig = new LaneOptionsConfig();
        RapiscanRPMConfig rpmCfg = new RapiscanRPMConfig();
        rpmCfg.remoteHost = "192.0.2.99";
        rpmCfg.remotePort = 9999;
        laneCfg.laneOptionsConfig.rpmConfig = rpmCfg;
        CustomCameraConfig camCfg = new CustomCameraConfig();
        camCfg.remoteHost = "192.0.2.50:554";
        camCfg.streamPath = "/stream";
        laneCfg.laneOptionsConfig.ffmpegConfig = List.of(camCfg);

        LaneSystem stubLane = new LaneSystem() {
            @Override public String getLocalID() { return "lane-diag-1"; }
            @Override public String getName() { return "Lane1"; }
            @Override public LaneConfig getConfiguration() { return laneCfg; }
            @Override public ModuleEvent.ModuleState getCurrentState() { return ModuleEvent.ModuleState.STARTED; }
            @Override public boolean isStarted() { return true; }
            @Override public org.sensorhub.impl.sensor.AbstractSensorModule<?> getRpmSensor() { return stubRpm; }
            @Override public boolean isMemberUnderRecovery(Object member) { return member == stubRpm; }
            @Override public Map<String, ? extends IDataProducerModule<?>> getMembers() {
                Map<String, IDataProducerModule<?>> m = new LinkedHashMap<>();
                m.put("rpm", stubRpm);
                m.put("cam", stubCam);
                return m;
            }
        };

        // Stub Mobile RS-350 detector
        RS350Sensor stubRs350 = new RS350Sensor() {
            @Override public String getLocalID() { return "rs350-child-1"; }
            @Override public String getName() { return "Mob1 - RPM"; }
            @Override public ModuleEvent.ModuleState getCurrentState() { return ModuleEvent.ModuleState.LOADED; }
            @Override public boolean isStarted() { return false; }
            @Override public boolean isConnected() { return false; }
            @Override public Throwable getCurrentError() {
                return new SensorHubException("Error during module initialization",
                        new UnknownHostException("rs350.bad.invalid"));
            }
            @Override public String getStatusMessage() { return "Attempting to connect to RS-350 (1/1)"; }
        };

        MobileDetectorConfig mobCfg = new MobileDetectorConfig();
        mobCfg.id = "mob-diag-1";
        mobCfg.name = "Mob1";
        mobCfg.uniqueID = "urn:osh:system:lane:mob1";
        RS350RPMConfig rsCfg = new RS350RPMConfig();
        rsCfg.remoteHost = "rs350.bad.invalid";
        rsCfg.remotePort = 1627;
        mobCfg.detectorConfig = rsCfg;

        MobileDetectorSystem stubMobile = new MobileDetectorSystem() {
            @Override public String getLocalID() { return "mob-diag-1"; }
            @Override public String getName() { return "Mob1"; }
            @Override public MobileDetectorConfig getConfiguration() { return mobCfg; }
            @Override public ModuleEvent.ModuleState getCurrentState() { return ModuleEvent.ModuleState.STARTED; }
            @Override public boolean isStarted() { return true; }
            @Override public org.sensorhub.impl.sensor.AbstractSensorModule<?> getRpmSensor() { return stubRs350; }
            @Override public Map<String, ? extends IDataProducerModule<?>> getMembers() {
                return Map.of("rpm", stubRs350);
            }
        };

        ModuleRegistry reg = new ModuleRegistry(null, null) {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Collection<T> getLoadedModules(Class<T> moduleType) {
                if (LaneSystem.class.equals(moduleType)) {
                    return (Collection<T>) List.of(stubLane, stubMobile);
                }
                if (MobileDetectorSystem.class.equals(moduleType)) {
                    return (Collection<T>) List.of(stubMobile);
                }
                return List.of();
            }

            @Override
            public Collection<IModule<?>> getLoadedModules() {
                return List.of(stubLane, stubMobile);
            }
        };
        ISensorHub hub = (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (p, m, a) -> "getModuleRegistry".equals(m.getName()) ? reg : null);

        AdminModuleService moduleService = new AdminModuleService(hub, LOG);
        AdminLaneAndServiceFacade facade = new AdminLaneAndServiceFacade(hub, moduleService, LOG);

        Map<String, Object> lanesResp = facade.listLanes(Locale.ENGLISH);
        List<Map<String, Object>> lanes = (List<Map<String, Object>>) lanesResp.get("lanes");
        assertEquals(1, lanes.size());
        Map<String, Object> laneSummary = lanes.get(0);

        // Verify rpm summary fields
        Map<String, Object> rpmMap = (Map<String, Object>) laneSummary.get("rpm");
        assertEquals("rpm-child-1", rpmMap.get("moduleId"));
        assertEquals("LOADED", rpmMap.get("state"));
        assertEquals(Boolean.FALSE, rpmMap.get("started"));
        assertEquals(Boolean.FALSE, rpmMap.get("connected"));
        assertEquals(Boolean.TRUE, rpmMap.get("recovering"));
        assertEquals("Attempting to connect to RPM (1/1)", rpmMap.get("statusMessage"));
        assertTrue("RPM lastError must be unwrapped: " + rpmMap.get("lastError"),
                String.valueOf(rpmMap.get("lastError")).contains("Connection refused"));

        // Verify camera summary fields
        List<Map<String, Object>> cameras = (List<Map<String, Object>>) laneSummary.get("cameras");
        assertEquals(1, cameras.size());
        Map<String, Object> camMap = cameras.get(0);
        assertEquals("STARTED", camMap.get("state"));
        assertEquals(Boolean.FALSE, camMap.get("connected"));
        assertEquals("Reconnect attempt 1/unlimited in 2000 ms", camMap.get("statusMessage"));
        String camErr = String.valueOf(camMap.get("lastError"));
        assertTrue(camErr.contains("rtsp://192.0.2.50:554/stream"));
        assertFalse("Camera password must never appear in lastError", camErr.contains("CamSecret!"));

        // Verify child subsystems on summarizeModule()
        List<Map<String, Object>> subsystems = (List<Map<String, Object>>) laneSummary.get("subsystems");
        assertEquals(2, subsystems.size());
        for (Map<String, Object> sub : subsystems) {
            assertEquals(Boolean.FALSE, sub.get("connected"));
            assertNotNull(sub.get("statusMessage"));
            assertNotNull(sub.get("lastError"));
        }

        // Verify collectStartupWarnings deduplicates rpm/camera vs subsystems
        List<String> warnings = AdminLaneAndServiceFacade.collectStartupWarnings(laneSummary);
        assertEquals("Expected 1 RPM + 1 Camera warning without subsystem duplicates: " + warnings, 2, warnings.size());

        // Verify mobile RS-350 summary fields
        Map<String, Object> mobResp = facade.listMobileDetectors(Locale.ENGLISH);
        List<Map<String, Object>> mobs = (List<Map<String, Object>>) mobResp.get("mobileDetectors");
        assertEquals(1, mobs.size());
        Map<String, Object> detMap = (Map<String, Object>) mobs.get(0).get("detector");
        assertEquals("rs350-child-1", detMap.get("moduleId"));
        assertEquals("LOADED", detMap.get("state"));
        assertEquals(Boolean.FALSE, detMap.get("connected"));
        assertEquals("Attempting to connect to RS-350 (1/1)", detMap.get("statusMessage"));
        assertTrue(String.valueOf(detMap.get("lastError")).contains("UnknownHostException"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void stoppedCameraSuppressesStaleLastConnectionErrorWithoutModuleCurrentError() {
        // 1. STOPPED camera with stale lastConnectionError and NO module currentError -> suppressed
        FFMPEGSensor stoppedCamNoErr = new FFMPEGSensor() {
            {
                FFMPEGConfig fc = new FFMPEGConfig();
                fc.id = "cam-stopped-1";
                fc.name = "LaneStop - Video 0";
                fc.connection.connectionString = "rtsp://192.0.2.50:554/stream0";
                setConfiguration(fc);
                recordConnectionError(new SensorHubException("RTSP stream unavailable"));
            }
            @Override public ModuleEvent.ModuleState getCurrentState() { return ModuleEvent.ModuleState.STOPPED; }
            @Override public boolean isStarted() { return false; }
            @Override public boolean isConnected() { return false; }
        };

        // 2. STOPPED camera WITH an explicit module currentError (e.g., reconnect attempts exhausted) -> preserved
        FFMPEGSensor stoppedCamWithModuleErr = new FFMPEGSensor() {
            {
                FFMPEGConfig fc = new FFMPEGConfig();
                fc.id = "cam-stopped-err";
                fc.name = "LaneStop - Video 1";
                fc.connection.connectionString = "rtsp://192.0.2.51:554/stream1";
                setConfiguration(fc);
                recordConnectionError(new SensorHubException("stale connection error"));
            }
            @Override public ModuleEvent.ModuleState getCurrentState() { return ModuleEvent.ModuleState.STOPPED; }
            @Override public boolean isStarted() { return false; }
            @Override public boolean isConnected() { return false; }
            @Override public Throwable getCurrentError() {
                return new SensorHubException("Video input stream is unavailable",
                        new ConnectException("Connection refused"));
            }
        };

        // 3. LOADED / STOPPING cameras without module currentError -> also suppressed
        FFMPEGSensor loadedCam = new FFMPEGSensor() {
            {
                recordConnectionError(new SensorHubException("stale loaded error"));
            }
            @Override public ModuleEvent.ModuleState getCurrentState() { return ModuleEvent.ModuleState.LOADED; }
            @Override public boolean isStarted() { return false; }
            @Override public boolean isConnected() { return false; }
        };
        FFMPEGSensor stoppingCam = new FFMPEGSensor() {
            {
                recordConnectionError(new SensorHubException("stale stopping error"));
            }
            @Override public ModuleEvent.ModuleState getCurrentState() { return ModuleEvent.ModuleState.STOPPING; }
            @Override public boolean isStarted() { return false; }
            @Override public boolean isConnected() { return false; }
        };

        assertNull(AdminModuleService.activeCameraConnectionError(stoppedCamNoErr));
        assertNull(AdminModuleService.activeCameraConnectionError(loadedCam));
        assertNull(AdminModuleService.activeCameraConnectionError(stoppingCam));

        LaneConfig laneCfg = new LaneConfig();
        laneCfg.id = "lane-stopped-1";
        laneCfg.name = "LaneStop";
        laneCfg.uniqueID = "urn:osh:system:lane:lanestop";
        laneCfg.autoStart = false;
        laneCfg.laneOptionsConfig = new LaneOptionsConfig();
        CustomCameraConfig c0 = new CustomCameraConfig();
        c0.remoteHost = "192.0.2.50:554";
        c0.streamPath = "/stream0";
        CustomCameraConfig c1 = new CustomCameraConfig();
        c1.remoteHost = "192.0.2.51:554";
        c1.streamPath = "/stream1";
        laneCfg.laneOptionsConfig.ffmpegConfig = List.of(c0, c1);

        LaneSystem stubLane = new LaneSystem() {
            @Override public String getLocalID() { return "lane-stopped-1"; }
            @Override public String getName() { return "LaneStop"; }
            @Override public LaneConfig getConfiguration() { return laneCfg; }
            @Override public ModuleEvent.ModuleState getCurrentState() { return ModuleEvent.ModuleState.STOPPED; }
            @Override public boolean isStarted() { return false; }
            @Override public Map<String, ? extends IDataProducerModule<?>> getMembers() {
                Map<String, IDataProducerModule<?>> m = new LinkedHashMap<>();
                m.put("cam0", stoppedCamNoErr);
                m.put("cam1", stoppedCamWithModuleErr);
                return m;
            }
        };

        ModuleRegistry reg = new ModuleRegistry(null, null) {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Collection<T> getLoadedModules(Class<T> moduleType) {
                if (LaneSystem.class.equals(moduleType)) {
                    return (Collection<T>) List.of(stubLane);
                }
                return List.of();
            }

            @Override
            public Collection<IModule<?>> getLoadedModules() {
                return List.of(stubLane);
            }
        };
        ISensorHub hub = (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (p, m, a) -> "getModuleRegistry".equals(m.getName()) ? reg : null);

        AdminModuleService moduleService = new AdminModuleService(hub, LOG);
        AdminLaneAndServiceFacade facade = new AdminLaneAndServiceFacade(hub, moduleService, LOG);

        // Top-level summarizeModule on a stopped camera without currentError suppresses lastError
        Map<String, Object> stoppedCamSummary = moduleService.summarizeModule(stoppedCamNoErr, Locale.ENGLISH);
        assertNull("Stopped camera summary without currentError must suppress lastConnectionError",
                stoppedCamSummary.get("lastError"));

        // Lane summary suppresses cam0 stale error while preserving cam1 explicit module currentError
        Map<String, Object> lanesResp = facade.listLanes(Locale.ENGLISH);
        List<Map<String, Object>> lanes = (List<Map<String, Object>>) lanesResp.get("lanes");
        assertEquals(1, lanes.size());
        Map<String, Object> laneSummary = lanes.get(0);
        List<Map<String, Object>> cameras = (List<Map<String, Object>>) laneSummary.get("cameras");
        assertEquals(2, cameras.size());
        assertNull("Stopped camera without currentError must have null lastError in lane summary",
                cameras.get(0).get("lastError"));
        assertTrue("Stopped camera with module currentError must still surface that error",
                String.valueOf(cameras.get(1).get("lastError")).contains("Connection refused"));

        List<Map<String, Object>> subsystems = (List<Map<String, Object>>) laneSummary.get("subsystems");
        assertEquals(2, subsystems.size());
        assertNull("Stopped subsystem without currentError must suppress lastConnectionError",
                subsystems.get(0).get("lastError"));
        assertTrue(String.valueOf(subsystems.get(1).get("lastError")).contains("Connection refused"));

        // collectLiveModuleFailureReasons skips stopped camera without currentError
        List<String> failures = AdminLaneAndServiceFacade.collectLiveModuleFailureReasons(stoppedCamNoErr);
        assertTrue("Expected no failure reasons for stopped camera without currentError: " + failures,
                failures.isEmpty());
    }

    @Test
    public void postAndPutLaneWithUnreachableRpmReturn201And200WithWarningAuditEntries() throws Exception {
        int closedPort1;
        int closedPort2;
        try (ServerSocket s1 = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             ServerSocket s2 = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort1 = s1.getLocalPort();
            closedPort2 = s2.getLocalPort();
        }

        RealHubHarness h = new RealHubHarness();
        String createPayload = """
                {
                  "name": "GateWarn",
                  "autoStart": true,
                  "config": {
                    "laneOptionsConfig": {
                      "rpmConfig": {
                        "objClass": "com.botts.impl.system.lane.config.RapiscanRPMConfig",
                        "remoteHost": "127.0.0.1",
                        "remotePort": %d
                      }
                    }
                  }
                }
                """.formatted(closedPort1);

        long t0 = System.nanoTime();
        MockResponse createResp = h.post("/lanes", createPayload);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

        assertEquals("Saving lane with unreachable RPM must still return HTTP 201", 201, createResp.status);
        assertTrue("POST /lanes with ECONNREFUSED RPM must settle fast (< 3000ms), took " + elapsedMs + "ms",
                elapsedMs < 3_000L);

        JsonObject laneJson = JsonParser.parseString(createResp.bodyString()).getAsJsonObject();
        String laneId = laneJson.get("id").getAsString();
        assertEquals("STARTED", laneJson.get("state").getAsString());
        JsonObject rpmJson = laneJson.getAsJsonObject("rpm");
        assertEquals("LOADED", rpmJson.get("state").getAsString());
        assertFalse(rpmJson.get("connected").getAsBoolean());
        assertTrue("Expected Connection refused in rpm.lastError, got: " + rpmJson,
                rpmJson.get("lastError").getAsString().contains("Connection refused"));

        OscarSettingsAuditLog.QueryResult afterCreate = h.auditLog.query(10, 0, null, null, null, null);
        assertEquals(1, afterCreate.entries().size());
        OscarSettingsAuditLog.AuditRecord createRec = afterCreate.entries().get(0);
        assertEquals("lane", createRec.category);
        assertEquals("create", createRec.action);
        assertEquals("warning", createRec.outcome);
        assertEquals(201, createRec.httpStatus);
        assertTrue("Warning audit summary must explain connection failure: " + createRec.summary,
                createRec.summary.contains("Connection refused"));

        // PUT /lanes/{id} updating remotePort to another closed port -> HTTP 200 + outcome = warning
        JsonObject putConfig = laneJson.getAsJsonObject("config").deepCopy();
        putConfig.getAsJsonObject("laneOptionsConfig")
                .getAsJsonObject("rpmConfig")
                .addProperty("remotePort", closedPort2);
        JsonObject putBody = new JsonObject();
        putBody.add("config", putConfig);
        putBody.addProperty("applyAndRestart", true);

        MockResponse putResp = h.put("/lanes/" + laneId, putBody.toString());
        assertEquals(200, putResp.status);

        OscarSettingsAuditLog.QueryResult afterPut = h.auditLog.query(10, 0, null, null, null, null);
        assertEquals(2, afterPut.entries().size());
        OscarSettingsAuditLog.AuditRecord putRec = afterPut.entries().get(0);
        assertEquals("lane", putRec.category);
        assertEquals("update", putRec.action);
        assertEquals("warning", putRec.outcome);
        assertEquals(200, putRec.httpStatus);
        assertTrue(putRec.summary.contains("Connection refused"));

        // POST + PUT /mobile-detectors with unreachable RS-350 -> 201/200 + detector.lastError + warning audit
        String mobileCreatePayload = """
                {
                  "name": "MobWarn1",
                  "autoStart": true,
                  "config": {
                    "detectorConfig": {
                      "objClass": "com.botts.impl.system.lane.config.RS350RPMConfig",
                      "remoteHost": "127.0.0.1",
                      "remotePort": %d
                    }
                  }
                }
                """.formatted(closedPort1);
        MockResponse mobCreate = h.post("/mobile-detectors", mobileCreatePayload);
        assertEquals(201, mobCreate.status);
        JsonObject mobJson = JsonParser.parseString(mobCreate.bodyString()).getAsJsonObject();
        String mobId = mobJson.get("id").getAsString();
        JsonObject detJson = mobJson.getAsJsonObject("detector");
        assertEquals("LOADED", detJson.get("state").getAsString());
        assertFalse(detJson.get("connected").getAsBoolean());
        assertTrue("Expected Connection refused in mobile detector.lastError, got: " + detJson,
                detJson.get("lastError").getAsString().contains("Connection refused"));

        JsonObject mobPutCfg = mobJson.getAsJsonObject("config").deepCopy();
        mobPutCfg.getAsJsonObject("detectorConfig").addProperty("remotePort", closedPort2);
        JsonObject mobPutBody = new JsonObject();
        mobPutBody.add("config", mobPutCfg);
        mobPutBody.addProperty("applyAndRestart", true);
        MockResponse mobUpdate = h.put("/mobile-detectors/" + mobId, mobPutBody.toString());
        assertEquals(200, mobUpdate.status);

        OscarSettingsAuditLog.QueryResult afterMobile = h.auditLog.query(10, 0, "mobile_detector", null, null, null);
        assertEquals(2, afterMobile.entries().size());
        assertEquals("warning", afterMobile.entries().get(0).outcome);
        assertEquals("update", afterMobile.entries().get(0).action);
        assertEquals("warning", afterMobile.entries().get(1).outcome);
        assertEquals("create", afterMobile.entries().get(1).action);
    }

    @Test
    public void delayedInitTimeoutEmitsInitializingWarningThenOneShotStartupFailedAuditEntry() throws Exception {
        SlowFailingTestModule.reset(250L,
                new SensorHubException("Error during module initialization",
                        new SocketTimeoutException("Connect timed out for rtsp://admin:LeakSecret!9@192.0.2.1:554/cam")));

        MinimalServletHarness h = new MinimalServletHarness();
        h.moduleService.setStartSettleTimeoutMsForTesting(60L);

        String createPayload = """
                {
                  "moduleClass": "%s",
                  "name": "SlowDev1",
                  "autoStart": true
                }
                """.formatted(SlowFailingTestModule.class.getName());

        MockResponse resp = h.post("/modules", createPayload);
        assertEquals(201, resp.status);

        // Immediately after 60ms settle timeout: 1 audit entry with outcome=warning + still initializing
        OscarSettingsAuditLog.QueryResult immediate = h.auditLog.query(10, 0, null, null, null, null);
        assertEquals(1, immediate.entries().size());
        OscarSettingsAuditLog.AuditRecord initialRec = immediate.entries().get(0);
        assertEquals("warning", initialRec.outcome);
        assertEquals(201, initialRec.httpStatus);
        assertTrue("Expected '(saved; device connection still initializing)' in: " + initialRec.summary,
                initialRec.summary.contains("(saved; device connection still initializing)"));

        // Wait for background init to fail and fire one-shot delayed settle callback
        assertTrue("SlowFailingTestModule did not finish init",
                SlowFailingTestModule.finishedLatch.await(3, TimeUnit.SECONDS));

        OscarSettingsAuditLog.QueryResult settled = awaitAuditCount(h.auditLog, 2, 3_000L);
        assertEquals("Must emit at most one follow-up startup_failed entry", 2, settled.entries().size());
        OscarSettingsAuditLog.AuditRecord followUp = settled.entries().get(0);
        assertEquals("startup_failed", followUp.action);
        assertEquals("error", followUp.outcome);
        assertEquals(0, followUp.httpStatus);
        assertTrue("Follow-up summary must contain unwrapped timeout error: " + followUp.summary,
                followUp.summary.contains("Connect timed out"));
        assertFalse("Follow-up summary must redact secret credentials",
                followUp.summary.contains("LeakSecret!9"));
    }

    @Test
    public void supersededGenerationAndSuccessfulDelayedInitEmitZeroStartupFailedEntries() throws Exception {
        // Case 1: Delayed init succeeds -> NO startup_failed follow-up
        SlowFailingTestModule.reset(180L, null);
        MinimalServletHarness h = new MinimalServletHarness();
        h.moduleService.setStartSettleTimeoutMsForTesting(50L);

        String payload = """
                {
                  "moduleClass": "%s",
                  "name": "SlowOk1",
                  "autoStart": true
                }
                """.formatted(SlowFailingTestModule.class.getName());

        MockResponse okResp = h.post("/modules", payload);
        assertEquals(201, okResp.status);
        String okId = JsonParser.parseString(okResp.bodyString()).getAsJsonObject().get("id").getAsString();
        assertTrue(SlowFailingTestModule.finishedLatch.await(3, TimeUnit.SECONDS));
        Thread.sleep(120L);
        OscarSettingsAuditLog.QueryResult okLogs = h.auditLog.query(10, 0, null, null, "startup_failed", null);
        assertEquals("Successful delayed init must not emit startup_failed", 0, okLogs.entries().size());

        // Case 2: Slow failing restart superseded by config update + restart (or delete) -> NO startup_failed follow-up
        SlowFailingTestModule.reset(250L, new SensorHubException("Delayed error after superseded gen"));
        MockResponse restartResp = h.post("/modules/" + okId + "/restart", "{}");
        assertEquals(200, restartResp.status);

        // Immediately delete the module (bumps lifecycle generation) before 250ms init finishes
        MockResponse delResp = h.delete("/modules/" + okId);
        assertEquals(200, delResp.status);

        assertTrue(SlowFailingTestModule.finishedLatch.await(3, TimeUnit.SECONDS));
        Thread.sleep(120L);
        OscarSettingsAuditLog.QueryResult supersededLogs = h.auditLog.query(10, 0, null, null, "startup_failed", null);
        assertEquals("Superseded lifecycle generation must not emit startup_failed",
                0, supersededLogs.entries().size());
    }

    @Test
    public void failedMutatingRequestsRecordRealHttpStatusAndRedactedOutcomeWhileGetErrorsAreNotAudited()
            throws Exception {
        MinimalServletHarness h = new MinimalServletHarness();

        // 1. 400 Bad Request on POST /lanes (invalid remotePort = 70000)
        String badPortPayload = """
                {
                  "name": "LaneBad",
                  "autoStart": false,
                  "config": {
                    "laneOptionsConfig": {
                      "rpmConfig": {
                        "objClass": "com.botts.impl.system.lane.config.RapiscanRPMConfig",
                        "remoteHost": "192.0.2.10",
                        "remotePort": 70000
                      }
                    }
                  }
                }
                """;
        MockResponse r400 = h.post("/lanes", badPortPayload);
        assertEquals(400, r400.status);

        // 2. 403 Forbidden on POST /modules (retired/forbidden module class)
        String forbiddenPayload = """
                {
                  "moduleClass": "org.sensorhub.ui.AdminUIModule",
                  "name": "ForbiddenUI"
                }
                """;
        MockResponse r403 = h.post("/modules", forbiddenPayload);
        assertEquals(403, r403.status);

        // 3. 409 Conflict on PUT /service (OSCARServiceModule not loaded -> IllegalStateException)
        MockResponse r409 = h.put("/service", "{\"config\":{}}");
        assertEquals(409, r409.status);

        // 4. 413 Payload Too Large on POST /lanes
        byte[] oversized = new byte[2 * 1024 * 1024 + 32];
        MockResponse r413 = h.postBytes("/lanes", oversized);
        assertEquals(413, r413.status);

        // 5. 404 Not Found on DELETE /lanes/no-such-lane
        MockResponse r404 = h.delete("/lanes/no-such-lane");
        assertEquals(404, r404.status);

        // 6. Read-only GET 404 must NOT pollute the settings audit log
        MockResponse rGet404 = h.get("/modules/no-such-module");
        assertEquals(404, rGet404.status);

        OscarSettingsAuditLog.QueryResult result = h.auditLog.query(20, 0, null, null, null, null);
        assertEquals("Expected exactly 5 failed mutating audit records (0 for GET)", 5, result.entries().size());

        Map<Integer, OscarSettingsAuditLog.AuditRecord> byStatus = new LinkedHashMap<>();
        for (OscarSettingsAuditLog.AuditRecord rec : result.entries()) {
            byStatus.put(rec.httpStatus, rec);
        }
        assertEquals("error", byStatus.get(400).outcome);
        assertEquals("lane", byStatus.get(400).category);
        assertEquals("denied", byStatus.get(403).outcome);
        assertEquals("module", byStatus.get(403).category);
        assertEquals("error", byStatus.get(409).outcome);
        assertEquals("service", byStatus.get(409).category);
        assertEquals("error", byStatus.get(413).outcome);
        assertEquals("error", byStatus.get(404).outcome);
        assertEquals("delete", byStatus.get(404).action);
    }

    // -------------------------------------------------------------------------
    // Helpers & Harnesses
    // -------------------------------------------------------------------------

    private static OscarSettingsAuditLog.QueryResult awaitAuditCount(
            OscarSettingsAuditLog log, int expectedMin, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        OscarSettingsAuditLog.QueryResult latest = log.query(20, 0, null, null, null, null);
        while (latest.entries().size() < expectedMin && System.nanoTime() < deadline) {
            Thread.sleep(20L);
            latest = log.query(20, 0, null, null, null, null);
        }
        return latest;
    }

    public static final class SlowFailingTestModule extends AbstractModule<ModuleConfig> {
        static volatile long delayMs = 200L;
        static volatile SensorHubException errorToThrow = null;
        static volatile CountDownLatch finishedLatch = new CountDownLatch(1);
        static final AtomicInteger initCount = new AtomicInteger();

        static void reset(long delay, SensorHubException err) {
            delayMs = delay;
            errorToThrow = err;
            finishedLatch = new CountDownLatch(1);
            initCount.set(0);
        }

        @Override
        protected void doInit() throws SensorHubException {
            initCount.incrementAndGet();
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                finishedLatch.countDown();
            }
            SensorHubException err = errorToThrow;
            if (err != null) {
                throw err;
            }
        }

        @Override
        protected void doStart() {
        }

        @Override
        protected void doStop() {
        }
    }

    private final class RealHubHarness {
        final OscarAdminServlet servlet;
        final AdminModuleService moduleService;
        final OscarSettingsAuditLog auditLog;

        RealHubHarness() throws Exception {
            activeHub = new SensorHub();
            activeHub.start();
            activeDbFile = Files.createTempFile("oscar-admin-diag-db-", ".dat");
            MVObsSystemDatabaseConfig dbCfg = new MVObsSystemDatabaseConfig();
            dbCfg.databaseNum = 19;
            dbCfg.storagePath = activeDbFile.toString();
            activeDb = new MVObsSystemDatabase();
            activeDb.setParentHub(activeHub);
            activeDb.init(dbCfg);
            activeDb.start();

            ISecurityManager secMgr = adminSecurityManager();
            ISensorHub hubProxy = (ISensorHub) Proxy.newProxyInstance(
                    ISensorHub.class.getClassLoader(),
                    new Class<?>[]{ISensorHub.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getSecurityManager" -> secMgr;
                        case "getModuleRegistry" -> activeHub.getModuleRegistry();
                        case "getSystemDriverRegistry" -> activeHub.getSystemDriverRegistry();
                        case "getEventBus" -> activeHub.getEventBus();
                        case "getDatabaseRegistry" -> activeHub.getDatabaseRegistry();
                        default -> null;
                    });

            Path dir = tempFolder.newFolder("real-hub-state").toPath();
            SiteReferenceCollector collector = new SiteReferenceCollector(
                    FIXED_CLOCK,
                    new SiteReferenceCollector.CollectorPaths(
                            dir, dir, dir, dir.resolve("h.json"), dir.resolve("u.json"),
                            dir.resolve("c.pem"), dir.resolve("uff.json")));
            this.auditLog = new OscarSettingsAuditLog(
                    dir.resolve(".moduledata").resolve(OscarSettingsAuditLog.AUDIT_FILENAME),
                    64 * 1024L, 4, FIXED_CLOCK);
            this.moduleService = new AdminModuleService(hubProxy, LOG);
            this.servlet = new OscarAdminServlet(hubProxy, moduleService, collector, auditLog, LOG, FIXED_CLOCK);
        }

        MockResponse post(String path, String json) throws IOException {
            MockResponse resp = new MockResponse();
            servlet.doPost(mockRequest("POST", path, "admin",
                    Map.of("X-Requested-With", "XMLHttpRequest", "Content-Type", "application/json"),
                    json.getBytes(StandardCharsets.UTF_8)), resp.asServletResponse());
            return resp;
        }

        MockResponse put(String path, String json) throws IOException {
            MockResponse resp = new MockResponse();
            servlet.doPut(mockRequest("PUT", path, "admin",
                    Map.of("X-Requested-With", "XMLHttpRequest", "Content-Type", "application/json"),
                    json.getBytes(StandardCharsets.UTF_8)), resp.asServletResponse());
            return resp;
        }
    }

    private final class MinimalServletHarness {
        final OscarAdminServlet servlet;
        final AdminModuleService moduleService;
        final OscarSettingsAuditLog auditLog;

        MinimalServletHarness() throws Exception {
            InMemoryConfigRepo repo = new InMemoryConfigRepo();
            ISecurityManager secMgr = adminSecurityManager();
            org.sensorhub.impl.event.EventBus eventBus = new org.sensorhub.impl.event.EventBus();
            final ModuleRegistry[] regHolder = new ModuleRegistry[1];
            ISensorHub hub = (ISensorHub) Proxy.newProxyInstance(
                    ISensorHub.class.getClassLoader(),
                    new Class<?>[]{ISensorHub.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getSecurityManager" -> secMgr;
                        case "getModuleRegistry" -> regHolder[0];
                        case "getEventBus" -> eventBus;
                        default -> null;
                    });

            IModuleProvider slowProvider = new IModuleProvider() {
                @Override public String getModuleName() { return "Slow Test Module"; }
                @Override public String getModuleDescription() { return "Test slow module"; }
                @Override public String getModuleVersion() { return "1.0"; }
                @Override public String getProviderName() { return "ORNL Test"; }
                @Override public Class<? extends IModule<?>> getModuleClass() { return SlowFailingTestModule.class; }
                @Override public Class<? extends ModuleConfig> getModuleConfigClass() { return ModuleConfig.class; }
            };
            IModuleProvider laneProvider = new IModuleProvider() {
                @Override public String getModuleName() { return "Lane System"; }
                @Override public String getModuleDescription() { return "Lane"; }
                @Override public String getModuleVersion() { return "1.0"; }
                @Override public String getProviderName() { return "ORNL"; }
                @Override public Class<? extends IModule<?>> getModuleClass() { return LaneSystem.class; }
                @Override public Class<? extends ModuleConfig> getModuleConfigClass() { return LaneConfig.class; }
            };

            regHolder[0] = new ModuleRegistry(hub, repo) {
                @Override
                public Collection<IModuleProvider> getInstalledModuleTypes() {
                    List<IModuleProvider> list = new ArrayList<>(super.getInstalledModuleTypes());
                    list.add(slowProvider);
                    list.add(laneProvider);
                    return list;
                }

                @Override
                public org.sensorhub.api.module.ModuleConfigBase createModuleConfig(IModuleProvider provider)
                        throws SensorHubException {
                    org.sensorhub.api.module.ModuleConfigBase cfg = super.createModuleConfig(provider);
                    if (provider == slowProvider) {
                        cfg.moduleClass = SlowFailingTestModule.class.getName();
                    }
                    return cfg;
                }
            };

            Path dir = tempFolder.newFolder("minimal-state-" + System.nanoTime()).toPath();
            SiteReferenceCollector collector = new SiteReferenceCollector(
                    FIXED_CLOCK,
                    new SiteReferenceCollector.CollectorPaths(
                            dir, dir, dir, dir.resolve("h.json"), dir.resolve("u.json"),
                            dir.resolve("c.pem"), dir.resolve("uff.json")));
            this.auditLog = new OscarSettingsAuditLog(
                    dir.resolve(".moduledata").resolve(OscarSettingsAuditLog.AUDIT_FILENAME),
                    64 * 1024L, 4, FIXED_CLOCK);
            this.moduleService = new AdminModuleService(hub, LOG);
            this.servlet = new OscarAdminServlet(hub, moduleService, collector, auditLog, LOG, FIXED_CLOCK);
        }

        MockResponse get(String path) throws IOException {
            MockResponse resp = new MockResponse();
            servlet.doGet(mockRequest("GET", path, "admin", Map.of(), null), resp.asServletResponse());
            return resp;
        }

        MockResponse post(String path, String json) throws IOException {
            return postBytes(path, json.getBytes(StandardCharsets.UTF_8));
        }

        MockResponse postBytes(String path, byte[] body) throws IOException {
            MockResponse resp = new MockResponse();
            servlet.doPost(mockRequest("POST", path, "admin",
                    Map.of("X-Requested-With", "XMLHttpRequest", "Content-Type", "application/json"),
                    body), resp.asServletResponse());
            return resp;
        }

        MockResponse put(String path, String json) throws IOException {
            MockResponse resp = new MockResponse();
            servlet.doPut(mockRequest("PUT", path, "admin",
                    Map.of("X-Requested-With", "XMLHttpRequest", "Content-Type", "application/json"),
                    json.getBytes(StandardCharsets.UTF_8)), resp.asServletResponse());
            return resp;
        }

        MockResponse delete(String path) throws IOException {
            MockResponse resp = new MockResponse();
            servlet.doDelete(mockRequest("DELETE", path, "admin",
                    Map.of("X-Requested-With", "XMLHttpRequest"), null), resp.asServletResponse());
            return resp;
        }
    }

    private static ISecurityManager adminSecurityManager() {
        IUserInfo adminUser = (IUserInfo) Proxy.newProxyInstance(
                IUserInfo.class.getClassLoader(),
                new Class<?>[]{IUserInfo.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId", "getName" -> "admin";
                    case "getRoles" -> List.of("admin");
                    default -> null;
                });
        return (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUserInfo" -> "admin".equals(args[0]) ? adminUser : null;
                    default -> null;
                });
    }

    private static HttpServletRequest mockRequest(
            String method,
            String pathInfo,
            String username,
            Map<String, String> headers,
            byte[] body
    ) {
        byte[] payload = body != null ? body : new byte[0];
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "getMethod" -> method;
                    case "getPathInfo" -> pathInfo;
                    case "getRemoteUser" -> username;
                    case "getUserPrincipal" -> username != null ? (Principal) () -> username : null;
                    case "getRemoteAddr" -> "192.0.2.15";
                    case "getParameter" -> null;
                    case "getHeader" -> headers.get(args[0]);
                    case "getContentLengthLong" -> (long) payload.length;
                    case "getContentType" -> headers.get("Content-Type");
                    case "getInputStream" -> new ServletInputStream() {
                        private final ByteArrayInputStream in = new ByteArrayInputStream(payload);
                        @Override public boolean isFinished() { return in.available() == 0; }
                        @Override public boolean isReady() { return true; }
                        @Override public void setReadListener(ReadListener readListener) {}
                        @Override public int read() { return in.read(); }
                    };
                    default -> null;
                });
    }

    private static final class MockResponse {
        int status = 200;
        final Map<String, String> headers = new LinkedHashMap<>();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        String bodyString() {
            return out.toString(StandardCharsets.UTF_8);
        }

        HttpServletResponse asServletResponse() {
            return (HttpServletResponse) Proxy.newProxyInstance(
                    HttpServletResponse.class.getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setStatus" -> { status = (Integer) args[0]; yield null; }
                        case "setContentType" -> null;
                        case "setHeader", "addHeader" -> { headers.put((String) args[0], (String) args[1]); yield null; }
                        case "setContentLength" -> null;
                        case "isCommitted" -> false;
                        case "getOutputStream" -> new ServletOutputStream() {
                            @Override public boolean isReady() { return true; }
                            @Override public void setWriteListener(WriteListener writeListener) {}
                            @Override public void write(int b) { out.write(b); }
                        };
                        default -> null;
                    });
        }
    }

    private static final class InMemoryConfigRepo implements IModuleConfigRepository {
        private final Map<String, ModuleConfig> map = new LinkedHashMap<>();
        @Override public List<ModuleConfig> getAllModulesConfigurations() { return new ArrayList<>(map.values()); }
        @Override public boolean contains(String moduleID) { return map.containsKey(moduleID); }
        @Override public ModuleConfig get(String moduleID) { return map.get(moduleID); }
        @Override public void add(ModuleConfig... configList) { for (ModuleConfig c : configList) map.put(c.id, c); }
        @Override public void update(ModuleConfig... configList) { for (ModuleConfig c : configList) map.put(c.id, c); }
        @Override public void remove(String... moduleIDs) { for (String id : moduleIDs) map.remove(id); }
        @Override public void commit() {}
        @Override public void close() {}
        @Override public ModuleClassFinder getModuleClassFinder() { return new ModuleClassFinder(); }
    }
}
