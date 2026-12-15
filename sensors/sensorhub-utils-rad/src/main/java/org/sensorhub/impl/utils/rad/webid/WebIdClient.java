package org.sensorhub.impl.utils.rad.webid;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.sensorhub.impl.utils.rad.model.WebIdAnalysis;
import org.sensorhub.impl.utils.rad.security.DynamicTrustManagerRegistry;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

public class WebIdClient {

    private static final Duration INFO_REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration ANALYSIS_REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final Set<String> BLOCKED_METADATA_HOSTS = Set.of(
            "metadata.google.internal",
            "metadata.goog",
            "instance-data"
    );

    private volatile HttpClient httpClient;
    private volatile long sslGeneration = -1L;
    private final String apiRoot;

    public WebIdClient(String apiRoot) {
        this.apiRoot = validateAndNormalizeApiRoot(apiRoot);
        this.httpClient = buildHttpClient();
        this.sslGeneration = DynamicTrustManagerRegistry.getGeneration();
    }

    static String validateAndNormalizeApiRoot(String rawApiRoot) {
        if (rawApiRoot == null || rawApiRoot.isBlank()) {
            throw new IllegalArgumentException("WebID API root URL is required");
        }
        URI uri;
        try {
            uri = URI.create(rawApiRoot.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid WebID API root URL: " + rawApiRoot, e);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("WebID API root URL must use http or https scheme");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("WebID API root URL must include a valid host");
        }
        String normHost = host.trim().toLowerCase(Locale.ROOT);
        if (normHost.endsWith(".")) {
            normHost = normHost.substring(0, normHost.length() - 1);
        }
        if (BLOCKED_METADATA_HOSTS.contains(normHost) || normHost.endsWith(".metadata.google.internal")) {
            throw new IllegalArgumentException("WebID API root URL cannot target cloud metadata endpoints");
        }
        if (isLinkLocalLiteral(normHost)) {
            throw new IllegalArgumentException("WebID API root URL cannot target link-local addresses");
        }
        String normalized = rawApiRoot.trim();
        return normalized.endsWith("/") ? normalized : normalized + "/";
    }

    private static boolean isLinkLocalLiteral(String host) {
        String unwrapped = host.startsWith("[") && host.endsWith("]")
                ? host.substring(1, host.length() - 1)
                : host;
        if (unwrapped.startsWith("169.254.") || unwrapped.startsWith("fe80:")) {
            return true;
        }
        if (unwrapped.matches("^[0-9.]+$") || unwrapped.contains(":")) {
            try {
                InetAddress addr = InetAddress.getByName(unwrapped);
                return addr.isLinkLocalAddress();
            } catch (UnknownHostException ignored) {
                return false;
            }
        }
        return false;
    }

    private static void verifyResolvedHostNotLinkLocal(String rawUri) throws IOException {
        URI uri = URI.create(rawUri);
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("WebID request URI missing host");
        }
        try {
            for (InetAddress addr : InetAddress.getAllByName(host)) {
                if (addr.isLinkLocalAddress()) {
                    throw new IOException("Refusing WebID request to link-local address: " + host);
                }
            }
        } catch (UnknownHostException ignored) {
            // Let HttpClient report standard connection error if DNS is unavailable.
        }
    }

    private static String readBoundedUtf8(InputStream body, int maxBytes) throws IOException {
        if (body == null) {
            return "";
        }
        try (InputStream in = body) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("WebID response exceeded maximum allowed size (" + maxBytes + " bytes)");
                }
                out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    private HttpClient client() {
        long gen = DynamicTrustManagerRegistry.getGeneration();
        if (httpClient == null || gen != sslGeneration) {
            synchronized (this) {
                if (httpClient == null || gen != sslGeneration) {
                    httpClient = buildHttpClient();
                    sslGeneration = gen;
                }
            }
        }
        return httpClient;
    }

