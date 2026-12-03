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

package com.botts.impl.service.oscar.reports.helpers;

import com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Dependency-free {@code O(1)}-heap streaming ECMA-376 OpenXML (.xlsx) workbook writer using
 * standard JDK {@link ZipOutputStream}. Produces strict, styled spreadsheets with frozen header
 * rows, auto-filters, explicit column widths, typed numeric cells, inline-string cells that never
 * evaluate untrusted strings as formulas, and automatic continuation-sheet spilling when a logical
 * sheet exceeds Excel's 1,048,576-row worksheet limit.
 */
public final class XlsxWorkbookWriter {

    public static final int MAX_EXCEL_ROWS = 1_048_576;
    public static final int MAX_DATA_ROWS_PER_SHEET = MAX_EXCEL_ROWS - 1;

    private static final int WORKSHEET_WRITER_BUFFER_CHARS = 32_768;
    private static final int MAX_EXCEL_SHEET_NAME_LENGTH = 31;

    public enum CellKind {
        TEXT,
        INTEGER,
        DECIMAL
    }

    public record CellValue(CellKind kind, String textValue, double numericValue) {
        public static CellValue text(String value) {
            return new CellValue(CellKind.TEXT, value == null ? "" : value, 0.0);
        }

        public static CellValue integer(long value) {
            return new CellValue(CellKind.INTEGER, null, value);
        }

        public static CellValue decimal(Double value) {
            if (value == null || !Double.isFinite(value)) {
                return text("-");
            }
            return new CellValue(CellKind.DECIMAL, null, value);
        }
    }

    public record SheetSpec(
            String name,
            List<String> headers,
            List<Double> columnWidths,
            List<List<CellValue>> rows,
            boolean autoFilter
    ) {}

    private static final int STYLE_HEADER = 1;
    private static final int STYLE_TEXT_EVEN = 2;
    private static final String STYLE_INT_EVEN = "3";
    private static final String STYLE_DEC_EVEN = "4";
    private static final int STYLE_TEXT_ODD = 5;
    private static final String STYLE_INT_ODD = "6";
    private static final String STYLE_DEC_ODD = "7";

    private XlsxWorkbookWriter() {}

    /**
     * Opens an {@code O(1)}-heap streaming OpenXML workbook targeting {@code out} with the
     * standard Excel row limit ({@link #MAX_EXCEL_ROWS}).
     */
    public static StreamingWorkbook open(OutputStream out) throws IOException {
        return open(out, MAX_EXCEL_ROWS);
    }

    /**
     * Package-private overload with configurable {@code maxRowsPerSheet} for deterministic
     * continuation-sheet spill unit tests.
     */
    static StreamingWorkbook open(OutputStream out, int maxRowsPerSheet) throws IOException {
        Objects.requireNonNull(out, "OutputStream must not be null");
        boolean sandboxMode = TrainingSandboxEnvironment.isSandboxMode();
        int minRows = sandboxMode ? 3 : 2;
        if (maxRowsPerSheet < minRows) {
            throw new IllegalArgumentException(
                    "maxRowsPerSheet must be at least " + minRows + " (got " + maxRowsPerSheet + ")");
        }
        return new StreamingWorkbook(out, maxRowsPerSheet, sandboxMode);
    }

    public static void writeWorkbook(OutputStream out, List<SheetSpec> sheets) throws IOException {
        if (sheets == null || sheets.isEmpty()) {
            throw new IllegalArgumentException("At least one worksheet is required");
        }
        try (StreamingWorkbook workbook = open(out)) {
            for (SheetSpec sheet : sheets) {
                workbook.writeSheet(sheet);
            }
        }
    }

    /**
     * Streaming ECMA-376 OpenXML workbook that writes worksheet XML parts directly into the
     * underlying {@link ZipOutputStream} as rows arrive, and emits OPC metadata
     * ({@code styles.xml}, {@code workbook.xml}, relationships, {@code [Content_Types].xml}) on close.
     */
    public static final class StreamingWorkbook implements AutoCloseable {

