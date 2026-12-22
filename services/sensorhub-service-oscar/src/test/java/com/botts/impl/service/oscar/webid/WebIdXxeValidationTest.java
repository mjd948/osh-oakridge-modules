package com.botts.impl.service.oscar.webid;

import com.botts.impl.service.bucket.BucketSecurity;
import com.botts.impl.service.bucket.BucketService;
import com.botts.impl.service.bucket.filesystem.FileSystemBucketStore;
import com.botts.impl.service.bucket.util.InvalidRequestException;
import com.botts.impl.service.bucket.util.RequestContext;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;

import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Verifies WebIdResourceHandler validates N42 XML strictly before persisting any object to disk.
 */
public class WebIdXxeValidationTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void rejectsXxeN42OnDoPutAndDoPostBeforePersistingToBucket() throws Exception {
        FileSystemBucketStore store = new FileSystemBucketStore(tmp.newFolder("webid-buckets").toPath());
        store.createBucket("webid");

        ISecurityManager secMgr = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[] {ISecurityManager.class},
                (proxy, method, args) -> "isAccessControlEnabled".equals(method.getName()) ? false : null);
        ISensorHub stubHub = (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[] {ISensorHub.class},
                (proxy, method, args) -> "getSecurityManager".equals(method.getName()) ? secMgr : null);
        BucketService stubService = new BucketService();
        stubService.setParentHub(stubHub);
        BucketSecurity permissiveSec = new BucketSecurity(stubService, List.of("webid"), false);

        WebIdResourceHandler handler = new WebIdResourceHandler(store, stubHub, null);

        byte[] xxeN42 = ("<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE RadInstrumentData [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>\n"
                + "<RadInstrumentData><Remark>&xxe;</Remark></RadInstrumentData>")
                .getBytes(StandardCharsets.UTF_8);

        HttpServletResponse resp = (HttpServletResponse) Proxy.newProxyInstance(
                HttpServletResponse.class.getClassLoader(),
                new Class<?>[] {HttpServletResponse.class},
                (proxy, method, args) -> null);

        RequestContext putCtx = new RequestContext(createUploadRequest("PUT", "/webid/evil.n42", xxeN42), resp, null) {
            @Override
            public BucketSecurity getSecurityHandler() {
                return permissiveSec;
            }
        };
        InvalidRequestException putErr = assertThrows(InvalidRequestException.class, () -> handler.doPut(putCtx));
        assertEquals(InvalidRequestException.ErrorCode.BAD_REQUEST, putErr.getErrorCode());
        assertFalse("XXE N42 payload on PUT must never be persisted to bucket store",
                store.objectExists("webid", "evil.n42"));

        RequestContext postCtx = new RequestContext(createUploadRequest("POST", "/webid/evil-post.n42", xxeN42), resp, null) {
            @Override
            public BucketSecurity getSecurityHandler() {
                return permissiveSec;
            }
        };
        InvalidRequestException postErr = assertThrows(InvalidRequestException.class, () -> handler.doPost(postCtx));
        assertEquals(InvalidRequestException.ErrorCode.BAD_REQUEST, postErr.getErrorCode());
        assertFalse("XXE N42 payload on POST must never be persisted to bucket store",
                store.objectExists("webid", "evil-post.n42"));
    }

    @Test
    public void rejectsXmlSmuggledAsSpeOrChnWithOctetStreamAndInvalidChnBeforePersisting() throws Exception {
        FileSystemBucketStore store = new FileSystemBucketStore(tmp.newFolder("webid-smuggle").toPath());
        store.createBucket("webid");
        BucketSecurity permissiveSec = createPermissiveSecurity();
        WebIdResourceHandler handler = new WebIdResourceHandler(store, createStubHub(), null);

        byte[] bomSmuggledXxe = ("\uFEFF  <?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE RadInstrumentData [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>\n"
                + "<RadInstrumentData><Remark>&xxe;</Remark></RadInstrumentData>")
                .getBytes(StandardCharsets.UTF_8);

        HttpServletResponse resp = noopResponse();

        // XML-smuggled XXE uploaded as evil.spe and evil.chn with application/octet-stream
        for (String name : List.of("evil.spe", "evil.chn")) {
            RequestContext putCtx = new RequestContext(
                    createUploadRequest("PUT", "/webid/" + name, "application/octet-stream", bomSmuggledXxe),
                    resp, null) {
                @Override public BucketSecurity getSecurityHandler() { return permissiveSec; }
            };
            InvalidRequestException putErr = assertThrows(InvalidRequestException.class, () -> handler.doPut(putCtx));
            assertEquals(InvalidRequestException.ErrorCode.BAD_REQUEST, putErr.getErrorCode());
            assertFalse("Smuggled XXE " + name + " on PUT must never be persisted",
                    store.objectExists("webid", name));

            RequestContext postCtx = new RequestContext(
                    createUploadRequest("POST", "/webid/post-" + name, "application/octet-stream", bomSmuggledXxe),
                    resp, null) {
                @Override public BucketSecurity getSecurityHandler() { return permissiveSec; }
            };
            InvalidRequestException postErr = assertThrows(InvalidRequestException.class, () -> handler.doPost(postCtx));
            assertEquals(InvalidRequestException.ErrorCode.BAD_REQUEST, postErr.getErrorCode());
            assertFalse("Smuggled XXE post-" + name + " on POST must never be persisted",
                    store.objectExists("webid", "post-" + name));
        }

        // Truncated/malformed binary .chn rejected before persisting
        byte[] badChn = new byte[16];
        RequestContext badChnCtx = new RequestContext(
                createUploadRequest("PUT", "/webid/truncated.chn", "application/octet-stream", badChn),
                resp, null) {
            @Override public BucketSecurity getSecurityHandler() { return permissiveSec; }
        };
        InvalidRequestException chnErr = assertThrows(InvalidRequestException.class, () -> handler.doPut(badChnCtx));
        assertEquals(InvalidRequestException.ErrorCode.BAD_REQUEST, chnErr.getErrorCode());
        assertFalse(store.objectExists("webid", "truncated.chn"));
    }

    @Test
    public void preventsPartialPersistWhenExtraAttachmentFailsPolicyOrContentValidation() throws Exception {
        FileSystemBucketStore store = new FileSystemBucketStore(tmp.newFolder("webid-atomic").toPath());
        store.createBucket("webid");
        BucketSecurity permissiveSec = createPermissiveSecurity();
        WebIdResourceHandler handler = new WebIdResourceHandler(store, createStubHub(), null);

        byte[] validN42 = "<?xml version=\"1.0\"?><RadInstrumentData/>".getBytes(StandardCharsets.UTF_8);
        byte[] smuggledXxe = "<!DOCTYPE RadInstrumentData [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><RadInstrumentData/>"
                .getBytes(StandardCharsets.UTF_8);

        // Case 1: Valid foreground + blocked executable extraAttachment (.sh) -> ZERO files persisted
        String boundary = "----OscarBoundary123";
        byte[] blockedExtraBody = buildMultipartBody(boundary, List.of(
                new Part("foreground", "good-fg.n42", "application/xml", validN42),
                new Part("attachment", "dropper.sh", "application/octet-stream", "#!/bin/sh\necho hi".getBytes(StandardCharsets.UTF_8))
        ));
        RequestContext ctx1 = new RequestContext(
                createUploadRequest("POST", "/webid", "multipart/form-data; boundary=" + boundary, blockedExtraBody),
                noopResponse(), null) {
            @Override public BucketSecurity getSecurityHandler() { return permissiveSec; }
        };
        InvalidRequestException err1 = assertThrows(InvalidRequestException.class, () -> handler.doPost(ctx1));
        assertEquals(InvalidRequestException.ErrorCode.BAD_REQUEST, err1.getErrorCode());
        assertFalse("Valid foreground must NOT be partially persisted when extraAttachment fails UploadPolicy",
                store.objectExists("webid", "good-fg.n42"));
        assertFalse(store.objectExists("webid", "dropper.sh"));

        // Case 2: Valid foreground + smuggled XXE extraAttachment (.spe) -> ZERO files persisted
        byte[] xxeExtraBody = buildMultipartBody(boundary, List.of(
                new Part("foreground", "good-fg-2.n42", "application/xml", validN42),
                new Part("attachment", "smuggled.spe", "application/octet-stream", smuggledXxe)
        ));
        RequestContext ctx2 = new RequestContext(
                createUploadRequest("POST", "/webid", "multipart/form-data; boundary=" + boundary, xxeExtraBody),
                noopResponse(), null) {
            @Override public BucketSecurity getSecurityHandler() { return permissiveSec; }
        };
        InvalidRequestException err2 = assertThrows(InvalidRequestException.class, () -> handler.doPost(ctx2));
        assertEquals(InvalidRequestException.ErrorCode.BAD_REQUEST, err2.getErrorCode());
        assertFalse("Valid foreground must NOT be partially persisted when extraAttachment fails XML-smuggling check",
                store.objectExists("webid", "good-fg-2.n42"));
        assertFalse(store.objectExists("webid", "smuggled.spe"));
    }

    private record Part(String fieldName, String fileName, String contentType, byte[] data) {}

    private static byte[] buildMultipartBody(String boundary, List<Part> parts) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        for (Part p : parts) {
            bos.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
            bos.write(("Content-Disposition: form-data; name=\"" + p.fieldName()
                    + "\"; filename=\"" + p.fileName() + "\"\r\n").getBytes(StandardCharsets.UTF_8));
            bos.write(("Content-Type: " + p.contentType() + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            bos.write(p.data());
            bos.write("\r\n".getBytes(StandardCharsets.UTF_8));
        }
        bos.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return bos.toByteArray();
    }

    private static ISensorHub createStubHub() {
        ISecurityManager secMgr = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[] {ISecurityManager.class},
                (proxy, method, args) -> "isAccessControlEnabled".equals(method.getName()) ? false : null);
        return (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[] {ISensorHub.class},
                (proxy, method, args) -> "getSecurityManager".equals(method.getName()) ? secMgr : null);
    }

    private static BucketSecurity createPermissiveSecurity() {
        BucketService stubService = new BucketService();
        stubService.setParentHub(createStubHub());
        return new BucketSecurity(stubService, List.of("webid"), false);
    }

    private static HttpServletResponse noopResponse() {
        return (HttpServletResponse) Proxy.newProxyInstance(
                HttpServletResponse.class.getClassLoader(),
                new Class<?>[] {HttpServletResponse.class},
                (proxy, method, args) -> null);
    }

    private static HttpServletRequest createUploadRequest(String method, String pathInfo, byte[] body) {
        return createUploadRequest(method, pathInfo, "application/xml", body);
    }

    private static HttpServletRequest createUploadRequest(String method, String pathInfo, String contentType, byte[] body) {
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "getMethod" -> method;
                    case "getPathInfo" -> pathInfo;
                    case "getContentType" -> contentType;
                    case "getContentLength" -> body.length;
                    case "getContentLengthLong" -> (long) body.length;
                    case "getCharacterEncoding" -> "UTF-8";
                    case "getHeaderNames" -> Collections.enumeration(Map.of("Content-Type", contentType).keySet());
                    case "getHeader" -> "Content-Type".equalsIgnoreCase(String.valueOf(args[0])) ? contentType : null;
                    case "getParameter" -> null;
                    case "getInputStream" -> {
                        ByteArrayInputStream bais = new ByteArrayInputStream(body);
                        yield new ServletInputStream() {
                            @Override public boolean isFinished() { return bais.available() == 0; }
                            @Override public boolean isReady() { return true; }
                            @Override public void setReadListener(ReadListener readListener) {}
                            @Override public int read() { return bais.read(); }
                        };
                    }
                    default -> null;
                });
    }
}
