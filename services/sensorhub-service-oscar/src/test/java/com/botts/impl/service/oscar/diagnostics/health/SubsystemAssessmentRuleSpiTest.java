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

package com.botts.impl.service.oscar.diagnostics.health;

import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.ExportPreview;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.ExportRequest;
import com.botts.impl.service.oscar.diagnostics.health.FleetReliabilityExporter.SensitiveContext;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthEvaluator.EvaluationResult;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticIndicator;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentDiagnosticAdvisorRegistry;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRegistry;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies the Layer 1 pluggable {@link SubsystemAssessmentRule} SPI, {@link SubsystemAssessmentRegistry}
 * priority resolution &amp; {@link java.util.ServiceLoader} discovery, {@code disabledRuleIds},
 * clamped {@code ruleParameterOverridesJson}, malformed JSON resilience, and anonymous
 * {@link FleetReliabilityExporter} rule provenance under the Privacy Redaction Gate.
 */
public class SubsystemAssessmentRuleSpiTest {

    private static final Instant NOW = Instant.parse("2026-12-03T12:00:00Z");

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    /**
     * Public zero-arg test rule discoverable via {@link java.util.ServiceLoader}.
     */
    public static final class ServiceLoadedHarmonicRule implements SubsystemAssessmentRule {
        public static final String RULE_ID = "acme.spectral.gamma.fft-diurnal";
        public static final String VERSION = "2.1.0";

        @Override public String ruleId() { return RULE_ID; }
        @Override public String version() { return VERSION; }
        @Override public String displayName() { return "Harmonic FFT Diurnal Detector"; }
        @Override public String description() { return "ServiceLoader custom FFT diurnal rule for Rapiscan RPMs."; }
        @Override public DtcCode targetDtc() { return DtcCode.DIAG_GAMMA_DIURNAL; }
        @Override public int priority() { return 40; }
        @Override public List<String> supportedFamilies() { return List.of("RAPISCAN_RPM"); }

        @Override
        public boolean supports(EquipmentProfile profile) {
            return profile != null && "RAPISCAN_RPM".equalsIgnoreCase(profile.equipmentFamily());
        }

        @Override
        public List<RuleParameterDescriptor> parameterDescriptors() {
            return List.of(
                    RuleParameterDescriptor.ofDouble("fftThresholdPct", 15.0, 5.0, 60.0, "%", "FFT fundamental threshold")
            );
        }

        @Override
        public List<TriggeredAssessment> evaluate(AssessmentContext ctx) {
            double thr = ctx.paramDouble(RULE_ID, "fftThresholdPct", 15.0, 5.0, 60.0);
            List<TriggeredAssessment> out = new ArrayList<>();
            for (Map.Entry<String, List<LaneHourRollup>> e : ctx.laneRollupsByUid().entrySet()) {
                List<LaneHourRollup> list = e.getValue();
                if (list == null || list.isEmpty()) continue;
                LaneHourRollup latest = list.get(list.size() - 1);
                if (!"RAPISCAN_RPM".equalsIgnoreCase(latest.equipmentFamily)) continue;
                double maxG = 0.0, sumG = 0.0;
                for (LaneHourRollup r : list) {
                    sumG += r.gammaBgMean;
                    if (r.gammaBgMean > maxG) maxG = r.gammaBgMean;
                }
                double mean = sumG / list.size();
                double swingPct = mean > 0.0 ? ((maxG - mean) / mean) * 100.0 : 0.0;
                if (swingPct >= thr) {
                    out.add(new TriggeredAssessment(
                            DtcCode.DIAG_GAMMA_DIURNAL,
                            Severity.MAINTENANCE,
                            e.getKey(),
                            latest.laneLabel,
                            latest.operationalView,
                            latest.equipmentFamily,
                            latest.driverModel,
                            list.size(),
                            7,
                            SubsystemHealthModels.round2(swingPct),
                            "Custom FFT diurnal oscillation detected (" + Math.round(swingPct) + "%).",
                            Map.of("fftSwingPct", SubsystemHealthModels.round1(swingPct)),
                            ctx.buildGammaSparkline(list, 48),
                            List.of(),
                            RULE_ID,
                            VERSION,
                            null
                    ));
                }
            }
            return out;
        }
    }

