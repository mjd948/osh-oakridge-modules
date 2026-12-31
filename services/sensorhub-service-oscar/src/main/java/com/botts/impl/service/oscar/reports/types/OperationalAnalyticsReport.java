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
import com.botts.impl.service.oscar.diagnostics.health.OperationalAnalyticsEngine;
import com.botts.impl.service.oscar.diagnostics.health.OperationalAnalyticsEngine.LaneSlaRow;
import com.botts.impl.service.oscar.diagnostics.health.OperationalAnalyticsEngine.OperationalAnalyticsSnapshot;
import com.botts.impl.service.oscar.diagnostics.health.OperationalAnalyticsEngine.SeriesBucket;
import com.botts.impl.service.oscar.diagnostics.health.OperationalAnalyticsEngine.ShiftHeatmap;
import com.botts.impl.service.oscar.diagnostics.health.OperationalAnalyticsEngine.SiteSummary;
import com.botts.impl.service.oscar.diagnostics.health.OperationalAnalyticsEngine.SpeedBin;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.BackfillStatus;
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
 * Streaming Multi-Year Operational Analytics Report supporting native vector PDF (Landscape),
 * RFC-4180 UTF-8 CSV with spreadsheet formula neutralization, structured JSON, and 5-sheet
 * OpenXML ({@code .xlsx}) workbooks ({@code Site Summary}, {@code Trend Series},
 * {@code Lane SLA & Speed}, {@code 24x7 Shift Heatmap}, {@code Speed Distribution}).
 *
 * <p>Reads exclusively from {@link SubsystemHealthManager}'s bounded hourly rollups and immutable
 * closed-month operational analytics summary cache — opens {@code 0} DuckDB sessions and runs
 * {@code 0} PostgreSQL queries.</p>
 */
public class OperationalAnalyticsReport extends Report {

    private static final Gson PRETTY_GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .serializeNulls()
            .setPrettyPrinting()
            .create();

    private final String laneUIDs;
    private final ReportFormat format;
    private final SubsystemHealthManager healthManager;
    private final TableGenerator tableGenerator;

    public OperationalAnalyticsReport(
            OutputStream out,
            Instant startTime,
            Instant endTime,
            String laneUIDs,
            ReportFormat format,
            OSCARServiceModule module
    ) {
        this(out, startTime, endTime, laneUIDs, format, module,
                module != null ? module.getSubsystemHealthManager() : null);
    }

    public OperationalAnalyticsReport(
            OutputStream out,
            Instant startTime,
            Instant endTime,
            String laneUIDs,
            ReportFormat format,
            OSCARServiceModule module,
            SubsystemHealthManager healthManager
    ) {
        super(out, startTime, endTime, module);
        this.laneUIDs = laneUIDs;
        this.format = format != null ? format : ReportFormat.PDF;
        this.healthManager = healthManager;
        this.tableGenerator = new TableGenerator();
    }

    @Override
    public void generate() throws DataStoreException {
        if (healthManager == null) {
            throw new DataStoreException("Predictive Subsystem Health manager is not initialized");
        }
        Set<String> laneFilter = parseLaneFilter(laneUIDs);
        OperationalAnalyticsSnapshot snap = healthManager.buildOperationalAnalytics(
                start, end, OperationalAnalyticsEngine.DEFAULT_WINDOW_DAYS,
                OperationalAnalyticsEngine.GRANULARITY_AUTO, laneFilter);
        try {
            switch (format) {
                case CSV -> writeCsv(snap);
                case JSON -> writeJson(snap);
                case XLSX -> writeXlsx(snap);
                case PDF -> writePdf(snap);
            }
        } catch (IOException e) {
            throw new DataStoreException("Failed to generate Operational Analytics report (" + format + ")", e);
        }
    }

    @Override
    public String getReportType() {
        return ReportCmdType.OPERATIONAL_ANALYTICS.name();
    }

    private void writePdf(OperationalAnalyticsSnapshot snap) throws IOException {
        String nodeName = healthManager.getSiteNodeName();
        String siteLabel = !nodeName.isBlank() ? nodeName : healthManager.getSiteNodeId();
        writePdfSnapshot(out, snap, siteLabel, laneUIDs, tableGenerator);
    }

    public static void writePdfSnapshot(
            OutputStream out,
            OperationalAnalyticsSnapshot snap,
            String siteLabel,
            String laneUIDs
    ) throws IOException {
        writePdfSnapshot(out, snap, siteLabel, laneUIDs, new TableGenerator());
    }

