package com.summit.core.runtime.workspace;

import lombok.Getter;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * The shells a command can run in, and how each one takes a script.
 *
 * <p>Three families cover every interpreter here: the PowerShell pair, which needs the script
 * base64-encoded in UTF-16 so native argv parsing cannot eat its quotes; {@code cmd}, which needs
 * the code-page bootstrap inside one quoted {@code /c} argument; and the POSIX shells, which differ
 * in features but not in how a one-shot command is passed.</p>
 */
@Getter
public enum ShellType {

    POWERSHELL("powershell.exe", CommandStyle.POWERSHELL_ENCODED),

    /** Bare name: Windows resolves pwsh to pwsh.exe, Linux/macOS resolve the same name on PATH. */
    PWSH("pwsh", CommandStyle.POWERSHELL_ENCODED),

    CMD("cmd.exe", CommandStyle.CMD_BOOTSTRAP),

    BASH("/bin/bash", CommandStyle.POSIX_C),

    ZSH("/bin/zsh", CommandStyle.POSIX_C),

    /** POSIX sh — present in minimal images such as alpine. */
    SH("/bin/sh", CommandStyle.POSIX_C);

    /** The output code-page bootstrap for CMD; prepended to the script and chained with {@code &}. */
    static final String UTF8_CODE_PAGE_BOOTSTRAP = "chcp 65001>nul & ";

    public final String command;

    private final CommandStyle style;

    ShellType(String command, CommandStyle style) {
        this.command = command;
        this.style = style;
    }

    /**
     * The argv that runs one script in this shell.
     *
     * @param command the script as the caller wrote it
     * @return the complete argument vector, executable first
     */
    public List<String> buildCommand(String command) {
        return style.build(this.command, command);
    }

    /** Stable lowercase id used by tool arguments and approval snapshots. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Whether a caller may explicitly request this shell on the given OS. */
    public boolean isSelectableOn(OsType os) {
        if (os == null) {
            return false;
        }
        return switch (os) {
            case WINDOWS -> this == CMD || this == PWSH || this == POWERSHELL;
            case LINUX -> this == BASH || this == SH || this == PWSH;
            case MACOS -> this == ZSH || this == BASH || this == SH || this == PWSH;
            case UNKNOWN -> false;
        };
    }

    /** Requestable ids for an OS, in declaration order, for schemas and error messages. */
    public static List<String> selectableIds(OsType os) {
        return Arrays.stream(values()).filter(shell -> shell.isSelectableOn(os)).map(ShellType::id).toList();
    }

    /**
     * Resolves a requested id for an OS. Blank means "no request" and yields {@code null} so the
     * workspace default applies; an unknown or platform-foreign id fails instead of silently
     * falling back to another interpreter.
     */
    public static ShellType select(String requested, OsType os) {
        if (requested == null || requested.isBlank()) {
            return null;
        }
        String id = requested.strip().toLowerCase(Locale.ROOT);
        for (ShellType shell : values()) {
            if (shell.id().equals(id) && shell.isSelectableOn(os)) {
                return shell;
            }
        }
        throw new IllegalArgumentException(
                "shell '" + requested + "' is not supported on " + os + "; supported: " + selectableIds(os));
    }

    private static String encodePowerShell(String command) {
        // Native Windows argument parsing must not consume script quotes before PowerShell sees them.
        // Redirected Windows PowerShell falls back to the OEM code page; the host always decodes UTF-8.
        // Progress records are suppressed because a redirected host serialises them as CLIXML on
        // stderr ("Preparing modules for first use"), which the caller reads as noise; genuine error
        // records still surface and are unwrapped by ClixmlFilter.
        String script = "$ProgressPreference='SilentlyContinue';"
                + "[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false);"
                + "$OutputEncoding=[Console]::OutputEncoding;" + command;
        return Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
    }

    /** How one family of shells turns a script into argv. */
    private enum CommandStyle {

        /** Windows PowerShell and pwsh, which parse native argv differently from every other shell. */
        POWERSHELL_ENCODED {
            @Override
            List<String> build(String executable, String script) {
                return List.of(executable, "-NoProfile", "-NonInteractive", "-EncodedCommand",
                        encodePowerShell(script));
            }
        },

        /**
         * cmd converts the command line into bytes through the console input code page at process
         * start, and children then write in that same code page; the bootstrap switches it to 65001
         * so programs that emit console-code-page bytes (git, node, ...) match UTF-8 decoding;
         * built-in commands (echo, ...) keep the ANSI bytes resolved at start-up and ignore chcp,
         * while quoting, pipes and redirection semantics are unaffected.
         */
        CMD_BOOTSTRAP {
            @Override
            List<String> build(String executable, String script) {
                return List.of(executable, "/d", "/s", "/c", "\"" + UTF8_CODE_PAGE_BOOTSTRAP + script + "\"");
            }
        },

        /** bash, zsh and sh, which differ in features but not in how a one-shot command is passed. */
        POSIX_C {
            @Override
            List<String> build(String executable, String script) {
                return List.of(executable, "-c", script);
            }
        };

        abstract List<String> build(String executable, String script);
    }
}
