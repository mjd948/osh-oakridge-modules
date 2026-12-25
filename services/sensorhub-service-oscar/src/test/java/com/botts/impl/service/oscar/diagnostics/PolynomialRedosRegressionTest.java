/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.diagnostics;

import com.botts.impl.service.oscar.extensions.SopPackManager;
import org.junit.Test;
import org.sensorhub.impl.utils.rad.security.DynamicTrustManagerRegistry;
import org.sensorhub.impl.utils.rad.webid.IsotopeLibraryClassifier;
import org.sensorhub.impl.utils.rad.webid.SpectroscopyAnalysisInput;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Verifies linear-time behavior against adversarial inputs on regexes fixed for
 * CodeQL {@code java/polynomial-redos} alerts.
 */
public class PolynomialRedosRegressionTest {

    @Test
    public void supportBundleRedactorHandlesPathologicalInputsInLinearTime() {
        String unclosedPems = "-----BEGIN PRIVATE KEY-----\n".repeat(4_000);
        String longCookies = "Cookie: a=1; " + "-".repeat(120_000) + "\n";
        String longEmailNoise = "b%".repeat(60_000) + "\n";
        String longKvNoise = "a".repeat(120_000) + ": x\n";
        String longUriNoise = "a".repeat(120_000) + "://host/path\n";

        long startNs = System.nanoTime();
        String combined = unclosedPems + longCookies + longEmailNoise + longKvNoise + longUriNoise;
        SupportBundleRedactor.RedactionStats stats = new SupportBundleRedactor.RedactionStats();
        String redacted = SupportBundleRedactor.redactText(combined, stats);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        assertNotNull(redacted);
        assertTrue("Expected linear-time redaction (<2000ms), took " + elapsedMs + "ms", elapsedMs < 2_000L);

        // Verify valid PEM block and email/cookie redaction still work as expected
        String sample = "-----BEGIN RSA PRIVATE KEY-----\nSECRET\n-----END RSA PRIVATE KEY-----\n"
                + "Cookie: sid=abc123; csrf=xyz789\nuser.name@example.org\n";
        SupportBundleRedactor.RedactionStats s2 = new SupportBundleRedactor.RedactionStats();
        String r2 = SupportBundleRedactor.redactText(sample, s2);
        assertFalse(r2.contains("SECRET"));
        assertFalse(r2.contains("abc123"));
        assertFalse(r2.contains("xyz789"));
        assertFalse(r2.contains("user.name@example.org"));
        assertEquals(1, s2.pemBlocksRedacted());
    }

    @Test
    public void dynamicTrustManagerRegistryRejectsPathologicalBeginWhitespaceQuickly() {
        String adversarial = "-----BEGIN " + "\t".repeat(250_000) + "NOT_A_KEY";
        long startNs = System.nanoTime();
        try {
            DynamicTrustManagerRegistry.parseAndValidateCertificates(
                    "bad.pem", adversarial.getBytes(StandardCharsets.ISO_8859_1));
            fail("Expected invalid PEM bytes to be rejected");
        } catch (Exception expected) {
            // expected
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertTrue("Expected linear-time PEM validation (<2000ms), took " + elapsedMs + "ms", elapsedMs < 2_000L);
    }

    @Test
    public void isotopeLibraryClassifierHandlesUnclosedChannelTagsInLinearTime() {
        IsotopeLibraryClassifier classifier = new IsotopeLibraryClassifier(
                "test-lib",
                "1.0",
                "override",
                List.of(new IsotopeLibraryClassifier.IsotopeDefinition("Cs-137", "Industrial", List.of(661.7), 20.0, 3.5))
        );
        String adversarialXml = "<ChannelData>".repeat(10_000) + "<LiveTime>".repeat(10_000);
        SpectroscopyAnalysisInput input = new SpectroscopyAnalysisInput(
                adversarialXml.getBytes(StandardCharsets.UTF_8),
                "adversarial.n42",
                null,
                null,
                adversarialXml,
                "TestRIID",
                false
        );

        long startNs = System.nanoTime();
        classifier.analyze(input);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertTrue("Expected linear-time N42 regex scan (<2000ms), took " + elapsedMs + "ms", elapsedMs < 2_000L);
    }

    @Test
    public void sopPackManagerHandlesPathologicalHtmlSpacingInLinearTime() throws Exception {
        Path tempDir = Files.createTempDirectory("oscar-sop-redos-");
        try {
            SopPackManager mgr = new SopPackManager(tempDir, LoggerFactory.getLogger(PolynomialRedosRegressionTest.class));
            String pad = "<" + " ".repeat(60_000) + "30 s and <A" + " ".repeat(60_000);
            String json = "{\"schema\":\"org.oscar.sop-pack\",\"schemaVersion\":\"1.0\",\"packId\":\"redos-test\","
                    + "\"organizationName\":\"" + pad + "\",\"scenarios\":[],\"dispositionCodes\":[]}";
            long startNs = System.nanoTime();
            try {
                mgr.uploadSop("redos.json", json.getBytes(StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignored) {
                // Validation error on empty scenarios/tags is expected; must finish quickly
            }
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            assertTrue("Expected linear-time SOP validation (<2000ms), took " + elapsedMs + "ms", elapsedMs < 2_000L);
        } finally {
            Files.walk(tempDir).sorted((a, b) -> b.getNameCount() - a.getNameCount())
                    .forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                    });
        }
    }
}
