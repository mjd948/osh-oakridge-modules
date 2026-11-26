package com.botts.impl.sensor.phone;

import org.junit.Test;

import java.time.Instant;

import static org.junit.Assert.*;

public class PhoneLiveBatchTest {

    /** A body as OSCAR-MIKE's liveBatch() writes it (core/remote/OscarFeed.kt). */
    static final String PHONE_BODY = """
            {"v":1,
             "device":{"appVersion":"0.9.3","batteryPct":81},
             "detector":{"kind":"d3s","manufacturer":"Kromek","model":"D3S","serial":"SGM900001",
                         "firmware":"2.1","batteryPct":64,"neutronCapable":true,"spectrum":true,"channels":4096},
             "samples":[
               {"t":"2026-11-26T12:00:00.000Z","gCps":152.3,"nCps":0.25,"doseUSvh":0.0812,"sigma":0.4,
                "alarm":{"active":false,"kind":"NONE","level":null},
                "fix":{"lat":35.9311,"lon":-84.3107,"alt":260.0,"hAcc":4.0,"t":"2026-11-26T11:59:59.500Z"}},
               {"t":"2026-11-26T12:00:01.000Z","gCps":910.0,"nCps":0.5,
                "alarm":{"active":true,"kind":"GAMMA","level":null}},
               {"t":"2026-11-26T12:00:02.000Z","gCps":null,
                "alarm":{"active":true,"kind":"gamma_neutron","level":3},
                "fix":{"lat":0.0,"lon":0.0}}
             ]}""";

    @Test
    public void readsWhatThePhoneSends() {
        PhoneLiveBatch batch = PhoneLiveBatch.parse(PHONE_BODY);
        assertEquals(1, batch.version());
        assertEquals("0.9.3", batch.device().appVersion());
        assertEquals(Integer.valueOf(81), batch.device().batteryPct());
        assertEquals("D3S", batch.detector().model());
        assertEquals(4096, batch.detector().channels());
        assertTrue(batch.detector().neutronCapable());
        assertEquals(3, batch.samples().size());

        var s0 = batch.samples().get(0);
        assertEquals(Instant.parse("2026-11-26T12:00:00Z"), s0.time());
        assertEquals(152.3, s0.gammaCps(), 1e-9);
        assertEquals(0.25, s0.neutronCps(), 1e-9);
        assertEquals(0.0812, s0.doseUSvh(), 1e-9);
        assertFalse(s0.alarmActive());
        assertFalse(s0.gammaAlarm());
        assertEquals(PhoneLiveBatch.KIND_NONE, s0.alarmKind());
        assertNotNull(s0.fix());
        assertEquals(Instant.parse("2026-11-26T11:59:59.500Z"), s0.fix().time());
        assertEquals(260.0, s0.fix().alt(), 1e-9);

        var s1 = batch.samples().get(1);
        assertTrue(s1.gammaAlarm());
        assertFalse(s1.neutronAlarm());
        assertNull(s1.doseUSvh());
        assertNull(s1.fix());

        var s2 = batch.samples().get(2);
        assertNull("a null rate is absent", s2.gammaCps());
        assertEquals(PhoneLiveBatch.KIND_GAMMA_NEUTRON, s2.alarmKind());
        assertTrue(s2.gammaAlarm());
        assertTrue(s2.neutronAlarm());
        assertEquals(Integer.valueOf(3), s2.alarmLevel());
        assertNull("a 0,0 fix is no fix", s2.fix());
    }

    @Test
    public void acceptsEpochSecondsToo() {
        var batch = PhoneLiveBatch.parse("{\"v\":1,\"samples\":[{\"t\":1795003200.25,\"gCps\":10}]}");
        assertEquals(Instant.ofEpochMilli(1_795_003_200_250L), batch.samples().get(0).time());
        assertNull(batch.device());
        assertNull(batch.detector());
    }

    @Test
    public void refusesWhatItCannotRead() {
        assertRejected("not json", "valid JSON");
        assertRejected("[1,2]", "JSON object");
        assertRejected("{\"v\":2,\"samples\":[]}", "version");
        assertRejected("{\"v\":1}", "samples");
        assertRejected("{\"v\":1,\"samples\":[{\"gCps\":1}]}", "no time");
        assertRejected("{\"v\":1,\"samples\":[{\"t\":\"yesterday\"}]}", "ISO-8601");

        StringBuilder many = new StringBuilder("{\"v\":1,\"samples\":[");
        for (int i = 0; i <= PhoneLiveBatch.MAX_SAMPLES; i++)
            many.append(i == 0 ? "" : ",").append("{\"t\":").append(1_795_000_000 + i).append('}');
        many.append("]}");
        assertRejected(many.toString(), "Too many samples");
    }

    @Test
    public void unknownAlarmKindsCountAsGamma() {
        assertEquals("GAMMA", PhoneLiveBatch.normalizeKind("whatever", true));
        assertEquals("NONE", PhoneLiveBatch.normalizeKind("whatever", false));
        assertEquals("GAMMA_NEUTRON", PhoneLiveBatch.normalizeKind("Neutron-Gamma", true));
        assertEquals("NEUTRON", PhoneLiveBatch.normalizeKind(" neutron ", true));
    }

    private static void assertRejected(String body, String messagePart) {
        try {
            PhoneLiveBatch.parse(body);
            fail("Expected a rejection for " + body);
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage() + " should mention " + messagePart, e.getMessage().contains(messagePart));
        }
    }
}
