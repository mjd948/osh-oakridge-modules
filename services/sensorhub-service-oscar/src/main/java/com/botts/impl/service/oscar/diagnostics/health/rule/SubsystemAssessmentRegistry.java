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

package com.botts.impl.service.oscar.diagnostics.health.rule;

import com.botts.impl.service.oscar.diagnostics.health.SubsystemDiagnosticsConfig;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneMonthSeasonalSummary;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;

/**
 * Registry of Layer 1 {@link SubsystemAssessmentRule} plugins combining OSCAR's 20 built-in
 * calibrated rules ({@code priority = 100}) with external rules discovered via
 * {@link ServiceLoader}.
 *
 * <p>Resolution semantics:
 * <ul>
 *   <li>Rules listed in {@link SubsystemDiagnosticsConfig#disabledRuleIds} are skipped.</li>
 *   <li>Within each {@link DtcCode} group, enabled rules execute in ascending {@link SubsystemAssessmentRule#priority()}
 *       order; an external rule with {@code priority < 100} overrides built-in rules for every target
 *       matching {@link SubsystemAssessmentRule#supports(EquipmentProfile)}, while distinct rules targeting
 *       different equipment families coexist cleanly.</li>
 *   <li>External plugin exceptions are isolated so misconfigured or faulty third-party rules never
 *       disrupt OSCAR's built-in subsystem diagnostics.</li>
 * </ul>
 */
public final class SubsystemAssessmentRegistry {

    public static final Set<String> BUILTIN_RULE_IDS = buildBuiltinRuleIds();

    private final List<SubsystemAssessmentRule> rules;
    private final Map<String, SubsystemAssessmentRule> rulesById;
    private final Set<String> extensionRuleIds;

    private static Set<String> buildBuiltinRuleIds() {
        Set<String> ids = new LinkedHashSet<>();
        for (SubsystemAssessmentRule r : BuiltinSubsystemAssessmentRules.createAll()) {
            ids.add(r.ruleId().trim());
        }
        return Collections.unmodifiableSet(ids);
    }

    public SubsystemAssessmentRegistry() {
        this(defaultRules(SubsystemAssessmentRegistry.class.getClassLoader()), Set.of());
    }

    public SubsystemAssessmentRegistry(List<SubsystemAssessmentRule> customRules) {
        this(customRules, Set.of());
    }

    public SubsystemAssessmentRegistry(List<SubsystemAssessmentRule> customRules, Set<String> extensionRuleIds) {
        Map<String, SubsystemAssessmentRule> byId = new LinkedHashMap<>();
        if (customRules != null) {
            for (SubsystemAssessmentRule rule : customRules) {
                if (isValidRule(rule)) {
                    byId.put(rule.ruleId().trim(), rule);
                }
            }
        }
        List<SubsystemAssessmentRule> sorted = new ArrayList<>(byId.values());
        sorted.sort(Comparator.comparingInt(SubsystemAssessmentRule::priority)
                .thenComparing(r -> r.targetDtc().code())
                .thenComparing(SubsystemAssessmentRule::ruleId));
        this.rules = List.copyOf(sorted);
        Map<String, SubsystemAssessmentRule> indexed = new LinkedHashMap<>(sorted.size());
        for (SubsystemAssessmentRule r : sorted) {
            indexed.put(r.ruleId().trim(), r);
        }
        this.rulesById = Collections.unmodifiableMap(indexed);
        if (extensionRuleIds == null || extensionRuleIds.isEmpty()) {
            this.extensionRuleIds = Set.of();
        } else {
            Set<String> ext = new LinkedHashSet<>();
            for (String id : extensionRuleIds) {
                if (id != null && !id.isBlank()) {
                    ext.add(id.trim());
                }
            }
            this.extensionRuleIds = Collections.unmodifiableSet(ext);
        }
    }

