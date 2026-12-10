package com.botts.impl.service.oscar.hostadmin;

import com.botts.impl.service.oscar.sandbox.SandboxHostControlBridge;
import com.botts.impl.service.oscar.update.SystemUpdateHostBridge;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;

/**
 * Verifies ORNL/oscar#256 host IPC control directory resolution precedence across
 * {@link HostAdminBridge}, {@link SandboxHostControlBridge}, and {@link SystemUpdateHostBridge}:
 * explicit override &gt; regular non-symlink {@code /run/oscar-host-ipc/<name>} &gt; legacy {@code .moduledata/<name>}.
 */
public class HostIpcControlDirResolutionTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void prefersRegularIpcDirOverLegacyFallbackAndHonorsOverrides() throws Exception {
        Path root = tmp.newFolder("ipc-priority").toPath();
        Path ipcRoot = Files.createDirectories(root.resolve("run/oscar-host-ipc"));
        Path hostAdminIpc = Files.createDirectories(ipcRoot.resolve("host-admin-control"));
        Path sandboxIpc = Files.createDirectories(ipcRoot.resolve("sandbox-control"));
        Path updateIpc = Files.createDirectories(ipcRoot.resolve("update-control"));

        Path legacyHostAdmin = root.resolve("legacy/.moduledata/host-admin-control");
        Path legacySandbox = root.resolve("legacy/.moduledata/sandbox-control");
        Path legacyUpdate = root.resolve("legacy/.moduledata/update-control");

        Path propOverride = root.resolve("override-prop");
        Path envOverride = root.resolve("override-env");

        // 1. Explicit sysprop beats env and IPC
        assertEquals(propOverride, HostAdminBridge.resolveControlDir(
                propOverride.toString(), envOverride.toString(), ipcRoot, legacyHostAdmin));
        assertEquals(propOverride, SandboxHostControlBridge.resolveControlDir(
                propOverride.toString(), envOverride.toString(), ipcRoot, legacySandbox));
        assertEquals(propOverride, SystemUpdateHostBridge.resolveControlDir(
                propOverride.toString(), envOverride.toString(), ipcRoot, legacyUpdate));

        // 2. Explicit env beats IPC
        assertEquals(envOverride, HostAdminBridge.resolveControlDir(
                null, envOverride.toString(), ipcRoot, legacyHostAdmin));
        assertEquals(envOverride, SandboxHostControlBridge.resolveControlDir(
                "  ", envOverride.toString(), ipcRoot, legacySandbox));
        assertEquals(envOverride, SystemUpdateHostBridge.resolveControlDir(
                "", envOverride.toString(), ipcRoot, legacyUpdate));

        // 3. Regular non-symlink IPC directory beats legacy .moduledata fallback
        assertEquals(hostAdminIpc, HostAdminBridge.resolveControlDir(null, null, ipcRoot, legacyHostAdmin));
        assertEquals(sandboxIpc, SandboxHostControlBridge.resolveControlDir(null, null, ipcRoot, legacySandbox));
        assertEquals(updateIpc, SystemUpdateHostBridge.resolveControlDir(null, null, ipcRoot, legacyUpdate));
    }

    @Test
    public void fallsBackToLegacyWhenIpcDirAbsentRegularFileOrSymlink() throws Exception {
        Path root = tmp.newFolder("ipc-fallback").toPath();
        Path absentIpcRoot = root.resolve("absent-ipc");
        Path legacyHostAdmin = root.resolve("legacy/.moduledata/host-admin-control");
        Path legacySandbox = root.resolve("legacy/.moduledata/sandbox-control");
        Path legacyUpdate = root.resolve("legacy/.moduledata/update-control");

        // Absent IPC root -> legacy fallback
        assertEquals(legacyHostAdmin, HostAdminBridge.resolveControlDir(null, null, absentIpcRoot, legacyHostAdmin));
        assertEquals(legacySandbox, SandboxHostControlBridge.resolveControlDir(null, null, absentIpcRoot, legacySandbox));
        assertEquals(legacyUpdate, SystemUpdateHostBridge.resolveControlDir(null, null, absentIpcRoot, legacyUpdate));

        // Regular file at candidate path -> rejected -> legacy fallback
        Path ipcRoot = Files.createDirectories(root.resolve("ipc-with-file"));
        Files.writeString(ipcRoot.resolve("host-admin-control"), "not-a-dir");
        assertEquals(legacyHostAdmin, HostAdminBridge.resolveControlDir(null, null, ipcRoot, legacyHostAdmin));

        // Symlinked control directory -> rejected (NOFOLLOW_LINKS) -> legacy fallback
        Path targetDir = Files.createDirectories(root.resolve("real-target"));
        Files.createSymbolicLink(ipcRoot.resolve("sandbox-control"), targetDir);
        Files.createSymbolicLink(ipcRoot.resolve("update-control"), targetDir);
        assertEquals(legacySandbox, SandboxHostControlBridge.resolveControlDir(null, null, ipcRoot, legacySandbox));
        assertEquals(legacyUpdate, SystemUpdateHostBridge.resolveControlDir(null, null, ipcRoot, legacyUpdate));

        // Symlinked IPC root itself -> rejected -> legacy fallback
        Path realIpcRoot = Files.createDirectories(root.resolve("real-ipc-root"));
        Files.createDirectories(realIpcRoot.resolve("host-admin-control"));
        Path symlinkedIpcRoot = root.resolve("symlink-ipc-root");
        Files.createSymbolicLink(symlinkedIpcRoot, realIpcRoot);
        assertEquals(legacyHostAdmin, HostAdminBridge.resolveControlDir(null, null, symlinkedIpcRoot, legacyHostAdmin));
    }
}