    @Test
    public void customPriorityRuleOverridesBuiltinOnMatchingFamilyAndStampsExportProvenance() {
        Map<String, List<LaneHourRollup>> lanes = new LinkedHashMap<>();
        // Both Rapiscan lane and Aspect lane exhibit a strong 35% diurnal swing
        lanes.put("lane-rapiscan", buildDiurnalSeries("lane-rapiscan", "Lane-R1", "RAPISCAN_RPM", 120.0, 165.0));
        lanes.put("lane-aspect", buildDiurnalSeries("lane-aspect", "Lane-A1", "ASPECT_RPM", 120.0, 165.0));

        SubsystemAssessmentRegistry registry = SubsystemAssessmentRegistry.withExtraRules(new ServiceLoadedHarmonicRule());
        SubsystemDiagnosticsConfig cfg = new SubsystemDiagnosticsConfig();

        EvaluationResult eval = SubsystemHealthEvaluator.evaluate(
                lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(),
                null, null, null,
                new EquipmentDiagnosticAdvisorRegistry(),
                registry,
                cfg,
                NOW
        );

        DiagnosticIndicator rapiscanInd = findIndicator(eval, DtcCode.DIAG_GAMMA_DIURNAL, "lane-rapiscan");
        DiagnosticIndicator aspectInd = findIndicator(eval, DtcCode.DIAG_GAMMA_DIURNAL, "lane-aspect");
        assertNotNull("Custom rule must trigger for RAPISCAN_RPM", rapiscanInd);
        assertNotNull("Built-in rule must still trigger for ASPECT_RPM", aspectInd);

        assertEquals(ServiceLoadedHarmonicRule.RULE_ID, rapiscanInd.ruleId);
        assertEquals(ServiceLoadedHarmonicRule.VERSION, rapiscanInd.ruleVersion);
        assertTrue(rapiscanInd.observedText.contains("Custom FFT diurnal"));
        assertEquals(ServiceLoadedHarmonicRule.RULE_ID, rapiscanInd.toMap().get("ruleId"));
        assertEquals(ServiceLoadedHarmonicRule.VERSION, rapiscanInd.toMap().get("ruleVersion"));

        assertEquals(BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL, aspectInd.ruleId);
        assertEquals(BuiltinSubsystemAssessmentRules.BUILTIN_VERSION, aspectInd.ruleVersion);

        // Verify higher-priority custom rule returning empty suppresses built-in on its supported family!
        SubsystemAssessmentRule suppressingCustomRule = new SubsystemAssessmentRule() {
            @Override public String ruleId() { return "custom.suppressor.vendor.com"; }
            @Override public String version() { return "9.9.9"; }
            @Override public String displayName() { return "Strict Suppressor"; }
            @Override public String description() { return "Rejects diurnal triggers on RAPISCAN_RPM"; }
            @Override public DtcCode targetDtc() { return DtcCode.DIAG_GAMMA_DIURNAL; }
            @Override public int priority() { return 10; }
            @Override public List<String> supportedFamilies() { return List.of("RAPISCAN_RPM"); }
            @Override public boolean supports(EquipmentProfile profile) {
                return profile != null && "RAPISCAN_RPM".equalsIgnoreCase(profile.equipmentFamily());
            }
            @Override public List<TriggeredAssessment> evaluate(AssessmentContext ctx) {
                return List.of();
            }
        };
        EvaluationResult suppressedEval = SubsystemHealthEvaluator.evaluate(
                lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(),
                null, null, null,
                new EquipmentDiagnosticAdvisorRegistry(),
                SubsystemAssessmentRegistry.withExtraRules(suppressingCustomRule),
                cfg,
                NOW
        );
        assertNull("Higher-priority rule returning empty must shadow built-in on RAPISCAN_RPM",
                findIndicator(suppressedEval, DtcCode.DIAG_GAMMA_DIURNAL, "lane-rapiscan"));
        assertNotNull("Non-overlapping ASPECT_RPM lane must remain unaffected",
                findIndicator(suppressedEval, DtcCode.DIAG_GAMMA_DIURNAL, "lane-aspect"));

        // Verify FleetReliabilityExporter includes anonymous ruleProvenance and passes Privacy Redaction Gate
        // even if a custom ruleId looks like a domain name (e.g. "detector.vendor.com")!
        DiagnosticIndicator domainNamedInd = new DiagnosticIndicator();
        domainNamedInd.dtcCode = DtcCode.DIAG_GAMMA_DIURNAL.code();
        domainNamedInd.domain = "SENSORS";
        domainNamedInd.equipmentFamily = "RAPISCAN_RPM";
        domainNamedInd.ruleId = "detector.vendor.com";
        domainNamedInd.ruleVersion = "3.0.0";

        List<DiagnosticIndicator> exportIndicators = new ArrayList<>(eval.indicators());
        exportIndicators.add(domainNamedInd);

        ExportPreview preview = FleetReliabilityExporter.buildAndVerify(
                new ExportRequest(90, FleetReliabilityExporter.PSEUDONYM_EPHEMERAL, List.of("HUMID_COASTAL"), "1K_TO_5K"),
                NOW,
                "4.1.0",
                "salt",
                lanes,
                Map.of(),
                List.of(),
                exportIndicators,
                List.of(),
                new SensitiveContext("SITE-01", "Classified Port", Set.of("lane-rapiscan", "Lane-R1"), Set.of())
        );
        assertTrue("Export with ruleProvenance must pass privacy redaction gate: " + preview.privacyChecklist().violations(),
                preview.privacyChecklist().passed());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> provenance = (List<Map<String, Object>>) preview.exportPayload().get("ruleProvenance");
        assertNotNull(provenance);
        assertTrue(provenance.stream().anyMatch(m ->
                ServiceLoadedHarmonicRule.RULE_ID.equals(m.get("ruleId"))
                        && ServiceLoadedHarmonicRule.VERSION.equals(m.get("ruleVersion"))));
        assertTrue(provenance.stream().anyMatch(m ->
                BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL.equals(m.get("ruleId"))
                        && BuiltinSubsystemAssessmentRules.BUILTIN_VERSION.equals(m.get("ruleVersion"))));
    }

