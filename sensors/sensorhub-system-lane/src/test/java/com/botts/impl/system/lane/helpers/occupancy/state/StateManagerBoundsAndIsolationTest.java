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
