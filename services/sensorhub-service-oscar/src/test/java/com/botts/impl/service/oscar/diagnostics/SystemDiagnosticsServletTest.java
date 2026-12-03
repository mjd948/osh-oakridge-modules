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

package com.botts.impl.service.oscar.diagnostics;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.slf4j.LoggerFactory;

import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SystemDiagnosticsServletTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void upsStatusEndpointEnforcesAuthAndReturnsJsonWithNoStore() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T18:00:00Z"), ZoneOffset.UTC);
        Path missingTls = tempFolder.getRoot().toPath().resolve("missing-tls.pem");
        Path upsFile = tempFolder.newFile("ups-status.json").toPath();
        Files.writeString(upsFile, """
                {
                  "configured": true,
                  "status": "ON_BATTERY",
                  "driver": "nut",
                  "upsName": "ups0",
                  "model": "Eaton 5P",
                  "onBattery": true,
                  "batteryChargePct": 78.0,
                  "batteryRuntimeSeconds": 1320,
                  "loadPct": 31.0,
                  "updatedAt": "2026-12-01T17:59:52Z"
                }
                """, StandardCharsets.UTF_8);

        ISensorHub hub = stubHub(Map.of(
                "admin", List.of("admin"),
                "operator", List.of("operator"),
                "viewer", List.of("viewer"),
                "svc-fed-node1", List.of("operator")
        ));
        var servlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missingTls, clock),
                new UpsStatusInspector(upsFile, clock),
                LoggerFactory.getLogger(SystemDiagnosticsServletTest.class)
        );

        ResponseCapture unauth = new ResponseCapture();
        servlet.doGet(stubRequest("/ups-status", null), unauth.proxy());
        assertEquals(HttpServletResponse.SC_UNAUTHORIZED, unauth.status);

        ResponseCapture fedSvc = new ResponseCapture();
        servlet.doGet(stubRequest("/ups-status", "svc-fed-node1"), fedSvc.proxy());
        assertEquals(HttpServletResponse.SC_FORBIDDEN, fedSvc.status);

        ResponseCapture viewerResp = new ResponseCapture();
        servlet.doGet(stubRequest("/ups-status", "viewer"), viewerResp.proxy());
        assertEquals(HttpServletResponse.SC_OK, viewerResp.status);
        assertEquals("no-store", viewerResp.headers.get("Cache-Control"));
        assertEquals("nosniff", viewerResp.headers.get("X-Content-Type-Options"));

        JsonObject json = JsonParser.parseString(viewerResp.bodyUtf8()).getAsJsonObject();
        assertTrue(json.get("configured").getAsBoolean());
        assertTrue(json.get("available").getAsBoolean());
        assertFalse(json.get("stale").getAsBoolean());
        assertEquals(UpsStatusInspector.STATUS_ON_BATTERY, json.get("status").getAsString());
        assertEquals("Eaton 5P", json.get("model").getAsString());
        assertEquals(78.0, json.get("batteryChargePct").getAsDouble(), 0.01);
        assertEquals(1320L, json.get("batteryRuntimeSeconds").getAsLong());

        // Missing file returns 200 UNCONFIGURED (never 500)
        Path absentUps = tempFolder.getRoot().toPath().resolve("absent-ups.json");
        var unconfiguredServlet = new SystemDiagnosticsServlet(
                hub,
                new GatewayTlsCertInspector(missingTls, clock),
                new UpsStatusInspector(absentUps, clock),
                LoggerFactory.getLogger(SystemDiagnosticsServletTest.class)
        );
        ResponseCapture uncfgResp = new ResponseCapture();
        unconfiguredServlet.doGet(stubRequest("/ups-status", "operator"), uncfgResp.proxy());
        assertEquals(HttpServletResponse.SC_OK, uncfgResp.status);
        JsonObject uncfgJson = JsonParser.parseString(uncfgResp.bodyUtf8()).getAsJsonObject();
        assertFalse(uncfgJson.get("configured").getAsBoolean());
        assertEquals(UpsStatusInspector.STATUS_UNCONFIGURED, uncfgJson.get("status").getAsString());
    }

    private static ISensorHub stubHub(Map<String, Collection<String>> userRoles) {
        ISecurityManager sm = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> {
                    if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1) {
                        String u = (String) args[0];
                        var roles = userRoles.get(u);
                        if (roles == null) {
                            return null;
                        }
                        return (IUserInfo) Proxy.newProxyInstance(
                                IUserInfo.class.getClassLoader(),
                                new Class<?>[]{IUserInfo.class},
                                (up, um, ua) -> switch (um.getName()) {
                                    case "getId" -> u;
                                    case "getRoles" -> roles;
                                    default -> null;
                                });
                    }
                    return null;
                });
        return (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> "getSecurityManager".equals(method.getName()) ? sm : null);
    }

    private static HttpServletRequest stubRequest(String pathInfo, String username) {
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPathInfo" -> pathInfo;
                    case "getRemoteUser" -> username;
                    case "getUserPrincipal" -> username == null ? null : (Principal) () -> username;
                    default -> null;
                });
    }

    private static final class ResponseCapture {
        int status = 200;
        final Map<String, String> headers = new HashMap<>();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        HttpServletResponse proxy() {
            ServletOutputStream sos = new ServletOutputStream() {
                @Override public boolean isReady() { return true; }
                @Override public void setWriteListener(WriteListener writeListener) {}
                @Override public void write(int b) { out.write(b); }
            };
            return (HttpServletResponse) Proxy.newProxyInstance(
                    HttpServletResponse.class.getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setStatus" -> { status = (Integer) args[0]; yield null; }
                        case "setHeader" -> { headers.put((String) args[0], (String) args[1]); yield null; }
                        case "getOutputStream" -> sos;
                        default -> null;
                    });
        }

        String bodyUtf8() {
            return out.toString(StandardCharsets.UTF_8);
        }
    }
}
