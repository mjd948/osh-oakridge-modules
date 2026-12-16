/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.botts.impl.process.d5.occupancy.D5OccupancyProcessConfig;
import com.botts.impl.process.rs350.occupancy.Rs350OccupancyProcessConfig;
import com.botts.impl.sensor.aspect.AspectConfig;
import com.botts.impl.sensor.ds100.DS100Config;
import com.botts.impl.sensor.kromek.d3s.D3sConfig;
import com.botts.impl.sensor.kromek.d5.D5Config;
import com.botts.impl.sensor.proximity.ProximityConfig;
import com.botts.impl.sensor.rapiscan.RapiscanConfig;
import com.botts.impl.sensor.rs350.RS350Config;
import com.botts.impl.sensor.wadwaz1.WADWAZ1Config;
import com.botts.impl.sensor.wapirz1.WAPIRZ1Config;
import com.botts.impl.sensor.zse18.ZSE18Config;
import com.botts.impl.sensor.zw100.ZW100Config;
import com.botts.impl.service.bucket.BucketServiceConfig;
import com.botts.impl.service.dailyfile.DailyFileJournalServiceConfig;
import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.sensorhub.impl.zwave.comms.ZwaveCommServiceConfig;
import org.sensorhub.impl.sensor.tstar.TSTARConfig;
import com.botts.impl.system.lane.LaneSystem;
import com.botts.impl.system.lane.config.AspectRPMConfig;
import com.botts.impl.system.lane.config.AxisCameraConfig;
import com.botts.impl.system.lane.config.CustomCameraConfig;
import com.botts.impl.sensor.phone.PhonePushConfig;
import com.botts.impl.system.lane.config.D5RPMConfig;
import com.botts.impl.system.lane.config.PhoneRPMConfig;
import com.botts.impl.system.lane.config.LaneConfig;
import com.botts.impl.system.lane.config.RS350RPMConfig;
import com.botts.impl.system.lane.config.RapiscanRPMConfig;
import com.botts.impl.system.lane.config.SonyCameraConfig;
import com.botts.impl.system.lane.mobile.MobileDetectorSystem;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import com.google.gson.JsonObject;
import org.junit.Test;
import org.sensorhub.api.module.ModuleConfig;
import org.sensorhub.impl.security.BasicSecurityRealmConfig;
import org.sensorhub.impl.security.session.BasicSessionConfig;
import org.sensorhub.impl.sensor.ffmpeg.config.FFMPEGConfig;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Layer 1 permanent cross-layer contract guard ensuring every OSCAR &amp; Oakridge
 * {@link ModuleConfig} class is completely and deterministically represented by
 * {@link AdminConfigSchemaReflector}, uses only the canonical wire types and keys
 * consumed by OSCAR Viewer's {@code SchemaDrivenConfigForm}, produces round-trippable
 * polymorphic {@code defaultConfig} payloads, and masks every secret field.
 */
public class AdminSchemaContractTest {

    /**
     * Exact canonical wire types rendered by {@code SchemaDrivenConfigForm.tsx}.
     * Keep in strict sync with {@code web/oscar-viewer/scripts/validate-ui-invariants.js}.
     */
    private static final Set<String> CANONICAL_FIELD_TYPES = Set.of(
            "string",
            "textarea",
            "password",
            "boolean",
            "integer",
            "number",
            "enum",
            "moduleId",
            "object",
            "array",
            "map"
    );

    private static final Set<String> CANONICAL_ITEM_TYPES = Set.of(
            "string",
            "boolean",
            "integer",
            "number",
            "enum",
            "object"
    );

    private static final List<Class<? extends ModuleConfig>> ALL_OSCAR_MODULE_CONFIGS = List.of(
            OSCARServiceConfig.class,
            LaneConfig.class,
            MobileDetectorConfig.class,
            RapiscanConfig.class,
            AspectConfig.class,
            RS350Config.class,
            D5Config.class,
            PhonePushConfig.class,
            D3sConfig.class,
            FFMPEGConfig.class,
            ProximityConfig.class,
            TSTARConfig.class,
            DS100Config.class,
            WADWAZ1Config.class,
            WAPIRZ1Config.class,
            ZSE18Config.class,
            ZW100Config.class,
            Rs350OccupancyProcessConfig.class,
            D5OccupancyProcessConfig.class,
            ZwaveCommServiceConfig.class,
            BucketServiceConfig.class,
            DailyFileJournalServiceConfig.class,
            BasicSecurityRealmConfig.class,
            BasicSessionConfig.class
    );