    private static HttpClient buildHttpClient() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .sslContext(DynamicTrustManagerRegistry.getActiveSslContext())
                .build();
    }

    public boolean isReachable() {
        try {
            getPossibleDRFs();
        } catch (Exception ignored) {
            return false;
        }
        return true;
    }

    public Set<String> getPossibleDRFs() throws IOException, InterruptedException {
        String infoUrl = apiRoot + "info";
        verifyResolvedHostNotLinkLocal(infoUrl);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(infoUrl))
                .timeout(INFO_REQUEST_TIMEOUT)
                .GET()
                .build();

        HttpResponse<InputStream> response = client().send(request, HttpResponse.BodyHandlers.ofInputStream());
        String responseBody = readBoundedUtf8(response.body(), MAX_RESPONSE_BYTES);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("WebID /info returned HTTP " + response.statusCode());
        }

        JsonObject json = JsonParser.parseString(responseBody).getAsJsonObject();

        if (!json.has("Options"))
            throw new IllegalStateException("Options not found");

        JsonArray options = json.getAsJsonArray("Options");

        JsonObject drfOption = options.get(0).getAsJsonObject();

        if (drfOption.has("name") && !drfOption.get("name").getAsString().equals("drf"))
            throw new IllegalStateException("DRF list not found");

        if (!drfOption.has("possibleValues"))
            throw new IllegalArgumentException("possibleValues in DRF list not found");

        JsonArray possibleValues = drfOption.getAsJsonArray("possibleValues");

        return new HashSet<>(possibleValues.asList().stream().map(JsonElement::getAsString).toList());
    }

    public org.sensorhub.impl.utils.rad.model.WebIdAnalysis analyze(WebIdRequest webIdRequest) throws IOException, InterruptedException {
        if (webIdRequest == null) {
            throw new IllegalArgumentException("WebIdRequest cannot be null");
        }

        String boundary = UUID.randomUUID().toString();
        byte[] body;
        try {
            body = buildMultipartBody(webIdRequest, boundary);
        } finally {
            closeQuietly(webIdRequest.getForeground());
            closeQuietly(webIdRequest.getBackground());
        }

        StringBuilder uriBuilder = new StringBuilder(apiRoot + "analysis");
        List<String> queryParams = new ArrayList<>();

        if (webIdRequest.getDrf() != null && !webIdRequest.getDrf().isBlank()) {
            queryParams.add("drf=" + java.net.URLEncoder.encode(webIdRequest.getDrf().trim(), StandardCharsets.UTF_8));
        }
        if (webIdRequest.synthesizeBackground()) {
            queryParams.add("synthesizeBackground=true");
        }
        if (!queryParams.isEmpty()) {
            uriBuilder.append("?").append(String.join("&", queryParams));
        }

        String analysisUrl = uriBuilder.toString();
        verifyResolvedHostNotLinkLocal(analysisUrl);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(analysisUrl))
                .timeout(ANALYSIS_REQUEST_TIMEOUT)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();

        HttpResponse<InputStream> response = client().send(request, HttpResponse.BodyHandlers.ofInputStream());
        String responseBody = readBoundedUtf8(response.body(), MAX_RESPONSE_BYTES);

        if (response.statusCode() != 200) {
            throw new WebIdAnalysisException("Analysis request failed with HTTP status " + response.statusCode(),
                    response.statusCode(), responseBody);
        }

        return parseAnalysisResponse(responseBody);
    }

    private void closeQuietly(InputStream stream) {
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
            }
        }
    }

    private byte[] buildMultipartBody(WebIdRequest request, String boundary) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();

        if (request.getBackground() != null) {
            appendFilePart(baos, boundary, "foreground", "foreground.n42", request.getForeground());
            appendFilePart(baos, boundary, "background", "background.n42", request.getBackground());
        } else {
            appendFilePart(baos, boundary, "file", "spectrum.n42", request.getForeground());
        }

        baos.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return baos.toByteArray();
    }

    private void appendFilePart(ByteArrayOutputStream baos, String boundary, String fieldName, String fileName, InputStream inputStream) throws IOException {
        if (inputStream == null) {
            throw new IllegalArgumentException("InputStream for " + fieldName + " cannot be null");
        }
        String partHeader = "--" + boundary + "\r\n" +
                "Content-Disposition: form-data; name=\"" + fieldName + "\"; filename=\"" + fileName + "\"\r\n" +
                "Content-Type: application/xml\r\n\r\n";
        baos.write(partHeader.getBytes(StandardCharsets.UTF_8));
        baos.write(inputStream.readAllBytes());
        baos.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private org.sensorhub.impl.utils.rad.model.WebIdAnalysis parseAnalysisResponse(String responseBody) {
        JsonObject json = JsonParser.parseString(responseBody).getAsJsonObject();

        List<org.sensorhub.impl.utils.rad.model.IsotopeAnalysis> isotopes = new ArrayList<>();
        if (json.has("isotopes") && json.get("isotopes").isJsonArray()) {
            JsonArray isotopesArray = json.getAsJsonArray("isotopes");
            for (JsonElement element : isotopesArray) {
                JsonObject isotopeObj = element.getAsJsonObject();
                org.sensorhub.impl.utils.rad.model.IsotopeAnalysis isotope = new org.sensorhub.impl.utils.rad.model.IsotopeAnalysis.Builder()
                        .name(getStringOrNull(isotopeObj, "name"))
                        .type(getStringOrNull(isotopeObj, "type"))
                        .confidence(getFloatOrZero(isotopeObj, "confidence"))
                        .confidenceStr(getStringOrNull(isotopeObj, "confidenceStr"))
                        .countRate(getFloatOrZero(isotopeObj, "countRate"))
                        .build();
                isotopes.add(isotope);
            }
        }

        List<String> warnings = new ArrayList<>();
        if (json.has("analysisWarnings") && json.get("analysisWarnings").isJsonArray()) {
            JsonArray warningsArray = json.getAsJsonArray("analysisWarnings");
            for (JsonElement element : warningsArray) {
                warnings.add(element.getAsString());
            }
        }

        String errorMessage = getStringOrNull(json, "errorMessage");
        if (errorMessage == null) {
            errorMessage = getStringOrNull(json, "error");
        }

        WebIdAnalysis result = new org.sensorhub.impl.utils.rad.model.WebIdAnalysis.Builder()
                .isotopes(isotopes)
                .estimatedDose(getDoubleOrZero(json, "estimatedDose"))
                .chi2(getDoubleOrZero(json, "chi2"))
                .analysisError(getIntOrZero(json, "analysisError"))
                .errorMessage(errorMessage)
                .analysisWarnings(warnings)
                .drf(getStringOrNull(json, "drf"))
                .isotopeString(getStringOrNull(json, "isotopeString"))
                .build();

        result.setRawJson(responseBody);

        return result;
    }

    private String getStringOrNull(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : null;
    }

    private float getFloatOrZero(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsFloat() : 0f;
    }

    private double getDoubleOrZero(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsDouble() : 0d;
    }

    private int getIntOrZero(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsInt() : 0;
    }
}
