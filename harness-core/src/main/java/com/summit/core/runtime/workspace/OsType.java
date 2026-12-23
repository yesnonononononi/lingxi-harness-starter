package com.summit.core.runtime.workspace;

import java.util.Locale;

public enum OsType {
    WINDOWS,
    LINUX,
    MACOS,
    UNKNOWN;

    /**
     * Host operating system this JVM runs on, read from {@code os.name}.
     *
     * <p>The single judgment of the current host inside the framework: host-bound providers
     * ({@link com.summit.core.workspace.WorkspaceProvider#supportsHost(OsType)}) and local runtime
     * environments both derive from it instead of re-parsing {@code os.name}.</p>
     */
    public static OsType current() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return WINDOWS;
        }
        return os.contains("mac") ? MACOS : LINUX;
    }
}
