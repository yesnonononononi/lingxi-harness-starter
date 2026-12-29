package com.summit.core.runtime;

import com.summit.core.runtime.workspace.CommandRequest;
import com.summit.core.runtime.workspace.LocalWorkspaceBridge;
import com.summit.core.runtime.workspace.ShellType;
import com.summit.core.runtime.workspace.WorkspaceCommands.CommandResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class ProcessRunnerTest {
    @TempDir Path temporary;

    @Test
    void backgroundFailureKeepsItsResultAfterExitAndAcrossRepeatedWaits() throws Exception {
        CommandHandler handle = ProcessRunner.start(command(5, "fail").maxOutputChars(4096).build());
        CommandResult result = handle.await();
        assertEquals(7, result.exitCode());
        assertEquals("failure diagnostic", handle.outputSnapshot());
        assertSame(result, handle.await());
        assertTrue(handle.isDone());
        assertFalse(handle.stop().stopped());
    }

    @Test
    void escapedOutputIsStrippedForBothSnapshotAndListener() throws Exception {
        List<String> streamed = Collections.synchronizedList(new ArrayList<>());

        CommandResult result = ProcessRunner.run(command(10, "ansi")
                .outputListener(text -> streamed.add(text)).build());

        assertEquals("dist/app.js", result.output());
        assertEquals("dist/app.js", String.join("", streamed));
    }

    @Test
    void outputListenerSeesChunksWhileTheCommandStillRuns() throws Exception {
        List<String> streamed = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean seenBeforeCompletion = new AtomicBoolean();
        AtomicReference<CommandHandler> handle = new AtomicReference<>();
        ProcessOutputListener listener = text -> {
            CommandHandler running = handle.get();
            if (running == null || !running.isDone()) seenBeforeCompletion.set(true);
            streamed.add(text);
        };

        handle.set(ProcessRunner.start(command(15, "trickle").outputListener(listener).build()));
        CommandResult result = handle.get().await();

        assertEquals("firstsecond", result.output());
        assertEquals("firstsecond", String.join("", streamed));
        assertTrue(seenBeforeCompletion.get(), "a chunk must arrive before the command is done");
    }

    @Test
    void outputListenerAlsoReceivesOutputTheRetainedBudgetDrops() throws Exception {
        AtomicReference<Integer> counted = new AtomicReference<>(0);
        CommandHandler handle = ProcessRunner.start(command(15, "large")
                .maxOutputChars(16)
                .outputListener(text -> counted.updateAndGet(sum -> sum + text.length()))
                .build());

        CommandResult result = handle.await();

        assertEquals(16, result.output().length());
        assertTrue(result.truncated());
        assertEquals(256 * 1024, counted.get(), "streaming must not inherit the snapshot budget");
    }

    @Test
    void tailAndHeadTailRetentionCaptureExpectedPartsOfRealProcessOutput() throws Exception {
        CommandResult headTail = ProcessRunner.run(command(15, "bookends")
                .maxOutputChars(200)
                .outputRetention(OutputRetention.headAndTail(0.2d))
                .build());
        assertTrue(headTail.truncated());
        assertTrue(headTail.output().length() <= 200);
        assertTrue(headTail.output().startsWith("HEAD_START_"), headTail.output());
        assertTrue(headTail.output().endsWith("_TAIL_END"), headTail.output());

        CommandResult tailOnly = ProcessRunner.run(command(15, "bookends")
                .maxOutputChars(24)
                .outputRetention(OutputRetention.tail())
                .build());
        assertTrue(tailOnly.truncated());
        assertEquals(24, tailOnly.output().length());
        assertTrue(tailOnly.output().endsWith("_TAIL_END"), tailOnly.output());
    }
    @Test
    void detachedDescendantCannotHoldForegroundOutputCleanup() throws Exception {
        assertDetachedOutputCompletes(false);
    }

    @Test
    void detachedDescendantCannotHoldBackgroundCompletion() throws Exception {
        assertDetachedOutputCompletes(true);
    }

    private void assertDetachedOutputCompletes(boolean background) throws Exception {
        Path pid = temporary.resolve("detached-child.pid");
        CancellableProcessRunner runner = new CancellableProcessRunner();
        FutureTask<CommandResult> result = new FutureTask<>(() -> {
            if (!background) return runner.run(command(10, "detach", pid.toString()).build());
            CommandHandler handle = runner.start(command(10, "detach", pid.toString()).maxOutputChars(4096).build());
            CommandResult completed = handle.await();
            assertTrue(handle.isDone());
            assertSame(completed, handle.stop().result());
            return completed;
        });
        Thread.ofVirtual().start(result);
        try {
            awaitFile(pid);
            CommandResult completed = result.get(5, TimeUnit.SECONDS);
            assertEquals(0, completed.exitCode(), completed.output());
            assertEquals("launched", completed.output());
            assertFalse(completed.timedOut());
            assertTrue(ProcessHandle.of(Long.parseLong(Files.readString(pid))).orElseThrow().isAlive(),
                    "a successfully detached child must remain running");
            assertEquals("reused", runner.run(command("echo", "reused").build()).output());
        } finally {
            if (Files.exists(pid)) {
                ProcessHandle child = ProcessHandle.of(Long.parseLong(Files.readString(pid))).orElse(null);
                if (child != null && child.isAlive()) {
                    child.destroyForcibly();
                    child.onExit().get(5, TimeUnit.SECONDS);
                }
            }
            result.cancel(true);
        }
    }

    @Test
    void backgroundTimeoutSettlesWithoutAWaitingCaller() throws Exception {
        Path pid = temporary.resolve("autonomous-timeout.pid");
        CommandHandler handle = ProcessRunner.start(
                command(Duration.ofSeconds(2), "sleep", pid.toString()).maxOutputChars(64).build());
        try {
            awaitFile(pid);
            // Completion includes bounded tree termination and I/O cleanup after the command deadline.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
            while (!handle.isDone() && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(handle.isDone());
            assertTrue(handle.await().timedOut());
            assertProcessGone(pid);
        } finally { handle.stop(); }
    }

    @Test
    void backgroundSnapshotsArriveBeforeCompletionAndStopConfirmsTheProcessTree() throws Exception {
        Path parent = temporary.resolve("background-parent.pid");
        Path child = temporary.resolve("background-child.pid");
        CommandHandler handle = ProcessRunner.start(
                command(10, "tree", parent.toString(), child.toString()).maxOutputChars(64).build());
        try {
            awaitFile(parent);
            awaitFile(child);
            CommandHandler.StopResult stopped = handle.stop();
            assertTrue(stopped.stopped());
            assertSame(stopped.result(), handle.await());
            assertProcessGone(parent);
            assertProcessGone(child);
        } finally { handle.stop(); }
    }

    @Test
    void failedStartPreservesIOExceptionAndDoesNotPoisonTheRunner() throws Exception {
        CancellableProcessRunner runner = new CancellableProcessRunner();
        assertThrows(IOException.class, () -> runner.run(ProcessCommand
                .builder(List.of(temporary.resolve("missing-executable").toString()))
                .timeout(Duration.ofSeconds(2))
                .build()));
        assertEquals("reused", runner.run(command("echo", "reused").build()).output());
        assertThrows(NullPointerException.class, () -> command("echo", "invalid").charset(null).build());
    }

    @Test
    void facadeAndCallerOwnedRunnerExposeSeparateLifecycleContracts() {
        assertTrue(Modifier.isFinal(ProcessRunner.class.getModifiers()));
        for (Constructor<?> constructor : ProcessRunner.class.getDeclaredConstructors()) {
            assertTrue(Modifier.isPrivate(constructor.getModifiers()));
        }
        for (Field field : ProcessRunner.class.getDeclaredFields()) {
            assertTrue(Modifier.isStatic(field.getModifiers()), field.getName());
        }
        for (Method method : ProcessRunner.class.getDeclaredMethods()) {
            if (Modifier.isPublic(method.getModifiers())) {
                assertTrue(Modifier.isStatic(method.getModifiers()), method.getName());
            }
        }
        for (Method method : CancellableProcessRunner.class.getDeclaredMethods()) {
            if (Modifier.isPublic(method.getModifiers())) {
                assertFalse(Modifier.isStatic(method.getModifiers()), method.getName());
            }
        }
    }

    /** One command description must stay one argument: an option list that grows again breaks this. */
    @Test
    void runnersTakeOneCommandDescriptionInsteadOfPositionalOptionLists() {
        for (Class<?> runner : List.of(ProcessRunner.class, CancellableProcessRunner.class)) {
            for (Method method : runner.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers())) continue;
                assertTrue(method.getParameterCount() <= 1,
                        runner.getSimpleName() + "#" + method.getName() + " takes positional options again");
            }
        }
    }

    @Test
    void cancellingOneRunnerDoesNotTerminateAnotherRunnersCommand() throws Exception {
        CancellableProcessRunner first = new CancellableProcessRunner();
        CancellableProcessRunner second = new CancellableProcessRunner();
        Path firstPid = temporary.resolve("first-runner.pid");
        Path secondPid = temporary.resolve("second-runner.pid");
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<CommandResult> firstResult = executor.submit(() -> first.run(command("sleep", firstPid.toString()).build()));
            Future<CommandResult> secondResult = executor.submit(() -> second.run(command("sleep", secondPid.toString()).build()));
            try {
                awaitFile(firstPid);
                awaitFile(secondPid);
                assertTrue(first.cancel());
                assertFalse(firstResult.get(5, TimeUnit.SECONDS).isSuccess());
                assertProcessGone(firstPid);
                long secondProcessId = Long.parseLong(Files.readString(secondPid));
                assertTrue(ProcessHandle.of(secondProcessId).map(ProcessHandle::isAlive).orElse(false));
                assertFalse(secondResult.isDone());
                assertTrue(second.cancel());
                assertFalse(secondResult.get(5, TimeUnit.SECONDS).isSuccess());
                assertProcessGone(secondPid);
            } finally {
                first.cancel();
                second.cancel();
            }
        }
    }

    @Test
    void concurrentFacadeCallsOwnIndependentRunners() throws Exception {
        Path firstPid = temporary.resolve("first-facade.pid");
        Path secondPid = temporary.resolve("second-facade.pid");
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<CommandResult> first = executor.submit(() -> ProcessRunner.run(
                    command(10, "sleep", firstPid.toString()).maxOutputChars(4096).build()));
            Future<CommandResult> second = executor.submit(() -> ProcessRunner.run(
                    command(10, "sleep", secondPid.toString()).maxOutputChars(4096).build()));
            try {
                awaitFile(firstPid);
                awaitFile(secondPid);
                ProcessHandle firstProcess = ProcessHandle.of(Long.parseLong(Files.readString(firstPid))).orElseThrow();
                ProcessHandle secondProcess = ProcessHandle.of(Long.parseLong(Files.readString(secondPid))).orElseThrow();
                assertTrue(first.cancel(true));
                firstProcess.onExit().get(5, TimeUnit.SECONDS);
                assertTrue(secondProcess.isAlive());
                assertFalse(second.isDone());
                assertTrue(second.cancel(true));
                secondProcess.onExit().get(5, TimeUnit.SECONDS);
            } finally {
                first.cancel(true);
                second.cancel(true);
            }
        }
    }

    @Test
    void oneRunnerRejectsOverlappingCommandsBeforeLaunchingAndCanBeReused() throws Exception {
        CancellableProcessRunner runner = new CancellableProcessRunner();
        Path activePid = temporary.resolve("active-runner.pid");
        Path rejectedPid = temporary.resolve("overlap-must-not-start.pid");
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<CommandResult> active = executor.submit(() -> runner.run(command("sleep", activePid.toString()).build()));
            try {
                awaitFile(activePid);
                assertThrows(IllegalStateException.class, () -> runner.run(command("sleep", rejectedPid.toString()).build()));
                assertFalse(Files.exists(rejectedPid));
                assertTrue(runner.cancel());
                assertFalse(active.get(5, TimeUnit.SECONDS).isSuccess());
                assertEquals("reused", runner.run(command("echo", "reused").build()).output());
            } finally {
                runner.cancel();
            }
        }
    }

    @Test
    void successfulCommandKeepsExitZeroAndLiteralArguments() throws Exception {
        String literal = "spaces & symbols ; $(literal)";
        CommandResult result = new CancellableProcessRunner().run(command(5, "echo", literal).build());
        assertEquals(0, result.exitCode());
        assertTrue(result.isSuccess());
        assertEquals(literal, result.output());
    }

    @Test
    void nonzeroExitAndStderrArePreserved() throws Exception {
        CommandResult result = new CancellableProcessRunner().run(command(5, "fail").build());
        assertEquals(7, result.exitCode());
        assertFalse(result.isSuccess());
        assertEquals("failure diagnostic", result.output());
    }

    @Test
    void outputLargerThanAPipeBufferDoesNotDeadlock() throws Exception {
        CommandResult result = new CancellableProcessRunner().run(command(5, "large").build());
        assertTrue(result.isSuccess());
        assertEquals("x".repeat(256 * 1024), result.output());
    }

    @Test
    void stdinBytesAreDeliveredUnchangedAndClosedWithEof() throws Exception {
        byte[] input = "中文\r\nlast line\u0000".getBytes(StandardCharsets.UTF_8);
        CommandResult result = new CancellableProcessRunner().run(
                command(10, "stdin").stdin(input).build());
        assertTrue(result.isSuccess(), result.output());
        assertEquals(Base64.getEncoder().encodeToString(input), result.output());
    }

    @Test
    void omittedStdinStillClosesTheInputPipe() throws Exception {
        CommandResult result = new CancellableProcessRunner().run(command(10, "stdin").build());
        assertTrue(result.isSuccess(), result.output());
        assertEquals("", result.output());
    }

    @Test
    void inputAndOutputLargerThanPipeBuffersCanFlowAtTheSameTime() throws Exception {
        byte[] input = new byte[2 * 1024 * 1024];
        Arrays.fill(input, (byte) 'z');
        ProcessCommand duplex = command(10, "duplex").stdin(input).build();
        CommandResult result = assertTimeoutPreemptively(Duration.ofSeconds(12),
                () -> new CancellableProcessRunner().run(duplex));
        assertTrue(result.isSuccess(), result.output());
        assertEquals("x".repeat(256 * 1024) + ":" + input.length, result.output());
    }

    @Test
    void aChildThatNeverReadsLargeStdinStillTimesOutAndRunnerCanBeReused() throws Exception {
        Path pidFile = temporary.resolve("blocked-input.pid");
        CancellableProcessRunner runner = new CancellableProcessRunner();
        ProcessCommand blocked = command(Duration.ofSeconds(3), "sleep", pidFile.toString())
                .stdin(new byte[8 * 1024 * 1024])
                .build();
        CommandResult result = assertTimeoutPreemptively(Duration.ofSeconds(9), () -> runner.run(blocked));
        assertTrue(result.timedOut());
        assertEquals(-1, result.exitCode());
        assertProcessGone(pidFile);
        assertTrue(runner.run(command(10, "echo", "again").build()).isSuccess());
    }

    @Test
    void rejectedInputStopsTheProcessAndDoesNotLeakRunnerState() throws Exception {
        Path pidFile = temporary.resolve("rejected-input.pid");
        CancellableProcessRunner runner = new CancellableProcessRunner();
        ProcessCommand rejected = command(10, "reject-input", pidFile.toString())
                .stdin(new byte[8 * 1024 * 1024])
                .build();
        CommandResult result = assertTimeoutPreemptively(Duration.ofSeconds(8), () -> runner.run(rejected));
        assertFalse(result.isSuccess());
        assertFalse(result.timedOut(), "an input failure must not leave the child waiting for the execution timeout");
        assertTrue(result.output().contains("input rejected"), result.output());
        // 关闭即 EOF 之后输出不能被截断：子进程在拒收 stdin 之前写出的诊断必须完整保留。
        assertEquals("input rejected", result.output());
        assertProcessGone(pidFile);
        assertTrue(runner.run(command(10, "echo", "again").build()).isSuccess());
    }

    @Test
    void returnedOutputRespectsTheExistingCharacterLimit() throws Exception {
        CommandResult result = new CancellableProcessRunner().run(
                command(10, "echo", "abcdef").maxOutputChars(3).build());
        assertTrue(result.isSuccess());
        assertEquals("abc", result.output());
        assertTrue(result.truncated());
    }

    @Test
    void staticEntryPreservesTheRequestedCharsetAndOriginalLineEndings() throws Exception {
        String text = "中文\r\nno final newline";
        CommandResult result = ProcessRunner.run(command(10, "encoded", "UTF-16LE", text)
                .charset(StandardCharsets.UTF_16LE)
                .maxOutputChars(4096)
                .build());
        assertTrue(result.isSuccess(), result.output());
        assertEquals(text, result.output());
        assertFalse(result.truncated());
    }

    @Test
    void staticEntryAcceptsStdinAndAWorkingDirectoryTogether() throws Exception {
        byte[] input = "working directory and stdin".getBytes(StandardCharsets.UTF_8);
        CommandResult result = ProcessRunner.run(command(10, "cwd-stdin")
                .workDir(temporary.toString())
                .stdin(input)
                .maxOutputChars(4096)
                .build());
        assertTrue(result.isSuccess(), result.output());
        assertEquals(temporary.toAbsolutePath() + "|" + Base64.getEncoder().encodeToString(input), result.output());
    }

    @Test
    void localBridgeBoundsALongLineAndStillDrainsTheWholePipe() throws Exception {
        CommandResult result = localBridge().commands().execute(CommandRequest.builder(shellCommand(argv("large")))
                .workDir(temporary.toString())
                .timeout(Duration.ofSeconds(10))
                .maxOutputChars(17)
                .build());
        assertTrue(result.isSuccess(), result.output());
        assertEquals("x".repeat(17), result.output());
        assertTrue(result.truncated());
    }

    @Test
    void zeroOutputBudgetDiscardsOutputAndReportsTruncation() throws Exception {
        CommandResult result = ProcessRunner.run(command(10, "echo", "discarded").maxOutputChars(0).build());
        assertTrue(result.isSuccess());
        assertEquals("", result.output());
        assertTrue(result.truncated());
    }

    @Test
    void localBridgeHonorsMillisecondsInsteadOfTreatingThemAsSeconds() throws Exception {
        Path pidFile = temporary.resolve("milliseconds.pid");
        CommandResult result = assertTimeoutPreemptively(Duration.ofSeconds(7),
                () -> localBridge().commands().execute(CommandRequest
                        .builder(shellCommand(argv("sleep", pidFile.toString())))
                        .workDir(temporary.toString())
                        .timeout(Duration.ofMillis(1000))
                        .maxOutputChars(4096)
                        .build()));
        assertTrue(result.timedOut());
        assertEquals(-1, result.exitCode());
        assertProcessGone(pidFile);
    }

    @Test
    void staticEntryPropagatesInterruptionAfterStoppingTheProcess() throws Exception {
        Path pidFile = temporary.resolve("static-interrupted.pid");
        AtomicReference<Exception> failure = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        CountDownLatch finished = new CountDownLatch(1);
        Thread worker = Thread.ofPlatform().start(() -> {
            try {
                ProcessRunner.run(command(10, "sleep", pidFile.toString()).maxOutputChars(4096).build());
            } catch (IOException | InterruptedException e) {
                failure.set(e);
                interrupted.set(Thread.currentThread().isInterrupted());
            } finally {
                finished.countDown();
            }
        });
        try {
            awaitFile(pidFile);
            worker.interrupt();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.get());
            assertTrue(interrupted.get());
            long pid = Long.parseLong(Files.readString(pidFile));
            ProcessHandle.of(pid).ifPresent(handle -> {
                try { handle.onExit().get(3, TimeUnit.SECONDS); }
                catch (Exception e) { fail(e); }
            });
            assertProcessGone(pidFile);
        } finally {
            worker.interrupt();
        }
    }

    @Test
    void commandOptionsAreValidatedBeforeAnyProcessStarts() throws Exception {
        Path marker = temporary.resolve("invalid-command.pid");
        CancellableProcessRunner runner = new CancellableProcessRunner();
        assertThrows(NullPointerException.class, () -> command("sleep", marker.toString()).charset(null).build());
        assertThrows(IllegalArgumentException.class,
                () -> command(Duration.ZERO, "sleep", marker.toString()).build());
        assertThrows(IllegalArgumentException.class,
                () -> command(Duration.ofSeconds(-1), "sleep", marker.toString()).build());
        assertThrows(IllegalArgumentException.class,
                () -> command("sleep", marker.toString()).maxOutputChars(-1).build());
        assertThrows(IllegalArgumentException.class, () -> ProcessCommand.builder(List.of()).build());
        assertFalse(Files.exists(marker));
        assertFalse(runner.cancel());
    }

    @Test
    void invalidTimeoutDoesNotLaunchTheCommand() throws Exception {
        Path marker = temporary.resolve("should-not-exist");
        CancellableProcessRunner runner = new CancellableProcessRunner();
        assertThrows(IllegalArgumentException.class,
                () -> runner.run(command(Duration.ofSeconds(0), "sleep", marker.toString()).build()));
        assertFalse(Files.exists(marker));
        assertFalse(runner.cancel());
        assertTrue(runner.run(command("echo", "reusable").build()).isSuccess());
    }

    @Test
    void silentCommandTimesOutAndItsProcessIsGone() throws Exception {
        Path pidFile = temporary.resolve("silent.pid");
        CommandResult result = assertTimeoutPreemptively(Duration.ofSeconds(8),
                () -> new CancellableProcessRunner().run(command(2, "sleep", pidFile.toString()).build()));
        assertEquals(-1, result.exitCode());
        assertEquals("", result.output());
        assertProcessGone(pidFile);
    }

    @Test
    void timeoutTerminatesTheSpawnedChildAsWellAsItsParent() throws Exception {
        Path parentFile = temporary.resolve("parent.pid");
        Path childFile = temporary.resolve("child.pid");
        CommandResult result = assertTimeoutPreemptively(Duration.ofSeconds(9),
                () -> new CancellableProcessRunner().run(
                        command(Duration.ofSeconds(3), "tree", parentFile.toString(), childFile.toString()).build()));
        assertEquals(-1, result.exitCode());
        assertProcessGone(parentFile);
        assertProcessGone(childFile);
    }

    @Test
    void cancelStopsAnActiveCommandAndAllowsReuse() throws Exception {
        Path pidFile = temporary.resolve("cancel.pid");
        CancellableProcessRunner runner = new CancellableProcessRunner();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            // This test exercises cancellation, without a competing execution timeout.
            Future<CommandResult> result = executor.submit(() -> runner.run(command("sleep", pidFile.toString()).build()));
            try {
                awaitFile(pidFile);
                assertTrue(runner.cancel());
                assertFalse(result.get(5, TimeUnit.SECONDS).isSuccess());
                assertProcessGone(pidFile);
                assertFalse(runner.cancel());
                assertTrue(runner.run(command("echo", "again").build()).isSuccess());
            } finally {
                runner.cancel();
            }
        }
    }

    @Test
    void interruptionStopsTheProcessAndPreservesTheInterruptFlag() throws Exception {
        Path pidFile = temporary.resolve("interrupted.pid");
        CancellableProcessRunner runner = new CancellableProcessRunner();
        AtomicReference<IOException> failure = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        CountDownLatch finished = new CountDownLatch(1);
        Thread worker = Thread.ofPlatform().start(() -> {
            try {
                runner.run(command(10, "sleep", pidFile.toString()).build());
            } catch (IOException e) {
                failure.set(e);
                interrupted.set(Thread.currentThread().isInterrupted());
            } catch (InterruptedException e) {
                failure.set(new IOException(e));
                interrupted.set(Thread.currentThread().isInterrupted());
            } finally {
                finished.countDown();
            }
        });
        try {
            awaitFile(pidFile);
            worker.interrupt();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
            assertNotNull(failure.get());
            assertTrue(interrupted.get());
            long pid = Long.parseLong(Files.readString(pidFile));
            ProcessHandle.of(pid).ifPresent(handle -> {
                try { handle.onExit().get(3, TimeUnit.SECONDS); }
                catch (Exception e) { fail(e); }
            });
            assertProcessGone(pidFile);
        } finally {
            runner.cancel();
        }
    }

    private static void assertProcessGone(Path file) throws IOException {
        assertTrue(Files.isRegularFile(file), "child must have started before checking termination");
        long pid = Long.parseLong(Files.readString(file));
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), "process " + pid + " is still alive");
    }

    @Test
    void pidProbeWaitsForContentAfterTheFileHasBeenCreated() throws Exception {
        Path pid = temporary.resolve("delayed.pid");
        Files.createFile(pid);
        CountDownLatch started = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<?> waiting = executor.submit(() -> {
                started.countDown();
                try {
                    awaitFile(pid);
                } catch (Exception error) {
                    throw new CompletionException(error);
                }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> waiting.get(100, TimeUnit.MILLISECONDS));
            Files.writeString(pid, "123");
            waiting.get(2, TimeUnit.SECONDS);
        }
    }

    @Test
    void environmentIsLayeredOverTheInheritedEnvironment() throws Exception {
        CommandResult added = ProcessRunner.run(command(Duration.ofSeconds(15), "env", "LX_RUNNER_TEST")
                .environment(Map.of("LX_RUNNER_TEST", "injected"))
                .build());
        assertEquals("injected", added.output());

        CommandResult inherited = ProcessRunner.run(command(Duration.ofSeconds(15), "env", "LX_RUNNER_TEST").build());
        assertEquals("null", inherited.output(), "an override must not leak into commands that do not ask for it");

        CommandResult overridden = ProcessRunner.run(command(Duration.ofSeconds(15), "env", "PATH")
                .environment(Map.of("PATH", "lx-override-path"))
                .build());
        assertEquals("lx-override-path", overridden.output());
    }

    private static void awaitFile(Path file) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while ((!Files.isRegularFile(file) || Files.size(file) == 0) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(Files.isRegularFile(file), "process did not start");
        assertTrue(Files.size(file) > 0, "process PID has not been written");
    }

    private static LocalWorkspaceBridge localBridge() {
        return new LocalWorkspaceBridge(System.getProperty("os.name").toLowerCase().contains("win")
                ? ShellType.CMD : ShellType.SH);
    }

    private static String shellCommand(String[] arguments) {
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        return Arrays.stream(arguments)
                .map(argument -> windows ? "\"" + argument + "\"" : "'" + argument.replace("'", "'\"'\"'") + "'")
                .collect(Collectors.joining(" "));
    }

    /** Builds a probe command; execution options are added through the returned builder. */
    private static ProcessCommand.Builder command(String... arguments) {
        return ProcessCommand.builder(argv(arguments));
    }

    /** Builds a probe command that must finish within {@code timeoutSeconds}. */
    private static ProcessCommand.Builder command(long timeoutSeconds, String... arguments) {
        return command(arguments).timeout(Duration.ofSeconds(timeoutSeconds));
    }

    /** Builds a probe command with an explicit deadline. */
    private static ProcessCommand.Builder command(Duration timeout, String... arguments) {
        return command(arguments).timeout(timeout);
    }

    private static String[] argv(String... arguments) {
        List<String> command = new ArrayList<>();
        String executable = System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java";
        command.add(Path.of(System.getProperty("java.home"), "bin", executable).toString());
        // 子 JVM 的 stdout/stderr 编码随宿主默认值漂移（runner 上是 cp1252），会让非 ASCII 探针输出
        // 与父进程按 UTF-8 的读取错位；这里固定成 UTF-8，用例才与宿主编码无关。
        command.add("-Dstdout.encoding=UTF-8");
        command.add("-Dstderr.encoding=UTF-8");
        command.add("-cp");
        try {
            command.add(Path.of(Probe.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        command.add(Probe.class.getName());
        command.addAll(Arrays.asList(arguments));
        return command.toArray(String[]::new);
    }

    /** Real child processes exercise exit codes, blocked pipes and process-tree cleanup. */
    public static class Probe {
        public static void main(String[] arguments) throws Exception {
            switch (arguments[0]) {
                case "echo" -> System.out.print(arguments[1]);
                case "ansi" -> System.out.print("\u001b[2mdist/\u001b[22m\u001b[35mapp.js\u001b[39m");
                case "trickle" -> {
                    // Two chunks with a gap: a listener must see the first one before the exit.
                    System.out.print("first");
                    System.out.flush();
                    Thread.sleep(400);
                    System.out.print("second");
                }
                case "fail" -> { System.err.print("failure diagnostic"); System.exit(7); }
                case "large" -> System.out.print("x".repeat(256 * 1024));
                case "bookends" -> System.out.print("HEAD_START_" + "m".repeat(4000) + "_TAIL_END");
                case "stdin" -> System.out.print(Base64.getEncoder().encodeToString(System.in.readAllBytes()));
                case "encoded" -> {
                    // Bypass the host stdout encoder so the probe preserves the requested raw bytes.
                    try (FileOutputStream rawOut = new FileOutputStream(FileDescriptor.out)) {
                        rawOut.write(arguments[2].getBytes(Charset.forName(arguments[1])));
                    }
                }
                case "env" -> System.out.print(String.valueOf(System.getenv(arguments[1])));
                case "cwd-stdin" -> System.out.print(System.getProperty("user.dir") + "|"
                        + Base64.getEncoder().encodeToString(System.in.readAllBytes()));
                case "duplex" -> {
                    // Filling stdout before consuming stdin catches sequential pipe handling.
                    System.out.print("x".repeat(256 * 1024));
                    System.out.flush();
                    System.out.print(":" + System.in.readAllBytes().length);
                }
                case "reject-input" -> {
                    Files.writeString(Path.of(arguments[1]), Long.toString(ProcessHandle.current().pid()));
                    System.err.print("input rejected");
                    System.err.flush();
                    System.in.close();
                    Thread.sleep(60_000);
                }
                case "sleep" -> {
                    Files.writeString(Path.of(arguments[1]), Long.toString(ProcessHandle.current().pid()));
                    Thread.sleep(60_000);
                }
                case "tree" -> {
                    Files.writeString(Path.of(arguments[1]), Long.toString(ProcessHandle.current().pid()));
                    new ProcessBuilder(argv("sleep", arguments[2])).inheritIO().start();
                    Thread.sleep(60_000);
                }
                case "detach" -> {
                    System.out.print("launched");
                    System.out.flush();
                    new ProcessBuilder(argv("sleep", arguments[1])).inheritIO().start();
                    Path marker = Path.of(arguments[1]);
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    while ((!Files.exists(marker) || Files.size(marker) == 0) && System.nanoTime() < deadline) {
                        Thread.sleep(10);
                    }
                    if (!Files.exists(marker) || Files.size(marker) == 0) {
                        throw new IllegalStateException("Detached child did not start");
                    }
                }
                default -> throw new IllegalArgumentException("Unknown probe");
            }
        }
    }
}
