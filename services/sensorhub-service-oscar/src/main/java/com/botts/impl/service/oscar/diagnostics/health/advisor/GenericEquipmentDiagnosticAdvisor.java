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

import java.util.List;
import java.util.Optional;

/**
 * Lowest-priority ({@link Integer#MAX_VALUE}) universal fallback advisor guaranteeing clean,
 * evidence-first, equipment-agnostic guidance for any unrecognized or third-party sensor driver.
 */
public final class GenericEquipmentDiagnosticAdvisor implements EquipmentDiagnosticAdvisor {

    public static final String ADVISOR_ID = "generic-fallback";

    @Override
    public String advisorId() {
        return ADVISOR_ID;
    }

    @Override
    public String displayName() {
        return "Generic Equipment Telemetry Advisor";
    }

    @Override
    public List<String> supportedFamilies() {
        return List.of("GENERIC");
    }

    @Override
    public int priority() {
        return Integer.MAX_VALUE;
    }

    @Override
    public boolean supports(EquipmentProfile profile) {
        return true;
    }

    @Override
    public Optional<AdvisorGuidance> advise(DiagnosticContext ctx) {
        if (ctx == null || ctx.dtcCode() == null) {
            return Optional.empty();
        }
        DtcCode code = DtcCode.fromCode(ctx.dtcCode());
        if (code == null) {
            return Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Observed telemetry deviated from historical or peer baselines; review subsystem trends.",
                    List.of("Possible hardware drift, environmental change, or communications instability"),
                    List.of("Review subsystem telemetry trends alongside external cabling, power status, and operating conditions; coordinate with qualified maintenance personnel before opening enclosures or changing settings."),
                    null,
                    List.of("TELEMETRY-REVIEW", "QUALIFIED-TECH-REVIEW")
            ));
        }

        return switch (code) {
            case DIAG_GAMMA_DIURNAL -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Daily gamma background oscillation may cause sensitivity to vary by time of day.",
                    List.of("Possible detector temperature sensitivity or enclosure thermal insulation issue"),
                    List.of("Check external cabinet ventilation, sun-shielding, and door seals; coordinate with qualified maintenance or reachback personnel to evaluate detector gain stability before adjusting calibration."),
                    null,
                    List.of("THERMAL-SWING", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_GAMMA_DRIFT -> {
                boolean upwardSlowRamp = ctx.flag("longTermSlowRamp") && ctx.doubleMetric("shiftPct", 0.0) > 0.0;
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        "Sustained gamma baseline shift can affect detection sensitivity and alarm thresholds.",
                        upwardSlowRamp
                                ? List.of("Possible gradual detector gain or high-voltage baseline drift relative to peer portals, or persistent local background elevation")
                                : List.of("Possible nearby shielding change, recent servicing adjustment, or detector gain drift"),
                        upwardSlowRamp
                                ? List.of("Compare the multi-month baseline trend against peer portals and coordinate with qualified maintenance or reachback personnel to verify baseline calibration before adjusting hardware.")
                                : List.of("Check around the portal for newly parked cargo, structural changes, or recent maintenance activity; coordinate with qualified maintenance or reachback personnel to verify baseline calibration before adjusting hardware."),
                        null,
                        List.of("BASELINE-DRIFT", "QUALIFIED-TECH-REVIEW")
                ));
            }
            case DIAG_GAMMA_ALIGNMENT -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Channel-to-channel divergence may create uneven detection sensitivity across the portal.",
                    List.of("Possible asymmetric local shielding, recent servicing, or single-channel gain mismatch"),
                    List.of("Check for asymmetric obstructions near the affected side and coordinate with qualified maintenance or reachback personnel to evaluate channel balance before adjusting detector settings."),
                    null,
                    List.of("CHANNEL-DIVERGENCE", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_GAMMA_HV_SHORT -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    ctx.flag("repeatedGammaLow")
                            ? "Repeated Gamma Low faults or electrical noise can leave a gamma detector channel degraded or offline."
                            : "Extreme noise spikes or stuck count rates can cause false faults or blind a detector channel.",
                    ctx.flag("repeatedGammaLow")
                            ? List.of("Possible unpowered, disconnected, or degraded detector channel, heavy shielding blocking a pillar, or enclosure moisture/HV fault")
                            : List.of("Possible enclosure moisture, external cable damage, or high-voltage/signal electronics fault"),
                    List.of("Check for heavy metal obstructions near the pillars and inspect exterior enclosure seals and external cabling without opening high-voltage assemblies; escalate promptly to qualified maintenance or reachback personnel for safe electrical diagnosis."),
                    null,
                    ctx.flag("repeatedGammaLow")
                            ? List.of("HV-NOISE-AND-STABILITY", "GAMMA-LOW-FAULTS", "CABINET-MOISTURE", "QUALIFIED-TECH-REVIEW")
                            : List.of("HV-NOISE-AND-STABILITY", "CABINET-MOISTURE", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_GAMMA_SUPPRESSION -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Depressed background updates may lower effective alarm thresholds and increase nuisance alarms.",
                    List.of("Possible nearby vehicle queuing or occupancy sensor field-of-view issue"),
                    List.of("Review lane traffic spacing near the portal and visually check occupancy sensors for obstruction; coordinate with qualified maintenance if sensor alignment needs adjustment."),
                    null,
                    List.of("BACKGROUND-SUPPRESSION", "TRAFFIC-AND-OCCUPANCY")
            ));
            case DIAG_GAMMA_HIGH_REPEAT -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Repeated Gamma High faults temporarily degrade screening availability during fault periods.",
                    List.of("Possible nearby external radiation source, X-ray/NII scanner scatter, or intermittent detector electronics noise"),
                    List.of("Check for nearby X-ray/NII equipment or strong sources during peak fault hours; if none are present, escalate fault timestamps to qualified maintenance or reachback personnel."),
                    null,
                    List.of("EXTERNAL-SOURCE-CHECK", "GAMMA-HIGH-FAULTS", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_NEUTRON_CORONA -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Intermittent neutron background spikes can trigger false neutron alarms requiring secondary inspection.",
                    List.of("Possible enclosure condensation or high-voltage corona discharge"),
                    List.of("Inspect exterior enclosure seals and cable entry points for moisture ingress, continue secondary inspection SOPs for neutron alarms, and coordinate with qualified maintenance before inspecting internal HV hardware."),
                    null,
                    List.of("CABINET-MOISTURE", "NEUTRON-STABILITY", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_NEUTRON_DRIFT -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Sustained neutron baseline shift or abnormal variance can degrade neutron screening stability.",
                    List.of("Possible environmental moderation change near the portal, enclosure moisture, or neutron channel drift"),
                    List.of("Check for nearby parked cargo or environmental changes, continue secondary inspection SOPs for neutron alarms, and coordinate with qualified maintenance to review neutron channel stability."),
                    null,
                    List.of("NEUTRON-STABILITY", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_RF_GAMMA_NEUTRON -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Coupled gamma-to-neutron spikes can trigger false dual alarms during gamma activations.",
                    List.of("Possible electrical or RF interference from alarm relay or strobe activation"),
                    List.of("Continue secondary inspection SOPs for every neutron alarm, and share the correlated alarm timestamps with qualified maintenance or reachback personnel to evaluate alarm-circuit interference."),
                    null,
                    List.of("RF-CROSSTALK-SUSPECT", "NEUTRON-STABILITY", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_WEATHER_RAINFALL -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Concerted all-channel gamma rise with flat neutrons is consistent with natural rainfall washout; secondary inspection still applies if an alarm or fault occurs.",
                    List.of("Probable atmospheric radon progeny (Pb-214) washout during precipitation"),
                    List.of("No hardware maintenance action is typically needed; verify background returns to nominal within ~2-4 hours and avoid unnecessary cabinet openings during wet weather."),
                    null,
                    List.of("WEATHER-RAINFALL", "ENVIRONMENTAL-CONTEXT")
            ));
            case DIAG_TAMPER_FLAP -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Repeated brief tamper transitions add operator alert noise.",
                    List.of("Possible loose cabinet door latch, wind vibration, or intermittent door switch"),
                    List.of("Confirm enclosure doors are securely latched; if brief tamper transitions continue, coordinate with qualified maintenance to inspect the door switch and wiring."),
                    null,
                    List.of("TAMPER-SWITCH", "CABINET-DOOR")
            ));
            case DIAG_POWER_LOSS_TAMPER -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    ctx.flag("shortBatteryRuntime")
                            ? "AC power loss with rapid dropout (<2 hours) indicates limited backup battery margin."
                            : "Correlated tampers or tamper-to-disconnect sequences may indicate AC power loss and backup battery depletion.",
                    List.of("Possible site AC power interruption or aging/depleted backup battery"),
                    List.of("Immediately verify facility AC breakers and UPS status; after AC restoration, coordinate with qualified maintenance to evaluate backup battery health and charger performance."),
                    null,
                    ctx.flag("shortBatteryRuntime")
                            ? List.of("POWER-AND-BATTERY", "AC-POWER-LOSS", "BACKUP-BATTERY-HEALTH", "QUALIFIED-TECH-REVIEW")
                            : List.of("POWER-AND-BATTERY", "AC-POWER-LOSS")
            ));
            case DIAG_OCC_SPEED_ANOMALY -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    ctx.flag("stuckEveryOccAlarming")
                            ? "Alarming on nearly every occupancy creates heavy secondary inspection burden and may indicate a nearby source or baseline/threshold issue."
                            : ctx.flag("deadOccupancySensor")
                            ? "Zero occupancies on an online lane while peers see traffic may indicate a blocked or unresponsive occupancy sensor (or a closed lane)."
                            : "High vehicle speed, missing speed readings, ghost occupancies, or high alarm rates can reduce detection performance.",
                    List.of("Possible occupancy/speed sensor obstruction or misalignment, nearby source/baseline shift, fast lane traffic, or closed lane"),
                    List.of("Confirm lane traffic status and check for nearby sources or occupancy sensor obstructions; coordinate with qualified maintenance or radiation safety staff before adjusting sensor alignment or alarm thresholds."),
                    null,
                    List.of("TRAFFIC-AND-OCCUPANCY", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_CAM_OPTICS_OCR -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Camera disconnects, poor nighttime illumination, or low OCR confidence degrade visual evidence capture.",
                    List.of("Possible camera PoE/network instability, dirty optics, IR illuminator fault, or aim drift"),
                    List.of("Inspect camera network/PoE link, exterior lens cleanliness, IR lighting, framing/aim, and relay reachability."),
                    null,
                    List.of("OPTICS-AND-ILLUMINATION", "VEHICLE-OCR", "CAMERA-LINK-AND-POWER")
            ));
            case DIAG_MOBILE_STAB_BATT -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Reduced battery runtime, stabilization drift, or clock skew can limit mobile secondary screening readiness.",
                    List.of("Possible battery pack aging, thermal/gain stabilization drift, or clock/GPS sync loss"),
                    List.of("Verify charger contacts, ambient thermal equilibrium, and clock/GPS synchronization; coordinate with qualified equipment support before servicing batteries or recalibrating."),
                    null,
                    List.of("MOBILE-READINESS", "POWER-AND-BATTERY", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_NET_CORRELATED_DROP -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Shared network disruptions can affect multiple subsystems simultaneously.",
                    List.of("Possible switch, uplink, NIC, NTP, SMB share, or tunnel connectivity issue"),
                    List.of("Inspect shared Ethernet switches, uplinks, host NIC link status, and NTP synchronization before servicing individual lanes."),
                    null,
                    List.of("SHARED-NETWORK-FABRIC", "NTP-SYNC")
            ));
            case DIAG_HOST_STORAGE_THERMAL -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Host storage wear, thermal throttling, low disk headroom, stale backups, or expiring TLS certificates risk downtime.",
                    List.of("Possible SSD/USB wear, airflow obstruction, rapid disk usage, backup failure, or approaching TLS expiry"),
                    List.of("Verify external airflow and backup drive connection, and coordinate with system administrators to review drive SMART health, disk retention, and HTTPS certificate renewal."),
                    null,
                    List.of("HOST-STORAGE-THERMAL", "STORAGE-HEALTH")
            ));
            case DIAG_UPS_POWER_QUALITY -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Recurring brownouts or UPS battery wear weaken protection against unclean server shutdowns.",
                    List.of("Possible unstable AC mains power or aging UPS battery pack"),
                    List.of("Review UPS status and facility AC power quality, and coordinate with facilities/IT support to evaluate UPS battery hold-up margins."),
                    null,
                    List.of("UPS-POWER-QUALITY", "POWER-AND-BATTERY")
            ));
            case DIAG_GAMMA_SEASONAL -> {
                String path = ctx.stringMetric("triggerPath", "");
                boolean fanoPath = "YOY_FANO_DEGRADATION".equals(path);
                boolean driftPath = "YOY_BASELINE_DRIFT".equals(path);
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        fanoPath
                                ? "Rising year-over-year stationary 1 Hz Fano variance during peak thermal hours indicates growing detector electrical noise that can affect screening reliability."
                                : driftPath
                                ? "Sustained year-over-year quiet pre-dawn gamma baseline drift relative to peers may indicate gradual detector aging or persistent local shielding changes affecting sensitivity."
                                : "Excessive or widening annual seasonal gamma background swings indicate heightened detector thermal sensitivity during seasonal temperature extremes.",
                        List.of(
                                fanoPath
                                        ? "Possible thermally aggravated HV/preamplifier noise, enclosure moisture, or connector degradation during warm peak hours"
                                        : driftPath
                                        ? "Possible gradual detector gain/scintillator aging, HV supply drift, or permanent local environment change"
                                        : "Possible degraded cabinet sun-shielding, ventilation, door seals, or detector thermal gain stability"
                        ),
                        List.of(
                                "Inspect external enclosure ventilation, sun-shielding, door seals, and surrounding lane environment for permanent shielding or thermal-exposure changes.",
                                "Review the Lane Trends multi-year seasonal and Year-over-Year summary (02:00-05:00 local quiet baseline vs. 12:00-16:00 local peak) against peer lanes.",
                                "Coordinate with qualified maintenance or reachback personnel to evaluate detector gain, HV stability, and calibration health before opening enclosures."
                        ),
                        "Multi-year analysis compares same-calendar-month quiet pre-dawn baselines, peer-normalized annual seasonal amplitude, and stationary within-hour 1 Hz peak Fano variance to isolate hardware aging from benign seasonal background waves.",
                        List.of("SEASONAL-YOY-STABILITY", "DETECTOR-STABILITY", "QUALIFIED-TECH-REVIEW")
                ));
            }
            case DIAG_CONFIG_OR_REBOOT -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    ctx.flag("detectorMaskDisabled")
                            ? "One or more detector channels appear disabled in controller setup, which can reduce screening coverage and sensitivity."
                            : "Unexpected controller restarts, setup parameter changes, or clock skew can cause brief screening gaps or alter alarm behavior.",
                    List.of(
                            "Possible authorized maintenance/configuration change or unlogged parameter edit",
                            "Possible momentary power interruption, controller restart, or internal clock drift"
                    ),
                    List.of(
                            "Confirm with site maintenance and operations logs whether authorized servicing or a power event occurred.",
                            "Coordinate with qualified maintenance or radiation safety staff to verify active channels and approved baseline settings before making further changes."
                    ),
                    ctx.stringMetric("detail", "Review observed setup snapshot changes, counter resets, and timestamps against maintenance logs."),
                    List.of("CONFIG-AND-BASELINE", "POWER-AND-REBOOT", "QUALIFIED-TECH-REVIEW")
            ));
        };
    }
}
