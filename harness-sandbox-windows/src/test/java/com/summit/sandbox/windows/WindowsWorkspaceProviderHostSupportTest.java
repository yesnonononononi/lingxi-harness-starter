package com.summit.sandbox.windows;

import com.summit.core.runtime.workspace.OsType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Host capability of the Windows sandbox provider.
 *
 * <p>Deliberately not gated on the host OS: the point of these assertions is that every other
 * host gets a declared "cannot run here" answer instead of a native library load failure, which
 * only a test executed everywhere can hold.</p>
 */
class WindowsWorkspaceProviderHostSupportTest {

    @Test
    void onlyWindowsHostsAreSupported() {
        WindowsWorkspaceProvider provider = new WindowsWorkspaceProvider();
        assertEquals(WindowsWorkspaceProvider.TYPE, provider.type());
        assertTrue(provider.supportsHost(OsType.WINDOWS));
        assertFalse(provider.supportsHost(OsType.LINUX));
        assertFalse(provider.supportsHost(OsType.MACOS));
    }
}
