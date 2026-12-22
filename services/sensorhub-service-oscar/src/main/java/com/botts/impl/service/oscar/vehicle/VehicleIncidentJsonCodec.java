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

package com.botts.impl.service.oscar.vehicle;

import com.botts.impl.service.oscar.reports.helpers.ReportCmdType;
import com.botts.impl.service.oscar.reports.helpers.ReportDataAggregator.AdjudicationDetailRecord;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.OcrMatchSummary;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.ParsedFederatedPasses;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.ProfileSample;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.VehicleIncidentData;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.VehiclePassRecord;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator.WebIdSummary;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonWriter;
import org.sensorhub.impl.utils.rad.model.Adjudication;

import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Package-private collaborator for JSON payload serialization and federated pass envelope parsing
 * in {@link VehicleIncidentAggregator}.
 */
final class VehicleIncidentJsonCodec {

    private VehicleIncidentJsonCodec() {}

    static void writeJsonPayload(JsonWriter jw, VehicleIncidentData data, boolean isReport) throws IOException {
        jw.beginObject();
        if (isReport) {
            jw.name("reportType").value(ReportCmdType.VEHICLE_INCIDENT.name());
            jw.name("reportTitle").value("Vehicle Incident Report");
        } else {
            jw.name("schemaVersion").value(1);
        }
        jw.name("nodeId").value(data.nodeId());
        jw.name("vehicleId").value(data.formattedVehicleId());
        jw.name("rawVehicleId").value(data.rawVehicleId());
        jw.name("normalizedVehicleId").value(data.normalizedVehicleId());
        jw.name("matchMode").value(data.matchMode().wireName());
        jw.name("scope").value(data.scopeSummary());
        jw.name("startDateTime").value(data.start() != null ? DateTimeFormatter.ISO_INSTANT.format(data.start()) : "");
        jw.name("endDateTime").value(data.end() != null ? DateTimeFormatter.ISO_INSTANT.format(data.end()) : "");
        jw.name("generatedAt").value(DateTimeFormatter.ISO_INSTANT.format(Instant.now()));
        jw.name("totalMatched").value(data.totalMatchedBeforeLimit());
        jw.name("truncated").value(data.truncated());
        jw.name("federatedTruncated").value(data.federatedTruncated());
        jw.name("federatedOmittedCount").value(data.federatedOmittedCount());

        jw.name("summary").beginObject();
        jw.name("totalPasses").value(data.passes().size());
        jw.name("alarmingPasses").value(data.alarmingPassCount());
        jw.name("openAlarmPasses").value(data.openAlarmPassCount());
        jw.name("emlAutoReleasePasses").value(data.emlAutoReleasePassCount());
        jw.name("spectroscopicPasses").value(data.spectroscopicPassCount());
        jw.name("distinctLanes").value(data.distinctLaneCount());
        jw.name("distinctNodes").value(data.distinctNodeCount());
        jw.name("latestDisposition").value(data.latestDispositionLabel());
        jw.name("latestDispositionGroup").value(data.latestDispositionGroup());
        jw.name("confirmedIsotopes").beginArray();
        for (String iso : data.confirmedIsotopes()) {
            jw.value(iso);
        }
        jw.endArray();
        jw.endObject();

        jw.name("passes").beginArray();
        for (VehiclePassRecord pass : data.passes()) {
            writePassJson(jw, pass);
        }
        jw.endArray();
        jw.endObject();
    }

