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
import com.botts.impl.service.oscar.diagnostics.health.PostMaintenanceVerificationEngine.MetricDelta;
import com.botts.impl.service.oscar.diagnostics.health.PostMaintenanceVerificationEngine.PostMaintenanceVerification;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthManager.ReportSnapshot;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileUnitSummary;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceAnnotation;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.reports.helpers.PdfDocumentBuilder;
import com.botts.impl.service.oscar.reports.helpers.ReportCmdType;
import com.botts.impl.service.oscar.reports.helpers.ReportFormat;
import com.botts.impl.service.oscar.reports.helpers.TableGenerator;
import com.botts.impl.service.oscar.reports.helpers.TableGenerator.Align;
import com.botts.impl.service.oscar.reports.helpers.TableGenerator.ColumnSpec;
import com.botts.impl.service.oscar.reports.helpers.XlsxWorkbookWriter;
import com.botts.impl.service.oscar.reports.helpers.XlsxWorkbookWriter.CellValue;
import com.google.gson.stream.JsonWriter;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Streaming Long-Term Subsystem Health ("Status of Health") Maintenance Report supporting
 * native vector PDF (Landscape), RFC-4180 UTF-8 CSV, streaming JSON, and multi-sheet OpenXML
 * ({@code .xlsx}) workbooks.
 *
 * <p>Reads exclusively from {@link SubsystemHealthManager}'s bounded hourly rollup shards and
 * in-memory state — opens {@code 0} DuckDB sessions and runs {@code 0} SQL queries.</p>
 */
public class SubsystemHealthReport extends Report {

    private final String laneUIDs;
    private final ReportFormat format;
    private final SubsystemHealthManager healthManager;
    private final TableGenerator tableGenerator;

