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

    private static HttpServletRequest createUploadRequest(String method, String pathInfo, byte[] body) {
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "getMethod" -> method;
                    case "getPathInfo" -> pathInfo;
                    case "getContentType" -> "application/xml";
                    case "getContentLengthLong" -> (long) body.length;
                    case "getHeaderNames" -> Collections.enumeration(Map.of("Content-Type", "application/xml").keySet());
                    case "getHeader" -> "Content-Type".equalsIgnoreCase(String.valueOf(args[0])) ? "application/xml" : null;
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
