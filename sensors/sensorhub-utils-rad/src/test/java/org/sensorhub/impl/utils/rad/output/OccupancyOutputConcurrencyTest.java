package org.sensorhub.impl.utils.rad.output;

import org.junit.Test;
import org.sensorhub.api.data.DataEvent;
import org.sensorhub.api.data.IDataProducer;
import org.sensorhub.impl.utils.rad.model.Occupancy;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class OccupancyOutputConcurrencyTest {

    @Test
    public void callbackRemovalDuringAugmentationUsesStableSnapshot() {
        IDataProducer producer = mock(IDataProducer.class);
        when(producer.getUniqueIdentifier()).thenReturn("urn:test:occupancy:concurrency");
        TestOutput output = new TestOutput(producer);
        AtomicInteger firstCalls = new AtomicInteger();
        AtomicInteger secondCalls = new AtomicInteger();
        AtomicReference<OccupancyOutput.OccupancyCallback> first = new AtomicReference<>();
        AtomicReference<OccupancyOutput.OccupancyCallback> second = new AtomicReference<>();
        first.set(occupancy -> {
            firstCalls.incrementAndGet();
            output.removeOccupancyCallback(first.get());
            output.removeOccupancyCallback(second.get());
        });
        second.set(occupancy -> secondCalls.incrementAndGet());
        output.addOccupancyCallback(first.get());
        output.addOccupancyCallback(second.get());

        output.invokeCallbacks(new Occupancy.Builder().startTime(1.0).build());
        assertEquals(1, firstCalls.get());
        assertEquals("Copy-on-write iteration must finish the dispatched snapshot",
                1, secondCalls.get());

        output.invokeCallbacks(new Occupancy.Builder().startTime(2.0).build());
        assertEquals(1, firstCalls.get());
        assertEquals(1, secondCalls.get());
    }

    @Test
    public void concurrentSetDataPublishesWithoutMutatingSchemaOrLeakingPerInstancePools() throws Exception {
        // Creating transient OccupancyOutput instances (as Occupancy.fromOccupancy / tests do)
        // must reuse the shared virtual-thread executor and daemon timeout scheduler.
        int threadsBefore = Thread.activeCount();
        for (int i = 0; i < 16; i++) {
            new OccupancyOutput<>(mock(IDataProducer.class)).getRecordDescription();
        }
        int threadsAfter = Thread.activeCount();
        assertTrue("Transient OccupancyOutput instantiation must not leak per-instance thread pools (before="
                        + threadsBefore + ", after=" + threadsAfter + ")",
                threadsAfter <= threadsBefore + 4);

        IDataProducer producer = mock(IDataProducer.class);
        when(producer.getUniqueIdentifier()).thenReturn("urn:test:occupancy:concurrency");
        TestOutput output = new TestOutput(producer);
        int totalEvents = 20;
        CountDownLatch latch = new CountDownLatch(totalEvents);
        Set<Integer> seenCounts = ConcurrentHashMap.newKeySet();
        output.registerListener(event -> {
            if (event instanceof DataEvent de && de.getRecords() != null && de.getRecords().length > 0) {
                Occupancy parsed = Occupancy.toOccupancy(de.getRecords()[0]);
                seenCounts.add(parsed.getOccupancyCount());
                latch.countDown();
            }
        });

        for (int i = 1; i <= totalEvents; i++) {
            output.setData(new Occupancy.Builder()
                    .samplingTime(1000.0 + i)
                    .occupancyCount(i)
                    .startTime(995.0 + i)
                    .endTime(1000.0 + i)
                    .gammaAlarm(i % 2 == 0)
                    .neutronAlarm(false)
                    .build());
        }

        assertTrue("All concurrent occupancy publishes should complete promptly",
                latch.await(5, TimeUnit.SECONDS));
        assertEquals(totalEvents, seenCounts.size());
        assertFalse("Shared SWE record description template must never have mutable DataBlock attached",
                output.getRecordDescription().hasData());
    }

    private static final class TestOutput extends OccupancyOutput<IDataProducer> {
        private TestOutput(IDataProducer parentSensor) {
            super(parentSensor);
        }

        private void invokeCallbacks(Occupancy occupancy) {
            augmentOccupancy(occupancy);
        }
    }
}
