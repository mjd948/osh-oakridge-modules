/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import com.botts.impl.process.d5.occupancy.D5OccupancyProcessConfig;
import com.botts.impl.process.occupancy.OccupancyProcessConfig;
import com.botts.impl.process.rs350.occupancy.Rs350OccupancyProcessConfig;
import com.botts.impl.sensor.aspect.AspectConfig;
import com.botts.impl.sensor.aspect.comm.ModbusTCPCommProviderConfig;
import com.botts.impl.sensor.aspect.comm.ModbusTCPConfig;
import com.botts.impl.sensor.ds100.DS100Config;
import com.botts.impl.sensor.kromek.d3s.D3sConfig;
import com.botts.impl.sensor.kromek.d5.D5Config;
import com.botts.impl.sensor.kromek.d5.D5ConfigOutputs;
import com.botts.impl.sensor.proximity.GpioEnum;
import com.botts.impl.sensor.proximity.ProximityConfig;
import com.botts.impl.sensor.rapiscan.EMLConfig;
import com.botts.impl.sensor.rapiscan.RapiscanConfig;
import com.botts.impl.sensor.rapiscan.SetupGammaConfig;
import com.botts.impl.sensor.rapiscan.SetupNeutronConfig;
import com.botts.impl.sensor.rs350.RS350Config;
import com.botts.impl.sensor.rs350.RS350Outputs;
import com.botts.impl.sensor.wadwaz1.WADWAZ1Config;
import com.botts.impl.sensor.wapirz1.WAPIRZ1Config;
import com.botts.impl.sensor.zse18.ZSE18Config;
import com.botts.impl.sensor.zw100.ZW100Config;
import com.botts.impl.service.bucket.BucketServiceConfig;
import com.botts.impl.service.dailyfile.DailyFileJournalServiceConfig;
import com.botts.impl.service.oscar.OSCARServiceConfig;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemDiagnosticsConfig;
import com.botts.impl.service.oscar.retention.StoragePressureRetentionConfig;
import com.botts.impl.service.oscar.siteinfo.SiteDiagramConfig;
import com.botts.impl.service.oscar.video.VideoRetentionConfig;
import com.botts.impl.system.lane.config.AspectRPMConfig;
import com.botts.impl.system.lane.config.AxisCameraConfig;
import com.botts.impl.system.lane.config.ConnectionConfig;
import com.botts.impl.system.lane.config.CustomCameraConfig;
import com.botts.impl.sensor.phone.PhonePushConfig;
import com.botts.impl.system.lane.config.D5RPMConfig;
import com.botts.impl.system.lane.config.PhoneRPMConfig;
import com.botts.impl.system.lane.config.FFMpegConfig;
import com.botts.impl.system.lane.config.LaneConfig;
import com.botts.impl.system.lane.config.LaneOptionsConfig;
import com.botts.impl.system.lane.config.OcrConfig;
import com.botts.impl.system.lane.config.RPMConfig;
import com.botts.impl.system.lane.config.RapiscanRPMConfig;
import com.botts.impl.system.lane.config.WebRelayConfig;
import com.botts.impl.system.lane.mobile.config.MobileDetectorConfig;
import com.botts.sensorhub.impl.zwave.comms.ZwaveCommServiceConfig;
import org.junit.Test;
import org.sensorhub.api.comm.CommProviderConfig;
import org.sensorhub.api.module.ModuleConfig;
import org.sensorhub.api.module.ModuleConfigBase;
import org.sensorhub.api.sensor.PositionConfig;
import org.sensorhub.api.sensor.SensorConfig;
import org.sensorhub.impl.comm.HTTPConfig;
import org.sensorhub.impl.comm.IPConfig;
import org.sensorhub.impl.comm.RobustIPConnectionConfig;
import org.sensorhub.impl.comm.TCPCommProviderConfig;
import org.sensorhub.impl.comm.TCPConfig;
import org.sensorhub.impl.comm.UDPCommProviderConfig;
import org.sensorhub.impl.comm.UDPConfig;
import org.sensorhub.impl.module.RobustConnectionConfig;
import org.sensorhub.impl.security.session.BasicSessionConfig;
import org.sensorhub.impl.sensor.SensorSystemConfig;
import org.sensorhub.impl.sensor.ffmpeg.config.Connection;
import org.sensorhub.impl.sensor.ffmpeg.config.FFMPEGConfig;
import org.sensorhub.impl.sensor.ffmpeg.config.Output;
import org.sensorhub.impl.sensor.tstar.TSTARConfig;
import org.sensorhub.impl.utils.rad.dailyfile.DailyFileJournalClientConfig;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Vaadin-free 11-language i18n, module README, and Site Reference bundle parity
 * test suite (migrated from retired {@code sensorhub-webui-oscar}).
 */