        private final OutputStream rawOut;
        private final ZipOutputStream zip;
        private final int maxRowsPerSheet;
        private final boolean sandboxMode;
        private final List<String> registeredSheetNames = new ArrayList<>();
        private final Set<String> usedSheetNamesLower = new HashSet<>();
        private StreamingSheet activeSheet;
        private boolean closed;

        private StreamingWorkbook(OutputStream rawOut, int maxRowsPerSheet, boolean sandboxMode) {
            this.rawOut = rawOut;
            this.zip = new ZipOutputStream(rawOut, StandardCharsets.UTF_8);
            this.maxRowsPerSheet = maxRowsPerSheet;
            this.sandboxMode = sandboxMode;
        }

        public StreamingSheet startSheet(
                String name,
                List<String> headers,
                List<Double> columnWidths,
                boolean autoFilter
        ) throws IOException {
            if (closed) {
                throw new IllegalStateException("Workbook is already closed");
            }
            if (activeSheet != null && !activeSheet.isClosed()) {
                throw new IllegalStateException("Previous worksheet must be closed before starting a new worksheet");
            }
            StreamingSheet sheet = new StreamingSheet(this, name, headers, columnWidths, autoFilter);
            this.activeSheet = sheet;
            sheet.openNextPart();
            return sheet;
        }

        public void writeSheet(SheetSpec spec) throws IOException {
            Objects.requireNonNull(spec, "SheetSpec must not be null");
            try (StreamingSheet sheet = startSheet(spec.name(), spec.headers(), spec.columnWidths(), spec.autoFilter())) {
                List<List<CellValue>> rows = spec.rows();
                if (rows != null) {
                    for (List<CellValue> row : rows) {
                        sheet.writeRow(row);
                    }
                }
            }
        }

        public int getTotalSheetPartCount() {
            return registeredSheetNames.size();
        }

        public List<String> getSheetNames() {
            return List.copyOf(registeredSheetNames);
        }

        int registerSheetPart(String rawBaseName, int partNumber) {
            int fallbackIndex = registeredSheetNames.size() + 1;
            String cleanBase = sanitizeBaseSheetName(rawBaseName, fallbackIndex);
            String candidate = (partNumber <= 1)
                    ? trimSheetNameToLength(cleanBase, MAX_EXCEL_SHEET_NAME_LENGTH, fallbackIndex)
                    : formatSheetNameWithSuffix(cleanBase, " (" + partNumber + ")", fallbackIndex);

            String chosen = candidate;
            if (!usedSheetNamesLower.add(chosen.toLowerCase(Locale.ROOT))) {
                int suffix = Math.max(2, partNumber + 1);
                while (true) {
                    String alt = formatSheetNameWithSuffix(cleanBase, " (" + suffix + ")", fallbackIndex);
                    if (usedSheetNamesLower.add(alt.toLowerCase(Locale.ROOT))) {
                        chosen = alt;
                        break;
                    }
                    suffix++;
                }
            }
            registeredSheetNames.add(chosen);
            return registeredSheetNames.size();
        }

        void clearActiveSheet(StreamingSheet sheet) {
            if (this.activeSheet == sheet) {
                this.activeSheet = null;
            }
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            IOException primaryError = null;
            if (activeSheet != null && !activeSheet.isClosed()) {
                try {
                    activeSheet.close();
                } catch (IOException e) {
                    primaryError = e;
                }
            }
            try {
                if (!registeredSheetNames.isEmpty()) {
                    writeEntry(zip, "xl/styles.xml", buildStylesXml());
                    writeEntry(zip, "xl/workbook.xml", buildWorkbookXml(registeredSheetNames));
                    writeEntry(zip, "xl/_rels/workbook.xml.rels", buildWorkbookRelsXml(registeredSheetNames.size()));
                    writeEntry(zip, "_rels/.rels", buildRootRelsXml());
                    writeEntry(zip, "[Content_Types].xml", buildContentTypesXml(registeredSheetNames.size()));
                    zip.finish();
                }
            } catch (IOException e) {
                if (primaryError == null) {
                    primaryError = e;
                } else {
                    primaryError.addSuppressed(e);
                }
            } finally {
                try {
                    if (!registeredSheetNames.isEmpty()) {
                        zip.close();
                    } else {
                        rawOut.close();
                    }
                } catch (IOException e) {
                    if (primaryError == null) {
                        primaryError = e;
                    } else {
                        primaryError.addSuppressed(e);
                    }
                }
            }
            if (primaryError != null) {
                throw primaryError;
            }
        }
    }

