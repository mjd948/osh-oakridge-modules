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

package com.botts.impl.service.bucket.handler;

import com.botts.api.service.bucket.IBucketStore;
import com.botts.impl.service.bucket.BucketSecurity;
import com.botts.impl.service.bucket.BucketService;
import com.botts.impl.service.bucket.BucketServiceConfig;
import com.botts.impl.service.bucket.util.RequestContext;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.security.IPermission;
import org.sensorhub.api.service.IHttpServer;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.service.HttpServer;
import org.sensorhub.impl.service.HttpServerConfig;

import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Verifies {@link DefaultObjectHandler#doGet(RequestContext)} sets exact {@code Content-Length}
 * headers before streaming bytes so browser preview abort short-circuits on headers without
 * downloading multi-megabyte report payloads.
 */
public class DefaultObjectHandlerTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    private ISensorHub hub;

    @After
    public void tearDown() {
        if (hub != null) {
            hub.stop();
            hub = null;
        }
    }

    @Test
    public void doGetSetsExactContentLengthHeaderOverHttp() throws Exception {
        hub = new SensorHub();
        hub.start();
        ModuleRegistry registry = hub.getModuleRegistry();

        HttpServerConfig httpCfg = new HttpServerConfig();
        httpCfg.id = UUID.randomUUID().toString();
        httpCfg.autoStart = true;
        httpCfg.httpPort = freePort();
        IHttpServer<?> httpServer = (HttpServer) registry.loadModule(httpCfg);
        assertTrue(httpServer.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        Path bucketRoot = Files.createDirectories(tempFolder.newFolder("buckets").toPath());
        BucketServiceConfig bCfg = new BucketServiceConfig();
        bCfg.id = UUID.randomUUID().toString();
        bCfg.autoStart = true;
        bCfg.fileStoreRootDir = bucketRoot.toAbsolutePath().toString();
        bCfg.initialBuckets = List.of("reports");
        bCfg.security.requireAuth = false;
        bCfg.security.enableAccessControl = false;
        BucketService bucketService = (BucketService) registry.loadModule(bCfg);
        assertTrue(bucketService.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        byte[] csvBytes = ("Lane,Record,Code\r\nLane1,1,9999\r\n" + "Lane1,2,4\r\n".repeat(128))
                .getBytes(StandardCharsets.UTF_8);
        bucketService.getBucketStore().putObject(
                "reports",
                "sample-report.csv",
                new ByteArrayInputStream(csvBytes),
                Collections.singletonMap("Content-Type", "text/csv")
        );

        String endpoint = httpServer.getPublicEndpointUrl(bCfg.endPoint);
        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<byte[]> resp = client.send(
                HttpRequest.newBuilder()
                        .uri(URI.create(endpoint + "/reports/sample-report.csv"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray()
        );

        assertEquals(200, resp.statusCode());
        assertEquals("nosniff", resp.headers().firstValue("X-Content-Type-Options").orElse(""));
        assertEquals(
                "GET must include exact Content-Length header matching object size",
                String.valueOf(csvBytes.length),
                resp.headers().firstValue("Content-Length").orElse("")
        );
        assertArrayEquals(csvBytes, resp.body());
    }

    @Test
    public void doGetSetsContentLengthBeforeStreamingAndSkipsNegativeSizes() throws Exception {
        hub = new SensorHub();
        hub.start();
        ModuleRegistry registry = hub.getModuleRegistry();

        HttpServerConfig httpCfg = new HttpServerConfig();
        httpCfg.id = UUID.randomUUID().toString();
        httpCfg.autoStart = true;
        httpCfg.httpPort = freePort();
        IHttpServer<?> httpServer = (HttpServer) registry.loadModule(httpCfg);
        assertTrue(httpServer.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        Path bucketRoot = Files.createDirectories(tempFolder.newFolder("unit-buckets").toPath());
        BucketServiceConfig bCfg = new BucketServiceConfig();
        bCfg.id = UUID.randomUUID().toString();
        bCfg.autoStart = true;
        bCfg.fileStoreRootDir = bucketRoot.toAbsolutePath().toString();
        bCfg.initialBuckets = List.of("reports");
        bCfg.security.requireAuth = false;
        bCfg.security.enableAccessControl = false;
        BucketService bucketService = (BucketService) registry.loadModule(bCfg);
        assertTrue(bucketService.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        BucketSecurity noopSec = new BucketSecurity(bucketService, List.of("reports"), false) {
            @Override
            public void checkPermission(IPermission perm) {
                // Allowed for unit test
            }
        };

        byte[] payload = "col1,col2\r\n1,2\r\n".getBytes(StandardCharsets.UTF_8);
        AtomicLong reportedSize = new AtomicLong(payload.length);

        IBucketStore stubStore = (IBucketStore) Proxy.newProxyInstance(
                IBucketStore.class.getClassLoader(),
                new Class<?>[]{IBucketStore.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "objectExists" -> Boolean.TRUE;
                    case "getObjectMimeType" -> "text/csv";
                    case "getObjectSize" -> reportedSize.get();
                    case "getObject" -> new ByteArrayInputStream(payload);
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );

        DefaultObjectHandler handler = new DefaultObjectHandler(stubStore);

        // 1. Positive size sets Content-Length BEFORE getOutputStream() is invoked
        List<String> callOrder = new ArrayList<>();
        AtomicLong capturedContentLength = new AtomicLong(-99L);
        ByteArrayOutputStream written = new ByteArrayOutputStream();
        RequestContext ctx = buildStubContext("/reports/test.csv", noopSec, callOrder, capturedContentLength, written);

        handler.doGet(ctx);

        assertEquals(payload.length, capturedContentLength.get());
        assertArrayEquals(payload, written.toByteArray());
        int clIdx = callOrder.indexOf("setContentLengthLong");
        int outIdx = callOrder.indexOf("getOutputStream");
        assertTrue("setContentLengthLong must be invoked before getOutputStream", clIdx >= 0 && outIdx > clIdx);

        // 2. Unknown negative size (-1) does not call setContentLengthLong
        reportedSize.set(-1L);
        callOrder.clear();
        capturedContentLength.set(-99L);
        written.reset();
        RequestContext unknownSizeCtx = buildStubContext("/reports/test.csv", noopSec, callOrder, capturedContentLength, written);

        handler.doGet(unknownSizeCtx);

        assertEquals(-99L, capturedContentLength.get());
        assertTrue("Negative object size must not call setContentLengthLong",
                !callOrder.contains("setContentLengthLong"));
        assertArrayEquals(payload, written.toByteArray());
    }

    private static RequestContext buildStubContext(
            String pathInfo,
            BucketSecurity security,
            List<String> callOrder,
            AtomicLong capturedContentLength,
            ByteArrayOutputStream written
    ) throws IOException {
        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHeaderNames" -> Collections.emptyEnumeration();
                    case "getPathInfo" -> pathInfo;
                    case "getParameter" -> null;
                    default -> null;
                }
        );

        ServletOutputStream servletOut = new ServletOutputStream() {
            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener writeListener) {
            }

            @Override
            public void write(int b) {
                written.write(b);
            }

            @Override
            public void write(byte[] b, int off, int len) {
                written.write(b, off, len);
            }
        };

        HttpServletResponse resp = (HttpServletResponse) Proxy.newProxyInstance(
                HttpServletResponse.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setContentLengthLong" -> {
                        callOrder.add("setContentLengthLong");
                        capturedContentLength.set((Long) args[0]);
                        yield null;
                    }
                    case "getOutputStream" -> {
                        callOrder.add("getOutputStream");
                        yield servletOut;
                    }
                    default -> null;
                }
        );

        return new RequestContext(req, resp, null) {
            @Override
            public BucketSecurity getSecurityHandler() {
                return security;
            }
        };
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
