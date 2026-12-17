package com.botts.impl.service.oscar.diagnostics;

import com.botts.impl.system.lane.AdjudicationControl;
import org.junit.Test;
import org.sensorhub.impl.utils.rad.model.Adjudication;

import java.time.Instant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AdjudicationEventRevisionLogTest {

    private static AdjudicationControl.AdjudicationAuditEvent sampleEvent(String obsId, int code) {
        Adjudication adj = new Adjudication.Builder()
                .adjudicationCode(code)
                .feedback("ok")
                .occupancyObsId(obsId)
                .build();
        return new AdjudicationControl.AdjudicationAuditEvent(
                "urn:osh:system:lane:lane-01",
                "Lane01",
                obsId,
                "cmd-" + obsId,
                "operator",
                Instant.parse("2026-12-16T15:00:00Z"),
                Instant.parse("2026-12-16T14:59:50Z"),
                true,
                null,
                true,
                false,
                adj
        );
    }

    @Test
    public void tracksMonotonicRevisionsAndDeltasWithoutReset() {
        AdjudicationEventRevisionLog log = new AdjudicationEventRevisionLog(4);

        var initial = log.snapshotSince(-1L);
        assertEquals(0L, initial.revision());
        assertFalse(initial.reset());
        assertTrue(initial.events().isEmpty());

        log.record(sampleEvent("obs-1", 4));
        log.record(sampleEvent("obs-2", 9999));

        var delta0 = log.snapshotSince(0L);
        assertEquals(2L, delta0.revision());
        assertFalse(delta0.reset());
        assertEquals(2, delta0.events().size());
        assertEquals("obs-1", delta0.events().get(0).occupancyObsId());
        assertEquals("obs-2", delta0.events().get(1).occupancyObsId());
        assertEquals(9999, delta0.events().get(1).adjudicationCode());

        var delta1 = log.snapshotSince(1L);
        assertEquals(2L, delta1.revision());
        assertFalse(delta1.reset());
        assertEquals(1, delta1.events().size());
        assertEquals("obs-2", delta1.events().get(0).occupancyObsId());

        var upToDate = log.snapshotSince(2L);
        assertEquals(2L, upToDate.revision());
        assertFalse(upToDate.reset());
        assertTrue(upToDate.events().isEmpty());
    }

    @Test
    public void flagsResetOnServerRestartOrRingBufferOverflow() {
        AdjudicationEventRevisionLog log = new AdjudicationEventRevisionLog(3);
        for (int i = 1; i <= 5; i++) {
            log.record(sampleEvent("obs-" + i, 9));
        }

        // Retained revisions are 3, 4, 5 -> since=2 is exact boundary (no gap), since=1 overflowed.
        var boundary = log.snapshotSince(2L);
        assertEquals(5L, boundary.revision());
        assertFalse(boundary.reset());
        assertEquals(3, boundary.events().size());

        var overflow = log.snapshotSince(1L);
        assertEquals(5L, overflow.revision());
        assertTrue(overflow.reset());
        assertEquals(3, overflow.events().size());

        var restarted = log.snapshotSince(99L);
        assertEquals(5L, restarted.revision());
        assertTrue(restarted.reset());
        assertTrue(restarted.events().isEmpty());
    }
}
