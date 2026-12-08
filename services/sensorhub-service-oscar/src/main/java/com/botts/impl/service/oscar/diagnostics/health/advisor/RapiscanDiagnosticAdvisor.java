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
 * Built-in Layer 2 diagnostic advisor for Rapiscan / TSA gross-counting RPM portals
 * (VM-250, PM-700, TM-850, TS-500). Focuses on evidence-first operational awareness,
 * safe non-invasive checks, and escalation to qualified maintenance or reachback staff
 * before any internal electronics servicing or calibration adjustment.
 */
public final class RapiscanDiagnosticAdvisor implements EquipmentDiagnosticAdvisor {

    public static final String ADVISOR_ID = "rapiscan-rpm";

    @Override
    public String advisorId() {
        return ADVISOR_ID;
    }

    @Override
    public String displayName() {
        return "Rapiscan / TSA RPM Advisor";
    }

    @Override
    public List<String> supportedFamilies() {
        return List.of("RAPISCAN_RPM", "TSA_RPM");
    }

    @Override
    public int priority() {
        return 10;
    }

    @Override
    public boolean supports(EquipmentProfile profile) {
        if (profile == null) {
            return false;
        }
        String fam = profile.equipmentFamily() != null ? profile.equipmentFamily().toUpperCase(Locale.ROOT) : "";
        if ("RAPISCAN_RPM".equals(fam) || "TSA_RPM".equals(fam)) {
            return true;
        }
        String text = profile.normalizedSearchText();
        if (text.contains("aspect") || text.contains("yantar") || text.contains("rs350")
                || text.contains("rs-350") || text.contains("kromek") || text.contains("camera")
                || text.contains("host") || text.contains("ups")) {
            return false;
        }
        return text.contains("rapiscan")
                || text.contains("tsa")
                || text.contains("vm-250")
                || text.contains("vm250")
                || text.contains("pm-700")
                || text.contains("tm-850")
                || text.contains("ts-500");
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
            case DIAG_GAMMA_DIURNAL -> {
                String affected = ctx.stringMetric("affectedChannels", "");
                String reachback = affected.isEmpty()
                        ? "Compare per-detector diurnal tracking against the site peer median; qualified technicians can evaluate thermal gain behavior and detector alignment history."
                        : affected + " show asymmetric diurnal tracking relative to the site peer median; qualified technicians can evaluate thermal gain behavior and detector alignment history.";
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        "Detector sensitivity may vary with afternoon cabinet temperature; screening remains active unless a Gamma High fault occurs.",
                        List.of(
                                "Possible detector thermal gain sensitivity (for example, photomultiplier tube or high-voltage response to cabinet warming)",
                                "Possible cabinet ventilation, door seal, or sun-shielding degradation"
                        ),
                        List.of(
                                "Perform an external visual check of cabinet sun-shielding, ventilation openings, and door seals for heat buildup or obstruction.",
                                "Monitor whether afternoon peaks approach Gamma High fault thresholds during warm weather.",
                                "Coordinate with qualified maintenance or reachback personnel to evaluate detector gain stability and whether an alignment check is warranted before adjusting internal electronics."
                        ),
                        reachback,
                        List.of("THERMAL-SWING", "CABINET-ENVIRONMENT", "QUALIFIED-TECH-REVIEW")
                ));
            }
            case DIAG_GAMMA_DRIFT -> {
                boolean postTamper = ctx.flag("postTamper");
                boolean longTermSlowRamp = ctx.flag("longTermSlowRamp");
                double shiftPct = ctx.doubleMetric("shiftPct", 0.0);
                boolean upwardSlowRamp = longTermSlowRamp && shiftPct > 0.0;
                List<String> causes = new ArrayList<>();
                if (postTamper) {
                    causes.add("Possible configuration change, calibration shift, or detector disturbance during recent cabinet access (tamper preceded shift)");
                }
                if (!upwardSlowRamp) {
                    causes.add("Possible newly parked cargo, structural changes, or shielding near the portal pillars");
                }
                causes.add(upwardSlowRamp
                        ? "Possible gradual photomultiplier tube (PMT) gain, high-voltage supply, or discriminator baseline drift relative to peer portals"
                        : "Possible detector gain or high-voltage baseline drift");
                if (upwardSlowRamp) {
                    causes.add("Possible long-term local environmental background change near this lane (for example, nearby material storage or structural removal relative to peers)");
                }
                List<String> checks = new ArrayList<>();
                if (postTamper) {
                    checks.add("Confirm with site maintenance whether authorized servicing or calibration work occurred during the preceding cabinet tamper window.");
                }
                if (upwardSlowRamp) {
                    checks.add("Review the multi-month lane gamma trend against the site peer median and note any persistent nearby material storage or site layout changes.");
                } else {
                    checks.add("Check around the portal pillars for newly parked cargo, trailers, structural barriers, or local background changes.");
                }
                checks.add("Share the baseline trend with qualified maintenance or reachback personnel to verify detector calibration and stability before making internal adjustments.");
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        postTamper
                                ? "A baseline step change following cabinet access may indicate a shifted configuration or disturbed component, which can alter detection sensitivity (MDQ)."
                                : "A sustained gamma baseline shift can alter alarm sensitivity and Minimum Detectable Quantity (MDQ).",
                        causes,
                        checks,
                        postTamper
                                ? "Step change correlated within 6 hours of cabinet tamper; compare pre- and post-tamper channel trends and service logs."
                                : "Compare rolling baseline shift against peer portals to separate site-wide background changes from lane-specific detector drift.",
                        postTamper
                                ? List.of("BASELINE-DRIFT", "POST-TAMPER-DRIFT", "QUALIFIED-TECH-REVIEW")
                                : List.of("BASELINE-DRIFT", "QUALIFIED-TECH-REVIEW")
                ));
            }
            case DIAG_GAMMA_ALIGNMENT -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Asymmetric sensitivity between gamma detectors or pillars may reduce detection sensitivity (MDQ) for sources passing near the lower-response side.",
                    List.of(
                            "Possible single gamma detector (g1-g4) or pillar gain mismatch",
                            "Possible recent detector servicing or asymmetric local shielding near one pillar"
                    ),
                    List.of(
                            "Check for asymmetric obstructions, parked equipment, or recent maintenance activity near the affected pillar.",
                            "Coordinate with qualified maintenance or reachback personnel to evaluate individual channel response and determine whether detector alignment is needed."
                    ),
                    ctx.stringMetric("channelDetail", "Single detector or pillar diverged >20% from sibling channels across >=12 hours; qualified technicians can review channel gain balance."),
                    List.of("CHANNEL-DIVERGENCE", "DETECTOR-BALANCE", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_GAMMA_HV_SHORT -> {
                boolean repeatedGl = ctx.flag("repeatedGammaLow");
                List<String> causes = new ArrayList<>();
                List<String> checks = new ArrayList<>();
                if (repeatedGl) {
                    causes.add("Possible unpowered, disconnected, or degraded gamma detector channel, or heavy shielding parked directly against a pillar");
                    checks.add("Check whether heavy metal cargo, equipment, or barriers are parked directly against a pillar and verify external lane power before escalating.");
                }
                causes.add("Possible cabinet moisture or condensation affecting high-voltage or signal circuits");
                causes.add("Possible intermittent high-voltage divider, power supply, connector, or signal electronics fault");
                checks.add("Without opening high-voltage assemblies, inspect the exterior enclosure for water ingress, compromised door seals, or damaged external cabling.");
                checks.add("Escalate promptly to qualified maintenance or reachback personnel before opening detector electronics; high-voltage noise, low-count faults, and intermittent shorts require trained diagnostic evaluation.");
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        repeatedGl
                                ? "Repeated Gamma Low (GL) faults or severe electrical noise can leave one or more gamma channels degraded or offline, reducing detection coverage."
                                : "Severe electrical noise, arcing, or a stuck/unresponsive channel can trigger repeated faults or leave one gamma detector channel degraded.",
                        causes,
                        checks,
                        ctx.stringMetric("channelDetail", "Bidirectional channel spikes, abnormal Fano ratio, or repeated Gamma Low faults observed; qualified technicians should evaluate HV supply/divider stability, signal connections, and interior moisture."),
                        repeatedGl
                                ? List.of("HV-NOISE-AND-STABILITY", "GAMMA-LOW-FAULTS", "CABINET-MOISTURE", "QUALIFIED-TECH-REVIEW")
                                : List.of("HV-NOISE-AND-STABILITY", "CABINET-MOISTURE", "QUALIFIED-TECH-REVIEW")
                ));
            }
            case DIAG_GAMMA_SUPPRESSION -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Depressed background updates lower the effective gamma alarm threshold, which can generate avoidable nuisance alarms as vehicles exit.",
                    List.of(
                            "Possible vehicle queuing, slow-moving traffic, or parked loads lingering near the portal while unoccupied",
                            "Possible occupancy sensor field-of-view or mounting height mismatch for low-profile traffic"
                    ),
                    List.of(
                            "Review lane traffic flow and staging controls (stop lines, drop arms, speed bumps, or turnstiles) so vehicles and pedestrians do not queue inside the detector field of view.",
                            "Visually inspect occupancy sensors and reflectors for physical obstruction, dirt, or obvious bracket movement; coordinate with qualified technicians if sensor mounting or alignment adjustment is needed."
                    ),
                    "Correlated background suppression dips paired with sub-threshold gamma alarms indicate background updating while partially shielded (Hold-In behavior).",
                    List.of("BACKGROUND-SUPPRESSION", "TRAFFIC-AND-OCCUPANCY")
            ));
            case DIAG_GAMMA_HIGH_REPEAT -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Repeated Gamma High faults temporarily degrade screening sensitivity and can cause alarms on any occupancy during the fault window.",
                    List.of(
                            "Possible scatter from an adjacent X-ray or Non-Intrusive Inspection (NII) cargo scanner",
                            "Possible strong medical or industrial radioactive shipment passing near the lane",
                            "Possible intermittent detector electronics noise if events do not correlate with external sources"
                    ),
                    List.of(
                            "Check whether adjacent X-ray/NII cargo scanners or known radioactive shipments operated during the clustered fault hours.",
                            "If no external radiation source explains the pattern, share the fault timestamps and support bundle with qualified maintenance or reachback personnel to evaluate controller/electronics stability and fault threshold margin."
                    ),
                    ctx.stringMetric("shiftDetail", "Review shift-hour clustering against NII operations first to separate external scatter from intermittent detector electronics faults."),
                    List.of("EXTERNAL-SOURCE-CHECK", "GAMMA-HIGH-FAULTS", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_NEUTRON_CORONA -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "High-voltage corona or moisture-related noise can elevate neutron background and trigger false neutron alarms that require secondary inspection.",
                    List.of(
                            "Possible overnight humidity or early-morning condensation inside the portal cabinet",
                            "Possible unsealed bottom cable conduit entry, worn door gasket, or saturated cabinet desiccant",
                            "Possible neutron high-voltage surface contamination or electronics degradation"
                    ),
                    List.of(
                            "Inspect external cabinet door seals and bottom cable conduit entries for obvious gaps or moisture ingress; if site staff are authorized for routine desiccant checks, verify desiccant indicator state without disturbing HV assemblies.",
                            "Coordinate with qualified maintenance or reachback personnel to inspect neutron high-voltage hardware and determine whether cleaning or internal servicing is appropriate.",
                            "Continue following secondary inspection SOPs for all neutron alarms until the underlying cause is resolved."
                    ),
                    ctx.stringMetric("channelDetail", "Check early-morning (~04:00-08:00) anti-phase peaks or single-channel neutron spikes; qualified technicians can assess cabinet moisture sealing, HV contamination, and neutron front-end hardware."),
                    List.of("CABINET-MOISTURE", "NEUTRON-STABILITY", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_NEUTRON_DRIFT -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "A sustained neutron baseline shift or abnormal variance can degrade neutron detection reliability or increase statistical false alarms.",
                    List.of(
                            "Possible environmental moderation change near the portal (such as parked hydrogenous cargo or standing water)",
                            "Possible neutron detector high-voltage, discriminator, or electronics drift",
                            "Possible cabinet moisture affecting neutron signal stability"
                    ),
                    List.of(
                            "Check for nearby parked cargo, water tanks, or environmental changes around the portal pillars.",
                            "Coordinate with qualified maintenance or reachback personnel to review neutron channel stability, moisture protection, and detector settings before modifying internal hardware.",
                            "Continue following secondary inspection SOPs for all neutron alarms."
                    ),
                    "Neutron alarms always require secondary inspection under OSCAR safety policy; compare affected pillar neutron trends against peer lanes to separate environmental changes from channel drift.",
                    List.of("NEUTRON-STABILITY", "CABINET-MOISTURE", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_RF_GAMMA_NEUTRON -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Electrical or RF interference during gamma alarm activation may inject false neutron counts in one pillar, creating nuisance dual Gamma+Neutron alarms.",
                    List.of(
                            "Possible electromagnetic interference or current surge when the gamma alarm strobe or relay activates",
                            "Possible wiring shielding, grounding, or RF suppression degradation in the Master pillar"
                    ),
                    List.of(
                            "Continue following secondary inspection SOPs for every neutron alarm; do not assume a dual alarm is benign without physical verification.",
                            "Share the correlated alarm timestamps and Master-vs-Slave neutron count ratios with qualified maintenance or reachback personnel to evaluate alarm strobe/relay interference and RF suppression."
                    ),
                    "Master pillar neutron counts (n1+n2) elevated >=4x relative to Slave pillar (n3+n4) strictly during gamma alarms. Qualified technicians can evaluate strobe-relay 12V supply coupling, grounding, and RF suppression (e.g., ferrite or dead-time filtering).",
                    List.of("RF-CROSSTALK-SUSPECT", "NEUTRON-STABILITY", "QUALIFIED-TECH-REVIEW")
            ));
            case DIAG_WEATHER_RAINFALL -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Natural rainfall washout (Rn-222 -> Pb-214, ~26.8 min half-life) typically clears within ~3 hours; hardware drift alerts are suppressed for this window, though secondary inspection SOPs still apply if an occupancy alarms or faults.",
                    List.of(
                            "Probable atmospheric radon progeny (Pb-214 / Bi-214) scrubbed onto surrounding surfaces by rainfall or snow"
                    ),
                    List.of(
                            "No hardware maintenance action is typically required when all gamma channels rise and decay together with flat neutron counts; avoid unnecessary cabinet openings during wet weather.",
                            "If rainfall repeatedly triggers Gamma High faults, note the weather correlation and coordinate with site radiation safety or reachback staff regarding fault threshold margin; continue secondary inspection during active faults."
                    ),
                    "All gamma detectors responded in concert with flat neutron background; characteristic ~2-4h Pb-214 decay envelope.",
                    List.of("WEATHER-RAINFALL", "ENVIRONMENTAL-CONTEXT")
            ));
            case DIAG_TAMPER_FLAP -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Intermittent cabinet tamper chatter creates operator alert noise and may mask genuine cabinet access events.",
                    List.of(
                            "Possible partially latched cabinet door or wind vibration on the enclosure",
                            "Possible misaligned door tamper switch or intermittent switch wiring"
                    ),
                    List.of(
                            "Visually confirm the cabinet doors are firmly closed and latched, and check whether strong wind or vehicle vibration correlates with the transitions.",
                            "Verify single-lane chatter is distinct from site-wide AC power-loss tamper events; if chatter persists on a properly latched door, coordinate with qualified maintenance to inspect switch alignment and wiring."
                    ),
                    "High-frequency short-dwell (<30s) tamper transitions isolated to a single portal lane.",
                    List.of("TAMPER-SWITCH", "CABINET-DOOR")
            ));
            case DIAG_POWER_LOSS_TAMPER -> {
                boolean shortRuntime = ctx.flag("shortBatteryRuntime");
                List<String> causes = new ArrayList<>();
                causes.add("Possible site AC breaker trip or lane power distribution outage triggering power-loss tamper");
                causes.add(shortRuntime
                        ? "Possible aging or undercharged 12V portal backup battery dropping offline in under 2 hours (vs. nominal ~6-8h runtime)"
                        : "Possible aging 12V portal backup battery depleting earlier than expected during an outage");
                List<String> checks = new ArrayList<>();
                checks.add("Immediately verify site AC power feeders, lane distribution breakers, and UPS status.");
                checks.add(shortRuntime
                        ? "Because portal communications dropped significantly earlier than nominal backup runtime, coordinate promptly with qualified maintenance after AC restoration to evaluate 12V backup battery capacity and charger health."
                        : "After AC power is restored, coordinate with qualified maintenance to evaluate portal backup battery health and hold-up capacity.");
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        shortRuntime
                                ? "Site AC power loss with rapid portal dropout (<2 hours) indicates limited backup battery margin and heightened risk of immediate lane outage during power interruptions."
                                : "Site AC power loss shifts portal monitors onto 12V backup battery (~8h nominal runtime, low-voltage disconnect <10 VDC) and can lead to full lane outage once batteries deplete.",
                        causes,
                        checks,
                        "Multi-lane synchronized tamper onset or tamper-to-disconnect timing reflects AC power loss and 12V backup battery hold-up behavior (LD-260 LVD profile).",
                        shortRuntime
                                ? List.of("POWER-AND-BATTERY", "AC-POWER-LOSS", "BACKUP-BATTERY-HEALTH", "QUALIFIED-TECH-REVIEW")
                                : List.of("POWER-AND-BATTERY", "AC-POWER-LOSS")
                ));
            }
            case DIAG_OCC_SPEED_ANOMALY -> {
                List<String> causes = new ArrayList<>();
                List<String> checks = new ArrayList<>();
                List<String> tags = new ArrayList<>(List.of("TRAFFIC-AND-OCCUPANCY"));
                boolean deadOcc = ctx.flag("deadOccupancySensor");
                boolean stuckAlarm = ctx.flag("stuckEveryOccAlarming");
                if (deadOcc) {
                    causes.add("Possible obstructed, misaligned, unpowered, or unresponsive occupancy sensor while the portal remains online, or an intentionally closed lane");
                    checks.add("Confirm whether the lane is open to traffic; if traffic is using the lane, visually inspect occupancy photo-eyes/reflectors for obstruction or damage and coordinate with qualified maintenance to verify occupancy triggering.");
                    if (!tags.contains("OCCUPANCY-SENSORS")) {
                        tags.add("OCCUPANCY-SENSORS");
                    }
                }
                if (stuckAlarm) {
                    causes.add("Possible radioactive source or NORM load parked near the portal, depressed/shifted background baseline, or overly sensitive alarm threshold");
                    checks.add("Immediately check the surrounding lane area for any parked radioactive material, medical/industrial shipments, or adjacent X-ray/NII activity, and review recent background stability before requesting electronics servicing.");
                    checks.add("Continue following secondary inspection SOPs for active alarms and coordinate with site radiation safety or qualified maintenance if no nearby source is found.");
                    tags.add("ALARM-RATE-REVIEW");
                }
                if (ctx.flag("missingSpeed")) {
                    causes.add("Possible obstruction, fouling, or misalignment of one of the lane occupancy/speed photo-beams, or a speed-sensor interface fault");
                    checks.add("Visually inspect lane occupancy photo-eyes and reflectors for dirt, moisture, snow, or physical damage; if unobstructed, coordinate with qualified maintenance to check speed-sensor alignment and interface links.");
                    if (!tags.contains("OCCUPANCY-SENSORS")) {
                        tags.add("OCCUPANCY-SENSORS");
                    }
                }
                if (ctx.flag("highModalSpeed")) {
                    causes.add("Vehicle transit speeds frequently exceed twice the 8 kph program target (>16 kph), reducing detection sensitivity (MDQ)");
                    checks.add("Review lane traffic-calming and speed controls (speed bumps, signage, choke points, or drop arms) to bring typical transit speeds closer to 8 kph.");
                    tags.add("TRANSIT-SPEED");
                }
                if (ctx.flag("highGammaAlarmRate") && !stuckAlarm) {
                    causes.add("Possible elevated NORM/medical commerce, unstable background updating, or overly sensitive alarm threshold configuration");
                    checks.add("Review recent alarm adjudications for legitimate NORM/medical traffic, and coordinate with site radiation safety staff before considering any alarm threshold adjustment.");
                    if (!tags.contains("ALARM-RATE-REVIEW")) {
                        tags.add("ALARM-RATE-REVIEW");
                    }
                }
                if (ctx.flag("ghostOccupancy")) {
                    causes.add("Possible flickering occupancy photo-beam, blowing debris, or misaligned pedestrian/vehicle occupancy field of view causing <1s ghost occupancies");
                    checks.add("Visually check the occupancy sensor path for blowing debris, condensation, or loose brackets; if clear, coordinate with qualified maintenance to inspect occupancy sensor alignment and relay behavior.");
                    if (!tags.contains("OCCUPANCY-SENSORS")) {
                        tags.add("OCCUPANCY-SENSORS");
                    }
                }
                if (causes.isEmpty()) {
                    causes.add("Possible occupancy/speed sensor obstruction or misalignment, elevated traffic speed, or lane alarm-rate shift");
                }
                if (checks.isEmpty()) {
                    checks.add("Visually check occupancy sensors for obstructions, review lane speed compliance (target 8 kph), and coordinate with qualified maintenance or radiation safety staff if issues persist.");
                }
                String impact = stuckAlarm
                        ? "Alarming on nearly every occupancy creates severe secondary inspection burden and may indicate a nearby source or baseline/threshold problem."
                        : deadOcc
                        ? "If traffic is passing through an online lane without registering occupancies, screening scans and alarm capture may be missed."
                        : "Excessive transit speed (>16 kph), missing speed readings, brief ghost occupancies, or >3% gamma alarm rates can degrade detection sensitivity (MDQ) or overload secondary inspection.";
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        impact,
                        causes,
                        checks,
                        "Speed mode calculation excludes >100 kph photo-beam window artifacts. Qualified technicians can evaluate vehicle/train break-beam & serial links or pedestrian occupancy sensor alignment if visual checks are clear.",
                        tags
                ));
            }
            case DIAG_CONFIG_OR_REBOOT -> {
                boolean maskDisabled = ctx.flag("detectorMaskDisabled");
                boolean configChanged = ctx.flag("setupConfigChanged");
                boolean reboots = ctx.flag("unexpectedPowerCycles");
                boolean clockSkew = ctx.flag("clockSkew");
                List<String> causes = new ArrayList<>();
                List<String> checks = new ArrayList<>();
                List<String> tags = new ArrayList<>();
                if (maskDisabled) {
                    causes.add("Possible intentional single-channel bypass during servicing, or an unintended setup change masking an active detector offline");
                    tags.add("DETECTOR-MASK");
                }
                if (configChanged) {
                    causes.add("Possible authorized program-mode adjustment during maintenance, or an unlogged controller parameter edit");
                    tags.add("CONFIG-AND-BASELINE");
                }
                if (reboots) {
                    causes.add("Possible momentary lane AC power interruption, loose power connection, or controller restart resetting daily counters");
                    tags.add("POWER-AND-REBOOT");
                }
                if (clockSkew) {
                    causes.add("Possible portal controller internal clock drift or unadjusted time/timezone setting");
                    tags.add("CONTROLLER-CLOCK");
                }
                if (causes.isEmpty()) {
                    causes.add("Possible controller restart, configuration edit, or internal clock offset");
                    tags.add("CONFIG-AND-BASELINE");
                }
                checks.add("Confirm with site maintenance and operations logs whether authorized program-mode servicing, calibration, or a power event occurred at the noted timestamp(s).");
                if (maskDisabled) {
                    checks.add("If no detector bypass was authorized, treat the lane's screening coverage as potentially degraded and coordinate promptly with qualified maintenance or radiation safety staff to verify active detector status.");
                }
                if (configChanged) {
                    checks.add("Verify any changed detection parameters against the site's approved baseline with qualified maintenance or radiation safety staff before making further adjustments.");
                }
                if (reboots) {
                    checks.add("Check lane AC power stability, external breakers, and UPS status; coordinate with qualified maintenance if unscheduled restarts continue.");
                }
                if (clockSkew) {
                    checks.add("Account for the controller clock offset when correlating daily files with camera/OSCAR timestamps, and coordinate clock resynchronization during the next scheduled maintenance visit.");
                }
                tags.add("QUALIFIED-TECH-REVIEW");
                String impact = maskDisabled
                        ? "One or more detector channels appear disabled in controller setup, which directly reduces screening coverage and Minimum Detectable Quantity (MDQ)."
                        : configChanged
                        ? "Controller setup parameters changed; unverified edits can alter alarm sensitivity, nuisance alarm rate, or Minimum Detectable Quantity (MDQ)."
                        : "Unexpected controller restarts or clock skew can cause brief screening gaps, mid-day counter resets, or misaligned daily-file timestamps.";
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        impact,
                        causes,
                        checks,
                        ctx.stringMetric("detail", "Compare observed SG1/SG2/SG3/SN1 setup snapshots and daily occupancy counter resets against maintenance records."),
                        tags
                ));
            }
            case DIAG_GAMMA_SEASONAL -> {
                String path = ctx.stringMetric("triggerPath", "");
                boolean fanoPath = "YOY_FANO_DEGRADATION".equals(path);
                boolean driftPath = "YOY_BASELINE_DRIFT".equals(path);
                boolean growthPath = "SEASONAL_AMPLITUDE_GROWTH".equals(path);
                List<String> causes = new ArrayList<>();
                List<String> checks = new ArrayList<>();
                List<String> tags = new ArrayList<>();
                if (fanoPath) {
                    causes.add("Possible aging high-voltage divider, photomultiplier base, or preamplifier thermal noise intensifying during warm afternoon hours year over year");
                    causes.add("Possible enclosure moisture ingress, connector oxidation, or cabinet cooling degradation elevating 1 Hz count-rate variance under thermal load");
                    checks.add("Inspect exterior cabinet ventilation, sun-shielding, door gaskets, and bottom cable conduit seals for heat buildup or moisture ingress without opening HV assemblies.");
                    checks.add("Compare summer midday/afternoon (12:00-16:00 local) 1 Hz Fano trends against quiet pre-dawn (02:00-05:00 local) baselines and peer lanes in the Lane Trends seasonal view.");
                    checks.add("Coordinate with qualified maintenance or reachback personnel to inspect HV supply/divider stability and PMT signal electronics before warm-season noise triggers Gamma High faults or false alarms.");
                    tags.add("SEASONAL-FANO-DEGRADATION");
                    tags.add("HV-NOISE-AND-STABILITY");
                } else if (driftPath) {
                    causes.add("Possible gradual year-over-year photomultiplier tube (PMT) gain decay, scintillator yellowing/optical coupling aging, or HV supply drift");
                    causes.add("Possible permanent local environment or shielding change near this portal pillar compared to peer lanes over the past year");
                    checks.add("Verify whether new permanent structures, barriers, paving, or recurring parked cargo changed local background around this portal relative to prior years.");
                    checks.add("Review same-calendar-month quiet pre-dawn (02:00-05:00 local) Year-over-Year baselines and peer-normalized drift in Lane Trends.");
                    checks.add("Schedule preventive review with qualified maintenance or reachback personnel to evaluate detector gain/HV stability and whether calibration verification is warranted.");
                    tags.add("YOY-BASELINE-DRIFT");
                    tags.add("DETECTOR-AGING");
                } else {
                    causes.add(growthPath
                            ? "Possible progressive degradation of cabinet thermal insulation, sun-shielding, ventilation, or PMT/HV temperature compensation widening seasonal swings year over year"
                            : "Possible elevated detector thermal gain sensitivity (PMT/HV temperature coefficient) or compromised enclosure thermal shielding relative to site peers");
                    causes.add("Possible deteriorating door seals, blocked ventilation openings, or unshaded direct solar exposure on the portal pillar");
                    checks.add("Perform an external visual check of cabinet sun-shielding, door gaskets, paint/reflective coating, and ventilation openings for damage or heat-load exposure.");
                    checks.add("Review the 12-month seasonal baseline profile and Year-over-Year amplitude trend against the site peer median in Lane Trends.");
                    checks.add("Coordinate with qualified maintenance or reachback personnel to evaluate PMT/HV thermal gain stability before peak summer or winter temperatures erode alarm margin.");
                    tags.add(growthPath ? "SEASONAL-AMPLITUDE-GROWTH" : "SEASONAL-AMPLITUDE");
                    tags.add("THERMAL-GAIN-STABILITY");
                }
                tags.add("QUALIFIED-TECH-REVIEW");
                String impact = fanoPath
                        ? "Rising year-over-year stationary 1 Hz Fano variance during peak afternoon heat signals growing electrical or HV noise that can reduce screening stability and increase nuisance alarms or faults."
                        : driftPath
                        ? "Sustained year-over-year quiet pre-dawn baseline drift relative to peer lanes indicates long-term detector aging or environmental shift that can gradually alter detection sensitivity (MDQ)."
                        : "Excessive or widening annual seasonal gamma background swings indicate heightened thermal sensitivity that can erode detection margin (MDQ) during seasonal temperature extremes.";
                String reachback = fanoPath
                        ? "Stationary within-hour 1 Hz peak-window Fano degraded across >=2 matched Year-over-Year calendar months; compare afternoon vs. pre-dawn Fano and individual g1-g4 channels with qualified technicians to isolate thermally stressed HV/PMT hardware."
                        : driftPath
                        ? "Same-calendar-month quiet pre-dawn (02:00-05:00 local) comparison removes seasonal environmental cycles; review peer-normalized YoY baseline trend and service history before adjusting HV or discriminator settings."
                        : "Annual seasonal amplitude or YoY widening diverged from site peers; compare summer/winter peak-to-quiet deltas and cabinet thermal protection with qualified technicians.";
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        impact,
                        causes,
                        checks,
                        reachback,
                        tags
                ));
            }
            case DIAG_NET_CORRELATED_DROP -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    "Intermittent portal communications drops interrupt live screening telemetry and alarm delivery to OSCAR.",
                    List.of(
                            "Possible shared Ethernet switch, fiber uplink, or media converter interruption",
                            "Possible local lane power interruption or portal controller communications fault if isolated to one lane"
                    ),
                    List.of(
                            "Check shared Ethernet switch port link LEDs, fiber uplinks, and media converters BEFORE servicing individual portals.",
                            "If drops are isolated to a single lane, verify external Ethernet/fiber patch cables and lane AC power status; coordinate with qualified maintenance before opening the portal controller enclosure."
                    ),
                    "Compare correlated multi-lane dropout timestamps first to separate shared switch/fiber faults from single-portal controller communications issues.",
                    List.of("SHARED-NETWORK-FABRIC", "PORTAL-COMMS", "QUALIFIED-TECH-REVIEW")
            ));
            default -> Optional.empty();
        };
    }
}