    private static void writePassJson(JsonWriter jw, VehiclePassRecord pass) throws IOException {
        jw.beginObject();
        jw.name("nodeId").value(pass.nodeId());
        jw.name("nodeName").value(pass.nodeName());
        jw.name("federatedRemote").value(pass.federatedRemote());
        jw.name("laneUid").value(pass.laneUid());
        jw.name("laneName").value(pass.laneName());
        jw.name("datastreamId").value(pass.datastreamId());
        jw.name("occupancyObsId").value(pass.occupancyObsId());
        jw.name("occupancyCount").value(pass.occupancyCount());
        jw.name("systemType").value(pass.systemType());
        jw.name("startTime").value(pass.startTimeIso());
        jw.name("endTime").value(pass.endTimeIso());
        jw.name("samplingTime").value(pass.samplingTimeIso());
        jw.name("durationSeconds").value(pass.durationSeconds());
        jw.name("gammaAlarm").value(pass.gammaAlarm());
        jw.name("neutronAlarm").value(pass.neutronAlarm());
        jw.name("alarmCategoryCode").value(pass.alarmCategoryCode());
        jw.name("alarmStatusLabel").value(pass.alarmStatusLabel());
        jw.name("emlAutoReleased").value(pass.emlAutoReleased());
        jw.name("maxGammaCount").value(pass.maxGammaCount());
        jw.name("maxNeutronCount").value(pass.maxNeutronCount());
        jw.name("neutronBackground").value(pass.neutronBackground());
        jw.name("vehicleId").value(pass.vehicleId());
        jw.name("normalizedVehicleId").value(pass.normalizedVehicleId());
        jw.name("vehicleIdSource").value(pass.vehicleIdSource());

        if (pass.ocr() != null) {
            jw.name("ocr").beginObject();
            jw.name("value").value(pass.ocr().value());
            jw.name("normalizedValue").value(pass.ocr().normalizedValue());
            jw.name("idType").value(pass.ocr().idType());
            jw.name("confidence").value(Math.round(pass.ocr().confidence() * 10000.0) / 10000.0);
            jw.name("checksumValid").value(pass.ocr().checksumValid());
            jw.name("readCount").value(pass.ocr().readCount());
            jw.name("cameraUid").value(pass.ocr().cameraUid());
            jw.name("frameTime").value(pass.ocr().frameTimeIso());
            jw.name("evidenceImagePath").value(pass.ocr().evidenceImagePath());
            jw.endObject();
        }

        if (!pass.emlDecision().isEmpty() || !pass.emlSourceType().isEmpty()
                || pass.emlNormProbPct() != null || pass.emlThreatProbPct() != null) {
            jw.name("eml").beginObject();
            jw.name("decision").value(pass.emlDecision());
            jw.name("sourceType").value(pass.emlSourceType());
            if (pass.emlNormProbPct() != null) {
                jw.name("normProbabilityPct").value(Math.round(pass.emlNormProbPct() * 100.0) / 100.0);
            }
            if (pass.emlThreatProbPct() != null) {
                jw.name("threatProbabilityPct").value(Math.round(pass.emlThreatProbPct() * 100.0) / 100.0);
            }
            jw.endObject();
        }

        jw.name("confirmedIsotopes").beginArray();
        for (String iso : pass.confirmedIsotopes()) {
            jw.value(iso);
        }
        jw.endArray();

        jw.name("videoPaths").beginArray();
        for (String vp : pass.videoPaths()) {
            jw.value(vp);
        }
        jw.endArray();

        jw.name("webIdAnalyses").beginArray();
        for (WebIdSummary w : pass.webIdAnalyses()) {
            jw.beginObject();
            jw.name("obsId").value(w.obsId());
            jw.name("sampleTime").value(w.sampleTimeIso());
            jw.name("isotopeString").value(w.isotopeString());
            jw.name("isotopes").beginArray();
            for (String iso : w.isotopes()) {
                jw.value(iso);
            }
            jw.endArray();
            jw.name("drf").value(w.drf());
            jw.name("estimatedDose").value(w.estimatedDose());
            jw.name("chi2").value(w.chi2());
            jw.name("errorMessage").value(w.errorMessage());
            jw.name("warnings").beginArray();
            for (String warn : w.warnings()) {
                jw.value(warn);
            }
            jw.endArray();
            jw.endObject();
        }
        jw.endArray();

        jw.name("adjudications").beginArray();
        for (AdjudicationDetailRecord adj : pass.adjudications()) {
            jw.beginObject();
            jw.name("timeUtc").value(adj.timeUtcIso().isEmpty() ? adj.timeUtcDisplay() : adj.timeUtcIso());
            jw.name("username").value(adj.username());
            jw.name("adjudicationCode").value(adj.adjudicationCode());
            jw.name("dispositionLabel").value(adj.dispositionLabel());
            jw.name("dispositionGroup").value(adj.dispositionGroup());
            jw.name("secondaryInspectionStatus").value(adj.secondaryInspectionStatus());
            jw.name("vehicleId").value(adj.vehicleId());
            jw.name("summary").value(adj.formattedSummary());
            jw.name("isotopes").beginArray();
            for (String iso : adj.isotopes()) {
                jw.value(iso);
            }
            jw.endArray();
            jw.name("filePaths").beginArray();
            for (String fp : adj.filePaths()) {
                jw.value(fp);
            }
            jw.endArray();
            jw.endObject();
        }
        jw.endArray();

        if (!pass.radiationProfile().isEmpty()) {
            jw.name("radiationProfile").beginArray();
            for (ProfileSample sample : pass.radiationProfile()) {
                jw.beginObject();
                jw.name("timestampMs").value(sample.timestampMs());
                jw.name("offsetSeconds").value(sample.offsetSeconds());
                jw.name("gammaCounts").value(sample.gammaCounts());
                jw.name("neutronCounts").value(sample.neutronCounts());
                jw.endObject();
            }
            jw.endArray();
        }

        jw.endObject();
    }

