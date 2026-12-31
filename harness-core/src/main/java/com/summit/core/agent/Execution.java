package com.summit.core.agent;


import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.summit.core.compact.ContextUsageMetric;
import com.summit.core.conversation.api.ResponseIdGenerator;
import com.summit.core.conversation.api.ResponseMetrics;
import com.summit.core.conversation.event.ExecutionTiming;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.TokenUsageEntity;
import lombok.Builder;
import lombok.Data;
import lombok.NonNull;
import lombok.ToString;
import lombok.extern.jackson.Jacksonized;

import java.time.Instant;
import java.util.*;


/**
 * Represents an execution of a task by an agent.
 *
 * <p>Lifecycle changes go through the checked methods {@link #startChecked()},
 * {@link #resumeChecked()}, {@link #suspendChecked()}, {@link #completeChecked()},
 * {@link #failChecked(String)} and {@link #cancelChecked()}, each of which verifies the current
 * state before mutating. These are the only entry points for changing state during a run.</p>
 *
 * <p>The plain {@code start} / {@code complete} / {@code fail} / ... methods remain
 * <b>unvalidated</b> for two reasons: {@link #restoreTerminalState} needs to set an outcome without
 * a legal transition to make, and snapshots persisted while an execution was already terminal must
 * still decode. Ordinary runtime code should use the checked variants.</p>
 *
 * <p>{@code writeToolExecuted}, {@code mcpConfig} and {@code thinking} are retired: snapshots written
 * before their removal still carry the key, so they are ignored by name instead of failing snapshot
 * restore.</p>
 */
@Builder
@Jacksonized
@ToString
@Data
@JsonIgnoreProperties({"writeToolExecuted", "mcpConfig", "thinking"})
public class Execution {
    /** The unique identifier for the execution. */
    private String id;
    /** The unique identifier for the agent. */
    private String agentId;
    /** The current state of the execution. */
    private ExecutionState executionState;
    /** The timestamp when the execution was created. */
    private Instant createAt;
    /** The timestamp when the execution started. */
    private Instant startAt;
    /** The timestamp when the execution completed. */
    private Instant completedAt;
    /**
     * The request for the execution.
     *
     * <p>Volatile because an application may replace it while the run is in flight; the loop re-reads
     * the request at every checkpoint, so a write from another thread has to be visible to that
     * read.</p>
     */
    @NonNull
    private volatile AgentRequest agentRequest;
    /** The messages for the execution. */
    private List<Message> messages;
    /** The final assistant message produced by this execution. */
    private AiMessageEntity aiMessage;
    /** The token usage for the execution. */
    private TokenUsageEntity tokenUsage;

    /** Accumulated model wall clock across this execution's loop rounds, in milliseconds. */
    private long modelMillis;
    /** First loop round's time-to-first-token; {@code null} for a non-streaming execution. */
    private Long firstTokenMillis;
    /** Summed pure-generation span across rounds (each round's output minus its own TTFT). */
    private long generationMillis;
    /** Loop rounds that contributed timing; the TTFT divisor stays per execution, never per round. */
    private int modelRoundCount;

    /** Runtime-only context estimate; provider-reported cumulative usage remains in tokenUsage. */
    @JsonIgnore
    @ToString.Exclude
    private transient ContextTokenBaseline contextTokenBaseline;

    /** The counted append-only prefix and tool snapshot; message lists are referenced, never copied. */
    public record ContextTokenBaseline(TokenUsageEntity usage, List<Message> messages,
                                       int messageCount, int lastMessageTokens, List<?> tools) { }

    /**
     * Why this execution was cancelled, or {@code null} when nothing recorded a reason.
     *
     * <p>Separate from {@link #errorMessage} on purpose: a cancellation is not a failure, and the two
     * outcomes are consumed differently. A stop the loop decided on its own — an exhausted compaction
     * streak, a tool that kept failing — names its reason here, so "why did this stop" stays
     * answerable from the snapshot instead of only from the transcript.</p>
     */
    private String cancellationReason;

    private String errorMessage;
    /** require streaming or not */
    private boolean streaming;

    /**
     * Model-round budget copied from the request at creation. Checkpoints written before the budget
     * moved onto the request carry none and fall back to the budget their request declares.
     */
    private int maxSteps;
    /** Model attempts consumed across all resumes of this execution. */
    private int modelAttempts;
    /**
     * Loop rounds finished by this execution, counted across resumes.
     *
     * <p>One round is one completed pass of the loop, whatever the model needed inside it: a retry
     * adds to {@link #modelAttempts} and never here. The usage reporter's interval gate counts
     * rounds, so a retry can neither skip a scheduled notification nor move the cadence.</p>
     */
    private int completedRounds;
    /** Last allocated response ID, including interrupted rounds, retained in execution snapshots. */
    private String lastResponseId;

