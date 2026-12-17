package com.botts.impl.service.oscar.diagnostics;

import com.botts.impl.system.lane.AdjudicationControl;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded, zero-database, in-memory ring buffer of recent adjudication events and a
 * monotonic revision counter.
 *
 * <p>Exposed via {@code GET /sensorhub/oscar/diagnostics/adjudication-events?since=&lt;rev&gt;}
 * so multi-operator dashboards, read-only wallboards, and the Global Active Alarm Banner
 * stay synchronized when alarms are adjudicated from another workstation, bulk action,
 * or automated EML / extended-occupancy release—without extra database queries or
 * growing indexes.</p>
 */
public final class AdjudicationEventRevisionLog {

    public static final int DEFAULT_CAPACITY = 256;

    public record Entry(
            long revision,
            String occupancyObsId,
            String laneUid,
            String laneName,
            int adjudicationCode,
            String adjudicatedAt
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("revision", revision);
            map.put("occupancyObsId", occupancyObsId);
            map.put("laneUid", laneUid);
            map.put("laneName", laneName);
            map.put("adjudicationCode", adjudicationCode);
            map.put("adjudicatedAt", adjudicatedAt);
            return map;
        }
    }

    public record Snapshot(long revision, boolean reset, List<Entry> events) {
        public Map<String, Object> toPayload() {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("revision", revision);
            payload.put("reset", reset);
            List<Map<String, Object>> encoded = new ArrayList<>(events.size());
            for (Entry entry : events) {
                encoded.add(entry.toMap());
            }
            payload.put("events", encoded);
            return payload;
        }
    }

    private final int capacity;
    private final Deque<Entry> entries;
    private long revision;

    public AdjudicationEventRevisionLog() {
        this(DEFAULT_CAPACITY);
    }

    public AdjudicationEventRevisionLog(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be >= 1");
        }
        this.capacity = capacity;
        this.entries = new ArrayDeque<>(capacity);
    }

    public synchronized void record(AdjudicationControl.AdjudicationAuditEvent event) {
        if (event == null || event.occupancyObsId() == null || event.occupancyObsId().isBlank()) {
            return;
        }
        long nextRevision = ++revision;
        int code = event.adjudication() != null ? event.adjudication().getAdjudicationCode() : -1;
        Instant at = event.adjudicationTime() != null ? event.adjudicationTime() : Instant.now();
        String laneUid = event.laneUid() != null ? event.laneUid() : "";
        String laneName = event.laneName() != null ? event.laneName() : "";
        Entry entry = new Entry(nextRevision, event.occupancyObsId(), laneUid, laneName, code, at.toString());
        if (entries.size() >= capacity) {
            entries.removeFirst();
        }
        entries.addLast(entry);
    }

    public synchronized long currentRevision() {
        return revision;
    }

    /**
     * Returns all retained adjudication events strictly newer than {@code sinceRevision}.
     *
     * <p>When {@code sinceRevision} is negative (initial client handshake), returns the
     * current {@code revision} with an empty event list and {@code reset=false}.
     * When {@code sinceRevision > revision} (server restarted) or older than the oldest
     * retained ring entry, sets {@code reset=true} so the client reconciles via server count/page.</p>
     */
    public synchronized Snapshot snapshotSince(long sinceRevision) {
        if (sinceRevision < 0L || sinceRevision == revision) {
            return new Snapshot(revision, false, List.of());
        }
        if (sinceRevision > revision) {
            return new Snapshot(revision, true, List.of());
        }
        Entry oldest = entries.peekFirst();
        boolean overflowed = oldest != null && sinceRevision < (oldest.revision() - 1L);
        List<Entry> delta = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.revision() > sinceRevision) {
                delta.add(entry);
            }
        }
        return new Snapshot(revision, overflowed, List.copyOf(delta));
    }
}
