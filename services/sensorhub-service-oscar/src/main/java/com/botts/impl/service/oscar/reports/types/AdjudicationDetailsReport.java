/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2025 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar.reports.types;

import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.reports.helpers.ChartGenerator;
import com.botts.impl.service.oscar.reports.helpers.PdfDocumentBuilder;
import com.botts.impl.service.oscar.reports.helpers.ReportCmdType;
import com.botts.impl.service.oscar.reports.helpers.ReportDataAggregator;
import com.botts.impl.service.oscar.reports.helpers.ReportFormat;
import com.botts.impl.service.oscar.reports.helpers.TableGenerator;
import com.botts.impl.service.oscar.reports.helpers.Utils;
import com.botts.impl.service.oscar.reports.helpers.XlsxWorkbookWriter;
import com.botts.impl.service.oscar.reports.helpers.XlsxWorkbookWriter.CellValue;
import com.botts.impl.system.lane.LaneSystem;
import com.google.gson.stream.JsonWriter;
import org.sensorhub.api.datastore.DataStoreException;
import org.sensorhub.api.module.IModule;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Standalone Adjudication Details report supporting native vector PDF (Landscape, globally
 * capped for readability with honest truncation disclosure), and uncapped {@code O(1)}-heap
 * streaming RFC-4180 UTF-8 CSV, compact JSON, and auto-spilling OpenXML (.xlsx) data extracts.
 */
public class AdjudicationDetailsReport extends Report {

    private static final int STREAM_WRITER_BUFFER_CHARS = 32_768;
    private static final String REPORT_LIMIT_OVERFLOW_KEY = "__REPORT_PDF_DISPLAY_LIMIT__";

    private final String laneUIDs;
    private final ReportFormat format;
    private final TableGenerator tableGenerator;
    private final int maxPdfDetailRows;

    public AdjudicationDetailsReport(
            OutputStream out,
            Instant startTime,
            Instant endTime,
            String laneUIDs,
            ReportFormat format,
            OSCARServiceModule module
    ) {
        this(out, startTime, endTime, laneUIDs, format, module, ReportDataAggregator.MAX_PDF_DETAIL_ROWS);
    }

    public AdjudicationDetailsReport(
            OutputStream out,
            Instant startTime,
            Instant endTime,
            String laneUIDs,
            ReportFormat format,
            OSCARServiceModule module,
            int maxPdfDetailRows
    ) {
        super(out, startTime, endTime, module);
        this.laneUIDs = laneUIDs;
        this.format = format != null ? format : ReportFormat.PDF;
        this.tableGenerator = new TableGenerator();
        this.maxPdfDetailRows = Math.max(1, maxPdfDetailRows);
    }

    private static final class SummaryAccumulator {
        long grandTotalRecords;
        long realAlarmCount;
        long innocentOrAutoCount;
        long falseAlarmCount;
        long secondaryCompletedCount;
        long spectroscopicSecondaryCount;
        final Set<String> activeIsotopes = new LinkedHashSet<>();

        void merge(ReportDataAggregator.AdjudicationLaneSummary summary) {
            if (summary == null) {
                return;
            }
            grandTotalRecords += summary.totalRecords();
            secondaryCompletedCount += summary.secondaryCompletedCount();
            spectroscopicSecondaryCount += summary.spectroscopicSecondaryCount();

            for (ReportDataAggregator.DispositionCodeSpec spec : summary.dispositionSpecs()) {
                long c = summary.countsByCode().getOrDefault(spec.code(), 0L);
                if (c <= 0L) {
                    continue;
                }
                switch (spec.group()) {
                    case "Real Alarm" -> realAlarmCount += c;
                    case "Innocent Alarm", "Automated" -> innocentOrAutoCount += c;
                    case "False Alarm" -> falseAlarmCount += c;
                    default -> {
                    }
                }
            }
            for (Map.Entry<String, Long> isoEntry : summary.isotopeCountsBySymbol().entrySet()) {
                if (isoEntry.getValue() != null && isoEntry.getValue() > 0L) {
                    activeIsotopes.add(isoEntry.getKey());
                }
            }
        }
    }

