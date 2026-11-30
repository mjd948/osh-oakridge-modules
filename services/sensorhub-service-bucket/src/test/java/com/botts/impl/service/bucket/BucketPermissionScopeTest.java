package com.botts.impl.service.bucket;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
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
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

/**
 * A request that names a bucket is authorized by that bucket's permission, so a role can be limited
 * to one bucket; a service-wide permission still covers every bucket.
 */
public class BucketPermissionScopeTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private SensorHub hub;
    private String base;
    private final HttpClient client = HttpClient.newHttpClient();

    @Before
    public void setUp() throws Exception {
        hub = new SensorHub();
        hub.start();
        ModuleRegistry registry = hub.getModuleRegistry();

        BasicSecurityRealmConfig realm = new BasicSecurityRealmConfig();
        realm.id = UUID.randomUUID().toString();
        realm.autoStart = true;
        realm.roles.add(role("admin", "*"));
        realm.roles.add(role("alpha-only", "bucketservice[*]/create/alpha", "bucketservice[*]/get/alpha"));
        realm.users.add(user("admin", "admin"));
        realm.users.add(user("limited", "alpha-only"));
        assertTrue(registry.loadModule(realm).waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        HttpServerConfig http = new HttpServerConfig();
        http.id = UUID.randomUUID().toString();
        http.autoStart = true;
        http.httpPort = freePort();
        http.authMethod = HttpServerConfig.AuthMethod.BASIC;
        IHttpServer<?> server = (HttpServer) registry.loadModule(http);
        assertTrue(server.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));

        BucketServiceConfig buckets = new BucketServiceConfig();
        buckets.id = UUID.randomUUID().toString();
        buckets.autoStart = true;
        buckets.fileStoreRootDir = tmp.newFolder("buckets").getAbsolutePath();
        buckets.initialBuckets = List.of("alpha", "beta");
        buckets.security.requireAuth = true;
        buckets.security.enableAccessControl = true;
        BucketService service = (BucketService) registry.loadModule(buckets);
        assertTrue(service.waitForState(ModuleEvent.ModuleState.STARTED, 5_000));
        base = server.getPublicEndpointUrl(buckets.endPoint);
    }

    @After
    public void tearDown() {
        if (hub != null)
            hub.stop();
    }

    @Test
    public void aRoleLimitedToOneBucketCanUseItAndNothingElse() throws Exception {
        HttpResponse<String> created = post("limited", "/alpha", "from the phone");
        assertEquals("bucket create permission is enough to create in it", 201, created.statusCode());
        String location = created.headers().firstValue("Location").orElseThrow();
        String key = location.substring(location.lastIndexOf('/') + 1);

        HttpResponse<String> read = get("limited", "/alpha/" + key);
        assertEquals(200, read.statusCode());
        assertEquals("from the phone", read.body());

        assertEquals("another bucket", 403, post("limited", "/beta", "x").statusCode());
        assertEquals("another bucket", 403, get("limited", "/beta/" + key).statusCode());
        assertEquals("no put permission", 403, put("limited", "/alpha/note.txt", "x").statusCode());
        assertEquals("no list permission", 403, get("limited", "/alpha").statusCode());
        assertEquals("no service-wide listing", 403, get("limited", "").statusCode());
        assertEquals("an unknown bucket does not reveal itself", 403, get("limited", "/gamma/x").statusCode());
    }

    @Test
    public void serviceWidePermissionsStillCoverEveryBucket() throws Exception {
        assertEquals(201, post("admin", "/beta", "x").statusCode());
        assertEquals(201, put("admin", "/alpha/note.txt", "hello").statusCode());
        assertEquals(200, get("admin", "/alpha/note.txt").statusCode());
        assertEquals(200, get("admin", "/alpha").statusCode());
        assertEquals(404, get("admin", "/gamma/x").statusCode());
        assertEquals(401, client.send(HttpRequest.newBuilder(URI.create(base + "/alpha/note.txt")).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    private HttpResponse<String> get(String user, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", basic(user)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String user, String path, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", basic(user)).header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> put(String user, String path, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", basic(user)).header("Content-Type", "text/plain")
                .PUT(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String basic(String user) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + user + "-pw").getBytes(StandardCharsets.UTF_8));
    }

    private static BasicSecurityRealmConfig.RoleConfig role(String id, String... allow) {
        var role = new BasicSecurityRealmConfig.RoleConfig();
        role.roleID = id;
        role.name = id;
        role.allow.addAll(List.of(allow));
        return role;
    }

    private static BasicSecurityRealmConfig.UserConfig user(String id, String role) {
        var user = new BasicSecurityRealmConfig.UserConfig();
        user.userID = id;
        user.name = id;
        user.password = id + "-pw";
        user.roles.add(role);
        return user;
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
