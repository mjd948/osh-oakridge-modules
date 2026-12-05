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

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Built-in Layer 2 diagnostic advisor for mobile spectroscopic detectors
 * (RS-350 backpack, Kromek D5/D3S handheld, MDS mobile systems).
 */
public final class MobileSpectroscopicDiagnosticAdvisor implements EquipmentDiagnosticAdvisor {

    public static final String ADVISOR_ID = "mobile-spectroscopic";

    @Override
    public String advisorId() {
        return ADVISOR_ID;
    }

    @Override
    public String displayName() {
        return "Mobile Spectroscopic Detector Advisor";
    }

    @Override
    public List<String> supportedFamilies() {
        return List.of("MOBILE_RS350", "MOBILE_KROMEK_D5", "MOBILE_SPECTROSCOPIC");
    }

    @Override
    public int priority() {
        return 30;
    }

    @Override
    public boolean supports(EquipmentProfile profile) {
        if (profile == null) {
            return false;
        }
        String fam = profile.equipmentFamily() != null ? profile.equipmentFamily().toUpperCase(Locale.ROOT) : "";
        if (fam.contains("MOBILE") || fam.contains("RS350") || fam.contains("KROMEK")) {
            return true;
        }
        String text = profile.normalizedSearchText();
        return text.contains("rs350")
                || text.contains("rs-350")
                || text.contains("kromek")
                || text.contains("d5")
                || text.contains("d3s")
                || text.contains("mds")
                || text.contains("mobile");
    }

    @Override
    public Optional<AdvisorGuidance> advise(DiagnosticContext ctx) {
        if (ctx == null || ctx.dtcCode() == null) {
            return Optional.empty();
        }
        if (DtcCode.fromCode(ctx.dtcCode()) != DtcCode.DIAG_MOBILE_STAB_BATT) {
            return Optional.empty();
        }
        List<String> causes = new ArrayList<>();
        List<String> checks = new ArrayList<>();
        List<String> tags = new ArrayList<>();

        if (ctx.flag("batteryDecay")) {
            causes.add("Possible aging battery pack losing charge capacity, poor charger contact, or early low-voltage cutoff");
            checks.add("Verify charger dock contacts, power cable seating, and full-charge behavior; coordinate with qualified equipment support to evaluate battery health and plan servicing before runtime drops below shift needs.");
            tags.add("POWER-AND-BATTERY");
        }
        if (ctx.flag("stabilizationIssue") || ctx.flag("k40OrFwhmDrift")) {
            causes.add("Possible detector thermal disequilibrium after a temperature transition, gain stabilization lock loss, or energy response drift");
            checks.add("Allow the unit to reach thermal equilibrium at ambient operating temperature away from heat or cold vents and verify stabilization lock; if drift persists, coordinate with qualified technicians or radiation safety staff before recalibrating or servicing the detector.");
            tags.add("STABILIZATION-AND-CALIBRATION");
            tags.add("QUALIFIED-TECH-REVIEW");
        }
        if (ctx.flag("rtcOrGpsIssue")) {
            causes.add("Possible mobile clock drift relative to the OSCAR host or obstructed GPS antenna sky view");
            checks.add("Verify NTP/host clock synchronization on the mobile unit and check that the GPS antenna has an unobstructed sky view and secure external cabling.");
            tags.add("CLOCK-AND-GPS");
        }
        if (causes.isEmpty()) {
            causes.add("Possible mobile battery aging, thermal/gain stabilization drift, or timing/GPS sync degradation");
        }
        if (checks.isEmpty()) {
            checks.add("Verify charger contacts, ambient thermal equilibrium, and host clock/GPS synchronization; coordinate with qualified equipment support if readings remain degraded.");
        }
        if (tags.isEmpty()) {
            tags.add("MOBILE-READINESS");
        }

        return Optional.of(new AdvisorGuidance(
                ADVISOR_ID,
                "Degraded mobile battery runtime, stabilization drift, or clock skew can shorten secondary inspection shifts or reduce nuclide identification confidence.",
                causes,
                checks,
                ctx.stringMetric("detail", "Review 30-day battery runtime trend, K-40 peak drift, and FWHM resolution trends with qualified technicians prior to field deployment."),
                tags
        ));
    }
}