    public SubsystemHealthReport(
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

    public SubsystemHealthReport(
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
        ReportSnapshot snap = healthManager.buildReportSnapshot(start, end, laneUIDs);
        Map<String, PostMaintenanceVerification> verificationsByAnnId = healthManager.evaluatePostMaintenanceVerifications();
        if (verificationsByAnnId == null) {
            verificationsByAnnId = Map.of();
        }
        try {
            switch (format) {
                case CSV -> writeCsv(snap, verificationsByAnnId);
                case JSON -> writeJson(snap, verificationsByAnnId);
                case XLSX -> writeXlsx(snap, verificationsByAnnId);
                case PDF -> writePdf(snap, verificationsByAnnId);
            }
        } catch (IOException e) {
            throw new DataStoreException("Failed to generate Subsystem Health report (" + format + ")", e);
        }
    }

    @Override
    public String getReportType() {
        return ReportCmdType.SUBSYSTEM_HEALTH.name();
    }

    private record LaneSummaryRow(
            String laneUid,
            String laneLabel,
            String equipmentFamily,
            int hoursObserved,
            double availabilityPct,
            int rpmDisconnects,
            int cameraDisconnects,
            double meanGammaBg,
            double maxDiurnalSwingPct,
            int gammaHighCount,
            int tamperTransitions,
            int occupancies,
            double gammaAlarmRatePct,
            Double modalSpeedKph
    ) {}

    private static List<LaneSummaryRow> summarizeLanes(ReportSnapshot snap) {
        List<LaneSummaryRow> rows = new ArrayList<>();
        for (Map.Entry<String, List<LaneHourRollup>> entry : snap.laneRollups().entrySet()) {
            List<LaneHourRollup> list = entry.getValue();
            if (list == null || list.isEmpty()) continue;
            LaneHourRollup latest = list.get(list.size() - 1);
            int hours = list.size();
            long offlineSec = 0L;
            int rpmDrops = 0;
            int camDrops = 0;
            double gammaSum = 0.0;
            int gammaHours = 0;
            int ghCount = 0;
            int tamperCnt = 0;
            int occs = 0;
            int gammaAlarms = 0;
            Map<Integer, Integer> speedBins = new LinkedHashMap<>();
            Map<String, List<Double>> byDay = new LinkedHashMap<>();

            for (LaneHourRollup r : list) {
                offlineSec += Math.max(0, r.rpmOfflineSeconds);
                rpmDrops += Math.max(0, r.rpmDisconnectCount);
                camDrops += Math.max(0, r.cameraDisconnectCount);
                ghCount += Math.max(0, r.gammaHighCount);
                tamperCnt += Math.max(0, r.tamperTransitionCount);
                occs += Math.max(0, r.occupancyCount);
                gammaAlarms += Math.max(0, r.gammaAlarmCount);
                if (r.gammaSampleCount > 0L && r.gammaBgMean > 0.0) {
                    gammaSum += r.gammaBgMean;
                    gammaHours++;
                    String day = (r.bucketHourUtc != null && r.bucketHourUtc.length() >= 10)
                            ? r.bucketHourUtc.substring(0, 10)
                            : SubsystemHealthModels.hourIso(r.bucketHourEpochSec).substring(0, 10);
                    byDay.computeIfAbsent(day, k -> new ArrayList<>()).add(r.gammaBgMean);
                }
                if (r.speedModeKph != null && r.speedModeKph > 0.0 && r.speedModeKph <= 100.0 && r.speedSampleCount > 0) {
                    speedBins.merge((int) Math.round(r.speedModeKph), r.speedSampleCount, Integer::sum);
                }
            }

            double avail = hours > 0 ? Math.max(0.0, 100.0 * (1.0 - (offlineSec / (hours * 3600.0)))) : 100.0;
            double meanGamma = gammaHours > 0 ? gammaSum / gammaHours : 0.0;
            double maxSwing = 0.0;
            for (List<Double> vals : byDay.values()) {
                if (vals.size() < 4) continue;
                double m = vals.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
                double mx = vals.stream().mapToDouble(Double::doubleValue).max().orElse(0.0);
                if (m > 0.0) {
                    double sw = ((mx - m) / m) * 100.0;
                    if (sw > maxSwing) maxSwing = sw;
                }
            }
            double alarmRate = occs > 0 ? (100.0 * gammaAlarms) / occs : 0.0;
            Double modeSpeed = speedBins.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .map(e -> e.getKey().doubleValue())
                    .orElse(null);

            rows.add(new LaneSummaryRow(
                    entry.getKey(),
                    latest.laneLabel != null ? latest.laneLabel : entry.getKey(),
                    latest.equipmentFamily != null ? latest.equipmentFamily : "GENERIC_RPM",
                    hours,
                    SubsystemHealthModels.round2(avail),
                    rpmDrops,
                    camDrops,
                    SubsystemHealthModels.round1(meanGamma),
                    SubsystemHealthModels.round1(maxSwing),
                    ghCount,
                    tamperCnt,
                    occs,
                    SubsystemHealthModels.round2(alarmRate),
                    modeSpeed
            ));
        }
        return rows;
    }

    private void writePdf(
            ReportSnapshot snap,
            Map<String, PostMaintenanceVerification> verificationsByAnnId
    ) throws IOException {
        NumberFormat intFmt = NumberFormat.getIntegerInstance(Locale.US);
        String siteLabel = (snap.nodeName() != null && !snap.nodeName().isBlank())
                ? snap.nodeName().trim() : snap.nodeId();
        List<DiagnosticIndicator> indicators = snap.evaluation().indicators();
        long activeCount = indicators.stream().filter(i -> IndicatorState.ACTIVE.name().equals(i.state)).count();
        long criticalCount = indicators.stream()
                .filter(i -> IndicatorState.ACTIVE.name().equals(i.state) && Severity.CRITICAL.name().equals(i.severity))
                .count();
        long resolvedCount = indicators.stream().filter(i -> IndicatorState.RESOLVED.name().equals(i.state)).count();
        List<LaneSummaryRow> laneRows = summarizeLanes(snap);

        try (PdfDocumentBuilder pdf = new PdfDocumentBuilder(
                "Subsystem Health Maintenance Report",
                siteLabel,
                PdfDocumentBuilder.Orientation.LANDSCAPE
        )) {
            String scopeLine = (laneUIDs == null || laneUIDs.isBlank() || "NONE".equalsIgnoreCase(laneUIDs))
                    ? "All Monitored Lanes, Mobile Units & Host Infrastructure"
                    : "Filtered Scope: " + laneUIDs;
            pdf.drawReportBanner(new PdfDocumentBuilder.HeaderMetadata(
                    "Subsystem Health Maintenance Report",
                    siteLabel,
                    "Long-Term Predictive Status of Health (Evidence-First Diagnostics)",
                    scopeLine,
                    snap.startUtc(),
                    snap.endUtc()
            ));

            pdf.drawKpiCards(List.of(
                    new PdfDocumentBuilder.KpiCard(
                            "Active DTCs",
                            intFmt.format(activeCount),
                            criticalCount + " critical",
                            criticalCount > 0 ? PdfDocumentBuilder.ACCENT_RED : PdfDocumentBuilder.ACCENT_AMBER
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Resolved DTCs",
                            intFmt.format(resolvedCount),
                            indicators.size() + " total tracked",
                            PdfDocumentBuilder.ACCENT_GREEN
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Monitored Lanes",
                            intFmt.format(laneRows.size()),
                            "Peer mode: " + snap.evaluation().peerBaseline().peerMode(),
                            PdfDocumentBuilder.ACCENT_BLUE
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Mobile Units",
                            intFmt.format(snap.evaluation().mobileUnits().size()),
                            "Spectroscopic fleet",
                            PdfDocumentBuilder.ACCENT_SKY
                    ),
                    new PdfDocumentBuilder.KpiCard(
                            "Service Annotations",
                            intFmt.format(snap.annotations().size()),
                            "Logged maintenance actions",
                            PdfDocumentBuilder.ACCENT_PURPLE
                    )
            ));

            // Section 1: Active & Resolved Diagnostic Trouble Codes
            pdf.drawSectionHeader(
                    "Diagnostic Trouble Codes & Equipment Advisor Checks",
                    "Evidence-first observations, possible causes, and modular per-driver recommended checks",
                    85f
            );
            List<ColumnSpec> dtcCols = List.of(
                    new ColumnSpec("DTC Code", 1.15f, Align.LEFT, true),
                    new ColumnSpec("State / Severity", 0.90f, Align.LEFT),
                    new ColumnSpec("Target / Advisor", 1.15f, Align.LEFT),
                    new ColumnSpec("Observed Telemetry", 2.30f, Align.LEFT),
                    new ColumnSpec("Recommended Checks & Tags", 2.70f, Align.LEFT)
            );
            List<List<String>> dtcRows = new ArrayList<>();
            for (DiagnosticIndicator ind : indicators) {
                String checks = ind.recommendedChecks != null && !ind.recommendedChecks.isEmpty()
                        ? String.join(" | ", ind.recommendedChecks)
                        : "-";
                if (ind.referenceTags != null && !ind.referenceTags.isEmpty()) {
                    checks += " [" + String.join(", ", ind.referenceTags) + "]";
                }
                dtcRows.add(List.of(
                        safeStr(ind.dtcCode),
                        safeStr(ind.state) + "\n" + safeStr(ind.severity),
                        safeStr(ind.targetLabel) + "\n(" + safeStr(ind.advisorId) + ")",
                        safeStr(ind.observedText),
                        checks
                ));
            }
            if (dtcRows.isEmpty()) {
                dtcRows.add(List.of("NONE", "OK", "All Subsystems", "No active or historical diagnostic anomalies recorded in this window.", "Continue standard preventive maintenance."));
            }
            tableGenerator.drawTable(pdf, dtcCols, dtcRows, false, 7.2f);

            // Section 2: Lane Availability, Diurnal Swing & Speed Summary
            if (!laneRows.isEmpty()) {
                pdf.drawSectionHeader(
                        "Lane Uptime, Flapping, Diurnal Swing & Operational Metrics",
                        "Aggregated from O(1) bounded hourly rollups (zero DuckDB scans)",
                        85f
                );
                List<ColumnSpec> lCols = List.of(
                        new ColumnSpec("Lane", 1.10f, Align.LEFT, true),
                        new ColumnSpec("Family", 0.95f, Align.LEFT),
                        new ColumnSpec("Hours", 0.55f, Align.RIGHT),
                        new ColumnSpec("Avail %", 0.70f, Align.RIGHT),
                        new ColumnSpec("RPM / Cam Drops", 0.90f, Align.RIGHT),
                        new ColumnSpec("Gamma BG (cps)", 0.95f, Align.RIGHT),
                        new ColumnSpec("Max Diurnal %", 0.90f, Align.RIGHT),
                        new ColumnSpec("GH / Tampers", 0.85f, Align.RIGHT),
                        new ColumnSpec("Gamma Alarm %", 0.90f, Align.RIGHT),
                        new ColumnSpec("Modal Speed", 0.80f, Align.RIGHT)
                );
                List<List<String>> lData = new ArrayList<>();
                for (LaneSummaryRow r : laneRows) {
                    lData.add(List.of(
                            r.laneLabel(),
                            r.equipmentFamily(),
                            intFmt.format(r.hoursObserved()),
                            String.format(Locale.US, "%.2f%%", r.availabilityPct()),
                            r.rpmDisconnects() + " / " + r.cameraDisconnects(),
                            String.format(Locale.US, "%.1f", r.meanGammaBg()),
                            String.format(Locale.US, "%.1f%%", r.maxDiurnalSwingPct()),
                            r.gammaHighCount() + " / " + r.tamperTransitions(),
                            String.format(Locale.US, "%.2f%%", r.gammaAlarmRatePct()),
                            r.modalSpeedKph() != null ? String.format(Locale.US, "%.0f kph", r.modalSpeedKph()) : "<none>"
                    ));
                }
                tableGenerator.drawTable(pdf, lCols, lData, false, 7.2f);
            }

            // Section 3: Mobile Units & Host/UPS Summary
            if (!snap.evaluation().mobileUnits().isEmpty()) {
                pdf.drawSectionHeader("Mobile Spectroscopic Units", "Battery runtime, stabilization p95, K-40 drift, and FWHM health", 85f);
                List<ColumnSpec> mCols = List.of(
                        new ColumnSpec("Unit", 1.3f, Align.LEFT, true),
                        new ColumnSpec("Model", 0.9f, Align.LEFT),
                        new ColumnSpec("Status", 0.9f, Align.LEFT),
                        new ColumnSpec("Runtime (min)", 0.95f, Align.RIGHT),
                        new ColumnSpec("Stab p95 (s)", 0.95f, Align.RIGHT),
                        new ColumnSpec("K-40 Drift %", 0.95f, Align.RIGHT),
                        new ColumnSpec("FWHM %", 0.85f, Align.RIGHT),
                        new ColumnSpec("RTC Skew (s)", 0.95f, Align.RIGHT)
                );
                List<List<String>> mData = new ArrayList<>();
                for (MobileUnitSummary mu : snap.evaluation().mobileUnits()) {
                    mData.add(List.of(
                            safeStr(mu.label()),
                            safeStr(mu.deviceModel()),
                            safeStr(mu.status()),
                            fmtNullable(mu.estimatedFullRuntimeMin(), "%.0f"),
                            fmtNullable(mu.coldStartStabP95Sec(), "%.0f"),
                            fmtNullable(mu.k40PeakDriftPct(), "%.2f"),
                            fmtNullable(mu.energyResolutionFwhmPct(), "%.2f"),
                            fmtNullable(mu.rtcClockSkewMaxSec(), "%.1f")
                    ));
                }
                tableGenerator.drawTable(pdf, mCols, mData, false, 7.2f);
            }

            // Section 4: Host SMART, UPS & Service Annotations
            pdf.drawSectionHeader("Host Infrastructure, UPS & Technician Service Annotations", "Read-only host telemetry and operator maintenance log", 85f);
            List<ColumnSpec> aCols = List.of(
                    new ColumnSpec("Service Time (UTC)", 1.35f, Align.LEFT, true),
                    new ColumnSpec("Scope / Target", 1.35f, Align.LEFT),
                    new ColumnSpec("Category", 1.15f, Align.LEFT),
                    new ColumnSpec("Author", 0.95f, Align.LEFT),
                    new ColumnSpec("Summary", 3.40f, Align.LEFT)
            );
            List<List<String>> aData = new ArrayList<>();
            for (ServiceAnnotation ann : snap.annotations()) {
                aData.add(List.of(
                        safeStr(ann.serviceTimeUtc),
                        safeStr(ann.scopeType) + " / " + safeStr(ann.targetLabel),
                        safeStr(ann.category),
                        safeStr(ann.author),
                        safeStr(ann.summary)
                ));
            }
            if (aData.isEmpty()) {
                aData.add(List.of("-", "SITE", "INFO", "-", "No technician service annotations recorded."));
            }
            tableGenerator.drawTable(pdf, aCols, aData, false, 7.2f);

            // Section 5: Post-Maintenance Verification (Before vs. After Service)
            pdf.drawSectionHeader(
                    "Post-Maintenance Verification (Before vs. After Service)",
                    "Automated 7-day pre-service vs. post-service rollup deltas per service annotation (zero DuckDB)",
                    85f
            );
            List<ColumnSpec> vCols = List.of(
                    new ColumnSpec("Service Time (UTC)", 1.15f, Align.LEFT, true),
                    new ColumnSpec("Scope / Target", 1.15f, Align.LEFT),
                    new ColumnSpec("Status", 1.15f, Align.LEFT),
                    new ColumnSpec("Primary Metric", 1.25f, Align.LEFT),
                    new ColumnSpec("Pre -> Post (Delta)", 1.35f, Align.RIGHT),
                    new ColumnSpec("Summary & Escalation", 2.15f, Align.LEFT)
            );
            List<List<String>> vData = new ArrayList<>();
            for (ServiceAnnotation ann : snap.annotations()) {
                PostMaintenanceVerification v = ann.annotationId != null
                        ? verificationsByAnnId.get(ann.annotationId) : null;
                if (v == null) {
                    continue;
                }
                String metricLabel = (v.primaryMetricLabel() != null && !v.primaryMetricLabel().isBlank())
                        ? v.primaryMetricLabel()
                        : (v.primaryMetricKey() != null ? v.primaryMetricKey() : "-");
                String deltaStr = "-";
                if (v.preValue() != null && v.postValue() != null) {
                    String unitSuffix = (v.unit() != null && !v.unit().isBlank()) ? " " + v.unit() : "";
                    String pctStr = v.deltaPct() != null
                            ? String.format(Locale.US, " (%+.1f%%)", v.deltaPct()) : "";
                    deltaStr = String.format(Locale.US, "%.2f -> %.2f%s%s",
                            v.preValue(), v.postValue(), unitSuffix, pctStr);
                }
                String statusLine = safeStr(v.status()) + (v.escalateRecommended() ? "\n[ESCALATE]" : "");
                String summaryLine = safeStr(v.summary())
                        + String.format(Locale.US, " [pre=%dh, post=%dh, %.1fd elapsed]",
                        v.preWindowHours(), v.postWindowHours(), v.daysElapsedSinceService());
                vData.add(List.of(
                        safeStr(ann.serviceTimeUtc),
                        safeStr(ann.scopeType) + " / " + safeStr(ann.targetLabel),
                        statusLine,
                        metricLabel,
                        deltaStr,
                        summaryLine
                ));
            }
            if (vData.isEmpty()) {
                vData.add(List.of(
                        "-", "SITE", "NONE", "-", "-",
                        "No technician service annotations recorded for post-maintenance verification."
                ));
            }
            tableGenerator.drawTable(pdf, vCols, vData, false, 7.2f);

            pdf.finishAndSave(out);
        }
    }

    private void writeCsv(
            ReportSnapshot snap,
            Map<String, PostMaintenanceVerification> verificationsByAnnId
    ) throws IOException {
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8))) {
            writeCsvRow(writer, List.of(
                    "RecordType", "CodeOrLane", "StateOrFamily", "SeverityOrStatus", "Target",
                    "AdvisorOrMetric", "ObservedOrDetails", "RecommendedChecks", "ReferenceTags", "TimestampUtc"
            ));
            for (DiagnosticIndicator ind : snap.evaluation().indicators()) {
                writeCsvRow(writer, List.of(
                        "DTC",
                        safeStr(ind.dtcCode),
                        safeStr(ind.state),
                        safeStr(ind.severity),
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(safeStr(ind.targetLabel)),
                        safeStr(ind.advisorId),
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(safeStr(ind.observedText)),
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(
                                ind.recommendedChecks != null ? String.join("; ", ind.recommendedChecks) : ""),
                        ind.referenceTags != null ? String.join("; ", ind.referenceTags) : "",
                        safeStr(ind.lastSeenAt)
                ));
            }
            for (LaneSummaryRow r : summarizeLanes(snap)) {
                writeCsvRow(writer, List.of(
                        "LANE_SUMMARY",
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(r.laneLabel()),
                        r.equipmentFamily(),
                        String.format(Locale.US, "Avail=%.2f%%", r.availabilityPct()),
                        r.laneUid(),
                        String.format(Locale.US, "Diurnal=%.1f%%;AlarmRate=%.2f%%", r.maxDiurnalSwingPct(), r.gammaAlarmRatePct()),
                        String.format(Locale.US, "Hours=%d;RpmDrops=%d;CamDrops=%d;GH=%d;Tampers=%d;ModalSpeed=%s",
                                r.hoursObserved(), r.rpmDisconnects(), r.cameraDisconnects(),
                                r.gammaHighCount(), r.tamperTransitions(),
                                r.modalSpeedKph() != null ? r.modalSpeedKph() + "kph" : "<none>"),
                        "",
                        "",
                        snap.endUtc().toString()
                ));
            }
            for (ServiceAnnotation ann : snap.annotations()) {
                writeCsvRow(writer, List.of(
                        "SERVICE_ANNOTATION",
                        safeStr(ann.category),
                        safeStr(ann.scopeType),
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(safeStr(ann.author)),
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(safeStr(ann.targetLabel)),
                        safeStr(ann.targetUid),
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(safeStr(ann.summary)),
                        "",
                        "",
                        safeStr(ann.serviceTimeUtc)
                ));
            }
            for (ServiceAnnotation ann : snap.annotations()) {
                PostMaintenanceVerification v = ann.annotationId != null
                        ? verificationsByAnnId.get(ann.annotationId) : null;
                if (v == null) {
                    continue;
                }
                String outcomeFlag = v.escalateRecommended()
                        ? "ESCALATE"
                        : (v.improved() ? "IMPROVED" : "TRACKING");
                String details = String.format(
                        Locale.US,
                        "Pre=%s;Post=%s;DeltaPct=%s;Unit=%s;PreHours=%d;PostHours=%d;DaysElapsed=%.2f",
                        fmtNullable(v.preValue(), "%.2f"),
                        fmtNullable(v.postValue(), "%.2f"),
                        fmtNullable(v.deltaPct(), "%+.2f%%"),
                        safeStr(v.unit()),
                        v.preWindowHours(),
                        v.postWindowHours(),
                        v.daysElapsedSinceService()
                );
                writeCsvRow(writer, List.of(
                        "POST_MAINTENANCE_VERIFICATION",
                        safeStr(v.status()),
                        safeStr(ann.scopeType),
                        outcomeFlag,
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(safeStr(ann.targetLabel)),
                        safeStr(v.primaryMetricKey()),
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(details),
                        XlsxWorkbookWriter.guardSpreadsheetFormulaPrefix(safeStr(v.summary())),
                        safeStr(ann.annotationId),
                        safeStr(ann.serviceTimeUtc)
                ));
            }
            writer.flush();
        }
    }

    private void writeJson(
            ReportSnapshot snap,
            Map<String, PostMaintenanceVerification> verificationsByAnnId
    ) throws IOException {
        try (JsonWriter jw = new JsonWriter(new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8)))) {
            jw.setIndent("  ");
            jw.setHtmlSafe(false);
            jw.beginObject();
            jw.name("schemaVersion").value(1);
            jw.name("reportType").value(ReportCmdType.SUBSYSTEM_HEALTH.name());
            jw.name("generatedAt").value(snap.generatedAt().toString());
            jw.name("nodeId").value(snap.nodeId());
            jw.name("nodeName").value(snap.nodeName());
            jw.name("startUtc").value(snap.startUtc().toString());
            jw.name("endUtc").value(snap.endUtc().toString());
            jw.name("peerMode").value(snap.evaluation().peerBaseline().peerMode());

            jw.name("indicators").beginArray();
            for (DiagnosticIndicator ind : snap.evaluation().indicators()) {
                jw.beginObject();
                jw.name("indicatorId").value(ind.indicatorId);
                jw.name("dtcCode").value(ind.dtcCode);
                jw.name("domain").value(ind.domain);
                jw.name("severity").value(ind.severity);
                jw.name("state").value(ind.state);
                jw.name("targetUid").value(ind.targetUid);
                jw.name("targetLabel").value(ind.targetLabel);
                jw.name("advisorId").value(ind.advisorId);
                jw.name("observedText").value(ind.observedText);
                jw.name("operatorImpact").value(ind.operatorImpact);
                jw.name("possibleCauses").beginArray();
                if (ind.possibleCauses != null) for (String s : ind.possibleCauses) jw.value(s);
                jw.endArray();
                jw.name("recommendedChecks").beginArray();
                if (ind.recommendedChecks != null) for (String s : ind.recommendedChecks) jw.value(s);
                jw.endArray();
                jw.name("referenceTags").beginArray();
                if (ind.referenceTags != null) for (String s : ind.referenceTags) jw.value(s);
                jw.endArray();
                jw.name("firstSeenAt").value(ind.firstSeenAt);
                jw.name("lastSeenAt").value(ind.lastSeenAt);
                jw.name("resolvedAt").value(ind.resolvedAt);
                jw.endObject();
            }
            jw.endArray();

            jw.name("laneSummaries").beginArray();
            for (LaneSummaryRow r : summarizeLanes(snap)) {
                jw.beginObject();
                jw.name("laneUid").value(r.laneUid());
                jw.name("laneLabel").value(r.laneLabel());
                jw.name("equipmentFamily").value(r.equipmentFamily());
                jw.name("hoursObserved").value(r.hoursObserved());
                jw.name("availabilityPct").value(r.availabilityPct());
                jw.name("rpmDisconnects").value(r.rpmDisconnects());
                jw.name("cameraDisconnects").value(r.cameraDisconnects());
                jw.name("meanGammaBg").value(r.meanGammaBg());
                jw.name("maxDiurnalSwingPct").value(r.maxDiurnalSwingPct());
                jw.name("gammaHighCount").value(r.gammaHighCount());
                jw.name("tamperTransitions").value(r.tamperTransitions());
                jw.name("occupancies").value(r.occupancies());
                jw.name("gammaAlarmRatePct").value(r.gammaAlarmRatePct());
                if (r.modalSpeedKph() != null) jw.name("modalSpeedKph").value(r.modalSpeedKph());
                else jw.name("modalSpeedKph").nullValue();
                jw.endObject();
            }
            jw.endArray();

            jw.name("mobileUnits").beginArray();
            for (MobileUnitSummary mu : snap.evaluation().mobileUnits()) {
                jw.beginObject();
                jw.name("deviceUid").value(mu.deviceUid());
                jw.name("label").value(mu.label());
                jw.name("deviceModel").value(mu.deviceModel());
                jw.name("status").value(mu.status());
                if (mu.estimatedFullRuntimeMin() != null) jw.name("estimatedFullRuntimeMin").value(mu.estimatedFullRuntimeMin());
                if (mu.coldStartStabP95Sec() != null) jw.name("coldStartStabP95Sec").value(mu.coldStartStabP95Sec());
                if (mu.k40PeakDriftPct() != null) jw.name("k40PeakDriftPct").value(mu.k40PeakDriftPct());
                if (mu.energyResolutionFwhmPct() != null) jw.name("energyResolutionFwhmPct").value(mu.energyResolutionFwhmPct());
                jw.endObject();
            }
            jw.endArray();

            jw.name("hostSummary").beginObject();
            jw.name("configured").value(snap.hostStatus() != null && snap.hostStatus().configured());
            jw.name("upsStatus").value(snap.upsStatus() != null ? snap.upsStatus().status() : "UNCONFIGURED");
            if (snap.hostStatus() != null && snap.hostStatus().nvmeWearPctUsed() != null) {
                jw.name("nvmeWearPctUsed").value(snap.hostStatus().nvmeWearPctUsed());
            }
            if (snap.hostStatus() != null && snap.hostStatus().diskUsedPct() != null) {
                jw.name("diskUsedPct").value(snap.hostStatus().diskUsedPct());
            }
            if (snap.evaluation().projectedDaysTo85PctDisk() != null) {
                jw.name("projectedDaysTo85PctDisk").value(snap.evaluation().projectedDaysTo85PctDisk());
            }
            jw.endObject();

            jw.name("serviceAnnotations").beginArray();
            for (ServiceAnnotation ann : snap.annotations()) {
                jw.beginObject();
                jw.name("annotationId").value(ann.annotationId);
                jw.name("scopeType").value(ann.scopeType);
                jw.name("targetUid").value(ann.targetUid);
                jw.name("targetLabel").value(ann.targetLabel);
                jw.name("serviceTimeUtc").value(ann.serviceTimeUtc);
                jw.name("category").value(ann.category);
                jw.name("summary").value(ann.summary);
                jw.name("author").value(ann.author);
                PostMaintenanceVerification v = ann.annotationId != null
                        ? verificationsByAnnId.get(ann.annotationId) : null;
                if (v != null) {
                    jw.name("verification");
                    writeVerificationJson(jw, v, null);
                }
                jw.endObject();
            }
            jw.endArray();

            jw.name("postMaintenanceVerifications").beginArray();
            for (ServiceAnnotation ann : snap.annotations()) {
                PostMaintenanceVerification v = ann.annotationId != null
                        ? verificationsByAnnId.get(ann.annotationId) : null;
                if (v != null) {
                    writeVerificationJson(jw, v, ann);
                }
            }
            jw.endArray();

            jw.endObject();
            jw.flush();
        }
    }

    private static void writeVerificationJson(
            JsonWriter jw,
            PostMaintenanceVerification v,
            ServiceAnnotation ann
    ) throws IOException {
        jw.beginObject();
        jw.name("annotationId").value(v.annotationId());
        if (ann != null) {
            jw.name("serviceTimeUtc").value(ann.serviceTimeUtc);
            jw.name("scopeType").value(ann.scopeType);
            jw.name("targetUid").value(ann.targetUid);
            jw.name("targetLabel").value(ann.targetLabel);
            jw.name("category").value(ann.category);
            jw.name("annotationSummary").value(ann.summary);
        }
        jw.name("status").value(v.status());
        jw.name("preWindowHours").value(v.preWindowHours());
        jw.name("postWindowHours").value(v.postWindowHours());
        jw.name("daysElapsedSinceService").value(SubsystemHealthModels.round2(v.daysElapsedSinceService()));
        if (v.primaryMetricKey() != null) jw.name("primaryMetricKey").value(v.primaryMetricKey());
        else jw.name("primaryMetricKey").nullValue();
        if (v.primaryMetricLabel() != null) jw.name("primaryMetricLabel").value(v.primaryMetricLabel());
        else jw.name("primaryMetricLabel").nullValue();
        if (v.preValue() != null) jw.name("preValue").value(v.preValue());
        else jw.name("preValue").nullValue();
        if (v.postValue() != null) jw.name("postValue").value(v.postValue());
        else jw.name("postValue").nullValue();
        if (v.deltaPct() != null) jw.name("deltaPct").value(v.deltaPct());
        else jw.name("deltaPct").nullValue();
        if (v.unit() != null) jw.name("unit").value(v.unit());
        else jw.name("unit").nullValue();
        jw.name("improved").value(v.improved());
        jw.name("escalateRecommended").value(v.escalateRecommended());
        jw.name("summary").value(v.summary());
        jw.name("metricDeltas").beginArray();
        if (v.metricDeltas() != null) {
            for (MetricDelta md : v.metricDeltas()) {
                jw.beginObject();
                jw.name("metricKey").value(md.metricKey());
                jw.name("label").value(md.label());
                jw.name("unit").value(md.unit());
                jw.name("higherIsBetter").value(md.higherIsBetter());
                jw.name("preValue").value(md.preValue());
                jw.name("postValue").value(md.postValue());
                jw.name("deltaAbsolute").value(md.deltaAbsolute());
                jw.name("deltaPct").value(md.deltaPct());
                jw.name("outcome").value(md.outcome());
                jw.endObject();
            }
        }
        jw.endArray();
        jw.endObject();
    }

    private void writeXlsx(
            ReportSnapshot snap,
            Map<String, PostMaintenanceVerification> verificationsByAnnId
    ) throws IOException {
        List<List<CellValue>> dtcRows = new ArrayList<>();
        for (DiagnosticIndicator ind : snap.evaluation().indicators()) {
            dtcRows.add(List.of(
                    CellValue.text(safeStr(ind.dtcCode)),
                    CellValue.text(safeStr(ind.state)),
                    CellValue.text(safeStr(ind.severity)),
                    CellValue.text(safeStr(ind.domain)),
                    CellValue.text(safeStr(ind.targetLabel)),
                    CellValue.text(safeStr(ind.advisorId)),
                    CellValue.text(safeStr(ind.observedText)),
                    CellValue.text(ind.recommendedChecks != null ? String.join(" | ", ind.recommendedChecks) : ""),
                    CellValue.text(ind.referenceTags != null ? String.join(", ", ind.referenceTags) : ""),
                    CellValue.text(safeStr(ind.lastSeenAt))
            ));
        }

        List<List<CellValue>> laneRows = new ArrayList<>();
        for (LaneSummaryRow r : summarizeLanes(snap)) {
            laneRows.add(List.of(
                    CellValue.text(r.laneLabel()),
                    CellValue.text(r.laneUid()),
                    CellValue.text(r.equipmentFamily()),
                    CellValue.integer(r.hoursObserved()),
                    CellValue.decimal(r.availabilityPct()),
                    CellValue.integer(r.rpmDisconnects()),
                    CellValue.integer(r.cameraDisconnects()),
                    CellValue.decimal(r.meanGammaBg()),
                    CellValue.decimal(r.maxDiurnalSwingPct()),
                    CellValue.integer(r.gammaHighCount()),
                    CellValue.integer(r.tamperTransitions()),
                    CellValue.integer(r.occupancies()),
                    CellValue.decimal(r.gammaAlarmRatePct()),
                    CellValue.decimal(r.modalSpeedKph())
            ));
        }

        List<List<CellValue>> mobileRows = new ArrayList<>();
        for (MobileUnitSummary mu : snap.evaluation().mobileUnits()) {
            mobileRows.add(List.of(
                    CellValue.text(safeStr(mu.label())),
                    CellValue.text(safeStr(mu.deviceModel())),
                    CellValue.text(safeStr(mu.status())),
                    CellValue.decimal(mu.estimatedFullRuntimeMin()),
                    CellValue.decimal(mu.coldStartStabP95Sec()),
                    CellValue.decimal(mu.k40PeakDriftPct()),
                    CellValue.decimal(mu.energyResolutionFwhmPct()),
                    CellValue.decimal(mu.rtcClockSkewMaxSec())
            ));
        }

        List<List<CellValue>> hostRows = new ArrayList<>();
        hostRows.add(List.of(CellValue.text("Node ID"), CellValue.text(snap.nodeId())));
        hostRows.add(List.of(CellValue.text("Host Health Configured"), CellValue.text(String.valueOf(snap.hostStatus() != null && snap.hostStatus().configured()))));
        hostRows.add(List.of(CellValue.text("UPS Status"), CellValue.text(snap.upsStatus() != null ? snap.upsStatus().status() : "UNCONFIGURED")));
        hostRows.add(List.of(CellValue.text("NVMe Wear (%)"), CellValue.decimal(snap.hostStatus() != null ? snap.hostStatus().nvmeWearPctUsed() : null)));
        hostRows.add(List.of(CellValue.text("Disk Used (%)"), CellValue.decimal(snap.hostStatus() != null ? snap.hostStatus().diskUsedPct() : null)));
        hostRows.add(List.of(CellValue.text("Projected Days to 85% Disk"), CellValue.decimal(snap.evaluation().projectedDaysTo85PctDisk())));
        hostRows.add(List.of(CellValue.text("TLS Cert Days Remaining"), CellValue.text(
                snap.tlsStatus() != null && snap.tlsStatus().available() ? String.valueOf(snap.tlsStatus().daysRemaining()) : "-")));

        List<List<CellValue>> annRows = new ArrayList<>();
        List<List<CellValue>> verificationRows = new ArrayList<>();
        for (ServiceAnnotation ann : snap.annotations()) {
            annRows.add(List.of(
                    CellValue.text(safeStr(ann.serviceTimeUtc)),
                    CellValue.text(safeStr(ann.scopeType)),
                    CellValue.text(safeStr(ann.targetLabel)),
                    CellValue.text(safeStr(ann.category)),
                    CellValue.text(safeStr(ann.author)),
                    CellValue.text(safeStr(ann.summary))
            ));
            PostMaintenanceVerification v = ann.annotationId != null
                    ? verificationsByAnnId.get(ann.annotationId) : null;
            if (v != null) {
                verificationRows.add(List.of(
                        CellValue.text(safeStr(v.annotationId())),
                        CellValue.text(safeStr(ann.serviceTimeUtc)),
                        CellValue.text(safeStr(ann.scopeType)),
                        CellValue.text(safeStr(ann.targetLabel)),
                        CellValue.text(safeStr(v.status())),
                        CellValue.integer(v.preWindowHours()),
                        CellValue.integer(v.postWindowHours()),
                        CellValue.decimal(SubsystemHealthModels.round2(v.daysElapsedSinceService())),
                        CellValue.text(v.primaryMetricLabel() != null ? v.primaryMetricLabel() : safeStr(v.primaryMetricKey())),
                        CellValue.decimal(v.preValue()),
                        CellValue.decimal(v.postValue()),
                        CellValue.decimal(v.deltaPct()),
                        CellValue.text(safeStr(v.unit())),
                        CellValue.text(v.improved() ? "YES" : "NO"),
                        CellValue.text(v.escalateRecommended() ? "YES" : "NO"),
                        CellValue.text(safeStr(v.summary()))
                ));
            }
        }

        XlsxWorkbookWriter.writeWorkbook(out, List.of(
                new XlsxWorkbookWriter.SheetSpec(
                        "Diagnostic Indicators",
                        List.of("DTC Code", "State", "Severity", "Domain", "Target", "Advisor", "Observed Telemetry", "Recommended Checks", "Reference Tags", "Last Seen (UTC)"),
                        List.of(22.0, 14.0, 14.0, 12.0, 18.0, 20.0, 44.0, 48.0, 24.0, 22.0),
                        dtcRows,
                        true
                ),
                new XlsxWorkbookWriter.SheetSpec(
                        "Lane Health Summary",
                        List.of("Lane", "Lane UID", "Family", "Hours", "Availability %", "RPM Drops", "Cam Drops", "Mean Gamma BG", "Max Diurnal %", "Gamma High", "Tampers", "Occupancies", "Gamma Alarm %", "Modal Speed (kph)"),
                        List.of(16.0, 28.0, 16.0, 10.0, 14.0, 12.0, 12.0, 15.0, 14.0, 12.0, 10.0, 12.0, 14.0, 16.0),
                        laneRows,
                        true
                ),
                new XlsxWorkbookWriter.SheetSpec(
                        "Mobile Units",
                        List.of("Unit", "Model", "Status", "Est. Runtime (min)", "Stab p95 (s)", "K-40 Drift %", "FWHM %", "RTC Skew (s)"),
                        List.of(20.0, 14.0, 14.0, 18.0, 14.0, 14.0, 12.0, 14.0),
                        mobileRows,
                        true
                ),
                new XlsxWorkbookWriter.SheetSpec(
                        "Host & UPS Summary",
                        List.of("Metric", "Value"),
                        List.of(32.0, 36.0),
                        hostRows,
                        false
                ),
                new XlsxWorkbookWriter.SheetSpec(
                        "Service Annotations",
                        List.of("Service Time (UTC)", "Scope", "Target", "Category", "Author", "Summary"),
                        List.of(22.0, 12.0, 20.0, 20.0, 16.0, 48.0),
                        annRows,
                        true
                ),
                new XlsxWorkbookWriter.SheetSpec(
                        "Post-Maintenance Verification",
                        List.of(
                                "Annotation ID", "Service Time (UTC)", "Scope", "Target", "Status",
                                "Pre Hours", "Post Hours", "Days Elapsed", "Primary Metric",
                                "Pre Value", "Post Value", "Delta (%)", "Unit",
                                "Improved", "Escalate", "Summary"
                        ),
                        List.of(20.0, 22.0, 12.0, 20.0, 22.0, 11.0, 11.0, 12.0, 26.0, 12.0, 12.0, 12.0, 10.0, 10.0, 10.0, 48.0),
                        verificationRows,
                        true
                )
        ));
    }

    private static void writeCsvRow(BufferedWriter writer, List<String> fields) throws IOException {
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) writer.write(',');
            String f = fields.get(i) != null ? fields.get(i) : "";
            if (f.indexOf(',') >= 0 || f.indexOf('"') >= 0 || f.indexOf('\n') >= 0 || f.indexOf('\r') >= 0) {
                writer.write('"');
                writer.write(f.replace("\"", "\"\""));
                writer.write('"');
            } else {
                writer.write(f);
            }
        }
        writer.write("\r\n");
    }

    private static String fmtNullable(Double v, String fmt) {
        return (v != null && Double.isFinite(v)) ? String.format(Locale.US, fmt, v) : "-";
    }

    private static String safeStr(String s) {
        return s != null ? s : "";
    }
}
