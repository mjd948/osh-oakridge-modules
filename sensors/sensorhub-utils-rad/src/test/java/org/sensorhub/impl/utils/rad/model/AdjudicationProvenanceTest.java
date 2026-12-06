package org.sensorhub.impl.utils.rad.model;

import net.opengis.swe.v20.DataBlock;
import org.junit.Test;
import org.sensorhub.impl.utils.rad.model.Adjudication.ParsedFeedback;
import org.sensorhub.impl.utils.rad.model.Adjudication.ProvenanceMetadata;
import org.sensorhub.impl.utils.rad.model.Adjudication.SubmissionMode;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class AdjudicationProvenanceTest {

    @Test
    public void parsesTrailingProvenanceAndStripsSentinelCleanly() {
        String raw = "Confirmed ceramic tile NORM\n"
                + Adjudication.ADJ_METADATA_PREFIX
                + "{\"mode\":\"BULK_UI\",\"batchId\":\"batch-99\",\"batchSize\":8,\"dwellSec\":4.25}";

        ParsedFeedback parsed = Adjudication.parseFeedbackProvenance(raw);
        assertEquals("Confirmed ceramic tile NORM", parsed.cleanText());
        assertEquals(SubmissionMode.BULK_UI, parsed.provenance().mode());
        assertEquals("batch-99", parsed.provenance().batchId());
        assertEquals(Integer.valueOf(8), parsed.provenance().batchSize());
        assertEquals(Double.valueOf(4.25), parsed.provenance().dwellSec());
        assertTrue(parsed.provenance().isBulk());

        // Alias produces identical output
        assertEquals(parsed, Adjudication.parseProvenanceMetadata(raw));
    }

    @Test
    public void preservesEmlMetadataWhenNoProvenanceOrWhenBothPresent() {
        String emlOnly = "Automated EML release\n"
                + Adjudication.EML_METADATA_PREFIX
                + "{\"result\":\"RELEASE\",\"overallSourceType\":\"NORM\",\"probabilityNORM\":0.94}";
        ParsedFeedback parsedEmlOnly = Adjudication.parseFeedbackProvenance(emlOnly);
        assertEquals(emlOnly, parsedEmlOnly.cleanText());
        assertEquals(SubmissionMode.LEGACY_UNCLASSIFIED, parsedEmlOnly.provenance().mode());
        assertEquals(SubmissionMode.EML_AUTO,
                Adjudication.resolveEffectiveSubmissionMode(
                        parsedEmlOnly.provenance(), Adjudication.EML_NON_THREAT_CODE, "EML"));

        String both = emlOnly + "\n"
                + Adjudication.ADJ_METADATA_PREFIX
                + "{\"mode\":\"EML_AUTO\"}";
        ParsedFeedback parsedBoth = Adjudication.parseFeedbackProvenance(both);
        assertEquals(emlOnly, parsedBoth.cleanText());
        assertFalse(parsedBoth.cleanText().contains(Adjudication.ADJ_METADATA_PREFIX));
        assertTrue(parsedBoth.cleanText().contains(Adjudication.EML_METADATA_PREFIX));
        assertEquals(SubmissionMode.EML_AUTO, parsedBoth.provenance().mode());
        assertNull(parsedBoth.provenance().dwellSec());
    }

    @Test
    public void missingDwellStaysNullAndLegacyCodesAutoClassify() {
        String quickNoDwell = Adjudication.ADJ_METADATA_PREFIX + "{\"mode\":\"QUICK_VIEW\"}";
        ParsedFeedback parsed = Adjudication.parseFeedbackProvenance(quickNoDwell);
        assertEquals("", parsed.cleanText());
        assertEquals(SubmissionMode.QUICK_VIEW, parsed.provenance().mode());
        assertNull(parsed.provenance().dwellSec());
        assertNull(parsed.provenance().batchId());
        assertNull(parsed.provenance().batchSize());

        assertEquals(SubmissionMode.EXT_OCC_AUTO,
                Adjudication.resolveEffectiveSubmissionMode(
                        ProvenanceMetadata.LEGACY, Adjudication.EXTENDED_OCCUPANCY_GAMMA_CODE, "AUTO"));
        assertEquals(SubmissionMode.EML_AUTO,
                Adjudication.resolveEffectiveSubmissionMode(
                        ProvenanceMetadata.LEGACY, Adjudication.EML_NON_THREAT_CODE, "EML"));
        assertEquals(SubmissionMode.LEGACY_UNCLASSIFIED,
                Adjudication.resolveEffectiveSubmissionMode(
                        ProvenanceMetadata.LEGACY, 4, "op_legacy"));
    }

    @Test
    public void malformedJsonAndProseMentionHandledSafelyWithoutChangingDataBlockLayout() {
        String malformed = "Manual note " + Adjudication.ADJ_METADATA_PREFIX + "{not-valid-json";
        ParsedFeedback bad = Adjudication.parseFeedbackProvenance(malformed);
        assertEquals(malformed, bad.cleanText());
        assertEquals(SubmissionMode.LEGACY_UNCLASSIFIED, bad.provenance().mode());

        String proseAndSentinel = "Saw literal " + Adjudication.ADJ_METADATA_PREFIX + " in note\n"
                + Adjudication.ADJ_METADATA_PREFIX + "{\"mode\":\"EVENT_DETAILS\",\"dwellSec\":19.5}";
        ParsedFeedback ok = Adjudication.parseFeedbackProvenance(proseAndSentinel);
        assertEquals("Saw literal " + Adjudication.ADJ_METADATA_PREFIX + " in note", ok.cleanText());
        assertEquals(SubmissionMode.EVENT_DETAILS, ok.provenance().mode());
        assertEquals(Double.valueOf(19.5), ok.provenance().dwellSec());

        // Verify DataBlock round-trip preserves exact SWE Common structure
        String encodedFeedback = Adjudication.appendProvenanceMetadata(
                "Driver verified cargo",
                new ProvenanceMetadata(SubmissionMode.EVENT_DETAILS, null, null, 24.5));
        Adjudication original = new Adjudication.Builder()
                .feedback(encodedFeedback)
                .adjudicationCode(4)
                .isotopes(List.of("K"))
                .secondaryInspectionStatus(Adjudication.SecondaryInspectionStatus.COMPLETED)
                .filePaths(List.of("scan.n42"))
                .occupancyObsId("obs-123")
                .vehicleId("TRK-42")
                .build();
        DataBlock block = Adjudication.fromAdjudication(original);
        assertNotNull(block);
        Adjudication decoded = Adjudication.toAdjudication(block);
        assertEquals(encodedFeedback, decoded.getFeedback());
        assertEquals(4, decoded.getAdjudicationCode());
        assertEquals("obs-123", decoded.getOccupancyObsId());
        assertEquals("TRK-42", decoded.getVehicleId());
        ParsedFeedback roundTripped = Adjudication.parseFeedbackProvenance(decoded.getFeedback());
        assertEquals("Driver verified cargo", roundTripped.cleanText());
        assertEquals(SubmissionMode.EVENT_DETAILS, roundTripped.provenance().mode());
        assertEquals(Double.valueOf(24.5), roundTripped.provenance().dwellSec());
    }
}
