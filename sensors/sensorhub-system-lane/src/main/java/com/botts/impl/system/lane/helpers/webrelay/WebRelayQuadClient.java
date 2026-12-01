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

package com.botts.impl.system.lane.helpers.webrelay;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HTTP/1.1 XML client for ControlByWeb 4-relay modules ({@code WebRelay-Quad}
 * {@code X-WR-4R3-E} / {@code X-WR-4R3-I} serving {@code /stateFull.xml} and
 * {@code X-400} series modules serving {@code /state.xml}).
 *
 * <p>Uses strict {@code HTTP/1.1} without {@code h2c} upgrade headers so embedded
 * microcontroller TCP stacks respond reliably, and parses {@code <relay1state>}
 * through {@code <relay4state>} directly without XML external entity resolution.</p>
 */
public final class WebRelayQuadClient {

    public static final String PATH_STATE_FULL_XML = "/stateFull.xml";
    public static final String PATH_STATE_XML = "/state.xml";
    private static final List<String> CANDIDATE_PATHS = List.of(PATH_STATE_FULL_XML, PATH_STATE_XML);

    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofMillis(2500);
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofMillis(3500);

    private static final Pattern SAFE_HOST_PATTERN = Pattern.compile(
            "^[A-Za-z0-9._:-]{1,253}$"
    );
    private static final Pattern IPV6_LITERAL_PATTERN = Pattern.compile(
            "^[0-9A-Fa-f:.]{2,64}$"
    );
    private static final Pattern OBFUSCATED_NUMERIC_HOST_PATTERN = Pattern.compile(
            "^(?:0[xX][0-9A-Fa-f]+|[0-9]+)$"
    );
    private static final Pattern OCTAL_OR_HEX_IPV4_LABEL_PATTERN = Pattern.compile(
            "^(?:0[xX][0-9A-Fa-f]+|0[0-7]+)$"
    );
    private static final Set<String> ALWAYS_BLOCKED_HOSTNAMES = Set.of(
            "metadata.google.internal",
            "metadata.goog",
            "metadata.azure.internal",
            "instance-data",
            "instance-data.ec2.internal"
    );
    private static final Set<String> LOOPBACK_HOSTNAMES = Set.of(
            "localhost",
            "localhost.localdomain",
            "ip6-localhost",
            "ip6-loopback"
    );
    private static final Pattern RELAY_TAG_PATTERN_1 = Pattern.compile("<relay1state>\\s*([01])\\s*</relay1state>", Pattern.CASE_INSENSITIVE);
    private static final Pattern RELAY_TAG_PATTERN_2 = Pattern.compile("<relay2state>\\s*([01])\\s*</relay2state>", Pattern.CASE_INSENSITIVE);
    private static final Pattern RELAY_TAG_PATTERN_3 = Pattern.compile("<relay3state>\\s*([01])\\s*</relay3state>", Pattern.CASE_INSENSITIVE);
    private static final Pattern RELAY_TAG_PATTERN_4 = Pattern.compile("<relay4state>\\s*([01])\\s*</relay4state>", Pattern.CASE_INSENSITIVE);

    public record EndpointSpec(
            String host,
            int port,
            String username,
            String password
    ) {
        public EndpointSpec {
            host = sanitizeHost(host);
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("WebRelay HTTP port must be between 1 and 65535: " + port);
            }
            username = username != null ? username.trim() : "";
            password = password != null ? password : "";
        }

        public String cacheKey() {
            return host.toLowerCase(Locale.ROOT) + ":" + port;
        }