    /** Allocates before model output is published; failed rounds must not reuse their identity. */
    public String nextResponseId(ResponseIdGenerator generator) {
        String next = Objects.requireNonNull(generator.nextId(lastResponseId), "responseId");
        long value = Long.parseLong(next);
        if (value <= 0 || !Long.toString(value).equals(next)
                || (lastResponseId != null && value <= Long.parseLong(lastResponseId))) {
            throw new IllegalStateException("response ID must be a positive decimal integer greater than its predecessor");
        }
        lastResponseId = next;
        return next;
    }

    /**
     *  having value when the end of execution
     */
    private ContextUsageMetric contextUsageMetric;

    /**
     * How far the context compaction of this execution has progressed.
     *
     * <p>The state belongs to the execution, not to the component that produces it:
     * {@link com.summit.core.conversation.ConversationManager} is a singleton shared by every
     * execution, so it must hold no per-run state, while "how many generations the context went
     * through" is execution history and therefore belongs in the snapshot next to the messages.</p>
     *
     * <p>Never {@code null} in practice: snapshots written before this field existed decode as
     * {@link CompactionState#none()}, and every writer replaces the whole value object instead of
     * mutating it, so a reader always sees a consistent set of counters.</p>
     */
    @Builder.Default
    private CompactionState compactionState = CompactionState.none();

    /**
     * The compaction state of this execution.
     *
     * @return the current state, or {@link CompactionState#none()} when the snapshot carried none
     */
    public CompactionState getCompactionState() {
        return this.compactionState == null ? CompactionState.none() : this.compactionState;
    }

    /**
     * How many times this execution's context has been revised, counting from one.
     *
     * <p>Same rule as {@link #compactionState}: it is execution history, so it lives in the snapshot
     * and not in the singleton that produces it. A consumer needs it because the payload cannot
     * identify a fact — two distinct revisions may carry an identical payload, and a subscriber that
     * counts deliveries itself loses the count with its process.</p>
     *
     * <p>Advanced in the call that revises the context, before the snapshot is stored, so a fact
     * never announces a number the resumed run would hand out a second time.</p>
     */
    private long contextRevision;

    /**
     * Takes the next context revision.
     *
     * <p>Only the code that just revised the context may call this: the number is the fact's
     * identity, so taking one without publishing a fact leaves a hole nobody can explain.</p>
     *
     * @return the revision this change created, starting at one
     */
    public long nextContextRevision() {
        return ++this.contextRevision;
    }

    /**
     * Runtime-only count of message-list replacements within the current run (prompt/context
     * assembly, summary rebuild, pruning, image trimming), advanced by {@link #setMessages(List)}.
     *
     * <p>Kept transient and excluded from JSON snapshots so persisted checkpoints continue to carry
     * only {@link #contextRevision} for published context-change facts.</p>
     */
    @JsonIgnore
    @ToString.Exclude
    private transient long messagesGeneration;

    /**
     * Replaces the live message list and advances {@link #messagesGeneration}, which is how
     * per-round delta tracking separates a non-append rewrite from tail appends.
     *
     * <p>Replaces Lombok's generated setter on purpose: it is the only way to write the list, so no
     * caller can rewrite the context without that rewrite becoming observable.</p>
     *
     * @param messages the replacement message list
     */
    public void setMessages(List<Message> messages) {
        this.messages = messages;
        this.messagesGeneration++;
    }

    public void cancel(){
        cancel(null);
    }

    /** Cancels and records why, so a self-decided stop stays explicable. */
    public void cancel(String reason){
        this.executionState = ExecutionState.CANCELLED;
        this.completedAt = Instant.now();
        this.cancellationReason = reason;
    }
    public static Execution create(AgentRequest request, String agentId) {
        Objects.requireNonNull(request, "agentRequest");

        List<Message> context = request.getContextSpec().getContext();

        if (context == null || context.isEmpty()) {
            throw new IllegalArgumentException("AgentRequest.contextSpec.context must contain the conversation context");
        }

        return Execution.builder()
                .id(request.getExecutionId() == null
                        || request.getExecutionId().isBlank()
                        ? UUID.randomUUID().toString() : request.getExecutionId())
                .agentId(agentId)
                .agentRequest(request)
                .maxSteps(request.getMaxSteps())
                .messages(new ArrayList<>(context))
                .executionState(ExecutionState.CREATED)
                .createAt(Instant.now()).build();
    }