    /**
     * Builds a registry combining OSCAR's default rules (20 built-in + classpath SPI rules)
     * with custom runtime-extension {@link SubsystemAssessmentRule} instances, marking those
     * uploaded rules explicitly as {@code builtIn = false}, {@code source = "extension"}.
     */
    public static SubsystemAssessmentRegistry withExtensionRules(List<SubsystemAssessmentRule> extensionRules) {
        List<SubsystemAssessmentRule> combined = new ArrayList<>(
                defaultRules(SubsystemAssessmentRegistry.class.getClassLoader()));
        Set<String> extIds = new LinkedHashSet<>();
        if (extensionRules != null) {
            for (SubsystemAssessmentRule r : extensionRules) {
                if (isValidRule(r)) {
                    combined.add(r);
                    extIds.add(r.ruleId().trim());
                }
            }
        }
        return new SubsystemAssessmentRegistry(combined, extIds);
    }

    public SubsystemAssessmentRule findRuleById(String ruleId) {
        if (ruleId == null || ruleId.isBlank()) {
            return null;
        }
        return rulesById.get(ruleId.trim());
    }

    public boolean isBuiltinRule(SubsystemAssessmentRule rule) {
        if (rule == null || rule.ruleId() == null) {
            return false;
        }
        String id = rule.ruleId().trim();
        return !extensionRuleIds.contains(id) && id.startsWith(BuiltinSubsystemAssessmentRules.BUILTIN_PREFIX);
    }

    /**
     * Convenience factory returning a registry containing all built-in + ServiceLoader rules
     * plus the given additional custom rules (useful for programmatic registration and tests).
     */
    public static SubsystemAssessmentRegistry withExtraRules(SubsystemAssessmentRule... extraRules) {
        List<SubsystemAssessmentRule> combined = new ArrayList<>(
                defaultRules(SubsystemAssessmentRegistry.class.getClassLoader()));
        if (extraRules != null) {
            for (SubsystemAssessmentRule r : extraRules) {
                if (isValidRule(r)) {
                    combined.add(r);
                }
            }
        }
        return new SubsystemAssessmentRegistry(combined);
    }

    public static List<SubsystemAssessmentRule> defaultRules(ClassLoader classLoader) {
        Map<String, SubsystemAssessmentRule> byId = new LinkedHashMap<>();
        for (SubsystemAssessmentRule builtin : BuiltinSubsystemAssessmentRules.createAll()) {
            byId.put(builtin.ruleId(), builtin);
        }
        try {
            ServiceLoader<SubsystemAssessmentRule> loader = classLoader != null
                    ? ServiceLoader.load(SubsystemAssessmentRule.class, classLoader)
                    : ServiceLoader.load(SubsystemAssessmentRule.class);
            for (SubsystemAssessmentRule plugin : loader) {
                if (isValidRule(plugin)) {
                    byId.put(plugin.ruleId().trim(), plugin);
                }
            }
        } catch (Throwable ignored) {
            // External SPI misconfiguration must never break built-in diagnostics.
        }
        return new ArrayList<>(byId.values());
    }

    private static boolean isValidRule(SubsystemAssessmentRule rule) {
        return rule != null
                && rule.ruleId() != null
                && !rule.ruleId().isBlank()
                && rule.targetDtc() != null;
    }

    public List<SubsystemAssessmentRule> rules() {
        return rules;
    }

