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

import com.botts.impl.service.oscar.diagnostics.GatewayTlsCertInspector.GatewayTlsStatus;
import com.botts.impl.service.oscar.diagnostics.health.HostHealthStatusInspector.HostHealthStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Built-in Rule #17 ({@code DIAG-HOST-STORAGE-THERMAL}): Host SMART Wear, Thermal Throttling,
 * Disk Burn &amp; TLS Expiry.
 *
 * <p>Disk exhaustion projection ({@link #computeProjectedDaysTo85PctDisk}) requires both a positive
 * 30-day OLS slope and confirmation from the trailing recent window (7-day and 72-hour growth plus
 * no recent {@code >= 5%} post-cleanup drop from the 7-day peak) so temporary spikes followed by
 * pruning never generate stale exhaustion warnings.
 *
 * <p>CPU thermal throttling hours gate out routine Intel turbo power/package ceiling increments at
 * benign temperatures (for example, {@code delta = 1..3} at {@code 74 C}): an hour is counted only
 * when {@code cpuTempCMax >= 85.0 C} (or severe {@code cpuThermalThrottleDelta >= 20} even if the
 * thermal sensor misreads), or when {@code cpuThermalThrottleDelta >= 5} if no CPU temperature
 * telemetry is available.
 */
public final class HostStorageThermalRule implements SubsystemAssessmentRule {

    private static final double MIN_DISK_PROJECTION_SPAN_DAYS = 3.0;
    private static final long DISK_PROJECTION_WINDOW_SECONDS = 30L * 86_400L;
    private static final long DISK_RECENT_CONFIRM_WINDOW_SECONDS = 7L * 86_400L;
    private static final long DISK_SHORT_CONFIRM_WINDOW_SECONDS = 3L * 86_400L;
    private static final double MIN_RECENT_CONFIRM_SPAN_DAYS = 1.0;
    private static final double MAX_RECENT_PEAK_DROP_PCT = 5.0;
    private static final double MIN_POSITIVE_SLOPE_PCT_PER_DAY = 0.01;

    static final double THERMAL_THROTTLE_MIN_TEMP_C = 85.0;
    static final int THERMAL_THROTTLE_SEVERE_DELTA_FLOOR = 20;
    static final int THERMAL_THROTTLE_NO_TEMP_DELTA_FLOOR = 5;

    static final double INODE_WARN_PCT = 80.0;
    static final double INODE_CRITICAL_PCT = 90.0;
    static final long WSL_VHDX_PRESSURE_WARN_BYTES = 200L * 1024L * 1024L * 1024L;
    static final long WSL_VHDX_ABSOLUTE_WARN_BYTES = 500L * 1024L * 1024L * 1024L;
    static final long WSL_VHDX_PRESSURE_CRITICAL_BYTES = 400L * 1024L * 1024L * 1024L;
    static final long WSL_VHDX_ABSOLUTE_CRITICAL_BYTES = 750L * 1024L * 1024L * 1024L;
    static final double WSL_VHDX_PRESSURE_WARN_DISK_PCT = 75.0;
    static final double WSL_VHDX_PRESSURE_CRITICAL_DISK_PCT = 85.0;
    static final long DOCKER_BACKEND_RSS_WARN_BYTES = 2L * 1024L * 1024L * 1024L;
    static final long DOCKER_BACKEND_RSS_CRITICAL_BYTES = 4L * 1024L * 1024L * 1024L;
    static final long WSL_GUEST_PATCH_STALE_DAYS = 90L;
    private static final double BYTES_PER_GIB = 1024.0 * 1024.0 * 1024.0;

    private static final List<String> SUPPORTED_FAMILIES = List.of("HOST_SERVER", "*");

    private static final List<RuleParameterDescriptor> PARAMETERS = List.of(
            RuleParameterDescriptor.ofDouble(
                    "nvmeWearThresholdPct", 80.0, 50.0, 99.0, "%",
                    "NVMe or USB SSD SMART percentage-used warning threshold"),
            RuleParameterDescriptor.ofDouble(
                    "diskUsedThresholdPct", 85.0, 60.0, 98.0, "%",
                    "Host disk utilization warning threshold"),
            RuleParameterDescriptor.ofDouble(
                    "diskProjectionDaysThreshold", 30.0, 3.0, 180.0, "days",
                    "Projected days remaining until 85% disk utilization warning threshold"),
            RuleParameterDescriptor.ofInt(
                    "thermalThrottleHours24h", 3, 1, 24, "hours",
                    "Hours with actionable CPU thermal throttling in 24h (CPU >=85C, >=20 ticks/hr, or >=5 ticks/hr without temp telemetry)"),
            RuleParameterDescriptor.ofInt(
                    "tlsExpiryDaysThreshold", 30, 3, 90, "days",
                    "Gateway HTTPS TLS certificate days remaining warning threshold")
    );

    @Override
    public String ruleId() {
        return BuiltinSubsystemAssessmentRules.RULE_HOST_STORAGE_THERMAL;
    }

    @Override
    public String version() {
        return BuiltinSubsystemAssessmentRules.BUILTIN_VERSION;
    }

    @Override
    public String displayName() {
        return "Host SMART Wear, Thermal Throttling, Disk Burn & TLS Expiry";
    }

    @Override
    public String description() {
        return "Evaluates NVMe/USB SSD SMART wear & media errors, CPU thermal throttling, projected days to 85% disk utilization, stale verified backups, and gateway TLS certificate expiration.";
    }

    @Override
    public DtcCode targetDtc() {
        return DtcCode.DIAG_HOST_STORAGE_THERMAL;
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

    public static Double computeProjectedDaysTo85PctDisk(List<HostHourRollup> hostRollups, HostHealthStatus latestSnap) {
        Double snapPct = latestSnap != null && latestSnap.diskUsedPct() != null
                && Double.isFinite(latestSnap.diskUsedPct())
                ? latestSnap.diskUsedPct() : null;
        if (snapPct != null && snapPct >= 85.0) {
            return 0.0;
        }
        Double latestRollupPct = null;
        long latestRollupSec = Long.MIN_VALUE;
        if (hostRollups != null && !hostRollups.isEmpty()) {
            for (HostHourRollup r : hostRollups) {
                if (r != null && r.diskUsedPct != null && Double.isFinite(r.diskUsedPct)
                        && r.bucketHourEpochSec >= latestRollupSec) {
                    latestRollupSec = r.bucketHourEpochSec;
                    latestRollupPct = r.diskUsedPct;
                }
            }
        }
        Double currentPct = snapPct != null ? snapPct : latestRollupPct;
        if (currentPct == null) {
            return null;
        }
        if (currentPct >= 85.0) {
            return 0.0;
        }
        if (latestRollupSec == Long.MIN_VALUE || hostRollups == null || hostRollups.size() < 2) {
            return null;
        }
        long windowStartSec = latestRollupSec - DISK_PROJECTION_WINDOW_SECONDS;
        long recent7dStartSec = latestRollupSec - DISK_RECENT_CONFIRM_WINDOW_SECONDS;
        long recent72hStartSec = latestRollupSec - DISK_SHORT_CONFIRM_WINDOW_SECONDS;

        long t0 = Long.MAX_VALUE;
        for (HostHourRollup r : hostRollups) {
            if (r != null && r.diskUsedPct != null && Double.isFinite(r.diskUsedPct)
                    && r.bucketHourEpochSec >= windowStartSec
                    && r.bucketHourEpochSec < t0) {
                t0 = r.bucketHourEpochSec;
            }
        }
        if (t0 == Long.MAX_VALUE) {
            return null;
        }

        List<double[]> fullPoints = new ArrayList<>(); // [dayOffset, diskUsedPct]
        List<double[]> recent7dPoints = new ArrayList<>();
        List<double[]> recent72hPoints = new ArrayList<>();
        double recent7dPeak = currentPct;
        for (HostHourRollup r : hostRollups) {
            if (r != null && r.diskUsedPct != null && Double.isFinite(r.diskUsedPct)
                    && r.bucketHourEpochSec >= windowStartSec) {
                double x = (r.bucketHourEpochSec - t0) / 86_400.0;
                double[] pt = new double[]{x, r.diskUsedPct};
                fullPoints.add(pt);
                if (r.bucketHourEpochSec >= recent7dStartSec) {
                    recent7dPoints.add(pt);
                    if (r.diskUsedPct > recent7dPeak) {
                        recent7dPeak = r.diskUsedPct;
                    }
                }
                if (r.bucketHourEpochSec >= recent72hStartSec) {
                    recent72hPoints.add(pt);
                }
            }
        }

        Double fullSlope = computeOlsSlopePctPerDay(fullPoints, MIN_DISK_PROJECTION_SPAN_DAYS);
        if (fullSlope == null || fullSlope <= MIN_POSITIVE_SLOPE_PCT_PER_DAY) {
            return null;
        }

        // Reject stale pre-cleanup trends when current utilization dropped >= 5% below the recent 7-day peak
        if ((recent7dPeak - currentPct) >= MAX_RECENT_PEAK_DROP_PCT) {
            return null;
        }

        // Confirm that disk usage is still actively growing in the trailing 7-day window (if >=24h span)
        Double recent7dSlope = null;
        if (hasMinimumSpan(recent7dPoints, MIN_RECENT_CONFIRM_SPAN_DAYS)) {
            recent7dSlope = computeOlsSlopePctPerDay(recent7dPoints, MIN_RECENT_CONFIRM_SPAN_DAYS);
            if (recent7dSlope == null || recent7dSlope <= MIN_POSITIVE_SLOPE_PCT_PER_DAY) {
                return null;
            }
        }

        // Confirm that disk usage is still actively growing in the trailing 72-hour window (if >=24h span)
        if (hasMinimumSpan(recent72hPoints, MIN_RECENT_CONFIRM_SPAN_DAYS)) {
            Double recent72hSlope = computeOlsSlopePctPerDay(recent72hPoints, MIN_RECENT_CONFIRM_SPAN_DAYS);
            if (recent72hSlope == null || recent72hSlope <= MIN_POSITIVE_SLOPE_PCT_PER_DAY) {
                return null;
            }
        }

        // Use the conservative minimum of full-window and recent 7-day growth rates so an older
        // temporary spike never inflates post-cleanup exhaustion projections.
        double effectiveSlope = recent7dSlope != null ? Math.min(fullSlope, recent7dSlope) : fullSlope;
        if (effectiveSlope <= MIN_POSITIVE_SLOPE_PCT_PER_DAY) {
            return null;
        }
        return SubsystemHealthModels.round1((85.0 - currentPct) / effectiveSlope);
    }

    private static boolean hasMinimumSpan(List<double[]> points, double minSpanDays) {
        if (points == null || points.size() < 2) {
            return false;
        }
        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        for (double[] pt : points) {
            if (pt[0] < minX) minX = pt[0];
            if (pt[0] > maxX) maxX = pt[0];
        }
        return (maxX - minX) >= minSpanDays;
    }

    private static Double computeOlsSlopePctPerDay(List<double[]> points, double minSpanDays) {
        if (!hasMinimumSpan(points, minSpanDays)) {
            return null;
        }
        double meanX = 0.0;
        double meanY = 0.0;
        for (double[] pt : points) {
            meanX += pt[0];
            meanY += pt[1];
        }
        meanX /= points.size();
        meanY /= points.size();
        double num = 0.0;
        double den = 0.0;
        for (double[] pt : points) {
            double dx = pt[0] - meanX;
            num += dx * (pt[1] - meanY);
            den += dx * dx;
        }
        if (den <= 1e-9) {
            return null;
        }
        return num / den;
    }

    static boolean isActionableThermalThrottleHour(HostHourRollup r) {
        if (r == null || r.cpuThermalThrottleDelta <= 0) {
            return false;
        }
        if (r.cpuTempCMax != null && Double.isFinite(r.cpuTempCMax)) {
            return r.cpuTempCMax >= THERMAL_THROTTLE_MIN_TEMP_C
                    || r.cpuThermalThrottleDelta >= THERMAL_THROTTLE_SEVERE_DELTA_FLOOR;
        }
        return r.cpuThermalThrottleDelta >= THERMAL_THROTTLE_NO_TEMP_DELTA_FLOOR;
    }

    private static double computeActiveRateMetric(
            boolean smartWear,
            Double nvmeWear,
            Double usbWear,
            Double nvmeSpare,
            Long nvmeMediaErrors,
            double nvmeWearThrPct,
            boolean thermalThrottle,
            int throttleHours24h,
            boolean diskBurn,
            Double diskPct,
            Double projectedDaysTo85,
            double diskProjDaysThr,
            boolean staleBackup,
            Double backupAgeH,
            boolean tlsExpiry,
            Integer tlsDays,
            int tlsExpiryDaysThr,
            boolean inodePressure,
            Double inodeUsedPct,
            boolean backupVerifyFailed,
            boolean wslVhdxIssue,
            Long wslVhdxBytes,
            boolean dockerBackendMemoryRunaway,
            Long dockerBackendRssBytes
    ) {
        double rate = 0.0;
        if (smartWear) {
            if (nvmeWear != null && Double.isFinite(nvmeWear) && nvmeWear >= nvmeWearThrPct) {
                rate = Math.max(rate, nvmeWear);
            }
            if (usbWear != null && Double.isFinite(usbWear) && usbWear >= nvmeWearThrPct) {
                rate = Math.max(rate, usbWear);
            }
            if (nvmeSpare != null && Double.isFinite(nvmeSpare) && nvmeSpare <= 15.0) {
                rate = Math.max(rate, 100.0 - nvmeSpare);
            }
            if (nvmeMediaErrors != null && nvmeMediaErrors > 0L) {
                rate = Math.max(rate, nvmeMediaErrors.doubleValue());
            }
        }
        if (thermalThrottle) {
            rate = Math.max(rate, throttleHours24h);
        }
        if (diskBurn) {
            if (diskPct != null && Double.isFinite(diskPct)) {
                rate = Math.max(rate, diskPct);
            } else if (projectedDaysTo85 != null && Double.isFinite(projectedDaysTo85)) {
                rate = Math.max(rate, Math.max(1.0, diskProjDaysThr - projectedDaysTo85 + 1.0));
            }
        }
        if (staleBackup && backupAgeH != null && Double.isFinite(backupAgeH)) {
            rate = Math.max(rate, backupAgeH);
        }
        if (tlsExpiry && tlsDays != null) {
            rate = Math.max(rate, Math.max(1.0, (double) (tlsExpiryDaysThr - tlsDays + 1)));
        }
        if (inodePressure && inodeUsedPct != null && Double.isFinite(inodeUsedPct)) {
            rate = Math.max(rate, inodeUsedPct);
        }
        if (backupVerifyFailed) {
            rate = Math.max(rate, 1.0);
        }
        if (wslVhdxIssue) {
            double gib = wslVhdxBytes != null && wslVhdxBytes > 0L ? (wslVhdxBytes / BYTES_PER_GIB) : 1.0;
            rate = Math.max(rate, gib);
        }
        if (dockerBackendMemoryRunaway && dockerBackendRssBytes != null && dockerBackendRssBytes > 0L) {
            rate = Math.max(rate, dockerBackendRssBytes / BYTES_PER_GIB);
        }
        return Math.max(1.0, SubsystemHealthModels.round2(rate));
    }

    public static List<TriggeredAssessment> evaluate(
            AssessmentContext ctx,
            String ruleId,
            String ruleVersion
    ) {
        long window24hStart = ctx.evaluatedAtEpochSec() - 86_400L;
        List<HostHourRollup> hostRollups = ctx.hostRollups();
        HostHealthStatus snap = ctx.hostSnapshot();
        GatewayTlsStatus tls = ctx.tlsStatus();
        Double projectedDaysTo85 = ctx.projectedDaysTo85PctDisk();

        double nvmeWearThrPct = ctx.paramDouble(ruleId, "nvmeWearThresholdPct", 80.0, 50.0, 99.0);
        double diskUsedThrPct = ctx.paramDouble(ruleId, "diskUsedThresholdPct", 85.0, 60.0, 98.0);
        double diskProjDaysThr = ctx.paramDouble(ruleId, "diskProjectionDaysThreshold", 30.0, 3.0, 180.0);
        int throttleHoursThr = ctx.paramInt(ruleId, "thermalThrottleHours24h", 3, 1, 24);
        int tlsExpiryDaysThr = ctx.paramInt(ruleId, "tlsExpiryDaysThreshold", 30, 3, 90);

        Double nvmeWear = snap != null ? snap.nvmeWearPctUsed() : null;
        Double nvmeSpare = snap != null ? snap.nvmeAvailableSparePct() : null;
        Long nvmeMediaErrors = snap != null ? snap.nvmeMediaErrors() : null;
        Double usbWear = snap != null ? snap.usbBackupWearPctUsed() : null;
        Double backupAgeH = snap != null ? snap.hoursSinceVerifiedBackup() : null;
        Boolean backupEnabled = snap != null ? snap.backupEnabled() : null;
        Double diskPct = snap != null ? snap.diskUsedPct() : null;
        Integer tlsDays = (tls != null && tls.available() && tls.daysRemaining() != null)
                ? tls.daysRemaining().intValue() : null;

        Double inodeUsedPct = snap != null ? snap.inodeUsedPct() : null;
        Long inodeUsedCount = snap != null ? snap.inodeUsedCount() : null;
        Long inodeTotalCount = snap != null ? snap.inodeTotalCount() : null;
        Long maxFlatDirEntries = snap != null ? snap.maxFlatDirEntries() : null;
        String backupLastVerifiedAt = snap != null ? snap.backupLastVerifiedAt() : null;
        Boolean backupVerifyPassed = snap != null ? snap.backupVerifyPassed() : null;
        String backupVerifyMessage = snap != null ? snap.backupVerifyMessage() : null;
        String containerRuntime = snap != null ? snap.containerRuntime() : null;
        Long wslVhdxBytes = snap != null ? snap.wslVhdxBytes() : null;
        Boolean wslVhdxSparse = snap != null ? snap.wslVhdxSparse() : null;
        Long wslVhdxExt4UsedBytes = snap != null ? snap.wslVhdxExt4UsedBytes() : null;
        Long wslVhdxSlackBytes = snap != null ? snap.wslVhdxSlackBytes() : null;
        if (wslVhdxSlackBytes == null && wslVhdxBytes != null && wslVhdxExt4UsedBytes != null) {
            wslVhdxSlackBytes = Math.max(0L, wslVhdxBytes - wslVhdxExt4UsedBytes);
        }
        Long dockerBackendRssBytes = snap != null ? snap.dockerBackendRssBytes() : null;
        Long vmmemWslBytes = snap != null ? snap.vmmemWslBytes() : null;
        Boolean hostWatchdogActive = snap != null ? snap.hostWatchdogActive() : null;
        Boolean wslGuestRebootRequired = snap != null ? snap.wslGuestRebootRequired() : null;
        Integer wslGuestPendingSecurityUpdates = snap != null ? snap.wslGuestPendingSecurityUpdates() : null;
        String wslGuestLastPatchedAt = snap != null ? snap.wslGuestLastPatchedAt() : null;
        Long wslGuestPatchAgeDays = computeIsoAgeDaysOrNull(wslGuestLastPatchedAt, ctx.evaluatedAtEpochSec());
        boolean isWslNativeHost = isWindowsWslNativeRuntime(containerRuntime);
        boolean isLinuxDockerdHost = isLinuxDockerdRuntime(containerRuntime);
        Long hostBootFreeBytes = snap != null ? snap.hostBootFreeBytes() : null;
        Double hostBootUsedPct = snap != null ? snap.hostBootUsedPct() : null;
        Boolean hostOsRebootRequired = snap != null ? snap.hostOsRebootRequired() : null;
        Integer hostOsPendingSecurityUpdates = snap != null ? snap.hostOsPendingSecurityUpdates() : null;
        Integer hostOsPendingDockerUpdates = snap != null ? snap.hostOsPendingDockerUpdates() : null;
        String hostOsLastPatchedAt = snap != null ? snap.hostOsLastPatchedAt() : null;
        Integer hostOsAptCacheAgeDays = snap != null ? snap.hostOsAptCacheAgeDays() : null;
        String hostOsLtsEolDate = snap != null ? snap.hostOsLtsEolDate() : null;
        Long hostOsPatchAgeDays = computeIsoAgeDaysOrNull(hostOsLastPatchedAt, ctx.evaluatedAtEpochSec());
        Long hostOsLtsEolDaysRemaining = computeIsoDateDaysRemainingOrNull(hostOsLtsEolDate, ctx.evaluatedAtEpochSec());

        int throttleHours24h = 0;
        for (HostHourRollup r : hostRollups) {
            if (r.bucketHourEpochSec >= window24hStart) {
                if (isActionableThermalThrottleHour(r)) throttleHours24h++;
                if (nvmeWear == null && r.nvmeWearPctUsed != null) nvmeWear = r.nvmeWearPctUsed;
                if (nvmeSpare == null && r.nvmeAvailableSparePct != null) nvmeSpare = r.nvmeAvailableSparePct;
                if (nvmeMediaErrors == null && r.nvmeMediaErrors != null) nvmeMediaErrors = r.nvmeMediaErrors;
                if (usbWear == null && r.usbBackupWearPctUsed != null) usbWear = r.usbBackupWearPctUsed;
                if (backupAgeH == null && r.hoursSinceVerifiedBackup != null) backupAgeH = r.hoursSinceVerifiedBackup;
                if (backupEnabled == null && r.backupEnabled != null) backupEnabled = r.backupEnabled;
                if (diskPct == null && r.diskUsedPct != null) diskPct = r.diskUsedPct;
                if (tlsDays == null && r.tlsCertDaysRemaining != null) tlsDays = r.tlsCertDaysRemaining;
            }
        }

        boolean smartWear = (nvmeWear != null && nvmeWear >= nvmeWearThrPct)
                || (usbWear != null && usbWear >= nvmeWearThrPct)
                || (nvmeSpare != null && nvmeSpare <= 15.0)
                || (nvmeMediaErrors != null && nvmeMediaErrors > 0L);
        boolean thermalThrottle = throttleHours24h >= throttleHoursThr;
        boolean diskBurn = (projectedDaysTo85 != null && projectedDaysTo85 <= diskProjDaysThr)
                || (diskPct != null && diskPct >= diskUsedThrPct);
        boolean staleBackup = Boolean.TRUE.equals(backupEnabled) && backupAgeH != null && backupAgeH > 48.0;
        boolean tlsExpiry = tlsDays != null && tlsDays <= tlsExpiryDaysThr;
        boolean inodePressure = inodeUsedPct != null && Double.isFinite(inodeUsedPct) && inodeUsedPct >= INODE_WARN_PCT;
        boolean backupVerifyFailed = Boolean.FALSE.equals(backupVerifyPassed);
        boolean wslVhdxWarn = wslVhdxBytes != null
                && ((wslVhdxBytes >= WSL_VHDX_PRESSURE_WARN_BYTES
                        && diskPct != null && Double.isFinite(diskPct) && diskPct >= WSL_VHDX_PRESSURE_WARN_DISK_PCT)
                    || wslVhdxBytes >= WSL_VHDX_ABSOLUTE_WARN_BYTES);
        boolean wslVhdxCritical = wslVhdxBytes != null
                && ((wslVhdxBytes >= WSL_VHDX_PRESSURE_CRITICAL_BYTES
                        && diskPct != null && Double.isFinite(diskPct) && diskPct >= WSL_VHDX_PRESSURE_CRITICAL_DISK_PCT)
                    || wslVhdxBytes >= WSL_VHDX_ABSOLUTE_CRITICAL_BYTES);
        boolean wslVhdxIssue = wslVhdxWarn || wslVhdxCritical;
        boolean dockerBackendMemoryRunaway = dockerBackendRssBytes != null
                && dockerBackendRssBytes >= DOCKER_BACKEND_RSS_WARN_BYTES;
        boolean wslGuestRebootDue = Boolean.TRUE.equals(wslGuestRebootRequired);
        boolean wslGuestUpdatesDue = wslGuestPendingSecurityUpdates != null && wslGuestPendingSecurityUpdates > 0;
        boolean wslGuestPatchStale = isWslNativeHost
                && wslGuestPatchAgeDays != null
                && wslGuestPatchAgeDays >= WSL_GUEST_PATCH_STALE_DAYS;
        boolean wslGuestMaintenanceDue = wslGuestRebootDue || wslGuestUpdatesDue || wslGuestPatchStale;

        final long HOST_BOOT_WARN_FREE_BYTES = 350L * 1024L * 1024L;
        final long HOST_BOOT_CRITICAL_FREE_BYTES = 150L * 1024L * 1024L;
        final long LINUX_OS_PATCH_STALE_DAYS = 90L;
        final long LINUX_LTS_EOL_WARN_DAYS = 180L;
        boolean hostBootPressure = (hostBootFreeBytes != null && hostBootFreeBytes < HOST_BOOT_WARN_FREE_BYTES)
                || (hostBootUsedPct != null && Double.isFinite(hostBootUsedPct) && hostBootUsedPct >= 85.0);
        boolean hostBootCritical = (hostBootFreeBytes != null && hostBootFreeBytes < HOST_BOOT_CRITICAL_FREE_BYTES)
                || (hostBootUsedPct != null && Double.isFinite(hostBootUsedPct) && hostBootUsedPct >= 92.0);
        boolean hostOsRebootDue = Boolean.TRUE.equals(hostOsRebootRequired);
        boolean hostOsUpdatesDue = hostOsPendingSecurityUpdates != null && hostOsPendingSecurityUpdates > 0;
        boolean hostOsPatchStale = isLinuxDockerdHost
                && ((hostOsPatchAgeDays != null && hostOsPatchAgeDays >= LINUX_OS_PATCH_STALE_DAYS)
                    || (hostOsAptCacheAgeDays != null && hostOsAptCacheAgeDays >= LINUX_OS_PATCH_STALE_DAYS));
        boolean hostOsLtsEolWarn = hostOsLtsEolDaysRemaining != null && hostOsLtsEolDaysRemaining <= LINUX_LTS_EOL_WARN_DAYS;
        boolean hostOsLtsEolExpired = hostOsLtsEolDaysRemaining != null && hostOsLtsEolDaysRemaining <= 0L;
        boolean hostOsMaintenanceDue = hostOsRebootDue || hostOsUpdatesDue || hostOsPatchStale || hostOsLtsEolWarn;

        if (smartWear || thermalThrottle || diskBurn || staleBackup || tlsExpiry
                || inodePressure || backupVerifyFailed || wslVhdxIssue || dockerBackendMemoryRunaway
                || wslGuestMaintenanceDue || hostBootPressure || hostOsMaintenanceDue) {
            List<String> parts = new ArrayList<>();
            boolean critical = false;
            if (smartWear) {
                if (nvmeMediaErrors != null && nvmeMediaErrors > 0L) critical = true;
                if (nvmeWear != null && nvmeWear >= 90.0) critical = true;
                if (nvmeSpare != null && nvmeSpare <= 10.0) critical = true;
                parts.add(String.format(Locale.US, "SMART health warning (NVMe wear=%s%%, spare=%s%%, mediaErrors=%s, USB wear=%s%%)",
                        nvmeWear != null ? SubsystemHealthModels.round1(nvmeWear) : "n/a",
                        nvmeSpare != null ? SubsystemHealthModels.round1(nvmeSpare) : "n/a",
                        nvmeMediaErrors != null ? nvmeMediaErrors : "n/a",
                        usbWear != null ? SubsystemHealthModels.round1(usbWear) : "n/a"));
            }
            if (thermalThrottle) {
                parts.add(String.format(Locale.US, "CPU thermal throttling recorded in %d hours of the last 24h", throttleHours24h));
            }
            if (diskBurn) {
                if ((projectedDaysTo85 != null && projectedDaysTo85 <= 7.0) || (diskPct != null && diskPct >= 90.0)) {
                    critical = true;
                }
                if (projectedDaysTo85 != null && projectedDaysTo85 > 0.0) {
                    parts.add(String.format(Locale.US, "disk utilization %.1f%% (projected ~%.1f days to 85%% threshold)",
                            diskPct != null ? diskPct : 0.0, projectedDaysTo85));
                } else {
                    parts.add(String.format(Locale.US, "disk utilization %.1f%% (at or above %.0f%% threshold)",
                            diskPct != null ? diskPct : 0.0, diskUsedThrPct));
                }
            }
            if (staleBackup) {
                parts.add(String.format(Locale.US, "last verified backup is %.1fh old (>48h)", backupAgeH));
            }
            if (backupVerifyFailed) {
                parts.add(backupVerifyMessage != null && !backupVerifyMessage.isBlank()
                        ? "backup verification failed (" + backupVerifyMessage + ")"
                        : "backup verification failed");
            }
            if (tlsExpiry) {
                if (tlsDays <= 7) critical = true;
                parts.add(String.format(Locale.US, "gateway TLS certificate expires in %d day(s)", tlsDays));
            }
            if (inodePressure) {
                if (inodeUsedPct >= INODE_CRITICAL_PCT) {
                    critical = true;
                }
                if (inodeUsedCount != null && inodeTotalCount != null && inodeTotalCount > 0L) {
                    parts.add(String.format(Locale.US, "filesystem inode utilization %.1f%% (%d/%d inodes)",
                            inodeUsedPct, inodeUsedCount, inodeTotalCount));
                } else {
                    parts.add(String.format(Locale.US, "filesystem inode utilization %.1f%%", inodeUsedPct));
                }
            }
            if (wslVhdxIssue) {
                if (wslVhdxCritical) {
                    critical = true;
                }
                String sizeText = wslVhdxBytes != null
                        ? String.format(Locale.US, "%.1f GiB", wslVhdxBytes / BYTES_PER_GIB)
                        : "unknown size";
                String realitySuffix = (wslVhdxExt4UsedBytes != null && wslVhdxSlackBytes != null)
                        ? String.format(Locale.US, ", %.1f GiB active ext4, %.1f GiB reclaimable slack",
                                wslVhdxExt4UsedBytes / BYTES_PER_GIB,
                                wslVhdxSlackBytes / BYTES_PER_GIB)
                        : "";
                if (diskPct != null && Double.isFinite(diskPct)) {
                    parts.add(String.format(Locale.US, "WSL VHDX allocation is elevated (%s%s; host disk at %.1f%%)",
                            sizeText, realitySuffix, diskPct));
                } else {
                    parts.add("WSL VHDX allocation is elevated (" + sizeText + realitySuffix + ")");
                }
            }
            if (dockerBackendMemoryRunaway) {
                if (dockerBackendRssBytes >= DOCKER_BACKEND_RSS_CRITICAL_BYTES) {
                    critical = true;
                }
                parts.add(String.format(Locale.US, "Docker backend RSS %.2f GiB (>= 2.00 GiB threshold)",
                        dockerBackendRssBytes / BYTES_PER_GIB));
            }
            if (wslGuestMaintenanceDue) {
                List<String> guestReasons = new ArrayList<>();
                if (wslGuestRebootDue) {
                    guestReasons.add("OSCAR-Linux restart required");
                }
                if (wslGuestUpdatesDue) {
                    guestReasons.add(wslGuestPendingSecurityUpdates + " pending security update(s)");
                }
                if (wslGuestPatchStale) {
                    guestReasons.add("last patched " + wslGuestPatchAgeDays + " days ago");
                }
                parts.add("WSL guest maintenance due (" + String.join(", ", guestReasons) + ")");
            }
            if (hostBootPressure) {
                if (hostBootCritical) {
                    critical = true;
                }
                long freeMib = hostBootFreeBytes != null ? (hostBootFreeBytes / (1024L * 1024L)) : 0L;
                parts.add(String.format(Locale.US, "/boot partition free space is low (%d MiB free, %s%% used)",
                        freeMib,
                        hostBootUsedPct != null ? SubsystemHealthModels.round1(hostBootUsedPct) : "n/a"));
            }
            if (hostOsMaintenanceDue) {
                if (hostOsLtsEolExpired) {
                    critical = true;
                }
                List<String> osReasons = new ArrayList<>();
                if (hostOsRebootDue) {
                    osReasons.add("planned Ubuntu reboot required");
                }
                if (hostOsUpdatesDue) {
                    osReasons.add(hostOsPendingSecurityUpdates + " pending Ubuntu security update(s)");
                }
                if (hostOsPatchStale) {
                    if (hostOsPatchAgeDays != null && hostOsPatchAgeDays >= LINUX_OS_PATCH_STALE_DAYS) {
                        osReasons.add("last patched " + hostOsPatchAgeDays + " days ago");
                    } else if (hostOsAptCacheAgeDays != null) {
                        osReasons.add("APT cache " + hostOsAptCacheAgeDays + " days old");
                    }
                }
                if (hostOsLtsEolWarn) {
                    osReasons.add(hostOsLtsEolExpired
                            ? "Ubuntu LTS standard support ended (" + hostOsLtsEolDate + ")"
                            : "Ubuntu LTS support ends in " + hostOsLtsEolDaysRemaining + " days (" + hostOsLtsEolDate + ")");
                }
                parts.add("Ubuntu host OS maintenance due (" + String.join(", ", osReasons) + ")");
            }
            String observed = "Host storage/thermal/maintenance warning: " + String.join("; ", parts) + ".";
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("nvmeIssue", smartWear);
            metrics.put("smartWear", smartWear);
            if (nvmeWear != null) metrics.put("nvmeWearPct", SubsystemHealthModels.round1(nvmeWear));
            if (nvmeSpare != null) metrics.put("nvmeSparePct", SubsystemHealthModels.round1(nvmeSpare));
            if (nvmeMediaErrors != null) metrics.put("nvmeMediaErrors", nvmeMediaErrors);
            if (usbWear != null) metrics.put("usbBackupWearPct", SubsystemHealthModels.round1(usbWear));
            metrics.put("thermalThrottle", thermalThrottle);
            metrics.put("thermalThrottleHours24h", throttleHours24h);
            metrics.put("diskPressure", diskBurn);
            metrics.put("diskBurnRate", diskBurn);
            if (diskPct != null) metrics.put("diskUsedPct", SubsystemHealthModels.round1(diskPct));
            if (projectedDaysTo85 != null) metrics.put("diskDaysTo85", SubsystemHealthModels.round1(projectedDaysTo85));
            metrics.put("staleBackup", staleBackup);
            if (backupAgeH != null) metrics.put("backupAgeHours", SubsystemHealthModels.round1(backupAgeH));
            metrics.put("backupVerifyFailed", backupVerifyFailed);
            if (backupVerifyPassed != null) metrics.put("backupVerifyPassed", backupVerifyPassed);
            if (backupLastVerifiedAt != null) metrics.put("backupLastVerifiedAt", backupLastVerifiedAt);
            if (backupVerifyMessage != null) metrics.put("backupVerifyMessage", backupVerifyMessage);
            metrics.put("tlsExpiring", tlsExpiry);
            metrics.put("tlsExpiry", tlsExpiry);
            if (tlsDays != null) metrics.put("tlsDaysRemaining", tlsDays);
            metrics.put("inodePressure", inodePressure);
            if (inodeUsedPct != null) metrics.put("inodeUsedPct", SubsystemHealthModels.round1(inodeUsedPct));
            if (inodeUsedCount != null) metrics.put("inodeUsedCount", inodeUsedCount);
            if (inodeTotalCount != null) metrics.put("inodeTotalCount", inodeTotalCount);
            if (maxFlatDirEntries != null) metrics.put("maxFlatDirEntries", maxFlatDirEntries);
            metrics.put("wslVhdxIssue", wslVhdxIssue);
            if (wslVhdxBytes != null) metrics.put("wslVhdxBytes", wslVhdxBytes);
            if (wslVhdxSparse != null) metrics.put("wslVhdxSparse", wslVhdxSparse);
            if (wslVhdxExt4UsedBytes != null) metrics.put("wslVhdxExt4UsedBytes", wslVhdxExt4UsedBytes);
            if (wslVhdxSlackBytes != null) metrics.put("wslVhdxSlackBytes", wslVhdxSlackBytes);
            metrics.put("dockerBackendMemoryRunaway", dockerBackendMemoryRunaway);
            if (dockerBackendRssBytes != null) metrics.put("dockerBackendRssBytes", dockerBackendRssBytes);
            if (vmmemWslBytes != null) metrics.put("vmmemWslBytes", vmmemWslBytes);
            if (containerRuntime != null) metrics.put("containerRuntime", containerRuntime);
            if (hostWatchdogActive != null) metrics.put("hostWatchdogActive", hostWatchdogActive);
            metrics.put("wslGuestMaintenanceDue", wslGuestMaintenanceDue);
            if (wslGuestRebootRequired != null) metrics.put("wslGuestRebootRequired", wslGuestRebootRequired);
            if (wslGuestPendingSecurityUpdates != null) metrics.put("wslGuestPendingSecurityUpdates", wslGuestPendingSecurityUpdates);
            if (wslGuestLastPatchedAt != null) metrics.put("wslGuestLastPatchedAt", wslGuestLastPatchedAt);
            if (wslGuestPatchAgeDays != null) metrics.put("wslGuestPatchAgeDays", wslGuestPatchAgeDays);
            metrics.put("hostBootPressure", hostBootPressure);
            if (hostBootFreeBytes != null) metrics.put("hostBootFreeBytes", hostBootFreeBytes);
            if (hostBootUsedPct != null) metrics.put("hostBootUsedPct", SubsystemHealthModels.round1(hostBootUsedPct));
            metrics.put("hostOsMaintenanceDue", hostOsMaintenanceDue);
            if (hostOsRebootRequired != null) metrics.put("hostOsRebootRequired", hostOsRebootRequired);
            if (hostOsPendingSecurityUpdates != null) metrics.put("hostOsPendingSecurityUpdates", hostOsPendingSecurityUpdates);
            if (hostOsPendingDockerUpdates != null) metrics.put("hostOsPendingDockerUpdates", hostOsPendingDockerUpdates);
            if (hostOsLastPatchedAt != null) metrics.put("hostOsLastPatchedAt", hostOsLastPatchedAt);
            if (hostOsPatchAgeDays != null) metrics.put("hostOsPatchAgeDays", hostOsPatchAgeDays);
            if (hostOsAptCacheAgeDays != null) metrics.put("hostOsAptCacheAgeDays", hostOsAptCacheAgeDays);
            if (hostOsLtsEolDate != null) metrics.put("hostOsLtsEolDate", hostOsLtsEolDate);
            if (hostOsLtsEolDaysRemaining != null) metrics.put("hostOsLtsEolDaysRemaining", hostOsLtsEolDaysRemaining);
            metrics.put("detail", observed);

            double currentRateMetric = computeActiveRateMetric(
                    smartWear, nvmeWear, usbWear, nvmeSpare, nvmeMediaErrors, nvmeWearThrPct,
                    thermalThrottle, throttleHours24h,
                    diskBurn, diskPct, projectedDaysTo85, diskProjDaysThr,
                    staleBackup, backupAgeH,
                    tlsExpiry, tlsDays, tlsExpiryDaysThr,
                    inodePressure, inodeUsedPct,
                    backupVerifyFailed,
                    wslVhdxIssue, wslVhdxBytes,
                    dockerBackendMemoryRunaway, dockerBackendRssBytes
            );

            return List.of(new TriggeredAssessment(
                    DtcCode.DIAG_HOST_STORAGE_THERMAL,
                    critical ? Severity.CRITICAL : Severity.MAINTENANCE,
                    "host:server",
                    "OSCAR Host Server",
                    null,
                    "HOST_SERVER",
                    snap != null ? snap.osFamily() : null,
                    parts.size(),
                    30,
                    currentRateMetric,
                    observed,
                    metrics,
                    null,
                    List.of(),
                    ruleId,
                    ruleVersion,
                    null
            ));
        }
        return List.of();
    }

    private static boolean isWindowsWslNativeRuntime(String containerRuntime) {
        if (containerRuntime == null || containerRuntime.isBlank()) {
            return false;
        }
        String norm = containerRuntime.trim().toLowerCase(Locale.ROOT);
        return "windows-wsl-native".equals(norm) || "wsl-native".equals(norm) || "oscar-linux".equals(norm);
    }

    private static boolean isLinuxDockerdRuntime(String containerRuntime) {
        if (containerRuntime == null || containerRuntime.isBlank()) {
            return false;
        }
        String norm = containerRuntime.trim().toLowerCase(Locale.ROOT);
        return "linux-dockerd".equals(norm) || "linux".equals(norm);
    }

    private static Long computeIsoDateDaysRemainingOrNull(String isoDate, long evaluatedAtEpochSec) {
        if (isoDate == null || isoDate.isBlank() || evaluatedAtEpochSec <= 0L) {
            return null;
        }
        try {
            long eolSec = java.time.LocalDate.parse(isoDate.trim())
                    .atStartOfDay(java.time.ZoneOffset.UTC)
                    .toEpochSecond();
            return (eolSec - evaluatedAtEpochSec) / 86_400L;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Long computeIsoAgeDaysOrNull(String isoTimestamp, long evaluatedAtEpochSec) {
        if (isoTimestamp == null || isoTimestamp.isBlank() || evaluatedAtEpochSec <= 0L) {
            return null;
        }
        try {
            long tsSec = Instant.parse(isoTimestamp.trim()).getEpochSecond();
            long delta = evaluatedAtEpochSec - tsSec;
            if (delta < 0L) {
                return 0L;
            }
            return delta / 86_400L;
        } catch (Exception ignored) {
            return null;
        }
    }
}