        public String baseUrl() {
            String hostPart = (host.contains(":") && !host.startsWith("[")) ? "[" + host + "]" : host;
            return port == 80 ? "http://" + hostPart : "http://" + hostPart + ":" + port;
        }
    }

    public record RelayStateSnapshot(
            boolean online,
            int relay1,
            int relay2,
            int relay3,
            int relay4,
            long latencyMs,
            String endpointPath,
            Instant sampledAt,
            String error
    ) {
        public static RelayStateSnapshot offline(String error, long latencyMs) {
            return new RelayStateSnapshot(false, 0, 0, 0, 0, latencyMs, "", Instant.now(),
                    error != null ? error : "Unreachable");
        }

        public boolean isArmedIntercept() {
            return online && relay1 == 1 && relay2 == 1;
        }

        public boolean isPassThrough() {
            return online && relay1 == 0 && relay2 == 0 && relay3 == 0 && relay4 == 0;
        }

        public boolean isGammaIndicatorActive() {
            return online && relay3 == 1;
        }

        public boolean isNeutronIndicatorActive() {
            return online && relay4 == 1;
        }
    }

    private final HttpClient httpClient;
    private final Duration requestTimeout;
    private final boolean allowLoopback;
    private final Map<String, String> preferredPathByEndpoint = new ConcurrentHashMap<>();

    public WebRelayQuadClient() {
        this(DEFAULT_CONNECT_TIMEOUT, DEFAULT_REQUEST_TIMEOUT, isLoopbackAllowedByEnvironment());
    }

    public WebRelayQuadClient(Duration connectTimeout, Duration requestTimeout) {
        this(connectTimeout, requestTimeout, isLoopbackAllowedByEnvironment());
    }

    public WebRelayQuadClient(Duration connectTimeout, Duration requestTimeout, boolean allowLoopback) {
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
        this.allowLoopback = allowLoopback;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Objects.requireNonNull(connectTimeout, "connectTimeout"))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * Loopback targets ({@code 127.0.0.0/8}, {@code ::1}, {@code localhost}) are blocked in
     * production to prevent SSRF against co-located host services (e.g. SensorHub Admin,
     * PostgreSQL, MediaMTX, or cloud metadata endpoints). The isolated Training Sandbox
     * micro-emulator opts in explicitly via {@code OSCAR_SANDBOX_MODE=true}.
     */
    public static boolean isLoopbackAllowedByEnvironment() {
        return "true".equalsIgnoreCase(System.getenv("OSCAR_SANDBOX_MODE"))
                || "true".equalsIgnoreCase(System.getProperty("oscar.sandbox.mode"));
    }

    public boolean isLoopbackAllowed() {
        return allowLoopback;
    }

    public static String sanitizeHost(String rawHost) {
        if (rawHost == null || rawHost.isBlank()) {
            throw new IllegalArgumentException("WebRelay host address or IPv4 is required.");
        }
        String trimmed = rawHost.trim();
        int schemeIdx = trimmed.indexOf("://");
        if (schemeIdx >= 0) {
            String scheme = trimmed.substring(0, schemeIdx).toLowerCase(Locale.ROOT);
            if ("http".equals(scheme)) {
                trimmed = trimmed.substring(schemeIdx + 3);
            } else if ("https".equals(scheme)) {
                throw new IllegalArgumentException("ControlByWeb WebRelay-Quad uses plain HTTP on the sensor VLAN; omit https://.");
            } else {
                throw new IllegalArgumentException("Unsupported WebRelay URI scheme '" + scheme + "'; only plain HTTP is permitted.");
            }
        }
        int slashIdx = trimmed.indexOf('/');
        if (slashIdx >= 0) {
            trimmed = trimmed.substring(0, slashIdx);
        }
        // Unwrap bracketed IPv6 literals such as [::1] or [fe80::1]
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() > 2) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        if (trimmed.isEmpty() || !SAFE_HOST_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid WebRelay host or IP address: " + rawHost);
        }
        if (trimmed.contains(":")) {
            // Only IPv6 literals (with at least two colons and hex/colon/dot characters) may contain ':'
            long colonCount = trimmed.chars().filter(c -> c == ':').count();
            if (colonCount < 2 || !IPV6_LITERAL_PATTERN.matcher(trimmed).matches()) {
                throw new IllegalArgumentException("Invalid WebRelay host or IP address (specify port separately): " + rawHost);
            }
        }
        if (OBFUSCATED_NUMERIC_HOST_PATTERN.matcher(trimmed).matches() || hasObfuscatedIpv4Octets(trimmed)) {
            throw new IllegalArgumentException("Obfuscated numeric/octal/hex WebRelay IP notation is not permitted: " + rawHost);
        }
        String lower = stripTrailingDots(trimmed.toLowerCase(Locale.ROOT));
        if (ALWAYS_BLOCKED_HOSTNAMES.contains(lower) || lower.endsWith(".metadata.google.internal")) {
            throw new IllegalArgumentException("WebRelay host is blocked by SSRF policy: " + rawHost);
        }
        return trimmed;
    }

    /**
     * Validates a candidate WebRelay host against the client's SSRF policy (blocking
     * non-HTTP schemes, link-local / cloud metadata addresses, unspecified {@code 0.0.0.0/8}
     * and {@code ::}, multicast, and — unless sandbox loopback mode is enabled — loopback
     * targets including DNS names that resolve to blocked ranges).
     */
    public String validateHost(String rawHost) {
        return validateHost(rawHost, this.allowLoopback, false);
    }

    public static String validateHost(String rawHost, boolean allowLoopback) {
        return validateHost(rawHost, allowLoopback, false);
    }

    private static String validateHost(String rawHost, boolean allowLoopback, boolean requireDnsResolution) {
        String host = sanitizeHost(rawHost);
        String lower = stripTrailingDots(host.toLowerCase(Locale.ROOT));
        if (!allowLoopback && (LOOPBACK_HOSTNAMES.contains(lower) || lower.endsWith(".localhost"))) {
            throw new IllegalArgumentException(
                    "WebRelay loopback host is blocked by SSRF policy outside Training Sandbox mode: " + host);
        }
        try {
            InetAddress[] resolved = InetAddress.getAllByName(host);
            if (resolved == null || resolved.length == 0) {
                if (requireDnsResolution) {
                    throw new IllegalArgumentException("WebRelay host could not be resolved: " + host);
                }
                return host;
            }
            for (InetAddress addr : resolved) {
                validateResolvedAddress(host, addr, allowLoopback);
            }
        } catch (UnknownHostException uhe) {
            if (requireDnsResolution) {
                throw new IllegalArgumentException("WebRelay host could not be resolved: " + host, uhe);
            }
        }
        return host;
    }

    private static void validateResolvedAddress(String rawHost, InetAddress addr, boolean allowLoopback) {
        if (addr == null) {
            throw new IllegalArgumentException("WebRelay host resolved to null address: " + rawHost);
        }
        if (addr.isAnyLocalAddress() || addr.isMulticastAddress() || addr.isLinkLocalAddress()) {
            throw new IllegalArgumentException(
                    "WebRelay target address is blocked by SSRF policy (link-local, metadata, multicast, or unspecified): " + rawHost);
        }
        if (!allowLoopback && addr.isLoopbackAddress()) {
            throw new IllegalArgumentException(
                    "WebRelay target address resolves to loopback and is blocked outside Training Sandbox mode: " + rawHost);
        }
        byte[] bytes = addr.getAddress();
        if (addr instanceof Inet4Address && bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            if (b0 == 0) {
                throw new IllegalArgumentException("WebRelay target in 0.0.0.0/8 is blocked by SSRF policy: " + rawHost);
            }
            if (b0 == 169 && b1 == 254) {
                throw new IllegalArgumentException("WebRelay link-local / cloud metadata target 169.254.0.0/16 is blocked by SSRF policy: " + rawHost);
            }
            if (!allowLoopback && b0 == 127) {
                throw new IllegalArgumentException("WebRelay loopback target 127.0.0.0/8 is blocked outside Training Sandbox mode: " + rawHost);
            }
        } else if (addr instanceof Inet6Address && bytes.length == 16) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            // fe80::/10 link-local
            if (b0 == 0xFE && (b1 & 0xC0) == 0x80) {
                throw new IllegalArgumentException("WebRelay IPv6 link-local target is blocked by SSRF policy: " + rawHost);
            }
            // IPv4-mapped IPv6 (::ffff:0:0/96) defensive check
            boolean isV4Mapped = true;
            for (int i = 0; i < 10; i++) {
                if (bytes[i] != 0) {
                    isV4Mapped = false;
                    break;
                }
            }
            if (isV4Mapped && (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF) {
                int v4b0 = bytes[12] & 0xFF;
                int v4b1 = bytes[13] & 0xFF;
                if (v4b0 == 0 || (v4b0 == 169 && v4b1 == 254) || (!allowLoopback && v4b0 == 127)) {
                    throw new IllegalArgumentException("WebRelay IPv4-mapped IPv6 target is blocked by SSRF policy: " + rawHost);
                }
            }
        }
    }

    private static boolean hasObfuscatedIpv4Octets(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length < 2 || parts.length > 4) {
            return false;
        }
        boolean allNumericLike = true;
        boolean anyObfuscated = false;
        for (String p : parts) {
            if (p.isEmpty()) {
                return false;
            }
            if (OCTAL_OR_HEX_IPV4_LABEL_PATTERN.matcher(p).matches()) {
                anyObfuscated = true;
            } else if (!p.chars().allMatch(Character::isDigit)) {
                allNumericLike = false;
                break;
            }
        }
        return allNumericLike && (anyObfuscated || parts.length < 4);
    }

    private static String stripTrailingDots(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '.') {
            end--;
        }
        return s.substring(0, end);
    }

    /**
     * Reads current relay coil states without modifying any relay outputs.
     */
    public RelayStateSnapshot readState(EndpointSpec endpoint) {
        return executeQuery(endpoint, null);
    }

    /**
     * Releases all 4 relays ({@code 0,0,0,0}) so normally-closed contacts pass native
     * RPM hardware alarm outputs straight through to the pillar lights, sounder, and
     * auxiliary dry contacts.
     */
    public RelayStateSnapshot setPassThrough(EndpointSpec endpoint) {
        return executeQuery(endpoint, "relay1State=0&relay2State=0&relay3State=0&relay4State=0");
    }

    /**
     * Energizes intercept relays ({@code Relay 1 = 1, Relay 2 = 1}) and clears active
     * drive relays ({@code Relay 3 = 0, Relay 4 = 0}) so raw controller threshold
     * crossings remain silenced while awaiting OSCAR / EML occupancy evaluation.
     */
    public RelayStateSnapshot setArmedIntercept(EndpointSpec endpoint) {
        return executeQuery(endpoint, "relay1State=1&relay2State=1&relay3State=0&relay4State=0");
    }

    /**
     * Triggers a hardware-timed pulse on Channel 1 ({@code Relay 3}: Gamma Light &amp; Sounder)
     * and/or Channel 2 ({@code Relay 4}: Neutron Light) while keeping {@code Relay 1 = 1}
     * and {@code Relay 2 = 1} energized so drive voltage is isolated from controller outputs.
     */
    public RelayStateSnapshot pulseIndicators(
            EndpointSpec endpoint,
            boolean gammaAndSound,
            boolean neutronLight,
            int pulseSeconds
    ) {
        int clampedSec = Math.max(1, Math.min(300, pulseSeconds));
        StringBuilder qs = new StringBuilder("relay1State=1&relay2State=1");
        if (gammaAndSound) {
            qs.append("&relay3State=2&pulseTime3=").append(clampedSec);
        } else {
            qs.append("&relay3State=0");
        }
        if (neutronLight) {
            qs.append("&relay4State=2&pulseTime4=").append(clampedSec);
        } else {
            qs.append("&relay4State=0");
        }
        return executeQuery(endpoint, qs.toString());
    }

    /**
     * Latches Channel 1 ({@code Relay 3}) and/or Channel 2 ({@code Relay 4}) ON
     * continuously for administrator walk-around testing while keeping {@code Relay 1 = 1}
     * and {@code Relay 2 = 1} energized.
     */
    public RelayStateSnapshot latchIndicators(
            EndpointSpec endpoint,
            boolean gammaAndSoundOn,
            boolean neutronLightOn
    ) {
        String qs = "relay1State=1&relay2State=1"
                + "&relay3State=" + (gammaAndSoundOn ? "1" : "0")
                + "&relay4State=" + (neutronLightOn ? "1" : "0");
        return executeQuery(endpoint, qs);
    }

    private RelayStateSnapshot executeQuery(EndpointSpec endpoint, String queryParamsOrNull) {
        Objects.requireNonNull(endpoint, "endpoint");
        long t0 = System.nanoTime();
        String cacheKey = endpoint.cacheKey();
        String preferred = preferredPathByEndpoint.get(cacheKey);

        List<String> order = preferred != null
                ? (PATH_STATE_FULL_XML.equals(preferred)
                    ? List.of(PATH_STATE_FULL_XML, PATH_STATE_XML)
                    : List.of(PATH_STATE_XML, PATH_STATE_FULL_XML))
                : CANDIDATE_PATHS;

        String lastError = "No XML response from WebRelay";
        for (String path : order) {
            try {
                RelayStateSnapshot snap = sendSingleRequest(endpoint, path, queryParamsOrNull, t0);
                if (snap.online()) {
                    preferredPathByEndpoint.put(cacheKey, path);
                    return snap;
                }
                lastError = snap.error();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                long elapsed = nanosToMillis(System.nanoTime() - t0);
                return RelayStateSnapshot.offline("Interrupted contacting WebRelay", elapsed);
            } catch (IOException | IllegalArgumentException ex) {
                lastError = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                if (ex instanceof java.net.ConnectException
                        || ex instanceof java.net.UnknownHostException
                        || ex instanceof java.net.http.HttpConnectTimeoutException
                        || ex instanceof IllegalArgumentException) {
                    break;
                }
            }
        }
        long elapsed = nanosToMillis(System.nanoTime() - t0);
        return RelayStateSnapshot.offline(lastError, elapsed);
    }

    private RelayStateSnapshot sendSingleRequest(
            EndpointSpec endpoint,
            String path,
            String queryParamsOrNull,
            long startNanos
    ) throws IOException, InterruptedException {
        validateHost(endpoint.host(), this.allowLoopback, true);
        String url = endpoint.baseUrl() + path
                + (queryParamsOrNull != null && !queryParamsOrNull.isEmpty() ? "?" + queryParamsOrNull : "");
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(requestTimeout)
                .header("Accept", "text/xml, application/xml, */*")
                .header("Cache-Control", "no-cache")
                .GET();

        if (!endpoint.password().isEmpty()) {
            String effectiveUser = endpoint.username().isEmpty() ? "admin" : endpoint.username();
            String token = Base64.getEncoder().encodeToString(
                    (effectiveUser + ":" + endpoint.password()).getBytes(StandardCharsets.UTF_8));
            reqBuilder.header("Authorization", "Basic " + token);
        }

        HttpResponse<String> resp = httpClient.send(
                reqBuilder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        long elapsed = nanosToMillis(System.nanoTime() - startNanos);

        int code = resp.statusCode();
        if (code == 401 || code == 403) {
            return RelayStateSnapshot.offline(
                    "WebRelay authentication rejected (HTTP " + code + "); check HTTP Control Username/Password.",
                    elapsed);
        }
        if (code != 200) {
            return RelayStateSnapshot.offline("HTTP " + code + " on " + path, elapsed);
        }

        String body = resp.body();
        return parseXmlSnapshot(body, path, elapsed);
    }

    public static RelayStateSnapshot parseXmlSnapshot(String xmlBody, String endpointPath, long latencyMs) {
        if (xmlBody == null || xmlBody.isBlank()) {
            return RelayStateSnapshot.offline("Empty XML response on " + endpointPath, latencyMs);
        }
        Integer r1 = extractRelayBit(RELAY_TAG_PATTERN_1, xmlBody);
        Integer r2 = extractRelayBit(RELAY_TAG_PATTERN_2, xmlBody);
        Integer r3 = extractRelayBit(RELAY_TAG_PATTERN_3, xmlBody);
        Integer r4 = extractRelayBit(RELAY_TAG_PATTERN_4, xmlBody);
        if (r1 == null || r2 == null || r3 == null || r4 == null) {
            return RelayStateSnapshot.offline(
                    "Unrecognized WebRelay XML payload on " + endpointPath,
                    latencyMs);
        }
        return new RelayStateSnapshot(
                true,
                r1,
                r2,
                r3,
                r4,
                latencyMs,
                endpointPath,
                Instant.now(),
                ""
        );
    }

    private static Integer extractRelayBit(Pattern p, String xml) {
        Matcher m = p.matcher(xml);
        if (!m.find()) {
            return null;
        }
        return "1".equals(m.group(1)) ? 1 : 0;
    }

    private static long nanosToMillis(long nanos) {
        return Math.max(0L, nanos / 1_000_000L);
    }
}