    /**
     * Executes all enabled rules against the immutable {@link AssessmentContext}, applying
     * per-{@code (targetDtc, EquipmentProfile)} priority override resolution and stamping
     * {@code ruleId}/{@code ruleVersion} provenance on every emitted {@link TriggeredAssessment}.
     */
    public Map<String, TriggeredAssessment> evaluateAll(
            AssessmentContext ctx,
            SubsystemDiagnosticsConfig config
    ) {
        Objects.requireNonNull(ctx, "ctx");
        SubsystemDiagnosticsConfig cfg = config != null ? config : ctx.config();
        Set<String> disabled = cfg.parseDisabledRuleIds();

        Map<DtcCode, List<SubsystemAssessmentRule>> enabledByDtc = new EnumMap<>(DtcCode.class);
        for (SubsystemAssessmentRule rule : rules) {
            if (disabled.contains(rule.ruleId().trim().toLowerCase(Locale.ROOT))) {
                continue;
            }
            enabledByDtc.computeIfAbsent(rule.targetDtc(), k -> new ArrayList<>()).add(rule);
        }

        // Prebuild known target equipment profiles for deterministic priority resolution
        Map<String, EquipmentProfile> knownTargetProfiles = buildKnownTargetProfiles(ctx);

        Map<String, TriggeredAssessment> triggered = new LinkedHashMap<>();
        Map<String, Integer> winningPriorityByKey = new HashMap<>();

        for (Map.Entry<DtcCode, List<SubsystemAssessmentRule>> entry : enabledByDtc.entrySet()) {
            DtcCode dtc = entry.getKey();
            List<SubsystemAssessmentRule> dtcRules = entry.getValue();
            if (dtcRules.isEmpty()) {
                continue;
            }

            // Fast path: single enabled rule for this DTC (default zero-overhead case)
            if (dtcRules.size() == 1) {
                SubsystemAssessmentRule single = dtcRules.get(0);
                runRuleSafe(single, ctx, null, null, triggered, winningPriorityByKey);
                continue;
            }

            // Compute winning (lowest numeric) priority per known target for this DTC
            Map<String, Integer> winningPriorityByTarget = new HashMap<>();
            for (Map.Entry<String, EquipmentProfile> targetEntry : knownTargetProfiles.entrySet()) {
                String targetUid = targetEntry.getKey();
                EquipmentProfile profile = targetEntry.getValue();
                for (SubsystemAssessmentRule candidate : dtcRules) {
                    if (safeSupports(candidate, profile)) {
                        winningPriorityByTarget.merge(targetUid, candidate.priority(), Math::min);
                    }
                }
            }

            for (SubsystemAssessmentRule rule : dtcRules) {
                // Skip completely shadowed lower-priority rules when every known target they support
                // is already claimed by a strictly higher-priority rule for this same DTC.
                if (isCompletelyShadowed(rule, dtcRules, knownTargetProfiles, winningPriorityByTarget)) {
                    continue;
                }
                runRuleSafe(rule, ctx, dtcRules, knownTargetProfiles, triggered, winningPriorityByKey);
            }
        }
        return triggered;
    }