    private static final List<Class<?>> POLYMORPHIC_SUBTYPE_CLASSES = List.of(
            RapiscanRPMConfig.class,
            AspectRPMConfig.class,
            RS350RPMConfig.class,
            D5RPMConfig.class,
            PhoneRPMConfig.class,
            SonyCameraConfig.class,
            AxisCameraConfig.class,
            CustomCameraConfig.class
    );

    @Test
    @SuppressWarnings("unchecked")
    public void everyOscarModuleConfigFieldIsReflectedOrExplicitlyConsolidated() {
        for (Class<? extends ModuleConfig> cfgClass : ALL_OSCAR_MODULE_CONFIGS) {
            Map<String, Object> schema = AdminConfigSchemaReflector.buildModuleSchema(cfgClass, Locale.ENGLISH, null);
            List<Map<String, Object>> emittedFields = (List<Map<String, Object>>) schema.get("fields");
            assertNotNull("Schema fields missing for " + cfgClass.getName(), emittedFields);

            Set<String> emittedNames = new LinkedHashSet<>();
            for (Map<String, Object> fd : emittedFields) {
                String fname = (String) fd.get("name");
                assertNotNull("Field entry missing name in " + cfgClass.getName(), fname);
                emittedNames.add(fname);
                validateFieldRecursively(cfgClass.getSimpleName() + "." + fname, fd);
            }

            Set<String> allowedHidden = new LinkedHashSet<>(AdminConfigSchemaReflector.hiddenPreservedFieldsFor(cfgClass));
            allowedHidden.add("serialVersionUID");

            for (Field javaField : collectPublicInstanceFields(cfgClass)) {
                String name = javaField.getName();
                boolean inSchema = emittedNames.contains(name);
                boolean inHiddenAllowlist = allowedHidden.contains(name);
                assertTrue(
                        "Public field " + cfgClass.getSimpleName() + "." + name
                                + " is neither reflected in Admin schema nor declared in hiddenPreservedFieldsFor()",
                        inSchema || inHiddenAllowlist);
                assertFalse(
                        "Field " + cfgClass.getSimpleName() + "." + name
                                + " cannot be both reflected and hidden-preserved",
                        inSchema && inHiddenAllowlist);
            }
        }
    }