    static List<VehiclePassRecord> parseFederatedPasses(JsonArray arr) {
        return parseFederatedPassesWithMetadata(arr).passes();
    }

    static ParsedFederatedPasses parseFederatedPassesWithMetadata(JsonArray arr) {
        if (arr == null || arr.isEmpty()) {
            return ParsedFederatedPasses.EMPTY;
        }
        int cap = Math.min(arr.size(), VehicleIncidentAggregator.MAX_FEDERATED_PASSES);
        int omittedCount = 0;
        for (int i = cap; i < arr.size(); i++) {
            JsonElement extra = arr.get(i);
            if (extra != null && extra.isJsonObject()) {
                omittedCount++;
            }
        }
        boolean federatedTruncated = omittedCount > 0;
        List<VehiclePassRecord> parsed = new ArrayList<>(cap);
        for (int i = 0; i < cap; i++) {
            JsonElement el = arr.get(i);
            if (el == null || !el.isJsonObject()) {
                continue;
            }
            JsonObject o = el.getAsJsonObject();
            String nodeId = getJsonString(o, "nodeId");
            if (nodeId.isEmpty()) {
                nodeId = "federated-node";
            }
            String nodeName = getJsonString(o, "nodeName");
            if (nodeName.isEmpty()) {
                nodeName = nodeId;
            }
            String laneUid = getJsonString(o, "laneUid");
            String laneName = getJsonString(o, "laneName");
            if (laneName.isEmpty()) {
                laneName = laneUid.isEmpty() ? "Remote Lane" : laneUid;
            }
            String occObsId = getJsonString(o, "occupancyObsId");
            if (occObsId.isEmpty()) {
                occObsId = "fed-pass-" + i;
            }
            String rawVehicle = getJsonString(o, "vehicleId");
            String normVehicle = getJsonString(o, "normalizedVehicleId");
            if (normVehicle.isEmpty()) {
                normVehicle = VehicleIncidentAggregator.normalizeVehicleId(rawVehicle);
            } else {
                normVehicle = VehicleIncidentAggregator.normalizeVehicleId(normVehicle);
            }
            String formattedVehicle = VehicleIncidentAggregator.formatVehicleIdDisplay(rawVehicle, normVehicle);

            OcrMatchSummary ocr = null;
            if (o.has("ocr") && o.get("ocr").isJsonObject()) {
                JsonObject ocrObj = o.getAsJsonObject("ocr");
                String ocrVal = getJsonString(ocrObj, "value");
                String ocrNorm = VehicleIncidentAggregator.normalizeVehicleId(getJsonString(ocrObj, "normalizedValue"));
                if (ocrNorm.isEmpty()) {
                    ocrNorm = VehicleIncidentAggregator.normalizeVehicleId(ocrVal);
                }
                ocr = new OcrMatchSummary(
                        ocrVal,
                        ocrNorm,
                        getJsonString(ocrObj, "idType"),
                        (float) getJsonDoubleOrZero(ocrObj, "confidence"),
                        getJsonBoolean(ocrObj, "checksumValid"),
                        getJsonIntOrZero(ocrObj, "readCount"),
                        getJsonString(ocrObj, "cameraUid"),
                        getJsonString(ocrObj, "frameTime"),
                        getJsonString(ocrObj, "evidenceImagePath")
                );
            }

            List<AdjudicationDetailRecord> adjs = new ArrayList<>();
            if (o.has("adjudications") && o.get("adjudications").isJsonArray()) {
                JsonArray adjArr = o.getAsJsonArray("adjudications");
                int seq = 1;
                for (JsonElement aEl : adjArr) {
                    if (aEl == null || !aEl.isJsonObject()) {
                        continue;
                    }
                    JsonObject aObj = aEl.getAsJsonObject();
                    String tUtc = getJsonString(aObj, "timeUtc");
                    int code = getJsonIntOrZero(aObj, "adjudicationCode");
                    String dispLabel = getJsonString(aObj, "dispositionLabel");
                    if (dispLabel.isEmpty()) {
                        dispLabel = "Code " + code;
                    }
                    String dispGroup = getJsonString(aObj, "dispositionGroup");
                    if (dispGroup.isEmpty()) {
                        dispGroup = "Other";
                    }
                    String summary = getJsonString(aObj, "summary");
                    adjs.add(new AdjudicationDetailRecord(
                            laneUid,
                            seq++,
                            tUtc,
                            tUtc,
                            VehicleIncidentAggregator.defaultIfBlank(getJsonString(aObj, "username"), "-"),
                            code,
                            dispLabel,
                            dispGroup,
                            readJsonStringList(aObj, "isotopes"),
                            VehicleIncidentAggregator.defaultIfBlank(getJsonString(aObj, "secondaryInspectionStatus"), "-"),
                            VehicleIncidentAggregator.defaultIfBlank(getJsonString(aObj, "vehicleId"), "-"),
                            occObsId,
                            summary,
                            summary,
                            "",
                            "",
                            null,
                            null,
                            null,
                            null,
                            null,
                            readJsonStringList(aObj, "filePaths")
                    ));
                }
            }
            AdjudicationDetailRecord latestAdj = adjs.isEmpty() ? null : adjs.get(adjs.size() - 1);

            String emlDecision = "";
            String emlSource = "";
            Double emlNormPct = null;
            Double emlThreatPct = null;
            if (o.has("eml") && o.get("eml").isJsonObject()) {
                JsonObject emlObj = o.getAsJsonObject("eml");
                emlDecision = getJsonString(emlObj, "decision");
                emlSource = getJsonString(emlObj, "sourceType");
                emlNormPct = getJsonNullableDouble(emlObj, "normProbabilityPct");
                emlThreatPct = getJsonNullableDouble(emlObj, "threatProbabilityPct");
            }

            List<WebIdSummary> webIds = new ArrayList<>();
            if (o.has("webIdAnalyses") && o.get("webIdAnalyses").isJsonArray()) {
                for (JsonElement wEl : o.getAsJsonArray("webIdAnalyses")) {
                    if (wEl == null || !wEl.isJsonObject()) {
                        continue;
                    }
                    JsonObject wObj = wEl.getAsJsonObject();
                    webIds.add(new WebIdSummary(
                            getJsonString(wObj, "obsId"),
                            getJsonString(wObj, "sampleTime"),
                            getJsonString(wObj, "isotopeString"),
                            readJsonStringList(wObj, "isotopes"),
                            getJsonString(wObj, "drf"),
                            getJsonDoubleOrZero(wObj, "estimatedDose"),
                            getJsonDoubleOrZero(wObj, "chi2"),
                            getJsonString(wObj, "errorMessage"),
                            readJsonStringList(wObj, "warnings")
                    ));
                }
            }

            boolean gAlarm = getJsonBoolean(o, "gammaAlarm");
            boolean nAlarm = getJsonBoolean(o, "neutronAlarm");
            String alarmCat = getJsonString(o, "alarmCategoryCode");
            boolean emlAuto = getJsonBoolean(o, "emlAutoReleased")
                    || (latestAdj != null && latestAdj.adjudicationCode() == Adjudication.EML_NON_THREAT_CODE);
            String alarmLabel = getJsonString(o, "alarmStatusLabel");
            if (alarmLabel.isEmpty()) {
                alarmLabel = VehicleIncidentAggregator.buildAlarmStatusLabel(gAlarm, nAlarm, alarmCat, emlAuto);
            }
            String sysType = getJsonString(o, "systemType");
            if (sysType.isEmpty()) {
                sysType = (!alarmCat.isEmpty() || !webIds.isEmpty())
                        ? VehicleIncidentAggregator.SYSTEM_TYPE_SPECTROSCOPIC
                        : VehicleIncidentAggregator.SYSTEM_TYPE_GROSS;
            }

            Set<String> isotopes = new LinkedHashSet<>(readJsonStringList(o, "confirmedIsotopes"));
            for (WebIdSummary w : webIds) {
                isotopes.addAll(w.isotopes());
            }
            for (AdjudicationDetailRecord adj : adjs) {
                isotopes.addAll(adj.isotopes());
            }

            parsed.add(new VehiclePassRecord(
                    nodeId,
                    nodeName,
                    true,
                    laneUid,
                    laneName,
                    getJsonString(o, "datastreamId"),
                    occObsId,
                    getJsonIntOrZero(o, "occupancyCount"),
                    sysType,
                    getJsonString(o, "startTime"),
                    getJsonString(o, "endTime"),
                    getJsonString(o, "samplingTime"),
                    getJsonDoubleOrZero(o, "durationSeconds"),
                    gAlarm,
                    nAlarm,
                    alarmCat,
                    alarmLabel,
                    emlAuto,
                    getJsonIntOrZero(o, "maxGammaCount"),
                    getJsonIntOrZero(o, "maxNeutronCount"),
                    getJsonDoubleOrZero(o, "neutronBackground"),
                    formattedVehicle,
                    normVehicle,
                    VehicleIncidentAggregator.defaultIfBlank(getJsonString(o, "vehicleIdSource"), "adjudication"),
                    ocr,
                    List.copyOf(adjs),
                    latestAdj,
                    emlDecision,
                    emlSource,
                    emlNormPct,
                    emlThreatPct,
                    List.copyOf(webIds),
                    List.copyOf(isotopes),
                    readJsonStringList(o, "videoPaths"),
                    List.of()
            ));
        }
        return new ParsedFederatedPasses(List.copyOf(parsed), federatedTruncated, omittedCount);
    }