    /**
     * Streaming logical worksheet backed by one or more physical {@code xl/worksheets/sheetN.xml}
     * ZIP entries. Automatically spills onto deduplicated continuation sheets whenever
     * {@code currentExcelRow >= maxRowsPerSheet}, repeating the frozen header row and (in Training
     * Sandbox mode) the sandbox watermark row.
     */
    public static final class StreamingSheet implements AutoCloseable {

        private final StreamingWorkbook workbook;
        private final String baseName;
        private final List<String> headers;
        private final List<Double> columnWidths;
        private final boolean autoFilter;
        private final String[] precomputedColNames;
        private final String lastColRef;

        private BufferedWriter writer;
        private int currentExcelRow;
        private int partDataRowIndex;
        private long dataRowCount;
        private int sheetPartCount;
        private boolean closed;

        private StreamingSheet(
                StreamingWorkbook workbook,
                String baseName,
                List<String> headers,
                List<Double> columnWidths,
                boolean autoFilter
        ) {
            this.workbook = workbook;
            this.baseName = baseName;
            this.headers = headers != null ? List.copyOf(headers) : List.of();
            this.columnWidths = columnWidths != null ? List.copyOf(columnWidths) : List.of();
            this.autoFilter = autoFilter;

            int colCount = Math.max(1, this.headers.size());
            this.precomputedColNames = new String[colCount];
            for (int c = 0; c < colCount; c++) {
                this.precomputedColNames[c] = columnName(c);
            }
            this.lastColRef = this.precomputedColNames[colCount - 1];
        }

