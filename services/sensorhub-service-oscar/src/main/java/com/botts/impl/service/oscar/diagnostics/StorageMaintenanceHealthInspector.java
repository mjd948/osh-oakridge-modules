/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2026 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar.diagnostics;

import com.botts.impl.service.oscar.retention.StoragePressureRetention;
import com.botts.impl.service.oscar.video.VideoRetention;
import org.sensorhub.api.ISensorHub;

import java.lang.reflect.Method;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * O(1) in-memory inspector for background storage maintenance loops:
 * Parquet V2 archive compaction, storage-pressure media reclamation, and
 * retained-media maintenance/reconciliation.
 *
 * <p>Never opens DuckDB or executes database queries on Jetty HTTP threads;
 * reads only volatile/synchronized counters maintained by the background workers.</p>
 */
public final class StorageMaintenanceHealthInspector {

    public static final int DEFAULT_FAILURE_THRESHOLD = 3;

    private final ISensorHub hub;
    private final Supplier<StoragePressureRetention> storagePressureSupplier;
    private final Supplier<VideoRetention> videoRetentionSupplier;
    private final Supplier<Map<String, Object>> compactionHealthSupplier;
    private final Clock clock;

    public StorageMaintenanceHealthInspector(
            ISensorHub hub,
            Supplier<StoragePressureRetention> storagePressureSupplier,
            Supplier<VideoRetention> videoRetentionSupplier) {
        this(hub, storagePressureSupplier, videoRetentionSupplier, null, Clock.systemUTC());
    }

