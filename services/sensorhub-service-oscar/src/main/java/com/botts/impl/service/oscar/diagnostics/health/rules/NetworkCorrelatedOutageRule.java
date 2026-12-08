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

package com.botts.impl.service.oscar.diagnostics.health.rules;

import com.botts.impl.service.oscar.diagnostics.health.HostHealthStatusInspector.HostHealthStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.CorrelatedOutageGroup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DisconnectEvent;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.HostHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.BuiltinSubsystemAssessmentRules;
import com.botts.impl.service.oscar.diagnostics.health.rule.RuleParameterDescriptor;
import com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Built-in Rule #16 ({@code DIAG-NET-CORRELATED-DROP}): Correlated Multi-Lane Network Outage
 * &amp; Uplink Health.
 *
 * <p>On Linux, {@code /sys/class/net/<iface>/statistics/rx_dropped} includes benign kernel-dropped
 * multicast, broadcast, VLAN, and unknown-protocol frames (commonly {@code ~50,000-100,000/day}
 * across tens of billions of packets on healthy 1 GbE LAN NICs with zero hardware errors and zero
 * correlated lane drops). Accordingly, software RX drops only flag a NIC issue when correlated with
 * a multi-lane outage burst or physical NIC degradation (hardware RX/TX errors, carrier flaps, or
 * link-speed downgrade), or when they reach an unmistakable sustained catastrophic flood
 * ({@code >= max(500,000, 5,000 * nicErrors24hThreshold)} drops in 24h across {@code >= 2} high-drop
 * hours or a single-hour flood).
 */
public final class NetworkCorrelatedOutageRule implements SubsystemAssessmentRule {

