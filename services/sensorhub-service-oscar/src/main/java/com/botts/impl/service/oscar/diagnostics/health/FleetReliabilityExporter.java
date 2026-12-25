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

package com.botts.impl.service.oscar.diagnostics.health;

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceAnnotation;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Strictly allowlist-serialized Voluntary Privacy-Preserving Fleet Reliability Exporter with an
 * automated adversarial Privacy Redaction Gate verifying {@code 0} site/lane identities,
 * {@code 0} IP/hostnames/MACs, {@code 0} GPS coordinates, {@code 0} vehicle/container/media paths,
 * and {@code 0} operator free-text notes before preview or download.
 */
public final class FleetReliabilityExporter {

    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_JSON_DEPTH = 32;
    public static final int MAX_JSON_NODES = 100_000;
    public static final String EXPORT_TYPE = "OSCAR_VOLUNTARY_FLEET_RELIABILITY";
    public static final String PSEUDONYM_EPHEMERAL = "EPHEMERAL_PER_EXPORT";
    public static final String PSEUDONYM_LONGITUDINAL = "LONGITUDINAL_SITE_HASH";

    public static final Set<String> ALLOWED_CLIMATE_TAGS = Set.of(
            "HUMID_COASTAL",
            "ARID_EXTREME_HEAT",
            "SUBZERO_WINTER",
            "HIGH_RAINFALL",
            "ADJACENT_NII",
            "HIGH_TRAFFIC_PORT",
            "RAIL_ADJACENT",
            "PEDESTRIAN_TERMINAL",
            "UNSTABLE_GRID",
            "MOBILE_FIELD"
    );

    public static final Set<String> ALLOWED_THROUGHPUT_TIERS = Set.of(
            "UNDER_500",
            "500_TO_1K",
            "1K_TO_5K",
            "5K_TO_20K",
            "OVER_20K",
            "UNSPECIFIED"
    );

    private static final Set<String> FORBIDDEN_GPS_KEYS = Set.of(
            "lat", "lon", "lng", "latitude", "longitude", "gps", "coordinates", "location", "geopoint"
    );
    private static final Set<String> FORBIDDEN_FREE_TEXT_KEYS = Set.of(
            "note", "summary", "author", "byuser", "username", "observedtext", "reachbacknotes",
            "targetuid", "targetlabel", "laneuid", "lanelabel", "deviceuid", "nodeid", "nodename",
            "hostname", "ipaddress", "vehicleid", "licenseplate", "containerid"
    );

    private static final Pattern IPV4_PATTERN = Pattern.compile(
            "\\b(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(?:\\.(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}\\b");
    private static final Pattern IPV6_PATTERN = Pattern.compile(
            "(?i)\\b(?:[0-9a-f]{1,4}:){2,7}[0-9a-f]{1,4}\\b");
    private static final Pattern MAC_PATTERN = Pattern.compile(
            "(?i)\\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\\b");
    private static final Pattern URL_OR_HOST_PATTERN = Pattern.compile(
            "(?i)(?:https?://|rtsp://|smb://|\\\\\\\\[a-z0-9._-]{1,64}|\\b[a-z0-9-]{1,63}\\.(?:local|internal|lan|corp|gov|mil|edu|com|net|org)\\b|(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,253}\\.[A-Za-z]{2,24})");
    private static final Pattern GPS_PAIR_PATTERN = Pattern.compile(
            "(?<!\\d)-?\\d{1,2}\\.\\d{4,}\\s*,\\s*-?\\d{1,3}\\.\\d{4,}(?!\\d)");
    private static final Pattern ISO_CONTAINER_PATTERN = Pattern.compile(
            "\\b[A-Z]{4}\\d{7}\\b");
    private static final Pattern MEDIA_OR_PATH_PATTERN = Pattern.compile(
            "(?i)(?:/buckets/|/var/lib/|/home/|/users/|[A-Z]:\\\\|\\.(?:mp4|jpe?g|png|uff|zip|pem|key)\\b)");
    private static final Pattern URN_PATTERN = Pattern.compile(
            "(?i)\\burn:osh:");

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    public record ExportRequest(
            int windowDays,
            String pseudonymMode,
            List<String> climateTags,
            String dailyThroughputTier
    ) {
        public ExportRequest normalized() {
            int clampedDays = Math.max(7, Math.min(365, windowDays <= 0 ? 90 : windowDays));
            String mode = PSEUDONYM_LONGITUDINAL.equalsIgnoreCase(pseudonymMode)
                    ? PSEUDONYM_LONGITUDINAL
                    : PSEUDONYM_EPHEMERAL;
            List<String> cleanTags = new ArrayList<>();
            if (climateTags != null) {
                Set<String> seen = new LinkedHashSet<>();
                for (String t : climateTags) {
                    if (t == null) {
                        continue;
                    }
                    String norm = t.trim().toUpperCase(Locale.ROOT);
                    if (ALLOWED_CLIMATE_TAGS.contains(norm) && seen.add(norm)) {
                        cleanTags.add(norm);
                    }
                }
            }
            String tier = dailyThroughputTier != null
                    ? dailyThroughputTier.trim().toUpperCase(Locale.ROOT)
                    : "UNSPECIFIED";
            if (!ALLOWED_THROUGHPUT_TIERS.contains(tier)) {
                tier = "UNSPECIFIED";
            }
            return new ExportRequest(clampedDays, mode, List.copyOf(cleanTags), tier);
        }
    }