        private void openNextPart() throws IOException {
            sheetPartCount++;
            int globalPartIndex = workbook.registerSheetPart(baseName, sheetPartCount);
            ZipEntry entry = new ZipEntry("xl/worksheets/sheet" + globalPartIndex + ".xml");
            workbook.zip.putNextEntry(entry);
            // Do NOT close this writer; closing it would close the underlying ZipOutputStream.
            writer = new BufferedWriter(
                    new OutputStreamWriter(workbook.zip, StandardCharsets.UTF_8),
                    WORKSHEET_WRITER_BUFFER_CHARS
            );

            // Optional <dimension> element omitted per ECMA-376 §18.3.1.99 for O(1)-heap streaming.
            writer.write("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>");
            writer.write("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">");
            writer.write("<sheetViews><sheetView workbookViewId=\"0\">");
            writer.write("<pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>");
            writer.write("</sheetView></sheetViews>");
            writer.write("<sheetFormatPr defaultRowHeight=\"16\"/>");

            if (!headers.isEmpty()) {
                writer.write("<cols>");
                for (int c = 0; c < headers.size(); c++) {
                    double w = (c < columnWidths.size() && columnWidths.get(c) != null && columnWidths.get(c) > 4.0)
                            ? columnWidths.get(c)
                            : 18.0;
                    String colIndexStr = Integer.toString(c + 1);
                    writer.write("<col min=\"");
                    writer.write(colIndexStr);
                    writer.write("\" max=\"");
                    writer.write(colIndexStr);
                    writer.write("\" width=\"");
                    writer.write(String.format(Locale.US, "%.1f", w));
                    writer.write("\" customWidth=\"1\"/>");
                }
                writer.write("</cols>");
            }

            writer.write("<sheetData>");

            // Row 1: Frozen Header
            writer.write("<row r=\"1\" ht=\"22\" customHeight=\"1\">");
            for (int c = 0; c < headers.size(); c++) {
                writeInlineStrCell(writer, columnRef(c), 1, STYLE_HEADER, headers.get(c));
            }
            writer.write("</row>");

            currentExcelRow = 1;
            partDataRowIndex = 0;

            if (workbook.sandboxMode) {
                writeSandboxWatermarkRow();
            }
        }

        private void writeSandboxWatermarkRow() throws IOException {
            int colCount = Math.max(1, headers.size());
            List<CellValue> noticeRow = new ArrayList<>(colCount);
            if (colCount > 1) {
                noticeRow.add(CellValue.text("SANDBOX WATERMARK"));
                noticeRow.add(CellValue.text(TrainingSandboxEnvironment.WATERMARK_BANNER));
                for (int c = 2; c < colCount; c++) {
                    noticeRow.add(CellValue.text(""));
                }
            } else {
                noticeRow.add(CellValue.text("SANDBOX WATERMARK: " + TrainingSandboxEnvironment.WATERMARK_BANNER));
            }
            writeRawRow(noticeRow);
        }

        public void writeRow(List<CellValue> rowCells) throws IOException {
            if (closed) {
                throw new IllegalStateException("Worksheet is already closed");
            }
            if (currentExcelRow >= workbook.maxRowsPerSheet) {
                finishCurrentPart();
                openNextPart();
            }
            writeRawRow(rowCells);
            dataRowCount++;
        }

        private void writeRawRow(List<CellValue> rowCells) throws IOException {
            int excelRow = ++currentExcelRow;
            boolean zebra = (partDataRowIndex++ % 2 == 1);
            String rowNumStr = Integer.toString(excelRow);

            writer.write("<row r=\"");
            writer.write(rowNumStr);
            writer.write("\">");
            if (rowCells != null) {
                int cellCount = rowCells.size();
                for (int c = 0; c < cellCount; c++) {
                    CellValue val = rowCells.get(c);
                    if (val == null) {
                        continue;
                    }
                    String colRef = columnRef(c);
                    switch (val.kind()) {
                        case INTEGER -> {
                            writer.write("<c r=\"");
                            writer.write(colRef);
                            writer.write(rowNumStr);
                            writer.write("\" s=\"");
                            writer.write(zebra ? STYLE_INT_ODD : STYLE_INT_EVEN);
                            writer.write("\"><v>");
                            writer.write(Long.toString(Math.round(val.numericValue())));
                            writer.write("</v></c>");
                        }
                        case DECIMAL -> {
                            if (Double.isFinite(val.numericValue())) {
                                writer.write("<c r=\"");
                                writer.write(colRef);
                                writer.write(rowNumStr);
                                writer.write("\" s=\"");
                                writer.write(zebra ? STYLE_DEC_ODD : STYLE_DEC_EVEN);
                                writer.write("\"><v>");
                                writer.write(String.format(Locale.US, "%.2f", val.numericValue()));
                                writer.write("</v></c>");
                            } else {
                                writeInlineStrCell(writer, colRef, excelRow, zebra ? STYLE_TEXT_ODD : STYLE_TEXT_EVEN, "-");
                            }
                        }
                        case TEXT -> writeInlineStrCell(
                                writer,
                                colRef,
                                excelRow,
                                zebra ? STYLE_TEXT_ODD : STYLE_TEXT_EVEN,
                                guardSpreadsheetFormulaPrefix(val.textValue())
                        );
                    }
                }
            }
            writer.write("</row>");
        }

        private String columnRef(int zeroBasedCol) {
            return zeroBasedCol < precomputedColNames.length
                    ? precomputedColNames[zeroBasedCol]
                    : columnName(zeroBasedCol);
        }

        private void finishCurrentPart() throws IOException {
            if (writer == null) {
                return;
            }
            try {
                writer.write("</sheetData>");
                if (autoFilter && !headers.isEmpty()) {
                    writer.write("<autoFilter ref=\"A1:");
                    writer.write(lastColRef);
                    writer.write(Integer.toString(currentExcelRow));
                    writer.write("\"/>");
                }
                writer.write("</worksheet>");
                writer.flush();
                workbook.zip.closeEntry();
            } finally {
                writer = null;
            }
        }

        public long getDataRowCount() {
            return dataRowCount;
        }

        public int getSheetPartCount() {
            return sheetPartCount;
        }

        public boolean isClosed() {
            return closed;
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            try {
                finishCurrentPart();
            } finally {
                workbook.clearActiveSheet(this);
            }
        }
    }

