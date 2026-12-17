package com.summit.runtime.model;

import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.core.runtime.loop.suspension.ExecutionInterruptedException;
import com.summit.runtime.model.invoker.DefaultChatModelInvoker;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A plain (non-streaming) call owns the invoking thread until the provider answers. These tests pin
 * the contract that replaces that wait: the control signal is observed while the response is still
 * outstanding, and the provider call is interrupted instead of being waited out.
 *
 * <p>The stub only answers when it is interrupted, so a passing assertion also proves the wait was
 * cut short rather than the provider having produced something.</p>
 */
class NonStreamingInvocationCancelTest {

    @ParameterizedTest
    @EnumSource(ExecutionInterruptedException.Kind.class)
    void controlRequestInterruptsTheProviderCallWhileItWaitsForTheResponse(ExecutionInterruptedException.Kind kind) {
        ExecutionControlSignal signal = new ExecutionControlSignal("execution-1");
        CountDownLatch interrupted = new CountDownLatch(1);
        ChatModel provider = request -> {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException error) {
                interrupted.countDown();
                throw new IllegalStateException("provider call interrupted", error);
            }
            throw new IllegalStateException("the provider answered a call that was already stopped");
        };
        DefaultChatModelInvoker invoker = new DefaultChatModelInvoker(provider);
        ModelChatCommand command = ModelChatCommand.builder()
                .executionId("execution-1")
                .responseId("response-1")
                .chatRequest(ChatRequestEntity.builder().build())
                .signal(signal)
                .streaming(false)
                .build();

        ScheduledExecutorService stopper = Executors.newSingleThreadScheduledExecutor();
        try {
            stopper.schedule(() -> {
                if (kind == ExecutionInterruptedException.Kind.CANCEL) {
                    signal.requireCancel();
                } else {
                    signal.requireSuspend();
                }
            }, 200, TimeUnit.MILLISECONDS);

            ExecutionInterruptedException stopped = assertTimeoutPreemptively(Duration.ofSeconds(10),
                    () -> assertThrows(ExecutionInterruptedException.class, () -> invoker.invoke(() -> command)));
            assertEquals(kind, stopped.kind());
            assertTrue(interrupted.await(2, TimeUnit.SECONDS), "the provider call must be interrupted");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        } finally {
            stopper.shutdownNow();
        }
    }
}
