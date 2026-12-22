package com.botts.impl.service.oscar.webid;

import com.botts.api.service.bucket.IBucketStore;
import com.botts.impl.service.bucket.handler.DefaultObjectHandler;
import com.botts.impl.service.bucket.util.InvalidRequestException;
import com.botts.impl.service.bucket.util.MultipartRequestParser;
import com.botts.impl.service.bucket.util.RequestContext;
import com.botts.impl.service.bucket.util.ServiceErrors;
import com.botts.impl.service.bucket.util.UploadPolicy;
import com.google.gson.JsonArray;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.datastore.DataStoreException;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.cambio.CambioConverter;
import org.sensorhub.impl.utils.rad.model.WebIdAnalysis;
import org.sensorhub.impl.utils.rad.webid.WebIdAnalyzer;
import org.sensorhub.impl.utils.rad.webid.WebIdClient;
import org.sensorhub.impl.utils.rad.webid.WebIdRequestContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public class WebIdResourceHandler extends DefaultObjectHandler {

    private static final Logger logger = LoggerFactory.getLogger(WebIdResourceHandler.class);
    static final int MAX_SPECTROSCOPY_UPLOAD_BYTES = 32 * 1024 * 1024;
    private static final Pattern SPECTROSCOPIC_OBJECT_PATTERN =
            Pattern.compile("(?i).*\\.(n42|spe|spc|chn|pcf|cnf|tka|mca|xml)");

    private final ISensorHub hub;
    private final WebIdClient webIdClient;
    private final WebIdAnalyzer webIdAnalyzer;

    private record ExtraAttachment(String fileName, String contentType, byte[] data) {}

    private record ParsedUpload(
            WebIdRequestContext webIdContext,
            String foregroundContentType,
            String backgroundContentType,
            List<ExtraAttachment> extraAttachments
    ) {}

    public WebIdResourceHandler(IBucketStore bucketStore, ISensorHub hub, WebIdClient webIdClient) {
        super(bucketStore);
        this.hub = hub;
        this.webIdClient = webIdClient;
        this.webIdAnalyzer = new WebIdAnalyzer(webIdClient, hub);
    }

    public WebIdClient getWebIdClient() {
        return webIdClient;
    }

    @Override
    public void doPut(RequestContext ctx) throws IOException, SecurityException {
        var bucketName = ctx.getBucketName();
        var objectKey = ctx.getObjectKey();
        var sec = ctx.getSecurityHandler();
        sec.checkPermission(sec.getBucketPermission(bucketName).put);
        enforceNonAdminWriteRateLimit(ctx, bucketName);

        ParsedUpload parsed = parseUpload(ctx);
        WebIdRequestContext webIdContext = parsed.webIdContext();

        if (webIdContext.getForegroundData() != null) {
            String targetKey = (objectKey != null && !objectKey.isBlank())
                    ? objectKey
                    : webIdContext.getForegroundFileName();
            Map<String, String> metadata = buildObjectMetadata(ctx, targetKey, parsed.foregroundContentType());
            if (targetKey != null && !targetKey.isBlank()) {
                UploadPolicy.validateUpload(targetKey, metadata);
            } else {
                UploadPolicy.validateMetadata(metadata);
            }
            validateUploadedPayload(targetKey, parsed.foregroundContentType(), webIdContext.getForegroundData());
            if (targetKey != null && !targetKey.isBlank()) {
                try {
                    boolean existed = bucketStore.objectExists(bucketName, targetKey);
                    bucketStore.putObject(
                            bucketName,
                            targetKey,
                            new ByteArrayInputStream(webIdContext.getForegroundData()),
                            metadata
                    );
                    ctx.getResponse().setStatus(existed ? HttpServletResponse.SC_OK : HttpServletResponse.SC_CREATED);
                } catch (DataStoreException e) {
                    ServiceErrors.rethrowIfClientError(e);
                    throw new IOException(IBucketStore.FAILED_PUT_OBJECT + bucketName, e);
                }
            } else {
                ctx.getResponse().setStatus(HttpServletResponse.SC_OK);
            }
        } else {
            ctx.getResponse().setStatus(HttpServletResponse.SC_OK);
        }

        if (webIdContext.isWebIdEnabled()) {
            var analysis = webIdAnalyzer.processWebIdRequest(webIdContext);
            if (analysis != null) {
                try {
                    storeAnalysisJson(webIdContext.getBucketName(), analysis);
                } catch (DataStoreException e) {
                    ServiceErrors.rethrowIfClientError(e);
                    throw new IOException(IBucketStore.FAILED_PUT_OBJECT + bucketName, e);
                }
            }
        } else {
            webIdAnalyzer.publishLocalN42Report(webIdContext);
        }
    }

    @Override
    public void doPost(RequestContext ctx) throws IOException, SecurityException {
        var bucketName = ctx.getBucketName();
        var sec = ctx.getSecurityHandler();
        sec.checkPermission(sec.getBucketPermission(bucketName).create);
        enforceNonAdminWriteRateLimit(ctx, bucketName);

        ParsedUpload parsed = parseUpload(ctx);
        WebIdRequestContext webIdContext = parsed.webIdContext();

        // Validate ALL UploadPolicy + content/structural checks upfront BEFORE persisting the first file
        // so partial writes can never occur when any part (foreground, background, or extra attachment) fails.
        Map<String, String> fgMeta = null;
        if (webIdContext.getForegroundData() != null) {
            if (webIdContext.hasForegroundFileName()) {
                String fgKey = webIdContext.getForegroundFileName();
                fgMeta = buildObjectMetadata(ctx, fgKey, parsed.foregroundContentType());
                UploadPolicy.validateUpload(fgKey, fgMeta);
                validateUploadedPayload(fgKey, parsed.foregroundContentType(), webIdContext.getForegroundData());
            } else {
                fgMeta = buildObjectMetadata(ctx, null, parsed.foregroundContentType());
                UploadPolicy.validateMetadata(fgMeta);
                validateUploadedPayload(null, parsed.foregroundContentType(), webIdContext.getForegroundData());
            }
        }

        Map<String, String> bgMeta = null;
        if (webIdContext.getBackgroundData() != null) {
            String bgKey = webIdContext.getBackgroundFileName();
            bgMeta = buildObjectMetadata(ctx, bgKey, parsed.backgroundContentType());
            if (bgKey != null && !bgKey.isBlank()) {
                UploadPolicy.validateUpload(bgKey, bgMeta);
            } else {
                UploadPolicy.validateMetadata(bgMeta);
            }
            validateUploadedPayload(bgKey, parsed.backgroundContentType(), webIdContext.getBackgroundData());
        }

        List<Map<String, String>> extraMetas = new ArrayList<>(parsed.extraAttachments().size());
        for (ExtraAttachment extra : parsed.extraAttachments()) {
            if (extra.data() == null) {
                extraMetas.add(null);
                continue;
            }
            Map<String, String> meta = buildObjectMetadata(ctx, extra.fileName(), extra.contentType());
            if (extra.fileName() != null && !extra.fileName().isBlank()) {
                UploadPolicy.validateUpload(extra.fileName(), meta);
            } else {
                UploadPolicy.validateMetadata(meta);
            }
            validateUploadedPayload(extra.fileName(), extra.contentType(), extra.data());
            extraMetas.add(meta);
        }

        List<String> resourceURIs = new ArrayList<>();

        // Store foreground first so returned [fgURI, bgURI] aligns with AdjudicationDetail upload order
        if (webIdContext.getForegroundData() != null) {
            try {
                if (webIdContext.hasForegroundFileName()) {
                    String fgKey = webIdContext.getForegroundFileName();
                    bucketStore.putObject(
                            bucketName,
                            fgKey,
                            new ByteArrayInputStream(webIdContext.getForegroundData()),
                            fgMeta
                    );
                    resourceURIs.add(bucketStore.getRelativeResourceURI(bucketName, fgKey));
                } else {
                    String newObjectKey = bucketStore.createObject(
                            bucketName,
                            new ByteArrayInputStream(webIdContext.getForegroundData()),
                            fgMeta
                    );
                    if (newObjectKey == null || newObjectKey.isBlank()) {
                        throw new IOException(IBucketStore.FAILED_CREATE_OBJECT + bucketName);
                    }
                    String relUri = bucketStore.getRelativeResourceURI(bucketName, newObjectKey);
                    ctx.getResponse().setHeader("Location", relUri);
                    resourceURIs.add(relUri);
                }
                ctx.getResponse().setStatus(HttpServletResponse.SC_CREATED);
            } catch (Exception e) {
                ServiceErrors.rethrowIfClientError(e);
                throw new IOException("Failed to put foreground data in bucket store", e);
            }
        }

        // Store background second when paired foreground + background files are uploaded
        if (webIdContext.getBackgroundData() != null
                && webIdContext.getBackgroundFileName() != null
                && !webIdContext.getBackgroundFileName().isBlank()) {
            String bgKey = webIdContext.getBackgroundFileName();
            try {
                bucketStore.putObject(
                        bucketName,
                        bgKey,
                        new ByteArrayInputStream(webIdContext.getBackgroundData()),
                        bgMeta
                );
                resourceURIs.add(bucketStore.getRelativeResourceURI(bucketName, bgKey));
                ctx.getResponse().setStatus(HttpServletResponse.SC_CREATED);
            } catch (DataStoreException e) {
                ServiceErrors.rethrowIfClientError(e);
                logger.error("Failed to put background data from {} in bucket store", bgKey, e);
            }
        }

        // Preserve any extra attachments sent in the same multipart request
        for (int i = 0; i < parsed.extraAttachments().size(); i++) {
            ExtraAttachment extra = parsed.extraAttachments().get(i);
            if (extra.data() == null) {
                continue;
            }
            Map<String, String> meta = extraMetas.get(i);
            try {
                if (extra.fileName() != null && !extra.fileName().isBlank()) {
                    bucketStore.putObject(bucketName, extra.fileName(), new ByteArrayInputStream(extra.data()), meta);
                    resourceURIs.add(bucketStore.getRelativeResourceURI(bucketName, extra.fileName()));
                } else {
                    String createdKey = bucketStore.createObject(bucketName, new ByteArrayInputStream(extra.data()), meta);
                    if (createdKey != null && !createdKey.isBlank()) {
                        resourceURIs.add(bucketStore.getRelativeResourceURI(bucketName, createdKey));
                    }
                }
                ctx.getResponse().setStatus(HttpServletResponse.SC_CREATED);
            } catch (DataStoreException e) {
                ServiceErrors.rethrowIfClientError(e);
                throw new IOException(IBucketStore.FAILED_CREATE_OBJECT + bucketName, e);
            }
        }

        if (!resourceURIs.isEmpty()) {
            JsonArray jsonArray = new JsonArray();
            for (var resourceURI : resourceURIs) {
                jsonArray.add(resourceURI);
            }
            ctx.getResponse().getWriter().write(jsonArray.toString());
        }

        if (webIdContext.isWebIdEnabled()) {
            var analysis = webIdAnalyzer.processWebIdRequest(webIdContext);
            if (analysis != null) {
                try {
                    storeAnalysisJson(webIdContext.getBucketName(), analysis);
                } catch (DataStoreException e) {
                    ServiceErrors.rethrowIfClientError(e);
                    throw new IOException(IBucketStore.FAILED_CREATE_OBJECT + bucketName, e);
                }
            }
        } else {
            webIdAnalyzer.publishLocalN42Report(webIdContext);
        }
    }

    private static void validateUploadedPayload(String fileName, String contentType, byte[] data)
            throws InvalidRequestException {
        if (data == null) {
            return;
        }
        if (data.length > MAX_SPECTROSCOPY_UPLOAD_BYTES) {
            throw ServiceErrors.payloadTooLarge(
                    "Spectroscopy upload exceeds maximum allowed size of 32 MiB");
        }
        String lowerName = fileName != null ? fileName.trim().toLowerCase(Locale.ROOT) : "";
        String lowerCt = contentType != null ? contentType.trim().toLowerCase(Locale.ROOT) : "";
        boolean sniffedXml = CambioConverter.looksLikeXml(data);
        boolean declaredXml = lowerName.endsWith(".n42")
                || lowerName.endsWith(".xml")
                || lowerCt.contains("application/xml")
                || lowerCt.contains("text/xml");
        if (sniffedXml || declaredXml) {
            try {
                RADHelper.validateSpectroscopicXml(data);
            } catch (IllegalArgumentException e) {
                throw ServiceErrors.badRequest("Invalid spectroscopic XML payload: " + e.getMessage());
            }
            return;
        }
        if (lowerName.endsWith(".spe")) {
            try {
                WebIdAnalyzer.validateIaeaSpeBytes(data);
            } catch (IllegalArgumentException e) {
                throw ServiceErrors.badRequest("Invalid IAEA SPE spectroscopy payload: " + e.getMessage());
            }
            return;
        }
        if (lowerName.endsWith(".chn")) {
            try {
                CambioConverter.validateOrtecChnBytes(data);
            } catch (IllegalArgumentException e) {
                throw ServiceErrors.badRequest("Invalid ORTEC CHN spectroscopy payload: " + e.getMessage());
            }
        }
    }

    private void storeAnalysisJson(String bucketName, WebIdAnalysis analysis) throws DataStoreException {
        String analysisJson = analysis.toString();
        Map<String, String> jsonMetadata = new HashMap<>();
        jsonMetadata.put("Content-Type", "application/json");
        bucketStore.createObject(bucketName, new ByteArrayInputStream(analysisJson.getBytes(StandardCharsets.UTF_8)), jsonMetadata);
    }

    private static Map<String, String> buildObjectMetadata(RequestContext ctx, String fileName, String contentType) {
        Map<String, String> metadata = new HashMap<>(ctx.getHeaders());
        if (contentType != null && !contentType.isBlank()) {
            metadata.put("Content-Type", contentType);
        }
        if (fileName != null && !fileName.isBlank()) {
            metadata.put("X-Original-Filename", fileName);
        }
        return metadata;
    }

    private ParsedUpload parseUpload(RequestContext ctx) throws IOException {
        var webIdRequestBuilder = WebIdRequestContext.builder();
        boolean isMultipartRequest = ctx.isMultipartRequest();
        String bucketName = ctx.getBucketName();
        String objectKey = ctx.getObjectKey();

        webIdRequestBuilder.bucketName(bucketName)
                .objectKey(objectKey)
                .multipartRequest(isMultipartRequest)
                .occupancyObsId(ctx.getRequest().getParameter("occupancyObsId"))
                .laneUid(ctx.getRequest().getParameter("laneUid"))
                .webIdEnabled(Boolean.parseBoolean(ctx.getRequest().getParameter("webIdEnabled")))
                .drf(ctx.getRequest().getParameter("drf"))
                .directory("")
                .synthesizeBackground(Boolean.parseBoolean(ctx.getRequest().getParameter("synthesizeBackground")));

        long declaredLen = -1L;
        try {
            declaredLen = ctx.getRequest().getContentLengthLong();
        } catch (RuntimeException ignored) {
        }
        if (declaredLen > MAX_SPECTROSCOPY_UPLOAD_BYTES) {
            throw ServiceErrors.payloadTooLarge(
                    "Spectroscopy upload exceeds maximum allowed size of 32 MiB");
        }

        String fgContentType = null;
        String bgContentType = null;
        boolean hasForeground = false;
        boolean hasBackground = false;
        List<ExtraAttachment> extras = new ArrayList<>();

        if (isMultipartRequest) {
            int remainingBytes = MAX_SPECTROSCOPY_UPLOAD_BYTES;
            try (var parseResult = MultipartRequestParser.parse(ctx.getRequest(), MAX_SPECTROSCOPY_UPLOAD_BYTES)) {
                for (var file : parseResult.files()) {
                    String fileName = file.fileName();
                    if ((fileName == null || fileName.isBlank()) && ctx.hasObjectKey() && !hasForeground) {
                        fileName = objectKey;
                    }
                    String fieldName = file.fieldName() != null ? file.fieldName() : "";
                    byte[] bytes;
                    try (var fileStream = file.inputStream()) {
                        bytes = readBoundedUploadBytes(fileStream, remainingBytes);
                    }
                    remainingBytes -= bytes.length;

                    if ("background".equalsIgnoreCase(fieldName) && !hasBackground) {
                        webIdRequestBuilder.backgroundFile(fileName, bytes);
                        bgContentType = file.contentType();
                        hasBackground = true;
                    } else if (!hasForeground && ("foreground".equalsIgnoreCase(fieldName)
                            || "file".equalsIgnoreCase(fieldName)
                            || !"background".equalsIgnoreCase(fieldName))) {
                        webIdRequestBuilder.foregroundFile(fileName, bytes);
                        fgContentType = file.contentType();
                        hasForeground = true;
                    } else {
                        extras.add(new ExtraAttachment(fileName, file.contentType(), bytes));
                    }
                }
            } catch (InvalidRequestException e) {
                throw e;
            } catch (IOException e) {
                logger.error("Unable to parse multipart data", e);
                throw e;
            }
        } else {
            try (var contextInputStream = ctx.getRequest().getInputStream()) {
                String foregroundFileName = ctx.hasObjectKey() ? ctx.getObjectKey() : "";
                byte[] foregroundData = readBoundedUploadBytes(contextInputStream, MAX_SPECTROSCOPY_UPLOAD_BYTES);
                webIdRequestBuilder.foregroundFile(foregroundFileName, foregroundData);
                fgContentType = ctx.getRequest().getContentType();
            } catch (InvalidRequestException e) {
                throw e;
            } catch (IOException e) {
                logger.error("Unable to retrieve request context input stream", e);
                throw e;
            }
        }

        return new ParsedUpload(webIdRequestBuilder.build(), fgContentType, bgContentType, extras);
    }

    public static byte[] readBoundedUploadBytes(InputStream in, int maxBytes) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(Math.max(maxBytes, 0), 8192));
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > maxBytes - total) {
                throw ServiceErrors.payloadTooLarge(
                        "Spectroscopy upload exceeds maximum allowed size of 32 MiB");
            }
            out.write(buf, 0, n);
            total += n;
        }
        return out.toByteArray();
    }

    @Override
    public boolean canHandleRequest(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        String method = request.getMethod();
        if (!"POST".equalsIgnoreCase(method) && !"PUT".equalsIgnoreCase(method)) {
            return false;
        }
        String pathInfo = request.getPathInfo() != null ? request.getPathInfo().toLowerCase(Locale.ROOT) : "";
        if (pathInfo.contains("alarm-read-state") || pathInfo.contains("vehicle-search")) {
            return false;
        }
        if (Boolean.parseBoolean(request.getParameter("webIdEnabled"))) {
            return true;
        }
        String occupancyObsId = request.getParameter("occupancyObsId");
        String laneUid = request.getParameter("laneUid");
        return occupancyObsId != null && !occupancyObsId.isBlank()
                && laneUid != null && !laneUid.isBlank();
    }

    @Override
    public String getObjectPattern() {
        return SPECTROSCOPIC_OBJECT_PATTERN.pattern();
    }
}
