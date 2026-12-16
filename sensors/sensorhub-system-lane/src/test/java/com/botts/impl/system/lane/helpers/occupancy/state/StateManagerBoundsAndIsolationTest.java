package com.botts.impl.system.lane.helpers.occupancy.state;

import net.opengis.swe.v20.DataComponent;
import org.junit.Test;
import org.sensorhub.impl.utils.rad.RADHelper;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class StateManagerBoundsAndIsolationTest {

    @Test
    public void listenerSeesUpdatedStateOutsideLockAndExceptionsAreIsolated() {
        TestStateManager manager = new TestStateManager();
        AtomicReference<StateManager.State> observedStateInsideListener = new AtomicReference<>();
        AtomicBoolean lockHeldDuringCallback = new AtomicBoolean(true);
        AtomicInteger secondListenerCalls = new AtomicInteger();

        manager.addListener((from, to) -> {
            observedStateInsideListener.set(manager.getCurrentState());
            lockHeldDuringCallback.set(manager.lock.isHeldByCurrentThread());
            throw new RuntimeException("simulated listener failure");
        });
        manager.addListener((from, to) -> secondListenerCalls.incrementAndGet());

        manager.occupied = true;
        Instant t0 = Instant.parse("2026-12-13T12:00:00Z");
        assertTrue(manager.updateDailyFile(sample(), t0));

        assertEquals(StateManager.State.OCCUPANCY, observedStateInsideListener.get());
        assertFalse("Listeners must execute outside StateManager lock", lockHeldDuringCallback.get());
        assertEquals("Second listener must still run when first listener throws", 1, secondListenerCalls.get());
        assertEquals(StateManager.State.OCCUPANCY, manager.getCurrentState());
        assertEquals(t0, manager.getOccupancyStartTimeHint());
    }

    @Test
    public void aspectStateManagerHandlesNullDailyFileSafely() {
        AspectStateManager aspectManager = new AspectStateManager();
        assertFalse(aspectManager.updateDailyFile(null, Instant.now()));
        assertEquals(StateManager.State.NON_OCCUPANCY, aspectManager.getCurrentState());
    }

    @Test
    public void aspectStateManagerClearsStaleDailyParsedOnMalformedFrame() {
        AspectStateManager aspectManager = new AspectStateManager();
        Instant t0 = Instant.parse("2026-12-15T12:00:00Z");

        DataComponent valid = aspectDailySample("0,1,0,0,0,0,0,0,0,1");
        assertTrue(aspectManager.updateDailyFile(valid, t0));
        assertNotNull(aspectManager.dailyParsed);

        DataComponent malformed = aspectDailySample("0,not-an-int,0,0,0,0,0,0,0,1");
        assertFalse(aspectManager.updateDailyFile(malformed, t0.plusSeconds(1)));
        assertNull("Stale dailyParsed must be cleared when a subsequent sample fails parsing",
                aspectManager.dailyParsed);

        assertFalse(aspectManager.updateDailyFile(null, t0.plusSeconds(2)));
        assertNull(aspectManager.dailyParsed);
    }

    private static DataComponent aspectDailySample(String payload) {
        var record = new RADHelper().createRecord()
                .name("dailyFile")
                .addField("ts", new RADHelper().createText().name("ts").build())
                .addField("message", new RADHelper().createText().name("message").build())
                .build();
        record.renewDataBlock();
        record.getData().setStringValue(0, "ts");
        record.getData().setStringValue(1, payload);
        return record;
    }

    private static DataComponent sample() {
        var record = new RADHelper().createRecord()
                .name("dailyFile")
                .addField("message", new RADHelper().createText().name("message").build())
                .build();
        record.renewDataBlock();
        record.getData().setStringValue(0, "sample");
        return record;
    }

    private static final class TestStateManager extends StateManager {
        boolean occupied;

        @Override
        protected boolean isAlarming() {
            return false;
        }

        @Override
        protected boolean isOccupied() {
            return occupied;
        }

        @Override
        protected boolean isNonOccupied() {
            return !occupied;
        }

        @Override
        protected boolean parseDailyFile() {
            return dailyFile != null && dailyFile.hasData();
        }
    }
}
