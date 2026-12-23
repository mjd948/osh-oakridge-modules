/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package org.sensorhub.impl.security.session;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import org.slf4j.Logger;

/**
 * Opt-in, non-blocking RFC 5424 + RFC 5425 Syslog-over-TLS SIEM forwarder.
 *
 * <p>Zero-overhead invariant: when {@code syslogTlsEnabled} is {@code false} (the default) or
 * {@code syslogTlsHost} is blank, this forwarder allocates no queue, spawns zero threads, opens
 * zero sockets, and registers no {@link OscarSettingsAuditLog} callback.</p>
 *
 * <p>Security invariants when enabled:
 * <ul>
 *   <li>TLSv1.2 / TLSv1.3 only with {@code HTTPS} endpoint identification (hostname/IP verification).</li>
 *   <li>Optional private CA bundle merged with system trust via {@link OidcClientHelper}.</li>
 *   <li>Bounded {@link ArrayBlockingQueue} ({@value #QUEUE_CAPACITY}) using non-blocking {@code offer}
 *       so an unreachable SIEM collector never stalls HTTP authentication or admin requests.</li>
 *   <li>Strict CR/LF/control-character removal, RFC 5424 SD-PARAM escaping, {@value #MAX_MESSAGE_BYTES}-byte
 *       UTF-8 cap, and {@link OscarSettingsAuditLog} secret redaction.</li>
 * </ul>
 */
final class SyslogTlsForwarder implements AutoCloseable {

    static final int QUEUE_CAPACITY = 2048;
    static final int MAX_MESSAGE_BYTES = 4096;
    static final int DEFAULT_PORT = 6514;
    static final int DEFAULT_FACILITY = 10; // security/authorization (authpriv)
    static final String DEFAULT_APP_NAME = "oscar";
    static final String WORKER_THREAD_NAME = "oscar-siem-syslog-tls";

    private static final int SEVERITY_WARNING = 4;
    private static final int SEVERITY_NOTICE = 5;
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 5_000;
    private static final int DEFAULT_SO_TIMEOUT_MS = 5_000;
    private static final long INITIAL_BACKOFF_MS = 250L;
    private static final long MAX_BACKOFF_MS = 30_000L;
    private static final long WARN_LOG_INTERVAL_MS = 30_000L;
    private static final String SD_ID = "oscar@32473";

    private static final String CACHED_HOSTNAME = resolveLocalHostname();
    private static final String CACHED_PROC_ID = resolveProcId();

    record ConfigSnapshot(
            boolean active,
            String host,
            int port,
            String caPath,
            int facility,
            String appName,
            boolean forwardAuthFailures
    ) {
        static final ConfigSnapshot DISABLED =
                new ConfigSnapshot(false, "", DEFAULT_PORT, "", DEFAULT_FACILITY, DEFAULT_APP_NAME, true);

        boolean sameEndpoint(ConfigSnapshot other) {
            if (other == null) {
                return false;
            }
            return host.equals(other.host) && port == other.port && caPath.equals(other.caPath);
        }
    }

    private record CachedSslContext(String pathKey, String fingerprint, SSLContext context) {}

    private final Logger log;
    private final Consumer<OscarSettingsAuditLog.AuditRecord> auditConsumer = this::forwardAuditRecord;
    private final AtomicLong sentCount = new AtomicLong();
    private final AtomicLong droppedCount = new AtomicLong();
    private final AtomicLong failedCount = new AtomicLong();
    private final AtomicLong lastSentAtMillis = new AtomicLong();
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final AtomicLong configGeneration = new AtomicLong();
    private final Object backoffLock = new Object();

    private volatile ConfigSnapshot activeConfig = ConfigSnapshot.DISABLED;
    private volatile ArrayBlockingQueue<String> queue;
    private volatile boolean running;
    private volatile String lastError = "";
    private volatile long lastWarnLogMillis;
    private volatile SSLSocket activeSocket;
    private volatile int connectTimeoutMs = DEFAULT_CONNECT_TIMEOUT_MS;
    private volatile int soTimeoutMs = DEFAULT_SO_TIMEOUT_MS;
    private volatile long initialBackoffMs = INITIAL_BACKOFF_MS;

    private Thread workerThread;
    private boolean auditHookRegistered;
    private CachedSslContext cachedSslContext;

    SyslogTlsForwarder(BasicSessionConfig config, Logger log) {
        this.log = log;
        reconfigure(config);
    }

