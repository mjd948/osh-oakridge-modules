package com.botts.impl.service.oscar.admin;

import com.botts.impl.system.lane.config.D5RPMConfig;
import com.botts.impl.system.lane.config.PhoneRPMConfig;
import com.botts.impl.system.lane.config.RS350RPMConfig;
import com.botts.impl.system.lane.config.RapiscanRPMConfig;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.google.gson.JsonObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The admin API's Mobile Detectors endpoints accept an OSCAR-MIKE phone as well as the RS-350
 * and Kromek D5, and leave out the endpoint fields a phone does not use.
 */
public class AdminMobilePhoneDetectorTest {

    private static JsonObject mobileConfig(String detectorClass) {
        JsonObject det = new JsonObject();
        det.addProperty(AdminConfigJsonCodec.OBJ_CLASS_FIELD, detectorClass);
        det.addProperty("remoteHost", "");
        det.addProperty("remotePort", 8000);
        JsonObject cfg = new JsonObject();
        cfg.add("detectorConfig", det);
        return cfg;
    }

    @Test
    public void acceptsPhoneDetectorAndDropsItsUnusedEndpoint() {
        JsonObject cfg = mobileConfig(PhoneRPMConfig.class.getName());
        cfg.getAsJsonObject("detectorConfig").addProperty("silenceTimeoutSeconds", 45);

        AdminLaneAndServiceFacade.validateMobileDetectorConfigJson(cfg);

        JsonObject det = cfg.getAsJsonObject("detectorConfig");
        assertFalse(det.has("remoteHost"));
        assertFalse(det.has("remotePort"));
        assertEquals(45, det.get("silenceTimeoutSeconds").getAsInt());
    }

    @Test
    public void keepsEndpointForDialOutDetectors() {
        for (Class<?> cls : new Class<?>[] {RS350RPMConfig.class, D5RPMConfig.class}) {
            JsonObject cfg = mobileConfig(cls.getName());
            AdminLaneAndServiceFacade.validateMobileDetectorConfigJson(cfg);
            assertTrue(cfg.getAsJsonObject("detectorConfig").has("remoteHost"));
            assertEquals(8000, cfg.getAsJsonObject("detectorConfig").get("remotePort").getAsInt());
        }
    }

    @Test
    public void rejectsFixedPortalDetectors() {
        JsonObject cfg = mobileConfig(RapiscanRPMConfig.class.getName());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AdminLaneAndServiceFacade.validateMobileDetectorConfigJson(cfg));
        assertTrue(e.getMessage().contains("OSCAR-MIKE phone"));
    }

    @Test
    public void describesPhoneType() {
        assertEquals("OSCAR_MIKE_PHONE", AdminLaneAndServiceFacade.describeRpmType(new PhoneRPMConfig()));
        assertEquals("RS350", AdminLaneAndServiceFacade.describeRpmType(new RS350RPMConfig()));
    }

    @Test
    public void supportedDetectorListIsTheOneSourceOfTruth() {
        assertEquals(3, MobileDetectorSystem.SUPPORTED_DETECTOR_CONFIGS.size());
        assertTrue(MobileDetectorSystem.isSupportedDetectorConfig(PhoneRPMConfig.class.getName()));
        assertFalse(MobileDetectorSystem.isSupportedDetectorConfig(RapiscanRPMConfig.class.getName()));
        assertTrue(MobileDetectorSystem.unusedDetectorFields(RS350RPMConfig.class).isEmpty());
    }
}
