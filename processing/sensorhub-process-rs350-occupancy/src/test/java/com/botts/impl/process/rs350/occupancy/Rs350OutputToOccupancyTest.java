package com.botts.impl.process.rs350.occupancy;

import net.opengis.swe.v20.DataComponent;
import org.junit.After;
import org.junit.Test;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;

import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/**
 * Deterministic tests for {@link Rs350OutputToOccupancy} covering physical RS-350
 * Backpack continuous {@code Auto}/{@code Search} foreground streaming, drifted
 * device RTC clock sanitization, and backwards-compatible fixed-portal occupancy
 * tracking.
 */
public class Rs350OutputToOccupancyTest {

    private static final double DRIFTED_2022_SEC =
            Instant.parse("2022-05-17T01:44:41Z").toEpochMilli() / 1000.0;
    private static final long BASE_NOW_MILLIS =
            Instant.parse("2026-11-29T18:00:00Z").toEpochMilli();
    private static final long BASE_NANOS = 100_000_000_000L;

    private Rs350OutputToOccupancy process;

    @After
    public void tearDown() {
        if (process != null) {
            process.dispose();
            process = null;
        }
    }

    @Test
    public void continuousAutoBackpackStreamWithDrifted2022ClockStaysClearOverExtendedWindow() {
        process = new Rs350OutputToOccupancy();
        assertTrue(process.onStatusSample("Auto"));

        for (int sec = 0; sec < 75; sec++) {
            long nowMillis = BASE_NOW_MILLIS + sec * 1_000L;
            long nowNanos = BASE_NANOS + TimeUnit.SECONDS.toNanos(sec);
            process.onForegroundSample(DRIFTED_2022_SEC + sec, 479, 0, nowMillis, nowNanos);

            OccupancyExtended emitted = process.flushOutputsForTest(nowMillis);
            assertNull("Ambient non-alarming backpack frames must not emit an Occupancy", emitted);

            DataComponent dailyFile = process.getDailyFileOutputForTest();
            assertFalse("Idle Auto-mode RS-350 backpack must remain clear at t=" + sec + "s",
                    dailyFile.getComponent(DailyFileStruct.OCCUPIED_NAME).getData().getBooleanValue());
            assertFalse(dailyFile.getComponent(DailyFileStruct.ALARM_NAME).getData().getBooleanValue());
            assertEquals(0.0,
                    dailyFile.getComponent(DailyFileStruct.OCCUPANCY_START_TIME_NAME).getData().getDoubleValue(),
                    0.0);
        }
    }