    @Override
    public void generate() throws DataStoreException {
        String nodeId = (module != null && module.getConfiguration() != null && module.getConfiguration().nodeId != null)
                ? module.getConfiguration().nodeId
                : "oscar-node";
        String siteLabel = Utils.resolveSiteDisplayLabel(module);

        List<String> targetLanes = ReportDataAggregator.resolveTargetLaneUIDs(module, laneUIDs);
        String scopeLine = ReportDataAggregator.buildBannerScopeSummary(module, laneUIDs);

        try {
            switch (format) {
                case CSV -> writeCsvStreaming(targetLanes, resolveLaneNamesOnly(module, targetLanes));
                case JSON -> writeJsonStreaming(nodeId, scopeLine, targetLanes, resolveLaneNamesOnly(module, targetLanes));
                case XLSX -> writeXlsxStreaming(nodeId, scopeLine, targetLanes, resolveLaneNamesOnly(module, targetLanes));
                case PDF -> writePdfBounded(
                        siteLabel,
                        scopeLine,
                        targetLanes,
                        ReportDataAggregator.resolveLaneDisplayLabels(module, targetLanes, true)
                );
            }
        } catch (IOException e) {
            throw new DataStoreException("Failed to generate Adjudication Details report (" + format + ")", e);
        }
    }

    @Override
    public String getReportType() {
        return ReportCmdType.ADJUDICATION_DETAILS.name();
    }

    private void writePdfBounded(
            String nodeId,
            String scopeLine,
            List<String> targetLanes,
            Map<String, String> multilineLaneLabels
    ) throws IOException {
        NumberFormat intFmt = NumberFormat.getIntegerInstance(Locale.US);
        SummaryAccumulator acc = new SummaryAccumulator();
        Map<String, List<Map<String, String>>> detailsByLane = new LinkedHashMap<>();
        int[] displayedCount = {0};
        long[] omittedCount = {0L};

        for (String laneUid : targetLanes) {
            List<Map<String, String>> laneRows = new ArrayList<>();
            ReportDataAggregator.AdjudicationLaneSummary summary =
                    ReportDataAggregator.streamAdjudicationsForLane(
                            module,
                            laneUid,
                            start,
                            end,
                            rec -> {
                                if (displayedCount[0] < maxPdfDetailRows) {
                                    laneRows.add(ReportDataAggregator.toPdfDetailRowMap(rec));
                                    displayedCount[0]++;
                                } else {
                                    omittedCount[0]++;
                                }
                            }
                    );
            acc.merge(summary);
            if (!laneRows.isEmpty()) {
                detailsByLane.put(laneUid, laneRows);
            }
        }

        boolean truncated = omittedCount[0] > 0L;
        Map<String, String> labelsForTable = multilineLaneLabels;
        if (truncated) {
            Map<String, String> overflowRow = new LinkedHashMap<>();
            overflowRow.put("#", "...");
            overflowRow.put("Time (UTC)", "-");
            overflowRow.put("Username", "-");
            overflowRow.put("Adjudication Code", "PDF Display Limit");
            overflowRow.put("Isotope Count", "-");
            overflowRow.put("Isotopes", "-");
            overflowRow.put("Secondary Inspection Status", "-");
            overflowRow.put(
                    "Feedback",
                    "Showing first " + intFmt.format(displayedCount[0]) + " of "
                            + intFmt.format(acc.grandTotalRecords)
                            + " adjudication records across all selected lanes ("
                            + intFmt.format(omittedCount[0])
                            + " additional records omitted from PDF display). "
                            + "Export CSV, JSON, or XLSX for the complete untruncated dataset."
            );
            overflowRow.put("File Path Count", "-");
            overflowRow.put("File Paths", "-");
            overflowRow.put("Occupancy Obs ID", "-");
            overflowRow.put("Vehicle ID", "-");

            labelsForTable = new LinkedHashMap<>(multilineLaneLabels);
            labelsForTable.put(REPORT_LIMIT_OVERFLOW_KEY, "Report Limit");
            detailsByLane.put(REPORT_LIMIT_OVERFLOW_KEY, List.of(overflowRow));
        }

        String laneSubtitle = targetLanes.size() + (targetLanes.size() == 1 ? " lane" : " lanes")
                + (acc.spectroscopicSecondaryCount > 0L
                        ? " · " + intFmt.format(acc.spectroscopicSecondaryCount) + " spec. sec."
                        : "");
        try (PdfDocumentBuilder pdf = new PdfDocumentBuilder(
                "Adjudication Details Report",
                nodeId,
                PdfDocumentBuilder.Orientation.LANDSCAPE
        )) {
            pdf.drawReportBanner(new PdfDocumentBuilder.HeaderMetadata(
                    "Adjudication Details Report",
                    nodeId,
                    null,
                    scopeLine,
                    start,
                    end
            ));

            pdf.drawKpiCards(List.of(
                    new PdfDocumentBuilder.KpiCard(
                            "Total Adjudications",
                            intFmt.format(acc.grandTotalRecords),
                            laneSubtitle,
                            PdfDocumentBuilder.ACCENT_BLUE
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Real Alarms",
                            intFmt.format(acc.realAlarmCount),
                            "Codes 1 - 2",
                            ChartGenerator.GROUP_REAL_ALARM
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Innocent & EML Auto",
                            intFmt.format(acc.innocentOrAutoCount),
                            "Codes 3 - 5 & EML Non-Threat",
                            ChartGenerator.GROUP_AUTOMATED
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "False Alarms",
                            intFmt.format(acc.falseAlarmCount),
                            "Codes 6 - 8",
                            ChartGenerator.GROUP_FALSE_ALARM
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Isotopes Identified",
                            intFmt.format(acc.activeIsotopes.size()),
                            acc.activeIsotopes.isEmpty() ? "No isotopes recorded" : String.join(", ", acc.activeIsotopes),
                            PdfDocumentBuilder.ACCENT_PURPLE
                    )
            ));

            if (truncated) {
                pdf.drawWarningCalloutBox(
                        "PDF DISPLAY LIMIT REACHED — PARTIAL TABLE SHOWN",
                        "PDF detail tables are capped globally at " + intFmt.format(maxPdfDetailRows)
                                + " records across all selected lanes. Showing the first "
                                + intFmt.format(displayedCount[0]) + " of "
                                + intFmt.format(acc.grandTotalRecords) + " records ("
                                + intFmt.format(omittedCount[0])
                                + " additional records omitted from this PDF). Summary KPI cards above reflect all "
                                + intFmt.format(acc.grandTotalRecords)
                                + " adjudication records. Export this report as CSV, JSON, or XLSX for the complete untruncated dataset."
                );
            }

            String sectionSubtitle = truncated
                    ? ("Partial table: first " + intFmt.format(displayedCount[0]) + " of "
                            + intFmt.format(acc.grandTotalRecords)
                            + " adjudication records shown — export CSV, JSON, or XLSX for full dataset")
                    : "Complete operator and automated EML adjudication records";
            pdf.drawSectionHeader(
                    "Adjudication Details",
                    sectionSubtitle,
                    90f
            );
            tableGenerator.drawAdjudicationDetailsTable(pdf, detailsByLane, labelsForTable);
            pdf.finishAndSave(out);
        }
    }

