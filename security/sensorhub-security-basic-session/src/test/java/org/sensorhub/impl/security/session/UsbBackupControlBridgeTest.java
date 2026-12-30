package org.sensorhub.impl.security.session;

import com.google.gson.JsonObject;
import org.junit.After;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies ORNL/oscar#256 host IPC control directory resolution and Training Sandbox
 * in-memory simulation for {@link UsbBackupControlBridge}.
 */
public class UsbBackupControlBridgeTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    @After
    public void tearDown() {
        System.clearProperty("oscar.sandbox.mode");
        System.clearProperty(UsbBackupControlBridge.PROP_CONTROL_DIR);
    }

    @Test
    public void prefersRegularIpcDirAndFallsBackWhenIpcIsAbsent() throws Exception {
        Path root = tmp.newFolder("usb-ipc").toPath();
        Path ipcRoot = Files.createDirectories(root.resolve("run/oscar-host-ipc"));
        Path usbIpc = Files.createDirectories(ipcRoot.resolve("usb-backup-control"));
        Path legacy = root.resolve("legacy/.moduledata/usb-backup-control");
        Path propOverride = root.resolve("prop-override");
        Path envOverride = root.resolve("env-override");

        assertEquals(propOverride, UsbBackupControlBridge.resolveControlDir(
                propOverride.toString(), envOverride.toString(), ipcRoot, legacy));
        assertEquals(envOverride, UsbBackupControlBridge.resolveControlDir(
                null, envOverride.toString(), ipcRoot, legacy));
        assertEquals(usbIpc, UsbBackupControlBridge.resolveControlDir(
                null, null, ipcRoot, legacy));

        // Absent IPC -> falls back to legacy
        assertEquals(legacy, UsbBackupControlBridge.resolveControlDir(
                null, null, root.resolve("missing-ipc"), legacy));
    }

    @Test
    public void rejectsSymlinksWithLegacyFallback() throws Exception {
        Path root = tmp.newFolder("usb-ipc-symlink").toPath();
        Path ipcRoot = Files.createDirectories(root.resolve("run/oscar-host-ipc"));
        Files.createDirectories(ipcRoot.resolve("usb-backup-control"));
        Path legacy = root.resolve("legacy/.moduledata/usb-backup-control");
        Path symIpcRoot = Files.createDirectories(root.resolve("sym-ipc"));
        Path realTarget = Files.createDirectories(root.resolve("real-target"));
        try {
            Files.createSymbolicLink(symIpcRoot.resolve("usb-backup-control"), realTarget);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            Assume.assumeNoException("This host does not permit creating test symlinks", unavailable);
        }
        assertEquals(legacy, UsbBackupControlBridge.resolveControlDir(
                null, null, symIpcRoot, legacy));

        // Symlinked IPC parent root -> rejected -> falls back to legacy
        Path symRootLink = root.resolve("sym-ipc-parent");
        Files.createSymbolicLink(symRootLink, ipcRoot);
        assertEquals(legacy, UsbBackupControlBridge.resolveControlDir(
                null, null, symRootLink, legacy));
    }

    @Test
    public void sandboxModeSimulatesUsbNvmeAndPracticeKeyStrictlyInMemory() throws Exception {
        Path isolatedDir = tmp.newFolder("usb-sandbox-ipc").toPath();
        System.setProperty("oscar.sandbox.mode", "true");
        System.setProperty(UsbBackupControlBridge.PROP_CONTROL_DIR, isolatedDir.toString());

        UsbBackupControlBridge bridge = new UsbBackupControlBridge(null, null);

        // 1. Export key returns watermarked simulated practice key immediately without disk/IPC touches
        String practiceKey = bridge.exportBackupKey("admin");
        assertTrue(practiceKey.contains("OSCAR TRAINING SANDBOX"));
        assertTrue(practiceKey.contains("OSCAR-SANDBOX-PRACTICE-KEY-0000-0000-0000-0000"));
        assertFalse(Files.exists(isolatedDir.resolve("request.json")));

        // 2. Initial simulated status reports virtual USB NVMe carrier in continual mode
        JsonObject initial = bridge.readStatus();
        assertTrue(initial.get("sandboxSimulated").getAsBoolean());
        assertTrue(initial.get("agentActive").getAsBoolean());
        assertTrue(initial.get("configured").getAsBoolean());
        assertEquals("continual", initial.get("mode").getAsString());
        assertEquals("ATTACHED", initial.get("driveState").getAsString());
        assertEquals("OSCAR-SANDBOX-NVME", initial.get("fsUuid").getAsString());

        // 3. Eject -> SAFE_TO_UNPLUG
        JsonObject ejectBody = new JsonObject();
        ejectBody.addProperty("action", "eject");
        JsonObject afterEject = bridge.submitAction(ejectBody, "admin");
        assertEquals("SAFE_TO_UNPLUG", afterEject.get("driveState").getAsString());
        assertEquals("SUCCEEDED", afterEject.getAsJsonObject("activeJob").get("state").getAsString());

        // 4. Mode switch (both "mode" alias and canonical "set-mode")
        JsonObject occBody = new JsonObject();
        occBody.addProperty("action", "mode");
        occBody.addProperty("mode", "occasional");
        occBody.addProperty("intervalMinutes", 30);
        JsonObject afterOcc = bridge.submitAction(occBody, "admin");
        assertEquals("occasional", afterOcc.get("mode").getAsString());
        assertEquals(30, afterOcc.get("intervalMinutes").getAsInt());

        JsonObject contBody = new JsonObject();
        contBody.addProperty("action", "set-mode");
        contBody.addProperty("mode", "continual");
        contBody.addProperty("intervalMinutes", 15);
        JsonObject afterCont = bridge.submitAction(contBody, "admin");
        assertEquals("continual", afterCont.get("mode").getAsString());

        // 5. Reconnect -> ATTACHED, then backup-now increments snapshot
        JsonObject reconnectBody = new JsonObject();
        reconnectBody.addProperty("action", "reconnect");
        JsonObject afterReconnect = bridge.submitAction(reconnectBody, "admin");
        assertEquals("ATTACHED", afterReconnect.get("driveState").getAsString());
        String snapBefore = afterReconnect.getAsJsonObject("latestSnapshot").get("snapshotId").getAsString();

        JsonObject backupBody = new JsonObject();
        backupBody.addProperty("action", "backup-now");
        JsonObject afterBackup = bridge.submitAction(backupBody, "admin");
        String snapAfter = afterBackup.getAsJsonObject("latestSnapshot").get("snapshotId").getAsString();
        assertFalse("Expected new simulated snapshot ID after backup-now", snapBefore.equals(snapAfter));

        // 6. Confirm zero host IPC writes occurred
        try (var listing = Files.list(isolatedDir)) {
            assertEquals("Sandbox simulation must never write to host IPC directory", 0L, listing.count());
        }
    }
}
