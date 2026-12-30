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
import com.botts.impl.service.oscar.diagnostics.GatewayTlsCertInspector;
import com.botts.impl.service.oscar.diagnostics.SystemDiagnosticsServlet;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector;
import com.botts.impl.service.oscar.diagnostics.health.MaintenanceHandoffService.HandoffPackageResult;
import com.botts.impl.service.oscar.diagnostics.health.MaintenanceHandoffService.KnownTargetDirectory;
import com.botts.impl.service.oscar.diagnostics.health.MaintenanceHandoffService.PublicKeyInfo;
import com.botts.impl.service.oscar.diagnostics.health.MaintenanceHandoffService.SiteInfo;
import com.botts.impl.service.oscar.diagnostics.health.MaintenanceHandoffService.VerificationResult;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AckMetadata;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AnnotationScopeType;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceAnnotation;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceCategory;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.security.OscarServletSecurity;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.slf4j.LoggerFactory;

import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.interfaces.EdECPrivateKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Comprehensive verification of Ed25519 Maintenance Handoff export (JSON/CSV/Multi-Frame QR),
 * RFC 9285 Base45, RFC 1950 zip-bomb-safe QR transport, Closed-Loop Idempotent Service Receipt
 * import, REST RBAC/bounds, and deterministic cross-language golden test vector export.
 */
public class MaintenanceHandoffServiceTest {

    private static final Pattern QR_ALPHANUMERIC_PATTERN = Pattern.compile("^[0-9A-Z $%*+\\-./:]+$");
    private static final Gson PRETTY_GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().setPrettyPrinting().create();
    private static final Gson COMPACT_GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    // =========================================================================
    // 1. Ed25519 Key Lifecycle, RFC 8032 Derivation, Persistence & Signatures
    // =========================================================================

