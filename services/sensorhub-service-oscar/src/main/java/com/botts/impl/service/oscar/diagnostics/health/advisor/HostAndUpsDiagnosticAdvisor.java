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

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticDomain;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Built-in Layer 2 diagnostic advisor for OSCAR host server storage/SMART, thermals,
 * TLS/backups, UPS power quality, and correlated network infrastructure events.
 */
public final class HostAndUpsDiagnosticAdvisor implements EquipmentDiagnosticAdvisor {

    public static final String ADVISOR_ID = "host-ups";

    @Override
    public String advisorId() {
        return ADVISOR_ID;
    }

    @Override
    public String displayName() {
        return "Host Server, Storage, Network & UPS Advisor";
    }

    @Override
    public List<String> supportedFamilies() {
        return List.of("HOST_SERVER", "UPS_POWER", "NETWORK_SWITCH");
    }

    @Override
    public int priority() {
        return 50;
    }

    @Override
    public boolean supports(EquipmentProfile profile) {
        if (profile == null) {
            return false;
        }
        String text = profile.normalizedSearchText();
        return text.contains("host")
                || text.contains("ups")
                || text.contains("storage")
                || text.contains("network")
                || text.contains("server");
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
            case DIAG_NET_CORRELATED_DROP -> {
                List<String> causes = new ArrayList<>();
                List<String> checks = new ArrayList<>();
                List<String> tags = new ArrayList<>();
                if (ctx.flag("correlatedBurst")) {
                    causes.add("Possible shared Ethernet switch port/power fault, fiber uplink interruption, or common lane power circuit trip");
                    checks.add("Inspect the shared Ethernet switch, fiber uplink transceivers, and lane power circuit BEFORE servicing individual RPMs.");
                    tags.add("SHARED-NETWORK-FABRIC");
                }
                if (ctx.flag("nicDegraded")) {
                    causes.add("Possible host NIC link-speed negotiation downgrade (e.g., 1000 -> 100 Mbps), faulty patch cable, or packet error burst");
                    checks.add("Inspect the OSCAR server NIC cable, SFP/RJ45 port, and switch interface error counters.");
                    tags.add("NIC-LINK");
                }
                if (ctx.flag("ntpDrift")) {
                    causes.add("Possible host NTP/chrony sync loss causing timestamp skew across portals and cameras");
                    checks.add("Verify host NTP/chrony upstream peers and clock discipline status.");
                    tags.add("NTP-SYNC");
                }
                if (ctx.flag("uffSmbIssue")) {
                    causes.add("Possible Cargo UFF SMB share latency spike, NAS congestion, or network authentication error");
                    checks.add("Check Cargo NII NAS reachability, SMBv2/SMBv3 throughput, and switch path congestion.");
                    tags.add("CARGO-UFF-SMB");
                }
                if (ctx.flag("tunnelChurn")) {
                    causes.add("Possible Zero-Trust tunnel or federation uplink instability");
                    checks.add("Verify WAN/site uplink stability and federation hub connectivity; local offline screening remains unaffected.");
                    tags.add("FEDERATION-TUNNEL");
                }
                if (causes.isEmpty()) {
                    causes.add("Possible shared network infrastructure or host link degradation");
                }
                if (checks.isEmpty()) {
                    checks.add("Inspect shared Ethernet switch, uplinks, host NIC, and NTP synchronization.");
                }
                if (tags.isEmpty()) {
                    tags.add("SHARED-NETWORK-FABRIC");
                }
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        "Shared network degradation can simultaneously disrupt multiple lanes, cameras, or time synchronization across the site.",
                        causes,
                        checks,
                        ctx.stringMetric("detail", "Correlated bursts are grouped to suppress redundant per-lane flap alerts."),
                        tags
                ));
            }
            case DIAG_HOST_STORAGE_THERMAL -> {
                List<String> causes = new ArrayList<>();
                List<String> checks = new ArrayList<>();
                List<String> tags = new ArrayList<>();
                if (ctx.flag("smartWear")) {
                    causes.add("Possible NVMe SSD or USB backup drive approaching rated write-endurance limit or reporting media errors");
                    checks.add("Confirm an up-to-date OSCAR_BACKUP external drive is available and coordinate with system administrators to review drive SMART diagnostics and plan preventive storage service.");
                    tags.add("STORAGE-HEALTH");
                }
                if (ctx.flag("thermalThrottle")) {
                    causes.add("Possible server enclosure airflow obstruction, dust buildup, or failing cooling fan causing CPU thermal throttling");
                    checks.add("Inspect external server cabinet ventilation, air filters, cooling fans, and ambient room temperature.");
                    tags.add("HOST-THERMAL");
                }
                if (ctx.flag("diskBurnRate")) {
                    causes.add("Projected disk growth may cross the 85% retention pressure threshold within 30 days");
                    checks.add("Review video/Parquet retention settings and verify scheduled archival cleanup is completing cleanly.");
                    tags.add("STORAGE-CAPACITY");
                }
                if (ctx.flag("staleBackup")) {
                    causes.add("Possible disconnected OSCAR_BACKUP USB drive or failed scheduled incremental backup run");
                    checks.add("Verify the OSCAR_BACKUP USB drive is connected and check host backup service logs.");
                    tags.add("BACKUP-RECENCY");
                }
                if (ctx.flag("tlsExpiry")) {
                    causes.add("HTTPS gateway TLS certificate is approaching expiration");
                    checks.add("Coordinate with system administrators to rotate or renew the OSCAR HTTPS gateway certificate before expiration to avoid browser/client trust interruption.");
                    tags.add("TLS-CERT-EXPIRY");
                }
                if (ctx.flag("inodePressure")) {
                    causes.add("Filesystem inode exhaustion risk from accumulated unsharded media or queue files");
                    checks.add("Inspect df -i inode usage and verify date-sharded bucket layout and retention cleanup are healthy.");
                    tags.add("INODE-CAPACITY");
                }
                if (ctx.flag("backupVerifyFailed")) {
                    causes.add("Most recent USB backup integrity verification failed checksum or snapshot checks");
                    checks.add("Inspect host backup verification logs and run a fresh verified OSCAR_BACKUP sync.");
                    tags.add("BACKUP-INTEGRITY");
                }
                if (ctx.flag("wslVhdxIssue")) {
                    double vhdxBytes = ctx.doubleMetric("wslVhdxBytes", -1.0);
                    double slackBytes = ctx.doubleMetric("wslVhdxSlackBytes", -1.0);
                    double ext4Bytes = ctx.doubleMetric("wslVhdxExt4UsedBytes", -1.0);
                    double gib = 1024.0 * 1024.0 * 1024.0;
                    boolean significantSlack = slackBytes >= 20.0 * gib
                            || (vhdxBytes > 0.0 && slackBytes > 0.0 && (slackBytes / vhdxBytes) >= 0.25);
                    if (significantSlack) {
                        causes.add(String.format(java.util.Locale.US,
                                "Windows WSL 2 virtual disk retains %.1f GiB of reclaimable NTFS slack from prior archives/deletions (%.1f GiB active ext4 data inside %.1f GiB VHDX)",
                                slackBytes / gib, Math.max(0.0, ext4Bytes) / gib, Math.max(0.0, vhdxBytes) / gib));
                        checks.add("Notify an administrator to run Compact WSL Virtual Disk in /health?tab=infrastructure (or .\\oscar-migrate-wsl.ps1 -Mode compact -Confirm COMPACT -WaitForIdleSeconds 600) on AC power during a scheduled maintenance window.");
                    } else if (ext4Bytes > 0.0 && slackBytes >= 0.0) {
                        causes.add(String.format(java.util.Locale.US,
                                "Windows WSL 2 virtual disk growth reflects genuine active ext4 data (%.1f GiB active, only %.1f GiB reclaimable slack)",
                                ext4Bytes / gib, slackBytes / gib));
                        checks.add("Review archive/media retention settings or expand host NTFS storage capacity; VHDX compaction will reclaim minimal space while active ext4 occupancy remains high.");
                    } else {
                        causes.add("Windows WSL 2 virtual disk allocation is elevated relative to available host NTFS headroom");
                        checks.add("Review host disk usage and, if significant reclaimable slack exists, compact the WSL virtual disk from /health?tab=infrastructure or via .\\oscar-migrate-wsl.ps1 -Mode compact -Confirm COMPACT on AC power during a scheduled maintenance window.");
                    }
                    tags.add("WSL-VHDX");
                }
                if (ctx.flag("dockerBackendMemoryRunaway")) {
                    causes.add("Container runtime backend memory RSS exceeded 2 GiB (potential runtime memory leak)");
                    checks.add("Review host runtime memory usage and schedule a clean container runtime restart if RSS continues climbing.");
                    tags.add("CONTAINER-RUNTIME-MEMORY");
                }
                if (ctx.flag("wslGuestMaintenanceDue")) {
                    boolean rebootReq = ctx.flag("wslGuestRebootRequired");
                    int pendingSec = (int) Math.round(ctx.doubleMetric("wslGuestPendingSecurityUpdates", 0.0));
                    long patchAgeDays = Math.round(ctx.doubleMetric("wslGuestPatchAgeDays", -1.0));
                    if (rebootReq) {
                        causes.add("Windows OSCAR-Linux WSL guest has a pending OS restart (/var/run/reboot-required) after security updates");
                    }
                    if (pendingSec > 0) {
                        causes.add("Windows OSCAR-Linux WSL guest has " + pendingSec + " pending security update(s)");
                    }
                    if (patchAgeDays >= 90L) {
                        causes.add("Windows OSCAR-Linux WSL guest has not been patched in " + patchAgeDays + " days");
                    }
                    checks.add("During a brief scheduled maintenance window, open OSCAR Maintenance Utility from the Windows Start Menu (approve the Windows UAC prompt with an Administrator account), run Install OSCAR-Linux Security Updates and/or Restart OSCAR-Linux Safely, and verify /health returns green.");
                    tags.add("WSL-GUEST-MAINTENANCE");
                }
                if (ctx.flag("hostBootPressure")) {
                    double bootPct = ctx.doubleMetric("hostBootUsedPct", 0.0);
                    long bootFreeMib = Math.round(ctx.doubleMetric("hostBootFreeBytes", 0.0) / (1024.0 * 1024.0));
                    causes.add(String.format(java.util.Locale.US,
                            "Ubuntu /boot partition free space is low (%d MiB free, %.1f%% used) from accumulated kernel images",
                            bootFreeMib, bootPct));
                    checks.add("Run 'sudo bash oscar.sh os-patch apply' (or trigger OS Patch in /health?tab=infrastructure) during a planned maintenance window to safely prune obsolete kernels while retaining the running kernel and one fallback kernel.");
                    tags.add("LINUX-BOOT-CAPACITY");
                }
                if (ctx.flag("hostOsMaintenanceDue")) {
                    boolean rebootReq = ctx.flag("hostOsRebootRequired");
                    int pendingSec = (int) Math.round(ctx.doubleMetric("hostOsPendingSecurityUpdates", 0.0));
                    long patchAgeDays = Math.round(ctx.doubleMetric("hostOsPatchAgeDays", -1.0));
                    long cacheAgeDays = Math.round(ctx.doubleMetric("hostOsAptCacheAgeDays", -1.0));
                    long eolDays = Math.round(ctx.doubleMetric("hostOsLtsEolDaysRemaining", 9999.0));
                    if (rebootReq) {
                        causes.add("Ubuntu host has a pending planned reboot (/var/run/reboot-required) to activate updated kernel or system libraries");
                    }
                    if (pendingSec > 0) {
                        causes.add("Ubuntu host has " + pendingSec + " pending security update(s)");
                    }
                    if (patchAgeDays >= 90L || cacheAgeDays >= 90L) {
                        causes.add("Ubuntu host OS patch baseline is over 90 days old (common on air-gapped sites)");
                    }
                    if (eolDays <= 180L) {
                        causes.add("Ubuntu LTS standard security support is approaching or past end of life (" + ctx.stringMetric("hostOsLtsEolDate", "unknown") + ")");
                    }
                    checks.add("During a planned maintenance window on AC mains power, review pending updates in /health?tab=infrastructure (Host OS & Security Patches) or run 'sudo bash oscar.sh os-patch check && sudo bash oscar.sh os-patch apply --reboot' (air-gapped sites: export-manifest -> build-bundle -> apply --bundle ZIP).");
                    tags.add("LINUX-OS-MAINTENANCE");
                }
                if (causes.isEmpty()) {
                    causes.add("Possible host storage, cooling, backup, or TLS maintenance condition");
                }
                if (checks.isEmpty()) {
                    checks.add("Review host SMART metrics, disk capacity, cooling, backup status, and TLS certificate validity.");
                }
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        "Host storage wear, thermal throttling, low disk headroom, stale backups, or expiring TLS certificates threaten long-term continuous recording and UI access.",
                        causes,
                        checks,
                        ctx.stringMetric("detail", "Metrics sourced read-only from /run/oscar-host-health/status.json and gateway TLS inspector (zero docker.sock)."),
                        tags.isEmpty() ? List.of("HOST-STORAGE-THERMAL") : tags
                ));
            }
            case DIAG_UPS_POWER_QUALITY -> {
                List<String> causes = new ArrayList<>();
                List<String> checks = new ArrayList<>();
                List<String> tags = new ArrayList<>(List.of("UPS-POWER-QUALITY"));
                if (ctx.flag("replaceBattery")) {
                    causes.add("UPS controller is reporting a battery health or replacement warning");
                    checks.add("Verify the warning on the UPS front panel or status log and coordinate with facilities/IT support to evaluate the battery pack and schedule service while confirming graceful shutdown thresholds.");
                    tags.add("POWER-AND-BATTERY");
                }
                if (ctx.flag("runtimeDecay")) {
                    causes.add("Possible UPS battery cell aging reducing full-charge hold-up runtime");
                    checks.add("Coordinate with facilities/IT support to evaluate UPS battery hold-up capacity and verify runtime remains safely above graceful PostgreSQL checkpoint shutdown margins.");
                    if (!tags.contains("POWER-AND-BATTERY")) {
                        tags.add("POWER-AND-BATTERY");
                    }
                }
                if (ctx.flag("brownouts") || ctx.flag("outageBursts")) {
                    causes.add("Possible unstable utility mains voltage, brownouts, or recurring site AC interruptions");
                    checks.add("Review facility power conditioning, UPS input voltage logs, and upstream breaker load with facilities staff.");
                    tags.add("UTILITY-POWER-QUALITY");
                }
                if (causes.isEmpty()) {
                    causes.add("Possible utility power instability or UPS battery degradation");
                }
                if (checks.isEmpty()) {
                    checks.add("Review UPS health status, battery age, and facility AC input power quality with facilities/IT support.");
                }
                yield Optional.of(new AdvisorGuidance(
                        ADVISOR_ID,
                        "Frequent brownouts or degraded UPS battery hold-up reduce protection against abrupt server power loss and uncontrolled database shutdowns.",
                        causes,
                        checks,
                        ctx.stringMetric("detail", "Metrics sourced read-only from /run/oscar-ups/status.json."),
                        tags
                ));
            }
            case DIAG_POWER_LOSS_TAMPER -> Optional.of(new AdvisorGuidance(
                    ADVISOR_ID,
                    ctx.flag("shortBatteryRuntime")
                            ? "Site AC power loss with rapid portal dropout (<2 hours) indicates limited portal backup battery margin and heightened risk of immediate lane outage."
                            : "Simultaneous portal tampers or sustained tamper-to-disconnect sequences indicate probable AC power loss across multiple lanes.",
                    List.of(
                            "Possible site-wide AC power outage or tripped lane distribution breaker",
                            ctx.flag("shortBatteryRuntime")
                                    ? "Possible aging portal backup battery depleting well before nominal ~6-8h runtime"
                                    : "Possible portal backup batteries depleting 5-9 hours after AC loss"
                    ),
                    List.of(
                            "Verify facility AC mains, UPS status, and lane power distribution breakers immediately.",
                            "After AC power is restored, coordinate with qualified maintenance to evaluate portal backup battery health and charger status."
                    ),
                    "Multi-lane tamper correlation and tamper-to-disconnect timing elevate power-loss and backup battery capacity awareness.",
                    ctx.flag("shortBatteryRuntime")
                            ? List.of("POWER-AND-BATTERY", "AC-POWER-LOSS", "BACKUP-BATTERY-HEALTH", "QUALIFIED-TECH-REVIEW")
                            : List.of("POWER-AND-BATTERY", "AC-POWER-LOSS")
            ));
            default -> {
                if (ctx.domain() == DiagnosticDomain.HOST || ctx.domain() == DiagnosticDomain.NETWORK) {
                    yield Optional.of(new AdvisorGuidance(
                            ADVISOR_ID,
                            "Host or network condition may affect continuous portal telemetry or data retention.",
                            List.of("Possible host resource, power, or network infrastructure anomaly"),
                            List.of("Inspect host telemetry snapshot, UPS health, and shared network infrastructure."),
                            null,
                            List.of("HOST-UPS")
                    ));
                }
                yield Optional.empty();
            }
        };
    }
}
