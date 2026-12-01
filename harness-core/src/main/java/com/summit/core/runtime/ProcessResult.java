package com.summit.core.runtime;

import com.summit.core.runtime.workspace.WorkspaceCommands.CommandResult;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.Charset;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Owns process I/O and one cached completion, independently of any waiting caller. */
public final class ProcessResult implements CommandHandler {
    final Process child;
    final StringBuffer output = new StringBuffer();
    final AtomicBoolean truncated = new AtomicBoolean();
    final AtomicBoolean stopping = new AtomicBoolean();
    final AtomicReference<IOException> readFailure = new AtomicReference<>();
    final AtomicReference<IOException> writeFailure = new AtomicReference<>();
    Thread inputThread;
    Thread outputThread;
    private final CompletableFuture<CommandResult> completion = new CompletableFuture<>();
    private final Object stopLock = new Object();

    ProcessResult(Process child) { this.child = child; }

    /**
     * Starts the three I/O companions of one command: output drain, stdin writer and completion.
     *
     * @param command  the command whose charset, stdin, output budget, deadline and listener drive them
     * @param started  {@link System#nanoTime()} taken right before the process was launched
     * @param release  callback that frees the owning runner once the result has been published
     */
    void begin(ProcessCommand command, long started, Runnable release) {
        Charset charset = command.charset();
        byte[] stdin = command.stdin();
        long maxChars = command.maxOutputChars();
        ProcessOutputListener listener = command.outputListener();

        outputThread = Thread.ofVirtual().start(() -> {
            // A detached descendant may keep stdout open after the owned process exits. Never
            // enter a native pipe read with no available bytes: closing it can block on Windows too.
            try (Reader reader = new InputStreamReader(new ProcessOutputInputStream(child), charset)) {
                // Escape sequences are removed once, right here, before the output forks into the
                // snapshot, the model result and the streaming listener: stripping any later would let
                // the snapshot and the listener disagree on character offsets.
                AnsiEscapeFilter filter = new AnsiEscapeFilter();
                char[] chars = new char[4096];
                int count;
                while ((count = reader.read(chars)) != -1) {
                    String text = filter.filter(new String(chars, 0, count));
                    if (text.isEmpty()) continue;
                    if (listener != null) listener.onOutput(text);
                    int keep = (int) Math.min(text.length(), maxChars - output.length());
                    // A truncation point must not split a surrogate pair (an emoji is two chars),
                    // or the model is handed a broken character.
                    if (keep > 0 && Character.isHighSurrogate(text.charAt(keep - 1))) keep--;
                    if (keep > 0) output.append(text, 0, keep);
                    if (keep < text.length()) truncated.set(true);
                }

            } catch (IOException failure) {
                readFailure.set(failure);
                ProcessCoordinator.requestTermination(child);
            } catch (RuntimeException failure) {
                readFailure.set(new IOException("Command output listener failed", failure));
                ProcessCoordinator.requestTermination(child);
            }
        });
        inputThread = Thread.ofVirtual().start(() -> {
            // EOF is required even when the command receives no input.
            try (OutputStream input = child.getOutputStream()) { input.write(stdin); }
            catch (IOException failure) {
                writeFailure.set(failure);
                ProcessCoordinator.requestTermination(child);
            }
        });
        Thread.ofVirtual().start(() -> {
            CommandResult result = null;
            Throwable failure = null;
            try { result = ProcessCoordinator.postProcess(this, command.timeout(), started); }
            catch (Throwable error) { failure = error; }
            try { ProcessCoordinator.cleanup(this); }
            catch (Throwable error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            } finally { release.run(); }
            if (failure == null) completion.complete(result);
            else completion.completeExceptionally(failure);
        });
    }

    @Override public String outputSnapshot() { return output.toString(); }
    @Override public boolean isDone() { return completion.isDone(); }

    @Override public CommandResult await() throws IOException, InterruptedException {
        try { return completion.get(); }
        catch (ExecutionException failure) {
            if (failure.getCause() instanceof IOException error) throw error;
            throw new IOException("Command execution failed", failure.getCause());
        }
    }

    boolean requestStop() {
        if (completion.isDone() || !child.isAlive()) return false;
        stopping.set(true);
        ProcessCoordinator.requestTermination(child);
        return true;
    }

    @Override public StopResult stop() throws IOException, InterruptedException {
        synchronized (stopLock) {
            if (completion.isDone()) return new StopResult(false, await());
            boolean active = child.isAlive();
            if (active) {
                stopping.set(true);
                ProcessCoordinator.terminateTree(child);
            }
            CommandResult result = await();
            return new StopResult(active && result.exitCode() != 0 && !result.timedOut(), result);
        }
    }
}
