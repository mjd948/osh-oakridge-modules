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

import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.OSCARSystem;
import com.botts.impl.service.oscar.diagnostics.GatewayTlsCertInspector;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.AccountStatus;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.AssessmentSnapshot;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.AttentionFlag;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.BackfillState;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.OperatorMetrics;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.reports.RequestReportControl;
import com.botts.impl.service.oscar.reports.helpers.EventReportType;
import com.botts.impl.service.oscar.reports.helpers.ReportCmdType;
import com.botts.impl.service.oscar.reports.helpers.ReportFormat;
import com.botts.impl.service.oscar.reports.helpers.TableGenerator;
import com.botts.impl.service.oscar.reports.types.AdjudicationDetailsReport;
import com.botts.impl.service.oscar.reports.types.OperatorAssessmentReport;
import com.botts.impl.system.lane.AdjudicationControl;
import com.botts.impl.system.lane.AdjudicationControl.AdjudicationAuditEvent;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.api.service.bucket.IBucketService;
import com.botts.api.service.bucket.IBucketStore;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.command.CommandData;
import org.sensorhub.api.command.CommandResult;
import org.sensorhub.api.command.CommandStatus;
import org.sensorhub.api.command.CommandStreamInfo;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.data.DataStreamInfo;
import org.sensorhub.api.data.ObsData;
import org.sensorhub.api.feature.FeatureId;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabase;
import org.sensorhub.impl.datastore.h2.MVObsSystemDatabaseConfig;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.system.wrapper.SystemWrapper;
import org.sensorhub.impl.utils.rad.model.Adjudication;
import org.sensorhub.impl.utils.rad.model.Adjudication.ProvenanceMetadata;
import org.sensorhub.impl.utils.rad.model.Adjudication.SecondaryInspectionStatus;
import org.sensorhub.impl.utils.rad.model.Adjudication.SubmissionMode;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;
import org.slf4j.LoggerFactory;
import org.vast.data.TextEncodingImpl;
import org.vast.sensorML.SMLHelper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class OperatorAssessmentManagerTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void tracksMultiActorReAdjudicationOverturnsAndInitialOnlyLatencyWithoutSupervisorDistortion() throws Exception {
        Instant base = Instant.parse("2026-12-02T10:00:00Z");
        Clock clock = Clock.fixed(base.plusSeconds(25_000), ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("multi-actor").toPath();

        ISensorHub hub = stubHub(Map.of(
                "op_alice", List.of("operator"),
                "sup_bob", List.of("admin")
        ));
        OperatorAssessmentManager mgr = new OperatorAssessmentManager(
                hub, siteConfig("site-alpha", "Port Alpha"), stateDir, clock,
                LoggerFactory.getLogger(OperatorAssessmentManagerTest.class));

        // 4 initial alarms by op_alice with fast response latency (10s each -> bin 1 [5-15s])
        for (int i = 1; i <= 4; i++) {
            Instant occEnd = base.plusSeconds(i * 120L);
            Instant adjTime = occEnd.plusSeconds(10L);
            mgr.recordLiveAdjudication(auditEvent(
                    "urn:osh:lane:l1", "Lane01", "occ-" + i, "op_alice",
                    adjTime, occEnd, true, null, true, false,
                    6, SecondaryInspectionStatus.REQUESTED,
                    Adjudication.appendProvenanceMetadata("Initial triage",
                            new ProvenanceMetadata(SubmissionMode.EVENT_DETAILS, null, null, 15.0))
            ));
        }

        // +6 hours later: sup_bob reviews occ-1 and revises disposition 6 -> 4 (overturning op_alice!)
        Instant occ1End = base.plusSeconds(120L);
        Instant supReview1 = occ1End.plusSeconds(6L * 3_600L);
        mgr.recordLiveAdjudication(auditEvent(
                "urn:osh:lane:l1", "Lane01", "occ-1", "sup_bob",
                supReview1, occ1End, false, 6, true, false,
                4, SecondaryInspectionStatus.COMPLETED,
                Adjudication.appendProvenanceMetadata("Secondary RIID confirmed NORM",
                        new ProvenanceMetadata(SubmissionMode.EVENT_DETAILS, null, null, 45.0))
        ));

        // +6 hours later: sup_bob confirms occ-2 with SAME code 6 (secondary completed, NOT a revision/overturn)
        Instant occ2End = base.plusSeconds(240L);
        mgr.recordLiveAdjudication(auditEvent(
                "urn:osh:lane:l1", "Lane01", "occ-2", "sup_bob",
                occ2End.plusSeconds(6L * 3_600L), occ2End, false, 6, true, false,
                6, SecondaryInspectionStatus.COMPLETED,
                Adjudication.appendProvenanceMetadata("Confirmed false alarm",
                        new ProvenanceMetadata(SubmissionMode.EVENT_DETAILS, null, null, 20.0))
        ));

        // op_alice also updates her own occ-3 (self-revision: totalActions=5, uniqueAlarmsTouched STILL 4, NOT overturned by later reviewer!)
        Instant occ3End = base.plusSeconds(360L);
        mgr.recordLiveAdjudication(auditEvent(
                "urn:osh:lane:l1", "Lane01", "occ-3", "op_alice",
                occ3End.plusSeconds(300L), occ3End, false, 6, true, false,
                7, SecondaryInspectionStatus.COMPLETED,
                Adjudication.appendProvenanceMetadata("Self-update after check",
                        new ProvenanceMetadata(SubmissionMode.EVENT_DETAILS, null, null, 15.0))
        ));

        AssessmentSnapshot snap = mgr.buildAssessmentSnapshot(
                base.minusSeconds(3600), base.plusSeconds(86_400), Set.of(), true);

        OperatorMetrics alice = findOperator(snap, "op_alice");
        assertNotNull(alice);
        assertEquals(AccountStatus.ACTIVE, alice.accountStatus());
        assertEquals(5L, alice.totalActions());
        assertEquals(4L, alice.uniqueAlarmsTouched());
        assertEquals(4L, alice.initialTriageCount());
        assertEquals(1L, alice.reAdjudicationCount());
        assertEquals(4L, alice.secondaryRequestedCount());
        assertEquals(1L, alice.secondaryCompletedCount());
        assertEquals(1L, alice.dispositionRevisionCount());
        assertEquals(1L, alice.overturnedByLaterReviewerCount());
        assertEquals(25.0, alice.overturnRatePct(), 0.01);
        // Latency MUST remain ~10s and NOT be distorted by +6h review or 300s self-update
        assertEquals(4L, alice.initialLatencySamples());
        assertEquals(Double.valueOf(10.0), alice.latencyMaxSec());
        assertTrue(alice.latencyP90Sec() <= 10.0);
        assertEquals(Double.valueOf(15.0), alice.avgDwellSec());

        OperatorMetrics bob = findOperator(snap, "sup_bob");
        assertNotNull(bob);
        assertEquals(2L, bob.totalActions());
        assertEquals(2L, bob.uniqueAlarmsTouched());
        assertEquals(0L, bob.initialTriageCount());
        assertEquals(2L, bob.reAdjudicationCount());
        assertEquals(2L, bob.secondaryCompletedCount());
        assertEquals(1L, bob.dispositionRevisionCount());
        assertEquals(0L, bob.overturnedByLaterReviewerCount());
        // Follow-up reviews NEVER populate initial latency histogram
        assertEquals(0L, bob.initialLatencySamples());
        assertNull(bob.latencyP50Sec());
        assertNull(bob.latencyP90Sec());
        assertNull(bob.latencyMaxSec());
        assertFalse(bob.attentionFlags().contains(AttentionFlag.HIGH_LATENCY.name()));
    }

    @Test
    public void flagsBulkUiNeutronClearanceAndOverlappingFaultWeatherContextFromSubsystemHealth() throws Exception {
        Instant now = Instant.parse("2026-12-03T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("bulk-fault-ctx").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent");

        SubsystemHealthManager healthMgr = new SubsystemHealthManager(
                null, siteConfig("site-beta", "Port Beta"), new SubsystemDiagnosticsConfig(), stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(OperatorAssessmentManagerTest.class)
        );
        // Seed an active DIAG-GAMMA-HIGH-REPEAT indicator on lane-07
        DiagnosticIndicator activeFault = new DiagnosticIndicator();
        activeFault.indicatorId = "ind-1";
        activeFault.dtcCode = "DIAG-GAMMA-HIGH-REPEAT";
        activeFault.targetUid = "urn:osh:lane:lane-07";
        activeFault.targetLabel = "Lane07";
        activeFault.state = IndicatorState.ACTIVE.name();
        activeFault.severity = "MAINTENANCE";
        healthMgr.getStore().saveIndicators(List.of(activeFault));

        OperatorAssessmentManager opMgr = healthMgr.getOperatorAssessmentManager();
        for (int i = 0; i < 6; i++) {
            boolean isNeutron = (i == 2); // 1 neutron alarm inside bulk batch!
            Instant occEnd = now.minusSeconds(600L - i * 10L);
            Instant adjTime = occEnd.plusSeconds(30L);
            opMgr.recordLiveAdjudication(auditEvent(
                    "urn:osh:lane:lane-07", "Lane07", "bulk-occ-" + i, "op_bulk",
                    adjTime, occEnd, true, null, true, isNeutron,
                    6, SecondaryInspectionStatus.NONE,
                    Adjudication.appendProvenanceMetadata("Clearing storm queue",
                            new ProvenanceMetadata(SubmissionMode.BULK_UI, "batch-storm-01", 6, 2.5))
            ));
        }

        AssessmentSnapshot snap = opMgr.buildAssessmentSnapshot(
                now.minusSeconds(3600), now.plusSeconds(3600), Set.of(), true);

        OperatorMetrics op = findOperator(snap, "op_bulk");
        assertNotNull(op);
        assertEquals(6L, op.totalActions());
        assertEquals(6L, op.bulkActionCount());
        assertEquals(1L, op.bulkBatchCount());
        assertEquals(100.0, op.bulkRatioPct(), 0.01);
        assertEquals(1L, op.neutronBulkCount());
        assertEquals(6L, op.faultOrWeatherContextBulkCount());
        assertTrue(op.attentionFlags().contains(AttentionFlag.HIGH_BULK_RATIO.name()));
        assertTrue(op.attentionFlags().contains(AttentionFlag.NEUTRON_BULK_CLEARANCE.name()));

        assertEquals(1, snap.recentBulkBatches().size());
        var batch = snap.recentBulkBatches().get(0).record();
        assertEquals("batch-storm-01", batch.batchId);
        assertEquals(6, batch.eventCount);
        assertEquals(Integer.valueOf(6), batch.declaredBatchSize);
        assertEquals(1, batch.neutronAlarmCount);
        assertTrue(batch.overlappingFaultOrWeatherContext);
        assertTrue(batch.overlappingContextCodes.contains("DIAG-GAMMA-HIGH-REPEAT"));
        assertEquals(Double.valueOf(2.5), batch.avgDwellSec());
    }

    @Test
    public void detectsLegacyRapidBurstNullDwellInactiveUsersBlankUsernamesAndNegativeSkewClamp() throws Exception {
        Instant now = Instant.parse("2026-12-04T09:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("legacy-edge-cases").toPath();

        // Only "op_active" exists in ISecurityManager -> "op_former" must be INACTIVE_HISTORICAL
        ISensorHub hub = stubHub(Map.of(
                "op_active", List.of("operator")
        ));
        OperatorAssessmentManager mgr = new OperatorAssessmentManager(
                hub, siteConfig("site-gamma", "Port Gamma"), stateDir, clock,
                LoggerFactory.getLogger(OperatorAssessmentManagerTest.class));

        // 1. Pre-v4.2.0 legacy operator ("op_former", deleted account) with 6 rapid clicks within 15s (same code 6), NO OSCAR_ADJ_META
        for (int i = 0; i < 6; i++) {
            Instant occEnd = now.minusSeconds(200L);
            Instant adjTime = now.minusSeconds(60L).plusSeconds(i * 3L);
            mgr.recordLiveAdjudication(auditEvent(
                    "urn:osh:lane:l1", "Lane01", "legacy-occ-" + i, "op_former",
                    adjTime, occEnd, true, null, true, false,
                    6, SecondaryInspectionStatus.NONE,
                    "Legacy plain comment without metadata"
            ));
        }

        // 2. Negative clock-skew adjudication (adjudicationTime < occupancyEndTime by 12s) -> clamped safely to 0.0s
        Instant futureOccEnd = now.minusSeconds(10L);
        Instant earlierAdjTime = futureOccEnd.minusSeconds(12L);
        mgr.recordLiveAdjudication(auditEvent(
                "urn:osh:lane:l1", "Lane01", "skew-occ-1", "op_active",
                earlierAdjTime, futureOccEnd, true, null, true, false,
                4, SecondaryInspectionStatus.NONE,
                Adjudication.appendProvenanceMetadata("Quick view",
                        new ProvenanceMetadata(SubmissionMode.QUICK_VIEW, null, null, null))
        ));

        // 3. Blank and "Unknown" usernames -> UNATTRIBUTED
        mgr.recordLiveAdjudication(auditEvent(
                "urn:osh:lane:l1", "Lane01", "blank-occ-1", "   ",
                now.minusSeconds(30L), now.minusSeconds(40L), true, null, true, false,
                7, SecondaryInspectionStatus.NONE, "No sender"));
        mgr.recordLiveAdjudication(auditEvent(
                "urn:osh:lane:l1", "Lane01", "blank-occ-2", "Unknown",
                now.minusSeconds(25L), now.minusSeconds(35L), true, null, true, false,
                7, SecondaryInspectionStatus.NONE, "Unknown sender"));

        // 4. Automated EML records (12 of code 9999) -> AUTOMATED, EML_AUTO, NEVER flagged for SINGLE_CODE_DOMINANCE
        for (int i = 0; i < 12; i++) {
            mgr.recordLiveAdjudication(auditEvent(
                    "urn:osh:lane:l1", "Lane01", "eml-occ-" + i, Adjudication.EML_AUTO_ADJUDICATOR_USERNAME,
                    now.minusSeconds(500L - i), now.minusSeconds(501L - i), true, null, true, false,
                    Adjudication.EML_NON_THREAT_CODE, SecondaryInspectionStatus.NONE,
                    "Automated EML release\n" + Adjudication.EML_METADATA_PREFIX + "{\"result\":\"RELEASE\",\"overallSourceType\":\"NORM\"}"
            ));
        }

        // Persist to .ndjson.gz + operator-bulk-batches.v1.json.gz and reload into a fresh manager instance!
        mgr.flushNow();
        Path monthShard = stateDir.resolve("subsystem-health/rollups/operators/2026-12.ndjson.gz");
        Path batchesFile = stateDir.resolve("subsystem-health/operator-bulk-batches.v1.json.gz");
        assertTrue("Monthly operator shard must exist on disk", Files.isRegularFile(monthShard));
        assertTrue("Bulk batches ring file must exist on disk", Files.isRegularFile(batchesFile));

        OperatorAssessmentManager reloaded = new OperatorAssessmentManager(
                hub, siteConfig("site-gamma", "Port Gamma"), stateDir, clock,
                LoggerFactory.getLogger(OperatorAssessmentManagerTest.class));

        AssessmentSnapshot snap = reloaded.buildAssessmentSnapshot(
                now.minusSeconds(3600), now.plusSeconds(3600), Set.of(), true);

        // Verify former/deleted user retention + rapid burst + N/A (null) dwell time
        OperatorMetrics former = findOperator(snap, "op_former");
        assertNotNull(former);
        assertEquals(AccountStatus.INACTIVE_HISTORICAL, former.accountStatus());
        assertEquals(6L, former.totalActions());
        assertEquals(Long.valueOf(6L), former.modeCounts().get(SubmissionMode.LEGACY_UNCLASSIFIED.name()));
        assertEquals(1L, former.rapidBurstClusterCount());
        assertEquals(6L, former.rapidBurstActionCount());
        assertTrue(former.attentionFlags().contains(AttentionFlag.RAPID_BURST_CLUSTER.name()));
        assertEquals(0L, former.observedDwellSamples());
        assertNull("Missing dwellSec MUST stay null, never 0.0", former.avgDwellSec());

        // Verify negative clock-skew clamped to 0.0 (bin 0 "<5s", max = 0.0)
        OperatorMetrics active = findOperator(snap, "op_active");
        assertNotNull(active);
        assertEquals(AccountStatus.ACTIVE, active.accountStatus());
        assertEquals(1L, active.initialLatencySamples());
        assertEquals(Double.valueOf(0.0), active.latencyMaxSec());
        assertEquals(Double.valueOf(0.0), active.latencyP50Sec());
        assertEquals(1L, active.initialLatencyBins()[0]);
        assertNull(active.avgDwellSec());

        // Verify blank/Unknown grouped as UNATTRIBUTED
        OperatorMetrics unattr = findOperator(snap, OperatorAssessmentModels.UNATTRIBUTED_USERNAME);
        assertNotNull(unattr);
        assertEquals(AccountStatus.UNATTRIBUTED, unattr.accountStatus());
        assertEquals(2L, unattr.totalActions());

        // Verify EML classified as AUTOMATED + EML_AUTO with zero attention flags
        OperatorMetrics eml = findOperator(snap, "EML");
        assertNotNull(eml);
        assertEquals(AccountStatus.AUTOMATED, eml.accountStatus());
        assertEquals(Long.valueOf(12L), eml.modeCounts().get(SubmissionMode.EML_AUTO.name()));
        assertTrue("Automated actors must never be flagged", eml.attentionFlags().isEmpty());

        // Verify OperatorAssessmentReport generates all 4 formats (PDF, CSV, JSON, 3-sheet XLSX) with zero DB!
        assertEquals(ReportCmdType.OPERATOR_ASSESSMENT, ReportCmdType.OPERATOR_ASSESSMENT_PDF.baseType());
        assertEquals(ReportFormat.CSV, ReportCmdType.OPERATOR_ASSESSMENT_CSV.defaultFormat());
        assertEquals(ReportFormat.JSON, ReportCmdType.OPERATOR_ASSESSMENT_JSON.defaultFormat());
        assertEquals(ReportFormat.XLSX, ReportCmdType.OPERATOR_ASSESSMENT_XLSX.defaultFormat());
        assertTrue(ReportCmdType.OPERATOR_ASSESSMENT_XLSX.isOperatorAssessment());

        Instant winStart = now.minusSeconds(3600);
        Instant winEnd = now.plusSeconds(3600);

        // 1. Landscape Vector PDF
        ByteArrayOutputStream pdfOut = new ByteArrayOutputStream();
        new OperatorAssessmentReport(pdfOut, winStart, winEnd, null, ReportFormat.PDF, null, reloaded).generate();
        byte[] pdfBytes = pdfOut.toByteArray();
        assertTrue(pdfBytes.length > 2_000);
        try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
            assertEquals("Operator Assessment PDF must be Landscape (792 pt wide)",
                    792f, doc.getPage(0).getMediaBox().getWidth(), 0.5f);
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.contains("Operator Assessment Report"));
            assertTrue(text.contains("op_former"));
            assertTrue(text.contains("INACTIVE_HISTORICAL"));
            assertTrue(text.contains("N/A"));
            assertTrue(text.contains("RAPID_BURST_CLUSTER"));
        }

        // 2. RFC-4180 CSV with N/A dwell and formula neutralization
        ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
        new OperatorAssessmentReport(csvOut, winStart, winEnd, null, ReportFormat.CSV, null, reloaded).generate();
        String csv = csvOut.toString(StandardCharsets.UTF_8);
        assertTrue(csv.contains("OPERATOR,op_former,INACTIVE_HISTORICAL"));
        assertTrue(csv.contains(",N/A,"));
        assertTrue(csv.contains("BULK_BATCH,burst-op_former-"));

        // 3. JSON schemaVersion=1
        ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
        new OperatorAssessmentReport(jsonOut, winStart, winEnd, null, ReportFormat.JSON, null, reloaded).generate();
        JsonObject root = JsonParser.parseString(jsonOut.toString(StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("OPERATOR_ASSESSMENT", root.get("reportType").getAsString());
        assertEquals(1, root.get("schemaVersion").getAsInt());
        assertEquals("Port Gamma", root.get("siteName").getAsString());
        assertTrue(root.has("backfill"));
        assertTrue(root.has("summary"));
        JsonArray ops = root.getAsJsonArray("operators");
        assertEquals(4, ops.size());
        assertTrue(root.getAsJsonArray("recentBulkBatches").size() >= 1);

        // 4. 3-sheet OpenXML XLSX (Summary, Operators, Bulk Batches)
        ByteArrayOutputStream xlsxOut = new ByteArrayOutputStream();
        new OperatorAssessmentReport(xlsxOut, winStart, winEnd, null, ReportFormat.XLSX, null, reloaded).generate();
        Map<String, String> xlsxParts = new HashMap<>();
        int sheetCount = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(xlsxOut.toByteArray()), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String content = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                xlsxParts.put(entry.getName(), content);
                if (entry.getName().startsWith("xl/worksheets/sheet")) {
                    sheetCount++;
                }
            }
        }
        assertEquals("XLSX must have exactly 3 sheets (Summary, Operators, Bulk Batches)", 3, sheetCount);
        String workbookXml = xlsxParts.get("xl/workbook.xml");
        assertNotNull(workbookXml);
        assertTrue(workbookXml.contains("name=\"Summary\""));
        assertTrue(workbookXml.contains("name=\"Operators\""));
        assertTrue(workbookXml.contains("name=\"Bulk Batches\""));
        assertTrue(xlsxParts.get("xl/worksheets/sheet2.xml").contains("op_former"));
        assertTrue(xlsxParts.get("xl/worksheets/sheet3.xml").contains("burst-op_former-"));
    }

    @Test
    public void feedbackFormatterStripsProvenanceSentinelWhilePreservingEmlMetadata() {
        String combined = "Verified ceramic NORM\n"
                + Adjudication.EML_METADATA_PREFIX
                + "{\"result\":\"RELEASE\",\"overallSourceType\":\"NORM\",\"probabilityNORM\":0.92}\n"
                + Adjudication.ADJ_METADATA_PREFIX
                + "{\"mode\":\"BULK_UI\",\"batchId\":\"b-7\",\"batchSize\":5,\"dwellSec\":4.1}";

        String formatted = TableGenerator.formatAdjudicationFeedback(combined);
        assertTrue(formatted.contains("Verified ceramic NORM"));
        assertTrue(formatted.contains("Source: NORM"));
        assertFalse("OSCAR_ADJ_META sentinel must never leak into rendered feedback",
                formatted.contains(Adjudication.ADJ_METADATA_PREFIX));
        assertFalse(formatted.contains("batch-7"));
    }

    @Test
    public void flagsHighLatencySingleCodeDominanceAndSupportsExactLaneFiltering() throws Exception {
        Instant now = Instant.parse("2026-12-04T14:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("flags-lane-filter").toPath();

        OperatorAssessmentManager mgr = new OperatorAssessmentManager(
                null, siteConfig("site-delta", "Port Delta"), stateDir, clock,
                LoggerFactory.getLogger(OperatorAssessmentManagerTest.class));

        // 10 actions on lane-A by op_slow_rubberstamp, all Code 6, 20-minute initial latency (1200s -> bin 5 [15-60m])
        for (int i = 0; i < 10; i++) {
            Instant occEnd = now.minusSeconds(3_600L - i * 60L);
            Instant adjTime = occEnd.plusSeconds(1_200L);
            mgr.recordLiveAdjudication(auditEvent(
                    "urn:osh:lane:A", "LaneA", "occ-a-" + i, "op_slow_rubberstamp",
                    adjTime, occEnd, true, null, true, false,
                    6, SecondaryInspectionStatus.NONE,
                    Adjudication.appendProvenanceMetadata("Cleared",
                            new ProvenanceMetadata(SubmissionMode.QUICK_VIEW, null, null, 2.0))
            ));
        }

        // 2 fast actions on lane-B by op_fast (Code 4 and Code 7, 8s latency)
        mgr.recordLiveAdjudication(auditEvent(
                "urn:osh:lane:B", "LaneB", "occ-b-1", "op_fast",
                now.minusSeconds(100), now.minusSeconds(108), true, null, true, false,
                4, SecondaryInspectionStatus.NONE,
                Adjudication.appendProvenanceMetadata("NORM",
                        new ProvenanceMetadata(SubmissionMode.EVENT_DETAILS, null, null, 22.0))
        ));
        mgr.recordLiveAdjudication(auditEvent(
                "urn:osh:lane:B", "LaneB", "occ-b-2", "op_fast",
                now.minusSeconds(60), now.minusSeconds(68), true, null, true, false,
                7, SecondaryInspectionStatus.NONE,
                Adjudication.appendProvenanceMetadata("BG only",
                        new ProvenanceMetadata(SubmissionMode.EVENT_DETAILS, null, null, 18.0))
        ));

        AssessmentSnapshot allSnap = mgr.buildAssessmentSnapshot(
                now.minusSeconds(7_200), now.plusSeconds(60), Set.of(), true);
        OperatorMetrics slow = findOperator(allSnap, "op_slow_rubberstamp");
        assertNotNull(slow);
        assertEquals(Integer.valueOf(6), slow.dominantCode());
        assertEquals(100.0, slow.dominantCodeSharePct(), 0.01);
        assertTrue(slow.attentionFlags().contains(AttentionFlag.SINGLE_CODE_DOMINANCE.name()));
        assertTrue(slow.attentionFlags().contains(AttentionFlag.HIGH_LATENCY.name()));
        assertTrue(slow.latencyP90Sec() >= 900.0);

        // Lane-B filter excludes op_slow_rubberstamp completely and yields exact Lane-B latency/dwell
        AssessmentSnapshot laneBSnap = mgr.buildAssessmentSnapshot(
                now.minusSeconds(7_200), now.plusSeconds(60), Set.of("urn:osh:lane:B"), true);
        assertEquals(1, laneBSnap.operators().size());
        OperatorMetrics fast = findOperator(laneBSnap, "op_fast");
        assertNotNull(fast);
        assertEquals(2L, fast.totalActions());
        assertEquals(Double.valueOf(20.0), fast.avgDwellSec());
        assertEquals(Double.valueOf(8.0), fast.latencyMaxSec());
        assertTrue(fast.attentionFlags().isEmpty());
    }

    @Test
    public void chronologicalBackfillReconcilesHistoryAndAdjudicationDetailsReportStripsSentinel() throws Exception {
        SensorHub realHub = new SensorHub();
        realHub.start();
        Path dbFile = tempFolder.newFile("backfill-history.dat").toPath();
        MVObsSystemDatabase db = new MVObsSystemDatabase();
        try {
            MVObsSystemDatabaseConfig dbCfg = new MVObsSystemDatabaseConfig();
            dbCfg.databaseNum = 33;
            dbCfg.storagePath = dbFile.toString();
            db.setParentHub(realHub);
            db.init(dbCfg);
            db.start();

            String laneUid = "urn:osh:system:lane-hist-1";
            var sml = new SMLHelper();
            var sysDesc = sml.createPhysicalSystem().uniqueID(laneUid).name("LaneHist").build();
            BigId sysId = db.getSystemDescStore().add(new SystemWrapper(sysDesc)).getInternalID();

            @SuppressWarnings({"rawtypes", "unchecked"})
            DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
            BigId dsId = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                    .withSystem(new FeatureId(sysId, laneUid))
                    .withName("occupancy")
                    .withRecordDescription(occStruct)
                    .withRecordEncoding(new TextEncodingImpl())
                    .build()).getInternalID();

            LaneSystem lane = new LaneSystem() {
                @Override public String getUniqueIdentifier() { return laneUid; }
                @Override public String getName() { return "LaneHist"; }
            };
            lane.setParentHub(realHub);
            AdjudicationControl ctrl = new AdjudicationControl(lane) {};

            BigId cmdStreamId = db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                    .withSystem(new FeatureId(sysId, laneUid))
                    .withName(AdjudicationControl.NAME)
                    .withRecordDescription(ctrl.getCommandDescription())
                    .withRecordEncoding(new TextEncodingImpl())
                    .withResultDescription(ctrl.getResultDescription())
                    .withResultEncoding(new TextEncodingImpl())
                    .build()).getInternalID();

            Instant tOccEnd = Instant.parse("2026-11-15T10:00:00Z");
            Occupancy occ = new Occupancy.Builder()
                    .samplingTime(tOccEnd.getEpochSecond() - 5.0)
                    .occupancyCount(1)
                    .startTime(tOccEnd.getEpochSecond() - 5.0)
                    .endTime(tOccEnd.getEpochSecond())
                    .gammaAlarm(true)
                    .neutronAlarm(true)
                    .build();
            BigId obsKey = db.getObservationStore().add(new ObsData.Builder()
                    .withDataStream(dsId)
                    .withPhenomenonTime(tOccEnd.minusSeconds(5))
                    .withResult(Occupancy.fromOccupancy(occ))
                    .build());
            String encObsId = realHub.getIdEncoders().getObsIdEncoder().encodeID(obsKey);

            // Seed two historical completed adjudication statuses: initial by op_hist (BULK_UI), revised +2h by sup_hist
            String fb1 = Adjudication.appendProvenanceMetadata("Bulk false alarm",
                    new ProvenanceMetadata(SubmissionMode.BULK_UI, "hist-batch-1", 5, 3.2));
            String fb2 = "Supervisor confirmed NORM\n"
                    + Adjudication.EML_METADATA_PREFIX + "{\"result\":\"RELEASE\",\"overallSourceType\":\"NORM\"}\n"
                    + Adjudication.ADJ_METADATA_PREFIX + "{\"mode\":\"EVENT_DETAILS\",\"dwellSec\":40.0}";

            addHistoricalCompletedStatus(db, ctrl, cmdStreamId, 1L, "op_hist", tOccEnd.plusSeconds(12),
                    6, SecondaryInspectionStatus.REQUESTED, fb1, encObsId, "TRK-H1");
            addHistoricalCompletedStatus(db, ctrl, cmdStreamId, 2L, "sup_hist", tOccEnd.plusSeconds(7_200),
                    4, SecondaryInspectionStatus.COMPLETED, fb2, encObsId, "TRK-H1");

            Path stateDir = tempFolder.newFolder("backfill-state").toPath();
            Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
            OperatorAssessmentManager mgr = new OperatorAssessmentManager(
                    realHub, siteConfig("hist-site", "History Site"), stateDir, clock,
                    LoggerFactory.getLogger(OperatorAssessmentManagerTest.class));

            var bfStatus = mgr.runBackfillSynchronously(false);
            assertEquals(BackfillState.COMPLETED.name(), bfStatus.state);
            assertEquals(2L, bfStatus.processedRecords);

            AssessmentSnapshot snap = mgr.buildAssessmentSnapshot(
                    Instant.parse("2026-11-01T00:00:00Z"), Instant.parse("2026-11-30T23:59:59Z"), Set.of(), true);
            OperatorMetrics opHist = findOperator(snap, "op_hist");
            OperatorMetrics supHist = findOperator(snap, "sup_hist");
            assertNotNull(opHist);
            assertNotNull(supHist);
            assertEquals(1L, opHist.initialTriageCount());
            assertEquals(1L, opHist.bulkActionCount());
            assertEquals(1L, opHist.neutronBulkCount());
            assertEquals(1L, opHist.overturnedByLaterReviewerCount());
            assertEquals(100.0, opHist.overturnRatePct(), 0.01);
            assertEquals(Double.valueOf(12.0), opHist.latencyMaxSec());
            assertEquals(Double.valueOf(3.2), opHist.avgDwellSec());

            assertEquals(0L, supHist.initialTriageCount());
            assertEquals(1L, supHist.reAdjudicationCount());
            assertEquals(1L, supHist.dispositionRevisionCount());
            assertNull("Supervisor follow-up must not distort initial latency", supHist.latencyMaxSec());

            // Verify AdjudicationDetailsReport strips OSCAR_ADJ_META and surfaces Submission Mode & Bulk Batch across formats
            OSCARServiceModule stubMod = new OSCARServiceModule() {
                @Override public ISensorHub getParentHub() { return realHub; }
                @Override public OSCARServiceConfig getConfiguration() { return siteConfig("hist-site", "History Site"); }
            };
            Instant winStart = Instant.parse("2026-11-15T00:00:00Z");
            Instant winEnd = Instant.parse("2026-11-16T00:00:00Z");

            ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
            new AdjudicationDetailsReport(csvOut, winStart, winEnd, laneUid, ReportFormat.CSV, stubMod).generate();
            String csv = csvOut.toString(StandardCharsets.UTF_8);
            assertTrue(csv.contains("Submission Mode,Bulk Batch"));
            assertTrue(csv.contains("BULK_UI,hist-batch-1 (5)"));
            assertTrue(csv.contains("EVENT_DETAILS"));
            assertFalse("Raw OSCAR_ADJ_META must never appear in CSV", csv.contains(Adjudication.ADJ_METADATA_PREFIX));

            ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
            new AdjudicationDetailsReport(jsonOut, winStart, winEnd, laneUid, ReportFormat.JSON, stubMod).generate();
            String jsonStr = jsonOut.toString(StandardCharsets.UTF_8);
            assertFalse("Raw OSCAR_ADJ_META must never appear in JSON", jsonStr.contains(Adjudication.ADJ_METADATA_PREFIX));
            JsonObject jsonRoot = JsonParser.parseString(jsonStr).getAsJsonObject();
            JsonArray recs = jsonRoot.getAsJsonArray("records");
            assertEquals(2, recs.size());
            assertEquals("BULK_UI", recs.get(0).getAsJsonObject().get("submissionMode").getAsString());
            assertEquals("hist-batch-1", recs.get(0).getAsJsonObject().get("bulkBatchId").getAsString());
            assertEquals("NORM", recs.get(1).getAsJsonObject().getAsJsonObject("eml").get("sourceType").getAsString());

            ByteArrayOutputStream pdfOut = new ByteArrayOutputStream();
            new AdjudicationDetailsReport(pdfOut, winStart, winEnd, laneUid, ReportFormat.PDF, stubMod).generate();
            try (PDDocument doc = Loader.loadPDF(pdfOut.toByteArray())) {
                String pdfText = new PDFTextStripper().getText(doc);
                assertFalse("Raw OSCAR_ADJ_META must never appear in PDF", pdfText.contains(Adjudication.ADJ_METADATA_PREFIX));
                assertTrue(pdfText.contains("BULK_UI"));
                assertTrue(pdfText.contains("hist-batch-1"));
                assertTrue(pdfText.contains("Source: NORM"));
            }
        } finally {
            db.stop();
            realHub.stop();
        }
    }

    @Test
    public void requestReportControlEnforcesAdminRoleForOperatorAssessmentReport() throws Exception {
        Path stateDir = tempFolder.newFolder("report-rbac").toPath();
        Clock clock = Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC);
        ISensorHub hub = stubHub(Map.of(
                "admin", List.of("admin"),
                "operator", List.of("operator"),
                "viewer", List.of("viewer"),
                "svc-fed-hq", List.of("admin")
        ));
        OperatorAssessmentManager opMgr = new OperatorAssessmentManager(
                hub, siteConfig("rbac-site", "RBAC Site"), stateDir, clock,
                LoggerFactory.getLogger(OperatorAssessmentManagerTest.class));

        Map<String, ByteArrayOutputStream> storedReports = new HashMap<>();
        IBucketStore bucketStore = (IBucketStore) Proxy.newProxyInstance(
                IBucketStore.class.getClassLoader(),
                new Class<?>[]{IBucketStore.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "bucketExists" -> true;
                    case "getWritableResourceURI" -> null;
                    case "putObject" -> {
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        storedReports.put((String) args[1], baos);
                        yield baos;
                    }
                    case "getRelativeResourceURI" -> args[0] + "/" + args[1];
                    default -> null;
                });
        IBucketService bucketService = (IBucketService) Proxy.newProxyInstance(
                IBucketService.class.getClassLoader(),
                new Class<?>[]{IBucketService.class},
                (proxy, method, args) -> "getBucketStore".equals(method.getName()) ? bucketStore : null);

        OSCARSystem oscarSystem = new OSCARSystem("rbac-site", "RBAC Site") {};
        OSCARServiceModule module = new OSCARServiceModule() {
            @Override public ISensorHub getParentHub() { return hub; }
            @Override public IBucketService getBucketService() { return bucketService; }
            @Override public OSCARSystem getOSCARSystem() { return oscarSystem; }
            @Override public OperatorAssessmentManager getOperatorAssessmentManager() { return opMgr; }
            @Override public org.slf4j.Logger getLogger() {
                return LoggerFactory.getLogger(OperatorAssessmentManagerTest.class);
            }
        };

        RequestReportControl control = new RequestReportControl(oscarSystem, module);
        try {
            DataBlock params = control.getCommandDescription().createDataBlock();
            params.setStringValue(0, ReportCmdType.OPERATOR_ASSESSMENT_JSON.name());
            params.setTimeStamp(1, Instant.parse("2026-12-01T00:00:00Z"));
            params.setTimeStamp(2, Instant.parse("2026-12-03T12:00:00Z"));
            params.setStringValue(3, "NONE");
            params.setStringValue(4, EventReportType.NONE.name());

            // Non-admin and federation tokens must be rejected
            for (String deniedUser : List.of("operator", "viewer", "svc-fed-hq")) {
                ICommandStatus res = control.submitCommand(new CommandData.Builder()
                        .withId(BigId.fromLong(1, 1))
                        .withCommandStream(BigId.fromLong(1, 1))
                        .withSender(deniedUser)
                        .withParams(params)
                        .build()).get();
                assertEquals("Expected FAILED for " + deniedUser,
                        ICommandStatus.CommandStatusCode.FAILED, res.getStatusCode());
            }

            // Local admin must succeed and generate the report
            ICommandStatus adminRes = control.submitCommand(new CommandData.Builder()
                    .withId(BigId.fromLong(1, 2))
                    .withCommandStream(BigId.fromLong(1, 1))
                    .withSender("admin")
                    .withParams(params)
                    .build()).get();
            assertEquals(ICommandStatus.CommandStatusCode.ACCEPTED, adminRes.getStatusCode());
            assertEquals(1, storedReports.size());
        } finally {
            control.requestStop();
            control.awaitStop(5, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    @Test
    public void incrementalBackfillNeverExceedsTotalMonthsDiscoveredAcrossRepeatedRuns() throws Exception {
        SensorHub realHub = new SensorHub();
        realHub.start();
        Path dbFile = tempFolder.newFile("incremental-backfill.dat").toPath();
        MVObsSystemDatabase db = new MVObsSystemDatabase();
        try {
            MVObsSystemDatabaseConfig dbCfg = new MVObsSystemDatabaseConfig();
            dbCfg.databaseNum = 34;
            dbCfg.storagePath = dbFile.toString();
            db.setParentHub(realHub);
            db.init(dbCfg);
            db.start();

            Path stateDir = tempFolder.newFolder("incremental-backfill-state").toPath();
            Clock clock = Clock.fixed(Instant.parse("2026-12-15T12:00:00Z"), ZoneOffset.UTC);

            // Empty database with no adjudication streams resets processedMonths to 0 alongside totalMonthsDiscovered=0
            OperatorAssessmentManager emptyMgr = new OperatorAssessmentManager(
                    realHub, siteConfig("inc-site", "Incremental Site"), stateDir, clock,
                    LoggerFactory.getLogger(OperatorAssessmentManagerTest.class));
            var emptyStatus = emptyMgr.runBackfillSynchronously(false);
            assertEquals(BackfillState.COMPLETED.name(), emptyStatus.state);
            assertEquals(0, emptyStatus.totalMonthsDiscovered);
            assertEquals(0, emptyStatus.processedMonths);

            String laneUid = "urn:osh:system:lane-inc-1";
            var sml = new SMLHelper();
            var sysDesc = sml.createPhysicalSystem().uniqueID(laneUid).name("LaneInc").build();
            BigId sysId = db.getSystemDescStore().add(new SystemWrapper(sysDesc)).getInternalID();

            @SuppressWarnings({"rawtypes", "unchecked"})
            DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
            BigId dsId = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                    .withSystem(new FeatureId(sysId, laneUid))
                    .withName("occupancy")
                    .withRecordDescription(occStruct)
                    .withRecordEncoding(new TextEncodingImpl())
                    .build()).getInternalID();

            LaneSystem lane = new LaneSystem() {
                @Override public String getUniqueIdentifier() { return laneUid; }
                @Override public String getName() { return "LaneInc"; }
            };
            lane.setParentHub(realHub);
            AdjudicationControl ctrl = new AdjudicationControl(lane) {};

            BigId cmdStreamId = db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                    .withSystem(new FeatureId(sysId, laneUid))
                    .withName(AdjudicationControl.NAME)
                    .withRecordDescription(ctrl.getCommandDescription())
                    .withRecordEncoding(new TextEncodingImpl())
                    .withResultDescription(ctrl.getResultDescription())
                    .withResultEncoding(new TextEncodingImpl())
                    .build()).getInternalID();

            // Seed multi-month history: 3 closed prior months (Sep, Oct, Nov 2026) + open current month (Dec 2026)
            List<Instant> eventTimes = List.of(
                    Instant.parse("2026-09-10T10:00:00Z"),
                    Instant.parse("2026-10-12T10:00:00Z"),
                    Instant.parse("2026-11-15T10:00:00Z"),
                    Instant.parse("2026-12-10T10:00:00Z")
            );
            long idSeq = 1L;
            for (Instant tOccEnd : eventTimes) {
                Occupancy occ = new Occupancy.Builder()
                        .samplingTime(tOccEnd.getEpochSecond() - 5.0)
                        .occupancyCount((int) idSeq)
                        .startTime(tOccEnd.getEpochSecond() - 5.0)
                        .endTime(tOccEnd.getEpochSecond())
                        .gammaAlarm(true)
                        .neutronAlarm(false)
                        .build();
                BigId obsKey = db.getObservationStore().add(new ObsData.Builder()
                        .withDataStream(dsId)
                        .withPhenomenonTime(tOccEnd.minusSeconds(5))
                        .withResult(Occupancy.fromOccupancy(occ))
                        .build());
                String encObsId = realHub.getIdEncoders().getObsIdEncoder().encodeID(obsKey);
                addHistoricalCompletedStatus(db, ctrl, cmdStreamId, idSeq++, "op_inc", tOccEnd.plusSeconds(15),
                        6, SecondaryInspectionStatus.NONE, "Routine clearance", encObsId, "INC-TRK-" + idSeq);
            }

            OperatorAssessmentManager mgr = new OperatorAssessmentManager(
                    realHub, siteConfig("inc-site", "Incremental Site"), stateDir, clock,
                    LoggerFactory.getLogger(OperatorAssessmentManagerTest.class));

            // Run 1 (initial incremental backfill): 4 months discovered, 4 processed (3 closed + 1 current)
            var run1 = mgr.runBackfillSynchronously(false);
            assertEquals(BackfillState.COMPLETED.name(), run1.state);
            assertEquals(4, run1.totalMonthsDiscovered);
            assertTrue("processedMonths must never exceed totalMonthsDiscovered after run 1",
                    run1.processedMonths <= run1.totalMonthsDiscovered);
            assertEquals(4, run1.processedMonths);

            // Run 2 (subsequent incremental backfill): skips 3 closed months, re-processes current month;
            // processedMonths must remain 4 == totalMonthsDiscovered (never drift to 5/4)
            var run2 = mgr.runBackfillSynchronously(false);
            assertEquals(BackfillState.COMPLETED.name(), run2.state);
            assertEquals(4, run2.totalMonthsDiscovered);
            assertTrue("processedMonths must never exceed totalMonthsDiscovered after run 2",
                    run2.processedMonths <= run2.totalMonthsDiscovered);
            assertEquals(4, run2.processedMonths);

            // Run 3 after reloading persisted backfill state from disk (restart simulation)
            OperatorAssessmentManager reloaded = new OperatorAssessmentManager(
                    realHub, siteConfig("inc-site", "Incremental Site"), stateDir, clock,
                    LoggerFactory.getLogger(OperatorAssessmentManagerTest.class));
            var run3 = reloaded.runBackfillSynchronously(false);
            assertEquals(BackfillState.COMPLETED.name(), run3.state);
            assertEquals(4, run3.totalMonthsDiscovered);
            assertTrue("processedMonths must never exceed totalMonthsDiscovered after restart run 3",
                    run3.processedMonths <= run3.totalMonthsDiscovered);
            assertEquals(4, run3.processedMonths);
        } finally {
            db.stop();
            realHub.stop();
        }
    }

    @Test
    public void dailyBackfillBatchLoadsOccupanciesViaSelectEntriesWithIdenticalRollupsAndFallback() throws Exception {
        SensorHub realHub = new SensorHub();
        realHub.start();
        Path dbFile = tempFolder.newFile("batch-backfill.dat").toPath();
        MVObsSystemDatabase db = new MVObsSystemDatabase();
        try {
            MVObsSystemDatabaseConfig dbCfg = new MVObsSystemDatabaseConfig();
            dbCfg.databaseNum = 35;
            dbCfg.storagePath = dbFile.toString();
            db.setParentHub(realHub);
            db.init(dbCfg);
            db.start();

            String laneUid = "urn:osh:system:lane-batch-1";
            var sml = new SMLHelper();
            var sysDesc = sml.createPhysicalSystem().uniqueID(laneUid).name("LaneBatch").build();
            BigId sysId = db.getSystemDescStore().add(new SystemWrapper(sysDesc)).getInternalID();

            @SuppressWarnings({"rawtypes", "unchecked"})
            DataComponent occStruct = new OccupancyOutput(new SensorSystem()).getRecordDescription();
            BigId occDsId = db.getObservationStore().getDataStreams().add(new DataStreamInfo.Builder()
                    .withSystem(new FeatureId(sysId, laneUid))
                    .withName("occupancy")
                    .withRecordDescription(occStruct)
                    .withRecordEncoding(new TextEncodingImpl())
                    .build()).getInternalID();

            LaneSystem lane = new LaneSystem() {
                @Override public String getUniqueIdentifier() { return laneUid; }
                @Override public String getName() { return "LaneBatch"; }
            };
            lane.setParentHub(realHub);
            AdjudicationControl ctrl = new AdjudicationControl(lane) {};

            BigId cmdStreamId = db.getCommandStore().getCommandStreams().add(new CommandStreamInfo.Builder()
                    .withSystem(new FeatureId(sysId, laneUid))
                    .withName(AdjudicationControl.NAME)
                    .withRecordDescription(ctrl.getCommandDescription())
                    .withRecordEncoding(new TextEncodingImpl())
                    .withResultDescription(ctrl.getResultDescription())
                    .withResultEncoding(new TextEncodingImpl())
                    .build()).getInternalID();

            // Seed 10 unique occupancies on the same UTC day (2026-11-18): 3 with neutron alarms + 7 gamma-only,
            // plus 12 adjudications referencing them (10 initial by op_batch + 2 supervisor revisions by sup_batch)
            Instant dayBase = Instant.parse("2026-11-18T08:00:00Z");
            java.util.List<String> encodedOccIds = new java.util.ArrayList<>();
            long seq = 1L;
            for (int i = 0; i < 10; i++) {
                Instant tOccEnd = dayBase.plusSeconds(i * 600L);
                boolean neutron = (i == 1 || i == 4 || i == 7);
                Occupancy occ = new Occupancy.Builder()
                        .samplingTime(tOccEnd.getEpochSecond() - 5.0)
                        .occupancyCount(i + 1)
                        .startTime(tOccEnd.getEpochSecond() - 5.0)
                        .endTime(tOccEnd.getEpochSecond())
                        .gammaAlarm(true)
                        .neutronAlarm(neutron)
                        .build();
                BigId obsKey = db.getObservationStore().add(new ObsData.Builder()
                        .withDataStream(occDsId)
                        .withPhenomenonTime(tOccEnd.minusSeconds(5))
                        .withResult(Occupancy.fromOccupancy(occ))
                        .build());
                String encObsId = realHub.getIdEncoders().getObsIdEncoder().encodeID(obsKey);
                encodedOccIds.add(encObsId);

                String fb = (i < 5)
                        ? Adjudication.appendProvenanceMetadata("Bulk clearance #" + i,
                                new ProvenanceMetadata(SubmissionMode.BULK_UI, "batch-day-1", 5, 4.0))
                        : Adjudication.appendProvenanceMetadata("Single triage #" + i,
                                new ProvenanceMetadata(SubmissionMode.EVENT_DETAILS, null, null, 18.0));
                addHistoricalCompletedStatus(db, ctrl, cmdStreamId, seq++, "op_batch",
                        tOccEnd.plusSeconds(10L + i * 2L), 6, SecondaryInspectionStatus.NONE, fb, encObsId, "BCH-" + i);
            }
            // Add 2 follow-up revisions on already-referenced occupancies (12 total adjudications, 10 unique occupancies)
            addHistoricalCompletedStatus(db, ctrl, cmdStreamId, seq++, "sup_batch",
                    dayBase.plusSeconds(10_800L), 4, SecondaryInspectionStatus.COMPLETED,
                    "Supervisor revision 1", encodedOccIds.get(0), "BCH-0");
            addHistoricalCompletedStatus(db, ctrl, cmdStreamId, seq++, "sup_batch",
                    dayBase.plusSeconds(11_400L), 4, SecondaryInspectionStatus.COMPLETED,
                    "Supervisor revision 2", encodedOccIds.get(1), "BCH-1");

            Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);

            // 1. Batched selectEntries path: verify 0 obsStore.get(...) calls, 0 repeated dsStore.get(...) calls,
            //    and exactly 1 batched selectEntries call carrying all 10 unique occupancy IDs + occupancy DataStream ID!
            java.util.concurrent.atomic.AtomicInteger batchGetCalls = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger batchDsGetCalls = new java.util.concurrent.atomic.AtomicInteger();
            java.util.List<org.sensorhub.api.datastore.obs.ObsFilter> batchSelectFilters = new java.util.ArrayList<>();
            ISensorHub batchHub = wrapHubWithInstrumentedObsStore(
                    realHub, db, batchGetCalls, batchDsGetCalls, batchSelectFilters, false);

            Path batchStateDir = tempFolder.newFolder("batch-backfill-state").toPath();
            OperatorAssessmentManager batchMgr = new OperatorAssessmentManager(
                    batchHub, siteConfig("batch-site", "Batch Site"), batchStateDir, clock,
                    LoggerFactory.getLogger(OperatorAssessmentManagerTest.class));
            var batchStatus = batchMgr.runBackfillSynchronously(false);
            assertEquals(BackfillState.COMPLETED.name(), batchStatus.state);
            assertEquals(12L, batchStatus.processedRecords);

            assertEquals("Batch backfill must NOT call obsStore.get() when selectEntries succeeds",
                    0, batchGetCalls.get());
            assertEquals("Batch backfill must reuse cached DataComponent structures without per-record dsStore.get()",
                    0, batchDsGetCalls.get());
            assertEquals("All 10 unique occupancies on the same day must be loaded in 1 batched selectEntries() call",
                    1, batchSelectFilters.size());
            org.sensorhub.api.datastore.obs.ObsFilter batchFilter = batchSelectFilters.get(0);
            assertNotNull(batchFilter.getInternalIDs());
            assertEquals(10, batchFilter.getInternalIDs().size());
            assertNotNull("Batch filter must prune to occupancy datastreams", batchFilter.getDataStreamFilter());
            assertTrue(batchFilter.getDataStreamFilter().getInternalIDs().contains(occDsId));

            AssessmentSnapshot batchSnap = batchMgr.buildAssessmentSnapshot(
                    Instant.parse("2026-11-01T00:00:00Z"), Instant.parse("2026-11-30T23:59:59Z"), Set.of(), true);

            // 2. Fallback path (selectEntries throws UnsupportedOperationException): verify graceful fallback to
            //    obsStore.get() produces 100% identical gamma/neutron/bulk/overturn/latency rollups!
            java.util.concurrent.atomic.AtomicInteger fallbackGetCalls = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger fallbackDsGetCalls = new java.util.concurrent.atomic.AtomicInteger();
            java.util.List<org.sensorhub.api.datastore.obs.ObsFilter> fallbackSelectFilters = new java.util.ArrayList<>();
            ISensorHub fallbackHub = wrapHubWithInstrumentedObsStore(
                    realHub, db, fallbackGetCalls, fallbackDsGetCalls, fallbackSelectFilters, true);

            Path fallbackStateDir = tempFolder.newFolder("fallback-backfill-state").toPath();
            OperatorAssessmentManager fallbackMgr = new OperatorAssessmentManager(
                    fallbackHub, siteConfig("batch-site", "Batch Site"), fallbackStateDir, clock,
                    LoggerFactory.getLogger(OperatorAssessmentManagerTest.class));
            var fallbackStatus = fallbackMgr.runBackfillSynchronously(false);
            assertEquals(BackfillState.COMPLETED.name(), fallbackStatus.state);
            assertEquals(12L, fallbackStatus.processedRecords);
            assertEquals("Fallback path must load each of the 10 unique occupancies once via obsStore.get()",
                    10, fallbackGetCalls.get());

            AssessmentSnapshot fallbackSnap = fallbackMgr.buildAssessmentSnapshot(
                    Instant.parse("2026-11-01T00:00:00Z"), Instant.parse("2026-11-30T23:59:59Z"), Set.of(), true);

            OperatorMetrics batchOp = findOperator(batchSnap, "op_batch");
            OperatorMetrics fallbackOp = findOperator(fallbackSnap, "op_batch");
            assertNotNull(batchOp);
            assertNotNull(fallbackOp);
            assertEquals(10L, batchOp.initialTriageCount());
            assertEquals(5L, batchOp.bulkActionCount());
            assertEquals("Bulk batch contained 2 neutron alarms (indices 1 and 4)", 2L, batchOp.neutronBulkCount());
            assertEquals(2L, batchOp.overturnedByLaterReviewerCount());
            assertEquals(Double.valueOf(28.0), batchOp.latencyMaxSec());

            assertEquals(fallbackOp.totalActions(), batchOp.totalActions());
            assertEquals(fallbackOp.initialTriageCount(), batchOp.initialTriageCount());
            assertEquals(fallbackOp.bulkActionCount(), batchOp.bulkActionCount());
            assertEquals(fallbackOp.neutronBulkCount(), batchOp.neutronBulkCount());
            assertEquals(fallbackOp.overturnedByLaterReviewerCount(), batchOp.overturnedByLaterReviewerCount());
            assertEquals(fallbackOp.initialLatencySamples(), batchOp.initialLatencySamples());
            assertEquals(fallbackOp.latencyMaxSec(), batchOp.latencyMaxSec());
            assertEquals(fallbackOp.latencyP50Sec(), batchOp.latencyP50Sec());
            assertEquals(fallbackOp.latencyP90Sec(), batchOp.latencyP90Sec());

            OperatorMetrics batchSup = findOperator(batchSnap, "sup_batch");
            OperatorMetrics fallbackSup = findOperator(fallbackSnap, "sup_batch");
            assertNotNull(batchSup);
            assertNotNull(fallbackSup);
            assertEquals(2L, batchSup.reAdjudicationCount());
            assertEquals(2L, batchSup.dispositionRevisionCount());
            assertNull(batchSup.latencyMaxSec());
            assertEquals(fallbackSup.totalActions(), batchSup.totalActions());
            assertEquals(fallbackSup.dispositionRevisionCount(), batchSup.dispositionRevisionCount());
        } finally {
            db.stop();
            realHub.stop();
        }
    }

    private static ISensorHub wrapHubWithInstrumentedObsStore(
            ISensorHub realHub,
            MVObsSystemDatabase realDb,
            java.util.concurrent.atomic.AtomicInteger obsGetCalls,
            java.util.concurrent.atomic.AtomicInteger dsGetCalls,
            java.util.List<org.sensorhub.api.datastore.obs.ObsFilter> recordedSelectEntries,
            boolean throwOnSelectEntries
    ) {
        org.sensorhub.api.datastore.obs.IObsStore realObsStore = realDb.getObservationStore();
        org.sensorhub.api.datastore.obs.IDataStreamStore realDsStore = realDb.getDataStreamStore();
        org.sensorhub.api.datastore.obs.IDataStreamStore instrumentedDsStore =
                (org.sensorhub.api.datastore.obs.IDataStreamStore) Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.obs.IDataStreamStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.obs.IDataStreamStore.class},
                        (proxy, method, args) -> {
                            if ("get".equals(method.getName())) {
                                dsGetCalls.incrementAndGet();
                            }
                            return method.invoke(realDsStore, args);
                        });
        org.sensorhub.api.datastore.obs.IObsStore instrumentedObsStore =
                (org.sensorhub.api.datastore.obs.IObsStore) Proxy.newProxyInstance(
                        org.sensorhub.api.datastore.obs.IObsStore.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.datastore.obs.IObsStore.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("get".equals(name)) {
                                obsGetCalls.incrementAndGet();
                            } else if ("getDataStreams".equals(name)) {
                                return instrumentedDsStore;
                            } else if ("selectEntries".equals(name)
                                    && args != null && args.length >= 1
                                    && args[0] instanceof org.sensorhub.api.datastore.obs.ObsFilter f) {
                                recordedSelectEntries.add(f);
                                if (throwOnSelectEntries) {
                                    throw new UnsupportedOperationException("Simulated selectEntries unsupported");
                                }
                            }
                            return method.invoke(realObsStore, args);
                        });
        org.sensorhub.api.database.IFederatedDatabase instrumentedFedDb =
                (org.sensorhub.api.database.IFederatedDatabase) Proxy.newProxyInstance(
                        org.sensorhub.api.database.IFederatedDatabase.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.database.IFederatedDatabase.class},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "getObservationStore" -> instrumentedObsStore;
                            case "getDataStreamStore" -> instrumentedDsStore;
                            default -> method.invoke(realDb, args);
                        });
        org.sensorhub.api.database.IDatabaseRegistry instrumentedReg =
                (org.sensorhub.api.database.IDatabaseRegistry) Proxy.newProxyInstance(
                        org.sensorhub.api.database.IDatabaseRegistry.class.getClassLoader(),
                        new Class<?>[]{org.sensorhub.api.database.IDatabaseRegistry.class},
                        (proxy, method, args) -> "getFederatedDatabase".equals(method.getName())
                                ? instrumentedFedDb
                                : method.invoke(realHub.getDatabaseRegistry(), args));
        return (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> "getDatabaseRegistry".equals(method.getName())
                        ? instrumentedReg
                        : method.invoke(realHub, args));
    }

    private static void addHistoricalCompletedStatus(
            MVObsSystemDatabase db,
            AdjudicationControl ctrl,
            BigId cmdStreamId,
            long idNum,
            String username,
            Instant reportTime,
            int code,
            SecondaryInspectionStatus secStatus,
            String feedback,
            String occupancyObsId,
            String vehicleId
    ) {
        Adjudication adj = new Adjudication.Builder()
                .feedback(feedback)
                .adjudicationCode(code)
                .isotopes(List.of())
                .secondaryInspectionStatus(secStatus)
                .filePaths(List.of())
                .occupancyObsId(occupancyObsId)
                .vehicleId(vehicleId)
                .build();
        BigId cmdKey = db.getCommandStore().add(new CommandData.Builder()
                .withCommandStream(cmdStreamId)
                .withSender(username)
                .withIssueTime(reportTime)
                .withParams(Adjudication.fromAdjudication(adj))
                .build());

        DataComponent resCopy = ctrl.getResultDescription().copy();
        DataBlock resBlock = resCopy.createDataBlock();
        resBlock.updateAtomCount();
        resCopy.setData(resBlock);
        int idx = 0;
        resBlock.setStringValue(idx++, username);
        resBlock.setStringValue(idx++, feedback);
        resBlock.setIntValue(idx++, code);
        resBlock.setIntValue(idx++, 0);
        resBlock.setStringValue(idx++, secStatus.name());
        resBlock.setIntValue(idx++, 0);
        resBlock.setStringValue(idx++, occupancyObsId);
        resBlock.setStringValue(idx, vehicleId);

        db.getCommandStatusStore().add(new CommandStatus.Builder()
                .withCommand(cmdKey)
                .withReportTime(reportTime)
                .withStatusCode(ICommandStatus.CommandStatusCode.COMPLETED)
                .withResult(CommandResult.withData(resBlock))
                .build());
    }

    private static OSCARServiceConfig siteConfig(String nodeId, String nodeName) {
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        cfg.nodeId = nodeId;
        cfg.nodeName = nodeName;
        return cfg;
    }

    private static AdjudicationAuditEvent auditEvent(
            String laneUid,
            String laneName,
            String occId,
            String username,
            Instant adjTime,
            Instant occEnd,
            boolean isInitial,
            Integer priorCode,
            boolean hasGamma,
            boolean hasNeutron,
            int code,
            SecondaryInspectionStatus secStatus,
            String feedback
    ) {
        Adjudication adj = new Adjudication.Builder()
                .feedback(feedback)
                .adjudicationCode(code)
                .isotopes(List.of())
                .secondaryInspectionStatus(secStatus)
                .filePaths(List.of())
                .occupancyObsId(occId)
                .vehicleId("VEH-1")
                .build();
        return new AdjudicationAuditEvent(
                laneUid, laneName, occId, "cmd-" + occId + "-" + adjTime.toEpochMilli(),
                username, adjTime, occEnd, isInitial, priorCode, hasGamma, hasNeutron, adj
        );
    }

    private static OperatorMetrics findOperator(AssessmentSnapshot snap, String username) {
        for (OperatorMetrics op : snap.operators()) {
            if (username.equals(op.username())) {
                return op;
            }
        }
        return null;
    }

    private static ISensorHub stubHub(Map<String, Collection<String>> userRoles) {
        ISecurityManager sm = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> {
                    if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1) {
                        String u = (String) args[0];
                        var roles = userRoles.get(u);
                        if (roles == null) {
                            return null;
                        }
                        return (IUserInfo) Proxy.newProxyInstance(
                                IUserInfo.class.getClassLoader(),
                                new Class<?>[]{IUserInfo.class},
                                (up, um, ua) -> switch (um.getName()) {
                                    case "getId" -> u;
                                    case "getRoles" -> roles;
                                    default -> null;
                                });
                    }
                    return null;
                });
        return (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> "getSecurityManager".equals(method.getName()) ? sm : null);
    }
}