    private static void writePdfSnapshot(
            OutputStream out,
            OperationalAnalyticsSnapshot snap,
            String siteLabel,
            String laneUIDs,
            TableGenerator tableGenerator
    ) throws IOException {
        NumberFormat intFmt = NumberFormat.getIntegerInstance(Locale.US);
        SiteSummary s = snap.siteSummary();

        try (PdfDocumentBuilder pdf = new PdfDocumentBuilder(
                "Operational Analytics Report",
                siteLabel,
                PdfDocumentBuilder.Orientation.LANDSCAPE
        )) {
            String scopeLine = (laneUIDs == null || laneUIDs.isBlank() || "NONE".equalsIgnoreCase(laneUIDs))
                    ? "All Monitored Lanes (" + capitalizeGranularity(snap.granularity()) + " operational summary)"
                    : "Filtered Lanes: " + laneUIDs;
            pdf.drawReportBanner(new PdfDocumentBuilder.HeaderMetadata(
                    "Operational Analytics Report",
                    siteLabel,
                    "Multi-Year Throughput, Alarm Rates, Uptime SLA, 24x7 Shift Traffic & Speed Compliance",
                    scopeLine,
                    snap.windowStartUtc(),
                    snap.windowEndUtc()
            ));

            maybeDrawCoverageWarning(pdf, snap);

            String speedMethodLabel = formatSpeedComplianceMethodLabel(s.speedComplianceMethod());
            String speedSublabel = buildSpeedKpiSublabel(pdf, s, speedMethodLabel);
            String alarmSublabel = String.format(
                    Locale.US,
                    "%.2f%% · G:%s N:%s GN:%s",
                    s.alarmRatePct(),
                    formatCompactCount(s.gammaAlarms()),
                    formatCompactCount(s.neutronAlarms()),
                    formatCompactCount(s.gammaNeutronAlarms())
            );

            pdf.drawKpiCards(List.of(
                    new PdfDocumentBuilder.KpiCard(
                            "Total Occupancies",
                            intFmt.format(s.totalOccupancies()),
                            snap.laneCount() + " lanes · " + snap.monthsCovered() + " mo",
                            PdfDocumentBuilder.ACCENT_BLUE
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Total Alarms",
                            intFmt.format(s.totalAlarms()),
                            alarmSublabel,
                            s.totalAlarms() > 0 ? PdfDocumentBuilder.ACCENT_AMBER : PdfDocumentBuilder.ACCENT_GREEN
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "RPM Uptime SLA",
                            String.format(Locale.US, "%.3f%%", s.rpmUptimePct()),
                            intFmt.format(s.rpmDisconnects()) + " disconnects",
                            s.rpmUptimePct() >= 99.5 ? PdfDocumentBuilder.ACCENT_GREEN : PdfDocumentBuilder.ACCENT_RED
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Camera Uptime SLA",
                            String.format(Locale.US, "%.3f%%", s.cameraUptimePct()),
                            intFmt.format(s.cameraDisconnects()) + " disconnects",
                            s.cameraUptimePct() >= 99.5 ? PdfDocumentBuilder.ACCENT_SKY : PdfDocumentBuilder.ACCENT_AMBER
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Speed > 8 kph",
                            String.format(Locale.US, "%.2f%%", s.speedAbove8KphPct()),
                            speedSublabel,
                            s.speedAbove8KphPct() <= 15.0 ? PdfDocumentBuilder.ACCENT_GREEN : PdfDocumentBuilder.ACCENT_AMBER
                    )
            ));

            // Section 1: Trend Series
            pdf.drawSectionHeader(
                    "Operational Trend Series (" + snap.granularity().toUpperCase(Locale.ROOT) + ")",
                    "Aggregated from hourly lane operational rollups (UTC)",
                    85f
            );
            List<ColumnSpec> seriesCols = List.of(
                    new ColumnSpec("Period", 1.05f, Align.LEFT, true),
                    new ColumnSpec("Occupancies", 0.90f, Align.RIGHT),
                    new ColumnSpec("Gamma", 0.70f, Align.RIGHT),
                    new ColumnSpec("Neutron", 0.70f, Align.RIGHT),
                    new ColumnSpec("G+N", 0.60f, Align.RIGHT),
                    new ColumnSpec("Alarm %", 0.75f, Align.RIGHT),
                    new ColumnSpec("RPM SLA %", 0.85f, Align.RIGHT),
                    new ColumnSpec("Cam SLA %", 0.85f, Align.RIGHT),
                    new ColumnSpec(">8 kph %", 0.80f, Align.RIGHT),
                    new ColumnSpec("Modal Speed", 0.80f, Align.RIGHT)
            );
            List<List<String>> seriesRows = new ArrayList<>();
            for (SeriesBucket b : snap.series()) {
                seriesRows.add(List.of(
                        b.bucketKey(),
                        intFmt.format(b.occupancies()),
                        intFmt.format(b.gammaAlarms()),
                        intFmt.format(b.neutronAlarms()),
                        intFmt.format(b.gammaNeutronAlarms()),
                        String.format(Locale.US, "%.3f%%", b.alarmRatePct()),
                        String.format(Locale.US, "%.3f%%", b.rpmUptimePct()),
                        String.format(Locale.US, "%.3f%%", b.cameraUptimePct()),
                        String.format(Locale.US, "%.2f%%", b.speedAbove8KphPct()),
                        b.modalSpeedKph() != null ? b.modalSpeedKph() + " kph" : "-"
                ));
            }
            if (seriesRows.isEmpty()) {
                seriesRows.add(List.of("-", "0", "0", "0", "0", "0.000%", "100.000%", "100.000%", "0.00%", "-"));
            }
            tableGenerator.drawTable(pdf, seriesCols, seriesRows, false, 7.0f);

            // Section 2: Per-Lane SLA & Speed Compliance
            pdf.drawSectionHeader(
                    "Per-Lane SLA & Speed Compliance",
                    "Speed compliance excludes >100 kph photo-beam artifacts ("
                            + intFmt.format(s.speedArtifactsExcludedGt100())
                            + " excluded) · Method: " + speedMethodLabel,
                    85f
            );
            List<ColumnSpec> laneCols = List.of(
                    new ColumnSpec("Lane", 1.15f, Align.LEFT, true),
                    new ColumnSpec("Family", 0.90f, Align.LEFT),
                    new ColumnSpec("Hours", 0.60f, Align.RIGHT),
                    new ColumnSpec("Occupancies", 0.85f, Align.RIGHT),
                    new ColumnSpec("Alarms (G/N/GN)", 1.00f, Align.RIGHT),
                    new ColumnSpec("Alarm %", 0.70f, Align.RIGHT),
                    new ColumnSpec("RPM SLA %", 0.80f, Align.RIGHT),
                    new ColumnSpec("Cam SLA %", 0.80f, Align.RIGHT),
                    new ColumnSpec(">8 kph %", 0.75f, Align.RIGHT),
                    new ColumnSpec("Modal", 0.65f, Align.RIGHT)
            );
            List<List<String>> laneRows = new ArrayList<>();
            for (LaneSlaRow r : snap.lanes()) {
                laneRows.add(List.of(
                        safeStr(r.laneLabel()),
                        safeStr(r.equipmentFamily()),
                        intFmt.format(r.observedHours()),
                        intFmt.format(r.occupancies()),
                        r.gammaAlarms() + "/" + r.neutronAlarms() + "/" + r.gammaNeutronAlarms(),
                        String.format(Locale.US, "%.3f%%", r.alarmRatePct()),
                        String.format(Locale.US, "%.3f%%", r.rpmUptimePct()),
                        String.format(Locale.US, "%.3f%%", r.cameraUptimePct()),
                        String.format(Locale.US, "%.2f%%", r.speedAbove8KphPct()),
                        r.modalSpeedKph() != null ? r.modalSpeedKph() + " kph" : "-"
                ));
            }
            if (laneRows.isEmpty()) {
                laneRows.add(List.of("NONE", "-", "0", "0", "0/0/0", "0.000%", "100.000%", "100.000%", "0.00%", "-"));
            }
            tableGenerator.drawTable(pdf, laneCols, laneRows, false, 7.0f);

            // Section 3: 24x7 Shift Traffic Summary (4-hour UTC blocks)
            ShiftHeatmap hm = snap.shiftHeatmap();
            String peakDesc = hm.peakDay() != null && hm.peakHour() != null
                    ? String.format(Locale.US, "Peak UTC hour: %s %02d:00 (%s occupancies)",
                    hm.peakDay(), hm.peakHour(), intFmt.format(hm.peakHourOccupancies()))
                    : "No traffic recorded in window";
            pdf.drawSectionHeader("24x7 UTC Shift Traffic Summary", peakDesc, 80f);
            List<ColumnSpec> hmCols = List.of(
                    new ColumnSpec("Day (UTC)", 0.90f, Align.LEFT, true),
                    new ColumnSpec("00-03", 1.0f, Align.RIGHT),
                    new ColumnSpec("04-07", 1.0f, Align.RIGHT),
                    new ColumnSpec("08-11", 1.0f, Align.RIGHT),
                    new ColumnSpec("12-15", 1.0f, Align.RIGHT),
                    new ColumnSpec("16-19", 1.0f, Align.RIGHT),
                    new ColumnSpec("20-23", 1.0f, Align.RIGHT),
                    new ColumnSpec("Day Total", 1.1f, Align.RIGHT)
            );
            List<List<String>> hmRows = new ArrayList<>();
            long[][] occGrid = hm.occupanciesByDayHour();
            for (int d = 0; d < 7; d++) {
                long dayTotal = 0L;
                List<String> row = new ArrayList<>(8);
                row.add(hm.days().get(d));
                for (int blk = 0; blk < 6; blk++) {
                    long sum = 0L;
                    for (int h = blk * 4; h < blk * 4 + 4; h++) {
                        sum += occGrid[d][h];
                    }
                    dayTotal += sum;
                    row.add(intFmt.format(sum));
                }
                row.add(intFmt.format(dayTotal));
                hmRows.add(row);
            }
            tableGenerator.drawTable(pdf, hmCols, hmRows, false, 7.2f);

            pdf.finishAndSave(out);
        }
    }

