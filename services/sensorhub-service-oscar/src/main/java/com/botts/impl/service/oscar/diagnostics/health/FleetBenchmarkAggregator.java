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

import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.PrivacyChecklist;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Air-gap-safe offline cross-site fleet reliability benchmarking aggregator (zero outbound calls,
 * zero SQL, zero DuckDB). Validates up to {@link #MAX_EXPORTS} voluntary
 * {@code OSCAR_VOLUNTARY_FLEET_RELIABILITY} exports through
 * {@link FleetReliabilityExporter#verifyPrivacyGate(Object, FleetReliabilityExporter.SensitiveContext)}
 * before aggregating equipment model, mobile firmware, climate-band, and pseudonymous site metrics.
 */
public final class FleetBenchmarkAggregator {

    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_EXPORTS = 50;
    public static final int MAX_REQUEST_BYTES = 5 * 1024 * 1024;
    public static final int MAX_PORTAL_MODELS_PER_EXPORT = 256;
    public static final int MAX_MOBILE_MODELS_PER_EXPORT = 256;
    public static final int MAX_CLIMATE_TAGS_PER_EXPORT = 32;
    public static final int MAX_DTC_ENTRIES_PER_MODEL = 128;
    public static final long MAX_UNIT_COUNT = 100_000L;
    public static final long MAX_OPERATING_HOURS = 1_000_000_000L;
    public static final double MAX_DTC_VALUE_PER_CODE = 1_000_000_000.0;
    public static final int MAX_KEY_STRING_LENGTH = 96;
    private static final int TOP_DTC_LIMIT = 5;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    public static final class PrivacyGateRejectedException extends IllegalArgumentException {
        private final int exportIndex;
        private final PrivacyChecklist privacyChecklist;

        public PrivacyGateRejectedException(int exportIndex, PrivacyChecklist privacyChecklist) {
            super(buildMessage(exportIndex, privacyChecklist));
            this.exportIndex = exportIndex;
            this.privacyChecklist = privacyChecklist;
        }

        public int exportIndex() {
            return exportIndex;
        }

        public PrivacyChecklist privacyChecklist() {
            return privacyChecklist;
        }

        private static String buildMessage(int idx, PrivacyChecklist checklist) {
            String details = (checklist != null && checklist.violations() != null && !checklist.violations().isEmpty())
                    ? String.join("; ", checklist.violations())
                    : "privacy gate check failed";
            return "Export #" + idx + " rejected by automated privacy redaction gate: " + details;
        }
    }

    private FleetBenchmarkAggregator() {
    }

    private static final class PortalModelAcc {
        final String equipmentFamily;
        final String driverModel;
        final Set<Integer> siteIndices = new LinkedHashSet<>();
        long unitCount;
        long operatingHours;
        double rpmUptimeWeightedSum;
        long rpmUptimeWeightHours;
        double camUptimeWeightedSum;
        long camUptimeWeightHours;
        final List<Double> diurnalSwings = new ArrayList<>();
        final Map<String, Double> dtcCounts = new LinkedHashMap<>();

        PortalModelAcc(String equipmentFamily, String driverModel) {
            this.equipmentFamily = equipmentFamily;
            this.driverModel = driverModel;
        }
    }

    private static final class MobileModelAcc {
        final String equipmentFamily;
        final String deviceModel;
        final String firmwareVersion;
        final Set<Integer> siteIndices = new LinkedHashSet<>();
        long unitCount;
        long operatingHours;
        final List<Double> stabP95Values = new ArrayList<>();
        final List<Double> decaySlopes = new ArrayList<>();
        final List<Double> k40Drifts = new ArrayList<>();
        final Map<String, Double> dtcCounts = new LinkedHashMap<>();

        MobileModelAcc(String equipmentFamily, String deviceModel, String firmwareVersion) {
            this.equipmentFamily = equipmentFamily;
            this.deviceModel = deviceModel;
            this.firmwareVersion = firmwareVersion;
        }
    }

    private static final class ClimateAcc {
        final String climateTag;
        final Set<Integer> siteIndices = new LinkedHashSet<>();
        long operatingHours;
        double rpmUptimeWeightedSum;
        long rpmUptimeWeightHours;
        double camUptimeWeightedSum;
        long camUptimeWeightHours;
        final Map<String, Double> dtcCounts = new LinkedHashMap<>();

        ClimateAcc(String climateTag) {
            this.climateTag = climateTag;
        }
    }

    public static Map<String, Object> aggregate(List<?> rawExports, Instant now) {
        if (rawExports == null || rawExports.isEmpty()) {
            throw new IllegalArgumentException("At least one fleet reliability export is required");
        }
        if (rawExports.size() > MAX_EXPORTS) {
            throw new IllegalArgumentException("Cannot aggregate more than " + MAX_EXPORTS
                    + " fleet reliability exports per request (received " + rawExports.size() + ")");
        }
        JsonArray arr = new JsonArray(rawExports.size());
        for (Object item : rawExports) {
            if (item instanceof JsonElement je) {
                arr.add(je);
            } else {
                FleetReliabilityExporter.validateObjectTreeBounds(item, 0, new int[]{0});
                arr.add(GSON.toJsonTree(item));
            }
        }
        return aggregate(arr, now);
    }

    public static Map<String, Object> aggregate(JsonArray exportsArray, Instant now) {
        if (exportsArray == null || exportsArray.isEmpty()) {
            throw new IllegalArgumentException("At least one fleet reliability export is required");
        }
        if (exportsArray.size() > MAX_EXPORTS) {
            throw new IllegalArgumentException("Cannot aggregate more than " + MAX_EXPORTS
                    + " fleet reliability exports per request (received " + exportsArray.size() + ")");
        }

        // Phase 1: Validate structure and run adversarial Privacy Redaction Gate on EVERY export before ingesting ANY data.
        List<JsonObject> validatedExports = new ArrayList<>(exportsArray.size());
        for (int i = 0; i < exportsArray.size(); i++) {
            JsonElement el = exportsArray.get(i);
            if (el == null || !el.isJsonObject()) {
                throw new IllegalArgumentException("Export #" + i + " must be a JSON object");
            }
            JsonObject obj = el.getAsJsonObject();
            String exportType = getString(obj, "exportType");
            if (!FleetReliabilityExporter.EXPORT_TYPE.equals(exportType)) {
                throw new IllegalArgumentException("Export #" + i + " has unsupported exportType '"
                        + exportType + "' (expected '" + FleetReliabilityExporter.EXPORT_TYPE + "')");
            }
            int schemaVer = getInt(obj, "schemaVersion", -1);
            if (schemaVer != FleetReliabilityExporter.SCHEMA_VERSION) {
                throw new IllegalArgumentException("Export #" + i + " has unsupported schemaVersion " + schemaVer);
            }
            if (!obj.has("siteProfile") || !obj.get("siteProfile").isJsonObject()) {
                throw new IllegalArgumentException("Export #" + i + " is missing required siteProfile object");
            }

            PrivacyChecklist checklist = FleetReliabilityExporter.verifyPrivacyGate(obj, null);
            if (!checklist.passed()) {
                throw new PrivacyGateRejectedException(i, checklist);
            }
            validateExportBoundsAndKeys(i, obj);
            validatedExports.add(obj);
        }

        // Phase 2: Aggregate strictly validated, privacy-clean exports
        long totalOperatingLaneHours = 0L;
        long totalOperatingMobileHours = 0L;
        TreeSet<String> climateBands = new TreeSet<>();
        Map<String, PortalModelAcc> portalByKey = new LinkedHashMap<>();
        Map<String, MobileModelAcc> mobileByKey = new LinkedHashMap<>();
        Map<String, ClimateAcc> climateByTag = new LinkedHashMap<>();
        List<Map<String, Object>> siteComparisons = new ArrayList<>(validatedExports.size());

        for (int siteIdx = 0; siteIdx < validatedExports.size(); siteIdx++) {
            JsonObject exp = validatedExports.get(siteIdx);
            JsonObject siteProfile = exp.getAsJsonObject("siteProfile");

            String sitePseudonym = nonBlankOr(getString(siteProfile, "sitePseudonym"), "site-" + siteIdx);
            String laneCountBucket = nonBlankOr(getString(siteProfile, "laneCountBucket"), "0");
            String throughputTier = nonBlankOr(getString(siteProfile, "dailyThroughputTier"), "UNSPECIFIED");
            String oscarVersion = nonBlankOr(getString(siteProfile, "oscarVersion"), "unknown");

            List<String> siteClimateTags = new ArrayList<>();
            if (siteProfile.has("climateTags") && siteProfile.get("climateTags").isJsonArray()) {
                Set<String> seen = new LinkedHashSet<>();
                for (JsonElement tagEl : siteProfile.getAsJsonArray("climateTags")) {
                    if (tagEl != null && tagEl.isJsonPrimitive() && tagEl.getAsJsonPrimitive().isString()) {
                        String norm = tagEl.getAsString().trim().toUpperCase(Locale.ROOT);
                        if (FleetReliabilityExporter.ALLOWED_CLIMATE_TAGS.contains(norm) && seen.add(norm)) {
                            siteClimateTags.add(norm);
                            climateBands.add(norm);
                        }
                    }
                }
            }

            long siteLaneHours = 0L;
            double siteRpmUptimeSum = 0.0;
            long siteRpmUptimeWeight = 0L;
            double siteCamUptimeSum = 0.0;
            long siteCamUptimeWeight = 0L;
            Map<String, Double> siteDtcCounts = new LinkedHashMap<>();

            if (exp.has("portalModels") && exp.get("portalModels").isJsonArray()) {
                for (JsonElement pmEl : exp.getAsJsonArray("portalModels")) {
                    if (pmEl == null || !pmEl.isJsonObject()) {
                        continue;
                    }
                    JsonObject pm = pmEl.getAsJsonObject();
                    String family = nonBlankOr(getString(pm, "equipmentFamily"), "GENERIC_RPM");
                    String driverModel = nonBlankOr(getString(pm, "driverModel"),
                            FleetReliabilityExporter.sanitizeDriverModel(null, family));
                    long units = Math.max(0L, getLong(pm, "unitCount", 0L));
                    long opHours = Math.max(0L, getLong(pm, "operatingHours",
                            getLong(pm, "totalOperatingHours", 0L)));
                    Double rpmUptime = getDoubleNullable(pm, "rpmUptimePct",
                            getDoubleNullable(pm, "meanAvailabilityPct", null));
                    Double camUptime = getDoubleNullable(pm, "cameraUptimePct", null);
                    Double diurnal = getDoubleNullable(pm, "diurnalSwingP50Pct", null);
                    Map<String, Double> modelDtcCounts = extractDtcCounts(pm, opHours);

                    String key = family + "|" + driverModel;
                    PortalModelAcc acc = portalByKey.computeIfAbsent(key, k -> new PortalModelAcc(family, driverModel));
                    acc.siteIndices.add(siteIdx);
                    acc.unitCount = safeAddLong(acc.unitCount, units, "portal unitCount");
                    acc.operatingHours = safeAddLong(acc.operatingHours, opHours, "portal operatingHours");
                    if (rpmUptime != null && Double.isFinite(rpmUptime) && opHours > 0L) {
                        acc.rpmUptimeWeightedSum = safeAddFiniteDouble(acc.rpmUptimeWeightedSum, rpmUptime * opHours, "rpmUptimeWeightedSum");
                        acc.rpmUptimeWeightHours = safeAddLong(acc.rpmUptimeWeightHours, opHours, "rpmUptimeWeightHours");
                        siteRpmUptimeSum = safeAddFiniteDouble(siteRpmUptimeSum, rpmUptime * opHours, "siteRpmUptimeSum");
                        siteRpmUptimeWeight = safeAddLong(siteRpmUptimeWeight, opHours, "siteRpmUptimeWeight");
                    }
                    if (camUptime != null && Double.isFinite(camUptime) && opHours > 0L) {
                        acc.camUptimeWeightedSum = safeAddFiniteDouble(acc.camUptimeWeightedSum, camUptime * opHours, "camUptimeWeightedSum");
                        acc.camUptimeWeightHours = safeAddLong(acc.camUptimeWeightHours, opHours, "camUptimeWeightHours");
                        siteCamUptimeSum = safeAddFiniteDouble(siteCamUptimeSum, camUptime * opHours, "siteCamUptimeSum");
                        siteCamUptimeWeight = safeAddLong(siteCamUptimeWeight, opHours, "siteCamUptimeWeight");
                    }
                    if (diurnal != null && Double.isFinite(diurnal)) {
                        acc.diurnalSwings.add(diurnal);
                    }
                    for (Map.Entry<String, Double> de : modelDtcCounts.entrySet()) {
                        acc.dtcCounts.merge(de.getKey(), de.getValue(), FleetBenchmarkAggregator::safeMergeDouble);
                        siteDtcCounts.merge(de.getKey(), de.getValue(), FleetBenchmarkAggregator::safeMergeDouble);
                    }
                    siteLaneHours = safeAddLong(siteLaneHours, opHours, "siteLaneHours");
                    totalOperatingLaneHours = safeAddLong(totalOperatingLaneHours, opHours, "totalOperatingLaneHours");
                }
            }

            if (exp.has("mobileModels") && exp.get("mobileModels").isJsonArray()) {
                for (JsonElement mmEl : exp.getAsJsonArray("mobileModels")) {
                    if (mmEl == null || !mmEl.isJsonObject()) {
                        continue;
                    }
                    JsonObject mm = mmEl.getAsJsonObject();
                    String model = nonBlankOr(getString(mm, "deviceModel"), "GENERIC_MOBILE");
                    String family = nonBlankOr(getString(mm, "equipmentFamily"), "MOBILE_SPECTROSCOPIC");
                    String firmware = nonBlankOr(getString(mm, "firmwareVersion"), "unknown");
                    long units = Math.max(0L, getLong(mm, "unitCount", 0L));
                    long opHours = Math.max(0L, getLong(mm, "operatingHours", 0L));
                    Double stab = getDoubleNullable(mm, "coldStartStabP95MedianSec",
                            getDoubleNullable(mm, "medianColdStartStabP95Sec", null));
                    Double decay = getDoubleNullable(mm, "batteryDecaySlopePctPer30d", null);
                    Double k40 = getDoubleNullable(mm, "k40DriftP50Pct",
                            getDoubleNullable(mm, "medianAbsK40DriftPct", null));
                    Map<String, Double> modelDtcCounts = extractDtcCounts(mm, opHours);

                    String key = family + "|" + model + "|" + firmware;
                    MobileModelAcc acc = mobileByKey.computeIfAbsent(key, k -> new MobileModelAcc(family, model, firmware));
                    acc.siteIndices.add(siteIdx);
                    acc.unitCount = safeAddLong(acc.unitCount, units, "mobile unitCount");
                    acc.operatingHours = safeAddLong(acc.operatingHours, opHours, "mobile operatingHours");
                    if (stab != null && Double.isFinite(stab)) acc.stabP95Values.add(stab);
                    if (decay != null && Double.isFinite(decay)) acc.decaySlopes.add(decay);
                    if (k40 != null && Double.isFinite(k40)) acc.k40Drifts.add(k40);
                    for (Map.Entry<String, Double> de : modelDtcCounts.entrySet()) {
                        acc.dtcCounts.merge(de.getKey(), de.getValue(), FleetBenchmarkAggregator::safeMergeDouble);
                    }
                    totalOperatingMobileHours = safeAddLong(totalOperatingMobileHours, opHours, "totalOperatingMobileHours");
                }
            }

            // Attribute site lane metrics to each of its allowlisted climate tags
            for (String tag : siteClimateTags) {
                ClimateAcc cAcc = climateByTag.computeIfAbsent(tag, ClimateAcc::new);
                cAcc.siteIndices.add(siteIdx);
                cAcc.operatingHours = safeAddLong(cAcc.operatingHours, siteLaneHours, "climate operatingHours");
                cAcc.rpmUptimeWeightedSum = safeAddFiniteDouble(cAcc.rpmUptimeWeightedSum, siteRpmUptimeSum, "climate rpmUptimeWeightedSum");
                cAcc.rpmUptimeWeightHours = safeAddLong(cAcc.rpmUptimeWeightHours, siteRpmUptimeWeight, "climate rpmUptimeWeightHours");
                cAcc.camUptimeWeightedSum = safeAddFiniteDouble(cAcc.camUptimeWeightedSum, siteCamUptimeSum, "climate camUptimeWeightedSum");
                cAcc.camUptimeWeightHours = safeAddLong(cAcc.camUptimeWeightHours, siteCamUptimeWeight, "climate camUptimeWeightHours");
                for (Map.Entry<String, Double> de : siteDtcCounts.entrySet()) {
                    cAcc.dtcCounts.merge(de.getKey(), de.getValue(), FleetBenchmarkAggregator::safeMergeDouble);
                }
            }

            double siteDtcTotal = sumValues(siteDtcCounts);
            double siteDtcRate = siteLaneHours > 0L
                    ? SubsystemHealthModels.round2((siteDtcTotal * 1000.0) / (double) siteLaneHours)
                    : 0.0;
            double siteRpmUptimePct = siteRpmUptimeWeight > 0L
                    ? SubsystemHealthModels.round3(siteRpmUptimeSum / (double) siteRpmUptimeWeight)
                    : 100.0;
            double siteCamUptimePct = siteCamUptimeWeight > 0L
                    ? SubsystemHealthModels.round3(siteCamUptimeSum / (double) siteCamUptimeWeight)
                    : 100.0;

            Map<String, Object> siteRow = new LinkedHashMap<>();
            siteRow.put("sitePseudonym", sitePseudonym);
            siteRow.put("laneCountBucket", laneCountBucket);
            siteRow.put("dailyThroughputTier", throughputTier);
            siteRow.put("climateTags", siteClimateTags);
            siteRow.put("oscarVersion", oscarVersion);
            siteRow.put("operatingHours", siteLaneHours);
            siteRow.put("totalDtcRatePer1000Hours", siteDtcRate);
            siteRow.put("rpmUptimePct", siteRpmUptimePct);
            siteRow.put("cameraUptimePct", siteCamUptimePct);
            siteComparisons.add(siteRow);
        }

        List<Map<String, Object>> byPortalModel = new ArrayList<>(portalByKey.size());
        for (PortalModelAcc acc : portalByKey.values()) {
            double totalDtcs = sumValues(acc.dtcCounts);
            double totalRate = acc.operatingHours > 0L
                    ? SubsystemHealthModels.round2((totalDtcs * 1000.0) / (double) acc.operatingHours)
                    : 0.0;
            Double mtbf = (totalDtcs > 0.0 && acc.operatingHours > 0L)
                    ? SubsystemHealthModels.round1((double) acc.operatingHours / totalDtcs)
                    : null;
            Double diurnalP50 = acc.diurnalSwings.isEmpty()
                    ? null
                    : SubsystemHealthModels.round2(PeerBaselineNormalizer.median(acc.diurnalSwings));
            double rpmUptime = acc.rpmUptimeWeightHours > 0L
                    ? SubsystemHealthModels.round3(acc.rpmUptimeWeightedSum / (double) acc.rpmUptimeWeightHours)
                    : 100.0;
            double camUptime = acc.camUptimeWeightHours > 0L
                    ? SubsystemHealthModels.round3(acc.camUptimeWeightedSum / (double) acc.camUptimeWeightHours)
                    : 100.0;

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("equipmentFamily", acc.equipmentFamily);
            m.put("driverModel", acc.driverModel);
            m.put("siteCount", acc.siteIndices.size());
            m.put("unitCount", acc.unitCount);
            m.put("operatingHours", acc.operatingHours);
            m.put("totalDtcRatePer1000Hours", totalRate);
            m.put("estimatedMtbfHours", mtbf);
            m.put("diurnalSwingP50Pct", diurnalP50);
            m.put("rpmUptimePct", rpmUptime);
            m.put("cameraUptimePct", camUptime);
            m.put("topDtcRatesPer1000Hours", topDtcRates(acc.dtcCounts, acc.operatingHours));
            byPortalModel.add(m);
        }
        byPortalModel.sort(Comparator.comparing((Map<String, Object> m) -> String.valueOf(m.get("equipmentFamily")))
                .thenComparing(m -> String.valueOf(m.get("driverModel"))));

        List<Map<String, Object>> byMobileModelFirmware = new ArrayList<>(mobileByKey.size());
        for (MobileModelAcc acc : mobileByKey.values()) {
            double totalDtcs = sumValues(acc.dtcCounts);
            double totalRate = acc.operatingHours > 0L
                    ? SubsystemHealthModels.round2((totalDtcs * 1000.0) / (double) acc.operatingHours)
                    : 0.0;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("equipmentFamily", acc.equipmentFamily);
            m.put("deviceModel", acc.deviceModel);
            m.put("firmwareVersion", acc.firmwareVersion);
            m.put("siteCount", acc.siteIndices.size());
            m.put("unitCount", acc.unitCount);
            m.put("operatingHours", acc.operatingHours);
            m.put("totalDtcRatePer1000Hours", totalRate);
            m.put("coldStartStabP95MedianSec", acc.stabP95Values.isEmpty()
                    ? null : SubsystemHealthModels.round1(PeerBaselineNormalizer.median(acc.stabP95Values)));
            m.put("batteryDecaySlopePctPer30d", acc.decaySlopes.isEmpty()
                    ? null : SubsystemHealthModels.round2(PeerBaselineNormalizer.median(acc.decaySlopes)));
            m.put("k40DriftP50Pct", acc.k40Drifts.isEmpty()
                    ? null : SubsystemHealthModels.round2(PeerBaselineNormalizer.median(acc.k40Drifts)));
            m.put("topDtcRatesPer1000Hours", topDtcRates(acc.dtcCounts, acc.operatingHours));
            byMobileModelFirmware.add(m);
        }
        byMobileModelFirmware.sort(Comparator.comparing((Map<String, Object> m) -> String.valueOf(m.get("equipmentFamily")))
                .thenComparing(m -> String.valueOf(m.get("deviceModel")))
                .thenComparing(m -> String.valueOf(m.get("firmwareVersion"))));

        List<Map<String, Object>> byClimateTag = new ArrayList<>(climateByTag.size());
        for (ClimateAcc acc : climateByTag.values()) {
            double totalDtcs = sumValues(acc.dtcCounts);
            double totalRate = acc.operatingHours > 0L
                    ? SubsystemHealthModels.round2((totalDtcs * 1000.0) / (double) acc.operatingHours)
                    : 0.0;
            double rpmUptime = acc.rpmUptimeWeightHours > 0L
                    ? SubsystemHealthModels.round3(acc.rpmUptimeWeightedSum / (double) acc.rpmUptimeWeightHours)
                    : 100.0;
            double camUptime = acc.camUptimeWeightHours > 0L
                    ? SubsystemHealthModels.round3(acc.camUptimeWeightedSum / (double) acc.camUptimeWeightHours)
                    : 100.0;

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("climateTag", acc.climateTag);
            m.put("siteCount", acc.siteIndices.size());
            m.put("operatingHours", acc.operatingHours);
            m.put("totalDtcRatePer1000Hours", totalRate);
            m.put("rpmUptimePct", rpmUptime);
            m.put("cameraUptimePct", camUptime);
            m.put("topDtcRatesPer1000Hours", topDtcRates(acc.dtcCounts, acc.operatingHours));
            byClimateTag.add(m);
        }
        byClimateTag.sort(Comparator.comparing(m -> String.valueOf(m.get("climateTag"))));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", SCHEMA_VERSION);
        result.put("generatedAt", (now != null ? now : Instant.now()).toString());
        result.put("exportsAccepted", validatedExports.size());
        result.put("privacyGatePassedAll", true);
        result.put("totalOperatingLaneHours", totalOperatingLaneHours);
        result.put("totalOperatingMobileHours", totalOperatingMobileHours);
        result.put("climateBandsRepresented", new ArrayList<>(climateBands));
        result.put("byPortalModel", byPortalModel);
        result.put("byMobileModelFirmware", byMobileModelFirmware);
        result.put("byClimateTag", byClimateTag);
        result.put("siteComparisons", siteComparisons);
        return result;
    }

    private static void validateExportBoundsAndKeys(int exportIdx, JsonObject exp) {
        String prefix = "Export #" + exportIdx + ": ";
        JsonObject siteProfile = exp.getAsJsonObject("siteProfile");
        validateOptionalBoundedKey(siteProfile, "sitePseudonym", prefix + "siteProfile.sitePseudonym");
        validateOptionalBoundedKey(siteProfile, "laneCountBucket", prefix + "siteProfile.laneCountBucket");
        validateOptionalBoundedKey(siteProfile, "dailyThroughputTier", prefix + "siteProfile.dailyThroughputTier");
        validateOptionalBoundedKey(siteProfile, "oscarVersion", prefix + "siteProfile.oscarVersion");

        if (siteProfile.has("climateTags") && !siteProfile.get("climateTags").isJsonNull()) {
            if (!siteProfile.get("climateTags").isJsonArray()) {
                throw new IllegalArgumentException(prefix + "siteProfile.climateTags must be a JSON array");
            }
            JsonArray tags = siteProfile.getAsJsonArray("climateTags");
            if (tags.size() > MAX_CLIMATE_TAGS_PER_EXPORT) {
                throw new IllegalArgumentException(prefix + "climateTags count (" + tags.size()
                        + ") exceeds maximum of " + MAX_CLIMATE_TAGS_PER_EXPORT);
            }
            for (int t = 0; t < tags.size(); t++) {
                JsonElement tagEl = tags.get(t);
                if (tagEl != null && tagEl.isJsonPrimitive() && tagEl.getAsJsonPrimitive().isString()) {
                    validateKeyString(tagEl.getAsString(), prefix + "climateTags[" + t + "]");
                }
            }
        }

        if (exp.has("portalModels") && !exp.get("portalModels").isJsonNull()) {
            if (!exp.get("portalModels").isJsonArray()) {
                throw new IllegalArgumentException(prefix + "portalModels must be a JSON array");
            }
            JsonArray portals = exp.getAsJsonArray("portalModels");
            if (portals.size() > MAX_PORTAL_MODELS_PER_EXPORT) {
                throw new IllegalArgumentException(prefix + "portalModels count (" + portals.size()
                        + ") exceeds maximum of " + MAX_PORTAL_MODELS_PER_EXPORT);
            }
            for (int m = 0; m < portals.size(); m++) {
                JsonElement pmEl = portals.get(m);
                if (pmEl == null || pmEl.isJsonNull()) {
                    continue;
                }
                if (!pmEl.isJsonObject()) {
                    throw new IllegalArgumentException(prefix + "portalModels[" + m + "] must be a JSON object");
                }
                JsonObject pm = pmEl.getAsJsonObject();
                String ctx = prefix + "portalModels[" + m + "].";
                validateOptionalBoundedKey(pm, "equipmentFamily", ctx + "equipmentFamily");
                validateOptionalBoundedKey(pm, "driverModel", ctx + "driverModel");
                validateOptionalLongRange(pm, "unitCount", 0L, MAX_UNIT_COUNT, ctx + "unitCount");
                validateOptionalLongRange(pm, "operatingHours", 0L, MAX_OPERATING_HOURS, ctx + "operatingHours");
                validateOptionalLongRange(pm, "totalOperatingHours", 0L, MAX_OPERATING_HOURS, ctx + "totalOperatingHours");
                validateOptionalDoubleRange(pm, "rpmUptimePct", 0.0, 100.0, ctx + "rpmUptimePct");
                validateOptionalDoubleRange(pm, "meanAvailabilityPct", 0.0, 100.0, ctx + "meanAvailabilityPct");
                validateOptionalDoubleRange(pm, "cameraUptimePct", 0.0, 100.0, ctx + "cameraUptimePct");
                validateOptionalDoubleRange(pm, "diurnalSwingP50Pct", 0.0, 10_000.0, ctx + "diurnalSwingP50Pct");
                validateOptionalDtcMap(pm, "dtcCountsByCode", ctx + "dtcCountsByCode");
                validateOptionalDtcMap(pm, "dtcRatesPer1000Hours", ctx + "dtcRatesPer1000Hours");
            }
        }

        if (exp.has("mobileModels") && !exp.get("mobileModels").isJsonNull()) {
            if (!exp.get("mobileModels").isJsonArray()) {
                throw new IllegalArgumentException(prefix + "mobileModels must be a JSON array");
            }
            JsonArray mobiles = exp.getAsJsonArray("mobileModels");
            if (mobiles.size() > MAX_MOBILE_MODELS_PER_EXPORT) {
                throw new IllegalArgumentException(prefix + "mobileModels count (" + mobiles.size()
                        + ") exceeds maximum of " + MAX_MOBILE_MODELS_PER_EXPORT);
            }
            for (int m = 0; m < mobiles.size(); m++) {
                JsonElement mmEl = mobiles.get(m);
                if (mmEl == null || mmEl.isJsonNull()) {
                    continue;
                }
                if (!mmEl.isJsonObject()) {
                    throw new IllegalArgumentException(prefix + "mobileModels[" + m + "] must be a JSON object");
                }
                JsonObject mm = mmEl.getAsJsonObject();
                String ctx = prefix + "mobileModels[" + m + "].";
                validateOptionalBoundedKey(mm, "equipmentFamily", ctx + "equipmentFamily");
                validateOptionalBoundedKey(mm, "deviceModel", ctx + "deviceModel");
                validateOptionalBoundedKey(mm, "firmwareVersion", ctx + "firmwareVersion");
                validateOptionalLongRange(mm, "unitCount", 0L, MAX_UNIT_COUNT, ctx + "unitCount");
                validateOptionalLongRange(mm, "operatingHours", 0L, MAX_OPERATING_HOURS, ctx + "operatingHours");
                validateOptionalDoubleRange(mm, "coldStartStabP95MedianSec", 0.0, 86_400.0, ctx + "coldStartStabP95MedianSec");
                validateOptionalDoubleRange(mm, "medianColdStartStabP95Sec", 0.0, 86_400.0, ctx + "medianColdStartStabP95Sec");
                validateOptionalDoubleRange(mm, "batteryDecaySlopePctPer30d", -1_000.0, 1_000.0, ctx + "batteryDecaySlopePctPer30d");
                validateOptionalDoubleRange(mm, "k40DriftP50Pct", 0.0, 1_000.0, ctx + "k40DriftP50Pct");
                validateOptionalDoubleRange(mm, "medianAbsK40DriftPct", 0.0, 1_000.0, ctx + "medianAbsK40DriftPct");
                validateOptionalDtcMap(mm, "dtcCountsByCode", ctx + "dtcCountsByCode");
                validateOptionalDtcMap(mm, "dtcRatesPer1000Hours", ctx + "dtcRatesPer1000Hours");
            }
        }
    }

    private static void validateOptionalBoundedKey(JsonObject obj, String key, String fieldPath) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(fieldPath + " must be a string");
        }
        validateKeyString(el.getAsString(), fieldPath);
    }

    private static void validateKeyString(String raw, String fieldPath) {
        if (raw == null) {
            return;
        }
        if (raw.length() > MAX_KEY_STRING_LENGTH) {
            throw new IllegalArgumentException(fieldPath + " exceeds maximum length of " + MAX_KEY_STRING_LENGTH + " chars");
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException(fieldPath + " contains forbidden control character");
            }
        }
    }

    private static void validateOptionalLongRange(JsonObject obj, String key, long min, long max, String fieldPath) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(fieldPath + " must be a finite integer in [" + min + ", " + max + "]");
        }
        try {
            double asDouble = el.getAsDouble();
            if (!Double.isFinite(asDouble)) {
                throw new IllegalArgumentException(fieldPath + " must be finite");
            }
            BigDecimal bd = el.getAsBigDecimal();
            if (bd.compareTo(BigDecimal.valueOf(min)) < 0 || bd.compareTo(BigDecimal.valueOf(max)) > 0) {
                throw new IllegalArgumentException(fieldPath + " out of allowed range [" + min + ", " + max + "]");
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(fieldPath + " is not a valid finite number", e);
        }
    }

    private static void validateOptionalDoubleRange(JsonObject obj, String key, double min, double max, String fieldPath) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(fieldPath + " must be a finite number in [" + min + ", " + max + "]");
        }
        try {
            double v = el.getAsDouble();
            if (!Double.isFinite(v) || v < min || v > max) {
                throw new IllegalArgumentException(fieldPath + " out of allowed range [" + min + ", " + max + "]");
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(fieldPath + " is not a valid finite number", e);
        }
    }

    private static void validateOptionalDtcMap(JsonObject obj, String key, String fieldPath) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return;
        }
        JsonElement mapEl = obj.get(key);
        if (!mapEl.isJsonObject()) {
            throw new IllegalArgumentException(fieldPath + " must be a JSON object");
        }
        JsonObject mapObj = mapEl.getAsJsonObject();
        if (mapObj.size() > MAX_DTC_ENTRIES_PER_MODEL) {
            throw new IllegalArgumentException(fieldPath + " entry count (" + mapObj.size()
                    + ") exceeds maximum of " + MAX_DTC_ENTRIES_PER_MODEL);
        }
        for (Map.Entry<String, JsonElement> e : mapObj.entrySet()) {
            String code = e.getKey();
            if (code == null || code.isBlank()) {
                throw new IllegalArgumentException(fieldPath + " contains blank DTC key");
            }
            validateKeyString(code, fieldPath + "." + code);
            JsonElement val = e.getValue();
            if (val == null || val.isJsonNull()) {
                continue;
            }
            if (!val.isJsonPrimitive() || !val.getAsJsonPrimitive().isNumber()) {
                throw new IllegalArgumentException(fieldPath + "." + code + " must be a finite non-negative number");
            }
            double v = val.getAsDouble();
            if (!Double.isFinite(v) || v < 0.0 || v > MAX_DTC_VALUE_PER_CODE) {
                throw new IllegalArgumentException(fieldPath + "." + code
                        + " out of allowed range [0, " + MAX_DTC_VALUE_PER_CODE + "]");
            }
        }
    }

    private static long safeAddLong(long a, long b, String label) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Numeric overflow while aggregating " + label, overflow);
        }
    }

    private static double safeAddFiniteDouble(double a, double b, String label) {
        double sum = a + b;
        if (!Double.isFinite(sum)) {
            throw new IllegalArgumentException("Non-finite numeric overflow while aggregating " + label);
        }
        return sum;
    }

    private static double safeMergeDouble(double a, double b) {
        return safeAddFiniteDouble(a, b, "DTC counts");
    }

    private static Map<String, Double> extractDtcCounts(JsonObject modelObj, long opHours) {
        Map<String, Double> out = new LinkedHashMap<>();
        if (modelObj.has("dtcCountsByCode") && modelObj.get("dtcCountsByCode").isJsonObject()) {
            JsonObject counts = modelObj.getAsJsonObject("dtcCountsByCode");
            for (Map.Entry<String, JsonElement> e : counts.entrySet()) {
                if (e.getValue() != null && e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isNumber()) {
                    double v = e.getValue().getAsDouble();
                    if (Double.isFinite(v) && v > 0.0) {
                        out.put(e.getKey(), v);
                    }
                }
            }
            if (!out.isEmpty()) {
                return out;
            }
        }
        if (opHours > 0L && modelObj.has("dtcRatesPer1000Hours") && modelObj.get("dtcRatesPer1000Hours").isJsonObject()) {
            JsonObject rates = modelObj.getAsJsonObject("dtcRatesPer1000Hours");
            for (Map.Entry<String, JsonElement> e : rates.entrySet()) {
                if (e.getValue() != null && e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isNumber()) {
                    double r = e.getValue().getAsDouble();
                    if (Double.isFinite(r) && r > 0.0) {
                        out.put(e.getKey(), (r * (double) opHours) / 1000.0);
                    }
                }
            }
        }
        return out;
    }

    private static Map<String, Double> topDtcRates(Map<String, Double> dtcCounts, long operatingHours) {
        if (dtcCounts == null || dtcCounts.isEmpty() || operatingHours <= 0L) {
            return Map.of();
        }
        List<Map.Entry<String, Double>> entries = new ArrayList<>(dtcCounts.entrySet());
        entries.sort(Comparator.<Map.Entry<String, Double>>comparingDouble(Map.Entry::getValue).reversed()
                .thenComparing(Map.Entry::getKey));
        Map<String, Double> out = new LinkedHashMap<>();
        int count = 0;
        for (Map.Entry<String, Double> e : entries) {
            if (e.getValue() <= 0.0) {
                continue;
            }
            double rate = SubsystemHealthModels.round2((e.getValue() * 1000.0) / (double) operatingHours);
            out.put(e.getKey(), rate);
            if (++count >= TOP_DTC_LIMIT) {
                break;
            }
        }
        return out;
    }

    private static double sumValues(Map<String, Double> map) {
        double sum = 0.0;
        for (Double v : map.values()) {
            if (v != null && Double.isFinite(v) && v > 0.0) {
                sum += v;
            }
        }
        return sum;
    }

    private static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return null;
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() ? el.getAsString() : null;
    }

    private static int getInt(JsonObject obj, String key, int def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return def;
        try {
            return el.getAsInt();
        } catch (Exception ignored) {
            return def;
        }
    }

    private static long getLong(JsonObject obj, String key, long def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return def;
        try {
            return el.getAsLong();
        } catch (Exception ignored) {
            return def;
        }
    }

    private static Double getDoubleNullable(JsonObject obj, String key, Double fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return fallback;
        try {
            double v = el.getAsDouble();
            return Double.isFinite(v) ? v : fallback;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static String nonBlankOr(String s, String fallback) {
        return (s != null && !s.isBlank()) ? s.trim() : fallback;
    }
}