public class ModuleI18nParityTest {

    private static final Locale SPANISH = Locale.forLanguageTag("es");
    private static final Locale GREEK = Locale.forLanguageTag("el");
    private static final List<String> ALL_NON_ENGLISH_LANGS = Arrays.asList(
            "es", "fr", "el", "zh", "hi", "ar", "bn", "pt", "ru", "ur");

    private static final List<String> CORE_BUNDLE_PATHS = Arrays.asList(
            "/org/sensorhub/api/comm/i18n/ConfigMessages",
            "/org/sensorhub/impl/comm/i18n/ConfigMessages",
            "/org/sensorhub/impl/module/i18n/ConfigMessages");

    private static final List<String> OAKRIDGE_BUNDLE_PATHS = Arrays.asList(
            "/com/botts/impl/sensor/aspect/i18n/ConfigMessages",
            "/com/botts/impl/sensor/aspect/comm/i18n/ConfigMessages",
            "/org/sensorhub/impl/sensor/ffmpeg/config/i18n/ConfigMessages",
            "/com/botts/impl/sensor/kromek/d3s/i18n/ConfigMessages",
            "/com/botts/impl/sensor/kromek/d5/i18n/ConfigMessages",
            "/com/botts/impl/sensor/proximity/i18n/ConfigMessages",
            "/com/botts/impl/sensor/rapiscan/i18n/ConfigMessages",
            "/com/botts/impl/sensor/rs350/i18n/ConfigMessages",
            "/com/botts/impl/sensor/phone/i18n/ConfigMessages",
            "/org/sensorhub/impl/sensor/tstar/i18n/ConfigMessages",
            "/com/botts/impl/system/lane/config/i18n/ConfigMessages",
            "/com/botts/impl/system/lane/mobile/config/i18n/ConfigMessages",
            "/com/botts/impl/sensor/ds100/i18n/ConfigMessages",
            "/com/botts/impl/sensor/wadwaz1/i18n/ConfigMessages",
            "/com/botts/impl/sensor/wapirz1/i18n/ConfigMessages",
            "/com/botts/impl/sensor/zse18/i18n/ConfigMessages",
            "/com/botts/impl/sensor/zw100/i18n/ConfigMessages",
            "/com/botts/sensorhub/impl/zwave/comms/i18n/ConfigMessages",
            "/com/botts/impl/service/oscar/i18n/ConfigMessages",
            "/com/botts/impl/service/oscar/siteinfo/i18n/ConfigMessages",
            "/com/botts/impl/service/oscar/video/i18n/ConfigMessages",
            "/com/botts/impl/service/oscar/retention/i18n/ConfigMessages",
            "/com/botts/impl/service/oscar/diagnostics/health/i18n/ConfigMessages",
            "/com/botts/impl/service/bucket/i18n/ConfigMessages",
            "/com/botts/impl/service/dailyfile/i18n/ConfigMessages",
            "/org/sensorhub/impl/security/session/i18n/ConfigMessages",
            "/org/sensorhub/impl/utils/rad/dailyfile/i18n/ConfigMessages",
            "/com/botts/impl/process/occupancy/i18n/ConfigMessages",
            "/com/botts/impl/process/rs350/occupancy/i18n/ConfigMessages",
            "/com/botts/impl/process/d5/occupancy/i18n/ConfigMessages",
            "/com/botts/impl/service/oscar/admin/siteref/i18n/SiteReferenceMessages");

    private static final List<Class<?>> OAKRIDGE_README_CONFIGS = Arrays.asList(
            OSCARServiceConfig.class,
            AspectConfig.class,
            ModbusTCPCommProviderConfig.class,
            FFMPEGConfig.class,
            D3sConfig.class,
            D5Config.class,
            ProximityConfig.class,
            RapiscanConfig.class,
            RS350Config.class,
            TSTARConfig.class,
            LaneConfig.class,
            MobileDetectorConfig.class,
            DS100Config.class,
            WADWAZ1Config.class,
            WAPIRZ1Config.class,
            ZSE18Config.class,
            ZW100Config.class,
            BucketServiceConfig.class,
            DailyFileJournalServiceConfig.class,
            BasicSessionConfig.class,
            OccupancyProcessConfig.class,
            Rs350OccupancyProcessConfig.class,
            D5OccupancyProcessConfig.class,
            ZwaveCommServiceConfig.class);

