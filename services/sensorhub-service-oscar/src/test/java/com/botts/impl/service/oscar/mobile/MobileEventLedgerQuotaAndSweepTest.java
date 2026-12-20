package com.botts.impl.service.oscar.mobile;

import com.botts.impl.service.bucket.filesystem.FileSystemBucketStore;
import com.botts.impl.service.bucket.util.InvalidRequestException;
import com.botts.impl.service.bucket.util.ServiceErrors;
import com.google.gson.JsonObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.datastore.DataStoreException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.Assert.*;

/**
 * Verifies per-lane quota (507), total mobile bucket quota (507), and 90-day LINKED raw .n42
 * spool cleanup (retaining compact JSON idempotency receipts and sparing queued/recent events).
 */
public class MobileEventLedgerQuotaAndSweepTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void enforcesPerLaneAndTotalBucketQuotasWith507() throws Exception {
        FileSystemBucketStore store = new FileSystemBucketStore(tmp.newFolder("buckets").toPath());
        store.createBucket(MobileEventLedger.BUCKET);
        // Tiny deterministic test quotas: 4 KiB per lane, 6 KiB total bucket
        MobileEventLedger ledger = new MobileEventLedger(store, 4096L, 6144L, 90L);

        byte[] payload3k = new byte[3000];
        ledger.putN42("lane-a", "evt-1", payload3k);
        assertEquals(3000L, ledger.getLaneUsageBytes("lane-a"));

        // Second 3 KiB write on lane-a exceeds 4 KiB per-lane quota -> 507
        DataStoreException laneEx = assertThrows(DataStoreException.class,
                () -> ledger.putN42("lane-a", "evt-2", payload3k));
        InvalidRequestException ire1 = assertThrows(InvalidRequestException.class,
                () -> ServiceErrors.rethrowIfClientError(laneEx));
        assertEquals(InvalidRequestException.ErrorCode.INSUFFICIENT_STORAGE, ire1.getErrorCode());

        // lane-b can still write 2.5 KiB (total 5.5 KiB <= 6 KiB)
        ledger.putN42("lane-b", "evt-1", new byte[2500]);

        // lane-c writing 1 KiB exceeds total 6 KiB bucket quota -> 507
        DataStoreException totalEx = assertThrows(DataStoreException.class,
                () -> ledger.putN42("lane-c", "evt-1", new byte[1000]));
        InvalidRequestException ire2 = assertThrows(InvalidRequestException.class,
                () -> ServiceErrors.rethrowIfClientError(totalEx));
        assertEquals(InvalidRequestException.ErrorCode.INSUFFICIENT_STORAGE, ire2.getErrorCode());
    }

    @Test
    public void sweepDeletesOnlyOldLinkedN42SpoolFilesAndPreservesReceiptsAndActiveJobs() throws Exception {
        FileSystemBucketStore store = new FileSystemBucketStore(tmp.newFolder("buckets-sweep").toPath());
        store.createBucket(MobileEventLedger.BUCKET);
        MobileEventLedger ledger = new MobileEventLedger(store, 1024L * 1024L, 4L * 1024L * 1024L, 90L);

        Instant now = Instant.parse("2026-12-19T12:00:00Z");
        byte[] sampleN42 = "<RadInstrumentData><Remark>test</Remark></RadInstrumentData>".getBytes(StandardCharsets.UTF_8);

        // 1. Old LINKED event (100 days old) -> raw .n42 should be pruned, JSON receipt preserved
        MobileEventLedger.Entry oldLinked = makeEntry("lane-1", "evt-old", MobileEventLedger.STATUS_LINKED,
                "off", now.minus(100, ChronoUnit.DAYS).toString());
        oldLinked.n42Key = ledger.putN42("lane-1", "evt-old", sampleN42);
        ledger.put(oldLinked);

        // 2. Recent LINKED event (10 days old) -> raw .n42 must remain
        MobileEventLedger.Entry recentLinked = makeEntry("lane-1", "evt-recent", MobileEventLedger.STATUS_LINKED,
                "off", now.minus(10, ChronoUnit.DAYS).toString());
        recentLinked.n42Key = ledger.putN42("lane-1", "evt-recent", sampleN42);
        ledger.put(recentLinked);

        // 3. Old event with Web-ID still queued -> raw .n42 must NOT be deleted while queued
        MobileEventLedger.Entry queuedOld = makeEntry("lane-1", "evt-queued", MobileEventLedger.STATUS_LINKED,
                "queued", now.minus(120, ChronoUnit.DAYS).toString());
        queuedOld.n42Key = ledger.putN42("lane-1", "evt-queued", sampleN42);
        ledger.put(queuedOld);

        int deleted = ledger.sweepExpiredLinkedN42(now);
        assertEquals(1, deleted);

        assertFalse("old linked raw .n42 pruned", store.objectExists(MobileEventLedger.BUCKET,
                MobileEventLedger.n42Key("lane-1", "evt-old")));
        MobileEventLedger.Entry keptReceipt = ledger.get("lane-1", "evt-old").orElseThrow();
        assertEquals(MobileEventLedger.STATUS_LINKED, keptReceipt.status);
        assertEquals("obs-evt-old", keptReceipt.occupancyObsId);
        assertNotNull("idempotency reply preserved", keptReceipt.reply);
        assertNull("n42Key cleared after spool prune", keptReceipt.n42Key);

        assertTrue("recent .n42 kept", store.objectExists(MobileEventLedger.BUCKET,
                MobileEventLedger.n42Key("lane-1", "evt-recent")));
        assertTrue("queued Web-ID .n42 kept", store.objectExists(MobileEventLedger.BUCKET,
                MobileEventLedger.n42Key("lane-1", "evt-queued")));
    }

    private static MobileEventLedger.Entry makeEntry(String lane, String id, String status, String webId, String linkedAt) {
        MobileEventLedger.Entry e = new MobileEventLedger.Entry();
        e.eventId = id;
        e.laneKey = lane;
        e.status = status;
        e.webId = webId;
        e.occupancyObsId = "obs-" + id;
        e.linkedAt = linkedAt;
        e.updatedAt = linkedAt;
        JsonObject reply = new JsonObject();
        reply.addProperty("status", status);
        reply.addProperty("occupancyObsId", e.occupancyObsId);
        e.reply = reply;
        return e;
    }
}
