/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.diagnostics.health;

import com.botts.impl.service.oscar.diagnostics.GatewayTlsCertInspector;
import com.botts.impl.service.oscar.diagnostics.SystemDiagnosticsServlet;
import com.botts.impl.service.oscar.diagnostics.UpsStatusInspector;
import com.botts.impl.service.oscar.security.OscarServletSecurity;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.slf4j.LoggerFactory;

import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Adversarial parser tests for {@link OscarServletSecurity#readBoundedJsonObject},
 * {@link FleetReliabilityExporter#verifyPrivacyGate}, and {@link FleetBenchmarkAggregator}:
 * deep JSON nesting (depth 100 &amp; depth 5,000, zero {@link StackOverflowError}), node-count
 * bombs, cardinality bombs, numeric overflow/NaN/Infinity/negative fuzz, control-char/oversized keys,
 * and atomic mixed-batch rejection.
 */
public class FleetBenchmarkAggregatorAdversarialTest {

    private static final Gson GSON = new Gson();

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void rejectsDepth100AndDepth5000JsonWithoutStackOverflowViaServletAndDirectApi() throws Exception {
        Instant now = Instant.parse("2026-12-21T12:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Path absent = tmp.getRoot().toPath().resolve("absent");
        SystemDiagnosticsServlet servlet = new SystemDiagnosticsServlet(
                stubAdminHub(),
                new GatewayTlsCertInspector(absent, clock),
                new UpsStatusInspector(absent, clock),
                null,
                LoggerFactory.getLogger(FleetBenchmarkAggregatorAdversarialTest.class)
        );

        for (int depth : new int[]{100, 5_000}) {
            String deepJson = "{\"exports\":" + "[".repeat(depth) + "1" + "]".repeat(depth) + "}";

            // 1. Direct OscarServletSecurity.readBoundedJsonObject rejects cleanly with IllegalArgumentException
            HttpServletRequest req = postRequest("/fleet-benchmark/aggregate", "admin",
                    Map.of("X-Requested-With", "XMLHttpRequest"), deepJson);
            assertThrows("Depth " + depth + " must fail cleanly without StackOverflowError",
                    IllegalArgumentException.class,
                    () -> OscarServletSecurity.readBoundedJsonObject(req, FleetBenchmarkAggregator.MAX_REQUEST_BYTES));

            // 2. Servlet endpoint maps deep JSON cleanly to HTTP 400
            ResponseCapture cap = new ResponseCapture();
            servlet.service(
                    postRequest("/fleet-benchmark/aggregate", "admin",
                            Map.of("X-Requested-With", "XMLHttpRequest"), deepJson),
                    cap.proxy());
            assertEquals("Depth " + depth + " must return HTTP 400", 400, cap.status);

            // 3. Programmatic JsonObject/JsonArray tree of depth 100 & 5,000 (zero StackOverflowError!)
            JsonObject exportObj = validExportJson();
            JsonArray rootArr = new JsonArray();
            JsonArray cursor = rootArr;
            for (int i = 0; i < depth; i++) {
                JsonArray next = new JsonArray();
                cursor.add(next);
                cursor = next;
            }
            exportObj.add("nestedBomb", rootArr);
            JsonArray batch = new JsonArray();
            batch.add(exportObj);
            assertThrows("Direct JsonArray depth " + depth + " must fail cleanly",
                    IllegalArgumentException.class,
                    () -> FleetBenchmarkAggregator.aggregate(batch, now));

            // 4. Programmatic Java List<?> map tree of depth 100 & 5,000
            Map<String, Object> mapExport = validExportMap();
            List<Object> deepList = new ArrayList<>();
            List<Object> listCur = deepList;
            for (int i = 0; i < depth; i++) {
                List<Object> next = new ArrayList<>();
                listCur.add(next);
                listCur = next;
            }
            mapExport.put("nestedBomb", deepList);
            assertThrows("Direct List<?> depth " + depth + " must fail cleanly",
                    IllegalArgumentException.class,
                    () -> FleetBenchmarkAggregator.aggregate(List.of(mapExport), now));
        }
    }

    @Test
    public void rejectsJsonNodeCountBomb() {
        StringBuilder sb = new StringBuilder("{\"exports\":[");
        for (int i = 0; i < OscarServletSecurity.MAX_JSON_NODES + 50; i++) {
            if (i > 0) sb.append(',');
            sb.append('1');
        }
        sb.append("]}");
        assertThrows(IllegalArgumentException.class, () ->
                OscarServletSecurity.validateJsonStructure(
                        sb.toString(), OscarServletSecurity.MAX_JSON_DEPTH, OscarServletSecurity.MAX_JSON_NODES));
    }

    @Test
    public void rejectsCardinalityBombsAcrossModelsClimateTagsAndDtcMaps() {
        Instant now = Instant.parse("2026-12-21T12:00:00Z");

        // > 256 portalModels
        JsonObject tooManyPortals = validExportJson();
        JsonArray portals = new JsonArray();
        for (int i = 0; i < FleetBenchmarkAggregator.MAX_PORTAL_MODELS_PER_EXPORT + 1; i++) {
            portals.add(validPortalModel("FAM_" + i));
        }
        tooManyPortals.add("portalModels", portals);
        assertThrows(IllegalArgumentException.class, () -> aggregateSingle(tooManyPortals, now));

        // > 256 mobileModels
        JsonObject tooManyMobiles = validExportJson();
        JsonArray mobiles = new JsonArray();
        for (int i = 0; i < FleetBenchmarkAggregator.MAX_MOBILE_MODELS_PER_EXPORT + 1; i++) {
            mobiles.add(validMobileModel("DEV_" + i));
        }
        tooManyMobiles.add("mobileModels", mobiles);
        assertThrows(IllegalArgumentException.class, () -> aggregateSingle(tooManyMobiles, now));

        // > 32 climateTags
        JsonObject tooManyTags = validExportJson();
        JsonArray tags = new JsonArray();
        for (int i = 0; i < FleetBenchmarkAggregator.MAX_CLIMATE_TAGS_PER_EXPORT + 1; i++) {
            tags.add("HUMID_COASTAL");
        }
        tooManyTags.getAsJsonObject("siteProfile").add("climateTags", tags);
        assertThrows(IllegalArgumentException.class, () -> aggregateSingle(tooManyTags, now));

        // > 128 dtcCountsByCode entries
        JsonObject tooManyDtcCounts = validExportJson();
        JsonObject dtcMap = new JsonObject();
        for (int i = 0; i < FleetBenchmarkAggregator.MAX_DTC_ENTRIES_PER_MODEL + 1; i++) {
            dtcMap.addProperty("DTC_" + i, 1);
        }
        tooManyDtcCounts.getAsJsonArray("portalModels").get(0).getAsJsonObject().add("dtcCountsByCode", dtcMap);
        assertThrows(IllegalArgumentException.class, () -> aggregateSingle(tooManyDtcCounts, now));

        // > 128 dtcRatesPer1000Hours entries
        JsonObject tooManyDtcRates = validExportJson();
        JsonObject rateMap = new JsonObject();
        for (int i = 0; i < FleetBenchmarkAggregator.MAX_DTC_ENTRIES_PER_MODEL + 1; i++) {
            rateMap.addProperty("DTC_R_" + i, 1.5);
        }
        tooManyDtcRates.getAsJsonArray("portalModels").get(0).getAsJsonObject().add("dtcRatesPer1000Hours", rateMap);
        assertThrows(IllegalArgumentException.class, () -> aggregateSingle(tooManyDtcRates, now));
    }

    @Test
    public void rejectsNumericOverflowNegativeNanInfinityAndControlCharOrOversizedKeys() {
        Instant now = Instant.parse("2026-12-21T12:00:00Z");

        // unitCount bounds
        for (JsonPrimitive bad : List.of(
                new JsonPrimitive(Long.MAX_VALUE),
                new JsonPrimitive(-50),
                new JsonPrimitive(FleetBenchmarkAggregator.MAX_UNIT_COUNT + 1L),
                new JsonPrimitive(1e308),
                new JsonPrimitive(Double.NaN),
                new JsonPrimitive("NaN"))) {
            JsonObject exp = validExportJson();
            exp.getAsJsonArray("portalModels").get(0).getAsJsonObject().add("unitCount", bad);
            assertThrows("unitCount=" + bad + " must be rejected",
                    IllegalArgumentException.class, () -> aggregateSingle(exp, now));
        }

        // operatingHours bounds
        for (JsonPrimitive bad : List.of(
                new JsonPrimitive(Long.MAX_VALUE),
                new JsonPrimitive(-1L),
                new JsonPrimitive(FleetBenchmarkAggregator.MAX_OPERATING_HOURS + 1L),
                new JsonPrimitive(1e308),
                new JsonPrimitive(Double.POSITIVE_INFINITY))) {
            JsonObject exp = validExportJson();
            exp.getAsJsonArray("portalModels").get(0).getAsJsonObject().add("operatingHours", bad);
            assertThrows("operatingHours=" + bad + " must be rejected",
                    IllegalArgumentException.class, () -> aggregateSingle(exp, now));
        }

        // rpmUptimePct / cameraUptimePct bounds ([0, 100], finite)
        for (String field : List.of("rpmUptimePct", "cameraUptimePct")) {
            for (JsonPrimitive bad : List.of(
                    new JsonPrimitive(-50.0),
                    new JsonPrimitive(100.1),
                    new JsonPrimitive(1e308),
                    new JsonPrimitive(Double.NaN),
                    new JsonPrimitive(Double.POSITIVE_INFINITY))) {
                JsonObject exp = validExportJson();
                exp.getAsJsonArray("portalModels").get(0).getAsJsonObject().add(field, bad);
                assertThrows(field + "=" + bad + " must be rejected",
                        IllegalArgumentException.class, () -> aggregateSingle(exp, now));
            }
        }

        // DTC value fuzz
        for (JsonPrimitive bad : List.of(
                new JsonPrimitive(-5.0),
                new JsonPrimitive(1e308),
                new JsonPrimitive(Double.NaN))) {
            JsonObject exp = validExportJson();
            JsonObject dtcs = new JsonObject();
            dtcs.add("RPM_OFFLINE", bad);
            exp.getAsJsonArray("portalModels").get(0).getAsJsonObject().add("dtcCountsByCode", dtcs);
            assertThrows("dtc=" + bad + " must be rejected",
                    IllegalArgumentException.class, () -> aggregateSingle(exp, now));
        }

        // Control chars and > 96-char strings in model & DTC keys
        JsonObject ctrlModel = validExportJson();
        ctrlModel.getAsJsonArray("portalModels").get(0).getAsJsonObject()
                .addProperty("equipmentFamily", "RAPISCAN\r\nINJECT");
        assertThrows(IllegalArgumentException.class, () -> aggregateSingle(ctrlModel, now));

        JsonObject longModel = validExportJson();
        longModel.getAsJsonArray("portalModels").get(0).getAsJsonObject()
                .addProperty("driverModel", "M".repeat(FleetBenchmarkAggregator.MAX_KEY_STRING_LENGTH + 1));
        assertThrows(IllegalArgumentException.class, () -> aggregateSingle(longModel, now));

        JsonObject ctrlDtcKey = validExportJson();
        JsonObject badDtcs = new JsonObject();
        badDtcs.addProperty("DTC\u0000EVIL", 2);
        ctrlDtcKey.getAsJsonArray("portalModels").get(0).getAsJsonObject().add("dtcCountsByCode", badDtcs);
        assertThrows(IllegalArgumentException.class, () -> aggregateSingle(ctrlDtcKey, now));
    }

    @Test
    public void rejectsMixedBatchAtomicallyWhenSecondExportFailsBoundsOrPrivacy() throws Exception {
        Instant now = Instant.parse("2026-12-21T12:00:00Z");

        // Export #0 is clean; Export #1 fails numeric bounds -> entire batch rejected
        JsonObject badBounds = validExportJson();
        badBounds.getAsJsonArray("portalModels").get(0).getAsJsonObject().addProperty("rpmUptimePct", 150.0);
        JsonArray mixedBounds = new JsonArray();
        mixedBounds.add(validExportJson());
        mixedBounds.add(badBounds);
        IllegalArgumentException boundsErr = assertThrows(IllegalArgumentException.class, () ->
                FleetBenchmarkAggregator.aggregate(mixedBounds, now));
        assertTrue(boundsErr.getMessage().contains("Export #1"));

        // Export #0 is clean; Export #1 fails privacy gate -> PrivacyGateRejectedException on index 1
        JsonObject badPrivacy = validExportJson();
        badPrivacy.addProperty("leakedHost", "10.1.2.3");
        JsonArray mixedPrivacy = new JsonArray();
        mixedPrivacy.add(validExportJson());
        mixedPrivacy.add(badPrivacy);
        FleetBenchmarkAggregator.PrivacyGateRejectedException privErr = assertThrows(
                FleetBenchmarkAggregator.PrivacyGateRejectedException.class,
                () -> FleetBenchmarkAggregator.aggregate(mixedPrivacy, now));
        assertEquals(1, privErr.exportIndex());
    }

    // --- Helpers ---

    private static void aggregateSingle(JsonObject exp, Instant now) {
        JsonArray arr = new JsonArray();
        arr.add(exp);
        FleetBenchmarkAggregator.aggregate(arr, now);
    }

    private static JsonObject validExportJson() {
        return GSON.toJsonTree(validExportMap()).getAsJsonObject();
    }

    private static Map<String, Object> validExportMap() {
        Map<String, Object> sp = new LinkedHashMap<>();
        sp.put("sitePseudonym", "eph-0123456789abcdef");
        sp.put("laneCountBucket", "1_TO_5");
        sp.put("climateTags", new ArrayList<>(List.of("HUMID_COASTAL")));
        sp.put("dailyThroughputTier", "1K_TO_5K");
        sp.put("oscarVersion", "4.5");

        Map<String, Object> pm = new LinkedHashMap<>();
        pm.put("equipmentFamily", "RAPISCAN_RPM");
        pm.put("driverModel", "Rapiscan");
        pm.put("unitCount", 2);
        pm.put("operatingHours", 240);
        pm.put("rpmUptimePct", 99.5);
        pm.put("cameraUptimePct", 99.0);
        pm.put("diurnalSwingP50Pct", 3.5);
        pm.put("dtcCountsByCode", new LinkedHashMap<>(Map.of("RPM_COMM_FLAP", 1)));

        Map<String, Object> mm = new LinkedHashMap<>();
        mm.put("equipmentFamily", "MOBILE_SPECTROSCOPIC");
        mm.put("deviceModel", "RS350");
        mm.put("firmwareVersion", "2.5.0");
        mm.put("unitCount", 1);
        mm.put("operatingHours", 120);
        mm.put("coldStartStabP95MedianSec", 140.0);
        mm.put("batteryDecaySlopePctPer30d", 0.5);
        mm.put("k40DriftP50Pct", 0.4);

        Map<String, Object> exp = new LinkedHashMap<>();
        exp.put("schemaVersion", FleetReliabilityExporter.SCHEMA_VERSION);
        exp.put("exportType", FleetReliabilityExporter.EXPORT_TYPE);
        exp.put("siteProfile", sp);
        exp.put("portalModels", new ArrayList<>(List.of(pm)));
        exp.put("mobileModels", new ArrayList<>(List.of(mm)));
        return exp;
    }

    private static JsonObject validPortalModel(String family) {
        JsonObject pm = new JsonObject();
        pm.addProperty("equipmentFamily", family);
        pm.addProperty("driverModel", "Generic");
        pm.addProperty("unitCount", 1);
        pm.addProperty("operatingHours", 10);
        pm.addProperty("rpmUptimePct", 99.0);
        pm.addProperty("cameraUptimePct", 99.0);
        return pm;
    }

    private static JsonObject validMobileModel(String model) {
        JsonObject mm = new JsonObject();
        mm.addProperty("equipmentFamily", "MOBILE_SPECTROSCOPIC");
        mm.addProperty("deviceModel", model);
        mm.addProperty("firmwareVersion", "1.0.0");
        mm.addProperty("unitCount", 1);
        mm.addProperty("operatingHours", 10);
        return mm;
    }

    private static ISensorHub stubAdminHub() {
        ISecurityManager sec = (ISecurityManager) Proxy.newProxyInstance(
                ISecurityManager.class.getClassLoader(),
                new Class<?>[]{ISecurityManager.class},
                (proxy, method, args) -> {
                    if ("getUserInfo".equals(method.getName()) && args != null && args.length == 1
                            && "admin".equals(String.valueOf(args[0]))) {
                        return (IUserInfo) Proxy.newProxyInstance(
                                IUserInfo.class.getClassLoader(),
                                new Class<?>[]{IUserInfo.class},
                                (up, um, ua) -> switch (um.getName()) {
                                    case "getId" -> "admin";
                                    case "getRoles" -> (Collection<String>) List.of("admin");
                                    default -> null;
                                });
                    }
                    return null;
                });
        return (ISensorHub) Proxy.newProxyInstance(
                ISensorHub.class.getClassLoader(),
                new Class<?>[]{ISensorHub.class},
                (proxy, method, args) -> "getSecurityManager".equals(method.getName()) ? sec : null);
    }

    private static HttpServletRequest postRequest(String pathInfo, String user, Map<String, String> headers, String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream bais = new ByteArrayInputStream(bytes);
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMethod" -> "POST";
                    case "getPathInfo" -> pathInfo;
                    case "getRequestURI" -> "/sensorhub/oscar/diagnostics" + pathInfo;
                    case "getRemoteUser" -> user;
                    case "getUserPrincipal" -> user == null ? null : (Principal) () -> user;
                    case "getHeader" -> headers.get(String.valueOf(args[0]));
                    case "getContentLength" -> bytes.length;
                    case "getContentLengthLong" -> (long) bytes.length;
                    case "getInputStream" -> new ServletInputStream() {
                        @Override public boolean isFinished() { return bais.available() == 0; }
                        @Override public boolean isReady() { return true; }
                        @Override public void setReadListener(ReadListener readListener) {}
                        @Override public int read() { return bais.read(); }
                    };
                    case "isUserInRole" -> false;
                    default -> null;
                });
    }

    private static final class ResponseCapture {
        int status = 200;
        final ByteArrayOutputStream body = new ByteArrayOutputStream();

        HttpServletResponse proxy() {
            return (HttpServletResponse) Proxy.newProxyInstance(
                    HttpServletResponse.class.getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setStatus" -> { status = (Integer) args[0]; yield null; }
                        case "setHeader", "addHeader", "setContentType", "setContentLength" -> null;
                        case "getOutputStream" -> new ServletOutputStream() {
                            @Override public boolean isReady() { return true; }
                            @Override public void setWriteListener(WriteListener writeListener) {}
                            @Override public void write(int b) { body.write(b); }
                        };
                        default -> null;
                    });
        }
    }
}