    private static void writeEntry(ZipOutputStream zip, String entryName, String xml) throws IOException {
        ZipEntry entry = new ZipEntry(entryName);
        zip.putNextEntry(entry);
        zip.write(xml.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String buildContentTypesXml(int sheetCount) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
          .append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
          .append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
          .append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
          .append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>")
          .append("<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>");
        for (int i = 1; i <= sheetCount; i++) {
            sb.append("<Override PartName=\"/xl/worksheets/sheet").append(i)
              .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
        }
        sb.append("</Types>");
        return sb.toString();
    }

    private static String buildRootRelsXml() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>"
                + "</Relationships>";
    }

    private static String buildWorkbookXml(List<String> sheetNames) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
          .append("<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" ")
          .append("xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">")
          .append("<sheets>");
        for (int i = 0; i < sheetNames.size(); i++) {
            sb.append("<sheet name=\"").append(escapeXmlAttr(sheetNames.get(i)))
              .append("\" sheetId=\"").append(i + 1)
              .append("\" r:id=\"rId").append(i + 1).append("\"/>");
        }
        sb.append("</sheets></workbook>");
        return sb.toString();
    }

    private static String buildWorkbookRelsXml(int sheetCount) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
          .append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
        for (int i = 1; i <= sheetCount; i++) {
            sb.append("<Relationship Id=\"rId").append(i)
              .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet")
              .append(i).append(".xml\"/>");
        }
        sb.append("<Relationship Id=\"rId").append(sheetCount + 1)
          .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>")
          .append("</Relationships>");
        return sb.toString();
    }

    private static String buildStylesXml() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"
                + "<numFmts count=\"2\">"
                + "<numFmt numFmtId=\"164\" formatCode=\"#,##0\"/>"
                + "<numFmt numFmtId=\"165\" formatCode=\"0.0\"/>"
                + "</numFmts>"
                + "<fonts count=\"2\">"
                + "<font><sz val=\"10\"/><color rgb=\"FF0F172A\"/><name val=\"Calibri\"/></font>"
                + "<font><b/><sz val=\"10\"/><color rgb=\"FFFFFFFF\"/><name val=\"Calibri\"/></font>"
                + "</fonts>"
                + "<fills count=\"4\">"
                + "<fill><patternFill patternType=\"none\"/></fill>"
                + "<fill><patternFill patternType=\"gray125\"/></fill>"
                + "<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF1B365D\"/><bgColor indexed=\"64\"/></patternFill></fill>"
                + "<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFF8FAFC\"/><bgColor indexed=\"64\"/></patternFill></fill>"
                + "</fills>"
                + "<borders count=\"2\">"
                + "<border><left/><right/><top/><bottom/><diagonal/></border>"
                + "<border>"
                + "<left style=\"thin\"><color rgb=\"FFCBD5E1\"/></left>"
                + "<right style=\"thin\"><color rgb=\"FFCBD5E1\"/></right>"
                + "<top style=\"thin\"><color rgb=\"FFCBD5E1\"/></top>"
                + "<bottom style=\"thin\"><color rgb=\"FFCBD5E1\"/></bottom>"
                + "<diagonal/>"
                + "</border>"
                + "</borders>"
                + "<cellStyleXfs count=\"1\">"
                + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/>"
                + "</cellStyleXfs>"
                + "<cellXfs count=\"8\">"
                + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>"
                + "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"2\" borderId=\"1\" xfId=\"0\" applyFont=\"1\" applyFill=\"1\" applyBorder=\"1\" applyAlignment=\"1\">"
                + "<alignment horizontal=\"left\" vertical=\"center\" wrapText=\"1\"/></xf>"
                + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyFont=\"1\" applyBorder=\"1\" applyAlignment=\"1\">"
                + "<alignment horizontal=\"left\" vertical=\"top\" wrapText=\"1\"/></xf>"
                + "<xf numFmtId=\"164\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyNumberFormat=\"1\" applyFont=\"1\" applyBorder=\"1\" applyAlignment=\"1\">"
                + "<alignment horizontal=\"right\" vertical=\"top\"/></xf>"
                + "<xf numFmtId=\"165\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyNumberFormat=\"1\" applyFont=\"1\" applyBorder=\"1\" applyAlignment=\"1\">"
                + "<alignment horizontal=\"right\" vertical=\"top\"/></xf>"
                + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"3\" borderId=\"1\" xfId=\"0\" applyFont=\"1\" applyFill=\"1\" applyBorder=\"1\" applyAlignment=\"1\">"
                + "<alignment horizontal=\"left\" vertical=\"top\" wrapText=\"1\"/></xf>"
                + "<xf numFmtId=\"164\" fontId=\"0\" fillId=\"3\" borderId=\"1\" xfId=\"0\" applyNumberFormat=\"1\" applyFont=\"1\" applyFill=\"1\" applyBorder=\"1\" applyAlignment=\"1\">"
                + "<alignment horizontal=\"right\" vertical=\"top\"/></xf>"
                + "<xf numFmtId=\"165\" fontId=\"0\" fillId=\"3\" borderId=\"1\" xfId=\"0\" applyNumberFormat=\"1\" applyFont=\"1\" applyFill=\"1\" applyBorder=\"1\" applyAlignment=\"1\">"
                + "<alignment horizontal=\"right\" vertical=\"top\"/></xf>"
                + "</cellXfs>"
                + "<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>"
                + "</styleSheet>";
    }

