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

import com.botts.impl.service.oscar.diagnostics.health.HostHealthStatusInspector.HostHealthStatus;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticDomain;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.SubsystemType;
import com.botts.impl.service.oscar.diagnostics.health.advisor.AdvisorGuidance;
import com.botts.impl.service.oscar.diagnostics.health.advisor.DiagnosticContext;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;
import com.botts.impl.service.oscar.diagnostics.health.advisor.HostAndUpsDiagnosticAdvisor;
import com.botts.impl.service.oscar.diagnostics.health.rule.AssessmentContext;
import com.botts.impl.service.oscar.diagnostics.health.rule.TriggeredAssessment;
import com.botts.impl.service.oscar.diagnostics.health.rules.HostStorageThermalRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for v4.4.0 extended SCADA host telemetry fields ({@code ORNL/oscar#260}) in
 * {@link HostHealthStatusInspector}, {@link HostStorageThermalRule} (Rule #17), and
 * {@link HostAndUpsDiagnosticAdvisor}.
 */
public class HostHealthExtendedScadaTelemetryTest {

    private static final Instant NOW = Instant.parse("2026-12-09T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void parsesAll13ExtendedScadaFieldsAndExposesInToMap() throws Exception {
        Path statusFile = tmp.newFile("status.json").toPath();
        Files.writeString(statusFile, """
                {
                  "updatedAt": "2026-12-09T11:58:00Z",
                  "osFamily": "windows-wsl2",
                  "diskUsedPct": 42.5,
                  "inodeUsedPct": 83.4,
                  "inodeUsedCount": 834000,
                  "inodeTotalCount": 1000000,
                  "maxFlatDirEntries": 12450,
                  "backupLastVerifiedAt": "2026-12-09T03:00:00Z",
                  "backupVerifyPassed": false,
                  "backupVerifyMessage": "pg_restore checksum mismatch on table obs_stage",
                  "containerRuntime": "wsl2-docker-ce",
                  "wslVhdxBytes": 161061273600,
                  "wslVhdxSparse": false,
                  "dockerBackendRssBytes": 3221225472,
                  "vmmemWslBytes": 6442450944,
                  "hostWatchdogActive": true
                }
                """, StandardCharsets.UTF_8);

        HostHealthStatusInspector inspector = new HostHealthStatusInspector(
                statusFile, FIXED_CLOCK, HostHealthStatusInspector.DEFAULT_STALE_THRESHOLD_SECONDS);
        HostHealthStatus status = inspector.inspect();

        assertTrue(status.available());
        assertFalse(status.stale());
        assertEquals(83.4, status.inodeUsedPct(), 0.001);
        assertEquals(Long.valueOf(834_000L), status.inodeUsedCount());
        assertEquals(Long.valueOf(1_000_000L), status.inodeTotalCount());
        assertEquals(Long.valueOf(12_450L), status.maxFlatDirEntries());
        assertEquals("2026-12-09T03:00:00Z", status.backupLastVerifiedAt());
        assertEquals(Boolean.FALSE, status.backupVerifyPassed());
        assertEquals("pg_restore checksum mismatch on table obs_stage", status.backupVerifyMessage());
        assertEquals("wsl2-docker-ce", status.containerRuntime());
        assertEquals(Long.valueOf(161_061_273_600L), status.wslVhdxBytes());
        assertEquals(Boolean.FALSE, status.wslVhdxSparse());
        assertEquals(Long.valueOf(3_221_225_472L), status.dockerBackendRssBytes());
        assertEquals(Long.valueOf(6_442_450_944L), status.vmmemWslBytes());
        assertEquals(Boolean.TRUE, status.hostWatchdogActive());

        Map<String, Object> map = status.toMap();
        assertEquals(83.4, ((Number) map.get("inodeUsedPct")).doubleValue(), 0.001);
        assertEquals(834_000L, ((Number) map.get("inodeUsedCount")).longValue());
        assertEquals(1_000_000L, ((Number) map.get("inodeTotalCount")).longValue());
        assertEquals(12_450L, ((Number) map.get("maxFlatDirEntries")).longValue());
        assertEquals("2026-12-09T03:00:00Z", map.get("backupLastVerifiedAt"));
        assertEquals(Boolean.FALSE, map.get("backupVerifyPassed"));
        assertEquals("pg_restore checksum mismatch on table obs_stage", map.get("backupVerifyMessage"));
        assertEquals("wsl2-docker-ce", map.get("containerRuntime"));
        assertEquals(161_061_273_600L, ((Number) map.get("wslVhdxBytes")).longValue());
        assertEquals(Boolean.FALSE, map.get("wslVhdxSparse"));
        assertEquals(3_221_225_472L, ((Number) map.get("dockerBackendRssBytes")).longValue());
        assertEquals(6_442_450_944L, ((Number) map.get("vmmemWslBytes")).longValue());
        assertEquals(Boolean.TRUE, map.get("hostWatchdogActive"));
    }

    @Test
    public void omitsAbsentExtendedScadaFieldsAndPreservesLegacy30ArgConstructor() throws Exception {
        Path statusFile = tmp.newFile("legacy-status.json").toPath();
        Files.writeString(statusFile, """
                {
                  "updatedAt": "2026-12-09T11:58:00Z",
                  "osFamily": "linux",
                  "diskUsedPct": 31.0
                }
                """, StandardCharsets.UTF_8);

        HostHealthStatusInspector inspector = new HostHealthStatusInspector(
                statusFile, FIXED_CLOCK, HostHealthStatusInspector.DEFAULT_STALE_THRESHOLD_SECONDS);
        HostHealthStatus status = inspector.inspect();

        assertTrue(status.available());
        assertNull(status.inodeUsedPct());
        assertNull(status.inodeUsedCount());
        assertNull(status.inodeTotalCount());
        assertNull(status.maxFlatDirEntries());
        assertNull(status.backupLastVerifiedAt());
        assertNull(status.backupVerifyPassed());
        assertNull(status.backupVerifyMessage());
        assertNull(status.containerRuntime());
        assertNull(status.wslVhdxBytes());
        assertNull(status.wslVhdxSparse());
        assertNull(status.dockerBackendRssBytes());
        assertNull(status.vmmemWslBytes());
        assertNull(status.hostWatchdogActive());

        Map<String, Object> map = status.toMap();
        assertFalse(map.containsKey("inodeUsedPct"));
        assertFalse(map.containsKey("backupVerifyPassed"));
        assertFalse(map.containsKey("wslVhdxBytes"));
        assertFalse(map.containsKey("dockerBackendRssBytes"));
        assertFalse(map.containsKey("hostWatchdogActive"));

        HostHealthStatus legacy = new HostHealthStatus(
                true, true, false, 900L, 12L, "2026-12-09T11:59:48Z", "2026-12-09T12:00:00Z",
                "linux", "Samsung NVMe", 10.0, 99.0, 0L, 1L, 41.0, 12.0,
                null, 2.0, true, 30.0, 300L, 1000L, 55.0, 0L,
                1000, 0L, 0L, 0L, 0.5, true, "ok");
        assertNull(legacy.inodeUsedPct());
        assertNull(legacy.hostWatchdogActive());
    }

    @Test
    public void hostStorageThermalRulePreservesParameterCountAndDetectsInodeAndBackupFailure() {
        HostStorageThermalRule rule = new HostStorageThermalRule();
        assertEquals("Rule #17 must preserve the canonical 5 parameter descriptors", 5, rule.parameterDescriptors().size());

        HostHealthStatus warnInode = healthyHostWith(82.5, null, null, null, null);
        List<TriggeredAssessment> warnResult = rule.evaluate(contextWith(warnInode));
        assertEquals(1, warnResult.size());
        assertEquals(Severity.MAINTENANCE, warnResult.get(0).severity());
        assertEquals(DtcCode.DIAG_HOST_STORAGE_THERMAL, warnResult.get(0).code());
        assertEquals(Boolean.TRUE, warnResult.get(0).metrics().get("inodePressure"));

        HostHealthStatus critInode = healthyHostWith(92.0, null, null, null, null);
        List<TriggeredAssessment> critResult = rule.evaluate(contextWith(critInode));
        assertEquals(1, critResult.size());
        assertEquals(Severity.CRITICAL, critResult.get(0).severity());

        HostHealthStatus failedBackup = healthyHostWith(20.0, Boolean.FALSE, null, null, null);
        List<TriggeredAssessment> backupResult = rule.evaluate(contextWith(failedBackup));
        assertEquals(1, backupResult.size());
        assertEquals(Severity.MAINTENANCE, backupResult.get(0).severity());
        assertEquals(Boolean.TRUE, backupResult.get(0).metrics().get("backupVerifyFailed"));
    }

    @Test
    public void hostStorageThermalRuleDetectsWslVhdxAndDockerBackendRssPressureAndAdvisorGuides() {
        HostStorageThermalRule rule = new HostStorageThermalRule();
        long gib = 1024L * 1024L * 1024L;

        // Healthy non-sparse dynamic VHDX with ample host disk headroom must emit ZERO false alerts
        HostHealthStatus healthyNonSparseVhdx = healthyHostWith(10.0, Boolean.TRUE, 40L * gib, Boolean.FALSE, 512L * 1024L * 1024L, 45.0);
        assertTrue("Healthy non-sparse 40 GiB VHDX must not alert", rule.evaluate(contextWith(healthyNonSparseVhdx)).isEmpty());

        HostHealthStatus tenYearNonSparseHealthyDisk = healthyHostWith(10.0, Boolean.TRUE, 260L * gib, Boolean.FALSE, 512L * 1024L * 1024L, 55.0);
        assertTrue("260 GiB non-sparse VHDX with 55% host disk must not false-alarm", rule.evaluate(contextWith(tenYearNonSparseHealthyDisk)).isEmpty());

        // Pressured VHDX (>=200 GiB with host disk >=75%) triggers MAINTENANCE
        HostHealthStatus pressuredVhdx = healthyHostWith(10.0, Boolean.TRUE, 220L * gib, Boolean.FALSE, 512L * 1024L * 1024L, 78.0);
        List<TriggeredAssessment> warnResult = rule.evaluate(contextWith(pressuredVhdx));
        assertEquals(1, warnResult.size());
        assertEquals(Severity.MAINTENANCE, warnResult.get(0).severity());
        assertEquals(Boolean.TRUE, warnResult.get(0).metrics().get("wslVhdxIssue"));

        // Extreme absolute VHDX (>=500 GiB) triggers MAINTENANCE even below 75% host disk
        HostHealthStatus largeAbsoluteVhdx = healthyHostWith(10.0, Boolean.TRUE, 520L * gib, Boolean.FALSE, 512L * 1024L * 1024L, 65.0);
        List<TriggeredAssessment> absWarnResult = rule.evaluate(contextWith(largeAbsoluteVhdx));
        assertEquals(1, absWarnResult.size());
        assertEquals(Severity.MAINTENANCE, absWarnResult.get(0).severity());
        assertEquals(Boolean.TRUE, absWarnResult.get(0).metrics().get("wslVhdxIssue"));

        // Critical VHDX (>=400 GiB with >=85% disk, or >=750 GiB) plus runaway Docker backend RSS triggers CRITICAL
        HostHealthStatus bloatedVhdxAndRss = healthyHostWith(15.0, Boolean.TRUE, 420L * gib, Boolean.FALSE, 5L * gib, 86.0);
        List<TriggeredAssessment> critResult = rule.evaluate(contextWith(bloatedVhdxAndRss));
        assertEquals(1, critResult.size());
        assertEquals(Severity.CRITICAL, critResult.get(0).severity());
        assertEquals(Boolean.TRUE, critResult.get(0).metrics().get("wslVhdxIssue"));
        assertEquals(Boolean.TRUE, critResult.get(0).metrics().get("dockerBackendMemoryRunaway"));

        HostAndUpsDiagnosticAdvisor advisor = new HostAndUpsDiagnosticAdvisor();
        DiagnosticContext diagCtx = new DiagnosticContext(
                DtcCode.DIAG_HOST_STORAGE_THERMAL.code(),
                DiagnosticDomain.HOST,
                Severity.CRITICAL,
                SubsystemType.STORAGE,
                new EquipmentProfile("HOST_SERVER", "HostHealthStatusInspector", "OSCAR Host", "STORAGE", "host", "OSCAR Host"),
                critResult.get(0).observedText(),
                Map.of(
                        "inodePressure", true,
                        "backupVerifyFailed", true,
                        "wslVhdxIssue", true,
                        "dockerBackendMemoryRunaway", true
                ));
        Optional<AdvisorGuidance> guidance = advisor.advise(diagCtx);
        assertTrue(guidance.isPresent());
        assertNotNull(guidance.get().possibleCauses());
        assertTrue(guidance.get().referenceTags().contains("INODE-CAPACITY"));
        assertTrue(guidance.get().referenceTags().contains("BACKUP-INTEGRITY"));
        assertTrue(guidance.get().referenceTags().contains("WSL-VHDX"));
        assertTrue(guidance.get().referenceTags().contains("CONTAINER-RUNTIME-MEMORY"));
        assertTrue("Advisor must guide operator to -Mode compact on AC power",
                guidance.get().recommendedChecks().stream().anyMatch(c -> c.contains("-Mode compact")));
        assertTrue("Advisor must never recommend enabling unsafe WSL 2 sparse VHDX mode",
                guidance.get().recommendedChecks().stream().noneMatch(c -> c.toLowerCase(java.util.Locale.ROOT).contains("enable wsl 2 sparse")));
    }

    @Test
    public void parsesWslVhdxStorageRealityFieldsAndDifferentiatesSlackVsActiveData() throws Exception {
        long gib = 1024L * 1024L * 1024L;
        Path statusFile = tmp.newFile("status-vhdx-reality.json").toPath();
        Files.writeString(statusFile, """
                {
                  "updatedAt": "2026-12-09T11:58:00Z",
                  "osFamily": "windows-wsl2",
                  "diskUsedPct": 79.5,
                  "containerRuntime": "wsl-native",
                  "wslVhdxBytes": %d,
                  "wslVhdxSparse": false,
                  "wslVhdxExt4UsedBytes": %d,
                  "wslVhdxSlackBytes": %d
                }
                """.formatted(240L * gib, 150L * gib, 90L * gib), StandardCharsets.UTF_8);

        HostHealthStatusInspector inspector = new HostHealthStatusInspector(
                statusFile, FIXED_CLOCK, HostHealthStatusInspector.DEFAULT_STALE_THRESHOLD_SECONDS);
        HostHealthStatus status = inspector.inspect();
        assertEquals(Long.valueOf(240L * gib), status.wslVhdxBytes());
        assertEquals(Long.valueOf(150L * gib), status.wslVhdxExt4UsedBytes());
        assertEquals(Long.valueOf(90L * gib), status.wslVhdxSlackBytes());
        assertEquals(150L * gib, ((Number) status.toMap().get("wslVhdxExt4UsedBytes")).longValue());
        assertEquals(90L * gib, ((Number) status.toMap().get("wslVhdxSlackBytes")).longValue());

        HostStorageThermalRule rule = new HostStorageThermalRule();
        List<TriggeredAssessment> assessed = rule.evaluate(contextWith(status));
        assertEquals(1, assessed.size());
        assertTrue(assessed.get(0).observedText().contains("active ext4"));
        assertTrue(assessed.get(0).observedText().contains("reclaimable slack"));
        assertEquals(Long.valueOf(150L * gib), assessed.get(0).metrics().get("wslVhdxExt4UsedBytes"));
        assertEquals(Long.valueOf(90L * gib), assessed.get(0).metrics().get("wslVhdxSlackBytes"));

        HostAndUpsDiagnosticAdvisor advisor = new HostAndUpsDiagnosticAdvisor();
        Optional<AdvisorGuidance> slackGuidance = advisor.advise(new DiagnosticContext(
                DtcCode.DIAG_HOST_STORAGE_THERMAL.code(),
                DiagnosticDomain.HOST,
                Severity.MAINTENANCE,
                SubsystemType.STORAGE,
                new EquipmentProfile("HOST_SERVER", "HostHealthStatusInspector", "OSCAR Host", "STORAGE", "host", "OSCAR Host"),
                assessed.get(0).observedText(),
                assessed.get(0).metrics()));
        assertTrue(slackGuidance.isPresent());
        assertTrue(slackGuidance.get().possibleCauses().stream().anyMatch(c -> c.contains("reclaimable NTFS slack")));
        assertTrue(slackGuidance.get().recommendedChecks().stream().anyMatch(c -> c.contains("Compact WSL Virtual Disk")));

        // Genuine active ext4 growth (low slack) guides retention/capacity expansion instead of compaction
        Optional<AdvisorGuidance> activeGrowthGuidance = advisor.advise(new DiagnosticContext(
                DtcCode.DIAG_HOST_STORAGE_THERMAL.code(),
                DiagnosticDomain.HOST,
                Severity.MAINTENANCE,
                SubsystemType.STORAGE,
                new EquipmentProfile("HOST_SERVER", "HostHealthStatusInspector", "OSCAR Host", "STORAGE", "host", "OSCAR Host"),
                "elevated",
                Map.of(
                        "wslVhdxIssue", true,
                        "wslVhdxBytes", 240L * gib,
                        "wslVhdxExt4UsedBytes", 235L * gib,
                        "wslVhdxSlackBytes", 5L * gib
                )));
        assertTrue(activeGrowthGuidance.isPresent());
        assertTrue(activeGrowthGuidance.get().possibleCauses().stream().anyMatch(c -> c.contains("genuine active ext4 data")));
        assertTrue(activeGrowthGuidance.get().recommendedChecks().stream().anyMatch(c -> c.contains("retention settings")));
    }

    @Test
    public void parsesWslGuestMaintenanceFieldsTriggersMaintenanceAndAdvisesGuiUtility() throws Exception {
        Path statusFile = tmp.newFile("status-wsl-guest-maint.json").toPath();
        Files.writeString(statusFile, """
                {
                  "updatedAt": "2026-12-09T11:58:00Z",
                  "osFamily": "Microsoft Windows 11 Enterprise",
                  "diskUsedPct": 52.0,
                  "containerRuntime": "windows-wsl-native",
                  "wslGuestRebootRequired": true,
                  "wslGuestPendingSecurityUpdates": 4,
                  "wslGuestLastPatchedAt": "2026-08-01T00:00:00Z"
                }
                """, StandardCharsets.UTF_8);

        HostHealthStatusInspector inspector = new HostHealthStatusInspector(
                statusFile, FIXED_CLOCK, HostHealthStatusInspector.DEFAULT_STALE_THRESHOLD_SECONDS);
        HostHealthStatus status = inspector.inspect();
        assertEquals(Boolean.TRUE, status.wslGuestRebootRequired());
        assertEquals(Integer.valueOf(4), status.wslGuestPendingSecurityUpdates());
        assertEquals("2026-08-01T00:00:00Z", status.wslGuestLastPatchedAt());
        assertEquals(Boolean.TRUE, status.toMap().get("wslGuestRebootRequired"));
        assertEquals(4, ((Number) status.toMap().get("wslGuestPendingSecurityUpdates")).intValue());
        assertEquals("2026-08-01T00:00:00Z", status.toMap().get("wslGuestLastPatchedAt"));

        HostStorageThermalRule rule = new HostStorageThermalRule();
        List<TriggeredAssessment> assessed = rule.evaluate(contextWith(status));
        assertEquals(1, assessed.size());
        assertEquals("Guest maintenance must be MAINTENANCE, never CRITICAL", Severity.MAINTENANCE, assessed.get(0).severity());
        assertTrue(assessed.get(0).observedText().contains("OSCAR-Linux restart required"));
        assertTrue(assessed.get(0).observedText().contains("4 pending security update(s)"));
        assertEquals(Boolean.TRUE, assessed.get(0).metrics().get("wslGuestMaintenanceDue"));

        HostAndUpsDiagnosticAdvisor advisor = new HostAndUpsDiagnosticAdvisor();
        Optional<AdvisorGuidance> guidance = advisor.advise(new DiagnosticContext(
                DtcCode.DIAG_HOST_STORAGE_THERMAL.code(),
                DiagnosticDomain.HOST,
                Severity.MAINTENANCE,
                SubsystemType.STORAGE,
                new EquipmentProfile("HOST_SERVER", "HostHealthStatusInspector", "OSCAR Host", "STORAGE", "host", "OSCAR Host"),
                assessed.get(0).observedText(),
                assessed.get(0).metrics()));
        assertTrue(guidance.isPresent());
        assertTrue(guidance.get().referenceTags().contains("WSL-GUEST-MAINTENANCE"));
        assertTrue(guidance.get().recommendedChecks().stream().anyMatch(c -> c.contains("OSCAR Maintenance Utility")));
    }

    @Test
    public void parsesLinuxOsPatchAndBootFieldsTriggersMaintenanceAndAdvisesOsPatch() throws Exception {
        Path statusFile = tmp.newFile("status-linux-os-maint.json").toPath();
        Files.writeString(statusFile, """
                {
                  "updatedAt": "2026-12-09T11:58:00Z",
                  "osFamily": "Ubuntu 26.04.1 LTS",
                  "diskUsedPct": 41.0,
                  "containerRuntime": "linux-dockerd",
                  "hostBootFreeBytes": 262144000,
                  "hostBootUsedPct": 87.5,
                  "hostOsRebootRequired": true,
                  "hostOsPendingSecurityUpdates": 7,
                  "hostOsPendingTotalUpdates": 11,
                  "hostOsPendingDockerUpdates": 1,
                  "hostOsLastPatchedAt": "2026-08-01T00:00:00Z",
                  "hostOsAptCacheAgeDays": 120,
                  "hostOsLtsEolDate": "2027-04-30",
                  "hostOsDockerHeld": true,
                  "hostOsTpm2LuksActive": true
                }
                """, StandardCharsets.UTF_8);

        HostHealthStatusInspector inspector = new HostHealthStatusInspector(
                statusFile, FIXED_CLOCK, HostHealthStatusInspector.DEFAULT_STALE_THRESHOLD_SECONDS);
        HostHealthStatus status = inspector.inspect();
        assertEquals(Long.valueOf(262144000L), status.hostBootFreeBytes());
        assertEquals(Double.valueOf(87.5), status.hostBootUsedPct());
        assertEquals(Boolean.TRUE, status.hostOsRebootRequired());
        assertEquals(Integer.valueOf(7), status.hostOsPendingSecurityUpdates());
        assertEquals(Integer.valueOf(1), status.hostOsPendingDockerUpdates());
        assertEquals(Integer.valueOf(120), status.hostOsAptCacheAgeDays());
        assertEquals("2027-04-30", status.hostOsLtsEolDate());
        assertEquals(Boolean.TRUE, status.hostOsDockerHeld());
        assertEquals(Boolean.TRUE, status.hostOsTpm2LuksActive());

        HostStorageThermalRule rule = new HostStorageThermalRule();
        List<TriggeredAssessment> assessed = rule.evaluate(contextWith(status));
        assertEquals(1, assessed.size());
        assertEquals(Severity.MAINTENANCE, assessed.get(0).severity());
        assertTrue(assessed.get(0).observedText().contains("/boot partition free space is low"));
        assertTrue(assessed.get(0).observedText().contains("planned Ubuntu reboot required"));
        assertTrue(assessed.get(0).observedText().contains("7 pending Ubuntu security update(s)"));
        assertEquals(Boolean.TRUE, assessed.get(0).metrics().get("hostBootPressure"));
        assertEquals(Boolean.TRUE, assessed.get(0).metrics().get("hostOsMaintenanceDue"));

        HostAndUpsDiagnosticAdvisor advisor = new HostAndUpsDiagnosticAdvisor();
        Optional<AdvisorGuidance> guidance = advisor.advise(new DiagnosticContext(
                DtcCode.DIAG_HOST_STORAGE_THERMAL.code(),
                DiagnosticDomain.HOST,
                Severity.MAINTENANCE,
                SubsystemType.STORAGE,
                new EquipmentProfile("HOST_SERVER", "HostHealthStatusInspector", "OSCAR Host", "STORAGE", "host", "OSCAR Host"),
                assessed.get(0).observedText(),
                assessed.get(0).metrics()));
        assertTrue(guidance.isPresent());
        assertTrue(guidance.get().referenceTags().contains("LINUX-BOOT-CAPACITY"));
        assertTrue(guidance.get().referenceTags().contains("LINUX-OS-MAINTENANCE"));
        assertTrue(guidance.get().recommendedChecks().stream().anyMatch(c -> c.contains("os-patch")));
    }

    private static HostHealthStatus healthyHostWith(
            Double inodeUsedPct,
            Boolean backupVerifyPassed,
            Long wslVhdxBytes,
            Boolean wslVhdxSparse,
            Long dockerBackendRssBytes) {
        return healthyHostWith(inodeUsedPct, backupVerifyPassed, wslVhdxBytes, wslVhdxSparse, dockerBackendRssBytes, 30.0);
    }

    private static HostHealthStatus healthyHostWith(
            Double inodeUsedPct,
            Boolean backupVerifyPassed,
            Long wslVhdxBytes,
            Boolean wslVhdxSparse,
            Long dockerBackendRssBytes,
            Double diskUsedPct) {
        return new HostHealthStatus(
                true, true, false, 900L, 15L,
                "2026-12-09T11:59:45Z", "2026-12-09T12:00:00Z",
                "windows-wsl2", "NVMe", 5.0, 100.0, 0L, 0L, 38.0, 20.0,
                null, 4.0, Boolean.TRUE, diskUsedPct, 300_000_000_000L, 1_000_000_000_000L,
                48.0, 0L, 1000, 0L, 0L, 0L, 0.2, Boolean.TRUE, "ok",
                inodeUsedPct, 100_000L, 1_000_000L, 100L,
                "2026-12-09T03:00:00Z", backupVerifyPassed,
                Boolean.FALSE.equals(backupVerifyPassed) ? "restore verification failed" : "ok",
                "wsl2-docker-ce", wslVhdxBytes, wslVhdxSparse,
                dockerBackendRssBytes, 2L * 1024L * 1024L * 1024L, Boolean.TRUE);
    }

    private static AssessmentContext contextWith(HostHealthStatus status) {
        PeerBaselineNormalizer.PeerBaselineResult emptyBaseline = new PeerBaselineNormalizer.PeerBaselineResult(
                PeerBaselineNormalizer.PEER_MODE_SELF_BASELINE, new java.util.TreeMap<>(), Map.of());
        return new AssessmentContext(
                Map.of(), Map.of(), List.of(), List.of(), List.of(),
                emptyBaseline, Map.of(), List.of(), Map.of(),
                status, null, null, new SubsystemDiagnosticsConfig(), NOW);
    }
}
