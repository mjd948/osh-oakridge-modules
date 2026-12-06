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

package com.botts.impl.service.oscar.reports.types;

import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentManager;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.AssessmentSnapshot;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.BulkBatchRecord;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.BulkBatchView;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.OperatorMetrics;
import com.botts.impl.service.oscar.diagnostics.health.OperatorAssessmentModels.SiteSummary;
import com.botts.impl.service.oscar.reports.helpers.PdfDocumentBuilder;
import com.botts.impl.service.oscar.reports.helpers.ReportCmdType;
import com.botts.impl.service.oscar.reports.helpers.ReportFormat;
import com.botts.impl.service.oscar.reports.helpers.TableGenerator;
import com.botts.impl.service.oscar.reports.helpers.TableGenerator.Align;
import com.botts.impl.service.oscar.reports.helpers.TableGenerator.ColumnSpec;
import com.botts.impl.service.oscar.reports.helpers.Utils;
import com.botts.impl.service.oscar.reports.helpers.XlsxWorkbookWriter;
import com.botts.impl.service.oscar.reports.helpers.XlsxWorkbookWriter.CellValue;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.sensorhub.api.datastore.DataStoreException;
import org.sensorhub.impl.utils.rad.model.Adjudication.SubmissionMode;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Streaming Operator Assessment Report supporting native vector PDF (Landscape),
 * RFC-4180 UTF-8 CSV with spreadsheet formula neutralization, structured JSON, and
 * 3-sheet OpenXML ({@code .xlsx}) workbooks ({@code Summary}, {@code Operators},
 * {@code Bulk Batches}).
 *
 * <p>Reads exclusively from {@link OperatorAssessmentManager}'s compact monthly operator
 * rollup shards and live accumulators — opens {@code 0} DuckDB sessions and runs {@code 0} SQL queries.</p>
 */
public class OperatorAssessmentReport extends Report {

    private static final Gson PRETTY_GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .serializeNulls()
            .setPrettyPrinting()
            .create();

    private final String laneUIDs;
    private final ReportFormat format;
    private final OperatorAssessmentManager assessmentManager;
    private final TableGenerator tableGenerator;

    public OperatorAssessmentReport(
            OutputStream out,
            Instant startTime,
            Instant endTime,
            String laneUIDs,
            ReportFormat format,
            OSCARServiceModule module
    ) {
        this(out, startTime, endTime, laneUIDs, format, module,
                module != null ? module.getOperatorAssessmentManager() : null);
    }

    public OperatorAssessmentReport(
            OutputStream out,
            Instant startTime,
            Instant endTime,
            String laneUIDs,
            ReportFormat format,
            OSCARServiceModule module,
            OperatorAssessmentManager assessmentManager
    ) {
        super(out, startTime, endTime, module);
        this.laneUIDs = laneUIDs;
        this.format = format != null ? format : ReportFormat.PDF;
        this.assessmentManager = assessmentManager;
        this.tableGenerator = new TableGenerator();
    }

    @Override
    public void generate() throws DataStoreException {
        if (assessmentManager == null) {
            throw new DataStoreException("Operator Assessment manager is not initialized");
        }
        Set<String> laneFilter = parseLaneFilter(laneUIDs);
        AssessmentSnapshot snap = assessmentManager.buildAssessmentSnapshot(start, end, laneFilter, true);
        try {
            switch (format) {
                case CSV -> writeCsv(snap);
                case JSON -> writeJson(snap);
                case XLSX -> writeXlsx(snap);
                case PDF -> writePdf(snap);
            }
        } catch (IOException e) {
            throw new DataStoreException("Failed to generate Operator Assessment report (" + format + ")", e);
        }
    }

    @Override
    public String getReportType() {
        return ReportCmdType.OPERATOR_ASSESSMENT.name();
    }

