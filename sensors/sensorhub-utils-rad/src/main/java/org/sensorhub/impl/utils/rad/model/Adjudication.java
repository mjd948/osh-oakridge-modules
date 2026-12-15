package org.sensorhub.impl.utils.rad.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.vast.data.DataArrayImpl;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;

public class Adjudication {

    /** Reserved automated disposition code for Extended Occupancy Gamma Alarm auto-adjudications. */
    public static final int EXTENDED_OCCUPANCY_GAMMA_CODE = 9998;

    /** Marker stored in Occupancy.adjudicatedIds prior to publication for Extended Occupancy Gamma Alarm auto-adjudications. */
    public static final String EXTENDED_OCCUPANCY_GAMMA_MARKER = "extended-occupancy-gamma";

    /** Sender/username recorded on automated Extended Occupancy Gamma Alarm adjudication commands. */
    public static final String EXTENDED_OCCUPANCY_AUTO_ADJUDICATOR_USERNAME = "AUTO";

    /** Reserved automated disposition code for EML Non-Threat releases. */
    public static final int EML_NON_THREAT_CODE = 9999;

    /** Marker stored in Occupancy.adjudicatedIds prior to publication for zero-flash Dashboard suppression and CQL filtering. */
    public static final String EML_NON_THREAT_MARKER = "eml-non-threat";

    /** Prefix for synthetic adjudication code markers stored in Occupancy.adjudicatedIds (e.g. "code:4") for indexed CQL filtering. */
    public static final String ADJUDICATION_CODE_MARKER_PREFIX = "code:";

    /** Sender/username recorded on automated EML Non-Threat adjudication commands. */
    public static final String EML_AUTO_ADJUDICATOR_USERNAME = "EML";

    /** Prefix separating human-readable adjudication summary text from structured EML JSON metadata in feedback. */
    public static final String EML_METADATA_PREFIX = "EML_METADATA:";

    /**
     * Trailing sentinel prefix inside {@code feedback} carrying compact JSON provenance metadata
     * ({@code {"mode":"...","batchId":"...","batchSize":N,"dwellSec":D}}) without modifying the
     * SWE Common DataBlock field count of {@code createAdjudicationRecord()}.
     */
    public static final String ADJ_METADATA_PREFIX = "OSCAR_ADJ_META:";

    private static final int MAX_BATCH_ID_LENGTH = 128;
    public static final int MAX_ISOTOPES = 256;
    public static final int MAX_FILE_PATHS = 256;

    public enum SubmissionMode {
        EVENT_DETAILS,
        QUICK_VIEW,
        BULK_UI,
        EML_AUTO,
        EXT_OCC_AUTO,
        LEGACY_UNCLASSIFIED;