    synchronized void reconfigure(BasicSessionConfig config) {
        ConfigSnapshot next = snapshotFrom(config);
        ConfigSnapshot prev = this.activeConfig;

        if (!next.active()) {
            this.activeConfig = ConfigSnapshot.DISABLED;
            this.running = false;
            this.configGeneration.incrementAndGet();
            unregisterAuditHookLocked();
            stopWorkerLocked();
            this.queue = null;
            this.connected.set(false);
            return;
        }

        boolean endpointChanged = !prev.active() || !prev.sameEndpoint(next);
        this.activeConfig = next;
        if (this.queue == null) {
            this.queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
        }
        if (endpointChanged) {
            this.configGeneration.incrementAndGet();
            closeSocketQuietly();
            wakeBackoffWaiter();
        }
        this.running = true;
        if (this.workerThread == null || !this.workerThread.isAlive()) {
            Thread t = new Thread(this::runWorkerLoop, WORKER_THREAD_NAME);
            t.setDaemon(true);
            this.workerThread = t;
            t.start();
        }
        registerAuditHookLocked();
    }

    boolean isActive() {
        return activeConfig.active();
    }

    void forwardAuditRecord(OscarSettingsAuditLog.AuditRecord rec) {
        ConfigSnapshot cfg = this.activeConfig;
        if (!cfg.active() || rec == null) {
            return;
        }
        String formatted = formatAuditRecord(cfg, rec);
        enqueue(formatted);
    }

    void forwardAuthFailure(String authMethod,
                            String username,
                            String clientIp,
                            int httpStatus,
                            String reason,
                            String requestPath) {
        ConfigSnapshot cfg = this.activeConfig;
        if (!cfg.active() || !cfg.forwardAuthFailures()) {
            return;
        }
        String formatted = formatAuthFailure(
                cfg, authMethod, username, clientIp, httpStatus, reason, requestPath, Instant.now());
        enqueue(formatted);
    }

    private void enqueue(String message) {
        ArrayBlockingQueue<String> q = this.queue;
        if (q == null || message == null || message.isEmpty()) {
            return;
        }
        if (!q.offer(message)) {
            droppedCount.incrementAndGet();
        }
    }

    Map<String, Object> telemetrySummary() {
        ConfigSnapshot cfg = this.activeConfig;
        ArrayBlockingQueue<String> q = this.queue;
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("active", cfg.active());
        map.put("connected", connected.get());
        map.put("queued", q != null ? q.size() : 0);
        map.put("queueCapacity", QUEUE_CAPACITY);
        map.put("sentCount", sentCount.get());
        map.put("droppedCount", droppedCount.get());
        map.put("failedCount", failedCount.get());
        long lastSent = lastSentAtMillis.get();
        map.put("lastSentAt", lastSent > 0L ? Instant.ofEpochMilli(lastSent).toString() : "");
        map.put("lastError", lastError);
        return map;
    }

    void setTimeoutsForTesting(int connectTimeoutMs, int soTimeoutMs, long initialBackoffMs) {
        this.connectTimeoutMs = Math.max(50, connectTimeoutMs);
        this.soTimeoutMs = Math.max(50, soTimeoutMs);
        this.initialBackoffMs = Math.max(10L, initialBackoffMs);
    }

    @Override
    public synchronized void close() {
        this.activeConfig = ConfigSnapshot.DISABLED;
        this.running = false;
        this.configGeneration.incrementAndGet();
        unregisterAuditHookLocked();
        stopWorkerLocked();
        this.queue = null;
        this.connected.set(false);
    }

    private void registerAuditHookLocked() {
        if (!auditHookRegistered) {
            OscarSettingsAuditLog.setSiemForwarder(auditConsumer);
            auditHookRegistered = true;
        }
    }

    private void unregisterAuditHookLocked() {
        if (auditHookRegistered) {
            OscarSettingsAuditLog.clearSiemForwarderIfMatches(auditConsumer);
            auditHookRegistered = false;
        }
    }