    @Test
    public void ed25519PublicKeyDerivationMatchesRfc8032AndJdkKeyPairGenerator() throws Exception {
        // RFC 8032 Section 7.1 Test Vector 1
        byte[] rfcSeed = hexToBytes("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60");
        byte[] rfcExpectedPub = hexToBytes("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
        byte[] derived = MaintenanceHandoffService.deriveEd25519PublicKeyFromSeed(rfcSeed);
        assertArrayEquals("Derived Ed25519 public key must match RFC 8032 Test Vector 1", rfcExpectedPub, derived);

        // Cross-check against 5 freshly generated JDK 25 Ed25519 keypairs
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        for (int i = 0; i < 5; i++) {
            KeyPair kp = kpg.generateKeyPair();
            byte[] seed = ((EdECPrivateKey) kp.getPrivate()).getBytes().orElseThrow();
            byte[] jdkSpki = kp.getPublic().getEncoded();
            byte[] jdkRawPub = Arrays.copyOfRange(jdkSpki, 12, 44);
            assertArrayEquals("Derived raw public key must match JDK KeyPairGenerator",
                    jdkRawPub, MaintenanceHandoffService.deriveEd25519PublicKeyFromSeed(seed));
        }
    }

    @Test
    public void ed25519KeyPersistsWith0600ReloadsIdenticallyAndDetectsTampering() throws Exception {
        Path healthRoot = tempFolder.newFolder("handoff-key-root").toPath();
        Clock clock = Clock.fixed(Instant.parse("2026-12-04T12:00:00Z"), ZoneOffset.UTC);

        MaintenanceHandoffService svc1 = new MaintenanceHandoffService(
                healthRoot, clock, LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class));
        PublicKeyInfo pk1 = svc1.getPublicKeyInfo();

        Path keyFile = healthRoot.resolve(MaintenanceHandoffService.SIGNING_KEY_FILE_NAME);
        assertTrue("PKCS#8 private key file must be persisted", Files.isRegularFile(keyFile));
        assertTrue("Key file size should be bounded PKCS#8", Files.size(keyFile) >= 48 && Files.size(keyFile) <= 256);

        // Verify POSIX 0600 (rw-------) permissions where supported
        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(keyFile);
            assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), perms);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem
        }

        // Verify SPKI PEM <-> raw 32-byte publicKeyB64 <-> keyFingerprintSha256 <-> keyId consistency
        assertEquals("Ed25519", pk1.algorithm());
        assertEquals(64, pk1.keyFingerprintSha256().length());
        assertEquals(pk1.keyFingerprintSha256().substring(0, 16), pk1.keyId());
        assertTrue(pk1.publicKeyPem().startsWith("-----BEGIN PUBLIC KEY-----\n"));
        assertTrue(pk1.publicKeyPem().endsWith("-----END PUBLIC KEY-----\n"));

        byte[] spkiFromPem = decodePemBody(pk1.publicKeyPem());
        assertEquals(44, spkiFromPem.length);
        assertEquals(pk1.keyFingerprintSha256(), sha256HexLower(spkiFromPem));
        byte[] rawFromB64 = Base64.getUrlDecoder().decode(pk1.publicKeyB64());
        assertEquals(32, rawFromB64.length);
        assertArrayEquals(Arrays.copyOfRange(spkiFromPem, 12, 44), rawFromB64);

        // Simulate process restart: reload from same directory and verify identical key & cross-verification
        MaintenanceHandoffService svc2 = new MaintenanceHandoffService(
                healthRoot, clock, LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class));
        PublicKeyInfo pk2 = svc2.getPublicKeyInfo();
        assertEquals(pk1, pk2);

        List<DiagnosticIndicator> sampleIndicators = buildSampleIndicators();
        SiteInfo site = new SiteInfo("Example Port Terminal", "4.1.1", "example-site-01", 8, 7, 3);
        HandoffPackageResult pkg = svc2.buildHandoffPackage(
                "json", null, List.of(), null, true, site, sampleIndicators, buildSampleAnnotations());

        // Valid verification (unpinned & pinned)
        VerificationResult ok = MaintenanceHandoffService.verifyHandoffEnvelope(pkg.responsePayload(), pk1.publicKeyB64());
        assertTrue("Valid signature must verify: " + ok.error(), ok.valid());
        assertEquals(pk1.keyId(), ok.keyId());
        assertEquals(pk1.keyFingerprintSha256(), ok.keyFingerprintSha256());
        assertNotNull(ok.payload());

        // Tamper 1: flip a bit in signatureB64
        Map<String, Object> tamperedSig = deepCopyMap(pkg.responsePayload());
        @SuppressWarnings("unchecked")
        Map<String, Object> sigMap = (Map<String, Object>) tamperedSig.get("signature");
        byte[] sigBytes = Base64.getUrlDecoder().decode((String) sigMap.get("signatureB64"));
        sigBytes[0] ^= 0x01;
        sigMap.put("signatureB64", Base64.getUrlEncoder().withoutPadding().encodeToString(sigBytes));
        VerificationResult badSig = MaintenanceHandoffService.verifyHandoffEnvelope(tamperedSig, pk1.publicKeyB64());
        assertFalse("Tampered Ed25519 signature must fail", badSig.valid());

        // Tamper 2: modify payloadB64 without re-signing
        Map<String, Object> tamperedPayloadB64 = deepCopyMap(pkg.responsePayload());
        String origPayloadJson = new String(Base64.getUrlDecoder().decode((String) tamperedPayloadB64.get("payloadB64")),
                StandardCharsets.UTF_8);
        String alteredJson = origPayloadJson.replace("Lane 2", "Lane 9");
        tamperedPayloadB64.put("payloadB64", Base64.getUrlEncoder().withoutPadding()
                .encodeToString(alteredJson.getBytes(StandardCharsets.UTF_8)));
        assertFalse("Modified payloadB64 must fail",
                MaintenanceHandoffService.verifyHandoffEnvelope(tamperedPayloadB64, pk1.publicKeyB64()).valid());

        // Tamper 3: modify human-readable embedded payload while leaving signed payloadB64 untouched
        Map<String, Object> tamperedEmbedded = deepCopyMap(pkg.responsePayload());
        @SuppressWarnings("unchecked")
        Map<String, Object> embeddedPayload = (Map<String, Object>) tamperedEmbedded.get("payload");
        embeddedPayload.put("handoffId", "mh-forged-id");
        VerificationResult badEmbedded = MaintenanceHandoffService.verifyHandoffEnvelope(tamperedEmbedded, pk1.publicKeyB64());
        assertFalse("Desynchronized embedded payload must fail", badEmbedded.valid());

        // Tamper 4: verify against a different pinned key (in-memory fallback service with stateDir == null)
        MaintenanceHandoffService ephemeralSvc = new MaintenanceHandoffService(
                null, clock, LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class));
        PublicKeyInfo otherPk = ephemeralSvc.getPublicKeyInfo();
        assertNotEquals(pk1.publicKeyB64(), otherPk.publicKeyB64());
        assertFalse("Mismatched pinned public key must fail",
                MaintenanceHandoffService.verifyHandoffEnvelope(pkg.responsePayload(), otherPk.publicKeyB64()).valid());

        // Security hygiene: ensure PKCS#8 private key bytes never appear in exported JSON or public-key map
        String pkcs8B64 = Base64.getEncoder().encodeToString(Files.readAllBytes(keyFile));
        String exportedJson = COMPACT_GSON.toJson(pkg.responsePayload());
        assertFalse(exportedJson.contains(pkcs8B64));
        assertFalse(exportedJson.contains("PRIVATE KEY"));
    }

    // =========================================================================
    // 2. Base45 (RFC 9285), Zlib (RFC 1950), Multi-Frame QR & Zip-Bomb Guards
    // =========================================================================

    @Test
    public void base45MatchesRfc9285VectorsAndRejectsMalformedInputs() {
        assertEquals("", MaintenanceHandoffService.base45Encode(new byte[0]));
        assertArrayEquals(new byte[0], MaintenanceHandoffService.base45Decode(""));

        assertEquals("BB8", MaintenanceHandoffService.base45Encode("AB".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("%69 VD92EX0", MaintenanceHandoffService.base45Encode("Hello!!".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("UJCLQE7W581", MaintenanceHandoffService.base45Encode("base-45".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("QED8WEX0", MaintenanceHandoffService.base45Encode("ietf!".getBytes(StandardCharsets.US_ASCII)));

        assertEquals("AB", new String(MaintenanceHandoffService.base45Decode("BB8"), StandardCharsets.US_ASCII));
        assertEquals("Hello!!", new String(MaintenanceHandoffService.base45Decode("%69 VD92EX0"), StandardCharsets.US_ASCII));
        assertEquals("base-45", new String(MaintenanceHandoffService.base45Decode("UJCLQE7W581"), StandardCharsets.US_ASCII));
        assertEquals("ietf!", new String(MaintenanceHandoffService.base45Decode("QED8WEX0"), StandardCharsets.US_ASCII));

        // Exhaustive all-byte round-trip
        byte[] allBytes = new byte[256];
        for (int i = 0; i < 256; i++) {
            allBytes[i] = (byte) i;
        }
        String enc = MaintenanceHandoffService.base45Encode(allBytes);
        assertTrue(QR_ALPHANUMERIC_PATTERN.matcher(enc).matches());
        assertArrayEquals(allBytes, MaintenanceHandoffService.base45Decode(enc));

        // Reject len % 3 == 1
        assertThrows(IllegalArgumentException.class, () -> MaintenanceHandoffService.base45Decode("A"));
        assertThrows(IllegalArgumentException.class, () -> MaintenanceHandoffService.base45Decode("BB8A"));
        // Reject invalid characters (lowercase, punctuation outside QR Alphanumeric)
        assertThrows(IllegalArgumentException.class, () -> MaintenanceHandoffService.base45Decode("ab8"));
        assertThrows(IllegalArgumentException.class, () -> MaintenanceHandoffService.base45Decode("BB="));
        // Reject integer overflow in 3-char (val > 65535) and 2-char (val > 255) blocks
        assertThrows(IllegalArgumentException.class, () -> MaintenanceHandoffService.base45Decode(":::"));
        assertThrows(IllegalArgumentException.class, () -> MaintenanceHandoffService.base45Decode("::"));
    }

    @Test
    public void multiFrameQrSupportsOutOfOrderDeduplicationAndRejectsCorruptionAndZipBombs() throws Exception {
        // Construct pseudo-random high-entropy JSON payload large enough to span >= 3 QR frames (> 1800 Base45 chars)
        Random rng = new Random(42L);
        StringBuilder bigJson = new StringBuilder("{\"schema\":\"org.oscar.service-receipt\",\"version\":1,\"blob\":\"");
        byte[] rawNoise = new byte[2_200];
        rng.nextBytes(rawNoise);
        bigJson.append(Base64.getUrlEncoder().withoutPadding().encodeToString(rawNoise)).append("\"}");
        byte[] wireBytes = bigJson.toString().getBytes(StandardCharsets.UTF_8);

        List<String> frames = MaintenanceHandoffService.encodeQrFrames(MaintenanceHandoffService.RECEIPT_QR_PREFIX, wireBytes);
        assertTrue("High-entropy payload should span >= 3 QR frames (got " + frames.size() + ")", frames.size() >= 3);
        for (String frame : frames) {
            assertTrue("Frame must be 100% QR Alphanumeric mode: " + frame,
                    QR_ALPHANUMERIC_PATTERN.matcher(frame).matches());
            int colon = frame.indexOf(':', MaintenanceHandoffService.RECEIPT_QR_PREFIX.length());
            String chunk = frame.substring(colon + 1);
            assertTrue("Chunk length must be <= 900", chunk.length() <= MaintenanceHandoffService.MAX_QR_CHUNK_CHARS);
        }

        // Out-of-order + duplicate frame reassembly
        List<String> shuffledWithDup = new ArrayList<>(frames);
        Collections.reverse(shuffledWithDup);
        shuffledWithDup.add(frames.get(0));
        byte[] decoded = MaintenanceHandoffService.decodeQrFrames(
                MaintenanceHandoffService.RECEIPT_QR_PREFIX, shuffledWithDup);
        assertArrayEquals(wireBytes, decoded);

        // Wrong prefix rejected
        assertThrows(IllegalArgumentException.class, () ->
                MaintenanceHandoffService.decodeQrFrames(MaintenanceHandoffService.HANDOFF_QR_PREFIX, frames));

        // Missing frame rejected
        assertThrows(IllegalArgumentException.class, () ->
                MaintenanceHandoffService.decodeQrFrames(
                        MaintenanceHandoffService.RECEIPT_QR_PREFIX, frames.subList(0, frames.size() - 1)));

        // Conflicting duplicate rejected
        List<String> conflictingDup = new ArrayList<>(frames);
        String f0 = frames.get(0);
        char flipped = f0.endsWith("0") ? '1' : '0';
        conflictingDup.add(f0.substring(0, f0.length() - 1) + flipped);
        assertThrows(IllegalArgumentException.class, () ->
                MaintenanceHandoffService.decodeQrFrames(MaintenanceHandoffService.RECEIPT_QR_PREFIX, conflictingDup));

        // Mismatched MSG_ID rejected
        List<String> mismatchedMsgId = new ArrayList<>(frames);
        mismatchedMsgId.set(1, mismatchedMsgId.get(1).replaceFirst("/[0-9A-F]{8}:", "/DEADBEEF:"));
        assertThrows(IllegalArgumentException.class, () ->
                MaintenanceHandoffService.decodeQrFrames(MaintenanceHandoffService.RECEIPT_QR_PREFIX, mismatchedMsgId));

        // Zip bomb: 512 KiB of zeros compresses to ~550 bytes (< 32 KiB) but exceeds MAX_QR_DECOMPRESSED_BYTES (262 KiB)
        byte[] bombRaw = new byte[512 * 1024];
        byte[] bombCompressed = MaintenanceHandoffService.zlibCompress(bombRaw);
        assertTrue("Zip bomb compressed form should be tiny", bombCompressed.length < 2_000);
        String bombMsgId = sha256HexLower(bombCompressed).toUpperCase().substring(0, 8);
        String bombFrame = MaintenanceHandoffService.RECEIPT_QR_PREFIX + "1/1/" + bombMsgId + ":"
                + MaintenanceHandoffService.base45Encode(bombCompressed);
        IllegalArgumentException bombEx = assertThrows(IllegalArgumentException.class, () ->
                MaintenanceHandoffService.decodeQrFrames(
                        MaintenanceHandoffService.RECEIPT_QR_PREFIX, List.of(bombFrame)));
        assertTrue(bombEx.getMessage().contains("exceeds maximum"));
    }

    @Test
    public void qrModeAutomaticallyTrimsLarge50LaneSiteAndResignsValidEnvelope() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-04T12:00:00Z"), ZoneOffset.UTC);
        MaintenanceHandoffService svc = new MaintenanceHandoffService(
                null, clock, LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class));

        List<DiagnosticIndicator> fiftyLaneIssues = new ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            DiagnosticIndicator ind = new DiagnosticIndicator();
            ind.indicatorId = "ind-lane-" + i;
            ind.targetUid = "urn:osh:system:lane:lane-" + i;
            ind.targetLabel = "Lane " + i;
            ind.domain = "SENSORS";
            ind.subsystemType = "GAMMA";
            ind.equipmentFamily = "RAPISCAN_RPM";
            ind.dtcCode = (i % 2 == 0) ? "DIAG-GAMMA-DIURNAL" : "DIAG-GAMMA-DRIFT";
            ind.ruleId = "oscar.builtin.gamma.diurnal-oscillation";
            ind.ruleVersion = "4.1.0";
            ind.severity = (i <= 3) ? "CRITICAL" : "MAINTENANCE";
            ind.state = IndicatorState.ACTIVE.name();
            ind.observedText = "Observed multi-day diurnal swing of " + (20 + i) + "% on detector pillar " + i + " across clean hours.";
            ind.operatorImpact = "Elevated background drift reduces alarm sensitivity margin during midday ambient temperature peaks.";
            ind.possibleCauses = List.of("Cause A " + i, "Cause B " + i, "Cause C " + i, "Cause D " + i, "Cause E " + i);
            ind.recommendedChecks = List.of("Check 1 " + i, "Check 2 " + i, "Check 3 " + i, "Check 4 " + i, "Check 5 " + i);
            ind.firstSeenAt = "2026-12-01T00:00:00Z";
            ind.lastSeenAt = "2026-12-04T12:00:00Z";
            ind.occurrenceCount = 12 + i;
            ind.metrics = Map.of("swingPct", 22.5 + i, "peerRatio", 3.4);
            fiftyLaneIssues.add(ind);
        }

        List<ServiceAnnotation> manyAnnotations = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            manyAnnotations.add(new ServiceAnnotation(
                    "ann-" + i, "LANE", "urn:osh:system:lane:lane-" + i, "Lane " + i,
                    "2026-11-" + String.format("%02d", i) + "T10:00:00Z",
                    "CALIBRATION", "Performed scheduled preventive check and high-voltage plateau verification #" + i,
                    "operator", List.of("ind-lane-" + i)));
        }

        SiteInfo site = new SiteInfo("Fifty Lane Port", "4.1.1", "port-50", 50, 48, 40);
        HandoffPackageResult qrPkg = svc.buildHandoffPackage(
                "qr", null, List.of(), null, true, site, fiftyLaneIssues, manyAnnotations);

        assertTrue("Large 40-issue package should trigger automatic QR trimming", qrPkg.trimmedForQr());
        assertFalse(qrPkg.qrFrames().isEmpty());
        assertTrue(qrPkg.qrFrames().size() <= MaintenanceHandoffService.MAX_QR_FRAMES);

        // Decode directly from QR frames and verify the re-signed Ed25519 signature!
        byte[] wireBytes = MaintenanceHandoffService.decodeQrFrames(
                MaintenanceHandoffService.HANDOFF_QR_PREFIX, qrPkg.qrFrames());
        Map<String, Object> decodedWire = parseJsonToMap(new String(wireBytes, StandardCharsets.UTF_8));
        VerificationResult vr = MaintenanceHandoffService.verifyHandoffEnvelope(
                decodedWire, svc.getPublicKeyInfo().publicKeyB64());
        assertTrue("Trimmed QR handoff envelope must still have valid Ed25519 signature: " + vr.error(), vr.valid());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> history = (List<Map<String, Object>>) vr.payload().get("recentServiceHistory");
        assertEquals(5, history.size());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> issues = (List<Map<String, Object>>) vr.payload().get("issues");
        assertEquals(40, issues.size());
        for (Map<String, Object> iss : issues) {
            @SuppressWarnings("unchecked")
            List<String> causes = (List<String>) iss.get("possibleCauses");
            @SuppressWarnings("unchecked")
            List<String> checks = (List<String>) iss.get("recommendedChecks");
            assertTrue(causes.size() <= 3);
            assertTrue(checks.size() <= 3);
        }
    }

    // =========================================================================
    // 3. CSV Escaping & Formula-Injection Protection
    // =========================================================================

    @Test
    public void csvExportEscapesRfc4180AndNeutralizesSpreadsheetFormulas() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-04T12:00:00Z"), ZoneOffset.UTC);
        MaintenanceHandoffService svc = new MaintenanceHandoffService(
                null, clock, LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class));

        DiagnosticIndicator ind = new DiagnosticIndicator();
        ind.indicatorId = "ind-csv-1";
        ind.targetUid = "urn:osh:system:lane:csv-1";
        ind.targetLabel = "=CMD|' /C calc'!A0";
        ind.domain = "SENSORS";
        ind.subsystemType = "GAMMA";
        ind.equipmentFamily = "RAPISCAN_RPM";
        ind.dtcCode = "DIAG-GAMMA-DRIFT";
        ind.severity = "MAINTENANCE";
        ind.state = "ACTIVE";
        ind.observedText = "+22.5% drift, \"quoted\" text";
        ind.possibleCauses = List.of("-Negative lead", "Normal cause");
        ind.recommendedChecks = List.of("@SUM(A1:A2)");
        ind.firstSeenAt = "2026-12-01T00:00:00Z";
        ind.lastSeenAt = "2026-12-04T12:00:00Z";
        ind.ack = new AckMetadata("DEFER_FOR_MAINTENANCE", "\toperator", "2026-12-04T11:00:00Z", null, "\r=1+1", 22.5, 0);

        SiteInfo site = new SiteInfo("Port Alpha", "4.1.1", "site-1", 1, 1, 1);
        HandoffPackageResult csvPkg = svc.buildHandoffPackage(
                "csv", null, List.of(), null, false, site, List.of(ind), List.of());
        String csv = csvPkg.csvContent();
        assertNotNull(csv);
        String[] lines = csv.split("\r\n");
        assertEquals(2, lines.length);
        assertEquals(
                "handoffId,generatedAt,deploymentName,oscarVersion,targetUid,targetLabel,domain,subsystemType,"
                        + "equipmentFamily,dtcCode,severity,state,observedText,possibleCauses,recommendedChecks,"
                        + "firstSeenAt,lastSeenAt,ackAction,ackAuthor,ackNote",
                lines[0]);
        assertTrue("Leading '=' neutralized", lines[1].contains("'=CMD|' /C calc'!A0"));
        assertTrue("Leading '+' neutralized and comma/quotes escaped",
                lines[1].contains("\"'+22.5% drift, \"\"quoted\"\" text\""));
        assertTrue("Leading '-' neutralized", lines[1].contains("'-Negative lead; Normal cause"));
        assertTrue("Leading '@' neutralized", lines[1].contains("'@SUM(A1:A2)"));
        assertTrue("Leading tab neutralized", lines[1].contains("'\toperator"));
        assertTrue("Leading CR neutralized and quoted", lines[1].contains("\"'\r=1+1\""));
    }

    // =========================================================================
    // 4. Closed-Loop Service Receipt Import (Dry-Run, Commit, Idempotency)
    // =========================================================================

    @Test
    public void serviceReceiptImportDryRunCommitAliasesAndIdempotencyWorkAtomically() throws Exception {
        Instant now = Instant.parse("2026-12-04T14:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path stateDir = tempFolder.newFolder("receipt-state").toPath();
        SubsystemHealthStore store = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class));
        store.saveIndicators(buildSampleIndicators());

        KnownTargetDirectory knownTargets = new KnownTargetDirectory();
        knownTargets.register("urn:osh:system:lane:example-lane-02", "Lane 2", AnnotationScopeType.LANE);
        knownTargets.register("urn:osh:system:lane:example-lane-04", "Lane 4", AnnotationScopeType.LANE);
        knownTargets.register("urn:osh:system:lane:example-lane-07", "Lane 7", AnnotationScopeType.LANE);
        knownTargets.register("urn:osh:system:lane:example-lane-09", "Lane 9", AnnotationScopeType.LANE);
        knownTargets.register("host:server", "OSCAR Host Server", AnnotationScopeType.HOST);

        MaintenanceHandoffService svc = new MaintenanceHandoffService(
                store.rootDir(), clock, LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class));

        JsonObject receipt = JsonParser.parseString("""
                {
                  "schema": "org.oscar.service-receipt",
                  "version": 1,
                  "receiptId": "nmt-rcpt-20261204-001",
                  "sourceSystem": "NMT",
                  "handoffId": "mh-20261204T120000Z-abcdef01",
                  "completedAt": "2026-12-04T13:30:00Z",
                  "technician": "J. Alvarez",
                  "entries": [
                    {
                      "indicatorId": "ind-lane2-hv",
                      "externalTicketId": "WO-1001",
                      "serviceCategory": "PMT_REPLACEMENT",
                      "workPerformed": "Replaced shorted PMT HV divider and re-tested Fano ratio.",
                      "partsReplaced": ["PMT-HV-DIV-4", "HV-COAX-2M"],
                      "resolutionAction": "RESOLVE",
                      "serviceTimestamp": "2026-12-04T13:15:00Z"
                    },
                    {
                      "targetLabel": "lane 4",
                      "dtcCode": "DIAG-GAMMA-DIURNAL",
                      "externalTicketId": "WO-1002",
                      "serviceCategory": "OPTICS",
                      "workPerformed": "Awaiting replacement pillar thermostat kit; inspected cabinet fan.",
                      "resolutionAction": "DEFER_FOR_MAINTENANCE"
                    },
                    {
                      "targetLabel": "Lane 9",
                      "externalTicketId": "WO-1003",
                      "serviceCategory": "SWITCH",
                      "workPerformed": "Preventive PoE patch cable swap during site visit."
                    },
                    {
                      "targetLabel": "Nonexistent Lane 99",
                      "serviceCategory": "INSPECTION",
                      "workPerformed": "Checked unknown label."
                    }
                  ]
                }
                """).getAsJsonObject();

        // 1. Dry-run: zero mutations!
        Map<String, Object> dryRes = svc.importServiceReceipt(
                receipt, true, "alice", new Object(), store, knownTargets, null);
        assertEquals(Boolean.TRUE, dryRes.get("dryRun"));
        assertEquals(Boolean.FALSE, dryRes.get("alreadyImported"));
        assertEquals(0, dryRes.get("appliedEntries"));
        assertEquals(0, dryRes.get("annotationsCreated"));
        assertEquals(0, dryRes.get("indicatorsUpdated"));
        assertEquals(1, dryRes.get("unmatchedEntries"));
        assertTrue("dryRun must create zero annotations", store.listAnnotations().isEmpty());
        assertEquals("ACTIVE", store.findIndicatorById("ind-lane2-hv").state);
        assertEquals("ACTIVE", store.findIndicatorById("ind-lane4-diurnal").state);
        assertFalse("dryRun must not write imported-receipts.v1.json",
                Files.exists(svc.importedReceiptsFile()));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dryRows = (List<Map<String, Object>>) dryRes.get("results");
        assertEquals("WILL_APPLY", dryRows.get(0).get("status"));
        assertEquals("HARDWARE_REPLACE", dryRows.get(0).get("serviceCategory"));
        assertEquals("WILL_APPLY", dryRows.get(1).get("status"));
        assertEquals("CLEANING_ALIGNMENT", dryRows.get(1).get("serviceCategory"));
        assertEquals("WILL_ANNOTATE_ONLY", dryRows.get(2).get("status"));
        assertEquals("NETWORK_FIX", dryRows.get(2).get("serviceCategory"));
        assertEquals("ANNOTATION_ONLY", dryRows.get(2).get("resolutionAction"));
        assertEquals("UNMATCHED_TARGET", dryRows.get(3).get("status"));

        // 2. Real commit
        Map<String, Object> commitRes = svc.importServiceReceipt(
                receipt, false, "alice", new Object(), store, knownTargets, null);
        assertEquals(Boolean.FALSE, commitRes.get("dryRun"));
        assertEquals(Boolean.FALSE, commitRes.get("alreadyImported"));
        assertEquals(3, commitRes.get("appliedEntries"));
        assertEquals(3, commitRes.get("annotationsCreated"));
        assertEquals(2, commitRes.get("indicatorsUpdated"));
        assertEquals(1, commitRes.get("unmatchedEntries"));

        // Verify Lane 2 indicator resolved with resolvedAt anchored to serviceTimestamp!
        DiagnosticIndicator lane2 = store.findIndicatorById("ind-lane2-hv");
        assertEquals(IndicatorState.RESOLVED.name(), lane2.state);
        assertEquals("2026-12-04T13:15:00Z", lane2.resolvedAt);
        assertEquals("RESOLVE", lane2.ack.action);
        assertEquals("alice", lane2.ack.byUser);

        // Verify Lane 4 indicator matched by case-insensitive (targetLabel, dtcCode) and deferred!
        DiagnosticIndicator lane4 = store.findIndicatorById("ind-lane4-diurnal");
        assertEquals(IndicatorState.DEFERRED_MAINTENANCE.name(), lane4.state);
        assertNull(lane4.resolvedAt);

        // Verify 3 annotations created with exact formatted summary (no duplicates!)
        List<ServiceAnnotation> anns = store.listAnnotations();
        assertEquals(3, anns.size());
        ServiceAnnotation lane2Ann = anns.stream()
                .filter(a -> "urn:osh:system:lane:example-lane-02".equals(a.targetUid))
                .findFirst().orElseThrow();
        assertEquals("HARDWARE_REPLACE", lane2Ann.category);
        assertEquals("2026-12-04T13:15:00Z", lane2Ann.serviceTimeUtc);
        assertEquals(List.of("ind-lane2-hv"), lane2Ann.linkedIndicatorIds);
        assertEquals(
                "[NMT WO-1001] Replaced shorted PMT HV divider and re-tested Fano ratio. "
                        + "(Parts: PMT-HV-DIV-4, HV-COAX-2M; Tech: J. Alvarez)",
                lane2Ann.summary);

        // 3. Idempotent replay protection (even across simulated restart!)
        assertTrue(Files.isRegularFile(svc.importedReceiptsFile()));
        MaintenanceHandoffService reloadedSvc = new MaintenanceHandoffService(
                store.rootDir(), clock, LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class));
        Map<String, Object> replayRes = reloadedSvc.importServiceReceipt(
                receipt, false, "bob", new Object(), store, knownTargets, null);
        assertEquals(Boolean.TRUE, replayRes.get("alreadyImported"));
        assertEquals(0, replayRes.get("appliedEntries"));
        assertEquals(0, replayRes.get("annotationsCreated"));
        assertEquals(0, replayRes.get("indicatorsUpdated"));
        assertNotNull(replayRes.get("originalImport"));
        assertEquals(3, store.listAnnotations().size()); // Still exactly 3 annotations!

        // 4. Validation rejections
        assertThrows(IllegalArgumentException.class, () -> svc.importServiceReceipt(
                JsonParser.parseString("{\"schema\":\"wrong\",\"version\":1,\"receiptId\":\"r1\",\"entries\":[]}").getAsJsonObject(),
                true, "alice", new Object(), store, knownTargets, null));
        assertThrows(IllegalArgumentException.class, () -> svc.importServiceReceipt(
                JsonParser.parseString("""
                        {"schema":"org.oscar.service-receipt","version":1,"receiptId":"bad id with spaces",
                         "entries":[{"targetUid":"host:server","workPerformed":"Checked"}]}
                        """).getAsJsonObject(),
                true, "alice", new Object(), store, knownTargets, null));
        assertThrows(IllegalArgumentException.class, () -> svc.importServiceReceipt(
                JsonParser.parseString("""
                        {"schema":"org.oscar.service-receipt","version":1,"receiptId":"r-no-target",
                         "entries":[{"dtcCode":"DIAG-GAMMA-DRIFT","workPerformed":"Checked"}]}
                        """).getAsJsonObject(),
                true, "alice", new Object(), store, knownTargets, null));
        assertThrows(IllegalArgumentException.class, () -> svc.importServiceReceipt(
                JsonParser.parseString("""
                        {"schema":"org.oscar.service-receipt","version":1,"receiptId":"r-bad-action",
                         "entries":[{"targetUid":"host:server","workPerformed":"Checked","resolutionAction":"REOPEN"}]}
                        """).getAsJsonObject(),
                true, "alice", new Object(), store, knownTargets, null));
    }

    @Test
    public void lab24SampleOscarSr1ReceiptDecodesAndResolvesDemoLane01GammaAlignment() throws Exception {
        String sampleFrame = "OSCAR-SR:1:1/1/A49502E3:NCF9Y5U/PLC09Q1C1CPRPIY8BTT-MBSR27%MWUA MF5KFQEHT:AKNA4EGUC4D.NIUR4076TF/:6Z$TCO41MND-TIJNTGS0E8QDI/1H9G4D1BMJQO%SKE7AQVNW85ZQ7KP%KSP0PV67%KNX:P0$O5UUD 5O3M/HC/XOY9UB/AP6L2:IK*H58N2OLSSO6%Q9GNTAJQI2V$7.GN6H1PJMJBE:64T*KU4U9MSM/MN:E6X3.CN7YTT+D44SX1LR9R77OO2PCWHP5H9-I76P/09C.NL:T$2SDIDI6V2IDBW2B7T+6D8IJ-MRC+FX836FW2:V30H7 PUGEE+CLOVJ-939HKXIDMT4L6TBW8YGSOGWYIZ*GES4LI8P88GM5%MG 667H0459RALU7WZAWUU6J-E";
        byte[] decodedBytes = MaintenanceHandoffService.decodeQrFrames(
                MaintenanceHandoffService.RECEIPT_QR_PREFIX, List.of(sampleFrame));
        JsonObject receiptJson = JsonParser.parseString(new String(decodedBytes, StandardCharsets.UTF_8)).getAsJsonObject();

        Path stateDir = tempFolder.newFolder("lab24-sample-receipt").toPath();
        Instant now = Instant.parse("2026-12-29T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        SubsystemHealthStore store = new SubsystemHealthStore(
                stateDir, 90, clock, LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class));
        DiagnosticIndicator ind = new DiagnosticIndicator();
        ind.indicatorId = "ind-demo-align";
        ind.ruleId = "oscar.builtin.gamma.channel-alignment";
        ind.dtcCode = "DIAG-GAMMA-ALIGNMENT";
        ind.targetUid = "urn:osh:system:lane:demo-lane-01";
        ind.targetLabel = "DemoLane01";
        ind.state = IndicatorState.ACTIVE.name();
        store.saveIndicators(List.of(ind));

        MaintenanceHandoffService svc = new MaintenanceHandoffService(
                store.rootDir(), clock, LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class));
        KnownTargetDirectory known = new KnownTargetDirectory();
        known.register("urn:osh:system:lane:demo-lane-01", "DemoLane01", AnnotationScopeType.LANE);

        Map<String, Object> preview = svc.importServiceReceipt(receiptJson, true, "supervisor", new Object(), store, known, null);
        assertEquals(1, ((Number) preview.get("wouldApplyEntries")).intValue());
        assertEquals(0, ((Number) preview.get("unmatchedEntries")).intValue());

        Map<String, Object> applied = svc.importServiceReceipt(receiptJson, false, "supervisor", new Object(), store, known, null);
        assertEquals(1, ((Number) applied.get("indicatorsUpdated")).intValue());
        assertEquals(1, ((Number) applied.get("annotationsCreated")).intValue());
    }

    // =========================================================================
    // 5. REST Endpoints & RBAC Enforcement via SystemDiagnosticsServlet
    // =========================================================================

    @Test
    public void handoffRestEndpointsEnforceRbacBoundsAndRoundTripQrServiceReceipt() throws Exception {
        Instant now = Instant.parse("2026-12-04T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        SubsystemHealthManager mgr = buildSeededLiveManager(now, clock);

        ISensorHub hub = stubHub(Map.of(
                "admin", List.of("admin"),
                "operator", List.of("operator"),
                "viewer", List.of("viewer"),
                "svc-fed-hq", List.of("operator")
        ));
        Path missing = tempFolder.getRoot().toPath().resolve("absent-handoff");
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                mgr,
                LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class)
        );

        // 1. /handoff/public-key RBAC + JSON & PEM download
        ResponseCapture unauthPk = new ResponseCapture();
        invokeGet(servlet, "/handoff/public-key", null, Map.of(), unauthPk);
        assertEquals(401, unauthPk.status);

        ResponseCapture fedPk = new ResponseCapture();
        invokeGet(servlet, "/handoff/public-key", "svc-fed-hq", Map.of(), fedPk);
        assertEquals(403, fedPk.status);

        ResponseCapture pkJsonResp = new ResponseCapture();
        invokeGet(servlet, "/handoff/public-key", "viewer", Map.of(), pkJsonResp);
        assertEquals(200, pkJsonResp.status);
        assertEquals("no-store", pkJsonResp.headers.get("Cache-Control"));
        assertEquals("nosniff", pkJsonResp.headers.get("X-Content-Type-Options"));
        JsonObject pkJson = JsonParser.parseString(pkJsonResp.bodyUtf8()).getAsJsonObject();
        String keyId = pkJson.get("keyId").getAsString();
        String pubB64 = pkJson.get("publicKeyB64").getAsString();

        ResponseCapture pkPemResp = new ResponseCapture();
        invokeGet(servlet, "/handoff/public-key", "viewer", Map.of("format", "pem"), pkPemResp);
        assertEquals(200, pkPemResp.status);
        assertEquals("attachment; filename=\"oscar-handoff-pubkey-" + keyId + ".pem\"",
                pkPemResp.headers.get("Content-Disposition"));
        assertTrue(pkPemResp.bodyUtf8().startsWith("-----BEGIN PUBLIC KEY-----\n"));

        // 2. /handoff/package in json, csv, qr
        ResponseCapture jsonPkgResp = new ResponseCapture();
        invokeGet(servlet, "/handoff/package", "viewer",
                Map.of("format", "json", "includeHistory", "false", "download", "true"), jsonPkgResp);
        assertEquals(200, jsonPkgResp.status);
        assertTrue(jsonPkgResp.headers.get("Content-Disposition").contains("oscar-maintenance-handoff-mh-"));
        Map<String, Object> parsedJsonPkg = parseJsonToMap(jsonPkgResp.bodyUtf8());
        VerificationResult vrJson = MaintenanceHandoffService.verifyHandoffEnvelope(parsedJsonPkg, pubB64);
        assertTrue("REST JSON handoff must verify against /handoff/public-key", vrJson.valid());
        assertFalse("includeHistory=false must omit recentServiceHistory",
                vrJson.payload().containsKey("recentServiceHistory"));

        ResponseCapture csvPkgResp = new ResponseCapture();
        invokeGet(servlet, "/handoff/package", "viewer", Map.of("format", "csv"), csvPkgResp);
        assertEquals(200, csvPkgResp.status);
        assertTrue(csvPkgResp.bodyUtf8().startsWith("handoffId,generatedAt,deploymentName,"));
        assertTrue(csvPkgResp.bodyUtf8().contains("DIAG-GAMMA-DIURNAL"));

        ResponseCapture qrPkgResp = new ResponseCapture();
        invokeGet(servlet, "/handoff/package", "operator", Map.of("format", "qr"), qrPkgResp);
        assertEquals(200, qrPkgResp.status);
        JsonObject qrPkgJson = JsonParser.parseString(qrPkgResp.bodyUtf8()).getAsJsonObject();
        JsonArray qrFramesArr = qrPkgJson.getAsJsonArray("qrFrames");
        assertTrue(qrFramesArr.size() >= 1);
        List<String> qrFrames = new ArrayList<>();
        for (JsonElement el : qrFramesArr) {
            qrFrames.add(el.getAsString());
        }
        byte[] decodedQrWire = MaintenanceHandoffService.decodeQrFrames(
                MaintenanceHandoffService.HANDOFF_QR_PREFIX, qrFrames);
        VerificationResult vrQr = MaintenanceHandoffService.verifyHandoffEnvelope(
                parseJsonToMap(new String(decodedQrWire, StandardCharsets.UTF_8)), pubB64);
        assertTrue("Decoded QR handoff wire envelope must verify with Ed25519", vrQr.valid());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> exportedIssues = (List<Map<String, Object>>) vrQr.payload().get("issues");
        assertFalse(exportedIssues.isEmpty());
        String exportedIndicatorId = (String) exportedIssues.get(0).get("indicatorId");

        // 3. POST /handoff/import-receipt RBAC (401 unauth, 403 viewer, 403 federation, 413 oversize)
        String rawReceipt = """
                {
                  "schema": "org.oscar.service-receipt",
                  "version": 1,
                  "receiptId": "rcpt-rest-001",
                  "sourceSystem": "NMT",
                  "completedAt": "2026-12-04T12:00:00Z",
                  "technician": "M. Chen",
                  "entries": [
                    {
                      "indicatorId": "%s",
                      "externalTicketId": "NMT-7741",
                      "serviceCategory": "REPAIR",
                      "workPerformed": "Calibrated PMT gain and verified diurnal stability.",
                      "resolutionAction": "RESOLVE"
                    }
                  ]
                }
                """.formatted(exportedIndicatorId);

        ResponseCapture unauthImp = new ResponseCapture();
        invokePost(servlet, "/handoff/import-receipt", null, Map.of(), rawReceipt, unauthImp);
        assertEquals(401, unauthImp.status);

        ResponseCapture viewerImp = new ResponseCapture();
        invokePost(servlet, "/handoff/import-receipt", "viewer", Map.of(), rawReceipt, viewerImp);
        assertEquals(403, viewerImp.status);

        ResponseCapture fedImp = new ResponseCapture();
        invokePost(servlet, "/handoff/import-receipt", "svc-fed-hq", Map.of(), rawReceipt, fedImp);
        assertEquals(403, fedImp.status);

        ResponseCapture oversizeImp = new ResponseCapture();
        String giantReceipt = "{\"receipt\":{\"workPerformed\":\""
                + "X".repeat(MaintenanceHandoffService.MAX_IMPORT_REQUEST_BYTES + 2048) + "\"}}";
        invokePost(servlet, "/handoff/import-receipt", "operator", Map.of(), giantReceipt, oversizeImp);
        assertEquals(OscarServletSecurity.SC_PAYLOAD_TOO_LARGE, oversizeImp.status);

        // 4. Raw receipt JSON with ?dryRun=true
        ResponseCapture rawDryResp = new ResponseCapture();
        invokePost(servlet, "/handoff/import-receipt", "operator", Map.of("dryRun", "true"), rawReceipt, rawDryResp);
        assertEquals(200, rawDryResp.status);
        JsonObject rawDryJson = JsonParser.parseString(rawDryResp.bodyUtf8()).getAsJsonObject();
        assertTrue(rawDryJson.get("dryRun").getAsBoolean());
        assertEquals(0, rawDryJson.get("appliedEntries").getAsInt());
        assertEquals("WILL_APPLY", rawDryJson.getAsJsonArray("results").get(0).getAsJsonObject().get("status").getAsString());

        // 5. QR frames import via { qrFrames, dryRun: false }
        List<String> receiptQrFrames = MaintenanceHandoffService.encodeQrFrames(
                MaintenanceHandoffService.RECEIPT_QR_PREFIX, rawReceipt.getBytes(StandardCharsets.UTF_8));
        Map<String, Object> qrReqBody = new LinkedHashMap<>();
        qrReqBody.put("qrFrames", receiptQrFrames);
        qrReqBody.put("dryRun", false);

        ResponseCapture qrCommitResp = new ResponseCapture();
        invokePost(servlet, "/handoff/import-receipt", "operator", Map.of(), COMPACT_GSON.toJson(qrReqBody), qrCommitResp);
        assertEquals(200, qrCommitResp.status);
        JsonObject qrCommitJson = JsonParser.parseString(qrCommitResp.bodyUtf8()).getAsJsonObject();
        assertFalse(qrCommitJson.get("alreadyImported").getAsBoolean());
        assertEquals(1, qrCommitJson.get("appliedEntries").getAsInt());
        assertEquals(1, qrCommitJson.get("indicatorsUpdated").getAsInt());
        assertEquals(1, qrCommitJson.get("annotationsCreated").getAsInt());

        // 6. Replay same receipt via { qrTransport } -> idempotent alreadyImported=true
        Map<String, Object> transportReqBody = new LinkedHashMap<>();
        transportReqBody.put("qrTransport", String.join("\n", receiptQrFrames));
        transportReqBody.put("dryRun", false);

        ResponseCapture replayResp = new ResponseCapture();
        invokePost(servlet, "/handoff/import-receipt", "admin", Map.of(), COMPACT_GSON.toJson(transportReqBody), replayResp);
        assertEquals(200, replayResp.status);
        JsonObject replayJson = JsonParser.parseString(replayResp.bodyUtf8()).getAsJsonObject();
        assertTrue(replayJson.get("alreadyImported").getAsBoolean());
        assertEquals(0, replayJson.get("appliedEntries").getAsInt());
    }

    // =========================================================================
    // 6. Golden Cross-Language Test Vector Export (/tmp/oscar-nmt-golden-vectors)
    // =========================================================================

    @Test
    public void exportDeterministicCrossLanguageGoldenTestVectors() throws Exception {
        Path outDir = Path.of("/tmp/oscar-nmt-golden-vectors");
        Files.createDirectories(outDir);

        Instant fixedTime = Instant.parse("2026-12-04T12:00:00Z");
        Clock fixedClock = Clock.fixed(fixedTime, ZoneOffset.UTC);

        // Deterministic, public, secret-free test vector seed (NEVER used in production!)
        byte[] testSeed32 = MessageDigest.getInstance("SHA-256")
                .digest("oscar-v4.1.1-public-test-vector-only-do-not-use-in-production".getBytes(StandardCharsets.UTF_8));
        Random deterministicRng = new Random(0x4F534341524D4801L);

        MaintenanceHandoffService svc = new MaintenanceHandoffService(
                null,
                fixedClock,
                deterministicRng,
                LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class),
                testSeed32
        );

        PublicKeyInfo pk = svc.getPublicKeyInfo();
        SiteInfo site = new SiteInfo("Example Port Terminal", "4.1.1", "example-site-01", 8, 7, 3);
        List<DiagnosticIndicator> issues = buildSampleIndicators();
        List<ServiceAnnotation> history = buildSampleAnnotations();

        // Generate the signed handoff package in QR mode (which also includes the full REST envelope + qrFrames)
        HandoffPackageResult qrPkg = svc.buildHandoffPackage(
                "qr", null, List.of(), null, true, site, issues, history);
        assertFalse("Example 3-lane golden vector should not require QR trimming", qrPkg.trimmedForQr());

        // Build clean JSON file envelope (exact fields: schema, version, payloadEncoding, payloadB64, payloadSha256, signature, payload)
        @SuppressWarnings("unchecked")
        Map<String, Object> nestedEnvelope = (Map<String, Object>) qrPkg.responsePayload().get("envelope");
        assertNotNull("QR package response must wrap signed envelope under 'envelope'", nestedEnvelope);
        assertEquals(qrPkg.qrFrames().size(), qrPkg.responsePayload().get("frameCount"));
        Map<String, Object> jsonFileEnvelope = new LinkedHashMap<>(qrPkg.wireEnvelope());
        jsonFileEnvelope.put("payload", nestedEnvelope.get("payload"));

        Path handoffJsonPath = outDir.resolve("sample-handoff.json");
        Path handoffQrPath = outDir.resolve("sample-handoff-qr-frames.txt");
        Path pubkeyPemPath = outDir.resolve("sample-pubkey.pem");
        Path receiptJsonPath = outDir.resolve("sample-service-receipt.json");
        Path receiptQrPath = outDir.resolve("sample-service-receipt-qr-frames.txt");

        Files.writeString(handoffJsonPath, PRETTY_GSON.toJson(jsonFileEnvelope) + "\n", StandardCharsets.UTF_8);
        Files.writeString(handoffQrPath, String.join("\n", qrPkg.qrFrames()) + "\n", StandardCharsets.UTF_8);
        Files.writeString(pubkeyPemPath, pk.publicKeyPem(), StandardCharsets.US_ASCII);

        // Build matching example org.oscar.service-receipt v1 referencing the exact handoffId & example lanes
        Map<String, Object> receiptMap = new LinkedHashMap<>();
        receiptMap.put("schema", MaintenanceHandoffService.RECEIPT_SCHEMA);
        receiptMap.put("version", MaintenanceHandoffService.RECEIPT_VERSION);
        receiptMap.put("receiptId", "nmt-rcpt-20261204-example-001");
        receiptMap.put("sourceSystem", "NMT");
        receiptMap.put("handoffId", qrPkg.handoffId());
        receiptMap.put("completedAt", "2026-12-04T15:45:00Z");
        receiptMap.put("technician", "Example Field Tech");

        List<Map<String, Object>> receiptEntries = new ArrayList<>();
        Map<String, Object> e1 = new LinkedHashMap<>();
        e1.put("indicatorId", "ind-lane2-hv");
        e1.put("targetUid", "urn:osh:system:lane:example-lane-02");
        e1.put("targetLabel", "Lane 2");
        e1.put("dtcCode", "DIAG-GAMMA-HV-SHORT");
        e1.put("externalTicketId", "NMT-2026-0412");
        e1.put("serviceCategory", "PMT_REPLACEMENT");
        e1.put("workPerformed", "Replaced PMT high-voltage divider board on detector g2 and verified Poisson Fano ratio.");
        e1.put("partsReplaced", List.of("PMT-HV-DIV-4", "HV-COAX-2M"));
        e1.put("resolutionAction", "RESOLVE");
        e1.put("serviceTimestamp", "2026-12-04T15:10:00Z");
        receiptEntries.add(e1);

        Map<String, Object> e2 = new LinkedHashMap<>();
        e2.put("indicatorId", "ind-lane4-diurnal");
        e2.put("targetUid", "urn:osh:system:lane:example-lane-04");
        e2.put("targetLabel", "Lane 4");
        e2.put("dtcCode", "DIAG-GAMMA-DIURNAL");
        e2.put("externalTicketId", "NMT-2026-0413");
        e2.put("serviceCategory", "CALIBRATION");
        e2.put("workPerformed", "Replaced pillar intake filter and ordered replacement thermal baffle kit.");
        e2.put("partsReplaced", List.of("CABINET-FILTER-04"));
        e2.put("resolutionAction", "DEFER_FOR_MAINTENANCE");
        e2.put("serviceTimestamp", "2026-12-04T15:30:00Z");
        receiptEntries.add(e2);

        Map<String, Object> e3 = new LinkedHashMap<>();
        e3.put("indicatorId", "ind-lane7-tamper");
        e3.put("targetUid", "urn:osh:system:lane:example-lane-07");
        e3.put("targetLabel", "Lane 7");
        e3.put("dtcCode", "DIAG-TAMPER-FLAP");
        e3.put("externalTicketId", "NMT-2026-0414");
        e3.put("serviceCategory", "CLEANING_ALIGNMENT");
        e3.put("workPerformed", "Re-aligned Master cabinet tamper reed switch striker plate and verified zero chatter.");
        e3.put("partsReplaced", List.of());
        e3.put("resolutionAction", "RESOLVE");
        e3.put("serviceTimestamp", "2026-12-04T15:45:00Z");
        receiptEntries.add(e3);

        receiptMap.put("entries", receiptEntries);

        byte[] compactReceiptBytes = COMPACT_GSON.toJson(receiptMap).getBytes(StandardCharsets.UTF_8);
        List<String> receiptQrFrames = MaintenanceHandoffService.encodeQrFrames(
                MaintenanceHandoffService.RECEIPT_QR_PREFIX, compactReceiptBytes);

        Files.writeString(receiptJsonPath, PRETTY_GSON.toJson(receiptMap) + "\n", StandardCharsets.UTF_8);
        Files.writeString(receiptQrPath, String.join("\n", receiptQrFrames) + "\n", StandardCharsets.UTF_8);

        // Self-verify every written golden file back from disk!
        byte[] diskPubSpki = decodePemBody(Files.readString(pubkeyPemPath, StandardCharsets.US_ASCII));
        String diskPubB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(Arrays.copyOfRange(diskPubSpki, 12, 44));

        Map<String, Object> diskHandoffJson = parseJsonToMap(Files.readString(handoffJsonPath, StandardCharsets.UTF_8));
        VerificationResult vrDiskJson = MaintenanceHandoffService.verifyHandoffEnvelope(diskHandoffJson, diskPubB64);
        assertTrue("Golden sample-handoff.json must verify: " + vrDiskJson.error(), vrDiskJson.valid());

        List<String> diskHandoffFrames = MaintenanceHandoffService.splitQrTransportLines(
                Files.readString(handoffQrPath, StandardCharsets.UTF_8));
        byte[] decodedHandoffQr = MaintenanceHandoffService.decodeQrFrames(
                MaintenanceHandoffService.HANDOFF_QR_PREFIX, diskHandoffFrames);
        VerificationResult vrDiskQr = MaintenanceHandoffService.verifyHandoffEnvelope(
                parseJsonToMap(new String(decodedHandoffQr, StandardCharsets.UTF_8)), diskPubB64);
        assertTrue("Golden sample-handoff-qr-frames.txt must verify: " + vrDiskQr.error(), vrDiskQr.valid());
        assertEquals(vrDiskJson.payloadSha256(), vrDiskQr.payloadSha256());

        // Self-verify golden service receipt JSON & QR frames import cleanly
        Path verifyStoreDir = tempFolder.newFolder("golden-verify-store").toPath();
        SubsystemHealthStore verifyStore = new SubsystemHealthStore(
                verifyStoreDir, 90, fixedClock, LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class));
        verifyStore.saveIndicators(buildSampleIndicators());

        List<String> diskReceiptFrames = MaintenanceHandoffService.splitQrTransportLines(
                Files.readString(receiptQrPath, StandardCharsets.UTF_8));
        JsonObject decodedReceiptFromQr = JsonParser.parseString(
                new String(MaintenanceHandoffService.decodeQrFrames(
                        MaintenanceHandoffService.RECEIPT_QR_PREFIX, diskReceiptFrames), StandardCharsets.UTF_8))
                .getAsJsonObject();

        Map<String, Object> importRes = svc.importServiceReceipt(
                decodedReceiptFromQr, false, "operator", new Object(), verifyStore, null, null);
        assertEquals(3, importRes.get("appliedEntries"));
        assertEquals(3, importRes.get("indicatorsUpdated"));
        assertEquals(3, importRes.get("annotationsCreated"));
    }

    // =========================================================================
    // Test Fixtures & Helpers
    // =========================================================================

    private static List<DiagnosticIndicator> buildSampleIndicators() {
        DiagnosticIndicator l2 = new DiagnosticIndicator();
        l2.indicatorId = "ind-lane2-hv";
        l2.targetUid = "urn:osh:system:lane:example-lane-02";
        l2.targetLabel = "Lane 2";
        l2.domain = "SENSORS";
        l2.subsystemType = "GAMMA";
        l2.equipmentFamily = "RAPISCAN_RPM";
        l2.dtcCode = "DIAG-GAMMA-HV-SHORT";
        l2.ruleId = "oscar.builtin.gamma.hv-short-and-gl";
        l2.ruleVersion = "4.1.0";
        l2.severity = "CRITICAL";
        l2.state = IndicatorState.ACTIVE.name();
        l2.observedText = "Detector g2 exhibits bidirectional HV swings with Fano ratio 9.4 across 10 hours in 24h.";
        l2.operatorImpact = "High-voltage instability can cause false Gamma Low faults and degraded detection sensitivity.";
        l2.metrics = new LinkedHashMap<>();
        l2.metrics.put("maxFanoRatio", 9.4);
        l2.metrics.put("badHours24h", 10);
        l2.metrics.put("affectedChannel", "g2");
        l2.possibleCauses = List.of("Failing PMT high-voltage divider board", "Moisture ingress in HV coaxial connector");
        l2.recommendedChecks = List.of("Inspect g2 HV connector for moisture or arcing", "Measure PMT HV rail stability");
        l2.firstSeenAt = "2026-12-03T18:00:00Z";
        l2.lastSeenAt = "2026-12-04T12:00:00Z";
        l2.occurrenceCount = 10;

        DiagnosticIndicator l4 = new DiagnosticIndicator();
        l4.indicatorId = "ind-lane4-diurnal";
        l4.targetUid = "urn:osh:system:lane:example-lane-04";
        l4.targetLabel = "Lane 4";
        l4.domain = "SENSORS";
        l4.subsystemType = "GAMMA";
        l4.equipmentFamily = "RAPISCAN_RPM";
        l4.dtcCode = "DIAG-GAMMA-DIURNAL";
        l4.ruleId = "oscar.builtin.gamma.diurnal-oscillation";
        l4.ruleVersion = "4.1.0";
        l4.severity = "MAINTENANCE";
        l4.state = IndicatorState.ACTIVE.name();
        l4.observedText = "Clean-day gamma background diurnal swing averaged 28.4% across 4 consecutive days (4.1x site peer median).";
        l4.operatorImpact = "Thermal gain drift narrows alarm margin during peak daytime cabinet temperatures.";
        l4.metrics = new LinkedHashMap<>();
        l4.metrics.put("maxSwingPct", 28.4);
        l4.metrics.put("peerRatio", 4.1);
        l4.metrics.put("flaggedDays", 4);
        l4.possibleCauses = List.of("Blocked pillar ventilation filter", "Aging PMT thermal gain drift");
        l4.recommendedChecks = List.of("Check pillar intake filter airflow", "Compare 7-day diurnal heatmap against peer lanes");
        l4.firstSeenAt = "2026-12-01T14:00:00Z";
        l4.lastSeenAt = "2026-12-04T12:00:00Z";
        l4.occurrenceCount = 4;

        DiagnosticIndicator l7 = new DiagnosticIndicator();
        l7.indicatorId = "ind-lane7-tamper";
        l7.targetUid = "urn:osh:system:lane:example-lane-07";
        l7.targetLabel = "Lane 7";
        l7.domain = "SENSORS";
        l7.subsystemType = "TAMPER";
        l7.equipmentFamily = "RAPISCAN_RPM";
        l7.dtcCode = "DIAG-TAMPER-FLAP";
        l7.ruleId = "oscar.builtin.tamper.switch-chatter";
        l7.ruleVersion = "4.1.0";
        l7.severity = "ADVISORY";
        l7.state = IndicatorState.DEFERRED_MAINTENANCE.name();
        l7.observedText = "Master cabinet tamper switch recorded 9 brief transitions (median dwell 6.0 s) in 24h.";
        l7.operatorImpact = "Intermittent switch chatter produces nuisance tamper events when cabinet doors are closed.";
        l7.metrics = new LinkedHashMap<>();
        l7.metrics.put("transitions24h", 9);
        l7.metrics.put("medianDwellSec", 6.0);
        l7.possibleCauses = List.of("Misaligned magnetic reed switch striker plate", "Loose cabinet door latch");
        l7.recommendedChecks = List.of("Inspect Master door latch tension", "Re-align tamper reed switch striker");
        l7.firstSeenAt = "2026-12-03T06:00:00Z";
        l7.lastSeenAt = "2026-12-04T12:00:00Z";
        l7.occurrenceCount = 9;
        l7.ack = new AckMetadata(
                "DEFER_FOR_MAINTENANCE",
                "shift-lead",
                "2026-12-04T11:30:00Z",
                null,
                "Scheduled with NMT crew",
                9.0,
                0
        );

        return List.of(l7, l4, l2); // Deliberately unsorted to verify CRITICAL -> MAINTENANCE -> ADVISORY ordering
    }

    private static List<ServiceAnnotation> buildSampleAnnotations() {
        return List.of(
                new ServiceAnnotation(
                        "ann-example-001",
                        "LANE",
                        "urn:osh:system:lane:example-lane-04",
                        "Lane 4",
                        "2026-11-28T09:15:00Z",
                        "CALIBRATION",
                        "Verified baseline sigma and high-voltage plateau during monthly preventive inspection.",
                        "operator",
                        List.of()
                )
        );
    }

    private SubsystemHealthManager buildSeededLiveManager(Instant now, Clock clock) throws Exception {
        OSCARServiceConfig cfg = new OSCARServiceConfig();
        cfg.nodeId = "example-site-01";
        cfg.nodeName = "Example Port Terminal";
        Path stateDir = tempFolder.newFolder("mgr-handoff-state").toPath();
        Path missing = tempFolder.getRoot().toPath().resolve("absent-mgr");

        SubsystemHealthManager mgr = new SubsystemHealthManager(
                null,
                cfg,
                new SubsystemDiagnosticsConfig(),
                stateDir,
                new HostHealthStatusInspector(missing, clock),
                new UpsStatusInspector(missing, clock),
                new GatewayTlsCertInspector(missing, clock),
                new EquipmentDiagnosticAdvisorRegistry(),
                clock,
                LoggerFactory.getLogger(MaintenanceHandoffServiceTest.class)
        );

        // Seed 4 healthy peer lanes + 1 lane with strong 24h diurnal swing -> triggers DIAG-GAMMA-DIURNAL
        long endHour = SubsystemHealthModels.truncateToUtcHourSec(now);
        for (int day = 0; day < 5; day++) {
            for (int hr = 0; hr < 24; hr++) {
                long bucketSec = endHour - (((long) (4 - day) * 24L + (23 - hr)) * 3600L);
                for (int lane = 1; lane <= 5; lane++) {
                    LaneHourRollup r = new LaneHourRollup();
                    r.bucketHourEpochSec = bucketSec;
                    r.bucketHourUtc = SubsystemHealthModels.hourIso(bucketSec);
                    r.laneUid = "urn:osh:system:lane:lane-" + lane;
                    r.laneLabel = "Lane " + lane;
                    r.equipmentFamily = "RAPISCAN_RPM";
                    r.operationalView = lane <= 2 ? "NORTH" : "SOUTH";
                    r.gammaSampleCount = 1800;
                    double base = 1000.0;
                    if (lane == 2) {
                        // +38% midday diurnal oscillation on Lane 2
                        double wave = Math.sin((2.0 * Math.PI * hr) / 24.0);
                        r.gammaBgMean = base + (380.0 * wave);
                    } else {
                        r.gammaBgMean = base + (20.0 * Math.sin((2.0 * Math.PI * hr) / 24.0));
                    }
                    r.gammaBgP50 = r.gammaBgMean;
                    r.gammaBgP95 = r.gammaBgMean * 1.02;
                    r.gammaBgMin = r.gammaBgMean * 0.98;
                    r.gammaBgMax = r.gammaBgMean * 1.02;
                    r.gammaFanoRatio = 1.0;
                    r.neutronSampleCount = 1800;
                    r.neutronBgMean = 3.0;
                    r.neutronFanoRatio = 1.0;
                    mgr.ingestLaneHourRollup(r);
                }
            }
        }
        mgr.evaluateAndFlushNow();
        return mgr;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseJsonToMap(String json) {
        JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
        return (Map<String, Object>) toPlain(obj);
    }

    private static Object toPlain(JsonElement el) {
        if (el == null || el.isJsonNull()) return null;
        if (el.isJsonPrimitive()) {
            var p = el.getAsJsonPrimitive();
            if (p.isBoolean()) return p.getAsBoolean();
            if (p.isString()) return p.getAsString();
            if (p.isNumber()) {
                String s = p.getAsString();
                if (!s.contains(".") && !s.contains("e") && !s.contains("E")) {
                    try {
                        long lv = Long.parseLong(s);
                        return (lv >= Integer.MIN_VALUE && lv <= Integer.MAX_VALUE) ? (int) lv : lv;
                    } catch (NumberFormatException ignored) {
                    }
                }
                return p.getAsDouble();
            }
        }
        if (el.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonElement child : el.getAsJsonArray()) {
                list.add(toPlain(child));
            }
            return list;
        }
        if (el.isJsonObject()) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (var e : el.getAsJsonObject().entrySet()) {
                m.put(e.getKey(), toPlain(e.getValue()));
            }
            return m;
        }
        return null;
    }

    private static Map<String, Object> deepCopyMap(Map<String, Object> src) {
        return parseJsonToMap(COMPACT_GSON.toJson(src));
    }

    private static byte[] decodePemBody(String pem) {
        String body = pem.replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s+", "");
        return Base64.getDecoder().decode(body);
    }

    private static String sha256HexLower(byte[] bytes) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : d) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            out[i / 2] = (byte) Integer.parseInt(hex.substring(i, i + 2), 16);
        }
        return out;
    }

    private static ISensorHub stubHub(Map<String, Collection<String>> userRoles) {
        ISecurityManager sm = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> {
                    if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1) {
                        String u = (String) args[0];
                        var roles = userRoles.get(u);
                        if (roles == null) return null;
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

    private static void invokeGet(
            SystemDiagnosticsServlet servlet,
            String pathInfo,
            String user,
            Map<String, String> params,
            ResponseCapture capture
    ) throws Exception {
        Method doGet = SystemDiagnosticsServlet.class.getDeclaredMethod(
                "doGet", HttpServletRequest.class, HttpServletResponse.class);
        doGet.setAccessible(true);
        doGet.invoke(servlet, stubRequest(pathInfo, user, params, null), capture.proxy());
    }

    private static void invokePost(
            SystemDiagnosticsServlet servlet,
            String pathInfo,
            String user,
            Map<String, String> params,
            String bodyUtf8,
            ResponseCapture capture
    ) throws Exception {
        Method doPost = SystemDiagnosticsServlet.class.getDeclaredMethod(
                "doPost", HttpServletRequest.class, HttpServletResponse.class);
        doPost.setAccessible(true);
        doPost.invoke(servlet, stubRequest(pathInfo, user, params, bodyUtf8), capture.proxy());
    }

    private static HttpServletRequest stubRequest(
            String pathInfo,
            String username,
            Map<String, String> params,
            String bodyUtf8
    ) {
        byte[] bodyBytes = bodyUtf8 != null ? bodyUtf8.getBytes(StandardCharsets.UTF_8) : new byte[0];
        ByteArrayInputStream bais = new ByteArrayInputStream(bodyBytes);
        ServletInputStream sis = new ServletInputStream() {
            @Override public boolean isFinished() { return bais.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener(ReadListener readListener) {}
            @Override public int read() { return bais.read(); }
        };
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPathInfo" -> pathInfo;
                    case "getRemoteUser" -> username;
                    case "getUserPrincipal" -> username == null ? null : (Principal) () -> username;
                    case "getParameter" -> params != null ? params.get(args[0]) : null;
                    case "getParameterValues" -> {
                        String v = params != null ? params.get(args[0]) : null;
                        yield v != null ? new String[]{v} : null;
                    }
                    case "getContentLengthLong" -> (long) bodyBytes.length;
                    case "getInputStream" -> sis;
                    default -> null;
                });
    }

    private static final class ResponseCapture {
        int status = 200;
        String contentType;
        final Map<String, String> headers = new HashMap<>();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        HttpServletResponse proxy() {
            ServletOutputStream sos = new ServletOutputStream() {
                @Override public boolean isReady() { return true; }
                @Override public void setWriteListener(WriteListener writeListener) {}
                @Override public void write(int b) { out.write(b); }
            };
            return (HttpServletResponse) Proxy.newProxyInstance(
                    HttpServletResponse.class.getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setStatus" -> { status = (Integer) args[0]; yield null; }
                        case "setContentType" -> { contentType = (String) args[0]; yield null; }
                        case "setHeader" -> { headers.put((String) args[0], (String) args[1]); yield null; }
                        case "getOutputStream" -> sos;
                        default -> null;
                    });
        }

        String bodyUtf8() {
            return out.toString(StandardCharsets.UTF_8);
        }
    }
}
