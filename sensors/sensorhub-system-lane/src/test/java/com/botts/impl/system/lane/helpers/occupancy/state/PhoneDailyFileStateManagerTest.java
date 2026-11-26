package com.botts.impl.system.lane.helpers.occupancy.state;

import com.botts.impl.sensor.phone.PhonePushConfig;
import com.botts.impl.sensor.phone.PhonePushSensor;
import com.botts.impl.sensor.phone.output.PhoneDailyFileOutput;
import net.opengis.swe.v20.DataComponent;
import org.junit.Test;

import java.time.Instant;

import static org.junit.Assert.*;

/**
 * The lane routes a phone through {@link Rs350StateManager} (OccupancyWrapper.stateManagerFor), so
 * the phone driver's dailyFile record must carry the fields that manager parses.
 */
public class PhoneDailyFileStateManagerTest {

    @Test
    public void phoneDailyFileIsParsedByRs350StateManager() throws Exception {
        PhonePushSensor phone = new PhonePushSensor();
        PhonePushConfig config = new PhonePushConfig();
        config.id = "phone-rpm";
        config.serialNumber = "phone-1";
        phone.setConfiguration(config);
        phone.init();
        PhoneDailyFileOutput output = (PhoneDailyFileOutput) phone.getOutputs().get(PhoneDailyFileOutput.NAME);
        DataComponent record = output.getRecordDescription().copy();

        Rs350StateManager manager = new Rs350StateManager();
        Instant t0 = Instant.parse("2026-11-26T12:00:00Z");

        output.publish(t0.toEpochMilli(), false, 0);
        record.setData(output.getLatestRecord());
        assertTrue("an idle phone sample is a recognised state", manager.updateDailyFile(record, t0));
        assertFalse(manager.hasActiveOccupancy());

        Instant alarmStart = t0.plusSeconds(5);
        output.publish(t0.plusSeconds(6).toEpochMilli(), true, alarmStart.toEpochMilli());
        record.setData(output.getLatestRecord());
        assertTrue(manager.updateDailyFile(record, t0.plusSeconds(6)));
        assertTrue(manager.hasActiveOccupancy());
        assertEquals(alarmStart, manager.getOccupancyStartTimeHint());

        output.publish(t0.plusSeconds(20).toEpochMilli(), false, 0);
        record.setData(output.getLatestRecord());
        assertTrue(manager.updateDailyFile(record, t0.plusSeconds(20)));
        assertFalse(manager.hasActiveOccupancy());
    }
}
