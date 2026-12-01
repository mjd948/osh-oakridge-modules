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

        // Wildcard entries are stripped from BucketServlet allowlist
        assertTrue(BucketServlet.sanitizeAllowedCorsOrigins(List.of("*", "https://*.example.test", "")).isEmpty());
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