    private static void maybeDrawCoverageWarning(PdfDocumentBuilder pdf, OperationalAnalyticsSnapshot snap)
            throws IOException {
        BackfillStatus bf = snap.backfill();
        String bfState = (bf != null && bf.state != null)
                ? bf.state.trim().toUpperCase(Locale.ROOT)
                : "IDLE";
        boolean backfillIncomplete = "RUNNING".equals(bfState)
                || "PAUSED".equals(bfState)
                || "FAILED".equals(bfState);
        int requestedMonths = OperationalAnalyticsEngine.countRequestedUtcMonths(
                snap.windowStartUtc(), snap.windowEndUtc());
        boolean partialCoverage = requestedMonths > 0 && snap.monthsCovered() < requestedMonths;

        if (!backfillIncomplete && !partialCoverage) {
            return;
        }

        List<SeriesBucket> series = snap.series();
        String coveredSpan = (!series.isEmpty())
                ? series.get(0).bucketKey() + " to " + series.get(series.size() - 1).bucketKey()
                : null;

        if (backfillIncomplete) {
            String titleSuffix = partialCoverage ? " — Partial Window Coverage" : "";
            String title;
            StringBuilder body = new StringBuilder();
            if ("RUNNING".equals(bfState)) {
                title = "Historical Archive Backfill In Progress" + titleSuffix;
                body.append("Historical archive backfill is currently in progress");
            } else if ("PAUSED".equals(bfState)) {
                title = "Historical Archive Backfill Paused" + titleSuffix;
                body.append("Historical archive backfill is currently paused");
            } else {
                title = "Historical Archive Backfill Incomplete" + titleSuffix;
                body.append("Historical archive backfill stopped with an error");
            }
            if (bf.monthsTotal > 0) {
                body.append(" (").append(Math.max(0, bf.monthsCompleted))
                        .append(" of ").append(bf.monthsTotal).append(" archive months indexed");
                if (bf.currentMonth != null && !bf.currentMonth.isBlank()) {
                    body.append("; currently processing ").append(bf.currentMonth.trim());
                }
                body.append(")");
            }
            body.append(". ");
            if (coveredSpan != null) {
                body.append("Data shown covers ").append(snap.monthsCovered())
                        .append(" of ").append(requestedMonths)
                        .append(" requested UTC calendar months (").append(coveredSpan).append("). ");
            } else {
                body.append("No operational rollup data is indexed yet for the requested window (0 of ")
                        .append(requestedMonths).append(" requested UTC calendar months). ");
            }
            body.append("Re-run this report after historical backfill completes for full multi-year coverage.");
            pdf.drawWarningCalloutBox(title, body.toString());
            return;
        }

        StringBuilder body = new StringBuilder();
        body.append("Operational rollup data covers ").append(snap.monthsCovered())
                .append(" of ").append(requestedMonths).append(" requested UTC calendar months");
        if (coveredSpan != null) {
            body.append(" (").append(coveredSpan).append(")");
        }
        body.append(". Earlier or unpopulated periods with no recorded lane activity are omitted.");
        pdf.drawWarningCalloutBox("Partial Window Coverage Notice", body.toString());
    }