    private void writeCsvStreaming(
            List<String> targetLanes,
            Map<String, String> laneFriendlyNames
    ) throws IOException {
        List<String> headers = detailsColumnHeaders();
        try (BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(out, StandardCharsets.UTF_8),
                STREAM_WRITER_BUFFER_CHARS)) {
            XlsxWorkbookWriter.writeCsvRow(writer, headers);
            for (String laneUid : targetLanes) {
                String safeLaneName = XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(
                        laneFriendlyNames.getOrDefault(laneUid, laneUid));
                ReportDataAggregator.streamAdjudicationsForLane(
                        module,
                        laneUid,
                        start,
                        end,
                        rec -> XlsxWorkbookWriter.writeCsvRow(writer, List.of(
                                safeLaneName,
                                rec.laneUid(),
                                String.valueOf(rec.sequenceNumber()),
                                rec.timeUtcIso().isEmpty() ? rec.timeUtcDisplay() : rec.timeUtcIso(),
                                XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(rec.username()),
                                String.valueOf(rec.adjudicationCode()),
                                rec.dispositionLabel(),
                                rec.dispositionGroup(),
                                rec.isotopes().isEmpty() ? "" : String.join("; ", rec.isotopes()),
                                rec.secondaryInspectionStatus(),
                                XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(rec.vehicleId()),
                                rec.occupancyObsId(),
                                XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(rec.formattedSummary().replace('\n', ' ')),
                                rec.emlDecision(),
                                rec.emlSourceType(),
                                formatNullableDecimal(rec.emlNormProbPct()),
                                formatNullableDecimal(rec.emlNonEmittingProbPct()),
                                formatNullableDecimal(rec.emlThreatProbPct()),
                                rec.filePaths().isEmpty() ? "" : String.join("; ", rec.filePaths()),
                                rec.submissionMode() != null ? rec.submissionMode() : "",
                                XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(ReportDataAggregator.formatBulkBatchLabel(rec))
                        ))
                );
            }
            writer.flush();
        }
    }

    private void writeJsonStreaming(
            String nodeId,
            String scopeLine,
            List<String> targetLanes,
            Map<String, String> laneFriendlyNames
    ) throws IOException {
        SummaryAccumulator acc = new SummaryAccumulator();
        try (JsonWriter jw = new JsonWriter(new BufferedWriter(
                new OutputStreamWriter(out, StandardCharsets.UTF_8),
                STREAM_WRITER_BUFFER_CHARS))) {
            jw.setIndent("");
            jw.setHtmlSafe(false);
            jw.beginObject();
            jw.name("reportType").value(ReportCmdType.ADJUDICATION_DETAILS.name());
            jw.name("reportTitle").value("Adjudication Details Report");
            jw.name("nodeId").value(nodeId);
            jw.name("scope").value(scopeLine);
            jw.name("startDateTime").value(start != null ? DateTimeFormatter.ISO_INSTANT.format(start) : "");
            jw.name("endDateTime").value(end != null ? DateTimeFormatter.ISO_INSTANT.format(end) : "");
            jw.name("generatedAt").value(DateTimeFormatter.ISO_INSTANT.format(Instant.now()));

            jw.name("records").beginArray();
            for (String laneUid : targetLanes) {
                String laneName = laneFriendlyNames.getOrDefault(laneUid, laneUid);
                ReportDataAggregator.AdjudicationLaneSummary summary =
                        ReportDataAggregator.streamAdjudicationsForLane(
                                module,
                                laneUid,
                                start,
                                end,
                                rec -> writeJsonRecord(jw, laneName, rec)
                        );
                acc.merge(summary);
            }
            jw.endArray();

            jw.name("summary").beginObject();
            jw.name("totalRecords").value(acc.grandTotalRecords);
            jw.name("laneCount").value(targetLanes.size());
            jw.name("realAlarms").value(acc.realAlarmCount);
            jw.name("innocentAndAutomated").value(acc.innocentOrAutoCount);
            jw.name("falseAlarms").value(acc.falseAlarmCount);
            jw.name("secondaryInspectionsCompleted").value(acc.secondaryCompletedCount);
            jw.name("spectroscopicSecondaries").value(acc.spectroscopicSecondaryCount);
            jw.name("identifiedIsotopes").beginArray();
            for (String iso : acc.activeIsotopes) {
                jw.value(iso);
            }
            jw.endArray();
            jw.endObject();

            jw.endObject();
            jw.flush();
        }
    }

    private static void writeJsonRecord(
            JsonWriter jw,
            String laneName,
            ReportDataAggregator.AdjudicationDetailRecord rec
    ) throws IOException {
        jw.beginObject();
        jw.name("laneName").value(laneName);
        jw.name("laneUid").value(rec.laneUid());
        jw.name("sequenceNumber").value(rec.sequenceNumber());
        jw.name("timeUtc").value(rec.timeUtcIso().isEmpty() ? rec.timeUtcDisplay() : rec.timeUtcIso());
        jw.name("username").value(rec.username());
        jw.name("adjudicationCode").value(rec.adjudicationCode());
        jw.name("dispositionLabel").value(rec.dispositionLabel());
        jw.name("dispositionGroup").value(rec.dispositionGroup());
        jw.name("isotopes").beginArray();
        for (String iso : rec.isotopes()) {
            jw.value(iso);
        }
        jw.endArray();
        jw.name("secondaryInspectionStatus").value(rec.secondaryInspectionStatus());
        jw.name("vehicleId").value(rec.vehicleId());
        jw.name("occupancyObsId").value(rec.occupancyObsId());
        jw.name("summary").value(rec.formattedSummary());
        if (!rec.emlDecision().isEmpty() || !rec.emlSourceType().isEmpty()
                || rec.emlNormProbPct() != null || rec.emlNonEmittingProbPct() != null || rec.emlThreatProbPct() != null) {
            jw.name("eml").beginObject();
            if (!rec.emlDecision().isEmpty()) {
                jw.name("decision").value(rec.emlDecision());
            }
            if (!rec.emlSourceType().isEmpty()) {
                jw.name("sourceType").value(rec.emlSourceType());
            }
            if (rec.emlNormProbPct() != null) {
                jw.name("normProbabilityPct").value(roundTwoDecimals(rec.emlNormProbPct()));
            }
            if (rec.emlNonEmittingProbPct() != null) {
                jw.name("nonEmittingProbabilityPct").value(roundTwoDecimals(rec.emlNonEmittingProbPct()));
            }
            if (rec.emlThreatProbPct() != null) {
                jw.name("threatProbabilityPct").value(roundTwoDecimals(rec.emlThreatProbPct()));
            }
            if (rec.emlVehicleClass() != null) {
                jw.name("vehicleClass").value(rec.emlVehicleClass());
            }
            if (rec.emlVehicleLengthMeters() != null) {
                jw.name("vehicleLengthMeters").value(roundTwoDecimals(rec.emlVehicleLengthMeters()));
            }
            jw.endObject();
        }
        jw.name("filePaths").beginArray();
        for (String fp : rec.filePaths()) {
            jw.value(fp);
        }
        jw.endArray();
        if (rec.submissionMode() != null && !rec.submissionMode().isBlank()) {
            jw.name("submissionMode").value(rec.submissionMode());
        }
        if (rec.bulkBatchId() != null && !rec.bulkBatchId().isBlank()) {
            jw.name("bulkBatchId").value(rec.bulkBatchId());
        }
        if (rec.bulkBatchSize() != null) {
            jw.name("bulkBatchSize").value(rec.bulkBatchSize());
        }
        if (rec.dwellSec() != null) {
            jw.name("dwellSec").value(roundTwoDecimals(rec.dwellSec()));
        }
        jw.endObject();
    }

    private void writeXlsxStreaming(
            String nodeId,
            String scopeLine,
            List<String> targetLanes,
            Map<String, String> laneFriendlyNames
    ) throws IOException {
        List<String> headers = detailsColumnHeaders();
        List<Double> widths = List.of(
                18.0, 28.0, 10.0, 22.0, 15.0, 14.0, 30.0, 18.0,
                22.0, 20.0, 16.0, 20.0, 42.0, 15.0, 16.0,
                16.0, 20.0, 16.0, 32.0, 20.0, 24.0
        );

        SummaryAccumulator acc = new SummaryAccumulator();
        try (XlsxWorkbookWriter.StreamingWorkbook workbook = XlsxWorkbookWriter.open(out)) {
            int detailSheetParts;
            try (XlsxWorkbookWriter.StreamingSheet detailSheet =
                         workbook.startSheet("Adjudication Details", headers, widths, true)) {
                for (String laneUid : targetLanes) {
                    String laneName = laneFriendlyNames.getOrDefault(laneUid, laneUid);
                    ReportDataAggregator.AdjudicationLaneSummary summary =
                            ReportDataAggregator.streamAdjudicationsForLane(
                                    module,
                                    laneUid,
                                    start,
                                    end,
                                    rec -> {
                                        String bulkBatchLabel = ReportDataAggregator.formatBulkBatchLabel(rec);
                                        detailSheet.writeRow(List.of(
                                                CellValue.text(laneName),
                                                CellValue.text(rec.laneUid()),
                                                CellValue.integer(rec.sequenceNumber()),
                                                CellValue.text(rec.timeUtcIso().isEmpty() ? rec.timeUtcDisplay() : rec.timeUtcIso()),
                                                CellValue.text(rec.username()),
                                                CellValue.integer(rec.adjudicationCode()),
                                                CellValue.text(rec.dispositionLabel()),
                                                CellValue.text(rec.dispositionGroup()),
                                                CellValue.text(rec.isotopes().isEmpty() ? "None" : String.join(", ", rec.isotopes())),
                                                CellValue.text(rec.secondaryInspectionStatus()),
                                                CellValue.text(rec.vehicleId()),
                                                CellValue.text(rec.occupancyObsId()),
                                                CellValue.text(rec.formattedSummary()),
                                                CellValue.text(rec.emlDecision().isEmpty() ? "-" : rec.emlDecision()),
                                                CellValue.text(rec.emlSourceType().isEmpty() ? "-" : rec.emlSourceType()),
                                                CellValue.decimal(rec.emlNormProbPct()),
                                                CellValue.decimal(rec.emlNonEmittingProbPct()),
                                                CellValue.decimal(rec.emlThreatProbPct()),
                                                CellValue.text(rec.filePaths().isEmpty() ? "None" : String.join(", ", rec.filePaths())),
                                                CellValue.text(rec.submissionMode() == null || rec.submissionMode().isBlank() ? "-" : rec.submissionMode()),
                                                CellValue.text(bulkBatchLabel.isEmpty() ? "-" : bulkBatchLabel)
                                        ));
                                    }
                            );
                    acc.merge(summary);
                }
                detailSheetParts = detailSheet.getSheetPartCount();
            }

            List<List<CellValue>> summaryRows = new ArrayList<>(List.of(
                    List.of(CellValue.text("Report Title"), CellValue.text("Adjudication Details Report")),
                    List.of(CellValue.text("Node ID"), CellValue.text(nodeId)),
                    List.of(CellValue.text("Scope"), CellValue.text(scopeLine)),
                    List.of(CellValue.text("Start (UTC)"), CellValue.text(start != null ? DateTimeFormatter.ISO_INSTANT.format(start) : "")),
                    List.of(CellValue.text("End (UTC)"), CellValue.text(end != null ? DateTimeFormatter.ISO_INSTANT.format(end) : "")),
                    List.of(CellValue.text("Configured / Selected Lanes"), CellValue.integer(targetLanes.size())),
                    List.of(CellValue.text("Total Adjudications"), CellValue.integer(acc.grandTotalRecords)),
                    List.of(CellValue.text("Real Alarms (Codes 1-2)"), CellValue.integer(acc.realAlarmCount)),
                    List.of(CellValue.text("Innocent & EML Automated"), CellValue.integer(acc.innocentOrAutoCount)),
                    List.of(CellValue.text("False Alarms (Codes 6-8)"), CellValue.integer(acc.falseAlarmCount)),
                    List.of(CellValue.text("Secondary Inspections Completed"), CellValue.integer(acc.secondaryCompletedCount)),
                    List.of(CellValue.text("Spectroscopic Secondaries"), CellValue.integer(acc.spectroscopicSecondaryCount)),
                    List.of(CellValue.text("Identified Isotopes"), CellValue.text(
                            acc.activeIsotopes.isEmpty() ? "None" : String.join(", ", acc.activeIsotopes)))
            ));
            if (detailSheetParts > 1) {
                summaryRows.add(List.of(CellValue.text("Detail Worksheets"), CellValue.integer(detailSheetParts)));
            }

            workbook.writeSheet(new XlsxWorkbookWriter.SheetSpec(
                    "Summary",
                    List.of("Metric", "Value"),
                    List.of(30.0, 48.0),
                    summaryRows,
                    false
            ));
        }
    }

    private static List<String> detailsColumnHeaders() {
        return List.of(
                "Lane Name",
                "Lane UID",
                "Record #",
                "Time (UTC)",
                "Username",
                "Disposition Code",
                "Disposition Label",
                "Disposition Group",
                "Isotopes",
                "Secondary Status",
                "Vehicle ID",
                "Occupancy Obs ID",
                "Feedback / EML Summary",
                "EML Decision",
                "EML Source Type",
                "EML NORM (%)",
                "EML Non-Emitting (%)",
                "EML Threat (%)",
                "Attached Files",
                "Submission Mode",
                "Bulk Batch"
        );
    }

    private static Map<String, String> resolveLaneNamesOnly(OSCARServiceModule module, List<String> laneUIDs) {
        Map<String, String> names = new HashMap<>();
        if (module != null && module.getParentHub() != null && module.getParentHub().getModuleRegistry() != null) {
            for (IModule<?> mod : module.getParentHub().getModuleRegistry().getLoadedModules()) {
                if (mod instanceof LaneSystem lane && lane.getUniqueIdentifier() != null && lane.getName() != null && !lane.getName().isBlank()) {
                    names.put(lane.getUniqueIdentifier().trim(), lane.getName().trim());
                }
            }
        }
        Map<String, String> out = new LinkedHashMap<>();
        if (laneUIDs != null) {
            for (String uid : laneUIDs) {
                if (uid != null && !uid.isBlank()) {
                    String trimmed = uid.trim();
                    out.put(trimmed, names.getOrDefault(trimmed, trimmed));
                }
            }
        }
        return out;
    }

    private static String formatNullableDecimal(Double value) {
        if (value == null || !Double.isFinite(value)) {
            return "";
        }
        return String.format(Locale.US, "%.2f", value);
    }

    private static double roundTwoDecimals(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