    @Test
    public void disabledRuleIdsClampedParameterOverridesAndMalformedJsonResilience() {
        // ~15% gross & channel diurnal swing (below built-in 20% default, above 12% override)
        Map<String, List<LaneHourRollup>> lanes = Map.of(
                "lane-15pct", buildDiurnalSeries("lane-15pct", "Lane-15", "RAPISCAN_RPM", 100.0, 110.0)
        );
        SubsystemAssessmentRegistry registry = new SubsystemAssessmentRegistry();

        // Default config (threshold 20%): 15% swing does NOT trigger
        SubsystemDiagnosticsConfig defaultCfg = new SubsystemDiagnosticsConfig();
        EvaluationResult baseline = SubsystemHealthEvaluator.evaluate(
                lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(),
                null, null, null, new EquipmentDiagnosticAdvisorRegistry(), registry, defaultCfg, NOW);
        assertNull("15% swing should not trigger at default 20% threshold",
                findIndicator(baseline, DtcCode.DIAG_GAMMA_DIURNAL, "lane-15pct"));

        // Valid JSON override lowering threshold to 12.0% -> MUST trigger!
        SubsystemDiagnosticsConfig loweredCfg = new SubsystemDiagnosticsConfig();
        loweredCfg.ruleParameterOverridesJson =
                "{\"oscar.builtin.gamma.diurnal-oscillation\":{\"diurnalAmplitudeThresholdPct\":12.0}}";
        EvaluationResult lowered = SubsystemHealthEvaluator.evaluate(
                lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(),
                null, null, null, new EquipmentDiagnosticAdvisorRegistry(), registry, loweredCfg, NOW);
        assertNotNull("Lowered 12% threshold override must trigger DIAG-GAMMA-DIURNAL",
                findIndicator(lowered, DtcCode.DIAG_GAMMA_DIURNAL, "lane-15pct"));

        // Disabling the rule via disabledRuleIds suppresses it even with lowered threshold!
        loweredCfg.disabledRuleIds = BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL;
        EvaluationResult disabledRes = SubsystemHealthEvaluator.evaluate(
                lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(),
                null, null, null, new EquipmentDiagnosticAdvisorRegistry(), registry, loweredCfg, NOW);
        assertNull("Disabled rule must not emit DIAG-GAMMA-DIURNAL",
                findIndicator(disabledRes, DtcCode.DIAG_GAMMA_DIURNAL, "lane-15pct"));

        // Out-of-range override (999.0) must clamp strictly to descriptor maxValue (80.0)
        SubsystemDiagnosticsConfig clampedCfg = new SubsystemDiagnosticsConfig();
        clampedCfg.ruleParameterOverridesJson =
                "{\"oscar.builtin.gamma.diurnal-oscillation\":{\"diurnalAmplitudeThresholdPct\":999.0}}";
        List<Map<String, Object>> descriptors = registry.listRuleDescriptors(clampedCfg);
        Map<String, Object> diurnalDesc = descriptors.stream()
                .filter(d -> BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL.equals(d.get("ruleId")))
                .findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> params = (List<Map<String, Object>>) diurnalDesc.get("parameters");
        Map<String, Object> ampParam = params.stream()
                .filter(p -> "diurnalAmplitudeThresholdPct".equals(p.get("name")))
                .findFirst().orElseThrow();
        assertEquals(20.0, ((Number) ampParam.get("defaultValue")).doubleValue(), 0.001);
        assertEquals(80.0, ((Number) ampParam.get("effectiveValue")).doubleValue(), 0.001);
        assertEquals(5.0, ((Number) ampParam.get("minValue")).doubleValue(), 0.001);
        assertEquals(80.0, ((Number) ampParam.get("maxValue")).doubleValue(), 0.001);

        // Malformed JSON override must never throw and must report parameterOverridesValid=false in support summary
        SubsystemDiagnosticsConfig badJsonCfg = new SubsystemDiagnosticsConfig();
        badJsonCfg.ruleParameterOverridesJson = "{not valid json";
        assertFalse(badJsonCfg.isRuleParameterOverridesValid());
        EvaluationResult resilient = SubsystemHealthEvaluator.evaluate(
                lanes, Map.of(), List.of(), List.of(), List.of(), Map.of(),
                null, null, null, new EquipmentDiagnosticAdvisorRegistry(), registry, badJsonCfg, NOW);
        assertNotNull(resilient);
        Map<String, Object> supportSummary = registry.buildSupportBundleSummary(badJsonCfg);
        assertEquals(Boolean.FALSE, supportSummary.get("parameterOverridesValid"));
        assertEquals(20, supportSummary.get("totalRegistered"));

        List<Map<String, Object>> defaultDescriptors = registry.listRuleDescriptors(new SubsystemDiagnosticsConfig());
        assertEquals(20, defaultDescriptors.size());
        assertEquals(Boolean.TRUE, defaultDescriptors.get(0).get("builtIn"));
        assertFalse("JSON contract uses camelCase 'builtIn', never lowercase 'builtin'", defaultDescriptors.get(0).containsKey("builtin"));
    }

