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

package com.botts.impl.service.oscar.diagnostics;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNoException;

public class UpsStatusInspectorTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-01T18:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void returnsUnconfiguredWhenFileIsMissingOrConfiguredFalse() throws Exception {
        Path missing = tempFolder.getRoot().toPath().resolve("missing-status.json");
        var missingStatus = new UpsStatusInspector(missing, FIXED_CLOCK).inspect();
        assertFalse(missingStatus.configured());
        assertFalse(missingStatus.available());
        assertFalse(missingStatus.stale());
        assertEquals(UpsStatusInspector.STATUS_UNCONFIGURED, missingStatus.status());
        assertEquals(FIXED_NOW.toString(), missingStatus.checkedAt());

        Path unconfiguredFile = tempFolder.newFile("unconfigured.json").toPath();
        Files.writeString(unconfiguredFile, """
                { "configured": false, "status": "UNCONFIGURED" }
                """, StandardCharsets.UTF_8);
        var unconfiguredStatus = new UpsStatusInspector(unconfiguredFile, FIXED_CLOCK).inspect();
        assertFalse(unconfiguredStatus.configured());
        assertFalse(unconfiguredStatus.available());
        assertFalse(unconfiguredStatus.stale());
        assertEquals(UpsStatusInspector.STATUS_UNCONFIGURED, unconfiguredStatus.status());
        Map<String, Object> map = unconfiguredStatus.toMap();
        assertEquals(Boolean.FALSE, map.get("configured"));
        assertEquals(Boolean.FALSE, map.get("available"));
        assertEquals(Boolean.FALSE, map.get("stale"));
        assertEquals(UpsStatusInspector.STATUS_UNCONFIGURED, map.get("status"));
        assertEquals(FIXED_NOW.toString(), map.get("checkedAt"));
    }

    @Test
    public void rejectsSymlinkedStatusFile() throws Exception {
        Path realTarget = tempFolder.newFile("real-ups.json").toPath();
        Files.writeString(realTarget, """
                {
                  "configured": true,
                  "status": "ONLINE",
                  "updatedAt": "2026-12-01T17:59:50Z"
                }
                """, StandardCharsets.UTF_8);
        Path symlink = tempFolder.getRoot().toPath().resolve("ups-link.json");
        try {
            Files.createSymbolicLink(symlink, realTarget);
        } catch (UnsupportedOperationException e) {
            assumeNoException("Symbolic links are unavailable", e);
        } catch (FileSystemException e) {
            if (java.io.File.separatorChar != '\\'
                    || !"A required privilege is not held by the client".equals(e.getReason())) {
                throw e;
            }
            assumeNoException("Windows does not grant symlink creation privileges", e);
        }
        var linkStatus = new UpsStatusInspector(symlink, FIXED_CLOCK).inspect();
        assertFalse("Symlinked UPS status file must be rejected", linkStatus.configured());
        assertFalse(linkStatus.available());
        assertEquals(UpsStatusInspector.STATUS_UNCONFIGURED, linkStatus.status());
    }

    @Test
    public void rejectsOversizedAndCorruptJsonWithoutThrowing() throws Exception {
        // Oversized (> 64 KiB) rejection
        Path oversized = tempFolder.newFile("oversized-ups.json").toPath();
        String pad = "x".repeat(UpsStatusInspector.MAX_STATUS_FILE_BYTES + 1024);
        Files.writeString(oversized, "{\"configured\":true,\"message\":\"" + pad + "\"}", StandardCharsets.UTF_8);
        var oversizedStatus = new UpsStatusInspector(oversized, FIXED_CLOCK).inspect();
        assertFalse("Oversized UPS status file must be rejected", oversizedStatus.configured());
        assertEquals(UpsStatusInspector.STATUS_UNCONFIGURED, oversizedStatus.status());

        // Corrupt JSON rejection
        Path corrupt = tempFolder.newFile("corrupt-ups.json").toPath();
        Files.writeString(corrupt, "{not valid json", StandardCharsets.UTF_8);
        var corruptStatus = new UpsStatusInspector(corrupt, FIXED_CLOCK).inspect();
        assertFalse(corruptStatus.configured());
        assertEquals(UpsStatusInspector.STATUS_UNCONFIGURED, corruptStatus.status());
    }

    @Test
    public void parsesOnlineOnBatteryLowBatteryCommsLostAndShutdownPolicyFields() throws Exception {
        Path file = tempFolder.newFile("ups-online.json").toPath();
        Files.writeString(file, """
                {
                  "configured": true,
                  "status": "ONLINE",
                  "driver": "nut",
                  "upsName": "oscar-ups",
                  "model": "APC Smart-UPS 1500",
                  "rawStatus": "OL CHRG",
                  "onBattery": false,
                  "lowBattery": false,
                  "replaceBattery": false,
                  "overload": false,
                  "shutdownInProgress": false,
                  "batteryChargePct": 100.0,
                  "batteryRuntimeSeconds": 2400,
                  "loadPct": 28.5,
                  "inputVoltage": 121.4,
                  "shutdownPolicy": {
                    "autoShutdownEnabled": true,
                    "minBatteryPct": 20,
                    "minRuntimeSeconds": 300,
                    "powerOffHost": true
                  },
                  "updatedAt": "2026-12-01T17:59:45Z",
                  "message": "Mains power normal"
                }
                """, StandardCharsets.UTF_8);

        var online = new UpsStatusInspector(file, FIXED_CLOCK).inspect();
        assertTrue(online.configured());
        assertTrue(online.available());
        assertFalse(online.stale());
        assertEquals(UpsStatusInspector.STATUS_ONLINE, online.status());
        assertEquals(Long.valueOf(15L), online.ageSeconds());
        assertEquals(90L, online.staleThresholdSeconds());
        assertEquals("nut", online.driver());
        assertEquals("oscar-ups", online.upsName());
        assertEquals("APC Smart-UPS 1500", online.model());
        assertEquals("OL CHRG", online.rawStatus());
        assertFalse(online.onBattery());
        assertFalse(online.lowBattery());
        assertEquals(Double.valueOf(100.0), online.batteryChargePct());
        assertEquals(Long.valueOf(2400L), online.batteryRuntimeSeconds());
        assertEquals(Double.valueOf(28.5), online.loadPct());
        assertEquals(Double.valueOf(121.4), online.inputVoltage());
        assertNotNull(online.shutdownPolicy());
        assertTrue(online.shutdownPolicy().autoShutdownEnabled());
        assertEquals(Integer.valueOf(20), online.shutdownPolicy().minBatteryPct());
        assertEquals(Integer.valueOf(300), online.shutdownPolicy().minRuntimeSeconds());
        assertTrue(online.shutdownPolicy().powerOffHost());

        // ON_BATTERY
        Files.writeString(file, """
                {
                  "configured": true,
                  "status": "ON_BATTERY",
                  "onBattery": true,
                  "batteryChargePct": 64.0,
                  "batteryRuntimeSeconds": 900,
                  "updatedAt": "2026-12-01T17:59:50Z"
                }
                """, StandardCharsets.UTF_8);
        var onBatt = new UpsStatusInspector(file, FIXED_CLOCK).inspect();
        assertEquals(UpsStatusInspector.STATUS_ON_BATTERY, onBatt.status());
        assertTrue(onBatt.onBattery());
        assertFalse(onBatt.lowBattery());
        assertFalse(onBatt.stale());

        // LOW_BATTERY
        Files.writeString(file, """
                {
                  "configured": true,
                  "status": "LOW_BATTERY",
                  "onBattery": true,
                  "lowBattery": true,
                  "batteryChargePct": 12.0,
                  "batteryRuntimeSeconds": 120,
                  "updatedAt": "2026-12-01T17:59:55Z"
                }
                """, StandardCharsets.UTF_8);
        var lowBatt = new UpsStatusInspector(file, FIXED_CLOCK).inspect();
        assertEquals(UpsStatusInspector.STATUS_LOW_BATTERY, lowBatt.status());
        assertTrue(lowBatt.onBattery());
        assertTrue(lowBatt.lowBattery());

        // COMMS_LOST
        Files.writeString(file, """
                {
                  "configured": true,
                  "status": "COMMS_LOST",
                  "updatedAt": "2026-12-01T17:59:55Z",
                  "message": "USB HID link lost"
                }
                """, StandardCharsets.UTF_8);
        var commsLost = new UpsStatusInspector(file, FIXED_CLOCK).inspect();
        assertEquals(UpsStatusInspector.STATUS_COMMS_LOST, commsLost.status());
        assertFalse(commsLost.stale());
    }

    @Test
    public void marksStalePastThresholdButPreservesShuttingDownEvenWhenStale() throws Exception {
        Path file = tempFolder.newFile("ups-stale.json").toPath();

        // 91s old ONLINE -> elevated to STALE
        Files.writeString(file, """
                {
                  "configured": true,
                  "status": "ONLINE",
                  "updatedAt": "2026-12-01T17:58:29Z"
                }
                """, StandardCharsets.UTF_8);
        var staleOnline = new UpsStatusInspector(file, FIXED_CLOCK, 90L).inspect();
        assertTrue(staleOnline.configured());
        assertTrue(staleOnline.available());
        assertTrue(staleOnline.stale());
        assertEquals(Long.valueOf(91L), staleOnline.ageSeconds());
        assertEquals(UpsStatusInspector.STATUS_STALE, staleOnline.status());
        assertNotNull(staleOnline.message());
        assertTrue(staleOnline.message().toLowerCase().contains("stale"));

        // Missing updatedAt -> STALE
        Files.writeString(file, """
                {
                  "configured": true,
                  "status": "ONLINE"
                }
                """, StandardCharsets.UTF_8);
        var missingTs = new UpsStatusInspector(file, FIXED_CLOCK, 90L).inspect();
        assertTrue(missingTs.stale());
        assertNull(missingTs.ageSeconds());
        assertEquals(UpsStatusInspector.STATUS_STALE, missingTs.status());

        // 600s old SHUTTING_DOWN -> stays SHUTTING_DOWN even though stale == true
        Files.writeString(file, """
                {
                  "configured": true,
                  "status": "SHUTTING_DOWN",
                  "shutdownInProgress": true,
                  "onBattery": true,
                  "lowBattery": true,
                  "updatedAt": "2026-12-01T17:50:00Z",
                  "message": "Graceful OSCAR shutdown initiated"
                }
                """, StandardCharsets.UTF_8);
        var shuttingDown = new UpsStatusInspector(file, FIXED_CLOCK, 90L).inspect();
        assertTrue(shuttingDown.configured());
        assertTrue(shuttingDown.available());
        assertTrue(shuttingDown.stale());
        assertTrue(shuttingDown.shutdownInProgress());
        assertEquals(UpsStatusInspector.STATUS_SHUTTING_DOWN, shuttingDown.status());
        assertEquals("Graceful OSCAR shutdown initiated", shuttingDown.message());
    }

    @Test
    public void resolvesConfiguredStatusPathFromSystemProperty() {
        String prev = System.getProperty(UpsStatusInspector.STATUS_PATH_SYSPROP);
        try {
            System.setProperty(UpsStatusInspector.STATUS_PATH_SYSPROP, "/tmp/custom-oscar-ups.json");
            assertEquals(Path.of("/tmp/custom-oscar-ups.json"), UpsStatusInspector.resolveConfiguredStatusPath());
        } finally {
            if (prev == null) {
                System.clearProperty(UpsStatusInspector.STATUS_PATH_SYSPROP);
            } else {
                System.setProperty(UpsStatusInspector.STATUS_PATH_SYSPROP, prev);
            }
        }
    }
}
