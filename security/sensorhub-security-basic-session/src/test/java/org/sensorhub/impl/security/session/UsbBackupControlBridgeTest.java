package org.sensorhub.impl.security.session;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;

/**
 * Verifies ORNL/oscar#256 host IPC control directory resolution for {@link UsbBackupControlBridge}.
 */
public class UsbBackupControlBridgeTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void prefersRegularIpcDirAndRejectsSymlinksWithLegacyFallback() throws Exception {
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

        // Symlinked control dir -> rejected -> falls back to legacy
        Path symIpcRoot = Files.createDirectories(root.resolve("sym-ipc"));
        Path realTarget = Files.createDirectories(root.resolve("real-target"));
        Files.createSymbolicLink(symIpcRoot.resolve("usb-backup-control"), realTarget);
        assertEquals(legacy, UsbBackupControlBridge.resolveControlDir(
                null, null, symIpcRoot, legacy));

        // Symlinked IPC parent root -> rejected -> falls back to legacy
        Path symRootLink = root.resolve("sym-ipc-parent");
        Files.createSymbolicLink(symRootLink, ipcRoot);
        assertEquals(legacy, UsbBackupControlBridge.resolveControlDir(
                null, null, symRootLink, legacy));
    }
}