    public record PrivacyChecklist(
            boolean passed,
            int siteIdentityCount,
            int ipOrHostnameCount,
            int gpsCoordinateCount,
            int vehicleOrMediaCount,
            int operatorFreeTextCount,
            List<String> violations
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("passed", passed);
            m.put("siteIdentityCount", siteIdentityCount);
            m.put("ipOrHostnameCount", ipOrHostnameCount);
            m.put("gpsCoordinateCount", gpsCoordinateCount);
            m.put("vehicleOrMediaCount", vehicleOrMediaCount);
            m.put("operatorFreeTextCount", operatorFreeTextCount);
            m.put("violations", violations != null ? violations : List.of());
            return m;
        }
    }

    public record ExportPreview(
            int schemaVersion,
            PrivacyChecklist privacyChecklist,
            Map<String, Object> exportPayload
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("schemaVersion", schemaVersion);
            m.put("privacyChecklist", privacyChecklist.toMap());
            m.put("exportPayload", exportPayload);
            return m;
        }
    }

    public record SensitiveContext(
            String nodeId,
            String nodeName,
            Set<String> laneIdentities,
            Set<String> operatorFreeTexts
    ) {}

    private FleetReliabilityExporter() {
    }

    /**
     * Generates a strictly allowlist-serialized fleet reliability bundle and passes it through
     * the automated Privacy Redaction Gate before returning a preview/download result.
     */
    public static ExportPreview buildAndVerify(
            ExportRequest rawRequest,
            Instant exportedAt,
            String oscarVersion,
            String siteSalt,
            Map<String, List<LaneHourRollup>> laneRollups,
            Map<String, List<MobileHourRollup>> mobileRollups,
            List<HostHourRollup> hostRollups,
            Collection<DiagnosticIndicator> indicators,
            Collection<ServiceAnnotation> annotations,
            SensitiveContext sensitiveContext
    ) {
        ExportRequest req = (rawRequest != null ? rawRequest : new ExportRequest(90, PSEUDONYM_EPHEMERAL, List.of(), "UNSPECIFIED"))
                .normalized();

        String sitePseudonym = PSEUDONYM_LONGITUDINAL.equals(req.pseudonymMode())
                ? "site-" + sha256Hex((siteSalt != null ? siteSalt : "oscar") + "|" + (sensitiveContext != null && sensitiveContext.nodeId() != null ? sensitiveContext.nodeId() : "default")).substring(0, 16)
                : "eph-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);

        int laneCount = laneRollups != null ? laneRollups.size() : 0;
        int mobileCount = mobileRollups != null ? mobileRollups.size() : 0;

        Map<String, Object> siteProfile = new LinkedHashMap<>();
        siteProfile.put("sitePseudonym", sitePseudonym);
        siteProfile.put("laneCountBucket", bucketizeLaneCount(laneCount));
        siteProfile.put("mobileUnitCount", mobileCount);
        siteProfile.put("climateTags", req.climateTags());
        siteProfile.put("dailyThroughputTier", req.dailyThroughputTier());
        siteProfile.put("oscarVersion", sanitizeVersionMajorMinor(oscarVersion));

        // Aggregate portal models strictly by allowlisted equipment family
        List<Map<String, Object>> portalModels = aggregatePortalModels(laneRollups, indicators, annotations);
        List<Map<String, Object>> mobileModels = aggregateMobileModels(mobileRollups, indicators);
        Map<String, Object> hostAndPowerProfile = aggregateHostProfile(hostRollups, indicators);
        List<Map<String, Object>> ruleProvenance = aggregateRuleProvenance(indicators);

        Map<String, Object> privacyAttestation = new LinkedHashMap<>();
        privacyAttestation.put("allowlistSerialized", true);
        privacyAttestation.put("containsSiteIdentity", false);
        privacyAttestation.put("containsLocationOrIp", false);
        privacyAttestation.put("containsVehicleOrMediaData", false);
        privacyAttestation.put("containsOperatorFreeText", false);
        privacyAttestation.put("pseudonymMode", req.pseudonymMode());

        Map<String, Object> exportPayload = new LinkedHashMap<>();
        exportPayload.put("schemaVersion", SCHEMA_VERSION);
        exportPayload.put("exportType", EXPORT_TYPE);
        exportPayload.put("exportedAtUtc", (exportedAt != null ? exportedAt : Instant.now()).toString());
        exportPayload.put("windowDays", req.windowDays());
        exportPayload.put("privacyAttestation", privacyAttestation);
        exportPayload.put("siteProfile", siteProfile);
        exportPayload.put("portalModels", portalModels);
        exportPayload.put("mobileModels", mobileModels);
        exportPayload.put("hostAndPowerProfile", hostAndPowerProfile);
        exportPayload.put("ruleProvenance", ruleProvenance);

        PrivacyChecklist checklist = verifyPrivacyGate(exportPayload, sensitiveContext);
        return new ExportPreview(SCHEMA_VERSION, checklist, exportPayload);
    }

    /**
     * Automated adversarial Privacy Redaction Gate: inspects every key and value of any candidate
     * export payload and reports exact counts across all five leakage categories.
     */
    public static PrivacyChecklist verifyPrivacyGate(Object exportPayload, SensitiveContext ctx) {
        final JsonElement root;
        if (exportPayload instanceof JsonElement existing) {
            root = existing;
        } else {
            validateObjectTreeBounds(exportPayload, 0, new int[]{0});
            root = GSON.toJsonTree(exportPayload);
        }
        int[] counts = new int[5]; // [siteId, ipHost, gps, vehicleMedia, freeText]
        List<String> violations = new ArrayList<>();

        Set<String> sensitiveIds = new LinkedHashSet<>();
        Set<String> sensitiveTexts = new LinkedHashSet<>();
        if (ctx != null) {
            addSensitiveToken(sensitiveIds, ctx.nodeId(), 3);
            addSensitiveToken(sensitiveIds, ctx.nodeName(), 3);
            if (ctx.laneIdentities() != null) {
                for (String id : ctx.laneIdentities()) {
                    addSensitiveToken(sensitiveIds, id, 3);
                }
            }
            if (ctx.operatorFreeTexts() != null) {
                for (String txt : ctx.operatorFreeTexts()) {
                    addSensitiveToken(sensitiveTexts, txt, 4);
                }
            }
        }

        scanJsonElement("$", root, 0, new int[]{0}, sensitiveIds, sensitiveTexts, counts, violations);

        boolean passed = counts[0] == 0 && counts[1] == 0 && counts[2] == 0 && counts[3] == 0 && counts[4] == 0;
        return new PrivacyChecklist(
                passed,
                counts[0],
                counts[1],
                counts[2],
                counts[3],
                counts[4],
                Collections.unmodifiableList(violations)
        );
    }

    static void validateObjectTreeBounds(Object value, int depth, int[] visitedNodes) {
        if (depth > MAX_JSON_DEPTH) {
            throw new IllegalArgumentException(
                    "Fleet reliability payload nesting depth exceeds maximum of " + MAX_JSON_DEPTH);
        }
        if (++visitedNodes[0] > MAX_JSON_NODES) {
            throw new IllegalArgumentException(
                    "Fleet reliability payload node count exceeds maximum of " + MAX_JSON_NODES);
        }
        if (value == null) {
            return;
        }
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                validateObjectTreeBounds(entry.getValue(), depth + 1, visitedNodes);
            }
        } else if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                validateObjectTreeBounds(item, depth + 1, visitedNodes);
            }
        } else if (value instanceof Object[] arr) {
            for (Object item : arr) {
                validateObjectTreeBounds(item, depth + 1, visitedNodes);
            }
        }
    }

    private static void scanJsonElement(
            String path,
            JsonElement elem,
            int depth,
            int[] visitedNodes,
            Set<String> sensitiveIds,
            Set<String> sensitiveTexts,
            int[] counts,
            List<String> violations
    ) {
        if (depth > MAX_JSON_DEPTH) {
            throw new IllegalArgumentException(
                    "Fleet reliability JSON nesting depth exceeds maximum of " + MAX_JSON_DEPTH);
        }
        if (++visitedNodes[0] > MAX_JSON_NODES) {
            throw new IllegalArgumentException(
                    "Fleet reliability JSON node count exceeds maximum of " + MAX_JSON_NODES);
        }
        if (elem == null || elem.isJsonNull()) {
            return;
        }
        if (elem.isJsonObject()) {
            JsonObject obj = elem.getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                String key = entry.getKey();
                String keyLower = key.toLowerCase(Locale.ROOT);
                String childPath = path + "." + key;
                if (FORBIDDEN_GPS_KEYS.contains(keyLower)) {
                    counts[2]++;
                    violations.add("Forbidden GPS key at " + childPath);
                }
                if (FORBIDDEN_FREE_TEXT_KEYS.contains(keyLower)) {
                    counts[4]++;
                    violations.add("Forbidden free-text/identity key at " + childPath);
                }
                if (URN_PATTERN.matcher(key).find() || IPV4_PATTERN.matcher(key).find() || MAC_PATTERN.matcher(key).find()) {
                    counts[1]++;
                    violations.add("Sensitive pattern in JSON key at " + childPath);
                }
                scanJsonElement(childPath, entry.getValue(), depth + 1, visitedNodes, sensitiveIds, sensitiveTexts, counts, violations);
            }
            return;
        }
        if (elem.isJsonArray()) {
            var arr = elem.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                scanJsonElement(path + "[" + i + "]", arr.get(i), depth + 1, visitedNodes, sensitiveIds, sensitiveTexts, counts, violations);
            }
            return;
        }
        if (elem.isJsonPrimitive() && elem.getAsJsonPrimitive().isString()) {
            scanStringValue(path, elem.getAsString(), sensitiveIds, sensitiveTexts, counts, violations);
        }
    }

    private static void scanStringValue(
            String path,
            String value,
            Set<String> sensitiveIds,
            Set<String> sensitiveTexts,
            int[] counts,
            List<String> violations
    ) {
        if (value == null || value.isBlank()) {
            return;
        }
        String lower = value.toLowerCase(Locale.ROOT);

        if (URN_PATTERN.matcher(value).find()) {
            counts[0]++;
            violations.add("Site/system URN detected at " + path);
        } else {
            for (String token : sensitiveIds) {
                if (lower.contains(token)) {
                    counts[0]++;
                    violations.add("Known site/lane identifier matched at " + path);
                    break;
                }
            }
        }

        if (IPV4_PATTERN.matcher(value).find()
                || IPV6_PATTERN.matcher(value).find()
                || MAC_PATTERN.matcher(value).find()
                || URL_OR_HOST_PATTERN.matcher(value).find()) {
            counts[1]++;
            violations.add("IP/MAC/hostname/URL pattern matched at " + path);
        }

        if (GPS_PAIR_PATTERN.matcher(value).find()) {
            counts[2]++;
            violations.add("GPS coordinate pair matched at " + path);
        }

        if (ISO_CONTAINER_PATTERN.matcher(value).find() || MEDIA_OR_PATH_PATTERN.matcher(value).find()) {
            counts[3]++;
            violations.add("Vehicle/container ID or media path matched at " + path);
        }

        for (String freeText : sensitiveTexts) {
            if (lower.contains(freeText)) {
                counts[4]++;
                violations.add("Operator free-text note matched at " + path);
                break;
            }
        }
    }

    private static List<Map<String, Object>> aggregatePortalModels(
            Map<String, List<LaneHourRollup>> laneRollups,
            Collection<DiagnosticIndicator> indicators,
            Collection<ServiceAnnotation> annotations
    ) {
        Map<String, String> groupKeyByLaneUid = new LinkedHashMap<>();
        Map<String, String[]> partsByGroupKey = new LinkedHashMap<>();
        Map<String, Set<String>> laneUidsByGroup = new LinkedHashMap<>();
        Map<String, List<LaneHourRollup>> rollupsByGroup = new LinkedHashMap<>();
        Map<String, Map<String, List<LaneHourRollup>>> perLaneRollupsByGroup = new LinkedHashMap<>();
        Map<String, String> defaultGroupByFamily = new LinkedHashMap<>();

        if (laneRollups != null) {
            for (Map.Entry<String, List<LaneHourRollup>> entry : laneRollups.entrySet()) {
                List<LaneHourRollup> list = entry.getValue();
                if (list == null || list.isEmpty()) {
                    continue;
                }
                LaneHourRollup latest = list.get(list.size() - 1);
                String family = sanitizeEquipmentFamily(latest.equipmentFamily);
                String driverModel = sanitizeDriverModel(latest.driverModel, family);
                String groupKey = family + "|" + driverModel;
                groupKeyByLaneUid.put(entry.getKey(), groupKey);
                partsByGroupKey.putIfAbsent(groupKey, new String[]{family, driverModel});
                defaultGroupByFamily.putIfAbsent(family, groupKey);
                laneUidsByGroup.computeIfAbsent(groupKey, k -> new LinkedHashSet<>()).add(entry.getKey());
                rollupsByGroup.computeIfAbsent(groupKey, k -> new ArrayList<>()).addAll(list);
                perLaneRollupsByGroup.computeIfAbsent(groupKey, k -> new LinkedHashMap<>())
                        .put(entry.getKey(), list);
            }
        }

        Map<String, Map<String, Integer>> dtcCountsByGroup = new LinkedHashMap<>();
        if (indicators != null) {
            for (DiagnosticIndicator ind : indicators) {
                if (ind == null || !"SENSORS".equals(ind.domain) || "MOBILE".equals(ind.subsystemType)) {
                    continue;
                }
                String groupKey = ind.targetUid != null ? groupKeyByLaneUid.get(ind.targetUid) : null;
                if (groupKey == null) {
                    String family = sanitizeEquipmentFamily(ind.equipmentFamily);
                    groupKey = defaultGroupByFamily.getOrDefault(family, family + "|" + sanitizeDriverModel(null, family));
                }
                dtcCountsByGroup.computeIfAbsent(groupKey, k -> new LinkedHashMap<>())
                        .merge(sanitizeEnumToken(ind.dtcCode, "UNKNOWN"), 1, Integer::sum);
            }
        }

        Map<String, Integer> serviceCountsByCategory = new LinkedHashMap<>();
        if (annotations != null) {
            for (ServiceAnnotation ann : annotations) {
                if (ann == null || !"LANE".equalsIgnoreCase(ann.scopeType)) {
                    continue;
                }
                String cat = sanitizeEnumToken(ann.category, "OTHER");
                serviceCountsByCategory.merge(cat, 1, Integer::sum);
            }
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> entry : rollupsByGroup.entrySet()) {
            String groupKey = entry.getKey();
            String[] parts = partsByGroupKey.get(groupKey);
            String family = parts[0];
            String driverModel = parts[1];
            List<LaneHourRollup> list = entry.getValue();
            long totalHours = list.size();
            long rpmOfflineSec = 0L;
            long camOfflineSec = 0L;
            long occs = 0L;
            long gammaAlarms = 0L;
            List<Double> fanos = new ArrayList<>();
            for (LaneHourRollup r : list) {
                rpmOfflineSec += Math.max(0, Math.min(3600, r.rpmOfflineSeconds));
                camOfflineSec += Math.max(0, Math.min(3600, r.cameraOfflineSeconds));
                occs += Math.max(0, r.occupancyCount);
                gammaAlarms += Math.max(0, r.gammaAlarmCount);
                if (r.gammaSampleCount >= 5 && r.gammaFanoRatio > 0.0) {
                    fanos.add(r.gammaFanoRatio);
                }
            }
            double rpmUptimePct = OperationalAnalyticsEngine.computeUptimePct(totalHours, rpmOfflineSec);
            double camUptimePct = OperationalAnalyticsEngine.computeUptimePct(totalHours, camOfflineSec);
            double alarmRatePct = occs > 0 ? (100.0 * gammaAlarms) / (double) occs : 0.0;

            List<Double> laneDiurnalSwings = new ArrayList<>();
            Map<String, List<LaneHourRollup>> groupLanes = perLaneRollupsByGroup.getOrDefault(groupKey, Map.of());
            for (List<LaneHourRollup> laneSeries : groupLanes.values()) {
                Double sw = PostMaintenanceVerificationEngine.computeDiurnalSwingPct(laneSeries);
                if (sw != null && Double.isFinite(sw)) {
                    laneDiurnalSwings.add(sw);
                }
            }
            Double diurnalSwingP50Pct = laneDiurnalSwings.isEmpty()
                    ? null
                    : SubsystemHealthModels.round2(PeerBaselineNormalizer.median(laneDiurnalSwings));

            Map<String, Integer> dtcCounts = dtcCountsByGroup.getOrDefault(groupKey, Map.of());
            Map<String, Double> dtcRatesPer1000Hours = new LinkedHashMap<>();
            long totalDtcCount = 0L;
            for (Map.Entry<String, Integer> de : dtcCounts.entrySet()) {
                int cnt = Math.max(0, de.getValue());
                totalDtcCount += cnt;
                double rate = totalHours > 0L ? SubsystemHealthModels.round2((cnt * 1000.0) / (double) totalHours) : 0.0;
                dtcRatesPer1000Hours.put(de.getKey(), rate);
            }
            double totalDtcRate = totalHours > 0L
                    ? SubsystemHealthModels.round2((totalDtcCount * 1000.0) / (double) totalHours)
                    : 0.0;
            Double estimatedMtbfHours = (totalDtcCount > 0L && totalHours > 0L)
                    ? SubsystemHealthModels.round1((double) totalHours / (double) totalDtcCount)
                    : null;

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("equipmentFamily", family);
            m.put("driverModel", driverModel);
            m.put("unitCount", laneUidsByGroup.getOrDefault(groupKey, Set.of()).size());
            m.put("operatingHours", totalHours);
            m.put("totalOperatingHours", totalHours);
            m.put("rpmUptimePct", rpmUptimePct);
            m.put("cameraUptimePct", camUptimePct);
            m.put("meanAvailabilityPct", SubsystemHealthModels.round2(rpmUptimePct));
            m.put("diurnalSwingP50Pct", diurnalSwingP50Pct);
            m.put("medianGammaFanoRatio", SubsystemHealthModels.round3(PeerBaselineNormalizer.median(fanos)));
            m.put("meanGammaAlarmRatePct", SubsystemHealthModels.round2(alarmRatePct));
            m.put("dtcCountsByCode", dtcCounts);
            m.put("dtcRatesPer1000Hours", dtcRatesPer1000Hours);
            m.put("totalDtcRatePer1000Hours", totalDtcRate);
            m.put("estimatedMtbfHours", estimatedMtbfHours);
            m.put("serviceAnnotationCountsByCategory", serviceCountsByCategory);
            out.add(m);
        }
        return out;
    }

    private static List<Map<String, Object>> aggregateMobileModels(
            Map<String, List<MobileHourRollup>> mobileRollups,
            Collection<DiagnosticIndicator> indicators
    ) {
        Map<String, String> groupKeyByDeviceUid = new LinkedHashMap<>();
        Map<String, String[]> partsByGroupKey = new LinkedHashMap<>();
        Map<String, Set<String>> unitsByGroup = new LinkedHashMap<>();
        Map<String, List<MobileHourRollup>> rollupsByGroup = new LinkedHashMap<>();
        Map<String, Map<String, List<MobileHourRollup>>> perDeviceRollupsByGroup = new LinkedHashMap<>();
        Map<String, String> defaultGroupByFamily = new LinkedHashMap<>();

        if (mobileRollups != null) {
            for (Map.Entry<String, List<MobileHourRollup>> entry : mobileRollups.entrySet()) {
                List<MobileHourRollup> list = entry.getValue();
                if (list == null || list.isEmpty()) {
                    continue;
                }
                MobileHourRollup latest = list.get(list.size() - 1);
                String model = sanitizeMobileModel(latest.deviceModel);
                String family = sanitizeMobileFamily(latest.equipmentFamily, model);
                String firmware = sanitizeFirmwareVersion(latest.firmwareVersion);
                String groupKey = family + "|" + model + "|" + firmware;
                groupKeyByDeviceUid.put(entry.getKey(), groupKey);
                partsByGroupKey.putIfAbsent(groupKey, new String[]{family, model, firmware});
                defaultGroupByFamily.putIfAbsent(family, groupKey);
                unitsByGroup.computeIfAbsent(groupKey, k -> new LinkedHashSet<>()).add(entry.getKey());
                rollupsByGroup.computeIfAbsent(groupKey, k -> new ArrayList<>()).addAll(list);
                perDeviceRollupsByGroup.computeIfAbsent(groupKey, k -> new LinkedHashMap<>())
                        .put(entry.getKey(), list);
            }
        }

        Map<String, Map<String, Integer>> dtcCountsByGroup = new LinkedHashMap<>();
        if (indicators != null) {
            for (DiagnosticIndicator ind : indicators) {
                if (ind == null || !"MOBILE".equals(ind.subsystemType)) {
                    continue;
                }
                String groupKey = ind.targetUid != null ? groupKeyByDeviceUid.get(ind.targetUid) : null;
                if (groupKey == null) {
                    String fam = sanitizeMobileFamily(ind.equipmentFamily, null);
                    groupKey = defaultGroupByFamily.get(fam);
                    if (groupKey == null && !rollupsByGroup.isEmpty()) {
                        groupKey = rollupsByGroup.keySet().iterator().next();
                    }
                }
                if (groupKey != null) {
                    dtcCountsByGroup.computeIfAbsent(groupKey, k -> new LinkedHashMap<>())
                            .merge(sanitizeEnumToken(ind.dtcCode, "UNKNOWN"), 1, Integer::sum);
                }
            }
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, List<MobileHourRollup>> entry : rollupsByGroup.entrySet()) {
            String groupKey = entry.getKey();
            String[] parts = partsByGroupKey.get(groupKey);
            String family = parts[0];
            String model = parts[1];
            String firmware = parts[2];
            List<MobileHourRollup> list = entry.getValue();
            long totalHours = list.size();

            List<Double> runtimes = new ArrayList<>();
            List<Double> stabP95 = new ArrayList<>();
            List<Double> k40 = new ArrayList<>();
            List<Double> fwhm = new ArrayList<>();
            for (MobileHourRollup r : list) {
                if (r.estimatedFullRuntimeMin != null && Double.isFinite(r.estimatedFullRuntimeMin)) {
                    runtimes.add(r.estimatedFullRuntimeMin);
                }
                if (r.coldStartStabP95Sec != null && Double.isFinite(r.coldStartStabP95Sec)) {
                    stabP95.add(r.coldStartStabP95Sec);
                }
                if (r.k40PeakDriftPct != null && Double.isFinite(r.k40PeakDriftPct)) {
                    k40.add(Math.abs(r.k40PeakDriftPct));
                }
                if (r.energyResolutionFwhmPct != null && Double.isFinite(r.energyResolutionFwhmPct)) {
                    fwhm.add(r.energyResolutionFwhmPct);
                }
            }

            List<Double> decaySlopesPctPer30d = new ArrayList<>();
            for (List<MobileHourRollup> devSeries : perDeviceRollupsByGroup.getOrDefault(groupKey, Map.of()).values()) {
                Double slope = computeBatteryDecaySlopePctPer30d(devSeries);
                if (slope != null && Double.isFinite(slope)) {
                    decaySlopesPctPer30d.add(slope);
                }
            }

            Map<String, Integer> dtcCounts = dtcCountsByGroup.getOrDefault(groupKey, Map.of());
            Map<String, Double> dtcRatesPer1000Hours = new LinkedHashMap<>();
            long totalDtcCount = 0L;
            for (Map.Entry<String, Integer> de : dtcCounts.entrySet()) {
                int cnt = Math.max(0, de.getValue());
                totalDtcCount += cnt;
                double rate = totalHours > 0L ? SubsystemHealthModels.round2((cnt * 1000.0) / (double) totalHours) : 0.0;
                dtcRatesPer1000Hours.put(de.getKey(), rate);
            }
            double totalDtcRate = totalHours > 0L
                    ? SubsystemHealthModels.round2((totalDtcCount * 1000.0) / (double) totalHours)
                    : 0.0;

            Double medStabP95 = stabP95.isEmpty() ? null : SubsystemHealthModels.round1(PeerBaselineNormalizer.median(stabP95));
            Double medK40 = k40.isEmpty() ? null : SubsystemHealthModels.round2(PeerBaselineNormalizer.median(k40));
            Double medDecaySlope = decaySlopesPctPer30d.isEmpty()
                    ? null
                    : SubsystemHealthModels.round2(PeerBaselineNormalizer.median(decaySlopesPctPer30d));

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("equipmentFamily", family);
            m.put("deviceModel", model);
            m.put("firmwareVersion", firmware);
            m.put("unitCount", unitsByGroup.getOrDefault(groupKey, Set.of()).size());
            m.put("operatingHours", totalHours);
            m.put("medianFullRuntimeMin", runtimes.isEmpty() ? null : SubsystemHealthModels.round1(PeerBaselineNormalizer.median(runtimes)));
            m.put("coldStartStabP95MedianSec", medStabP95);
            m.put("medianColdStartStabP95Sec", medStabP95);
            m.put("batteryDecaySlopePctPer30d", medDecaySlope);
            m.put("k40DriftP50Pct", medK40);
            m.put("medianAbsK40DriftPct", medK40);
            m.put("medianFwhmPct", fwhm.isEmpty() ? null : SubsystemHealthModels.round2(PeerBaselineNormalizer.median(fwhm)));
            m.put("dtcCountsByCode", dtcCounts);
            m.put("dtcRatesPer1000Hours", dtcRatesPer1000Hours);
            m.put("totalDtcRatePer1000Hours", totalDtcRate);
            out.add(m);
        }
        return out;
    }

    private static Double computeBatteryDecaySlopePctPer30d(List<MobileHourRollup> series) {
        if (series == null || series.size() < 2) {
            return null;
        }
        MobileHourRollup first = null;
        MobileHourRollup last = null;
        for (MobileHourRollup r : series) {
            if (r != null && r.estimatedFullRuntimeMin != null
                    && Double.isFinite(r.estimatedFullRuntimeMin) && r.estimatedFullRuntimeMin > 0.0) {
                if (first == null || r.bucketHourEpochSec < first.bucketHourEpochSec) {
                    first = r;
                }
                if (last == null || r.bucketHourEpochSec > last.bucketHourEpochSec) {
                    last = r;
                }
            }
        }
        if (first == null || last == null || last.bucketHourEpochSec <= first.bucketHourEpochSec) {
            return null;
        }
        double spanDays = (last.bucketHourEpochSec - first.bucketHourEpochSec) / 86_400.0;
        if (spanDays < 1.0) {
            return null;
        }
        double pctDrop = ((first.estimatedFullRuntimeMin - last.estimatedFullRuntimeMin) / first.estimatedFullRuntimeMin) * 100.0;
        return pctDrop * (30.0 / spanDays);
    }

    private static Map<String, Object> aggregateHostProfile(
            List<HostHourRollup> hostRollups,
            Collection<DiagnosticIndicator> indicators
    ) {
        String osCategory = "UNKNOWN";
        double maxWear = -1.0;
        boolean upsConfigured = false;
        int brownouts = 0;
        int outages = 0;
        if (hostRollups != null) {
            for (HostHourRollup r : hostRollups) {
                if (r == null) {
                    continue;
                }
                if (r.osFamily != null) {
                    String lower = r.osFamily.toLowerCase(Locale.ROOT);
                    if (lower.contains("ubuntu") || lower.contains("linux") || lower.contains("debian") || lower.contains("rhel")) {
                        osCategory = "LINUX";
                    } else if (lower.contains("windows")) {
                        osCategory = "WINDOWS";
                    }
                }
                if (r.nvmeWearPctUsed != null && r.nvmeWearPctUsed > maxWear) {
                    maxWear = r.nvmeWearPctUsed;
                }
                if (r.upsStatus != null && !"UNCONFIGURED".equalsIgnoreCase(r.upsStatus)) {
                    upsConfigured = true;
                }
                brownouts += Math.max(0, r.upsBrownoutCount);
                outages += Math.max(0, r.upsOnBatteryEvents);
            }
        }
        Map<String, Integer> hostDtcCounts = new LinkedHashMap<>();
        if (indicators != null) {
            for (DiagnosticIndicator ind : indicators) {
                if (ind != null && ("HOST".equals(ind.domain) || "NETWORK".equals(ind.domain))) {
                    hostDtcCounts.merge(sanitizeEnumToken(ind.dtcCode, "UNKNOWN"), 1, Integer::sum);
                }
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("osFamilyCategory", osCategory);
        m.put("ssdWearBucket", bucketizeWear(maxWear));
        m.put("upsConfigured", upsConfigured);
        m.put("upsBrownoutCount", brownouts);
        m.put("upsOutageCount", outages);
        m.put("hostDtcCountsByCode", hostDtcCounts);
        return m;
    }

    /**
     * Builds an anonymous, allowlist-sanitized rule provenance table mapping each fired
     * {@code (dtcCode, ruleId, ruleVersion)} tuple to its indicator count without exposing any
     * site, lane, hostname, or operator identity.
     */
    private static List<Map<String, Object>> aggregateRuleProvenance(Collection<DiagnosticIndicator> indicators) {
        if (indicators == null || indicators.isEmpty()) {
            return List.of();
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, String[]> partsByKey = new LinkedHashMap<>();
        for (DiagnosticIndicator ind : indicators) {
            if (ind == null) {
                continue;
            }
            String dtc = sanitizeEnumToken(ind.dtcCode, "UNKNOWN");
            String ruleId = sanitizeRuleId(ind.ruleId);
            String ruleVersion = sanitizeRuleVersion(ind.ruleVersion);
            String key = dtc + "|" + ruleId + "|" + ruleVersion;
            counts.merge(key, 1, Integer::sum);
            partsByKey.putIfAbsent(key, new String[]{dtc, ruleId, ruleVersion});
        }
        List<String> sortedKeys = new ArrayList<>(counts.keySet());
        Collections.sort(sortedKeys);
        List<Map<String, Object>> out = new ArrayList<>(sortedKeys.size());
        for (String key : sortedKeys) {
            String[] parts = partsByKey.get(key);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("dtcCode", parts[0]);
            item.put("ruleId", parts[1]);
            item.put("ruleVersion", parts[2]);
            item.put("indicatorCount", counts.get(key));
            out.add(item);
        }
        return out;
    }

    private static String sanitizeRuleId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "oscar.builtin.unspecified";
        }
        String clean = raw.trim().replaceAll("[^A-Za-z0-9._-]", "");
        if (clean.length() > 96) {
            clean = clean.substring(0, 96);
        }
        if (clean.isEmpty()) {
            return "oscar.builtin.unspecified";
        }
        if (URL_OR_HOST_PATTERN.matcher(clean).find()) {
            clean = clean.replace('.', '_');
        }
        if (URN_PATTERN.matcher(clean).find()
                || IPV4_PATTERN.matcher(clean).find()
                || IPV6_PATTERN.matcher(clean).find()
                || MAC_PATTERN.matcher(clean).find()
                || URL_OR_HOST_PATTERN.matcher(clean).find()
                || ISO_CONTAINER_PATTERN.matcher(clean).find()
                || MEDIA_OR_PATH_PATTERN.matcher(clean).find()) {
            return "custom.redacted";
        }
        return clean;
    }

    private static String sanitizeRuleVersion(String raw) {
        if (raw == null || raw.isBlank()) {
            return "4.1.0";
        }
        String clean = raw.trim().replaceAll("[^A-Za-z0-9._+-]", "");
        if (clean.length() > 32) {
            clean = clean.substring(0, 32);
        }
        if (clean.isEmpty()
                || IPV4_PATTERN.matcher(clean).find()
                || URL_OR_HOST_PATTERN.matcher(clean).find()) {
            return "unknown";
        }
        return clean;
    }

    private static String bucketizeLaneCount(int count) {
        if (count <= 0) return "0";
        if (count <= 3) return "1_TO_3";
        if (count <= 10) return "4_TO_10";
        if (count <= 25) return "11_TO_25";
        if (count <= 50) return "26_TO_50";
        return "OVER_50";
    }

    private static String bucketizeWear(double wearPct) {
        if (wearPct < 0.0) return "UNKNOWN";
        if (wearPct < 20.0) return "0_TO_19_PCT";
        if (wearPct < 50.0) return "20_TO_49_PCT";
        if (wearPct < 80.0) return "50_TO_79_PCT";
        return "80_PLUS_PCT";
    }

    private static String sanitizeEquipmentFamily(String raw) {
        if (raw == null || raw.isBlank()) {
            return "GENERIC_RPM";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "RAPISCAN_RPM", "TSA_RPM", "ASPECT_RPM", "YANTAR_RPM", "TSM_RPM",
                 "MOBILE_RS350", "MOBILE_KROMEK_D5", "MOBILE_SPECTROSCOPIC",
                 "CAMERA_RTSP", "HOST_SERVER", "UPS_POWER", "NETWORK_SWITCH" -> upper;
            default -> "GENERIC_RPM";
        };
    }

    private static String sanitizeMobileModel(String raw) {
        if (raw == null || raw.isBlank()) {
            return "GENERIC_MOBILE";
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("rs-350") || lower.contains("rs350")) return "RS-350";
        if (lower.contains("d5")) return "KROMEK_D5";
        if (lower.contains("d3s")) return "KROMEK_D3S";
        return "GENERIC_MOBILE";
    }

    private static String sanitizeMobileFamily(String rawFamily, String sanitizedModel) {
        if (rawFamily != null && !rawFamily.isBlank()) {
            String upper = rawFamily.trim().toUpperCase(Locale.ROOT);
            if ("MOBILE_RS350".equals(upper) || "MOBILE_KROMEK_D5".equals(upper) || "MOBILE_SPECTROSCOPIC".equals(upper)) {
                return upper;
            }
        }
        if ("RS-350".equals(sanitizedModel)) return "MOBILE_RS350";
        if ("KROMEK_D5".equals(sanitizedModel) || "KROMEK_D3S".equals(sanitizedModel)) return "MOBILE_KROMEK_D5";
        return "MOBILE_SPECTROSCOPIC";
    }

    static String sanitizeDriverModel(String raw, String sanitizedFamily) {
        String fallback = switch (sanitizedFamily != null ? sanitizedFamily : "GENERIC_RPM") {
            case "RAPISCAN_RPM" -> "Rapiscan-RPM";
            case "TSA_RPM" -> "TSA-RPM";
            case "ASPECT_RPM" -> "Aspect-RPM";
            case "YANTAR_RPM" -> "Yantar-RPM";
            case "TSM_RPM" -> "TSM-RPM";
            default -> "Generic-RPM";
        };
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        if (URN_PATTERN.matcher(trimmed).find()
                || IPV4_PATTERN.matcher(trimmed).find()
                || IPV6_PATTERN.matcher(trimmed).find()
                || MAC_PATTERN.matcher(trimmed).find()
                || URL_OR_HOST_PATTERN.matcher(trimmed).find()
                || ISO_CONTAINER_PATTERN.matcher(trimmed).find()
                || MEDIA_OR_PATH_PATTERN.matcher(trimmed).find()) {
            return fallback;
        }
        String clean = trimmed.replaceAll("[^A-Za-z0-9_-]", "");
        if (clean.length() > 40) {
            clean = clean.substring(0, 40);
        }
        if (clean.isEmpty() || ISO_CONTAINER_PATTERN.matcher(clean).find()) {
            return fallback;
        }
        return clean;
    }

    static String sanitizeFirmwareVersion(String raw) {
        if (raw == null || raw.isBlank()) {
            return "unknown";
        }
        String trimmed = raw.trim();
        if (URN_PATTERN.matcher(trimmed).find()
                || IPV6_PATTERN.matcher(trimmed).find()
                || MAC_PATTERN.matcher(trimmed).find()
                || URL_OR_HOST_PATTERN.matcher(trimmed).find()
                || ISO_CONTAINER_PATTERN.matcher(trimmed).find()
                || MEDIA_OR_PATH_PATTERN.matcher(trimmed).find()) {
            return "unknown";
        }
        String clean = trimmed.replaceAll("[^A-Za-z0-9._+-]", "");
        if (clean.length() > 32) {
            clean = clean.substring(0, 32);
        }
        if (clean.isEmpty()) {
            return "unknown";
        }
        // Collapse 4-part dotted numeric versions (e.g. 2.4.1.0 -> 2.4.1-0) so they never resemble IPv4 quads.
        if (IPV4_PATTERN.matcher(clean).find()) {
            int lastDot = clean.lastIndexOf('.');
            if (lastDot > 0) {
                clean = clean.substring(0, lastDot) + "-" + clean.substring(lastDot + 1);
            }
        }
        if (IPV4_PATTERN.matcher(clean).find() || URL_OR_HOST_PATTERN.matcher(clean).find()) {
            return "unknown";
        }
        return clean;
    }

    private static String sanitizeEnumToken(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String clean = raw.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_-]", "");
        return clean.isEmpty() ? fallback : clean;
    }

    private static String sanitizeVersionMajorMinor(String version) {
        if (version == null || version.isBlank()) {
            return "4.1";
        }
        var m = Pattern.compile("(\\d+\\.\\d+)").matcher(version);
        return m.find() ? m.group(1) : "4.1";
    }

    private static void addSensitiveToken(Set<String> target, String raw, int minLen) {
        if (raw == null) {
            return;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.length() >= minLen) {
            target.add(trimmed);
        }
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