    private static final List<Class<?>> MODULE_CONFIGS = Arrays.asList(
            TCPCommProviderConfig.class,
            UDPCommProviderConfig.class,
            AspectConfig.class,
            ModbusTCPCommProviderConfig.class,
            FFMPEGConfig.class,
            D3sConfig.class,
            D5Config.class,
            ProximityConfig.class,
            RapiscanConfig.class,
            RS350Config.class,
            TSTARConfig.class,
            DS100Config.class,
            WADWAZ1Config.class,
            WAPIRZ1Config.class,
            ZSE18Config.class,
            ZW100Config.class,
            OSCARServiceConfig.class,
            BucketServiceConfig.class,
            DailyFileJournalServiceConfig.class,
            BasicSessionConfig.class,
            OccupancyProcessConfig.class,
            Rs350OccupancyProcessConfig.class,
            D5OccupancyProcessConfig.class,
            MobileDetectorConfig.class,
            PhonePushConfig.class,
            ZwaveCommServiceConfig.class);

    private static final List<Class<?>> FORM_CONFIGS = Arrays.asList(
            ModuleConfigBase.class,
            ModuleConfig.class,
            SensorConfig.class,
            SensorSystemConfig.class,
            SensorSystemConfig.SystemMember.class,
            PositionConfig.class,
            PositionConfig.LLALocation.class,
            PositionConfig.CartesianLocation.class,
            PositionConfig.EulerOrientation.class,
            LaneConfig.class,
            LaneOptionsConfig.class,
            OcrConfig.class,
            WebRelayConfig.class,
            ConnectionConfig.class,
            RPMConfig.class,
            FFMpegConfig.class,
            AspectRPMConfig.class,
            AspectRPMConfig.AddressRange.class,
            RapiscanRPMConfig.class,
            RapiscanRPMConfig.EMLConfig.class,
            D5RPMConfig.class,
            AxisCameraConfig.class,
            CustomCameraConfig.class,
            CommProviderConfig.class,
            TCPCommProviderConfig.class,
            UDPCommProviderConfig.class,
            IPConfig.class,
            TCPConfig.class,
            UDPConfig.class,
            HTTPConfig.class,
            RobustIPConnectionConfig.class,
            RobustConnectionConfig.class,
            AspectConfig.class,
            ModbusTCPCommProviderConfig.class,
            ModbusTCPConfig.class,
            ModbusTCPConfig.AddressRange.class,
            FFMPEGConfig.class,
            Connection.class,
            Output.class,
            D3sConfig.class,
            D5Config.class,
            D5ConfigOutputs.class,
            ProximityConfig.class,
            RapiscanConfig.class,
            SetupGammaConfig.class,
            SetupNeutronConfig.class,
            EMLConfig.class,
            RS350Config.class,
            RS350Outputs.class,
            TSTARConfig.class,
            DS100Config.class,
            DS100Config.DS100SensorDriverConfigurations.class,
            WADWAZ1Config.class,
            WADWAZ1Config.WADWAZSensorDriverConfigurations.class,
            WAPIRZ1Config.class,
            WAPIRZ1Config.WAPIRZSensorDriverConfigurations.class,
            ZSE18Config.class,
            ZSE18Config.ZSE18SensorDriverConfigurations.class,
            ZW100Config.class,
            ZW100Config.ZW100SensorDriverConfigurations.class,
            OSCARServiceConfig.class,
            SiteDiagramConfig.class,
            SiteDiagramConfig.LatLonLocation.class,
            VideoRetentionConfig.class,
            StoragePressureRetentionConfig.class,
            SubsystemDiagnosticsConfig.class,
            BucketServiceConfig.class,
            DailyFileJournalServiceConfig.class,
            DailyFileJournalClientConfig.class,
            BasicSessionConfig.class,
            OccupancyProcessConfig.class,
            Rs350OccupancyProcessConfig.class,
            D5OccupancyProcessConfig.class,
            MobileDetectorConfig.class,
            PhoneRPMConfig.class,
            PhonePushConfig.class,
            ZwaveCommServiceConfig.class,
            ZwaveCommServiceConfig.NodeList.class);