    /**
     * Re-evaluates a single registered rule identified by {@code ruleId} against the given
     * {@link AssessmentContext} and returns the winning {@link TriggeredAssessment} matching
     * {@code targetKey} ({@code dtcCode + "|" + targetUid}), if any. Used to verify whether a
     * previously {@code RESOLVED} indicator re-triggers strictly on post-{@code resolvedAt} data
     * without re-running unrelated rules.
     */
    public Optional<TriggeredAssessment> evaluateRuleForKey(
            String ruleId,
            String targetKey,
            AssessmentContext ctx,
            SubsystemDiagnosticsConfig config
    ) {
        if (ruleId == null || ruleId.isBlank() || targetKey == null || targetKey.isBlank() || ctx == null) {
            return Optional.empty();
        }
        SubsystemAssessmentRule rule = rulesById.get(ruleId.trim());
        if (rule == null) {
            return Optional.empty();
        }
        SubsystemDiagnosticsConfig cfg = config != null ? config : ctx.config();
        Set<String> disabled = cfg.parseDisabledRuleIds();
        if (disabled.contains(rule.ruleId().trim().toLowerCase(Locale.ROOT))) {
            return Optional.empty();
        }
        List<TriggeredAssessment> results;
        try {
            results = rule.evaluate(ctx);
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
        if (results == null || results.isEmpty()) {
            return Optional.empty();
        }
        Map<String, EquipmentProfile> knownTargetProfiles = null;
        String fallbackVersion = (rule.version() != null && !rule.version().isBlank()) ? rule.version().trim() : "1.0.0";
        TriggeredAssessment best = null;
        for (TriggeredAssessment raw : results) {
            if (raw == null || raw.code() == null || raw.targetUid() == null || raw.targetUid().isBlank()) {
                continue;
            }
            if (!targetKey.equals(raw.key())) {
                continue;
            }
            if (knownTargetProfiles == null) {
                knownTargetProfiles = buildKnownTargetProfiles(ctx);
            }
            EquipmentProfile targetProfile = knownTargetProfiles.containsKey(raw.targetUid())
                    ? knownTargetProfiles.get(raw.targetUid())
                    : buildProfileFromAssessment(raw);
            if (!safeSupports(rule, targetProfile)) {
                continue;
            }
            TriggeredAssessment stamped = raw.withRuleProvenance(rule.ruleId().trim(), fallbackVersion);
            if (best == null || stamped.severity().rank() > best.severity().rank()) {
                best = stamped;
            }
        }
        return Optional.ofNullable(best);
    }

    private void runRuleSafe(
            SubsystemAssessmentRule rule,
            AssessmentContext ctx,
            List<SubsystemAssessmentRule> siblingRulesForDtc,
            Map<String, EquipmentProfile> knownTargetProfiles,
            Map<String, TriggeredAssessment> triggered,
            Map<String, Integer> winningPriorityByKey
    ) {
        List<TriggeredAssessment> results;
        try {
            results = rule.evaluate(ctx);
        } catch (RuntimeException ignored) {
            // Isolate faulty external rule plugins from built-in diagnostics.
            return;
        }
        if (results == null || results.isEmpty()) {
            return;
        }
        String fallbackVersion = (rule.version() != null && !rule.version().isBlank()) ? rule.version().trim() : "1.0.0";
        for (TriggeredAssessment raw : results) {
            if (raw == null || raw.code() == null || raw.targetUid() == null || raw.targetUid().isBlank()) {
                continue;
            }
            EquipmentProfile targetProfile = (knownTargetProfiles != null && knownTargetProfiles.containsKey(raw.targetUid()))
                    ? knownTargetProfiles.get(raw.targetUid())
                    : buildProfileFromAssessment(raw);

            // Guard against a rule emitting for an equipment family it does not support
            if (!safeSupports(rule, targetProfile)) {
                continue;
            }
            // If another enabled rule for the same targetDtc has strictly higher priority (lower int)
            // and supports this target's EquipmentProfile, drop this lower-priority finding.
            if (siblingRulesForDtc != null && isShadowedForProfile(rule, siblingRulesForDtc, targetProfile)) {
                continue;
            }

            TriggeredAssessment stamped = raw.withRuleProvenance(rule.ruleId().trim(), fallbackVersion);
            String key = stamped.key();
            Integer existingPrio = winningPriorityByKey.get(key);
            if (existingPrio == null || rule.priority() < existingPrio) {
                triggered.put(key, stamped);
                winningPriorityByKey.put(key, rule.priority());
            } else if (rule.priority() == existingPrio) {
                TriggeredAssessment prev = triggered.get(key);
                if (prev == null || stamped.severity().rank() > prev.severity().rank()) {
                    triggered.put(key, stamped);
                }
            }
        }
    }

    private static boolean isCompletelyShadowed(
            SubsystemAssessmentRule rule,
            List<SubsystemAssessmentRule> dtcRules,
            Map<String, EquipmentProfile> knownTargetProfiles,
            Map<String, Integer> winningPriorityByTarget
    ) {
        if (knownTargetProfiles.isEmpty()) {
            return false;
        }
        boolean matchedAnyTarget = false;
        for (Map.Entry<String, EquipmentProfile> e : knownTargetProfiles.entrySet()) {
            if (safeSupports(rule, e.getValue())) {
                matchedAnyTarget = true;
                Integer winPrio = winningPriorityByTarget.get(e.getKey());
                if (winPrio == null || rule.priority() <= winPrio) {
                    return false;
                }
            }
        }
        // Only skip when we confirmed every supported known target is shadowed by a higher-priority rule
        return matchedAnyTarget && hasStrictlyHigherPriorityRule(rule, dtcRules);
    }

    private static boolean hasStrictlyHigherPriorityRule(
            SubsystemAssessmentRule rule,
            List<SubsystemAssessmentRule> dtcRules
    ) {
        for (SubsystemAssessmentRule other : dtcRules) {
            if (other != rule && other.priority() < rule.priority()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isShadowedForProfile(
            SubsystemAssessmentRule rule,
            List<SubsystemAssessmentRule> dtcRules,
            EquipmentProfile profile
    ) {
        for (SubsystemAssessmentRule other : dtcRules) {
            if (other != rule && other.priority() < rule.priority() && safeSupports(other, profile)) {
                return true;
            }
        }
        return false;
    }

    private static boolean safeSupports(SubsystemAssessmentRule rule, EquipmentProfile profile) {
        try {
            return rule.supports(profile);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static Map<String, EquipmentProfile> buildKnownTargetProfiles(AssessmentContext ctx) {
        Map<String, EquipmentProfile> profiles = new LinkedHashMap<>();
        for (Map.Entry<String, List<LaneHourRollup>> e : ctx.laneRollupsByUid().entrySet()) {
            List<LaneHourRollup> list = e.getValue();
            if (list == null || list.isEmpty()) continue;
            LaneHourRollup latest = list.get(list.size() - 1);
            String family = (latest.equipmentFamily != null && !latest.equipmentFamily.isBlank())
                    ? latest.equipmentFamily : "GENERIC_RPM";
            String label = (latest.laneLabel != null && !latest.laneLabel.isBlank())
                    ? latest.laneLabel : e.getKey();
            profiles.put(e.getKey(), new EquipmentProfile(
                    family, latest.driverModel, latest.driverModel, "PORTAL_GAMMA", e.getKey(), label));
        }
        for (Map.Entry<String, List<LaneMonthSeasonalSummary>> e : ctx.laneMonthlySeasonalSummariesByUid().entrySet()) {
            if (profiles.containsKey(e.getKey())) continue;
            List<LaneMonthSeasonalSummary> list = e.getValue();
            if (list == null || list.isEmpty()) continue;
            LaneMonthSeasonalSummary latest = list.get(list.size() - 1);
            String family = (latest.equipmentFamily() != null && !latest.equipmentFamily().isBlank())
                    ? latest.equipmentFamily() : "GENERIC_RPM";
            String label = (latest.laneLabel() != null && !latest.laneLabel().isBlank())
                    ? latest.laneLabel() : e.getKey();
            profiles.put(e.getKey(), new EquipmentProfile(
                    family, latest.driverModel(), latest.driverModel(), "PORTAL_GAMMA", e.getKey(), label));
        }
        for (Map.Entry<String, List<MobileHourRollup>> e : ctx.mobileRollupsByUid().entrySet()) {
            List<MobileHourRollup> list = e.getValue();
            if (list == null || list.isEmpty()) continue;
            MobileHourRollup latest = list.get(list.size() - 1);
            String family = (latest.equipmentFamily != null && !latest.equipmentFamily.isBlank())
                    ? latest.equipmentFamily : "MOBILE_SPECTROSCOPIC";
            String label = (latest.label != null && !latest.label.isBlank())
                    ? latest.label : e.getKey();
            profiles.put(e.getKey(), new EquipmentProfile(
                    family, latest.deviceModel, latest.deviceModel, "MOBILE", e.getKey(), label));
        }
        profiles.put("site:weather", new EquipmentProfile("GENERIC_RPM", null, null, "PORTAL_GAMMA", "site:weather", "Site Weather"));
        profiles.put("site:power", new EquipmentProfile("GENERIC_RPM", null, null, "PORTAL_TAMPER", "site:power", "Site AC Power"));
        profiles.put("site:network", new EquipmentProfile("NETWORK_SWITCH", "host-network", "host-network", "NETWORK", "site:network", "Site Network"));
        profiles.put("host:server", new EquipmentProfile("HOST_SERVER", null, null, "HOST", "host:server", "OSCAR Host Server"));
        profiles.put("host:ups", new EquipmentProfile("UPS_POWER", null, null, "UPS", "host:ups", "Host UPS"));
        return profiles;
    }

    private static EquipmentProfile buildProfileFromAssessment(TriggeredAssessment ta) {
        return new EquipmentProfile(
                ta.equipmentFamily() != null ? ta.equipmentFamily() : "GENERIC_RPM",
                ta.driverModel(),
                ta.driverModel(),
                ta.code().subsystemType().name(),
                ta.targetUid(),
                ta.targetLabel()
        );
    }

    /**
     * Returns full rule metadata including runtime enabled state and resolved parameter
     * {@code defaultValue}, {@code effectiveValue}, {@code minValue}, {@code maxValue},
     * {@code unit}, and {@code description} for {@code GET /sensorhub/oscar/diagnostics/rules}.
     */
    public List<Map<String, Object>> listRuleDescriptors(SubsystemDiagnosticsConfig config) {
        SubsystemDiagnosticsConfig cfg = config != null ? config : new SubsystemDiagnosticsConfig();
        Set<String> disabled = cfg.parseDisabledRuleIds();
        Map<String, Map<String, Object>> overrides = cfg.parseRuleParameterOverrides();

        List<Map<String, Object>> out = new ArrayList<>(rules.size());
        for (SubsystemAssessmentRule rule : rules) {
            boolean enabled = !disabled.contains(rule.ruleId().trim().toLowerCase(Locale.ROOT));
            boolean builtin = isBuiltinRule(rule);

            List<Map<String, Object>> paramMaps = new ArrayList<>();
            List<RuleParameterDescriptor> descriptors = rule.parameterDescriptors();
            if (descriptors != null) {
                for (RuleParameterDescriptor p : descriptors) {
                    if (p == null) continue;
                    Object effectiveVal = resolveEffectiveParameterValue(rule.ruleId(), p, cfg, overrides);
                    paramMaps.add(p.toMap(effectiveVal));
                }
            }

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ruleId", rule.ruleId());
            m.put("version", rule.version() != null ? rule.version() : "1.0.0");
            m.put("displayName", rule.displayName() != null ? rule.displayName() : rule.ruleId());
            m.put("description", rule.description() != null ? rule.description() : "");
            m.put("targetDtc", rule.targetDtc().code());
            m.put("domain", rule.targetDtc().domain().name());
            m.put("subsystemType", rule.targetDtc().subsystemType().name());
            m.put("priority", rule.priority());
            m.put("builtIn", builtin);
            m.put("source", builtin ? "builtin" : "extension");
            m.put("enabled", enabled);
            m.put("supportedFamilies", rule.supportedFamilies() != null ? rule.supportedFamilies() : List.of("*"));
            m.put("parameters", paramMaps);
            out.add(m);
        }
        return out;
    }

    /**
     * Builds a compact, secret-free rule &amp; override summary for {@code SupportBundleHandler}.
     */
    public Map<String, Object> buildSupportBundleSummary(SubsystemDiagnosticsConfig config) {
        SubsystemDiagnosticsConfig cfg = config != null ? config : new SubsystemDiagnosticsConfig();
        Set<String> disabled = cfg.parseDisabledRuleIds();
        Map<String, Map<String, Object>> overrides = cfg.parseRuleParameterOverrides();

        int enabledCount = 0;
        int disabledCount = 0;
        int externalCount = 0;
        Set<String> disabledIds = new LinkedHashSet<>();
        Set<String> overriddenRuleIds = new LinkedHashSet<>();

        for (SubsystemAssessmentRule rule : rules) {
            boolean isDisabled = disabled.contains(rule.ruleId().trim().toLowerCase(Locale.ROOT));
            if (isDisabled) {
                disabledCount++;
                disabledIds.add(rule.ruleId());
            } else {
                enabledCount++;
            }
            if (!isBuiltinRule(rule)) {
                externalCount++;
            }
            List<RuleParameterDescriptor> descriptors = rule.parameterDescriptors();
            if (descriptors != null) {
                for (RuleParameterDescriptor p : descriptors) {
                    if (p == null) continue;
                    Object eff = resolveEffectiveParameterValue(rule.ruleId(), p, cfg, overrides);
                    if (!Objects.equals(eff, p.defaultValue())) {
                        overriddenRuleIds.add(rule.ruleId());
                    }
                }
            }
        }

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("totalRegistered", rules.size());
        m.put("enabledCount", enabledCount);
        m.put("disabledCount", disabledCount);
        m.put("externalRuleCount", externalCount);
        m.put("disabledRuleIds", new ArrayList<>(disabledIds));
        m.put("overriddenRuleCount", overriddenRuleIds.size());
        m.put("overriddenRuleIds", new ArrayList<>(overriddenRuleIds));
        m.put("parameterOverridesValid", cfg.isRuleParameterOverridesValid());
        return m;
    }

    static Object resolveEffectiveParameterValue(
            String ruleId,
            RuleParameterDescriptor param,
            SubsystemDiagnosticsConfig cfg,
            Map<String, Map<String, Object>> overrides
    ) {
        if (RuleParameterDescriptor.TYPE_BOOLEAN.equals(param.type())) {
            boolean def = param.defaultValue() instanceof Boolean b && b;
            return AssessmentContext.resolveBoolean(overrides, ruleId, param.name(), def);
        }
        if (RuleParameterDescriptor.TYPE_INT.equals(param.type())) {
            int def = param.defaultValue() instanceof Number n ? n.intValue() : 0;
            int min = param.minValue() != null ? param.minValue().intValue() : Integer.MIN_VALUE;
            int max = param.maxValue() != null ? param.maxValue().intValue() : Integer.MAX_VALUE;
            return AssessmentContext.resolveInt(overrides, ruleId, param.name(), def, min, max);
        }
        double def = resolveTypedConfigDefault(ruleId, param, cfg);
        double min = param.minValue() != null ? param.minValue() : -Double.MAX_VALUE;
        double max = param.maxValue() != null ? param.maxValue() : Double.MAX_VALUE;
        return AssessmentContext.resolveDouble(overrides, ruleId, param.name(), def, min, max);
    }

    private static double resolveTypedConfigDefault(
            String ruleId,
            RuleParameterDescriptor param,
            SubsystemDiagnosticsConfig cfg
    ) {
        if (BuiltinSubsystemAssessmentRules.RULE_GAMMA_DIURNAL.equals(ruleId)
                && "diurnalAmplitudeThresholdPct".equals(param.name())) {
            return cfg.effectiveDiurnalAmplitudeThresholdPct();
        }
        if (BuiltinSubsystemAssessmentRules.RULE_GAMMA_ALIGNMENT.equals(ruleId)
                && "gammaAlignmentDivergencePct".equals(param.name())) {
            return cfg.effectiveGammaAlignmentDivergencePct();
        }
        if (BuiltinSubsystemAssessmentRules.RULE_OCC_SPEED_ANOMALY.equals(ruleId)
                && "modalSpeedThresholdKph".equals(param.name())) {
            return cfg.effectiveModalSpeedThresholdKph();
        }
        if (BuiltinSubsystemAssessmentRules.RULE_OCC_SPEED_ANOMALY.equals(ruleId)
                && "gammaAlarmRateThresholdPct".equals(param.name())) {
            return cfg.effectiveGammaAlarmRateThresholdPct();
        }
        return param.defaultValue() instanceof Number n ? n.doubleValue() : 0.0;
    }
}
