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
 * Built-in Layer 2 diagnostic advisor for Aspect / Yantar / TSM radiation portal monitors.
 */
public final class AspectDiagnosticAdvisor implements EquipmentDiagnosticAdvisor {

    public static final String ADVISOR_ID = "aspect-yantar";

    @Override
    public String advisorId() {
        return ADVISOR_ID;
    }

    @Override
    public String displayName() {
        return "Aspect / Yantar RPM Advisor";
    }

    @Override
    public List<String> supportedFamilies() {
        return List.of("ASPECT_RPM", "YANTAR_RPM", "TSM_RPM");
    }

    @Override
    public int priority() {
        return 20;
    }

    @Override
    public boolean supports(EquipmentProfile profile) {
        if (profile == null) {
            return false;
        }
        String fam = profile.equipmentFamily() != null ? profile.equipmentFamily().toUpperCase(Locale.ROOT) : "";
        if ("ASPECT_RPM".equals(fam) || "YANTAR_RPM".equals(fam) || "TSM_RPM".equals(fam)) {
            return true;
        }
        String text = profile.normalizedSearchText();
        return text.contains("aspect") || text.contains("yantar") || text.contains("tsm");
    }

    @Override
    public Optional<AdvisorGuidance> advise(DiagnosticContext ctx) {
        if (ctx == null || ctx.dtcCode() == null) {
            return Optional.empty();
        }
        DtcCode code = DtcCode.fromCode(ctx.dtcCode());
        if (code == null) {
            return Optional.empty();
        }
        return switch (code) {
            case DIAG_NET_CORRELATED_DROP -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Intermittent telemetry drops can delay or interrupt portal alarm delivery to OSCAR.",
                    List.of(
                            "Possible shared Ethernet switch, power feed, or network gateway interruption",
                            "Possible RS-485 bus, Modbus-TCP gateway, COM-port adapter, or cable shielding fault"
                    ),
                    List.of(
                            "Verify shared network switch status, power feeds, and external communications cables BEFORE servicing individual Yantar pillars.",
                            "If drops persist on a single lane or bus segment, coordinate with qualified maintenance to inspect the Modbus-TCP/RS-485 gateway, bus termination, and polling error counters."
                    ),
                    "Review Modbus-TCP / RS-485 link error counters alongside lane disconnect timestamps to isolate shared network faults from bus termination or adapter issues.",
                    List.of("SHARED-NETWORK-FABRIC", "PORTAL-COMMS", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_GAMMA_SEASONAL -> {
                String path = ctx.stringMetric("triggerPath", "");
                boolean fanoPath = "YOY_FANO_DEGRADATION".equals(path);
                boolean driftPath = "YOY_BASELINE_DRIFT".equals(path);
                String impact = fanoPath
                        ? "Rising year-over-year afternoon 1 Hz gamma count-rate variance may indicate thermally stressed Yantar BDS-G detector or HV electronics degrading screening stability."
                        : driftPath
                        ? "Multi-year quiet pre-dawn baseline drift relative to peer portals indicates gradual Yantar detector gain/efficiency aging or persistent environmental shielding change."
                        : "Excessive or widening annual seasonal gamma swings relative to peers indicate heightened cabinet thermal sensitivity on this Yantar portal.";
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        impact,
                        List.of(
                                fanoPath
                                        ? "Possible thermally induced BDS-G HV/preamplifier noise, moisture ingress, or degraded protective grounding during warm-season peak hours"
                                        : driftPath
                                        ? "Possible gradual PMT/scintillator aging, BDS-G gain drift, or permanent local shielding change around the portal"
                                        : "Possible degraded cabinet thermal insulation, door seals, sun-shielding, or BDS-G thermal gain stability",
                                "Possible control-panel discriminator (PVC-01M VAR/BCGR) or detector plateau shift over multi-year operation"
                        ),
                        List.of(
                                "Inspect external cabinet sun-shielding, door gaskets, cable entries, and surrounding portal environment for heat exposure, moisture, or permanent structural changes.",
                                "Review the Lane Trends Seasonal & Year-over-Year comparison (pre-dawn 02:00-05:00 vs. peak 12:00-16:00 local) alongside peer portals.",
                                "Coordinate with qualified maintenance or reachback personnel to inspect BDS-G amplitude spectra, HV plateau stability, and PVC-01M parameters before adjusting electronics."
                        ),
                        "Compare same-calendar-month YoY quiet pre-dawn baselines, seasonal amplitude, and afternoon 1 Hz Fano trends against peer Yantar portals; qualified technicians can verify BDS-G detector response, thermal protection, and protective grounding continuity.",
                        List.of("SEASONAL-YOY-STABILITY", "DETECTOR-STABILITY", "QUALIFIED-TECH-REVIEW")
                ));
            }
            case DIAG_GAMMA_DRIFT -> {
                boolean upwardSlowRamp = ctx.flag("longTermSlowRamp") && ctx.doubleMetric("shiftPct", 0.0) > 0.0;
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        "Detector background drift may affect Yantar detection sensitivity and nuisance alarm volume; continue secondary inspection SOPs for active alarms or faults.",
                        upwardSlowRamp
                                ? List.of(
                                        "Possible gradual BDS-G detector gain/efficiency aging, high-voltage supply drift, or control-panel discriminator parameter shift relative to peer portals",
                                        "Possible long-term local environmental background elevation near this portal"
                                )
                                : List.of(
                                        "Possible nearby external radiation source, cargo shielding change, or cabinet moisture/temperature effect",
                                        "Possible detector gain/efficiency drift, protective grounding issue, or control-panel discriminator parameter shift"
                                ),
                        upwardSlowRamp
                                ? List.of(
                                        "Review the multi-month baseline trend against site peer portals and note any persistent nearby material storage or site layout changes.",
                                        "Coordinate with qualified maintenance or reachback personnel before modifying control-panel settings or opening detector enclosures."
                                )
                                : List.of(
                                        "First check for environmental or operational causes around the portal (adjacent X-ray/NII activity, newly parked cargo, extreme heat, or exterior moisture/seal damage).",
                                        "Coordinate with qualified maintenance or reachback personnel before modifying control-panel settings or opening detector enclosures."
                                ),
                        "Qualified technicians can review PVC-01M parameters (including VAR/BCGR discriminators), BDS-G/BDN detector response and amplitude spectra, and protective grounding loop continuity, recording pre- and post-check snapshots.",
                        List.of("DETECTOR-STABILITY", "EXTERNAL-ENV-CHECK", "QUALIFIED-TECH-REVIEW")
                ));
            }
            case DIAG_GAMMA_DIURNAL, DIAG_GAMMA_ALIGNMENT, DIAG_GAMMA_HV_SHORT,
                 DIAG_GAMMA_HIGH_REPEAT, DIAG_NEUTRON_CORONA, DIAG_NEUTRON_DRIFT -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Detector background drift, elevated variance, or repeated faults may affect Yantar detection sensitivity and nuisance alarm volume; continue secondary inspection SOPs for active alarms or faults.",
                    List.of(
                            "Possible nearby external radiation source, cargo shielding change, or cabinet moisture/temperature effect",
                            "Possible detector gain/efficiency drift, protective grounding issue, or control-panel discriminator parameter shift"
                    ),
                    List.of(
                            "First check for environmental or operational causes around the portal (adjacent X-ray/NII activity, newly parked cargo, extreme heat, or exterior moisture/seal damage).",
                            "Coordinate with qualified maintenance or reachback personnel before modifying control-panel settings or opening detector enclosures."
                    ),
                    "Qualified technicians can review PVC-01M parameters (including VAR/BCGR discriminators), BDS-G/BDN detector response and amplitude spectra, and protective grounding loop continuity, recording pre- and post-check snapshots.",
                    List.of("DETECTOR-STABILITY", "EXTERNAL-ENV-CHECK", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_OCC_SPEED_ANOMALY -> {
                boolean deadOcc = ctx.flag("deadOccupancySensor");
                boolean stuckAlarm = ctx.flag("stuckEveryOccAlarming");
                List<String> causes = new ArrayList<>();
                List<String> checks = new ArrayList<>();
                if (deadOcc) {
                    causes.add("Possible obstructed, misaligned, or unresponsive occupancy sensor while the portal remains online, or an intentionally closed lane");
                    checks.add("Confirm whether the lane is open to traffic; if active, visually inspect occupancy sensor lenses/beam paths for obstruction and coordinate with qualified maintenance.");
                }
                if (stuckAlarm) {
                    causes.add("Possible nearby radioactive source or NORM load, depressed background baseline, or overly sensitive threshold");
                    checks.add("Check the lane area for parked radioactive material or adjacent X-ray/NII activity, continue secondary inspection SOPs, and review baseline/threshold stability with qualified staff before servicing.");
                }
                if (causes.isEmpty()) {
                    causes.add("Possible optical fouling, physical obstruction, or bracket misalignment on the occupancy sensors");
                    causes.add("Possible vehicle speeds exceeding operational limits or elevated legitimate NORM/medical traffic");
                }
                if (checks.isEmpty()) {
                    checks.add("Visually inspect occupancy sensor lenses and beam paths for dirt, moisture, or obvious mounting movement.");
                    checks.add("Review lane speed controls and recent alarm adjudications; coordinate with qualified maintenance or radiation safety staff before adjusting occupancy alignment or control-panel thresholds.");
                }
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        stuckAlarm
                                ? "Alarming on nearly every occupancy creates heavy secondary inspection burden and may indicate a nearby source or baseline/threshold issue."
                                : deadOcc
                                ? "If traffic is passing through an online lane without registering occupancies, screening scans and alarm capture may be missed."
                                : "Occupancy sensor obstruction/misalignment or excessive transit speed can cause missed speed readings, ghost occupancies, or elevated alarm rates.",
                        causes,
                        checks,
                        "Review occupancy dwell distribution alongside Yantar status registers; qualified technicians can evaluate Yantar-1A/1Zh/2P2 occupancy alignment and PVC-01M VAR/BCGR sensitivity if elevated alarm rates persist.",
                        List.of("TRAFFIC-AND-OCCUPANCY", "QUALIFIED-TECH-REVIEW")
                ));
            }
            case DIAG_CONFIG_OR_REBOOT -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Unexpected controller restarts, configuration changes, or clock skew can interrupt screening telemetry or alter detection parameters.",
                    List.of(
                            "Possible authorized control-panel adjustment or unlogged setup change",
                            "Possible momentary lane power interruption or controller clock drift"
                    ),
                    List.of(
                            "Confirm with site maintenance logs whether authorized servicing or a power event occurred.",
                            "Coordinate with qualified maintenance or radiation safety staff to verify active detector status and approved baseline settings before making further edits."
                    ),
                    ctx.stringMetric("detail", "Compare observed controller setup snapshots and restart timestamps against maintenance logs."),
                    List.of("CONFIG-AND-BASELINE", "POWER-AND-REBOOT", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_POWER_LOSS_TAMPER -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    ctx.flag("shortBatteryRuntime")
                            ? "AC power loss with rapid portal dropout (<2 hours) indicates limited internal backup battery margin."
                            : "AC power loss shifts Yantar portals to internal backup battery; aging battery packs can drop portals offline before mains power returns.",
                    List.of(
                            "Possible site AC power interruption or tripped lane power circuit",
                            "Possible reduced internal backup battery hold-up capacity"
                    ),
                    List.of(
                            "Immediately verify site AC power distribution, lane breakers, and UPS status.",
                            "After AC power returns, coordinate with qualified maintenance to evaluate internal backup battery capacity and charger status."
                    ),
                    "Qualified technicians can verify charger voltage and battery hold-up capacity (typically flagging packs below 75% rated capacity) after AC restoration.",
                    ctx.flag("shortBatteryRuntime")
                            ? List.of("POWER-AND-BATTERY", "AC-POWER-LOSS", "BACKUP-BATTERY-HEALTH", "QUALIFIED-TECH-REVIEW")
                            : List.of("POWER-AND-BATTERY", "AC-POWER-LOSS", "QUALIFIED-TECH-REVIEW")
            ));
            default -> Optional.empty();
        };
    }
}