    private static void writeInlineStrCell(
            BufferedWriter writer,
            String colRef,
            int excelRow,
            int styleIdx,
            String rawText
    ) throws IOException {
        boolean preserveSpace = needsXmlSpacePreserve(rawText);
        writer.write("<c r=\"");
        writer.write(colRef);
        writer.write(Integer.toString(excelRow));
        writer.write("\" s=\"");
        writer.write(Integer.toString(styleIdx));
        writer.write("\" t=\"inlineStr\"><is>");
        if (preserveSpace) {
            writer.write("<t xml:space=\"preserve\">");
        } else {
            writer.write("<t>");
        }
        writeEscapedXmlText(writer, rawText);
        writer.write("</t></is></c>");
    }

    private static boolean needsXmlSpacePreserve(String raw) {
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        int len = raw.length();
        char firstValid = 0;
        char lastValid = 0;
        boolean sawValid = false;
        for (int i = 0; i < len; i++) {
            char ch = raw.charAt(i);
            if (ch == '\r' || ch == '\n') {
                return true;
            }
            if (isValidXmlBmpChar(ch)) {
                if (!sawValid) {
                    firstValid = ch;
                    sawValid = true;
                }
                lastValid = ch;
            } else if (Character.isHighSurrogate(ch) && i + 1 < len && Character.isLowSurrogate(raw.charAt(i + 1))) {
                if (!sawValid) {
                    firstValid = ch;
                    sawValid = true;
                }
                lastValid = raw.charAt(i + 1);
                i++;
            }
        }
        return sawValid && (Character.isWhitespace(firstValid) || Character.isWhitespace(lastValid));
    }

    private static void writeEscapedXmlText(BufferedWriter writer, String raw) throws IOException {
        if (raw == null || raw.isEmpty()) {
            return;
        }
        int len = raw.length();
        for (int i = 0; i < len; i++) {
            char ch = raw.charAt(i);
            if (ch == '&') {
                writer.write("&amp;");
            } else if (ch == '<') {
                writer.write("&lt;");
            } else if (ch == '>') {
                writer.write("&gt;");
            } else if (ch == '\r') {
                // Normalize CR/CRLF to LF inside worksheet text
                if (i + 1 < len && raw.charAt(i + 1) == '\n') {
                    continue;
                }
                writer.write('\n');
            } else if (isValidXmlBmpChar(ch)) {
                writer.write(ch);
            } else if (Character.isHighSurrogate(ch) && i + 1 < len && Character.isLowSurrogate(raw.charAt(i + 1))) {
                writer.write(ch);
                writer.write(raw.charAt(++i));
            }
        }
    }

    private static boolean isValidXmlBmpChar(char ch) {
        return ch == '\t' || ch == '\n'
                || (ch >= 0x20 && ch <= 0xD7FF)
                || (ch >= 0xE000 && ch <= 0xFFFD);
    }