    private static final long CORRELATED_DROP_WINDOW_MS = 3_000L;
    private static final long MIN_STANDALONE_RX_DROP_FLOOD_24H = 500_000L;
    private static final long STANDALONE_RX_DROP_FLOOD_MULTIPLIER = 5_000L;
    private static final long MIN_HIGH_RX_DROP_HOUR_RATE = 50_000L;
    private static final int MIN_SUSTAINED_HIGH_DROP_HOURS = 2;
    private static final List<String> SUPPORTED_FAMILIES = List.of("NETWORK_SWITCH", "HOST_SERVER", "*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofInt(
                    "nicErrors24hThreshold", 100, 10, 100000, "packets",
                    "Host NIC hardware RX/TX errors in 24h (also paired with RX drops during correlated bursts or physical NIC faults; standalone RX-drop floods require >=5000x/24h at >=500k min across >=2 high-drop hours or a single-hour flood)"),
            RuleParameterDescriptor.ofDouble(
                    "ntpOffsetMsThreshold", 500.0, 50.0, 10000.0, "ms",
                    "Maximum host NTP clock offset (ms) before flagging synchronization drift"),
            RuleParameterDescriptor.ofDouble(
                    "uffSmbLatencyMsThreshold", 5000.0, 500.0, 60000.0, "ms",
                    "Cargo UFF SMB P95 latency threshold (ms)"),
            RuleParameterDescriptor.ofInt(
                    "tunnelDrops24hThreshold", 6, 2, 100, "drops",
                    "Zero-Trust federation tunnel disconnects in 24h")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_NET_CORRELATED_DROP;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Correlated Multi-Lane Network Outage & Uplink Health";
    }

    @Override
    public String description() {
        return "Clusters >=3 lanes dropping offline within <=3s and flags host NIC link downgrade/errors, NTP drift, Cargo UFF SMB stalls, and Zero-Trust tunnel churn.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_NET_CORRELATED_DROP;
    }

    @Override
    public List<String> supportedFamilies() {
        return SUPPORTED_FAMILIES;
    }

    @Override
    public boolean supports(EquipmentProfile profile) {
        return true;
    }

    @Override
    public List<RuleParameterDescriptor> parameterDescriptors() {
        return PARAMETERS;
    }

    @Override
    public List<TriggeredAssessment> evaluate(AssessmentContext ctx) {
        return evaluate(ctx, ruleId(), version());
    }

    public static List<CorrelatedOutageGroup> detectCorrelatedOutages(List<DisconnectEvent> events, long minEpochMs) {
        List<DisconnectEvent> filtered = new ArrayList<>();
        for (DisconnectEvent ev : events) {
            if (ev != null && ev.epochMillis() >= minEpochMs) {
                filtered.add(ev);
            }
        }
        filtered.sort(Comparator.comparingLong(DisconnectEvent::epochMillis));

        List<CorrelatedOutageGroup> groups = new ArrayList<>();
        int i = 0;
        while (i < filtered.size()) {
            long startMs = filtered.get(i).epochMillis();
            Map<String, String> laneMap = new LinkedHashMap<>();
            long maxDur = 0L;
            int j = i;
            while (j < filtered.size() && (filtered.get(j).epochMillis() - startMs) <= CORRELATED_DROP_WINDOW_MS) {
                DisconnectEvent ev = filtered.get(j);
                laneMap.put(ev.laneUid(), BuiltInRuleHelpers.safeLabel(ev.laneLabel(), ev.laneUid()));
                if (ev.durationSeconds() > maxDur) maxDur = ev.durationSeconds();
                j++;
            }
            if (laneMap.size() >= 3) {
                String iso = Instant.ofEpochMilli(startMs).toString();
                String summary = String.format(Locale.US,
                        "%d lanes dropped offline within <=3s — inspect shared Ethernet switch, fiber uplink, or lane power circuit before servicing individual RPMs.",
                        laneMap.size());
                groups.add(new CorrelatedOutageGroup(
                        "burst-" + iso,
                        iso,
                        new ArrayList<>(laneMap.keySet()),
                        new ArrayList<>(laneMap.values()),
                        Math.max(1L, maxDur),
                        summary,
                        (int) (CORRELATED_DROP_WINDOW_MS / 1000L)
                ));
                i = j;
            } else {
                i++;
            }
        }
        return groups;
    }

    public static List<TriggeredAssessment> evaluate(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long window24hStart = ctx.evaluatedAtEpochSec() - 86_400L;
        List<CorrelatedOutageGroup> outageGroups = ctx.correlatedOutageGroups();
        List<HostHourRollup> hostRollups = ctx.hostRollups();
        HostHealthStatus hostSnapshot = ctx.hostSnapshot();

        int nicErrors24hThr = ctx.paramInt(ruleId, "nicErrors24hThreshold", 100, 10, 100000);
        double ntpOffsetMsThr = ctx.paramDouble(ruleId, "ntpOffsetMsThreshold", 500.0, 50.0, 10000.0);
        double uffLatencyMsThr = ctx.paramDouble(ruleId, "uffSmbLatencyMsThreshold", 5000.0, 500.0, 60000.0);
        int tunnelDrops24hThr = ctx.paramInt(ruleId, "tunnelDrops24hThreshold", 6, 2, 100);

        boolean correlatedBurst = !outageGroups.isEmpty();
        int maxBurstLanes = 0;
        for (CorrelatedOutageGroup g : outageGroups) {
            if (g.affectedLaneUids().size() > maxBurstLanes) {
                maxBurstLanes = g.affectedLaneUids().size();
            }
        }

        int maxPriorNicSpeed = 0;
        Integer latestNicSpeed = hostSnapshot != null ? hostSnapshot.nicLinkSpeedMbps() : null;
        long nicRxTxErrors24h = 0L;
        long nicRxDropped24h = 0L;
        long maxHourlyNicRxDropped24h = 0L;
        int highDropHours24h = 0;
        long nicCarrierChanges24h = 0L;
        double maxNtpOffsetMs = hostSnapshot != null && hostSnapshot.ntpOffsetMs() != null
                ? Math.abs(hostSnapshot.ntpOffsetMs()) : 0.0;
        int uffErrors24h = 0;
        double maxUffLatencyMs = 0.0;
        int tunnelDrops24h = 0;

        long catastrophicDropFloor24h = Math.max(
                MIN_STANDALONE_RX_DROP_FLOOD_24H,
                (long) nicErrors24hThr * STANDALONE_RX_DROP_FLOOD_MULTIPLIER
        );
        long highDropHourFloor = Math.max(MIN_HIGH_RX_DROP_HOUR_RATE, catastrophicDropFloor24h / 10L);

        for (HostHourRollup r : hostRollups) {
            if (r.nicLinkSpeedMbps != null && r.nicLinkSpeedMbps > maxPriorNicSpeed) {
                maxPriorNicSpeed = r.nicLinkSpeedMbps;
            }
            if (r.bucketHourEpochSec >= window24hStart) {
                if (latestNicSpeed == null && r.nicLinkSpeedMbps != null) {
                    latestNicSpeed = r.nicLinkSpeedMbps;
                }
                nicRxTxErrors24h += Math.max(0L, r.nicRxTxErrorsDelta);
                long hrDrops = Math.max(0L, r.nicRxDroppedDelta);
                nicRxDropped24h += hrDrops;
                if (hrDrops > maxHourlyNicRxDropped24h) {
                    maxHourlyNicRxDropped24h = hrDrops;
                }
                if (hrDrops >= highDropHourFloor) {
                    highDropHours24h++;
                }
                nicCarrierChanges24h += Math.max(0L, r.nicCarrierChangesDelta);
                if (r.ntpMaxOffsetMs != null && Math.abs(r.ntpMaxOffsetMs) > maxNtpOffsetMs) {
                    maxNtpOffsetMs = Math.abs(r.ntpMaxOffsetMs);
                }
                uffErrors24h += Math.max(0, r.uffSmbErrorCount);
                if (r.uffSmbLatencyP95Ms != null && r.uffSmbLatencyP95Ms > maxUffLatencyMs) {
                    maxUffLatencyMs = r.uffSmbLatencyP95Ms;
                }
                tunnelDrops24h += Math.max(0, r.tunnelDisconnectCount);
            }
        }

        boolean linkSpeedDowngraded = maxPriorNicSpeed >= 1000 && latestNicSpeed != null
                && latestNicSpeed > 0 && latestNicSpeed <= 100;
        boolean nicHardwareErrors = nicRxTxErrors24h >= nicErrors24hThr;
        boolean nicCarrierFlaps = nicCarrierChanges24h >= 3L;
        boolean nicPhysicalFault = linkSpeedDowngraded || nicHardwareErrors || nicCarrierFlaps;
        boolean standaloneCatastrophicDropFlood = nicRxDropped24h >= catastrophicDropFloor24h
                && (highDropHours24h >= MIN_SUSTAINED_HIGH_DROP_HOURS
                || maxHourlyNicRxDropped24h >= catastrophicDropFloor24h);
        boolean nicMassiveDrops = standaloneCatastrophicDropFlood
                || ((correlatedBurst || nicPhysicalFault) && nicRxDropped24h >= nicErrors24hThr);
        boolean nicDowngrade = nicPhysicalFault || nicMassiveDrops;
        boolean ntpDrift = maxNtpOffsetMs > ntpOffsetMsThr;
        boolean uffSmbIssue = uffErrors24h >= 5 || maxUffLatencyMs > uffLatencyMsThr;
        boolean tunnelChurn = tunnelDrops24h >= tunnelDrops24hThr;

        if (correlatedBurst || nicDowngrade || ntpDrift || uffSmbIssue || tunnelChurn) {
            List<String> parts = new ArrayList<>();
            List<String> times = new ArrayList<>();
            if (correlatedBurst) {
                parts.add(String.format(Locale.US, "%d correlated multi-lane outage burst(s) (up to %d lanes within <=3s)",
                        outageGroups.size(), maxBurstLanes));
                times.add(outageGroups.get(outageGroups.size() - 1).occurredAt());
            }
            if (nicDowngrade) {
                List<String> nicParts = new ArrayList<>();
                if (linkSpeedDowngraded) {
                    nicParts.add(String.format(Locale.US, "link speed downgraded from %d Mbps to %d Mbps",
                            maxPriorNicSpeed, latestNicSpeed));
                }
                if (nicHardwareErrors) {
                    nicParts.add(String.format(Locale.US, "%d hardware RX/TX errors in 24h", nicRxTxErrors24h));
                }
                if (nicCarrierFlaps) {
                    nicParts.add(String.format(Locale.US, "%d link carrier changes in 24h", nicCarrierChanges24h));
                }
                if (nicMassiveDrops) {
                    nicParts.add(String.format(Locale.US, "%d sustained RX packet drops in 24h", nicRxDropped24h));
                }
                parts.add("host NIC issue (" + String.join(", ", nicParts) + ")");
            }
            if (ntpDrift) {
                parts.add(String.format(Locale.US, "NTP clock offset %.0f ms (>%.0f ms)", maxNtpOffsetMs, ntpOffsetMsThr));
            }
            if (uffSmbIssue) {
                parts.add(String.format(Locale.US, "Cargo UFF SMB errors=%d, p95 latency=%.0f ms", uffErrors24h, maxUffLatencyMs));
            }
            if (tunnelChurn) {
                parts.add(String.format(Locale.US, "Zero-Trust tunnel/peer churn (%d drops/24h)", tunnelDrops24h));
            }
            Severity sev = (maxBurstLanes >= 5 || (correlatedBurst && nicDowngrade)) ? Severity.CRITICAL : Severity.MAINTENANCE;
            String observed = "Shared network infrastructure anomaly: " + String.join("; ", parts) + ".";
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("correlatedBurst", correlatedBurst);
            metrics.put("burstLanes", maxBurstLanes);
            metrics.put("burstCount", outageGroups.size());
            metrics.put("nicIssue", nicDowngrade);
            metrics.put("nicDegraded", nicDowngrade);
            if (latestNicSpeed != null) metrics.put("nicSpeedMbps", latestNicSpeed);
            if (linkSpeedDowngraded) metrics.put("nicPriorSpeedMbps", maxPriorNicSpeed);
            metrics.put("nicLinkDowngraded", linkSpeedDowngraded);
            metrics.put("nicErrors24h", nicRxTxErrors24h);
            metrics.put("nicDropped24h", nicRxDropped24h);
            metrics.put("nicCarrierChanges24h", nicCarrierChanges24h);
            metrics.put("ntpDrift", ntpDrift);
            metrics.put("ntpOffsetMs", SubsystemHealthModels.round1(maxNtpOffsetMs));
            metrics.put("uffIssue", uffSmbIssue);
            metrics.put("uffSmbIssue", uffSmbIssue);
            metrics.put("uffErrors", uffErrors24h);
            metrics.put("uffLatencyMs", SubsystemHealthModels.round1(maxUffLatencyMs));
            metrics.put("tunnelChurn", tunnelChurn);
            metrics.put("tunnelDrops24h", tunnelDrops24h);
            metrics.put("detail", observed);

            return List.of(new TriggeredAssessment(
                    DtcCode.DIAG_NET_CORRELATED_DROP,
                    sev,
                    "site:network",
                    "Site Network & Uplinks",
                    null,
                    "NETWORK_SWITCH",
                    "host-network",
                    Math.max(1, outageGroups.size() + (nicDowngrade ? 1 : 0) + (ntpDrift ? 1 : 0)),
                    7,
                    Math.max(maxBurstLanes, Math.max(outageGroups.size(), maxNtpOffsetMs / 100.0)),
                    observed,
                    metrics,
                    null,
                    times,
                    ruleId,
                    ruleVersion,
                    null
            ));
        }
        return List.of();
    }
}