    @Test
    public void translatesRepresentativeLaneAndSensorMetadata() {
        assertEquals("Sistema de carril",
                ModuleI18nResolver.trConfigExact(SPANISH, LaneConfig.class, "module.name", null));
        assertEquals("Supprimer les données avec la voie",
                ModuleI18nResolver.trConfigExact(Locale.FRENCH, LaneConfig.class, "autoDelete.label", null));
        assertEquals("Activar análisis EML",
                ModuleI18nResolver.trConfigExact(SPANISH, RapiscanRPMConfig.EMLConfig.class, "emlEnabled.label", null));
        assertEquals("Personnalisée",
                ModuleI18nResolver.trConfigExact(Locale.FRENCH, CustomCameraConfig.class, "type.name", null));
        assertEquals("Σύστημα λωρίδας",
                ModuleI18nResolver.trConfigExact(GREEK, LaneConfig.class, "module.name", null));
        assertEquals("Kromek D5",
                ModuleI18nResolver.trConfigExact(Locale.ENGLISH, D5RPMConfig.class, "type.name", null));
        assertEquals("OSCAR-MIKE Phone",
                ModuleI18nResolver.trConfigExact(Locale.ENGLISH, PhoneRPMConfig.class, "type.name", null));
        assertEquals("Sistema de detector móvil",
                ModuleI18nResolver.trConfigExact(SPANISH, MobileDetectorConfig.class, "module.name", null));
        assertEquals("Controlador de sensor Aspect",
                ModuleI18nResolver.trConfigExact(SPANISH, AspectConfig.class, "module.name", null));
        assertEquals("Fotogramas de vídeo",
                ModuleI18nResolver.trConfigExact(SPANISH, Output.class, "useVideoFrames.label", null));
        assertEquals("No establecido",
                ModuleI18nResolver.trConfigExact(SPANISH, GpioEnum.class, "value.PIN_UNSET", null));
        assertEquals("Módulo de servicio OSCAR",
                ModuleI18nResolver.trConfigExact(SPANISH, OSCARServiceConfig.class, "module.name", null));
        assertEquals("Deployment Name",
                ModuleI18nResolver.trConfigExact(Locale.ENGLISH, OSCARServiceConfig.class, "deploymentName.label", null));
    }

    @Test
    public void everySensorModuleHasTranslatedPickerMetadata() {
        for (Class<?> configClass : MODULE_CONFIGS) {
            for (Locale loc : Arrays.asList(SPANISH, Locale.FRENCH, GREEK)) {
                assertNotNull(configClass.getName() + " missing " + loc + " module.name",
                        ModuleI18nResolver.trConfigExact(loc, configClass, "module.name", null));
                assertNotNull(configClass.getName() + " missing " + loc + " module.description",
                        ModuleI18nResolver.trConfigExact(loc, configClass, "module.description", null));
            }
        }
    }

    @Test
    public void translatedBundlesContainEveryEnglishKeyAndNonEmptyValues() throws Exception {
        for (String bundlePath : CORE_BUNDLE_PATHS) {
            Properties english = loadProperties(bundlePath + ".properties");
            for (String lang : Arrays.asList("es", "fr", "el")) {
                Properties localized = loadProperties(bundlePath + "_" + lang + ".properties");
                assertEquals(bundlePath + " has different " + lang + " keys", english.keySet(), localized.keySet());
            }
        }

        for (String bundlePath : OAKRIDGE_BUNDLE_PATHS) {
            Properties english = loadProperties(bundlePath + ".properties");
            for (String lang : ALL_NON_ENGLISH_LANGS) {
                Properties localized = loadProperties(bundlePath + "_" + lang + ".properties");
                assertEquals(bundlePath + " has different " + lang + " keys", english.keySet(), localized.keySet());
                for (String key : english.stringPropertyNames()) {
                    String enVal = english.getProperty(key);
                    String locVal = localized.getProperty(key);
                    assertTrue(bundlePath + "_" + lang + " has empty value for " + key,
                            locVal != null && !locVal.trim().isEmpty());
                    for (String placeholder : Arrays.asList("{0}", "{1}", "{2}")) {
                        if (enVal.contains(placeholder)) {
                            assertTrue(bundlePath + "_" + lang + " missing placeholder " + placeholder + " for " + key,
                                    locVal.contains(placeholder));
                        }
                    }
                }
            }
        }
    }

