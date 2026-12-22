/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package org.sensorhub.impl.security.session;

import com.google.gson.JsonObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.Assert.*;

public class OscarSettingsAuditLogTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void recordsAndQueriesRedactedJsonDiffsNewestFirst() throws Exception {
        Path auditFile = tmp.getRoot().toPath().resolve(".moduledata").resolve(OscarSettingsAuditLog.AUDIT_FILENAME);
        Clock clock = Clock.fixed(Instant.parse("2026-12-14T22:00:00Z"), ZoneOffset.UTC);
        OscarSettingsAuditLog log = new OscarSettingsAuditLog(auditFile, 64 * 1024L, 4, clock);

        JsonObject before = new JsonObject();
        before.addProperty("name", "Lane14");
        before.addProperty("autoStart", true);
        before.addProperty("cameraPassword", "superSecretOld!");
        before.addProperty("rtspUrl", "rtsp://camuser:oldpass@192.0.2.10:554/stream1");

        JsonObject after = new JsonObject();
        after.addProperty("name", "Lane14");
        after.addProperty("autoStart", false);
        after.addProperty("cameraPassword", "superSecretNew!");
        after.addProperty("rtspUrl", "rtsp://camuser:newpass@192.0.2.10:554/stream1");

        List<OscarSettingsAuditLog.FieldChange> diffs = OscarSettingsAuditLog.computeJsonDiff(before, after);
        assertEquals(3, diffs.size());

        log.record("admin", "session", "192.0.2.5", "lane", "update", "LaneConfig",
                "lane-14", "Lane14", "success", 200, diffs, "Updated Lane14 settings");
        log.recordSimple("secadmin", "trusted-tunnel", "192.0.2.6", "user", "delete", "UserAccount",
                "old-op", "old-op", 200, "Deleted user old-op");

        String rawDisk = Files.readString(auditFile);
        assertFalse("Old camera password must never reach disk", rawDisk.contains("superSecretOld!"));
        assertFalse("New camera password must never reach disk", rawDisk.contains("superSecretNew!"));
        assertFalse("RTSP old password must never reach disk", rawDisk.contains("oldpass"));
        assertFalse("RTSP new password must never reach disk", rawDisk.contains("newpass"));
        assertTrue("Redacted marker must be recorded", rawDisk.contains(OscarSettingsAuditLog.REDACTED));

        OscarSettingsAuditLog.QueryResult res = log.query(10, 0, null, null, null, null);
        assertEquals(2, res.totalMatched());
        assertEquals("delete", res.entries().get(0).action);
        assertEquals("update", res.entries().get(1).action);
        assertEquals(List.of("autoStart", "cameraPassword", "rtspUrl"), res.entries().get(1).changedFields);

        OscarSettingsAuditLog.QueryResult filtered = log.query(10, 0, "lane", null, null, "Lane14");
        assertEquals(1, filtered.totalMatched());
        assertEquals("lane-14", filtered.entries().get(0).targetId);

        // Legacy plural/alias category filters resolve to canonical backend category values
        log.recordSimple("admin", "session", "192.0.2.7", "extension", "upload", "EmlPlugin", "eml-1", "EML", 200, "Uploaded EML");
        log.recordSimple("admin", "session", "192.0.2.7", "update", "install", "Release", "v4.5.6", "4.5.6", 200, "Updated");
        log.recordSimple("admin", "session", "192.0.2.7", "token", "create", "ApiToken", "tok-1", "Hub", 200, "Created token");
        assertEquals(1, log.query(10, 0, "users", null, null, null).totalMatched());
        assertEquals(1, log.query(10, 0, "extensions", null, null, null).totalMatched());
        assertEquals(1, log.query(10, 0, "system_update", null, null, null).totalMatched());
        assertEquals(1, log.query(10, 0, "federation", null, null, null).totalMatched());
    }

    @Test
    public void rotatesWithinStrictDiskBoundAndNeutralizesCsvFormulas() throws Exception {
        Path auditFile = tmp.getRoot().toPath().resolve(".moduledata").resolve(OscarSettingsAuditLog.AUDIT_FILENAME);
        OscarSettingsAuditLog log = new OscarSettingsAuditLog(auditFile, 4096L, 2, Clock.systemUTC());

        for (int i = 0; i < 80; i++) {
            log.recordSimple("admin", "session", "192.0.2.9", "module", "update_config", "TestConfig",
                    "mod-" + i, "=HYPERLINK(\"http://evil\",\"bad\")", 200,
                    "Updated module " + i + " with oscar_fed_secret1234567890 token attempt");
        }

        assertTrue("Active file must exist", Files.isRegularFile(auditFile));
        assertTrue("Rotated .1 must exist", Files.isRegularFile(auditFile.resolveSibling(OscarSettingsAuditLog.AUDIT_FILENAME + ".1")));
        assertTrue("Rotated .2 must exist", Files.isRegularFile(auditFile.resolveSibling(OscarSettingsAuditLog.AUDIT_FILENAME + ".2")));
        assertFalse("Rotated .3 must not exceed maxRotatedFiles=2",
                Files.exists(auditFile.resolveSibling(OscarSettingsAuditLog.AUDIT_FILENAME + ".3")));

        OscarSettingsAuditLog.QueryResult res = log.query(200, 0, null, null, null, null);
        assertTrue("Disk usage must stay within strict 3 * 4 KiB cap", res.totalDiskBytes() <= 13_500L);
        assertFalse("Token prefix must be redacted",
                res.entries().stream().anyMatch(e -> e.summary.contains("oscar_fed_secret")));

        assertEquals(OscarSettingsAuditLog.REDACTED,
                OscarSettingsAuditLog.sanitizeDisplayValue("summary", "leaked oscar_mob_secretToken999", 160));
        assertFalse("Inline secret redaction must mask oscar_mob_ tokens",
                OscarSettingsAuditLog.redactInlineSecrets("rejected oscar_mob_abc123.xyz from 10.0.0.1")
                        .contains("oscar_mob_abc123"));

        String csv = OscarSettingsAuditLog.formatCsv(res.entries());
        assertTrue("Formula-leading targetName must be prefixed with apostrophe",
                csv.contains("'=HYPERLINK"));
    }

    @Test
    public void refusesToWriteThroughSymlink() throws Exception {
        Path realTarget = tmp.newFile("outside.txt").toPath();
        Path modDir = tmp.getRoot().toPath().resolve(".moduledata");
        Files.createDirectories(modDir);
        Path symlinkAudit = modDir.resolve(OscarSettingsAuditLog.AUDIT_FILENAME);
        Files.createSymbolicLink(symlinkAudit, realTarget);

        OscarSettingsAuditLog log = new OscarSettingsAuditLog(symlinkAudit);
        log.recordSimple("admin", "session", "127.0.0.1", "module", "delete", "Test", "1", "Test", 200, "Deleted");
        assertEquals("Symlink target must remain empty", 0L, Files.size(realTarget));
    }
}
