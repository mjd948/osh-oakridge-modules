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

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AckAction;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.AnnotationScopeType;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.IndicatorState;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceAnnotation;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.ServiceCategory;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.EdECPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Cryptographically signed Maintenance Handoff &amp; Closed-Loop Service Receipt engine
 * ({@code org.oscar.maintenance-handoff} v1 &amp; {@code org.oscar.service-receipt} v1).
 *
 * <ul>
 *   <li>Ed25519 (RFC 8032) digital signatures using JDK built-in JCA providers with zero external
 *       cryptographic dependencies; private key persisted atomically at
 *       {@code <stateDir>/subsystem-health/handoff-signing-key.pkcs8} with POSIX {@code 0600}
 *       owner-only permissions.</li>
 *   <li>RFC 9285 Base45 + RFC 1950 zlib multi-frame QR transport ({@code OSCAR-MH:1:} outbound,
 *       {@code OSCAR-SR:1:} inbound) in 100% QR Alphanumeric mode with strict zip-bomb and frame
 *       integrity guards.</li>
 *   <li>RFC 4180 CSV export with spreadsheet formula-injection neutralization.</li>
 *   <li>Idempotent Closed-Loop Service Receipt import persisted atomically at
 *       {@code <stateDir>/subsystem-health/imported-receipts.v1.json} (bounded ring {@code <= 1000}
 *       entries) executing all indicator/annotation mutations atomically under
 *       {@code SubsystemHealthManager}'s {@code evalMutationLock}.</li>
 * </ul>
 */
public final class MaintenanceHandoffService {

    public static final String HANDOFF_SCHEMA = "org.oscar.maintenance-handoff";
    public static final int HANDOFF_VERSION = 1;
    public static final String RECEIPT_SCHEMA = "org.oscar.service-receipt";
    public static final int RECEIPT_VERSION = 1;
    public static final String PAYLOAD_ENCODING = "utf8-json-base64url";
    public static final String SIGNATURE_ALGORITHM = "Ed25519";

    public static final String HANDOFF_QR_PREFIX = "OSCAR-MH:1:";
    public static final String RECEIPT_QR_PREFIX = "OSCAR-SR:1:";

    public static final int MAX_QR_FRAMES = 32;
    public static final int MAX_QR_CHUNK_CHARS = 900;
    public static final int MAX_QR_COMPRESSED_BYTES = 32_768;
    public static final int MAX_QR_DECOMPRESSED_BYTES = 262_144;
    public static final int MAX_IMPORT_REQUEST_BYTES = 256 * 1024;
    public static final int MAX_RECEIPT_ENTRIES = 100;
    public static final int MAX_IMPORTED_RECEIPTS = 1_000;
    public static final int MAX_RECENT_SERVICE_HISTORY = 25;
    public static final int QR_TRIM_COMPRESSED_THRESHOLD_BYTES = 2_400;
    public static final int QR_TRIM_SERVICE_HISTORY_LIMIT = 5;
    public static final int QR_TRIM_GUIDANCE_ITEMS_LIMIT = 3;

    public static final String SIGNING_KEY_FILE_NAME = "handoff-signing-key.pkcs8";
    public static final String IMPORTED_RECEIPTS_FILE_NAME = "imported-receipts.v1.json";

    private static final long MAX_KEY_FILE_BYTES = 4_096L;
    private static final long MAX_RECEIPTS_FILE_BYTES = 4L * 1024L * 1024L;
    private static final int RECEIPTS_STORE_SCHEMA_VERSION = 1;

    private static final String BASE45_ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:";
    private static final int[] BASE45_DECODE_TABLE = buildBase45DecodeTable();

    private static final byte[] ED25519_SPKI_PREFIX = new byte[]{
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };
    private static final byte[] ED25519_PKCS8_PREFIX = new byte[]{
            0x30, 0x2e, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x04, 0x22, 0x04, 0x20
    };

    // RFC 8032 Edwards25519 curve constants for deterministic public-key derivation from a 32-byte PKCS#8 seed.
    private static final BigInteger ED25519_P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger ED25519_D = new BigInteger(
            "37095705934669439343138083508754565189542113879843219016388785533085940283555");
    private static final BigInteger ED25519_2D = ED25519_D.shiftLeft(1).mod(ED25519_P);
    private static final BigInteger ED25519_BX = new BigInteger(
            "15112221349535400772501151409588531511454012693041857206046113283949847762202");
    private static final BigInteger ED25519_BY = new BigInteger(
            "46316835694926478169428394003475163141307993866256225615783033603165251855960");
    private static final BigInteger ED25519_BT = ED25519_BX.multiply(ED25519_BY).mod(ED25519_P);

    private static final Pattern RECEIPT_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");
    private static final Pattern POSITIVE_INT_PATTERN = Pattern.compile("^[1-9][0-9]*$");
    private static final Pattern MSG_ID_PATTERN = Pattern.compile("^[0-9A-F]{8}$");

