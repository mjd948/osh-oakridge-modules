package com.botts.impl.sensor.phone;

import org.junit.Test;

import java.time.Instant;

import static org.junit.Assert.*;

public class PhoneEventTest {

    /** An event as OSCAR-MIKE's OscarExport.event() writes it. */
    static final String PHONE_EVENT = """
            {"v":1,"eventId":"20261126T120005Z-3f2a","startTime":"2026-11-26T12:00:05.000Z",
             "endTime":"2026-11-26T12:00:47.000Z","alarmKind":"GAMMA","alarmLevel":null,
             "maxGammaCps":912.4,"maxNeutronCps":0.5,"neutronBackgroundCps":0.117,"maxDoseUSvh":0.95,
             "peakSigma":14.2,"alarmFix":{"lat":35.9311,"lon":-84.3107},"model":"D3S","serial":"SGM900001",
             "identification":"Cs-137","nuclides":[{"name":"Cs-137","category":"Industrial","confidence":90.0}],
             "webId":{"enabled":false,"drf":"Kromek-D3S"}}""";

    @Test
    public void readsWhatThePhoneSends() {
        PhoneEvent e = PhoneEvent.parse(PHONE_EVENT);
        assertEquals("20261126T120005Z-3f2a", e.eventId());
        assertEquals(Instant.parse("2026-11-26T12:00:05Z"), e.startTime());
        assertEquals(Instant.parse("2026-11-26T12:00:47Z"), e.endTime());
        assertEquals("GAMMA", e.alarmKind());
        assertTrue(e.gammaAlarm());
        assertFalse(e.neutronAlarm());
        assertEquals("Gamma", e.alarmCategory());
        assertEquals(912.4, e.maxGammaCps(), 1e-9);
        assertEquals(0.117, e.neutronBackgroundCps(), 1e-9);
        assertTrue(e.hasAlarmFix());
        assertEquals(35.9311, e.alarmLat(), 1e-9);
        assertEquals(1, e.nuclides().size());
        assertEquals("Cs-137", e.nuclides().get(0).name());
        assertFalse(e.webIdEnabled());
        assertEquals("Kromek-D3S", e.webIdDrf());
    }

    @Test
    public void aCounterEventWithoutSpectrumOrFixStillReads() {
        PhoneEvent e = PhoneEvent.parse("""
                {"v":1,"eventId":"20261126T130000Z-0001","startTime":"2026-11-26T13:00:00.000Z",
                 "endTime":"2026-11-26T13:00:09.000Z","alarmKind":"NEUTRON","alarmLevel":4,
                 "maxGammaCps":null,"nuclides":[],"webId":{"enabled":false,"drf":null}}""");
        assertTrue(e.neutronAlarm());
        assertFalse(e.gammaAlarm());
        assertEquals("Neutron", e.alarmCategory());
        assertEquals(Integer.valueOf(4), e.alarmLevel());
        assertFalse(e.hasAlarmFix());
        assertNull(e.maxGammaCps());
    }

    @Test
    public void sameContentHashesTheSameWhateverTheMemberOrder() {
        PhoneEvent a = PhoneEvent.parse(PHONE_EVENT);
        PhoneEvent b = PhoneEvent.parse("""
                {"webId":{"drf":"Kromek-D3S","enabled":false},"nuclides":[{"confidence":90.0,"category":"Industrial","name":"Cs-137"}],
                 "identification":"Cs-137","serial":"SGM900001","model":"D3S","alarmFix":{"lon":-84.3107,"lat":35.9311},
                 "peakSigma":14.2,"maxDoseUSvh":0.95,"neutronBackgroundCps":0.117,"maxNeutronCps":0.5,"maxGammaCps":912.4,
                 "alarmLevel":null,"alarmKind":"GAMMA","endTime":"2026-11-26T12:00:47.000Z",
                 "startTime":"2026-11-26T12:00:05.000Z","eventId":"20261126T120005Z-3f2a","v":1}""");
        assertEquals(a.contentHash(), b.contentHash());

        PhoneEvent c = PhoneEvent.parse(PHONE_EVENT.replace("912.4", "913.0"));
        assertNotEquals(a.contentHash(), c.contentHash());
    }

    @Test
    public void refusesWhatItCannotRead() {
        assertRejected(null, "missing");
        assertRejected("{\"v\":1,\"startTime\":\"2026-11-26T12:00:00Z\"}", "eventId");
        assertRejected("{\"v\":1,\"eventId\":\"../../etc\",\"startTime\":\"2026-11-26T12:00:00Z\"}", "eventId");
        assertRejected("{\"v\":1,\"eventId\":\"e1\"}", "startTime");
        assertRejected("{\"v\":1,\"eventId\":\"e1\",\"startTime\":\"2026-11-26T12:00:00Z\",\"endTime\":\"2026-11-26T11:00:00Z\"}", "before");
        assertRejected("{\"v\":3,\"eventId\":\"e1\",\"startTime\":\"2026-11-26T12:00:00Z\"}", "version");
    }

    private static void assertRejected(String body, String messagePart) {
        try {
            PhoneEvent.parse(body);
            fail("Expected a rejection for " + body);
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage() + " should mention " + messagePart, e.getMessage().contains(messagePart));
        }
    }
}
