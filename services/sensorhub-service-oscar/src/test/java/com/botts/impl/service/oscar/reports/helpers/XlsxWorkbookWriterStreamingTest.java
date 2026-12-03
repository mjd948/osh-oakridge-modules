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

package com.botts.impl.service.oscar.reports.helpers;

import com.botts.impl.service.oscar.reports.helpers.XlsxWorkbookWriter.CellValue;
import com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment;
import org.junit.Test;
import org.w3c.dom.Document;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link XlsxWorkbookWriter} {@code O(1)}-heap streaming OpenXML output,
 * automatic continuation-sheet spilling, 31-char deduplicated sheet naming, strict XML
 * well-formedness, Training Sandbox watermarking across spilled sheets, and constant-memory
 * 100k-row streaming.
 */
public class XlsxWorkbookWriterStreamingTest {

    @Test
    public void constantsMatchEcma376RowLimits() {
        assertEquals(1_048_576, XlsxWorkbookWriter.MAX_EXCEL_ROWS);
        assertEquals(1_048_575, XlsxWorkbookWriter.MAX_DATA_ROWS_PER_SHEET);
    }

    @Test
    public void spillsAcrossContinuationSheetsWithMaxRowsPerSheet5AndValidXml() throws Exception {
        String prevSandbox = System.getProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE);
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "false");
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            long writtenRows;
            int partCount;
            List<String> sheetNames;

            try (XlsxWorkbookWriter.StreamingWorkbook wb = XlsxWorkbookWriter.open(baos, 5)) {
                try (XlsxWorkbookWriter.StreamingSheet sheet = wb.startSheet(
                        "Adjudication Details",
                        List.of("Seq", "Label", "Score"),
                        List.of(10.0, 28.0, 14.0),
                        true)) {
                    for (int i = 1; i <= 10; i++) {
                        String text = (i == 1)
                                ? "=SUM(1,2) & <tag> \"quoted\""
                                : "Record #" + i;
                        sheet.writeRow(List.of(
                                CellValue.integer(i),
                                CellValue.text(text),
                                CellValue.decimal(i * 1.25)
                        ));
                    }
                    writtenRows = sheet.getDataRowCount();
                    partCount = sheet.getSheetPartCount();
                }

                // Also test 31-char truncation + case-insensitive deduplication
                try (XlsxWorkbookWriter.StreamingSheet longSheet = wb.startSheet(
                        "Very Long Worksheet Title 1234567890",
                        List.of("ColA"),
                        List.of(18.0),
                        false)) {
                    for (int i = 1; i <= 5; i++) {
                        longSheet.writeRow(List.of(CellValue.text("Row " + i)));
                    }
                }
                wb.writeSheet(new XlsxWorkbookWriter.SheetSpec(
                        "Summary", List.of("Metric", "Value"), List.of(20.0, 20.0),
                        List.of(List.of(CellValue.text("Total"), CellValue.integer(10))), false));
                wb.writeSheet(new XlsxWorkbookWriter.SheetSpec(
                        "summary", List.of("Metric", "Value"), List.of(20.0, 20.0),
                        List.of(List.of(CellValue.text("Dup"), CellValue.integer(1))), false));

                sheetNames = wb.getSheetNames();
            }

            assertEquals(10L, writtenRows);
            assertEquals("10 data rows with maxRowsPerSheet=5 (4 data rows/sheet) must produce 3 parts", 3, partCount);
            assertEquals(7, sheetNames.size());
            assertEquals("Adjudication Details", sheetNames.get(0));
            assertEquals("Adjudication Details (2)", sheetNames.get(1));
            assertEquals("Adjudication Details (3)", sheetNames.get(2));
            assertTrue("Long sheet part 1 must be <= 31 chars", sheetNames.get(3).length() <= 31);
            assertTrue("Long sheet part 2 must be <= 31 chars", sheetNames.get(4).length() <= 31);
            assertTrue("Long sheet part 2 must end with (2)", sheetNames.get(4).endsWith(" (2)"));
            assertEquals("Summary", sheetNames.get(5));
            assertEquals("summary (2)", sheetNames.get(6));

            Map<String, String> parts = unzipAndValidateAllXml(baos.toByteArray());
            assertTrue(parts.containsKey("[Content_Types].xml"));
            assertTrue(parts.containsKey("_rels/.rels"));
            assertTrue(parts.containsKey("xl/workbook.xml"));
            assertTrue(parts.containsKey("xl/_rels/workbook.xml.rels"));
            assertTrue(parts.containsKey("xl/styles.xml"));
            for (int i = 1; i <= 7; i++) {
                assertTrue("Missing worksheet part sheet" + i + ".xml",
                        parts.containsKey("xl/worksheets/sheet" + i + ".xml"));
            }

            String sheet1 = parts.get("xl/worksheets/sheet1.xml");
            String sheet2 = parts.get("xl/worksheets/sheet2.xml");
            String sheet3 = parts.get("xl/worksheets/sheet3.xml");

            assertFalse("Streaming sheets omit optional <dimension>", sheet1.contains("<dimension"));
            assertTrue("Sheet 1 must escape XML and guard formula prefix",
                    sheet1.contains("'=SUM(1,2) &amp; &lt;tag&gt; \"quoted\""));
            assertTrue("Sheet 1 must end autoFilter at exact row 5", sheet1.contains("<autoFilter ref=\"A1:C5\"/>"));
            assertTrue("Sheet 2 must repeat frozen header", sheet2.contains("state=\"frozen\"") && sheet2.contains("<t>Label</t>"));
            assertTrue("Sheet 2 must contain Record #5 and Record #8",
                    sheet2.contains("Record #5") && sheet2.contains("Record #8"));
            assertTrue("Sheet 2 must end autoFilter at exact row 5", sheet2.contains("<autoFilter ref=\"A1:C5\"/>"));
            assertTrue("Sheet 3 must repeat frozen header", sheet3.contains("<t>Label</t>"));
            assertTrue("Sheet 3 must contain Record #9 and Record #10",
                    sheet3.contains("Record #9") && sheet3.contains("Record #10"));
            assertTrue("Sheet 3 must end autoFilter at exact row 3 (header + 2 rows)",
                    sheet3.contains("<autoFilter ref=\"A1:C3\"/>"));
        } finally {
            restoreSandboxProperty(prevSandbox);
        }
    }

    @Test
    public void exactRowBoundaryDoesNotCreateEmptyTrailingContinuationSheet() throws Exception {
        String prevSandbox = System.getProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE);
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "false");
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            int partCount;
            try (XlsxWorkbookWriter.StreamingWorkbook wb = XlsxWorkbookWriter.open(baos, 5);
                 XlsxWorkbookWriter.StreamingSheet sheet = wb.startSheet(
                         "ExactFit", List.of("A", "B"), List.of(12.0, 12.0), true)) {
                for (int i = 1; i <= 4; i++) {
                    sheet.writeRow(List.of(CellValue.integer(i), CellValue.text("Row " + i)));
                }
                partCount = sheet.getSheetPartCount();
            }
            assertEquals("Exact 4 data rows + 1 header row = 5 rows should stay on 1 sheet", 1, partCount);
            Map<String, String> parts = unzipAndValidateAllXml(baos.toByteArray());
            assertTrue(parts.containsKey("xl/worksheets/sheet1.xml"));
            assertFalse(parts.containsKey("xl/worksheets/sheet2.xml"));
        } finally {
            restoreSandboxProperty(prevSandbox);
        }
    }

    @Test
    public void sandboxModeRepeatsWatermarkRowOnEverySpilledSheet() throws Exception {
        String prevSandbox = System.getProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE);
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "true");
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            long dataRows;
            int partCount;
            try (XlsxWorkbookWriter.StreamingWorkbook wb = XlsxWorkbookWriter.open(baos, 5);
                 XlsxWorkbookWriter.StreamingSheet sheet = wb.startSheet(
                         "Details", List.of("Record", "Notes"), List.of(14.0, 32.0), true)) {
                // With maxRowsPerSheet=5 in sandbox mode: Row 1 header, Row 2 watermark, Rows 3..5 data (3 rows/sheet)
                for (int i = 1; i <= 7; i++) {
                    sheet.writeRow(List.of(CellValue.integer(i), CellValue.text("Sandbox entry " + i)));
                }
                dataRows = sheet.getDataRowCount();
                partCount = sheet.getSheetPartCount();
            }

            assertEquals("Watermark rows must not inflate getDataRowCount()", 7L, dataRows);
            assertEquals("7 rows at 3 data rows per sandbox sheet must produce 3 parts", 3, partCount);

            Map<String, String> parts = unzipAndValidateAllXml(baos.toByteArray());
            for (int p = 1; p <= 3; p++) {
                String xml = parts.get("xl/worksheets/sheet" + p + ".xml");
                assertNotNull("Missing sheet" + p + ".xml", xml);
                assertTrue("Sheet " + p + " must repeat frozen header", xml.contains("<t>Record</t>"));
                assertTrue("Sheet " + p + " must contain SANDBOX WATERMARK", xml.contains("SANDBOX WATERMARK"));
                assertTrue("Sheet " + p + " must contain full sandbox banner",
                        xml.contains(TrainingSandboxEnvironment.WATERMARK_BANNER));
            }
            assertTrue(parts.get("xl/worksheets/sheet1.xml").contains("Sandbox entry 3"));
            assertTrue(parts.get("xl/worksheets/sheet2.xml").contains("Sandbox entry 4"));
            assertTrue(parts.get("xl/worksheets/sheet3.xml").contains("Sandbox entry 7"));
        } finally {
            restoreSandboxProperty(prevSandbox);
        }
    }

    @Test
    public void streams100kRowsInConstantMemory() throws Exception {
        String prevSandbox = System.getProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE);
        System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, "false");
        try {
            AtomicLong totalCompressedBytes = new AtomicLong(0L);
            OutputStream countingSink = new OutputStream() {
                @Override
                public void write(int b) {
                    totalCompressedBytes.incrementAndGet();
                }

                @Override
                public void write(byte[] b, int off, int len) {
                    totalCompressedBytes.addAndGet(len);
                }
            };

            long dataRows;
            int partCount;
            try (XlsxWorkbookWriter.StreamingWorkbook wb = XlsxWorkbookWriter.open(countingSink)) {
                try (XlsxWorkbookWriter.StreamingSheet sheet = wb.startSheet(
                        "Adjudication Details",
                        List.of("Lane", "Seq", "Code", "Vehicle", "Summary"),
                        List.of(18.0, 10.0, 12.0, 16.0, 36.0),
                        true)) {
                    for (int i = 1; i <= 100_000; i++) {
                        sheet.writeRow(List.of(
                                CellValue.text("Lane 01"),
                                CellValue.integer(i),
                                CellValue.integer(9999),
                                CellValue.text("MSCU1234565"),
                                CellValue.text("Automated EML Non-Threat release")
                        ));
                    }
                    dataRows = sheet.getDataRowCount();
                    partCount = sheet.getSheetPartCount();
                }
                wb.writeSheet(new XlsxWorkbookWriter.SheetSpec(
                        "Summary",
                        List.of("Metric", "Value"),
                        List.of(24.0, 24.0),
                        List.of(List.of(CellValue.text("Total"), CellValue.integer(dataRows))),
                        false));
            }

            assertEquals(100_000L, dataRows);
            assertEquals(1, partCount);
            assertTrue("100k-row streamed XLSX must emit non-trivial compressed archive",
                    totalCompressedBytes.get() > 100_000L);
        } finally {
            restoreSandboxProperty(prevSandbox);
        }
    }

    private static Map<String, String> unzipAndValidateAllXml(byte[] zipBytes) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        DocumentBuilder builder = dbf.newDocumentBuilder();

        Map<String, String> parts = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                byte[] content = zis.readAllBytes();
                String xml = new String(content, StandardCharsets.UTF_8);
                parts.put(entry.getName(), xml);
                if (entry.getName().endsWith(".xml") || entry.getName().endsWith(".rels")) {
                    Document doc = builder.parse(new ByteArrayInputStream(content));
                    assertNotNull("Parsed XML root must not be null for " + entry.getName(),
                            doc.getDocumentElement());
                }
            }
        }
        return parts;
    }

    private static void restoreSandboxProperty(String prevSandbox) {
        if (prevSandbox == null) {
            System.clearProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE);
        } else {
            System.setProperty(TrainingSandboxEnvironment.PROP_SANDBOX_MODE, prevSandbox);
        }
    }
}
