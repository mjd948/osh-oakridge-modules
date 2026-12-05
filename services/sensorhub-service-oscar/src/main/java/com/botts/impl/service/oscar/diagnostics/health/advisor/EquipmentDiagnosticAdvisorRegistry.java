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

package com.botts.impl.service.oscar.diagnostics.health.advisor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;

/**
 * Registry of Layer 2 {@link EquipmentDiagnosticAdvisor} plugins combining OSCAR's built-in
 * modular advisors with any external advisors discovered via {@link ServiceLoader}.
 */
public final class EquipmentDiagnosticAdvisorRegistry {

    public static final Set<String> BUILTIN_ADVISOR_IDS = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            RapiscanDiagnosticAdvisor.ADVISOR_ID,
            AspectDiagnosticAdvisor.ADVISOR_ID,
            MobileSpectroscopicDiagnosticAdvisor.ADVISOR_ID,
            CameraAndOcrDiagnosticAdvisor.ADVISOR_ID,
            HostAndUpsDiagnosticAdvisor.ADVISOR_ID,
            GenericEquipmentDiagnosticAdvisor.ADVISOR_ID
    )));

    private final List<EquipmentDiagnosticAdvisor> advisors;
    private final GenericEquipmentDiagnosticAdvisor fallbackAdvisor;
    private final Set<String> extensionAdvisorIds;

    public EquipmentDiagnosticAdvisorRegistry() {
        this(defaultAdvisors(EquipmentDiagnosticAdvisorRegistry.class.getClassLoader()), Set.of());
    }

    public EquipmentDiagnosticAdvisorRegistry(List<EquipmentDiagnosticAdvisor> customAdvisors) {
        this(customAdvisors, Set.of());
    }

    public EquipmentDiagnosticAdvisorRegistry(
            List<EquipmentDiagnosticAdvisor> customAdvisors,
            Set<String> extensionAdvisorIds
    ) {
        this.fallbackAdvisor = new GenericEquipmentDiagnosticAdvisor();
        Map<String, EquipmentDiagnosticAdvisor> byId = new LinkedHashMap<>();
        if (customAdvisors != null) {
            for (EquipmentDiagnosticAdvisor advisor : customAdvisors) {
                if (advisor != null && advisor.advisorId() != null && !advisor.advisorId().isBlank()) {
                    byId.put(advisor.advisorId().trim(), advisor);
                }
            }
        }
        byId.putIfAbsent(GenericEquipmentDiagnosticAdvisor.ADVISOR_ID, fallbackAdvisor);
        List<EquipmentDiagnosticAdvisor> sorted = new ArrayList<>(byId.values());
        sorted.sort(Comparator.comparingInt(EquipmentDiagnosticAdvisor::priority)
                .thenComparing(EquipmentDiagnosticAdvisor::advisorId));
        this.advisors = List.copyOf(sorted);
        if (extensionAdvisorIds == null || extensionAdvisorIds.isEmpty()) {
            this.extensionAdvisorIds = Set.of();
        } else {
            Set<String> ext = new LinkedHashSet<>();
            for (String id : extensionAdvisorIds) {
                if (id != null && !id.isBlank()) {
                    ext.add(id.trim());
                }
            }
            this.extensionAdvisorIds = Collections.unmodifiableSet(ext);
        }
    }

    /**
     * Builds a registry combining OSCAR's default advisors (6 built-in + classpath SPI advisors)
     * with custom runtime-extension {@link EquipmentDiagnosticAdvisor} instances, marking those
     * uploaded advisors explicitly as {@code builtIn = false}, {@code source = "extension"}.
     */
    public static EquipmentDiagnosticAdvisorRegistry withExtensionAdvisors(
            List<EquipmentDiagnosticAdvisor> extensionAdvisors
    ) {
        List<EquipmentDiagnosticAdvisor> combined = new ArrayList<>(
                defaultAdvisors(EquipmentDiagnosticAdvisorRegistry.class.getClassLoader()));
        Set<String> extIds = new LinkedHashSet<>();
        if (extensionAdvisors != null) {
            for (EquipmentDiagnosticAdvisor advisor : extensionAdvisors) {
                if (advisor != null && advisor.advisorId() != null && !advisor.advisorId().isBlank()) {
                    combined.add(advisor);
                    extIds.add(advisor.advisorId().trim());
                }
            }
        }
        return new EquipmentDiagnosticAdvisorRegistry(combined, extIds);
    }

    public boolean isBuiltinAdvisor(EquipmentDiagnosticAdvisor advisor) {
        if (advisor == null || advisor.advisorId() == null) {
            return false;
        }
        String id = advisor.advisorId().trim();
        return !extensionAdvisorIds.contains(id) && BUILTIN_ADVISOR_IDS.contains(id);
    }

    public static List<EquipmentDiagnosticAdvisor> defaultAdvisors(ClassLoader classLoader) {
        Map<String, EquipmentDiagnosticAdvisor> byId = new LinkedHashMap<>();
        registerBuiltin(byId, new RapiscanDiagnosticAdvisor());
        registerBuiltin(byId, new AspectDiagnosticAdvisor());
        registerBuiltin(byId, new MobileSpectroscopicDiagnosticAdvisor());
        registerBuiltin(byId, new CameraAndOcrDiagnosticAdvisor());
        registerBuiltin(byId, new HostAndUpsDiagnosticAdvisor());
        registerBuiltin(byId, new GenericEquipmentDiagnosticAdvisor());

        try {
            ServiceLoader<EquipmentDiagnosticAdvisor> loader = classLoader != null
                    ? ServiceLoader.load(EquipmentDiagnosticAdvisor.class, classLoader)
                    : ServiceLoader.load(EquipmentDiagnosticAdvisor.class);
            for (EquipmentDiagnosticAdvisor plugin : loader) {
                if (plugin != null && plugin.advisorId() != null && !plugin.advisorId().isBlank()) {
                    byId.put(plugin.advisorId(), plugin);
                }
            }
        } catch (Throwable ignored) {
            // External SPI misconfiguration must never break built-in diagnostics.
        }
        return new ArrayList<>(byId.values());
    }

    private static void registerBuiltin(Map<String, EquipmentDiagnosticAdvisor> map, EquipmentDiagnosticAdvisor adv) {
        map.put(adv.advisorId(), adv);
    }

    public List<EquipmentDiagnosticAdvisor> advisors() {
        return advisors;
    }

    public AdvisorGuidance advise(DiagnosticContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        EquipmentProfile profile = ctx.profile();
        for (EquipmentDiagnosticAdvisor advisor : advisors) {
            try {
                if (advisor.supports(profile)) {
                    Optional<AdvisorGuidance> guidance = advisor.advise(ctx);
                    if (guidance != null && guidance.isPresent()) {
                        return guidance.get();
                    }
                }
            } catch (RuntimeException ignored) {
                // Isolate buggy external advisors and continue to lower-priority fallback.
            }
        }
        return fallbackAdvisor.advise(ctx).orElseGet(() -> new AdvisorGuidance(
                GenericEquipmentDiagnosticAdvisor.ADVISOR_ID,
                "Subsystem telemetry deviated from nominal baselines.",
                List.of("Possible equipment drift or operational anomaly"),
                List.of("Inspect subsystem telemetry trends and follow site maintenance procedures."),
                null,
                List.of("GENERIC-DIAGNOSTIC")
        ));
    }

    public List<Map<String, Object>> toDescriptorList() {
        List<Map<String, Object>> out = new ArrayList<>(advisors.size());
        for (EquipmentDiagnosticAdvisor advisor : advisors) {
            boolean builtin = isBuiltinAdvisor(advisor);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("advisorId", advisor.advisorId());
            m.put("displayName", advisor.displayName());
            m.put("supportedFamilies", advisor.supportedFamilies() != null ? advisor.supportedFamilies() : List.of());
            m.put("priority", advisor.priority());
            m.put("builtIn", builtin);
            m.put("source", builtin ? "builtin" : "extension");
            out.add(m);
        }
        return out;
    }
}
