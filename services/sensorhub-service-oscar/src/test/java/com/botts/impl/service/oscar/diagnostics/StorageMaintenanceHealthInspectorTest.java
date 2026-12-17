package com.botts.impl.service.oscar.diagnostics;

import org.junit.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StorageMaintenanceHealthInspectorTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-12-16T20:00:00Z"), ZoneOffset.UTC);

    @Test
    @SuppressWarnings("unchecked")
    public void healthyAndUnconfiguredLoopsReportOkWithZeroAlerts() {
        Map<String, Object> healthyCompaction = new LinkedHashMap<>();
        healthyCompaction.put("consecutiveFailures", 0);
        healthyCompaction.put("totalFailures", 0L);
        healthyCompaction.put("totalCyclesSucceeded", 12L);
        healthyCompaction.put("pendingUncompactedEventFiles", 4L);
        healthyCompaction.put("deferredLowDisk", false);

        StorageMaintenanceHealthInspector inspector = new StorageMaintenanceHealthInspector(
                null, null, null, () -> healthyCompaction, FIXED_CLOCK);

        Map<String, Object> result = inspector.inspect();
        assertEquals("OK", result.get("overallStatus"));
        assertEquals(0, result.get("alertCount"));
        assertEquals(StorageMaintenanceHealthInspector.DEFAULT_FAILURE_THRESHOLD, result.get("failureThreshold"));

        Map<String, Object> compaction = (Map<String, Object>) result.get("compaction");
        assertEquals(Boolean.TRUE, compaction.get("available"));
        assertEquals("OK", compaction.get("status"));
        assertEquals(4L, compaction.get("pendingUncompactedEventFiles"));
        assertFalse(Boolean.TRUE.equals(compaction.get("deferredLowDisk")));

        Map<String, Object> pressure = (Map<String, Object>) result.get("storagePressure");
        assertEquals(Boolean.FALSE, pressure.get("available"));
        assertEquals("OK", pressure.get("status"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void warningThresholdBetweenOneAndTwoConsecutiveFailures() {
        Map<String, Object> warnCompaction = new LinkedHashMap<>();
        warnCompaction.put("consecutiveFailures", 2);
        warnCompaction.put("totalFailures", 2L);
        warnCompaction.put("totalCyclesSucceeded", 5L);
        warnCompaction.put("lastErrorSummary", "Transient I/O error");
        warnCompaction.put("deferredLowDisk", false);

        StorageMaintenanceHealthInspector inspector = new StorageMaintenanceHealthInspector(
                null, null, null, () -> warnCompaction, FIXED_CLOCK);

        Map<String, Object> result = inspector.inspect();
        assertEquals("WARNING", result.get("overallStatus"));
        assertEquals(1, result.get("alertCount"));
        Map<String, Object> compaction = (Map<String, Object>) result.get("compaction");
        assertEquals("WARNING", compaction.get("status"));
        assertEquals("Transient I/O error", compaction.get("lastErrorSummary"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void degradedOnThreeConsecutiveFailuresOrLowDiskDeferral() {
        Map<String, Object> failedCompaction = new LinkedHashMap<>();
        failedCompaction.put("consecutiveFailures", 3);
        failedCompaction.put("totalFailures", 3L);
        failedCompaction.put("lastErrorSummary", "PSQLException: lock exhausted");
        failedCompaction.put("deferredLowDisk", false);

        StorageMaintenanceHealthInspector failInspector = new StorageMaintenanceHealthInspector(
                null, null, null, () -> failedCompaction, FIXED_CLOCK);
        Map<String, Object> failResult = failInspector.inspect();
        assertEquals("DEGRADED", failResult.get("overallStatus"));
        assertEquals(1, failResult.get("alertCount"));

        Map<String, Object> lowDiskCompaction = new LinkedHashMap<>();
        lowDiskCompaction.put("consecutiveFailures", 0);
        lowDiskCompaction.put("totalFailures", 0L);
        lowDiskCompaction.put("deferredLowDisk", true);
        lowDiskCompaction.put("lastObservedFreeBytes", 100L * 1024L * 1024L);
        lowDiskCompaction.put("requiredHeadroomBytes", 256L * 1024L * 1024L);

        StorageMaintenanceHealthInspector lowDiskInspector = new StorageMaintenanceHealthInspector(
                null, null, null, () -> lowDiskCompaction, FIXED_CLOCK);
        Map<String, Object> lowDiskResult = lowDiskInspector.inspect();
        assertEquals("DEGRADED", lowDiskResult.get("overallStatus"));
        Map<String, Object> comp = (Map<String, Object>) lowDiskResult.get("compaction");
        assertTrue(Boolean.TRUE.equals(comp.get("deferredLowDisk")));
    }

    public static final class FakeTieredDb {
        public Map<String, Object> getCompactionHealthMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("consecutiveFailures", 0);
            m.put("totalFailures", 0L);
            m.put("totalCyclesSucceeded", 7L);
            m.put("pendingUncompactedEventFiles", 2L);
            m.put("deferredLowDisk", false);
            return m;
        }
    }

    public static final class FakeSystemDriverDatabaseWrapper {
        private final Object wrapped;

        FakeSystemDriverDatabaseWrapper(Object wrapped) {
            this.wrapped = wrapped;
        }

        public Object getWrappedDatabase() {
            return wrapped;
        }
    }

    @Test
    public void extractCompactionHealthMapUnwrapsSystemDriverDatabaseWrappers() {
        FakeSystemDriverDatabaseWrapper wrapped = new FakeSystemDriverDatabaseWrapper(new FakeTieredDb());
        Map<String, Object> extracted = StorageMaintenanceHealthInspector.extractCompactionHealthMap(wrapped, 0);
        assertTrue(extracted != null);
        assertEquals(7L, extracted.get("totalCyclesSucceeded"));
        assertEquals(2L, extracted.get("pendingUncompactedEventFiles"));
    }
}
