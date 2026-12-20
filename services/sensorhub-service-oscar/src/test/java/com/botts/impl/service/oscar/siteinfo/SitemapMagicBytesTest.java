package com.botts.impl.service.oscar.siteinfo;

import com.botts.api.service.bucket.IBucketService;
import com.botts.impl.service.bucket.filesystem.FileSystemBucketStore;
import com.botts.impl.service.oscar.Constants;
import com.botts.impl.service.oscar.OSCARServiceModule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

/**
 * Verifies SitemapDiagramHandler enforces PNG/JPEG magic bytes before writing to the sitemap bucket.
 */
public class SitemapMagicBytesTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void rejectsHtmlAndSvgPolyglotsAndAcceptsValidPngAndJpegBeforePersisting() throws Exception {
        FileSystemBucketStore store = new FileSystemBucketStore(tmp.newFolder("sitemap-buckets").toPath());
        IBucketService bucketSvc = (IBucketService) Proxy.newProxyInstance(
                IBucketService.class.getClassLoader(),
                new Class<?>[] {IBucketService.class},
                (proxy, method, args) -> "getBucketStore".equals(method.getName()) ? store : null);
        SitemapDiagramHandler handler = new SitemapDiagramHandler(bucketSvc, null, new OSCARServiceModule());

        // HTML polyglot disguised as .png must throw BEFORE writing anything to disk
        byte[] htmlPolyglot = "<html><body><script>alert(1)</script></body></html>".getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> {
            try (OutputStream out = handler.handleUpload("evil.png")) {
                out.write(htmlPolyglot);
            }
        });
        assertFalse("polyglot must not be persisted in sitemap bucket",
                store.objectExists(Constants.SITE_MAP_BUCKET, "evil.png"));

        // SVG disguised as .jpg must throw BEFORE writing anything to disk
        byte[] svgPolyglot = "<svg xmlns='http://www.w3.org/2000/svg'><script>alert(1)</script></svg>"
                .getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> {
            try (OutputStream out = handler.handleUpload("evil.jpg")) {
                out.write(svgPolyglot);
            }
        });
        assertFalse("svg polyglot must not be persisted",
                store.objectExists(Constants.SITE_MAP_BUCKET, "evil.jpg"));

        // Valid PNG magic header persists cleanly
        byte[] validPng = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D};
        try (OutputStream out = handler.handleUpload("site.png")) {
            out.write(validPng);
        }
        assertTrue(store.objectExists(Constants.SITE_MAP_BUCKET, "site.png"));

        // Valid JPEG magic header persists cleanly
        byte[] validJpeg = new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 'J', 'F', 'I', 'F'};
        try (OutputStream out = handler.handleUpload("site.jpeg")) {
            out.write(validJpeg);
        }
        assertTrue(store.objectExists(Constants.SITE_MAP_BUCKET, "site.jpeg"));
    }
}
