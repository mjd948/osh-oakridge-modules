package com.botts.impl.service.oscar.admin;

import com.botts.api.service.bucket.IBucketService;
import com.botts.api.service.bucket.IBucketStore;
import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.admin.siteref.SiteReferenceCollector;
import com.botts.impl.service.oscar.siteinfo.SitemapDiagramHandler;
import com.botts.impl.service.oscar.spreadsheet.SpreadsheetHandler;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.config.LaneConfig;
import org.junit.Test;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.module.ModuleRegistry;
import org.slf4j.LoggerFactory;

import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class AdminExportAndDiagramValidationTest {

    private static final byte[] PNG_BYTES = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00
    };
    private static final byte[] JPEG_BYTES = new byte[]{
            (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46
    };

    @Test
    public void spreadsheetDownloadIsReadOnlyAndValidatesFileTypes() throws Exception {
        AtomicInteger putCalls = new AtomicInteger();
        IBucketStore store = (IBucketStore) Proxy.newProxyInstance(
                IBucketStore.class.getClassLoader(),
                new Class<?>[]{IBucketStore.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "bucketExists" -> true;
                    case "putObject" -> {
                        putCalls.incrementAndGet();
                        throw new AssertionError("GET export must not write to bucket store");
                    }
                    default -> null;
                });

        LaneConfig laneCfg = new LaneConfig();
        laneCfg.name = "Lane 1";
        laneCfg.uniqueID = "urn:oscar:lane:1";
        LaneSystem lane = new LaneSystem() {
            @Override
            public LaneConfig getConfiguration() {
                return laneCfg;
            }
        };

        ModuleRegistry registry = new ModuleRegistry(null, null) {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Collection<T> getLoadedModules(Class<T> moduleType) {
                if (LaneSystem.class.equals(moduleType)) {
                    return (Collection<T>) List.of(lane);
                }
                return List.of();
            }

            @Override
            public Collection<org.sensorhub.api.module.IModule<?>> getLoadedModules() {
                return List.of(lane);
            }
        };

        SpreadsheetHandler handler = new SpreadsheetHandler(
                registry, store, LoggerFactory.getLogger(AdminExportAndDiagramValidationTest.class));

        assertTrue(handler.isValidFileType("lanes.csv", "text/csv"));
        assertTrue(handler.isValidFileType("lanes.csv", ""));
        assertFalse(handler.isValidFileType("../lanes.csv", "text/csv"));
        assertFalse(handler.isValidFileType("lanes.png", "text/csv"));
        assertFalse(handler.isValidFileType("lanes.csv", "application/octet-stream"));

        try (InputStream in = handler.getDownloadStream()) {
            assertNotNull(in);
            String csv = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(csv.contains("Lane 1"));
        }
        assertEquals(0, putCalls.get());
    }

    @Test
    public void uploadSiteDiagramRejectsExtensionMagicByteMismatch() {
        OSCARServiceConfig oscarCfg = new OSCARServiceConfig();
        IBucketStore store = (IBucketStore) Proxy.newProxyInstance(
                IBucketStore.class.getClassLoader(),
                new Class<?>[]{IBucketStore.class},
                (proxy, method, args) -> "bucketExists".equals(method.getName()) ? true : null);
        IBucketService bucketService = (IBucketService) Proxy.newProxyInstance(
                IBucketService.class.getClassLoader(),
                new Class<?>[]{IBucketService.class},
                (proxy, method, args) -> "getBucketStore".equals(method.getName()) ? store : null);
        SitemapDiagramHandler diagramHandler = new SitemapDiagramHandler(bucketService, null, null);

        OSCARServiceModule oscarModule = new OSCARServiceModule() {
            @Override
            public OSCARServiceConfig getConfiguration() {
                return oscarCfg;
            }

            @Override
            public SitemapDiagramHandler getSitemapDiagramHandler() {
                return diagramHandler;
            }
        };

        ModuleRegistry registry = new ModuleRegistry(null, null) {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Collection<T> getLoadedModules(Class<T> moduleType) {
                if (OSCARServiceModule.class.equals(moduleType)) {
                    return (Collection<T>) List.of(oscarModule);
                }
                return List.of();
            }

            @Override
            public Collection<org.sensorhub.api.module.IModule<?>> getLoadedModules() {
                return List.of(oscarModule);
            }
        };

        ISensorHub hub = (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> "getModuleRegistry".equals(method.getName()) ? registry : null);

        AdminModuleService moduleService = new AdminModuleService(hub, LoggerFactory.getLogger(AdminExportAndDiagramValidationTest.class));
        AdminLaneAndServiceFacade facade = new AdminLaneAndServiceFacade(hub, moduleService, LoggerFactory.getLogger(AdminExportAndDiagramValidationTest.class));

        try {
            facade.uploadSiteDiagram("site.jpg", PNG_BYTES, null, null, null, null);
            fail("Expected IllegalArgumentException when PNG bytes are uploaded with .jpg extension");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("extension"));
        } catch (Exception e) {
            fail("Unexpected exception type: " + e);
        }

        try {
            facade.uploadSiteDiagram("site.png", JPEG_BYTES, null, null, null, null);
            fail("Expected IllegalArgumentException when JPEG bytes are uploaded with .png extension");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("extension"));
        } catch (Exception e) {
            fail("Unexpected exception type: " + e);
        }
    }

    @Test
    public void adminServletRateLimitsSpreadsheetExport() throws Exception {
        IBucketStore store = (IBucketStore) Proxy.newProxyInstance(
                IBucketStore.class.getClassLoader(),
                new Class<?>[]{IBucketStore.class},
                (proxy, method, args) -> "bucketExists".equals(method.getName()) ? true : null);
        LaneConfig laneCfg = new LaneConfig();
        laneCfg.name = "Lane 1";
        laneCfg.uniqueID = "urn:oscar:lane:1";
        LaneSystem lane = new LaneSystem() {
            @Override
            public LaneConfig getConfiguration() {
                return laneCfg;
            }
        };
        ModuleRegistry registry = new ModuleRegistry(null, null) {
            OSCARServiceModule oscarModule;

            private OSCARServiceModule oscar() {
                if (oscarModule == null) {
                    SpreadsheetHandler sh = new SpreadsheetHandler(
                            this, store, LoggerFactory.getLogger(AdminExportAndDiagramValidationTest.class));
                    oscarModule = new OSCARServiceModule() {
                        @Override
                        public SpreadsheetHandler getSpreadsheetHandler() {
                            return sh;
                        }
                    };
                }
                return oscarModule;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> Collection<T> getLoadedModules(Class<T> moduleType) {
                if (LaneSystem.class.equals(moduleType)) {
                    return (Collection<T>) List.of(lane);
                }
                if (OSCARServiceModule.class.equals(moduleType)) {
                    return (Collection<T>) List.of(oscar());
                }
                return List.of();
            }

            @Override
            public Collection<org.sensorhub.api.module.IModule<?>> getLoadedModules() {
                return List.of(lane, oscar());
            }
        };

        IUserInfo adminUser = (IUserInfo) Proxy.newProxyInstance(
                IUserInfo.class.getClassLoader(),
                new Class<?>[]{IUserInfo.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId", "getName" -> "admin";
                    case "getRoles" -> List.of("admin");
                    default -> null;
                });

        ISecurityManager secMgr = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isAccessControlEnabled" -> true;
                    case "getUserInfo" -> "admin".equals(args[0]) ? adminUser : null;
                    default -> null;
                });

        ISensorHub hub = (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getModuleRegistry" -> registry;
                    case "getSecurityManager" -> secMgr;
                    default -> null;
                });

        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-13T12:00:00Z"), ZoneOffset.UTC);
        AdminModuleService moduleService = new AdminModuleService(hub, LoggerFactory.getLogger(AdminExportAndDiagramValidationTest.class));
        OscarAdminServlet servlet = new OscarAdminServlet(
                hub, moduleService, new SiteReferenceCollector(),
                LoggerFactory.getLogger(AdminExportAndDiagramValidationTest.class), fixedClock);

        for (int i = 0; i < OscarAdminServlet.SPREADSHEET_EXPORT_MAX_REQUESTS_PER_MINUTE; i++) {
            int status = invokeExportGet(servlet);
            assertEquals("Expected HTTP 200 within rate budget on request #" + (i + 1), 200, status);
        }
        int throttledStatus = invokeExportGet(servlet);
        assertEquals("Expected HTTP 429 once per-minute export rate limit is exceeded", 429, throttledStatus);
    }

    @Test
    public void createModuleRejectsUninstalledH2AndRetiredClassesWithForbidden() {
        ModuleRegistry emptyRegistry = new ModuleRegistry(null, null) {
            @Override
            public Collection<org.sensorhub.api.module.IModuleProvider> getInstalledModuleTypes() {
                return List.of();
            }
        };
        ISensorHub hub = (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> "getModuleRegistry".equals(method.getName()) ? emptyRegistry : null);
        AdminModuleService moduleService = new AdminModuleService(
                hub, LoggerFactory.getLogger(AdminExportAndDiagramValidationTest.class));

        for (String blockedClass : List.of(
                "org.sensorhub.impl.datastore.h2.MVObsSystemDatabase",
                "org.sensorhub.ui.AdminUIModule",
                "com.botts.impl.process.occupancy.OccupancyProcessModule",
                "org.sensorhub.impl.service.video.VideoService")) {
            try {
                moduleService.createModule(blockedClass, "blocked", null, false, java.util.Locale.ENGLISH);
                fail("Expected ForbiddenModuleOperationException for " + blockedClass);
            } catch (AdminModuleService.ForbiddenModuleOperationException expected) {
                // Expected HTTP 403 even when the JAR is no longer on the runtime classpath
            } catch (Exception e) {
                fail("Expected ForbiddenModuleOperationException for " + blockedClass + " but got " + e);
            }
        }
    }

    private static int invokeExportGet(OscarAdminServlet servlet) throws Exception {
        Principal adminPrincipal = () -> "admin";
        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMethod" -> "GET";
                    case "getPathInfo" -> "/spreadsheet/export";
                    case "getRemoteUser" -> "admin";
                    case "getUserPrincipal" -> adminPrincipal;
                    case "isUserInRole" -> "admin".equals(args[0]);
                    case "getRemoteAddr" -> "198.51.100.10";
                    default -> null;
                });
        AtomicInteger status = new AtomicInteger(200);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ServletOutputStream out = new ServletOutputStream() {
            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener writeListener) {
            }

            @Override
            public void write(int b) {
                body.write(b);
            }
        };
        HttpServletResponse resp = (HttpServletResponse) Proxy.newProxyInstance(
                HttpServletResponse.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setStatus" -> {
                        status.set((Integer) args[0]);
                        yield null;
                    }
                    case "getOutputStream" -> out;
                    default -> null;
                });
        servlet.doGet(req, resp);
        return status.get();
    }
}
