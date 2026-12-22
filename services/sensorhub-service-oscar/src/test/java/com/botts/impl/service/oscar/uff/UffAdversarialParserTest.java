/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.uff;

import com.botts.impl.service.bucket.filesystem.FileSystemBucketStore;
import com.botts.impl.service.oscar.Constants;
import com.botts.impl.service.oscar.uff.WcoUffModels.UffCaseMetadata;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

/**
 * Adversarial parser security tests for WCO UFF ZIP/XML ingestion and adjudication staging:
 * XXE/DOCTYPE/billion-laughs, deep XML nesting, ZIP64 integer overflow/negative offsets,
 * duplicate Central Directory shadowing, entry/URI/ID path traversal, Deflate zip-bomb ratio
 * guards, collection/field bounds, and validate-before-persist staging atomicity.
 */
public class UffAdversarialParserTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void rejectsXxeDoctypeAndBillionLaughsInUffXml() throws Exception {
        String uuid = "11111111-1111-4111-8111-111111111111";

        String xxeXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE UFF [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                <UFF><Id>%s</Id><Target><EventId>&xxe;</EventId></Target></UFF>
                """.formatted(uuid);
        Path xxeUff = writeRawZip(tempFolder.newFile("xxe.uff").toPath(),
                Map.of(uuid + ".xml", xxeXml.getBytes(StandardCharsets.UTF_8)));
        try (UffSeekableSource src = UffSeekableSource.fromLocalPath(xxeUff)) {
            UffZipReader zip = UffZipReader.open(src);
            assertThrows(IOException.class, () ->
                    WcoUffParser.parseArchiveMetadata(zip, "xxe.uff", "xxe.uff", Files.size(xxeUff), 0L));
        }

        String billionLaughs = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE UFF [
                  <!ENTITY a "1234567890">
                  <!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;">
                  <!ENTITY c "&b;&b;&b;&b;&b;&b;&b;&b;&b;&b;">
                  <!ENTITY d "&c;&c;&c;&c;&c;&c;&c;&c;&c;&c;">
                ]>
                <UFF><Id>%s</Id><Target><EventId>&d;</EventId></Target></UFF>
                """.formatted(uuid);
        Path blUff = writeRawZip(tempFolder.newFile("laughs.uff").toPath(),
                Map.of(uuid + ".xml", billionLaughs.getBytes(StandardCharsets.UTF_8)));
        try (UffSeekableSource src = UffSeekableSource.fromLocalPath(blUff)) {
            UffZipReader zip = UffZipReader.open(src);
            assertThrows(IOException.class, () ->
                    WcoUffParser.parseArchiveMetadata(zip, "laughs.uff", "laughs.uff", Files.size(blUff), 0L));
        }
    }

    @Test
    public void rejectsDeeplyNestedXmlBeyond32Levels() throws Exception {
        String uuid = "22222222-2222-4222-8222-222222222222";
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\"?><UFF><Id>").append(uuid).append("</Id>");
        int extraDepth = WcoUffParser.MAX_XML_DEPTH + 5;
        for (int i = 0; i < extraDepth; i++) {
            sb.append("<N").append(i).append(">");
        }
        sb.append("deep");
        for (int i = extraDepth - 1; i >= 0; i--) {
            sb.append("</N").append(i).append(">");
        }
        sb.append("</UFF>");

