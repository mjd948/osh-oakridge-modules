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

package com.botts.impl.service.bucket;

import com.botts.impl.service.bucket.util.UploadPolicy;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.module.ModuleEvent;
import org.sensorhub.api.service.IHttpServer;
import org.sensorhub.impl.SensorHub;
import org.sensorhub.impl.module.ModuleRegistry;
import org.sensorhub.impl.security.BasicSecurityRealmConfig;
import org.sensorhub.impl.service.HttpServer;
import org.sensorhub.impl.service.HttpServerConfig;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BucketSecurityHardeningTest {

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
    public void h2H4H8EnforcesSandboxHeadersOnActiveFilesPerBucketDeleteAndStrictCors() throws Exception {
        hub = new SensorHub();
        hub.start();
        ModuleRegistry registry = hub.getModuleRegistry();

        BasicSecurityRealmConfig realm = new BasicSecurityRealmConfig();
        realm.id = UUID.randomUUID().toString();
        realm.autoStart = true;

        BasicSecurityRealmConfig.UserConfig admin = new BasicSecurityRealmConfig.UserConfig();
        admin.userID = "admin";
        admin.name = "Admin";
        admin.password = "AdminPass123!";
        admin.roles.add("admin");
        admin.allow.add("*");
        realm.users.add(admin);

        BasicSecurityRealmConfig.UserConfig operator = new BasicSecurityRealmConfig.UserConfig();
        operator.userID = "operator1";
        operator.name = "Operator";
        operator.password = "OpPass123!";
        operator.roles.add("operator");
        operator.allow.add("*");
        operator.deny.add("bucketservice[*]/delete/sitemap");
        operator.deny.add("bucketservice[*]/delete/spreadsheets");
        realm.users.add(operator);

        registry.loadModule(realm).waitForState(ModuleEvent.ModuleState.STARTED, 5_000);

        HttpServerConfig httpCfg = new HttpServerConfig();
        httpCfg.id = UUID.randomUUID().toString();
        httpCfg.autoStart = true;
        httpCfg.httpPort = freePort();
        httpCfg.authMethod = HttpServerConfig.AuthMethod.BASIC;
        httpCfg.enableCORS = true;
        httpCfg.corsAllowedOrigins = List.of("https://trusted-viewer.example.test");
        IHttpServer<?> httpServer = (HttpServer) registry.loadModule(httpCfg);
        assertTrue(httpServer.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        Path bucketRoot = Files.createDirectories(tempFolder.newFolder("buckets").toPath());
        BucketServiceConfig bCfg = new BucketServiceConfig();
        bCfg.id = UUID.randomUUID().toString();
        bCfg.autoStart = true;
        bCfg.fileStoreRootDir = bucketRoot.toAbsolutePath().toString();
        bCfg.initialBuckets = List.of("sitemap", "spreadsheets", "adjudication", "reports", "dailyfiles");
        bCfg.security.requireAuth = true;
        bCfg.security.enableAccessControl = true;
        BucketService bucketService = (BucketService) registry.loadModule(bCfg);
        assertTrue(bucketService.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        String endpoint = httpServer.getPublicEndpointUrl(bCfg.endPoint);
        HttpClient client = HttpClient.newHttpClient();
        String adminAuth = basic("admin", "AdminPass123!");
        String opAuth = basic("operator1", "OpPass123!");

        // --- H-2: Active/scriptable files (.svg, .xml, .n42) get nosniff + sandbox CSP + attachment ---
        HttpResponse<String> putSvg = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/adjudication/diagram.svg"))
                .header("Authorization", adminAuth)
                .header("Content-Type", "image/svg+xml")
                .PUT(HttpRequest.BodyPublishers.ofString("<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(putSvg.statusCode() == 200 || putSvg.statusCode() == 201);

        HttpResponse<String> getSvg = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/adjudication/diagram.svg"))
                .header("Authorization", opAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, getSvg.statusCode());
        assertEquals("nosniff", getSvg.headers().firstValue("X-Content-Type-Options").orElse(""));
        assertEquals(UploadPolicy.SANDBOX_CSP, getSvg.headers().firstValue("Content-Security-Policy").orElse(""));
        assertTrue(getSvg.headers().firstValue("Content-Disposition").orElse("").startsWith("attachment;"));

        HttpResponse<String> putN42 = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/adjudication/spec.n42"))
                .header("Authorization", adminAuth)
                .header("Content-Type", "application/xml")
                .PUT(HttpRequest.BodyPublishers.ofString("<RadInstrumentData/>"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(putN42.statusCode() == 200 || putN42.statusCode() == 201);

        HttpResponse<String> getN42 = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/adjudication/spec.n42"))
                .header("Authorization", opAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, getN42.statusCode());
        assertEquals("nosniff", getN42.headers().firstValue("X-Content-Type-Options").orElse(""));
        assertEquals(UploadPolicy.SANDBOX_CSP, getN42.headers().firstValue("Content-Security-Policy").orElse(""));
        assertTrue(getN42.headers().firstValue("Content-Disposition").orElse("").startsWith("attachment;"));

        // Safe image preview (.png) renders inline with nosniff and WITHOUT attachment or sandbox CSP
        byte[] pngMagic = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        HttpResponse<String> putPng = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/adjudication/frame.png"))
                .header("Authorization", adminAuth)
                .header("Content-Type", "image/png")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(pngMagic))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(putPng.statusCode() == 200 || putPng.statusCode() == 201);

        HttpResponse<byte[]> getPng = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/adjudication/frame.png"))
                .header("Authorization", opAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, getPng.statusCode());
        assertEquals("nosniff", getPng.headers().firstValue("X-Content-Type-Options").orElse(""));
        assertTrue("Safe PNG preview must stay inline", getPng.headers().firstValue("Content-Disposition").isEmpty());
        assertTrue(getPng.headers().firstValue("Content-Security-Policy").isEmpty());

        // --- H-4: Operator cannot delete whole buckets (including sitemap, spreadsheets, adjudication, reports, dailyfiles)
        //          and cannot create new buckets ---
        for (String protectedBucket : List.of("sitemap", "spreadsheets", "adjudication", "reports", "dailyfiles")) {
            HttpResponse<String> delBucket = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(endpoint + "/" + protectedBucket))
                    .header("Authorization", opAuth)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals("Operator must be forbidden from deleting bucket " + protectedBucket,
                    403, delBucket.statusCode());
            assertTrue(bucketService.getBucketStore().bucketExists(protectedBucket));
        }

        HttpResponse<String> opCreateBucket = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/rogue-bucket"))
                .header("Authorization", opAuth)
                .PUT(HttpRequest.BodyPublishers.noBody())
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, opCreateBucket.statusCode());
        assertFalse(bucketService.getBucketStore().bucketExists("rogue-bucket"));

        // Admin CAN create and delete a non-system custom bucket
        HttpResponse<String> adminCreateBucket = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/custom-temp"))
                .header("Authorization", adminAuth)
                .PUT(HttpRequest.BodyPublishers.noBody())
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(201, adminCreateBucket.statusCode());
        assertTrue(bucketService.getBucketStore().bucketExists("custom-temp"));

        HttpResponse<String> adminDeleteBucket = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/custom-temp"))
                .header("Authorization", adminAuth)
                .DELETE().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(204, adminDeleteBucket.statusCode());
        assertFalse(bucketService.getBucketStore().bucketExists("custom-temp"));

        // --- H-8: Strict non-wildcard CORS allowlist ---
        HttpResponse<String> evilCors = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/adjudication"))
                .header("Authorization", opAuth)
                .header("Origin", "https://evil.example.net")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, evilCors.statusCode());
        assertTrue("Untrusted Origin must NOT be reflected",
                evilCors.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
        assertTrue("Untrusted Origin must NOT receive Allow-Credentials",
                evilCors.headers().firstValue("Access-Control-Allow-Credentials").isEmpty());

        HttpResponse<String> trustedCors = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/adjudication"))
                .header("Authorization", opAuth)
                .header("Origin", "https://trusted-viewer.example.test")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, trustedCors.statusCode());
        assertEquals("https://trusted-viewer.example.test",
                trustedCors.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
        assertEquals("true",
                trustedCors.headers().firstValue("Access-Control-Allow-Credentials").orElse(""));
        String exposeHeaders = trustedCors.headers().firstValue("Access-Control-Expose-Headers").orElse("");
        assertTrue("CORS Access-Control-Expose-Headers must include Link", exposeHeaders.contains("Link"));
        assertTrue(exposeHeaders.contains("X-OSCAR-Next-Cursor"));

        // Wildcard entries are stripped from BucketServlet allowlist
        assertTrue(BucketServlet.sanitizeAllowedCorsOrigins(List.of("*", "https://*.example.test", "")).isEmpty());

        // --- Year-10 Safe Bucket Listing: high-cardinality internal buckets require ?prefix=... ---
        HttpResponse<String> unscopedDaily = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/dailyfiles"))
                .header("Authorization", opAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals("Unscoped listing on high-cardinality dailyfiles bucket must return 400",
                400, unscopedDaily.statusCode());
        assertTrue(unscopedDaily.body().contains("prefix"));

        // Seed 5 objects under dailyfiles/2026-12-01/ and paginate with ?prefix=...&limit=2&cursor=...
        for (int i = 1; i <= 5; i++) {
            HttpResponse<String> put = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(endpoint + "/dailyfiles/2026-12-01/file-" + i + ".txt"))
                    .header("Authorization", adminAuth)
                    .header("Content-Type", "text/plain")
                    .PUT(HttpRequest.BodyPublishers.ofString("row-" + i))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertTrue(put.statusCode() == 200 || put.statusCode() == 201);
        }

        HttpResponse<String> page1 = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/dailyfiles?prefix=2026-12-01/&limit=2"))
                .header("Authorization", opAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, page1.statusCode());
        assertEquals("true", page1.headers().firstValue("X-OSCAR-Truncated").orElse(""));
        assertEquals("2", page1.headers().firstValue("X-OSCAR-Limit").orElse(""));
        String cursor1 = page1.headers().firstValue("X-OSCAR-Next-Cursor").orElse("");
        assertEquals("2026-12-01/file-2.txt", cursor1);
        String link1 = page1.headers().firstValue("Link").orElse("");
        assertTrue("Truncated page must emit RFC 8288 Link rel=\"next\" header: " + link1,
                link1.startsWith("<") && link1.endsWith(">; rel=\"next\""));
        String link1Url = link1.substring(1, link1.indexOf('>'));
        assertTrue(link1Url.contains("limit=2"));
        assertTrue(link1Url.contains("cursor="));
        assertTrue(link1Url.contains("prefix="));
        assertFalse("Bare array Link URL must not set envelope=true", link1Url.contains("envelope=true"));
        assertTrue(page1.body().trim().startsWith("["));
        assertTrue(page1.body().contains("2026-12-01/file-1.txt"));
        assertTrue(page1.body().contains("2026-12-01/file-2.txt"));
        assertFalse(page1.body().contains("2026-12-01/file-3.txt"));

        // Follow the RFC 8288 Link header URL directly for page 2
        HttpResponse<String> page2 = client.send(HttpRequest.newBuilder()
                .uri(URI.create(link1Url))
                .header("Authorization", opAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, page2.statusCode());
        assertEquals("true", page2.headers().firstValue("X-OSCAR-Truncated").orElse(""));
        String cursor2 = page2.headers().firstValue("X-OSCAR-Next-Cursor").orElse("");
        assertEquals("2026-12-01/file-4.txt", cursor2);
        assertTrue(page2.headers().firstValue("Link").isPresent());

        HttpResponse<String> page3 = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/dailyfiles?prefix=2026-12-01/&limit=2&cursor=" + cursor2))
                .header("Authorization", opAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, page3.statusCode());
        assertEquals("false", page3.headers().firstValue("X-OSCAR-Truncated").orElse(""));
        assertTrue(page3.headers().firstValue("X-OSCAR-Next-Cursor").isEmpty());
        assertTrue("Final non-truncated page must omit Link header", page3.headers().firstValue("Link").isEmpty());
        assertTrue(page3.body().contains("2026-12-01/file-5.txt"));

        // Optional ?envelope=true pagination + invalid ?envelope=bogus -> 400
        HttpResponse<String> bogusEnvelope = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/dailyfiles?prefix=2026-12-01/&limit=2&envelope=bogus"))
                .header("Authorization", opAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals("Invalid ?envelope=bogus must return 400", 400, bogusEnvelope.statusCode());

        HttpResponse<String> envPage1 = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/dailyfiles?prefix=2026-12-01/&limit=2&envelope=true"))
                .header("Authorization", opAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, envPage1.statusCode());
        JsonObject envObj1 = JsonParser.parseString(envPage1.body()).getAsJsonObject();
        assertEquals(2, envObj1.getAsJsonArray("items").size());
        assertTrue(envObj1.get("truncated").getAsBoolean());
        assertEquals(2, envObj1.get("limit").getAsInt());
        assertEquals("2026-12-01/file-2.txt", envObj1.get("nextCursor").getAsString());
        String envNextUrl1 = envObj1.get("nextUrl").getAsString();
        assertTrue("Envelope nextUrl must preserve envelope=true", envNextUrl1.contains("envelope=true"));
        assertEquals("<" + envNextUrl1 + ">; rel=\"next\"", envPage1.headers().firstValue("Link").orElse(""));

        // Follow envelope nextUrl across pages 2 and 3
        HttpResponse<String> envPage2 = client.send(HttpRequest.newBuilder()
                .uri(URI.create(envNextUrl1))
                .header("Authorization", opAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, envPage2.statusCode());
        JsonObject envObj2 = JsonParser.parseString(envPage2.body()).getAsJsonObject();
        assertEquals(2, envObj2.getAsJsonArray("items").size());
        assertTrue(envObj2.get("truncated").getAsBoolean());
        String envNextUrl2 = envObj2.get("nextUrl").getAsString();

        HttpResponse<String> envPage3 = client.send(HttpRequest.newBuilder()
                .uri(URI.create(envNextUrl2))
                .header("Authorization", opAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, envPage3.statusCode());
        JsonObject envObj3 = JsonParser.parseString(envPage3.body()).getAsJsonObject();
        assertEquals(1, envObj3.getAsJsonArray("items").size());
        assertFalse(envObj3.get("truncated").getAsBoolean());
        assertTrue(envObj3.get("nextCursor").isJsonNull());
        assertTrue(envObj3.get("nextUrl").isJsonNull());
        assertTrue(envPage3.headers().firstValue("Link").isEmpty());

        // ?envelope=false preserves bare JSON array
        HttpResponse<String> bareExplicit = client.send(HttpRequest.newBuilder()
                .uri(URI.create(endpoint + "/dailyfiles?prefix=2026-12-01/&limit=2&envelope=false"))
                .header("Authorization", opAuth)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, bareExplicit.statusCode());
        assertTrue(bareExplicit.body().trim().startsWith("["));
    }

    @Test
    public void bucketServletLoggingSanitizesProxyHeadersAndRedactsQuerySecrets() {
        String previous = System.getProperty(BucketServlet.TRUST_PROXY_HEADERS_PROP);
        try {
            javax.servlet.http.HttpServletRequest req = (javax.servlet.http.HttpServletRequest)
                    java.lang.reflect.Proxy.newProxyInstance(
                            javax.servlet.http.HttpServletRequest.class.getClassLoader(),
                            new Class<?>[]{javax.servlet.http.HttpServletRequest.class},
                            (proxy, method, args) -> {
                                if ("getRemoteAddr".equals(method.getName())) {
                                    return "10.1.2.3";
                                }
                                if ("getHeader".equals(method.getName()) && args != null && args.length == 1
                                        && "X-Forwarded-For".equals(args[0])) {
                                    return "203.0.113.55\r\nforged-line, 10.1.2.1";
                                }
                                return null;
                            });

            System.clearProperty(BucketServlet.TRUST_PROXY_HEADERS_PROP);
            assertEquals("10.1.2.3", BucketServlet.resolveLoggedClientIp(req));

            System.setProperty(BucketServlet.TRUST_PROXY_HEADERS_PROP, "true");
            String trustedIp = BucketServlet.resolveLoggedClientIp(req);
            assertFalse(trustedIp.contains("\r") || trustedIp.contains("\n"));
            assertTrue(trustedIp.startsWith("203.0.113.55_"));

            String redacted = BucketServlet.redactSensitiveQueryParams(
                    "prefix=2026-12-15/&token=secretTok&signature=abc123&limit=10");
            assertTrue(redacted.contains("prefix=2026-12-15/"));
            assertTrue(redacted.contains("limit=10"));
            assertTrue(redacted.contains("token=[REDACTED]"));
            assertTrue(redacted.contains("signature=[REDACTED]"));
            assertFalse(redacted.contains("secretTok"));
            assertFalse(redacted.contains("abc123"));
        } finally {
            if (previous == null) {
                System.clearProperty(BucketServlet.TRUST_PROXY_HEADERS_PROP);
            } else {
                System.setProperty(BucketServlet.TRUST_PROXY_HEADERS_PROP, previous);
            }
        }
    }

    private static String basic(String user, String pass) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8));
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