    public StorageMaintenanceHealthInspector(
            ISensorHub hub,
            Supplier<StoragePressureRetention> storagePressureSupplier,
            Supplier<VideoRetention> videoRetentionSupplier,
            Supplier<Map<String, Object>> compactionHealthSupplier,
            Clock clock) {
        this.hub = hub;
        this.storagePressureSupplier = storagePressureSupplier;
        this.videoRetentionSupplier = videoRetentionSupplier;
        this.compactionHealthSupplier = compactionHealthSupplier;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Map<String, Object> inspect() {
        Map<String, Object> compaction = buildCompactionMap();
        Map<String, Object> storagePressure = buildStoragePressureMap();
        Map<String, Object> retainedMedia = buildRetainedMediaMap();

        String overall = worstStatus(
                stringOf(compaction.get("status"), "OK"),
                worstStatus(
                        stringOf(storagePressure.get("status"), "OK"),
                        stringOf(retainedMedia.get("status"), "OK")));
        int alertCount = 0;
        if (!"OK".equals(compaction.get("status"))) alertCount++;
        if (!"OK".equals(storagePressure.get("status"))) alertCount++;
        if (!"OK".equals(retainedMedia.get("status"))) alertCount++;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generatedAt", clock.instant().toString());
        payload.put("failureThreshold", DEFAULT_FAILURE_THRESHOLD);
        payload.put("overallStatus", overall);
        payload.put("alertCount", alertCount);
        payload.put("compaction", compaction);
        payload.put("storagePressure", storagePressure);
        payload.put("retainedMedia", retainedMedia);
        return payload;
    }

    private Map<String, Object> buildCompactionMap() {
        Map<String, Object> raw = readCompactionRawMap();
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw == null) {
            out.put("available", false);
            out.put("status", "OK");
            out.put("consecutiveFailures", 0);
            out.put("totalFailures", 0L);
            out.put("totalCyclesSucceeded", 0L);
            out.put("lastSuccessAt", null);
            out.put("lastFailureAt", null);
            out.put("lastErrorSummary", null);
            out.put("pendingUncompactedEventFiles", null);
            out.put("deferredLowDisk", false);
            out.put("lastObservedFreeBytes", null);
            out.put("requiredHeadroomBytes", null);
            return out;
        }
        int consecutive = intOf(raw.get("consecutiveFailures"), 0);
        boolean deferredLowDisk = Boolean.TRUE.equals(raw.get("deferredLowDisk"));
        String status = (consecutive >= DEFAULT_FAILURE_THRESHOLD || deferredLowDisk)
                ? "DEGRADED"
                : (consecutive > 0 ? "WARNING" : "OK");
        out.put("available", true);
        out.put("status", status);
        out.put("consecutiveFailures", consecutive);
        out.put("totalFailures", longOf(raw.get("totalFailures"), 0L));
        out.put("totalCyclesSucceeded", longOf(raw.get("totalCyclesSucceeded"), 0L));
        out.put("lastSuccessAt", raw.get("lastSuccessAt"));
        out.put("lastFailureAt", raw.get("lastFailureAt"));
        out.put("lastErrorSummary", raw.get("lastErrorSummary"));
        out.put("pendingUncompactedEventFiles", raw.get("pendingUncompactedEventFiles"));
        out.put("deferredLowDisk", deferredLowDisk);
        out.put("lastObservedFreeBytes", raw.get("lastObservedFreeBytes"));
        out.put("requiredHeadroomBytes", raw.get("requiredHeadroomBytes"));
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readCompactionRawMap() {
        if (compactionHealthSupplier != null) {
            try {
                return compactionHealthSupplier.get();
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        if (hub == null) {
            return null;
        }
        try {
            if (hub.getDatabaseRegistry() != null) {
                var dbs = hub.getDatabaseRegistry().getObsSystemDatabases();
                if (dbs != null) {
                    for (Object db : dbs) {
                        Map<String, Object> map = extractCompactionHealthMap(db, 0);
                        if (map != null) {
                            return map;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fail open on partial test hubs
        }
        try {
            if (hub.getModuleRegistry() != null) {
                var modules = hub.getModuleRegistry().getLoadedModules();
                if (modules != null) {
                    for (Object mod : modules) {
                        Map<String, Object> map = extractCompactionHealthMap(mod, 0);
                        if (map != null) {
                            return map;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fail open on partial test hubs
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> extractCompactionHealthMap(Object candidate, int depth) {
        if (candidate == null || depth > 4) {
            return null;
        }
        try {
            Method m = candidate.getClass().getMethod("getCompactionHealthMap");
            Object result = m.invoke(candidate);
            if (result instanceof Map<?, ?> map) {
                return (Map<String, Object>) map;
            }
        } catch (NoSuchMethodException ignored) {
            // Wrapper or non-tiered database implementation
        } catch (Throwable ignored) {
            return null;
        }
        // Unwrap SystemDriverDatabase (and similar wrappers exposing getWrappedDatabase()).
        try {
            Method unwrap = candidate.getClass().getMethod("getWrappedDatabase");
            Object inner = unwrap.invoke(candidate);
            if (inner != null && inner != candidate) {
                return extractCompactionHealthMap(inner, depth + 1);
            }
        } catch (NoSuchMethodException ignored) {
            // Not a database wrapper
        } catch (Throwable ignored) {
            // Fail open
        }
        return null;
    }

    private Map<String, Object> buildStoragePressureMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        StoragePressureRetention pressure = storagePressureSupplier != null ? storagePressureSupplier.get() : null;
        if (pressure == null) {
            out.put("available", false);
            out.put("status", "OK");
            out.put("usagePercent", 0);
            out.put("tier", StoragePressureRetention.PressureTier.NORMAL.name());
            out.put("consecutiveFailures", 0);
            out.put("totalFailures", 0L);
            out.put("skippedEntryErrors", 0L);
            out.put("lastSuccessAt", null);
            out.put("lastFailureAt", null);
            out.put("lastErrorSummary", null);
            return out;
        }
        StoragePressureRetention.MaintenanceHealthSnapshot snap = pressure.getMaintenanceHealthSnapshot();
        String tierName = snap.tier() != null ? snap.tier().name() : StoragePressureRetention.PressureTier.NORMAL.name();
        String status;
        if (snap.consecutiveFailures() >= DEFAULT_FAILURE_THRESHOLD
                || StoragePressureRetention.PressureTier.CRITICAL.name().equals(tierName)) {
            status = "DEGRADED";
        } else if (snap.consecutiveFailures() > 0
                || StoragePressureRetention.PressureTier.PRESSURE.name().equals(tierName)
                || (snap.skippedEntryErrors() > 0L
                && !StoragePressureRetention.PressureTier.NORMAL.name().equals(tierName))) {
            status = "WARNING";
        } else {
            status = "OK";
        }
        out.put("available", true);
        out.put("status", status);
        out.put("usagePercent", snap.usagePercent());
        out.put("tier", tierName);
        out.put("consecutiveFailures", snap.consecutiveFailures());
        out.put("totalFailures", snap.totalFailures());
        out.put("skippedEntryErrors", snap.skippedEntryErrors());
        out.put("lastSuccessAt", snap.lastSuccessAt() != null ? snap.lastSuccessAt().toString() : null);
        out.put("lastFailureAt", snap.lastFailureAt() != null ? snap.lastFailureAt().toString() : null);
        out.put("lastErrorSummary", snap.lastErrorSummary());
        return out;
    }

    private Map<String, Object> buildRetainedMediaMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        VideoRetention vr = videoRetentionSupplier != null ? videoRetentionSupplier.get() : null;
        if (vr == null) {
            out.put("available", false);
            out.put("status", "OK");
            out.put("consecutiveFailures", 0);
            out.put("totalFailures", 0L);
            out.put("selfHealedDuplicateShards", 0L);
            out.put("lastSuccessAt", null);
            out.put("lastFailureAt", null);
            out.put("lastErrorSummary", null);
            return out;
        }
        VideoRetention.MaintenanceHealthSnapshot snap = vr.getMaintenanceHealthSnapshot();
        String status = snap.consecutiveFailures() >= DEFAULT_FAILURE_THRESHOLD
                ? "DEGRADED"
                : (snap.consecutiveFailures() > 0 ? "WARNING" : "OK");
        out.put("available", true);
        out.put("status", status);
        out.put("consecutiveFailures", snap.consecutiveFailures());
        out.put("totalFailures", snap.totalFailures());
        out.put("selfHealedDuplicateShards", snap.selfHealedDuplicateShards());
        out.put("lastSuccessAt", snap.lastSuccessAt() != null ? snap.lastSuccessAt().toString() : null);
        out.put("lastFailureAt", snap.lastFailureAt() != null ? snap.lastFailureAt().toString() : null);
        out.put("lastErrorSummary", snap.lastErrorSummary());
        return out;
    }

    private static String worstStatus(String a, String b) {
        return severityRank(a) >= severityRank(b) ? a : b;
    }

    private static int severityRank(String status) {
        if ("DEGRADED".equals(status)) return 2;
        if ("WARNING".equals(status)) return 1;
        return 0;
    }

    private static int intOf(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }

    private static long longOf(Object value, long fallback) {
        return value instanceof Number n ? n.longValue() : fallback;
    }

    private static String stringOf(Object value, String fallback) {
        return value instanceof String s && !s.isBlank() ? s : fallback;
    }
}