        Path deepUff = writeRawZip(tempFolder.newFile("deep.uff").toPath(),
                Map.of(uuid + ".xml", sb.toString().getBytes(StandardCharsets.UTF_8)));
        try (UffSeekableSource src = UffSeekableSource.fromLocalPath(deepUff)) {
            UffZipReader zip = UffZipReader.open(src);
            IOException ex = assertThrows(IOException.class, () ->
                    WcoUffParser.parseArchiveMetadata(zip, "deep.uff", "deep.uff", Files.size(deepUff), 0L));
            assertTrue("Expected depth limit error, got: " + ex.getMessage(),
                    ex.getMessage().contains("depth"));
        }
    }

    @Test
    public void rejectsZip64NegativeAndOverflowOffsetsAndSizes() throws Exception {
        // 1. Invalid zip64EocdOffset (< 0 and > totalSize - 56)
        byte[] badZ64LocatorNeg = buildZip64LocatorWithOffset(-1L);
        assertThrows(IOException.class, () -> UffZipReader.open(inMemorySource(badZ64LocatorNeg)));

        byte[] badZ64LocatorHuge = buildZip64LocatorWithOffset(Long.MAX_VALUE);
        assertThrows(IOException.class, () -> UffZipReader.open(inMemorySource(badZ64LocatorHuge)));

        // 2. ZIP64 EOCD with cdOffset = Long.MAX_VALUE, cdSize = 64 (overflows cdOffset + cdSize!)
        byte[] cdOverflow = buildZip64ArchiveWithCdBounds(Long.MAX_VALUE, 64L);
        assertThrows(IOException.class, () -> UffZipReader.open(inMemorySource(cdOverflow)));

        // 3. ZIP64 CD entry with negative uncompSize, negative compSize, or Long.MAX_VALUE locOffset
        byte[] negUncomp = buildRawSingleEntryZipWithZip64Extra("a.xml", -5L, 10L, 0L);
        assertThrows(IOException.class, () -> UffZipReader.open(inMemorySource(negUncomp)));

        byte[] negComp = buildRawSingleEntryZipWithZip64Extra("a.xml", 10L, -1L, 0L);
        assertThrows(IOException.class, () -> UffZipReader.open(inMemorySource(negComp)));

        byte[] hugeLocOffset = buildRawSingleEntryZipWithZip64Extra("a.xml", 10L, 10L, Long.MAX_VALUE);
        assertThrows(IOException.class, () -> UffZipReader.open(inMemorySource(hugeLocOffset)));
    }

    @Test
    public void rejectsDuplicateCentralDirectoryEntryShadowing() throws Exception {
        byte[] dupExact = buildRawTwoEntryZip("manifest.xml", "manifest.xml");
        IOException ex1 = assertThrows(IOException.class, () -> UffZipReader.open(inMemorySource(dupExact)));
        assertTrue("Expected duplicate rejection, got: " + ex1.getMessage(),
                ex1.getMessage().toLowerCase().contains("duplicate"));

        byte[] dupNormalized = buildRawTwoEntryZip("event1/scan.xml", "/event1\\scan.xml");
        IOException ex2 = assertThrows(IOException.class, () -> UffZipReader.open(inMemorySource(dupNormalized)));
        assertTrue("Expected normalized duplicate rejection, got: " + ex2.getMessage(),
                ex2.getMessage().toLowerCase().contains("duplicate"));
    }

    @Test
    public void rejectsPathTraversalInZipEntriesXmlUriAndXmlId() throws Exception {
        // 1. Traversal inside ZIP Central Directory entry names
        for (String badEntry : new String[]{"../evil.xml", "a/../../evil.xml", "C:\\evil.xml", "a\0b.xml"}) {
            byte[] badZip = buildRawTwoEntryZip("good.txt", badEntry);
            assertThrows("Entry '" + badEntry + "' must be rejected",
                    IOException.class, () -> UffZipReader.open(inMemorySource(badZip)));
        }

        // 2. Traversal inside XML <URI> -> resolveUriEntry throws clean IOException (not SecurityException)
        Map<String, UffZipReader.ZipEntryMeta> entries = Map.of(
                "event1/ok.pdf", new UffZipReader.ZipEntryMeta("event1/ok.pdf", 0, 10, 10, 0, 0, false));
        IOException uriEx = assertThrows(IOException.class, () ->
                WcoUffParser.resolveUriEntry(entries, "1", "../../etc/passwd"));
        assertFalse("Must throw IOException, not SecurityException", (Throwable) uriEx instanceof SecurityException);

        // 3. Traversal inside XML <Id>../../evil</Id>
        for (String badId : new String[]{"../../evil", "sub/dir", "sub\\dir", "..", ".", "a..b", "bad\0id", "a".repeat(200)}) {
            String xml = "<?xml version=\"1.0\"?><UFF><Id>" + badId.replace("\0", "") + "</Id></UFF>";
            if (badId.contains("\0")) {
                continue; // raw NUL is illegal XML 1.0 character anyway
            }
            Path p = writeRawZip(tempFolder.newFile("bad-id-" + Math.abs(badId.hashCode()) + ".uff").toPath(),
                    Map.of("root.xml", xml.getBytes(StandardCharsets.UTF_8)));
            try (UffSeekableSource src = UffSeekableSource.fromLocalPath(p)) {
                UffZipReader zip = UffZipReader.open(src);
                assertThrows("Bad XML <Id> '" + badId + "' must be rejected", IOException.class, () ->
                        WcoUffParser.parseArchiveMetadata(zip, p.getFileName().toString(), p.getFileName().toString(),
                                Files.size(p), 0L));
            }
        }
    }

    @Test
    public void boundsCollectionSizesAndFieldLengthsInUffXml() throws Exception {
        String uuid = "33333333-3333-4333-8333-333333333333";
        String longDesc = "D".repeat(WcoUffParser.MAX_FIELD_LENGTH + 2_000);
        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><UFF><Id>").append(uuid).append("</Id>");
        xml.append("<Scan><EventId>ev1</EventId>");
        for (int i = 0; i < WcoUffParser.MAX_LIST_ITEMS + 200; i++) {
            xml.append("<OcrResult><OcrType>CCR</OcrType><Value>MSCU").append(String.format("%07d", i))
                    .append("</Value></OcrResult>");
        }
        xml.append("</Scan><Analysis><Assessment>").append(longDesc).append("</Assessment>");
        for (int i = 0; i < WcoUffParser.MAX_LIST_ITEMS + 150; i++) {
            xml.append("<Annotation><AnnotationId>a").append(i).append("</AnnotationId>")
                    .append("<BoundingBox><Top>0.1</Top><Left>0.1</Left><Bottom>0.2</Bottom><Right>0.2</Right></BoundingBox>")
                    .append("</Annotation>");
        }
        xml.append("</Analysis></UFF>");

        Path p = writeRawZip(tempFolder.newFile("bounded.uff").toPath(),
                Map.of(uuid + ".xml", xml.toString().getBytes(StandardCharsets.UTF_8)));
        try (UffSeekableSource src = UffSeekableSource.fromLocalPath(p)) {
            UffZipReader zip = UffZipReader.open(src);
            UffCaseMetadata meta = WcoUffParser.parseArchiveMetadata(zip, "bounded.uff", "bounded.uff", Files.size(p), 0L);
            assertEquals(WcoUffParser.MAX_LIST_ITEMS, meta.ocrResults().size());
            assertEquals(WcoUffParser.MAX_LIST_ITEMS, meta.annotations().size());
            assertEquals(WcoUffParser.MAX_FIELD_LENGTH, meta.analysisAssessment().length());
        }
    }

    @Test
    public void abortsDeflateZipBombExceedingCompressionRatio() throws Exception {
        // Compress 3 MiB of zeroes (deflates to ~3 KiB => ~1000:1 ratio >> 100:1 limit)
        byte[] zeros = new byte[3 * 1024 * 1024];
        byte[] compressed = rawDeflate(zeros);
        assertTrue("Expected highly compressed payload", compressed.length < 16_384);

        // Spoof small uncompressedSize in Central Directory so header pre-check passes, forcing ratio guard in copyBounded
        byte[] zipBomb = buildSingleDeflatedEntryZip("bomb.bin", compressed, 1024L);
        try (UffSeekableSource src = inMemorySource(zipBomb)) {
            UffZipReader zip = UffZipReader.open(src);
            ByteArrayOutputStream sink = new ByteArrayOutputStream();
            IOException ex = assertThrows(IOException.class, () ->
                    zip.streamEntry("bomb.bin", sink, 10L * 1024L * 1024L));
            assertTrue("Expected compression ratio abort, got: " + ex.getMessage(),
                    ex.getMessage().toLowerCase().contains("ratio"));
            assertTrue("Should abort right after 1 MiB threshold without expanding full 3 MiB",
                    sink.size() < 2 * 1024 * 1024);
        }
    }

    @Test
    public void stageForAdjudicationRejectsDisguisedPdfAndXxeN42BeforePersistingAnything() throws Exception {
        Path root = tempFolder.getRoot().toPath();
        Path bucketDir = Files.createDirectories(root.resolve("buckets"));
        FileSystemBucketStore store = new FileSystemBucketStore(bucketDir);
        Path nas = Files.createDirectories(root.resolve("nas/2026/12/21/SCANNER"));

        // Case 1: Disguised HTML/script manifest missing %PDF- magic header
        String uuidBadPdf = "44444444-4444-4444-8444-444444444444";
        writeStagingCandidateUff(
                nas.resolve(uuidBadPdf + ".uff"),
                uuidBadPdf,
                "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8),
                "<RadInstrumentData/>".getBytes(StandardCharsets.UTF_8)
        );

        // Case 2: Valid %PDF- manifest paired with XXE .n42 spectrum
        String uuidBadN42 = "55555555-5555-4555-8555-555555555555";
        String xxeN42 = "<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE RadInstrumentData [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>\n"
                + "<RadInstrumentData><Remark>&xxe;</Remark></RadInstrumentData>";
        writeStagingCandidateUff(
                nas.resolve(uuidBadN42 + ".uff"),
                uuidBadN42,
                "%PDF-1.7\n%%EOF\n".getBytes(StandardCharsets.UTF_8),
                xxeN42.getBytes(StandardCharsets.UTF_8)
        );

        CargoUffManager mgr = new CargoUffManager(
                root.resolve("uff-state"),
                LoggerFactory.getLogger(UffAdversarialParserTest.class),
                () -> store
        );
        try {
            mgr.updateConfig(true, "local", "", "", root.resolve("nas").toString(),
                    "", "", null, false, 60, true);

            // Disguised PDF rejected BEFORE bucketStore.putObject writes ref, pdf, or n42
            assertThrows(IllegalArgumentException.class, () -> mgr.stageForAdjudication(uuidBadPdf));
            assertFalse("Ref JSON must not be written when manifest PDF fails magic check",
                    store.objectExists(Constants.ADJUDICATION_BUCKET, "uff-link-" + uuidBadPdf + ".uffref.json"));
            assertFalse("Disguised PDF must never be persisted to bucket",
                    store.objectExists(Constants.ADJUDICATION_BUCKET, "uff-manifest-" + uuidBadPdf + ".pdf"));
            assertFalse("N42 must not be persisted when manifest PDF fails validation",
                    store.objectExists(Constants.ADJUDICATION_BUCKET, "uff-spectrum-" + uuidBadPdf + ".n42"));

            // XXE N42 rejected BEFORE bucketStore.putObject writes ref, pdf, or n42
            assertThrows(IllegalArgumentException.class, () -> mgr.stageForAdjudication(uuidBadN42));
            assertFalse("Ref JSON must not be written when embedded N42 fails XXE validation",
                    store.objectExists(Constants.ADJUDICATION_BUCKET, "uff-link-" + uuidBadN42 + ".uffref.json"));
            assertFalse("Manifest PDF must not be persisted when embedded N42 fails XXE validation",
                    store.objectExists(Constants.ADJUDICATION_BUCKET, "uff-manifest-" + uuidBadN42 + ".pdf"));
            assertFalse("XXE N42 must never be persisted to bucket",
                    store.objectExists(Constants.ADJUDICATION_BUCKET, "uff-spectrum-" + uuidBadN42 + ".n42"));
        } finally {
            mgr.shutdown();
        }
    }

    // --- Synthetic binary ZIP/UFF builders ---

    private static void writeStagingCandidateUff(Path dest, String uuid, byte[] pdfBytes, byte[] n42Bytes) throws IOException {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <UFF xmlns="http://tempuri.org/UFF3.0.xsd">
                  <Id>%s</Id>
                  <Target>
                    <EventId>11111111-2222-4333-8444-555555555555</EventId>
                    <TimeStamp>2026-12-21T10:00:00Z</TimeStamp>
                    <Document><URI>manifest.pdf</URI><Type>Manifest</Type></Document>
                  </Target>
                  <Scan>
                    <EventId>66666666-7777-4888-8999-aaaaaaaaaaaa</EventId>
                    <TimeStamp>2026-12-21T10:00:00Z</TimeStamp>
                    <OutputFile><FileId>rad-1</FileId><URI>spectrum.n42</URI><Type>RadiationDetection</Type></OutputFile>
                  </Scan>
                </UFF>
                """.formatted(uuid);
        writeRawZip(dest, Map.of(
                "version", "3.0".getBytes(StandardCharsets.UTF_8),
                uuid + ".xml", xml.getBytes(StandardCharsets.UTF_8),
                "event11111111222243338444555555555555/manifest.pdf", pdfBytes,
                "event66666666777748888999aaaaaaaaaaaa/spectrum.n42", n42Bytes
        ));
    }

    private static Path writeRawZip(Path dest, Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (var e : files.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        Files.write(dest, bos.toByteArray());
        return dest;
    }

    private static UffSeekableSource inMemorySource(byte[] bytes) {
        return new UffSeekableSource() {
            @Override public long size() { return bytes.length; }
            @Override public int readAt(long position, byte[] buffer, int offset, int length) {
                if (length == 0) return 0;
                if (position < 0 || position >= bytes.length) return -1;
                int n = (int) Math.min(length, bytes.length - position);
                System.arraycopy(bytes, (int) position, buffer, offset, n);
                return n;
            }
            @Override public void close() {}
        };
    }

    private static byte[] buildZip64LocatorWithOffset(long z64EocdOffset) {
        ByteBuffer bb = ByteBuffer.allocate(64 + 20 + 22).order(ByteOrder.LITTLE_ENDIAN);
        bb.position(64);
        // ZIP64 EOCD Locator (20 bytes)
        bb.putInt(0x07064b50);
        bb.putInt(0);
        bb.putLong(z64EocdOffset);
        bb.putInt(1);
        // Standard EOCD (22 bytes) with 0xFFFFFFFF markers
        bb.putInt(0x06054b50);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 1);
        bb.putShort((short) 1);
        bb.putInt(0xFFFFFFFF);
        bb.putInt(0xFFFFFFFF);
        bb.putShort((short) 0);
        return bb.array();
    }

    private static byte[] buildZip64ArchiveWithCdBounds(long cdOffset, long cdSize) {
        ByteBuffer bb = ByteBuffer.allocate(56 + 20 + 22).order(ByteOrder.LITTLE_ENDIAN);
        // ZIP64 EOCD at offset 0 (56 bytes)
        bb.putInt(0x06064b50);
        bb.putLong(44L);
        bb.putShort((short) 45);
        bb.putShort((short) 45);
        bb.putInt(0);
        bb.putInt(0);
        bb.putLong(1L);
        bb.putLong(1L);
        bb.putLong(cdSize);
        bb.putLong(cdOffset);
        // ZIP64 Locator (20 bytes) pointing to offset 0
        bb.putInt(0x07064b50);
        bb.putInt(0);
        bb.putLong(0L);
        bb.putInt(1);
        // EOCD (22 bytes)
        bb.putInt(0x06054b50);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 1);
        bb.putShort((short) 1);
        bb.putInt(0xFFFFFFFF);
        bb.putInt(0xFFFFFFFF);
        bb.putShort((short) 0);
        return bb.array();
    }

    private static byte[] buildRawSingleEntryZipWithZip64Extra(
            String entryName, long uncompSize, long compSize, long locOffset) {
        byte[] nameBytes = entryName.getBytes(StandardCharsets.UTF_8);
        byte[] extra = ByteBuffer.allocate(4 + 24).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) 0x0001)
                .putShort((short) 24)
                .putLong(uncompSize)
                .putLong(compSize)
                .putLong(locOffset)
                .array();
        int locSize = 30 + nameBytes.length;
        int cenSize = 46 + nameBytes.length + extra.length;
        ByteBuffer bb = ByteBuffer.allocate(locSize + cenSize + 22).order(ByteOrder.LITTLE_ENDIAN);
        // Dummy local file header
        bb.putInt(0x04034b50);
        bb.position(26);
        bb.putShort((short) nameBytes.length);
        bb.putShort((short) 0);
        bb.put(nameBytes);
        int cenOff = bb.position();
        // Central directory header with 0xFFFFFFFF sentinels + ZIP64 extra
        bb.putInt(0x02014b50);
        bb.putShort((short) 45);
        bb.putShort((short) 45);
        bb.putShort((short) 0);
        bb.putShort((short) 0); // STORED
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putInt(0);
        bb.putInt(0xFFFFFFFF);
        bb.putInt(0xFFFFFFFF);
        bb.putShort((short) nameBytes.length);
        bb.putShort((short) extra.length);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putInt(0);
        bb.putInt(0xFFFFFFFF);
        bb.put(nameBytes);
        bb.put(extra);
        // EOCD
        bb.putInt(0x06054b50);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 1);
        bb.putShort((short) 1);
        bb.putInt(cenSize);
        bb.putInt(cenOff);
        bb.putShort((short) 0);
        return bb.array();
    }

    private static byte[] buildRawTwoEntryZip(String name1, String name2) {
        byte[] n1 = name1.getBytes(StandardCharsets.UTF_8);
        byte[] n2 = name2.getBytes(StandardCharsets.UTF_8);
        byte[] payload = "ok".getBytes(StandardCharsets.UTF_8);
        int loc1Off = 0;
        int loc2Off = 30 + n1.length + payload.length;
        int cenOff = loc2Off + 30 + n2.length + payload.length;
        int cenSize = (46 + n1.length) + (46 + n2.length);

        ByteBuffer bb = ByteBuffer.allocate(cenOff + cenSize + 22).order(ByteOrder.LITTLE_ENDIAN);
        writeStoredLoc(bb, n1, payload);
        writeStoredLoc(bb, n2, payload);
        writeStoredCen(bb, n1, payload.length, loc1Off);
        writeStoredCen(bb, n2, payload.length, loc2Off);
        bb.putInt(0x06054b50);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 2);
        bb.putShort((short) 2);
        bb.putInt(cenSize);
        bb.putInt(cenOff);
        bb.putShort((short) 0);
        return bb.array();
    }

    private static void writeStoredLoc(ByteBuffer bb, byte[] name, byte[] payload) {
        bb.putInt(0x04034b50);
        bb.putShort((short) 20);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putInt(0);
        bb.putInt(payload.length);
        bb.putInt(payload.length);
        bb.putShort((short) name.length);
        bb.putShort((short) 0);
        bb.put(name);
        bb.put(payload);
    }

    private static void writeStoredCen(ByteBuffer bb, byte[] name, int len, int locOff) {
        bb.putInt(0x02014b50);
        bb.putShort((short) 20);
        bb.putShort((short) 20);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putInt(0);
        bb.putInt(len);
        bb.putInt(len);
        bb.putShort((short) name.length);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putInt(0);
        bb.putInt(locOff);
        bb.put(name);
    }

    private static byte[] rawDeflate(byte[] input) {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION, true);
        deflater.setInput(input);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        while (!deflater.finished()) {
            int n = deflater.deflate(buf);
            out.write(buf, 0, n);
        }
        deflater.end();
        return out.toByteArray();
    }

    private static byte[] buildSingleDeflatedEntryZip(String entryName, byte[] compressed, long claimedUncompSize) {
        byte[] name = entryName.getBytes(StandardCharsets.UTF_8);
        CRC32 crc = new CRC32();
        int locLen = 30 + name.length + compressed.length;
        int cenLen = 46 + name.length;
        ByteBuffer bb = ByteBuffer.allocate(locLen + cenLen + 22).order(ByteOrder.LITTLE_ENDIAN);
        // Local header
        bb.putInt(0x04034b50);
        bb.putShort((short) 20);
        bb.putShort((short) 0);
        bb.putShort((short) 8); // DEFLATED
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putInt((int) crc.getValue());
        bb.putInt(compressed.length);
        bb.putInt((int) claimedUncompSize);
        bb.putShort((short) name.length);
        bb.putShort((short) 0);
        bb.put(name);
        bb.put(compressed);
        // Central directory
        bb.putInt(0x02014b50);
        bb.putShort((short) 20);
        bb.putShort((short) 20);
        bb.putShort((short) 0);
        bb.putShort((short) 8); // DEFLATED
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putInt((int) crc.getValue());
        bb.putInt(compressed.length);
        bb.putInt((int) claimedUncompSize);
        bb.putShort((short) name.length);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putInt(0);
        bb.putInt(0);
        bb.put(name);
        // EOCD
        bb.putInt(0x06054b50);
        bb.putShort((short) 0);
        bb.putShort((short) 0);
        bb.putShort((short) 1);
        bb.putShort((short) 1);
        bb.putInt(cenLen);
        bb.putInt(locLen);
        bb.putShort((short) 0);
        return bb.array();
    }
}