    /**
     * The model-round budget of this execution; never below one.
     *
     * <p>The request states it ({@code AgentRequest.maxSteps}) and {@link #create} copies it here, so
     * the budget of a resumed run is the one its snapshot recorded. A snapshot written before the
     * budget moved onto the request records none, and its request — which decodes an absent
     * {@code maxSteps} as the framework default — decides, exactly as it did on the first run.</p>
     */
    @JsonIgnore
    public int effectiveMaxSteps() {
        if (maxSteps > 0) {
            return maxSteps;
        }
        AgentRequest request = this.agentRequest;
        int declared = request == null ? 0 : request.getMaxSteps();
        return declared > 0 ? declared : AgentRequest.DEFAULT_MAX_STEPS;
    }

    /**
     * The context window in force for this execution; never {@code null}.
     *
     * <p>Read from the live request on every call instead of being cached: an application that
     * revises the window mid-run expects the next checkpoint to judge by the new value.</p>
     */
    @JsonIgnore
    public ContextWindow contextWindow() {
        ContextSpec spec = contextSpec();
        return spec == null ? ContextWindow.DEFAULT : spec.effectiveContextWindow();
    }

    /**
     * Input-token budget of this execution's context window as of the first loop round.
     *
     * <p>Latched once and kept in the snapshot, unlike the live window: a section that sizes
     * itself by the window — the skill catalog — must stay byte-identical for the execution's whole
     * life, or every window revision would render a different body, append another context block
     * and pay for the cached prefix again. A snapshot written before this field existed carries
     * none and latches on its first read.</p>
     */
    private volatile Integer frozenContextInputTokens;

    /**
     * The frozen context-window budget of this execution, latched on first read.
     *
     * <p>A snapshot only carries a number once one was latched, and a number that is not positive
     * cannot size a section: both latch from the window in force instead of failing the run.</p>
     *
     * @return the input-token budget this execution's window had at its first loop round
     */
    @JsonIgnore
    public int frozenContextInputTokens() {
        Integer frozen = this.frozenContextInputTokens;
        if (frozen == null || frozen <= 0) {
            frozen = contextWindow().inputTokens();
            this.frozenContextInputTokens = frozen;
        }
        return frozen;
    }

    /** The inline image window in force for this execution; never {@code null}. */
    @JsonIgnore
    public ImageWindow imageWindow() {
        ContextSpec spec = contextSpec();
        return spec == null ? ImageWindow.DEFAULT : spec.effectiveImageWindow();
    }

    /** The live context specification of this execution, or {@code null} when the request carries none. */
    @JsonIgnore
    private ContextSpec contextSpec() {
        AgentRequest request = this.agentRequest;
        return request == null ? null : request.getContextSpec();
    }

    public void fillContextUsage(ContextUsageMetric metric){
        if(metric == null)return;
        this.contextUsageMetric = metric;
    }

    /**
     * Accumulates one loop round's timing into this execution.
     *
     * <p>TTFT is captured from the first round only: a turn's "time to first token" is what the user
     * waits for, so later tool rounds must not dilute it. The model wall clock is summed across every
     * round, because that is the compute actually spent on this turn. {@code null} metrics are ignored
     * so a round that produced no response contributes nothing rather than a bogus zero.</p>
     */
    public void recordModelMetrics(ResponseMetrics metrics){
        if(metrics == null)return;
        if(this.modelRoundCount == 0){
            this.firstTokenMillis = metrics.firstTokenMillis();
        }
        this.modelRoundCount++;
        this.modelMillis += metrics.outputMillis();
        this.generationMillis += metrics.generationMillis();
    }

    /** Snapshot of accumulated timing for the terminal event. */
    public ExecutionTiming toTiming(){
        return new ExecutionTiming(modelMillis, firstTokenMillis, modelRoundCount, generationMillis);
    }
    public void start(){
        this.executionState = ExecutionState.RUNNING;
        this.startAt = Instant.now();
    }
    public void complete(){
        this.executionState = ExecutionState.COMPLETED;
        this.completedAt = Instant.now();
    }
    public void fail(String errorMessage){
        this.errorMessage = errorMessage;
        this.executionState = ExecutionState.FAILED;
        this.completedAt = Instant.now();
    }

    public void incrementModelAttempts() {
        this.modelAttempts++;
    }

    /** Counts one finished loop round; retries inside that round never add to it. */
    public void incrementCompletedRounds() {
        this.completedRounds++;
    }

    public void resume(){
        this.executionState = ExecutionState.RUNNING;
    }

    public void suspend(){
        this.executionState = ExecutionState.SUSPENDED;
    }

    @JsonIgnore
    public boolean isSuspended(){
        return this.executionState == ExecutionState.SUSPENDED;
    }

    // --- checked lifecycle -------------------------------------------------------------
    //
    // Each method below states the states it may be entered from and refuses everything else, so
    // an execution can never silently skip a step or leave a terminal state. They are the only
    // entry points ordinary runtime code should use.