    @Test
    public void continuousBackpackAlarmOpensAndClosesEpisodeWithSanitizedServerUtcOccupancy() {
        process = new Rs350OutputToOccupancy();
        process.onStatusSample("Search");

        // Idle heartbeats first
        process.onForegroundSample(DRIFTED_2022_SEC, 480, 1, BASE_NOW_MILLIS, BASE_NANOS);
        process.flushOutputsForTest(BASE_NOW_MILLIS);
        DataComponent dailyFile = process.getDailyFileOutputForTest();
        assertFalse(dailyFile.getComponent(DailyFileStruct.OCCUPIED_NAME).getData().getBooleanValue());

        // Alarm arrives at t=5s with a drifted 2022 <StartDateTime>
        long alarmNowMillis = BASE_NOW_MILLIS + 5_000L;
        double expectedAlarmStartSec = alarmNowMillis / 1000.0;
        assertTrue(process.onAlarmSample(DRIFTED_2022_SEC + 5.0, 2.0, "Gamma", alarmNowMillis));
        process.onForegroundSample(DRIFTED_2022_SEC + 5.0, 2_450, 1,
                alarmNowMillis, BASE_NANOS + TimeUnit.SECONDS.toNanos(5));
        assertNull("Occupancy must wait for OCCUPANCY_INTERVAL_MS before publishing",
                process.flushOutputsForTest(alarmNowMillis));

        assertTrue("Alarm in continuous backpack mode must mark dailyFile occupied",
                dailyFile.getComponent(DailyFileStruct.OCCUPIED_NAME).getData().getBooleanValue());
        assertTrue(dailyFile.getComponent(DailyFileStruct.ALARM_NAME).getData().getBooleanValue());
        assertEquals("Occupancy start time must be sanitized to server UTC, never 2022",
                expectedAlarmStartSec,
                dailyFile.getComponent(DailyFileStruct.OCCUPANCY_START_TIME_NAME).getData().getDoubleValue(),
                0.001);

        // At t=15s (10s after alarm), occupancy publishes and dailyFile returns cleanly to clear
        long publishNowMillis = alarmNowMillis + (long) Rs350OutputToOccupancy.OCCUPANCY_INTERVAL_MS;
        process.onForegroundSample(DRIFTED_2022_SEC + 15.0, 500, 0,
                publishNowMillis, BASE_NANOS + TimeUnit.SECONDS.toNanos(15));
        OccupancyExtended emitted = process.flushOutputsForTest(publishNowMillis);

        assertNotNull("Expected completed OccupancyExtended after OCCUPANCY_INTERVAL_MS", emitted);
        assertEquals("Gamma", emitted.getAlarmCategory());
        assertTrue(emitted.hasGammaAlarm());
        assertFalse(emitted.hasNeutronAlarm());
        assertEquals(expectedAlarmStartSec, emitted.getStartTime(), 0.001);
        assertEquals(expectedAlarmStartSec + 2.0, emitted.getEndTime(), 0.001);
        assertEquals(expectedAlarmStartSec, emitted.getSamplingTime(), 0.001);

        assertFalse("Backpack must return to clear once alarm episode publishes",
                dailyFile.getComponent(DailyFileStruct.OCCUPIED_NAME).getData().getBooleanValue());
        assertFalse(dailyFile.getComponent(DailyFileStruct.ALARM_NAME).getData().getBooleanValue());
        assertEquals(0.0,
                dailyFile.getComponent(DailyFileStruct.OCCUPANCY_START_TIME_NAME).getData().getDoubleValue(),
                0.0);
    }

    @Test
    public void fixedPortalModeSanitizesDrifted2022ForegroundStartTimeWithoutBreakingOccupancyLifecycle() {
        process = new Rs350OutputToOccupancy();

        // No Auto/Search status -> standard portal Foreground-driven occupancy
        process.onForegroundSample(DRIFTED_2022_SEC, 1_100, 2, BASE_NOW_MILLIS, BASE_NANOS);
        process.flushOutputsForTest(BASE_NOW_MILLIS);

        DataComponent dailyFile = process.getDailyFileOutputForTest();
        assertTrue("Portal RS-350 foreground must still report occupied",
                dailyFile.getComponent(DailyFileStruct.OCCUPIED_NAME).getData().getBooleanValue());
        assertEquals("Drifted 2022 foreground timestamp must be clamped to server UTC to avoid instant fault",
                BASE_NOW_MILLIS / 1000.0,
                dailyFile.getComponent(DailyFileStruct.OCCUPANCY_START_TIME_NAME).getData().getDoubleValue(),
                0.001);
    }

    @Test
    public void lateArrivingAutoStatusImmediatelyClearsPrematureForegroundOccupancy() {
        process = new Rs350OutputToOccupancy();

        // Foreground arrives before Status due to asynchronous EventBus delivery
        process.onForegroundSample(DRIFTED_2022_SEC, 479, 0, BASE_NOW_MILLIS, BASE_NANOS);
        process.flushOutputsForTest(BASE_NOW_MILLIS);
        DataComponent dailyFile = process.getDailyFileOutputForTest();
        assertTrue(dailyFile.getComponent(DailyFileStruct.OCCUPIED_NAME).getData().getBooleanValue());

        // Status arrives 10 ms later declaring Auto mode -> immediately clears occupied state
        assertTrue(process.onStatusSample("Auto"));
        process.flushOutputsForTest(BASE_NOW_MILLIS + 10L);
        assertFalse(dailyFile.getComponent(DailyFileStruct.OCCUPIED_NAME).getData().getBooleanValue());
        assertEquals(0.0,
                dailyFile.getComponent(DailyFileStruct.OCCUPANCY_START_TIME_NAME).getData().getDoubleValue(),
                0.0);
    }
}
