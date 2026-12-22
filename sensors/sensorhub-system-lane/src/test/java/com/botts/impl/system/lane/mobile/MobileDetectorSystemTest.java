package com.botts.impl.system.lane.mobile;

import com.botts.impl.sensor.rs350.RS350Sensor;
import com.botts.impl.system.lane.config.CustomCameraConfig;
import com.botts.impl.system.lane.config.LaneOptionsConfig;
import com.botts.impl.system.lane.config.OcrConfig;
import com.botts.impl.system.lane.config.RS350RPMConfig;
import com.botts.impl.system.lane.config.RapiscanRPMConfig;
import com.botts.impl.system.lane.config.WebRelayConfig;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import org.junit.After;
import org.junit.Test;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.impl.SensorHub;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class MobileDetectorSystemTest {

    private SensorHub hub;

    @After
    public void tearDown() {
        if (hub != null) {
            hub.stop();
            hub = null;
        }
    }

    @Test
    public void enforcesMobileConstraintsPreservesLaneUidAndAdvertisesMobileSensorMlMetadata() throws Exception {
        hub = new SensorHub();
        hub.start();
        var reg = hub.getModuleRegistry();

        // 1. Rejects non-mobile RPM types such as Rapiscan
        MobileDetectorConfig invalidCfg = (MobileDetectorConfig) reg.createModuleConfig(new MobileDetectorDescriptor());
        invalidCfg.id = UUID.randomUUID().toString();
        invalidCfg.name = "Bad Mobile";
        invalidCfg.uniqueID = "bad-mobile";
        invalidCfg.autoStart = false;
        RapiscanRPMConfig rapiscan = new RapiscanRPMConfig();
        rapiscan.remoteHost = "198.51.100.99";
        rapiscan.remotePort = 10001;
        invalidCfg.detectorConfig = rapiscan;

        MobileDetectorSystem invalidModule = (MobileDetectorSystem) reg.loadModule(invalidCfg);
        try {
            invalidModule.init();
        } catch (SensorHubException expectedSync) {
            // Synchronous init path
        }
        long errDeadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (invalidModule.getCurrentError() == null && System.nanoTime() < errDeadline) {
            Thread.sleep(20L);
        }
        assertNotNull("Expected MobileDetectorSystem to reject Rapiscan detector config",
                invalidModule.getCurrentError());

        // 2. Valid RS-350 mobile backpack clears portal options, sets location output, preserves urn:osh:system:lane:* UID,
        // and sets MobileDetectorLane definition + oscar:mobile-detector:true keyword
        MobileDetectorConfig mobileCfg = (MobileDetectorConfig) reg.createModuleConfig(new MobileDetectorDescriptor());
        mobileCfg.id = UUID.randomUUID().toString();
        mobileCfg.name = "Patrol RS350";
        mobileCfg.uniqueID = "patrol-rs350";
        mobileCfg.autoStart = false;
        mobileCfg.operationalViewKeys = new ArrayList<>(List.of("roving-team"));

        // Populate portal-only options that MobileDetectorSystem must strip on init
        mobileCfg.laneOptionsConfig = new LaneOptionsConfig();
        CustomCameraConfig strayCam = new CustomCameraConfig();
        strayCam.remoteHost = "198.51.100.70:8554";
        strayCam.streamPath = "/cam";
        mobileCfg.laneOptionsConfig.ffmpegConfig = new ArrayList<>(List.of(strayCam));
        mobileCfg.ocrConfig = new OcrConfig();
        mobileCfg.ocrConfig.enabled = true;
        mobileCfg.webRelayConfig = new WebRelayConfig();
        mobileCfg.webRelayConfig.enabled = true;

        try (ServerSocket mockRs350 = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            RS350RPMConfig rs350 = new RS350RPMConfig();
            rs350.remoteHost = "127.0.0.1";
            rs350.remotePort = mockRs350.getLocalPort();
            mobileCfg.detectorConfig = rs350;

            MobileDetectorSystem mobile = (MobileDetectorSystem) reg.loadModule(mobileCfg);
            mobile.init();
            assertTrue(mobile.waitForState(ModuleEvent.ModuleState.INITIALIZED, 5_000));

            assertEquals("urn:osh:system:lane:patrol-rs350", mobile.getUniqueIdentifier());
            assertFalse(mobile.getConfiguration().ocrConfig.enabled);
            assertFalse(mobile.getConfiguration().webRelayConfig.enabled);
            assertNull(mobile.getOutputs().get("vehicleOcr"));
            assertNull(mobile.getCommandInputs().get("laneRelay"));

            RS350Sensor rs350Child = mobile.getMembers().values().stream()
                    .filter(RS350Sensor.class::isInstance)
                    .map(RS350Sensor.class::cast)
                    .findFirst()
                    .orElse(null);
            assertNotNull("Expected RS350Sensor child module", rs350Child);
            assertTrue(rs350Child.getConfiguration().outputs.enableLocationOutput);
            assertNotNull("Expected initialized location output on mobile RS-350 child",
                    rs350Child.getOutputs().get("location"));

            var sml = mobile.getCurrentDescription();
            assertNotNull(sml);
            assertEquals(MobileDetectorSystem.MOBILE_DETECTOR_SYSTEM_DEFINITION, sml.getDefinition());

            List<String> keywords = new ArrayList<>();
            sml.getKeywordsList().forEach(kwList -> keywords.addAll(kwList.getKeywordList()));
            assertTrue(keywords.contains(MobileDetectorSystem.MOBILE_DETECTOR_KEYWORD));
            assertTrue(keywords.contains("oscar:view:roving-team"));
            assertFalse("Mobile detector must not advertise portal extended-occupancy threshold keyword",
                    keywords.stream().anyMatch(k -> k.startsWith("oscar:extended-occupancy-threshold-min:")));
            assertFalse("Mobile detector must not advertise portal webrelay keyword",
                    keywords.contains("oscar:webrelay-enabled:true"));
        }
    }
}