    private void writePdf(AssessmentSnapshot snap) throws IOException {
        NumberFormat intFmt = NumberFormat.getIntegerInstance(Locale.US);
        SiteSummary s = snap.summary();
        String siteLabel = (snap.siteName() != null && !snap.siteName().isBlank())
                ? snap.siteName().trim() : snap.nodeId();

        try (PdfDocumentBuilder pdf = new PdfDocumentBuilder(
                "Operator Assessment Report",
                siteLabel,
                PdfDocumentBuilder.Orientation.LANDSCAPE
        )) {
            String scopeLine = snap.laneUidFilter().isEmpty()
                    ? "All Monitored Lanes (Zero-SQL Monthly Operator Rollups)"
                    : "Filtered Lanes: " + String.join(", ", snap.laneUidFilter());
            pdf.drawReportBanner(new PdfDocumentBuilder.HeaderMetadata(
                    "Operator Assessment Report",
                    siteLabel,
                    "Adjudication Workload, Initial Triage Latency, Multi-Actor Review & Bulk Provenance Audit",
                    scopeLine,
                    snap.windowStart(),
                    snap.windowEnd()
            ));

            pdf.drawKpiCards(List.of(
                    new PdfDocumentBuilder.KpiCard(
                            "Total Adjudications",
                            intFmt.format(s.totalActions()),
                            intFmt.format(s.totalInitialTriages()) + " initial · "
                                    + intFmt.format(s.totalReAdjudications()) + " re-adj",
                            PdfDocumentBuilder.ACCENT_BLUE
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Operators Tracked",
                            intFmt.format(s.humanOperatorCount()),
                            s.inactiveHistoricalOperatorCount() + " inactive · "
                                    + s.automatedActorCount() + " auto",
                            PdfDocumentBuilder.ACCENT_SKY
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Initial Latency p50 / p90",
                            fmtDuration(s.latencyP50Sec()) + " / " + fmtDuration(s.latencyP90Sec()),
                            "Max: " + fmtDuration(s.latencyMaxSec()) + " (" + intFmt.format(s.initialLatencySamples()) + " samples)",
                            PdfDocumentBuilder.ACCENT_PURPLE
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Bulk Adjudications",
                            intFmt.format(s.totalBulkActions()) + String.format(Locale.US, " (%.1f%%)", s.siteBulkRatioPct()),
                            s.totalNeutronBulkCount() > 0
                                    ? s.totalNeutronBulkCount() + " Neutron bulk!"
                                    : s.totalBulkBatches() + " batches · " + s.rapidBurstClusterCount() + " bursts",
                            s.totalNeutronBulkCount() > 0 ? PdfDocumentBuilder.ACCENT_RED : PdfDocumentBuilder.ACCENT_AMBER
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Flagged Operators",
                            intFmt.format(s.flaggedOperatorCount()),
                            String.format(Locale.US, "Overturn rate: %.1f%% · Dwell: %s",
                                    s.siteOverturnRatePct(), fmtDwell(s.avgDwellSec())),
                            s.flaggedOperatorCount() > 0 ? PdfDocumentBuilder.ACCENT_AMBER : PdfDocumentBuilder.ACCENT_GREEN
                    )
            ));

            // Section 1: Operator Performance, Multi-Actor Review & Attention Flags
            pdf.drawSectionHeader(
                    "Operator Triage, Multi-Actor Re-Adjudication & Bulk Provenance Summary",
                    "Initial triage latency excludes follow-up / supervisor reviews; missing dwell samples are shown as N/A",
                    85f
            );
            List<ColumnSpec> opCols = List.of(
                    new ColumnSpec("Operator", 1.10f, Align.LEFT, true),
                    new ColumnSpec("Status", 1.30f, Align.LEFT),
                    new ColumnSpec("Actions / Unique", 0.85f, Align.RIGHT),
                    new ColumnSpec("Init / Re-Adj", 0.85f, Align.RIGHT),
                    new ColumnSpec("Sec Req / Done", 0.85f, Align.RIGHT),
                    new ColumnSpec("Rev / Overturn %", 1.05f, Align.RIGHT),
                    new ColumnSpec("Bulk % (N-Bulk)", 0.95f, Align.RIGHT),
                    new ColumnSpec("Latency p50 / p90 / max", 1.30f, Align.RIGHT),
                    new ColumnSpec("Avg Dwell", 0.70f, Align.RIGHT),
                    new ColumnSpec("Attention Flags", 1.85f, Align.LEFT)
            );
            List<List<String>> opRows = new ArrayList<>();
            for (OperatorMetrics op : snap.operators()) {
                String flagsStr = op.attentionFlags().isEmpty() ? "-" : String.join(", ", op.attentionFlags());
                opRows.add(List.of(
                        safeStr(op.username()),
                        op.accountStatus().name(),
                        intFmt.format(op.totalActions()) + " / " + intFmt.format(op.uniqueAlarmsTouched()),
                        intFmt.format(op.initialTriageCount()) + " / " + intFmt.format(op.reAdjudicationCount()),
                        intFmt.format(op.secondaryRequestedCount()) + " / " + intFmt.format(op.secondaryCompletedCount()),
                        intFmt.format(op.dispositionRevisionCount()) + " / "
                                + intFmt.format(op.overturnedByLaterReviewerCount())
                                + String.format(Locale.US, " (%.1f%%)", op.overturnRatePct()),
                        String.format(Locale.US, "%.1f%% (%d)", op.bulkRatioPct(), op.neutronBulkCount()),
                        fmtDuration(op.latencyP50Sec()) + " / " + fmtDuration(op.latencyP90Sec())
                                + " / " + fmtDuration(op.latencyMaxSec()),
                        fmtDwell(op.avgDwellSec()),
                        flagsStr
                ));
            }
            if (opRows.isEmpty()) {
                opRows.add(List.of("-", "NONE", "0 / 0", "0 / 0", "0 / 0", "0 / 0 (0.0%)", "0.0% (0)", "N/A", "N/A",
                        "No operator adjudications recorded in this time window."));
            }
            tableGenerator.drawTable(pdf, opCols, opRows, false, 6.8f);

            // Section 2: Site Initial Response Latency Histogram
            pdf.drawSectionHeader(
                    "Initial Triage Response Latency Distribution (9 Fixed Bins)",
                    "Measured strictly on initial adjudications from occupancy end time (negative clock skew clamped to 0s)",
                    70f
            );
            List<ColumnSpec> histCols = new ArrayList<>();
            histCols.add(new ColumnSpec("Scope", 1.25f, Align.LEFT, true));
            for (String label : OperatorAssessmentModels.LATENCY_BIN_LABELS) {
                histCols.add(new ColumnSpec(label, 0.78f, Align.RIGHT));
            }
            List<List<String>> histRows = new ArrayList<>();
            List<String> siteRow = new ArrayList<>(10);
            siteRow.add("Site Total");
            for (int i = 0; i < OperatorAssessmentModels.LATENCY_BIN_COUNT; i++) {
                siteRow.add(intFmt.format(s.initialLatencyBins()[i]));
            }
            histRows.add(siteRow);
            tableGenerator.drawTable(pdf, histCols, histRows, false, 7.2f);

            // Section 3: Recent Bulk Batches & Rapid-Burst Clusters
            pdf.drawSectionHeader(
                    "Bulk Adjudication Batches & Rapid Timestamp-Burst Clusters",
                    "Explicit BULK_UI batches and heuristic rapid bursts (>=5 same-code actions within 30s) with active fault/weather context",
                    85f
            );
            List<ColumnSpec> batchCols = List.of(
                    new ColumnSpec("Batch / Cluster ID", 1.65f, Align.LEFT, true),
                    new ColumnSpec("Operator", 1.00f, Align.LEFT),
                    new ColumnSpec("Mode / Source", 1.15f, Align.LEFT),
                    new ColumnSpec("Started (UTC)", 1.35f, Align.LEFT),
                    new ColumnSpec("Events", 0.65f, Align.RIGHT),
                    new ColumnSpec("Code", 0.55f, Align.RIGHT),
                    new ColumnSpec("Neutron", 0.65f, Align.RIGHT),
                    new ColumnSpec("Avg Dwell", 0.75f, Align.RIGHT),
                    new ColumnSpec("Fault / Weather Context", 2.05f, Align.LEFT)
            );
            List<List<String>> batchRows = new ArrayList<>();
            for (BulkBatchView bv : snap.recentBulkBatches()) {
                BulkBatchRecord b = bv.record();
                String modeLabel = b.rapidBurstDetected ? (safeStr(b.submissionMode) + " (Burst)") : safeStr(b.submissionMode);
                String ctxLabel = b.overlappingFaultOrWeatherContext
                        ? (b.overlappingContextSummary != null && !b.overlappingContextSummary.isBlank()
                        ? "YES: " + b.overlappingContextSummary : "YES")
                        : "None";
                batchRows.add(List.of(
                        safeStr(b.batchId),
                        safeStr(b.username),
                        modeLabel,
                        safeStr(b.startedAt),
                        String.valueOf(b.eventCount),
                        String.valueOf(b.primaryCode),
                        String.valueOf(b.neutronAlarmCount),
                        fmtDwell(b.avgDwellSec()),
                        ctxLabel
                ));
            }
            if (batchRows.isEmpty()) {
                batchRows.add(List.of("-", "-", "-", "-", "0", "-", "0", "N/A",
                        "No bulk adjudication batches or rapid-burst clusters recorded in this window."));
            }
            tableGenerator.drawTable(pdf, batchCols, batchRows, false, 6.8f);

            pdf.finishAndSave(out);
        }
    }