    @Test
    public void serviceLoaderDiscoversExternalAssessmentRuleFromMetaInfServices() throws Exception {
        Path pluginDir = tempFolder.newFolder("rule-plugin-cp").toPath();
        Path serviceFile = pluginDir.resolve(
                "META-INF/services/com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule");
        Files.createDirectories(serviceFile.getParent());
        Files.writeString(serviceFile, ServiceLoadedHarmonicRule.class.getName() + "\n", StandardCharsets.UTF_8);

        try (URLClassLoader cl = new URLClassLoader(
                new URL[]{pluginDir.toUri().toURL()},
                SubsystemAssessmentRuleSpiTest.class.getClassLoader())) {
            List<SubsystemAssessmentRule> loaded = SubsystemAssessmentRegistry.defaultRules(cl);
            assertEquals("Expected 20 built-ins + 1 ServiceLoader plugin", 21, loaded.size());
            assertTrue(loaded.stream().anyMatch(r -> ServiceLoadedHarmonicRule.RULE_ID.equals(r.ruleId())));
        }
    }

    private static List<LaneHourRollup> buildDiurnalSeries(
            String uid, String label, String family, double baseGamma, double peakGamma
    ) {
        long endHour = NOW.getEpochSecond();
        List<LaneHourRollup> list = new ArrayList<>();
        double delta = peakGamma - baseGamma;
        for (int h = 120; h >= 0; h--) {
            long ts = endHour - (h * 3600L);
            int hr = Instant.ofEpochSecond(ts).atZone(ZoneOffset.UTC).getHour();
            boolean afternoon = (hr >= 14 && hr <= 17);
            double g = afternoon ? peakGamma : baseGamma;
            double baseCh = baseGamma / 4.0;
            LaneHourRollup r = new LaneHourRollup();
            r.bucketHourEpochSec = ts;
            r.bucketHourUtc = SubsystemHealthModels.hourIso(ts);
            r.laneUid = uid;
            r.laneLabel = label;
            r.equipmentFamily = family;
            r.gammaSampleCount = 3600;
            r.gammaBgMean = g;
            r.gammaBgP50 = g;
            r.gammaBgP95 = g * 1.03;
            r.gammaBgMin = g * 0.97;
            r.gammaBgMax = g * 1.04;
            r.gammaFanoRatio = 1.05;
            // Sun-facing pillar (g2 & g4) warms during afternoon peak (distinct from concerted 4-channel rainout)
            r.gammaChannelMeans = afternoon
                    ? new double[]{baseCh, baseCh + delta / 2.0, baseCh, baseCh + delta / 2.0}
                    : new double[]{baseCh, baseCh, baseCh, baseCh};
            r.neutronSampleCount = 3600;
            r.neutronBgMean = 1.4;
            list.add(r);
        }
        return list;
    }

    private static DiagnosticIndicator findIndicator(EvaluationResult res, DtcCode code, String targetUid) {
        for (DiagnosticIndicator ind : res.indicators()) {
            if (code.code().equals(ind.dtcCode) && targetUid.equals(ind.targetUid)) {
                return ind;
            }
        }
        return null;
    }
}