        public static SubmissionMode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return LEGACY_UNCLASSIFIED;
            }
            try {
                return SubmissionMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return LEGACY_UNCLASSIFIED;
            }
        }
    }

    public record ProvenanceMetadata(
            SubmissionMode mode,
            String batchId,
            Integer batchSize,
            Double dwellSec
    ) {
        public static final ProvenanceMetadata LEGACY =
                new ProvenanceMetadata(SubmissionMode.LEGACY_UNCLASSIFIED, null, null, null);

        public ProvenanceMetadata {
            mode = mode != null ? mode : SubmissionMode.LEGACY_UNCLASSIFIED;
            if (batchId != null) {
                String trimmed = batchId.trim();
                if (trimmed.isEmpty()) {
                    batchId = null;
                } else if (trimmed.length() > MAX_BATCH_ID_LENGTH) {
                    batchId = trimmed.substring(0, MAX_BATCH_ID_LENGTH);
                } else {
                    batchId = trimmed;
                }
            }
            if (batchSize != null && batchSize <= 0) {
                batchSize = null;
            }
            if (dwellSec != null && (!Double.isFinite(dwellSec) || dwellSec < 0.0)) {
                dwellSec = null;
            }
        }

        public boolean isBulk() {
            return mode == SubmissionMode.BULK_UI || (batchSize != null && batchSize > 1);
        }

        public String toSentinelSuffix() {
            JsonObject obj = new JsonObject();
            obj.addProperty("mode", mode.name());
            if (batchId != null) {
                obj.addProperty("batchId", batchId);
            }
            if (batchSize != null) {
                obj.addProperty("batchSize", batchSize);
            }
            if (dwellSec != null) {
                double rounded = Math.round(dwellSec * 100.0) / 100.0;
                obj.addProperty("dwellSec", rounded);
            }
            return ADJ_METADATA_PREFIX + obj.toString();
        }
    }

    public record ParsedFeedback(
            String cleanText,
            ProvenanceMetadata provenance
    ) {
        public ParsedFeedback {
            cleanText = cleanText != null ? cleanText : "";
            provenance = provenance != null ? provenance : ProvenanceMetadata.LEGACY;
        }
    }

    /**
     * Parses trailing {@link #ADJ_METADATA_PREFIX} JSON provenance metadata from raw adjudication
     * feedback and returns the human-readable text with {@code OSCAR_ADJ_META:{...}} cleanly stripped
     * while preserving any {@link #EML_METADATA_PREFIX} payload intact.
     */
    public static ParsedFeedback parseFeedbackProvenance(String rawFeedback) {
        if (rawFeedback == null || rawFeedback.isEmpty()) {
            return new ParsedFeedback("", ProvenanceMetadata.LEGACY);
        }
        int idx = rawFeedback.lastIndexOf(ADJ_METADATA_PREFIX);
        if (idx < 0) {
            return new ParsedFeedback(rawFeedback.trim(), ProvenanceMetadata.LEGACY);
        }
        int afterPrefix = idx + ADJ_METADATA_PREFIX.length();
        int jsonStart = afterPrefix;
        while (jsonStart < rawFeedback.length() && Character.isWhitespace(rawFeedback.charAt(jsonStart))) {
            jsonStart++;
        }
        if (jsonStart >= rawFeedback.length() || rawFeedback.charAt(jsonStart) != '{') {
            return new ParsedFeedback(rawFeedback.trim(), ProvenanceMetadata.LEGACY);
        }
        int jsonEnd = findJsonObjectEnd(rawFeedback, jsonStart);
        if (jsonEnd < 0) {
            return new ParsedFeedback(rawFeedback.trim(), ProvenanceMetadata.LEGACY);
        }

        String jsonPart = rawFeedback.substring(jsonStart, jsonEnd);
        try {
            JsonElement parsed = JsonParser.parseString(jsonPart);
            if (parsed == null || !parsed.isJsonObject()) {
                return new ParsedFeedback(rawFeedback.trim(), ProvenanceMetadata.LEGACY);
            }
            JsonObject obj = parsed.getAsJsonObject();
            SubmissionMode mode = SubmissionMode.parse(readOptionalString(obj, "mode"));
            String batchId = readOptionalString(obj, "batchId");
            Integer batchSize = readOptionalPositiveInt(obj, "batchSize");
            Double dwellSec = readOptionalNonNegativeDouble(obj, "dwellSec");
            ProvenanceMetadata meta = new ProvenanceMetadata(mode, batchId, batchSize, dwellSec);

            String before = rawFeedback.substring(0, idx).trim();
            String after = rawFeedback.substring(jsonEnd).trim();
            String clean;
            if (before.isEmpty()) {
                clean = after;
            } else if (after.isEmpty()) {
                clean = before;
            } else {
                clean = before + "\n" + after;
            }
            return new ParsedFeedback(clean, meta);
        } catch (Exception ignored) {
            return new ParsedFeedback(rawFeedback.trim(), ProvenanceMetadata.LEGACY);
        }
    }

    /** Alias for {@link #parseFeedbackProvenance(String)}. */
    public static ParsedFeedback parseProvenanceMetadata(String rawFeedback) {
        return parseFeedbackProvenance(rawFeedback);
    }

    /**
     * Resolves the effective submission mode, auto-classifying legacy or untagged
     * EML Non-Threat ({@code 9999}) and Extended Occupancy Gamma ({@code 9998}) dispositions.
     */
    public static SubmissionMode resolveEffectiveSubmissionMode(
            ProvenanceMetadata provenance,
            int adjudicationCode,
            String username
    ) {
        if (adjudicationCode == EML_NON_THREAT_CODE) {
            return SubmissionMode.EML_AUTO;
        }
        if (adjudicationCode == EXTENDED_OCCUPANCY_GAMMA_CODE) {
            return SubmissionMode.EXT_OCC_AUTO;
        }
        if (provenance != null && provenance.mode() != null && provenance.mode() != SubmissionMode.LEGACY_UNCLASSIFIED) {
            return provenance.mode();
        }
        return SubmissionMode.LEGACY_UNCLASSIFIED;
    }

    /**
     * Appends compact {@link #ADJ_METADATA_PREFIX} provenance JSON to human-readable feedback text
     * without altering the SWE Common record layout.
     */
    public static String appendProvenanceMetadata(String userFeedback, ProvenanceMetadata metadata) {
        String clean = userFeedback == null ? "" : userFeedback.trim();
        if (metadata == null) {
            return clean;
        }
        String suffix = metadata.toSentinelSuffix();
        return clean.isEmpty() ? suffix : (clean + "\n" + suffix);
    }

    private static int findJsonObjectEnd(String text, int startIdx) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = startIdx; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else {
                if (c == '"') {
                    inString = true;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        return i + 1;
                    }
                }
            }
        }
        return -1;
    }

    private static String readOptionalString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        try {
            JsonElement el = obj.get(key);
            if (!el.isJsonPrimitive()) {
                return null;
            }
            String s = el.getAsString();
            return (s == null || s.isBlank()) ? null : s.trim();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Integer readOptionalPositiveInt(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        try {
            JsonElement el = obj.get(key);
            if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
                return null;
            }
            int v = el.getAsInt();
            return v > 0 ? v : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Double readOptionalNonNegativeDouble(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        try {
            JsonElement el = obj.get(key);
            if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
                return null;
            }
            double v = el.getAsDouble();
            return (Double.isFinite(v) && v >= 0.0) ? v : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    public static boolean isSyntheticMarker(String value) {
        if (value == null)
            return false;
        String trimmed = value.trim();
        return EML_NON_THREAT_MARKER.equals(trimmed)
                || EXTENDED_OCCUPANCY_GAMMA_MARKER.equals(trimmed)
                || parseAdjudicationCodeMarker(trimmed).isPresent();
    }

    public static String adjudicationCodeMarker(int code) {
        if (code < 0)
            throw new IllegalArgumentException("Adjudication code must be non-negative: " + code);
        return ADJUDICATION_CODE_MARKER_PREFIX + code;
    }

    public static OptionalInt parseAdjudicationCodeMarker(String value) {
        if (value == null)
            return OptionalInt.empty();
        String trimmed = value.trim();
        if (!trimmed.startsWith(ADJUDICATION_CODE_MARKER_PREFIX))
            return OptionalInt.empty();
        String digits = trimmed.substring(ADJUDICATION_CODE_MARKER_PREFIX.length());
        if (digits.isEmpty())
            return OptionalInt.empty();
        for (int i = 0; i < digits.length(); i++) {
            if (!Character.isDigit(digits.charAt(i)))
                return OptionalInt.empty();
        }
        try {
            int parsed = Integer.parseInt(digits);
            return parsed >= 0 ? OptionalInt.of(parsed) : OptionalInt.empty();
        } catch (NumberFormatException e) {
            return OptionalInt.empty();
        }
    }

    private String feedback;
    private int adjudicationCode;
    private List<String> isotopes;
    private SecondaryInspectionStatus secondaryInspectionStatus;
    private List<String> filePaths;
    private String occupancyObsId;
    private String vehicleId;


    public enum SecondaryInspectionStatus {
        NONE, REQUESTED, COMPLETED
    }

    public static class Builder {

        Adjudication instance;

        public Builder() {
            this.instance = new Adjudication();
        }

        public Builder feedback(String feedback) {
            instance.feedback = feedback;
            return this;
        }

        public Builder adjudicationCode(int code) {
            instance.adjudicationCode = code;
            return this;
        }

        public Builder isotopes(List<String> isotopes) {
            instance.isotopes = isotopes;
            return this;
        }

        public Builder filePaths(List<String> filePaths) {
            instance.filePaths = filePaths;
            return this;
        }

        public Builder occupancyObsId(String occupancyObsId) {
            instance.occupancyObsId = occupancyObsId;
            return this;
        }

        public Builder vehicleId(String vehicleId) {
            instance.vehicleId = vehicleId;
            return this;
        }

        public Builder secondaryInspectionStatus(SecondaryInspectionStatus secondaryInspectionStatus) {
            instance.secondaryInspectionStatus = secondaryInspectionStatus;
            return this;
        }

        public Adjudication build() {
            return instance;
        }
    }

    public String getFeedback() {
        return feedback;
    }

    public int getAdjudicationCode() {
        return adjudicationCode;
    }

    public List<String> getIsotopes() {
        return isotopes;
    }

    public SecondaryInspectionStatus getSecondaryInspectionStatus() {
        return secondaryInspectionStatus;
    }

    public List<String> getFilePaths() {
        return filePaths;
    }

    public String getOccupancyObsId() {
        return occupancyObsId;
    }

    public String getVehicleId() {
        return vehicleId;
    }


    public static DataBlock fromAdjudication(Adjudication adjudication) {
        RADHelper radHelper = new RADHelper();
        DataComponent resultStructure = radHelper.createAdjudicationRecord();
        DataBlock dataBlock = resultStructure.createDataBlock();
        resultStructure.setData(dataBlock);

        int index = 0;

        dataBlock.setStringValue(index++, adjudication.getFeedback());
        dataBlock.setIntValue(index++, adjudication.getAdjudicationCode());

        List<String> isotopes = adjudication.getIsotopes() != null ? adjudication.getIsotopes() : List.of();
        int isotopeCount = isotopes.size();
        if (isotopeCount > MAX_ISOTOPES) {
            throw new IllegalArgumentException("Isotope list exceeds maximum allowed count (" + MAX_ISOTOPES + ")");
        }
        dataBlock.setIntValue(index++, isotopeCount);

        var isotopesArray = ((DataArrayImpl) resultStructure.getComponent("isotopes"));
        isotopesArray.updateSize();
        dataBlock.updateAtomCount();

        for (int i = 0; i < isotopeCount; i++ )
            dataBlock.setStringValue(index++, isotopes.get(i));
        
        dataBlock.setStringValue(index++, adjudication.getSecondaryInspectionStatus().toString());

        List<String> filePaths = adjudication.getFilePaths() != null ? adjudication.getFilePaths() : List.of();
        int filesCount = filePaths.size();
        if (filesCount > MAX_FILE_PATHS) {
            throw new IllegalArgumentException("File path list exceeds maximum allowed count (" + MAX_FILE_PATHS + ")");
        }
        dataBlock.setIntValue(index++, filesCount);

        var filesArray = ((DataArrayImpl) resultStructure.getComponent("filePaths"));
        filesArray.updateSize();
        dataBlock.updateAtomCount();

        for (int i = 0; i < filesCount; i++ )
            dataBlock.setStringValue(index++, filePaths.get(i));
        
        dataBlock.setStringValue(index++, adjudication.getOccupancyObsId());
        dataBlock.setStringValue(index, adjudication.getVehicleId());

        return dataBlock;
    }


    public static Adjudication toAdjudication(DataBlock dataBlock) {
        int index = 0;

        var feedback = dataBlock.getStringValue(index++);
        var adjudicationCode = dataBlock.getIntValue(index++);
        var isotopeCount = dataBlock.getIntValue(index++);
        if (isotopeCount < 0 || isotopeCount > MAX_ISOTOPES) {
            throw new IllegalArgumentException("Isotope count out of allowed range (0.." + MAX_ISOTOPES + "): " + isotopeCount);
        }

        List<String> isotopes = new ArrayList<>(isotopeCount);
        for (int i = 0; i < isotopeCount; i++)
            isotopes.add(dataBlock.getStringValue(index++));

        var secondaryInspectionStatus = SecondaryInspectionStatus.valueOf(dataBlock.getStringValue(index++));
        var filePathCount = dataBlock.getIntValue(index++);
        if (filePathCount < 0 || filePathCount > MAX_FILE_PATHS) {
            throw new IllegalArgumentException("File path count out of allowed range (0.." + MAX_FILE_PATHS + "): " + filePathCount);
        }

        List<String> filePaths = new ArrayList<>(filePathCount);
        for (int i = 0; i < filePathCount; i++)
            filePaths.add(dataBlock.getStringValue(index++));

        var occupancyObsId = dataBlock.getStringValue(index++);
        var vehicleId = dataBlock.getStringValue(index);

        return new Builder()
                .feedback(feedback)
                .adjudicationCode(adjudicationCode)
                .isotopes(isotopes)
                .secondaryInspectionStatus(secondaryInspectionStatus)
                .filePaths(filePaths)
                .occupancyObsId(occupancyObsId)
                .vehicleId(vehicleId)
                .build();
    }
}
