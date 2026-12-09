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
                // Protocol noise is removed once, right here, before the output forks into the
                // snapshot, the model result and the streaming listener: filtering any later would let
                // the snapshot and the listener disagree on character offsets. Both filters sit on the
                // same seam because both repair the same thing - bytes the child emitted for a
                // terminal, not text meant for a reader.
                AnsiEscapeFilter filter = new AnsiEscapeFilter();
                ClixmlFilter clixml = new ClixmlFilter();
                char[] chars = new char[4096];
                int count;
                while ((count = reader.read(chars)) != -1) {
                    emit(filter.filter(clixml.filter(new String(chars, 0, count))), listener, maxChars);
                }
                // A document that never closed is truncated serialisation; drain drops it instead of
                // leaking half an envelope, and flushes text that turned out not to be one.
                emit(filter.filter(clixml.drain()), listener, maxChars);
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

    /**
     * Hands one filtered batch to the listener and appends it to the snapshot under the output budget.
     *
     * <p>Both the read loop and the closing drain go through here so the budget rule and the
     * surrogate-pair rule exist once: a truncation point must not split an emoji, which is two chars.
     *
     * @param text     readable text produced by the filters, possibly empty
     * @param listener downstream observer of live output, or {@code null} when nobody is streaming
     * @param maxChars characters the snapshot retains
     * @throws IOException when the listener fails; the read loop treats that as a failed command
     */
    private void emit(String text, ProcessOutputListener listener, long maxChars) throws IOException {
        if (text.isEmpty()) return;
        if (listener != null) listener.onOutput(text);
        int keep = (int) Math.min(text.length(), maxChars - output.length());
        if (keep > 0 && Character.isHighSurrogate(text.charAt(keep - 1))) keep--;
        if (keep > 0) output.append(text, 0, keep);
        if (keep < text.length()) truncated.set(true);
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