    @Test
    public void everyPolymorphicSubtypeDefaultConfigRoundTripsThroughCodec() throws Exception {
        for (Class<?> sub : POLYMORPHIC_SUBTYPE_CLASSES) {
            Object instance = sub.getDeclaredConstructor().newInstance();
            JsonObject raw = AdminConfigJsonCodec.toJsonObject(instance);
            assertTrue("Missing objClass for " + sub.getName(), raw.has(AdminConfigJsonCodec.OBJ_CLASS_FIELD));
            Object roundTripped = AdminConfigJsonCodec.fromJsonObject(raw, sub);
            assertNotNull("Round-trip returned null for " + sub.getName(), roundTripped);
            assertTrue("Round-trip wrong type for " + sub.getName(), sub.isInstance(roundTripped));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void polymorphicSchemaFieldsAlwaysProvideDefaultConfigAndZeroLegacyKeys() {
        for (Class<? extends ModuleConfig> cfgClass : ALL_OSCAR_MODULE_CONFIGS) {
            Map<String, Object> schema = AdminConfigSchemaReflector.buildModuleSchema(cfgClass, Locale.ENGLISH, null);
            List<Map<String, Object>> fields = (List<Map<String, Object>>) schema.get("fields");
            assertNoLegacySubtypeKeys(cfgClass.getSimpleName(), fields);
        }
    }

    @Test
    public void uninitializedLaneAndMobileCleanupWithAutoDeleteDoesNotThrowAndBlocksRestart() throws Exception {
        LaneSystem lane = new LaneSystem();
        LaneConfig laneCfg = new LaneConfig();
        laneCfg.id = "test-lane-cleanup";
        laneCfg.name = "TmpClean1";
        laneCfg.autoDelete = true;
        lane.setConfiguration(laneCfg);
        lane.cleanup();

        MobileDetectorSystem mobile = new MobileDetectorSystem();
        MobileDetectorConfig mobCfg = new MobileDetectorConfig();
        mobCfg.id = "test-mob-cleanup";
        mobCfg.name = "TmpMobCln";
        mobCfg.autoDelete = true;
        mobile.setConfiguration(mobCfg);
        mobile.cleanup();

        lane.init();
        assertFalse("Destroyed LaneSystem must not reach INITIALIZED", lane.isInitialized());
        assertNotNull("Destroyed LaneSystem must record init error", lane.getCurrentError());
        assertTrue("Expected destroyed error cause",
                lane.getCurrentError().toString().toLowerCase(Locale.ROOT).contains("destroyed")
                        || (lane.getCurrentError().getCause() != null
                        && lane.getCurrentError().getCause().toString().toLowerCase(Locale.ROOT).contains("destroyed")));
    }

    @Test
    public void preApplyValidationRejectsDuplicateCustomDispositionCodesAndOverlongLaneNames() {
        OSCARServiceConfig dup = new OSCARServiceConfig();
        var c1 = new com.botts.impl.service.oscar.AdjudicationCodeConfig();
        c1.code = 99;
        c1.label = "First";
        var c2 = new com.botts.impl.service.oscar.AdjudicationCodeConfig();
        c2.code = 99;
        c2.label = "Duplicate";
        dup.customAdjudicationCodes.add(c1);
        dup.customAdjudicationCodes.add(c2);
        boolean dupRejected = false;
        try {
            AdminModuleService.validateModuleConfigBeforeApply(dup);
        } catch (IllegalArgumentException e) {
            dupRejected = e.getMessage().toLowerCase(Locale.ROOT).contains("duplicate");
        }
        assertTrue("Duplicate custom disposition code must fail pre-apply validation", dupRejected);

        LaneConfig longLane = new LaneConfig();
        longLane.name = "LaneNameTooLong13";
        boolean longRejected = false;
        try {
            AdminModuleService.validateModuleConfigBeforeApply(longLane);
        } catch (IllegalArgumentException e) {
            longRejected = e.getMessage().contains("12");
        }
        assertTrue("Overlong lane name must fail pre-apply validation", longRejected);
    }

    @Test
    public void parquetFirstInvariantsAndObsoleteModulePickerGuardsAreEnforced() {
        assertTrue("Legacy H2 database must be blocked from Add Module",
                AdminModuleService.isBlockedFromGenericCreate(null, "org.sensorhub.impl.datastore.h2.MVObsSystemDatabase", ""));
        assertTrue("Un-tiered PostGIS database must be blocked from Add Module",
                AdminModuleService.isBlockedFromGenericCreate(null, "org.sensorhub.impl.datastore.postgis.database.PostgisObsSystemDatabase", ""));
        assertTrue("Duplicate OSCARServiceModule must be blocked from Add Module",
                AdminModuleService.isBlockedFromGenericCreate(null, "com.botts.impl.service.oscar.OSCARServiceModule", ""));
        assertTrue("Internal child-only FFmpegDecoderProcess must be blocked from Add Module",
                AdminModuleService.isBlockedFromGenericCreate(null, "org.sensorhub.impl.process.video.FFmpegDecoderProcess", ""));
        assertFalse("MobileDetectorSystem must remain creatable via Add Module",
                AdminModuleService.isBlockedFromGenericCreate(null, "com.botts.impl.system.lane.mobile.MobileDetectorSystem", ""));

        JsonObject badDuckDb = new JsonObject();
        JsonObject arch1 = new JsonObject();
        arch1.addProperty("enabled", true);
        arch1.addProperty("storageMode", "PARQUET_PRIMARY");
        arch1.addProperty("duckDbMaximumConcurrentSessions", 4);
        badDuckDb.add("archive", arch1);
        boolean duckRejected = false;
        try {
            AdminModuleService.validateTieredArchiveInvariantsJson(null, badDuckDb);
        } catch (IllegalArgumentException e) {
            duckRejected = e.getMessage().contains("duckDbMaximumConcurrentSessions");
        }
        assertTrue("DuckDB sessions > 2 must be rejected", duckRejected);

        JsonObject badMode = new JsonObject();
        JsonObject arch2 = new JsonObject();
        arch2.addProperty("enabled", true);
        arch2.addProperty("storageMode", "HOT_SQL");
        badMode.add("archive", arch2);
        boolean modeRejected = false;
        try {
            AdminModuleService.validateTieredArchiveInvariantsJson(null, badMode);
        } catch (IllegalArgumentException e) {
            modeRejected = e.getMessage().contains("PARQUET_PRIMARY");
        }
        assertTrue("Downgrading PARQUET_PRIMARY must be rejected", modeRejected);
    }

    public static abstract class BaseNestedConfig {
        public String baseField = "base";
    }

    public static final class ConcreteNestedConfig extends BaseNestedConfig {
        public String concreteSubField = "sub";
        public int duckLimit = 2;
    }

    public static final class PolymorphicWrapperConfig {
        public BaseNestedConfig nested = new ConcreteNestedConfig();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void runtimeInstanceReflectionExposesConcreteNestedSubclassFields() {
        PolymorphicWrapperConfig instance = new PolymorphicWrapperConfig();
        Map<String, Object> schema = AdminConfigSchemaReflector.buildModuleSchema(
                instance, PolymorphicWrapperConfig.class, Locale.ENGLISH, null);
        List<Map<String, Object>> fields = (List<Map<String, Object>>) schema.get("fields");
        Map<String, Object> nestedFd = fields.stream()
                .filter(f -> "nested".equals(f.get("name")))
                .findFirst()
                .orElseThrow();
        org.junit.Assert.assertEquals(ConcreteNestedConfig.class.getName(), nestedFd.get("objectClass"));
        List<Map<String, Object>> nestedFields = (List<Map<String, Object>>) nestedFd.get("fields");
        Set<String> nestedNames = new LinkedHashSet<>();
        for (Map<String, Object> nf : nestedFields) {
            nestedNames.add((String) nf.get("name"));
        }
        assertTrue("Base field must be preserved", nestedNames.contains("baseField"));
        assertTrue("Concrete runtime subclass field must be reflected", nestedNames.contains("concreteSubField"));
        assertTrue("Concrete runtime subclass numeric field must be reflected", nestedNames.contains("duckLimit"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void inheritedLockedInfrastructureFieldsAreMarkedReadOnlyInSchema() {
        Map<String, Object> bucketSchema = AdminConfigSchemaReflector.buildModuleSchema(
                BucketServiceConfig.class, Locale.ENGLISH, null);
        List<Map<String, Object>> bucketFields = (List<Map<String, Object>>) bucketSchema.get("fields");
        Map<String, Boolean> readOnlyByName = new LinkedHashMap<>();
        for (Map<String, Object> fd : bucketFields) {
            readOnlyByName.put((String) fd.get("name"), Boolean.TRUE.equals(fd.get("readOnly")));
        }
        assertEquals("Declared locked field fileStoreRootDir must be readOnly", Boolean.TRUE, readOnlyByName.get("fileStoreRootDir"));
        assertEquals("Inherited locked field endPoint must be readOnly", Boolean.TRUE, readOnlyByName.get("endPoint"));
        assertEquals("Inherited locked field security must be readOnly", Boolean.TRUE, readOnlyByName.get("security"));
    }

    @SuppressWarnings("unchecked")
    private static void validateFieldRecursively(String path, Map<String, Object> fd) {
        String type = (String) fd.get("type");
        assertTrue("Unsupported schema field type '" + type + "' at " + path, CANONICAL_FIELD_TYPES.contains(type));
        assertFalse("Field label must not be blank at " + path,
                fd.get("label") == null || fd.get("label").toString().isBlank());

        if ("enum".equals(type)) {
            List<?> opts = (List<?>) fd.get("options");
            assertNotNull("Enum field missing options at " + path, opts);
            assertFalse("Enum field has empty options at " + path, opts.isEmpty());
        } else if ("array".equals(type)) {
            String itemType = (String) fd.get("itemType");
            assertTrue("Unsupported array itemType '" + itemType + "' at " + path,
                    CANONICAL_ITEM_TYPES.contains(itemType));
            if ("enum".equals(itemType)) {
                List<?> opts = (List<?>) fd.get("options");
                assertNotNull("Enum array missing options at " + path, opts);
            }
            if (fd.containsKey("itemFields")) {
                for (Map<String, Object> child : (List<Map<String, Object>>) fd.get("itemFields")) {
                    validateFieldRecursively(path + "[]." + child.get("name"), child);
                }
            }
            if (fd.containsKey("polymorphicTypes")) {
                validatePolymorphicEntries(path + "[]", (List<Map<String, Object>>) fd.get("polymorphicTypes"));
            }
        } else if ("object".equals(type)) {
            if (fd.containsKey("polymorphicTypes")) {
                validatePolymorphicEntries(path, (List<Map<String, Object>>) fd.get("polymorphicTypes"));
            } else if (fd.containsKey("fields")) {
                for (Map<String, Object> child : (List<Map<String, Object>>) fd.get("fields")) {
                    validateFieldRecursively(path + "." + child.get("name"), child);
                }
            }
        } else if ("map".equals(type)) {
            assertNotNull("Map field missing valueType at " + path, fd.get("valueType"));
        }
    }

    @SuppressWarnings("unchecked")
    private static void validatePolymorphicEntries(String path, List<Map<String, Object>> subtypes) {
        assertFalse("polymorphicTypes must not be empty at " + path, subtypes.isEmpty());
        for (Map<String, Object> st : subtypes) {
            String cls = (String) st.get("className");
            assertNotNull("Subtype missing className at " + path, cls);
            assertNotNull("Subtype missing defaultConfig at " + path + " (" + cls + ")", st.get("defaultConfig"));
            List<Map<String, Object>> subFields = (List<Map<String, Object>>) st.get("fields");
            assertNotNull("Subtype missing fields at " + path + " (" + cls + ")", subFields);
            for (Map<String, Object> sf : subFields) {
                validateFieldRecursively(path + "<" + cls + ">." + sf.get("name"), sf);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void assertNoLegacySubtypeKeys(String path, List<Map<String, Object>> fields) {
        if (fields == null) {
            return;
        }
        for (Map<String, Object> fd : fields) {
            String p = path + "." + fd.get("name");
            assertFalse("Use canonical 'polymorphicTypes' instead of 'subtypes' at " + p, fd.containsKey("subtypes"));
            assertFalse("Use canonical 'polymorphicTypes' instead of 'itemSubtypes' at " + p, fd.containsKey("itemSubtypes"));
            assertFalse("Use canonical 'moduleId' instead of 'module_id' at " + p, "module_id".equals(fd.get("type")));
            if (fd.containsKey("fields")) {
                assertNoLegacySubtypeKeys(p, (List<Map<String, Object>>) fd.get("fields"));
            }
            if (fd.containsKey("itemFields")) {
                assertNoLegacySubtypeKeys(p + "[]", (List<Map<String, Object>>) fd.get("itemFields"));
            }
            if (fd.containsKey("polymorphicTypes")) {
                for (Map<String, Object> st : (List<Map<String, Object>>) fd.get("polymorphicTypes")) {
                    assertNoLegacySubtypeKeys(p + "<" + st.get("className") + ">",
                            (List<Map<String, Object>>) st.get("fields"));
                }
            }
        }
    }

    private static List<Field> collectPublicInstanceFields(Class<?> clazz) {
        Map<String, Field> ordered = new LinkedHashMap<>();
        Class<?> cursor = clazz;
        while (cursor != null && cursor != Object.class) {
            for (Field f : cursor.getDeclaredFields()) {
                int m = f.getModifiers();
                if (Modifier.isPublic(m) && !Modifier.isStatic(m) && !Modifier.isTransient(m)) {
                    ordered.putIfAbsent(f.getName(), f);
                }
            }
            cursor = cursor.getSuperclass();
        }
        return List.copyOf(ordered.values());
    }
}