    private static final DateTimeFormatter COMPACT_UTC_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);

    private static final Set<PosixFilePermission> OWNER_RW_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
    );

    private static final List<String> DEFAULT_HANDOFF_STATUSES = List.of(
            IndicatorState.ACTIVE.name(),
            IndicatorState.DEFERRED_MAINTENANCE.name()
    );
    private static final List<String> ALL_INDICATOR_STATUSES = List.of(
            IndicatorState.ACTIVE.name(),
            IndicatorState.DEFERRED_MAINTENANCE.name(),
            IndicatorState.SNOOZED.name(),
            IndicatorState.DISMISSED_AT_BASELINE.name(),
            IndicatorState.RESOLVED.name()
    );

    private static final Set<String> ALLOWED_RECEIPT_ACTIONS = Set.of(
            AckAction.RESOLVE.name(),
            AckAction.DEFER_FOR_MAINTENANCE.name(),
            AckAction.SNOOZE_24H.name(),
            AckAction.SNOOZE_7D.name(),
            AckAction.SNOOZE_30D.name(),
            AckAction.DISMISS_AT_BASELINE.name(),
            "ANNOTATION_ONLY"
    );

    private static final Gson COMPACT_GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .serializeNulls()
            .create();

    private static final String CSV_HEADER = String.join(",",
            "handoffId",
            "generatedAt",
            "deploymentName",
            "oscarVersion",
            "targetUid",
            "targetLabel",
            "domain",
            "subsystemType",
            "equipmentFamily",
            "dtcCode",
            "severity",
            "state",
            "observedText",
            "possibleCauses",
            "recommendedChecks",
            "firstSeenAt",
            "lastSeenAt",
            "ackAction",
            "ackAuthor",
            "ackNote"
    );

    // =========================================================================
    // Public DTOs / Records
    // =========================================================================

    public record SiteInfo(
            String deploymentName,
            String oscarVersion,
            String nodeId,
            int totalLanes,
            int onlineLanes,
            int degradedLanes
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("deploymentName", deploymentName != null && !deploymentName.isBlank() ? deploymentName : "OSCAR Site");
            m.put("oscarVersion", oscarVersion != null && !oscarVersion.isBlank() ? oscarVersion : resolveOscarVersion());
            m.put("nodeId", nodeId != null && !nodeId.isBlank() ? nodeId : "default");
            m.put("totalLanes", Math.max(0, totalLanes));
            m.put("onlineLanes", Math.max(0, Math.min(Math.max(0, totalLanes), onlineLanes)));
            m.put("degradedLanes", Math.max(0, Math.min(Math.max(0, totalLanes), degradedLanes)));
            return m;
        }
    }

    public record PublicKeyInfo(
            String algorithm,
            String keyId,
            String keyFingerprintSha256,
            String publicKeyB64,
            String publicKeyPem
    ) {
        public Map<String, Object> toMap(SiteInfo site) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("schemaVersion", 1);
            m.put("algorithm", algorithm);
            m.put("keyId", keyId);
            m.put("keyFingerprintSha256", keyFingerprintSha256);
            m.put("publicKeyB64", publicKeyB64);
            m.put("publicKeyPem", publicKeyPem);
            if (site != null) {
                Map<String, Object> siteSummary = new LinkedHashMap<>();
                siteSummary.put("deploymentName", site.deploymentName());
                siteSummary.put("oscarVersion", site.oscarVersion());
                siteSummary.put("nodeId", site.nodeId());
                m.put("site", siteSummary);
            }
            return m;
        }
    }

    public record QrEncodingResult(
            String prefix,
            String msgId,
            int compressedBytes,
            int totalBase45Chars,
            List<String> frames
    ) {
        public String transportText() {
            return String.join("\n", frames);
        }
    }

    public record HandoffPackageResult(
            String format,
            String handoffId,
            String keyId,
            String payloadSha256,
            Map<String, Object> responsePayload,
            Map<String, Object> wireEnvelope,
            String csvContent,
            List<String> qrFrames,
            boolean trimmedForQr
    ) {}

    public record VerificationResult(
            boolean valid,
            String error,
            String keyId,
            String keyFingerprintSha256,
            String publicKeyB64,
            String payloadSha256,
            Map<String, Object> payload
    ) {
        static VerificationResult fail(String error) {
            return new VerificationResult(false, error, null, null, null, null, null);
        }
    }

    public record KnownTarget(
            String targetUid,
            String targetLabel,
            AnnotationScopeType scopeType
    ) {}

    public static final class KnownTargetDirectory {
        private final Map<String, KnownTarget> byUid = new LinkedHashMap<>();
        private final Map<String, KnownTarget> byLowerLabel = new LinkedHashMap<>();

        public void register(String targetUid, String targetLabel, AnnotationScopeType scopeType) {
            if (targetUid == null || targetUid.isBlank()) {
                return;
            }
            String uid = targetUid.trim();
            String label = (targetLabel != null && !targetLabel.isBlank()) ? targetLabel.trim() : uid;
            AnnotationScopeType scope = scopeType != null ? scopeType : AnnotationScopeType.LANE;
            KnownTarget target = new KnownTarget(uid, label, scope);
            byUid.putIfAbsent(uid, target);
            byLowerLabel.putIfAbsent(label.toLowerCase(Locale.ROOT), target);
        }

        public KnownTarget findByUid(String targetUid) {
            if (targetUid == null || targetUid.isBlank()) {
                return null;
            }
            return byUid.get(targetUid.trim());
        }

        public KnownTarget findByLabelIgnoreCase(String targetLabel) {
            if (targetLabel == null || targetLabel.isBlank()) {
                return null;
            }
            return byLowerLabel.get(targetLabel.trim().toLowerCase(Locale.ROOT));
        }
    }

    public static final class ImportedReceiptRecord {
        public String receiptId;
        public String importedAt;
        public String importedBy;
        public String sourceSystem;
        public String handoffId;
        public String completedAt;
        public String technician;
        public int entryCount;
        public int appliedEntries;
        public int annotationsCreated;
        public int indicatorsUpdated;

        public ImportedReceiptRecord() {
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("receiptId", receiptId);
            m.put("importedAt", importedAt);
            m.put("importedBy", importedBy);
            m.put("sourceSystem", sourceSystem);
            m.put("handoffId", handoffId);
            m.put("completedAt", completedAt);
            m.put("technician", technician);
            m.put("entryCount", entryCount);
            m.put("appliedEntries", appliedEntries);
            m.put("annotationsCreated", annotationsCreated);
            m.put("indicatorsUpdated", indicatorsUpdated);
            return m;
        }
    }

    private static final class PersistedReceiptsFile {
        int schemaVersion = RECEIPTS_STORE_SCHEMA_VERSION;
        String updatedAt;
        List<ImportedReceiptRecord> receipts = new ArrayList<>();
    }

    private record SigningKeyMaterial(
            PrivateKey privateKey,
            PublicKey publicKey,
            PublicKeyInfo publicKeyInfo
    ) {}

    private record ParsedReceiptEntry(
            int index,
            String indicatorId,
            String targetUid,
            String targetLabel,
            String dtcCode,
            String externalTicketId,
            ServiceCategory serviceCategory,
            String workPerformed,
            List<String> partsReplaced,
            String explicitResolutionAction,
            String serviceTimestamp
    ) {}

    private record ParsedServiceReceipt(
            String receiptId,
            String sourceSystem,
            String handoffId,
            String completedAt,
            String technician,
            List<ParsedReceiptEntry> entries
    ) {}

    // =========================================================================
    // Instance State
    // =========================================================================

    private final Path healthRootDir;
    private final Path signingKeyFile;
    private final Path importedReceiptsFile;
    private final Clock clock;
    private final Random random;
    private final Logger logger;

    private final Object keyLock = new Object();
    private volatile SigningKeyMaterial cachedKeyMaterial;

    private final Object receiptsLock = new Object();
    private boolean receiptsLoaded = false;
    private final LinkedHashMap<String, ImportedReceiptRecord> importedReceipts = new LinkedHashMap<>();

    public MaintenanceHandoffService(Path healthRootDir, Clock clock, Logger logger) {
        this(healthRootDir, clock, new SecureRandom(), logger, null);
    }

    MaintenanceHandoffService(
            Path healthRootDir,
            Clock clock,
            Random random,
            Logger logger,
            byte[] deterministicTestSeed32
    ) {
        this.healthRootDir = healthRootDir != null ? healthRootDir.toAbsolutePath().normalize() : null;
        this.signingKeyFile = this.healthRootDir != null ? this.healthRootDir.resolve(SIGNING_KEY_FILE_NAME) : null;
        this.importedReceiptsFile = this.healthRootDir != null
                ? this.healthRootDir.resolve(IMPORTED_RECEIPTS_FILE_NAME)
                : null;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.random = random != null ? random : new SecureRandom();
        this.logger = logger != null ? logger : LoggerFactory.getLogger(MaintenanceHandoffService.class);
        if (deterministicTestSeed32 != null) {
            try {
                this.cachedKeyMaterial = keyMaterialFromSeed32(deterministicTestSeed32);
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("Unable to initialize deterministic Ed25519 test key", e);
            }
        }
    }

    public Path signingKeyFile() {
        return signingKeyFile;
    }

    public Path importedReceiptsFile() {
        return importedReceiptsFile;
    }

    // =========================================================================
    // Public Key & Signing Key Lifecycle (Ed25519 / RFC 8032)
    // =========================================================================

    public PublicKeyInfo getPublicKeyInfo() throws IOException {
        return getOrCreateSigningKey().publicKeyInfo();
    }

    private SigningKeyMaterial getOrCreateSigningKey() throws IOException {
        SigningKeyMaterial existing = cachedKeyMaterial;
        if (existing != null) {
            return existing;
        }
        synchronized (keyLock) {
            if (cachedKeyMaterial != null) {
                return cachedKeyMaterial;
            }
            if (signingKeyFile != null) {
                if (Files.isSymbolicLink(signingKeyFile)) {
                    throw new IOException("Refusing to read symbolic link signing key file: " + signingKeyFile);
                }
                if (Files.exists(signingKeyFile, LinkOption.NOFOLLOW_LINKS)) {
                    SigningKeyMaterial loaded = loadSigningKeyFromDisk(signingKeyFile);
                    cachedKeyMaterial = loaded;
                    return loaded;
                }
                SigningKeyMaterial generated = generateFreshKeyMaterial();
                persistSigningKeyAtomically(signingKeyFile, generated.privateKey().getEncoded());
                cachedKeyMaterial = generated;
                return generated;
            }
            SigningKeyMaterial ephemeral = generateFreshKeyMaterial();
            cachedKeyMaterial = ephemeral;
            return ephemeral;
        }
    }

    private SigningKeyMaterial loadSigningKeyFromDisk(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Handoff signing key path is not a regular file: " + path);
        }
        long size = Files.size(path);
        if (size <= 0L || size > MAX_KEY_FILE_BYTES) {
            throw new IOException("Invalid handoff signing key file size: " + size);
        }
        setOwnerReadWritePermissions(path);
        byte[] pkcs8 = Files.readAllBytes(path);
        try {
            KeyFactory kf = KeyFactory.getInstance(SIGNATURE_ALGORITHM);
            PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
            if (!(priv instanceof EdECPrivateKey edPriv)) {
                throw new IOException("Signing key file does not contain an Ed25519 private key");
            }
            byte[] seed32 = edPriv.getBytes()
                    .orElseThrow(() -> new IOException("Ed25519 private key bytes unavailable"));
            if (seed32.length != 32) {
                throw new IOException("Unexpected Ed25519 seed length: " + seed32.length);
            }
            byte[] rawPub32 = deriveEd25519PublicKeyFromSeed(seed32);
            byte[] spkiDer = buildSpkiDerFromRawPublicKey(rawPub32);
            PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(spkiDer));
            verifyKeyPairConsistency(priv, pub);
            PublicKeyInfo info = buildPublicKeyInfo(spkiDer, rawPub32);
            return new SigningKeyMaterial(priv, pub, info);
        } catch (GeneralSecurityException e) {
            throw new IOException("Unable to load Ed25519 handoff signing key: " + e.getMessage(), e);
        } finally {
            Arrays.fill(pkcs8, (byte) 0);
        }
    }

    private static SigningKeyMaterial generateFreshKeyMaterial() throws IOException {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance(SIGNATURE_ALGORITHM);
            KeyPair kp = kpg.generateKeyPair();
            byte[] spkiDer = kp.getPublic().getEncoded();
            byte[] rawPub32 = extractRawPublicKeyFromSpki(spkiDer);
            PublicKeyInfo info = buildPublicKeyInfo(spkiDer, rawPub32);
            return new SigningKeyMaterial(kp.getPrivate(), kp.getPublic(), info);
        } catch (GeneralSecurityException e) {
            throw new IOException("Unable to generate Ed25519 signing keypair: " + e.getMessage(), e);
        }
    }

    static SigningKeyMaterial keyMaterialFromSeed32(byte[] seed32) throws GeneralSecurityException {
        if (seed32 == null || seed32.length != 32) {
            throw new IllegalArgumentException("Ed25519 seed must be exactly 32 bytes");
        }
        byte[] pkcs8 = new byte[ED25519_PKCS8_PREFIX.length + 32];
        System.arraycopy(ED25519_PKCS8_PREFIX, 0, pkcs8, 0, ED25519_PKCS8_PREFIX.length);
        System.arraycopy(seed32, 0, pkcs8, ED25519_PKCS8_PREFIX.length, 32);
        KeyFactory kf = KeyFactory.getInstance(SIGNATURE_ALGORITHM);
        PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        byte[] rawPub32 = deriveEd25519PublicKeyFromSeed(seed32);
        byte[] spkiDer = buildSpkiDerFromRawPublicKey(rawPub32);
        PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(spkiDer));
        verifyKeyPairConsistency(priv, pub);
        PublicKeyInfo info = buildPublicKeyInfo(spkiDer, rawPub32);
        Arrays.fill(pkcs8, (byte) 0);
        return new SigningKeyMaterial(priv, pub, info);
    }

    private static void verifyKeyPairConsistency(PrivateKey priv, PublicKey pub) throws GeneralSecurityException {
        byte[] probe = "oscar-ed25519-self-check".getBytes(StandardCharsets.UTF_8);
        Signature signer = Signature.getInstance(SIGNATURE_ALGORITHM);
        signer.initSign(priv);
        signer.update(probe);
        byte[] sig = signer.sign();

        Signature verifier = Signature.getInstance(SIGNATURE_ALGORITHM);
        verifier.initVerify(pub);
        verifier.update(probe);
        if (!verifier.verify(sig)) {
            throw new GeneralSecurityException("Ed25519 keypair self-verification failed");
        }
    }

    private static byte[] extractRawPublicKeyFromSpki(byte[] spkiDer) throws GeneralSecurityException {
        if (spkiDer == null || spkiDer.length != ED25519_SPKI_PREFIX.length + 32) {
            throw new GeneralSecurityException("Unexpected Ed25519 SPKI DER length");
        }
        for (int i = 0; i < ED25519_SPKI_PREFIX.length; i++) {
            if (spkiDer[i] != ED25519_SPKI_PREFIX[i]) {
                throw new GeneralSecurityException("Unexpected Ed25519 SPKI DER header");
            }
        }
        return Arrays.copyOfRange(spkiDer, ED25519_SPKI_PREFIX.length, spkiDer.length);
    }

    private static byte[] buildSpkiDerFromRawPublicKey(byte[] rawPub32) {
        if (rawPub32 == null || rawPub32.length != 32) {
            throw new IllegalArgumentException("Ed25519 raw public key must be 32 bytes");
        }
        byte[] spki = new byte[ED25519_SPKI_PREFIX.length + 32];
        System.arraycopy(ED25519_SPKI_PREFIX, 0, spki, 0, ED25519_SPKI_PREFIX.length);
        System.arraycopy(rawPub32, 0, spki, ED25519_SPKI_PREFIX.length, 32);
        return spki;
    }

    private static PublicKeyInfo buildPublicKeyInfo(byte[] spkiDer, byte[] rawPub32) {
        String pubB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(rawPub32);
        String fingerprint = sha256HexLower(spkiDer);
        String keyId = fingerprint.substring(0, 16);
        String pem = formatPublicKeyPem(spkiDer);
        return new PublicKeyInfo(SIGNATURE_ALGORITHM, keyId, fingerprint, pubB64, pem);
    }

    private static String formatPublicKeyPem(byte[] spkiDer) {
        String stdB64 = Base64.getEncoder().encodeToString(spkiDer);
        StringBuilder sb = new StringBuilder();
        sb.append("-----BEGIN PUBLIC KEY-----\n");
        for (int i = 0; i < stdB64.length(); i += 64) {
            sb.append(stdB64, i, Math.min(stdB64.length(), i + 64)).append('\n');
        }
        sb.append("-----END PUBLIC KEY-----\n");
        return sb.toString();
    }

    /**
     * Pure-Java RFC 8032 Section 5.1.5 Ed25519 public key derivation from a 32-byte private seed.
     * Runs once on key load (~1-2 ms) with zero external cryptographic libraries.
     */
    static byte[] deriveEd25519PublicKeyFromSeed(byte[] seed32) throws GeneralSecurityException {
        if (seed32 == null || seed32.length != 32) {
            throw new IllegalArgumentException("Ed25519 seed must be 32 bytes");
        }
        byte[] h = MessageDigest.getInstance("SHA-512").digest(seed32);
        byte[] scalarLe = Arrays.copyOf(h, 32);
        scalarLe[0] &= (byte) 248;
        scalarLe[31] &= (byte) 127;
        scalarLe[31] |= (byte) 64;

        byte[] scalarBe = new byte[32];
        for (int i = 0; i < 32; i++) {
            scalarBe[i] = scalarLe[31 - i];
        }
        BigInteger s = new BigInteger(1, scalarBe);
        BigInteger[] point = ed25519ScalarMultBase(s);
        BigInteger zInv = point[2].modInverse(ED25519_P);
        BigInteger x = point[0].multiply(zInv).mod(ED25519_P);
        BigInteger y = point[1].multiply(zInv).mod(ED25519_P);

        byte[] encoded = new byte[32];
        for (int i = 0; i < 32; i++) {
            encoded[i] = y.shiftRight(8 * i).byteValue();
        }
        if (x.testBit(0)) {
            encoded[31] |= (byte) 0x80;
        }
        Arrays.fill(h, (byte) 0);
        Arrays.fill(scalarLe, (byte) 0);
        Arrays.fill(scalarBe, (byte) 0);
        return encoded;
    }

    private static BigInteger[] ed25519ScalarMultBase(BigInteger scalar) {
        BigInteger[] q = new BigInteger[]{BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO};
        BigInteger[] p = new BigInteger[]{ED25519_BX, ED25519_BY, BigInteger.ONE, ED25519_BT};
        int bits = scalar.bitLength();
        for (int i = 0; i < bits; i++) {
            if (scalar.testBit(i)) {
                q = ed25519PointAdd(q, p);
            }
            p = ed25519PointAdd(p, p);
        }
        return q;
    }

    private static BigInteger[] ed25519PointAdd(BigInteger[] p1, BigInteger[] p2) {
        BigInteger a = p1[1].subtract(p1[0]).multiply(p2[1].subtract(p2[0])).mod(ED25519_P);
        BigInteger b = p1[1].add(p1[0]).multiply(p2[1].add(p2[0])).mod(ED25519_P);
        BigInteger c = p1[3].multiply(ED25519_2D).multiply(p2[3]).mod(ED25519_P);
        BigInteger d = p1[2].shiftLeft(1).multiply(p2[2]).mod(ED25519_P);
        BigInteger e = b.subtract(a).mod(ED25519_P);
        BigInteger f = d.subtract(c).mod(ED25519_P);
        BigInteger g = d.add(c).mod(ED25519_P);
        BigInteger h = b.add(a).mod(ED25519_P);
        BigInteger x3 = e.multiply(f).mod(ED25519_P);
        BigInteger y3 = g.multiply(h).mod(ED25519_P);
        BigInteger z3 = f.multiply(g).mod(ED25519_P);
        BigInteger t3 = e.multiply(h).mod(ED25519_P);
        return new BigInteger[]{x3, y3, z3, t3};
    }

    private byte[] signEd25519(SigningKeyMaterial keyMaterial, byte[] payloadBytes) throws IOException {
        try {
            Signature sig = Signature.getInstance(SIGNATURE_ALGORITHM);
            sig.initSign(keyMaterial.privateKey());
            sig.update(payloadBytes);
            return sig.sign();
        } catch (GeneralSecurityException e) {
            throw new IOException("Ed25519 signing failed: " + e.getMessage(), e);
        }
    }

    // =========================================================================
    // Base45 (RFC 9285), Zlib (RFC 1950), & Multi-Frame QR Wire Grammar
    // =========================================================================

    private static int[] buildBase45DecodeTable() {
        int[] table = new int[128];
        Arrays.fill(table, -1);
        for (int i = 0; i < BASE45_ALPHABET.length(); i++) {
            table[BASE45_ALPHABET.charAt(i)] = i;
        }
        return table;
    }

    /**
     * Encodes arbitrary bytes using RFC 9285 Base45 (100% QR Code Alphanumeric mode safe).
     */
    public static String base45Encode(byte[] input) {
        if (input == null) {
            throw new IllegalArgumentException("Base45 input cannot be null");
        }
        StringBuilder sb = new StringBuilder(((input.length + 1) / 2) * 3);
        int i = 0;
        while (i + 1 < input.length) {
            int x = ((input[i] & 0xFF) << 8) | (input[i + 1] & 0xFF);
            int e = x / 2025;
            int rem = x % 2025;
            int d = rem / 45;
            int c = rem % 45;
            sb.append(BASE45_ALPHABET.charAt(c));
            sb.append(BASE45_ALPHABET.charAt(d));
            sb.append(BASE45_ALPHABET.charAt(e));
            i += 2;
        }
        if (i < input.length) {
            int x = input[i] & 0xFF;
            int d = x / 45;
            int c = x % 45;
            sb.append(BASE45_ALPHABET.charAt(c));
            sb.append(BASE45_ALPHABET.charAt(d));
        }
        return sb.toString();
    }

    /**
     * Strictly decodes an RFC 9285 Base45 string, rejecting invalid length ({@code len % 3 == 1}),
     * out-of-alphabet characters, and block integer overflow.
     */
    public static byte[] base45Decode(String input) {
        if (input == null) {
            throw new IllegalArgumentException("Base45 string cannot be null");
        }
        int len = input.length();
        if (len == 0) {
            return new byte[0];
        }
        if (len % 3 == 1) {
            throw new IllegalArgumentException("Invalid Base45 length: " + len);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream((len / 3) * 2 + 1);
        int i = 0;
        while (i < len) {
            int remaining = len - i;
            if (remaining >= 3) {
                int c = decodeBase45Char(input.charAt(i));
                int d = decodeBase45Char(input.charAt(i + 1));
                int e = decodeBase45Char(input.charAt(i + 2));
                int val = c + (d * 45) + (e * 2025);
                if (val > 0xFFFF) {
                    throw new IllegalArgumentException("Base45 3-character block overflow at offset " + i);
                }
                out.write((val >>> 8) & 0xFF);
                out.write(val & 0xFF);
                i += 3;
            } else {
                int c = decodeBase45Char(input.charAt(i));
                int d = decodeBase45Char(input.charAt(i + 1));
                int val = c + (d * 45);
                if (val > 0xFF) {
                    throw new IllegalArgumentException("Base45 2-character block overflow at offset " + i);
                }
                out.write(val & 0xFF);
                i += 2;
            }
        }
        return out.toByteArray();
    }

    private static int decodeBase45Char(char ch) {
        if (ch >= 128) {
            throw new IllegalArgumentException("Invalid Base45 character: U+" + Integer.toHexString(ch));
        }
        int v = BASE45_DECODE_TABLE[ch];
        if (v < 0) {
            throw new IllegalArgumentException("Invalid Base45 character: '" + ch + "'");
        }
        return v;
    }

    /**
     * Compresses bytes with RFC 1950 zlib ({@link Deflater#BEST_COMPRESSION}).
     */
    public static byte[] zlibCompress(byte[] input) {
        if (input == null) {
            throw new IllegalArgumentException("Compression input cannot be null");
        }
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        try {
            deflater.setInput(input);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, input.length / 2));
            byte[] buf = new byte[4096];
            while (!deflater.finished()) {
                int count = deflater.deflate(buf);
                if (count > 0) {
                    out.write(buf, 0, count);
                } else if (deflater.needsInput()) {
                    break;
                }
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    /**
     * Decompresses RFC 1950 zlib bytes while strictly aborting mid-inflate if output exceeds
     * {@code maxDecompressedBytes} (zip-bomb protection).
     */
    public static byte[] zlibDecompress(byte[] compressed, int maxDecompressedBytes) {
        if (compressed == null || compressed.length == 0) {
            throw new IllegalArgumentException("Compressed payload is empty");
        }
        if (compressed.length > MAX_QR_COMPRESSED_BYTES) {
            throw new IllegalArgumentException("Compressed QR payload exceeds limit of " + MAX_QR_COMPRESSED_BYTES + " bytes");
        }
        int limit = Math.max(1, Math.min(MAX_QR_DECOMPRESSED_BYTES, maxDecompressedBytes));
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(limit, Math.max(256, compressed.length * 4)));
            byte[] buf = new byte[4096];
            int total = 0;
            while (!inflater.finished()) {
                int n = inflater.inflate(buf);
                if (n > 0) {
                    total += n;
                    if (total > limit) {
                        throw new IllegalArgumentException(
                                "Decompressed QR payload exceeds maximum allowed size of " + limit + " bytes");
                    }
                    out.write(buf, 0, n);
                } else {
                    if (inflater.needsDictionary()) {
                        throw new IllegalArgumentException("Preset zlib dictionary is not supported");
                    }
                    if (inflater.needsInput()) {
                        throw new IllegalArgumentException("Truncated or corrupt zlib stream");
                    }
                }
            }
            if (inflater.getRemaining() > 0) {
                throw new IllegalArgumentException("Unexpected trailing bytes after zlib stream");
            }
            return out.toByteArray();
        } catch (DataFormatException e) {
            throw new IllegalArgumentException("Invalid zlib stream: " + e.getMessage(), e);
        } finally {
            inflater.end();
        }
    }

    /**
     * Encodes wire JSON bytes into 1..32 Alphanumeric QR frames:
     * {@code <PREFIX><PART>/<TOTAL>/<MSG_ID>:<BASE45_CHUNK>}.
     */
    public static List<String> encodeQrFrames(String prefix, byte[] wireJsonBytes) {
        return encodeQrFramesDetailed(prefix, wireJsonBytes).frames();
    }

    public static QrEncodingResult encodeQrFramesDetailed(String prefix, byte[] wireJsonBytes) {
        if (prefix == null || prefix.isBlank()) {
            throw new IllegalArgumentException("QR frame prefix is required");
        }
        if (wireJsonBytes == null || wireJsonBytes.length == 0) {
            throw new IllegalArgumentException("QR payload bytes cannot be empty");
        }
        if (wireJsonBytes.length > MAX_QR_DECOMPRESSED_BYTES) {
            throw new IllegalArgumentException(
                    "QR payload exceeds maximum uncompressed size of " + MAX_QR_DECOMPRESSED_BYTES + " bytes");
        }
        byte[] compressed = zlibCompress(wireJsonBytes);
        if (compressed.length > MAX_QR_COMPRESSED_BYTES) {
            throw new IllegalArgumentException(
                    "Compressed QR payload (" + compressed.length + " bytes) exceeds maximum of "
                            + MAX_QR_COMPRESSED_BYTES + " bytes; filter issues or use JSON export");
        }
        String msgId = sha256HexUpper(compressed).substring(0, 8);
        String b45 = base45Encode(compressed);

        List<String> chunks = new ArrayList<>();
        for (int offset = 0; offset < b45.length(); offset += MAX_QR_CHUNK_CHARS) {
            chunks.add(b45.substring(offset, Math.min(b45.length(), offset + MAX_QR_CHUNK_CHARS)));
        }
        if (chunks.isEmpty()) {
            chunks.add("");
        }
        int total = chunks.size();
        if (total > MAX_QR_FRAMES) {
            throw new IllegalArgumentException(
                    "QR handoff requires " + total + " frames (maximum " + MAX_QR_FRAMES
                            + "); narrow filters or export as JSON");
        }
        List<String> frames = new ArrayList<>(total);
        for (int i = 0; i < total; i++) {
            frames.add(prefix + (i + 1) + "/" + total + "/" + msgId + ":" + chunks.get(i));
        }
        return new QrEncodingResult(prefix, msgId, compressed.length, b45.length(), List.copyOf(frames));
    }

    /**
     * Reassembles and validates multi-frame QR transport strings (supporting out-of-order frames
     * and exact duplicate frame deduplication while enforcing prefix, {@code TOTAL}, {@code MSG_ID},
     * SHA-256 checksum prefix, and zip-bomb limits).
     */
    public static byte[] decodeQrFrames(String expectedPrefix, List<String> frames) {
        if (expectedPrefix == null || expectedPrefix.isBlank()) {
            throw new IllegalArgumentException("Expected QR prefix is required");
        }
        if (frames == null || frames.isEmpty()) {
            throw new IllegalArgumentException("At least one QR frame is required");
        }
        if (frames.size() > MAX_QR_FRAMES * 4) {
            throw new IllegalArgumentException("Too many QR frames supplied");
        }

        Integer expectedTotal = null;
        String expectedMsgId = null;
        Map<Integer, String> partChunks = new HashMap<>();

        for (int i = 0; i < frames.size(); i++) {
            String rawFrame = frames.get(i);
            if (rawFrame == null) {
                throw new IllegalArgumentException("QR frame at index " + i + " is null");
            }
            // Strip CR/LF only — never strip trailing spaces because SPACE (0x20) is a valid RFC 9285 Base45 character!
            String cleaned = stripLineBreaksOnly(rawFrame);
            cleaned = stripLeadingWhitespaceBeforePrefix(cleaned, expectedPrefix);
            if (cleaned.isEmpty()) {
                throw new IllegalArgumentException("QR frame at index " + i + " is blank");
            }
            if (cleaned.indexOf('\r') >= 0 || cleaned.indexOf('\n') >= 0) {
                throw new IllegalArgumentException("QR frame at index " + i + " contains embedded line breaks");
            }
            if (!cleaned.startsWith(expectedPrefix)) {
                throw new IllegalArgumentException(
                        "QR frame at index " + i + " does not start with expected prefix '" + expectedPrefix + "'");
            }
            int headerStart = expectedPrefix.length();
            int colonIdx = cleaned.indexOf(':', headerStart);
            if (colonIdx <= headerStart) {
                throw new IllegalArgumentException("Malformed QR frame header at index " + i);
            }
            String header = cleaned.substring(headerStart, colonIdx);
            String chunk = cleaned.substring(colonIdx + 1);
            if (chunk.length() > MAX_QR_CHUNK_CHARS) {
                throw new IllegalArgumentException(
                        "QR frame chunk length (" + chunk.length() + ") exceeds maximum " + MAX_QR_CHUNK_CHARS);
            }

            String[] parts = header.split("/", -1);
            if (parts.length != 3) {
                throw new IllegalArgumentException("Malformed QR frame header '" + header + "'");
            }
            if (!POSITIVE_INT_PATTERN.matcher(parts[0]).matches() || !POSITIVE_INT_PATTERN.matcher(parts[1]).matches()) {
                throw new IllegalArgumentException("Invalid QR part/total numbering in header '" + header + "'");
            }
            int partNum;
            int totalNum;
            try {
                partNum = Integer.parseInt(parts[0]);
                totalNum = Integer.parseInt(parts[1]);
            } catch (NumberFormatException nfe) {
                throw new IllegalArgumentException("QR frame part/total out of range in header '" + header + "'");
            }
            if (totalNum < 1 || totalNum > MAX_QR_FRAMES) {
                throw new IllegalArgumentException(
                        "QR frame total " + totalNum + " outside allowed range 1.." + MAX_QR_FRAMES);
            }
            if (partNum < 1 || partNum > totalNum) {
                throw new IllegalArgumentException(
                        "QR frame part " + partNum + " outside valid range 1.." + totalNum);
            }
            String msgId = parts[2];
            if (!MSG_ID_PATTERN.matcher(msgId).matches()) {
                throw new IllegalArgumentException("Invalid QR MSG_ID '" + msgId + "' (expected 8 uppercase hex chars)");
            }

            if (expectedTotal == null) {
                expectedTotal = totalNum;
                expectedMsgId = msgId;
            } else {
                if (expectedTotal != totalNum) {
                    throw new IllegalArgumentException(
                            "Mismatched QR frame TOTAL: expected " + expectedTotal + ", got " + totalNum);
                }
                if (!expectedMsgId.equals(msgId)) {
                    throw new IllegalArgumentException(
                            "Mismatched QR frame MSG_ID: expected " + expectedMsgId + ", got " + msgId);
                }
            }

            String priorChunk = partChunks.get(partNum);
            if (priorChunk != null) {
                if (!priorChunk.equals(chunk)) {
                    throw new IllegalArgumentException("Conflicting duplicate QR frame for part " + partNum);
                }
                // Exact duplicate frame -> safely deduplicated.
            } else {
                partChunks.put(partNum, chunk);
            }
        }

        if (expectedTotal == null || expectedMsgId == null) {
            throw new IllegalArgumentException("No valid QR frames found");
        }
        if (partChunks.size() != expectedTotal) {
            List<Integer> missing = new ArrayList<>();
            for (int p = 1; p <= expectedTotal; p++) {
                if (!partChunks.containsKey(p)) {
                    missing.add(p);
                }
            }
            throw new IllegalArgumentException(
                    "Incomplete QR sequence: received " + partChunks.size() + " of " + expectedTotal
                            + " frames (missing parts: " + missing + ")");
        }

        StringBuilder reassembled = new StringBuilder(expectedTotal * MAX_QR_CHUNK_CHARS);
        for (int p = 1; p <= expectedTotal; p++) {
            reassembled.append(partChunks.get(p));
        }

        byte[] compressed = base45Decode(reassembled.toString());
        if (compressed.length > MAX_QR_COMPRESSED_BYTES) {
            throw new IllegalArgumentException(
                    "Compressed QR payload (" + compressed.length + " bytes) exceeds maximum of "
                            + MAX_QR_COMPRESSED_BYTES + " bytes");
        }
        String actualMsgId = sha256HexUpper(compressed).substring(0, 8);
        if (!expectedMsgId.equals(actualMsgId)) {
            throw new IllegalArgumentException(
                    "QR payload integrity check failed: MSG_ID mismatch (expected "
                            + expectedMsgId + ", computed " + actualMsgId + ")");
        }
        return zlibDecompress(compressed, MAX_QR_DECOMPRESSED_BYTES);
    }

    /**
     * Splits pasted/multi-line QR transport text into frame lines without corrupting trailing
     * Base45 space characters.
     */
    public static List<String> splitQrTransportLines(String qrTransport) {
        if (qrTransport == null || qrTransport.isBlank()) {
            throw new IllegalArgumentException("qrTransport text is empty");
        }
        String[] rawLines = qrTransport.split("\\r?\\n", -1);
        List<String> frames = new ArrayList<>();
        for (String line : rawLines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            frames.add(line);
        }
        if (frames.isEmpty()) {
            throw new IllegalArgumentException("qrTransport contains no QR frames");
        }
        return frames;
    }

    private static String stripLineBreaksOnly(String raw) {
        int start = 0;
        int end = raw.length();
        while (start < end && (raw.charAt(start) == '\r' || raw.charAt(start) == '\n')) {
            start++;
        }
        while (end > start && (raw.charAt(end - 1) == '\r' || raw.charAt(end - 1) == '\n')) {
            end--;
        }
        return raw.substring(start, end);
    }

    private static String stripLeadingWhitespaceBeforePrefix(String raw, String expectedPrefix) {
        int i = 0;
        while (i < raw.length() && Character.isWhitespace(raw.charAt(i))) {
            i++;
        }
        if (i > 0 && raw.startsWith(expectedPrefix, i)) {
            return raw.substring(i);
        }
        return raw;
    }

    // =========================================================================
    // Maintenance Handoff Export (JSON, QR, CSV) & Envelope Verification
    // =========================================================================

    public HandoffPackageResult buildHandoffPackage(
            String formatRaw,
            String statusesParam,
            List<String> indicatorIdsParam,
            String operationalViewParam,
            boolean includeHistory,
            SiteInfo siteInfo,
            Collection<DiagnosticIndicator> allIndicators,
            List<ServiceAnnotation> allAnnotations
    ) throws IOException {
        String format = normalizeExportFormat(formatRaw);
        List<String> filteredIds = normalizeStringList(indicatorIdsParam);
        Set<String> filteredIdSet = new LinkedHashSet<>(filteredIds);
        List<String> effectiveStatuses = parseHandoffStatuses(statusesParam, !filteredIdSet.isEmpty());
        Set<String> allowedStatusSet = new LinkedHashSet<>(effectiveStatuses);

        String viewFilter = (operationalViewParam != null && !operationalViewParam.isBlank()
                && !"ALL".equalsIgnoreCase(operationalViewParam.trim()))
                ? operationalViewParam.trim()
                : null;

        Instant now = clock.instant();
        String generatedAt = now.toString();
        String handoffId = generateHandoffId(now);

        List<DiagnosticIndicator> selected = new ArrayList<>();
        if (allIndicators != null) {
            for (DiagnosticIndicator ind : allIndicators) {
                if (ind == null) {
                    continue;
                }
                if (!filteredIdSet.isEmpty() && !filteredIdSet.contains(ind.indicatorId)) {
                    continue;
                }
                String state = ind.state != null ? ind.state.trim().toUpperCase(Locale.ROOT) : IndicatorState.ACTIVE.name();
                if (!allowedStatusSet.contains(state)) {
                    continue;
                }
                if (!matchesOperationalView(viewFilter, ind.operationalView)) {
                    continue;
                }
                selected.add(ind);
            }
        }

        selected.sort((a, b) -> {
            int sevCmp = Integer.compare(severityRank(b.severity), severityRank(a.severity));
            if (sevCmp != 0) {
                return sevCmp;
            }
            int labelCmp = compareNaturalIgnoreCase(nonBlank(a.targetLabel, a.targetUid), nonBlank(b.targetLabel, b.targetUid));
            if (labelCmp != 0) {
                return labelCmp;
            }
            int dtcCmp = nullSafe(a.dtcCode).compareTo(nullSafe(b.dtcCode));
            if (dtcCmp != 0) {
                return dtcCmp;
            }
            return nullSafe(a.indicatorId).compareTo(nullSafe(b.indicatorId));
        });

        SiteInfo effectiveSite = siteInfo != null
                ? siteInfo
                : new SiteInfo("OSCAR Site", resolveOscarVersion(), "default", 0, 0, 0);

        List<ServiceAnnotation> recentAnnotations = List.of();
        if (includeHistory && allAnnotations != null && !allAnnotations.isEmpty()) {
            int cap = Math.min(MAX_RECENT_SERVICE_HISTORY, allAnnotations.size());
            recentAnnotations = new ArrayList<>(allAnnotations.subList(0, cap));
        }

        boolean sandboxMode = isSandboxModeActive();

        Map<String, Object> payload = buildPayloadMap(
                handoffId,
                generatedAt,
                effectiveSite,
                effectiveStatuses,
                viewFilter,
                filteredIds,
                selected,
                includeHistory,
                recentAnnotations,
                sandboxMode,
                Integer.MAX_VALUE
        );

        SigningKeyMaterial keyMaterial = getOrCreateSigningKey();

        if ("csv".equals(format)) {
            String csv = buildHandoffCsv(payload);
            byte[] payloadBytes = COMPACT_GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
            String payloadSha256 = sha256HexLower(payloadBytes);
            return new HandoffPackageResult(
                    "csv",
                    handoffId,
                    keyMaterial.publicKeyInfo().keyId(),
                    payloadSha256,
                    null,
                    null,
                    csv,
                    List.of(),
                    false
            );
        }

        Map<String, Object> wireEnvelope = signPayloadToWireEnvelope(payload, keyMaterial);
        boolean trimmedForQr = false;
        QrEncodingResult qrEncoded = null;

        if ("qr".equals(format)) {
            byte[] wireBytes = COMPACT_GSON.toJson(wireEnvelope).getBytes(StandardCharsets.UTF_8);
            byte[] probeCompressed = zlibCompress(wireBytes);
            boolean canTrim = (includeHistory && recentAnnotations.size() > QR_TRIM_SERVICE_HISTORY_LIMIT)
                    || hasOverlongGuidance(selected, QR_TRIM_GUIDANCE_ITEMS_LIMIT);
            if (probeCompressed.length > QR_TRIM_COMPRESSED_THRESHOLD_BYTES && canTrim) {
                List<ServiceAnnotation> trimmedHistory = includeHistory && recentAnnotations.size() > QR_TRIM_SERVICE_HISTORY_LIMIT
                        ? recentAnnotations.subList(0, QR_TRIM_SERVICE_HISTORY_LIMIT)
                        : recentAnnotations;
                payload = buildPayloadMap(
                        handoffId,
                        generatedAt,
                        effectiveSite,
                        effectiveStatuses,
                        viewFilter,
                        filteredIds,
                        selected,
                        includeHistory,
                        trimmedHistory,
                        sandboxMode,
                        QR_TRIM_GUIDANCE_ITEMS_LIMIT
                );
                wireEnvelope = signPayloadToWireEnvelope(payload, keyMaterial);
                wireBytes = COMPACT_GSON.toJson(wireEnvelope).getBytes(StandardCharsets.UTF_8);
                trimmedForQr = true;
            }
            qrEncoded = encodeQrFramesDetailed(HANDOFF_QR_PREFIX, wireBytes);
        }

        Map<String, Object> signedEnvelope = new LinkedHashMap<>(wireEnvelope);
        signedEnvelope.put("payload", payload);

        Map<String, Object> responsePayload;
        if ("qr".equals(format) && qrEncoded != null) {
            int totalQrChars = 0;
            for (String frame : qrEncoded.frames()) {
                totalQrChars += frame.length();
            }
            int decompressedBytes = COMPACT_GSON.toJson(wireEnvelope).getBytes(StandardCharsets.UTF_8).length;
            responsePayload = new LinkedHashMap<>();
            responsePayload.put("envelope", signedEnvelope);
            responsePayload.put("qrFrames", qrEncoded.frames());
            responsePayload.put("qrTransport", qrEncoded.transportText());
            responsePayload.put("frameCount", qrEncoded.frames().size());
            responsePayload.put("totalQrChars", totalQrChars);
            responsePayload.put("maxChunkChars", MAX_QR_CHUNK_CHARS);
            responsePayload.put("compressedBytes", qrEncoded.compressedBytes());
            responsePayload.put("decompressedBytes", decompressedBytes);
            responsePayload.put("trimmedForQr", trimmedForQr);
        } else {
            responsePayload = signedEnvelope;
        }

        String payloadSha256 = (String) wireEnvelope.get("payloadSha256");
        return new HandoffPackageResult(
                format,
                handoffId,
                keyMaterial.publicKeyInfo().keyId(),
                payloadSha256,
                responsePayload,
                wireEnvelope,
                null,
                qrEncoded != null ? qrEncoded.frames() : List.of(),
                trimmedForQr
        );
    }

    private Map<String, Object> signPayloadToWireEnvelope(
            Map<String, Object> payload,
            SigningKeyMaterial keyMaterial
    ) throws IOException {
        byte[] payloadBytes = COMPACT_GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        String payloadB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(payloadBytes);
        String payloadSha256 = sha256HexLower(payloadBytes);
        byte[] sigBytes = signEd25519(keyMaterial, payloadBytes);
        String signatureB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(sigBytes);

        PublicKeyInfo pk = keyMaterial.publicKeyInfo();
        Map<String, Object> sigObj = new LinkedHashMap<>();
        sigObj.put("algorithm", SIGNATURE_ALGORITHM);
        sigObj.put("keyId", pk.keyId());
        sigObj.put("keyFingerprintSha256", pk.keyFingerprintSha256());
        sigObj.put("publicKeyB64", pk.publicKeyB64());
        sigObj.put("signatureB64", signatureB64);

        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("schema", HANDOFF_SCHEMA);
        wire.put("version", HANDOFF_VERSION);
        wire.put("payloadEncoding", PAYLOAD_ENCODING);
        wire.put("payloadB64", payloadB64);
        wire.put("payloadSha256", payloadSha256);
        wire.put("signature", sigObj);
        return wire;
    }

    private static Map<String, Object> buildPayloadMap(
            String handoffId,
            String generatedAt,
            SiteInfo siteInfo,
            List<String> effectiveStatuses,
            String viewFilter,
            List<String> filteredIds,
            List<DiagnosticIndicator> selected,
            boolean includeHistory,
            List<ServiceAnnotation> recentAnnotations,
            boolean sandboxMode,
            int maxGuidanceItemsPerIssue
    ) {
        int criticalCount = 0;
        int maintenanceCount = 0;
        int advisoryCount = 0;
        Set<String> targetsNeedingService = new LinkedHashSet<>();
        List<Map<String, Object>> issueMaps = new ArrayList<>(selected.size());

        for (DiagnosticIndicator ind : selected) {
            if (Severity.CRITICAL.name().equalsIgnoreCase(ind.severity)) {
                criticalCount++;
            } else if (Severity.MAINTENANCE.name().equalsIgnoreCase(ind.severity)) {
                maintenanceCount++;
            } else if (Severity.ADVISORY.name().equalsIgnoreCase(ind.severity)) {
                advisoryCount++;
            }
            String label = nonBlank(ind.targetLabel, ind.targetUid);
            if (!label.isEmpty()) {
                targetsNeedingService.add(label);
            }

            Map<String, Object> issue = new LinkedHashMap<>();
            issue.put("indicatorId", ind.indicatorId);
            issue.put("targetUid", ind.targetUid);
            issue.put("targetLabel", label);
            issue.put("domain", ind.domain);
            issue.put("subsystemType", ind.subsystemType);
            issue.put("equipmentFamily", ind.equipmentFamily);
            issue.put("dtcCode", ind.dtcCode);
            issue.put("ruleId", ind.ruleId);
            issue.put("ruleVersion", ind.ruleVersion);
            issue.put("severity", ind.severity);
            issue.put("state", ind.state);
            issue.put("observedText", ind.observedText);
            issue.put("operatorImpact", ind.operatorImpact);
            issue.put("metrics", ind.metrics != null ? new LinkedHashMap<>(ind.metrics) : new LinkedHashMap<>());
            issue.put("possibleCauses", capStringList(ind.possibleCauses, maxGuidanceItemsPerIssue));
            issue.put("recommendedChecks", capStringList(ind.recommendedChecks, maxGuidanceItemsPerIssue));
            issue.put("firstSeenAt", ind.firstSeenAt);
            issue.put("lastSeenAt", ind.lastSeenAt);
            issue.put("occurrenceCount", ind.occurrenceCount);

            Map<String, Object> ack = new LinkedHashMap<>();
            ack.put("action", ind.ack != null ? ind.ack.action : null);
            ack.put("author", ind.ack != null ? ind.ack.byUser : null);
            ack.put("timestampUtc", ind.ack != null ? ind.ack.at : null);
            ack.put("note", ind.ack != null ? ind.ack.note : null);
            issue.put("ack", ack);

            issueMaps.add(issue);
        }

        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("statuses", effectiveStatuses);
        scope.put("operationalView", viewFilter);
        scope.put("filteredIndicatorIds", filteredIds);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalIssues", issueMaps.size());
        summary.put("critical", criticalCount);
        summary.put("maintenance", maintenanceCount);
        summary.put("advisory", advisoryCount);
        summary.put("targetsNeedingService", new ArrayList<>(targetsNeedingService));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("schema", HANDOFF_SCHEMA);
        payload.put("version", HANDOFF_VERSION);
        payload.put("handoffId", handoffId);
        payload.put("generatedAt", generatedAt);
        payload.put("site", siteInfo.toMap());
        payload.put("scope", scope);
        payload.put("summary", summary);
        payload.put("issues", issueMaps);
        if (includeHistory) {
            List<Map<String, Object>> history = new ArrayList<>(recentAnnotations.size());
            for (ServiceAnnotation ann : recentAnnotations) {
                if (ann != null) {
                    history.add(ann.toMap());
                }
            }
            payload.put("recentServiceHistory", history);
        }
        payload.put("sandboxMode", sandboxMode);
        return payload;
    }

    /**
     * Verifies an {@code org.oscar.maintenance-handoff} v1 envelope (either QR wire envelope or
     * JSON/REST envelope) including schema, SHA-256 payload digest, key fingerprint &amp; keyId
     * consistency, optional pinned public key check, Ed25519 signature verification over exact
     * {@code payloadB64} bytes, and consistency with the optional embedded {@code payload} object.
     */
    @SuppressWarnings("unchecked")
    public static VerificationResult verifyHandoffEnvelope(
            Map<String, Object> envelope,
            String optionalExpectedPublicKeyB64
    ) {
        if (envelope == null) {
            return VerificationResult.fail("Envelope is null");
        }
        Object schema = envelope.get("schema");
        if (!HANDOFF_SCHEMA.equals(schema)) {
            return VerificationResult.fail("Unsupported handoff schema: " + schema);
        }
        Integer version = asExactInt(envelope.get("version"));
        if (version == null || version != HANDOFF_VERSION) {
            return VerificationResult.fail("Unsupported handoff version: " + envelope.get("version"));
        }
        if (!PAYLOAD_ENCODING.equals(envelope.get("payloadEncoding"))) {
            return VerificationResult.fail("Unsupported payloadEncoding: " + envelope.get("payloadEncoding"));
        }

        String payloadB64 = asNonBlankString(envelope.get("payloadB64"));
        String payloadSha256 = asNonBlankString(envelope.get("payloadSha256"));
        if (payloadB64 == null || payloadSha256 == null) {
            return VerificationResult.fail("Missing payloadB64 or payloadSha256");
        }
        Object sigRaw = envelope.get("signature");
        if (!(sigRaw instanceof Map<?, ?> sigMap)) {
            return VerificationResult.fail("Missing signature object");
        }
        if (!SIGNATURE_ALGORITHM.equals(sigMap.get("algorithm"))) {
            return VerificationResult.fail("Unsupported signature algorithm: " + sigMap.get("algorithm"));
        }
        String keyId = asNonBlankString(sigMap.get("keyId"));
        String keyFingerprint = asNonBlankString(sigMap.get("keyFingerprintSha256"));
        String publicKeyB64 = asNonBlankString(sigMap.get("publicKeyB64"));
        String signatureB64 = asNonBlankString(sigMap.get("signatureB64"));
        if (keyId == null || keyFingerprint == null || publicKeyB64 == null || signatureB64 == null) {
            return VerificationResult.fail("Incomplete signature metadata");
        }

        byte[] payloadBytes;
        byte[] rawPub32;
        byte[] sigBytes;
        try {
            payloadBytes = base64UrlDecodeNoPad(payloadB64);
            rawPub32 = base64UrlDecodeNoPad(publicKeyB64);
            sigBytes = base64UrlDecodeNoPad(signatureB64);
        } catch (IllegalArgumentException e) {
            return VerificationResult.fail("Invalid base64url encoding: " + e.getMessage());
        }
        if (rawPub32.length != 32) {
            return VerificationResult.fail("Invalid Ed25519 public key length: " + rawPub32.length);
        }
        if (sigBytes.length != 64) {
            return VerificationResult.fail("Invalid Ed25519 signature length: " + sigBytes.length);
        }

        if (optionalExpectedPublicKeyB64 != null && !optionalExpectedPublicKeyB64.isBlank()) {
            byte[] expectedRaw32;
            try {
                expectedRaw32 = base64UrlDecodeNoPad(optionalExpectedPublicKeyB64.trim());
            } catch (IllegalArgumentException e) {
                return VerificationResult.fail("Invalid expected publicKeyB64: " + e.getMessage());
            }
            if (!MessageDigest.isEqual(rawPub32, expectedRaw32)) {
                return VerificationResult.fail("Public key does not match expected trusted key");
            }
        }

        byte[] spkiDer = buildSpkiDerFromRawPublicKey(rawPub32);
        String computedFingerprint = sha256HexLower(spkiDer);
        if (!computedFingerprint.equalsIgnoreCase(keyFingerprint)) {
            return VerificationResult.fail("keyFingerprintSha256 does not match publicKeyB64");
        }
        String computedKeyId = computedFingerprint.substring(0, 16);
        if (!computedKeyId.equalsIgnoreCase(keyId)) {
            return VerificationResult.fail("keyId does not match keyFingerprintSha256 prefix");
        }

        String computedPayloadSha256 = sha256HexLower(payloadBytes);
        if (!computedPayloadSha256.equalsIgnoreCase(payloadSha256)) {
            return VerificationResult.fail("payloadSha256 digest mismatch");
        }

        try {
            KeyFactory kf = KeyFactory.getInstance(SIGNATURE_ALGORITHM);
            PublicKey pubKey = kf.generatePublic(new X509EncodedKeySpec(spkiDer));
            Signature verifier = Signature.getInstance(SIGNATURE_ALGORITHM);
            verifier.initVerify(pubKey);
            verifier.update(payloadBytes);
            if (!verifier.verify(sigBytes)) {
                return VerificationResult.fail("Ed25519 signature verification failed");
            }
        } catch (GeneralSecurityException e) {
            return VerificationResult.fail("Ed25519 verification error: " + e.getMessage());
        }

        JsonElement parsedEl;
        try {
            parsedEl = JsonParser.parseString(new String(payloadBytes, StandardCharsets.UTF_8));
        } catch (JsonSyntaxException e) {
            return VerificationResult.fail("Signed payload is not valid JSON: " + e.getMessage());
        }
        if (parsedEl == null || !parsedEl.isJsonObject()) {
            return VerificationResult.fail("Signed payload must be a JSON object");
        }

        if (envelope.containsKey("payload") && envelope.get("payload") != null) {
            JsonElement embeddedEl = COMPACT_GSON.toJsonTree(envelope.get("payload"));
            if (!jsonStructurallyEqual(parsedEl, embeddedEl)) {
                return VerificationResult.fail("Embedded payload object does not match signed payloadB64");
            }
        }

        Map<String, Object> decodedPayload = (Map<String, Object>) jsonElementToPlainObject(parsedEl);
        return new VerificationResult(
                true,
                null,
                computedKeyId,
                computedFingerprint,
                publicKeyB64,
                computedPayloadSha256,
                decodedPayload
        );
    }

    /**
     * Builds an RFC 4180 CSV export of a maintenance handoff payload with spreadsheet
     * formula-injection neutralization (prefixing leading {@code =}, {@code +}, {@code -},
     * {@code @}, {@code \t}, {@code \r} with {@code '}).
     */
    @SuppressWarnings("unchecked")
    public static String buildHandoffCsv(Map<String, Object> payload) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append(CSV_HEADER).append("\r\n");
        if (payload == null) {
            return sb.toString();
        }
        String handoffId = nullSafe(asString(payload.get("handoffId")));
        String generatedAt = nullSafe(asString(payload.get("generatedAt")));
        Map<String, Object> site = payload.get("site") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        String deploymentName = nullSafe(asString(site.get("deploymentName")));
        String oscarVersion = nullSafe(asString(site.get("oscarVersion")));

        Object issuesObj = payload.get("issues");
        if (issuesObj instanceof List<?> issues) {
            for (Object item : issues) {
                if (!(item instanceof Map<?, ?> rawIssue)) {
                    continue;
                }
                Map<String, Object> issue = (Map<String, Object>) rawIssue;
                Map<String, Object> ack = issue.get("ack") instanceof Map<?, ?> am
                        ? (Map<String, Object>) am
                        : Map.of();
                List<String> row = List.of(
                        handoffId,
                        generatedAt,
                        deploymentName,
                        oscarVersion,
                        nullSafe(asString(issue.get("targetUid"))),
                        nullSafe(asString(issue.get("targetLabel"))),
                        nullSafe(asString(issue.get("domain"))),
                        nullSafe(asString(issue.get("subsystemType"))),
                        nullSafe(asString(issue.get("equipmentFamily"))),
                        nullSafe(asString(issue.get("dtcCode"))),
                        nullSafe(asString(issue.get("severity"))),
                        nullSafe(asString(issue.get("state"))),
                        nullSafe(asString(issue.get("observedText"))),
                        joinListForCsv(issue.get("possibleCauses")),
                        joinListForCsv(issue.get("recommendedChecks")),
                        nullSafe(asString(issue.get("firstSeenAt"))),
                        nullSafe(asString(issue.get("lastSeenAt"))),
                        nullSafe(asString(ack.get("action"))),
                        nullSafe(asString(ack.get("author"))),
                        nullSafe(asString(ack.get("note")))
                );
                for (int i = 0; i < row.size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(escapeCsvCell(row.get(i)));
                }
                sb.append("\r\n");
            }
        }
        return sb.toString();
    }

    static String escapeCsvCell(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String safe = raw;
        char first = safe.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            safe = "'" + safe;
        }
        boolean needsQuotes = false;
        for (int i = 0; i < safe.length(); i++) {
            char c = safe.charAt(i);
            if (c == ',' || c == '"' || c == '\n' || c == '\r') {
                needsQuotes = true;
                break;
            }
        }
        if (!needsQuotes) {
            return safe;
        }
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }

    private static String joinListForCsv(Object rawList) {
        if (!(rawList instanceof Collection<?> col) || col.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>(col.size());
        for (Object o : col) {
            if (o != null) {
                String s = o.toString().trim();
                if (!s.isEmpty()) {
                    parts.add(s);
                }
            }
        }
        return String.join("; ", parts);
    }

    // =========================================================================
    // Closed-Loop Service Receipt Import (Idempotent, Dry-Run, Atomic Commit)
    // =========================================================================

    /**
     * Validates and optionally commits an {@code org.oscar.service-receipt} v1 payload.
     *
     * <p>When {@code dryRun == false}, all indicator updates, service annotation creations,
     * and idempotency-store recording execute atomically under {@code evalMutationLock}.</p>
     */
    public Map<String, Object> importServiceReceipt(
            JsonObject receiptJson,
            boolean dryRun,
            String importedBy,
            Object evalMutationLock,
            SubsystemHealthStore store,
            KnownTargetDirectory knownTargets,
            Runnable onIndicatorsMutated
    ) throws IOException {
        Objects.requireNonNull(store, "store");
        Object lockObj = evalMutationLock != null ? evalMutationLock : this;
        Instant now = clock.instant();
        String nowIso = now.toString();
        String effectiveUser = (importedBy != null && !importedBy.isBlank()) ? importedBy.trim() : "operator";

        // 1. Validate complete receipt schema before taking the mutation lock.
        ParsedServiceReceipt parsed = parseAndValidateReceipt(receiptJson, nowIso);

        synchronized (lockObj) {
            // 2. Check idempotency store first (zero mutation on duplicate receiptId).
            ImportedReceiptRecord prior = findImportedReceipt(parsed.receiptId());
            if (prior != null) {
                Map<String, Object> dup = new LinkedHashMap<>();
                dup.put("schema", RECEIPT_SCHEMA);
                dup.put("version", RECEIPT_VERSION);
                dup.put("receiptId", parsed.receiptId());
                dup.put("dryRun", dryRun);
                dup.put("alreadyImported", true);
                dup.put("appliedEntries", 0);
                dup.put("annotationsCreated", 0);
                dup.put("indicatorsUpdated", 0);
                dup.put("unmatchedEntries", 0);
                dup.put("originalImport", prior.toMap());
                dup.put("results", List.of());
                return dup;
            }

            // 3. Snapshot indicators & build fast matching indexes.
            Map<String, DiagnosticIndicator> byKey = store.snapshotIndicatorsByKey();
            Map<String, DiagnosticIndicator> byIndicatorId = new HashMap<>(byKey.size() * 2 + 1);
            Map<String, DiagnosticIndicator> byUidDtc = new HashMap<>(byKey.size() * 2 + 1);
            Map<String, DiagnosticIndicator> byLabelDtc = new HashMap<>(byKey.size() * 2 + 1);
            for (DiagnosticIndicator ind : byKey.values()) {
                if (ind == null) {
                    continue;
                }
                if (ind.indicatorId != null && !ind.indicatorId.isBlank()) {
                    byIndicatorId.put(ind.indicatorId.trim(), ind);
                }
                if (ind.targetUid != null && ind.dtcCode != null) {
                    putPreferredIndicator(byUidDtc,
                            ind.targetUid.trim() + "|" + ind.dtcCode.trim().toUpperCase(Locale.ROOT),
                            ind);
                }
                if (ind.targetLabel != null && !ind.targetLabel.isBlank() && ind.dtcCode != null) {
                    putPreferredIndicator(byLabelDtc,
                            ind.targetLabel.trim().toLowerCase(Locale.ROOT) + "|" + ind.dtcCode.trim().toUpperCase(Locale.ROOT),
                            ind);
                }
            }

            List<Map<String, Object>> entryResults = new ArrayList<>(parsed.entries().size());
            List<ServiceAnnotation> annotationsToCreate = new ArrayList<>();
            boolean indicatorsDirty = false;
            int appliedEntries = 0;
            int indicatorsUpdated = 0;
            int unmatchedEntries = 0;
            int previewWillApply = 0;
            int previewWillAnnotateOnly = 0;

            for (ParsedReceiptEntry entry : parsed.entries()) {
                DiagnosticIndicator matchedInd = matchIndicator(entry, byIndicatorId, byUidDtc, byLabelDtc);
                KnownTarget resolvedTarget = resolveTarget(entry, matchedInd, knownTargets);

                String effectiveAction;
                if (entry.explicitResolutionAction() != null) {
                    effectiveAction = entry.explicitResolutionAction();
                } else {
                    effectiveAction = matchedInd != null ? AckAction.RESOLVE.name() : "ANNOTATION_ONLY";
                }

                Map<String, Object> row = new LinkedHashMap<>();
                row.put("index", entry.index());
                row.put("matchedIndicatorId", matchedInd != null ? matchedInd.indicatorId : null);
                row.put("dtcCode", matchedInd != null ? matchedInd.dtcCode : entry.dtcCode());
                row.put("targetUid", resolvedTarget != null ? resolvedTarget.targetUid() : entry.targetUid());
                row.put("targetLabel", resolvedTarget != null ? resolvedTarget.targetLabel() : entry.targetLabel());
                row.put("scopeType", resolvedTarget != null ? resolvedTarget.scopeType().name() : null);
                row.put("serviceCategory", entry.serviceCategory().name());
                row.put("resolutionAction", effectiveAction);
                row.put("externalTicketId", entry.externalTicketId());
                row.put("serviceTimestamp", entry.serviceTimestamp());
                row.put("previousState", matchedInd != null ? matchedInd.state : null);

                if (resolvedTarget == null) {
                    unmatchedEntries++;
                    row.put("status", "UNMATCHED_TARGET");
                    row.put("newState", null);
                    row.put("annotationId", null);
                    entryResults.add(row);
                    continue;
                }

                boolean willUpdateIndicator = matchedInd != null && !"ANNOTATION_ONLY".equals(effectiveAction);
                if (dryRun) {
                    if (willUpdateIndicator) {
                        previewWillApply++;
                        row.put("status", "WILL_APPLY");
                        row.put("newState", targetStateForAction(AckAction.valueOf(effectiveAction)));
                    } else {
                        previewWillAnnotateOnly++;
                        row.put("status", "WILL_ANNOTATE_ONLY");
                        row.put("newState", matchedInd != null ? matchedInd.state : null);
                    }
                    row.put("annotationId", null);
                    entryResults.add(row);
                    continue;
                }

                String summary = formatReceiptAnnotationSummary(parsed, entry);
                String annotationId = UUID.randomUUID().toString();
                List<String> linkedIds = matchedInd != null && matchedInd.indicatorId != null
                        ? List.of(matchedInd.indicatorId)
                        : List.of();
                ServiceAnnotation annotation = new ServiceAnnotation(
                        annotationId,
                        resolvedTarget.scopeType().name(),
                        resolvedTarget.targetUid(),
                        resolvedTarget.targetLabel(),
                        entry.serviceTimestamp(),
                        entry.serviceCategory().name(),
                        summary,
                        effectiveUser,
                        linkedIds
                );
                annotationsToCreate.add(annotation);
                appliedEntries++;

                if (willUpdateIndicator) {
                    AckAction ackAction = AckAction.valueOf(effectiveAction);
                    String ackNote = truncateClean(summary, 500);
                    String resolvedAtAnchor = ackAction == AckAction.RESOLVE ? entry.serviceTimestamp() : null;
                    SubsystemHealthManager.applyAcknowledgeWithResolvedAt(
                            matchedInd,
                            ackAction,
                            ackNote,
                            effectiveUser,
                            now,
                            nowIso,
                            resolvedAtAnchor
                    );
                    indicatorsDirty = true;
                    indicatorsUpdated++;
                    row.put("status", "APPLIED");
                    row.put("newState", matchedInd.state);
                } else {
                    row.put("status", "ANNOTATED_ONLY");
                    row.put("newState", matchedInd != null ? matchedInd.state : null);
                }
                row.put("annotationId", annotationId);
                entryResults.add(row);
            }

            if (!dryRun) {
                if (indicatorsDirty) {
                    store.saveIndicators(byKey.values());
                    if (onIndicatorsMutated != null) {
                        onIndicatorsMutated.run();
                    }
                }
                if (!annotationsToCreate.isEmpty()) {
                    store.addAnnotations(annotationsToCreate);
                }
                ImportedReceiptRecord record = new ImportedReceiptRecord();
                record.receiptId = parsed.receiptId();
                record.importedAt = nowIso;
                record.importedBy = effectiveUser;
                record.sourceSystem = parsed.sourceSystem();
                record.handoffId = parsed.handoffId();
                record.completedAt = parsed.completedAt();
                record.technician = parsed.technician();
                record.entryCount = parsed.entries().size();
                record.appliedEntries = appliedEntries;
                record.annotationsCreated = annotationsToCreate.size();
                record.indicatorsUpdated = indicatorsUpdated;
                recordImportedReceipt(record);
            }

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("schema", RECEIPT_SCHEMA);
            response.put("version", RECEIPT_VERSION);
            response.put("receiptId", parsed.receiptId());
            response.put("sourceSystem", parsed.sourceSystem());
            response.put("handoffId", parsed.handoffId());
            response.put("dryRun", dryRun);
            response.put("alreadyImported", false);
            response.put("entryCount", parsed.entries().size());
            response.put("appliedEntries", dryRun ? 0 : appliedEntries);
            response.put("annotationsCreated", dryRun ? 0 : annotationsToCreate.size());
            response.put("indicatorsUpdated", dryRun ? 0 : indicatorsUpdated);
            response.put("unmatchedEntries", unmatchedEntries);
            if (dryRun) {
                response.put("wouldApplyEntries", previewWillApply);
                response.put("wouldAnnotateOnlyEntries", previewWillAnnotateOnly);
            }
            response.put("results", entryResults);
            return response;
        }
    }

    private static ParsedServiceReceipt parseAndValidateReceipt(JsonObject obj, String defaultTimestampIso) {
        if (obj == null) {
            throw new IllegalArgumentException("Service receipt JSON object is required");
        }
        String schema = getTrimmedString(obj, "schema");
        if (!RECEIPT_SCHEMA.equals(schema)) {
            throw new IllegalArgumentException(
                    "Invalid service receipt schema: expected '" + RECEIPT_SCHEMA + "'");
        }
        Integer version = getExactInt(obj, "version");
        if (version == null || version != RECEIPT_VERSION) {
            throw new IllegalArgumentException(
                    "Unsupported service receipt version: expected " + RECEIPT_VERSION);
        }
        String receiptId = getTrimmedString(obj, "receiptId");
        if (receiptId == null || !RECEIPT_ID_PATTERN.matcher(receiptId).matches()) {
            throw new IllegalArgumentException(
                    "receiptId is required, must be <= 128 chars, and match [A-Za-z0-9._:-]+");
        }
        String sourceSystem = sanitizeControlChars(getTrimmedString(obj, "sourceSystem"));
        if (sourceSystem == null || sourceSystem.isBlank()) {
            sourceSystem = "EXTERNAL";
        } else if (sourceSystem.length() > 64) {
            throw new IllegalArgumentException("sourceSystem must be <= 64 characters");
        }

        String handoffId = sanitizeControlChars(getTrimmedString(obj, "handoffId"));
        if (handoffId != null && handoffId.length() > 128) {
            throw new IllegalArgumentException("handoffId must be <= 128 characters");
        }

        String rawCompletedAt = getTrimmedString(obj, "completedAt");
        String completedAt = null;
        if (rawCompletedAt != null) {
            completedAt = parseIsoTimestampStrict(rawCompletedAt, "completedAt");
        }

        String technician = sanitizeControlChars(getTrimmedString(obj, "technician"));
        if (technician != null && technician.length() > 128) {
            throw new IllegalArgumentException("technician must be <= 128 characters");
        }

        if (!obj.has("entries") || !obj.get("entries").isJsonArray()) {
            throw new IllegalArgumentException("entries array is required");
        }
        JsonArray entriesArr = obj.getAsJsonArray("entries");
        if (entriesArr.isEmpty()) {
            throw new IllegalArgumentException("entries must contain at least 1 item");
        }
        if (entriesArr.size() > MAX_RECEIPT_ENTRIES) {
            throw new IllegalArgumentException(
                    "entries cannot exceed " + MAX_RECEIPT_ENTRIES + " items (received " + entriesArr.size() + ")");
        }

        String entryDefaultTs = completedAt != null ? completedAt : defaultTimestampIso;
        List<ParsedReceiptEntry> parsedEntries = new ArrayList<>(entriesArr.size());

        for (int i = 0; i < entriesArr.size(); i++) {
            JsonElement el = entriesArr.get(i);
            if (el == null || !el.isJsonObject()) {
                throw new IllegalArgumentException("entries[" + i + "] must be a JSON object");
            }
            JsonObject item = el.getAsJsonObject();
            String indicatorId = sanitizeControlChars(getTrimmedString(item, "indicatorId"));
            String targetUid = sanitizeControlChars(getTrimmedString(item, "targetUid"));
            String targetLabel = sanitizeControlChars(getTrimmedString(item, "targetLabel"));
            String dtcCode = sanitizeControlChars(getTrimmedString(item, "dtcCode"));
            if (dtcCode != null) {
                dtcCode = dtcCode.toUpperCase(Locale.ROOT);
            }
            if (isBlank(indicatorId) && isBlank(targetUid) && isBlank(targetLabel)) {
                throw new IllegalArgumentException(
                        "entries[" + i + "] must specify at least one of indicatorId, targetUid, or targetLabel");
            }

            String externalTicketId = sanitizeControlChars(getTrimmedString(item, "externalTicketId"));
            if (externalTicketId != null && externalTicketId.length() > 64) {
                throw new IllegalArgumentException(
                        "entries[" + i + "].externalTicketId exceeds maximum length of 64 characters");
            }

            ServiceCategory category = parseServiceCategoryWithAliases(
                    getTrimmedString(item, "serviceCategory"), i);

            String workPerformed = sanitizeControlChars(getTrimmedString(item, "workPerformed"));
            if (isBlank(workPerformed)) {
                throw new IllegalArgumentException("entries[" + i + "].workPerformed is required");
            }
            if (workPerformed.length() > 1_000) {
                throw new IllegalArgumentException(
                        "entries[" + i + "].workPerformed exceeds maximum length of 1000 characters");
            }

            List<String> partsReplaced = parsePartsReplaced(item, i);

            String rawAction = getTrimmedString(item, "resolutionAction");
            String normalizedAction = null;
            if (rawAction != null) {
                normalizedAction = rawAction.toUpperCase(Locale.ROOT);
                if (!ALLOWED_RECEIPT_ACTIONS.contains(normalizedAction)) {
                    throw new IllegalArgumentException(
                            "entries[" + i + "].resolutionAction is invalid: '" + rawAction + "'");
                }
            }

            String rawEntryTs = getTrimmedString(item, "serviceTimestamp");
            String serviceTimestamp = rawEntryTs != null
                    ? parseIsoTimestampStrict(rawEntryTs, "entries[" + i + "].serviceTimestamp")
                    : entryDefaultTs;

            parsedEntries.add(new ParsedReceiptEntry(
                    i,
                    indicatorId,
                    targetUid,
                    targetLabel,
                    dtcCode,
                    externalTicketId,
                    category,
                    workPerformed,
                    partsReplaced,
                    normalizedAction,
                    serviceTimestamp
            ));
        }

        return new ParsedServiceReceipt(
                receiptId,
                sourceSystem,
                handoffId,
                completedAt,
                technician,
                List.copyOf(parsedEntries)
        );
    }

    static ServiceCategory parseServiceCategoryWithAliases(String raw, int entryIndex) {
        if (raw == null || raw.isBlank()) {
            return ServiceCategory.OTHER;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        return switch (norm) {
            case "HARDWARE_REPLACE", "HARDWARE", "REPAIR", "REPLACE", "REPLACEMENT",
                    "PART_REPLACEMENT", "PARTS_REPLACEMENT", "PARTS_REPLACED",
                    "PMT_REPLACEMENT", "DETECTOR_REPLACEMENT", "COMPONENT_REPLACE" ->
                    ServiceCategory.HARDWARE_REPLACE;
            case "CALIBRATION", "CAL", "RECALIBRATION", "GAIN_ALIGNMENT", "DETECTOR_CALIBRATION" ->
                    ServiceCategory.CALIBRATION;
            case "CLEANING_ALIGNMENT", "CLEANING", "ALIGNMENT", "OPTICS",
                    "OPTICS_CLEANING", "SENSOR_ALIGNMENT", "CLEAN_AND_ALIGN" ->
                    ServiceCategory.CLEANING_ALIGNMENT;
            case "NETWORK_FIX", "NETWORK", "NETWORKING", "UPLINK", "SWITCH",
                    "CABLING", "SWITCH_FIX", "COMMS_FIX" ->
                    ServiceCategory.NETWORK_FIX;
            case "FIRMWARE_UPDATE", "FIRMWARE", "SOFTWARE", "SOFTWARE_UPDATE",
                    "PATCH", "CONFIG", "CONFIG_UPDATE" ->
                    ServiceCategory.FIRMWARE_UPDATE;
            case "OTHER", "GENERAL", "INSPECTION", "PARTS_ORDERED", "DEFERRED",
                    "TRIAGE", "MONITORING" ->
                    ServiceCategory.OTHER;
            default -> throw new IllegalArgumentException(
                    "entries[" + entryIndex + "].serviceCategory is not recognized: '" + raw + "'");
        };
    }

    private static List<String> parsePartsReplaced(JsonObject item, int entryIndex) {
        if (!item.has("partsReplaced") || item.get("partsReplaced").isJsonNull()) {
            return List.of();
        }
        JsonElement el = item.get("partsReplaced");
        if (!el.isJsonArray()) {
            throw new IllegalArgumentException("entries[" + entryIndex + "].partsReplaced must be a JSON array");
        }
        JsonArray arr = el.getAsJsonArray();
        if (arr.size() > 20) {
            throw new IllegalArgumentException(
                    "entries[" + entryIndex + "].partsReplaced cannot exceed 20 items");
        }
        List<String> parts = new ArrayList<>(arr.size());
        for (int p = 0; p < arr.size(); p++) {
            JsonElement partEl = arr.get(p);
            if (partEl == null || !partEl.isJsonPrimitive() || !partEl.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException(
                        "entries[" + entryIndex + "].partsReplaced[" + p + "] must be a string");
            }
            String clean = sanitizeControlChars(partEl.getAsString().trim());
            if (!isBlank(clean)) {
                parts.add(truncateClean(clean, 120));
            }
        }
        return List.copyOf(parts);
    }

    private static DiagnosticIndicator matchIndicator(
            ParsedReceiptEntry entry,
            Map<String, DiagnosticIndicator> byIndicatorId,
            Map<String, DiagnosticIndicator> byUidDtc,
            Map<String, DiagnosticIndicator> byLabelDtc
    ) {
        if (!isBlank(entry.indicatorId())) {
            DiagnosticIndicator exact = byIndicatorId.get(entry.indicatorId());
            if (exact != null) {
                return exact;
            }
        }
        if (!isBlank(entry.targetUid()) && !isBlank(entry.dtcCode())) {
            DiagnosticIndicator byUid = byUidDtc.get(entry.targetUid() + "|" + entry.dtcCode());
            if (byUid != null) {
                return byUid;
            }
        }
        if (!isBlank(entry.targetLabel()) && !isBlank(entry.dtcCode())) {
            DiagnosticIndicator byLbl = byLabelDtc.get(
                    entry.targetLabel().toLowerCase(Locale.ROOT) + "|" + entry.dtcCode());
            if (byLbl != null) {
                return byLbl;
            }
        }
        return null;
    }

    private static KnownTarget resolveTarget(
            ParsedReceiptEntry entry,
            DiagnosticIndicator matchedInd,
            KnownTargetDirectory knownTargets
    ) {
        if (matchedInd != null && !isBlank(matchedInd.targetUid)) {
            String uid = matchedInd.targetUid.trim();
            String label = nonBlank(matchedInd.targetLabel, uid);
            return new KnownTarget(uid, label, resolveAnnotationScope(matchedInd));
        }
        if (knownTargets != null) {
            if (!isBlank(entry.targetUid())) {
                KnownTarget byUid = knownTargets.findByUid(entry.targetUid());
                if (byUid != null) {
                    return byUid;
                }
            }
            if (!isBlank(entry.targetLabel())) {
                KnownTarget byLabel = knownTargets.findByLabelIgnoreCase(entry.targetLabel());
                if (byLabel != null) {
                    return byLabel;
                }
            }
        }
        if (!isBlank(entry.targetUid())) {
            String uid = entry.targetUid().trim();
            String label = nonBlank(entry.targetLabel(), uid);
            return new KnownTarget(uid, label, inferScopeTypeFromTargetUid(uid));
        }
        return null;
    }

    private static AnnotationScopeType resolveAnnotationScope(DiagnosticIndicator target) {
        if ("MOBILE".equalsIgnoreCase(target.subsystemType)) {
            return AnnotationScopeType.MOBILE;
        }
        if ("HOST".equalsIgnoreCase(target.domain)) {
            return AnnotationScopeType.HOST;
        }
        if ("NETWORK".equalsIgnoreCase(target.domain)) {
            return AnnotationScopeType.NETWORK;
        }
        return AnnotationScopeType.LANE;
    }

    private static AnnotationScopeType inferScopeTypeFromTargetUid(String targetUid) {
        String lower = targetUid.toLowerCase(Locale.ROOT);
        if (lower.startsWith("host:") || "site:power".equals(lower)) {
            return AnnotationScopeType.HOST;
        }
        if ("site:network".equals(lower) || lower.startsWith("network:")) {
            return AnnotationScopeType.NETWORK;
        }
        if (lower.startsWith("mobile:") || lower.contains(":mobile:")) {
            return AnnotationScopeType.MOBILE;
        }
        return AnnotationScopeType.LANE;
    }

    private static String targetStateForAction(AckAction action) {
        return switch (action) {
            case RESOLVE -> IndicatorState.RESOLVED.name();
            case DEFER_FOR_MAINTENANCE -> IndicatorState.DEFERRED_MAINTENANCE.name();
            case SNOOZE_24H, SNOOZE_7D, SNOOZE_30D -> IndicatorState.SNOOZED.name();
            case DISMISS_AT_BASELINE -> IndicatorState.DISMISSED_AT_BASELINE.name();
            case REOPEN -> IndicatorState.ACTIVE.name();
        };
    }

    private static String formatReceiptAnnotationSummary(ParsedServiceReceipt receipt, ParsedReceiptEntry entry) {
        StringBuilder sb = new StringBuilder();
        sb.append('[').append(receipt.sourceSystem());
        if (!isBlank(entry.externalTicketId())) {
            sb.append(' ').append(entry.externalTicketId());
        }
        sb.append("] ").append(entry.workPerformed());

        List<String> suffixParts = new ArrayList<>(2);
        if (entry.partsReplaced() != null && !entry.partsReplaced().isEmpty()) {
            suffixParts.add("Parts: " + String.join(", ", entry.partsReplaced()));
        }
        if (!isBlank(receipt.technician())) {
            suffixParts.add("Tech: " + receipt.technician());
        }
        if (!suffixParts.isEmpty()) {
            sb.append(" (").append(String.join("; ", suffixParts)).append(')');
        }
        return truncateClean(sb.toString(), 1_200);
    }

    private static void putPreferredIndicator(
            Map<String, DiagnosticIndicator> map,
            String key,
            DiagnosticIndicator candidate
    ) {
        DiagnosticIndicator current = map.get(key);
        if (current == null || indicatorMatchPriority(candidate.state) < indicatorMatchPriority(current.state)) {
            map.put(key, candidate);
        }
    }

    private static int indicatorMatchPriority(String state) {
        if (IndicatorState.ACTIVE.name().equals(state)) return 0;
        if (IndicatorState.DEFERRED_MAINTENANCE.name().equals(state)) return 1;
        if (IndicatorState.SNOOZED.name().equals(state)) return 2;
        if (IndicatorState.DISMISSED_AT_BASELINE.name().equals(state)) return 3;
        return 4;
    }

    // =========================================================================
    // Idempotency Store Persistence (imported-receipts.v1.json)
    // =========================================================================

    private ImportedReceiptRecord findImportedReceipt(String receiptId) {
        synchronized (receiptsLock) {
            ensureReceiptsLoadedLocked();
            return importedReceipts.get(receiptId);
        }
    }

    private void recordImportedReceipt(ImportedReceiptRecord record) throws IOException {
        synchronized (receiptsLock) {
            ensureReceiptsLoadedLocked();
            importedReceipts.put(record.receiptId, record);
            while (importedReceipts.size() > MAX_IMPORTED_RECEIPTS) {
                String oldestKey = importedReceipts.keySet().iterator().next();
                importedReceipts.remove(oldestKey);
            }
            if (importedReceiptsFile != null) {
                PersistedReceiptsFile payload = new PersistedReceiptsFile();
                payload.schemaVersion = RECEIPTS_STORE_SCHEMA_VERSION;
                payload.updatedAt = clock.instant().toString();
                payload.receipts.addAll(importedReceipts.values());
                writeBytesAtomically(
                        importedReceiptsFile,
                        COMPACT_GSON.toJson(payload).getBytes(StandardCharsets.UTF_8)
                );
            }
        }
    }

    private void ensureReceiptsLoadedLocked() {
        if (receiptsLoaded) {
            return;
        }
        receiptsLoaded = true;
        if (importedReceiptsFile == null) {
            return;
        }
        if (Files.isSymbolicLink(importedReceiptsFile)
                || !Files.isRegularFile(importedReceiptsFile, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            long size = Files.size(importedReceiptsFile);
            if (size <= 0L || size > MAX_RECEIPTS_FILE_BYTES) {
                return;
            }
            String raw = Files.readString(importedReceiptsFile, StandardCharsets.UTF_8);
            PersistedReceiptsFile parsed = COMPACT_GSON.fromJson(raw, PersistedReceiptsFile.class);
            if (parsed != null && parsed.receipts != null) {
                for (ImportedReceiptRecord rec : parsed.receipts) {
                    if (rec != null && rec.receiptId != null && !rec.receiptId.isBlank()) {
                        importedReceipts.put(rec.receiptId, rec);
                        if (importedReceipts.size() >= MAX_IMPORTED_RECEIPTS) {
                            break;
                        }
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("Ignoring unreadable imported receipts state file {}: {}",
                    importedReceiptsFile, e.getMessage());
        }
    }

    // =========================================================================
    // Atomic 0600 File Persistence Helpers
    // =========================================================================

    private static void persistSigningKeyAtomically(Path target, byte[] pkcs8Bytes) throws IOException {
        byte[] copy = Arrays.copyOf(pkcs8Bytes, pkcs8Bytes.length);
        try {
            writeBytesAtomically(target, copy);
        } finally {
            Arrays.fill(copy, (byte) 0);
        }
    }

    private static void writeBytesAtomically(Path target, byte[] bytes) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = target.resolveSibling(target.getFileName().toString() + ".partial-" + UUID.randomUUID());
        Set<OpenOption> opts = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            FileChannel channel;
            try {
                channel = FileChannel.open(temp, opts, PosixFilePermissions.asFileAttribute(OWNER_RW_PERMISSIONS));
            } catch (UnsupportedOperationException ignored) {
                channel = FileChannel.open(temp, opts);
            }
            try (FileChannel ch = channel) {
                setOwnerReadWritePermissions(temp);
                ByteBuffer buf = ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) {
                    ch.write(buf);
                }
                ch.force(true);
            }
            moveAtomically(temp, target);
            setOwnerReadWritePermissions(target);
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void setOwnerReadWritePermissions(Path path) {
        try {
            Files.setPosixFilePermissions(path, OWNER_RW_PERMISSIONS);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Best-effort on non-POSIX filesystems (e.g., Windows NTFS).
        }
    }

    // =========================================================================
    // Miscellaneous Helpers
    // =========================================================================

    public static String resolveOscarVersion() {
        String prop = System.getProperty("oscar.version");
        if (prop != null && !prop.isBlank()) {
            return prop.trim();
        }
        String env = System.getenv("OSCAR_VERSION");
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        return "4.1.1";
    }

    private static boolean isSandboxModeActive() {
        if (TrainingSandboxEnvironment.isSandboxMode()) {
            return true;
        }
        String legacyEnv = System.getenv("OSCAR_TRAINING_SANDBOX");
        return legacyEnv != null && ("true".equalsIgnoreCase(legacyEnv.trim()) || "1".equals(legacyEnv.trim()));
    }

    private String generateHandoffId(Instant now) {
        byte[] rnd = new byte[4];
        random.nextBytes(rnd);
        return "mh-" + COMPACT_UTC_TS.format(now) + "-" + toHexLower(rnd);
    }

    private static String normalizeExportFormat(String raw) {
        if (raw == null || raw.isBlank()) {
            return "json";
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if ("json".equals(norm) || "csv".equals(norm) || "qr".equals(norm)) {
            return norm;
        }
        throw new IllegalArgumentException("Unsupported handoff format: '" + raw + "' (expected json, csv, or qr)");
    }

    private static List<String> parseHandoffStatuses(String statusesParam, boolean explicitIndicatorIds) {
        if (statusesParam == null || statusesParam.isBlank()) {
            return explicitIndicatorIds ? ALL_INDICATOR_STATUSES : DEFAULT_HANDOFF_STATUSES;
        }
        Set<String> parsed = new LinkedHashSet<>();
        for (String token : statusesParam.split(",")) {
            String trimmed = token.trim().toUpperCase(Locale.ROOT);
            if (trimmed.isEmpty()) {
                continue;
            }
            if ("ALL".equals(trimmed)) {
                return ALL_INDICATOR_STATUSES;
            }
            try {
                parsed.add(IndicatorState.valueOf(trimmed).name());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Unknown indicator status filter: '" + token.trim() + "'");
            }
        }
        return parsed.isEmpty() ? DEFAULT_HANDOFF_STATUSES : new ArrayList<>(parsed);
    }

    private static List<String> normalizeStringList(List<String> input) {
        if (input == null || input.isEmpty()) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String item : input) {
            if (item == null) {
                continue;
            }
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                seen.add(trimmed);
            }
        }
        return new ArrayList<>(seen);
    }

    private static List<String> capStringList(List<String> input, int limit) {
        if (input == null || input.isEmpty() || limit <= 0) {
            return List.of();
        }
        int count = Math.min(input.size(), limit);
        List<String> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String s = input.get(i);
            if (s != null) {
                out.add(s);
            }
        }
        return out;
    }

    private static boolean hasOverlongGuidance(List<DiagnosticIndicator> indicators, int limit) {
        if (indicators == null) {
            return false;
        }
        for (DiagnosticIndicator ind : indicators) {
            if (ind == null) {
                continue;
            }
            if ((ind.possibleCauses != null && ind.possibleCauses.size() > limit)
                    || (ind.recommendedChecks != null && ind.recommendedChecks.size() > limit)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesOperationalView(String requestedView, String storedViews) {
        if (requestedView == null || requestedView.isBlank()) {
            return true;
        }
        if (storedViews == null || storedViews.isBlank()) {
            return false;
        }
        for (String part : storedViews.split(",")) {
            if (requestedView.equalsIgnoreCase(part.trim())) {
                return true;
            }
        }
        return false;
    }

    private static int severityRank(String severity) {
        if (severity == null) {
            return 0;
        }
        try {
            return Severity.valueOf(severity.trim().toUpperCase(Locale.ROOT)).rank();
        } catch (IllegalArgumentException ignored) {
            return 0;
        }
    }

    static int compareNaturalIgnoreCase(String a, String b) {
        String s1 = a != null ? a : "";
        String s2 = b != null ? b : "";
        int i = 0;
        int j = 0;
        int n1 = s1.length();
        int n2 = s2.length();
        while (i < n1 && j < n2) {
            char c1 = s1.charAt(i);
            char c2 = s2.charAt(j);
            if (Character.isDigit(c1) && Character.isDigit(c2)) {
                int iStart = i;
                while (i < n1 && Character.isDigit(s1.charAt(i))) i++;
                int jStart = j;
                while (j < n2 && Character.isDigit(s2.charAt(j))) j++;
                BigInteger num1 = new BigInteger(s1.substring(iStart, i));
                BigInteger num2 = new BigInteger(s2.substring(jStart, j));
                int numCmp = num1.compareTo(num2);
                if (numCmp != 0) {
                    return numCmp;
                }
                int lenCmp = Integer.compare(i - iStart, j - jStart);
                if (lenCmp != 0) {
                    return lenCmp;
                }
            } else {
                char u1 = Character.toLowerCase(c1);
                char u2 = Character.toLowerCase(c2);
                if (u1 != u2) {
                    return Character.compare(u1, u2);
                }
                i++;
                j++;
            }
        }
        return Integer.compare(n1 - i, n2 - j);
    }

    private static byte[] base64UrlDecodeNoPad(String raw) {
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("Empty base64url string");
        }
        if (raw.indexOf('=') >= 0) {
            throw new IllegalArgumentException("Unpadded base64url expected");
        }
        return Base64.getUrlDecoder().decode(raw);
    }

    private static String sha256HexLower(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return toHexLower(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String sha256HexUpper(byte[] bytes) {
        return sha256HexLower(bytes).toUpperCase(Locale.ROOT);
    }

    private static String toHexLower(byte[] bytes) {
        char[] hex = new char[bytes.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 0x0F];
        }
        return new String(hex);
    }

    private static Object jsonElementToPlainObject(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (el.isJsonPrimitive()) {
            JsonPrimitive prim = el.getAsJsonPrimitive();
            if (prim.isBoolean()) {
                return prim.getAsBoolean();
            }
            if (prim.isString()) {
                return prim.getAsString();
            }
            if (prim.isNumber()) {
                String s = prim.getAsString();
                if (!s.contains(".") && !s.contains("e") && !s.contains("E")) {
                    try {
                        long lv = Long.parseLong(s);
                        if (lv >= Integer.MIN_VALUE && lv <= Integer.MAX_VALUE) {
                            return (int) lv;
                        }
                        return lv;
                    } catch (NumberFormatException ignored) {
                    }
                }
                return prim.getAsDouble();
            }
        }
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            List<Object> list = new ArrayList<>(arr.size());
            for (JsonElement child : arr) {
                list.add(jsonElementToPlainObject(child));
            }
            return list;
        }
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            Map<String, Object> map = new LinkedHashMap<>(obj.size());
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                map.put(e.getKey(), jsonElementToPlainObject(e.getValue()));
            }
            return map;
        }
        return null;
    }

    private static boolean jsonStructurallyEqual(JsonElement a, JsonElement b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || a.isJsonNull() != b.isJsonNull()) {
            return false;
        }
        if (a.isJsonNull()) {
            return true;
        }
        if (a.isJsonPrimitive() && b.isJsonPrimitive()) {
            JsonPrimitive pa = a.getAsJsonPrimitive();
            JsonPrimitive pb = b.getAsJsonPrimitive();
            if (pa.isNumber() && pb.isNumber()) {
                try {
                    return new BigDecimal(pa.getAsString()).compareTo(new BigDecimal(pb.getAsString())) == 0;
                } catch (NumberFormatException e) {
                    return Double.compare(pa.getAsDouble(), pb.getAsDouble()) == 0;
                }
            }
            return pa.equals(pb);
        }
        if (a.isJsonArray() && b.isJsonArray()) {
            JsonArray aa = a.getAsJsonArray();
            JsonArray ab = b.getAsJsonArray();
            if (aa.size() != ab.size()) {
                return false;
            }
            for (int i = 0; i < aa.size(); i++) {
                if (!jsonStructurallyEqual(aa.get(i), ab.get(i))) {
                    return false;
                }
            }
            return true;
        }
        if (a.isJsonObject() && b.isJsonObject()) {
            JsonObject oa = a.getAsJsonObject();
            JsonObject ob = b.getAsJsonObject();
            if (oa.size() != ob.size()) {
                return false;
            }
            for (Map.Entry<String, JsonElement> e : oa.entrySet()) {
                if (!ob.has(e.getKey()) || !jsonStructurallyEqual(e.getValue(), ob.get(e.getKey()))) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static String parseIsoTimestampStrict(String raw, String fieldName) {
        try {
            return Instant.parse(raw.trim()).toString();
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid ISO-8601 UTC timestamp for " + fieldName + ": '" + raw + "'", e);
        }
    }

    private static String getTrimmedString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(key + " must be a string");
        }
        String trimmed = el.getAsString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static Integer getExactInt(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        try {
            BigDecimal bd = new BigDecimal(el.getAsString());
            return bd.intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            return null;
        }
    }

    private static Integer asExactInt(Object val) {
        if (val instanceof Integer i) {
            return i;
        }
        if (val instanceof Long l && l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) {
            return l.intValue();
        }
        if (val instanceof Number n) {
            double d = n.doubleValue();
            if (Double.isFinite(d) && d == Math.rint(d) && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) {
                return (int) d;
            }
        }
        return null;
    }

    private static String asNonBlankString(Object val) {
        if (val instanceof String s) {
            String trimmed = s.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
        return null;
    }

    private static String asString(Object val) {
        return val != null ? val.toString() : null;
    }

    private static String sanitizeControlChars(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.replaceAll("[\\p{Cntrl}&&[^\\t\\n\\r]]", "").trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    private static String truncateClean(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s;
        }
        return s.substring(0, maxLen);
    }

    private static String nonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) {
            return primary.trim();
        }
        return fallback != null ? fallback.trim() : "";
    }

    private static String nullSafe(String s) {
        return s != null ? s : "";
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