    /** Starts a fresh execution. Only {@code CREATED} may start. */
    public void startChecked() {
        requireState(ExecutionState.CREATED);
        start();
    }

    /** Resumes a suspended execution. Only {@code SUSPENDED} may resume. */
    public void resumeChecked() {
        requireState(ExecutionState.SUSPENDED);
        resume();
    }

    /** Suspends a running execution, e.g. waiting on a tool. Only {@code RUNNING} may suspend. */
    public void suspendChecked() {
        requireState(ExecutionState.RUNNING);
        suspend();
    }

    /**
     * Completes a running execution.
     *
     * <p>Terminal states are final: an execution that already completed, failed or was cancelled
     * cannot complete again. Repairs that need to reconcile a stored outcome belong in
     * {@link #restoreTerminalState}, which is explicit about not being a transition.</p>
     */
    public void completeChecked() {
        requireState(ExecutionState.RUNNING);
        complete();
    }

    /**
     * Fails an execution that has not finished yet.
     *
     * <p>{@code CREATED} is allowed here because a run can fail before it ever starts — a rejected
     * request or a workspace that never opened never reaches {@code RUNNING}.</p>
     */
    public void failChecked(String errorMessage) {
        requireNotTerminal();
        fail(errorMessage);
    }

    /** Cancels an execution that has not finished yet, whether or not it ever started. */
    public void cancelChecked() {
        cancelChecked(null);
    }

    /**
     * Cancels with the reason the loop reported. Every cancellation path has one — an external stop,
     * an exhausted compaction streak, a tool that kept failing — so the outcome is never anonymous.
     */
    public void cancelChecked(String reason) {
        requireNotTerminal();
        cancel(reason);
    }

    /**
     * Reconciles a decoded snapshot with an outcome that was committed while this process was not
     * looking — a run that was marked finished by a crash sweep, for instance.
     *
     * <p>This is deliberately <b>not</b> a state transition: the target state was already decided
     * and persisted elsewhere, so there is no state to legally transition from and no new moment to
     * record. Two consequences follow, and both matter:
     * <ul>
     *   <li>{@code completedAt} is taken from the caller when it supplies one, so the repair keeps
     *       the time that was actually committed instead of stamping {@code Instant.now()} over
     *       it. Passing {@code null} falls back to now for stores that carry no timestamp.</li>
     *   <li>{@code startAt} is left untouched. It records when the run first began and a resumed
     *       run must not lose it.</li>
     * </ul>
     *
     * <p>Repairs only ever move an execution <em>into</em> a terminal state, never out of one: an
     * execution that already holds a terminal state is returned unchanged rather than rewritten,
     * because two different terminal outcomes are not reconcilable and guessing would hide data.</p>
     *
     * @param terminalState the committed outcome; must itself be a terminal state
     * @param completedAt   the committed finish time, or {@code null} to stamp the current instant
     * @param errorMessage  failure detail, or {@code null} when the outcome carries none
     * @throws IllegalArgumentException if {@code terminalState} is not terminal
     */
    public void restoreTerminalState(ExecutionState terminalState, Instant completedAt, String errorMessage) {
        Objects.requireNonNull(terminalState, "terminalState");
        if (!terminalState.isTerminal()) {
            throw new IllegalArgumentException("Restore requires a terminal state: " + terminalState);
        }
        if (this.executionState != null && this.executionState.isTerminal()) {
            // Already terminal and disagreeing: leave the decoded outcome in place.
            return;
        }
        this.executionState = terminalState;
        this.completedAt = completedAt == null ? Instant.now() : completedAt;
        if (errorMessage != null) {
            this.errorMessage = errorMessage;
        }
    }

    /** Rejects the call unless the execution is currently in one of {@code allowed}. */
    private void requireState(ExecutionState... allowed) {
        ExecutionState current = Objects.requireNonNull(this.executionState,
                "execution.executionState");
        for (ExecutionState state : allowed) {
            if (current == state) {
                return;
            }
        }
        throw invalidTransitionFrom(current);
    }

    /** Rejects the call if the execution has already finished. */
    private void requireNotTerminal() {
        ExecutionState current = Objects.requireNonNull(this.executionState,
                "execution.executionState");
        if (current.isTerminal()) {
            throw invalidTransitionFrom(current);
        }
    }

    private IllegalStateException invalidTransitionFrom(ExecutionState current) {
        return new IllegalStateException(
                "Invalid execution transition from " + current + ": " + this.id);
    }

    public Map<String,Object> eventMetaData(){
        return agentRequest.runtimeParametersOrDefault().getEventMetaData();
    }

}