    private void stopWorkerLocked() {
        closeSocketQuietly();
        wakeBackoffWaiter();
        Thread t = this.workerThread;
        this.workerThread = null;
        if (t != null) {
            t.interrupt();
            if (t != Thread.currentThread()) {
                try {
                    t.join(2_000L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void wakeBackoffWaiter() {
        synchronized (backoffLock) {
            backoffLock.notifyAll();
        }
    }

    private void runWorkerLoop() {
        long backoffMs = initialBackoffMs;
        long connectedGeneration = -1L;

        try {
            while (running) {
                ArrayBlockingQueue<String> q = this.queue;
                if (q == null) {
                    break;
                }
                String msg;
                try {
                    msg = q.poll(500L, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    if (!running) {
                        break;
                    }
                    continue;
                }
                if (msg == null) {
                    // Check for endpoint rotation while idle
                    if (activeSocket != null && connectedGeneration != configGeneration.get()) {
                        closeSocketQuietly();
                    }
                    continue;
                }

                ConfigSnapshot cfg = this.activeConfig;
                if (!cfg.active() || !running) {
                    break;
                }

                long targetGen = configGeneration.get();
                boolean hadOpenSocket = activeSocket != null
                        && !activeSocket.isClosed()
                        && connectedGeneration == targetGen;
                if (!hadOpenSocket && activeSocket != null) {
                    closeSocketQuietly();
                }

                boolean delivered = false;
                try {
                    if (activeSocket == null || activeSocket.isClosed()) {
                        activeSocket = openTlsSocket(cfg);
                        connectedGeneration = targetGen;
                        connected.set(true);
                        lastError = "";
                    }
                    writeOctetCountedFrame(activeSocket, msg);
                    sentCount.incrementAndGet();
                    lastSentAtMillis.set(System.currentTimeMillis());
                    backoffMs = initialBackoffMs;
                    delivered = true;
                } catch (IOException | RuntimeException firstErr) {
                    closeSocketQuietly();
                    // One immediate reconnect attempt if a previously healthy socket went stale
                    if (hadOpenSocket && running && activeConfig.active()) {
                        try {
                            ConfigSnapshot retryCfg = this.activeConfig;
                            long retryGen = configGeneration.get();
                            activeSocket = openTlsSocket(retryCfg);
                            connectedGeneration = retryGen;
                            connected.set(true);
                            lastError = "";
                            writeOctetCountedFrame(activeSocket, msg);
                            sentCount.incrementAndGet();
                            lastSentAtMillis.set(System.currentTimeMillis());
                            backoffMs = initialBackoffMs;
                            delivered = true;
                        } catch (IOException | RuntimeException retryErr) {
                            closeSocketQuietly();
                            recordDeliveryFailure(retryErr);
                        }
                    } else {
                        recordDeliveryFailure(firstErr);
                    }
                }

                if (!delivered) {
                    droppedCount.incrementAndGet();
                    if (!running) {
                        break;
                    }
                    if (configGeneration.get() != targetGen) {
                        backoffMs = initialBackoffMs;
                        continue;
                    }
                    long sleepDuration = backoffMs;
                    backoffMs = Math.min(MAX_BACKOFF_MS, Math.max(initialBackoffMs, backoffMs * 2L));
                    synchronized (backoffLock) {
                        if (!running) {
                            break;
                        }
                        if (configGeneration.get() != targetGen) {
                            backoffMs = initialBackoffMs;
                        } else {
                            try {
                                backoffLock.wait(sleepDuration);
                            } catch (InterruptedException ie) {
                                if (!running) {
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            closeSocketQuietly();
        }
    }

    private void recordDeliveryFailure(Exception err) {
        failedCount.incrementAndGet();
        String msg = err.getMessage() != null ? err.getMessage() : err.getClass().getSimpleName();
        String sanitized = sanitizeMsg(msg);
        lastError = sanitized.isEmpty() ? err.getClass().getSimpleName() : sanitized;
        long now = System.currentTimeMillis();
        if (now - lastWarnLogMillis >= WARN_LOG_INTERVAL_MS) {
            lastWarnLogMillis = now;
            if (log != null) {
                log.warn("SIEM Syslog-over-TLS delivery failed ({}:{}): {}",
                        activeConfig.host(), activeConfig.port(), lastError);
            }
        }
    }

    private SSLSocket openTlsSocket(ConfigSnapshot cfg) throws IOException {
        SSLSocket socket = null;
        try {
            SSLContext sslContext = resolveSslContext(cfg.caPath());
            socket = (SSLSocket) sslContext.getSocketFactory().createSocket();
            socket.connect(new InetSocketAddress(cfg.host(), cfg.port()), connectTimeoutMs);
            socket.setSoTimeout(soTimeoutMs);
            socket.setTcpNoDelay(true);

            String[] protocols = selectAllowedTlsProtocols(socket.getSupportedProtocols());
            if (protocols.length == 0) {
                throw new IOException("JVM TLS provider does not support TLSv1.2 or TLSv1.3");
            }
            socket.setEnabledProtocols(protocols);

            SSLParameters params = socket.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            if (!isIpLiteral(cfg.host())) {
                params.setServerNames(List.of(new SNIHostName(cfg.host())));
            }
            socket.setSSLParameters(params);
            socket.startHandshake();
            return socket;
        } catch (IOException | RuntimeException e) {
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }
            if (e instanceof IOException io) {
                throw io;
            }
            throw new IOException("TLS setup failed: " + e.getMessage(), e);
        }
    }

    private static void writeOctetCountedFrame(SSLSocket socket, String message) throws IOException {
        byte[] payload = message.getBytes(StandardCharsets.UTF_8);
        byte[] prefix = (payload.length + " ").getBytes(StandardCharsets.US_ASCII);
        OutputStream out = socket.getOutputStream();
        out.write(prefix);
        out.write(payload);
        out.flush();
    }

    private SSLContext resolveSslContext(String rawCaPath) throws IOException {
        String caPath;
        try {
            caPath = validateCaCertificatePath(rawCaPath);
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }
        if (caPath.isEmpty()) {
            try {
                return SSLContext.getDefault();
            } catch (GeneralSecurityException e) {
                throw new IOException("Default SSLContext unavailable", e);
            }
        }
        Path path = Path.of(caPath).toAbsolutePath().normalize();
        List<Path> certFiles = OidcClientHelper.collectPemCertificateFiles(path);
        StringBuilder fp = new StringBuilder();
        for (Path certFile : certFiles) {
            fp.append(certFile)
                    .append('|').append(Files.size(certFile))
                    .append('|').append(Files.getLastModifiedTime(certFile, LinkOption.NOFOLLOW_LINKS).toMillis())
                    .append(';');
        }
        String fingerprint = fp.toString();
        CachedSslContext existing = this.cachedSslContext;
        if (existing != null && existing.pathKey().equals(path.toString()) && existing.fingerprint().equals(fingerprint)) {
            return existing.context();
        }
        SSLContext built = OidcClientHelper.buildCompositeSslContext(certFiles);
        this.cachedSslContext = new CachedSslContext(path.toString(), fingerprint, built);
        return built;
    }

    private void closeSocketQuietly() {
        connected.set(false);
        SSLSocket s = this.activeSocket;
        this.activeSocket = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    // -------------------------------------------------------------------------
    // RFC 5424 Formatting, Sanitization & Secret Redaction
    // -------------------------------------------------------------------------

    static String formatAuditRecord(ConfigSnapshot cfg, OscarSettingsAuditLog.AuditRecord rec) {
        int severity = ("denied".equalsIgnoreCase(rec.outcome)
                || "error".equalsIgnoreCase(rec.outcome)
                || "warning".equalsIgnoreCase(rec.outcome))
                ? SEVERITY_WARNING
                : SEVERITY_NOTICE;
        int pri = (cfg.facility() * 8) + severity;
        String ts = sanitizeTimestamp(rec.ts, Instant.now());
        String msgId = sanitizeMsgId("audit." + safeTokenPart(rec.category) + "." + safeTokenPart(rec.action));

        StringBuilder sd = new StringBuilder(256);
        sd.append('[').append(SD_ID);
        appendSdParam(sd, "eventId", rec.id, 64);
        appendSdParam(sd, "category", rec.category, 40);
        appendSdParam(sd, "action", rec.action, 48);
        appendSdParam(sd, "actor", rec.actor, 96);
        appendSdParam(sd, "authMode", rec.authMode, 32);
        appendSdParam(sd, "clientIp", rec.clientIp, 64);
        appendSdParam(sd, "targetType", rec.targetType, 64);
        appendSdParam(sd, "targetId", rec.targetId, 128);
        appendSdParam(sd, "targetName", rec.targetName, 160);
        appendSdParam(sd, "outcome", rec.outcome, 24);
        appendSdParam(sd, "httpStatus", String.valueOf(rec.httpStatus), 8);
        if (rec.changedFields != null && !rec.changedFields.isEmpty()) {
            appendSdParam(sd, "changedFields", String.join(",", rec.changedFields), 256);
        }
        sd.append(']');

        String msg = sanitizeMsg(rec.summary);
        return assembleRfc5424(pri, ts, cfg.appName(), msgId, sd.toString(), msg);
    }

    static String formatAuthFailure(ConfigSnapshot cfg,
                                    String authMethod,
                                    String username,
                                    String clientIp,
                                    int httpStatus,
                                    String reason,
                                    String requestPath,
                                    Instant now) {
        int pri = (cfg.facility() * 8) + SEVERITY_WARNING;
        String ts = (now != null ? now : Instant.now()).toString();
        String msgId = sanitizeMsgId("auth.failure." + safeTokenPart(authMethod));

        StringBuilder sd = new StringBuilder(256);
        sd.append('[').append(SD_ID);
        appendSdParam(sd, "category", "auth", 32);
        appendSdParam(sd, "action", "auth_failure", 32);
        appendSdParam(sd, "authMethod", authMethod, 32);
        if (username != null && !username.isBlank()) {
            appendSdParam(sd, "actor", username, 96);
        }
        appendSdParam(sd, "clientIp", clientIp, 64);
        appendSdParam(sd, "httpStatus", String.valueOf(httpStatus), 8);
        if (requestPath != null && !requestPath.isBlank()) {
            appendSdParam(sd, "path", requestPath, 160);
        }
        appendSdParam(sd, "outcome", "denied", 24);
        sd.append(']');

        String msg = sanitizeMsg(reason);
        return assembleRfc5424(pri, ts, cfg.appName(), msgId, sd.toString(), msg);
    }

    private static String assembleRfc5424(int pri,
                                          String timestamp,
                                          String appName,
                                          String msgId,
                                          String structuredData,
                                          String msg) {
        String headerAndSd = "<" + pri + ">1 "
                + timestamp + " "
                + CACHED_HOSTNAME + " "
                + sanitizeHeaderToken(appName, 48, DEFAULT_APP_NAME) + " "
                + CACHED_PROC_ID + " "
                + sanitizeHeaderToken(msgId, 32, "-") + " "
                + structuredData;
        String full = (msg == null || msg.isEmpty()) ? headerAndSd : headerAndSd + " " + msg;
        return enforceMaxUtf8Bytes(full, MAX_MESSAGE_BYTES);
    }

    static void appendSdParam(StringBuilder sd, String key, String rawValue, int maxChars) {
        if (rawValue == null || rawValue.isEmpty()) {
            return;
        }
        String sanitized = sanitizeSdParamValue(rawValue, maxChars);
        if (sanitized.isEmpty()) {
            return;
        }
        sd.append(' ').append(key).append("=\"").append(sanitized).append('"');
    }

    static String sanitizeSdParamValue(String raw, int maxChars) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String cleaned = stripControlCharsToSpace(raw).trim();
        if (cleaned.isEmpty()) {
            return "";
        }
        cleaned = OscarSettingsAuditLog.redactInlineSecrets(cleaned);
        if (cleaned.length() > maxChars) {
            cleaned = cleaned.substring(0, Math.max(0, maxChars - 3)) + "...";
        }
        // Escape RFC 5424 Section 6.3.3 PARAM-VALUE characters: \, ", ]
        StringBuilder escaped = new StringBuilder(cleaned.length() + 8);
        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            if (c == '\\' || c == '"' || c == ']') {
                escaped.append('\\');
            }
            escaped.append(c);
        }
        return escaped.toString();
    }

    static String sanitizeMsg(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String cleaned = stripControlCharsToSpace(raw).trim();
        if (cleaned.isEmpty()) {
            return "";
        }
        return OscarSettingsAuditLog.redactInlineSecrets(cleaned);
    }

    static String sanitizeHeaderToken(String raw, int maxLen, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
        for (int i = 0; i < raw.length() && sb.length() < maxLen; i++) {
            char c = raw.charAt(i);
            if (c >= 0x21 && c <= 0x7E) {
                sb.append(c);
            }
        }
        return sb.length() == 0 ? fallback : sb.toString();
    }

    static String sanitizeAppName(String raw) {
        return sanitizeHeaderToken(raw, 48, DEFAULT_APP_NAME);
    }

    private static String sanitizeMsgId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "-";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), 32));
        for (int i = 0; i < raw.length() && sb.length() < 32; i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-') {
                sb.append(c);
            }
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }

    private static String safeTokenPart(String raw) {
        return raw == null || raw.isBlank() ? "event" : raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String sanitizeTimestamp(String rawTs, Instant fallback) {
        if (rawTs != null && !rawTs.isBlank()) {
            try {
                return Instant.parse(rawTs.trim()).toString();
            } catch (Exception ignored) {
            }
        }
        return (fallback != null ? fallback : Instant.now()).toString();
    }

    private static String stripControlCharsToSpace(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t') {
                sb.append(' ');
            } else if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    static String enforceMaxUtf8Bytes(String message, int maxBytes) {
        byte[] utf8 = message.getBytes(StandardCharsets.UTF_8);
        if (utf8.length <= maxBytes) {
            return message;
        }
        int budget = Math.max(0, maxBytes - 3);
        int byteCount = 0;
        int endIndex = 0;
        while (endIndex < message.length()) {
            int cp = message.codePointAt(endIndex);
            int charCount = Character.charCount(cp);
            int cpBytes = utf8Length(cp);
            if (byteCount + cpBytes > budget) {
                break;
            }
            byteCount += cpBytes;
            endIndex += charCount;
        }
        return message.substring(0, endIndex) + "...";
    }

    private static int utf8Length(int codePoint) {
        if (codePoint <= 0x7F) return 1;
        if (codePoint <= 0x7FF) return 2;
        if (codePoint <= 0xFFFF) return 3;
        return 4;
    }

    static ConfigSnapshot snapshotFrom(BasicSessionConfig config) {
        if (config == null || !config.syslogTlsEnabled) {
            return ConfigSnapshot.DISABLED;
        }
        String host = config.syslogTlsHost == null ? "" : config.syslogTlsHost.trim();
        if (host.isEmpty() || containsControlOrWhitespace(host) || host.length() > 255) {
            return ConfigSnapshot.DISABLED;
        }
        int port = (config.syslogTlsPort >= 1 && config.syslogTlsPort <= 65535)
                ? config.syslogTlsPort
                : DEFAULT_PORT;
        String caPath = config.syslogTlsTrustedCaCertificatePath == null
                ? ""
                : stripAsciiSpaces(config.syslogTlsTrustedCaCertificatePath);
        int facility = (config.syslogTlsFacility >= 0 && config.syslogTlsFacility <= 23)
                ? config.syslogTlsFacility
                : DEFAULT_FACILITY;
        String appName = sanitizeAppName(config.syslogTlsAppName);
        return new ConfigSnapshot(true, host, port, caPath, facility, appName, config.syslogTlsForwardAuthFailures);
    }

    static String validateCaCertificatePath(String raw) {
        if (raw == null) {
            return "";
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException(
                        "syslogTlsTrustedCaCertificatePath must not contain control characters or NUL bytes");
            }
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (trimmed.length() > 4096) {
            throw new IllegalArgumentException(
                    "syslogTlsTrustedCaCertificatePath exceeds maximum length (4096 characters)");
        }
        if (trimmed.indexOf('"') >= 0) {
            throw new IllegalArgumentException(
                    "syslogTlsTrustedCaCertificatePath must not contain embedded double quotes");
        }
        try {
            Path.of(trimmed);
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException(
                    "syslogTlsTrustedCaCertificatePath is not a valid file path: " + e.getReason(), e);
        }
        return trimmed;
    }

    private static String stripAsciiSpaces(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && s.charAt(start) == ' ') {
            start++;
        }
        while (end > start && s.charAt(end - 1) == ' ') {
            end--;
        }
        return s.substring(start, end);
    }

    static boolean containsControlOrWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static String[] selectAllowedTlsProtocols(String[] supported) {
        List<String> out = new ArrayList<>(2);
        if (supported != null) {
            for (String preferred : new String[]{"TLSv1.3", "TLSv1.2"}) {
                for (String s : supported) {
                    if (preferred.equals(s)) {
                        out.add(preferred);
                        break;
                    }
                }
            }
        }
        return out.toArray(new String[0]);
    }

    private static boolean isIpLiteral(String host) {
        if (host == null || host.isEmpty()) {
            return true;
        }
        if (host.contains(":")) {
            return true; // IPv6 literal
        }
        return host.matches("^([0-9]{1,3}\\.){3}[0-9]{1,3}$");
    }

    private static String resolveLocalHostname() {
        try {
            String host = InetAddress.getLocalHost().getHostName();
            return sanitizeHeaderToken(host, 255, "oscar-node");
        } catch (Exception ignored) {
            return "oscar-node";
        }
    }

    private static String resolveProcId() {
        try {
            return String.valueOf(ProcessHandle.current().pid());
        } catch (Exception ignored) {
            return "-";
        }
    }
}