    static String capitalizeGranularity(String granularity) {
        if (granularity == null || granularity.isBlank()) {
            return "Operational";
        }
        String lower = granularity.trim().toLowerCase(Locale.ROOT);
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    static String formatCompactCount(long value) {
        long abs = Math.abs(value);
        String sign = value < 0 ? "-" : "";
        if (abs < 1_000L) {
            return Long.toString(value);
        }
        if (abs < 1_000_000L) {
            double k = abs / 1_000.0;
            return sign + (k >= 100.0
                    ? String.format(Locale.US, "%.0fk", k)
                    : stripTrailingZeroDecimal(String.format(Locale.US, "%.1f", k)) + "k");
        }
        double m = abs / 1_000_000.0;
        return sign + (m >= 100.0
                ? String.format(Locale.US, "%.0fM", m)
                : stripTrailingZeroDecimal(String.format(Locale.US, "%.1f", m)) + "M");
    }

    private static String stripTrailingZeroDecimal(String formatted) {
        return formatted.endsWith(".0") ? formatted.substring(0, formatted.length() - 2) : formatted;
    }

    static String formatSpeedComplianceMethodLabel(String method) {
        if (method == null || method.isBlank()) {
            return "Exact sample count";
        }
        return switch (method.trim().toUpperCase(Locale.ROOT)) {
            case OperationalAnalyticsEngine.SPEED_METHOD_EXACT -> "Exact sample count";
            case OperationalAnalyticsEngine.SPEED_METHOD_MODAL -> "Hourly modal estimate";
            case OperationalAnalyticsEngine.SPEED_METHOD_MIXED -> "Mixed exact & modal";
            case "DERIVED_FROM_DURATION" -> "Derived from duration";
            default -> {
                String words = method.trim().toLowerCase(Locale.ROOT).replace('_', ' ');
                yield Character.toUpperCase(words.charAt(0)) + words.substring(1);
            }
        };
    }

    private static String formatShortSpeedMethod(String method) {
        if (method == null || method.isBlank()) {
            return "Exact";
        }
        return switch (method.trim().toUpperCase(Locale.ROOT)) {
            case OperationalAnalyticsEngine.SPEED_METHOD_EXACT -> "Exact";
            case OperationalAnalyticsEngine.SPEED_METHOD_MODAL -> "Modal est.";
            case OperationalAnalyticsEngine.SPEED_METHOD_MIXED -> "Mixed";
            case "DERIVED_FROM_DURATION" -> "Duration";
            default -> formatSpeedComplianceMethodLabel(method);
        };
    }

    private static String buildSpeedKpiSublabel(PdfDocumentBuilder pdf, SiteSummary s, String fullMethodLabel) {
        if (s.speedSamplesValid() <= 0L) {
            return "Modal: N/A · No speed data";
        }
        String modalPart = s.modalSpeedKph() != null ? s.modalSpeedKph() + " kph" : "N/A";
        String candidate = "Mode " + modalPart + " · " + fullMethodLabel;
        if (pdf.measureTextWidth(pdf.getRegularFont(), 7.2f, candidate) <= 122f) {
            return candidate;
        }
        return "Modal: " + modalPart + " · " + formatShortSpeedMethod(s.speedComplianceMethod());
    }

    private void writeCsv(OperationalAnalyticsSnapshot snap) throws IOException {
        SiteSummary s = snap.siteSummary();
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8))) {
            XlsxWorkbookWriter.writeCsvRow(writer, List.of(
                    "RecordType", "KeyOrLane", "LabelOrFamily", "ObservedHours", "Occupancies",
                    "GammaAlarms", "NeutronAlarms", "GammaNeutronAlarms", "TotalAlarms", "AlarmRatePct",
                    "RpmUptimePct", "CameraUptimePct", "SpeedSamplesValid", "SpeedAbove8KphPct",
                    "SpeedArtifactsExcludedGt100", "ModalSpeedKph", "ComplianceMethodOrMeta"
            ));
            XlsxWorkbookWriter.writeCsvRow(writer, List.of(
                    "SITE_SUMMARY",
                    XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(healthManager.getSiteNodeId()),
                    snap.granularity(),
                    String.valueOf(s.observedLaneHours()),
                    String.valueOf(s.totalOccupancies()),
                    String.valueOf(s.gammaAlarms()),
                    String.valueOf(s.neutronAlarms()),
                    String.valueOf(s.gammaNeutronAlarms()),
                    String.valueOf(s.totalAlarms()),
                    String.format(Locale.US, "%.3f", s.alarmRatePct()),
                    String.format(Locale.US, "%.3f", s.rpmUptimePct()),
                    String.format(Locale.US, "%.3f", s.cameraUptimePct()),
                    String.valueOf(s.speedSamplesValid()),
                    String.format(Locale.US, "%.2f", s.speedAbove8KphPct()),
                    String.valueOf(s.speedArtifactsExcludedGt100()),
                    s.modalSpeedKph() != null ? String.valueOf(s.modalSpeedKph()) : "",
                    s.speedComplianceMethod()
            ));
            for (SeriesBucket b : snap.series()) {
                XlsxWorkbookWriter.writeCsvRow(writer, List.of(
                        "SERIES_BUCKET",
                        b.bucketKey(),
                        b.bucketStartUtc(),
                        "",
                        String.valueOf(b.occupancies()),
                        String.valueOf(b.gammaAlarms()),
                        String.valueOf(b.neutronAlarms()),
                        String.valueOf(b.gammaNeutronAlarms()),
                        String.valueOf(b.totalAlarms()),
                        String.format(Locale.US, "%.3f", b.alarmRatePct()),
                        String.format(Locale.US, "%.3f", b.rpmUptimePct()),
                        String.format(Locale.US, "%.3f", b.cameraUptimePct()),
                        "",
                        String.format(Locale.US, "%.2f", b.speedAbove8KphPct()),
                        "",
                        b.modalSpeedKph() != null ? String.valueOf(b.modalSpeedKph()) : "",
                        ""
                ));
            }
            for (LaneSlaRow r : snap.lanes()) {
                long totalLaneAlarms = r.gammaAlarms() + r.neutronAlarms() + r.gammaNeutronAlarms();
                XlsxWorkbookWriter.writeCsvRow(writer, List.of(
                        "LANE_SLA",
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(safeStr(r.laneLabel())),
                        safeStr(r.equipmentFamily()),
                        String.valueOf(r.observedHours()),
                        String.valueOf(r.occupancies()),
                        String.valueOf(r.gammaAlarms()),
                        String.valueOf(r.neutronAlarms()),
                        String.valueOf(r.gammaNeutronAlarms()),
                        String.valueOf(totalLaneAlarms),
                        String.format(Locale.US, "%.3f", r.alarmRatePct()),
                        String.format(Locale.US, "%.3f", r.rpmUptimePct()),
                        String.format(Locale.US, "%.3f", r.cameraUptimePct()),
                        String.valueOf(r.speedSamplesValid()),
                        String.format(Locale.US, "%.2f", r.speedAbove8KphPct()),
                        String.valueOf(r.speedArtifactsExcludedGt100()),
                        r.modalSpeedKph() != null ? String.valueOf(r.modalSpeedKph()) : "",
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(safeStr(r.laneUid()))
                ));
            }
            for (SpeedBin sb : snap.speedDistribution()) {
                XlsxWorkbookWriter.writeCsvRow(writer, List.of(
                        "SPEED_BIN",
                        String.valueOf(sb.speedKph()),
                        "kph",
                        "", "", "", "", "", "", "", "", "",
                        String.valueOf(sb.sampleCount()),
                        "", "", "", ""
                ));
            }
            writer.flush();
        }
    }

    private void writeJson(OperationalAnalyticsSnapshot snap) throws IOException {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reportType", ReportCmdType.OPERATIONAL_ANALYTICS.name());
        payload.put("nodeId", healthManager.getSiteNodeId());
        payload.put("nodeName", healthManager.getSiteNodeName());
        payload.putAll(snap.toMap());
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8))) {
            PRETTY_GSON.toJson(payload, writer);
            writer.flush();
        }
    }

    private void writeXlsx(OperationalAnalyticsSnapshot snap) throws IOException {
        SiteSummary s = snap.siteSummary();

        // Sheet 1: Site Summary
        List<List<CellValue>> summaryRows = new ArrayList<>();
        summaryRows.add(List.of(CellValue.text("Report Type"), CellValue.text(ReportCmdType.OPERATIONAL_ANALYTICS.name())));
        summaryRows.add(List.of(CellValue.text("Node ID"), CellValue.text(healthManager.getSiteNodeId())));
        summaryRows.add(List.of(CellValue.text("Site Name"), CellValue.text(healthManager.getSiteNodeName())));
        summaryRows.add(List.of(CellValue.text("Window Start (UTC)"), CellValue.text(snap.windowStartUtc().toString())));
        summaryRows.add(List.of(CellValue.text("Window End (UTC)"), CellValue.text(snap.windowEndUtc().toString())));
        summaryRows.add(List.of(CellValue.text("Window Days"), CellValue.integer(snap.windowDays())));
        summaryRows.add(List.of(CellValue.text("Granularity"), CellValue.text(snap.granularity())));
        summaryRows.add(List.of(CellValue.text("Months Covered"), CellValue.integer(snap.monthsCovered())));
        summaryRows.add(List.of(CellValue.text("Lane Count"), CellValue.integer(snap.laneCount())));
        summaryRows.add(List.of(CellValue.text("Observed Lane-Hours"), CellValue.integer(s.observedLaneHours())));
        summaryRows.add(List.of(CellValue.text("Total Occupancies"), CellValue.integer(s.totalOccupancies())));
        summaryRows.add(List.of(CellValue.text("Gamma Alarms"), CellValue.integer(s.gammaAlarms())));
        summaryRows.add(List.of(CellValue.text("Neutron Alarms"), CellValue.integer(s.neutronAlarms())));
        summaryRows.add(List.of(CellValue.text("Gamma+Neutron Alarms"), CellValue.integer(s.gammaNeutronAlarms())));
        summaryRows.add(List.of(CellValue.text("Total Alarms"), CellValue.integer(s.totalAlarms())));
        summaryRows.add(List.of(CellValue.text("Overall Alarm Rate (%)"), CellValue.decimal(s.alarmRatePct())));
        summaryRows.add(List.of(CellValue.text("Gamma Alarm Rate (%)"), CellValue.decimal(s.gammaAlarmRatePct())));
        summaryRows.add(List.of(CellValue.text("Neutron Alarm Rate (%)"), CellValue.decimal(s.neutronAlarmRatePct())));
        summaryRows.add(List.of(CellValue.text("RPM Uptime SLA (%)"), CellValue.decimal(s.rpmUptimePct())));
        summaryRows.add(List.of(CellValue.text("Camera Uptime SLA (%)"), CellValue.decimal(s.cameraUptimePct())));
        summaryRows.add(List.of(CellValue.text("RPM Disconnects"), CellValue.integer(s.rpmDisconnects())));
        summaryRows.add(List.of(CellValue.text("Camera Disconnects"), CellValue.integer(s.cameraDisconnects())));
        summaryRows.add(List.of(CellValue.text("Valid Speed Samples (1..100 kph)"), CellValue.integer(s.speedSamplesValid())));
        summaryRows.add(List.of(CellValue.text("Speed Artifacts Excluded (>100 kph)"), CellValue.integer(s.speedArtifactsExcludedGt100())));
        summaryRows.add(List.of(CellValue.text("Speed Missing / Zero"), CellValue.integer(s.speedMissingOrZero())));
        summaryRows.add(List.of(CellValue.text("Speed > 8 kph Count"), CellValue.integer(s.speedAbove8KphCount())));
        summaryRows.add(List.of(CellValue.text("Speed > 8 kph (%)"), CellValue.decimal(s.speedAbove8KphPct())));
        summaryRows.add(List.of(CellValue.text("Speed Compliance Method"), CellValue.text(s.speedComplianceMethod())));
        summaryRows.add(List.of(CellValue.text("Modal Transit Speed (kph)"),
                s.modalSpeedKph() != null ? CellValue.integer(s.modalSpeedKph()) : CellValue.text("N/A")));

        // Sheet 2: Trend Series
        List<List<CellValue>> seriesRows = new ArrayList<>();
        for (SeriesBucket b : snap.series()) {
            seriesRows.add(List.of(
                    CellValue.text(b.bucketKey()),
                    CellValue.text(b.bucketStartUtc()),
                    CellValue.integer(b.occupancies()),
                    CellValue.integer(b.gammaAlarms()),
                    CellValue.integer(b.neutronAlarms()),
                    CellValue.integer(b.gammaNeutronAlarms()),
                    CellValue.integer(b.totalAlarms()),
                    CellValue.decimal(b.alarmRatePct()),
                    CellValue.decimal(b.rpmUptimePct()),
                    CellValue.decimal(b.cameraUptimePct()),
                    CellValue.decimal(b.speedAbove8KphPct()),
                    b.modalSpeedKph() != null ? CellValue.integer(b.modalSpeedKph()) : CellValue.text("N/A")
            ));
        }

        // Sheet 3: Lane SLA & Speed
        List<List<CellValue>> laneRows = new ArrayList<>();
        for (LaneSlaRow r : snap.lanes()) {
            laneRows.add(List.of(
                    CellValue.text(safeStr(r.laneLabel())),
                    CellValue.text(safeStr(r.laneUid())),
                    CellValue.text(safeStr(r.equipmentFamily())),
                    CellValue.integer(r.observedHours()),
                    CellValue.integer(r.occupancies()),
                    CellValue.integer(r.gammaAlarms()),
                    CellValue.integer(r.neutronAlarms()),
                    CellValue.integer(r.gammaNeutronAlarms()),
                    CellValue.decimal(r.alarmRatePct()),
                    CellValue.decimal(r.rpmUptimePct()),
                    CellValue.decimal(r.cameraUptimePct()),
                    CellValue.integer(r.rpmOfflineSeconds()),
                    CellValue.integer(r.cameraOfflineSeconds()),
                    CellValue.integer(r.rpmDisconnects()),
                    CellValue.integer(r.cameraDisconnects()),
                    CellValue.integer(r.speedSamplesValid()),
                    CellValue.decimal(r.speedAbove8KphPct()),
                    CellValue.integer(r.speedArtifactsExcludedGt100()),
                    r.modalSpeedKph() != null ? CellValue.integer(r.modalSpeedKph()) : CellValue.text("N/A")
            ));
        }

        // Sheet 4: 24x7 Shift Heatmap (UTC)
        List<String> hmHeaders = new ArrayList<>(25);
        List<Double> hmWidths = new ArrayList<>(25);
        hmHeaders.add("Day (UTC)");
        hmWidths.add(12.0);
        for (int h = 0; h < 24; h++) {
            hmHeaders.add(String.format(Locale.US, "%02d:00", h));
            hmWidths.add(9.0);
        }
        List<List<CellValue>> hmRows = new ArrayList<>(7);
        ShiftHeatmap hm = snap.shiftHeatmap();
        long[][] occGrid = hm.occupanciesByDayHour();
        for (int d = 0; d < 7; d++) {
            List<CellValue> row = new ArrayList<>(25);
            row.add(CellValue.text(hm.days().get(d)));
            for (int h = 0; h < 24; h++) {
                row.add(CellValue.integer(occGrid[d][h]));
            }
            hmRows.add(row);
        }

        // Sheet 5: Speed Distribution
        List<List<CellValue>> speedRows = new ArrayList<>();
        for (SpeedBin sb : snap.speedDistribution()) {
            speedRows.add(List.of(CellValue.integer(sb.speedKph()), CellValue.integer(sb.sampleCount())));
        }

        XlsxWorkbookWriter.writeWorkbook(out, List.of(
                new XlsxWorkbookWriter.SheetSpec(
                        "Site Summary",
                        List.of("Metric", "Value"),
                        List.of(36.0, 34.0),
                        summaryRows,
                        false
                ),
                new XlsxWorkbookWriter.SheetSpec(
                        "Trend Series",
                        List.of("Bucket", "Start (UTC)", "Occupancies", "Gamma Alarms", "Neutron Alarms",
                                "G+N Alarms", "Total Alarms", "Alarm Rate (%)", "RPM Uptime (%)",
                                "Camera Uptime (%)", "Speed >8 kph (%)", "Modal Speed (kph)"),
                        List.of(14.0, 22.0, 14.0, 14.0, 14.0, 12.0, 14.0, 14.0, 14.0, 16.0, 16.0, 16.0),
                        seriesRows,
                        true
                ),
                new XlsxWorkbookWriter.SheetSpec(
                        "Lane SLA & Speed",
                        List.of("Lane", "Lane UID", "Family", "Observed Hours", "Occupancies",
                                "Gamma Alarms", "Neutron Alarms", "G+N Alarms", "Alarm Rate (%)",
                                "RPM Uptime (%)", "Camera Uptime (%)", "RPM Offline (s)", "Cam Offline (s)",
                                "RPM Drops", "Cam Drops", "Valid Speeds", "Speed >8 kph (%)",
                                "Artifacts >100 kph", "Modal Speed (kph)"),
                        List.of(18.0, 30.0, 16.0, 14.0, 14.0, 14.0, 14.0, 12.0, 14.0,
                                14.0, 16.0, 15.0, 15.0, 12.0, 12.0, 14.0, 16.0, 18.0, 16.0),
                        laneRows,
                        true
                ),
                new XlsxWorkbookWriter.SheetSpec(
                        "24x7 Shift Heatmap",
                        hmHeaders,
                        hmWidths,
                        hmRows,
                        true
                ),
                new XlsxWorkbookWriter.SheetSpec(
                        "Speed Distribution",
                        List.of("Speed (kph)", "Sample Count"),
                        List.of(14.0, 16.0),
                        speedRows,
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

    private static String safeStr(String s) {
        return s != null ? s : "";
    }
}