    static String extractLaneUidSpec(JsonObject obj) {
        for (String key : List.of("laneUID", "laneUIDs", "lanes")) {
            if (!obj.has(key) || obj.get(key).isJsonNull()) {
                continue;
            }
            JsonElement el = obj.get(key);
            if (el.isJsonPrimitive()) {
                return el.getAsString().trim();
            }
            if (el.isJsonArray()) {
                List<String> items = new ArrayList<>();
                for (JsonElement item : el.getAsJsonArray()) {
                    if (item != null && item.isJsonPrimitive() && !item.getAsString().isBlank()) {
                        items.add(item.getAsString().trim());
                    }
                }
                return String.join(",", items);
            }
        }
        return "";
    }

    static List<String> readJsonStringList(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonElement el : obj.getAsJsonArray(key)) {
            if (el != null && el.isJsonPrimitive() && !el.getAsString().isBlank()) {
                out.add(el.getAsString().trim());
            }
        }
        return List.copyOf(out);
    }

    static String getJsonString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return "";
        }
        try {
            return obj.get(key).getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    static Double getJsonNullableDouble(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        try {
            double v = obj.get(key).getAsDouble();
            return Double.isFinite(v) ? v : null;
        } catch (Exception e) {
            return null;
        }
    }

    static double getJsonDoubleOrZero(JsonObject obj, String key) {
        Double v = getJsonNullableDouble(obj, key);
        return v != null ? v : 0.0;
    }

    static int getJsonIntOrZero(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return 0;
        }
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return 0;
        }
    }

    static boolean getJsonBoolean(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return false;
        }
        try {
            return obj.get(key).getAsBoolean();
        } catch (Exception e) {
            return false;
        }
    }
}
