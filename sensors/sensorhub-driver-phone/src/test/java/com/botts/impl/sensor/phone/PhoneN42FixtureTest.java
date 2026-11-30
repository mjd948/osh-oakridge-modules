package com.botts.impl.sensor.phone;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.utils.rad.output.N42Output;
import org.sensorhub.impl.utils.rad.webid.WebIdAnalyzer;
import org.vast.swe.fast.JsonDataWriterGson;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

/**
 * The N42 a phone attaches to an alarm, in the layout OSCAR-MIKE writes (OscarExport.alarmN42 /
 * N42.seriesToString, namespace {@code N42/2011}): a 4096-channel D3S Foreground with its neutron
 * counts and alarm position, a Background, the operator's Remark and a RadAlarm. It must reach the
 * lane's n42Report as one foreground and one background, tied to the occupancy.
 */
public class PhoneN42FixtureTest {

    static final String FIXTURE = "/phone/phone-d3s-alarm-4096.n42";

    static byte[] fixture() throws Exception {
        try (InputStream in = PhoneN42FixtureTest.class.getResourceAsStream(FIXTURE)) {
            assertNotNull("missing " + FIXTURE, in);
            return in.readAllBytes();
        }
    }

    @Test
    public void phoneN42ParsesIntoOneForegroundAndOneBackgroundOnTheOccupancy() throws Exception {
        byte[] raw = fixture();
        assertTrue(new String(raw, StandardCharsets.UTF_8).contains("http://physics.nist.gov/N42/2011/N42"));
        assertTrue(WebIdAnalyzer.isSpectroscopicPayload("20261126T120005Z-3f2a.n42", raw));

        WebIdAnalyzer analyzer = new WebIdAnalyzer(null, null);
        String xml = analyzer.toEnrichedN42Xml(raw, "20261126T120005Z-3f2a.n42");
        assertNotNull(xml);

        SensorSystem lane = new SensorSystem() {
            @Override
            public String getUniqueIdentifier() {
                return "urn:osh:system:lane:phone-1";
            }
        };
        N42Output<SensorSystem> output = new N42Output<>(lane);
        output.onNewMessage(xml, "20261126T120005Z-3f2a.n42", "occ-obs-42");

        JsonObject record = toJson(output);
        assertEquals("occ-obs-42", record.get("occupancyObsId").getAsString());
        assertEquals("20261126T120005Z-3f2a.n42", record.get("fileName").getAsString());

        JsonArray fg = record.getAsJsonArray("foregroundReports");
        JsonArray bg = record.getAsJsonArray("backgroundReports");
        assertEquals(1, fg.size());
        assertEquals(1, bg.size());

        JsonObject fg0 = fg.get(0).getAsJsonObject();
        assertEquals(4096, fg0.get("linearSpectrumCount").getAsInt());
        assertEquals(4096, fg0.getAsJsonArray("linearSpectrum").size());
        assertEquals(19442.0, fg0.get("gammaGrossCount").getAsDouble(), 0.5);
        assertEquals(9.0, fg0.get("neutronGrossCount").getAsDouble(), 0.01);
        assertEquals(41.8, fg0.get("duration").getAsDouble(), 0.01);

        JsonObject bg0 = bg.get(0).getAsJsonObject();
        assertEquals(4096, bg0.get("linearSpectrumCount").getAsInt());
        assertEquals(25083.0, bg0.get("gammaGrossCount").getAsDouble(), 0.5);

        JsonArray alarms = record.getAsJsonArray("alarmReports");
        assertTrue(alarms.size() >= 1);
        String description = alarms.get(0).getAsJsonObject().get("alarmDescription").getAsString();
        assertTrue(description, description.contains("Cs-137"));
    }

    static JsonObject toJson(N42Output<?> output) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        JsonDataWriterGson writer = new JsonDataWriterGson();
        writer.setDataComponents(output.getRecordDescription().copy());
        writer.setOutput(out);
        writer.write(output.getLatestRecord());
        writer.flush();
        return JsonParser.parseString(out.toString(StandardCharsets.UTF_8)).getAsJsonObject();
    }
}
