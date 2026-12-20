/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 ******************************************************************************/

package com.botts.impl.sensor.phone;

import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.Assert.*;

/**
 * The shared OSCAR-MIKE contract fixtures (resources phone/contract/v1). OSCAR-MIKE keeps a copy
 * of the same files and checks that its own serializers write them; this test checks that the
 * node reads them. Change a fixture here and in OSCAR-MIKE together (see its README).
 */
public class PhoneContractFixturesTest {

    static String fixture(String name) throws IOException {
        String path = "/phone/contract/v1/" + name;
        try (InputStream in = PhoneContractFixturesTest.class.getResourceAsStream(path)) {
            assertNotNull("missing fixture " + path, in);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    public void liveBatchFixtureParses() throws IOException {
        PhoneLiveBatch batch = PhoneLiveBatch.parse(fixture("live-batch.json"));
        assertEquals(1, batch.version());
        assertEquals("0.9.3", batch.device().appVersion());
        assertEquals("D3S", batch.detector().model());
        assertEquals(4096, batch.detector().channels());
        assertEquals(3, batch.samples().size());

        var quiet = batch.samples().get(0);
        assertEquals(Instant.parse("2026-11-26T12:00:00Z"), quiet.time());
        assertFalse(quiet.alarmActive());
        assertEquals(0.0812, quiet.doseUSvh(), 1e-9);
        assertEquals(4.0, quiet.fix().hAcc(), 1e-9);

        var alarm = batch.samples().get(1);
        assertTrue(alarm.gammaAlarm());
        assertEquals(7.85, alarm.sigma(), 1e-9);

        var both = batch.samples().get(2);
        assertNull(both.gammaCps());
        assertNull(both.fix());
        assertTrue(both.gammaAlarm() && both.neutronAlarm());
        assertEquals(Integer.valueOf(3), both.alarmLevel());
    }

    @Test
    public void eventFixtureParses() throws IOException {
        PhoneEvent e = PhoneEvent.parse(fixture("event.json"));
        assertEquals("20261126T120001Z-ab12", e.eventId());
        assertEquals(Instant.parse("2026-11-26T12:00:01Z"), e.startTime());
        assertEquals(Instant.parse("2026-11-26T12:00:09Z"), e.endTime());
        assertTrue(e.gammaAlarm());
        assertFalse(e.neutronAlarm());
        assertEquals(910.0, e.maxGammaCps(), 1e-9);
        assertEquals(0.25, e.neutronBackgroundCps(), 1e-9);
        assertTrue(e.hasAlarmFix());
        assertEquals(1, e.nuclides().size());
        assertEquals("Cs-137", e.nuclides().get(0).name());
        assertTrue(e.webIdEnabled());
        assertEquals("D3S", e.webIdDrf());
        assertEquals("Cs-137", e.identification());
    }

    @Test
    public void replyFixturesNameWhatTheHandlerWrites() throws IOException {
        // MobileIngestHandler writes these keys; the phone reads occupancyObsId and status.
        for (String key : new String[] {"status", "eventId", "occupancyObsId", "laneUid", "n42", "webId"})
            assertTrue("event-reply.json lacks " + key, fixture("event-reply.json").contains("\"" + key + "\""));
        for (String key : new String[] {"accepted", "dropped", "serverTime", "laneUid"})
            assertTrue("live-reply.json lacks " + key, fixture("live-reply.json").contains("\"" + key + "\""));
        for (String key : new String[] {"laneUid", "laneKey", "started", "connected", "serverTime"})
            assertTrue("lane-reply.json lacks " + key, fixture("lane-reply.json").contains("\"" + key + "\""));
        String pair = fixture("pairing-payload.json");
        for (String key : new String[] {"v", "type", "url", "lane", "token", "spkiSha256"})
            assertTrue("pairing-payload.json lacks " + key, pair.contains("\"" + key + "\""));
        assertTrue(pair.contains("\"oscar-mobile-pair\""));
        assertTrue(pair.contains("\"oscar_mob_"));
    }
}