    @Test
    public void everyOakridgeModuleHasTranslatedReadmeInAll11Languages() {
        for (Class<?> configClass : OAKRIDGE_README_CONFIGS) {
            ModuleI18nResolver.ModuleReadme en = ModuleI18nResolver.loadReadme(configClass, Locale.ENGLISH);
            assertNotNull(configClass.getName() + " missing English README", en);
            assertEquals("ltr", en.direction());
            for (String lang : ALL_NON_ENGLISH_LANGS) {
                Locale loc = Locale.forLanguageTag(lang);
                ModuleI18nResolver.ModuleReadme localized = ModuleI18nResolver.loadReadme(configClass, loc);
                assertNotNull(configClass.getName() + " missing " + lang + " README", localized);
                assertEquals(lang, localized.resolvedLang());
                assertEquals(("ar".equals(lang) || "ur".equals(lang)) ? "rtl" : "ltr", localized.direction());
                assertNotEquals(configClass.getName() + " " + lang + " README was not translated",
                        en.markdown(), localized.markdown());
            }
        }
    }

    @Test
    public void oscarManualMatchesVersionAcrossAll11Languages() throws Exception {
        List<String> allManuals = new ArrayList<>();
        allManuals.add("i18n/README.md");
        for (String lang : ALL_NON_ENGLISH_LANGS) {
            allManuals.add("i18n/README_" + lang + ".md");
        }
        List<Integer> expectedMediaDefaults = Arrays.asList(0, 5, 6, 24, 360, 2, 24, 24, 15, 200, 200, 5, 85, 24);
        Pattern titleVersionPattern = Pattern.compile("^# .*OSCAR (\\d+\\.\\d+\\.\\d+(?:-[0-9A-Za-z.-]+)?).*$", Pattern.MULTILINE);
        Pattern oscarVersionPattern = Pattern.compile("\\bOSCAR (\\d+\\.\\d+\\.\\d+(?:-[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?)");
        Pattern section43Pattern = Pattern.compile("^### 4\\.3[^\\n]*\\n([\\s\\S]*?)(?=\\n### |\\z)", Pattern.MULTILINE);

        String expectedVersion = null;
        for (String resourceName : allManuals) {
            String manual = loadHelp(OSCARServiceConfig.class, resourceName);
            Matcher titleMatcher = titleVersionPattern.matcher(manual);
            assertTrue(resourceName + " missing OSCAR version in H1 title", titleMatcher.find());
            String titleVersion = titleMatcher.group(1);
            if (expectedVersion == null) {
                expectedVersion = titleVersion;
            } else {
                assertEquals(resourceName + " H1 OSCAR version mismatch", expectedVersion, titleVersion);
            }
            Matcher allVersions = oscarVersionPattern.matcher(manual);
            while (allVersions.find()) {
                assertEquals(resourceName + " contains stale OSCAR version label", expectedVersion, allVersions.group(1));
            }
            Matcher sec43Matcher = section43Pattern.matcher(manual);
            assertTrue(resourceName + " missing section ### 4.3", sec43Matcher.find());
            List<Integer> numericDefaults = new ArrayList<>();
            for (String line : sec43Matcher.group(1).split("\\r?\\n")) {
                if (!line.startsWith("|")) continue;
                String[] rawParts = line.split("\\|", -1);
                if (rawParts.length < 4) continue;
                String defaultCell = rawParts[2].trim();
                if (defaultCell.matches("\\d+")) {
                    numericDefaults.add(Integer.valueOf(defaultCell));
                }
            }
            assertEquals(resourceName + " Section 4.3 numeric defaults mismatch", expectedMediaDefaults, numericDefaults);
        }
    }

    @Test
    public void everyFormFieldHasLocalizableEnglishLabelAndDescription() {
        for (Class<?> configClass : FORM_CONFIGS) {
            for (Field field : configClass.getDeclaredFields()) {
                if (!Modifier.isPublic(field.getModifiers()) || Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                String fieldKey = field.getName();
                assertNotNull(configClass.getName() + "." + fieldKey + " missing label",
                        ModuleI18nResolver.trConfigExact(Locale.ENGLISH, configClass, fieldKey + ".label", null));
                assertNotNull(configClass.getName() + "." + fieldKey + " missing description",
                        ModuleI18nResolver.trConfigExact(Locale.ENGLISH, configClass, fieldKey + ".description", null));
            }
        }
    }

    private Properties loadProperties(String path) throws Exception {
        InputStream input = getClass().getResourceAsStream(path);
        assertNotNull("Missing resource " + path, input);
        Properties properties = new Properties();
        try (InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    private String loadHelp(Class<?> configClass, String resourceName) throws Exception {
        try (InputStream input = configClass.getResourceAsStream(resourceName)) {
            assertNotNull(configClass.getName() + " missing " + resourceName, input);
            String help = new String(input.readAllBytes(), StandardCharsets.UTF_8).trim();
            assertTrue(configClass.getName() + " has empty " + resourceName, !help.isEmpty());
            return help;
        }
    }
}