    /**
     * Prevents spreadsheet formula injection when exported cells are copied or re-imported via CSV/clipboard.
     */
    public static String guardSpreadsheetFormulaPrefix(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        char first = raw.charAt(0);
        if (first == '=' || first == '+' || first == '@' || first == '\t' || first == '\r') {
            return "'" + raw;
        }
        if (first == '-' && raw.length() > 1 && !Character.isDigit(raw.charAt(1))) {
            return "'" + raw;
        }
        return raw;
    }

    /**
     * Writes an RFC-4180 compliant UTF-8 CSV row with CRLF line ending.
     */
    public static void writeCsvRow(java.io.BufferedWriter writer, List<String> cells) throws IOException {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                writer.write(',');
            }
            String val = cells.get(i) != null ? cells.get(i) : "";
            boolean needsQuotes = val.indexOf(',') >= 0
                    || val.indexOf('"') >= 0
                    || val.indexOf('\n') >= 0
                    || val.indexOf('\r') >= 0;
            if (needsQuotes) {
                writer.write('"');
                writer.write(val.replace("\"", "\"\""));
                writer.write('"');
            } else {
                writer.write(val);
            }
        }
        writer.write("\r\n");
    }

    public static double roundTwoDecimals(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return Math.round(value * 100.0) / 100.0;
    }

    static String columnName(int zeroBasedCol) {
        int col = zeroBasedCol + 1;
        StringBuilder name = new StringBuilder(3);
        while (col > 0) {
            int rem = (col - 1) % 26;
            name.insert(0, (char) ('A' + rem));
            col = (col - 1) / 26;
        }
        return name.toString();
    }

    private static String sanitizeBaseSheetName(String raw, int fallbackIndex) {
        if (raw == null || raw.isBlank()) {
            return "Sheet" + fallbackIndex;
        }
        String cleaned = raw.replaceAll("[\\\\/*?:\\[\\]]", " ").trim();
        cleaned = stripLeadingAndTrailingQuotes(cleaned);
        return cleaned.isEmpty() ? ("Sheet" + fallbackIndex) : cleaned;
    }

    private static String trimSheetNameToLength(String cleanBase, int maxLen, int fallbackIndex) {
        String trimmed = cleanBase.length() > maxLen ? cleanBase.substring(0, maxLen).trim() : cleanBase;
        trimmed = stripLeadingAndTrailingQuotes(trimmed);
        return trimmed.isEmpty() ? ("Sheet" + fallbackIndex) : trimmed;
    }

    private static String formatSheetNameWithSuffix(String cleanBase, String suffix, int fallbackIndex) {
        int maxBaseLen = Math.max(1, MAX_EXCEL_SHEET_NAME_LENGTH - suffix.length());
        String base = cleanBase.length() > maxBaseLen ? cleanBase.substring(0, maxBaseLen).trim() : cleanBase;
        base = stripLeadingAndTrailingQuotes(base);
        if (base.isEmpty()) {
            base = "Sheet" + fallbackIndex;
            if (base.length() > maxBaseLen) {
                base = base.substring(0, maxBaseLen);
            }
        }
        return base + suffix;
    }

    private static String stripLeadingAndTrailingQuotes(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && (s.charAt(start) == '\'' || Character.isWhitespace(s.charAt(start)))) {
            start++;
        }
        while (end > start && (s.charAt(end - 1) == '\'' || Character.isWhitespace(s.charAt(end - 1)))) {
            end--;
        }
        return s.substring(start, end);
    }

    private static String escapeXmlAttr(String raw) {
        return escapeXmlText(raw).replace("\"", "&quot;");
    }

    private static String escapeXmlText(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 16);
        int len = raw.length();
        for (int i = 0; i < len; i++) {
            char ch = raw.charAt(i);
            if (ch == '&') {
                out.append("&amp;");
            } else if (ch == '<') {
                out.append("&lt;");
            } else if (ch == '>') {
                out.append("&gt;");
            } else if (ch == '\r') {
                if (i + 1 < len && raw.charAt(i + 1) == '\n') {
                    continue;
                }
                out.append('\n');
            } else if (isValidXmlBmpChar(ch)) {
                out.append(ch);
            } else if (Character.isHighSurrogate(ch) && i + 1 < len && Character.isLowSurrogate(raw.charAt(i + 1))) {
                out.append(ch).append(raw.charAt(++i));
            }
        }
        return out.toString();
    }
}