    private void writeCsv(AssessmentSnapshot snap) throws IOException {
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8))) {
            XlsxWorkbookWriter.writeCsvRow(writer, List.of(
                    "RecordType", "UsernameOrBatchId", "AccountStatus", "ModeOrLanes",
                    "TotalActions", "UniqueAlarms", "InitialTriages", "ReAdjudications",
                    "SecondaryRequested", "SecondaryCompleted", "DispositionRevisions",
                    "OverturnedByLaterReviewer", "OverturnRatePct",
                    "BulkActions", "BulkBatches", "BulkRatioPct", "NeutronBulkCount",
                    "FaultOrWeatherContextBulk", "RapidBurstClusters",
                    "LatencyP50Sec", "LatencyP90Sec", "LatencyMaxSec",
                    "ObservedDwellSamples", "AvgDwellSec", "AttentionFlagsOrContext", "TimestampUtc"
            ));
            for (OperatorMetrics op : snap.operators()) {
                XlsxWorkbookWriter.writeCsvRow(writer, List.of(
                        "OPERATOR",
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(safeStr(op.username())),
                        op.accountStatus().name(),
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(String.join("; ", op.lanesTouched())),
                        String.valueOf(op.totalActions()),
                        String.valueOf(op.uniqueAlarmsTouched()),
                        String.valueOf(op.initialTriageCount()),
                        String.valueOf(op.reAdjudicationCount()),
                        String.valueOf(op.secondaryRequestedCount()),
                        String.valueOf(op.secondaryCompletedCount()),
                        String.valueOf(op.dispositionRevisionCount()),
                        String.valueOf(op.overturnedByLaterReviewerCount()),
                        String.format(Locale.US, "%.2f", op.overturnRatePct()),
                        String.valueOf(op.bulkActionCount()),
                        String.valueOf(op.bulkBatchCount()),
                        String.format(Locale.US, "%.2f", op.bulkRatioPct()),
                        String.valueOf(op.neutronBulkCount()),
                        String.valueOf(op.faultOrWeatherContextBulkCount()),
                        String.valueOf(op.rapidBurstClusterCount()),
                        fmtCsvNullable(op.latencyP50Sec()),
                        fmtCsvNullable(op.latencyP90Sec()),
                        fmtCsvNullable(op.latencyMaxSec()),
                        String.valueOf(op.observedDwellSamples()),
                        op.avgDwellSec() != null ? String.format(Locale.US, "%.1f", op.avgDwellSec()) : "N/A",
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(String.join("; ", op.attentionFlags())),
                        safeStr(op.lastActionAt())
                ));
            }
            for (BulkBatchView bv : snap.recentBulkBatches()) {
                BulkBatchRecord b = bv.record();
                XlsxWorkbookWriter.writeCsvRow(writer, List.of(
                        "BULK_BATCH",
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(safeStr(b.batchId)),
                        bv.accountStatus().name(),
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(
                                safeStr(b.username) + "|" + safeStr(b.submissionMode)
                                        + (b.rapidBurstDetected ? "|BURST" : "")),
                        String.valueOf(b.eventCount),
                        String.valueOf(b.eventCount),
                        "", "", "", "", "", "", "",
                        String.valueOf(b.eventCount),
                        "1",
                        "",
                        String.valueOf(b.neutronAlarmCount),
                        b.overlappingFaultOrWeatherContext ? "true" : "false",
                        b.rapidBurstDetected ? "1" : "0",
                        "", "", "",
                        String.valueOf(b.observedDwellSamples),
                        b.avgDwellSec() != null ? String.format(Locale.US, "%.1f", b.avgDwellSec()) : "N/A",
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(safeStr(b.overlappingContextSummary)),
                        safeStr(b.startedAt)
                ));
            }
            writer.flush();
        }
    }

    private void writeJson(AssessmentSnapshot snap) throws IOException {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reportType", ReportCmdType.OPERATOR_ASSESSMENT.name());
        payload.putAll(snap.toMap());
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8))) {
            PRETTY_GSON.toJson(payload, writer);
            writer.flush();
        }
    }

    private void writeXlsx(AssessmentSnapshot snap) throws IOException {
        SiteSummary s = snap.summary();

        // Sheet 1: Summary
        List<List<CellValue>> summaryRows = new ArrayList<>();
        summaryRows.add(List.of(CellValue.text("Report Type"), CellValue.text(ReportCmdType.OPERATOR_ASSESSMENT.name())));
        summaryRows.add(List.of(CellValue.text("Site Name"), CellValue.text(safeStr(snap.siteName()))));
        summaryRows.add(List.of(CellValue.text("Node ID"), CellValue.text(safeStr(snap.nodeId()))));
        summaryRows.add(List.of(CellValue.text("Window Start (UTC)"), CellValue.text(snap.windowStart().toString())));
        summaryRows.add(List.of(CellValue.text("Window End (UTC)"), CellValue.text(snap.windowEnd().toString())));
        summaryRows.add(List.of(CellValue.text("Generated At (UTC)"), CellValue.text(snap.generatedAt().toString())));
        summaryRows.add(List.of(CellValue.text("Backfill State"), CellValue.text(snap.backfill() != null ? safeStr(snap.backfill().state) : "IDLE")));
        summaryRows.add(List.of(CellValue.text("Total Operators Tracked"), CellValue.integer(s.operatorCount())));
        summaryRows.add(List.of(CellValue.text("Human Operators (Active + Inactive)"), CellValue.integer(s.humanOperatorCount())));
        summaryRows.add(List.of(CellValue.text("Inactive Historical Operators"), CellValue.integer(s.inactiveHistoricalOperatorCount())));
        summaryRows.add(List.of(CellValue.text("Automated Actors (EML / AUTO)"), CellValue.integer(s.automatedActorCount())));
        summaryRows.add(List.of(CellValue.text("Total Adjudication Actions"), CellValue.integer(s.totalActions())));
        summaryRows.add(List.of(CellValue.text("Unique Alarms Touched"), CellValue.integer(s.uniqueAlarmsTouched())));
        summaryRows.add(List.of(CellValue.text("Initial Triages"), CellValue.integer(s.totalInitialTriages())));
        summaryRows.add(List.of(CellValue.text("Follow-Up / Re-Adjudications"), CellValue.integer(s.totalReAdjudications())));
        summaryRows.add(List.of(CellValue.text("Secondary Inspections Requested"), CellValue.integer(s.totalSecondaryRequested())));
        summaryRows.add(List.of(CellValue.text("Secondary Inspections Completed"), CellValue.integer(s.totalSecondaryCompleted())));
        summaryRows.add(List.of(CellValue.text("Disposition Revisions"), CellValue.integer(s.totalDispositionRevisions())));
        summaryRows.add(List.of(CellValue.text("Initial Triages Overturned"), CellValue.integer(s.totalOverturnedInitials())));
        summaryRows.add(List.of(CellValue.text("Site Overturn Rate (%)"), CellValue.decimal(s.siteOverturnRatePct())));
        summaryRows.add(List.of(CellValue.text("Bulk UI Adjudications"), CellValue.integer(s.totalBulkActions())));
        summaryRows.add(List.of(CellValue.text("Bulk UI Batches"), CellValue.integer(s.totalBulkBatches())));
        summaryRows.add(List.of(CellValue.text("Site Bulk Ratio (%)"), CellValue.decimal(s.siteBulkRatioPct())));
        summaryRows.add(List.of(CellValue.text("Neutron Bulk Clearances"), CellValue.integer(s.totalNeutronBulkCount())));
        summaryRows.add(List.of(CellValue.text("Fault / Weather Context Bulk Actions"), CellValue.integer(s.faultOrWeatherContextBulkCount())));
        summaryRows.add(List.of(CellValue.text("Rapid Burst Clusters"), CellValue.integer(s.rapidBurstClusterCount())));
        summaryRows.add(List.of(CellValue.text("Initial Latency Samples"), CellValue.integer(s.initialLatencySamples())));
        summaryRows.add(List.of(CellValue.text("Initial Latency p50 (s)"), nullableMetricCell(s.latencyP50Sec())));
        summaryRows.add(List.of(CellValue.text("Initial Latency p90 (s)"), nullableMetricCell(s.latencyP90Sec())));
        summaryRows.add(List.of(CellValue.text("Initial Latency Max (s)"), nullableMetricCell(s.latencyMaxSec())));
        summaryRows.add(List.of(CellValue.text("Observed Dwell Samples"), CellValue.integer(s.observedDwellSamples())));
        summaryRows.add(List.of(CellValue.text("Average Dwell Time (s)"), nullableMetricCell(s.avgDwellSec())));
        summaryRows.add(List.of(CellValue.text("Flagged Operators"), CellValue.integer(s.flaggedOperatorCount())));

        // Sheet 2: Operators
        List<List<CellValue>> operatorRows = new ArrayList<>();
        for (OperatorMetrics op : snap.operators()) {
            Map<String, Long> mc = op.modeCounts();
            operatorRows.add(List.of(
                    CellValue.text(safeStr(op.username())),
                    CellValue.text(op.accountStatus().name()),
                    CellValue.integer(op.activeDays()),
                    CellValue.integer(op.totalActions()),
                    CellValue.integer(op.uniqueAlarmsTouched()),
                    CellValue.integer(op.initialTriageCount()),
                    CellValue.integer(op.reAdjudicationCount()),
                    CellValue.integer(op.secondaryRequestedCount()),
                    CellValue.integer(op.secondaryCompletedCount()),
                    CellValue.integer(op.dispositionRevisionCount()),
                    CellValue.integer(op.overturnedByLaterReviewerCount()),
                    CellValue.decimal(op.overturnRatePct()),
                    CellValue.integer(mc.getOrDefault(SubmissionMode.EVENT_DETAILS.name(), 0L)),
                    CellValue.integer(mc.getOrDefault(SubmissionMode.QUICK_VIEW.name(), 0L)),
                    CellValue.integer(mc.getOrDefault(SubmissionMode.BULK_UI.name(), 0L)),
                    CellValue.integer(mc.getOrDefault(SubmissionMode.EML_AUTO.name(), 0L)),
                    CellValue.integer(mc.getOrDefault(SubmissionMode.EXT_OCC_AUTO.name(), 0L)),
                    CellValue.integer(mc.getOrDefault(SubmissionMode.LEGACY_UNCLASSIFIED.name(), 0L)),
                    CellValue.integer(op.bulkBatchCount()),
                    CellValue.decimal(op.bulkRatioPct()),
                    CellValue.integer(op.neutronActionCount()),
                    CellValue.integer(op.neutronBulkCount()),
                    CellValue.integer(op.faultOrWeatherContextBulkCount()),
                    CellValue.integer(op.rapidBurstClusterCount()),
                    op.dominantCode() != null ? CellValue.integer(op.dominantCode()) : CellValue.text("N/A"),
                    CellValue.decimal(op.dominantCodeSharePct()),
                    CellValue.integer(op.initialLatencySamples()),
                    nullableMetricCell(op.latencyP50Sec()),
                    nullableMetricCell(op.latencyP90Sec()),
                    nullableMetricCell(op.latencyMaxSec()),
                    CellValue.integer(op.observedDwellSamples()),
                    nullableMetricCell(op.avgDwellSec()),
                    CellValue.text(op.attentionFlags().isEmpty() ? "" : String.join(", ", op.attentionFlags()))
            ));
        }

        // Sheet 3: Bulk Batches
        List<List<CellValue>> batchRows = new ArrayList<>();
        for (BulkBatchView bv : snap.recentBulkBatches()) {
            BulkBatchRecord b = bv.record();
            batchRows.add(List.of(
                    CellValue.text(safeStr(b.batchId)),
                    CellValue.text(safeStr(b.username)),
                    CellValue.text(bv.accountStatus().name()),
                    CellValue.text(safeStr(b.submissionMode)),
                    CellValue.text(b.rapidBurstDetected ? "YES" : "NO"),
                    CellValue.text(safeStr(b.startedAt)),
                    CellValue.text(safeStr(b.endedAt)),
                    CellValue.integer(b.eventCount),
                    b.declaredBatchSize != null ? CellValue.integer(b.declaredBatchSize) : CellValue.text("N/A"),
                    CellValue.integer(b.primaryCode),
                    CellValue.integer(b.neutronAlarmCount),
                    CellValue.integer(b.gammaAlarmCount),
                    CellValue.integer(b.observedDwellSamples),
                    nullableMetricCell(b.avgDwellSec()),
                    CellValue.text(String.join(", ", b.laneNames)),
                    CellValue.text(b.overlappingFaultOrWeatherContext ? "YES" : "NO"),
                    CellValue.text(safeStr(b.overlappingContextSummary))
            ));
        }

        XlsxWorkbookWriter.writeWorkbook(out, List.of(
                new XlsxWorkbookWriter.SheetSpec(
                        "Summary",
                        List.of("Metric", "Value"),
                        List.of(36.0, 40.0),
                        summaryRows,
                        false
                ),
                new XlsxWorkbookWriter.SheetSpec(
                        "Operators",
                        List.of(
                                "Username", "Account Status", "Active Days", "Total Actions", "Unique Alarms",
                                "Initial Triages", "Re-Adjudications", "Secondary Requested", "Secondary Completed",
                                "Disposition Revisions", "Overturned Initials", "Overturn Rate (%)",
                                "Event Details", "Quick View", "Bulk UI", "EML Auto", "Ext Occ Auto", "Legacy Unclassified",
                                "Bulk Batches", "Bulk Ratio (%)", "Neutron Actions", "Neutron Bulk",
                                "Fault/Weather Context Bulk", "Rapid Burst Clusters", "Dominant Code", "Dominant Code (%)",
                                "Latency Samples", "Latency p50 (s)", "Latency p90 (s)", "Latency Max (s)",
                                "Dwell Samples", "Avg Dwell (s)", "Attention Flags"
                        ),
                        List.of(
                                18.0, 20.0, 12.0, 14.0, 14.0,
                                14.0, 16.0, 18.0, 18.0,
                                18.0, 18.0, 16.0,
                                14.0, 12.0, 12.0, 12.0, 14.0, 18.0,
                                14.0, 14.0, 15.0, 14.0,
                                22.0, 18.0, 14.0, 16.0,
                                15.0, 15.0, 15.0, 15.0,
                                14.0, 14.0, 38.0
                        ),
                        operatorRows,
                        true
                ),
                new XlsxWorkbookWriter.SheetSpec(
                        "Bulk Batches",
                        List.of(
                                "Batch ID", "Username", "Account Status", "Submission Mode", "Rapid Burst Heuristic",
                                "Started (UTC)", "Ended (UTC)", "Event Count", "Declared Batch Size",
                                "Primary Code", "Neutron Alarms", "Gamma Alarms",
                                "Dwell Samples", "Avg Dwell (s)", "Lanes",
                                "Overlapping Fault/Weather", "Context Summary"
                        ),
                        List.of(
                                28.0, 18.0, 20.0, 18.0, 18.0,
                                22.0, 22.0, 12.0, 18.0,
                                12.0, 14.0, 14.0,
                                14.0, 14.0, 24.0,
                                22.0, 34.0
                        ),
                        batchRows,
                        true
                )
        ));
    }

    private static Set<String> parseLaneFilter(String raw) {
        String[] parsed = Utils.parseLaneUIDs(raw);
        if (parsed.length == 0) {
            return Set.of();
        }
        Set<String> set = new LinkedHashSet<>();
        for (String s : parsed) {
            if (s != null && !s.isBlank()) {
                set.add(s.trim());
            }
        }
        return set;
    }

    private static CellValue nullableMetricCell(Double v) {
        if (v == null || !Double.isFinite(v)) {
            return CellValue.text("N/A");
        }
        return CellValue.decimal(v);
    }

    private static String fmtDuration(Double sec) {
        if (sec == null || !Double.isFinite(sec)) {
            return "N/A";
        }
        if (sec < 60.0) {
            return String.format(Locale.US, "%.0fs", sec);
        }
        if (sec < 3_600.0) {
            return String.format(Locale.US, "%.1fm", sec / 60.0);
        }
        return String.format(Locale.US, "%.1fh", sec / 3_600.0);
    }

    private static String fmtDwell(Double sec) {
        if (sec == null || !Double.isFinite(sec)) {
            return "N/A";
        }
        return String.format(Locale.US, "%.1fs", sec);
    }

    private static String fmtCsvNullable(Double v) {
        if (v == null || !Double.isFinite(v)) {
            return "";
        }
        return String.format(Locale.US, "%.1f", v);
    }

    private static String safeStr(String s) {
        return s != null ? s : "";
    }
}
