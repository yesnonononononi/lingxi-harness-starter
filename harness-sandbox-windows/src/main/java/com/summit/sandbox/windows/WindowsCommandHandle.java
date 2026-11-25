package com.summit.sandbox.windows;

import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;
import com.summit.core.runtime.CommandHandler;
import com.summit.core.runtime.ProcessCommand;
import com.summit.core.runtime.workspace.WorkspaceCommands.CommandResult;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link CommandHandler} backed by a Windows Job Object and a pipe reader thread.
 *
 * <p>The handle owns every native handle of one sandboxed command: the job, the process, the primary
 * thread and the read end of the stdout pipe. They are closed exactly once, when the completion is
 * published. Output is drained on a daemon thread while a second daemon thread enforces the deadline
 * and terminates the job, so a command that nobody waits for still finishes and cleans up.</p>
 *
 * <p>Truncation and exit-code reporting follow the same rules as the host runner: at most
 * {@link ProcessCommand#maxOutputChars()} characters are retained without splitting a surrogate
 * pair, and a command killed by its deadline reports {@code timedOut} with the real exit code.</p>
 */
final class WindowsCommandHandle implements CommandHandler {
    private static final int WAIT_TIMEOUT = 0x00000102;
    private static final int INFINITE = 0xFFFFFFFF;

    private final CompletableFuture<CommandResult> completion = new CompletableFuture<>();
    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    private final Object captureLock = new Object();
    private final Object stopLock = new Object();
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final ProcessCommand command;
    private final WinNT.HANDLE jobHandle;
    private final WinNT.HANDLE processHandle;
    private final WinNT.HANDLE threadHandle;
    private final WinNT.HANDLE outRead;

    /**
     * @param jobHandle     job object owning the process tree
     * @param processHandle launched child process
     * @param threadHandle  primary thread of the child, closed once the process is reaped
     * @param outRead       read end of the combined stdout/stderr pipe
     * @param command       the command whose charset, deadline and output budget drive this handle
     */
    WindowsCommandHandle(
            WinNT.HANDLE jobHandle,
            WinNT.HANDLE processHandle,
            WinNT.HANDLE threadHandle,
            WinNT.HANDLE outRead,
            ProcessCommand command
    ) {
        this.jobHandle = jobHandle;
        this.processHandle = processHandle;
        this.threadHandle = threadHandle;
        this.outRead = outRead;
        this.command = command;

        Thread readerThread = new Thread(this::drainPipe, "win-sandbox-stdout");
        readerThread.setDaemon(true);
        readerThread.start();

        Thread waiterThread = new Thread(() -> awaitCompletion(readerThread), "win-sandbox-waiter");
        waiterThread.setDaemon(true);
        waiterThread.start();
    }

    @Override
    public String outputSnapshot() {
        return formatOutput().text();
    }

    @Override
    public boolean isDone() {
        return completion.isDone();
    }

    @Override
    public CommandResult await() throws IOException, InterruptedException {
        try {
            return completion.get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException ioe) {
                throw ioe;
            }
            throw new IOException("Windows sandbox command failed", cause);
        }
    }

    @Override
    public StopResult stop() throws IOException, InterruptedException {
        synchronized (stopLock) {
            if (completion.isDone()) {
                return new StopResult(false, await());
            }
            cancelled.set(true);
            Win32SandboxApi.Kernel32Ext.INSTANCE.TerminateJobObject(jobHandle, 1);
            CommandResult result;
            try {
                result = completion.get(10, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof IOException ioe) {
                    throw ioe;
                }
                throw new IOException("Windows sandbox command failed during stop", cause);
            } catch (TimeoutException e) {
                throw new IOException("Windows sandbox job did not terminate within 10s", e);
            }
            return new StopResult(!result.timedOut(), result);
        }
    }

    /**
     * Waits for the child up to its deadline, then publishes the result and closes every handle.
     *
     * @param readerThread stdout drain thread that must finish before the output is final
     */
    private void awaitCompletion(Thread readerThread) {
        try {
            int waitResult = Win32SandboxApi.Kernel32Ext.INSTANCE.WaitForSingleObject(processHandle, waitMillis());
            boolean timedOut = waitResult == WAIT_TIMEOUT && !cancelled.get();
            if (timedOut) {
                Win32SandboxApi.Kernel32Ext.INSTANCE.TerminateJobObject(jobHandle, 1);
            }
            readerThread.join(5000);
            IntByReference exitCodeRef = new IntByReference(-1);
            Win32SandboxApi.Kernel32Ext.INSTANCE.GetExitCodeProcess(processHandle, exitCodeRef);
            FormattedOutput formatted = formatOutput();
            completion.complete(new CommandResult(exitCodeRef.getValue(), formatted.text(), formatted.truncated(), timedOut));
        } catch (Throwable t) {
            Win32SandboxApi.Kernel32Ext.INSTANCE.TerminateJobObject(jobHandle, 1);
            completion.completeExceptionally(t);
        } finally {
            closeQuietly(threadHandle);
            closeQuietly(processHandle);
            closeQuietly(outRead);
            closeQuietly(jobHandle);
        }
    }

    /**
     * @return how long to wait for the process; {@link #INFINITE} when the command has no deadline
     */
    private int waitMillis() {
        Duration timeout = command.timeout();
        if (timeout == null) {
            return INFINITE;
        }
        long timeoutMs = Math.max(1L, timeout.toMillis());
        return timeoutMs > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) timeoutMs;
    }

    /** Reads the combined stdout/stderr pipe until the child closes it. */
    private void drainPipe() {
        byte[] buffer = new byte[4096];
        IntByReference readRef = new IntByReference();
        while (Win32SandboxApi.Kernel32Ext.INSTANCE.ReadFile(outRead, buffer, buffer.length, readRef, null)) {
            int read = readRef.getValue();
            if (read <= 0) {
                break;
            }
            synchronized (captureLock) {
                captured.write(buffer, 0, read);
            }
        }
    }

    /**
     * @return the captured output, cut to the character budget without splitting a surrogate pair
     */
    private FormattedOutput formatOutput() {
        String raw;
        synchronized (captureLock) {
            raw = captured.toString(command.charset());
        }
        long maxChars = command.maxOutputChars();
        if (raw.length() <= maxChars) {
            return new FormattedOutput(raw, false);
        }
        int keep = (int) Math.min(raw.length(), maxChars);
        // A truncation point must not split a surrogate pair (an emoji is two chars), or the model
        // is handed a broken character.
        if (keep > 0 && Character.isHighSurrogate(raw.charAt(keep - 1))) {
            keep--;
        }
        return new FormattedOutput(raw.substring(0, keep), true);
    }

    private static void closeQuietly(WinNT.HANDLE handle) {
        if (handle != null && !WinBase.INVALID_HANDLE_VALUE.equals(handle)) {
            Win32SandboxApi.Kernel32Ext.INSTANCE.CloseHandle(handle);
        }
    }

    private record FormattedOutput(String text, boolean truncated) {
    }
}
